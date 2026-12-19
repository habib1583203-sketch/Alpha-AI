package com.example.ui.screens.admin

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.*
import com.example.ui.theme.*
import com.example.util.SystemHealthCommandParser
import com.example.viewmodel.AdminViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class HealthSection(val label: String) {
    OVERVIEW("Summary"),
    ISSUES("Issues"),
    FEATURES("Features"),
    TESTS("Self-Tests"),
    REPORT("Report")
}

@Composable
fun SystemHealthTabContent(
    viewModel: AdminViewModel,
    currentUserId: String?
) {
    val report = viewModel.systemHealthReport
    var selectedSection by remember { mutableStateOf(HealthSection.OVERVIEW) }
    var severityFilter by remember { mutableStateOf<DiagnosticSeverity?>(null) }
    var copiedNotice by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        // Admin Command Console
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = AlphaSurface,
            border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.35f))
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.HealthAndSafety,
                            contentDescription = null,
                            tint = AlphaGold,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "System Self-Inspection",
                            color = AlphaTextPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = AlphaGold.copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = "READ-ONLY • ADMIN",
                            color = AlphaChampagneGold,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                // Natural-language Admin command input
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = viewModel.healthCommandInput,
                        onValueChange = { viewModel.updateHealthCommandInput(it) },
                        placeholder = {
                            Text(
                                text = "e.g., Check your security.",
                                color = AlphaTextSecondary,
                                fontSize = 13.sp
                            )
                        },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("health_command_input"),
                        colors = adminTextFieldColors()
                    )
                    FilledIconButton(
                        enabled = !viewModel.isRunningHealthCheck,
                        onClick = {
                            val cmd = viewModel.healthCommandInput.trim().ifBlank { "Check your complete system." }
                            viewModel.runSystemHealthCheck(cmd, currentUserId)
                        },
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = AlphaGold,
                            contentColor = AlphaDeepBlack
                        ),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("health_command_send")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = "Run Health Command",
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                // Quick Admin Command Chips
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SystemHealthCommandParser.QUICK_COMMANDS.forEachIndexed { idx, cmd ->
                        AssistChip(
                            onClick = {
                                viewModel.updateHealthCommandInput(cmd.rawInput)
                                viewModel.runSystemHealthCheck(cmd.rawInput, currentUserId)
                            },
                            enabled = !viewModel.isRunningHealthCheck,
                            label = { Text(cmd.label, fontSize = 11.sp, color = AlphaChampagneGold) },
                            leadingIcon = {
                                Icon(
                                    imageVector = when (cmd.category) {
                                        DiagnosticCategory.DATABASE -> Icons.Default.Storage
                                        DiagnosticCategory.API -> Icons.Default.CloudDone
                                        DiagnosticCategory.SECURITY -> Icons.Default.Shield
                                        DiagnosticCategory.ERRORS -> Icons.Default.BugReport
                                        DiagnosticCategory.FEATURES -> Icons.Default.Checklist
                                        DiagnosticCategory.TESTING -> Icons.Default.Science
                                        else -> Icons.Default.Assessment
                                    },
                                    contentDescription = null,
                                    tint = AlphaGold,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.4f)),
                            colors = AssistChipDefaults.assistChipColors(containerColor = AlphaSurfaceVariant),
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("health_cmd_$idx")
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (viewModel.isRunningHealthCheck) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                color = AlphaGold,
                trackColor = AlphaHairline
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Running read-only diagnostics and safe self-tests...",
                color = AlphaChampagneGold,
                fontSize = 12.sp
            )
            Spacer(modifier = Modifier.height(8.dp))
        }

        viewModel.healthCheckError?.let { err ->
            Surface(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                shape = RoundedCornerShape(10.dp),
                color = AlphaError.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, AlphaError.copy(alpha = 0.5f))
            ) {
                Text(
                    text = err,
                    color = AlphaSoftWhite,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        if (report == null && !viewModel.isRunningHealthCheck) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth().widthIn(max = 520.dp),
                    shape = RoundedCornerShape(18.dp),
                    color = AlphaSurface,
                    border = BorderStroke(1.dp, AlphaHairline)
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(64.dp)
                                .clip(CircleShape)
                                .background(
                                    Brush.radialGradient(
                                        listOf(AlphaGold.copy(alpha = 0.25f), AlphaSurfaceVariant)
                                    )
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.VerifiedUser,
                                contentDescription = "Ready to inspect",
                                tint = AlphaGold,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                        Text(
                            text = "Ready for System Diagnostics",
                            color = AlphaTextPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 17.sp
                        )
                        Text(
                            text = "Run a read-only inspection of Alpha AI's architecture, Room database, API readiness, security posture, feature status, and safe self-tests. Secret values are never displayed.",
                            color = AlphaTextSecondary,
                            fontSize = 13.sp
                        )
                        Button(
                            onClick = { viewModel.runSystemHealthCheck("Check your complete system.", currentUserId) },
                            colors = ButtonDefaults.buttonColors(containerColor = AlphaGold),
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .testTag("health_run_full_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = null,
                                tint = AlphaDeepBlack,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Run Complete System Check",
                                color = AlphaDeepBlack,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
            return
        }

        if (report == null) return

        // Section Selector Chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            HealthSection.entries.forEach { sec ->
                val countSuffix = when (sec) {
                    HealthSection.ISSUES -> " (${report.issues.size})"
                    HealthSection.FEATURES -> " (${report.featureStatuses.size})"
                    HealthSection.TESTS -> " (${report.passedTestsCount}/${report.selfTests.size})"
                    else -> ""
                }
                FilterChip(
                    selected = selectedSection == sec,
                    onClick = { selectedSection = sec },
                    label = { Text("${sec.label}$countSuffix", fontSize = 11.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = AlphaGold.copy(alpha = 0.22f),
                        selectedLabelColor = AlphaChampagneGold
                    ),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("health_section_${sec.name.lowercase()}")
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        when (selectedSection) {
            HealthSection.OVERVIEW -> HealthOverviewSection(report)
            HealthSection.ISSUES -> HealthIssuesSection(
                issues = report.issues,
                selectedSeverity = severityFilter,
                onSelectSeverity = { severityFilter = it }
            )
            HealthSection.FEATURES -> HealthFeaturesSection(report.featureStatuses)
            HealthSection.TESTS -> HealthTestsSection(report.selfTests)
            HealthSection.REPORT -> HealthMarkdownSection(
                markdown = report.markdownSummary,
                copiedNotice = copiedNotice,
                onCopy = {
                    clipboard.setText(AnnotatedString(report.markdownSummary))
                    copiedNotice = true
                }
            )
        }
    }
}

@Composable
private fun HealthOverviewSection(report: SystemHealthReport) {
    val scoreColor = when {
        report.criticalCount > 0 -> AlphaError
        report.overallScore >= 85 -> AlphaSuccess
        report.overallScore >= 70 -> AlphaGold
        else -> AlphaError
    }
    val timeLabel = remember(report.generatedAtMs) {
        SimpleDateFormat("MMM dd, yyyy • hh:mm a", Locale.ENGLISH).format(Date(report.generatedAtMs))
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        // Hero Score Card
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = AlphaSurface,
                border = BorderStroke(1.dp, scoreColor.copy(alpha = 0.45f))
            ) {
                Column(
                    modifier = Modifier
                        .background(
                            Brush.linearGradient(
                                listOf(scoreColor.copy(alpha = 0.14f), AlphaSurface)
                            )
                        )
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = report.overallStatus,
                                color = AlphaTextPrimary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 18.sp
                            )
                            Text(
                                text = "${report.requestedCommand.label} • $timeLabel",
                                color = AlphaTextSecondary,
                                fontSize = 11.sp
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(62.dp)
                                .clip(CircleShape)
                                .background(AlphaDeepBlack),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(
                                progress = { report.overallScore / 100f },
                                color = scoreColor,
                                trackColor = AlphaHairline,
                                strokeWidth = 5.dp,
                                modifier = Modifier.fillMaxSize().padding(3.dp)
                            )
                            Text(
                                text = "${report.overallScore}",
                                color = scoreColor,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 18.sp
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        SeverityCounter("Critical", report.criticalCount, AlphaError)
                        SeverityCounter("High", report.highCount, Color(0xFFF97316))
                        SeverityCounter("Medium", report.mediumCount, AlphaGold)
                        SeverityCounter("Low/Info", report.lowCount + report.infoCount, AlphaTextSecondary)
                    }
                }
            }
        }

        // Scope & Honesty Notice
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = AlphaSurfaceVariant,
                border = BorderStroke(1.dp, AlphaHairline)
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        tint = AlphaGold,
                        modifier = Modifier.size(18.dp).padding(top = 2.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = report.scopeNotice,
                        color = AlphaTextSecondary,
                        fontSize = 12.sp
                    )
                }
            }
        }

        // Subsystem Health Cards
        item {
            SubsystemCard(
                title = "Database Health",
                icon = Icons.Default.Storage,
                status = report.databaseSummary.statusLabel,
                details = listOf(
                    "Room schema v${report.databaseSummary.schemaVersion} • ${report.databaseSummary.presentTablesCount}/${report.databaseSummary.expectedTablesCount} tables present",
                    "Pending cloud sync queue: ${report.databaseSummary.pendingSyncOpsCount}",
                    "Firestore initialized: ${report.databaseSummary.firestoreInitialized}",
                    "Destructive fallback enabled: ${report.databaseSummary.destructiveMigrationFallbackEnabled}"
                )
            )
        }
        item {
            SubsystemCard(
                title = "API & Network Health",
                icon = Icons.Default.CloudDone,
                status = report.apiSummary.statusLabel,
                details = listOf(
                    "Network online: ${report.apiSummary.isNetworkOnline}",
                    "Firebase options resource present: ${report.apiSummary.firebaseOptionsPresent} (values hidden)",
                    "App Check reCAPTCHA key present: ${report.apiSummary.appCheckRecaptchaResourcePresent}",
                    "Gemini client handle ready: ${report.apiSummary.geminiModelClientReady}",
                    "Remote code sandbox configured: ${report.apiSummary.codeSandboxConfigured}"
                )
            )
        }
        item {
            SubsystemCard(
                title = "Security Posture",
                icon = Icons.Default.Shield,
                status = report.securitySummary.statusLabel,
                details = listOf(
                    "App Check mode: ${report.securitySummary.appCheckMode}",
                    "Password algorithm: ${report.securitySummary.passwordAlgorithm}",
                    "Cleartext HTTP allowed: ${report.securitySummary.cleartextTrafficAllowed}",
                    "Auto Backup enabled: ${report.securitySummary.allowBackupEnabled}",
                    "Exported components: ${report.securitySummary.exportedComponentsCount}",
                    "Firestore default-deny rule verified: ${report.securitySummary.firestoreRulesDefaultDeny}"
                )
            )
        }
        item {
            SubsystemCard(
                title = "Project Architecture Snapshot",
                icon = Icons.Default.AccountTree,
                status = "${report.inventory.totalMainKotlinFiles} Kotlin files • ${report.inventory.unitTestCount} tests",
                details = listOf(
                    "Source: ${report.inventory.sourceLabel}",
                    "Version: ${report.inventory.appVersionName} (minSdk ${report.inventory.minSdk}, targetSdk ${report.inventory.targetSdk})",
                    "ViewModels: ${report.inventory.viewModels.size} | Repositories: ${report.inventory.repositories.size} | Screens: ${report.inventory.screens.size}",
                    "Room entities: ${report.inventory.roomEntities.size} | Migrations: ${report.inventory.roomMigrations.size}",
                    "Dependencies tracked: ${report.inventory.gradleDependencies.size}"
                )
            )
        }

        // Inaccessible Scope List
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = AlphaSurface,
                border = BorderStroke(1.dp, AlphaHairline)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "INACCESSIBLE ON-DEVICE SCOPE",
                        color = AlphaGold,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    report.limitations.forEach { lim ->
                        Text(text = "• $lim", color = AlphaTextSecondary, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun HealthIssuesSection(
    issues: List<DiagnosticIssue>,
    selectedSeverity: DiagnosticSeverity?,
    onSelectSeverity: (DiagnosticSeverity?) -> Unit
) {
    val filtered = remember(issues, selectedSeverity) {
        if (selectedSeverity == null) issues else issues.filter { it.severity == selectedSeverity }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(
                selected = selectedSeverity == null,
                onClick = { onSelectSeverity(null) },
                label = { Text("All (${issues.size})", fontSize = 11.sp) },
                modifier = Modifier.minimumInteractiveComponentSize()
            )
            DiagnosticSeverity.entries.forEach { sev ->
                val cnt = issues.count { it.severity == sev }
                if (cnt > 0) {
                    FilterChip(
                        selected = selectedSeverity == sev,
                        onClick = { onSelectSeverity(sev) },
                        label = { Text("${sev.label} ($cnt)", fontSize = 11.sp) },
                        modifier = Modifier.minimumInteractiveComponentSize()
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(8.dp))

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            if (filtered.isEmpty()) {
                item {
                    Text(
                        text = "No issues found for the selected severity filter.",
                        color = AlphaTextSecondary,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            } else {
                items(filtered, key = { "${it.id}|${it.location}" }) { issue ->
                    DiagnosticIssueCard(issue)
                }
            }
        }
    }
}

@Composable
private fun DiagnosticIssueCard(issue: DiagnosticIssue) {
    var expanded by remember { mutableStateOf(issue.severity == DiagnosticSeverity.CRITICAL || issue.severity == DiagnosticSeverity.HIGH) }
    val badgeColor = when (issue.severity) {
        DiagnosticSeverity.CRITICAL -> AlphaError
        DiagnosticSeverity.HIGH -> Color(0xFFF97316)
        DiagnosticSeverity.MEDIUM -> AlphaGold
        DiagnosticSeverity.LOW -> AlphaChampagneGold
        DiagnosticSeverity.INFO -> AlphaTextSecondary
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded },
        shape = RoundedCornerShape(14.dp),
        color = AlphaSurface,
        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.38f))
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = badgeColor.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = issue.severity.label.uppercase(),
                        color = badgeColor,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                }
                Text(
                    text = issue.verificationBasis.label,
                    color = if (issue.isVerified) AlphaSuccess else AlphaChampagneGold,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Text(
                text = issue.title,
                color = AlphaTextPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp
            )
            Text(
                text = issue.location,
                color = AlphaGold,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = if (expanded) Int.MAX_VALUE else 1,
                overflow = TextOverflow.Ellipsis
            )
            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    HorizontalDivider(color = AlphaHairline)
                    Text(
                        text = "Explanation: ${issue.explanation}",
                        color = AlphaTextSecondary,
                        fontSize = 12.sp
                    )
                    Text(
                        text = "Suggested Fix: ${issue.suggestedSolution}",
                        color = AlphaSoftWhite,
                        fontSize = 12.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun HealthFeaturesSection(features: List<FeatureHealthEntry>) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        items(features, key = { it.name }) { entry ->
            val statusColor = when (entry.status) {
                FeatureHealthStatus.WORKING_AND_VERIFIED -> AlphaSuccess
                FeatureHealthStatus.IMPLEMENTED_NOT_TESTED -> AlphaChampagneGold
                FeatureHealthStatus.PARTIALLY_WORKING -> AlphaGold
                FeatureHealthStatus.BROKEN -> AlphaError
                FeatureHealthStatus.NOT_IMPLEMENTED -> AlphaTextSecondary
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = AlphaSurface,
                border = BorderStroke(1.dp, AlphaHairline)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = entry.name,
                            color = AlphaTextPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = statusColor.copy(alpha = 0.16f)
                        ) {
                            Text(
                                text = entry.status.label,
                                color = statusColor,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                            )
                        }
                    }
                    Text(
                        text = "${entry.category} • ${entry.location}",
                        color = AlphaGold,
                        fontSize = 11.sp
                    )
                    Text(
                        text = entry.details,
                        color = AlphaTextSecondary,
                        fontSize = 12.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun HealthTestsSection(tests: List<SelfTestResult>) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        items(tests, key = { it.id }) { test ->
            val tint = if (test.passed) AlphaSuccess else AlphaError
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = AlphaSurface,
                border = BorderStroke(1.dp, tint.copy(alpha = 0.4f))
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        imageVector = if (test.passed) Icons.Default.CheckCircle else Icons.Default.Error,
                        contentDescription = if (test.passed) "Passed" else "Failed",
                        tint = tint,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = test.name,
                                color = AlphaTextPrimary,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "${test.durationMs} ms",
                                color = AlphaGold,
                                fontSize = 11.sp
                            )
                        }
                        Text(text = test.summary, color = AlphaTextSecondary, fontSize = 12.sp)
                        if (test.details.isNotBlank()) {
                            Text(text = test.details, color = AlphaError, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HealthMarkdownSection(
    markdown: String,
    copiedNotice: Boolean,
    onCopy: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (copiedNotice) "Copied sanitized report to clipboard." else "Sanitized Markdown Report (Secrets Redacted)",
                color = if (copiedNotice) AlphaSuccess else AlphaTextSecondary,
                fontSize = 12.sp,
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                onClick = onCopy,
                border = BorderStroke(1.dp, AlphaGold.copy(alpha = 0.6f)),
                modifier = Modifier.minimumInteractiveComponentSize().testTag("health_copy_report")
            ) {
                Icon(Icons.Default.ContentCopy, contentDescription = null, tint = AlphaGold, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Copy", color = AlphaChampagneGold, fontSize = 12.sp)
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = AlphaSurface,
                    border = BorderStroke(1.dp, AlphaHairline)
                ) {
                    Text(
                        text = markdown,
                        color = AlphaSoftWhite,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 16.sp,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SubsystemCard(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    status: String,
    details: List<String>
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = AlphaSurface,
        border = BorderStroke(1.dp, AlphaHairline)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(imageVector = icon, contentDescription = null, tint = AlphaGold, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Column {
                    Text(text = title, color = AlphaTextPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text(text = status, color = AlphaChampagneGold, fontSize = 12.sp)
                }
            }
            HorizontalDivider(color = AlphaHairline)
            details.forEach { line ->
                Text(text = "• $line", color = AlphaTextSecondary, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun SeverityCounter(label: String, count: Int, tint: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = "$count", color = tint, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Text(text = label, color = AlphaTextSecondary, fontSize = 11.sp)
    }
}
