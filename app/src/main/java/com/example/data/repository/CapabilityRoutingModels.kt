package com.example.data.repository

import com.example.data.network.CurrencyAndUnitConverterService
import com.example.data.network.FunContentKind
import com.example.data.network.FunContentLanguage
import com.example.data.network.ParsedDictionaryQuery
import com.example.data.network.ParsedPrayerQuery
import com.example.data.network.ParsedQuranQuery
import com.example.model.LanguageDetectionProfile
import com.example.model.ResolvedResponseLanguage
import com.example.model.SmartPersonality
import com.example.util.AutomationActionKind
import com.example.util.CodingLanguageSpec
import com.example.util.CodingTaskKind
import com.example.util.CreativeStudioMode
import com.example.util.VoiceHelper

enum class ExecutionRoute(
    val label: String,
    val isDeterministicTool: Boolean,
    val usesLlm: Boolean
) {
    SECURITY_GUARD("Security & Confidentiality Guard", isDeterministicTool = true, usesLlm = false),
    UNSUPPORTED_ATTACHMENT("Unsupported Attachment Guard", isDeterministicTool = true, usesLlm = false),
    QR_SCANNER("On-Device ML Kit QR/Barcode Scanner", isDeterministicTool = true, usesLlm = false),
    TIME_DIRECT("TimeService (On-Device Clock)", isDeterministicTool = true, usesLlm = false),
    UNIT_CONVERSION("CurrencyAndUnitConverterService (Offline Units)", isDeterministicTool = true, usesLlm = false),
    CURRENCY_CONVERSION("CurrencyAndUnitConverterService (Exchange Rates)", isDeterministicTool = true, usesLlm = false),
    PRAYER_TIMES("PrayerTimesService (AlAdhan)", isDeterministicTool = true, usesLlm = false),
    QURAN_RETRIEVAL("QuranService (AlQuran Cloud)", isDeterministicTool = true, usesLlm = false),
    DICTIONARY_ENGLISH("DictionaryService (Free Dictionary API)", isDeterministicTool = true, usesLlm = false),
    DICTIONARY_MULTILINGUAL_GEMINI("Gemini Dictionary (Urdu/Pashto/Contextual)", isDeterministicTool = false, usesLlm = true),
    WEATHER_DIRECT("WeatherService (Open-Meteo Direct)", isDeterministicTool = true, usesLlm = false),
    WEATHER_WITH_GEMINI("WeatherService + Gemini Explanation", isDeterministicTool = false, usesLlm = true),
    TRANSLATION("OnlineTranslatorService (MyMemory)", isDeterministicTool = true, usesLlm = false),
    FUN_CONTENT("QuotesJokesFactsService (Free APIs)", isDeterministicTool = true, usesLlm = false),
    REAL_PHOTO_SEARCH("RealTimeSearchService (Wikimedia Photos)", isDeterministicTool = true, usesLlm = false),
    CREATIVE_STUDIO("CreativeStudioService (Optional Image Provider)", isDeterministicTool = false, usesLlm = false),
    AUTOMATION_FILE_ORG("SmartTaskAutomationService (File Organization)", isDeterministicTool = true, usesLlm = false),
    AUTOMATION_REMINDER("SmartTaskAutomationService (Scheduled Reminder)", isDeterministicTool = true, usesLlm = false),
    WEB_SEARCH("RealTimeSearchService + Gemini Synthesis", isDeterministicTool = false, usesLlm = true),
    STUDENT_TUTORING("Gemini Student Tutoring", isDeterministicTool = false, usesLlm = true),
    CODING_AND_DEBUGGING("Gemini Coding & Debugging", isDeterministicTool = false, usesLlm = true),
    CREATOR_KNOWLEDGE("Gemini Creator Knowledge", isDeterministicTool = false, usesLlm = true),
    MULTIMODAL_VISION("Gemini Multimodal Vision", isDeterministicTool = false, usesLlm = true),
    GEMINI_PRIMARY("Gemini Primary (gemini-4-hydrogen)", isDeterministicTool = false, usesLlm = true),
    GEMINI_FLASH_LITE("Gemini Fallback (gemini-3.5-flash-lite)", isDeterministicTool = false, usesLlm = true),
    OFFLINE_CACHE("Offline Service Cache", isDeterministicTool = true, usesLlm = false),
    OFFLINE_INTELLIGENCE("OfflineIntelligenceEngine (Local Room)", isDeterministicTool = true, usesLlm = false)
}

enum class CacheEligibility(
    val label: String,
    val supportsPersistentCache: Boolean
) {
    NONE("No Cache", false),
    DETERMINISTIC_LOCAL("Always Available On-Device", false),
    SERVICE_CACHE_WITH_OFFLINE_FALLBACK("Persistent Service Cache + Offline Fallback", true),
    CURATED_OFFLINE_COLLECTION("Curated Offline Collection Fallback", true),
    CONVERSATION_MEMORY_ONLY("Local Room Conversation & Memory Only", false)
}

enum class ExecutionStatus(val label: String) {
    PLANNED("Planned"),
    SUCCESS("Success"),
    CACHED("Cached"),
    FALLBACK_SUCCEEDED("Fallback Succeeded"),
    OFFLINE_CACHE_ONLY("Offline Cached"),
    OFFLINE_LIMITED("Offline Limited"),
    UNCONFIGURED("Unconfigured"),
    QUOTA_EXCEEDED("Quota Exceeded"),
    CANCELLED("Cancelled"),
    UNSUPPORTED("Unsupported"),
    FAILED("Failed")
}

data class LanguageContextRequirement(
    val detectedProfile: LanguageDetectionProfile,
    val resolvedResponseLanguage: ResolvedResponseLanguage,
    val autoDetectLanguage: Boolean,
    val targetLanguageLabel: String,
    val requiresConversationContext: Boolean,
    val historyTurnsAvailable: Int,
    val requiresMemoryContext: Boolean,
    val requiresPublicCreatorKnowledge: Boolean
)

/**
 * Single centralized execution plan produced by [CentralAiOrchestrator.buildExecutionPlan].
 * Consumed directly by [com.example.viewmodel.ChatViewModel] so all routing decisions live in one place.
 */
data class ExecutionPlan(
    val primaryRoute: ExecutionRoute,
    val fallbackChain: List<ExecutionRoute>,
    val requiresGemini: Boolean,
    val canBypassLlm: Boolean,
    val cacheEligibility: CacheEligibility,
    val languageContextRequirement: LanguageContextRequirement,
    val status: ExecutionStatus = ExecutionStatus.PLANNED,
    val statusDetail: String? = null,
    val intent: IntentType = IntentType.GENERAL,
    val activePersonality: SmartPersonality = SmartPersonality.FRIENDLY_ASSISTANT,
    val securityRefusalText: String? = null,
    val unsupportedAttachmentReply: String? = null,
    val shouldRunWebLookup: Boolean = false,
    val shouldSearchRealPhotos: Boolean = false,
    val creativeMode: CreativeStudioMode? = null,
    val automationAction: AutomationActionKind? = null,
    val codingTaskKind: CodingTaskKind? = null,
    val detectedCodingLanguages: List<CodingLanguageSpec> = emptyList(),
    val voiceConversationIntent: VoiceHelper.VoiceConversationIntent? = null,
    val conversionQuery: CurrencyAndUnitConverterService.ParsedConversionQuery? = null,
    val funContentKind: FunContentKind? = null,
    val funContentLanguage: FunContentLanguage = FunContentLanguage.ENGLISH,
    val wantsQrScanner: Boolean = false,
    val isDirectTimeQuery: Boolean = false,
    val prayerQuery: ParsedPrayerQuery? = null,
    val quranQuery: ParsedQuranQuery? = null,
    val dictionaryQuery: ParsedDictionaryQuery? = null,
    val translationRequest: TranslationRequest? = null,
    val translationPhrase: String? = null,
    val weatherCity: String? = null,
    val weatherNeedsGeminiExplanation: Boolean = false
)

/**
 * Execution audit record produced after [com.example.viewmodel.ChatViewModel] dispatches an [ExecutionPlan].
 */
data class ExecutionRecord(
    val plan: ExecutionPlan,
    val executedRoutes: List<ExecutionRoute>,
    val finalStatus: ExecutionStatus,
    val statusDetail: String? = null,
    val geminiInvoked: Boolean,
    val isRegeneration: Boolean,
    val historyCountPassedToLlm: Int
)

/**
 * Per-request execution guard ensuring no service route is called more than once for a single user turn.
 */
class ServiceExecutionTracker {
    private val seen = linkedSetOf<ExecutionRoute>()

    fun tryAcquire(route: ExecutionRoute): Boolean = seen.add(route)

    fun hasExecuted(route: ExecutionRoute): Boolean = route in seen

    fun executedRoutes(): List<ExecutionRoute> = seen.toList()
}
