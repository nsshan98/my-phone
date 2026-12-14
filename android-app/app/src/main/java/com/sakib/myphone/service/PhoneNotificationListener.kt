package com.sakib.myphone.service

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.sakib.myphone.security.SecurityPolicy
import org.json.JSONObject

class PhoneNotificationListener : NotificationListenerService() {

    private val otpRegex = Regex("""\b(\d{4,8})\b""")

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val pkg = sbn.packageName ?: return
        val policy = SecurityPolicy(this)
        if (policy.isPackageBlocked(pkg) || pkg == packageName) return

        val extras = sbn.notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return

        val combined = "$title $text"
        val otp = if (
            combined.contains("otp", ignoreCase = true) ||
            combined.contains("code", ignoreCase = true) ||
            combined.contains("verification", ignoreCase = true)
        ) {
            otpRegex.find(combined)?.groupValues?.getOrNull(1)
        } else {
            null
        }

        val appName = runCatching {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        }.getOrDefault(pkg)

        val payload = JSONObject().apply {
            put("key", sbn.key)
            put("packageName", pkg)
            put("appName", appName)
            put("title", title)
            put("text", text)
            if (otp != null) put("otp", otp)
            put("canReply", sbn.notification.actions?.any { it.remoteInputs?.isNotEmpty() == true } == true)
            put("ts", sbn.postTime)
        }

        MyPhoneService.instance?.sendEvent("notification.posted", payload)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        MyPhoneService.instance?.sendEvent(
            "notification.removed",
            JSONObject().apply { put("key", sbn.key) }
        )
    }
}
