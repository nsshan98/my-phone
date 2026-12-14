package com.sakib.myphone.security

import android.content.Context

class SecurityPolicy(context: Context) {

    private val prefs = context.getSharedPreferences("myphone_security", Context.MODE_PRIVATE)

    fun getBlockedPackages(): Set<String> {
        return prefs.getStringSet("blocked_packages", DEFAULT_BLOCKED_PACKAGES)
            ?: DEFAULT_BLOCKED_PACKAGES
    }

    fun isPackageBlocked(packageName: String): Boolean {
        return packageName in getBlockedPackages()
    }

    fun setBlockedPackages(packages: Set<String>) {
        prefs.edit().putStringSet("blocked_packages", packages).apply()
    }

    fun isTrustedWifiOnly(): Boolean = prefs.getBoolean("trusted_wifi_only", true)

    fun setTrustedWifiOnly(enabled: Boolean) {
        prefs.edit().putBoolean("trusted_wifi_only", enabled).apply()
    }

    fun getTrustedSsids(): Set<String> {
        return prefs.getStringSet("trusted_ssids", emptySet()) ?: emptySet()
    }

    fun setTrustedSsids(ssids: Set<String>) {
        prefs.edit().putStringSet("trusted_ssids", ssids).apply()
    }

    companion object {
        val DEFAULT_BLOCKED_PACKAGES = setOf(
            "com.bKash.customerapp",
            "com.konasl.nagad",
            "com.google.android.apps.authenticator2",
            "com.x8bit.bitwarden"
        )
    }
}
