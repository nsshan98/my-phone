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

    fun isAutoConnectEnabled(): Boolean = prefs.getBoolean("auto_connect_enabled", true)

    fun setAutoConnectEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("auto_connect_enabled", enabled).apply()
    }

    fun isBiometricApprovalEnabled(): Boolean = prefs.getBoolean("biometric_approval", true)

    fun setBiometricApprovalEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("biometric_approval", enabled).apply()
    }

    fun getApprovalActions(): Set<String> {
        return prefs.getStringSet("approval_actions", DEFAULT_APPROVAL_ACTIONS)
            ?: DEFAULT_APPROVAL_ACTIONS
    }

    fun isActionApprovalRequired(actionKey: String): Boolean {
        return actionKey in getApprovalActions()
    }

    fun setActionApprovalRequired(actionKey: String, required: Boolean) {
        val current = getApprovalActions().toMutableSet()
        if (required) {
            current.add(actionKey)
        } else {
            current.remove(actionKey)
        }
        prefs.edit().putStringSet("approval_actions", current).apply()
    }

    companion object {
        const val ACTION_PC_LOCK = "pc_lock"
        const val ACTION_PC_POWER = "pc_power"
        const val ACTION_UNPAIR = "unpair"
        const val ACTION_RESET_IDENTITY = "reset_identity"

        val DEFAULT_APPROVAL_ACTIONS = setOf(
            ACTION_PC_LOCK,
            ACTION_PC_POWER,
            ACTION_UNPAIR,
            ACTION_RESET_IDENTITY
        )

        val DEFAULT_BLOCKED_PACKAGES = setOf(
            "com.bKash.customerapp",
            "com.konasl.nagad",
            "com.google.android.apps.authenticator2",
            "com.x8bit.bitwarden"
        )
    }
}
