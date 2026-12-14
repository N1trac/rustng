//! Android TUN to the app's local SOCKS5 listener. No direct egress.
use ipstack::{IpStack, IpStackConfig, IpStackStream};
use std::{
    io,
    net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr},
    sync::Arc,
    time::Duration,
};
use tokio::{
    io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt, copy_bidirectional},
    net::{TcpStream, UdpSocket},
    task::JoinSet,
    time::timeout,
};

#[cfg(unix)]
pub mod device;

#[derive(Clone)]
pub struct Options {
    pub port: u16,
    pub mtu: u16,
    pub credentials: Option<(String, String)>,
    pub tcp_secs: u32,
    pub udp_secs: u32,
}

fn invalid() -> io::Error {
    io::ErrorKind::InvalidData.into()
}

fn address(dst: SocketAddr) -> Vec<u8> {
    let mut bytes = Vec::with_capacity(19);
    match dst.ip() {
        IpAddr::V4(ip) => {
            bytes.push(1);
            bytes.extend(ip.octets());
        }
        IpAddr::V6(ip) => {
            bytes.push(4);
            bytes.extend(ip.octets());
        }
    }
    bytes.extend(dst.port().to_be_bytes());
    bytes
}

async fn negotiate(
    opts: &Options,
    command: u8,
    dst: SocketAddr,
) -> io::Result<(TcpStream, SocketAddr)> {
    let mut control = TcpStream::connect((Ipv4Addr::LOCALHOST, opts.port)).await?;
    control.set_nodelay(true)?;
    let method = if opts.credentials.is_some() { 2 } else { 0 };
    control.write_all(&[5, 1, method]).await?;
    let mut response = [0; 2];
    control.read_exact(&mut response).await?;
    if response != [5, method] {
        return Err(io::ErrorKind::PermissionDenied.into());
    }
    if let Some((user, pass)) = &opts.credentials {
        let mut auth = vec![1, user.len() as u8];
        auth.extend(user.as_bytes());
        auth.push(pass.len() as u8);
        auth.extend(pass.as_bytes());
        control.write_all(&auth).await?;
        control.read_exact(&mut response).await?;
        if response != [1, 0] {
            return Err(io::ErrorKind::PermissionDenied.into());
        }
    }
    let mut request = vec![5, command, 0];
    request.extend(address(dst));
    control.write_all(&request).await?;
    let mut reply = [0; 4];
    control.read_exact(&mut reply).await?;
    if reply[..3] != [5, 0, 0] {
        return Err(io::ErrorKind::ConnectionRefused.into());
    }
    let ip = match reply[3] {
        1 => IpAddr::V4(Ipv4Addr::from(control.read_u32().await?)),
        4 => IpAddr::V6(Ipv6Addr::from(control.read_u128().await?)),
        _ => return Err(invalid()),
    };
    let port = control.read_u16().await?;
    Ok((control, SocketAddr::new(ip, port)))
}

async fn udp_relay<S: AsyncRead + AsyncWrite + Unpin>(
    mut stream: S,
    peer: SocketAddr,
    opts: &Options,
) -> io::Result<()> {
    let udp = UdpSocket::bind((Ipv4Addr::LOCALHOST, 0)).await?;
    let (mut control, relay) = timeout(
        Duration::from_secs(8),
        negotiate(opts, 3, udp.local_addr()?),
    )
    .await??;
    // The local Xray inbound may report an unspecified bind address.
    if !(relay.ip().is_loopback() || relay.ip().is_unspecified()) || relay.port() == 0 {
        return Err(invalid());
    }
    udp.connect((Ipv4Addr::LOCALHOST, relay.port())).await?;
    let mut packet = vec![0; 65535];
    let mut reply = vec![0; 65535];
    let mut prefix = vec![0, 0, 0];
    prefix.extend(address(peer));
    let offset = prefix.len();
    packet[..offset].copy_from_slice(&prefix);
    loop {
        tokio::select! {
            _=control.read_u8()=>return Ok(()),
            n=stream.read(&mut packet[offset..])=>{
                let n=n?;
                if n==0{return Ok(())}
                udp.send(&packet[..offset+n]).await?;
            }
            n=udp.recv(&mut reply)=>{
                let n=n?;
                if n>offset && reply[..offset]==prefix {stream.write_all(&reply[offset..n]).await?;}
            }
            _=tokio::time::sleep(Duration::from_secs(opts.udp_secs.into()))=>return Ok(()),
        }
    }
}

async fn relay(flow: IpStackStream, opts: Arc<Options>) -> io::Result<()> {
    match flow {
        IpStackStream::Tcp(mut tcp) => {
            let (mut proxy, _) =
                timeout(Duration::from_secs(8), negotiate(&opts, 1, tcp.peer_addr())).await??;
            copy_bidirectional(&mut tcp, &mut proxy).await?;
        }
        IpStackStream::Udp(udp) => {
            let dst = udp.peer_addr();
            udp_relay(udp, dst, &opts).await?;
        }
        _ => (),
    }
    Ok(())
}

pub struct Switch {
    pub port: u16,
    pub done: std::sync::mpsc::Sender<()>,
}

pub async fn run<D: AsyncRead + AsyncWrite + Unpin + Send + 'static>(
    device: D,
    opts: Options,
    mut commands: tokio::sync::mpsc::Receiver<Switch>,
) -> io::Result<()> {
    if opts.port == 0
        || opts.tcp_secs == 0
        || opts.udp_secs == 0
        || opts
            .credentials
            .as_ref()
            .is_some_and(|(u, p)| u.is_empty() || p.is_empty() || u.len() > 255 || p.len() > 255)
    {
        return Err(invalid());
    }
    let mut conf = IpStackConfig::default();
    conf.mtu(opts.mtu).map_err(|_| invalid())?;
    conf.packet_information(false);
    conf.udp_timeout(Duration::from_secs(opts.udp_secs.into()));
    let mut tcp = ipstack::TcpConfig::default();
    tcp.timeout = Duration::from_secs(opts.tcp_secs.into());
    conf.with_tcp_config(tcp);
    let mut stack = IpStack::new(conf, device);
    let mut opts = Arc::new(opts);
    let mut flows = JoinSet::new();
    loop {
        tokio::select! {
            biased;
            command=commands.recv()=>{
                let Some(change)=command else {return Ok(())};
                // Close both TCP and UDP associations before releasing the old proxy.
                // Port zero pauses forwarding while Android replaces the listener.
                flows.shutdown().await;
                Arc::make_mut(&mut opts).port=change.port;
                let _=change.done.send(());
            }
            _=flows.join_next(),if !flows.is_empty()=>(),
            stream=stack.accept()=>{
                let flow=stream.map_err(|_|io::ErrorKind::BrokenPipe)?;
                if opts.port!=0 && flows.len()<1024 {flows.spawn(relay(flow,opts.clone()));}
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::net::TcpListener;
    fn options(port: u16) -> Options {
        Options {
            port,
            mtu: 1500,
            credentials: None,
            tcp_secs: 30,
            udp_secs: 30,
        }
    }

    #[tokio::test]
    async fn refuses_auth_downgrade() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let mut opts = options(listener.local_addr().unwrap().port());
        opts.credentials = Some(("u".into(), "p".into()));
        let server = async {
            let (mut socket, _) = listener.accept().await.unwrap();
            let mut hello = [0; 3];
            socket.read_exact(&mut hello).await.unwrap();
            assert_eq!(hello, [5, 1, 2]);
            socket.write_all(&[5, 0]).await.unwrap();
            assert_eq!(
                socket.read_u8().await.unwrap_err().kind(),
                io::ErrorKind::UnexpectedEof
            );
        };
        let (res, _) = tokio::join!(
            negotiate(&opts, 1, "[2001:db8::1]:443".parse().unwrap()),
            server
        );
        assert_eq!(res.unwrap_err().kind(), io::ErrorKind::PermissionDenied);
    }

    #[tokio::test]
    async fn tcp_handshake_and_bidirectional_payload() {
        async fn read_ip(user: &mut tokio::io::DuplexStream) -> Vec<u8> {
            let mut prefix = [0; 4];
            user.read_exact(&mut prefix).await.unwrap();
            let mut bytes = vec![0; u16::from_be_bytes([prefix[2], prefix[3]]) as usize];
            bytes[..4].copy_from_slice(&prefix);
            user.read_exact(&mut bytes[4..]).await.unwrap();
            bytes
        }
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let opts = options(listener.local_addr().unwrap().port());
        let (mut user, device) = tokio::io::duplex(8192);
        let (_tx, rx) = tokio::sync::mpsc::channel(1);
        let task = tokio::spawn(run(device, opts, rx));
        let client = async {
            let tcp = |seq| {
                etherparse::PacketBuilder::ipv4([10, 0, 0, 2], [192, 0, 2, 1], 64)
                    .tcp(1234, 443, seq, 32768)
            };
            let mut packet = Vec::new();
            tcp(42).syn().write(&mut packet, &[]).unwrap();
            user.write_all(&packet).await.unwrap();
            let reply = read_ip(&mut user).await;
            assert_eq!(reply[33] & 0x12, 0x12);
            let ack = u32::from_be_bytes(reply[24..28].try_into().unwrap()).wrapping_add(1);
            packet.clear();
            tcp(43).ack(ack).psh().write(&mut packet, b"ping").unwrap();
            user.write_all(&packet).await.unwrap();
            loop {
                let reply = read_ip(&mut user).await;
                if reply.ends_with(b"pong") {
                    break;
                }
            }
        };
        let peer = async {
            let (mut socket, _) = listener.accept().await.unwrap();
            let mut hello = [0; 3];
            socket.read_exact(&mut hello).await.unwrap();
            socket.write_all(&[5, 0]).await.unwrap();
            let mut req = [0; 10];
            socket.read_exact(&mut req).await.unwrap();
            assert_eq!(req, [5, 1, 0, 1, 192, 0, 2, 1, 1, 187]);
            socket
                .write_all(&[5, 0, 0, 1, 127, 0, 0, 1, 32, 1])
                .await
                .unwrap();
            let mut payload = [0; 4];
            socket.read_exact(&mut payload).await.unwrap();
            assert_eq!(&payload, b"ping");
            socket.write_all(b"pong").await.unwrap();
        };
        timeout(Duration::from_secs(3), async { tokio::join!(client, peer) })
            .await
            .unwrap();
        task.abort();
        assert!(task.await.unwrap_err().is_cancelled());
    }

    #[tokio::test]
    async fn udp_packet_roundtrip_through_ip_stack_and_local_proxy() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let opts = options(listener.local_addr().unwrap().port());
        let (mut user, device) = tokio::io::duplex(8192);
        let (tx, rx) = tokio::sync::mpsc::channel(1);
        let task = tokio::spawn(run(device, opts, rx));
        let mut packet = Vec::new();
        etherparse::PacketBuilder::ipv4([10, 0, 0, 2], [192, 0, 2, 1], 64)
            .udp(1234, 53)
            .write(&mut packet, b"ping")
            .unwrap();
        user.write_all(&packet).await.unwrap();
        let peer = async {
            let (mut socket, _) = listener.accept().await.unwrap();
            let mut hello = [0; 3];
            socket.read_exact(&mut hello).await.unwrap();
            assert_eq!(hello, [5, 1, 0]);
            socket.write_all(&[5, 0]).await.unwrap();
            let mut associate = [0; 10];
            socket.read_exact(&mut associate).await.unwrap();
            assert_eq!(associate[..4], [5, 3, 0, 1]);
            let relay = UdpSocket::bind("127.0.0.1:0").await.unwrap();
            let mut response = vec![5, 0, 0];
            response.extend(address(relay.local_addr().unwrap()));
            socket.write_all(&response).await.unwrap();
            let mut packet = [0; 100];
            let (n, from) = relay.recv_from(&mut packet).await.unwrap();
            assert_eq!(
                &packet[..n],
                b"\x00\x00\x00\x01\xc0\x00\x02\x01\x00\x35ping"
            );
            packet[10..14].copy_from_slice(b"pong");
            relay.send_to(&packet[..n], from).await.unwrap();
            let mut reply = [0; 128];
            let n = user.read(&mut reply).await.unwrap();
            assert_eq!(&reply[n - 4..n], b"pong");
            assert_eq!(&reply[12..20], &[192, 0, 2, 1, 10, 0, 0, 2]);
        };
        timeout(Duration::from_secs(3), peer).await.unwrap();
        let replacement = TcpListener::bind("127.0.0.1:0").await.unwrap();
        for port in [0, replacement.local_addr().unwrap().port()] {
            let (done, ack) = std::sync::mpsc::channel();
            tx.send(Switch { port, done }).await.unwrap();
            tokio::task::spawn_blocking(move || ack.recv_timeout(Duration::from_secs(1)))
                .await
                .unwrap()
                .unwrap();
        }
        // Same virtual device, same destination, new SOCKS listener.
        user.write_all(&packet).await.unwrap();
        let (mut socket, _) = timeout(Duration::from_secs(2), replacement.accept())
            .await
            .unwrap()
            .unwrap();
        let mut hello = [0; 3];
        socket.read_exact(&mut hello).await.unwrap();
        assert_eq!(hello, [5, 1, 0]);
        task.abort();
        assert!(task.await.unwrap_err().is_cancelled());
    }
}
