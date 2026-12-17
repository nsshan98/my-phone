use anyhow::{Context, Result};
use chrono::Utc;
use futures_util::{SinkExt, StreamExt};
use rustls::client::danger::HandshakeSignatureValid;
#[allow(deprecated)]
use rustls::crypto::ring::default_provider;
use rustls::crypto::{verify_tls12_signature, verify_tls13_signature, CryptoProvider};
use rustls::pki_types::{CertificateDer, PrivateKeyDer, UnixTime};
use rustls::server::danger::{ClientCertVerified, ClientCertVerifier};
use rustls::{DigitallySignedStruct, DistinguishedName, Error as TlsError, ServerConfig, SignatureScheme};
use serde::{Deserialize, Serialize};
use std::io::Cursor;
use std::sync::Arc;
use tauri::{AppHandle, Emitter};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio_rustls::TlsAcceptor;
use tokio_tungstenite::tungstenite::Message;

use crate::identity::{format_sha256, TrustedDevice};
use crate::pairing::DEFAULT_PORT;
use crate::AppState;

/// Custom mTLS verifier: requires a client certificate and verifies TLS signature proof.
/// Authorization (pairing token vs pinned fingerprint allowlist) is enforced at the route layer.
#[derive(Debug)]
struct MutualTlsClientVerifier {
    provider: Arc<CryptoProvider>,
}

impl MutualTlsClientVerifier {
    fn new(provider: Arc<CryptoProvider>) -> Self {
        Self { provider }
    }
}

impl ClientCertVerifier for MutualTlsClientVerifier {
    fn root_hint_subjects(&self) -> &[DistinguishedName] {
        &[]
    }

    fn verify_client_cert(
        &self,
        _end_entity: &CertificateDer<'_>,
        _intermediates: &[CertificateDer<'_>],
        _now: UnixTime,
    ) -> std::result::Result<ClientCertVerified, TlsError> {
        // Peer fingerprint pinning is enforced strictly after TLS handshake:
        // - /api/v1/pair validates one-time QR token + cert fingerprint match
        // - /ws/v1 validates cert fingerprint exists in trusted_devices.json
        Ok(ClientCertVerified::assertion())
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> std::result::Result<HandshakeSignatureValid, TlsError> {
        verify_tls12_signature(message, cert, dss, &self.provider.signature_verification_algorithms)
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> std::result::Result<HandshakeSignatureValid, TlsError> {
        verify_tls13_signature(message, cert, dss, &self.provider.signature_verification_algorithms)
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.provider
            .signature_verification_algorithms
            .supported_schemes()
    }

    fn client_auth_mandatory(&self) -> bool {
        true
    }
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct PairRequest {
    token: String,
    device_id: String,
    device_name: String,
    cert_fingerprint: String,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct PairResponse {
    ok: bool,
    device_name: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    error: Option<String>,
}

fn build_tls_config(cert_pem: &str, key_pem: &str) -> Result<Arc<ServerConfig>> {
    let certs: Vec<CertificateDer<'static>> =
        rustls_pemfile::certs(&mut Cursor::new(cert_pem.as_bytes()))
            .collect::<std::result::Result<Vec<_>, _>>()
            .context("Failed to parse server certificate PEM")?;

    let key: PrivateKeyDer<'static> =
        rustls_pemfile::private_key(&mut Cursor::new(key_pem.as_bytes()))
            .context("Failed to parse server private key PEM")?
            .context("No private key found in key.pem")?;

    #[allow(deprecated)]
    let provider = Arc::new(default_provider());
    let verifier = Arc::new(MutualTlsClientVerifier::new(provider.clone()));

    let config = ServerConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()?
        .with_client_cert_verifier(verifier)
        .with_single_cert(certs, key)?;

    Ok(Arc::new(config))
}

pub fn build_tls_acceptor(cert_pem: &str, key_pem: &str) -> Result<TlsAcceptor> {
    let tls_config = build_tls_config(cert_pem, key_pem)?;
    Ok(TlsAcceptor::from(tls_config))
}

pub async fn start_mtls_server(app_handle: AppHandle, state: Arc<AppState>) -> Result<()> {
    let listener = TcpListener::bind(("0.0.0.0", DEFAULT_PORT)).await?;

    loop {
        let (tcp, addr) = match listener.accept().await {
            Ok(pair) => pair,
            Err(_) => continue,
        };
        eprintln!("[my-phone mTLS] incoming TCP from {addr}");

        let acceptor = match state.tls_acceptor.lock() {
            Ok(guard) => guard.clone(),
            Err(_) => continue,
        };
        let state = state.clone();
        let app_handle = app_handle.clone();

        tokio::spawn(async move {
            if let Err(err) = handle_connection(tcp, acceptor, state, app_handle).await {
                eprintln!("[my-phone mTLS] connection error from {addr}: {err:#}");
            }
        });
    }
}

async fn handle_connection(
    tcp: TcpStream,
    acceptor: TlsAcceptor,
    state: Arc<AppState>,
    app_handle: AppHandle,
) -> Result<()> {
    let mut tls_stream = acceptor.accept(tcp).await?;

    let peer_fp = {
        let (_, conn) = tls_stream.get_ref();
        let certs = conn
            .peer_certificates()
            .context("Missing mTLS client certificate")?;
        let leaf = certs.first().context("Empty client certificate chain")?;
        format_sha256(leaf.as_ref())
    };

    // Read full HTTP request headers and Content-Length body (OkHttp may split headers & body across TLS records)
    let mut raw_req = Vec::<u8>::with_capacity(8192);
    let mut temp = [0u8; 4096];
    let header_end = loop {
        let n = tls_stream.read(&mut temp).await?;
        if n == 0 {
            return Ok(());
        }
        raw_req.extend_from_slice(&temp[..n]);
        if let Some(pos) = raw_req.windows(4).position(|w| w == b"\r\n\r\n") {
            break pos;
        }
        if raw_req.len() > 64 * 1024 {
            anyhow::bail!("HTTP headers too large");
        }
    };

    let req_head = String::from_utf8_lossy(&raw_req[..header_end]).to_string();
    let first_line = req_head.lines().next().unwrap_or("");
    let content_length: usize = req_head
        .lines()
        .find_map(|l| {
            let lower = l.to_ascii_lowercase();
            if lower.starts_with("content-length:") {
                l[15..].trim().parse().ok()
            } else {
                None
            }
        })
        .unwrap_or(0);

    let body_start = header_end + 4;
    if first_line.starts_with("POST /api/v1/pair ") {
        while raw_req.len() < body_start + content_length {
            let n = tls_stream.read(&mut temp).await?;
            if n == 0 {
                break;
            }
            raw_req.extend_from_slice(&temp[..n]);
        }
        let body = String::from_utf8_lossy(&raw_req[body_start..])
            .trim()
            .to_string();
        eprintln!("[my-phone mTLS] /api/v1/pair from {peer_fp} ({} bytes)", body.len());
        let resp = handle_pair_request(&body, &peer_fp, &state, &app_handle);
        let status = if resp.ok { "200 OK" } else { "403 Forbidden" };
        let resp_json = serde_json::to_string(&resp)?;
        let http = format!(
            "HTTP/1.1 {status}\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{resp_json}",
            resp_json.len()
        );
        tls_stream.write_all(http.as_bytes()).await?;
        tls_stream.flush().await?;
        tls_stream.shutdown().await?;
        return Ok(());
    }

    if first_line.starts_with("POST /api/v1/files/upload") {
        let trusted_device = {
            let guard = state.identity.lock().map_err(|e| anyhow::anyhow!("{e}"))?;
            guard
                .trusted_devices()?
                .into_iter()
                .find(|d| d.cert_fingerprint == peer_fp)
        };
        if trusted_device.is_none() {
            let http = "HTTP/1.1 403 Forbidden\r\nContent-Length: 19\r\nConnection: close\r\n\r\nUntrusted device ID";
            tls_stream.write_all(http.as_bytes()).await?;
            tls_stream.flush().await?;
            tls_stream.shutdown().await?;
            return Ok(());
        }

        let raw_name = req_head
            .lines()
            .find_map(|l| {
                let lower = l.to_ascii_lowercase();
                if lower.starts_with("x-file-name:") {
                    Some(l[12..].trim().to_string())
                } else {
                    None
                }
            })
            .unwrap_or_else(|| format!("upload-{}.bin", Utc::now().timestamp()));

        // Sanitize filename to prevent path traversal
        let safe_name = std::path::Path::new(&raw_name)
            .file_name()
            .map(|f| f.to_string_lossy().to_string())
            .unwrap_or_else(|| format!("upload-{}.bin", Utc::now().timestamp()));

        let mut file_bytes = if body_start < raw_req.len() {
            raw_req[body_start..].to_vec()
        } else {
            Vec::new()
        };
        while file_bytes.len() < content_length {
            let read = tls_stream.read(&mut temp).await?;
            if read == 0 {
                break;
            }
            file_bytes.extend_from_slice(&temp[..read]);
        }

        let cfg = crate::settings::load_settings().unwrap_or_default();
        let dir = std::path::PathBuf::from(&cfg.download_folder);
        std::fs::create_dir_all(&dir)?;
        let out_path = dir.join(&safe_name);
        std::fs::write(&out_path, &file_bytes)?;

        let _ = app_handle.emit(
            "file-received",
            serde_json::json!({
                "name": safe_name,
                "sizeBytes": file_bytes.len(),
                "path": out_path.to_string_lossy(),
            }),
        );

        let resp_json = serde_json::json!({ "ok": true, "name": safe_name }).to_string();
        let http = format!(
            "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{resp_json}",
            resp_json.len()
        );
        tls_stream.write_all(http.as_bytes()).await?;
        tls_stream.flush().await?;
        tls_stream.shutdown().await?;
        return Ok(());
    }

    if first_line.starts_with("GET /ws/v1 ") {
        let cfg = crate::settings::load_settings().unwrap_or_default();
        let trusted_device = {
            let guard = state.identity.lock().map_err(|e| anyhow::anyhow!("{e}"))?;
            if cfg.auto_expire_inactive_devices {
                if let Ok(expired_ids) = guard.prune_expired_devices(cfg.auto_expire_days) {
                    for id in expired_ids {
                        let _ = app_handle.emit("device-revoked", id);
                    }
                }
            }
            guard
                .trusted_devices()?
                .into_iter()
                .find(|d| d.cert_fingerprint == peer_fp)
        };

        let Some(device) = trusted_device else {
            let http = "HTTP/1.1 403 Forbidden\r\nContent-Length: 19\r\nConnection: close\r\n\r\nUntrusted device ID";
            tls_stream.write_all(http.as_bytes()).await?;
            tls_stream.flush().await?;
            tls_stream.shutdown().await?;
            return Ok(());
        };

        if let Ok(guard) = state.identity.lock() {
            let _ = guard.touch_last_seen(&device.device_id);
        }

        // Reconstruct handshake for tungstenite by writing a minimal 101 Switching Protocols response
        let ws_key = req_head
            .lines()
            .find_map(|line| {
                let lower = line.to_ascii_lowercase();
                if lower.starts_with("sec-websocket-key:") {
                    Some(line[18..].trim().to_string())
                } else {
                    None
                }
            })
            .context("Missing Sec-WebSocket-Key")?;

        let accept_key = compute_ws_accept(&ws_key);
        let upgrade = format!(
            "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: {accept_key}\r\n\r\n"
        );
        tls_stream.write_all(upgrade.as_bytes()).await?;

        let ws = tokio_tungstenite::WebSocketStream::from_raw_socket(
            tls_stream,
            tokio_tungstenite::tungstenite::protocol::Role::Server,
            None,
        )
        .await;

        if let Ok(mut list) = state.connected_devices.lock() {
            if !list.contains(&device.device_id) {
                list.push(device.device_id.clone());
            }
        }
        let _ = app_handle.emit("device-connected", &device);
        let _ = run_ws_loop(ws, &device, &state, &app_handle).await;
        if let Ok(mut list) = state.connected_devices.lock() {
            list.retain(|id| id != &device.device_id);
        }
        let _ = app_handle.emit("device-disconnected", &device.device_id);
        return Ok(());
    }

    let http = "HTTP/1.1 404 Not Found\r\nContent-Length: 9\r\nConnection: close\r\n\r\nNot Found";
    tls_stream.write_all(http.as_bytes()).await?;
    tls_stream.shutdown().await?;
    Ok(())
}

fn handle_pair_request(
    body: &str,
    peer_fp: &str,
    state: &AppState,
    app_handle: &AppHandle,
) -> PairResponse {
    let pc_name = state
        .identity
        .lock()
        .map(|id| id.info().device_name)
        .unwrap_or_else(|_| "Linux-PC".to_string());

    let req: PairRequest = match serde_json::from_str(body) {
        Ok(r) => r,
        Err(e) => {
            return PairResponse {
                ok: false,
                device_name: pc_name,
                error: Some(format!("Invalid JSON: {e}")),
            }
        }
    };

    if req.cert_fingerprint.to_uppercase() != peer_fp {
        return PairResponse {
            ok: false,
            device_name: pc_name,
            error: Some("Certificate fingerprint mismatch".to_string()),
        };
    }

    let token_valid = {
        let mut active = match state.active_pairing.lock() {
            Ok(g) => g,
            Err(_) => {
                return PairResponse {
                    ok: false,
                    device_name: pc_name,
                    error: Some("Internal state error".to_string()),
                }
            }
        };
        let valid = match active.as_ref() {
            Some(p) => p.token == req.token && Utc::now().timestamp() <= p.expires_at,
            None => false,
        };
        if valid {
            *active = None; // single-use token consumed
        }
        valid
    };

    if !token_valid {
        return PairResponse {
            ok: false,
            device_name: pc_name,
            error: Some("Invalid or expired pairing token".to_string()),
        };
    }

    let trusted = TrustedDevice {
        device_id: req.device_id,
        device_name: req.device_name,
        cert_fingerprint: peer_fp.to_string(),
        paired_at: Utc::now(),
        last_seen: Some(Utc::now()),
    };

    let saved = state
        .identity
        .lock()
        .map_err(|e| anyhow::anyhow!("{e}"))
        .and_then(|id| id.add_trusted_device(trusted.clone()));

    match saved {
        Ok(_) => {
            let _ = app_handle.emit("device-paired", &trusted);
            PairResponse {
                ok: true,
                device_name: pc_name,
                error: None,
            }
        }
        Err(e) => PairResponse {
            ok: false,
            device_name: pc_name,
            error: Some(format!("Failed to save trusted device: {e}")),
        },
    }
}

async fn run_ws_loop<S>(
    ws: tokio_tungstenite::WebSocketStream<S>,
    device: &TrustedDevice,
    state: &AppState,
    app_handle: &AppHandle,
) -> Result<()>
where
    S: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin,
{
    let (mut write, mut read) = ws.split();
    let mut outbound_rx = state.ws_tx.subscribe();

    loop {
        tokio::select! {
            outbound = outbound_rx.recv() => {
                if let Ok(text) = outbound {
                    write.send(Message::Text(text)).await?;
                }
            }
            incoming = read.next() => {
                let Some(msg) = incoming else { break; };
                let msg = msg?;
                match msg {
                    Message::Text(text) => {
                        if let Ok(json) = serde_json::from_str::<serde_json::Value>(&text) {
                            let msg_type = json.get("type").and_then(|v| v.as_str()).unwrap_or("");
                            match msg_type {
                                "system.ping" => {
                                    let pong = serde_json::json!({
                                        "v": 1,
                                        "id": uuid_fallback(),
                                        "type": "system.pong",
                                        "ts": Utc::now().timestamp_millis(),
                                        "payload": {}
                                    });
                                    write.send(Message::Text(pong.to_string())).await?;
                                }
                                "system.unpair" => {
                                    if let Ok(guard) = state.identity.lock() {
                                        let _ = guard.revoke_device(&device.device_id);
                                    }
                                    let _ = state.screen.stop_scrcpy();
                                    let _ = app_handle.emit("device-revoked", &device.device_id);
                                    break;
                                }
                                "pc.power" => {
                                    if let Some(action) = json
                                        .get("payload")
                                        .and_then(|p| p.get("action"))
                                        .and_then(|v| v.as_str())
                                    {
                                        if let Err(e) = crate::pc_control::handle_power_action(action) {
                                            eprintln!("[my-phone pc.power] {e}");
                                        }
                                    }
                                }
                                "pc.media" => {
                                    if let Some(action) = json
                                        .get("payload")
                                        .and_then(|p| p.get("action"))
                                        .and_then(|v| v.as_str())
                                    {
                                        if let Err(e) = crate::pc_control::handle_media_action(action) {
                                            eprintln!("[my-phone pc.media] {e}");
                                        }
                                    }
                                }
                                "pc.mouse" => {
                                    if let Some(p) = json.get("payload") {
                                        let kind = p.get("kind").and_then(|v| v.as_str()).unwrap_or("move");
                                        let dx = p.get("dx").and_then(|v| v.as_i64()).unwrap_or(0) as i32;
                                        let dy = p.get("dy").and_then(|v| v.as_i64()).unwrap_or(0) as i32;
                                        let button = p.get("button").and_then(|v| v.as_str()).unwrap_or("left");
                                        if let Err(e) = crate::pc_control::handle_mouse_action(kind, dx, dy, button) {
                                            eprintln!("[my-phone pc.mouse] {e}");
                                        }
                                    }
                                }
                                "pc.status.request" => {
                                    let status = crate::pc_control::get_pc_status();
                                    let reply = serde_json::json!({
                                        "v": 1,
                                        "id": uuid_fallback(),
                                        "type": "pc.status",
                                        "ts": Utc::now().timestamp_millis(),
                                        "payload": status
                                    });
                                    write.send(Message::Text(reply.to_string())).await?;
                                }
                                _ => {
                                    let _ = app_handle.emit("ws-message", &json);
                                }
                            }
                        }
                    }
                    Message::Ping(data) => {
                        write.send(Message::Pong(data)).await?;
                    }
                    Message::Close(_) => break,
                    _ => {}
                }
            }
        }
    }

    Ok(())
}

fn compute_ws_accept(key: &str) -> String {
    use base64::Engine;
    use sha1_minimal::sha1_base64;
    let combined = format!("{key}258EAFA5-E914-47DA-95CA-C5AB0DC85B11");
    base64::engine::general_purpose::STANDARD.encode(sha1_base64(combined.as_bytes()))
}

pub fn uuid_fallback() -> String {
    use rand::RngCore;
    let mut b = [0u8; 8];
    rand::thread_rng().fill_bytes(&mut b);
    hex::encode(b)
}

mod sha1_minimal {
    /// RFC 3174 SHA-1 solely for RFC 6455 Sec-WebSocket-Accept computation (not used for security).
    pub fn sha1_base64(input: &[u8]) -> [u8; 20] {
        let mut h0: u32 = 0x67452301;
        let mut h1: u32 = 0xEFCDAB89;
        let mut h2: u32 = 0x98BADCFE;
        let mut h3: u32 = 0x10325476;
        let mut h4: u32 = 0xC3D2E1F0;

        let bit_len = (input.len() as u64) * 8;
        let mut data = input.to_vec();
        data.push(0x80);
        while (data.len() % 64) != 56 {
            data.push(0);
        }
        data.extend_from_slice(&bit_len.to_be_bytes());

        for chunk in data.chunks(64) {
            let mut w = [0u32; 80];
            for i in 0..16 {
                w[i] = u32::from_be_bytes([
                    chunk[i * 4],
                    chunk[i * 4 + 1],
                    chunk[i * 4 + 2],
                    chunk[i * 4 + 3],
                ]);
            }
            for i in 16..80 {
                w[i] = (w[i - 3] ^ w[i - 8] ^ w[i - 14] ^ w[i - 16]).rotate_left(1);
            }
            let (mut a, mut b, mut c, mut d, mut e) = (h0, h1, h2, h3, h4);
            for (i, &wi) in w.iter().enumerate() {
                let (f, k) = match i {
                    0..=19 => ((b & c) | ((!b) & d), 0x5A827999u32),
                    20..=39 => (b ^ c ^ d, 0x6ED9EBA1u32),
                    40..=59 => ((b & c) | (b & d) | (c & d), 0x8F1BBCDCu32),
                    _ => (b ^ c ^ d, 0xCA62C1D6u32),
                };
                let temp = a
                    .rotate_left(5)
                    .wrapping_add(f)
                    .wrapping_add(e)
                    .wrapping_add(k)
                    .wrapping_add(wi);
                e = d;
                d = c;
                c = b.rotate_left(30);
                b = a;
                a = temp;
            }
            h0 = h0.wrapping_add(a);
            h1 = h1.wrapping_add(b);
            h2 = h2.wrapping_add(c);
            h3 = h3.wrapping_add(d);
            h4 = h4.wrapping_add(e);
        }

        let mut out = [0u8; 20];
        out[0..4].copy_from_slice(&h0.to_be_bytes());
        out[4..8].copy_from_slice(&h1.to_be_bytes());
        out[8..12].copy_from_slice(&h2.to_be_bytes());
        out[12..16].copy_from_slice(&h3.to_be_bytes());
        out[16..20].copy_from_slice(&h4.to_be_bytes());
        out
    }
}
