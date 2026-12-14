//! HTTPS metadata for the active connection. Always use an explicit local proxy.
use crate::Failure;
use reqwest::{Client, ClientBuilder, Proxy, Url, redirect::Policy};
use serde_json::Value;
use std::time::Duration;

const MAX_BODY: usize = 64 * 1024;

#[derive(Clone, Copy)]
pub enum Transport {
    HttpConnect,
    Socks5,
}

pub struct LocalProxy {
    pub transport: Transport,
    pub port: u16,
    pub credentials: Option<(String, String)>,
}

#[derive(Debug, PartialEq)]
pub struct Endpoint {
    pub ip: Option<String>,
    pub country: Option<String>,
}

impl LocalProxy {
    pub(crate) fn configure(&self, builder: ClientBuilder) -> Result<ClientBuilder, Failure> {
        if self.port == 0 {
            return Err(Failure::InvalidTarget);
        }
        let scheme = match self.transport {
            Transport::HttpConnect => "http",
            Transport::Socks5 => "socks5h",
        };
        let mut proxy = Proxy::all(format!("{scheme}://127.0.0.1:{}", self.port))
            .map_err(|_| Failure::InvalidTarget)?;
        if let Some((user, pass)) = &self.credentials {
            if user.is_empty()
                || pass.is_empty()
                || user.contains(':')
                || (matches!(self.transport, Transport::Socks5)
                    && (user.len() > 255 || pass.len() > 255))
            {
                return Err(Failure::InvalidTarget);
            }
            proxy = proxy.basic_auth(user, pass);
        }
        Ok(builder.no_proxy().proxy(proxy))
    }

    fn client(&self, builder: ClientBuilder) -> Result<Client, Failure> {
        self.configure(builder)?
            .https_only(true)
            .redirect(Policy::none())
            .timeout(Duration::from_secs(5))
            .user_agent("v2rayNG")
            .build()
            .map_err(|_| Failure::Internal)
    }

    pub async fn endpoint(&self, url: &str) -> Result<Endpoint, Failure> {
        fetch(self.client(Client::builder())?, url).await
    }
}

fn failure(error: reqwest::Error) -> Failure {
    if error.is_timeout() {
        Failure::Timeout
    } else {
        Failure::Connection
    }
}

async fn fetch(client: Client, url: &str) -> Result<Endpoint, Failure> {
    let url = Url::parse(url).map_err(|_| Failure::InvalidTarget)?;
    if url.scheme() != "https"
        || !url.username().is_empty()
        || url.password().is_some()
        || url.port() == Some(0)
    {
        return Err(Failure::InvalidTarget);
    }
    let mut response = client.get(url).send().await.map_err(failure)?;
    if !response.status().is_success()
        || response
            .content_length()
            .is_some_and(|n| n > MAX_BODY as u64)
    {
        return Err(Failure::Connection);
    }
    let mut body = Vec::new();
    while let Some(chunk) = response.chunk().await.map_err(failure)? {
        if chunk.len() > MAX_BODY - body.len() {
            return Err(Failure::Connection);
        }
        body.extend_from_slice(&chunk);
    }
    decode(&body)
}

fn decode(body: &[u8]) -> Result<Endpoint, Failure> {
    let json: Value = serde_json::from_slice(body).map_err(|_| Failure::Connection)?;
    let first = |paths: &[&str]| {
        paths.iter().find_map(|path| {
            let text = json.pointer(path)?.as_str()?.trim();
            (!text.is_empty()).then(|| text.to_owned())
        })
    };
    let ip = first(&["/ip", "/clientIp", "/ip_addr", "/query"]);
    let country = first(&[
        "/country_code",
        "/country",
        "/countryCode",
        "/location/country_code",
    ]);
    if ip.is_none() && country.is_none() {
        return Err(Failure::Connection);
    }
    Ok(Endpoint { ip, country })
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Arc;
    use tokio::{
        io::{AsyncRead, AsyncReadExt, AsyncWriteExt},
        net::{TcpListener, TcpStream},
    };
    use tokio_rustls::{
        TlsAcceptor,
        rustls::{ServerConfig, pki_types::PrivatePkcs8KeyDer},
    };

    async fn headers(stream: &mut (impl AsyncRead + Unpin)) -> String {
        let mut data = Vec::new();
        while !data.ends_with(b"\r\n\r\n") {
            assert!(data.len() < 4096);
            data.push(stream.read_u8().await.unwrap());
        }
        String::from_utf8(data).unwrap().to_ascii_lowercase()
    }

    async fn negotiate(socket: &mut TcpStream, transport: Transport) {
        match transport {
            Transport::HttpConnect => {
                let request = headers(socket).await;
                assert!(request.starts_with("connect exit.invalid:443 http/1.1\r\n"));
                assert!(request.contains("proxy-authorization: basic dtpw\r\n"));
                socket
                    .write_all(b"HTTP/1.1 200 Connection established\r\n\r\n")
                    .await
                    .unwrap();
            }
            Transport::Socks5 => {
                assert_eq!(socket.read_u8().await.unwrap(), 5);
                let mut methods = vec![0; socket.read_u8().await.unwrap() as usize];
                socket.read_exact(&mut methods).await.unwrap();
                assert!(methods.contains(&2));
                socket.write_all(&[5, 2]).await.unwrap();
                let mut auth = [0; 5];
                socket.read_exact(&mut auth).await.unwrap();
                assert_eq!(auth, [1, 1, b'u', 1, b'p']);
                socket.write_all(&[1, 0]).await.unwrap();
                let mut request = [0; 5];
                socket.read_exact(&mut request).await.unwrap();
                assert_eq!(request, [5, 1, 0, 3, 12]);
                let mut name = [0; 12];
                socket.read_exact(&mut name).await.unwrap();
                assert_eq!(&name, b"exit.invalid");
                assert_eq!(socket.read_u16().await.unwrap(), 443);
                socket
                    .write_all(&[5, 0, 0, 1, 127, 0, 0, 1, 0, 80])
                    .await
                    .unwrap();
            }
        }
    }

    async fn local_https(
        transport: Transport,
        trust: bool,
        reply: &'static str,
    ) -> Result<Endpoint, Failure> {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let proxy = LocalProxy {
            transport,
            port: listener.local_addr().unwrap().port(),
            credentials: Some(("u".into(), "p".into())),
        };
        let identity = rcgen::generate_simple_self_signed(vec!["exit.invalid".into()]).unwrap();
        let mut builder = Client::builder();
        if trust {
            builder = builder
                .add_root_certificate(reqwest::Certificate::from_der(identity.cert.der()).unwrap());
        }
        let client = proxy.client(builder).unwrap();
        #[allow(deprecated)]
        let provider = tokio_rustls::rustls::crypto::ring::default_provider();
        let config = ServerConfig::builder_with_provider(Arc::new(provider))
            .with_safe_default_protocol_versions()
            .unwrap()
            .with_no_client_auth()
            .with_single_cert(
                vec![identity.cert.der().clone()],
                PrivatePkcs8KeyDer::from(identity.key_pair.serialize_der()).into(),
            )
            .unwrap();
        let server = async move {
            let (mut socket, _) = listener.accept().await.unwrap();
            negotiate(&mut socket, transport).await;
            let accepted = TlsAcceptor::from(Arc::new(config)).accept(socket).await;
            if !trust {
                assert!(accepted.is_err());
                return;
            }
            let mut tls = accepted.unwrap();
            let request = headers(&mut tls).await;
            assert!(request.starts_with("get /geoip http/1.1"));
            assert!(!request.contains("authorization:"));
            tls.write_all(reply.as_bytes()).await.unwrap();
            tls.shutdown().await.unwrap();
        };
        tokio::time::timeout(Duration::from_secs(7), async {
            let (result, _) = tokio::join!(fetch(client, "https://exit.invalid/geoip"), server);
            result
        })
        .await
        .unwrap()
    }

    #[tokio::test]
    async fn both_tunnels_support_authenticated_tls() {
        let reply = "HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n{\"ip\":\"192.0.2.1\",\"country_code\":\"XX\"}";
        for transport in [Transport::HttpConnect, Transport::Socks5] {
            let info = local_https(transport, true, reply).await.unwrap();
            assert_eq!(info.ip.as_deref(), Some("192.0.2.1"));
            assert_eq!(info.country.as_deref(), Some("XX"));
        }
    }

    #[tokio::test]
    async fn rejects_invalid_certificates_redirects_and_large_bodies() {
        assert_eq!(
            local_https(Transport::HttpConnect, false, "").await,
            Err(Failure::Connection)
        );
        for reply in [
            "HTTP/1.1 302 Found\r\nLocation: http://exit.invalid/\r\n\r\n",
            "HTTP/1.1 200 OK\r\nContent-Length: 65537\r\n\r\n",
        ] {
            assert_eq!(
                local_https(Transport::Socks5, true, reply).await,
                Err(Failure::Connection)
            );
        }
    }

    #[tokio::test]
    async fn refused_tunnel_never_contacts_destination_directly() {
        let destination = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let proxy = LocalProxy {
            transport: Transport::HttpConnect,
            port: listener.local_addr().unwrap().port(),
            credentials: None,
        };
        let url = format!("https://{}/", destination.local_addr().unwrap());
        let server = async {
            let (mut socket, _) = listener.accept().await.unwrap();
            assert!(headers(&mut socket).await.starts_with("connect 127.0.0.1:"));
            socket
                .write_all(b"HTTP/1.1 403 Forbidden\r\nConnection: close\r\n\r\n")
                .await
                .unwrap();
        };
        let result = tokio::time::timeout(Duration::from_secs(3), async {
            tokio::select! {
                _=destination.accept()=>panic!("unexpected direct connection"),
                (result,_)=async{tokio::join!(proxy.endpoint(&url),server)}=>result,
            }
        })
        .await
        .unwrap();
        assert_eq!(result, Err(Failure::Connection));
    }

    #[tokio::test]
    async fn rejects_unsafe_targets_before_connect() {
        let proxy = LocalProxy {
            port: 1,
            transport: Transport::HttpConnect,
            credentials: None,
        };
        for url in [
            "http://exit.invalid",
            "https://user:pass@exit.invalid",
            "https://exit.invalid:0/",
        ] {
            assert_eq!(proxy.endpoint(url).await, Err(Failure::InvalidTarget));
        }
    }

    #[test]
    fn handles_alternate_endpoint_fields() {
        let info = decode(br#"{"ip":" ","query":"2001:db8::1","location":{"country_code":"XX"}}"#)
            .unwrap();
        assert_eq!(info.ip.as_deref(), Some("2001:db8::1"));
        assert_eq!(info.country.as_deref(), Some("XX"));
        assert!(decode(b"{}").is_err());
    }
}
