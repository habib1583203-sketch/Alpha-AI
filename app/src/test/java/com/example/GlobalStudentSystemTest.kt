package com.example

import android.app.Application
import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AlphaDatabase
import com.example.data.local.StudentProfileEntity
import com.example.data.repository.StudentAiService
import com.example.model.GlobalEducationCatalog
import com.example.model.StudentTutorMode
import com.example.ui.screens.student.BookTutorScreen
import com.example.ui.screens.student.StudentDashboardScreen
import com.example.ui.screens.student.StudentProfileScreen
import com.example.ui.theme.AlphaAITheme
import com.example.viewmodel.StudentViewModel
import kotlinx.coroutines.Job
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class GlobalStudentSystemTest {

    private val composeRule = createComposeRule()
    private val viewModelStore = ViewModelStore()
    private val trackedViewModels = mutableListOf<StudentViewModel>()

    private val databaseCleanupRule = object : ExternalResource() {
        override fun before() {
            AlphaDatabase.resetInstanceForTesting()
        }

        override fun after() {
            // Runs AFTER composeRule has destroyed its Activity and unsubscribed UI collectors.
            val jobs = trackedViewModels.mapNotNull { it.viewModelScopeJobForTesting() }
            trackedViewModels.clear()
            viewModelStore.clear()
            awaitViewModelJobsCompleted(jobs)
            AlphaDatabase.resetInstanceForTesting()
        }
    }

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(databaseCleanupRule).around(composeRule)

    private fun createTrackedViewModel(app: Application): StudentViewModel {
        val factory = ViewModelProvider.AndroidViewModelFactory.getInstance(app)
        return ViewModelProvider(viewModelStore, factory)[StudentViewModel::class.java].also { vm ->
            if (trackedViewModels.none { it === vm }) {
                trackedViewModels.add(vm)
            }
        }
    }

    private fun awaitViewModelJobsCompleted(jobs: List<Job>, timeoutMs: Long = 5_000L) {
        val deadlineNanos = System.nanoTime() + timeoutMs * 1_000_000L
        val mainLooper = Shadows.shadowOf(Looper.getMainLooper())
        while (jobs.any { !it.isCompleted }) {
            mainLooper.idle()
            if (jobs.all { it.isCompleted }) break
            if (System.nanoTime() >= deadlineNanos) {
                throw AssertionError(
                    "Timed out waiting for StudentViewModel coroutines to terminate before closing Room."
                )
            }
            Thread.sleep(5L)
        }
        mainLooper.idle()
    }

    @Test
    fun allRequestedCountriesAndInternationalCurriculaAreSupportedAndExtensible() {
        val requiredCountries = listOf(
            "Pakistan", "India", "United States", "United Kingdom", "Canada",
            "Australia", "Saudi Arabia", "United Arab Emirates", "Turkey",
            "Germany", "France", "China", "Japan", "South Korea",
            "Bangladesh", "Nepal", "Malaysia", "Indonesia", "South Africa"
        )
        requiredCountries.forEach { country ->
            val profile = GlobalEducationCatalog.findCountryProfile(country)
            assertEquals("Expected exact country profile for $country", country, profile.countryName)
            assertTrue(profile.regionsOrStates.isNotEmpty())
            assertTrue(profile.curricula.isNotEmpty())
            assertTrue(profile.boardsOrAuthorities.isNotEmpty())
            assertTrue(profile.officialPortals.isNotEmpty())
        }

        // Extensible custom country fallback
        val customCountry = GlobalEducationCatalog.findCountryProfile("Brazil")
        assertEquals("OTHER", customCountry.countryCode)
        assertTrue(customCountry.curricula.contains("International Baccalaureate (IB)"))

        val requiredCurricula = listOf(
            "Cambridge IGCSE", "Cambridge O Levels", "Cambridge A Levels",
            "International Baccalaureate (IB)", "GCSE", "AQA", "Pearson Edexcel",
            "American Curriculum", "Common Core", "AP", "CBSE", "ICSE",
            "Pakistani Matric & Intermediate"
        )
        requiredCurricula.forEach { cur ->
            assertTrue(
                "Missing curriculum: $cur",
                GlobalEducationCatalog.CURRICULUM_NAMES.any { it.contains(cur, ignoreCase = true) }
            )
        }
    }

    @Test
    fun globalAiPromptAdaptsToCountryCurriculumAndEnforcesBookCitationSeparation() {
        val ai = StudentAiService()
        val ukProfile = StudentProfileEntity(
            country = "United Kingdom",
            regionOrState = "England",
            curriculum = "GCSE",
            boardOrInstitution = "AQA",
            educationLevel = "GCSE / National 5 (KS4)",
            gradeClass = "Year 11 (GCSE)",
            learningLevel = "Advanced / Exam-Focused",
            preferredLanguage = "English"
        )

        val examInstr = ai.buildStudentSystemInstruction(
            mode = StudentTutorMode.EXAM_PREP,
            profile = ukProfile,
            selectedSubject = "Physics",
            userPrompt = "Help me practice GCSE Physics waves"
        )
        assertTrue(examInstr.contains("United Kingdom"))
        assertTrue(examInstr.contains("GCSE"))
        assertTrue(examInstr.contains("AQA"))
        assertTrue(examInstr.contains("WORLDWIDE EXAM & FACTUAL HONESTY"))
        assertTrue(examInstr.contains("aqa.org.uk"))

        val bookInstr = ai.buildBookTutorSystemInstruction(
            bookTitle = "IGCSE_Biology_Ch4.pdf",
            chapterOrPageFocus = "Chapter 4, Page 52",
            profile = ukProfile,
            userPrompt = "Explain enzyme lock and key model"
        )
        assertTrue(bookInstr.contains("IGCSE_Biology_Ch4.pdf"))
        assertTrue(bookInstr.contains("Chapter 4, Page 52"))
        assertTrue(bookInstr.contains("From Your Uploaded Book / Material:"))
        assertTrue(bookInstr.contains("Additional Explanation:"))
        assertTrue(bookInstr.contains("COPYRIGHT & ACCESS RESPECT"))
    }

    @Test
    fun globalDashboardShowsBookTutorAndRecommendations() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = createTrackedViewModel(app)

        composeRule.setContent {
            AlphaAITheme {
                StudentDashboardScreen(
                    studentViewModel = vm,
                    onOpenTutor = {},
                    onOpenBookTutor = {},
                    onOpenSubjects = {},
                    onOpenNotes = {},
                    onOpenFlashcards = {},
                    onOpenPlanner = {},
                    onOpenQuiz = {},
                    onOpenFiles = {},
                    onOpenProfile = {},
                    onOpenTranslationChat = {},
                    onBack = {}
                )
            }
        }

        composeRule.onNodeWithText("PERSONALIZED RECOMMENDATIONS & REVISION").assertIsDisplayed()
        composeRule.onNodeWithTag("student_dashboard_list").performScrollToNode(hasText("Book AI Tutor"))
        composeRule.onNodeWithTag("tool_book_tutor").assertIsDisplayed()
        composeRule.onNodeWithTag("student_dashboard_list").performScrollToNode(hasText("Exam Preparation"))
        composeRule.onNodeWithTag("tool_exam_prep").assertIsDisplayed()
    }

    @Test
    fun studentProfileScreenSupportsSwitchingCountryAndCurriculum() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = createTrackedViewModel(app)

        composeRule.setContent {
            AlphaAITheme {
                StudentProfileScreen(studentViewModel = vm, onBack = {})
            }
        }

        composeRule.onNodeWithTag("student_country_selector").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("United Kingdom").performClick()

        // Selecting UK switches division label to Nation / Region and board to AQA
        composeRule.onNodeWithText("Nation / Region").assertIsDisplayed()
        composeRule.onNodeWithText("AQA").assertIsDisplayed()
        composeRule.onNodeWithTag("student_profile_list")
            .performScrollToNode(hasTestTag("save_student_profile_button"))
        composeRule.onNodeWithTag("save_student_profile_button").assertIsDisplayed()
    }

    @Test
    fun bookTutorScreenRendersUploadControlsAndComposer() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = createTrackedViewModel(app)

        composeRule.setContent {
            AlphaAITheme {
                BookTutorScreen(
                    studentViewModel = vm,
                    onOpenQuiz = {},
                    onOpenFlashcards = {},
                    onBack = {}
                )
            }
        }

        composeRule.onNodeWithText("Book AI Tutor").assertIsDisplayed()
        composeRule.onNodeWithTag("book_tutor_upload_pdf").assertIsDisplayed()
        composeRule.onNodeWithTag("book_tutor_upload_image").assertIsDisplayed()
        composeRule.onNodeWithTag("book_tutor_input").assertIsDisplayed()
        composeRule.onNodeWithTag("book_tutor_send").assertIsDisplayed()
    }
}
