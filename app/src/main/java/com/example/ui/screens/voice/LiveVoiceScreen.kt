package com.example.ui.screens.voice

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.model.AppSettings
import com.example.model.SupportedLanguages
import com.example.ui.theme.*
import com.example.util.TtsHelper
import com.example.util.VoiceHelper
import com.example.viewmodel.ChatUiState
import com.example.viewmodel.ChatViewModel

@Composable
fun LiveVoiceScreen(
    chatViewModel: ChatViewModel,
    settings: AppSettings = AppSettings(),
    onEndCall: () -> Unit
) {
    val context = LocalContext.current
    val voiceHelper = remember { VoiceHelper(context) }
    val ttsHelper = remember { TtsHelper(context) }
    val voiceCapabilities = remember { VoiceHelper.getVoiceCapabilities(context) }

    val messages by chatViewModel.messages.collectAsStateWithLifecycle()
    val chatUiState by chatViewModel.chatUiState.collectAsStateWithLifecycle()
    val isSpeaking by ttsHelper.isSpeaking.collectAsState()
    val speakingLanguageLabel by ttsHelper.speakingLanguageLabel.collectAsState()
    val ttsStatusMessage by ttsHelper.ttsStatusMessage.collectAsState()

    var statusText by remember { mutableStateOf("Tap mic to speak with Alpha AI") }
    var isListening by remember { mutableStateOf(false) }
    var awaitingReplyToSpeak by remember { mutableStateOf(false) }
    var lastMessageCountBeforeSend by remember { mutableIntStateOf(messages.size) }

    val latestUserLanguageHint = remember(messages) {
        messages.lastOrNull { it.role == "user" }?.detectedLanguage
    }

    BackHandler {
        isListening = false
        awaitingReplyToSpeak = false
        voiceHelper.stopListening()
        ttsHelper.stop()
        onEndCall()
    }

    LaunchedEffect(ttsStatusMessage) {
        val msg = ttsStatusMessage
        if (!msg.isNullOrBlank()) {
            statusText = msg
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            ttsHelper.clearStatusMessage()
        }
    }

    LaunchedEffect(chatUiState, messages.size, awaitingReplyToSpeak) {
        if (awaitingReplyToSpeak &&
            chatUiState is ChatUiState.Idle &&
            messages.size > lastMessageCountBeforeSend
        ) {
            val latestAssistant = messages.lastOrNull { it.role == "assistant" }
            if (latestAssistant != null) {
                awaitingReplyToSpeak = false
                val spokenOk = ttsHelper.speak(
                    text = latestAssistant.content,
                    id = latestAssistant.id,
                    languageCode = latestAssistant.detectedLanguage ?: latestUserLanguageHint ?: settings.speechLanguageCode
                )
                if (spokenOk) {
                    statusText = "Speaking in ${latestAssistant.detectedLanguage ?: "Detected Language"}..."
                }
            }
        } else if (awaitingReplyToSpeak && chatUiState is ChatUiState.Error) {
            awaitingReplyToSpeak = false
            statusText = (chatUiState as ChatUiState.Error).message
        }
    }

    LaunchedEffect(isSpeaking) {
        if (!isSpeaking && !isListening && !awaitingReplyToSpeak &&
            statusText.startsWith("Speaking")
        ) {
            statusText = "Tap mic to speak again"
        }
    }

    fun beginListening() {
        ttsHelper.stop()
        val localeTag = VoiceHelper.resolveSpeechLocaleTag(settings, latestUserLanguageHint)
        isListening = true
        statusText = if (localeTag == null) {
            "Listening (Auto-Detect)..."
        } else {
            val label = latestUserLanguageHint ?: settings.preferredLanguage
            "Listening ($label)..."
        }

        voiceHelper.startListening(
            languageCode = localeTag ?: "auto",
            autoDetect = settings.autoDetectLanguage,
            onReady = {
                statusText = if (localeTag == null) {
                    "Speak now (Auto-Detect)..."
                } else {
                    "Speak now (${latestUserLanguageHint ?: settings.preferredLanguage})..."
                }
            },
            onPartialResult = { partial ->
                statusText = "\"$partial\""
            },
            onResult = { spokenText ->
                isListening = false
                statusText = "Thinking..."
                lastMessageCountBeforeSend = messages.size
                awaitingReplyToSpeak = true
                chatViewModel.sendMessage(spokenText, settings.memoryEnabled, settings)
            },
            onError = { errorMsg ->
                isListening = false
                statusText = errorMsg
            }
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            beginListening()
        } else {
            statusText = "Microphone permission is required for Live Voice."
        }
    }

    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val scale by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.22f,
        animationSpec = infiniteRepeatable(
            animation = tween(1000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "scale"
    )

    DisposableEffect(Unit) {
        onDispose {
            voiceHelper.destroy()
            ttsHelper.destroy()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AlphaDeepBlack)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 420.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = "Alpha AI Live Voice",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = AlphaSoftWhite
            )
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = AlphaCharcoal,
                border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.4f))
            ) {
                val modeLabel = if (settings.autoDetectLanguage && settings.preferredLanguage == SupportedLanguages.AUTO_OPTION) {
                    "Multilingual Auto-Detect"
                } else {
                    settings.preferredLanguage
                }
                Text(
                    text = if (!speakingLanguageLabel.isNullOrBlank()) "Speaking: $speakingLanguageLabel" else modeLabel,
                    color = AlphaChampagneGold,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                )
            }

            Spacer(modifier = Modifier.height(56.dp))

            Box(
                modifier = Modifier
                    .size(140.dp)
                    .scale(if (isListening || isSpeaking) scale else 1f)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(AlphaChampagneGold, AlphaGold, AlphaCharcoalElevated)
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isSpeaking) Icons.AutoMirrored.Filled.VolumeUp else Icons.Default.Mic,
                    contentDescription = if (isSpeaking) "Alpha AI Speaking" else "Voice Microphone",
                    tint = AlphaDeepBlack,
                    modifier = Modifier.size(56.dp)
                )
            }

            Spacer(modifier = Modifier.height(44.dp))

            Text(
                text = statusText,
                style = MaterialTheme.typography.titleMedium,
                color = AlphaSoftWhite,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = if (voiceCapabilities.speechRecognizerAvailable) {
                    "Turn-based STT -> AI -> TTS • Urdu/Pashto relies on OS speech packs"
                } else {
                    "OS Speech Recognition unavailable on this device"
                },
                style = MaterialTheme.typography.bodySmall,
                color = AlphaGray,
                fontSize = 11.sp,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(48.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                FloatingActionButton(
                    onClick = {
                        when {
                            isListening -> {
                                voiceHelper.stopListening()
                                isListening = false
                                statusText = "Tap mic to speak"
                            }
                            isSpeaking -> {
                                ttsHelper.stop()
                                statusText = "Tap mic to speak"
                            }
                            else -> {
                                val granted = ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.RECORD_AUDIO
                                ) == PackageManager.PERMISSION_GRANTED
                                if (granted) {
                                    beginListening()
                                } else {
                                    permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            }
                        }
                    },
                    containerColor = AlphaGold,
                    contentColor = AlphaDeepBlack,
                    modifier = Modifier.size(72.dp),
                    shape = CircleShape
                ) {
                    Icon(
                        imageVector = if (isListening || isSpeaking) Icons.Default.Stop else Icons.Default.Mic,
                        contentDescription = "Toggle Voice",
                        modifier = Modifier.size(36.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(32.dp))

            OutlinedButton(
                onClick = {
                    awaitingReplyToSpeak = false
                    voiceHelper.stopListening()
                    ttsHelper.stop()
                    onEndCall()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, AlphaError.copy(alpha = 0.6f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = AlphaError)
            ) {
                Icon(imageVector = Icons.Default.CallEnd, contentDescription = null, tint = AlphaError)
                Spacer(modifier = Modifier.width(8.dp))
                Text(text = "End Live Voice", fontWeight = FontWeight.Bold, color = AlphaError)
            }
        }
    }
}
