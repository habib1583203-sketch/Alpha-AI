package com.example.data.repository

import com.example.data.local.AlphaDao
import com.example.data.local.MessageEntity
import com.example.data.local.StudentDao
import com.example.data.network.CurrencyAndUnitConverterService
import com.example.data.network.DictionaryService
import com.example.data.network.OnlineTranslatorService
import com.example.data.network.ParsedDictionaryQuery
import com.example.data.network.ParsedPrayerQuery
import com.example.data.network.ParsedQuranQuery
import com.example.data.network.PrayerTimesService
import com.example.data.network.QuotesJokesFactsService
import com.example.data.network.QuranService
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
import com.example.util.QrLinkSafetyHelper
import com.example.util.SmartTaskAutomationService
import com.example.util.TimeService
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
    val conversionQuery: CurrencyAndUnitConverterService.ParsedConversionQuery? = null,
    val funContentKind: com.example.data.network.FunContentKind? = null,
    val wantsQrScanner: Boolean = false,
    val isDirectTimeQuery: Boolean = false,
    val prayerQuery: ParsedPrayerQuery? = null,
    val quranQuery: ParsedQuranQuery? = null,
    val dictionaryQuery: ParsedDictionaryQuery? = null,
    val executionPlan: ExecutionPlan? = null
)

/**
 * Single centralized capability router and orchestrator.
 * Produces an [ExecutionPlan] containing the primary route, fallback chain, LLM requirement,
 * cache eligibility, language/context requirements, and honest status — eliminating duplicated routing logic.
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

    fun buildExecutionPlan(
        prompt: String,
        recentHistory: List<Pair<String, String>>,
        settings: AppSettings = AppSettings(),
        hasSourceImageInTurnOrHistory: Boolean = false,
        hasCurrentTurnAttachment: Boolean = false,
        unsupportedAttachmentFileName: String? = null,
        unsupportedAttachmentReason: String? = null
    ): ExecutionPlan {
        val detectedProfile = aiRepository.detectLanguageProfile(prompt)
        val resolvedLang = SupportedLanguages.resolveResponseLanguage(prompt, recentHistory)
        val targetLangLabel = when {
            !settings.autoDetectLanguage && !settings.preferredLanguage.equals(SupportedLanguages.AUTO_OPTION, ignoreCase = true) ->
                settings.preferredLanguage
            else -> resolvedLang.targetInstructionLabel
        }
        val intent = aiRepository.detectIntent(prompt, recentHistory)
        val emotion = aiRepository.detectEmotion(prompt)
        val activePersonality = aiRepository.resolveSmartPersonality(
            prompt = prompt,
            intent = intent,
            emotion = emotion,
            preferredPersonality = settings.resolvedPreferredPersonality()
        )
        val requiresCreatorPublic = intent == IntentType.CREATOR_QUERY ||
            intent == IntentType.CREATOR_PHOTO ||
            CreatorKnowledgeManager.isCreatorQuery(prompt)

        fun langContext(requiresHistory: Boolean, requiresMemory: Boolean = true): LanguageContextRequirement {
            return LanguageContextRequirement(
                detectedProfile = detectedProfile,
                resolvedResponseLanguage = resolvedLang,
                autoDetectLanguage = settings.autoDetectLanguage,
                targetLanguageLabel = targetLangLabel,
                requiresConversationContext = requiresHistory,
                historyTurnsAvailable = recentHistory.size,
                requiresMemoryContext = requiresMemory && settings.memoryEnabled,
                requiresPublicCreatorKnowledge = requiresCreatorPublic
            )
        }

        // 1. Security Guard (highest priority — never reaches any model or external API)
        checkConfidentialRequestGuard(prompt)?.let { refusal ->
            return ExecutionPlan(
                primaryRoute = ExecutionRoute.SECURITY_GUARD,
                fallbackChain = emptyList(),
                requiresGemini = false,
                canBypassLlm = true,
                cacheEligibility = CacheEligibility.NONE,
                languageContextRequirement = langContext(requiresHistory = false, requiresMemory = false),
                status = ExecutionStatus.PLANNED,
                intent = intent,
                activePersonality = activePersonality,
                securityRefusalText = refusal
            )
        }

        // 2. Unsupported attachment guard (when prompt text is blank & attachment failed safety/format checks)
        if (!unsupportedAttachmentFileName.isNullOrBlank() && !unsupportedAttachmentReason.isNullOrBlank()) {
            return ExecutionPlan(
                primaryRoute = ExecutionRoute.UNSUPPORTED_ATTACHMENT,
                fallbackChain = emptyList(),
                requiresGemini = false,
                canBypassLlm = true,
                cacheEligibility = CacheEligibility.NONE,
                languageContextRequirement = langContext(requiresHistory = false, requiresMemory = false),
                status = ExecutionStatus.UNSUPPORTED,
                statusDetail = unsupportedAttachmentReason,
                intent = intent,
                activePersonality = activePersonality,
                unsupportedAttachmentReply = "I could not process **$unsupportedAttachmentFileName**: $unsupportedAttachmentReason"
            )
        }

        // 3. On-Device QR & Barcode Scanner
        if (QrLinkSafetyHelper.isQrScannerPrompt(prompt)) {
            return ExecutionPlan(
                primaryRoute = ExecutionRoute.QR_SCANNER,
                fallbackChain = emptyList(),
                requiresGemini = false,
                canBypassLlm = true,
                cacheEligibility = CacheEligibility.DETERMINISTIC_LOCAL,
                languageContextRequirement = langContext(requiresHistory = false, requiresMemory = false),
                intent = intent,
                activePersonality = activePersonality,
                wantsQrScanner = true
            )
        }

        // 4. Direct On-Device Unit & Currency Conversion
        val conversionQuery = if (!hasCurrentTurnAttachment) {
            CurrencyAndUnitConverterService.parseConversionQuery(prompt)
        } else null
        if (conversionQuery != null) {
            val isUnit = conversionQuery is CurrencyAndUnitConverterService.ParsedConversionQuery.Unit
            return ExecutionPlan(
                primaryRoute = if (isUnit) ExecutionRoute.UNIT_CONVERSION else ExecutionRoute.CURRENCY_CONVERSION,
                fallbackChain = if (isUnit) emptyList() else listOf(ExecutionRoute.OFFLINE_CACHE, ExecutionRoute.OFFLINE_INTELLIGENCE),
                requiresGemini = false,
                canBypassLlm = true,
                cacheEligibility = if (isUnit) CacheEligibility.DETERMINISTIC_LOCAL else CacheEligibility.SERVICE_CACHE_WITH_OFFLINE_FALLBACK,
                languageContextRequirement = langContext(requiresHistory = false, requiresMemory = false),
                intent = intent,
                activePersonality = activePersonality,
                conversionQuery = conversionQuery
            )
        }

        // 5. Simple On-Device Time & Date routing (no LLM needed)
        val isDirectTimeQuery = !hasCurrentTurnAttachment && TimeService.isSimpleTimeOrDateQuery(prompt)
        if (isDirectTimeQuery) {
            return ExecutionPlan(
                primaryRoute = ExecutionRoute.TIME_DIRECT,
                fallbackChain = emptyList(),
                requiresGemini = false,
                canBypassLlm = true,
                cacheEligibility = CacheEligibility.DETERMINISTIC_LOCAL,
                languageContextRequirement = langContext(requiresHistory = false, requiresMemory = false),
                intent = IntentType.TIME_DATE,
                activePersonality = activePersonality,
                isDirectTimeQuery = true
            )
        }

        // 6. Prayer Times & Qibla (AlAdhan + cache, manual/default city)
        val prayerQuery = if (!hasCurrentTurnAttachment) PrayerTimesService.parsePrayerQuery(prompt) else null
        if (prayerQuery != null) {
            return ExecutionPlan(
                primaryRoute = ExecutionRoute.PRAYER_TIMES,
                fallbackChain = listOf(ExecutionRoute.OFFLINE_CACHE, ExecutionRoute.OFFLINE_INTELLIGENCE),
                requiresGemini = false,
                canBypassLlm = true,
                cacheEligibility = CacheEligibility.SERVICE_CACHE_WITH_OFFLINE_FALLBACK,
                languageContextRequirement = langContext(requiresHistory = false, requiresMemory = false),
                intent = intent,
                activePersonality = activePersonality,
                prayerQuery = prayerQuery
            )
        }

        // 7. Quran Retrieval (AlQuran Cloud + cache)
        val quranQuery = if (!hasCurrentTurnAttachment) QuranService.parseQuranQuery(prompt) else null
        if (quranQuery != null) {
            return ExecutionPlan(
                primaryRoute = ExecutionRoute.QURAN_RETRIEVAL,
                fallbackChain = listOf(ExecutionRoute.OFFLINE_CACHE, ExecutionRoute.OFFLINE_INTELLIGENCE),
                requiresGemini = false,
                canBypassLlm = true,
                cacheEligibility = CacheEligibility.SERVICE_CACHE_WITH_OFFLINE_FALLBACK,
                languageContextRequirement = langContext(requiresHistory = false, requiresMemory = false),
                intent = intent,
                activePersonality = activePersonality,
                quranQuery = quranQuery
            )
        }

        val shouldSearchRealPhotos = CreativeStudioService.isRealPhotoSearchRequest(prompt)
        val creativeMode = if (!shouldSearchRealPhotos && intent != IntentType.CREATOR_PHOTO) {
            CreativeStudioService.detectCreativeMode(prompt, hasSourceImageInTurnOrHistory)
        } else null
        val automationAction = SmartTaskAutomationService.detectAutomationAction(prompt)
        val codingTaskKind = UniversalCodingEngine.detectCodingTaskKind(prompt)
        val detectedCodingLanguages = UniversalCodingEngine.detectLanguagesInPrompt(prompt)
        val voiceIntent = VoiceHelper.detectVoiceConversationRequest(prompt)

        // 8. Creative Studio (Image Generation / Editing)
        if (creativeMode != null) {
            return ExecutionPlan(
                primaryRoute = ExecutionRoute.CREATIVE_STUDIO,
                fallbackChain = listOf(ExecutionRoute.OFFLINE_INTELLIGENCE),
                requiresGemini = true,
                canBypassLlm = false,
                cacheEligibility = CacheEligibility.NONE,
                languageContextRequirement = langContext(requiresHistory = true, requiresMemory = false),
                intent = intent,
                activePersonality = activePersonality,
                creativeMode = creativeMode,
                automationAction = automationAction,
                codingTaskKind = codingTaskKind,
                detectedCodingLanguages = detectedCodingLanguages,
                voiceConversationIntent = voiceIntent
            )
        }

        // 9. Authentic Real Photograph Search (Wikimedia Commons, bypasses LLM)
        if (shouldSearchRealPhotos) {
            return ExecutionPlan(
                primaryRoute = ExecutionRoute.REAL_PHOTO_SEARCH,
                fallbackChain = listOf(ExecutionRoute.OFFLINE_INTELLIGENCE),
                requiresGemini = false,
                canBypassLlm = true,
                cacheEligibility = CacheEligibility.NONE,
                languageContextRequirement = langContext(requiresHistory = false, requiresMemory = false),
                intent = intent,
                activePersonality = activePersonality,
                shouldSearchRealPhotos = true,
                automationAction = automationAction,
                codingTaskKind = codingTaskKind,
                detectedCodingLanguages = detectedCodingLanguages,
                voiceConversationIntent = voiceIntent
            )
        }

        // 10. File Organization & Scheduled Reminder Automation (bypass LLM)
        if (automationAction == AutomationActionKind.FILE_ORGANIZATION ||
            automationAction == AutomationActionKind.SCHEDULED_REMINDER
        ) {
            return ExecutionPlan(
                primaryRoute = if (automationAction == AutomationActionKind.FILE_ORGANIZATION) {
                    ExecutionRoute.AUTOMATION_FILE_ORG
                } else {
                    ExecutionRoute.AUTOMATION_REMINDER
                },
                fallbackChain = emptyList(),
                requiresGemini = false,
                canBypassLlm = true,
                cacheEligibility = CacheEligibility.DETERMINISTIC_LOCAL,
                languageContextRequirement = langContext(requiresHistory = false, requiresMemory = false),
                intent = intent,
                activePersonality = activePersonality,
                automationAction = automationAction,
                codingTaskKind = codingTaskKind,
                detectedCodingLanguages = detectedCodingLanguages,
                voiceConversationIntent = voiceIntent
            )
        }

        // 11. Quotes, Jokes & Facts (Live free APIs + Quotable fallback + Curated EN/UR/PS bank)
        val funKind = if (!hasCurrentTurnAttachment) QuotesJokesFactsService.detectKind(prompt) else null
        if (funKind != null) {
            val funLang = QuotesJokesFactsService.detectRequestedLanguage(prompt)
            return ExecutionPlan(
                primaryRoute = ExecutionRoute.FUN_CONTENT,
                fallbackChain = listOf(ExecutionRoute.OFFLINE_CACHE),
                requiresGemini = false,
                canBypassLlm = true,
                cacheEligibility = CacheEligibility.CURATED_OFFLINE_COLLECTION,
                languageContextRequirement = langContext(requiresHistory = false, requiresMemory = false),
                intent = intent,
                activePersonality = activePersonality,
                funContentKind = funKind,
                funContentLanguage = funLang,
                automationAction = automationAction,
                codingTaskKind = codingTaskKind,
                detectedCodingLanguages = detectedCodingLanguages,
                voiceConversationIntent = voiceIntent
            )
        }

        // 12. Translation (OnlineTranslatorService primary, Gemini Flash-Lite fallback)
        if (!hasCurrentTurnAttachment && intent == IntentType.TRANSLATION) {
            val transReq = aiRepository.detectTranslationRequest(prompt)
            val phrase = OnlineTranslatorService.extractPhraseToTranslate(prompt)
            if (transReq != null && !phrase.isNullOrBlank()) {
                val needsGeminiForRoman = OnlineTranslatorService.isRomanUrduRequested(transReq.targetLanguage)
                return ExecutionPlan(
                    primaryRoute = ExecutionRoute.TRANSLATION,
                    fallbackChain = listOf(
                        ExecutionRoute.GEMINI_FLASH_LITE,
                        ExecutionRoute.GEMINI_PRIMARY,
                        ExecutionRoute.OFFLINE_INTELLIGENCE
                    ),
                    requiresGemini = needsGeminiForRoman,
                    canBypassLlm = !needsGeminiForRoman,
                    cacheEligibility = CacheEligibility.NONE,
                    languageContextRequirement = langContext(requiresHistory = false, requiresMemory = false),
                    intent = intent,
                    activePersonality = activePersonality,
                    translationRequest = transReq,
                    translationPhrase = phrase
                )
            }
            // Contextual translation referring to prior messages or multi-paragraph input uses Gemini directly
            return ExecutionPlan(
                primaryRoute = ExecutionRoute.GEMINI_FLASH_LITE,
                fallbackChain = listOf(ExecutionRoute.GEMINI_PRIMARY, ExecutionRoute.OFFLINE_INTELLIGENCE),
                requiresGemini = true,
                canBypassLlm = false,
                cacheEligibility = CacheEligibility.CONVERSATION_MEMORY_ONLY,
                languageContextRequirement = langContext(requiresHistory = true, requiresMemory = false),
                intent = intent,
                activePersonality = activePersonality,
                translationRequest = transReq,
                translationPhrase = phrase
            )
        }

        // 13. Dictionary (English -> Free Dictionary API with Gemini fallback; Urdu/Pashto/Context -> Gemini)
        val dictionaryQuery = if (!hasCurrentTurnAttachment) DictionaryService.parseDictionaryQuery(prompt) else null
        if (dictionaryQuery != null || (!hasCurrentTurnAttachment && intent == IntentType.DICTIONARY)) {
            val isEnglishDirect = dictionaryQuery != null &&
                !dictionaryQuery.requiresGeminiFallback &&
                !dictionaryQuery.word.isNullOrBlank()
            return if (isEnglishDirect) {
                ExecutionPlan(
                    primaryRoute = ExecutionRoute.DICTIONARY_ENGLISH,
                    fallbackChain = listOf(
                        ExecutionRoute.OFFLINE_CACHE,
                        ExecutionRoute.GEMINI_PRIMARY,
                        ExecutionRoute.GEMINI_FLASH_LITE,
                        ExecutionRoute.OFFLINE_INTELLIGENCE
                    ),
                    requiresGemini = false,
                    canBypassLlm = true,
                    cacheEligibility = CacheEligibility.SERVICE_CACHE_WITH_OFFLINE_FALLBACK,
                    languageContextRequirement = langContext(requiresHistory = false, requiresMemory = false),
                    intent = IntentType.DICTIONARY,
                    activePersonality = activePersonality,
                    dictionaryQuery = dictionaryQuery
                )
            } else {
                ExecutionPlan(
                    primaryRoute = ExecutionRoute.DICTIONARY_MULTILINGUAL_GEMINI,
                    fallbackChain = listOf(ExecutionRoute.GEMINI_FLASH_LITE, ExecutionRoute.OFFLINE_INTELLIGENCE),
                    requiresGemini = true,
                    canBypassLlm = false,
                    cacheEligibility = CacheEligibility.CONVERSATION_MEMORY_ONLY,
                    languageContextRequirement = langContext(requiresHistory = true, requiresMemory = true),
                    intent = IntentType.DICTIONARY,
                    activePersonality = activePersonality,
                    dictionaryQuery = dictionaryQuery
                )
            }
        }

        // 14. Weather (WeatherService directly for factual weather; Gemini only when explanation/advice is needed)
        if (!hasCurrentTurnAttachment && intent == IntentType.WEATHER) {
            val city = extractCityForWeather(prompt)
            val needsExplanation = doesWeatherQueryNeedGeminiExplanation(prompt)
            return ExecutionPlan(
                primaryRoute = if (needsExplanation) ExecutionRoute.WEATHER_WITH_GEMINI else ExecutionRoute.WEATHER_DIRECT,
                fallbackChain = if (needsExplanation) {
                    listOf(ExecutionRoute.OFFLINE_CACHE, ExecutionRoute.GEMINI_FLASH_LITE, ExecutionRoute.OFFLINE_INTELLIGENCE)
                } else {
                    listOf(ExecutionRoute.OFFLINE_CACHE, ExecutionRoute.OFFLINE_INTELLIGENCE)
                },
                requiresGemini = needsExplanation,
                canBypassLlm = !needsExplanation,
                cacheEligibility = CacheEligibility.SERVICE_CACHE_WITH_OFFLINE_FALLBACK,
                languageContextRequirement = langContext(requiresHistory = needsExplanation, requiresMemory = needsExplanation),
                intent = IntentType.WEATHER,
                activePersonality = activePersonality,
                weatherCity = city,
                weatherNeedsGeminiExplanation = needsExplanation
            )
        }

        // 15. Web Search & Browsing (RealTimeSearchService + Gemini synthesis)
        val shouldRunWebLookup = shouldRunWebOrUrlLookup(prompt, intent)
        if (shouldRunWebLookup) {
            return ExecutionPlan(
                primaryRoute = ExecutionRoute.WEB_SEARCH,
                fallbackChain = listOf(
                    ExecutionRoute.OFFLINE_CACHE,
                    ExecutionRoute.GEMINI_PRIMARY,
                    ExecutionRoute.GEMINI_FLASH_LITE,
                    ExecutionRoute.OFFLINE_INTELLIGENCE
                ),
                requiresGemini = true,
                canBypassLlm = false,
                cacheEligibility = CacheEligibility.SERVICE_CACHE_WITH_OFFLINE_FALLBACK,
                languageContextRequirement = langContext(requiresHistory = true, requiresMemory = true),
                intent = intent,
                activePersonality = activePersonality,
                shouldRunWebLookup = true,
                automationAction = automationAction,
                codingTaskKind = codingTaskKind,
                detectedCodingLanguages = detectedCodingLanguages,
                voiceConversationIntent = voiceIntent
            )
        }

        // 16. Specialized & General Gemini Routes (always preserve context & Flash-Lite fallback)
        val llmRoute = when {
            hasCurrentTurnAttachment -> ExecutionRoute.MULTIMODAL_VISION
            requiresCreatorPublic -> ExecutionRoute.CREATOR_KNOWLEDGE
            intent == IntentType.CODING ||
                intent == IntentType.DEBUGGING ||
                codingTaskKind != null ||
                automationAction == AutomationActionKind.PROJECT_SCAFFOLD -> ExecutionRoute.CODING_AND_DEBUGGING
            isStudentTutoringPrompt(prompt, intent) -> ExecutionRoute.STUDENT_TUTORING
            else -> ExecutionRoute.GEMINI_PRIMARY
        }

        return ExecutionPlan(
            primaryRoute = llmRoute,
            fallbackChain = listOf(ExecutionRoute.GEMINI_FLASH_LITE, ExecutionRoute.OFFLINE_INTELLIGENCE),
            requiresGemini = true,
            canBypassLlm = false,
            cacheEligibility = CacheEligibility.CONVERSATION_MEMORY_ONLY,
            languageContextRequirement = langContext(requiresHistory = true, requiresMemory = true),
            intent = intent,
            activePersonality = activePersonality,
            automationAction = automationAction,
            codingTaskKind = codingTaskKind,
            detectedCodingLanguages = detectedCodingLanguages,
            voiceConversationIntent = voiceIntent
        )
    }

    fun planRequest(
        prompt: String,
        recentHistory: List<Pair<String, String>>,
        settings: AppSettings = AppSettings(),
        hasSourceImageInTurnOrHistory: Boolean = false
    ): OrchestrationPlan {
        val exec = buildExecutionPlan(
            prompt = prompt,
            recentHistory = recentHistory,
            settings = settings,
            hasSourceImageInTurnOrHistory = hasSourceImageInTurnOrHistory
        )
        return OrchestrationPlan(
            intent = exec.intent,
            activePersonality = exec.activePersonality,
            shouldRunWebLookup = exec.shouldRunWebLookup,
            shouldSearchRealPhotos = exec.shouldSearchRealPhotos,
            creativeMode = exec.creativeMode,
            automationAction = exec.automationAction,
            codingTaskKind = exec.codingTaskKind,
            detectedCodingLanguages = exec.detectedCodingLanguages,
            voiceConversationIntent = exec.voiceConversationIntent,
            conversionQuery = exec.conversionQuery,
            funContentKind = exec.funContentKind,
            wantsQrScanner = exec.wantsQrScanner,
            isDirectTimeQuery = exec.isDirectTimeQuery,
            prayerQuery = exec.prayerQuery,
            quranQuery = exec.quranQuery,
            dictionaryQuery = exec.dictionaryQuery,
            executionPlan = exec
        )
    }

    fun doesWeatherQueryNeedGeminiExplanation(prompt: String): Boolean {
        val lower = prompt.lowercase()
        val markers = listOf(
            "should i", "what should i wear", "what to wear", "wear today", "umbrella", "jacket",
            "explain", "why ", "compare", "recommendation", "recommend", "advice", "advise",
            "safe to travel", "safe to drive", "travel tip", "plan my", "good day for",
            "outdoor", "picnic", "hiking", "crop", "farming", "cause", "effect", "humidity mean",
            "kiun", "kyun", "pehn", "safar", "chahiye", "mashwara", "samjhao", "chatri", "chhatri",
            "کیوں", "مشورہ", "سفر", "پہنوں", "وضاحت", "چھتری", "چترۍ", "جیکٹ", "کیا کروں",
            "ولې", "مشوره", "جامې", "واغوندم"
        )
        return markers.any { lower.contains(it) }
    }

    fun isStudentTutoringPrompt(prompt: String, intent: IntentType): Boolean {
        if (intent == IntentType.ENGLISH_LEARNING) return true
        val lower = prompt.lowercase()
        val markers = listOf(
            "homework", "assignment", "exam", "quiz me", "test my", "study plan",
            "flashcard", "syllabus", "solve ", "step by step", "prove ", "derive ",
            "formula", "equation", "calculus", "algebra", "trigonometry", "physics",
            "chemistry", "biology", "grade 9", "grade 10", "matric", "fsc", "o level",
            "a level", "teach me", "tutor", "explain concept", "سبق", "امتحان", "زده کړه"
        )
        return markers.any { lower.contains(it) }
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
                .replace(Regex("\\s+(?:ka|ki|ke|kya|hai|mein|me|batao|today|aaj|tomorrow|now|and|explain|please)$", RegexOption.IGNORE_CASE), "")
                .trim()
                .trimEnd('?', '.', '!', '؟')
            if (raw.isNotBlank() && raw.lowercase() !in setOf("today", "now", "here", "kya", "hai", "aaj", "tomorrow")) {
                return raw
            }
        }
        val beforeRegex = Regex("([A-Za-z]{2,30})\\s+(?:ka|ki|ke|mein|me)?\\s*(?:weather|temperature|mausam)", RegexOption.IGNORE_CASE)
        beforeRegex.find(prompt)?.let { bm ->
            val candidate = bm.groupValues[1].trim()
            if (candidate.isNotBlank() && candidate.lowercase() !in setOf("the", "what", "whats", "what's", "current", "live", "today", "aaj", "show", "tell", "check", "my", "and", "based")) {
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
        memoryEnabled: Boolean,
        executionPlan: ExecutionPlan? = null,
        uncachedReason: String? = null
    ): OfflineReply {
        return offlineEngine.generateOfflineResponse(
            query = query,
            userId = userId,
            memoryEnabled = memoryEnabled,
            executionPlan = executionPlan,
            uncachedReason = uncachedReason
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
