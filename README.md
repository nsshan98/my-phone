# My-Phone

Two-way local-first personal continuity suite connecting **Android** and **Linux (Ubuntu / Mint)** over Wi-Fi with **Mutual TLS (mTLS) + Certificate Pinning**.

## Architecture

- **No cloud, no central server** — direct peer-to-peer over local Wi-Fi.
- **`protocol/`** — Shared discovery, pairing, mTLS, WebSocket, and HTTP API specification.
- **`desktop-app/`** — Linux Desktop App built with **Tauri 2 (Rust + React/TypeScript + Tailwind CSS)**, packaged as `.deb` (primary) and `.AppImage` (optional).
- **`android-app/`** — Android App built with **Kotlin + Jetpack Compose**, packaged as `.apk`.

## Development Tools Required (Ubuntu 26.04)

Already installed on this machine:
- `node` v22.13.0, `npm` 10.9.2
- `adb` 1.0.41 (`/home/sakib/.local/bin/adb`)
- `scrcpy` 5.0.1 (`/home/sakib/.local/bin/scrcpy`)

Missing (only needed for building, not end-user runtime):

```bash
# 1. Tauri 2 system libraries + OpenSSL + build essentials
sudo apt update
sudo apt install -y \
  build-essential curl wget file libssl-dev pkg-config \
  libwebkit2gtk-4.1-dev libayatana-appindicator3-dev librsvg2-dev \
  libxdo-dev

# 2. Rust toolchain (rustc + cargo)
curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs | sh
source "$HOME/.cargo/env"

# 3. JDK 17 (for Android Gradle builds)
sudo apt install -y openjdk-17-jdk
```

For Android SDK, either install **Android Studio** or the **Android Command Line Tools** (`ANDROID_HOME=$HOME/Android/Sdk`).

## Roadmap

- [x] **Phase 0:** Environment check, folder structure & protocol spec
- [x] **Phase 1:** Base apps, certificates, mDNS discovery, QR pairing, mTLS, Unpair/Revoke
- [x] **Phase 2:** Daily sync (Clipboard, OTP auto-copy/clear, Notifications, SMS, File transfer, Battery alert, Ring My Phone)
- [x] **Phase 3:** Gallery (`MediaStore`), Call List (`CallLog`) & Contacts (works with phone display OFF)
- [x] **Phase 4:** Phone → PC remote control (Power, Media, Volume, Touchpad/Keyboard, PC Status)
- [x] **Phase 5:** Security & full Settings (Trusted Wi-Fi, Sensitive App Blocklist, Auto-Disconnect on PC lock, Biometric approval)
- [x] **Phase 6:** Hybrid Live Screen Control (`scrcpy` + `--turn-screen-off` + Audio, Wireless ADB pair/connect UI)
- [x] **Phase 7:** Build config & `.deb`/`.AppImage` bundle targets ready (`npm run tauri build`)
