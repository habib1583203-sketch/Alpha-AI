package com.example.ui.screens.chat

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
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
import com.example.model.PendingAttachment
import com.example.ui.theme.*
import com.example.util.AttachmentHelper
import com.example.util.NetworkMonitor
import com.example.util.TtsHelper
import com.example.util.VoiceHelper
import com.example.viewmodel.ChatUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    messages: List<MessageEntity>,
    currentConversationId: String?,
    settings: AppSettings,
    chatUiState: ChatUiState = ChatUiState.Idle,
    pendingAttachment: PendingAttachment? = null,
    onAttachUri: (Uri) -> Unit = {},
    onClearAttachment: () -> Unit = {},
    onOpenDrawer: () -> Unit,
    onSendMessage: (String) -> Unit,
    onRegenerateResponse: () -> Unit = {},
    onOpenCreatorInfo: () -> Unit = {},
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

    val networkMonitor = remember { NetworkMonitor(context) }
    val isConnected by networkMonitor.isConnected.collectAsState(initial = true)

    var isListening by remember { mutableStateOf(false) }
    var voiceStatusHint by remember { mutableStateOf<String?>(null) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showAttachmentSheet by remember { mutableStateOf(false) }
    var showHelpDialog by remember { mutableStateOf(false) }
    var showAboutDialog by remember { mutableStateOf(false) }
    var showFeedbackDialog by remember { mutableStateOf(false) }

    LaunchedEffect(ttsStatusMessage) {
        val msg = ttsStatusMessage
        if (!msg.isNullOrBlank()) {
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            ttsHelper.clearStatusMessage()
        }
    }

    fun startVoiceRecognition() {
        val localeTag = VoiceHelper.resolveSpeechLocaleTag(settings)
        isListening = true
        voiceStatusHint = if (localeTag == null) "Listening (Auto-Detect)..." else "Listening (${settings.preferredLanguage})..."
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

    val imagePickerLauncher = rememberLauncherForActivityResult(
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
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = AlphaDeepBlack,
                        scrolledContainerColor = AlphaDeepBlack
                    )
                )

                AnimatedVisibility(visible = !isConnected) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = AlphaError
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.WifiOff,
                                contentDescription = null,
                                tint = AlphaSoftWhite,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Offline. Connect to the internet for AI responses.",
                                color = AlphaSoftWhite,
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
            // Main chat / empty state viewport
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                if (messages.isEmpty() && chatUiState is ChatUiState.Idle) {
                    // Clean, minimal, spacious Black + Gold homepage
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

            // Live Voice / Speaking Status Indicator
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

            // Responsive Rounded Bottom Message Composer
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
                        // Pending Attachment Pill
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
                                            imageVector = Icons.Default.Description,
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
                            // Plus (+) Attachment button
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

                            // Clean Text Field inside rounded composer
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

                            // Microphone button (requests permission on first use)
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

                            // Gold Send button
                            Box(
                                modifier = Modifier
                                    .padding(end = 4.dp)
                                    .minimumInteractiveComponentSize()
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (canSend) AlphaGold else AlphaGold.copy(alpha = 0.28f)
                                    )
                                    .clickable(enabled = canSend) {
                                        ttsHelper.stop()
                                        val outgoing = textInput
                                        textInput = ""
                                        onSendMessage(outgoing)
                                    }
                                    .testTag("send_button"),
                                contentAlignment = Alignment.Center
                            ) {
                                if (isBusy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        color = AlphaDeepBlack,
                                        strokeWidth = 2.dp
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
            onPickFile = {
                filePickerLauncher.launch(arrayOf("*/*"))
            },
            onStartLiveVoice = onOpenLiveVoice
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
