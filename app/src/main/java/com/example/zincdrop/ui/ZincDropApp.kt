package com.example.zincdrop.ui

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.zincdrop.BuildConfig
import com.example.zincdrop.engine.EngineBridge
import com.example.zincdrop.engine.EngineProgress
import com.example.zincdrop.engine.PeerTarget
import com.example.zincdrop.engine.StreamBenchmarkResult
import com.example.zincdrop.model.PairingPayload
import com.example.zincdrop.p2p.P2pState
import com.example.zincdrop.p2p.WifiDirectController
import com.example.zincdrop.permissions.PermissionHelper
import com.example.zincdrop.qr.QrCodeGenerator
import com.example.zincdrop.ui.theme.ZincPalette
import kotlinx.coroutines.launch
import java.util.Locale

private enum class ZincTab(val label: String, val icon: ImageVector) {
    Transfer("Transfer", ZincIcons.Wifi),
    Speed("Speed", ZincIcons.Speed),
    Settings("Settings", ZincIcons.Tune),
}

private data class SelectedFile(
    val uri: Uri,
    val name: String,
    val sizeBytes: Long,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ZincDropApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val p2pController = remember { WifiDirectController(context) }
    val engineBridge = remember { EngineBridge(context) }
    val p2pState by p2pController.state.collectAsState()
    val engineProgress by engineBridge.progress.collectAsState()
    val pendingOffer by engineBridge.pendingOffer.collectAsState()

    var currentTab by remember { mutableStateOf(ZincTab.Transfer) }
    var permissionRefresh by remember { mutableIntStateOf(0) }
    var activePermissionRequest by remember { mutableStateOf<PermissionRequestContext?>(null) }
    var deniedAnyPermission by remember { mutableStateOf(false) }

    var showScannerSheet by remember { mutableStateOf(false) }
    var showQrSheet by remember { mutableStateOf(false) }
    var pendingAutoSend by remember { mutableStateOf(false) }
    var activeQrPayload by remember { mutableStateOf<PairingPayload?>(null) }
    var activeQrBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var activeSessionKey by remember { mutableStateOf<ByteArray?>(null) }
    var selectedFiles by remember { mutableStateOf<List<SelectedFile>>(emptyList()) }
    var selectedFolderUri by remember { mutableStateOf<Uri?>(null) }

    var streams by remember { mutableIntStateOf(2) }
    var chunkSizeMb by remember { mutableIntStateOf(2) }
    var encrypted by remember { mutableStateOf(true) }
    var speedLocalMode by remember { mutableStateOf(true) }
    var sweepResults by remember { mutableStateOf<List<StreamBenchmarkResult>>(emptyList()) }
    var peerTargets by remember { mutableStateOf<List<PeerTarget>>(emptyList()) }

    DisposableEffect(p2pController) {
        onDispose {
            engineBridge.cancel()
            p2pController.close()
        }
    }

    // Auto-close the QR hosting sheet as soon as an incoming transfer offer arrives
    // so the user immediately sees the Incoming Transfer consent sheet and live progress.
    LaunchedEffect(pendingOffer, engineProgress.bytesTransferred) {
        if (pendingOffer != null || engineProgress.bytesTransferred > 0L) {
            showQrSheet = false
        }
    }

    // Auto-send selected files as soon as Wi-Fi Direct connection settles after scanning a QR.
    LaunchedEffect(p2pState) {
        val state = p2pState
        if (pendingAutoSend && state is P2pState.Connected) {
            pendingAutoSend = false
            val key = activeSessionKey ?: activeQrPayload?.sessionKey
            if (key != null && selectedFiles.isNotEmpty()) {
                engineBridge.sendFiles(
                    peerAddr = state.groupOwnerIp,
                    port = PairingPayload.DEFAULT_PORT,
                    sessionKey = key,
                    files = selectedFiles.map { Triple(it.uri, it.name, it.sizeBytes) },
                    streams = streams,
                    chunkSizeMb = chunkSizeMb,
                )
            }
        }
    }

    BackHandler(
        enabled = activePermissionRequest != null ||
            showScannerSheet ||
            showQrSheet ||
            currentTab != ZincTab.Transfer
    ) {
        when {
            activePermissionRequest != null -> activePermissionRequest = null
            showScannerSheet -> showScannerSheet = false
            showQrSheet -> {
                showQrSheet = false
                engineBridge.cancel()
                activeQrPayload = null
                activeQrBitmap = null
                p2pController.disconnect()
            }
            currentTab != ZincTab.Transfer -> currentTab = ZincTab.Transfer
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        permissionRefresh++
        val request = activePermissionRequest
        val allGranted = results.isNotEmpty() && results.values.all { it }
        if (allGranted && request != null) {
            deniedAnyPermission = false
            activePermissionRequest = null
            request.onGranted()
        } else {
            deniedAnyPermission = true
            activePermissionRequest = request?.copy(deniedPreviously = true)
        }
    }

    fun openAppSettings() {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        )
        context.startActivity(intent)
        activePermissionRequest = null
    }

    /**
     * Industry-standard just-in-time permission check.
     * Shows a calm contextual bottom sheet only when an action needs missing permissions.
     */
    fun requirePermissions(
        title: String,
        subtitle: String,
        includeCamera: Boolean = false,
        action: () -> Unit,
    ) {
        val missing = PermissionHelper.requiredPermissions().filter { spec ->
            val needed = when (spec.permission) {
                Manifest.permission.CAMERA -> includeCamera
                else -> spec.requiredForPairing
            }
            needed && !PermissionHelper.isGranted(context, spec.permission)
        }
        if (missing.isEmpty()) {
            action()
        } else {
            activePermissionRequest = PermissionRequestContext(
                title = title,
                subtitle = subtitle,
                permissions = missing,
                deniedPreviously = deniedAnyPermission,
                onGranted = action,
            )
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            selectedFiles = uris.map { uri ->
                var name = "file"
                var size = 0L
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: "file"
                        if (sizeIdx >= 0) size = cursor.getLong(sizeIdx)
                    }
                }
                SelectedFile(uri, name, size)
            }
        }
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        selectedFolderUri = treeUri
    }

    fun startReceiveFlow() {
        requirePermissions(
            title = "Ready to Receive?",
            subtitle = "Allow direct Wi-Fi access so nearby phones can pair without a router or internet.",
        ) {
            // If already hosting a live group, re-open its QR without tearing down the session.
            if (p2pState is P2pState.GroupReady && activeQrPayload != null && engineProgress.active) {
                showQrSheet = true
                return@requirePermissions
            }
            val payload = PairingPayload.generateRandom()
            activeQrPayload = payload
            activeSessionKey = payload.sessionKey
            activeQrBitmap = QrCodeGenerator.generate(payload.encodeToQr())
            showQrSheet = true
            p2pController.createReceiverGroup(payload)
            scope.launch {
                engineBridge.receiveFiles(
                    port = payload.port,
                    sessionKey = payload.sessionKey,
                    streams = streams,
                    chunkSizeMb = chunkSizeMb,
                )
            }
        }
    }

    fun startScanFlow() {
        requirePermissions(
            title = "Scan to Connect",
            subtitle = "Camera scans the receiver's QR code, and Wi-Fi Direct joins securely in one step.",
            includeCamera = true,
        ) {
            showScannerSheet = true
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ZincPalette.Canvas)
            .statusBarsPadding(),
    ) {
        TopNavigationBar(
            title = when (currentTab) {
                ZincTab.Transfer -> "ZincDrop"
                ZincTab.Speed -> "Speed"
                ZincTab.Settings -> "Settings"
            },
            p2pState = p2pState,
        )

        AnimatedContent(
            targetState = currentTab,
            transitionSpec = {
                fadeIn(tween(180)) togetherWith fadeOut(tween(120))
            },
            modifier = Modifier.weight(1f),
            label = "tabContent",
        ) { tab ->
            when (tab) {
                ZincTab.Transfer -> TransferScreen(
                    p2pState = p2pState,
                    engineProgress = engineProgress,
                    selectedFiles = selectedFiles,
                    selectedFolderUri = selectedFolderUri,
                    peerTargets = peerTargets,
                    onSendClick = { startScanFlow() },
                    onReceiveClick = { startReceiveFlow() },
                    onPickFiles = { filePickerLauncher.launch(arrayOf("*/*")) },
                    onClearFiles = { selectedFiles = emptyList() },
                    onSendFiles = {
                        val key = activeSessionKey ?: activeQrPayload?.sessionKey
                        if (key != null && p2pState is P2pState.Connected && selectedFiles.isNotEmpty()) {
                            scope.launch {
                                engineBridge.sendFiles(
                                    peerAddr = resolvePeerIp(p2pState),
                                    port = PairingPayload.DEFAULT_PORT,
                                    sessionKey = key,
                                    files = selectedFiles.map { Triple(it.uri, it.name, it.sizeBytes) },
                                    streams = streams,
                                    chunkSizeMb = chunkSizeMb,
                                )
                            }
                        } else {
                            pendingAutoSend = selectedFiles.isNotEmpty()
                            startScanFlow()
                        }
                    },
                    onDismissProgress = { engineBridge.clearStatus() },
                    onPickFolder = { folderPickerLauncher.launch(null) },
                    onSyncFolder = {
                        val key = activeSessionKey ?: activeQrPayload?.sessionKey
                        val folder = selectedFolderUri
                        if (key != null && folder != null) {
                            scope.launch {
                                engineBridge.syncFolder(
                                    peerAddr = resolvePeerIp(p2pState),
                                    port = PairingPayload.DEFAULT_PORT,
                                    sessionKey = key,
                                    treeUri = folder,
                                    streams = streams,
                                    chunkSizeMb = chunkSizeMb,
                                )
                            }
                        } else {
                            startScanFlow()
                        }
                    },
                    onSendToAll = {
                        if (peerTargets.isNotEmpty() && selectedFiles.isNotEmpty()) {
                            scope.launch {
                                engineBridge.sendToMany(
                                    peers = peerTargets,
                                    files = selectedFiles.map { Triple(it.uri, it.name, it.sizeBytes) },
                                    streams = streams,
                                    chunkSizeMb = chunkSizeMb,
                                ) { peerId, status ->
                                    peerTargets = peerTargets.map { p ->
                                        if (p.id == peerId) p.copy(status = status) else p
                                    }
                                }
                            }
                        }
                    },
                    onCancelTransfer = { engineBridge.cancel() },
                    onDisconnect = {
                        engineBridge.cancel()
                        showQrSheet = false
                        activeQrPayload = null
                        activeQrBitmap = null
                        activeSessionKey = null
                        p2pController.disconnect()
                    },
                    onShowQr = {
                        if (activeQrBitmap != null && activeQrPayload != null) {
                            showQrSheet = true
                        }
                    },
                )

                ZincTab.Speed -> SpeedScreen(
                    streams = streams,
                    chunkSizeMb = chunkSizeMb,
                    encrypted = encrypted,
                    localMode = speedLocalMode,
                    isRunning = engineProgress.active,
                    measuredMbps = engineProgress.mbPerSec.takeIf { it > 0.0 },
                    progress = if (engineProgress.totalBytes > 0L) {
                        (engineProgress.bytesTransferred.toFloat() / engineProgress.totalBytes.toFloat())
                            .coerceIn(0f, 1f)
                    } else {
                        0f
                    },
                    statusText = engineProgress.status,
                    sweepResults = sweepResults,
                    onModeChange = { speedLocalMode = it },
                    onStreamsChange = { streams = it },
                    onChunkSizeChange = { chunkSizeMb = it },
                    onEncryptedChange = { encrypted = it },
                    onHostReceiver = {
                        requirePermissions(
                            title = "Host Speed Test",
                            subtitle = "Requires direct Wi-Fi access to accept test streams from a peer.",
                        ) {
                            val key = activeSessionKey ?: PairingPayload.generateRandom().sessionKey.also {
                                activeSessionKey = it
                            }
                            scope.launch {
                                engineBridge.hostSpeedTest(
                                    port = PairingPayload.SPEED_TEST_PORT,
                                    sessionKey = key,
                                    streams = streams,
                                    chunkSizeMb = chunkSizeMb,
                                    encrypted = encrypted,
                                )
                            }
                        }
                    },
                    onRunTest = {
                        if (speedLocalMode) {
                            scope.launch {
                                engineBridge.runLoopbackBenchmark(
                                    totalMb = 64L,
                                    streams = streams,
                                    chunkSizeMb = chunkSizeMb,
                                    encrypted = encrypted,
                                )
                            }
                        } else {
                            val key = activeSessionKey ?: PairingPayload.generateRandom().sessionKey.also {
                                activeSessionKey = it
                            }
                            scope.launch {
                                engineBridge.runSpeedTest(
                                    peerAddr = resolvePeerIp(p2pState),
                                    port = PairingPayload.SPEED_TEST_PORT,
                                    sessionKey = key,
                                    totalMb = 64L,
                                    streams = streams,
                                    chunkSizeMb = chunkSizeMb,
                                    encrypted = encrypted,
                                )
                            }
                        }
                    },
                    onRunSweep = {
                        sweepResults = emptyList()
                        if (speedLocalMode) {
                            scope.launch {
                                engineBridge.runLoopbackSweep(
                                    totalMb = 32L,
                                    chunkSizeMb = chunkSizeMb,
                                    encrypted = encrypted,
                                ) { item ->
                                    sweepResults = sweepResults + item
                                }
                            }
                        } else {
                            val key = activeSessionKey ?: PairingPayload.generateRandom().sessionKey.also {
                                activeSessionKey = it
                            }
                            scope.launch {
                                engineBridge.runStreamSweep(
                                    peerAddr = resolvePeerIp(p2pState),
                                    port = PairingPayload.SPEED_TEST_PORT,
                                    sessionKey = key,
                                    totalMb = 32L,
                                    chunkSizeMb = chunkSizeMb,
                                    encrypted = encrypted,
                                ) { item ->
                                    sweepResults = sweepResults + item
                                }
                            }
                        }
                    },
                    onStopTest = { engineBridge.cancel() },
                )

                ZincTab.Settings -> SettingsScreen(
                    permissionRefresh = permissionRefresh,
                    streams = streams,
                    chunkSizeMb = chunkSizeMb,
                    encrypted = encrypted,
                    onRequestPermission = { spec ->
                        if (PermissionHelper.isGranted(context, spec.permission)) {
                            openAppSettings()
                        } else {
                            activePermissionRequest = PermissionRequestContext(
                                title = spec.title,
                                subtitle = spec.rationale,
                                permissions = listOf(spec),
                                deniedPreviously = deniedAnyPermission,
                                onGranted = { permissionRefresh++ },
                            )
                        }
                    },
                )
            }
        }

        AppleTabBar(
            items = ZincTab.entries,
            selected = currentTab,
            iconFor = { it.icon },
            labelFor = { it.label },
            onSelect = { currentTab = it },
        )
    }

    // Just-in-time contextual permission sheet
    activePermissionRequest?.let { req ->
        PermissionSheet(
            request = req,
            onContinue = {
                permissionLauncher.launch(req.permissions.map { it.permission }.toTypedArray())
            },
            onOpenSettings = ::openAppSettings,
            onDismiss = { activePermissionRequest = null },
        )
    }

    // QR hosting sheet — opens immediately when Receive is tapped and tracks live P2P status.
    if (showQrSheet && activeQrPayload != null) {
        val readyPayload = (p2pState as? P2pState.GroupReady)?.payload ?: activeQrPayload!!
        val qrBitmap = remember(readyPayload.encodeToQr()) {
            QrCodeGenerator.generate(readyPayload.encodeToQr())
        }
        val statusText = when (val s = p2pState) {
            is P2pState.CreatingGroup -> "Starting ${s.bandLabel} Wi-Fi Direct..."
            is P2pState.GroupReady -> "${s.bandLabel} Live · ${s.groupOwnerIp}"
            is P2pState.Error -> s.message
            else -> "Preparing Wi-Fi Direct..."
        }
        ModalBottomSheet(
            onDismissRequest = {
                showQrSheet = false
                if (pendingOffer == null && engineProgress.bytesTransferred == 0L) {
                    engineBridge.cancel()
                    activeQrPayload = null
                    activeQrBitmap = null
                    p2pController.disconnect()
                }
            },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = ZincPalette.Surface,
            contentColor = ZincPalette.LabelPrimary,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 24.dp)
                    .navigationBarsPadding(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Ready to Receive", style = MaterialTheme.typography.headlineMedium)
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (p2pState is P2pState.Error) ZincPalette.StatusRed else ZincPalette.LabelSecondary,
                    textAlign = TextAlign.Center,
                )
                Spacer(modifier = Modifier.height(22.dp))
                Surface(
                    color = Color.White,
                    shape = RoundedCornerShape(22.dp),
                ) {
                    Image(
                        bitmap = qrBitmap.asImageBitmap(),
                        contentDescription = "Pairing QR Code",
                        modifier = Modifier
                            .padding(16.dp)
                            .size(220.dp),
                    )
                }
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = readyPayload.networkName,
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                    color = ZincPalette.LabelSecondary,
                )
                Spacer(modifier = Modifier.height(24.dp))
                if (p2pState is P2pState.Error) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        MonochromeActionButton(
                            text = "Close",
                            primary = false,
                            onClick = {
                                showQrSheet = false
                                engineBridge.cancel()
                                activeQrPayload = null
                                activeQrBitmap = null
                                p2pController.disconnect()
                            },
                            modifier = Modifier.weight(1f),
                        )
                        MonochromeActionButton(
                            text = "Retry",
                            primary = true,
                            onClick = { p2pController.createReceiverGroup(readyPayload) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                } else {
                    MonochromeActionButton(
                        text = "Stop Hosting",
                        primary = false,
                        onClick = {
                            showQrSheet = false
                            engineBridge.cancel()
                            activeQrPayload = null
                            activeQrBitmap = null
                            p2pController.disconnect()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }

    // QR scanner sheet
    if (showScannerSheet) {
        ModalBottomSheet(
            onDismissRequest = { showScannerSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = ZincPalette.Surface,
            contentColor = ZincPalette.LabelPrimary,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 24.dp)
                    .navigationBarsPadding(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Scan Pairing Code", style = MaterialTheme.typography.titleLarge)
                    IconButton(onClick = { showScannerSheet = false }) {
                        Icon(ZincIcons.Close, contentDescription = "Close", tint = ZincPalette.LabelSecondary)
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color.Black),
                ) {
                    QrScannerView(
                        acceptQr = { PairingPayload.decodeFromQr(it) != null },
                    ) { raw ->
                        val parsed = PairingPayload.decodeFromQr(raw)
                        if (parsed != null) {
                            showScannerSheet = false
                            activeSessionKey = parsed.sessionKey
                            if (selectedFiles.isNotEmpty()) {
                                pendingAutoSend = true
                            }
                            if (peerTargets.none { it.name == parsed.networkName }) {
                                peerTargets = peerTargets + PeerTarget(
                                    id = parsed.networkName,
                                    name = parsed.networkName,
                                    ip = "192.168.49.1",
                                    port = parsed.port,
                                    sessionKey = parsed.sessionKey,
                                )
                            }
                            p2pController.joinGroup(parsed)
                        }
                    }
                    ScannerReticle(modifier = Modifier.fillMaxSize().padding(36.dp))
                }
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    "Align the receiver's QR code inside the frame.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ZincPalette.LabelSecondary,
                )
            }
        }
    }

    // Incoming transfer explicit consent sheet
    pendingOffer?.let { offer ->
        val totalSize = offer.files.sumOf { it.size.toLong() }
        ModalBottomSheet(
            onDismissRequest = { engineBridge.respondToOffer(false) },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = ZincPalette.Surface,
            contentColor = ZincPalette.LabelPrimary,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 24.dp)
                    .navigationBarsPadding(),
            ) {
                Text("Incoming Transfer", style = MaterialTheme.typography.headlineMedium)
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    "${offer.files.size} ${if (offer.files.size == 1) "file" else "files"} · ${formatBytes(totalSize)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ZincPalette.LabelSecondary,
                )
                Spacer(modifier = Modifier.height(16.dp))
                MonochromeCard(cornerRadius = 16.dp, backgroundColor = ZincPalette.SurfaceElevated) {
                    offer.files.take(5).forEachIndexed { idx, f ->
                        GroupedRow(
                            label = f.relativePath,
                            value = formatBytes(f.size.toLong()),
                            leadingIcon = ZincIcons.File,
                            showDivider = idx < offer.files.take(5).lastIndex,
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    "Encrypted with AES-256-GCM and verified with BLAKE3. No files are written until you accept.",
                    style = MaterialTheme.typography.labelMedium,
                    color = ZincPalette.LabelTertiary,
                )
                Spacer(modifier = Modifier.height(20.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    MonochromeActionButton(
                        text = "Decline",
                        primary = false,
                        onClick = { engineBridge.respondToOffer(false) },
                        modifier = Modifier.weight(1f),
                    )
                    MonochromeActionButton(
                        text = "Accept",
                        primary = true,
                        onClick = { engineBridge.respondToOffer(true) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

private fun resolvePeerIp(state: P2pState): String = when (state) {
    is P2pState.Connected -> state.groupOwnerIp
    is P2pState.GroupReady -> state.groupOwnerIp
    else -> "192.168.49.1"
}

@Composable
private fun TopNavigationBar(title: String, p2pState: P2pState) {
    val (statusLabel, dotColor) = when (p2pState) {
        is P2pState.Idle -> "Offline" to ZincPalette.LabelTertiary
        is P2pState.CreatingGroup -> "Starting" to ZincPalette.StatusAmber
        is P2pState.GroupReady -> "Hosting" to ZincPalette.StatusGreen
        is P2pState.Connecting -> "Pairing" to ZincPalette.StatusAmber
        is P2pState.Connected -> "Paired" to ZincPalette.StatusGreen
        is P2pState.Error -> "Error" to ZincPalette.StatusRed
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.displaySmall,
                color = ZincPalette.LabelPrimary,
            )
            Surface(
                shape = CircleShape,
                color = ZincPalette.Surface,
                border = BorderStroke(0.5.dp, ZincPalette.Hairline),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(dotColor),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = ZincPalette.LabelPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun TransferScreen(
    p2pState: P2pState,
    engineProgress: EngineProgress,
    selectedFiles: List<SelectedFile>,
    selectedFolderUri: Uri?,
    peerTargets: List<PeerTarget>,
    onSendClick: () -> Unit,
    onReceiveClick: () -> Unit,
    onPickFiles: () -> Unit,
    onClearFiles: () -> Unit,
    onSendFiles: () -> Unit,
    onPickFolder: () -> Unit,
    onSyncFolder: () -> Unit,
    onSendToAll: () -> Unit,
    onCancelTransfer: () -> Unit,
    onDismissProgress: () -> Unit,
    onDisconnect: () -> Unit,
    onShowQr: () -> Unit,
) {
    val radarActive = p2pState is P2pState.GroupReady ||
        p2pState is P2pState.CreatingGroup ||
        p2pState is P2pState.Connecting ||
        p2pState is P2pState.Connected ||
        engineProgress.active

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        // Hero monochrome AirDrop radar area
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp, bottom = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            MonochromeRadar(
                active = radarActive,
                centerIcon = ZincIcons.Wifi,
                modifier = Modifier.size(164.dp),
            )
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = when (p2pState) {
                    is P2pState.Idle -> "Ready to Share"
                    is P2pState.CreatingGroup -> "Creating ${p2pState.bandLabel} Link"
                    is P2pState.GroupReady -> "Waiting for Sender"
                    is P2pState.Connecting -> "Connecting to Peer"
                    is P2pState.Connected -> "Paired & Encrypted"
                    is P2pState.Error -> "Connection Failed"
                },
                style = MaterialTheme.typography.headlineMedium,
                color = ZincPalette.LabelPrimary,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = when (p2pState) {
                    is P2pState.Connected -> "${p2pState.networkName} · ${p2pState.groupOwnerIp}"
                    is P2pState.GroupReady -> "${p2pState.bandLabel} Direct · ${p2pState.payload.networkName}"
                    is P2pState.Error -> p2pState.message
                    else -> "Direct peer-to-peer. No internet or router."
                },
                style = MaterialTheme.typography.bodySmall,
                color = ZincPalette.LabelSecondary,
                textAlign = TextAlign.Center,
            )
            if (p2pState is P2pState.Connected || p2pState is P2pState.GroupReady) {
                Spacer(modifier = Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (p2pState is P2pState.GroupReady) {
                        TextButton(onClick = onShowQr) {
                            Text("Show QR", color = Color.White)
                        }
                    }
                    TextButton(onClick = onDisconnect) {
                        Text("Disconnect", color = ZincPalette.StatusRed)
                    }
                }
            }
        }

        // Primary monochrome action pair
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            MonochromeActionButton(
                text = "Send",
                icon = ZincIcons.ArrowUp,
                primary = true,
                onClick = if (selectedFiles.isNotEmpty() && p2pState is P2pState.Connected) onSendFiles else onSendClick,
                modifier = Modifier.weight(1f),
            )
            MonochromeActionButton(
                text = "Receive",
                icon = ZincIcons.ArrowDown,
                primary = false,
                onClick = onReceiveClick,
                modifier = Modifier.weight(1f),
            )
        }

        // Live transfer progress card
        AnimatedVisibility(
            visible = engineProgress.active || engineProgress.bytesTransferred > 0L || engineProgress.isError,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            val fraction by animateFloatAsState(
                targetValue = if (engineProgress.totalBytes > 0L) {
                    (engineProgress.bytesTransferred.toFloat() / engineProgress.totalBytes.toFloat())
                        .coerceIn(0f, 1f)
                } else {
                    0f
                },
                animationSpec = spring(stiffness = Spring.StiffnessLow),
                label = "txProgress",
            )
            MonochromeCard(cornerRadius = 16.dp) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = engineProgress.status,
                            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                            color = if (engineProgress.isError) ZincPalette.StatusRed else ZincPalette.LabelPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        if (engineProgress.active) {
                            TextButton(onClick = onCancelTransfer) {
                                Text("Stop", color = ZincPalette.StatusRed)
                            }
                        } else {
                            TextButton(onClick = onDismissProgress) {
                                Text("Done", color = ZincPalette.LabelSecondary)
                            }
                        }
                    }
                    if (engineProgress.totalBytes > 0L) {
                        Spacer(modifier = Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(CircleShape),
                            color = Color.White,
                            trackColor = ZincPalette.SurfaceMuted,
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "${formatBytes(engineProgress.bytesTransferred)} of ${formatBytes(engineProgress.totalBytes)}",
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            color = ZincPalette.LabelSecondary,
                        )
                    }
                }
            }
        }

        // Clean iOS-style grouped prepare section
        GroupedSection(title = "Prepare") {
            GroupedRow(
                label = if (selectedFiles.isEmpty()) "Select Files" else "${selectedFiles.size} Selected",
                value = if (selectedFiles.isEmpty()) null else formatBytes(selectedFiles.sumOf { it.sizeBytes }),
                leadingIcon = ZincIcons.File,
                showChevron = true,
                onClick = onPickFiles,
            )
            GroupedRow(
                label = "Sync Folder",
                value = if (selectedFolderUri == null) null else "Ready",
                leadingIcon = ZincIcons.Folder,
                showChevron = true,
                showDivider = false,
                onClick = if (selectedFolderUri == null) onPickFolder else onSyncFolder,
            )
        }

        // Expandable selected files tray
        AnimatedVisibility(
            visible = selectedFiles.isNotEmpty(),
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            GroupedSection(title = "Queue") {
                selectedFiles.take(6).forEachIndexed { idx, f ->
                    GroupedRow(
                        label = f.name,
                        value = formatBytes(f.sizeBytes),
                        leadingIcon = ZincIcons.File,
                        showDivider = idx < selectedFiles.take(6).lastIndex,
                    )
                }
                HorizontalDivider(thickness = 0.5.dp, color = ZincPalette.Hairline)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onClearFiles) {
                        Icon(
                            ZincIcons.Trash,
                            contentDescription = null,
                            tint = ZincPalette.LabelSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Clear", color = ZincPalette.LabelSecondary)
                    }
                    MonochromeActionButton(
                        text = if (p2pState is P2pState.Connected) "Send Now" else "Pair & Send",
                        primary = true,
                        enabled = !engineProgress.active,
                        onClick = onSendFiles,
                        modifier = Modifier.height(40.dp),
                    )
                }
            }
        }

        if (peerTargets.size > 1) {
            GroupedSection(title = "One-to-Many (${peerTargets.size} Peers)") {
                peerTargets.forEachIndexed { idx, peer ->
                    GroupedRow(
                        label = peer.name,
                        value = peer.status,
                        leadingIcon = ZincIcons.Sync,
                        showDivider = idx < peerTargets.lastIndex,
                    )
                }
                Box(modifier = Modifier.padding(12.dp)) {
                    MonochromeActionButton(
                        text = "Send to All Peers",
                        primary = true,
                        enabled = selectedFiles.isNotEmpty() && !engineProgress.active,
                        onClick = onSendToAll,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))
    }
}

@Composable
private fun SpeedScreen(
    streams: Int,
    chunkSizeMb: Int,
    encrypted: Boolean,
    localMode: Boolean,
    isRunning: Boolean,
    measuredMbps: Double?,
    progress: Float,
    statusText: String,
    sweepResults: List<StreamBenchmarkResult>,
    onModeChange: (Boolean) -> Unit,
    onStreamsChange: (Int) -> Unit,
    onChunkSizeChange: (Int) -> Unit,
    onEncryptedChange: (Boolean) -> Unit,
    onHostReceiver: () -> Unit,
    onRunTest: () -> Unit,
    onRunSweep: () -> Unit,
    onStopTest: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        MonochromeSegmentedControl(
            options = listOf(0, 1),
            selected = if (localMode) 0 else 1,
            label = { if (it == 0) "Local Benchmark" else "Wi-Fi Direct Peer" },
            onSelect = { onModeChange(it == 0) },
        )

        MonochromeCard(cornerRadius = 18.dp) {
            MonochromeSpeedGauge(
                mbPerSec = measuredMbps,
                progress = progress,
                statusText = statusText,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }

        GroupedSection(title = "Configuration") {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Parallel Streams", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(10.dp))
                MonochromeSegmentedControl(
                    options = listOf(1, 2, 4),
                    selected = streams,
                    label = { "$it ${if (it == 1) "stream" else "streams"}" },
                    onSelect = onStreamsChange,
                )
                Spacer(modifier = Modifier.height(18.dp))
                Text("Chunk Size", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(10.dp))
                MonochromeSegmentedControl(
                    options = listOf(1, 2, 4),
                    selected = chunkSizeMb,
                    label = { "$it MB" },
                    onSelect = onChunkSizeChange,
                )
            }
            HorizontalDivider(thickness = 0.5.dp, color = ZincPalette.Hairline)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(ZincIcons.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(10.dp))
                    Text("AES-256-GCM", style = MaterialTheme.typography.bodyMedium)
                }
                Switch(
                    checked = encrypted,
                    onCheckedChange = onEncryptedChange,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.Black,
                        checkedTrackColor = Color.White,
                        uncheckedThumbColor = ZincPalette.LabelSecondary,
                        uncheckedTrackColor = ZincPalette.SurfaceMuted,
                    ),
                )
            }
        }

        if (isRunning) {
            MonochromeActionButton(
                text = "Stop Benchmark",
                primary = false,
                onClick = onStopTest,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            if (localMode) {
                MonochromeActionButton(
                    text = "Run 64 MB Benchmark",
                    primary = true,
                    onClick = onRunTest,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    MonochromeActionButton(
                        text = "Host",
                        primary = false,
                        onClick = onHostReceiver,
                        modifier = Modifier.weight(1f),
                    )
                    MonochromeActionButton(
                        text = "Start Test",
                        primary = true,
                        onClick = onRunTest,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            MonochromeActionButton(
                text = "Compare 1, 2 & 4 Streams",
                primary = false,
                onClick = onRunSweep,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        AnimatedVisibility(visible = sweepResults.isNotEmpty()) {
            val peak = sweepResults.maxOfOrNull { it.mbPerSec }?.coerceAtLeast(1.0) ?: 1.0
            GroupedSection(title = "Benchmark Results") {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    sweepResults.forEach { res ->
                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    "${res.streams} ${if (res.streams == 1) "stream" else "streams"} · ${res.chunkSizeMb} MB",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Text(
                                    String.format(Locale.US, "%.1f MB/s", res.mbPerSec),
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontFeatureSettings = "tnum"
                                    ),
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            LinearProgressIndicator(
                                progress = { (res.mbPerSec / peak).toFloat().coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(CircleShape),
                                color = Color.White,
                                trackColor = ZincPalette.SurfaceMuted,
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))
    }
}

@Composable
private fun SettingsScreen(
    permissionRefresh: Int,
    streams: Int,
    chunkSizeMb: Int,
    encrypted: Boolean,
    onRequestPermission: (com.example.zincdrop.permissions.PermissionSpec) -> Unit,
) {
    val context = LocalContext.current
    val perms = remember(permissionRefresh) {
        PermissionHelper.requiredPermissions()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        GroupedSection(
            title = "Permissions",
            footer = "Permissions are requested only when you use a feature that needs them.",
        ) {
            perms.forEachIndexed { idx, spec ->
                val granted = remember(permissionRefresh, spec.permission) {
                    PermissionHelper.isGranted(context, spec.permission)
                }
                GroupedRow(
                    label = spec.title,
                    value = if (granted) "Allowed" else "Allow",
                    valueColor = if (granted) ZincPalette.StatusGreen else ZincPalette.LabelPrimary,
                    showChevron = !granted,
                    showDivider = idx < perms.lastIndex,
                    onClick = { onRequestPermission(spec) },
                )
            }
        }

        GroupedSection(title = "Transfer Engine") {
            GroupedRow("Runtime", value = "Rust · tokio + socket2", leadingIcon = ZincIcons.Chip)
            GroupedRow(
                "Encryption",
                value = if (encrypted) "AES-256-GCM" else "Disabled",
                leadingIcon = ZincIcons.Shield,
            )
            GroupedRow("Integrity", value = "BLAKE3", leadingIcon = ZincIcons.CheckCircle)
            GroupedRow("Boundary", value = "detachFd()", leadingIcon = ZincIcons.Bolt)
            GroupedRow("Active Profile", value = "$streams streams · $chunkSizeMb MB", leadingIcon = ZincIcons.Layers)
            GroupedRow("Small Files", value = "Packed < 256 KiB", leadingIcon = ZincIcons.Folder)
            GroupedRow("Resume", value = "Chunk Store", leadingIcon = ZincIcons.Sync, showDivider = false)
        }

        GroupedSection(title = "About") {
            GroupedRow("Version", value = BuildConfig.VERSION_NAME)
            GroupedRow("Protocol", value = "ZD1")
            GroupedRow("License", value = "Proprietary (Ask First)", showDivider = false)
        }

        Spacer(modifier = Modifier.height(20.dp))
    }
}

@Composable
private fun ScannerReticle(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val len = 28.dp.toPx()
        val stroke = 2.5.dp.toPx()
        val w = size.width
        val h = size.height
        val color = Color.White
        // Top-left
        drawLine(color, Offset(0f, 0f), Offset(len, 0f), stroke, StrokeCap.Round)
        drawLine(color, Offset(0f, 0f), Offset(0f, len), stroke, StrokeCap.Round)
        // Top-right
        drawLine(color, Offset(w, 0f), Offset(w - len, 0f), stroke, StrokeCap.Round)
        drawLine(color, Offset(w, 0f), Offset(w, len), stroke, StrokeCap.Round)
        // Bottom-left
        drawLine(color, Offset(0f, h), Offset(len, h), stroke, StrokeCap.Round)
        drawLine(color, Offset(0f, h), Offset(0f, h - len), stroke, StrokeCap.Round)
        // Bottom-right
        drawLine(color, Offset(w, h), Offset(w - len, h), stroke, StrokeCap.Round)
        drawLine(color, Offset(w, h), Offset(w, h - len), stroke, StrokeCap.Round)
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1_000_000_000L -> String.format(Locale.US, "%.2f GB", bytes / 1_000_000_000.0)
    bytes >= 1_000_000L -> String.format(Locale.US, "%.1f MB", bytes / 1_000_000.0)
    bytes >= 1_000L -> String.format(Locale.US, "%.1f KB", bytes / 1_000.0)
    else -> "$bytes B"
}
