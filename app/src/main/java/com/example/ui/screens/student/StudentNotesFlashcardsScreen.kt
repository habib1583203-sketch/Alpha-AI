package com.example.ui.screens.student

import android.widget.Toast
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.FlashcardEntity
import com.example.data.local.StudyNoteEntity
import com.example.model.GlobalEducationCatalog
import com.example.model.NoteFormatType
import com.example.ui.screens.chat.RenderFormattedContent
import com.example.ui.theme.*
import com.example.viewmodel.StudentOperationState
import com.example.viewmodel.StudentViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudentNotesScreen(
    studentViewModel: StudentViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val notes by studentViewModel.studyNotes.collectAsStateWithLifecycle()
    val opState by studentViewModel.notesOpState.collectAsStateWithLifecycle()
    val profile by studentViewModel.studentProfile.collectAsStateWithLifecycle()

    var selectedSubject by remember { mutableStateOf(studentViewModel.selectedSubject.value) }
    var noteTitle by remember { mutableStateOf("") }
    var sourceInput by remember { mutableStateOf("") }
    var selectedFormat by remember { mutableStateOf(NoteFormatType.SUMMARY) }
    var noteLanguage by remember { mutableStateOf("English") }
    var expandedNoteId by remember { mutableStateOf<String?>(null) }
    var showSubjectDialog by remember { mutableStateOf(false) }

    val noteLanguages = listOf("English", "Urdu (اردو)", "Roman Urdu", "Pashto (پښتو)", profile.preferredLanguage)

    LaunchedEffect(opState) {
        if (opState is StudentOperationState.Success) {
            Toast.makeText(context, (opState as StudentOperationState.Success).message, Toast.LENGTH_SHORT).show()
            studentViewModel.clearOperationStates()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Smart Notes Generator", fontWeight = FontWeight.Bold, color = AlphaSoftWhite) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = AlphaSoftWhite)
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
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = AlphaCharcoal,
                    border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.35f))
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("GENERATE NEW STUDY NOTES", color = AlphaGold, fontSize = 12.sp, fontWeight = FontWeight.Bold)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedButton(
                                onClick = { showSubjectDialog = true },
                                border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.5f))
                            ) {
                                Text(selectedSubject, color = AlphaGold, fontSize = 12.sp)
                            }
                            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                noteLanguages.distinct().forEach { lang ->
                                    FilterChip(
                                        selected = noteLanguage == lang,
                                        onClick = { noteLanguage = lang },
                                        label = { Text(lang.substringBefore(" ("), fontSize = 11.sp) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = AlphaGold,
                                            selectedLabelColor = AlphaDeepBlack
                                        )
                                    )
                                }
                            }
                        }

                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            NoteFormatType.entries.forEach { fmt ->
                                FilterChip(
                                    selected = selectedFormat == fmt,
                                    onClick = { selectedFormat = fmt },
                                    label = { Text(fmt.label, fontSize = 11.sp) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = AlphaChampagneGold,
                                        selectedLabelColor = AlphaDeepBlack
                                    )
                                )
                            }
                        }

                        OutlinedTextField(
                            value = noteTitle,
                            onValueChange = { noteTitle = it },
                            label = { Text("Note Title (Optional)", color = AlphaGray) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = AlphaGold,
                                unfocusedBorderColor = AlphaHairline,
                                focusedTextColor = AlphaSoftWhite,
                                unfocusedTextColor = AlphaSoftWhite
                            )
                        )

                        OutlinedTextField(
                            value = sourceInput,
                            onValueChange = { sourceInput = it },
                            label = { Text("Enter chapter topic or paste lesson text...", color = AlphaGray) },
                            minLines = 3,
                            maxLines = 6,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("notes_source_input"),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = AlphaGold,
                                unfocusedBorderColor = AlphaHairline,
                                focusedTextColor = AlphaSoftWhite,
                                unfocusedTextColor = AlphaSoftWhite
                            )
                        )

                        if (opState is StudentOperationState.Error) {
                            Text((opState as StudentOperationState.Error).message, color = AlphaError, fontSize = 12.sp)
                        }

                        Button(
                            onClick = {
                                studentViewModel.generateAndSaveStudyNote(
                                    subject = selectedSubject,
                                    title = noteTitle,
                                    sourceText = sourceInput,
                                    format = selectedFormat,
                                    language = noteLanguage
                                )
                            },
                            enabled = opState !is StudentOperationState.Loading,
                            colors = ButtonDefaults.buttonColors(containerColor = AlphaGold, contentColor = AlphaDeepBlack),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("generate_notes_button")
                        ) {
                            if (opState is StudentOperationState.Loading) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), color = AlphaDeepBlack, strokeWidth = 2.dp)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Generating Notes...", fontWeight = FontWeight.Bold)
                            } else {
                                Text("Generate & Save Offline", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            item {
                Text(
                    text = "SAVED OFFLINE NOTES (${notes.size})",
                    color = AlphaGold,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            if (notes.isEmpty()) {
                item {
                    Text(
                        text = "No saved notes yet. Generate notes above or save any AI Tutor explanation.",
                        color = AlphaGray,
                        fontSize = 13.sp
                    )
                }
            } else {
                items(notes, key = { it.id }) { note ->
                    val expanded = expandedNoteId == note.id
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { expandedNoteId = if (expanded) null else note.id },
                        shape = RoundedCornerShape(14.dp),
                        color = AlphaCharcoal,
                        border = BorderStroke(1.dp, AlphaHairline)
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(note.title, color = AlphaSoftWhite, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                    Text("${note.subject} • ${note.noteType} • ${note.language}", color = AlphaChampagneGold, fontSize = 11.sp)
                                }
                                IconButton(onClick = { studentViewModel.deleteNote(note.id) }) {
                                    Icon(Icons.Default.DeleteOutline, contentDescription = "Delete note", tint = AlphaGray)
                                }
                            }
                            if (expanded) {
                                Spacer(modifier = Modifier.height(8.dp))
                                HorizontalDivider(color = AlphaHairline)
                                Spacer(modifier = Modifier.height(8.dp))
                                RenderFormattedContent(note.content, isUser = false)
                                Spacer(modifier = Modifier.height(8.dp))
                                TextButton(
                                    onClick = {
                                        studentViewModel.generateAiFlashcards(
                                            subject = note.subject,
                                            topicOrNote = note.content.take(2500),
                                            count = 5,
                                            language = note.language
                                        )
                                        Toast.makeText(context, "Generating flashcards from note...", Toast.LENGTH_SHORT).show()
                                    }
                                ) {
                                    Icon(Icons.Default.Style, contentDescription = null, tint = AlphaGold, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Convert to Flashcards", color = AlphaGold, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSubjectDialog) {
        AlertDialog(
            onDismissRequest = { showSubjectDialog = false },
            title = { Text("Choose Subject", color = AlphaSoftWhite, fontWeight = FontWeight.Bold) },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                    items(GlobalEducationCatalog.ALL_GLOBAL_SUBJECTS) { s ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedSubject = s
                                    showSubjectDialog = false
                                },
                            color = if (s == selectedSubject) AlphaCharcoalElevated else Color.Transparent
                        ) {
                            Text(s, color = if (s == selectedSubject) AlphaGold else AlphaSoftWhite, modifier = Modifier.padding(12.dp))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSubjectDialog = false }) { Text("Close", color = AlphaGold) }
            },
            containerColor = AlphaCharcoal
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudentFlashcardsScreen(
    studentViewModel: StudentViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val flashcards by studentViewModel.flashcards.collectAsStateWithLifecycle()
    val opState by studentViewModel.flashcardsOpState.collectAsStateWithLifecycle()
    val profile by studentViewModel.studentProfile.collectAsStateWithLifecycle()

    var studyDeckMode by remember { mutableStateOf(false) }
    var currentDeckIndex by remember { mutableIntStateOf(0) }
    var isCardFlipped by remember { mutableStateOf(false) }
    var showEditDialog by remember { mutableStateOf(false) }
    var editingCard by remember { mutableStateOf<FlashcardEntity?>(null) }
    var showAiGenDialog by remember { mutableStateOf(false) }

    val now = remember { System.currentTimeMillis() }
    val dueCards = remember(flashcards, now) {
        val due = flashcards.filter { it.nextReviewAt <= now }
        due.ifEmpty { flashcards }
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
                title = { Text("Smart Flashcards", fontWeight = FontWeight.Bold, color = AlphaSoftWhite) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = AlphaSoftWhite)
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            editingCard = null
                            showEditDialog = true
                        },
                        modifier = Modifier.testTag("add_flashcard_button")
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "Create Flashcard", tint = AlphaGold)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = AlphaDeepBlack)
            )
        },
        containerColor = AlphaDeepBlack
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = {
                        currentDeckIndex = 0
                        isCardFlipped = false
                        studyDeckMode = !studyDeckMode
                    },
                    enabled = flashcards.isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (studyDeckMode) AlphaCharcoalElevated else AlphaGold,
                        contentColor = if (studyDeckMode) AlphaGold else AlphaDeepBlack
                    ),
                    modifier = Modifier.weight(1f).height(48.dp)
                ) {
                    Text(if (studyDeckMode) "View All (${flashcards.size})" else "Revise Due (${dueCards.size})", fontWeight = FontWeight.Bold)
                }

                OutlinedButton(
                    onClick = { showAiGenDialog = true },
                    border = BorderStroke(1.dp, AlphaGold),
                    modifier = Modifier.weight(1f).height(48.dp)
                ) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = AlphaGold, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("AI Generate", color = AlphaGold, fontWeight = FontWeight.Bold)
                }
            }

            if (studyDeckMode && dueCards.isNotEmpty()) {
                val safeIndex = currentDeckIndex.coerceIn(0, dueCards.lastIndex)
                val activeCard = dueCards[safeIndex]

                Text(
                    text = "Card ${safeIndex + 1} of ${dueCards.size} • ${activeCard.subject}",
                    color = AlphaChampagneGold,
                    fontSize = 12.sp
                )

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .clickable { isCardFlipped = !isCardFlipped }
                        .testTag("flashcard_flip_surface"),
                    shape = RoundedCornerShape(20.dp),
                    color = AlphaCharcoal,
                    border = BorderStroke(1.5.dp, AlphaGold.copy(alpha = 0.5f))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = if (isCardFlipped) "ANSWER" else "QUESTION (Tap to flip)",
                            color = AlphaGold,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = if (isCardFlipped) activeCard.backAnswer else activeCard.frontQuestion,
                            color = AlphaSoftWhite,
                            fontSize = 18.sp,
                            lineHeight = 26.sp,
                            textAlign = TextAlign.Center,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                // Spaced Repetition Rating Buttons
                Text("Rate recall for spaced repetition:", color = AlphaGray, fontSize = 12.sp)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf("Again" to 1, "Hard" to 3, "Good" to 4, "Easy" to 5).forEach { (label, quality) ->
                        OutlinedButton(
                            onClick = {
                                studentViewModel.reviewFlashcard(activeCard, quality)
                                isCardFlipped = false
                                currentDeckIndex = if (safeIndex + 1 < dueCards.size) safeIndex + 1 else 0
                            },
                            border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.45f)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(label, color = AlphaChampagneGold, fontSize = 12.sp)
                        }
                    }
                }
            } else {
                if (flashcards.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = "No flashcards yet. Tap + to create one or use AI Generate.",
                            color = AlphaGray,
                            textAlign = TextAlign.Center
                        )
                    }
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(flashcards, key = { it.id }) { card ->
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                color = AlphaCharcoal,
                                border = BorderStroke(1.dp, AlphaHairline)
                            ) {
                                Column(modifier = Modifier.padding(14.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = "${card.subject} • Interval ${card.intervalDays}d",
                                            color = AlphaGold,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.weight(1f)
                                        )
                                        IconButton(
                                            onClick = {
                                                editingCard = card
                                                showEditDialog = true
                                            },
                                            modifier = Modifier.size(30.dp)
                                        ) {
                                            Icon(Icons.Default.Edit, contentDescription = "Edit flashcard", tint = AlphaChampagneGold, modifier = Modifier.size(16.dp))
                                        }
                                        IconButton(
                                            onClick = { studentViewModel.deleteFlashcard(card.id) },
                                            modifier = Modifier.size(30.dp)
                                        ) {
                                            Icon(Icons.Default.DeleteOutline, contentDescription = "Delete flashcard", tint = AlphaGray, modifier = Modifier.size(16.dp))
                                        }
                                    }
                                    Text("Q: ${card.frontQuestion}", color = AlphaSoftWhite, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text("A: ${card.backAnswer}", color = AlphaGray, fontSize = 13.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showEditDialog) {
        var subject by remember { mutableStateOf(editingCard?.subject ?: studentViewModel.selectedSubject.value) }
        var front by remember { mutableStateOf(editingCard?.frontQuestion ?: "") }
        var back by remember { mutableStateOf(editingCard?.backAnswer ?: "") }
        AlertDialog(
            onDismissRequest = { showEditDialog = false },
            title = { Text(if (editingCard == null) "New Flashcard" else "Edit Flashcard", color = AlphaSoftWhite, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = subject,
                        onValueChange = { subject = it },
                        label = { Text("Subject", color = AlphaGray) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = AlphaGold, unfocusedBorderColor = AlphaHairline, focusedTextColor = AlphaSoftWhite, unfocusedTextColor = AlphaSoftWhite)
                    )
                    OutlinedTextField(
                        value = front,
                        onValueChange = { front = it },
                        label = { Text("Front (Question)", color = AlphaGray) },
                        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = AlphaGold, unfocusedBorderColor = AlphaHairline, focusedTextColor = AlphaSoftWhite, unfocusedTextColor = AlphaSoftWhite)
                    )
                    OutlinedTextField(
                        value = back,
                        onValueChange = { back = it },
                        label = { Text("Back (Answer)", color = AlphaGray) },
                        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = AlphaGold, unfocusedBorderColor = AlphaHairline, focusedTextColor = AlphaSoftWhite, unfocusedTextColor = AlphaSoftWhite)
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        studentViewModel.createOrUpdateFlashcard(editingCard?.id, subject, front, back)
                        showEditDialog = false
                    }
                ) { Text("Save", color = AlphaGold, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showEditDialog = false }) { Text("Cancel", color = AlphaGray) }
            },
            containerColor = AlphaCharcoal
        )
    }

    if (showAiGenDialog) {
        var subject by remember { mutableStateOf(studentViewModel.selectedSubject.value) }
        var topic by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAiGenDialog = false },
            title = { Text("Generate AI Flashcards", color = AlphaSoftWhite, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = subject,
                        onValueChange = { subject = it },
                        label = { Text("Subject", color = AlphaGray) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = AlphaGold, unfocusedBorderColor = AlphaHairline, focusedTextColor = AlphaSoftWhite, unfocusedTextColor = AlphaSoftWhite)
                    )
                    OutlinedTextField(
                        value = topic,
                        onValueChange = { topic = it },
                        label = { Text("Lesson topic or key concepts", color = AlphaGray) },
                        minLines = 2,
                        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = AlphaGold, unfocusedBorderColor = AlphaHairline, focusedTextColor = AlphaSoftWhite, unfocusedTextColor = AlphaSoftWhite)
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        studentViewModel.generateAiFlashcards(subject, topic, 5, profile.preferredLanguage)
                        showAiGenDialog = false
                    }
                ) { Text("Generate 5 Cards", color = AlphaGold, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showAiGenDialog = false }) { Text("Cancel", color = AlphaGray) }
            },
            containerColor = AlphaCharcoal
        )
    }
}
