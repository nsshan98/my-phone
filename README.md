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

### Smart Version Bump & Release (`./scripts/release.sh`)

Run the interactive release helper to analyze your changes, confirm the next Semantic Version (`1.0.1` patch, `1.1.0` minor, `2.0.0` major, or keep current), update all desktop & Android version files, and push to `main` + `prod`:

```bash
./scripts/release.sh
```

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
*(The `.deb` automatically installs `adb`, `scrcpy`, `playerctl`, `xdotool`, `ydotool`, and `zenity`.)*

#### One-Time Ubuntu Wayland Setup (Optional — for Wireless Touchpad)
On X11 / Linux Mint, Wireless Touchpad works out of the box with `xdotool`. On **Ubuntu Wayland**, Linux requires one-time `/dev/uinput` permission for `ydotool`:
```bash
sudo usermod -aG input "$USER"
echo 'KERNEL=="uinput", GROUP="input", MODE="0660"' | sudo tee /etc/udev/rules.d/80-uinput.rules
sudo udevadm control --reload-rules && sudo udevadm trigger
```
Log out and log back in, then start `ydotoold &` (or enable its user service).

To remove this permission later:
```bash
sudo gpasswd -d "$USER" input && sudo rm -f /etc/udev/rules.d/80-uinput.rules && sudo udevadm control --reload-rules && sudo udevadm trigger
```

### Windows (PowerShell)
```powershell
cd desktop-app
npm ci
npm run tauri build -- --bundles nsis,msi
```

### Android (`.apk`)
1. Download and install the signed release `.apk` on your Android phone.
2. Open **My Phone** and tap **Scan PC QR Code to Pair** (grant **Camera** permission when asked).
3. Under **Permissions & Features**, tap **Allow** only for what you want to share:
   - **Connection Alert** (persistent status & Disconnect button)
   - **Gallery Access** (choose **Allow all** to browse all photos)
   - **Contacts Access** & **Call Log Access**
4. *(Recommended for background sync while locked)*: **App Info → Battery saver → No restrictions**.

#### Building Android APK Locally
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
