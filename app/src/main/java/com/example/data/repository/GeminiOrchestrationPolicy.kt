package com.example.data.repository

import android.util.Log
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max

private const val ORCHESTRATION_TAG = "GeminiOrchestration"

data class GeminiModelSpec(
    val modelId: String,
    val thinkingLevel: ThinkingLevel
)

enum class GeminiFailureKind(val isEligibleForFallback: Boolean, val isQuotaExhausted: Boolean) {
    QUOTA_DAILY(isEligibleForFallback = true, isQuotaExhausted = true),
    QUOTA_RATE_LIMIT(isEligibleForFallback = true, isQuotaExhausted = true),
    TRANSIENT_UNAVAILABLE(isEligibleForFallback = true, isQuotaExhausted = false),
    NON_TRANSIENT(isEligibleForFallback = false, isQuotaExhausted = false)
}

/**
 * Thrown when all verified free-tier Gemini models are unavailable or cooling down after
 * quota/transient failures. Carries a friendly, user-safe message and never falls back to paid models.
 */
class AllFreeModelsUnavailableException(
    val isQuotaExhausted: Boolean,
    val isDailyQuota: Boolean = false,
    val retryAfterSeconds: Long? = null,
    val friendlyMessage: String,
    cause: Throwable? = null
) : RuntimeException(friendlyMessage, cause)

/**
 * Tracks short per-model cooldown windows after quota/rate-limit or 503 overload errors
 * so Alpha AI never retries endlessly against an exhausted free tier.
 */
class GeminiModelCooldownTracker(
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) {
    private data class CooldownEntry(
        val untilEpochMs: Long,
        val failureKind: GeminiFailureKind
    )

    private val entries = ConcurrentHashMap<String, CooldownEntry>()

    fun recordCooldown(modelId: String, kind: GeminiFailureKind) {
        val durationMs = cooldownDurationMs(kind)
        if (durationMs <= 0L) return
        val until = nowMs() + durationMs
        entries[modelId] = CooldownEntry(untilEpochMs = until, failureKind = kind)
    }

    fun recordSuccess(modelId: String) {
        entries.remove(modelId)
    }

    fun remainingCooldownSeconds(modelId: String): Long {
        val entry = entries[modelId] ?: return 0L
        val remainingMs = entry.untilEpochMs - nowMs()
        if (remainingMs <= 0L) {
            entries.remove(modelId)
            return 0L
        }
        return (remainingMs + 999L) / 1000L
    }

    fun isCoolingDown(modelId: String): Boolean = remainingCooldownSeconds(modelId) > 0L

    fun activeFailureKind(modelId: String): GeminiFailureKind? {
        val entry = entries[modelId] ?: return null
        if (entry.untilEpochMs - nowMs() <= 0L) {
            entries.remove(modelId)
            return null
        }
        return entry.failureKind
    }

    fun clear() {
        entries.clear()
    }

    companion object {
        const val DAILY_QUOTA_COOLDOWN_MS = 5 * 60 * 1000L // 5 minutes
        const val RATE_LIMIT_COOLDOWN_MS = 60 * 1000L // 60 seconds
        const val OVERLOAD_COOLDOWN_MS = 20 * 1000L // 20 seconds

        fun cooldownDurationMs(kind: GeminiFailureKind): Long = when (kind) {
            GeminiFailureKind.QUOTA_DAILY -> DAILY_QUOTA_COOLDOWN_MS
            GeminiFailureKind.QUOTA_RATE_LIMIT -> RATE_LIMIT_COOLDOWN_MS
            GeminiFailureKind.TRANSIENT_UNAVAILABLE -> OVERLOAD_COOLDOWN_MS
            GeminiFailureKind.NON_TRANSIENT -> 0L
        }
    }
}

/**
 * Single source of truth for Alpha AI's free-tier Gemini model allowlist, ThinkingLevel mapping,
 * error eligibility classification, cooldown protection, and bounded fallback execution.
 *
 * Verified free-tier models only:
 * - Primary: `gemini-4-hydrogen` (`ThinkingLevel.LOW`)
 * - Fallback / Data Saving: `gemini-3.5-flash-lite` (`ThinkingLevel.MINIMAL`)
 *
 * `gemini-3.8-flash`, preview models, and all paid-only models are strictly excluded.
 */
object GeminiOrchestrationPolicy {
    const val PRIMARY_MODEL_ID = "gemini-4-hydrogen"
    val PRIMARY_THINKING_LEVEL: ThinkingLevel = ThinkingLevel.LOW

    const val FALLBACK_MODEL_ID = "gemini-3.5-flash-lite"
    val FALLBACK_THINKING_LEVEL: ThinkingLevel = ThinkingLevel.MINIMAL

    val PRIMARY_SPEC = GeminiModelSpec(PRIMARY_MODEL_ID, PRIMARY_THINKING_LEVEL)
    val FALLBACK_SPEC = GeminiModelSpec(FALLBACK_MODEL_ID, FALLBACK_THINKING_LEVEL)

    val ALLOWED_FREE_MODEL_IDS: Set<String> = setOf(PRIMARY_MODEL_ID, FALLBACK_MODEL_ID)

    val sharedCooldownTracker = GeminiModelCooldownTracker()

    private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
    private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
    private val DAILY_QUOTA_PHRASES = listOf(
        "per day",
        "daily",
        "requests per day",
        "rpd"
    )
    private val QUOTA_RATE_LIMIT_PHRASES = listOf(
        "quota",
        "resource exhausted",
        "resource_exhausted",
        "rate limit",
        "too many requests"
    )
    private val TRANSIENT_OVERLOAD_PHRASES = listOf(
        "unavailable",
        "overloaded",
        "high demand",
        "deadline exceeded"
    )

    fun assertAllowedFreeModel(modelId: String) {
        require(modelId in ALLOWED_FREE_MODEL_IDS) {
            "Refusing unverified or paid Gemini model '$modelId'. Only free-tier verified models $ALLOWED_FREE_MODEL_IDS are permitted."
        }
    }

    fun resolveModelPair(dataSaving: Boolean): Pair<GeminiModelSpec, GeminiModelSpec> {
        return if (dataSaving) {
            FALLBACK_SPEC to PRIMARY_SPEC
        } else {
            PRIMARY_SPEC to FALLBACK_SPEC
        }
    }

    fun classifyFailure(e: Exception): GeminiFailureKind {
        if (e is RequestTimeoutException) {
            return GeminiFailureKind.TRANSIENT_UNAVAILABLE
        }
        if (e is QuotaExceededException) {
            val msg = e.message.orEmpty().lowercase()
            return if (DAILY_QUOTA_PHRASES.any { it in msg }) {
                GeminiFailureKind.QUOTA_DAILY
            } else {
                GeminiFailureKind.QUOTA_RATE_LIMIT
            }
        }
        if (e is ServerException) {
            val msg = e.message.orEmpty().lowercase()
            if ("app check" in msg || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(msg)) {
                return GeminiFailureKind.NON_TRANSIENT
            }
            val isDaily = DAILY_QUOTA_PHRASES.any { it in msg }
            val isQuota = Regex("\\b429\\b").containsMatchIn(msg) || QUOTA_RATE_LIMIT_PHRASES.any { it in msg }
            if (isQuota) {
                return if (isDaily) GeminiFailureKind.QUOTA_DAILY else GeminiFailureKind.QUOTA_RATE_LIMIT
            }
            if (TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(msg) ||
                TRANSIENT_OVERLOAD_PHRASES.any { it in msg }
            ) {
                return GeminiFailureKind.TRANSIENT_UNAVAILABLE
            }
        }
        return GeminiFailureKind.NON_TRANSIENT
    }

    fun isTransientAiFailure(e: Exception): Boolean = classifyFailure(e).isEligibleForFallback

    fun buildFriendlyUnavailableMessage(
        isQuotaExhausted: Boolean,
        isDailyQuota: Boolean,
        retryAfterSeconds: Long?
    ): String {
        return when {
            isDailyQuota ->
                "Both free AI models have reached their free-tier daily quota for now. Please try again later (daily limits reset at midnight Pacific Time). Alpha AI stays on the free tier and will not switch to paid models."
            isQuotaExhausted -> {
                val waitHint = retryAfterSeconds?.takeIf { it > 0L }?.let { " in about ${it}s" } ?: " shortly"
                "Both free AI models are currently at their free-tier rate limit. Please try again$waitHint. Alpha AI stays on the free tier and will not switch to paid models."
            }
            else ->
                "Both free AI models are temporarily busy or timed out. Please try again in a moment. Alpha AI stays on the free tier and will not switch to paid models."
        }
    }

    /**
     * Executes at most one call against [primarySpec] and, only on eligible transient/quota errors,
     * at most one fallback call against [fallbackSpec]. Never loops and never invokes paid models.
     */
    suspend fun <T> executeBounded(
        primarySpec: GeminiModelSpec = PRIMARY_SPEC,
        fallbackSpec: GeminiModelSpec = FALLBACK_SPEC,
        primaryTimeoutMs: Long,
        fallbackTimeoutMs: Long,
        cooldownTracker: GeminiModelCooldownTracker = sharedCooldownTracker,
        primaryCall: suspend () -> T,
        fallbackCall: suspend () -> T
    ): T {
        assertAllowedFreeModel(primarySpec.modelId)
        assertAllowedFreeModel(fallbackSpec.modelId)

        val primaryRem = cooldownTracker.remainingCooldownSeconds(primarySpec.modelId)
        val fallbackRem = cooldownTracker.remainingCooldownSeconds(fallbackSpec.modelId)

        if (primaryRem > 0L && fallbackRem > 0L) {
            val primaryKind = cooldownTracker.activeFailureKind(primarySpec.modelId)
            val fallbackKind = cooldownTracker.activeFailureKind(fallbackSpec.modelId)
            val isDaily = primaryKind == GeminiFailureKind.QUOTA_DAILY || fallbackKind == GeminiFailureKind.QUOTA_DAILY
            val isQuota = primaryKind?.isQuotaExhausted == true || fallbackKind?.isQuotaExhausted == true
            val minWait = minOf(primaryRem, fallbackRem)
            throw AllFreeModelsUnavailableException(
                isQuotaExhausted = isQuota,
                isDailyQuota = isDaily,
                retryAfterSeconds = minWait,
                friendlyMessage = buildFriendlyUnavailableMessage(
                    isQuotaExhausted = isQuota,
                    isDailyQuota = isDaily,
                    retryAfterSeconds = minWait
                )
            )
        }

        var primaryFailureKind: GeminiFailureKind? = cooldownTracker.activeFailureKind(primarySpec.modelId)
        var primaryError: Throwable? = null
        val skipPrimary = primaryRem > 0L

        if (!skipPrimary) {
            try {
                val result = withTimeout(primaryTimeoutMs) { primaryCall() }
                cooldownTracker.recordSuccess(primarySpec.modelId)
                return result
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                primaryFailureKind = GeminiFailureKind.TRANSIENT_UNAVAILABLE
                primaryError = e
                Log.w(ORCHESTRATION_TAG, "Primary model ${primarySpec.modelId} timed out after ${primaryTimeoutMs}ms; trying fallback once")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val kind = classifyFailure(e)
                if (!kind.isEligibleForFallback) {
                    throw e
                }
                cooldownTracker.recordCooldown(primarySpec.modelId, kind)
                primaryFailureKind = kind
                primaryError = e
                Log.w(ORCHESTRATION_TAG, "Primary model ${primarySpec.modelId} hit $kind; trying fallback once")
            }
        } else {
            Log.i(ORCHESTRATION_TAG, "Skipping primary ${primarySpec.modelId} (${primaryRem}s cooldown active); trying ${fallbackSpec.modelId}")
        }

        val currentFallbackRem = cooldownTracker.remainingCooldownSeconds(fallbackSpec.modelId)
        if (currentFallbackRem > 0L) {
            val fallbackKind = cooldownTracker.activeFailureKind(fallbackSpec.modelId)
            val isDaily = primaryFailureKind == GeminiFailureKind.QUOTA_DAILY || fallbackKind == GeminiFailureKind.QUOTA_DAILY
            val isQuota = primaryFailureKind?.isQuotaExhausted == true || fallbackKind?.isQuotaExhausted == true
            val waitSec = max(1L, minOf(cooldownTracker.remainingCooldownSeconds(primarySpec.modelId).takeIf { it > 0L } ?: currentFallbackRem, currentFallbackRem))
            throw AllFreeModelsUnavailableException(
                isQuotaExhausted = isQuota,
                isDailyQuota = isDaily,
                retryAfterSeconds = waitSec,
                friendlyMessage = buildFriendlyUnavailableMessage(
                    isQuotaExhausted = isQuota,
                    isDailyQuota = isDaily,
                    retryAfterSeconds = waitSec
                ),
                cause = primaryError
            )
        }

        return try {
            val result = withTimeout(fallbackTimeoutMs) { fallbackCall() }
            cooldownTracker.recordSuccess(fallbackSpec.modelId)
            result
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            val isDaily = primaryFailureKind == GeminiFailureKind.QUOTA_DAILY
            val isQuota = primaryFailureKind?.isQuotaExhausted == true
            val waitSec = cooldownTracker.remainingCooldownSeconds(primarySpec.modelId).takeIf { it > 0L }
            throw AllFreeModelsUnavailableException(
                isQuotaExhausted = isQuota,
                isDailyQuota = isDaily,
                retryAfterSeconds = waitSec,
                friendlyMessage = buildFriendlyUnavailableMessage(
                    isQuotaExhausted = isQuota,
                    isDailyQuota = isDaily,
                    retryAfterSeconds = waitSec
                ),
                cause = e
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val fallbackKind = classifyFailure(e)
            if (!fallbackKind.isEligibleForFallback) {
                throw e
            }
            cooldownTracker.recordCooldown(fallbackSpec.modelId, fallbackKind)
            val isDaily = primaryFailureKind == GeminiFailureKind.QUOTA_DAILY || fallbackKind == GeminiFailureKind.QUOTA_DAILY
            val isQuota = primaryFailureKind?.isQuotaExhausted == true || fallbackKind.isQuotaExhausted
            val pRem = cooldownTracker.remainingCooldownSeconds(primarySpec.modelId)
            val fRem = cooldownTracker.remainingCooldownSeconds(fallbackSpec.modelId)
            val waitSec = listOf(pRem, fRem).filter { it > 0L }.minOrNull()
            throw AllFreeModelsUnavailableException(
                isQuotaExhausted = isQuota,
                isDailyQuota = isDaily,
                retryAfterSeconds = waitSec,
                friendlyMessage = buildFriendlyUnavailableMessage(
                    isQuotaExhausted = isQuota,
                    isDailyQuota = isDaily,
                    retryAfterSeconds = waitSec
                ),
                cause = e
            )
        }
    }

    internal fun resetSharedCooldownsForTesting() {
        sharedCooldownTracker.clear()
    }
}
