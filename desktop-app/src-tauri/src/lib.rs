mod identity;
mod mdns;
mod pairing;
mod pc_control;
mod screen;
mod server;
mod settings;

use identity::{DeviceIdentity, IdentityManager, TrustedDevice};
use mdns::MdnsAdvertiser;
use pairing::PairingPayload;
use pc_control::PcStatus;
use screen::ScreenController;
use serde::{Deserialize, Serialize};
use settings::AppSettings;
use std::fs;
use std::path::PathBuf;
use std::process::Command;
use std::sync::{Arc, Mutex};
use tauri::State;
use tokio::sync::broadcast;

pub struct AppState {
    pub identity: Mutex<IdentityManager>,
    pub active_pairing: Mutex<Option<PairingPayload>>,
    pub ws_tx: broadcast::Sender<String>,
    pub screen: ScreenController,
    pub _mdns: Option<MdnsAdvertiser>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SystemToolStatus {
    pub adb_available: bool,
    pub adb_version: Option<String>,
    pub scrcpy_available: bool,
    pub scrcpy_version: Option<String>,
}

#[derive(Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ReceivedFile {
    pub name: String,
    pub size_bytes: u64,
    pub path: String,
}

#[tauri::command]
fn get_identity(state: State<Arc<AppState>>) -> Result<DeviceIdentity, String> {
    let guard = state.identity.lock().map_err(|e| e.to_string())?;
    Ok(guard.info())
}

#[tauri::command]
fn reset_identity(state: State<Arc<AppState>>) -> Result<DeviceIdentity, String> {
    let _ = state.screen.stop_scrcpy();
    let mut guard = state.identity.lock().map_err(|e| e.to_string())?;
    guard.reset_identity().map_err(|e| e.to_string())
}

#[tauri::command]
fn create_pairing_qr(state: State<Arc<AppState>>) -> Result<PairingPayload, String> {
    let identity_info = {
        let guard = state.identity.lock().map_err(|e| e.to_string())?;
        guard.info()
    };
    let payload = pairing::create_pairing_payload(&identity_info);
    let mut active = state.active_pairing.lock().map_err(|e| e.to_string())?;
    *active = Some(payload.clone());
    Ok(payload)
}

#[tauri::command]
fn get_trusted_devices(state: State<Arc<AppState>>) -> Result<Vec<TrustedDevice>, String> {
    let guard = state.identity.lock().map_err(|e| e.to_string())?;
    guard.trusted_devices().map_err(|e| e.to_string())
}

#[tauri::command]
fn revoke_device(
    state: State<Arc<AppState>>,
    device_id: String,
) -> Result<Vec<TrustedDevice>, String> {
    let _ = state.screen.stop_scrcpy();
    let _ = state.ws_tx.send(
        serde_json::json!({
            "v": 1,
            "id": server::uuid_fallback(),
            "type": "system.unpair",
            "ts": chrono::Utc::now().timestamp_millis(),
            "payload": { "reason": "revoked_by_desktop" }
        })
        .to_string(),
    );
    let guard = state.identity.lock().map_err(|e| e.to_string())?;
    guard.revoke_device(&device_id).map_err(|e| e.to_string())
}

#[tauri::command]
fn send_ws_event(
    state: State<Arc<AppState>>,
    event_type: String,
    payload: serde_json::Value,
) -> Result<usize, String> {
    let envelope = serde_json::json!({
        "v": 1,
        "id": server::uuid_fallback(),
        "type": event_type,
        "ts": chrono::Utc::now().timestamp_millis(),
        "payload": payload,
    });
    state
        .ws_tx
        .send(envelope.to_string())
        .map_err(|_| "No phone currently connected".to_string())
}

#[tauri::command]
fn get_received_files() -> Result<Vec<ReceivedFile>, String> {
    let cfg = settings::load_settings().map_err(|e| e.to_string())?;
    let dir = PathBuf::from(&cfg.download_folder);
    if !dir.exists() {
        return Ok(Vec::new());
    }
    let mut files = Vec::new();
    let entries = fs::read_dir(&dir).map_err(|e| e.to_string())?;
    for entry in entries.flatten() {
        let path = entry.path();
        if path.is_file() {
            if let Ok(meta) = entry.metadata() {
                files.push(ReceivedFile {
                    name: entry.file_name().to_string_lossy().to_string(),
                    size_bytes: meta.len(),
                    path: path.to_string_lossy().to_string(),
                });
            }
        }
    }
    Ok(files)
}

#[tauri::command]
fn open_download_folder() -> Result<(), String> {
    let cfg = settings::load_settings().map_err(|e| e.to_string())?;
    let dir = PathBuf::from(&cfg.download_folder);
    fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    Command::new("xdg-open")
        .arg(&dir)
        .spawn()
        .map_err(|e| e.to_string())?;
    Ok(())
}

#[tauri::command]
fn get_pc_status() -> PcStatus {
    pc_control::get_pc_status()
}

#[tauri::command]
fn adb_pair(
    state: State<Arc<AppState>>,
    target: String,
    code: String,
) -> Result<String, String> {
    state.screen.adb_pair(&target, &code)
}

#[tauri::command]
fn adb_connect(state: State<Arc<AppState>>, target: String) -> Result<String, String> {
    state.screen.adb_connect(&target)
}

#[tauri::command]
fn adb_devices(state: State<Arc<AppState>>) -> Result<Vec<String>, String> {
    state.screen.adb_devices()
}

#[tauri::command]
fn launch_screen_control(
    state: State<Arc<AppState>>,
    serial: Option<String>,
) -> Result<String, String> {
    state.screen.launch_scrcpy(serial)
}

#[tauri::command]
fn stop_screen_control(state: State<Arc<AppState>>) -> Result<(), String> {
    state.screen.stop_scrcpy()
}

#[tauri::command]
fn is_screen_running(state: State<Arc<AppState>>) -> bool {
    state.screen.is_running()
}

#[tauri::command]
fn lock_and_disconnect(state: State<Arc<AppState>>) -> Result<(), String> {
    let _ = state.screen.stop_scrcpy();
    let _ = state.ws_tx.send(
        serde_json::json!({
            "v": 1,
            "id": server::uuid_fallback(),
            "type": "system.lock",
            "ts": chrono::Utc::now().timestamp_millis(),
            "payload": {}
        })
        .to_string(),
    );
    pc_control::handle_power_action("lock")
}

#[tauri::command]
fn get_settings() -> Result<AppSettings, String> {
    settings::load_settings().map_err(|e| e.to_string())
}

#[tauri::command]
fn save_settings(new_settings: AppSettings) -> Result<(), String> {
    settings::save_settings(&new_settings).map_err(|e| e.to_string())
}

#[tauri::command]
fn get_system_tools() -> SystemToolStatus {
    let adb_version = check_tool_version("adb", &["--version"]);
    let scrcpy_version = check_tool_version("scrcpy", &["--version"]);
    SystemToolStatus {
        adb_available: adb_version.is_some(),
        adb_version,
        scrcpy_available: scrcpy_version.is_some(),
        scrcpy_version,
    }
}

fn check_tool_version(bin: &str, args: &[&str]) -> Option<String> {
    let output = Command::new(bin).args(args).output().ok()?;
    if !output.status.success() {
        return None;
    }
    let stdout = String::from_utf8_lossy(&output.stdout);
    stdout.lines().next().map(|s| s.trim().to_string())
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    let identity_mgr =
        IdentityManager::load_or_create().expect("Failed to initialize device identity");
    let mdns = MdnsAdvertiser::start(&identity_mgr.info()).ok();
    let (ws_tx, _) = broadcast::channel::<String>(64);

    let app_state = Arc::new(AppState {
        identity: Mutex::new(identity_mgr),
        active_pairing: Mutex::new(None),
        ws_tx,
        screen: ScreenController::new(),
        _mdns: mdns,
    });

    let server_state = app_state.clone();

    tauri::Builder::default()
        .manage(app_state)
        .setup(move |app| {
            let handle = app.handle().clone();
            tauri::async_runtime::spawn(async move {
                let _ = server::start_mtls_server(handle, server_state).await;
            });
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            get_identity,
            reset_identity,
            create_pairing_qr,
            get_trusted_devices,
            revoke_device,
            send_ws_event,
            get_received_files,
            open_download_folder,
            get_pc_status,
            adb_pair,
            adb_connect,
            adb_devices,
            launch_screen_control,
            stop_screen_control,
            is_screen_running,
            lock_and_disconnect,
            get_settings,
            save_settings,
            get_system_tools,
        ])
        .run(tauri::generate_context!())
        .expect("error while running My-Phone desktop app");
}
