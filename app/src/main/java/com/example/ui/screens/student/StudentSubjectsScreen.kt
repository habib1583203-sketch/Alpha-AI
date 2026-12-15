package com.example.ui.screens.student

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.model.GlobalEducationCatalog
import com.example.model.StudentTutorMode
import com.example.ui.theme.*
import com.example.viewmodel.StudentViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudentSubjectsScreen(
    studentViewModel: StudentViewModel,
    onStudyTopic: (subject: String, topic: String, mode: StudentTutorMode) -> Unit,
    onBack: () -> Unit
) {
    val profile by studentViewModel.studentProfile.collectAsStateWithLifecycle()
    val progress by studentViewModel.lessonProgress.collectAsStateWithLifecycle()
    val enrolledSet = remember(profile.subjectsCsv) {
        profile.subjectsCsv.split(",").map { it.trim() }.filter { it.isNotBlank() }.toSet()
    }
    val completedKeys = remember(progress) {
        progress.map { "${it.subject}::${it.topic}" }.toSet()
    }

    var searchQuery by remember { mutableStateOf("") }
    var expandedSubject by remember { mutableStateOf<String?>(null) }

    val grouped = remember(searchQuery) {
        GlobalEducationCatalog.EXTENDED_SUBJECT_OUTLINES
            .filter { outline ->
                searchQuery.isBlank() ||
                    outline.subject.contains(searchQuery, ignoreCase = true) ||
                    outline.category.contains(searchQuery, ignoreCase = true)
            }
            .groupBy { it.category }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Subjects & Curriculum", fontWeight = FontWeight.Bold, color = AlphaSoftWhite, fontSize = 18.sp)
                        Text("${profile.country} • ${profile.curriculum}", color = AlphaChampagneGold, fontSize = 11.sp)
                    }
                },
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
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search Math, Science, Coding, Humanities...", color = AlphaGray) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = AlphaGold) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = AlphaGold,
                        unfocusedBorderColor = AlphaHairline,
                        focusedTextColor = AlphaSoftWhite,
                        unfocusedTextColor = AlphaSoftWhite
                    )
                )
            }

            grouped.forEach { (category, outlines) ->
                item {
                    Text(
                        text = category.uppercase(),
                        color = AlphaGold,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }

                items(outlines, key = { it.subject }) { outline ->
                    val isEnrolled = outline.subject in enrolledSet
                    val isExpanded = expandedSubject == outline.subject
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = AlphaCharcoal,
                        border = BorderStroke(1.dp, if (isEnrolled) AlphaGold.copy(alpha = 0.45f) else AlphaHairline)
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        expandedSubject = if (isExpanded) null else outline.subject
                                    },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(outline.subject, color = AlphaSoftWhite, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                    Text(
                                        text = "${outline.sampleTopics.size} core topics • Tap to study",
                                        color = AlphaGray,
                                        fontSize = 12.sp
                                    )
                                }
                                FilterChip(
                                    selected = isEnrolled,
                                    onClick = { studentViewModel.toggleEnrolledSubject(outline.subject) },
                                    label = {
                                        Text(
                                            text = if (isEnrolled) "My Subject" else "Add",
                                            fontSize = 11.sp,
                                            color = if (isEnrolled) AlphaDeepBlack else AlphaChampagneGold
                                        )
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = AlphaGold,
                                        containerColor = AlphaDeepBlack
                                    )
                                )
                            }

                            if (isExpanded) {
                                Spacer(modifier = Modifier.height(10.dp))
                                HorizontalDivider(color = AlphaHairline)
                                Spacer(modifier = Modifier.height(8.dp))
                                outline.sampleTopics.forEach { topic ->
                                    val done = "${outline.subject}::$topic" in completedKeys
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        IconButton(
                                            onClick = { studentViewModel.markTopicCompleted(outline.subject, topic) },
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(
                                                imageVector = if (done) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                                contentDescription = "Mark lesson complete",
                                                tint = if (done) AlphaSuccess else AlphaGray,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                        Text(
                                            text = topic,
                                            color = AlphaSoftWhite,
                                            fontSize = 13.sp,
                                            modifier = Modifier.weight(1f)
                                        )
                                        TextButton(
                                            onClick = {
                                                val tutorMode = if (outline.category == "Computer Science") {
                                                    StudentTutorMode.CODING_TUTOR
                                                } else {
                                                    StudentTutorMode.PERSONAL_TUTOR
                                                }
                                                onStudyTopic(outline.subject, topic, tutorMode)
                                            }
                                        ) {
                                            Text("Learn", color = AlphaGold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
