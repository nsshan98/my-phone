use serde::Serialize;
use std::process::Command;

use crate::settings;

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PcStatus {
    pub ram_total_mb: u64,
    pub ram_used_mb: u64,
    pub load_avg_1m: String,
    pub uptime_mins: u64,
}

pub fn handle_power_action(action: &str) -> Result<(), String> {
    let cfg = settings::load_settings().map_err(|e| e.to_string())?;
    if !cfg.allow_phone_to_control_pc {
        return Err("Phone-to-PC control is disabled in settings".to_string());
    }
    platform_power_action(action)
}

pub fn handle_media_action(action: &str) -> Result<(), String> {
    let cfg = settings::load_settings().map_err(|e| e.to_string())?;
    if !cfg.allow_phone_to_control_pc {
        return Err("Phone-to-PC control is disabled in settings".to_string());
    }
    platform_media_action(action)
}

pub fn handle_mouse_action(kind: &str, dx: i32, dy: i32, button: &str) -> Result<(), String> {
    let cfg = settings::load_settings().map_err(|e| e.to_string())?;
    if !cfg.allow_phone_to_control_pc {
        return Err("Phone-to-PC control is disabled in settings".to_string());
    }
    platform_mouse_action(kind, dx, dy, button)
}

pub fn get_pc_status() -> PcStatus {
    platform_pc_status()
}

#[cfg(target_os = "linux")]
fn platform_power_action(action: &str) -> Result<(), String> {
    let result = match action {
        "lock" => Command::new("loginctl").arg("lock-session").spawn(),
        "sleep" => Command::new("systemctl").arg("suspend").spawn(),
        "shutdown" => Command::new("systemctl").arg("poweroff").spawn(),
        "restart" => Command::new("systemctl").arg("reboot").spawn(),
        _ => return Err(format!("Unsupported power action: {action}")),
    };
    result.map(|_| ()).map_err(|e| e.to_string())
}

#[cfg(target_os = "linux")]
fn platform_media_action(action: &str) -> Result<(), String> {
    let result = match action {
        "play_pause" => Command::new("playerctl").arg("play-pause").spawn(),
        "next" => Command::new("playerctl").arg("next").spawn(),
        "prev" => Command::new("playerctl").arg("previous").spawn(),
        "vol_up" => Command::new("pactl")
            .args(["set-sink-volume", "@DEFAULT_SINK@", "+5%"])
            .spawn(),
        "vol_down" => Command::new("pactl")
            .args(["set-sink-volume", "@DEFAULT_SINK@", "-5%"])
            .spawn(),
        "mute" => Command::new("pactl")
            .args(["set-sink-mute", "@DEFAULT_SINK@", "toggle"])
            .spawn(),
        _ => return Err(format!("Unsupported media action: {action}")),
    };
    result.map(|_| ()).map_err(|e| e.to_string())
}

#[cfg(target_os = "linux")]
fn platform_mouse_action(kind: &str, dx: i32, dy: i32, button: &str) -> Result<(), String> {
    let res = match kind {
        "move" => Command::new("xdotool")
            .args(["mousemove_relative", "--", &dx.to_string(), &dy.to_string()])
            .spawn(),
        "click" => {
            let btn = match button {
                "right" => "3",
                "middle" => "2",
                _ => "1",
            };
            Command::new("xdotool").args(["click", btn]).spawn()
        }
        "scroll" => {
            let btn = if dy < 0 { "4" } else { "5" };
            Command::new("xdotool").args(["click", btn]).spawn()
        }
        _ => return Err(format!("Unsupported mouse kind: {kind}")),
    };
    res.map(|_| ()).map_err(|e| e.to_string())
}

#[cfg(target_os = "linux")]
fn platform_pc_status() -> PcStatus {
    let mut ram_total_kb = 0u64;
    let mut ram_avail_kb = 0u64;
    if let Ok(meminfo) = std::fs::read_to_string("/proc/meminfo") {
        for line in meminfo.lines() {
            if line.starts_with("MemTotal:") {
                ram_total_kb = line
                    .split_whitespace()
                    .nth(1)
                    .and_then(|v| v.parse().ok())
                    .unwrap_or(0);
            } else if line.starts_with("MemAvailable:") {
                ram_avail_kb = line
                    .split_whitespace()
                    .nth(1)
                    .and_then(|v| v.parse().ok())
                    .unwrap_or(0);
            }
        }
    }
    let load_avg_1m = std::fs::read_to_string("/proc/loadavg")
        .ok()
        .and_then(|s| s.split_whitespace().next().map(|v| v.to_string()))
        .unwrap_or_else(|| "0.00".to_string());
    let uptime_mins = std::fs::read_to_string("/proc/uptime")
        .ok()
        .and_then(|s| s.split_whitespace().next().and_then(|v| v.parse::<f64>().ok()))
        .map(|secs| (secs / 60.0) as u64)
        .unwrap_or(0);

    let ram_total_mb = ram_total_kb / 1024;
    let ram_used_mb = ram_total_kb.saturating_sub(ram_avail_kb) / 1024;

    PcStatus {
        ram_total_mb,
        ram_used_mb,
        load_avg_1m,
        uptime_mins,
    }
}

#[cfg(target_os = "windows")]
fn platform_power_action(action: &str) -> Result<(), String> {
    let result = match action {
        "lock" => Command::new("rundll32.exe")
            .args(["user32.dll,LockWorkStation"])
            .spawn(),
        "sleep" => Command::new("rundll32.exe")
            .args(["powrprof.dll,SetSuspendState", "0,1,0"])
            .spawn(),
        "shutdown" => Command::new("shutdown").args(["/s", "/t", "0"]).spawn(),
        "restart" => Command::new("shutdown").args(["/r", "/t", "0"]).spawn(),
        _ => return Err(format!("Unsupported power action: {action}")),
    };
    result.map(|_| ()).map_err(|e| e.to_string())
}

#[cfg(target_os = "windows")]
fn platform_media_action(action: &str) -> Result<(), String> {
    // Send standard Windows virtual media key via PowerShell WScript.Shell
    let key_char = match action {
        "play_pause" => "[char]179",
        "next" => "[char]176",
        "prev" => "[char]177",
        "vol_up" => "[char]175",
        "vol_down" => "[char]174",
        "mute" => "[char]173",
        _ => return Err(format!("Unsupported media action: {action}")),
    };
    let script = format!("(New-Object -ComObject WScript.Shell).SendKeys({key_char})");
    Command::new("powershell")
        .args(["-NoProfile", "-Command", &script])
        .spawn()
        .map(|_| ())
        .map_err(|e| e.to_string())
}

#[cfg(target_os = "windows")]
fn platform_mouse_action(_kind: &str, _dx: i32, _dy: i32, _button: &str) -> Result<(), String> {
    Err("Wireless mouse control on Windows is planned for a future release".to_string())
}

#[cfg(target_os = "windows")]
fn platform_pc_status() -> PcStatus {
    let out = Command::new("powershell")
        .args([
            "-NoProfile",
            "-Command",
            "$os = Get-CimInstance Win32_OperatingSystem; $tot = [math]::Round($os.TotalVisibleMemorySize/1024); $used = [math]::Round(($os.TotalVisibleMemorySize-$os.FreePhysicalMemory)/1024); $up = [math]::Round(((Get-Date)-$os.LastBootUpTime).TotalMinutes); $cpu = (Get-CimInstance Win32_Processor | Measure-Object -Property LoadPercentage -Average).Average; Write-Output \"$tot|$used|$cpu|$up\"",
        ])
        .output();

    if let Ok(output) = out {
        let s = String::from_utf8_lossy(&output.stdout).trim().to_string();
        let parts: Vec<&str> = s.split('|').collect();
        if parts.len() == 4 {
            return PcStatus {
                ram_total_mb: parts[0].parse().unwrap_or(0),
                ram_used_mb: parts[1].parse().unwrap_or(0),
                load_avg_1m: format!("{}%", parts[2]),
                uptime_mins: parts[3].parse().unwrap_or(0),
            };
        }
    }

    PcStatus {
        ram_total_mb: 0,
        ram_used_mb: 0,
        load_avg_1m: "N/A".to_string(),
        uptime_mins: 0,
    }
}

#[cfg(not(any(target_os = "linux", target_os = "windows")))]
fn platform_power_action(_action: &str) -> Result<(), String> {
    Err("Power control is not yet supported on this OS".to_string())
}

#[cfg(not(any(target_os = "linux", target_os = "windows")))]
fn platform_media_action(_action: &str) -> Result<(), String> {
    Err("Media control is not yet supported on this OS".to_string())
}

#[cfg(not(any(target_os = "linux", target_os = "windows")))]
fn platform_mouse_action(_kind: &str, _dx: i32, _dy: i32, _button: &str) -> Result<(), String> {
    Err("Mouse control is not yet supported on this OS".to_string())
}

#[cfg(not(any(target_os = "linux", target_os = "windows")))]
fn platform_pc_status() -> PcStatus {
    PcStatus {
        ram_total_mb: 0,
        ram_used_mb: 0,
        load_avg_1m: "N/A".to_string(),
        uptime_mins: 0,
    }
}
