package com.example.data.network

import android.util.Log
import com.example.model.WeatherInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class WeatherEndpointConfig(
    val geocodingApiBaseUrl: String = "https://geocoding-api.open-meteo.com/v1/search",
    val forecastApiBaseUrl: String = "https://api.open-meteo.com/v1/forecast",
    val connectTimeoutMs: Int = 8000,
    val readTimeoutMs: Int = 8000
)

object WeatherService {
    private const val TAG = "WeatherService"

    suspend fun fetchWeather(
        cityName: String = "Islamabad",
        config: WeatherEndpointConfig = WeatherEndpointConfig()
    ): Result<WeatherInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val encodedCity = URLEncoder.encode(cityName.trim(), "UTF-8")
            val geocodingUrl = "${config.geocodingApiBaseUrl.trimEnd('/')}?name=$encodedCity&count=1&language=en&format=json"

            val geoJson = httpGet(geocodingUrl, config.connectTimeoutMs, config.readTimeoutMs)
            val geoObj = JSONObject(geoJson)
            val results = geoObj.optJSONArray("results")

            val (lat, lon, resolvedName) = if (results != null && results.length() > 0) {
                val first = results.getJSONObject(0)
                Triple(
                    first.getDouble("latitude"),
                    first.getDouble("longitude"),
                    first.optString("name", cityName)
                )
            } else {
                // Default coordinates (e.g. Islamabad, Pakistan) if city lookup returns empty
                Triple(33.6844, 73.0479, cityName)
            }

            val weatherUrl = "${config.forecastApiBaseUrl.trimEnd('/')}?latitude=$lat&longitude=$lon&current_weather=true"
            val weatherJson = httpGet(weatherUrl, config.connectTimeoutMs, config.readTimeoutMs)
            val weatherObj = JSONObject(weatherJson)
            val current = weatherObj.getJSONObject("current_weather")

            val temp = current.getDouble("temperature")
            val wind = current.getDouble("windspeed")
            val code = current.getInt("weathercode")
            val desc = getWeatherDescription(code)

            WeatherInfo(
                cityName = resolvedName,
                temperatureC = temp,
                windSpeed = wind,
                weatherCode = code,
                conditionDescription = desc
            )
        }.onFailure { e ->
            Log.e(TAG, "Failed to fetch weather for $cityName", e)
        }
    }

    private fun httpGet(
        urlString: String,
        connectTimeoutMs: Int = 8000,
        readTimeoutMs: Int = 8000
    ): String {
        val url = URL(urlString)
        val connection = url.openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
        connection.setRequestProperty("User-Agent", "AlphaAI-Android/1.0")

        val responseCode = connection.responseCode
        if (responseCode != HttpURLConnection.HTTP_OK) {
            throw IllegalStateException("HTTP error $responseCode from $urlString")
        }

        return connection.inputStream.bufferedReader().use(BufferedReader::readText)
    }

    private fun getWeatherDescription(code: Int): String {
        return when (code) {
            0 -> "Clear sky ☀️"
            1 -> "Mainly clear 🌤️"
            2 -> "Partly cloudy ⛅"
            3 -> "Overcast ☁️"
            45, 48 -> "Foggy 🌫️"
            51, 53, 55 -> "Drizzle 🌦️"
            61, 63, 65 -> "Rain 🌧️"
            71, 73, 75 -> "Snow fall ❄️"
            80, 81, 82 -> "Rain showers 🌧️"
            95, 96, 99 -> "Thunderstorm ⛈️"
            else -> "Partly cloudy 🌤️"
        }
    }
}
