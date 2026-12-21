package com.example.data.network

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.example.model.SupportedLanguages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class PrayerTimesEndpointConfig(
    val timingsByCityBaseUrl: String = "https://api.aladhan.com/v1/timingsByCity",
    val timingsByAddressBaseUrl: String = "https://api.aladhan.com/v1/timingsByAddress",
    val qiblaBaseUrl: String = "https://api.aladhan.com/v1/qibla",
    val connectTimeoutMs: Int = 8000,
    val readTimeoutMs: Int = 10000,
    val cacheTtlMs: Long = 12L * 60L * 60L * 1000L, // 12 hours
    val maxCacheEntries: Int = 30
)

data class PrayerTimesInfo(
    val city: String,
    val country: String?,
    val fajr: String,
    val sunrise: String,
    val dhuhr: String,
    val asr: String,
    val maghrib: String,
    val isha: String,
    val gregorianDate: String,
    val hijriDate: String,
    val hijriMonthAr: String?,
    val hijriWeekdayEn: String?,
    val qiblaDirectionDegrees: Double?,
    val qiblaNote: String?,
    val calculationMethodName: String,
    val timeZone: String?,
    val latitude: Double?,
    val longitude: Double?,
    val fetchedAtMillis: Long,
    val providerLabel: String = "AlAdhan Free Prayer Times API",
    val isCached: Boolean = false
)

sealed interface PrayerTimesOutcome {
    val status: ExternalApiStatus

    data class Success(
        val info: PrayerTimesInfo,
        override val status: ExternalApiStatus = ExternalApiStatus.SUCCESS
    ) : PrayerTimesOutcome

    data class Cached(
        val info: PrayerTimesInfo,
        val cachedAtMillis: Long,
        val reason: String,
        override val status: ExternalApiStatus = ExternalApiStatus.CACHED
    ) : PrayerTimesOutcome

    data class Unconfigured(
        val reason: String,
        override val status: ExternalApiStatus = ExternalApiStatus.UNCONFIGURED
    ) : PrayerTimesOutcome

    data class QuotaExceeded(
        val reason: String,
        override val status: ExternalApiStatus = ExternalApiStatus.QUOTA_EXCEEDED
    ) : PrayerTimesOutcome

    data class Failed(
        val reason: String,
        override val status: ExternalApiStatus = ExternalApiStatus.FAILED
    ) : PrayerTimesOutcome
}

data class ParsedPrayerQuery(
    val city: String,
    val country: String?,
    val usedDefaultCity: Boolean,
    val focusHijriOnly: Boolean = false,
    val focusQiblaOnly: Boolean = false
)

/**
 * Free keyless Prayer Times, Hijri Date, and Qibla Direction service backed by AlAdhan API.
 * Uses a manually specified or default city without requesting GPS permissions.
 */
object PrayerTimesService {
    private const val TAG = "PrayerTimesService"
    private const val PREFS_NAME = "alpha_prayer_cache_v1"
    private const val PREFS_KEY_ENTRIES = "entries"
    private const val DEFAULT_CACHE_TTL_MS = 12L * 60L * 60L * 1000L

    private val cache = ConcurrentHashMap<String, PrayerTimesInfo>()
    @Volatile
    private var persistentPrefs: SharedPreferences? = null

    private val KNOWN_CITY_COUNTRIES = mapOf(
        "islamabad" to "Pakistan",
        "haripur" to "Pakistan",
        "abbottabad" to "Pakistan",
        "peshawar" to "Pakistan",
        "lahore" to "Pakistan",
        "karachi" to "Pakistan",
        "rawalpindi" to "Pakistan",
        "mardan" to "Pakistan",
        "swat" to "Pakistan",
        "quetta" to "Pakistan",
        "multan" to "Pakistan",
        "faisalabad" to "Pakistan",
        "sialkot" to "Pakistan",
        "mansehra" to "Pakistan",
        "makkah" to "Saudi Arabia",
        "mecca" to "Saudi Arabia",
        "madinah" to "Saudi Arabia",
        "medina" to "Saudi Arabia",
        "riyadh" to "Saudi Arabia",
        "jeddah" to "Saudi Arabia",
        "dubai" to "United Arab Emirates",
        "abu dhabi" to "United Arab Emirates",
        "doha" to "Qatar",
        "istanbul" to "Turkey",
        "ankara" to "Turkey",
        "cairo" to "Egypt",
        "kabul" to "Afghanistan",
        "london" to "United Kingdom",
        "new york" to "United States",
        "toronto" to "Canada",
        "delhi" to "India",
        "mumbai" to "India",
        "dhaka" to "Bangladesh",
        "kuala lumpur" to "Malaysia",
        "jakarta" to "Indonesia"
    )

    private val PRAYER_TRIGGERS = listOf(
        "prayer time", "prayer times", "prayer timing", "prayer timings", "salah time", "salat time",
        "namaz", "namaz time", "namaz timing", "fajr", "zuhr", "dhuhr", "asr", "maghrib", "isha",
        "iftar", "sehri", "suhoor", "qibla", "hijri date", "islamic date", "islamic calendar",
        "نماز", "فجر", "ظہر", "عصر", "مغرب", "عشاء", "قبلہ", "ہجری",
        "لمانځه", "لمونځ", "مازدیګر", "ماښام", "ماسخوتن", "قبله", "هجري",
        "nmanza", "nmaaz", "wakht", "qibla direction"
    )

    private val EXPLICIT_EXCLUSIONS = listOf(
        "how to pray", "how to offer namaz", "rakat", "rakaat", "dua", "surah", "hadith",
        "method of", "wudu", "ghusl", "write an essay", "poem", "story"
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

    fun parsePrayerQuery(prompt: String): ParsedPrayerQuery? {
        val trimmed = prompt.trim()
        if (trimmed.isBlank()) return null
        val lower = trimmed.lowercase()

        if (EXPLICIT_EXCLUSIONS.any { lower.contains(it) }) return null
        val matchesPrayer = PRAYER_TRIGGERS.any { lower.contains(it) }
        if (!matchesPrayer) return null

        val focusHijri = (lower.contains("hijri") || lower.contains("islamic date") || lower.contains("ہجری") || lower.contains("هجري")) &&
            !lower.contains("namaz") && !lower.contains("prayer") && !lower.contains("qibla") && !lower.contains("لمانځه")
        val focusQibla = (lower.contains("qibla") || lower.contains("قبلہ") || lower.contains("قبله")) &&
            !lower.contains("namaz") && !lower.contains("prayer") && !lower.contains("hijri") && !lower.contains("لمانځه")

        val extractedLocation = extractCityAndCountry(trimmed)
        return if (extractedLocation != null) {
            ParsedPrayerQuery(
                city = extractedLocation.first,
                country = extractedLocation.second ?: KNOWN_CITY_COUNTRIES[extractedLocation.first.lowercase()],
                usedDefaultCity = false,
                focusHijriOnly = focusHijri,
                focusQiblaOnly = focusQibla
            )
        } else {
            ParsedPrayerQuery(
                city = "Islamabad",
                country = "Pakistan",
                usedDefaultCity = true,
                focusHijriOnly = focusHijri,
                focusQiblaOnly = focusQibla
            )
        }
    }

    internal fun extractCityAndCountry(prompt: String): Pair<String, String?>? {
        val lower = prompt.lowercase()
        for ((knownCity, knownCountry) in KNOWN_CITY_COUNTRIES) {
            if (Regex("\\b${Regex.escape(knownCity)}\\b", RegexOption.IGNORE_CASE).containsMatchIn(lower)) {
                return knownCity.split(" ").joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } } to knownCountry
            }
        }

        val locRegex = Regex(
            "(?:in|of|for|at|mein|me|ke|ka|ki|په)\\s+([A-Za-z][A-Za-z\\s]{1,30})(?:,\\s*([A-Za-z\\s]{2,25}))?",
            RegexOption.IGNORE_CASE
        )
        val nonCityTokens = setOf(
            "today", "now", "here", "islam", "muslim", "prayer", "prayers", "namaz", "nmanza",
            "fajr", "zuhr", "dhuhr", "asr", "maghrib", "isha", "qibla", "hijri", "my", "our",
            "the", "aaj", "waqt", "wakht", "auqat", "kya", "hai", "hain", "batao", "time",
            "times", "timing", "timings", "date", "direction", "salah", "salat", "calendar"
        )
        for (match in locRegex.findAll(prompt)) {
            val rawCity = match.groupValues[1]
                .replace(Regex("\\s+(?:today|tomorrow|now|aaj|ka|ki|ke|mein|me|please|time|times|timing|timings|direction|waqt|wakht|kya|hai|hain|batao)+$", RegexOption.IGNORE_CASE), "")
                .trim()
                .trimEnd('?', '.', '!', '؟', ',')
            val rawCountry = match.groupValues[2].trim().trimEnd('?', '.', '!', '؟', ',').takeIf { it.isNotBlank() }
            val candidateTokens = rawCity.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
            if (rawCity.isNotBlank() && candidateTokens.any { it !in nonCityTokens }) {
                return rawCity to (rawCountry ?: KNOWN_CITY_COUNTRIES[rawCity.lowercase()])
            }
        }
        return null
    }

    fun getCachedPrayerTimes(
        city: String,
        country: String? = null,
        method: Int = 1,
        maxAgeMs: Long = DEFAULT_CACHE_TTL_MS,
        nowMillis: Long = System.currentTimeMillis()
    ): PrayerTimesOutcome.Cached? {
        val cleanCity = city.trim()
        if (cleanCity.isBlank()) return null
        val key = buildCacheKey(cleanCity, country, method, nowMillis)
        val entry = cache[key]
            ?: cache.entries.firstOrNull { it.key.startsWith("${cleanCity.lowercase()}|") }?.value
            ?: return null

        return if (nowMillis - entry.fetchedAtMillis <= maxAgeMs) {
            PrayerTimesOutcome.Cached(
                info = entry.copy(isCached = true),
                cachedAtMillis = entry.fetchedAtMillis,
                reason = "Showing locally cached prayer schedule (live AlAdhan API not reached)."
            )
        } else {
            cache.remove(key)
            persistCacheToPrefs()
            null
        }
    }

    suspend fun fetchPrayerTimes(
        city: String = "Islamabad",
        country: String? = null,
        method: Int = 1,
        config: PrayerTimesEndpointConfig = PrayerTimesEndpointConfig(),
        nowMillis: Long = System.currentTimeMillis()
    ): PrayerTimesOutcome = withContext(Dispatchers.IO) {
        val cleanCity = city.trim()
        if (cleanCity.isBlank()) {
            return@withContext PrayerTimesOutcome.Unconfigured(
                "No city specified for prayer times. Provide a city name (manual selection, no GPS required)."
            )
        }
        val useAddressEndpoint = country.isNullOrBlank() && config.timingsByAddressBaseUrl.isNotBlank()
        val effectiveBase = if (useAddressEndpoint) config.timingsByAddressBaseUrl else config.timingsByCityBaseUrl
        if (effectiveBase.isBlank()) {
            return@withContext PrayerTimesOutcome.Unconfigured(
                "AlAdhan prayer times endpoint is not configured."
            )
        }

        val resolvedCountry = country?.trim()?.takeIf { it.isNotBlank() }
            ?: KNOWN_CITY_COUNTRIES[cleanCity.lowercase()]
        val cacheKey = buildCacheKey(cleanCity, resolvedCountry, method, nowMillis)

        try {
            val encodedCity = URLEncoder.encode(cleanCity, "UTF-8")
            val timingsUrl = if (!resolvedCountry.isNullOrBlank() && config.timingsByCityBaseUrl.isNotBlank()) {
                val encodedCountry = URLEncoder.encode(resolvedCountry, "UTF-8")
                "${config.timingsByCityBaseUrl.trimEnd('/')}?city=$encodedCity&country=$encodedCountry&method=$method"
            } else {
                "${config.timingsByAddressBaseUrl.trimEnd('/')}?address=$encodedCity&method=$method"
            }

            val response = httpGet(timingsUrl, config.connectTimeoutMs, config.readTimeoutMs)
            if (response.statusCode == 429) {
                return@withContext fallbackToCacheOrQuota(
                    cacheKey = cacheKey,
                    nowMillis = nowMillis,
                    cacheTtlMs = config.cacheTtlMs,
                    quotaReason = "AlAdhan API rate limit reached (HTTP 429). Please retry shortly."
                )
            }
            if (response.statusCode !in 200..299) {
                return@withContext fallbackToCacheOrFailed(
                    cacheKey = cacheKey,
                    nowMillis = nowMillis,
                    cacheTtlMs = config.cacheTtlMs,
                    errorReason = "AlAdhan API returned HTTP ${response.statusCode}."
                )
            }

            val parsedBase = parseAlAdhanTimingsResponse(
                jsonStr = response.body,
                requestedCity = cleanCity,
                requestedCountry = resolvedCountry,
                nowMillis = nowMillis
            )

            var qiblaDegrees: Double? = null
            var qiblaNote: String? = null
            if (parsedBase.latitude != null && parsedBase.longitude != null && config.qiblaBaseUrl.isNotBlank()) {
                try {
                    val qiblaUrl = "${config.qiblaBaseUrl.trimEnd('/')}/${parsedBase.latitude}/${parsedBase.longitude}"
                    val qResp = httpGet(qiblaUrl, config.connectTimeoutMs, config.readTimeoutMs)
                    if (qResp.statusCode in 200..299) {
                        qiblaDegrees = parseAlAdhanQiblaResponse(qResp.body)
                    } else {
                        qiblaNote = "Qibla endpoint returned HTTP ${qResp.statusCode}."
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    qiblaNote = "Qibla direction unavailable (${e.localizedMessage ?: "network error"})."
                }
            }

            val enriched = parsedBase.copy(
                qiblaDirectionDegrees = qiblaDegrees,
                qiblaNote = qiblaNote
            )
            saveCacheEntry(cacheKey, enriched, config.maxCacheEntries)
            PrayerTimesOutcome.Success(enriched)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "AlAdhan fetch failed for $cleanCity: ${e.message}")
            fallbackToCacheOrFailed(
                cacheKey = cacheKey,
                nowMillis = nowMillis,
                cacheTtlMs = config.cacheTtlMs,
                errorReason = "Could not reach AlAdhan API (${e.localizedMessage ?: "network unavailable"})."
            )
        }
    }

    private fun fallbackToCacheOrQuota(
        cacheKey: String,
        nowMillis: Long,
        cacheTtlMs: Long,
        quotaReason: String
    ): PrayerTimesOutcome {
        val cached = cache[cacheKey]
        return if (cached != null && nowMillis - cached.fetchedAtMillis <= cacheTtlMs) {
            PrayerTimesOutcome.Cached(
                info = cached.copy(isCached = true),
                cachedAtMillis = cached.fetchedAtMillis,
                reason = "$quotaReason Showing previously cached prayer times."
            )
        } else {
            PrayerTimesOutcome.QuotaExceeded(quotaReason)
        }
    }

    private fun fallbackToCacheOrFailed(
        cacheKey: String,
        nowMillis: Long,
        cacheTtlMs: Long,
        errorReason: String
    ): PrayerTimesOutcome {
        val cached = cache[cacheKey]
        if (cached != null && nowMillis - cached.fetchedAtMillis <= cacheTtlMs) {
            return PrayerTimesOutcome.Cached(
                info = cached.copy(isCached = true),
                cachedAtMillis = cached.fetchedAtMillis,
                reason = "$errorReason Showing locally cached schedule."
            )
        }
        if (cached != null) {
            cache.remove(cacheKey)
            persistCacheToPrefs()
        }
        return PrayerTimesOutcome.Failed(errorReason)
    }

    internal fun parseAlAdhanTimingsResponse(
        jsonStr: String,
        requestedCity: String,
        requestedCountry: String? = null,
        nowMillis: Long = System.currentTimeMillis()
    ): PrayerTimesInfo {
        val root = JSONObject(jsonStr)
        val code = root.optInt("code", 200)
        if (code != 200) {
            throw IllegalStateException(root.optString("data", "AlAdhan API error code $code"))
        }
        val data = root.getJSONObject("data")
        val timings = data.getJSONObject("timings")
        val dateObj = data.optJSONObject("date")
        val gregorianDate = dateObj?.optString("readable")?.takeIf { it.isNotBlank() } ?: todayDateString(nowMillis)
        val hijriObj = dateObj?.optJSONObject("hijri")
        val hijriDay = hijriObj?.optString("day").orEmpty()
        val hijriMonthEn = hijriObj?.optJSONObject("month")?.optString("en").orEmpty()
        val hijriMonthAr = hijriObj?.optJSONObject("month")?.optString("ar")?.takeIf { it.isNotBlank() }
        val hijriYear = hijriObj?.optString("year").orEmpty()
        val hijriWeekdayEn = hijriObj?.optJSONObject("weekday")?.optString("en")?.takeIf { it.isNotBlank() }
        val hijriDate = listOf(hijriDay, hijriMonthEn, hijriYear).filter { it.isNotBlank() }.joinToString(" ")
            .ifBlank { hijriObj?.optString("date").orEmpty().ifBlank { "Unavailable" } }

        val meta = data.optJSONObject("meta")
        val methodName = meta?.optJSONObject("method")?.optString("name")?.takeIf { it.isNotBlank() }
            ?: "Standard Islamic Calculation"
        val timeZone = meta?.optString("timezone")?.takeIf { it.isNotBlank() }
        val lat = if (meta != null && meta.has("latitude") && !meta.isNull("latitude")) meta.optDouble("latitude") else null
        val lon = if (meta != null && meta.has("longitude") && !meta.isNull("longitude")) meta.optDouble("longitude") else null

        fun cleanTime(raw: String): String = raw.substringBefore(" (").trim()

        return PrayerTimesInfo(
            city = requestedCity,
            country = requestedCountry,
            fajr = cleanTime(timings.getString("Fajr")),
            sunrise = cleanTime(timings.optString("Sunrise", "")),
            dhuhr = cleanTime(timings.getString("Dhuhr")),
            asr = cleanTime(timings.getString("Asr")),
            maghrib = cleanTime(timings.getString("Maghrib")),
            isha = cleanTime(timings.getString("Isha")),
            gregorianDate = gregorianDate,
            hijriDate = hijriDate,
            hijriMonthAr = hijriMonthAr,
            hijriWeekdayEn = hijriWeekdayEn,
            qiblaDirectionDegrees = null,
            qiblaNote = null,
            calculationMethodName = methodName,
            timeZone = timeZone,
            latitude = lat,
            longitude = lon,
            fetchedAtMillis = nowMillis,
            providerLabel = "AlAdhan Free Prayer Times API",
            isCached = false
        )
    }

    internal fun parseAlAdhanQiblaResponse(jsonStr: String): Double {
        val root = JSONObject(jsonStr)
        val data = root.getJSONObject("data")
        return data.getDouble("direction")
    }

    fun formatReply(
        outcome: PrayerTimesOutcome,
        userPrompt: String,
        usedDefaultCity: Boolean = false
    ): String {
        val lang = SupportedLanguages.detectLanguageProfile(userPrompt)
        val isUrdu = lang.languageId == "ur"
        val isRomanUrdu = lang.languageId == "ur-roman" || lang.languageId == "ur-en"
        val isPashto = lang.languageId == "ps" && !lang.isRomanized
        val isRomanPashto = lang.languageId == "ps" && lang.isRomanized

        val info = when (outcome) {
            is PrayerTimesOutcome.Success -> outcome.info
            is PrayerTimesOutcome.Cached -> outcome.info
            is PrayerTimesOutcome.Unconfigured -> return "### Prayer Times (${outcome.status.label})\n${outcome.reason}"
            is PrayerTimesOutcome.QuotaExceeded -> return "### Prayer Times (${outcome.status.label})\n${outcome.reason}"
            is PrayerTimesOutcome.Failed -> return "### Prayer Times (${outcome.status.label})\n${outcome.reason}"
        }

        val locationLabel = listOfNotNull(info.city, info.country).distinct().joinToString(", ")
        val compassLabel = info.qiblaDirectionDegrees?.let { deg ->
            val cardinal = compassDirectionLabel(deg)
            "${String.format(Locale.US, "%.1f", deg)}° ($cardinal from North)"
        } ?: (info.qiblaNote ?: "Unavailable")

        return buildString {
            when {
                isUrdu -> {
                    append("### اوقاتِ نماز — $locationLabel\n")
                    append("- **ہجری تاریخ:** ${info.hijriDate}")
                    if (!info.hijriMonthAr.isNullOrBlank()) append(" (${info.hijriMonthAr})")
                    append("\n- **عیسوی تاریخ:** ${info.gregorianDate}\n")
                    append("- **فجر:** ${info.fajr}\n")
                    if (info.sunrise.isNotBlank()) append("- **طلوعِ آفتاب:** ${info.sunrise}\n")
                    append("- **ظہر:** ${info.dhuhr}\n")
                    append("- **عصر:** ${info.asr}\n")
                    append("- **مغرب:** ${info.maghrib}\n")
                    append("- **عشاء:** ${info.isha}\n")
                    append("- **سمتِ قبلہ:** $compassLabel\n")
                }
                isPashto -> {
                    append("### د لمانځه وختونه — $locationLabel\n")
                    append("- **هجري نېټه:** ${info.hijriDate}\n")
                    append("- **میلادي نېټه:** ${info.gregorianDate}\n")
                    append("- **سهار (فجر):** ${info.fajr}\n")
                    if (info.sunrise.isNotBlank()) append("- **لمر خاته:** ${info.sunrise}\n")
                    append("- **ماسپښین (ظہر):** ${info.dhuhr}\n")
                    append("- **مازدیګر (عصر):** ${info.asr}\n")
                    append("- **ماښام (مغرب):** ${info.maghrib}\n")
                    append("- **ماسخوتن (عشاء):** ${info.isha}\n")
                    append("- **د قبلې لوری:** $compassLabel\n")
                }
                isRomanUrdu -> {
                    append("### Namaz ke Auqat — $locationLabel\n")
                    append("- **Hijri Date:** ${info.hijriDate}\n")
                    append("- **Date:** ${info.gregorianDate}\n")
                    append("- **Fajr:** ${info.fajr}\n")
                    if (info.sunrise.isNotBlank()) append("- **Sunrise:** ${info.sunrise}\n")
                    append("- **Dhuhr:** ${info.dhuhr}\n")
                    append("- **Asr:** ${info.asr}\n")
                    append("- **Maghrib:** ${info.maghrib}\n")
                    append("- **Isha:** ${info.isha}\n")
                    append("- **Qibla Direction:** $compassLabel\n")
                }
                isRomanPashto -> {
                    append("### Da Nmanza Wakhtuna — $locationLabel\n")
                    append("- **Hijri Date:** ${info.hijriDate}\n")
                    append("- **Date:** ${info.gregorianDate}\n")
                    append("- **Fajr:** ${info.fajr}\n")
                    if (info.sunrise.isNotBlank()) append("- **Sunrise:** ${info.sunrise}\n")
                    append("- **Dhuhr:** ${info.dhuhr}\n")
                    append("- **Asr:** ${info.asr}\n")
                    append("- **Maghrib:** ${info.maghrib}\n")
                    append("- **Isha:** ${info.isha}\n")
                    append("- **Qibla Direction:** $compassLabel\n")
                }
                else -> {
                    append("### Prayer Times — $locationLabel\n")
                    append("- **Hijri Date:** ${info.hijriDate}")
                    if (!info.hijriWeekdayEn.isNullOrBlank()) append(" (${info.hijriWeekdayEn})")
                    append("\n- **Gregorian Date:** ${info.gregorianDate}\n")
                    append("- **Fajr:** ${info.fajr}\n")
                    if (info.sunrise.isNotBlank()) append("- **Sunrise:** ${info.sunrise}\n")
                    append("- **Dhuhr:** ${info.dhuhr}\n")
                    append("- **Asr:** ${info.asr}\n")
                    append("- **Maghrib:** ${info.maghrib}\n")
                    append("- **Isha:** ${info.isha}\n")
                    append("- **Qibla Direction:** $compassLabel\n")
                }
            }
            if (usedDefaultCity) {
                append("\n_Default manual city used (${info.city}). Ask with any city name (e.g., \"prayer times in Lahore\") — no GPS required._")
            }
            append("\n**Status:** ${outcome.status.label} • **Source:** ${info.providerLabel} (${info.calculationMethodName})")
            if (outcome is PrayerTimesOutcome.Cached) {
                append("\n_${outcome.reason}_")
            }
        }
    }

    private fun compassDirectionLabel(deg: Double): String {
        val dirs = listOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW")
        val normalized = ((deg % 360.0) + 360.0) % 360.0
        val idx = ((normalized / 22.5) + 0.5).toInt() % 16
        return dirs[idx]
    }

    private fun todayDateString(nowMillis: Long): String {
        return SimpleDateFormat("dd MMM yyyy", Locale.ENGLISH).format(Date(nowMillis))
    }

    private fun buildCacheKey(city: String, country: String?, method: Int, nowMillis: Long): String {
        val dayKey = SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH).format(Date(nowMillis))
        return "${city.lowercase()}|${country.orEmpty().lowercase()}|$method|$dayKey"
    }

    private fun saveCacheEntry(key: String, info: PrayerTimesInfo, maxEntries: Int) {
        if (cache.size >= maxEntries && !cache.containsKey(key)) {
            val oldest = cache.entries.minByOrNull { it.value.fetchedAtMillis }?.key
            if (oldest != null) cache.remove(oldest)
        }
        cache[key] = info
        persistCacheToPrefs()
    }

    private fun persistCacheToPrefs() {
        val prefs = persistentPrefs ?: return
        try {
            val root = JSONObject()
            for ((k, v) in cache) {
                root.put(
                    k,
                    JSONObject().apply {
                        put("city", v.city)
                        if (!v.country.isNullOrBlank()) put("country", v.country)
                        put("fajr", v.fajr)
                        put("sunrise", v.sunrise)
                        put("dhuhr", v.dhuhr)
                        put("asr", v.asr)
                        put("maghrib", v.maghrib)
                        put("isha", v.isha)
                        put("gregorianDate", v.gregorianDate)
                        put("hijriDate", v.hijriDate)
                        if (!v.hijriMonthAr.isNullOrBlank()) put("hijriMonthAr", v.hijriMonthAr)
                        if (!v.hijriWeekdayEn.isNullOrBlank()) put("hijriWeekdayEn", v.hijriWeekdayEn)
                        if (v.qiblaDirectionDegrees != null) put("qiblaDirectionDegrees", v.qiblaDirectionDegrees)
                        if (!v.qiblaNote.isNullOrBlank()) put("qiblaNote", v.qiblaNote)
                        put("calculationMethodName", v.calculationMethodName)
                        if (!v.timeZone.isNullOrBlank()) put("timeZone", v.timeZone)
                        if (v.latitude != null) put("latitude", v.latitude)
                        if (v.longitude != null) put("longitude", v.longitude)
                        put("fetchedAtMillis", v.fetchedAtMillis)
                        put("providerLabel", v.providerLabel)
                    }
                )
            }
            prefs.edit().putString(PREFS_KEY_ENTRIES, root.toString()).apply()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to persist prayer cache: ${e.message}")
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
                val city = o.optString("city").takeIf { it.isNotBlank() } ?: continue
                cache[k] = PrayerTimesInfo(
                    city = city,
                    country = o.optString("country").takeIf { it.isNotBlank() },
                    fajr = o.optString("fajr"),
                    sunrise = o.optString("sunrise"),
                    dhuhr = o.optString("dhuhr"),
                    asr = o.optString("asr"),
                    maghrib = o.optString("maghrib"),
                    isha = o.optString("isha"),
                    gregorianDate = o.optString("gregorianDate"),
                    hijriDate = o.optString("hijriDate"),
                    hijriMonthAr = o.optString("hijriMonthAr").takeIf { it.isNotBlank() },
                    hijriWeekdayEn = o.optString("hijriWeekdayEn").takeIf { it.isNotBlank() },
                    qiblaDirectionDegrees = if (o.has("qiblaDirectionDegrees") && !o.isNull("qiblaDirectionDegrees")) o.optDouble("qiblaDirectionDegrees") else null,
                    qiblaNote = o.optString("qiblaNote").takeIf { it.isNotBlank() },
                    calculationMethodName = o.optString("calculationMethodName", "AlAdhan"),
                    timeZone = o.optString("timeZone").takeIf { it.isNotBlank() },
                    latitude = if (o.has("latitude") && !o.isNull("latitude")) o.optDouble("latitude") else null,
                    longitude = if (o.has("longitude") && !o.isNull("longitude")) o.optDouble("longitude") else null,
                    fetchedAtMillis = o.optLong("fetchedAtMillis", 0L),
                    providerLabel = o.optString("providerLabel", "AlAdhan Free Prayer Times API"),
                    isCached = true
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load prayer cache: ${e.message}")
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
