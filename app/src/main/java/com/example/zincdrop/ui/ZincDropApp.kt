package com.example.zincdrop.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.zincdrop.BuildConfig
import com.example.zincdrop.engine.AppUpdater
import com.example.zincdrop.engine.EngineBridge
import com.example.zincdrop.engine.EngineProgress
import com.example.zincdrop.engine.TransferDirection
import com.example.zincdrop.engine.TransferHistoryItem
import com.example.zincdrop.engine.TransferHistoryStore
import com.example.zincdrop.engine.UpdateState
import com.example.zincdrop.model.PairingPayload
import com.example.zincdrop.p2p.NearbyPeer
import com.example.zincdrop.p2p.P2pState
import com.example.zincdrop.p2p.WifiDirectController
import com.example.zincdrop.permissions.PermissionHelper
import com.example.zincdrop.qr.QrCodeGenerator
import com.example.zincdrop.ui.theme.ZincPalette
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale

private enum class ZincTab(val label: String, val icon: ImageVector) {
    Share("Share", ZincIcons.Wifi),
    History("History", ZincIcons.History),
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
    val historyStore = remember { TransferHistoryStore(context) }
    val appUpdater = remember { AppUpdater(context) }
    val p2pController = remember { WifiDirectController(context) }
    val engineBridge = remember { EngineBridge(context, historyStore) }

    val p2pState by p2pController.state.collectAsState()
    val nearbyPeers by p2pController.nearbyPeers.collectAsState()
    val isDiscovering by p2pController.isDiscovering.collectAsState()
    val engineProgress by engineBridge.progress.collectAsState()
    val pendingOffer by engineBridge.pendingOffer.collectAsState()
    val pendingPinRequest by engineBridge.pendingPinRequest.collectAsState()
    val updateState by appUpdater.state.collectAsState()
    val historyItems by historyStore.history.collectAsState()
    val deviceName by historyStore.deviceName.collectAsState()
    val turboMode by historyStore.turboMode.collectAsState()
    val pinEnabled by historyStore.pinEnabled.collectAsState()
    val securityPin by historyStore.securityPin.collectAsState()
    val saveLocationUri by historyStore.saveLocationUri.collectAsState()
    val saveLocationLabel by historyStore.saveLocationLabel.collectAsState()
    val updateToken by historyStore.updateToken.collectAsState()

    val streams = if (turboMode) 2 else 1
    val chunkSizeMb = if (turboMode) 2 else 1

    var currentTab by remember { mutableStateOf(ZincTab.Share) }
    var permissionRefresh by remember { mutableIntStateOf(0) }
    var activePermissionRequest by remember { mutableStateOf<PermissionRequestContext?>(null) }
    var deniedAnyPermission by remember { mutableStateOf(false) }

    var showScannerSheet by remember { mutableStateOf(false) }
    var showNearbySheet by remember { mutableStateOf(false) }
    var showConnectChoiceSheet by remember { mutableStateOf(false) }
    var scannerTorch by remember { mutableStateOf(false) }
    var showQrSheet by remember { mutableStateOf(false) }
    var showSendPickerSheet by remember { mutableStateOf(false) }
    var showPasteCodeDialog by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var showSetPinDialog by remember { mutableStateOf(false) }
    var showSaveLocationDialog by remember { mutableStateOf(false) }
    var showUpdateSheet by remember { mutableStateOf(false) }
    var showUpdateTokenDialog by remember { mutableStateOf(false) }

    var pastedCodeInput by remember { mutableStateOf("") }
    var renameInput by remember(deviceName) { mutableStateOf(deviceName) }
    var pinSetupInput by remember(securityPin) { mutableStateOf(securityPin) }
    var senderPinInput by remember(pendingPinRequest) { mutableStateOf("") }
    var tokenInput by remember(updateToken) { mutableStateOf(updateToken) }

    var pendingAutoSend by remember { mutableStateOf(false) }
    var pendingAutoFolderUri by remember { mutableStateOf<Uri?>(null) }
    var activeQrPayload by remember { mutableStateOf<PairingPayload?>(null) }
    var activeSessionKey by remember { mutableStateOf<ByteArray?>(null) }
    var selectedFiles by remember { mutableStateOf<List<SelectedFile>>(emptyList()) }
    var selectedFolderUri by remember { mutableStateOf<Uri?>(null) }

    DisposableEffect(p2pController) {
        onDispose {
            engineBridge.cancel()
            p2pController.close()
        }
    }

    // Hide the QR sheet cleanly when an incoming transfer prompt or payload arrives.
    LaunchedEffect(pendingOffer, engineProgress.active) {
        if (pendingOffer != null || (engineProgress.isHosting && engineProgress.active)) {
            showQrSheet = false
        }
    }

    fun resolvePeerIp(state: P2pState): String = when (state) {
        is P2pState.Connected -> state.groupOwnerIp
        is P2pState.GroupReady -> state.groupOwnerIp
        else -> "192.168.49.1"
    }

    fun launchQueuedSend(peerIp: String, key: ByteArray) {
        val (localIp, localIface) = p2pController.localP2pBinding()
        val folder = pendingAutoFolderUri ?: selectedFolderUri
        if (selectedFiles.isNotEmpty()) {
            val batch = selectedFiles
            scope.launch {
                val res = engineBridge.sendFiles(
                    peerAddr = peerIp,
                    port = PairingPayload.DEFAULT_PORT,
                    localBindIp = localIp,
                    localBindIface = localIface,
                    sessionKey = key,
                    files = batch.map { Triple(it.uri, it.name, it.sizeBytes) },
                    streams = streams,
                    chunkSizeMb = chunkSizeMb,
                )
                if (res.isSuccess) {
                    selectedFiles = emptyList()
                }
            }
        } else if (folder != null) {
            pendingAutoFolderUri = null
            scope.launch {
                val res = engineBridge.syncFolder(
                    peerAddr = peerIp,
                    port = PairingPayload.DEFAULT_PORT,
                    localBindIp = localIp,
                    localBindIface = localIface,
                    sessionKey = key,
                    treeUri = folder,
                    streams = streams,
                    chunkSizeMb = chunkSizeMb,
                )
                if (res.isSuccess) {
                    selectedFolderUri = null
                }
            }
        }
    }

    // Auto-start queued send as soon as pairing finishes (QR OR Nearby Device tap).
    LaunchedEffect(p2pState) {
        val state = p2pState
        if (pendingAutoSend && state is P2pState.Connected) {
            pendingAutoSend = false
            val key = activeSessionKey ?: activeQrPayload?.sessionKey ?: ByteArray(0)
            launchQueuedSend(state.groupOwnerIp, key)
        }
    }

    BackHandler(
        enabled = activePermissionRequest != null ||
            showNearbySheet ||
            showConnectChoiceSheet ||
            showScannerSheet ||
            showQrSheet ||
            showSendPickerSheet ||
            showUpdateSheet ||
            currentTab != ZincTab.Share
    ) {
        when {
            activePermissionRequest != null -> activePermissionRequest = null
            showConnectChoiceSheet -> showConnectChoiceSheet = false
            showNearbySheet -> {
                showNearbySheet = false
                p2pController.stopNearbyDiscovery()
            }
            showSendPickerSheet -> showSendPickerSheet = false
            showUpdateSheet -> showUpdateSheet = false
            showScannerSheet -> {
                scannerTorch = false
                showScannerSheet = false
            }
            showQrSheet -> showQrSheet = false
            currentTab != ZincTab.Share -> currentTab = ZincTab.Share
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

    fun queryUriMetadata(uri: Uri): SelectedFile {
        var name = "file"
        var size = 0L
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: "file"
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
            }
        }
        return SelectedFile(uri, name, size.coerceAtLeast(0L))
    }

    val mediaPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(50)
    ) { uris ->
        if (uris.isNotEmpty()) {
            val added = uris.map(::queryUriMetadata)
            val existingUris = selectedFiles.map { it.uri }.toSet()
            selectedFiles = selectedFiles + added.filterNot { it.uri in existingUris }
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            val added = uris.map(::queryUriMetadata)
            val existingUris = selectedFiles.map { it.uri }.toSet()
            selectedFiles = selectedFiles + added.filterNot { it.uri in existingUris }
        }
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            selectedFolderUri = treeUri
        }
    }

    val saveLocationPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching {
                context.contentResolver.takePersistableUriPermission(treeUri, flags)
            }
            historyStore.setSaveLocation(treeUri)
            Toast.makeText(
                context,
                "Save location updated",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    val localApkPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            appUpdater.prepareLocalApk(uri)
        }
    }

    fun startReceiveFlow() {
        requirePermissions(
            title = "Ready to Receive?",
            subtitle = "Allow direct Wi-Fi access so nearby phones can discover or scan you with no internet.",
        ) {
            if (p2pState is P2pState.GroupReady || engineProgress.isHosting) {
                // Already hosting: let the user manage Show QR or Stop cleanly without an automatic popup.
                return@requirePermissions
            }
            val payload = PairingPayload.generateRandom()
            activeQrPayload = payload
            activeSessionKey = payload.sessionKey
            showQrSheet = false
            p2pController.createReceiverGroup(
                payload = payload,
                deviceName = deviceName,
                pinRequired = pinEnabled && securityPin.length >= 4,
            )
            if (!engineProgress.isHosting) {
                scope.launch {
                    engineBridge.hostReceivingSession(
                        port = payload.port,
                        sessionKey = payload.sessionKey,
                        streams = streams,
                        chunkSizeMb = chunkSizeMb,
                    )
                }
            }
        }
    }

    fun stopHostingForSend(): Boolean {
        val wasHosting = engineProgress.isHosting || p2pState is P2pState.GroupReady
        if (wasHosting) {
            engineBridge.cancel()
            showQrSheet = false
            activeQrPayload = null
            activeSessionKey = null
            p2pController.disconnect()
        }
        return wasHosting
    }

    fun startScanFlow() {
        requirePermissions(
            title = "Scan to Connect",
            subtitle = "Camera scans the receiver's QR code, and Wi-Fi Direct joins securely in one step.",
            includeCamera = true,
        ) {
            stopHostingForSend()
            showConnectChoiceSheet = false
            scannerTorch = false
            showScannerSheet = true
        }
    }

    fun startNearbySearchFlow() {
        requirePermissions(
            title = "Find Nearby Devices",
            subtitle = "Allow direct Wi-Fi access to discover nearby ZincDrop phones without scanning a QR code.",
            includeCamera = false,
        ) {
            val stoppedGroup = stopHostingForSend()
            showConnectChoiceSheet = false
            showNearbySheet = true
            if (stoppedGroup) {
                scope.launch {
                    kotlinx.coroutines.delay(350L)
                    if (showNearbySheet) {
                        p2pController.startNearbyDiscovery()
                    }
                }
            } else {
                p2pController.startNearbyDiscovery()
            }
        }
    }

    fun applyPairingCode(raw: String): Boolean {
        val parsed = PairingPayload.decodeFromQr(raw) ?: return false
        scannerTorch = false
        showScannerSheet = false
        showPasteCodeDialog = false
        activeQrPayload = parsed
        activeSessionKey = parsed.sessionKey
        if (selectedFiles.isNotEmpty() || selectedFolderUri != null) {
            pendingAutoSend = true
        }
        p2pController.joinGroup(parsed)
        return true
    }

    fun triggerSendOrPair() {
        val connected = p2pState as? P2pState.Connected
        when {
            connected != null && (selectedFiles.isNotEmpty() || selectedFolderUri != null) -> {
                val key = activeSessionKey ?: activeQrPayload?.sessionKey ?: ByteArray(0)
                launchQueuedSend(connected.groupOwnerIp, key)
            }
            selectedFiles.isNotEmpty() || selectedFolderUri != null -> {
                pendingAutoSend = true
                showConnectChoiceSheet = true
            }
            else -> showSendPickerSheet = true
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ZincPalette.Canvas),
    ) {
        MinimalStarfieldBackground(modifier = Modifier.fillMaxSize())

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            TopNavigationBar(
                title = when (currentTab) {
                    ZincTab.Share -> "ZincDrop"
                    ZincTab.History -> "History"
                    ZincTab.Settings -> "Settings"
                },
                p2pState = p2pState,
                isHosting = engineProgress.isHosting,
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
                    ZincTab.Share -> ShareScreen(
                        deviceName = deviceName,
                        pinEnabled = pinEnabled && securityPin.length >= 4,
                        p2pState = p2pState,
                        engineProgress = engineProgress,
                        selectedFiles = selectedFiles,
                        selectedFolderUri = selectedFolderUri,
                        onSendClick = ::triggerSendOrPair,
                        onReceiveClick = ::startReceiveFlow,
                        onPickMedia = {
                            mediaPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                            )
                        },
                        onPickFiles = { filePickerLauncher.launch(arrayOf("*/*")) },
                        onPickFolder = { folderPickerLauncher.launch(null) },
                        onRemoveFile = { file -> selectedFiles = selectedFiles.filterNot { it.uri == file.uri } },
                        onClearFiles = {
                            selectedFiles = emptyList()
                            selectedFolderUri = null
                            pendingAutoFolderUri = null
                            pendingAutoSend = false
                        },
                        onSyncFolder = {
                            val folder = selectedFolderUri
                            if (folder != null && p2pState is P2pState.Connected) {
                                val key = activeSessionKey ?: activeQrPayload?.sessionKey ?: ByteArray(0)
                                launchQueuedSend(resolvePeerIp(p2pState), key)
                            } else {
                                pendingAutoSend = true
                                pendingAutoFolderUri = folder
                                showConnectChoiceSheet = true
                            }
                        },
                        onCancelTransfer = { engineBridge.cancel() },
                        onDismissProgress = { engineBridge.clearStatus() },
                        onOpenLastSaved = { item ->
                            TransferHistoryStore.openHistoryItem(context, item)
                        },
                        onDisconnect = {
                            pendingAutoSend = false
                            pendingAutoFolderUri = null
                            engineBridge.cancel()
                            showQrSheet = false
                            activeQrPayload = null
                            activeSessionKey = null
                            p2pController.disconnect()
                        },
                        onShowQr = {
                            if (activeQrPayload != null) {
                                showQrSheet = true
                            }
                        },
                    )

                    ZincTab.History -> HistoryScreen(
                        items = historyItems,
                        saveLocationLabel = saveLocationLabel,
                        onOpenItem = { item -> TransferHistoryStore.openHistoryItem(context, item) },
                        onClear = { historyStore.clearHistory() },
                    )

                    ZincTab.Settings -> SettingsScreen(
                        deviceName = deviceName,
                        saveLocationLabel = saveLocationLabel,
                        turboMode = turboMode,
                        pinEnabled = pinEnabled,
                        hasPin = securityPin.length >= 4,
                        updateState = updateState,
                        permissionRefresh = permissionRefresh,
                        onEditDeviceName = {
                            renameInput = deviceName
                            showRenameDialog = true
                        },
                        onChangeSaveLocation = {
                            if (saveLocationUri != null) {
                                showSaveLocationDialog = true
                            } else {
                                saveLocationPickerLauncher.launch(null)
                            }
                        },
                        onOpenUpdate = {
                            showUpdateSheet = true
                            if (updateState !is UpdateState.Downloading && updateState !is UpdateState.ReadyToInstall) {
                                scope.launch { appUpdater.checkForUpdates(updateToken) }
                            }
                        },
                        onTurboModeChange = { historyStore.setTurboMode(it) },
                        onPinToggle = { enabled ->
                            if (enabled && securityPin.length < 4) {
                                pinSetupInput = ""
                                showSetPinDialog = true
                            } else {
                                historyStore.setSecurityPin(securityPin, enabled)
                                p2pController.updateAdvertisingMetadata(
                                    deviceName,
                                    enabled && securityPin.length >= 4,
                                )
                            }
                        },
                        onEditPin = {
                            pinSetupInput = securityPin
                            showSetPinDialog = true
                        },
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
    }

    // Just-in-time permission bottom sheet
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

    // Quick share picker sheet when user taps Send without pre-selecting files
    if (showSendPickerSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSendPickerSheet = false },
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
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text("Choose What to Send", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "Select files or connect directly to a receiver nearby or via QR.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ZincPalette.LabelSecondary,
                )
                MonochromeCard(cornerRadius = 16.dp, backgroundColor = ZincPalette.SurfaceElevated) {
                    GroupedRow(
                        label = "Photos & Videos",
                        leadingIcon = ZincIcons.Photo,
                        showChevron = true,
                        onClick = {
                            showSendPickerSheet = false
                            mediaPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                            )
                        },
                    )
                    GroupedRow(
                        label = "Files & Documents",
                        leadingIcon = ZincIcons.File,
                        showChevron = true,
                        onClick = {
                            showSendPickerSheet = false
                            filePickerLauncher.launch(arrayOf("*/*"))
                        },
                    )
                    GroupedRow(
                        label = "Folder",
                        leadingIcon = ZincIcons.Folder,
                        showChevron = true,
                        showDivider = p2pState !is P2pState.Connected,
                        onClick = {
                            showSendPickerSheet = false
                            folderPickerLauncher.launch(null)
                        },
                    )
                    if (p2pState !is P2pState.Connected) {
                        GroupedRow(
                            label = "Search Nearby Devices (No QR)",
                            leadingIcon = ZincIcons.Wifi,
                            showChevron = true,
                            onClick = {
                                showSendPickerSheet = false
                                startNearbySearchFlow()
                            },
                        )
                        GroupedRow(
                            label = "Scan Receiver QR Code",
                            leadingIcon = ZincIcons.Bolt,
                            showChevron = true,
                            showDivider = false,
                            onClick = {
                                showSendPickerSheet = false
                                startScanFlow()
                            },
                        )
                    }
                }
            }
        }
    }

    // Two-option connection sheet (Nearby Device Search OR QR Scan)
    if (showConnectChoiceSheet) {
        ModalBottomSheet(
            onDismissRequest = { showConnectChoiceSheet = false },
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
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text("Connect to Receiver", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "Choose how to connect. Ask the other phone to tap Receive first.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ZincPalette.LabelSecondary,
                )
                MonochromeCard(cornerRadius = 16.dp, backgroundColor = ZincPalette.SurfaceElevated) {
                    GroupedRow(
                        label = "Search Nearby Devices",
                        subtitle = "Find by device name without scanning a QR code",
                        leadingIcon = ZincIcons.Wifi,
                        showChevron = true,
                        onClick = { startNearbySearchFlow() },
                    )
                    GroupedRow(
                        label = "Scan QR Code",
                        subtitle = "Fast instant camera pairing",
                        leadingIcon = ZincIcons.Bolt,
                        showChevron = true,
                        showDivider = false,
                        onClick = { startScanFlow() },
                    )
                }
            }
        }
    }

    // Nearby devices discovery sheet (no QR required)
    if (showNearbySheet) {
        ModalBottomSheet(
            onDismissRequest = {
                showNearbySheet = false
                p2pController.stopNearbyDiscovery()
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Nearby Devices", style = MaterialTheme.typography.headlineMedium)
                    TextButton(onClick = { p2pController.startNearbyDiscovery() }) {
                        Text("Refresh", color = Color.White)
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = if (isDiscovering) {
                        "Ask the receiver to tap Receive on their phone. Tap a name below to connect."
                    } else {
                        "Discovery paused."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = ZincPalette.LabelSecondary,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(16.dp))

                if (nearbyPeers.isEmpty()) {
                    MonochromeCard(
                        cornerRadius = 16.dp,
                        backgroundColor = ZincPalette.SurfaceElevated,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 28.dp, horizontal = 16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            MonochromeRadar(
                                active = isDiscovering,
                                centerIcon = ZincIcons.Wifi,
                                modifier = Modifier.size(96.dp),
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                "Searching nearby phones...",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                "Make sure Wi-Fi is on and the receiver is hosting.",
                                style = MaterialTheme.typography.bodySmall,
                                color = ZincPalette.LabelSecondary,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                } else {
                    MonochromeCard(
                        cornerRadius = 16.dp,
                        backgroundColor = ZincPalette.SurfaceElevated,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        nearbyPeers.forEachIndexed { idx, peer ->
                            GroupedRow(
                                label = peer.deviceName,
                                subtitle = if (peer.pinRequired) "Tap to connect · PIN required" else "Tap to connect",
                                value = "Connect",
                                valueColor = Color.White,
                                leadingIcon = if (peer.pinRequired) ZincIcons.Lock else ZincIcons.Wifi,
                                showChevron = true,
                                showDivider = idx < nearbyPeers.lastIndex,
                                onClick = {
                                    showNearbySheet = false
                                    activeSessionKey = ByteArray(0) // Signals X25519 ECDH in Rust
                                    activeQrPayload = null
                                    if (selectedFiles.isNotEmpty() || selectedFolderUri != null) {
                                        pendingAutoSend = true
                                    }
                                    p2pController.connectToNearbyPeer(peer)
                                },
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                TextButton(
                    onClick = {
                        showNearbySheet = false
                        p2pController.stopNearbyDiscovery()
                        startScanFlow()
                    }
                ) {
                    Text("Scan QR Code Instead", color = ZincPalette.LabelSecondary)
                }
            }
        }
    }

    // QR hosting sheet
    if (showQrSheet && activeQrPayload != null) {
        val readyPayload = (p2pState as? P2pState.GroupReady)?.payload ?: activeQrPayload!!
        val encodedPayload = readyPayload.encodeToQr()
        val qrBitmap = remember(encodedPayload) {
            QrCodeGenerator.generate(encodedPayload)
        }
        val statusText = when (val s = p2pState) {
            is P2pState.CreatingGroup -> "Starting ${s.bandLabel} Wi-Fi Direct..."
            is P2pState.GroupReady -> "Visible nearby as $deviceName · ${s.bandLabel} Ready"
            is P2pState.Error -> s.message
            else -> "Preparing Wi-Fi Direct..."
        }
        ModalBottomSheet(
            onDismissRequest = { showQrSheet = false },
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
                if (pinEnabled && securityPin.length >= 4) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Surface(
                        shape = CircleShape,
                        color = ZincPalette.SurfaceElevated,
                        border = BorderStroke(0.5.dp, ZincPalette.Hairline),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                ZincIcons.Lock,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Security PIN: $securityPin",
                                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                                color = Color.White,
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(18.dp))
                Surface(
                    color = Color.White,
                    shape = RoundedCornerShape(22.dp),
                ) {
                    Image(
                        bitmap = qrBitmap.asImageBitmap(),
                        contentDescription = "Pairing QR Code",
                        modifier = Modifier
                            .padding(16.dp)
                            .size(216.dp),
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                TextButton(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("ZincDrop Pairing", encodedPayload))
                        Toast.makeText(context, "Pairing code copied", Toast.LENGTH_SHORT).show()
                    }
                ) {
                    Text(
                        "${readyPayload.networkName} · Copy Code",
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                        color = ZincPalette.LabelSecondary,
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                if (p2pState is P2pState.Error) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        MonochromeActionButton(
                            text = "Stop",
                            primary = false,
                            onClick = {
                                showQrSheet = false
                                engineBridge.cancel()
                                activeQrPayload = null
                                activeSessionKey = null
                                p2pController.disconnect()
                            },
                            modifier = Modifier.weight(1f),
                        )
                        MonochromeActionButton(
                            text = "Retry",
                            primary = true,
                            onClick = {
                                p2pController.createReceiverGroup(
                                    readyPayload,
                                    deviceName,
                                    pinEnabled && securityPin.length >= 4,
                                )
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        MonochromeActionButton(
                            text = "Stop",
                            primary = false,
                            onClick = {
                                showQrSheet = false
                                engineBridge.cancel()
                                activeQrPayload = null
                                activeSessionKey = null
                                p2pController.disconnect()
                            },
                            modifier = Modifier.weight(1f),
                        )
                        MonochromeActionButton(
                            text = "Keep Open",
                            primary = true,
                            onClick = { showQrSheet = false },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }

    // QR scanner sheet with Torch + Paste Code fallback
    if (showScannerSheet) {
        ModalBottomSheet(
            onDismissRequest = {
                scannerTorch = false
                showScannerSheet = false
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Scan Pairing Code", style = MaterialTheme.typography.titleLarge)
                    Row {
                        IconButton(onClick = { scannerTorch = !scannerTorch }) {
                            Icon(
                                ZincIcons.Flashlight,
                                contentDescription = "Toggle Flash",
                                tint = if (scannerTorch) Color.White else ZincPalette.LabelSecondary,
                            )
                        }
                        IconButton(
                            onClick = {
                                scannerTorch = false
                                showScannerSheet = false
                            }
                        ) {
                            Icon(ZincIcons.Close, contentDescription = "Close", tint = ZincPalette.LabelSecondary)
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color.Black),
                ) {
                    QrScannerView(
                        torchEnabled = scannerTorch,
                        acceptQr = { PairingPayload.decodeFromQr(it) != null },
                    ) { raw ->
                        applyPairingCode(raw)
                    }
                    ScannerReticle(modifier = Modifier.fillMaxSize().padding(36.dp))
                }
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    "Point your camera at the receiver's QR code.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ZincPalette.LabelSecondary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    TextButton(
                        onClick = {
                            scannerTorch = false
                            showScannerSheet = false
                            startNearbySearchFlow()
                        }
                    ) {
                        Text("Search Nearby", color = ZincPalette.LabelSecondary)
                    }
                    TextButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            val clipText = cm?.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
                            if (clipText.isNotBlank() && applyPairingCode(clipText)) {
                                Toast.makeText(context, "Connecting with pairing code...", Toast.LENGTH_SHORT).show()
                            } else {
                                pastedCodeInput = clipText
                                showPasteCodeDialog = true
                            }
                        }
                    ) {
                        Text("Enter Code", color = ZincPalette.LabelPrimary)
                    }
                }
            }
        }
    }

    // Manual / pasted pairing code dialog
    if (showPasteCodeDialog) {
        AlertDialog(
            onDismissRequest = { showPasteCodeDialog = false },
            containerColor = ZincPalette.SurfaceElevated,
            titleContentColor = ZincPalette.LabelPrimary,
            textContentColor = ZincPalette.LabelSecondary,
            title = { Text("Enter Pairing Code") },
            text = {
                OutlinedTextField(
                    value = pastedCodeInput,
                    onValueChange = { pastedCodeInput = it },
                    label = { Text("ZD1|...") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color.White,
                        unfocusedBorderColor = ZincPalette.Hairline,
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (!applyPairingCode(pastedCodeInput)) {
                            Toast.makeText(context, "Invalid pairing code", Toast.LENGTH_SHORT).show()
                        }
                    }
                ) {
                    Text("Connect", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { showPasteCodeDialog = false }) {
                    Text("Cancel", color = ZincPalette.LabelSecondary)
                }
            },
        )
    }

    // Edit device name dialog
    if (showRenameDialog) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            containerColor = ZincPalette.SurfaceElevated,
            titleContentColor = ZincPalette.LabelPrimary,
            title = { Text("Device Name") },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = Color.White,
                        unfocusedBorderColor = ZincPalette.Hairline,
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        historyStore.setDeviceName(renameInput)
                        p2pController.updateAdvertisingMetadata(
                            historyStore.deviceName.value,
                            pinEnabled && securityPin.length >= 4,
                        )
                        showRenameDialog = false
                    }
                ) {
                    Text("Save", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) {
                    Text("Cancel", color = ZincPalette.LabelSecondary)
                }
            },
        )
    }

    // Configure optional receiver Security PIN (Settings)
    if (showSetPinDialog) {
        AlertDialog(
            onDismissRequest = { showSetPinDialog = false },
            containerColor = ZincPalette.SurfaceElevated,
            titleContentColor = ZincPalette.LabelPrimary,
            textContentColor = ZincPalette.LabelSecondary,
            title = { Text("Security PIN") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Senders must enter this 4 to 6 digit PIN before you receive any file prompt.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = pinSetupInput,
                        onValueChange = { raw ->
                            pinSetupInput = raw.filter { it.isDigit() }.take(6)
                        },
                        label = { Text("4 to 6 digits") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Color.White,
                            unfocusedBorderColor = ZincPalette.Hairline,
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                        ),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = pinSetupInput.length >= 4,
                    onClick = {
                        historyStore.setSecurityPin(pinSetupInput, enabled = true)
                        p2pController.updateAdvertisingMetadata(deviceName, pinRequired = true)
                        showSetPinDialog = false
                    },
                ) {
                    Text(
                        "Enable PIN",
                        color = if (pinSetupInput.length >= 4) Color.White else ZincPalette.LabelTertiary,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showSetPinDialog = false }) {
                    Text("Cancel", color = ZincPalette.LabelSecondary)
                }
            },
        )
    }

    // Sender runtime prompt when receiver enforces a Security PIN
    pendingPinRequest?.let {
        AlertDialog(
            onDismissRequest = { engineBridge.submitPin(null) },
            containerColor = ZincPalette.SurfaceElevated,
            titleContentColor = ZincPalette.LabelPrimary,
            textContentColor = ZincPalette.LabelSecondary,
            title = { Text("Enter Receiver PIN") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "This receiver is PIN protected. Enter the PIN shown on their screen.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = senderPinInput,
                        onValueChange = { raw ->
                            senderPinInput = raw.filter { it.isDigit() }.take(6)
                        },
                        label = { Text("Security PIN") },
                        singleLine = true,
                        visualTransformation = VisualTransformation { text ->
                            TransformedText(
                                AnnotatedString("•".repeat(text.length)),
                                OffsetMapping.Identity,
                            )
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Color.White,
                            unfocusedBorderColor = ZincPalette.Hairline,
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                        ),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = senderPinInput.length >= 4,
                    onClick = { engineBridge.submitPin(senderPinInput) },
                ) {
                    Text(
                        "Verify & Send",
                        color = if (senderPinInput.length >= 4) Color.White else ZincPalette.LabelTertiary,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { engineBridge.submitPin(null) }) {
                    Text("Cancel", color = ZincPalette.LabelSecondary)
                }
            },
        )
    }

    // Save location dialog when a custom folder is currently active
    if (showSaveLocationDialog) {
        AlertDialog(
            onDismissRequest = { showSaveLocationDialog = false },
            containerColor = ZincPalette.SurfaceElevated,
            titleContentColor = ZincPalette.LabelPrimary,
            textContentColor = ZincPalette.LabelSecondary,
            title = { Text("Save Location") },
            text = {
                Text(
                    "Currently saving received files to $saveLocationLabel.",
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showSaveLocationDialog = false
                        saveLocationPickerLauncher.launch(null)
                    }
                ) {
                    Text("Choose Folder", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        historyStore.setSaveLocation(null)
                        showSaveLocationDialog = false
                    }
                ) {
                    Text("Reset Default", color = ZincPalette.LabelSecondary)
                }
            },
        )
    }

    // In-app Software Update sheet
    if (showUpdateSheet) {
        ModalBottomSheet(
            onDismissRequest = { showUpdateSheet = false },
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
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text("Software Update", style = MaterialTheme.typography.headlineMedium)
                        Text(
                            "Installed: v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
                            style = MaterialTheme.typography.bodySmall,
                            color = ZincPalette.LabelSecondary,
                        )
                    }
                    IconButton(onClick = { showUpdateSheet = false }) {
                        Icon(ZincIcons.Close, contentDescription = "Close", tint = ZincPalette.LabelSecondary)
                    }
                }

                MonochromeCard(cornerRadius = 16.dp, backgroundColor = ZincPalette.SurfaceElevated) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        when (val st = updateState) {
                            is UpdateState.Idle, is UpdateState.Checking -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Icon(ZincIcons.Sync, contentDescription = null, modifier = Modifier.size(20.dp))
                                    Column {
                                        Text("Checking for updates...", style = MaterialTheme.typography.titleMedium)
                                        Text(
                                            "Looking up latest release for ${BuildConfig.GITHUB_REPO}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = ZincPalette.LabelSecondary,
                                        )
                                    }
                                }
                            }
                            is UpdateState.UpToDate -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Icon(
                                        ZincIcons.CheckCircle,
                                        contentDescription = null,
                                        tint = ZincPalette.StatusGreen,
                                        modifier = Modifier.size(22.dp),
                                    )
                                    Column {
                                        Text("ZincDrop is up to date", style = MaterialTheme.typography.titleMedium)
                                        Text(
                                            "v${st.versionName} (Build ${st.versionCode}) is the latest version.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = ZincPalette.LabelSecondary,
                                        )
                                    }
                                }
                            }
                            is UpdateState.Available -> {
                                val rel = st.release
                                Text("Update Available: v${rel.versionName}", style = MaterialTheme.typography.titleLarge)
                                Text(
                                    "Build ${rel.versionCode} · ${formatBytes(rel.apkSizeBytes)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ZincPalette.LabelSecondary,
                                )
                                if (rel.releaseNotes.isNotBlank()) {
                                    Text(
                                        rel.releaseNotes.take(220),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = ZincPalette.LabelSecondary,
                                        maxLines = 4,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                MonochromeActionButton(
                                    text = "Download & Install",
                                    primary = true,
                                    onClick = { scope.launch { appUpdater.downloadAndVerify(rel, updateToken) } },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            is UpdateState.Downloading -> {
                                Text(
                                    "Downloading Update · ${st.percent}%",
                                    style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                                )
                                LinearProgressIndicator(
                                    progress = { (st.percent / 100f).coerceIn(0f, 1f) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(4.dp)
                                        .clip(CircleShape),
                                    color = Color.White,
                                    trackColor = ZincPalette.SurfaceMuted,
                                )
                                if (st.totalBytes > 0L) {
                                    Text(
                                        "${formatBytes(st.downloadedBytes)} of ${formatBytes(st.totalBytes)}",
                                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                                        color = ZincPalette.LabelSecondary,
                                    )
                                }
                            }
                            is UpdateState.ReadyToInstall -> {
                                Text("Ready to Install v${st.versionName}", style = MaterialTheme.typography.titleLarge)
                                Text(
                                    text = buildString {
                                        append(if (st.sha256Verified) "SHA-256 verified · " else "")
                                        append(
                                            if (st.signatureMatchesInstalled) {
                                                "App data preserved during update."
                                            } else {
                                                "New release signing key detected: if Android blocks upgrade, uninstall old dev build once."
                                            }
                                        )
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (st.signatureMatchesInstalled) ZincPalette.StatusGreen else ZincPalette.StatusAmber,
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                MonochromeActionButton(
                                    text = if (appUpdater.canRequestPackageInstalls()) "Install Now" else "Allow Installs & Continue",
                                    primary = true,
                                    onClick = {
                                        if (!appUpdater.canRequestPackageInstalls()) {
                                            appUpdater.openInstallPermissionSettings()
                                        } else {
                                            appUpdater.launchInstaller(st.apkFile)
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            is UpdateState.NeedsAuthOrLocalApk -> {
                                Text("Private Release Access Needed", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "This repository is private. Add a read-only GitHub token to update directly, or install an APK file downloaded from Releases.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ZincPalette.LabelSecondary,
                                )
                                MonochromeActionButton(
                                    text = "Set GitHub Token",
                                    primary = true,
                                    onClick = { showUpdateTokenDialog = true },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                            is UpdateState.Error -> {
                                Text("Update Check Failed", style = MaterialTheme.typography.titleMedium, color = ZincPalette.StatusRed)
                                Text(st.message, style = MaterialTheme.typography.bodySmall, color = ZincPalette.LabelSecondary)
                                MonochromeActionButton(
                                    text = "Try Again",
                                    primary = true,
                                    onClick = { scope.launch { appUpdater.checkForUpdates(updateToken) } },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    MonochromeSecondaryPill(
                        text = "Install APK File",
                        icon = ZincIcons.File,
                        onClick = {
                            localApkPickerLauncher.launch(
                                arrayOf("application/vnd.android.package-archive", "*/*")
                            )
                        },
                        modifier = Modifier.weight(1f),
                    )
                    MonochromeSecondaryPill(
                        text = if (updateToken.isNotBlank()) "Update Token" else "Add Token",
                        icon = ZincIcons.Lock,
                        onClick = { showUpdateTokenDialog = true },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }

    if (showUpdateTokenDialog) {
        AlertDialog(
            onDismissRequest = { showUpdateTokenDialog = false },
            containerColor = ZincPalette.SurfaceElevated,
            titleContentColor = ZincPalette.LabelPrimary,
            textContentColor = ZincPalette.LabelSecondary,
            title = { Text("GitHub Releases Token") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Optional read-only token used only for private repository updates.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = tokenInput,
                        onValueChange = { tokenInput = it },
                        label = { Text("github_pat_...") },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Color.White,
                            unfocusedBorderColor = ZincPalette.Hairline,
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                        ),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        historyStore.setUpdateToken(tokenInput)
                        showUpdateTokenDialog = false
                        if (showUpdateSheet) {
                            scope.launch { appUpdater.checkForUpdates(tokenInput) }
                        }
                    }
                ) {
                    Text("Save & Check", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { showUpdateTokenDialog = false }) {
                    Text("Cancel", color = ZincPalette.LabelSecondary)
                }
            },
        )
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
                            label = f.relativePath.substringAfterLast('/'),
                            value = formatBytes(f.size.toLong()),
                            leadingIcon = ZincIcons.File,
                            showDivider = idx < offer.files.take(5).lastIndex,
                        )
                    }
                    if (offer.files.size > 5) {
                        HorizontalDivider(thickness = 0.5.dp, color = ZincPalette.Hairline)
                        Text(
                            text = "+ ${offer.files.size - 5} more file(s)",
                            style = MaterialTheme.typography.labelMedium,
                            color = ZincPalette.LabelSecondary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    "Encrypted & integrity-verified. Saved to $saveLocationLabel after you accept.",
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

@Composable
private fun TopNavigationBar(
    title: String,
    p2pState: P2pState,
    isHosting: Boolean,
) {
    val (statusLabel, dotColor) = when (p2pState) {
        is P2pState.Idle -> if (isHosting) "Listening" to ZincPalette.StatusAmber else "Offline" to ZincPalette.LabelTertiary
        is P2pState.CreatingGroup -> "Starting" to ZincPalette.StatusAmber
        is P2pState.GroupReady -> "Ready" to ZincPalette.StatusGreen
        is P2pState.Connecting -> "Pairing" to ZincPalette.StatusAmber
        is P2pState.Connected -> "Connected" to ZincPalette.StatusGreen
        is P2pState.Error -> "Offline" to ZincPalette.StatusRed
    }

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

@Composable
private fun ShareScreen(
    deviceName: String,
    pinEnabled: Boolean,
    p2pState: P2pState,
    engineProgress: EngineProgress,
    selectedFiles: List<SelectedFile>,
    selectedFolderUri: Uri?,
    onSendClick: () -> Unit,
    onReceiveClick: () -> Unit,
    onPickMedia: () -> Unit,
    onPickFiles: () -> Unit,
    onPickFolder: () -> Unit,
    onRemoveFile: (SelectedFile) -> Unit,
    onClearFiles: () -> Unit,
    onSyncFolder: () -> Unit,
    onCancelTransfer: () -> Unit,
    onDismissProgress: () -> Unit,
    onOpenLastSaved: (TransferHistoryItem) -> Unit,
    onDisconnect: () -> Unit,
    onShowQr: () -> Unit,
) {
    val radarActive = p2pState is P2pState.GroupReady ||
        p2pState is P2pState.CreatingGroup ||
        p2pState is P2pState.Connecting ||
        p2pState is P2pState.Connected ||
        engineProgress.active ||
        engineProgress.isHosting

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, bottom = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            MonochromeRadar(
                active = radarActive,
                centerIcon = ZincIcons.Wifi,
                modifier = Modifier.size(152.dp),
            )
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = when (p2pState) {
                    is P2pState.Idle -> "Ready to Share"
                    is P2pState.CreatingGroup -> "Starting ${p2pState.bandLabel} Link"
                    is P2pState.GroupReady -> "Ready to Receive"
                    is P2pState.Connecting -> "Connecting to ${p2pState.networkName}"
                    is P2pState.Connected -> "Connected to ${p2pState.networkName}"
                    is P2pState.Error -> "Connection Issue"
                },
                style = MaterialTheme.typography.headlineMedium,
                color = ZincPalette.LabelPrimary,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = when (p2pState) {
                    is P2pState.Connected -> "Paired directly · Send as many files as you want"
                    is P2pState.GroupReady -> {
                        val pinNote = if (pinEnabled) " · PIN Active" else ""
                        "Visible as $deviceName$pinNote · Staying online"
                    }
                    is P2pState.Error -> p2pState.message
                    else -> "$deviceName · Search nearby or scan QR"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (p2pState is P2pState.Error) ZincPalette.StatusRed else ZincPalette.LabelSecondary,
                textAlign = TextAlign.Center,
            )
            if (p2pState is P2pState.Connected ||
                p2pState is P2pState.Connecting ||
                p2pState is P2pState.CreatingGroup ||
                p2pState is P2pState.Error
            ) {
                Spacer(modifier = Modifier.height(4.dp))
                TextButton(onClick = onDisconnect) {
                    Text(
                        text = when {
                            p2pState is P2pState.Connecting || p2pState is P2pState.CreatingGroup -> "Cancel"
                            p2pState is P2pState.Error -> "Dismiss"
                            else -> "Disconnect"
                        },
                        color = if (p2pState is P2pState.Error) ZincPalette.LabelSecondary else ZincPalette.StatusRed,
                    )
                }
            }
        }

        // Primary monochrome action pair
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            MonochromeActionButton(
                text = when {
                    selectedFiles.isNotEmpty() && p2pState is P2pState.Connected -> "Send Now"
                    selectedFiles.isNotEmpty() -> "Pair & Send"
                    else -> "Send"
                },
                icon = ZincIcons.ArrowUp,
                primary = true,
                enabled = !engineProgress.active,
                onClick = onSendClick,
                modifier = Modifier.weight(1f),
            )
            val isReceiving = p2pState is P2pState.GroupReady || engineProgress.isHosting
            MonochromeActionButton(
                text = if (isReceiving) "Receiving" else "Receive",
                icon = ZincIcons.ArrowDown,
                primary = false,
                enabled = !engineProgress.active && !isReceiving,
                onClick = onReceiveClick,
                modifier = Modifier.weight(1f),
            )
        }

        // Symmetric centered options while receiving (optional Show QR or Stop Receiving)
        if (p2pState is P2pState.GroupReady || engineProgress.isHosting) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                MonochromeSecondaryPill(
                    text = "Show QR Code",
                    icon = ZincIcons.Bolt,
                    onClick = onShowQr,
                    modifier = Modifier.weight(1f),
                )
                MonochromeSecondaryPill(
                    text = "Stop Receiving",
                    icon = ZincIcons.Close,
                    accentColor = ZincPalette.StatusRed,
                    onClick = onDisconnect,
                    modifier = Modifier.weight(1f),
                )
            }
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
                            Row {
                                val saved = engineProgress.lastSavedItem
                                if (saved != null && saved.direction == TransferDirection.RECEIVED && !engineProgress.isError) {
                                    TextButton(onClick = { onOpenLastSaved(saved) }) {
                                        Text("Open", color = Color.White)
                                    }
                                }
                                TextButton(onClick = onDismissProgress) {
                                    Text("Done", color = ZincPalette.LabelSecondary)
                                }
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

        // Quick user-friendly file pickers
        GroupedSection(title = "Share Content") {
            GroupedRow(
                label = "Photos & Videos",
                leadingIcon = ZincIcons.Photo,
                showChevron = true,
                onClick = onPickMedia,
            )
            GroupedRow(
                label = if (selectedFiles.isEmpty()) "Files & Documents" else "${selectedFiles.size} Files Queued",
                value = if (selectedFiles.isEmpty()) null else formatBytes(selectedFiles.sumOf { it.sizeBytes }),
                leadingIcon = ZincIcons.File,
                showChevron = true,
                onClick = onPickFiles,
            )
            GroupedRow(
                label = "Folder",
                value = if (selectedFolderUri == null) null else "Tap to Send",
                leadingIcon = ZincIcons.Folder,
                showChevron = true,
                showDivider = false,
                onClick = if (selectedFolderUri == null) onPickFolder else onSyncFolder,
            )
        }

        // Expandable selected files queue
        AnimatedVisibility(
            visible = selectedFiles.isNotEmpty() || selectedFolderUri != null,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            GroupedSection(title = "Ready to Send") {
                selectedFiles.take(6).forEachIndexed { idx, file ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            ZincIcons.File,
                            contentDescription = null,
                            tint = ZincPalette.LabelPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = file.name,
                                style = MaterialTheme.typography.bodyMedium,
                                color = ZincPalette.LabelPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = formatBytes(file.sizeBytes),
                                style = MaterialTheme.typography.labelMedium,
                                color = ZincPalette.LabelSecondary,
                            )
                        }
                        IconButton(onClick = { onRemoveFile(file) }) {
                            Icon(
                                ZincIcons.Close,
                                contentDescription = "Remove",
                                tint = ZincPalette.LabelSecondary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    if (idx < selectedFiles.take(6).lastIndex) {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 46.dp),
                            thickness = 0.5.dp,
                            color = ZincPalette.Hairline,
                        )
                    }
                }
                if (selectedFiles.size > 6) {
                    Text(
                        text = "+ ${selectedFiles.size - 6} more file(s)",
                        style = MaterialTheme.typography.labelMedium,
                        color = ZincPalette.LabelSecondary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }
                if (selectedFolderUri != null) {
                    GroupedRow(
                        label = "Selected Folder",
                        value = "Ready",
                        leadingIcon = ZincIcons.Folder,
                        showDivider = false,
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
                        text = if (p2pState is P2pState.Connected) "Send Now" else "Connect & Send",
                        primary = true,
                        enabled = !engineProgress.active,
                        onClick = onSendClick,
                        modifier = Modifier.height(40.dp),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))
    }
}

@Composable
private fun HistoryScreen(
    items: List<TransferHistoryItem>,
    saveLocationLabel: String,
    onOpenItem: (TransferHistoryItem) -> Unit,
    onClear: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (items.isEmpty()) {
            Spacer(modifier = Modifier.height(64.dp))
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(
                    modifier = Modifier.size(60.dp),
                    shape = CircleShape,
                    color = ZincPalette.SurfaceElevated,
                    border = BorderStroke(0.5.dp, ZincPalette.Hairline),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = ZincIcons.History,
                            contentDescription = null,
                            tint = ZincPalette.LabelSecondary,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
                Text("No Transfers Yet", style = MaterialTheme.typography.titleLarge)
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    "Sent and received files appear here.\nReceived files are saved to $saveLocationLabel.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ZincPalette.LabelSecondary,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "RECENT TRANSFERS",
                    style = MaterialTheme.typography.labelSmall,
                    color = ZincPalette.LabelSecondary,
                    modifier = Modifier.padding(start = 16.dp),
                )
                TextButton(onClick = onClear) {
                    Text("Clear", color = ZincPalette.LabelSecondary)
                }
            }
            MonochromeCard(cornerRadius = 16.dp) {
                items.forEachIndexed { idx, item ->
                    val title = if (item.fileCount > 1) {
                        "${item.primaryName} + ${item.fileCount - 1} more"
                    } else {
                        item.primaryName
                    }
                    val dirLabel = if (item.direction == TransferDirection.RECEIVED) "Received" else "Sent"
                    val timeLabel = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                        .format(Date(item.timestampMs))
                    val sub = String.format(
                        Locale.US,
                        "%s · %s · %.1f MB/s · %s",
                        dirLabel,
                        formatBytes(item.totalBytes),
                        item.mbPerSec,
                        timeLabel,
                    )
                    GroupedRow(
                        label = title,
                        subtitle = sub,
                        value = if (item.direction == TransferDirection.RECEIVED) "Open" else null,
                        valueColor = ZincPalette.LabelPrimary,
                        leadingIcon = if (item.direction == TransferDirection.RECEIVED) {
                            ZincIcons.ArrowDown
                        } else {
                            ZincIcons.ArrowUp
                        },
                        showChevron = item.direction == TransferDirection.RECEIVED,
                        showDivider = idx < items.lastIndex,
                        onClick = if (item.direction == TransferDirection.RECEIVED) {
                            { onOpenItem(item) }
                        } else {
                            null
                        },
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(20.dp))
    }
}

@Composable
private fun SettingsScreen(
    deviceName: String,
    saveLocationLabel: String,
    turboMode: Boolean,
    pinEnabled: Boolean,
    hasPin: Boolean,
    updateState: UpdateState,
    permissionRefresh: Int,
    onEditDeviceName: () -> Unit,
    onChangeSaveLocation: () -> Unit,
    onOpenUpdate: () -> Unit,
    onTurboModeChange: (Boolean) -> Unit,
    onPinToggle: (Boolean) -> Unit,
    onEditPin: () -> Unit,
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
        GroupedSection(title = "Device") {
            GroupedRow(
                label = "Device Name",
                value = deviceName,
                showChevron = true,
                onClick = onEditDeviceName,
            )
            GroupedRow(
                label = "Save Location",
                value = saveLocationLabel,
                leadingIcon = ZincIcons.Folder,
                showChevron = true,
                showDivider = false,
                onClick = onChangeSaveLocation,
            )
        }

        GroupedSection(
            title = "Security",
            footer = "When PIN protection is on, senders must enter your PIN before connecting or sending files.",
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(ZincIcons.Lock, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text("Require Security PIN", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            if (pinEnabled && hasPin) "PIN check active for transfers" else "Optional extra verification",
                            style = MaterialTheme.typography.labelMedium,
                            color = ZincPalette.LabelSecondary,
                        )
                    }
                }
                Switch(
                    checked = pinEnabled && hasPin,
                    onCheckedChange = onPinToggle,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.Black,
                        checkedTrackColor = Color.White,
                        uncheckedThumbColor = ZincPalette.LabelSecondary,
                        uncheckedTrackColor = ZincPalette.SurfaceMuted,
                    ),
                )
            }
            HorizontalDivider(thickness = 0.5.dp, color = ZincPalette.Hairline)
            GroupedRow(
                label = if (hasPin) "Change Transfer PIN" else "Set Transfer PIN",
                value = if (hasPin) "••••" else "None",
                leadingIcon = ZincIcons.Shield,
                showChevron = true,
                onClick = onEditPin,
            )
            GroupedRow(
                label = "Encryption & Integrity",
                value = "Always On",
                valueColor = ZincPalette.StatusGreen,
                leadingIcon = ZincIcons.CheckCircle,
                showDivider = false,
            )
        }

        GroupedSection(
            title = "Transfer",
            footer = "Turbo mode uses parallel encrypted streams for maximum speed over 5 GHz Wi-Fi Direct.",
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(ZincIcons.Bolt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text("Turbo Multi-Stream", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            if (turboMode) "Fastest throughput" else "Single-stream compatibility",
                            style = MaterialTheme.typography.labelMedium,
                            color = ZincPalette.LabelSecondary,
                        )
                    }
                }
                Switch(
                    checked = turboMode,
                    onCheckedChange = onTurboModeChange,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.Black,
                        checkedTrackColor = Color.White,
                        uncheckedThumbColor = ZincPalette.LabelSecondary,
                        uncheckedTrackColor = ZincPalette.SurfaceMuted,
                    ),
                )
            }
        }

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

        GroupedSection(title = "About") {
            GroupedRow(
                label = "Software Update",
                value = when (updateState) {
                    is UpdateState.Available -> "v${updateState.release.versionName} Ready"
                    is UpdateState.ReadyToInstall -> "Install v${updateState.versionName}"
                    is UpdateState.Downloading -> "${updateState.percent}%"
                    is UpdateState.UpToDate -> "Up to date"
                    else -> "Check"
                },
                valueColor = if (updateState is UpdateState.Available || updateState is UpdateState.ReadyToInstall) {
                    ZincPalette.StatusGreen
                } else {
                    ZincPalette.LabelSecondary
                },
                leadingIcon = ZincIcons.Sync,
                showChevron = true,
                onClick = onOpenUpdate,
            )
            GroupedRow("App", value = "ZincDrop")
            GroupedRow(
                "Version",
                value = "v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
                showDivider = false,
            )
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
        drawLine(color, Offset(0f, 0f), Offset(len, 0f), stroke, StrokeCap.Round)
        drawLine(color, Offset(0f, 0f), Offset(0f, len), stroke, StrokeCap.Round)
        drawLine(color, Offset(w, 0f), Offset(w - len, 0f), stroke, StrokeCap.Round)
        drawLine(color, Offset(w, 0f), Offset(w, len), stroke, StrokeCap.Round)
        drawLine(color, Offset(0f, h), Offset(len, h), stroke, StrokeCap.Round)
        drawLine(color, Offset(0f, h), Offset(0f, h - len), stroke, StrokeCap.Round)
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
