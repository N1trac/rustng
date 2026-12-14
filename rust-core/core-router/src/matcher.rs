//! Ordered evaluation of Android rules. Uncertain conditions must never select a later rule.
use crate::{RoutingRule, geo::GeoIndex};
use ipnet::IpNet;
use serde::{Deserialize, Serialize};
use std::net::IpAddr;

#[derive(Default, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Target {
    pub domain: Option<String>,
    pub ip: Option<IpAddr>,
    pub port: Option<u16>,
    pub network: Option<String>,
    pub protocol: Option<String>,
    pub process: Option<String>,
}

#[derive(Default)]
pub struct Databases<'a> {
    pub site: Option<&'a GeoIndex>,
    pub ip: Option<&'a GeoIndex>,
    pub private: Option<&'a GeoIndex>,
}

#[derive(Debug, PartialEq, Serialize)]
#[serde(tag = "status", rename_all = "snake_case")]
pub enum Decision<'a> {
    Matched { index: usize, outbound: &'a str },
    Defer { index: usize },
    NoMatch,
}

pub struct Router(Vec<RoutingRule>);

impl Router {
    pub fn parse(json: &str) -> serde_json::Result<Self> {
        serde_json::from_str(json).map(Self)
    }

    pub fn decide(&self, target: &Target, db: &Databases<'_>) -> Decision<'_> {
        for (index, rule) in self.0.iter().enumerate() {
            if rule.enabled == Some(false) {
                continue;
            }
            match matches_rule(rule, target, db) {
                Some(false) => continue,
                Some(true) if !rule.outbound_tag.trim().is_empty() => {
                    return Decision::Matched {
                        index,
                        outbound: &rule.outbound_tag,
                    };
                }
                _ => return Decision::Defer { index },
            }
        }
        Decision::NoMatch
    }
}

fn any<'a>(
    values: impl Iterator<Item = &'a str>,
    mut test: impl FnMut(&str) -> Option<bool>,
) -> Option<bool> {
    let mut result = Some(false);
    for value in values {
        match test(value.trim()) {
            Some(true) => return Some(true),
            None => result = None,
            Some(false) => (),
        }
    }
    result
}

fn valid_name(name: &str) -> bool {
    name.len() <= 253
        && name.split('.').all(|label| {
            !label.is_empty()
                && label.len() <= 63
                && label
                    .bytes()
                    .all(|c| c.is_ascii_alphanumeric() || matches!(c, b'-' | b'_'))
        })
}

fn domain_match(rule: &str, name: &str, db: &Databases<'_>) -> Option<bool> {
    if let Some(tag) = rule
        .strip_prefix("geosite:")
        .or_else(|| rule.strip_prefix("ext:geosite.dat:"))
    {
        if tag.contains(['@', '!']) {
            return None;
        }
        return db.site?.lookup(tag, name, false);
    }
    if let Some(full) = rule.strip_prefix("full:").filter(|s| valid_name(s)) {
        return Some(name.eq_ignore_ascii_case(full));
    }
    if let Some(root) = rule.strip_prefix("domain:").filter(|s| valid_name(s)) {
        let root = root.to_ascii_lowercase();
        return Some(
            name.strip_suffix(&root)
                .is_some_and(|prefix| prefix.is_empty() || prefix.ends_with('.')),
        );
    }
    let keyword = rule.strip_prefix("keyword:").unwrap_or(rule);
    if keyword.is_empty() || keyword.contains(':') || !keyword.is_ascii() {
        return None;
    }
    Some(name.contains(&keyword.to_ascii_lowercase()))
}

fn ip_match(rule: &str, ip: IpAddr, db: &Databases<'_>) -> Option<bool> {
    if let Some(tag) = rule
        .strip_prefix("geoip:")
        .or_else(|| rule.strip_prefix("ext:geoip.dat:"))
    {
        if tag.contains(['@', '!']) {
            return None;
        }
        let index = if rule.starts_with("geoip:") && matches!(tag, "cn" | "private") {
            db.private
        } else {
            db.ip
        };
        return index?.lookup(tag, &ip.to_string(), true);
    }
    if let Some(tag) = rule.strip_prefix("ext:geoip-only-cn-private.dat:") {
        if tag.contains(['@', '!']) {
            return None;
        }
        return db.private?.lookup(tag, &ip.to_string(), true);
    }
    if let Ok(addr) = rule.parse::<IpAddr>() {
        return Some(addr == ip);
    }
    Some(rule.parse::<IpNet>().ok()?.contains(&ip))
}

fn port_match(range: &str, port: u16) -> Option<bool> {
    let (a, b) = range.split_once('-').unwrap_or((range, range));
    let (a, b) = (a.parse::<u16>().ok()?, b.parse::<u16>().ok()?);
    (a <= b).then_some((a..=b).contains(&port))
}

fn matches_rule(rule: &RoutingRule, target: &Target, db: &Databases<'_>) -> Option<bool> {
    let mut result = Some(true);
    let mut constrained = false;
    let mut check = |condition: Option<bool>| {
        constrained = true;
        if condition == Some(false) || result == Some(true) {
            result = condition
        }
    };
    if let Some(ports) = rule.port.as_deref().filter(|s| !s.is_empty()) {
        check(any(ports.split(','), |p| port_match(p, target.port?)));
    }
    if let Some(network) = rule.network.as_deref().filter(|s| !s.is_empty()) {
        check(any(network.split(','), |n| match n {
            "tcp" | "udp" => Some(n == target.network.as_deref()?),
            _ => None,
        }));
    }
    if let Some(protocols) = rule.protocol.as_ref().filter(|v| !v.is_empty()) {
        check(any(protocols.iter().map(String::as_str), |p| {
            Some(target.protocol.as_deref()?.starts_with(p))
        }));
    }
    if let Some(processes) = rule.process.as_ref().filter(|v| !v.is_empty()) {
        check(any(processes.iter().map(String::as_str), |p| {
            Some(target.process.as_deref()? == p)
        }));
    }
    if let Some(domains) = rule.domain.as_ref().filter(|v| !v.is_empty()) {
        let name = target
            .domain
            .as_deref()
            .map(|s| s.trim_end_matches('.').to_ascii_lowercase());
        check(match name {
            Some(ref name) if valid_name(name) => any(domains.iter().map(String::as_str), |s| {
                domain_match(s, name, db)
            }),
            None if target.ip.is_some() => Some(false),
            _ => None,
        });
    }
    if let Some(ips) = rule.ip.as_ref().filter(|v| !v.is_empty()) {
        check(any(ips.iter().map(String::as_str), |s| {
            ip_match(s, target.ip?, db)
        }));
    }
    if constrained { result } else { None }
}

// Only discard single literal destinations covered by an earlier unconditional
// rule of the same kind. Never use mutable Geo data to rewrite a saved plan.
pub(super) fn prune_shadowed(rules: &mut Vec<RoutingRule>) {
    let mut kept = Vec::with_capacity(rules.len());
    let mut budget = 50_000usize;
    for rule in rules.drain(..) {
        if budget == 0 {
            kept.push(rule);
            continue;
        }
        let Some(target) = literal(&rule) else {
            kept.push(rule);
            continue;
        };
        let mut shadowed = false;
        for prior in &kept {
            let cost = 1
                + prior.domain.as_ref().map_or(0, Vec::len)
                + prior.ip.as_ref().map_or(0, Vec::len);
            budget = budget.saturating_sub(cost);
            if budget == 0 {
                break;
            }
            if !prior.outbound_tag.trim().is_empty()
                && prior
                    .domain
                    .iter()
                    .flatten()
                    .all(|d| d.trim() == d && (d.starts_with("full:") || d.starts_with("domain:")))
                && prior
                    .ip
                    .iter()
                    .flatten()
                    .all(|s| s.parse::<IpAddr>().is_ok() || s.parse::<IpNet>().is_ok())
                && prior.process.is_none()
                && prior.port.is_none()
                && prior.protocol.is_none()
                && prior.network.is_none()
                && prior.domain.is_some() == rule.domain.is_some()
                && prior.ip.is_some() == rule.ip.is_some()
                && matches_rule(prior, &target, &Databases::default()) == Some(true)
            {
                shadowed = true;
                break;
            }
        }
        if !shadowed {
            kept.push(rule)
        }
    }
    *rules = kept;
}

fn literal(rule: &RoutingRule) -> Option<Target> {
    let mut target = Target::default();
    match (rule.domain.as_deref(), rule.ip.as_deref()) {
        (Some([entry]), None) => {
            let name = entry.strip_prefix("full:")?;
            if !valid_name(name) {
                return None;
            }
            target.domain = Some(name.to_owned());
        }
        (None, Some([entry])) => target.ip = Some(entry.parse().ok()?),
        _ => return None,
    }
    Some(target)
}

#[cfg(test)]
mod tests {
    use super::*;
    use Decision::*;

    #[test]
    fn first_match_and_domain_boundaries() {
        let r = Router::parse(
            r#"[{"enabled":false,"domain":["example"],"outboundTag":"block"},
            {"domain":["domain:example.org"],"outboundTag":"direct"},
            {"domain":["full:mail.example.org"],"outboundTag":"block"},
            {"domain":["keyword:example"],"outboundTag":"proxy"}]"#,
        )
        .unwrap();
        let db = Databases::default();
        for (domain, index, outbound) in [
            ("MAIL.example.ORG.", 1, "direct"),
            ("badexample.org", 3, "proxy"),
        ] {
            let target = Target {
                domain: Some(domain.into()),
                ..Default::default()
            };
            assert_eq!(r.decide(&target, &db), Matched { index, outbound });
        }
    }

    #[test]
    fn uncertain_match_stops_but_false_condition_wins() {
        let r = Router::parse(
            r#"[{"domain":["regexp:xyz"],"network":"udp","outboundTag":"block"},
            {"ip":["geoip:ru"],"outboundTag":"direct"},{"port":"443","outboundTag":"proxy"}]"#,
        )
        .unwrap();
        let mut t = Target {
            domain: Some("example.org".into()),
            port: Some(443),
            ..Default::default()
        };
        let db = Databases::default();
        assert_eq!(r.decide(&t, &db), Defer { index: 0 });
        t.network = Some("tcp".into());
        assert_eq!(r.decide(&t, &db), Defer { index: 1 });
    }

    #[test]
    fn cidrs_ports_and_processes() {
        let r=Router::parse(r#"[{"ip":["10.0.0.0/8","2001:db8::/32"],"port":"80,440-443","process":["org.test"],"protocol":["tls"],"network":"tcp,udp","outboundTag":"group"}]"#).unwrap();
        for addr in ["10.0.0.1", "2001:db8::abcd"] {
            let mut t = Target {
                ip: Some(addr.parse().unwrap()),
                port: Some(443),
                protocol: Some("tls".into()),
                network: Some("tcp".into()),
                ..Default::default()
            };
            let db = Databases::default();
            assert_eq!(r.decide(&t, &db), Defer { index: 0 });
            t.process = Some("org.test".into());
            assert_eq!(
                r.decide(&t, &db),
                Matched {
                    index: 0,
                    outbound: "group"
                }
            );
            t.port = Some(444);
            assert_eq!(r.decide(&t, &db), NoMatch);
        }
    }

    #[test]
    fn pruning_is_conservative() {
        let mut r = Router::parse(
            r#"[{"domain":["domain:example.org"],"outboundTag":"direct"},
            {"domain":["full:a.example.org"],"outboundTag":"proxy"},
            {"domain":["full:badexample.org"],"outboundTag":"proxy"},
            {"ip":["192.168.0.0/16"],"port":"443","outboundTag":"block"},
            {"ip":["192.168.1.1"],"outboundTag":"direct"},
            {"ip":["2001:db8::/32"],"outboundTag":"direct"},
            {"ip":["2001:db8::1"],"outboundTag":"proxy"},
            {"domain":["full:a.example.org","full:other.net"],"outboundTag":"proxy"}]"#,
        )
        .unwrap();
        prune_shadowed(&mut r.0);
        assert_eq!(r.0.len(), 6);
        assert_eq!(r.0[1].domain.as_ref().unwrap()[0], "full:badexample.org");
        assert_eq!(r.0[3].ip.as_ref().unwrap()[0], "192.168.1.1");
    }

    #[test]
    fn budget_never_drops_unexamined_rules() {
        let json = format!(
            "[{}]",
            vec![r#"{"ip":["10.1.1.1"],"port":"443","outboundTag":"direct"}"#; 500].join(",")
        );
        let mut r = Router::parse(&json).unwrap();
        prune_shadowed(&mut r.0);
        assert_eq!(r.0.len(), 500);
    }
}
