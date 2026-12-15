package com.example.ui.screens.chat

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.MessageEntity
import com.example.model.AppSettings
import com.example.ui.theme.*
import com.example.util.NetworkMonitor
import com.example.util.VoiceHelper
import com.example.util.TtsHelper
import com.example.viewmodel.ChatUiState
import com.example.ui.components.CreatorPhotoCard
import java.text.SimpleDateFormat
import java.util.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    messages: List<MessageEntity>,
    currentConversationId: String?,
    settings: AppSettings,
    chatUiState: ChatUiState = ChatUiState.Idle,
    onOpenDrawer: () -> Unit,
    onSendMessage: (String) -> Unit,
    onRegenerateResponse: () -> Unit = {},
    onOpenSettings: () -> Unit,
    onOpenLiveVoice: () -> Unit,
    onNewChat: () -> Unit
) {
    var textInput by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val context = LocalContext.current
    val voiceHelper = remember { VoiceHelper(context) }
    val ttsHelper = remember { TtsHelper(context) }
    var autoSpeakEnabled by remember { mutableStateOf(false) }
    var wasProcessingReply by remember { mutableStateOf(false) }
    var lastAutoSpokenMessageId by remember { mutableStateOf<String?>(null) }
    val currentSpeakingId by ttsHelper.currentSpeakingId.collectAsState()

    val networkMonitor = remember { NetworkMonitor(context) }
    val isConnected by networkMonitor.isConnected.collectAsState(initial = true)

    var isListening by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            isListening = true
            voiceHelper.startListening(
                languageCode = settings.speechLanguageCode,
                onReady = {},
                onResult = { recognizedText ->
                    textInput = recognizedText
                    isListening = false
                },
                onError = { error ->
                    isListening = false
                    Toast.makeText(context, error, Toast.LENGTH_SHORT).show()
                }
            )
        } else {
            Toast.makeText(context, "Microphone permission required for Voice-to-Text", Toast.LENGTH_SHORT).show()
        }
    }

    val imeBottomPx = WindowInsets.ime.getBottom(LocalDensity.current)
    val streamingLength = (chatUiState as? ChatUiState.Streaming)?.partialText?.length ?: 0

    LaunchedEffect(chatUiState) {
        if (chatUiState is ChatUiState.Loading || chatUiState is ChatUiState.Streaming) {
            wasProcessingReply = true
        }
    }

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
        if (messages.isNotEmpty()) {
            val lastMsg = messages.last()
            if (autoSpeakEnabled &&
                wasProcessingReply &&
                chatUiState is ChatUiState.Idle &&
                lastMsg.role == "assistant" &&
                lastMsg.id != lastAutoSpokenMessageId
            ) {
                lastAutoSpokenMessageId = lastMsg.id
                wasProcessingReply = false
                ttsHelper.speak(lastMsg.content, id = lastMsg.id, languageCode = settings.speechLanguageCode)
            } else if (chatUiState is ChatUiState.Idle) {
                wasProcessingReply = false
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
            Column {
                TopAppBar(
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(end = 4.dp)
                        ) {
                            Text(
                                text = "Alpha AI",
                                fontWeight = FontWeight.Bold,
                                fontSize = 18.sp,
                                color = AlphaTextPrimary,
                                maxLines = 1
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = AlphaSurfaceVariant
                            ) {
                                Text(
                                    text = "v1.0.0",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AlphaElectricBlueLight,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    fontSize = 10.sp,
                                    maxLines = 1
                                )
                            }
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onOpenDrawer, modifier = Modifier.testTag("menu_button")) {
                            Icon(imageVector = Icons.Default.Menu, contentDescription = "Open Drawer", tint = AlphaTextPrimary)
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = {
                                autoSpeakEnabled = !autoSpeakEnabled
                                if (!autoSpeakEnabled) ttsHelper.stop()
                                val msg = if (autoSpeakEnabled) "Live Voice Speech: ON" else "Live Voice Speech: OFF"
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.testTag("auto_speak_toggle")
                        ) {
                            Icon(
                                imageVector = if (autoSpeakEnabled) Icons.Default.VolumeUp else Icons.Default.VolumeOff,
                                contentDescription = "Live Voice Speech",
                                tint = if (autoSpeakEnabled) AlphaElectricBlueLight else AlphaTextSecondary
                            )
                        }
                        IconButton(onClick = onOpenLiveVoice, modifier = Modifier.testTag("live_voice_button")) {
                            Icon(imageVector = Icons.Default.Mic, contentDescription = "Live Voice Call", tint = AlphaElectricBlue)
                        }
                        IconButton(onClick = onNewChat, modifier = Modifier.testTag("new_chat_button")) {
                            Icon(imageVector = Icons.Default.Add, contentDescription = "New Chat", tint = AlphaTextPrimary)
                        }
                        IconButton(onClick = onOpenSettings, modifier = Modifier.testTag("settings_button")) {
                            Icon(imageVector = Icons.Default.Settings, contentDescription = "Settings", tint = AlphaTextSecondary)
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = AlphaSurface)
                )

                // Offline connection banner
                AnimatedVisibility(visible = !isConnected) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        color = AlphaError
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(imageVector = Icons.Default.WifiOff, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(text = "No internet connection. AI replies require network.", color = Color.White, fontSize = 12.sp)
                        }
                    }
                }
            }
        },
        containerColor = AlphaBlack,
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets.exclude(WindowInsets.navigationBars)
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
        ) {
            // Chat conversation area
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                if (messages.isEmpty() && chatUiState is ChatUiState.Idle) {
                    // Empty state (scrollable so keyboard never overlaps content)
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Box(
                            modifier = Modifier
                              .size(60.dp)
                              .clip(CircleShape)
                              .background(AlphaSurfaceVariant),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = null,
                                tint = AlphaElectricBlue,
                                modifier = Modifier.size(30.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "How can Alpha AI help you today?",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = AlphaTextPrimary,
                            textAlign = TextAlign.Center,
                            fontSize = 20.sp
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Full-Stack AI Assistant • Coding, Research, Multilingual & Live Voice",
                            style = MaterialTheme.typography.bodyMedium,
                            color = AlphaTextSecondary,
                            textAlign = TextAlign.Center,
                            fontSize = 13.sp
                        )
                        Spacer(modifier = Modifier.height(24.dp))

                        // Suggestion Chips
                        val suggestions = listOf(
                            "Haripur ka live time kya hai?",
                            "Yaar thodi gapshup lagao, kya haal hai?",
                            "What is the weather in Islamabad today?",
                            "Start Live Voice conversation"
                        )
                        suggestions.forEach { suggestion ->
                            OutlinedButton(
                                onClick = {
                                    if (suggestion.contains("Live Voice")) {
                                        onOpenLiveVoice()
                                    } else {
                                        onSendMessage(suggestion)
                                    }
                                },
                                modifier = Modifier
                                    .padding(vertical = 4.dp)
                                    .fillMaxWidth()
                                    .widthIn(max = 360.dp),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, AlphaOutline),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = AlphaTextPrimary)
                            ) {
                                Text(
                                    text = suggestion,
                                    fontSize = 13.sp,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2
                                )
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        contentPadding = PaddingValues(vertical = 12.dp)
                    ) {
                        items(messages) { message ->
                            MessageItem(
                                message = message,
                                settings = settings,
                                ttsHelper = ttsHelper,
                                currentSpeakingId = currentSpeakingId,
                                onRegenerate = onRegenerateResponse
                            )
                        }

                        // Real-time streaming or thinking indicator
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
                                    shape = RoundedCornerShape(12.dp),
                                    color = AlphaError.copy(alpha = 0.15f),
                                    border = BorderStroke(1.dp, AlphaError)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(imageVector = Icons.Default.ErrorOutline, contentDescription = null, tint = AlphaError)
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Text(text = chatUiState.message, color = AlphaTextPrimary, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                        TextButton(onClick = onRegenerateResponse) {
                                            Text("Retry", color = AlphaElectricBlueLight, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Message Composer
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = AlphaSurface,
                tonalElevation = 4.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Voice-to-Text microphone button
                    IconButton(
                        onClick = {
                            if (isListening) {
                                voiceHelper.stopListening()
                                isListening = false
                            } else {
                                permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                        modifier = Modifier
                            .size(42.dp)
                            .testTag("voice_input_button")
                    ) {
                        Icon(
                            imageVector = if (isListening) Icons.Default.Mic else Icons.Default.MicNone,
                            contentDescription = "Voice-to-Text Input",
                            tint = if (isListening) AlphaElectricBlue else AlphaTextSecondary,
                            modifier = Modifier.size(22.dp)
                        )
                    }

                    OutlinedTextField(
                        value = textInput,
                        onValueChange = { textInput = it },
                        placeholder = { Text(if (isListening) "Listening..." else "Message Alpha AI...", color = AlphaTextSecondary, fontSize = 14.sp) },
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 6.dp)
                            .testTag("chat_input"),
                        shape = RoundedCornerShape(24.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AlphaElectricBlue,
                            unfocusedBorderColor = AlphaOutline,
                            focusedContainerColor = AlphaBlack,
                            unfocusedContainerColor = AlphaBlack,
                            focusedTextColor = AlphaTextPrimary,
                            unfocusedTextColor = AlphaTextPrimary
                        ),
                        maxLines = 4
                    )

                    val isBusy = chatUiState is ChatUiState.Loading || chatUiState is ChatUiState.Streaming
                    val hasText = textInput.isNotBlank()
                    IconButton(
                        onClick = {
                            if (hasText) {
                                ttsHelper.stop()
                                onSendMessage(textInput.trim())
                                textInput = ""
                            } else {
                                ttsHelper.stop()
                                onOpenLiveVoice()
                            }
                        },
                        enabled = !isBusy,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    isBusy -> AlphaSurfaceVariant
                                    hasText -> AlphaElectricBlue
                                    else -> AlphaElectricBlue.copy(alpha = 0.2f)
                                }
                            )
                            .testTag(if (hasText) "send_button" else "composer_live_voice_button")
                    ) {
                        Icon(
                            imageVector = if (hasText) Icons.Default.Send else Icons.Default.GraphicEq,
                            contentDescription = if (hasText) "Send Message" else "Live Voice Mode",
                            tint = when {
                                isBusy -> AlphaTextSecondary
                                hasText -> Color.White
                                else -> AlphaElectricBlueLight
                            },
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ThinkingBubble() {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(AlphaSurfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Icon(imageVector = Icons.Default.AutoAwesome, contentDescription = null, tint = AlphaElectricBlue, modifier = Modifier.size(16.dp))
        }
        Spacer(modifier = Modifier.width(8.dp))
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = AlphaSurfaceVariant
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    color = AlphaElectricBlue,
                    strokeWidth = 2.dp
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text("Alpha AI is thinking...", style = MaterialTheme.typography.bodyMedium, color = AlphaTextSecondary, fontSize = 13.sp)
            }
        }
    }
}

@Composable
fun StreamingBubble(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(AlphaSurfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Icon(imageVector = Icons.Default.AutoAwesome, contentDescription = null, tint = AlphaElectricBlue, modifier = Modifier.size(16.dp))
        }
        Spacer(modifier = Modifier.width(8.dp))
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .padding(end = 24.dp)
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp),
                shape = RoundedCornerShape(16.dp),
                color = AlphaSurfaceVariant
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    val cleanStreamingText = text.replace("[CREATOR_PHOTO]", "").trim()
                    Text(text = cleanStreamingText, style = MaterialTheme.typography.bodyMedium, color = AlphaTextPrimary, fontSize = 14.sp)
                }
            }
        }
    }
}

@Composable
fun MessageItem(
    message: MessageEntity,
    settings: AppSettings,
    ttsHelper: TtsHelper? = null,
    currentSpeakingId: String? = null,
    onRegenerate: () -> Unit
) {
    val isUser = message.role == "user"
    val context = LocalContext.current
    val timeFormat = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        if (!isUser) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(AlphaSurfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = AlphaElectricBlue,
                    modifier = Modifier.size(16.dp)
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
        }

        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .padding(
                    start = if (isUser) 24.dp else 0.dp,
                    end = if (isUser) 0.dp else 20.dp
                ),
            horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp),
                shape = RoundedCornerShape(
                    topStart = 16.dp,
                    topEnd = 16.dp,
                    bottomStart = if (isUser) 16.dp else 4.dp,
                    bottomEnd = if (isUser) 4.dp else 16.dp
                ),
                color = if (isUser) AlphaElectricBlue else AlphaSurfaceVariant
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    val displayContent = if (!isUser) message.content.replace("[CREATOR_PHOTO]", "").trim() else message.content
                    if (displayContent.isNotBlank()) {
                        RenderFormattedContent(displayContent, isUser)
                    }

                    // Render official Creator Photo Card when requested
                    if (!isUser && (message.hasCreatorPhoto || message.content.contains("[CREATOR_PHOTO]"))) {
                        if (displayContent.isNotBlank()) {
                            Spacer(modifier = Modifier.height(10.dp))
                        }
                        val asksAge = message.content.contains("age", ignoreCase = true) ||
                                message.content.contains("old", ignoreCase = true) ||
                                message.content.contains("umr", ignoreCase = true)
                        CreatorPhotoCard(showAge = asksAge)
                    }

                    // Always Show Translation feature if enabled and assistant response
                    if (!isUser && settings.alwaysShowTranslation) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Divider(color = AlphaOutline.copy(alpha = 0.5f))
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "[Translation (${settings.language})]: ${displayContent.take(80)}...",
                            style = MaterialTheme.typography.bodySmall,
                            color = AlphaElectricBlueLight,
                            fontSize = 12.sp
                        )
                    }
                }
            }

            // Message actions for Assistant messages
            if (!isUser) {
                Row(
                    modifier = Modifier.padding(top = 4.dp, start = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = timeFormat.format(Date(message.timestamp)),
                        style = MaterialTheme.typography.labelSmall,
                        color = AlphaTextSecondary.copy(alpha = 0.7f),
                        fontSize = 11.sp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    // Speak aloud button
                    if (ttsHelper != null) {
                        val isThisSpeaking = currentSpeakingId == message.id
                        IconButton(
                            onClick = {
                                if (isThisSpeaking) {
                                    ttsHelper.stop()
                                } else {
                                    ttsHelper.speak(message.content, id = message.id, languageCode = settings.speechLanguageCode)
                                }
                            },
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(
                                imageVector = if (isThisSpeaking) Icons.Default.VolumeUp else Icons.Default.VolumeMute,
                                contentDescription = "Speak Response Aloud",
                                tint = if (isThisSpeaking) AlphaElectricBlueLight else AlphaTextSecondary,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    // Copy answer button
                    IconButton(
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val clip = ClipData.newPlainText("Alpha AI Response", message.content)
                            clipboard.setPrimaryClip(clip)
                            Toast.makeText(context, "Copied response to clipboard", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.size(24.dp)
                    ) {
                        Icon(imageVector = Icons.Default.ContentCopy, contentDescription = "Copy Response", tint = AlphaTextSecondary, modifier = Modifier.size(14.dp))
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    // Regenerate response button
                    IconButton(
                        onClick = onRegenerate,
                        modifier = Modifier.size(24.dp)
                    ) {
                        Icon(imageVector = Icons.Default.Refresh, contentDescription = "Regenerate Response", tint = AlphaTextSecondary, modifier = Modifier.size(14.dp))
                    }
                }
            }
        }

        if (isUser) {
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(AlphaElectricBlueDark),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Person,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

sealed interface MarkdownBlock {
    data class Code(val lang: String, val code: String) : MarkdownBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MarkdownBlock
    data class Text(val content: String) : MarkdownBlock
}

fun parseMarkdownBlocks(content: String): List<MarkdownBlock> {
    val blocks = mutableListOf<MarkdownBlock>()
    val codeParts = content.split("```")

    for (i in codeParts.indices) {
        val part = codeParts[i]
        if (i % 2 == 1) {
            // Fenced code block
            val lines = part.trim().lines()
            val firstLine = lines.firstOrNull()?.trim() ?: ""
            val lang = if (firstLine.isNotEmpty() && firstLine.all { it.isLetterOrDigit() }) firstLine else "code"
            val codeBody = if (firstLine.isNotEmpty() && firstLine.all { it.isLetterOrDigit() }) {
                lines.drop(1).joinToString("\n")
            } else {
                part
            }
            blocks.add(MarkdownBlock.Code(lang = lang, code = codeBody.trim()))
        } else {
            // Text or markdown table block
            blocks.addAll(parseTablesFromText(part))
        }
    }
    return blocks
}

fun parseTablesFromText(text: String): List<MarkdownBlock> {
    val result = mutableListOf<MarkdownBlock>()
    val lines = text.lines()
    var lineIdx = 0
    val textBuffer = StringBuilder()

    while (lineIdx < lines.size) {
        val line = lines[lineIdx]
        val trimmed = line.trim()

        // Check if current line and next line look like a markdown table header + separator
        val isTableHeader = trimmed.contains("|") &&
                lineIdx + 1 < lines.size &&
                isSeparatorLine(lines[lineIdx + 1].trim())

        if (isTableHeader) {
            // Flush any preceding plain text
            if (textBuffer.isNotBlank()) {
                result.add(MarkdownBlock.Text(textBuffer.toString().trim()))
                textBuffer.clear()
            }

            val headers = parseTableRow(trimmed)
            lineIdx += 2 // skip header and separator

            val rows = mutableListOf<List<String>>()
            while (lineIdx < lines.size && lines[lineIdx].trim().contains("|")) {
                val rowLine = lines[lineIdx].trim()
                if (isSeparatorLine(rowLine)) {
                    lineIdx++
                    continue
                }
                val rowCells = parseTableRow(rowLine)
                if (rowCells.isNotEmpty()) {
                    rows.add(rowCells)
                }
                lineIdx++
            }

            if (headers.isNotEmpty() && rows.isNotEmpty()) {
                result.add(MarkdownBlock.Table(headers, rows))
            }
        } else {
            textBuffer.append(line).append("\n")
            lineIdx++
        }
    }

    if (textBuffer.isNotBlank()) {
        result.add(MarkdownBlock.Text(textBuffer.toString().trim()))
    }

    return result
}

fun isSeparatorLine(line: String): Boolean {
    if (!line.contains("|")) return false
    val cleaned = line.replace("|", "").replace("-", "").replace(":", "").replace(" ", "")
    return cleaned.isEmpty() && line.contains("-")
}

fun parseTableRow(line: String): List<String> {
    var raw = line.trim()
    if (raw.startsWith("|")) raw = raw.substring(1)
    if (raw.endsWith("|")) raw = raw.substring(0, raw.length - 1)
    return raw.split("|").map { it.trim() }
}

@Composable
fun RenderFormattedContent(content: String, isUser: Boolean) {
    val blocks = remember(content) { parseMarkdownBlocks(content) }
    val context = LocalContext.current

    Column(modifier = Modifier.fillMaxWidth()) {
        blocks.forEach { block ->
            when (block) {
                is MarkdownBlock.Code -> {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        shape = RoundedCornerShape(8.dp),
                        color = Color(0xFF0F172A),
                        border = BorderStroke(1.dp, AlphaOutline)
                    ) {
                        Column(modifier = Modifier.padding(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = block.lang.uppercase(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AlphaElectricBlueLight,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp
                                )
                                IconButton(
                                    onClick = {
                                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        val clip = ClipData.newPlainText("Code", block.code)
                                        clipboard.setPrimaryClip(clip)
                                        Toast.makeText(context, "Code copied", Toast.LENGTH_SHORT).show()
                                    },
                                    modifier = Modifier.size(24.dp)
                                ) {
                                    Icon(imageVector = Icons.Default.ContentCopy, contentDescription = "Copy Code", tint = AlphaTextSecondary, modifier = Modifier.size(14.dp))
                                }
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = block.code,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                color = Color(0xFFE2E8F0),
                                modifier = Modifier.horizontalScroll(rememberScrollState())
                            )
                        }
                    }
                }
                is MarkdownBlock.Table -> {
                    MarkdownTable(headers = block.headers, rows = block.rows)
                }
                is MarkdownBlock.Text -> {
                    RenderTextBlock(block.content)
                }
            }
        }
    }
}

@Composable
fun MarkdownTable(headers: List<String>, rows: List<List<String>>) {
    // Responsive view toggle: Card view is default on mobile to prevent letter breaking!
    var isCardView by remember { mutableStateOf(true) }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        shape = RoundedCornerShape(10.dp),
        color = Color(0xFF0F172A),
        border = BorderStroke(1.dp, AlphaOutline)
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            // Header with responsive view toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "DATA TABLE (${rows.size} rows)",
                    style = MaterialTheme.typography.labelSmall,
                    color = AlphaElectricBlueLight,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp
                )

                // Mobile Card View vs Horizontally Scrollable Table View toggle
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(AlphaSurfaceVariant)
                        .padding(2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = if (isCardView) AlphaElectricBlue else Color.Transparent,
                        modifier = Modifier.clickable { isCardView = true }
                    ) {
                        Text(
                            text = "Card View",
                            fontSize = 10.sp,
                            fontWeight = if (isCardView) FontWeight.Bold else FontWeight.Normal,
                            color = if (isCardView) Color.White else AlphaTextSecondary,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = if (!isCardView) AlphaElectricBlue else Color.Transparent,
                        modifier = Modifier.clickable { isCardView = false }
                    ) {
                        Text(
                            text = "Table View",
                            fontSize = 10.sp,
                            fontWeight = if (!isCardView) FontWeight.Bold else FontWeight.Normal,
                            color = if (!isCardView) Color.White else AlphaTextSecondary,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (isCardView) {
                // Responsive single column cards: each row becomes an elegant, unbroken card on mobile
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    rows.forEach { rowCells ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(8.dp),
                            color = AlphaSurface,
                            border = BorderStroke(1.dp, AlphaOutline.copy(alpha = 0.5f))
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                val title = rowCells.getOrNull(0) ?: ""
                                val status = rowCells.getOrNull(1) ?: ""
                                val details = rowCells.drop(2)

                                // Title & Status badge on top row
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = AlphaTextPrimary,
                                        fontSize = 13.sp,
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(end = 6.dp)
                                    )

                                    if (status.isNotBlank()) {
                                        val isSuccessStatus = status.contains("working", ignoreCase = true) ||
                                                status.contains("active", ignoreCase = true) ||
                                                status.contains("done", ignoreCase = true) ||
                                                status.contains("complete", ignoreCase = true) ||
                                                status.contains("success", ignoreCase = true)

                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = if (isSuccessStatus) AlphaSuccess.copy(alpha = 0.2f) else AlphaElectricBlue.copy(alpha = 0.2f),
                                            border = BorderStroke(
                                                1.dp,
                                                if (isSuccessStatus) AlphaSuccess else AlphaElectricBlue
                                            )
                                        ) {
                                            Text(
                                                text = status,
                                                color = if (isSuccessStatus) AlphaSuccess else AlphaElectricBlueLight,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                    }
                                }

                                // Additional details / columns
                                if (details.isNotEmpty()) {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    details.forEachIndexed { idx, detailText ->
                                        if (detailText.isNotBlank()) {
                                            val headerLabel = headers.getOrNull(idx + 2)
                                            if (!headerLabel.isNullOrBlank() && details.size > 1) {
                                                Text(
                                                    text = headerLabel.uppercase(),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = AlphaElectricBlueLight,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                                Spacer(modifier = Modifier.height(2.dp))
                                            }
                                            Text(
                                                text = detailText,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = AlphaTextSecondary,
                                                fontSize = 12.sp,
                                                lineHeight = 16.sp
                                            )
                                            if (idx < details.size - 1) {
                                                Spacer(modifier = Modifier.height(4.dp))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                // Horizontally scrollable multi-column table with guaranteed minimum column width
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                ) {
                    Column {
                        // Table Header
                        Row(
                            modifier = Modifier
                                .background(AlphaSurfaceVariant, RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp))
                                .padding(vertical = 8.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            headers.forEachIndexed { i, header ->
                                val minColWidth = when {
                                    header.contains("status", ignoreCase = true) -> 90.dp
                                    i == 0 -> 130.dp
                                    else -> 150.dp
                                }
                                Box(
                                    modifier = Modifier
                                        .widthIn(min = minColWidth)
                                        .padding(horizontal = 6.dp)
                                ) {
                                    Text(
                                        text = header,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = AlphaElectricBlueLight,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 11.sp
                                    )
                                }
                            }
                        }

                        Divider(color = AlphaOutline, thickness = 1.dp)

                        // Table Rows
                        rows.forEachIndexed { rowIndex, rowCells ->
                            Row(
                                modifier = Modifier
                                    .background(if (rowIndex % 2 == 1) AlphaSurface.copy(alpha = 0.5f) else Color.Transparent)
                                    .padding(vertical = 8.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                headers.indices.forEach { i ->
                                    val cell = rowCells.getOrNull(i) ?: ""
                                    val header = headers.getOrNull(i) ?: ""
                                    val minColWidth = when {
                                        header.contains("status", ignoreCase = true) -> 90.dp
                                        i == 0 -> 130.dp
                                        else -> 150.dp
                                    }
                                    Box(
                                        modifier = Modifier
                                            .widthIn(min = minColWidth)
                                            .padding(horizontal = 6.dp)
                                    ) {
                                        if (header.contains("status", ignoreCase = true) && cell.isNotBlank()) {
                                            val isSuccess = cell.contains("working", ignoreCase = true) ||
                                                    cell.contains("active", ignoreCase = true) ||
                                                    cell.contains("done", ignoreCase = true)
                                            Surface(
                                                shape = RoundedCornerShape(4.dp),
                                                color = if (isSuccess) AlphaSuccess.copy(alpha = 0.2f) else AlphaElectricBlue.copy(alpha = 0.2f)
                                            ) {
                                                Text(
                                                    text = cell,
                                                    color = if (isSuccess) AlphaSuccess else AlphaElectricBlueLight,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                    softWrap = false
                                                )
                                            }
                                        } else {
                                            Text(
                                                text = cell,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = AlphaTextPrimary,
                                                fontSize = 12.sp,
                                                lineHeight = 16.sp
                                            )
                                        }
                                    }
                                }
                            }
                            if (rowIndex < rows.size - 1) {
                                Divider(color = AlphaOutline.copy(alpha = 0.3f), thickness = 0.5.dp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun RenderTextBlock(text: String) {
    val lines = text.lines()
    Column {
        lines.forEach { line ->
            val trimmed = line.trim()
            when {
                trimmed.startsWith("### ") -> {
                    Text(
                        text = trimmed.removePrefix("### ").trim(),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = AlphaTextPrimary,
                        fontSize = 15.sp,
                        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
                    )
                }
                trimmed.startsWith("## ") -> {
                    Text(
                        text = trimmed.removePrefix("## ").trim(),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = AlphaElectricBlueLight,
                        fontSize = 16.sp,
                        modifier = Modifier.padding(top = 10.dp, bottom = 4.dp)
                    )
                }
                trimmed.startsWith("# ") -> {
                    Text(
                        text = trimmed.removePrefix("# ").trim(),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = AlphaTextPrimary,
                        fontSize = 18.sp,
                        modifier = Modifier.padding(top = 12.dp, bottom = 6.dp)
                    )
                }
                trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("• ") -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Text(
                            text = "•",
                            color = AlphaElectricBlue,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(end = 6.dp)
                        )
                        Text(
                            text = trimmed.replaceFirst(Regex("^[-*•]\\s+"), ""),
                            style = MaterialTheme.typography.bodyMedium,
                            color = AlphaTextPrimary,
                            lineHeight = 20.sp,
                            fontSize = 14.sp,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                trimmed.isNotBlank() -> {
                    Text(
                        text = trimmed,
                        style = MaterialTheme.typography.bodyMedium,
                        color = AlphaTextPrimary,
                        lineHeight = 20.sp,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(vertical = 2.dp)
                    )
                }
            }
        }
    }
}
