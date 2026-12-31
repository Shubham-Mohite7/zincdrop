use crate::crypto::{build_aad, StreamCipher, TAG_LEN};
use crate::error::ZincError;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt};
use tokio::sync::Notify;

pub const PROTOCOL_VERSION: u16 = 1;
pub const MIN_STREAMS: u8 = 1;
pub const MAX_STREAMS: u8 = 4;
pub const MIN_CHUNK_SIZE: u32 = 1024 * 1024; // 1 MiB
pub const MAX_CHUNK_SIZE: u32 = 4 * 1024 * 1024; // 4 MiB
pub const SMALL_FILE_PACK_THRESHOLD: u64 = 256 * 1024; // 256 KiB
pub const MAX_CONTROL_FRAME_BYTES: usize = 4 * 1024 * 1024;
pub const MAX_DATA_FRAME_BYTES: usize = (MAX_CHUNK_SIZE as usize) + 64 * 1024;
pub const MAX_FILENAME_BYTES: usize = 255;

pub const FRAME_HEADER_LEN: usize = 16;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum FrameType {
    SpeedTestStart = 1,
    SpeedTestChunk = 2,
    SpeedTestDone = 3,
    KeyExchangeInit = 5,
    KeyExchangeAck = 6,
    PinRequired = 7,
    PinVerify = 8,
    PinAck = 9,
    TransferOffer = 10,
    TransferAccept = 11,
    TransferReject = 12,
    StreamJoin = 13,
    ChunkData = 20,
    PackedSmallFiles = 21,
    ChunkAck = 22,
    TransferDone = 23,
    FileChecksums = 24,
    Error = 255,
}

impl FrameType {
    pub fn from_u8(v: u8) -> Result<Self, ZincError> {
        match v {
            1 => Ok(FrameType::SpeedTestStart),
            2 => Ok(FrameType::SpeedTestChunk),
            3 => Ok(FrameType::SpeedTestDone),
            5 => Ok(FrameType::KeyExchangeInit),
            6 => Ok(FrameType::KeyExchangeAck),
            7 => Ok(FrameType::PinRequired),
            8 => Ok(FrameType::PinVerify),
            9 => Ok(FrameType::PinAck),
            10 => Ok(FrameType::TransferOffer),
            11 => Ok(FrameType::TransferAccept),
            12 => Ok(FrameType::TransferReject),
            13 => Ok(FrameType::StreamJoin),
            20 => Ok(FrameType::ChunkData),
            21 => Ok(FrameType::PackedSmallFiles),
            22 => Ok(FrameType::ChunkAck),
            23 => Ok(FrameType::TransferDone),
            24 => Ok(FrameType::FileChecksums),
            255 => Ok(FrameType::Error),
            other => Err(ZincError::Protocol {
                reason: format!("unknown frame type: {other}"),
            }),
        }
    }
}

pub const FLAG_ENCRYPTED: u8 = 0x01;

#[derive(Debug, Clone, Copy)]
pub struct FrameHeader {
    pub frame_type: FrameType,
    pub stream_id: u8,
    pub flags: u8,
    pub seq: u64,
    pub payload_len: u32,
}

pub fn validate_tuning(streams: u8, chunk_size_bytes: u32) -> Result<(u8, usize), ZincError> {
    if !(MIN_STREAMS..=MAX_STREAMS).contains(&streams) {
        return Err(ZincError::InvalidArgument {
            reason: format!("streams must be between {MIN_STREAMS} and {MAX_STREAMS}"),
        });
    }
    if !(MIN_CHUNK_SIZE..=MAX_CHUNK_SIZE).contains(&chunk_size_bytes) {
        return Err(ZincError::InvalidArgument {
            reason: format!(
                "chunk size must be between {MIN_CHUNK_SIZE} and {MAX_CHUNK_SIZE} bytes"
            ),
        });
    }
    Ok((streams, chunk_size_bytes as usize))
}

/// Sanitizes an untrusted filename or relative path.
/// Blocks path traversal (`..`), absolute paths, backslashes, null bytes, and control characters.
pub fn sanitize_relative_path(raw: &str) -> Result<String, ZincError> {
    if raw.is_empty() {
        return Err(ZincError::InvalidPath {
            reason: "empty path".into(),
        });
    }
    if raw.len() > MAX_FILENAME_BYTES * 4 {
        return Err(ZincError::InvalidPath {
            reason: "path too long".into(),
        });
    }
    if raw.contains('\0') || raw.contains('\\') || raw.starts_with('/') {
        return Err(ZincError::InvalidPath {
            reason: "forbidden characters or absolute path".into(),
        });
    }
    if raw.chars().any(|c| c.is_control()) {
        return Err(ZincError::InvalidPath {
            reason: "control character in path".into(),
        });
    }
    let bytes = raw.as_bytes();
    if bytes.len() >= 2 && bytes[1] == b':' && bytes[0].is_ascii_alphabetic() {
        return Err(ZincError::InvalidPath {
            reason: "drive prefix not allowed".into(),
        });
    }

    let mut clean_parts = Vec::new();
    for part in raw.split('/') {
        if part.is_empty() || part == "." || part == ".." {
            return Err(ZincError::InvalidPath {
                reason: format!("invalid path segment: {part:?}"),
            });
        }
        if part.len() > MAX_FILENAME_BYTES {
            return Err(ZincError::InvalidPath {
                reason: "filename segment exceeds 255 bytes".into(),
            });
        }
        clean_parts.push(part);
    }

    if clean_parts.is_empty() {
        return Err(ZincError::InvalidPath {
            reason: "no valid path segments".into(),
        });
    }

    Ok(clean_parts.join("/"))
}

pub fn validate_free_space(total_bytes: u64, available_bytes: u64) -> Result<(), ZincError> {
    let margin: u64 = 16 * 1024 * 1024;
    let required = total_bytes.saturating_add(margin);
    if available_bytes < required {
        return Err(ZincError::InsufficientSpace {
            required,
            available: available_bytes,
        });
    }
    Ok(())
}

/// Writes a frame using a single contiguous write by placing the 16-byte header
/// and encrypted payload together, avoiding tiny header-only TCP packets.
pub async fn write_frame<W: AsyncWrite + Unpin>(
    writer: &mut W,
    frame_type: FrameType,
    stream_id: u8,
    cipher: Option<&mut StreamCipher>,
    payload: &mut Vec<u8>,
) -> Result<(), ZincError> {
    let (flags, seq) = if let Some(c) = cipher {
        let aad = build_aad(PROTOCOL_VERSION, frame_type as u8, stream_id, 0);
        let used_seq = c.seal_in_place(&aad, payload)?;
        (FLAG_ENCRYPTED, used_seq)
    } else {
        (0u8, 0u64)
    };

    if payload.len() > MAX_DATA_FRAME_BYTES + TAG_LEN {
        return Err(ZincError::Protocol {
            reason: format!("frame payload too large: {}", payload.len()),
        });
    }

    let mut header = [0u8; FRAME_HEADER_LEN];
    header[0] = frame_type as u8;
    header[1] = stream_id;
    header[2] = flags;
    header[3] = 0;
    header[4..12].copy_from_slice(&seq.to_be_bytes());
    header[12..16].copy_from_slice(&(payload.len() as u32).to_be_bytes());

    if payload.is_empty() {
        writer.write_all(&header).await?;
    } else {
        let mut iov = [
            std::io::IoSlice::new(&header),
            std::io::IoSlice::new(payload),
        ];
        let mut offset = 0usize;
        let total = FRAME_HEADER_LEN + payload.len();
        while offset < total {
            let n = if offset < FRAME_HEADER_LEN {
                iov[0] = std::io::IoSlice::new(&header[offset..]);
                iov[1] = std::io::IoSlice::new(payload);
                writer.write_vectored(&iov).await?
            } else {
                writer.write(&payload[offset - FRAME_HEADER_LEN..]).await?
            };
            if n == 0 {
                return Err(ZincError::Io {
                    reason: "unexpected EOF on socket write".into(),
                });
            }
            offset += n;
        }
    }
    Ok(())
}

pub async fn write_frame_cancellable<W: AsyncWrite + Unpin>(
    writer: &mut W,
    frame_type: FrameType,
    stream_id: u8,
    cipher: Option<&mut StreamCipher>,
    payload: &mut Vec<u8>,
    cancel: &Arc<AtomicBool>,
    cancel_notify: &Arc<Notify>,
) -> Result<(), ZincError> {
    if cancel.load(Ordering::SeqCst) {
        return Err(ZincError::Cancelled);
    }
    tokio::select! {
        biased;
        _ = cancel_notify.notified() => Err(ZincError::Cancelled),
        res = write_frame(writer, frame_type, stream_id, cipher, payload) => res,
    }
}

pub async fn read_raw_header_cancellable<R: AsyncRead + Unpin>(
    reader: &mut R,
    cancel: &Arc<AtomicBool>,
    cancel_notify: &Arc<Notify>,
) -> Result<[u8; FRAME_HEADER_LEN], ZincError> {
    if cancel.load(Ordering::SeqCst) {
        return Err(ZincError::Cancelled);
    }
    let mut header = [0u8; FRAME_HEADER_LEN];
    tokio::select! {
        biased;
        _ = cancel_notify.notified() => return Err(ZincError::Cancelled),
        res = reader.read_exact(&mut header) => { res?; }
    }
    Ok(header)
}

pub async fn finish_read_frame<R: AsyncRead + Unpin>(
    reader: &mut R,
    header: [u8; FRAME_HEADER_LEN],
    cipher: Option<&StreamCipher>,
    buf: &mut Vec<u8>,
    cancel: &Arc<AtomicBool>,
    cancel_notify: &Arc<Notify>,
) -> Result<FrameHeader, ZincError> {
    let frame_type = FrameType::from_u8(header[0])?;
    let stream_id = header[1];
    let flags = header[2];
    let seq = u64::from_be_bytes(header[4..12].try_into().unwrap());
    let payload_len = u32::from_be_bytes(header[12..16].try_into().unwrap());

    let max_len = match frame_type {
        FrameType::SpeedTestChunk | FrameType::ChunkData | FrameType::PackedSmallFiles => {
            MAX_DATA_FRAME_BYTES + TAG_LEN
        }
        _ => MAX_CONTROL_FRAME_BYTES + TAG_LEN,
    };
    if (payload_len as usize) > max_len {
        return Err(ZincError::Protocol {
            reason: format!("incoming frame exceeds limit: {payload_len}"),
        });
    }

    buf.resize(payload_len as usize, 0);
    if payload_len > 0 {
        tokio::select! {
            biased;
            _ = cancel_notify.notified() => return Err(ZincError::Cancelled),
            res = reader.read_exact(buf) => { res?; }
        }
    }
    if cancel.load(Ordering::SeqCst) {
        return Err(ZincError::Cancelled);
    }

    let is_encrypted = (flags & FLAG_ENCRYPTED) != 0;
    if is_encrypted {
        let c = cipher.ok_or_else(|| ZincError::Crypto {
            reason: "received encrypted frame without cipher".into(),
        })?;
        let aad = build_aad(PROTOCOL_VERSION, frame_type as u8, stream_id, 0);
        let plain_len = c.open_in_place(seq, &aad, buf)?.len();
        buf.truncate(plain_len);
    } else if cipher.is_some() {
        return Err(ZincError::Crypto {
            reason: "expected encrypted frame but received plaintext".into(),
        });
    }

    Ok(FrameHeader {
        frame_type,
        stream_id,
        flags,
        seq,
        payload_len: buf.len() as u32,
    })
}

pub async fn read_frame_cancellable<R: AsyncRead + Unpin>(
    reader: &mut R,
    cipher: Option<&StreamCipher>,
    buf: &mut Vec<u8>,
    cancel: &Arc<AtomicBool>,
    cancel_notify: &Arc<Notify>,
) -> Result<FrameHeader, ZincError> {
    let header = read_raw_header_cancellable(reader, cancel, cancel_notify).await?;
    finish_read_frame(reader, header, cipher, buf, cancel, cancel_notify).await
}

#[derive(Debug, Clone)]
pub struct FileOfferEntry {
    pub file_index: u32,
    pub relative_path: String,
    pub size: u64,
    pub blake3_hex: String,
}

pub fn encode_offer(entries: &[FileOfferEntry], streams: u8, chunk_size: u32) -> Vec<u8> {
    let mut out = Vec::with_capacity(64 + entries.len() * 96);
    out.extend_from_slice(&PROTOCOL_VERSION.to_be_bytes());
    out.push(streams);
    out.extend_from_slice(&chunk_size.to_be_bytes());
    out.extend_from_slice(&(entries.len() as u32).to_be_bytes());
    for e in entries {
        out.extend_from_slice(&e.file_index.to_be_bytes());
        let name_bytes = e.relative_path.as_bytes();
        out.extend_from_slice(&(name_bytes.len() as u16).to_be_bytes());
        out.extend_from_slice(name_bytes);
        out.extend_from_slice(&e.size.to_be_bytes());
        let hash_bytes = e.blake3_hex.as_bytes();
        out.extend_from_slice(&(hash_bytes.len() as u16).to_be_bytes());
        out.extend_from_slice(hash_bytes);
    }
    out
}

pub fn decode_offer(data: &[u8]) -> Result<(u8, u32, Vec<FileOfferEntry>), ZincError> {
    let mut pos = 0usize;
    let take = |n: usize, pos: &mut usize| -> Result<&[u8], ZincError> {
        if *pos + n > data.len() {
            return Err(ZincError::Protocol {
                reason: "truncated transfer offer".into(),
            });
        }
        let s = &data[*pos..*pos + n];
        *pos += n;
        Ok(s)
    };

    let version = u16::from_be_bytes(take(2, &mut pos)?.try_into().unwrap());
    if version != PROTOCOL_VERSION {
        return Err(ZincError::Protocol {
            reason: format!("unsupported protocol version {version}"),
        });
    }
    let streams = take(1, &mut pos)?[0];
    let chunk_size = u32::from_be_bytes(take(4, &mut pos)?.try_into().unwrap());
    validate_tuning(streams, chunk_size)?;
    let count = u32::from_be_bytes(take(4, &mut pos)?.try_into().unwrap()) as usize;
    if count > 100_000 {
        return Err(ZincError::Protocol {
            reason: "too many files in offer".into(),
        });
    }

    let mut entries = Vec::with_capacity(count);
    for _ in 0..count {
        let file_index = u32::from_be_bytes(take(4, &mut pos)?.try_into().unwrap());
        let name_len = u16::from_be_bytes(take(2, &mut pos)?.try_into().unwrap()) as usize;
        let name_raw =
            std::str::from_utf8(take(name_len, &mut pos)?).map_err(|_| ZincError::InvalidPath {
                reason: "filename is not valid UTF-8".into(),
            })?;
        let relative_path = sanitize_relative_path(name_raw)?;
        let size = u64::from_be_bytes(take(8, &mut pos)?.try_into().unwrap());
        let hash_len = u16::from_be_bytes(take(2, &mut pos)?.try_into().unwrap()) as usize;
        let hash_str =
            std::str::from_utf8(take(hash_len, &mut pos)?).map_err(|_| ZincError::Protocol {
                reason: "hash is not valid UTF-8".into(),
            })?;
        entries.push(FileOfferEntry {
            file_index,
            relative_path,
            size,
            blake3_hex: hash_str.to_string(),
        });
    }

    Ok((streams, chunk_size, entries))
}

pub fn encode_checksums(items: &[(u32, String)]) -> Vec<u8> {
    let mut out = Vec::with_capacity(4 + items.len() * 72);
    out.extend_from_slice(&(items.len() as u32).to_be_bytes());
    for (file_index, hex) in items {
        out.extend_from_slice(&file_index.to_be_bytes());
        let hb = hex.as_bytes();
        out.extend_from_slice(&(hb.len() as u16).to_be_bytes());
        out.extend_from_slice(hb);
    }
    out
}

pub fn decode_checksums(data: &[u8]) -> Result<Vec<(u32, String)>, ZincError> {
    if data.len() < 4 {
        return Err(ZincError::Protocol {
            reason: "truncated checksums frame".into(),
        });
    }
    let count = u32::from_be_bytes(data[0..4].try_into().unwrap()) as usize;
    let mut pos = 4usize;
    let mut out = Vec::with_capacity(count);
    for _ in 0..count {
        if pos + 6 > data.len() {
            return Err(ZincError::Protocol {
                reason: "truncated checksum entry".into(),
            });
        }
        let file_index = u32::from_be_bytes(data[pos..pos + 4].try_into().unwrap());
        let len = u16::from_be_bytes(data[pos + 4..pos + 6].try_into().unwrap()) as usize;
        pos += 6;
        if pos + len > data.len() {
            return Err(ZincError::Protocol {
                reason: "truncated checksum hex".into(),
            });
        }
        let hex = std::str::from_utf8(&data[pos..pos + len]).map_err(|_| ZincError::Protocol {
            reason: "invalid UTF-8 in checksum".into(),
        })?;
        out.push((file_index, hex.to_string()));
        pos += len;
    }
    Ok(out)
}

/// Packs multiple small file entries `(file_index, bytes)` into a single payload buffer.
pub fn encode_packed_small_files(items: &[(u32, Vec<u8>)]) -> Vec<u8> {
    let total_len: usize = 4 + items.iter().map(|(_, b)| 8 + b.len()).sum::<usize>();
    let mut out = Vec::with_capacity(total_len);
    out.extend_from_slice(&(items.len() as u32).to_be_bytes());
    for (file_index, bytes) in items {
        out.extend_from_slice(&file_index.to_be_bytes());
        out.extend_from_slice(&(bytes.len() as u32).to_be_bytes());
        out.extend_from_slice(bytes);
    }
    out
}

pub fn decode_packed_small_files(data: &[u8]) -> Result<Vec<(u32, &[u8])>, ZincError> {
    if data.len() < 4 {
        return Err(ZincError::Protocol {
            reason: "truncated packed small files frame".into(),
        });
    }
    let count = u32::from_be_bytes(data[0..4].try_into().unwrap()) as usize;
    let mut pos = 4usize;
    let mut items = Vec::with_capacity(count);
    for _ in 0..count {
        if pos + 8 > data.len() {
            return Err(ZincError::Protocol {
                reason: "truncated packed item header".into(),
            });
        }
        let file_index = u32::from_be_bytes(data[pos..pos + 4].try_into().unwrap());
        let len = u32::from_be_bytes(data[pos + 4..pos + 8].try_into().unwrap()) as usize;
        pos += 8;
        if pos + len > data.len() {
            return Err(ZincError::Protocol {
                reason: "truncated packed item payload".into(),
            });
        }
        items.push((file_index, &data[pos..pos + len]));
        pos += len;
    }
    Ok(items)
}
