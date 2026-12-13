package com.example.ui.screens.voice

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.theme.*
import com.example.util.VoiceHelper
import com.example.viewmodel.ChatViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun LiveVoiceScreen(
    chatViewModel: ChatViewModel,
    languageCode: String = "en-US",
    onEndCall: () -> Unit
) {
    val context = LocalContext.current
    val voiceHelper = remember { VoiceHelper(context) }
    val coroutineScope = rememberCoroutineScope()

    var statusText = remember { mutableStateOf("Tap mic to speak with Alpha AI Live") }
    var isListening = remember { mutableStateOf(false) }
    var isSpeaking = remember { mutableStateOf(false) }

    // Pulsing animation for active voice state
    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val scale by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 1.25f,
        animationSpec = infiniteRepeatable(
            animation = tween(1000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "scale"
    )

    DisposableEffect(Unit) {
        onDispose {
            voiceHelper.destroy()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(AlphaBlack, AlphaSurface, AlphaNavy)
                )
            )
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
            // Header
            Text(
                text = "Alpha AI Live Voice",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = AlphaTextPrimary
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Real-time Spoken Conversation",
                style = MaterialTheme.typography.bodyMedium,
                color = AlphaTextSecondary
            )

            Spacer(modifier = Modifier.height(64.dp))

            // Animated Visual Waveform / Pulsing Orb
            Box(
                modifier = Modifier
                    .size(140.dp)
                    .scale(if (isListening.value || isSpeaking.value) scale else 1f)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(AlphaElectricBlue, AlphaElectricBlueDark, AlphaSurfaceVariant)
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isSpeaking.value) Icons.Default.VolumeUp else Icons.Default.Mic,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(56.dp)
                )
            }

            Spacer(modifier = Modifier.height(48.dp))

            Text(
                text = statusText.value,
                style = MaterialTheme.typography.titleMedium,
                color = AlphaTextPrimary,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(64.dp))

            // Control Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Speak / Listen Button
                FloatingActionButton(
                    onClick = {
                        if (!isListening.value && !isSpeaking.value) {
                            isListening.value = true
                            statusText.value = "Listening..."
                            voiceHelper.startListening(
                                languageCode = languageCode,
                                onReady = { statusText.value = "Listening..." },
                                onResult = { spokenText ->
                                    isListening.value = false
                                    statusText.value = "Processing: \"$spokenText\""
                                    coroutineScope.launch {
                                        // Send to chat view model & get AI response
                                        chatViewModel.sendMessage(spokenText)
                                        isSpeaking.value = true
                                        statusText.value = "Alpha AI speaking..."
                                        voiceHelper.speak("I received your message: $spokenText. Phase 3 live voice conversation is active.", languageCode)
                                        delay(3000)
                                        isSpeaking.value = false
                                        statusText.value = "Tap mic to speak again"
                                    }
                                },
                                onError = { errorMsg ->
                                    isListening.value = false
                                    statusText.value = errorMsg
                                }
                            )
                        } else {
                            voiceHelper.stopListening()
                            isListening.value = false
                            statusText.value = "Tap mic to speak"
                        }
                    },
                    containerColor = AlphaElectricBlue,
                    contentColor = Color.White,
                    modifier = Modifier.size(72.dp),
                    shape = CircleShape
                ) {
                    Icon(
                        imageVector = if (isListening.value) Icons.Default.Stop else Icons.Default.Mic,
                        contentDescription = "Toggle Mic",
                        modifier = Modifier.size(36.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(32.dp))

            // End Call Button
            OutlinedButton(
                onClick = {
                    voiceHelper.stopListening()
                    voiceHelper.stopSpeaking()
                    onEndCall()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = AlphaError)
            ) {
                Icon(imageVector = Icons.Default.CallEnd, contentDescription = null, tint = AlphaError)
                Spacer(modifier = Modifier.width(8.dp))
                Text(text = "End Live Voice", fontWeight = FontWeight.Bold, color = AlphaError)
            }
        }
    }
}
