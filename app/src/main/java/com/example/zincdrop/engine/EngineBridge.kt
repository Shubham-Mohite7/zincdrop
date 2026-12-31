package com.example.zincdrop.engine

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.provider.MediaStore
import com.example.zincdrop.service.TransferForegroundService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import uniffi.zincdrop_core.AcceptedFileFd
import uniffi.zincdrop_core.IncomingFileOffer
import uniffi.zincdrop_core.OutgoingFileFd
import uniffi.zincdrop_core.ReceiveConsentProvider
import uniffi.zincdrop_core.SpeedTestResult
import uniffi.zincdrop_core.TransferListener
import uniffi.zincdrop_core.TransferSummary
import uniffi.zincdrop_core.cancelActiveTransfer
import uniffi.zincdrop_core.receiveFilesWithFds
import uniffi.zincdrop_core.runLoopbackSpeedTest
import uniffi.zincdrop_core.runSpeedTestClient
import uniffi.zincdrop_core.sanitizeFileName
import uniffi.zincdrop_core.sendFilesWithFds
import uniffi.zincdrop_core.startSpeedTestServer
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

data class EngineProgress(
    val active: Boolean = false,
    val bytesTransferred: Long = 0L,
    val totalBytes: Long = 0L,
    val mbPerSec: Double = 0.0,
    val status: String = "Idle",
    val isError: Boolean = false,
)

data class PendingOffer(
    val files: List<IncomingFileOffer>,
    val decision: CompletableDeferred<Boolean>,
)

/**
 * Connects Kotlin UI and Android file descriptors (detachFd) to the Rust transfer engine.
 * File bytes never cross the Kotlin/Rust boundary.
 */
class EngineBridge(private val context: Context) {
    private val _progress = MutableStateFlow(EngineProgress())
    val progress: StateFlow<EngineProgress> = _progress.asStateFlow()

    private val _pendingOffer = MutableStateFlow<PendingOffer?>(null)
    val pendingOffer: StateFlow<PendingOffer?> = _pendingOffer.asStateFlow()

    private val cancelledFlag = AtomicBoolean(false)

    @Volatile
    private var activeJob: Job? = null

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

    private fun makeListener(title: String, useForegroundService: Boolean): TransferListener =
        object : TransferListener {
            override fun onProgress(bytesTransferred: ULong, totalBytes: ULong, mbPerSec: Double) {
                if (cancelledFlag.get()) return
                val sent = bytesTransferred.toLong()
                val total = totalBytes.toLong()
                val pct = if (total > 0L) ((sent * 100L) / total).toInt().coerceIn(0, 100) else -1
                val detail = String.format(Locale.US, "%.1f MB/s", mbPerSec)
                _progress.value = EngineProgress(
                    active = true,
                    bytesTransferred = sent,
                    totalBytes = total,
                    mbPerSec = mbPerSec,
                    status = detail,
                )
                if (useForegroundService) {
                    TransferForegroundService.update(context, title, detail, pct)
                }
            }
        }

    suspend fun hostSpeedTest(
        port: Int,
        sessionKey: ByteArray,
        streams: Int,
        chunkSizeMb: Int,
        encrypted: Boolean,
    ): Result<SpeedTestResult> = runTracked(useForeground = true, fgTitle = "Speed Test (Receiver)") {
        _progress.value = EngineProgress(active = true, status = "Waiting for sender on port $port...")
        TransferForegroundService.update(context, "Speed Test (Receiver)", "Waiting on port $port")
        val result = startSpeedTestServer(
            bindAddr = "0.0.0.0",
            port = port.toUShort(),
            sessionKey = sessionKey,
            streams = streams.toUByte(),
            chunkSizeBytes = (chunkSizeMb * 1024 * 1024).toUInt(),
            encrypted = encrypted,
            listener = makeListener("Speed Test (Receiver)", useForegroundService = true),
        )
        _progress.value = EngineProgress(
            active = false,
            bytesTransferred = result.bytesTransferred.toLong(),
            totalBytes = result.bytesTransferred.toLong(),
            mbPerSec = result.mbPerSec,
            status = String.format(
                Locale.US,
                "Done: %.1f MB/s in %d ms",
                result.mbPerSec,
                result.durationMs.toLong(),
            ),
        )
        result
    }

    suspend fun runSpeedTest(
        peerAddr: String,
        port: Int,
        sessionKey: ByteArray,
        totalMb: Long,
        streams: Int,
        chunkSizeMb: Int,
        encrypted: Boolean,
    ): Result<SpeedTestResult> = runTracked(useForeground = true, fgTitle = "Speed Test (Sender)") {
        val totalBytes = totalMb * 1024L * 1024L
        _progress.value = EngineProgress(active = true, totalBytes = totalBytes, status = "Connecting to $peerAddr...")
        TransferForegroundService.update(context, "Speed Test (Sender)", "Connecting to $peerAddr")
        val result = runSpeedTestClient(
            peerAddr = peerAddr,
            port = port.toUShort(),
            sessionKey = sessionKey,
            totalBytes = totalBytes.toULong(),
            streams = streams.toUByte(),
            chunkSizeBytes = (chunkSizeMb * 1024 * 1024).toUInt(),
            encrypted = encrypted,
            listener = makeListener("Speed Test (Sender)", useForegroundService = true),
        )
        _progress.value = EngineProgress(
            active = false,
            bytesTransferred = result.bytesTransferred.toLong(),
            totalBytes = result.bytesTransferred.toLong(),
            mbPerSec = result.mbPerSec,
            status = String.format(
                Locale.US,
                "Done: %.1f MB/s in %d ms",
                result.mbPerSec,
                result.durationMs.toLong(),
            ),
        )
        result
    }

    suspend fun runLoopbackBenchmark(
        totalMb: Long,
        streams: Int,
        chunkSizeMb: Int,
        encrypted: Boolean,
    ): Result<SpeedTestResult> = runTracked(useForeground = false, fgTitle = "") {
        val totalBytes = totalMb * 1024L * 1024L
        _progress.value = EngineProgress(
            active = true,
            totalBytes = totalBytes,
            status = "Benchmarking $streams ${if (streams == 1) "stream" else "streams"}...",
        )
        val result = runLoopbackSpeedTest(
            totalBytes = totalBytes.toULong(),
            streams = streams.toUByte(),
            chunkSizeBytes = (chunkSizeMb * 1024 * 1024).toUInt(),
            encrypted = encrypted,
            listener = makeListener("Loopback", useForegroundService = false),
        )
        _progress.value = EngineProgress(
            active = false,
            bytesTransferred = result.bytesTransferred.toLong(),
            totalBytes = result.bytesTransferred.toLong(),
            mbPerSec = result.mbPerSec,
            status = String.format(
                Locale.US,
                "Loopback: %.1f MB/s (%d ms)",
                result.mbPerSec,
                result.durationMs.toLong(),
            ),
        )
        result
    }

    suspend fun runLoopbackSweep(
        totalMb: Long,
        chunkSizeMb: Int,
        encrypted: Boolean,
        onStep: (StreamBenchmarkResult) -> Unit,
    ): Result<List<StreamBenchmarkResult>> = withContext(Dispatchers.IO) {
        cancelledFlag.set(false)
        val results = mutableListOf<StreamBenchmarkResult>()
        for (streamCount in listOf(1, 2, 4)) {
            if (cancelledFlag.get()) {
                return@withContext Result.failure(CancellationException("Stopped"))
            }
            val res = runLoopbackBenchmark(
                totalMb = totalMb,
                streams = streamCount,
                chunkSizeMb = chunkSizeMb,
                encrypted = encrypted,
            )
            res.onSuccess { speed ->
                val item = StreamBenchmarkResult(
                    streams = streamCount,
                    mbPerSec = speed.mbPerSec,
                    durationMs = speed.durationMs.toLong(),
                    chunkSizeMb = chunkSizeMb,
                    encrypted = encrypted,
                )
                results += item
                onStep(item)
            }.onFailure { err ->
                return@withContext Result.failure(err)
            }
        }
        Result.success(results)
    }

    suspend fun runStreamSweep(
        peerAddr: String,
        port: Int,
        sessionKey: ByteArray,
        totalMb: Long,
        chunkSizeMb: Int,
        encrypted: Boolean,
        onStep: (StreamBenchmarkResult) -> Unit,
    ): Result<List<StreamBenchmarkResult>> = withContext(Dispatchers.IO) {
        cancelledFlag.set(false)
        val results = mutableListOf<StreamBenchmarkResult>()
        for (streamCount in listOf(1, 2, 4)) {
            if (cancelledFlag.get()) {
                return@withContext Result.failure(CancellationException("Stopped"))
            }
            val res = runSpeedTest(
                peerAddr = peerAddr,
                port = port,
                sessionKey = sessionKey,
                totalMb = totalMb,
                streams = streamCount,
                chunkSizeMb = chunkSizeMb,
                encrypted = encrypted,
            )
            res.onSuccess { speed ->
                val item = StreamBenchmarkResult(
                    streams = streamCount,
                    mbPerSec = speed.mbPerSec,
                    durationMs = speed.durationMs.toLong(),
                    chunkSizeMb = chunkSizeMb,
                    encrypted = encrypted,
                )
                results += item
                onStep(item)
            }.onFailure { err ->
                return@withContext Result.failure(err)
            }
        }
        Result.success(results)
    }

    suspend fun sendFiles(
        peerAddr: String,
        port: Int,
        sessionKey: ByteArray,
        files: List<Triple<Uri, String, Long>>,
        streams: Int,
        chunkSizeMb: Int,
    ): Result<TransferSummary> = runTracked(useForeground = true, fgTitle = "Sending Files") {
        val outgoing = files.map { (uri, name, size) ->
            val pfd = context.contentResolver.openFileDescriptor(uri, "r")
                ?: error("Could not open file descriptor for $name")
            val safeName = sanitizeFileName(name)
            OutgoingFileFd(
                fd = pfd.detachFd(),
                relativePath = safeName,
                size = size.coerceAtLeast(0L).toULong(),
            )
        }
        val total = files.sumOf { it.third.coerceAtLeast(0L) }
        _progress.value = EngineProgress(active = true, totalBytes = total, status = "Connecting to $peerAddr...")
        TransferForegroundService.update(context, "Sending ${files.size} file(s)", "Waiting for acceptance...")

        val summary = sendFilesWithFds(
            peerAddr = peerAddr,
            port = port.toUShort(),
            sessionKey = sessionKey,
            files = outgoing,
            streams = streams.toUByte(),
            chunkSizeBytes = (chunkSizeMb * 1024 * 1024).toUInt(),
            stateDir = stateDir,
            listener = makeListener("Sending Files", useForegroundService = true),
        )
        _progress.value = EngineProgress(
            active = false,
            bytesTransferred = summary.bytesTransferred.toLong(),
            totalBytes = summary.bytesTransferred.toLong(),
            mbPerSec = summary.mbPerSec,
            status = String.format(
                Locale.US,
                "Sent %d file(s) at %.1f MB/s · BLAKE3 verified",
                summary.filesTransferred.toInt(),
                summary.mbPerSec,
            ),
        )
        summary
    }

    suspend fun receiveFiles(
        port: Int,
        sessionKey: ByteArray,
        streams: Int,
        chunkSizeMb: Int,
    ): Result<TransferSummary> = runTracked(useForeground = true, fgTitle = "Receiving Files") {
        _progress.value = EngineProgress(active = true, status = "Listening on port $port...")
        TransferForegroundService.update(context, "Waiting to Receive", "Port $port ready")

        val stagedTargets = mutableListOf<Pair<File, String>>()

        val consent = object : ReceiveConsentProvider {
            override fun requestAccept(files: List<IncomingFileOffer>): List<AcceptedFileFd> {
                val decision = CompletableDeferred<Boolean>()
                _pendingOffer.value = PendingOffer(files = files, decision = decision)
                val accepted = runBlocking { decision.await() }
                _pendingOffer.value = null
                if (!accepted) return emptyList()

                // Stage to real POSIX files in cacheDir so seek + read + BLAKE3 + resume
                // work 100% reliably on every Android 10-17 device before publishing to Downloads.
                val dir = File(stagingDir, System.currentTimeMillis().toString()).apply { mkdirs() }
                return files.mapNotNull { offer ->
                    val safeRel = runCatching { sanitizeFileName(offer.relativePath) }.getOrNull()
                        ?: return@mapNotNull null
                    val leaf = safeRel.substringAfterLast('/')
                    val stageFile = File(dir, "${offer.fileIndex}_$leaf")
                    val pfd = runCatching {
                        ParcelFileDescriptor.open(
                            stageFile,
                            ParcelFileDescriptor.MODE_READ_WRITE or
                                ParcelFileDescriptor.MODE_CREATE or
                                ParcelFileDescriptor.MODE_TRUNCATE,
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
            val summary = receiveFilesWithFds(
                bindAddr = "0.0.0.0",
                port = port.toUShort(),
                sessionKey = sessionKey,
                freeSpaceBytes = availableBytes().toULong(),
                streams = streams.toUByte(),
                chunkSizeBytes = (chunkSizeMb * 1024 * 1024).toUInt(),
                stateDir = stateDir,
                consent = consent,
                listener = makeListener("Receiving Files", useForegroundService = true),
            )

            _progress.value = EngineProgress(
                active = true,
                bytesTransferred = summary.bytesTransferred.toLong(),
                totalBytes = summary.bytesTransferred.toLong(),
                mbPerSec = summary.mbPerSec,
                status = "Saving to Downloads/ZincDrop...",
            )

            val targets = synchronized(stagedTargets) { stagedTargets.toList() }
            for ((stageFile, relPath) in targets) {
                publishToDownloads(stageFile, relPath)
                stageFile.delete()
            }
            targets.firstOrNull()?.first?.parentFile?.delete()

            _progress.value = EngineProgress(
                active = false,
                bytesTransferred = summary.bytesTransferred.toLong(),
                totalBytes = summary.bytesTransferred.toLong(),
                mbPerSec = summary.mbPerSec,
                status = String.format(
                    Locale.US,
                    "Saved %d file(s) at %.1f MB/s · BLAKE3 verified",
                    summary.filesTransferred.toInt(),
                    summary.mbPerSec,
                ),
            )
            summary
        } catch (t: Throwable) {
            _pendingOffer.value = null
            synchronized(stagedTargets) {
                stagedTargets.forEach { (f, _) -> f.delete() }
                stagedTargets.firstOrNull()?.first?.parentFile?.delete()
            }
            throw t
        }
    }

    private fun publishToDownloads(stageFile: File, relativePath: String) {
        if (!stageFile.exists()) return
        val fileName = relativePath.substringAfterLast('/')
        val subDir = relativePath.substringBeforeLast('/', "").trim('/')
        val relDir = if (subDir.isEmpty()) {
            "${Environment.DIRECTORY_DOWNLOADS}/ZincDrop"
        } else {
            "${Environment.DIRECTORY_DOWNLOADS}/ZincDrop/$subDir"
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relDir)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: return
            context.contentResolver.openOutputStream(uri)?.use { out ->
                stageFile.inputStream().use { input ->
                    input.copyTo(out, bufferSize = 256 * 1024)
                }
            }
            val doneValues = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            context.contentResolver.update(uri, doneValues, null, null)
        } else {
            val destDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                if (subDir.isEmpty()) "ZincDrop" else "ZincDrop/$subDir",
            ).apply { mkdirs() }
            stageFile.copyTo(File(destDir, fileName), overwrite = true)
        }
    }

    private suspend inline fun <T> runTracked(
        useForeground: Boolean,
        fgTitle: String,
        crossinline block: suspend () -> T,
    ): Result<T> = withContext(Dispatchers.IO) {
        cancelledFlag.set(false)
        try {
            val value = coroutineScope {
                activeJob = coroutineContext[Job]
                block()
            }
            Result.success(value)
        } catch (t: Throwable) {
            val wasCancelled = cancelledFlag.get() ||
                t is CancellationException ||
                t.message?.contains("cancel", ignoreCase = true) == true
            _progress.value = EngineProgress(
                active = false,
                status = if (wasCancelled) "Stopped" else (t.message ?: "Failed"),
                isError = !wasCancelled,
            )
            Result.failure(t)
        } finally {
            activeJob = null
            if (useForeground) {
                TransferForegroundService.stop(context)
            }
        }
    }

    fun respondToOffer(accept: Boolean) {
        _pendingOffer.value?.decision?.complete(accept)
    }

    suspend fun sendToMany(
        peers: List<PeerTarget>,
        files: List<Triple<Uri, String, Long>>,
        streams: Int,
        chunkSizeMb: Int,
        onPeerStatus: (peerId: String, status: String) -> Unit,
    ) {
        for (peer in peers) {
            if (cancelledFlag.get()) break
            onPeerStatus(peer.id, "Sending...")
            val result = sendFiles(
                peerAddr = peer.ip,
                port = peer.port,
                sessionKey = peer.sessionKey,
                files = files,
                streams = streams,
                chunkSizeMb = chunkSizeMb,
            )
            result.onSuccess { summary ->
                onPeerStatus(peer.id, String.format(Locale.US, "Done (%.1f MB/s)", summary.mbPerSec))
            }.onFailure { err ->
                onPeerStatus(peer.id, err.message ?: "Failed")
            }
        }
    }

    suspend fun syncFolder(
        peerAddr: String,
        port: Int,
        sessionKey: ByteArray,
        treeUri: Uri,
        streams: Int,
        chunkSizeMb: Int,
    ): Result<TransferSummary> = withContext(Dispatchers.IO) {
        val entries = FolderTreeScanner.scan(context, treeUri)
        if (entries.isEmpty()) {
            _progress.value = EngineProgress(active = false, status = "Selected folder is empty", isError = true)
            return@withContext Result.failure(IllegalStateException("Selected folder is empty"))
        }
        sendFiles(
            peerAddr = peerAddr,
            port = port,
            sessionKey = sessionKey,
            files = entries.map { Triple(it.uri, it.relativePath, it.sizeBytes) },
            streams = streams,
            chunkSizeMb = chunkSizeMb,
        )
    }

    fun cancel() {
        cancelledFlag.set(true)
        cancelActiveTransfer()
        _pendingOffer.value?.decision?.complete(false)
        _pendingOffer.value = null
        activeJob?.cancel()
        activeJob = null
        _progress.value = EngineProgress(active = false, status = "Stopped")
        TransferForegroundService.stop(context)
    }

    fun clearStatus() {
        if (!_progress.value.active) {
            _progress.value = EngineProgress()
        }
    }
}
