package com.example

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.*
import com.example.data.repository.StudentAiService
import com.example.data.repository.StudentRepository
import com.example.model.PakistanEducationCatalog
import com.example.model.StudentTutorMode
import com.example.model.UserProfile
import com.example.ui.components.AppDrawer
import com.example.ui.screens.student.StudentDashboardScreen
import com.example.ui.screens.student.StudentTutorScreen
import com.example.ui.theme.AlphaAITheme
import com.example.viewmodel.StudentViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
class StudentLearningSystemTest {

    private val composeRule = createComposeRule()
    private val viewModelStore = ViewModelStore()
    private val trackedViewModels = mutableListOf<StudentViewModel>()

    private lateinit var db: AlphaDatabase
    private lateinit var repo: StudentRepository
    private lateinit var aiService: StudentAiService

    private val databaseCleanupRule = object : ExternalResource() {
        override fun before() {
            AlphaDatabase.resetInstanceForTesting()
            val context = ApplicationProvider.getApplicationContext<Context>()
            db = Room.inMemoryDatabaseBuilder(context, AlphaDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            repo = StudentRepository(db.studentDao())
            aiService = StudentAiService()
        }

        override fun after() {
            // Runs AFTER composeRule has destroyed its Activity and unsubscribed UI collectors.
            val jobs = trackedViewModels.mapNotNull { it.viewModelScopeJobForTesting() }
            trackedViewModels.clear()
            viewModelStore.clear()
            awaitViewModelJobsCompleted(jobs)
            if (::db.isInitialized) {
                db.close()
            }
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
    fun pakistanBoardsLevelsAndAllRequestedSubjectsAreSupported() {
        val requiredBoards = listOf(
            "Abbottabad Board", "Peshawar Board", "Federal Board", "Lahore Board",
            "Rawalpindi Board", "Gujranwala Board", "Multan Board", "Faisalabad Board",
            "Sargodha Board", "Bahawalpur Board"
        )
        requiredBoards.forEach { board ->
            assertTrue(
                "Missing board: $board",
                PakistanEducationCatalog.BOARDS.any { it.contains(board, ignoreCase = true) }
            )
        }

        val requiredSubjects = listOf(
            "Arithmetic", "Algebra", "Geometry", "Trigonometry", "Statistics", "Calculus",
            "Physics", "Chemistry", "Biology", "General Science",
            "Programming", "HTML, CSS, JavaScript", "Python", "Computer Fundamentals", "Databases", "Networking",
            "English", "Urdu", "Pashto", "Islamic Studies", "Pakistan Studies",
            "History", "Geography", "Economics", "Accounting", "Business Studies", "Literature"
        )
        requiredSubjects.forEach { subj ->
            assertTrue("Missing subject: $subj", subj in PakistanEducationCatalog.ALL_SUBJECTS)
        }
    }

    @Test
    fun studentSystemInstructionIncludesPersonalizationSafetyAndBoardHonesty() {
        val profile = StudentProfileEntity(
            userId = "s1",
            educationLevel = "Matric (Class 9–10)",
            gradeClass = "Class 10 (Matric II)",
            boardOrInstitution = "Abbottabad Board (BISE Abbottabad)",
            subjectsCsv = "Physics,Algebra,Python",
            preferredLanguage = "Roman Urdu",
            learningPreferences = "Simple examples first"
        )

        val homeworkInstr = aiService.buildStudentSystemInstruction(
            mode = StudentTutorMode.HOMEWORK_HELPER,
            profile = profile,
            selectedSubject = "Physics",
            hintsOnly = true,
            userPrompt = "Ohm's law samjhao"
        )
        assertTrue(homeworkInstr.contains("Abbottabad Board"))
        assertTrue(homeworkInstr.contains("Class 10"))
        assertTrue(homeworkInstr.contains("HINTS-FIRST MODE ACTIVE"))
        assertTrue(homeworkInstr.contains("Never fabricate official examination schedules"))
        assertTrue(homeworkInstr.contains("biseatd.edu.pk"))
        assertTrue(homeworkInstr.contains("NEVER shame, mock, or judge"))
        assertTrue(homeworkInstr.contains("ACADEMIC INTEGRITY"))
    }

    @Test
    fun structuredJsonParsersHandleQuizFlashcardsAndStudyPlan() {
        val quizJson = """
            ```json
            [
              {
                "type": "MCQ",
                "question": "What is the SI unit of force?",
                "options": ["Joule", "Newton", "Watt", "Pascal"],
                "correctAnswer": "Newton",
                "explanation": "Force is measured in Newtons (kg*m/s^2).",
                "topicTag": "Dynamics"
              },
              {
                "type": "TRUE_FALSE",
                "question": "Velocity is a scalar quantity.",
                "options": ["True", "False"],
                "correctAnswer": "False",
                "explanation": "Velocity has both magnitude and direction, so it is a vector.",
                "topicTag": "Kinematics"
              }
            ]
            ```
        """.trimIndent()

        val questions = StudentAiService.parseQuizJson(quizJson)
        assertEquals(2, questions.size)
        assertEquals("MCQ", questions[0].type)
        assertEquals("Newton", questions[0].correctAnswer)
        assertEquals("False", questions[1].correctAnswer)

        val cardJson = """[{"front":"Define acceleration","back":"Rate of change of velocity per unit time."}]"""
        val cards = StudentAiService.parseFlashcardsJson(cardJson)
        assertEquals(1, cards.size)
        assertEquals("Define acceleration", cards[0].front)

        val planJson = """[{"subject":"Physics","goalTitle":"Revise Chapter 3","scheduledDateIso":"2026-12-16","scheduledTimeLabel":"05:00 PM","durationMinutes":45}]"""
        val plan = StudentAiService.parseStudyPlanJson(planJson, "2026-12-15")
        assertEquals(1, plan.size)
        assertEquals("Physics", plan[0].subject)
        assertEquals(45, plan[0].durationMinutes)
    }

    @Test
    fun spacedRepetitionMissedSessionRebalancingAndPrivacyIsolationWork() = runBlocking {
        // 1. Spaced Repetition SM-2
        val card = FlashcardEntity(id = "f1", userId = "stu_a", subject = "Chemistry", frontQuestion = "pH of pure water?", backAnswer = "7")
        repo.saveFlashcard(card)
        repo.recordFlashcardReview(card, quality = 4)
        val afterFirst = repo.getFlashcards("stu_a").first().first()
        assertEquals(1, afterFirst.repetitions)
        assertEquals(1, afterFirst.intervalDays)

        repo.recordFlashcardReview(afterFirst, quality = 5)
        val afterSecond = repo.getFlashcards("stu_a").first().first()
        assertEquals(2, afterSecond.repetitions)
        assertEquals(6, afterSecond.intervalDays)

        // 2. Missed Study Plan Rebalancing
        val overdue = StudyPlanItemEntity(
            id = "p1",
            userId = "stu_a",
            subject = "Algebra",
            goalTitle = "Quadratic Formula Practice",
            scheduledDateIso = "2020-01-01",
            isCompleted = false
        )
        repo.saveStudyPlanItem(overdue)
        val shifted = repo.rescheduleMissedSessions(listOf(overdue))
        assertEquals(1, shifted)
        val todayIso = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        val updatedPlan = repo.getStudyPlanItems("stu_a").first().first()
        assertTrue(
            "Expected rescheduled date (${updatedPlan.scheduledDateIso}) >= today ($todayIso)",
            updatedPlan.scheduledDateIso >= todayIso
        )

        // 3. Privacy Isolation & Delete All Student Data
        repo.saveStudyNote(StudyNoteEntity(id = "n_a", userId = "stu_a", subject = "Urdu", title = "A", noteType = "SUMMARY", content = "Note A"))
        repo.saveStudyNote(StudyNoteEntity(id = "n_b", userId = "stu_b", subject = "Urdu", title = "B", noteType = "SUMMARY", content = "Note B"))

        repo.deleteAllStudentData("stu_a")
        assertTrue(repo.getStudyNotes("stu_a").first().isEmpty())
        assertTrue(repo.getFlashcards("stu_a").first().isEmpty())
        assertEquals(1, repo.getStudyNotes("stu_b").first().size)
    }

    @Test
    fun appDrawerIncludesStudentModeAndNavigatesCleanly() {
        var studentClicked = false
        composeRule.setContent {
            AlphaAITheme {
                AppDrawer(
                    userProfile = UserProfile(),
                    conversations = emptyList(),
                    currentConversationId = null,
                    onSelectConversation = {},
                    onNewChat = {},
                    onOpenSearch = {},
                    onOpenHistory = {},
                    onOpenImagesAndFiles = {},
                    onOpenSettings = {},
                    onOpenProfile = {},
                    onOpenStudentMode = { studentClicked = true },
                    onLogout = {},
                    onCloseDrawer = {}
                )
            }
        }

        composeRule.onNodeWithTag("drawer_student_mode").assertIsDisplayed().performClick()
        assertTrue(studentClicked)
    }

    @Test
    fun studentDashboardAndTutorRenderAllRequiredTools() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = createTrackedViewModel(app)

        composeRule.setContent {
            AlphaAITheme {
                StudentDashboardScreen(
                    studentViewModel = vm,
                    onOpenTutor = {},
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

        composeRule.onNodeWithText("Student Mode").assertIsDisplayed()
        composeRule.onNodeWithText("STUDENT PROGRESS").assertIsDisplayed()
        composeRule.onNodeWithTag("student_dashboard_list").performScrollToNode(hasText("AI Personal Tutor"))
        composeRule.onNodeWithTag("tool_tutor").assertIsDisplayed()
        composeRule.onNodeWithTag("tool_homework").assertIsDisplayed()
        composeRule.onNodeWithTag("student_dashboard_list").performScrollToNode(hasText("Quiz Generator"))
        composeRule.onNodeWithTag("tool_quiz").assertIsDisplayed()
        composeRule.onNodeWithTag("student_dashboard_list").performScrollToNode(hasText("Coding Tutor"))
        composeRule.onNodeWithTag("tool_coding").assertIsDisplayed()
    }

    @Test
    fun studentTutorShowsHomeworkHintsToggleAndModes() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = createTrackedViewModel(app)
        vm.selectTutorMode(StudentTutorMode.HOMEWORK_HELPER)

        composeRule.setContent {
            AlphaAITheme {
                StudentTutorScreen(studentViewModel = vm, onBack = {})
            }
        }

        composeRule.onNodeWithText("Hints-First Mode (learn before seeing final answer)").assertIsDisplayed()
        composeRule.onNodeWithTag("student_tutor_input").assertIsDisplayed()
        composeRule.onNodeWithTag("student_tutor_send").assertIsDisplayed()
    }

    @Test
    fun studentStreamingModelPairAndDataSavingDirectiveAreDistinct() {
        val (normalPrimary, normalFallback) = StudentAiService.resolveStreamingModelPair(dataSaving = false)
        assertEquals("gemini-4-hydrogen", normalPrimary.first)
        assertEquals("gemini-3.5-flash-lite", normalFallback.first)
        assertNotEquals(normalPrimary.first, normalFallback.first)

        val (savingPrimary, savingFallback) = StudentAiService.resolveStreamingModelPair(dataSaving = true)
        assertEquals("gemini-3.5-flash-lite", savingPrimary.first)
        assertEquals("gemini-4-hydrogen", savingFallback.first)
        assertNotEquals(savingPrimary.first, savingFallback.first)

        val basePrompt = "Base tutor prompt"
        assertEquals(basePrompt, StudentAiService.applyDataSavingDirective(basePrompt, dataSaving = false))
        val savingPrompt = StudentAiService.applyDataSavingDirective(basePrompt, dataSaving = true)
        assertTrue(savingPrompt.contains("DATA SAVING MODE ACTIVE"))
        assertTrue(savingPrompt.contains(basePrompt))
    }
}
