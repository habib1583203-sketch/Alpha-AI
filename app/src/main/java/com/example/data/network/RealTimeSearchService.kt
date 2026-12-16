package com.example.data.network

import android.util.Log
import com.aistudio.alphaai.phrone.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class SearchResult(
    val title: String,
    val snippet: String,
    val link: String,
    val source: String,
    val publishedDate: String? = null
)

data class SearchBackendConfig(
    val provider: String = "",
    val apiKey: String = "",
    val cseId: String = "",
    val baseUrl: String = ""
) {
    fun resolveProviderId(): String? {
        val explicit = provider.trim().lowercase()
        if (explicit.isNotBlank()) return explicit
        if (apiKey.isNotBlank() && cseId.isNotBlank()) return "google_cse"
        if (baseUrl.isNotBlank() && apiKey.isBlank()) return "searxng"
        if (apiKey.isNotBlank()) return "tavily"
        return null
    }
}

sealed interface WebSearchOutcome {
    data class Success(
        val results: List<SearchResult>,
        val providerLabel: String
    ) : WebSearchOutcome

    data class Unconfigured(val reason: String) : WebSearchOutcome
    data class Empty(val reason: String, val providerLabel: String) : WebSearchOutcome
    data class Failed(val reason: String, val providerLabel: String? = null) : WebSearchOutcome
}

object RealTimeSearchService {
    private const val TAG = "RealTimeSearchService"
    private const val CONNECT_TIMEOUT_MS = 8000
    private const val READ_TIMEOUT_MS = 10000

    private fun sanitizeSecret(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank() ||
            trimmed.equals("UNCONFIGURED", ignoreCase = true) ||
            trimmed.equals("NONE", ignoreCase = true) ||
            trimmed.startsWith("MY_", ignoreCase = true)
        ) {
            return ""
        }
        return trimmed
    }

    fun currentConfigFromBuild(): SearchBackendConfig {
        return SearchBackendConfig(
            provider = sanitizeSecret(BuildConfig.WEB_SEARCH_PROVIDER),
            apiKey = sanitizeSecret(BuildConfig.WEB_SEARCH_API_KEY),
            cseId = sanitizeSecret(BuildConfig.WEB_SEARCH_CSE_ID),
            baseUrl = sanitizeSecret(BuildConfig.WEB_SEARCH_BASE_URL)
        )
    }

    suspend fun searchWeb(
        query: String,
        count: Int = 5
    ): Result<List<SearchResult>> {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return Result.success(emptyList())

        return when (val outcome = searchWebDetailed(trimmed, count, currentConfigFromBuild())) {
            is WebSearchOutcome.Success -> Result.success(outcome.results)
            is WebSearchOutcome.Empty -> Result.success(emptyList())
            is WebSearchOutcome.Unconfigured -> Result.failure(IllegalStateException(outcome.reason))
            is WebSearchOutcome.Failed -> Result.failure(IllegalStateException(outcome.reason))
        }
    }

    suspend fun searchWebDetailed(
        query: String,
        count: Int = 5,
        config: SearchBackendConfig = currentConfigFromBuild()
    ): WebSearchOutcome = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) {
            return@withContext WebSearchOutcome.Empty("Search query was blank.", "None")
        }

        val providerId = config.resolveProviderId()
            ?: return@withContext WebSearchOutcome.Unconfigured(
                "Live web search is not configured yet. Configure WEB_SEARCH_PROVIDER + WEB_SEARCH_API_KEY (for Google CSE, Tavily, Serper, or Brave) or WEB_SEARCH_BASE_URL (for SearXNG) in AI Studio Secrets / .env."
            )

        val safeCount = count.coerceIn(1, 10)
        try {
            val (results, label) = when (providerId) {
                "google", "google_cse", "cse" -> executeGoogleCse(trimmed, safeCount, config)
                "tavily" -> executeTavily(trimmed, safeCount, config)
                "serper" -> executeSerper(trimmed, safeCount, config)
                "brave" -> executeBrave(trimmed, safeCount, config)
                "searxng" -> executeSearxng(trimmed, safeCount, config)
                else -> throw IllegalArgumentException(
                    "Unsupported WEB_SEARCH_PROVIDER '$providerId'. Supported: google_cse, tavily, serper, brave, searxng."
                )
            }

            if (results.isEmpty()) {
                WebSearchOutcome.Empty("No live web pages returned for \"$trimmed\".", label)
            } else {
                WebSearchOutcome.Success(results = results, providerLabel = label)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Real-time search failed for '$trimmed' ($providerId)", e)
            WebSearchOutcome.Failed(
                reason = e.localizedMessage ?: "Live web search failed ($providerId).",
                providerLabel = providerId
            )
        }
    }

    private fun executeGoogleCse(
        query: String,
        count: Int,
        config: SearchBackendConfig
    ): Pair<List<SearchResult>, String> {
        require(config.apiKey.isNotBlank() && config.cseId.isNotBlank()) {
            "Google Custom Search requires both WEB_SEARCH_API_KEY and WEB_SEARCH_CSE_ID."
        }
        val base = config.baseUrl.ifBlank { "https://www.googleapis.com/customsearch/v1" }.trimEnd('/')
        val encodedQ = URLEncoder.encode(query, "UTF-8")
        val encodedKey = URLEncoder.encode(config.apiKey, "UTF-8")
        val encodedCx = URLEncoder.encode(config.cseId, "UTF-8")
        val url = "$base?key=$encodedKey&cx=$encodedCx&q=$encodedQ&num=$count"
        val raw = httpRequest(urlString = url, method = "GET")
        return parseGoogleCseResponse(raw, count) to "Google Custom Search"
    }

    private fun executeTavily(
        query: String,
        count: Int,
        config: SearchBackendConfig
    ): Pair<List<SearchResult>, String> {
        require(config.apiKey.isNotBlank()) { "Tavily Search requires WEB_SEARCH_API_KEY." }
        val url = config.baseUrl.ifBlank { "https://api.tavily.com/search" }
        val payload = JSONObject().apply {
            put("api_key", config.apiKey)
            put("query", query)
            put("max_results", count)
            put("search_depth", "basic")
        }.toString()
        val raw = httpRequest(
            urlString = url,
            method = "POST",
            headers = mapOf("Content-Type" to "application/json"),
            body = payload
        )
        return parseTavilyResponse(raw, count) to "Tavily Web Search"
    }

    private fun executeSerper(
        query: String,
        count: Int,
        config: SearchBackendConfig
    ): Pair<List<SearchResult>, String> {
        require(config.apiKey.isNotBlank()) { "Serper Search requires WEB_SEARCH_API_KEY." }
        val url = config.baseUrl.ifBlank { "https://google.serper.dev/search" }
        val payload = JSONObject().apply {
            put("q", query)
            put("num", count)
        }.toString()
        val raw = httpRequest(
            urlString = url,
            method = "POST",
            headers = mapOf(
                "Content-Type" to "application/json",
                "X-API-KEY" to config.apiKey
            ),
            body = payload
        )
        return parseSerperResponse(raw, count) to "Serper Google Search"
    }

    private fun executeBrave(
        query: String,
        count: Int,
        config: SearchBackendConfig
    ): Pair<List<SearchResult>, String> {
        require(config.apiKey.isNotBlank()) { "Brave Search requires WEB_SEARCH_API_KEY." }
        val base = config.baseUrl.ifBlank { "https://api.search.brave.com/res/v1/web/search" }.trimEnd('/')
        val encodedQ = URLEncoder.encode(query, "UTF-8")
        val url = "$base?q=$encodedQ&count=$count"
        val raw = httpRequest(
            urlString = url,
            method = "GET",
            headers = mapOf(
                "Accept" to "application/json",
                "X-Subscription-Token" to config.apiKey
            )
        )
        return parseBraveResponse(raw, count) to "Brave Web Search"
    }

    private fun executeSearxng(
        query: String,
        count: Int,
        config: SearchBackendConfig
    ): Pair<List<SearchResult>, String> {
        require(config.baseUrl.isNotBlank()) { "SearXNG requires WEB_SEARCH_BASE_URL." }
        val base = config.baseUrl.trimEnd('/')
        val encodedQ = URLEncoder.encode(query, "UTF-8")
        val url = "$base/search?q=$encodedQ&format=json"
        val raw = httpRequest(
            urlString = url,
            method = "GET",
            headers = mapOf("Accept" to "application/json")
        )
        return parseSearxngResponse(raw, count) to "SearXNG"
    }

    internal fun parseGoogleCseResponse(jsonStr: String, limit: Int): List<SearchResult> {
        val obj = JSONObject(jsonStr)
        val items = obj.optJSONArray("items") ?: return emptyList()
        val results = mutableListOf<SearchResult>()
        for (i in 0 until items.length()) {
            if (results.size >= limit) break
            val item = items.optJSONObject(i) ?: continue
            val title = item.optString("title").trim()
            val link = item.optString("link").trim()
            val snippet = item.optString("snippet").trim()
            val source = item.optString("displayLink").trim().ifBlank { extractHost(link) }
            val metatags = item.optJSONObject("pagemap")?.optJSONArray("metatags")?.optJSONObject(0)
            val publishedDate = metatags?.let {
                it.optString("article:published_time")
                    .ifBlank { it.optString("og:updated_time") }
                    .ifBlank { it.optString("pubdate") }
            }?.takeIf { it.isNotBlank() }

            if (title.isNotBlank() && link.startsWith("http")) {
                results.add(SearchResult(title, snippet, link, source, publishedDate))
            }
        }
        return results
    }

    internal fun parseTavilyResponse(jsonStr: String, limit: Int): List<SearchResult> {
        val obj = JSONObject(jsonStr)
        val items = obj.optJSONArray("results") ?: return emptyList()
        val results = mutableListOf<SearchResult>()
        for (i in 0 until items.length()) {
            if (results.size >= limit) break
            val item = items.optJSONObject(i) ?: continue
            val title = item.optString("title").trim()
            val link = item.optString("url").trim()
            val snippet = item.optString("content").trim()
            val publishedDate = item.optString("published_date").trim().takeIf { it.isNotBlank() }
            if (title.isNotBlank() && link.startsWith("http")) {
                results.add(SearchResult(title, snippet, link, extractHost(link), publishedDate))
            }
        }
        return results
    }

    internal fun parseSerperResponse(jsonStr: String, limit: Int): List<SearchResult> {
        val obj = JSONObject(jsonStr)
        val organic = obj.optJSONArray("organic") ?: return emptyList()
        val results = mutableListOf<SearchResult>()
        for (i in 0 until organic.length()) {
            if (results.size >= limit) break
            val item = organic.optJSONObject(i) ?: continue
            val title = item.optString("title").trim()
            val link = item.optString("link").trim()
            val snippet = item.optString("snippet").trim()
            val publishedDate = item.optString("date").trim().takeIf { it.isNotBlank() }
            if (title.isNotBlank() && link.startsWith("http")) {
                results.add(SearchResult(title, snippet, link, extractHost(link), publishedDate))
            }
        }
        return results
    }

    internal fun parseBraveResponse(jsonStr: String, limit: Int): List<SearchResult> {
        val obj = JSONObject(jsonStr)
        val items = obj.optJSONObject("web")?.optJSONArray("results") ?: return emptyList()
        val results = mutableListOf<SearchResult>()
        for (i in 0 until items.length()) {
            if (results.size >= limit) break
            val item = items.optJSONObject(i) ?: continue
            val title = item.optString("title").trim()
            val link = item.optString("url").trim()
            val snippet = item.optString("description").trim()
            val publishedDate = item.optString("page_age").trim()
                .ifBlank { item.optString("age").trim() }
                .takeIf { it.isNotBlank() }
            if (title.isNotBlank() && link.startsWith("http")) {
                results.add(SearchResult(title, snippet, link, extractHost(link), publishedDate))
            }
        }
        return results
    }

    internal fun parseSearxngResponse(jsonStr: String, limit: Int): List<SearchResult> {
        val obj = JSONObject(jsonStr)
        val items = obj.optJSONArray("results") ?: return emptyList()
        val results = mutableListOf<SearchResult>()
        for (i in 0 until items.length()) {
            if (results.size >= limit) break
            val item = items.optJSONObject(i) ?: continue
            val title = item.optString("title").trim()
            val link = item.optString("url").trim()
            val snippet = item.optString("content").trim()
            val publishedDate = item.optString("publishedDate").trim()
                .ifBlank { item.optString("pubdate").trim() }
                .takeIf { it.isNotBlank() }
            val source = item.optJSONArray("engines")?.optString(0)?.takeIf { it.isNotBlank() }
                ?: extractHost(link)
            if (title.isNotBlank() && link.startsWith("http")) {
                results.add(SearchResult(title, snippet, link, source, publishedDate))
            }
        }
        return results
    }

    private fun extractHost(urlStr: String): String {
        return try {
            URL(urlStr).host.removePrefix("www.")
        } catch (_: Exception) {
            "Web"
        }
    }

    private fun httpRequest(
        urlString: String,
        method: String,
        headers: Map<String, String> = emptyMap(),
        body: String? = null
    ): String {
        val url = URL(urlString)
        val connection = url.openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.setRequestProperty("User-Agent", "AlphaAI/1.0 Android")
        headers.forEach { (k, v) -> connection.setRequestProperty(k, v) }

        if (body != null) {
            connection.doOutput = true
            OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { it.write(body) }
        }

        val responseCode = connection.responseCode
        val stream = if (responseCode in 200..299) {
            connection.inputStream
        } else {
            connection.errorStream
        }
        val responseBody = stream?.bufferedReader()?.use(BufferedReader::readText).orEmpty()
        if (responseCode !in 200..299) {
            throw IllegalStateException("Search API HTTP $responseCode: ${responseBody.take(200)}")
        }
        return responseBody
    }
}
