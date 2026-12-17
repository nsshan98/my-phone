package com.sakib.myphone

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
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
import com.sakib.myphone.security.SecurityPolicy
import com.sakib.myphone.service.MyPhoneService
import kotlinx.coroutines.launch
import org.json.JSONObject

class MainActivity : FragmentActivity() {

    private lateinit var identityManager: IdentityManager
    private lateinit var pairingClient: PairingClient
    private lateinit var securityPolicy: SecurityPolicy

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

    private fun requireBiometricIfEnabled(
        actionKey: String,
        title: String,
        subtitle: String,
        onFallbackConfirm: (String, String, () -> Unit) -> Unit,
        onApproved: () -> Unit
    ) {
        if (!securityPolicy.isBiometricApprovalEnabled() || !securityPolicy.isActionApprovalRequired(actionKey)) {
            onApproved()
            return
        }
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        val canAuth = BiometricManager.from(this).canAuthenticate(authenticators)
        if (canAuth != BiometricManager.BIOMETRIC_SUCCESS) {
            onFallbackConfirm(title, subtitle, onApproved)
            return
        }
        val prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onApproved()
                }
            }
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(authenticators)
            .build()
        prompt.authenticate(info)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        identityManager = IdentityManager(this)
        pairingClient = PairingClient(identityManager)
        securityPolicy = SecurityPolicy(this)

        setContent {
            val scope = rememberCoroutineScope()
            var identity by remember { mutableStateOf<PhoneIdentity?>(null) }
            var trustedPc by remember { mutableStateOf<TrustedPc?>(null) }
            var serviceActive by remember { mutableStateOf(MyPhoneService.instance != null) }
            val connState by MyPhoneService.connectionState.collectAsState()
            var autoConnectEnabled by remember { mutableStateOf(securityPolicy.isAutoConnectEnabled()) }
            var biometricEnabled by remember { mutableStateOf(securityPolicy.isBiometricApprovalEnabled()) }
            var approvalActions by remember { mutableStateOf(securityPolicy.getApprovalActions()) }
            var pendingFallbackApproval by remember { mutableStateOf<Triple<String, String, () -> Unit>?>(null) }
            var status by remember { mutableStateOf<String?>(null) }
            var error by remember { mutableStateOf<String?>(null) }

            fun runProtected(
                actionKey: String,
                title: String,
                subtitle: String,
                onApproved: () -> Unit
            ) {
                requireBiometricIfEnabled(
                    actionKey = actionKey,
                    title = title,
                    subtitle = subtitle,
                    onFallbackConfirm = { t, s, cb ->
                        pendingFallbackApproval = Triple(t, s, cb)
                    },
                    onApproved = onApproved
                )
            }

            pendingFallbackApproval?.let { (title, subtitle, onApproved) ->
                AlertDialog(
                    onDismissRequest = { pendingFallbackApproval = null },
                    title = { Text(title) },
                    text = {
                        Text("$subtitle\n\n(No biometric or screen lock PIN is set on this device — confirm to proceed.)")
                    },
                    confirmButton = {
                        Button(
                            onClick = {
                                pendingFallbackApproval = null
                                onApproved()
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFFBE123C),
                                contentColor = Color.White
                            )
                        ) {
                            Text("Confirm")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { pendingFallbackApproval = null }) {
                            Text("Cancel")
                        }
                    }
                )
            }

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
                if (trustedPc != null && autoConnectEnabled && MyPhoneService.instance == null) {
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
                                            runProtected(
                                                SecurityPolicy.ACTION_UNPAIR,
                                                "Unpair PC",
                                                "Verify identity to unpair ${trustedPc!!.deviceName}"
                                            ) {
                                                stopSyncService()
                                                serviceActive = false
                                                identityManager.unpairPc()
                                                trustedPc = null
                                                status = "Unpaired and removed PC fingerprint"
                                            }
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

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = { filePickerLauncher.launch(arrayOf("*/*")) },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Send File", color = emerald, fontSize = 12.sp)
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                            val text = cm.primaryClip?.getItemAt(0)?.coerceToText(this@MainActivity)?.toString().orEmpty()
                                            if (text.isBlank()) {
                                                error = "Phone clipboard is empty"
                                            } else if (MyPhoneService.instance == null || connState != "connected") {
                                                error = "Connect to PC first"
                                            } else {
                                                MyPhoneService.instance?.sendEvent(
                                                    "clipboard.set",
                                                    JSONObject().apply {
                                                        put("text", text)
                                                        put("source", "phone")
                                                        put("isSensitive", false)
                                                        put("autoClearSec", 0)
                                                    }
                                                )
                                                error = null
                                                status = "Sent clipboard to PC"
                                            }
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Send Clipboard", color = emerald, fontSize = 12.sp)
                                    }
                                }
                            }
                        }

                        if (connState == "connected") {
                            var pendingPowerAction by remember { mutableStateOf<String?>(null) }

                            pendingPowerAction?.let { act ->
                                AlertDialog(
                                    onDismissRequest = { pendingPowerAction = null },
                                    title = { Text("Confirm PC ${act.replaceFirstChar { it.uppercase() }}") },
                                    text = { Text("Are you sure you want to $act ${trustedPc!!.deviceName}?") },
                                    confirmButton = {
                                        Button(
                                            onClick = {
                                                runProtected(
                                                    SecurityPolicy.ACTION_PC_POWER,
                                                    "Confirm PC ${act.replaceFirstChar { it.uppercase() }}",
                                                    "Verify identity to $act ${trustedPc!!.deviceName}"
                                                ) {
                                                    MyPhoneService.instance?.sendEvent(
                                                        "pc.power",
                                                        JSONObject().apply { put("action", act) }
                                                    )
                                                    status = "Sent power command: $act"
                                                    pendingPowerAction = null
                                                }
                                            },
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = Color(0xFFBE123C),
                                                contentColor = Color.White
                                            )
                                        ) {
                                            Text("Confirm")
                                        }
                                    },
                                    dismissButton = {
                                        TextButton(onClick = { pendingPowerAction = null }) {
                                            Text("Cancel")
                                        }
                                    }
                                )
                            }

                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = cardBg,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Text(
                                        "PC Remote Control",
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White
                                    )

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        RemoteChip("Prev", Modifier.weight(1f)) {
                                            MyPhoneService.instance?.sendEvent("pc.media", JSONObject().apply { put("action", "prev") })
                                        }
                                        RemoteChip("Play/Pause", Modifier.weight(1.3f)) {
                                            MyPhoneService.instance?.sendEvent("pc.media", JSONObject().apply { put("action", "play_pause") })
                                        }
                                        RemoteChip("Next", Modifier.weight(1f)) {
                                            MyPhoneService.instance?.sendEvent("pc.media", JSONObject().apply { put("action", "next") })
                                        }
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        RemoteChip("Vol -", Modifier.weight(1f)) {
                                            MyPhoneService.instance?.sendEvent("pc.media", JSONObject().apply { put("action", "vol_down") })
                                        }
                                        RemoteChip("Mute", Modifier.weight(1f)) {
                                            MyPhoneService.instance?.sendEvent("pc.media", JSONObject().apply { put("action", "mute") })
                                        }
                                        RemoteChip("Vol +", Modifier.weight(1f)) {
                                            MyPhoneService.instance?.sendEvent("pc.media", JSONObject().apply { put("action", "vol_up") })
                                        }
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        RemoteChip("Lock", Modifier.weight(1f)) {
                                            runProtected(
                                                SecurityPolicy.ACTION_PC_LOCK,
                                                "Confirm PC Lock",
                                                "Verify identity to lock ${trustedPc!!.deviceName}"
                                            ) {
                                                MyPhoneService.instance?.sendEvent("pc.power", JSONObject().apply { put("action", "lock") })
                                                status = "Sent power command: lock"
                                            }
                                        }
                                        RemoteChip("Sleep", Modifier.weight(1f)) {
                                            pendingPowerAction = "sleep"
                                        }
                                        RemoteChip("Restart", Modifier.weight(1f)) {
                                            pendingPowerAction = "restart"
                                        }
                                        RemoteChip("Off", Modifier.weight(1f)) {
                                            pendingPowerAction = "shutdown"
                                        }
                                    }

                                    // Wireless Touchpad
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(110.dp)
                                            .background(Color(0xFF020617), RoundedCornerShape(12.dp))
                                            .border(1.dp, Color(0xFF334155), RoundedCornerShape(12.dp))
                                            .pointerInput(Unit) {
                                                detectDragGestures { change, dragAmount ->
                                                    change.consume()
                                                    val dx = (dragAmount.x * 1.5f).toInt()
                                                    val dy = (dragAmount.y * 1.5f).toInt()
                                                    if (dx != 0 || dy != 0) {
                                                        MyPhoneService.instance?.sendEvent(
                                                            "pc.mouse",
                                                            JSONObject().apply {
                                                                put("kind", "move")
                                                                put("dx", dx)
                                                                put("dy", dy)
                                                            }
                                                        )
                                                    }
                                                }
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            "Touchpad — drag to move PC cursor",
                                            color = Color(0xFF64748B),
                                            fontSize = 12.sp
                                        )
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        RemoteChip("Left Click", Modifier.weight(1f)) {
                                            MyPhoneService.instance?.sendEvent(
                                                "pc.mouse",
                                                JSONObject().apply {
                                                    put("kind", "click")
                                                    put("dx", 0)
                                                    put("dy", 0)
                                                    put("button", "left")
                                                }
                                            )
                                        }
                                        RemoteChip("Right Click", Modifier.weight(1f)) {
                                            MyPhoneService.instance?.sendEvent(
                                                "pc.mouse",
                                                JSONObject().apply {
                                                    put("kind", "click")
                                                    put("dx", 0)
                                                    put("dy", 0)
                                                    put("button", "right")
                                                }
                                            )
                                        }
                                    }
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

                            HorizontalDivider(color = Color(0xFF1E293B))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                    Text("Auto-Connect on Open", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                    Text("Automatically connect to paired PC when opening app", color = Color(0xFF94A3B8), fontSize = 11.sp)
                                }
                                Switch(
                                    checked = autoConnectEnabled,
                                    onCheckedChange = {
                                        autoConnectEnabled = it
                                        securityPolicy.setAutoConnectEnabled(it)
                                    }
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                    Text("Require Approval", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                    Text(
                                        "Uses Fingerprint/Face, Device PIN/Pattern, or a Confirm dialog if no screen lock is set",
                                        color = Color(0xFF94A3B8),
                                        fontSize = 11.sp
                                    )
                                }
                                Switch(
                                    checked = biometricEnabled,
                                    onCheckedChange = {
                                        biometricEnabled = it
                                        securityPolicy.setBiometricApprovalEnabled(it)
                                    }
                                )
                            }

                            if (biometricEnabled) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = Color(0xFF0F172A),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            "Protected Actions (Require Approval)",
                                            color = Color(0xFFCBD5E1),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        val actionItems = listOf(
                                            SecurityPolicy.ACTION_PC_LOCK to "PC Lock",
                                            SecurityPolicy.ACTION_PC_POWER to "PC Sleep / Restart / Off",
                                            SecurityPolicy.ACTION_UNPAIR to "Unpair PC",
                                            SecurityPolicy.ACTION_RESET_IDENTITY to "Reset Identity Certificate"
                                        )
                                        actionItems.forEach { (key, label) ->
                                            val checked = key in approvalActions
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable {
                                                        securityPolicy.setActionApprovalRequired(key, !checked)
                                                        approvalActions = securityPolicy.getApprovalActions()
                                                    },
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween
                                            ) {
                                                Text(label, color = Color.White, fontSize = 13.sp)
                                                Checkbox(
                                                    checked = checked,
                                                    onCheckedChange = { isChecked ->
                                                        securityPolicy.setActionApprovalRequired(key, isChecked)
                                                        approvalActions = securityPolicy.getApprovalActions()
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            HorizontalDivider(color = Color(0xFF1E293B))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                    Text(
                                        "Background Sync Tip",
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        "Set Battery saver to 'No restrictions' so gallery & remote work while locked.",
                                        color = Color(0xFF94A3B8),
                                        fontSize = 11.sp
                                    )
                                }
                                OutlinedButton(
                                    onClick = { openAppSettings() },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    Text("App Settings", fontSize = 11.sp)
                                }
                            }
                        }
                    }

                    OutlinedButton(
                        onClick = {
                            runProtected(
                                SecurityPolicy.ACTION_RESET_IDENTITY,
                                "Reset Identity Certificate",
                                "This will unpair your PC and generate a new mTLS certificate"
                            ) {
                                stopSyncService()
                                serviceActive = false
                                identity = identityManager.resetIdentity()
                                trustedPc = null
                                status = "Identity reset — new certificate generated"
                            }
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

@Composable
private fun RemoteChip(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)
    ) {
        Text(label, fontSize = 11.sp, color = Color(0xFFE2E8F0), maxLines = 1)
    }
}
