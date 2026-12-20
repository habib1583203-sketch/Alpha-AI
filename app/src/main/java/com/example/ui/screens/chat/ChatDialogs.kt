package com.example.ui.screens.chat

import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.CreatorInfo
import com.example.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AttachmentOptionsBottomSheet(
    onDismiss: () -> Unit,
    onPickImage: () -> Unit,
    onPickFile: () -> Unit,
    onPickVideo: () -> Unit = {},
    onCaptureCamera: () -> Unit = {},
    onOpenQrScanner: () -> Unit = {},
    onShareScreen: () -> Unit = {},
    onStartLiveVoice: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = AlphaCharcoal,
        contentColor = AlphaSoftWhite,
        dragHandle = {
            BottomSheetDefaults.DragHandle(color = AlphaGray.copy(alpha = 0.5f))
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 4.dp)
                .navigationBarsPadding()
        ) {
            Text(
                text = "Add to Alpha AI",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = AlphaSoftWhite
            )
            Spacer(modifier = Modifier.height(10.dp))

            AttachmentSheetRow(
                icon = Icons.Default.Image,
                title = "Upload Image",
                subtitle = "Analyze photos or screenshots with Alpha AI",
                tag = "attach_image_option",
                onClick = {
                    onDismiss()
                    onPickImage()
                }
            )
            Spacer(modifier = Modifier.height(8.dp))

            AttachmentSheetRow(
                icon = Icons.Default.Videocam,
                title = "Upload Video Clip",
                subtitle = "Analyze short MP4/WebM clips (up to 18 MB)",
                tag = "attach_video_option",
                onClick = {
                    onDismiss()
                    onPickVideo()
                }
            )
            Spacer(modifier = Modifier.height(8.dp))

            AttachmentSheetRow(
                icon = Icons.Default.AttachFile,
                title = "Upload Document or File",
                subtitle = "PDF, DOCX, ZIP, CSV, JSON, code, or text files",
                tag = "attach_file_option",
                onClick = {
                    onDismiss()
                    onPickFile()
                }
            )
            Spacer(modifier = Modifier.height(8.dp))

            AttachmentSheetRow(
                icon = Icons.Default.CameraAlt,
                title = "Camera Photo",
                subtitle = "Take a photo with CameraX for Alpha AI vision",
                tag = "attach_camera_option",
                onClick = {
                    onDismiss()
                    onCaptureCamera()
                }
            )
            Spacer(modifier = Modifier.height(8.dp))

            AttachmentSheetRow(
                icon = Icons.Default.QrCodeScanner,
                title = "Scan QR / Barcode",
                subtitle = "On-device ML Kit scanner (confirms external links)",
                tag = "attach_qr_scanner_option",
                onClick = {
                    onDismiss()
                    onOpenQrScanner()
                }
            )
            Spacer(modifier = Modifier.height(8.dp))

            AttachmentSheetRow(
                icon = Icons.Default.ScreenShare,
                title = "Share Screen",
                subtitle = "Capture your current screen (with OS consent)",
                tag = "attach_screen_option",
                onClick = {
                    onDismiss()
                    onShareScreen()
                }
            )
            Spacer(modifier = Modifier.height(8.dp))

            AttachmentSheetRow(
                icon = Icons.Default.GraphicEq,
                title = "Live Voice Session",
                subtitle = "Turn-based spoken conversation (STT -> AI -> TTS)",
                tag = "attach_live_voice_option",
                onClick = {
                    onDismiss()
                    onStartLiveVoice()
                }
            )

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun AttachmentSheetRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    tag: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = AlphaCharcoalElevated,
        border = BorderStroke(1.dp, AlphaHairline)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                modifier = Modifier.size(40.dp),
                shape = RoundedCornerShape(10.dp),
                color = AlphaDeepBlack,
                border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.4f))
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = AlphaGold,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = AlphaSoftWhite,
                    fontWeight = FontWeight.Medium,
                    fontSize = 15.sp
                )
                Text(
                    text = subtitle,
                    color = AlphaGray,
                    fontSize = 12.sp
                )
            }
            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = null,
                tint = AlphaGray,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
fun HelpDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AlphaCharcoal,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.HelpOutline, contentDescription = null, tint = AlphaGold)
                Spacer(modifier = Modifier.width(10.dp))
                Text("Alpha AI Help", color = AlphaSoftWhite, fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                HelpBullet("Chat & Attachments", "Tap + in the bottom composer to attach an image or file for Alpha AI to inspect.")
                HelpBullet("Voice Input", "Tap the microphone button to speak your message (requests microphone permission when first used).")
                HelpBullet("Smart Memory", "Say \"Call me ...\" or \"Remember that ...\" to personalize Alpha AI across chats.")
                HelpBullet("Conversations", "Open the top-left menu for New Chat, Search Chats, Chat History, Images & Files, Settings, and Profile.")
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Got it", color = AlphaGold, fontWeight = FontWeight.Bold)
            }
        }
    )
}

@Composable
private fun HelpBullet(title: String, desc: String) {
    Column {
        Text(text = title, color = AlphaChampagneGold, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        Text(text = desc, color = AlphaGray, fontSize = 12.sp, lineHeight = 17.sp)
    }
}

@Composable
fun AboutAlphaDialog(
    onViewCreatorProfile: () -> Unit,
    onDismiss: () -> Unit
) {
    val creator = CreatorInfo()
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AlphaCharcoal,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AlphaBrandMark(sizeDp = 26)
                Spacer(modifier = Modifier.width(10.dp))
                Text("About Alpha AI", color = AlphaSoftWhite, fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Alpha AI v1.0.0",
                    color = AlphaChampagneGold,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp
                )
                Text(
                    text = "A fast, private-first personal AI assistant featuring Smart Memory, multimodal file & image understanding, live time & weather lookup, and real-time voice support.",
                    color = AlphaGray,
                    fontSize = 13.sp,
                    lineHeight = 19.sp
                )
                HorizontalDivider(color = AlphaHairline, modifier = Modifier.padding(vertical = 4.dp))
                Text(
                    text = "Created & developed by ${creator.name} (${creator.country} • ${creator.background}, ${creator.education} ${creator.subject}).",
                    color = AlphaSoftWhite,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
            }
        },
        dismissButton = {
            TextButton(onClick = {
                onDismiss()
                onViewCreatorProfile()
            }) {
                Text("Creator Profile", color = AlphaChampagneGold)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = AlphaGold, fontWeight = FontWeight.Bold)
            }
        }
    )
}

@Composable
fun FeedbackDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var feedbackText by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AlphaCharcoal,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Feedback, contentDescription = null, tint = AlphaGold)
                Spacer(modifier = Modifier.width(10.dp))
                Text("Send Feedback", color = AlphaSoftWhite, fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Share suggestions or report an issue via your device's email or share app:",
                    color = AlphaGray,
                    fontSize = 12.sp
                )
                OutlinedTextField(
                    value = feedbackText,
                    onValueChange = { feedbackText = it },
                    placeholder = { Text("Write your feedback...", color = AlphaGray, fontSize = 13.sp) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                    maxLines = 5,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = AlphaGold,
                        unfocusedBorderColor = AlphaHairline,
                        focusedContainerColor = AlphaDeepBlack,
                        unfocusedContainerColor = AlphaDeepBlack,
                        focusedTextColor = AlphaSoftWhite,
                        unfocusedTextColor = AlphaSoftWhite
                    )
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = AlphaGray)
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val body = feedbackText.trim()
                    if (body.isBlank()) {
                        Toast.makeText(context, "Please enter feedback first", Toast.LENGTH_SHORT).show()
                        return@Button
                    }
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "Alpha AI Feedback (v1.0.0)")
                        putExtra(Intent.EXTRA_TEXT, body)
                    }
                    try {
                        context.startActivity(Intent.createChooser(shareIntent, "Send Alpha AI Feedback"))
                        onDismiss()
                    } catch (_: Exception) {
                        Toast.makeText(context, "No compatible email or share app found on device", Toast.LENGTH_SHORT).show()
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = AlphaGold,
                    contentColor = AlphaDeepBlack
                )
            ) {
                Text("Send", fontWeight = FontWeight.Bold)
            }
        }
    )
}
