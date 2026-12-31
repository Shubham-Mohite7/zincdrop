use crate::crypto::{Direction, StreamCipher, TAG_LEN};
use crate::error::ZincError;
use crate::protocol::{
    finish_read_frame, read_frame_cancellable, read_raw_header_cancellable, validate_tuning,
    write_frame_cancellable, FrameType,
};
use crate::socket::{accept_cancellable, connect_tuned_stream, create_tuned_listener};
use std::net::SocketAddr;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Arc;
use std::time::Instant;
use tokio::net::TcpListener;
use tokio::sync::Notify;
use tokio::task::JoinSet;

#[derive(Debug, Clone, uniffi::Record)]
pub struct SpeedTestResult {
    pub bytes_transferred: u64,
    pub duration_ms: u64,
    pub mb_per_sec: f64,
    pub streams: u8,
    pub chunk_size_bytes: u32,
    pub encrypted: bool,
}

#[allow(clippy::too_many_arguments)]
pub async fn run_server(
    bind_addr: SocketAddr,
    session_key: Vec<u8>,
    streams: u8,
    chunk_size_bytes: u32,
    encrypted: bool,
    cancel: Arc<AtomicBool>,
    cancel_notify: Arc<Notify>,
    on_progress: Arc<dyn Fn(u64, u64, f64) + Send + Sync>,
) -> Result<SpeedTestResult, ZincError> {
    validate_tuning(streams, chunk_size_bytes)?;
    let listener = create_tuned_listener(bind_addr)?;
    run_server_with_listener(
        listener,
        session_key,
        streams,
        chunk_size_bytes,
        encrypted,
        cancel,
        cancel_notify,
        on_progress,
    )
    .await
}

#[allow(clippy::too_many_arguments)]
pub async fn run_server_with_listener(
    listener: TcpListener,
    session_key: Vec<u8>,
    streams: u8,
    chunk_size_bytes: u32,
    encrypted: bool,
    cancel: Arc<AtomicBool>,
    cancel_notify: Arc<Notify>,
    on_progress: Arc<dyn Fn(u64, u64, f64) + Send + Sync>,
) -> Result<SpeedTestResult, ZincError> {
    let (streams, chunk_size) = validate_tuning(streams, chunk_size_bytes)?;
    let total_received = Arc::new(AtomicU64::new(0));
    let start_slot: Arc<tokio::sync::Mutex<Option<Instant>>> =
        Arc::new(tokio::sync::Mutex::new(None));

    let mut tasks = JoinSet::new();
    for _ in 0..streams {
        let mut socket = accept_cancellable(&listener, &cancel, &cancel_notify).await?;
        let key = session_key.clone();
        let total_received = total_received.clone();
        let start_slot = start_slot.clone();
        let cancel = cancel.clone();
        let cancel_notify = cancel_notify.clone();
        let on_progress = on_progress.clone();

        tasks.spawn(async move {
            // Read the first raw header to determine the peer's exact stream_id.
            // Parallel TCP connects can arrive out of order across 2 or 4 streams!
            let first_raw =
                read_raw_header_cancellable(&mut socket, &cancel, &cancel_notify).await?;
            let stream_id = first_raw[1];
            if stream_id >= streams {
                return Err(ZincError::Protocol {
                    reason: format!("stream_id {stream_id} exceeds configured streams {streams}"),
                });
            }

            let cipher = if encrypted {
                Some(StreamCipher::new(
                    &key,
                    stream_id,
                    Direction::SenderToReceiver,
                )?)
            } else {
                None
            };
            let mut reply_cipher = if encrypted {
                Some(StreamCipher::new(
                    &key,
                    stream_id,
                    Direction::ReceiverToSender,
                )?)
            } else {
                None
            };

            let mut buf = Vec::with_capacity(chunk_size + TAG_LEN);
            let mut expected_total = 0u64;
            let mut last_report = Instant::now();

            let first_hdr = finish_read_frame(
                &mut socket,
                first_raw,
                cipher.as_ref(),
                &mut buf,
                &cancel,
                &cancel_notify,
            )
            .await?;
            if first_hdr.frame_type != FrameType::SpeedTestStart {
                return Err(ZincError::Protocol {
                    reason: "expected SpeedTestStart as first frame".into(),
                });
            }
            if buf.len() >= 8 {
                expected_total = u64::from_be_bytes(buf[0..8].try_into().unwrap());
            }
            {
                let mut guard = start_slot.lock().await;
                if guard.is_none() {
                    *guard = Some(Instant::now());
                }
            }

            loop {
                let header = read_frame_cancellable(
                    &mut socket,
                    cipher.as_ref(),
                    &mut buf,
                    &cancel,
                    &cancel_notify,
                )
                .await?;
                match header.frame_type {
                    FrameType::SpeedTestChunk => {
                        let received = total_received
                            .fetch_add(buf.len() as u64, Ordering::Relaxed)
                            + buf.len() as u64;
                        if last_report.elapsed().as_millis() >= 120 {
                            let elapsed = start_slot
                                .lock()
                                .await
                                .map(|s| s.elapsed().as_secs_f64())
                                .unwrap_or(0.001)
                                .max(0.001);
                            let mbps = (received as f64 / 1_000_000.0) / elapsed;
                            on_progress(received, expected_total, mbps);
                            last_report = Instant::now();
                        }
                    }
                    FrameType::SpeedTestDone => {
                        let mut ack = Vec::new();
                        write_frame_cancellable(
                            &mut socket,
                            FrameType::SpeedTestDone,
                            stream_id,
                            reply_cipher.as_mut(),
                            &mut ack,
                            &cancel,
                            &cancel_notify,
                        )
                        .await?;
                        break;
                    }
                    _ => {
                        return Err(ZincError::Protocol {
                            reason: "unexpected frame during speed test".into(),
                        });
                    }
                }
            }
            Ok::<(), ZincError>(())
        });
    }

    while let Some(res) = tasks.join_next().await {
        res.map_err(|e| ZincError::Io {
            reason: e.to_string(),
        })??;
    }

    let elapsed = start_slot
        .lock()
        .await
        .map(|s| s.elapsed())
        .unwrap_or_default();
    let duration_ms = elapsed.as_millis().max(1) as u64;
    let bytes = total_received.load(Ordering::Relaxed);
    let mb_per_sec = (bytes as f64 / 1_000_000.0) / (duration_ms as f64 / 1000.0);
    on_progress(bytes, bytes, mb_per_sec);

    Ok(SpeedTestResult {
        bytes_transferred: bytes,
        duration_ms,
        mb_per_sec,
        streams,
        chunk_size_bytes: chunk_size as u32,
        encrypted,
    })
}

#[allow(clippy::too_many_arguments)]
pub async fn run_client(
    peer_addr: SocketAddr,
    session_key: Vec<u8>,
    total_bytes: u64,
    streams: u8,
    chunk_size_bytes: u32,
    encrypted: bool,
    cancel: Arc<AtomicBool>,
    cancel_notify: Arc<Notify>,
    on_progress: Arc<dyn Fn(u64, u64, f64) + Send + Sync>,
) -> Result<SpeedTestResult, ZincError> {
    let (streams, chunk_size) = validate_tuning(streams, chunk_size_bytes)?;
    if total_bytes == 0 {
        return Err(ZincError::InvalidArgument {
            reason: "total_bytes must be greater than zero".into(),
        });
    }

    let start = Instant::now();
    let total_sent = Arc::new(AtomicU64::new(0));
    let per_stream_base = total_bytes / (streams as u64);
    let remainder = total_bytes % (streams as u64);

    let mut tasks = JoinSet::new();
    for stream_idx in 0..streams {
        let stream_bytes = per_stream_base + if stream_idx == 0 { remainder } else { 0 };
        let key = session_key.clone();
        let total_sent = total_sent.clone();
        let cancel = cancel.clone();
        let cancel_notify = cancel_notify.clone();
        let on_progress = on_progress.clone();

        tasks.spawn(async move {
            let mut socket = connect_tuned_stream(peer_addr, &cancel, &cancel_notify).await?;
            let mut cipher = if encrypted {
                Some(StreamCipher::new(
                    &key,
                    stream_idx,
                    Direction::SenderToReceiver,
                )?)
            } else {
                None
            };
            let reply_cipher = if encrypted {
                Some(StreamCipher::new(
                    &key,
                    stream_idx,
                    Direction::ReceiverToSender,
                )?)
            } else {
                None
            };

            let mut start_payload = total_bytes.to_be_bytes().to_vec();
            write_frame_cancellable(
                &mut socket,
                FrameType::SpeedTestStart,
                stream_idx,
                cipher.as_mut(),
                &mut start_payload,
                &cancel,
                &cancel_notify,
            )
            .await?;

            // Reuse a single pattern buffer per stream to minimize allocations.
            let mut pattern = vec![0xA5u8; chunk_size];
            for (i, byte) in pattern.iter_mut().enumerate() {
                *byte = (i as u8).wrapping_mul(31).wrapping_add(stream_idx);
            }
            let mut send_buf = Vec::with_capacity(chunk_size + TAG_LEN);
            let mut remaining = stream_bytes;
            let mut last_report = Instant::now();

            while remaining > 0 {
                let to_send = (remaining as usize).min(chunk_size);
                send_buf.clear();
                send_buf.extend_from_slice(&pattern[..to_send]);
                write_frame_cancellable(
                    &mut socket,
                    FrameType::SpeedTestChunk,
                    stream_idx,
                    cipher.as_mut(),
                    &mut send_buf,
                    &cancel,
                    &cancel_notify,
                )
                .await?;
                remaining -= to_send as u64;

                let sent = total_sent.fetch_add(to_send as u64, Ordering::Relaxed) + to_send as u64;
                if last_report.elapsed().as_millis() >= 120 {
                    let elapsed = start.elapsed().as_secs_f64().max(0.001);
                    let mbps = (sent as f64 / 1_000_000.0) / elapsed;
                    on_progress(sent, total_bytes, mbps);
                    last_report = Instant::now();
                }
            }

            let mut done_payload = Vec::new();
            write_frame_cancellable(
                &mut socket,
                FrameType::SpeedTestDone,
                stream_idx,
                cipher.as_mut(),
                &mut done_payload,
                &cancel,
                &cancel_notify,
            )
            .await?;

            let mut ack_buf = Vec::with_capacity(64);
            let ack_header = read_frame_cancellable(
                &mut socket,
                reply_cipher.as_ref(),
                &mut ack_buf,
                &cancel,
                &cancel_notify,
            )
            .await?;
            if ack_header.frame_type != FrameType::SpeedTestDone {
                return Err(ZincError::Protocol {
                    reason: "expected SpeedTestDone acknowledgement".into(),
                });
            }
            Ok::<(), ZincError>(())
        });
    }

    while let Some(res) = tasks.join_next().await {
        res.map_err(|e| ZincError::Io {
            reason: e.to_string(),
        })??;
    }

    let duration_ms = start.elapsed().as_millis().max(1) as u64;
    let bytes = total_sent.load(Ordering::Relaxed);
    let mb_per_sec = (bytes as f64 / 1_000_000.0) / (duration_ms as f64 / 1000.0);
    on_progress(bytes, total_bytes, mb_per_sec);

    Ok(SpeedTestResult {
        bytes_transferred: bytes,
        duration_ms,
        mb_per_sec,
        streams,
        chunk_size_bytes: chunk_size as u32,
        encrypted,
    })
}
