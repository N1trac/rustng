use crate::decode_base64;
use serde_json::Value;
use std::collections::HashSet;

/// Return an importable document. A rejected document must never replace a saved subscription.
pub fn decode_subscription(body: &str) -> Option<String> {
    let body = body.trim().trim_start_matches('\u{feff}').trim();
    if body.is_empty() {
        return None;
    }
    let decoded;
    let text = if !body.contains(':') && !body.starts_with(['[', '{']) {
        decoded = String::from_utf8(decode_base64(body).ok()?).ok()?;
        decoded.trim().trim_start_matches('\u{feff}').trim()
    } else {
        body
    };
    if text.starts_with("[Interface]") {
        return Some(text.to_owned());
    }
    if text.starts_with(['[', '{']) {
        let value: Value = serde_json::from_str(text).ok()?;
        if is_custom(&value)
            || value
                .as_array()
                .is_some_and(|items| !items.is_empty() && items.iter().all(is_custom))
        {
            return Some(text.to_owned());
        }
        return extract_links(&value);
    }
    if text.starts_with('-') || text.starts_with("proxies:") || text.starts_with("links:") {
        let value: Value = serde_yaml_ng::from_str(text).ok()?;
        return extract_links(&value);
    }
    let mut seen = HashSet::new();
    let links: Vec<_> = text
        .lines()
        .map(str::trim)
        .filter(|line| line.contains("://") && seen.insert(*line))
        .collect();
    (!links.is_empty()).then(|| links.join("\n"))
}

fn is_custom(value: &Value) -> bool {
    value.get("inbounds").is_some_and(Value::is_array)
        && value.get("outbounds").is_some_and(Value::is_array)
        && value.get("routing").is_some_and(Value::is_object)
}

fn extract_links(value: &Value) -> Option<String> {
    let entries = value
        .get("links")
        .or_else(|| value.get("proxies"))
        .unwrap_or(value)
        .as_array()?;
    let mut links = Vec::new();
    for entry in entries {
        let link = entry.as_str()?.trim();
        if !link.contains("://") || link.contains(['\n', '\r']) {
            return None;
        }
        links.push(link);
    }
    (!links.is_empty()).then(|| links.join("\n"))
}

#[cfg(test)]
mod tests {
    use super::*;
    use base64::{Engine, engine::general_purpose};

    #[test]
    fn decodes_wrapped_links_without_reordering() {
        let payload =
            "  vless://id@host:443?pbk=a+b==\r\nss://x@host:80\nvless://id@host:443?pbk=a+b==";
        for encoding in [general_purpose::STANDARD, general_purpose::URL_SAFE_NO_PAD] {
            let encoded = encoding.encode(payload);
            assert_eq!(
                decode_subscription(&encoded).unwrap(),
                "vless://id@host:443?pbk=a+b==\nss://x@host:80"
            );
        }
    }

    #[test]
    fn accepts_json_yaml_and_raw_custom() {
        let link = "trojan://pw@host:443#Name";
        for input in [
            format!(r#"["{link}"]"#),
            format!("links:\n  - '{link}'"),
            format!("proxies:\n - {link}"),
        ] {
            assert_eq!(decode_subscription(&input).as_deref(), Some(link));
        }
        let json = r#"{"inbounds":[],"outbounds":[],"routing":{}}"#;
        assert_eq!(
            decode_subscription(&general_purpose::STANDARD.encode(json)).as_deref(),
            Some(json)
        );
    }

    #[test]
    fn rejects_empty_or_mixed_collections() {
        for input in [
            "",
            "[]",
            "not a profile",
            r#"["ss://a@b:80",{}]"#,
            "links: [null]",
        ] {
            assert!(decode_subscription(input).is_none());
        }
    }
}
