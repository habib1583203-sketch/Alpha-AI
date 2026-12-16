package com.example.data.network

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.BufferedReader
import java.io.StringReader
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
    val enablePublicSources: Boolean = true,
    val googleNewsRssBaseUrl: String = "https://news.google.com/rss/search",
    val wikipediaApiBaseUrl: String = "https://en.wikipedia.org/w/api.php",
    val hackerNewsApiBaseUrl: String = "https://hn.algolia.com/api/v1/search"
)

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

    private val TECH_QUERY_KEYWORDS = listOf(
        "android", "kotlin", "java", "python", "javascript", "typescript", "compose",
        "firebase", "github", "programming", "software", "developer", "api", "linux",
        "open source", "ai model", "llm", "framework", "sdk", "bug", "error", "release"
    )

    private val NEWS_QUERY_KEYWORDS = listOf(
        "news", "latest", "today", "recent", "breaking", "update", "updates",
        "match", "score", "election", "weather", "price", "market", "2025", "2026"
    )

    fun currentConfigFromBuild(): SearchBackendConfig = SearchBackendConfig()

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
        if (!config.enablePublicSources) {
            return@withContext WebSearchOutcome.Unconfigured(
                "Live web lookup is disabled in the current configuration."
            )
        }

        val safeCount = count.coerceIn(1, 10)
        val lower = trimmed.lowercase()
        val isNewsFocused = NEWS_QUERY_KEYWORDS.any { lower.contains(it) }
        val isTechFocused = TECH_QUERY_KEYWORDS.any { lower.contains(it) }

        val merged = mutableListOf<SearchResult>()
        val usedSources = mutableListOf<String>()
        val seenKeys = mutableSetOf<String>()
        var succeededSources = 0
        var lastError: Exception? = null

        fun addUnique(items: List<SearchResult>, label: String) {
            var addedAny = false
            for (item in items) {
                if (merged.size >= safeCount) break
                val normalizedKey = item.link.trim().lowercase()
                if (seenKeys.add(normalizedKey)) {
                    merged.add(item)
                    addedAny = true
                }
            }
            if (addedAny && label !in usedSources) {
                usedSources.add(label)
            }
        }

        // Order free keyless sources by query intent
        val newsTargetCount = if (isNewsFocused) safeCount else (safeCount / 2).coerceAtLeast(2)
        val wikiTargetCount = if (isNewsFocused) (safeCount / 2).coerceAtLeast(2) else safeCount

        if (isNewsFocused) {
            try {
                val news = executeGoogleNewsRss(trimmed, newsTargetCount, config.googleNewsRssBaseUrl)
                succeededSources++
                addUnique(news, "Google News RSS")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                Log.w(TAG, "Google News RSS lookup failed: ${e.message}")
            }
        }

        if (merged.size < safeCount) {
            try {
                val wiki = executeWikipediaSearch(trimmed, wikiTargetCount, config.wikipediaApiBaseUrl)
                succeededSources++
                addUnique(wiki, "Wikipedia")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                Log.w(TAG, "Wikipedia lookup failed: ${e.message}")
            }
        }

        if (!isNewsFocused && merged.size < safeCount) {
            try {
                val news = executeGoogleNewsRss(trimmed, newsTargetCount, config.googleNewsRssBaseUrl)
                succeededSources++
                addUnique(news, "Google News RSS")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                Log.w(TAG, "Google News RSS fallback lookup failed: ${e.message}")
            }
        }

        if ((isTechFocused || merged.size < safeCount)) {
            try {
                val hn = executeHackerNewsSearch(trimmed, (safeCount - merged.size).coerceAtLeast(2), config.hackerNewsApiBaseUrl)
                succeededSources++
                addUnique(hn, "Hacker News")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                Log.w(TAG, "Hacker News lookup failed: ${e.message}")
            }
        }

        when {
            merged.isNotEmpty() -> WebSearchOutcome.Success(
                results = merged.take(safeCount),
                providerLabel = usedSources.joinToString(" + ").ifBlank { "Public Web Sources" }
            )
            succeededSources > 0 -> WebSearchOutcome.Empty(
                reason = "No live public results were found for \"$trimmed\".",
                providerLabel = "Public Web Sources"
            )
            else -> WebSearchOutcome.Failed(
                reason = "Live web lookup couldn't reach public sources right now (${lastError?.localizedMessage ?: "network unavailable"}).",
                providerLabel = null
            )
        }
    }

    private fun executeGoogleNewsRss(
        query: String,
        limit: Int,
        baseUrl: String
    ): List<SearchResult> {
        val encodedQ = URLEncoder.encode(query, "UTF-8")
        val url = "${baseUrl.trimEnd('/')}?q=$encodedQ&hl=en-US&gl=US&ceid=US:en"
        val xml = httpGet(urlString = url, accept = "application/rss+xml, application/xml, text/xml")
        return parseGoogleNewsRss(xml, limit)
    }

    private fun executeWikipediaSearch(
        query: String,
        limit: Int,
        baseUrl: String
    ): List<SearchResult> {
        val encodedQ = URLEncoder.encode(query, "UTF-8")
        val url = "${baseUrl.trimEnd('/')}?action=query&list=search&format=json&utf8=1&srlimit=$limit&srsearch=$encodedQ"
        val json = httpGet(urlString = url, accept = "application/json")
        return parseWikipediaSearchResponse(json, limit)
    }

    private fun executeHackerNewsSearch(
        query: String,
        limit: Int,
        baseUrl: String
    ): List<SearchResult> {
        val encodedQ = URLEncoder.encode(query, "UTF-8")
        val url = "${baseUrl.trimEnd('/')}?query=$encodedQ&tags=story&hitsPerPage=$limit"
        val json = httpGet(urlString = url, accept = "application/json")
        return parseHackerNewsResponse(json, limit)
    }

    internal fun parseGoogleNewsRss(xmlStr: String, limit: Int): List<SearchResult> {
        if (xmlStr.isBlank()) return emptyList()
        val results = mutableListOf<SearchResult>()
        val factory = XmlPullParserFactory.newInstance()
        val parser = factory.newPullParser()
        parser.setInput(StringReader(xmlStr))

        var insideItem = false
        var title = ""
        var link = ""
        var pubDate: String? = null
        var source = ""
        var description = ""

        var eventType = parser.eventType
        while (eventType != XmlPullParser.END_DOCUMENT && results.size < limit) {
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    val tag = parser.name.orEmpty().lowercase()
                    if (tag == "item") {
                        insideItem = true
                        title = ""
                        link = ""
                        pubDate = null
                        source = ""
                        description = ""
                    } else if (insideItem) {
                        when (tag) {
                            "title" -> title = parser.nextText().trim()
                            "link" -> link = parser.nextText().trim()
                            "pubdate" -> pubDate = parser.nextText().trim().takeIf { it.isNotBlank() }
                            "source" -> source = parser.nextText().trim()
                            "description" -> description = cleanHtmlText(parser.nextText())
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name.orEmpty().equals("item", ignoreCase = true) && insideItem) {
                        insideItem = false
                        val cleanTitle = cleanHtmlText(title)
                        val cleanLink = link.trim()
                        val resolvedSource = source.ifBlank { extractHost(cleanLink) }
                        val snippetText = description.ifBlank { cleanTitle }
                        if (cleanTitle.isNotBlank() && cleanLink.startsWith("http")) {
                            results.add(
                                SearchResult(
                                    title = cleanTitle,
                                    snippet = snippetText.take(280),
                                    link = cleanLink,
                                    source = resolvedSource,
                                    publishedDate = pubDate
                                )
                            )
                        }
                    }
                }
            }
            eventType = parser.next()
        }
        return results
    }

    internal fun parseWikipediaSearchResponse(jsonStr: String, limit: Int): List<SearchResult> {
        val obj = JSONObject(jsonStr)
        val items = obj.optJSONObject("query")?.optJSONArray("search") ?: return emptyList()
        val results = mutableListOf<SearchResult>()
        for (i in 0 until items.length()) {
            if (results.size >= limit) break
            val item = items.optJSONObject(i) ?: continue
            val title = item.optString("title").trim()
            val pageId = item.optLong("pageid", -1L)
            val snippet = cleanHtmlText(item.optString("snippet"))
            val timestamp = item.optString("timestamp").trim().takeIf { it.isNotBlank() }
            if (title.isNotBlank() && pageId > 0L) {
                results.add(
                    SearchResult(
                        title = title,
                        snippet = snippet.ifBlank { "Wikipedia article on $title." },
                        link = "https://en.wikipedia.org/?curid=$pageId",
                        source = "Wikipedia",
                        publishedDate = timestamp
                    )
                )
            }
        }
        return results
    }

    internal fun parseHackerNewsResponse(jsonStr: String, limit: Int): List<SearchResult> {
        val obj = JSONObject(jsonStr)
        val hits = obj.optJSONArray("hits") ?: return emptyList()
        val results = mutableListOf<SearchResult>()
        for (i in 0 until hits.length()) {
            if (results.size >= limit) break
            val item = hits.optJSONObject(i) ?: continue
            val title = item.optString("title").trim()
            val objectId = item.optString("objectID").trim()
            val externalUrl = item.optString("url").trim()
            val resolvedLink = when {
                externalUrl.startsWith("http") -> externalUrl
                objectId.isNotBlank() -> "https://news.ycombinator.com/item?id=$objectId"
                else -> ""
            }
            val rawSnippet = item.optString("story_text").ifBlank {
                "Discussion on Hacker News by ${item.optString("author", "community")}."
            }
            val snippet = cleanHtmlText(rawSnippet).take(260)
            val createdAt = item.optString("created_at").trim().takeIf { it.isNotBlank() }
            if (title.isNotBlank() && resolvedLink.startsWith("http")) {
                results.add(
                    SearchResult(
                        title = title,
                        snippet = snippet,
                        link = resolvedLink,
                        source = if (externalUrl.startsWith("http")) extractHost(externalUrl) else "Hacker News",
                        publishedDate = createdAt
                    )
                )
            }
        }
        return results
    }

    private fun cleanHtmlText(raw: String): String {
        if (raw.isBlank()) return ""
        return raw
            .replace(Regex("<[^>]*>"), " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&nbsp;", " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun extractHost(urlStr: String): String {
        return try {
            URL(urlStr).host.removePrefix("www.")
        } catch (_: Exception) {
            "Web"
        }
    }

    private fun httpGet(
        urlString: String,
        accept: String
    ): String {
        val url = URL(urlString)
        val connection = url.openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.setRequestProperty("User-Agent", "AlphaAI/1.0 (Android; contact: alphaai)")
        connection.setRequestProperty("Accept", accept)

        val responseCode = connection.responseCode
        val stream = if (responseCode in 200..299) connection.inputStream else connection.errorStream
        val responseBody = stream?.bufferedReader()?.use(BufferedReader::readText).orEmpty()
        if (responseCode !in 200..299) {
            throw IllegalStateException("Search HTTP $responseCode: ${responseBody.take(180)}")
        }
        return responseBody
    }
}
