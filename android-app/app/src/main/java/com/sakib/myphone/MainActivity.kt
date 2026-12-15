package com.sakib.myphone

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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

    private fun startSyncService(): Boolean {
        return runCatching {
            val intent = Intent(this, MyPhoneService::class.java)
            ContextCompat.startForegroundService(this, intent)
            true
        }.getOrDefault(false)
    }

    private fun stopSyncService() {
        stopService(Intent(this, MyPhoneService::class.java))
    }

    private fun isGranted(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(this, permission) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun openAppSettings() {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null)
        )
        startActivity(intent)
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
            val connState by MyPhoneService.connectionState.collectAsState()
            var status by remember { mutableStateOf<String?>(null) }
            var error by remember { mutableStateOf<String?>(null) }

            val mediaPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Manifest.permission.READ_MEDIA_IMAGES
            } else {
                Manifest.permission.READ_EXTERNAL_STORAGE
            }

            var notifGranted by remember {
                mutableStateOf(
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                        isGranted(Manifest.permission.POST_NOTIFICATIONS)
                )
            }
            var galleryGranted by remember { mutableStateOf(isGranted(mediaPermission)) }
            var contactsGranted by remember { mutableStateOf(isGranted(Manifest.permission.READ_CONTACTS)) }
            var callLogGranted by remember { mutableStateOf(isGranted(Manifest.permission.READ_CALL_LOG)) }

            val notifLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { notifGranted = it }

            val galleryLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { galleryGranted = it }

            val contactsLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { contactsGranted = it }

            val callLogLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { callLogGranted = it }

            val filePickerLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenDocument()
            ) { uri ->
                val pc = trustedPc
                if (uri != null && pc != null) {
                    scope.launch {
                        status = "Sending file to ${pc.deviceName}..."
                        error = null
                        val res = pairingClient.uploadFileToPc(this@MainActivity, pc, uri)
                        res.onSuccess { name ->
                            status = "Sent file: $name"
                        }.onFailure {
                            status = null
                            error = it.message ?: "File upload failed"
                        }
                    }
                }
            }

            val lifecycleOwner = LocalLifecycleOwner.current
            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        notifGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                            isGranted(Manifest.permission.POST_NOTIFICATIONS)
                        galleryGranted = isGranted(mediaPermission)
                        contactsGranted = isGranted(Manifest.permission.READ_CONTACTS)
                        callLogGranted = isGranted(Manifest.permission.READ_CALL_LOG)
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }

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

            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = darkBg,
                    surface = cardBg,
                    primary = emerald
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(darkBg)
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Text(
                        "My Phone",
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    Text(
                        "Local mTLS Companion",
                        fontSize = 13.sp,
                        color = Color(0xFF94A3B8)
                    )

                    // Identity card
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = cardBg,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                "This Phone Identity",
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White
                            )
                            Text(
                                "ID: ${identity?.deviceId ?: "..."}",
                                fontFamily = FontFamily.Monospace,
                                color = emerald,
                                fontSize = 13.sp
                            )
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
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = cardBg,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        "Paired PC: ${trustedPc!!.deviceName}",
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    val (badgeText, badgeBg, badgeFg) = when (connState) {
                                        "connected" -> Triple("Connected", Color(0xFF064E3B), Color(0xFF6EE7B7))
                                        "connecting" -> Triple("Connecting...", Color(0xFF78350F), Color(0xFFFCD34D))
                                        else -> Triple("Offline", Color(0xFF1E293B), Color(0xFF94A3B8))
                                    }
                                    Surface(shape = RoundedCornerShape(50), color = badgeBg) {
                                        Text(
                                            badgeText,
                                            color = badgeFg,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                                Text(
                                    "${trustedPc!!.host}:${trustedPc!!.port}",
                                    color = Color(0xFF94A3B8),
                                    fontSize = 13.sp
                                )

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
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = Color(0xFFBE123C),
                                            contentColor = Color.White
                                        ),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Unpair", fontWeight = FontWeight.SemiBold)
                                    }
                                }

                                OutlinedButton(
                                    onClick = { filePickerLauncher.launch(arrayOf("*/*")) },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Send File to PC", color = emerald)
                                }
                            }
                        }
                    } else {
                        Button(
                            onClick = {
                                val opts = ScanOptions().apply {
                                    setCaptureActivity(PortraitCaptureActivity::class.java)
                                    setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                    setOrientationLocked(true)
                                    setBeepEnabled(false)
                                    setPrompt("")
                                }
                                qrLauncher.launch(opts)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Scan PC QR Code to Pair")
                        }
                    }

                    // On-Demand Permissions card
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = cardBg,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Column {
                                Text(
                                    "Permissions & Features",
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White
                                )
                                Text(
                                    "Only enable what you want to share with your PC.",
                                    fontSize = 12.sp,
                                    color = Color(0xFF94A3B8)
                                )
                            }

                            PermissionRow(
                                title = "Connection Alert",
                                desc = "Show persistent status & Disconnect button",
                                granted = notifGranted,
                                onAllow = {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                },
                                onManage = { openAppSettings() }
                            )

                            PermissionRow(
                                title = "Gallery Access",
                                desc = "Browse recent photos from PC (screen off)",
                                granted = galleryGranted,
                                onAllow = { galleryLauncher.launch(mediaPermission) },
                                onManage = { openAppSettings() }
                            )

                            PermissionRow(
                                title = "Contacts Access",
                                desc = "Search contacts & dial from PC",
                                granted = contactsGranted,
                                onAllow = { contactsLauncher.launch(Manifest.permission.READ_CONTACTS) },
                                onManage = { openAppSettings() }
                            )

                            PermissionRow(
                                title = "Call Log Access",
                                desc = "View recent incoming, outgoing & missed calls",
                                granted = callLogGranted,
                                onAllow = { callLogLauncher.launch(Manifest.permission.READ_CALL_LOG) },
                                onManage = { openAppSettings() }
                            )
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

@Composable
private fun PermissionRow(
    title: String,
    desc: String,
    granted: Boolean,
    onAllow: () -> Unit,
    onManage: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(desc, color = Color(0xFF94A3B8), fontSize = 11.sp)
        }
        if (granted) {
            TextButton(
                onClick = onManage,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    "Granted • Manage",
                    color = Color(0xFF10B981),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        } else {
            OutlinedButton(
                onClick = onAllow,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Text("Allow", fontSize = 12.sp)
            }
        }
    }
}
