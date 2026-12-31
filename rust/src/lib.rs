pub mod crypto;
pub mod error;
pub mod protocol;
pub mod resume;
pub mod socket;
pub mod speed_test;
pub mod transfer;

use crate::error::ZincError;
use crate::protocol::PROTOCOL_VERSION;
use crate::socket::create_tuned_listener;
use crate::speed_test::SpeedTestResult;
use crate::transfer::{AcceptedFileFd, IncomingFileOffer, OutgoingFileFd, TransferSummary};
use std::net::{IpAddr, SocketAddr};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, OnceLock};
use tokio::net::TcpListener;
use tokio::sync::Notify;

uniffi::setup_scaffolding!();

static RUNTIME: OnceLock<tokio::runtime::Runtime> = OnceLock::new();
static ACTIVE_CANCEL: OnceLock<Arc<AtomicBool>> = OnceLock::new();
static ACTIVE_NOTIFY: OnceLock<Arc<Notify>> = OnceLock::new();

fn runtime() -> &'static tokio::runtime::Runtime {
    RUNTIME.get_or_init(|| {
        tokio::runtime::Builder::new_multi_thread()
            .enable_all()
            .worker_threads(4)
            .build()
            .expect("failed to create tokio runtime")
    })
}

fn reset_cancel_signals() -> (Arc<AtomicBool>, Arc<Notify>) {
    let flag = ACTIVE_CANCEL.get_or_init(|| Arc::new(AtomicBool::new(false)));
    flag.store(false, Ordering::SeqCst);
    let notify = ACTIVE_NOTIFY.get_or_init(|| Arc::new(Notify::new()));
    (flag.clone(), notify.clone())
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct EngineInfo {
    pub version: String,
    pub protocol_version: u16,
    pub cipher: String,
    pub hash: String,
    pub min_streams: u8,
    pub max_streams: u8,
    pub min_chunk_bytes: u32,
    pub max_chunk_bytes: u32,
}

#[uniffi::export(callback_interface)]
pub trait TransferListener: Send + Sync {
    fn on_progress(&self, bytes_transferred: u64, total_bytes: u64, mb_per_sec: f64);
}

#[uniffi::export(callback_interface)]
pub trait ReceiveConsentProvider: Send + Sync {
    fn request_accept(&self, files: Vec<IncomingFileOffer>) -> Vec<AcceptedFileFd>;
}

#[uniffi::export(callback_interface)]
pub trait PinInputProvider: Send + Sync {
    fn request_pin(&self) -> Option<String>;
}

#[uniffi::export]
pub fn engine_info() -> EngineInfo {
    EngineInfo {
        version: env!("CARGO_PKG_VERSION").to_string(),
        protocol_version: PROTOCOL_VERSION,
        cipher: "AES-256-GCM (HKDF-SHA256)".to_string(),
        hash: "BLAKE3".to_string(),
        min_streams: protocol::MIN_STREAMS,
        max_streams: protocol::MAX_STREAMS,
        min_chunk_bytes: protocol::MIN_CHUNK_SIZE,
        max_chunk_bytes: protocol::MAX_CHUNK_SIZE,
    }
}

#[uniffi::export]
pub fn generate_session_key() -> Result<Vec<u8>, ZincError> {
    crypto::generate_session_key()
}

#[uniffi::export]
pub fn sanitize_file_name(name: String) -> Result<String, ZincError> {
    protocol::sanitize_relative_path(&name)
}

#[uniffi::export]
pub fn cancel_active_transfer() {
    if let Some(flag) = ACTIVE_CANCEL.get() {
        flag.store(true, Ordering::SeqCst);
    }
    if let Some(notify) = ACTIVE_NOTIFY.get() {
        notify.notify_waiters();
    }
}

#[allow(clippy::too_many_arguments)]
#[uniffi::export]
pub fn start_speed_test_server(
    bind_addr: String,
    port: u16,
    session_key: Vec<u8>,
    streams: u8,
    chunk_size_bytes: u32,
    encrypted: bool,
    listener: Box<dyn TransferListener>,
) -> Result<SpeedTestResult, ZincError> {
    let addr: SocketAddr =
        format!("{bind_addr}:{port}")
            .parse()
            .map_err(|_| ZincError::InvalidArgument {
                reason: format!("invalid bind address: {bind_addr}:{port}"),
            })?;
    let (cancel, notify) = reset_cancel_signals();
    let cb = Arc::new(move |sent, total, mbps| {
        listener.on_progress(sent, total, mbps);
    });
    runtime().block_on(speed_test::run_server(
        addr,
        session_key,
        streams,
        chunk_size_bytes,
        encrypted,
        cancel,
        notify,
        cb,
    ))
}

#[allow(clippy::too_many_arguments)]
#[uniffi::export]
pub fn run_speed_test_client(
    peer_addr: String,
    port: u16,
    session_key: Vec<u8>,
    total_bytes: u64,
    streams: u8,
    chunk_size_bytes: u32,
    encrypted: bool,
    listener: Box<dyn TransferListener>,
) -> Result<SpeedTestResult, ZincError> {
    let addr: SocketAddr =
        format!("{peer_addr}:{port}")
            .parse()
            .map_err(|_| ZincError::InvalidArgument {
                reason: format!("invalid peer address: {peer_addr}:{port}"),
            })?;
    let (cancel, notify) = reset_cancel_signals();
    let cb = Arc::new(move |sent, total, mbps| {
        listener.on_progress(sent, total, mbps);
    });
    runtime().block_on(speed_test::run_client(
        addr,
        session_key,
        total_bytes,
        streams,
        chunk_size_bytes,
        encrypted,
        cancel,
        notify,
        cb,
    ))
}

/// Runs an in-process localhost speed test (server + client on 127.0.0.1)
/// binding the listener synchronously before starting the client (zero race conditions).
#[allow(clippy::too_many_arguments)]
#[uniffi::export]
pub fn run_loopback_speed_test(
    total_bytes: u64,
    streams: u8,
    chunk_size_bytes: u32,
    encrypted: bool,
    listener: Box<dyn TransferListener>,
) -> Result<SpeedTestResult, ZincError> {
    let key = crypto::generate_session_key()?;
    let (cancel, notify) = reset_cancel_signals();
    let cb = Arc::new(move |sent, total, mbps| {
        listener.on_progress(sent, total, mbps);
    });

    runtime().block_on(async move {
        let tcp_listener = create_tuned_listener("127.0.0.1:0".parse().unwrap())?;
        let addr = tcp_listener.local_addr()?;

        let cancel_s = cancel.clone();
        let notify_s = notify.clone();
        let key_s = key.clone();
        let server_task = tokio::spawn(async move {
            speed_test::run_server_with_listener(
                tcp_listener,
                key_s,
                streams,
                chunk_size_bytes,
                encrypted,
                cancel_s,
                notify_s,
                Arc::new(|_, _, _| {}),
            )
            .await
        });

        let client_res = speed_test::run_client(
            addr,
            key,
            total_bytes,
            streams,
            chunk_size_bytes,
            encrypted,
            cancel,
            notify,
            cb,
        )
        .await;

        if client_res.is_err() {
            server_task.abort();
        } else {
            let _ = server_task.await;
        }
        client_res
    })
}

#[derive(uniffi::Object)]
pub struct ReceiveSession {
    listener: Arc<TcpListener>,
}

#[uniffi::export]
impl ReceiveSession {
    #[uniffi::constructor]
    pub fn bind(bind_addr: String, port: u16) -> Result<Self, ZincError> {
        let addr: SocketAddr =
            format!("{bind_addr}:{port}")
                .parse()
                .map_err(|_| ZincError::InvalidArgument {
                    reason: format!("invalid bind address: {bind_addr}:{port}"),
                })?;
        let listener = runtime().block_on(async move { create_tuned_listener(addr) })?;
        Ok(Self {
            listener: Arc::new(listener),
        })
    }

    #[allow(clippy::too_many_arguments)]
    pub fn accept_next(
        &self,
        session_key: Vec<u8>,
        free_space_bytes: u64,
        streams: u8,
        chunk_size_bytes: u32,
        state_dir: String,
        required_pin: Option<String>,
        consent: Box<dyn ReceiveConsentProvider>,
        listener: Box<dyn TransferListener>,
    ) -> Result<TransferSummary, ZincError> {
        let (cancel, notify) = reset_cancel_signals();
        let cb = Arc::new(move |sent, total, mbps| {
            listener.on_progress(sent, total, mbps);
        });
        runtime().block_on(transfer::receive_files_with_listener_auth(
            self.listener.clone(),
            session_key,
            free_space_bytes,
            streams,
            chunk_size_bytes,
            state_dir,
            required_pin,
            cancel,
            notify,
            move |offers| consent.request_accept(offers),
            cb,
        ))
    }
}

#[allow(clippy::too_many_arguments)]
#[uniffi::export]
pub fn send_files_with_fds(
    peer_addr: String,
    port: u16,
    local_bind_ip: Option<String>,
    local_bind_iface: Option<String>,
    session_key: Vec<u8>,
    files: Vec<OutgoingFileFd>,
    streams: u8,
    chunk_size_bytes: u32,
    state_dir: String,
    pin_provider: Box<dyn PinInputProvider>,
    listener: Box<dyn TransferListener>,
) -> Result<TransferSummary, ZincError> {
    let addr: SocketAddr =
        format!("{peer_addr}:{port}")
            .parse()
            .map_err(|_| ZincError::InvalidArgument {
                reason: format!("invalid peer address: {peer_addr}:{port}"),
            })?;
    let parsed_local_ip: Option<IpAddr> = local_bind_ip
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .and_then(|s| s.parse::<IpAddr>().ok());
    let clean_iface = local_bind_iface
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty());

    let (cancel, notify) = reset_cancel_signals();
    let pin_arc: Arc<dyn PinInputProvider> = Arc::from(pin_provider);
    let pin_cb: Arc<dyn Fn() -> Option<String> + Send + Sync> =
        Arc::new(move || pin_arc.request_pin());
    let cb = Arc::new(move |sent, total, mbps| {
        listener.on_progress(sent, total, mbps);
    });
    runtime().block_on(transfer::send_files_with_auth(
        addr,
        parsed_local_ip,
        clean_iface,
        session_key,
        files,
        streams,
        chunk_size_bytes,
        state_dir,
        cancel,
        notify,
        Some(pin_cb),
        cb,
    ))
}

#[allow(clippy::too_many_arguments)]
#[uniffi::export]
pub fn receive_files_with_fds(
    bind_addr: String,
    port: u16,
    session_key: Vec<u8>,
    free_space_bytes: u64,
    streams: u8,
    chunk_size_bytes: u32,
    state_dir: String,
    consent: Box<dyn ReceiveConsentProvider>,
    listener: Box<dyn TransferListener>,
) -> Result<TransferSummary, ZincError> {
    let addr: SocketAddr =
        format!("{bind_addr}:{port}")
            .parse()
            .map_err(|_| ZincError::InvalidArgument {
                reason: format!("invalid bind address: {bind_addr}:{port}"),
            })?;
    let (cancel, notify) = reset_cancel_signals();
    let cb = Arc::new(move |sent, total, mbps| {
        listener.on_progress(sent, total, mbps);
    });
    runtime().block_on(transfer::receive_files(
        addr,
        session_key,
        free_space_bytes,
        streams,
        chunk_size_bytes,
        state_dir,
        cancel,
        notify,
        move |offers| consent.request_accept(offers),
        cb,
    ))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::crypto::{derive_stream_key, Direction, StreamCipher};
    use crate::protocol::{
        decode_packed_small_files, encode_packed_small_files, sanitize_relative_path,
        validate_free_space,
    };
    use std::io::{Read, Seek, SeekFrom};
    use std::os::fd::IntoRawFd;

    #[test]
    fn blocks_path_traversal_and_unsafe_names() {
        assert!(sanitize_relative_path("../secret.txt").is_err());
        assert!(sanitize_relative_path("a/../../b").is_err());
        assert!(sanitize_relative_path("/etc/passwd").is_err());
        assert!(sanitize_relative_path("foo\\bar.txt").is_err());
        assert!(sanitize_relative_path("C:evil.txt").is_err());
        assert!(sanitize_relative_path("a\0b.txt").is_err());
        assert!(sanitize_relative_path("").is_err());
        assert_eq!(
            sanitize_relative_path("photos/2026/trip.jpg").unwrap(),
            "photos/2026/trip.jpg"
        );
    }

    #[test]
    fn validates_free_space_with_margin() {
        assert!(validate_free_space(1024, 32 * 1024 * 1024).is_ok());
        assert!(validate_free_space(100 * 1024 * 1024, 50 * 1024 * 1024).is_err());
    }

    #[test]
    fn derives_distinct_keys_per_stream_and_direction() {
        let key = crypto::generate_session_key().unwrap();
        let k0_tx = derive_stream_key(&key, 0, Direction::SenderToReceiver).unwrap();
        let k0_rx = derive_stream_key(&key, 0, Direction::ReceiverToSender).unwrap();
        let k1_tx = derive_stream_key(&key, 1, Direction::SenderToReceiver).unwrap();
        assert_ne!(k0_tx, k0_rx);
        assert_ne!(k0_tx, k1_tx);
    }

    #[test]
    fn aead_roundtrip_and_tamper_detection() {
        let key = crypto::generate_session_key().unwrap();
        let mut tx = StreamCipher::new(&key, 0, Direction::SenderToReceiver).unwrap();
        let rx = StreamCipher::new(&key, 0, Direction::SenderToReceiver).unwrap();

        let aad = crypto::build_aad(1, 20, 0, 0);
        let mut buf = b"hello zincdrop".to_vec();
        let seq = tx.seal_in_place(&aad, &mut buf).unwrap();
        assert_ne!(buf.as_slice(), b"hello zincdrop");

        let mut tampered = buf.clone();
        tampered[0] ^= 0xFF;
        assert!(rx.open_in_place(seq, &aad, &mut tampered).is_err());

        let plain = rx.open_in_place(seq, &aad, &mut buf).unwrap();
        assert_eq!(plain, b"hello zincdrop");
    }

    #[test]
    fn packed_small_files_roundtrip() {
        let items = vec![(0u32, b"alpha".to_vec()), (1u32, b"beta-data".to_vec())];
        let encoded = encode_packed_small_files(&items);
        let decoded = decode_packed_small_files(&encoded).unwrap();
        assert_eq!(decoded.len(), 2);
        assert_eq!(decoded[0], (0u32, b"alpha".as_slice()));
        assert_eq!(decoded[1], (1u32, b"beta-data".as_slice()));
    }

    #[tokio::test]
    async fn loopback_speed_test_4_streams_encrypted() {
        let key = crypto::generate_session_key().unwrap();
        let listener = create_tuned_listener("127.0.0.1:0".parse().unwrap()).unwrap();
        let addr = listener.local_addr().unwrap();

        let key_s = key.clone();
        let cancel_s = Arc::new(AtomicBool::new(false));
        let notify_s = Arc::new(Notify::new());
        let server = tokio::spawn(async move {
            speed_test::run_server_with_listener(
                listener,
                key_s,
                4,
                1024 * 1024,
                true,
                cancel_s,
                notify_s,
                Arc::new(|_, _, _| {}),
            )
            .await
        });

        let cancel_c = Arc::new(AtomicBool::new(false));
        let notify_c = Arc::new(Notify::new());
        let client_res = speed_test::run_client(
            addr,
            key,
            16 * 1024 * 1024,
            4,
            1024 * 1024,
            true,
            cancel_c,
            notify_c,
            Arc::new(|_, _, _| {}),
        )
        .await
        .unwrap();

        let server_res = server.await.unwrap().unwrap();
        assert_eq!(client_res.bytes_transferred, 16 * 1024 * 1024);
        assert_eq!(server_res.bytes_transferred, 16 * 1024 * 1024);
        assert!(client_res.mb_per_sec > 0.0);
    }

    #[tokio::test]
    async fn multi_stream_file_transfer_mixed_sizes_verified() {
        let key = crypto::generate_session_key().unwrap();
        let listener = Arc::new(create_tuned_listener("127.0.0.1:0".parse().unwrap()).unwrap());
        let addr = listener.local_addr().unwrap();

        let tmp_dir = std::env::temp_dir().join("zincdrop_test_tx");
        let _ = std::fs::remove_dir_all(&tmp_dir);
        std::fs::create_dir_all(&tmp_dir).unwrap();

        // Create 1 small file (12 KB) + 1 large file (3.5 MB) to exercise packing AND multi-stream chunks.
        let src_small_path = tmp_dir.join("src_note.txt");
        let src_large_path = tmp_dir.join("src_video.bin");
        let small_bytes = vec![0x42u8; 12_345];
        let large_bytes: Vec<u8> = (0..3_500_000).map(|i| (i % 251) as u8).collect();
        std::fs::write(&src_small_path, &small_bytes).unwrap();
        std::fs::write(&src_large_path, &large_bytes).unwrap();

        let dst_small_path = tmp_dir.join("dst_note.txt");
        let dst_large_path = tmp_dir.join("dst_video.bin");
        let dst_small_clone = dst_small_path.clone();
        let dst_large_clone = dst_large_path.clone();

        let state_dir = tmp_dir.join("state").to_string_lossy().to_string();
        let key_r = key.clone();
        let cancel_r = Arc::new(AtomicBool::new(false));
        let notify_r = Arc::new(Notify::new());
        let state_r = state_dir.clone();

        let receiver = tokio::spawn(async move {
            transfer::receive_files_with_listener(
                listener,
                key_r,
                500 * 1024 * 1024,
                4,
                1024 * 1024,
                state_r,
                cancel_r,
                notify_r,
                move |offers| {
                    assert_eq!(offers.len(), 2);
                    let f0 = std::fs::OpenOptions::new()
                        .read(true)
                        .write(true)
                        .create(true)
                        .truncate(true)
                        .open(&dst_small_clone)
                        .unwrap();
                    let f1 = std::fs::OpenOptions::new()
                        .read(true)
                        .write(true)
                        .create(true)
                        .truncate(true)
                        .open(&dst_large_clone)
                        .unwrap();
                    vec![
                        AcceptedFileFd {
                            file_index: 0,
                            fd: f0.into_raw_fd(),
                        },
                        AcceptedFileFd {
                            file_index: 1,
                            fd: f1.into_raw_fd(),
                        },
                    ]
                },
                Arc::new(|_, _, _| {}),
            )
            .await
        });

        let src_f0 = std::fs::File::open(&src_small_path).unwrap();
        let src_f1 = std::fs::File::open(&src_large_path).unwrap();
        let outgoing = vec![
            OutgoingFileFd {
                fd: src_f0.into_raw_fd(),
                relative_path: "src_note.txt".into(),
                size: small_bytes.len() as u64,
            },
            OutgoingFileFd {
                fd: src_f1.into_raw_fd(),
                relative_path: "src_video.bin".into(),
                size: large_bytes.len() as u64,
            },
        ];

        let cancel_s = Arc::new(AtomicBool::new(false));
        let notify_s = Arc::new(Notify::new());
        let send_summary = transfer::send_files(
            addr,
            key,
            outgoing,
            4,
            1024 * 1024,
            state_dir,
            cancel_s,
            notify_s,
            Arc::new(|_, _, _| {}),
        )
        .await
        .unwrap();

        let recv_summary = receiver.await.unwrap().unwrap();
        assert!(send_summary.verified);
        assert!(recv_summary.verified);
        assert_eq!(recv_summary.files_transferred, 2);

        let mut got_small = Vec::new();
        let mut f_s = std::fs::File::open(&dst_small_path).unwrap();
        f_s.seek(SeekFrom::Start(0)).unwrap();
        f_s.read_to_end(&mut got_small).unwrap();
        assert_eq!(got_small, small_bytes);

        let got_large = std::fs::read(&dst_large_path).unwrap();
        assert_eq!(got_large, large_bytes);
        let _ = std::fs::remove_dir_all(&tmp_dir);
    }

    #[tokio::test]
    async fn instant_cancel_interrupts_accepting_server() {
        let key = crypto::generate_session_key().unwrap();
        let listener = create_tuned_listener("127.0.0.1:0".parse().unwrap()).unwrap();
        let cancel = Arc::new(AtomicBool::new(false));
        let notify = Arc::new(Notify::new());
        let cancel_t = cancel.clone();
        let notify_t = notify.clone();

        let srv = tokio::spawn(async move {
            speed_test::run_server_with_listener(
                listener,
                key,
                2,
                1024 * 1024,
                true,
                cancel_t,
                notify_t,
                Arc::new(|_, _, _| {}),
            )
            .await
        });

        tokio::time::sleep(std::time::Duration::from_millis(40)).await;
        cancel.store(true, Ordering::SeqCst);
        notify.notify_waiters();

        let res = tokio::time::timeout(std::time::Duration::from_millis(400), srv)
            .await
            .expect("server must abort immediately on cancel")
            .unwrap();
        assert!(matches!(res, Err(ZincError::Cancelled)));
    }

    #[tokio::test]
    async fn persistent_listener_receives_multiple_back_to_back_transfers() {
        let key = crypto::generate_session_key().unwrap();
        let listener = Arc::new(create_tuned_listener("127.0.0.1:0".parse().unwrap()).unwrap());
        let addr = listener.local_addr().unwrap();

        let tmp_dir = std::env::temp_dir().join("zincdrop_test_multi_tx");
        let _ = std::fs::remove_dir_all(&tmp_dir);
        std::fs::create_dir_all(&tmp_dir).unwrap();
        let state_dir = tmp_dir.join("state").to_string_lossy().to_string();

        let listener_r = listener.clone();
        let key_r = key.clone();
        let state_r = state_dir.clone();
        let tmp_r = tmp_dir.clone();

        let receiver = tokio::spawn(async move {
            for round in 0..2 {
                let dst = tmp_r.join(format!("recv_{round}.bin"));
                let dst_c = dst.clone();
                let cancel = Arc::new(AtomicBool::new(false));
                let notify = Arc::new(Notify::new());
                let res = transfer::receive_files_with_listener(
                    listener_r.clone(),
                    key_r.clone(),
                    500 * 1024 * 1024,
                    2,
                    1024 * 1024,
                    state_r.clone(),
                    cancel,
                    notify,
                    move |_| {
                        let f = std::fs::OpenOptions::new()
                            .read(true)
                            .write(true)
                            .create(true)
                            .truncate(true)
                            .open(&dst_c)
                            .unwrap();
                        vec![AcceptedFileFd {
                            file_index: 0,
                            fd: f.into_raw_fd(),
                        }]
                    },
                    Arc::new(|_, _, _| {}),
                )
                .await
                .unwrap();
                assert!(res.verified);
            }
        });

        for round in 0..2 {
            let src = tmp_dir.join(format!("src_{round}.bin"));
            let data: Vec<u8> = (0..1_200_000)
                .map(|i| ((i + round * 17) % 241) as u8)
                .collect();
            std::fs::write(&src, &data).unwrap();
            let f = std::fs::File::open(&src).unwrap();
            let cancel = Arc::new(AtomicBool::new(false));
            let notify = Arc::new(Notify::new());
            let summary = transfer::send_files(
                addr,
                key.clone(),
                vec![OutgoingFileFd {
                    fd: f.into_raw_fd(),
                    relative_path: format!("file_{round}.bin"),
                    size: data.len() as u64,
                }],
                2,
                1024 * 1024,
                state_dir.clone(),
                cancel,
                notify,
                Arc::new(|_, _, _| {}),
            )
            .await
            .unwrap();
            assert!(summary.verified);
            assert_eq!(
                std::fs::read(tmp_dir.join(format!("recv_{round}.bin"))).unwrap(),
                data
            );
        }

        receiver.await.unwrap();
        let _ = std::fs::remove_dir_all(&tmp_dir);
    }

    #[tokio::test]
    async fn x25519_transfer_without_qr_and_pin_security() {
        let listener = Arc::new(create_tuned_listener("127.0.0.1:0".parse().unwrap()).unwrap());
        let addr = listener.local_addr().unwrap();

        let tmp_dir = std::env::temp_dir().join("zincdrop_test_ecdh_pin");
        let _ = std::fs::remove_dir_all(&tmp_dir);
        std::fs::create_dir_all(&tmp_dir).unwrap();
        let state_dir = tmp_dir.join("state").to_string_lossy().to_string();

        let src = tmp_dir.join("secret.bin");
        let data: Vec<u8> = (0..650_000).map(|i| (i % 239) as u8).collect();
        std::fs::write(&src, &data).unwrap();
        let dst = tmp_dir.join("secret_out.bin");

        // 1. Wrong PIN must fail cleanly with InvalidPin before any file consent/write happens.
        let listener_bad = listener.clone();
        let state_bad = state_dir.clone();
        let dst_bad = dst.clone();
        let recv_bad = tokio::spawn(async move {
            transfer::receive_files_with_listener_auth(
                listener_bad,
                vec![0u8; 32],
                500 * 1024 * 1024,
                2,
                1024 * 1024,
                state_bad,
                Some("4829".to_string()),
                Arc::new(AtomicBool::new(false)),
                Arc::new(Notify::new()),
                move |_| {
                    let f = std::fs::OpenOptions::new()
                        .read(true)
                        .write(true)
                        .create(true)
                        .truncate(true)
                        .open(&dst_bad)
                        .unwrap();
                    vec![AcceptedFileFd {
                        file_index: 0,
                        fd: f.into_raw_fd(),
                    }]
                },
                Arc::new(|_, _, _| {}),
            )
            .await
        });

        let f_bad = std::fs::File::open(&src).unwrap();
        let err = transfer::send_files_with_auth(
            addr,
            None,
            None,
            Vec::new(), // Empty key => Nearby ECDH mode
            vec![OutgoingFileFd {
                fd: f_bad.into_raw_fd(),
                relative_path: "secret.bin".into(),
                size: data.len() as u64,
            }],
            2,
            1024 * 1024,
            state_dir.clone(),
            Arc::new(AtomicBool::new(false)),
            Arc::new(Notify::new()),
            Some(Arc::new(|| Some("0000".to_string()))),
            Arc::new(|_, _, _| {}),
        )
        .await
        .unwrap_err();
        assert!(matches!(err, ZincError::InvalidPin));
        assert!(matches!(
            recv_bad.await.unwrap(),
            Err(ZincError::InvalidPin)
        ));

        // 2. Correct PIN with empty session key (X25519) succeeds and matches BLAKE3.
        let listener_ok = listener.clone();
        let state_ok = state_dir.clone();
        let dst_ok = dst.clone();
        let recv_ok = tokio::spawn(async move {
            transfer::receive_files_with_listener_auth(
                listener_ok,
                vec![0u8; 32],
                500 * 1024 * 1024,
                2,
                1024 * 1024,
                state_ok,
                Some("4829".to_string()),
                Arc::new(AtomicBool::new(false)),
                Arc::new(Notify::new()),
                move |_| {
                    let f = std::fs::OpenOptions::new()
                        .read(true)
                        .write(true)
                        .create(true)
                        .truncate(true)
                        .open(&dst_ok)
                        .unwrap();
                    vec![AcceptedFileFd {
                        file_index: 0,
                        fd: f.into_raw_fd(),
                    }]
                },
                Arc::new(|_, _, _| {}),
            )
            .await
            .unwrap()
        });

        let f_ok = std::fs::File::open(&src).unwrap();
        let summary = transfer::send_files_with_auth(
            addr,
            None,
            None,
            Vec::new(),
            vec![OutgoingFileFd {
                fd: f_ok.into_raw_fd(),
                relative_path: "secret.bin".into(),
                size: data.len() as u64,
            }],
            2,
            1024 * 1024,
            state_dir,
            Arc::new(AtomicBool::new(false)),
            Arc::new(Notify::new()),
            Some(Arc::new(|| Some("4829".to_string()))),
            Arc::new(|_, _, _| {}),
        )
        .await
        .unwrap();

        let r_sum = recv_ok.await.unwrap();
        assert!(summary.verified && r_sum.verified);
        assert_eq!(std::fs::read(&dst).unwrap(), data);
        let _ = std::fs::remove_dir_all(&tmp_dir);
    }
}
