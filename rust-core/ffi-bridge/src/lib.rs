use std::{sync::OnceLock, time::Duration};
use tokio::runtime::Runtime;

uniffi::setup_scaffolding!();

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
    core_router::compile_rules(&json, &geo_file).map_err(|_| BridgeError::InvalidLink)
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
    UnsupportedScheme,
    InvalidLink,
    Internal,
}

impl std::fmt::Display for BridgeError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(match self {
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
