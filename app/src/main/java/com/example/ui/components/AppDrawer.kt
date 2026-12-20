package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.ConversationEntity
import com.example.model.UserProfile
import com.example.ui.screens.chat.AlphaBrandMark
import com.example.ui.theme.*

@Composable
fun AppDrawer(
    userProfile: UserProfile,
    conversations: List<ConversationEntity>,
    currentConversationId: String?,
    onSelectConversation: (String) -> Unit,
    onNewChat: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenImagesAndFiles: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenProfile: () -> Unit,
    onOpenStudentMode: () -> Unit = {},
    onOpenQrScanner: () -> Unit = {},
    onLogout: () -> Unit,
    onCloseDrawer: () -> Unit
) {
    ModalDrawerSheet(
        drawerContainerColor = AlphaCharcoal,
        drawerContentColor = AlphaSoftWhite
    ) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .width(300.dp)
                .background(AlphaCharcoal)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            // Drawer Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AlphaBrandMark(sizeDp = 34, accentColor = AlphaGold)
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Alpha AI",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = AlphaSoftWhite
                    )
                    Text(
                        text = if (userProfile.isAuthenticated) userProfile.email else "Local Session",
                        style = MaterialTheme.typography.bodySmall,
                        color = AlphaGray,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = onCloseDrawer,
                    modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close Menu",
                        tint = AlphaGray
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                DrawerMenuItem(
                    icon = Icons.Default.Add,
                    label = "New Chat",
                    tag = "drawer_new_chat",
                    highlightAccent = true
                ) {
                    onNewChat()
                    onCloseDrawer()
                }
                DrawerMenuItem(
                    icon = Icons.Default.School,
                    label = "Student Mode",
                    tag = "drawer_student_mode",
                    highlightAccent = true
                ) {
                    onOpenStudentMode()
                    onCloseDrawer()
                }
                DrawerMenuItem(
                    icon = Icons.Default.Search,
                    label = "Search Chats",
                    tag = "drawer_search_chats"
                ) {
                    onOpenSearch()
                    onCloseDrawer()
                }
                DrawerMenuItem(
                    icon = Icons.Default.History,
                    label = "Chat History",
                    tag = "drawer_chat_history"
                ) {
                    onOpenHistory()
                    onCloseDrawer()
                }
                DrawerMenuItem(
                    icon = Icons.Default.PermMedia,
                    label = "Images & Files",
                    tag = "drawer_images_files"
                ) {
                    onOpenImagesAndFiles()
                    onCloseDrawer()
                }
                DrawerMenuItem(
                    icon = Icons.Default.QrCodeScanner,
                    label = "QR & Barcode Scanner",
                    tag = "drawer_qr_scanner"
                ) {
                    onOpenQrScanner()
                    onCloseDrawer()
                }
                DrawerMenuItem(
                    icon = Icons.Default.Settings,
                    label = "Settings",
                    tag = "drawer_settings"
                ) {
                    onOpenSettings()
                    onCloseDrawer()
                }
                DrawerMenuItem(
                    icon = Icons.Default.Person,
                    label = "Profile",
                    tag = "drawer_profile"
                ) {
                    onOpenProfile()
                    onCloseDrawer()
                }

                Spacer(modifier = Modifier.height(8.dp))
                HorizontalDivider(color = AlphaHairline, thickness = 1.dp)
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "RECENT CHATS",
                    style = MaterialTheme.typography.labelSmall,
                    color = AlphaGray,
                    letterSpacing = 0.8.sp,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )

                conversations.take(15).forEach { conv ->
                    val isSelected = conv.id == currentConversationId
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                onSelectConversation(conv.id)
                                onCloseDrawer()
                            },
                        color = if (isSelected) AlphaCharcoalElevated else Color.Transparent,
                        border = if (isSelected) BorderStroke(1.dp, AlphaGold.copy(alpha = 0.35f)) else null
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Default.ChatBubbleOutline,
                                contentDescription = null,
                                tint = if (isSelected) AlphaGold else AlphaGray,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = conv.title,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (isSelected) AlphaSoftWhite else AlphaGray,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            HorizontalDivider(color = AlphaHairline, thickness = 1.dp)
            Spacer(modifier = Modifier.height(4.dp))

            if (userProfile.isAuthenticated) {
                TextButton(
                    onClick = {
                        onLogout()
                        onCloseDrawer()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Logout,
                        contentDescription = null,
                        tint = AlphaError,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(text = "Sign Out", color = AlphaError)
                }
            } else {
                Text(
                    text = "Alpha AI • v1.0.0",
                    style = MaterialTheme.typography.labelSmall,
                    color = AlphaGray,
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(vertical = 4.dp)
                )
            }
        }
    }
}

@Composable
fun DrawerMenuItem(
    icon: ImageVector,
    label: String,
    tag: String = "",
    highlightAccent: Boolean = false,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .then(if (tag.isNotBlank()) Modifier.testTag(tag) else Modifier)
            .clickable(onClick = onClick),
        color = if (highlightAccent) AlphaDeepBlack else Color.Transparent,
        border = if (highlightAccent) BorderStroke(1.dp, AlphaGold.copy(alpha = 0.4f)) else null
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (highlightAccent) AlphaGold else AlphaChampagneGold,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = AlphaSoftWhite,
                fontWeight = if (highlightAccent) FontWeight.SemiBold else FontWeight.Medium
            )
        }
    }
}
