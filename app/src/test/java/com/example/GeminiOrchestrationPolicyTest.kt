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
import com.example.data.network.PrayerTimesOutcome
import com.example.data.network.QuranOutcome
import com.example.data.network.RealPhotoSearchOutcome
import com.example.data.network.SearchResult
import com.example.data.network.UnitConversionResult
import com.example.data.network.WebPageContent
import com.example.data.network.WebSearchOutcome
import com.example.data.repository.AiRepository
import com.example.data.repository.AllFreeModelsUnavailableException
import com.example.data.repository.ExecutionStatus
import com.example.data.repository.GeminiFailureKind
import com.example.data.repository.GeminiModelCooldownTracker
import com.example.data.repository.GeminiModelSpec
import com.example.data.repository.GeminiOrchestrationPolicy
import com.example.model.AdminKnowledgeRecord
import com.example.model.AdminMediaRecord
import com.example.model.AppSettings
import com.example.model.SmartPersonality
import com.example.model.WeatherInfo
import com.example.util.CreativeStudioMode
import com.example.util.CreativeStudioOutcome
import com.example.viewmodel.CapabilityServiceGateway
import com.example.viewmodel.ChatUiState
import com.example.viewmodel.ChatViewModel
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GeminiOrchestrationPolicyTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        GeminiOrchestrationPolicy.resetSharedCooldownsForTesting()
    }

    @After
    fun tearDown() {
        GeminiOrchestrationPolicy.resetSharedCooldownsForTesting()
    }

    private fun quotaException(message: String): QuotaExceededException =
        QuotaExceededException::class.java
            .getDeclaredConstructor(String::class.java, Throwable::class.java)
            .apply { isAccessible = true }
            .newInstance(message, null)

    private fun serverException(message: String): ServerException =
        ServerException::class.java
            .getDeclaredConstructor(String::class.java, Throwable::class.java)
            .apply { isAccessible = true }
            .newInstance(message, null)

    private fun requestTimeoutException(message: String): RequestTimeoutException =
        RequestTimeoutException::class.java
            .getDeclaredConstructor(String::class.java, Throwable::class.java, List::class.java)
            .apply { isAccessible = true }
            .newInstance(message, null, emptyList<Content>())

    private suspend fun awaitCondition(timeoutIterations: Int = 300, condition: () -> Boolean) {
        var guard = 0
        while (!condition() && guard < timeoutIterations) {
            Shadows.shadowOf(app.mainLooper).idle()
            delay(10)
            guard++
        }
        Shadows.shadowOf(app.mainLooper).idle()
    }

    private class QuotaThrowingGateway(
        private val toThrow: Exception
    ) : CapabilityServiceGateway {
        override fun isNetworkOnline(): Boolean = true
        override fun getCachedWeather(city: String): WeatherInfo? = null
        override suspend fun fetchWeather(city: String): Result<WeatherInfo> = Result.failure(IllegalStateException("unused"))
        override fun getCachedCurrency(amount: Double, from: String, to: String): CurrencyConversionOutcome? = null
        override suspend fun convertCurrency(amount: Double, from: String, to: String): CurrencyConversionOutcome = CurrencyConversionOutcome.Failed("unused")
        override fun convertUnit(amount: Double, from: String, to: String): Result<UnitConversionResult> = Result.failure(IllegalStateException("unused"))
        override fun getCachedPrayerTimes(city: String, country: String?): PrayerTimesOutcome.Cached? = null
        override suspend fun fetchPrayerTimes(city: String, country: String?): PrayerTimesOutcome = PrayerTimesOutcome.Failed("unused")
        override fun getCachedQuran(surahNumber: Int, ayahNumber: Int?, limitAyahs: Int): QuranOutcome.Cached? = null
        override suspend fun fetchQuranPassage(surahNumber: Int, ayahNumber: Int?, limitAyahs: Int): QuranOutcome = QuranOutcome.Failed("unused")
        override fun getCachedDictionary(word: String): DictionaryOutcome.Cached? = null
        override suspend fun lookupDictionary(word: String): DictionaryOutcome = DictionaryOutcome.Failed("unused")
        override suspend fun translateOnline(text: String, sourceLanguage: String?, targetLanguage: String): OnlineTranslationOutcome = OnlineTranslationOutcome.Failed("unused")
        override suspend fun fetchFunContent(kind: FunContentKind, preferUrdu: Boolean, language: FunContentLanguage, allowNetwork: Boolean): FunContentItem = FunContentItem(kind, "t", null, "English", "s", false)
        override fun getCachedWebSearch(query: String, count: Int): WebSearchOutcome.Success? = null
        override suspend fun searchAndBrowseWeb(query: String, count: Int, fetchTopPages: Int): BrowseSearchBundle = BrowseSearchBundle(WebSearchOutcome.Unconfigured("unused"), emptyList(), emptyList())
        override suspend fun searchRealPhotographs(query: String, limit: Int): RealPhotoSearchOutcome = RealPhotoSearchOutcome.Empty("unused")
        override suspend fun generateOrEditImage(context: Context, userId: String, userPrompt: String, mode: CreativeStudioMode, sourceBitmap: Bitmap?): CreativeStudioOutcome = CreativeStudioOutcome.Failed("unused")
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
        ): String = throw toThrow
        override suspend fun translateWithGemini(text: String, sourceLanguageName: String?, targetLanguageName: String, dataSaving: Boolean): Result<String> = Result.success(text)
    }

    @Test
    fun allowlist_preservesVerifiedModelsAndThinkingLevelsAndBlocksExcludedOrPaidModels() {
        assertEquals("gemini-4-hydrogen", GeminiOrchestrationPolicy.PRIMARY_MODEL_ID)
        assertEquals(ThinkingLevel.LOW, GeminiOrchestrationPolicy.PRIMARY_THINKING_LEVEL)
        assertEquals("gemini-3.5-flash-lite", GeminiOrchestrationPolicy.FALLBACK_MODEL_ID)
        assertEquals(ThinkingLevel.MINIMAL, GeminiOrchestrationPolicy.FALLBACK_THINKING_LEVEL)
        assertEquals(setOf("gemini-4-hydrogen", "gemini-3.5-flash-lite"), GeminiOrchestrationPolicy.ALLOWED_FREE_MODEL_IDS)

        val (normalPrimary, normalFallback) = GeminiOrchestrationPolicy.resolveModelPair(dataSaving = false)
        assertEquals("gemini-4-hydrogen", normalPrimary.modelId)
        assertEquals(ThinkingLevel.LOW, normalPrimary.thinkingLevel)
        assertEquals("gemini-3.5-flash-lite", normalFallback.modelId)
        assertEquals(ThinkingLevel.MINIMAL, normalFallback.thinkingLevel)

        val (savingPrimary, savingFallback) = GeminiOrchestrationPolicy.resolveModelPair(dataSaving = true)
        assertEquals("gemini-3.5-flash-lite", savingPrimary.modelId)
        assertEquals(ThinkingLevel.MINIMAL, savingPrimary.thinkingLevel)
        assertEquals("gemini-4-hydrogen", savingFallback.modelId)
        assertEquals(ThinkingLevel.LOW, savingFallback.thinkingLevel)

        val blockedModels = listOf(
            "gemini-3.8-flash",
            "gemini-4-carbon",
            "gemini-4-neon",
            "gemini-nano-banana-2.1",
            "gemini-2.5-flash"
        )
        blockedModels.forEach { blocked ->
            try {
                GeminiOrchestrationPolicy.assertAllowedFreeModel(blocked)
                fail("Expected blocked model '$blocked' to throw IllegalArgumentException")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
    }

    @Test
    fun classifyFailure_distinguishesQuotaDailyRateLimitTransientAndNonTransient() {
        assertEquals(
            GeminiFailureKind.QUOTA_RATE_LIMIT,
            GeminiOrchestrationPolicy.classifyFailure(quotaException("Quota exceeded for minute"))
        )
        assertEquals(
            GeminiFailureKind.QUOTA_DAILY,
            GeminiOrchestrationPolicy.classifyFailure(quotaException("Requests per day limit exceeded"))
        )
        assertEquals(
            GeminiFailureKind.TRANSIENT_UNAVAILABLE,
            GeminiOrchestrationPolicy.classifyFailure(requestTimeoutException("Timed out"))
        )
        assertEquals(
            GeminiFailureKind.QUOTA_RATE_LIMIT,
            GeminiOrchestrationPolicy.classifyFailure(serverException("HTTP 429 Too many requests"))
        )
        assertEquals(
            GeminiFailureKind.QUOTA_DAILY,
            GeminiOrchestrationPolicy.classifyFailure(serverException("HTTP 429 RESOURCE_EXHAUSTED daily quota"))
        )
        assertEquals(
            GeminiFailureKind.TRANSIENT_UNAVAILABLE,
            GeminiOrchestrationPolicy.classifyFailure(serverException("HTTP 503 Service unavailable"))
        )
        assertEquals(
            GeminiFailureKind.TRANSIENT_UNAVAILABLE,
            GeminiOrchestrationPolicy.classifyFailure(serverException("HTTP 504 deadline exceeded"))
        )
        assertEquals(
            GeminiFailureKind.NON_TRANSIENT,
            GeminiOrchestrationPolicy.classifyFailure(serverException("HTTP 400 Invalid argument"))
        )
        assertEquals(
            GeminiFailureKind.NON_TRANSIENT,
            GeminiOrchestrationPolicy.classifyFailure(serverException("HTTP 403 App Check token rejected"))
        )
        assertEquals(
            GeminiFailureKind.NON_TRANSIENT,
            GeminiOrchestrationPolicy.classifyFailure(serverException("HTTP 401 Unauthorized"))
        )
        assertEquals(
            GeminiFailureKind.NON_TRANSIENT,
            GeminiOrchestrationPolicy.classifyFailure(IllegalStateException("App Check failed"))
        )
    }

    @Test
    fun executeBounded_rejectsUnverifiedModelBeforeAnyCall() = runBlocking {
        val calls = AtomicInteger(0)
        try {
            GeminiOrchestrationPolicy.executeBounded(
                primarySpec = GeminiModelSpec("gemini-3.8-flash", ThinkingLevel.LOW),
                fallbackSpec = GeminiOrchestrationPolicy.FALLBACK_SPEC,
                primaryTimeoutMs = 1_000L,
                fallbackTimeoutMs = 1_000L,
                cooldownTracker = GeminiModelCooldownTracker(),
                primaryCall = {
                    calls.incrementAndGet()
                    "should-not-run"
                },
                fallbackCall = {
                    calls.incrementAndGet()
                    "should-not-run"
                }
            )
            fail("Expected gemini-3.8-flash to be blocked")
        } catch (_: IllegalArgumentException) {
            assertEquals(0, calls.get())
        }
    }

    @Test
    fun executeBounded_quotaCooldownSkipsExhaustedPrimaryAndStopsWhenBothExhausted() = runBlocking {
        val fakeNow = AtomicLong(1_000_000L)
        val tracker = GeminiModelCooldownTracker(nowMs = { fakeNow.get() })
        val primaryCalls = AtomicInteger(0)
        val fallbackCalls = AtomicInteger(0)

        // Call 1: primary hits 429 rate limit -> fallback succeeds once
        val r1 = GeminiOrchestrationPolicy.executeBounded(
            primaryTimeoutMs = 1_000L,
            fallbackTimeoutMs = 1_000L,
            cooldownTracker = tracker,
            primaryCall = {
                primaryCalls.incrementAndGet()
                throw quotaException("Rate limit exceeded")
            },
            fallbackCall = {
                fallbackCalls.incrementAndGet()
                "fallback-ok"
            }
        )
        assertEquals("fallback-ok", r1)
        assertEquals(1, primaryCalls.get())
        assertEquals(1, fallbackCalls.get())
        assertTrue(tracker.isCoolingDown(GeminiOrchestrationPolicy.PRIMARY_MODEL_ID))
        assertFalse(tracker.isCoolingDown(GeminiOrchestrationPolicy.FALLBACK_MODEL_ID))

        // Call 2: primary is cooling down -> skipped immediately; fallback also hits rate limit
        try {
            GeminiOrchestrationPolicy.executeBounded(
                primaryTimeoutMs = 1_000L,
                fallbackTimeoutMs = 1_000L,
                cooldownTracker = tracker,
                primaryCall = {
                    primaryCalls.incrementAndGet()
                    "unexpected"
                },
                fallbackCall = {
                    fallbackCalls.incrementAndGet()
                    throw serverException("HTTP 429 resource_exhausted")
                }
            )
            fail("Expected AllFreeModelsUnavailableException")
        } catch (e: AllFreeModelsUnavailableException) {
            assertTrue(e.isQuotaExhausted)
            assertFalse(e.isDailyQuota)
            assertTrue(e.friendlyMessage.contains("free-tier rate limit", ignoreCase = true))
            assertTrue(e.friendlyMessage.contains("will not switch to paid models", ignoreCase = true))
        }
        assertEquals(1, primaryCalls.get()) // skipped!
        assertEquals(2, fallbackCalls.get())

        // Call 3: both are cooling down -> ZERO network calls, immediate friendly error
        try {
            GeminiOrchestrationPolicy.executeBounded(
                primaryTimeoutMs = 1_000L,
                fallbackTimeoutMs = 1_000L,
                cooldownTracker = tracker,
                primaryCall = {
                    primaryCalls.incrementAndGet()
                    "unexpected"
                },
                fallbackCall = {
                    fallbackCalls.incrementAndGet()
                    "unexpected"
                }
            )
            fail("Expected immediate cooldown failure")
        } catch (e: AllFreeModelsUnavailableException) {
            assertTrue(e.isQuotaExhausted)
        }
        assertEquals(1, primaryCalls.get())
        assertEquals(2, fallbackCalls.get())

        // Advance past 60s cooldown -> primary is eligible again and recovers
        fakeNow.addAndGet(61_000L)
        val r4 = GeminiOrchestrationPolicy.executeBounded(
            primaryTimeoutMs = 1_000L,
            fallbackTimeoutMs = 1_000L,
            cooldownTracker = tracker,
            primaryCall = {
                primaryCalls.incrementAndGet()
                "recovered"
            },
            fallbackCall = {
                fallbackCalls.incrementAndGet()
                "fallback"
            }
        )
        assertEquals("recovered", r4)
        assertEquals(2, primaryCalls.get())
        assertEquals(2, fallbackCalls.get())
    }

    @Test
    fun executeBounded_dailyQuotaSetsLongerCooldownAndMidnightPtMessage() = runBlocking {
        val fakeNow = AtomicLong(5_000_000L)
        val tracker = GeminiModelCooldownTracker(nowMs = { fakeNow.get() })

        try {
            GeminiOrchestrationPolicy.executeBounded(
                primaryTimeoutMs = 1_000L,
                fallbackTimeoutMs = 1_000L,
                cooldownTracker = tracker,
                primaryCall = { throw quotaException("Daily quota per day exceeded") },
                fallbackCall = { throw serverException("HTTP 429 requests per day limit") }
            )
            fail("Expected AllFreeModelsUnavailableException")
        } catch (e: AllFreeModelsUnavailableException) {
            assertTrue(e.isQuotaExhausted)
            assertTrue(e.isDailyQuota)
            assertTrue(e.friendlyMessage.contains("daily quota", ignoreCase = true))
            assertTrue(e.friendlyMessage.contains("midnight Pacific Time", ignoreCase = true))
        }

        // Still cooling down after 2 minutes (5-minute daily cooldown)
        fakeNow.addAndGet(120_000L)
        assertTrue(tracker.isCoolingDown(GeminiOrchestrationPolicy.PRIMARY_MODEL_ID))
        assertTrue(tracker.isCoolingDown(GeminiOrchestrationPolicy.FALLBACK_MODEL_ID))

        // Cleared after 5 minutes total
        fakeNow.addAndGet(181_000L)
        assertFalse(tracker.isCoolingDown(GeminiOrchestrationPolicy.PRIMARY_MODEL_ID))
        assertFalse(tracker.isCoolingDown(GeminiOrchestrationPolicy.FALLBACK_MODEL_ID))
    }

    @Test
    fun executeBounded_timeoutDoesNotLockOutPrimaryAndBothTimeoutShowsFriendlyMessage() = runBlocking {
        val fakeNow = AtomicLong(2_000_000L)
        val tracker = GeminiModelCooldownTracker(nowMs = { fakeNow.get() })

        // Single primary timeout -> fallback succeeds, primary is NOT placed in cooldown
        val out = GeminiOrchestrationPolicy.executeBounded(
            primaryTimeoutMs = 20L,
            fallbackTimeoutMs = 500L,
            cooldownTracker = tracker,
            primaryCall = {
                delay(150L)
                "slow"
            },
            fallbackCall = { "fast-fallback" }
        )
        assertEquals("fast-fallback", out)
        assertFalse(tracker.isCoolingDown(GeminiOrchestrationPolicy.PRIMARY_MODEL_ID))

        // Both timeout -> friendly busy/timeout message
        try {
            GeminiOrchestrationPolicy.executeBounded(
                primaryTimeoutMs = 20L,
                fallbackTimeoutMs = 20L,
                cooldownTracker = tracker,
                primaryCall = {
                    delay(150L)
                    "slow1"
                },
                fallbackCall = {
                    delay(150L)
                    "slow2"
                }
            )
            fail("Expected AllFreeModelsUnavailableException")
        } catch (e: AllFreeModelsUnavailableException) {
            assertFalse(e.isQuotaExhausted)
            assertTrue(e.friendlyMessage.contains("temporarily busy", ignoreCase = true))
            assertTrue(e.friendlyMessage.contains("will not switch to paid models", ignoreCase = true))
        }
    }

    @Test
    fun executeBounded_doesNotFallbackOnNonTransientOrCancellation() = runBlocking {
        val tracker = GeminiModelCooldownTracker()
        val fallbackCalls = AtomicInteger(0)

        try {
            GeminiOrchestrationPolicy.executeBounded(
                primaryTimeoutMs = 1_000L,
                fallbackTimeoutMs = 1_000L,
                cooldownTracker = tracker,
                primaryCall = { throw serverException("HTTP 400 Invalid request") },
                fallbackCall = {
                    fallbackCalls.incrementAndGet()
                    "nope"
                }
            )
            fail("Expected HTTP 400 to propagate")
        } catch (e: ServerException) {
            assertTrue(e.message!!.contains("400"))
        }
        assertEquals(0, fallbackCalls.get())
        assertFalse(tracker.isCoolingDown(GeminiOrchestrationPolicy.PRIMARY_MODEL_ID))

        try {
            GeminiOrchestrationPolicy.executeBounded(
                primaryTimeoutMs = 1_000L,
                fallbackTimeoutMs = 1_000L,
                cooldownTracker = tracker,
                primaryCall = { throw CancellationException("user stopped") },
                fallbackCall = {
                    fallbackCalls.incrementAndGet()
                    "nope"
                }
            )
            fail("Expected CancellationException to propagate")
        } catch (_: CancellationException) {
            // expected
        }
        assertEquals(0, fallbackCalls.get())
    }

    @Test
    fun formatServiceFailureAndChatViewModel_showFriendlyMessageAndQuotaStatus() = runBlocking {
        val unavailable = AllFreeModelsUnavailableException(
            isQuotaExhausted = true,
            isDailyQuota = false,
            retryAfterSeconds = 45L,
            friendlyMessage = GeminiOrchestrationPolicy.buildFriendlyUnavailableMessage(
                isQuotaExhausted = true,
                isDailyQuota = false,
                retryAfterSeconds = 45L
            )
        )
        assertEquals(unavailable.friendlyMessage, AiRepository.formatServiceFailureMessage(unavailable))
        assertTrue(
            AiRepository.formatServiceFailureMessage(quotaException("429 quota"))
                .contains("free tier", ignoreCase = true)
        )

        val vm = ChatViewModel(app)
        vm.setUserId("orch_user_${System.nanoTime()}")
        vm.setCapabilityGatewayForTesting(QuotaThrowingGateway(unavailable))
        Shadows.shadowOf(app.mainLooper).idle()
        vm.startNewConversation("Quota Test")
        awaitCondition { vm.currentConversationId.value != null }

        vm.sendMessage("Explain photosynthesis", memoryEnabled = false, settings = AppSettings())
        awaitCondition { vm.lastExecutionRecord.value != null && vm.chatUiState.value is ChatUiState.Error }
        assertEquals(ExecutionStatus.QUOTA_EXCEEDED, vm.lastExecutionRecord.value!!.finalStatus)
        val msg = vm.messages.value.last { it.role == "assistant" }
        assertEquals(unavailable.friendlyMessage, msg.content)
    }
}
