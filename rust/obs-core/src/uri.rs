use thiserror::Error;

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ObsWsUri {
    pub host: String,
    pub port: u16,
    pub password: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Error, uniffi::Error)]
pub enum ObsUriError {
    #[error("URI must start with obsws://")]
    InvalidScheme,
    #[error("Host is missing or invalid")]
    InvalidHost,
    #[error("Port must be between 1 and 65535")]
    InvalidPort,
    #[error("Password contains invalid percent-encoding")]
    InvalidPercentEncoding,
}

#[uniffi::export]
pub fn parse_obsws_uri(uri: String) -> Result<ObsWsUri, ObsUriError> {
    parse_obsws_uri_str(&uri)
}

const DEFAULT_OBS_PORT: u16 = 4455;
const OBSWS_SCHEME: &str = "obsws://";

pub fn parse_obsws_uri_str(uri: &str) -> Result<ObsWsUri, ObsUriError> {
    let trimmed = uri.trim();
    if trimmed.len() < OBSWS_SCHEME.len()
        || !trimmed[..OBSWS_SCHEME.len()].eq_ignore_ascii_case(OBSWS_SCHEME)
    {
        return Err(ObsUriError::InvalidScheme);
    }

    let rest = &trimmed[OBSWS_SCHEME.len()..];
    let (authority, raw_password) = match rest.find('/') {
        Some(idx) => (&rest[..idx], Some(&rest[idx + 1..])),
        None => (rest, None),
    };

    if authority.is_empty() {
        return Err(ObsUriError::InvalidHost);
    }

    let (host, port) = parse_authority(authority)?;
    let password = match raw_password {
        Some(raw) if !raw.is_empty() => Some(percent_decode(raw)?),
        _ => None,
    };

    Ok(ObsWsUri {
        host: host.to_string(),
        port,
        password,
    })
}

fn parse_authority(authority: &str) -> Result<(&str, u16), ObsUriError> {
    if let Some(after_open) = authority.strip_prefix('[') {
        let close_idx = after_open.find(']').ok_or(ObsUriError::InvalidHost)?;
        let host = &after_open[..close_idx];
        if host.is_empty() {
            return Err(ObsUriError::InvalidHost);
        }
        let remainder = &after_open[close_idx + 1..];
        let port = match remainder {
            "" => DEFAULT_OBS_PORT,
            _ if remainder.starts_with(':') => parse_port(&remainder[1..])?,
            _ => return Err(ObsUriError::InvalidHost),
        };
        return Ok((host, port));
    }

    if let Some((host, port_str)) = authority.rsplit_once(':') {
        if host.is_empty() {
            return Err(ObsUriError::InvalidHost);
        }
        return Ok((host, parse_port(port_str)?));
    }

    Ok((authority, DEFAULT_OBS_PORT))
}

fn parse_port(raw: &str) -> Result<u16, ObsUriError> {
    if raw.is_empty() {
        return Err(ObsUriError::InvalidPort);
    }
    let port: u16 = raw.parse().map_err(|_| ObsUriError::InvalidPort)?;
    if port == 0 {
        return Err(ObsUriError::InvalidPort);
    }
    Ok(port)
}

fn percent_decode(raw: &str) -> Result<String, ObsUriError> {
    let bytes = raw.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' {
            if i + 2 >= bytes.len() {
                return Err(ObsUriError::InvalidPercentEncoding);
            }
            let hi = hex_val(bytes[i + 1]).ok_or(ObsUriError::InvalidPercentEncoding)?;
            let lo = hex_val(bytes[i + 2]).ok_or(ObsUriError::InvalidPercentEncoding)?;
            out.push((hi << 4) | lo);
            i += 3;
        } else {
            out.push(bytes[i]);
            i += 1;
        }
    }
    String::from_utf8(out).map_err(|_| ObsUriError::InvalidPercentEncoding)
}

fn hex_val(b: u8) -> Option<u8> {
    match b {
        b'0'..=b'9' => Some(b - b'0'),
        b'a'..=b'f' => Some(b - b'a' + 10),
        b'A'..=b'F' => Some(b - b'A' + 10),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_host_port_and_password() {
        let parsed = parse_obsws_uri("obsws://192.168.1.42:4455/secret123".into()).unwrap();
        assert_eq!(
            parsed,
            ObsWsUri {
                host: "192.168.1.42".into(),
                port: 4455,
                password: Some("secret123".into()),
            }
        );
    }

    #[test]
    fn parses_passwordless_uri_with_default_port() {
        let parsed = parse_obsws_uri("obsws://obs-laptop.lan".into()).unwrap();
        assert_eq!(
            parsed,
            ObsWsUri {
                host: "obs-laptop.lan".into(),
                port: 4455,
                password: None,
            }
        );
    }

    #[test]
    fn parses_trailing_slash_as_no_password() {
        let parsed = parse_obsws_uri("obsws://10.0.0.5:4460/".into()).unwrap();
        assert_eq!(
            parsed,
            ObsWsUri {
                host: "10.0.0.5".into(),
                port: 4460,
                password: None,
            }
        );
    }

    #[test]
    fn parses_url_decoded_password_preserving_plus_and_utf8() {
        let parsed =
            parse_obsws_uri("obsws://192.168.1.10:4455/my%20pass%2Bword%402026%2F%E2%9C%93".into())
                .unwrap();
        assert_eq!(parsed.password.as_deref(), Some("my pass+word@2026/✓"));
    }

    #[test]
    fn parses_ipv6_with_and_without_port_and_password() {
        let full = parse_obsws_uri("obsws://[fe80::1]:4456/pw".into()).unwrap();
        assert_eq!(
            full,
            ObsWsUri {
                host: "fe80::1".into(),
                port: 4456,
                password: Some("pw".into()),
            }
        );

        let no_port = parse_obsws_uri("obsws://[::1]/".into()).unwrap();
        assert_eq!(
            no_port,
            ObsWsUri {
                host: "::1".into(),
                port: 4455,
                password: None,
            }
        );
    }

    #[test]
    fn trims_surrounding_whitespace_and_accepts_uppercase_scheme() {
        let parsed = parse_obsws_uri("  OBSWS://studio.local:4455/pass  ".into()).unwrap();
        assert_eq!(parsed.host, "studio.local");
        assert_eq!(parsed.port, 4455);
        assert_eq!(parsed.password.as_deref(), Some("pass"));
    }

    #[test]
    fn rejects_malformed_uris() {
        assert_eq!(
            parse_obsws_uri("http://192.168.1.10:4455".into()),
            Err(ObsUriError::InvalidScheme)
        );
        assert_eq!(
            parse_obsws_uri("obsws://".into()),
            Err(ObsUriError::InvalidHost)
        );
        assert_eq!(
            parse_obsws_uri("obsws://:4455/pw".into()),
            Err(ObsUriError::InvalidHost)
        );
        assert_eq!(
            parse_obsws_uri("obsws://[fe80::1".into()),
            Err(ObsUriError::InvalidHost)
        );
        assert_eq!(
            parse_obsws_uri("obsws://[]/pw".into()),
            Err(ObsUriError::InvalidHost)
        );
        assert_eq!(
            parse_obsws_uri("obsws://host:0/pw".into()),
            Err(ObsUriError::InvalidPort)
        );
        assert_eq!(
            parse_obsws_uri("obsws://host:99999/pw".into()),
            Err(ObsUriError::InvalidPort)
        );
        assert_eq!(
            parse_obsws_uri("obsws://host:abc/pw".into()),
            Err(ObsUriError::InvalidPort)
        );
        assert_eq!(
            parse_obsws_uri("obsws://host:/pw".into()),
            Err(ObsUriError::InvalidPort)
        );
        assert_eq!(
            parse_obsws_uri("obsws://host:4455/bad%ZZ".into()),
            Err(ObsUriError::InvalidPercentEncoding)
        );
        assert_eq!(
            parse_obsws_uri("obsws://host:4455/bad%2".into()),
            Err(ObsUriError::InvalidPercentEncoding)
        );
        assert_eq!(
            parse_obsws_uri("obsws://host:4455/%FF".into()),
            Err(ObsUriError::InvalidPercentEncoding)
        );
    }
}
