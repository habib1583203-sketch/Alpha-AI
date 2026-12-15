package com.example.ui.screens.student

import android.Manifest
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.StudyPlanItemEntity
import com.example.model.GlobalEducationCatalog
import com.example.model.QuizDifficulty
import com.example.model.QuizQuestionType
import com.example.ui.theme.*
import com.example.util.StudyReminderScheduler
import com.example.viewmodel.StudentOperationState
import com.example.viewmodel.StudentViewModel
import java.text.SimpleDateFormat
import java.util.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudentQuizScreen(
    studentViewModel: StudentViewModel,
    onBack: () -> Unit
) {
    val profile by studentViewModel.studentProfile.collectAsStateWithLifecycle()
    val questions by studentViewModel.activeQuizQuestions.collectAsStateWithLifecycle()
    val opState by studentViewModel.quizOpState.collectAsStateWithLifecycle()
    val pastResults by studentViewModel.quizResults.collectAsStateWithLifecycle()

    var subject by remember { mutableStateOf(studentViewModel.selectedSubject.value) }
    var topic by remember { mutableStateOf("") }
    var difficulty by remember { mutableStateOf(QuizDifficulty.MEDIUM) }
    var questionType by remember { mutableStateOf(QuizQuestionType.MIXED) }
    var questionCount by remember { mutableIntStateOf(5) }
    val userAnswers = remember { mutableStateMapOf<String, String>() }
    var submitted by remember { mutableStateOf(false) }
    var score by remember { mutableIntStateOf(0) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Quiz & Test Generator", fontWeight = FontWeight.Bold, color = AlphaSoftWhite) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = AlphaSoftWhite)
                    }
                },
                actions = {
                    if (questions.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                userAnswers.clear()
                                submitted = false
                                studentViewModel.clearActiveQuiz()
                            }
                        ) { Text("New Quiz", color = AlphaGold, fontSize = 12.sp) }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = AlphaDeepBlack)
            )
        },
        containerColor = AlphaDeepBlack
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 12.dp)
        ) {
            if (questions.isEmpty()) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = AlphaCharcoal,
                        border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.35f))
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("CREATE PRACTICE QUIZ", color = AlphaGold, fontSize = 12.sp, fontWeight = FontWeight.Bold)

                            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                GlobalEducationCatalog.ALL_GLOBAL_SUBJECTS.forEach { s ->
                                    FilterChip(
                                        selected = subject == s,
                                        onClick = { subject = s },
                                        label = { Text(s, fontSize = 11.sp) },
                                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AlphaGold, selectedLabelColor = AlphaDeepBlack)
                                    )
                                }
                            }

                            OutlinedTextField(
                                value = topic,
                                onValueChange = { topic = it },
                                label = { Text("Topic or Chapter (e.g., Newton's Laws, Quadratic Equations)", color = AlphaGray) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().testTag("quiz_topic_input"),
                                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = AlphaGold, unfocusedBorderColor = AlphaHairline, focusedTextColor = AlphaSoftWhite, unfocusedTextColor = AlphaSoftWhite)
                            )

                            Text("Difficulty", color = AlphaGray, fontSize = 12.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                QuizDifficulty.entries.forEach { d ->
                                    FilterChip(
                                        selected = difficulty == d,
                                        onClick = { difficulty = d },
                                        label = { Text(d.label, fontSize = 12.sp) },
                                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AlphaGold, selectedLabelColor = AlphaDeepBlack)
                                    )
                                }
                            }

                            Text("Question Format & Count", color = AlphaGray, fontSize = 12.sp)
                            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                QuizQuestionType.entries.forEach { t ->
                                    FilterChip(
                                        selected = questionType == t,
                                        onClick = { questionType = t },
                                        label = { Text(t.label, fontSize = 11.sp) },
                                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AlphaChampagneGold, selectedLabelColor = AlphaDeepBlack)
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(3, 5, 10).forEach { c ->
                                    FilterChip(
                                        selected = questionCount == c,
                                        onClick = { questionCount = c },
                                        label = { Text("$c Qs", fontSize = 12.sp) },
                                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = AlphaGold, selectedLabelColor = AlphaDeepBlack)
                                    )
                                }
                            }

                            if (opState is StudentOperationState.Error) {
                                Text((opState as StudentOperationState.Error).message, color = AlphaError, fontSize = 12.sp)
                            }

                            Button(
                                onClick = {
                                    userAnswers.clear()
                                    submitted = false
                                    studentViewModel.generateQuiz(subject, topic, difficulty, questionType, questionCount, profile.preferredLanguage)
                                },
                                enabled = opState !is StudentOperationState.Loading,
                                colors = ButtonDefaults.buttonColors(containerColor = AlphaGold, contentColor = AlphaDeepBlack),
                                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("generate_quiz_button")
                            ) {
                                if (opState is StudentOperationState.Loading) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), color = AlphaDeepBlack, strokeWidth = 2.dp)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Generating Quiz...", fontWeight = FontWeight.Bold)
                                } else {
                                    Text("Generate Quiz", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }

                item {
                    Text("RECENT QUIZ SCORES (${pastResults.size})", color = AlphaGold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }

                items(pastResults, key = { it.id }) { res ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = AlphaCharcoal,
                        border = BorderStroke(1.dp, AlphaHairline)
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("${res.subject} • ${res.topic}", color = AlphaSoftWhite, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                Text("${res.score}/${res.totalQuestions}", color = AlphaGold, fontWeight = FontWeight.Bold)
                            }
                            Text("${res.difficulty} • ${res.summaryFeedback}", color = AlphaGray, fontSize = 12.sp)
                            if (res.weakAreas.isNotBlank()) {
                                Text("Needs practice: ${res.weakAreas}", color = AlphaChampagneGold, fontSize = 11.sp)
                            }
                        }
                    }
                }
            } else {
                items(questions.indices.toList(), key = { questions[it].id }) { idx ->
                    val q = questions[idx]
                    val currentAns = userAnswers[q.id] ?: ""
                    val isCorrect = currentAns.trim().equals(q.correctAnswer.trim(), ignoreCase = true)

                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = AlphaCharcoal,
                        border = BorderStroke(
                            1.dp,
                            when {
                                !submitted -> AlphaHairline
                                isCorrect -> AlphaSuccess
                                else -> AlphaError
                            }
                        )
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Q${idx + 1} (${q.type})", color = AlphaGold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            Text(q.question, color = AlphaSoftWhite, fontSize = 15.sp, fontWeight = FontWeight.Medium)

                            if (q.options.isNotEmpty()) {
                                q.options.forEach { opt ->
                                    val chosen = currentAns == opt
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable(enabled = !submitted) { userAnswers[q.id] = opt }
                                            .padding(vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        RadioButton(
                                            selected = chosen,
                                            onClick = { if (!submitted) userAnswers[q.id] = opt },
                                            colors = RadioButtonDefaults.colors(selectedColor = AlphaGold)
                                        )
                                        Text(opt, color = AlphaSoftWhite, fontSize = 14.sp)
                                    }
                                }
                            } else {
                                OutlinedTextField(
                                    value = currentAns,
                                    onValueChange = { if (!submitted) userAnswers[q.id] = it },
                                    label = { Text("Your answer", color = AlphaGray) },
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = AlphaGold, unfocusedBorderColor = AlphaHairline, focusedTextColor = AlphaSoftWhite, unfocusedTextColor = AlphaSoftWhite)
                                )
                            }

                            if (submitted) {
                                HorizontalDivider(color = AlphaHairline)
                                Text(
                                    text = "Correct Answer: ${q.correctAnswer}",
                                    color = if (isCorrect) AlphaSuccess else AlphaChampagneGold,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp
                                )
                                Text(q.explanation, color = AlphaGray, fontSize = 12.sp)
                            }
                        }
                    }
                }

                item {
                    if (!submitted) {
                        Button(
                            onClick = {
                                val correctCount = questions.count { q ->
                                    userAnswers[q.id]?.trim()?.equals(q.correctAnswer.trim(), ignoreCase = true) == true
                                }
                                val weak = questions.filter { q ->
                                    userAnswers[q.id]?.trim()?.equals(q.correctAnswer.trim(), ignoreCase = true) != true
                                }.map { it.topicTag.ifBlank { topic } }
                                score = correctCount
                                submitted = true
                                studentViewModel.submitQuizResult(subject, topic, difficulty, correctCount, questions.size, weak)
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = AlphaGold, contentColor = AlphaDeepBlack),
                            modifier = Modifier.fillMaxWidth().height(48.dp)
                        ) {
                            Text("Submit & See Explanations", fontWeight = FontWeight.Bold)
                        }
                    } else {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            color = AlphaCharcoalElevated,
                            border = BorderStroke(1.dp, AlphaGold)
                        ) {
                            Text(
                                text = "Score: $score / ${questions.size} saved to Student Progress!",
                                color = AlphaGold,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudentPlannerScreen(
    studentViewModel: StudentViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val items by studentViewModel.studyPlanItems.collectAsStateWithLifecycle()
    val profile by studentViewModel.studentProfile.collectAsStateWithLifecycle()
    val opState by studentViewModel.plannerOpState.collectAsStateWithLifecycle()

    var showAddDialog by remember { mutableStateOf(false) }
    var showAiPlanDialog by remember { mutableStateOf(false) }
    var pendingReminderItem by remember { mutableStateOf<StudyPlanItemEntity?>(null) }

    val notifLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        val item = pendingReminderItem
        pendingReminderItem = null
        if (granted && item != null) {
            studentViewModel.togglePlanItemReminder(item, true)
            Toast.makeText(context, "Study reminder scheduled", Toast.LENGTH_SHORT).show()
        } else if (!granted) {
            Toast.makeText(context, "Notification permission denied — session saved without reminder", Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(opState) {
        if (opState is StudentOperationState.Success) {
            Toast.makeText(context, (opState as StudentOperationState.Success).message, Toast.LENGTH_SHORT).show()
            studentViewModel.clearOperationStates()
        } else if (opState is StudentOperationState.Error) {
            Toast.makeText(context, (opState as StudentOperationState.Error).message, Toast.LENGTH_LONG).show()
            studentViewModel.clearOperationStates()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Study Planner", fontWeight = FontWeight.Bold, color = AlphaSoftWhite) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = AlphaSoftWhite)
                    }
                },
                actions = {
                    IconButton(onClick = { showAddDialog = true }, modifier = Modifier.testTag("add_plan_button")) {
                        Icon(Icons.Default.Add, contentDescription = "Add study goal", tint = AlphaGold)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = AlphaDeepBlack)
            )
        },
        containerColor = AlphaDeepBlack
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 12.dp)
        ) {
            item {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { showAiPlanDialog = true },
                        enabled = opState !is StudentOperationState.Loading,
                        colors = ButtonDefaults.buttonColors(containerColor = AlphaGold, contentColor = AlphaDeepBlack),
                        modifier = Modifier.weight(1f).height(48.dp)
                    ) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("AI Schedule", fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = { studentViewModel.rescheduleMissedPlanItems() },
                        border = BorderStroke(1.dp, AlphaGold),
                        modifier = Modifier.weight(1f).height(48.dp)
                    ) {
                        Text("Rebalance Missed", color = AlphaGold, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
            }

            if (items.isEmpty()) {
                item {
                    Text(
                        text = "No study sessions scheduled yet. Add a study goal (+) or generate a balanced AI schedule.",
                        color = AlphaGray,
                        fontSize = 13.sp
                    )
                }
            } else {
                items(items, key = { it.id }) { item ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = AlphaCharcoal,
                        border = BorderStroke(1.dp, if (item.isCompleted) AlphaSuccess.copy(alpha = 0.5f) else AlphaHairline)
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = item.isCompleted,
                                onCheckedChange = { studentViewModel.togglePlanItemCompleted(item) },
                                colors = CheckboxDefaults.colors(checkedColor = AlphaGold, checkmarkColor = AlphaDeepBlack)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.goalTitle, color = AlphaSoftWhite, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                Text(
                                    text = "${item.subject} • ${item.scheduledDateIso} at ${item.scheduledTimeLabel} (${item.durationMinutes} min)",
                                    color = AlphaChampagneGold,
                                    fontSize = 11.sp
                                )
                                if (item.examDateIso.isNotBlank()) {
                                    Text("Exam target: ${item.examDateIso}", color = AlphaGray, fontSize = 11.sp)
                                }
                            }
                            IconButton(
                                onClick = {
                                    if (item.reminderEnabled) {
                                        studentViewModel.togglePlanItemReminder(item, false)
                                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                        !StudyReminderScheduler.hasNotificationPermission(context)
                                    ) {
                                        pendingReminderItem = item
                                        notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else {
                                        studentViewModel.togglePlanItemReminder(item, true)
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = if (item.reminderEnabled) Icons.Default.NotificationsActive else Icons.Default.NotificationsNone,
                                    contentDescription = "Toggle Reminder",
                                    tint = if (item.reminderEnabled) AlphaGold else AlphaGray
                                )
                            }
                            IconButton(onClick = { studentViewModel.deletePlanItem(item.id) }) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = "Delete session", tint = AlphaGray)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        val today = remember { SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()) }
        var subj by remember { mutableStateOf(studentViewModel.selectedSubject.value) }
        var goal by remember { mutableStateOf("") }
        var dateIso by remember { mutableStateOf(today) }
        var timeLabel by remember { mutableStateOf("05:00 PM") }
        var examDate by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            title = { Text("Add Study Goal", color = AlphaSoftWhite, fontWeight = FontWeight.Bold) },
            text = {
                val fieldColors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = AlphaGold,
                    unfocusedBorderColor = AlphaHairline,
                    focusedTextColor = AlphaSoftWhite,
                    unfocusedTextColor = AlphaSoftWhite
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = subj, onValueChange = { subj = it }, label = { Text("Subject", color = AlphaGray) }, singleLine = true, colors = fieldColors)
                    OutlinedTextField(value = goal, onValueChange = { goal = it }, label = { Text("Study Goal / Chapter", color = AlphaGray) }, colors = fieldColors)
                    OutlinedTextField(value = dateIso, onValueChange = { dateIso = it }, label = { Text("Date (YYYY-MM-DD)", color = AlphaGray) }, singleLine = true, colors = fieldColors)
                    OutlinedTextField(value = timeLabel, onValueChange = { timeLabel = it }, label = { Text("Time (e.g. 05:00 PM)", color = AlphaGray) }, singleLine = true, colors = fieldColors)
                    OutlinedTextField(value = examDate, onValueChange = { examDate = it }, label = { Text("Exam Date (Optional YYYY-MM-DD)", color = AlphaGray) }, singleLine = true, colors = fieldColors)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        studentViewModel.addStudyPlanItem(subj, goal, dateIso, timeLabel, 45, examDate, enableReminder = false)
                        showAddDialog = false
                    }
                ) { Text("Save", color = AlphaGold, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) { Text("Cancel", color = AlphaGray) }
            },
            containerColor = AlphaCharcoal
        )
    }

    if (showAiPlanDialog) {
        var examDate by remember { mutableStateOf("") }
        var hours by remember { mutableStateOf("2.0") }
        var note by remember { mutableStateOf("") }
        val enrolled = remember(profile.subjectsCsv) {
            profile.subjectsCsv.split(",").map { it.trim() }.filter { it.isNotBlank() }
        }
        AlertDialog(
            onDismissRequest = { showAiPlanDialog = false },
            title = { Text("Generate AI Study Plan", color = AlphaSoftWhite, fontWeight = FontWeight.Bold) },
            text = {
                val fieldColors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = AlphaGold,
                    unfocusedBorderColor = AlphaHairline,
                    focusedTextColor = AlphaSoftWhite,
                    unfocusedTextColor = AlphaSoftWhite
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Subjects: ${enrolled.joinToString(", ")}", color = AlphaChampagneGold, fontSize = 12.sp)
                    OutlinedTextField(value = hours, onValueChange = { hours = it }, label = { Text("Daily Study Hours", color = AlphaGray) }, singleLine = true, colors = fieldColors)
                    OutlinedTextField(value = examDate, onValueChange = { examDate = it }, label = { Text("Exam Date (Optional)", color = AlphaGray) }, singleLine = true, colors = fieldColors)
                    OutlinedTextField(value = note, onValueChange = { note = it }, label = { Text("Focus Goal (Optional)", color = AlphaGray) }, colors = fieldColors)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        studentViewModel.generateAiStudyPlan(enrolled, hours.toDoubleOrNull() ?: 2.0, examDate, note)
                        showAiPlanDialog = false
                    }
                ) { Text("Build Plan", color = AlphaGold, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showAiPlanDialog = false }) { Text("Cancel", color = AlphaGray) }
            },
            containerColor = AlphaCharcoal
        )
    }
}
