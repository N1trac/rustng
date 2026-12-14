use std::{sync::OnceLock, time::Duration};
use tokio::runtime::Runtime;

uniffi::setup_scaffolding!();

/// Evaluate an Android rule snapshot without DNS, network requests or profile writes.
#[uniffi::export]
pub fn evaluate_route(
    rules: String,
    target: String,
    assets: String,
    cache: String,
) -> Result<String, BridgeError> {
    use core_router::matcher::{Databases, Router};
    use std::path::Path;
    let router = Router::parse(&rules).map_err(|_| BridgeError::InvalidRoute)?;
    let target = serde_json::from_str(&target).map_err(|_| BridgeError::InvalidRoute)?;
    let open = |name: &str, ip: bool| {
        if assets.is_empty() || cache.is_empty() {
            return None;
        }
        core_router::geo::GeoIndex::open(
            &Path::new(&assets).join(name),
            &Path::new(&cache).join(format!("{name}.fst")),
            ip,
        )
        .ok()
    };
    let site = open("geosite.dat", false);
    let ip = open("geoip.dat", true);
    let private = open("geoip-only-cn-private.dat", true);
    let db = Databases {
        site: site.as_ref(),
        ip: ip.as_ref(),
        private: private.as_ref(),
    };
    serde_json::to_string(&router.decide(&target, &db)).map_err(|_| BridgeError::Internal)
}

#[uniffi::export]
pub fn prepare_geo_index(source: String, cache: String, ip: bool) -> bool {
    core_router::geo::GeoIndex::prepare(source.as_ref(), cache.as_ref(), ip).is_ok()
}

/// Never build on the connection path. Missing or stale snapshots skip diagnostics.
#[uniffi::export]
pub fn missing_geo_tags(
    source: String,
    cache: String,
    ip: bool,
    tags: Vec<String>,
) -> Option<Vec<String>> {
    let index = core_router::geo::GeoIndex::open(source.as_ref(), cache.as_ref(), ip).ok()?;
    Some(tags.into_iter().filter(|tag| !index.has(tag)).collect())
}

#[uniffi::export]
pub fn compile_routing_rules(json: String, geo_file: String) -> Result<String, BridgeError> {
    core_router::compile_rules(&json, &geo_file).map_err(|_| BridgeError::InvalidRoute)
}

#[uniffi::export]
pub fn decode_subscription(body: String) -> Option<String> {
    core_parser::decode_subscription(&body)
}

#[uniffi::export]
pub fn plan_dns(
    rules: String,
    remote: Vec<String>,
    domestic: Vec<String>,
) -> Result<String, BridgeError> {
    let rules: Vec<core_router::DomainRule> =
        serde_json::from_str(&rules).map_err(|_| BridgeError::InvalidLink)?;
    serde_json::to_string(&core_router::dns_routes(&rules, &remote, &domestic))
        .map_err(|_| BridgeError::Internal)
}

#[derive(Debug, uniffi::Error)]
pub enum BridgeError {
    InvalidRoute,
    UnsupportedScheme,
    InvalidLink,
    Internal,
}

impl std::fmt::Display for BridgeError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(match self {
            Self::InvalidRoute => "Invalid routing rule or destination",
            Self::UnsupportedScheme => "Unsupported profile scheme",
            Self::InvalidLink => "Invalid profile link",
            Self::Internal => "Rust core failed",
        })
    }
}

impl std::error::Error for BridgeError {}

#[uniffi::export]
pub fn parse_profile(link: String) -> Result<String, BridgeError> {
    let profile = core_parser::parse(&link).map_err(|error| match error {
        core_parser::ParseError::InvalidLink => BridgeError::InvalidLink,
        core_parser::ParseError::UnsupportedScheme => BridgeError::UnsupportedScheme,
    })?;
    serde_json::to_string(&profile).map_err(|_| BridgeError::Internal)
}

#[derive(uniffi::Enum)]
pub enum ProbeTarget {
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

#[derive(uniffi::Enum)]
pub enum ProbeResult {
    Success { millis: u64 },
    InvalidTarget,
    Connection,
    Timeout,
    Internal,
}

static RUNTIME: OnceLock<Result<Runtime, std::io::Error>> = OnceLock::new();

#[derive(uniffi::Object)]
pub struct ProxyCore {
    meter: std::sync::Arc<core_net::proxy::Meter>,
    stop: std::sync::Mutex<Option<tokio::sync::oneshot::Sender<()>>>,
    finished: std::sync::Mutex<std::sync::mpsc::Receiver<()>>,
}

#[uniffi::export]
pub fn start_proxy_core(config: String) -> Option<std::sync::Arc<ProxyCore>> {
    let runtime = RUNTIME.get_or_init(Runtime::new).as_ref().ok()?;
    let _guard = runtime.enter();
    let meter = std::sync::Arc::new(core_net::proxy::Meter::default());
    let server = core_net::proxy::Server::bind(&config, meter.clone())?;
    let (stop, rx) = tokio::sync::oneshot::channel();
    let (done, finished) = std::sync::mpsc::channel();
    runtime.spawn(async move {
        server.run(rx).await;
        let _ = done.send(());
    });
    Some(std::sync::Arc::new(ProxyCore {
        meter,
        stop: std::sync::Mutex::new(Some(stop)),
        finished: std::sync::Mutex::new(finished),
    }))
}

#[uniffi::export]
impl ProxyCore {
    pub fn shutdown(&self) -> bool {
        if let Some(tx) = self.stop.lock().unwrap().take() {
            let _ = tx.send(());
            return self
                .finished
                .lock()
                .unwrap()
                .recv_timeout(Duration::from_secs(2))
                .is_ok();
        }
        true
    }

    pub fn sample(&self) -> TrafficSample {
        use std::sync::atomic::Ordering::Relaxed;
        TrafficSample {
            proxy_tx: self.meter.tx.swap(0, Relaxed),
            proxy_rx: self.meter.rx.swap(0, Relaxed),
            direct_tx: 0,
            direct_rx: 0,
        }
    }
}

#[derive(uniffi::Record)]
pub struct SubscriptionResponse {
    pub body: String,
    pub metadata: std::collections::HashMap<String, String>,
}

// The Android subscription API is synchronous and runs on its IO worker.
#[uniffi::export]
pub fn fetch_subscription(
    url: String,
    agent: String,
    headers: std::collections::HashMap<String, String>,
    http_port: u16,
    username: Option<String>,
    password: Option<String>,
    timeout_ms: u32,
) -> Option<SubscriptionResponse> {
    use core_net::endpoint::{LocalProxy, Transport};
    let proxy = if http_port == 0 {
        None
    } else {
        Some(LocalProxy {
            transport: Transport::HttpConnect,
            port: http_port,
            credentials: username
                .zip(password)
                .filter(|(u, p)| !u.trim().is_empty() && !p.trim().is_empty()),
        })
    };
    let runtime = RUNTIME.get_or_init(Runtime::new).as_ref().ok()?;
    let result = runtime
        .block_on(core_net::subscription::fetch(
            url,
            agent,
            headers,
            proxy,
            Duration::from_millis(timeout_ms.into()),
        ))
        .ok()?;
    Some(SubscriptionResponse {
        body: result.body,
        metadata: result.metadata,
    })
}

#[derive(uniffi::Record)]
pub struct TunnelOptions {
    pub port: u16,
    pub mtu: u16,
    pub username: Option<String>,
    pub password: Option<String>,
    pub tcp_seconds: u32,
    pub udp_seconds: u32,
}

#[derive(uniffi::Object)]
pub struct TunnelControl {
    tx: tokio::sync::mpsc::Sender<core_net::tun::Switch>,
    rx: std::sync::Mutex<Option<tokio::sync::mpsc::Receiver<core_net::tun::Switch>>>,
}

#[uniffi::export]
impl TunnelControl {
    #[uniffi::constructor]
    pub fn new() -> std::sync::Arc<Self> {
        let (tx, rx) = tokio::sync::mpsc::channel(1);
        std::sync::Arc::new(Self {
            tx,
            rx: std::sync::Mutex::new(Some(rx)),
        })
    }

    /// Called only on an Android IO worker. A send alone does not confirm handover.
    pub fn change_port(&self, port: u16) -> bool {
        if self.rx.lock().map_or(true, |rx| rx.is_some()) {
            return false;
        }
        let (done, ack) = std::sync::mpsc::channel();
        self.tx
            .try_send(core_net::tun::Switch { port, done })
            .is_ok()
            && ack.recv_timeout(Duration::from_secs(2)).is_ok()
    }
}

#[uniffi::export]
pub async fn run_tunnel(
    fd: i32,
    options: TunnelOptions,
    control: std::sync::Arc<TunnelControl>,
) -> Result<(), BridgeError> {
    #[cfg(unix)]
    {
        use core_net::tun::{self, device::Device};
        let runtime = RUNTIME
            .get_or_init(Runtime::new)
            .as_ref()
            .map_err(|_| BridgeError::Internal)?;
        let device = {
            let _context = runtime.enter();
            Device::duplicate(fd).map_err(|_| BridgeError::Internal)?
        };
        let credentials = match (options.username, options.password) {
            (Some(user), Some(pass)) => Some((user, pass)),
            (None, None) => None,
            _ => return Err(BridgeError::Internal),
        };
        let commands = control
            .rx
            .lock()
            .map_err(|_| BridgeError::Internal)?
            .take()
            .ok_or(BridgeError::Internal)?;
        let task = runtime.spawn(tun::run(
            device,
            tun::Options {
                port: options.port,
                mtu: options.mtu,
                credentials,
                tcp_secs: options.tcp_seconds,
                udp_secs: options.udp_seconds,
            },
            commands,
        ));
        let _cancel_on_drop = CancelOnDrop(task.abort_handle());
        task.await
            .map_err(|_| BridgeError::Internal)?
            .map_err(|_| BridgeError::Internal)
    }
    #[cfg(not(unix))]
    {
        let _ = (fd, options, control);
        Err(BridgeError::Internal)
    }
}

#[derive(uniffi::Record, Debug, PartialEq)]
pub struct TrafficSample {
    pub proxy_tx: u64,
    pub proxy_rx: u64,
    pub direct_tx: u64,
    pub direct_rx: u64,
}

#[derive(Default, uniffi::Object)]
pub struct TrafficMeter {
    counters: [std::sync::atomic::AtomicU64; 4],
}

#[uniffi::export]
impl TrafficMeter {
    #[uniffi::constructor]
    pub fn new() -> std::sync::Arc<Self> {
        std::sync::Arc::default()
    }

    // Xray reports one delta per outbound. Keep its distinction between direct
    // and proxied payload; counting TUN packets again would include both twice.
    pub fn ingest(&self, payload: String) {
        use std::sync::atomic::Ordering::Relaxed;
        for item in payload.split(';') {
            let Some((head, value)) = item.rsplit_once(',') else {
                continue;
            };
            let Some((tag, direction)) = head.rsplit_once(',') else {
                continue;
            };
            if tag == "block" || tag.is_empty() {
                continue;
            }
            let Ok(bytes) = value.parse::<u64>() else {
                continue;
            };
            let channel = match direction {
                "uplink" => 0,
                "downlink" => 1,
                _ => continue,
            };
            let index = if tag == "direct" {
                2 + channel
            } else {
                channel
            };
            let _ = self.counters[index].try_update(Relaxed, Relaxed, |n| {
                Some(n.saturating_add(bytes).min(i64::MAX as u64))
            });
        }
    }

    pub fn drain(&self) -> TrafficSample {
        let [proxy_tx, proxy_rx, direct_tx, direct_rx] = self
            .counters
            .each_ref()
            .map(|n| n.swap(0, std::sync::atomic::Ordering::Relaxed));
        TrafficSample {
            proxy_tx,
            proxy_rx,
            direct_tx,
            direct_rx,
        }
    }
}

#[uniffi::export]
pub async fn probe_outbound(config: String, url: String) -> Result<Option<u64>, BridgeError> {
    let runtime = RUNTIME
        .get_or_init(Runtime::new)
        .as_ref()
        .map_err(|_| BridgeError::Internal)?;
    let task = runtime.spawn(async move { core_net::outbound::measure(&config, &url).await });
    let _cancel_on_drop = CancelOnDrop(task.abort_handle());
    task.await.map_err(|_| BridgeError::Internal)
}

#[derive(uniffi::Record)]
pub struct ExitInfo {
    pub ip_address: Option<String>,
    pub country: Option<String>,
}

#[uniffi::export]
pub async fn fetch_exit_info(
    url: String,
    port: u16,
    socks: bool,
    username: Option<String>,
    password: Option<String>,
) -> Result<Option<ExitInfo>, BridgeError> {
    use core_net::endpoint::{LocalProxy, Transport};
    let credentials = match (username, password) {
        (Some(user), Some(pass)) => Some((user, pass)),
        (None, None) => None,
        _ => return Ok(None),
    };
    let proxy = LocalProxy {
        transport: if socks {
            Transport::Socks5
        } else {
            Transport::HttpConnect
        },
        port,
        credentials,
    };
    let runtime = RUNTIME
        .get_or_init(Runtime::new)
        .as_ref()
        .map_err(|_| BridgeError::Internal)?;
    let task = runtime.spawn(async move { proxy.endpoint(&url).await });
    let _cancel_on_drop = CancelOnDrop(task.abort_handle());
    let result = task.await.map_err(|_| BridgeError::Internal)?;
    Ok(result.ok().map(|info| ExitInfo {
        ip_address: info.ip,
        country: info.country,
    }))
}

#[uniffi::export]
pub async fn ping_profiles(
    targets: Vec<ProbeTarget>,
    parallelism: u32,
    timeout_ms: u32,
) -> Result<Vec<ProbeResult>, BridgeError> {
    let runtime = RUNTIME
        .get_or_init(Runtime::new)
        .as_ref()
        .map_err(|_| BridgeError::Internal)?;
    let probes = targets
        .into_iter()
        .map(|target| match target {
            ProbeTarget::Tcp { host, port } => core_net::Probe::Tcp { host, port },
            ProbeTarget::Tls {
                host,
                port,
                server_name,
            } => core_net::Probe::Tls {
                host,
                port,
                server_name,
            },
            ProbeTarget::Http { url } => core_net::Probe::Http { url },
        })
        .collect();
    let task = runtime.spawn(core_net::ping_batch(
        probes,
        parallelism as usize,
        Duration::from_millis(u64::from(timeout_ms)),
    ));
    let _cancel_on_drop = CancelOnDrop(task.abort_handle());
    let results = task.await.map_err(|_| BridgeError::Internal)?;
    Ok(results
        .into_iter()
        .map(|result| match result {
            Ok(millis) => ProbeResult::Success { millis },
            Err(core_net::Failure::InvalidTarget) => ProbeResult::InvalidTarget,
            Err(core_net::Failure::Connection) => ProbeResult::Connection,
            Err(core_net::Failure::Timeout) => ProbeResult::Timeout,
            Err(core_net::Failure::Internal) => ProbeResult::Internal,
        })
        .collect())
}

struct CancelOnDrop(tokio::task::AbortHandle);

impl Drop for CancelOnDrop {
    fn drop(&mut self) {
        self.0.abort();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn concurrent_traffic_is_drained_once() {
        let meter = TrafficMeter::new();
        std::thread::scope(|scope| {
            for _ in 0..8 {
                scope.spawn(||meter.ingest("direct,uplink,5;custom,tag,downlink,9;block,uplink,123;invalid;proxy,uplink,-1;".to_string()));
            }
        });
        assert_eq!(
            meter.drain(),
            TrafficSample {
                proxy_tx: 0,
                proxy_rx: 72,
                direct_tx: 40,
                direct_rx: 0
            }
        );
        assert_eq!(meter.drain().direct_tx, 0);
    }

    #[test]
    fn bridge_serializes_protocol_and_endpoint() {
        let profile = parse_profile("vless://id@example.org:443".into()).unwrap();
        let value: serde_json::Value = serde_json::from_str(&profile).unwrap();
        assert_eq!(value["protocol"], "vless");
        assert_eq!(value["host"], "example.org");
    }
}
