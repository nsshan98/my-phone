# My-Phone

Two-way local-first personal continuity suite connecting **Android** with **Linux (Ubuntu / Mint)** and **Windows** over local Wi-Fi/LAN with **Mutual TLS (mTLS) + Certificate Pinning**.

- **100% Local-First** — no cloud, no account, no tracking.
- **`protocol/`** — Shared discovery, pairing, mTLS, WebSocket, and HTTP API spec.
- **`desktop-app/`** — Cross-platform desktop app built with **Tauri 2 (Rust + React 19 + TypeScript + Tailwind v4)**.
- **`android-app/`** — Android app built with **Kotlin + Jetpack Compose (Material 3)**.

---

## Automated Production Releases (`prod` Branch)

Every push to the **`prod`** branch triggers [`.github/workflows/release.yml`](.github/workflows/release.yml) and publishes a GitHub Release with:
- **Linux:** `.deb` (Ubuntu / Mint) and `.AppImage`
- **Windows:** `.exe` (NSIS) and `.msi`
- **Android:** Signed Release `.apk` (R8 minified & shrunk)

Only the **latest 3 releases** are kept automatically (older releases and tags are cleaned up).

### Required GitHub Secrets (for Android Release Signing)

Add these under **Repo → Settings → Secrets and variables → Actions**:
- `KEYSTORE_BASE64` — `base64 -w 0 my-phone-release.jks`
- `KEYSTORE_PASSWORD`
- `KEY_ALIAS` — e.g. `myphone`
- `KEY_PASSWORD`

Generate a keystore once on your PC:
```bash
keytool -genkeypair -v -keystore my-phone-release.jks \
  -keyalg RSA -keysize 2048 -validity 10000 -alias myphone
```
*(Back up this `.jks` file and password safely; never commit it to Git.)*

---

## Local Production Build Commands

### Linux (Ubuntu / Mint)
```bash
# One-time dependencies
sudo apt update && sudo apt install -y \
  build-essential curl wget file libssl-dev pkg-config \
  libwebkit2gtk-4.1-dev libayatana-appindicator3-dev librsvg2-dev libxdo-dev

# Build .deb and .AppImage
cd desktop-app
npm ci
npm run tauri build -- --bundles deb,appimage
```
Install `.deb`:
```bash
sudo apt install ./src-tauri/target/release/bundle/deb/*.deb
```

### Windows (PowerShell)
```powershell
cd desktop-app
npm ci
npm run tauri build -- --bundles nsis,msi
```

### Android (`.apk`)
```bash
# Release (signed)
export KEYSTORE_PATH=/path/to/my-phone-release.jks
export KEYSTORE_PASSWORD="your-store-password"
export KEY_ALIAS="myphone"
export KEY_PASSWORD="your-key-password"
cd android-app
gradle assembleRelease --no-daemon

# Debug (for quick local testing)
cd android-app
gradle assembleDebug --no-daemon
```

---

## Development (Desktop)
```bash
cd desktop-app
npm run tauri dev
```
