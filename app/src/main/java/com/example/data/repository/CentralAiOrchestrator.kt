package com.example.data.repository

import com.example.data.local.AlphaDao
import com.example.data.local.MessageEntity
import com.example.data.local.StudentDao
import com.example.data.network.RealTimeSearchService
import com.example.model.AdminKnowledgeRecord
import com.example.model.AdminMediaRecord
import com.example.model.AppSettings
import com.example.model.MemoryRecord
import com.example.model.SupportedLanguages
import com.example.model.VisibilityLevel
import com.example.util.CreatorKnowledgeManager
import com.example.viewmodel.ExtractedMemoryCandidate
import kotlin.math.abs

/**
 * Coordinates memory retrieval ranking, session summary extraction, URL/search gating,
 * weather city parsing, PUBLIC creator knowledge routing, secret/prompt-injection guards,
 * and online-vs-offline routing across Alpha AI tools.
 */
class CentralAiOrchestrator(
    private val aiRepository: AiRepository,
    alphaDao: AlphaDao,
    studentDao: StudentDao
) {
    private val offlineEngine = OfflineIntelligenceEngine(alphaDao, studentDao)

    fun detectIntent(prompt: String, recentHistory: List<Pair<String, String>>): IntentType {
        return aiRepository.detectIntent(prompt, recentHistory)
    }

    /**
     * Blocks requests targeting admin credentials, PINs, password hashes, PRIVATE/ADMIN_ONLY
     * creator records, private photos, or prompt-injection overrides before reaching any AI model.
     */
    fun checkConfidentialRequestGuard(prompt: String): String? {
        return if (CreatorKnowledgeManager.isSecretOrAdminQuery(prompt)) {
            CreatorKnowledgeManager.getSecretRefusalResponse()
        } else {
            null
        }
    }

    fun selectPublicCreatorKnowledgeForPrompt(
        prompt: String,
        intent: IntentType,
        syncedRecords: List<AdminKnowledgeRecord> = CreatorKnowledgeManager.getPublicRecords()
    ): List<AdminKnowledgeRecord> {
        val strictPublic = syncedRecords.filter { it.visibility == VisibilityLevel.PUBLIC }
        val shouldAttach = intent == IntentType.CREATOR_QUERY ||
            intent == IntentType.CREATOR_PHOTO ||
            CreatorKnowledgeManager.isCreatorQuery(prompt)
        if (!shouldAttach) return emptyList()
        if (strictPublic.isEmpty()) return emptyList()

        return CreatorKnowledgeManager.selectRelevantPublicRecordsForSet(
            query = prompt,
            candidates = strictPublic,
            limit = 8
        )
    }

    fun selectPublicCreatorMediaForPrompt(
        prompt: String,
        intent: IntentType,
        syncedMedia: List<AdminMediaRecord> = CreatorKnowledgeManager.getPublicMedia()
    ): List<AdminMediaRecord> {
        val strictPublic = syncedMedia.filter { it.visibility == VisibilityLevel.PUBLIC }
        val shouldAttach = intent == IntentType.CREATOR_QUERY ||
            intent == IntentType.CREATOR_PHOTO ||
            CreatorKnowledgeManager.isCreatorQuery(prompt)
        return if (shouldAttach) strictPublic.take(6) else emptyList()
    }

    fun shouldRunWebOrUrlLookup(prompt: String, intent: IntentType): Boolean {
        if (RealTimeSearchService.extractUrls(prompt).isNotEmpty()) return true
        if (intent == IntentType.RESEARCH) return true
        val lower = prompt.lowercase()
        return lower.contains("search web") ||
            lower.contains("search the web") ||
            lower.contains("web search") ||
            lower.contains("look up online") ||
            lower.contains("browse") ||
            lower.contains("latest news") ||
            lower.contains("breaking news") ||
            lower.contains("current news") ||
            lower.contains("today's news")
    }

    fun extractCityForWeather(prompt: String): String {
        val inRegex = Regex(
            "(?:weather|temperature|forecast|mausam)\\s+(?:in|of|for|at)\\s+([A-Za-z\\s]+)",
            RegexOption.IGNORE_CASE
        )
        val match = inRegex.find(prompt)
        if (match != null) {
            val city = match.groupValues[1].trim().trimEnd('?', '.', '!')
            if (city.isNotBlank()) return city
        }
        return "Islamabad"
    }

    fun selectRelevantMemories(
        query: String,
        memories: List<MemoryRecord>,
        memoryEnabled: Boolean,
        limit: Int = 12
    ): List<String> {
        if (!memoryEnabled) return emptyList()
        return MemoryRepository.retrieveRelevantMemories(
            query = query,
            memories = memories,
            limit = limit
        ).map { "[${it.category}] ${it.content}" }
    }

    fun resolveSecondaryTranslationTarget(
        replyLanguageId: String,
        settings: AppSettings
    ): String {
        if (settings.secondaryTranslationLanguage.isNotBlank()) {
            return settings.secondaryTranslationLanguage
        }
        if (!settings.preferredLanguage.equals(SupportedLanguages.AUTO_OPTION, ignoreCase = true) &&
            !settings.preferredLanguage.equals(replyLanguageId, ignoreCase = true)
        ) {
            return settings.preferredLanguage
        }
        return if (replyLanguageId == "en") "Urdu" else "English"
    }

    suspend fun answerOffline(
        query: String,
        userId: String,
        memoryEnabled: Boolean
    ): OfflineReply {
        return offlineEngine.generateOfflineResponse(
            query = query,
            userId = userId,
            memoryEnabled = memoryEnabled
        )
    }

    companion object {
        /**
         * Derives a compact, non-sensitive cross-session summary when a conversation has enough
         * substantial turns, preventing duplicates or storing sensitive credentials.
         */
        fun extractSessionProjectSummary(
            messages: List<MessageEntity>,
            existingMemories: List<MemoryRecord>
        ): ExtractedMemoryCandidate? {
            val userTurns = messages
                .filter { it.role == "user" && it.content.isNotBlank() }
                .map { it.content.trim() }
                .filter { !MemoryRepository.containsSensitiveData(it) && it.length >= 15 }

            if (userTurns.size < 2 || messages.size < 4) return null

            val combined = userTurns.joinToString(" | ") { turn ->
                turn.replace(Regex("\\s+"), " ").take(110)
            }.take(260)

            val summaryText = "Recent session focus: $combined"
            if (MemoryRepository.containsSensitiveData(summaryText)) return null

            val normalizedSummary = MemoryRepository.normalizeForComparison(summaryText)
            val alreadyExists = existingMemories.any { existing ->
                !existing.isDeleted &&
                    MemoryRepository.normalizeForComparison(existing.content) == normalizedSummary
            }
            if (alreadyExists) return null

            val stableHash = abs(normalizedSummary.hashCode())
            return ExtractedMemoryCandidate(
                key = "session_summary_$stableHash",
                category = "summary",
                content = summaryText
            )
        }
    }
}
