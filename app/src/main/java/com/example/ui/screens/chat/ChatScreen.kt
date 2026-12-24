package com.example.ui.screens.chat

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import com.example.data.local.MessageEntity
import com.example.model.AppSettings
import com.example.model.EmailDraftPayload
import com.example.model.PendingAttachment
import com.example.ui.components.TaskCenterBottomSheet
import com.example.ui.components.TaskConfirmationSheet
import com.example.ui.theme.*
import com.example.util.AttachmentHelper
import com.example.util.NetworkMonitor
import com.example.util.ScreenCaptureCoordinator
import com.example.util.ScreenCaptureEvent
import com.example.util.ScreenCaptureService
import com.example.util.TtsHelper
import com.example.util.VoiceHelper
import com.example.viewmodel.AutonomousTask
import com.example.viewmodel.ChatUiState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    messages: List<MessageEntity>,
    currentConversationId: String?,
    settings: AppSettings,
    chatUiState: ChatUiState = ChatUiState.Idle,
    pendingAttachment: PendingAttachment? = null,
    pendingTaskConfirmation: AutonomousTask? = null,
    taskQueue: List<AutonomousTask> = emptyList(),
    taskHistory: List<AutonomousTask> = emptyList(),
    statusBannerEvent: Flow<String> = emptyFlow(),
    openVoiceConversationEvent: Flow<String?> = emptyFlow(),
    openQrScannerEvent: Flow<Unit> = emptyFlow(),
    onAttachUri: (Uri) -> Unit = {},
    onClearAttachment: () -> Unit = {},
    onOpenDrawer: () -> Unit,
    onSendMessage: (String) -> Unit,
    onStopGeneration: () -> Unit = {},
    onRegenerateResponse: () -> Unit = {},
    onRunCode: ((String, String) -> Unit)? = null,
    onCheckSyntax: ((String, String) -> Unit)? = null,
    onSaveCodeFile: ((String, String) -> Unit)? = null,
    onLaunchEmailDraft: ((EmailDraftPayload) -> Unit)? = null,
    onShareLocalArtifact: ((String, String) -> Unit)? = null,
    onApproveTask: (String) -> Unit = {},
    onRejectTask: (String) -> Unit = {},
    onCancelTask: (String) -> Unit = {},
    onClearTaskHistory: () -> Unit = {},
    onOpenCamera: () -> Unit = {},
    onOpenQrScanner: () -> Unit = {},
    onOpenCreatorInfo: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenLiveVoice: () -> Unit,
    onNewChat: () -> Unit
) {
    var textInput by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val context = LocalContext.current
    val voiceHelper = remember { VoiceHelper(context) }
    val ttsHelper = remember { TtsHelper(context) }
    val currentSpeakingId by ttsHelper.currentSpeakingId.collectAsState()
    val speakingLanguageLabel by ttsHelper.speakingLanguageLabel.collectAsState()
    val ttsStatusMessage by ttsHelper.ttsStatusMessage.collectAsState()
    val screenCaptureEvent by ScreenCaptureCoordinator.event.collectAsState()

    val networkMonitor = remember { NetworkMonitor(context) }
    val isConnected by networkMonitor.isConnected.collectAsState(initial = true)

    var isListening by remember { mutableStateOf(false) }
    var voiceStatusHint by remember { mutableStateOf<String?>(null) }
    var suggestedVoiceLanguage by remember { mutableStateOf<String?>(null) }
    var showVoiceLaunchBanner by remember { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showAttachmentSheet by remember { mutableStateOf(false) }
    var showTaskCenterSheet by remember { mutableStateOf(false) }
    var showHelpDialog by remember { mutableStateOf(false) }
    var showAboutDialog by remember { mutableStateOf(false) }
    var showFeedbackDialog by remember { mutableStateOf(false) }

    LaunchedEffect(statusBannerEvent) {
        statusBannerEvent.collect { bannerMsg ->
            if (bannerMsg.isNotBlank()) {
                Toast.makeText(context, bannerMsg, Toast.LENGTH_LONG).show()
            }
        }
    }

    LaunchedEffect(openVoiceConversationEvent) {
        openVoiceConversationEvent.collect { langHint ->
            suggestedVoiceLanguage = langHint
            showVoiceLaunchBanner = true
        }
    }

    LaunchedEffect(openQrScannerEvent) {
        openQrScannerEvent.collect {
            onOpenQrScanner()
        }
    }

    LaunchedEffect(ttsStatusMessage) {
        val msg = ttsStatusMessage
        if (!msg.isNullOrBlank()) {
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            ttsHelper.clearStatusMessage()
        }
    }

    LaunchedEffect(screenCaptureEvent) {
        when (val evt = screenCaptureEvent) {
            is ScreenCaptureEvent.Captured -> {
                onAttachUri(evt.uri)
                ScreenCaptureCoordinator.clear()
                Toast.makeText(context, "Screen captured & attached", Toast.LENGTH_SHORT).show()
            }
            is ScreenCaptureEvent.Error -> {
                Toast.makeText(context, evt.message, Toast.LENGTH_LONG).show()
                ScreenCaptureCoordinator.clear()
            }
            else -> Unit
        }
    }

    fun startVoiceRecognition() {
        val latestDetectedHint = messages.lastOrNull {
            !it.detectedLanguage.isNullOrBlank() && it.detectedLanguage != "Offline Local Mode"
        }?.detectedLanguage
        val localeTag = VoiceHelper.resolveSpeechLocaleTag(settings, latestDetectedHint)
        isListening = true
        voiceStatusHint = if (localeTag == null) {
            "Listening (Auto-Detect)..."
        } else {
            val label = latestDetectedHint?.takeIf { settings.autoDetectLanguage } ?: settings.preferredLanguage
            "Listening ($label)..."
        }
        voiceHelper.startListening(
            languageCode = localeTag ?: "auto",
            autoDetect = settings.autoDetectLanguage,
            onReady = {
                voiceStatusHint = if (localeTag == null) "Speak now (Auto-Detect)..." else "Speak now (${settings.preferredLanguage})..."
            },
            onPartialResult = { partial ->
                textInput = partial
            },
            onResult = { recognizedText ->
                textInput = recognizedText
                isListening = false
                voiceStatusHint = null
            },
            onError = { error ->
                isListening = false
                voiceStatusHint = null
                Toast.makeText(context, error, Toast.LENGTH_SHORT).show()
            }
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            startVoiceRecognition()
        } else {
            Toast.makeText(context, "Microphone permission is required for voice input", Toast.LENGTH_SHORT).show()
        }
    }

    val screenProjectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            val intent = ScreenCaptureService.createStartIntent(context, result.resultCode, data)
            ContextCompat.startForegroundService(context, intent)
        } else {
            Toast.makeText(context, "Screen share cancelled", Toast.LENGTH_SHORT).show()
        }
    }

    fun launchScreenCaptureFlow() {
        val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (mgr == null) {
            Toast.makeText(context, "Screen capture service unavailable on this device.", Toast.LENGTH_SHORT).show()
            return
        }
        screenProjectionLauncher.launch(mgr.createScreenCaptureIntent())
    }

    val notificationPermissionForScreenLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        launchScreenCaptureFlow()
    }

    fun startScreenShareWithConsent() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionForScreenLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            launchScreenCaptureFlow()
        }
    }

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            onAttachUri(uri)
        }
    }

    val videoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            onAttachUri(uri)
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onAttachUri(uri)
        }
    }

    val imeBottomPx = WindowInsets.ime.getBottom(LocalDensity.current)
    val streamingLength = (chatUiState as? ChatUiState.Streaming)?.partialText?.length ?: 0

    LaunchedEffect(messages.size, chatUiState, streamingLength, imeBottomPx) {
        val hasExtraItem = chatUiState is ChatUiState.Loading ||
            chatUiState is ChatUiState.Streaming ||
            chatUiState is ChatUiState.Error
        val lastIndex = if (hasExtraItem) messages.size else messages.size - 1
        if (lastIndex >= 0) {
            if (streamingLength > 0) {
                listState.scrollToItem(lastIndex)
            } else {
                listState.animateScrollToItem(lastIndex)
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            voiceHelper.destroy()
            ttsHelper.destroy()
        }
    }

    Scaffold(
        topBar = {
            Column(modifier = Modifier.background(AlphaDeepBlack)) {
                TopAppBar(
                    navigationIcon = {
                        IconButton(
                            onClick = onOpenDrawer,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("menu_button")
                        ) {
                            TwoLineMenuIcon(tint = AlphaSoftWhite)
                        }
                    },
                    title = {
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                AlphaBrandMark(sizeDp = 20, accentColor = AlphaGold)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Alpha AI",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 16.sp,
                                    letterSpacing = 0.4.sp,
                                    color = AlphaSoftWhite,
                                    maxLines = 1
                                )
                            }
                        }
                    },
                    actions = {
                        if (taskQueue.isNotEmpty()) {
                            IconButton(
                                onClick = { showTaskCenterSheet = true },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("active_tasks_button")
                            ) {
                                BadgedBox(
                                    badge = {
                                        Badge(containerColor = AlphaGold, contentColor = AlphaDeepBlack) {
                                            Text("${taskQueue.size}")
                                        }
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.PlaylistPlay,
                                        contentDescription = "Active Autonomous Tasks",
                                        tint = AlphaGold
                                    )
                                }
                            }
                        }
                        Box {
                            IconButton(
                                onClick = { showOverflowMenu = true },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("more_menu_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.MoreHoriz,
                                    contentDescription = "More Options",
                                    tint = AlphaSoftWhite
                                )
                            }

                            DropdownMenu(
                                expanded = showOverflowMenu,
                                onDismissRequest = { showOverflowMenu = false },
                                containerColor = AlphaCharcoal
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Task Queue & History", color = AlphaSoftWhite) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.PlaylistPlay,
                                            contentDescription = null,
                                            tint = AlphaGold
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        showTaskCenterSheet = true
                                    },
                                    modifier = Modifier.testTag("menu_task_center")
                                )
                                DropdownMenuItem(
                                    text = { Text("Help", color = AlphaSoftWhite) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.HelpOutline,
                                            contentDescription = null,
                                            tint = AlphaGold
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        showHelpDialog = true
                                    },
                                    modifier = Modifier.testTag("menu_help")
                                )
                                DropdownMenuItem(
                                    text = { Text("About Alpha AI", color = AlphaSoftWhite) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.Info,
                                            contentDescription = null,
                                            tint = AlphaGold
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        showAboutDialog = true
                                    },
                                    modifier = Modifier.testTag("menu_about")
                                )
                                DropdownMenuItem(
                                    text = { Text("Feedback", color = AlphaSoftWhite) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.Feedback,
                                            contentDescription = null,
                                            tint = AlphaGold
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        showFeedbackDialog = true
                                    },
                                    modifier = Modifier.testTag("menu_feedback")
                                )
                                DropdownMenuItem(
                                    text = { Text("Settings", color = AlphaSoftWhite) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.Settings,
                                            contentDescription = null,
                                            tint = AlphaGold
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        onOpenSettings()
                                    },
                                    modifier = Modifier.testTag("menu_settings")
                                )
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = AlphaDeepBlack,
                        scrolledContainerColor = AlphaDeepBlack
                    )
                )

                AnimatedVisibility(visible = showVoiceLaunchBanner) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                showVoiceLaunchBanner = false
                                onOpenLiveVoice()
                            }
                            .testTag("voice_handoff_banner"),
                        color = AlphaGold.copy(alpha = 0.14f)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.RecordVoiceOver,
                                    contentDescription = null,
                                    tint = AlphaGold,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if (!suggestedVoiceLanguage.isNullOrBlank()) {
                                        "Tap to start Live Voice in $suggestedVoiceLanguage"
                                    } else {
                                        "Tap to start Live Voice conversation"
                                    },
                                    color = AlphaChampagneGold,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            IconButton(
                                onClick = { showVoiceLaunchBanner = false },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Dismiss voice banner",
                                    tint = AlphaGray,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }

                AnimatedVisibility(visible = !isConnected) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("offline_mode_banner"),
                        color = AlphaCharcoalElevated
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.WifiOff,
                                contentDescription = null,
                                tint = AlphaGold,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Offline Local Mode — Answering from saved memories, chats & study notes.",
                                color = AlphaChampagneGold,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }
        },
        containerColor = AlphaDeepBlack,
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets.exclude(WindowInsets.navigationBars)
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(AlphaDeepBlack)
                .padding(innerPadding)
                .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                if (messages.isEmpty() && chatUiState is ChatUiState.Idle) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 28.dp, vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = "How can I help you today?",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Medium,
                            color = AlphaSoftWhite,
                            textAlign = TextAlign.Center,
                            fontSize = 24.sp,
                            lineHeight = 32.sp,
                            modifier = Modifier.testTag("welcome_message")
                        )
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 720.dp)
                            .padding(horizontal = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        contentPadding = PaddingValues(top = 12.dp, bottom = 12.dp)
                    ) {
                        items(messages, key = { it.id }) { message ->
                            MessageItem(
                                message = message,
                                settings = settings,
                                ttsHelper = ttsHelper,
                                currentSpeakingId = currentSpeakingId,
                                onRunCode = onRunCode,
                                onCheckSyntax = onCheckSyntax,
                                onSaveCodeFile = onSaveCodeFile,
                                onLaunchEmailDraft = onLaunchEmailDraft,
                                onShareLocalArtifact = onShareLocalArtifact,
                                onPrefillEditPrompt = { prefix ->
                                    textInput = prefix
                                },
                                onRegenerate = onRegenerateResponse
                            )
                        }

                        if (chatUiState is ChatUiState.Loading) {
                            item {
                                ThinkingBubble()
                            }
                        } else if (chatUiState is ChatUiState.Streaming) {
                            item {
                                StreamingBubble(text = chatUiState.partialText)
                            }
                        } else if (chatUiState is ChatUiState.Error) {
                            item {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(14.dp),
                                    color = AlphaError.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, AlphaError.copy(alpha = 0.7f))
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.ErrorOutline,
                                            contentDescription = null,
                                            tint = AlphaError
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Text(
                                            text = chatUiState.message,
                                            color = AlphaSoftWhite,
                                            fontSize = 13.sp,
                                            modifier = Modifier.weight(1f)
                                        )
                                        TextButton(onClick = onRegenerateResponse) {
                                            Text(
                                                text = "Retry",
                                                color = AlphaGold,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 13.sp
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(visible = isListening || currentSpeakingId != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(AlphaDeepBlack)
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = AlphaCharcoalElevated,
                        border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.45f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = if (isListening) Icons.Default.Mic else Icons.Default.GraphicEq,
                                contentDescription = null,
                                tint = AlphaGold,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = when {
                                    isListening -> voiceStatusHint ?: "Listening..."
                                    !speakingLanguageLabel.isNullOrBlank() -> "Speaking ($speakingLanguageLabel)..."
                                    else -> "Speaking..."
                                },
                                color = AlphaChampagneGold,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                            if (currentSpeakingId != null && !isListening) {
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = "Stop",
                                    color = AlphaGold,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.clickable { ttsHelper.stop() }
                                )
                            }
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(AlphaDeepBlack)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                val isBusy = chatUiState is ChatUiState.Loading || chatUiState is ChatUiState.Streaming
                val canSend = (textInput.isNotBlank() || pendingAttachment != null) && !isBusy

                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 720.dp),
                    shape = RoundedCornerShape(28.dp),
                    color = AlphaCharcoal,
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (textInput.isNotBlank() || pendingAttachment != null || isListening) {
                            AlphaGold.copy(alpha = 0.45f)
                        } else {
                            AlphaHairline
                        }
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 6.dp)
                    ) {
                        if (pendingAttachment != null) {
                            Surface(
                                modifier = Modifier
                                    .padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 6.dp),
                                shape = RoundedCornerShape(14.dp),
                                color = AlphaCharcoalElevated,
                                border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.35f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (pendingAttachment.isImage) {
                                        AsyncImage(
                                            model = Uri.parse(pendingAttachment.uriString),
                                            contentDescription = pendingAttachment.fileName,
                                            modifier = Modifier
                                                .size(32.dp)
                                                .clip(RoundedCornerShape(6.dp)),
                                            contentScale = ContentScale.Crop
                                        )
                                    } else {
                                        Icon(
                                            imageVector = if (pendingAttachment.isVideo) Icons.Default.Videocam else Icons.Default.Description,
                                            contentDescription = null,
                                            tint = AlphaGold,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Column(modifier = Modifier.weight(1f, fill = false)) {
                                        Text(
                                            text = pendingAttachment.fileName,
                                            color = AlphaSoftWhite,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = AttachmentHelper.formatFileSize(pendingAttachment.sizeBytes),
                                            color = AlphaGray,
                                            fontSize = 10.sp
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Remove attachment",
                                        tint = AlphaGray,
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .size(18.dp)
                                            .clickable { onClearAttachment() }
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = { showAttachmentSheet = true },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("attachment_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Add,
                                    contentDescription = "Attach image or file",
                                    tint = AlphaSoftWhite,
                                    modifier = Modifier.size(22.dp)
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = 4.dp, vertical = 8.dp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                if (textInput.isEmpty()) {
                                    Text(
                                        text = if (isListening) "Listening..." else "Message Alpha AI...",
                                        color = if (isListening) AlphaChampagneGold else AlphaGray,
                                        fontSize = 15.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                BasicTextField(
                                    value = textInput,
                                    onValueChange = { textInput = it },
                                    textStyle = TextStyle(
                                        color = AlphaSoftWhite,
                                        fontSize = 15.sp,
                                        lineHeight = 20.sp
                                    ),
                                    cursorBrush = SolidColor(AlphaGold),
                                    maxLines = 5,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("chat_input")
                                )
                            }

                            IconButton(
                                onClick = {
                                    if (isListening) {
                                        voiceHelper.stopListening()
                                        isListening = false
                                        voiceStatusHint = null
                                    } else {
                                        val granted = ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.RECORD_AUDIO
                                        ) == PackageManager.PERMISSION_GRANTED
                                        if (granted) {
                                            startVoiceRecognition()
                                        } else {
                                            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        }
                                    }
                                },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("voice_input_button")
                            ) {
                                Icon(
                                    imageVector = if (isListening) Icons.Default.Mic else Icons.Default.MicNone,
                                    contentDescription = "Voice Input",
                                    tint = if (isListening) AlphaChampagneGold else AlphaGray,
                                    modifier = Modifier.size(22.dp)
                                )
                            }

                            Spacer(modifier = Modifier.width(2.dp))

                            Box(
                                modifier = Modifier
                                    .padding(end = 4.dp)
                                    .minimumInteractiveComponentSize()
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isBusy || canSend) AlphaGold else AlphaGold.copy(alpha = 0.28f)
                                    )
                                    .clickable(enabled = isBusy || canSend) {
                                        ttsHelper.stop()
                                        if (isBusy) {
                                            onStopGeneration()
                                        } else {
                                            val outgoing = textInput
                                            textInput = ""
                                            onSendMessage(outgoing)
                                        }
                                    }
                                    .testTag(if (isBusy) "stop_button" else "send_button"),
                                contentAlignment = Alignment.Center
                            ) {
                                if (isBusy) {
                                    Icon(
                                        imageVector = Icons.Default.Stop,
                                        contentDescription = "Stop Generating",
                                        tint = AlphaDeepBlack,
                                        modifier = Modifier.size(18.dp)
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.Send,
                                        contentDescription = "Send Message",
                                        tint = if (canSend) AlphaDeepBlack else AlphaDeepBlack.copy(alpha = 0.65f),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAttachmentSheet) {
        AttachmentOptionsBottomSheet(
            onDismiss = { showAttachmentSheet = false },
            onPickImage = {
                imagePickerLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
            },
            onPickVideo = {
                videoPickerLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                )
            },
            onPickFile = {
                filePickerLauncher.launch(arrayOf("*/*"))
            },
            onCaptureCamera = onOpenCamera,
            onOpenQrScanner = onOpenQrScanner,
            onShareScreen = { startScreenShareWithConsent() },
            onStartLiveVoice = onOpenLiveVoice
        )
    }

    if (showTaskCenterSheet) {
        TaskCenterBottomSheet(
            taskQueue = taskQueue,
            taskHistory = taskHistory,
            onCancelTask = onCancelTask,
            onClearHistory = onClearTaskHistory,
            onDismiss = { showTaskCenterSheet = false }
        )
    }

    if (pendingTaskConfirmation != null) {
        TaskConfirmationSheet(
            task = pendingTaskConfirmation,
            onApprove = { onApproveTask(pendingTaskConfirmation.id) },
            onCancel = { onRejectTask(pendingTaskConfirmation.id) }
        )
    }

    if (showHelpDialog) {
        HelpDialog(onDismiss = { showHelpDialog = false })
    }

    if (showAboutDialog) {
        AboutAlphaDialog(
            onViewCreatorProfile = onOpenCreatorInfo,
            onDismiss = { showAboutDialog = false }
        )
    }

    if (showFeedbackDialog) {
        FeedbackDialog(onDismiss = { showFeedbackDialog = false })
    }
}
