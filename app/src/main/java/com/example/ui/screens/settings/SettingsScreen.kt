package com.example.ui.screens.settings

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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.AppSettings
import com.example.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    onUpdateLanguage: (String, String) -> Unit,
    onToggleAlwaysShowTranslation: (Boolean) -> Unit,
    onToggleDataSaving: (Boolean) -> Unit,
    onToggleNotifications: (Boolean) -> Unit,
    onOpenLiveVoice: () -> Unit,
    onOpenProfile: () -> Unit,
    onBack: () -> Unit
) {
    var showLanguageDialog by remember { mutableStateOf(false) }

    val languages = listOf(
        Triple("English (US)", "en-US", "English"),
        Triple("Urdu (اردو)", "ur-PK", "اردو"),
        Triple("Pashto (پښتو)", "ps-AF", "پښتو"),
        Triple("Arabic (العربية)", "ar-SA", "العربية"),
        Triple("Hindi (हिन्दी)", "hi-IN", "हिन्दी"),
        Triple("Spanish (Español)", "es-ES", "Español"),
        Triple("French (Français)", "fr-FR", "Français"),
        Triple("Mandarin Chinese (中文)", "zh-CN", "中文")
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings", fontWeight = FontWeight.Bold, color = AlphaTextPrimary) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(imageVector = Icons.Default.ArrowBack, contentDescription = "Back", tint = AlphaTextPrimary)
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
                SettingsCategoryHeader(title = "Account & Profile")
                SettingsItem(
                    icon = Icons.Default.Person,
                    title = "Profile & Account Management",
                    subtitle = "Manage your Google sign-in and sync state",
                    onClick = onOpenProfile
                )
            }

            item {
                SettingsCategoryHeader(title = "Voice & Live Conversation")
                SettingsItem(
                    icon = Icons.Default.Mic,
                    title = "Start Live Voice Conversation",
                    subtitle = "Real-time two-way spoken call with Alpha AI",
                    onClick = onOpenLiveVoice
                )
            }

            item {
                SettingsCategoryHeader(title = "Language & Translation")
                SettingsItem(
                    icon = Icons.Default.Language,
                    title = "Response Language",
                    subtitle = settings.language,
                    onClick = { showLanguageDialog = true }
                )
                SettingsSwitchItem(
                    icon = Icons.Default.Translate,
                    title = "Always Show Translation",
                    subtitle = "Display live translations beneath responses",
                    checked = settings.alwaysShowTranslation,
                    onCheckedChange = onToggleAlwaysShowTranslation
                )
            }

            item {
                SettingsCategoryHeader(title = "Preferences & Privacy")
                SettingsSwitchItem(
                    icon = Icons.Default.DataUsage,
                    title = "Data Saving Mode",
                    subtitle = "Reduce network bandwidth for low-speed connections",
                    checked = settings.dataSaving,
                    onCheckedChange = onToggleDataSaving
                )
                SettingsSwitchItem(
                    icon = Icons.Default.Notifications,
                    title = "Notifications",
                    subtitle = "Receive assistant updates and alerts",
                    checked = settings.notificationsEnabled,
                    onCheckedChange = onToggleNotifications
                )
            }

            item {
                SettingsCategoryHeader(title = "About Alpha AI")
                SettingsItem(
                    icon = Icons.Default.Info,
                    title = "Version & Architecture",
                    subtitle = "Alpha AI v1.0 • Phase 3 Voice & Multilingual",
                    onClick = { }
                )
            }
        }
    }

    if (showLanguageDialog) {
        AlertDialog(
            onDismissRequest = { showLanguageDialog = false },
            title = { Text("Select Language", color = AlphaTextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                LazyColumn {
                    items(languages) { (name, code, _) ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onUpdateLanguage(name, code)
                                    showLanguageDialog = false
                                },
                            color = if (settings.language == name) AlphaSurfaceVariant else Color.Transparent
                        ) {
                            Text(
                                text = name,
                                color = if (settings.language == name) AlphaElectricBlue else AlphaTextPrimary,
                                modifier = Modifier.padding(16.dp),
                                fontSize = 16.sp
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showLanguageDialog = false }) {
                    Text("Close", color = AlphaElectricBlue)
                }
            },
            containerColor = AlphaSurface
        )
    }
}

@Composable
fun SettingsCategoryHeader(title: String) {
    Text(
        text = title.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = AlphaElectricBlue,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp)
    )
}

@Composable
fun SettingsItem(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        color = AlphaSurface
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = AlphaElectricBlue, modifier = Modifier.size(24.dp))
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = AlphaTextPrimary)
                Spacer(modifier = Modifier.height(2.dp))
                Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = AlphaTextSecondary)
            }
            Icon(imageVector = Icons.Default.ChevronRight, contentDescription = null, tint = AlphaTextSecondary)
        }
    }
}

@Composable
fun SettingsSwitchItem(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp)),
        color = AlphaSurface
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = AlphaElectricBlue, modifier = Modifier.size(24.dp))
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = AlphaTextPrimary)
                Spacer(modifier = Modifier.height(2.dp))
                Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = AlphaTextSecondary)
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = AlphaElectricBlue)
            )
        }
    }
}
