# My-Phone Protocol Specification (v1)

This document defines the shared communication contract between **`desktop-app/`** (Tauri/Rust) and **`android-app/`** (Kotlin).

---

## 1. Local Discovery (mDNS)

- Service type: `_myphone._tcp.local.`
- Default port: `8765` (TLS WebSocket + HTTPS API on the same port, or configurable in settings).
- TXT records:
  - `v=1` (protocol version)
  - `id=<short_device_id>` (first 12 hex chars of certificate SHA-256)
  - `name=<human_readable_name>`
  - `platform=linux|android`

---

## 2. Identity & Mutual TLS (mTLS) + Certificate Pinning

1. Each device generates its own **self-signed X.509 certificate** (ECDSA P-256 recommended, valid 10 years).
2. Storage:
   - **Android:** `Android Keystore` (hardware-backed when available).
   - **Linux:** `~/.config/my-phone/identity/` (`chmod 600` for private key).
3. Device identity fingerprint = uppercase hex **SHA-256** of the DER-encoded certificate.
4. Every connection after pairing uses **strict mTLS**:
   - Both client and server present their certificate.
   - Standard CA chain validation is replaced by **pinned SHA-256 fingerprint allowlist** check.
   - Any unknown or revoked fingerprint is immediately rejected during TLS handshake.

---

## 3. QR Code Pairing Flow

1. Desktop displays a QR code containing JSON (expires in 2 minutes, single-use token):

```json
{
  "v": 1,
  "type": "myphone_pair",
  "host": "192.168.0.105",
  "port": 8765,
  "deviceId": "A1B2C3D4E5F6",
  "deviceName": "Sakib-Ubuntu",
  "certFingerprint": "A1:B2:C3:...",
  "token": "random-256-bit-base64url",
  "expiresAt": 1765700000
}
```

2. Phone scans QR and connects to `https://<host>:<port>/api/v1/pair` over TLS:
   - Phone verifies server certificate SHA-256 matches `certFingerprint` from QR.
   - Phone presents its own client certificate in the mTLS handshake.
   - Phone sends JSON body:

```json
{
  "token": "random-256-bit-base64url",
  "deviceId": "F6E5D4C3B2A1",
  "deviceName": "Sakib-Phone",
  "certFingerprint": "F6:E5:D4:..."
}
```

3. Desktop verifies:
   - `token` matches active unexpired QR token.
   - Presented TLS client certificate fingerprint matches `certFingerprint`.
4. Desktop stores phone's fingerprint in `trusted_devices.json` and returns `{ "ok": true, "deviceName": "Sakib-Ubuntu" }`.
5. Phone stores desktop's fingerprint and switches to persistent WebSocket `/ws/v1`.

### Unpair / Revoke / Reset Identity

- **Connected Unpair:** Either side sends WebSocket event `system.unpair`, deletes peer fingerprint locally, closes active sockets & `scrcpy`/`adb` sessions.
- **Offline Revoke:** User removes peer fingerprint from local trust list; any future mTLS handshake from that peer fails immediately.
- **Reset Identity:** Deletes own cert + key + trust list and regenerates a fresh keypair.

---

## 4. WebSocket Envelope (`/ws/v1`)

All real-time messages share one envelope:

```json
{
  "v": 1,
  "id": "uuid-v4",
  "type": "clipboard.set",
  "ts": 1765700000123,
  "payload": {}
}
```

### Message Types

#### System & Security
- `system.hello` — `{ deviceId, deviceName, platform, appVersion, capabilities[] }`
- `system.ping` / `system.pong` — heartbeat (every 15s)
- `system.unpair` — `{ reason }`
- `system.lock` — sent when PC locks screen (auto-disconnects sensitive streams)
- `system.battery` — `{ level, charging, temperature }`
- `system.ring` — `{ action: "start" | "stop" }` (Ring My Phone)

#### Clipboard & OTP (Phone ↔ PC)
- `clipboard.set` — `{ text, source: "phone" | "desktop", isSensitive: false, autoClearSec: 0 }`

#### Notifications & SMS (Phone → PC, Reply PC → Phone)
- `notification.posted` — `{ key, packageName, appName, title, text, otp?, canReply, ts }`
- `notification.removed` — `{ key }`
- `notification.reply` — `{ key, text }`
- `sms.received` — `{ threadId, address, contactName?, body, ts }`
- `sms.send` — `{ address, body }`

#### Phone → PC Remote Control
- `pc.power` — `{ action: "lock" | "sleep" | "shutdown" | "restart" }`
- `pc.media` — `{ action: "play_pause" | "next" | "prev" | "vol_up" | "vol_down" | "mute" }`
- `pc.mouse` — `{ kind: "move" | "click" | "scroll", dx, dy, button? }`
- `pc.key` — `{ text?, key?, modifiers? }`
- `pc.status` — `{ cpuPercent, ramUsedMb, ramTotalMb, diskUsedGb, diskTotalGb, battery? }`

#### Screen Mirroring (PC → Phone)
- `screen.request` — `{ preferredMode: "auto" | "scrcpy" | "standard", turnScreenOff: true, maxFps: 60, audio: true }`
- `screen.status` — `{ active, mode, error? }`
- `screen.stop` — `{}`

---

## 5. HTTPS Endpoints (over mTLS)

### Phone API (served by Android app on demand or proxied over tunnel)
- `GET  /api/v1/gallery/albums`
- `GET  /api/v1/gallery/items?albumId=&limit=50&cursor=`
- `GET  /api/v1/gallery/thumb/{id}`
- `GET  /api/v1/gallery/file/{id}`
- `GET  /api/v1/calls?limit=100&offset=0`
- `GET  /api/v1/contacts?q=`
- `POST /api/v1/calls/dial` — `{ number }`
- `GET  /api/v1/files/list?path=`
- `GET  /api/v1/files/download?path=`
- `POST /api/v1/files/upload?path=` (streaming body)

### Desktop API (served by Tauri Rust backend)
- `POST /api/v1/pair` — complete QR pairing
- `POST /api/v1/files/upload` — receive file from phone (saved to configured download folder)
- `GET  /api/v1/pc/files/list?path=` — browse allowed shared PC directories
- `GET  /api/v1/pc/files/download?path=` — download PC file to phone
- `GET  /api/v1/pc/screenshot` — capture and return PNG screenshot

---

## 6. Security Policy Rules

1. **Trusted Wi-Fi Only:** Auto-connect only on user-approved SSID/BSSID list.
2. **Sensitive App Blocklist:** Notifications, OTP extraction, and screen capture ignore packages listed in the blocklist (e.g., banking apps, bKash/Nagad, authenticators, password managers).
3. **Auto-Disconnect on PC Lock:** When Linux desktop locks, emit `system.lock` and stop screen mirroring.
4. **Biometric Gate (optional):** High-risk actions (file delete, power shutdown, screen control start) require biometric confirmation when enabled.
5. **OTP Auto-Clear:** When `isSensitive: true` and `autoClearSec > 0`, desktop clears clipboard after timeout if contents still match.
