package com.example.ui.screens.trash

import androidx.compose.foundation.background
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
import com.example.model.MemoryRecord
import com.example.ui.theme.*
import com.example.viewmodel.ChatViewModel
import java.text.SimpleDateFormat
import java.util.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrashScreen(
    chatViewModel: ChatViewModel,
    onBack: () -> Unit
) {
    val trashConversations by chatViewModel.trashConversations.collectAsState()
    val trashMemories by chatViewModel.trashMemories.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }
    var itemToPermanentDelete by remember { mutableStateOf<Any?>(null) }
    var showEmptyTrashDialog by remember { mutableStateOf(false) }

    val dateFormat = remember { SimpleDateFormat("MMM dd, yyyy • HH:mm", Locale.getDefault()) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Trash & Recovery", fontWeight = FontWeight.Bold, color = AlphaTextPrimary) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(imageVector = Icons.Default.ArrowBack, contentDescription = "Back", tint = AlphaTextPrimary)
                    }
                },
                actions = {
                    if (trashConversations.isNotEmpty() || trashMemories.isNotEmpty()) {
                        TextButton(onClick = { showEmptyTrashDialog = true }) {
                            Text("Empty Trash", color = AlphaError, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = AlphaSurface)
            )
        },
        containerColor = AlphaBlack
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            TabRow(
                selectedTabIndex = selectedTab,
                containerColor = AlphaSurface,
                contentColor = AlphaElectricBlue
            ) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("Chats (${trashConversations.size})", fontWeight = FontWeight.Medium) }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("Memories (${trashMemories.size})", fontWeight = FontWeight.Medium) }
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp)
            ) {
                if (selectedTab == 0) {
                    if (trashConversations.isEmpty()) {
                        EmptyTrashView(message = "No deleted chats in trash")
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(trashConversations) { conv ->
                                TrashConversationCard(
                                    conversation = conv,
                                    dateFormat = dateFormat,
                                    onRestore = { chatViewModel.restoreConversation(conv.id) },
                                    onPermanentDelete = { itemToPermanentDelete = conv }
                                )
                            }
                        }
                    }
                } else {
                    if (trashMemories.isEmpty()) {
                        EmptyTrashView(message = "No deleted memories in trash")
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(trashMemories) { mem ->
                                TrashMemoryCard(
                                    memory = mem,
                                    dateFormat = dateFormat,
                                    onRestore = { chatViewModel.restoreMemory(mem.id) },
                                    onPermanentDelete = { itemToPermanentDelete = mem }
                                )
                            }
                        }
                    }
                }
            }
        }

        // Single Item Permanent Delete Dialog
        if (itemToPermanentDelete != null) {
            AlertDialog(
                onDismissRequest = { itemToPermanentDelete = null },
                title = { Text("Permanently Delete?", color = AlphaTextPrimary, fontWeight = FontWeight.Bold) },
                text = {
                    Text(
                        text = "This item will be permanently erased and cannot be recovered.",
                        color = AlphaTextSecondary
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            when (val item = itemToPermanentDelete) {
                                is ConversationEntity -> chatViewModel.permanentDeleteConversation(item.id)
                                is MemoryRecord -> chatViewModel.permanentDeleteMemory(item.id)
                            }
                            itemToPermanentDelete = null
                        }
                    ) {
                        Text("Delete Forever", color = AlphaError, fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { itemToPermanentDelete = null }) {
                        Text("Cancel", color = AlphaTextSecondary)
                    }
                },
                containerColor = AlphaSurface
            )
        }

        // Empty All Trash Dialog
        if (showEmptyTrashDialog) {
            AlertDialog(
                onDismissRequest = { showEmptyTrashDialog = false },
                title = { Text("Empty Entire Trash?", color = AlphaTextPrimary, fontWeight = FontWeight.Bold) },
                text = {
                    Text(
                        text = "All deleted conversations and memories currently in Trash will be permanently erased. This cannot be undone.",
                        color = AlphaTextSecondary
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            trashConversations.forEach { chatViewModel.permanentDeleteConversation(it.id) }
                            trashMemories.forEach { chatViewModel.permanentDeleteMemory(it.id) }
                            showEmptyTrashDialog = false
                        }
                    ) {
                        Text("Empty Trash", color = AlphaError, fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showEmptyTrashDialog = false }) {
                        Text("Cancel", color = AlphaTextSecondary)
                    }
                },
                containerColor = AlphaSurface
            )
        }
    }
}

@Composable
fun EmptyTrashView(message: String) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.Default.DeleteOutline,
            contentDescription = null,
            tint = AlphaTextSecondary,
            modifier = Modifier.size(52.dp)
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(text = message, color = AlphaTextSecondary, fontSize = 14.sp)
    }
}

@Composable
fun TrashConversationCard(
    conversation: ConversationEntity,
    dateFormat: SimpleDateFormat,
    onRestore: () -> Unit,
    onPermanentDelete: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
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
                tint = AlphaTextSecondary,
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = conversation.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = AlphaTextPrimary,
                    maxLines = 1
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "Deleted • ${conversation.deletedAt?.let { dateFormat.format(Date(it)) } ?: "Recently"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = AlphaTextSecondary,
                    fontSize = 11.sp
                )
            }
            IconButton(onClick = onRestore) {
                Icon(imageVector = Icons.Default.Restore, contentDescription = "Restore", tint = AlphaElectricBlueLight)
            }
            IconButton(onClick = onPermanentDelete) {
                Icon(imageVector = Icons.Default.DeleteForever, contentDescription = "Delete Forever", tint = AlphaError)
            }
        }
    }
}

@Composable
fun TrashMemoryCard(
    memory: MemoryRecord,
    dateFormat: SimpleDateFormat,
    onRestore: () -> Unit,
    onPermanentDelete: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = AlphaSurface
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Psychology,
                contentDescription = null,
                tint = AlphaTextSecondary,
                modifier = Modifier.size(22.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = memory.content,
                    style = MaterialTheme.typography.bodyMedium,
                    color = AlphaTextPrimary,
                    fontSize = 13.sp
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "Deleted • ${memory.deletedAt?.let { dateFormat.format(Date(it)) } ?: "Recently"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = AlphaTextSecondary,
                    fontSize = 11.sp
                )
            }
            IconButton(onClick = onRestore) {
                Icon(imageVector = Icons.Default.Restore, contentDescription = "Restore", tint = AlphaElectricBlueLight)
            }
            IconButton(onClick = onPermanentDelete) {
                Icon(imageVector = Icons.Default.DeleteForever, contentDescription = "Delete Forever", tint = AlphaError)
            }
        }
    }
}
