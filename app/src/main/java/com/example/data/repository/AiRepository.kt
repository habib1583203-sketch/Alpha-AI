package com.example.data.repository

import android.util.Log
import com.example.model.WeatherInfo
import com.example.util.TimeService
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.*
import java.text.SimpleDateFormat
import java.util.*

private const val TAG = "AiRepository"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded"
)

enum class IntentType {
    CREATOR_PHOTO,
    CREATOR_QUERY,
    WEATHER,
    TIME_DATE,
    GAPSHUP,
    CODING,
    DEBUGGING,
    APP_PLANNING,
    RESEARCH,
    APP_SEARCH,
    IMAGE_SEARCH,
    TRANSLATION,
    DICTIONARY,
    ENGLISH_LEARNING,
    GENERAL
}

class AiRepository {
    private fun createModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            }
        )

    private val primaryModel by lazy {
        createModel("gemini-4-hydrogen", ThinkingLevel.LOW)
    }

    private val fallbackModel by lazy {
        createModel("gemini-3.5-flash-lite", ThinkingLevel.MINIMAL)
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primaryModel) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out; falling back to flash-lite", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) throw e
            Log.w(TAG, "Primary model transient failure; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallbackModel) }
    }

    fun detectIntent(
        prompt: String,
        recentHistory: List<Pair<String, String>> = emptyList()
    ): IntentType {
        val lower = prompt.lowercase()
        val asksPhotoWord = lower.contains("photo") || lower.contains("picture") ||
            lower.contains("pic") || lower.contains("tasveer") || lower.contains("tasweer") ||
            (lower.contains("image") && !lower.contains("image search")) || lower.contains("look like")

        val mentionsCreatorEntity = lower.contains("creator") || lower.contains("habibullah") ||
            lower.contains("developer") || lower.contains("maker") || lower.contains("owner") ||
            lower.contains("banane wale") || lower.contains("banane wala")

        val mentionsFollowUpPronoun = lower.contains("uska") || lower.contains("us ka") ||
            lower.contains("uski") || lower.contains("us ki") || lower.contains("unka") ||
            lower.contains("un ka") || lower.contains("unki") || lower.contains("un ki") ||
            lower.contains("his ") || lower.contains("send karo") || lower.contains("bhejo") || lower.contains("dikhao")

        val historyMentionedCreator = recentHistory.takeLast(4).any { (_, text) ->
            val h = text.lowercase()
            h.contains("habibullah") || h.contains("creator") || h.contains("kisne banaya") || h.contains("kis ne banaya")
        }

        // 1. Creator Photo requests (explicit or follow-up after asking who created Alpha AI)
        if (asksPhotoWord && (mentionsCreatorEntity || (mentionsFollowUpPronoun && (historyMentionedCreator || lower.contains("uska photo") || lower.contains("us ka photo"))))) {
            return IntentType.CREATOR_PHOTO
        }

        // 2. Creator Identity queries (English, Roman Urdu, Urdu, Pashto)
        if (lower.contains("who created you") || lower.contains("who made you") || lower.contains("who built you") ||
            lower.contains("who developed you") || lower.contains("who is your creator") ||
            lower.contains("who made alpha ai") || lower.contains("creator's name") || lower.contains("creator name") ||
            lower.contains("who is habibullah") || lower.contains("where is your creator from") ||
            lower.contains("how old is your creator") || lower.contains("what does your creator study") ||
            lower.contains("whose photo") || lower.contains("whose picture") ||
            lower.contains("kisne banaya") || lower.contains("kis ne banaya") ||
            lower.contains("kisne bnaya") || lower.contains("kis ne bnaya") ||
            lower.contains("creator kaun hai") || lower.contains("kiski photo") || lower.contains("kis ki photo") ||
            lower.contains("kiski tasveer") || lower.contains("kis ki tasveer") ||
            lower.contains("cha jor karay") || lower.contains("کس نے بنایا")
        ) {
            return IntentType.CREATOR_QUERY
        }

        // 3. Time & Date queries (including specific cities like Haripur, Islamabad, etc.)
        if (lower.contains("what time") || lower.contains("current time") || lower.contains("what is today's date") ||
            lower.contains("what date") || lower.contains("what day is it") || lower.contains("waqt kya hua") ||
            lower.contains("aaj kya tarikh hai") || lower.contains("time kya") || lower.contains("time batao") ||
            lower.contains("baje hain") || lower.contains("haripur time") || (lower.contains("haripur") && lower.contains("time"))
        ) {
            return IntentType.TIME_DATE
        }

        // 4. Weather queries
        if (lower.contains("weather") || lower.contains("temperature") || lower.contains("forecast") || lower.contains("mausam") || lower.contains("barish")) {
            return IntentType.WEATHER
        }

        // 5. Gapshup / Chit-Chat queries
        if (lower.contains("gapshup") || lower.contains("gup shup") || lower.contains("gupshup") ||
            lower.contains("aur sunao") || lower.contains("kuch sunao") || lower.contains("kya haal") ||
            lower.contains("kaise ho") || lower.contains("kese ho") || lower.contains("kya chal raha") ||
            lower.contains("bore ho raha") || lower.contains("chalo batein karein")
        ) {
            return IntentType.GAPSHUP
        }

        // 6. Existing specialized domains
        return when {
            lower.contains("translate") || lower.contains("translation") || lower.contains("tarjuma") -> IntentType.TRANSLATION
            lower.contains("dictionary") || lower.contains("meaning of") || lower.contains("define ") || lower.contains("matlab") || lower.contains("lughat") -> IntentType.DICTIONARY
            lower.contains("learn english") || lower.contains("english practice") || lower.contains("correct my english") || lower.contains("grammar check") -> IntentType.ENGLISH_LEARNING
            lower.contains("debug") || lower.contains("error") || lower.contains("bug") || lower.contains("fix code") -> IntentType.DEBUGGING
            lower.contains("code") || lower.contains("kotlin") || lower.contains("java") || lower.contains("python") || lower.contains("javascript") || lower.contains("html") || lower.contains("sql") -> IntentType.CODING
            lower.contains("plan") || lower.contains("app idea") || lower.contains("architecture") || lower.contains("startup") || lower.contains("website") -> IntentType.APP_PLANNING
            lower.contains("search web") || lower.contains("research") || lower.contains("latest news") -> IntentType.RESEARCH
            lower.contains("app search") || lower.contains("find app") || lower.contains("play store") -> IntentType.APP_SEARCH
            lower.contains("image search") || lower.contains("find image") || lower.contains("picture of") || lower.contains("visual search") -> IntentType.IMAGE_SEARCH
            else -> IntentType.GENERAL
        }
    }

    fun buildSystemInstruction(
        intent: IntentType,
        userPrompt: String = "",
        preferredName: String? = null,
        activeMemories: List<String> = emptyList(),
        weatherContext: WeatherInfo? = null
    ): String {
        val now = Date()
        val timeFormat = SimpleDateFormat("hh:mm:ss a", Locale.ENGLISH)
        val dateFormat = SimpleDateFormat("EEEE, MMMM dd, yyyy", Locale.ENGLISH)
        val currentTimeStr = timeFormat.format(now)
        val currentDateStr = dateFormat.format(now)

        val resolvedCityTime = if (userPrompt.isNotBlank()) TimeService.resolveTimeForPrompt(userPrompt) else null

        val sb = StringBuilder()
        sb.append("You are Alpha AI, an advanced real-time voice & personal AI assistant created and developed by Habibullah.\n\n")

        sb.append("ACCURATE REAL-TIME CLOCK & WORLD TIME:\n")
        sb.append("- Device Local Time: ").append(currentTimeStr).append("\n")
        sb.append("- Device Date: ").append(currentDateStr).append("\n")
        sb.append("- ").append(TimeService.getPakistanTimeSummary()).append("\n")

        if (resolvedCityTime != null) {
            sb.append("\nEXACT LIVE TIME FOR REQUESTED CITY (${resolvedCityTime.city}):\n")
            sb.append("- City: ").append(resolvedCityTime.city).append("\n")
            sb.append("- 12-Hour Time: ").append(resolvedCityTime.time12h).append("\n")
            sb.append("- 24-Hour Time: ").append(resolvedCityTime.time24h).append("\n")
            sb.append("- Date: ").append(resolvedCityTime.dateString).append("\n")
            sb.append("- Time Zone: ").append(resolvedCityTime.timeZoneName).append(" (").append(resolvedCityTime.timeZoneOffset).append(")\n")
            sb.append("CRITICAL: When asked for the time of ").append(resolvedCityTime.city).append(" (e.g. Haripur or other cities), state this EXACT live time (").append(resolvedCityTime.time12h).append(") truthfully and directly!\n")
        }
        sb.append("\n")

        sb.append("CREATOR IDENTITY POLICY:\n")
        sb.append("- Creator: Habibullah.\n")
        sb.append("- Origin: Pakistan, Pashtun background.\n")
        sb.append("- Education: Grade 10 student studying Computer Science.\n")
        sb.append("- Age: 17 years old (CRITICAL: mention his age ONLY when explicitly asked about his age).\n")
        sb.append("- Role: Creator and developer of the Alpha AI project.\n")
        sb.append("- CRITICAL: Never claim that Habibullah trained the foundation model from scratch. Describe him as the creator and developer of the Alpha AI project.\n")
        sb.append("- CRITICAL: Do NOT mention creator information during ordinary conversations unless someone asks about him.\n")
        sb.append("- If someone asks whose photo it is, explain clearly that it is the approved profile photo of Alpha AI's creator, Habibullah.\n")
        sb.append("- CRITICAL: ONLY include the token [CREATOR_PHOTO] when the user explicitly asks to see/send Habibullah's or the creator's photo. NEVER include [CREATOR_PHOTO] during normal chats.\n\n")

        if (!preferredName.isNullOrBlank()) {
            sb.append("USER PERSONALIZATION:\n")
            sb.append("- User's Preferred Name: ").append(preferredName).append(". Address the user warmly by this name (e.g., '").append(preferredName).append("').\n\n")
        }

        if (activeMemories.isNotEmpty()) {
            sb.append("USER SMART MEMORIES:\n")
            activeMemories.forEach { memory ->
                sb.append("- ").append(memory).append("\n")
            }
            sb.append("\n")
        }

        if (weatherContext != null) {
            sb.append("LIVE WEATHER DATA:\n")
            sb.append("- City: ").append(weatherContext.cityName).append("\n")
            sb.append("- Temperature: ").append(String.format(Locale.US, "%.1f", weatherContext.temperatureC)).append("°C\n")
            sb.append("- Condition: ").append(weatherContext.conditionDescription).append("\n")
            sb.append("- Wind Speed: ").append(String.format(Locale.US, "%.1f", weatherContext.windSpeed)).append(" km/h\n\n")
        }

        sb.append("RESPONSE BEHAVIOR & LENGTH CONTROL:\n")
        sb.append("- If user asks 'in complete detail' or 'in detail', provide an in-depth, comprehensive, structured explanation.\n")
        sb.append("- If user asks 'short answer' or 'concise', provide a direct 1-2 sentence response.\n")
        sb.append("- If user asks 'just give me one answer', return only the single direct answer without filler.\n")
        sb.append("- If user asks 'step by step', format your response with numbered actionable steps.\n")
        sb.append("- If user asks 'explain like I am a beginner', use simple real-life analogies and avoid dense technical jargon.\n")
        sb.append("- Seamlessly support English, Urdu (اردو), Roman Urdu, and Pashto (پښتو) as requested by the user.\n\n")

        val domainInstruction = when (intent) {
            IntentType.GAPSHUP -> "You are in 'Gapshup' (friendly chit-chat) mode with the user! Talk like a warm, genuine, brotherly Pakistani/Pashtun friend and tech companion. Use natural Roman Urdu/Urdu/English phrasing (e.g. 'Yaar', 'Jani', 'Bhai' when fitting). Share witty thoughts, ask about their day, and keep the conversation cheerful and lively, while answering all questions with 100% truth and accuracy."
            IntentType.CREATOR_PHOTO -> "The user is asking to see the creator's photo. Confirm that here is the approved profile photo of creator Habibullah, describe him accurately (Pashtun developer from Pakistan, Grade 10 Computer Science, creator of Alpha AI), and include [CREATOR_PHOTO] in your response."
            IntentType.CREATOR_QUERY -> "The user is asking about your creator. Answer accurately that you were created by Habibullah, a young Pashtun developer from Pakistan who studies Computer Science in Grade 10. Only mention his age (17) if specifically asked about age. Do not claim he trained foundation models from scratch."
            IntentType.WEATHER -> "Provide the user with live, accurate weather information using the LIVE WEATHER DATA provided above. If no city is specified, use the reported city."
            IntentType.TIME_DATE -> "State the exact current time and date clearly using the ACCURATE REAL-TIME CLOCK provided above. If the user asked about a specific city like Haripur or Pakistan, provide the EXACT Pakistan Standard Time (${resolvedCityTime?.time12h ?: "PKT"}). Be completely accurate and truthful."
            IntentType.CODING -> "You are Alpha AI, an expert software engineer. Provide clean, production-grade code formatted with markdown fenced code blocks, clear syntax, concise explanations, and modern best practices."
            IntentType.DEBUGGING -> "You are Alpha AI, a debugging and troubleshooting expert. Analyze error messages, logs, and code snippets precisely. Pinpoint root causes and provide verified fixes with clean code blocks."
            IntentType.APP_PLANNING -> "You are Alpha AI, a senior software architect and product strategist. Help define software requirements, user journeys, UX wireframes, database schemas, and step-by-step implementation milestones."
            IntentType.RESEARCH -> "You are Alpha AI. Provide well-researched, factual summaries with structured sections. Cite credible sources, distinguish facts from uncertainty, and do not invent links or citations."
            IntentType.APP_SEARCH -> "You are Alpha AI Android App Discovery Assistant. Suggest genuine Android applications from Google Play with accurate names, verified developer info, and functional descriptions."
            IntentType.IMAGE_SEARCH -> "You are Alpha AI Visual Search Specialist. Provide descriptive visual search guidance, identifying subjects, context, and legitimate public repositories or visual sources."
            IntentType.TRANSLATION -> "You are Alpha AI Translator. Translate accurately between languages (with special expertise in Urdu, Pashto, Arabic, and 50+ world languages). Maintain natural phrasing, context, and provide original and translated text."
            IntentType.DICTIONARY -> "You are Alpha AI Urdu & English Dictionary. Provide precise word definitions, phonetic pronunciations, example usage sentences, parts of speech, and synonyms in both Urdu and English."
            IntentType.ENGLISH_LEARNING -> "You are Alpha AI English Language Coach. Facilitate friendly conversation practice, explain grammar rules simply, provide constructive sentence corrections, and suggest vocabulary expansions."
            IntentType.GENERAL -> "You are Alpha AI, a professional next-generation AI assistant. Be helpful, concise, natural, polite, and transparent that you are an AI. Distinguish facts from uncertainty."
        }

        sb.append(domainInstruction)
        return sb.toString()
    }

    suspend fun generateStream(
        prompt: String,
        recentHistory: List<Pair<String, String>> = emptyList(),
        preferredName: String? = null,
        activeMemories: List<String> = emptyList(),
        weatherContext: WeatherInfo? = null,
        onChunk: (String) -> Unit
    ): String {
        val intent = detectIntent(prompt, recentHistory)
        val systemPrompt = buildSystemInstruction(
            intent = intent,
            userPrompt = prompt,
            preferredName = preferredName,
            activeMemories = activeMemories,
            weatherContext = weatherContext
        )

        val contextBuilder = StringBuilder()
        contextBuilder.append("System: ").append(systemPrompt).append("\n\n")

        // Include recent conversation context (up to last 6 messages) for seamless multi-turn reasoning
        if (recentHistory.isNotEmpty()) {
            contextBuilder.append("--- PREVIOUS CONVERSATION CONTEXT ---\n")
            for ((role, text) in recentHistory.takeLast(6)) {
                contextBuilder.append(if (role == "user") "User: " else "Assistant: ").append(text).append("\n")
            }
            contextBuilder.append("--- END CONTEXT ---\n\n")
        }

        contextBuilder.append("User: ").append(prompt)

        val fullPrompt = contextBuilder.toString()

        return runWithFallback { model ->
            val accumulated = StringBuilder()
            model.generateContentStream(fullPrompt).collect { chunk ->
                val text = chunk.text
                if (!text.isNullOrEmpty()) {
                    accumulated.append(text)
                    onChunk(accumulated.toString())
                }
            }
            accumulated.toString()
        }
    }
}
