package com.sakib.myphone.data

data class PairingQrPayload(
    val v: Int,
    val type: String,
    val host: String,
    val port: Int,
    val deviceId: String,
    val deviceName: String,
    val certFingerprint: String,
    val token: String,
    val expiresAt: Long
)

data class TrustedPc(
    val deviceId: String,
    val deviceName: String,
    val host: String,
    val port: Int,
    val certFingerprint: String
)

data class PhoneIdentity(
    val deviceId: String,
    val deviceName: String,
    val certFingerprint: String
)
