package com.example.ui.screens.history

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.ConversationEntity
import com.example.ui.theme.*
import java.text.SimpleDateFormat
import java.util.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatHistoryScreen(
    conversations: List<ConversationEntity>,
    onSelectConversation: (String) -> Unit,
    onRenameConversation: (String, String) -> Unit = { _, _ -> },
    onDeleteConversation: (String) -> Unit,
    onOpenTrash: () -> Unit = {},
    onBack: () -> Unit
) {
    var conversationToDelete by remember { mutableStateOf<ConversationEntity?>(null) }
    var conversationToRename by remember { mutableStateOf<ConversationEntity?>(null) }
    var renameInput by remember { mutableStateOf("") }
    val dateFormat = remember { SimpleDateFormat("MMM dd, yyyy • HH:mm", Locale.getDefault()) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Chat History", fontWeight = FontWeight.Bold, color = AlphaTextPrimary) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(imageVector = Icons.Default.ArrowBack, contentDescription = "Back", tint = AlphaTextPrimary)
                    }
                },
                actions = {
                    IconButton(onClick = onOpenTrash) {
                        Icon(imageVector = Icons.Default.DeleteSweep, contentDescription = "Trash & Recovery", tint = AlphaElectricBlueLight)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = AlphaSurface)
            )
        },
        containerColor = AlphaBlack
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (conversations.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.History,
                        contentDescription = null,
                        tint = AlphaTextSecondary,
                        modifier = Modifier.size(54.dp)
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = "No Saved Conversations",
                        style = MaterialTheme.typography.titleMedium,
                        color = AlphaTextPrimary
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Conversations saved locally will appear here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AlphaTextSecondary
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    OutlinedButton(
                        onClick = onOpenTrash,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = AlphaElectricBlueLight)
                    ) {
                        Icon(imageVector = Icons.Default.RestoreFromTrash, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Open Trash & Recovery")
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(conversations) { conv ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    onSelectConversation(conv.id)
                                    onBack()
                                },
                            color = AlphaSurface
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ChatBubbleOutline,
                                    contentDescription = null,
                                    tint = AlphaElectricBlue,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(modifier = Modifier.width(14.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = conv.title,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.Medium,
                                        color = AlphaTextPrimary,
                                        maxLines = 1
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = dateFormat.format(Date(conv.updatedAt)),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = AlphaTextSecondary,
                                        fontSize = 11.sp
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        conversationToRename = conv
                                        renameInput = conv.title
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Edit,
                                        contentDescription = "Rename Conversation",
                                        tint = AlphaTextSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                IconButton(onClick = { conversationToDelete = conv }) {
                                    Icon(
                                        imageVector = Icons.Default.DeleteOutline,
                                        contentDescription = "Move to Trash",
                                        tint = AlphaError,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Rename Dialog
            if (conversationToRename != null) {
                AlertDialog(
                    onDismissRequest = { conversationToRename = null },
                    title = { Text("Rename Conversation", color = AlphaTextPrimary, fontWeight = FontWeight.Bold) },
                    text = {
                        OutlinedTextField(
                            value = renameInput,
                            onValueChange = { renameInput = it },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = AlphaElectricBlue,
                                unfocusedBorderColor = AlphaOutline,
                                focusedTextColor = AlphaTextPrimary,
                                unfocusedTextColor = AlphaTextPrimary
                            )
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                if (renameInput.isNotBlank()) {
                                    conversationToRename?.let { onRenameConversation(it.id, renameInput.trim()) }
                                    conversationToRename = null
                                }
                            }
                        ) {
                            Text("Rename", color = AlphaElectricBlueLight, fontWeight = FontWeight.Bold)
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { conversationToRename = null }) {
                            Text("Cancel", color = AlphaTextSecondary)
                        }
                    },
                    containerColor = AlphaSurface
                )
            }

            // Move to Trash Confirmation Dialog
            if (conversationToDelete != null) {
                AlertDialog(
                    onDismissRequest = { conversationToDelete = null },
                    title = { Text("Move to Trash?", color = AlphaTextPrimary, fontWeight = FontWeight.Bold) },
                    text = { Text("Move \"${conversationToDelete?.title}\" to Trash? You can restore it later from Trash & Recovery.", color = AlphaTextSecondary) },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                conversationToDelete?.let { onDeleteConversation(it.id) }
                                conversationToDelete = null
                            }
                        ) {
                            Text("Move to Trash", color = AlphaError, fontWeight = FontWeight.Bold)
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { conversationToDelete = null }) {
                            Text("Cancel", color = AlphaTextPrimary)
                        }
                    },
                    containerColor = AlphaSurface
                )
            }
        }
    }
}
