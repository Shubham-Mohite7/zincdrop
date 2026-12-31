package com.example.zincdrop.engine

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.example.zincdrop.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class RemoteReleaseInfo(
    val tag: String,
    val versionName: String,
    val versionCode: Int,
    val apkName: String,
    val apkApiUrl: String,
    val apkBrowserUrl: String,
    val apkSizeBytes: Long,
    val expectedSha256: String?,
    val releaseNotes: String,
    val htmlUrl: String,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data class UpToDate(val versionName: String, val versionCode: Int) : UpdateState
    data class Available(val release: RemoteReleaseInfo) : UpdateState
    data class Downloading(val percent: Int, val downloadedBytes: Long, val totalBytes: Long) : UpdateState
    data class ReadyToInstall(
        val apkFile: File,
        val versionName: String,
        val sha256Verified: Boolean,
        val signatureMatchesInstalled: Boolean,
    ) : UpdateState
    data object NeedsAuthOrLocalApk : UpdateState
    data class Error(val message: String) : UpdateState
}

/**
 * Checks GitHub Releases for newer ZincDrop versions, downloads the APK into cacheDir/updates,
 * verifies SHA-256 and signing certificate compatibility, and launches Android's in-place installer.
 */
class AppUpdater(private val context: Context) {
    private val appContext = context.applicationContext

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val updatesDir: File
        get() = File(appContext.cacheDir, "updates").apply { mkdirs() }

    suspend fun checkForUpdates(token: String?) = withContext(Dispatchers.IO) {
        _state.value = UpdateState.Checking
        val cleanToken = token?.trim()?.takeIf { it.isNotEmpty() }

        try {
            val latestResult = fetchReleaseJson(
                "https://api.github.com/repos/${BuildConfig.GITHUB_REPO}/releases/latest",
                cleanToken,
            )
            val releaseObj = when {
                latestResult.first == 200 && latestResult.second != null -> JSONObject(latestResult.second!!)
                latestResult.first == 404 || latestResult.first == 401 || latestResult.first == 403 -> {
                    // Fallback to releases list (works if only prereleases exist, or detects private repo auth requirement).
                    val listRes = fetchReleaseJson(
                        "https://api.github.com/repos/${BuildConfig.GITHUB_REPO}/releases?per_page=5",
                        cleanToken,
                    )
                    if (listRes.first == 401 || listRes.first == 403 || listRes.first == 404) {
                        _state.value = UpdateState.NeedsAuthOrLocalApk
                        return@withContext
                    }
                    if (listRes.first != 200 || listRes.second.isNullOrBlank()) {
                        _state.value = UpdateState.Error("Could not reach update server (HTTP ${listRes.first}).")
                        return@withContext
                    }
                    val arr = JSONArray(listRes.second!!)
                    if (arr.length() == 0) {
                        _state.value = UpdateState.UpToDate(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
                        return@withContext
                    }
                    arr.getJSONObject(0)
                }
                else -> {
                    _state.value = UpdateState.Error("Update check failed (HTTP ${latestResult.first}).")
                    return@withContext
                }
            }

            val parsed = parseRelease(releaseObj, cleanToken)
            if (parsed == null) {
                _state.value = UpdateState.Error("No compatible arm64-v8a APK found in the latest release.")
                return@withContext
            }

            val currentCode = BuildConfig.VERSION_CODE
            val newer = parsed.versionCode > currentCode ||
                (parsed.versionCode == currentCode && parsed.versionName != BuildConfig.VERSION_NAME &&
                    compareSemver(parsed.versionName, BuildConfig.VERSION_NAME) > 0)

            _state.value = if (newer) {
                UpdateState.Available(parsed)
            } else {
                UpdateState.UpToDate(BuildConfig.VERSION_NAME, currentCode)
            }
        } catch (t: Throwable) {
            _state.value = UpdateState.Error(
                t.message?.takeIf { it.isNotBlank() } ?: "Network unavailable. Connect to Wi-Fi or cellular to check."
            )
        }
    }

    suspend fun downloadAndVerify(release: RemoteReleaseInfo, token: String?) = withContext(Dispatchers.IO) {
        val cleanToken = token?.trim()?.takeIf { it.isNotEmpty() }
        updatesDir.listFiles()?.forEach { it.delete() }
        val targetApk = File(updatesDir, release.apkName.ifBlank { "zincdrop-update.apk" })

        try {
            val downloadUrl = if (cleanToken != null) release.apkApiUrl else release.apkBrowserUrl
            downloadWithRedirects(
                urlStr = downloadUrl,
                token = cleanToken,
                useOctetAccept = cleanToken != null,
                destFile = targetApk,
                expectedTotal = release.apkSizeBytes,
            )

            val actualSha = computeSha256(targetApk)
            val expectedSha = release.expectedSha256?.lowercase()
            if (expectedSha != null && actualSha != expectedSha) {
                targetApk.delete()
                _state.value = UpdateState.Error("Downloaded update failed SHA-256 verification.")
                return@withContext
            }

            val sigMatches = verifyPackageCompatibility(targetApk)
            _state.value = UpdateState.ReadyToInstall(
                apkFile = targetApk,
                versionName = release.versionName,
                sha256Verified = expectedSha != null,
                signatureMatchesInstalled = sigMatches,
            )
        } catch (t: Throwable) {
            targetApk.delete()
            _state.value = UpdateState.Error(
                t.message?.takeIf { it.isNotBlank() } ?: "Failed to download update."
            )
        }
    }

    fun prepareLocalApk(uri: Uri) {
        runCatching {
            updatesDir.listFiles()?.forEach { it.delete() }
            val dest = File(updatesDir, "zincdrop-local-update.apk")
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(dest).use { out ->
                    input.copyTo(out, bufferSize = 256 * 1024)
                }
            } ?: error("Could not read selected APK")
            val archiveInfo = appContext.packageManager.getPackageArchiveInfo(dest.absolutePath, 0)
            if (archiveInfo == null || archiveInfo.packageName != appContext.packageName) {
                dest.delete()
                _state.value = UpdateState.Error("Selected file is not a valid ZincDrop APK.")
                return
            }
            val sigMatches = verifyPackageCompatibility(dest)
            val vName = archiveInfo.versionName ?: "Selected APK"
            _state.value = UpdateState.ReadyToInstall(
                apkFile = dest,
                versionName = vName,
                sha256Verified = false,
                signatureMatchesInstalled = sigMatches,
            )
        }.onFailure { err ->
            _state.value = UpdateState.Error(err.message ?: "Could not open APK file.")
        }
    }

    fun canRequestPackageInstalls(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            appContext.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun openInstallPermissionSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${appContext.packageName}"),
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
        }
    }

    fun launchInstaller(apkFile: File): Boolean {
        if (!apkFile.exists()) return false
        return runCatching {
            val contentUri = FileProvider.getUriForFile(
                appContext,
                "${appContext.packageName}.fileprovider",
                apkFile,
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun reset() {
        _state.value = UpdateState.Idle
    }

    private fun fetchReleaseJson(urlStr: String, token: String?): Pair<Int, String?> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", "ZincDrop/${BuildConfig.VERSION_NAME}")
            if (token != null) {
                setRequestProperty("Authorization", "Bearer $token")
            }
        }
        return try {
            val code = conn.responseCode
            val body = if (code in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else {
                null
            }
            code to body
        } finally {
            conn.disconnect()
        }
    }

    private fun parseRelease(obj: JSONObject, token: String?): RemoteReleaseInfo? {
        val tag = obj.optString("tag_name", "").ifBlank { return null }
        val notes = obj.optString("body", "").trim()
        val htmlUrl = obj.optString("html_url", "https://github.com/${BuildConfig.GITHUB_REPO}/releases")
        val assets = obj.optJSONArray("assets") ?: return null

        var apkName = ""
        var apkApiUrl = ""
        var apkBrowserUrl = ""
        var apkSize = 0L
        var versionJsonMeta: Pair<String, String>? = null
        var shaAssetMeta: Pair<String, String>? = null

        for (i in 0 until assets.length()) {
            val asset = assets.getJSONObject(i)
            val name = asset.optString("name", "")
            val apiUrl = asset.optString("url", "")
            val browserUrl = asset.optString("browser_download_url", "")
            when {
                name.endsWith(".apk") && (apkName.isEmpty() || name.contains("arm64")) -> {
                    apkName = name
                    apkApiUrl = apiUrl
                    apkBrowserUrl = browserUrl
                    apkSize = asset.optLong("size", 0L)
                }
                name == "version.json" -> versionJsonMeta = apiUrl to browserUrl
                name == "SHA256SUMS.txt" -> shaAssetMeta = apiUrl to browserUrl
            }
        }
        if (apkName.isEmpty()) return null

        var versionName = tag.removePrefix("v").substringBefore("-build.")
        var versionCode = extractBuildCode(tag)
        var sha256: String? = null

        if (versionJsonMeta != null) {
            val url = if (token != null) versionJsonMeta.first else versionJsonMeta.second
            fetchSmallText(url, token)?.let { jsonStr ->
                runCatching {
                    val vObj = JSONObject(jsonStr)
                    val vn = vObj.optString("versionName", "")
                    val vc = vObj.optInt("versionCode", 0)
                    val sha = vObj.optString("sha256", "")
                    if (vn.isNotBlank()) versionName = vn
                    if (vc > 0) versionCode = vc
                    if (sha.length == 64) sha256 = sha
                }
            }
        }

        if (sha256 == null && shaAssetMeta != null) {
            val url = if (token != null) shaAssetMeta.first else shaAssetMeta.second
            fetchSmallText(url, token)?.lineSequence()?.forEach { line ->
                val parts = line.trim().split(Regex("\\s+"))
                if (parts.size >= 2 && parts[0].length == 64 && parts[1].endsWith(apkName)) {
                    sha256 = parts[0]
                }
            }
        }

        return RemoteReleaseInfo(
            tag = tag,
            versionName = versionName,
            versionCode = versionCode,
            apkName = apkName,
            apkApiUrl = apkApiUrl,
            apkBrowserUrl = apkBrowserUrl,
            apkSizeBytes = apkSize,
            expectedSha256 = sha256,
            releaseNotes = notes,
            htmlUrl = htmlUrl,
        )
    }

    private fun fetchSmallText(urlStr: String, token: String?): String? {
        return runCatching {
            val tmp = File.createTempFile("zd_meta", ".txt", appContext.cacheDir)
            try {
                downloadWithRedirects(
                    urlStr = urlStr,
                    token = token,
                    useOctetAccept = token != null,
                    destFile = tmp,
                    expectedTotal = 0L,
                    emitProgress = false,
                )
                tmp.readText()
            } finally {
                tmp.delete()
            }
        }.getOrNull()
    }

    private fun downloadWithRedirects(
        urlStr: String,
        token: String?,
        useOctetAccept: Boolean,
        destFile: File,
        expectedTotal: Long,
        emitProgress: Boolean = true,
    ) {
        var currentUrl = urlStr
        var includeAuth = token != null
        repeat(5) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "ZincDrop/${BuildConfig.VERSION_NAME}")
                if (useOctetAccept && includeAuth) {
                    setRequestProperty("Accept", "application/octet-stream")
                }
                if (includeAuth && token != null) {
                    setRequestProperty("Authorization", "Bearer $token")
                }
            }
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: error("Redirect missing Location")
                    val nextHost = URL(loc).host
                    val prevHost = URL(currentUrl).host
                    // Never send GitHub Bearer token to pre-signed AWS/CDN download hosts.
                    if (!nextHost.equals(prevHost, ignoreCase = true)) {
                        includeAuth = false
                    }
                    currentUrl = loc
                    return@repeat
                }
                if (code !in 200..299) {
                    error("Download failed (HTTP $code)")
                }
                val total = conn.contentLengthLong.takeIf { it > 0L } ?: expectedTotal
                var downloaded = 0L
                val buf = ByteArray(64 * 1024)
                conn.inputStream.use { input ->
                    FileOutputStream(destFile).use { out ->
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            downloaded += n
                            if (emitProgress) {
                                val pct = if (total > 0L) ((downloaded * 100L) / total).toInt().coerceIn(0, 100) else 0
                                _state.value = UpdateState.Downloading(pct, downloaded, total)
                            }
                        }
                    }
                }
                return
            } finally {
                conn.disconnect()
            }
        }
        error("Too many redirects while downloading update")
    }

    private fun verifyPackageCompatibility(apkFile: File): Boolean {
        return runCatching {
            val pm = appContext.packageManager
            val flags = PackageManager.GET_SIGNING_CERTIFICATES
            val archiveInfo = pm.getPackageArchiveInfo(apkFile.absolutePath, flags) ?: return false
            if (archiveInfo.packageName != appContext.packageName) return false

            val installedInfo = pm.getPackageInfo(appContext.packageName, flags)
            val newSigs = archiveInfo.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet()
            val oldSigs = installedInfo.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet()
            !newSigs.isNullOrEmpty() && newSigs == oldSigs
        }.getOrDefault(false)
    }

    private fun computeSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        file.inputStream().use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun extractBuildCode(tag: String): Int {
        val buildPart = tag.substringAfter("-build.", "").toIntOrNull()
        if (buildPart != null) return buildPart
        val parts = tag.removePrefix("v").split(".")
        return parts.lastOrNull()?.toIntOrNull() ?: 0
    }

    private fun compareSemver(a: String, b: String): Int {
        val pa = a.split(".").map { it.toIntOrNull() ?: 0 }
        val pb = b.split(".").map { it.toIntOrNull() ?: 0 }
        val n = maxOf(pa.size, pb.size)
        for (i in 0 until n) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }
}
