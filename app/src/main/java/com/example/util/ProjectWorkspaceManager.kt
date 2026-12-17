package com.example.util

import android.content.Context
import com.example.data.local.WorkspaceFileEntity
import com.example.data.repository.ChatRepository
import com.example.model.DocumentArtifactPayload
import com.example.model.ProjectFileSpec
import com.example.model.ProjectWorkspacePayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Manages user-isolated local files, generated documents, and multi-file coding projects
 * saved to Room (`workspace_files`) + app-private storage, with ZIP bundling.
 */
object ProjectWorkspaceManager {

    private fun safeSegment(raw: String): String {
        return raw.trim()
            .replace(Regex("[^A-Za-z0-9._\\-]"), "_")
            .trim('_')
            .ifBlank { "item" }
    }

    suspend fun createOrUpdateWorkspaceFile(
        context: Context,
        chatRepository: ChatRepository,
        userId: String,
        projectName: String,
        relativePath: String,
        language: String,
        category: String,
        content: String
    ): WorkspaceFileEntity = withContext(Dispatchers.IO) {
        val safeUser = safeSegment(userId)
        val safeProj = safeSegment(projectName)
        val cleanRelPath = relativePath.trim().trimStart('/').ifBlank { "notes.md" }
        val fileName = cleanRelPath.substringAfterLast('/')

        val rootDir = File(context.filesDir, "workspace/$safeUser/$safeProj").apply { mkdirs() }
        val targetFile = File(rootDir, cleanRelPath)
        targetFile.parentFile?.mkdirs()

        // Guard against path traversal outside user project root
        val canonicalRoot = rootDir.canonicalPath
        val canonicalTarget = targetFile.canonicalPath
        val safeTarget = if (canonicalTarget.startsWith(canonicalRoot)) {
            targetFile
        } else {
            File(rootDir, safeSegment(fileName))
        }

        safeTarget.writeText(content, Charsets.UTF_8)

        val entity = WorkspaceFileEntity(
            id = "${safeUser}_${safeProj}_${cleanRelPath.hashCode()}",
            userId = userId,
            projectName = projectName,
            fileName = fileName,
            relativePath = cleanRelPath,
            language = language,
            category = category,
            content = content,
            localPath = safeTarget.absolutePath,
            sizeBytes = safeTarget.length(),
            updatedAt = System.currentTimeMillis()
        )
        chatRepository.saveWorkspaceFile(entity)
        entity
    }

    suspend fun saveDocumentArtifact(
        context: Context,
        chatRepository: ChatRepository,
        userId: String,
        title: String,
        fileName: String,
        mimeType: String,
        content: String,
        formatLabel: String = "Document"
    ): DocumentArtifactPayload {
        val entity = createOrUpdateWorkspaceFile(
            context = context,
            chatRepository = chatRepository,
            userId = userId,
            projectName = "Documents",
            relativePath = fileName,
            language = fileName.substringAfterLast('.', "txt").lowercase(),
            category = "Documents",
            content = content
        )
        return DocumentArtifactPayload(
            id = entity.id,
            title = title,
            fileName = entity.fileName,
            mimeType = mimeType,
            localPath = entity.localPath,
            previewSnippet = content.take(420),
            formatLabel = formatLabel
        )
    }

    suspend fun saveMultiFileProject(
        context: Context,
        chatRepository: ChatRepository,
        userId: String,
        projectName: String,
        rootLanguage: String,
        files: List<ProjectFileSpec>,
        alsoBundleZip: Boolean = true
    ): ProjectWorkspacePayload = withContext(Dispatchers.IO) {
        val safeUser = safeSegment(userId)
        val safeProj = safeSegment(projectName)
        val projectDir = File(context.filesDir, "workspace/$safeUser/$safeProj").apply { mkdirs() }

        files.forEach { fileSpec ->
            createOrUpdateWorkspaceFile(
                context = context,
                chatRepository = chatRepository,
                userId = userId,
                projectName = projectName,
                relativePath = fileSpec.relativePath,
                language = fileSpec.language,
                category = "Projects",
                content = fileSpec.content
            )
        }

        val zipPath = if (alsoBundleZip && files.isNotEmpty()) {
            exportProjectAsZip(context, userId, projectName, files)
        } else null

        ProjectWorkspacePayload(
            projectName = projectName,
            rootLanguage = rootLanguage,
            files = files,
            localDir = projectDir.absolutePath,
            zipExportPath = zipPath
        )
    }

    fun exportProjectAsZip(
        context: Context,
        userId: String,
        projectName: String,
        files: List<ProjectFileSpec>
    ): String {
        val safeUser = safeSegment(userId)
        val safeProj = safeSegment(projectName)
        val exportDir = File(context.filesDir, "workspace/$safeUser/exports").apply { mkdirs() }
        val zipFile = File(exportDir, "${safeProj}_${UUID.randomUUID().toString().take(6)}.zip")

        ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zos ->
            val addedNames = mutableSetOf<String>()
            files.forEach { spec ->
                val cleanEntry = spec.relativePath.trimStart('/').replace("..", "_")
                if (cleanEntry.isNotBlank() && addedNames.add(cleanEntry)) {
                    zos.putNextEntry(ZipEntry(cleanEntry))
                    zos.write(spec.content.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
            }
        }
        return zipFile.absolutePath
    }

    fun extractCodeBlocksToProjectFiles(
        markdownResponse: String,
        defaultLanguage: String = "kotlin"
    ): List<ProjectFileSpec> {
        val blocks = mutableListOf<ProjectFileSpec>()
        val parts = markdownResponse.split("```")
        var counter = 1
        for (i in parts.indices) {
            if (i % 2 != 1) continue
            val lines = parts[i].trim().lines()
            if (lines.isEmpty()) continue
            val header = lines.first().trim()
            val langToken = header.takeIf { it.isNotBlank() && !it.contains(" ") } ?: defaultLanguage
            val spec = UniversalCodingEngine.findLanguage(langToken)
            val ext = spec?.primaryExtension ?: langToken.lowercase().ifBlank { "txt" }
            val bodyLines = if (header.isNotBlank() && !header.contains(" ")) lines.drop(1) else lines
            val body = bodyLines.joinToString("\n").trim()
            if (body.isBlank()) continue

            // Look for filename comment in first 2 lines e.g. // MainActivity.kt or # app.py or <!-- index.html -->
            val firstContentLine = body.lines().firstOrNull().orEmpty()
            val fileHintRegex = Regex("(?:file:|//|#|<!--)\\s*([A-Za-z0-9_./\\-]+\\.[A-Za-z0-9]+)", RegexOption.IGNORE_CASE)
            val hintedPath = fileHintRegex.find(firstContentLine)?.groupValues?.getOrNull(1)
            val path = hintedPath ?: "src/file_${counter++}.$ext"
            blocks.add(
                ProjectFileSpec(
                    relativePath = path,
                    language = spec?.displayName ?: langToken,
                    content = body
                )
            )
        }
        return blocks
    }
}
