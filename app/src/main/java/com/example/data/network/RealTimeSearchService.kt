package com.example.data.network

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.BufferedReader
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

import com.example.model.RealPhotoSearchResult

data class SearchResult(
    val title: String,
    val snippet: String,
    val link: String,
    val source: String,
    val publishedDate: String? = null
)

data class SearchLocaleConfig(
    val languageLabel: String,
    val newsHl: String,
    val newsGl: String,
    val newsCeid: String,
    val wikipediaBaseUrl: String,
    val localeNote: String? = null
)

data class SearchBackendConfig(
    val enablePublicSources: Boolean = true,
    val googleNewsRssBaseUrl: String = "https://news.google.com/rss/search",
    val wikipediaApiBaseUrl: String = "https://en.wikipedia.org/w/api.php",
    val hackerNewsApiBaseUrl: String = "https://hn.algolia.com/api/v1/search",
    val mdnSearchApiBaseUrl: String = "https://developer.mozilla.org/api/v1/search",
    val wikimediaCommonsApiBaseUrl: String = "https://commons.wikimedia.org/w/api.php",
    val connectTimeoutMs: Int = 8000,
    val readTimeoutMs: Int = 10000,
    val newsConnectTimeoutMs: Int = 4000,
    val newsReadTimeoutMs: Int = 5000,
    val cacheTtlMs: Long = 15L * 60L * 1000L,
    val staleFallbackTtlMs: Long = 2L * 60L * 60L * 1000L
)

sealed interface WebSearchOutcome {
    data class Success(
        val results: List<SearchResult>,
        val providerLabel: String,
        val isCached: Boolean = false,
        val cachedAtMillis: Long? = null,
        val localeNote: String? = null,
        val providerFailures: List<String> = emptyList()
    ) : WebSearchOutcome

    data class Unconfigured(val reason: String) : WebSearchOutcome
    data class Empty(
        val reason: String,
        val providerLabel: String,
        val localeNote: String? = null,
        val providerFailures: List<String> = emptyList()
    ) : WebSearchOutcome
    data class Failed(
        val reason: String,
        val providerLabel: String? = null,
        val providerFailures: List<String> = emptyList()
    ) : WebSearchOutcome
}

sealed interface RealPhotoSearchOutcome {
    data class Success(
        val photos: List<RealPhotoSearchResult>,
        val providerLabel: String = "Wikimedia Commons"
    ) : RealPhotoSearchOutcome

    data class Empty(val reason: String) : RealPhotoSearchOutcome
    data class Failed(val reason: String) : RealPhotoSearchOutcome
}

data class WebPageContent(
    val url: String,
    val finalUrl: String,
    val title: String,
    val excerpt: String,
    val publishedDate: String? = null,
    val fetchedAtMillis: Long = System.currentTimeMillis(),
    val truncated: Boolean = false
)

sealed interface WebFetchOutcome {
    data class Success(val page: WebPageContent) : WebFetchOutcome
    data class Rejected(val reason: String) : WebFetchOutcome
    data class Failed(val reason: String) : WebFetchOutcome
}

data class BrowseSearchBundle(
    val searchOutcome: WebSearchOutcome,
    val fetchedPages: List<WebPageContent>,
    val fetchErrors: List<String> = emptyList()
)

object RealTimeSearchService {
    private const val TAG = "RealTimeSearchService"
    private const val CONNECT_TIMEOUT_MS = 8000
    private const val READ_TIMEOUT_MS = 10000
    private const val MAX_CACHE_ENTRIES = 50
    private const val DEFAULT_CACHE_TTL_MS = 15L * 60L * 1000L

    private data class CachedSearchEntry(
        val results: List<SearchResult>,
        val providerLabel: String,
        val cachedAtMillis: Long,
        val localeNote: String? = null
    )

    private const val PREFS_NAME = "alpha_search_cache_v1"
    private const val PREFS_KEY_ENTRIES = "entries"

    private val searchCache = java.util.concurrent.ConcurrentHashMap<String, CachedSearchEntry>()
    @Volatile
    private var persistentPrefs: SharedPreferences? = null
    @Volatile
    private var workerTokenProvider: WorkerAuthTokenProvider? = null
    @Volatile
    private var workerConfigOverrideForTesting: WorkerProxyConfig? = null

    fun initPersistentCache(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        persistentPrefs = prefs
        loadCacheFromPrefs(prefs)
    }

    fun initWorkerClient(context: Context) {
        workerTokenProvider = FirebaseWorkerAuthTokenProvider(context)
    }

    internal fun setWorkerClientForTesting(
        config: WorkerProxyConfig?,
        tokenProvider: WorkerAuthTokenProvider?
    ) {
        workerConfigOverrideForTesting = config
        workerTokenProvider = tokenProvider
    }

    internal fun resetWorkerClientForTesting() {
        workerConfigOverrideForTesting = null
        workerTokenProvider = null
    }

    fun currentWorkerConfig(): WorkerProxyConfig =
        workerConfigOverrideForTesting ?: WorkerProxyConfig.fromBuildConfig()

    fun clearCache() {
        searchCache.clear()
        persistentPrefs?.edit()?.remove(PREFS_KEY_ENTRIES)?.apply()
    }

    fun getCachedSearch(
        query: String,
        count: Int = 5,
        maxAgeMs: Long = DEFAULT_CACHE_TTL_MS,
        nowMillis: Long = System.currentTimeMillis()
    ): WebSearchOutcome.Success? {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return null
        val safeCount = count.coerceIn(1, 10)
        val cacheKey = "${trimmed.lowercase()}::$safeCount"
        val entry = searchCache[cacheKey]
            ?: searchCache.entries.firstOrNull { it.key.startsWith("${trimmed.lowercase()}::") }?.value
            ?: return null
        if (nowMillis - entry.cachedAtMillis > maxAgeMs) {
            searchCache.remove(cacheKey)
            persistCacheToPrefs()
            return null
        }
        return WebSearchOutcome.Success(
            results = entry.results.take(safeCount),
            providerLabel = "${entry.providerLabel} (Cached)",
            isCached = true,
            cachedAtMillis = entry.cachedAtMillis,
            localeNote = entry.localeNote
        )
    }

    fun formatStatusNote(outcome: WebSearchOutcome): String? = when (outcome) {
        is WebSearchOutcome.Success -> {
            val parts = buildList {
                if (outcome.isCached) {
                    add("Showing CACHED search results (${outcome.providerLabel}) because live search sources are currently unreachable.")
                }
                outcome.localeNote?.takeIf { it.isNotBlank() }?.let { add(it) }
                if (outcome.providerFailures.isNotEmpty()) {
                    add("Unavailable source(s): ${outcome.providerFailures.joinToString("; ")}.")
                }
            }
            parts.joinToString(" | ").ifBlank { null }
        }
        is WebSearchOutcome.Unconfigured -> outcome.reason
        is WebSearchOutcome.Empty -> {
            val parts = buildList {
                add(outcome.reason)
                outcome.localeNote?.takeIf { it.isNotBlank() }?.let { add(it) }
                if (outcome.providerFailures.isNotEmpty()) {
                    add("Unavailable source(s): ${outcome.providerFailures.joinToString("; ")}.")
                }
            }
            parts.joinToString(" | ").ifBlank { null }
        }
        is WebSearchOutcome.Failed -> outcome.reason
    }

    private fun classifySearchError(e: Exception): String {
        val msg = e.message.orEmpty()
        return when {
            msg.contains("503") -> "HTTP 503"
            msg.contains("429") -> "HTTP 429 rate-limited"
            msg.contains("cirrussearch-too-busy", ignoreCase = true) -> "Wikipedia search busy"
            e is java.net.SocketTimeoutException || msg.contains("timed out", ignoreCase = true) -> "timeout"
            else -> e.localizedMessage?.take(80)?.ifBlank { null } ?: e.javaClass.simpleName
        }
    }

    internal fun resolveSearchLocale(
        query: String,
        defaultWikipediaUrl: String = "https://en.wikipedia.org/w/api.php"
    ): SearchLocaleConfig {
        val hasPashtoSpecific = query.any { it in setOf('ښ', 'ږ', 'ټ', 'ډ', 'ړ', 'ڼ', 'ځ', 'څ', 'ې', 'ۍ', 'ګ') }
        val hasArabicScript = query.any { it in '\u0600'..'\u06FF' }
        val isCustomLoopback = defaultWikipediaUrl != "https://en.wikipedia.org/w/api.php"
        return when {
            hasPashtoSpecific -> SearchLocaleConfig(
                languageLabel = "Pashto",
                newsHl = "en-US",
                newsGl = "PK",
                newsCeid = "PK:en",
                wikipediaBaseUrl = if (isCustomLoopback) defaultWikipediaUrl else "https://ps.wikipedia.org/w/api.php",
                localeNote = "Pashto queries use Pashto Wikipedia when available; Google News RSS does not provide a dedicated Pashto edition, so regional Pakistan/English news feeds are used."
            )
            hasArabicScript -> SearchLocaleConfig(
                languageLabel = "Urdu",
                newsHl = "ur",
                newsGl = "PK",
                newsCeid = "PK:ur",
                wikipediaBaseUrl = if (isCustomLoopback) defaultWikipediaUrl else "https://ur.wikipedia.org/w/api.php",
                localeNote = "Using Urdu Pakistan feeds (ur.wikipedia.org & Google News Pakistan Urdu RSS) with English fallback if empty."
            )
            else -> SearchLocaleConfig(
                languageLabel = "English",
                newsHl = "en-US",
                newsGl = "US",
                newsCeid = "US:en",
                wikipediaBaseUrl = defaultWikipediaUrl,
                localeNote = null
            )
        }
    }

    private fun saveCacheEntry(cacheKey: String, entry: CachedSearchEntry) {
        if (searchCache.size >= MAX_CACHE_ENTRIES && !searchCache.containsKey(cacheKey)) {
            val oldestKey = searchCache.entries.minByOrNull { it.value.cachedAtMillis }?.key
            if (oldestKey != null) searchCache.remove(oldestKey)
        }
        searchCache[cacheKey] = entry
        persistCacheToPrefs()
    }

    private fun persistCacheToPrefs() {
        val prefs = persistentPrefs ?: return
        try {
            val root = JSONObject()
            for ((key, entry) in searchCache) {
                val arr = JSONArray()
                entry.results.forEach { res ->
                    arr.put(
                        JSONObject().apply {
                            put("title", res.title)
                            put("snippet", res.snippet)
                            put("link", res.link)
                            put("source", res.source)
                            if (res.publishedDate != null) put("publishedDate", res.publishedDate)
                        }
                    )
                }
                root.put(
                    key,
                    JSONObject().apply {
                        put("providerLabel", entry.providerLabel)
                        put("cachedAtMillis", entry.cachedAtMillis)
                        if (!entry.localeNote.isNullOrBlank()) put("localeNote", entry.localeNote)
                        put("results", arr)
                    }
                )
            }
            prefs.edit().putString(PREFS_KEY_ENTRIES, root.toString()).apply()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to persist search cache: ${e.message}")
        }
    }

    private fun loadCacheFromPrefs(prefs: SharedPreferences) {
        val raw = prefs.getString(PREFS_KEY_ENTRIES, null) ?: return
        try {
            val root = JSONObject(raw)
            val keys = root.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val obj = root.optJSONObject(key) ?: continue
                val arr = obj.optJSONArray("results") ?: continue
                val list = mutableListOf<SearchResult>()
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val title = item.optString("title").trim()
                    val link = item.optString("link").trim()
                    if (title.isBlank() || link.isBlank()) continue
                    list.add(
                        SearchResult(
                            title = title,
                            snippet = item.optString("snippet"),
                            link = link,
                            source = item.optString("source", "Web"),
                            publishedDate = item.optString("publishedDate").takeIf { it.isNotBlank() }
                        )
                    )
                }
                if (list.isNotEmpty()) {
                    searchCache[key] = CachedSearchEntry(
                        results = list,
                        providerLabel = obj.optString("providerLabel", "Public Web Sources"),
                        cachedAtMillis = obj.optLong("cachedAtMillis", 0L),
                        localeNote = obj.optString("localeNote").takeIf { it.isNotBlank() }
                    )
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load persisted search cache: ${e.message}")
        }
    }

    private val TECH_QUERY_KEYWORDS = listOf(
        "android", "kotlin", "java", "python", "javascript", "typescript", "compose",
        "firebase", "github", "programming", "software", "developer", "api", "linux",
        "open source", "ai model", "llm", "framework", "sdk", "bug", "error", "release",
        "html", "css", "rust", "dart", "swift", "php", "golang", "sql", "csharp", "c#",
        "docs", "documentation", "reference", "jetpack", "gradle", "mdn", "web api"
    )

    private val DOCS_QUERY_KEYWORDS = listOf(
        "docs", "documentation", "reference", "api guide", "manual", "specification",
        "mdn", "kotlinlang", "developer.android", "docs.python", "changelog", "migration guide"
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
        config: SearchBackendConfig = currentConfigFromBuild(),
        nowMillis: Long = System.currentTimeMillis()
    ): WebSearchOutcome = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) {
            return@withContext WebSearchOutcome.Empty("Search query was blank.", "None")
        }
        val safeCount = count.coerceIn(1, 10)
        val locale = resolveSearchLocale(trimmed, config.wikipediaApiBaseUrl)
        val workerCfg = currentWorkerConfig()
        val tokenProvider = workerTokenProvider
        val providerFailures = mutableListOf<String>()

        if (workerCfg.isConfigured && tokenProvider != null && tokenProvider.isUserSignedIn()) {
            when (val workerResp = WorkerProxyService.search(trimmed, safeCount, workerCfg, tokenProvider)) {
                is WorkerSearchResponse.Success -> {
                    if (workerResp.results.isNotEmpty()) {
                        val cacheKey = "${trimmed.lowercase()}::$safeCount"
                        saveCacheEntry(
                            cacheKey,
                            CachedSearchEntry(
                                results = workerResp.results,
                                providerLabel = workerResp.provider,
                                cachedAtMillis = nowMillis,
                                localeNote = locale.localeNote
                            )
                        )
                        return@withContext WebSearchOutcome.Success(
                            results = workerResp.results,
                            providerLabel = workerResp.provider,
                            isCached = false,
                            cachedAtMillis = null,
                            localeNote = locale.localeNote
                        )
                    }
                    if (!config.enablePublicSources) {
                        return@withContext WebSearchOutcome.Empty(
                            reason = "No live results were returned by ${workerResp.provider} for \"$trimmed\".",
                            providerLabel = workerResp.provider,
                            localeNote = locale.localeNote
                        )
                    }
                    providerFailures.add("${workerResp.provider} (0 results)")
                }
                is WorkerSearchResponse.QuotaExceeded -> {
                    return@withContext WebSearchOutcome.Failed(
                        reason = workerResp.reason,
                        providerLabel = "Alpha Worker Proxy",
                        providerFailures = listOf("Alpha Worker Proxy (${workerResp.reason})")
                    )
                }
                is WorkerSearchResponse.AuthRequired -> {
                    if (!config.enablePublicSources) {
                        return@withContext WebSearchOutcome.Failed(
                            reason = workerResp.reason,
                            providerLabel = "Alpha Worker Proxy",
                            providerFailures = listOf("Alpha Worker Auth (${workerResp.reason})")
                        )
                    }
                    providerFailures.add("Alpha Worker Auth (${workerResp.reason})")
                }
                is WorkerSearchResponse.AppCheckFailed -> {
                    if (!config.enablePublicSources) {
                        return@withContext WebSearchOutcome.Failed(
                            reason = workerResp.reason,
                            providerLabel = "Alpha Worker Proxy",
                            providerFailures = listOf("Alpha Worker App Check (${workerResp.reason})")
                        )
                    }
                    providerFailures.add("Alpha Worker App Check (${workerResp.reason})")
                }
                is WorkerSearchResponse.Unconfigured -> {
                    if (!config.enablePublicSources) {
                        return@withContext WebSearchOutcome.Unconfigured(workerResp.reason)
                    }
                    providerFailures.add("Alpha Worker (${workerResp.reason})")
                }
                is WorkerSearchResponse.Failed -> {
                    if (!config.enablePublicSources) {
                        return@withContext WebSearchOutcome.Failed(
                            reason = workerResp.reason,
                            providerLabel = "Alpha Worker Proxy",
                            providerFailures = listOf("Alpha Worker (${workerResp.reason})")
                        )
                    }
                    providerFailures.add("Alpha Worker (${workerResp.reason})")
                }
            }
        }

        if (!config.enablePublicSources) {
            return@withContext WebSearchOutcome.Unconfigured(
                "Live web lookup is disabled in the current configuration."
            )
        }

        val lower = trimmed.lowercase()
        val isNewsFocused = NEWS_QUERY_KEYWORDS.any { lower.contains(it) }
        val isTechFocused = TECH_QUERY_KEYWORDS.any { lower.contains(it) }
        val isDocsFocused = DOCS_QUERY_KEYWORDS.any { lower.contains(it) }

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

        if (isDocsFocused || isTechFocused) {
            try {
                val mdn = executeMdnDocsSearch(trimmed, (safeCount / 2).coerceAtLeast(2), config.mdnSearchApiBaseUrl, config.connectTimeoutMs, config.readTimeoutMs)
                succeededSources++
                addUnique(mdn, "MDN Web Docs")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                providerFailures.add("MDN Web Docs (${classifySearchError(e)})")
                Log.w(TAG, "MDN docs lookup failed: ${e.message}")
            }
        }

        if (isNewsFocused) {
            try {
                val news = executeGoogleNewsRss(
                    query = trimmed,
                    limit = newsTargetCount,
                    baseUrl = config.googleNewsRssBaseUrl,
                    hl = locale.newsHl,
                    gl = locale.newsGl,
                    ceid = locale.newsCeid,
                    connectTimeoutMs = config.newsConnectTimeoutMs,
                    readTimeoutMs = config.newsReadTimeoutMs
                )
                succeededSources++
                val newsLabel = when (locale.languageLabel) {
                    "Urdu" -> "Google News RSS (Urdu/PK)"
                    "Pashto" -> "Google News RSS (Pakistan/English)"
                    else -> "Google News RSS"
                }
                addUnique(news, newsLabel)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                providerFailures.add("Google News RSS (${classifySearchError(e)})")
                Log.w(TAG, "Google News RSS lookup failed: ${e.message}")
            }
        }

        if (merged.size < safeCount) {
            try {
                val wiki = executeWikipediaSearch(trimmed, wikiTargetCount, locale.wikipediaBaseUrl, config.connectTimeoutMs, config.readTimeoutMs)
                succeededSources++
                val wikiLabel = when {
                    locale.wikipediaBaseUrl.contains("ur.wikipedia.org") -> "Wikipedia (Urdu)"
                    locale.wikipediaBaseUrl.contains("ps.wikipedia.org") -> "Wikipedia (Pashto)"
                    else -> "Wikipedia"
                }
                addUnique(wiki, wikiLabel)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                providerFailures.add("Wikipedia (${classifySearchError(e)})")
                Log.w(TAG, "Wikipedia lookup failed: ${e.message}")
            }
            if (merged.size < safeCount && locale.wikipediaBaseUrl != config.wikipediaApiBaseUrl) {
                try {
                    val enWiki = executeWikipediaSearch(trimmed, wikiTargetCount, config.wikipediaApiBaseUrl, config.connectTimeoutMs, config.readTimeoutMs)
                    succeededSources++
                    addUnique(enWiki, "Wikipedia (English Fallback)")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastError = e
                    providerFailures.add("Wikipedia EN fallback (${classifySearchError(e)})")
                    Log.w(TAG, "English Wikipedia fallback failed: ${e.message}")
                }
            }
        }

        if (!isNewsFocused && merged.size < safeCount) {
            try {
                val news = executeGoogleNewsRss(
                    query = trimmed,
                    limit = newsTargetCount,
                    baseUrl = config.googleNewsRssBaseUrl,
                    hl = locale.newsHl,
                    gl = locale.newsGl,
                    ceid = locale.newsCeid,
                    connectTimeoutMs = config.newsConnectTimeoutMs,
                    readTimeoutMs = config.newsReadTimeoutMs
                )
                succeededSources++
                val newsLabel = when (locale.languageLabel) {
                    "Urdu" -> "Google News RSS (Urdu/PK)"
                    "Pashto" -> "Google News RSS (Pakistan/English)"
                    else -> "Google News RSS"
                }
                addUnique(news, newsLabel)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                providerFailures.add("Google News RSS (${classifySearchError(e)})")
                Log.w(TAG, "Google News RSS fallback lookup failed: ${e.message}")
            }
        }

        if ((isTechFocused || merged.size < safeCount)) {
            try {
                val hn = executeHackerNewsSearch(trimmed, (safeCount - merged.size).coerceAtLeast(2), config.hackerNewsApiBaseUrl, config.connectTimeoutMs, config.readTimeoutMs)
                succeededSources++
                addUnique(hn, "Hacker News")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                providerFailures.add("Hacker News (${classifySearchError(e)})")
                Log.w(TAG, "Hacker News lookup failed: ${e.message}")
            }
        }

        val cacheKey = "${trimmed.lowercase()}::$safeCount"
        when {
            merged.isNotEmpty() -> {
                val finalResults = merged.take(safeCount)
                val label = usedSources.joinToString(" + ").ifBlank { "Public Web Sources" }
                saveCacheEntry(
                    cacheKey,
                    CachedSearchEntry(
                        results = finalResults,
                        providerLabel = label,
                        cachedAtMillis = nowMillis,
                        localeNote = locale.localeNote
                    )
                )
                WebSearchOutcome.Success(
                    results = finalResults,
                    providerLabel = label,
                    isCached = false,
                    cachedAtMillis = null,
                    localeNote = locale.localeNote,
                    providerFailures = providerFailures.toList()
                )
            }
            succeededSources > 0 -> WebSearchOutcome.Empty(
                reason = "No live public results were found for \"$trimmed\".",
                providerLabel = "Public Web Sources",
                localeNote = locale.localeNote,
                providerFailures = providerFailures.toList()
            )
            else -> {
                val cached = searchCache[cacheKey]
                if (cached != null && nowMillis - cached.cachedAtMillis <= config.cacheTtlMs) {
                    WebSearchOutcome.Success(
                        results = cached.results,
                        providerLabel = "${cached.providerLabel} (Cached)",
                        isCached = true,
                        cachedAtMillis = cached.cachedAtMillis,
                        localeNote = cached.localeNote ?: locale.localeNote,
                        providerFailures = providerFailures.toList()
                    )
                } else {
                    if (cached != null) {
                        searchCache.remove(cacheKey)
                        persistCacheToPrefs()
                    }
                    val failureDetail = if (providerFailures.isNotEmpty()) {
                        providerFailures.joinToString("; ")
                    } else {
                        lastError?.localizedMessage ?: "network unavailable"
                    }
                    WebSearchOutcome.Failed(
                        reason = "Live web lookup couldn't reach public sources right now ($failureDetail) and no unexpired cache entry was available.",
                        providerLabel = null,
                        providerFailures = providerFailures.toList()
                    )
                }
            }
        }
    }

    suspend fun searchRealPhotographs(
        query: String,
        limit: Int = 4,
        config: SearchBackendConfig = currentConfigFromBuild()
    ): RealPhotoSearchOutcome = withContext(Dispatchers.IO) {
        val cleaned = cleanPhotoQuery(query)
        if (cleaned.isBlank()) {
            return@withContext RealPhotoSearchOutcome.Empty("Please describe what real photograph you want to search for.")
        }
        val safeLimit = limit.coerceIn(1, 8)
        val workerCfg = currentWorkerConfig()
        val tokenProvider = workerTokenProvider

        if (workerCfg.isConfigured && tokenProvider != null && tokenProvider.isUserSignedIn()) {
            when (val workerResp = WorkerProxyService.searchImages(cleaned, safeLimit, workerCfg, tokenProvider)) {
                is WorkerImageSearchResponse.Success -> {
                    return@withContext if (workerResp.photos.isEmpty()) {
                        RealPhotoSearchOutcome.Empty(
                            "No open-licensed authentic photographs were found via ${workerResp.provider} for \"$cleaned\"."
                        )
                    } else {
                        RealPhotoSearchOutcome.Success(
                            photos = workerResp.photos,
                            providerLabel = workerResp.provider
                        )
                    }
                }
                is WorkerImageSearchResponse.QuotaExceeded -> {
                    return@withContext RealPhotoSearchOutcome.Failed(workerResp.reason)
                }
                is WorkerImageSearchResponse.AuthRequired -> {
                    if (!config.enablePublicSources) {
                        return@withContext RealPhotoSearchOutcome.Failed(workerResp.reason)
                    }
                    Log.w(TAG, "Worker image search auth unavailable, falling back to public Wikimedia: ${workerResp.reason}")
                }
                is WorkerImageSearchResponse.AppCheckFailed -> {
                    if (!config.enablePublicSources) {
                        return@withContext RealPhotoSearchOutcome.Failed(workerResp.reason)
                    }
                    Log.w(TAG, "Worker image search App Check fallback: ${workerResp.reason}")
                }
                is WorkerImageSearchResponse.Unconfigured -> {
                    if (!config.enablePublicSources) {
                        return@withContext RealPhotoSearchOutcome.Failed(workerResp.reason)
                    }
                    Log.w(TAG, "Worker image search unconfigured, falling back to public Wikimedia: ${workerResp.reason}")
                }
                is WorkerImageSearchResponse.Failed -> {
                    if (!config.enablePublicSources) {
                        return@withContext RealPhotoSearchOutcome.Failed(workerResp.reason)
                    }
                    Log.w(TAG, "Worker image search failed, falling back to public Wikimedia: ${workerResp.reason}")
                }
            }
        }

        if (!config.enablePublicSources) {
            return@withContext RealPhotoSearchOutcome.Failed(
                "Authentic photograph search is disabled in the current configuration."
            )
        }

        return@withContext try {
            val encodedQ = URLEncoder.encode(cleaned, "UTF-8")
            val url = "${config.wikimediaCommonsApiBaseUrl.trimEnd('/')}?action=query&generator=search&gsrnamespace=6&gsrlimit=${safeLimit * 2}&gsrsearch=$encodedQ&prop=imageinfo&iiprop=url|extmetadata|mime&iiurlwidth=720&format=json&origin=*"
            val json = httpGet(urlString = url, accept = "application/json")
            val parsed = parseWikimediaCommonsPhotosResponse(json, safeLimit)
            if (parsed.isEmpty()) {
                RealPhotoSearchOutcome.Empty("No open-licensed authentic photographs were found on Wikimedia Commons for \"$cleaned\".")
            } else {
                RealPhotoSearchOutcome.Success(photos = parsed, providerLabel = "Wikimedia Commons")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Wikimedia photo search failed: ${e.message}")
            RealPhotoSearchOutcome.Failed(
                "Authentic photograph search could not reach Wikimedia Commons (${e.localizedMessage ?: "network unavailable"})."
            )
        }
    }

    internal fun cleanPhotoQuery(raw: String): String {
        return raw.trim()
            .replace(
                Regex("^(?:find|search|show|get|give me|send me|look up)\\s+(?:a\\s+|some\\s+|me\\s+)?(?:real\\s+|authentic\\s+|actual\\s+)?(?:photo|photos|photograph|photographs|picture|pictures|image|images)\\s+(?:of|for|showing|about)?\\s*", RegexOption.IGNORE_CASE),
                ""
            )
            .trim()
            .ifBlank { raw.trim() }
    }

    private fun executeGoogleNewsRss(
        query: String,
        limit: Int,
        baseUrl: String,
        hl: String = "en-US",
        gl: String = "US",
        ceid: String = "US:en",
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = READ_TIMEOUT_MS
    ): List<SearchResult> {
        val encodedQ = URLEncoder.encode(query, "UTF-8")
        val url = "${baseUrl.trimEnd('/')}?q=$encodedQ&hl=$hl&gl=$gl&ceid=$ceid"
        val xml = httpGet(urlString = url, accept = "application/rss+xml, application/xml, text/xml", connectTimeoutMs = connectTimeoutMs, readTimeoutMs = readTimeoutMs)
        return parseGoogleNewsRss(xml, limit)
    }

    private fun executeWikipediaSearch(
        query: String,
        limit: Int,
        baseUrl: String,
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = READ_TIMEOUT_MS
    ): List<SearchResult> {
        val encodedQ = URLEncoder.encode(query, "UTF-8")
        val url = "${baseUrl.trimEnd('/')}?action=query&list=search&format=json&utf8=1&srlimit=$limit&srsearch=$encodedQ"
        val json = httpGet(urlString = url, accept = "application/json", connectTimeoutMs = connectTimeoutMs, readTimeoutMs = readTimeoutMs)
        return parseWikipediaSearchResponse(json, limit, baseUrl)
    }

    private fun executeHackerNewsSearch(
        query: String,
        limit: Int,
        baseUrl: String,
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = READ_TIMEOUT_MS
    ): List<SearchResult> {
        val encodedQ = URLEncoder.encode(query, "UTF-8")
        val url = "${baseUrl.trimEnd('/')}?query=$encodedQ&tags=story&hitsPerPage=$limit"
        val json = httpGet(urlString = url, accept = "application/json", connectTimeoutMs = connectTimeoutMs, readTimeoutMs = readTimeoutMs)
        return parseHackerNewsResponse(json, limit)
    }

    private fun executeMdnDocsSearch(
        query: String,
        limit: Int,
        baseUrl: String,
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = READ_TIMEOUT_MS
    ): List<SearchResult> {
        val encodedQ = URLEncoder.encode(query, "UTF-8")
        val url = "${baseUrl.trimEnd('/')}?q=$encodedQ&locale=en-US"
        val json = httpGet(urlString = url, accept = "application/json", connectTimeoutMs = connectTimeoutMs, readTimeoutMs = readTimeoutMs)
        return parseMdnDocsResponse(json, limit)
    }

    internal fun parseMdnDocsResponse(jsonStr: String, limit: Int): List<SearchResult> {
        val obj = JSONObject(jsonStr)
        val docs = obj.optJSONArray("documents") ?: return emptyList()
        val results = mutableListOf<SearchResult>()
        for (i in 0 until docs.length()) {
            if (results.size >= limit) break
            val doc = docs.optJSONObject(i) ?: continue
            val title = doc.optString("title").trim()
            val mdnUrl = doc.optString("mdn_url").trim()
            val summary = cleanHtmlText(doc.optString("summary"))
            if (title.isNotBlank() && mdnUrl.startsWith("/")) {
                results.add(
                    SearchResult(
                        title = title,
                        snippet = summary.ifBlank { "MDN Web Docs reference for $title." }.take(260),
                        link = "https://developer.mozilla.org$mdnUrl",
                        source = "MDN Web Docs",
                        publishedDate = null
                    )
                )
            }
        }
        return results
    }

    internal fun parseWikimediaCommonsPhotosResponse(jsonStr: String, limit: Int): List<RealPhotoSearchResult> {
        val obj = JSONObject(jsonStr)
        val pagesObj = obj.optJSONObject("query")?.optJSONObject("pages") ?: return emptyList()
        val photos = mutableListOf<RealPhotoSearchResult>()
        val keys = pagesObj.keys()
        while (keys.hasNext() && photos.size < limit) {
            val key = keys.next()
            val page = pagesObj.optJSONObject(key) ?: continue
            val rawTitle = page.optString("title").removePrefix("File:").substringBeforeLast('.').trim()
            val imageInfoArr = page.optJSONArray("imageinfo") ?: continue
            val info = imageInfoArr.optJSONObject(0) ?: continue
            val mime = info.optString("mime").lowercase()
            if (mime !in setOf("image/jpeg", "image/jpg", "image/png", "image/webp")) continue

            val fullUrl = info.optString("url").trim()
            val thumbUrl = info.optString("thumburl").trim().ifBlank { fullUrl }
            val pageUrl = info.optString("descriptionurl").trim().ifBlank { fullUrl }
            if (!thumbUrl.startsWith("https://") && !fullUrl.startsWith("https://")) continue

            val meta = info.optJSONObject("extmetadata")
            val artistRaw = meta?.optJSONObject("Artist")?.optString("value").orEmpty()
            val licenseRaw = meta?.optJSONObject("LicenseShortName")?.optString("value").orEmpty()
            val artist = cleanHtmlText(artistRaw).ifBlank { "Wikimedia Commons Contributor" }.take(80)
            val license = cleanHtmlText(licenseRaw).ifBlank { "Open License" }.take(50)

            photos.add(
                RealPhotoSearchResult(
                    title = rawTitle.ifBlank { "Wikimedia Photograph" }.take(90),
                    imageUrl = fullUrl.ifBlank { thumbUrl },
                    thumbnailUrl = thumbUrl,
                    pageUrl = pageUrl,
                    artist = artist,
                    license = license,
                    source = "Wikimedia Commons"
                )
            )
        }
        return photos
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

    internal fun extractWikipediaOrigin(wikipediaBaseUrl: String): String {
        return try {
            val uri = java.net.URI(wikipediaBaseUrl.trim())
            val scheme = uri.scheme?.lowercase()?.takeIf { it == "https" || it == "http" } ?: "https"
            val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return "https://en.wikipedia.org"
            val portPart = if (uri.port > 0 && uri.port != 80 && uri.port != 443) ":${uri.port}" else ""
            "$scheme://$host$portPart"
        } catch (_: Exception) {
            "https://en.wikipedia.org"
        }
    }

    internal fun parseWikipediaSearchResponse(
        jsonStr: String,
        limit: Int,
        wikipediaBaseUrl: String = "https://en.wikipedia.org/w/api.php"
    ): List<SearchResult> {
        val obj = JSONObject(jsonStr)
        val errorObj = obj.optJSONObject("error")
        if (errorObj != null) {
            val code = errorObj.optString("code", "api_error").ifBlank { "api_error" }
            val info = errorObj.optString("info", "Wikipedia API returned an error.").ifBlank { "Wikipedia API returned an error." }
            throw IllegalStateException("Wikipedia API error ($code): $info")
        }
        if (obj.has("error") && !obj.isNull("error")) {
            val rawError = obj.optString("error", "Wikipedia API error").trim().ifBlank { "Wikipedia API error" }
            throw IllegalStateException("Wikipedia API error: $rawError")
        }
        val items = obj.optJSONObject("query")?.optJSONArray("search") ?: return emptyList()
        val origin = extractWikipediaOrigin(wikipediaBaseUrl)
        val sourceLabel = when {
            origin.contains("ur.wikipedia.org") -> "Wikipedia (Urdu)"
            origin.contains("ps.wikipedia.org") -> "Wikipedia (Pashto)"
            else -> "Wikipedia"
        }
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
                        link = "$origin/?curid=$pageId",
                        source = sourceLabel,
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

    private const val MAX_WEB_PAGE_BYTES = 512 * 1024 // 512 KB cap per page
    private const val MAX_PAGE_EXCERPT_CHARS = 5500

    private val URL_REGEX = Regex("https?://[^\\s\\)\\]>\"'`,]+", RegexOption.IGNORE_CASE)

    fun extractUrls(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        return URL_REGEX.findAll(text)
            .map { it.value.trimEnd('.', ',', ';', ':', '!', '?') }
            .distinct()
            .take(3)
            .toList()
    }

    suspend fun searchAndBrowse(
        query: String,
        count: Int = 5,
        fetchTopPages: Int = 2,
        config: SearchBackendConfig = currentConfigFromBuild(),
        allowLoopbackForTesting: Boolean = false
    ): BrowseSearchBundle = withContext(Dispatchers.IO) {
        val explicitUrls = extractUrls(query)
        val outcome = if (explicitUrls.isEmpty()) {
            searchWebDetailed(query, count, config)
        } else {
            WebSearchOutcome.Empty("Direct URL inspection requested.", "Direct URL")
        }

        val candidateUrls = mutableListOf<String>()
        candidateUrls.addAll(explicitUrls)
        if (outcome is WebSearchOutcome.Success && fetchTopPages > 0) {
            outcome.results.forEach { res ->
                val link = res.link.trim()
                val isOpaqueWrapper = link.contains("news.google.com/rss/articles", ignoreCase = true)
                val isAllowedScheme = link.startsWith("https://", ignoreCase = true) ||
                    (allowLoopbackForTesting && (link.startsWith("http://127.0.0.1") || link.startsWith("http://localhost")))
                if (isAllowedScheme && !isOpaqueWrapper && link !in candidateUrls) {
                    candidateUrls.add(link)
                }
            }
        }

        val pages = mutableListOf<WebPageContent>()
        val errors = mutableListOf<String>()
        val maxFetches = maxOf(explicitUrls.size, fetchTopPages).coerceAtMost(3)
        for (url in candidateUrls.take(maxFetches)) {
            when (val fetched = fetchWebPageContent(url, allowLoopbackForTesting = allowLoopbackForTesting)) {
                is WebFetchOutcome.Success -> pages.add(fetched.page)
                is WebFetchOutcome.Rejected -> errors.add("$url: ${fetched.reason}")
                is WebFetchOutcome.Failed -> errors.add("$url: ${fetched.reason}")
            }
        }

        BrowseSearchBundle(
            searchOutcome = outcome,
            fetchedPages = pages,
            fetchErrors = errors
        )
    }

    suspend fun fetchWebPageContent(
        urlString: String,
        allowLoopbackForTesting: Boolean = false
    ): WebFetchOutcome = withContext(Dispatchers.IO) {
        val cleaned = urlString.trim()
        if (cleaned.isBlank()) {
            return@withContext WebFetchOutcome.Rejected("URL is blank.")
        }

        var currentUrl = cleaned
        var redirects = 0
        try {
            while (redirects <= 3) {
                val parsed = try {
                    URL(currentUrl)
                } catch (_: Exception) {
                    return@withContext WebFetchOutcome.Rejected("Invalid URL format: $currentUrl")
                }

                val isAllowedLocal = allowLoopbackForTesting && parsed.host in setOf("localhost", "127.0.0.1")
                if (!parsed.protocol.equals("https", ignoreCase = true) && !isAllowedLocal) {
                    return@withContext WebFetchOutcome.Rejected("Only HTTPS URLs are permitted for live web browsing.")
                }

                if (!isAllowedLocal && isPrivateOrDisallowedHost(parsed.host)) {
                    return@withContext WebFetchOutcome.Rejected("Blocked private, loopback, or internal network address.")
                }

                val conn = parsed.openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = false
                conn.requestMethod = "GET"
                conn.connectTimeout = CONNECT_TIMEOUT_MS
                conn.readTimeout = READ_TIMEOUT_MS
                conn.setRequestProperty("User-Agent", "AlphaAI/1.0 (Android; contact: alphaai)")
                conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,text/plain,application/json")

                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location")?.trim().orEmpty()
                    conn.disconnect()
                    if (location.isBlank() || redirects >= 3) {
                        return@withContext WebFetchOutcome.Failed("Too many redirects or missing Location header.")
                    }
                    currentUrl = URL(parsed, location).toString()
                    redirects++
                    continue
                }

                if (code !in 200..299) {
                    conn.disconnect()
                    return@withContext WebFetchOutcome.Failed("HTTP $code while retrieving page.")
                }

                val contentType = conn.contentType.orEmpty().lowercase()
                val isTextual = contentType.isBlank() ||
                    contentType.contains("text/") ||
                    contentType.contains("html") ||
                    contentType.contains("xml") ||
                    contentType.contains("json")
                if (!isTextual) {
                    conn.disconnect()
                    return@withContext WebFetchOutcome.Rejected("Unsupported web content type '$contentType' (only text/HTML pages can be read).")
                }

                val rawBytes = readLimitedBytes(conn.inputStream, MAX_WEB_PAGE_BYTES + 1)
                conn.disconnect()
                val truncatedBytes = rawBytes.size > MAX_WEB_PAGE_BYTES
                val rawBody = rawBytes.copyOf(minOf(rawBytes.size, MAX_WEB_PAGE_BYTES)).toString(Charsets.UTF_8)

                val page = if (contentType.contains("html") || rawBody.contains("<html", ignoreCase = true) || rawBody.contains("<body", ignoreCase = true)) {
                    extractHtmlPageContent(cleaned, currentUrl, rawBody, truncatedBytes)
                } else {
                    val plain = rawBody.replace(Regex("\\s+"), " ").trim()
                    WebPageContent(
                        url = cleaned,
                        finalUrl = currentUrl,
                        title = extractHost(currentUrl),
                        excerpt = plain.take(MAX_PAGE_EXCERPT_CHARS),
                        publishedDate = null,
                        truncated = truncatedBytes || plain.length > MAX_PAGE_EXCERPT_CHARS
                    )
                }
                return@withContext WebFetchOutcome.Success(page)
            }
            return@withContext WebFetchOutcome.Failed("Too many redirects.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "fetchWebPageContent failed for $currentUrl: ${e.message}")
            return@withContext WebFetchOutcome.Failed(e.localizedMessage ?: "Failed to retrieve webpage.")
        }
    }

    internal fun isPrivateOrDisallowedHost(host: String): Boolean {
        val lower = host.trim().lowercase()
        if (lower.isBlank() || lower == "localhost" || lower.endsWith(".local") || lower.endsWith(".internal")) {
            return true
        }
        return try {
            val addresses = java.net.InetAddress.getAllByName(lower)
            addresses.any { addr ->
                addr.isAnyLocalAddress ||
                    addr.isLoopbackAddress ||
                    addr.isLinkLocalAddress ||
                    addr.isSiteLocalAddress ||
                    addr.isMulticastAddress ||
                    isUniqueLocalIpv6(addr)
            }
        } catch (_: Exception) {
            // If hostname cannot resolve or looks raw-numeric internal, treat conservatively only if literal IPv4/6 private
            false
        }
    }

    private fun isUniqueLocalIpv6(addr: java.net.InetAddress): Boolean {
        val bytes = addr.address
        return bytes.size == 16 && (bytes[0].toInt() and 0xFE) == 0xFC
    }

    internal fun extractHtmlPageContent(
        requestedUrl: String,
        finalUrl: String,
        html: String,
        wasByteTruncated: Boolean = false
    ): WebPageContent {
        val titleMatch = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(html)
        val rawTitle = titleMatch?.groupValues?.getOrNull(1).orEmpty()
        val cleanTitle = cleanHtmlText(rawTitle).ifBlank { extractHost(finalUrl) }

        val datePatterns = listOf(
            Regex("""<meta[^>]+property=["']article:published_time["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""<meta[^>]+name=["'](?:pubdate|publishdate|date|DC\.date\.issued)["'][^>]+content=["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""<time[^>]+datetime=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        )
        val publishedDate = datePatterns.firstNotNullOfOrNull { regex ->
            regex.find(html)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
        }

        val stripped = html
            .replace(Regex("(?is)<script[^>]*>.*?</script>"), " ")
            .replace(Regex("(?is)<style[^>]*>.*?</style>"), " ")
            .replace(Regex("(?is)<noscript[^>]*>.*?</noscript>"), " ")
            .replace(Regex("(?is)<svg[^>]*>.*?</svg>"), " ")
            .replace(Regex("(?is)<!--.*?-->"), " ")
        val bodyText = cleanHtmlText(stripped)
        val truncated = wasByteTruncated || bodyText.length > MAX_PAGE_EXCERPT_CHARS

        return WebPageContent(
            url = requestedUrl,
            finalUrl = finalUrl,
            title = cleanTitle.take(180),
            excerpt = bodyText.take(MAX_PAGE_EXCERPT_CHARS),
            publishedDate = publishedDate,
            truncated = truncated
        )
    }

    private fun readLimitedBytes(stream: java.io.InputStream, maxBytes: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        stream.use { input ->
            while (total < maxBytes) {
                val n = input.read(buf, 0, minOf(buf.size, maxBytes - total))
                if (n <= 0) break
                out.write(buf, 0, n)
                total += n
            }
        }
        return out.toByteArray()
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
        accept: String,
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = READ_TIMEOUT_MS
    ): String {
        val url = URL(urlString)
        val connection = url.openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = "GET"
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.setRequestProperty("User-Agent", "AlphaAI/1.0 (Android; contact: alphaai)")
            connection.setRequestProperty("Accept", accept)

            val responseCode = connection.responseCode
            val stream = if (responseCode in 200..299) connection.inputStream else connection.errorStream
            val responseBody = stream?.bufferedReader()?.use(BufferedReader::readText).orEmpty()
            if (responseCode !in 200..299) {
                throw IllegalStateException("Search HTTP $responseCode: ${responseBody.take(180)}")
            }
            responseBody
        } finally {
            connection.disconnect()
        }
    }
}
