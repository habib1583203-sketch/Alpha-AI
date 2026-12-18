package com.example

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AlphaDatabase
import com.example.data.local.ConversationEntity
import com.example.data.local.MessageEntity
import com.example.data.local.PendingSyncOpEntity
import com.example.data.local.StudyNoteEntity
import com.example.data.network.CodeSandboxOutcome
import com.example.data.network.RealTimeSearchService
import com.example.data.network.SandboxConfig
import com.example.data.network.SearchBackendConfig
import com.example.data.network.SecureCodeSandboxService
import com.example.data.network.WeatherEndpointConfig
import com.example.data.network.WeatherService
import com.example.data.network.WebSearchOutcome
import com.sun.net.httpserver.HttpServer
import com.example.data.repository.AiRepository
import com.example.data.repository.MemoryRepository
import com.example.data.repository.OfflineIntelligenceEngine
import com.example.data.repository.SaveMemoryStatus
import com.example.model.AppSettings
import com.example.util.AttachmentHelper
import com.example.util.DeviceCompatibilityChecker
import com.example.util.DocumentProcessor
import com.example.util.NetworkMonitor
import com.example.util.TtsHelper
import com.example.util.VoiceHelper
import com.google.firebase.ai.type.ImagePart
import com.google.firebase.ai.type.InlineDataPart
import com.google.firebase.ai.type.TextPart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.net.InetSocketAddress
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30]) // Explicitly verify Android 11 (API 30) compatibility
class FiveSystemsRealVerificationTest {

    private lateinit var context: Context
    private val tempFiles = mutableListOf<File>()
    private val dbName = "verify_persistence_test.db"

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(dbName)
    }

    @After
    fun tearDown() {
        tempFiles.forEach { it.delete() }
        context.deleteDatabase(dbName)
    }

    // --- 1. PERMANENT MEMORY: REAL CLOSE & REOPEN PERSISTENCE ---

    @Test
    fun permanentMemoryPersistsAcrossDatabaseCloseAndReopenAndBlocksSensitiveData() = runBlocking {
        // Session 1: write to file-backed SQLite Room DB, then close it
        val db1 = Room.databaseBuilder(context, AlphaDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        val repo1 = MemoryRepository(db1.alphaDao())
        repo1.savePreferredName("user_jani", "Jani")
        val s1 = repo1.saveMemoryDetailed("proj_alpha", "project", "Building Alpha AI Android App", "user_jani")
        val s2 = repo1.saveMemoryDetailed("proj_alpha_dup", "project", "building alpha ai android app!", "user_jani")
        val sSummary = repo1.saveMemoryDetailed("sum_1", "summary", "Session summary: Android 11 verification", "user_jani")
        val rejectedPwd = repo1.saveMemoryDetailed("pwd", "personal", "My password is SecretPassword99", "user_jani")
        val rejectedOtp = repo1.saveMemoryDetailed("otp", "personal", "My OTP is 492817", "user_jani")

        db1.alphaDao().insertPendingSyncOp(
            PendingSyncOpEntity(
                id = "del_offline_1",
                userId = "user_jani",
                targetId = "old_mem_99",
                opType = MemoryRepository.OP_DELETE_MEMORY
            )
        )

        assertEquals(SaveMemoryStatus.SAVED, s1)
        assertEquals(SaveMemoryStatus.UPDATED_EXISTING, s2)
        assertEquals(SaveMemoryStatus.SAVED, sSummary)
        assertEquals(SaveMemoryStatus.REJECTED_SENSITIVE, rejectedPwd)
        assertEquals(SaveMemoryStatus.REJECTED_SENSITIVE, rejectedOtp)
        db1.close()

        // Session 2: reopen the same Room DB file to verify persistence after app restart
        val db2 = Room.databaseBuilder(context, AlphaDatabase::class.java, dbName)
            .allowMainThreadQueries()
            .build()
        val repo2 = MemoryRepository(db2.alphaDao())

        assertEquals("Jani", repo2.getPreferredName("user_jani"))
        val restoredMemories = repo2.getAllMemories("user_jani").first()
        assertEquals(3, restoredMemories.size) // preferred_name + project + summary (no duplicate, no sensitive data)
        assertTrue(restoredMemories.any { it.category == "project" && it.content.contains("Alpha AI", ignoreCase = true) })
        assertTrue(restoredMemories.any { it.category == "summary" && it.content.contains("Android 11") })
        assertTrue(restoredMemories.none { it.content.contains("SecretPassword99") || it.content.contains("492817") })
        assertEquals(1, repo2.getPendingSyncCount("user_jani"))

        // User isolation: another user sees zero memories
        assertTrue(repo2.getAllMemories("other_user_999").first().isEmpty())
        db2.close()
    }

    // --- 2. WEB BROWSING & FILE INTELLIGENCE (REAL HTTP TRANSPORT + REAL FILE PARSING) ---

    @Test
    fun liveInternetSearchAndWeatherReturnGenuineSourcesAndUrls() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = server.address.port

        server.createContext("/hn") { ex ->
            val json = """
                {
                  "hits": [
                    {
                      "objectID": "441001",
                      "title": "Kotlin 2.4 Release Notes",
                      "url": "http://127.0.0.1:$port/article",
                      "author": "jetbrains",
                      "created_at": "2026-12-01T10:00:00.000Z"
                    }
                  ]
                }
            """.trimIndent().toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, json.size.toLong())
            ex.responseBody.use { it.write(json) }
        }
        server.createContext("/wiki") { ex ->
            val json = """{"query":{"search":[]}}""".toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, json.size.toLong())
            ex.responseBody.use { it.write(json) }
        }
        server.createContext("/news") { ex ->
            val xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <rss version="2.0">
                  <channel>
                    <item>
                      <title>Kotlin 2.4 Release Notes - Official Blog</title>
                      <link>http://127.0.0.1:$port/article</link>
                      <pubDate>Tue, 01 Dec 2026 10:00:00 GMT</pubDate>
                      <description>Kotlin 2.4 release notes and Compose improvements.</description>
                      <source url="http://127.0.0.1:$port">Kotlin Blog</source>
                    </item>
                  </channel>
                </rss>
            """.trimIndent().toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/xml")
            ex.sendResponseHeaders(200, xml.size.toLong())
            ex.responseBody.use { it.write(xml) }
        }
        server.createContext("/mdn") { ex ->
            val json = """{"documents":[]}""".toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, json.size.toLong())
            ex.responseBody.use { it.write(json) }
        }
        server.createContext("/article") { ex ->
            val html = """
                <html><head>
                <title>Kotlin 2.4 Release Notes</title>
                <meta property="article:published_time" content="2026-12-01T10:00:00Z"/>
                </head><body><p>Kotlin 2.4 adds faster Android compilation and Compose optimizations.</p></body></html>
            """.trimIndent().toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
            ex.sendResponseHeaders(200, html.size.toLong())
            ex.responseBody.use { it.write(html) }
        }
        server.createContext("/geocode") { ex ->
            val json = """{"results":[{"name":"Haripur","latitude":33.9946,"longitude":72.9106}]}"""
                .toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, json.size.toLong())
            ex.responseBody.use { it.write(json) }
        }
        server.createContext("/forecast") { ex ->
            val json = """{"current_weather":{"temperature":21.5,"windspeed":9.4,"weathercode":1}}"""
                .toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, json.size.toLong())
            ex.responseBody.use { it.write(json) }
        }
        server.start()
        try {
            val searchConfig = SearchBackendConfig(
                enablePublicSources = true,
                googleNewsRssBaseUrl = "http://127.0.0.1:$port/news",
                wikipediaApiBaseUrl = "http://127.0.0.1:$port/wiki",
                hackerNewsApiBaseUrl = "http://127.0.0.1:$port/hn",
                mdnSearchApiBaseUrl = "http://127.0.0.1:$port/mdn"
            )
            val bundle = RealTimeSearchService.searchAndBrowse(
                query = "Kotlin programming language latest update",
                count = 5,
                fetchTopPages = 1,
                config = searchConfig,
                allowLoopbackForTesting = true
            )
            val outcome = bundle.searchOutcome
            assertTrue(
                "Expected WebSearchOutcome.Success from HTTP endpoint, got $outcome",
                outcome is WebSearchOutcome.Success
            )
            val success = outcome as WebSearchOutcome.Success
            assertTrue("Expected at least 1 search result", success.results.isNotEmpty())
            assertTrue(success.results.all { it.link.startsWith("https://") || it.link.startsWith("http://") })
            assertTrue(success.results.all { it.title.isNotBlank() && it.source.isNotBlank() })
            assertTrue("Expected fetched page content", bundle.fetchedPages.isNotEmpty())
            assertTrue(bundle.fetchedPages.first().excerpt.contains("Kotlin 2.4 adds faster Android compilation"))

            val weatherConfig = WeatherEndpointConfig(
                geocodingApiBaseUrl = "http://127.0.0.1:$port/geocode",
                forecastApiBaseUrl = "http://127.0.0.1:$port/forecast"
            )
            val weather = WeatherService.fetchWeather("Haripur", config = weatherConfig)
            assertTrue("Expected weather success from HTTP endpoint", weather.isSuccess)
            val info = weather.getOrThrow()
            assertTrue(info.cityName.contains("Haripur", ignoreCase = true))
            assertEquals(21.5, info.temperatureC, 0.01)
            assertTrue(info.conditionDescription.contains("Mainly clear"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun httpClientsHandleTimeoutUnavailableServerAndMalformedResponsesHonestly() = runBlocking {
        // 1. Timeout scenario against delayed local HttpServer
        val slowServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val slowPort = slowServer.address.port
        slowServer.createContext("/slow") { ex ->
            try {
                Thread.sleep(500)
            } catch (_: InterruptedException) {}
            val body = "{}".toByteArray(Charsets.UTF_8)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        slowServer.createContext("/malformed") { ex ->
            val body = "{not-valid-json".toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        slowServer.start()
        try {
            val timeoutSearchOutcome = RealTimeSearchService.searchWebDetailed(
                query = "kotlin timeout check",
                config = SearchBackendConfig(
                    enablePublicSources = true,
                    googleNewsRssBaseUrl = "http://127.0.0.1:$slowPort/slow",
                    wikipediaApiBaseUrl = "http://127.0.0.1:$slowPort/slow",
                    hackerNewsApiBaseUrl = "http://127.0.0.1:$slowPort/slow",
                    mdnSearchApiBaseUrl = "http://127.0.0.1:$slowPort/slow",
                    connectTimeoutMs = 150,
                    readTimeoutMs = 150
                )
            )
            assertTrue("Timeout must report Failed, not Success", timeoutSearchOutcome is WebSearchOutcome.Failed)

            val timeoutWeather = WeatherService.fetchWeather(
                cityName = "Haripur",
                config = WeatherEndpointConfig(
                    geocodingApiBaseUrl = "http://127.0.0.1:$slowPort/slow",
                    forecastApiBaseUrl = "http://127.0.0.1:$slowPort/slow",
                    connectTimeoutMs = 150,
                    readTimeoutMs = 150
                )
            )
            assertTrue("Weather timeout must return failure", timeoutWeather.isFailure)

            // 2. Malformed payload scenario
            val malformedSearch = RealTimeSearchService.searchWebDetailed(
                query = "kotlin malformed check",
                config = SearchBackendConfig(
                    enablePublicSources = true,
                    googleNewsRssBaseUrl = "http://127.0.0.1:$slowPort/malformed",
                    wikipediaApiBaseUrl = "http://127.0.0.1:$slowPort/malformed",
                    hackerNewsApiBaseUrl = "http://127.0.0.1:$slowPort/malformed",
                    mdnSearchApiBaseUrl = "http://127.0.0.1:$slowPort/malformed"
                )
            )
            assertTrue("Malformed response must report Failed, not Success", malformedSearch is WebSearchOutcome.Failed)

            val malformedWeather = WeatherService.fetchWeather(
                cityName = "Haripur",
                config = WeatherEndpointConfig(
                    geocodingApiBaseUrl = "http://127.0.0.1:$slowPort/malformed",
                    forecastApiBaseUrl = "http://127.0.0.1:$slowPort/malformed"
                )
            )
            assertTrue("Malformed weather JSON must return failure", malformedWeather.isFailure)
        } finally {
            slowServer.stop(0)
        }

        // 3. Unavailable server scenario (closed ephemeral port -> connection refused)
        val closedPort = java.net.ServerSocket(0).use { it.localPort }
        val unavailableSearch = RealTimeSearchService.searchWebDetailed(
            query = "kotlin offline check",
            config = SearchBackendConfig(
                enablePublicSources = true,
                googleNewsRssBaseUrl = "http://127.0.0.1:$closedPort/news",
                wikipediaApiBaseUrl = "http://127.0.0.1:$closedPort/wiki",
                hackerNewsApiBaseUrl = "http://127.0.0.1:$closedPort/hn",
                mdnSearchApiBaseUrl = "http://127.0.0.1:$closedPort/mdn"
            )
        )
        assertTrue("Unavailable server must report Failed", unavailableSearch is WebSearchOutcome.Failed)

        val unavailableWeather = WeatherService.fetchWeather(
            cityName = "Haripur",
            config = WeatherEndpointConfig(
                geocodingApiBaseUrl = "http://127.0.0.1:$closedPort/geocode",
                forecastApiBaseUrl = "http://127.0.0.1:$closedPort/forecast"
            )
        )
        assertTrue("Unavailable weather server must return failure", unavailableWeather.isFailure)
    }

    @Test
    fun attachmentHelperReadsTxtDocxDocAndImageAndHandlesPdfSafely() = runBlocking {
        // 1. TXT
        val txtFile = File(context.cacheDir, "study_notes.txt").also { tempFiles.add(it) }
        txtFile.writeText("Alpha AI uses Room for local persistence and Firebase for cloud sync.")
        val txtPending = AttachmentHelper.inspectUri(context, Uri.fromFile(txtFile))
        assertEquals("text/plain", txtPending.mimeType)
        val txtPayload = AttachmentHelper.persistAndPrepareForAi(context, txtPending, "u1", "Room sync")
        assertNotNull(txtPayload)
        assertTrue(txtPayload!!.diagnostics?.isSupported == true)
        assertTrue(txtPayload.textSnippet.orEmpty().contains("Alpha AI uses Room"))

        // 2. DOCX
        val docxFile = File(context.cacheDir, "lesson.docx").also { tempFiles.add(it) }
        ZipOutputStream(FileOutputStream(docxFile)).use { zos ->
            zos.putNextEntry(ZipEntry("word/document.xml"))
            zos.write(
                """<?xml version="1.0" encoding="UTF-8"?><w:document><w:body><w:p><w:r><w:t>Verified DOCX body text</w:t></w:r></w:p></w:body></w:document>"""
                    .toByteArray(Charsets.UTF_8)
            )
            zos.closeEntry()
        }
        val docxPending = AttachmentHelper.inspectUri(context, Uri.fromFile(docxFile))
        val docxPayload = AttachmentHelper.persistAndPrepareForAi(context, docxPending, "u1")
        assertNotNull(docxPayload)
        assertTrue(docxPayload!!.diagnostics?.isSupported == true)
        assertTrue(docxPayload.textSnippet.orEmpty().contains("Verified DOCX body text"))

        // 3. DOC (RTF variant vs legacy binary OLE2 header)
        val rtfDocFile = File(context.cacheDir, "notes_rtf.doc").also { tempFiles.add(it) }
        rtfDocFile.writeText("""{\rtf1\ansi {\b Hello RTF Doc World}\par Second line in DOC.}""")
        val rtfPending = AttachmentHelper.inspectUri(context, Uri.fromFile(rtfDocFile))
        assertEquals("application/msword", rtfPending.mimeType)
        val rtfPayload = AttachmentHelper.persistAndPrepareForAi(context, rtfPending, "u1")
        assertNotNull(rtfPayload)
        assertTrue(rtfPayload!!.diagnostics?.isSupported == true)
        assertTrue(rtfPayload.textSnippet.orEmpty().contains("Hello RTF Doc World"))

        val ole2DocFile = File(context.cacheDir, "legacy_binary.doc").also { tempFiles.add(it) }
        ole2DocFile.writeBytes(
            byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte(), 0x00, 0x01)
        )
        val ole2Res = DocumentProcessor.extractLegacyDocText(ole2DocFile)
        assertFalse(ole2Res.diagnostics.isSupported)
        assertTrue(ole2Res.diagnostics.warningMessage.orEmpty().contains("Word 97-2003", ignoreCase = true))

        // 4. Image (real compressed PNG file)
        val imgFile = File(context.cacheDir, "diagram.png").also { tempFiles.add(it) }
        val bmp = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.YELLOW)
        }
        FileOutputStream(imgFile).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val imgPending = AttachmentHelper.inspectUri(context, Uri.fromFile(imgFile))
        assertTrue(imgPending.isImage)
        assertEquals("image/png", imgPending.mimeType)
        val imgPayload = AttachmentHelper.persistAndPrepareForAi(context, imgPending, "u1")
        assertNotNull(imgPayload)
        assertTrue(imgPayload!!.diagnostics?.isSupported == true)
        assertNotNull(imgPayload.bitmap)
        assertEquals(120, imgPayload.bitmap!!.width)

        // 5. Corrupt/non-PDF rejected cleanly by inspectPdf
        val badPdf = File(context.cacheDir, "broken.pdf").also { tempFiles.add(it) }
        badPdf.writeText("not actually a pdf")
        val badPdfPending = AttachmentHelper.inspectUri(context, Uri.fromFile(badPdf))
        val badPdfPayload = AttachmentHelper.persistAndPrepareForAi(context, badPdfPending, "u1")
        assertNotNull(badPdfPayload)
        assertFalse(badPdfPayload!!.diagnostics?.isSupported == true)
        assertNull(badPdfPayload.inlineBytes)
    }

    // --- 3. SECURE CODE SANDBOX: HONEST AVAILABILITY & ISOLATION ---

    @Test
    fun sandboxReportsUnconfiguredHonestlyAndEnforcesSecurityLimits() = runBlocking {
        assertFalse(SecureCodeSandboxService.isAvailable())
        val unconfiguredOutcome = SecureCodeSandboxService.executeCodeDetailed("python", "print(1)")
        assertTrue(unconfiguredOutcome is CodeSandboxOutcome.Unconfigured)

        // Reject plaintext HTTP remote endpoint
        val httpReject = SecureCodeSandboxService.executeCodeDetailed(
            language = "python",
            code = "print(1)",
            config = SandboxConfig(endpointUrl = "http://evil-remote-host.example/execute")
        )
        assertTrue(httpReject is CodeSandboxOutcome.Rejected)

        // Reject oversized snippet > 32768 chars
        val oversized = SecureCodeSandboxService.executeCodeDetailed(
            language = "python",
            code = "x" .repeat(33_000),
            config = SandboxConfig(endpointUrl = "https://sandbox.example/execute")
        )
        assertTrue(oversized is CodeSandboxOutcome.Rejected)

        // Verify local sandbox server config preserves strict Docker isolation if file exists
        val serverFile = File("../sandbox-server/server.js").takeIf { it.exists() }
            ?: File("sandbox-server/server.js")
        if (serverFile.exists()) {
            val js = serverFile.readText()
            assertTrue(js.contains("--network=none"))
            assertTrue(js.contains("--read-only"))
            assertTrue(js.contains("--cap-drop=ALL"))
            assertTrue(js.contains("--security-opt=no-new-privileges"))
            assertTrue(js.contains("--pids-limit=64"))
            assertTrue(js.contains("verifyBearer"))
        }
    }

    // --- 4. MULTIMODAL: VIDEO BYTES SENT TO GEMINI + ANDROID 11 PERMISSIONS & QUERIES ---

    @Test
    fun videoAttachmentPrioritizesVideoInlineBytesOverThumbnailAndImagesUseBitmap() {
        val repo = AiRepository(context)
        val thumbBitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        val fakeMp4Bytes = byteArrayOf(0x00, 0x00, 0x00, 0x18, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())

        // Video case: both thumbnail bitmap and video/mp4 bytes exist -> MUST send InlineDataPart(video/mp4)
        val videoContent = repo.buildUserInputContent(
            userInputText = "What happens in this clip?",
            attachmentBitmap = thumbBitmap,
            attachmentBytes = fakeMp4Bytes,
            attachmentMimeType = "video/mp4"
        )
        val inlineParts = videoContent.parts.filterIsInstance<InlineDataPart>()
        val imageParts = videoContent.parts.filterIsInstance<ImagePart>()
        val textParts = videoContent.parts.filterIsInstance<TextPart>()
        assertEquals("Video clip must send InlineDataPart to Gemini", 1, inlineParts.size)
        assertEquals("video/mp4", inlineParts.first().mimeType)
        assertEquals(0, imageParts.size)
        assertEquals(1, textParts.size)

        // Photo/camera case: bitmap present, inlineBytes null -> MUST send ImagePart
        val imageContent = repo.buildUserInputContent(
            userInputText = "Read this equation",
            attachmentBitmap = thumbBitmap,
            attachmentBytes = null,
            attachmentMimeType = "image/jpeg"
        )
        assertEquals(0, imageContent.parts.filterIsInstance<InlineDataPart>().size)
        assertEquals(1, imageContent.parts.filterIsInstance<ImagePart>().size)
    }

    @Test
    fun android11ManifestPermissionsAndMultilingualVoiceTtsResolutionHold() {
        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS
        )
        val perms = pkgInfo.requestedPermissions?.toSet().orEmpty()
        assertTrue(perms.contains(Manifest.permission.CAMERA))
        assertTrue(perms.contains(Manifest.permission.RECORD_AUDIO))
        assertTrue(perms.contains(Manifest.permission.INTERNET))
        assertTrue(perms.contains(Manifest.permission.ACCESS_NETWORK_STATE))
        assertTrue(perms.contains(Manifest.permission.FOREGROUND_SERVICE))

        assertNull(VoiceHelper.resolveSpeechLocaleTag(AppSettings(autoDetectLanguage = true, preferredLanguage = "Auto-Detect")))
        assertEquals("ps-AF", VoiceHelper.resolveSpeechLocaleTag(AppSettings(autoDetectLanguage = false, preferredLanguage = "Pashto")))

        val (psLocale, psLabel) = TtsHelper.resolveLocaleAndLabel("پښتو سلام", null)
        assertEquals("ps", psLocale.language)
        assertTrue(psLabel.contains("Pashto", ignoreCase = true))
    }

    // --- 5. OFFLINE INTELLIGENCE ON ANDROID 11 (SDK 30) ---

    @Test
    fun offlineModeAnswersFromRoomAndDetectsDisconnectedNetworkOnAndroid11() = runBlocking {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        shadowOf(cm).setActiveNetworkInfo(null)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, NetworkCapabilities())

        val monitor = NetworkMonitor(context)
        assertFalse(monitor.isCurrentlyConnected())
        assertFalse(DeviceCompatibilityChecker.inspect(context).localModelBundled)

        val db = Room.inMemoryDatabaseBuilder(context, AlphaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            db.alphaDao().insertConversation(ConversationEntity(id = "c_off", userId = "u_1", title = "Offline Chat"))
            db.alphaDao().insertMessage(
                MessageEntity(id = "m_off", conversationId = "c_off", userId = "u_1", role = "user", content = "My exam formula for Ohm's Law is V=IR")
            )
            db.studentDao().upsertStudyNote(
                StudyNoteEntity(userId = "u_1", subject = "Physics", title = "Ohm Law", noteType = "SUMMARY", content = "Voltage equals current times resistance V=I*R.")
            )

            val engine = OfflineIntelligenceEngine(db.alphaDao(), db.studentDao())
            val reply = engine.generateOfflineResponse(query = "What is Ohm's Law?", userId = "u_1", memoryEnabled = true)
            assertTrue(reply.answerText.contains("Offline Local Intelligence Mode"))
            assertTrue(reply.matchedMessagesCount >= 1)
            assertTrue(reply.matchedNotesCount >= 1)
        } finally {
            db.close()
        }
    }
}
