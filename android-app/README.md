# Android App (Kotlin + Jetpack Compose)

Planned stack:
- **Language/UI:** Kotlin + Jetpack Compose (Material 3)
- **Security:** `Android Keystore` self-signed ECDSA cert + mTLS certificate pinning
- **Background:** `ForegroundService` (mDNS + WebSocket/HTTPS client)
- **System APIs:** `NotificationListenerService`, `MediaStore`, `CallLog`, `ContactsContract`, `SmsManager`, `ClipboardManager`, optional `MediaProjection` + `AccessibilityService`

Next step: install JDK 17 and Android SDK (`ANDROID_HOME`) from the root [README.md](../README.md), then scaffold the Gradle/Compose app here.
