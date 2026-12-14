use std::{
    fs::File,
    io::{self, Read, Write},
    os::fd::FromRawFd,
    pin::Pin,
    task::{Context, Poll, ready},
};
use tokio::io::{AsyncRead, AsyncWrite, ReadBuf, unix::AsyncFd};

pub struct Device(AsyncFd<File>);

impl Device {
    pub fn duplicate(fd: i32) -> io::Result<Self> {
        if fd < 0 {
            return Err(io::ErrorKind::InvalidInput.into());
        }
        // SAFETY: fcntl validates the borrowed integer. Only the new descriptor
        // belongs to Rust. The service keeps its original ParcelFileDescriptor.
        let copy = unsafe { libc::fcntl(fd, libc::F_DUPFD_CLOEXEC, 0) };
        if copy < 0 {
            return Err(io::Error::last_os_error());
        }
        // SAFETY: the successful duplication above created a unique descriptor.
        let file = unsafe { File::from_raw_fd(copy) };
        // VpnService defaults to non-blocking mode. Do not mutate shared flags.
        let flags = unsafe { libc::fcntl(copy, libc::F_GETFL) };
        if flags < 0 || flags & libc::O_NONBLOCK == 0 {
            return Err(io::ErrorKind::InvalidInput.into());
        }
        // SAFETY: File owns the copy exclusively and its raw fd is stable until
        // AsyncFd deregisters it. No code closes or replaces that copy manually.
        Ok(Self(unsafe { AsyncFd::register(file)? }))
    }
}
impl AsyncRead for Device {
    fn poll_read(
        self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &mut ReadBuf<'_>,
    ) -> Poll<io::Result<()>> {
        loop {
            let mut ready = ready!(self.0.poll_read_ready(cx))?;
            if let Ok(result) = ready.try_io(|fd| fd.get_ref().read(buf.initialize_unfilled())) {
                buf.advance(result?);
                return Poll::Ready(Ok(()));
            }
        }
    }
}
impl AsyncWrite for Device {
    fn poll_write(
        self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &[u8],
    ) -> Poll<io::Result<usize>> {
        loop {
            let mut ready = ready!(self.0.poll_write_ready(cx))?;
            if let Ok(result) = ready.try_io(|fd| fd.get_ref().write(buf)) {
                return Poll::Ready(result);
            }
        }
    }
    fn poll_flush(self: Pin<&mut Self>, _: &mut Context<'_>) -> Poll<io::Result<()>> {
        Poll::Ready(Ok(()))
    }
    fn poll_shutdown(self: Pin<&mut Self>, _: &mut Context<'_>) -> Poll<io::Result<()>> {
        Poll::Ready(Ok(()))
    }
}
