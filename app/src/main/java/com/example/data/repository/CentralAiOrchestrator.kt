package com.example.data.repository

import com.example.data.local.AlphaDao
import com.example.data.local.MessageEntity
import com.example.data.local.StudentDao
import com.example.data.network.RealTimeSearchService
import com.example.model.AdminKnowledgeRecord
import com.example.model.AdminMediaRecord
import com.example.model.AppSettings
import com.example.model.MemoryRecord
import com.example.model.SmartPersonality
import com.example.model.SupportedLanguages
import com.example.model.VisibilityLevel
import com.example.util.AutomationActionKind
import com.example.util.CodingLanguageSpec
import com.example.util.CodingTaskKind
import com.example.util.CreatorKnowledgeManager
import com.example.util.CreativeStudioMode
import com.example.util.CreativeStudioService
import com.example.util.SmartTaskAutomationService
import com.example.util.UniversalCodingEngine
import com.example.util.VoiceHelper
import com.example.viewmodel.ExtractedMemoryCandidate
import kotlin.math.abs

data class OrchestrationPlan(
    val intent: IntentType,
    val activePersonality: SmartPersonality,
    val shouldRunWebLookup: Boolean,
    val shouldSearchRealPhotos: Boolean,
    val creativeMode: CreativeStudioMode?,
    val automationAction: AutomationActionKind?,
    val codingTaskKind: CodingTaskKind?,
    val detectedCodingLanguages: List<CodingLanguageSpec>,
    val voiceConversationIntent: VoiceHelper.VoiceConversationIntent?,
    val conversionQuery: com.example.data.network.CurrencyAndUnitConverterService.ParsedConversionQuery? = null,
    val funContentKind: com.example.data.network.FunContentKind? = null,
    val wantsQrScanner: Boolean = false
)

/**
 * Coordinates unified task routing across Smart Personalities, Live Web Intelligence,
 * Multilingual Voice, Creative Studio, Smart Task Automation, Universal Coding Engine,
 * Memory Retrieval, Creator Knowledge, Security Guards, and Offline Local Mode.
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

    fun planRequest(
        prompt: String,
        recentHistory: List<Pair<String, String>>,
        settings: AppSettings = AppSettings(),
        hasSourceImageInTurnOrHistory: Boolean = false
    ): OrchestrationPlan {
        val intent = aiRepository.detectIntent(prompt, recentHistory)
        val emotion = aiRepository.detectEmotion(prompt)
        val activePersonality = aiRepository.resolveSmartPersonality(
            prompt = prompt,
            intent = intent,
            emotion = emotion,
            preferredPersonality = settings.resolvedPreferredPersonality()
        )
        val shouldSearchRealPhotos = CreativeStudioService.isRealPhotoSearchRequest(prompt)
        val creativeMode = if (!shouldSearchRealPhotos && intent != IntentType.CREATOR_PHOTO) {
            CreativeStudioService.detectCreativeMode(prompt, hasSourceImageInTurnOrHistory)
        } else null
        val automationAction = SmartTaskAutomationService.detectAutomationAction(prompt)
        val codingTaskKind = UniversalCodingEngine.detectCodingTaskKind(prompt)
        val detectedCodingLanguages = UniversalCodingEngine.detectLanguagesInPrompt(prompt)
        val voiceIntent = VoiceHelper.detectVoiceConversationRequest(prompt)
        val conversionQuery = com.example.data.network.CurrencyAndUnitConverterService.parseConversionQuery(prompt)
        val funContentKind = if (conversionQuery == null) {
            com.example.data.network.QuotesJokesFactsService.detectKind(prompt)
        } else null
        val wantsQrScanner = com.example.util.QrLinkSafetyHelper.isQrScannerPrompt(prompt)
        val shouldRunWebLookup = !shouldSearchRealPhotos &&
            creativeMode == null &&
            conversionQuery == null &&
            funContentKind == null &&
            !wantsQrScanner &&
            shouldRunWebOrUrlLookup(prompt, intent)

        return OrchestrationPlan(
            intent = intent,
            activePersonality = activePersonality,
            shouldRunWebLookup = shouldRunWebLookup,
            shouldSearchRealPhotos = shouldSearchRealPhotos,
            creativeMode = creativeMode,
            automationAction = automationAction,
            codingTaskKind = codingTaskKind,
            detectedCodingLanguages = detectedCodingLanguages,
            voiceConversationIntent = voiceIntent,
            conversionQuery = conversionQuery,
            funContentKind = funContentKind,
            wantsQrScanner = wantsQrScanner
        )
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
        if (CreativeStudioService.isRealPhotoSearchRequest(prompt)) return false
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
            lower.contains("today's news") ||
            lower.contains("documentation") ||
            lower.contains("official docs") ||
            lower.contains("check docs") ||
            lower.contains("api docs") ||
            lower.contains("search docs") ||
            lower.contains("latest release") ||
            lower.contains("recent news")
    }

    fun extractCityForWeather(prompt: String): String {
        val inRegex = Regex(
            "(?:weather|temperature|forecast|mausam|barish|موسم|هوا)\\s+(?:in|of|for|at|mein|me|ke|ka|ki|په)?\\s*([A-Za-z\\u0600-\\u06FF\\s]{2,40})",
            RegexOption.IGNORE_CASE
        )
        val match = inRegex.find(prompt)
        if (match != null) {
            val raw = match.groupValues[1]
                .replace(Regex("\\s+(?:ka|ki|ke|kya|hai|mein|me|batao|today|aaj|tomorrow|now)$", RegexOption.IGNORE_CASE), "")
                .trim()
                .trimEnd('?', '.', '!', '؟')
            if (raw.isNotBlank() && raw.lowercase() !in setOf("today", "now", "here", "kya", "hai", "aaj", "tomorrow")) {
                return raw
            }
        }
        val beforeRegex = Regex("([A-Za-z]{2,30})\\s+(?:ka|ki|ke|mein|me)?\\s*(?:weather|temperature|mausam)", RegexOption.IGNORE_CASE)
        beforeRegex.find(prompt)?.let { bm ->
            val candidate = bm.groupValues[1].trim()
            if (candidate.isNotBlank() && candidate.lowercase() !in setOf("the", "what", "whats", "what's", "current", "live", "today", "aaj", "show", "tell", "check", "my")) {
                return candidate
            }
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
