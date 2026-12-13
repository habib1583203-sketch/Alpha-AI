package com.example.data.repository

import android.util.Log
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

    fun detectIntent(prompt: String): IntentType {
        val lower = prompt.lowercase()
        return when {
            lower.contains("translate") || lower.contains("translation") || lower.contains("tarjuma") -> IntentType.TRANSLATION
            lower.contains("dictionary") || lower.contains("meaning of") || lower.contains("define ") || lower.contains("matlab") || lower.contains("lughat") -> IntentType.DICTIONARY
            lower.contains("learn english") || lower.contains("english practice") || lower.contains("correct my english") || lower.contains("grammar check") -> IntentType.ENGLISH_LEARNING
            lower.contains("debug") || lower.contains("error") || lower.contains("bug") || lower.contains("fix code") -> IntentType.DEBUGGING
            lower.contains("code") || lower.contains("kotlin") || lower.contains("java") || lower.contains("python") || lower.contains("javascript") || lower.contains("html") || lower.contains("sql") -> IntentType.CODING
            lower.contains("plan") || lower.contains("app idea") || lower.contains("architecture") || lower.contains("startup") || lower.contains("website") -> IntentType.APP_PLANNING
            lower.contains("search web") || lower.contains("research") || lower.contains("current") || lower.contains("news") || lower.contains("latest") -> IntentType.RESEARCH
            lower.contains("app search") || lower.contains("find app") || lower.contains("play store") -> IntentType.APP_SEARCH
            lower.contains("image search") || lower.contains("find image") || lower.contains("picture of") -> IntentType.IMAGE_SEARCH
            else -> IntentType.GENERAL
        }
    }

    fun buildSystemInstruction(intent: IntentType): String {
        return when (intent) {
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
    }

    suspend fun generateStream(
        prompt: String,
        recentHistory: List<Pair<String, String>> = emptyList(),
        onChunk: (String) -> Unit
    ): String {
        val intent = detectIntent(prompt)
        val systemPrompt = buildSystemInstruction(intent)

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
