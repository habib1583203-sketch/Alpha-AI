package com.example.ui.screens.profile

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.data.remote.CloudBackupState
import com.example.data.repository.MemorySyncState
import com.example.model.UserProfile
import com.example.ui.theme.*
import com.example.viewmodel.AuthUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileScreen(
    userProfile: UserProfile,
    authUiState: AuthUiState = AuthUiState.Idle,
    memorySyncState: MemorySyncState = MemorySyncState.LocalOnly,
    cloudBackupState: CloudBackupState = CloudBackupState.LocalOnly,
    onSignIn: () -> Unit,
    onSyncMemories: () -> Unit = {},
    onBackupNotesAndChats: () -> Unit = {},
    onLogout: () -> Unit,
    onBack: () -> Unit
) {
    val isSigningIn = authUiState is AuthUiState.SigningIn
    val isSyncing = memorySyncState is MemorySyncState.Syncing
    val isBackingUp = cloudBackupState is CloudBackupState.Syncing

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Profile & Cloud Account", fontWeight = FontWeight.Bold, color = AlphaSoftWhite) },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("profile_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = AlphaSoftWhite
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = AlphaCharcoal)
            )
        },
        containerColor = AlphaDeepBlack
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Spacer(modifier = Modifier.height(4.dp))

            // User avatar (Google photo when authenticated, icon placeholder otherwise)
            Box(
                modifier = Modifier
                    .size(92.dp)
                    .clip(CircleShape)
                    .background(AlphaCharcoalElevated),
                contentAlignment = Alignment.Center
            ) {
                if (!userProfile.photoUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = userProfile.photoUrl,
                        contentDescription = "Google Profile Photo",
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(CircleShape),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Person,
                        contentDescription = "User Avatar",
                        tint = AlphaGold,
                        modifier = Modifier.size(50.dp)
                    )
                }
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = userProfile.displayName,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = AlphaSoftWhite
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = userProfile.email,
                    style = MaterialTheme.typography.bodyMedium,
                    color = AlphaGray
                )
            }

            if (authUiState is AuthUiState.Error) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = AlphaError.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, AlphaError.copy(alpha = 0.6f))
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.ErrorOutline,
                            contentDescription = "Authentication Error",
                            tint = AlphaError
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = authUiState.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = AlphaSoftWhite
                        )
                    }
                }
            } else if (authUiState is AuthUiState.Info) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = AlphaGold.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.4f))
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.VerifiedUser,
                            contentDescription = "Account Info",
                            tint = AlphaGold
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = authUiState.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = AlphaChampagneGold
                        )
                    }
                }
            }

            // Account status & strict data isolation card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = AlphaCharcoal,
                border = BorderStroke(1.dp, AlphaHairline)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "FIREBASE AUTHENTICATION & ISOLATION",
                        style = MaterialTheme.typography.labelMedium,
                        color = AlphaGold,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = userProfile.accountStatus,
                        style = MaterialTheme.typography.bodyMedium,
                        color = AlphaSoftWhite
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = if (userProfile.isAuthenticated) {
                            "Firebase UID: ${userProfile.id} • Cloud memory scoped strictly to /users/${userProfile.id}/memory."
                        } else {
                            "Local Storage ID: ${userProfile.id} • Offline Room storage active. Cloud sync starts after Google Sign-In."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = AlphaGray,
                        fontSize = 12.sp
                    )
                }
            }

            // Cloud Memory Sync card
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = AlphaCharcoalElevated,
                border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.28f))
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.CloudSync,
                            contentDescription = "Cloud Memory Sync",
                            tint = AlphaGold,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Cloud Memory Synchronization",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = AlphaSoftWhite
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    val syncStatusText = when (memorySyncState) {
                        MemorySyncState.LocalOnly -> "Local-only mode (memories saved on device in Room)."
                        MemorySyncState.Syncing -> "Synchronizing memories with Firebase Firestore..."
                        is MemorySyncState.Synced -> {
                            val timeStr = SimpleDateFormat("hh:mm a", Locale.getDefault())
                                .format(Date(memorySyncState.lastSyncedAtMillis))
                            "Synced with Firestore at $timeStr."
                        }
                        is MemorySyncState.PendingOffline -> memorySyncState.reason
                        is MemorySyncState.Error -> "Sync error: ${memorySyncState.message}"
                    }
                    Text(
                        text = syncStatusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = AlphaGray,
                        fontSize = 12.sp
                    )
                    if (userProfile.isAuthenticated) {
                        Spacer(modifier = Modifier.height(12.dp))
                        OutlinedButton(
                            onClick = onSyncMemories,
                            enabled = !isSyncing,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("sync_memories_button"),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.55f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = AlphaChampagneGold)
                        ) {
                            if (isSyncing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    color = AlphaGold,
                                    strokeWidth = 2.dp
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Syncing...")
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Sync,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Sync Memories with Cloud Now", fontWeight = FontWeight.SemiBold)
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        val backupStatusText = when (cloudBackupState) {
                            CloudBackupState.LocalOnly -> "Notes & chat backup: local-only (sign in with Google)."
                            CloudBackupState.Idle -> "Notes & chat backup ready (incremental Spark-plan sync)."
                            CloudBackupState.Syncing -> "Backing up notes & chat history..."
                            is CloudBackupState.Synced -> {
                                val t = SimpleDateFormat("hh:mm a", Locale.getDefault())
                                    .format(Date(cloudBackupState.lastSyncedAtMillis))
                                val base = "Backup synced at $t (${cloudBackupState.notesSynced} note(s), ${cloudBackupState.conversationsSynced} chat(s), ${cloudBackupState.messagesSynced} msg(s))."
                                val deferredParts = buildList {
                                    if (cloudBackupState.deferredConversations > 0) {
                                        add("${cloudBackupState.deferredConversations} chat(s)")
                                    }
                                    if (cloudBackupState.deferredMessages > 0) {
                                        add("${cloudBackupState.deferredMessages} msg(s)")
                                    }
                                }
                                val deferredSuffix = if (deferredParts.isNotEmpty()) {
                                    " Deferred to next sync: ${deferredParts.joinToString(", ")}."
                                } else ""
                                val warningSuffix = cloudBackupState.warningMessage
                                    ?.takeIf { it.isNotBlank() }
                                    ?.let { "\nNote: $it" }
                                    .orEmpty()
                                base + deferredSuffix + warningSuffix
                            }
                            is CloudBackupState.Offline -> cloudBackupState.reason
                            is CloudBackupState.Error -> "Backup error: ${cloudBackupState.message}"
                        }
                        Text(
                            text = backupStatusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = AlphaGray,
                            fontSize = 12.sp,
                            modifier = Modifier.testTag("cloud_backup_status_text")
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = onBackupNotesAndChats,
                            enabled = !isBackingUp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("backup_notes_chats_button"),
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.55f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = AlphaChampagneGold)
                        ) {
                            if (isBackingUp) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    color = AlphaGold,
                                    strokeWidth = 2.dp
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Backing up...")
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Backup,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Backup Notes & Chats", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            if (userProfile.isAuthenticated) {
                Button(
                    onClick = onLogout,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .testTag("profile_sign_out_button"),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AlphaError)
                ) {
                    Icon(imageVector = Icons.AutoMirrored.Filled.Logout, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(text = "Sign Out", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            } else {
                Button(
                    onClick = onSignIn,
                    enabled = !isSigningIn,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .testTag("profile_google_sign_in_button"),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AlphaGold,
                        contentColor = AlphaDeepBlack
                    )
                ) {
                    if (isSigningIn) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            color = AlphaDeepBlack,
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(text = "Signing in...", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    } else {
                        Icon(imageVector = Icons.AutoMirrored.Filled.Login, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = "Sign In with Google", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
