import { useCallback, useEffect, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { QRCodeSVG } from "qrcode.react";
import {
  BatteryCharging,
  Check,
  Copy,
  FolderOpen,
  FolderSync,
  Images,
  Info,
  Lock,
  MonitorSmartphone,
  Phone,
  Play,
  QrCode,
  RefreshCw,
  RotateCcw,
  Send,
  Settings,
  ShieldCheck,
  Smartphone,
  Square,
  Trash2,
  Volume2,
  Wifi,
} from "lucide-react";
import type {
  AppSettings,
  BatteryStatus,
  CallEntry,
  ContactEntry,
  DeviceIdentity,
  GalleryItem,
  PairingPayload,
  PcStatus,
  ReceivedFile,
  SystemToolStatus,
  TrustedDevice,
  WsEnvelope,
} from "./types";

type TabId = "pair" | "sync" | "gallery" | "calls" | "screen" | "settings";

const KNOWN_APPS: { name: string; pkg: string }[] = [
  { name: "bKash", pkg: "com.bKash.customerapp" },
  { name: "Nagad", pkg: "com.konasl.nagad" },
  { name: "Rocket", pkg: "com.dbbl.mbs.apps.main" },
  { name: "Upay", pkg: "bd.com.upay.customer" },
  { name: "Citytouch", pkg: "com.thecitybank.citytouch" },
  { name: "BRAC Bank Astha", pkg: "com.bracbank.astha" },
  { name: "Google Authenticator", pkg: "com.google.android.apps.authenticator2" },
  { name: "Microsoft Authenticator", pkg: "com.azure.authenticator" },
  { name: "Authy", pkg: "com.authy.authy" },
  { name: "Bitwarden", pkg: "com.x8bit.bitwarden" },
  { name: "1Password", pkg: "com.onepassword.android" },
  { name: "WhatsApp", pkg: "com.whatsapp" },
  { name: "Messenger", pkg: "com.facebook.orca" },
  { name: "Telegram", pkg: "org.telegram.messenger" },
  { name: "Gmail", pkg: "com.google.android.gm" },
  { name: "Google Pay / Wallet", pkg: "com.google.android.apps.walletnfcrel" },
];

const appLabel = (pkg: string) =>
  KNOWN_APPS.find((a) => a.pkg === pkg)?.name ?? pkg;

export default function App() {
  const [tab, setTab] = useState<TabId>("pair");
  const [identity, setIdentity] = useState<DeviceIdentity | null>(null);
  const [pairing, setPairing] = useState<PairingPayload | null>(null);
  const [trusted, setTrusted] = useState<TrustedDevice[]>([]);
  const [connectedIds, setConnectedIds] = useState<string[]>([]);
  const [settings, setSettings] = useState<AppSettings | null>(null);
  const [tools, setTools] = useState<SystemToolStatus | null>(null);
  const [secondsLeft, setSecondsLeft] = useState<number>(0);
  const [copiedFp, setCopiedFp] = useState(false);
  const [savingSettings, setSavingSettings] = useState(false);
  const [savedNotice, setSavedNotice] = useState(false);
  const [newBlockedPkg, setNewBlockedPkg] = useState("");
  const [phoneApps, setPhoneApps] = useState<{ name: string; pkg: string }[]>([]);
  const [battery, setBattery] = useState<BatteryStatus | null>(null);
  const [ringing, setRinging] = useState(false);
  const [clipboardDraft, setClipboardDraft] = useState("");
  const [lastPhoneClipboard, setLastPhoneClipboard] = useState<string | null>(null);
  const [receivedFiles, setReceivedFiles] = useState<ReceivedFile[]>([]);
  const [galleryItems, setGalleryItems] = useState<GalleryItem[]>([]);
  const [galleryQuery, setGalleryQuery] = useState("");
  const [galleryHasMore, setGalleryHasMore] = useState(false);
  const [galleryLoadingMore, setGalleryLoadingMore] = useState(false);
  const [callsLoading, setCallsLoading] = useState(false);
  const [contactsLoading, setContactsLoading] = useState(false);
  const [appsLoading, setAppsLoading] = useState(false);
  const [adbRefreshing, setAdbRefreshing] = useState(false);
  const [refreshingQr, setRefreshingQr] = useState(false);
  const [copiedWaylandCmd, setCopiedWaylandCmd] = useState(false);
  const [showWaylandInfo, setShowWaylandInfo] = useState(false);
  const galleryRequestedOffsetRef = useRef(0);
  const [previewItem, setPreviewItem] = useState<GalleryItem | null>(null);
  const [previewFullUrl, setPreviewFullUrl] = useState<string | null>(null);
  const [previewSavedPath, setPreviewSavedPath] = useState<string | null>(null);
  const [previewCopied, setPreviewCopied] = useState(false);
  const [calls, setCalls] = useState<CallEntry[]>([]);
  const [contacts, setContacts] = useState<ContactEntry[]>([]);
  const [contactQuery, setContactQuery] = useState("");
  const [adbPairTarget, setAdbPairTarget] = useState("");
  const [adbPairCode, setAdbPairCode] = useState("");
  const [adbConnectTarget, setAdbConnectTarget] = useState("");
  const [adbDevices, setAdbDevices] = useState<string[]>([]);
  const [screenRunning, setScreenRunning] = useState(false);
  const [screenNotice, setScreenNotice] = useState<string | null>(null);
  const [pcStatus, setPcStatus] = useState<PcStatus | null>(null);
  const [syncNotice, setSyncNotice] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  const generateQr = useCallback(async () => {
    setRefreshingQr(true);
    try {
      const payload = await invoke<PairingPayload>("create_pairing_qr");
      setPairing(payload);
      setSecondsLeft(
        Math.max(0, payload.expiresAt - Math.floor(Date.now() / 1000))
      );
      setError(null);
    } catch (e) {
      setError(String(e));
    } finally {
      setRefreshingQr(false);
    }
  }, []);

  const loadAll = useCallback(async () => {
    try {
      const [id, devices, connected, cfg, toolStatus, files, adbList, running, status] =
        await Promise.all([
          invoke<DeviceIdentity>("get_identity"),
          invoke<TrustedDevice[]>("get_trusted_devices"),
          invoke<string[]>("get_connected_devices").catch(() => [] as string[]),
          invoke<AppSettings>("get_settings"),
          invoke<SystemToolStatus>("get_system_tools"),
          invoke<ReceivedFile[]>("get_received_files"),
          invoke<string[]>("adb_devices").catch(() => [] as string[]),
          invoke<boolean>("is_screen_running").catch(() => false),
          invoke<PcStatus>("get_pc_status").catch(() => null),
        ]);
      setIdentity(id);
      setTrusted(devices);
      setConnectedIds(connected);
      setSettings(cfg);
      setTools(toolStatus);
      setReceivedFiles(files);
      setAdbDevices(adbList);
      setScreenRunning(running);
      setPcStatus(status);
      await generateQr();
    } catch (e) {
      setError(String(e));
    }
  }, [generateQr]);

  useEffect(() => {
    loadAll();
  }, [loadAll]);

  useEffect(() => {
    if (tab !== "screen") return;
    invoke<string[]>("adb_auto_connect")
      .then((list) => setAdbDevices(list))
      .catch(() => { });
  }, [tab]);

  useEffect(() => {
    const unsubs: Array<() => void> = [];
    listen<TrustedDevice>("device-paired", (e) => {
      setTrusted((prev) => [
        ...prev.filter((d) => d.deviceId !== e.payload.deviceId),
        e.payload,
      ]);
      generateQr();
    }).then((u) => unsubs.push(u));
    listen<TrustedDevice>("device-connected", (e) => {
      setConnectedIds((prev) =>
        prev.includes(e.payload.deviceId) ? prev : [...prev, e.payload.deviceId]
      );
    }).then((u) => unsubs.push(u));
    listen<string>("device-disconnected", (e) => {
      setConnectedIds((prev) => prev.filter((id) => id !== e.payload));
    }).then((u) => unsubs.push(u));
    listen<string>("device-revoked", (e) => {
      setTrusted((prev) => prev.filter((d) => d.deviceId !== e.payload));
      setConnectedIds((prev) => prev.filter((id) => id !== e.payload));
    }).then((u) => unsubs.push(u));
    listen<ReceivedFile>("file-received", (e) => {
      setReceivedFiles((prev) => [
        e.payload,
        ...prev.filter((f) => f.name !== e.payload.name),
      ]);
      setSyncNotice(`Received file: ${e.payload.name}`);
      setTimeout(() => setSyncNotice(null), 2500);
    }).then((u) => unsubs.push(u));
    listen<WsEnvelope>("ws-message", (e) => {
      const msg = e.payload;
      if (msg.type === "system.battery") {
        setBattery({
          level: Number(msg.payload.level ?? 0),
          charging: Boolean(msg.payload.charging),
        });
      } else if (msg.type === "clipboard.set") {
        const text = String(msg.payload.text ?? "");
        if (text) {
          setLastPhoneClipboard(text);
          navigator.clipboard.writeText(text).catch(() => { });
          const autoClear = Number(msg.payload.autoClearSec ?? 0);
          if (msg.payload.isSensitive && autoClear > 0) {
            setTimeout(() => {
              navigator.clipboard.readText().then((cur) => {
                if (cur === text) {
                  navigator.clipboard.writeText("").catch(() => { });
                }
              }).catch(() => { });
            }, autoClear * 1000);
          }
        }
      } else if (msg.type === "gallery.list") {
        const items = (msg.payload.items ?? []) as GalleryItem[];
        const offset =
          msg.payload.offset !== undefined
            ? Number(msg.payload.offset)
            : galleryRequestedOffsetRef.current;
        const hasMore = Boolean(msg.payload.hasMore);
        setGalleryHasMore(hasMore);
        setGalleryLoadingMore(false);
        setGalleryItems((prev) =>
          offset === 0
            ? items
            : [
              ...prev,
              ...items.filter((it) => !prev.some((p) => p.id === it.id)),
            ]
        );
      } else if (msg.type === "gallery.full.response") {
        const url = String(msg.payload.dataUrl ?? "");
        if (url) setPreviewFullUrl(url);
      } else if (msg.type === "calls.list") {
        const items = (msg.payload.items ?? []) as CallEntry[];
        setCalls(items);
        setCallsLoading(false);
      } else if (msg.type === "contacts.list") {
        const items = (msg.payload.items ?? []) as ContactEntry[];
        setContacts(items);
        setContactsLoading(false);
      } else if (msg.type === "apps.list") {
        const items = (msg.payload.items ?? []) as { name: string; pkg: string }[];
        setPhoneApps(items);
        setAppsLoading(false);
      }
    }).then((u) => unsubs.push(u));
    return () => {
      unsubs.forEach((fn) => fn());
    };
  }, [generateQr]);

  useEffect(() => {
    if (!pairing) return;
    const timer = window.setInterval(() => {
      const left = Math.max(
        0,
        pairing.expiresAt - Math.floor(Date.now() / 1000)
      );
      setSecondsLeft(left);
      if (left === 0 && tab === "pair") {
        generateQr();
      }
    }, 1000);
    return () => window.clearInterval(timer);
  }, [pairing, tab, generateQr]);

  const handleCopyFingerprint = async () => {
    if (!identity) return;
    await navigator.clipboard.writeText(identity.certFingerprint);
    setCopiedFp(true);
    setTimeout(() => setCopiedFp(false), 1800);
  };

  const handleResetIdentity = async () => {
    const confirmed = window.confirm(
      "Resetting identity will generate a new TLS certificate and unpair all currently trusted devices. Continue?"
    );
    if (!confirmed) return;
    try {
      const updated = await invoke<DeviceIdentity>("reset_identity");
      setIdentity(updated);
      setTrusted([]);
      await generateQr();
    } catch (e) {
      setError(String(e));
    }
  };

  const handleRevoke = async (deviceId: string) => {
    try {
      const updated = await invoke<TrustedDevice[]>("revoke_device", {
        deviceId,
      });
      setTrusted(updated);
    } catch (e) {
      setError(String(e));
    }
  };

  const handleSaveSettings = async (next: AppSettings) => {
    setSettings(next);
    setSavingSettings(true);
    try {
      await invoke("save_settings", { newSettings: next });
      setSavedNotice(true);
      setTimeout(() => setSavedNotice(false), 1400);
    } catch (e) {
      setError(String(e));
    } finally {
      setSavingSettings(false);
    }
  };

  const addBlockedPackage = (explicitPkg?: string) => {
    if (!settings) return;
    const raw = (explicitPkg ?? newBlockedPkg).trim();
    if (!raw) return;
    const catalog = [...phoneApps, ...KNOWN_APPS];
    const match = catalog.find(
      (a) => a.name.toLowerCase() === raw.toLowerCase()
    );
    const pkgToAdd = match ? match.pkg : raw;
    if (settings.sensitiveAppBlocklist.includes(pkgToAdd)) {
      setNewBlockedPkg("");
      return;
    }
    setNewBlockedPkg("");
    handleSaveSettings({
      ...settings,
      sensitiveAppBlocklist: [...settings.sensitiveAppBlocklist, pkgToAdd],
    });
  };

  const removeBlockedPackage = (pkg: string) => {
    if (!settings) return;
    handleSaveSettings({
      ...settings,
      sensitiveAppBlocklist: settings.sensitiveAppBlocklist.filter(
        (p) => p !== pkg
      ),
    });
  };

  const sendEvent = useCallback(async (eventType: string, payload: Record<string, unknown>) => {
    try {
      await invoke("send_ws_event", { eventType, payload });
      setSyncNotice(`Sent: ${eventType}`);
      setTimeout(() => setSyncNotice(null), 1800);
    } catch (e) {
      setError(String(e));
    }
  }, []);

  const requestGalleryPage = useCallback(
    async (offset: number) => {
      if (galleryLoadingMore && offset > 0) return;
      galleryRequestedOffsetRef.current = offset;
      setGalleryLoadingMore(true);
      try {
        await sendEvent("gallery.request", { offset, limit: 100 });
        window.setTimeout(() => setGalleryLoadingMore(false), 10000);
      } catch {
        setGalleryLoadingMore(false);
      }
    },
    [galleryLoadingMore, sendEvent]
  );

  const handleLoadCalls = async () => {
    setCallsLoading(true);
    await sendEvent("calls.request", {});
    window.setTimeout(() => setCallsLoading(false), 10000);
  };

  const handleLoadContacts = async () => {
    setContactsLoading(true);
    await sendEvent("contacts.request", {});
    window.setTimeout(() => setContactsLoading(false), 10000);
  };

  const handleLoadPhoneApps = async () => {
    setAppsLoading(true);
    await sendEvent("apps.request", {});
    window.setTimeout(() => setAppsLoading(false), 10000);
  };

  const handleMainScroll = (e: React.UIEvent<HTMLElement>) => {
    if (tab !== "gallery" || !galleryHasMore || galleryLoadingMore || galleryQuery.trim()) {
      return;
    }
    const el = e.currentTarget;
    if (el.scrollHeight - el.scrollTop - el.clientHeight < 400) {
      requestGalleryPage(galleryItems.length);
    }
  };

  const handleToggleRing = async () => {
    const next = !ringing;
    setRinging(next);
    await sendEvent("system.ring", { action: next ? "start" : "stop" });
  };

  const handleSendClipboard = async () => {
    const text = clipboardDraft.trim();
    if (!text) return;
    await sendEvent("clipboard.set", {
      text,
      source: "desktop",
      isSensitive: false,
      autoClearSec: 0,
    });
    setClipboardDraft("");
  };

  const handleDownloadPreview = async () => {
    if (!previewItem) return;
    const dataUrl = previewFullUrl ?? previewItem.thumb;
    if (!dataUrl) return;
    try {
      let targetPath: string | null = null;
      if (settings?.askWhereToSave) {
        targetPath = await invoke<string | null>("pick_save_file_path", {
          defaultName: previewItem.name,
        });
        if (!targetPath) return; // User cancelled save dialog
      }
      const savedPath = await invoke<string>("save_gallery_image", {
        name: previewItem.name,
        dataUrl,
        targetPath,
      });
      setPreviewSavedPath(savedPath);
      const files = await invoke<ReceivedFile[]>("get_received_files");
      setReceivedFiles(files);
    } catch (e) {
      setError(String(e));
    }
  };

  const handleChooseDownloadFolder = async () => {
    if (!settings) return;
    try {
      const folder = await invoke<string | null>("pick_download_folder");
      if (folder) {
        await handleSaveSettings({ ...settings, downloadFolder: folder });
      }
    } catch (e) {
      setError(String(e));
    }
  };

  const handleCopyPreviewImage = async () => {
    if (!previewItem) return;
    const dataUrl = previewFullUrl ?? previewItem.thumb;
    if (!dataUrl) return;
    try {
      const img = new Image();
      img.src = dataUrl;
      await new Promise<void>((resolve, reject) => {
        img.onload = () => resolve();
        img.onerror = () => reject(new Error("Failed to decode image"));
      });
      const canvas = document.createElement("canvas");
      canvas.width = img.naturalWidth;
      canvas.height = img.naturalHeight;
      const ctx = canvas.getContext("2d");
      if (!ctx) throw new Error("Canvas unavailable");
      ctx.drawImage(img, 0, 0);
      const pngBlob = await new Promise<Blob | null>((resolve) =>
        canvas.toBlob(resolve, "image/png")
      );
      if (!pngBlob) throw new Error("PNG conversion failed");
      await navigator.clipboard.write([
        new ClipboardItem({ "image/png": pngBlob }),
      ]);
      setPreviewCopied(true);
      setTimeout(() => setPreviewCopied(false), 1800);
    } catch (e) {
      setError(`Copy image failed: ${e}`);
    }
  };

  const handleOpenFolder = async () => {
    try {
      await invoke("open_download_folder");
    } catch (e) {
      setError(String(e));
    }
  };

  const refreshAdbDevices = async () => {
    setAdbRefreshing(true);
    try {
      const list = await invoke<string[]>("adb_devices");
      const running = await invoke<boolean>("is_screen_running");
      setAdbDevices(list);
      setScreenRunning(running);
    } catch (e) {
      setError(String(e));
    } finally {
      setAdbRefreshing(false);
    }
  };

  const handleAdbPair = async () => {
    try {
      const msg = await invoke<string>("adb_pair", {
        target: adbPairTarget,
        code: adbPairCode,
      });
      setScreenNotice(msg || "Paired successfully");
      setAdbPairCode("");
      await refreshAdbDevices();
    } catch (e) {
      setError(String(e));
    }
  };

  const handleAdbConnect = async () => {
    try {
      const msg = await invoke<string>("adb_connect", {
        target: adbConnectTarget,
      });
      setScreenNotice(msg || "Connected");
      await refreshAdbDevices();
    } catch (e) {
      setError(String(e));
    }
  };

  const handleLaunchScreen = async (serial?: string) => {
    try {
      const msg = await invoke<string>("launch_screen_control", {
        serial: serial ?? null,
      });
      setScreenRunning(true);
      setScreenNotice(msg);
      setError(null);
    } catch (e) {
      setError(String(e));
    }
  };

  const handleStopScreen = async () => {
    try {
      await invoke("stop_screen_control");
      setScreenRunning(false);
      setScreenNotice("Screen control stopped");
    } catch (e) {
      setError(String(e));
    }
  };

  const handleLockAndDisconnect = async () => {
    try {
      await invoke("lock_and_disconnect");
      setScreenRunning(false);
    } catch (e) {
      setError(String(e));
    }
  };

  const navItems: { id: TabId; label: string; icon: typeof QrCode }[] = [
    { id: "pair", label: "Pair & Devices", icon: QrCode },
    { id: "sync", label: "Sync & Files", icon: FolderSync },
    { id: "gallery", label: "Gallery", icon: Images },
    { id: "calls", label: "Calls & Contacts", icon: Phone },
    { id: "screen", label: "Screen Control", icon: MonitorSmartphone },
    { id: "settings", label: "Settings", icon: Settings },
  ];

  return (
    <div className="flex h-screen bg-slate-950 text-slate-100">
      {/* Sidebar */}
      <aside className="flex w-60 flex-col border-r border-slate-800 bg-slate-900/70 p-4">
        <div className="mb-6 flex items-center gap-3 px-2">
          <div className="flex h-9 w-9 items-center justify-center rounded-xl bg-emerald-500/15 text-emerald-400">
            <Smartphone className="h-5 w-5" />
          </div>
          <div>
            <h1 className="text-base font-semibold tracking-tight">My Phone</h1>
            <p className="text-xs text-slate-400">Local mTLS Companion</p>
          </div>
        </div>

        <nav className="flex-1 space-y-1">
          {navItems.map((item) => {
            const Icon = item.icon;
            const active = tab === item.id;
            return (
              <button
                key={item.id}
                onClick={() => {
                  setTab(item.id);
                  setError(null);
                }}
                className={`flex w-full items-center gap-3 rounded-lg px-3 py-2.5 text-sm font-medium transition ${active
                  ? "bg-emerald-500/15 text-emerald-300"
                  : "text-slate-400 hover:bg-slate-800/80 hover:text-slate-200"
                  }`}
              >
                <Icon className="h-4 w-4" />
                {item.label}
              </button>
            );
          })}
        </nav>

        <div className="mt-4 rounded-xl border border-slate-800 bg-slate-950/60 p-3 text-xs">
          <div className="flex items-center gap-2 text-emerald-400">
            <ShieldCheck className="h-4 w-4" />
            <span className="font-medium">mTLS Ready</span>
          </div>
          <p className="mt-1 text-slate-400">
            {trusted.length === 0
              ? "No paired phone yet"
              : `${trusted.length} trusted device${trusted.length > 1 ? "s" : ""}`}
          </p>
          {tools && (
            <div className="mt-2 flex flex-wrap gap-1.5">
              <span
                className={`rounded px-1.5 py-0.5 text-[10px] font-medium ${tools.adbAvailable
                  ? "bg-emerald-500/15 text-emerald-300"
                  : "bg-amber-500/15 text-amber-300"
                  }`}
              >
                adb {tools.adbAvailable ? "OK" : "Missing"}
              </span>
              <span
                className={`rounded px-1.5 py-0.5 text-[10px] font-medium ${tools.scrcpyAvailable
                  ? "bg-emerald-500/15 text-emerald-300"
                  : "bg-amber-500/15 text-amber-300"
                  }`}
              >
                scrcpy {tools.scrcpyAvailable ? "OK" : "Missing"}
              </span>
            </div>
          )}
        </div>
      </aside>

      {/* Main Content */}
      <main onScroll={handleMainScroll} className="flex-1 overflow-y-auto p-6">
        {error && (
          <div className="mb-4 flex items-center justify-between gap-3 rounded-lg border border-rose-500/40 bg-rose-500/10 px-4 py-3 text-sm text-rose-200">
            <span>{error}</span>
            <button
              onClick={() => setError(null)}
              className="shrink-0 text-rose-300 hover:text-white"
              title="Dismiss"
            >
              ×
            </button>
          </div>
        )}

        {tab === "pair" && (
          <div className="mx-auto max-w-4xl space-y-6">
            <header className="flex items-center justify-between">
              <div>
                <h2 className="text-xl font-semibold">Pair & Devices</h2>
                <p className="text-sm text-slate-400">
                  Scan this QR code from the My-Phone Android app to establish
                  pinned Mutual TLS (mTLS).
                </p>
              </div>
              <button
                onClick={generateQr}
                disabled={refreshingQr}
                className="flex items-center gap-2 rounded-lg border border-slate-700 bg-slate-800 px-3 py-2 text-sm font-medium text-slate-200 hover:bg-slate-700 disabled:opacity-60"
              >
                <RefreshCw className={`h-4 w-4 ${refreshingQr ? "animate-spin" : ""}`} />
                {refreshingQr ? "Refreshing..." : "Refresh QR"}
              </button>
            </header>

            <div className="grid gap-6 md:grid-cols-[auto_1fr]">
              {/* QR Card */}
              <div className="flex flex-col items-center rounded-2xl border border-slate-800 bg-slate-900/60 p-6">
                <div className="rounded-xl bg-white p-3">
                  {pairing && secondsLeft > 0 ? (
                    <QRCodeSVG
                      value={JSON.stringify(pairing)}
                      size={280}
                      level="L"
                      includeMargin={true}
                    />
                  ) : (
                    <div className="flex h-[280px] w-[280px] flex-col items-center justify-center gap-2 text-center text-slate-700">
                      <QrCode className="h-10 w-10 text-slate-400" />
                      <p className="text-xs font-medium">QR Expired</p>
                      <button
                        onClick={generateQr}
                        className="rounded bg-slate-900 px-3 py-1 text-xs text-white"
                      >
                        Generate New
                      </button>
                    </div>
                  )}
                </div>

                <div className="mt-4 flex items-center gap-2 text-xs text-slate-400">
                  <Wifi className="h-3.5 w-3.5 text-emerald-400" />
                  <span>
                    {pairing ? `${pairing.host}:${pairing.port}` : "Detecting..."}
                  </span>
                </div>
                <p className="mt-1 text-xs font-medium text-amber-300">
                  {secondsLeft > 0
                    ? `Expires in ${secondsLeft}s`
                    : "Token expired — refresh to pair"}
                </p>
              </div>

              {/* Identity Card */}
              <div className="flex flex-col justify-between rounded-2xl border border-slate-800 bg-slate-900/60 p-6">
                <div className="space-y-4">
                  <div className="flex items-center justify-between">
                    <h3 className="text-sm font-semibold text-slate-200">
                      This PC Identity
                    </h3>
                    <span className="rounded-full bg-emerald-500/15 px-2.5 py-0.5 text-xs font-medium text-emerald-300">
                      ECDSA P-256
                    </span>
                  </div>

                  {identity ? (
                    <div className="space-y-3 text-sm">
                      <div className="grid grid-cols-2 gap-3">
                        <div className="rounded-lg bg-slate-950/60 p-3">
                          <p className="text-xs text-slate-400">Device Name</p>
                          <p className="mt-0.5 font-medium">
                            {identity.deviceName}
                          </p>
                        </div>
                        <div className="rounded-lg bg-slate-950/60 p-3">
                          <p className="text-xs text-slate-400">Device ID</p>
                          <p className="mt-0.5 font-mono text-emerald-300">
                            {identity.deviceId}
                          </p>
                        </div>
                      </div>

                      <div className="rounded-lg bg-slate-950/60 p-3">
                        <div className="flex items-center justify-between">
                          <p className="text-xs text-slate-400">
                            SHA-256 Certificate Fingerprint (Pinned)
                          </p>
                          <button
                            onClick={handleCopyFingerprint}
                            className="flex items-center gap-1 text-xs text-emerald-400 hover:text-emerald-300"
                          >
                            {copiedFp ? (
                              <>
                                <Check className="h-3.5 w-3.5" /> Copied
                              </>
                            ) : (
                              <>
                                <Copy className="h-3.5 w-3.5" /> Copy
                              </>
                            )}
                          </button>
                        </div>
                        <p className="mt-1.5 break-all font-mono text-xs leading-relaxed text-slate-300">
                          {identity.certFingerprint}
                        </p>
                      </div>
                    </div>
                  ) : (
                    <p className="text-sm text-slate-400">
                      Loading certificate identity...
                    </p>
                  )}
                </div>

                <div className="mt-4 flex items-center justify-between border-t border-slate-800 pt-4">
                  <p className="text-xs text-slate-500">
                    Stored in {identity?.configDir ?? "~/.config/my-phone"}
                  </p>
                  <button
                    onClick={handleResetIdentity}
                    className="flex items-center gap-1.5 rounded-lg border border-rose-500/30 bg-rose-500/10 px-3 py-1.5 text-xs font-medium text-rose-300 hover:bg-rose-500/20"
                  >
                    <RotateCcw className="h-3.5 w-3.5" />
                    Reset Identity
                  </button>
                </div>
              </div>
            </div>

            {/* Trusted Devices */}
            <section className="rounded-2xl border border-slate-800 bg-slate-900/60 p-6">
              <h3 className="mb-3 text-sm font-semibold text-slate-200">
                Trusted Paired Devices
              </h3>
              {trusted.length === 0 ? (
                <p className="text-sm text-slate-400">
                  No devices paired yet. Once your Android app completes QR
                  pairing, it will appear here with its pinned certificate.
                </p>
              ) : (
                <div className="divide-y divide-slate-800">
                  {trusted.map((d) => (
                    <div
                      key={d.deviceId}
                      className="flex items-center justify-between py-3"
                    >
                      <div>
                        <div className="flex items-center gap-2">
                          <p className="text-sm font-medium">{d.deviceName}</p>
                          <span
                            className={`rounded-full px-2 py-0.5 text-[10px] font-medium ${connectedIds.includes(d.deviceId)
                              ? "bg-emerald-500/15 text-emerald-300"
                              : "bg-slate-800 text-slate-400"
                              }`}
                          >
                            {connectedIds.includes(d.deviceId)
                              ? "Connected"
                              : "Offline"}
                          </span>
                        </div>
                        <p className="font-mono text-xs text-slate-400">
                          {d.deviceId} • {d.certFingerprint.slice(0, 23)}...
                        </p>
                      </div>
                      <button
                        onClick={() => handleRevoke(d.deviceId)}
                        className="flex items-center gap-1.5 rounded-lg border border-rose-500/30 bg-rose-500/10 px-3 py-1.5 text-xs font-medium text-rose-300 hover:bg-rose-500/20"
                      >
                        <Trash2 className="h-3.5 w-3.5" />
                        Unpair / Revoke
                      </button>
                    </div>
                  ))}
                </div>
              )}
            </section>
          </div>
        )}

        {tab === "sync" && (
          <div className="mx-auto max-w-4xl space-y-6">
            <header className="flex flex-wrap items-center justify-between gap-3">
              <div>
                <h2 className="text-xl font-semibold">Sync & Files</h2>
                <p className="text-sm text-slate-400">
                  Works even when your phone display is off — encrypted over mTLS.
                </p>
              </div>
              <div className="flex items-center gap-2">
                {battery && (
                  <span className="flex items-center gap-1.5 rounded-lg border border-slate-700 bg-slate-900 px-3 py-1.5 text-xs font-medium text-emerald-300">
                    <BatteryCharging className="h-3.5 w-3.5" />
                    {battery.level}%{battery.charging ? " • Charging" : ""}
                  </span>
                )}
                <button
                  onClick={handleToggleRing}
                  className={`flex items-center gap-1.5 rounded-lg px-3 py-1.5 text-xs font-medium transition ${ringing
                    ? "bg-rose-600 text-white hover:bg-rose-500"
                    : "border border-slate-700 bg-slate-800 text-slate-200 hover:bg-slate-700"
                    }`}
                >
                  <Volume2 className="h-3.5 w-3.5" />
                  {ringing ? "Stop Ringing" : "Ring My Phone"}
                </button>
              </div>
            </header>

            {syncNotice && (
              <div className="rounded-lg border border-emerald-500/30 bg-emerald-500/10 px-3 py-2 text-xs text-emerald-300">
                {syncNotice}
              </div>
            )}

            {/* Clipboard Sync */}
            <section className="rounded-2xl border border-slate-800 bg-slate-900/60 p-5">
              <h3 className="mb-3 text-sm font-semibold text-slate-200">
                Universal Clipboard
              </h3>
              <div className="flex gap-2">
                <input
                  value={clipboardDraft}
                  onChange={(e) => setClipboardDraft(e.target.value)}
                  placeholder="Type or paste text to send to your phone clipboard..."
                  className="flex-1 rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-sm text-slate-100 placeholder-slate-500 focus:border-emerald-500 focus:outline-none"
                />
                <button
                  onClick={handleSendClipboard}
                  className="flex items-center gap-1.5 rounded-lg bg-emerald-600 px-4 py-2 text-sm font-medium text-white hover:bg-emerald-500"
                >
                  <Send className="h-4 w-4" />
                  Send
                </button>
              </div>
              {lastPhoneClipboard && (
                <div className="mt-3 flex items-center justify-between rounded-lg bg-slate-950/70 px-3 py-2 text-xs">
                  <span className="truncate text-slate-300">
                    Latest from phone: <span className="font-mono text-emerald-300">{lastPhoneClipboard}</span>
                  </span>
                  <button
                    onClick={() => navigator.clipboard.writeText(lastPhoneClipboard)}
                    className="ml-3 shrink-0 text-emerald-400 hover:text-emerald-300"
                  >
                    Copy
                  </button>
                </div>
              )}
            </section>

            {/* Received Files */}
            <section className="rounded-2xl border border-slate-800 bg-slate-900/60 p-5">
              <div className="mb-3 flex items-center justify-between">
                <h3 className="text-sm font-semibold text-slate-200">
                  Received Files
                </h3>
                <button
                  onClick={handleOpenFolder}
                  className="flex items-center gap-1.5 rounded-lg border border-slate-700 bg-slate-800 px-3 py-1.5 text-xs font-medium text-slate-200 hover:bg-slate-700"
                >
                  <FolderOpen className="h-3.5 w-3.5" />
                  Open Folder
                </button>
              </div>
              {receivedFiles.length === 0 ? (
                <p className="text-sm text-slate-400">
                  Files sent from your phone over mTLS will appear here.
                </p>
              ) : (
                <div className="divide-y divide-slate-800">
                  {receivedFiles.map((f) => (
                    <div
                      key={f.path}
                      className="flex items-center justify-between py-2 text-sm"
                    >
                      <span className="truncate text-slate-200">{f.name}</span>
                      <span className="ml-4 shrink-0 text-xs text-slate-400">
                        {(f.sizeBytes / 1024).toFixed(1)} KB
                      </span>
                    </div>
                  ))}
                </div>
              )}
            </section>
          </div>
        )}

        {tab === "gallery" && (
          <div className="mx-auto max-w-5xl space-y-6">
            <header className="flex flex-wrap items-center justify-between gap-3">
              <div>
                <h2 className="text-xl font-semibold">Gallery</h2>
                <p className="text-sm text-slate-400">
                  Browse & download phone photos even when your phone display is off.
                </p>
              </div>
              <button
                onClick={() => requestGalleryPage(0)}
                disabled={galleryLoadingMore}
                className="flex items-center gap-1.5 rounded-lg bg-emerald-600 px-3.5 py-2 text-xs font-medium text-white hover:bg-emerald-500 disabled:opacity-60"
              >
                <RefreshCw className={`h-3.5 w-3.5 ${galleryLoadingMore ? "animate-spin" : ""}`} />
                {galleryLoadingMore
                  ? "Loading..."
                  : galleryItems.length > 0
                  ? "Refresh Gallery"
                  : "Load Gallery"}
              </button>
            </header>

            <section className="rounded-2xl border border-slate-800 bg-slate-900/60 p-5">
              {(() => {
                const gq = galleryQuery.trim().toLowerCase();
                const filteredGallery = gq
                  ? galleryItems.filter((item) =>
                      item.name.toLowerCase().includes(gq)
                    )
                  : galleryItems;
                return (
                  <>
                    <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
                      <h3 className="text-sm font-semibold text-slate-200">
                        Recent Photos ({filteredGallery.length}
                        {gq ? ` / ${galleryItems.length}` : ""})
                      </h3>
                      <div className="flex gap-2">
                        <input
                          value={galleryQuery}
                          onChange={(e) => setGalleryQuery(e.target.value)}
                          placeholder="Search by file name..."
                          className="w-56 rounded-lg border border-slate-700 bg-slate-950 px-3 py-1.5 text-xs text-slate-100 placeholder-slate-500 focus:border-emerald-500 focus:outline-none"
                        />
                        {galleryQuery && (
                          <button
                            type="button"
                            onClick={() => setGalleryQuery("")}
                            className="rounded-lg border border-slate-700 bg-slate-800 px-2.5 py-1.5 text-xs text-slate-300 hover:bg-slate-700"
                          >
                            Clear
                          </button>
                        )}
                      </div>
                    </div>
                    {galleryItems.length === 0 ? (
                      <p className="text-sm text-slate-400">
                        Click "Load Gallery" while your phone is connected.
                      </p>
                    ) : filteredGallery.length === 0 ? (
                      <p className="text-sm text-slate-400">
                        No photos matching "{galleryQuery}".
                      </p>
                    ) : (
                      <div className="grid grid-cols-2 gap-4 sm:grid-cols-3 lg:grid-cols-4">
                        {filteredGallery.map((item) => (
                          <button
                            key={item.id}
                            type="button"
                            onClick={() => {
                              setPreviewItem(item);
                              setPreviewFullUrl(null);
                              setPreviewSavedPath(null);
                              setPreviewCopied(false);
                              sendEvent("gallery.full", { id: item.id });
                            }}
                            className="group overflow-hidden rounded-xl border border-slate-800 bg-slate-950/70 text-left transition hover:border-emerald-500/60"
                          >
                            {item.thumb ? (
                              <img
                                src={item.thumb}
                                alt={item.name}
                                className="h-44 w-full object-cover transition duration-200 group-hover:scale-105"
                              />
                            ) : (
                              <div className="flex h-44 w-full items-center justify-center bg-slate-900 text-xs text-slate-500">
                                No preview
                              </div>
                            )}
                            <div className="p-2.5 text-xs">
                              <p className="truncate font-medium text-slate-100">
                                {item.name}
                              </p>
                              <p className="mt-0.5 text-slate-400">
                                {(item.sizeBytes / 1024).toFixed(0)} KB •{" "}
                                {item.mimeType}
                              </p>
                            </div>
                          </button>
                        ))}
                      </div>
                    )}
                    {galleryHasMore && !gq && (
                      <div className="mt-5 flex justify-center">
                        <button
                          type="button"
                          disabled={galleryLoadingMore}
                          onClick={() => requestGalleryPage(galleryItems.length)}
                          className="rounded-lg border border-slate-700 bg-slate-800 px-4 py-2 text-xs font-medium text-slate-200 hover:bg-slate-700 disabled:opacity-60"
                        >
                          {galleryLoadingMore ? "Loading next 100 photos..." : "Load More Photos"}
                        </button>
                      </div>
                    )}
                  </>
                );
              })()}
            </section>
          </div>
        )}

        {tab === "calls" && (
          <div className="mx-auto max-w-4xl space-y-6">
            <header className="flex flex-wrap items-center justify-between gap-3">
              <div>
                <h2 className="text-xl font-semibold">Calls & Contacts</h2>
                <p className="text-sm text-slate-400">
                  View call history, search contacts, and dial directly from your PC.
                </p>
              </div>
              <div className="flex gap-2">
                <button
                  onClick={handleLoadCalls}
                  disabled={callsLoading}
                  className="flex items-center gap-1.5 rounded-lg border border-slate-700 bg-slate-800 px-3 py-1.5 text-xs font-medium text-slate-200 hover:bg-slate-700 disabled:opacity-60"
                >
                  <RefreshCw className={`h-3.5 w-3.5 ${callsLoading ? "animate-spin" : ""}`} />
                  {callsLoading ? "Loading Calls..." : "Load Calls"}
                </button>
                <button
                  onClick={handleLoadContacts}
                  disabled={contactsLoading}
                  className="flex items-center gap-1.5 rounded-lg bg-emerald-600 px-3 py-1.5 text-xs font-medium text-white hover:bg-emerald-500 disabled:opacity-60"
                >
                  <RefreshCw className={`h-3.5 w-3.5 ${contactsLoading ? "animate-spin" : ""}`} />
                  {contactsLoading ? "Loading Contacts..." : "Load Contacts"}
                </button>
              </div>
            </header>

            <section className="rounded-2xl border border-slate-800 bg-slate-900/60 p-5">
              <h3 className="mb-3 flex items-center gap-2 text-sm font-semibold text-slate-200">
                <Phone className="h-4 w-4 text-emerald-400" />
                Recent Call History ({calls.length})
              </h3>
              {calls.length === 0 ? (
                <p className="text-sm text-slate-400">
                  Click "Load Calls" while your phone is connected.
                </p>
              ) : (
                <div className="max-h-80 divide-y divide-slate-800 overflow-y-auto pr-2">
                  {calls.map((c, idx) => (
                    <div
                      key={`${c.number}-${c.date}-${idx}`}
                      className="flex items-center justify-between py-2.5 text-sm"
                    >
                      <div>
                        <p className="font-medium text-slate-100">
                          {c.name || c.number}
                        </p>
                        <p className="text-xs text-slate-400">
                          {c.type} • {c.durationSec}s • {c.number}
                        </p>
                      </div>
                      <button
                        onClick={() =>
                          sendEvent("calls.dial", { number: c.number })
                        }
                        className="rounded-lg border border-emerald-500/30 bg-emerald-500/10 px-3 py-1 text-xs font-medium text-emerald-300 hover:bg-emerald-500/20"
                      >
                        Dial
                      </button>
                    </div>
                  ))}
                </div>
              )}
            </section>

            <section className="rounded-2xl border border-slate-800 bg-slate-900/60 p-5">
              {(() => {
                const q = contactQuery.trim().toLowerCase();
                const filteredContacts = q
                  ? contacts.filter(
                    (ct) =>
                      ct.name.toLowerCase().includes(q) ||
                      ct.number.replace(/[\s-]/g, "").includes(q.replace(/[\s-]/g, ""))
                  )
                  : contacts;
                return (
                  <>
                    <div className="mb-3 flex items-center justify-between gap-2">
                      <h3 className="text-sm font-semibold text-slate-200">
                        Contacts ({filteredContacts.length}
                        {q ? ` / ${contacts.length}` : ""})
                      </h3>
                      <div className="flex gap-2">
                        <input
                          value={contactQuery}
                          onChange={(e) => setContactQuery(e.target.value)}
                          placeholder="Search name or number..."
                          className="w-56 rounded-lg border border-slate-700 bg-slate-950 px-3 py-1.5 text-xs text-slate-100 placeholder-slate-500 focus:border-emerald-500 focus:outline-none"
                        />
                        {contactQuery && (
                          <button
                            onClick={() => setContactQuery("")}
                            className="rounded-lg border border-slate-700 bg-slate-800 px-2.5 py-1.5 text-xs text-slate-300 hover:bg-slate-700"
                          >
                            Clear
                          </button>
                        )}
                      </div>
                    </div>
                    {contacts.length === 0 ? (
                      <p className="text-sm text-slate-400">
                        Click "Load Contacts" while your phone is connected.
                      </p>
                    ) : filteredContacts.length === 0 ? (
                      <p className="text-sm text-slate-400">
                        No matching contacts for "{contactQuery}".
                      </p>
                    ) : (
                      <div className="max-h-96 divide-y divide-slate-800 overflow-y-auto pr-2">
                        {filteredContacts.map((ct, idx) => (
                          <div
                            key={`${ct.number}-${idx}`}
                            className="flex items-center justify-between py-2 text-sm"
                          >
                            <div>
                              <p className="font-medium text-slate-100">
                                {ct.name}
                              </p>
                              <p className="text-xs text-slate-400">
                                {ct.number}
                              </p>
                            </div>
                            <button
                              onClick={() =>
                                sendEvent("calls.dial", { number: ct.number })
                              }
                              className="rounded-lg border border-emerald-500/30 bg-emerald-500/10 px-3 py-1 text-xs font-medium text-emerald-300 hover:bg-emerald-500/20"
                            >
                              Call
                            </button>
                          </div>
                        ))}
                      </div>
                    )}
                  </>
                );
              })()}
            </section>
          </div>
        )}

        {tab === "screen" && (
          <div className="mx-auto max-w-4xl space-y-6">
            <header className="flex flex-wrap items-center justify-between gap-3">
              <div>
                <h2 className="text-xl font-semibold">Hybrid Screen Control</h2>
                <p className="text-sm text-slate-400">
                  Pro Mode (Wireless ADB + scrcpy): 60 FPS, turn phone screen
                  off, and audio forwarding.
                </p>
              </div>
              <div className="flex gap-2">
                <button
                  onClick={handleLockAndDisconnect}
                  className="flex items-center gap-1.5 rounded-lg border border-amber-500/30 bg-amber-500/10 px-3 py-1.5 text-xs font-medium text-amber-300 hover:bg-amber-500/20"
                >
                  <Lock className="h-3.5 w-3.5" />
                  Lock PC & Stop
                </button>
                {screenRunning ? (
                  <button
                    onClick={handleStopScreen}
                    className="flex items-center gap-1.5 rounded-lg bg-rose-600 px-3.5 py-1.5 text-xs font-medium text-white hover:bg-rose-500"
                  >
                    <Square className="h-3.5 w-3.5" />
                    Stop Screen
                  </button>
                ) : (
                  <button
                    onClick={() => handleLaunchScreen(adbDevices[0])}
                    className="flex items-center gap-1.5 rounded-lg bg-emerald-600 px-3.5 py-1.5 text-xs font-medium text-white hover:bg-emerald-500"
                  >
                    <Play className="h-3.5 w-3.5" />
                    Open Screen
                  </button>
                )}
              </div>
            </header>

            {screenNotice && (
              <div className="rounded-lg border border-emerald-500/30 bg-emerald-500/10 px-3 py-2 text-xs text-emerald-300">
                {screenNotice}
              </div>
            )}

            <div className="grid gap-6 md:grid-cols-2">
              <section className="space-y-3 rounded-2xl border border-slate-800 bg-slate-900/60 p-5">
                <h3 className="text-sm font-semibold text-slate-200">
                  1. Wireless ADB Pair (One-Time)
                </h3>
                <p className="text-xs text-slate-400">
                  On Android Developer Options → Wireless Debugging → Pair with
                  pairing code.
                </p>
                <input
                  value={adbPairTarget}
                  onChange={(e) => setAdbPairTarget(e.target.value)}
                  placeholder="IP:Port (e.g. 192.168.0.105:37123)"
                  className="w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-sm"
                />
                <input
                  value={adbPairCode}
                  onChange={(e) => setAdbPairCode(e.target.value)}
                  placeholder="6-digit pairing code"
                  className="w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-sm font-mono"
                />
                <button
                  onClick={handleAdbPair}
                  className="w-full rounded-lg bg-emerald-600 py-2 text-sm font-medium text-white hover:bg-emerald-500"
                >
                  Pair Wireless ADB
                </button>
              </section>

              <section className="space-y-3 rounded-2xl border border-slate-800 bg-slate-900/60 p-5">
                <h3 className="text-sm font-semibold text-slate-200">
                  2. Connect & Launch
                </h3>
                <input
                  value={adbConnectTarget}
                  onChange={(e) => setAdbConnectTarget(e.target.value)}
                  placeholder="IP:Port (e.g. 192.168.0.105:41234)"
                  className="w-full rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-sm"
                />
                <div className="flex gap-2">
                  <button
                    onClick={handleAdbConnect}
                    className="flex-1 rounded-lg bg-slate-800 py-2 text-sm font-medium text-slate-200 hover:bg-slate-700"
                  >
                    Connect
                  </button>
                  <button
                    onClick={refreshAdbDevices}
                    disabled={adbRefreshing}
                    className="flex items-center gap-1.5 rounded-lg border border-slate-700 px-3 py-2 text-sm text-slate-300 hover:bg-slate-800 disabled:opacity-60"
                  >
                    <RefreshCw className={`h-3.5 w-3.5 ${adbRefreshing ? "animate-spin" : ""}`} />
                    {adbRefreshing ? "Checking..." : "Refresh"}
                  </button>
                </div>

                <div className="pt-2">
                  <p className="mb-1.5 text-xs text-slate-400">
                    Connected ADB Devices ({adbDevices.length})
                  </p>
                  {adbDevices.length === 0 ? (
                    <p className="text-xs text-slate-500">
                      None connected yet. Standard No-ADB fallback remains
                      available via Android app.
                    </p>
                  ) : (
                    <div className="space-y-1.5">
                      {adbDevices.map((serial) => (
                        <div
                          key={serial}
                          className="flex items-center justify-between rounded-lg bg-slate-950/70 px-3 py-2 text-xs"
                        >
                          <span className="font-mono text-emerald-300">
                            {serial}
                          </span>
                          <button
                            onClick={() => handleLaunchScreen(serial)}
                            className="text-emerald-400 hover:text-emerald-300"
                          >
                            Launch
                          </button>
                        </div>
                      ))}
                    </div>
                  )}
                </div>
              </section>
            </div>

            {pcStatus && (
              <section className="rounded-2xl border border-slate-800 bg-slate-900/60 p-5">
                <h3 className="mb-2 text-sm font-semibold text-slate-200">
                  PC Live Status (Shared with Phone Remote)
                </h3>
                <div className="grid grid-cols-3 gap-3 text-xs">
                  <div className="rounded-lg bg-slate-950/60 p-3">
                    <p className="text-slate-400">RAM Used</p>
                    <p className="mt-1 font-mono text-sm text-slate-100">
                      {pcStatus.ramUsedMb} / {pcStatus.ramTotalMb} MB
                    </p>
                  </div>
                  <div className="rounded-lg bg-slate-950/60 p-3">
                    <p className="text-slate-400">Load Avg (1m)</p>
                    <p className="mt-1 font-mono text-sm text-slate-100">
                      {pcStatus.loadAvg1m}
                    </p>
                  </div>
                  <div className="rounded-lg bg-slate-950/60 p-3">
                    <p className="text-slate-400">Uptime</p>
                    <p className="mt-1 font-mono text-sm text-slate-100">
                      {pcStatus.uptimeMins} mins
                    </p>
                  </div>
                </div>
              </section>
            )}
          </div>
        )}

        {tab === "settings" && settings && (
          <div className="mx-auto max-w-3xl space-y-6">
            <header className="flex items-center justify-between">
              <div>
                <h2 className="text-xl font-semibold">Settings</h2>
                <p className="text-sm text-slate-400">
                  Saved automatically to ~/.config/my-phone/settings.json
                </p>
              </div>
              <span className="text-xs text-emerald-400">
                {savingSettings
                  ? "Saving..."
                  : savedNotice
                    ? "Saved ✓"
                    : ""}
              </span>
            </header>

            <SettingsGroup title="Connection & Security">
              <ToggleRow
                label="Trusted Wi-Fi Only"
                desc="Auto-connect only on approved home/office networks"
                checked={settings.trustedWifiOnly}
                onChange={(v) =>
                  handleSaveSettings({ ...settings, trustedWifiOnly: v })
                }
              />
              <ToggleRow
                label="Auto-Disconnect on PC Lock"
                desc="Immediately stop screen mirror & sensitive sync when Ubuntu/Mint locks"
                checked={settings.autoDisconnectOnPcLock}
                onChange={(v) =>
                  handleSaveSettings({ ...settings, autoDisconnectOnPcLock: v })
                }
              />
              <ToggleRow
                label="Biometric Approval"
                desc="Require fingerprint on phone for delete, shutdown, or remote screen start"
                checked={settings.biometricApproval}
                onChange={(v) =>
                  handleSaveSettings({ ...settings, biometricApproval: v })
                }
              />
              <div className="py-2.5">
                <ToggleRow
                  label="Allow Phone to Control PC"
                  desc="Enable power, media, volume, and touchpad from your phone"
                  checked={settings.allowPhoneToControlPc}
                  onChange={(v) =>
                    handleSaveSettings({ ...settings, allowPhoneToControlPc: v })
                  }
                />
                {settings.allowPhoneToControlPc && (
                  <div className="mt-2 rounded-xl bg-slate-950/60 p-3 text-xs">
                    <div className="flex items-center justify-between gap-2">
                      <span className="font-medium text-slate-300">
                        Ubuntu Wayland Touchpad (One-time permission):
                      </span>
                      <div className="flex shrink-0 items-center gap-1.5">
                        <button
                          type="button"
                          onClick={() => setShowWaylandInfo((v) => !v)}
                          title="What does this command do?"
                          className="flex items-center gap-1 rounded border border-slate-700 bg-slate-800 px-2 py-0.5 text-[11px] text-slate-300 hover:bg-slate-700"
                        >
                          <Info className="h-3 w-3" />
                          {showWaylandInfo ? "Hide Info" : "Info"}
                        </button>
                        <button
                          type="button"
                          onClick={() => {
                            const cmd = `sudo usermod -aG input "$USER" && echo 'KERNEL=="uinput", GROUP="input", MODE="0660"' | sudo tee /etc/udev/rules.d/80-uinput.rules && sudo udevadm control --reload-rules && sudo udevadm trigger`;
                            navigator.clipboard.writeText(cmd);
                            setCopiedWaylandCmd(true);
                            setTimeout(() => setCopiedWaylandCmd(false), 1800);
                          }}
                          className="rounded border border-slate-700 bg-slate-800 px-2 py-0.5 text-[11px] text-emerald-300 hover:bg-slate-700"
                        >
                          {copiedWaylandCmd ? "Copied ✓" : "Copy Command"}
                        </button>
                      </div>
                    </div>
                    <p className="mt-1 text-[11px] text-slate-400">
                      Run once, re-login, then start <code className="text-slate-300">ydotoold &amp;</code> (X11/Mint works without this).
                    </p>
                    {showWaylandInfo && (
                      <ul className="mt-2.5 space-y-1.5 border-t border-slate-800 pt-2.5 text-[11px] text-slate-300">
                        <li>
                          <code className="text-emerald-300">usermod -aG input "$USER"</code> — Adds your user to the <code>input</code> group so <code>ydotool</code> can move the cursor without root.
                        </li>
                        <li>
                          <code className="text-emerald-300">echo ... | tee .../80-uinput.rules</code> — Grants the <code>input</code> group access (<code>0660</code>) to <code>/dev/uinput</code>.
                        </li>
                        <li>
                          <code className="text-emerald-300">udevadm control --reload-rules</code> — Reloads Linux device permission rules.
                        </li>
                        <li>
                          <code className="text-emerald-300">udevadm trigger</code> — Applies the new rule immediately without a full reboot (only re-login is needed for group membership).
                        </li>
                        <li className="flex items-center justify-between gap-2 pt-1 text-slate-400">
                          <span>
                            Want to remove this permission later?
                          </span>
                          <button
                            type="button"
                            onClick={() => {
                              const revert = `sudo gpasswd -d "$USER" input && sudo rm -f /etc/udev/rules.d/80-uinput.rules && sudo udevadm control --reload-rules && sudo udevadm trigger`;
                              navigator.clipboard.writeText(revert);
                              setCopiedWaylandCmd(true);
                              setTimeout(() => setCopiedWaylandCmd(false), 1800);
                            }}
                            className="shrink-0 rounded border border-rose-500/30 bg-rose-500/10 px-2 py-0.5 text-[11px] text-rose-300 hover:bg-rose-500/20"
                          >
                            Copy Revert Command
                          </button>
                        </li>
                      </ul>
                    )}
                  </div>
                )}
              </div>
              <div className="py-2.5">
                <ToggleRow
                  label="Auto-Expire Inactive Devices"
                  desc="Automatically unpair devices that haven't connected for the selected period"
                  checked={settings.autoExpireInactiveDevices}
                  onChange={(v) =>
                    handleSaveSettings({
                      ...settings,
                      autoExpireInactiveDevices: v,
                    })
                  }
                />
                {settings.autoExpireInactiveDevices && (
                  <div className="mt-2 flex flex-wrap items-center gap-2 rounded-xl bg-slate-950/60 p-3">
                    {[7, 14, 30, 60, 90].map((days) => {
                      const active = settings.autoExpireDays === days;
                      return (
                        <button
                          key={days}
                          type="button"
                          onClick={() =>
                            handleSaveSettings({
                              ...settings,
                              autoExpireDays: days,
                            })
                          }
                          className={`rounded-full px-3 py-1 text-xs font-medium transition ${active
                            ? "bg-emerald-600 text-white"
                            : "border border-slate-700 bg-slate-900 text-slate-300 hover:bg-slate-800"
                            }`}
                        >
                          {days} days
                        </button>
                      );
                    })}
                    <div className="ml-auto flex items-center gap-1.5">
                      <span className="text-xs text-slate-400">Custom:</span>
                      <input
                        type="number"
                        min={1}
                        max={365}
                        value={settings.autoExpireDays}
                        onChange={(e) => {
                          const val = Math.max(
                            1,
                            Math.min(365, Number(e.target.value) || 1)
                          );
                          handleSaveSettings({
                            ...settings,
                            autoExpireDays: val,
                          });
                        }}
                        className="w-16 rounded-lg border border-slate-700 bg-slate-900 px-2 py-1 text-center text-xs text-slate-100 focus:border-emerald-500 focus:outline-none"
                      />
                      <span className="text-xs text-slate-400">days</span>
                    </div>
                  </div>
                )}
              </div>
            </SettingsGroup>

            <SettingsGroup title="Sensitive App Blocklist">
              <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
                <p className="text-xs text-slate-400">
                  Type an app name to search{" "}
                  {phoneApps.length > 0
                    ? `${phoneApps.length} installed phone apps`
                    : "known apps (or load all from your phone)"}.
                </p>
                <button
                  type="button"
                  onClick={handleLoadPhoneApps}
                  disabled={appsLoading}
                  className="flex items-center gap-1.5 rounded-lg border border-emerald-500/30 bg-emerald-500/10 px-2.5 py-1 text-xs font-medium text-emerald-300 hover:bg-emerald-500/20 disabled:opacity-60"
                >
                  <RefreshCw className={`h-3 w-3 ${appsLoading ? "animate-spin" : ""}`} />
                  {appsLoading
                    ? "Loading Apps..."
                    : phoneApps.length > 0
                    ? "Refresh Phone Apps"
                    : "Load Phone Apps"}
                </button>
              </div>
              <div className="mb-2 flex gap-2">
                <input
                  value={newBlockedPkg}
                  onChange={(e) => setNewBlockedPkg(e.target.value)}
                  onKeyDown={(e) => {
                    if (e.key === "Enter") addBlockedPackage();
                  }}
                  placeholder="Search app name (e.g. Rocket, WhatsApp)..."
                  className="flex-1 rounded-lg border border-slate-700 bg-slate-950 px-3 py-2 text-sm text-slate-100 placeholder-slate-500 focus:border-emerald-500 focus:outline-none"
                />
                <button
                  onClick={() => addBlockedPackage()}
                  className="rounded-lg bg-emerald-600 px-4 py-2 text-sm font-medium text-white hover:bg-emerald-500"
                >
                  Add
                </button>
              </div>
              {(() => {
                const q = newBlockedPkg.trim().toLowerCase();
                const merged = [...phoneApps, ...KNOWN_APPS].filter(
                  (item, idx, arr) =>
                    arr.findIndex((x) => x.pkg === item.pkg) === idx
                );
                const suggestions = merged
                  .filter(
                    (a) =>
                      !settings.sensitiveAppBlocklist.includes(a.pkg) &&
                      (!q ||
                        a.name.toLowerCase().includes(q) ||
                        a.pkg.toLowerCase().includes(q))
                  )
                  .slice(0, q ? 12 : 6);
                if (suggestions.length === 0) return null;
                return (
                  <div className="mb-3 flex flex-wrap gap-1.5">
                    {suggestions.map((s) => (
                      <button
                        key={s.pkg}
                        type="button"
                        onClick={() => addBlockedPackage(s.pkg)}
                        className="rounded-full border border-emerald-500/30 bg-emerald-500/10 px-2.5 py-0.5 text-xs text-emerald-300 hover:bg-emerald-500/20"
                      >
                        + {s.name}
                      </button>
                    ))}
                  </div>
                );
              })()}
              <div className="flex flex-wrap gap-2">
                {settings.sensitiveAppBlocklist.map((pkg) => {
                  const display =
                    phoneApps.find((a) => a.pkg === pkg)?.name ?? appLabel(pkg);
                  return (
                    <span
                      key={pkg}
                      title={pkg}
                      className="flex items-center gap-1.5 rounded-full border border-slate-700 bg-slate-800 px-3 py-1 text-xs font-medium text-slate-200"
                    >
                      {display}
                      <button
                        onClick={() => removeBlockedPackage(pkg)}
                        className="text-slate-400 hover:text-rose-400"
                        title="Remove"
                      >
                        ×
                      </button>
                    </span>
                  );
                })}
              </div>
            </SettingsGroup>

            <SettingsGroup title="Sync & Screen Mirroring">
              <div className="flex items-center justify-between py-2">
                <div>
                  <p className="text-sm font-medium">Clipboard Sync Mode</p>
                  <p className="text-xs text-slate-400">
                    OTP auto-clear after {settings.otpAutoClearSec}s
                  </p>
                </div>
                <select
                  value={settings.clipboardMode}
                  onChange={(e) =>
                    handleSaveSettings({
                      ...settings,
                      clipboardMode: e.target
                        .value as AppSettings["clipboardMode"],
                    })
                  }
                  className="rounded-lg border border-slate-700 bg-slate-950 px-3 py-1.5 text-sm"
                >
                  <option value="two_way">Two-way</option>
                  <option value="phone_to_pc">Phone → PC</option>
                  <option value="pc_to_phone">PC → Phone</option>
                  <option value="off">Off</option>
                </select>
              </div>

              <div className="flex items-center justify-between py-2">
                <div>
                  <p className="text-sm font-medium">Screen Control Mode</p>
                  <p className="text-xs text-slate-400">
                    Auto uses scrcpy when Wireless ADB is on
                  </p>
                </div>
                <select
                  value={settings.screenMode}
                  onChange={(e) =>
                    handleSaveSettings({
                      ...settings,
                      screenMode: e.target.value as AppSettings["screenMode"],
                    })
                  }
                  className="rounded-lg border border-slate-700 bg-slate-950 px-3 py-1.5 text-sm"
                >
                  <option value="auto">Auto (Hybrid)</option>
                  <option value="scrcpy">Fast (scrcpy)</option>
                  <option value="standard">Standard (No-ADB)</option>
                </select>
              </div>

              <div className="flex items-center justify-between gap-4 py-2.5">
                <div className="min-w-0 flex-1">
                  <p className="text-sm font-medium text-slate-100">
                    Default Download Folder
                  </p>
                  <p className="truncate font-mono text-xs text-slate-400">
                    {settings.downloadFolder}
                  </p>
                </div>
                <button
                  type="button"
                  onClick={handleChooseDownloadFolder}
                  className="shrink-0 rounded-lg border border-slate-700 bg-slate-800 px-3 py-1.5 text-xs font-medium text-slate-200 hover:bg-slate-700"
                >
                  Browse...
                </button>
              </div>

              <ToggleRow
                label="Ask where to save each file"
                desc="Open Save As dialog when downloading photos (off = save directly to default folder)"
                checked={settings.askWhereToSave}
                onChange={(v) =>
                  handleSaveSettings({ ...settings, askWhereToSave: v })
                }
              />

              <ToggleRow
                label="Turn Phone Screen Off (scrcpy)"
                desc="Saves battery and keeps phone display black during PC control"
                checked={settings.turnPhoneScreenOff}
                onChange={(v) =>
                  handleSaveSettings({ ...settings, turnPhoneScreenOff: v })
                }
              />
              <ToggleRow
                label="Forward Phone Audio to PC"
                desc="Play phone media & voice notes through your Linux speakers/headset"
                checked={settings.audioForward}
                onChange={(v) =>
                  handleSaveSettings({ ...settings, audioForward: v })
                }
              />
              <ToggleRow
                label="Minimize to System Tray"
                desc="Keep My-Phone running in the background when you close the window"
                checked={settings.minimizeToTray}
                onChange={(v) =>
                  handleSaveSettings({ ...settings, minimizeToTray: v })
                }
              />
              <ToggleRow
                label="Do Not Disturb"
                desc="Mute desktop popup notifications during meetings or focus time"
                checked={settings.doNotDisturb}
                onChange={(v) =>
                  handleSaveSettings({ ...settings, doNotDisturb: v })
                }
              />
            </SettingsGroup>
          </div>
        )}
      </main>

      {previewItem && (
        <div
          className="fixed inset-0 z-50 flex items-center justify-center bg-slate-950/90 p-6"
          onClick={() => {
            setPreviewItem(null);
            setPreviewFullUrl(null);
            setPreviewSavedPath(null);
          }}
        >
          <div
            className="max-h-full max-w-4xl space-y-3 rounded-2xl border border-slate-800 bg-slate-900 p-4"
            onClick={(e) => e.stopPropagation()}
          >
            <div className="flex items-center justify-between gap-4">
              <p className="truncate text-sm font-medium text-slate-100">
                {previewItem.name}
              </p>
              <div className="flex shrink-0 gap-2">
                <button
                  type="button"
                  onClick={handleCopyPreviewImage}
                  className="rounded-lg border border-slate-700 bg-slate-800 px-3 py-1 text-xs font-medium text-slate-200 hover:bg-slate-700"
                >
                  {previewCopied ? "Copied ✓" : "Copy"}
                </button>
                <button
                  type="button"
                  onClick={handleDownloadPreview}
                  className="rounded-lg bg-emerald-600 px-3 py-1 text-xs font-medium text-white hover:bg-emerald-500"
                >
                  {previewSavedPath ? "Saved ✓" : "Download"}
                </button>
                <button
                  onClick={() => {
                    setPreviewItem(null);
                    setPreviewFullUrl(null);
                    setPreviewSavedPath(null);
                  }}
                  className="rounded-lg border border-slate-700 bg-slate-800 px-3 py-1 text-xs text-slate-200 hover:bg-slate-700"
                >
                  Close
                </button>
              </div>
            </div>
            <img
              src={previewFullUrl ?? previewItem.thumb}
              alt={previewItem.name}
              className="max-h-[75vh] w-auto rounded-lg object-contain"
            />
            {previewSavedPath ? (
              <p className="text-center text-xs text-emerald-300">
                Saved to {previewSavedPath}
              </p>
            ) : !previewFullUrl ? (
              <p className="text-center text-xs text-slate-400">
                Loading full resolution from phone over mTLS...
              </p>
            ) : null}
          </div>
        </div>
      )}
    </div>
  );
}

function SettingsGroup({
  title,
  children,
}: {
  title: string;
  children: React.ReactNode;
}) {
  return (
    <section className="space-y-3 rounded-2xl border border-slate-800 bg-slate-900/60 p-5">
      <h3 className="text-sm font-semibold text-slate-200">{title}</h3>
      <div className="divide-y divide-slate-800/80">{children}</div>
    </section>
  );
}

function ToggleRow({
  label,
  desc,
  checked,
  onChange,
}: {
  label: string;
  desc: string;
  checked: boolean;
  onChange: (value: boolean) => void;
}) {
  return (
    <div className="flex items-center justify-between gap-4 py-2.5">
      <div>
        <p className="text-sm font-medium text-slate-100">{label}</p>
        <p className="text-xs text-slate-400">{desc}</p>
      </div>
      <button
        type="button"
        role="switch"
        aria-checked={checked}
        onClick={() => onChange(!checked)}
        className={`relative h-6 w-11 shrink-0 rounded-full transition ${checked ? "bg-emerald-500" : "bg-slate-700"
          }`}
      >
        <span
          className={`absolute top-0.5 h-5 w-5 rounded-full bg-white transition ${checked ? "left-5.5" : "left-0.5"
            }`}
        />
      </button>
    </div>
  );
}
