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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.model.GlobalEducationCatalog
import com.example.model.PakistanEducationCatalog
import com.example.ui.theme.*
import com.example.viewmodel.StudentViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudentProfileScreen(
    studentViewModel: StudentViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val profile by studentViewModel.studentProfile.collectAsStateWithLifecycle()

    var country by remember(profile) { mutableStateOf(profile.country) }
    var regionOrState by remember(profile) { mutableStateOf(profile.regionOrState) }
    var curriculum by remember(profile) { mutableStateOf(profile.curriculum) }
    var educationLevel by remember(profile) { mutableStateOf(profile.educationLevel) }
    var gradeClass by remember(profile) { mutableStateOf(profile.gradeClass) }
    var board by remember(profile) { mutableStateOf(profile.boardOrInstitution) }
    var learningLevel by remember(profile) { mutableStateOf(profile.learningLevel) }
    var selectedSubjects by remember(profile) {
        mutableStateOf(profile.subjectsCsv.split(",").map { it.trim() }.filter { it.isNotBlank() }.toSet())
    }
    var preferredLanguage by remember(profile) { mutableStateOf(profile.preferredLanguage) }
    var learningPreferences by remember(profile) { mutableStateOf(profile.learningPreferences) }

    val countryMeta = remember(country) { GlobalEducationCatalog.findCountryProfile(country) }
    val curriculumInfo = remember(curriculum) {
        GlobalEducationCatalog.INTERNATIONAL_CURRICULA.firstOrNull {
            it.name.equals(curriculum, ignoreCase = true)
        }
    }

    var showCountryDialog by remember { mutableStateOf(false) }
    var showRegionDialog by remember { mutableStateOf(false) }
    var showCurriculumDialog by remember { mutableStateOf(false) }
    var showLevelDialog by remember { mutableStateOf(false) }
    var showClassDialog by remember { mutableStateOf(false) }
    var showBoardDialog by remember { mutableStateOf(false) }
    var showLearningLevelDialog by remember { mutableStateOf(false) }
    var showLangDialog by remember { mutableStateOf(false) }
    var showCustomSubjectDialog by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Global Education Setup", fontWeight = FontWeight.Bold, color = AlphaSoftWhite, fontSize = 18.sp)
                        Text("Country, Curriculum, Board & Language", color = AlphaChampagneGold, fontSize = 11.sp)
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
                .padding(horizontal = 16.dp)
                .testTag("student_profile_list"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 12.dp)
        ) {
            item {
                ProfileSelectCard(
                    title = "Country",
                    value = country,
                    modifier = Modifier.testTag("student_country_selector")
                ) { showCountryDialog = true }
            }
            item {
                ProfileSelectCard(
                    title = countryMeta.regionDivisionLabel,
                    value = regionOrState,
                    modifier = Modifier.testTag("student_region_selector")
                ) { showRegionDialog = true }
            }
            item {
                ProfileSelectCard(
                    title = "Curriculum",
                    value = curriculum,
                    modifier = Modifier.testTag("student_curriculum_selector")
                ) { showCurriculumDialog = true }
                if (curriculumInfo != null) {
                    Text(
                        text = "${curriculumInfo.summary} (${curriculumInfo.commonRegionOrAuthority})",
                        color = AlphaGray,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 4.dp, start = 4.dp)
                    )
                }
            }
            item {
                ProfileSelectCard(
                    title = "Board or Examination Authority",
                    value = board,
                    modifier = Modifier.testTag("student_board_selector")
                ) { showBoardDialog = true }
            }
            item {
                ProfileSelectCard("Education Level", educationLevel) { showLevelDialog = true }
            }
            item {
                ProfileSelectCard("Class / Grade / Academic Year", gradeClass) { showClassDialog = true }
            }
            item {
                ProfileSelectCard("Learning Level", learningLevel) { showLearningLevelDialog = true }
            }
            item {
                ProfileSelectCard("Preferred Explanation Language", preferredLanguage) { showLangDialog = true }
            }
            item {
                OutlinedTextField(
                    value = learningPreferences,
                    onValueChange = { learningPreferences = it },
                    label = { Text("Learning Preferences (e.g., visual analogies, hints first)", color = AlphaGray) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = AlphaGold,
                        unfocusedBorderColor = AlphaHairline,
                        focusedTextColor = AlphaSoftWhite,
                        unfocusedTextColor = AlphaSoftWhite
                    )
                )
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("MY SUBJECTS (${selectedSubjects.size})", color = AlphaGold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    TextButton(onClick = { showCustomSubjectDialog = true }) {
                        Icon(Icons.Default.Add, contentDescription = null, tint = AlphaGold, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Custom Subject", color = AlphaGold, fontSize = 12.sp)
                    }
                }
                val subjectChoices = (GlobalEducationCatalog.ALL_GLOBAL_SUBJECTS + selectedSubjects).distinct()
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    subjectChoices.forEach { subj ->
                        val active = subj in selectedSubjects
                        FilterChip(
                            selected = active,
                            onClick = {
                                selectedSubjects = if (active && selectedSubjects.size > 1) {
                                    selectedSubjects - subj
                                } else {
                                    selectedSubjects + subj
                                }
                            },
                            label = { Text(subj, fontSize = 11.sp) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = AlphaGold,
                                selectedLabelColor = AlphaDeepBlack
                            )
                        )
                    }
                }
            }
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = AlphaCharcoal,
                    border = BorderStroke(1.dp, AlphaHairline)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = AlphaGold, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Verified Exam Portals ($country)", color = AlphaChampagneGold, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                        Text(
                            text = "Key exams: ${countryMeta.standardizedExams.joinToString(", ")}\nOfficial portals: ${countryMeta.officialPortals.joinToString(", ")}\nNote: Alpha AI never fabricates live exam schedules or results.",
                            color = AlphaGray,
                            fontSize = 11.sp,
                            lineHeight = 16.sp
                        )
                    }
                }
            }
            item {
                Button(
                    onClick = {
                        studentViewModel.updateStudentProfile(
                            country = country,
                            regionOrState = regionOrState,
                            curriculum = curriculum,
                            educationLevel = educationLevel,
                            gradeClass = gradeClass,
                            boardOrInstitution = board,
                            subjects = selectedSubjects.toList(),
                            preferredLanguage = preferredLanguage,
                            learningLevel = learningLevel,
                            learningPreferences = learningPreferences
                        )
                        Toast.makeText(context, "Global student profile saved", Toast.LENGTH_SHORT).show()
                        onBack()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AlphaGold, contentColor = AlphaDeepBlack),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("save_student_profile_button")
                ) {
                    Text("Save Global Profile", fontWeight = FontWeight.Bold)
                }
            }
            item {
                OutlinedButton(
                    onClick = { showDeleteConfirm = true },
                    border = BorderStroke(1.dp, AlphaError.copy(alpha = 0.7f)),
                    modifier = Modifier.fillMaxWidth().height(48.dp)
                ) {
                    Text("Delete All Student Data", color = AlphaError, fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    if (showCountryDialog) {
        SearchableOptionPickerDialog(
            title = "Select Country",
            options = GlobalEducationCatalog.COUNTRY_NAMES,
            selectedValue = country,
            allowCustomInput = true,
            customHint = "Or type any country worldwide...",
            onSelect = { chosenCountry ->
                country = chosenCountry
                val meta = GlobalEducationCatalog.findCountryProfile(chosenCountry)
                regionOrState = meta.regionsOrStates.firstOrNull() ?: "General"
                curriculum = meta.curricula.firstOrNull() ?: "National / Regional Curriculum"
                board = meta.boardsOrAuthorities.firstOrNull() ?: "Ministry of Education"
                educationLevel = meta.educationLevels.firstOrNull() ?: "Secondary"
                gradeClass = meta.gradeYears.firstOrNull() ?: "Grade 10"
            },
            onDismiss = { showCountryDialog = false }
        )
    }
    if (showRegionDialog) {
        SearchableOptionPickerDialog(
            title = "Select ${countryMeta.regionDivisionLabel}",
            options = countryMeta.regionsOrStates,
            selectedValue = regionOrState,
            allowCustomInput = true,
            customHint = "Or enter your state / province / city...",
            onSelect = { regionOrState = it },
            onDismiss = { showRegionDialog = false }
        )
    }
    if (showCurriculumDialog) {
        SearchableOptionPickerDialog(
            title = "Select Curriculum",
            options = (countryMeta.curricula + GlobalEducationCatalog.CURRICULUM_NAMES).distinct(),
            selectedValue = curriculum,
            allowCustomInput = true,
            customHint = "Or enter custom curriculum name...",
            onSelect = { curriculum = it },
            onDismiss = { showCurriculumDialog = false }
        )
    }
    if (showBoardDialog) {
        SearchableOptionPickerDialog(
            title = "Board or Examination Authority",
            options = countryMeta.boardsOrAuthorities,
            selectedValue = board,
            allowCustomInput = true,
            customHint = "Or enter your school/university/board...",
            onSelect = { board = it },
            onDismiss = { showBoardDialog = false }
        )
    }
    if (showLevelDialog) {
        SearchableOptionPickerDialog(
            title = "Education Level",
            options = countryMeta.educationLevels,
            selectedValue = educationLevel,
            allowCustomInput = true,
            customHint = "Or enter your academic level...",
            onSelect = { educationLevel = it },
            onDismiss = { showLevelDialog = false }
        )
    }
    if (showClassDialog) {
        SearchableOptionPickerDialog(
            title = "Class / Grade / Year",
            options = countryMeta.gradeYears,
            selectedValue = gradeClass,
            allowCustomInput = true,
            customHint = "Or enter exact grade / semester...",
            onSelect = { gradeClass = it },
            onDismiss = { showClassDialog = false }
        )
    }
    if (showLearningLevelDialog) {
        SearchableOptionPickerDialog(
            title = "Learning Level",
            options = GlobalEducationCatalog.LEARNING_LEVELS,
            selectedValue = learningLevel,
            allowCustomInput = false,
            onSelect = { learningLevel = it },
            onDismiss = { showLearningLevelDialog = false }
        )
    }
    if (showLangDialog) {
        SearchableOptionPickerDialog(
            title = "Explanation Language",
            options = PakistanEducationCatalog.EXPLANATION_LANGUAGES,
            selectedValue = preferredLanguage,
            allowCustomInput = false,
            onSelect = { preferredLanguage = it },
            onDismiss = { showLangDialog = false }
        )
    }
    if (showCustomSubjectDialog) {
        var customSubj by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCustomSubjectDialog = false },
            title = { Text("Add Custom Subject", color = AlphaSoftWhite, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = customSubj,
                    onValueChange = { customSubj = it },
                    label = { Text("Subject name (e.g., Further Maths, Mandarin)", color = AlphaGray) },
                    singleLine = true,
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
                        val trimmed = customSubj.trim()
                        if (trimmed.isNotBlank()) selectedSubjects = selectedSubjects + trimmed
                        showCustomSubjectDialog = false
                    }
                ) { Text("Add", color = AlphaGold, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showCustomSubjectDialog = false }) { Text("Cancel", color = AlphaGray) }
            },
            containerColor = AlphaCharcoal
        )
    }
    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Delete Student Data?", color = AlphaSoftWhite, fontWeight = FontWeight.Bold) },
            text = { Text("This deletes your student profile, notes, flashcards, quiz history, study schedule, and uploaded books/files.", color = AlphaGray) },
            confirmButton = {
                TextButton(
                    onClick = {
                        studentViewModel.deleteAllStudentData()
                        showDeleteConfirm = false
                        onBack()
                    }
                ) { Text("Delete All", color = AlphaError, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("Cancel", color = AlphaSoftWhite) }
            },
            containerColor = AlphaCharcoal
        )
    }
}

@Composable
private fun ProfileSelectCard(
    title: String,
    value: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = AlphaCharcoal,
        border = BorderStroke(1.dp, AlphaHairline)
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.Public, contentDescription = null, tint = AlphaGold.copy(alpha = 0.7f), modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, color = AlphaGray, fontSize = 11.sp)
                Text(value, color = AlphaSoftWhite, fontWeight = FontWeight.Medium, fontSize = 14.sp)
            }
            Icon(Icons.Default.ChevronRight, contentDescription = null, tint = AlphaGold)
        }
    }
}

@Composable
private fun SearchableOptionPickerDialog(
    title: String,
    options: List<String>,
    selectedValue: String,
    allowCustomInput: Boolean,
    customHint: String = "",
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var filter by remember { mutableStateOf("") }
    val filtered = remember(options, filter) {
        if (filter.isBlank()) options else options.filter { it.contains(filter, ignoreCase = true) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, color = AlphaSoftWhite, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = filter,
                    onValueChange = { filter = it },
                    placeholder = { Text(if (allowCustomInput) customHint else "Search...", color = AlphaGray, fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = AlphaGold,
                        unfocusedBorderColor = AlphaHairline,
                        focusedTextColor = AlphaSoftWhite,
                        unfocusedTextColor = AlphaSoftWhite
                    )
                )
                if (allowCustomInput && filter.isNotBlank() && filtered.none { it.equals(filter.trim(), ignoreCase = true) }) {
                    TextButton(
                        onClick = {
                            onSelect(filter.trim())
                            onDismiss()
                        }
                    ) {
                        Text("Use custom: \"${filter.trim()}\"", color = AlphaGold, fontWeight = FontWeight.Bold)
                    }
                }
                LazyColumn(modifier = Modifier.heightIn(max = 300.dp)) {
                    items(filtered) { item ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSelect(item)
                                    onDismiss()
                                },
                            color = if (item == selectedValue) AlphaCharcoalElevated else Color.Transparent
                        ) {
                            Text(
                                text = item,
                                color = if (item == selectedValue) AlphaGold else AlphaSoftWhite,
                                modifier = Modifier.padding(12.dp),
                                fontSize = 14.sp
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close", color = AlphaGold) }
        },
        containerColor = AlphaCharcoal
    )
}
