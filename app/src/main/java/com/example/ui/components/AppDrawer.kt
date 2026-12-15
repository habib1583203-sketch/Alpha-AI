package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.ConversationEntity
import com.example.model.UserProfile
import com.example.ui.theme.*

@Composable
fun AppDrawer(
    userProfile: UserProfile,
    conversations: List<ConversationEntity>,
    currentConversationId: String?,
    onSelectConversation: (String) -> Unit,
    onNewChat: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenProfile: () -> Unit,
    onOpenMemory: () -> Unit = {},
    onOpenCreator: () -> Unit = {},
    onLogout: () -> Unit,
    onCloseDrawer: () -> Unit
) {
    ModalDrawerSheet(
        drawerContainerColor = AlphaSurface,
        drawerContentColor = AlphaTextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .width(300.dp)
                .background(AlphaSurface)
                .padding(16.dp)
        ) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(AlphaSurfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = null,
                        tint = AlphaElectricBlue,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Alpha AI",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = AlphaTextPrimary
                    )
                    Text(
                        text = if (userProfile.isAuthenticated) userProfile.email else "Local Session",
                        style = MaterialTheme.typography.bodySmall,
                        color = AlphaTextSecondary,
                        maxLines = 1
                    )
                }
                IconButton(onClick = onCloseDrawer) {
                    Icon(imageVector = Icons.Default.Close, contentDescription = "Close Drawer", tint = AlphaTextSecondary)
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // New Chat Button
            Button(
                onClick = {
                    onNewChat()
                    onCloseDrawer()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = AlphaElectricBlue)
            ) {
                Icon(imageVector = Icons.Default.Add, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(text = "New Chat", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Navigation items
            DrawerMenuItem(icon = Icons.Default.History, label = "Chat History") {
                onOpenHistory()
                onCloseDrawer()
            }
            DrawerMenuItem(icon = Icons.Default.Search, label = "Search Chats") {
                onOpenSearch()
                onCloseDrawer()
            }
            DrawerMenuItem(icon = Icons.Default.Psychology, label = "Smart Memory") {
                onOpenMemory()
                onCloseDrawer()
            }
            DrawerMenuItem(icon = Icons.Default.Verified, label = "Creator Profile") {
                onOpenCreator()
                onCloseDrawer()
            }
            DrawerMenuItem(icon = Icons.Default.Settings, label = "Settings") {
                onOpenSettings()
                onCloseDrawer()
            }
            DrawerMenuItem(icon = Icons.Default.Person, label = "Profile & Account") {
                onOpenProfile()
                onCloseDrawer()
            }

            Spacer(modifier = Modifier.height(8.dp))
            Divider(color = AlphaOutline, thickness = 1.dp)
            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = "RECENT CONVERSATIONS",
                style = MaterialTheme.typography.labelSmall,
                color = AlphaTextSecondary,
                modifier = Modifier.padding(vertical = 8.dp)
            )

            // Recent Conversations List
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                items(conversations.take(15)) { conv ->
                    val isSelected = conv.id == currentConversationId
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                onSelectConversation(conv.id)
                                onCloseDrawer()
                            },
                        color = if (isSelected) AlphaSurfaceVariant else Color.Transparent
                    ) {
                        Row(
                            modifier = Modifier
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.ChatBubbleOutline,
                                contentDescription = null,
                                tint = if (isSelected) AlphaElectricBlue else AlphaTextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = conv.title,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (isSelected) AlphaTextPrimary else AlphaTextSecondary,
                                maxLines = 1,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Divider(color = AlphaOutline, thickness = 1.dp)
            Spacer(modifier = Modifier.height(8.dp))

            // Footer / Logout
            if (userProfile.isAuthenticated) {
                TextButton(
                    onClick = {
                        onLogout()
                        onCloseDrawer()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(imageVector = Icons.Default.Logout, contentDescription = null, tint = AlphaError, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(text = "Sign Out", color = AlphaError)
                }
            } else {
                Text(
                    text = "Alpha AI v1.0 • Phase 1 Foundation",
                    style = MaterialTheme.typography.labelSmall,
                    color = AlphaTextSecondary,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                )
            }
        }
    }
}

@Composable
fun DrawerMenuItem(icon: ImageVector, label: String, onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
        color = Color.Transparent
    ) {
        Row(
            modifier = Modifier
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = AlphaElectricBlue, modifier = Modifier.size(20.dp))
            Spacer(modifier = Modifier.width(12.dp))
            Text(text = label, style = MaterialTheme.typography.bodyMedium, color = AlphaTextPrimary, fontWeight = FontWeight.Medium)
        }
    }
}
