package com.example.ui.screens.settings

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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aistudio.alphaai.phrone.BuildConfig
import com.example.data.network.WorkerQuotaSnapshot
import com.example.model.AppSettings
import com.example.model.SmartPersonality
import com.example.model.SupportedLanguages
import com.example.ui.theme.*
import com.example.util.DeviceCompatibilityChecker

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    preferredName: String = "",
    onUpdateLanguage: (String, String) -> Unit,
    onToggleAutoDetectLanguage: (Boolean) -> Unit = {},
    onUpdateSecondaryTranslationLanguage: (String) -> Unit = {},
    onToggleAlwaysShowTranslation: (Boolean) -> Unit,
    onToggleDataSaving: (Boolean) -> Unit,
    onToggleNotifications: (Boolean) -> Unit,
    onToggleMemoryEnabled: (Boolean) -> Unit = {},
    onOpenLiveVoice: () -> Unit,
    onOpenProfile: () -> Unit,
    onOpenMemory: () -> Unit = {},
    onOpenTrash: () -> Unit = {},
    onOpenCreatorInfo: () -> Unit = {},
    showAdminPanelEntry: Boolean = false,
    isCheckingAdminRole: Boolean = false,
    adminVerificationDiagnostic: String? = null,
    onRetryAdminVerification: () -> Unit = {},
    onOpenAdminPanel: () -> Unit = {},
    onDeleteAllUserData: () -> Unit = {},
    onUpdatePreferredPersonality: (String) -> Unit = {},
    onTogglePollinationsImageGeneration: (Boolean) -> Unit = {},
    isNetworkOnline: Boolean = true,
    workerConfigured: Boolean = false,
    isUserSignedIn: Boolean = false,
    workerQuotaSnapshot: WorkerQuotaSnapshot = WorkerQuotaSnapshot(),
    onBack: () -> Unit
) {
    BackHandler { onBack() }
    val context = LocalContext.current
    val hardwareReport = remember(context) { DeviceCompatibilityChecker.inspect(context) }

    var showPreferredLanguageDialog by remember { mutableStateOf(false) }
    var showSecondaryLanguageDialog by remember { mutableStateOf(false) }
    var showPersonalityDialog by remember { mutableStateOf(false) }
    var showDeleteAllDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings", fontWeight = FontWeight.Bold, color = AlphaTextPrimary) },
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
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp)
                .testTag("settings_list"),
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
                SettingsCategoryHeader(title = "Personalization & Memory")
                SettingsSwitchItem(
                    icon = Icons.Default.Memory,
                    title = "Smart Memory Enabled",
                    subtitle = "Remember preferences and ongoing projects across chats",
                    checked = settings.memoryEnabled,
                    onCheckedChange = onToggleMemoryEnabled
                )
                Spacer(modifier = Modifier.height(8.dp))
                SettingsItem(
                    icon = Icons.Default.Psychology,
                    title = "Smart Memory & Preferred Name",
                    subtitle = if (preferredName.isNotBlank()) "Preferred Name: $preferredName • View, edit & delete memories" else "View, edit, or delete saved memories",
                    onClick = onOpenMemory
                )
                Spacer(modifier = Modifier.height(8.dp))
                val currentPersonality = settings.resolvedPreferredPersonality()
                SettingsItem(
                    icon = Icons.Default.Face,
                    title = "AI Personality Mode",
                    subtitle = "${currentPersonality.displayName} • ${currentPersonality.description}",
                    onClick = { showPersonalityDialog = true },
                    modifier = Modifier.testTag("item_ai_personality")
                )
                Spacer(modifier = Modifier.height(8.dp))
                SettingsItem(
                    icon = Icons.Default.DeleteSweep,
                    title = "Trash & Recovery",
                    subtitle = "Restore or permanently erase deleted chats and memories",
                    onClick = onOpenTrash
                )
            }

            item {
                SettingsCategoryHeader(title = "Creator Information")
                SettingsItem(
                    icon = Icons.Default.Verified,
                    title = "Creator Profile (Habibullah)",
                    subtitle = "Habibullah • Pakistan • Pashtun (Grade 10 CS)",
                    onClick = onOpenCreatorInfo
                )
            }

            item {
                SettingsCategoryHeader(title = "Voice & Live Conversation")
                SettingsItem(
                    icon = Icons.Default.Mic,
                    title = "Start Live Voice Conversation",
                    subtitle = "Multilingual two-way spoken call with Alpha AI",
                    onClick = onOpenLiveVoice
                )
            }

            item {
                SettingsCategoryHeader(title = "Language & Translation")
                SettingsSwitchItem(
                    icon = Icons.Default.AutoAwesome,
                    title = "Automatic Language Detection",
                    subtitle = "Detect incoming language automatically across 30+ languages",
                    checked = settings.autoDetectLanguage,
                    onCheckedChange = onToggleAutoDetectLanguage,
                    modifier = Modifier.testTag("switch_auto_detect_language")
                )
                Spacer(modifier = Modifier.height(8.dp))
                SettingsItem(
                    icon = Icons.Default.Language,
                    title = "Preferred Language",
                    subtitle = if (settings.preferredLanguage == SupportedLanguages.AUTO_OPTION) {
                        "Auto (Match user's language)"
                    } else {
                        settings.preferredLanguage
                    },
                    onClick = { showPreferredLanguageDialog = true },
                    modifier = Modifier.testTag("item_preferred_language")
                )
                Spacer(modifier = Modifier.height(8.dp))
                SettingsItem(
                    icon = Icons.Default.Subtitles,
                    title = "Secondary Translation Language",
                    subtitle = settings.secondaryTranslationLanguage.ifBlank {
                        "Optional (Not set — defaults to English/Urdu if needed)"
                    },
                    onClick = { showSecondaryLanguageDialog = true },
                    modifier = Modifier.testTag("item_secondary_translation_language")
                )
                Spacer(modifier = Modifier.height(8.dp))
                SettingsSwitchItem(
                    icon = Icons.Default.Translate,
                    title = "Always Show Translation",
                    subtitle = "Display original and translated response with language labels",
                    checked = settings.alwaysShowTranslation,
                    onCheckedChange = onToggleAlwaysShowTranslation,
                    modifier = Modifier.testTag("switch_always_show_translation")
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
                Spacer(modifier = Modifier.height(8.dp))
                SettingsSwitchItem(
                    icon = Icons.Default.Notifications,
                    title = "Notifications",
                    subtitle = "Receive assistant updates and alerts",
                    checked = settings.notificationsEnabled,
                    onCheckedChange = onToggleNotifications
                )
                Spacer(modifier = Modifier.height(8.dp))
                SettingsItem(
                    icon = Icons.Default.DeleteForever,
                    title = "Delete My Data",
                    subtitle = "Permanently wipe all conversations, messages, and memories",
                    onClick = { showDeleteAllDialog = true }
                )
            }

            item {
                SettingsCategoryHeader(title = "Image Generation (Optional)")
                SettingsSwitchItem(
                    icon = Icons.Default.Image,
                    title = "Pollinations Image Generation",
                    subtitle = "Optional free keyless text-to-image via image.pollinations.ai. Separate from Gemini text AI; no API key or billing. Public endpoint may enforce rate limits or temporary HTTP 402 cooldowns.",
                    checked = settings.pollinationsImageGenerationEnabled,
                    onCheckedChange = onTogglePollinationsImageGeneration,
                    modifier = Modifier.testTag("switch_pollinations_image_generation")
                )
            }

            item {
                SettingsCategoryHeader(title = "Offline & Device Readiness")
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .testTag("offline_diagnostics_card"),
                    color = AlphaSurface
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = if (isNetworkOnline) Icons.Default.CloudDone else Icons.Default.CloudOff,
                                contentDescription = null,
                                tint = AlphaGold,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = if (isNetworkOnline) "Mode: Online (Cloud AI + Live Web)" else "Mode: Offline Local Intelligence",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = AlphaTextPrimary
                                )
                                Text(
                                    text = hardwareReport.readinessLabel,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AlphaGold
                                )
                            }
                        }
                        Text(
                            text = "RAM: ${hardwareReport.totalRamMb} MB (Free: ${hardwareReport.availableRamMb} MB) • Storage Free: ${hardwareReport.freeStorageMb} MB • CPU Cores: ${hardwareReport.cpuCores} • 64-bit: ${if (hardwareReport.supports64Bit) "Yes" else "No"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = AlphaTextSecondary
                        )
                        Text(
                            text = hardwareReport.explanation,
                            style = MaterialTheme.typography.bodySmall,
                            color = AlphaTextSecondary
                        )
                        val proxyStatusText = when {
                            workerConfigured && isUserSignedIn ->
                                "Cloud Proxy: Active (Authenticated Firebase ID + App Check)"
                            workerConfigured ->
                                "Cloud Proxy: Configured (Sign in with Google to activate)"
                            else ->
                                "Cloud Proxy: Standalone Mode (Free keyless public search active)"
                        }
                        Text(
                            text = proxyStatusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = AlphaGold,
                            modifier = Modifier.testTag("worker_proxy_status_text")
                        )
                        val quotaParts = buildList {
                            workerQuotaSnapshot.searchRemaining?.let { add("Search: $it left") }
                            workerQuotaSnapshot.imageSearchRemaining?.let { add("Photo search: $it left") }
                        }
                        if (quotaParts.isNotEmpty()) {
                            Text(
                                text = "Daily Cloud Quota — ${quotaParts.joinToString(" • ")}",
                                style = MaterialTheme.typography.bodySmall,
                                color = AlphaTextSecondary,
                                modifier = Modifier.testTag("worker_quota_status_text")
                            )
                        }
                    }
                }
            }

            item {
                SettingsDeveloperSecuritySection(
                    showAdminPanelEntry = showAdminPanelEntry,
                    isCheckingAdminRole = isCheckingAdminRole,
                    adminVerificationDiagnostic = adminVerificationDiagnostic,
                    onRetryAdminVerification = onRetryAdminVerification,
                    onOpenAdminPanel = onOpenAdminPanel,
                    allowDebugTokenCard = BuildConfig.DEBUG
                )
            }

            item {
                SettingsCategoryHeader(title = "About Alpha AI")
                SettingsItem(
                    icon = Icons.Default.Info,
                    title = "Version & Architecture",
                    subtitle = "Alpha AI v1.0.0 • 30+ Languages, Memory, Web & Offline",
                    onClick = onOpenCreatorInfo
                )
            }
        }
    }

    if (showPreferredLanguageDialog) {
        var filterQuery by remember { mutableStateOf("") }
        val filtered = remember(filterQuery) {
            if (filterQuery.isBlank()) SupportedLanguages.ALL
            else SupportedLanguages.ALL.filter {
                it.displayName.contains(filterQuery, ignoreCase = true) ||
                    it.nativeName.contains(filterQuery, ignoreCase = true)
            }
        }
        AlertDialog(
            onDismissRequest = { showPreferredLanguageDialog = false },
            title = { Text("Preferred Language", color = AlphaTextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(modifier = Modifier.heightIn(max = 420.dp)) {
                    OutlinedTextField(
                        value = filterQuery,
                        onValueChange = { filterQuery = it },
                        placeholder = { Text("Search 30+ languages...", color = AlphaTextSecondary) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AlphaGold,
                            unfocusedBorderColor = AlphaHairline,
                            focusedTextColor = AlphaTextPrimary,
                            unfocusedTextColor = AlphaTextPrimary
                        )
                    )
                    LazyColumn {
                        if (filterQuery.isBlank()) {
                            item {
                                val isAuto = settings.preferredLanguage == SupportedLanguages.AUTO_OPTION
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            onUpdateLanguage(SupportedLanguages.AUTO_OPTION, "auto")
                                            showPreferredLanguageDialog = false
                                        },
                                    color = if (isAuto) AlphaSurfaceVariant else Color.Transparent
                                ) {
                                    Text(
                                        text = "Auto (Recommended — Match user language)",
                                        color = if (isAuto) AlphaGold else AlphaTextPrimary,
                                        fontWeight = if (isAuto) FontWeight.Bold else FontWeight.Normal,
                                        modifier = Modifier.padding(14.dp),
                                        fontSize = 15.sp
                                    )
                                }
                            }
                        }
                        items(filtered, key = { it.id }) { lang ->
                            val label = SupportedLanguages.formatLabel(lang)
                            val isSelected = settings.preferredLanguage == lang.displayName ||
                                settings.preferredLanguage == label
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onUpdateLanguage(lang.displayName, lang.speechTag)
                                        showPreferredLanguageDialog = false
                                    },
                                color = if (isSelected) AlphaSurfaceVariant else Color.Transparent
                            ) {
                                Text(
                                    text = label,
                                    color = if (isSelected) AlphaGold else AlphaTextPrimary,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                    modifier = Modifier.padding(14.dp),
                                    fontSize = 15.sp
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPreferredLanguageDialog = false }) {
                    Text("Close", color = AlphaGold)
                }
            },
            containerColor = AlphaSurface
        )
    }

    if (showSecondaryLanguageDialog) {
        var filterQuery by remember { mutableStateOf("") }
        val filtered = remember(filterQuery) {
            if (filterQuery.isBlank()) SupportedLanguages.ALL
            else SupportedLanguages.ALL.filter {
                it.displayName.contains(filterQuery, ignoreCase = true) ||
                    it.nativeName.contains(filterQuery, ignoreCase = true)
            }
        }
        AlertDialog(
            onDismissRequest = { showSecondaryLanguageDialog = false },
            title = { Text("Secondary Translation Language", color = AlphaTextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(modifier = Modifier.heightIn(max = 420.dp)) {
                    OutlinedTextField(
                        value = filterQuery,
                        onValueChange = { filterQuery = it },
                        placeholder = { Text("Search target language...", color = AlphaTextSecondary) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AlphaGold,
                            unfocusedBorderColor = AlphaHairline,
                            focusedTextColor = AlphaTextPrimary,
                            unfocusedTextColor = AlphaTextPrimary
                        )
                    )
                    LazyColumn {
                        if (filterQuery.isBlank()) {
                            item {
                                val isNone = settings.secondaryTranslationLanguage.isBlank()
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            onUpdateSecondaryTranslationLanguage(SupportedLanguages.OPTIONAL_NONE)
                                            showSecondaryLanguageDialog = false
                                        },
                                    color = if (isNone) AlphaSurfaceVariant else Color.Transparent
                                ) {
                                    Text(
                                        text = "None (Optional)",
                                        color = if (isNone) AlphaGold else AlphaTextPrimary,
                                        fontWeight = if (isNone) FontWeight.Bold else FontWeight.Normal,
                                        modifier = Modifier.padding(14.dp),
                                        fontSize = 15.sp
                                    )
                                }
                            }
                        }
                        items(filtered, key = { it.id }) { lang ->
                            val label = SupportedLanguages.formatLabel(lang)
                            val isSelected = settings.secondaryTranslationLanguage == lang.displayName ||
                                settings.secondaryTranslationLanguage == label
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onUpdateSecondaryTranslationLanguage(lang.displayName)
                                        showSecondaryLanguageDialog = false
                                    },
                                color = if (isSelected) AlphaSurfaceVariant else Color.Transparent
                            ) {
                                Text(
                                    text = label,
                                    color = if (isSelected) AlphaGold else AlphaTextPrimary,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                    modifier = Modifier.padding(14.dp),
                                    fontSize = 15.sp
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSecondaryLanguageDialog = false }) {
                    Text("Close", color = AlphaGold)
                }
            },
            containerColor = AlphaSurface
        )
    }

    if (showPersonalityDialog) {
        AlertDialog(
            onDismissRequest = { showPersonalityDialog = false },
            title = { Text("AI Personality Mode", color = AlphaTextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 380.dp)) {
                    items(SmartPersonality.selectableList, key = { it.id }) { personality ->
                        val isSelected = settings.resolvedPreferredPersonality() == personality
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onUpdatePreferredPersonality(personality.id)
                                    showPersonalityDialog = false
                                },
                            color = if (isSelected) AlphaSurfaceVariant else Color.Transparent
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = personality.displayName,
                                    color = if (isSelected) AlphaGold else AlphaTextPrimary,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                                    fontSize = 15.sp
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = personality.description,
                                    color = AlphaTextSecondary,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPersonalityDialog = false }) {
                    Text("Close", color = AlphaGold)
                }
            },
            containerColor = AlphaSurface
        )
    }

    if (showDeleteAllDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteAllDialog = false },
            title = { Text("Delete All User Data?", color = AlphaTextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    text = "This will irreversibly delete all your chat conversations, messages, and smart memories. This action cannot be undone.",
                    color = AlphaTextSecondary
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteAllUserData()
                        showDeleteAllDialog = false
                    }
                ) {
                    Text("Delete Everything", color = AlphaError, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteAllDialog = false }) {
                    Text("Cancel", color = AlphaTextPrimary)
                }
            },
            containerColor = AlphaSurface
        )
    }
}

internal fun isDebugTokenCardAllowed(allowDebugTokenCard: Boolean = BuildConfig.DEBUG): Boolean {
    return BuildConfig.DEBUG && allowDebugTokenCard
}

@Composable
internal fun SettingsDeveloperSecuritySection(
    showAdminPanelEntry: Boolean,
    isCheckingAdminRole: Boolean,
    adminVerificationDiagnostic: String?,
    onRetryAdminVerification: () -> Unit,
    onOpenAdminPanel: () -> Unit,
    allowDebugTokenCard: Boolean = BuildConfig.DEBUG
) {
    val showDebugCard = isDebugTokenCardAllowed(allowDebugTokenCard)
    val hasContent = showDebugCard ||
        showAdminPanelEntry ||
        isCheckingAdminRole ||
        !adminVerificationDiagnostic.isNullOrBlank()
    if (!hasContent) return

    Column(modifier = Modifier.fillMaxWidth()) {
        SettingsCategoryHeader(title = "Developer & Security")
        if (BuildConfig.DEBUG && showDebugCard) {
            ShowDebugTokenCard()
        }
        if (showAdminPanelEntry) {
            if (showDebugCard) {
                Spacer(modifier = Modifier.height(8.dp))
            }
            SettingsItem(
                icon = Icons.Default.AdminPanelSettings,
                title = "Admin Panel",
                subtitle = "Manage creator knowledge, media library, and security",
                onClick = onOpenAdminPanel,
                modifier = Modifier.testTag("admin_panel_settings_entry")
            )
        } else if (isCheckingAdminRole) {
            if (showDebugCard) {
                Spacer(modifier = Modifier.height(8.dp))
            }
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .testTag("admin_verification_loading"),
                color = AlphaSurface
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(
                        color = AlphaGold,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = "Verifying owner access…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AlphaTextSecondary
                    )
                }
            }
        } else if (!adminVerificationDiagnostic.isNullOrBlank()) {
            if (showDebugCard) {
                Spacer(modifier = Modifier.height(8.dp))
            }
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .testTag("admin_verification_diagnostic"),
                color = AlphaSurface
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = "Owner verification status",
                        tint = AlphaGold,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Owner verification incomplete",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = AlphaTextPrimary
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = adminVerificationDiagnostic,
                            style = MaterialTheme.typography.bodySmall,
                            color = AlphaTextSecondary
                        )
                    }
                    TextButton(
                        onClick = onRetryAdminVerification,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("admin_verification_retry_button")
                    ) {
                        Text("Retry", color = AlphaGold, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
fun SettingsCategoryHeader(title: String) {
    Text(
        text = title.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = AlphaGold,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp)
    )
}

@Composable
fun SettingsItem(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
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
            Icon(imageVector = icon, contentDescription = null, tint = AlphaGold, modifier = Modifier.size(24.dp))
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
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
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
            Icon(imageVector = icon, contentDescription = null, tint = AlphaGold, modifier = Modifier.size(24.dp))
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(text = title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = AlphaTextPrimary)
                Spacer(modifier = Modifier.height(2.dp))
                Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = AlphaTextSecondary)
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = AlphaDeepBlack,
                    checkedTrackColor = AlphaGold
                )
            )
        }
    }
}
