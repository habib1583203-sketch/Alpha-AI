package com.example

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.example.data.network.BrowseSearchBundle
import com.example.data.network.CurrencyConversionOutcome
import com.example.data.network.DictionaryOutcome
import com.example.data.network.FunContentItem
import com.example.data.network.FunContentKind
import com.example.data.network.FunContentLanguage
import com.example.data.network.OnlineTranslationOutcome
import com.example.data.network.PollinationsImageConfig
import com.example.data.network.PollinationsImageOutcome
import com.example.data.network.PollinationsImageService
import com.example.data.network.PrayerTimesOutcome
import com.example.data.network.QuranOutcome
import com.example.data.network.RealPhotoSearchOutcome
import com.example.data.network.SearchResult
import com.example.data.network.UnitConversionResult
import com.example.data.network.WebPageContent
import com.example.data.network.WebSearchOutcome
import com.example.data.repository.ExecutionRoute
import com.example.data.repository.ExecutionStatus
import com.example.model.AdminKnowledgeRecord
import com.example.model.AdminMediaRecord
import com.example.model.AppSettings
import com.example.model.SmartPersonality
import com.example.model.WeatherInfo
import com.example.util.CreativeStudioMode
import com.example.util.CreativeStudioOutcome
import com.example.util.CreativeStudioService
import com.example.viewmodel.CapabilityServiceGateway
import com.example.viewmodel.ChatUiState
import com.example.viewmodel.ChatViewModel
import com.example.viewmodel.SettingsViewModel
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PollinationsImageProviderTest {

    private lateinit var app: Application
    private var server: HttpServer? = null
    private var baseEndpoint: String = ""

    private val validJpegBytes = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
        0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01,
        0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
        0xFF.toByte(), 0xD9.toByte()
    )

    private val validPngBytes = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        0x00, 0x00, 0x00, 0x01
    )

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        File(app.filesDir, "creative_studio").deleteRecursively()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).also {
            baseEndpoint = "http://127.0.0.1:${it.address.port}/prompt/"
            it.start()
        }
    }

    @After
    fun tearDown() {
        server?.stop(0)
        server = null
        File(app.filesDir, "creative_studio").deleteRecursively()
    }

    private fun testConfig(
        readTimeoutMs: Int = 5_000,
        callTimeoutMs: Int = 8_000
    ) = PollinationsImageConfig(
        baseEndpoint = baseEndpoint,
        connectTimeoutMs = 3_000,
        readTimeoutMs = readTimeoutMs,
        callTimeoutMs = callTimeoutMs,
        allowLoopbackForTesting = true
    )

    private fun HttpExchange.respondBytes(
        status: Int,
        contentType: String,
        body: ByteArray,
        extraHeaders: Map<String, String> = emptyMap()
    ) {
        responseHeaders.set("Content-Type", contentType)
        extraHeaders.forEach { (k, v) -> responseHeaders.set(k, v) }
        sendResponseHeaders(status, body.size.toLong())
        responseBody.use { it.write(body) }
    }

    private suspend fun awaitCondition(timeoutIterations: Int = 300, condition: () -> Boolean) {
        var guard = 0
        while (!condition() && guard < timeoutIterations) {
            Shadows.shadowOf(app.mainLooper).idle()
            delay(10)
            guard++
        }
        Shadows.shadowOf(app.mainLooper).idle()
    }

    private class FakePollinationsGateway(
        var pollinationsHandler: (String, CreativeStudioMode, Boolean) -> CreativeStudioOutcome
    ) : CapabilityServiceGateway {
        val pollinationsCalls = AtomicInteger(0)
        val geminiCalls = AtomicInteger(0)
        var lastPrompt: String? = null
        var lastDataSaving: Boolean? = null

        override fun isNetworkOnline(): Boolean = true
        override fun getCachedWeather(city: String): WeatherInfo? = null
        override suspend fun fetchWeather(city: String): Result<WeatherInfo> =
            Result.failure(IllegalStateException("unused"))
        override fun getCachedCurrency(amount: Double, from: String, to: String): CurrencyConversionOutcome? = null
        override suspend fun convertCurrency(amount: Double, from: String, to: String): CurrencyConversionOutcome =
            CurrencyConversionOutcome.Failed("unused")
        override fun convertUnit(amount: Double, from: String, to: String): Result<UnitConversionResult> =
            Result.failure(IllegalStateException("unused"))
        override fun getCachedPrayerTimes(city: String, country: String?): PrayerTimesOutcome.Cached? = null
        override suspend fun fetchPrayerTimes(city: String, country: String?): PrayerTimesOutcome =
            PrayerTimesOutcome.Failed("unused")
        override fun getCachedQuran(surahNumber: Int, ayahNumber: Int?, limitAyahs: Int): QuranOutcome.Cached? = null
        override suspend fun fetchQuranPassage(surahNumber: Int, ayahNumber: Int?, limitAyahs: Int): QuranOutcome =
            QuranOutcome.Failed("unused")
        override fun getCachedDictionary(word: String): DictionaryOutcome.Cached? = null
        override suspend fun lookupDictionary(word: String): DictionaryOutcome =
            DictionaryOutcome.Failed("unused")
        override suspend fun translateOnline(
            text: String,
            sourceLanguage: String?,
            targetLanguage: String
        ): OnlineTranslationOutcome = OnlineTranslationOutcome.Failed("unused")
        override suspend fun fetchFunContent(
            kind: FunContentKind,
            preferUrdu: Boolean,
            language: FunContentLanguage,
            allowNetwork: Boolean
        ): FunContentItem = FunContentItem(kind, "text", null, "English", "Test", false)
        override fun getCachedWebSearch(query: String, count: Int): WebSearchOutcome.Success? = null
        override suspend fun searchAndBrowseWeb(query: String, count: Int, fetchTopPages: Int): BrowseSearchBundle =
            BrowseSearchBundle(WebSearchOutcome.Unconfigured("unused"), emptyList(), emptyList())
        override suspend fun searchRealPhotographs(query: String, limit: Int): RealPhotoSearchOutcome =
            RealPhotoSearchOutcome.Empty("unused")
        override suspend fun generateOrEditImage(
            context: Context,
            userId: String,
            userPrompt: String,
            mode: CreativeStudioMode,
            sourceBitmap: Bitmap?
        ): CreativeStudioOutcome = CreativeStudioService.generateOrEditImage(
            context = context,
            userId = userId,
            userPrompt = userPrompt,
            mode = mode,
            sourceBitmap = sourceBitmap
        )
        override suspend fun generateImageWithPollinations(
            context: Context,
            userId: String,
            userPrompt: String,
            mode: CreativeStudioMode,
            dataSaving: Boolean
        ): CreativeStudioOutcome {
            pollinationsCalls.incrementAndGet()
            lastPrompt = userPrompt
            lastDataSaving = dataSaving
            return pollinationsHandler(userPrompt, mode, dataSaving)
        }
        override suspend fun generateGeminiStream(
            prompt: String,
            recentHistory: List<Pair<String, String>>,
            preferredName: String?,
            activeMemories: List<String>,
            weatherContext: WeatherInfo?,
            searchResults: List<SearchResult>,
            fetchedWebPages: List<WebPageContent>,
            searchStatusNote: String?,
            attachmentBitmap: Bitmap?,
            attachmentBytes: ByteArray?,
            attachmentMimeType: String?,
            attachmentTextContent: String?,
            attachmentName: String?,
            autoDetectLanguage: Boolean,
            preferredLanguage: String,
            publicCreatorRecords: List<AdminKnowledgeRecord>,
            publicCreatorMedia: List<AdminMediaRecord>,
            preferredPersonality: SmartPersonality,
            automationContextNote: String?,
            dataSaving: Boolean,
            onChunk: (String) -> Unit
        ): String {
            geminiCalls.incrementAndGet()
            return "unused"
        }
        override suspend fun translateWithGemini(
            text: String,
            sourceLanguageName: String?,
            targetLanguageName: String,
            dataSaving: Boolean
        ): Result<String> = Result.success(text)
    }

    @Test
    fun baseEndpoint_isCleanAndDoesNotContainExampleEkPath() {
        assertEquals("https://image.pollinations.ai/prompt/", PollinationsImageService.DEFAULT_BASE_ENDPOINT)
        assertFalse(PollinationsImageService.DEFAULT_BASE_ENDPOINT.endsWith("/ek"))
        assertFalse(PollinationsImageService.DEFAULT_BASE_ENDPOINT.contains("/ek"))
    }

    @Test
    fun buildImageUrl_encodesSpecialAndUnicodeCharactersAndValidatesBounds() {
        val rawPrompt = "golden mountain & star? #1/2 100% — پاکستا ن پښتو"
        val urlResult = PollinationsImageService.buildImageUrl(prompt = rawPrompt, width = 512, height = 512)
        assertTrue(urlResult.isSuccess)
        val url = urlResult.getOrThrow()
        assertTrue(url.startsWith("https://image.pollinations.ai/prompt/"))
        val pathPart = url.substringAfter("/prompt/").substringBefore("?")
        assertFalse(pathPart.contains(" "))
        assertFalse(pathPart.contains("&"))
        assertFalse(pathPart.contains("?"))
        assertFalse(pathPart.contains("#"))
        assertFalse(pathPart.contains("/"))
        assertTrue(pathPart.contains("%26"))
        assertTrue(pathPart.contains("%3F"))
        assertTrue(pathPart.contains("%23"))
        assertTrue(pathPart.contains("%2F"))
        assertTrue(pathPart.contains("%25"))
        assertTrue(url.contains("width=512&height=512&nologo=true&safe=true"))

        // Blank and oversized prompts rejected
        assertTrue(PollinationsImageService.buildImageUrl("   ").isFailure)
        assertTrue(PollinationsImageService.buildImageUrl("a".repeat(PollinationsImageService.MAX_PROMPT_CHARS + 1)).isFailure)

        // Plain HTTP rejected outside loopback test mode
        assertTrue(
            PollinationsImageService.buildImageUrl(
                prompt = "sunset",
                baseEndpoint = "http://image.pollinations.ai/prompt/",
                allowLoopbackForTesting = false
            ).isFailure
        )
    }

    @Test
    fun generateImage_returnsSuccessForValidJpegAndPngWithHeaders() = runBlocking {
        val capturedRawPath = AtomicReference("")
        val capturedQuery = AtomicReference("")
        server!!.createContext("/prompt/") { ex ->
            capturedRawPath.set(ex.requestURI.rawPath)
            capturedQuery.set(ex.requestURI.rawQuery ?: "")
            if (ex.requestURI.rawPath.contains("png")) {
                ex.respondBytes(200, "image/png", validPngBytes, mapOf("x-model-used" to "flux"))
            } else {
                ex.respondBytes(
                    200,
                    "image/jpeg",
                    validJpegBytes,
                    mapOf("x-model-used" to "sana", "x-cache" to "MISS")
                )
            }
        }

        val jpegOutcome = PollinationsImageService.generateImage(
            prompt = "sunset & stars",
            dataSaving = true,
            config = testConfig()
        )
        assertTrue(jpegOutcome is PollinationsImageOutcome.Success)
        val jpeg = (jpegOutcome as PollinationsImageOutcome.Success).image
        assertEquals("image/jpeg", jpeg.mimeType)
        assertEquals("jpg", jpeg.extension)
        assertEquals("sana", jpeg.modelUsed)
        assertEquals("MISS", jpeg.cacheStatus)
        assertTrue(capturedRawPath.get().contains("%26"))
        assertTrue(capturedQuery.get().contains("width=384&height=384"))

        val pngOutcome = PollinationsImageService.generateImage(
            prompt = "png logo",
            config = testConfig()
        )
        assertTrue(pngOutcome is PollinationsImageOutcome.Success)
        val png = (pngOutcome as PollinationsImageOutcome.Success).image
        assertEquals("image/png", png.mimeType)
        assertEquals("png", png.extension)
    }

    @Test
    fun generateImage_handlesHttp402And429And500Honestly() = runBlocking {
        server!!.createContext("/prompt/") { ex ->
            when {
                ex.requestURI.rawPath.contains("pay") -> ex.respondBytes(
                    402,
                    "application/json",
                    """{"error":"Payment Required"}""".toByteArray(),
                    mapOf("Retry-After" to "16")
                )
                ex.requestURI.rawPath.contains("rate") -> ex.respondBytes(
                    429,
                    "application/json",
                    """{"error":"Too Many Requests"}""".toByteArray(),
                    mapOf("Retry-After" to "30")
                )
                else -> ex.respondBytes(500, "text/plain", "Internal Error".toByteArray())
            }
        }

        val outcome402 = PollinationsImageService.generateImage("pay prompt", config = testConfig())
        assertTrue(outcome402 is PollinationsImageOutcome.PaymentOrCooldownRequired)
        val payErr = outcome402 as PollinationsImageOutcome.PaymentOrCooldownRequired
        assertEquals(402, payErr.httpStatus)
        assertEquals(16L, payErr.retryAfterSeconds)
        assertTrue(payErr.reason.contains("does not enable paid billing", ignoreCase = true))

        val outcome429 = PollinationsImageService.generateImage("rate prompt", config = testConfig())
        assertTrue(outcome429 is PollinationsImageOutcome.RateLimited)
        val rateErr = outcome429 as PollinationsImageOutcome.RateLimited
        assertEquals(429, rateErr.httpStatus)
        assertEquals(30L, rateErr.retryAfterSeconds)

        val outcome500 = PollinationsImageService.generateImage("err prompt", config = testConfig())
        assertTrue(outcome500 is PollinationsImageOutcome.Failed)
        assertEquals(500, (outcome500 as PollinationsImageOutcome.Failed).httpStatus)
    }

    @Test
    fun generateImage_rejectsNonImageContentCorruptBytesAndTimeout() = runBlocking {
        server!!.createContext("/prompt/") { ex ->
            when {
                ex.requestURI.rawPath.contains("html") ->
                    ex.respondBytes(200, "text/html", "<html>oops</html>".toByteArray())
                ex.requestURI.rawPath.contains("corrupt") ->
                    ex.respondBytes(200, "image/jpeg", "not-real-jpeg-bytes-123456".toByteArray())
                ex.requestURI.rawPath.contains("slow") -> {
                    Thread.sleep(600)
                    ex.respondBytes(200, "image/jpeg", validJpegBytes)
                }
            }
        }

        val htmlOutcome = PollinationsImageService.generateImage("html test", config = testConfig())
        assertTrue(htmlOutcome is PollinationsImageOutcome.Failed)
        assertTrue((htmlOutcome as PollinationsImageOutcome.Failed).reason.contains("non-image", ignoreCase = true))

        val corruptOutcome = PollinationsImageService.generateImage("corrupt test", config = testConfig())
        assertTrue(corruptOutcome is PollinationsImageOutcome.Failed)
        assertTrue((corruptOutcome as PollinationsImageOutcome.Failed).reason.contains("invalid or corrupted", ignoreCase = true))

        val timeoutOutcome = PollinationsImageService.generateImage(
            "slow test",
            config = testConfig(readTimeoutMs = 150, callTimeoutMs = 400)
        )
        assertTrue(timeoutOutcome is PollinationsImageOutcome.Failed)
        assertTrue((timeoutOutcome as PollinationsImageOutcome.Failed).isTimeout)
    }

    @Test
    fun creativeStudioService_savesValidPollinationsImageAndRejectsEditingModes() = runBlocking {
        server!!.createContext("/prompt/") { ex ->
            ex.respondBytes(200, "image/jpeg", validJpegBytes, mapOf("x-model-used" to "sana"))
        }

        val editOutcome = CreativeStudioService.requestPollinationsImageGeneration(
            context = app,
            userId = "u1",
            userPrompt = "change background to beach",
            mode = CreativeStudioMode.BACKGROUND_REPLACEMENT,
            config = testConfig()
        )
        assertTrue(editOutcome is CreativeStudioOutcome.Failed)
        assertTrue((editOutcome as CreativeStudioOutcome.Failed).reason.contains("text-to-image generation only", ignoreCase = true))

        val successOutcome = CreativeStudioService.requestPollinationsImageGeneration(
            context = app,
            userId = "u1",
            userPrompt = "minimal gold star logo",
            mode = CreativeStudioMode.LOGO_POSTER_BANNER,
            config = testConfig()
        )
        assertTrue(successOutcome is CreativeStudioOutcome.Success)
        val ok = successOutcome as CreativeStudioOutcome.Success
        assertEquals("image/jpeg", ok.mimeType)
        assertTrue(ok.fileName.endsWith(".jpg"))
        assertTrue(File(ok.localFilePath).exists())
        assertTrue(ok.caption.contains("Pollinations", ignoreCase = true))
        assertTrue(ok.caption.contains("sana"))
    }

    @Test
    fun settingsViewModel_persistsPollinationsToggleDefaultingFalse() = runBlocking {
        val first = SettingsViewModel(app)
        awaitCondition { !first.isInitialLoadPendingForTesting() }
        assertFalse(first.settings.value.pollinationsImageGenerationEnabled)

        first.togglePollinationsImageGeneration(true)
        awaitCondition { !first.isPersistPendingForTesting() }

        val restored = SettingsViewModel(app)
        awaitCondition { !restored.isInitialLoadPendingForTesting() }
        assertTrue(restored.settings.value.pollinationsImageGenerationEnabled)

        // Restore default false for test isolation
        restored.togglePollinationsImageGeneration(false)
        awaitCondition { !restored.isPersistPendingForTesting() }
    }

    @Test
    fun chatViewModel_pollinationsEnabledAndDisabledBehaveHonestlyWithoutInvokingGemini() = runBlocking {
        val outFile = File(app.filesDir, "creative_studio/test_img.jpg").apply {
            parentFile?.mkdirs()
            writeBytes(validJpegBytes)
        }
        val gateway = FakePollinationsGateway { prompt, mode, _ ->
            if (prompt.contains("cooldown")) {
                CreativeStudioOutcome.Failed(
                    reason = "Pollinations free anonymous quota is temporarily in cooldown (HTTP 402). Retry after 16s.",
                    mayRequireBlazeBilling = false
                )
            } else {
                CreativeStudioOutcome.Success(
                    localFilePath = outFile.absolutePath,
                    fileName = outFile.name,
                    sizeBytes = outFile.length(),
                    mode = mode,
                    caption = "Generated with Pollinations (model: sana).",
                    refinedPrompt = prompt,
                    mimeType = "image/jpeg"
                )
            }
        }
        val vm = ChatViewModel(app)
        vm.setUserId("pollinations_user_${System.nanoTime()}")
        vm.setCapabilityGatewayForTesting(gateway)
        Shadows.shadowOf(app.mainLooper).idle()
        vm.startNewConversation("Pollinations Test")
        awaitCondition { vm.currentConversationId.value != null }

        // 1. Default AppSettings() keeps Pollinations OFF and never invokes provider or Gemini
        vm.sendMessage("generate an image of a mountain", memoryEnabled = false, settings = AppSettings())
        awaitCondition {
            vm.lastExecutionRecord.value?.plan?.primaryRoute == ExecutionRoute.CREATIVE_STUDIO &&
                vm.chatUiState.value == ChatUiState.Idle
        }
        assertEquals(ExecutionStatus.UNSUPPORTED, vm.lastExecutionRecord.value!!.finalStatus)
        assertFalse(vm.lastExecutionRecord.value!!.geminiInvoked)
        assertEquals(0, gateway.pollinationsCalls.get())
        assertEquals(0, gateway.geminiCalls.get())

        // 2. Opt-in success path asks user confirmation, saves JPEG, and never calls Gemini
        val enabledSettings = AppSettings(pollinationsImageGenerationEnabled = true, dataSaving = true)
        vm.sendMessage("generate an image of a sunrise over Haripur", memoryEnabled = false, settings = enabledSettings)
        awaitCondition { vm.pendingTaskConfirmation.value != null }
        vm.approvePendingTask(vm.pendingTaskConfirmation.value!!.id)
        awaitCondition {
            vm.lastExecutionRecord.value?.finalStatus == ExecutionStatus.SUCCESS &&
                vm.chatUiState.value == ChatUiState.Idle
        }
        assertEquals(1, gateway.pollinationsCalls.get())
        assertEquals(true, gateway.lastDataSaving)
        assertEquals(0, gateway.geminiCalls.get())
        assertFalse(vm.lastExecutionRecord.value!!.geminiInvoked)
        assertFalse(vm.lastExecutionRecord.value!!.plan.requiresGemini)
        val successMsg = vm.messages.value.last { it.role == "assistant" }
        assertNotNull(successMsg.generatedImagePath)
        assertTrue(successMsg.isAiGeneratedImage)

        // 3. HTTP 402 cooldown failure does NOT set generatedImagePath and maps to QUOTA_EXCEEDED
        vm.sendMessage("generate an image of cooldown sky", memoryEnabled = false, settings = enabledSettings)
        awaitCondition { vm.pendingTaskConfirmation.value != null }
        vm.approvePendingTask(vm.pendingTaskConfirmation.value!!.id)
        awaitCondition {
            vm.lastExecutionRecord.value?.finalStatus == ExecutionStatus.QUOTA_EXCEEDED &&
                vm.chatUiState.value == ChatUiState.Idle
        }
        assertEquals(0, gateway.geminiCalls.get())
        assertFalse(vm.lastExecutionRecord.value!!.geminiInvoked)
        val failMsg = vm.messages.value.last { it.role == "assistant" }
        assertNull(failMsg.generatedImagePath)
        assertTrue(failMsg.content.contains("HTTP 402"))
    }
}
