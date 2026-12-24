package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.data.network.RealPhotoSearchOutcome
import com.example.data.network.RealTimeSearchService
import com.example.data.network.SearchBackendConfig
import com.example.data.network.WebSearchOutcome
import com.example.data.network.WorkerAuthTokenProvider
import com.example.data.network.WorkerAuthTokenResult
import com.example.data.network.WorkerAuthTokens
import com.example.data.network.WorkerImageSearchResponse
import com.example.data.network.WorkerProxyConfig
import com.example.data.network.WorkerProxyService
import com.example.util.CreativeStudioMode
import com.example.util.CreativeStudioOutcome
import com.example.util.CreativeStudioService
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

import android.util.Base64
import com.example.data.network.WorkerImageGenerationResponse
import java.io.File

private class FakeWorkerAuthTokenProvider(
    var signedIn: Boolean = true,
    var simulateStandardTokenOnly: Boolean = false
) : WorkerAuthTokenProvider {
    val calls = mutableListOf<Triple<Boolean, Boolean, Boolean>>()
    private val seq = AtomicInteger(0)

    override fun isUserSignedIn(): Boolean = signedIn

    override suspend fun acquireTokens(
        forceRefreshIdToken: Boolean,
        preferLimitedUseAppCheck: Boolean,
        requireLimitedUseAppCheck: Boolean
    ): WorkerAuthTokenResult {
        calls.add(Triple(forceRefreshIdToken, preferLimitedUseAppCheck, requireLimitedUseAppCheck))
        if (!signedIn) {
            return WorkerAuthTokenResult.NotSignedIn("Sign in required.")
        }
        if (simulateStandardTokenOnly && requireLimitedUseAppCheck) {
            return WorkerAuthTokenResult.TokenError(
                "Limited-use Firebase App Check token unavailable; refusing standard fallback."
            )
        }
        val n = seq.incrementAndGet()
        val idSuffix = if (forceRefreshIdToken) "refreshed_$n" else "std_$n"
        val useLimited = !simulateStandardTokenOnly && (requireLimitedUseAppCheck || preferLimitedUseAppCheck)
        val appCheckPrefix = if (useLimited) "limited_jti_$n" else "appcheck_$n"
        return WorkerAuthTokenResult.Available(
            WorkerAuthTokens(
                firebaseIdToken = "id_tok_$idSuffix",
                appCheckToken = appCheckPrefix,
                isLimitedUseAppCheck = useLimited
            )
        )
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class WorkerProxyIntegrationTest {

    private var server: HttpServer? = null

    @Before
    fun setUp() {
        RealTimeSearchService.clearCache()
        RealTimeSearchService.resetWorkerClientForTesting()
        CreativeStudioService.resetWorkerClientForTesting()
        WorkerProxyService.resetQuotaSnapshotForTesting()
    }

    @After
    fun tearDown() {
        RealTimeSearchService.clearCache()
        RealTimeSearchService.resetWorkerClientForTesting()
        CreativeStudioService.resetWorkerClientForTesting()
        WorkerProxyService.resetQuotaSnapshotForTesting()
        server?.stop(0)
        server = null
    }

    private fun startServer(handler: (HttpExchange) -> Unit): String {
        val httpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        httpServer.createContext("/") { exchange ->
            handler(exchange)
        }
        httpServer.start()
        server = httpServer
        return "http://127.0.0.1:${httpServer.address.port}"
    }

    private fun sendJson(
        exchange: HttpExchange,
        status: Int,
        body: String,
        headers: Map<String, String> = emptyMap()
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
        headers.forEach { (k, v) -> exchange.responseHeaders.set(k, v) }
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    @Test
    fun workerConfigRejectsInsecureNonHttpsUrlInProduction() {
        assertFalse(WorkerProxyConfig.isValidConfiguredUrl("http://worker.example.com", allowLoopbackForTesting = false))
        assertFalse(WorkerProxyConfig.isValidConfiguredUrl("", allowLoopbackForTesting = false))
        assertTrue(WorkerProxyConfig.isValidConfiguredUrl("https://alpha-worker.example.workers.dev/", allowLoopbackForTesting = false))
        assertTrue(WorkerProxyConfig.isValidConfiguredUrl("http://127.0.0.1:8787", allowLoopbackForTesting = true))
        assertEquals("https://alpha.workers.dev", WorkerProxyConfig.normalizeBaseUrl("\"https://alpha.workers.dev/\""))
    }

    @Test
    fun workerSearchSendsAuthHeadersOmitsOriginAndUpdatesQuota() = runBlocking {
        var capturedAuth: String? = null
        var capturedAppCheck: String? = null
        var capturedOrigin: String? = null
        var capturedBody = ""

        val baseUrl = startServer { ex ->
            capturedAuth = ex.requestHeaders.getFirst("Authorization")
            capturedAppCheck = ex.requestHeaders.getFirst("X-Firebase-AppCheck")
            capturedOrigin = ex.requestHeaders.getFirst("Origin")
            capturedBody = ex.requestBody.bufferedReader().readText()

            sendJson(
                ex,
                200,
                """
                {
                  "provider": "exa",
                  "fallbackUsed": false,
                  "results": [
                    {
                      "title": "Pakistan Cricket Schedule 2026",
                      "url": "https://example.org/cricket-2026",
                      "snippet": "Official series dates and venues.",
                      "publishedDate": "2026-04-01"
                    }
                  ]
                }
                """.trimIndent(),
                headers = mapOf("X-Alpha-Remaining-Quota" to "14")
            )
        }

        val tokenProvider = FakeWorkerAuthTokenProvider(signedIn = true)
        RealTimeSearchService.setWorkerClientForTesting(
            config = WorkerProxyConfig(baseUrl = baseUrl, allowLoopbackForTesting = true),
            tokenProvider = tokenProvider
        )

        val outcome = RealTimeSearchService.searchWebDetailed(
            query = "Pakistan cricket schedule 2026",
            count = 3,
            config = SearchBackendConfig(enablePublicSources = false)
        )

        assertTrue(outcome is WebSearchOutcome.Success)
        val success = outcome as WebSearchOutcome.Success
        assertEquals("Exa (Alpha Worker)", success.providerLabel)
        assertEquals(1, success.results.size)
        assertEquals("https://example.org/cricket-2026", success.results[0].link)

        assertEquals("Bearer id_tok_std_1", capturedAuth)
        assertEquals("appcheck_1", capturedAppCheck)
        assertNull("Android client must NOT send Origin header", capturedOrigin)
        val reqJson = JSONObject(capturedBody)
        assertEquals("Pakistan cricket schedule 2026", reqJson.getString("query"))
        assertEquals(3, reqJson.getInt("maxResults"))
        assertEquals(setOf("query", "maxResults"), reqJson.keys().asSequence().toSet())

        assertEquals(14, WorkerProxyService.quotaSnapshot.value.searchRemaining)
    }

    @Test
    fun workerSearchPropagatesTavilyFallbackAndQuotaExceeded() = runBlocking {
        val callCount = AtomicInteger(0)
        val baseUrl = startServer { ex ->
            val idx = callCount.incrementAndGet()
            if (idx == 1) {
                sendJson(
                    ex,
                    200,
                    """
                    {
                      "provider": "tavily",
                      "fallbackUsed": true,
                      "results": [
                        {
                          "title": "Tavily Live Briefing",
                          "url": "https://news.example.com/brief",
                          "snippet": "Fallback search summary."
                        }
                      ]
                    }
                    """.trimIndent(),
                    headers = mapOf("X-Alpha-Remaining-Quota" to "1")
                )
            } else {
                sendJson(
                    ex,
                    429,
                    """{"error":"daily_quota_exceeded"}""",
                    headers = mapOf(
                        "Retry-After" to "3600",
                        "X-Alpha-Remaining-Quota" to "0"
                    )
                )
            }
        }

        val tokenProvider = FakeWorkerAuthTokenProvider(signedIn = true)
        RealTimeSearchService.setWorkerClientForTesting(
            config = WorkerProxyConfig(baseUrl = baseUrl, allowLoopbackForTesting = true),
            tokenProvider = tokenProvider
        )

        val first = RealTimeSearchService.searchWebDetailed("tavily test", 4, SearchBackendConfig(enablePublicSources = true))
        assertTrue(first is WebSearchOutcome.Success)
        assertEquals("Tavily (Alpha Worker)", (first as WebSearchOutcome.Success).providerLabel)
        assertEquals(1, WorkerProxyService.quotaSnapshot.value.searchRemaining)

        val second = RealTimeSearchService.searchWebDetailed("quota test", 4, SearchBackendConfig(enablePublicSources = true))
        assertTrue(second is WebSearchOutcome.Failed)
        val failed = second as WebSearchOutcome.Failed
        assertTrue(failed.reason.contains("quota", ignoreCase = true))
        assertTrue(failed.reason.contains("3600"))
        assertEquals(0, WorkerProxyService.quotaSnapshot.value.searchRemaining)
        assertEquals(2, callCount.get())
    }

    @Test
    fun workerSearchRetriesOnceOn401WithRefreshedIdAndFreshAppCheckToken() = runBlocking {
        val seenHeaders = mutableListOf<Pair<String?, String?>>()
        val baseUrl = startServer { ex ->
            seenHeaders.add(
                ex.requestHeaders.getFirst("Authorization") to ex.requestHeaders.getFirst("X-Firebase-AppCheck")
            )
            if (seenHeaders.size == 1) {
                sendJson(ex, 401, """{"error":"invalid_auth_token"}""")
            } else {
                sendJson(
                    ex,
                    200,
                    """{"provider":"exa","fallbackUsed":false,"results":[{"title":"Refreshed","url":"https://example.org/ok","snippet":"Ok"}]}"""
                )
            }
        }

        val tokenProvider = FakeWorkerAuthTokenProvider(signedIn = true)
        RealTimeSearchService.setWorkerClientForTesting(
            config = WorkerProxyConfig(baseUrl = baseUrl, allowLoopbackForTesting = true),
            tokenProvider = tokenProvider
        )

        val outcome = RealTimeSearchService.searchWebDetailed("retry auth", 2, SearchBackendConfig(enablePublicSources = false))
        assertTrue(outcome is WebSearchOutcome.Success)
        assertEquals(2, seenHeaders.size)
        assertNotEquals(seenHeaders[0].first, seenHeaders[1].first)
        assertNotEquals(seenHeaders[0].second, seenHeaders[1].second)
        assertFalse(tokenProvider.calls[0].first)
        assertTrue(tokenProvider.calls[1].first)
    }

    @Test
    fun workerImageSearchUsesLimitedUseTokenParsesAttributionAndDoesNotRetryReplayDetected() = runBlocking {
        val requests = AtomicInteger(0)
        val baseUrl = startServer { ex ->
            val n = requests.incrementAndGet()
            if (n == 1) {
                sendJson(
                    ex,
                    200,
                    """
                    {
                      "provider": "wikimedia",
                      "results": [
                        {
                          "title": "K2 Mountain Peak",
                          "imageUrl": "https://upload.wikimedia.org/k2.jpg",
                          "pageUrl": "https://commons.wikimedia.org/wiki/File:K2.jpg",
                          "width": 720,
                          "height": 480,
                          "mimeType": "image/jpeg",
                          "attribution": {
                            "author": "Jane Photographer",
                            "licenseShortName": "CC BY-SA 4.0",
                            "attributionRequired": true
                          }
                        }
                      ]
                    }
                    """.trimIndent(),
                    headers = mapOf("X-Alpha-Remaining-Quota" to "7")
                )
            } else {
                sendJson(ex, 403, """{"error":"replay_detected"}""")
            }
        }

        val tokenProvider = FakeWorkerAuthTokenProvider(signedIn = true)
        val cfg = WorkerProxyConfig(baseUrl = baseUrl, allowLoopbackForTesting = true)
        RealTimeSearchService.setWorkerClientForTesting(config = cfg, tokenProvider = tokenProvider)

        val photoOutcome = RealTimeSearchService.searchRealPhotographs(
            query = "find a real photo of K2 mountain",
            limit = 4,
            config = SearchBackendConfig(enablePublicSources = false)
        )
        assertTrue(photoOutcome is RealPhotoSearchOutcome.Success)
        val success = photoOutcome as RealPhotoSearchOutcome.Success
        assertEquals(1, success.photos.size)
        assertEquals("https://upload.wikimedia.org/k2.jpg", success.photos[0].imageUrl)
        assertEquals("https://commons.wikimedia.org/wiki/File:K2.jpg", success.photos[0].pageUrl)
        assertEquals("Jane Photographer", success.photos[0].artist)
        assertEquals("CC BY-SA 4.0", success.photos[0].license)
        assertTrue("Image search must request limited-use App Check token", tokenProvider.calls[0].second)
        assertTrue("Image search must require limited-use App Check token", tokenProvider.calls[0].third)
        assertEquals(7, WorkerProxyService.quotaSnapshot.value.imageSearchRemaining)

        // Second call hits 403 replay_detected and must NOT auto-retry
        val replayResp = WorkerProxyService.searchImages("K2 mountain", 4, cfg, tokenProvider)
        assertTrue(replayResp is WorkerImageSearchResponse.AppCheckFailed)
        assertTrue((replayResp as WorkerImageSearchResponse.AppCheckFailed).isReplayDetected)
        assertEquals(2, requests.get())
    }

    @Test
    fun workerImageGenerationPrepSendsAllowlistedPayloadAndHandles501Disabled() = runBlocking {
        var capturedPath = ""
        var capturedBody = ""
        val baseUrl = startServer { ex ->
            capturedPath = ex.requestURI.path
            capturedBody = ex.requestBody.bufferedReader().readText()
            sendJson(
                ex,
                501,
                """
                {
                  "error": "not_implemented",
                  "status": "disabled",
                  "message": "Request verified, allowlisted, and rate-limited; image generation is disabled and no quota was consumed."
                }
                """.trimIndent()
            )
        }

        val app = ApplicationProvider.getApplicationContext<Application>()
        val tokenProvider = FakeWorkerAuthTokenProvider(signedIn = true)
        val outcome = CreativeStudioService.requestWorkerImageGeneration(
            context = app,
            userId = "uid_123",
            userPrompt = "Golden crescent moon above Karakoram peaks",
            mode = CreativeStudioMode.IMAGE_GENERATION,
            aspectRatio = "16:9",
            config = WorkerProxyConfig(baseUrl = baseUrl, allowLoopbackForTesting = true),
            tokenProvider = tokenProvider
        )

        assertEquals("/v1/proxy/image", capturedPath)
        val reqJson = JSONObject(capturedBody)
        assertEquals(setOf("prompt", "aspectRatio"), reqJson.keys().asSequence().toSet())
        assertEquals("16:9", reqJson.getString("aspectRatio"))
        assertTrue(tokenProvider.calls[0].second) // preferLimitedUseAppCheck = true
        assertTrue(tokenProvider.calls[0].third)  // requireLimitedUseAppCheck = true

        assertTrue(outcome is CreativeStudioOutcome.Failed)
        val failed = outcome as CreativeStudioOutcome.Failed
        assertFalse(failed.mayRequireBlazeBilling)
        assertTrue(failed.reason.contains("disabled", ignoreCase = true))
    }

    @Test
    fun protectedImageEndpointsRefuseStandardAppCheckTokenFallback() = runBlocking {
        val networkHits = AtomicInteger(0)
        val baseUrl = startServer { ex ->
            networkHits.incrementAndGet()
            sendJson(ex, 200, """{"results":[]}""")
        }
        val cfg = WorkerProxyConfig(baseUrl = baseUrl, allowLoopbackForTesting = true)

        // 1. Token provider refuses standard token fallback when limited-use fails
        val limitedMissingProvider = FakeWorkerAuthTokenProvider(
            signedIn = true,
            simulateStandardTokenOnly = true
        )
        val imgSearchRes = WorkerProxyService.searchImages("nanga parbat", 2, cfg, limitedMissingProvider)
        assertTrue(imgSearchRes is WorkerImageSearchResponse.AppCheckFailed)
        assertFalse((imgSearchRes as WorkerImageSearchResponse.AppCheckFailed).isReplayDetected)

        val imgGenRes = WorkerProxyService.requestImageGeneration("mountain aurora", "1:1", cfg, limitedMissingProvider)
        assertTrue(imgGenRes is WorkerImageGenerationResponse.AppCheckFailed)
        assertFalse((imgGenRes as WorkerImageGenerationResponse.AppCheckFailed).isReplayDetected)

        // 2. Defense-in-depth inside WorkerProxyService rejects even a provider returning isLimitedUseAppCheck = false
        val buggyProvider = object : WorkerAuthTokenProvider {
            override fun isUserSignedIn(): Boolean = true
            override suspend fun acquireTokens(
                forceRefreshIdToken: Boolean,
                preferLimitedUseAppCheck: Boolean,
                requireLimitedUseAppCheck: Boolean
            ): WorkerAuthTokenResult = WorkerAuthTokenResult.Available(
                WorkerAuthTokens(
                    firebaseIdToken = "id_tok",
                    appCheckToken = "std_non_limited_tok",
                    isLimitedUseAppCheck = false
                )
            )
        }
        val defenseSearchRes = WorkerProxyService.searchImages("k2", 2, cfg, buggyProvider)
        assertTrue(defenseSearchRes is WorkerImageSearchResponse.AppCheckFailed)
        val defenseGenRes = WorkerProxyService.requestImageGeneration("sunset", "1:1", cfg, buggyProvider)
        assertTrue(defenseGenRes is WorkerImageGenerationResponse.AppCheckFailed)

        assertEquals(0, networkHits.get())
    }

    @Test
    fun creativeStudioGenerateOrEditImageIsDisabledAndMakesZeroWorkerOrModelCalls() = runBlocking {
        val networkHits = AtomicInteger(0)
        val baseUrl = startServer { ex ->
            networkHits.incrementAndGet()
            sendJson(ex, 200, """{"provider":"cloudflare-workers-ai"}""")
        }

        val app = ApplicationProvider.getApplicationContext<Application>()
        val tokenProvider = FakeWorkerAuthTokenProvider(signedIn = true)
        CreativeStudioService.setWorkerClientForTesting(
            config = WorkerProxyConfig(baseUrl = baseUrl, allowLoopbackForTesting = true),
            tokenProvider = tokenProvider
        )

        assertFalse(CreativeStudioService.IMAGE_GENERATION_ENABLED)
        val outcome = CreativeStudioService.generateOrEditImage(
            context = app,
            userId = "uid_flux_user",
            userPrompt = "Emerald valley in Swat after rain",
            mode = CreativeStudioMode.IMAGE_GENERATION,
            sourceBitmap = null
        )
        assertTrue(outcome is CreativeStudioOutcome.Failed)
        val failed = outcome as CreativeStudioOutcome.Failed
        assertTrue(failed.reason.contains("disabled", ignoreCase = true))
        assertFalse(failed.mayRequireBlazeBilling)
        assertEquals(0, networkHits.get())
    }

    @Test
    fun workerImageAdapterRejectsCorruptPayloadsAndDoesNotRetryReplayDetected() = runBlocking {
        val sampleJpegBytes = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
            0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01
        )
        val sampleJpegB64 = Base64.encodeToString(sampleJpegBytes, Base64.NO_WRAP)
        val callIndex = AtomicInteger(0)

        val baseUrl = startServer { ex ->
            when (callIndex.incrementAndGet()) {
                1 -> sendJson(
                    ex,
                    200,
                    """
                    {
                      "provider": "cloudflare-workers-ai",
                      "model": "@cf/black-forest-labs/flux-1-schnell",
                      "mimeType": "image/jpeg",
                      "imageBase64": "$sampleJpegB64"
                    }
                    """.trimIndent(),
                    headers = mapOf("X-Alpha-Remaining-Quota" to "4")
                )
                2 -> sendJson(
                    ex,
                    200,
                    """
                    {
                      "provider": "cloudflare-workers-ai",
                      "model": "@cf/black-forest-labs/flux-1-schnell",
                      "imageBase64": "${Base64.encodeToString("not-an-image".toByteArray(), Base64.NO_WRAP)}"
                    }
                    """.trimIndent()
                )
                else -> sendJson(ex, 403, """{"error":"app_check_replay_detected"}""")
            }
        }

        val app = ApplicationProvider.getApplicationContext<Application>()
        val tokenProvider = FakeWorkerAuthTokenProvider(signedIn = true)
        val cfg = WorkerProxyConfig(baseUrl = baseUrl, allowLoopbackForTesting = true)

        val okOutcome = CreativeStudioService.requestWorkerImageGeneration(
            context = app,
            userId = "uid_flux_user",
            userPrompt = "Emerald valley in Swat after rain",
            mode = CreativeStudioMode.IMAGE_GENERATION,
            config = cfg,
            tokenProvider = tokenProvider
        )
        assertTrue(okOutcome is CreativeStudioOutcome.Success)
        val success = okOutcome as CreativeStudioOutcome.Success
        assertEquals("image/jpeg", success.mimeType)
        assertTrue(success.fileName.endsWith(".jpg"))
        assertTrue(File(success.localFilePath).exists())
        assertEquals(4, WorkerProxyService.quotaSnapshot.value.imageGenerationRemaining)

        val corruptOutcome = CreativeStudioService.requestWorkerImageGeneration(
            context = app,
            userId = "uid_flux_user",
            userPrompt = "Invalid image payload",
            mode = CreativeStudioMode.IMAGE_GENERATION,
            config = cfg,
            tokenProvider = tokenProvider
        )
        assertTrue(corruptOutcome is CreativeStudioOutcome.Failed)

        val replayOutcome = CreativeStudioService.requestWorkerImageGeneration(
            context = app,
            userId = "uid_flux_user",
            userPrompt = "Replay attempt",
            mode = CreativeStudioMode.IMAGE_GENERATION,
            config = cfg,
            tokenProvider = tokenProvider
        )
        assertTrue(replayOutcome is CreativeStudioOutcome.Failed)
        assertEquals(3, callIndex.get())
    }

    @Test
    fun signedOutUserSkipsWorkerAndPreservesPublicFallback() = runBlocking {
        val workerHits = AtomicInteger(0)
        val serverUrl = startServer { ex ->
            when (ex.requestURI.path) {
                "/v1/proxy/search" -> {
                    workerHits.incrementAndGet()
                    sendJson(ex, 500, """{"error":"unexpected_worker_call"}""")
                }
                else -> {
                    // Wikipedia fallback mock
                    sendJson(
                        ex,
                        200,
                        """{"query":{"search":[{"title":"Offline Physics","pageid":42,"snippet":"Conservation of energy"}]}}"""
                    )
                }
            }
        }

        val tokenProvider = FakeWorkerAuthTokenProvider(signedIn = false)
        RealTimeSearchService.setWorkerClientForTesting(
            config = WorkerProxyConfig(baseUrl = serverUrl, allowLoopbackForTesting = true),
            tokenProvider = tokenProvider
        )

        val outcome = RealTimeSearchService.searchWebDetailed(
            query = "conservation of energy",
            count = 2,
            config = SearchBackendConfig(
                enablePublicSources = true,
                wikipediaApiBaseUrl = "$serverUrl/w/api.php",
                googleNewsRssBaseUrl = "$serverUrl/rss",
                hackerNewsApiBaseUrl = "$serverUrl/hn"
            )
        )

        assertEquals(0, workerHits.get())
        assertTrue(outcome is WebSearchOutcome.Success)
        assertEquals(1, (outcome as WebSearchOutcome.Success).results.size)
    }
}
