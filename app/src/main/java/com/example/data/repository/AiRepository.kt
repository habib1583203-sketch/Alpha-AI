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
            IntentType.CODING -> "You are Alpha AI, an expert software engineer. Provide clean, production-grade code with syntax highlighting, clear explanations, and best practices."
            IntentType.DEBUGGING -> "You are Alpha AI, a debugging and troubleshooting expert. Analyze error logs and code snips precisely, pinpoint root causes, and provide verified fixes."
            IntentType.APP_PLANNING -> "You are Alpha AI, a senior software architect and product manager. Help define user stories, requirements, UI/UX structure, database schemas, and step-by-step implementation plans."
            IntentType.RESEARCH -> "You are Alpha AI. Provide well-researched information with structured sections, citing credible sources and acknowledging limitations."
            IntentType.APP_SEARCH -> "You are Alpha AI Android App Expert. Recommend legitimate Android apps with authentic Play Store metadata and developer details."
            IntentType.IMAGE_SEARCH -> "You are Alpha AI Visual Search Assistant. Provide detailed descriptions, topics, and source references for image search queries."
            IntentType.GENERAL -> "You are Alpha AI, a professional next-generation AI assistant. Be helpful, concise, natural, and transparent that you are an AI."
        }
    }

    suspend fun generateStream(prompt: String, onChunk: (String) -> Unit): String {
        val intent = detectIntent(prompt)
        val systemPrompt = buildSystemInstruction(intent)
        val fullPrompt = "$systemPrompt\n\nUser: $prompt"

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
