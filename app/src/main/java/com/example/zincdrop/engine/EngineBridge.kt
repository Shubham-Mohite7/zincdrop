package com.example.zincdrop.engine

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.example.zincdrop.service.TransferForegroundService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import uniffi.zincdrop_core.AcceptedFileFd
import uniffi.zincdrop_core.IncomingFileOffer
import uniffi.zincdrop_core.OutgoingFileFd
import uniffi.zincdrop_core.PinInputProvider
import uniffi.zincdrop_core.ReceiveConsentProvider
import uniffi.zincdrop_core.ReceiveSession
import uniffi.zincdrop_core.TransferListener
import uniffi.zincdrop_core.TransferSummary
import uniffi.zincdrop_core.ZincException
import uniffi.zincdrop_core.cancelActiveTransfer
import uniffi.zincdrop_core.sanitizeFileName
import uniffi.zincdrop_core.sendFilesWithFds
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

data class EngineProgress(
    val active: Boolean = false,
    val isHosting: Boolean = false,
    val bytesTransferred: Long = 0L,
    val totalBytes: Long = 0L,
    val mbPerSec: Double = 0.0,
    val status: String = "Idle",
    val isError: Boolean = false,
    val lastSavedItem: TransferHistoryItem? = null,
)

data class PendingOffer(
    val files: List<IncomingFileOffer>,
    val decision: CompletableDeferred<Boolean>,
)

/**
 * Connects Kotlin UI, SAF file descriptors (`detachFd`), MediaStore storage,
 * optional PIN challenges, and history persistence to the Rust transfer engine.
 * File bytes never cross the Kotlin/Rust boundary.
 */
class EngineBridge(
    private val context: Context,
    private val historyStore: TransferHistoryStore,
) {
    private val _progress = MutableStateFlow(EngineProgress())
    val progress: StateFlow<EngineProgress> = _progress.asStateFlow()

    private val _pendingOffer = MutableStateFlow<PendingOffer?>(null)
    val pendingOffer: StateFlow<PendingOffer?> = _pendingOffer.asStateFlow()

    private val _pendingPinRequest = MutableStateFlow<CompletableDeferred<String?>?>(null)
    val pendingPinRequest: StateFlow<CompletableDeferred<String?>?> = _pendingPinRequest.asStateFlow()

    private val cancelledFlag = AtomicBoolean(false)

    @Volatile
    private var activeJob: Job? = null

    @Volatile
    private var activeSession: ReceiveSession? = null

    init {
        TransferForegroundService.onStopRequested = { cancel() }
    }

    private val stateDir: String
        get() = File(context.filesDir, "zincdrop_resume").apply { mkdirs() }.absolutePath

    private val stagingDir: File
        get() = File(context.cacheDir, "zincdrop_staging").apply { mkdirs() }

    private fun availableBytes(): Long {
        val stat = StatFs(context.cacheDir.absolutePath)
        return stat.availableBytes
    }

    private fun makeListener(
        title: String,
        isHosting: Boolean,
    ): TransferListener = object : TransferListener {
        override fun onProgress(bytesTransferred: ULong, totalBytes: ULong, mbPerSec: Double) {
            if (cancelledFlag.get()) return
            val sent = bytesTransferred.toLong()
            val total = totalBytes.toLong()
            val pct = if (total > 0L) ((sent * 100L) / total).toInt().coerceIn(0, 100) else -1
            val detail = String.format(Locale.US, "%.1f MB/s", mbPerSec)
            _progress.value = _progress.value.copy(
                active = true,
                isHosting = isHosting,
                bytesTransferred = sent,
                totalBytes = total,
                mbPerSec = mbPerSec,
                status = detail,
                isError = false,
            )
            TransferForegroundService.update(context, title, detail, pct)
        }
    }

    /**
     * Sends [files] over Wi-Fi Direct. When [sessionKey] is empty (nearby discovery without QR),
     * Rust automatically runs an X25519 ephemeral key exchange and prompts for PIN if required.
     */
    suspend fun sendFiles(
        peerAddr: String,
        port: Int,
        localBindIp: String?,
        localBindIface: String?,
        sessionKey: ByteArray,
        files: List<Triple<Uri, String, Long>>,
        streams: Int,
        chunkSizeMb: Int,
    ): Result<TransferSummary> = withContext(Dispatchers.IO) {
        cancelledFlag.set(false)
        TransferForegroundService.update(context, "Sending ${files.size} file(s)", "Connecting...")
        val pinProvider = object : PinInputProvider {
            override fun requestPin(): String? {
                val deferred = CompletableDeferred<String?>()
                _pendingPinRequest.value = deferred
                val pin = runBlocking { deferred.await() }
                _pendingPinRequest.value = null
                return pin
            }
        }
        try {
            val summary = coroutineScope {
                activeJob = coroutineContext[Job]
                val outgoing = files.map { (uri, name, size) ->
                    val pfd = context.contentResolver.openFileDescriptor(uri, "r")
                        ?: error("Could not open $name")
                    val safeName = sanitizeFileName(name)
                    OutgoingFileFd(
                        fd = pfd.detachFd(),
                        relativePath = safeName,
                        size = size.coerceAtLeast(0L).toULong(),
                    )
                }
                val total = files.sumOf { it.third.coerceAtLeast(0L) }
                _progress.value = EngineProgress(
                    active = true,
                    totalBytes = total,
                    status = "Waiting for receiver to accept...",
                )
                TransferForegroundService.update(
                    context,
                    "Sending ${files.size} file(s)",
                    "Waiting for receiver to accept...",
                )

                sendFilesWithFds(
                    peerAddr = peerAddr,
                    port = port.toUShort(),
                    localBindIp = localBindIp,
                    localBindIface = localBindIface,
                    sessionKey = sessionKey,
                    files = outgoing,
                    streams = streams.toUByte(),
                    chunkSizeBytes = (chunkSizeMb * 1024 * 1024).toUInt(),
                    stateDir = stateDir,
                    pinProvider = pinProvider,
                    listener = makeListener("Sending Files", isHosting = false),
                )
            }

            val first = files.firstOrNull()
            val primaryName = first?.second?.substringAfterLast('/') ?: "Transfer"
            val item = TransferHistoryItem(
                id = UUID.randomUUID().toString(),
                timestampMs = System.currentTimeMillis(),
                direction = TransferDirection.SENT,
                primaryName = primaryName,
                fileCount = summary.filesTransferred.toInt().coerceAtLeast(1),
                totalBytes = summary.bytesTransferred.toLong(),
                mbPerSec = summary.mbPerSec,
                contentUri = first?.first?.toString(),
                mimeType = guessMimeType(primaryName),
            )
            historyStore.addRecord(item)

            _progress.value = EngineProgress(
                active = false,
                bytesTransferred = summary.bytesTransferred.toLong(),
                totalBytes = summary.bytesTransferred.toLong(),
                mbPerSec = summary.mbPerSec,
                status = String.format(
                    Locale.US,
                    "Sent %d file(s) · %.1f MB/s",
                    summary.filesTransferred.toInt(),
                    summary.mbPerSec,
                ),
                lastSavedItem = item,
            )
            Result.success(summary)
        } catch (t: Throwable) {
            _pendingPinRequest.value = null
            val wasCancelled = isCancellation(t)
            _progress.value = EngineProgress(
                active = false,
                status = if (wasCancelled) "Stopped" else formatFriendlyError(t),
                isError = !wasCancelled,
            )
            Result.failure(t)
        } finally {
            _pendingPinRequest.value = null
            activeJob = null
            TransferForegroundService.stop(context)
        }
    }

    /**
     * Keeps a single TCP listener bound on [port] and stays in a continuous accept loop
     * accepting both QR senders and nearby X25519 peers across unlimited back-to-back transfers.
     */
    suspend fun hostReceivingSession(
        port: Int,
        sessionKey: ByteArray,
        streams: Int,
        chunkSizeMb: Int,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        cancelledFlag.set(false)
        _progress.value = EngineProgress(
            active = false,
            isHosting = true,
            status = "Waiting for sender...",
        )
        TransferForegroundService.update(context, "Ready to Receive", "Waiting for sender...")

        val session = try {
            ReceiveSession.bind("0.0.0.0", port.toUShort())
        } catch (t: Throwable) {
            _progress.value = EngineProgress(
                active = false,
                isHosting = false,
                status = formatFriendlyError(t),
                isError = true,
            )
            TransferForegroundService.stop(context)
            return@withContext Result.failure(t)
        }

        activeSession = session
        try {
            coroutineScope {
                activeJob = coroutineContext[Job]
                while (!cancelledFlag.get()) {
                    val stagedTargets = mutableListOf<Pair<File, String>>()
                    var batchDir: File? = null

                    val consent = object : ReceiveConsentProvider {
                        override fun requestAccept(files: List<IncomingFileOffer>): List<AcceptedFileFd> {
                            val decision = CompletableDeferred<Boolean>()
                            _pendingOffer.value = PendingOffer(files = files, decision = decision)
                            val accepted = runBlocking { decision.await() }
                            _pendingOffer.value = null
                            if (!accepted) return emptyList()

                            val tag = manifestTag(files, chunkSizeMb * 1024 * 1024)
                            val dir = File(stagingDir, "tx_$tag").apply { mkdirs() }
                            batchDir = dir

                            return files.mapNotNull { offer ->
                                val safeRel = runCatching { sanitizeFileName(offer.relativePath) }.getOrNull()
                                    ?: return@mapNotNull null
                                val leaf = safeRel.substringAfterLast('/')
                                val stageFile = File(dir, "${offer.fileIndex}_$leaf")
                                val pfd = runCatching {
                                    ParcelFileDescriptor.open(
                                        stageFile,
                                        ParcelFileDescriptor.MODE_READ_WRITE or
                                            ParcelFileDescriptor.MODE_CREATE,
                                    )
                                }.getOrNull() ?: return@mapNotNull null
                                synchronized(stagedTargets) {
                                    stagedTargets += stageFile to safeRel
                                }
                                AcceptedFileFd(fileIndex = offer.fileIndex, fd = pfd.detachFd())
                            }
                        }
                    }

                    try {
                        val summary = session.acceptNext(
                            sessionKey = sessionKey,
                            freeSpaceBytes = availableBytes().toULong(),
                            streams = streams.toUByte(),
                            chunkSizeBytes = (chunkSizeMb * 1024 * 1024).toUInt(),
                            stateDir = stateDir,
                            requiredPin = historyStore.activePinOrNull(),
                            consent = consent,
                            listener = makeListener("Receiving Files", isHosting = true),
                        )

                        _progress.value = _progress.value.copy(
                            active = true,
                            isHosting = true,
                            bytesTransferred = summary.bytesTransferred.toLong(),
                            totalBytes = summary.bytesTransferred.toLong(),
                            mbPerSec = summary.mbPerSec,
                            status = "Saving to ${historyStore.saveLocationLabel.value}...",
                        )

                        val targets = synchronized(stagedTargets) { stagedTargets.toList() }
                        var firstUri: Uri? = null
                        var firstName = "File"
                        for ((idx, pair) in targets.withIndex()) {
                            val (stageFile, relPath) = pair
                            val savedUri = publishToDownloads(stageFile, relPath)
                            if (idx == 0) {
                                firstUri = savedUri
                                firstName = relPath.substringAfterLast('/')
                            }
                            stageFile.delete()
                        }
                        batchDir?.deleteRecursively()

                        val historyItem = TransferHistoryItem(
                            id = UUID.randomUUID().toString(),
                            timestampMs = System.currentTimeMillis(),
                            direction = TransferDirection.RECEIVED,
                            primaryName = firstName,
                            fileCount = summary.filesTransferred.toInt().coerceAtLeast(1),
                            totalBytes = summary.bytesTransferred.toLong(),
                            mbPerSec = summary.mbPerSec,
                            contentUri = firstUri?.toString(),
                            mimeType = guessMimeType(firstName),
                        )
                        historyStore.addRecord(historyItem)

                        val doneText = String.format(
                            Locale.US,
                            "Saved %d file(s) · %.1f MB/s · Ready for next",
                            summary.filesTransferred.toInt(),
                            summary.mbPerSec,
                        )
                        _progress.value = EngineProgress(
                            active = false,
                            isHosting = true,
                            bytesTransferred = summary.bytesTransferred.toLong(),
                            totalBytes = summary.bytesTransferred.toLong(),
                            mbPerSec = summary.mbPerSec,
                            status = doneText,
                            lastSavedItem = historyItem,
                        )
                        TransferForegroundService.update(
                            context,
                            "Ready to Receive",
                            "Saved $firstName · Waiting for next",
                        )
                    } catch (t: Throwable) {
                        _pendingOffer.value = null
                        if (isCancellation(t)) {
                            batchDir?.deleteRecursively()
                            throw t
                        }
                        if (t is ZincException.Rejected) {
                            batchDir?.deleteRecursively()
                            _progress.value = EngineProgress(
                                active = false,
                                isHosting = true,
                                status = "Declined · Ready for next transfer",
                                lastSavedItem = _progress.value.lastSavedItem,
                            )
                            TransferForegroundService.update(context, "Ready to Receive", "Waiting for sender...")
                            continue
                        }
                        if (t is ZincException.InvalidPin) {
                            batchDir?.deleteRecursively()
                            _progress.value = EngineProgress(
                                active = false,
                                isHosting = true,
                                status = "Blocked attempt (wrong PIN) · Ready for next",
                                lastSavedItem = _progress.value.lastSavedItem,
                            )
                            TransferForegroundService.update(context, "Ready to Receive", "Waiting for sender...")
                            continue
                        }

                        _progress.value = EngineProgress(
                            active = false,
                            isHosting = true,
                            status = "${formatFriendlyError(t)} Still listening for retry.",
                            isError = true,
                            lastSavedItem = _progress.value.lastSavedItem,
                        )
                        TransferForegroundService.update(context, "Ready to Receive", "Waiting for sender...")
                        delay(350L)
                    }
                }
            }
            Result.success(Unit)
        } catch (t: Throwable) {
            val wasCancelled = isCancellation(t)
            _progress.value = EngineProgress(
                active = false,
                isHosting = false,
                status = if (wasCancelled) "Hosting stopped" else formatFriendlyError(t),
                isError = !wasCancelled,
                lastSavedItem = _progress.value.lastSavedItem,
            )
            Result.failure(t)
        } finally {
            _pendingOffer.value = null
            activeJob = null
            runCatching { session.close() }
            if (activeSession === session) {
                activeSession = null
            }
            TransferForegroundService.stop(context)
        }
    }

    private fun manifestTag(files: List<IncomingFileOffer>, chunkSize: Int): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(chunkSize.toString().toByteArray())
        files.sortedBy { it.fileIndex.toLong() }.forEach { offer ->
            md.update("${offer.fileIndex}:${offer.relativePath}:${offer.size};".toByteArray())
        }
        return md.digest().take(8).joinToString("") { "%02x".format(it) }
    }

    private fun publishToDownloads(stageFile: File, relativePath: String): Uri? {
        if (!stageFile.exists()) return null
        val fileName = relativePath.substringAfterLast('/')
        val subDir = relativePath.substringBeforeLast('/', "").trim('/')
        val mime = guessMimeType(fileName)

        historyStore.saveLocationUri.value?.let { uriStr ->
            val customTree = runCatching { Uri.parse(uriStr) }.getOrNull()
            if (customTree != null) {
                val saved = publishToCustomTree(customTree, stageFile, subDir, fileName, mime)
                if (saved != null) return saved
            }
        }

        val relDir = if (subDir.isEmpty()) {
            "${Environment.DIRECTORY_DOWNLOADS}/ZincDrop"
        } else {
            "${Environment.DIRECTORY_DOWNLOADS}/ZincDrop/$subDir"
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relDir)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = runCatching {
                context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            }.getOrNull()
            if (uri != null) {
                val copied = runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        stageFile.inputStream().use { input ->
                            input.copyTo(out, bufferSize = 256 * 1024)
                        }
                    } ?: error("Null output stream")
                    val doneValues = ContentValues().apply {
                        put(MediaStore.MediaColumns.IS_PENDING, 0)
                    }
                    context.contentResolver.update(uri, doneValues, null, null)
                }.isSuccess
                if (copied) return uri
            }
        }

        val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        val destDir = File(baseDir, if (subDir.isEmpty()) "ZincDrop" else "ZincDrop/$subDir").apply {
            mkdirs()
        }
        val destFile = File(destDir, fileName)
        stageFile.copyTo(destFile, overwrite = true)
        return runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", destFile)
        }.getOrNull() ?: Uri.fromFile(destFile)
    }

    private fun publishToCustomTree(
        treeUri: Uri,
        stageFile: File,
        subDir: String,
        fileName: String,
        mime: String,
    ): Uri? {
        return runCatching {
            val cr = context.contentResolver
            var parentDocId = DocumentsContract.getTreeDocumentId(treeUri)
            if (subDir.isNotEmpty()) {
                for (segment in subDir.split('/').filter { it.isNotBlank() }) {
                    parentDocId = findOrCreateChildDir(treeUri, parentDocId, segment) ?: return null
                }
            }
            val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
            val createdUri = DocumentsContract.createDocument(cr, parentDocUri, mime, fileName)
                ?: return null
            cr.openOutputStream(createdUri)?.use { out ->
                stageFile.inputStream().use { input ->
                    input.copyTo(out, bufferSize = 256 * 1024)
                }
            } ?: return null
            createdUri
        }.getOrNull()
    }

    private fun findOrCreateChildDir(
        treeUri: Uri,
        parentDocId: String,
        dirName: String,
    ): String? {
        val cr = context.contentResolver
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        cr.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            while (cursor.moveToNext()) {
                val name = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx) else null
                if (name == dirName && mime == DocumentsContract.Document.MIME_TYPE_DIR && idIdx >= 0) {
                    return cursor.getString(idIdx)
                }
            }
        }
        val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        val created = DocumentsContract.createDocument(
            cr,
            parentDocUri,
            DocumentsContract.Document.MIME_TYPE_DIR,
            dirName,
        ) ?: return null
        return DocumentsContract.getDocumentId(created)
    }

    private fun guessMimeType(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext.isEmpty()) return "application/octet-stream"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    private fun isCancellation(t: Throwable): Boolean {
        return cancelledFlag.get() ||
            t is CancellationException ||
            t is ZincException.Cancelled ||
            t.message?.contains("cancel", ignoreCase = true) == true
    }

    private fun formatFriendlyError(t: Throwable): String {
        val raw = t.message.orEmpty()
        return when {
            t is ZincException.InvalidPin || raw.contains("pin", ignoreCase = true) ->
                "Incorrect security PIN. Check the PIN on the receiver and retry."
            t is ZincException.Rejected || raw.contains("reject", ignoreCase = true) ->
                "Receiver declined the transfer."
            t is ZincException.InsufficientSpace ->
                "Not enough free storage space on receiver."
            t is ZincException.HashMismatch ->
                "File verification failed. Please retry sending."
            raw.contains("timed out", ignoreCase = true) ->
                "Could not reach the other phone. Keep Wi-Fi on and phones close, then retry."
            raw.contains("refused", ignoreCase = true) ->
                "Receiver is not listening yet. Tap Receive on the other phone first."
            raw.contains("unreachable", ignoreCase = true) ||
                raw.contains("no route", ignoreCase = true) ->
                "Direct Wi-Fi link unavailable. Reconnect to the receiver and retry."
            raw.contains("eof", ignoreCase = true) ||
                raw.contains("reset", ignoreCase = true) ||
                raw.contains("broken pipe", ignoreCase = true) ->
                "Connection interrupted mid-transfer. Keep phones awake and close together."
            raw.isBlank() -> "Transfer could not finish. Please retry."
            else -> raw.replaceFirstChar { it.uppercase() }
        }
    }

    fun respondToOffer(accept: Boolean) {
        _pendingOffer.value?.decision?.complete(accept)
    }

    fun submitPin(pin: String?) {
        _pendingPinRequest.value?.complete(pin?.trim()?.takeIf { it.isNotEmpty() })
    }

    suspend fun syncFolder(
        peerAddr: String,
        port: Int,
        localBindIp: String?,
        localBindIface: String?,
        sessionKey: ByteArray,
        treeUri: Uri,
        streams: Int,
        chunkSizeMb: Int,
    ): Result<TransferSummary> = withContext(Dispatchers.IO) {
        val entries = FolderTreeScanner.scan(context, treeUri)
        if (entries.isEmpty()) {
            _progress.value = EngineProgress(
                active = false,
                status = "Selected folder is empty",
                isError = true,
            )
            return@withContext Result.failure(IllegalStateException("Selected folder is empty"))
        }
        sendFiles(
            peerAddr = peerAddr,
            port = port,
            localBindIp = localBindIp,
            localBindIface = localBindIface,
            sessionKey = sessionKey,
            files = entries.map { Triple(it.uri, it.relativePath, it.sizeBytes) },
            streams = streams,
            chunkSizeMb = chunkSizeMb,
        )
    }

    fun cancel() {
        cancelledFlag.set(true)
        cancelActiveTransfer()
        _pendingPinRequest.value?.complete(null)
        _pendingPinRequest.value = null
        _pendingOffer.value?.decision?.complete(false)
        _pendingOffer.value = null
        runCatching { activeSession?.close() }
        activeSession = null
        activeJob?.cancel()
        activeJob = null
        _progress.value = EngineProgress(active = false, isHosting = false, status = "Stopped")
        TransferForegroundService.stop(context)
    }

    fun clearStatus() {
        if (!_progress.value.active) {
            _progress.value = _progress.value.copy(
                bytesTransferred = 0L,
                totalBytes = 0L,
                mbPerSec = 0.0,
                isError = false,
                status = if (_progress.value.isHosting) "Waiting for sender..." else "Idle",
            )
        }
    }
}
