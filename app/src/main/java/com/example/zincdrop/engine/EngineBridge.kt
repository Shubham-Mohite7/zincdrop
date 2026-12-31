package com.example.zincdrop.engine

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import com.example.zincdrop.service.TransferForegroundService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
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

data class EngineProgress(
    val active: Boolean = false,
    val bytesTransferred: Long = 0L,
    val totalBytes: Long = 0L,
    val mbPerSec: Double = 0.0,
    val status: String = "Idle",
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

    private val stateDir: String
        get() = File(context.filesDir, "zincdrop_resume").apply { mkdirs() }.absolutePath

    private fun availableBytes(): Long {
        val stat = StatFs(context.filesDir.absolutePath)
        return stat.availableBytes
    }

    private fun makeListener(title: String): TransferListener = object : TransferListener {
        override fun onProgress(bytesTransferred: ULong, totalBytes: ULong, mbPerSec: Double) {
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
            TransferForegroundService.update(context, title, detail, pct)
        }
    }

    suspend fun hostSpeedTest(
        port: Int,
        sessionKey: ByteArray,
        streams: Int,
        chunkSizeMb: Int,
        encrypted: Boolean,
    ): Result<SpeedTestResult> = withContext(Dispatchers.IO) {
        try {
            _progress.value = EngineProgress(active = true, status = "Waiting for sender...")
            TransferForegroundService.update(context, "Speed Test (Receiver)", "Waiting on port $port")
            val result = startSpeedTestServer(
                bindAddr = "0.0.0.0",
                port = port.toUShort(),
                sessionKey = sessionKey,
                streams = streams.toUByte(),
                chunkSizeBytes = (chunkSizeMb * 1024 * 1024).toUInt(),
                encrypted = encrypted,
                listener = makeListener("Speed Test (Receiver)"),
            )
            _progress.value = EngineProgress(
                active = false,
                bytesTransferred = result.bytesTransferred.toLong(),
                totalBytes = result.bytesTransferred.toLong(),
                mbPerSec = result.mbPerSec,
                status = String.format(Locale.US, "Done: %.1f MB/s in %d ms", result.mbPerSec, result.durationMs.toLong()),
            )
            Result.success(result)
        } catch (t: Throwable) {
            _progress.value = EngineProgress(active = false, status = t.message ?: "Speed test failed")
            Result.failure(t)
        } finally {
            TransferForegroundService.stop(context)
        }
    }

    suspend fun runSpeedTest(
        peerAddr: String,
        port: Int,
        sessionKey: ByteArray,
        totalMb: Long,
        streams: Int,
        chunkSizeMb: Int,
        encrypted: Boolean,
    ): Result<SpeedTestResult> = withContext(Dispatchers.IO) {
        try {
            val totalBytes = totalMb * 1024L * 1024L
            _progress.value = EngineProgress(active = true, totalBytes = totalBytes, status = "Connecting...")
            TransferForegroundService.update(context, "Speed Test (Sender)", "Connecting to $peerAddr")
            val result = runSpeedTestClient(
                peerAddr = peerAddr,
                port = port.toUShort(),
                sessionKey = sessionKey,
                totalBytes = totalBytes.toULong(),
                streams = streams.toUByte(),
                chunkSizeBytes = (chunkSizeMb * 1024 * 1024).toUInt(),
                encrypted = encrypted,
                listener = makeListener("Speed Test (Sender)"),
            )
            _progress.value = EngineProgress(
                active = false,
                bytesTransferred = result.bytesTransferred.toLong(),
                totalBytes = result.bytesTransferred.toLong(),
                mbPerSec = result.mbPerSec,
                status = String.format(Locale.US, "Done: %.1f MB/s in %d ms", result.mbPerSec, result.durationMs.toLong()),
            )
            Result.success(result)
        } catch (t: Throwable) {
            _progress.value = EngineProgress(active = false, status = t.message ?: "Speed test failed")
            Result.failure(t)
        } finally {
            TransferForegroundService.stop(context)
        }
    }

    suspend fun sendFiles(
        peerAddr: String,
        port: Int,
        sessionKey: ByteArray,
        files: List<Triple<Uri, String, Long>>,
        streams: Int,
        chunkSizeMb: Int,
    ): Result<TransferSummary> = withContext(Dispatchers.IO) {
        try {
            val outgoing = files.map { (uri, name, size) ->
                val pfd = context.contentResolver.openFileDescriptor(uri, "r")
                    ?: error("Could not open file descriptor for $name")
                val safeName = sanitizeFileName(name)
                OutgoingFileFd(
                    fd = pfd.detachFd(),
                    relativePath = safeName,
                    size = size.toULong(),
                )
            }
            val total = files.sumOf { it.third }
            _progress.value = EngineProgress(active = true, totalBytes = total, status = "Sending offer...")
            TransferForegroundService.update(context, "Sending ${files.size} file(s)", "Waiting for acceptance...")
            val summary = sendFilesWithFds(
                peerAddr = peerAddr,
                port = port.toUShort(),
                sessionKey = sessionKey,
                files = outgoing,
                streams = streams.toUByte(),
                chunkSizeBytes = (chunkSizeMb * 1024 * 1024).toUInt(),
                stateDir = stateDir,
                listener = makeListener("Sending Files"),
            )
            _progress.value = EngineProgress(
                active = false,
                bytesTransferred = summary.bytesTransferred.toLong(),
                totalBytes = summary.bytesTransferred.toLong(),
                mbPerSec = summary.mbPerSec,
                status = String.format(
                    Locale.US,
                    "Sent %d file(s) at %.1f MB/s (BLAKE3 verified)",
                    summary.filesTransferred.toInt(),
                    summary.mbPerSec,
                ),
            )
            Result.success(summary)
        } catch (t: Throwable) {
            _progress.value = EngineProgress(active = false, status = t.message ?: "Send failed")
            Result.failure(t)
        } finally {
            TransferForegroundService.stop(context)
        }
    }

    suspend fun receiveFiles(
        port: Int,
        sessionKey: ByteArray,
        streams: Int,
        chunkSizeMb: Int,
    ): Result<TransferSummary> = withContext(Dispatchers.IO) {
        try {
            _progress.value = EngineProgress(active = true, status = "Listening for incoming offer...")
            TransferForegroundService.update(context, "Waiting to Receive", "Port $port ready")

            val consent = object : ReceiveConsentProvider {
                override fun requestAccept(files: List<IncomingFileOffer>): List<AcceptedFileFd> {
                    val decision = CompletableDeferred<Boolean>()
                    _pendingOffer.value = PendingOffer(files = files, decision = decision)
                    val accepted = runBlocking { decision.await() }
                    _pendingOffer.value = null
                    if (!accepted) return emptyList()

                    return files.mapNotNull { offer ->
                        val pfd = createDownloadDescriptor(offer.relativePath) ?: return@mapNotNull null
                        AcceptedFileFd(fileIndex = offer.fileIndex, fd = pfd.detachFd())
                    }
                }
            }

            val summary = receiveFilesWithFds(
                bindAddr = "0.0.0.0",
                port = port.toUShort(),
                sessionKey = sessionKey,
                freeSpaceBytes = availableBytes().toULong(),
                streams = streams.toUByte(),
                chunkSizeBytes = (chunkSizeMb * 1024 * 1024).toUInt(),
                stateDir = stateDir,
                consent = consent,
                listener = makeListener("Receiving Files"),
            )
            _progress.value = EngineProgress(
                active = false,
                bytesTransferred = summary.bytesTransferred.toLong(),
                totalBytes = summary.bytesTransferred.toLong(),
                mbPerSec = summary.mbPerSec,
                status = String.format(
                    Locale.US,
                    "Received %d file(s) at %.1f MB/s (BLAKE3 verified)",
                    summary.filesTransferred.toInt(),
                    summary.mbPerSec,
                ),
            )
            Result.success(summary)
        } catch (t: Throwable) {
            _pendingOffer.value = null
            _progress.value = EngineProgress(active = false, status = t.message ?: "Receive failed")
            Result.failure(t)
        } finally {
            TransferForegroundService.stop(context)
        }
    }

    suspend fun runLoopbackBenchmark(
        totalMb: Long,
        streams: Int,
        chunkSizeMb: Int,
        encrypted: Boolean,
    ): Result<SpeedTestResult> = withContext(Dispatchers.IO) {
        try {
            val totalBytes = totalMb * 1024L * 1024L
            _progress.value = EngineProgress(active = true, totalBytes = totalBytes, status = "Running loopback...")
            val result = runLoopbackSpeedTest(
                totalBytes = totalBytes.toULong(),
                streams = streams.toUByte(),
                chunkSizeBytes = (chunkSizeMb * 1024 * 1024).toUInt(),
                encrypted = encrypted,
                listener = makeListener("Loopback Benchmark"),
            )
            _progress.value = EngineProgress(
                active = false,
                bytesTransferred = result.bytesTransferred.toLong(),
                totalBytes = result.bytesTransferred.toLong(),
                mbPerSec = result.mbPerSec,
                status = String.format(Locale.US, "Loopback: %.1f MB/s (%d ms)", result.mbPerSec, result.durationMs.toLong()),
            )
            Result.success(result)
        } catch (t: Throwable) {
            _progress.value = EngineProgress(active = false, status = t.message ?: "Benchmark failed")
            Result.failure(t)
        }
    }

    suspend fun runLoopbackSweep(
        totalMb: Long,
        chunkSizeMb: Int,
        encrypted: Boolean,
        onStep: (StreamBenchmarkResult) -> Unit,
    ): Result<List<StreamBenchmarkResult>> = withContext(Dispatchers.IO) {
        val results = mutableListOf<StreamBenchmarkResult>()
        for (streamCount in listOf(1, 2, 4)) {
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

    fun respondToOffer(accept: Boolean) {
        _pendingOffer.value?.decision?.complete(accept)
    }

    /**
     * Phase 4 tuning sweep: compares 1, 2, and 4 parallel TCP streams with the selected chunk size.
     */
    suspend fun runStreamSweep(
        peerAddr: String,
        port: Int,
        sessionKey: ByteArray,
        totalMb: Long,
        chunkSizeMb: Int,
        encrypted: Boolean,
        onStep: (StreamBenchmarkResult) -> Unit,
    ): Result<List<StreamBenchmarkResult>> = withContext(Dispatchers.IO) {
        val results = mutableListOf<StreamBenchmarkResult>()
        for (streamCount in listOf(1, 2, 4)) {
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

    /**
     * Phase 4 one-to-many sending: sends the selected files to each paired peer in sequence,
     * reporting status updates per target.
     */
    suspend fun sendToMany(
        peers: List<PeerTarget>,
        files: List<Triple<Uri, String, Long>>,
        streams: Int,
        chunkSizeMb: Int,
        onPeerStatus: (peerId: String, status: String) -> Unit,
    ) {
        for (peer in peers) {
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
                onPeerStatus(
                    peer.id,
                    String.format(Locale.US, "Done (%.1f MB/s)", summary.mbPerSec),
                )
            }.onFailure { err ->
                onPeerStatus(peer.id, err.message ?: "Failed")
            }
        }
    }

    /**
     * Phase 4 folder sync: scans an OpenDocumentTree URI and transfers all child files
     * preserving sanitized relative paths through detachFd().
     */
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
        cancelActiveTransfer()
        _pendingOffer.value?.decision?.complete(false)
        TransferForegroundService.stop(context)
    }

    private fun createDownloadDescriptor(rawName: String) = runCatching {
        val safeName = sanitizeFileName(rawName).substringAfterLast('/')
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/ZincDrop")
            }
        }
        val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: return@runCatching null
        context.contentResolver.openFileDescriptor(uri, "rw")
    }.getOrNull()
}
