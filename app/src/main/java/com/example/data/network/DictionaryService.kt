package com.example.data.network

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.example.model.SupportedLanguages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

data class DictionaryEndpointConfig(
    val freeDictionaryBaseUrl: String = "https://api.dictionaryapi.dev/api/v2/entries/en",
    val connectTimeoutMs: Int = 7000,
    val readTimeoutMs: Int = 9000,
    val cacheTtlMs: Long = 24L * 60L * 60L * 1000L, // 24 hours
    val maxCacheEntries: Int = 60
)

data class DictionaryDefinitionItem(
    val definition: String,
    val example: String? = null,
    val synonyms: List<String> = emptyList()
)

data class DictionaryMeaningGroup(
    val partOfSpeech: String,
    val definitions: List<DictionaryDefinitionItem>
)

data class DictionaryEntry(
    val word: String,
    val phonetic: String?,
    val audioUrl: String?,
    val meanings: List<DictionaryMeaningGroup>,
    val fetchedAtMillis: Long,
    val providerLabel: String = "Free Dictionary API (dictionaryapi.dev)",
    val isCached: Boolean = false
)

sealed interface DictionaryOutcome {
    val status: ExternalApiStatus

    data class Success(
        val entry: DictionaryEntry,
        override val status: ExternalApiStatus = ExternalApiStatus.SUCCESS
    ) : DictionaryOutcome

    data class Cached(
        val entry: DictionaryEntry,
        val cachedAtMillis: Long,
        val reason: String,
        override val status: ExternalApiStatus = ExternalApiStatus.CACHED
    ) : DictionaryOutcome

    data class Unconfigured(
        val reason: String,
        override val status: ExternalApiStatus = ExternalApiStatus.UNCONFIGURED
    ) : DictionaryOutcome

    data class QuotaExceeded(
        val reason: String,
        override val status: ExternalApiStatus = ExternalApiStatus.QUOTA_EXCEEDED
    ) : DictionaryOutcome

    data class Failed(
        val reason: String,
        override val status: ExternalApiStatus = ExternalApiStatus.FAILED
    ) : DictionaryOutcome
}

data class ParsedDictionaryQuery(
    val word: String?,
    val requiresGeminiFallback: Boolean,
    val fallbackReason: String? = null
)

/**
 * Free keyless English dictionary service backed by Free Dictionary API (`api.dictionaryapi.dev`).
 * Provides English definitions, phonetics, audio URLs, and usage examples, while keeping Gemini
 * as fallback for Urdu, Pashto, and contextual or multi-word explanations.
 */
object DictionaryService {
    private const val TAG = "DictionaryService"
    private const val PREFS_NAME = "alpha_dictionary_cache_v1"
    private const val PREFS_KEY_ENTRIES = "entries"
    private const val DEFAULT_CACHE_TTL_MS = 24L * 60L * 60L * 1000L

    private val cache = ConcurrentHashMap<String, DictionaryEntry>()
    @Volatile
    private var persistentPrefs: SharedPreferences? = null

    private val DICTIONARY_TRIGGERS = listOf(
        "dictionary", "define ", "definition of", "meaning of", "meanings of",
        "what does ", "pronunciation of", "phonetic", "synonym of", "synonyms of",
        "matlab", "lughat", "لغت", "معنی", "مطلب", "پښتو معنی"
    )

    private val URDU_OR_PASHTO_OR_CONTEXT_MARKERS = listOf(
        "in urdu", "urdu mein", "urdu me", "urdu meaning", "urdu", "اردو", "matlab", "lughat",
        "in pashto", "pashto mein", "pashto me", "pashto meaning", "pashto", "پښتو",
        "in context", "contextual", "difference between", "explain why", "nuance", "sentence", "idiom",
        "meaning of life"
    )

    fun initPersistentCache(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        persistentPrefs = prefs
        loadCacheFromPrefs(prefs)
    }

    fun clearCache() {
        cache.clear()
        persistentPrefs?.edit()?.remove(PREFS_KEY_ENTRIES)?.apply()
    }

    fun parseDictionaryQuery(prompt: String): ParsedDictionaryQuery? {
        val trimmed = prompt.trim()
        if (trimmed.isBlank()) return null
        val lower = trimmed.lowercase()

        if (!DICTIONARY_TRIGGERS.any { lower.contains(it) }) return null
        // Avoid hijacking quote/joke analytical questions ("meaning of this quote")
        if (lower.contains("this quote") || lower.contains("this joke") || lower.contains("this verse") || lower.contains("this code")) {
            return null
        }

        val langProfile = SupportedLanguages.detectLanguageProfile(trimmed)
        val nonEnglishLanguageRequested = langProfile.languageId in setOf("ur", "ur-roman", "ur-en", "ps") ||
            URDU_OR_PASHTO_OR_CONTEXT_MARKERS.any { lower.contains(it) }

        val word = extractEnglishWord(trimmed)
        if (nonEnglishLanguageRequested) {
            return ParsedDictionaryQuery(
                word = word,
                requiresGeminiFallback = true,
                fallbackReason = "Requested Urdu, Pashto, or contextual explanation — handled by Gemini."
            )
        }
        if (word == null) {
            return ParsedDictionaryQuery(
                word = null,
                requiresGeminiFallback = true,
                fallbackReason = "Multi-word or contextual definition — handled by Gemini."
            )
        }

        return ParsedDictionaryQuery(
            word = word,
            requiresGeminiFallback = false
        )
    }

    internal fun extractEnglishWord(prompt: String): String? {
        val patterns = listOf(
            Regex("^(?:define|definition\\s+of|meaning\\s+of|meanings\\s+of|dictionary|pronunciation\\s+of|synonyms?\\s+of)[:\\s]+['\"]?([a-zA-Z]{2,32})['\"]?[?.!\\s]*$", RegexOption.IGNORE_CASE),
            Regex("^what\\s+(?:is\\s+the\\s+(?:definition|meaning)\\s+of|does)\\s+['\"]?([a-zA-Z]{2,32})['\"]?(?:\\s+mean)?[?.!\\s]*$", RegexOption.IGNORE_CASE)
        )
        for (p in patterns) {
            p.find(prompt.trim())?.let { m ->
                val candidate = m.groupValues[1].trim().lowercase()
                if (candidate !in setOf("this", "that", "life", "love", "it", "quote", "joke", "code")) {
                    return candidate
                }
            }
        }
        return null
    }

    fun getCachedEntry(
        word: String,
        maxAgeMs: Long = DEFAULT_CACHE_TTL_MS,
        nowMillis: Long = System.currentTimeMillis()
    ): DictionaryOutcome.Cached? {
        val key = word.trim().lowercase()
        if (key.isBlank()) return null
        val entry = cache[key] ?: return null
        return if (nowMillis - entry.fetchedAtMillis <= maxAgeMs) {
            DictionaryOutcome.Cached(
                entry = entry.copy(isCached = true),
                cachedAtMillis = entry.fetchedAtMillis,
                reason = "Showing locally cached dictionary entry (Free Dictionary API unreachable)."
            )
        } else {
            cache.remove(key)
            persistCacheToPrefs()
            null
        }
    }

    suspend fun lookup(
        word: String,
        config: DictionaryEndpointConfig = DictionaryEndpointConfig(),
        nowMillis: Long = System.currentTimeMillis()
    ): DictionaryOutcome = withContext(Dispatchers.IO) {
        val cleanWord = word.trim().lowercase()
        if (cleanWord.isBlank()) {
            return@withContext DictionaryOutcome.Unconfigured("Please specify an English word to look up.")
        }
        if (config.freeDictionaryBaseUrl.isBlank()) {
            return@withContext DictionaryOutcome.Unconfigured("Free Dictionary API endpoint is not configured.")
        }

        try {
            val encoded = URLEncoder.encode(cleanWord, "UTF-8")
            val url = "${config.freeDictionaryBaseUrl.trimEnd('/')}/$encoded"
            val response = httpGet(url, config.connectTimeoutMs, config.readTimeoutMs)

            if (response.statusCode == 429) {
                return@withContext fallbackToCacheOrQuota(
                    wordKey = cleanWord,
                    nowMillis = nowMillis,
                    cacheTtlMs = config.cacheTtlMs,
                    quotaReason = "Free Dictionary API rate limit reached (HTTP 429)."
                )
            }
            if (response.statusCode == 404) {
                return@withContext DictionaryOutcome.Failed(
                    "No English dictionary entry found on Free Dictionary API for \"$cleanWord\"."
                )
            }
            if (response.statusCode !in 200..299) {
                return@withContext fallbackToCacheOrFailed(
                    wordKey = cleanWord,
                    nowMillis = nowMillis,
                    cacheTtlMs = config.cacheTtlMs,
                    errorReason = "Free Dictionary API returned HTTP ${response.statusCode}."
                )
            }

            val entry = parseFreeDictionaryResponse(response.body, cleanWord, nowMillis)
            saveCacheEntry(cleanWord, entry, config.maxCacheEntries)
            DictionaryOutcome.Success(entry)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Dictionary lookup failed for $cleanWord: ${e.message}")
            fallbackToCacheOrFailed(
                wordKey = cleanWord,
                nowMillis = nowMillis,
                cacheTtlMs = config.cacheTtlMs,
                errorReason = "Could not reach Free Dictionary API (${e.localizedMessage ?: "network unavailable"})."
            )
        }
    }

    private fun fallbackToCacheOrQuota(
        wordKey: String,
        nowMillis: Long,
        cacheTtlMs: Long,
        quotaReason: String
    ): DictionaryOutcome {
        val cached = cache[wordKey]
        return if (cached != null && nowMillis - cached.fetchedAtMillis <= cacheTtlMs) {
            DictionaryOutcome.Cached(
                entry = cached.copy(isCached = true),
                cachedAtMillis = cached.fetchedAtMillis,
                reason = "$quotaReason Showing locally cached definition."
            )
        } else {
            DictionaryOutcome.QuotaExceeded(quotaReason)
        }
    }

    private fun fallbackToCacheOrFailed(
        wordKey: String,
        nowMillis: Long,
        cacheTtlMs: Long,
        errorReason: String
    ): DictionaryOutcome {
        val cached = cache[wordKey]
        if (cached != null && nowMillis - cached.fetchedAtMillis <= cacheTtlMs) {
            return DictionaryOutcome.Cached(
                entry = cached.copy(isCached = true),
                cachedAtMillis = cached.fetchedAtMillis,
                reason = "$errorReason Showing locally cached definition."
            )
        }
        if (cached != null) {
            cache.remove(wordKey)
            persistCacheToPrefs()
        }
        return DictionaryOutcome.Failed(errorReason)
    }

    internal fun parseFreeDictionaryResponse(
        jsonStr: String,
        fallbackWord: String,
        nowMillis: Long = System.currentTimeMillis()
    ): DictionaryEntry {
        val arr = JSONArray(jsonStr)
        if (arr.length() == 0) {
            throw IllegalStateException("Free Dictionary API returned empty array.")
        }
        val first = arr.getJSONObject(0)
        val word = first.optString("word", fallbackWord).ifBlank { fallbackWord }

        var phonetic = first.optString("phonetic").trim().takeIf { it.isNotBlank() }
        var audioUrl: String? = null
        val phoneticsArr = first.optJSONArray("phonetics")
        if (phoneticsArr != null) {
            for (i in 0 until phoneticsArr.length()) {
                val p = phoneticsArr.optJSONObject(i) ?: continue
                if (phonetic == null) {
                    phonetic = p.optString("text").trim().takeIf { it.isNotBlank() }
                }
                if (audioUrl == null) {
                    audioUrl = p.optString("audio").trim().takeIf { it.startsWith("http") }
                }
            }
        }

        val meaningsArr = first.optJSONArray("meanings") ?: JSONArray()
        val meanings = mutableListOf<DictionaryMeaningGroup>()
        for (i in 0 until meaningsArr.length()) {
            val m = meaningsArr.optJSONObject(i) ?: continue
            val pos = m.optString("partOfSpeech", "word").ifBlank { "word" }
            val defsArr = m.optJSONArray("definitions") ?: continue
            val defs = mutableListOf<DictionaryDefinitionItem>()
            for (j in 0 until minOf(defsArr.length(), 3)) {
                val d = defsArr.optJSONObject(j) ?: continue
                val defText = d.optString("definition").trim()
                if (defText.isBlank()) continue
                val example = d.optString("example").trim().takeIf { it.isNotBlank() }
                val synsArr = d.optJSONArray("synonyms") ?: m.optJSONArray("synonyms")
                val syns = buildList {
                    if (synsArr != null) {
                        for (k in 0 until minOf(synsArr.length(), 4)) {
                            synsArr.optString(k).trim().takeIf { it.isNotBlank() }?.let { add(it) }
                        }
                    }
                }
                defs.add(DictionaryDefinitionItem(defText, example, syns))
            }
            if (defs.isNotEmpty()) {
                meanings.add(DictionaryMeaningGroup(pos, defs))
            }
        }
        if (meanings.isEmpty()) {
            throw IllegalStateException("No definitions present in dictionary payload.")
        }

        return DictionaryEntry(
            word = word,
            phonetic = phonetic,
            audioUrl = audioUrl,
            meanings = meanings,
            fetchedAtMillis = nowMillis,
            providerLabel = "Free Dictionary API (dictionaryapi.dev)",
            isCached = false
        )
    }

    fun formatReply(outcome: DictionaryOutcome): String {
        val entry = when (outcome) {
            is DictionaryOutcome.Success -> outcome.entry
            is DictionaryOutcome.Cached -> outcome.entry
            is DictionaryOutcome.Unconfigured -> return "### Dictionary (${outcome.status.label})\n${outcome.reason}"
            is DictionaryOutcome.QuotaExceeded -> return "### Dictionary (${outcome.status.label})\n${outcome.reason}"
            is DictionaryOutcome.Failed -> return "### Dictionary (${outcome.status.label})\n${outcome.reason}"
        }

        return buildString {
            append("### Dictionary — **${entry.word}**")
            if (!entry.phonetic.isNullOrBlank()) {
                append(" `${entry.phonetic}`")
            }
            append("\n")
            if (!entry.audioUrl.isNullOrBlank()) {
                append("- **Pronunciation Audio:** ${entry.audioUrl}\n")
            }
            append("\n")
            entry.meanings.forEach { group ->
                append("**${group.partOfSpeech.replaceFirstChar { it.uppercase() }}**\n")
                group.definitions.forEachIndexed { idx, def ->
                    append("${idx + 1}. ${def.definition}\n")
                    if (!def.example.isNullOrBlank()) {
                        append("   _Example:_ \"${def.example}\"\n")
                    }
                    if (def.synonyms.isNotEmpty()) {
                        append("   _Synonyms:_ ${def.synonyms.joinToString(", ")}\n")
                    }
                }
                append("\n")
            }
            append("**Status:** ${outcome.status.label} • **Source:** ${entry.providerLabel}")
            if (outcome is DictionaryOutcome.Cached) {
                append("\n_${outcome.reason}_")
            }
        }
    }

    private fun saveCacheEntry(key: String, entry: DictionaryEntry, maxEntries: Int) {
        if (cache.size >= maxEntries && !cache.containsKey(key)) {
            val oldest = cache.entries.minByOrNull { it.value.fetchedAtMillis }?.key
            if (oldest != null) cache.remove(oldest)
        }
        cache[key] = entry
        persistCacheToPrefs()
    }

    private fun persistCacheToPrefs() {
        val prefs = persistentPrefs ?: return
        try {
            val root = JSONObject()
            for ((k, e) in cache) {
                val mArr = JSONArray()
                e.meanings.forEach { m ->
                    val dArr = JSONArray()
                    m.definitions.forEach { d ->
                        val sArr = JSONArray()
                        d.synonyms.forEach { sArr.put(it) }
                        dArr.put(
                            JSONObject().apply {
                                put("definition", d.definition)
                                if (!d.example.isNullOrBlank()) put("example", d.example)
                                put("synonyms", sArr)
                            }
                        )
                    }
                    mArr.put(
                        JSONObject().apply {
                            put("partOfSpeech", m.partOfSpeech)
                            put("definitions", dArr)
                        }
                    )
                }
                root.put(
                    k,
                    JSONObject().apply {
                        put("word", e.word)
                        if (!e.phonetic.isNullOrBlank()) put("phonetic", e.phonetic)
                        if (!e.audioUrl.isNullOrBlank()) put("audioUrl", e.audioUrl)
                        put("meanings", mArr)
                        put("fetchedAtMillis", e.fetchedAtMillis)
                        put("providerLabel", e.providerLabel)
                    }
                )
            }
            prefs.edit().putString(PREFS_KEY_ENTRIES, root.toString()).apply()
        } catch (ex: Exception) {
            Log.w(TAG, "Failed to persist dictionary cache: ${ex.message}")
        }
    }

    private fun loadCacheFromPrefs(prefs: SharedPreferences) {
        val raw = prefs.getString(PREFS_KEY_ENTRIES, null) ?: return
        try {
            val root = JSONObject(raw)
            val keys = root.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val o = root.optJSONObject(k) ?: continue
                val mArr = o.optJSONArray("meanings") ?: continue
                val meanings = mutableListOf<DictionaryMeaningGroup>()
                for (i in 0 until mArr.length()) {
                    val mo = mArr.optJSONObject(i) ?: continue
                    val dArr = mo.optJSONArray("definitions") ?: continue
                    val defs = mutableListOf<DictionaryDefinitionItem>()
                    for (j in 0 until dArr.length()) {
                        val dobj = dArr.optJSONObject(j) ?: continue
                        val sArr = dobj.optJSONArray("synonyms")
                        val syns = buildList {
                            if (sArr != null) {
                                for (s in 0 until sArr.length()) {
                                    sArr.optString(s).takeIf { it.isNotBlank() }?.let { add(it) }
                                }
                            }
                        }
                        defs.add(
                            DictionaryDefinitionItem(
                                definition = dobj.optString("definition"),
                                example = dobj.optString("example").takeIf { it.isNotBlank() },
                                synonyms = syns
                            )
                        )
                    }
                    if (defs.isNotEmpty()) {
                        meanings.add(DictionaryMeaningGroup(mo.optString("partOfSpeech", "word"), defs))
                    }
                }
                if (meanings.isNotEmpty()) {
                    cache[k] = DictionaryEntry(
                        word = o.optString("word", k),
                        phonetic = o.optString("phonetic").takeIf { it.isNotBlank() },
                        audioUrl = o.optString("audioUrl").takeIf { it.isNotBlank() },
                        meanings = meanings,
                        fetchedAtMillis = o.optLong("fetchedAtMillis", 0L),
                        providerLabel = o.optString("providerLabel", "Free Dictionary API (dictionaryapi.dev)"),
                        isCached = true
                    )
                }
            }
        } catch (ex: Exception) {
            Log.w(TAG, "Failed to load dictionary cache: ${ex.message}")
        }
    }

    private data class HttpResponseData(val statusCode: Int, val body: String)

    private fun httpGet(urlString: String, connectTimeoutMs: Int, readTimeoutMs: Int): HttpResponseData {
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
            HttpResponseData(code, body)
        } finally {
            conn.disconnect()
        }
    }
}
