use crate::store::AppStore;
use async_trait::async_trait;
use easyssh_core::known_hosts::{host_key_id, HostKeyStatus};
use easyssh_core::models::{AuthMethod, ConnectionProfile, HandshakeProgress};
use easyssh_core::shell::{shell_quote, validate_host, validate_port, validate_username};
use russh::client;
use russh::keys::{decode_secret_key, key::PrivateKeyWithHashAlg};
use russh_keys::ssh_key::{Algorithm, LineEnding, PrivateKey};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use base64::{engine::general_purpose::STANDARD_NO_PAD, Engine};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use zeroize::Zeroizing;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HostKeyPrompt {
    pub host_key_id: String,
    pub key_type: String,
    pub fingerprint_sha256: String,
    pub is_mismatch: bool,
    pub expected_fingerprint: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TestConnectResult {
    pub success: bool,
    pub rtt_ms: Option<u64>,
    pub steps: Vec<HandshakeProgress>,
    pub error: Option<String>,
    pub host_key_prompt: Option<HostKeyPrompt>,
}

pub(crate) struct TofuHandler {
    host: String,
    port: u16,
    store: Arc<AppStore>,
    trust_presented: bool,
    prompt: Arc<Mutex<Option<HostKeyPrompt>>>,
}

#[async_trait]
impl client::Handler for TofuHandler {
    type Error = russh::Error;

    async fn check_server_key(
        &mut self,
        server_public_key: &russh::keys::PublicKey,
    ) -> Result<bool, Self::Error> {
        let key_type = server_public_key.algorithm().to_string();
        let fp = format!(
            "SHA256:{}",
            STANDARD_NO_PAD.encode(Sha256::digest(
                server_public_key
                    .to_bytes()
                    .map_err(|_| russh::Error::UnknownKey)?
            ))
        );
        let mut kh = self.store.known_hosts_store();
        match kh.verify(&self.host, self.port, &key_type, &fp) {
            HostKeyStatus::Trusted => {
                let _ = self.store.save_known_hosts(&kh);
                Ok(true)
            }
            HostKeyStatus::Unknown { .. } => {
                if self.trust_presented {
                    kh.trust(&self.host, self.port, &key_type, &fp);
                    let _ = self.store.save_known_hosts(&kh);
                    Ok(true)
                } else {
                    *self.prompt.lock().unwrap() = Some(HostKeyPrompt {
                        host_key_id: host_key_id(&self.host, self.port),
                        key_type,
                        fingerprint_sha256: fp,
                        is_mismatch: false,
                        expected_fingerprint: None,
                    });
                    Ok(false)
                }
            }
            HostKeyStatus::Changed { expected_fingerprint, .. } => {
                if self.trust_presented {
                    kh.trust(&self.host, self.port, &key_type, &fp);
                    let _ = self.store.save_known_hosts(&kh);
                    Ok(true)
                } else {
                    *self.prompt.lock().unwrap() = Some(HostKeyPrompt {
                        host_key_id: host_key_id(&self.host, self.port),
                        key_type,
                        fingerprint_sha256: fp,
                        is_mismatch: true,
                        expected_fingerprint: Some(expected_fingerprint),
                    });
                    Ok(false)
                }
            }
        }
    }
}

pub fn generate_ed25519(comment: &str, passphrase: Option<&str>) -> Result<(String, String), String> {
    let mut rng = rand::rngs::OsRng;
    let mut key = PrivateKey::random(&mut rng, Algorithm::Ed25519)
        .map_err(|e| format!("Ed25519 generation failed: {e}"))?;
    key.set_comment(comment);
    if let Some(pass) = passphrase.filter(|p| !p.is_empty()) {
        key = key
            .encrypt(&mut rng, pass)
            .map_err(|e| format!("Failed encrypting private key: {e}"))?;
    }
    let private_pem = key
        .to_openssh(LineEnding::LF)
        .map_err(|e| format!("Failed formatting private key: {e}"))?
        .to_string();
    let public_key = key
        .public_key()
        .to_openssh()
        .map_err(|e| format!("Failed formatting public key: {e}"))?;
    Ok((private_pem, public_key))
}

pub(crate) async fn open_authenticated_session(
    store: Arc<AppStore>,
    profile: &ConnectionProfile,
    password_opt: Option<String>,
    passphrase_opt: Option<String>,
    trust_host_key: bool,
    steps: &mut [HandshakeProgress],
    out_prompt: &mut Option<HostKeyPrompt>,
) -> Result<(client::Handle<TofuHandler>, u64), String> {
    validate_host(&profile.host).map_err(|e| e.to_string())?;
    validate_port(profile.port).map_err(|e| e.to_string())?;
    validate_username(&profile.username).map_err(|e| e.to_string())?;

    let config = Arc::new(client::Config {
        inactivity_timeout: Some(Duration::from_secs(30)),
        keepalive_interval: Some(Duration::from_secs(20)),
        keepalive_max: 3,
        ..Default::default()
    });
    let prompt = Arc::new(Mutex::new(None));
    let handler = TofuHandler {
        host: profile.host.clone(),
        port: profile.port,
        store: store.clone(),
        trust_presented: trust_host_key,
        prompt: prompt.clone(),
    };

    let t0 = Instant::now();
    steps[0].state = "active".into();
    let mut handle = tokio::time::timeout(
        Duration::from_secs(15),
        client::connect(config, (profile.host.as_str(), profile.port), handler),
    )
    .await
    .map_err(|_| "TCP/SSH handshake timed out after 15s".to_string())?
    .map_err(|e| {
        if let Some(p) = prompt.lock().unwrap().take() {
            *out_prompt = Some(p);
            "Host key verification required".to_string()
        } else {
            format!("Connection failed: {e}")
        }
    })?;
    let tcp_ms = t0.elapsed().as_millis() as u64;
    steps[0].state = "done".into();
    steps[0].elapsed_ms = Some(tcp_ms);
    steps[1].state = "done".into();
    steps[1].elapsed_ms = Some(tcp_ms);

    let t_auth = Instant::now();
    steps[2].state = "active".into();
    let authed = match (&profile.auth_method, password_opt) {
        (AuthMethod::Password, Some(pwd)) | (_, Some(pwd)) if profile.auth_method == AuthMethod::Password || !pwd.is_empty() => {
            let z_pwd = Zeroizing::new(pwd);
            handle
                .authenticate_password(&profile.username, z_pwd.as_str())
                .await
                .map_err(|e| format!("Password auth error: {e}"))?
        }
        (AuthMethod::PrivateKey, _) => {
            let (pem, key_pass) = if let Some(ref kid) = profile.key_id {
                let blob = store.get_key_blob(kid)?;
                (Zeroizing::new(blob.private_pem), passphrase_opt.or(blob.passphrase))
            } else if !profile.private_key_path.is_empty() {
                let raw = std::fs::read_to_string(&profile.private_key_path)
                    .map_err(|e| format!("Failed reading key file: {e}"))?;
                (Zeroizing::new(raw), passphrase_opt)
            } else {
                return Err("No SSH key selected or key file path provided".to_string());
            };
            let key_pair = decode_secret_key(pem.as_str(), key_pass.as_deref())
                .map_err(|e| format!("Failed decoding private key (check passphrase): {e}"))?;
            let hash_alg = match key_pair.algorithm() {
                Algorithm::Rsa { .. } => Some(russh::keys::HashAlg::Sha512),
                _ => None,
            };
            let with_hash = PrivateKeyWithHashAlg::new(Arc::new(key_pair), hash_alg)
                .map_err(|e| format!("Invalid key hash algorithm: {e}"))?;
            handle
                .authenticate_publickey(&profile.username, with_hash)
                .await
                .map_err(|e| format!("Public key auth error: {e}"))?
        }
        _ => return Err("No credentials provided".to_string()),
    };

    if !authed {
        steps[2].state = "error".into();
        return Err("Authentication rejected (no auto-retry to prevent Fail2Ban lockout).".to_string());
    }
    let auth_ms = t_auth.elapsed().as_millis() as u64;
    steps[2].state = "done".into();
    steps[2].elapsed_ms = Some(auth_ms);

    Ok((handle, tcp_ms + auth_ms))
}

pub async fn test_connect(
    store: Arc<AppStore>,
    profile_id: &str,
    trust_host_key: bool,
) -> TestConnectResult {
    let Some((profile, pwd, pass)) = store.get_profile(profile_id) else {
        return TestConnectResult {
            success: false,
            rtt_ms: None,
            steps: vec![],
            error: Some("Profile not found".into()),
            host_key_prompt: None,
        };
    };

    let mut steps = vec![
        HandshakeProgress {
            step: 1,
            total_steps: 4,
            label: format!("TCP socket ({}:{})", profile.host, profile.port),
            state: "pending".into(),
            elapsed_ms: None,
        },
        HandshakeProgress {
            step: 2,
            total_steps: 4,
            label: "Verify host key (TOFU)".into(),
            state: "pending".into(),
            elapsed_ms: None,
        },
        HandshakeProgress {
            step: 3,
            total_steps: 4,
            label: format!(
                "Authenticate ({})",
                if profile.auth_method == AuthMethod::Password {
                    "password"
                } else {
                    "private key"
                }
            ),
            state: "pending".into(),
            elapsed_ms: None,
        },
        HandshakeProgress {
            step: 4,
            total_steps: 4,
            label: "Open SSH session probe".into(),
            state: "pending".into(),
            elapsed_ms: None,
        },
    ];

    let mut captured_prompt = None;
    match open_authenticated_session(
        store.clone(),
        &profile,
        pwd,
        pass,
        trust_host_key,
        &mut steps,
        &mut captured_prompt,
    )
    .await
    {
        Ok((handle, rtt_ms)) => {
            let t4 = Instant::now();
            steps[3].state = "active".into();
            let ch_res = handle.channel_open_session().await;
            match ch_res {
                Ok(ch) => {
                    let _ = ch.close().await;
                    steps[3].state = "done".into();
                    steps[3].elapsed_ms = Some(t4.elapsed().as_millis() as u64);
                    let _ = store.mark_connected(profile_id);
                    let _ = handle.disconnect(russh::Disconnect::ByApplication, "", "en").await;
                    TestConnectResult {
                        success: true,
                        rtt_ms: Some(rtt_ms),
                        steps,
                        error: None,
                        host_key_prompt: None,
                    }
                }
                Err(e) => {
                    steps[3].state = "error".into();
                    TestConnectResult {
                        success: false,
                        rtt_ms: None,
                        steps,
                        error: Some(format!("Session channel failed: {e}")),
                        host_key_prompt: None,
                    }
                }
            }
        }
        Err(err) => {
            if captured_prompt.is_some() {
                steps[1].state = "error".into();
            } else if steps.iter().all(|s| s.state != "error") {
                if let Some(s) = steps.iter_mut().find(|s| s.state == "active" || s.state == "pending") {
                    s.state = "error".into();
                }
            }
            TestConnectResult {
                success: false,
                rtt_ms: None,
                steps,
                error: Some(err),
                host_key_prompt: captured_prompt,
            }
        }
    }
}

pub async fn deploy_public_key(
    store: Arc<AppStore>,
    key_id: &str,
    profile_id: &str,
    password_override: Option<String>,
) -> Result<String, String> {
    let key_blob = store.get_key_blob(key_id)?;
    let (profile, pwd, pass) = store
        .get_profile(profile_id)
        .ok_or_else(|| "Profile not found".to_string())?;
    let mut steps = vec![
        HandshakeProgress { step: 1, total_steps: 4, label: "TCP".into(), state: "pending".into(), elapsed_ms: None },
        HandshakeProgress { step: 2, total_steps: 4, label: "TOFU".into(), state: "pending".into(), elapsed_ms: None },
        HandshakeProgress { step: 3, total_steps: 4, label: "Auth".into(), state: "pending".into(), elapsed_ms: None },
        HandshakeProgress { step: 4, total_steps: 4, label: "Install".into(), state: "pending".into(), elapsed_ms: None },
    ];
    let mut captured_prompt = None;
    let (handle, _) = open_authenticated_session(
        store,
        &profile,
        password_override.or(pwd),
        pass,
        false,
        &mut steps,
        &mut captured_prompt,
    )
    .await?;

    let pub_clean = key_blob.public_key.trim().replace(['\r', '\n'], "");
    let quoted_pub = shell_quote(&pub_clean).map_err(|e| e.to_string())?;
    let cmd = format!(
        "mkdir -p ~/.ssh && chmod 700 ~/.ssh && touch ~/.ssh/authorized_keys && (grep -qxF {quoted_pub} ~/.ssh/authorized_keys || printf '%s\\n' {quoted_pub} >> ~/.ssh/authorized_keys) && chmod 600 ~/.ssh/authorized_keys && echo OK"
    );
    let mut ch = handle
        .channel_open_session()
        .await
        .map_err(|e| format!("Channel open failed: {e}"))?;
    ch.exec(true, cmd)
        .await
        .map_err(|e| format!("Exec failed: {e}"))?;
    let mut out = String::new();
    while let Some(msg) = ch.wait().await {
        if let russh::ChannelMsg::Data { data } = msg {
            out.push_str(&String::from_utf8_lossy(&data));
        }
    }
    let _ = handle.disconnect(russh::Disconnect::ByApplication, "", "en").await;
    if out.contains("OK") {
        Ok(format!("Public key deployed to {}@{}.", profile.username, profile.host))
    } else {
        Err("Remote server did not confirm authorized_keys install.".to_string())
    }
}

