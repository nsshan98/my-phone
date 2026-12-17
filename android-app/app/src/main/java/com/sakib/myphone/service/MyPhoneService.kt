package com.sakib.myphone.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.sakib.myphone.data.PhoneDataProvider
import com.sakib.myphone.network.PairingClient
import com.sakib.myphone.security.IdentityManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.UUID

class MyPhoneService : Service() {

    private var webSocket: WebSocket? = null
    private var ringPlayer: MediaPlayer? = null
    private var previousAlarmVolume: Int? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var isStopping = false
    @Volatile
    private var reconnectPending = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_DISCONNECT) {
            stopSelf()
            return START_NOT_STICKY
        }

        val identity = IdentityManager(this)
        val pc = identity.getTrustedPc() ?: run {
            stopSelf()
            return START_NOT_STICKY
        }

        val notif = buildPersistentNotification(pc.deviceName)
        val started = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIF_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIF_ID, notif)
            }
        }
        if (started.isFailure) {
            stopSelf()
            return START_NOT_STICKY
        }

        acquireWifiLock()
        connectWebSocket(identity, pc.host, pc.port, pc.certFingerprint)
        return START_STICKY
    }

    private fun acquireWifiLock() {
        runCatching {
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    @Suppress("DEPRECATION")
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm.createWifiLock(mode, "MyPhone:SyncLock").apply {
                    setReferenceCounted(false)
                }
            }
            if (wifiLock?.isHeld == false) {
                wifiLock?.acquire()
            }
        }
    }

    private fun connectWebSocket(
        identity: IdentityManager,
        host: String,
        port: Int,
        expectedFingerprint: String
    ) {
        val client = runCatching {
            PairingClient(identity).buildPinnedClient(expectedFingerprint)
        }.getOrNull() ?: return

        val request = Request.Builder().url("wss://$host:$port/ws/v1").build()
        _connectionState.value = "connecting"

        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                _connectionState.value = "connected"
                sendBatteryStatus()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleIncomingMessage(text)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                _connectionState.value = "offline"
                mainHandler.post { stopRing() }
                scheduleReconnect()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                _connectionState.value = "offline"
                mainHandler.post { stopRing() }
                scheduleReconnect()
            }
        })
    }

    private fun scheduleReconnect() {
        if (isStopping || reconnectPending) return
        reconnectPending = true
        Thread {
            runCatching { Thread.sleep(3000L) }
            reconnectPending = false
            if (isStopping) return@Thread
            val identity = IdentityManager(this)
            val pc = identity.getTrustedPc() ?: return@Thread
            connectWebSocket(identity, pc.host, pc.port, pc.certFingerprint)
        }.start()
    }

    private fun handleIncomingMessage(raw: String) {
        val env = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val type = env.optString("type")
        val payload = env.optJSONObject("payload") ?: JSONObject()

        when (type) {
            "system.ring" -> {
                mainHandler.post {
                    if (payload.optString("action") == "start") startRing() else stopRing()
                }
            }
            "clipboard.set" -> {
                val text = payload.optString("text")
                if (text.isNotEmpty()) {
                    mainHandler.post {
                        runCatching {
                            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("My-Phone", text))
                        }
                    }
                }
            }
            "system.unpair" -> {
                IdentityManager(this).unpairPc()
                stopSelf()
            }
            "gallery.request" -> {
                val offset = payload.optInt("offset", 0).coerceAtLeast(0)
                val limit = payload.optInt("limit", 100).coerceIn(1, 100)
                Thread {
                    val (items, hasMore) = PhoneDataProvider(this).listRecentMedia(limit = limit, offset = offset)
                    sendEvent(
                        "gallery.list",
                        JSONObject().apply {
                            put("items", items)
                            put("offset", offset)
                            put("hasMore", hasMore)
                        }
                    )
                }.start()
            }
            "gallery.full" -> {
                val id = payload.optLong("id", -1L)
                if (id > 0L) {
                    Thread {
                        val dataUrl = PhoneDataProvider(this).getFullImageDataUrl(id)
                        if (dataUrl != null) {
                            sendEvent(
                                "gallery.full.response",
                                JSONObject().apply {
                                    put("id", id)
                                    put("dataUrl", dataUrl)
                                }
                            )
                        }
                    }.start()
                }
            }
            "calls.request" -> {
                val items = PhoneDataProvider(this).listRecentCalls(limit = 60)
                sendEvent("calls.list", JSONObject().apply { put("items", items) })
            }
            "contacts.request" -> {
                val query = payload.optString("q", "")
                val items = PhoneDataProvider(this).listContacts(query = query, limit = 1000)
                sendEvent("contacts.list", JSONObject().apply { put("items", items) })
            }
            "apps.request" -> {
                Thread {
                    val items = PhoneDataProvider(this).listInstalledApps()
                    sendEvent("apps.list", JSONObject().apply { put("items", items) })
                }.start()
            }
            "calls.dial" -> {
                val number = payload.optString("number", "")
                if (number.isNotBlank()) {
                    runCatching {
                        val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$number")).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        startActivity(dialIntent)
                    }
                }
            }
        }
    }

    fun sendEvent(type: String, payload: JSONObject) {
        val envelope = JSONObject().apply {
            put("v", 1)
            put("id", UUID.randomUUID().toString())
            put("type", type)
            put("ts", System.currentTimeMillis())
            put("payload", payload)
        }
        webSocket?.send(envelope.toString())
    }

    private fun sendBatteryStatus() {
        runCatching {
            val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val pct = if (level >= 0 && scale > 0) (level * 100) / scale else 0
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL

            sendEvent(
                "system.battery",
                JSONObject().apply {
                    put("level", pct)
                    put("charging", charging)
                }
            )
        }
    }

    private fun startRing() {
        runCatching {
            if (ringPlayer?.isPlaying == true) return
            stopRing()

            val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val curVol = audioManager.getStreamVolume(AudioManager.STREAM_ALARM)
            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            if (curVol < maxVol) {
                previousAlarmVolume = curVol
                runCatching {
                    audioManager.setStreamVolume(AudioManager.STREAM_ALARM, maxVol, 0)
                }
            }

            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                ?: return

            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(this@MyPhoneService, uri)
                setVolume(1.0f, 1.0f)
                isLooping = true
                prepare()
                start()
            }
            ringPlayer = player
        }
    }

    private fun stopRing() {
        runCatching {
            ringPlayer?.let {
                if (it.isPlaying) it.stop()
                it.release()
            }
        }
        ringPlayer = null
        previousAlarmVolume?.let { prev ->
            previousAlarmVolume = null
            runCatching {
                val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                audioManager.setStreamVolume(AudioManager.STREAM_ALARM, prev, 0)
            }
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                "My-Phone Connection",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildPersistentNotification(pcName: String): Notification {
        val disconnectIntent = Intent(this, MyPhoneService::class.java).apply {
            action = ACTION_DISCONNECT
        }
        val disconnectPending = PendingIntent.getService(
            this,
            0,
            disconnectIntent,
            PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Connected to $pcName")
            .setContentText("Encrypted local mTLS session active")
            .setOngoing(true)
            .addAction(0, "Disconnect", disconnectPending)
            .build()
    }

    override fun onDestroy() {
        isStopping = true
        _connectionState.value = "offline"
        stopRing()
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        runCatching { webSocket?.close(1000, "Disconnected by user") }
        webSocket = null
        instance = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "myphone_connection"
        private const val NOTIF_ID = 1001
        const val ACTION_DISCONNECT = "com.sakib.myphone.ACTION_DISCONNECT"

        private val _connectionState = MutableStateFlow("offline")
        val connectionState: StateFlow<String> = _connectionState

        @Volatile
        var instance: MyPhoneService? = null
            private set
    }
}
