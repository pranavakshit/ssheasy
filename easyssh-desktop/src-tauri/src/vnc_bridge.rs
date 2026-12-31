use base64::{engine::general_purpose::URL_SAFE_NO_PAD as B64U, Engine};
use futures_util::{SinkExt, StreamExt};
use rand::RngCore;
use serde::Serialize;
use std::collections::HashMap;
use std::sync::Mutex;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::oneshot;
use tokio_tungstenite::tungstenite::handshake::server::{ErrorResponse, Request, Response};
use tokio_tungstenite::tungstenite::http::StatusCode;
use tokio_tungstenite::tungstenite::Message;
use uuid::Uuid;

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct VncBridgeInfo {
    pub bridge_id: String,
    pub ws_url: String,
    pub token: String,
    pub local_port: u16,
}

struct RunningBridge {
    stop_tx: oneshot::Sender<()>,
}

#[derive(Default)]
pub struct VncBridgeManager {
    bridges: Mutex<HashMap<String, RunningBridge>>,
}

fn ct_eq(a: &str, b: &str) -> bool {
    let ab = a.as_bytes();
    let bb = b.as_bytes();
    if ab.len() != bb.len() {
        return false;
    }
    let mut diff = 0u8;
    for (x, y) in ab.iter().zip(bb.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}

fn origin_ok(origin: Option<&str>) -> bool {
    match origin {
        None => true,
        Some(o) => matches!(
            o,
            "http://tauri.localhost"
                | "https://tauri.localhost"
                | "tauri://localhost"
                | "http://localhost:1420"
                | "http://127.0.0.1:1420"
        ),
    }
}

fn extract_query_token(uri: &str) -> Option<String> {
    let q = uri.split_once('?')?.1;
    for pair in q.split('&') {
        if let Some((k, v)) = pair.split_once('=') {
            if k == "token" {
                return Some(v.to_string());
            }
        }
    }
    None
}

impl VncBridgeManager {
    /// Starts a loopback-only WebSocket <-> TCP RFB bridge secured by a fresh 256-bit bearer token.
    pub async fn start(&self, target_local_port: u16) -> Result<VncBridgeInfo, String> {
        let listener = TcpListener::bind(("127.0.0.1", 0))
            .await
            .map_err(|e| format!("Failed binding VNC loopback bridge: {e}"))?;
        let ws_port = listener.local_addr().map_err(|e| e.to_string())?.port();
        let mut raw_tok = [0u8; 32];
        rand::rngs::OsRng.fill_bytes(&mut raw_tok);
        let token = B64U.encode(raw_tok);
        let bridge_id = Uuid::new_v4().to_string();
        let ws_url = format!("ws://127.0.0.1:{ws_port}/rfb?token={token}");
        let expected_token = token.clone();
        let (stop_tx, mut stop_rx) = oneshot::channel::<()>();

        tokio::spawn(async move {
            loop {
                tokio::select! {
                    _ = &mut stop_rx => break,
                    accept_res = listener.accept() => {
                        let Ok((tcp, _)) = accept_res else { break };
                        let tok = expected_token.clone();
                        tokio::spawn(async move {
                            let ws_res = tokio_tungstenite::accept_hdr_async(
                                tcp,
                                move |req: &Request, mut resp: Response| -> Result<Response, ErrorResponse> {
                                    let origin = req.headers().get("origin").and_then(|v| v.to_str().ok());
                                    let got = extract_query_token(&req.uri().to_string()).unwrap_or_default();
                                    if !origin_ok(origin) || !ct_eq(&got, &tok) {
                                        let mut err = ErrorResponse::new(Some("Unauthorized VNC bridge token".into()));
                                        *err.status_mut() = StatusCode::UNAUTHORIZED;
                                        return Err(err);
                                    }
                                    // Echo binary subprotocol if requested by noVNC
                                    if req.headers().get("sec-websocket-protocol")
                                        .and_then(|v| v.to_str().ok())
                                        .map(|s| s.contains("binary"))
                                        .unwrap_or(false)
                                    {
                                        resp.headers_mut().insert(
                                            "sec-websocket-protocol",
                                            "binary".parse().unwrap(),
                                        );
                                    }
                                    Ok(resp)
                                },
                            )
                            .await;
                            let Ok(ws) = ws_res else { return };
                            let Ok(rfb_tcp) = TcpStream::connect(("127.0.0.1", target_local_port)).await else { return };
                            let (mut ws_tx, mut ws_rx) = ws.split();
                            let (mut tcp_rx, mut tcp_tx) = rfb_tcp.into_split();

                            let t1 = tokio::spawn(async move {
                                while let Some(Ok(msg)) = ws_rx.next().await {
                                    match msg {
                                        Message::Binary(data) => {
                                            if tcp_tx.write_all(&data).await.is_err() {
                                                break;
                                            }
                                        }
                                        Message::Close(_) => break,
                                        _ => {}
                                    }
                                }
                            });
                            let t2 = tokio::spawn(async move {
                                let mut buf = vec![0u8; 32 * 1024];
                                loop {
                                    match tcp_rx.read(&mut buf).await {
                                        Ok(0) | Err(_) => break,
                                        Ok(n) => {
                                            if ws_tx.send(Message::Binary(buf[..n].to_vec())).await.is_err() {
                                                break;
                                            }
                                        }
                                    }
                                }
                            });
                            let _ = tokio::select! { _ = t1 => (), _ = t2 => () };
                        });
                    }
                }
            }
        });

        self.bridges
            .lock()
            .unwrap()
            .insert(bridge_id.clone(), RunningBridge { stop_tx });

        Ok(VncBridgeInfo {
            bridge_id,
            ws_url,
            token,
            local_port: target_local_port,
        })
    }

    pub fn stop(&self, bridge_id: &str) {
        if let Some(b) = self.bridges.lock().unwrap().remove(bridge_id) {
            let _ = b.stop_tx.send(());
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn token_helper_checks_exact_match() {
        assert!(ct_eq("abc123", "abc123"));
        assert!(!ct_eq("abc123", "abc124"));
        assert!(!ct_eq("abc", "abcd"));
        assert_eq!(extract_query_token("/rfb?token=xyz"), Some("xyz".into()));
        assert!(origin_ok(Some("https://tauri.localhost")));
        assert!(!origin_ok(Some("https://evil.example")));
    }
}
