package com.example.ui.screens.chat

import android.Manifest
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.MessageEntity
import com.example.model.AppSettings
import com.example.ui.theme.*
import com.example.util.NetworkMonitor
import com.example.util.VoiceHelper
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    messages: List<MessageEntity>,
    currentConversationId: String?,
    settings: AppSettings,
    onOpenDrawer: () -> Unit,
    onSendMessage: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenLiveVoice: () -> Unit,
    onNewChat: () -> Unit
) {
    var textInput by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val context = LocalContext.current
    val voiceHelper = remember { VoiceHelper(context) }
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

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            voiceHelper.destroy()
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "Alpha AI",
                                fontWeight = FontWeight.Bold,
                                fontSize = 18.sp,
                                color = AlphaTextPrimary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = AlphaSurfaceVariant
                            ) {
                                Text(
                                    text = "v1.0 Phase 3",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AlphaElectricBlueLight,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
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
        containerColor = AlphaBlack
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding()
        ) {
            // Chat conversation area
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                if (messages.isEmpty()) {
                    // Empty state
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Box(
                            modifier = Modifier
                              .size(64.dp)
                              .clip(CircleShape)
                              .background(AlphaSurfaceVariant),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = null,
                                tint = AlphaElectricBlue,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                        Text(
                            text = "How can Alpha AI help you today?",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = AlphaTextPrimary
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Phase 3 • Multilingual, Voice, Urdu/English Dictionary & English Learning",
                            style = MaterialTheme.typography.bodyMedium,
                            color = AlphaTextSecondary,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(24.dp))

                        // Suggestion Chips
                        val suggestions = listOf(
                            "Translate 'Hello, how are you?' to Urdu",
                            "Urdu & English dictionary meaning of 'Resilience'",
                            "Practice daily conversational English",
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
                                    .widthIn(max = 340.dp),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, AlphaOutline),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = AlphaTextPrimary)
                            ) {
                                Text(text = suggestion, fontSize = 14.sp)
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        contentPadding = PaddingValues(vertical = 16.dp)
                    ) {
                        items(messages) { message ->
                            MessageItem(message = message, settings = settings)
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
                        .padding(12.dp),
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
                        modifier = Modifier.testTag("voice_input_button")
                    ) {
                        Icon(
                            imageVector = if (isListening) Icons.Default.Mic else Icons.Default.MicNone,
                            contentDescription = "Voice-to-Text Input",
                            tint = if (isListening) AlphaElectricBlue else AlphaTextSecondary
                        )
                    }

                    OutlinedTextField(
                        value = textInput,
                        onValueChange = { textInput = it },
                        placeholder = { Text(if (isListening) "Listening..." else "Message Alpha AI...", color = AlphaTextSecondary) },
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 8.dp)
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

                    IconButton(
                        onClick = {
                            if (textInput.isNotBlank()) {
                                onSendMessage(textInput.trim())
                                textInput = ""
                            }
                        },
                        enabled = textInput.isNotBlank(),
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(if (textInput.isNotBlank()) AlphaElectricBlue else AlphaSurfaceVariant)
                            .testTag("send_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Send,
                            contentDescription = "Send Message",
                            tint = if (textInput.isNotBlank()) Color.White else AlphaTextSecondary
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun MessageItem(message: MessageEntity, settings: AppSettings) {
    val isUser = message.role == "user"
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        if (!isUser) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(AlphaSurfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = AlphaElectricBlue,
                    modifier = Modifier.size(18.dp)
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
        }

        Surface(
            modifier = Modifier.widthIn(max = 300.dp),
            shape = RoundedCornerShape(
                topStart = 16.dp,
                topEnd = 16.dp,
                bottomStart = if (isUser) 16.dp else 4.dp,
                bottomEnd = if (isUser) 4.dp else 16.dp
            ),
            color = if (isUser) AlphaElectricBlue else AlphaSurfaceVariant
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text(
                    text = message.content,
                    style = MaterialTheme.typography.bodyMedium,
                    color = AlphaTextPrimary
                )

                // Always Show Translation feature if enabled and assistant response
                if (!isUser && settings.alwaysShowTranslation) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Divider(color = AlphaOutline.copy(alpha = 0.5f))
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "[Translation (${settings.language})]: ${message.content.take(60)}...",
                        style = MaterialTheme.typography.bodySmall,
                        color = AlphaElectricBlueLight
                    )
                }
            }
        }

        if (isUser) {
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(AlphaElectricBlueDark),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Person,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}
