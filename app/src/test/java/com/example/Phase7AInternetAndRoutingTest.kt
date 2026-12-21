package com.example

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AlphaDatabase
import com.example.data.network.DictionaryEndpointConfig
import com.example.data.network.DictionaryOutcome
import com.example.data.network.DictionaryService
import com.example.data.network.ExternalApiStatus
import com.example.data.network.FunContentConfig
import com.example.data.network.FunContentKind
import com.example.data.network.PrayerTimesEndpointConfig
import com.example.data.network.PrayerTimesOutcome
import com.example.data.network.PrayerTimesService
import com.example.data.network.QuotesJokesFactsService
import com.example.data.network.QuranEndpointConfig
import com.example.data.network.QuranOutcome
import com.example.data.network.QuranService
import com.example.data.repository.AiRepository
import com.example.data.repository.CentralAiOrchestrator
import com.example.util.TimeService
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
class Phase7AInternetAndRoutingTest {

    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private lateinit var db: AlphaDatabase

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        PrayerTimesService.initPersistentCache(ctx)
        PrayerTimesService.clearCache()
        QuranService.initPersistentCache(ctx)
        QuranService.clearCache()
        DictionaryService.initPersistentCache(ctx)
        DictionaryService.clearCache()

        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"

        db = Room.inMemoryDatabaseBuilder(ctx, AlphaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
        server.stop(0)
    }

    private fun respond(path: String, code: Int = 200, body: String) {
        server.createContext(path) { ex ->
            val bytes = body.toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(code, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
    }

    // --- 1. Prayer Times (AlAdhan) ---
    @Test
    fun prayerTimes_parsesTimingsHijriQibla_cachesAndHandlesErrors() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val switch = AtomicInteger(0)

        server.createContext("/aladhan/timingsByCity") { ex ->
            when (switch.get()) {
                0 -> {
                    val json = """
                        {
                          "code": 200,
                          "status": "OK",
                          "data": {
                            "timings": {
                              "Fajr": "05:32 (PKT)",
                              "Sunrise": "07:04",
                              "Dhuhr": "12:12",
                              "Asr": "15:18",
                              "Maghrib": "17:19",
                              "Isha": "18:45"
                            },
                            "date": {
                              "readable": "20 Dec 2026",
                              "hijri": {
                                "day": "10",
                                "month": {"en": "Rajab", "ar": "رجب"},
                                "year": "1448",
                                "weekday": {"en": "Al Ahad"}
                              }
                            },
                            "meta": {
                              "latitude": 33.9946,
                              "longitude": 72.9341,
                              "timezone": "Asia/Karachi",
                              "method": {"name": "University of Islamic Sciences, Karachi"}
                            }
                          }
                        }
                    """.trimIndent()
                    val bytes = json.toByteArray()
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
                1 -> {
                    val bytes = "down".toByteArray()
                    ex.sendResponseHeaders(503, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
                else -> {
                    val bytes = "rate limit".toByteArray()
                    ex.sendResponseHeaders(429, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
            }
        }
        respond("/aladhan/qibla/33.9946/72.9341", body = """{"code":200,"data":{"latitude":33.9946,"longitude":72.9341,"direction":255.88}}""")

        val cfg = PrayerTimesEndpointConfig(
            timingsByCityBaseUrl = "$baseUrl/aladhan/timingsByCity",
            timingsByAddressBaseUrl = "$baseUrl/aladhan/timingsByAddress",
            qiblaBaseUrl = "$baseUrl/aladhan/qibla",
            cacheTtlMs = 12L * 60L * 60L * 1000L
        )
        val t0 = 1_766_240_000_000L

        val live = PrayerTimesService.fetchPrayerTimes(city = "Haripur", country = "Pakistan", config = cfg, nowMillis = t0)
        assertTrue(live is PrayerTimesOutcome.Success)
        live as PrayerTimesOutcome.Success
        assertEquals(ExternalApiStatus.SUCCESS, live.status)
        assertEquals("05:32", live.info.fajr)
        assertEquals("17:19", live.info.maghrib)
        assertEquals("10 Rajab 1448", live.info.hijriDate)
        assertEquals(255.88, live.info.qiblaDirectionDegrees!!, 0.01)

        // Simulate restart + offline API failure -> returns persisted Cached entry
        switch.set(1)
        PrayerTimesService.initPersistentCache(ctx)
        val cached = PrayerTimesService.fetchPrayerTimes(city = "Haripur", country = "Pakistan", config = cfg, nowMillis = t0 + 60_000L)
        assertTrue(cached is PrayerTimesOutcome.Cached)
        assertEquals(ExternalApiStatus.CACHED, cached.status)
        assertTrue((cached as PrayerTimesOutcome.Cached).info.isCached)

        // Direct offline helper without hitting network
        val offlineDirect = PrayerTimesService.getCachedPrayerTimes("Haripur", "Pakistan", nowMillis = t0 + 60_000L)
        assertNotNull(offlineDirect)
        assertEquals(ExternalApiStatus.CACHED, offlineDirect!!.status)

        // Uncached city while failing -> Failed; 429 uncached -> QuotaExceeded; blank city -> Unconfigured
        val uncachedFail = PrayerTimesService.fetchPrayerTimes(city = "Quetta", config = cfg, nowMillis = t0)
        assertTrue(uncachedFail is PrayerTimesOutcome.Failed)
        assertEquals(ExternalApiStatus.FAILED, uncachedFail.status)

        switch.set(2)
        val quotaFail = PrayerTimesService.fetchPrayerTimes(city = "Multan", config = cfg, nowMillis = t0)
        assertTrue(quotaFail is PrayerTimesOutcome.QuotaExceeded)
        assertEquals(ExternalApiStatus.QUOTA_EXCEEDED, quotaFail.status)

        val unconfigured = PrayerTimesService.fetchPrayerTimes(city = "", config = cfg)
        assertTrue(unconfigured is PrayerTimesOutcome.Unconfigured)
        assertEquals(ExternalApiStatus.UNCONFIGURED, unconfigured.status)

        // Localized query parsing (EN/UR/PS)
        val parsedDefault = PrayerTimesService.parsePrayerQuery("aaj namaz ka waqt kya hai")
        assertNotNull(parsedDefault)
        assertTrue(parsedDefault!!.usedDefaultCity)
        val parsedCity = PrayerTimesService.parsePrayerQuery("prayer times in Haripur")
        assertEquals("Haripur", parsedCity?.city)
        assertEquals("Pakistan", parsedCity?.country)
        assertFalse(parsedCity!!.usedDefaultCity)

        val urduFormatted = PrayerTimesService.formatReply(live, "لاہور میں نماز کا وقت")
        assertTrue(urduFormatted.contains("اوقاتِ نماز"))
        val pashtoFormatted = PrayerTimesService.formatReply(live, "د پیښور د لمانځه وخت")
        assertTrue(pashtoFormatted.contains("د لمانځه وختونه"))
    }

    // --- 2. Quran (AlQuran Cloud) ---
    @Test
    fun quran_retrievesAyahAndSurahWithTranslationsAudio_cachesAndHandlesErrors() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val switch = AtomicInteger(0)

        server.createContext("/alquran/ayah/2:255/editions/quran-uthmani,en.sahih,ur.jalandhry,ar.alafasy") { ex ->
            when (switch.get()) {
                0 -> {
                    val json = """
                        {
                          "code": 200,
                          "status": "OK",
                          "data": [
                            {
                              "text": "اللَّهُ لَا إِلَٰهَ إِلَّا هُوَ الْحَيُّ الْقَيُّومُ",
                              "numberInSurah": 255,
                              "edition": {"identifier": "quran-uthmani"},
                              "surah": {"number": 2, "name": "سُورَةُ البَقَرَةِ", "englishName": "Al-Baqara", "englishNameTranslation": "The Cow", "revelationType": "Medinan", "numberOfAyahs": 286}
                            },
                            {
                              "text": "Allah - there is no deity except Him, the Ever-Living, the Sustainer of [all] existence.",
                              "numberInSurah": 255,
                              "edition": {"identifier": "en.sahih"}
                            },
                            {
                              "text": "خدا (وہ معبود برحق ہے کہ) اس کے سوا کوئی عبادت کے لائق نہیں زندہ (و جاوید) ہے",
                              "numberInSurah": 255,
                              "edition": {"identifier": "ur.jalandhry"}
                            },
                            {
                              "audio": "https://cdn.islamic.network/quran/audio/128/ar.alafasy/262.mp3",
                              "audioSecondary": ["https://cdn.islamic.network/quran/audio/64/ar.alafasy/262.mp3"],
                              "numberInSurah": 255,
                              "edition": {"identifier": "ar.alafasy"}
                            }
                          ]
                        }
                    """.trimIndent()
                    val bytes = json.toByteArray()
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
                1 -> {
                    val bytes = "down".toByteArray()
                    ex.sendResponseHeaders(500, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
                else -> {
                    val bytes = "too many".toByteArray()
                    ex.sendResponseHeaders(429, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
            }
        }
        respond(
            "/alquran/surah/112/editions/quran-uthmani,en.sahih,ur.jalandhry,ar.alafasy",
            body = """
                {
                  "code": 200,
                  "data": [
                    {
                      "number": 112, "name": "سُورَةُ الإِخْلَاصِ", "englishName": "Al-Ikhlaas", "englishNameTranslation": "Sincerity", "revelationType": "Meccan", "numberOfAyahs": 4,
                      "edition": {"identifier": "quran-uthmani"},
                      "ayahs": [{"numberInSurah": 1, "text": "قُلْ هُوَ اللَّهُ أَحَدٌ"}]
                    },
                    {
                      "edition": {"identifier": "en.sahih"},
                      "ayahs": [{"numberInSurah": 1, "text": "Say, \"He is Allah, [who is] One,\""}]
                    },
                    {
                      "edition": {"identifier": "ur.jalandhry"},
                      "ayahs": [{"numberInSurah": 1, "text": "کہو کہ وہ (ذات پاک جس کا نام) اللہ (ہے) ایک ہے"}]
                    },
                    {
                      "edition": {"identifier": "ar.alafasy"},
                      "ayahs": [{"numberInSurah": 1, "audio": "https://cdn.islamic.network/quran/audio/128/ar.alafasy/6222.mp3"}]
                    }
                  ]
                }
            """.trimIndent()
        )
        respond("/alquran/ayah/3:1/editions/quran-uthmani,en.sahih,ur.jalandhry,ar.alafasy", code = 429, body = "rate limit")

        val cfg = QuranEndpointConfig(alQuranBaseUrl = "$baseUrl/alquran")
        val t0 = 1_766_240_000_000L

        val ayahRes = QuranService.fetchPassage(2, 255, config = cfg, nowMillis = t0)
        assertTrue(ayahRes is QuranOutcome.Success)
        ayahRes as QuranOutcome.Success
        assertEquals(ExternalApiStatus.SUCCESS, ayahRes.status)
        assertEquals(1, ayahRes.passage.ayahs.size)
        val a = ayahRes.passage.ayahs.first()
        assertTrue(a.arabicText.contains("اللَّهُ"))
        assertTrue(a.englishTranslation!!.contains("Ever-Living"))
        assertTrue(a.urduTranslation!!.contains("خدا"))
        assertEquals("https://cdn.islamic.network/quran/audio/128/ar.alafasy/262.mp3", a.audioUrl)

        val surahRes = QuranService.fetchPassage(112, null, limitAyahs = 4, config = cfg, nowMillis = t0)
        assertTrue(surahRes is QuranOutcome.Success)
        assertEquals("Al-Ikhlaas", (surahRes as QuranOutcome.Success).passage.surahNameEnglish)

        // Restart + failure -> Cached
        switch.set(1)
        QuranService.initPersistentCache(ctx)
        val cached = QuranService.fetchPassage(2, 255, config = cfg, nowMillis = t0 + 120_000L)
        assertTrue(cached is QuranOutcome.Cached)
        assertEquals(ExternalApiStatus.CACHED, cached.status)

        // Offline direct cache lookup
        val offlineDirect = QuranService.getCachedQuran(2, 255, nowMillis = t0 + 120_000L)
        assertNotNull(offlineDirect)
        assertEquals(ExternalApiStatus.CACHED, offlineDirect!!.status)

        // Errors & validation
        val invalid = QuranService.fetchPassage(115, null, config = cfg)
        assertTrue(invalid is QuranOutcome.Failed)
        val quota = QuranService.fetchPassage(3, 1, config = cfg)
        assertTrue(quota is QuranOutcome.QuotaExceeded)
        val unconf = QuranService.fetchPassage(1, 1, config = QuranEndpointConfig(alQuranBaseUrl = ""))
        assertTrue(unconf is QuranOutcome.Unconfigured)

        assertEquals(2, QuranService.parseQuranQuery("Show Ayatul Kursi with Urdu translation")?.surahNumber)
        assertEquals(255, QuranService.parseQuranQuery("Show Ayatul Kursi with Urdu translation")?.ayahNumber)
        assertEquals(112, QuranService.parseQuranQuery("Surah Al-Ikhlas English and Urdu")?.surahNumber)
    }

    // --- 3. Dictionary (Free Dictionary API + Gemini Fallback routing) ---
    @Test
    fun dictionary_fetchesEnglishDefinitions_cachesAndSignalsGeminiFallbackForUrduPashtoContext() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val switch = AtomicInteger(0)

        server.createContext("/dict/resilient") { ex ->
            if (switch.get() == 0) {
                val json = """
                    [
                      {
                        "word": "resilient",
                        "phonetic": "/ɹɪˈzɪljənt/",
                        "phonetics": [{"text": "/ɹɪˈzɪljənt/", "audio": "https://api.dictionaryapi.dev/media/pronunciations/en/resilient-us.mp3"}],
                        "meanings": [
                          {
                            "partOfSpeech": "adjective",
                            "definitions": [
                              {
                                "definition": "Able to withstand or recover quickly from difficult conditions.",
                                "example": "Babies are generally far more resilient than new parents realize.",
                                "synonyms": ["hardy", "adaptable"]
                              }
                            ]
                          }
                        ]
                      }
                    ]
                """.trimIndent()
                val bytes = json.toByteArray()
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            } else {
                val bytes = "unavailable".toByteArray()
                ex.sendResponseHeaders(503, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
        }
        respond("/dict/unknownword", code = 404, body = """{"title":"No Definitions Found"}""")
        respond("/dict/ratelimited", code = 429, body = "rate limit")

        val cfg = DictionaryEndpointConfig(freeDictionaryBaseUrl = "$baseUrl/dict")
        val t0 = 1_766_240_000_000L

        val live = DictionaryService.lookup("resilient", config = cfg, nowMillis = t0)
        assertTrue(live is DictionaryOutcome.Success)
        live as DictionaryOutcome.Success
        assertEquals(ExternalApiStatus.SUCCESS, live.status)
        assertEquals("/ɹɪˈzɪljənt/", live.entry.phonetic)
        assertTrue(live.entry.meanings.first().definitions.first().definition.contains("recover quickly"))

        // Cached after restart/failure
        switch.set(1)
        DictionaryService.initPersistentCache(ctx)
        val cached = DictionaryService.lookup("resilient", config = cfg, nowMillis = t0 + 60_000L)
        assertTrue(cached is DictionaryOutcome.Cached)
        assertEquals(ExternalApiStatus.CACHED, cached.status)
        assertNotNull(DictionaryService.getCachedEntry("resilient", nowMillis = t0 + 60_000L))

        // 404 / 429 / blank
        assertTrue(DictionaryService.lookup("unknownword", config = cfg) is DictionaryOutcome.Failed)
        assertTrue(DictionaryService.lookup("ratelimited", config = cfg) is DictionaryOutcome.QuotaExceeded)
        assertTrue(DictionaryService.lookup("", config = cfg) is DictionaryOutcome.Unconfigured)

        // Routing: pure English word avoids Gemini; Urdu/Pashto/context requests trigger Gemini fallback
        val enQuery = DictionaryService.parseDictionaryQuery("define resilient")
        assertNotNull(enQuery)
        assertFalse(enQuery!!.requiresGeminiFallback)
        assertEquals("resilient", enQuery.word)

        assertTrue(DictionaryService.parseDictionaryQuery("meaning of resilient in urdu")!!.requiresGeminiFallback)
        assertTrue(DictionaryService.parseDictionaryQuery("define resilient in pashto")!!.requiresGeminiFallback)
        assertTrue(DictionaryService.parseDictionaryQuery("پښتو معنی resilient")!!.requiresGeminiFallback)
        assertTrue(DictionaryService.parseDictionaryQuery("meaning of affect vs effect in context")!!.requiresGeminiFallback)
    }

    // --- 4. Quotes Fallback (ZenQuotes -> Quotable only on failure) ---
    @Test
    fun quotes_callsZenQuotesOnceWhenHealthy_fallsBackToQuotableOnlyOnFailure() = runBlocking {
        val zenCalls = AtomicInteger(0)
        val quotableCalls = AtomicInteger(0)
        val zenMode = AtomicInteger(0)
        val quotableMode = AtomicInteger(0)

        server.createContext("/zen") { ex ->
            zenCalls.incrementAndGet()
            when (zenMode.get()) {
                0 -> {
                    val bytes = """[{"q":"Simplicity is prerequisite for reliability.","a":"Edsger Dijkstra"}]""".toByteArray()
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
                else -> {
                    val bytes = "down".toByteArray()
                    ex.sendResponseHeaders(500, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
            }
        }
        server.createContext("/quotable") { ex ->
            quotableCalls.incrementAndGet()
            when (quotableMode.get()) {
                0 -> {
                    val bytes = """{"content":"Code is like humor. When you have to explain it, it's bad.","author":"Cory House"}""".toByteArray()
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
                1 -> {
                    val bytes = "rate limited".toByteArray()
                    ex.sendResponseHeaders(429, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
                else -> {
                    val bytes = "down".toByteArray()
                    ex.sendResponseHeaders(503, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
            }
        }

        val cfg = FunContentConfig(
            quoteApiBaseUrl = "$baseUrl/zen",
            quotableApiBaseUrl = "$baseUrl/quotable"
        )

        // 1. Healthy ZenQuotes -> zero calls to Quotable (no duplicate API calls)
        val primary = QuotesJokesFactsService.fetch(FunContentKind.QUOTE, config = cfg)
        assertTrue(primary.isLive)
        assertEquals(ExternalApiStatus.SUCCESS, primary.status)
        assertTrue(primary.providerLabel.contains("ZenQuotes"))
        assertEquals(1, zenCalls.get())
        assertEquals(0, quotableCalls.get())

        // 2. ZenQuotes fails -> Quotable fallback succeeds cleanly
        zenMode.set(1)
        val fallback = QuotesJokesFactsService.fetch(FunContentKind.QUOTE, config = cfg)
        assertTrue(fallback.isLive)
        assertEquals(ExternalApiStatus.SUCCESS, fallback.status)
        assertTrue(fallback.providerLabel.contains("Quotable"))
        assertEquals("Cory House", fallback.attribution)
        assertEquals(1, quotableCalls.get())

        // 3. Both fail with 429 -> curated offline fallback with QUOTA_EXCEEDED status
        quotableMode.set(1)
        val quotaCurated = QuotesJokesFactsService.fetch(FunContentKind.QUOTE, config = cfg, seedIndex = 0)
        assertFalse(quotaCurated.isLive)
        assertEquals(ExternalApiStatus.QUOTA_EXCEEDED, quotaCurated.status)

        // 4. Both fail with 503 -> curated offline fallback with FAILED status
        quotableMode.set(2)
        val failCurated = QuotesJokesFactsService.fetch(FunContentKind.QUOTE, config = cfg, seedIndex = 1)
        assertFalse(failCurated.isLive)
        assertEquals(ExternalApiStatus.FAILED, failCurated.status)
    }

    // --- 5. Direct Time Routing & Orchestrator Non-Duplication ---
    @Test
    fun timeRouting_handlesSimpleMultilingualClockQueriesWithoutGemini_andExcludesComplexAndPrayerPrompts() = runBlocking {
        val simplePrompts = listOf(
            "what time is it",
            "Haripur time",
            "what is today's date",
            "waqt kya hua hai",
            "aaj kya tarikh hai",
            "آج کیا تاریخ ہے",
            "اوس څو بجې دي",
            "nan sa neta da"
        )
        simplePrompts.forEach { p ->
            assertTrue("Expected direct time route for: $p", TimeService.isSimpleTimeOrDateQuery(p))
            val reply = TimeService.buildDirectTimeDateReply(p)
            assertNotNull("Expected direct time reply for: $p", reply)
            assertTrue(reply!!.contains("Zero AI call"))
        }

        // Complex analytical, coding, and prayer queries MUST NOT be hijacked by TimeService
        val excludedPrompts = listOf(
            "explain time complexity of merge sort",
            "prayer times in Haripur",
            "write a poem about time",
            "how to manage time for exams"
        )
        excludedPrompts.forEach { p ->
            assertFalse("Should not hijack complex/prayer prompt: $p", TimeService.isSimpleTimeOrDateQuery(p))
        }

        val orchestrator = CentralAiOrchestrator(AiRepository(null), db.alphaDao(), db.studentDao())
        val timePlan = orchestrator.planRequest("Haripur time", emptyList())
        assertTrue(timePlan.isDirectTimeQuery)
        assertFalse(timePlan.shouldRunWebLookup)

        val prayerPlan = orchestrator.planRequest("namaz timing in Lahore", emptyList())
        assertNotNull(prayerPlan.prayerQuery)
        assertFalse(prayerPlan.shouldRunWebLookup)

        val quranPlan = orchestrator.planRequest("Quran 2:255 Urdu translation", emptyList())
        assertNotNull(quranPlan.quranQuery)
        assertFalse(quranPlan.shouldRunWebLookup)

        val offlinePrayer = orchestrator.answerOffline("prayer times in Quetta", "u1", memoryEnabled = false)
        assertTrue(offlinePrayer.answerText.contains("Offline Limitations"))
    }
}
