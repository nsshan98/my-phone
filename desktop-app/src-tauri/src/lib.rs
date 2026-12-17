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
use tauri::{
    menu::{Menu, MenuItem},
    tray::{MouseButton, MouseButtonState, TrayIconBuilder, TrayIconEvent},
    Manager, State, WindowEvent,
};
use tokio::sync::broadcast;
use tokio_rustls::TlsAcceptor;

pub struct AppState {
    pub identity: Mutex<IdentityManager>,
    pub tls_acceptor: Mutex<TlsAcceptor>,
    pub active_pairing: Mutex<Option<PairingPayload>>,
    pub connected_devices: Mutex<Vec<String>>,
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
    let (info, cert_pem, key_pem) = {
        let mut guard = state.identity.lock().map_err(|e| e.to_string())?;
        let info = guard.reset_identity().map_err(|e| e.to_string())?;
        (info, guard.cert_pem().to_string(), guard.key_pem().to_string())
    };
    let new_acceptor = server::build_tls_acceptor(&cert_pem, &key_pem).map_err(|e| e.to_string())?;
    let mut tls_guard = state.tls_acceptor.lock().map_err(|e| e.to_string())?;
    *tls_guard = new_acceptor;
    Ok(info)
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
fn get_connected_devices(state: State<Arc<AppState>>) -> Result<Vec<String>, String> {
    let guard = state.connected_devices.lock().map_err(|e| e.to_string())?;
    Ok(guard.clone())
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

    #[cfg(target_os = "windows")]
    let cmd = Command::new("explorer").arg(&dir).spawn();
    #[cfg(target_os = "macos")]
    let cmd = Command::new("open").arg(&dir).spawn();
    #[cfg(not(any(target_os = "windows", target_os = "macos")))]
    let cmd = Command::new("xdg-open").arg(&dir).spawn();

    cmd.map_err(|e| e.to_string())?;
    Ok(())
}

#[tauri::command]
fn save_gallery_image(
    name: String,
    data_url: String,
    target_path: Option<String>,
) -> Result<String, String> {
    use base64::Engine;
    let b64 = data_url
        .split_once(",")
        .map(|(_, rest)| rest)
        .unwrap_or(&data_url);
    let bytes = base64::engine::general_purpose::STANDARD
        .decode(b64.trim())
        .map_err(|e| format!("Invalid image data: {e}"))?;

    let out_path = if let Some(custom) = target_path.filter(|s| !s.trim().is_empty()) {
        let p = PathBuf::from(custom);
        if let Some(parent) = p.parent() {
            fs::create_dir_all(parent).map_err(|e| e.to_string())?;
        }
        p
    } else {
        let safe_name = std::path::Path::new(&name)
            .file_name()
            .map(|f| f.to_string_lossy().to_string())
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| format!("photo-{}.jpg", chrono::Utc::now().timestamp()));
        let cfg = settings::load_settings().map_err(|e| e.to_string())?;
        let dir = PathBuf::from(&cfg.download_folder);
        fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
        dir.join(&safe_name)
    };

    fs::write(&out_path, &bytes).map_err(|e| e.to_string())?;
    Ok(out_path.to_string_lossy().to_string())
}

#[tauri::command]
fn pick_download_folder() -> Result<Option<String>, String> {
    let cfg = settings::load_settings().unwrap_or_default();
    let _ = fs::create_dir_all(&cfg.download_folder);

    #[cfg(target_os = "linux")]
    {
        let out = Command::new("zenity")
            .args([
                "--file-selection",
                "--directory",
                "--title=Select Default Download Folder",
                &format!("--filename={}/", cfg.download_folder),
            ])
            .output()
            .map_err(|e| format!("Could not open folder picker (zenity): {e}"))?;
        if !out.status.success() {
            return Ok(None);
        }
        let chosen = String::from_utf8_lossy(&out.stdout).trim().to_string();
        return Ok(if chosen.is_empty() { None } else { Some(chosen) });
    }

    #[cfg(target_os = "windows")]
    {
        let script = "Add-Type -AssemblyName System.Windows.Forms; $d = New-Object System.Windows.Forms.FolderBrowserDialog; if ($d.ShowDialog() -eq 'OK') { Write-Output $d.SelectedPath }";
        let out = Command::new("powershell")
            .args(["-NoProfile", "-Command", script])
            .output()
            .map_err(|e| e.to_string())?;
        let chosen = String::from_utf8_lossy(&out.stdout).trim().to_string();
        return Ok(if chosen.is_empty() { None } else { Some(chosen) });
    }

    #[cfg(not(any(target_os = "linux", target_os = "windows")))]
    Ok(None)
}

#[tauri::command]
fn pick_save_file_path(default_name: String) -> Result<Option<String>, String> {
    let cfg = settings::load_settings().unwrap_or_default();
    let _ = fs::create_dir_all(&cfg.download_folder);
    let safe_name = std::path::Path::new(&default_name)
        .file_name()
        .map(|f| f.to_string_lossy().to_string())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "photo.jpg".to_string());
    let initial = PathBuf::from(&cfg.download_folder)
        .join(&safe_name)
        .to_string_lossy()
        .to_string();

    #[cfg(target_os = "linux")]
    {
        let out = Command::new("zenity")
            .args([
                "--file-selection",
                "--save",
                "--confirm-overwrite",
                "--title=Save Photo As",
                &format!("--filename={initial}"),
            ])
            .output()
            .map_err(|e| format!("Could not open save dialog (zenity): {e}"))?;
        if !out.status.success() {
            return Ok(None);
        }
        let chosen = String::from_utf8_lossy(&out.stdout).trim().to_string();
        return Ok(if chosen.is_empty() { None } else { Some(chosen) });
    }

    #[cfg(target_os = "windows")]
    {
        let script = format!(
            "Add-Type -AssemblyName System.Windows.Forms; $d = New-Object System.Windows.Forms.SaveFileDialog; $d.FileName = '{}'; if ($d.ShowDialog() -eq 'OK') {{ Write-Output $d.FileName }}",
            safe_name.replace('\'', "''")
        );
        let out = Command::new("powershell")
            .args(["-NoProfile", "-Command", &script])
            .output()
            .map_err(|e| e.to_string())?;
        let chosen = String::from_utf8_lossy(&out.stdout).trim().to_string();
        return Ok(if chosen.is_empty() { None } else { Some(chosen) });
    }

    #[cfg(not(any(target_os = "linux", target_os = "windows")))]
    Ok(None)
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
fn adb_auto_connect(state: State<Arc<AppState>>) -> Result<Vec<String>, String> {
    state.screen.adb_auto_connect()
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
    let initial_acceptor =
        server::build_tls_acceptor(identity_mgr.cert_pem(), identity_mgr.key_pem())
            .expect("Failed to initialize mTLS acceptor");
    let mdns = MdnsAdvertiser::start(&identity_mgr.info()).ok();
    let (ws_tx, _) = broadcast::channel::<String>(64);

    let app_state = Arc::new(AppState {
        identity: Mutex::new(identity_mgr),
        tls_acceptor: Mutex::new(initial_acceptor),
        active_pairing: Mutex::new(None),
        connected_devices: Mutex::new(Vec::new()),
        ws_tx,
        screen: ScreenController::new(),
        _mdns: mdns,
    });

    let server_state = app_state.clone();
    let close_state = app_state.clone();

    tauri::Builder::default()
        .manage(app_state)
        .setup(move |app| {
            let handle = app.handle().clone();
            tauri::async_runtime::spawn(async move {
                let _ = server::start_mtls_server(handle, server_state).await;
            });

            // Build System Tray icon & menu
            let show_i = MenuItem::with_id(app, "show", "Open My Phone", true, None::<&str>)?;
            let quit_i = MenuItem::with_id(app, "quit", "Quit", true, None::<&str>)?;
            let menu = Menu::with_items(app, &[&show_i, &quit_i])?;

            let mut tray_builder = TrayIconBuilder::new()
                .menu(&menu)
                .show_menu_on_left_click(false)
                .tooltip("My Phone — Local mTLS Companion")
                .on_menu_event(|app, event| match event.id.as_ref() {
                    "show" => {
                        if let Some(window) = app.get_webview_window("main") {
                            let _ = window.show();
                            let _ = window.unminimize();
                            let _ = window.set_focus();
                        }
                    }
                    "quit" => {
                        if let Some(state) = app.try_state::<Arc<AppState>>() {
                            let _ = state.screen.stop_scrcpy();
                        }
                        app.exit(0);
                    }
                    _ => {}
                })
                .on_tray_icon_event(|tray, event| {
                    if let TrayIconEvent::Click {
                        button: MouseButton::Left,
                        button_state: MouseButtonState::Up,
                        ..
                    } = event
                    {
                        let app = tray.app_handle();
                        if let Some(window) = app.get_webview_window("main") {
                            if window.is_visible().unwrap_or(false) {
                                let _ = window.hide();
                            } else {
                                let _ = window.show();
                                let _ = window.unminimize();
                                let _ = window.set_focus();
                            }
                        }
                    }
                });

            if let Some(icon) = app.default_window_icon() {
                tray_builder = tray_builder.icon(icon.clone());
            }
            let _ = tray_builder.build(app)?;

            Ok(())
        })
        .on_window_event(move |window, event| {
            if let WindowEvent::CloseRequested { api, .. } = event {
                let keep_in_tray = settings::load_settings()
                    .map(|s| s.minimize_to_tray)
                    .unwrap_or(true);
                if keep_in_tray {
                    api.prevent_close();
                    let _ = window.hide();
                } else {
                    let _ = close_state.screen.stop_scrcpy();
                }
            }
        })
        .invoke_handler(tauri::generate_handler![
            get_identity,
            reset_identity,
            create_pairing_qr,
            get_trusted_devices,
            get_connected_devices,
            revoke_device,
            send_ws_event,
            get_received_files,
            open_download_folder,
            save_gallery_image,
            pick_download_folder,
            pick_save_file_path,
            get_pc_status,
            adb_pair,
            adb_connect,
            adb_devices,
            adb_auto_connect,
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
