use anyhow::{Context, Result};
use chrono::{DateTime, Utc};
use rcgen::{CertificateParams, DnType, KeyPair, PKCS_ECDSA_P256_SHA256};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::fs;
use std::path::PathBuf;

#[cfg(unix)]
use std::os::unix::fs::PermissionsExt;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeviceIdentity {
    pub device_id: String,
    pub device_name: String,
    pub cert_fingerprint: String,
    pub config_dir: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TrustedDevice {
    pub device_id: String,
    pub device_name: String,
    pub cert_fingerprint: String,
    pub paired_at: DateTime<Utc>,
    pub last_seen: Option<DateTime<Utc>>,
}

pub struct IdentityManager {
    config_dir: PathBuf,
    identity_dir: PathBuf,
    trusted_path: PathBuf,
    cert_pem: String,
    key_pem: String,
    fingerprint: String,
    device_id: String,
    device_name: String,
}

impl IdentityManager {
    pub fn load_or_create() -> Result<Self> {
        let base_config = dirs::config_dir()
            .context("Could not determine OS config directory")?
            .join("my-phone");
        let identity_dir = base_config.join("identity");
        let trusted_path = base_config.join("trusted_devices.json");

        fs::create_dir_all(&identity_dir)?;

        let cert_path = identity_dir.join("cert.pem");
        let key_path = identity_dir.join("key.pem");

        let device_name = hostname::get()
            .map(|h| h.to_string_lossy().to_string())
            .unwrap_or_else(|_| "Linux-PC".to_string());

        let (cert_pem, key_pem, fingerprint) = if cert_path.exists() && key_path.exists() {
            let cert_pem = fs::read_to_string(&cert_path)?;
            let key_pem = fs::read_to_string(&key_path)?;
            let fp = fingerprint_from_pem(&cert_pem)?;
            (cert_pem, key_pem, fp)
        } else {
            generate_and_save_identity(&cert_path, &key_path, &device_name)?
        };

        let device_id = fingerprint.replace(':', "")[..12].to_string();

        Ok(Self {
            config_dir: base_config,
            identity_dir,
            trusted_path,
            cert_pem,
            key_pem,
            fingerprint,
            device_id,
            device_name,
        })
    }

    pub fn info(&self) -> DeviceIdentity {
        DeviceIdentity {
            device_id: self.device_id.clone(),
            device_name: self.device_name.clone(),
            cert_fingerprint: self.fingerprint.clone(),
            config_dir: self.config_dir.to_string_lossy().to_string(),
        }
    }

    #[allow(dead_code)]
    pub fn cert_pem(&self) -> &str {
        &self.cert_pem
    }

    #[allow(dead_code)]
    pub fn key_pem(&self) -> &str {
        &self.key_pem
    }

    pub fn reset_identity(&mut self) -> Result<DeviceIdentity> {
        let cert_path = self.identity_dir.join("cert.pem");
        let key_path = self.identity_dir.join("key.pem");

        let (cert_pem, key_pem, fingerprint) =
            generate_and_save_identity(&cert_path, &key_path, &self.device_name)?;

        self.cert_pem = cert_pem;
        self.key_pem = key_pem;
        self.device_id = fingerprint.replace(':', "")[..12].to_string();
        self.fingerprint = fingerprint;

        // Also clear trust list because identity changed
        self.save_trusted_devices(&[])?;
        Ok(self.info())
    }

    pub fn trusted_devices(&self) -> Result<Vec<TrustedDevice>> {
        if !self.trusted_path.exists() {
            return Ok(Vec::new());
        }
        let raw = fs::read_to_string(&self.trusted_path)?;
        let list: Vec<TrustedDevice> = serde_json::from_str(&raw).unwrap_or_default();
        Ok(list)
    }

    pub fn save_trusted_devices(&self, devices: &[TrustedDevice]) -> Result<()> {
        let json = serde_json::to_string_pretty(devices)?;
        fs::write(&self.trusted_path, json)?;
        restrict_file_permissions(&self.trusted_path)?;
        Ok(())
    }

    pub fn revoke_device(&self, device_id: &str) -> Result<Vec<TrustedDevice>> {
        let mut devices = self.trusted_devices()?;
        devices.retain(|d| d.device_id != device_id);
        self.save_trusted_devices(&devices)?;
        Ok(devices)
    }

    #[allow(dead_code)]
    pub fn add_trusted_device(&self, device: TrustedDevice) -> Result<Vec<TrustedDevice>> {
        let mut devices = self.trusted_devices()?;
        devices.retain(|d| d.device_id != device.device_id);
        devices.push(device);
        self.save_trusted_devices(&devices)?;
        Ok(devices)
    }

    pub fn touch_last_seen(&self, device_id: &str) -> Result<()> {
        let mut devices = self.trusted_devices()?;
        if let Some(d) = devices.iter_mut().find(|d| d.device_id == device_id) {
            d.last_seen = Some(Utc::now());
            self.save_trusted_devices(&devices)?;
        }
        Ok(())
    }

    pub fn prune_expired_devices(&self, max_inactive_days: u32) -> Result<Vec<String>> {
        if max_inactive_days == 0 {
            return Ok(Vec::new());
        }
        let cutoff = Utc::now() - chrono::Duration::days(max_inactive_days as i64);
        let devices = self.trusted_devices()?;
        let mut removed = Vec::new();
        let mut kept = Vec::new();
        for d in devices {
            let last = d.last_seen.unwrap_or(d.paired_at);
            if last < cutoff {
                removed.push(d.device_id);
            } else {
                kept.push(d);
            }
        }
        if !removed.is_empty() {
            self.save_trusted_devices(&kept)?;
        }
        Ok(removed)
    }
}

fn generate_and_save_identity(
    cert_path: &PathBuf,
    key_path: &PathBuf,
    device_name: &str,
) -> Result<(String, String, String)> {
    let key_pair = KeyPair::generate_for(&PKCS_ECDSA_P256_SHA256)?;
    let mut params = CertificateParams::new(vec!["my-phone.local".to_string()])?;
    params
        .distinguished_name
        .push(DnType::CommonName, device_name.to_string());
    params
        .distinguished_name
        .push(DnType::OrganizationName, "My-Phone Local mTLS".to_string());
    let now = Utc::now();
    params.not_before = rcgen::date_time_ymd(now.format("%Y").to_string().parse().unwrap_or(2026) - 1, 1, 1);
    params.not_after = rcgen::date_time_ymd(now.format("%Y").to_string().parse().unwrap_or(2026) + 10, 12, 31);

    let cert = params.self_signed(&key_pair)?;
    let cert_pem = cert.pem();
    let key_pem = key_pair.serialize_pem();
    let der = cert.der();
    let fingerprint = format_sha256(der.as_ref());

    fs::write(cert_path, &cert_pem)?;
    fs::write(key_path, &key_pem)?;
    restrict_file_permissions(key_path)?;

    Ok((cert_pem, key_pem, fingerprint))
}

fn fingerprint_from_pem(cert_pem: &str) -> Result<String> {
    let base64_body: String = cert_pem
        .lines()
        .filter(|line| !line.starts_with("-----") && !line.trim().is_empty())
        .collect();
    let der = base64::Engine::decode(&base64::engine::general_purpose::STANDARD, base64_body)
        .context("Failed to decode PEM certificate")?;
    Ok(format_sha256(&der))
}

pub fn format_sha256(bytes: &[u8]) -> String {
    let digest = Sha256::digest(bytes);
    let hex_str = hex::encode_upper(digest);
    hex_str
        .as_bytes()
        .chunks(2)
        .map(|chunk| std::str::from_utf8(chunk).unwrap_or("00"))
        .collect::<Vec<_>>()
        .join(":")
}

fn restrict_file_permissions(path: &PathBuf) -> Result<()> {
    #[cfg(unix)]
    {
        let mut perms = fs::metadata(path)?.permissions();
        perms.set_mode(0o600);
        fs::set_permissions(path, perms)?;
    }
    Ok(())
}
