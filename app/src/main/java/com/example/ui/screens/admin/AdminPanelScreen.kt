package com.example.ui.screens.admin

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.model.AdminKnowledgeRecord
import com.example.model.AdminMediaRecord
import com.example.model.CreatorKnowledgeCategories
import com.example.model.VisibilityLevel
import com.example.ui.theme.*
import com.example.viewmodel.AdminViewModel
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class AdminDashboardTab(val label: String) {
    OVERVIEW("Overview"),
    KNOWLEDGE("Knowledge"),
    MEDIA("Media"),
    HEALTH("Health")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AdminPanelScreen(
    viewModel: AdminViewModel,
    isUserSignedIn: Boolean = false,
    currentUserId: String? = null,
    userEmail: String = "",
    onOpenProfile: () -> Unit = {},
    onBack: () -> Unit
) {
    BackHandler { onBack() }

    LaunchedEffect(isUserSignedIn, currentUserId) {
        viewModel.refreshRoleAndAccountState(isUserSignedIn, currentUserId)
    }

    var showOwnerRecoveryDialog by remember { mutableStateOf(false) }

    LaunchedEffect(viewModel.isAdminAuthenticated) {
        if (viewModel.isAdminAuthenticated) {
            showOwnerRecoveryDialog = false
        }
        while (viewModel.isAdminAuthenticated) {
            delay(30_000L)
            viewModel.checkSessionTimeout()
        }
    }

    var pinOrPasswordInput by remember { mutableStateOf("") }
    var setupNewPassword by remember { mutableStateOf("") }
    var setupConfirmPassword by remember { mutableStateOf("") }
    var selectedTab by remember { mutableStateOf(AdminDashboardTab.OVERVIEW) }

    var showChangePasswordDialog by remember { mutableStateOf(false) }
    var showKnowledgeDialog by remember { mutableStateOf(false) }
    var editingKnowledge by remember { mutableStateOf<AdminKnowledgeRecord?>(null) }
    var pendingDeleteKnowledge by remember { mutableStateOf<AdminKnowledgeRecord?>(null) }

    var showMediaDialog by remember { mutableStateOf(false) }
    var editingMedia by remember { mutableStateOf<AdminMediaRecord?>(null) }
    var pendingDeleteMedia by remember { mutableStateOf<AdminMediaRecord?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "Admin Panel",
                            fontWeight = FontWeight.Bold,
                            color = AlphaTextPrimary,
                            fontSize = 18.sp
                        )
                        if (viewModel.isAdminAuthenticated) {
                            Text(
                                text = "Session active (${viewModel.remainingSessionMinutes()}m left)",
                                color = AlphaGold,
                                fontSize = 11.sp
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = AlphaTextPrimary
                        )
                    }
                },
                actions = {
                    if (viewModel.isAdminAuthenticated) {
                        IconButton(
                            onClick = { viewModel.refreshDashboardData() },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh Cloud Data", tint = AlphaTextPrimary)
                        }
                        IconButton(
                            onClick = { viewModel.logout() },
                            modifier = Modifier.minimumInteractiveComponentSize().testTag("admin_logout_icon")
                        ) {
                            Icon(Icons.Default.Logout, contentDescription = "Secure Logout", tint = AlphaGold)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = AlphaSurface)
            )
        },
        containerColor = AlphaBlack
    ) { innerPadding ->
        when {
            viewModel.isCheckingRole -> {
                Box(
                    modifier = Modifier.fillMaxSize().padding(innerPadding),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = AlphaGold)
                }
            }

            !viewModel.isAuthorizedForAdminPanel(isUserSignedIn, currentUserId) -> {
                Box(
                    modifier = Modifier.fillMaxSize().padding(innerPadding).padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        modifier = Modifier.fillMaxWidth().widthIn(max = 520.dp),
                        shape = RoundedCornerShape(18.dp),
                        color = AlphaSurface,
                        border = BorderStroke(1.dp, AlphaHairline)
                    ) {
                        Column(
                            modifier = Modifier.padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = "Restricted Access",
                                tint = AlphaError,
                                modifier = Modifier.size(48.dp)
                            )
                            Text(
                                text = "Administrator Access Restricted",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = AlphaTextPrimary
                            )
                            Text(
                                text = if (!isUserSignedIn) {
                                    "Sign in with the verified administrator Google account to access Creator Knowledge & Security Controls."
                                } else {
                                    "Signed-in account (${userEmail.ifBlank { "Unknown" }}) does not hold a server-verified administrator role."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = AlphaTextSecondary
                            )
                            Button(
                                onClick = onOpenProfile,
                                colors = ButtonDefaults.buttonColors(containerColor = AlphaGold),
                                modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize()
                            ) {
                                Text("Account & Sign-In", color = AlphaDeepBlack, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            viewModel.mustCreateStrongPassword -> {
                Box(
                    modifier = Modifier.fillMaxSize().padding(innerPadding).padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        modifier = Modifier.fillMaxWidth().widthIn(max = 520.dp),
                        shape = RoundedCornerShape(18.dp),
                        color = AlphaSurface,
                        border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.5f))
                    ) {
                        Column(
                            modifier = Modifier.padding(24.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Security, contentDescription = null, tint = AlphaGold, modifier = Modifier.size(28.dp))
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = "Create Strong Admin Password",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = AlphaTextPrimary
                                )
                            }
                            Text(
                                text = "Your temporary initial setup PIN is one-time only. Replace it now with a strong password (10+ characters with uppercase, lowercase, number, and symbol).",
                                style = MaterialTheme.typography.bodySmall,
                                color = AlphaTextSecondary
                            )
                            OutlinedTextField(
                                value = setupNewPassword,
                                onValueChange = { setupNewPassword = it; viewModel.clearMessages() },
                                label = { Text("Strong Password", color = AlphaTextSecondary) },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth().testTag("setup_strong_pw"),
                                colors = adminTextFieldColors()
                            )
                            OutlinedTextField(
                                value = setupConfirmPassword,
                                onValueChange = { setupConfirmPassword = it; viewModel.clearMessages() },
                                label = { Text("Confirm Password", color = AlphaTextSecondary) },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth().testTag("setup_confirm_pw"),
                                colors = adminTextFieldColors()
                            )
                            viewModel.authError?.let { err ->
                                Text(text = err, color = AlphaError, fontSize = 12.sp)
                            }
                            Button(
                                enabled = !viewModel.isBusy,
                                onClick = {
                                    viewModel.completeInitialStrongPasswordSetup(setupNewPassword, setupConfirmPassword)
                                },
                                modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize().testTag("complete_setup_btn"),
                                colors = ButtonDefaults.buttonColors(containerColor = AlphaGold)
                            ) {
                                Text("Save Strong Password & Unlock", color = AlphaDeepBlack, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            !viewModel.isAdminAuthenticated -> {
                Box(
                    modifier = Modifier.fillMaxSize().padding(innerPadding).padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        modifier = Modifier.fillMaxWidth().widthIn(max = 520.dp),
                        shape = RoundedCornerShape(18.dp),
                        color = AlphaSurface,
                        border = BorderStroke(1.dp, AlphaHairline)
                    ) {
                        Column(
                            modifier = Modifier.padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.AdminPanelSettings,
                                contentDescription = "Admin Verification",
                                tint = AlphaGold,
                                modifier = Modifier.size(48.dp)
                            )
                            Text(
                                text = "Administrator Verification",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = AlphaTextPrimary
                            )
                            Text(
                                text = if (viewModel.isInitialSetupPending) {
                                    "First-time setup required. Enter your temporary setup PIN to configure a permanent strong password."
                                } else {
                                    "Enter your administrator password to unlock Creator Knowledge and Firebase Storage management."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = AlphaTextSecondary
                            )
                            OutlinedTextField(
                                value = pinOrPasswordInput,
                                onValueChange = { pinOrPasswordInput = it; viewModel.clearMessages() },
                                label = {
                                    Text(
                                        text = if (viewModel.isInitialSetupPending) "Temporary Setup PIN" else "Administrator Password",
                                        color = AlphaTextSecondary
                                    )
                                },
                                singleLine = true,
                                visualTransformation = PasswordVisualTransformation(),
                                isError = viewModel.authError != null,
                                modifier = Modifier.fillMaxWidth().testTag("admin_auth_input"),
                                colors = adminTextFieldColors()
                            )
                            viewModel.authError?.let { err ->
                                Text(text = err, color = AlphaError, fontSize = 12.sp)
                            }
                            Button(
                                enabled = !viewModel.isBusy && pinOrPasswordInput.isNotBlank(),
                                onClick = {
                                    val candidate = pinOrPasswordInput
                                    pinOrPasswordInput = ""
                                    viewModel.authenticate(candidate)
                                },
                                modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize().testTag("admin_auth_submit"),
                                colors = ButtonDefaults.buttonColors(containerColor = AlphaGold)
                            ) {
                                Text("Verify & Continue", color = AlphaDeepBlack, fontWeight = FontWeight.Bold)
                            }
                            if (!viewModel.isInitialSetupPending) {
                                TextButton(
                                    onClick = {
                                        viewModel.clearMessages()
                                        showOwnerRecoveryDialog = true
                                    },
                                    modifier = Modifier.minimumInteractiveComponentSize().testTag("open_owner_recovery_btn")
                                ) {
                                    Text(
                                        text = "Forgot Admin Password? Recover via Verified Owner Account",
                                        color = AlphaGold,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }

            else -> {
                Column(
                    modifier = Modifier.fillMaxSize().padding(innerPadding)
                ) {
                    if (viewModel.isBusy) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = AlphaGold,
                            trackColor = AlphaHairline
                        )
                    }

                    TabRow(
                        selectedTabIndex = selectedTab.ordinal,
                        containerColor = AlphaSurface,
                        contentColor = AlphaGold
                    ) {
                        AdminDashboardTab.entries.forEach { tab ->
                            Tab(
                                selected = selectedTab == tab,
                                onClick = { selectedTab = tab },
                                text = {
                                    Text(
                                        text = tab.label,
                                        fontWeight = if (selectedTab == tab) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selectedTab == tab) AlphaGold else AlphaTextSecondary
                                    )
                                },
                                modifier = Modifier.testTag("admin_tab_${tab.name.lowercase()}")
                            )
                        }
                    }

                    viewModel.statusMessage?.let { msg ->
                        Surface(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                            shape = RoundedCornerShape(10.dp),
                            color = AlphaGold.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.4f))
                        ) {
                            Text(
                                text = msg,
                                color = AlphaChampagneGold,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }

                    viewModel.authError?.let { err ->
                        Surface(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                            shape = RoundedCornerShape(10.dp),
                            color = AlphaError.copy(alpha = 0.15f),
                            border = BorderStroke(1.dp, AlphaError.copy(alpha = 0.5f))
                        ) {
                            Text(
                                text = err,
                                color = AlphaSoftWhite,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }

                    when (selectedTab) {
                        AdminDashboardTab.OVERVIEW -> OverviewTabContent(
                            viewModel = viewModel,
                            onChangePasswordClick = { showChangePasswordDialog = true },
                            onAddKnowledgeClick = {
                                editingKnowledge = null
                                showKnowledgeDialog = true
                            },
                            onUploadMediaClick = {
                                editingMedia = null
                                showMediaDialog = true
                            }
                        )

                        AdminDashboardTab.KNOWLEDGE -> KnowledgeTabContent(
                            viewModel = viewModel,
                            onAddClick = {
                                editingKnowledge = null
                                showKnowledgeDialog = true
                            },
                            onEditClick = { rec ->
                                editingKnowledge = rec
                                showKnowledgeDialog = true
                            },
                            onDeleteClick = { rec -> pendingDeleteKnowledge = rec }
                        )

                        AdminDashboardTab.MEDIA -> MediaTabContent(
                            viewModel = viewModel,
                            onUploadClick = {
                                editingMedia = null
                                showMediaDialog = true
                            },
                            onEditClick = { media ->
                                editingMedia = media
                                showMediaDialog = true
                            },
                            onDeleteClick = { media -> pendingDeleteMedia = media }
                        )

                        AdminDashboardTab.HEALTH -> SystemHealthTabContent(
                            viewModel = viewModel,
                            currentUserId = currentUserId
                        )
                    }
                }
            }
        }
    }

    if (showChangePasswordDialog) {
        ChangeAdminPasswordDialog(
            errorText = viewModel.authError,
            isBusy = viewModel.isBusy,
            onDismiss = { showChangePasswordDialog = false; viewModel.clearMessages() },
            onSubmit = { currentPw, newPw, confirmPw ->
                viewModel.changePassword(currentPw, newPw, confirmPw)
                if (viewModel.authError == null && newPw == confirmPw) {
                    showChangePasswordDialog = false
                }
            }
        )
    }

    if (showOwnerRecoveryDialog && viewModel.isAuthorizedForAdminPanel(isUserSignedIn, currentUserId)) {
        OwnerPasswordRecoveryDialog(
            defaultOwnerEmail = userEmail,
            errorText = viewModel.authError,
            isBusy = viewModel.isBusy,
            onDismiss = { showOwnerRecoveryDialog = false; viewModel.clearMessages() },
            onSubmit = { confirmedEmail, newPw, confirmPw ->
                viewModel.recoverAdminPasswordWithVerifiedOwner(confirmedEmail, newPw, confirmPw)
            }
        )
    }

    if (showKnowledgeDialog) {
        KnowledgeEditorDialog(
            initialRecord = editingKnowledge,
            availableMedia = viewModel.mediaRecords,
            isBusy = viewModel.isBusy,
            onExtractDocument = { uri -> viewModel.extractDocumentForKnowledge(uri) },
            onDismiss = { showKnowledgeDialog = false },
            onSave = { record ->
                viewModel.saveKnowledgeRecord(record)
                showKnowledgeDialog = false
            }
        )
    }

    if (showMediaDialog) {
        MediaEditorDialog(
            initialMedia = editingMedia,
            availableKnowledge = viewModel.knowledgeRecords,
            isBusy = viewModel.isBusy,
            onDismiss = { showMediaDialog = false },
            onUploadUri = { uri, title, caption, category, visibility, linkedIds ->
                viewModel.uploadMediaFromUri(uri, title, caption, category, visibility, linkedIds)
                showMediaDialog = false
            },
            onSaveMetadata = { media ->
                viewModel.saveMediaMetadata(media)
                showMediaDialog = false
            }
        )
    }

    pendingDeleteKnowledge?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeleteKnowledge = null },
            title = { Text("Delete Knowledge Record?", color = AlphaTextPrimary, fontWeight = FontWeight.Bold) },
            text = { Text("Permanently remove \"${target.title}\" from Firestore?", color = AlphaTextSecondary) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteKnowledgeRecord(target.id)
                    pendingDeleteKnowledge = null
                }) {
                    Text("Delete", color = AlphaError, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteKnowledge = null }) {
                    Text("Cancel", color = AlphaTextPrimary)
                }
            },
            containerColor = AlphaSurface
        )
    }

    pendingDeleteMedia?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeleteMedia = null },
            title = { Text("Remove Media Item?", color = AlphaTextPrimary, fontWeight = FontWeight.Bold) },
            text = { Text("Delete \"${target.title}\" from Firebase Storage and Firestore?", color = AlphaTextSecondary) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteMediaRecord(target)
                    pendingDeleteMedia = null
                }) {
                    Text("Remove", color = AlphaError, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteMedia = null }) {
                    Text("Cancel", color = AlphaTextPrimary)
                }
            },
            containerColor = AlphaSurface
        )
    }
}

@Composable
private fun OverviewTabContent(
    viewModel: AdminViewModel,
    onChangePasswordClick: () -> Unit,
    onAddKnowledgeClick: () -> Unit,
    onUploadMediaClick: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = AlphaSurface,
                border = BorderStroke(1.dp, AlphaHairline)
            ) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = AlphaGold)
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text("System & Creator Security", fontWeight = FontWeight.Bold, color = AlphaTextPrimary)
                            Text(viewModel.stats.securityStatus, fontSize = 12.sp, color = AlphaGold)
                        }
                    }
                    HorizontalDivider(color = AlphaHairline)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        StatCard("Users", "${viewModel.stats.totalUsers}")
                        StatCard("Public", "${viewModel.stats.totalPublicKnowledge}")
                        StatCard("Private", "${viewModel.stats.totalPrivateKnowledge + viewModel.stats.totalAdminOnlyKnowledge}")
                        StatCard("Media", "${viewModel.stats.totalMedia}")
                    }
                }
            }
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onAddKnowledgeClick,
                    modifier = Modifier.weight(1f).minimumInteractiveComponentSize(),
                    colors = ButtonDefaults.buttonColors(containerColor = AlphaGold)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, tint = AlphaDeepBlack, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Add Knowledge", color = AlphaDeepBlack, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
                Button(
                    onClick = onUploadMediaClick,
                    modifier = Modifier.weight(1f).minimumInteractiveComponentSize(),
                    colors = ButtonDefaults.buttonColors(containerColor = AlphaSurfaceVariant)
                ) {
                    Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, tint = AlphaGold, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Upload Media", color = AlphaTextPrimary, fontSize = 12.sp)
                }
            }
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = onChangePasswordClick,
                    border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.6f)),
                    modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("open_change_pw_btn")
                ) {
                    Icon(Icons.Default.Key, contentDescription = null, tint = AlphaGold, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Change Password", color = AlphaTextPrimary, fontSize = 12.sp)
                }
                OutlinedButton(
                    onClick = { viewModel.logout() },
                    border = BorderStroke(1.dp, AlphaError.copy(alpha = 0.6f)),
                    modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("secure_logout_btn")
                ) {
                    Icon(Icons.Default.Logout, contentDescription = null, tint = AlphaError, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Secure Logout", color = AlphaError, fontSize = 12.sp)
                }
            }
        }

        item {
            Text(
                text = "REGISTERED CLOUD USERS (${viewModel.usersList.size})",
                style = MaterialTheme.typography.labelMedium,
                color = AlphaGold,
                fontWeight = FontWeight.Bold
            )
        }

        if (viewModel.usersList.isEmpty()) {
            item {
                Text("No registered user profiles loaded yet.", color = AlphaTextSecondary, fontSize = 13.sp)
            }
        } else {
            items(viewModel.usersList, key = { it.userId }) { user ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = AlphaSurface,
                    border = BorderStroke(1.dp, AlphaHairline)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Person, contentDescription = null, tint = AlphaGold)
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(user.displayName, color = AlphaTextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text(user.email, color = AlphaTextSecondary, fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        item {
            Text(
                text = "RECENT ADMIN AUDIT LOG",
                style = MaterialTheme.typography.labelMedium,
                color = AlphaGold,
                fontWeight = FontWeight.Bold
            )
        }

        if (viewModel.activityLog.isEmpty()) {
            item {
                Text("No admin audit events recorded yet.", color = AlphaTextSecondary, fontSize = 13.sp)
            }
        } else {
            items(viewModel.activityLog, key = { it.id }) { entry ->
                val timeLabel = remember(entry.timestampMs) {
                    SimpleDateFormat("MMM dd, hh:mm a", Locale.ENGLISH).format(Date(entry.timestampMs))
                }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = AlphaSurfaceVariant
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(entry.action, color = AlphaGold, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            Text(timeLabel, color = AlphaTextSecondary, fontSize = 11.sp)
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(entry.details, color = AlphaTextPrimary, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun KnowledgeTabContent(
    viewModel: AdminViewModel,
    onAddClick: () -> Unit,
    onEditClick: (AdminKnowledgeRecord) -> Unit,
    onDeleteClick: (AdminKnowledgeRecord) -> Unit
) {
    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = viewModel.searchQuery,
                onValueChange = { viewModel.updateSearchQuery(it) },
                placeholder = { Text("Search knowledge, tags, dates...", color = AlphaTextSecondary) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = AlphaGold) },
                singleLine = true,
                modifier = Modifier.weight(1f).testTag("admin_knowledge_search"),
                colors = adminTextFieldColors()
            )
            IconButton(
                onClick = onAddClick,
                modifier = Modifier.minimumInteractiveComponentSize().testTag("add_knowledge_btn")
            ) {
                Icon(Icons.Default.AddCircle, contentDescription = "Add Knowledge", tint = AlphaGold, modifier = Modifier.size(30.dp))
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val allCats = listOf("All") + CreatorKnowledgeCategories.ALL
            allCats.forEach { cat ->
                FilterChip(
                    selected = viewModel.selectedCategoryFilter == cat,
                    onClick = { viewModel.updateCategoryFilter(cat) },
                    label = { Text(cat, fontSize = 11.sp) }
                )
            }
        }

        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(
                selected = viewModel.selectedVisibilityFilter == null,
                onClick = { viewModel.updateVisibilityFilter(null) },
                label = { Text("All Visibility", fontSize = 11.sp) }
            )
            VisibilityLevel.entries.forEach { level ->
                FilterChip(
                    selected = viewModel.selectedVisibilityFilter == level,
                    onClick = { viewModel.updateVisibilityFilter(level) },
                    label = { Text(level.name, fontSize = 11.sp) }
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        val records = viewModel.filteredKnowledgeRecords
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (records.isEmpty()) {
                item {
                    Text(
                        text = "No creator knowledge records match the current filter.",
                        color = AlphaTextSecondary,
                        modifier = Modifier.padding(top = 16.dp)
                    )
                }
            } else {
                items(records, key = { it.id }) { record ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = AlphaSurface,
                        border = BorderStroke(1.dp, AlphaHairline)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = record.title,
                                    color = AlphaTextPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                VisibilityBadge(record.visibility)
                            }
                            Text(
                                text = record.content,
                                color = AlphaTextSecondary,
                                fontSize = 13.sp,
                                maxLines = 4,
                                overflow = TextOverflow.Ellipsis
                            )
                            val metaLine = buildString {
                                append(record.category)
                                if (record.eventDate.isNotBlank()) append(" • ").append(record.eventDate)
                                if (record.tags.isNotEmpty()) append(" • #").append(record.tags.joinToString(" #"))
                            }
                            Text(text = metaLine, color = AlphaGold, fontSize = 11.sp)
                            if (!record.documentName.isNullOrBlank()) {
                                Text(
                                    text = "Attachment: ${record.documentName}",
                                    color = AlphaChampagneGold,
                                    fontSize = 11.sp
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                TextButton(onClick = { onEditClick(record) }, modifier = Modifier.minimumInteractiveComponentSize()) {
                                    Text("Edit", color = AlphaGold)
                                }
                                TextButton(onClick = { onDeleteClick(record) }, modifier = Modifier.minimumInteractiveComponentSize()) {
                                    Text("Delete", color = AlphaError)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaTabContent(
    viewModel: AdminViewModel,
    onUploadClick: () -> Unit,
    onEditClick: (AdminMediaRecord) -> Unit,
    onDeleteClick: (AdminMediaRecord) -> Unit
) {
    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Media & Photo Library",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = AlphaTextPrimary
            )
            Button(
                onClick = onUploadClick,
                colors = ButtonDefaults.buttonColors(containerColor = AlphaGold),
                modifier = Modifier.minimumInteractiveComponentSize().testTag("upload_media_btn")
            ) {
                Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, tint = AlphaDeepBlack, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Upload", color = AlphaDeepBlack, fontWeight = FontWeight.Bold)
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        val mediaList = viewModel.filteredMediaRecords
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (mediaList.isEmpty()) {
                item {
                    Text(
                        text = "No uploaded creator media items yet.",
                        color = AlphaTextSecondary,
                        modifier = Modifier.padding(top = 16.dp)
                    )
                }
            } else {
                items(mediaList, key = { it.id }) { media ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = AlphaSurface,
                        border = BorderStroke(1.dp, AlphaHairline)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            AsyncImage(
                                model = media.url,
                                contentDescription = media.title,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(160.dp)
                                    .clip(RoundedCornerShape(10.dp)),
                                contentScale = ContentScale.Crop
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = media.title,
                                    color = AlphaTextPrimary,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                VisibilityBadge(media.visibility)
                            }
                            if (media.caption.isNotBlank()) {
                                Text(text = media.caption, color = AlphaTextSecondary, fontSize = 13.sp)
                            }
                            Text(
                                text = "Category: ${media.category}" +
                                    if (media.storagePath.isNotBlank()) " • Cloud Storage" else " • External HTTPS",
                                color = AlphaGold,
                                fontSize = 11.sp
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                TextButton(onClick = { onEditClick(media) }, modifier = Modifier.minimumInteractiveComponentSize()) {
                                    Text("Edit", color = AlphaGold)
                                }
                                TextButton(onClick = { onDeleteClick(media) }, modifier = Modifier.minimumInteractiveComponentSize()) {
                                    Text("Delete", color = AlphaError)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VisibilityBadge(visibility: VisibilityLevel) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = when (visibility) {
            VisibilityLevel.PUBLIC -> AlphaGold.copy(alpha = 0.2f)
            VisibilityLevel.PRIVATE -> AlphaSurfaceVariant
            VisibilityLevel.ADMIN_ONLY -> AlphaError.copy(alpha = 0.22f)
        }
    ) {
        Text(
            text = visibility.name,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelSmall,
            color = when (visibility) {
                VisibilityLevel.PUBLIC -> AlphaGold
                VisibilityLevel.PRIVATE -> AlphaChampagneGold
                VisibilityLevel.ADMIN_ONLY -> AlphaError
            },
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
fun StatCard(title: String, value: String) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = AlphaSurfaceVariant,
        modifier = Modifier.width(72.dp).height(64.dp)
    ) {
        Box(
            modifier = Modifier.fillMaxSize().padding(4.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(text = value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = AlphaGold)
                Text(text = title, style = MaterialTheme.typography.labelSmall, color = AlphaTextSecondary, maxLines = 1)
            }
        }
    }
}
