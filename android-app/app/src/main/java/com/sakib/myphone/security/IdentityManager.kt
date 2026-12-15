package com.sakib.myphone.security

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.sakib.myphone.data.PhoneIdentity
import com.sakib.myphone.data.TrustedPc
import org.json.JSONObject
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.Calendar
import java.util.Date
import javax.security.auth.x500.X500Principal

class IdentityManager(private val context: Context) {

    private val prefs = context.getSharedPreferences("myphone_trust", Context.MODE_PRIVATE)
    private val alias = "myphone_client_identity"

    private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun ensureIdentity(): PhoneIdentity {
        val ks = keyStore()
        if (!ks.containsAlias(alias)) {
            generateSelfSignedCert()
        }
        val cert = ks.getCertificate(alias) as X509Certificate
        val fp = sha256Fingerprint(cert.encoded)
        val deviceId = fp.replace(":", "").take(12)
        return PhoneIdentity(
            deviceId = deviceId,
            deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            certFingerprint = fp
        )
    }

    fun getKeyStoreAndAlias(): Pair<KeyStore, String> {
        ensureIdentity()
        return keyStore() to alias
    }

    fun resetIdentity(): PhoneIdentity {
        val ks = keyStore()
        if (ks.containsAlias(alias)) {
            ks.deleteEntry(alias)
        }
        unpairPc()
        return ensureIdentity()
    }

    fun saveTrustedPc(pc: TrustedPc) {
        val json = JSONObject().apply {
            put("deviceId", pc.deviceId)
            put("deviceName", pc.deviceName)
            put("host", pc.host)
            put("port", pc.port)
            put("certFingerprint", pc.certFingerprint)
        }
        prefs.edit().putString("trusted_pc", json.toString()).apply()
    }

    fun getTrustedPc(): TrustedPc? {
        val raw = prefs.getString("trusted_pc", null) ?: return null
        return runCatching {
            val j = JSONObject(raw)
            TrustedPc(
                deviceId = j.getString("deviceId"),
                deviceName = j.getString("deviceName"),
                host = j.getString("host"),
                port = j.getInt("port"),
                certFingerprint = j.getString("certFingerprint")
            )
        }.getOrNull()
    }

    fun unpairPc() {
        prefs.edit().remove("trusted_pc").apply()
    }

    private fun generateSelfSignedCert() {
        val start = Calendar.getInstance()
        val end = Calendar.getInstance().apply { add(Calendar.YEAR, 10) }

        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
        )
            .setAlgorithmParameterSpec(java.security.spec.ECGenParameterSpec("secp256r1"))
            .setDigests(
                KeyProperties.DIGEST_NONE,
                KeyProperties.DIGEST_SHA256,
                KeyProperties.DIGEST_SHA384,
                KeyProperties.DIGEST_SHA512
            )
            .setCertificateSubject(X500Principal("CN=${Build.MODEL}, O=My-Phone Local mTLS"))
            .setCertificateSerialNumber(BigInteger.valueOf(System.currentTimeMillis()))
            .setCertificateNotBefore(Date(start.timeInMillis))
            .setCertificateNotAfter(Date(end.timeInMillis))
            .build()

        val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
        kpg.initialize(spec)
        kpg.generateKeyPair()
    }

    companion object {
        fun sha256Fingerprint(derBytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(derBytes)
            return digest.joinToString(":") { "%02X".format(it) }
        }
    }
}
