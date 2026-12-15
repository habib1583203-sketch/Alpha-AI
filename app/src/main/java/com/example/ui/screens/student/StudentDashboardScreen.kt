package com.example.ui.screens.student

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.model.GlobalEducationCatalog
import com.example.model.StudentTutorMode
import com.example.ui.theme.*
import com.example.util.NetworkMonitor
import com.example.viewmodel.StudentViewModel

data class StudentToolTile(
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val testTag: String,
    val onClick: () -> Unit
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudentDashboardScreen(
    studentViewModel: StudentViewModel,
    onOpenTutor: (StudentTutorMode) -> Unit,
    onOpenBookTutor: () -> Unit = {},
    onOpenSubjects: () -> Unit,
    onOpenNotes: () -> Unit,
    onOpenFlashcards: () -> Unit,
    onOpenPlanner: () -> Unit,
    onOpenQuiz: () -> Unit,
    onOpenFiles: () -> Unit,
    onOpenProfile: () -> Unit,
    onOpenTranslationChat: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val networkMonitor = remember { NetworkMonitor(context) }
    val isConnected by networkMonitor.isConnected.collectAsState(initial = true)

    val profile by studentViewModel.studentProfile.collectAsStateWithLifecycle()
    val notes by studentViewModel.studyNotes.collectAsStateWithLifecycle()
    val files by studentViewModel.studentFiles.collectAsStateWithLifecycle()
    val flashcards by studentViewModel.flashcards.collectAsStateWithLifecycle()
    val planItems by studentViewModel.studyPlanItems.collectAsStateWithLifecycle()
    val quizResults by studentViewModel.quizResults.collectAsStateWithLifecycle()
    val lessonProgress by studentViewModel.lessonProgress.collectAsStateWithLifecycle()

    val countryMeta = remember(profile.country) { GlobalEducationCatalog.findCountryProfile(profile.country) }
    val subjects = remember(profile.subjectsCsv) {
        profile.subjectsCsv.split(",").map { it.trim() }.filter { it.isNotBlank() }
    }
    val nowMillis = remember { System.currentTimeMillis() }
    val dueFlashcardsCount = remember(flashcards, nowMillis) {
        flashcards.count { it.nextReviewAt <= nowMillis }
    }
    val completedGoalsCount = remember(planItems) { planItems.count { it.isCompleted } }
    val upcomingSession = remember(planItems) {
        planItems.firstOrNull { !it.isCompleted }
    }
    val avgQuizPct = remember(quizResults) {
        if (quizResults.isEmpty()) null
        else {
            val sumPct = quizResults.sumOf { if (it.totalQuestions > 0) (it.score * 100) / it.totalQuestions else 0 }
            sumPct / quizResults.size
        }
    }
    val weakTopics = remember(quizResults) {
        quizResults
            .flatMap { it.weakAreas.split(",") }
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .take(4)
    }

    val recommendations = remember(dueFlashcardsCount, weakTopics, files.size, upcomingSession) {
        buildList {
            if (dueFlashcardsCount > 0) add("Revise $dueFlashcardsCount spaced-repetition flashcard(s) due today.")
            if (weakTopics.isNotEmpty()) add("Review weak quiz topics: ${weakTopics.joinToString(", ")}.")
            if (upcomingSession != null) add("Next goal: ${upcomingSession.goalTitle} (${upcomingSession.scheduledDateIso}).")
            if (files.isEmpty()) add("Upload a PDF textbook or lesson photo in Book AI Tutor to practice from your own books.")
            if (isEmpty()) add("Try a practice quiz or explore your ${profile.curriculum} subjects to build momentum.")
        }
    }

    val tools = listOf(
        StudentToolTile("Book AI Tutor", "${files.size} books • Chapter & PDF Q&A", Icons.Default.MenuBook, "tool_book_tutor") {
            onOpenBookTutor()
        },
        StudentToolTile("AI Personal Tutor", "Step-by-step simple learning", Icons.Default.School, "tool_tutor") {
            onOpenTutor(StudentTutorMode.PERSONAL_TUTOR)
        },
        StudentToolTile("Homework Helper", "Solve, steps, hints & photos", Icons.Default.Assignment, "tool_homework") {
            onOpenTutor(StudentTutorMode.HOMEWORK_HELPER)
        },
        StudentToolTile("Subject Learning", "${subjects.size} enrolled subjects", Icons.AutoMirrored.Filled.MenuBook, "tool_subjects") {
            onOpenSubjects()
        },
        StudentToolTile("Exam Preparation", "${profile.curriculum} practice & MCQs", Icons.Default.FactCheck, "tool_exam_prep") {
            onOpenTutor(StudentTutorMode.EXAM_PREP)
        },
        StudentToolTile("Smart Notes", "${notes.size} cached offline notes", Icons.Default.Description, "tool_notes") {
            onOpenNotes()
        },
        StudentToolTile("Flashcards", "$dueFlashcardsCount due for review", Icons.Default.Style, "tool_flashcards") {
            onOpenFlashcards()
        },
        StudentToolTile("Study Planner", "${planItems.size - completedGoalsCount} active goals", Icons.Default.CalendarMonth, "tool_planner") {
            onOpenPlanner()
        },
        StudentToolTile("Quiz Generator", "${quizResults.size} completed quizzes", Icons.Default.Quiz, "tool_quiz") {
            onOpenQuiz()
        },
        StudentToolTile("English & Languages", "Grammar, vocab & 30+ langs", Icons.Default.RecordVoiceOver, "tool_english") {
            onOpenTutor(StudentTutorMode.ENGLISH_LANGUAGE)
        },
        StudentToolTile("Coding Tutor", "Python, web, code review", Icons.Default.Code, "tool_coding") {
            onOpenTutor(StudentTutorMode.CODING_TUTOR)
        },
        StudentToolTile("Books & Files", "${files.size} saved offline files", Icons.Default.FolderOpen, "tool_files") {
            onOpenFiles()
        },
        StudentToolTile("Translation", "30+ languages translator", Icons.Default.Translate, "tool_translation") {
            onOpenTranslationChat()
        }
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Student Mode", fontWeight = FontWeight.Bold, color = AlphaSoftWhite, fontSize = 18.sp)
                        Text(
                            text = "${profile.country} • ${profile.curriculum} • ${profile.gradeClass}",
                            color = AlphaChampagneGold,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = AlphaSoftWhite)
                    }
                },
                actions = {
                    IconButton(
                        onClick = onOpenProfile,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("student_profile_button")
                    ) {
                        Icon(Icons.Default.Public, contentDescription = "Country & Curriculum Settings", tint = AlphaGold)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = AlphaDeepBlack)
            )
        },
        containerColor = AlphaDeepBlack
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            val columnCount = when {
                maxWidth >= 720.dp -> 3
                else -> 2
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 840.dp)
                    .padding(horizontal = 16.dp)
                    .testTag("student_dashboard_list"),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                contentPadding = PaddingValues(top = 8.dp, bottom = 28.dp)
            ) {
                if (!isConnected) {
                    item {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = AlphaCharcoalElevated,
                            border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.5f))
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.WifiOff, contentDescription = null, tint = AlphaGold, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = "Offline mode: saved books, cached summaries, notes, flashcards, and study planner remain accessible.",
                                    color = AlphaChampagneGold,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                }

                // Global Profile & Progress Overview Card
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        color = AlphaCharcoal,
                        border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.35f))
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "STUDENT PROGRESS",
                                    color = AlphaGold,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.8.sp
                                )
                                TextButton(onClick = onOpenProfile, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                                    Text("Change Country / Curriculum", color = AlphaChampagneGold, fontSize = 12.sp)
                                }
                            }

                            Text(
                                text = "${profile.country} (${profile.regionOrState}) • ${profile.boardOrInstitution.substringBefore(" (")}",
                                color = AlphaSoftWhite,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )

                            Spacer(modifier = Modifier.height(10.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                ProgressStatChip("Books", "${files.size}", Modifier.weight(1f))
                                ProgressStatChip("Notes", "${notes.size}", Modifier.weight(1f))
                                ProgressStatChip("Quiz Avg", if (avgQuizPct != null) "$avgQuizPct%" else "—", Modifier.weight(1f))
                                ProgressStatChip("Goals", "$completedGoalsCount/${planItems.size}", Modifier.weight(1f))
                                ProgressStatChip("Due Cards", "$dueFlashcardsCount", Modifier.weight(1f))
                            }

                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "Lessons Completed: ${lessonProgress.size} • Level: ${profile.learningLevel}",
                                color = AlphaGray,
                                fontSize = 11.sp
                            )
                        }
                    }
                }

                // Personalized Recommendations & Revision Schedule Card
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = AlphaCharcoal,
                        border = BorderStroke(1.dp, AlphaHairline)
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = AlphaGold, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "PERSONALIZED RECOMMENDATIONS & REVISION",
                                    color = AlphaGold,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.6.sp
                                )
                            }
                            recommendations.forEach { rec ->
                                Text("• $rec", color = AlphaSoftWhite, fontSize = 12.sp)
                            }
                            Text(
                                text = "Verified portals (${profile.country}): ${countryMeta.officialPortals.joinToString(", ")}",
                                color = AlphaGray,
                                fontSize = 11.sp
                            )
                        }
                    }
                }

                item {
                    Text(
                        text = "GLOBAL LEARNING TOOLS",
                        color = AlphaGold,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }

                val rows = tools.chunked(columnCount)
                items(rows.size) { rowIndex ->
                    val rowItems = rows[rowIndex]
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        rowItems.forEach { tile ->
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 96.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .testTag(tile.testTag)
                                    .clickable(onClick = tile.onClick),
                                color = AlphaCharcoal,
                                border = BorderStroke(
                                    1.dp,
                                    if (tile.testTag == "tool_book_tutor") AlphaGold.copy(alpha = 0.5f) else AlphaHairline
                                )
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Icon(
                                        imageVector = tile.icon,
                                        contentDescription = tile.title,
                                        tint = AlphaGold,
                                        modifier = Modifier.size(24.dp)
                                    )
                                    Spacer(modifier = Modifier.height(10.dp))
                                    Text(
                                        text = tile.title,
                                        color = AlphaSoftWhite,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = tile.subtitle,
                                        color = AlphaGray,
                                        fontSize = 11.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                        repeat(columnCount - rowItems.size) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProgressStatChip(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = AlphaDeepBlack,
        border = BorderStroke(1.dp, AlphaHairline)
    ) {
        Column(
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(text = value, color = AlphaGold, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(text = label, color = AlphaGray, fontSize = 10.sp, maxLines = 1)
        }
    }
}
