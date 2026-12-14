# My-Phone — Full Project & Conversation Context (IDE Handoff)

> **Purpose:** This file captures the complete context, architecture, decisions, security model, environment state, file map, build commands, troubleshooting history, and next steps from the entire design & implementation session. Any IDE or AI agent opening `/home/sakib/Downloads/project/my-phone` can read this file to understand everything without missing any detail.

---

## 1. Project Goal & User Requirements

- **User's goal:** Build a personal, local-first, **two-way** phone-to-PC continuity suite connecting an **Android phone** and **Linux (Ubuntu / Linux Mint)** over the same Wi-Fi (or paired securely), similar to Apple Continuity / KDE Connect + scrcpy combined into a single custom solution.
- **Language preference:** User communicates in **Bangla / Romanized Banglish** and prefers concise Bangla explanations when replying.
- **Core requirements discussed & agreed upon:**
  1. Two apps total — **no cloud, no central backend server**:
     - `android-app/` (`.apk` for Android)
     - `desktop-app/` (`.deb` primary for Ubuntu/Mint, `.AppImage` optional portable bonus)
     - `protocol/` (shared JSON/mTLS contract documentation — not a separate app)
  2. **Strong personal security** (because the phone has banking apps, bKash/Nagad, OTPs, Authenticator, Password Manager):
     - **Mutual TLS (mTLS) + SHA-256 Certificate Pinning**
     - **QR Code Pairing** with single-use expiring token (120s TTL)
     - **Unpair / Offline Revoke / Reset Identity** from either phone or PC
     - **Sensitive App Blocklist** (ignores notifications/OTP/capture from blocked packages)
     - **Trusted Wi-Fi Only** allowlist
     - **Auto-Disconnect on PC Lock**
     - **Biometric Approval** option for sensitive actions
     - **Persistent Connected Notification + One-Tap Disconnect Kill Switch** on Android
     - **OTP Auto-Clear Clipboard** after timeout
  3. **Works even when phone display is OFF & Wireless Debugging is OFF** for everyday features:
     - Notifications, OTP copy, Quick Reply, Clipboard Sync, File Transfer, Battery status, Ring My Phone, Gallery (`MediaStore`), Call List (`CallLog`), Contacts.
  4. **Hybrid Live Screen Control** (PC → Phone):
     - **Pro / Fast Mode (Wireless ADB + `scrcpy`):** 60 FPS, `--turn-screen-off` (keeps physical phone screen black to save battery & preserve privacy), configurable FPS, audio forwarding.
     - **Standard Mode (optional fallback, No-ADB):** `MediaProjection` + `Accessibility Service` (requires phone display ON).
  5. **Two-way Phone → PC Remote Control:**
     - Power control (`lock`, `sleep`, `shutdown`, `restart`)
     - Media/Volume control (`play_pause`, `next`, `prev`, `vol_up`, `vol_down`, `mute`)
     - Wireless Mouse/Scroll (`xdotool`)
     - Live PC status (`RAM`, `load avg`, `uptime`)
     - Future v2: Full PC live screen streaming (X11/Wayland), Tailscale/remote outside home Wi-Fi, phone camera as Linux webcam.
  6. **Lightweight footprint priority:** Low app size and RAM usage on both Linux and Android.

---

## 2. Tech Stack Decisions (and Why)

| Component | Chosen Stack | Why Chosen | Alternatives Considered |
|---|---|---|---|
| **Android App** | **Kotlin + Jetpack Compose (Material 3)** | Lightest (~9.2 MB APK, ~40–80 MB RAM), most reliable background `ForegroundService`, direct access to Android Keystore, `MediaStore`, `CallLog`, `NotificationListenerService`, `MediaProjection`, `AccessibilityService`. | **Expo (React Native):** Rejected because `Expo Go` cannot run `NotificationListenerService`, `AccessibilityService`, `MediaProjection`, `mTLS` pinning, or reliable foreground services; Expo Prebuild still requires writing native Kotlin modules and increases APK size (~35–60 MB) and RAM (~100–180 MB). |
| **Linux Desktop App** | **Tauri 2 (Rust + React 19 + TypeScript + Tailwind CSS v4)** | Uses Ubuntu/Mint's built-in `WebKitGTK` instead of bundling Chromium (~8–20 MB `.deb`, ~60–130 MB RAM vs Electron's 150+ MB / 350–600 MB RAM). Rust handles mTLS, mDNS, file streaming, and `adb`/`scrcpy` subprocesses cleanly. | Electron (too heavy), Rust+GTK4 (lighter but much slower UI development). |
| **Packaging (Linux)** | **`.deb` (primary) + `.AppImage` (bonus)** | Ubuntu & Linux Mint are Debian-based; `.deb` is native, small, handles dependencies (`adb`, `scrcpy`), and integrates with system tray/autostart. Tauri builds both `.deb` and `.AppImage` from the same config. | `.AppImage` alone (larger ~70–100 MB, less native dependency handling). |
| **Android Build Toolchain** | **Android Command Line Tools + SDK 35 + Gradle 8.10.2 (NO Android Studio)** | Saves disk space (~1.2–1.5 GB vs 5–10 GB for Android Studio + Emulator). Supports fast repeated local builds & testing on a physical phone. | Android Studio (too heavy for remaining disk space), GitHub Actions (0 MB local disk, good fallback if needed later). |
| **Security & Transport** | **mDNS (`_myphone._tcp.local.`) + QR Code + mTLS (`rustls` + Android Keystore ECDSA P-256) + WebSocket (`/ws/v1`) + HTTPS (`/api/v1/*`)** | No domain/CA exists on local Wi-Fi, so each device generates its own self-signed ECDSA P-256 cert and pins the peer's SHA-256 fingerprint during QR pairing. | Plain HTTP/WS (insecure on shared Wi-Fi). |

---

## 3. How mTLS, Pairing, Unpairing & Revocation Work

1. **Identity Generation:**
   - **Linux:** `rcgen` generates an ECDSA P-256 self-signed X.509 cert & key stored in `~/.config/my-phone/identity/` (`cert.pem`, `key.pem` with `chmod 600`).
   - **Android:** `AndroidKeyStore` generates an ECDSA P-256 keypair & self-signed cert under alias `myphone_client_identity`.
   - Fingerprint = uppercase hex `SHA-256` of DER-encoded certificate (`AA:BB:CC:...`). Short `deviceId` = first 12 hex chars.
2. **QR Code Pairing (`POST /api/v1/pair` on port `8765`):**
   - Desktop creates a single-use random 256-bit token (expires in 120s) and displays JSON QR: `{ v, type: "myphone_pair", host, port, deviceId, deviceName, certFingerprint, token, expiresAt }`.
   - Phone scans QR, opens TLS connection pinning the server cert to `certFingerprint` from the QR, and presents its own client cert in the mTLS handshake.
   - Desktop verifies: (a) token matches active unexpired QR token, (b) request body `certFingerprint` matches the actual TLS peer certificate SHA-256 fingerprint.
   - Token is consumed (single-use), peer is saved to `~/.config/my-phone/trusted_devices.json` (Linux) and `SharedPreferences("myphone_trust")` (Android).
3. **Persistent Connection (`GET /ws/v1` over mTLS):**
   - Every connection requires a valid client cert proof-of-possession.
   - Route handler checks peer cert fingerprint exists in `trusted_devices.json`; unknown/revoked devices immediately receive `403 Forbidden`.
4. **Unpair / Offline Revoke / Reset Identity:**
   - **Connected Unpair:** Sends `system.unpair`, removes peer fingerprint on both sides, kills active `scrcpy`/WebSocket session.
   - **Offline Revoke:** Removes peer fingerprint locally (even if peer is lost/offline); future mTLS handshakes from that peer are immediately rejected.
   - **Reset Identity:** Deletes own cert/key + trust list and regenerates a fresh ECDSA P-256 identity.

---

## 4. Machine Environment & Disk History

- **OS:** `Ubuntu 26.04.1 LTS` (`x86_64`)
- **Installed tools:**
  - `node` `v22.13.0`, `npm` `10.9.2`, `npx` `10.9.2` (`/home/sakib/.nvm/versions/node/v22.13.0/bin/`)
  - `rustc` `1.100.1`, `cargo` `1.100.1` (`$HOME/.cargo/bin/`)
  - `java` / `javac` OpenJDK `17.0.21.1`
  - `adb` `1.0.41` (`/home/sakib/.local/bin/adb`)
  - `scrcpy` `5.0.1` (`/home/sakib/.local/bin/scrcpy`)
  - Tauri system libs: `webkit2gtk-4.1` `2.52.6`, `openssl` `3.5.5`, `ayatana-appindicator3-0.1` `0.5.94`, `libxdo-dev`, `librsvg2-dev`, `build-essential`, `pkg-config`
  - Android SDK: `$HOME/Android/Sdk` (`cmdline-tools/latest`, `platforms;android-35`, `build-tools;35.0.0`, `build-tools;34.0.0`, `platform-tools`)
  - Gradle: `$HOME/.local/gradle-8.10.2/bin/gradle`
- **Disk Space Events & Mitigations:**
  - Initial `npm run tauri dev` failed with `No space left on device (os error 28)` (`704M` free on 228G partition).
  - Found `~/.npm` cache was **`9.7 GB`** and `desktop-app/src-tauri/target/` was **`5.1 GB`**.
  - Added `[profile.dev]` (`debug = 0`, `incremental = false`) and `[profile.release]` (`opt-level = "s"`, `lto = true`, `strip = true`) to `Cargo.toml`.
  - Switched `rustls` crypto provider from deprecated `ring::default_provider` to `aws_lc_rs::default_provider` (eliminated all compiler warnings).
  - User ran `npm cache clean --force` → freed disk space to **`11 GB` free**.
  - After installing Android cmdline-tools + SDK 35 + Gradle 8.10.2 + building APK: **`7.3 GB` free**.

---

## 5. Complete Project File Map

```text
/home/sakib/Downloads/project/my-phone/
├── README.md                          # Project overview, install cmds, completed roadmap
├── PROJECT_CONTEXT.md                 # THIS FILE — full handoff context
├── protocol/
│   └── PROTOCOL.md                    # Shared v1 spec: mDNS, mTLS, QR, WS events, HTTP API, security rules
├── desktop-app/
│   ├── README.md
│   ├── package.json                   # React 19, Vite 6, Tailwind v4, Tauri API v2, qrcode.react, lucide-react
│   ├── tsconfig.json                  # Strict TS (noUnusedLocals, noUnusedParameters)
│   ├── vite.config.ts                 # Port 1420 for Tauri dev
│   ├── index.html
│   ├── src/
│   │   ├── main.tsx
│   │   ├── index.css                  # Tailwind v4 import, dark color-scheme
│   │   ├── types.ts                   # All TS interfaces matching Rust structs & protocol
│   │   └── App.tsx                    # Full 5-tab UI: Pair & Devices, Sync & Files, Gallery & Calls, Screen Control, Settings
│   └── src-tauri/
│       ├── Cargo.toml                 # Tauri 2, rustls 0.23, tokio-rustls, tokio-tungstenite, mdns-sd, rcgen, etc.
│       ├── build.rs
│       ├── tauri.conf.json            # Product "My-Phone", targets ["deb", "appimage"], deb depends ["adb", "scrcpy"]
│       ├── capabilities/default.json
│       ├── icons/                     # Generated 32x32, 128x128, 128x128@2x, icon.png
│       └── src/
│           ├── main.rs                # Calls my_phone_desktop_lib::run()
│           ├── lib.rs                 # AppState (identity, active_pairing, ws_tx, screen, mdns) & all Tauri commands
│           ├── identity.rs            # ECDSA P-256 cert gen/load, SHA-256 fingerprint, trusted_devices.json, revoke/reset
│           ├── pairing.rs             # Local LAN IP detection, single-use 120s TTL QR payload generator
│           ├── mdns.rs                # _myphone._tcp.local. mDNS advertiser
│           ├── server.rs              # mTLS server (0.0.0.0:8765): /api/v1/pair, /api/v1/files/upload, /ws/v1 hub
│           ├── pc_control.rs          # Power (loginctl/systemctl), Media/Vol (playerctl/pactl), Mouse (xdotool), /proc status
│           ├── screen.rs              # Wireless ADB pair/connect/devices & scrcpy launcher (--turn-screen-off, --max-fps, --no-audio)
│           └── settings.rs            # Persistent ~/.config/my-phone/settings.json
└── android-app/
    ├── README.md
    ├── settings.gradle.kts
    ├── build.gradle.kts               # AGP 8.7.3, Kotlin 2.0.21, Compose plugin
    ├── gradle.properties
    ├── local.properties               # sdk.dir=/home/sakib/Android/Sdk
    └── app/
        ├── build.gradle.kts           # compileSdk 35, minSdk 26, targetSdk 35, Compose BOM, OkHttp 4.12, ZXing 4.3
        ├── build/outputs/apk/debug/app-debug.apk   # Built clean APK (9.2 MB)
        └── src/main/
            ├── AndroidManifest.xml    # Currently trimmed for Play Protect compatibility (see Section 6)
            └── java/com/sakib/myphone/
                ├── MainActivity.kt              # Compose UI: identity, QR scan, auto-start MyPhoneService, Connect/Disconnect, Unpair, Reset
                ├── data/Models.kt               # PairingQrPayload, TrustedPc, PhoneIdentity
                ├── data/PhoneDataProvider.kt    # MediaStore, CallLog, ContactsContract queries
                ├── security/IdentityManager.kt  # Android Keystore ECDSA P-256 cert, SHA-256 fingerprint, trust prefs
                ├── security/SecurityPolicy.kt   # Blocked packages & trusted Wi-Fi SSIDs
                ├── network/PairingClient.kt     # OkHttp mTLS client with strict SHA-256 server pinning
                └── service/
                    ├── MyPhoneService.kt            # ForegroundService: persistent wss:// mTLS, battery, ring, clipboard, gallery/calls/contacts responder
                    └── PhoneNotificationListener.kt # Notification listener + blocklist + OTP regex (currently disabled in manifest)
```

---

## 6. Play Protect Issue & Current Android Manifest State

- When the user copied the first `app-debug.apk` directly to their phone, **Google Play Protect blocked installation**.
- **Root cause:** Sideloaded debug-signed APKs requesting `SEND_SMS`, `READ_CALL_LOG`, `CALL_PHONE`, and `BIND_NOTIFICATION_LISTENER_SERVICE` are heavily flagged by Play Protect Enhanced Fraud Protection on Android 13–15.
- **Action taken:**
  1. Temporarily removed `SEND_SMS`, `READ_CALL_LOG`, `CALL_PHONE`, and the `PhoneNotificationListener` `<service>` declaration from `android-app/app/src/main/AndroidManifest.xml` (all Kotlin files remain in the repo so they can be re-enabled when installing via `adb install -r`).
  2. Updated `MainActivity.kt` so that immediately after QR pairing succeeds (and when reopening with a saved PC), `MyPhoneService` auto-starts via `ContextCompat.startForegroundService(...)`, and added **Connect / Disconnect** buttons alongside **Unpair** and **Reset Identity**.
  3. Rebuilt `app-debug.apk` cleanly (`9.2 MB`, 19s incremental build).
- **Note for user if Play Protect still warns:**
  - Use **More details → Install anyway**, or temporarily toggle **Play Store → Profile → Play Protect → Settings → Scan apps with Play Protect OFF** during install (then turn back ON), OR install via USB using `adb install -r ...`.

---

## 7. Build & Run Status (All Verified)

- **Desktop Frontend (`tsc && vite build`):** ✅ Passed (`dist/assets/index-QqNqvgq_.js`, `85.99 kB` gzip)
- **Desktop Rust Backend (`cargo check`):** ✅ Passed (`2.10s`, **0 errors, 0 warnings**)
- **Android APK (`gradle assembleDebug --no-daemon`):** ✅ Passed (`19s` incremental, **`9.2 MB`**)

### Quick Commands

**Run Desktop App (Dev):**
```bash
export PATH="$HOME/.cargo/bin:$PATH"
cd /home/sakib/Downloads/project/my-phone/desktop-app
npm run tauri dev
```

**Build Linux `.deb` & `.AppImage`:**
```bash
export PATH="$HOME/.cargo/bin:$PATH"
cd /home/sakib/Downloads/project/my-phone/desktop-app
npm run tauri build
```

**Rebuild Android Debug APK:**
```bash
export ANDROID_HOME="$HOME/Android/Sdk"
export ANDROID_SDK_ROOT="$HOME/Android/Sdk"
cd /home/sakib/Downloads/project/my-phone/android-app
"$HOME/.local/gradle-8.10.2/bin/gradle" assembleDebug --no-daemon
```

**Install APK via USB / Wireless ADB (bypasses Play Protect block):**
```bash
adb install -r /home/sakib/Downloads/project/my-phone/android-app/app/build/outputs/apk/debug/app-debug.apk
```

---

## 8. Suggested Next Steps (When Continuing in Another IDE/Session)

1. **End-to-end live test on real phone + PC on same Wi-Fi:**
   - Start `desktop-app` (`npm run tauri dev`), open `My-Phone` on Android, scan QR code, verify `Connected` badge, battery level, Ring My Phone, clipboard sync, Gallery/Contacts requests.
2. **Android-side Remote Control UI:**
   - Add a second screen/tab in `MainActivity.kt` with buttons to trigger `pc.power` (`lock`, `sleep`, `shutdown`, `restart`), `pc.media` (`play_pause`, `next`, `prev`, `vol_up`, `vol_down`, `mute`), and a touch surface sending `pc.mouse` events.
3. **Android file picker → Desktop upload:**
   - Wire Android `ActivityResultContracts.OpenDocument` to `POST https://<host>:<port>/api/v1/files/upload` with `X-File-Name` header over the pinned `PairingClient` mTLS client.
4. **Gallery image thumbnail streaming:**
   - Add thumbnail byte transfer (e.g. Base64 chunk or local HTTP over mTLS) so `Gallery & Calls` shows actual image previews instead of metadata cards only.
5. **Re-enable `PhoneNotificationListener`, `READ_CALL_LOG`, `CALL_PHONE`, `SEND_SMS`** when deploying via `adb install -r` (or a signed release keystore).
6. **Optional System Tray + Autostart** on Linux (Ubuntu/Mint) and full `tauri build` for `.deb` / `.AppImage`.
7. **v2 features:** Wayland/X11 live PC screen → phone streaming, Tailscale/WireGuard remote access, phone camera as Linux webcam.
