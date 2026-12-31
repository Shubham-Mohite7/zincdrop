package com.example.zincdrop.engine

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.widget.Toast
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

enum class TransferDirection {
    SENT,
    RECEIVED,
}

data class TransferHistoryItem(
    val id: String,
    val timestampMs: Long,
    val direction: TransferDirection,
    val primaryName: String,
    val fileCount: Int,
    val totalBytes: Long,
    val mbPerSec: Double,
    val contentUri: String? = null,
    val mimeType: String? = null,
)

/**
 * Persists user preferences (device name, turbo mode) and recent sent/received transfers
 * so everyday users can re-open received files directly from the History tab.
 */
class TransferHistoryStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _history = MutableStateFlow(loadHistory())
    val history: StateFlow<List<TransferHistoryItem>> = _history.asStateFlow()

    private val _deviceName = MutableStateFlow(
        prefs.getString(KEY_DEVICE_NAME, null)?.takeIf { it.isNotBlank() } ?: defaultDeviceName()
    )
    val deviceName: StateFlow<String> = _deviceName.asStateFlow()

    private val _turboMode = MutableStateFlow(prefs.getBoolean(KEY_TURBO_MODE, true))
    val turboMode: StateFlow<Boolean> = _turboMode.asStateFlow()

    private val _pinEnabled = MutableStateFlow(prefs.getBoolean(KEY_PIN_ENABLED, false))
    val pinEnabled: StateFlow<Boolean> = _pinEnabled.asStateFlow()

    private val _securityPin = MutableStateFlow(prefs.getString(KEY_SECURITY_PIN, "") ?: "")
    val securityPin: StateFlow<String> = _securityPin.asStateFlow()

    private val _saveLocationUri = MutableStateFlow(prefs.getString(KEY_SAVE_URI, null))
    val saveLocationUri: StateFlow<String?> = _saveLocationUri.asStateFlow()

    private val _saveLocationLabel = MutableStateFlow(
        prefs.getString(KEY_SAVE_LABEL, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_SAVE_LABEL
    )
    val saveLocationLabel: StateFlow<String> = _saveLocationLabel.asStateFlow()

    private val _updateToken = MutableStateFlow(prefs.getString(KEY_UPDATE_TOKEN, "") ?: "")
    val updateToken: StateFlow<String> = _updateToken.asStateFlow()

    fun setUpdateToken(token: String) {
        val clean = token.trim()
        if (clean.isEmpty()) {
            prefs.edit().remove(KEY_UPDATE_TOKEN).apply()
        } else {
            prefs.edit().putString(KEY_UPDATE_TOKEN, clean).apply()
        }
        _updateToken.value = clean
    }

    fun setDeviceName(name: String) {
        val clean = name.trim().ifEmpty { defaultDeviceName() }.take(32)
        prefs.edit().putString(KEY_DEVICE_NAME, clean).apply()
        _deviceName.value = clean
    }

    fun setTurboMode(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_TURBO_MODE, enabled).apply()
        _turboMode.value = enabled
    }

    fun setSecurityPin(pin: String, enabled: Boolean) {
        val cleanPin = pin.filter { it.isDigit() }.take(6)
        val active = enabled && cleanPin.length >= 4
        prefs.edit()
            .putString(KEY_SECURITY_PIN, cleanPin)
            .putBoolean(KEY_PIN_ENABLED, active)
            .apply()
        _securityPin.value = cleanPin
        _pinEnabled.value = active
    }

    fun activePinOrNull(): String? =
        if (_pinEnabled.value && _securityPin.value.length >= 4) _securityPin.value else null

    fun setSaveLocation(treeUri: Uri?) {
        if (treeUri == null) {
            prefs.edit().remove(KEY_SAVE_URI).remove(KEY_SAVE_LABEL).apply()
            _saveLocationUri.value = null
            _saveLocationLabel.value = DEFAULT_SAVE_LABEL
            return
        }
        val label = friendlyTreeLabel(treeUri)
        prefs.edit()
            .putString(KEY_SAVE_URI, treeUri.toString())
            .putString(KEY_SAVE_LABEL, label)
            .apply()
        _saveLocationUri.value = treeUri.toString()
        _saveLocationLabel.value = label
    }

    private fun friendlyTreeLabel(treeUri: Uri): String {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull().orEmpty()
        if (docId.isBlank()) return "Custom Folder"
        val clean = docId.substringAfter(':', docId).trim('/')
        return clean.ifBlank { "Internal Storage" }
    }

    fun addRecord(item: TransferHistoryItem) {
        val updated = (listOf(item) + _history.value).take(MAX_HISTORY_ITEMS)
        _history.value = updated
        saveHistory(updated)
    }

    fun clearHistory() {
        _history.value = emptyList()
        prefs.edit().remove(KEY_HISTORY_JSON).apply()
    }

    private fun loadHistory(): List<TransferHistoryItem> {
        val raw = prefs.getString(KEY_HISTORY_JSON, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val dirStr = obj.optString("direction", "RECEIVED")
                    val dir = runCatching { TransferDirection.valueOf(dirStr) }
                        .getOrDefault(TransferDirection.RECEIVED)
                    add(
                        TransferHistoryItem(
                            id = obj.optString("id", i.toString()),
                            timestampMs = obj.optLong("timestampMs", 0L),
                            direction = dir,
                            primaryName = obj.optString("primaryName", "File"),
                            fileCount = obj.optInt("fileCount", 1),
                            totalBytes = obj.optLong("totalBytes", 0L),
                            mbPerSec = obj.optDouble("mbPerSec", 0.0),
                            contentUri = obj.optString("contentUri", "").ifBlank { null },
                            mimeType = obj.optString("mimeType", "").ifBlank { null },
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun saveHistory(items: List<TransferHistoryItem>) {
        val arr = JSONArray()
        for (item in items) {
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("timestampMs", item.timestampMs)
                    put("direction", item.direction.name)
                    put("primaryName", item.primaryName)
                    put("fileCount", item.fileCount)
                    put("totalBytes", item.totalBytes)
                    put("mbPerSec", item.mbPerSec)
                    put("contentUri", item.contentUri.orEmpty())
                    put("mimeType", item.mimeType.orEmpty())
                }
            )
        }
        prefs.edit().putString(KEY_HISTORY_JSON, arr.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "zincdrop_prefs"
        private const val KEY_DEVICE_NAME = "device_name"
        private const val KEY_TURBO_MODE = "turbo_mode"
        private const val KEY_PIN_ENABLED = "pin_enabled"
        private const val KEY_SECURITY_PIN = "security_pin"
        private const val KEY_SAVE_URI = "save_location_uri"
        private const val KEY_SAVE_LABEL = "save_location_label"
        private const val KEY_UPDATE_TOKEN = "github_update_token"
        private const val KEY_HISTORY_JSON = "transfer_history_v1"
        private const val MAX_HISTORY_ITEMS = 50
        const val DEFAULT_SAVE_LABEL = "Downloads/ZincDrop"

        fun defaultDeviceName(): String {
            val model = Build.MODEL.orEmpty().trim()
            return if (model.isNotEmpty()) model else "Android Phone"
        }

        fun openHistoryItem(context: Context, item: TransferHistoryItem) {
            val uriStr = item.contentUri
            if (uriStr.isNullOrBlank()) {
                Toast.makeText(context, "Saved in Downloads/ZincDrop", Toast.LENGTH_SHORT).show()
                return
            }
            val uri = Uri.parse(uriStr)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, item.mimeType ?: "*/*")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val opened = runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (!opened) {
                Toast.makeText(context, "Saved in Downloads/ZincDrop", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
