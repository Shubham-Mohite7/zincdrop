package com.example.zincdrop.ui

import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.zincdrop.engine.EngineBridge
import com.example.zincdrop.engine.EngineProgress
import com.example.zincdrop.engine.PeerTarget
import com.example.zincdrop.engine.StreamBenchmarkResult
import com.example.zincdrop.model.PairingPayload
import com.example.zincdrop.p2p.P2pState
import com.example.zincdrop.p2p.WifiDirectController
import com.example.zincdrop.permissions.PermissionHelper
import com.example.zincdrop.qr.QrCodeGenerator
import com.example.zincdrop.ui.theme.ZincGreen
import com.example.zincdrop.ui.theme.ZincOrange
import com.example.zincdrop.ui.theme.ZincRed
import kotlinx.coroutines.launch
import java.util.Locale

private enum class ZincTab(val label: String, val icon: ImageVector) {
    Transfer("Transfer", Icons.Rounded.Wifi),
    Speed("Speed", Icons.Rounded.Speed),
    Engine("Engine", Icons.Rounded.Tune),
}

private data class SelectedFile(
    val uri: Uri,
    val name: String,
    val sizeBytes: Long,
)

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
    var permissionTick by remember { mutableIntStateOf(0) }
    var deniedPermissionNote by remember { mutableStateOf<String?>(null) }

    var showScanner by remember { mutableStateOf(false) }
    var activeQrPayload by remember { mutableStateOf<PairingPayload?>(null) }
    var activeQrBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var activeSessionKey by remember { mutableStateOf<ByteArray?>(null) }
    var selectedFiles by remember { mutableStateOf<List<SelectedFile>>(emptyList()) }

    var streams by remember { mutableIntStateOf(2) }
    var chunkSizeMb by remember { mutableIntStateOf(2) }
    var encrypted by remember { mutableStateOf(true) }
    var sweepResults by remember { mutableStateOf<List<StreamBenchmarkResult>>(emptyList()) }
    var peerTargets by remember { mutableStateOf<List<PeerTarget>>(emptyList()) }
    var selectedFolderUri by remember { mutableStateOf<Uri?>(null) }

    val missingPermissions = remember(permissionTick) {
        PermissionHelper.missingPermissions(context)
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        permissionTick++
        val denied = results.filterValues { !it }.keys
        deniedPermissionNote = if (denied.isNotEmpty()) {
            "Some permissions were denied. Tap Allow next to each item when you need that feature."
        } else {
            null
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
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

    val folderPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        selectedFolderUri = treeUri
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            TopHeader(p2pState = p2pState)

            AnimatedContent(
                targetState = currentTab,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                modifier = Modifier.weight(1f),
                label = "tabContent",
            ) { tab ->
                when (tab) {
                    ZincTab.Transfer -> TransferScreen(
                        p2pState = p2pState,
                        engineProgress = engineProgress,
                        missingPermissions = missingPermissions.map { it.title to it.rationale },
                        deniedNote = deniedPermissionNote,
                        onRequestPermissions = {
                            permissionLauncher.launch(
                                missingPermissions.map { it.permission }.toTypedArray()
                            )
                        },
                        onStartReceive = {
                            val payload = PairingPayload.generateRandom()
                            activeQrPayload = payload
                            activeSessionKey = payload.sessionKey
                            activeQrBitmap = QrCodeGenerator.generate(payload.encodeToQr())
                            p2pController.createReceiverGroup(payload)
                            scope.launch {
                                engineBridge.receiveFiles(
                                    port = payload.port,
                                    sessionKey = payload.sessionKey,
                                    streams = streams,
                                    chunkSizeMb = chunkSizeMb,
                                )
                            }
                        },
                        onOpenScanner = { showScanner = true },
                        onPickFiles = { filePickerLauncher.launch(arrayOf("*/*")) },
                        onSendFiles = {
                            val key = activeSessionKey ?: activeQrPayload?.sessionKey
                            val peerIp = when (val s = p2pState) {
                                is P2pState.Connected -> s.groupOwnerIp
                                is P2pState.GroupReady -> s.groupOwnerIp
                                else -> "192.168.49.1"
                            }
                            if (key != null && selectedFiles.isNotEmpty()) {
                                scope.launch {
                                    engineBridge.sendFiles(
                                        peerAddr = peerIp,
                                        port = PairingPayload.DEFAULT_PORT,
                                        sessionKey = key,
                                        files = selectedFiles.map { Triple(it.uri, it.name, it.sizeBytes) },
                                        streams = streams,
                                        chunkSizeMb = chunkSizeMb,
                                    )
                                }
                            }
                        },
                        onCancelTransfer = { engineBridge.cancel() },
                        onDisconnect = {
                            engineBridge.cancel()
                            activeQrPayload = null
                            activeQrBitmap = null
                            activeSessionKey = null
                            p2pController.disconnect()
                        },
                        selectedFiles = selectedFiles,
                        onClearFiles = { selectedFiles = emptyList() },
                        selectedFolderUri = selectedFolderUri,
                        onPickFolder = { folderPickerLauncher.launch(null) },
                        onSyncFolder = {
                            val key = activeSessionKey ?: activeQrPayload?.sessionKey
                            val folder = selectedFolderUri
                            val peerIp = when (val s = p2pState) {
                                is P2pState.Connected -> s.groupOwnerIp
                                is P2pState.GroupReady -> s.groupOwnerIp
                                else -> "192.168.49.1"
                            }
                            if (key != null && folder != null) {
                                scope.launch {
                                    engineBridge.syncFolder(
                                        peerAddr = peerIp,
                                        port = PairingPayload.DEFAULT_PORT,
                                        sessionKey = key,
                                        treeUri = folder,
                                        streams = streams,
                                        chunkSizeMb = chunkSizeMb,
                                    )
                                }
                            }
                        },
                        peerTargets = peerTargets,
                        onSendToAllPeers = {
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
                    )

                    ZincTab.Speed -> SpeedTestScreen(
                        p2pState = p2pState,
                        streams = streams,
                        chunkSizeMb = chunkSizeMb,
                        encrypted = encrypted,
                        measuredMbps = engineProgress.mbPerSec.takeIf { it > 0.0 },
                        progress = if (engineProgress.totalBytes > 0L) {
                            (engineProgress.bytesTransferred.toFloat() / engineProgress.totalBytes.toFloat()).coerceIn(0f, 1f)
                        } else if (engineProgress.active) 0.1f else 0f,
                        statusText = engineProgress.status,
                        sweepResults = sweepResults,
                        onStreamsChange = { streams = it },
                        onChunkSizeChange = { chunkSizeMb = it },
                        onEncryptedChange = { encrypted = it },
                        onRunServer = {
                            val key = activeSessionKey ?: PairingPayload.generateRandom().sessionKey.also { activeSessionKey = it }
                            scope.launch {
                                engineBridge.hostSpeedTest(
                                    port = PairingPayload.DEFAULT_PORT,
                                    sessionKey = key,
                                    streams = streams,
                                    chunkSizeMb = chunkSizeMb,
                                    encrypted = encrypted,
                                )
                            }
                        },
                        onRunClient = {
                            val key = activeSessionKey ?: PairingPayload.generateRandom().sessionKey.also { activeSessionKey = it }
                            val peerIp = when (val s = p2pState) {
                                is P2pState.Connected -> s.groupOwnerIp
                                is P2pState.GroupReady -> s.groupOwnerIp
                                else -> "192.168.49.1"
                            }
                            scope.launch {
                                engineBridge.runSpeedTest(
                                    peerAddr = peerIp,
                                    port = PairingPayload.DEFAULT_PORT,
                                    sessionKey = key,
                                    totalMb = 64L,
                                    streams = streams,
                                    chunkSizeMb = chunkSizeMb,
                                    encrypted = encrypted,
                                )
                            }
                        },
                        onRunSweep = {
                            val key = activeSessionKey ?: PairingPayload.generateRandom().sessionKey.also { activeSessionKey = it }
                            val peerIp = when (val s = p2pState) {
                                is P2pState.Connected -> s.groupOwnerIp
                                is P2pState.GroupReady -> s.groupOwnerIp
                                else -> "192.168.49.1"
                            }
                            sweepResults = emptyList()
                            scope.launch {
                                engineBridge.runStreamSweep(
                                    peerAddr = peerIp,
                                    port = PairingPayload.DEFAULT_PORT,
                                    sessionKey = key,
                                    totalMb = 32L,
                                    chunkSizeMb = chunkSizeMb,
                                    encrypted = encrypted,
                                ) { item ->
                                    sweepResults = sweepResults + item
                                }
                            }
                        },
                    )

                    ZincTab.Engine -> EngineScreen(
                        streams = streams,
                        chunkSizeMb = chunkSizeMb,
                        encrypted = encrypted,
                    )
                }
            }

            Spacer(modifier = Modifier.height(84.dp))
        }

        FloatingPillNav(
            currentTab = currentTab,
            onSelect = { currentTab = it },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 24.dp, vertical = 14.dp),
        )
    }

    if (activeQrPayload != null && activeQrBitmap != null && p2pState is P2pState.GroupReady) {
        val ready = p2pState as P2pState.GroupReady
        AlertDialog(
            onDismissRequest = {
                activeQrPayload = null
                activeQrBitmap = null
                p2pController.disconnect()
            },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(28.dp),
            title = {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    Text("Ready to Receive", style = MaterialTheme.typography.titleLarge)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "${ready.bandLabel} Direct  |  ${ready.payload.networkName}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    Surface(
                        color = Color.White,
                        shape = RoundedCornerShape(20.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Image(
                            bitmap = activeQrBitmap!!.asImageBitmap(),
                            contentDescription = "Pairing QR Code",
                            modifier = Modifier
                                .padding(14.dp)
                                .size(220.dp),
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        "Scan this QR code on the sending phone. No router or internet required.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    activeQrPayload = null
                    activeQrBitmap = null
                    p2pController.disconnect()
                }) {
                    Text("Stop Hosting")
                }
            },
        )
    }

    if (showScanner) {
        AlertDialog(
            onDismissRequest = { showScanner = false },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(28.dp),
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Scan Pairing QR", style = MaterialTheme.typography.titleLarge)
                    IconButton(onClick = { showScanner = false }) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close scanner")
                    }
                }
            },
            text = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color.Black),
                ) {
                    QrScannerView { raw ->
                        val parsed = PairingPayload.decodeFromQr(raw)
                        if (parsed != null) {
                            showScanner = false
                            activeSessionKey = parsed.sessionKey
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
                }
            },
            confirmButton = {
                TextButton(onClick = { showScanner = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    pendingOffer?.let { offer ->
        val totalSize = offer.files.sumOf { it.size.toLong() }
        AlertDialog(
            onDismissRequest = { engineBridge.respondToOffer(false) },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(28.dp),
            title = {
                Text("Incoming Transfer", style = MaterialTheme.typography.titleLarge)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "${offer.files.size} file(s)  |  ${formatBytes(totalSize)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    offer.files.take(6).forEach { f ->
                        Text(
                            "${f.relativePath} (${formatBytes(f.size.toLong())})",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        "No files are written until you accept. All chunks are encrypted with AES-256-GCM and verified with BLAKE3.",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { engineBridge.respondToOffer(false) }) {
                    Text("Decline", color = ZincRed)
                }
            },
            confirmButton = {
                Button(
                    onClick = { engineBridge.respondToOffer(true) },
                    shape = CircleShape,
                ) {
                    Text("Accept")
                }
            },
        )
    }
}

@Composable
private fun TopHeader(p2pState: P2pState) {
    val (label, dotColor) = when (p2pState) {
        is P2pState.Idle -> "Offline Ready" to MaterialTheme.colorScheme.onSurfaceVariant
        is P2pState.CreatingGroup -> "Starting ${p2pState.bandLabel}" to ZincOrange
        is P2pState.GroupReady -> "${p2pState.bandLabel} Ready" to ZincGreen
        is P2pState.Connecting -> "Connecting" to ZincOrange
        is P2pState.Connected -> "Connected" to ZincGreen
        is P2pState.Error -> "Issue" to ZincRed
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = "ZincDrop",
            style = MaterialTheme.typography.displaySmall,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = CircleShape,
            border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

@Composable
private fun TransferScreen(
    p2pState: P2pState,
    engineProgress: EngineProgress,
    missingPermissions: List<Pair<String, String>>,
    deniedNote: String?,
    onRequestPermissions: () -> Unit,
    onStartReceive: () -> Unit,
    onOpenScanner: () -> Unit,
    onPickFiles: () -> Unit,
    onSendFiles: () -> Unit,
    onCancelTransfer: () -> Unit,
    onDisconnect: () -> Unit,
    selectedFiles: List<SelectedFile>,
    onClearFiles: () -> Unit,
    selectedFolderUri: Uri?,
    onPickFolder: () -> Unit,
    onSyncFolder: () -> Unit,
    peerTargets: List<PeerTarget>,
    onSendToAllPeers: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            HeroActionCard(
                title = "Receive",
                subtitle = "Create 5 GHz QR",
                icon = Icons.Rounded.ArrowDownward,
                accent = ZincGreen,
                onClick = onStartReceive,
                modifier = Modifier.weight(1f),
            )
            HeroActionCard(
                title = "Send",
                subtitle = "Scan peer QR",
                icon = Icons.Rounded.ArrowUpward,
                accent = MaterialTheme.colorScheme.primary,
                onClick = onOpenScanner,
                modifier = Modifier.weight(1f),
            )
        }

        if (p2pState is P2pState.Connected || p2pState is P2pState.Error) {
            AppleCard {
                when (p2pState) {
                    is P2pState.Connected -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Paired over Wi-Fi Direct", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "Peer ${p2pState.groupOwnerIp}  |  ${p2pState.networkName}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(onClick = onDisconnect) {
                                Text("Disconnect", color = ZincRed)
                            }
                        }
                    }
                    is P2pState.Error -> {
                        Text("Connection issue", style = MaterialTheme.typography.titleMedium, color = ZincRed)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(p2pState.message, style = MaterialTheme.typography.bodyMedium)
                    }
                    else -> Unit
                }
            }
        }

        AppleCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Files to Send", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (selectedFiles.isEmpty()) "Select one or more files using Android SAF"
                        else "${selectedFiles.size} selected  |  ${formatBytes(selectedFiles.sumOf { it.sizeBytes })}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Button(
                    onClick = onPickFiles,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                ) {
                    Text("Choose")
                }
            }
            if (selectedFiles.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                Spacer(modifier = Modifier.height(8.dp))
                selectedFiles.take(5).forEach { f ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Rounded.InsertDriveFile,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            f.name,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            formatBytes(f.sizeBytes),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onClearFiles) {
                        Text("Clear")
                    }
                    Button(
                        onClick = onSendFiles,
                        shape = CircleShape,
                        enabled = !engineProgress.active,
                    ) {
                        Text("Send Selected")
                    }
                }
            }
        }

        if (engineProgress.active || engineProgress.bytesTransferred > 0L) {
            AppleCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        engineProgress.status,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    if (engineProgress.active) {
                        TextButton(onClick = onCancelTransfer) {
                            Text("Stop", color = ZincRed)
                        }
                    }
                }
                if (engineProgress.totalBytes > 0L) {
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = {
                            (engineProgress.bytesTransferred.toFloat() / engineProgress.totalBytes.toFloat()).coerceIn(0f, 1f)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(CircleShape),
                    )
                }
            }
        }

        AppleCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Folder Sync", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (selectedFolderUri == null) "Pick a folder to sync with relative paths"
                        else "Folder selected and ready",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onPickFolder, shape = CircleShape) {
                        Text("Pick")
                    }
                    if (selectedFolderUri != null) {
                        Button(onClick = onSyncFolder, shape = CircleShape, enabled = !engineProgress.active) {
                            Text("Sync")
                        }
                    }
                }
            }
        }

        if (peerTargets.size > 1) {
            AppleCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("One-to-Many (${peerTargets.size} peers)", style = MaterialTheme.typography.titleMedium)
                    Button(
                        onClick = onSendToAllPeers,
                        shape = CircleShape,
                        enabled = selectedFiles.isNotEmpty() && !engineProgress.active,
                    ) {
                        Text("Send All")
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                peerTargets.forEach { peer ->
                    InfoRow(peer.name, peer.status)
                }
            }
        }

        if (missingPermissions.isNotEmpty()) {
            AppleCard {
                Text("Permissions", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    deniedNote ?: "Each permission below is requested only for direct phone-to-phone transfers.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (deniedNote != null) ZincRed else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(10.dp))
                missingPermissions.forEachIndexed { idx, (title, rationale) ->
                    Column(modifier = Modifier.padding(vertical = 4.dp)) {
                        Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            rationale,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (idx < missingPermissions.lastIndex) {
                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 6.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Button(
                    onClick = onRequestPermissions,
                    modifier = Modifier.fillMaxWidth(),
                    shape = CircleShape,
                ) {
                    Text("Allow Permissions")
                }
            }
        } else {
            AppleCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = ZincGreen,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        "All pairing permissions granted",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}

@Composable
private fun SpeedTestScreen(
    p2pState: P2pState,
    streams: Int,
    chunkSizeMb: Int,
    encrypted: Boolean,
    measuredMbps: Double?,
    progress: Float,
    statusText: String,
    sweepResults: List<StreamBenchmarkResult>,
    onStreamsChange: (Int) -> Unit,
    onChunkSizeChange: (Int) -> Unit,
    onEncryptedChange: (Boolean) -> Unit,
    onRunServer: () -> Unit,
    onRunClient: () -> Unit,
    onRunSweep: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        AppleCard {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    "MEMORY-TO-MEMORY SPEED",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = measuredMbps?.let { String.format(Locale.US, "%.1f", it) } ?: "0.0",
                    fontSize = 54.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-1.5).sp,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    "MB/s",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(14.dp))
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(CircleShape),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    statusText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        AppleCard {
            Text("Parallel TCP Streams", style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(8.dp))
            SegmentedRow(
                options = listOf(1, 2, 4),
                selected = streams,
                label = { "$it ${if (it == 1) "stream" else "streams"}" },
                onSelect = onStreamsChange,
            )
            Spacer(modifier = Modifier.height(14.dp))
            Text("Chunk Size", style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(8.dp))
            SegmentedRow(
                options = listOf(1, 2, 4),
                selected = chunkSizeMb,
                label = { "$it MB" },
                onSelect = onChunkSizeChange,
            )
            Spacer(modifier = Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("AES-256-GCM encryption", style = MaterialTheme.typography.bodyMedium)
                }
                Switch(checked = encrypted, onCheckedChange = onEncryptedChange)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(
                onClick = onRunServer,
                modifier = Modifier.weight(1f).height(52.dp),
                shape = CircleShape,
            ) {
                Text("Host Receiver")
            }
            Button(
                onClick = onRunClient,
                modifier = Modifier.weight(1f).height(52.dp),
                shape = CircleShape,
                enabled = p2pState is P2pState.Connected || p2pState is P2pState.GroupReady || p2pState is P2pState.Idle,
            ) {
                Text("Run Test")
            }
        }

        OutlinedButton(
            onClick = onRunSweep,
            modifier = Modifier.fillMaxWidth().height(48.dp),
            shape = CircleShape,
        ) {
            Text("Compare 1, 2 & 4 Streams")
        }

        if (sweepResults.isNotEmpty()) {
            val peak = sweepResults.maxOf { it.mbPerSec }.coerceAtLeast(1.0)
            AppleCard {
                Text("Stream Tuning Comparison", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(10.dp))
                sweepResults.forEach { res ->
                    Column(modifier = Modifier.padding(vertical = 4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                "${res.streams} ${if (res.streams == 1) "stream" else "streams"} (${res.chunkSizeMb} MB)",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                String.format(Locale.US, "%.1f MB/s", res.mbPerSec),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        LinearProgressIndicator(
                            progress = { (res.mbPerSec / peak).toFloat().coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(CircleShape),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EngineScreen(streams: Int, chunkSizeMb: Int, encrypted: Boolean) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        AppleCard {
            Text("Rust Transfer Engine", style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(10.dp))
            InfoRow("Runtime", "tokio + socket2 (arm64-v8a)")
            InfoRow("Cipher", if (encrypted) "AES-256-GCM (HKDF-SHA256)" else "Disabled (benchmark)")
            InfoRow("Integrity", "BLAKE3 streaming verify")
            InfoRow("Boundary", "Android detachFd() zero-copy")
            InfoRow("Tuning", "$streams streams, ${chunkSizeMb} MB chunks")
            InfoRow("Small Files", "Packed under 256 KiB")
            InfoRow("Resume", "Persistent chunk index store")
        }

        AppleCard {
            Text("Phases", style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(10.dp))
            InfoRow("Phase 1", "Wi-Fi Direct QR + speed test")
            InfoRow("Phase 2", "Multi-file + foreground service")
            InfoRow("Phase 3", "AES-256-GCM + BLAKE3 + resume")
            InfoRow("Phase 4", "Tuning, one-to-many, folder sync")
        }
    }
}

@Composable
private fun HeroActionCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(24.dp))
            .clickable(onClick = onClick),
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(24.dp),
        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(22.dp))
            }
            Spacer(modifier = Modifier.height(16.dp))
            Text(title, style = MaterialTheme.typography.titleLarge)
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AppleCard(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(24.dp),
        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            content()
        }
    }
}

@Composable
private fun SegmentedRow(
    options: List<Int>,
    selected: Int,
    label: (Int) -> String,
    onSelect: (Int) -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = CircleShape,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(modifier = Modifier.padding(4.dp)) {
            options.forEach { option ->
                val isSelected = option == selected
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(CircleShape)
                        .background(if (isSelected) MaterialTheme.colorScheme.surface else Color.Transparent)
                        .clickable { onSelect(option) }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label(option),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (isSelected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun FloatingPillNav(
    currentTab: ZincTab,
    onSelect: (ZincTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
        shape = CircleShape,
        shadowElevation = 10.dp,
        border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            ZincTab.entries.forEach { tab ->
                val selected = tab == currentTab
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(
                            if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
                        )
                        .clickable { onSelect(tab) }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        tab.icon,
                        contentDescription = tab.label,
                        tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    if (selected) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            tab.label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
    }
}

private fun formatBytes(bytes: Long): String {
    return when {
        bytes >= 1_000_000_000L -> String.format(Locale.US, "%.2f GB", bytes / 1_000_000_000.0)
        bytes >= 1_000_000L -> String.format(Locale.US, "%.1f MB", bytes / 1_000_000.0)
        bytes >= 1_000L -> String.format(Locale.US, "%.1f KB", bytes / 1_000.0)
        else -> "$bytes B"
    }
}
