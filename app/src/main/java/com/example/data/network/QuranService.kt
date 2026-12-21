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
import java.util.concurrent.ConcurrentHashMap

data class QuranEndpointConfig(
    val alQuranBaseUrl: String = "https://api.alquran.cloud/v1",
    val arabicEdition: String = "quran-uthmani",
    val englishEdition: String = "en.sahih",
    val urduEdition: String = "ur.jalandhry",
    val audioEdition: String = "ar.alafasy",
    val connectTimeoutMs: Int = 8000,
    val readTimeoutMs: Int = 10000,
    val cacheTtlMs: Long = 7L * 24L * 60L * 60L * 1000L, // 7 days
    val maxCacheEntries: Int = 50
)

data class QuranAyahItem(
    val numberInSurah: Int,
    val arabicText: String,
    val englishTranslation: String?,
    val urduTranslation: String?,
    val audioUrl: String?,
    val audioSecondaryUrls: List<String> = emptyList()
)

data class QuranPassage(
    val referenceLabel: String,
    val surahNumber: Int,
    val surahNameArabic: String,
    val surahNameEnglish: String,
    val surahEnglishTranslation: String,
    val revelationType: String,
    val totalAyahsInSurah: Int,
    val isSingleAyah: Boolean,
    val ayahs: List<QuranAyahItem>,
    val audioEditionIdentifier: String,
    val fetchedAtMillis: Long,
    val providerLabel: String = "AlQuran Cloud Free API",
    val isCached: Boolean = false
)

sealed interface QuranOutcome {
    val status: ExternalApiStatus

    data class Success(
        val passage: QuranPassage,
        override val status: ExternalApiStatus = ExternalApiStatus.SUCCESS
    ) : QuranOutcome

    data class Cached(
        val passage: QuranPassage,
        val cachedAtMillis: Long,
        val reason: String,
        override val status: ExternalApiStatus = ExternalApiStatus.CACHED
    ) : QuranOutcome

    data class Unconfigured(
        val reason: String,
        override val status: ExternalApiStatus = ExternalApiStatus.UNCONFIGURED
    ) : QuranOutcome

    data class QuotaExceeded(
        val reason: String,
        override val status: ExternalApiStatus = ExternalApiStatus.QUOTA_EXCEEDED
    ) : QuranOutcome

    data class Failed(
        val reason: String,
        override val status: ExternalApiStatus = ExternalApiStatus.FAILED
    ) : QuranOutcome
}

data class ParsedQuranQuery(
    val surahNumber: Int,
    val ayahNumber: Int? = null,
    val limitAyahs: Int = 5,
    val preferUrdu: Boolean = false,
    val preferEnglish: Boolean = true,
    val includeAudioMetadata: Boolean = true
)

/**
 * Free keyless Quran retrieval service backed by AlQuran Cloud API (`api.alquran.cloud`).
 * Supports Surah & Ayah retrieval, Arabic script, English & Urdu translations, audio metadata,
 * and persistent offline caching.
 */
object QuranService {
    private const val TAG = "QuranService"
    private const val PREFS_NAME = "alpha_quran_cache_v1"
    private const val PREFS_KEY_ENTRIES = "entries"
    private const val DEFAULT_CACHE_TTL_MS = 7L * 24L * 60L * 60L * 1000L

    private val cache = ConcurrentHashMap<String, QuranPassage>()
    @Volatile
    private var persistentPrefs: SharedPreferences? = null

    private val POPULAR_SURAH_ALIASES = mapOf(
        "fatiha" to 1, "al-fatiha" to 1, "fatihah" to 1, "al fatiha" to 1, "فاتحہ" to 1, "فاتحه" to 1,
        "baqarah" to 2, "al-baqarah" to 2, "baqara" to 2, "بقرہ" to 2,
        "imran" to 3, "aal-e-imran" to 3, "ali imran" to 3,
        "nisa" to 4, "an-nisa" to 4,
        "maidah" to 5, "al-maidah" to 5,
        "kahf" to 18, "al-kahf" to 18, "کہف" to 18,
        "maryam" to 19,
        "taha" to 20,
        "yasin" to 36, "ya-sin" to 36, "yaseen" to 36, "یسین" to 36, "یاسین" to 36,
        "rahman" to 55, "ar-rahman" to 55, "رحمان" to 55,
        "waqiah" to 56, "al-waqiah" to 56,
        "mulk" to 67, "al-mulk" to 67, "ملک" to 67,
        "muzammil" to 73, "muzzammil" to 73,
        "naba" to 78, "an-naba" to 78,
        "duha" to 93, "ad-duhaa" to 93,
        "inshirah" to 94, "ash-sharh" to 94,
        "qadr" to 97, "al-qadr" to 97,
        "asr" to 103, "al-asr" to 103, "عصر" to 103,
        "kawthar" to 108, "kausar" to 108, "al-kawthar" to 108, "کوثر" to 108,
        "kafirun" to 109, "al-kafirun" to 109,
        "nasr" to 110, "an-nasr" to 110,
        "ikhlas" to 112, "al-ikhlas" to 112, "اخلاص" to 112,
        "falaq" to 113, "al-falaq" to 113, "فلق" to 113,
        "nas" to 114, "an-nas" to 114, "ناس" to 114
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

    fun parseQuranQuery(prompt: String): ParsedQuranQuery? {
        val trimmed = prompt.trim()
        if (trimmed.isBlank()) return null
        val lower = trimmed.lowercase()

        val hasQuranContext = lower.contains("quran") || lower.contains("surah") || lower.contains("sura ") ||
            lower.contains("ayah") || lower.contains("ayat") || lower.contains("verse") ||
            lower.contains("ayatul kursi") || lower.contains("ayat ul kursi") ||
            lower.contains("قرآن") || lower.contains("سورہ") || lower.contains("سورت") ||
            lower.contains("آیت") || lower.contains("آیة") || lower.contains("آية")

        if (!hasQuranContext) return null

        val preferUrdu = lower.contains("urdu") || lower.contains("اردو") ||
            SupportedLanguages.detectLanguageProfile(trimmed).languageId in setOf("ur", "ur-roman", "ur-en")

        // Special famous verse shortcut: Ayatul Kursi (2:255)
        if (lower.contains("ayatul kursi") || lower.contains("ayat ul kursi") || lower.contains("آیت الکرسی")) {
            return ParsedQuranQuery(surahNumber = 2, ayahNumber = 255, limitAyahs = 1, preferUrdu = preferUrdu)
        }

        // Pattern 1: Explicit surah:ayah reference e.g. "Quran 2:255" or "2:255"
        val colonRef = Regex("\\b(\\d{1,3})\\s*:\\s*(\\d{1,3})\\b").find(lower)
        if (colonRef != null) {
            val s = colonRef.groupValues[1].toIntOrNull()
            val a = colonRef.groupValues[2].toIntOrNull()
            if (s != null && a != null) {
                return ParsedQuranQuery(surahNumber = s, ayahNumber = a, limitAyahs = 1, preferUrdu = preferUrdu)
            }
        }

        // Pattern 2: "Surah <num> Ayah <num>" or "Surah <name> Ayah <num>"
        val ayahNumMatch = Regex("(?:ayah|ayat|verse|آیت)\\s*(?:number|no\\.?)?\\s*(\\d{1,3})", RegexOption.IGNORE_CASE).find(lower)
        val explicitAyah = ayahNumMatch?.groupValues?.get(1)?.toIntOrNull()

        val surahNumMatch = Regex("(?:surah|sura|سورہ|سورت)\\s*(?:number|no\\.?)?\\s*(\\d{1,3})", RegexOption.IGNORE_CASE).find(lower)
        val explicitSurahNum = surahNumMatch?.groupValues?.get(1)?.toIntOrNull()
        if (explicitSurahNum != null) {
            return ParsedQuranQuery(
                surahNumber = explicitSurahNum,
                ayahNumber = explicitAyah,
                limitAyahs = if (explicitAyah != null) 1 else 7,
                preferUrdu = preferUrdu
            )
        }

        // Pattern 3: Popular Surah name lookup
        for ((alias, num) in POPULAR_SURAH_ALIASES) {
            val boundary = Regex("(^|[\\s\\p{Punct}])${Regex.escape(alias)}($|[\\s\\p{Punct}])", RegexOption.IGNORE_CASE)
            if (boundary.containsMatchIn(lower)) {
                return ParsedQuranQuery(
                    surahNumber = num,
                    ayahNumber = explicitAyah,
                    limitAyahs = if (explicitAyah != null) 1 else 7,
                    preferUrdu = preferUrdu
                )
            }
        }

        return null
    }

    fun getCachedQuran(
        surahNumber: Int,
        ayahNumber: Int? = null,
        limitAyahs: Int = 7,
        maxAgeMs: Long = DEFAULT_CACHE_TTL_MS,
        nowMillis: Long = System.currentTimeMillis()
    ): QuranOutcome.Cached? {
        val key = buildCacheKey(surahNumber, ayahNumber, limitAyahs)
        val entry = cache[key] ?: return null
        return if (nowMillis - entry.fetchedAtMillis <= maxAgeMs) {
            QuranOutcome.Cached(
                passage = entry.copy(isCached = true),
                cachedAtMillis = entry.fetchedAtMillis,
                reason = "Showing locally cached Quran passage (AlQuran Cloud API unreachable)."
            )
        } else {
            cache.remove(key)
            persistCacheToPrefs()
            null
        }
    }

    suspend fun fetchPassage(
        surahNumber: Int,
        ayahNumber: Int? = null,
        limitAyahs: Int = 7,
        config: QuranEndpointConfig = QuranEndpointConfig(),
        nowMillis: Long = System.currentTimeMillis()
    ): QuranOutcome = withContext(Dispatchers.IO) {
        if (config.alQuranBaseUrl.isBlank()) {
            return@withContext QuranOutcome.Unconfigured("AlQuran Cloud base URL is not configured.")
        }
        if (surahNumber !in 1..114) {
            return@withContext QuranOutcome.Failed("Surah number must be between 1 and 114 (got $surahNumber).")
        }
        if (ayahNumber != null && ayahNumber <= 0) {
            return@withContext QuranOutcome.Failed("Ayah number must be 1 or greater.")
        }

        val safeLimit = limitAyahs.coerceIn(1, 20)
        val cacheKey = buildCacheKey(surahNumber, ayahNumber, safeLimit)
        val editions = listOf(
            config.arabicEdition,
            config.englishEdition,
            config.urduEdition,
            config.audioEdition
        ).filter { it.isNotBlank() }.distinct().joinToString(",")

        val base = config.alQuranBaseUrl.trimEnd('/')
        val url = if (ayahNumber != null) {
            "$base/ayah/$surahNumber:$ayahNumber/editions/$editions"
        } else {
            "$base/surah/$surahNumber/editions/$editions?offset=0&limit=$safeLimit"
        }

        try {
            val response = httpGet(url, config.connectTimeoutMs, config.readTimeoutMs)
            if (response.statusCode == 429) {
                return@withContext fallbackToCacheOrQuota(
                    cacheKey = cacheKey,
                    nowMillis = nowMillis,
                    cacheTtlMs = config.cacheTtlMs,
                    quotaReason = "AlQuran Cloud rate limit reached (HTTP 429). Please try again shortly."
                )
            }
            if (response.statusCode !in 200..299) {
                return@withContext fallbackToCacheOrFailed(
                    cacheKey = cacheKey,
                    nowMillis = nowMillis,
                    cacheTtlMs = config.cacheTtlMs,
                    errorReason = "AlQuran Cloud API returned HTTP ${response.statusCode}."
                )
            }

            val passage = if (ayahNumber != null) {
                parseAyahEditionsResponse(response.body, config, nowMillis)
            } else {
                parseSurahEditionsResponse(response.body, config, nowMillis)
            }
            saveCacheEntry(cacheKey, passage, config.maxCacheEntries)
            QuranOutcome.Success(passage)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "AlQuran Cloud fetch failed ($surahNumber:${ayahNumber ?: "all"}): ${e.message}")
            fallbackToCacheOrFailed(
                cacheKey = cacheKey,
                nowMillis = nowMillis,
                cacheTtlMs = config.cacheTtlMs,
                errorReason = "Could not reach AlQuran Cloud API (${e.localizedMessage ?: "network unavailable"})."
            )
        }
    }

    private fun fallbackToCacheOrQuota(
        cacheKey: String,
        nowMillis: Long,
        cacheTtlMs: Long,
        quotaReason: String
    ): QuranOutcome {
        val cached = cache[cacheKey]
        return if (cached != null && nowMillis - cached.fetchedAtMillis <= cacheTtlMs) {
            QuranOutcome.Cached(
                passage = cached.copy(isCached = true),
                cachedAtMillis = cached.fetchedAtMillis,
                reason = "$quotaReason Showing locally cached Quran passage."
            )
        } else {
            QuranOutcome.QuotaExceeded(quotaReason)
        }
    }

    private fun fallbackToCacheOrFailed(
        cacheKey: String,
        nowMillis: Long,
        cacheTtlMs: Long,
        errorReason: String
    ): QuranOutcome {
        val cached = cache[cacheKey]
        if (cached != null && nowMillis - cached.fetchedAtMillis <= cacheTtlMs) {
            return QuranOutcome.Cached(
                passage = cached.copy(isCached = true),
                cachedAtMillis = cached.fetchedAtMillis,
                reason = "$errorReason Showing locally cached Quran passage."
            )
        }
        if (cached != null) {
            cache.remove(cacheKey)
            persistCacheToPrefs()
        }
        return QuranOutcome.Failed(errorReason)
    }

    internal fun parseAyahEditionsResponse(
        jsonStr: String,
        config: QuranEndpointConfig = QuranEndpointConfig(),
        nowMillis: Long = System.currentTimeMillis()
    ): QuranPassage {
        val root = JSONObject(jsonStr)
        val code = root.optInt("code", 200)
        if (code != 200) {
            throw IllegalStateException(root.optString("data", "AlQuran Cloud error $code"))
        }
        val dataArr = root.getJSONArray("data")
        if (dataArr.length() == 0) {
            throw IllegalStateException("AlQuran Cloud returned empty editions array.")
        }

        val editionsById = mutableMapOf<String, JSONObject>()
        for (i in 0 until dataArr.length()) {
            val obj = dataArr.getJSONObject(i)
            val id = obj.optJSONObject("edition")?.optString("identifier").orEmpty()
            if (id.isNotBlank()) editionsById[id] = obj
        }

        val firstObj = dataArr.getJSONObject(0)
        val arabicObj = editionsById[config.arabicEdition] ?: firstObj
        val englishObj = editionsById[config.englishEdition]
        val urduObj = editionsById[config.urduEdition]
        val audioObj = editionsById[config.audioEdition]

        val surahObj = arabicObj.optJSONObject("surah") ?: firstObj.optJSONObject("surah") ?: JSONObject()
        val surahNum = surahObj.optInt("number", 1)
        val numberInSurah = arabicObj.optInt("numberInSurah", 1)
        val audioUrl = audioObj?.optString("audio")?.takeIf { it.isNotBlank() }
        val secondaryArr = audioObj?.optJSONArray("audioSecondary")
        val secondary = buildList {
            if (secondaryArr != null) {
                for (i in 0 until secondaryArr.length()) {
                    secondaryArr.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
                }
            }
        }

        return QuranPassage(
            referenceLabel = "Quran $surahNum:$numberInSurah",
            surahNumber = surahNum,
            surahNameArabic = surahObj.optString("name", ""),
            surahNameEnglish = surahObj.optString("englishName", "Surah $surahNum"),
            surahEnglishTranslation = surahObj.optString("englishNameTranslation", ""),
            revelationType = surahObj.optString("revelationType", ""),
            totalAyahsInSurah = surahObj.optInt("numberOfAyahs", 1),
            isSingleAyah = true,
            ayahs = listOf(
                QuranAyahItem(
                    numberInSurah = numberInSurah,
                    arabicText = arabicObj.optString("text", "").trim(),
                    englishTranslation = englishObj?.optString("text")?.trim()?.takeIf { it.isNotBlank() },
                    urduTranslation = urduObj?.optString("text")?.trim()?.takeIf { it.isNotBlank() },
                    audioUrl = audioUrl,
                    audioSecondaryUrls = secondary
                )
            ),
            audioEditionIdentifier = config.audioEdition,
            fetchedAtMillis = nowMillis,
            providerLabel = "AlQuran Cloud Free API",
            isCached = false
        )
    }

    internal fun parseSurahEditionsResponse(
        jsonStr: String,
        config: QuranEndpointConfig = QuranEndpointConfig(),
        nowMillis: Long = System.currentTimeMillis()
    ): QuranPassage {
        val root = JSONObject(jsonStr)
        val code = root.optInt("code", 200)
        if (code != 200) {
            throw IllegalStateException(root.optString("data", "AlQuran Cloud error $code"))
        }
        val dataArr = root.getJSONArray("data")
        if (dataArr.length() == 0) {
            throw IllegalStateException("AlQuran Cloud returned empty surah data.")
        }

        val editionsById = mutableMapOf<String, JSONObject>()
        for (i in 0 until dataArr.length()) {
            val obj = dataArr.getJSONObject(i)
            val id = obj.optJSONObject("edition")?.optString("identifier").orEmpty()
            if (id.isNotBlank()) editionsById[id] = obj
        }

        val firstObj = dataArr.getJSONObject(0)
        val arabicObj = editionsById[config.arabicEdition] ?: firstObj
        val englishObj = editionsById[config.englishEdition]
        val urduObj = editionsById[config.urduEdition]
        val audioObj = editionsById[config.audioEdition]

        val arabicAyahs = arabicObj.optJSONArray("ayahs") ?: JSONArray()
        val englishAyahs = englishObj?.optJSONArray("ayahs")
        val urduAyahs = urduObj?.optJSONArray("ayahs")
        val audioAyahs = audioObj?.optJSONArray("ayahs")

        val items = mutableListOf<QuranAyahItem>()
        for (i in 0 until arabicAyahs.length()) {
            val ar = arabicAyahs.optJSONObject(i) ?: continue
            val en = englishAyahs?.optJSONObject(i)
            val ur = urduAyahs?.optJSONObject(i)
            val au = audioAyahs?.optJSONObject(i)
            val secArr = au?.optJSONArray("audioSecondary")
            val sec = buildList {
                if (secArr != null) {
                    for (j in 0 until secArr.length()) {
                        secArr.optString(j).takeIf { it.isNotBlank() }?.let { add(it) }
                    }
                }
            }
            items.add(
                QuranAyahItem(
                    numberInSurah = ar.optInt("numberInSurah", i + 1),
                    arabicText = ar.optString("text", "").trim(),
                    englishTranslation = en?.optString("text")?.trim()?.takeIf { it.isNotBlank() },
                    urduTranslation = ur?.optString("text")?.trim()?.takeIf { it.isNotBlank() },
                    audioUrl = au?.optString("audio")?.trim()?.takeIf { it.isNotBlank() },
                    audioSecondaryUrls = sec
                )
            )
        }

        val surahNum = arabicObj.optInt("number", 1)
        val englishName = arabicObj.optString("englishName", "Surah $surahNum")
        return QuranPassage(
            referenceLabel = "Surah $englishName ($surahNum)",
            surahNumber = surahNum,
            surahNameArabic = arabicObj.optString("name", ""),
            surahNameEnglish = englishName,
            surahEnglishTranslation = arabicObj.optString("englishNameTranslation", ""),
            revelationType = arabicObj.optString("revelationType", ""),
            totalAyahsInSurah = arabicObj.optInt("numberOfAyahs", items.size),
            isSingleAyah = false,
            ayahs = items,
            audioEditionIdentifier = config.audioEdition,
            fetchedAtMillis = nowMillis,
            providerLabel = "AlQuran Cloud Free API",
            isCached = false
        )
    }

    fun formatReply(outcome: QuranOutcome, userPrompt: String): String {
        val lang = SupportedLanguages.detectLanguageProfile(userPrompt)
        val passage = when (outcome) {
            is QuranOutcome.Success -> outcome.passage
            is QuranOutcome.Cached -> outcome.passage
            is QuranOutcome.Unconfigured -> return "### Quran (${outcome.status.label})\n${outcome.reason}"
            is QuranOutcome.QuotaExceeded -> return "### Quran (${outcome.status.label})\n${outcome.reason}"
            is QuranOutcome.Failed -> return "### Quran (${outcome.status.label})\n${outcome.reason}"
        }

        val header = buildString {
            when {
                lang.languageId == "ur" -> append("### القرآن الكريم — ${passage.surahNameEnglish} (${passage.surahNameArabic})\n")
                lang.languageId == "ps" -> append("### قرآن کریم — ${passage.surahNameEnglish} (${passage.surahNameArabic})\n")
                else -> append("### ${passage.referenceLabel} — ${passage.surahNameArabic}\n")
            }
            if (passage.surahEnglishTranslation.isNotBlank()) {
                append("_${passage.surahNameEnglish} (${passage.surahEnglishTranslation}) • ${passage.revelationType} • ${passage.totalAyahsInSurah} Ayahs_\n\n")
            }
        }

        return buildString {
            append(header)
            passage.ayahs.forEach { ayah ->
                append("**Ayah ${passage.surahNumber}:${ayah.numberInSurah}**\n")
                append("${ayah.arabicText}\n")
                if (!ayah.urduTranslation.isNullOrBlank()) {
                    append("- **اردو (Jalandhry):** ${ayah.urduTranslation}\n")
                }
                if (!ayah.englishTranslation.isNullOrBlank()) {
                    append("- **English (Sahih Intl):** ${ayah.englishTranslation}\n")
                }
                if (!ayah.audioUrl.isNullOrBlank()) {
                    append("- **Audio (${passage.audioEditionIdentifier}):** ${ayah.audioUrl}\n")
                }
                append("\n")
            }
            if (!passage.isSingleAyah && passage.ayahs.size < passage.totalAyahsInSurah) {
                append("_Showing first ${passage.ayahs.size} of ${passage.totalAyahsInSurah} ayahs. Ask for any exact verse like \"Quran ${passage.surahNumber}:10\"._\n")
            }
            if (lang.languageId == "ps") {
                append("_یادونه: عربي متن، انګلیسي او اردو ژباړې له AlQuran Cloud څخه راوړل شوې دي._\n")
            }
            append("**Status:** ${outcome.status.label} • **Source:** ${passage.providerLabel}")
            if (outcome is QuranOutcome.Cached) {
                append("\n_${outcome.reason}_")
            }
        }
    }

    private fun buildCacheKey(surahNumber: Int, ayahNumber: Int?, limitAyahs: Int): String {
        return if (ayahNumber != null) "ayah|$surahNumber:$ayahNumber" else "surah|$surahNumber|limit=$limitAyahs"
    }

    private fun saveCacheEntry(key: String, passage: QuranPassage, maxEntries: Int) {
        if (cache.size >= maxEntries && !cache.containsKey(key)) {
            val oldest = cache.entries.minByOrNull { it.value.fetchedAtMillis }?.key
            if (oldest != null) cache.remove(oldest)
        }
        cache[key] = passage
        persistCacheToPrefs()
    }

    private fun persistCacheToPrefs() {
        val prefs = persistentPrefs ?: return
        try {
            val root = JSONObject()
            for ((k, p) in cache) {
                val ayahsArr = JSONArray()
                p.ayahs.forEach { a ->
                    val secArr = JSONArray()
                    a.audioSecondaryUrls.forEach { secArr.put(it) }
                    ayahsArr.put(
                        JSONObject().apply {
                            put("numberInSurah", a.numberInSurah)
                            put("arabicText", a.arabicText)
                            if (!a.englishTranslation.isNullOrBlank()) put("englishTranslation", a.englishTranslation)
                            if (!a.urduTranslation.isNullOrBlank()) put("urduTranslation", a.urduTranslation)
                            if (!a.audioUrl.isNullOrBlank()) put("audioUrl", a.audioUrl)
                            put("audioSecondaryUrls", secArr)
                        }
                    )
                }
                root.put(
                    k,
                    JSONObject().apply {
                        put("referenceLabel", p.referenceLabel)
                        put("surahNumber", p.surahNumber)
                        put("surahNameArabic", p.surahNameArabic)
                        put("surahNameEnglish", p.surahNameEnglish)
                        put("surahEnglishTranslation", p.surahEnglishTranslation)
                        put("revelationType", p.revelationType)
                        put("totalAyahsInSurah", p.totalAyahsInSurah)
                        put("isSingleAyah", p.isSingleAyah)
                        put("ayahs", ayahsArr)
                        put("audioEditionIdentifier", p.audioEditionIdentifier)
                        put("fetchedAtMillis", p.fetchedAtMillis)
                        put("providerLabel", p.providerLabel)
                    }
                )
            }
            prefs.edit().putString(PREFS_KEY_ENTRIES, root.toString()).apply()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to persist quran cache: ${e.message}")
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
                val arr = o.optJSONArray("ayahs") ?: continue
                val ayahs = mutableListOf<QuranAyahItem>()
                for (i in 0 until arr.length()) {
                    val a = arr.optJSONObject(i) ?: continue
                    val secArr = a.optJSONArray("audioSecondaryUrls")
                    val sec = buildList {
                        if (secArr != null) {
                            for (j in 0 until secArr.length()) {
                                secArr.optString(j).takeIf { it.isNotBlank() }?.let { add(it) }
                            }
                        }
                    }
                    ayahs.add(
                        QuranAyahItem(
                            numberInSurah = a.optInt("numberInSurah", i + 1),
                            arabicText = a.optString("arabicText"),
                            englishTranslation = a.optString("englishTranslation").takeIf { it.isNotBlank() },
                            urduTranslation = a.optString("urduTranslation").takeIf { it.isNotBlank() },
                            audioUrl = a.optString("audioUrl").takeIf { it.isNotBlank() },
                            audioSecondaryUrls = sec
                        )
                    )
                }
                if (ayahs.isNotEmpty()) {
                    cache[k] = QuranPassage(
                        referenceLabel = o.optString("referenceLabel"),
                        surahNumber = o.optInt("surahNumber", 1),
                        surahNameArabic = o.optString("surahNameArabic"),
                        surahNameEnglish = o.optString("surahNameEnglish"),
                        surahEnglishTranslation = o.optString("surahEnglishTranslation"),
                        revelationType = o.optString("revelationType"),
                        totalAyahsInSurah = o.optInt("totalAyahsInSurah", ayahs.size),
                        isSingleAyah = o.optBoolean("isSingleAyah", false),
                        ayahs = ayahs,
                        audioEditionIdentifier = o.optString("audioEditionIdentifier", "ar.alafasy"),
                        fetchedAtMillis = o.optLong("fetchedAtMillis", 0L),
                        providerLabel = o.optString("providerLabel", "AlQuran Cloud Free API"),
                        isCached = true
                    )
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load quran cache: ${e.message}")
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
