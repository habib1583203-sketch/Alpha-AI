package com.example

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AlphaDatabase
import com.example.data.remote.CreatorAdminBackend
import com.example.model.*
import com.example.util.PasswordSecurityHelper
import com.example.util.SecretRedactor
import com.example.util.SystemHealthCommandParser
import com.example.util.SystemSelfInspector
import com.example.viewmodel.AdminViewModel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

private class HealthTestAdminBackend(
    var isAdminRole: Boolean = false
) : CreatorAdminBackend {
    var storedAccount: AdminAccountState? = null
    val activityStore = mutableListOf<AdminActivityEntry>()

    override suspend fun checkServerAdminRole(): Boolean = isAdminRole
    override suspend fun verifiedOwnerUid(): String? = if (isAdminRole) "uid_admin" else null
    override suspend fun fetchAdminAccountState(): Result<AdminAccountState?> = Result.success(storedAccount)

    override suspend fun saveStrongAdminPassword(newPassword: String, sessionTimeoutMinutes: Int): Result<AdminAccountState> {
        val hashed = PasswordSecurityHelper.hashPassword(newPassword)
        val state = AdminAccountState(
            adminUid = "uid_admin",
            adminEmail = "admin@example.com",
            isAdmin = true,
            passwordHash = hashed.hashHex,
            passwordSalt = hashed.saltHex,
            hashAlgorithm = hashed.algorithm,
            mustChangeInitialPin = false,
            sessionTimeoutMinutes = sessionTimeoutMinutes,
            updatedAtMs = System.currentTimeMillis(),
            verifiedOwnerUid = "uid_admin"
        )
        storedAccount = state
        return Result.success(state)
    }

    override suspend fun fetchRecentActivity(limit: Long): Result<List<AdminActivityEntry>> =
        Result.success(activityStore.take(limit.toInt()))

    override suspend fun fetchRegisteredUsers(limit: Long): Result<List<AdminUserSummary>> = Result.success(emptyList())
    override suspend fun fetchAllKnowledgeAdmin(): Result<List<AdminKnowledgeRecord>> = Result.success(emptyList())
    override suspend fun fetchPublicCreatorKnowledge(): Result<List<AdminKnowledgeRecord>> = Result.success(emptyList())
    override suspend fun saveKnowledgeRecord(record: AdminKnowledgeRecord): Result<AdminKnowledgeRecord> = Result.success(record)
    override suspend fun deleteKnowledgeRecord(recordId: String): Result<Unit> = Result.success(Unit)
    override suspend fun fetchAllMediaAdmin(): Result<List<AdminMediaRecord>> = Result.success(emptyList())
    override suspend fun fetchPublicCreatorMedia(): Result<List<AdminMediaRecord>> = Result.success(emptyList())
    override suspend fun uploadCreatorImageAndSave(
        context: Context,
        imageUri: Uri,
        title: String,
        caption: String,
        category: String,
        visibility: VisibilityLevel,
        linkedKnowledgeIds: List<String>
    ): Result<AdminMediaRecord> = Result.failure(UnsupportedOperationException())

    override suspend fun saveMediaMetadata(record: AdminMediaRecord): Result<AdminMediaRecord> = Result.success(record)
    override suspend fun deleteMediaRecord(media: AdminMediaRecord): Result<Unit> = Result.success(Unit)

    override suspend fun logAdminAction(action: String, details: String) {
        activityStore.add(0, AdminActivityEntry("act_${activityStore.size + 1}", action, details, System.currentTimeMillis()))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class SystemSelfInspectionTest {

    private val viewModelStore = ViewModelStore()

    @Before
    fun setUp() {
        AlphaDatabase.resetInstanceForTesting()
    }

    @After
    fun tearDown() {
        viewModelStore.clear()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        AlphaDatabase.resetInstanceForTesting()
    }

    private fun createAdminVm(app: Application, backend: CreatorAdminBackend): AdminViewModel {
        val factory = ViewModelProvider.AndroidViewModelFactory.getInstance(app)
        return ViewModelProvider(viewModelStore, factory)[AdminViewModel::class.java].also {
            it.setBackendForTesting(backend)
        }
    }

    @Test
    fun commandParserMatchesAllRequiredAdminCommandsAndIgnoresNormalChat() {
        val expected = mapOf(
            "Check your complete system." to DiagnosticCategory.FULL_REPORT,
            "Find all errors in your project." to DiagnosticCategory.ERRORS,
            "Check your database." to DiagnosticCategory.DATABASE,
            "Check your APIs." to DiagnosticCategory.API,
            "Check your security." to DiagnosticCategory.SECURITY,
            "Check which features are working." to DiagnosticCategory.FEATURES,
            "Run a complete health test." to DiagnosticCategory.TESTING,
            "Prepare a system health report." to DiagnosticCategory.FULL_REPORT
        )
        expected.forEach { (prompt, expectedCat) ->
            val parsed = SystemHealthCommandParser.parse(prompt)
            assertNotNull("Expected parser match for: $prompt", parsed)
            assertEquals("Wrong category for: $prompt", expectedCat, parsed?.category)
        }

        assertNull(SystemHealthCommandParser.parse("Explain Ohm's law for class 10"))
        assertNull(SystemHealthCommandParser.parse("What is the weather in Lahore?"))
        assertNull(SystemHealthCommandParser.parse("   "))
    }

    @Test
    fun secretRedactorMasksCredentialsWithoutExposingValues() {
        val fakeGoogleKey = "AIza" + "SyDummyFakeKeyValue1234567890ABCD"
        val fakeSk = "sk-" + "DummySecretTokenValue1234567890"
        val fakeGh = "ghp_" + "DummyGitHubToken1234567890ABCDEF"
        val raw = "google=$fakeGoogleKey openai=$fakeSk gh=$fakeGh password=SuperSecretPassword! Authorization: Bearer abcdef1234567890 email=owner@example.com"

        val redacted = SecretRedactor.redact(raw, redactEmails = true)
        assertFalse(redacted.contains(fakeGoogleKey))
        assertFalse(redacted.contains(fakeSk))
        assertFalse(redacted.contains(fakeGh))
        assertFalse(redacted.contains("SuperSecretPassword!"))
        assertFalse(redacted.contains("abcdef1234567890"))
        assertFalse(redacted.contains("owner@example.com"))
        assertTrue(redacted.contains("[REDACTED_API_KEY]"))
        assertTrue(redacted.contains("[REDACTED_TOKEN]"))
        assertTrue(redacted.contains("[REDACTED_GITHUB_TOKEN]"))
        assertTrue(redacted.contains("[REDACTED_EMAIL]"))

        val hits = SecretRedactor.detectPotentialSecrets("val apiKey = \"$fakeGoogleKey\"")
        assertEquals(1, hits.size)
        assertEquals(1, hits[0].lineNumber)
        assertFalse(hits[0].label.contains(fakeGoogleKey))
    }

    @Test
    fun inspectorRejectsUnauthorizedCallers() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val result = SystemSelfInspector.runInspection(
            context = app,
            command = SystemHealthCommand(DiagnosticCategory.FULL_REPORT, "Full", "Check your complete system."),
            currentUserId = "attacker_uid",
            isAuthorizedAdmin = false
        )
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is SecurityException)
    }

    @Test
    fun authorizedInspectionReportsRealArchitectureDatabaseSecurityAndSelfTests() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val result = SystemSelfInspector.runInspection(
            context = app,
            command = SystemHealthCommand(DiagnosticCategory.FULL_REPORT, "Complete System", "Check your complete system."),
            currentUserId = "uid_admin",
            isAuthorizedAdmin = true
        )
        assertTrue("Expected successful inspection: ${result.exceptionOrNull()}", result.isSuccess)
        val report = result.getOrThrow()

        // Real Room database health
        assertTrue(report.databaseSummary.isOpen)
        assertEquals(13, report.databaseSummary.expectedTablesCount)
        assertEquals(13, report.databaseSummary.presentTablesCount)
        assertTrue(report.databaseSummary.missingTables.isEmpty())

        // Real static & runtime findings (never fabricated green-wash)
        assertTrue(report.issues.any { it.id == "room_destructive_fallback" })
        assertTrue(report.issues.any { it.id == "sec_firestore_log_pii" })
        assertTrue(report.issues.any { it.id == "code_sandbox_unconfigured" })
        assertTrue(report.issues.any { it.id == "local_llm_not_bundled" })

        // Feature classifications cover required categories
        assertTrue(report.featureStatuses.any { it.status == FeatureHealthStatus.WORKING_AND_VERIFIED })
        assertTrue(report.featureStatuses.any { it.status == FeatureHealthStatus.IMPLEMENTED_NOT_TESTED })
        assertTrue(report.featureStatuses.any { it.status == FeatureHealthStatus.NOT_IMPLEMENTED })

        // Safe self-tests executed honestly
        assertEquals(9, report.selfTests.size)
        assertTrue(report.selfTests.find { it.id == "room_schema" }?.passed == true)
        assertTrue(report.selfTests.find { it.id == "pbkdf2_crypto" }?.passed == true)
        assertTrue(report.selfTests.find { it.id == "secret_redactor" }?.passed == true)
        assertTrue(report.selfTests.find { it.id == "command_parser" }?.passed == true)

        // Markdown report generated and contains limitations disclosure
        assertTrue(report.markdownSummary.contains("# Alpha AI — System Health Report"))
        assertTrue(report.limitations.isNotEmpty())
    }

    @Test
    fun workspaceScanFlagsInjectedSecretWithoutExposingValue() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val tempDir = Files.createTempDirectory("alpha_inspect_test").toFile()
        try {
            val srcFile = File(tempDir, "app/src/main/java/Demo.kt").apply { parentFile?.mkdirs() }
            val dummyKey = "AIza" + "SyInjectedTestSecret9876543210XYZ"
            srcFile.writeText("class Demo { val bad = \"$dummyKey\" }\n")
            File(tempDir, "app/build.gradle.kts").writeText("// dummy\n")

            val result = SystemSelfInspector.runInspection(
                context = app,
                command = SystemHealthCommand(DiagnosticCategory.SECURITY, "Security", "Check your security."),
                currentUserId = "uid_admin",
                isAuthorizedAdmin = true,
                workspaceRootOverride = tempDir
            )
            assertTrue(result.isSuccess)
            val report = result.getOrThrow()
            val secretIssue = report.issues.find { it.id == "workspace_hardcoded_secret" }
            assertNotNull("Expected hardcoded secret finding", secretIssue)
            assertEquals(DiagnosticSeverity.CRITICAL, secretIssue?.severity)
            assertTrue(secretIssue!!.location.contains("Demo.kt:1"))
            assertFalse("Secret value must NEVER appear in issue text", secretIssue.explanation.contains(dummyKey))
            assertFalse("Secret value must NEVER appear in markdown report", report.markdownSummary.contains(dummyKey))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun adminViewModelGatesHealthCheckBehindTwoFactorAuthAndClearsOnLogout() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val backend = HealthTestAdminBackend(isAdminRole = true)
        val strongPw = "Alpha#AdminTest2026!"
        backend.saveStrongAdminPassword(strongPw)

        val vm = createAdminVm(app, backend)
        assertTrue(vm.refreshRoleAndAccountState(isSignedInUser = true, currentUserId = "uid_admin"))

        // Locked session must deny inspection
        assertFalse(vm.canRunSystemHealthCheckNow(isUserSignedIn = true, currentUserId = "uid_admin"))
        val denied = vm.runSystemHealthCheckSuspend("Check your security.", "uid_admin")
        assertTrue(denied.isFailure)
        assertNull(vm.systemHealthReport)

        // Unlock with valid PBKDF2 password
        assertTrue(vm.authenticateSuspend(strongPw))
        assertTrue(vm.canRunSystemHealthCheckNow(isUserSignedIn = true, currentUserId = "uid_admin"))

        val allowed = vm.runSystemHealthCheckSuspend("Check your database.", "uid_admin")
        assertTrue(allowed.isSuccess)
        assertNotNull(vm.systemHealthReport)
        assertTrue(backend.activityStore.any { it.action == "SYSTEM_HEALTH_CHECK" })

        // Logout must wipe diagnostic report from memory
        vm.logout()
        assertNull(vm.systemHealthReport)
        assertFalse(vm.canRunSystemHealthCheckNow(isUserSignedIn = true, currentUserId = "uid_admin"))
    }
}
