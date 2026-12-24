package com.example.ui.navigation

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.ui.components.AppDrawer
import com.example.ui.screens.auth.AuthScreen
import com.example.ui.screens.camera.CameraCaptureScreen
import com.example.ui.screens.camera.QrScannerScreen
import com.example.ui.screens.chat.ChatScreen
import com.example.ui.screens.creator.CreatorInfoScreen
import com.example.ui.screens.files.ImagesFilesScreen
import com.example.ui.screens.history.ChatHistoryScreen
import com.example.ui.screens.history.SearchScreen
import com.example.ui.screens.memory.MemoryScreen
import com.example.ui.screens.profile.ProfileScreen
import com.example.ui.screens.settings.SettingsScreen
import com.example.ui.screens.student.*
import com.example.ui.screens.trash.TrashScreen
import com.example.ui.screens.voice.LiveVoiceScreen
import com.example.data.network.SecureCodeSandboxService
import com.example.viewmodel.AdminViewModel
import com.example.viewmodel.AuthViewModel
import com.example.viewmodel.ChatViewModel
import com.example.viewmodel.SettingsViewModel
import com.example.viewmodel.StudentViewModel
import com.example.ui.screens.admin.AdminPanelScreen
import com.example.util.SystemHealthCommandParser
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlphaNavHost(
    chatViewModel: ChatViewModel,
    authViewModel: AuthViewModel,
    settingsViewModel: SettingsViewModel,
    studentViewModel: StudentViewModel = viewModel(),
    navController: NavHostController = rememberNavController()
) {
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current

    val conversations by chatViewModel.conversations.collectAsStateWithLifecycle()
    val currentConversationId by chatViewModel.currentConversationId.collectAsStateWithLifecycle()
    val messages by chatViewModel.messages.collectAsStateWithLifecycle()
    val chatUiState by chatViewModel.chatUiState.collectAsStateWithLifecycle()
    val pendingAttachment by chatViewModel.pendingAttachment.collectAsStateWithLifecycle()
    val attachments by chatViewModel.attachments.collectAsStateWithLifecycle()
    val workspaceFiles by chatViewModel.workspaceFiles.collectAsStateWithLifecycle()
    val pendingTaskConfirmation by chatViewModel.pendingTaskConfirmation.collectAsStateWithLifecycle()
    val taskQueue by chatViewModel.taskQueue.collectAsStateWithLifecycle()
    val taskHistory by chatViewModel.taskHistory.collectAsStateWithLifecycle()
    val memorySyncState by chatViewModel.memorySyncState.collectAsStateWithLifecycle()
    val cloudBackupState by chatViewModel.cloudBackupState.collectAsStateWithLifecycle()
    val userProfile by authViewModel.userProfile.collectAsStateWithLifecycle()
    val authUiState by authViewModel.authUiState.collectAsStateWithLifecycle()
    val settings by settingsViewModel.settings.collectAsStateWithLifecycle()
    val preferredName by chatViewModel.preferredName.collectAsStateWithLifecycle()
    val searchQuery by chatViewModel.searchQuery.collectAsStateWithLifecycle()
    val searchResults by chatViewModel.searchResults.collectAsStateWithLifecycle()
    val matchingMemoriesForSearch by chatViewModel.matchingMemoriesForSearch.collectAsStateWithLifecycle()
    val matchingNotesForSearch by chatViewModel.matchingNotesForSearch.collectAsStateWithLifecycle()
    val isNetworkOnline by chatViewModel.isNetworkOnline.collectAsStateWithLifecycle()
    val workerQuotaSnapshot by chatViewModel.workerQuotaSnapshot.collectAsStateWithLifecycle()

    val studentViewModelLocal = studentViewModel
    val adminViewModel: AdminViewModel = viewModel()

    LaunchedEffect(userProfile.id, userProfile.isAuthenticated) {
        chatViewModel.setUserId(userProfile.id)
        studentViewModelLocal.setUserId(userProfile.id)
        adminViewModel.refreshRoleAndAccountState(userProfile.isAuthenticated, userProfile.id)
        if (userProfile.isAuthenticated) {
            chatViewModel.refreshPublicCreatorData()
        }
    }

    LaunchedEffect(Unit) {
        authViewModel.attemptSilentSignIn(context)
    }

    val startDestination = Screen.Chat.route

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            AppDrawer(
                userProfile = userProfile,
                conversations = conversations,
                currentConversationId = currentConversationId,
                onSelectConversation = { convId ->
                    chatViewModel.selectConversation(convId)
                    navController.navigate(Screen.Chat.route) {
                        popUpTo(Screen.Chat.route) { inclusive = true }
                    }
                },
                onNewChat = {
                    coroutineScope.launch {
                        chatViewModel.startNewConversation()
                        navController.navigate(Screen.Chat.route) {
                            popUpTo(Screen.Chat.route) { inclusive = true }
                        }
                    }
                },
                onOpenSearch = { navController.navigate(Screen.Search.route) },
                onOpenHistory = { navController.navigate(Screen.History.route) },
                onOpenImagesAndFiles = { navController.navigate(Screen.ImagesAndFiles.route) },
                onOpenSettings = { navController.navigate(Screen.Settings.route) },
                onOpenProfile = { navController.navigate(Screen.Profile.route) },
                onOpenStudentMode = { navController.navigate(Screen.StudentDashboard.route) },
                onOpenQrScanner = { navController.navigate(Screen.QrScanner.route) },
                onLogout = { authViewModel.signOut(context) },
                onCloseDrawer = { coroutineScope.launch { drawerState.close() } }
            )
        }
    ) {
        NavHost(
            navController = navController,
            startDestination = startDestination,
            modifier = Modifier.fillMaxSize()
        ) {
            composable(Screen.Auth.route) {
                AuthScreen(
                    authUiState = authUiState,
                    onSignInWithGoogle = {
                        authViewModel.signInWithGoogle(context) {
                            navController.navigate(Screen.Chat.route) {
                                popUpTo(Screen.Auth.route) { inclusive = true }
                            }
                        }
                    },
                    onContinueAsGuest = {
                        navController.navigate(Screen.Chat.route) {
                            popUpTo(Screen.Auth.route) { inclusive = true }
                        }
                    }
                )
            }
            composable(Screen.Chat.route) {
                ChatScreen(
                    messages = messages,
                    currentConversationId = currentConversationId,
                    settings = settings,
                    chatUiState = chatUiState,
                    pendingAttachment = pendingAttachment,
                    pendingTaskConfirmation = pendingTaskConfirmation,
                    taskQueue = taskQueue,
                    taskHistory = taskHistory,
                    statusBannerEvent = chatViewModel.statusBannerEvent,
                    openVoiceConversationEvent = chatViewModel.openVoiceConversationEvent,
                    openQrScannerEvent = chatViewModel.openQrScannerEvent,
                    onAttachUri = { uri -> chatViewModel.attachUri(uri) },
                    onClearAttachment = { chatViewModel.clearPendingAttachment() },
                    onOpenDrawer = { coroutineScope.launch { drawerState.open() } },
                    onSendMessage = { text ->
                        val healthCmd = SystemHealthCommandParser.parse(text)
                        if (healthCmd != null) {
                            when {
                                adminViewModel.canRunSystemHealthCheckNow(userProfile.isAuthenticated, userProfile.id) -> {
                                    coroutineScope.launch {
                                        val res = adminViewModel.runSystemHealthCheckSuspend(
                                            rawCommand = text,
                                            currentUserId = userProfile.id
                                        )
                                        val reply = res.fold(
                                            onSuccess = { it.markdownSummary },
                                            onFailure = { err ->
                                                "System Self-Inspection could not complete: ${err.localizedMessage ?: "Unauthorized or unexpected error."}"
                                            }
                                        )
                                        chatViewModel.recordAdminHealthReply(text, reply)
                                    }
                                }
                                adminViewModel.isAuthorizedForAdminPanel(userProfile.isAuthenticated, userProfile.id) -> {
                                    chatViewModel.recordAdminHealthReply(
                                        text,
                                        "Administrator role verified, but your Admin Panel session is currently locked. Open **Settings → Admin Panel**, unlock with your administrator password, and run **${healthCmd.label}** again."
                                    )
                                }
                                else -> {
                                    chatViewModel.recordAdminHealthReply(
                                        text,
                                        "System Self-Inspection & Health Check diagnostics are restricted to the verified Administrator account."
                                    )
                                }
                            }
                        } else {
                            chatViewModel.sendMessage(text, settings.memoryEnabled, settings)
                        }
                    },
                    onStopGeneration = { chatViewModel.stopGeneration() },
                    onRegenerateResponse = { chatViewModel.regenerateLastResponse(settings.memoryEnabled, settings) },
                    onRunCode = if (SecureCodeSandboxService.isAvailable()) {
                        { lang, code -> chatViewModel.runCodeInSandbox(lang, code) }
                    } else null,
                    onCheckSyntax = { lang, code -> chatViewModel.checkCodeSyntax(lang, code) },
                    onSaveCodeFile = { lang, code -> chatViewModel.saveCodeSnippetToWorkspace(lang, code) },
                    onLaunchEmailDraft = { draft -> chatViewModel.launchDraftedEmail(draft) },
                    onShareLocalArtifact = { path, mime -> chatViewModel.shareLocalArtifact(path, mime) },
                    onApproveTask = { id -> chatViewModel.approvePendingTask(id) },
                    onRejectTask = { id -> chatViewModel.rejectPendingTask(id) },
                    onCancelTask = { id -> chatViewModel.cancelTask(id) },
                    onClearTaskHistory = { chatViewModel.clearTaskHistory() },
                    onOpenCamera = { navController.navigate(Screen.CameraCapture.route) },
                    onOpenQrScanner = { navController.navigate(Screen.QrScanner.route) },
                    onOpenCreatorInfo = { navController.navigate(Screen.CreatorInfo.route) },
                    onOpenSettings = { navController.navigate(Screen.Settings.route) },
                    onOpenLiveVoice = { navController.navigate(Screen.Voice.route) },
                    onNewChat = {
                        coroutineScope.launch {
                            chatViewModel.startNewConversation()
                        }
                    }
                )
            }
            composable(Screen.CameraCapture.route) {
                CameraCaptureScreen(
                    onPhotoCaptured = { uri ->
                        chatViewModel.attachUri(uri)
                        navController.popBackStack()
                    },
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Screen.QrScanner.route) {
                QrScannerScreen(
                    onUseScannedInChat = { scannedText ->
                        navController.popBackStack()
                        chatViewModel.sendMessage("Explain this scanned QR/barcode content: $scannedText", settings.memoryEnabled, settings)
                    },
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Screen.Search.route) {
                SearchScreen(
                    searchQuery = searchQuery,
                    searchResults = searchResults,
                    onSearchQueryChanged = { chatViewModel.setSearchQuery(it) },
                    onSelectConversation = { convId ->
                        chatViewModel.selectConversation(convId)
                    },
                    onBack = { navController.popBackStack() },
                    matchingMemories = matchingMemoriesForSearch,
                    matchingNotes = matchingNotesForSearch,
                    onOpenMemories = { navController.navigate(Screen.Memory.route) },
                    onOpenNotes = { navController.navigate(Screen.StudentNotes.route) }
                )
            }
            composable(Screen.History.route) {
                ChatHistoryScreen(
                    conversations = conversations,
                    onSelectConversation = { convId ->
                        chatViewModel.selectConversation(convId)
                    },
                    onRenameConversation = { convId, newTitle ->
                        chatViewModel.renameConversation(convId, newTitle)
                    },
                    onDeleteConversation = { convId ->
                        chatViewModel.deleteConversation(convId)
                    },
                    onOpenTrash = {
                        navController.navigate(Screen.Trash.route)
                    },
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Screen.ImagesAndFiles.route) {
                ImagesFilesScreen(
                    attachments = attachments,
                    onOpenConversation = { convId ->
                        chatViewModel.selectConversation(convId)
                        navController.navigate(Screen.Chat.route) {
                            popUpTo(Screen.Chat.route) { inclusive = true }
                        }
                    },
                    onDeleteAttachment = { attachmentId ->
                        chatViewModel.deleteAttachment(attachmentId)
                    },
                    onBack = { navController.popBackStack() },
                    workspaceFiles = workspaceFiles,
                    onShareLocalArtifact = { path, mime -> chatViewModel.shareLocalArtifact(path, mime) },
                    onDeleteWorkspaceFile = { fileId -> chatViewModel.deleteWorkspaceFile(fileId) },
                    onOrganizeFiles = { chatViewModel.requestFileOrganizationAutomation() }
                )
            }
            composable(Screen.Settings.route) {
                val isAuthorizedOwner = adminViewModel.isAuthorizedForAdminPanel(
                    userProfile.isAuthenticated,
                    userProfile.id
                )
                LaunchedEffect(userProfile.isAuthenticated, userProfile.id) {
                    if (userProfile.isAuthenticated && !isAuthorizedOwner && !adminViewModel.isCheckingRole) {
                        adminViewModel.refreshRoleAndAccountState(userProfile.isAuthenticated, userProfile.id)
                    }
                }
                val showOwnerDiagnostic = adminViewModel.shouldShowOwnerDiagnostic(
                    isUserSignedIn = userProfile.isAuthenticated,
                    userEmail = userProfile.email
                )
                SettingsScreen(
                    settings = settings,
                    preferredName = preferredName,
                    onUpdateLanguage = { lang, code -> settingsViewModel.updatePreferredLanguage(lang, code) },
                    onToggleAutoDetectLanguage = { settingsViewModel.toggleAutoDetectLanguage(it) },
                    onUpdateSecondaryTranslationLanguage = { settingsViewModel.updateSecondaryTranslationLanguage(it) },
                    onToggleAlwaysShowTranslation = { settingsViewModel.toggleAlwaysShowTranslation(it) },
                    onToggleDataSaving = { settingsViewModel.toggleDataSaving(it) },
                    onToggleNotifications = { settingsViewModel.toggleNotifications(it) },
                    onToggleMemoryEnabled = { settingsViewModel.toggleMemoryEnabled(it) },
                    onOpenLiveVoice = { navController.navigate(Screen.Voice.route) },
                    onOpenProfile = { navController.navigate(Screen.Profile.route) },
                    onOpenMemory = { navController.navigate(Screen.Memory.route) },
                    onOpenTrash = { navController.navigate(Screen.Trash.route) },
                    onOpenCreatorInfo = { navController.navigate(Screen.CreatorInfo.route) },
                    showAdminPanelEntry = isAuthorizedOwner,
                    isCheckingAdminRole = showOwnerDiagnostic && adminViewModel.isCheckingRole,
                    adminVerificationDiagnostic = if (showOwnerDiagnostic && !adminViewModel.isCheckingRole) {
                        adminViewModel.ownerDiagnosticMessage
                    } else null,
                    onRetryAdminVerification = {
                        coroutineScope.launch {
                            adminViewModel.refreshRoleAndAccountState(
                                userProfile.isAuthenticated,
                                userProfile.id
                            )
                        }
                    },
                    onOpenAdminPanel = {
                        if (adminViewModel.isAuthorizedForAdminPanel(userProfile.isAuthenticated, userProfile.id)) {
                            navController.navigate(Screen.AdminPanel.route)
                        }
                    },
                    onDeleteAllUserData = { chatViewModel.requestDeleteAllUserData() },
                    onUpdatePreferredPersonality = { personalityId ->
                        settingsViewModel.updatePreferredPersonality(personalityId)
                    },
                    onTogglePollinationsImageGeneration = { enabled ->
                        settingsViewModel.togglePollinationsImageGeneration(enabled)
                    },
                    isNetworkOnline = isNetworkOnline,
                    workerConfigured = com.example.data.network.RealTimeSearchService.currentWorkerConfig().isConfigured,
                    isUserSignedIn = userProfile.isAuthenticated,
                    workerQuotaSnapshot = workerQuotaSnapshot,
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Screen.AdminPanel.route) {
                val isAuthorized = adminViewModel.isAuthorizedForAdminPanel(
                    isUserSignedIn = userProfile.isAuthenticated,
                    currentUserId = userProfile.id
                )
                LaunchedEffect(userProfile.isAuthenticated, userProfile.id, adminViewModel.isCheckingRole, isAuthorized) {
                    if (!userProfile.isAuthenticated || (!adminViewModel.isCheckingRole && !isAuthorized)) {
                        navController.navigate(Screen.Chat.route) {
                            popUpTo(Screen.AdminPanel.route) { inclusive = true }
                            launchSingleTop = true
                        }
                    }
                }
                if (isAuthorized || adminViewModel.isCheckingRole) {
                    AdminPanelScreen(
                        viewModel = adminViewModel,
                        isUserSignedIn = userProfile.isAuthenticated,
                        currentUserId = userProfile.id,
                        userEmail = userProfile.email,
                        onOpenProfile = { navController.navigate(Screen.Profile.route) },
                        onBack = { navController.popBackStack() }
                    )
                }
            }
            composable(Screen.Profile.route) {
                ProfileScreen(
                    userProfile = userProfile,
                    authUiState = authUiState,
                    memorySyncState = memorySyncState,
                    cloudBackupState = cloudBackupState,
                    onSignIn = {
                        authViewModel.signInWithGoogle(context)
                    },
                    onSyncMemories = {
                        chatViewModel.syncMemoriesNow()
                    },
                    onBackupNotesAndChats = {
                        chatViewModel.backupNotesAndChatsNow()
                    },
                    onLogout = {
                        authViewModel.signOut(context)
                    },
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Screen.Voice.route) {
                LiveVoiceScreen(
                    chatViewModel = chatViewModel,
                    settings = settings,
                    onEndCall = { navController.popBackStack() }
                )
            }
            composable(Screen.Memory.route) {
                MemoryScreen(
                    chatViewModel = chatViewModel,
                    onOpenTrash = { navController.navigate(Screen.Trash.route) },
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Screen.Trash.route) {
                TrashScreen(
                    chatViewModel = chatViewModel,
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Screen.CreatorInfo.route) {
                CreatorInfoScreen(
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Screen.StudentDashboard.route) {
                StudentDashboardScreen(
                    studentViewModel = studentViewModel,
                    onOpenTutor = { mode ->
                        studentViewModel.selectTutorMode(mode)
                        navController.navigate(Screen.StudentTutor.route)
                    },
                    onOpenBookTutor = { navController.navigate(Screen.StudentBookTutor.route) },
                    onOpenSubjects = { navController.navigate(Screen.StudentSubjects.route) },
                    onOpenNotes = { navController.navigate(Screen.StudentNotes.route) },
                    onOpenFlashcards = { navController.navigate(Screen.StudentFlashcards.route) },
                    onOpenPlanner = { navController.navigate(Screen.StudentPlanner.route) },
                    onOpenQuiz = { navController.navigate(Screen.StudentQuiz.route) },
                    onOpenFiles = { navController.navigate(Screen.StudentFiles.route) },
                    onOpenProfile = { navController.navigate(Screen.StudentProfile.route) },
                    onOpenTranslationChat = {
                        navController.navigate(Screen.Chat.route) {
                            popUpTo(Screen.Chat.route) { inclusive = true }
                        }
                    },
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Screen.StudentBookTutor.route) {
                BookTutorScreen(
                    studentViewModel = studentViewModel,
                    dataSaving = settings.dataSaving,
                    onOpenQuiz = { navController.navigate(Screen.StudentQuiz.route) },
                    onOpenFlashcards = { navController.navigate(Screen.StudentFlashcards.route) },
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Screen.StudentTutor.route) {
                StudentTutorScreen(
                    studentViewModel = studentViewModel,
                    dataSaving = settings.dataSaving,
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Screen.StudentSubjects.route) {
                StudentSubjectsScreen(
                    studentViewModel = studentViewModel,
                    onStudyTopic = { subject, topic, mode ->
                        studentViewModel.selectTutorMode(
                            mode = mode,
                            subject = subject,
                            starterPrompt = "Teach me \"$topic\" in $subject step by step with simple real-life examples.",
                            dataSaving = settings.dataSaving
                        )
                        navController.navigate(Screen.StudentTutor.route)
                    },
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Screen.StudentNotes.route) {
                StudentNotesScreen(
                    studentViewModel = studentViewModel,
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Screen.StudentFlashcards.route) {
                StudentFlashcardsScreen(
                    studentViewModel = studentViewModel,
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Screen.StudentQuiz.route) {
                StudentQuizScreen(
                    studentViewModel = studentViewModel,
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Screen.StudentPlanner.route) {
                StudentPlannerScreen(
                    studentViewModel = studentViewModel,
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Screen.StudentFiles.route) {
                StudentFilesScreen(
                    studentViewModel = studentViewModel,
                    onOpenBookTutor = { navController.navigate(Screen.StudentBookTutor.route) },
                    onBack = { navController.popBackStack() }
                )
            }
            composable(Screen.StudentProfile.route) {
                StudentProfileScreen(
                    studentViewModel = studentViewModel,
                    onBack = { navController.popBackStack() }
                )
            }
        }
    }
}
