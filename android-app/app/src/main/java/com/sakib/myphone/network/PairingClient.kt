package com.sakib.myphone.network

import com.sakib.myphone.data.PairingQrPayload
import com.sakib.myphone.data.TrustedPc
import com.sakib.myphone.security.IdentityManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

class PairingClient(private val identityManager: IdentityManager) {

    fun buildPinnedClient(expectedServerFingerprint: String): OkHttpClient {
        val (ks, _) = identityManager.getKeyStoreAndAlias()
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(ks, null)

        val expectedNormalized = expectedServerFingerprint.uppercase().trim()

        val trustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                val leaf = chain?.firstOrNull()
                    ?: throw CertificateException("Server did not present a certificate")
                val actual = IdentityManager.sha256Fingerprint(leaf.encoded)
                if (actual != expectedNormalized) {
                    throw CertificateException("Pinned fingerprint mismatch! Expected $expectedNormalized, got $actual")
                }
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }

        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(kmf.keyManagers, arrayOf(trustManager), null)

        return OkHttpClient.Builder()
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .hostnameVerifier { _, _ -> true } // Verified strictly by SHA-256 certificate pinning
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    suspend fun pairWithQrJson(qrJson: String): Result<TrustedPc> = withContext(Dispatchers.IO) {
        runCatching {
            val j = JSONObject(qrJson)
            val qr = PairingQrPayload(
                v = j.getInt("v"),
                type = j.getString("type"),
                host = j.getString("host"),
                port = j.getInt("port"),
                deviceId = j.getString("deviceId"),
                deviceName = j.getString("deviceName"),
                certFingerprint = j.getString("certFingerprint"),
                token = j.getString("token"),
                expiresAt = j.getLong("expiresAt")
            )

            val phoneId = identityManager.ensureIdentity()
            val bodyJson = JSONObject().apply {
                put("token", qr.token)
                put("deviceId", phoneId.deviceId)
                put("deviceName", phoneId.deviceName)
                put("certFingerprint", phoneId.certFingerprint)
            }.toString()

            val client = buildPinnedClient(qr.certFingerprint)
            val request = Request.Builder()
                .url("https://${qr.host}:${qr.port}/api/v1/pair")
                .post(bodyJson.toRequestBody("application/json".toMediaType()))
                .build()

            client.newCall(request).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Pairing rejected (${resp.code}): $text")
                }
                val parsed = JSONObject(text)
                if (!parsed.optBoolean("ok", false)) {
                    throw IllegalStateException(parsed.optString("error", "Unknown pairing error"))
                }

                val trusted = TrustedPc(
                    deviceId = qr.deviceId,
                    deviceName = qr.deviceName,
                    host = qr.host,
                    port = qr.port,
                    certFingerprint = qr.certFingerprint.uppercase()
                )
                identityManager.saveTrustedPc(trusted)
                trusted
            }
        }
    }
}
