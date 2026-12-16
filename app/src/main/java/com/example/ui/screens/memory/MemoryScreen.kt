package com.example.ui.screens.memory

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import com.example.data.repository.MemoryRepository
import com.example.model.MemoryRecord
import com.example.ui.theme.*
import com.example.viewmodel.ChatViewModel
import java.text.SimpleDateFormat
import java.util.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryScreen(
    chatViewModel: ChatViewModel,
    onOpenTrash: () -> Unit,
    onBack: () -> Unit
) {
    BackHandler { onBack() }

    val context = LocalContext.current
    val memories by chatViewModel.memories.collectAsState()
    val preferredName by chatViewModel.preferredName.collectAsState()
    val syncState by chatViewModel.memorySyncState.collectAsState()
    val currentUserId by chatViewModel.userId.collectAsState()

    var nameInput by remember(preferredName) { mutableStateOf(preferredName) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedCategoryFilter by remember { mutableStateOf("all") }
    var showAddDialog by remember { mutableStateOf(false) }
    var newMemoryContent by remember { mutableStateOf("") }
    var newMemoryCategory by remember { mutableStateOf("preference") }
    var memoryToEdit by remember { mutableStateOf<MemoryRecord?>(null) }
    var editMemoryContent by remember { mutableStateOf("") }
    var editMemoryCategory by remember { mutableStateOf("preference") }

    val categories = listOf("preference", "project", "learning", "fact", "summary", "personal")
    val filterTabs = listOf("all") + categories

    val filteredMemories = remember(memories, searchQuery, selectedCategoryFilter) {
        memories.filter { mem ->
            val matchesCat = selectedCategoryFilter == "all" || mem.category.equals(selectedCategoryFilter, ignoreCase = true)
            val matchesQuery = searchQuery.isBlank() ||
                mem.content.contains(searchQuery, ignoreCase = true) ||
                mem.category.contains(searchQuery, ignoreCase = true) ||
                mem.key.contains(searchQuery, ignoreCase = true)
            matchesCat && matchesQuery
        }
    }

    val dateFormat = remember { SimpleDateFormat("MMM dd, yyyy", Locale.getDefault()) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Smart Memory", fontWeight = FontWeight.Bold, color = AlphaTextPrimary) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(imageVector = Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = AlphaTextPrimary)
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
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                val isSignedIn = currentUserId != "local_user_1"
                val syncLabel = when (val st = syncState) {
                    com.example.data.repository.MemorySyncState.LocalOnly ->
                        if (isSignedIn) "Ready to sync with cloud" else "Local offline storage (Sign in for cloud sync)"
                    com.example.data.repository.MemorySyncState.Syncing ->
                        "Syncing authorized memories with Firestore..."
                    is com.example.data.repository.MemorySyncState.Synced ->
                        "Cloud Synced (${SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date(st.lastSyncedAtMillis))})"
                    is com.example.data.repository.MemorySyncState.PendingOffline ->
                        "Offline queued: ${st.reason}"
                    is com.example.data.repository.MemorySyncState.Error ->
                        "Sync issue: ${st.message}"
                }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = AlphaSurfaceVariant
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (isSignedIn) Icons.Default.CloudDone else Icons.Default.CloudOff,
                            contentDescription = "Sync Status",
                            tint = if (isSignedIn) AlphaGold else AlphaTextSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = syncLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = AlphaTextPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        if (isSignedIn) {
                            TextButton(
                                onClick = { chatViewModel.syncMemoriesNow() },
                                enabled = syncState !is com.example.data.repository.MemorySyncState.Syncing
                            ) {
                                Text("Sync", color = AlphaGold, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
            // Preferred Name Section
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = AlphaSurface
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(imageVector = Icons.Default.Badge, contentDescription = null, tint = AlphaElectricBlue, modifier = Modifier.size(22.dp))
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "Preferred Name",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = AlphaTextPrimary
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Alpha AI remembers what to call you across chats (e.g. \"From now on, call me Jani\").",
                            style = MaterialTheme.typography.bodySmall,
                            color = AlphaTextSecondary
                        )
                        Spacer(modifier = Modifier.height(12.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = nameInput,
                                onValueChange = { nameInput = it },
                                placeholder = { Text("Enter your preferred name", color = AlphaTextSecondary, fontSize = 14.sp) },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp),
                                singleLine = true,
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = AlphaElectricBlue,
                                    unfocusedBorderColor = AlphaOutline,
                                    focusedContainerColor = AlphaBlack,
                                    unfocusedContainerColor = AlphaBlack,
                                    focusedTextColor = AlphaTextPrimary,
                                    unfocusedTextColor = AlphaTextPrimary
                                )
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Button(
                                onClick = { chatViewModel.setPreferredName(nameInput) },
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = AlphaGold,
                                    contentColor = AlphaDeepBlack
                                )
                            ) {
                                Text("Save", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }

            // Search & Filter Section
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Search saved memories...", color = AlphaTextSecondary, fontSize = 14.sp) },
                        leadingIcon = {
                            Icon(imageVector = Icons.Default.Search, contentDescription = null, tint = AlphaGold)
                        },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(
                                    onClick = { searchQuery = "" },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Icon(imageVector = Icons.Default.Close, contentDescription = "Clear Search", tint = AlphaTextSecondary)
                                }
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("memory_search_input"),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AlphaGold,
                            unfocusedBorderColor = AlphaHairline,
                            focusedContainerColor = AlphaSurface,
                            unfocusedContainerColor = AlphaSurface,
                            focusedTextColor = AlphaTextPrimary,
                            unfocusedTextColor = AlphaTextPrimary
                        )
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        filterTabs.forEach { cat ->
                            val selected = selectedCategoryFilter == cat
                            FilterChip(
                                selected = selected,
                                onClick = { selectedCategoryFilter = cat },
                                label = {
                                    Text(
                                        text = if (cat == "all") "All (${memories.size})" else cat.replaceFirstChar { it.uppercase() },
                                        fontSize = 12.sp
                                    )
                                }
                            )
                        }
                    }
                }
            }

            // Memories List Header & Add Button
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "ACTIVE MEMORIES (${filteredMemories.size})",
                            style = MaterialTheme.typography.labelMedium,
                            color = AlphaElectricBlue,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "View, search, edit, or delete saved preferences & projects",
                            style = MaterialTheme.typography.bodySmall,
                            color = AlphaTextSecondary,
                            fontSize = 11.sp
                        )
                    }

                    FilledTonalButton(
                        onClick = { showAddDialog = true },
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = AlphaSurfaceVariant,
                            contentColor = AlphaElectricBlueLight
                        )
                    ) {
                        Icon(imageVector = Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Add Memory", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            if (filteredMemories.isEmpty()) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = AlphaSurface
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(imageVector = Icons.Default.Psychology, contentDescription = null, tint = AlphaTextSecondary, modifier = Modifier.size(44.dp))
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = if (memories.isEmpty()) "No Memories Stored Yet" else "No Matching Memories",
                                style = MaterialTheme.typography.bodyLarge,
                                color = AlphaTextPrimary,
                                fontWeight = FontWeight.Medium
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = if (memories.isEmpty()) {
                                    "Tell Alpha AI to remember things in chat, like \"Remember I love Kotlin\" or \"Call me Jani\"."
                                } else {
                                    "Try clearing your search filter to see all ${memories.size} stored memories."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = AlphaTextSecondary,
                                fontSize = 12.sp,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                            )
                        }
                    }
                }
            } else {
                items(filteredMemories, key = { it.id }) { memory ->
                    MemoryItemCard(
                        memory = memory,
                        dateFormat = dateFormat,
                        onEdit = {
                            memoryToEdit = memory
                            editMemoryContent = memory.content
                            editMemoryCategory = memory.category
                        },
                        onDelete = { chatViewModel.softDeleteMemory(memory.id) }
                    )
                }
            }

            item {
                Spacer(modifier = Modifier.height(16.dp))
                OutlinedButton(
                    onClick = onOpenTrash,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = AlphaElectricBlueLight)
                ) {
                    Icon(imageVector = Icons.Default.RestoreFromTrash, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("View Deleted Items in Trash & Recovery")
                }
            }
        }
    }

    if (showAddDialog) {
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            title = { Text("Add Smart Memory", color = AlphaTextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Category:", color = AlphaTextSecondary, fontSize = 12.sp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        categories.forEach { cat ->
                            FilterChip(
                                selected = newMemoryCategory == cat,
                                onClick = { newMemoryCategory = cat },
                                label = { Text(cat, fontSize = 11.sp) }
                            )
                        }
                    }
                    Text("Enter a fact, preference, or project for Alpha AI to remember:", color = AlphaTextSecondary, fontSize = 13.sp)
                    OutlinedTextField(
                        value = newMemoryContent,
                        onValueChange = { newMemoryContent = it },
                        placeholder = { Text("e.g., Building an Android app in Kotlin", color = AlphaTextSecondary) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp),
                        maxLines = 3
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val cleaned = newMemoryContent.trim()
                        if (cleaned.isNotBlank()) {
                            if (MemoryRepository.containsSensitiveData(cleaned)) {
                                Toast.makeText(
                                    context,
                                    "Passwords, OTPs, card numbers, and private keys are never saved to Smart Memory.",
                                    Toast.LENGTH_LONG
                                ).show()
                                return@TextButton
                            }
                            val normHash = MemoryRepository.normalizeForComparison(cleaned).hashCode().toUInt().toString(16)
                            val key = "mem_${newMemoryCategory}_$normHash"
                            chatViewModel.saveMemory(key, newMemoryCategory, cleaned)
                            newMemoryContent = ""
                            showAddDialog = false
                        }
                    }
                ) {
                    Text("Save", color = AlphaElectricBlueLight, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) {
                    Text("Cancel", color = AlphaTextSecondary)
                }
            },
            containerColor = AlphaSurface
        )
    }

    if (memoryToEdit != null) {
        AlertDialog(
            onDismissRequest = { memoryToEdit = null },
            title = { Text("Edit Memory", color = AlphaTextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Category:", color = AlphaTextSecondary, fontSize = 12.sp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        categories.forEach { cat ->
                            FilterChip(
                                selected = editMemoryCategory == cat,
                                onClick = { editMemoryCategory = cat },
                                label = { Text(cat, fontSize = 11.sp) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = editMemoryContent,
                        onValueChange = { editMemoryContent = it },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp),
                        maxLines = 4
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val target = memoryToEdit
                        val cleaned = editMemoryContent.trim()
                        if (target != null && cleaned.isNotBlank()) {
                            if (MemoryRepository.containsSensitiveData(cleaned)) {
                                Toast.makeText(
                                    context,
                                    "Passwords, OTPs, card numbers, and private keys cannot be stored in Smart Memory.",
                                    Toast.LENGTH_LONG
                                ).show()
                                return@TextButton
                            }
                            chatViewModel.updateMemory(target.id, editMemoryCategory, cleaned)
                            memoryToEdit = null
                        }
                    }
                ) {
                    Text("Update", color = AlphaGold, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { memoryToEdit = null }) {
                    Text("Cancel", color = AlphaTextSecondary)
                }
            },
            containerColor = AlphaSurface
        )
    }
}

@Composable
fun MemoryItemCard(
    memory: MemoryRecord,
    dateFormat: SimpleDateFormat,
    onEdit: () -> Unit = {},
    onDelete: () -> Unit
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
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(AlphaSurfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = when (memory.category) {
                        "preferred_name" -> Icons.Default.Badge
                        "project" -> Icons.Default.WorkOutline
                        "fact" -> Icons.Default.Lightbulb
                        "learning" -> Icons.Default.School
                        else -> Icons.Default.Bookmark
                    },
                    contentDescription = null,
                    tint = AlphaElectricBlue,
                    modifier = Modifier.size(18.dp)
                )
            }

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
                    text = "${memory.category} • ${dateFormat.format(Date(memory.createdAt))}",
                    style = MaterialTheme.typography.bodySmall,
                    color = AlphaTextSecondary,
                    fontSize = 11.sp
                )
            }

            IconButton(onClick = onEdit) {
                Icon(
                    imageVector = Icons.Default.Edit,
                    contentDescription = "Edit Memory",
                    tint = AlphaChampagneGold,
                    modifier = Modifier.size(18.dp)
                )
            }

            IconButton(onClick = onDelete) {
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
