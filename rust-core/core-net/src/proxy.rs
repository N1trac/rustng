//! Local SOCKS5 / CONNECT core. Accept only configurations we can execute in full.
use crate::outbound::{Outbound, connector, only};
use serde_json::Value;
use std::{
    io,
    net::{Ipv4Addr, Ipv6Addr, SocketAddr},
    sync::{
        Arc,
        atomic::{AtomicU64, Ordering::Relaxed},
    },
    time::Duration,
};
use tokio::{
    io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt},
    net::{TcpListener, TcpStream, UdpSocket},
    task::JoinSet,
    time::timeout,
};
use tokio_rustls::{TlsConnector, rustls::RootCertStore};

fn bad() -> io::Error {
    io::ErrorKind::InvalidData.into()
}

#[derive(Default)]
pub struct Meter {
    pub tx: AtomicU64,
    pub rx: AtomicU64,
}

struct Core {
    outbound: Outbound,
    tls: TlsConnector,
    meter: Arc<Meter>,
    udp: bool,
}

pub struct Server {
    listener: TcpListener,
    core: Arc<Core>,
}

fn parse(json: &str) -> Option<(u16, bool, Outbound)> {
    let v: Value = serde_json::from_str(json).ok()?;
    if !only(
        &v,
        &["inbounds", "outbounds", "stats", "policy", "log", "routing"],
    ) || v["outbounds"].as_array()?.len() != 1
        || v["inbounds"].as_array()?.len() != 1
    {
        return None;
    }
    let route = &v["routing"];
    if !route.is_null()
        && !(only(route, &["rules", "domainStrategy"])
            && route["rules"].as_array()?.is_empty()
            && (route["domainStrategy"].is_null() || route["domainStrategy"] == "AsIs"))
    {
        return None;
    }
    let policy = &v["policy"];
    if !policy.is_null()
        && !(only(policy, &["system"])
            && only(
                &policy["system"],
                &["statsOutboundUplink", "statsOutboundDownlink"],
            ))
    {
        return None;
    }
    if !v["log"].is_null() && !only(&v["log"], &["loglevel"]) {
        return None;
    }
    let i = &v["inbounds"][0];
    let s = &i["settings"];
    if !only(
        i,
        &["listen", "port", "protocol", "tag", "settings", "sniffing"],
    ) || i["listen"] != "127.0.0.1"
        || i["protocol"] != "socks"
        || !only(s, &["auth", "udp", "userLevel"])
        || !(s["auth"].is_null() || s["auth"] == "noauth")
        || !(i["sniffing"].is_null() || i["sniffing"]["enabled"] == false)
    {
        return None;
    }
    let port = u16::try_from(i["port"].as_u64()?).ok()?;
    if port == 0 {
        return None;
    }
    let udp = if s["udp"].is_null() {
        false
    } else {
        s["udp"].as_bool()?
    };
    Some((port, udp, Outbound::from_config(json)?))
}

impl Server {
    pub fn bind(json: &str, meter: Arc<Meter>) -> Option<Self> {
        let (port, udp, outbound) = parse(json)?;
        let tls = connector(RootCertStore::from_iter(
            webpki_roots::TLS_SERVER_ROOTS.iter().cloned(),
        ))?;
        let socket = std::net::TcpListener::bind((Ipv4Addr::LOCALHOST, port)).ok()?;
        socket.set_nonblocking(true).ok()?;
        Some(Self {
            listener: TcpListener::from_std(socket).ok()?,
            core: Arc::new(Core {
                outbound,
                tls,
                meter,
                udp,
            }),
        })
    }

    pub async fn run(self, stop: tokio::sync::oneshot::Receiver<()>) {
        let mut tasks = JoinSet::new();
        tokio::pin!(stop);
        loop {
            tokio::select! {
                biased;
                _=&mut stop=>break,
                _=tasks.join_next(),if !tasks.is_empty()=>(),
                incoming=self.listener.accept(),if tasks.len()<512=>match incoming {
                    Ok((socket,_))=>{tasks.spawn(serve(socket,self.core.clone()));}
                    Err(_)=>tokio::time::sleep(Duration::from_millis(100)).await,
                }
            }
        }
        drop(self.listener);
        tasks.shutdown().await;
    }
}

async fn address<R: AsyncRead + Unpin>(r: &mut R) -> io::Result<(String, u16)> {
    let host = match r.read_u8().await? {
        1 => Ipv4Addr::from(r.read_u32().await?).to_string(),
        4 => Ipv6Addr::from(r.read_u128().await?).to_string(),
        3 => {
            let mut bytes = vec![0; r.read_u8().await? as usize];
            r.read_exact(&mut bytes).await?;
            if !bytes
                .iter()
                .all(|b| b.is_ascii_alphanumeric() || b".-_".contains(b))
                || bytes.is_empty()
            {
                return Err(bad());
            }
            String::from_utf8(bytes).map_err(|_| bad())?
        }
        _ => return Err(bad()),
    };
    Ok((host, r.read_u16().await?))
}

enum Request {
    Tcp(String, u16, bool),
    Udp(String, u16),
}
async fn handshake(s: &mut TcpStream) -> io::Result<Request> {
    match s.read_u8().await? {
        5 => {
            let mut methods = vec![0; s.read_u8().await? as usize];
            s.read_exact(&mut methods).await?;
            if !methods.contains(&0) {
                s.write_all(&[5, 255]).await?;
                return Err(bad());
            }
            s.write_all(&[5, 0]).await?;
            if s.read_u8().await? != 5 {
                return Err(bad());
            }
            let cmd = s.read_u8().await?;
            if s.read_u8().await? != 0 {
                return Err(bad());
            }
            let (h, p) = address(s).await?;
            match cmd {
                1 if p != 0 => Ok(Request::Tcp(h, p, false)),
                3 => Ok(Request::Udp(h, p)),
                _ => Err(bad()),
            }
        }
        b'C' => {
            let mut data = vec![b'C'];
            while !data.ends_with(b"\r\n\r\n") {
                if data.len() >= 8192 {
                    return Err(bad());
                }
                data.push(s.read_u8().await?);
            }
            let mut headers = [httparse::EMPTY_HEADER; 64];
            let mut req = httparse::Request::new(&mut headers);
            if !req.parse(&data).map_err(|_| bad())?.is_complete() || req.method != Some("CONNECT")
            {
                return Err(bad());
            }
            let (h, p) = req.path.ok_or_else(bad)?.rsplit_once(':').ok_or_else(bad)?;
            let p = p.parse::<u16>().map_err(|_| bad())?;
            if p == 0
                || h.is_empty()
                || h.len() > 255
                || !h
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b".-_:[]".contains(&b))
            {
                return Err(bad());
            }
            Ok(Request::Tcp(h.trim_matches(['[', ']']).into(), p, true))
        }
        _ => Err(bad()),
    }
}

async fn pump<R: AsyncRead + Unpin, W: AsyncWrite + Unpin>(
    mut r: R,
    mut w: W,
    count: &AtomicU64,
) -> io::Result<()> {
    let mut buf = vec![0; 16384];
    loop {
        let n = r.read(&mut buf).await?;
        if n == 0 {
            return w.shutdown().await;
        }
        w.write_all(&buf[..n]).await?;
        w.flush().await?;
        count.fetch_add(n as u64, Relaxed);
    }
}

async fn serve(mut s: TcpStream, core: Arc<Core>) -> io::Result<()> {
    s.set_nodelay(true)?;
    let limit = Duration::from_secs(10);
    match timeout(limit, handshake(&mut s)).await?? {
        Request::Tcp(host, port, http) => {
            let upstream =
                timeout(limit, core.outbound.connect(&host, port, &core.tls, false)).await??;
            if http {
                s.write_all(b"HTTP/1.1 200 Connection Established\r\n\r\n")
                    .await?
            } else {
                s.write_all(&[5, 0, 0, 1, 127, 0, 0, 1, 0, 0]).await?
            }
            let (a, b) = s.into_split();
            let (c, d) = tokio::io::split(upstream);
            tokio::try_join!(pump(a, d, &core.meter.tx), pump(c, b, &core.meter.rx))?;
            Ok(())
        }
        Request::Udp(h, p) if core.udp && (h == "127.0.0.1" || h == "0.0.0.0") => {
            associate(s, p, core).await
        }
        _ => Err(bad()),
    }
}

async fn associate(mut s: TcpStream, port: u16, core: Arc<Core>) -> io::Result<()> {
    let socket = Arc::new(UdpSocket::bind((Ipv4Addr::LOCALHOST, 0)).await?);
    let [hi, lo] = socket.local_addr()?.port().to_be_bytes();
    s.write_all(&[5, 0, 0, 1, 127, 0, 0, 1, hi, lo]).await?;
    let mut source = port;
    let mut tasks = JoinSet::new();
    let mut channels =
        std::collections::HashMap::<Vec<u8>, tokio::sync::mpsc::Sender<Vec<u8>>>::new();
    let mut buf = vec![0; 65535];
    loop {
        tokio::select! {
            _=s.read_u8()=>return Ok(()),
            _=tasks.join_next(),if !tasks.is_empty()=>channels.retain(|_,tx|!tx.is_closed()),
            result=socket.recv_from(&mut buf)=>{
                let (n,from)=result?;
                if from.ip()!=Ipv4Addr::LOCALHOST || (source!=0 && from.port()!=source) || n<7 || buf[..3]!=[0;3] {continue}
                let mut payload=&buf[3..n];
                let Ok((host,dst))=address(&mut payload).await else {continue};
                if dst==0 || payload.is_empty(){continue}
                source=from.port();
                let key=&buf[..n-payload.len()];
                if let Some(tx)=channels.get(key) {
                    let _=tx.try_send(payload.to_vec());
                }else if tasks.len()<32{
                    let (tx,rx)=tokio::sync::mpsc::channel(8);
                    let _=tx.try_send(payload.to_vec());
                    channels.insert(key.to_vec(),tx);
                    tasks.spawn(datagrams(core.clone(),socket.clone(),from,key.to_vec(),host,dst,rx));
                }
            }
        }
    }
}

async fn datagrams(
    core: Arc<Core>,
    socket: Arc<UdpSocket>,
    from: SocketAddr,
    prefix: Vec<u8>,
    host: String,
    port: u16,
    mut rx: tokio::sync::mpsc::Receiver<Vec<u8>>,
) -> io::Result<()> {
    let stream = timeout(
        Duration::from_secs(10),
        core.outbound.connect(&host, port, &core.tls, true),
    )
    .await??;
    let (mut r, mut w) = tokio::io::split(stream);
    let vless = core.outbound.is_vless();
    let send = async {
        while let Some(data) = timeout(Duration::from_secs(60), rx.recv()).await? {
            if !vless {
                w.write_all(&prefix[3..]).await?;
            }
            w.write_u16(data.len() as u16).await?;
            if !vless {
                w.write_all(b"\r\n").await?;
            }
            w.write_all(&data).await?;
            w.flush().await?;
            core.meter.tx.fetch_add(data.len() as u64, Relaxed);
        }
        Ok(())
    };
    let receive = async {
        let mut reply = prefix.clone();
        loop {
            if !vless {
                let (peer, p) = address(&mut r).await?;
                if p != port || (host.parse::<std::net::IpAddr>().is_ok() && peer != host) {
                    return Err(bad());
                }
            }
            let n = r.read_u16().await? as usize;
            if n + prefix.len() > 65507 || (!vless && r.read_u16().await? != 0x0d0a) {
                return Err(bad());
            }
            reply.resize(prefix.len() + n, 0);
            r.read_exact(&mut reply[prefix.len()..]).await?;
            socket.send_to(&reply, from).await?;
            core.meter.rx.fetch_add(n as u64, Relaxed);
        }
    };
    tokio::select! { result=send=>result,result=receive=>result }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    use tokio_rustls::{
        TlsAcceptor,
        rustls::{ServerConfig, pki_types::PrivatePkcs8KeyDer},
    };

    fn config(protocol: &str, port: u16) -> Value {
        let mut settings = json!({"address":"127.0.0.1","port":port});
        if protocol == "vless" {
            settings["id"] = json!("00112233-4455-6677-8899-aabbccddeeff")
        } else {
            settings["password"] = json!("abc")
        }
        json!({"inbounds":[{"listen":"127.0.0.1","port":10808,"protocol":"socks","settings":{"udp":true}}],
          "outbounds":[{"tag":"proxy","protocol":protocol,"settings":settings,"streamSettings":{"network":"tcp","security":"tls","tlsSettings":{"serverName":"proxy.invalid"}}}]})
    }
    #[test]
    fn single_legacy_endpoint_only() {
        for protocol in ["vless", "trojan"] {
            let mut cfg = config(protocol, 443);
            let settings = &mut cfg["outbounds"][0]["settings"];
            let key = if protocol == "vless" {
                "vnext"
            } else {
                "servers"
            };
            let peer = if protocol == "vless" {
                serde_json::json!({"address":"localhost","port":443,"users":[{"id":settings["id"],"encryption":"none"}]})
            } else {
                settings.clone()
            };
            *settings = serde_json::json!({(key):[peer]});
            assert!(parse(&cfg.to_string()).is_some());
            cfg["outbounds"][0]["settings"][key]
                .as_array_mut()
                .unwrap()
                .push(peer);
            assert!(parse(&cfg.to_string()).is_none());
        }
    }

    #[test]
    fn refuses_unsupported_policies() {
        let base = config("vless", 443);
        assert!(parse(&base.to_string()).is_some());
        for (key, value) in [
            ("routing", json!({"rules":[{"outboundTag":"block"}]})),
            ("dns", json!({})),
            ("api", json!({})),
        ] {
            let mut cfg = base.clone();
            cfg[key] = value;
            assert!(parse(&cfg.to_string()).is_none());
        }
        for (key, value) in [
            ("listen", json!("0.0.0.0")),
            ("settings", json!({"auth":"password"})),
            ("sniffing", json!({"enabled":true})),
        ] {
            let mut cfg = base.clone();
            cfg["inbounds"][0][key] = value;
            assert!(parse(&cfg.to_string()).is_none());
        }
    }

    #[tokio::test]
    async fn relay_and_shutdown() {
        timeout(Duration::from_secs(8), async {
            let key = rcgen::generate_simple_self_signed(vec!["proxy.invalid".into()]).unwrap();
            let mut roots = RootCertStore::empty();
            roots.add(key.cert.der().clone()).unwrap();
            #[allow(deprecated)]
            let provider = tokio_rustls::rustls::crypto::ring::default_provider();
            let cfg = ServerConfig::builder_with_provider(Arc::new(provider))
                .with_safe_default_protocol_versions()
                .unwrap()
                .with_no_client_auth()
                .with_single_cert(
                    vec![key.cert.der().clone()],
                    PrivatePkcs8KeyDer::from(key.key_pair.serialize_der()).into(),
                )
                .unwrap();
            let acceptor = TlsAcceptor::from(Arc::new(cfg));
            for protocol in ["vless", "trojan"] {
                let remote = TcpListener::bind("127.0.0.1:0").await.unwrap();
                let local = TcpListener::bind("127.0.0.1:0").await.unwrap();
                let addr = local.local_addr().unwrap();
                let meter = Arc::new(Meter::default());
                let (_, udp, outbound) =
                    parse(&config(protocol, remote.local_addr().unwrap().port()).to_string())
                        .unwrap();
                let core = Arc::new(Core {
                    outbound,
                    tls: connector(roots.clone()).unwrap(),
                    meter: meter.clone(),
                    udp,
                });
                let (stop, rx) = tokio::sync::oneshot::channel();
                let job = tokio::spawn(
                    Server {
                        listener: local,
                        core,
                    }
                    .run(rx),
                );
                for mode in ["tcp", "connect", "udp", "tun"] {
                    let udp = matches!(mode, "udp" | "tun");
                    let dst = [1, 192, 0, 2, 1, 0, 53];
                    let client = async {
                        if mode == "tun" {
                            let (mut user, device) = tokio::io::duplex(8192);
                            let (tx, rx) = tokio::sync::mpsc::channel(1);
                            let options = crate::tun::Options {
                                port: addr.port(),
                                mtu: 1500,
                                credentials: None,
                                tcp_secs: 30,
                                udp_secs: 30,
                            };
                            let tunnel = tokio::spawn(crate::tun::run(device, options, rx));
                            let mut packet = Vec::new();
                            etherparse::PacketBuilder::ipv4([10, 0, 0, 2], [192, 0, 2, 1], 64)
                                .udp(1234, 53)
                                .write(&mut packet, b"ping")
                                .unwrap();
                            user.write_all(&packet).await.unwrap();
                            let mut reply = [0; 32];
                            user.read_exact(&mut reply).await.unwrap();
                            assert_eq!(&reply[12..20], &[192, 0, 2, 1, 10, 0, 0, 2]);
                            assert_eq!(&reply[28..], b"pong");
                            drop(tx);
                            tunnel.await.unwrap().unwrap();
                            return;
                        }
                        let mut s = TcpStream::connect(addr).await.unwrap();
                        if mode == "connect" {
                            s.write_all(b"CONNECT 192.0.2.1:53 HTTP/1.1\r\n\r\n")
                                .await
                                .unwrap();
                            let mut reply = [0; 39];
                            s.read_exact(&mut reply).await.unwrap();
                            assert_eq!(&reply, b"HTTP/1.1 200 Connection Established\r\n\r\n");
                        } else {
                            s.write_all(&[5, 1, 0]).await.unwrap();
                            assert_eq!(s.read_u16().await.unwrap(), 0x500);
                            let mut req = vec![5, if udp { 3 } else { 1 }, 0];
                            req.extend(if udp { [1, 0, 0, 0, 0, 0, 0] } else { dst });
                            s.write_all(&req).await.unwrap();
                            let mut reply = [0; 10];
                            s.read_exact(&mut reply).await.unwrap();
                            assert_eq!(reply[1], 0);
                            if udp {
                                let socket = UdpSocket::bind("127.0.0.1:0").await.unwrap();
                                let port = u16::from_be_bytes([reply[8], reply[9]]);
                                let mut packet = vec![0, 0, 0];
                                packet.extend(dst);
                                packet.extend(b"ping");
                                socket
                                    .send_to(&packet, (Ipv4Addr::LOCALHOST, port))
                                    .await
                                    .unwrap();
                                let mut buf = [0; 32];
                                let (n, _) = socket.recv_from(&mut buf).await.unwrap();
                                assert_eq!(&buf[..n], b"\0\0\0\x01\xc0\0\x02\x01\0\x35pong");
                                return;
                            }
                        }
                        s.write_all(b"ping").await.unwrap();
                        let mut data = [0; 4];
                        s.read_exact(&mut data).await.unwrap();
                        assert_eq!(&data, b"pong");
                    };
                    let peer = async {
                        let mut tls = acceptor
                            .accept(remote.accept().await.unwrap().0)
                            .await
                            .unwrap();
                        if protocol == "vless" {
                            let mut header = [0; 26];
                            tls.read_exact(&mut header).await.unwrap();
                            assert_eq!(header[18], if udp { 2 } else { 1 });
                            assert_eq!(&header[19..], &[0, 53, 1, 192, 0, 2, 1]);
                            tls.write_all(&[0, 0]).await.unwrap();
                        } else {
                            let mut header = [0; 68];
                            tls.read_exact(&mut header).await.unwrap();
                            assert_eq!(header[58], if udp { 3 } else { 1 });
                            assert_eq!(&header[59..66], &dst);
                            if udp {
                                let mut peer = [0; 7];
                                tls.read_exact(&mut peer).await.unwrap();
                                assert_eq!(peer, dst);
                                tls.write_all(&dst).await.unwrap();
                            }
                        }
                        if udp {
                            assert_eq!(tls.read_u16().await.unwrap(), 4);
                            tls.write_u16(4).await.unwrap();
                            if protocol == "trojan" {
                                assert_eq!(tls.read_u16().await.unwrap(), 0x0d0a);
                                tls.write_u16(0x0d0a).await.unwrap();
                            }
                        }
                        let mut payload = [0; 4];
                        tls.read_exact(&mut payload).await.unwrap();
                        assert_eq!(&payload, b"ping");
                        tls.write_all(b"pong").await.unwrap();
                        tls.shutdown().await.unwrap();
                    };
                    tokio::join!(peer, client);
                }
                assert_eq!(meter.tx.load(Relaxed), 16);
                assert_eq!(meter.rx.load(Relaxed), 16);
                stop.send(()).unwrap();
                job.await.unwrap();
                TcpListener::bind(addr).await.unwrap();
            }
        })
        .await
        .unwrap()
    }
}
