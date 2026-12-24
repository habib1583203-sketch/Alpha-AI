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
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.model.BookTutorAction
import com.example.model.NoteFormatType
import com.example.ui.screens.chat.RenderFormattedContent
import com.example.ui.screens.chat.StreamingBubble
import com.example.ui.screens.chat.ThinkingBubble
import com.example.ui.theme.*
import com.example.util.AttachmentHelper
import com.example.util.NetworkMonitor
import com.example.util.TtsHelper
import com.example.viewmodel.StudentOperationState
import com.example.viewmodel.StudentViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookTutorScreen(
    studentViewModel: StudentViewModel,
    dataSaving: Boolean = false,
    onOpenQuiz: () -> Unit,
    onOpenFlashcards: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val ttsHelper = remember { TtsHelper(context) }
    val currentSpeakingId by ttsHelper.currentSpeakingId.collectAsState()
    val networkMonitor = remember { NetworkMonitor(context) }
    val isConnected by networkMonitor.isConnected.collectAsState(initial = true)

    val profile by studentViewModel.studentProfile.collectAsStateWithLifecycle()
    val files by studentViewModel.studentFiles.collectAsStateWithLifecycle()
    val selectedBook by studentViewModel.selectedBookFile.collectAsStateWithLifecycle()
    val chapterFocus by studentViewModel.bookChapterOrPage.collectAsStateWithLifecycle()
    val messages by studentViewModel.bookMessages.collectAsStateWithLifecycle()
    val opState by studentViewModel.bookOpState.collectAsStateWithLifecycle()

    var input by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    val docPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) studentViewModel.uploadStudentFile(uri, fileTypeTag = "BOOK")
    }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) studentViewModel.uploadStudentFile(uri, fileTypeTag = "LESSON_IMAGE")
    }

    LaunchedEffect(opState) {
        if (opState is StudentOperationState.Success) {
            Toast.makeText(context, (opState as StudentOperationState.Success).message, Toast.LENGTH_SHORT).show()
            studentViewModel.clearOperationStates()
        }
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Book AI Tutor", fontWeight = FontWeight.Bold, color = AlphaSoftWhite, fontSize = 18.sp)
                        Text(
                            text = "${profile.country} • ${profile.curriculum}",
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
                    if (messages.isNotEmpty()) {
                        IconButton(onClick = { studentViewModel.clearBookChat() }) {
                            Icon(Icons.Default.Refresh, contentDescription = "Clear Book Session", tint = AlphaGray)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = AlphaDeepBlack)
            )
        },
        containerColor = AlphaDeepBlack,
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets.exclude(WindowInsets.navigationBars)
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 760.dp)
                    .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
            ) {
            // Upload / Book Picker Strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = { docPicker.launch(arrayOf("application/pdf", "text/*", "*/*")) },
                    colors = ButtonDefaults.buttonColors(containerColor = AlphaGold, contentColor = AlphaDeepBlack),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.height(40.dp).testTag("book_tutor_upload_pdf")
                ) {
                    Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Upload PDF / Notes", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = { imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    border = BorderStroke(1.dp, AlphaGold),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier.height(40.dp).testTag("book_tutor_upload_image")
                ) {
                    Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, tint = AlphaGold, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Lesson Image", fontSize = 12.sp, color = AlphaGold, fontWeight = FontWeight.SemiBold)
                }
            }

            if (files.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    files.forEach { file ->
                        val active = file.id == selectedBook?.id
                        FilterChip(
                            selected = active,
                            onClick = { studentViewModel.selectBookFile(file) },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (file.isImage) Icons.Default.Image else Icons.AutoMirrored.Filled.MenuBook,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            label = {
                                Text(
                                    text = "${file.fileName} (${AttachmentHelper.formatFileSize(file.sizeBytes)})",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    fontSize = 11.sp
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = AlphaGold,
                                selectedLabelColor = AlphaDeepBlack,
                                selectedLeadingIconColor = AlphaDeepBlack,
                                containerColor = AlphaCharcoal,
                                labelColor = AlphaSoftWhite
                            ),
                            border = BorderStroke(1.dp, if (active) AlphaGold else AlphaHairline)
                        )
                    }
                }
            }

            if (selectedBook != null) {
                OutlinedTextField(
                    value = chapterFocus,
                    onValueChange = { studentViewModel.setBookChapterOrPage(it) },
                    placeholder = { Text("Chapter name or page number (e.g., Chapter 4, Page 52) — optional", color = AlphaGray, fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 4.dp)
                        .testTag("book_tutor_chapter_input"),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = AlphaGold,
                        unfocusedBorderColor = AlphaHairline,
                        focusedTextColor = AlphaSoftWhite,
                        unfocusedTextColor = AlphaSoftWhite
                    )
                )

                // Quick Book Actions Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(
                        BookTutorAction.EXPLAIN_CHAPTER to "Explain Chapter",
                        BookTutorAction.CHAPTER_SUMMARY to "Summary",
                        BookTutorAction.IMPORTANT_DEFINITIONS to "Definitions",
                        BookTutorAction.CREATE_MCQS to "MCQs & Test",
                        BookTutorAction.GENERATE_FLASHCARDS to "Flashcards"
                    ).forEach { (action, label) ->
                        OutlinedButton(
                            onClick = {
                                studentViewModel.runBookQuickAction(
                                    action = action,
                                    dataSaving = dataSaving,
                                    onOpenQuiz = onOpenQuiz
                                )
                            },
                            enabled = isConnected && opState !is StudentOperationState.Loading && opState !is StudentOperationState.Streaming,
                            border = BorderStroke(1.dp, AlphaChampagneGold.copy(alpha = 0.45f)),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.height(36.dp)
                        ) {
                            Text(label, color = AlphaChampagneGold, fontSize = 12.sp)
                        }
                    }
                    OutlinedButton(
                        onClick = onOpenFlashcards,
                        border = BorderStroke(1.dp, AlphaHairline),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.height(36.dp)
                    ) {
                        Text("View Flashcards", color = AlphaGray, fontSize = 11.sp)
                    }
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
                        text = "Offline: AI Book analysis requires internet. Any cached summary saved for this book remains viewable below.",
                        color = AlphaSoftWhite,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            // Messages or Empty Book Onboarding
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (messages.isEmpty() && opState is StudentOperationState.Idle) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        contentPadding = PaddingValues(vertical = 16.dp)
                    ) {
                        item {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp),
                                color = AlphaCharcoal,
                                border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.35f))
                            ) {
                                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, tint = AlphaGold, modifier = Modifier.size(22.dp))
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = if (selectedBook == null) "Upload a Textbook, Notes, or Lesson Photo" else "Studying: ${selectedBook!!.fileName}",
                                            color = AlphaSoftWhite,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 15.sp
                                        )
                                    }
                                    Text(
                                        text = "Alpha AI cites visible chapters & pages from your upload and separates facts in your book from extra explanations. Supports non-DRM PDFs, text/notes, and lesson photos up to 10 MB.",
                                        color = AlphaGray,
                                        fontSize = 12.sp,
                                        lineHeight = 18.sp
                                    )
                                }
                            }
                        }

                        if (selectedBook != null && selectedBook!!.cachedSummary.isNotBlank()) {
                            item {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(16.dp),
                                    color = AlphaCharcoal,
                                    border = BorderStroke(1.dp, AlphaHairline)
                                ) {
                                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text("CACHED OFFLINE BOOK SUMMARY", color = AlphaGold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                        RenderFormattedContent(selectedBook!!.cachedSummary, isUser = false)
                                    }
                                }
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
                                                text = "Material: ${msg.attachmentName}",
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
                                                cb.setPrimaryClip(ClipData.newPlainText("Alpha Book Tutor", msg.content))
                                                Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                                            },
                                            modifier = Modifier.minimumInteractiveComponentSize()
                                        ) {
                                            Icon(Icons.Default.ContentCopy, contentDescription = "Copy", tint = AlphaGray, modifier = Modifier.size(14.dp))
                                        }
                                        TextButton(
                                            onClick = {
                                                studentViewModel.saveDirectNote(
                                                    subject = selectedBook?.subject ?: "Book Study",
                                                    title = "Book Note: ${selectedBook?.fileName ?: "Study"}",
                                                    content = msg.content,
                                                    format = NoteFormatType.SUMMARY,
                                                    language = profile.preferredLanguage
                                                )
                                            },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                                        ) {
                                            Text("Save Note", color = AlphaGold, fontSize = 11.sp)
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

            // Question Composer
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                shape = RoundedCornerShape(24.dp),
                color = AlphaCharcoal,
                border = BorderStroke(1.dp, AlphaHairline)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 4.dp, vertical = 8.dp)
                    ) {
                        if (input.isEmpty()) {
                            Text(
                                text = if (selectedBook != null) "Ask anything from '${selectedBook!!.fileName}'..." else "Upload a book/PDF first to ask questions...",
                                color = AlphaGray,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        BasicTextField(
                            value = input,
                            onValueChange = { input = it },
                            textStyle = TextStyle(color = AlphaSoftWhite, fontSize = 14.sp),
                            cursorBrush = SolidColor(AlphaGold),
                            maxLines = 4,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("book_tutor_input")
                        )
                    }

                    val isBusy = opState is StudentOperationState.Loading || opState is StudentOperationState.Streaming
                    val canSend = input.isNotBlank() && selectedBook != null && !isBusy
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(if (canSend) AlphaGold else AlphaGold.copy(alpha = 0.25f))
                            .clickable(enabled = canSend) {
                                val q = input
                                input = ""
                                studentViewModel.sendBookQuestion(q, dataSaving)
                            }
                            .testTag("book_tutor_send"),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send question", tint = AlphaDeepBlack, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
        }
    }
}
