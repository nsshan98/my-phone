package com.sakib.myphone.network

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.sakib.myphone.data.PairingQrPayload
import com.sakib.myphone.data.TrustedPc
import com.sakib.myphone.security.IdentityManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionSpec
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.TlsVersion
import org.json.JSONObject
import java.net.Socket
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

class PairingClient(private val identityManager: IdentityManager) {

    fun buildPinnedClient(expectedServerFingerprint: String): OkHttpClient {
        val (ks, alias) = identityManager.getKeyStoreAndAlias()
        val privateKey = ks.getKey(alias, null) as PrivateKey
        val leafCert = ks.getCertificate(alias) as X509Certificate
        val certChain = arrayOf(leafCert)

        // Force Android/Conscrypt to always present our AndroidKeyStore client cert in mTLS
        val keyManager = object : X509ExtendedKeyManager() {
            override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String> =
                arrayOf(alias)

            override fun chooseClientAlias(
                keyType: Array<out String>?,
                issuers: Array<out Principal>?,
                socket: Socket?
            ): String = alias

            override fun chooseEngineClientAlias(
                keyType: Array<out String>?,
                issuers: Array<out Principal>?,
                engine: SSLEngine?
            ): String = alias

            override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null

            override fun chooseServerAlias(
                keyType: String?,
                issuers: Array<out Principal>?,
                socket: Socket?
            ): String? = null

            override fun getCertificateChain(requestedAlias: String?): Array<X509Certificate>? =
                if (requestedAlias == alias) certChain else null

            override fun getPrivateKey(requestedAlias: String?): PrivateKey? =
                if (requestedAlias == alias) privateKey else null
        }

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

        val sslContext = SSLContext.getInstance("TLSv1.2")
        sslContext.init(arrayOf(keyManager), arrayOf(trustManager), null)

        val tls12Spec = ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
            .tlsVersions(TlsVersion.TLS_1_2)
            .build()

        return OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectionSpecs(listOf(tls12Spec))
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .hostnameVerifier { _, _ -> true } // Verified strictly by SHA-256 certificate pinning
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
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

    suspend fun uploadFileToPc(
        context: Context,
        pc: TrustedPc,
        fileUri: Uri
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val fileName = context.contentResolver.query(
                fileUri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            } ?: "file-${System.currentTimeMillis()}"

            val bytes = context.contentResolver.openInputStream(fileUri)?.use { it.readBytes() }
                ?: throw IllegalStateException("Could not read selected file")

            val client = buildPinnedClient(pc.certFingerprint)
            val request = Request.Builder()
                .url("https://${pc.host}:${pc.port}/api/v1/files/upload")
                .addHeader("X-File-Name", fileName)
                .post(bytes.toRequestBody("application/octet-stream".toMediaType()))
                .build()

            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val text = resp.body?.string().orEmpty()
                    throw IllegalStateException("Upload failed (${resp.code}): $text")
                }
                fileName
            }
        }
    }
}
