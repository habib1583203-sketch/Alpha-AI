package com.example.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import com.example.data.local.AttachmentEntity
import com.example.data.local.WorkspaceFileEntity
import com.example.data.repository.ChatRepository
import com.example.model.EmailDraftPayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

enum class AutomationActionKind(val label: String) {
    EMAIL_DRAFT("Email Drafting"),
    FILE_ORGANIZATION("File Organization"),
    DOCUMENT_CREATION("Document Creation & Editing"),
    PROJECT_SCAFFOLD("Multi-File Project Creation"),
    SCHEDULED_REMINDER("Scheduled Background Reminder")
}

data class FileOrganizationReport(
    val totalItems: Int,
    val organizedCount: Int,
    val breakdownByCategory: Map<String, Int>,
    val categorySummaryLines: List<String>
)

data class ParsedReminderSpec(
    val title: String,
    val body: String,
    val triggerAtMillis: Long,
    val humanScheduleLabel: String
)

sealed interface IntentLaunchOutcome {
    data class Launched(val note: String) : IntentLaunchOutcome
    data class Unavailable(val reason: String) : IntentLaunchOutcome
}

/**
 * System 5 — Smart Task Automation Engine.
 * Handles file organization, workspace document creation/editing, email drafting & handoff,
 * repetitive batched templating, and scheduled reminders with explicit permission gates.
 */
object SmartTaskAutomationService {
    private const val TAG = "SmartTaskAutomation"

    fun detectAutomationAction(prompt: String): AutomationActionKind? {
        val lower = prompt.lowercase().trim()
        if (lower.isBlank()) return null

        return when {
            lower.contains("draft an email") ||
                lower.contains("draft email") ||
                lower.contains("write an email") ||
                lower.contains("compose email") ||
                lower.contains("compose an email") ||
                lower.contains("send an email") ||
                lower.contains("send email") ||
                lower.contains("email to ") ||
                lower.contains("email likho") -> AutomationActionKind.EMAIL_DRAFT

            lower.contains("organize files") ||
                lower.contains("organize these") ||
                lower.contains("organize my files") ||
                lower.contains("organize project files") ||
                lower.contains("sort my files") ||
                lower.contains("categorize my files") ||
                lower.contains("clean up files") -> AutomationActionKind.FILE_ORGANIZATION

            lower.contains("remind me") ||
                lower.contains("schedule a reminder") ||
                lower.contains("schedule reminder") ||
                lower.contains("set a reminder") ||
                lower.contains("yad dilana") ||
                lower.contains("yaad dilana") -> AutomationActionKind.SCHEDULED_REMINDER

            lower.contains("create a multi-file") ||
                lower.contains("scaffold") ||
                lower.contains("create project files") ||
                (lower.contains("create") && lower.contains("project") && UniversalCodingEngine.detectLanguagesInPrompt(prompt).isNotEmpty()) ->
                AutomationActionKind.PROJECT_SCAFFOLD

            lower.contains("create a document") ||
                lower.contains("create document") ||
                lower.contains("write a report") ||
                lower.contains("save as document") ||
                lower.contains("save this document") ||
                lower.contains("create markdown") ||
                lower.contains("edit this document") ||
                lower.contains("generate a report") -> AutomationActionKind.DOCUMENT_CREATION

            else -> null
        }
    }

    fun classifyFileCategory(fileName: String, mimeType: String): String {
        val lowerMime = mimeType.lowercase()
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when {
            lowerMime.startsWith("image/") || ext in setOf("png", "jpg", "jpeg", "webp", "gif") -> "Images"
            lowerMime.startsWith("video/") || lowerMime.startsWith("audio/") -> "Media"
            ext == "zip" || lowerMime == "application/zip" -> "Archives"
            UniversalCodingEngine.findLanguage(ext) != null || ext in setOf("kts", "gradle", "yml", "yaml", "json", "xml", "sh") -> "Code"
            else -> "Documents"
        }
    }

    suspend fun organizeUserFiles(
        context: Context,
        chatRepository: ChatRepository,
        userId: String,
        attachments: List<AttachmentEntity>,
        existingWorkspaceFiles: List<WorkspaceFileEntity>
    ): FileOrganizationReport = withContext(Dispatchers.IO) {
        val breakdown = linkedMapOf(
            "Images" to 0,
            "Code" to 0,
            "Documents" to 0,
            "Archives" to 0,
            "Media" to 0
        )
        val details = mutableListOf<String>()
        var organizedCount = 0

        attachments.forEach { att ->
            val category = classifyFileCategory(att.fileName, att.mimeType)
            breakdown[category] = (breakdown[category] ?: 0) + 1
            val source = File(att.localPath)
            val contentSummary = if (source.exists() && category in setOf("Code", "Documents")) {
                try {
                    source.readText(Charsets.UTF_8).take(16_000)
                } catch (_: Exception) {
                    "Binary/Attachment reference: ${att.fileName}"
                }
            } else {
                "Organized attachment (${att.mimeType}, ${AttachmentHelper.formatFileSize(att.sizeBytes)})"
            }

            ProjectWorkspaceManager.createOrUpdateWorkspaceFile(
                context = context,
                chatRepository = chatRepository,
                userId = userId,
                projectName = "Organized_$category",
                relativePath = "$category/${att.fileName}",
                language = UniversalCodingEngine.findLanguage(att.fileName.substringAfterLast('.', ""))?.id ?: "text",
                category = category,
                content = contentSummary
            )
            organizedCount++
            details.add("- **${att.fileName}** → `Organized_$category/$category/${att.fileName}`")
        }

        existingWorkspaceFiles.forEach { ws ->
            val category = classifyFileCategory(ws.fileName, "")
            breakdown[category] = (breakdown[category] ?: 0) + 1
            if (ws.category != category) {
                chatRepository.saveWorkspaceFile(ws.copy(category = category, updatedAt = System.currentTimeMillis()))
                organizedCount++
            }
            details.add("- **${ws.fileName}** (`${ws.projectName}`) → `$category`")
        }

        val total = attachments.size + existingWorkspaceFiles.size
        FileOrganizationReport(
            totalItems = total,
            organizedCount = organizedCount,
            breakdownByCategory = breakdown.filterValues { it > 0 },
            categorySummaryLines = details.take(25)
        )
    }

    fun extractEmailDraftFromText(prompt: String, aiResponse: String): EmailDraftPayload {
        val emailRegex = Regex("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}")
        val recipient = emailRegex.find(aiResponse)?.value
            ?: emailRegex.find(prompt)?.value
            ?: ""

        val subjectLine = aiResponse.lines().firstOrNull {
            it.trim().startsWith("Subject:", ignoreCase = true) ||
                it.trim().startsWith("**Subject:**", ignoreCase = true)
        }?.substringAfter(":")?.replace("**", "")?.trim()

        val subject = subjectLine?.takeIf { it.isNotBlank() }
            ?: "Message drafted via Alpha AI"

        val body = aiResponse
            .replace(Regex("```[\\s\\S]*?```"), "")
            .trim()
            .ifBlank { aiResponse.trim() }

        return EmailDraftPayload(
            to = recipient,
            subject = subject.take(160),
            body = body.take(4000)
        )
    }

    fun launchEmailClient(context: Context, draft: EmailDraftPayload): IntentLaunchOutcome {
        return try {
            val mailtoUri = Uri.parse(
                "mailto:${Uri.encode(draft.to)}" +
                    "?subject=${Uri.encode(draft.subject)}" +
                    "&body=${Uri.encode(draft.body)}"
            )
            val intent = Intent(Intent.ACTION_SENDTO, mailtoUri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            IntentLaunchOutcome.Launched("Opened your email client with the drafted message.")
        } catch (e: Exception) {
            Log.w(TAG, "No email app available to handle mailto intent: ${e.message}")
            IntentLaunchOutcome.Unavailable(
                "No email client app is installed on this device to open mailto links. You can copy the drafted subject and body above."
            )
        }
    }

    fun shareWorkspaceFile(context: Context, localPath: String, mimeType: String): IntentLaunchOutcome {
        return try {
            val file = File(localPath)
            if (!file.exists()) {
                return IntentLaunchOutcome.Unavailable("The local file could not be found on disk.")
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType.ifBlank { "*/*" }
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(shareIntent, "Share ${file.name}").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            IntentLaunchOutcome.Launched("Opened share sheet for ${file.name}.")
        } catch (e: Exception) {
            Log.w(TAG, "Share failed: ${e.message}")
            IntentLaunchOutcome.Unavailable(e.localizedMessage ?: "Unable to share this file.")
        }
    }

    fun parseReminderSpec(prompt: String, nowMillis: Long = System.currentTimeMillis()): ParsedReminderSpec {
        val lower = prompt.lowercase()
        val minsMatch = Regex("\\bin\\s+(\\d+)\\s*(?:min|mins|minute|minutes)\\b").find(lower)
        val hoursMatch = Regex("\\bin\\s+(\\d+)\\s*(?:hr|hrs|hour|hours)\\b").find(lower)

        val delayMs = when {
            minsMatch != null -> (minsMatch.groupValues[1].toLongOrNull() ?: 15L).coerceIn(1L, 1440L) * 60_000L
            hoursMatch != null -> (hoursMatch.groupValues[1].toLongOrNull() ?: 1L).coerceIn(1L, 72L) * 3_600_000L
            else -> 30L * 60_000L
        }
        val scheduleLabel = when {
            minsMatch != null -> "in ${minsMatch.groupValues[1]} minute(s)"
            hoursMatch != null -> "in ${hoursMatch.groupValues[1]} hour(s)"
            else -> "in 30 minutes"
        }

        val cleanedBody = prompt
            .replace(Regex("^(?:please\\s+)?(?:remind me(?:\\s+to)?|set a reminder(?:\\s+to)?|schedule a reminder(?:\\s+to)?)\\s*", RegexOption.IGNORE_CASE), "")
            .trim()
            .ifBlank { "Scheduled Alpha AI task reminder" }

        return ParsedReminderSpec(
            title = "Alpha AI Reminder",
            body = cleanedBody.take(180),
            triggerAtMillis = nowMillis + delayMs,
            humanScheduleLabel = scheduleLabel
        )
    }

    fun scheduleAutomatedReminder(
        context: Context,
        prompt: String
    ): Pair<ParsedReminderSpec, Boolean> {
        val spec = parseReminderSpec(prompt)
        val scheduled = StudyReminderScheduler.scheduleReminder(
            context = context,
            itemId = "auto_${UUID.randomUUID()}",
            title = spec.title,
            body = spec.body,
            triggerAtMillis = spec.triggerAtMillis
        )
        return spec to scheduled
    }
}
