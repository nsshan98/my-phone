use anyhow::{Context, Result};
use serde::{Deserialize, Serialize};
use std::fs;
use std::path::PathBuf;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AppSettings {
    // Connection & Pairing
    pub trusted_wifi_only: bool,
    pub trusted_ssids: Vec<String>,
    pub auto_connect_on_startup: bool,
    #[serde(default)]
    pub auto_expire_inactive_devices: bool,
    #[serde(default = "default_auto_expire_days")]
    pub auto_expire_days: u32,

    // Security & Privacy
    pub sensitive_app_blocklist: Vec<String>,
    pub auto_disconnect_on_pc_lock: bool,
    pub biometric_approval: bool,
    pub otp_auto_clear_sec: u32,

    // Sync & Features
    pub clipboard_mode: String, // "two_way" | "phone_to_pc" | "pc_to_phone" | "off"
    pub notification_sync: bool,
    pub download_folder: String,
    #[serde(default)]
    pub ask_where_to_save: bool,
    pub low_battery_alert_pct: u8,
    pub allow_phone_to_control_pc: bool,

    // Screen Mirroring (Hybrid Mode)
    pub screen_mode: String, // "auto" | "scrcpy" | "standard"
    pub turn_phone_screen_off: bool,
    pub screen_max_fps: u8,
    pub audio_forward: bool,

    // System & UI
    pub minimize_to_tray: bool,
    pub theme: String, // "dark" | "light" | "system"
    pub do_not_disturb: bool,
}

fn default_auto_expire_days() -> u32 {
    30
}

impl Default for AppSettings {
    fn default() -> Self {
        let default_download = dirs::download_dir()
            .unwrap_or_else(|| PathBuf::from("~/Downloads"))
            .join("My-Phone")
            .to_string_lossy()
            .to_string();

        Self {
            trusted_wifi_only: true,
            trusted_ssids: Vec::new(),
            auto_connect_on_startup: true,
            auto_expire_inactive_devices: false,
            auto_expire_days: 30,

            sensitive_app_blocklist: vec![
                "com.bKash.customerapp".to_string(),
                "com.konasl.nagad".to_string(),
                "com.google.android.apps.authenticator2".to_string(),
                "com.x8bit.bitwarden".to_string(),
            ],
            auto_disconnect_on_pc_lock: true,
            biometric_approval: true,
            otp_auto_clear_sec: 45,

            clipboard_mode: "two_way".to_string(),
            notification_sync: true,
            download_folder: default_download,
            ask_where_to_save: false,
            low_battery_alert_pct: 20,
            allow_phone_to_control_pc: true,

            screen_mode: "auto".to_string(),
            turn_phone_screen_off: true,
            screen_max_fps: 60,
            audio_forward: true,

            minimize_to_tray: true,
            theme: "dark".to_string(),
            do_not_disturb: false,
        }
    }
}

fn settings_path() -> Result<PathBuf> {
    let dir = dirs::config_dir()
        .context("Could not determine OS config directory")?
        .join("my-phone");
    fs::create_dir_all(&dir)?;
    Ok(dir.join("settings.json"))
}

pub fn load_settings() -> Result<AppSettings> {
    let path = settings_path()?;
    if !path.exists() {
        let defaults = AppSettings::default();
        save_settings(&defaults)?;
        return Ok(defaults);
    }
    let raw = fs::read_to_string(&path)?;
    let parsed: AppSettings = serde_json::from_str(&raw).unwrap_or_default();
    Ok(parsed)
}

pub fn save_settings(settings: &AppSettings) -> Result<()> {
    let path = settings_path()?;
    let json = serde_json::to_string_pretty(settings)?;
    fs::write(path, json)?;
    Ok(())
}
