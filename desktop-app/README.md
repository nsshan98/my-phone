# Desktop App (Linux — Tauri 2)

Planned stack:
- **Backend (`src-tauri/`):** Rust + Tauri 2 (`rustls` mTLS, `tokio-tungstenite`, `mdns-sd`, `axum`, `scrcpy`/`adb` runner)
- **Frontend (`src/`):** React + TypeScript + Tailwind CSS
- **Packaging:** `.deb` (primary for Ubuntu/Mint) and `.AppImage` (optional portable)

Next step: install Rust and Tauri 2 system libraries from the root [README.md](../README.md), then scaffold the Tauri 2 app here.
