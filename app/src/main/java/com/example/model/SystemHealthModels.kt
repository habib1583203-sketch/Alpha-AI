package com.example.model

enum class DiagnosticCategory(val label: String) {
    FULL_REPORT("Complete System"),
    PROJECT("Project Architecture"),
    ERRORS("Errors & Code Quality"),
    DATABASE("Database Health"),
    API("API & Network Health"),
    SECURITY("Security Inspection"),
    FEATURES("Feature Health"),
    TESTING("Automated Self-Tests")
}

enum class DiagnosticSeverity(val label: String, val scorePenalty: Int) {
    CRITICAL("Critical", 25),
    HIGH("High", 15),
    MEDIUM("Medium", 8),
    LOW("Low", 3),
    INFO("Info", 0)
}

enum class VerificationBasis(val label: String, val isVerified: Boolean) {
    VERIFIED_RUNTIME("Verified (Live Runtime)", true),
    VERIFIED_STATIC_SNAPSHOT("Verified (Build-Time Snapshot)", true),
    VERIFIED_WORKSPACE_SCAN("Verified (Accessible Source Scan)", true),
    SUSPECTED_HEURISTIC("Suspected (Static Heuristic)", false),
    NOT_ACCESSIBLE("Not Directly Accessible", false)
}

enum class FeatureHealthStatus(val label: String) {
    WORKING_AND_VERIFIED("Working and verified"),
    IMPLEMENTED_NOT_TESTED("Implemented but not tested"),
    PARTIALLY_WORKING("Partially working"),
    BROKEN("Broken"),
    NOT_IMPLEMENTED("Not implemented")
}

data class SystemHealthCommand(
    val category: DiagnosticCategory,
    val label: String,
    val rawInput: String
)

data class DiagnosticIssue(
    val id: String,
    val title: String,
    val category: DiagnosticCategory,
    val location: String,
    val severity: DiagnosticSeverity,
    val explanation: String,
    val suggestedSolution: String,
    val verificationBasis: VerificationBasis
) {
    val isVerified: Boolean
        get() = verificationBasis.isVerified
}

data class FeatureHealthEntry(
    val name: String,
    val category: String,
    val status: FeatureHealthStatus,
    val location: String,
    val details: String
)

data class SelfTestResult(
    val id: String,
    val name: String,
    val passed: Boolean,
    val durationMs: Long,
    val summary: String,
    val details: String = ""
)

data class ProjectInventorySummary(
    val sourceLabel: String,
    val snapshotGeneratedAt: String,
    val appVersionName: String,
    val minSdk: Int,
    val targetSdk: Int,
    val totalMainKotlinFiles: Int,
    val totalMainXmlFiles: Int,
    val unitTestFiles: Int,
    val unitTestCount: Int,
    val packages: List<String>,
    val viewModels: List<String>,
    val repositories: List<String>,
    val networkServices: List<String>,
    val remoteServices: List<String>,
    val screens: List<String>,
    val utilities: List<String>,
    val roomVersion: Int,
    val roomEntities: List<String>,
    val roomMigrations: List<String>,
    val gradleDependencies: List<String>,
    val declaredPermissions: List<String>,
    val workspaceFilesScanned: Int
)

data class DatabaseHealthSummary(
    val isOpen: Boolean,
    val schemaVersion: Int,
    val expectedTablesCount: Int,
    val presentTablesCount: Int,
    val missingTables: List<String>,
    val pendingSyncOpsCount: Int,
    val destructiveMigrationFallbackEnabled: Boolean,
    val firestoreInitialized: Boolean,
    val memorySyncReady: Boolean,
    val statusLabel: String
)

data class ApiHealthSummary(
    val isNetworkOnline: Boolean,
    val firebaseAppInitialized: Boolean,
    val firebaseOptionsPresent: Boolean,
    val appCheckRecaptchaResourcePresent: Boolean,
    val geminiModelClientReady: Boolean,
    val weatherServiceConfigured: Boolean,
    val searchServiceConfigured: Boolean,
    val codeSandboxConfigured: Boolean,
    val statusLabel: String
)

data class SecurityHealthSummary(
    val debugBuild: Boolean,
    val allowBackupEnabled: Boolean,
    val cleartextTrafficAllowed: Boolean,
    val exportedComponentsCount: Int,
    val appCheckMode: String,
    val passwordAlgorithm: String,
    val firestoreRulesDefaultDeny: Boolean,
    val firestoreRulesOpenAllowTrue: Boolean,
    val storageRulesOpenAllowTrue: Boolean,
    val secretsRedacted: Boolean = true,
    val statusLabel: String
)

data class SystemHealthReport(
    val generatedAtMs: Long,
    val requestedCommand: SystemHealthCommand,
    val overallScore: Int,
    val overallStatus: String,
    val scopeNotice: String,
    val inventory: ProjectInventorySummary,
    val databaseSummary: DatabaseHealthSummary,
    val apiSummary: ApiHealthSummary,
    val securitySummary: SecurityHealthSummary,
    val issues: List<DiagnosticIssue>,
    val featureStatuses: List<FeatureHealthEntry>,
    val selfTests: List<SelfTestResult>,
    val limitations: List<String>,
    val markdownSummary: String
) {
    val criticalCount: Int get() = issues.count { it.severity == DiagnosticSeverity.CRITICAL }
    val highCount: Int get() = issues.count { it.severity == DiagnosticSeverity.HIGH }
    val mediumCount: Int get() = issues.count { it.severity == DiagnosticSeverity.MEDIUM }
    val lowCount: Int get() = issues.count { it.severity == DiagnosticSeverity.LOW }
    val infoCount: Int get() = issues.count { it.severity == DiagnosticSeverity.INFO }
    val passedTestsCount: Int get() = selfTests.count { it.passed }
    val failedTestsCount: Int get() = selfTests.count { !it.passed }
}
