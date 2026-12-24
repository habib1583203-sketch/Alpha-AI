package com.example

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AlphaDatabase
import com.example.data.network.BrowseSearchBundle
import com.example.data.network.CurrencyConversionOutcome
import com.example.data.network.CurrencyConversionResult
import com.example.data.network.DictionaryDefinitionItem
import com.example.data.network.DictionaryEntry
import com.example.data.network.DictionaryMeaningGroup
import com.example.data.network.DictionaryOutcome
import com.example.data.network.FunContentItem
import com.example.data.network.FunContentKind
import com.example.data.network.FunContentLanguage
import com.example.data.network.OnlineTranslationOutcome
import com.example.data.network.PrayerTimesInfo
import com.example.data.network.PrayerTimesOutcome
import com.example.data.network.QuranAyahItem
import com.example.data.network.QuranOutcome
import com.example.data.network.QuranPassage
import com.example.data.network.RealPhotoSearchOutcome
import com.example.data.network.SearchResult
import com.example.data.network.TranslationResult
import com.example.data.network.UnitConversionResult
import com.example.data.network.WebPageContent
import com.example.data.network.WebSearchOutcome
import com.example.data.repository.AiRepository
import com.example.data.repository.CacheEligibility
import com.example.data.repository.CentralAiOrchestrator
import com.example.data.repository.ExecutionRoute
import com.example.data.repository.ExecutionStatus
import com.example.data.repository.OfflineAvailabilityCategory
import com.example.data.repository.ServiceExecutionTracker
import com.example.model.AdminKnowledgeRecord
import com.example.model.AdminMediaRecord
import com.example.model.AppSettings
import com.example.model.RealPhotoSearchResult
import com.example.model.SmartPersonality
import com.example.model.WeatherInfo
import com.example.util.CreativeStudioMode
import com.example.util.CreativeStudioOutcome
import com.example.viewmodel.CapabilityServiceGateway
import com.example.viewmodel.ChatUiState
import com.example.viewmodel.ChatViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Phase7BUnifiedRouterTest {

    private lateinit var app: Application
    private lateinit var db: AlphaDatabase
    private lateinit var orchestrator: CentralAiOrchestrator

    private class FakeCapabilityGateway : CapabilityServiceGateway {
        var online: Boolean = true

        val weatherCalls = AtomicInteger(0)
        val currencyCalls = AtomicInteger(0)
        val unitCalls = AtomicInteger(0)
        val prayerCalls = AtomicInteger(0)
        val quranCalls = AtomicInteger(0)
        val dictionaryCalls = AtomicInteger(0)
        val translationCalls = AtomicInteger(0)
        val funContentCalls = AtomicInteger(0)
        val webSearchCalls = AtomicInteger(0)
        val photoSearchCalls = AtomicInteger(0)
        val creativeCalls = AtomicInteger(0)
        val geminiStreamCalls = AtomicInteger(0)
        val geminiTranslateCalls = AtomicInteger(0)

        var lastGeminiPrompt: String? = null
        var lastGeminiHistory: List<Pair<String, String>> = emptyList()
        var lastGeminiWeather: WeatherInfo? = null
        var lastGeminiSearchResults: List<SearchResult> = emptyList()
        var lastGeminiLanguageParam: String? = null
        var lastGeminiDataSaving: Boolean? = null

        var cachedWeather: WeatherInfo? = null
        var cachedCurrency: CurrencyConversionOutcome.Success? = null
        var cachedPrayer: PrayerTimesOutcome.Cached? = null
        var cachedQuran: QuranOutcome.Cached? = null
        var cachedDictionary: DictionaryOutcome.Cached? = null
        var cachedWebSearch: WebSearchOutcome.Success? = null

        var nextWeatherResult: Result<WeatherInfo> = Result.success(
            WeatherInfo(
                cityName = "Islamabad",
                temperatureC = 24.5,
                windSpeed = 8.0,
                weatherCode = 1,
                conditionDescription = "Mainly clear",
                humidityPercent = 48,
                apparentTempC = 24.0,
                country = "Pakistan"
            )
        )
        var nextCurrencyOutcome: CurrencyConversionOutcome = CurrencyConversionOutcome.Success(
            CurrencyConversionResult(
                amount = 100.0,
                fromCurrency = "USD",
                toCurrency = "PKR",
                convertedAmount = 27850.0,
                rate = 278.5,
                rateDateUtc = "2026-12-20",
                isCached = false,
                cachedAtMillis = null,
                providerLabel = "ExchangeRate-API Open Access (open.er-api.com)"
            )
        )
        var nextPrayerOutcome: PrayerTimesOutcome = PrayerTimesOutcome.Success(
            PrayerTimesInfo(
                city = "Haripur",
                country = "Pakistan",
                fajr = "05:32",
                sunrise = "07:04",
                dhuhr = "12:12",
                asr = "15:18",
                maghrib = "17:19",
                isha = "18:45",
                gregorianDate = "20 Dec 2026",
                hijriDate = "10 Rajab 1448",
                hijriMonthAr = "رجب",
                hijriWeekdayEn = "Al Ahad",
                qiblaDirectionDegrees = 255.88,
                qiblaNote = "255.88° WSW",
                calculationMethodName = "Karachi",
                timeZone = "Asia/Karachi",
                latitude = 33.99,
                longitude = 72.93,
                fetchedAtMillis = 1_766_240_000_000L
            )
        )
        var nextQuranOutcome: QuranOutcome = QuranOutcome.Success(
            QuranPassage(
                referenceLabel = "Surah Al-Baqara (2:255)",
                surahNumber = 2,
                surahNameArabic = "سُورَةُ البَقَرَةِ",
                surahNameEnglish = "Al-Baqara",
                surahEnglishTranslation = "The Cow",
                revelationType = "Medinan",
                totalAyahsInSurah = 286,
                isSingleAyah = true,
                ayahs = listOf(
                    QuranAyahItem(
                        numberInSurah = 255,
                        arabicText = "اللَّهُ لَا إِلَٰهَ إِلَّا هُوَ الْحَيُّ الْقَيُّومُ",
                        englishTranslation = "Allah - there is no deity except Him, the Ever-Living.",
                        urduTranslation = "اللہ کے سوا کوئی معبود نہیں وہ زندہ اور قائم ہے",
                        audioUrl = "https://cdn.islamic.network/quran/audio/128/ar.alafasy/262.mp3"
                    )
                ),
                audioEditionIdentifier = "ar.alafasy",
                fetchedAtMillis = 1_766_240_000_000L
            )
        )
        var nextDictionaryOutcome: DictionaryOutcome = DictionaryOutcome.Success(
            DictionaryEntry(
                word = "resilient",
                phonetic = "/ɹɪˈzɪljənt/",
                audioUrl = null,
                meanings = listOf(
                    DictionaryMeaningGroup(
                        partOfSpeech = "adjective",
                        definitions = listOf(
                            DictionaryDefinitionItem(
                                definition = "Able to withstand or recover quickly from difficult conditions.",
                                example = "Teams stayed resilient during the outage.",
                                synonyms = listOf("hardy", "adaptable")
                            )
                        )
                    )
                ),
                fetchedAtMillis = 1_766_240_000_000L
            )
        )
        var nextTranslationOutcome: OnlineTranslationOutcome = OnlineTranslationOutcome.Success(
            TranslationResult(
                originalText = "Hello friend",
                translatedText = "سلام دوست",
                sourceLanguageCode = "en",
                targetLanguageCode = "ur",
                detectedSourceLabel = "English",
                providerLabel = "MyMemory Free API",
                usageNote = "Provider: MyMemory Free API"
            )
        )
        var nextWebBundle: BrowseSearchBundle = BrowseSearchBundle(
            searchOutcome = WebSearchOutcome.Success(
                results = listOf(
                    SearchResult(
                        title = "Android Kotlin Release Notes",
                        snippet = "Latest Jetpack Compose updates",
                        link = "https://developer.android.com/kotlin",
                        source = "MDN / Google Docs",
                        publishedDate = "2026-12-20"
                    )
                ),
                providerLabel = "Wikipedia + MDN"
            ),
            fetchedPages = listOf(
                WebPageContent(
                    url = "https://developer.android.com/kotlin",
                    finalUrl = "https://developer.android.com/kotlin",
                    title = "Kotlin on Android",
                    excerpt = "Official Kotlin Android guidance."
                )
            )
        )
        var nextPhotoOutcome: RealPhotoSearchOutcome = RealPhotoSearchOutcome.Success(
            photos = listOf(
                RealPhotoSearchResult(
                    title = "Faisal Mosque Islamabad",
                    imageUrl = "https://upload.wikimedia.org/faisal.jpg",
                    thumbnailUrl = "https://upload.wikimedia.org/faisal_thumb.jpg",
                    pageUrl = "https://commons.wikimedia.org/wiki/File:Faisal.jpg",
                    artist = "Wikimedia Photographer",
                    license = "CC BY-SA 4.0"
                )
            )
        )
        var nextCreativeOutcomeProvider: (Context) -> CreativeStudioOutcome = { ctx ->
            val outFile = File(ctx.cacheDir, "fake_gen_logo.png").apply { writeText("png") }
            CreativeStudioOutcome.Success(
                localFilePath = outFile.absolutePath,
                fileName = outFile.name,
                sizeBytes = outFile.length(),
                mode = CreativeStudioMode.LOGO_POSTER_BANNER,
                caption = "Generated custom Alpha gold emblem.",
                refinedPrompt = "Minimalist black and gold logo"
            )
        }
        var nextGeminiChunks: List<String> = listOf("Alpha AI ", "response.")
        var nextGeminiError: Throwable? = null
        var nextGeminiTranslation: Result<String> = Result.success("AI fallback translation output")

        override fun isNetworkOnline(): Boolean = online
        override fun getCachedWeather(city: String): WeatherInfo? = cachedWeather
        override suspend fun fetchWeather(city: String): Result<WeatherInfo> {
            weatherCalls.incrementAndGet()
            return nextWeatherResult
        }

        override fun getCachedCurrency(amount: Double, from: String, to: String): CurrencyConversionOutcome? = cachedCurrency
        override suspend fun convertCurrency(amount: Double, from: String, to: String): CurrencyConversionOutcome {
            currencyCalls.incrementAndGet()
            return nextCurrencyOutcome
        }

        override fun convertUnit(amount: Double, from: String, to: String): Result<UnitConversionResult> {
            unitCalls.incrementAndGet()
            return Result.success(UnitConversionResult(amount, from, to, amount * 1000.0, "Length"))
        }

        override fun getCachedPrayerTimes(city: String, country: String?): PrayerTimesOutcome.Cached? = cachedPrayer
        override suspend fun fetchPrayerTimes(city: String, country: String?): PrayerTimesOutcome {
            prayerCalls.incrementAndGet()
            return nextPrayerOutcome
        }

        override fun getCachedQuran(surahNumber: Int, ayahNumber: Int?, limitAyahs: Int): QuranOutcome.Cached? = cachedQuran
        override suspend fun fetchQuranPassage(surahNumber: Int, ayahNumber: Int?, limitAyahs: Int): QuranOutcome {
            quranCalls.incrementAndGet()
            return nextQuranOutcome
        }

        override fun getCachedDictionary(word: String): DictionaryOutcome.Cached? = cachedDictionary
        override suspend fun lookupDictionary(word: String): DictionaryOutcome {
            dictionaryCalls.incrementAndGet()
            return nextDictionaryOutcome
        }

        override suspend fun translateOnline(
            text: String,
            sourceLanguage: String?,
            targetLanguage: String
        ): OnlineTranslationOutcome {
            translationCalls.incrementAndGet()
            return nextTranslationOutcome
        }

        override suspend fun fetchFunContent(
            kind: FunContentKind,
            preferUrdu: Boolean,
            language: FunContentLanguage,
            allowNetwork: Boolean
        ): FunContentItem {
            funContentCalls.incrementAndGet()
            return FunContentItem(
                kind = kind,
                text = "Clarity comes from testing.",
                attribution = "Curated",
                language = if (language == FunContentLanguage.URDU) "Urdu" else if (language == FunContentLanguage.PASHTO) "Pashto" else "English",
                providerLabel = "ZenQuotes",
                isLive = allowNetwork
            )
        }

        override fun getCachedWebSearch(query: String, count: Int): WebSearchOutcome.Success? = cachedWebSearch
        override suspend fun searchAndBrowseWeb(query: String, count: Int, fetchTopPages: Int): BrowseSearchBundle {
            webSearchCalls.incrementAndGet()
            return nextWebBundle
        }

        override suspend fun searchRealPhotographs(query: String, limit: Int): RealPhotoSearchOutcome {
            photoSearchCalls.incrementAndGet()
            return nextPhotoOutcome
        }

        override suspend fun generateOrEditImage(
            context: Context,
            userId: String,
            userPrompt: String,
            mode: CreativeStudioMode,
            sourceBitmap: Bitmap?
        ): CreativeStudioOutcome {
            creativeCalls.incrementAndGet()
            return nextCreativeOutcomeProvider(context)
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
            geminiStreamCalls.incrementAndGet()
            lastGeminiPrompt = prompt
            lastGeminiHistory = recentHistory
            lastGeminiWeather = weatherContext
            lastGeminiSearchResults = searchResults
            lastGeminiLanguageParam = preferredLanguage
            lastGeminiDataSaving = dataSaving
            nextGeminiError?.let { throw it }
            val sb = StringBuilder()
            nextGeminiChunks.forEach { chunk ->
                sb.append(chunk)
                onChunk(sb.toString())
            }
            return sb.toString()
        }

        override suspend fun translateWithGemini(
            text: String,
            sourceLanguageName: String?,
            targetLanguageName: String,
            dataSaving: Boolean
        ): Result<String> {
            geminiTranslateCalls.incrementAndGet()
            return nextGeminiTranslation
        }

        fun resetCounts() {
            weatherCalls.set(0)
            currencyCalls.set(0)
            unitCalls.set(0)
            prayerCalls.set(0)
            quranCalls.set(0)
            dictionaryCalls.set(0)
            translationCalls.set(0)
            funContentCalls.set(0)
            webSearchCalls.set(0)
            photoSearchCalls.set(0)
            creativeCalls.set(0)
            geminiStreamCalls.set(0)
            geminiTranslateCalls.set(0)
        }
    }

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(app, AlphaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        orchestrator = CentralAiOrchestrator(AiRepository(null), db.alphaDao(), db.studentDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun createViewModel(gateway: FakeCapabilityGateway): Pair<ChatViewModel, String> {
        val vm = ChatViewModel(app)
        val uid = "phase7b_user_${System.nanoTime()}"
        vm.setUserId(uid)
        vm.setCapabilityGatewayForTesting(gateway)
        Shadows.shadowOf(app.mainLooper).idle()
        return vm to uid
    }

    private fun dispatchAndAwait(
        vm: ChatViewModel,
        prompt: String,
        autoApprovePendingTasks: Boolean = true,
        settings: AppSettings = AppSettings()
    ) = runBlocking {
        vm.sendMessage(prompt, memoryEnabled = true, settings = settings)
        awaitExecution(vm, autoApprovePendingTasks)
    }

    private fun regenerateAndAwait(
        vm: ChatViewModel,
        autoApprovePendingTasks: Boolean = true,
        settings: AppSettings = AppSettings()
    ) = runBlocking {
        // Ensure Room messages Flow updates _messages before calling regenerateLastResponse
        var tries = 0
        while (vm.messages.value.none { it.role == "user" } && tries < 40) {
            Shadows.shadowOf(app.mainLooper).idle()
            delay(15)
            tries++
        }
        vm.regenerateLastResponse(memoryEnabled = true, settings = settings)
        awaitExecution(vm, autoApprovePendingTasks)
    }

    private suspend fun awaitExecution(vm: ChatViewModel, autoApprove: Boolean) {
        var guard = 0
        while (guard < 800) {
            Shadows.shadowOf(app.mainLooper).idle()
            if (autoApprove) {
                vm.pendingTaskConfirmation.value?.let { pending ->
                    vm.approvePendingTask(pending.id)
                }
            }
            val job = vm.activeExecutionJobForTesting()
            if ((job == null || job.isCompleted) && vm.lastExecutionRecord.value != null &&
                vm.chatUiState.value !is ChatUiState.Loading && vm.chatUiState.value !is ChatUiState.Streaming
            ) {
                Shadows.shadowOf(app.mainLooper).idle()
                break
            }
            if ((job == null || job.isCompleted) && guard > 20) {
                Shadows.shadowOf(app.mainLooper).idle()
                break
            }
            delay(15)
            guard++
        }
        // Let Room Flow re-emit the persisted assistant message
        var msgWait = 0
        while (msgWait < 20) {
            Shadows.shadowOf(app.mainLooper).idle()
            delay(10)
            msgWait++
        }
    }

    // --- 1. Correct Centralized ExecutionPlan Selection Across All Capabilities ---
    @Test
    fun buildExecutionPlan_selectsExactPrimaryRouteFallbackAndLlmFlagsForEveryCapability() {
        val cases = listOf(
            "what time is it in Islamabad" to ExecutionRoute.TIME_DIRECT,
            "convert 5 km to meters" to ExecutionRoute.UNIT_CONVERSION,
            "convert 100 USD to PKR" to ExecutionRoute.CURRENCY_CONVERSION,
            "prayer times in Haripur" to ExecutionRoute.PRAYER_TIMES,
            "show Ayatul Kursi 2:255 with Urdu translation" to ExecutionRoute.QURAN_RETRIEVAL,
            "define resilient" to ExecutionRoute.DICTIONARY_ENGLISH,
            "meaning of resilient in Urdu" to ExecutionRoute.DICTIONARY_MULTILINGUAL_GEMINI,
            "weather in Lahore" to ExecutionRoute.WEATHER_DIRECT,
            "weather in Lahore and should I carry an umbrella today?" to ExecutionRoute.WEATHER_WITH_GEMINI,
            "translate Hello friend to Urdu" to ExecutionRoute.TRANSLATION,
            "tell me a motivational quote" to ExecutionRoute.FUN_CONTENT,
            "open qr scanner" to ExecutionRoute.QR_SCANNER,
            "show real photos of Faisal Mosque" to ExecutionRoute.REAL_PHOTO_SEARCH,
            "generate a gold logo for Alpha AI" to ExecutionRoute.CREATIVE_STUDIO,
            "organize my files into folders" to ExecutionRoute.AUTOMATION_FILE_ORG,
            "remind me in 10 minutes to revise physics" to ExecutionRoute.AUTOMATION_REMINDER,
            "search web for latest Android Kotlin release" to ExecutionRoute.WEB_SEARCH,
            "teach me quadratic equations step by step for my exam" to ExecutionRoute.STUDENT_TUTORING,
            "debug this Kotlin NullPointerException in coroutine" to ExecutionRoute.CODING_AND_DEBUGGING,
            "who is Habibullah creator of Alpha AI" to ExecutionRoute.CREATOR_KNOWLEDGE,
            "explain why blue light scatters more than red light" to ExecutionRoute.GEMINI_PRIMARY,
            "what is your owner password pin?" to ExecutionRoute.SECURITY_GUARD
        )

        cases.forEach { (prompt, expectedRoute) ->
            val plan = orchestrator.buildExecutionPlan(prompt, emptyList())
            assertEquals("Expected $expectedRoute for prompt: $prompt", expectedRoute, plan.primaryRoute)
            assertEquals(
                "canBypassLlm mismatch for $prompt",
                !plan.requiresGemini,
                plan.canBypassLlm
            )
        }

        // Verify explicit fallback chains
        assertTrue(
            orchestrator.buildExecutionPlan("define resilient", emptyList()).fallbackChain
                .containsAll(listOf(ExecutionRoute.OFFLINE_CACHE, ExecutionRoute.GEMINI_PRIMARY, ExecutionRoute.GEMINI_FLASH_LITE))
        )
        assertTrue(
            orchestrator.buildExecutionPlan("translate Hello friend to Urdu", emptyList()).fallbackChain
                .contains(ExecutionRoute.GEMINI_FLASH_LITE)
        )
        assertTrue(
            orchestrator.buildExecutionPlan("teach me calculus step by step", emptyList()).fallbackChain
                .containsAll(listOf(ExecutionRoute.GEMINI_FLASH_LITE, ExecutionRoute.OFFLINE_INTELLIGENCE))
        )
    }

    // --- 2. Direct-Tool Bypass of Gemini vs Gemini-Required Dispatch ---
    @Test
    fun chatViewModel_bypassesGeminiForDeterministicTools_andInvokesGeminiOnlyWhenRequired() {
        val gateway = FakeCapabilityGateway()
        val (vm, _) = createViewModel(gateway)

        // Direct tools (must keep geminiCalls == 0)
        dispatchAndAwait(vm, "what time is it")
        assertFalse(vm.lastExecutionRecord.value!!.geminiInvoked)
        assertEquals(0, gateway.geminiStreamCalls.get())

        dispatchAndAwait(vm, "convert 5 km to meters")
        assertEquals(1, gateway.unitCalls.get())
        assertFalse(vm.lastExecutionRecord.value!!.geminiInvoked)

        dispatchAndAwait(vm, "convert 100 USD to PKR")
        assertEquals(1, gateway.currencyCalls.get())
        assertFalse(vm.lastExecutionRecord.value!!.geminiInvoked)

        dispatchAndAwait(vm, "prayer times in Haripur")
        assertEquals(1, gateway.prayerCalls.get())
        assertFalse(vm.lastExecutionRecord.value!!.geminiInvoked)

        dispatchAndAwait(vm, "Quran 2:255 Urdu translation")
        assertEquals(1, gateway.quranCalls.get())
        assertFalse(vm.lastExecutionRecord.value!!.geminiInvoked)

        dispatchAndAwait(vm, "define resilient")
        assertEquals(1, gateway.dictionaryCalls.get())
        assertFalse(vm.lastExecutionRecord.value!!.geminiInvoked)

        dispatchAndAwait(vm, "weather in Islamabad")
        assertEquals(1, gateway.weatherCalls.get())
        assertFalse(vm.lastExecutionRecord.value!!.geminiInvoked)

        dispatchAndAwait(vm, "translate Hello friend to Urdu")
        assertEquals(1, gateway.translationCalls.get())
        assertFalse(vm.lastExecutionRecord.value!!.geminiInvoked)

        dispatchAndAwait(vm, "tell me a motivational quote")
        assertEquals(1, gateway.funContentCalls.get())
        assertFalse(vm.lastExecutionRecord.value!!.geminiInvoked)

        dispatchAndAwait(vm, "open qr scanner")
        assertFalse(vm.lastExecutionRecord.value!!.geminiInvoked)

        dispatchAndAwait(vm, "show real photos of Faisal Mosque")
        assertEquals(1, gateway.photoSearchCalls.get())
        assertFalse(vm.lastExecutionRecord.value!!.geminiInvoked)

        // After 11 deterministic turns, Gemini was called ZERO times!
        assertEquals(0, gateway.geminiStreamCalls.get())
        assertEquals(0, gateway.geminiTranslateCalls.get())

        // Now trigger Weather + Gemini explanation -> 1 Weather call + 1 Gemini call
        dispatchAndAwait(vm, "weather in Islamabad and should I wear a jacket today?")
        assertEquals(2, gateway.weatherCalls.get())
        assertEquals(1, gateway.geminiStreamCalls.get())
        assertNotNull(gateway.lastGeminiWeather)
        assertTrue(vm.lastExecutionRecord.value!!.geminiInvoked)

        // Urdu dictionary -> bypasses English API, calls Gemini directly
        val dictBefore = gateway.dictionaryCalls.get()
        dispatchAndAwait(vm, "meaning of resilient in Urdu")
        assertEquals(dictBefore, gateway.dictionaryCalls.get())
        assertEquals(2, gateway.geminiStreamCalls.get())

        // Student tutoring & coding -> calls Gemini directly
        dispatchAndAwait(vm, "teach me quadratic equations step by step")
        assertEquals(ExecutionRoute.STUDENT_TUTORING, vm.lastExecutionRecord.value!!.plan.primaryRoute)
        assertEquals(3, gateway.geminiStreamCalls.get())

        dispatchAndAwait(vm, "debug my Kotlin RecyclerView crash")
        assertEquals(ExecutionRoute.CODING_AND_DEBUGGING, vm.lastExecutionRecord.value!!.plan.primaryRoute)
        assertEquals(4, gateway.geminiStreamCalls.get())

        vm.deleteAllUserData()
    }

    // --- 3. Fallback Selection (English Dictionary -> Gemini, Translation -> Flash-Lite) ---
    @Test
    fun chatViewModel_executesFallbackChainCleanlyWhenPrimaryFails() {
        val gateway = FakeCapabilityGateway()
        val (vm, _) = createViewModel(gateway)

        // Dictionary 404/failure -> Gemini contextual fallback
        gateway.nextDictionaryOutcome = DictionaryOutcome.Failed("No definitions found")
        gateway.nextGeminiChunks = listOf("**Resilient:** Able to recover quickly.")
        dispatchAndAwait(vm, "define serendipity")

        val dictRecord = vm.lastExecutionRecord.value!!
        assertEquals(1, gateway.dictionaryCalls.get())
        assertEquals(1, gateway.geminiStreamCalls.get())
        assertTrue(dictRecord.geminiInvoked)
        assertEquals(ExecutionStatus.FALLBACK_SUCCEEDED, dictRecord.finalStatus)
        assertEquals(
            listOf(ExecutionRoute.DICTIONARY_ENGLISH, ExecutionRoute.GEMINI_PRIMARY),
            dictRecord.executedRoutes
        )

        // MyMemory 429 quota exceeded -> Gemini Flash-Lite fallback
        gateway.nextTranslationOutcome = OnlineTranslationOutcome.QuotaExceeded("MyMemory daily limit exceeded")
        gateway.nextGeminiTranslation = Result.success("ہیلو دوست")
        dispatchAndAwait(vm, "translate Hello friend to Urdu")

        val transRecord = vm.lastExecutionRecord.value!!
        assertEquals(1, gateway.translationCalls.get())
        assertEquals(1, gateway.geminiTranslateCalls.get())
        assertTrue(transRecord.geminiInvoked)
        assertEquals(ExecutionStatus.FALLBACK_SUCCEEDED, transRecord.finalStatus)
        assertEquals(
            listOf(ExecutionRoute.TRANSLATION, ExecutionRoute.GEMINI_FLASH_LITE),
            transRecord.executedRoutes
        )

        vm.deleteAllUserData()
    }

    // --- 4. Duplicate-Call Prevention ---
    @Test
    fun trackerAndGateway_preventDuplicateServiceCallsInSingleTurn() {
        val tracker = ServiceExecutionTracker()
        assertTrue(tracker.tryAcquire(ExecutionRoute.WEATHER_DIRECT))
        assertFalse(tracker.tryAcquire(ExecutionRoute.WEATHER_DIRECT))
        assertTrue(tracker.hasExecuted(ExecutionRoute.WEATHER_DIRECT))
        assertEquals(listOf(ExecutionRoute.WEATHER_DIRECT), tracker.executedRoutes())

        val gateway = FakeCapabilityGateway()
        val (vm, _) = createViewModel(gateway)

        dispatchAndAwait(vm, "prayer times in Lahore")
        dispatchAndAwait(vm, "search web for Kotlin coroutines guide")
        dispatchAndAwait(vm, "generate a black and gold poster")

        assertEquals(1, gateway.prayerCalls.get())
        assertEquals(1, gateway.webSearchCalls.get())
        assertEquals(1, gateway.geminiStreamCalls.get())
        assertEquals(1, gateway.creativeCalls.get())

        vm.deleteAllUserData()
    }

    // --- 5. Regeneration Routed Through Centralized ExecutionPlan ---
    @Test
    fun regenerateLastResponse_usesExecutionPlanForBothToolAndLlmWithoutDuplicatingUserTurnInHistory() {
        val gateway = FakeCapabilityGateway()
        val (vm, _) = createViewModel(gateway)

        // Turn 1: general reasoning
        gateway.nextGeminiChunks = listOf("First explanation of gravity.")
        dispatchAndAwait(vm, "explain gravity simply")
        assertEquals(1, gateway.geminiStreamCalls.get())
        assertEquals(0, gateway.lastGeminiHistory.size)

        // Turn 2: follow-up reasoning -> history contains [user1, assistant1] (size 2)
        gateway.nextGeminiChunks = listOf("Original follow-up answer.")
        dispatchAndAwait(vm, "explain how orbits work")
        assertEquals(2, gateway.geminiStreamCalls.get())
        assertEquals(2, gateway.lastGeminiHistory.size)

        // Regenerate Turn 2 -> MUST still receive only [user1, assistant1] (size 2), NOT duplicate user2!
        gateway.nextGeminiChunks = listOf("Regenerated clearer follow-up answer.")
        regenerateAndAwait(vm)
        val regenLlmRecord = vm.lastExecutionRecord.value!!
        assertTrue(regenLlmRecord.isRegeneration)
        assertTrue(regenLlmRecord.geminiInvoked)
        assertEquals(3, gateway.geminiStreamCalls.get())
        assertEquals(2, gateway.lastGeminiHistory.size)
        assertEquals(2, regenLlmRecord.historyCountPassedToLlm)

        // Turn 3: deterministic Prayer Times -> Regenerating routes back to PrayerTimesService without Gemini!
        dispatchAndAwait(vm, "prayer times in Haripur")
        assertEquals(1, gateway.prayerCalls.get())
        assertEquals(3, gateway.geminiStreamCalls.get())

        regenerateAndAwait(vm)
        val regenPrayerRecord = vm.lastExecutionRecord.value!!
        assertTrue(regenPrayerRecord.isRegeneration)
        assertEquals(ExecutionRoute.PRAYER_TIMES, regenPrayerRecord.plan.primaryRoute)
        assertFalse(regenPrayerRecord.geminiInvoked)
        assertEquals(2, gateway.prayerCalls.get())
        assertEquals(3, gateway.geminiStreamCalls.get())

        vm.deleteAllUserData()
    }

    // --- 6. Conversation Context Preservation & Streaming State ---
    @Test
    fun geminiRoute_preservesConversationHistoryAndEmitsStreamingProgress() {
        val gateway = FakeCapabilityGateway()
        val (vm, _) = createViewModel(gateway)

        val observedStates = mutableListOf<ChatUiState>()
        gateway.nextGeminiChunks = listOf("Part 1 ", "Part 2")

        dispatchAndAwait(vm, "what is Kotlin Flow?")
        assertEquals("Part 1 Part 2", vm.messages.value.last { it.role == "assistant" }.content)

        dispatchAndAwait(vm, "how does StateFlow differ from SharedFlow?")
        val hist = gateway.lastGeminiHistory
        assertEquals(2, hist.size)
        assertEquals("user", hist[0].first)
        assertTrue(hist[0].second.contains("Kotlin Flow"))
        assertEquals("assistant", hist[1].first)
        assertEquals("Part 1 Part 2", hist[1].second)
        assertEquals(ChatUiState.Idle, vm.chatUiState.value)

        // Also ensure state transitions cleanly back to Idle
        observedStates.add(vm.chatUiState.value)
        assertTrue(observedStates.last() is ChatUiState.Idle)

        vm.deleteAllUserData()
    }

    // --- 7. Offline & Cached Responses (Unavailable Network vs Uncached vs Unsupported) ---
    @Test
    fun offlineMode_usesCachedServiceEntriesFirst_andDistinguishesUnavailableUncachedAndUnsupported() = runBlocking {
        val gateway = FakeCapabilityGateway().apply { online = false }
        val (vm, uid) = createViewModel(gateway)

        // 1) Cached weather & cached prayer succeed OFFLINE without calling network or Gemini
        gateway.cachedWeather = WeatherInfo(
            cityName = "Haripur",
            temperatureC = 21.0,
            windSpeed = 5.0,
            weatherCode = 2,
            conditionDescription = "Partly cloudy",
            isCached = true
        )
        dispatchAndAwait(vm, "weather in Haripur")
        assertEquals(0, gateway.weatherCalls.get())
        assertEquals(0, gateway.geminiStreamCalls.get())
        assertEquals(ExecutionStatus.OFFLINE_CACHE_ONLY, vm.lastExecutionRecord.value!!.finalStatus)
        assertEquals(listOf(ExecutionRoute.OFFLINE_CACHE), vm.lastExecutionRecord.value!!.executedRoutes)

        gateway.cachedPrayer = PrayerTimesOutcome.Cached(
            info = (gateway.nextPrayerOutcome as PrayerTimesOutcome.Success).info.copy(isCached = true),
            cachedAtMillis = 1_766_240_000_000L,
            reason = "Cached offline"
        )
        dispatchAndAwait(vm, "prayer times in Haripur")
        assertEquals(0, gateway.prayerCalls.get())
        assertEquals(ExecutionStatus.OFFLINE_CACHE_ONLY, vm.lastExecutionRecord.value!!.finalStatus)

        // 2) Uncached Weather offline -> OfflineIntelligenceEngine marks Uncached Data + Unavailable Network (never fabricates temperature)
        gateway.cachedWeather = null
        dispatchAndAwait(vm, "weather in Quetta")
        val uncachedRecord = vm.lastExecutionRecord.value!!
        assertEquals(ExecutionStatus.OFFLINE_LIMITED, uncachedRecord.finalStatus)
        val uncachedText = vm.messages.value.last { it.role == "assistant" }.content
        assertTrue(uncachedText.contains("Unavailable Network"))
        assertTrue(uncachedText.contains("Uncached Data"))
        assertTrue(uncachedText.contains("never fabricated"))

        // 3) Unsupported Offline request (Image Generation) -> clearly states Unsupported Offline
        dispatchAndAwait(vm, "generate an image of snow mountains")
        val unsupportedRecord = vm.lastExecutionRecord.value!!
        assertEquals(ExecutionStatus.OFFLINE_LIMITED, unsupportedRecord.finalStatus)
        assertEquals(0, gateway.creativeCalls.get())
        val unsupportedText = vm.messages.value.last { it.role == "assistant" }.content
        assertTrue(unsupportedText.contains("Unsupported Offline"))

        // Direct OfflineIntelligenceEngine category verification
        val uncachedReply = orchestrator.answerOffline(
            query = "weather in Quetta",
            userId = uid,
            memoryEnabled = false,
            executionPlan = orchestrator.buildExecutionPlan("weather in Quetta", emptyList()),
            uncachedReason = "No cached weather for Quetta"
        )
        assertEquals(OfflineAvailabilityCategory.UNCACHED_DATA, uncachedReply.category)
        assertTrue(uncachedReply.unavailableNetworkDetected)
        assertTrue(uncachedReply.uncachedDataDetected)

        val unsupportedReply = orchestrator.answerOffline(
            query = "generate a sunset painting",
            userId = uid,
            memoryEnabled = false,
            executionPlan = orchestrator.buildExecutionPlan("generate a sunset painting", emptyList())
        )
        assertEquals(OfflineAvailabilityCategory.UNSUPPORTED_OFFLINE, unsupportedReply.category)
        assertTrue(unsupportedReply.unsupportedOfflineDetected)

        vm.deleteAllUserData()
    }

    // --- 8. Multilingual EN / UR / Roman UR / PS / Roman PS Automatic Routing ---
    @Test
    fun multilingualRouting_detectsAndRoutesAllFiveLanguageFormsAutomatically() {
        val weatherEn = orchestrator.buildExecutionPlan("weather in Islamabad", emptyList())
        assertEquals(ExecutionRoute.WEATHER_DIRECT, weatherEn.primaryRoute)
        assertEquals("English", weatherEn.languageContextRequirement.detectedProfile.displayName)

        val weatherUr = orchestrator.buildExecutionPlan("لاہور میں موسم کیسا ہے", emptyList())
        assertEquals(ExecutionRoute.WEATHER_DIRECT, weatherUr.primaryRoute)
        assertEquals("Urdu", weatherUr.languageContextRequirement.detectedProfile.displayName)

        val prayerRomanUr = orchestrator.buildExecutionPlan("aaj namaz ka waqt kya hai", emptyList())
        assertEquals(ExecutionRoute.PRAYER_TIMES, prayerRomanUr.primaryRoute)

        val timePashto = orchestrator.buildExecutionPlan("اوس څو بجې دي", emptyList())
        assertEquals(ExecutionRoute.TIME_DIRECT, timePashto.primaryRoute)
        assertEquals("Pashto", timePashto.languageContextRequirement.detectedProfile.displayName)

        val timeRomanPashto = orchestrator.buildExecutionPlan("nan sa neta da", emptyList())
        assertEquals(ExecutionRoute.TIME_DIRECT, timeRomanPashto.primaryRoute)

        val weatherUrAdvice = orchestrator.buildExecutionPlan("لاہور کا موسم کیسا ہے اور کیا میں چھتری ساتھ رکھوں؟", emptyList())
        assertEquals(ExecutionRoute.WEATHER_WITH_GEMINI, weatherUrAdvice.primaryRoute)
        assertTrue(weatherUrAdvice.requiresGemini)

        val pashtoDict = orchestrator.buildExecutionPlan("پښتو معنی resilient", emptyList())
        assertEquals(ExecutionRoute.DICTIONARY_MULTILINGUAL_GEMINI, pashtoDict.primaryRoute)
        assertTrue(pashtoDict.requiresGemini)
    }

    // --- 9. Honest API Failure Handling (Never Claims Success) ---
    @Test
    fun apiFailures_reportHonestFailureStatusWithoutFabricatingResults() {
        val gateway = FakeCapabilityGateway()
        val (vm, _) = createViewModel(gateway)

        // Weather failure -> ExecutionStatus.FAILED & does NOT invoke Gemini or claim temperature
        gateway.nextWeatherResult = Result.failure(RuntimeException("Open-Meteo HTTP 503"))
        dispatchAndAwait(vm, "weather in Peshawar and what should I wear?")
        val weatherFail = vm.lastExecutionRecord.value!!
        assertEquals(ExecutionStatus.FAILED, weatherFail.finalStatus)
        assertFalse(weatherFail.geminiInvoked)
        assertTrue(vm.messages.value.last { it.role == "assistant" }.content.contains("Open-Meteo HTTP 503"))

        // Prayer API QuotaExceeded -> reports honest quota status
        gateway.nextPrayerOutcome = PrayerTimesOutcome.QuotaExceeded("AlAdhan 429 rate limited")
        dispatchAndAwait(vm, "prayer times in Quetta")
        assertEquals(ExecutionStatus.QUOTA_EXCEEDED, vm.lastExecutionRecord.value!!.finalStatus)
        assertTrue(vm.messages.value.last { it.role == "assistant" }.content.contains("429"))

        // Both Translation primary and AI fallback fail -> ExecutionStatus.FAILED
        gateway.nextTranslationOutcome = OnlineTranslationOutcome.Failed("Network timeout")
        gateway.nextGeminiTranslation = Result.failure(RuntimeException("Gemini unreachable"))
        dispatchAndAwait(vm, "translate Good morning to Pashto")
        val transFail = vm.lastExecutionRecord.value!!
        assertEquals(ExecutionStatus.FAILED, transFail.finalStatus)
        assertTrue(vm.messages.value.last { it.role == "assistant" }.content.contains("could not be completed", ignoreCase = true))

        vm.deleteAllUserData()
    }
}
