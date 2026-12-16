package com.example

import android.content.Context
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AlphaDatabase
import com.example.data.local.ConversationEntity
import com.example.data.local.FlashcardEntity
import com.example.data.local.MessageEntity
import com.example.data.local.StudentFileEntity
import com.example.data.local.StudyNoteEntity
import com.example.data.local.StudyPlanItemEntity
import com.example.data.network.CodeExecutionResult
import com.example.data.network.CodeSandboxOutcome
import com.example.data.network.RealTimeSearchService
import com.example.data.network.SandboxConfig
import com.example.data.network.SecureCodeSandboxService
import com.example.data.network.WebFetchOutcome
import com.example.data.repository.CentralAiOrchestrator
import com.example.data.repository.MemoryRepository
import com.example.data.repository.OfflineIntelligenceEngine
import com.example.data.repository.SaveMemoryStatus
import com.example.model.AppSettings
import com.example.model.MemoryRecord
import com.example.ui.screens.chat.AttachmentOptionsBottomSheet
import com.example.ui.screens.history.SearchScreen
import com.example.ui.screens.settings.SettingsScreen
import com.example.ui.theme.AlphaAITheme
import com.example.util.AttachmentHelper
import com.example.util.DeviceCompatibilityChecker
import com.example.util.DocumentProcessor
import com.example.util.VoiceHelper
import com.example.viewmodel.SmartMemoryExtractor
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.net.InetSocketAddress
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FiveSystemsUpgradeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: AlphaDatabase
    private lateinit var memoryRepo: MemoryRepository
    private val tempFiles = mutableListOf<File>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AlphaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        memoryRepo = MemoryRepository(db.alphaDao())
    }

    @After
    fun tearDown() {
        db.close()
        tempFiles.forEach { it.delete() }
    }

    // --- SYSTEM 1: COMPLETE PERMANENT MEMORY ---

    @Test
    fun memoryBlocksSensitiveDataDeduplicatesAndRanksRelevantContext() = runBlocking {
        // Sensitive items blocked both in extractor and repository
        val sensitive1 = "Remember my password is SuperSecret123"
        val sensitive2 = "Please remember my api key is AIzaSyDTestToken123456789012345"
        assertTrue(MemoryRepository.containsSensitiveData(sensitive1))
        assertTrue(MemoryRepository.containsSensitiveData(sensitive2))
        assertTrue(SmartMemoryExtractor.extractExplicitMemories(sensitive1).isEmpty())

        val rejected = memoryRepo.saveMemoryDetailed("pwd", "personal", sensitive1, "user_1")
        assertEquals(SaveMemoryStatus.REJECTED_SENSITIVE, rejected)

        // Duplicate prevention
        val firstSave = memoryRepo.saveMemoryDetailed("k1", "project", "Building Kotlin Android App", "user_1")
        val dupSave = memoryRepo.saveMemoryDetailed("k2", "project", "building kotlin android app!", "user_1")
        assertEquals(SaveMemoryStatus.SAVED, firstSave)
        assertEquals(SaveMemoryStatus.UPDATED_EXISTING, dupSave)
        assertEquals(1, memoryRepo.getAllMemories("user_1").first().size)

        // Relevant retrieval prefers preferences, projects, and keyword matches
        memoryRepo.saveMemory("lang_pref", "preference", "Always explain Kotlin with concise code", "user_1")
        memoryRepo.saveMemory("hobby", "personal", "Likes cricket and tea", "user_1")
        memoryRepo.saveMemory("study_goal", "learning", "Preparing BISE Physics numericals", "user_1")

        val all = memoryRepo.getAllMemories("user_1").first()
        val rankedForPhysics = MemoryRepository.retrieveRelevantMemories(
            query = "Help me with BISE Physics numericals",
            memories = all,
            limit = 2
        )
        assertEquals(2, rankedForPhysics.size)
        assertTrue(rankedForPhysics.any { it.content.contains("Physics", ignoreCase = true) })

        // Conversation search matches message bodies too
        db.alphaDao().insertConversation(ConversationEntity(id = "c1", userId = "user_1", title = "Daily Chat"))
        db.alphaDao().insertMessage(
            MessageEntity(id = "m1", conversationId = "c1", userId = "user_1", role = "user", content = "Check Room Migration V7 index")
        )
        val matchedConvs = db.alphaDao().searchConversations("Migration V7", "user_1").first()
        assertEquals(1, matchedConvs.size)
        assertEquals("c1", matchedConvs[0].id)

        // Session summary extractor produces concise non-sensitive summary for >=4 message chats
        val sessionMsgs = listOf(
            MessageEntity(conversationId = "c1", userId = "user_1", role = "user", content = "I am building an offline Android RAG module in Kotlin."),
            MessageEntity(conversationId = "c1", userId = "user_1", role = "assistant", content = "Great, let's design Room DAO search."),
            MessageEntity(conversationId = "c1", userId = "user_1", role = "user", content = "Next I want to add Zip Slip validation and PDF diagnostics."),
            MessageEntity(conversationId = "c1", userId = "user_1", role = "assistant", content = "Sure, let's verify DocumentProcessor.")
        )
        val summary = CentralAiOrchestrator.extractSessionProjectSummary(sessionMsgs, all)
        assertNotNull(summary)
        assertEquals("summary", summary!!.category)
        assertTrue(summary.content.contains("offline Android RAG module"))
    }

    // --- SYSTEM 2: REAL WEB BROWSING & ADVANCED FILE INTELLIGENCE ---

    @Test
    fun documentProcessorHandlesChunkingCsvDocxAndBlocksZipSlip() {
        val longText = buildString {
            repeat(8) { idx -> append("Section $idx details. ").append("x".repeat(650)).append("\n") }
            append("CRITICAL SECTION: Photosynthesis converts light energy into glucose.")
        }
        val chunks = DocumentProcessor.chunkText(longText, chunkSize = 1200, overlap = 150)
        assertTrue(chunks.size >= 4)
        val selected = DocumentProcessor.selectRelevantChunks(chunks, "Explain photosynthesis glucose", maxChunks = 2)
        assertTrue(selected.any { it.content.contains("Photosynthesis") })

        val csvSummary = DocumentProcessor.summarizeCsv("name,grade,subject\nAli,10,Physics\nSara,10,Math")
        assertTrue(csvSummary.contains("2 data rows, 3 columns"))
        assertTrue(csvSummary.contains("Columns: name, grade, subject"))

        // Synthesize minimal valid .docx archive
        val docxFile = File(context.cacheDir, "sample_test.docx").also { tempFiles.add(it) }
        ZipOutputStream(FileOutputStream(docxFile)).use { zos ->
            zos.putNextEntry(ZipEntry("word/document.xml"))
            zos.write(
                """<?xml version="1.0" encoding="UTF-8"?><w:document><w:body><w:p><w:r><w:t>Hello Alpha DOCX</w:t></w:r></w:p></w:body></w:document>"""
                    .toByteArray(Charsets.UTF_8)
            )
            zos.closeEntry()
        }
        val docxRes = DocumentProcessor.extractDocxText(docxFile)
        assertTrue(docxRes.diagnostics.isSupported)
        assertTrue(docxRes.extractedText.orEmpty().contains("Hello Alpha DOCX"))

        // Zip Slip archive must be rejected safely
        assertFalse(DocumentProcessor.isSafeZipEntryName("../../etc/passwd"))
        val unsafeZip = File(context.cacheDir, "evil_zipslip.zip").also { tempFiles.add(it) }
        ZipOutputStream(FileOutputStream(unsafeZip)).use { zos ->
            zos.putNextEntry(ZipEntry("../outside.txt"))
            zos.write("bad".toByteArray())
            zos.closeEntry()
        }
        val zipRes = DocumentProcessor.inspectZipArchive(unsafeZip)
        assertFalse(zipRes.diagnostics.isSupported)
        assertTrue(zipRes.diagnostics.warningMessage.orEmpty().contains("Zip Slip", ignoreCase = true))
    }

    @Test
    fun webBrowsingExtractsUrlsBlocksSsrfAndParsesLocalHttpServerHtml() = runBlocking {
        val urls = RealTimeSearchService.extractUrls("Compare https://kotlinlang.org/docs/home.html and https://developer.android.com.")
        assertEquals(listOf("https://kotlinlang.org/docs/home.html", "https://developer.android.com"), urls)

        // SSRF / non-HTTPS blocks
        assertTrue(RealTimeSearchService.fetchWebPageContent("http://192.168.1.1/router") is WebFetchOutcome.Rejected)
        assertTrue(RealTimeSearchService.fetchWebPageContent("file:///etc/passwd") is WebFetchOutcome.Rejected)
        assertTrue(RealTimeSearchService.isPrivateOrDisallowedHost("127.0.0.1"))
        assertTrue(RealTimeSearchService.isPrivateOrDisallowedHost("localhost"))

        // Real local HttpServer loopback test (allowLoopbackForTesting = true)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/article") { ex ->
            val html = """
                <html><head>
                <title>Alpha Live Browse Test</title>
                <meta property="article:published_time" content="2026-12-01T08:00:00Z"/>
                <script>alert('hidden')</script>
                </head><body><h1>Headline</h1><p>Verified live page excerpt.</p></body></html>
            """.trimIndent().toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
            ex.sendResponseHeaders(200, html.size.toLong())
            ex.responseBody.use { it.write(html) }
        }
        server.start()
        try {
            val port = server.address.port
            val fetchOutcome = RealTimeSearchService.fetchWebPageContent(
                urlString = "http://127.0.0.1:$port/article",
                allowLoopbackForTesting = true
            )
            assertTrue(fetchOutcome is WebFetchOutcome.Success)
            val page = (fetchOutcome as WebFetchOutcome.Success).page
            assertEquals("Alpha Live Browse Test", page.title)
            assertEquals("2026-12-01T08:00:00Z", page.publishedDate)
            assertTrue(page.excerpt.contains("Verified live page excerpt."))
            assertFalse(page.excerpt.contains("alert('hidden')"))
        } finally {
            server.stop(0)
        }
    }

    // --- SYSTEM 3: CODE EXECUTION, SELF-TEST & FIX DIFF ---

    @Test
    fun sandboxSupportsTestCodeRunnerAndSeparatesUnexecutedDiffFromVerifiedDiff() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var capturedRequestBody = ""
        server.createContext("/execute") { ex ->
            capturedRequestBody = ex.requestBody.bufferedReader().readText()
            val responseJson = """{"stdout":"All 2 assertions passed\n","stderr":"","exitCode":0,"timedOut":false,"durationMs":92,"hasTests":true,"testsPassed":true}"""
                .toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, responseJson.size.toLong())
            ex.responseBody.use { it.write(responseJson) }
        }
        server.start()
        try {
            val port = server.address.port
            val outcome = SecureCodeSandboxService.executeCodeDetailed(
                language = "python",
                code = "def add(a, b): return a + b",
                config = SandboxConfig(endpointUrl = "http://127.0.0.1:$port/execute"),
                testCode = "assert add(2, 3) == 5"
            )
            assertTrue(outcome is CodeSandboxOutcome.Executed)
            val exec = (outcome as CodeSandboxOutcome.Executed).result
            assertTrue(exec.hasTests)
            assertEquals(true, exec.testsPassed)
            assertTrue(capturedRequestBody.contains("\"testCode\":\"assert add(2, 3) == 5\""))

            val verifiedDiff = SecureCodeSandboxService.createCodeFixDiff(
                language = "python",
                originalCode = "def add(a, b): return a - b",
                modifiedCode = "def add(a, b): return a + b",
                diagnosis = "Fixed subtraction operator typo.",
                executionResult = exec
            )
            assertTrue(verifiedDiff.verificationStatus.contains("Executed & Verified"))
            assertTrue(verifiedDiff.unifiedDiff.contains("- def add(a, b): return a - b"))
            assertTrue(verifiedDiff.unifiedDiff.contains("+ def add(a, b): return a + b"))

            val suggestionDiff = SecureCodeSandboxService.createCodeFixDiff(
                language = "python",
                originalCode = "def add(a, b): return a - b",
                modifiedCode = "def add(a, b): return a + b",
                diagnosis = "Fixed operator.",
                executionResult = CodeExecutionResult("", "Not run", -1, isExecuted = false)
            )
            assertTrue(suggestionDiff.verificationStatus.contains("Not Executed"))
        } finally {
            server.stop(0)
        }
    }

    // --- SYSTEM 4: MULTIMODAL HONESTY & VIDEO ATTACHMENT ---

    @Test
    fun multimodalCapabilitiesAndVideoAttachmentSheetWorkHonestly() {
        val voiceCaps = VoiceHelper.getVoiceCapabilities(context)
        assertTrue(voiceCaps.isTurnBasedOnly)
        assertTrue(voiceCaps.architectureNote.contains("Turn-based"))

        val videoUri = Uri.parse("file:///tmp/demo_clip.mp4")
        val inspectedVideo = AttachmentHelper.inspectUri(context, videoUri)
        assertTrue(inspectedVideo.isVideo)
        assertFalse(inspectedVideo.isImage)
        assertEquals("video/mp4", inspectedVideo.mimeType)

        var videoClicked = false
        composeRule.setContent {
            AlphaAITheme {
                AttachmentOptionsBottomSheet(
                    onDismiss = {},
                    onPickImage = {},
                    onPickFile = {},
                    onPickVideo = { videoClicked = true },
                    onCaptureCamera = {},
                    onShareScreen = {},
                    onStartLiveVoice = {}
                )
            }
        }
        composeRule.onNodeWithTag("attach_video_option").performScrollTo().assertIsDisplayed().performClick()
        assertTrue(videoClicked)
    }

    // --- SYSTEM 5: OFFLINE LOCAL INTELLIGENCE, DIAGNOSTICS & UNIFIED SEARCH ---

    @Test
    fun offlineIntelligenceEngineAndDiagnosticsWorkFromRoomWithoutCloudWeights() = runBlocking {
        // Compatibility checker threshold check + honest localModelBundled=false
        val (eligibleOk, eligibleMsg) = DeviceCompatibilityChecker.evaluateReadiness(
            totalRamMb = 6144L,
            freeStorageMb = 8192L,
            supports64Bit = true,
            sdkInt = 34
        )
        assertTrue(eligibleOk)
        assertTrue(eligibleMsg.contains("No offline LLM weights are bundled"))

        val (lowRamOk, _) = DeviceCompatibilityChecker.evaluateReadiness(
            totalRamMb = 2048L,
            freeStorageMb = 8192L,
            supports64Bit = true,
            sdkInt = 34
        )
        assertFalse(lowRamOk)
        assertFalse(DeviceCompatibilityChecker.inspect(context).localModelBundled)

        // Seed Room data across all offline stores
        memoryRepo.savePreferredName("u_off", "Habib")
        memoryRepo.saveMemory("proj_key", "project", "Alpha Android Newton Laws Helper", "u_off")
        db.studentDao().upsertStudyNote(
            StudyNoteEntity(
                userId = "u_off",
                subject = "Physics",
                title = "Newton Laws Summary",
                noteType = "SUMMARY",
                content = "Newton's second law states Force equals mass times acceleration (F=ma)."
            )
        )
        db.studentDao().upsertFlashcard(
            FlashcardEntity(
                userId = "u_off",
                subject = "Physics",
                frontQuestion = "Formula of Newton's Second Law?",
                backAnswer = "F = m * a"
            )
        )
        db.studentDao().upsertStudyPlanItem(
            StudyPlanItemEntity(
                userId = "u_off",
                subject = "Physics",
                goalTitle = "Revise Newton numericals",
                scheduledDateIso = "2026-12-20"
            )
        )
        db.studentDao().upsertStudentFile(
            StudentFileEntity(
                userId = "u_off",
                fileName = "physics_newton_ch3.pdf",
                mimeType = "application/pdf",
                localPath = "/tmp/physics.pdf",
                sizeBytes = 1024L,
                isImage = false,
                subject = "Physics",
                cachedSummary = "Covers Newton's three laws of motion."
            )
        )

        val engine = OfflineIntelligenceEngine(db.alphaDao(), db.studentDao())
        val reply = engine.generateOfflineResponse(
            query = "Explain Newton laws and search web if possible",
            userId = "u_off",
            memoryEnabled = true
        )
        assertTrue(reply.answerText.contains("Offline Local Intelligence Mode"))
        assertTrue(reply.answerText.contains("Habib"))
        assertTrue(reply.matchedMemoriesCount >= 1)
        assertTrue(reply.matchedNotesCount >= 1)
        assertTrue(reply.matchedFlashcardsCount >= 1)
        assertTrue(reply.matchedFilesCount >= 1)
        assertTrue(reply.answerText.contains("[Saved Memory]"))
        assertTrue(reply.answerText.contains("[Study Note]"))
        assertTrue(reply.answerText.contains("[Flashcard]"))
        assertTrue(reply.answerText.contains("require an internet connection"))

        // Offline clock check
        val timeReply = engine.generateOfflineResponse(
            query = "What time is it in Haripur?",
            userId = "u_off",
            memoryEnabled = true
        )
        assertTrue(timeReply.answerText.contains("[Local Clock]"))
        assertTrue(timeReply.answerText.contains("Haripur"))
    }

    @Test
    fun unifiedSearchScreenAndSettingsOfflineDiagnosticsRenderCleanly() {
        composeRule.setContent {
            AlphaAITheme {
                SearchScreen(
                    searchQuery = "Newton",
                    searchResults = listOf(ConversationEntity(id = "c1", title = "Newton Doubt")),
                    onSearchQueryChanged = {},
                    onSelectConversation = {},
                    onBack = {},
                    matchingMemories = listOf(
                        MemoryRecord(
                            id = "m1",
                            userId = "u1",
                            key = "k1",
                            category = "project",
                            content = "Newton Formula Sheet",
                            createdAt = 1L,
                            updatedAt = 1L
                        )
                    ),
                    matchingNotes = listOf(
                        StudyNoteEntity(
                            id = "n1",
                            userId = "u1",
                            subject = "Physics",
                            title = "Newton Laws",
                            noteType = "SUMMARY",
                            content = "F=ma"
                        )
                    )
                )
            }
        }
        composeRule.onNodeWithText("CONVERSATIONS & MESSAGES (1)").assertIsDisplayed()
        composeRule.onNodeWithText("SMART MEMORIES (1)").assertIsDisplayed()
        composeRule.onNodeWithText("STUDY NOTES (1)").assertIsDisplayed()
    }

    @Test
    fun settingsScreenDisplaysOfflineDiagnosticsCard() {
        composeRule.setContent {
            AlphaAITheme {
                SettingsScreen(
                    settings = AppSettings(),
                    onUpdateLanguage = { _, _ -> },
                    onToggleAlwaysShowTranslation = {},
                    onToggleDataSaving = {},
                    onToggleNotifications = {},
                    onOpenLiveVoice = {},
                    onOpenProfile = {},
                    isNetworkOnline = false,
                    onBack = {}
                )
            }
        }
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("offline_diagnostics_card"))
        composeRule.onNodeWithTag("offline_diagnostics_card").assertIsDisplayed()
        composeRule.onNodeWithText("Mode: Offline Local Intelligence").assertIsDisplayed()
    }
}
