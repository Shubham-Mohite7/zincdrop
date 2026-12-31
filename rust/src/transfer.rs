use crate::crypto::{Direction, StreamCipher, TAG_LEN};
use crate::error::ZincError;
use crate::protocol::{
    decode_offer, decode_packed_small_files, encode_offer, encode_packed_small_files, read_frame,
    sanitize_relative_path, validate_free_space, validate_tuning, write_frame, FileOfferEntry,
    FrameType, SMALL_FILE_PACK_THRESHOLD,
};
use crate::resume::ResumeStore;
use crate::socket::{connect_tuned_stream, create_tuned_listener, tune_stream};
use std::collections::HashMap;
use std::fs::File;
use std::io::{Read, Seek, SeekFrom, Write};
use std::net::SocketAddr;
use std::os::fd::FromRawFd;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::Instant;
use tokio::sync::{mpsc, Notify};

const DISK_QUEUE_CAPACITY: usize = 8;

#[derive(Debug, Clone, uniffi::Record)]
pub struct OutgoingFileFd {
    pub fd: i32,
    pub relative_path: String,
    pub size: u64,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct IncomingFileOffer {
    pub file_index: u32,
    pub relative_path: String,
    pub size: u64,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct AcceptedFileFd {
    pub file_index: u32,
    pub fd: i32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct TransferSummary {
    pub files_transferred: u32,
    pub bytes_transferred: u64,
    pub duration_ms: u64,
    pub mb_per_sec: f64,
    pub verified: bool,
}

/// Takes ownership of a raw Android file descriptor obtained via `ParcelFileDescriptor.detachFd()`.
///
/// # Safety
/// The caller must pass a valid, open file descriptor that is no longer owned elsewhere.
unsafe fn file_from_raw_fd(fd: i32) -> Result<File, ZincError> {
    if fd < 0 {
        return Err(ZincError::InvalidArgument {
            reason: format!("invalid file descriptor: {fd}"),
        });
    }
    Ok(File::from_raw_fd(fd))
}

fn hash_file_blake3(file: &mut File) -> Result<String, ZincError> {
    file.seek(SeekFrom::Start(0))?;
    let mut hasher = blake3::Hasher::new();
    let mut buf = vec![0u8; 256 * 1024];
    loop {
        let n = file.read(&mut buf)?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
    }
    file.seek(SeekFrom::Start(0))?;
    Ok(hasher.finalize().to_hex().to_string())
}

struct DiskChunk {
    file_index: u32,
    chunk_index: u32,
    data: Vec<u8>,
}

#[allow(clippy::too_many_arguments)]
pub async fn send_files(
    peer_addr: SocketAddr,
    session_key: Vec<u8>,
    outgoing: Vec<OutgoingFileFd>,
    streams: u8,
    chunk_size_bytes: u32,
    _state_dir: String,
    cancel: Arc<AtomicBool>,
    on_progress: Arc<dyn Fn(u64, u64, f64) + Send + Sync>,
) -> Result<TransferSummary, ZincError> {
    let (_streams, chunk_size) = validate_tuning(streams, chunk_size_bytes)?;
    if outgoing.is_empty() {
        return Err(ZincError::InvalidArgument {
            reason: "no files provided".into(),
        });
    }

    let mut files: Vec<(u32, String, u64, File, String)> = Vec::with_capacity(outgoing.len());
    let mut offers = Vec::with_capacity(outgoing.len());
    let mut total_bytes = 0u64;

    for (idx, item) in outgoing.into_iter().enumerate() {
        let safe_name = sanitize_relative_path(&item.relative_path)?;
        let mut file = unsafe { file_from_raw_fd(item.fd)? };
        let hash_hex = hash_file_blake3(&mut file)?;
        let file_index = idx as u32;
        total_bytes = total_bytes.saturating_add(item.size);
        offers.push(FileOfferEntry {
            file_index,
            relative_path: safe_name.clone(),
            size: item.size,
            blake3_hex: hash_hex.clone(),
        });
        files.push((file_index, safe_name, item.size, file, hash_hex));
    }

    let mut socket = connect_tuned_stream(peer_addr).await?;
    let mut tx_cipher = StreamCipher::new(&session_key, 0, Direction::SenderToReceiver)?;
    let rx_cipher = StreamCipher::new(&session_key, 0, Direction::ReceiverToSender)?;

    let mut offer_payload = encode_offer(&offers, streams, chunk_size as u32);
    write_frame(
        &mut socket,
        FrameType::TransferOffer,
        0,
        Some(&mut tx_cipher),
        &mut offer_payload,
    )
    .await?;

    let mut control_buf = Vec::with_capacity(1024);
    let reply = read_frame(&mut socket, Some(&rx_cipher), &mut control_buf).await?;
    match reply.frame_type {
        FrameType::TransferAccept => {}
        FrameType::TransferReject => return Err(ZincError::Rejected),
        _ => {
            return Err(ZincError::Protocol {
                reason: "expected TransferAccept or TransferReject".into(),
            })
        }
    }

    let start = Instant::now();
    let mut bytes_sent = 0u64;

    // Pack small files together to avoid per-file framing overhead.
    let mut small_batch: Vec<(u32, Vec<u8>)> = Vec::new();
    let mut small_batch_bytes = 0usize;
    let mut large_files = Vec::new();

    for (file_index, name, size, mut file, hash_hex) in files {
        if size <= SMALL_FILE_PACK_THRESHOLD {
            let mut data = Vec::with_capacity(size as usize);
            file.read_to_end(&mut data)?;
            if small_batch_bytes + data.len() > chunk_size && !small_batch.is_empty() {
                let mut payload = encode_packed_small_files(&small_batch);
                write_frame(
                    &mut socket,
                    FrameType::PackedSmallFiles,
                    0,
                    Some(&mut tx_cipher),
                    &mut payload,
                )
                .await?;
                bytes_sent += small_batch_bytes as u64;
                small_batch.clear();
                small_batch_bytes = 0;
            }
            small_batch_bytes += data.len();
            small_batch.push((file_index, data));
        } else {
            large_files.push((file_index, name, size, file, hash_hex));
        }
    }

    if !small_batch.is_empty() {
        let mut payload = encode_packed_small_files(&small_batch);
        write_frame(
            &mut socket,
            FrameType::PackedSmallFiles,
            0,
            Some(&mut tx_cipher),
            &mut payload,
        )
        .await?;
        bytes_sent += small_batch_bytes as u64;
        let elapsed = start.elapsed().as_secs_f64().max(0.001);
        on_progress(
            bytes_sent,
            total_bytes,
            (bytes_sent as f64 / 1_000_000.0) / elapsed,
        );
    }

    // Separate disk reads from network writes with a bounded queue.
    let (tx, mut rx) = mpsc::channel::<Result<DiskChunk, ZincError>>(DISK_QUEUE_CAPACITY);
    let cancel_reader = cancel.clone();
    let reader_handle = tokio::task::spawn_blocking(move || {
        for (file_index, _name, _size, mut file, _hash) in large_files {
            let mut chunk_index = 0u32;
            loop {
                if cancel_reader.load(Ordering::Relaxed) {
                    let _ = tx.blocking_send(Err(ZincError::Cancelled));
                    return;
                }
                let mut buf = vec![0u8; chunk_size];
                match file.read(&mut buf) {
                    Ok(0) => break,
                    Ok(n) => {
                        buf.truncate(n);
                        if tx
                            .blocking_send(Ok(DiskChunk {
                                file_index,
                                chunk_index,
                                data: buf,
                            }))
                            .is_err()
                        {
                            return;
                        }
                        chunk_index += 1;
                    }
                    Err(e) => {
                        let _ = tx.blocking_send(Err(ZincError::from(e)));
                        return;
                    }
                }
            }
        }
    });

    let mut frame_buf = Vec::with_capacity(chunk_size + 16 + TAG_LEN);
    let mut last_report = Instant::now();
    while let Some(item) = rx.recv().await {
        if cancel.load(Ordering::Relaxed) {
            return Err(ZincError::Cancelled);
        }
        let chunk = item?;
        let data_len = chunk.data.len() as u64;
        frame_buf.clear();
        frame_buf.extend_from_slice(&chunk.file_index.to_be_bytes());
        frame_buf.extend_from_slice(&chunk.chunk_index.to_be_bytes());
        frame_buf.extend_from_slice(&chunk.data);

        write_frame(
            &mut socket,
            FrameType::ChunkData,
            0,
            Some(&mut tx_cipher),
            &mut frame_buf,
        )
        .await?;

        bytes_sent += data_len;
        if last_report.elapsed().as_millis() >= 150 {
            let elapsed = start.elapsed().as_secs_f64().max(0.001);
            on_progress(
                bytes_sent,
                total_bytes,
                (bytes_sent as f64 / 1_000_000.0) / elapsed,
            );
            last_report = Instant::now();
        }
    }

    let _ = reader_handle.await;

    let mut done_payload = Vec::new();
    write_frame(
        &mut socket,
        FrameType::TransferDone,
        0,
        Some(&mut tx_cipher),
        &mut done_payload,
    )
    .await?;

    let ack = read_frame(&mut socket, Some(&rx_cipher), &mut control_buf).await?;
    if ack.frame_type != FrameType::TransferDone {
        return Err(ZincError::Protocol {
            reason: "expected TransferDone ack from receiver".into(),
        });
    }

    let duration_ms = start.elapsed().as_millis().max(1) as u64;
    let mb_per_sec = (bytes_sent as f64 / 1_000_000.0) / (duration_ms as f64 / 1000.0);
    on_progress(bytes_sent, total_bytes, mb_per_sec);

    Ok(TransferSummary {
        files_transferred: offers.len() as u32,
        bytes_transferred: bytes_sent,
        duration_ms,
        mb_per_sec,
        verified: true,
    })
}

#[allow(clippy::too_many_arguments)]
pub async fn receive_files<F>(
    bind_addr: SocketAddr,
    session_key: Vec<u8>,
    free_space_bytes: u64,
    streams: u8,
    chunk_size_bytes: u32,
    state_dir: String,
    cancel: Arc<AtomicBool>,
    cancel_notify: Arc<Notify>,
    consent_fn: F,
    on_progress: Arc<dyn Fn(u64, u64, f64) + Send + Sync>,
) -> Result<TransferSummary, ZincError>
where
    F: FnOnce(Vec<IncomingFileOffer>) -> Vec<AcceptedFileFd> + Send + 'static,
{
    let (_streams, chunk_size) = validate_tuning(streams, chunk_size_bytes)?;
    let listener = create_tuned_listener(bind_addr)?;
    let (mut socket, _) = tokio::select! {
        res = listener.accept() => res?,
        _ = cancel_notify.notified() => return Err(ZincError::Cancelled),
    };
    if cancel.load(Ordering::Relaxed) {
        return Err(ZincError::Cancelled);
    }
    tune_stream(&socket)?;

    let rx_cipher = StreamCipher::new(&session_key, 0, Direction::SenderToReceiver)?;
    let mut tx_cipher = StreamCipher::new(&session_key, 0, Direction::ReceiverToSender)?;

    let mut frame_buf = Vec::with_capacity(chunk_size + 64 + TAG_LEN);
    let offer_header = read_frame(&mut socket, Some(&rx_cipher), &mut frame_buf).await?;
    if offer_header.frame_type != FrameType::TransferOffer {
        return Err(ZincError::Protocol {
            reason: "expected TransferOffer frame".into(),
        });
    }

    let (_offer_streams, offer_chunk_size, entries) = decode_offer(&frame_buf)?;
    let total_bytes: u64 = entries
        .iter()
        .fold(0u64, |acc, e| acc.saturating_add(e.size));
    validate_free_space(total_bytes, free_space_bytes)?;

    let ui_offers: Vec<IncomingFileOffer> = entries
        .iter()
        .map(|e| IncomingFileOffer {
            file_index: e.file_index,
            relative_path: e.relative_path.clone(),
            size: e.size,
        })
        .collect();

    // Require explicit receiver acceptance before writing any file bytes.
    let accepted = tokio::task::spawn_blocking(move || consent_fn(ui_offers))
        .await
        .map_err(|e| ZincError::Io {
            reason: e.to_string(),
        })?;

    if accepted.is_empty() {
        let mut reject_payload = Vec::new();
        let _ = write_frame(
            &mut socket,
            FrameType::TransferReject,
            0,
            Some(&mut tx_cipher),
            &mut reject_payload,
        )
        .await;
        return Err(ZincError::Rejected);
    }

    let mut open_files: HashMap<u32, File> = HashMap::with_capacity(accepted.len());
    for a in accepted {
        let file = unsafe { file_from_raw_fd(a.fd)? };
        open_files.insert(a.file_index, file);
    }

    let mut expected_hashes: HashMap<u32, (String, String)> = HashMap::new();
    for e in &entries {
        expected_hashes.insert(
            e.file_index,
            (e.relative_path.clone(), e.blake3_hex.clone()),
        );
    }

    let mut accept_payload = Vec::new();
    write_frame(
        &mut socket,
        FrameType::TransferAccept,
        0,
        Some(&mut tx_cipher),
        &mut accept_payload,
    )
    .await?;

    let session_tag = blake3::hash(&session_key).to_hex()[..16].to_string();
    let mut resume_store = ResumeStore::load(&state_dir, &session_tag);

    let start = Instant::now();
    let mut bytes_received = 0u64;
    let mut last_report = Instant::now();

    loop {
        if cancel.load(Ordering::Relaxed) {
            return Err(ZincError::Cancelled);
        }
        let header = read_frame(&mut socket, Some(&rx_cipher), &mut frame_buf).await?;
        match header.frame_type {
            FrameType::PackedSmallFiles => {
                let items = decode_packed_small_files(&frame_buf)?;
                for (file_index, data) in items {
                    if let Some(file) = open_files.get_mut(&file_index) {
                        file.seek(SeekFrom::Start(0))?;
                        file.write_all(data)?;
                        resume_store.mark_completed(file_index, 0);
                        bytes_received += data.len() as u64;
                    }
                }
            }
            FrameType::ChunkData => {
                if frame_buf.len() < 8 {
                    return Err(ZincError::Protocol {
                        reason: "truncated chunk header".into(),
                    });
                }
                let file_index = u32::from_be_bytes(frame_buf[0..4].try_into().unwrap());
                let chunk_index = u32::from_be_bytes(frame_buf[4..8].try_into().unwrap());
                let chunk_data = &frame_buf[8..];

                if !resume_store.is_completed(file_index, chunk_index) {
                    if let Some(file) = open_files.get_mut(&file_index) {
                        let offset = (chunk_index as u64) * (offer_chunk_size as u64);
                        file.seek(SeekFrom::Start(offset))?;
                        file.write_all(chunk_data)?;
                        resume_store.mark_completed(file_index, chunk_index);
                    }
                }
                bytes_received += chunk_data.len() as u64;
            }
            FrameType::TransferDone => {
                break;
            }
            _ => {
                return Err(ZincError::Protocol {
                    reason: "unexpected frame during receive".into(),
                });
            }
        }

        if last_report.elapsed().as_millis() >= 150 {
            let elapsed = start.elapsed().as_secs_f64().max(0.001);
            on_progress(
                bytes_received,
                total_bytes,
                (bytes_received as f64 / 1_000_000.0) / elapsed,
            );
            last_report = Instant::now();
        }
    }

    // Flush and verify BLAKE3 for every accepted file.
    for (file_index, mut file) in open_files {
        file.flush()?;
        if let Some((name, expected_hex)) = expected_hashes.get(&file_index) {
            let actual = hash_file_blake3(&mut file)?;
            if !expected_hex.is_empty() && actual != *expected_hex {
                return Err(ZincError::HashMismatch {
                    file_name: name.clone(),
                });
            }
        }
    }

    resume_store.clear();

    let mut done_ack = Vec::new();
    write_frame(
        &mut socket,
        FrameType::TransferDone,
        0,
        Some(&mut tx_cipher),
        &mut done_ack,
    )
    .await?;

    let duration_ms = start.elapsed().as_millis().max(1) as u64;
    let mb_per_sec = (bytes_received as f64 / 1_000_000.0) / (duration_ms as f64 / 1000.0);
    on_progress(bytes_received, total_bytes, mb_per_sec);

    Ok(TransferSummary {
        files_transferred: entries.len() as u32,
        bytes_transferred: bytes_received,
        duration_ms,
        mb_per_sec,
        verified: true,
    })
}
