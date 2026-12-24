package com.example.ui.screens.student

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.model.GlobalEducationCatalog
import com.example.model.NoteFormatType
import com.example.model.StudentTutorMode
import com.example.ui.screens.chat.RenderFormattedContent
import com.example.ui.screens.chat.StreamingBubble
import com.example.ui.screens.chat.ThinkingBubble
import com.example.ui.theme.*
import com.example.util.NetworkMonitor
import com.example.util.TtsHelper
import com.example.viewmodel.StudentOperationState
import com.example.viewmodel.StudentViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudentTutorScreen(
    studentViewModel: StudentViewModel,
    dataSaving: Boolean = false,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val ttsHelper = remember { TtsHelper(context) }
    val currentSpeakingId by ttsHelper.currentSpeakingId.collectAsState()
    val networkMonitor = remember { NetworkMonitor(context) }
    val isConnected by networkMonitor.isConnected.collectAsState(initial = true)

    val profile by studentViewModel.studentProfile.collectAsStateWithLifecycle()
    val mode by studentViewModel.tutorMode.collectAsStateWithLifecycle()
    val selectedSubject by studentViewModel.selectedSubject.collectAsStateWithLifecycle()
    val hintsOnly by studentViewModel.hintsOnly.collectAsStateWithLifecycle()
    val messages by studentViewModel.tutorMessages.collectAsStateWithLifecycle()
    val pendingAttachment by studentViewModel.tutorPendingAttachment.collectAsStateWithLifecycle()
    val opState by studentViewModel.tutorState.collectAsStateWithLifecycle()

    var input by remember { mutableStateOf("") }
    var showSubjectPicker by remember { mutableStateOf(false) }
    var showAttachDialog by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) studentViewModel.attachTutorUri(uri)
    }
    val docPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) studentViewModel.attachTutorUri(uri)
    }

    LaunchedEffect(messages.size, opState) {
        val lastIdx = if (opState is StudentOperationState.Loading || opState is StudentOperationState.Streaming) {
            messages.size
        } else messages.size - 1
        if (lastIdx >= 0) {
            listState.animateScrollToItem(lastIdx)
        }
    }

    DisposableEffect(Unit) {
        onDispose { ttsHelper.destroy() }
    }

    val quickPrompts = remember(mode, selectedSubject, profile.country, profile.curriculum, profile.boardOrInstitution) {
        when (mode) {
            StudentTutorMode.PERSONAL_TUTOR -> listOf(
                "Explain $selectedSubject basics with a real-life example",
                "Teach me step by step in ${profile.preferredLanguage.substringBefore(" (")}",
                "Give me a beginner-friendly walkthrough first"
            )
            StudentTutorMode.HOMEWORK_HELPER -> listOf(
                "Explain the formula and steps for my question",
                "Give me a hint first without showing the full answer",
                "Why is this step mathematically or scientifically right?"
            )
            StudentTutorMode.EXAM_PREP -> listOf(
                "Create a ${profile.curriculum} (${profile.country}) style practice paper for $selectedSubject",
                "Generate 5 exam-pattern MCQs and 3 structured questions on $selectedSubject",
                "Make a 7-day revision plan for $selectedSubject"
            )
            StudentTutorMode.BOOK_TUTOR -> listOf(
                "Explain the attached book chapter with page references",
                "Summarize key concepts and definitions from this material",
                "Quiz me on this chapter"
            )
            StudentTutorMode.ENGLISH_LANGUAGE -> listOf(
                "Teach English grammar & tenses with clear examples",
                "Check and correct my sentence grammar",
                "Start a vocabulary & conversation practice with me"
            )
            StudentTutorMode.CODING_TUTOR -> listOf(
                "Teach Python loops with a tiny beginner example",
                "Review my HTML/CSS/JavaScript code and explain any bugs",
                "Give me 2 small coding practice exercises"
            )
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(mode.title, fontWeight = FontWeight.Bold, color = AlphaSoftWhite, fontSize = 17.sp)
                        Text(
                            text = "$selectedSubject • ${profile.curriculum} • ${profile.gradeClass}",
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
                    TextButton(onClick = { showSubjectPicker = true }) {
                        Text("Subject", color = AlphaGold, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    if (messages.isNotEmpty()) {
                        IconButton(onClick = { studentViewModel.clearTutorChat() }) {
                            Icon(Icons.Default.Refresh, contentDescription = "Clear Tutor Session", tint = AlphaGray)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = AlphaDeepBlack)
            )
        },
        containerColor = AlphaDeepBlack,
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets.exclude(WindowInsets.navigationBars)
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
        ) {
            // Mode Switcher Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StudentTutorMode.entries.forEach { item ->
                    val selected = item == mode
                    FilterChip(
                        selected = selected,
                        onClick = { studentViewModel.selectTutorMode(item) },
                        label = {
                            Text(
                                text = item.title,
                                fontSize = 12.sp,
                                color = if (selected) AlphaDeepBlack else AlphaSoftWhite
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = AlphaGold,
                            containerColor = AlphaCharcoal
                        ),
                        border = BorderStroke(1.dp, if (selected) AlphaGold else AlphaHairline)
                    )
                }
            }

            if (mode == StudentTutorMode.HOMEWORK_HELPER) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Hints-First Mode (learn before seeing final answer)",
                        color = AlphaChampagneGold,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = hintsOnly,
                        onCheckedChange = { studentViewModel.setHintsOnly(it) },
                        colors = SwitchDefaults.colors(checkedThumbColor = AlphaDeepBlack, checkedTrackColor = AlphaGold)
                    )
                }
            }

            if (!isConnected) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                    color = AlphaError.copy(alpha = 0.2f),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(
                        text = "Offline: AI tutoring needs internet. Saved notes & flashcards are available offline.",
                        color = AlphaSoftWhite,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            // Messages or Starter Prompts
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (messages.isEmpty() && opState is StudentOperationState.Idle) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(Icons.Default.School, contentDescription = null, tint = AlphaGold, modifier = Modifier.size(36.dp))
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = mode.title,
                            color = AlphaSoftWhite,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = mode.subtitle,
                            color = AlphaGray,
                            fontSize = 13.sp
                        )
                        Spacer(modifier = Modifier.height(18.dp))
                        quickPrompts.forEach { sample ->
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .widthIn(max = 560.dp)
                                    .padding(vertical = 4.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        studentViewModel.sendTutorMessage(sample, dataSaving)
                                    },
                                color = AlphaCharcoal,
                                border = BorderStroke(1.dp, AlphaHairline)
                            ) {
                                Text(
                                    text = sample,
                                    color = AlphaChampagneGold,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        contentPadding = PaddingValues(vertical = 12.dp)
                    ) {
                        items(messages, key = { it.id }) { msg ->
                            val isUser = msg.role == "user"
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
                            ) {
                                Surface(
                                    modifier = Modifier.widthIn(max = 580.dp),
                                    shape = RoundedCornerShape(16.dp),
                                    color = if (isUser) AlphaCharcoalElevated else AlphaCharcoal,
                                    border = BorderStroke(1.dp, if (isUser) AlphaGold.copy(alpha = 0.4f) else AlphaHairline)
                                ) {
                                    Column(modifier = Modifier.padding(12.dp)) {
                                        if (!msg.attachmentName.isNullOrBlank()) {
                                            Text(
                                                text = "Attached: ${msg.attachmentName}",
                                                color = AlphaChampagneGold,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Medium
                                            )
                                            Spacer(modifier = Modifier.height(4.dp))
                                        }
                                        RenderFormattedContent(msg.content, isUser)
                                    }
                                }

                                if (!isUser) {
                                    Row(
                                        modifier = Modifier.padding(top = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        IconButton(
                                            onClick = {
                                                if (currentSpeakingId == msg.id) ttsHelper.stop()
                                                else ttsHelper.speak(msg.content, id = msg.id)
                                            },
                                            modifier = Modifier.minimumInteractiveComponentSize()
                                        ) {
                                            Icon(
                                                imageVector = if (currentSpeakingId == msg.id) Icons.AutoMirrored.Filled.VolumeUp else Icons.Default.VolumeMute,
                                                contentDescription = "Listen",
                                                tint = if (currentSpeakingId == msg.id) AlphaGold else AlphaGray,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                                cb.setPrimaryClip(ClipData.newPlainText("Alpha Tutor", msg.content))
                                                Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                                            },
                                            modifier = Modifier.minimumInteractiveComponentSize()
                                        ) {
                                            Icon(Icons.Default.ContentCopy, contentDescription = "Copy", tint = AlphaGray, modifier = Modifier.size(14.dp))
                                        }
                                        TextButton(
                                            onClick = {
                                                studentViewModel.saveDirectNote(
                                                    subject = selectedSubject,
                                                    title = "$selectedSubject • ${mode.title}",
                                                    content = msg.content,
                                                    format = NoteFormatType.REVISION,
                                                    language = profile.preferredLanguage
                                                )
                                                Toast.makeText(context, "Saved to Smart Notes", Toast.LENGTH_SHORT).show()
                                            },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                        ) {
                                            Text("Save Note", color = AlphaGold, fontSize = 11.sp)
                                        }
                                        TextButton(
                                            onClick = {
                                                studentViewModel.generateAiFlashcards(
                                                    subject = selectedSubject,
                                                    topicOrNote = msg.content.take(2000),
                                                    count = 4,
                                                    language = profile.preferredLanguage
                                                )
                                                Toast.makeText(context, "Generating flashcards...", Toast.LENGTH_SHORT).show()
                                            },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                        ) {
                                            Text("Make Flashcards", color = AlphaChampagneGold, fontSize = 11.sp)
                                        }
                                    }
                                }
                            }
                        }

                        if (opState is StudentOperationState.Loading) {
                            item { ThinkingBubble() }
                        } else if (opState is StudentOperationState.Streaming) {
                            item { StreamingBubble(text = (opState as StudentOperationState.Streaming).partialText) }
                        } else if (opState is StudentOperationState.Error) {
                            item {
                                Text(
                                    text = (opState as StudentOperationState.Error).message,
                                    color = AlphaError,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(8.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Composer
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                shape = RoundedCornerShape(24.dp),
                color = AlphaCharcoal,
                border = BorderStroke(1.dp, AlphaHairline)
            ) {
                Column(modifier = Modifier.padding(6.dp)) {
                    if (pendingAttachment != null) {
                        Row(
                            modifier = Modifier
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.AttachFile, contentDescription = null, tint = AlphaGold, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = pendingAttachment!!.fileName,
                                color = AlphaChampagneGold,
                                fontSize = 12.sp,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            IconButton(
                                onClick = { studentViewModel.clearTutorAttachment() },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "Remove attachment", tint = AlphaGray, modifier = Modifier.size(16.dp))
                            }
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = { showAttachDialog = true },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Icon(Icons.Default.Add, contentDescription = "Upload photo or PDF", tint = AlphaSoftWhite)
                        }

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 4.dp, vertical = 8.dp)
                        ) {
                            if (input.isEmpty()) {
                                Text("Ask your study question...", color = AlphaGray, fontSize = 14.sp)
                            }
                            BasicTextField(
                                value = input,
                                onValueChange = { input = it },
                                textStyle = TextStyle(color = AlphaSoftWhite, fontSize = 14.sp),
                                cursorBrush = SolidColor(AlphaGold),
                                maxLines = 4,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("student_tutor_input")
                            )
                        }

                        val isBusy = opState is StudentOperationState.Loading || opState is StudentOperationState.Streaming
                        val canSend = (input.isNotBlank() || pendingAttachment != null) && !isBusy
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(if (canSend) AlphaGold else AlphaGold.copy(alpha = 0.25f))
                                .clickable(enabled = canSend) {
                                    val prompt = input
                                    input = ""
                                    studentViewModel.sendTutorMessage(prompt, dataSaving)
                                }
                                .testTag("student_tutor_send"),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send", tint = AlphaDeepBlack, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }

    if (showAttachDialog) {
        AlertDialog(
            onDismissRequest = { showAttachDialog = false },
            title = { Text("Attach Study Question", color = AlphaSoftWhite, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = {
                            showAttachDialog = false
                            imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }
                    ) {
                        Icon(Icons.Default.Image, contentDescription = null, tint = AlphaGold)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Pick Question Photo", color = AlphaSoftWhite)
                    }
                    TextButton(
                        onClick = {
                            showAttachDialog = false
                            docPicker.launch(arrayOf("application/pdf", "text/*", "*/*"))
                        }
                    ) {
                        Icon(Icons.Default.Description, contentDescription = null, tint = AlphaGold)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Pick PDF or Document (Max 10 MB)", color = AlphaSoftWhite)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAttachDialog = false }) { Text("Close", color = AlphaGold) }
            },
            containerColor = AlphaCharcoal
        )
    }

    if (showSubjectPicker) {
        AlertDialog(
            onDismissRequest = { showSubjectPicker = false },
            title = { Text("Select Active Subject", color = AlphaSoftWhite, fontWeight = FontWeight.Bold) },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                    items(GlobalEducationCatalog.ALL_GLOBAL_SUBJECTS) { subj ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    studentViewModel.setSelectedSubject(subj)
                                    showSubjectPicker = false
                                },
                            color = if (subj == selectedSubject) AlphaCharcoalElevated else Color.Transparent
                        ) {
                            Text(
                                text = subj,
                                color = if (subj == selectedSubject) AlphaGold else AlphaSoftWhite,
                                modifier = Modifier.padding(12.dp),
                                fontSize = 15.sp
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSubjectPicker = false }) { Text("Done", color = AlphaGold) }
            },
            containerColor = AlphaCharcoal
        )
    }
}
