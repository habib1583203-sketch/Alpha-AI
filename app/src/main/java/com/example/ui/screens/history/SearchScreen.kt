package com.example.ui.screens.history

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.ConversationEntity
import com.example.data.local.StudyNoteEntity
import com.example.model.MemoryRecord
import com.example.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    searchQuery: String,
    searchResults: List<ConversationEntity>,
    onSearchQueryChanged: (String) -> Unit,
    onSelectConversation: (String) -> Unit,
    onBack: () -> Unit,
    matchingMemories: List<MemoryRecord> = emptyList(),
    matchingNotes: List<StudyNoteEntity> = emptyList(),
    onOpenMemories: () -> Unit = {},
    onOpenNotes: () -> Unit = {}
) {
    BackHandler { onBack() }

    val hasAnyResults = searchResults.isNotEmpty() || matchingMemories.isNotEmpty() || matchingNotes.isNotEmpty()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = onSearchQueryChanged,
                        placeholder = {
                            Text(
                                "Search chats, memories & notes...",
                                color = AlphaTextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(end = 16.dp)
                            .testTag("unified_search_input"),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AlphaGold,
                            unfocusedBorderColor = AlphaOutline,
                            focusedContainerColor = AlphaSurface,
                            unfocusedContainerColor = AlphaSurface,
                            focusedTextColor = AlphaTextPrimary,
                            unfocusedTextColor = AlphaTextPrimary
                        )
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = AlphaTextPrimary
                        )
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
            if (!hasAnyResults) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = null,
                        tint = AlphaTextSecondary,
                        modifier = Modifier.size(48.dp)
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = if (searchQuery.isBlank()) {
                            "Type to search chats, messages, saved memories, and study notes offline"
                        } else {
                            "No matching chats, memories, or study notes found"
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        color = AlphaTextSecondary
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp)
                        .testTag("unified_search_results"),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (searchResults.isNotEmpty()) {
                        item {
                            Text(
                                text = "CONVERSATIONS & MESSAGES (${searchResults.size})",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = AlphaGold,
                                modifier = Modifier.padding(vertical = 4.dp)
                            )
                        }
                        items(searchResults, key = { "conv_${it.id}" }) { conv ->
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
                                        .padding(16.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ChatBubbleOutline,
                                        contentDescription = null,
                                        tint = AlphaElectricBlue,
                                        modifier = Modifier.size(22.dp)
                                    )
                                    Spacer(modifier = Modifier.width(16.dp))
                                    Text(
                                        text = conv.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        color = AlphaTextPrimary,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Icon(
                                        imageVector = Icons.Default.ChevronRight,
                                        contentDescription = null,
                                        tint = AlphaTextSecondary
                                    )
                                }
                            }
                        }
                    }

                    if (matchingMemories.isNotEmpty()) {
                        item {
                            Text(
                                text = "SMART MEMORIES (${matchingMemories.size})",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = AlphaGold,
                                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
                            )
                        }
                        items(matchingMemories, key = { "mem_${it.id}" }) { mem ->
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { onOpenMemories() },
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
                                        tint = AlphaGold,
                                        modifier = Modifier.size(22.dp)
                                    )
                                    Spacer(modifier = Modifier.width(14.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = mem.category.uppercase(),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = AlphaGold,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = mem.content,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = AlphaTextPrimary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Icon(
                                        imageVector = Icons.Default.ChevronRight,
                                        contentDescription = null,
                                        tint = AlphaTextSecondary
                                    )
                                }
                            }
                        }
                    }

                    if (matchingNotes.isNotEmpty()) {
                        item {
                            Text(
                                text = "STUDY NOTES (${matchingNotes.size})",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = AlphaGold,
                                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
                            )
                        }
                        items(matchingNotes, key = { "note_${it.id}" }) { note ->
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { onOpenNotes() },
                                color = AlphaSurface
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.MenuBook,
                                        contentDescription = null,
                                        tint = AlphaGold,
                                        modifier = Modifier.size(22.dp)
                                    )
                                    Spacer(modifier = Modifier.width(14.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "${note.title} • ${note.subject}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = AlphaTextPrimary
                                        )
                                        Text(
                                            text = note.content.replace(Regex("\\s+"), " "),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = AlphaTextSecondary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Icon(
                                        imageVector = Icons.Default.ChevronRight,
                                        contentDescription = null,
                                        tint = AlphaTextSecondary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
