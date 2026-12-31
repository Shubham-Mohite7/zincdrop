use crate::crypto::{
    compute_pin_proof, random_challenge, verify_pin_proof, Direction, EphemeralKeyPair,
    StreamCipher, TAG_LEN,
};
use crate::error::ZincError;
use crate::protocol::{
    decode_checksums, decode_offer, decode_packed_small_files, encode_checksums, encode_offer,
    encode_packed_small_files, finish_read_frame, read_frame_cancellable,
    read_raw_header_cancellable, sanitize_relative_path, validate_free_space, validate_tuning,
    write_frame_cancellable, FileOfferEntry, FrameType, SMALL_FILE_PACK_THRESHOLD,
};
use crate::resume::ResumeStore;
use crate::socket::{accept_cancellable, connect_tuned_stream_bound, create_tuned_listener};
use std::collections::HashMap;
use std::fs::File;
use std::io::{Read, Seek, SeekFrom, Write};
use std::net::{IpAddr, SocketAddr};
use std::os::fd::FromRawFd;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Arc;
use std::time::Instant;
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::{mpsc, Mutex, Notify};
use tokio::task::JoinSet;

const DISK_QUEUE_CAPACITY: usize = 12;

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

enum ReceivedWork {
    Packed(Vec<(u32, Vec<u8>)>),
    Chunk {
        file_index: u32,
        chunk_index: u32,
        data: Vec<u8>,
    },
}

#[allow(clippy::too_many_arguments)]
pub async fn send_files(
    peer_addr: SocketAddr,
    session_key: Vec<u8>,
    outgoing: Vec<OutgoingFileFd>,
    streams: u8,
    chunk_size_bytes: u32,
    state_dir: String,
    cancel: Arc<AtomicBool>,
    cancel_notify: Arc<Notify>,
    on_progress: Arc<dyn Fn(u64, u64, f64) + Send + Sync>,
) -> Result<TransferSummary, ZincError> {
    send_files_bound(
        peer_addr,
        None,
        None,
        session_key,
        outgoing,
        streams,
        chunk_size_bytes,
        state_dir,
        cancel,
        cancel_notify,
        on_progress,
    )
    .await
}

#[allow(clippy::too_many_arguments)]
pub async fn send_files_bound(
    peer_addr: SocketAddr,
    local_ip: Option<IpAddr>,
    local_iface: Option<String>,
    session_key: Vec<u8>,
    outgoing: Vec<OutgoingFileFd>,
    streams: u8,
    chunk_size_bytes: u32,
    state_dir: String,
    cancel: Arc<AtomicBool>,
    cancel_notify: Arc<Notify>,
    on_progress: Arc<dyn Fn(u64, u64, f64) + Send + Sync>,
) -> Result<TransferSummary, ZincError> {
    send_files_with_auth(
        peer_addr,
        local_ip,
        local_iface,
        session_key,
        outgoing,
        streams,
        chunk_size_bytes,
        state_dir,
        cancel,
        cancel_notify,
        None,
        on_progress,
    )
    .await
}

#[allow(clippy::too_many_arguments)]
pub async fn send_files_with_auth(
    peer_addr: SocketAddr,
    local_ip: Option<IpAddr>,
    local_iface: Option<String>,
    session_key: Vec<u8>,
    outgoing: Vec<OutgoingFileFd>,
    streams: u8,
    chunk_size_bytes: u32,
    _state_dir: String,
    cancel: Arc<AtomicBool>,
    cancel_notify: Arc<Notify>,
    pin_provider: Option<Arc<dyn Fn() -> Option<String> + Send + Sync>>,
    on_progress: Arc<dyn Fn(u64, u64, f64) + Send + Sync>,
) -> Result<TransferSummary, ZincError> {
    let (streams, chunk_size) = validate_tuning(streams, chunk_size_bytes)?;
    if outgoing.is_empty() {
        return Err(ZincError::InvalidArgument {
            reason: "no files provided".into(),
        });
    }

    let mut files: Vec<(u32, String, u64, File)> = Vec::with_capacity(outgoing.len());
    let mut offers = Vec::with_capacity(outgoing.len());
    let mut total_bytes = 0u64;

    for (idx, item) in outgoing.into_iter().enumerate() {
        let safe_name = sanitize_relative_path(&item.relative_path)?;
        let mut file = unsafe { file_from_raw_fd(item.fd)? };
        // Query real size via File metadata when SAF column size was 0/unknown.
        let actual_size = if item.size > 0 {
            item.size
        } else {
            file.metadata().map(|m| m.len()).unwrap_or(0)
        };
        file.seek(SeekFrom::Start(0))?;
        let file_index = idx as u32;
        total_bytes = total_bytes.saturating_add(actual_size);
        offers.push(FileOfferEntry {
            file_index,
            relative_path: safe_name.clone(),
            size: actual_size,
            blake3_hex: String::new(), // Sent after streaming in FileChecksums so offer is instant.
        });
        files.push((file_index, safe_name, actual_size, file));
    }

    let mut ctrl_socket = connect_tuned_stream_bound(
        peer_addr,
        local_ip,
        local_iface.as_deref(),
        &cancel,
        &cancel_notify,
    )
    .await?;

    let mut control_buf = Vec::with_capacity(1024);

    // If session_key is empty (Nearby Search without QR), run X25519 ephemeral key agreement
    // and challenge-response PIN verification before sending the transfer offer.
    let (effective_key, mut tx_cipher0, rx_cipher0) = if session_key.is_empty() {
        let eph = EphemeralKeyPair::generate()?;
        let mut init_payload = eph.public_bytes().to_vec();
        write_frame_cancellable(
            &mut ctrl_socket,
            FrameType::KeyExchangeInit,
            0,
            None,
            &mut init_payload,
            &cancel,
            &cancel_notify,
        )
        .await?;

        let ack_hdr = read_frame_cancellable(
            &mut ctrl_socket,
            None,
            &mut control_buf,
            &cancel,
            &cancel_notify,
        )
        .await?;
        if ack_hdr.frame_type != FrameType::KeyExchangeAck || control_buf.len() < 49 {
            return Err(ZincError::Protocol {
                reason: "invalid KeyExchangeAck from receiver".into(),
            });
        }
        let peer_pub = &control_buf[0..32];
        let pin_required = control_buf[32] != 0;
        let challenge: [u8; 16] = control_buf[33..49].try_into().unwrap();

        let derived = eph.derive_session_key(peer_pub)?;
        let mut tx = StreamCipher::new(&derived, 0, Direction::SenderToReceiver)?;
        let rx = StreamCipher::new(&derived, 0, Direction::ReceiverToSender)?;

        if pin_required {
            let Some(cb) = pin_provider.clone() else {
                return Err(ZincError::InvalidPin);
            };
            let entered = tokio::task::spawn_blocking(move || cb())
                .await
                .map_err(|e| ZincError::Io {
                    reason: e.to_string(),
                })?;
            let Some(pin) = entered.filter(|s| !s.is_empty()) else {
                return Err(ZincError::Cancelled);
            };
            let mut proof = compute_pin_proof(&derived, &challenge, &pin).to_vec();
            write_frame_cancellable(
                &mut ctrl_socket,
                FrameType::PinVerify,
                0,
                Some(&mut tx),
                &mut proof,
                &cancel,
                &cancel_notify,
            )
            .await?;

            let pin_ack = read_frame_cancellable(
                &mut ctrl_socket,
                Some(&rx),
                &mut control_buf,
                &cancel,
                &cancel_notify,
            )
            .await?;
            if pin_ack.frame_type != FrameType::PinAck || control_buf.first().copied() != Some(1) {
                return Err(ZincError::InvalidPin);
            }
        }
        (derived, tx, rx)
    } else {
        let tx = StreamCipher::new(&session_key, 0, Direction::SenderToReceiver)?;
        let rx = StreamCipher::new(&session_key, 0, Direction::ReceiverToSender)?;
        (session_key, tx, rx)
    };

    let mut offer_payload = encode_offer(&offers, streams, chunk_size as u32);
    write_frame_cancellable(
        &mut ctrl_socket,
        FrameType::TransferOffer,
        0,
        Some(&mut tx_cipher0),
        &mut offer_payload,
        &cancel,
        &cancel_notify,
    )
    .await?;

    let mut reply = read_frame_cancellable(
        &mut ctrl_socket,
        Some(&rx_cipher0),
        &mut control_buf,
        &cancel,
        &cancel_notify,
    )
    .await?;
    if reply.frame_type == FrameType::PinRequired {
        if control_buf.len() < 16 {
            return Err(ZincError::Protocol {
                reason: "invalid PinRequired challenge".into(),
            });
        }
        let challenge: [u8; 16] = control_buf[0..16].try_into().unwrap();
        let Some(cb) = pin_provider.clone() else {
            return Err(ZincError::InvalidPin);
        };
        let entered = tokio::task::spawn_blocking(move || cb())
            .await
            .map_err(|e| ZincError::Io {
                reason: e.to_string(),
            })?;
        let Some(pin) = entered.filter(|s| !s.is_empty()) else {
            return Err(ZincError::Cancelled);
        };
        let mut proof = compute_pin_proof(&effective_key, &challenge, &pin).to_vec();
        write_frame_cancellable(
            &mut ctrl_socket,
            FrameType::PinVerify,
            0,
            Some(&mut tx_cipher0),
            &mut proof,
            &cancel,
            &cancel_notify,
        )
        .await?;

        let pin_ack = read_frame_cancellable(
            &mut ctrl_socket,
            Some(&rx_cipher0),
            &mut control_buf,
            &cancel,
            &cancel_notify,
        )
        .await?;
        if pin_ack.frame_type != FrameType::PinAck || control_buf.first().copied() != Some(1) {
            return Err(ZincError::InvalidPin);
        }

        reply = read_frame_cancellable(
            &mut ctrl_socket,
            Some(&rx_cipher0),
            &mut control_buf,
            &cancel,
            &cancel_notify,
        )
        .await?;
    }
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
    let bytes_sent = Arc::new(AtomicU64::new(0));
    let mut checksums: Vec<(u32, String)> = Vec::with_capacity(files.len());

    // Pack small files together on stream 0 to avoid per-file framing and connection overhead.
    let mut small_batch: Vec<(u32, Vec<u8>)> = Vec::new();
    let mut small_batch_bytes = 0usize;
    let mut large_files = Vec::new();

    for (file_index, name, size, mut file) in files {
        if cancel.load(Ordering::SeqCst) {
            return Err(ZincError::Cancelled);
        }
        if size <= SMALL_FILE_PACK_THRESHOLD {
            let mut data = Vec::with_capacity(size as usize);
            file.read_to_end(&mut data)?;
            let hash_hex = blake3::hash(&data).to_hex().to_string();
            checksums.push((file_index, hash_hex));

            if small_batch_bytes + data.len() > chunk_size && !small_batch.is_empty() {
                let mut payload = encode_packed_small_files(&small_batch);
                write_frame_cancellable(
                    &mut ctrl_socket,
                    FrameType::PackedSmallFiles,
                    0,
                    Some(&mut tx_cipher0),
                    &mut payload,
                    &cancel,
                    &cancel_notify,
                )
                .await?;
                let sent = bytes_sent.fetch_add(small_batch_bytes as u64, Ordering::Relaxed)
                    + small_batch_bytes as u64;
                let elapsed = start.elapsed().as_secs_f64().max(0.001);
                on_progress(sent, total_bytes, (sent as f64 / 1_000_000.0) / elapsed);
                small_batch.clear();
                small_batch_bytes = 0;
            }
            small_batch_bytes += data.len();
            small_batch.push((file_index, data));
        } else {
            large_files.push((file_index, name, size, file));
        }
    }

    if !small_batch.is_empty() {
        let mut payload = encode_packed_small_files(&small_batch);
        write_frame_cancellable(
            &mut ctrl_socket,
            FrameType::PackedSmallFiles,
            0,
            Some(&mut tx_cipher0),
            &mut payload,
            &cancel,
            &cancel_notify,
        )
        .await?;
        let sent = bytes_sent.fetch_add(small_batch_bytes as u64, Ordering::Relaxed)
            + small_batch_bytes as u64;
        let elapsed = start.elapsed().as_secs_f64().max(0.001);
        on_progress(sent, total_bytes, (sent as f64 / 1_000_000.0) / elapsed);
    }

    if !large_files.is_empty() {
        // Bounded buffer pool eliminates per-chunk heap allocation.
        let pool_size = (streams as usize) * 2 + 4;
        let (pool_tx, pool_rx) = mpsc::channel::<Vec<u8>>(pool_size);
        for _ in 0..pool_size {
            let _ = pool_tx.try_send(vec![0u8; chunk_size]);
        }
        let pool_rx = Arc::new(std::sync::Mutex::new(pool_rx));

        let (chunk_tx, chunk_rx) =
            mpsc::channel::<Result<DiskChunk, ZincError>>(DISK_QUEUE_CAPACITY);
        let shared_chunk_rx = Arc::new(Mutex::new(chunk_rx));

        let cancel_reader = cancel.clone();
        let pool_tx_reader = pool_tx.clone();
        let reader_handle = tokio::task::spawn_blocking(move || {
            let mut file_hashes = Vec::with_capacity(large_files.len());
            for (file_index, _name, _size, mut file) in large_files {
                let mut hasher = blake3::Hasher::new();
                let mut chunk_index = 0u32;
                loop {
                    if cancel_reader.load(Ordering::Relaxed) {
                        let _ = chunk_tx.blocking_send(Err(ZincError::Cancelled));
                        return Ok::<Vec<(u32, String)>, ZincError>(file_hashes);
                    }
                    let mut buf = {
                        let mut guard = pool_rx.lock().unwrap();
                        guard
                            .blocking_recv()
                            .unwrap_or_else(|| vec![0u8; chunk_size])
                    };
                    buf.resize(chunk_size, 0);

                    let mut read_total = 0usize;
                    while read_total < chunk_size {
                        match file.read(&mut buf[read_total..]) {
                            Ok(0) => break,
                            Ok(n) => read_total += n,
                            Err(e) => {
                                let err = ZincError::from(e);
                                let _ = chunk_tx.blocking_send(Err(err.clone()));
                                return Err(err);
                            }
                        }
                    }
                    if read_total == 0 {
                        let _ = pool_tx_reader.try_send(buf);
                        break;
                    }
                    buf.truncate(read_total);
                    hasher.update(&buf);
                    if chunk_tx
                        .blocking_send(Ok(DiskChunk {
                            file_index,
                            chunk_index,
                            data: buf,
                        }))
                        .is_err()
                    {
                        return Ok(file_hashes);
                    }
                    chunk_index += 1;
                }
                file_hashes.push((file_index, hasher.finalize().to_hex().to_string()));
            }
            Ok(file_hashes)
        });

        // Open parallel worker sockets (streams 1..streams) while stream 0 also carries chunks.
        let mut workers = JoinSet::new();
        for stream_id in 1..streams {
            let key = effective_key.clone();
            let shared_rx = shared_chunk_rx.clone();
            let bytes_sent = bytes_sent.clone();
            let cancel = cancel.clone();
            let cancel_notify = cancel_notify.clone();
            let on_progress = on_progress.clone();
            let pool_tx_ret = pool_tx.clone();

            let local_iface_w = local_iface.clone();

            workers.spawn(async move {
                let mut sock = connect_tuned_stream_bound(
                    peer_addr,
                    local_ip,
                    local_iface_w.as_deref(),
                    &cancel,
                    &cancel_notify,
                )
                .await?;
                let mut cipher = StreamCipher::new(&key, stream_id, Direction::SenderToReceiver)?;
                let mut join_payload = Vec::new();
                write_frame_cancellable(
                    &mut sock,
                    FrameType::StreamJoin,
                    stream_id,
                    Some(&mut cipher),
                    &mut join_payload,
                    &cancel,
                    &cancel_notify,
                )
                .await?;

                send_worker_loop(
                    &mut sock,
                    stream_id,
                    &mut cipher,
                    shared_rx,
                    pool_tx_ret,
                    bytes_sent,
                    total_bytes,
                    start,
                    chunk_size,
                    cancel.clone(),
                    cancel_notify.clone(),
                    on_progress,
                )
                .await?;

                let mut done_payload = Vec::new();
                write_frame_cancellable(
                    &mut sock,
                    FrameType::TransferDone,
                    stream_id,
                    Some(&mut cipher),
                    &mut done_payload,
                    &cancel,
                    &cancel_notify,
                )
                .await?;
                Ok::<(), ZincError>(())
            });
        }

        // Stream 0 also participates in sending chunks!
        let dummy_pool_tx = pool_tx.clone();
        let stream0_res = send_worker_loop(
            &mut ctrl_socket,
            0,
            &mut tx_cipher0,
            shared_chunk_rx.clone(),
            dummy_pool_tx,
            bytes_sent.clone(),
            total_bytes,
            start,
            chunk_size,
            cancel.clone(),
            cancel_notify.clone(),
            on_progress.clone(),
        )
        .await;

        if let Err(e) = stream0_res {
            workers.abort_all();
            return Err(e);
        }
        while let Some(res) = workers.join_next().await {
            if let Err(e) = res.map_err(|e| ZincError::Io {
                reason: e.to_string(),
            })? {
                workers.abort_all();
                return Err(e);
            }
        }

        let large_hashes = reader_handle.await.map_err(|e| ZincError::Io {
            reason: e.to_string(),
        })??;
        checksums.extend(large_hashes);
    }

    let mut hash_payload = encode_checksums(&checksums);
    write_frame_cancellable(
        &mut ctrl_socket,
        FrameType::FileChecksums,
        0,
        Some(&mut tx_cipher0),
        &mut hash_payload,
        &cancel,
        &cancel_notify,
    )
    .await?;

    let mut done_payload = Vec::new();
    write_frame_cancellable(
        &mut ctrl_socket,
        FrameType::TransferDone,
        0,
        Some(&mut tx_cipher0),
        &mut done_payload,
        &cancel,
        &cancel_notify,
    )
    .await?;

    let ack = read_frame_cancellable(
        &mut ctrl_socket,
        Some(&rx_cipher0),
        &mut control_buf,
        &cancel,
        &cancel_notify,
    )
    .await?;
    if ack.frame_type != FrameType::TransferDone {
        return Err(ZincError::Protocol {
            reason: "expected TransferDone ack from receiver".into(),
        });
    }

    let duration_ms = start.elapsed().as_millis().max(1) as u64;
    let total_sent = bytes_sent.load(Ordering::Relaxed);
    let mb_per_sec = (total_sent as f64 / 1_000_000.0) / (duration_ms as f64 / 1000.0);
    on_progress(total_sent, total_bytes, mb_per_sec);

    Ok(TransferSummary {
        files_transferred: offers.len() as u32,
        bytes_transferred: total_sent,
        duration_ms,
        mb_per_sec,
        verified: true,
    })
}

#[allow(clippy::too_many_arguments)]
async fn send_worker_loop(
    socket: &mut TcpStream,
    stream_id: u8,
    cipher: &mut StreamCipher,
    shared_rx: Arc<Mutex<mpsc::Receiver<Result<DiskChunk, ZincError>>>>,
    pool_tx: mpsc::Sender<Vec<u8>>,
    bytes_sent: Arc<AtomicU64>,
    total_bytes: u64,
    start: Instant,
    chunk_size: usize,
    cancel: Arc<AtomicBool>,
    cancel_notify: Arc<Notify>,
    on_progress: Arc<dyn Fn(u64, u64, f64) + Send + Sync>,
) -> Result<(), ZincError> {
    let mut frame_buf = Vec::with_capacity(chunk_size + 16 + TAG_LEN);
    let mut last_report = Instant::now();

    loop {
        if cancel.load(Ordering::SeqCst) {
            return Err(ZincError::Cancelled);
        }
        let next = {
            let mut rx = shared_rx.lock().await;
            tokio::select! {
                biased;
                _ = cancel_notify.notified() => return Err(ZincError::Cancelled),
                msg = rx.recv() => msg,
            }
        };
        let Some(item) = next else {
            break;
        };
        let mut chunk = item?;
        let data_len = chunk.data.len() as u64;

        frame_buf.clear();
        frame_buf.extend_from_slice(&chunk.file_index.to_be_bytes());
        frame_buf.extend_from_slice(&chunk.chunk_index.to_be_bytes());
        frame_buf.extend_from_slice(&chunk.data);

        // Return raw buffer to pool immediately after copying into frame_buf.
        chunk.data.clear();
        let _ = pool_tx.try_send(chunk.data);

        write_frame_cancellable(
            socket,
            FrameType::ChunkData,
            stream_id,
            Some(cipher),
            &mut frame_buf,
            &cancel,
            &cancel_notify,
        )
        .await?;

        let sent = bytes_sent.fetch_add(data_len, Ordering::Relaxed) + data_len;
        if last_report.elapsed().as_millis() >= 120 {
            let elapsed = start.elapsed().as_secs_f64().max(0.001);
            on_progress(sent, total_bytes, (sent as f64 / 1_000_000.0) / elapsed);
            last_report = Instant::now();
        }
    }
    Ok(())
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
    validate_tuning(streams, chunk_size_bytes)?;
    let listener = Arc::new(create_tuned_listener(bind_addr)?);
    receive_files_with_listener(
        listener,
        session_key,
        free_space_bytes,
        streams,
        chunk_size_bytes,
        state_dir,
        cancel,
        cancel_notify,
        consent_fn,
        on_progress,
    )
    .await
}

#[allow(clippy::too_many_arguments)]
pub async fn receive_files_with_listener<F>(
    listener: Arc<TcpListener>,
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
    receive_files_with_listener_auth(
        listener,
        session_key,
        free_space_bytes,
        streams,
        chunk_size_bytes,
        state_dir,
        None,
        cancel,
        cancel_notify,
        consent_fn,
        on_progress,
    )
    .await
}

#[allow(clippy::too_many_arguments)]
pub async fn receive_files_with_listener_auth<F>(
    listener: Arc<TcpListener>,
    session_key: Vec<u8>,
    free_space_bytes: u64,
    _streams: u8,
    chunk_size_bytes: u32,
    state_dir: String,
    required_pin: Option<String>,
    cancel: Arc<AtomicBool>,
    cancel_notify: Arc<Notify>,
    consent_fn: F,
    on_progress: Arc<dyn Fn(u64, u64, f64) + Send + Sync>,
) -> Result<TransferSummary, ZincError>
where
    F: FnOnce(Vec<IncomingFileOffer>) -> Vec<AcceptedFileFd> + Send + 'static,
{
    let (_, chunk_size) = validate_tuning(1, chunk_size_bytes)?;
    let mut ctrl_socket = accept_cancellable(&listener, &cancel, &cancel_notify).await?;
    let mut frame_buf = Vec::with_capacity(chunk_size + 64 + TAG_LEN);

    let active_pin = required_pin.filter(|p| !p.is_empty());
    let first_raw = read_raw_header_cancellable(&mut ctrl_socket, &cancel, &cancel_notify).await?;

    let (effective_key, rx_cipher0, mut tx_cipher0) =
        if first_raw[0] == FrameType::KeyExchangeInit as u8 {
            finish_read_frame(
                &mut ctrl_socket,
                first_raw,
                None,
                &mut frame_buf,
                &cancel,
                &cancel_notify,
            )
            .await?;
            let eph = EphemeralKeyPair::generate()?;
            let pub_bytes = *eph.public_bytes();
            let derived = eph.derive_session_key(&frame_buf)?;
            let challenge = random_challenge()?;
            let pin_flag = if active_pin.is_some() { 1u8 } else { 0u8 };

            let mut ack_payload = Vec::with_capacity(49);
            ack_payload.extend_from_slice(&pub_bytes);
            ack_payload.push(pin_flag);
            ack_payload.extend_from_slice(&challenge);
            write_frame_cancellable(
                &mut ctrl_socket,
                FrameType::KeyExchangeAck,
                0,
                None,
                &mut ack_payload,
                &cancel,
                &cancel_notify,
            )
            .await?;

            let rx = StreamCipher::new(&derived, 0, Direction::SenderToReceiver)?;
            let mut tx = StreamCipher::new(&derived, 0, Direction::ReceiverToSender)?;

            if let Some(expected) = active_pin.as_deref() {
                let pin_hdr = read_frame_cancellable(
                    &mut ctrl_socket,
                    Some(&rx),
                    &mut frame_buf,
                    &cancel,
                    &cancel_notify,
                )
                .await?;
                if pin_hdr.frame_type != FrameType::PinVerify {
                    return Err(ZincError::Protocol {
                        reason: "expected PinVerify frame".into(),
                    });
                }
                let ok = verify_pin_proof(&derived, &challenge, expected, &frame_buf);
                let mut pin_ack = vec![if ok { 1u8 } else { 0u8 }];
                write_frame_cancellable(
                    &mut ctrl_socket,
                    FrameType::PinAck,
                    0,
                    Some(&mut tx),
                    &mut pin_ack,
                    &cancel,
                    &cancel_notify,
                )
                .await?;
                if !ok {
                    return Err(ZincError::InvalidPin);
                }
            }

            let offer_hdr = read_frame_cancellable(
                &mut ctrl_socket,
                Some(&rx),
                &mut frame_buf,
                &cancel,
                &cancel_notify,
            )
            .await?;
            if offer_hdr.frame_type != FrameType::TransferOffer {
                return Err(ZincError::Protocol {
                    reason: "expected TransferOffer after key exchange".into(),
                });
            }
            (derived, rx, tx)
        } else {
            let rx = StreamCipher::new(&session_key, 0, Direction::SenderToReceiver)?;
            let mut tx = StreamCipher::new(&session_key, 0, Direction::ReceiverToSender)?;
            let offer_header = finish_read_frame(
                &mut ctrl_socket,
                first_raw,
                Some(&rx),
                &mut frame_buf,
                &cancel,
                &cancel_notify,
            )
            .await?;
            if offer_header.frame_type != FrameType::TransferOffer {
                return Err(ZincError::Protocol {
                    reason: "expected TransferOffer frame".into(),
                });
            }

            // Keep decoded offer bytes untouched across PIN challenge.
            if let Some(expected) = active_pin.as_deref() {
                let offer_snapshot = frame_buf.clone();
                let challenge = random_challenge()?;
                let mut req_payload = challenge.to_vec();
                write_frame_cancellable(
                    &mut ctrl_socket,
                    FrameType::PinRequired,
                    0,
                    Some(&mut tx),
                    &mut req_payload,
                    &cancel,
                    &cancel_notify,
                )
                .await?;

                let pin_hdr = read_frame_cancellable(
                    &mut ctrl_socket,
                    Some(&rx),
                    &mut frame_buf,
                    &cancel,
                    &cancel_notify,
                )
                .await?;
                if pin_hdr.frame_type != FrameType::PinVerify {
                    return Err(ZincError::Protocol {
                        reason: "expected PinVerify frame".into(),
                    });
                }
                let ok = verify_pin_proof(&session_key, &challenge, expected, &frame_buf);
                let mut pin_ack = vec![if ok { 1u8 } else { 0u8 }];
                write_frame_cancellable(
                    &mut ctrl_socket,
                    FrameType::PinAck,
                    0,
                    Some(&mut tx),
                    &mut pin_ack,
                    &cancel,
                    &cancel_notify,
                )
                .await?;
                if !ok {
                    return Err(ZincError::InvalidPin);
                }
                frame_buf = offer_snapshot;
            }

            (session_key, rx, tx)
        };

    let (offer_streams, offer_chunk_size, entries) = decode_offer(&frame_buf)?;
    let total_bytes: u64 = entries
        .iter()
        .fold(0u64, |acc, e| acc.saturating_add(e.size));
    validate_free_space(total_bytes, free_space_bytes)?;

    let has_large_files = entries.iter().any(|e| e.size > SMALL_FILE_PACK_THRESHOLD);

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
        let _ = write_frame_cancellable(
            &mut ctrl_socket,
            FrameType::TransferReject,
            0,
            Some(&mut tx_cipher0),
            &mut reject_payload,
            &cancel,
            &cancel_notify,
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
    write_frame_cancellable(
        &mut ctrl_socket,
        FrameType::TransferAccept,
        0,
        Some(&mut tx_cipher0),
        &mut accept_payload,
        &cancel,
        &cancel_notify,
    )
    .await?;

    // Key resume state by manifest fingerprint (paths, sizes, chunk size) so a new/different
    // transfer in the same session never collides with or skips chunks for older files.
    let mut fp_hasher = blake3::Hasher::new();
    fp_hasher.update(&offer_chunk_size.to_be_bytes());
    for e in &entries {
        fp_hasher.update(&e.file_index.to_be_bytes());
        fp_hasher.update(e.relative_path.as_bytes());
        fp_hasher.update(&e.size.to_be_bytes());
    }
    let manifest_tag = fp_hasher.finalize().to_hex()[..16].to_string();
    let mut resume_store = ResumeStore::load(&state_dir, &manifest_tag);

    let start = Instant::now();
    let bytes_received = Arc::new(AtomicU64::new(0));
    let (disk_tx, mut disk_rx) = mpsc::channel::<ReceivedWork>(DISK_QUEUE_CAPACITY);

    // Dedicated disk writer task keeps disk I/O off the Tokio network reactor.
    let writer_handle = tokio::task::spawn_blocking(move || {
        while let Some(work) = disk_rx.blocking_recv() {
            match work {
                ReceivedWork::Packed(items) => {
                    for (file_index, data) in items {
                        if let Some(file) = open_files.get_mut(&file_index) {
                            file.seek(SeekFrom::Start(0))?;
                            file.write_all(&data)?;
                            resume_store.mark_completed(file_index, 0);
                        }
                    }
                }
                ReceivedWork::Chunk {
                    file_index,
                    chunk_index,
                    data,
                } => {
                    if let Some(file) = open_files.get_mut(&file_index) {
                        let offset = (chunk_index as u64) * (offer_chunk_size as u64);
                        let already_on_disk = resume_store.is_completed(file_index, chunk_index)
                            && file
                                .metadata()
                                .map(|m| m.len() >= offset + (data.len() as u64))
                                .unwrap_or(false);
                        if !already_on_disk {
                            file.seek(SeekFrom::Start(offset))?;
                            file.write_all(&data)?;
                            resume_store.mark_completed(file_index, chunk_index);
                        }
                    }
                }
            }
        }
        Ok::<(HashMap<u32, File>, ResumeStore), ZincError>((open_files, resume_store))
    });

    // Accept parallel worker streams concurrently in a background JoinSet so Stream 0
    // enters its read loop immediately without waiting/deadlocking on accept().
    let mut acceptor_task: Option<tokio::task::JoinHandle<Result<(), ZincError>>> = None;
    let worker_tasks = Arc::new(Mutex::new(JoinSet::<Result<(), ZincError>>::new()));
    if has_large_files && offer_streams > 1 {
        let listener_w = listener.clone();
        let key_w = effective_key.clone();
        let disk_tx_w = disk_tx.clone();
        let bytes_received_w = bytes_received.clone();
        let cancel_w = cancel.clone();
        let cancel_notify_w = cancel_notify.clone();
        let on_progress_w = on_progress.clone();
        let worker_tasks_w = worker_tasks.clone();

        acceptor_task = Some(tokio::spawn(async move {
            for _ in 1..offer_streams {
                let mut sock = tokio::time::timeout(
                    std::time::Duration::from_secs(12),
                    accept_cancellable(&listener_w, &cancel_w, &cancel_notify_w),
                )
                .await
                .map_err(|_| ZincError::Io {
                    reason: "timed out waiting for parallel stream".into(),
                })??;

                let key = key_w.clone();
                let disk_tx = disk_tx_w.clone();
                let bytes_received = bytes_received_w.clone();
                let cancel = cancel_w.clone();
                let cancel_notify = cancel_notify_w.clone();
                let on_progress = on_progress_w.clone();

                worker_tasks_w.lock().await.spawn(async move {
                    let first_raw =
                        read_raw_header_cancellable(&mut sock, &cancel, &cancel_notify).await?;
                    let stream_id = first_raw[1];
                    if stream_id == 0 || stream_id >= offer_streams {
                        return Err(ZincError::Protocol {
                            reason: format!("invalid worker stream_id {stream_id}"),
                        });
                    }
                    let rx_cipher =
                        StreamCipher::new(&key, stream_id, Direction::SenderToReceiver)?;
                    let mut wbuf = Vec::with_capacity(offer_chunk_size as usize + 64 + TAG_LEN);
                    let first_hdr = finish_read_frame(
                        &mut sock,
                        first_raw,
                        Some(&rx_cipher),
                        &mut wbuf,
                        &cancel,
                        &cancel_notify,
                    )
                    .await?;
                    if first_hdr.frame_type != FrameType::StreamJoin {
                        return Err(ZincError::Protocol {
                            reason: "expected StreamJoin on worker stream".into(),
                        });
                    }

                    let mut last_report = Instant::now();
                    loop {
                        let hdr = read_frame_cancellable(
                            &mut sock,
                            Some(&rx_cipher),
                            &mut wbuf,
                            &cancel,
                            &cancel_notify,
                        )
                        .await?;
                        match hdr.frame_type {
                            FrameType::ChunkData => {
                                if wbuf.len() < 8 {
                                    return Err(ZincError::Protocol {
                                        reason: "truncated chunk header".into(),
                                    });
                                }
                                let file_index = u32::from_be_bytes(wbuf[0..4].try_into().unwrap());
                                let chunk_index =
                                    u32::from_be_bytes(wbuf[4..8].try_into().unwrap());
                                let data = wbuf[8..].to_vec();
                                let len = data.len() as u64;
                                disk_tx
                                    .send(ReceivedWork::Chunk {
                                        file_index,
                                        chunk_index,
                                        data,
                                    })
                                    .await
                                    .map_err(|_| ZincError::Io {
                                        reason: "disk writer closed".into(),
                                    })?;
                                let rec = bytes_received.fetch_add(len, Ordering::Relaxed) + len;
                                if last_report.elapsed().as_millis() >= 120 {
                                    let elapsed = start.elapsed().as_secs_f64().max(0.001);
                                    on_progress(
                                        rec,
                                        total_bytes,
                                        (rec as f64 / 1_000_000.0) / elapsed,
                                    );
                                    last_report = Instant::now();
                                }
                            }
                            FrameType::TransferDone => break,
                            _ => {
                                return Err(ZincError::Protocol {
                                    reason: "unexpected frame on worker stream".into(),
                                });
                            }
                        }
                    }
                    Ok::<(), ZincError>(())
                });
            }
            Ok(())
        }));
    }

    // Stream 0 loop
    let mut last_report = Instant::now();
    let stream0_loop: Result<(), ZincError> = async {
        loop {
            let header = read_frame_cancellable(
                &mut ctrl_socket,
                Some(&rx_cipher0),
                &mut frame_buf,
                &cancel,
                &cancel_notify,
            )
            .await?;
            match header.frame_type {
                FrameType::PackedSmallFiles => {
                    let items = decode_packed_small_files(&frame_buf)?;
                    let mut owned = Vec::with_capacity(items.len());
                    let mut batch_len = 0u64;
                    for (file_index, slice) in items {
                        batch_len += slice.len() as u64;
                        owned.push((file_index, slice.to_vec()));
                    }
                    disk_tx
                        .send(ReceivedWork::Packed(owned))
                        .await
                        .map_err(|_| ZincError::Io {
                            reason: "disk writer closed".into(),
                        })?;
                    let rec = bytes_received.fetch_add(batch_len, Ordering::Relaxed) + batch_len;
                    let elapsed = start.elapsed().as_secs_f64().max(0.001);
                    on_progress(rec, total_bytes, (rec as f64 / 1_000_000.0) / elapsed);
                }
                FrameType::ChunkData => {
                    if frame_buf.len() < 8 {
                        return Err(ZincError::Protocol {
                            reason: "truncated chunk header".into(),
                        });
                    }
                    let file_index = u32::from_be_bytes(frame_buf[0..4].try_into().unwrap());
                    let chunk_index = u32::from_be_bytes(frame_buf[4..8].try_into().unwrap());
                    let data = frame_buf[8..].to_vec();
                    let len = data.len() as u64;
                    disk_tx
                        .send(ReceivedWork::Chunk {
                            file_index,
                            chunk_index,
                            data,
                        })
                        .await
                        .map_err(|_| ZincError::Io {
                            reason: "disk writer closed".into(),
                        })?;
                    let rec = bytes_received.fetch_add(len, Ordering::Relaxed) + len;
                    if last_report.elapsed().as_millis() >= 120 {
                        let elapsed = start.elapsed().as_secs_f64().max(0.001);
                        on_progress(rec, total_bytes, (rec as f64 / 1_000_000.0) / elapsed);
                        last_report = Instant::now();
                    }
                }
                FrameType::FileChecksums => {
                    let items = decode_checksums(&frame_buf)?;
                    for (idx, hex) in items {
                        if let Some((name, _)) = expected_hashes.get(&idx).cloned() {
                            expected_hashes.insert(idx, (name, hex));
                        }
                    }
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
        }
        Ok(())
    }
    .await;

    if let Err(e) = stream0_loop {
        if let Some(h) = acceptor_task.take() {
            h.abort();
        }
        worker_tasks.lock().await.abort_all();
        return Err(e);
    }

    if let Some(h) = acceptor_task {
        if let Err(e) = h.await.map_err(|e| ZincError::Io {
            reason: e.to_string(),
        })? {
            worker_tasks.lock().await.abort_all();
            return Err(e);
        }
    }

    {
        let mut wt = worker_tasks.lock().await;
        while let Some(res) = wt.join_next().await {
            if let Err(e) = res.map_err(|e| ZincError::Io {
                reason: e.to_string(),
            })? {
                wt.abort_all();
                return Err(e);
            }
        }
    }
    drop(disk_tx);

    let (open_files, resume_store) = writer_handle.await.map_err(|e| ZincError::Io {
        reason: e.to_string(),
    })??;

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
    write_frame_cancellable(
        &mut ctrl_socket,
        FrameType::TransferDone,
        0,
        Some(&mut tx_cipher0),
        &mut done_ack,
        &cancel,
        &cancel_notify,
    )
    .await?;

    let duration_ms = start.elapsed().as_millis().max(1) as u64;
    let total_rec = bytes_received.load(Ordering::Relaxed);
    let mb_per_sec = (total_rec as f64 / 1_000_000.0) / (duration_ms as f64 / 1000.0);
    on_progress(total_rec, total_bytes, mb_per_sec);

    Ok(TransferSummary {
        files_transferred: entries.len() as u32,
        bytes_transferred: total_rec,
        duration_ms,
        mb_per_sec,
        verified: true,
    })
}
