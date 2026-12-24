package com.example

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AlphaDatabase
import com.example.data.local.StudentFileEntity
import com.example.data.local.StudentProfileEntity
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
import com.example.data.repository.ExecutionStatus
import com.example.data.repository.StudentAiService
import com.example.model.AdminKnowledgeRecord
import com.example.model.AdminMediaRecord
import com.example.model.AppSettings
import com.example.model.BookTutorAction
import com.example.model.SmartPersonality
import com.example.model.WeatherInfo
import com.example.util.CreativeStudioMode
import com.example.util.CreativeStudioOutcome
import com.example.util.CreativeStudioService
import com.example.viewmodel.CapabilityServiceGateway
import com.example.viewmodel.ChatUiState
import com.example.viewmodel.ChatViewModel
import com.example.viewmodel.SettingsViewModel
import com.example.viewmodel.StudentOperationState
import com.example.viewmodel.StudentViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
class PhaseGCompletionTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
    }

    private class RecordingGateway : CapabilityServiceGateway {
        var lastDataSaving: Boolean? = null
        var hangOnStreamGate: CompletableDeferred<Unit>? = null
        var partialChunkBeforeHang: String = ""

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
            BrowseSearchBundle(WebSearchOutcome.Failed("unused"), emptyList())
        override suspend fun searchRealPhotographs(query: String, limit: Int): RealPhotoSearchOutcome =
            RealPhotoSearchOutcome.Failed("unused")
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
            lastDataSaving = dataSaving
            val gate = hangOnStreamGate
            if (gate != null) {
                if (partialChunkBeforeHang.isNotEmpty()) {
                    onChunk(partialChunkBeforeHang)
                }
                gate.await()
                return partialChunkBeforeHang
            }
            val text = "Concise verified response."
            onChunk(text)
            return text
        }

        override suspend fun translateWithGemini(
            text: String,
            sourceLanguageName: String?,
            targetLanguageName: String,
            dataSaving: Boolean
        ): Result<String> = Result.success(text)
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

    @Test
    fun settingsViewModel_persistsAllPreferencesViaDataStoreAcrossInstances(): Unit = runBlocking {
        val first = SettingsViewModel(app)
        awaitCondition { !first.isInitialLoadPendingForTesting() }

        first.updatePreferredLanguage("Urdu", "ur-PK")
        first.updateSecondaryTranslationLanguage("English")
        first.toggleAutoDetectLanguage(false)
        first.toggleAlwaysShowTranslation(true)
        first.toggleDataSaving(true)
        first.toggleNotifications(false)
        first.toggleMemoryEnabled(false)
        first.updatePreferredPersonality(SmartPersonality.CODING_EXPERT.id)
        awaitCondition { !first.isPersistPendingForTesting() }

        val restored = SettingsViewModel(app)
        awaitCondition { !restored.isInitialLoadPendingForTesting() }
        val s = restored.settings.value

        assertEquals("Urdu", s.preferredLanguage)
        assertEquals("Urdu", s.language)
        assertEquals("ur-PK", s.speechLanguageCode)
        assertEquals("English", s.secondaryTranslationLanguage)
        assertFalse(s.autoDetectLanguage)
        assertTrue(s.alwaysShowTranslation)
        assertTrue(s.dataSaving)
        assertFalse(s.notificationsEnabled)
        assertFalse(s.memoryEnabled)
        assertEquals(SmartPersonality.CODING_EXPERT.id, s.preferredPersonalityId)
    }

    @Test
    fun chatViewModel_forwardsDataSavingAndCancelsPreviousConversationObserver(): Unit = runBlocking {
        val gateway = RecordingGateway()
        val vm = ChatViewModel(app)
        val uid = "phaseg_user_${System.nanoTime()}"
        vm.setUserId(uid)
        vm.setCapabilityGatewayForTesting(gateway)
        Shadows.shadowOf(app.mainLooper).idle()

        // Switch conversations and verify old collector job is cancelled
        val conv1 = vm.startNewConversation("Conv 1")
        val job1 = vm.activeConversationObserverJobForTesting()
        assertNotNull(job1)
        assertFalse(job1!!.isCancelled)

        val conv2 = vm.startNewConversation("Conv 2")
        val job2 = vm.activeConversationObserverJobForTesting()
        assertNotNull(job2)
        assertTrue(job1.isCancelled)
        assertFalse(job2!!.isCancelled)
        assertEquals(conv2, vm.currentConversationId.value)

        // Verify dataSaving propagates to generateGeminiStream
        vm.sendMessage(
            content = "Explain Coroutines briefly",
            memoryEnabled = true,
            settings = AppSettings(dataSaving = true)
        )
        awaitCondition {
            vm.chatUiState.value !is ChatUiState.Loading &&
                vm.chatUiState.value !is ChatUiState.Streaming &&
                vm.activeExecutionJobForTesting()?.isActive != true &&
                vm.lastExecutionRecord.value != null
        }
        assertEquals(true, gateway.lastDataSaving)

        // Verify stopGeneration cancels in-flight streaming cleanly and keeps partial response
        val gate = CompletableDeferred<Unit>()
        gateway.hangOnStreamGate = gate
        gateway.partialChunkBeforeHang = "Partial quantum physics explanation"
        vm.sendMessage("Explain quantum physics in detail", memoryEnabled = true, settings = AppSettings())
        awaitCondition { vm.chatUiState.value is ChatUiState.Streaming }
        assertTrue(vm.chatUiState.value is ChatUiState.Streaming)

        vm.stopGeneration()
        gate.cancel()
        awaitCondition {
            vm.chatUiState.value == ChatUiState.Idle &&
                vm.messages.value.any {
                    it.role == "assistant" &&
                        it.content.contains("Partial quantum physics explanation") &&
                        it.content.contains("Stopped by user")
                }
        }
        assertEquals(ChatUiState.Idle, vm.chatUiState.value)
        assertTrue(
            vm.messages.value.any {
                it.role == "assistant" &&
                    it.content.contains("Partial quantum physics explanation") &&
                    it.content.contains("Stopped by user")
            }
        )

        // Verify Creative Studio exclusion skips FLUX/Gemini image generation cleanly
        gateway.hangOnStreamGate = null
        vm.sendMessage("generate a neon mountain poster", memoryEnabled = true, settings = AppSettings())
        awaitCondition {
            vm.lastExecutionRecord.value?.plan?.primaryRoute?.name == "CREATIVE_STUDIO" &&
                vm.chatUiState.value == ChatUiState.Idle
        }
        val creativeRec = vm.lastExecutionRecord.value!!
        assertEquals(ExecutionStatus.UNSUPPORTED, creativeRec.finalStatus)
        assertFalse(creativeRec.geminiInvoked)
        awaitCondition {
            vm.messages.value.lastOrNull { it.role == "assistant" }?.content?.contains("disabled", ignoreCase = true) == true
        }
        assertTrue(vm.messages.value.last { it.role == "assistant" }.content.contains("disabled", ignoreCase = true))

        vm.deleteAllUserData()
        assertFalse(conv1.isBlank())
    }

    @Test
    fun studentViewModel_bookChapterSummaryExecutesSingleAiCallAndSavesNote(): Unit = runBlocking {
        val streamCalls = AtomicInteger(0)
        val analyzeCalls = AtomicInteger(0)
        var capturedDataSaving: Boolean? = null

        val fakeAiService = object : StudentAiService(app) {
            override suspend fun streamBookTutorResponse(
                bookTitle: String,
                chapterOrPageFocus: String,
                prompt: String,
                history: List<Pair<String, String>>,
                profile: StudentProfileEntity,
                bitmap: Bitmap?,
                inlineBytes: ByteArray?,
                mimeType: String?,
                textSnippet: String?,
                dataSaving: Boolean,
                onChunk: (String) -> Unit
            ): String {
                streamCalls.incrementAndGet()
                capturedDataSaving = dataSaving
                val reply = "- Newton's Laws summarize inertia, F=ma, and action-reaction."
                onChunk(reply)
                return reply
            }

            override suspend fun analyzeStudentDocument(
                fileName: String,
                instructionPrompt: String,
                language: String,
                profile: StudentProfileEntity,
                bitmap: Bitmap?,
                inlineBytes: ByteArray?,
                mimeType: String?,
                textSnippet: String?
            ): Result<String> {
                analyzeCalls.incrementAndGet()
                return Result.success("Unexpected duplicate call")
            }
        }

        val uid = "phaseg_student_${System.nanoTime()}"
        val tmpFile = File(app.cacheDir, "chapter_1_physics.txt").apply {
            writeText("Chapter 1: Newton's Laws of Motion. Every object remains at rest unless acted on.")
        }
        val db = AlphaDatabase.getDatabase(app)
        val bookEntity = StudentFileEntity(
            userId = uid,
            fileName = tmpFile.name,
            mimeType = "text/plain",
            localPath = tmpFile.absolutePath,
            sizeBytes = tmpFile.length(),
            isImage = false,
            fileTypeTag = "BOOK",
            subject = "Physics"
        )
        db.studentDao().upsertStudentFile(bookEntity)

        val svm = StudentViewModel(app)
        svm.setUserId(uid)
        svm.setAiServiceForTesting(fakeAiService)
        val collectJob = launch {
            svm.selectedBookFile.collect {}
        }
        try {
            svm.selectBookFile(bookEntity)
            awaitCondition(200) { svm.selectedBookFile.value?.id == bookEntity.id }
            assertEquals(bookEntity.id, svm.selectedBookFile.value?.id)

            svm.runBookQuickAction(BookTutorAction.CHAPTER_SUMMARY, dataSaving = true)
            awaitCondition(200) {
                svm.bookOpState.value is StudentOperationState.Success ||
                    svm.bookOpState.value is StudentOperationState.Error
            }

            assertEquals(1, streamCalls.get())
            assertEquals(0, analyzeCalls.get())
            assertEquals(true, capturedDataSaving)
            assertTrue(svm.bookOpState.value is StudentOperationState.Success)
            assertTrue(svm.bookMessages.value.any { it.role == "assistant" && it.content.contains("Newton's Laws") })

            val savedNotes = db.studentDao().getStudyNotes(uid).first()
            assertTrue(savedNotes.any { it.title == "Summary: ${bookEntity.fileName}" })

            svm.deleteAllStudentData()
            tmpFile.delete()
        } finally {
            collectJob.cancel()
        }
    }
}
