package com.example.data.network

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.example.model.WeatherInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class WeatherEndpointConfig(
    val geocodingApiBaseUrl: String = "https://geocoding-api.open-meteo.com/v1/search",
    val forecastApiBaseUrl: String = "https://api.open-meteo.com/v1/forecast",
    val connectTimeoutMs: Int = 8000,
    val readTimeoutMs: Int = 8000,
    val cacheTtlMs: Long = 15L * 60L * 1000L,
    val maxCacheEntries: Int = 40
)

object WeatherService {
    private const val TAG = "WeatherService"
    private const val PREFS_NAME = "alpha_weather_cache_v1"
    private const val PREFS_KEY_ENTRIES = "entries"
    private const val DEFAULT_CACHE_TTL_MS = 15L * 60L * 1000L

    private val cache = ConcurrentHashMap<String, WeatherInfo>()
    @Volatile
    private var persistentPrefs: SharedPreferences? = null

    fun initPersistentCache(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        persistentPrefs = prefs
        loadCacheFromPrefs(prefs)
    }

    fun clearCache() {
        cache.clear()
        persistentPrefs?.edit()?.remove(PREFS_KEY_ENTRIES)?.apply()
    }

    fun getCachedWeather(
        cityName: String,
        maxAgeMs: Long = DEFAULT_CACHE_TTL_MS,
        nowMillis: Long = System.currentTimeMillis()
    ): WeatherInfo? {
        val key = cityName.trim().lowercase()
        val entry = cache[key] ?: return null
        return if (nowMillis - entry.fetchedAtMillis <= maxAgeMs) {
            entry.copy(isCached = true)
        } else {
            cache.remove(key)
            persistCacheToPrefs()
            null
        }
    }

    suspend fun fetchWeather(
        cityName: String = "Islamabad",
        config: WeatherEndpointConfig = WeatherEndpointConfig(),
        nowMillis: Long = System.currentTimeMillis()
    ): Result<WeatherInfo> = withContext(Dispatchers.IO) {
        val cleanCity = cityName.trim()
        if (cleanCity.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Please specify a city name for live weather."))
        }
        val cacheKey = cleanCity.lowercase()

        try {
            val encodedCity = URLEncoder.encode(cleanCity, "UTF-8")
            val geocodingUrl = "${config.geocodingApiBaseUrl.trimEnd('/')}?name=$encodedCity&count=1&language=en&format=json"

            val geoJson = httpGet(geocodingUrl, config.connectTimeoutMs, config.readTimeoutMs)
            val geoObj = JSONObject(geoJson)
            val results = geoObj.optJSONArray("results")

            if (results == null || results.length() == 0) {
                return@withContext Result.failure(
                    NoSuchElementException("City \"$cleanCity\" was not found on Open-Meteo. Please check the city spelling and try again.")
                )
            }

            val first = results.getJSONObject(0)
            val lat = first.getDouble("latitude")
            val lon = first.getDouble("longitude")
            val resolvedName = first.optString("name", cleanCity).ifBlank { cleanCity }
            val country = first.optString("country").takeIf { it.isNotBlank() }
            val adminArea = first.optString("admin1").takeIf { it.isNotBlank() }

            val weatherUrl = "${config.forecastApiBaseUrl.trimEnd('/')}?latitude=$lat&longitude=$lon" +
                "&current=temperature_2m,relative_humidity_2m,apparent_temperature,weather_code,wind_speed_10m&timezone=auto"
            val weatherJson = httpGet(weatherUrl, config.connectTimeoutMs, config.readTimeoutMs)
            val weatherInfo = parseOpenMeteoResponse(
                weatherJson = weatherJson,
                resolvedName = resolvedName,
                country = country,
                adminArea = adminArea,
                nowMillis = nowMillis
            )

            putInCache(cacheKey, weatherInfo, config.maxCacheEntries)
            putInCache(resolvedName.lowercase(), weatherInfo, config.maxCacheEntries)
            persistCacheToPrefs()
            Result.success(weatherInfo)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to fetch live weather for $cleanCity", e)
            val fallbackCached = cache[cacheKey]
            if (fallbackCached != null && nowMillis - fallbackCached.fetchedAtMillis <= config.cacheTtlMs) {
                Result.success(fallbackCached.copy(isCached = true))
            } else {
                if (fallbackCached != null) {
                    cache.remove(cacheKey)
                    persistCacheToPrefs()
                }
                Result.failure(e)
            }
        }
    }

    internal fun parseOpenMeteoResponse(
        weatherJson: String,
        resolvedName: String,
        country: String? = null,
        adminArea: String? = null,
        nowMillis: Long = System.currentTimeMillis()
    ): WeatherInfo {
        val weatherObj = JSONObject(weatherJson)
        val currentObj = weatherObj.optJSONObject("current")
        return if (currentObj != null) {
            val temp = currentObj.getDouble("temperature_2m")
            val wind = currentObj.optDouble("wind_speed_10m", 0.0)
            val code = currentObj.optInt("weather_code", 0)
            val humidity = if (currentObj.has("relative_humidity_2m") && !currentObj.isNull("relative_humidity_2m")) {
                currentObj.optInt("relative_humidity_2m")
            } else null
            val apparent = if (currentObj.has("apparent_temperature") && !currentObj.isNull("apparent_temperature")) {
                currentObj.optDouble("apparent_temperature")
            } else null
            val observedTime = currentObj.optString("time").takeIf { it.isNotBlank() }

            WeatherInfo(
                cityName = resolvedName,
                temperatureC = temp,
                windSpeed = wind,
                weatherCode = code,
                conditionDescription = getWeatherDescription(code),
                timestamp = nowMillis,
                humidityPercent = humidity,
                apparentTempC = apparent,
                country = country,
                adminArea = adminArea,
                observedTime = observedTime,
                isCached = false,
                fetchedAtMillis = nowMillis
            )
        } else {
            // Legacy Open-Meteo `current_weather` payload compatibility
            val legacy = weatherObj.getJSONObject("current_weather")
            val temp = legacy.getDouble("temperature")
            val wind = legacy.getDouble("windspeed")
            val code = legacy.getInt("weathercode")
            val observedTime = legacy.optString("time").takeIf { it.isNotBlank() }
            WeatherInfo(
                cityName = resolvedName,
                temperatureC = temp,
                windSpeed = wind,
                weatherCode = code,
                conditionDescription = getWeatherDescription(code),
                timestamp = nowMillis,
                country = country,
                adminArea = adminArea,
                observedTime = observedTime,
                isCached = false,
                fetchedAtMillis = nowMillis
            )
        }
    }

    private fun putInCache(key: String, info: WeatherInfo, maxEntries: Int) {
        if (cache.size >= maxEntries && !cache.containsKey(key)) {
            val oldestKey = cache.entries.minByOrNull { it.value.fetchedAtMillis }?.key
            if (oldestKey != null) cache.remove(oldestKey)
        }
        cache[key] = info
    }

    private fun persistCacheToPrefs() {
        val prefs = persistentPrefs ?: return
        try {
            val root = JSONObject()
            for ((k, info) in cache) {
                root.put(
                    k,
                    JSONObject().apply {
                        put("cityName", info.cityName)
                        put("temperatureC", info.temperatureC)
                        put("windSpeed", info.windSpeed)
                        put("weatherCode", info.weatherCode)
                        put("conditionDescription", info.conditionDescription)
                        put("timestamp", info.timestamp)
                        info.humidityPercent?.let { put("humidityPercent", it) }
                        info.apparentTempC?.let { put("apparentTempC", it) }
                        info.country?.let { put("country", it) }
                        info.adminArea?.let { put("adminArea", it) }
                        info.observedTime?.let { put("observedTime", it) }
                        put("fetchedAtMillis", info.fetchedAtMillis)
                    }
                )
            }
            prefs.edit().putString(PREFS_KEY_ENTRIES, root.toString()).apply()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to persist weather cache: ${e.message}")
        }
    }

    private fun loadCacheFromPrefs(prefs: SharedPreferences) {
        val raw = prefs.getString(PREFS_KEY_ENTRIES, null) ?: return
        try {
            val root = JSONObject(raw)
            val keys = root.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val obj = root.optJSONObject(k) ?: continue
                val city = obj.optString("cityName").takeIf { it.isNotBlank() } ?: continue
                val temp = obj.optDouble("temperatureC", Double.NaN)
                if (temp.isNaN()) continue
                cache[k] = WeatherInfo(
                    cityName = city,
                    temperatureC = temp,
                    windSpeed = obj.optDouble("windSpeed", 0.0),
                    weatherCode = obj.optInt("weatherCode", 0),
                    conditionDescription = obj.optString("conditionDescription", "Partly cloudy"),
                    timestamp = obj.optLong("timestamp", 0L),
                    humidityPercent = if (obj.has("humidityPercent")) obj.optInt("humidityPercent") else null,
                    apparentTempC = if (obj.has("apparentTempC")) obj.optDouble("apparentTempC") else null,
                    country = obj.optString("country").takeIf { it.isNotBlank() },
                    adminArea = obj.optString("adminArea").takeIf { it.isNotBlank() },
                    observedTime = obj.optString("observedTime").takeIf { it.isNotBlank() },
                    isCached = true,
                    fetchedAtMillis = obj.optLong("fetchedAtMillis", obj.optLong("timestamp", 0L))
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load persisted weather cache: ${e.message}")
        }
    }

    private fun httpGet(
        urlString: String,
        connectTimeoutMs: Int = 8000,
        readTimeoutMs: Int = 8000
    ): String {
        val url = URL(urlString)
        val connection = url.openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = "GET"
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.setRequestProperty("User-Agent", "AlphaAI-Android/1.0")

            val responseCode = connection.responseCode
            val stream = if (responseCode in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader()?.use(BufferedReader::readText).orEmpty()
            if (responseCode != HttpURLConnection.HTTP_OK) {
                throw IllegalStateException("Weather HTTP error $responseCode from Open-Meteo")
            }
            body
        } finally {
            connection.disconnect()
        }
    }

    fun getWeatherDescription(code: Int): String {
        return when (code) {
            0 -> "Clear sky"
            1 -> "Mainly clear"
            2 -> "Partly cloudy"
            3 -> "Overcast"
            45, 48 -> "Foggy"
            51, 53, 55 -> "Drizzle"
            56, 57 -> "Freezing drizzle"
            61, 63, 65 -> "Rain"
            66, 67 -> "Freezing rain"
            71, 73, 75, 77 -> "Snow fall"
            80, 81, 82 -> "Rain showers"
            85, 86 -> "Snow showers"
            95, 96, 99 -> "Thunderstorm"
            else -> "Partly cloudy"
        }
    }

    fun formatWeatherReply(
        info: WeatherInfo,
        userPrompt: String,
        nowMillis: Long = System.currentTimeMillis()
    ): String {
        val profile = com.example.model.SupportedLanguages.detectLanguageProfile(userPrompt)
        val locationLabel = listOfNotNull(
            info.cityName,
            info.adminArea,
            info.country
        ).distinct().joinToString(", ")
        val ageMin = ((nowMillis - info.fetchedAtMillis) / 60_000L).coerceAtLeast(0L)
        val tempStr = String.format(Locale.US, "%.1f°C", info.temperatureC)
        val feelsStr = info.apparentTempC?.let { String.format(Locale.US, "%.1f°C", it) }
        val windStr = String.format(Locale.US, "%.1f km/h", info.windSpeed)

        return when {
            profile.languageId == "ur" -> buildString {
                append(if (info.isCached) "### محفوظ شدہ موسم — $locationLabel\n" else "### براہِ راست موسم — $locationLabel\n")
                append("- **کیفیت:** ${info.conditionDescription}\n")
                append("- **درجہ حرارت:** $tempStr\n")
                if (feelsStr != null) append("- **محسوس درجہ حرارت:** $feelsStr\n")
                if (info.humidityPercent != null) append("- **نمی:** ${info.humidityPercent}%\n")
                append("- **ہوا:** $windStr\n")
                if (!info.observedTime.isNullOrBlank()) append("- **وقت:** ${info.observedTime}\n")
                append(
                    if (info.isCached) {
                        "- **حیثیت:** Cached (مقامی محفوظ شدہ ڈیٹا، ~$ageMin منٹ پہلے — لائیو سروس دستیاب نہیں)"
                    } else {
                        "- **حیثیت:** Success • **ذریعہ:** Open-Meteo"
                    }
                )
            }
            profile.languageId == "ur-roman" || profile.languageId == "ur-en" -> buildString {
                append(if (info.isCached) "### Cached Mausam — $locationLabel\n" else "### Live Mausam — $locationLabel\n")
                append("- **Halat:** ${info.conditionDescription}\n")
                append("- **Temperature:** $tempStr\n")
                if (feelsStr != null) append("- **Feels Like:** $feelsStr\n")
                if (info.humidityPercent != null) append("- **Nami (Humidity):** ${info.humidityPercent}%\n")
                append("- **Hawa:** $windStr\n")
                if (!info.observedTime.isNullOrBlank()) append("- **Observed:** ${info.observedTime}\n")
                append(
                    if (info.isCached) {
                        "- **Status:** Cached (~$ageMin min pehle save hua — live Open-Meteo abhi reachable nahi)"
                    } else {
                        "- **Status:** Success • **Source:** Open-Meteo (Direct Tool)"
                    }
                )
            }
            profile.languageId == "ps" && !profile.isRomanized -> buildString {
                append(if (info.isCached) "### خوندي شوې هوا — $locationLabel\n" else "### ژوندۍ هوا — $locationLabel\n")
                append("- **حالت:** ${info.conditionDescription}\n")
                append("- **تودوخه:** $tempStr\n")
                if (feelsStr != null) append("- **احساسېدونکې تودوخه:** $feelsStr\n")
                if (info.humidityPercent != null) append("- **رطوبت:** ${info.humidityPercent}%\n")
                append("- **باد:** $windStr\n")
                if (!info.observedTime.isNullOrBlank()) append("- **وخت:** ${info.observedTime}\n")
                append(
                    if (info.isCached) {
                        "- **حالت:** Cached (~$ageMin دقیقې مخکې خوندي شوی — ژوندی API اوس مهال نشته)"
                    } else {
                        "- **حالت:** Success • **سرچینه:** Open-Meteo"
                    }
                )
            }
            profile.languageId == "ps" && profile.isRomanized -> buildString {
                append(if (info.isCached) "### Cached Hawa — $locationLabel\n" else "### Live Hawa — $locationLabel\n")
                append("- **Halat:** ${info.conditionDescription}\n")
                append("- **Temperature:** $tempStr\n")
                if (feelsStr != null) append("- **Feels Like:** $feelsStr\n")
                if (info.humidityPercent != null) append("- **Humidity:** ${info.humidityPercent}%\n")
                append("- **Bad:** $windStr\n")
                append(
                    if (info.isCached) {
                        "- **Status:** Cached (~$ageMin min makhke save shaway)"
                    } else {
                        "- **Status:** Success • **Source:** Open-Meteo"
                    }
                )
            }
            else -> buildString {
                append(if (info.isCached) "### Cached Weather — $locationLabel\n" else "### Live Weather — $locationLabel\n")
                append("- **Condition:** ${info.conditionDescription}\n")
                append("- **Temperature:** $tempStr\n")
                if (feelsStr != null) append("- **Feels Like:** $feelsStr\n")
                if (info.humidityPercent != null) append("- **Humidity:** ${info.humidityPercent}%\n")
                append("- **Wind:** $windStr\n")
                if (!info.observedTime.isNullOrBlank()) append("- **Observed:** ${info.observedTime}\n")
                append(
                    if (info.isCached) {
                        "- **Status:** Cached (saved ~$ageMin min ago, within 15-minute freshness window — live Open-Meteo unavailable)."
                    } else {
                        "- **Status:** Success • **Source:** Open-Meteo Free Weather API"
                    }
                )
            }
        }
    }

    fun formatWeatherUnavailableReply(city: String, reason: String, userPrompt: String): String {
        val profile = com.example.model.SupportedLanguages.detectLanguageProfile(userPrompt)
        return when {
            profile.languageId == "ur" ->
                "### موسم دستیاب نہیں ($city)\n$reason\n\nبراہِ کرم شہر کا نام اور انٹرنیٹ کنکشن چیک کر کے دوبارہ کوشش کریں۔"
            profile.languageId == "ur-roman" || profile.languageId == "ur-en" ->
                "### Mausam Unavailable ($city)\n$reason\n\nShehar ka naam aur internet connection check kar ke dobara koshish karein."
            profile.languageId == "ps" && !profile.isRomanized ->
                "### د هوا مالومات نشته ($city)\n$reason\n\nمهرباني وکړئ د ښار نوم او انټرنېټ وګورئ او بیا هڅه وکړئ."
            else ->
                "### Weather Unavailable ($city)\n$reason\n\nPlease check the city name and internet connection, then try again."
        }
    }
}
