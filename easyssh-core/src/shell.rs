use regex::Regex;
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr};
use std::sync::OnceLock;
use thiserror::Error;

#[derive(Debug, Error, PartialEq, Eq)]
pub enum ValidationError {
    #[error("Invalid host or IP address: {0}")]
    InvalidHost(String),
    #[error("Invalid port: {0}")]
    InvalidPort(u16),
    #[error("Invalid username: {0}")]
    InvalidUsername(String),
    #[error("Invalid container identifier: {0}")]
    InvalidContainerId(String),
    #[error("Invalid systemd unit name: {0}")]
    InvalidUnitName(String),
    #[error("Invalid PID: {0}")]
    InvalidPid(u32),
    #[error("Invalid octal permissions mode: {0}")]
    InvalidMode(String),
    #[error("Invalid remote path: contains forbidden control characters")]
    InvalidPath,
    #[error("Target IP address is blocked by SSRF policy: {0}")]
    BlockedSsrfIp(IpAddr),
}

/// POSIX single-quote escaping: safely turns any string into a single shell word.
/// Rejects NUL bytes because POSIX shell strings cannot contain them.
pub fn shell_quote(input: &str) -> Result<String, ValidationError> {
    if input.contains('\0') {
        return Err(ValidationError::InvalidPath);
    }
    let escaped = input.replace('\'', r"'\''");
    Ok(format!("'{escaped}'"))
}

pub fn validate_host(host: &str) -> Result<&str, ValidationError> {
    static RE: OnceLock<Regex> = OnceLock::new();
    let trimmed = host.trim();
    if trimmed.is_empty() || trimmed.len() > 253 {
        return Err(ValidationError::InvalidHost(host.to_string()));
    }
    if trimmed.parse::<IpAddr>().is_ok() {
        return Ok(trimmed);
    }
    let re = RE.get_or_init(|| {
        Regex::new(r"^[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*$").unwrap()
    });
    if re.is_match(trimmed) {
        Ok(trimmed)
    } else {
        Err(ValidationError::InvalidHost(host.to_string()))
    }
}

pub fn validate_port(port: u16) -> Result<u16, ValidationError> {
    if port == 0 {
        Err(ValidationError::InvalidPort(port))
    } else {
        Ok(port)
    }
}

pub fn validate_username(user: &str) -> Result<&str, ValidationError> {
    static RE: OnceLock<Regex> = OnceLock::new();
    let re = RE.get_or_init(|| Regex::new(r"^[A-Za-z0-9._-]{1,64}$").unwrap());
    if re.is_match(user) && !user.starts_with('-') {
        Ok(user)
    } else {
        Err(ValidationError::InvalidUsername(user.to_string()))
    }
}

pub fn validate_container_id(id: &str) -> Result<&str, ValidationError> {
    static RE: OnceLock<Regex> = OnceLock::new();
    let re = RE.get_or_init(|| Regex::new(r"^[A-Za-z0-9][A-Za-z0-9_.-]{0,127}$").unwrap());
    if re.is_match(id) {
        Ok(id)
    } else {
        Err(ValidationError::InvalidContainerId(id.to_string()))
    }
}

pub fn validate_systemd_unit(unit: &str) -> Result<&str, ValidationError> {
    static RE: OnceLock<Regex> = OnceLock::new();
    let re = RE.get_or_init(|| Regex::new(r"^[A-Za-z0-9:_@.-]{1,128}$").unwrap());
    if re.is_match(unit) && !unit.starts_with('-') {
        Ok(unit)
    } else {
        Err(ValidationError::InvalidUnitName(unit.to_string()))
    }
}

pub fn validate_pid(pid: u32) -> Result<u32, ValidationError> {
    if pid <= 1 {
        // Never allow killing PID 0 or init (PID 1) via UI quick actions
        Err(ValidationError::InvalidPid(pid))
    } else {
        Ok(pid)
    }
}

pub fn validate_octal_mode(mode: &str) -> Result<&str, ValidationError> {
    static RE: OnceLock<Regex> = OnceLock::new();
    let re = RE.get_or_init(|| Regex::new(r"^[0-7]{3,4}$").unwrap());
    if re.is_match(mode) {
        Ok(mode)
    } else {
        Err(ValidationError::InvalidMode(mode.to_string()))
    }
}

pub fn validate_remote_path(path: &str) -> Result<&str, ValidationError> {
    if path.is_empty() || path.contains('\0') || path.contains('\n') || path.contains('\r') {
        return Err(ValidationError::InvalidPath);
    }
    Ok(path)
}

/// Checks whether a resolved IP is safe for the public WebSocket-to-SSH relay to dial.
/// Blocks loopback, RFC1918 private, link-local (incl. cloud IMDS 169.254.169.254),
/// CGNAT, multicast, unspecified, documentation, and IPv6 ULA/link-local/mapped-v4 bypasses.
pub fn validate_public_relay_ip(ip: IpAddr, allow_private: bool) -> Result<IpAddr, ValidationError> {
    match ip {
        IpAddr::V4(v4) => {
            if is_blocked_v4(v4, allow_private) {
                return Err(ValidationError::BlockedSsrfIp(ip));
            }
            Ok(ip)
        }
        IpAddr::V6(v6) => {
            // Defend against IPv4-mapped IPv6 bypass (e.g. ::ffff:127.0.0.1, ::ffff:169.254.169.254)
            if let Some(mapped) = v6.to_ipv4_mapped() {
                if is_blocked_v4(mapped, allow_private) {
                    return Err(ValidationError::BlockedSsrfIp(ip));
                }
                return Ok(IpAddr::V4(mapped));
            }
            if is_blocked_v6(v6, allow_private) {
                return Err(ValidationError::BlockedSsrfIp(ip));
            }
            Ok(ip)
        }
    }
}

fn is_blocked_v4(v4: Ipv4Addr, allow_private: bool) -> bool {
    let o = v4.octets();
    // Always block unspecified, loopback, link-local (incl. 169.254.169.254 IMDS), multicast, broadcast
    if v4.is_unspecified()
        || v4.is_loopback()
        || v4.is_link_local()
        || v4.is_multicast()
        || v4.is_broadcast()
        || o[0] == 0
    {
        return true;
    }
    if !allow_private {
        // RFC1918 private + CGNAT 100.64.0.0/10
        if v4.is_private() || (o[0] == 100 && (64..=127).contains(&o[1])) {
            return true;
        }
    }
    false
}

fn is_blocked_v6(v6: Ipv6Addr, allow_private: bool) -> bool {
    let seg = v6.segments();
    if v6.is_unspecified() || v6.is_loopback() || v6.is_multicast() {
        return true;
    }
    // Link-local fe80::/10
    if (seg[0] & 0xffc0) == 0xfe80 {
        return true;
    }
    if !allow_private {
        // Unique local fc00::/7
        if (seg[0] & 0xfe00) == 0xfc00 {
            return true;
        }
    }
    false
}

/// Builds a safe command prefix using `sudo -n` only when explicitly enabled on the profile.
/// `-n` guarantees sudo fails fast instead of hanging waiting for a stdin password.
pub fn ops_cmd(use_sudo: bool, args: &[&str]) -> Result<String, ValidationError> {
    let mut parts = Vec::with_capacity(args.len() + 2);
    if use_sudo {
        parts.push("sudo".to_string());
        parts.push("-n".to_string());
    }
    for a in args {
        parts.push(shell_quote(a)?);
    }
    Ok(parts.join(" "))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn shell_quote_blocks_injection() {
        assert_eq!(shell_quote("hello world").unwrap(), "'hello world'");
        assert_eq!(shell_quote("foo'; rm -rf /; '").unwrap(), "'foo'\\''; rm -rf /; '\\'''");
        assert!(shell_quote("bad\0name").is_err());
    }

    #[test]
    fn validators_reject_dangerous_inputs() {
        assert!(validate_container_id("nginx-proxy").is_ok());
        assert!(validate_container_id("foo;id").is_err());
        assert!(validate_container_id("-rf").is_err());
        assert!(validate_systemd_unit("ssh.service").is_ok());
        assert!(validate_systemd_unit("docker$(id)").is_err());
        assert!(validate_pid(1).is_err());
        assert!(validate_pid(1842).is_ok());
        assert!(validate_octal_mode("0755").is_ok());
        assert!(validate_octal_mode("777;id").is_err());
        assert!(validate_username("ubuntu").is_ok());
        assert!(validate_username("-oProxyCommand=id").is_err());
    }

    #[test]
    fn ssrf_guard_blocks_internal_imds_and_mapped_v6() {
        assert!(validate_public_relay_ip("127.0.0.1".parse().unwrap(), false).is_err());
        assert!(validate_public_relay_ip("169.254.169.254".parse().unwrap(), false).is_err());
        assert!(validate_public_relay_ip("169.254.169.254".parse().unwrap(), true).is_err());
        assert!(validate_public_relay_ip("10.0.0.5".parse().unwrap(), false).is_err());
        assert!(validate_public_relay_ip("192.168.1.10".parse().unwrap(), false).is_err());
        assert!(validate_public_relay_ip("100.64.0.1".parse().unwrap(), false).is_err());
        assert!(validate_public_relay_ip("::1".parse().unwrap(), false).is_err());
        assert!(validate_public_relay_ip("::ffff:127.0.0.1".parse().unwrap(), false).is_err());
        assert!(validate_public_relay_ip("::ffff:169.254.169.254".parse().unwrap(), false).is_err());
        assert!(validate_public_relay_ip("fc00::1".parse().unwrap(), false).is_err());
        assert!(validate_public_relay_ip("fe80::1".parse().unwrap(), false).is_err());
        assert!(validate_public_relay_ip("1.1.1.1".parse().unwrap(), false).is_ok());
        assert!(validate_public_relay_ip("141.148.207.232".parse().unwrap(), false).is_ok());
    }
}
