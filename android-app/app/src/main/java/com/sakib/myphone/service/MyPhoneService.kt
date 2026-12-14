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
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.sakib.myphone.data.PhoneDataProvider
import com.sakib.myphone.network.PairingClient
import com.sakib.myphone.security.IdentityManager
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.UUID

class MyPhoneService : Service() {

    private var webSocket: WebSocket? = null
    private var ringtone: Ringtone? = null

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

        startForeground(NOTIF_ID, buildPersistentNotification(pc.deviceName))
        connectWebSocket(identity, pc.host, pc.port, pc.certFingerprint)
        return START_STICKY
    }

    private fun connectWebSocket(
        identity: IdentityManager,
        host: String,
        port: Int,
        expectedFingerprint: String
    ) {
        val client = PairingClient(identity).buildPinnedClient(expectedFingerprint)
        val request = Request.Builder().url("wss://$host:$port/ws/v1").build()

        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                sendBatteryStatus()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleIncomingMessage(text)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                stopRing()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                stopRing()
            }
        })
    }

    private fun handleIncomingMessage(raw: String) {
        val env = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val type = env.optString("type")
        val payload = env.optJSONObject("payload") ?: JSONObject()

        when (type) {
            "system.ring" -> {
                if (payload.optString("action") == "start") startRing() else stopRing()
            }
            "clipboard.set" -> {
                val text = payload.optString("text")
                if (text.isNotEmpty()) {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("My-Phone", text))
                }
            }
            "system.unpair" -> {
                IdentityManager(this).unpairPc()
                stopSelf()
            }
            "gallery.request" -> {
                val items = PhoneDataProvider(this).listRecentMedia(limit = 60)
                sendEvent("gallery.list", JSONObject().apply { put("items", items) })
            }
            "calls.request" -> {
                val items = PhoneDataProvider(this).listRecentCalls(limit = 60)
                sendEvent("calls.list", JSONObject().apply { put("items", items) })
            }
            "contacts.request" -> {
                val query = payload.optString("q", "")
                val items = PhoneDataProvider(this).listContacts(query = query, limit = 100)
                sendEvent("contacts.list", JSONObject().apply { put("items", items) })
            }
            "calls.dial" -> {
                val number = payload.optString("number", "")
                if (number.isNotBlank()) {
                    val dialIntent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$number")).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(dialIntent)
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

    private fun startRing() {
        if (ringtone == null) {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ringtone = RingtoneManager.getRingtone(this, uri)
        }
        ringtone?.play()
    }

    private fun stopRing() {
        ringtone?.stop()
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
        stopRing()
        webSocket?.close(1000, "Disconnected by user")
        webSocket = null
        instance = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "myphone_connection"
        private const val NOTIF_ID = 1001
        const val ACTION_DISCONNECT = "com.sakib.myphone.ACTION_DISCONNECT"

        @Volatile
        var instance: MyPhoneService? = null
            private set
    }
}
