package com.example.util

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.StringReader
import java.util.zip.ZipInputStream

data class DocumentChunk(
    val index: Int,
    val totalChunks: Int,
    val heading: String,
    val content: String
)

data class DocumentDiagnostics(
    val formatLabel: String,
    val isSupported: Boolean = true,
    val isEncrypted: Boolean = false,
    val pageCount: Int? = null,
    val chunkCount: Int = 0,
    val totalChars: Int = 0,
    val warningMessage: String? = null
)

data class DocumentExtractResult(
    val extractedText: String?,
    val chunks: List<DocumentChunk>,
    val diagnostics: DocumentDiagnostics
)

object DocumentProcessor {
    private const val MAX_ZIP_ENTRIES = 60
    private const val MAX_ZIP_ENTRY_BYTES = 2 * 1024 * 1024 // 2 MB per uncompressed entry
    private const val MAX_ZIP_TOTAL_TEXT_BYTES = 4 * 1024 * 1024 // 4 MB total uncompressed cap
    const val DEFAULT_CHUNK_SIZE = 3500
    const val DEFAULT_CHUNK_OVERLAP = 250
    const val MAX_GEMINI_INLINE_BYTES = 20 * 1024 * 1024L

    fun chunkText(
        rawText: String,
        chunkSize: Int = DEFAULT_CHUNK_SIZE,
        overlap: Int = DEFAULT_CHUNK_OVERLAP
    ): List<DocumentChunk> {
        val cleaned = rawText.trim()
        if (cleaned.isBlank()) return emptyList()
        val safeChunk = chunkSize.coerceIn(400, 12_000)
        val safeOverlap = overlap.coerceIn(0, safeChunk / 3)
        if (cleaned.length <= safeChunk) {
            return listOf(DocumentChunk(index = 1, totalChunks = 1, heading = "Section 1/1", content = cleaned))
        }

        val slices = mutableListOf<String>()
        var start = 0
        while (start < cleaned.length) {
            val end = (start + safeChunk).coerceAtMost(cleaned.length)
            slices.add(cleaned.substring(start, end))
            if (end >= cleaned.length) break
            val nextStart = (end - safeOverlap).coerceAtLeast(start + 1)
            start = nextStart
        }

        return slices.mapIndexed { idx, body ->
            DocumentChunk(
                index = idx + 1,
                totalChunks = slices.size,
                heading = "Page/Chunk ${idx + 1}/${slices.size}",
                content = body
            )
        }
    }

    fun selectRelevantChunks(
        chunks: List<DocumentChunk>,
        query: String,
        maxChunks: Int = 4
    ): List<DocumentChunk> {
        if (chunks.isEmpty()) return emptyList()
        if (chunks.size <= maxChunks) return chunks

        val terms = query.lowercase()
            .split(Regex("[^a-z0-9\\u0600-\\u06ff]+"))
            .filter { it.length >= 3 }
            .toSet()

        if (terms.isEmpty()) {
            return chunks.take(maxChunks)
        }

        val scored = chunks.map { chunk ->
            val lower = chunk.content.lowercase()
            val hits = terms.sumOf { term ->
                var count = 0
                var idx = lower.indexOf(term)
                while (idx >= 0 && count < 8) {
                    count++
                    idx = lower.indexOf(term, idx + term.length)
                }
                count
            }
            chunk to hits
        }

        val matches = scored
            .filter { it.second > 0 }
            .sortedByDescending { it.second }
            .take(maxChunks)
            .map { it.first }

        return if (matches.isNotEmpty()) {
            // Always keep chunk 1 for document title/context if room allows
            val first = chunks.first()
            if (first !in matches && matches.size < maxChunks) {
                (listOf(first) + matches).sortedBy { it.index }
            } else {
                matches.sortedBy { it.index }
            }
        } else {
            chunks.take(maxChunks)
        }
    }

    fun formatChunksForPrompt(
        fileName: String,
        chunks: List<DocumentChunk>,
        diagnostics: DocumentDiagnostics
    ): String {
        return buildString {
            append("[Document: ").append(fileName)
            append(" | Format: ").append(diagnostics.formatLabel)
            if (diagnostics.pageCount != null) {
                append(" | Pages: ").append(diagnostics.pageCount)
            }
            if (diagnostics.chunkCount > 1) {
                append(" | Showing ").append(chunks.size).append(" of ").append(diagnostics.chunkCount).append(" chunks")
            }
            append("]\n")
            if (!diagnostics.warningMessage.isNullOrBlank()) {
                append("Note: ").append(diagnostics.warningMessage).append("\n")
            }
            chunks.forEach { chunk ->
                append("\n--- ").append(chunk.heading).append(" ---\n")
                append(chunk.content).append("\n")
            }
        }.trim()
    }

    fun isSafeZipEntryName(entryName: String): Boolean {
        if (entryName.isBlank()) return false
        if (entryName.startsWith("/") || entryName.startsWith("\\")) return false
        if (entryName.contains(":\\") || entryName.contains(":/")) return false
        val segments = entryName.replace('\\', '/').split('/')
        return segments.none { it == ".." }
    }

    fun extractDocxText(file: File): DocumentExtractResult {
        if (!file.exists()) {
            return DocumentExtractResult(
                extractedText = null,
                chunks = emptyList(),
                diagnostics = DocumentDiagnostics("DOCX", isSupported = false, warningMessage = "File not found.")
            )
        }
        return try {
            var documentXml: String? = null
            ZipInputStream(FileInputStream(file)).use { zis ->
                var entries = 0
                var entry = zis.nextEntry
                while (entry != null && entries < MAX_ZIP_ENTRIES) {
                    entries++
                    val name = entry.name.orEmpty()
                    if (!isSafeZipEntryName(name)) {
                        return DocumentExtractResult(
                            extractedText = null,
                            chunks = emptyList(),
                            diagnostics = DocumentDiagnostics(
                                formatLabel = "DOCX",
                                isSupported = false,
                                warningMessage = "Rejected archive due to unsafe path traversal entry."
                            )
                        )
                    }
                    if (!entry.isDirectory && name.equals("word/document.xml", ignoreCase = true)) {
                        documentXml = readBoundedEntryText(zis, MAX_ZIP_ENTRY_BYTES)
                        break
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }

            if (documentXml.isNullOrBlank()) {
                return DocumentExtractResult(
                    extractedText = null,
                    chunks = emptyList(),
                    diagnostics = DocumentDiagnostics(
                        formatLabel = "DOCX",
                        isSupported = false,
                        warningMessage = "Could not locate word/document.xml inside this DOCX file (it may be encrypted or corrupted)."
                    )
                )
            }

            val parsed = parseWordDocumentXml(documentXml!!)
            val chunks = chunkText(parsed)
            DocumentExtractResult(
                extractedText = parsed,
                chunks = chunks,
                diagnostics = DocumentDiagnostics(
                    formatLabel = "DOCX",
                    isSupported = true,
                    chunkCount = chunks.size,
                    totalChars = parsed.length
                )
            )
        } catch (e: Exception) {
            DocumentExtractResult(
                extractedText = null,
                chunks = emptyList(),
                diagnostics = DocumentDiagnostics(
                    formatLabel = "DOCX",
                    isSupported = false,
                    warningMessage = "Unable to read DOCX file (${e.localizedMessage ?: "corrupt archive"})."
                )
            )
        }
    }

    internal fun parseWordDocumentXml(xml: String): String {
        val factory = XmlPullParserFactory.newInstance()
        val parser = factory.newPullParser()
        parser.setInput(StringReader(xml))

        val out = StringBuilder()
        var currentPara = StringBuilder()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val localName = parser.name.orEmpty().substringAfterLast(':')
                    if (localName == "t" || localName == "delText") {
                        currentPara.append(parser.nextText())
                    } else if (localName == "tab") {
                        currentPara.append('\t')
                    } else if (localName == "br") {
                        currentPara.append('\n')
                    }
                }
                XmlPullParser.END_TAG -> {
                    val localName = parser.name.orEmpty().substringAfterLast(':')
                    if (localName == "p" || localName == "tr") {
                        val line = currentPara.toString().trim()
                        if (line.isNotEmpty()) {
                            out.append(line).append("\n")
                        }
                        currentPara = StringBuilder()
                    }
                }
            }
            event = parser.next()
        }
        val tail = currentPara.toString().trim()
        if (tail.isNotEmpty()) out.append(tail)
        return out.toString().trim()
    }

    fun extractLegacyDocText(file: File): DocumentExtractResult {
        if (!file.exists()) {
            return DocumentExtractResult(
                extractedText = null,
                chunks = emptyList(),
                diagnostics = DocumentDiagnostics("DOC", isSupported = false, warningMessage = "File not found.")
            )
        }
        return try {
            val header = ByteArray(16)
            val headerLen = FileInputStream(file).use { it.read(header) }.coerceAtLeast(0)
            // ZIP/DOCX saved with .doc extension
            if (headerLen >= 4 && header[0] == 0x50.toByte() && header[1] == 0x4B.toByte() &&
                header[2] == 0x03.toByte() && header[3] == 0x04.toByte()
            ) {
                return extractDocxText(file)
            }
            // Legacy Word 97-2003 binary OLE2 Compound File
            val isOle2 = headerLen >= 8 &&
                header[0] == 0xD0.toByte() && header[1] == 0xCF.toByte() &&
                header[2] == 0x11.toByte() && header[3] == 0xE0.toByte() &&
                header[4] == 0xA1.toByte() && header[5] == 0xB1.toByte() &&
                header[6] == 0x1A.toByte() && header[7] == 0xE1.toByte()
            if (isOle2) {
                return DocumentExtractResult(
                    extractedText = null,
                    chunks = emptyList(),
                    diagnostics = DocumentDiagnostics(
                        formatLabel = "DOC (Binary Word 97-2003)",
                        isSupported = false,
                        warningMessage = "Legacy binary .doc (Word 97-2003 OLE2) cannot be parsed reliably on-device. Save or export the file as .docx or .pdf and upload again."
                    )
                )
            }

            val rawBytes = file.readBytes()
            if (rawBytes.size > 4 * 1024 * 1024) {
                return DocumentExtractResult(
                    extractedText = null,
                    chunks = emptyList(),
                    diagnostics = DocumentDiagnostics(
                        formatLabel = "DOC",
                        isSupported = false,
                        warningMessage = "Text .doc file exceeds the 4 MB local text parsing limit."
                    )
                )
            }
            val rawText = rawBytes.toString(Charsets.UTF_8)
            val prefix = rawText.trimStart().lowercase()
            val (label, cleanText) = when {
                prefix.startsWith("{\\rtf") -> {
                    val strippedRtf = rawText
                        .replace(Regex("\\{\\\\\\*\\\\[a-zA-Z0-9]+[^}]*\\}"), " ")
                        .replace(Regex("\\\\par\\b|\\\\line\\b"), "\n")
                        .replace(Regex("\\\\[a-zA-Z]+-?\\d*\\s?"), " ")
                        .replace("{", "")
                        .replace("}", "")
                        .replace(Regex("[ \\t]+"), " ")
                        .trim()
                    "DOC (RTF)" to strippedRtf
                }
                prefix.startsWith("<html") || prefix.startsWith("<!doctype") || prefix.startsWith("<?xml") -> {
                    val strippedHtml = rawText
                        .replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
                        .replace(Regex("<[^>]+>"), " ")
                        .replace("&nbsp;", " ")
                        .replace("&amp;", "&")
                        .replace(Regex("\\s+"), " ")
                        .trim()
                    "DOC (HTML/XML)" to strippedHtml
                }
                rawBytes.none { it == 0.toByte() } -> {
                    "DOC (Plain Text)" to rawText.trim()
                }
                else -> {
                    return DocumentExtractResult(
                        extractedText = null,
                        chunks = emptyList(),
                        diagnostics = DocumentDiagnostics(
                            formatLabel = "DOC",
                            isSupported = false,
                            warningMessage = "Unsupported binary .doc encoding. Please save or export as .docx or .pdf."
                        )
                    )
                }
            }
            val chunks = chunkText(cleanText)
            DocumentExtractResult(
                extractedText = cleanText,
                chunks = chunks,
                diagnostics = DocumentDiagnostics(
                    formatLabel = label,
                    isSupported = cleanText.isNotBlank(),
                    chunkCount = chunks.size,
                    totalChars = cleanText.length,
                    warningMessage = if (cleanText.isBlank()) "No readable text found in .doc file." else null
                )
            )
        } catch (e: Exception) {
            DocumentExtractResult(
                extractedText = null,
                chunks = emptyList(),
                diagnostics = DocumentDiagnostics(
                    formatLabel = "DOC",
                    isSupported = false,
                    warningMessage = "Could not inspect .doc file (${e.localizedMessage ?: "read error"})."
                )
            )
        }
    }

    fun inspectZipArchive(file: File): DocumentExtractResult {
        if (!file.exists()) {
            return DocumentExtractResult(
                extractedText = null,
                chunks = emptyList(),
                diagnostics = DocumentDiagnostics("ZIP Archive", isSupported = false, warningMessage = "Archive file not found.")
            )
        }
        val readableExts = setOf("txt", "md", "csv", "json", "xml", "kt", "java", "py", "js", "ts", "html", "yml", "yaml", "properties", "gradle", "kts", "sql")
        val listing = mutableListOf<String>()
        val extractedBodies = StringBuilder()
        var totalBytesRead = 0
        var truncatedEntries = false
        var entryCount = 0

        return try {
            ZipInputStream(FileInputStream(file)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (entryCount >= MAX_ZIP_ENTRIES) {
                        truncatedEntries = true
                        break
                    }
                    val name = entry.name.orEmpty()
                    if (!isSafeZipEntryName(name)) {
                        return DocumentExtractResult(
                            extractedText = null,
                            chunks = emptyList(),
                            diagnostics = DocumentDiagnostics(
                                formatLabel = "ZIP Archive",
                                isSupported = false,
                                warningMessage = "Rejected unsafe ZIP entry path '$name' (Zip Slip protection)."
                            )
                        )
                    }
                    entryCount++
                    if (!entry.isDirectory) {
                        val sizeNote = if (entry.size >= 0) "${entry.size} B" else "size unknown"
                        listing.add("- $name ($sizeNote)")
                        val ext = name.substringAfterLast('.', "").lowercase()
                        if (ext in readableExts && totalBytesRead < MAX_ZIP_TOTAL_TEXT_BYTES) {
                            val remainingBudget = (MAX_ZIP_TOTAL_TEXT_BYTES - totalBytesRead).coerceAtMost(MAX_ZIP_ENTRY_BYTES)
                            val body = readBoundedEntryText(zis, remainingBudget)
                            if (body.isNotBlank()) {
                                totalBytesRead += body.toByteArray().size
                                extractedBodies.append("\n=== File: ").append(name).append(" ===\n")
                                extractedBodies.append(body.take(8000))
                                if (body.length > 8000) extractedBodies.append("\n[...truncated entry excerpt...]")
                                extractedBodies.append("\n")
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }

            val summaryText = buildString {
                append("ZIP Archive Contents ($entryCount entries scanned):\n")
                listing.forEach { append(it).append("\n") }
                if (truncatedEntries) {
                    append("Note: Stopped listing after $MAX_ZIP_ENTRIES entries (zip-bomb limit).\n")
                }
                if (extractedBodies.isNotBlank()) {
                    append("\nExtracted Readable Text Previews:\n")
                    append(extractedBodies)
                }
            }.trim()

            val chunks = chunkText(summaryText)
            DocumentExtractResult(
                extractedText = summaryText,
                chunks = chunks,
                diagnostics = DocumentDiagnostics(
                    formatLabel = "ZIP Archive",
                    isSupported = true,
                    chunkCount = chunks.size,
                    totalChars = summaryText.length,
                    warningMessage = if (truncatedEntries) "Archive exceeded $MAX_ZIP_ENTRIES entries; showing first $MAX_ZIP_ENTRIES safely." else null
                )
            )
        } catch (e: Exception) {
            DocumentExtractResult(
                extractedText = null,
                chunks = emptyList(),
                diagnostics = DocumentDiagnostics(
                    formatLabel = "ZIP Archive",
                    isSupported = false,
                    warningMessage = "Could not inspect ZIP archive (${e.localizedMessage ?: "invalid or encrypted zip"})."
                )
            )
        }
    }

    fun summarizeCsv(rawCsv: String, maxPreviewRows: Int = 25): String {
        val lines = rawCsv.lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return "Empty CSV file."
        val header = lines.first()
        val cols = header.split(",").map { it.trim() }
        val dataRowCount = (lines.size - 1).coerceAtLeast(0)
        return buildString {
            append("CSV Structure Summary: $dataRowCount data rows, ${cols.size} columns\n")
            append("Columns: ").append(cols.joinToString(", ")).append("\n\n")
            append("Preview (first ${minOf(lines.size, maxPreviewRows)} lines):\n")
            lines.take(maxPreviewRows).forEach { append(it).append("\n") }
            if (lines.size > maxPreviewRows) {
                append("\n... (${lines.size - maxPreviewRows} additional rows below)")
            }
        }.trim()
    }

    fun inspectPdf(file: File): DocumentDiagnostics {
        if (!file.exists()) {
            return DocumentDiagnostics("PDF", isSupported = false, warningMessage = "PDF file not found.")
        }
        val sizeBytes = file.length()
        if (sizeBytes > MAX_GEMINI_INLINE_BYTES) {
            return DocumentDiagnostics(
                formatLabel = "PDF",
                isSupported = false,
                warningMessage = "PDF exceeds 20 MB inline limit (${AttachmentHelper.formatFileSize(sizeBytes)}). Please split or upload a smaller PDF."
            )
        }
        val headerBytes = ByteArray(5)
        try {
            FileInputStream(file).use { fis ->
                val read = fis.read(headerBytes)
                if (read < 5 || String(headerBytes, Charsets.US_ASCII) != "%PDF-") {
                    return DocumentDiagnostics(
                        formatLabel = "PDF",
                        isSupported = false,
                        warningMessage = "Invalid PDF format (missing %PDF- header)."
                    )
                }
            }
        } catch (e: Exception) {
            return DocumentDiagnostics(
                formatLabel = "PDF",
                isSupported = false,
                warningMessage = "Could not read PDF header (${e.localizedMessage ?: "file read error"})."
            )
        }
        return try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val pages = renderer.pageCount
                    DocumentDiagnostics(
                        formatLabel = "PDF",
                        isSupported = true,
                        pageCount = pages,
                        warningMessage = if (pages == 0) "PDF has 0 pages." else null
                    )
                }
            }
        } catch (_: SecurityException) {
            DocumentDiagnostics(
                formatLabel = "PDF",
                isSupported = false,
                isEncrypted = true,
                warningMessage = "PDF is password-protected or encrypted and cannot be analyzed without unlocking it first."
            )
        } catch (e: Exception) {
            DocumentDiagnostics(
                formatLabel = "PDF",
                isSupported = false,
                warningMessage = "Could not open PDF (${e.localizedMessage ?: "corrupted PDF"})."
            )
        }
    }

    private fun readBoundedEntryText(zis: ZipInputStream, maxBytes: Int): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        var total = 0
        while (total < maxBytes) {
            val toRead = minOf(buffer.size, maxBytes - total)
            val read = zis.read(buffer, 0, toRead)
            if (read <= 0) break
            out.write(buffer, 0, read)
            total += read
        }
        return out.toString(Charsets.UTF_8.name())
    }
}
