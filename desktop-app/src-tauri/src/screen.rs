use std::fs;
use std::path::PathBuf;
use std::process::{Child, Command};
use std::sync::Mutex;

use crate::settings;

fn last_target_path() -> Option<PathBuf> {
    let dir = dirs::config_dir()?.join("my-phone");
    let _ = fs::create_dir_all(&dir);
    Some(dir.join("last_adb_target.txt"))
}

fn save_last_target(target: &str) {
    if let Some(path) = last_target_path() {
        let _ = fs::write(path, target.trim());
    }
}

pub fn load_last_target() -> Option<String> {
    let path = last_target_path()?;
    let val = fs::read_to_string(path).ok()?.trim().to_string();
    if val.is_empty() { None } else { Some(val) }
}

pub struct ScreenController {
    active_child: Mutex<Option<Child>>,
}

impl ScreenController {
    pub fn new() -> Self {
        Self {
            active_child: Mutex::new(None),
        }
    }

    pub fn adb_pair(&self, target: &str, code: &str) -> Result<String, String> {
        let out = Command::new("adb")
            .args(["pair", target.trim(), code.trim()])
            .output()
            .map_err(|e| format!("Failed to run adb: {e}"))?;
        let text = format!(
            "{}{}",
            String::from_utf8_lossy(&out.stdout),
            String::from_utf8_lossy(&out.stderr)
        )
        .trim()
        .to_string();
        if out.status.success() {
            Ok(text)
        } else {
            Err(text)
        }
    }

    pub fn adb_connect(&self, target: &str) -> Result<String, String> {
        let out = Command::new("adb")
            .args(["connect", target.trim()])
            .output()
            .map_err(|e| format!("Failed to run adb: {e}"))?;
        let text = format!(
            "{}{}",
            String::from_utf8_lossy(&out.stdout),
            String::from_utf8_lossy(&out.stderr)
        )
        .trim()
        .to_string();
        if out.status.success() {
            save_last_target(target);
            Ok(text)
        } else {
            Err(text)
        }
    }

    pub fn adb_auto_connect(&self) -> Result<Vec<String>, String> {
        let existing = self.adb_devices()?;
        if !existing.is_empty() {
            return Ok(existing);
        }
        if let Some(last) = load_last_target() {
            let _ = self.adb_connect(&last);
        }
        self.adb_devices()
    }

    pub fn adb_devices(&self) -> Result<Vec<String>, String> {
        let out = Command::new("adb")
            .arg("devices")
            .output()
            .map_err(|e| format!("Failed to run adb: {e}"))?;
        let stdout = String::from_utf8_lossy(&out.stdout);
        let list = stdout
            .lines()
            .skip(1)
            .filter_map(|line| {
                let mut parts = line.split_whitespace();
                let serial = parts.next()?;
                let status = parts.next()?;
                if status == "device" {
                    Some(serial.to_string())
                } else {
                    None
                }
            })
            .collect();
        Ok(list)
    }

    pub fn launch_scrcpy(&self, serial: Option<String>) -> Result<String, String> {
        let devices = self.adb_devices()?;
        if devices.is_empty() {
            return Err(
                "No ADB device connected yet. Pair & connect Wireless ADB (or plug in USB) first."
                    .to_string(),
            );
        }

        let cfg = settings::load_settings().map_err(|e| e.to_string())?;
        self.stop_scrcpy()?;

        let target_serial = serial
            .filter(|s| !s.trim().is_empty())
            .or_else(|| devices.first().cloned());

        let mut cmd = Command::new("scrcpy");
        if let Some(s) = target_serial {
            cmd.args(["-s", s.trim()]);
        }
        if cfg.turn_phone_screen_off {
            cmd.arg("--turn-screen-off");
        }
        if !cfg.audio_forward {
            cmd.arg("--no-audio");
        }
        cmd.arg(format!("--max-fps={}", cfg.screen_max_fps));
        cmd.arg("--window-title=My-Phone Screen");

        let child = cmd
            .spawn()
            .map_err(|e| format!("Failed to start scrcpy: {e}"))?;
        let mut guard = self.active_child.lock().map_err(|e| e.to_string())?;
        *guard = Some(child);
        Ok("scrcpy started".to_string())
    }

    pub fn stop_scrcpy(&self) -> Result<(), String> {
        let mut guard = self.active_child.lock().map_err(|e| e.to_string())?;
        if let Some(mut child) = guard.take() {
            let _ = child.kill();
            let _ = child.wait();
        }
        Ok(())
    }

    pub fn is_running(&self) -> bool {
        if let Ok(mut guard) = self.active_child.lock() {
            if let Some(child) = guard.as_mut() {
                return matches!(child.try_wait(), Ok(None));
            }
        }
        false
    }
}
