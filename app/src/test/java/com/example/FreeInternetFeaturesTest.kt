package com.example

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AlphaDatabase
import com.example.data.local.ConversationEntity
import com.example.data.local.MessageEntity
import com.example.data.local.StudyNoteEntity
import com.example.data.network.CurrencyAndUnitConverterService
import com.example.data.network.CurrencyConversionOutcome
import com.example.data.network.CurrencyEndpointConfig
import com.example.data.network.FunContentConfig
import com.example.data.network.FunContentKind
import com.example.data.network.OnlineTranslationOutcome
import com.example.data.network.OnlineTranslatorService
import com.example.data.network.QuotesJokesFactsService
import com.example.data.network.RealTimeSearchService
import com.example.data.network.SearchBackendConfig
import com.example.data.network.TranslatorEndpointConfig
import com.example.data.network.WeatherEndpointConfig
import com.example.data.network.WeatherService
import com.example.data.network.WebSearchOutcome
import com.example.data.remote.BackupCursorStore
import com.example.data.remote.CloudBackupRemotePort
import com.example.data.remote.CloudBackupService
import com.example.data.remote.CloudBackupState
import com.example.data.repository.AiRepository
import com.example.data.repository.CentralAiOrchestrator
import com.example.util.QrLinkSafetyHelper
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FreeInternetFeaturesTest {
    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private lateinit var db: AlphaDatabase

    @Before
    fun setUp() {
        RealTimeSearchService.clearCache()
        WeatherService.clearCache()
        CurrencyAndUnitConverterService.clearCache()

        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"

        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        db = Room.inMemoryDatabaseBuilder(context, AlphaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
        server.stop(0)
    }

    private fun respond(path: String, code: Int = 200, contentType: String = "application/json", body: String) {
        server.createContext(path) { exchange ->
            val bytes = body.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", contentType)
            exchange.sendResponseHeaders(code, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
    }

    // --- 1. Free Real-Time Web Search (Live vs Cached) ---
    @Test
    fun webSearch_cachesLiveResultsAndFallsBackWhenProvidersFail() = runBlocking {
        val failSwitch = AtomicInteger(0)
        server.createContext("/wiki") { ex ->
            if (failSwitch.get() == 0) {
                val json = """
                    {"query":{"search":[{"title":"Kotlin Coroutines","snippet":"Structured concurrency guide","pageid":42}]}}
                """.trimIndent()
                val bytes = json.toByteArray()
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            } else {
                val bytes = "down".toByteArray()
                ex.sendResponseHeaders(503, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
        }
        respond("/fail", code = 503, body = "unavailable")

        val cfg = SearchBackendConfig(
            enablePublicSources = true,
            googleNewsRssBaseUrl = "$baseUrl/fail",
            wikipediaApiBaseUrl = "$baseUrl/wiki",
            hackerNewsApiBaseUrl = "$baseUrl/fail",
            mdnSearchApiBaseUrl = "$baseUrl/fail"
        )

        val live = RealTimeSearchService.searchWebDetailed("kotlin coroutines", count = 3, config = cfg)
        assertTrue(live is WebSearchOutcome.Success)
        live as WebSearchOutcome.Success
        assertFalse(live.isCached)
        assertNull(live.cachedAtMillis)
        assertEquals(1, live.results.size)

        failSwitch.set(1)
        val cached = RealTimeSearchService.searchWebDetailed("kotlin coroutines", count = 3, config = cfg)
        assertTrue(cached is WebSearchOutcome.Success)
        cached as WebSearchOutcome.Success
        assertTrue(cached.isCached)
        assertNotNull(cached.cachedAtMillis)
        assertTrue(cached.providerLabel.contains("Cached"))

        val uncachedFail = RealTimeSearchService.searchWebDetailed("brand new unknown query xyz", count = 3, config = cfg)
        assertTrue(uncachedFail is WebSearchOutcome.Failed)
    }

    // --- 2. Live Weather (Open-Meteo) ---
    @Test
    fun weather_parsesHumidityAndApparentTemp_andRejectsUnknownCity() = runBlocking {
        val weatherSwitch = AtomicInteger(0)
        server.createContext("/geo") { ex ->
            val q = ex.requestURI.query.orEmpty()
            val body = if (q.contains("Lahore")) {
                """{"results":[{"name":"Lahore","country":"Pakistan","admin1":"Punjab","latitude":31.55,"longitude":74.35}]}"""
            } else {
                """{"results":[]}"""
            }
            val bytes = body.toByteArray()
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.createContext("/forecast") { ex ->
            if (weatherSwitch.get() == 0) {
                val body = """
                    {"current":{"time":"2026-12-19T12:00","temperature_2m":24.5,"relative_humidity_2m":62,"apparent_temperature":25.1,"weather_code":2,"wind_speed_10m":11.4}}
                """.trimIndent()
                val bytes = body.toByteArray()
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            } else {
                val bytes = "err".toByteArray()
                ex.sendResponseHeaders(500, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
        }

        val cfg = WeatherEndpointConfig(
            geocodingApiBaseUrl = "$baseUrl/geo",
            forecastApiBaseUrl = "$baseUrl/forecast"
        )

        val liveRes = WeatherService.fetchWeather("Lahore", config = cfg, nowMillis = 1000L)
        assertTrue(liveRes.isSuccess)
        val info = liveRes.getOrThrow()
        assertEquals("Lahore", info.cityName)
        assertEquals("Pakistan", info.country)
        assertEquals(24.5, info.temperatureC, 0.01)
        assertEquals(62, info.humidityPercent)
        assertEquals(25.1, info.apparentTempC!!, 0.01)
        assertEquals(11.4, info.windSpeed, 0.01)
        assertFalse(info.isCached)

        // Unknown city MUST fail instead of returning Islamabad weather
        val unknownRes = WeatherService.fetchWeather("NotARealCity999", config = cfg)
        assertTrue(unknownRes.isFailure)

        // Offline fallback returns cached entry explicitly marked isCached=true
        weatherSwitch.set(1)
        val cachedRes = WeatherService.fetchWeather("Lahore", config = cfg, nowMillis = 60_000L)
        assertTrue(cachedRes.isSuccess)
        assertTrue(cachedRes.getOrThrow().isCached)

        // Legacy payload compatibility check
        val legacy = WeatherService.parseOpenMeteoResponse(
            """{"current_weather":{"temperature":18.0,"windspeed":9.0,"weathercode":0}}""",
            resolvedName = "Haripur"
        )
        assertEquals(18.0, legacy.temperatureC, 0.01)
        assertNull(legacy.humidityPercent)

        // Multilingual city extraction
        val orch = CentralAiOrchestrator(AiRepository(null), db.alphaDao(), db.studentDao())
        assertEquals("Karachi", orch.extractCityForWeather("Karachi ka mausam kya hai"))
        assertEquals("London", orch.extractCityForWeather("weather in London today"))
    }

    // --- 3. AI Image Recognition / Vision Honest Failure Formatting ---
    @Test
    fun visionErrors_areReportedHonestlyNeverFakingSuccess() {
        val quotaMsg = AiRepository.formatServiceFailureMessage(
            IllegalStateException("HTTP 429 RESOURCE_EXHAUSTED quota exceeded"),
            isImageRequest = true
        )
        assertTrue(quotaMsg.contains("AI image analysis"))
        assertTrue(quotaMsg.contains("quota", ignoreCase = true))

        val appCheckMsg = AiRepository.formatServiceFailureMessage(
            IllegalStateException("Firebase App Check token rejected"),
            isImageRequest = true
        )
        assertTrue(appCheckMsg.contains("App Check"))

        val netMsg = AiRepository.formatServiceFailureMessage(
            IllegalStateException("Unable to resolve host"),
            isImageRequest = true
        )
        assertTrue(netMsg.contains("internet connection", ignoreCase = true))
    }

    // --- 4. Online Multilingual Translator ---
    @Test
    fun translator_handlesSuccess_quota429_malformed_andLimits() = runBlocking {
        respond(
            "/tr-ok",
            body = """{"responseStatus":200,"responseData":{"translatedText":"ہیلو دنیا","detectedLanguage":"en"}}"""
        )
        respond("/tr-429", code = 429, body = """{"responseStatus":429}""")
        respond(
            "/tr-quota-flag",
            body = """{"responseStatus":200,"quotaFinished":true,"responseDetails":"MYMEMORY WARNING: USED ALL AVAILABLE FREE TRANSLATIONS"}"""
        )
        respond("/tr-bad", body = "not json {{{")

        val ok = OnlineTranslatorService.translate(
            text = "Hello world",
            targetLanguage = "Urdu",
            config = TranslatorEndpointConfig(myMemoryBaseUrl = "$baseUrl/tr-ok")
        )
        assertTrue(ok is OnlineTranslationOutcome.Success)
        ok as OnlineTranslationOutcome.Success
        assertEquals("ہیلو دنیا", ok.result.translatedText)
        assertEquals("English", ok.result.detectedSourceLabel)
        assertTrue(ok.result.usageNote.contains("not unlimited", ignoreCase = true))

        val q429 = OnlineTranslatorService.translate(
            text = "Hello",
            targetLanguage = "Pashto",
            config = TranslatorEndpointConfig(myMemoryBaseUrl = "$baseUrl/tr-429")
        )
        assertTrue(q429 is OnlineTranslationOutcome.QuotaExceeded)

        val qFlag = OnlineTranslatorService.translate(
            text = "Hello",
            targetLanguage = "Arabic",
            config = TranslatorEndpointConfig(myMemoryBaseUrl = "$baseUrl/tr-quota-flag")
        )
        assertTrue(qFlag is OnlineTranslationOutcome.QuotaExceeded)

        val bad = OnlineTranslatorService.translate(
            text = "Hello",
            targetLanguage = "French",
            config = TranslatorEndpointConfig(myMemoryBaseUrl = "$baseUrl/tr-bad")
        )
        assertTrue(bad is OnlineTranslationOutcome.Failed)

        val tooLong = OnlineTranslatorService.translate(
            text = "a".repeat(520),
            targetLanguage = "Urdu"
        )
        assertTrue(tooLong is OnlineTranslationOutcome.Failed)

        assertEquals("ps", OnlineTranslatorService.resolveLanguageCode("پښتو"))
        assertEquals("ur", OnlineTranslatorService.resolveLanguageCode("اردو"))
        assertTrue(OnlineTranslatorService.isRomanUrduRequested("Roman Urdu"))
        assertEquals("good morning", OnlineTranslatorService.extractPhraseToTranslate("translate 'good morning' to urdu"))
    }

    // --- 5. Currency & Unit Converter ---
    @Test
    fun currencyAndUnitConverter_supportsLiveCachedRates_andOfflineUnits() = runBlocking {
        val currSwitch = AtomicInteger(0)
        server.createContext("/fx/USD") { ex ->
            if (currSwitch.get() == 0) {
                val json = """
                    {"result":"success","base_code":"USD","time_last_update_utc":"Sat, 19 Dec 2026 00:00:00 +0000","rates":{"USD":1.0,"PKR":278.5,"EUR":0.92,"GBP":0.79}}
                """.trimIndent()
                val bytes = json.toByteArray()
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            } else {
                val bytes = "down".toByteArray()
                ex.sendResponseHeaders(503, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
        }
        respond("/fx/JPY", code = 503, body = "down")

        val cfg = CurrencyEndpointConfig(exchangeRateApiBaseUrl = "$baseUrl/fx")
        val live = CurrencyAndUnitConverterService.convertCurrency(10.0, "USD", "PKR", config = cfg)
        assertTrue(live is CurrencyConversionOutcome.Success)
        live as CurrencyConversionOutcome.Success
        assertFalse(live.result.isCached)
        assertEquals(2785.0, live.result.convertedAmount, 0.01)
        assertTrue(live.result.rateDateUtc.contains("2026"))

        // Live down -> returns cached rate marked isCached=true
        currSwitch.set(1)
        val cached = CurrencyAndUnitConverterService.convertCurrency(10.0, "USD", "EUR", config = cfg)
        assertTrue(cached is CurrencyConversionOutcome.Success)
        assertTrue((cached as CurrencyConversionOutcome.Success).result.isCached)
        assertEquals(9.2, cached.result.convertedAmount, 0.01)

        // Uncached currency while down -> honest failure
        val fail = CurrencyAndUnitConverterService.convertCurrency(100.0, "JPY", "USD", config = cfg)
        assertTrue(fail is CurrencyConversionOutcome.Failed)

        // Unit conversion accuracy
        assertEquals(1.0, CurrencyAndUnitConverterService.convertUnit(1000.0, "m", "km").getOrThrow().convertedAmount, 0.0001)
        assertEquals(32.0, CurrencyAndUnitConverterService.convertUnit(0.0, "C", "F").getOrThrow().convertedAmount, 0.0001)
        assertEquals(272.25, CurrencyAndUnitConverterService.convertUnit(1.0, "marla", "sqft").getOrThrow().convertedAmount, 0.1)
        assertTrue(CurrencyAndUnitConverterService.convertUnit(5.0, "kg", "km").isFailure)

        // Query parsing & avoiding code conversion hijack
        val parsedUsd = CurrencyAndUnitConverterService.parseConversionQuery("100 USD to PKR")
        assertEquals(CurrencyAndUnitConverterService.ParsedConversionQuery.Currency(100.0, "USD", "PKR"), parsedUsd)
        val parsedUnit = CurrencyAndUnitConverterService.parseConversionQuery("convert 5 km into miles")
        assertEquals(CurrencyAndUnitConverterService.ParsedConversionQuery.Unit(5.0, "km", "miles"), parsedUnit)
        assertNull(CurrencyAndUnitConverterService.parseConversionQuery("convert python code to kotlin"))
    }

    // --- 6. Quotes, Jokes & Tech Facts ---
    @Test
    fun quotesJokesFacts_liveApisAndUrduCuratedFallback() = runBlocking {
        respond("/joke", body = """{"error":false,"type":"twopart","setup":"Why Java?","delivery":"No C#."}""")
        respond("/quote", body = """[{"q":"Keep building.","a":"Habib"}]""")
        respond("/fact", body = """{"text":"HTTP 418 means I'm a teapot.","source":"RFC 2324"}""")
        respond("/down", code = 500, body = "err")

        val cfg = FunContentConfig(
            jokeApiBaseUrl = "$baseUrl/joke",
            quoteApiBaseUrl = "$baseUrl/quote",
            factApiBaseUrl = "$baseUrl/fact"
        )
        val joke = QuotesJokesFactsService.fetch(FunContentKind.JOKE, preferUrdu = false, config = cfg)
        assertTrue(joke.isLive)
        assertTrue(joke.text.contains("Why Java?"))

        val quote = QuotesJokesFactsService.fetch(FunContentKind.QUOTE, preferUrdu = false, config = cfg)
        assertTrue(quote.isLive)
        assertEquals("Keep building.", quote.text)

        val fact = QuotesJokesFactsService.fetch(FunContentKind.TECH_FACT, preferUrdu = false, config = cfg)
        assertTrue(fact.isLive)
        assertTrue(fact.text.contains("418"))

        val urduQuote = QuotesJokesFactsService.fetch(FunContentKind.QUOTE, preferUrdu = true, config = cfg, seedIndex = 0)
        assertFalse(urduQuote.isLive)
        assertEquals("Urdu", urduQuote.language)

        val offlineFact = QuotesJokesFactsService.fetch(
            FunContentKind.TECH_FACT,
            preferUrdu = false,
            config = FunContentConfig(factApiBaseUrl = "$baseUrl/down"),
            seedIndex = 1
        )
        assertFalse(offlineFact.isLive)
        assertNotNull(offlineFact.fallbackNote)
    }

    // --- 7. Cloud Sync & Notes Backup (Isolation, Incremental Quota, Retry) ---
    @Test
    fun cloudBackup_enforcesUserIsolation_incrementalQuota_andOfflineSafety() = runBlocking {
        val noteA = StudyNoteEntity(id = "n1", userId = "userA", subject = "CS", title = "OOP", noteType = "SUMMARY", content = "Classes and objects", updatedAt = 100L)
        val noteB = StudyNoteEntity(id = "n2", userId = "userB", subject = "Math", title = "Algebra", noteType = "SUMMARY", content = "Private note B", updatedAt = 200L)
        db.studentDao().upsertStudyNote(noteA)
        db.studentDao().upsertStudyNote(noteB)

        val convA = ConversationEntity(id = "c1", userId = "userA", title = "Chat A", updatedAt = 100L)
        val msgA = MessageEntity(id = "m1", conversationId = "c1", userId = "userA", role = "user", content = "Hello backup")
        db.alphaDao().insertConversation(convA)
        db.alphaDao().insertMessage(msgA)

        val fakeRemote = FakeCloudBackupRemote(authUid = "userA")
        val cursor = InMemoryBackupCursorStore()
        val service = CloudBackupService(
            alphaDao = db.alphaDao(),
            studentDao = db.studentDao(),
            remote = fakeRemote,
            cursorStore = cursor,
            baseRetryDelayMs = 1L
        )

        // Offline preserves Room data & reports Offline state
        val offRes = service.syncBackup("userA", isOnline = false)
        assertTrue(offRes.isFailure)
        assertTrue(service.state.value is CloudBackupState.Offline)

        // Cross-user attempt refused strictly
        val mismatchRes = service.syncBackup("userB", isOnline = true)
        assertTrue(mismatchRes.isFailure)
        assertTrue(mismatchRes.exceptionOrNull() is SecurityException)

        // Local guest remains LocalOnly
        val localRes = service.syncBackup("local_user_1", isOnline = true)
        assertTrue(localRes.isFailure)
        assertEquals(CloudBackupState.LocalOnly, service.state.value)

        // First online sync uploads ONLY User A's note/chat/message (with transient retry on note write)
        fakeRemote.failNextNoteWrites = 1
        val firstSync = service.syncBackup("userA", isOnline = true)
        assertTrue(firstSync.isSuccess)
        val s1 = firstSync.getOrThrow()
        assertEquals(1, s1.notesPushed)
        assertEquals(1, s1.conversationsPushed)
        assertEquals(1, s1.messagesPushed)
        assertTrue(fakeRemote.notesByUser["userA"]!!.containsKey("note_n1"))
        assertNull(fakeRemote.notesByUser["userB"])

        // Second sync skips unchanged records -> zero redundant writes (Spark quota friendly!)
        val secondSync = service.syncBackup("userA", isOnline = true)
        assertTrue(secondSync.isSuccess)
        val s2 = secondSync.getOrThrow()
        assertEquals(0, s2.notesPushed)
        assertEquals(0, s2.conversationsPushed)
        assertEquals(0, s2.messagesPushed)
        assertTrue(s2.skippedUnchanged >= 3)

        // Encoded note JSON fits strictly inside firestore.rules 4000-char limit even for huge notes
        val hugeNote = noteA.copy(content = "x".repeat(9000))
        val encoded = CloudBackupService.encodeNoteToMemoryJson(hugeNote)
        assertTrue(encoded.length <= 4000)
        val decoded = CloudBackupService.decodeNoteFromMemoryJson("userA", "note_n1", encoded)
        assertNotNull(decoded)
        assertEquals("OOP", decoded!!.title)
    }

    // --- 8. QR & Barcode Scanner Link Safety ---
    @Test
    fun qrLinkSafety_blocksDangerousSchemesAndRequiresConfirmationForHttpLinks() {
        val safeHttps = QrLinkSafetyHelper.evaluate("https://kotlinlang.org/docs")
        assertTrue(safeHttps.isUrl)
        assertTrue(safeHttps.isSafeExternalLink)
        assertEquals("kotlinlang.org", safeHttps.host)
        assertNull(safeHttps.warningMessage)

        val plainHttp = QrLinkSafetyHelper.evaluate("http://example.com/info")
        assertTrue(plainHttp.isSafeExternalLink)
        assertNotNull(plainHttp.warningMessage)

        listOf(
            "javascript:alert(1)",
            "file:///etc/passwd",
            "intent://scan/#Intent;scheme=foo;end",
            "content://com.example/secret",
            "data:text/html,<script>alert(1)</script>"
        ).forEach { bad ->
            val ev = QrLinkSafetyHelper.evaluate(bad)
            assertFalse("Should block $bad", ev.isSafeExternalLink)
            assertNotNull(ev.warningMessage)
        }

        val plainText = QrLinkSafetyHelper.evaluate("WIFI:S:HomeNet;T:WPA;P:12345;;")
        assertFalse(plainText.isUrl)
        assertFalse(plainText.isSafeExternalLink)

        assertEquals("QR Code", QrLinkSafetyHelper.formatBarcodeName(256))
        assertEquals("EAN-13", QrLinkSafetyHelper.formatBarcodeName(32))
        assertTrue(QrLinkSafetyHelper.isQrScannerPrompt("scan qr code please"))
        assertTrue(QrLinkSafetyHelper.isQrScannerPrompt("کیو آر اسکین"))
    }

    // --- Phase 2 Regression Tests ---

    @Test
    fun webSearch_persistentCache_strictExpiry_andMultilingualLocale() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val failSwitch = AtomicInteger(0)
        server.createContext("/wiki-p2") { ex ->
            if (failSwitch.get() == 0) {
                val json = """{"query":{"search":[{"title":"Android Compose","snippet":"Declarative UI","pageid":7}]}}"""
                val bytes = json.toByteArray()
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            } else {
                val bytes = "down".toByteArray()
                ex.sendResponseHeaders(503, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
        }
        respond("/fail-p2", code = 503, body = "down")

        RealTimeSearchService.initPersistentCache(ctx)
        RealTimeSearchService.clearCache()

        val cfg = SearchBackendConfig(
            enablePublicSources = true,
            googleNewsRssBaseUrl = "$baseUrl/fail-p2",
            wikipediaApiBaseUrl = "$baseUrl/wiki-p2",
            hackerNewsApiBaseUrl = "$baseUrl/fail-p2",
            mdnSearchApiBaseUrl = "$baseUrl/fail-p2",
            cacheTtlMs = 15L * 60L * 1000L
        )
        val t0 = 1_700_000_000_000L
        val live = RealTimeSearchService.searchWebDetailed("android compose", count = 3, config = cfg, nowMillis = t0)
        assertTrue(live is WebSearchOutcome.Success)

        // Simulate restart by re-initializing persistent cache from SharedPreferences
        RealTimeSearchService.initPersistentCache(ctx)
        val offlineValid = RealTimeSearchService.getCachedSearch("android compose", count = 3, nowMillis = t0 + 5 * 60_000L)
        assertNotNull(offlineValid)
        assertTrue(offlineValid!!.isCached)

        // Expired strictly past cacheTtlMs (no *8 grace window)
        failSwitch.set(1)
        val expiredFallback = RealTimeSearchService.searchWebDetailed(
            "android compose",
            count = 3,
            config = cfg,
            nowMillis = t0 + 16 * 60_000L
        )
        assertTrue(expiredFallback is WebSearchOutcome.Failed)
        assertNull(RealTimeSearchService.getCachedSearch("android compose", count = 3, nowMillis = t0 + 16 * 60_000L))

        // Honest multilingual locale routing (Urdu / Pashto / English)
        val urLocale = RealTimeSearchService.resolveSearchLocale("پاکستان کی تازہ ترین خبریں")
        assertEquals("ur", urLocale.newsHl)
        assertTrue(urLocale.wikipediaBaseUrl.contains("ur.wikipedia.org"))

        val psLocale = RealTimeSearchService.resolveSearchLocale("د پښتو خبرونه")
        assertTrue(psLocale.wikipediaBaseUrl.contains("ps.wikipedia.org"))
        assertNotNull(psLocale.localeNote)

        val enLocale = RealTimeSearchService.resolveSearchLocale("latest kotlin release")
        assertEquals("en-US", enLocale.newsHl)
        assertTrue(enLocale.wikipediaBaseUrl.contains("en.wikipedia.org"))
    }

    @Test
    fun weather_persistentCache_strictExpiry_andUnknownCityPreserved() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val down = AtomicInteger(0)
        server.createContext("/geo-p2") { ex ->
            val q = ex.requestURI.query.orEmpty()
            val body = if (q.contains("Islamabad")) {
                """{"results":[{"name":"Islamabad","country":"Pakistan","latitude":33.7,"longitude":73.1}]}"""
            } else {
                """{"results":[]}"""
            }
            val bytes = body.toByteArray()
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.createContext("/fc-p2") { ex ->
            if (down.get() == 0) {
                val body = """{"current":{"temperature_2m":21.0,"relative_humidity_2m":50,"apparent_temperature":20.5,"weather_code":1,"wind_speed_10m":8.0}}"""
                val bytes = body.toByteArray()
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            } else {
                val bytes = "down".toByteArray()
                ex.sendResponseHeaders(503, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
        }
        WeatherService.initPersistentCache(ctx)
        WeatherService.clearCache()

        val cfg = WeatherEndpointConfig(
            geocodingApiBaseUrl = "$baseUrl/geo-p2",
            forecastApiBaseUrl = "$baseUrl/fc-p2",
            cacheTtlMs = 15L * 60L * 1000L
        )
        val t0 = 1_700_000_000_000L
        assertTrue(WeatherService.fetchWeather("Islamabad", config = cfg, nowMillis = t0).isSuccess)

        // Reload from SharedPreferences
        WeatherService.initPersistentCache(ctx)
        val cachedValid = WeatherService.getCachedWeather("Islamabad", nowMillis = t0 + 10 * 60_000L)
        assertNotNull(cachedValid)
        assertTrue(cachedValid!!.isCached)

        // Unknown city never falls back to cached weather
        assertTrue(WeatherService.fetchWeather("FakeTownXYZ", config = cfg, nowMillis = t0 + 1000L).isFailure)

        // Expired strictly after 15 minutes even when API is down
        down.set(1)
        assertTrue(WeatherService.fetchWeather("Islamabad", config = cfg, nowMillis = t0 + 16 * 60_000L).isFailure)
        assertNull(WeatherService.getCachedWeather("Islamabad", nowMillis = t0 + 16 * 60_000L))
    }

    @Test
    fun aiVision_payloadConstruction_promptEnhancement_andModelFallback() = runBlocking {
        val repo = AiRepository(null)

        val enhanced = repo.buildVisionEnhancedPrompt("Read this receipt", hasImageAttachment = true)
        assertTrue(enhanced.contains("Read this receipt"))
        assertTrue(enhanced.contains("OCR"))
        assertEquals("Plain text prompt", repo.buildVisionEnhancedPrompt("Plain text prompt", hasImageAttachment = false))

        // Bytes + mimeType payload
        val byteContent = repo.buildUserInputContent(
            userInputText = "Explain screenshot",
            attachmentBytes = byteArrayOf(1, 2, 3, 4),
            attachmentMimeType = "image/png"
        )
        assertEquals("user", byteContent.role)
        assertEquals(2, byteContent.parts.size)

        // Text-only payload
        val textContent = repo.buildUserInputContent(userInputText = "Hello")
        assertEquals(1, textContent.parts.size)

        // Bitmap payload
        val bmp = android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888)
        val bmpContent = repo.buildUserInputContent(
            userInputText = "Describe image",
            attachmentBitmap = bmp
        )
        assertEquals(2, bmpContent.parts.size)

        // Fallback triggers on primary model timeout
        var fallbackUsed = 0
        val outTimeout = repo.runWithFallbackActions(
            primaryCall = {
                kotlinx.coroutines.delay(200L)
                "primary-too-slow"
            },
            fallbackCall = {
                fallbackUsed++
                "fallback-ok"
            },
            primaryTimeoutMs = 20L,
            fallbackTimeoutMs = 500L
        )
        assertEquals("fallback-ok", outTimeout)
        assertEquals(1, fallbackUsed)

        // Non-transient App Check error does NOT silently trigger fallback
        assertFalse(repo.isTransientAiFailure(IllegalStateException("App Check rejected")))
        var appCheckFallback = 0
        try {
            repo.runWithFallbackActions(
                primaryCall = { throw IllegalStateException("App Check rejected") },
                fallbackCall = {
                    appCheckFallback++
                    "should-not-run"
                }
            )
            fail("Expected App Check error to propagate")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("App Check"))
        }
        assertEquals(0, appCheckFallback)
    }

    @Test
    fun translator_matchesSourceFallback_pashtoUrduRomanUrdu_andExtraction() = runBlocking {
        respond(
            "/tr-autodetect-match",
            body = """{"responseStatus":200,"responseData":{"translatedText":"Good morning","detectedLanguage":""},"matches":[{"source":"ur-PK","target":"en-GB"}]}"""
        )
        respond(
            "/tr-roman",
            body = """{"responseStatus":200,"responseData":{"translatedText":"آپ کیسے ہیں","detectedLanguage":"en"}}"""
        )
        respond(
            "/tr-ps",
            body = """{"responseStatus":200,"responseData":{"translatedText":"ستړي مه شئ","detectedLanguage":"en"}}"""
        )

        val autoDetected = OnlineTranslatorService.translate(
            text = "صبح بخیر",
            sourceLanguage = null,
            targetLanguage = "English",
            config = TranslatorEndpointConfig(myMemoryBaseUrl = "$baseUrl/tr-autodetect-match")
        )
        assertTrue(autoDetected is OnlineTranslationOutcome.Success)
        assertEquals("Urdu", (autoDetected as OnlineTranslationOutcome.Success).result.detectedSourceLabel)

        val roman = OnlineTranslatorService.translate(
            text = "How are you",
            targetLanguage = "Roman Urdu",
            config = TranslatorEndpointConfig(myMemoryBaseUrl = "$baseUrl/tr-roman")
        )
        assertTrue(roman is OnlineTranslationOutcome.Success)
        roman as OnlineTranslationOutcome.Success
        assertTrue(roman.result.isRomanUrduNotice)
        assertEquals("آپ کیسے ہیں", roman.result.translatedText)

        val pashto = OnlineTranslatorService.translate(
            text = "Hello",
            targetLanguage = "Pashto",
            config = TranslatorEndpointConfig(myMemoryBaseUrl = "$baseUrl/tr-ps")
        )
        assertTrue(pashto is OnlineTranslationOutcome.Success)
        assertEquals("ستړي مه شئ", (pashto as OnlineTranslationOutcome.Success).result.translatedText)

        assertEquals("good night", OnlineTranslatorService.extractPhraseToTranslate("translate 'good night' to pashto"))
    }

    @Test
    fun currency_strictOneHourTtl_persistence_andUrduPashtoQueries() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val down = AtomicInteger(0)
        server.createContext("/fx-p2/USD") { ex ->
            if (down.get() == 0) {
                val json = """{"result":"success","base_code":"USD","time_last_update_utc":"Sat, 19 Dec 2026 00:00:00 +0000","rates":{"USD":1.0,"PKR":278.0,"EUR":0.90}}"""
                val bytes = json.toByteArray()
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            } else {
                val bytes = "down".toByteArray()
                ex.sendResponseHeaders(503, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
        }
        respond("/fx-p2/EUR", code = 503, body = "down")

        CurrencyAndUnitConverterService.initPersistentCache(ctx)
        CurrencyAndUnitConverterService.clearCache()

        val cfg = CurrencyEndpointConfig(
            exchangeRateApiBaseUrl = "$baseUrl/fx-p2",
            cacheTtlMs = 60L * 60L * 1000L
        )
        val t0 = 1_700_000_000_000L
        val live = CurrencyAndUnitConverterService.convertCurrency(100.0, "USD", "PKR", config = cfg, nowMillis = t0)
        assertTrue(live is CurrencyConversionOutcome.Success)

        // Reload persisted cache and verify still valid at 30 minutes
        CurrencyAndUnitConverterService.initPersistentCache(ctx)
        down.set(1)
        val validCached = CurrencyAndUnitConverterService.convertCurrency(100.0, "USD", "PKR", config = cfg, nowMillis = t0 + 30 * 60_000L)
        assertTrue(validCached is CurrencyConversionOutcome.Success)
        assertTrue((validCached as CurrencyConversionOutcome.Success).result.isCached)

        // Past 1 hour TTL: direct & USD cross-rate MUST both fail with explicit expired message
        val expiredDirect = CurrencyAndUnitConverterService.convertCurrency(100.0, "USD", "PKR", config = cfg, nowMillis = t0 + 61 * 60_000L)
        assertTrue(expiredDirect is CurrencyConversionOutcome.Failed)
        assertTrue((expiredDirect as CurrencyConversionOutcome.Failed).reason.contains("expired", ignoreCase = true))

        val expiredCross = CurrencyAndUnitConverterService.convertCurrency(100.0, "EUR", "PKR", config = cfg, nowMillis = t0 + 61 * 60_000L)
        assertTrue(expiredCross is CurrencyConversionOutcome.Failed)

        // Urdu, Roman Urdu, and Pashto conversion queries
        assertEquals(
            CurrencyAndUnitConverterService.ParsedConversionQuery.Currency(100.0, "USD", "PKR"),
            CurrencyAndUnitConverterService.parseConversionQuery("100 dollar pkr mein kitne")
        )
        assertEquals(
            CurrencyAndUnitConverterService.ParsedConversionQuery.Currency(50.0, "EUR", "PKR"),
            CurrencyAndUnitConverterService.parseConversionQuery("50 euro pkr me")
        )
        assertEquals(
            CurrencyAndUnitConverterService.ParsedConversionQuery.Currency(100.0, "USD", "PKR"),
            CurrencyAndUnitConverterService.parseConversionQuery("100 ڈالر روپے میں کتنے")
        )
        assertEquals(
            CurrencyAndUnitConverterService.ParsedConversionQuery.Currency(100.0, "USD", "AFN"),
            CurrencyAndUnitConverterService.parseConversionQuery("100 ڈالر په افغانیو کې")
        )
        assertEquals(
            CurrencyAndUnitConverterService.ParsedConversionQuery.Currency(100.0, "USD", "PKR"),
            CurrencyAndUnitConverterService.parseConversionQuery("100 usd pkr ته")
        )
    }

    @Test
    fun quotesJokesFacts_protectsGeminiPrompts_supportsPashto_andDetectsZenQuotesRateLimit() = runBlocking {
        // Analytical/generative prompts MUST stay on Gemini (detectKind == null)
        assertNull(QuotesJokesFactsService.detectKind("Explain this quote: knowledge is power"))
        assertNull(QuotesJokesFactsService.detectKind("Write a motivational speech for students"))
        assertNull(QuotesJokesFactsService.detectKind("Give me a quote from Shakespeare about courage"))

        // Pashto detection & curated bank
        val pashtoLang = QuotesJokesFactsService.detectRequestedLanguage("پښتو کې یوه ټوکه ووایه")
        assertEquals(com.example.data.network.FunContentLanguage.PASHTO, pashtoLang)
        val pashtoQuote = QuotesJokesFactsService.fetch(
            kind = FunContentKind.QUOTE,
            language = com.example.data.network.FunContentLanguage.PASHTO,
            seedIndex = 0
        )
        assertFalse(pashtoQuote.isLive)
        assertEquals("Pashto", pashtoQuote.language)
        assertTrue(pashtoQuote.text.isNotBlank())

        // ZenQuotes HTTP-200 rate-limit payload falls back cleanly
        respond(
            "/quote-ratelimit",
            code = 200,
            body = """[{"q":"Too many requests. Obtain an auth key for unlimited access.","a":"zenquotes.io"}]"""
        )
        val limited = QuotesJokesFactsService.fetch(
            kind = FunContentKind.QUOTE,
            language = com.example.data.network.FunContentLanguage.ENGLISH,
            config = FunContentConfig(quoteApiBaseUrl = "$baseUrl/quote-ratelimit"),
            seedIndex = 0
        )
        assertFalse(limited.isLive)
        assertNotNull(limited.fallbackNote)
    }

    @Test
    fun cloudBackup_chunksLargeNotes_handlesDeletes_restoresChatsAndReportsDeferred() = runBlocking {
        val hugeText = "A".repeat(4500) + "B".repeat(4500)
        val hugeNote = StudyNoteEntity(
            id = "huge1",
            userId = "userA",
            subject = "Physics",
            title = "Optics",
            noteType = "SUMMARY",
            content = hugeText,
            updatedAt = 500L
        )
        val chunked = CloudBackupService.encodeNoteToMemoryChunks(hugeNote)
        assertFalse(chunked.wasTruncatedAtMaxChunks)
        assertTrue(chunked.chunks.size >= 3)
        chunked.chunks.forEach { assertTrue(it.contentJson.length <= 4000) }

        val merged = CloudBackupService.decodeAndMergeNoteRecords(
            expectedUserId = "userA",
            records = chunked.chunks.map {
                com.example.data.remote.RemoteNoteRecord(
                    docId = it.docId,
                    key = it.key,
                    contentJson = it.contentJson,
                    isDeleted = false,
                    clientUpdatedAtMs = 500L
                )
            }
        )
        assertEquals(1, merged.activeNotes.size)
        assertEquals(hugeText, merged.activeNotes.first().content)

        // Note exceeding MAX_NOTE_CHUNKS flags truncation warning (never silent)
        val giantNote = hugeNote.copy(id = "giant1", content = "Z".repeat(40_000))
        val giantEncoded = CloudBackupService.encodeNoteToMemoryChunks(giantNote)
        assertTrue(giantEncoded.wasTruncatedAtMaxChunks)
        val giantMerged = CloudBackupService.decodeAndMergeNoteRecords(
            expectedUserId = "userA",
            records = giantEncoded.chunks.map {
                com.example.data.remote.RemoteNoteRecord(it.docId, it.key, it.contentJson, false, 600L)
            }
        )
        assertTrue(giantMerged.incompleteWarnings.isNotEmpty())

        // Soft-delete sync + conversation/message restore + deferred cap reporting
        val remote = FakeCloudBackupRemote(authUid = "userA")
        val cursor = InMemoryBackupCursorStore()
        val service = CloudBackupService(
            alphaDao = db.alphaDao(),
            studentDao = db.studentDao(),
            remote = remote,
            cursorStore = cursor,
            maxConversationsPerRun = 1,
            maxMessagesPerRun = 1,
            baseRetryDelayMs = 1L
        )
        db.studentDao().upsertStudyNote(hugeNote)
        db.alphaDao().insertConversation(ConversationEntity(id = "c_local_1", userId = "userA", title = "Local 1", updatedAt = 300L))
        db.alphaDao().insertConversation(ConversationEntity(id = "c_local_2", userId = "userA", title = "Local 2", updatedAt = 100L))
        db.alphaDao().insertMessage(MessageEntity(id = "m_l1", conversationId = "c_local_1", userId = "userA", role = "user", content = "Hi 1"))
        db.alphaDao().insertMessage(MessageEntity(id = "m_l2", conversationId = "c_local_1", userId = "userA", role = "user", content = "Hi 2"))

        val sync1 = service.syncBackup("userA", isOnline = true).getOrThrow()
        assertEquals(1, sync1.notesPushed)
        assertTrue((remote.notesByUser["userA"]?.size ?: 0) >= 3)
        assertEquals(1, sync1.deferredConversations)
        assertEquals(1, sync1.deferredMessages)
        assertTrue(service.state.value is CloudBackupState.Synced)
        assertEquals(1, (service.state.value as CloudBackupState.Synced).deferredConversations)

        // Delete local note -> next sync marks remote chunks deleted
        db.studentDao().deleteStudyNote("huge1")
        val sync2 = service.syncBackup("userA", isOnline = true).getOrThrow()
        assertTrue(sync2.notesDeletedSynced >= 1)

        // Clean DB restores conversation & message from cloud (strictly per-user)
        val freshDb = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AlphaDatabase::class.java
        ).allowMainThreadQueries().build()
        try {
            val restoreService = CloudBackupService(
                alphaDao = freshDb.alphaDao(),
                studentDao = freshDb.studentDao(),
                remote = remote,
                cursorStore = InMemoryBackupCursorStore(),
                baseRetryDelayMs = 1L
            )
            val restored = restoreService.syncBackup("userA", isOnline = true).getOrThrow()
            assertTrue(restored.conversationsPulled >= 1)
            assertTrue(restored.messagesPulled >= 1)
        } finally {
            freshDb.close()
        }
    }

    @Test
    fun qrLinkSafety_warnsOnUserInfoPhishingUrl() {
        val phishing = QrLinkSafetyHelper.evaluate("https://google.com@evil.example/login")
        assertTrue(phishing.isUrl)
        assertEquals("evil.example", phishing.host)
        assertNotNull(phishing.warningMessage)
        assertTrue(phishing.warningMessage.orEmpty().contains("evil.example"))
        assertTrue(phishing.warningMessage.orEmpty().contains("userinfo", ignoreCase = true))
    }

    // --- Phase 3.1 Regression Tests ---

    @Test
    fun wikipedia_derivesHostFromBaseUrl_forEnglishUrduAndPashto() {
        val sampleJson = """{"query":{"search":[{"title":"Test","snippet":"Snippet","pageid":608,"timestamp":"2026-12-01T00:00:00Z"}]}}"""

        val en = RealTimeSearchService.parseWikipediaSearchResponse(sampleJson, 3, "https://en.wikipedia.org/w/api.php")
        assertEquals("https://en.wikipedia.org/?curid=608", en.single().link)
        assertEquals("Wikipedia", en.single().source)

        val ur = RealTimeSearchService.parseWikipediaSearchResponse(sampleJson, 3, "https://ur.wikipedia.org/w/api.php")
        assertEquals("https://ur.wikipedia.org/?curid=608", ur.single().link)
        assertEquals("Wikipedia (Urdu)", ur.single().source)

        val ps = RealTimeSearchService.parseWikipediaSearchResponse(sampleJson, 3, "https://ps.wikipedia.org/w/api.php")
        assertEquals("https://ps.wikipedia.org/?curid=608", ps.single().link)
        assertEquals("Wikipedia (Pashto)", ps.single().source)
    }

    @Test
    fun wikipedia_http200ErrorPayload_isTreatedAsFailureAndUsesCache() = runBlocking {
        val switch = AtomicInteger(0)
        server.createContext("/wiki-p31") { ex ->
            val body = when (switch.get()) {
                0 -> """{"query":{"search":[{"title":"Compose UI","snippet":"Modern Android UI","pageid":42}]}}"""
                1 -> """{"error":{"code":"cirrussearch-too-busy-error","info":"Search is currently too busy."}}"""
                else -> """{"error":"unexpected-string-error"}"""
            }
            val bytes = body.toByteArray()
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        respond("/fail-p31", code = 503, body = "unavailable")

        val cfg = SearchBackendConfig(
            enablePublicSources = true,
            googleNewsRssBaseUrl = "$baseUrl/fail-p31",
            wikipediaApiBaseUrl = "$baseUrl/wiki-p31",
            hackerNewsApiBaseUrl = "$baseUrl/fail-p31",
            mdnSearchApiBaseUrl = "$baseUrl/fail-p31",
            newsConnectTimeoutMs = 1500,
            newsReadTimeoutMs = 1500
        )
        val t0 = 1_700_000_000_000L
        val live = RealTimeSearchService.searchWebDetailed("compose ui", count = 3, config = cfg, nowMillis = t0)
        assertTrue(live is WebSearchOutcome.Success)
        assertFalse((live as WebSearchOutcome.Success).isCached)

        // HTTP 200 cirrussearch-too-busy-error MUST NOT return Empty; it must fail over to unexpired cache!
        switch.set(1)
        val cachedAfterBusy = RealTimeSearchService.searchWebDetailed("compose ui", count = 3, config = cfg, nowMillis = t0 + 60_000L)
        assertTrue(cachedAfterBusy is WebSearchOutcome.Success)
        cachedAfterBusy as WebSearchOutcome.Success
        assertTrue(cachedAfterBusy.isCached)
        assertTrue(cachedAfterBusy.providerFailures.any { it.contains("Wikipedia", ignoreCase = true) })

        // Uncached query receiving HTTP 200 string error MUST return Failed, never Empty
        switch.set(2)
        val uncachedErr = RealTimeSearchService.searchWebDetailed("fresh query busy test", count = 3, config = cfg, nowMillis = t0 + 60_000L)
        assertTrue(uncachedErr is WebSearchOutcome.Failed)
        assertTrue((uncachedErr as WebSearchOutcome.Failed).providerFailures.any { it.contains("Wikipedia") })
    }

    @Test
    fun webSearch_surfacesLocaleNoteAndGoogleNews503AndTimeoutHonestly() = runBlocking {
        respond("/wiki-ok-p31", body = """{"query":{"search":[{"title":"پښتو خبرونه","snippet":"Pashto topic","pageid":31329}]}}""")
        respond("/gnews-503-p31", code = 503, body = "Service Unavailable")
        server.createContext("/gnews-slow-p31") { ex ->
            Thread.sleep(600)
            val bytes = "<rss><channel></channel></rss>".toByteArray()
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        respond("/hn-fail-p31", code = 503, body = "down")

        val cfg503 = SearchBackendConfig(
            enablePublicSources = true,
            googleNewsRssBaseUrl = "$baseUrl/gnews-503-p31",
            wikipediaApiBaseUrl = "$baseUrl/wiki-ok-p31",
            hackerNewsApiBaseUrl = "$baseUrl/hn-fail-p31",
            mdnSearchApiBaseUrl = "$baseUrl/hn-fail-p31",
            newsConnectTimeoutMs = 2000,
            newsReadTimeoutMs = 2000
        )
        val pashtoOutcome = RealTimeSearchService.searchWebDetailed("د پښتو خبرونه", count = 3, config = cfg503)
        assertTrue(pashtoOutcome is WebSearchOutcome.Success)
        pashtoOutcome as WebSearchOutcome.Success
        assertFalse(pashtoOutcome.providerLabel.contains("Google News"))
        assertNotNull(pashtoOutcome.localeNote)
        assertTrue(pashtoOutcome.localeNote!!.contains("regional Pakistan/English", ignoreCase = true))
        assertTrue(pashtoOutcome.providerFailures.any { it.contains("Google News RSS") && it.contains("503") })

        val statusNote = RealTimeSearchService.formatStatusNote(pashtoOutcome)
        assertNotNull(statusNote)
        assertTrue(statusNote!!.contains("Pashto"))
        assertTrue(statusNote.contains("HTTP 503"))

        // Verify notice reaches AiRepository system prompt even when searchResults is non-empty
        val repo = AiRepository(null)
        val sysPrompt = repo.buildSystemInstruction(
            intent = com.example.data.repository.IntentType.RESEARCH,
            userPrompt = "د پښتو خبرونه",
            searchResults = pashtoOutcome.results,
            searchStatusNote = statusNote
        )
        assertTrue(sysPrompt.contains("SEARCH SOURCE & LOCALE NOTICE"))
        assertTrue(sysPrompt.contains("regional Pakistan/English"))

        // Verify bounded Google News RSS timeout does not discard Wikipedia results
        val cfgTimeout = cfg503.copy(
            googleNewsRssBaseUrl = "$baseUrl/gnews-slow-p31",
            newsReadTimeoutMs = 150
        )
        val timeoutOutcome = RealTimeSearchService.searchWebDetailed("latest kotlin", count = 3, config = cfgTimeout)
        assertTrue(timeoutOutcome is WebSearchOutcome.Success)
        timeoutOutcome as WebSearchOutcome.Success
        assertFalse(timeoutOutcome.providerLabel.contains("Google News"))
        assertTrue(timeoutOutcome.providerFailures.any { it.contains("Google News RSS") && it.contains("timeout", ignoreCase = true) })
    }

    @Test
    fun translator_handlesPashtoIso6393VariantsAndNullTranslatedText() = runBlocking {
        respond(
            "/tr-pes-null",
            body = """{"responseStatus":200,"responseData":{"translatedText":null,"detectedLanguage":"pes"}}"""
        )
        respond(
            "/tr-pes-ok",
            body = """{"responseStatus":200,"responseData":{"translatedText":"I am fine","detectedLanguage":"pes"}}"""
        )
        respond(
            "/tr-pbt-ok",
            body = """{"responseStatus":200,"responseData":{"translatedText":"Hello","detectedLanguage":"pbt"}}"""
        )
        respond(
            "/tr-pus-ok",
            body = """{"responseStatus":200,"responseData":{"translatedText":"Good day","detectedLanguage":"pus"}}"""
        )

        val nullOutcome = OnlineTranslatorService.translate(
            text = "زه ښه یم",
            sourceLanguage = null,
            targetLanguage = "English",
            config = TranslatorEndpointConfig(myMemoryBaseUrl = "$baseUrl/tr-pes-null")
        )
        assertTrue("Expected Failed instead of literal 'null', got $nullOutcome", nullOutcome is OnlineTranslationOutcome.Failed)

        val pesOk = OnlineTranslatorService.translate(
            text = "زه ښه یم",
            sourceLanguage = null,
            targetLanguage = "English",
            config = TranslatorEndpointConfig(myMemoryBaseUrl = "$baseUrl/tr-pes-ok")
        ) as OnlineTranslationOutcome.Success
        assertTrue(pesOk.result.detectedSourceLabel!!.contains("Pashto"))

        val pbtOk = OnlineTranslatorService.translate(
            text = "سلام",
            sourceLanguage = null,
            targetLanguage = "English",
            config = TranslatorEndpointConfig(myMemoryBaseUrl = "$baseUrl/tr-pbt-ok")
        ) as OnlineTranslationOutcome.Success
        assertTrue(pbtOk.result.detectedSourceLabel!!.contains("Pashto"))

        val pusOk = OnlineTranslatorService.translate(
            text = "ښه ورځ",
            sourceLanguage = null,
            targetLanguage = "English",
            config = TranslatorEndpointConfig(myMemoryBaseUrl = "$baseUrl/tr-pus-ok")
        ) as OnlineTranslationOutcome.Success
        assertEquals("Pashto", pusOk.result.detectedSourceLabel)

        assertEquals("ps", OnlineTranslatorService.resolveLanguageCode("pes"))
        assertEquals("ps", OnlineTranslatorService.resolveLanguageCode("pbt"))
        assertEquals("ps", OnlineTranslatorService.resolveLanguageCode("pus"))
    }

    @Test
    fun cloudBackup_restoreOrdersNewestFirstAndReportsDeferredAcrossRuns() = runBlocking {
        val remote = FakeCloudBackupRemote(authUid = "userA")
        val convs = listOf(
            ConversationEntity(id = "c_old", userId = "userA", title = "Oldest", updatedAt = 100L),
            ConversationEntity(id = "c_mid", userId = "userA", title = "Middle", updatedAt = 200L),
            ConversationEntity(id = "c_new", userId = "userA", title = "Newest", updatedAt = 300L)
        )
        // Insert out of order remotely to prove sorting
        remote.upsertConversation("userA", convs[0])
        remote.upsertConversation("userA", convs[2])
        remote.upsertConversation("userA", convs[1])
        remote.createMessageIfAbsent("userA", "c_new", MessageEntity(id = "m_new", conversationId = "c_new", userId = "userA", role = "user", content = "New msg"))
        remote.createMessageIfAbsent("userA", "c_mid", MessageEntity(id = "m_mid", conversationId = "c_mid", userId = "userA", role = "user", content = "Mid msg"))
        remote.createMessageIfAbsent("userA", "c_old", MessageEntity(id = "m_old", conversationId = "c_old", userId = "userA", role = "user", content = "Old msg"))

        val freshDb = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            AlphaDatabase::class.java
        ).allowMainThreadQueries().build()
        try {
            val cursor = InMemoryBackupCursorStore()
            val service = CloudBackupService(
                alphaDao = freshDb.alphaDao(),
                studentDao = freshDb.studentDao(),
                remote = remote,
                cursorStore = cursor,
                maxConversationsPerRun = 1,
                baseRetryDelayMs = 1L
            )

            // Run 1: restores c_new (updatedAt=300), reports 2 deferred
            val run1 = service.syncBackup("userA", isOnline = true).getOrThrow()
            assertEquals(1, run1.conversationsPulled)
            assertEquals(2, run1.deferredConversations)
            assertTrue(run1.warnings.any { it.contains("2 remote conversation(s) were deferred") })
            assertEquals(listOf("c_new"), freshDb.alphaDao().getAllConversationsIncludingDeletedOnce("userA").map { it.id })

            // Run 2: restores c_mid (updatedAt=200), reports 1 deferred (no starvation!)
            val run2 = service.syncBackup("userA", isOnline = true).getOrThrow()
            assertEquals(1, run2.conversationsPulled)
            assertEquals(1, run2.deferredConversations)
            assertEquals(listOf("c_new", "c_mid"), freshDb.alphaDao().getAllConversationsIncludingDeletedOnce("userA").map { it.id })

            // Run 3: restores c_old (updatedAt=100), reports 0 deferred
            val run3 = service.syncBackup("userA", isOnline = true).getOrThrow()
            assertEquals(1, run3.conversationsPulled)
            assertEquals(0, run3.deferredConversations)
            assertEquals(listOf("c_new", "c_mid", "c_old"), freshDb.alphaDao().getAllConversationsIncludingDeletedOnce("userA").map { it.id })
        } finally {
            freshDb.close()
        }
    }

    private class InMemoryBackupCursorStore : BackupCursorStore {
        private val notes = mutableMapOf<String, Long>()
        private val noteChunks = mutableMapOf<String, Set<String>>()
        private val convs = mutableMapOf<String, Long>()
        private val convMsgChecked = mutableMapOf<String, Long>()
        private val msgs = mutableSetOf<String>()

        override fun getNoteUpdatedAt(userId: String, noteId: String) = notes["$userId:$noteId"] ?: -1L
        override fun markNoteSynced(userId: String, noteId: String, updatedAtMs: Long) { notes["$userId:$noteId"] = updatedAtMs }
        override fun getKnownNoteIds(userId: String): Set<String> =
            notes.keys.filter { it.startsWith("$userId:") }.map { it.removePrefix("$userId:") }.toSet()
        override fun getSyncedNoteChunkIds(userId: String, noteId: String): Set<String> =
            noteChunks["$userId:$noteId"].orEmpty()
        override fun setSyncedNoteChunkIds(userId: String, noteId: String, chunkDocIds: Set<String>) {
            noteChunks["$userId:$noteId"] = chunkDocIds
        }
        override fun removeNoteCursor(userId: String, noteId: String) {
            notes.remove("$userId:$noteId")
            noteChunks.remove("$userId:$noteId")
        }
        override fun getConversationUpdatedAt(userId: String, convId: String) = convs["$userId:$convId"] ?: -1L
        override fun markConversationSynced(userId: String, convId: String, updatedAtMs: Long) { convs["$userId:$convId"] = updatedAtMs }
        override fun isMessageUploaded(userId: String, messageId: String) = "$userId:$messageId" in msgs
        override fun markMessageUploaded(userId: String, messageId: String) { msgs.add("$userId:$messageId") }
        override fun getConversationMessagesCheckedAt(userId: String, convId: String) = convMsgChecked["$userId:$convId"] ?: -1L
        override fun markConversationMessagesChecked(userId: String, convId: String, updatedAtMs: Long) {
            convMsgChecked["$userId:$convId"] = updatedAtMs
        }
    }

    private class FakeCloudBackupRemote(var authUid: String?) : CloudBackupRemotePort {
        val notesByUser = mutableMapOf<String, MutableMap<String, com.example.data.remote.RemoteNoteRecord>>()
        val convsByUser = mutableMapOf<String, MutableMap<String, ConversationEntity>>()
        val msgsByUser = mutableMapOf<String, MutableMap<String, MutableMap<String, MessageEntity>>>()
        var failNextNoteWrites = 0

        override fun currentAuthenticatedUid(): String? = authUid

        override suspend fun upsertNoteAsMemory(userId: String, docId: String, key: String, contentJson: String, updatedAtMs: Long) {
            if (authUid != userId) throw SecurityException("User mismatch")
            if (failNextNoteWrites > 0) {
                failNextNoteWrites--
                throw IllegalStateException("Transient write failure")
            }
            notesByUser.getOrPut(userId) { mutableMapOf() }[docId] =
                com.example.data.remote.RemoteNoteRecord(docId, key, contentJson, false, updatedAtMs)
        }

        override suspend fun markNoteDeletedInMemory(userId: String, docId: String, key: String, updatedAtMs: Long) {
            if (authUid != userId) throw SecurityException("User mismatch")
            val existing = notesByUser[userId]?.get(docId)
            notesByUser.getOrPut(userId) { mutableMapOf() }[docId] =
                com.example.data.remote.RemoteNoteRecord(
                    docId = docId,
                    key = key,
                    contentJson = existing?.contentJson ?: "{}",
                    isDeleted = true,
                    clientUpdatedAtMs = updatedAtMs
                )
        }

        override suspend fun fetchBackedUpNotes(userId: String): List<StudyNoteEntity> {
            return CloudBackupService.decodeAndMergeNoteRecords(userId, fetchBackedUpNoteRecords(userId)).activeNotes
        }

        override suspend fun fetchBackedUpNoteRecords(userId: String): List<com.example.data.remote.RemoteNoteRecord> {
            if (authUid != userId) throw SecurityException("User mismatch")
            return notesByUser[userId]?.values?.toList().orEmpty()
        }

        override suspend fun upsertConversation(userId: String, conv: ConversationEntity) {
            if (authUid != userId) throw SecurityException("User mismatch")
            convsByUser.getOrPut(userId) { mutableMapOf() }[conv.id] = conv
        }

        override suspend fun fetchConversations(userId: String): List<ConversationEntity> {
            if (authUid != userId) throw SecurityException("User mismatch")
            return convsByUser[userId]?.values?.toList().orEmpty()
        }

        override suspend fun createMessageIfAbsent(userId: String, conversationId: String, msg: MessageEntity): Boolean {
            if (authUid != userId) throw SecurityException("User mismatch")
            val map = msgsByUser.getOrPut(userId) { mutableMapOf() }.getOrPut(conversationId) { mutableMapOf() }
            return if (map.containsKey(msg.id)) false else {
                map[msg.id] = msg
                true
            }
        }

        override suspend fun fetchMessages(userId: String, conversationId: String): List<MessageEntity> {
            if (authUid != userId) throw SecurityException("User mismatch")
            return msgsByUser[userId]?.get(conversationId)?.values?.toList().orEmpty()
        }
    }
}
