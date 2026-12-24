package com.example.data.network

import android.util.Log
import com.aistudio.alphaai.phrone.BuildConfig
import com.example.model.RealPhotoSearchResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit

data class WorkerProxyConfig(
    val baseUrl: String,
    val connectTimeoutMs: Int = 8_000,
    val readTimeoutMs: Int = 15_000,
    val allowLoopbackForTesting: Boolean = false
) {
    val isConfigured: Boolean
        get() = isValidConfiguredUrl(baseUrl, allowLoopbackForTesting)

    companion object {
        fun normalizeBaseUrl(raw: String?): String {
            return raw.orEmpty()
                .trim()
                .removeSurrounding("\"")
                .removeSurrounding("'")
                .trim()
                .trimEnd('/')
        }

        fun fromBuildConfig(): WorkerProxyConfig {
            return WorkerProxyConfig(baseUrl = normalizeBaseUrl(BuildConfig.ALPHA_WORKER_BASE_URL))
        }

        fun isValidConfiguredUrl(rawUrl: String, allowLoopbackForTesting: Boolean = false): Boolean {
            val cleaned = normalizeBaseUrl(rawUrl)
            if (cleaned.isBlank()) return false
            return try {
                val uri = URI(cleaned)
                val scheme = uri.scheme?.lowercase().orEmpty()
                val host = uri.host?.lowercase().orEmpty()
                if (host.isBlank()) return false
                when {
                    scheme == "https" -> true
                    allowLoopbackForTesting && scheme == "http" && host in setOf("127.0.0.1", "localhost") -> true
                    else -> false
                }
            } catch (_: Exception) {
                false
            }
        }
    }
}

enum class WorkerEndpointKind(val label: String) {
    SEARCH("Web Search"),
    IMAGE_SEARCH("Photo Search"),
    IMAGE_GENERATION("Image Generation")
}

data class WorkerQuotaSnapshot(
    val searchRemaining: Int? = null,
    val imageSearchRemaining: Int? = null,
    val imageGenerationRemaining: Int? = null,
    val lastUpdatedAtMs: Long = 0L,
    val lastRateLimitEndpoint: WorkerEndpointKind? = null,
    val retryAfterSeconds: Long? = null,
    val lastErrorMessage: String? = null
)

sealed interface WorkerSearchResponse {
    data class Success(
        val results: List<SearchResult>,
        val provider: String,
        val fallbackUsed: Boolean,
        val remainingQuota: Int?
    ) : WorkerSearchResponse

    data class Unconfigured(
        val reason: String,
        val disabledByServer: Boolean = false
    ) : WorkerSearchResponse

    data class AuthRequired(val reason: String) : WorkerSearchResponse

    data class AppCheckFailed(
        val reason: String,
        val isReplayDetected: Boolean = false
    ) : WorkerSearchResponse

    data class QuotaExceeded(
        val reason: String,
        val retryAfterSeconds: Long?,
        val remainingQuota: Int?
    ) : WorkerSearchResponse

    data class Failed(
        val reason: String,
        val httpStatus: Int? = null,
        val retryAfterSeconds: Long? = null,
        val isRetryableFallbackFailure: Boolean = false
    ) : WorkerSearchResponse
}

sealed interface WorkerImageSearchResponse {
    data class Success(
        val photos: List<RealPhotoSearchResult>,
        val provider: String,
        val remainingQuota: Int?
    ) : WorkerImageSearchResponse

    data class Unconfigured(val reason: String) : WorkerImageSearchResponse
    data class AuthRequired(val reason: String) : WorkerImageSearchResponse
    data class AppCheckFailed(
        val reason: String,
        val isReplayDetected: Boolean = false
    ) : WorkerImageSearchResponse

    data class QuotaExceeded(
        val reason: String,
        val retryAfterSeconds: Long?,
        val remainingQuota: Int?
    ) : WorkerImageSearchResponse

    data class Failed(
        val reason: String,
        val httpStatus: Int? = null,
        val retryAfterSeconds: Long? = null
    ) : WorkerImageSearchResponse
}

sealed interface WorkerImageGenerationResponse {
    data class Success(
        val imageUrl: String?,
        val imageBase64: String?,
        val model: String,
        val remainingQuota: Int?,
        val mimeType: String? = null
    ) : WorkerImageGenerationResponse

    data class Disabled(val reason: String) : WorkerImageGenerationResponse
    data class Unconfigured(val reason: String) : WorkerImageGenerationResponse
    data class AuthRequired(val reason: String) : WorkerImageGenerationResponse
    data class AppCheckFailed(
        val reason: String,
        val isReplayDetected: Boolean = false
    ) : WorkerImageGenerationResponse

    data class QuotaExceeded(
        val reason: String,
        val retryAfterSeconds: Long?,
        val remainingQuota: Int?
    ) : WorkerImageGenerationResponse

    data class Failed(
        val reason: String,
        val httpStatus: Int? = null,
        val retryAfterSeconds: Long? = null
    ) : WorkerImageGenerationResponse
}

sealed interface WorkerHealthOutcome {
    data class Healthy(val service: String, val message: String) : WorkerHealthOutcome
    data class Unconfigured(val reason: String) : WorkerHealthOutcome
    data class Unreachable(val reason: String) : WorkerHealthOutcome
}

/**
 * Authenticated Cloudflare Worker proxy client matching `cloudflare-worker/src/index.ts`
 * and `cloudflare-worker/src/proxy-contract.ts`.
 *
 * Security invariants:
 * - Never sends an `Origin` header from Android (prevents browser CORS allowlist rejection).
 * - Never includes provider API keys on the client.
 * - Retries HTTP 401 at most once after forcing a fresh Firebase ID token + fresh App Check token.
 * - Never retries HTTP 429, 403 replay_detected, 501, or 504 timeouts automatically.
 */
object WorkerProxyService {
    private const val TAG = "WorkerProxyService"
    private const val MAX_SEARCH_QUERY_LEN = 500
    private const val MAX_IMAGE_PROMPT_LEN = 1000
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private val DISALLOWED_CONTROL_CHARS = Regex("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x7F]")
    val ALLOWED_IMAGE_ASPECT_RATIOS = setOf("1:1", "16:9", "9:16", "4:3", "3:4")

    private val _quotaSnapshot = MutableStateFlow(WorkerQuotaSnapshot())
    val quotaSnapshot: StateFlow<WorkerQuotaSnapshot> = _quotaSnapshot.asStateFlow()

    fun resetQuotaSnapshotForTesting() {
        _quotaSnapshot.value = WorkerQuotaSnapshot()
    }

    internal fun sanitizeProxyText(raw: String, maxLen: Int): String {
        return raw.replace(DISALLOWED_CONTROL_CHARS, " ")
            .trim()
            .take(maxLen)
    }

    private fun buildClient(config: WorkerProxyConfig): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(config.connectTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(config.readTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .writeTimeout(config.connectTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    private fun sanitizeHttpUrl(raw: String?, allowLoopbackForTesting: Boolean): String? {
        val candidate = raw.orEmpty().trim()
        if (candidate.isBlank()) return null
        return try {
            val uri = URI(candidate)
            val scheme = uri.scheme?.lowercase().orEmpty()
            val host = uri.host?.lowercase().orEmpty()
            if (host.isBlank()) return null
            val allowed = scheme == "https" ||
                (allowLoopbackForTesting && scheme == "http" && host in setOf("127.0.0.1", "localhost"))
            if (allowed) candidate else null
        } catch (_: Exception) {
            null
        }
    }

    private data class RawHttpOutcome(
        val statusCode: Int,
        val body: String,
        val remainingQuota: Int?,
        val retryAfterSeconds: Long?
    )

    private sealed interface ExecuteHttpResult {
        data class Response(val raw: RawHttpOutcome) : ExecuteHttpResult
        data class AuthUnavailable(val reason: String, val isSignInMissing: Boolean) : ExecuteHttpResult
        data class AppCheckUnavailable(val reason: String) : ExecuteHttpResult
        data class NetworkError(val reason: String) : ExecuteHttpResult
    }

    private suspend fun executeAuthenticatedPost(
        endpointUrl: String,
        jsonBody: String,
        config: WorkerProxyConfig,
        tokenProvider: WorkerAuthTokenProvider,
        preferLimitedUseAppCheck: Boolean,
        requireLimitedUseAppCheck: Boolean = false
    ): ExecuteHttpResult = withContext(Dispatchers.IO) {
        val client = buildClient(config)
        var forceRefresh = false

        for (attempt in 0..1) {
            val tokenResult = tokenProvider.acquireTokens(
                forceRefreshIdToken = forceRefresh,
                preferLimitedUseAppCheck = preferLimitedUseAppCheck,
                requireLimitedUseAppCheck = requireLimitedUseAppCheck
            )
            val tokens = when (tokenResult) {
                is WorkerAuthTokenResult.Available -> tokenResult.tokens
                is WorkerAuthTokenResult.NotSignedIn -> {
                    return@withContext ExecuteHttpResult.AuthUnavailable(tokenResult.reason, isSignInMissing = true)
                }
                is WorkerAuthTokenResult.TokenError -> {
                    if (requireLimitedUseAppCheck && tokenResult.reason.contains("App Check", ignoreCase = true)) {
                        return@withContext ExecuteHttpResult.AppCheckUnavailable(tokenResult.reason)
                    }
                    return@withContext ExecuteHttpResult.AuthUnavailable(tokenResult.reason, isSignInMissing = false)
                }
            }

            if (requireLimitedUseAppCheck && !tokens.isLimitedUseAppCheck) {
                return@withContext ExecuteHttpResult.AppCheckUnavailable(
                    "Protected image request requires a fresh limited-use Firebase App Check token."
                )
            }

            val request = Request.Builder()
                .url(endpointUrl)
                .post(jsonBody.toRequestBody(JSON_MEDIA_TYPE))
                .header("Authorization", "Bearer ${tokens.firebaseIdToken}")
                .header("X-Firebase-AppCheck", tokens.appCheckToken)
                .header("Accept", "application/json")
                .header("User-Agent", "AlphaAI-Android/1.0")
                .build()

            try {
                client.newCall(request).execute().use { resp ->
                    val bodyStr = resp.body?.string().orEmpty()
                    val remaining = resp.header("X-Alpha-Remaining-Quota")?.trim()?.toIntOrNull()
                    val retryAfter = resp.header("Retry-After")?.trim()?.toLongOrNull()

                    if (resp.code == 401 && attempt == 0) {
                        Log.d(TAG, "Worker returned 401; retrying once with refreshed Firebase ID + fresh App Check tokens.")
                        forceRefresh = true
                        return@use
                    }

                    return@withContext ExecuteHttpResult.Response(
                        RawHttpOutcome(
                            statusCode = resp.code,
                            body = bodyStr,
                            remainingQuota = remaining,
                            retryAfterSeconds = retryAfter
                        )
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                Log.w(TAG, "Worker request failed on $endpointUrl: ${e.message}")
                return@withContext ExecuteHttpResult.NetworkError(
                    e.localizedMessage ?: "Unable to reach Alpha AI cloud proxy."
                )
            } catch (e: Exception) {
                Log.w(TAG, "Unexpected error calling $endpointUrl: ${e.message}")
                return@withContext ExecuteHttpResult.NetworkError(
                    e.localizedMessage ?: "Cloud proxy request error."
                )
            }
        }

        ExecuteHttpResult.AuthUnavailable(
            "Authentication retry failed. Please sign in again with Google.",
            isSignInMissing = false
        )
    }

    private fun recordQuotaState(
        endpoint: WorkerEndpointKind,
        remainingQuota: Int?,
        retryAfterSeconds: Long? = null,
        errorMessage: String? = null,
        isRateLimited: Boolean = false
    ) {
        val current = _quotaSnapshot.value
        _quotaSnapshot.value = current.copy(
            searchRemaining = if (endpoint == WorkerEndpointKind.SEARCH && remainingQuota != null) {
                remainingQuota
            } else {
                current.searchRemaining
            },
            imageSearchRemaining = if (endpoint == WorkerEndpointKind.IMAGE_SEARCH && remainingQuota != null) {
                remainingQuota
            } else {
                current.imageSearchRemaining
            },
            imageGenerationRemaining = if (endpoint == WorkerEndpointKind.IMAGE_GENERATION && remainingQuota != null) {
                remainingQuota
            } else {
                current.imageGenerationRemaining
            },
            lastUpdatedAtMs = System.currentTimeMillis(),
            lastRateLimitEndpoint = if (isRateLimited) endpoint else current.lastRateLimitEndpoint,
            retryAfterSeconds = if (isRateLimited) retryAfterSeconds else null,
            lastErrorMessage = errorMessage
        )
    }

    private fun parseErrorFields(body: String): Triple<String, String?, String?> {
        return try {
            val obj = JSONObject(body)
            Triple(
                obj.optString("error").trim(),
                obj.optString("status").trim().takeIf { it.isNotBlank() },
                obj.optString("message").trim().takeIf { it.isNotBlank() }
            )
        } catch (_: Exception) {
            Triple("", null, null)
        }
    }

    suspend fun checkHealth(
        config: WorkerProxyConfig = WorkerProxyConfig.fromBuildConfig()
    ): WorkerHealthOutcome = withContext(Dispatchers.IO) {
        if (!config.isConfigured) {
            return@withContext WorkerHealthOutcome.Unconfigured(
                "Cloudflare Worker URL is not configured (standalone public search mode active)."
            )
        }
        val base = WorkerProxyConfig.normalizeBaseUrl(config.baseUrl)
        val client = buildClient(config)
        val req = Request.Builder()
            .url("$base/health")
            .get()
            .header("Accept", "application/json")
            .header("User-Agent", "AlphaAI-Android/1.0")
            .build()
        try {
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext WorkerHealthOutcome.Unreachable("Worker health check HTTP ${resp.code}.")
                }
                val json = JSONObject(raw)
                val status = json.optString("status")
                if (status != "ok") {
                    return@withContext WorkerHealthOutcome.Unreachable("Worker returned status '$status'.")
                }
                WorkerHealthOutcome.Healthy(
                    service = json.optString("service", "alpha-ai-worker"),
                    message = json.optString("message", "Cloudflare Worker healthy")
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            WorkerHealthOutcome.Unreachable(e.localizedMessage ?: "Worker health check failed.")
        }
    }

    suspend fun search(
        query: String,
        maxResults: Int = 5,
        config: WorkerProxyConfig = WorkerProxyConfig.fromBuildConfig(),
        tokenProvider: WorkerAuthTokenProvider
    ): WorkerSearchResponse {
        if (!config.isConfigured) {
            return WorkerSearchResponse.Unconfigured("Cloudflare Worker proxy URL is not configured.")
        }
        val cleanQuery = sanitizeProxyText(query, MAX_SEARCH_QUERY_LEN)
        if (cleanQuery.isBlank()) {
            return WorkerSearchResponse.Failed("Search query cannot be blank.")
        }
        val safeMax = maxResults.coerceIn(1, 10)
        val payload = JSONObject().apply {
            put("query", cleanQuery)
            put("maxResults", safeMax)
        }.toString()

        val base = WorkerProxyConfig.normalizeBaseUrl(config.baseUrl)
        when (
            val exec = executeAuthenticatedPost(
                "$base/v1/proxy/search",
                payload,
                config,
                tokenProvider,
                preferLimitedUseAppCheck = false,
                requireLimitedUseAppCheck = false
            )
        ) {
            is ExecuteHttpResult.AuthUnavailable -> {
                return WorkerSearchResponse.AuthRequired(exec.reason)
            }
            is ExecuteHttpResult.AppCheckUnavailable -> {
                return WorkerSearchResponse.AppCheckFailed(exec.reason, isReplayDetected = false)
            }
            is ExecuteHttpResult.NetworkError -> {
                return WorkerSearchResponse.Failed(exec.reason, isRetryableFallbackFailure = true)
            }
            is ExecuteHttpResult.Response -> {
                val raw = exec.raw
                recordQuotaState(WorkerEndpointKind.SEARCH, raw.remainingQuota)
                if (raw.statusCode in 200..299) {
                    return parseSearchSuccess(raw, config.allowLoopbackForTesting)
                }
                val (errorCode, statusField, message) = parseErrorFields(raw.body)
                val replayDetected = errorCode == "app_check_replay_detected" || errorCode == "replay_detected"
                return when (raw.statusCode) {
                    401 -> WorkerSearchResponse.AuthRequired(
                        message ?: "Session expired or invalid. Please sign in with Google again."
                    )
                    403 -> WorkerSearchResponse.AppCheckFailed(
                        reason = when {
                            replayDetected -> "Replay check rejected duplicate security token."
                            errorCode == "app_check_limited_use_required" -> "Limited-use Firebase App Check token required."
                            errorCode == "origin_not_allowed" -> "Worker rejected request origin policy."
                            else -> "Firebase App Check verification failed ($errorCode)."
                        },
                        isReplayDetected = replayDetected
                    )
                    429 -> {
                        val retryNote = raw.retryAfterSeconds?.let { " Retry after ${it}s." }.orEmpty()
                        val msg = "Daily or burst web search quota reached.$retryNote"
                        recordQuotaState(WorkerEndpointKind.SEARCH, raw.remainingQuota ?: 0, raw.retryAfterSeconds, msg, isRateLimited = true)
                        WorkerSearchResponse.QuotaExceeded(msg, raw.retryAfterSeconds, raw.remainingQuota)
                    }
                    501 -> WorkerSearchResponse.Unconfigured(
                        reason = message ?: "Search providers are not configured on the Cloudflare Worker.",
                        disabledByServer = statusField == "disabled"
                    )
                    else -> WorkerSearchResponse.Failed(
                        reason = message ?: "Cloud search proxy returned HTTP ${raw.statusCode}${if (errorCode.isNotBlank()) " ($errorCode)" else ""}.",
                        httpStatus = raw.statusCode,
                        retryAfterSeconds = raw.retryAfterSeconds,
                        isRetryableFallbackFailure = raw.statusCode >= 500 || raw.statusCode == 408
                    )
                }
            }
        }
    }

    private fun parseSearchSuccess(raw: RawHttpOutcome, allowLoopbackForTesting: Boolean): WorkerSearchResponse {
        return try {
            val root = JSONObject(raw.body)
            val providerRaw = root.optString("provider", "exa").trim().lowercase()
            val fallbackUsed = root.optBoolean("fallbackUsed", false)
            val providerLabel = when {
                providerRaw == "tavily" || fallbackUsed -> "Tavily (Alpha Worker)"
                providerRaw == "exa" -> "Exa (Alpha Worker)"
                else -> "Alpha Worker Search"
            }
            val arr = root.optJSONArray("results")
            val parsed = mutableListOf<SearchResult>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val title = item.optString("title").trim()
                    val link = sanitizeHttpUrl(item.optString("url"), allowLoopbackForTesting) ?: continue
                    val snippet = item.optString("snippet").trim()
                    val pub = item.optString("publishedDate").trim().takeIf { it.isNotBlank() }
                    if (title.isNotBlank()) {
                        parsed.add(
                            SearchResult(
                                title = title,
                                snippet = snippet.ifBlank { title },
                                link = link,
                                source = providerLabel,
                                publishedDate = pub
                            )
                        )
                    }
                }
            }
            WorkerSearchResponse.Success(
                results = parsed,
                provider = providerLabel,
                fallbackUsed = fallbackUsed,
                remainingQuota = raw.remainingQuota
            )
        } catch (e: Exception) {
            WorkerSearchResponse.Failed(
                reason = "Malformed search proxy response: ${e.localizedMessage ?: "parse error"}",
                httpStatus = raw.statusCode,
                isRetryableFallbackFailure = true
            )
        }
    }

    suspend fun searchImages(
        query: String,
        maxResults: Int = 4,
        config: WorkerProxyConfig = WorkerProxyConfig.fromBuildConfig(),
        tokenProvider: WorkerAuthTokenProvider
    ): WorkerImageSearchResponse {
        if (!config.isConfigured) {
            return WorkerImageSearchResponse.Unconfigured("Cloudflare Worker proxy URL is not configured.")
        }
        val cleanQuery = sanitizeProxyText(query, MAX_SEARCH_QUERY_LEN)
        if (cleanQuery.isBlank()) {
            return WorkerImageSearchResponse.Failed("Image search query cannot be blank.")
        }
        val safeMax = maxResults.coerceIn(1, 10)
        val payload = JSONObject().apply {
            put("query", cleanQuery)
            put("maxResults", safeMax)
        }.toString()

        val base = WorkerProxyConfig.normalizeBaseUrl(config.baseUrl)
        when (
            val exec = executeAuthenticatedPost(
                "$base/v1/proxy/image-search",
                payload,
                config,
                tokenProvider,
                preferLimitedUseAppCheck = true,
                requireLimitedUseAppCheck = true
            )
        ) {
            is ExecuteHttpResult.AuthUnavailable -> {
                return WorkerImageSearchResponse.AuthRequired(exec.reason)
            }
            is ExecuteHttpResult.AppCheckUnavailable -> {
                return WorkerImageSearchResponse.AppCheckFailed(exec.reason, isReplayDetected = false)
            }
            is ExecuteHttpResult.NetworkError -> {
                return WorkerImageSearchResponse.Failed(exec.reason)
            }
            is ExecuteHttpResult.Response -> {
                val raw = exec.raw
                recordQuotaState(WorkerEndpointKind.IMAGE_SEARCH, raw.remainingQuota)
                if (raw.statusCode in 200..299) {
                    return parseImageSearchSuccess(raw, config.allowLoopbackForTesting)
                }
                val (errorCode, _, message) = parseErrorFields(raw.body)
                val replayDetected = errorCode == "app_check_replay_detected" || errorCode == "replay_detected"
                return when (raw.statusCode) {
                    401 -> WorkerImageSearchResponse.AuthRequired(
                        message ?: "Session expired or invalid. Please sign in with Google again."
                    )
                    403 -> WorkerImageSearchResponse.AppCheckFailed(
                        reason = when {
                            replayDetected -> "Single-use App Check token was already consumed."
                            errorCode == "app_check_limited_use_required" -> "Limited-use Firebase App Check token required for image search."
                            else -> "Firebase App Check verification failed ($errorCode)."
                        },
                        isReplayDetected = replayDetected
                    )
                    429 -> {
                        val retryNote = raw.retryAfterSeconds?.let { " Retry after ${it}s." }.orEmpty()
                        val msg = "Daily or burst photo search quota reached.$retryNote"
                        recordQuotaState(WorkerEndpointKind.IMAGE_SEARCH, raw.remainingQuota ?: 0, raw.retryAfterSeconds, msg, isRateLimited = true)
                        WorkerImageSearchResponse.QuotaExceeded(msg, raw.retryAfterSeconds, raw.remainingQuota)
                    }
                    501 -> WorkerImageSearchResponse.Unconfigured(
                        message ?: "Image search provider is not configured on the Cloudflare Worker."
                    )
                    else -> WorkerImageSearchResponse.Failed(
                        reason = message ?: "Cloud photo search returned HTTP ${raw.statusCode}${if (errorCode.isNotBlank()) " ($errorCode)" else ""}.",
                        httpStatus = raw.statusCode,
                        retryAfterSeconds = raw.retryAfterSeconds
                    )
                }
            }
        }
    }

    private fun parseImageSearchSuccess(raw: RawHttpOutcome, allowLoopbackForTesting: Boolean): WorkerImageSearchResponse {
        return try {
            val root = JSONObject(raw.body)
            val arr = root.optJSONArray("results")
            val photos = mutableListOf<RealPhotoSearchResult>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val title = item.optString("title").trim().ifBlank { "Wikimedia Photograph" }
                    val imageUrl = sanitizeHttpUrl(item.optString("imageUrl"), allowLoopbackForTesting) ?: continue
                    val pageUrl = sanitizeHttpUrl(item.optString("pageUrl"), allowLoopbackForTesting) ?: imageUrl
                    val attribution = item.optJSONObject("attribution")
                    val author = attribution?.optString("author")?.trim()?.takeIf { it.isNotBlank() }
                        ?: attribution?.optString("credit")?.trim()?.takeIf { it.isNotBlank() }
                        ?: "Wikimedia Commons Contributor"
                    val license = attribution?.optString("licenseShortName")?.trim()?.takeIf { it.isNotBlank() }
                        ?: "Open License"
                    photos.add(
                        RealPhotoSearchResult(
                            title = title.take(90),
                            imageUrl = imageUrl,
                            thumbnailUrl = imageUrl,
                            pageUrl = pageUrl,
                            artist = author.take(80),
                            license = license.take(50),
                            source = "Wikimedia Commons (Alpha Worker)"
                        )
                    )
                }
            }
            WorkerImageSearchResponse.Success(
                photos = photos,
                provider = "Wikimedia Commons (Alpha Worker)",
                remainingQuota = raw.remainingQuota
            )
        } catch (e: Exception) {
            WorkerImageSearchResponse.Failed(
                reason = "Malformed image search response: ${e.localizedMessage ?: "parse error"}",
                httpStatus = raw.statusCode
            )
        }
    }

    /**
     * Authenticated client adapter for `POST /v1/proxy/image` (Workers AI FLUX image generation proxy).
     * Strictly requires a fresh limited-use App Check token (`requireLimitedUseAppCheck = true`)
     * and never bypasses Worker security controls or stores provider credentials on Android.
     */
    suspend fun requestImageGeneration(
        prompt: String,
        aspectRatio: String? = "1:1",
        config: WorkerProxyConfig = WorkerProxyConfig.fromBuildConfig(),
        tokenProvider: WorkerAuthTokenProvider
    ): WorkerImageGenerationResponse {
        if (!config.isConfigured) {
            return WorkerImageGenerationResponse.Unconfigured(
                "Cloudflare Worker image proxy URL is not configured."
            )
        }
        val cleanPrompt = sanitizeProxyText(prompt, MAX_IMAGE_PROMPT_LEN)
        if (cleanPrompt.isBlank()) {
            return WorkerImageGenerationResponse.Failed("Image generation prompt cannot be blank.")
        }
        val cleanAspect = aspectRatio?.trim()?.takeIf { it in ALLOWED_IMAGE_ASPECT_RATIOS }
        val payload = JSONObject().apply {
            put("prompt", cleanPrompt)
            if (cleanAspect != null) put("aspectRatio", cleanAspect)
        }.toString()

        val base = WorkerProxyConfig.normalizeBaseUrl(config.baseUrl)
        when (
            val exec = executeAuthenticatedPost(
                "$base/v1/proxy/image",
                payload,
                config,
                tokenProvider,
                preferLimitedUseAppCheck = true,
                requireLimitedUseAppCheck = true
            )
        ) {
            is ExecuteHttpResult.AuthUnavailable -> {
                return WorkerImageGenerationResponse.AuthRequired(exec.reason)
            }
            is ExecuteHttpResult.AppCheckUnavailable -> {
                return WorkerImageGenerationResponse.AppCheckFailed(exec.reason, isReplayDetected = false)
            }
            is ExecuteHttpResult.NetworkError -> {
                return WorkerImageGenerationResponse.Failed(exec.reason)
            }
            is ExecuteHttpResult.Response -> {
                val raw = exec.raw
                recordQuotaState(WorkerEndpointKind.IMAGE_GENERATION, raw.remainingQuota)
                if (raw.statusCode in 200..299) {
                    return try {
                        val root = JSONObject(raw.body)
                        val imageUrl = sanitizeHttpUrl(root.optString("imageUrl"), config.allowLoopbackForTesting)
                        val imageBase64 = root.optString("imageBase64").trim().takeIf { it.isNotBlank() }
                        val mimeType = root.optString("mimeType").trim().takeIf { it.isNotBlank() }
                        val model = root.optString("model", "flux").trim().ifBlank { "flux" }
                        if (imageUrl == null && imageBase64 == null) {
                            WorkerImageGenerationResponse.Failed("Image proxy succeeded without returning image output.")
                        } else {
                            WorkerImageGenerationResponse.Success(
                                imageUrl = imageUrl,
                                imageBase64 = imageBase64,
                                model = model,
                                remainingQuota = raw.remainingQuota,
                                mimeType = mimeType
                            )
                        }
                    } catch (e: Exception) {
                        WorkerImageGenerationResponse.Failed(
                            "Malformed image generation response: ${e.localizedMessage ?: "parse error"}",
                            httpStatus = raw.statusCode
                        )
                    }
                }
                val (errorCode, statusField, message) = parseErrorFields(raw.body)
                val replayDetected = errorCode == "app_check_replay_detected" || errorCode == "replay_detected"
                return when (raw.statusCode) {
                    501 -> {
                        val cleanMsg = message
                            ?: "Cloudflare Worker image generation is unavailable (HTTP 501)."
                        if (statusField == "disabled") {
                            WorkerImageGenerationResponse.Disabled(cleanMsg)
                        } else {
                            WorkerImageGenerationResponse.Unconfigured(cleanMsg)
                        }
                    }
                    401 -> WorkerImageGenerationResponse.AuthRequired(
                        message ?: "Session expired or invalid. Please sign in with Google again."
                    )
                    403 -> WorkerImageGenerationResponse.AppCheckFailed(
                        reason = when {
                            replayDetected -> "Single-use App Check token was already consumed."
                            errorCode == "app_check_limited_use_required" -> "Limited-use Firebase App Check token required for image generation."
                            else -> "Firebase App Check verification failed ($errorCode)."
                        },
                        isReplayDetected = replayDetected
                    )
                    429 -> {
                        val retryNote = raw.retryAfterSeconds?.let { " Retry after ${it}s." }.orEmpty()
                        val msg = "Daily or burst image generation quota reached.$retryNote"
                        recordQuotaState(WorkerEndpointKind.IMAGE_GENERATION, raw.remainingQuota ?: 0, raw.retryAfterSeconds, msg, isRateLimited = true)
                        WorkerImageGenerationResponse.QuotaExceeded(msg, raw.retryAfterSeconds, raw.remainingQuota)
                    }
                    else -> WorkerImageGenerationResponse.Failed(
                        reason = message ?: "Cloud image proxy returned HTTP ${raw.statusCode}${if (errorCode.isNotBlank()) " ($errorCode)" else ""}.",
                        httpStatus = raw.statusCode,
                        retryAfterSeconds = raw.retryAfterSeconds
                    )
                }
            }
        }
    }
}
