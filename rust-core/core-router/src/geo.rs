//! Private, immutable FST snapshots. Only the update path decodes Xray protobuf.
use fst::{Set, SetBuilder};
use memmap2::Mmap;
use prost::Message;
use std::{
    collections::BTreeMap,
    fs::{self, File},
    io::{BufWriter, Read},
    net::IpAddr,
    path::Path,
    time::UNIX_EPOCH,
};
use tempfile::NamedTempFile;

type Result<T> = std::result::Result<T, Box<dyn std::error::Error + Send + Sync>>;

#[derive(Message)]
struct Header {
    #[prost(string, tag = "1")]
    tag: String,
    #[prost(bool, tag = "3")]
    inverse: bool,
}
#[derive(Message)]
struct Cidr {
    #[prost(bytes = "vec", tag = "1")]
    address: Vec<u8>,
    #[prost(uint32, tag = "2")]
    prefix: u32,
}
#[derive(Message)]
struct Domain {
    #[prost(int32, tag = "1")]
    kind: i32,
    #[prost(string, tag = "2")]
    value: String,
}

// Iterate repeated length-delimited fields without allocating a Vec per protobuf record.
fn fields<'a>(
    mut data: &'a [u8],
    number: u32,
    mut visit: impl FnMut(&'a [u8]) -> Result<()>,
) -> Result<()> {
    use prost::encoding::*;
    while !data.is_empty() {
        let (tag, wire) = decode_key(&mut data)?;
        if tag == number && wire == WireType::LengthDelimited {
            let len = usize::try_from(decode_varint(&mut data)?)?;
            let (item, rest) = data.split_at_checked(len).ok_or("truncated geo record")?;
            visit(item)?;
            data = rest;
        } else {
            skip_field(wire, tag, &mut data, DecodeContext::default())?;
        }
    }
    Ok(())
}

fn stamp(source: &Path, ip: bool) -> Result<String> {
    let meta = source.metadata()?;
    let time = meta.modified()?.duration_since(UNIX_EPOCH)?.as_nanos();
    #[cfg(unix)]
    let id = std::os::unix::fs::MetadataExt::ino(&meta);
    #[cfg(not(unix))]
    let id = 0;
    Ok(format!("\0geo-v1:{ip}:{}:{time}:{id}", meta.len()))
}

fn network(bytes: &[u8], prefix: usize) -> Vec<u8> {
    let mut key = vec![bytes.len() as u8, prefix as u8];
    key.extend_from_slice(&bytes[..prefix.div_ceil(8)]);
    if !prefix.is_multiple_of(8) {
        *key.last_mut().unwrap() &= 0xff << (8 - prefix % 8);
    }
    key
}

pub struct GeoIndex(Set<Mmap>);

impl GeoIndex {
    fn load(path: &Path, identity: &str, verify: bool) -> Result<Self> {
        let file = File::open(path)?;
        // SAFETY: private cache files are never modified in place. persist replaces
        // the directory entry, keeping all existing mappings on their old inode.
        let map = unsafe { Mmap::map(&file)? };
        let index = Set::new(map)?;
        if verify {
            index.as_fst().verify()?;
        }
        if !index.contains(identity) {
            return Err("outdated geo index".into());
        }
        Ok(Self(index))
    }

    pub fn open(source: &Path, path: &Path, ip: bool) -> Result<Self> {
        Self::load(path, &stamp(source, ip)?, false)
    }

    pub fn prepare(source: &Path, path: &Path, ip: bool) -> Result<()> {
        let identity = stamp(source, ip)?;
        if Self::load(path, &identity, true).is_ok() {
            return Ok(());
        }
        let mut data = Vec::new();
        const LIMIT: u64 = 128 * 1024 * 1024;
        File::open(source)?.take(LIMIT + 1).read_to_end(&mut data)?;
        if data.len() as u64 > LIMIT {
            return Err("oversized geo data".into());
        }
        let mut groups = BTreeMap::new();
        fields(&data, 1, |item| {
            let h = Header::decode(item)?;
            if h.tag.is_empty() || h.tag.contains('\0') || h.tag.len() > 256 {
                return Err("invalid geo tag".into());
            }

            if groups
                .insert(h.tag.to_ascii_lowercase(), (item, h.inverse))
                .is_some()
            {
                return Err("duplicate geo tag".into());
            }
            Ok(())
        })?;
        if groups.is_empty() {
            return Err("no geo groups".into());
        }
        let dir = path.parent().ok_or("missing cache directory")?;
        fs::create_dir_all(dir)?;
        let mut tmp = NamedTempFile::new_in(dir)?;
        let mut builder = SetBuilder::new(BufWriter::new(tmp.as_file_mut()))?;
        builder.insert(&identity)?;
        for (tag, (range, inverse)) in groups {
            let mut keys = Vec::new();
            if inverse {
                keys.push(vec![0])
            }
            fields(range, 2, |entry| {
                if keys.len() >= 2_000_000 {
                    return Err("too many geo records".into());
                }
                let key = if ip {
                    let c = Cidr::decode(entry)?;
                    if !matches!(c.address.len(), 4 | 16) || c.prefix as usize > c.address.len() * 8
                    {
                        return Err("invalid CIDR".into());
                    }
                    network(&c.address, c.prefix as usize)
                } else {
                    let d = Domain::decode(entry)?;
                    match d.kind {
                        2 | 3 if !d.value.is_empty() => {
                            let mut k = vec![d.kind as u8];
                            k.extend(d.value.to_ascii_lowercase().bytes());
                            k
                        }
                        // Mark keyword / regex groups for fallback on a literal miss.
                        _ => vec![0],
                    }
                };
                keys.push(key);
                Ok(())
            })?;
            keys.sort_unstable();
            keys.dedup();
            let mut key = tag.into_bytes();
            key.push(0);
            builder.insert(&key)?;
            let len = key.len();
            for suffix in keys {
                key.truncate(len);
                key.extend(suffix);
                builder.insert(&key)?;
            }
        }
        builder.finish()?;
        tmp.as_file().sync_all()?;
        Self::load(tmp.path(), &identity, true)?;
        if identity != stamp(source, ip)? {
            return Err("geo file changed during indexing".into());
        }
        tmp.persist(path).map_err(|e| e.error)?;
        Ok(())
    }

    pub fn has(&self, tag: &str) -> bool {
        !tag.contains('\0') && self.0.contains(format!("{}\0", tag.to_ascii_lowercase()))
    }

    /// None means the original engine must evaluate this rule.
    pub fn lookup(&self, tag: &str, value: &str, ip: bool) -> Option<bool> {
        if !self.has(tag) {
            return None;
        }
        let mut key = format!("{}\0", tag.to_ascii_lowercase()).into_bytes();
        let base = key.len();
        key.push(0);
        let special = self.0.contains(&key);
        if ip {
            let bytes = match value.parse::<IpAddr>().ok()? {
                IpAddr::V4(v) => v.octets().to_vec(),
                IpAddr::V6(v) => v.octets().to_vec(),
            };
            let found = (0..=bytes.len() * 8).rev().any(|prefix| {
                key.truncate(base);
                key.extend(network(&bytes, prefix));
                self.0.contains(&key)
            });
            return Some(found != special);
        }
        let name = value.trim_end_matches('.').to_ascii_lowercase();
        if name.is_empty() || name.contains('\0') {
            return None;
        }
        key[base] = 3;
        key.extend(name.bytes());
        if self.0.contains(&key) {
            return Some(true);
        }
        key[base] = 2;
        let mut suffix = name.as_str();
        loop {
            key.truncate(base + 1);
            key.extend(suffix.bytes());
            if self.0.contains(&key) {
                return Some(true);
            }
            let Some((_, tail)) = suffix.split_once('.') else {
                break;
            };
            suffix = tail;
        }
        (!special).then_some(false)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Instant;

    fn field(id: u8, data: &[u8]) -> Vec<u8> {
        let mut bytes = vec![id * 8 + 2];
        prost::encoding::encode_varint(data.len() as u64, &mut bytes);
        bytes.extend(data);
        bytes
    }
    fn group(items: &[Vec<u8>]) -> Vec<u8> {
        let mut body = field(1, b"TEST");
        for item in items {
            body.extend(field(2, item))
        }
        field(1, &body)
    }
    #[test]
    fn snapshot_replacement_and_invalid_update() {
        let dir = tempfile::tempdir().unwrap();
        let src = dir.path().join("site.dat");
        let dst = dir.path().join("site.idx");
        let domain = |kind, value: &str| {
            Domain {
                kind,
                value: value.into(),
            }
            .encode_to_vec()
        };
        fs::write(
            &src,
            group(&[domain(2, "example.org"), domain(3, "host.net")]),
        )
        .unwrap();
        GeoIndex::prepare(&src, &dst, false).unwrap();
        let old = GeoIndex::open(&src, &dst, false).unwrap();
        assert_eq!(old.lookup("TEST", "x.Example.org.", false), Some(true));
        assert_eq!(old.lookup("test", "badexample.org", false), Some(false));
        assert_eq!(old.lookup("test", "x.host.net", false), Some(false));
        fs::write(&src, [10, 20]).unwrap();
        assert!(GeoIndex::prepare(&src, &dst, false).is_err());
        assert!(GeoIndex::open(&src, &dst, false).is_err());
        assert_eq!(old.lookup("test", "host.net", false), Some(true));
        // Windows locks mapped files. Android can replace a live mapping.
        #[cfg(windows)]
        drop(old);
        fs::write(&src, group(&[domain(1, "foo")])).unwrap();
        GeoIndex::prepare(&src, &dst, false).unwrap();
        assert_eq!(
            GeoIndex::open(&src, &dst, false)
                .unwrap()
                .lookup("test", "host.net", false),
            None
        );
        #[cfg(unix)]
        assert_eq!(old.lookup("test", "host.net", false), Some(true));
    }
    #[test]
    fn both_ip_families() {
        let dir = tempfile::tempdir().unwrap();
        let src = dir.path().join("ip.dat");
        let dst = dir.path().join("ip.idx");
        fs::write(
            &src,
            group(&[
                Cidr {
                    address: vec![10, 128, 0, 0],
                    prefix: 9,
                }
                .encode_to_vec(),
                Cidr {
                    address: "2001:db8::"
                        .parse::<std::net::Ipv6Addr>()
                        .unwrap()
                        .octets()
                        .to_vec(),
                    prefix: 32,
                }
                .encode_to_vec(),
            ]),
        )
        .unwrap();
        GeoIndex::prepare(&src, &dst, true).unwrap();
        let i = GeoIndex::open(&src, &dst, true).unwrap();
        for (addr, expected) in [
            ("10.127.0.1", false),
            ("10.128.0.1", true),
            ("2001:db8::1", true),
            ("2001:db9::1", false),
        ] {
            assert_eq!(i.lookup("test", addr, true), Some(expected));
        }
    }

    #[test]
    #[ignore = "requires local Xray assets"]
    fn packaged_geo() {
        let dir = tempfile::tempdir().unwrap();
        for (name, ip, tag, value) in [
            ("geoip.dat", true, "private", "192.168.1.1"),
            ("geosite.dat", false, "google", "www.google.com"),
        ] {
            let src = Path::new("../../AndroidLibXrayLite/assets").join(name);
            let dst = dir.path().join("geo.idx");
            let start = Instant::now();
            GeoIndex::prepare(&src, &dst, ip).unwrap();
            let build = start.elapsed();
            let now = Instant::now();
            let index = GeoIndex::open(&src, &dst, ip).unwrap();
            let elapsed = now.elapsed();
            println!(
                "{name}: build {build:?}, open {elapsed:?}, {} bytes",
                dst.metadata().unwrap().len()
            );
            assert_eq!(index.lookup(tag, value, ip), Some(true));
            use crate::matcher::{Databases, Decision, Router, Target};
            let (rules, target, db) = if ip {
                (
                    r#"[{"ip":["geoip:private"],"outboundTag":"direct"}]"#,
                    Target {
                        ip: Some(value.parse().unwrap()),
                        ..Default::default()
                    },
                    Databases {
                        private: Some(&index),
                        ..Default::default()
                    },
                )
            } else {
                (
                    r#"[{"domain":["geosite:google"],"outboundTag":"direct"}]"#,
                    Target {
                        domain: Some(value.into()),
                        ..Default::default()
                    },
                    Databases {
                        site: Some(&index),
                        ..Default::default()
                    },
                )
            };
            assert_eq!(
                Router::parse(rules).unwrap().decide(&target, &db),
                Decision::Matched {
                    index: 0,
                    outbound: "direct"
                }
            );
        }
    }
}
