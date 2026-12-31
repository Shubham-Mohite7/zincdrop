use crate::error::ZincError;
use socket2::{Domain, Protocol, Socket, Type};
use std::net::SocketAddr;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::Duration;
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::Notify;

pub const SOCKET_BUFFER_BYTES: usize = 4 * 1024 * 1024; // 4 MiB
const CONNECT_TIMEOUT: Duration = Duration::from_secs(8);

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
    if cancel.load(Ordering::SeqCst) {
        return Err(ZincError::Cancelled);
    }
    let stream = tokio::select! {
        biased;
        _ = cancel_notify.notified() => return Err(ZincError::Cancelled),
        res = tokio::time::timeout(CONNECT_TIMEOUT, TcpStream::connect(addr)) => {
            match res {
                Ok(inner) => inner?,
                Err(_) => {
                    return Err(ZincError::Io {
                        reason: format!("connection to {addr} timed out"),
                    })
                }
            }
        }
    };
    if cancel.load(Ordering::SeqCst) {
        return Err(ZincError::Cancelled);
    }
    tune_stream(&stream)?;
    Ok(stream)
}

pub fn tune_stream(stream: &TcpStream) -> Result<(), ZincError> {
    stream.set_nodelay(true)?;
    let sock_ref = socket2::SockRef::from(stream);
    let _ = sock_ref.set_recv_buffer_size(SOCKET_BUFFER_BYTES);
    let _ = sock_ref.set_send_buffer_size(SOCKET_BUFFER_BYTES);
    Ok(())
}
