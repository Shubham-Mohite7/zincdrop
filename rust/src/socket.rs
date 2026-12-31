use crate::error::ZincError;
use socket2::{Domain, Protocol, Socket, TcpKeepalive, Type};
use std::net::{IpAddr, SocketAddr};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::Duration;
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::Notify;

pub const SOCKET_BUFFER_BYTES: usize = 4 * 1024 * 1024; // 4 MiB
const ATTEMPT_CONNECT_TIMEOUT: Duration = Duration::from_secs(3);
const MAX_CONNECT_ATTEMPTS: usize = 4;

pub fn create_tuned_listener(addr: SocketAddr) -> Result<TcpListener, ZincError> {
    let domain = if addr.is_ipv6() {
        Domain::IPV6
    } else {
        Domain::IPV4
    };
    let socket = Socket::new(domain, Type::STREAM, Some(Protocol::TCP))?;
    socket.set_reuse_address(true)?;
    socket.set_tcp_nodelay(true)?;
    let _ = socket.set_recv_buffer_size(SOCKET_BUFFER_BYTES);
    let _ = socket.set_send_buffer_size(SOCKET_BUFFER_BYTES);
    socket.bind(&addr.into())?;
    socket.listen(16)?;
    socket.set_nonblocking(true)?;
    let std_listener: std::net::TcpListener = socket.into();
    Ok(TcpListener::from_std(std_listener)?)
}

pub async fn accept_cancellable(
    listener: &TcpListener,
    cancel: &Arc<AtomicBool>,
    cancel_notify: &Arc<Notify>,
) -> Result<TcpStream, ZincError> {
    if cancel.load(Ordering::SeqCst) {
        return Err(ZincError::Cancelled);
    }
    let (stream, _) = tokio::select! {
        biased;
        _ = cancel_notify.notified() => return Err(ZincError::Cancelled),
        res = listener.accept() => res?,
    };
    if cancel.load(Ordering::SeqCst) {
        return Err(ZincError::Cancelled);
    }
    tune_stream(&stream)?;
    Ok(stream)
}

pub async fn connect_tuned_stream(
    addr: SocketAddr,
    cancel: &Arc<AtomicBool>,
    cancel_notify: &Arc<Notify>,
) -> Result<TcpStream, ZincError> {
    connect_tuned_stream_bound(addr, None, None, cancel, cancel_notify).await
}

pub async fn connect_tuned_stream_bound(
    addr: SocketAddr,
    local_ip: Option<IpAddr>,
    local_iface: Option<&str>,
    cancel: &Arc<AtomicBool>,
    cancel_notify: &Arc<Notify>,
) -> Result<TcpStream, ZincError> {
    let mut last_err: Option<ZincError> = None;

    for attempt in 0..MAX_CONNECT_ATTEMPTS {
        if cancel.load(Ordering::SeqCst) {
            return Err(ZincError::Cancelled);
        }

        // First two attempts bind explicitly to the P2P interface/IP so Android netd
        // never routes 192.168.49.x over Wi-Fi or cellular. Later attempts fall back
        // to unbound routing if an OEM firmware rejects explicit interface binding.
        let use_bound = attempt < 2 && (local_ip.is_some() || local_iface.is_some());
        let try_ip = if use_bound { local_ip } else { None };
        let try_iface = if use_bound { local_iface } else { None };

        match connect_once_cancellable(addr, try_ip, try_iface, cancel, cancel_notify).await {
            Ok(stream) => {
                tune_stream(&stream)?;
                return Ok(stream);
            }
            Err(ZincError::Cancelled) => return Err(ZincError::Cancelled),
            Err(err) => {
                last_err = Some(err);
                if attempt + 1 < MAX_CONNECT_ATTEMPTS {
                    tokio::select! {
                        biased;
                        _ = cancel_notify.notified() => return Err(ZincError::Cancelled),
                        _ = tokio::time::sleep(Duration::from_millis(350)) => {}
                    }
                }
            }
        }
    }

    Err(last_err.unwrap_or_else(|| ZincError::Io {
        reason: format!("connection to {addr} timed out"),
    }))
}

async fn connect_once_cancellable(
    addr: SocketAddr,
    local_ip: Option<IpAddr>,
    local_iface: Option<&str>,
    cancel: &Arc<AtomicBool>,
    cancel_notify: &Arc<Notify>,
) -> Result<TcpStream, ZincError> {
    if cancel.load(Ordering::SeqCst) {
        return Err(ZincError::Cancelled);
    }

    let domain = if addr.is_ipv6() {
        Domain::IPV6
    } else {
        Domain::IPV4
    };
    let sock = Socket::new(domain, Type::STREAM, Some(Protocol::TCP))?;
    sock.set_nonblocking(true)?;

    #[cfg(any(target_os = "android", target_os = "linux"))]
    if let Some(iface) = local_iface.filter(|s| !s.is_empty()) {
        let _ = sock.bind_device(Some(iface.as_bytes()));
    }
    #[cfg(not(any(target_os = "android", target_os = "linux")))]
    let _ = local_iface;

    if let Some(ip) = local_ip {
        if ip.is_ipv4() == addr.is_ipv4() {
            let _ = sock.bind(&SocketAddr::new(ip, 0).into());
        }
    }

    #[cfg(unix)]
    let tokio_sock = {
        use std::os::fd::{FromRawFd, IntoRawFd};
        unsafe { tokio::net::TcpSocket::from_raw_fd(sock.into_raw_fd()) }
    };
    #[cfg(not(unix))]
    let tokio_sock = {
        let std_sock = tokio::net::TcpSocket::new_v4()?;
        drop(sock);
        std_sock
    };

    let stream = tokio::select! {
        biased;
        _ = cancel_notify.notified() => return Err(ZincError::Cancelled),
        res = tokio::time::timeout(ATTEMPT_CONNECT_TIMEOUT, tokio_sock.connect(addr)) => {
            match res {
                Ok(inner) => inner?,
                Err(_) => {
                    return Err(ZincError::Io {
                        reason: format!("connection to {addr} timed out"),
                    });
                }
            }
        }
    };
    if cancel.load(Ordering::SeqCst) {
        return Err(ZincError::Cancelled);
    }
    Ok(stream)
}

pub fn tune_stream(stream: &TcpStream) -> Result<(), ZincError> {
    stream.set_nodelay(true)?;
    let sock_ref = socket2::SockRef::from(stream);
    let _ = sock_ref.set_recv_buffer_size(SOCKET_BUFFER_BYTES);
    let _ = sock_ref.set_send_buffer_size(SOCKET_BUFFER_BYTES);
    let keepalive = TcpKeepalive::new()
        .with_time(Duration::from_secs(10))
        .with_interval(Duration::from_secs(3));
    let _ = sock_ref.set_tcp_keepalive(&keepalive);
    Ok(())
}
