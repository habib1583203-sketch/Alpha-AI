package com.example.data.network

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class TranslatorEndpointConfig(
    val myMemoryBaseUrl: String = "https://api.mymemory.translated.net/get",
    val connectTimeoutMs: Int = 8000,
    val readTimeoutMs: Int = 10000
)

data class TranslationResult(
    val originalText: String,
    val translatedText: String,
    val sourceLanguageCode: String,
    val targetLanguageCode: String,
    val detectedSourceLabel: String?,
    val providerLabel: String,
    val usageNote: String,
    val isRomanUrduNotice: Boolean = false
)

sealed interface OnlineTranslationOutcome {
    data class Success(val result: TranslationResult) : OnlineTranslationOutcome
    data class QuotaExceeded(val reason: String) : OnlineTranslationOutcome
    data class Failed(val reason: String) : OnlineTranslationOutcome
}

/**
 * Free keyless online translation backed by MyMemory Translation API.
 * Anonymous usage is rate-limited (~5,000 characters/day per IP by MyMemory).
 * We never claim unlimited free translations and return explicit errors on failure.
 */
object OnlineTranslatorService {
    private const val TAG = "OnlineTranslatorService"
    const val ANONYMOUS_USAGE_NOTE =
        "Provider: MyMemory Free API (anonymous daily cap ~5,000 chars/day — not unlimited)."

    private val LANGUAGE_CODE_MAP = mapOf(
        "auto" to "autodetect",
        "autodetect" to "autodetect",
        "english" to "en",
        "en" to "en",
        "urdu" to "ur",
        "ur" to "ur",
        "اردو" to "ur",
        "roman urdu" to "ur",
        "urdu roman" to "ur",
        "pashto" to "ps",
        "pushto" to "ps",
        "pakhto" to "ps",
        "ps" to "ps",
        "pes" to "ps",
        "pbt" to "ps",
        "pus" to "ps",
        "پښتو" to "ps",
        "arabic" to "ar",
        "ar" to "ar",
        "عربی" to "ar",
        "hindi" to "hi",
        "hi" to "hi",
        "persian" to "fa",
        "farsi" to "fa",
        "fa" to "fa",
        "punjabi" to "pa",
        "pa" to "pa",
        "turkish" to "tr",
        "tr" to "tr",
        "french" to "fr",
        "fr" to "fr",
        "german" to "de",
        "de" to "de",
        "spanish" to "es",
        "es" to "es",
        "portuguese" to "pt",
        "pt" to "pt",
        "italian" to "it",
        "it" to "it",
        "russian" to "ru",
        "ru" to "ru",
        "chinese" to "zh-CN",
        "zh" to "zh-CN",
        "japanese" to "ja",
        "ja" to "ja",
        "korean" to "ko",
        "ko" to "ko",
        "bengali" to "bn",
        "bn" to "bn",
        "indonesian" to "id",
        "id" to "id",
        "malay" to "ms",
        "ms" to "ms",
        "dutch" to "nl",
        "nl" to "nl",
        "polish" to "pl",
        "pl" to "pl",
        "thai" to "th",
        "th" to "th",
        "vietnamese" to "vi",
        "vi" to "vi"
    )

    private val DISPLAY_NAME_BY_CODE = mapOf(
        "en" to "English",
        "ur" to "Urdu",
        "ps" to "Pashto",
        "pes" to "Pashto (Southern / pes)",
        "pbt" to "Pashto (Southern / pbt)",
        "pus" to "Pashto",
        "ar" to "Arabic",
        "hi" to "Hindi",
        "fa" to "Persian",
        "pa" to "Punjabi",
        "tr" to "Turkish",
        "fr" to "French",
        "de" to "German",
        "es" to "Spanish",
        "pt" to "Portuguese",
        "it" to "Italian",
        "ru" to "Russian",
        "zh-CN" to "Chinese",
        "ja" to "Japanese",
        "ko" to "Korean",
        "bn" to "Bengali",
        "id" to "Indonesian",
        "ms" to "Malay",
        "nl" to "Dutch",
        "pl" to "Polish",
        "th" to "Thai",
        "vi" to "Vietnamese"
    )

    fun resolveLanguageCode(nameOrCode: String?): String? {
        if (nameOrCode.isNullOrBlank()) return null
        val cleaned = nameOrCode.trim().lowercase()
        return LANGUAGE_CODE_MAP[cleaned]
            ?: cleaned.takeIf { it.matches(Regex("^[a-z]{2}(-[a-z]{2})?$", RegexOption.IGNORE_CASE)) }
    }

    fun isRomanUrduRequested(label: String?): Boolean {
        val lower = label?.trim()?.lowercase().orEmpty()
        return lower == "roman urdu" || lower == "urdu roman" || lower == "ur-roman"
    }

    suspend fun translate(
        text: String,
        sourceLanguage: String? = null,
        targetLanguage: String,
        config: TranslatorEndpointConfig = TranslatorEndpointConfig()
    ): OnlineTranslationOutcome = withContext(Dispatchers.IO) {
        val cleaned = text.trim()
        if (cleaned.isBlank()) {
            return@withContext OnlineTranslationOutcome.Failed("Please provide text to translate.")
        }
        if (cleaned.length > 500) {
            return@withContext OnlineTranslationOutcome.Failed(
                "MyMemory free API accepts up to 500 characters per request. Please shorten the text or split it into smaller chunks."
            )
        }

        val targetCode = resolveLanguageCode(targetLanguage)
            ?: return@withContext OnlineTranslationOutcome.Failed("Target language \"$targetLanguage\" is not currently supported by the free online translator.")
        val sourceCode = if (sourceLanguage.isNullOrBlank()) {
            "autodetect"
        } else {
            resolveLanguageCode(sourceLanguage) ?: "autodetect"
        }
        val romanUrduNotice = isRomanUrduRequested(targetLanguage) || isRomanUrduRequested(sourceLanguage)

        try {
            val encodedText = URLEncoder.encode(cleaned, "UTF-8")
            val encodedPair = URLEncoder.encode("$sourceCode|$targetCode", "UTF-8")
            val urlStr = "${config.myMemoryBaseUrl.trimEnd('/')}?q=$encodedText&langpair=$encodedPair"

            val (statusCode, body) = httpGetWithStatus(urlStr, config.connectTimeoutMs, config.readTimeoutMs)
            if (statusCode == 429) {
                return@withContext OnlineTranslationOutcome.QuotaExceeded(
                    "MyMemory free translation daily limit reached (HTTP 429). Free tier is limited (~5,000 chars/day anonymous). Please try again later."
                )
            }
            if (statusCode !in 200..299) {
                return@withContext OnlineTranslationOutcome.Failed(
                    "Translation service returned HTTP $statusCode. No translation was fabricated."
                )
            }

            parseMyMemoryResponse(
                originalText = cleaned,
                jsonBody = body,
                requestedSourceCode = sourceCode,
                targetCode = targetCode,
                romanUrduNotice = romanUrduNotice
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Online translation failed: ${e.message}")
            OnlineTranslationOutcome.Failed(
                "Could not reach the free online translation service (${e.localizedMessage ?: "network unavailable"})."
            )
        }
    }

    internal fun parseMyMemoryResponse(
        originalText: String,
        jsonBody: String,
        requestedSourceCode: String,
        targetCode: String,
        romanUrduNotice: Boolean
    ): OnlineTranslationOutcome {
        val root = try {
            JSONObject(jsonBody)
        } catch (_: Exception) {
            return OnlineTranslationOutcome.Failed("Translation provider returned malformed JSON.")
        }

        val responseStatus = root.optInt("responseStatus", 200)
        val quotaFinished = root.optBoolean("quotaFinished", false)
        val responseDetails = root.optString("responseDetails").trim()

        if (quotaFinished || responseStatus == 429 || responseDetails.contains("MYMEMORY WARNING", ignoreCase = true) ||
            responseDetails.contains("QUOTA", ignoreCase = true)
        ) {
            return OnlineTranslationOutcome.QuotaExceeded(
                "MyMemory free daily translation quota has been exhausted. ${responseDetails.take(160)}".trim()
            )
        }

        if (responseStatus !in 200..299) {
            val detail = responseDetails.ifBlank { "Status $responseStatus" }
            return OnlineTranslationOutcome.Failed("Translation service error: $detail")
        }

        val dataObj = root.optJSONObject("responseData")
            ?: return OnlineTranslationOutcome.Failed("Translation response did not include translated content.")
        if (!dataObj.has("translatedText") || dataObj.isNull("translatedText")) {
            return OnlineTranslationOutcome.Failed("Translation provider returned no translation text.")
        }
        val translated = dataObj.optString("translatedText").trim()
        if (translated.isBlank() || translated.equals("null", ignoreCase = true)) {
            return OnlineTranslationOutcome.Failed("Translation provider returned no translation text.")
        }

        val rawDetected = if (dataObj.has("detectedLanguage") && !dataObj.isNull("detectedLanguage")) {
            dataObj.optString("detectedLanguage").trim().ifBlank { null }
        } else null
        var detectedCode = rawDetected?.lowercase()
        if (detectedCode == null && requestedSourceCode == "autodetect") {
            val matches = root.optJSONArray("matches")
            if (matches != null && matches.length() > 0) {
                val firstMatch = matches.optJSONObject(0)
                val src = if (firstMatch != null && firstMatch.has("source") && !firstMatch.isNull("source")) {
                    firstMatch.optString("source").trim().lowercase()
                } else null
                val baseSrc = src?.substringBefore("-")
                if (!baseSrc.isNullOrBlank() && baseSrc != "autodetect") {
                    detectedCode = baseSrc
                }
            }
        }
        val normalizedDetectedKey = detectedCode?.let { code ->
            if (DISPLAY_NAME_BY_CODE.containsKey(code)) code else code.substringBefore("-")
        }
        val resolvedSourceLabel = when {
            !normalizedDetectedKey.isNullOrBlank() ->
                DISPLAY_NAME_BY_CODE[normalizedDetectedKey] ?: normalizedDetectedKey
            requestedSourceCode != "autodetect" ->
                DISPLAY_NAME_BY_CODE[requestedSourceCode] ?: requestedSourceCode
            else -> null
        }

        return OnlineTranslationOutcome.Success(
            TranslationResult(
                originalText = originalText,
                translatedText = translated,
                sourceLanguageCode = detectedCode ?: requestedSourceCode,
                targetLanguageCode = targetCode,
                detectedSourceLabel = resolvedSourceLabel,
                providerLabel = "MyMemory Free Translation API",
                usageNote = ANONYMOUS_USAGE_NOTE,
                isRomanUrduNotice = romanUrduNotice
            )
        )
    }

    private fun httpGetWithStatus(
        urlString: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int
    ): Pair<Int, String> {
        val conn = URL(urlString).openConnection() as HttpURLConnection
        return try {
            conn.requestMethod = "GET"
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.setRequestProperty("User-Agent", "AlphaAI-Android/1.0")
            conn.setRequestProperty("Accept", "application/json")
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use(BufferedReader::readText).orEmpty()
            code to body
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Extracts text to translate from prompts like:
     * "translate 'hello world' to urdu" or "translate good morning into pashto".
     */
    fun extractPhraseToTranslate(prompt: String): String? {
        val quoted = Regex("[\"'“”]([^\"'“”]{1,450})[\"'“”]").find(prompt)?.groupValues?.getOrNull(1)?.trim()
        if (!quoted.isNullOrBlank()) return quoted

        val afterColon = prompt.substringAfter(":", missingDelimiterValue = "").trim()
        if (afterColon.isNotBlank() && afterColon.length <= 450 && prompt.contains(":")) {
            return afterColon
        }

        val cleaned = prompt
            .replace(Regex("^(?:please\\s+)?(?:translate|tarjuma\\s+karo|tarjama\\s+karo|ترجمہ\\s+کریں|ژباړه\\s+وکړئ)\\s*", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+(?:ko\\s+)?(?:(?:roman\\s+)?urdu|pashto|pushto|english|arabic|hindi|french|german|spanish|اردو|پښتو|انګلیسي|انگریزی)\\s+(?:mein|me|میں|ته|کې)\\s+(?:translate|tarjuma|tarjama|ترجمہ|وژباړه)(?:\\s+(?:karo|karen|کریں|وکړئ))?\\s*[.?!؟]?$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+په\\s+(?:پښتو|اردو|انګلیسي)\\s+(?:وژباړه|ژباړه\\s+وکړئ)\\s*[.?!؟]?$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+(?:from\\s+[a-zA-Z\\u0600-\\u06FF()]+\\s+)?(?:to|into|in|mein|me|ته)\\s+(?:roman\\s+urdu|[a-zA-Z\\u0600-\\u06FF()]+)\\s*[.?!؟]?$", RegexOption.IGNORE_CASE), "")
            .trim()
        return cleaned.takeIf { it.isNotBlank() && it.length <= 450 && !it.equals(prompt.trim(), ignoreCase = true) }
    }
}
