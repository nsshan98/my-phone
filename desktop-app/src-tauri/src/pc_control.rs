use serde::Serialize;
use std::fs;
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
    let result = match action {
        "lock" => Command::new("loginctl").arg("lock-session").spawn(),
        "sleep" => Command::new("systemctl").arg("suspend").spawn(),
        "shutdown" => Command::new("systemctl").arg("poweroff").spawn(),
        "restart" => Command::new("systemctl").arg("reboot").spawn(),
        _ => return Err(format!("Unsupported power action: {action}")),
    };
    result.map(|_| ()).map_err(|e| e.to_string())
}

pub fn handle_media_action(action: &str) -> Result<(), String> {
    let cfg = settings::load_settings().map_err(|e| e.to_string())?;
    if !cfg.allow_phone_to_control_pc {
        return Err("Phone-to-PC control is disabled in settings".to_string());
    }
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

pub fn handle_mouse_action(kind: &str, dx: i32, dy: i32, button: &str) -> Result<(), String> {
    let cfg = settings::load_settings().map_err(|e| e.to_string())?;
    if !cfg.allow_phone_to_control_pc {
        return Err("Phone-to-PC control is disabled in settings".to_string());
    }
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

pub fn get_pc_status() -> PcStatus {
    let mut ram_total_kb = 0u64;
    let mut ram_avail_kb = 0u64;
    if let Ok(meminfo) = fs::read_to_string("/proc/meminfo") {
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
    let load_avg_1m = fs::read_to_string("/proc/loadavg")
        .ok()
        .and_then(|s| s.split_whitespace().next().map(|v| v.to_string()))
        .unwrap_or_else(|| "0.00".to_string());
    let uptime_mins = fs::read_to_string("/proc/uptime")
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
