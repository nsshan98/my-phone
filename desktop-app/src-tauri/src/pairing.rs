use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine};
use chrono::Utc;
use rand::RngCore;
use serde::{Deserialize, Serialize};

use crate::identity::DeviceIdentity;

pub const DEFAULT_PORT: u16 = 8765;
pub const PAIRING_TTL_SECS: i64 = 120;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PairingPayload {
    pub v: u8,
    #[serde(rename = "type")]
    pub kind: String,
    pub host: String,
    pub port: u16,
    pub device_id: String,
    pub device_name: String,
    pub cert_fingerprint: String,
    pub token: String,
    pub expires_at: i64,
}

pub fn create_pairing_payload(identity: &DeviceIdentity) -> PairingPayload {
    let mut token_bytes = [0u8; 32];
    rand::thread_rng().fill_bytes(&mut token_bytes);
    let token = URL_SAFE_NO_PAD.encode(token_bytes);

    let host = local_ip_address::local_ip()
        .map(|ip| ip.to_string())
        .unwrap_or_else(|_| "127.0.0.1".to_string());

    let expires_at = Utc::now().timestamp() + PAIRING_TTL_SECS;

    PairingPayload {
        v: 1,
        kind: "myphone_pair".to_string(),
        host,
        port: DEFAULT_PORT,
        device_id: identity.device_id.clone(),
        device_name: identity.device_name.clone(),
        cert_fingerprint: identity.cert_fingerprint.clone(),
        token,
        expires_at,
    }
}
