package com.example.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.example.model.PendingAttachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

data class PreparedAttachmentPayload(
    val localPath: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val isImage: Boolean,
    val bitmap: Bitmap? = null,
    val inlineBytes: ByteArray? = null,
    val textSnippet: String? = null
)

object AttachmentHelper {
    private const val MAX_INLINE_BYTES = 10 * 1024 * 1024 // 10 MB (safely under 20 MB Gemini inline limit)
    private const val MAX_TEXT_CHARS = 40_000

    fun inspectUri(context: Context, uri: Uri): PendingAttachment {
        val resolver = context.contentResolver
        var fileName = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "attachment"
        var sizeBytes = 0L

        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            val file = File(uri.path!!)
            if (file.exists()) {
                fileName = file.name
                sizeBytes = file.length()
            }
        } else {
            resolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (cursor.moveToFirst()) {
                    if (nameIdx >= 0) fileName = cursor.getString(nameIdx) ?: fileName
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) sizeBytes = cursor.getLong(sizeIdx)
                }
            }
        }

        val detectedMime = resolver.getType(uri)
            ?: MimeTypeMap.getFileExtensionFromUrl(fileName)
                ?.lowercase()
                ?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }
            ?: when (fileName.substringAfterLast('.', "").lowercase()) {
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                "webp" -> "image/webp"
                else -> "application/octet-stream"
            }

        val isImage = detectedMime.startsWith("image/")
        return PendingAttachment(
            uriString = uri.toString(),
            fileName = fileName,
            mimeType = detectedMime,
            sizeBytes = sizeBytes,
            isImage = isImage
        )
    }

    suspend fun persistAndPrepareForAi(
        context: Context,
        pending: PendingAttachment,
        userId: String
    ): PreparedAttachmentPayload? = withContext(Dispatchers.IO) {
        val uri = Uri.parse(pending.uriString)
        val safeUserDir = userId.replace(Regex("[^A-Za-z0-9_\\-]"), "_")
        val targetDir = File(context.filesDir, "attachments/$safeUserDir").apply { mkdirs() }
        val sanitizedName = pending.fileName.replace(Regex("[^A-Za-z0-9._\\-]"), "_")
        val targetFile = File(targetDir, "${UUID.randomUUID()}_$sanitizedName")

        val copiedOk = try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(targetFile).use { output ->
                    input.copyTo(output)
                }
            } != null
        } catch (_: Exception) {
            false
        }

        if (!copiedOk || !targetFile.exists()) return@withContext null

        val actualSize = targetFile.length()
        if (pending.isImage) {
            val bitmap = decodeScaledBitmap(targetFile.absolutePath, maxDimension = 1024)
            PreparedAttachmentPayload(
                localPath = targetFile.absolutePath,
                fileName = pending.fileName,
                mimeType = pending.mimeType,
                sizeBytes = actualSize,
                isImage = true,
                bitmap = bitmap
            )
        } else if (isPlainTextLike(pending.mimeType, pending.fileName)) {
            val text = try {
                targetFile.readText(Charsets.UTF_8).take(MAX_TEXT_CHARS)
            } catch (_: Exception) {
                null
            }
            PreparedAttachmentPayload(
                localPath = targetFile.absolutePath,
                fileName = pending.fileName,
                mimeType = pending.mimeType,
                sizeBytes = actualSize,
                isImage = false,
                textSnippet = text
            )
        } else {
            val bytes = if (actualSize in 1..MAX_INLINE_BYTES) {
                try {
                    targetFile.readBytes()
                } catch (_: Exception) {
                    null
                }
            } else null

            PreparedAttachmentPayload(
                localPath = targetFile.absolutePath,
                fileName = pending.fileName,
                mimeType = pending.mimeType,
                sizeBytes = actualSize,
                isImage = false,
                inlineBytes = bytes
            )
        }
    }

    private fun isPlainTextLike(mimeType: String, fileName: String): Boolean {
        if (mimeType.startsWith("text/")) return true
        if (mimeType in setOf("application/json", "application/xml", "application/javascript")) return true
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return ext in setOf(
            "txt", "md", "csv", "json", "xml", "kt", "java", "py", "js", "ts",
            "html", "css", "yml", "yaml", "gradle", "kts", "log", "sql", "sh"
        )
    }

    private fun decodeScaledBitmap(path: String, maxDimension: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sampleSize = 1
            while (bounds.outWidth / sampleSize > maxDimension || bounds.outHeight / sampleSize > maxDimension) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            BitmapFactory.decodeFile(path, decodeOpts)
        } catch (_: Exception) {
            null
        }
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes <= 0L) return "File"
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        return when {
            mb >= 1.0 -> String.format("%.1f MB", mb)
            kb >= 1.0 -> String.format("%.0f KB", kb)
            else -> "$bytes B"
        }
    }
}
