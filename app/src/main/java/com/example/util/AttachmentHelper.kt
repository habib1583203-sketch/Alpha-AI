package com.example.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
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
    val isVideo: Boolean = false,
    val bitmap: Bitmap? = null,
    val inlineBytes: ByteArray? = null,
    val textSnippet: String? = null,
    val chunks: List<DocumentChunk> = emptyList(),
    val diagnostics: DocumentDiagnostics? = null,
    val rejectionOrLimitMessage: String? = null
)

object AttachmentHelper {
    private const val MAX_INLINE_BYTES = 18 * 1024 * 1024 // Safest cap below 20 MB Firebase AI inline limit
    private const val MAX_VIDEO_INLINE_BYTES = 18 * 1024 * 1024L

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

        val ext = fileName.substringAfterLast('.', "").lowercase()
        val rawMime = resolver.getType(uri)
            ?: MimeTypeMap.getFileExtensionFromUrl(fileName)
                ?.lowercase()
                ?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }

        val detectedMime = rawMime ?: when (ext) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "mp4", "m4v" -> "video/mp4"
            "webm" -> "video/webm"
            "mov" -> "video/quicktime"
            "mkv" -> "video/x-matroska"
            "pdf" -> "application/pdf"
            "doc" -> "application/msword"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "txt" -> "text/plain"
            "zip" -> "application/zip"
            "csv" -> "text/csv"
            "md" -> "text/markdown"
            "json" -> "application/json"
            else -> "application/octet-stream"
        }

        val isImage = detectedMime.startsWith("image/")
        val isVideo = detectedMime.startsWith("video/")
        return PendingAttachment(
            uriString = uri.toString(),
            fileName = fileName,
            mimeType = detectedMime,
            sizeBytes = sizeBytes,
            isImage = isImage,
            isVideo = isVideo
        )
    }

    suspend fun persistAndPrepareForAi(
        context: Context,
        pending: PendingAttachment,
        userId: String,
        queryHint: String = ""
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
        val ext = pending.fileName.substringAfterLast('.', "").lowercase()

        when {
            pending.isImage -> {
                val bitmap = decodeScaledBitmap(targetFile.absolutePath, maxDimension = 1024)
                PreparedAttachmentPayload(
                    localPath = targetFile.absolutePath,
                    fileName = pending.fileName,
                    mimeType = pending.mimeType,
                    sizeBytes = actualSize,
                    isImage = true,
                    bitmap = bitmap,
                    diagnostics = DocumentDiagnostics("Image", isSupported = bitmap != null)
                )
            }

            pending.isVideo -> {
                if (actualSize > MAX_VIDEO_INLINE_BYTES) {
                    val note = "Video '${pending.fileName}' is ${formatFileSize(actualSize)}, which exceeds the 18 MB inline analysis limit. Trim or compress the video clip first."
                    PreparedAttachmentPayload(
                        localPath = targetFile.absolutePath,
                        fileName = pending.fileName,
                        mimeType = pending.mimeType,
                        sizeBytes = actualSize,
                        isImage = false,
                        isVideo = true,
                        diagnostics = DocumentDiagnostics("Video", isSupported = false, warningMessage = note),
                        rejectionOrLimitMessage = note
                    )
                } else {
                    val thumb = extractVideoThumbnail(targetFile.absolutePath)
                    val bytes = try { targetFile.readBytes() } catch (_: Exception) { null }
                    PreparedAttachmentPayload(
                        localPath = targetFile.absolutePath,
                        fileName = pending.fileName,
                        mimeType = pending.mimeType,
                        sizeBytes = actualSize,
                        isImage = false,
                        isVideo = true,
                        bitmap = thumb,
                        inlineBytes = bytes,
                        diagnostics = DocumentDiagnostics("Video (${pending.mimeType})", isSupported = bytes != null)
                    )
                }
            }

            ext == "doc" || pending.mimeType == "application/msword" -> {
                val extracted = DocumentProcessor.extractLegacyDocText(targetFile)
                val selected = DocumentProcessor.selectRelevantChunks(extracted.chunks, queryHint)
                val snippet = if (extracted.diagnostics.isSupported && selected.isNotEmpty()) {
                    DocumentProcessor.formatChunksForPrompt(pending.fileName, selected, extracted.diagnostics)
                } else {
                    extracted.diagnostics.warningMessage
                }
                PreparedAttachmentPayload(
                    localPath = targetFile.absolutePath,
                    fileName = pending.fileName,
                    mimeType = pending.mimeType,
                    sizeBytes = actualSize,
                    isImage = false,
                    textSnippet = snippet,
                    chunks = extracted.chunks,
                    diagnostics = extracted.diagnostics,
                    rejectionOrLimitMessage = if (!extracted.diagnostics.isSupported) extracted.diagnostics.warningMessage else null
                )
            }

            ext == "docx" || pending.mimeType == "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> {
                val extracted = DocumentProcessor.extractDocxText(targetFile)
                val selected = DocumentProcessor.selectRelevantChunks(extracted.chunks, queryHint)
                val snippet = if (extracted.diagnostics.isSupported && selected.isNotEmpty()) {
                    DocumentProcessor.formatChunksForPrompt(pending.fileName, selected, extracted.diagnostics)
                } else {
                    extracted.diagnostics.warningMessage
                }
                PreparedAttachmentPayload(
                    localPath = targetFile.absolutePath,
                    fileName = pending.fileName,
                    mimeType = pending.mimeType,
                    sizeBytes = actualSize,
                    isImage = false,
                    textSnippet = snippet,
                    chunks = extracted.chunks,
                    diagnostics = extracted.diagnostics,
                    rejectionOrLimitMessage = if (!extracted.diagnostics.isSupported) extracted.diagnostics.warningMessage else null
                )
            }

            ext == "zip" || pending.mimeType == "application/zip" -> {
                val extracted = DocumentProcessor.inspectZipArchive(targetFile)
                val selected = DocumentProcessor.selectRelevantChunks(extracted.chunks, queryHint)
                val snippet = if (extracted.diagnostics.isSupported && selected.isNotEmpty()) {
                    DocumentProcessor.formatChunksForPrompt(pending.fileName, selected, extracted.diagnostics)
                } else {
                    extracted.diagnostics.warningMessage
                }
                PreparedAttachmentPayload(
                    localPath = targetFile.absolutePath,
                    fileName = pending.fileName,
                    mimeType = pending.mimeType,
                    sizeBytes = actualSize,
                    isImage = false,
                    textSnippet = snippet,
                    chunks = extracted.chunks,
                    diagnostics = extracted.diagnostics,
                    rejectionOrLimitMessage = if (!extracted.diagnostics.isSupported) extracted.diagnostics.warningMessage else null
                )
            }

            ext == "pdf" || pending.mimeType == "application/pdf" -> {
                val pdfDiag = DocumentProcessor.inspectPdf(targetFile)
                val bytes = if (pdfDiag.isSupported && actualSize in 1..MAX_INLINE_BYTES) {
                    try { targetFile.readBytes() } catch (_: Exception) { null }
                } else null
                val note = if (pdfDiag.pageCount != null && pdfDiag.isSupported) {
                    "PDF Metadata: ${pdfDiag.pageCount} page(s), size ${formatFileSize(actualSize)}."
                } else {
                    pdfDiag.warningMessage
                }
                PreparedAttachmentPayload(
                    localPath = targetFile.absolutePath,
                    fileName = pending.fileName,
                    mimeType = pending.mimeType,
                    sizeBytes = actualSize,
                    isImage = false,
                    inlineBytes = bytes,
                    textSnippet = note,
                    diagnostics = pdfDiag,
                    rejectionOrLimitMessage = if (!pdfDiag.isSupported) pdfDiag.warningMessage else null
                )
            }

            isPlainTextLike(pending.mimeType, pending.fileName) -> {
                val rawText = try {
                    targetFile.readText(Charsets.UTF_8)
                } catch (_: Exception) {
                    null
                }
                if (rawText == null) {
                    val diag = DocumentDiagnostics("Text Document", isSupported = false, warningMessage = "Failed to decode text file as UTF-8.")
                    PreparedAttachmentPayload(
                        localPath = targetFile.absolutePath,
                        fileName = pending.fileName,
                        mimeType = pending.mimeType,
                        sizeBytes = actualSize,
                        isImage = false,
                        diagnostics = diag,
                        rejectionOrLimitMessage = diag.warningMessage
                    )
                } else {
                    val preparedText = if (ext == "csv" || pending.mimeType == "text/csv") {
                        DocumentProcessor.summarizeCsv(rawText) + "\n\n" + rawText
                    } else {
                        rawText
                    }
                    val chunks = DocumentProcessor.chunkText(preparedText)
                    val selected = DocumentProcessor.selectRelevantChunks(chunks, queryHint)
                    val diag = DocumentDiagnostics(
                        formatLabel = ext.uppercase().ifBlank { "Text" },
                        isSupported = true,
                        chunkCount = chunks.size,
                        totalChars = rawText.length
                    )
                    val snippet = DocumentProcessor.formatChunksForPrompt(pending.fileName, selected, diag)
                    PreparedAttachmentPayload(
                        localPath = targetFile.absolutePath,
                        fileName = pending.fileName,
                        mimeType = pending.mimeType,
                        sizeBytes = actualSize,
                        isImage = false,
                        textSnippet = snippet,
                        chunks = chunks,
                        diagnostics = diag
                    )
                }
            }

            else -> {
                val unsupportedMsg = "Unsupported or binary file format '${pending.fileName}' (${pending.mimeType}, ${formatFileSize(actualSize)}). Supported formats: Images (JPG/PNG/WebP), Videos (MP4/WebM <=18MB), PDF, DOCX, TXT, MD, CSV, JSON, Code files, and ZIP archives."
                PreparedAttachmentPayload(
                    localPath = targetFile.absolutePath,
                    fileName = pending.fileName,
                    mimeType = pending.mimeType,
                    sizeBytes = actualSize,
                    isImage = false,
                    textSnippet = unsupportedMsg,
                    diagnostics = DocumentDiagnostics(ext.uppercase().ifBlank { "Binary" }, isSupported = false, warningMessage = unsupportedMsg),
                    rejectionOrLimitMessage = unsupportedMsg
                )
            }
        }
    }

    private fun isPlainTextLike(mimeType: String, fileName: String): Boolean {
        if (mimeType.startsWith("text/")) return true
        if (mimeType in setOf("application/json", "application/xml", "application/javascript")) return true
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return ext in setOf(
            "txt", "md", "csv", "json", "xml", "kt", "java", "py", "js", "ts", "tsx",
            "html", "htm", "css", "yml", "yaml", "gradle", "kts", "log", "sql", "sh",
            "c", "h", "cpp", "cc", "hpp", "cs", "php", "go", "rs", "dart", "swift"
        )
    }

    private fun extractVideoThumbnail(path: String): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(path)
            retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } catch (_: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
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

