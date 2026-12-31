pub mod crypto;
pub mod error;
pub mod protocol;
pub mod resume;
pub mod socket;
pub mod speed_test;
pub mod transfer;

use crate::error::ZincError;
use crate::protocol::PROTOCOL_VERSION;
use crate::speed_test::SpeedTestResult;
use crate::transfer::{AcceptedFileFd, IncomingFileOffer, OutgoingFileFd, TransferSummary};
use std::net::SocketAddr;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, OnceLock};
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
    let (cancel, _notify) = reset_cancel_signals();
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
        cb,
    ))
}

/// Runs an in-process localhost speed test (server + client on 127.0.0.1)
/// so users can benchmark their device's Rust engine on a single phone.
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
    let probe = std::net::TcpListener::bind("127.0.0.1:0")?;
    let addr = probe.local_addr()?;
    drop(probe);

    let (cancel, notify) = reset_cancel_signals();
    let cb = Arc::new(move |sent, total, mbps| {
        listener.on_progress(sent, total, mbps);
    });

    runtime().block_on(async move {
        let cancel_s = cancel.clone();
        let notify_s = notify.clone();
        let key_s = key.clone();
        let server_task = tokio::spawn(async move {
            speed_test::run_server(
                addr,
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
        tokio::time::sleep(std::time::Duration::from_millis(60)).await;
        let client_res = speed_test::run_client(
            addr,
            key,
            total_bytes,
            streams,
            chunk_size_bytes,
            encrypted,
            cancel,
            cb,
        )
        .await?;
        let _ = server_task.await;
        Ok(client_res)
    })
}

#[allow(clippy::too_many_arguments)]
#[uniffi::export]
pub fn send_files_with_fds(
    peer_addr: String,
    port: u16,
    session_key: Vec<u8>,
    files: Vec<OutgoingFileFd>,
    streams: u8,
    chunk_size_bytes: u32,
    state_dir: String,
    listener: Box<dyn TransferListener>,
) -> Result<TransferSummary, ZincError> {
    let addr: SocketAddr =
        format!("{peer_addr}:{port}")
            .parse()
            .map_err(|_| ZincError::InvalidArgument {
                reason: format!("invalid peer address: {peer_addr}:{port}"),
            })?;
    let (cancel, _notify) = reset_cancel_signals();
    let cb = Arc::new(move |sent, total, mbps| {
        listener.on_progress(sent, total, mbps);
    });
    runtime().block_on(transfer::send_files(
        addr,
        session_key,
        files,
        streams,
        chunk_size_bytes,
        state_dir,
        cancel,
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
    async fn loopback_speed_test_encrypted() {
        let key = crypto::generate_session_key().unwrap();
        let probe = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = probe.local_addr().unwrap();
        drop(probe);

        let key_s = key.clone();
        let cancel_s = Arc::new(AtomicBool::new(false));
        let notify_s = Arc::new(Notify::new());
        let server = tokio::spawn(async move {
            speed_test::run_server(
                addr,
                key_s,
                2,
                1024 * 1024,
                true,
                cancel_s,
                notify_s,
                Arc::new(|_, _, _| {}),
            )
            .await
        });

        tokio::time::sleep(std::time::Duration::from_millis(80)).await;
        let cancel_c = Arc::new(AtomicBool::new(false));
        let client_res = speed_test::run_client(
            addr,
            key,
            8 * 1024 * 1024,
            2,
            1024 * 1024,
            true,
            cancel_c,
            Arc::new(|_, _, _| {}),
        )
        .await
        .unwrap();

        let server_res = server.await.unwrap().unwrap();
        assert_eq!(client_res.bytes_transferred, 8 * 1024 * 1024);
        assert_eq!(server_res.bytes_transferred, 8 * 1024 * 1024);
        assert!(client_res.mb_per_sec > 0.0);
    }
}
