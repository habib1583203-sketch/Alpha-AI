package com.example.data.repository

import com.example.data.local.AlphaDao
import com.example.data.local.MemoryEntity
import com.example.data.local.MessageEntity
import com.example.data.local.StudentDao
import com.example.util.TimeService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class OfflineReply(
    val answerText: String,
    val matchedMemoriesCount: Int = 0,
    val matchedMessagesCount: Int = 0,
    val matchedNotesCount: Int = 0,
    val matchedFlashcardsCount: Int = 0,
    val matchedFilesCount: Int = 0
)

class OfflineIntelligenceEngine(
    private val alphaDao: AlphaDao,
    private val studentDao: StudentDao
) {
    suspend fun generateOfflineResponse(
        query: String,
        userId: String,
        memoryEnabled: Boolean
    ): OfflineReply {
        val trimmed = query.trim()
        val lower = trimmed.lowercase()
        val tokens = extractQueryTokens(trimmed)

        val timeAnswer = resolveOfflineClockOrDate(trimmed, lower)
        val preferredName = if (memoryEnabled) {
            alphaDao.getMemoryByKey("preferred_name", userId)?.content?.takeIf { it.isNotBlank() }
        } else null

        val matchedMemories = if (memoryEnabled) {
            findMatchingMemories(alphaDao.getActiveMemoriesOnce(userId), tokens, lower)
        } else emptyList()

        val matchedMessages = findMatchingMessages(tokens, userId, trimmed)
        val matchedNotes = findMatchingNotes(studentDao.getStudyNotesOnce(userId).map {
            NoteMatchCandidate(it.title, it.subject, it.content)
        }, tokens, lower)
        val flashcards = studentDao.getFlashcardsOnce(userId).filter { card ->
            matchesTokens("${card.subject} ${card.frontQuestion} ${card.backAnswer}", tokens, lower)
        }.take(4)
        val planItems = studentDao.getStudyPlanItemsOnce(userId).filter { item ->
            !item.isCompleted && (
                lower.contains("plan") || lower.contains("schedule") || lower.contains("exam") ||
                    lower.contains("study") || matchesTokens("${item.subject} ${item.goalTitle}", tokens, lower)
                )
        }.take(4)
        val matchedFiles = studentDao.getStudentFilesOnce(userId).filter { file ->
            matchesTokens("${file.fileName} ${file.subject} ${file.cachedSummary}", tokens, lower)
        }.take(3)

        val asksWebOrLive = lower.contains("http://") || lower.contains("https://") ||
            lower.contains("search web") || lower.contains("latest news") || lower.contains("weather") ||
            lower.contains("forecast") || lower.contains("online")
        val asksCodeRun = lower.contains("run code") || lower.contains("execute code")

        val totalMatches = matchedMemories.size + matchedMessages.size + matchedNotes.size +
            flashcards.size + planItems.size + matchedFiles.size

        val sb = StringBuilder()
        sb.append("**Offline Local Intelligence Mode**\n")
        if (!preferredName.isNullOrBlank()) {
            sb.append("Hi $preferredName — your device appears offline right now. ")
        } else {
            sb.append("Your device is offline right now. ")
        }
        sb.append("I searched your private on-device Room storage (no cloud Gemini model or local LLM weights are available offline).\n\n")

        if (timeAnswer != null) {
            sb.append("**[Local Clock]**\n")
            sb.append("- ").append(timeAnswer).append("\n\n")
        }

        if (matchedMemories.isNotEmpty()) {
            sb.append("**[Saved Memory]**\n")
            matchedMemories.forEach { mem ->
                sb.append("- (${mem.category}) ").append(mem.content).append("\n")
            }
            sb.append("\n")
        }

        if (matchedNotes.isNotEmpty()) {
            sb.append("**[Study Note]**\n")
            matchedNotes.forEach { note ->
                val preview = note.content.replace(Regex("\\s+"), " ").trim().take(240)
                sb.append("- **${note.title}** (${note.subject}): $preview\n")
            }
            sb.append("\n")
        }

        if (flashcards.isNotEmpty()) {
            sb.append("**[Flashcard]**\n")
            flashcards.forEach { card ->
                sb.append("- **Q (${card.subject}):** ${card.frontQuestion}\n  **A:** ${card.backAnswer}\n")
            }
            sb.append("\n")
        }

        if (planItems.isNotEmpty()) {
            sb.append("**[Study Plan]**\n")
            planItems.forEach { item ->
                sb.append("- ${item.scheduledDateIso} (${item.scheduledTimeLabel}): ${item.subject} — ${item.goalTitle}\n")
            }
            sb.append("\n")
        }

        if (matchedFiles.isNotEmpty()) {
            sb.append("**[Saved Study File]**\n")
            matchedFiles.forEach { file ->
                val summary = file.cachedSummary.takeIf { it.isNotBlank() }?.replace(Regex("\\s+"), " ")?.take(200)
                    ?: "Saved locally (${file.subject})"
                sb.append("- **${file.fileName}**: $summary\n")
            }
            sb.append("\n")
        }

        if (matchedMessages.isNotEmpty()) {
            sb.append("**[Past Chat]**\n")
            matchedMessages.forEach { msg ->
                val label = if (msg.role == "user") "You asked" else "Alpha replied"
                val preview = msg.content.replace(Regex("\\s+"), " ").trim().take(220)
                sb.append("- **$label:** $preview\n")
            }
            sb.append("\n")
        }

        if (totalMatches == 0 && timeAnswer == null) {
            sb.append("I could not find matching records in your saved memories, past chats, study notes, flashcards, or saved study files for \"${trimmed.take(80)}\".\n\n")
        }

        sb.append("**Offline Limitations:**\n")
        if (asksWebOrLive) {
            sb.append("- Live web browsing, real-time news, URL fetching, and weather forecasts require an internet connection.\n")
        }
        if (asksCodeRun) {
            sb.append("- Sandbox code execution is unavailable offline and unconfigured in this standalone APK.\n")
        }
        sb.append("- Full conversational Gemini reasoning will resume automatically once you reconnect to the internet.")

        return OfflineReply(
            answerText = sb.toString().trim(),
            matchedMemoriesCount = matchedMemories.size,
            matchedMessagesCount = matchedMessages.size,
            matchedNotesCount = matchedNotes.size,
            matchedFlashcardsCount = flashcards.size,
            matchedFilesCount = matchedFiles.size
        )
    }

    private fun resolveOfflineClockOrDate(prompt: String, lower: String): String? {
        TimeService.resolveTimeForPrompt(prompt)?.let { resolved ->
            return "${resolved.city}: ${resolved.time12h} (${resolved.time24h}) • ${resolved.dateString} • ${resolved.timeZoneName}"
        }
        val asksClock = lower.contains("what time") || lower.contains("current time") ||
            lower.contains("time kya") || lower.contains("waqt") ||
            lower.contains("what date") || lower.contains("today's date") || lower.contains("aaj tarikh") ||
            lower == "time" || lower == "date"
        if (!asksClock) return null

        val now = Date()
        val localFmt = SimpleDateFormat("hh:mm a • EEEE, dd MMM yyyy", Locale.ENGLISH)
        return "Device Local Clock: ${localFmt.format(now)} | ${TimeService.getPakistanTimeSummary()}"
    }

    private fun findMatchingMemories(
        allMemories: List<MemoryEntity>,
        tokens: List<String>,
        lowerQuery: String
    ): List<MemoryEntity> {
        val active = allMemories.filter { !it.isDeleted && it.category != "preferred_name" }
        val directMatches = active.filter { mem ->
            matchesTokens("${mem.category} ${mem.key} ${mem.content}", tokens, lowerQuery)
        }
        return if (directMatches.isNotEmpty()) {
            directMatches.take(5)
        } else if (lowerQuery.contains("remember") || lowerQuery.contains("memory") || lowerQuery.contains("project") || lowerQuery.contains("who am i")) {
            active.take(5)
        } else {
            emptyList()
        }
    }

    private suspend fun findMatchingMessages(
        tokens: List<String>,
        userId: String,
        originalQuery: String
    ): List<MessageEntity> {
        val searchTerms = if (tokens.isNotEmpty()) tokens.take(4) else listOf(originalQuery.trim())
        val collected = linkedMapOf<String, MessageEntity>()
        for (term in searchTerms) {
            if (term.length < 2) continue
            val hits = alphaDao.searchMessagesOnce(term, userId, limit = 6)
            for (hit in hits) {
                if (hit.content.trim() == originalQuery.trim()) continue
                if (hit.content.startsWith("**Offline Local Intelligence Mode**")) continue
                collected.putIfAbsent(hit.id, hit)
                if (collected.size >= 4) break
            }
            if (collected.size >= 4) break
        }
        return collected.values.toList()
    }

    private data class NoteMatchCandidate(
        val title: String,
        val subject: String,
        val content: String
    )

    private fun findMatchingNotes(
        notes: List<NoteMatchCandidate>,
        tokens: List<String>,
        lowerQuery: String
    ): List<NoteMatchCandidate> {
        return notes.filter { note ->
            matchesTokens("${note.title} ${note.subject} ${note.content}", tokens, lowerQuery)
        }.take(4)
    }

    private fun extractQueryTokens(query: String): List<String> {
        return query.lowercase()
            .replace(Regex("[^a-z0-9\\u0600-\\u06ff\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 3 && it !in STOP_WORDS }
            .distinct()
    }

    private fun matchesTokens(text: String, tokens: List<String>, lowerQuery: String): Boolean {
        val target = text.lowercase()
        if (tokens.isEmpty()) {
            return lowerQuery.length >= 2 && target.contains(lowerQuery)
        }
        return tokens.any { target.contains(it) }
    }

    companion object {
        private val STOP_WORDS = setOf(
            "the", "and", "for", "with", "what", "when", "where", "how", "who",
            "about", "from", "this", "that", "have", "you", "your", "are", "was",
            "kya", "hai", "mein", "karo", "batao", "mera", "meri"
        )
    }
}
