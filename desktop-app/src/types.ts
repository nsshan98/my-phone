export interface DeviceIdentity {
  deviceId: string;
  deviceName: string;
  certFingerprint: string;
  configDir: string;
}

export interface TrustedDevice {
  deviceId: string;
  deviceName: string;
  certFingerprint: string;
  pairedAt: string;
  lastSeen: string | null;
}

export interface PairingPayload {
  v: number;
  type: string;
  host: string;
  port: number;
  deviceId: string;
  deviceName: string;
  certFingerprint: string;
  token: string;
  expiresAt: number;
}

export interface SystemToolStatus {
  adbAvailable: boolean;
  adbVersion: string | null;
  scrcpyAvailable: boolean;
  scrcpyVersion: string | null;
}

export interface AppSettings {
  trustedWifiOnly: boolean;
  trustedSsids: string[];
  autoConnectOnStartup: boolean;
  autoExpireInactiveDevices: boolean;
  autoExpireDays: number;

  sensitiveAppBlocklist: string[];
  autoDisconnectOnPcLock: boolean;
  biometricApproval: boolean;
  otpAutoClearSec: number;

  clipboardMode: "two_way" | "phone_to_pc" | "pc_to_phone" | "off";
  notificationSync: boolean;
  downloadFolder: string;
  askWhereToSave: boolean;
  lowBatteryAlertPct: number;
  allowPhoneToControlPc: boolean;

  screenMode: "auto" | "scrcpy" | "standard";
  turnPhoneScreenOff: boolean;
  screenMaxFps: number;
  audioForward: boolean;

  minimizeToTray: boolean;
  theme: "dark" | "light" | "system";
  doNotDisturb: boolean;
}

export interface ReceivedFile {
  name: string;
  sizeBytes: number;
  path: string;
}

export interface PhoneNotification {
  key: string;
  packageName: string;
  appName: string;
  title: string;
  text: string;
  otp?: string;
  canReply: boolean;
  ts: number;
}

export interface BatteryStatus {
  level: number;
  charging: boolean;
}

export interface WsEnvelope {
  v: number;
  id: string;
  type: string;
  ts: number;
  payload: Record<string, unknown>;
}

export interface GalleryItem {
  id: number;
  name: string;
  mimeType: string;
  sizeBytes: number;
  dateAdded: number;
  thumb?: string;
}

export interface CallEntry {
  number: string;
  name: string;
  type: "incoming" | "outgoing" | "missed" | "other";
  date: number;
  durationSec: number;
}

export interface ContactEntry {
  name: string;
  number: string;
}

export interface PcStatus {
  ramTotalMb: number;
  ramUsedMb: number;
  loadAvg1m: string;
  uptimeMins: number;
}
