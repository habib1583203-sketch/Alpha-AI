package com.example.data.repository

import com.example.data.local.AlphaDao
import com.example.data.local.MemoryEntity
import com.example.data.local.MessageEntity
import com.example.data.local.StudentDao
import com.example.model.SupportedLanguages
import com.example.util.CreatorKnowledgeManager
import com.example.util.TimeService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class OfflineAvailabilityCategory(val label: String) {
    LOCAL_MEMORY_OR_CLOCK("Local Room & Clock"),
    UNAVAILABLE_NETWORK("Unavailable Network"),
    UNCACHED_DATA("Uncached Service Data"),
    UNSUPPORTED_OFFLINE("Unsupported Offline")
}

data class OfflineReply(
    val answerText: String,
    val matchedMemoriesCount: Int = 0,
    val matchedMessagesCount: Int = 0,
    val matchedNotesCount: Int = 0,
    val matchedFlashcardsCount: Int = 0,
    val matchedFilesCount: Int = 0,
    val category: OfflineAvailabilityCategory = OfflineAvailabilityCategory.LOCAL_MEMORY_OR_CLOCK,
    val unavailableNetworkDetected: Boolean = false,
    val uncachedDataDetected: Boolean = false,
    val unsupportedOfflineDetected: Boolean = false
)

class OfflineIntelligenceEngine(
    private val alphaDao: AlphaDao,
    private val studentDao: StudentDao
) {
    suspend fun generateOfflineResponse(
        query: String,
        userId: String,
        memoryEnabled: Boolean,
        executionPlan: ExecutionPlan? = null,
        uncachedReason: String? = null
    ): OfflineReply {
        val trimmed = query.trim()
        val lower = trimmed.lowercase()

        if (CreatorKnowledgeManager.isSecretOrAdminQuery(trimmed)) {
            return OfflineReply(answerText = CreatorKnowledgeManager.getSecretRefusalResponse())
        }

        val userProfile = SupportedLanguages.detectLanguageProfile(trimmed)
        val tokens = extractQueryTokens(trimmed)
        val isCreatorTopic = CreatorKnowledgeManager.isCreatorQuery(trimmed)
        val publicCreatorRecords = if (isCreatorTopic) {
            CreatorKnowledgeManager.selectRelevantPublicRecords(trimmed, limit = 6)
        } else emptyList()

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

        val asksWebOrLive = executionPlan?.primaryRoute in setOf(
            ExecutionRoute.WEATHER_DIRECT,
            ExecutionRoute.WEATHER_WITH_GEMINI,
            ExecutionRoute.CURRENCY_CONVERSION,
            ExecutionRoute.PRAYER_TIMES,
            ExecutionRoute.QURAN_RETRIEVAL,
            ExecutionRoute.DICTIONARY_ENGLISH,
            ExecutionRoute.WEB_SEARCH,
            ExecutionRoute.REAL_PHOTO_SEARCH,
            ExecutionRoute.TRANSLATION
        ) || lower.contains("http://") || lower.contains("https://") ||
            lower.contains("search web") || lower.contains("latest news") || lower.contains("weather") ||
            lower.contains("forecast") || lower.contains("online") ||
            lower.contains("prayer") || lower.contains("namaz") || lower.contains("qibla") ||
            lower.contains("hijri") || lower.contains("quran") || lower.contains("surah") ||
            lower.contains("ayah") || lower.contains("dictionary") || lower.contains("define ") ||
            lower.contains("translate") || lower.contains("tarjuma")

        val isCacheEligibleRoute = executionPlan?.cacheEligibility == CacheEligibility.SERVICE_CACHE_WITH_OFFLINE_FALLBACK
        val asksCodeRun = lower.contains("run code") || lower.contains("execute code")
        val asksUnsupportedCloudTool = executionPlan?.primaryRoute in setOf(
            ExecutionRoute.CREATIVE_STUDIO,
            ExecutionRoute.TRANSLATION,
            ExecutionRoute.DICTIONARY_MULTILINGUAL_GEMINI,
            ExecutionRoute.STUDENT_TUTORING,
            ExecutionRoute.CODING_AND_DEBUGGING,
            ExecutionRoute.MULTIMODAL_VISION,
            ExecutionRoute.GEMINI_PRIMARY,
            ExecutionRoute.GEMINI_FLASH_LITE
        ) || asksCodeRun

        val totalMatches = matchedMemories.size + matchedMessages.size + matchedNotes.size +
            flashcards.size + planItems.size + matchedFiles.size + publicCreatorRecords.size

        val sb = StringBuilder()
        appendLocalizedOfflineIntro(sb, userProfile.languageId, userProfile.isRomanized, preferredName)

        if (publicCreatorRecords.isNotEmpty()) {
            sb.append(localizedCreatorHeading(userProfile.languageId, userProfile.isRomanized)).append("\n")
            var anyCrossLingualSource = false
            publicCreatorRecords.forEach { rec ->
                val srcLang = CreatorKnowledgeManager.detectRecordSourceLanguage(rec)
                if (!srcLang.equals(userProfile.displayName, ignoreCase = true) &&
                    !(userProfile.languageId == "ur-en" && srcLang == "English")
                ) {
                    anyCrossLingualSource = true
                }
                val datePart = if (rec.eventDate.isNotBlank()) " • ${rec.eventDate}" else ""
                sb.append("- **${rec.title}** [${rec.category} | Source: $srcLang$datePart]: ${rec.content}\n")
            }
            if (anyCrossLingualSource) {
                sb.append(localizedCrossLingualOfflineNote(userProfile.languageId, userProfile.isRomanized)).append("\n")
            }
            sb.append("\n")
        }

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

        val hasUncached = !uncachedReason.isNullOrBlank() || (isCacheEligibleRoute && asksWebOrLive)
        val hasUnavailableNetwork = asksWebOrLive || executionPlan?.requiresGemini == true
        val hasUnsupportedOffline = asksUnsupportedCloudTool

        sb.append("**Offline Limitations:**\n")
        if (hasUnavailableNetwork) {
            sb.append("- **Unavailable Network:** Device is offline, so live external APIs and cloud AI requests cannot reach the internet. Live results are never fabricated.\n")
        }
        if (hasUncached) {
            val detail = uncachedReason?.takeIf { it.isNotBlank() }
                ?: "No unexpired cached offline result is stored locally yet for this ${executionPlan?.primaryRoute?.label ?: "live lookup"}."
            sb.append("- **Uncached Data:** $detail\n")
        }
        if (hasUnsupportedOffline) {
            when {
                asksCodeRun ->
                    sb.append("- **Unsupported Request:** Sandbox code execution is unavailable offline and unconfigured in this standalone APK.\n")
                executionPlan?.primaryRoute == ExecutionRoute.CREATIVE_STUDIO ->
                    sb.append("- **Unsupported Offline:** AI image generation and editing are currently disabled. Authentic photograph search and Vision AI image analysis require an internet connection.\n")
                executionPlan?.primaryRoute == ExecutionRoute.TRANSLATION ->
                    sb.append("- **Unsupported Offline:** Live neural/MyMemory translation requires an internet connection; no offline translation pack is bundled locally.\n")
                else ->
                    sb.append("- **Unsupported Offline:** Full conversational Gemini reasoning, tutoring, and cloud explanations require an internet connection and will resume automatically once reconnected.\n")
            }
        } else {
            sb.append("- Full conversational Gemini reasoning and live tools require an internet connection and will resume automatically once you reconnect.")
        }

        val resolvedCategory = when {
            hasUncached -> OfflineAvailabilityCategory.UNCACHED_DATA
            hasUnsupportedOffline && !asksWebOrLive -> OfflineAvailabilityCategory.UNSUPPORTED_OFFLINE
            hasUnavailableNetwork -> OfflineAvailabilityCategory.UNAVAILABLE_NETWORK
            else -> OfflineAvailabilityCategory.LOCAL_MEMORY_OR_CLOCK
        }

        return OfflineReply(
            answerText = sb.toString().trim(),
            matchedMemoriesCount = matchedMemories.size,
            matchedMessagesCount = matchedMessages.size,
            matchedNotesCount = matchedNotes.size,
            matchedFlashcardsCount = flashcards.size,
            matchedFilesCount = matchedFiles.size,
            category = resolvedCategory,
            unavailableNetworkDetected = hasUnavailableNetwork,
            uncachedDataDetected = hasUncached,
            unsupportedOfflineDetected = hasUnsupportedOffline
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
                if (hit.content.startsWith("**Offline Local Intelligence Mode**") ||
                    hit.content.startsWith("**آف لائن مقامی موڈ**") ||
                    hit.content.startsWith("**آف لائن لوکل موڈ**")
                ) continue
                collected.putIfAbsent(hit.id, hit)
                if (collected.size >= 4) break
            }
            if (collected.size >= 4) break
        }
        return collected.values.toList()
    }

    private fun appendLocalizedOfflineIntro(
        sb: StringBuilder,
        languageId: String,
        isRomanized: Boolean,
        preferredName: String?
    ) {
        when {
            languageId == "ur" -> {
                sb.append("**آف لائن مقامی موڈ**\n")
                val greet = if (!preferredName.isNullOrBlank()) "سلام $preferredName — " else ""
                sb.append("${greet}اس وقت انٹرنیٹ دستیاب نہیں ہے۔ میں نے آپ کے محفوظ شدہ مقامی ریکارڈز (Room) میں تلاش کی ہے (آف لائن کلاؤڈ ماڈل دستیاب نہیں ہوتا)۔\n\n")
            }
            languageId == "ur-roman" || languageId == "ur-en" -> {
                sb.append("**آف لائن لوکل موڈ (Offline Mode)**\n")
                val greet = if (!preferredName.isNullOrBlank()) "Salam $preferredName — " else ""
                sb.append("${greet}Abhi device offline hai. Maine aap ke on-device Room storage mein talash ki hai (offline mein cloud Gemini model available nahi hota).\n\n")
            }
            languageId == "ps" && !isRomanized -> {
                sb.append("**آف لائن مقامی موڈ**\n")
                val greet = if (!preferredName.isNullOrBlank()) "سلام $preferredName — " else ""
                sb.append("${greet}دا مهال انټرنیټ نشته. ما ستاسو په محلي ذخیره کې پلټنه وکړه (آفلاین کلاوډ ماډل نشته).\n\n")
            }
            languageId == "ps" && isRomanized -> {
                sb.append("**آف لائن لوکل موڈ (Offline Mode)**\n")
                val greet = if (!preferredName.isNullOrBlank()) "Salam $preferredName — " else ""
                sb.append("${greet}Os internet nishta. Ma staso pa on-device Room storage ke palatana okra.\n\n")
            }
            else -> {
                sb.append("**Offline Local Intelligence Mode**\n")
                if (!preferredName.isNullOrBlank()) {
                    sb.append("Hi $preferredName — your device appears offline right now. ")
                } else {
                    sb.append("Your device is offline right now. ")
                }
                sb.append("I searched your private on-device Room storage (no cloud Gemini model or local LLM weights are available offline).\n\n")
            }
        }
    }

    private fun localizedCreatorHeading(languageId: String, isRomanized: Boolean): String {
        return when {
            languageId == "ur" -> "**[تخلیق کار حبیب اللہ کے بارے میں منظور شدہ عوامی معلومات]**"
            languageId == "ur-roman" || languageId == "ur-en" -> "**[Habibullah ke baray mein Public Malumat]**"
            languageId == "ps" && !isRomanized -> "**[د جوړونکی حبيب الله په اړه عامه مالومات]**"
            languageId == "ps" && isRomanized -> "**[Da Habibullah pa bara ke Public Malumat]**"
            else -> "**[Approved Public Creator Knowledge]**"
        }
    }

    private fun localizedCrossLingualOfflineNote(languageId: String, isRomanized: Boolean): String {
        return when {
            languageId == "ur" -> "_نوٹ: آف لائن موڈ میں خودکار ترجمہ ماڈل دستیاب نہیں، اس لیے تصدیق شدہ اصل ریکارڈ دکھایا گیا ہے۔ آن لائن ہونے پر آپ کی زبان میں پورا ترجمہ و جواب مل جائے گا۔_"
            languageId == "ur-roman" || languageId == "ur-en" -> "_Note: Offline mein neural translator available nahi hota, is liye verified source text dikhaya gaya hai. Online aate hi aap ki zaban mein jawab mil jaye ga._"
            languageId == "ps" && !isRomanized -> "_یادونه: په آفلاین حالت کې ژباړونکی ماډل نشته، نو اصلي تایید شوی متن ښودل شوی دی. آنلاین کېدو سره به ستاسو په ژبه ځواب درکړل شي._"
            languageId == "ps" && isRomanized -> "_Note: Offline ke translator nishta, no verified source text khkaray shaway day._"
            else -> "_Note: Stored in source language; no offline translation model is bundled locally, so verified source facts are shown transparently until reconnected._"
        }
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
            .replace(Regex("[^a-z0-9\\u0600-\\u06ff\\u0900-\\u097f\\u4e00-\\u9fff\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 2 && it !in STOP_WORDS }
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
