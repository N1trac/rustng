//! Compile ordered domain rules into Xray DNS routes.
pub mod geo;
pub mod matcher;
use serde::{Deserialize, Serialize};

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct RoutingRule {
    #[serde(rename = "id", skip_serializing)]
    _id: Option<String>,
    #[serde(rename = "remarks", skip_serializing)]
    _remarks: Option<String>,
    #[serde(rename = "locked", skip_serializing)]
    _locked: Option<bool>,
    #[serde(skip_serializing)]
    enabled: Option<bool>,
    ip: Option<Vec<String>>,
    domain: Option<Vec<String>>,
    process: Option<Vec<String>>,
    outbound_tag: String,
    port: Option<String>,
    network: Option<String>,
    protocol: Option<Vec<String>>,
}

/// Keep Android package names intact until Android can resolve them to process UIDs.
pub fn compile_rules(json: &str, geo_file: &str) -> serde_json::Result<String> {
    let mut rules: Vec<RoutingRule> = serde_json::from_str(json)?;
    rules.retain(|rule| rule.enabled.unwrap_or(true));
    matcher::prune_shadowed(&mut rules);
    for rule in &mut rules {
        for ip in rule.ip.iter_mut().flatten() {
            if matches!(ip.as_str(), "geoip:cn" | "geoip:private") {
                *ip = format!("ext:{geo_file}:{}", &ip["geoip:".len()..]);
            }
        }
    }
    serde_json::to_string(&rules)
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DomainRule {
    pub domain: Vec<String>,
    pub outbound_tag: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DnsRoute {
    pub rule_index: usize,
    pub address: String,
    pub tag: Option<String>,
    pub final_query: bool,
}

pub fn dns_routes(rules: &[DomainRule], remote: &[String], domestic: &[String]) -> Vec<DnsRoute> {
    let mut routes = Vec::new();
    for (rule_index, rule) in rules.iter().enumerate() {
        if rule.domain.is_empty() || rule.outbound_tag == "block" {
            continue;
        }
        let direct = rule.outbound_tag == "direct";
        let servers = if direct { domestic } else { remote };
        for (index, address) in servers.iter().enumerate() {
            routes.push(DnsRoute {
                rule_index,
                address: address.clone(),
                tag: direct.then(|| format!("domestic-dns_{rule_index}_{index}")),
                final_query: index + 1 == servers.len(),
            });
        }
    }
    routes
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keeps_default_enabled_rules_and_only_rewrites_bundled_tags() {
        let input = r#"[{"enabled":false,"outboundTag":"block"},
            {"ip":["geoip:ru","geoip:private","::1"],"outboundTag":"direct"},
            {"process":["org.example"],"port":"443","network":"tcp","outboundTag":"group"}]"#;
        let output = compile_rules(input, "regions.dat").unwrap();
        let rules: serde_json::Value = serde_json::from_str(&output).unwrap();
        assert_eq!(rules.as_array().unwrap().len(), 2);
        assert_eq!(
            rules[0]["ip"],
            serde_json::json!(["geoip:ru", "ext:regions.dat:private", "::1"])
        );
        assert_eq!(rules[1]["process"][0], "org.example");
        assert_eq!(rules[1]["outboundTag"], "group");
        assert!(compile_rules("invalid", "regions.dat").is_err());
    }

    #[test]
    fn preserves_rule_priority_and_last_resolver_flags() {
        let rules = ["block", "direct", "custom"].map(|tag| DomainRule {
            domain: vec!["domain:example.org".into()],
            outbound_tag: tag.into(),
        });
        let routes = dns_routes(
            &rules,
            &["https://example.org/dns-query".into()],
            &["1.1.1.1".into(), "tls://example.org".into()],
        );
        assert_eq!(routes.len(), 3);
        assert_eq!(routes[0].tag.as_deref(), Some("domestic-dns_1_0"));
        assert!(!routes[0].final_query);
        assert!(routes[1].final_query);
        assert_eq!(routes[2].rule_index, 2);
        assert!(routes[2].tag.is_none());
        assert!(dns_routes(&rules, &[], &[]).is_empty());
    }
}
