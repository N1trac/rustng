use base64::{Engine, engine::general_purpose};
use percent_encoding::percent_decode_str;
use serde::Serialize;
use serde_json::{Map, Value};
use url::{Host, Url};

mod subscription;
pub use subscription::decode_subscription;

#[derive(Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "lowercase")]
pub enum Protocol {
    Vless,
    Vmess,
    Trojan,
    Shadowsocks,
}

#[derive(Serialize)]
pub struct Profile {
    pub protocol: Protocol,
    pub host: String,
    pub port: u16,
    pub label: String,
    pub credential: String,
    pub method: Option<String>,
    pub options: Vec<(String, String)>,
    pub vmess: Option<Map<String, Value>>,
}

#[derive(Debug, PartialEq, Eq)]
pub enum ParseError {
    UnsupportedScheme,
    InvalidLink,
}

pub fn parse(input: &str) -> Result<Profile, ParseError> {
    let (scheme, payload) = input
        .trim()
        .split_once("://")
        .ok_or(ParseError::InvalidLink)?;
    match scheme.to_ascii_lowercase().as_str() {
        "vless" => parse_uri(Protocol::Vless, payload),
        "vmess" if payload.contains('@') => parse_uri(Protocol::Vmess, payload),
        "vmess" => parse_vmess(payload),
        "trojan" => parse_uri(Protocol::Trojan, payload),
        "ss" if payload
            .split(['?', '#'])
            .next()
            .is_some_and(|body| body.contains('@')) =>
        {
            parse_uri(Protocol::Shadowsocks, payload)
        }
        "ss" => parse_legacy_ss(payload),
        _ => Err(ParseError::UnsupportedScheme),
    }
}

fn parse_uri(protocol: Protocol, payload: &str) -> Result<Profile, ParseError> {
    // Use a transport-neutral scheme, keeping explicit ports and applying URL host validation.
    let url = Url::parse(&format!("proxy://{payload}")).map_err(|_| ParseError::InvalidLink)?;
    let (host, port) = endpoint(&url)?;
    let username = decode_percent(url.username())?;
    let password = url.password().map(decode_percent).transpose()?;
    let (method, credential) = match protocol {
        Protocol::Shadowsocks => {
            let pair = match password {
                Some(password) => format!("{username}:{password}"),
                None => String::from_utf8(decode_base64(&username)?)
                    .map_err(|_| ParseError::InvalidLink)?,
            };
            let (method, password) = split_ss(&pair)?;
            (Some(method), password)
        }
        Protocol::Trojan => (
            None,
            password.map_or(username.clone(), |p| format!("{username}:{p}")),
        ),
        _ if password.is_none() => (None, username),
        _ => return Err(ParseError::InvalidLink),
    };
    if credential.is_empty() {
        return Err(ParseError::InvalidLink);
    }
    Ok(Profile {
        protocol,
        host,
        port,
        label: decode_percent(url.fragment().unwrap_or_default())?,
        credential,
        method,
        // Share links use encodeURIComponent semantics, including literal '+' in keys and paths.
        options: url
            .query()
            .unwrap_or_default()
            .split('&')
            .filter_map(|pair| pair.split_once('='))
            .map(|(key, value)| Ok((decode_percent(key)?, decode_percent(value)?)))
            .collect::<Result<_, ParseError>>()?,
        vmess: None,
    })
}

fn parse_vmess(payload: &str) -> Result<Profile, ParseError> {
    let data: Map<String, Value> =
        serde_json::from_slice(&decode_base64(payload)?).map_err(|_| ParseError::InvalidLink)?;
    let string = |key| data.get(key).and_then(Value::as_str);
    let port = data
        .get("port")
        .and_then(|value| {
            value
                .as_str()
                .and_then(|s| s.parse::<u16>().ok())
                .or_else(|| value.as_u64().and_then(|n| u16::try_from(n).ok()))
        })
        .filter(|port| *port > 0)
        .ok_or(ParseError::InvalidLink)?;
    let host = normalize_host(string("add").ok_or(ParseError::InvalidLink)?)?;
    let credential = string("id")
        .filter(|s| !s.is_empty())
        .ok_or(ParseError::InvalidLink)?
        .into();
    Ok(Profile {
        protocol: Protocol::Vmess,
        host,
        port,
        label: string("ps").unwrap_or_default().into(),
        credential,
        method: None,
        options: Vec::new(),
        vmess: Some(data),
    })
}

fn parse_legacy_ss(payload: &str) -> Result<Profile, ParseError> {
    let (body, fragment) = payload.split_once('#').unwrap_or((payload, ""));
    let decoded = String::from_utf8(decode_base64(body)?).map_err(|_| ParseError::InvalidLink)?;
    let (auth, address) = decoded.rsplit_once('@').ok_or(ParseError::InvalidLink)?;
    let (method, credential) = split_ss(auth)?;
    let url = Url::parse(&format!("proxy://{address}")).map_err(|_| ParseError::InvalidLink)?;
    let (host, port) = endpoint(&url)?;
    Ok(Profile {
        protocol: Protocol::Shadowsocks,
        host,
        port,
        label: decode_percent(fragment)?,
        credential,
        method: Some(method),
        options: Vec::new(),
        vmess: None,
    })
}

fn split_ss(auth: &str) -> Result<(String, String), ParseError> {
    let (method, password) = auth.split_once(':').ok_or(ParseError::InvalidLink)?;
    if method.is_empty() || password.is_empty() {
        return Err(ParseError::InvalidLink);
    }
    Ok((method.to_ascii_lowercase(), password.into()))
}

fn endpoint(url: &Url) -> Result<(String, u16), ParseError> {
    let host = normalize_host(&decode_percent(
        url.host_str().ok_or(ParseError::InvalidLink)?,
    )?)?;
    let port = url
        .port()
        .filter(|p| *p > 0)
        .ok_or(ParseError::InvalidLink)?;
    Ok((host, port))
}

fn normalize_host(host: &str) -> Result<String, ParseError> {
    if let Ok(ip) = host.trim_matches(['[', ']']).parse::<std::net::Ipv6Addr>() {
        return Ok(ip.to_string());
    }
    Host::parse(host)
        .map(|host| host.to_string())
        .map_err(|_| ParseError::InvalidLink)
}

fn decode_percent(s: &str) -> Result<String, ParseError> {
    percent_decode_str(s)
        .decode_utf8()
        .map(|s| s.into_owned())
        .map_err(|_| ParseError::InvalidLink)
}

fn decode_base64(s: &str) -> Result<Vec<u8>, ParseError> {
    let decoded = decode_percent(s)?;
    let compact: String = decoded
        .chars()
        .filter(|c| !c.is_ascii_whitespace())
        .collect();
    let raw = compact.trim_end_matches('=');
    general_purpose::STANDARD_NO_PAD
        .decode(raw)
        .or_else(|_| general_purpose::URL_SAFE_NO_PAD.decode(raw))
        .map_err(|_| ParseError::InvalidLink)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn vless_preserves_reality_options_and_ipv6() {
        let p = parse(
            "vless://id@[2001:db8::1]:443?security=reality&flow=xtls-rprx-vision&pbk=key#A%20B",
        )
        .unwrap();
        assert_eq!(
            (p.host.as_str(), p.port, p.label.as_str()),
            ("2001:db8::1", 443, "A B")
        );
        assert!(
            p.options
                .contains(&("flow".into(), "xtls-rprx-vision".into()))
        );
    }

    #[test]
    fn vmess_preserves_json_fields() {
        for port in ["443", "\"443\""] {
            let json = format!(
                r#"{{"add":"example.org","port":{port},"id":"id","scy":"auto","net":"ws"}}"#
            );
            let p = parse(&format!(
                "vmess://{}",
                general_purpose::URL_SAFE_NO_PAD.encode(json)
            ))
            .unwrap();
            assert_eq!(p.port, 443);
            assert_eq!(p.vmess.unwrap()["net"], "ws");
        }
    }

    #[test]
    fn query_keeps_literal_plus_and_base64_padding() {
        let p = parse("vless://id@example.org:443?pbk=a+b==&path=%2Fa+b").unwrap();
        assert_eq!(p.options[0].1, "a+b==");
        assert_eq!(p.options[1].1, "/a+b");
    }

    #[test]
    fn trojan_decodes_credentials() {
        let p = parse("trojan://p%40ss%3Aword@example.org:443?sni=example.org").unwrap();
        assert_eq!(p.credential, "p@ss:word");
    }

    #[test]
    fn shadowsocks_accepts_plain_sip002_base64_and_legacy_links() {
        let auth = general_purpose::URL_SAFE_NO_PAD.encode("aes-256-gcm:p@ss:x");
        let legacy = general_purpose::STANDARD.encode("aes-256-gcm:p@ss:x@example.org:8388");
        for link in [
            "ss://aes-256-gcm:p%40ss%3Ax@example.org:8388".into(),
            format!("ss://{auth}@example.org:8388/?plugin=obfs-local"),
            format!("ss://{legacy}#test"),
        ] {
            let p = parse(&link).unwrap();
            assert_eq!(p.method.as_deref(), Some("aes-256-gcm"));
            assert_eq!(p.credential, "p@ss:x");
            assert_eq!(p.port, 8388);
        }
    }

    #[test]
    fn malformed_links_are_rejected_without_exposing_credentials() {
        for link in [
            "vless://secret@example.org:0",
            "vmess://%%%%",
            "ss://bad@example.org:9",
            "trojan://example.org:443",
        ] {
            assert!(matches!(parse(link), Err(ParseError::InvalidLink)));
        }
        assert!(matches!(
            parse("https://example.org"),
            Err(ParseError::UnsupportedScheme)
        ));
    }
}
