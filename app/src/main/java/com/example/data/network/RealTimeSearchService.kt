package com.example.data.network

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class SearchResult(
    val title: String,
    val snippet: String,
    val link: String,
    val source: String
)

object RealTimeSearchService {
    private const val TAG = "RealTimeSearchService"

    suspend fun searchWeb(query: String, count: Int = 3): Result<List<SearchResult>> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmed = query.trim()
            if (trimmed.isBlank()) return@runCatching emptyList()

            // Using DuckDuckGo instant API / HTML summary search as a zero-cost, open, keyless real-time web lookup
            val encoded = URLEncoder.encode(trimmed, "UTF-8")
            val urlString = "https://api.duckduckgo.com/?q=$encoded&format=json&no_redirect=1&no_html=1"
            val jsonStr = httpGet(urlString)
            val obj = JSONObject(jsonStr)

            val results = mutableListOf<SearchResult>()

            // 1. Check RelatedTopics
            val topics = obj.optJSONArray("RelatedTopics")
            if (topics != null) {
                for (i in 0 until topics.length()) {
                    if (results.size >= count) break
                    val item = topics.optJSONObject(i) ?: continue
                    val text = item.optString("Text")
                    val firstUrl = item.optString("FirstURL")
                    if (text.isNotBlank() && firstUrl.isNotBlank()) {
                        results.add(
                            SearchResult(
                                title = text.take(60) + if (text.length > 60) "..." else "",
                                snippet = text,
                                link = firstUrl,
                                source = "DuckDuckGo Web Search"
                            )
                        )
                    }
                }
            }

            // 2. Fallback to Abstract if RelatedTopics was sparse
            if (results.isEmpty()) {
                val abstractText = obj.optString("AbstractText")
                val abstractUrl = obj.optString("AbstractURL")
                val heading = obj.optString("Heading")
                if (abstractText.isNotBlank()) {
                    results.add(
                        SearchResult(
                            title = heading.ifBlank { trimmed },
                            snippet = abstractText,
                            link = abstractUrl.ifBlank { "https://duckduckgo.com/?q=$encoded" },
                            source = "DuckDuckGo Knowledge"
                        )
                    )
                }
            }

            // 3. If still empty, return a synthetic search result pointing to web query
            if (results.isEmpty()) {
                results.add(
                SearchResult(
                        title = "Web Research: $trimmed",
                        snippet = "No instant web snippet returned directly by public open API. Answer synthesized from core AI knowledge base.",
                        link = "https://duckduckgo.com/?q=$encoded",
                        source = "Alpha AI Web Resolver"
                    )
                )
            }

            results
        }.onFailure { e ->
            Log.e(TAG, "Real-time search failed for '$query'", e)
        }
    }

    private fun httpGet(urlString: String): String {
        val url = URL(urlString)
        val connection = url.openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        connection.connectTimeout = 6000
        connection.readTimeout = 6000
        connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Android; AlphaAI)")

        val responseCode = connection.responseCode
        if (responseCode != HttpURLConnection.HTTP_OK) {
            throw IllegalStateException("HTTP error $responseCode")
        }

        return connection.inputStream.bufferedReader().use(BufferedReader::readText)
    }
}
