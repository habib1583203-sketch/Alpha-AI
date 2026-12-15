package com.example.ui.screens.student

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.StudentFileEntity
import com.example.ui.screens.chat.RenderFormattedContent
import com.example.ui.theme.*
import com.example.util.AttachmentHelper
import com.example.viewmodel.StudentOperationState
import com.example.viewmodel.StudentViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudentFilesScreen(
    studentViewModel: StudentViewModel,
    onOpenBookTutor: () -> Unit = {},
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val files by studentViewModel.studentFiles.collectAsStateWithLifecycle()
    val opState by studentViewModel.filesOpState.collectAsStateWithLifecycle()

    var selectedFileForSection by remember { mutableStateOf<StudentFileEntity?>(null) }
    var sectionPrompt by remember { mutableStateOf("") }
    var activeAnalysisResult by remember { mutableStateOf<String?>(null) }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) studentViewModel.uploadStudentFile(uri, fileTypeTag = "LESSON_IMAGE")
    }
    val docPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) studentViewModel.uploadStudentFile(uri, fileTypeTag = "BOOK")
    }

    LaunchedEffect(opState) {
        if (opState is StudentOperationState.Success) {
            val msg = (opState as StudentOperationState.Success).message
            if (msg.length > 90) {
                activeAnalysisResult = msg
            } else {
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
            studentViewModel.clearOperationStates()
        } else if (opState is StudentOperationState.Error) {
            Toast.makeText(context, (opState as StudentOperationState.Error).message, Toast.LENGTH_LONG).show()
            studentViewModel.clearOperationStates()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Saved Books & Files", fontWeight = FontWeight.Bold, color = AlphaSoftWhite) },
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
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { docPicker.launch(arrayOf("application/pdf", "text/*", "*/*")) },
                        colors = ButtonDefaults.buttonColors(containerColor = AlphaGold, contentColor = AlphaDeepBlack),
                        modifier = Modifier.weight(1f).height(48.dp)
                    ) {
                        Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Upload Book / PDF", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        border = BorderStroke(1.dp, AlphaGold),
                        modifier = Modifier.weight(1f).height(48.dp)
                    ) {
                        Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, tint = AlphaGold, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Lesson Image", color = AlphaGold, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Files are stored privately on your device (max 10 MB each). Open any file in Book AI Tutor for chapter Q&A, summaries, flashcards & MCQs.",
                    color = AlphaGray,
                    fontSize = 11.sp
                )
            }

            if (opState is StudentOperationState.Loading) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), color = AlphaGold, strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.width(10.dp))
                        Text("Analyzing study material...", color = AlphaChampagneGold, fontSize = 13.sp)
                    }
                }
            }

            if (files.isEmpty()) {
                item {
                    Text("No uploaded books or study documents yet.", color = AlphaGray, fontSize = 13.sp)
                }
            } else {
                items(files, key = { it.id }) { file ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = AlphaCharcoal,
                        border = BorderStroke(1.dp, AlphaHairline)
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = if (file.isImage) Icons.Default.Image else Icons.Default.Description,
                                    contentDescription = null,
                                    tint = AlphaGold
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(file.fileName, color = AlphaSoftWhite, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                    Text(
                                        text = "${AttachmentHelper.formatFileSize(file.sizeBytes)} • ${file.fileTypeTag}",
                                        color = AlphaGray,
                                        fontSize = 11.sp
                                    )
                                }
                                IconButton(onClick = { studentViewModel.deleteStudentFile(file) }) {
                                    Icon(Icons.Default.DeleteOutline, contentDescription = "Delete file", tint = AlphaGray)
                                }
                            }

                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = {
                                        studentViewModel.selectBookFile(file)
                                        onOpenBookTutor()
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = AlphaGold, contentColor = AlphaDeepBlack),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    Text("Open in Book Tutor", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                                OutlinedButton(
                                    onClick = {
                                        studentViewModel.analyzeSavedStudentFile(
                                            fileEntity = file,
                                            actionPrompt = "Summarize this study document clearly with key definitions, main takeaways, and visible page/chapter references.",
                                            saveAsSummaryCache = true,
                                            saveAsNote = true
                                        )
                                    },
                                    border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.5f))
                                ) {
                                    Text("Summarize & Cache", color = AlphaGold, fontSize = 12.sp)
                                }
                                OutlinedButton(
                                    onClick = {
                                        sectionPrompt = ""
                                        selectedFileForSection = file
                                    },
                                    border = BorderStroke(1.dp, AlphaChampagneGold.copy(alpha = 0.45f))
                                ) {
                                    Text("Explain Section", color = AlphaChampagneGold, fontSize = 12.sp)
                                }
                                OutlinedButton(
                                    onClick = {
                                        studentViewModel.analyzeSavedStudentFile(
                                            fileEntity = file,
                                            actionPrompt = "Generate 5 practice questions (mix of MCQs and short questions) with answers and explanations based strictly on this document."
                                        )
                                    },
                                    border = BorderStroke(1.dp, AlphaHairline)
                                ) {
                                    Text("Practice Questions", color = AlphaSoftWhite, fontSize = 12.sp)
                                }
                            }

                            if (file.cachedSummary.isNotBlank()) {
                                HorizontalDivider(color = AlphaHairline)
                                Text("CACHED OFFLINE SUMMARY", color = AlphaGold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                RenderFormattedContent(file.cachedSummary, isUser = false)
                            }
                        }
                    }
                }
            }
        }
    }

    if (selectedFileForSection != null) {
        AlertDialog(
            onDismissRequest = { selectedFileForSection = null },
            title = { Text("Explain Selected Section", color = AlphaSoftWhite, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = sectionPrompt,
                    onValueChange = { sectionPrompt = it },
                    label = { Text("Which page, chapter, or paragraph should I explain?", color = AlphaGray) },
                    minLines = 2,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = AlphaGold,
                        unfocusedBorderColor = AlphaHairline,
                        focusedTextColor = AlphaSoftWhite,
                        unfocusedTextColor = AlphaSoftWhite
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val file = selectedFileForSection!!
                        val q = sectionPrompt.ifBlank { "Explain the hardest concepts in this document step by step." }
                        selectedFileForSection = null
                        studentViewModel.analyzeSavedStudentFile(file, q)
                    }
                ) { Text("Explain", color = AlphaGold, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { selectedFileForSection = null }) { Text("Cancel", color = AlphaGray) }
            },
            containerColor = AlphaCharcoal
        )
    }

    if (activeAnalysisResult != null) {
        AlertDialog(
            onDismissRequest = { activeAnalysisResult = null },
            title = { Text("Document Analysis", color = AlphaSoftWhite, fontWeight = FontWeight.Bold) },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 380.dp)) {
                    item { RenderFormattedContent(activeAnalysisResult.orEmpty(), isUser = false) }
                }
            },
            confirmButton = {
                TextButton(onClick = { activeAnalysisResult = null }) { Text("Close", color = AlphaGold) }
            },
            containerColor = AlphaCharcoal
        )
    }
}
