package com.example.zincdrop.engine

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import uniffi.zincdrop_core.sanitizeFileName

data class StreamBenchmarkResult(
    val streams: Int,
    val mbPerSec: Double,
    val durationMs: Long,
    val chunkSizeMb: Int,
    val encrypted: Boolean,
)

data class PeerTarget(
    val id: String,
    val name: String,
    val ip: String,
    val port: Int,
    val sessionKey: ByteArray,
    val status: String = "Ready",
)

data class FolderFileEntry(
    val uri: Uri,
    val relativePath: String,
    val sizeBytes: Long,
)

/**
 * Walks an Android SAF document tree (OpenDocumentTree) and returns all files
 * with sanitized relative paths ready for detachFd() transfer.
 */
object FolderTreeScanner {
    fun scan(context: Context, treeUri: Uri): List<FolderFileEntry> {
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val results = mutableListOf<FolderFileEntry>()
        walkDirectory(context, treeUri, rootDocId, prefix = "", results = results)
        return results
    }

    private fun walkDirectory(
        context: Context,
        treeUri: Uri,
        parentDocId: String,
        prefix: String,
        results: MutableList<FolderFileEntry>,
    ) {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )

        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val sizeIdx = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_SIZE)

            while (cursor.moveToNext()) {
                val docId = cursor.getString(idIdx)
                val name = cursor.getString(nameIdx) ?: continue
                val mime = cursor.getString(mimeIdx) ?: ""
                val size = if (cursor.isNull(sizeIdx)) 0L else cursor.getLong(sizeIdx)
                val rawRel = if (prefix.isEmpty()) name else "$prefix/$name"

                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    walkDirectory(context, treeUri, docId, rawRel, results)
                } else {
                    val safeRel = runCatching { sanitizeFileName(rawRel) }.getOrNull() ?: continue
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    results += FolderFileEntry(
                        uri = docUri,
                        relativePath = safeRel,
                        sizeBytes = size,
                    )
                }
            }
        }
    }
}
