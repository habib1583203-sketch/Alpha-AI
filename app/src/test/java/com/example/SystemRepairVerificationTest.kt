package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AlphaDatabase
import com.example.data.network.CodeSandboxOutcome
import com.example.data.network.RealTimeSearchService
import com.example.data.network.SandboxConfig
import com.example.data.network.SearchBackendConfig
import com.example.data.network.SearchResult
import com.example.data.network.SecureCodeSandboxService
import com.example.data.network.WebSearchOutcome
import com.example.data.repository.AiRepository
import com.example.data.repository.IntentType
import com.example.data.repository.MemoryRepository
import com.example.data.repository.MemorySyncState
import com.example.model.UserProfile
import com.example.ui.components.TaskConfirmationSheet
import com.example.ui.screens.chat.AttachmentOptionsBottomSheet
import com.example.ui.screens.profile.ProfileScreen
import com.example.ui.theme.AlphaAITheme
import com.example.viewmodel.AutonomousTask
import com.example.viewmodel.AutonomousTaskManager
import com.example.viewmodel.AutonomousTaskStatus
import com.example.viewmodel.AutonomousTaskType
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SystemRepairVerificationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: AlphaDatabase
    private lateinit var memoryRepo: MemoryRepository
    private val aiRepo = AiRepository()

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
    }

    @Test
    fun pashtoMixedSentenceDetectsAsPashtoAndGuidesSystemInstructionByContext() {
        val mixedPrompt = "Yar da Firebase error ma rata pa asana Pashto ke explain ka."
        val profile = aiRepo.detectLanguageProfile(mixedPrompt)
        assertEquals("ps", profile.languageId)
        assertTrue(profile.isRomanized)
        assertTrue(profile.isMixed)

        val instruction = aiRepo.buildSystemInstruction(
            intent = aiRepo.detectIntent(mixedPrompt),
            userPrompt = mixedPrompt,
            autoDetectLanguage = true,
            preferredLanguage = "Auto"
        )
        assertTrue(instruction.contains("Pashto"))
        assertTrue(instruction.contains("Treat the local detector above as advisory only"))

        // Verify Roman Urdu sentence does not misclassify as Pashto
        assertEquals("ur-en", aiRepo.detectLanguageProfile("Yaar mera Android project debug karna hai").languageId)
        assertEquals("ur-roman", aiRepo.detectLanguageProfile("Bhai aaj ka din boht acha tha").languageId)
    }

    @Test
    fun zeroConfigSearchParsesFreePublicSourcesAndHandlesDisabledGracefully() = runBlocking {
        assertTrue(RealTimeSearchService.currentConfigFromBuild().enablePublicSources)

        val disabledOutcome = RealTimeSearchService.searchWebDetailed(
            query = "Android 16 release",
            config = SearchBackendConfig(enablePublicSources = false)
        )
        assertTrue(disabledOutcome is WebSearchOutcome.Unconfigured)

        val rssXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0">
              <channel>
                <item>
                  <title>Android 16 Developer Update - Android Blog</title>
                  <link>https://android-developers.googleblog.com/2026/01/release.html</link>
                  <pubDate>Thu, 15 Jan 2026 10:00:00 GMT</pubDate>
                  <description>&lt;p&gt;Official Android platform release notes.&lt;/p&gt;</description>
                  <source url="https://android-developers.googleblog.com">Android Developers Blog</source>
                </item>
              </channel>
            </rss>
        """.trimIndent()
        val rssResults = RealTimeSearchService.parseGoogleNewsRss(rssXml, 5)
        assertEquals(1, rssResults.size)
        assertEquals("Android 16 Developer Update - Android Blog", rssResults[0].title)
        assertEquals("https://android-developers.googleblog.com/2026/01/release.html", rssResults[0].link)
        assertEquals("Android Developers Blog", rssResults[0].source)
        assertEquals("Thu, 15 Jan 2026 10:00:00 GMT", rssResults[0].publishedDate)

        val wikiJson = """
            {
              "query": {
                "search": [
                  {
                    "title": "Kotlin (programming language)",
                    "pageid": 36685971,
                    "snippet": "<span class=\"searchmatch\">Kotlin</span> is a cross-platform language.",
                    "timestamp": "2026-02-01T12:00:00Z"
                  }
                ]
              }
            }
        """.trimIndent()
        val wikiResults = RealTimeSearchService.parseWikipediaSearchResponse(wikiJson, 5)
        assertEquals(1, wikiResults.size)
        assertEquals("https://en.wikipedia.org/?curid=36685971", wikiResults[0].link)
        assertEquals("Wikipedia", wikiResults[0].source)
        assertEquals("Kotlin is a cross-platform language.", wikiResults[0].snippet)

        val hnJson = """
            {
              "hits": [
                {
                  "objectID": "998877",
                  "title": "Kotlin 2.2 Released",
                  "url": "https://kotlinlang.org/docs/whatsnew.html",
                  "author": "jetbrains",
                  "created_at": "2026-02-01T09:00:00.000Z"
                }
              ]
            }
        """.trimIndent()
        val hnResults = RealTimeSearchService.parseHackerNewsResponse(hnJson, 5)
        assertEquals(1, hnResults.size)
        assertEquals("kotlinlang.org", hnResults[0].source)
        assertEquals("2026-02-01T09:00:00.000Z", hnResults[0].publishedDate)

        // Ensure AiRepository embeds verified sources & handles unavailable lookup honestly
        val groundedPrompt = aiRepo.buildSystemInstruction(
            intent = IntentType.RESEARCH,
            userPrompt = "search web kotlin release",
            searchResults = listOf(
                SearchResult(
                    title = "Kotlin Releases",
                    snippet = "Latest stable Kotlin version info",
                    link = "https://kotlinlang.org/releases",
                    source = "kotlinlang.org",
                    publishedDate = "2026-02-01"
                )
            )
        )
        assertTrue(groundedPrompt.contains("VERIFIED LIVE WEB SEARCH RESULTS"))
        assertTrue(groundedPrompt.contains("https://kotlinlang.org/releases"))
        assertTrue(groundedPrompt.contains("Published: 2026-02-01"))

        val offlinePrompt = aiRepo.buildSystemInstruction(
            intent = IntentType.RESEARCH,
            userPrompt = "latest news",
            searchStatusNote = "Live web lookup couldn't reach public sources right now."
        )
        assertTrue(offlinePrompt.contains("Do NOT pretend you searched the live web"))
    }

    @Test
    fun codeSandboxDisabledByDefaultWithoutEnvPromptsAndEnforcesHttpsWhenAttached() = runBlocking {
        assertFalse(SecureCodeSandboxService.isAvailable())

        val unconfigured = SecureCodeSandboxService.executeCodeDetailed(
            language = "python",
            code = "print(2 + 2)",
            config = SandboxConfig()
        )
        assertTrue(unconfigured is CodeSandboxOutcome.Unconfigured)
        val reason = (unconfigured as CodeSandboxOutcome.Unconfigured).reason
        assertFalse(reason.contains(".env"))
        assertFalse(reason.contains("AI Studio Secrets"))

        val insecureRemote = SecureCodeSandboxService.executeCodeDetailed(
            language = "python",
            code = "print(1)",
            config = SandboxConfig(endpointUrl = "http://remote-untrusted.example.com/execute")
        )
        assertTrue(insecureRemote is CodeSandboxOutcome.Rejected)

        val unsupportedLang = SecureCodeSandboxService.executeCodeDetailed(
            language = "brainfuck",
            code = "++++",
            config = SandboxConfig(endpointUrl = "https://sandbox.example.com/execute")
        )
        assertTrue(unsupportedLang is CodeSandboxOutcome.Rejected)

        val execJson = """{"stdout":"42\n","stderr":"","exitCode":0,"timedOut":false,"durationMs":118}"""
        val parsed = SecureCodeSandboxService.parseExecutionResponse(execJson)
        assertTrue(parsed.isExecuted)
        assertEquals("42\n", parsed.output)
        assertEquals(0, parsed.exitCode)
        assertEquals(118L, parsed.durationMs)
    }

    @Test
    fun autonomousTaskManagerEnforcesConfirmationQueueAndJobCancellation() = runBlocking {
        val manager = AutonomousTaskManager(this)

        // 1. User rejects action before execution -> goes to CANCELLED history
        val deferredReject = async {
            manager.requestUserConfirmation(
                type = AutonomousTaskType.WEB_SEARCH,
                title = "Live Web Search",
                description = "Fetch latest news",
                targetSummary = "latest AI news",
                permissionOrRiskNote = "HTTPS"
            )
        }
        delay(30)
        val pending1 = manager.pendingConfirmation.value
        assertNotNull(pending1)
        manager.rejectPendingTask(pending1!!.id)
        assertNull(deferredReject.await())
        assertEquals(AutonomousTaskStatus.CANCELLED, manager.taskHistory.value.first().status)

        // 2. User approves long-running action -> running Job can be cancelled cleanly
        val deferredApprove = async {
            manager.requestUserConfirmation(
                type = AutonomousTaskType.CODE_EXECUTION,
                title = "Run Python Script",
                description = "Runs snippet",
                targetSummary = "while True: pass",
                permissionOrRiskNote = "Sandbox"
            )
        }
        delay(30)
        val pending2 = manager.pendingConfirmation.value!!
        manager.approvePendingTask(pending2.id)
        val approvedTask = deferredApprove.await()
        assertNotNull(approvedTask)

        var workCompleted = false
        val job = manager.launchApprovedTask(
            task = approvedTask!!,
            onComplete = { "Finished" }
        ) {
            delay(5000)
            workCompleted = true
            Unit
        }
        delay(30)
        manager.cancelTask(approvedTask.id)
        job.join()
        assertFalse(workCompleted)
        assertTrue(manager.taskQueue.value.isEmpty())
        assertEquals(AutonomousTaskStatus.CANCELLED, manager.taskHistory.value.first().status)
    }

    @Test
    fun offlineMemoryRepositoryRemainsIsolatedPerUser() = runBlocking {
        memoryRepo.savePreferredName("local_user_1", "Jani")
        memoryRepo.saveMemory("proj", "project", "Alpha AI", "user_uid_xyz")

        val localMemories = memoryRepo.getAllMemories("local_user_1").first()
        val remoteUserMemories = memoryRepo.getAllMemories("user_uid_xyz").first()

        assertEquals(1, localMemories.size)
        assertEquals("Jani", localMemories[0].content)
        assertEquals(1, remoteUserMemories.size)
        assertEquals("Alpha AI", remoteUserMemories[0].content)
        assertEquals(MemorySyncState.LocalOnly, memoryRepo.syncState.value)
    }

    @Test
    fun taskConfirmationAttachmentAndProfileScreensRenderRealControls() {
        var approved = false
        var cancelled = false
        val sampleTask = AutonomousTask(
            type = AutonomousTaskType.CODE_EXECUTION,
            title = "Run PYTHON Snippet in Sandbox",
            description = "Executes snippet in isolated container.",
            targetSummary = "print('hello')",
            permissionOrRiskNote = "Uses HTTPS isolated sandbox",
            status = AutonomousTaskStatus.AWAITING_CONFIRMATION
        )

        composeRule.setContent {
            AlphaAITheme {
                TaskConfirmationSheet(
                    task = sampleTask,
                    onApprove = { approved = true },
                    onCancel = { cancelled = true }
                )
            }
        }
        composeRule.onNodeWithText("Confirm Autonomous Action").assertIsDisplayed()
        composeRule.onNodeWithTag("task_confirm_approve_button").performClick()
        assertTrue(approved)
        composeRule.onNodeWithTag("task_confirm_cancel_button").performClick()
        assertTrue(cancelled)
    }

    @Test
    fun attachmentSheetShowsCameraAndScreenShareAndProfileShowsCloudSync() {
        var cameraClicked = false
        var screenClicked = false

        composeRule.setContent {
            AlphaAITheme {
                AttachmentOptionsBottomSheet(
                    onDismiss = {},
                    onPickImage = {},
                    onPickFile = {},
                    onCaptureCamera = { cameraClicked = true },
                    onShareScreen = { screenClicked = true },
                    onStartLiveVoice = {}
                )
            }
        }

        composeRule.onNodeWithTag("attach_camera_option").performScrollTo().assertIsDisplayed().performClick()
        assertTrue(cameraClicked)
        composeRule.onNodeWithTag("attach_screen_option").performScrollTo().assertIsDisplayed().performClick()
        assertTrue(screenClicked)
    }

    @Test
    fun profileScreenShowsAuthenticatedCloudSyncWithoutStubSwitcher() {
        var syncClicked = false
        composeRule.setContent {
            AlphaAITheme {
                ProfileScreen(
                    userProfile = UserProfile(
                        id = "firebase_uid_123",
                        email = "habib@example.com",
                        displayName = "Habibullah",
                        isAuthenticated = true,
                        accountStatus = "Signed in with Google"
                    ),
                    memorySyncState = MemorySyncState.Synced(1_760_000_000_000L),
                    onSignIn = {},
                    onSyncMemories = { syncClicked = true },
                    onLogout = {},
                    onBack = {}
                )
            }
        }

        composeRule.onNodeWithText("Cloud Memory Synchronization").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("sync_memories_button").performScrollTo().assertIsDisplayed().performClick()
        assertTrue(syncClicked)
    }

    @Test
    fun codeBlockOmitsDeadEndRunButtonWhenSandboxDisabled() {
        composeRule.setContent {
            AlphaAITheme {
                com.example.ui.screens.chat.RenderFormattedContent(
                    content = "```kotlin\nprintln(\"Alpha\")\n```",
                    isUser = false,
                    onRunCode = null
                )
            }
        }
        composeRule.onNodeWithText("KOTLIN").assertIsDisplayed()
        composeRule.onNodeWithTag("run_code_button").assertDoesNotExist()
    }
}
