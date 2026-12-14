package com.sakib.myphone

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.sakib.myphone.data.PhoneIdentity
import com.sakib.myphone.data.TrustedPc
import com.sakib.myphone.network.PairingClient
import com.sakib.myphone.security.IdentityManager
import com.sakib.myphone.service.MyPhoneService
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private lateinit var identityManager: IdentityManager
    private lateinit var pairingClient: PairingClient

    private var onQrScanned: ((String) -> Unit)? = null

    private val qrLauncher = registerForActivityResult(ScanContract()) { result ->
        result.contents?.let { onQrScanned?.invoke(it) }
    }

    private fun startSyncService() {
        val intent = Intent(this, MyPhoneService::class.java)
        ContextCompat.startForegroundService(this, intent)
    }

    private fun stopSyncService() {
        stopService(Intent(this, MyPhoneService::class.java))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        identityManager = IdentityManager(this)
        pairingClient = PairingClient(identityManager)

        setContent {
            val scope = rememberCoroutineScope()
            var identity by remember { mutableStateOf<PhoneIdentity?>(null) }
            var trustedPc by remember { mutableStateOf<TrustedPc?>(null) }
            var serviceActive by remember { mutableStateOf(MyPhoneService.instance != null) }
            var status by remember { mutableStateOf<String?>(null) }
            var error by remember { mutableStateOf<String?>(null) }

            LaunchedEffect(Unit) {
                identity = identityManager.ensureIdentity()
                trustedPc = identityManager.getTrustedPc()
                if (trustedPc != null && MyPhoneService.instance == null) {
                    startSyncService()
                    serviceActive = true
                }
            }

            onQrScanned = { rawQr ->
                scope.launch {
                    status = "Pairing with PC via mTLS..."
                    error = null
                    val res = pairingClient.pairWithQrJson(rawQr)
                    res.onSuccess {
                        trustedPc = it
                        startSyncService()
                        serviceActive = true
                        status = "Paired & connecting to ${it.deviceName}"
                    }.onFailure {
                        status = null
                        error = it.message ?: "Pairing failed"
                    }
                }
            }

            val darkBg = Color(0xFF020617)
            val cardBg = Color(0xFF0F172A)
            val emerald = Color(0xFF10B981)

            MaterialTheme(colorScheme = darkColorScheme(background = darkBg, surface = cardBg, primary = emerald)) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(darkBg)
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Text("My-Phone", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Text("Local mTLS Companion", fontSize = 13.sp, color = Color(0xFF94A3B8))

                    // Identity card
                    Surface(shape = RoundedCornerShape(16.dp), color = cardBg, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("This Phone Identity", fontWeight = FontWeight.SemiBold, color = Color.White)
                            Text("ID: ${identity?.deviceId ?: "..."}", fontFamily = FontFamily.Monospace, color = emerald, fontSize = 13.sp)
                            Text(
                                identity?.certFingerprint ?: "Generating ECDSA P-256 key...",
                                fontFamily = FontFamily.Monospace,
                                color = Color(0xFFCBD5E1),
                                fontSize = 11.sp
                            )
                        }
                    }

                    // Trusted PC card or Pair action
                    if (trustedPc != null) {
                        Surface(shape = RoundedCornerShape(16.dp), color = cardBg, modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Paired PC: ${trustedPc!!.deviceName}", fontWeight = FontWeight.SemiBold, color = emerald)
                                Text("${trustedPc!!.host}:${trustedPc!!.port}", color = Color(0xFF94A3B8), fontSize = 13.sp)

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Button(
                                        onClick = {
                                            if (serviceActive) {
                                                stopSyncService()
                                                serviceActive = false
                                                status = "Disconnected from PC"
                                            } else {
                                                startSyncService()
                                                serviceActive = true
                                                status = "Connecting to ${trustedPc!!.deviceName}..."
                                            }
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text(if (serviceActive) "Disconnect" else "Connect")
                                    }
                                    Button(
                                        onClick = {
                                            stopSyncService()
                                            serviceActive = false
                                            identityManager.unpairPc()
                                            trustedPc = null
                                            status = "Unpaired and removed PC fingerprint"
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF9F1239)),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Unpair")
                                    }
                                }
                            }
                        }
                    } else {
                        Button(
                            onClick = {
                                val opts = ScanOptions().apply {
                                    setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                    setPrompt("Scan the QR code on your Linux My-Phone app")
                                    setBeepEnabled(false)
                                }
                                qrLauncher.launch(opts)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Scan PC QR Code to Pair")
                        }
                    }

                    OutlinedButton(
                        onClick = {
                            stopSyncService()
                            serviceActive = false
                            identity = identityManager.resetIdentity()
                            trustedPc = null
                            status = "Identity reset — new certificate generated"
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Reset Identity Certificate", color = Color(0xFFFDA4AF))
                    }

                    status?.let { Text(it, color = emerald, fontSize = 13.sp) }
                    error?.let { Text(it, color = Color(0xFFFB7185), fontSize = 13.sp) }
                }
            }
        }
    }
}
