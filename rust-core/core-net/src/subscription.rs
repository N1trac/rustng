//! Bounded HTTPS retrieval for subscription workers. No URL or header logging.
use crate::{Failure, endpoint::LocalProxy};
use reqwest::{
    Client, ClientBuilder, Url,
    header::{HeaderMap, HeaderName, HeaderValue, LOCATION},
    redirect::Policy,
};
use std::{collections::HashMap, time::Duration};

const MAX_BYTES: usize = 16 * 1024 * 1024;
const METADATA: [&str; 4] = [
    "subscription-userinfo",
    "profile-title",
    "support-url",
    "profile-web-page-url",
];

pub struct Download {
    pub body: String,
    pub metadata: HashMap<String, String>,
}

fn request_headers(custom: HashMap<String, String>) -> Result<HeaderMap, Failure> {
    let mut headers = HeaderMap::new();
    for (name, value) in custom {
        let name = HeaderName::from_bytes(name.as_bytes()).map_err(|_| Failure::InvalidTarget)?;
        if matches!(
            name.as_str(),
            "host"
                | "proxy-authorization"
                | "proxy-connection"
                | "content-length"
                | "transfer-encoding"
                | "connection"
        ) {
            return Err(Failure::InvalidTarget);
        }
        let mut value = HeaderValue::from_str(&value).map_err(|_| Failure::InvalidTarget)?;
        value.set_sensitive(true);
        headers.insert(name, value);
    }
    Ok(headers)
}

fn validate(url: &Url) -> Result<(), Failure> {
    if url.scheme() != "https"
        || !url.username().is_empty()
        || url.password().is_some()
        || url.port() == Some(0)
    {
        return Err(Failure::InvalidTarget);
    }
    Ok(())
}

pub async fn fetch(
    url: String,
    agent: String,
    custom: HashMap<String, String>,
    proxy: Option<LocalProxy>,
    deadline: Duration,
) -> Result<Download, Failure> {
    let mut builder = Client::builder().no_proxy();
    if let Some(local) = proxy {
        builder = local.configure(builder)?
    }
    tokio::time::timeout(deadline, download(builder, &url, &agent, custom))
        .await
        .map_err(|_| Failure::Timeout)?
}

async fn download(
    builder: ClientBuilder,
    url: &str,
    agent: &str,
    custom: HashMap<String, String>,
) -> Result<Download, Failure> {
    let mut url = Url::parse(url).map_err(|_| Failure::InvalidTarget)?;
    let mut headers = request_headers(custom)?;
    let client = builder
        .https_only(true)
        .user_agent(agent)
        .redirect(Policy::none())
        .build()
        .map_err(|_| Failure::InvalidTarget)?;
    for _ in 0..3 {
        validate(&url)?;
        let mut response = client
            .get(url.clone())
            .headers(headers.clone())
            .send()
            .await
            .map_err(|_| Failure::Connection)?;
        if matches!(response.status().as_u16(), 301 | 302 | 303 | 307 | 308) {
            let path = response
                .headers()
                .get(LOCATION)
                .and_then(|v| v.to_str().ok())
                .ok_or(Failure::Connection)?;
            let next = url.join(path).map_err(|_| Failure::InvalidTarget)?;
            if next.origin() != url.origin() {
                headers.clear()
            }
            url = next;
            continue;
        }
        if !response.status().is_success()
            || response
                .content_length()
                .is_some_and(|n| n > MAX_BYTES as u64)
        {
            return Err(Failure::Connection);
        }
        let metadata = METADATA
            .into_iter()
            .filter_map(|name| {
                let value = response.headers().get(name)?.to_str().ok()?;
                Some((name.to_owned(), value.to_owned()))
            })
            .collect();
        let mut data = Vec::new();
        while let Some(chunk) = response.chunk().await.map_err(|_| Failure::Connection)? {
            if chunk.len() > MAX_BYTES - data.len() {
                return Err(Failure::Connection);
            }
            data.extend_from_slice(&chunk);
        }
        let body = String::from_utf8(data).map_err(|_| Failure::Connection)?;
        return Ok(Download { body, metadata });
    }
    Err(Failure::Connection)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Arc;
    use tokio::{
        io::{AsyncReadExt, AsyncWriteExt},
        net::TcpListener,
    };
    use tokio_rustls::{
        TlsAcceptor,
        rustls::{ServerConfig, pki_types::PrivatePkcs8KeyDer},
    };

    #[test]
    fn rejects_downgrades_credentials_and_header_injection() {
        for url in ["http://example.org", "https://u:p@example.org"] {
            assert!(validate(&Url::parse(url).unwrap()).is_err());
        }
        for (k, v) in [
            ("Proxy-Authorization", "secret"),
            ("X-Name", "x\r\nY: z"),
            ("Host", "other.invalid"),
        ] {
            assert!(request_headers(HashMap::from([(k.into(), v.into())])).is_err());
        }
    }

    #[tokio::test]
    async fn follows_relative_redirect_and_strips_custom_headers_on_origin_change() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let address = listener.local_addr().unwrap();
        let identity = rcgen::generate_simple_self_signed(vec![
            "first.invalid".into(),
            "second.invalid".into(),
        ])
        .unwrap();
        let builder = Client::builder()
            .no_proxy()
            .resolve("first.invalid", address)
            .resolve("second.invalid", address)
            .add_root_certificate(reqwest::Certificate::from_der(identity.cert.der()).unwrap());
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
        let acceptor = TlsAcceptor::from(Arc::new(config));
        let peer = async {
            for (i,reply) in ["302 Found\r\nLocation: /next","307 Temporary Redirect\r\nLocation: https://second.invalid/list",
                "200 OK\r\nSubscription-Userinfo: total=42\r\nProfile-Title: sample\r\nSet-Cookie: private"].iter().enumerate(){
                let (stream,_)=listener.accept().await.unwrap();
                let mut stream=acceptor.accept(stream).await.unwrap();
                let mut request=Vec::new();
                while !request.ends_with(b"\r\n\r\n"){request.push(stream.read_u8().await.unwrap());assert!(request.len()<4096)}
                let request=String::from_utf8(request).unwrap().to_ascii_lowercase();
                assert_eq!(request.contains("x-token: sample"),i<2);
                assert!(request.contains("user-agent: android-test"));
                if i==1{assert!(request.starts_with("get /next "))}
                let body=if i==2{"sample"}else{""};
                let response=format!("HTTP/1.1 {reply}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",body.len());
                stream.write_all(response.as_bytes()).await.unwrap();
                stream.shutdown().await.unwrap();
            }
        };
        let request = download(
            builder,
            "https://first.invalid/start",
            "android-test",
            HashMap::from([("X-Token".into(), "sample".into())]),
        );
        let (result, _) = tokio::time::timeout(Duration::from_secs(5), async {
            tokio::join!(request, peer)
        })
        .await
        .unwrap();
        let data = result.unwrap();
        assert_eq!(data.body, "sample");
        assert_eq!(data.metadata.len(), 2);
        assert_eq!(data.metadata["subscription-userinfo"], "total=42");
        assert_eq!(data.metadata["profile-title"], "sample");
    }
}
