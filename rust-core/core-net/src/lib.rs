pub mod endpoint;
pub mod outbound;
pub mod proxy;
pub mod subscription;
pub mod tun;

use std::{sync::Arc, time::Duration};
use tokio::{
    net::TcpStream,
    task::JoinSet,
    time::{Instant, timeout},
};
use tokio_rustls::{
    TlsConnector,
    rustls::{ClientConfig, RootCertStore, pki_types::ServerName},
};

#[derive(Clone)]
pub enum Probe {
    Tcp {
        host: String,
        port: u16,
    },
    Tls {
        host: String,
        port: u16,
        server_name: String,
    },
    Http {
        url: String,
    },
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Failure {
    InvalidTarget,
    Connection,
    Timeout,
    Internal,
}

type Result = std::result::Result<u64, Failure>;

pub async fn ping_batch(probes: Vec<Probe>, parallelism: usize, deadline: Duration) -> Vec<Result> {
    // Android streams one target per available worker. A TCP connect needs
    // neither a TLS trust store nor an HTTP pool or a second Tokio task.
    if let [Probe::Tcp { host, port }] = probes.as_slice() {
        let start = Instant::now();
        let result = timeout(deadline, connect(host, *port))
            .await
            .unwrap_or(Err(Failure::Timeout))
            .map(|_| u64::try_from(start.elapsed().as_millis()).unwrap_or(u64::MAX));
        return vec![result];
    }

    let roots = RootCertStore::from_iter(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());
    // Keep ring for the Android NDK build. Revisit when ring supports post-quantum key exchange.
    #[allow(deprecated)]
    let provider = tokio_rustls::rustls::crypto::ring::default_provider();
    let Ok(builder) = ClientConfig::builder_with_provider(Arc::new(provider))
        .with_safe_default_protocol_versions()
    else {
        return vec![Err(Failure::Internal); probes.len()];
    };
    let connector = TlsConnector::from(Arc::new(
        builder.with_root_certificates(roots).with_no_client_auth(),
    ));
    let client = reqwest::Client::builder()
        .no_proxy()
        .redirect(reqwest::redirect::Policy::none())
        .build();
    let Ok(client) = client else {
        return vec![Err(Failure::Internal); probes.len()];
    };

    let size = probes.len();
    let mut pending = probes.into_iter().enumerate();
    let mut running = JoinSet::new();
    let mut results = vec![Err(Failure::Internal); size];
    for _ in 0..parallelism.clamp(1, 128).min(size) {
        let Some((index, probe)) = pending.next() else {
            break;
        };
        running.spawn(measure(
            index,
            probe,
            deadline,
            connector.clone(),
            client.clone(),
        ));
    }
    while let Some(outcome) = running.join_next().await {
        if let Ok((index, result)) = outcome {
            results[index] = result;
        }
        if let Some((index, probe)) = pending.next() {
            running.spawn(measure(
                index,
                probe,
                deadline,
                connector.clone(),
                client.clone(),
            ));
        }
    }
    results
}

async fn measure(
    index: usize,
    probe: Probe,
    deadline: Duration,
    connector: TlsConnector,
    client: reqwest::Client,
) -> (usize, Result) {
    let start = Instant::now();
    let result = timeout(deadline, async {
        match probe {
            Probe::Tcp { host, port } => {
                connect(&host, port).await?;
            }
            Probe::Tls {
                host,
                port,
                server_name,
            } => {
                let name = ServerName::try_from(server_name).map_err(|_| Failure::InvalidTarget)?;
                let socket = connect(&host, port).await?;
                connector
                    .connect(name, socket)
                    .await
                    .map_err(|_| Failure::Connection)?;
            }
            Probe::Http { url } => {
                let url = reqwest::Url::parse(&url).map_err(|_| Failure::InvalidTarget)?;
                if !matches!(url.scheme(), "http" | "https")
                    || !url.username().is_empty()
                    || url.password().is_some()
                {
                    return Err(Failure::InvalidTarget);
                }
                client
                    .head(url)
                    .send()
                    .await
                    .map_err(|_| Failure::Connection)?;
            }
        }
        Ok(u64::try_from(start.elapsed().as_millis()).unwrap_or(u64::MAX))
    })
    .await
    .unwrap_or(Err(Failure::Timeout));
    (index, result)
}

async fn connect(host: &str, port: u16) -> std::result::Result<TcpStream, Failure> {
    if port == 0 || host.is_empty() {
        return Err(Failure::InvalidTarget);
    }
    TcpStream::connect((host, port))
        .await
        .map_err(|_| Failure::Connection)
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::{
        io::{AsyncReadExt, AsyncWriteExt},
        net::TcpListener,
    };

    #[tokio::test]
    async fn batch_preserves_input_order_and_handles_local_tcp_and_http() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let http = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let url = format!("http://{}/health", http.local_addr().unwrap());
        let server = tokio::spawn(async move {
            let (mut socket, _) = http.accept().await.unwrap();
            let mut request = [0; 1024];
            let bytes = socket.read(&mut request).await.unwrap();
            assert!(request[..bytes].starts_with(b"HEAD /health "));
            socket
                .write_all(b"HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n")
                .await
                .unwrap();
        });
        let result = ping_batch(
            vec![
                Probe::Tcp {
                    host: "127.0.0.1".into(),
                    port: listener.local_addr().unwrap().port(),
                },
                Probe::Tcp {
                    host: "127.0.0.1".into(),
                    port: 0,
                },
                Probe::Http { url },
            ],
            2,
            Duration::from_secs(2),
        )
        .await;
        assert!(result[0].is_ok());
        assert_eq!(result[1], Err(Failure::InvalidTarget));
        assert!(result[2].is_ok());
        server.await.unwrap();
    }

    #[tokio::test]
    async fn concurrent_batch_handles_128_loopback_connections() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let target = Probe::Tcp {
            host: "127.0.0.1".into(),
            port: listener.local_addr().unwrap().port(),
        };
        let server = tokio::spawn(async move {
            for _ in 0..128 {
                listener.accept().await.unwrap();
            }
        });
        let results = ping_batch(vec![target; 128], 32, Duration::from_secs(2)).await;
        assert_eq!(results.len(), 128);
        assert!(results.iter().all(|result| result.is_ok()));
        server.await.unwrap();
    }

    #[tokio::test]
    async fn tls_rejects_plaintext() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let target = Probe::Tls {
            host: "127.0.0.1".into(),
            port: listener.local_addr().unwrap().port(),
            server_name: "localhost".into(),
        };
        let server = tokio::spawn(async move {
            let (mut socket, _) = listener.accept().await.unwrap();
            socket.write_all(b"HTTP/1.1 200 OK\r\n\r\n").await.unwrap();
        });
        let results = ping_batch(vec![target], 1, Duration::from_secs(2)).await;
        assert_eq!(results, vec![Err(Failure::Connection)]);
        server.await.unwrap();
    }

    #[tokio::test]
    async fn http_deadline_includes_waiting_for_response() {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let url = format!("http://{}", listener.local_addr().unwrap());
        let result = ping_batch(vec![Probe::Http { url }], 1, Duration::from_millis(75)).await;
        assert_eq!(result, vec![Err(Failure::Timeout)]);
    }
}
