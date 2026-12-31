mod config;
mod crypto;
mod db;
mod legal;
mod rate_limit;
mod relay;
mod webauthn;

use axum::{
    extract::{ConnectInfo, Request, State, WebSocketUpgrade},
    http::{header, HeaderMap, HeaderValue, Method, StatusCode},
    middleware::{self, Next},
    response::{Html, IntoResponse, Response},
    routing::{delete, get, post, put},
    Json, Router,
};
use base64::{engine::general_purpose::STANDARD as B64, Engine};
use config::AppConfig;
use easyssh_core::shell::{validate_host, validate_port, validate_public_relay_ip};
use lettre::{
    message::header::ContentType, transport::smtp::authentication::Credentials, AsyncSmtpTransport,
    AsyncTransport, Message as MailMessage, Tokio1Executor,
};
use std::time::Instant;
use tokio::io::AsyncReadExt;
use tokio::net::TcpStream;
use crypto::{
    aead_decrypt, aead_encrypt, generate_backup_codes, generate_totp_secret_b32, hash_password,
    random_token_b64, sha256_hex, sign_jwt, verify_jwt, verify_password, verify_totp_code,
    JwtClaims,
};
use db::Db;
use rate_limit::RateLimiter;
use relay::RelayCounter;
use serde::{Deserialize, Serialize};
use serde_json::json;
use std::net::SocketAddr;
use tower_http::services::{ServeDir, ServeFile};

#[derive(Clone)]
struct AppState {
    cfg: AppConfig,
    db: Db,
    limiter: RateLimiter,
    relay_counter: RelayCounter,
}

fn client_ip(headers: &HeaderMap, peer: SocketAddr) -> String {
    if let Some(cf) = headers.get("cf-connecting-ip").and_then(|v| v.to_str().ok()) {
        return cf.trim().to_string();
    }
    peer.ip().to_string()
}

fn extract_bearer(headers: &HeaderMap) -> Option<String> {
    headers
        .get(header::AUTHORIZATION)
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.strip_prefix("Bearer "))
        .map(|s| s.trim().to_string())
}

fn extract_cookie(headers: &HeaderMap, name: &str) -> Option<String> {
    let raw = headers.get(header::COOKIE)?.to_str().ok()?;
    for part in raw.split(';') {
        if let Some((k, v)) = part.trim().split_once('=') {
            if k == name {
                return Some(v.to_string());
            }
        }
    }
    None
}

fn cookie_attrs(headers: &HeaderMap, default_path: &str, secure: bool) -> (String, String) {
    let prefix = headers
        .get("x-forwarded-prefix")
        .and_then(|v| v.to_str().ok())
        .map(|s| s.trim().trim_end_matches('/'))
        .unwrap_or("");
    let sec = if secure { "; Secure" } else { "" };
    if prefix == "/easyssh" {
        (format!("; Path=/easyssh/v1/auth"), sec.to_string())
    } else {
        (format!("; Path={default_path}"), sec.to_string())
    }
}

fn refresh_cookie_header(headers: &HeaderMap, token: &str, max_age_secs: i64, secure: bool) -> String {
    let (path_attr, sec) = cookie_attrs(headers, "/v1/auth", secure);
    format!("easyssh_rt={token}; HttpOnly; SameSite=Strict{path_attr}; Max-Age={max_age_secs}{sec}")
}

fn trust_2fa_cookie_header(headers: &HeaderMap, token: &str, max_age_secs: i64, secure: bool) -> String {
    let (path_attr, sec) = cookie_attrs(headers, "/v1/auth", secure);
    format!("easyssh_2fa_trust={token}; HttpOnly; SameSite=Strict{path_attr}; Max-Age={max_age_secs}{sec}")
}

fn user_json(state: &AppState, user: &db::UserRow) -> serde_json::Value {
    let is_owner = state.cfg.is_owner_email(&user.email);
    let self_cancel_allowed = match user.deletion_requested_at.as_deref() {
        Some(req_s) => chrono::DateTime::parse_from_rfc3339(req_s)
            .map(|dt| chrono::Utc::now() < dt.with_timezone(&chrono::Utc) + chrono::Duration::days(30))
            .unwrap_or(false),
        None => true,
    };
    json!({
        "id": user.id,
        "email": user.email,
        "recoveryMode": user.recovery_mode,
        "totpEnabled": user.totp_enabled,
        "deletionRequestedAt": user.deletion_requested_at,
        "deletionScheduledAt": user.deletion_scheduled_at,
        "selfCancelAllowed": self_cancel_allowed,
        "lastActivityAt": user.last_activity_at,
        "inactivityDeleteDays": if is_owner && user.inactivity_delete_days.is_none() { None } else { user.inactivity_delete_days },
        "neverDeleteApproved": user.never_delete_approved || is_owner,
        "isOwner": is_owner,
        "acceptedLegalVersion": user.accepted_legal_version,
    })
}

fn is_native_client(headers: &HeaderMap) -> bool {
    headers
        .get("x-easyssh-client")
        .and_then(|v| v.to_str().ok())
        .map(|s| s.starts_with("easyssh-desktop/") || s.starts_with("easyssh-android/"))
        .unwrap_or(false)
}

fn auth_response(
    state: &AppState,
    headers: &HeaderMap,
    user: &db::UserRow,
    device_label: &str,
    trusted_device_token: Option<String>,
) -> Result<Response, (StatusCode, Json<serde_json::Value>)> {
    let now = chrono::Utc::now().timestamp();
    let access_token = sign_jwt(
        &JwtClaims {
            sub: user.id.clone(),
            email: user.email.clone(),
            iat: now,
            exp: now + 900, // 15 min access token kept in RAM only
        },
        &state.cfg.jwt_secret,
    )
    .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?;

    let rt = random_token_b64();
    let rt_hash = sha256_hex(&rt);
    state
        .db
        .create_refresh_session(&user.id, &rt_hash, device_label, 30)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?;

    let native = is_native_client(headers);
    state.db.touch_user_activity(&user.id);
    let mut payload = json!({
        "accessToken": access_token,
        "user": user_json(state, user),
        "legalVersion": legal::LEGAL_VERSION,
    });
    if native {
        payload["refreshToken"] = json!(rt);
        if let Some(ref td) = trusted_device_token {
            payload["trustedDeviceToken"] = json!(td);
        }
    }

    let mut resp = Json(payload).into_response();
    let cookie = refresh_cookie_header(headers, &rt, 30 * 86400, state.cfg.cookie_secure);
    resp.headers_mut()
        .append(header::SET_COOKIE, HeaderValue::from_str(&cookie).unwrap());
    if let Some(td) = trusted_device_token {
        let tc = trust_2fa_cookie_header(headers, &td, 30 * 86400, state.cfg.cookie_secure);
        resp.headers_mut()
            .append(header::SET_COOKIE, HeaderValue::from_str(&tc).unwrap());
    }
    Ok(resp)
}

fn is_deletion_expired(user: &db::UserRow) -> bool {
    let Some(ref sched) = user.deletion_scheduled_at else {
        return false;
    };
    chrono::DateTime::parse_from_rfc3339(sched)
        .map(|dt| dt.with_timezone(&chrono::Utc) <= chrono::Utc::now())
        .unwrap_or(false)
}

fn require_active_user_row(
    state: &AppState,
    claims: &JwtClaims,
    allow_pending_deletion: bool,
) -> Result<db::UserRow, (StatusCode, Json<serde_json::Value>)> {
    let Some(user) = state
        .db
        .get_user_by_id(&claims.sub)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?
    else {
        return Err((StatusCode::UNAUTHORIZED, Json(json!({ "error": "Account not found" }))));
    };
    if is_deletion_expired(&user) {
        let _ = state.db.hard_delete_account(&user.id);
        return Err((StatusCode::UNAUTHORIZED, Json(json!({ "error": "Account has been permanently deleted" }))));
    }
    if !allow_pending_deletion && user.deletion_scheduled_at.is_some() {
        return Err((
            StatusCode::FORBIDDEN,
            Json(json!({ "error": "Account deletion is scheduled — cancel deletion to resume sync or relay." })),
        ));
    }
    Ok(user)
}

fn require_user(state: &AppState, headers: &HeaderMap) -> Result<JwtClaims, (StatusCode, Json<serde_json::Value>)> {
    let tok = extract_bearer(headers)
        .ok_or_else(|| (StatusCode::UNAUTHORIZED, Json(json!({ "error": "Missing bearer token" }))))?;
    verify_jwt(&tok, &state.cfg.jwt_secret)
        .map_err(|e| (StatusCode::UNAUTHORIZED, Json(json!({ "error": e }))))
}

async fn cors_mw(State(state): State<AppState>, req: Request, next: Next) -> Response {
    let origin = req
        .headers()
        .get(header::ORIGIN)
        .and_then(|v| v.to_str().ok())
        .map(|s| s.to_string());
    let allowed = origin
        .as_deref()
        .map(|o| state.cfg.is_cors_origin_allowed(o))
        .unwrap_or(false);

    if req.method() == Method::OPTIONS {
        let mut resp = StatusCode::NO_CONTENT.into_response();
        let h = resp.headers_mut();
        h.insert(header::VARY, HeaderValue::from_static("Origin"));
        if allowed {
            if let Some(o) = origin.as_deref().and_then(|s| HeaderValue::from_str(s).ok()) {
                h.insert(header::ACCESS_CONTROL_ALLOW_ORIGIN, o);
                h.insert(
                    header::ACCESS_CONTROL_ALLOW_CREDENTIALS,
                    HeaderValue::from_static("true"),
                );
                h.insert(
                    header::ACCESS_CONTROL_ALLOW_METHODS,
                    HeaderValue::from_static("GET, POST, PUT, DELETE, OPTIONS"),
                );
                h.insert(
                    header::ACCESS_CONTROL_ALLOW_HEADERS,
                    HeaderValue::from_static("Authorization, Content-Type, X-EasySSH-Client"),
                );
                h.insert(
                    header::ACCESS_CONTROL_MAX_AGE,
                    HeaderValue::from_static("86400"),
                );
            }
        }
        return resp;
    }

    let mut resp = next.run(req).await;
    let h = resp.headers_mut();
    h.append(header::VARY, HeaderValue::from_static("Origin"));
    if allowed {
        if let Some(o) = origin.as_deref().and_then(|s| HeaderValue::from_str(s).ok()) {
            h.insert(header::ACCESS_CONTROL_ALLOW_ORIGIN, o);
            h.insert(
                header::ACCESS_CONTROL_ALLOW_CREDENTIALS,
                HeaderValue::from_static("true"),
            );
        }
    }
    resp
}

async fn security_headers_mw(req: Request, next: Next) -> Response {
    let path = req.uri().path().to_string();
    let mut resp = next.run(req).await;
    let h = resp.headers_mut();
    h.insert("x-content-type-options", HeaderValue::from_static("nosniff"));
    h.insert("x-frame-options", HeaderValue::from_static("DENY"));
    h.insert("referrer-policy", HeaderValue::from_static("no-referrer"));
    h.insert("permissions-policy", HeaderValue::from_static("camera=(), microphone=(), geolocation=()"));
    if path.starts_with("/v1/") || path.starts_with("/ws/") || path.starts_with("/account/") {
        h.insert(header::CACHE_CONTROL, HeaderValue::from_static("no-store, private"));
    }
    resp
}

// ─── Request DTOs ──────────────────────────────────────────────────────────

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct RegisterReq {
    email: String,
    password: String,
    recovery_mode: Option<String>,
    device_label: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct LoginReq {
    email: String,
    password: String,
    device_label: Option<String>,
    trusted_device_token: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Login2faReq {
    challenge_id: String,
    code: String,
    device_label: Option<String>,
    #[serde(default)]
    trust_device_30_days: bool,
}

#[derive(Deserialize, Default)]
#[serde(rename_all = "camelCase")]
struct RefreshBodyReq {
    refresh_token: Option<String>,
    device_label: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct TotpCodeReq {
    code: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct ForgotReq {
    email: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct ResetReq {
    token: String,
    new_password: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct PutVaultReq {
    expected_version: i64,
    ciphertext_b64: String,
    nonce_b64: String,
    kdf_salt_b64: String,
    client_wrapped_dek_b64: String,
    dek_for_easy_recovery_b64: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SwitchModeReq {
    target_mode: String, // "easy_recovery" | "zero_knowledge"
    dek_for_easy_recovery_b64: Option<String>,
    prune_snapshots: Option<bool>,
}

// ─── Auth Handlers ─────────────────────────────────────────────────────────

async fn register(
    State(state): State<AppState>,
    ConnectInfo(peer): ConnectInfo<SocketAddr>,
    headers: HeaderMap,
    Json(req): Json<RegisterReq>,
) -> Result<Response, (StatusCode, Json<serde_json::Value>)> {
    let ip = client_ip(&headers, peer);
    if !state.limiter.check(&format!("reg:{ip}"), 10, 300) {
        return Err((StatusCode::TOO_MANY_REQUESTS, Json(json!({ "error": "Rate limit exceeded" }))));
    }
    let email = req.email.trim().to_ascii_lowercase();
    if !email.contains('@') || req.password.len() < 10 {
        return Err((StatusCode::BAD_REQUEST, Json(json!({ "error": "Valid email and password (10+ chars) required" }))));
    }
    let mode = match req.recovery_mode.as_deref() {
        Some("zero_knowledge") => "zero_knowledge",
        _ => "easy_recovery",
    };
    let hash = hash_password(&req.password)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?;
    let user = state
        .db
        .create_user(&email, &hash, mode)
        .map_err(|e| (StatusCode::CONFLICT, Json(json!({ "error": e }))))?;
    auth_response(
        &state,
        &headers,
        &user,
        req.device_label.as_deref().unwrap_or("Web/Client"),
        None,
    )
}

async fn login(
    State(state): State<AppState>,
    ConnectInfo(peer): ConnectInfo<SocketAddr>,
    headers: HeaderMap,
    Json(req): Json<LoginReq>,
) -> Result<Response, (StatusCode, Json<serde_json::Value>)> {
    let ip = client_ip(&headers, peer);
    if !state.limiter.check(&format!("login:{ip}"), 20, 300) {
        return Err((StatusCode::TOO_MANY_REQUESTS, Json(json!({ "error": "Rate limit exceeded" }))));
    }
    let email = req.email.trim().to_ascii_lowercase();
    let Some(user) = state
        .db
        .get_user_by_email(&email)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?
    else {
        return Err((StatusCode::UNAUTHORIZED, Json(json!({ "error": "Invalid email or password" }))));
    };
    if is_deletion_expired(&user) {
        let _ = state.db.hard_delete_account(&user.id);
        return Err((StatusCode::UNAUTHORIZED, Json(json!({ "error": "Invalid email or password" }))));
    }
    if !verify_password(&req.password, &user.password_hash) {
        return Err((StatusCode::UNAUTHORIZED, Json(json!({ "error": "Invalid email or password" }))));
    }
    if user.totp_enabled {
        let trust_tok = extract_cookie(&headers, "easyssh_2fa_trust")
            .or_else(|| req.trusted_device_token.clone().filter(|s| !s.trim().is_empty()));
        let trusted = match trust_tok {
            Some(tok) => state
                .db
                .is_trusted_2fa_device(&user.id, &sha256_hex(&tok))
                .unwrap_or(false),
            None => false,
        };
        if !trusted {
            let ch_id = state
                .db
                .create_challenge(&user.id, "login_2fa", 300)
                .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?;
            return Ok(Json(json!({
                "requires2fa": true,
                "challengeId": ch_id,
            }))
            .into_response());
        }
    }
    auth_response(
        &state,
        &headers,
        &user,
        req.device_label.as_deref().unwrap_or("Web/Client"),
        None,
    )
}

async fn login_2fa(
    State(state): State<AppState>,
    ConnectInfo(peer): ConnectInfo<SocketAddr>,
    headers: HeaderMap,
    Json(req): Json<Login2faReq>,
) -> Result<Response, (StatusCode, Json<serde_json::Value>)> {
    let ip = client_ip(&headers, peer);
    if !state.limiter.check(&format!("2fa:{ip}"), 15, 300) {
        return Err((StatusCode::TOO_MANY_REQUESTS, Json(json!({ "error": "Rate limit exceeded" }))));
    }
    let Some(uid) = state
        .db
        .check_and_bump_challenge(&req.challenge_id, "login_2fa")
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?
    else {
        return Err((StatusCode::UNAUTHORIZED, Json(json!({ "error": "Challenge expired or too many attempts (max 5)" }))));
    };
    let Some(user) = state
        .db
        .get_user_by_id(&uid)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?
    else {
        return Err((StatusCode::UNAUTHORIZED, Json(json!({ "error": "Account not found" }))));
    };
    let mut ok = false;
    if let Some(enc) = &user.totp_secret_enc {
        if let Ok(raw) = aead_decrypt(&state.cfg.totp_enc_key, enc) {
            if let Ok(secret_b32) = String::from_utf8(raw) {
                if let Some(step) = verify_totp_code(&secret_b32, &req.code, chrono::Utc::now().timestamp(), user.last_totp_step) {
                    let _ = state.db.update_totp_step(&user.id, step);
                    ok = true;
                }
            }
        }
    }
    if !ok {
        // Fallback: single-use backup code
        let normalized = req.code.trim().to_ascii_uppercase();
        if state.db.consume_backup_code(&user.id, &sha256_hex(&normalized)).unwrap_or(false) {
            ok = true;
        }
    }
    if !ok {
        return Err((StatusCode::UNAUTHORIZED, Json(json!({ "error": "Invalid or replayed 2FA code" }))));
    }
    state.db.delete_challenge(&req.challenge_id);
    let trusted_tok = if req.trust_device_30_days {
        let td = random_token_b64();
        let label = req.device_label.as_deref().unwrap_or("Trusted Device");
        let _ = state
            .db
            .create_trusted_2fa_device(&user.id, &sha256_hex(&td), label, 30);
        Some(td)
    } else {
        None
    };
    auth_response(
        &state,
        &headers,
        &user,
        req.device_label.as_deref().unwrap_or("Web/Client"),
        trusted_tok,
    )
}

async fn refresh_token(
    State(state): State<AppState>,
    headers: HeaderMap,
    body: Option<Json<RefreshBodyReq>>,
) -> Result<Response, (StatusCode, Json<serde_json::Value>)> {
    let body_req = body.map(|b| b.0).unwrap_or_default();
    let rt = extract_cookie(&headers, "easyssh_rt")
        .or_else(|| body_req.refresh_token.filter(|s| !s.trim().is_empty()))
        .ok_or_else(|| (StatusCode::UNAUTHORIZED, Json(json!({ "error": "No refresh session" }))))?;
    let hash = sha256_hex(&rt);
    let Some(uid) = state
        .db
        .find_refresh_user(&hash)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?
    else {
        return Err((StatusCode::UNAUTHORIZED, Json(json!({ "error": "Invalid refresh session" }))));
    };
    let Some(user) = state
        .db
        .get_user_by_id(&uid)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?
    else {
        return Err((StatusCode::UNAUTHORIZED, Json(json!({ "error": "Account not found" }))));
    };
    if is_deletion_expired(&user) {
        let _ = state.db.hard_delete_account(&user.id);
        return Err((StatusCode::UNAUTHORIZED, Json(json!({ "error": "Account has been permanently deleted" }))));
    }
    // Rotate refresh token
    let _ = state.db.delete_refresh_token(&hash);
    auth_response(
        &state,
        &headers,
        &user,
        body_req.device_label.as_deref().unwrap_or("Rotated Session"),
        None,
    )
}

async fn logout(
    State(state): State<AppState>,
    headers: HeaderMap,
    body: Option<Json<RefreshBodyReq>>,
) -> Response {
    let rt = extract_cookie(&headers, "easyssh_rt")
        .or_else(|| body.and_then(|b| b.0.refresh_token).filter(|s| !s.trim().is_empty()));
    if let Some(tok) = rt {
        let _ = state.db.delete_refresh_token(&sha256_hex(&tok));
    }
    let mut resp = Json(json!({ "ok": true })).into_response();
    let clear = refresh_cookie_header(&headers, "", 0, state.cfg.cookie_secure);
    resp.headers_mut()
        .append(header::SET_COOKIE, HeaderValue::from_str(&clear).unwrap());
    resp
}

async fn revoke_trusted_2fa_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Response, (StatusCode, Json<serde_json::Value>)> {
    let claims = require_user(&state, &headers)?;
    let count = state
        .db
        .revoke_trusted_2fa_devices(&claims.sub)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?;
    let mut resp = Json(json!({ "ok": true, "revoked": count })).into_response();
    let clear = trust_2fa_cookie_header(&headers, "", 0, state.cfg.cookie_secure);
    resp.headers_mut()
        .append(header::SET_COOKIE, HeaderValue::from_str(&clear).unwrap());
    Ok(resp)
}

#[derive(Deserialize)]
struct DiagnoseReq {
    host: String,
    port: u16,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct DiagnoseResp {
    host: String,
    port: u16,
    tcp_reachable: bool,
    latency_ms: Option<u64>,
    ssh_banner: Option<String>,
    error: Option<String>,
}

async fn send_plain_email(smtp: config::SmtpConfig, to_email: String, subject: String, body: String) {
    let Ok(from_addr) = smtp.from.parse() else {
        tracing::error!("Invalid SMTP_FROM address");
        return;
    };
    let Ok(to_addr) = to_email.parse() else {
        return;
    };
    let Ok(email) = MailMessage::builder()
        .from(from_addr)
        .to(to_addr)
        .subject(subject)
        .header(ContentType::TEXT_PLAIN)
        .body(body)
    else {
        return;
    };
    let creds = Credentials::new(smtp.user.clone(), smtp.pass.to_string());
    let mailer_res = if smtp.port == 465 {
        AsyncSmtpTransport::<Tokio1Executor>::relay(&smtp.host)
            .map(|b| b.port(465).credentials(creds).build())
    } else {
        AsyncSmtpTransport::<Tokio1Executor>::starttls_relay(&smtp.host)
            .map(|b| b.port(smtp.port).credentials(creds).build())
    };
    match mailer_res {
        Ok(mailer) => {
            if let Err(e) = mailer.send(email).await {
                tracing::error!("Failed sending email: {e}");
            }
        }
        Err(e) => tracing::error!("SMTP transport init failed: {e}"),
    }
}

async fn send_reset_email(smtp: config::SmtpConfig, to_email: String, reset_url: String) {
    let body = format!(
        "Hello,\n\nA password reset was requested for your EasySSH account.\n\n\
         Reset link (expires in 30 minutes):\n{reset_url}\n\n\
         If you did not request this, you can safely ignore this email.\n\n— EasySSH"
    );
    send_plain_email(smtp, to_email, "EasySSH Password Reset".to_string(), body).await;
}

async fn forgot_password(
    State(state): State<AppState>,
    ConnectInfo(peer): ConnectInfo<SocketAddr>,
    headers: HeaderMap,
    Json(req): Json<ForgotReq>,
) -> Json<serde_json::Value> {
    let ip = client_ip(&headers, peer);
    let _ = state.limiter.check(&format!("fp:{ip}"), 5, 300);
    let email = req.email.trim().to_ascii_lowercase();
    // Always return generic confirmation to prevent account enumeration
    if let Ok(Some(user)) = state.db.get_user_by_email(&email) {
        let tok = random_token_b64();
        let _ = state.db.create_reset_token(&user.id, &sha256_hex(&tok), 1800);
        if let Some(smtp) = state.cfg.smtp.clone() {
            let encoded = tok.replace('+', "%2B").replace('/', "%2F").replace('=', "%3D");
            let url = format!("{}/?reset={encoded}", state.cfg.public_base_url.trim_end_matches('/'));
            tokio::spawn(send_reset_email(smtp, user.email.clone(), url));
            tracing::info!("Password reset email queued for user_id={} (mode={})", user.id, user.recovery_mode);
        } else {
            tracing::warn!("Password reset token created for user_id={} but SMTP is not configured", user.id);
        }
    }
    Json(json!({ "ok": true, "message": "If an account exists, reset instructions have been sent." }))
}

async fn reset_password(
    State(state): State<AppState>,
    Json(req): Json<ResetReq>,
) -> Result<Json<serde_json::Value>, (StatusCode, Json<serde_json::Value>)> {
    if req.new_password.len() < 10 {
        return Err((StatusCode::BAD_REQUEST, Json(json!({ "error": "Password must be at least 10 characters" }))));
    }
    let new_hash = hash_password(&req.new_password)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?;
    let Some(mode) = state
        .db
        .reset_password_with_token(&sha256_hex(&req.token), &new_hash)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?
    else {
        return Err((StatusCode::BAD_REQUEST, Json(json!({ "error": "Invalid or expired reset token" }))));
    };
    Ok(Json(json!({
        "ok": true,
        "recoveryMode": mode,
        "vaultPreserved": mode == "easy_recovery",
    })))
}

// ─── 2FA Handlers ──────────────────────────────────────────────────────────

async fn totp_setup(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, (StatusCode, Json<serde_json::Value>)> {
    let claims = require_user(&state, &headers)?;
    let secret_b32 = generate_totp_secret_b32();
    let enc = aead_encrypt(&state.cfg.totp_enc_key, secret_b32.as_bytes())
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?;
    state
        .db
        .set_totp_pending(&claims.sub, &enc)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?;
    let otpauth = format!("otpauth://totp/EasySSH:{}?secret={secret_b32}&issuer=EasySSH", claims.email);
    Ok(Json(json!({ "secret": secret_b32, "otpauthUrl": otpauth })))
}

async fn totp_enable(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(req): Json<TotpCodeReq>,
) -> Result<Json<serde_json::Value>, (StatusCode, Json<serde_json::Value>)> {
    let claims = require_user(&state, &headers)?;
    let user = state
        .db
        .get_user_by_id(&claims.sub)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?
        .ok_or_else(|| (StatusCode::UNAUTHORIZED, Json(json!({ "error": "User not found" }))))?;
    let enc = user
        .totp_secret_enc
        .ok_or_else(|| (StatusCode::BAD_REQUEST, Json(json!({ "error": "Call /v1/auth/2fa/setup first" }))))?;
    let raw = aead_decrypt(&state.cfg.totp_enc_key, &enc)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?;
    let secret_b32 = String::from_utf8(raw).unwrap_or_default();
    let Some(step) = verify_totp_code(&secret_b32, &req.code, chrono::Utc::now().timestamp(), 0) else {
        return Err((StatusCode::BAD_REQUEST, Json(json!({ "error": "Invalid 6-digit TOTP code" }))));
    };
    let codes = generate_backup_codes(8);
    let hashes: Vec<String> = codes.iter().map(|c| sha256_hex(c)).collect();
    state
        .db
        .enable_totp(&claims.sub, step, &hashes)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?;
    Ok(Json(json!({ "ok": true, "backupCodes": codes })))
}

async fn totp_disable(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, (StatusCode, Json<serde_json::Value>)> {
    let claims = require_user(&state, &headers)?;
    state
        .db
        .disable_totp(&claims.sub)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?;
    Ok(Json(json!({ "ok": true })))
}

// ─── Vault & GDPR Handlers ─────────────────────────────────────────────────

async fn get_vault(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, (StatusCode, Json<serde_json::Value>)> {
    let claims = require_user(&state, &headers)?;
    let _user = require_active_user_row(&state, &claims, false)?;
    let vault = state
        .db
        .get_vault(&claims.sub)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?;
    let snapshots = state.db.list_snapshots(&claims.sub).unwrap_or_default();
    Ok(Json(json!({ "vault": vault, "snapshots": snapshots })))
}

async fn put_vault(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(req): Json<PutVaultReq>,
) -> Result<Json<serde_json::Value>, (StatusCode, Json<serde_json::Value>)> {
    let claims = require_user(&state, &headers)?;
    let user = require_active_user_row(&state, &claims, false)?;
    let server_wrapped = if user.recovery_mode == "easy_recovery" {
        if let Some(dek_b64) = req.dek_for_easy_recovery_b64.as_deref() {
            let raw = B64
                .decode(dek_b64)
                .map_err(|_| (StatusCode::BAD_REQUEST, Json(json!({ "error": "Invalid DEK base64" }))))?;
            Some(
                aead_encrypt(&state.cfg.recovery_kms_key, &raw)
                    .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?,
            )
        } else {
            None
        }
    } else {
        None
    };

    match state.db.put_vault(
        &claims.sub,
        req.expected_version,
        &req.ciphertext_b64,
        &req.nonce_b64,
        &req.kdf_salt_b64,
        &user.recovery_mode,
        &req.client_wrapped_dek_b64,
        server_wrapped.as_deref(),
    ) {
        Ok(ver) => Ok(Json(json!({ "ok": true, "version": ver, "recoveryMode": user.recovery_mode }))),
        Err(e) if e.starts_with("CONFLICT:") => Err((
            StatusCode::CONFLICT,
            Json(json!({ "error": "Vault version conflict — pull latest before saving", "detail": e })),
        )),
        Err(e) => Err((StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e })))),
    }
}

async fn switch_recovery_mode(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(req): Json<SwitchModeReq>,
) -> Result<Json<serde_json::Value>, (StatusCode, Json<serde_json::Value>)> {
    let claims = require_user(&state, &headers)?;
    let target = req.target_mode.as_str();
    if !matches!(target, "easy_recovery" | "zero_knowledge") {
        return Err((StatusCode::BAD_REQUEST, Json(json!({ "error": "Mode must be easy_recovery or zero_knowledge" }))));
    }
    let wrapped = if target == "easy_recovery" {
        if let Some(b64) = req.dek_for_easy_recovery_b64.as_deref() {
            let raw = B64
                .decode(b64)
                .map_err(|_| (StatusCode::BAD_REQUEST, Json(json!({ "error": "Invalid DEK base64" }))))?;
            Some(
                aead_encrypt(&state.cfg.recovery_kms_key, &raw)
                    .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?,
            )
        } else {
            None
        }
    } else {
        None
    };
    state
        .db
        .switch_recovery_mode(&claims.sub, target, wrapped.as_deref(), req.prune_snapshots.unwrap_or(false))
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?;
    Ok(Json(json!({
        "ok": true,
        "recoveryMode": target,
        "serverDekWiped": target == "zero_knowledge",
    })))
}

async fn list_devices(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, (StatusCode, Json<serde_json::Value>)> {
    let claims = require_user(&state, &headers)?;
    let devices = state
        .db
        .list_devices(&claims.sub)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?;
    Ok(Json(json!({ "devices": devices })))
}

async fn export_account(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, (StatusCode, Json<serde_json::Value>)> {
    let claims = require_user(&state, &headers)?;
    let user = require_active_user_row(&state, &claims, true)?;
    let vault = state.db.get_vault(&claims.sub).ok().flatten();
    let snapshots = state.db.list_snapshots(&claims.sub).unwrap_or_default();
    let devices = state.db.list_devices(&claims.sub).unwrap_or_default();
    Ok(Json(json!({
        "exportedAt": chrono::Utc::now().to_rfc3339(),
        "user": {
            "id": user.id,
            "email": user.email,
            "recoveryMode": user.recovery_mode,
            "totpEnabled": user.totp_enabled,
            "createdAt": user.created_at,
            "deletionRequestedAt": user.deletion_requested_at,
            "deletionScheduledAt": user.deletion_scheduled_at,
        },
        "vault": vault,
        "snapshots": snapshots,
        "devices": devices,
    })))
}

async fn delete_vault_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, (StatusCode, Json<serde_json::Value>)> {
    let claims = require_user(&state, &headers)?;
    let _ = require_active_user_row(&state, &claims, false)?;
    state
        .db
        .delete_vault(&claims.sub)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?;
    Ok(Json(json!({ "ok": true })))
}

async fn delete_account_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Response, (StatusCode, Json<serde_json::Value>)> {
    let claims = require_user(&state, &headers)?;
    let user = require_active_user_row(&state, &claims, true)?;
    let (req_at, sched_at) = state
        .db
        .schedule_account_deletion(&claims.sub, 180)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?;
    let mut resp = Json(json!({
        "ok": true,
        "deletionRequested": true,
        "deletionRequestedAt": req_at,
        "deletionScheduledAt": sched_at,
        "selfCancelAllowed": true,
        "isOwner": state.cfg.is_owner_email(&user.email),
    }))
    .into_response();
    let clear_rt = refresh_cookie_header(&headers, "", 0, state.cfg.cookie_secure);
    let clear_2fa = trust_2fa_cookie_header(&headers, "", 0, state.cfg.cookie_secure);
    resp.headers_mut()
        .append(header::SET_COOKIE, HeaderValue::from_str(&clear_rt).unwrap());
    resp.headers_mut()
        .append(header::SET_COOKIE, HeaderValue::from_str(&clear_2fa).unwrap());
    Ok(resp)
}

async fn cancel_account_deletion_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Response, (StatusCode, Json<serde_json::Value>)> {
    let claims = require_user(&state, &headers)?;
    let user = require_active_user_row(&state, &claims, true)?;
    let is_owner = state.cfg.is_owner_email(&user.email);
    if !is_owner {
        if let Some(req_s) = user.deletion_requested_at.as_deref() {
            if let Ok(dt) = chrono::DateTime::parse_from_rfc3339(req_s) {
                if chrono::Utc::now() >= dt.with_timezone(&chrono::Utc) + chrono::Duration::days(30) {
                    return Err((
                        StatusCode::FORBIDDEN,
                        Json(json!({
                            "error": "The 30-day self-service cancellation window has passed. Submit a restoration request instead."
                        })),
                    ));
                }
            }
        }
    }
    state
        .db
        .cancel_account_deletion(&claims.sub)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?;
    let restored = require_active_user_row(&state, &claims, false)?;
    auth_response(&state, &headers, &restored, "Restored Account", None)
}

// ─── Retention, Owner Controls & Legal Handlers ────────────────────────────

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct RetentionUpdateReq {
    inactivity_delete_days: Option<i64>, // null = Never delete
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct RetentionRequestCreateReq {
    kind: String, // "never_delete" | "enable_auto_delete" | "restore" | "permanent_wipe"
    target_days: Option<i64>,
    #[serde(default)]
    note: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct LegalAckReq {
    version: String,
}

const ALLOWED_INACTIVITY_DAYS: [i64; 5] = [30, 60, 90, 180, 365];

async fn auth_me(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, (StatusCode, Json<serde_json::Value>)> {
    let claims = require_user(&state, &headers)?;
    let user = require_active_user_row(&state, &claims, true)?;
    state.db.touch_user_activity(&user.id);
    let requests = state.db.list_retention_requests_for_user(&user.id).unwrap_or_default();
    let recent_count = state.db.count_recent_retention_requests(&user.id, 1800).unwrap_or(0);
    Ok(Json(json!({
        "user": user_json(&state, &user),
        "legalVersion": legal::LEGAL_VERSION,
        "retentionRequests": requests,
        "retentionRequestsRemaining": if state.cfg.is_owner_email(&user.email) { 999 } else { (5 - recent_count).max(0) },
    })))
}

async fn get_retention(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, (StatusCode, Json<serde_json::Value>)> {
    auth_me(State(state), headers).await
}

async fn put_retention(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(req): Json<RetentionUpdateReq>,
) -> Result<Json<serde_json::Value>, (StatusCode, Json<serde_json::Value>)> {
    let claims = require_user(&state, &headers)?;
    let user = require_active_user_row(&state, &claims, true)?;
    let is_owner = state.cfg.is_owner_email(&user.email);
    let desired = req.inactivity_delete_days.filter(|&d| d > 0);
    if let Some(d) = desired {
        if !ALLOWED_INACTIVITY_DAYS.contains(&d) {
            return Err((
                StatusCode::BAD_REQUEST,
                Json(json!({ "error": "Choose one of: 30, 60, 90, 180, or 365 days." })),
            ));
        }
    }
    if !is_owner {
        if desired.is_none() && !user.never_delete_approved {
            return Err((
                StatusCode::FORBIDDEN,
                Json(json!({ "error": "Never-delete exemption requires administrator approval." })),
            ));
        }
        if desired.is_some() && user.never_delete_approved {
            return Err((
                StatusCode::FORBIDDEN,
                Json(json!({ "error": "Switching back from Never-delete to auto-deletion requires administrator approval." })),
            ));
        }
    } else if desired.is_none() {
        let _ = state.db.set_never_delete_approved(&user.id, true, None);
    } else {
        let _ = state.db.set_never_delete_approved(&user.id, false, desired);
    }
    if !is_owner {
        state
            .db
            .set_inactivity_delete_days(&user.id, desired)
            .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?;
    }
    let updated = require_active_user_row(&state, &claims, true)?;
    Ok(Json(json!({ "ok": true, "user": user_json(&state, &updated) })))
}

async fn create_retention_request_handler(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(req): Json<RetentionRequestCreateReq>,
) -> Result<Response, (StatusCode, Json<serde_json::Value>)> {
    let claims = require_user(&state, &headers)?;
    let user = require_active_user_row(&state, &claims, true)?;
    let is_owner = state.cfg.is_owner_email(&user.email);
    if !matches!(req.kind.as_str(), "never_delete" | "enable_auto_delete" | "restore" | "permanent_wipe") {
        return Err((StatusCode::BAD_REQUEST, Json(json!({ "error": "Invalid retention request kind." }))));
    }
    if req.kind == "enable_auto_delete" {
        let d = req.target_days.unwrap_or(0);
        if !ALLOWED_INACTIVITY_DAYS.contains(&d) {
            return Err((StatusCode::BAD_REQUEST, Json(json!({ "error": "targetDays must be 30, 60, 90, 180, or 365." }))));
        }
    }
    if !is_owner {
        let recent = state
            .db
            .count_recent_retention_requests(&user.id, 1800)
            .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?;
        if recent >= 5 {
            let mut resp = (
                StatusCode::TOO_MANY_REQUESTS,
                Json(json!({
                    "error": "Rate limit reached: maximum 5 retention requests per 30 minutes.",
                    "retryAfterSecs": 1800,
                })),
            )
                .into_response();
            resp.headers_mut().insert(header::RETRY_AFTER, HeaderValue::from_static("1800"));
            return Ok(resp);
        }
    }
    let clean_note: String = req.note.trim().chars().take(400).collect();
    let row = state
        .db
        .create_retention_request(&user.id, &req.kind, req.target_days, &clean_note)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?;

    if is_owner {
        // Owner requests execute immediately with zero restrictions.
        let resolved = state
            .db
            .resolve_retention_request(&row.id, true)
            .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?;
        return Ok(Json(json!({ "ok": true, "autoApprovedOwner": true, "request": resolved })).into_response());
    }

    if let (Some(smtp), Some(admin_to)) = (state.cfg.smtp.clone(), state.cfg.admin_notify_email.clone()) {
        let subj = format!("[EasySSH] Retention request: {} ({})", req.kind, user.email);
        let body = format!(
            "A user submitted a retention request on EasySSH.\n\n\
             Request ID: {}\nUser Email: {}\nKind: {}\nTarget Days: {:?}\nNote: {}\n\n\
             Approve or reject locally on the server:\n\
             easyssh-server retention approve {}\n\
             easyssh-server retention reject {}\n",
            row.id, user.email, row.kind, row.target_days, row.note, row.id, row.id
        );
        tokio::spawn(send_plain_email(smtp, admin_to, subj, body));
    }
    let recent_after = state.db.count_recent_retention_requests(&user.id, 1800).unwrap_or(1);
    Ok(Json(json!({
        "ok": true,
        "request": row,
        "retentionRequestsRemaining": (5 - recent_after).max(0),
    }))
    .into_response())
}

async fn legal_meta() -> Json<serde_json::Value> {
    Json(json!({
        "legalVersion": legal::LEGAL_VERSION,
        "updatedAt": legal::LEGAL_UPDATED_AT,
        "summaryBullets": legal::LEGAL_SUMMARY_BULLETS,
        "urls": {
            "privacy": "https://easyssh.pranavakshit.in/privacy",
            "eula": "https://easyssh.pranavakshit.in/eula",
            "tnc": "https://easyssh.pranavakshit.in/tnc",
        }
    }))
}

async fn acknowledge_legal(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(req): Json<LegalAckReq>,
) -> Result<Json<serde_json::Value>, (StatusCode, Json<serde_json::Value>)> {
    let claims = require_user(&state, &headers)?;
    let _ = require_active_user_row(&state, &claims, true)?;
    let ver = req.version.trim();
    if ver.is_empty() || ver.len() > 64 {
        return Err((StatusCode::BAD_REQUEST, Json(json!({ "error": "Invalid legal version" }))));
    }
    state
        .db
        .set_accepted_legal_version(&claims.sub, ver)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?;
    Ok(Json(json!({ "ok": true, "acceptedLegalVersion": ver })))
}

async fn assetlinks_json(State(state): State<AppState>) -> Json<serde_json::Value> {
    Json(json!([{
        "relation": ["delegate_permission/common.handle_all_urls", "delegate_permission/common.get_login_creds"],
        "target": {
            "namespace": "android_app",
            "package_name": "in.pranavakshit.easyssh",
            "sha256_cert_fingerprints": [state.cfg.android_cert_sha256],
        }
    }]))
}

// ─── Passkeys (WebAuthn) ───────────────────────────────────────────────────

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct PasskeyRegVerifyReq {
    challenge_id: String,
    client_data_json: String,
    attestation_object: String,
    #[serde(default)]
    transports: String,
    #[serde(default)]
    device_label: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct PasskeyUnlockOptReq {
    email: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct PasskeyUnlockVerifyReq {
    challenge_id: String,
    credential_id: String,
    client_data_json: String,
    authenticator_data: String,
    signature: String,
    #[serde(default)]
    device_label: String,
}

fn allowed_webauthn_origins(cfg: &AppConfig) -> Vec<String> {
    let mut out = vec![cfg.allowed_origin.clone()];
    if let Some(a) = webauthn::android_apk_origin(&cfg.android_cert_sha256) {
        out.push(a);
    }
    if cfg.allow_dev_origin {
        out.push("http://localhost:1420".into());
        out.push("http://127.0.0.1:1420".into());
    }
    out
}

async fn passkey_register_options(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, (StatusCode, Json<serde_json::Value>)> {
    use base64::engine::general_purpose::URL_SAFE_NO_PAD as B64U;
    let claims = require_user(&state, &headers)?;
    let user = require_active_user_row(&state, &claims, false)?;
    let mut raw = [0u8; 32];
    rand::RngCore::fill_bytes(&mut rand::rngs::OsRng, &mut raw);
    let challenge = B64U.encode(raw);
    let ch_id = state
        .db
        .create_webauthn_challenge(Some(&user.id), &challenge, "register", 300)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?;
    let existing = state.db.list_passkeys(&user.id).unwrap_or_default();
    let exclude: Vec<_> = existing
        .into_iter()
        .map(|k| json!({ "type": "public-key", "id": k.credential_id }))
        .collect();
    Ok(Json(json!({
        "challengeId": ch_id,
        "publicKey": {
            "rp": { "name": "EasySSH", "id": state.cfg.webauthn_rp_id },
            "user": {
                "id": B64U.encode(user.id.as_bytes()),
                "name": user.email,
                "displayName": user.email,
            },
            "challenge": challenge,
            "pubKeyCredParams": [
                { "type": "public-key", "alg": -7 },
                { "type": "public-key", "alg": -8 }
            ],
            "timeout": 60000,
            "attestation": "none",
            "authenticatorSelection": {
                "userVerification": "preferred",
                "residentKey": "preferred"
            },
            "excludeCredentials": exclude,
        }
    })))
}

async fn passkey_register_verify(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(req): Json<PasskeyRegVerifyReq>,
) -> Result<Json<serde_json::Value>, (StatusCode, Json<serde_json::Value>)> {
    let claims = require_user(&state, &headers)?;
    let user = require_active_user_row(&state, &claims, false)?;
    let Some((Some(uid), challenge)) = state
        .db
        .consume_webauthn_challenge(&req.challenge_id, "register")
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?
    else {
        return Err((StatusCode::BAD_REQUEST, Json(json!({ "error": "Invalid or expired passkey challenge" }))));
    };
    if uid != user.id {
        return Err((StatusCode::FORBIDDEN, Json(json!({ "error": "Challenge user mismatch" }))));
    }
    let parsed = webauthn::verify_registration(
        &req.client_data_json,
        &req.attestation_object,
        &challenge,
        &state.cfg.webauthn_rp_id,
        &allowed_webauthn_origins(&state.cfg),
    )
    .map_err(|e| (StatusCode::BAD_REQUEST, Json(json!({ "error": e }))))?;
    let label = if req.device_label.trim().is_empty() {
        "EasySSH Passkey"
    } else {
        req.device_label.trim()
    };
    let row = state
        .db
        .create_passkey(&user.id, &parsed.credential_id_b64u, &parsed.cose_key_b64u, parsed.sign_count, &req.transports, label)
        .map_err(|e| (StatusCode::CONFLICT, Json(json!({ "error": e }))))?;
    Ok(Json(json!({
        "ok": true,
        "passkey": {
            "id": row.id,
            "deviceLabel": row.device_label,
            "createdAt": row.created_at,
        }
    })))
}

async fn passkey_list(
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Json<serde_json::Value>, (StatusCode, Json<serde_json::Value>)> {
    let claims = require_user(&state, &headers)?;
    let rows = state
        .db
        .list_passkeys(&claims.sub)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?;
    let out: Vec<_> = rows
        .into_iter()
        .map(|k| json!({ "id": k.id, "deviceLabel": k.device_label, "createdAt": k.created_at, "lastUsedAt": k.last_used_at }))
        .collect();
    Ok(Json(json!({ "passkeys": out })))
}

async fn passkey_delete(
    State(state): State<AppState>,
    headers: HeaderMap,
    axum::extract::Path(id): axum::extract::Path<String>,
) -> Result<Json<serde_json::Value>, (StatusCode, Json<serde_json::Value>)> {
    let claims = require_user(&state, &headers)?;
    let ok = state
        .db
        .delete_passkey(&claims.sub, &id)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?;
    if !ok {
        return Err((StatusCode::NOT_FOUND, Json(json!({ "error": "Passkey not found" }))));
    }
    Ok(Json(json!({ "ok": true })))
}

async fn passkey_unlock_options(
    State(state): State<AppState>,
    headers: HeaderMap,
    body: Option<Json<PasskeyUnlockOptReq>>,
) -> Result<Json<serde_json::Value>, (StatusCode, Json<serde_json::Value>)> {
    use base64::engine::general_purpose::URL_SAFE_NO_PAD as B64U;
    let uid = if let Some(claims) = require_user(&state, &headers).ok() {
        Some(claims.sub)
    } else if let Some(email) = body.and_then(|b| b.0.email).map(|s| s.trim().to_ascii_lowercase()) {
        state.db.get_user_by_email(&email).ok().flatten().map(|u| u.id)
    } else {
        None
    };
    let mut raw = [0u8; 32];
    rand::RngCore::fill_bytes(&mut rand::rngs::OsRng, &mut raw);
    let challenge = B64U.encode(raw);
    let ch_id = state
        .db
        .create_webauthn_challenge(uid.as_deref(), &challenge, "unlock", 300)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?;
    let allow: Vec<_> = uid
        .as_deref()
        .and_then(|id| state.db.list_passkeys(id).ok())
        .unwrap_or_default()
        .into_iter()
        .map(|k| json!({ "type": "public-key", "id": k.credential_id }))
        .collect();
    Ok(Json(json!({
        "challengeId": ch_id,
        "publicKey": {
            "challenge": challenge,
            "rpId": state.cfg.webauthn_rp_id,
            "timeout": 60000,
            "userVerification": "preferred",
            "allowCredentials": allow,
        }
    })))
}

async fn passkey_unlock_verify(
    State(state): State<AppState>,
    headers: HeaderMap,
    Json(req): Json<PasskeyUnlockVerifyReq>,
) -> Result<Response, (StatusCode, Json<serde_json::Value>)> {
    let Some((ch_uid, challenge)) = state
        .db
        .consume_webauthn_challenge(&req.challenge_id, "unlock")
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?
    else {
        return Err((StatusCode::UNAUTHORIZED, Json(json!({ "error": "Invalid or expired passkey challenge" }))));
    };
    let Some(pk) = state
        .db
        .get_passkey_by_cred_id(&req.credential_id)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?
    else {
        return Err((StatusCode::UNAUTHORIZED, Json(json!({ "error": "Unknown passkey credential" }))));
    };
    if let Some(expected_uid) = ch_uid {
        if expected_uid != pk.user_id {
            return Err((StatusCode::FORBIDDEN, Json(json!({ "error": "Passkey does not belong to this account" }))));
        }
    }
    let new_count = webauthn::verify_assertion(
        &req.client_data_json,
        &req.authenticator_data,
        &req.signature,
        &pk.cose_key_b64u,
        pk.sign_count,
        &challenge,
        &state.cfg.webauthn_rp_id,
        &allowed_webauthn_origins(&state.cfg),
    )
    .map_err(|e| (StatusCode::UNAUTHORIZED, Json(json!({ "error": e }))))?;
    let _ = state.db.update_passkey_sign_count(&pk.id, new_count);
    let Some(user) = state
        .db
        .get_user_by_id(&pk.user_id)
        .map_err(|e| (StatusCode::INTERNAL_SERVER_ERROR, Json(json!({ "error": e }))))?
    else {
        return Err((StatusCode::UNAUTHORIZED, Json(json!({ "error": "Account not found" }))));
    };
    auth_response(
        &state,
        &headers,
        &user,
        if req.device_label.trim().is_empty() { "Passkey Unlock" } else { req.device_label.trim() },
        None,
    )
}

async fn ws_ssh_handler(
    ws: WebSocketUpgrade,
    State(state): State<AppState>,
    headers: HeaderMap,
) -> Result<Response, (StatusCode, Json<serde_json::Value>)> {
    // Strict CSWSH Origin check
    let origin = headers
        .get(header::ORIGIN)
        .and_then(|v| v.to_str().ok())
        .unwrap_or("");
    if !state.cfg.is_origin_allowed(origin) {
        return Err((StatusCode::FORBIDDEN, Json(json!({ "error": "Invalid Origin for WebSocket relay" }))));
    }
    let cfg = state.cfg.clone();
    let db = state.db.clone();
    let counter = state.relay_counter.clone();
    Ok(ws.on_upgrade(move |socket| relay::handle_relay_socket(socket, cfg, db, counter)))
}

async fn relay_diagnose(
    State(state): State<AppState>,
    ConnectInfo(peer): ConnectInfo<SocketAddr>,
    headers: HeaderMap,
    Json(req): Json<DiagnoseReq>,
) -> Result<Json<DiagnoseResp>, (StatusCode, Json<serde_json::Value>)> {
    let claims = require_user(&state, &headers)?;
    let _ = require_active_user_row(&state, &claims, false)?;
    let ip = client_ip(&headers, peer);
    if !state.limiter.check(&format!("diag:{}:{}", claims.sub, ip), 20, 60) {
        return Err((StatusCode::TOO_MANY_REQUESTS, Json(json!({ "error": "Rate limit exceeded" }))));
    }
    if validate_host(&req.host).is_err() || validate_port(req.port).is_err() {
        return Err((StatusCode::BAD_REQUEST, Json(json!({ "error": "Invalid host or port" }))));
    }
    let addrs = tokio::net::lookup_host((req.host.as_str(), req.port))
        .await
        .map_err(|_| (StatusCode::BAD_REQUEST, Json(json!({ "error": "DNS resolution failed" }))))?;
    let mut safe_target = None;
    for a in addrs {
        if let Ok(safe_ip) = validate_public_relay_ip(a.ip(), false) {
            safe_target = Some(SocketAddr::new(safe_ip, req.port));
            break;
        }
    }
    let Some(target) = safe_target else {
        return Ok(Json(DiagnoseResp {
            host: req.host,
            port: req.port,
            tcp_reachable: false,
            latency_ms: None,
            ssh_banner: None,
            error: Some("Target IP is blocked by relay SSRF policy.".into()),
        }));
    };
    let start = Instant::now();
    match tokio::time::timeout(std::time::Duration::from_secs(5), TcpStream::connect(target)).await {
        Ok(Ok(mut stream)) => {
            let ms = start.elapsed().as_millis() as u64;
            let mut buf = [0u8; 256];
            let banner = tokio::time::timeout(std::time::Duration::from_secs(3), stream.read(&mut buf))
                .await
                .ok()
                .and_then(|r| r.ok())
                .filter(|&n| n > 0)
                .map(|n| String::from_utf8_lossy(&buf[..n]).lines().next().unwrap_or("").trim().to_string());
            Ok(Json(DiagnoseResp {
                host: req.host,
                port: req.port,
                tcp_reachable: true,
                latency_ms: Some(ms),
                ssh_banner: banner,
                error: None,
            }))
        }
        _ => Ok(Json(DiagnoseResp {
            host: req.host,
            port: req.port,
            tcp_reachable: false,
            latency_ms: None,
            ssh_banner: None,
            error: Some("TCP connection failed or timed out.".into()),
        })),
    }
}

fn build_router(state: AppState) -> Router {
    let index_file = state.cfg.static_dir.join("index.html");
    let static_svc = ServeDir::new(&state.cfg.static_dir).fallback(ServeFile::new(index_file));

    Router::new()
        .route("/healthz", get(|| async { Json(json!({ "status": "ok", "version": env!("CARGO_PKG_VERSION"), "legalVersion": legal::LEGAL_VERSION })) }))
        .route("/privacy", get(|| async { Html(legal::privacy_html()) }))
        .route("/eula", get(|| async { Html(legal::eula_html()) }))
        .route("/tnc", get(|| async { Html(legal::terms_html()) }))
        .route("/account/delete", get(|| async { Html(legal::delete_account_html()) }))
        .route("/.well-known/assetlinks.json", get(assetlinks_json))
        .route("/ws/ssh", get(ws_ssh_handler))
        .route("/v1/legal/meta", get(legal_meta))
        .route("/v1/legal/acknowledge", post(acknowledge_legal))
        .route("/v1/relay/diagnose", post(relay_diagnose))
        .route("/v1/auth/me", get(auth_me))
        .route("/v1/auth/register", post(register))
        .route("/v1/auth/login", post(login))
        .route("/v1/auth/login/2fa", post(login_2fa))
        .route("/v1/auth/refresh", post(refresh_token))
        .route("/v1/auth/logout", post(logout))
        .route("/v1/auth/forgot-password", post(forgot_password))
        .route("/v1/auth/reset-password", post(reset_password))
        .route("/v1/auth/2fa/setup", post(totp_setup))
        .route("/v1/auth/2fa/enable", post(totp_enable))
        .route("/v1/auth/2fa/disable", post(totp_disable))
        .route("/v1/auth/2fa/trusted-devices", delete(revoke_trusted_2fa_handler))
        .route("/v1/auth/passkey/register/options", post(passkey_register_options))
        .route("/v1/auth/passkey/register/verify", post(passkey_register_verify))
        .route("/v1/auth/passkey/list", get(passkey_list))
        .route("/v1/auth/passkey/:id", delete(passkey_delete))
        .route("/v1/auth/passkey/unlock/options", post(passkey_unlock_options))
        .route("/v1/auth/passkey/unlock/verify", post(passkey_unlock_verify))
        .route("/v1/account/devices", get(list_devices))
        .route("/v1/account/export", get(export_account))
        .route("/v1/account/retention", get(get_retention).put(put_retention))
        .route("/v1/account/retention/request", post(create_retention_request_handler))
        .route("/v1/account", delete(delete_account_handler))
        .route("/v1/account/cancel-deletion", post(cancel_account_deletion_handler))
        .route("/v1/vault", get(get_vault).put(put_vault).delete(delete_vault_handler))
        .route("/v1/vault/recovery-mode", put(switch_recovery_mode))
        .fallback_service(static_svc)
        .layer(middleware::from_fn_with_state(state.clone(), cors_mw))
        .layer(middleware::from_fn(security_headers_mw))
        .with_state(state)
}

#[tokio::main]
async fn main() -> anyhow::Result<()> {
    tracing_subscriber::fmt()
        .with_env_filter(tracing_subscriber::EnvFilter::from_default_env().add_directive("info".parse()?))
        .init();
    let args: Vec<String> = std::env::args().collect();
    if args.get(1).map(String::as_str) == Some("retention") {
        let data_dir = std::path::PathBuf::from(std::env::var("EASYSSH_DATA_DIR").unwrap_or_else(|_| "./data".into()));
        let db = Db::open(&data_dir.join("easyssh.db")).map_err(|e| anyhow::anyhow!(e))?;
        match args.get(2).map(String::as_str) {
            Some("list") => {
                let rows = db.list_pending_retention_requests().map_err(|e| anyhow::anyhow!(e))?;
                println!("{}", serde_json::to_string_pretty(&rows)?);
            }
            Some("approve") => {
                let id = args.get(3).ok_or_else(|| anyhow::anyhow!("Usage: easyssh-server retention approve <id>"))?;
                let res = db.resolve_retention_request(id, true).map_err(|e| anyhow::anyhow!(e))?;
                println!("APPROVED: {}", serde_json::to_string_pretty(&res)?);
            }
            Some("reject") => {
                let id = args.get(3).ok_or_else(|| anyhow::anyhow!("Usage: easyssh-server retention reject <id>"))?;
                let res = db.resolve_retention_request(id, false).map_err(|e| anyhow::anyhow!(e))?;
                println!("REJECTED: {}", serde_json::to_string_pretty(&res)?);
            }
            _ => {
                eprintln!("Usage: easyssh-server retention <list|approve <id>|reject <id>>");
                std::process::exit(2);
            }
        }
        return Ok(());
    }
    let cfg = AppConfig::from_env();
    let db_path = cfg.data_dir.join("easyssh.db");
    let db = Db::open(&db_path).map_err(|e| anyhow::anyhow!(e))?;
    let state = AppState {
        cfg: cfg.clone(),
        db: db.clone(),
        limiter: RateLimiter::default(),
        relay_counter: RelayCounter::default(),
    };
    let sweep_cfg = cfg.clone();
    tokio::spawn(async move {
        let mut tick = tokio::time::interval(std::time::Duration::from_secs(3600));
        loop {
            tick.tick().await;
            if let Some(smtp) = sweep_cfg.smtp.clone() {
                if let Ok(due) = db.list_inactivity_warnings_due(sweep_cfg.owner_email.as_deref()) {
                    for (uid, email, stage, rem) in due {
                        let subj = format!("EasySSH Notice: Account inactive — {rem} day(s) until deletion");
                        let body = format!(
                            "Hello,\n\nYour EasySSH account has been inactive and is scheduled for automatic deletion in {rem} day(s) under your configured inactivity period.\n\nSign in anytime at {} to keep your account active.\n\n— EasySSH",
                            sweep_cfg.public_base_url
                        );
                        send_plain_email(smtp.clone(), email, subj, body).await;
                        db.mark_inactivity_warning_sent(&uid, &stage);
                    }
                }
            }
            match db.hard_delete_expired_accounts(sweep_cfg.owner_email.as_deref()) {
                Ok(n) if n > 0 => tracing::info!("Hard-deleted {n} expired/inactive account(s)."),
                Err(e) => tracing::warn!("Scheduled account deletion sweep error: {e}"),
                _ => {}
            }
        }
    });
    let app = build_router(state);
    let addr: SocketAddr = cfg.bind_addr.parse()?;
    tracing::info!("EasySSH server listening on http://{addr} (origin={})", cfg.allowed_origin);
    let listener = tokio::net::TcpListener::bind(addr).await?;
    axum::serve(listener, app.into_make_service_with_connect_info::<SocketAddr>()).await?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn db_dual_mode_conflict_and_hard_delete() {
        let dir = std::env::temp_dir().join(format!("easyssh_srv_test_{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        let db = Db::open(&dir.join("test.db")).unwrap();
        let u = db.create_user("alice@pranavakshit.in", "hash", "easy_recovery").unwrap();

        let v1 = db.put_vault(&u.id, 0, "ct1", "n1", "s1", "easy_recovery", "cw1", Some("sw1")).unwrap();
        assert_eq!(v1, 1);
        // Optimistic concurrency conflict
        assert!(db.put_vault(&u.id, 0, "ct2", "n2", "s2", "easy_recovery", "cw2", Some("sw2")).is_err());

        // Switching to zero_knowledge atomically wipes server_wrapped_dek_b64
        db.switch_recovery_mode(&u.id, "zero_knowledge", None, false).unwrap();
        let vault = db.get_vault(&u.id).unwrap().unwrap();
        assert_eq!(vault.recovery_mode, "zero_knowledge");
        assert!(vault.server_wrapped_dek_b64.is_none());

        // Hard delete removes everything
        db.hard_delete_account(&u.id).unwrap();
        assert!(db.get_user_by_id(&u.id).unwrap().is_none());
        assert!(db.get_vault(&u.id).unwrap().is_none());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn trusted_2fa_device_lifecycle() {
        let dir = std::env::temp_dir().join(format!("easyssh_2fa_test_{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        let db = Db::open(&dir.join("test.db")).unwrap();
        let u = db.create_user("bob@pranavakshit.in", "hash", "easy_recovery").unwrap();
        let h = sha256_hex("tok-secret-30d");
        assert!(!db.is_trusted_2fa_device(&u.id, &h).unwrap());
        db.create_trusted_2fa_device(&u.id, &h, "Win11", 30).unwrap();
        assert!(db.is_trusted_2fa_device(&u.id, &h).unwrap());
        assert_eq!(db.revoke_trusted_2fa_devices(&u.id).unwrap(), 1);
        assert!(!db.is_trusted_2fa_device(&u.id, &h).unwrap());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn scheduled_account_deletion_cancel_and_expiry() {
        let dir = std::env::temp_dir().join(format!("easyssh_del_test_{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        let db = Db::open(&dir.join("test.db")).unwrap();
        let u = db.create_user("carol@pranavakshit.in", "hash", "easy_recovery").unwrap();
        let (_req_at, sched_at) = db.schedule_account_deletion(&u.id, 30).unwrap();
        let fetched = db.get_user_by_id(&u.id).unwrap().unwrap();
        assert_eq!(fetched.deletion_scheduled_at.as_deref(), Some(sched_at.as_str()));
        assert!(!is_deletion_expired(&fetched));

        // Cancel restores cleanly
        db.cancel_account_deletion(&u.id).unwrap();
        assert!(db.get_user_by_id(&u.id).unwrap().unwrap().deletion_scheduled_at.is_none());

        // Scheduling in the past triggers automated purge
        let _ = db.schedule_account_deletion(&u.id, -1).unwrap();
        assert_eq!(db.hard_delete_expired_accounts(None).unwrap(), 1);
        assert!(db.get_user_by_id(&u.id).unwrap().is_none());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn retention_bidirectional_approval_rate_limit_and_owner_exemption() {
        let dir = std::env::temp_dir().join(format!("easyssh_ret_test_{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        let db = Db::open(&dir.join("test.db")).unwrap();
        let u = db.create_user("user@pranavakshit.in", "hash", "easy_recovery").unwrap();
        // Create 5 requests within 30 min window
        let mut last_id = String::new();
        for _ in 0..5 {
            last_id = db.create_retention_request(&u.id, "never_delete", None, "please").unwrap().id;
        }
        assert_eq!(db.count_recent_retention_requests(&u.id, 1800).unwrap(), 5);
        // Approve never_delete -> never_delete_approved=true, inactivity_delete_days=None
        db.resolve_retention_request(&last_id, true).unwrap();
        let u2 = db.get_user_by_id(&u.id).unwrap().unwrap();
        assert!(u2.never_delete_approved);
        assert!(u2.inactivity_delete_days.is_none());
        // Approve switch back to 90d auto-delete -> resets never_delete_approved=false
        let back_id = db.create_retention_request(&u.id, "enable_auto_delete", Some(90), "switch back").unwrap().id;
        db.resolve_retention_request(&back_id, true).unwrap();
        let u3 = db.get_user_by_id(&u.id).unwrap().unwrap();
        assert!(!u3.never_delete_approved);
        assert_eq!(u3.inactivity_delete_days, Some(90));
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[tokio::test]
    async fn cors_preflight_allows_tauri_and_denies_unknown_origin() {
        use tower::ServiceExt;
        let dir = std::env::temp_dir().join(format!("easyssh_cors_test_{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        let cfg = AppConfig {
            bind_addr: "127.0.0.1:0".into(),
            data_dir: dir.clone(),
            static_dir: dir.clone(),
            allowed_origin: "https://easyssh.pranavakshit.in".into(),
            public_base_url: "https://easyssh.pranavakshit.in".into(),
            allow_dev_origin: false,
            cookie_secure: true,
            jwt_secret: zeroize::Zeroizing::new(b"01234567890123456789012345678901".to_vec()),
            recovery_kms_key: zeroize::Zeroizing::new([1u8; 32]),
            totp_enc_key: zeroize::Zeroizing::new([2u8; 32]),
            smtp: None,
            owner_email: None,
            admin_notify_email: None,
            webauthn_rp_id: "easyssh.pranavakshit.in".into(),
            android_cert_sha256: "2C:57:E7:B5:48:4D:1D:AA:F2:43:81:F6:C0:C0:E2:3E:1B:8B:29:59:CA:4E:41:FF:4C:BA:09:29:AD:D1:37:A6".into(),
        };
        let db = Db::open(&dir.join("test.db")).unwrap();
        let app = build_router(AppState {
            cfg,
            db,
            limiter: RateLimiter::default(),
            relay_counter: RelayCounter::default(),
        });

        for allowed_origin in [
            "http://tauri.localhost",
            "https://tauri.localhost",
            "tauri://localhost",
            "https://easyssh.pranavakshit.in",
        ] {
            let req = Request::builder()
                .method(Method::OPTIONS)
                .uri("/v1/auth/login")
                .header(header::ORIGIN, allowed_origin)
                .header("access-control-request-method", "POST")
                .header("access-control-request-headers", "content-type, x-easyssh-client")
                .body(axum::body::Body::empty())
                .unwrap();
            let resp = app.clone().oneshot(req).await.unwrap();
            assert_eq!(resp.status(), StatusCode::NO_CONTENT);
            assert_eq!(
                resp.headers()
                    .get(header::ACCESS_CONTROL_ALLOW_ORIGIN)
                    .and_then(|v| v.to_str().ok()),
                Some(allowed_origin)
            );
            assert_eq!(
                resp.headers()
                    .get(header::ACCESS_CONTROL_ALLOW_CREDENTIALS)
                    .and_then(|v| v.to_str().ok()),
                Some("true")
            );
        }

        let evil = Request::builder()
            .method(Method::OPTIONS)
            .uri("/v1/auth/login")
            .header(header::ORIGIN, "https://evil.example")
            .body(axum::body::Body::empty())
            .unwrap();
        let evil_resp = app.oneshot(evil).await.unwrap();
        assert_eq!(evil_resp.status(), StatusCode::NO_CONTENT);
        assert!(evil_resp.headers().get(header::ACCESS_CONTROL_ALLOW_ORIGIN).is_none());
        let _ = std::fs::remove_dir_all(&dir);
    }
}
