//! VLESS and Trojan over authenticated TLS.
use reqwest::Url;
use serde_json::Value;
use sha2::{Digest, Sha224};
use std::{
    io,
    net::IpAddr,
    pin::Pin,
    sync::Arc,
    task::{Context, Poll, ready},
    time::Duration,
};
use tokio::{
    io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt, ReadBuf},
    net::TcpStream,
    time::{Instant, timeout},
};
use tokio_rustls::{
    TlsConnector,
    rustls::{ClientConfig, RootCertStore, pki_types::ServerName},
};
use uuid::Uuid;

enum Auth {
    Vless(Uuid),
    Trojan(String),
}

pub struct Outbound {
    host: String,
    port: u16,
    name: ServerName<'static>,
    auth: Auth,
}

pub(crate) fn only(value: &Value, fields: &[&str]) -> bool {
    value.as_object().is_some_and(|obj| {
        obj.iter()
            .all(|(field, v)| v.is_null() || fields.contains(&field.as_str()))
    })
}

impl Outbound {
    // Match the effective config, not the share URI. Unknown transport options stay on Xray.
    pub fn from_config(json: &str) -> Option<Self> {
        let cfg: Value = serde_json::from_str(json).ok()?;
        let out = cfg.get("outbounds")?.as_array()?.first()?;
        if out["tag"] != "proxy"
            || !only(
                out,
                &["tag", "protocol", "settings", "streamSettings", "mux"],
            )
            || !(out["mux"].is_null() || out["mux"]["enabled"] == false)
        {
            return None;
        }
        let raw = &out["settings"];
        // Legacy Xray profiles use a list of endpoints. Never silently pick
        // the first user or destination of a multi-endpoint configuration.
        let normalized;
        let settings = if out["protocol"] == "vless" && only(raw, &["vnext"]) {
            let [peer] = raw["vnext"].as_array()?.as_slice() else {
                return None;
            };
            if !only(peer, &["address", "port", "users"]) {
                return None;
            }
            let [user] = peer["users"].as_array()?.as_slice() else {
                return None;
            };
            if !only(user, &["id", "level", "encryption", "flow"]) {
                return None;
            }
            let mut merged = user.clone();
            merged["address"] = peer["address"].clone();
            merged["port"] = peer["port"].clone();
            normalized = merged;
            &normalized
        } else if out["protocol"] == "trojan" && only(raw, &["servers"]) {
            let [peer] = raw["servers"].as_array()?.as_slice() else {
                return None;
            };
            peer
        } else {
            raw
        };
        let stream = &out["streamSettings"];
        let tls = &stream["tlsSettings"];
        if !only(
            stream,
            &["network", "security", "tcpSettings", "tlsSettings"],
        ) || !matches!(stream["network"].as_str(), Some("tcp" | "raw"))
            || stream["security"] != "tls"
            || !only(tls, &["serverName", "allowInsecure"])
            || !matches!(tls["allowInsecure"], Value::Null | Value::Bool(false))
        {
            return None;
        }
        let tcp = &stream["tcpSettings"];
        if !tcp.is_null()
            && !(only(tcp, &["header"])
                && only(&tcp["header"], &["type"])
                && tcp["header"]["type"] == "none")
        {
            return None;
        }
        if !(settings["flow"].is_null() || settings["flow"] == "") {
            return None;
        }
        let host = settings["address"].as_str()?.to_owned();
        let port = u16::try_from(settings["port"].as_u64()?).ok()?;
        if host.is_empty() || port == 0 {
            return None;
        }
        let name =
            ServerName::try_from(tls["serverName"].as_str().unwrap_or(&host).to_owned()).ok()?;
        let auth = match out["protocol"].as_str()? {
            "vless"
                if only(
                    settings,
                    &["address", "port", "level", "id", "encryption", "flow"],
                ) && (settings["encryption"].is_null() || settings["encryption"] == "none") =>
            {
                Auth::Vless(Uuid::parse_str(settings["id"].as_str()?).ok()?)
            }
            "trojan" if only(settings, &["address", "port", "level", "password", "flow"]) => {
                let password = settings["password"].as_str()?;
                if password.is_empty() {
                    return None;
                }
                Auth::Trojan(format!("{:x}", Sha224::digest(password.as_bytes())))
            }
            _ => return None,
        };
        Some(Self {
            host,
            port,
            name,
            auth,
        })
    }

    fn header(&self, host: &str, port: u16, udp: bool) -> io::Result<Vec<u8>> {
        let mut frame = Vec::new();
        let vless = matches!(self.auth, Auth::Vless(_));
        match &self.auth {
            Auth::Vless(id) => {
                frame.push(0);
                frame.extend(id.as_bytes());
                frame.extend([0, if udp { 2 } else { 1 }]);
                frame.extend(port.to_be_bytes());
            }
            Auth::Trojan(hash) => {
                frame.extend(hash.as_bytes());
                frame.extend([13, 10, if udp { 3 } else { 1 }]);
            }
        }
        match host.parse::<IpAddr>() {
            Ok(IpAddr::V4(ip)) => {
                frame.push(1);
                frame.extend(ip.octets());
            }
            Ok(IpAddr::V6(ip)) => {
                frame.push(if vless { 3 } else { 4 });
                frame.extend(ip.octets());
            }
            Err(_) if !host.is_empty() && host.len() <= 255 && host.is_ascii() => {
                frame.extend([if vless { 2 } else { 3 }, host.len() as u8]);
                frame.extend(host.bytes());
            }
            _ => return Err(io::ErrorKind::InvalidInput.into()),
        }
        if !vless {
            frame.extend(port.to_be_bytes());
            frame.extend(b"\r\n");
        }
        Ok(frame)
    }

    pub(crate) fn is_vless(&self) -> bool {
        matches!(self.auth, Auth::Vless(_))
    }

    pub(crate) async fn connect(
        &self,
        host: &str,
        port: u16,
        tls: &TlsConnector,
        udp: bool,
    ) -> io::Result<impl AsyncRead + AsyncWrite + Unpin + use<>> {
        let header = self.header(host, port, udp)?;
        let socket = TcpStream::connect((self.host.as_str(), self.port)).await?;
        socket.set_nodelay(true)?;
        let mut stream = tls.connect(self.name.clone(), socket).await?;
        stream.write_all(&header).await?;
        Ok(Tunnel {
            inner: stream,
            prefix: if matches!(self.auth, Auth::Vless(_)) {
                Prefix::Version
            } else {
                Prefix::Skip(0)
            },
        })
    }

    async fn probe(&self, url: &Url, tls: &TlsConnector) -> io::Result<u64> {
        let host = url
            .host_str()
            .ok_or(io::ErrorKind::InvalidInput)?
            .trim_matches(['[', ']']);
        let name =
            ServerName::try_from(host.to_string()).map_err(|_| io::ErrorKind::InvalidInput)?;
        let start = Instant::now();
        let tunnel = self.connect(host, 443, tls, false).await?;
        let mut https = tls.connect(name, tunnel).await?;
        let request = format!(
            "GET {} HTTP/1.1\r\nHost: {}\r\nConnection: close\r\n\r\n",
            url.path(),
            url.host_str().unwrap()
        );
        https.write_all(request.as_bytes()).await?;
        https.flush().await?;
        let mut buf = [0; 8192];
        let mut offset = 0;
        while offset < buf.len() {
            let bytes = https.read(&mut buf[offset..]).await?;
            if bytes == 0 {
                break;
            }
            offset += bytes;
            let mut headers = [httparse::EMPTY_HEADER; 64];
            let mut response = httparse::Response::new(&mut headers);
            if response
                .parse(&buf[..offset])
                .map_err(|_| io::ErrorKind::InvalidData)?
                .is_complete()
            {
                if response.code != Some(204) {
                    break;
                }
                return Ok(start.elapsed().as_millis() as u64);
            }
        }
        Err(io::ErrorKind::InvalidData.into())
    }
}

// VLESS peers can wait for payload before sending the response header. Strip it
// on the first read, never before the tunneled client has written its ClientHello.
#[derive(Copy, Clone)]
enum Prefix {
    Version,
    Length,
    Skip(u8),
}
struct Tunnel<S> {
    inner: S,
    prefix: Prefix,
}

impl<S: AsyncRead + Unpin> AsyncRead for Tunnel<S> {
    fn poll_read(
        mut self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &mut ReadBuf<'_>,
    ) -> Poll<io::Result<()>> {
        if buf.remaining() == 0 {
            return Poll::Ready(Ok(()));
        }
        while !matches!(self.prefix, Prefix::Skip(0)) {
            let mut byte = [0];
            let mut part = ReadBuf::new(&mut byte);
            ready!(Pin::new(&mut self.inner).poll_read(cx, &mut part))?;
            if part.filled().is_empty() {
                return Poll::Ready(Err(io::ErrorKind::UnexpectedEof.into()));
            }
            self.prefix = match self.prefix {
                Prefix::Version if byte[0] == 0 => Prefix::Length,
                Prefix::Version => return Poll::Ready(Err(io::ErrorKind::InvalidData.into())),
                Prefix::Length => Prefix::Skip(byte[0]),
                Prefix::Skip(n) => Prefix::Skip(n - 1),
            };
        }
        Pin::new(&mut self.inner).poll_read(cx, buf)
    }
}
impl<S: AsyncWrite + Unpin> AsyncWrite for Tunnel<S> {
    fn poll_write(
        mut self: Pin<&mut Self>,
        cx: &mut Context<'_>,
        buf: &[u8],
    ) -> Poll<io::Result<usize>> {
        Pin::new(&mut self.inner).poll_write(cx, buf)
    }
    fn poll_flush(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        Pin::new(&mut self.inner).poll_flush(cx)
    }
    fn poll_shutdown(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        Pin::new(&mut self.inner).poll_shutdown(cx)
    }
}

pub async fn measure(json: &str, url: &str) -> Option<u64> {
    if !matches!(
        url,
        "https://www.gstatic.com/generate_204" | "https://www.google.com/generate_204"
    ) {
        return None;
    }
    let url = Url::parse(url).ok()?;
    let outbound = Outbound::from_config(json)?;
    let roots = RootCertStore::from_iter(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());
    let connector = connector(roots)?;
    timeout(Duration::from_secs(5), outbound.probe(&url, &connector))
        .await
        .ok()?
        .ok()
}

pub(crate) fn connector(roots: RootCertStore) -> Option<TlsConnector> {
    #[allow(deprecated)]
    let provider = tokio_rustls::rustls::crypto::ring::default_provider();
    let config = ClientConfig::builder_with_provider(Arc::new(provider))
        .with_safe_default_protocol_versions()
        .ok()?
        .with_root_certificates(roots)
        .with_no_client_auth();
    Some(TlsConnector::from(Arc::new(config)))
}
#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    use tokio::{io::AsyncBufReadExt, net::TcpListener};
    use tokio_rustls::{
        TlsAcceptor,
        rustls::{ServerConfig, pki_types::PrivatePkcs8KeyDer},
    };

    fn config(protocol: &str, port: u16) -> Value {
        let mut settings = json!({"address":"127.0.0.1","port":port});
        if protocol == "vless" {
            settings["id"] = json!("00112233-4455-6677-8899-aabbccddeeff");
            settings["encryption"] = json!("none");
            settings["flow"] = json!("");
        } else {
            settings["password"] = json!("abc")
        }
        json!({"outbounds":[{"protocol":protocol,"tag":"proxy","settings":settings,
            "streamSettings":{"network":"tcp","security":"tls","tcpSettings":{"header":{"type":"none"}},
            "tlsSettings":{"serverName":"proxy.invalid","allowInsecure":false}}}]})
    }

    #[test]
    fn stays_on_original_core_for_special_settings() {
        for (path, value) in [
            ("/streamSettings/security", json!("reality")),
            ("/settings/flow", json!("xtls-rprx-vision")),
            ("/streamSettings/network", json!("ws")),
            ("/streamSettings/tlsSettings/allowInsecure", json!(true)),
            ("/settings/encryption", json!("custom")),
        ] {
            let mut cfg = config("vless", 443);
            *cfg["outbounds"][0]
                .pointer_mut(path)
                .unwrap_or_else(|| panic!("{path}")) = value;
            assert!(Outbound::from_config(&cfg.to_string()).is_none());
        }
        for item in ["fingerprint", "pinnedPeerCertSha256", "echConfigList"] {
            let mut cfg = config("trojan", 443);
            cfg["outbounds"][0]["streamSettings"]["tlsSettings"][item] = json!("present");
            assert!(Outbound::from_config(&cfg.to_string()).is_none())
        }
    }

    #[tokio::test]
    async fn tls_proxy_and_inner_https() {
        let key = rcgen::generate_simple_self_signed(vec![
            "proxy.invalid".into(),
            "check.invalid".into(),
        ])
        .unwrap();
        let mut roots = RootCertStore::empty();
        roots.add(key.cert.der().clone()).unwrap();
        let client = connector(roots).unwrap();
        #[allow(deprecated)]
        let provider = tokio_rustls::rustls::crypto::ring::default_provider();
        let server = ServerConfig::builder_with_provider(Arc::new(provider))
            .with_safe_default_protocol_versions()
            .unwrap()
            .with_no_client_auth()
            .with_single_cert(
                vec![key.cert.der().clone()],
                PrivatePkcs8KeyDer::from(key.key_pair.serialize_der()).into(),
            )
            .unwrap();
        let acceptor = TlsAcceptor::from(Arc::new(server));
        for protocol in ["vless", "trojan"] {
            let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
            let outbound = Outbound::from_config(
                &config(protocol, listener.local_addr().unwrap().port()).to_string(),
            )
            .unwrap();
            let url = Url::parse("https://check.invalid/generate_204").unwrap();
            let peer = async {
                let (socket, _) = listener.accept().await.unwrap();
                let mut stream = acceptor.accept(socket).await.unwrap();
                let expected = if protocol == "vless" {
                    b"\x00\x00\x11\x22\x33\x44\x55\x66\x77\x88\x99\xaa\xbb\xcc\xdd\xee\xff\x00\x01\x01\xbb\x02\x0dcheck.invalid".as_slice()
                } else {
                    b"23097d223405d8228642a477bda255b32aadbce4bda0b3f7e36c9da7\r\n\x01\x03\x0dcheck.invalid\x01\xbb\r\n".as_slice()
                };
                let mut header = vec![0; expected.len()];
                stream.read_exact(&mut header).await.unwrap();
                assert_eq!(header, expected);
                if protocol == "vless" {
                    stream.write_all(&[0]).await.unwrap();
                    stream.flush().await.unwrap();
                    stream.write_all(&[2, 0x10, 0]).await.unwrap();
                    stream.flush().await.unwrap();
                }
                let mut tunnel = tokio::io::BufReader::new(acceptor.accept(stream).await.unwrap());
                let mut request = String::new();
                tunnel.read_line(&mut request).await.unwrap();
                assert_eq!(request, "GET /generate_204 HTTP/1.1\r\n");
                tunnel
                    .write_all(b"HTTP/1.1 204 No Content\r\n\r\n")
                    .await
                    .unwrap();
                tunnel.flush().await.unwrap();
            };
            timeout(Duration::from_secs(3), async {
                let (result, _) = tokio::join!(outbound.probe(&url, &client), peer);
                result.unwrap();
            })
            .await
            .unwrap();
        }
    }
}
