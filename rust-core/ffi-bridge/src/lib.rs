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
    fn bridge_serializes_protocol_and_endpoint() {
        let profile = parse_profile("vless://id@example.org:443".into()).unwrap();
        let value: serde_json::Value = serde_json::from_str(&profile).unwrap();
        assert_eq!(value["protocol"], "vless");
        assert_eq!(value["host"], "example.org");
    }
}
