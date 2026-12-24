package com.example.data.network

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

private const val POLLINATIONS_TAG = "PollinationsImage"

data class PollinationsImageConfig(
    val baseEndpoint: String = PollinationsImageService.DEFAULT_BASE_ENDPOINT,
    val connectTimeoutMs: Int = 12_000,
    val readTimeoutMs: Int = 35_000,
    val callTimeoutMs: Int = 45_000,
    val allowLoopbackForTesting: Boolean = false
)

data class PollinationsImageData(
    val bytes: ByteArray,
    val mimeType: String,
    val extension: String,
    val requestUrl: String,
    val modelUsed: String? = null,
    val cacheStatus: String? = null
)

sealed interface PollinationsImageOutcome {
    data class Success(val image: PollinationsImageData) : PollinationsImageOutcome

    data class RateLimited(
        val reason: String,
        val retryAfterSeconds: Long? = null,
        val httpStatus: Int = 429
    ) : PollinationsImageOutcome

    data class PaymentOrCooldownRequired(
        val reason: String,
        val retryAfterSeconds: Long? = null,
        val httpStatus: Int = 402
    ) : PollinationsImageOutcome

    data class Failed(
        val reason: String,
        val httpStatus: Int? = null,
        val isTimeout: Boolean = false
    ) : PollinationsImageOutcome
}

/**
 * Optional, free, keyless Pollinations text-to-image adapter.
 *
 * Completely independent from Gemini, Firebase AI Logic, Llama, and the Cloudflare Worker proxy.
 * Uses no API keys and performs no paid billing or x402 payments.
 *
 * Base endpoint: `https://image.pollinations.ai/prompt/`
 * Note: Any supplied example path such as `/ek` is an example prompt, NOT part of the base URL.
 */
object PollinationsImageService {
    const val DEFAULT_BASE_ENDPOINT = "https://image.pollinations.ai/prompt/"
    const val PROVIDER_LABEL = "Pollinations (Free Public Endpoint)"
    const val MAX_PROMPT_CHARS = 600
    const val MAX_IMAGE_BYTES = 10 * 1024 * 1024 // 10 MB safety cap
    const val MIN_VALID_IMAGE_BYTES = 16
    const val DEFAULT_DIMENSION_PX = 512
    const val DATA_SAVING_DIMENSION_PX = 384

    fun encodePromptSegment(rawPrompt: String): String {
        val trimmed = rawPrompt.trim()
        return URLEncoder.encode(trimmed, "UTF-8")
            .replace("+", "%20")
            .replace("%7E", "~")
    }

    fun buildImageUrl(
        prompt: String,
        width: Int = DEFAULT_DIMENSION_PX,
        height: Int = DEFAULT_DIMENSION_PX,
        noLogo: Boolean = true,
        safe: Boolean = true,
        seed: Int? = null,
        baseEndpoint: String = DEFAULT_BASE_ENDPOINT,
        allowLoopbackForTesting: Boolean = false
    ): Result<String> {
        val trimmed = prompt.trim()
        if (trimmed.isBlank()) {
            return Result.failure(IllegalArgumentException("Image prompt cannot be empty."))
        }
        if (trimmed.length > MAX_PROMPT_CHARS) {
            return Result.failure(
                IllegalArgumentException("Image prompt is too long (${trimmed.length} chars; maximum is $MAX_PROMPT_CHARS).")
            )
        }
        val normalizedBase = baseEndpoint.trim().let { if (it.endsWith("/")) it else "$it/" }
        if (!isAllowedEndpointUrl(normalizedBase, allowLoopbackForTesting)) {
            return Result.failure(
                IllegalArgumentException("Refusing insecure or invalid Pollinations endpoint URL. HTTPS is required.")
            )
        }

        val clampedWidth = width.coerceIn(256, 1024)
        val clampedHeight = height.coerceIn(256, 1024)
        val encodedPrompt = encodePromptSegment(trimmed)

        val queryParams = buildList {
            add("width=$clampedWidth")
            add("height=$clampedHeight")
            if (noLogo) add("nologo=true")
            if (safe) add("safe=true")
            if (seed != null) add("seed=$seed")
        }.joinToString("&")

        return Result.success("$normalizedBase$encodedPrompt?$queryParams")
    }

    internal fun isAllowedEndpointUrl(url: String, allowLoopbackForTesting: Boolean): Boolean {
        return try {
            val uri = URI(url)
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

    fun detectImageFormat(bytes: ByteArray): Pair<String, String>? {
        if (bytes.size < MIN_VALID_IMAGE_BYTES) return null
        // JPEG: FF D8 FF
        if ((bytes[0].toInt() and 0xFF) == 0xFF &&
            (bytes[1].toInt() and 0xFF) == 0xD8 &&
            (bytes[2].toInt() and 0xFF) == 0xFF
        ) {
            return "image/jpeg" to "jpg"
        }
        // PNG: 89 50 4E 47 0D 0A 1A 0A
        if ((bytes[0].toInt() and 0xFF) == 0x89 &&
            (bytes[1].toInt() and 0xFF) == 0x50 &&
            (bytes[2].toInt() and 0xFF) == 0x4E &&
            (bytes[3].toInt() and 0xFF) == 0x47 &&
            (bytes[4].toInt() and 0xFF) == 0x0D &&
            (bytes[5].toInt() and 0xFF) == 0x0A &&
            (bytes[6].toInt() and 0xFF) == 0x1A &&
            (bytes[7].toInt() and 0xFF) == 0x0A
        ) {
            return "image/png" to "png"
        }
        // WebP: RIFF....WEBP
        if (bytes[0] == 'R'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() &&
            bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() &&
            bytes[11] == 'P'.code.toByte()
        ) {
            return "image/webp" to "webp"
        }
        return null
    }

    internal fun parseRetryAfterSeconds(headerValue: String?): Long? {
        val raw = headerValue?.trim().orEmpty()
        if (raw.isEmpty()) return null
        return raw.toLongOrNull()?.takeIf { it > 0L }
    }

    private fun buildClient(config: PollinationsImageConfig): OkHttpClient {
        return OkHttpClient.Builder()
            .connectTimeout(config.connectTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(config.readTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .callTimeout(config.callTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    suspend fun generateImage(
        prompt: String,
        dataSaving: Boolean = false,
        width: Int = if (dataSaving) DATA_SAVING_DIMENSION_PX else DEFAULT_DIMENSION_PX,
        height: Int = if (dataSaving) DATA_SAVING_DIMENSION_PX else DEFAULT_DIMENSION_PX,
        noLogo: Boolean = true,
        safe: Boolean = true,
        seed: Int? = null,
        config: PollinationsImageConfig = PollinationsImageConfig(),
        httpClient: OkHttpClient? = null
    ): PollinationsImageOutcome = withContext(Dispatchers.IO) {
        val urlResult = buildImageUrl(
            prompt = prompt,
            width = width,
            height = height,
            noLogo = noLogo,
            safe = safe,
            seed = seed,
            baseEndpoint = config.baseEndpoint,
            allowLoopbackForTesting = config.allowLoopbackForTesting
        )
        val requestUrl = urlResult.getOrElse { err ->
            return@withContext PollinationsImageOutcome.Failed(
                reason = err.message ?: "Invalid image generation prompt."
            )
        }

        val client = httpClient ?: buildClient(config)
        val request = Request.Builder()
            .url(requestUrl)
            .header("Accept", "image/jpeg, image/png, image/webp, image/*;q=0.8")
            .header("User-Agent", "AlphaAI-Android/1.0")
            .get()
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val finalUrl = response.request.url.toString()
                if (!isAllowedEndpointUrl(finalUrl, config.allowLoopbackForTesting)) {
                    return@withContext PollinationsImageOutcome.Failed(
                        reason = "Pollinations redirected to an insecure or invalid URL. Request was aborted."
                    )
                }

                val code = response.code
                val retryAfterSec = parseRetryAfterSeconds(response.header("Retry-After"))
                val contentType = response.header("Content-Type")?.lowercase().orEmpty()
                val modelUsed = response.header("x-model-used")?.trim()?.takeIf { it.isNotBlank() }
                val cacheStatus = response.header("x-cache")?.trim()?.takeIf { it.isNotBlank() }

                if (code == 429) {
                    val waitNote = retryAfterSec?.let { " Retry after ${it}s." } ?: " Please try again shortly."
                    return@withContext PollinationsImageOutcome.RateLimited(
                        reason = "Pollinations rate limit reached (HTTP 429).$waitNote No image was generated.",
                        retryAfterSeconds = retryAfterSec,
                        httpStatus = 429
                    )
                }

                if (code == 402) {
                    val detail = if (retryAfterSec != null) {
                        "Pollinations free anonymous quota is temporarily in cooldown (HTTP 402). Retry after ${retryAfterSec}s."
                    } else {
                        "Pollinations returned Payment Required (HTTP 402)."
                    }
                    return@withContext PollinationsImageOutcome.PaymentOrCooldownRequired(
                        reason = "$detail Alpha AI does not enable paid billing or x402 payments, so no image was generated.",
                        retryAfterSeconds = retryAfterSec,
                        httpStatus = 402
                    )
                }

                if (!response.isSuccessful) {
                    val msg = when (code) {
                        400, 414 -> "Pollinations rejected the prompt (HTTP $code). Try a shorter or simpler prompt."
                        401, 403 -> "Pollinations denied access to this request (HTTP $code)."
                        404 -> "Pollinations image endpoint returned Not Found (HTTP 404)."
                        in 500..599 -> "Pollinations image server is temporarily unavailable (HTTP $code)."
                        else -> "Pollinations request failed with HTTP $code."
                    }
                    return@withContext PollinationsImageOutcome.Failed(
                        reason = "$msg No image was generated.",
                        httpStatus = code
                    )
                }

                if (!contentType.startsWith("image/")) {
                    val shownType = contentType.ifBlank { "missing Content-Type" }
                    return@withContext PollinationsImageOutcome.Failed(
                        reason = "Pollinations returned non-image content ($shownType) instead of a valid image. No image was saved.",
                        httpStatus = code
                    )
                }

                val body = response.body ?: return@withContext PollinationsImageOutcome.Failed(
                    reason = "Pollinations returned an empty response body.",
                    httpStatus = code
                )

                val declaredLength = body.contentLength()
                if (declaredLength > MAX_IMAGE_BYTES) {
                    return@withContext PollinationsImageOutcome.Failed(
                        reason = "Pollinations image exceeded the 10 MB safety limit.",
                        httpStatus = code
                    )
                }

                val out = ByteArrayOutputStream()
                body.byteStream().use { input ->
                    val buffer = ByteArray(8192)
                    var totalRead = 0
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        totalRead += read
                        if (totalRead > MAX_IMAGE_BYTES) {
                            return@withContext PollinationsImageOutcome.Failed(
                                reason = "Pollinations image download exceeded the 10 MB safety limit.",
                                httpStatus = code
                            )
                        }
                        out.write(buffer, 0, read)
                    }
                }

                val bytes = out.toByteArray()
                val detected = detectImageFormat(bytes)
                if (detected == null) {
                    return@withContext PollinationsImageOutcome.Failed(
                        reason = "Pollinations returned invalid or corrupted image data (${bytes.size} bytes). No image was saved.",
                        httpStatus = code
                    )
                }

                val (mimeType, ext) = detected
                PollinationsImageOutcome.Success(
                    image = PollinationsImageData(
                        bytes = bytes,
                        mimeType = mimeType,
                        extension = ext,
                        requestUrl = requestUrl,
                        modelUsed = modelUsed,
                        cacheStatus = cacheStatus
                    )
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: SocketTimeoutException) {
            Log.w(POLLINATIONS_TAG, "Timeout contacting Pollinations", e)
            PollinationsImageOutcome.Failed(
                reason = "Pollinations request timed out before returning an image. Please try again.",
                isTimeout = true
            )
        } catch (e: InterruptedIOException) {
            Log.w(POLLINATIONS_TAG, "Interrupted/timeout contacting Pollinations", e)
            PollinationsImageOutcome.Failed(
                reason = "Pollinations request timed out before returning an image. Please try again.",
                isTimeout = true
            )
        } catch (e: UnknownHostException) {
            PollinationsImageOutcome.Failed(
                reason = "Could not reach image.pollinations.ai. Check your internet connection and try again."
            )
        } catch (e: IOException) {
            Log.w(POLLINATIONS_TAG, "Network error contacting Pollinations", e)
            PollinationsImageOutcome.Failed(
                reason = "Network error while contacting Pollinations: ${e.localizedMessage ?: "connection failed"}."
            )
        } catch (e: Exception) {
            Log.w(POLLINATIONS_TAG, "Unexpected error contacting Pollinations", e)
            PollinationsImageOutcome.Failed(
                reason = "Pollinations image generation failed: ${e.localizedMessage ?: "unexpected error"}."
            )
        }
    }
}
