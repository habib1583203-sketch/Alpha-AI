package com.example

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AlphaDatabase
import com.example.data.remote.CreatorAdminBackend
import com.example.data.remote.OwnerVerificationResult
import com.example.data.repository.AiRepository
import com.example.data.repository.CentralAiOrchestrator
import com.example.data.repository.IntentType
import com.example.data.repository.OfflineIntelligenceEngine
import com.example.model.AdminAccountState
import com.example.model.AdminActivityEntry
import com.example.model.AdminKnowledgeRecord
import com.example.model.AdminMediaRecord
import com.example.model.AdminUserSummary
import com.example.model.AppSettings
import com.example.model.SupportedLanguages
import com.example.model.VisibilityLevel
import com.example.ui.navigation.Screen
import com.example.ui.screens.admin.AdminPanelScreen
import com.example.ui.screens.creator.CreatorInfoScreen
import com.example.ui.screens.settings.SettingsDeveloperSecuritySection
import com.example.ui.screens.settings.SettingsScreen
import com.example.ui.screens.settings.isDebugTokenCardAllowed
import com.example.ui.theme.AlphaAITheme
import com.example.util.CreatorKnowledgeManager
import com.example.util.PasswordSecurityHelper
import com.example.util.TtsHelper
import com.example.viewmodel.AdminViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private class SingleOwnerMockBackend(
    val authorizedOwnerUid: String = "owner_habib_uid_1",
    var currentSignedInUid: String? = "owner_habib_uid_1",
    var currentVerifiedEmail: String? = "habib1583203@gmail.com"
) : CreatorAdminBackend {
    var ownerBoundUid: String? = null
    var storedAccount: AdminAccountState? = null
    val activities = mutableListOf<AdminActivityEntry>()

    override suspend fun checkServerAdminRole(): Boolean {
        val uid = currentSignedInUid ?: return false
        val emailOk = currentVerifiedEmail.equals("habib1583203@gmail.com", ignoreCase = true)
        if (!emailOk) return false
        val bound = ownerBoundUid
        return bound == null || bound == uid
    }

    override suspend fun verifiedOwnerUid(): String? {
        return if (checkServerAdminRole()) (ownerBoundUid ?: currentSignedInUid) else null
    }

    override suspend fun fetchAdminAccountState(): Result<AdminAccountState?> {
        if (!checkServerAdminRole()) return Result.failure(SecurityException("Permission denied"))
        return Result.success(storedAccount)
    }

    override suspend fun saveStrongAdminPassword(
        newPassword: String,
        sessionTimeoutMinutes: Int
    ): Result<AdminAccountState> = upsertPassword(newPassword, sessionTimeoutMinutes, "PASSWORD_SAVED")

    override suspend fun recoverAdminPasswordWithVerifiedOwner(
        newPassword: String,
        sessionTimeoutMinutes: Int
    ): Result<AdminAccountState> = upsertPassword(newPassword, sessionTimeoutMinutes, "ADMIN_PASSWORD_RECOVERED")

    private suspend fun upsertPassword(
        newPassword: String,
        sessionTimeoutMinutes: Int,
        action: String
    ): Result<AdminAccountState> {
        if (!checkServerAdminRole()) return Result.failure(SecurityException("Unauthorized UID"))
        val uid = currentSignedInUid ?: return Result.failure(SecurityException("Not signed in"))
        if (ownerBoundUid == null) ownerBoundUid = uid
        val hashed = PasswordSecurityHelper.hashPassword(newPassword)
        val state = AdminAccountState(
            adminUid = uid,
            adminEmail = "habib1583203@gmail.com",
            isAdmin = true,
            passwordHash = hashed.hashHex,
            passwordSalt = hashed.saltHex,
            hashAlgorithm = hashed.algorithm,
            mustChangeInitialPin = false,
            sessionTimeoutMinutes = sessionTimeoutMinutes,
            updatedAtMs = System.currentTimeMillis(),
            verifiedOwnerUid = ownerBoundUid!!,
            ownerLocked = true
        )
        storedAccount = state
        activities.add(0, AdminActivityEntry("act_${activities.size + 1}", action, "Done by $uid", System.currentTimeMillis()))
        return Result.success(state)
    }

    override suspend fun fetchRecentActivity(limit: Long) = Result.success(activities.take(limit.toInt()))
    override suspend fun fetchRegisteredUsers(limit: Long) = Result.success(emptyList<AdminUserSummary>())
    override suspend fun fetchAllKnowledgeAdmin() = Result.success(emptyList<AdminKnowledgeRecord>())
    override suspend fun fetchPublicCreatorKnowledge() = Result.success(emptyList<AdminKnowledgeRecord>())
    override suspend fun saveKnowledgeRecord(record: AdminKnowledgeRecord) = Result.success(record)
    override suspend fun deleteKnowledgeRecord(recordId: String) = Result.success(Unit)
    override suspend fun fetchAllMediaAdmin() = Result.success(emptyList<AdminMediaRecord>())
    override suspend fun fetchPublicCreatorMedia() = Result.success(emptyList<AdminMediaRecord>())
    override suspend fun uploadCreatorImageAndSave(
        context: Context,
        imageUri: Uri,
        title: String,
        caption: String,
        category: String,
        visibility: VisibilityLevel,
        linkedKnowledgeIds: List<String>
    ) = Result.failure<AdminMediaRecord>(UnsupportedOperationException())
    override suspend fun saveMediaMetadata(record: AdminMediaRecord) = Result.success(record)
    override suspend fun deleteMediaRecord(media: AdminMediaRecord) = Result.success(Unit)
    override suspend fun logAdminAction(action: String, details: String) {
        activities.add(0, AdminActivityEntry("act_${activities.size + 1}", action, details, System.currentTimeMillis()))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UniversalLanguageAndOwnerSecurityTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var db: AlphaDatabase

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, AlphaDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
        CreatorKnowledgeManager.replaceAdminRecords(emptyList())
    }

    @Test
    fun singleOwnerUidLock_blocksSecondaryAccounts_andSupportsVerifiedOwnerRecovery() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val backend = SingleOwnerMockBackend(
            authorizedOwnerUid = "owner_habib_uid_1",
            currentSignedInUid = "owner_habib_uid_1",
            currentVerifiedEmail = "habib1583203@gmail.com"
        )
        val vm = AdminViewModel(app).apply { setBackendForTesting(backend) }

        // 1. Owner completes initial setup -> binds owner UID immutably
        assertTrue(vm.refreshRoleAndAccountState(isSignedInUser = true, currentUserId = "owner_habib_uid_1"))
        assertTrue(vm.isAuthorizedForAdminPanel(isUserSignedIn = true, currentUserId = "owner_habib_uid_1"))
        assertTrue(vm.authenticateSuspend("4515"))
        assertTrue(vm.completeInitialStrongPasswordSetupSuspend("Habib@Alpha2026!", "Habib@Alpha2026!"))
        assertEquals("owner_habib_uid_1", backend.ownerBoundUid)
        assertTrue(vm.isAdminAuthenticated)

        // 2. Account switch to ordinary user or second UID immediately wipes admin privilege & fails closed
        backend.currentSignedInUid = "alice_ordinary_uid"
        backend.currentVerifiedEmail = "alice@example.com"
        assertFalse(vm.refreshRoleAndAccountState(isSignedInUser = true, currentUserId = "alice_ordinary_uid"))
        assertFalse(vm.isServerVerifiedAdmin)
        assertFalse(vm.isAdminAuthenticated)
        assertFalse(vm.isAuthorizedForAdminPanel(isUserSignedIn = true, currentUserId = "alice_ordinary_uid"))
        assertFalse(vm.recoverAdminPasswordWithVerifiedOwnerSuspend("habib1583203@gmail.com", "Hack@Alpha2026!", "Hack@Alpha2026!"))

        // 3. Even a second UID spoofing email check fails backend UID lock
        backend.currentSignedInUid = "second_uid_hijack"
        backend.currentVerifiedEmail = "habib1583203@gmail.com"
        assertFalse(vm.refreshRoleAndAccountState(isSignedInUser = true, currentUserId = "second_uid_hijack"))
        assertFalse(vm.isAuthorizedForAdminPanel(isUserSignedIn = true, currentUserId = "second_uid_hijack"))

        // 4. Legitimate bound owner switches back, forgets password, recovers cleanly via verified owner identity
        backend.currentSignedInUid = "owner_habib_uid_1"
        backend.currentVerifiedEmail = "habib1583203@gmail.com"
        assertTrue(vm.refreshRoleAndAccountState(isSignedInUser = true, currentUserId = "owner_habib_uid_1"))
        assertFalse(vm.recoverAdminPasswordWithVerifiedOwnerSuspend("wrong@example.com", "Habib@New2027!", "Habib@New2027!"))
        assertTrue(vm.recoverAdminPasswordWithVerifiedOwnerSuspend("habib1583203@gmail.com", "Habib@New2027!", "Habib@New2027!"))
        assertTrue(vm.isAdminAuthenticated)
        assertTrue(backend.activities.any { it.action == "ADMIN_PASSWORD_RECOVERED" })
    }

    @Test
    fun isAuthorizedForAdminPanel_rejectsNullBlankInvalidAndOrdinaryUids_allowsOnlyBoundOwnerUid() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val backend = SingleOwnerMockBackend(
            authorizedOwnerUid = "owner_habib_uid_1",
            currentSignedInUid = "owner_habib_uid_1",
            currentVerifiedEmail = "habib1583203@gmail.com"
        )
        val vm = AdminViewModel(app).apply { setBackendForTesting(backend) }

        // Establish verified, permanently bound owner UID
        assertTrue(vm.refreshRoleAndAccountState(isSignedInUser = true, currentUserId = "owner_habib_uid_1"))
        assertTrue(vm.authenticateSuspend("4515"))
        assertTrue(vm.completeInitialStrongPasswordSetupSuspend("Habib@Alpha2026!", "Habib@Alpha2026!"))
        assertEquals("owner_habib_uid_1", backend.ownerBoundUid)

        // Null and blank UIDs must always be denied
        assertFalse(vm.isAuthorizedForAdminPanel(isUserSignedIn = true, currentUserId = null))
        assertFalse(vm.isAuthorizedForAdminPanel(isUserSignedIn = true, currentUserId = ""))
        assertFalse(vm.isAuthorizedForAdminPanel(isUserSignedIn = true, currentUserId = "   "))
        assertFalse(vm.canRunSystemHealthCheckNow(isUserSignedIn = true, currentUserId = null))
        assertFalse(vm.canRunSystemHealthCheckNow(isUserSignedIn = true, currentUserId = ""))

        // Malformed, whitespace-padded, local placeholder, and oversized UIDs must be denied
        val invalidUids = listOf(
            "local_user_1",
            "owner_habib_uid_1 ",
            " owner_habib_uid_1",
            "owner/habib",
            "owner uid",
            "owner\$uid",
            "a".repeat(129)
        )
        invalidUids.forEach { badUid ->
            assertFalse("Expected invalid UID rejected: '$badUid'", vm.isAuthorizedForAdminPanel(true, badUid))
            assertFalse("Expected invalid UID blocked for health check: '$badUid'", vm.canRunSystemHealthCheckNow(true, badUid))
        }

        // Signed-out state and ordinary/secondary UIDs must be denied even with valid format
        assertFalse(vm.isAuthorizedForAdminPanel(isUserSignedIn = false, currentUserId = "owner_habib_uid_1"))
        assertFalse(vm.isAuthorizedForAdminPanel(isUserSignedIn = true, currentUserId = "alice_ordinary_uid"))
        assertFalse(vm.isAuthorizedForAdminPanel(isUserSignedIn = true, currentUserId = "second_uid_hijack"))

        // Only the verified, permanently bound owner UID is authorized
        assertTrue(vm.isAuthorizedForAdminPanel(isUserSignedIn = true, currentUserId = "owner_habib_uid_1"))
        assertTrue(vm.canRunSystemHealthCheckNow(isUserSignedIn = true, currentUserId = "owner_habib_uid_1"))

        // When backend cannot confirm a valid verifiedOwnerUid, access must fail closed even if server role check passed
        val nullUidBackend = object : CreatorAdminBackend by backend {
            override suspend fun checkServerAdminRole(): Boolean = true
            override suspend fun verifiedOwnerUid(): String? = null
            override suspend fun verifyOwnerAccess(): OwnerVerificationResult =
                OwnerVerificationResult.BindingInvalidOrMismatch("Backend verified role without returning a valid owner UID.")
        }
        val nullUidVm = AdminViewModel(app).apply { setBackendForTesting(nullUidBackend) }
        assertFalse(nullUidVm.refreshRoleAndAccountState(isSignedInUser = true, currentUserId = "owner_habib_uid_1"))
        assertFalse(nullUidVm.isServerVerifiedAdmin)
        assertFalse(nullUidVm.isAuthorizedForAdminPanel(isUserSignedIn = true, currentUserId = "owner_habib_uid_1"))
        assertFalse(nullUidVm.isAuthorizedForAdminPanel(isUserSignedIn = true, currentUserId = null))
        assertFalse(nullUidVm.isAuthorizedForAdminPanel(isUserSignedIn = true, currentUserId = ""))
    }

    @Test
    fun settingsVisibility_verifiedOwnerSeesAdminPanel_andCanOpenIt() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val backend = SingleOwnerMockBackend(
            authorizedOwnerUid = "owner_habib_uid_1",
            currentSignedInUid = "owner_habib_uid_1",
            currentVerifiedEmail = "habib1583203@gmail.com"
        ).apply { ownerBoundUid = "owner_habib_uid_1" }
        val vm = AdminViewModel(app).apply { setBackendForTesting(backend) }

        assertTrue(vm.refreshRoleAndAccountState(isSignedInUser = true, currentUserId = "owner_habib_uid_1"))
        var openedAdmin = false

        composeRule.setContent {
            AlphaAITheme {
                val authorized = vm.isAuthorizedForAdminPanel(true, "owner_habib_uid_1")
                SettingsScreen(
                    settings = AppSettings(),
                    onUpdateLanguage = { _, _ -> },
                    onToggleAlwaysShowTranslation = {},
                    onToggleDataSaving = {},
                    onToggleNotifications = {},
                    onOpenLiveVoice = {},
                    onOpenProfile = {},
                    showAdminPanelEntry = authorized,
                    onOpenAdminPanel = { if (authorized) openedAdmin = true },
                    onBack = {}
                )
            }
        }

        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("admin_panel_settings_entry"))
        composeRule.onNodeWithTag("admin_panel_settings_entry").assertIsDisplayed().performClick()
        assertTrue(openedAdmin)
    }

    @Test
    fun settingsVisibility_ordinaryAccountSeesNeitherAdminPanelNorDiagnostic() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val backend = SingleOwnerMockBackend(
            authorizedOwnerUid = "owner_habib_uid_1",
            currentSignedInUid = "ordinary_alice_uid",
            currentVerifiedEmail = "alice@example.com"
        ).apply { ownerBoundUid = "owner_habib_uid_1" }
        val vm = AdminViewModel(app).apply { setBackendForTesting(backend) }

        assertFalse(vm.refreshRoleAndAccountState(isSignedInUser = true, currentUserId = "ordinary_alice_uid"))
        assertFalse(vm.shouldShowOwnerDiagnostic(isUserSignedIn = true, userEmail = "alice@example.com"))

        composeRule.setContent {
            AlphaAITheme {
                SettingsScreen(
                    settings = AppSettings(),
                    onUpdateLanguage = { _, _ -> },
                    onToggleAlwaysShowTranslation = {},
                    onToggleDataSaving = {},
                    onToggleNotifications = {},
                    onOpenLiveVoice = {},
                    onOpenProfile = {},
                    showAdminPanelEntry = vm.isAuthorizedForAdminPanel(true, "ordinary_alice_uid"),
                    isCheckingAdminRole = false,
                    adminVerificationDiagnostic = null,
                    onBack = {}
                )
            }
        }

        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("admin_panel_settings_entry").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("admin_verification_diagnostic").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("admin_verification_loading").fetchSemanticsNodes().size)
    }

    @Test
    fun settingsAndBinding_invalidOrMissingOwnerBindingFailsClosedAndShowsOwnerDiagnostic() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val baseBackend = SingleOwnerMockBackend()
        val mismatchBackend = object : CreatorAdminBackend by baseBackend {
            override suspend fun verifyOwnerAccess(): OwnerVerificationResult =
                OwnerVerificationResult.BindingInvalidOrMismatch(
                    "This Google account UID does not match the permanently bound owner UID."
                )
        }
        val vm = AdminViewModel(app).apply { setBackendForTesting(mismatchBackend) }

        assertFalse(vm.refreshRoleAndAccountState(isSignedInUser = true, currentUserId = "second_uid_hijack"))
        assertFalse(vm.isAuthorizedForAdminPanel(isUserSignedIn = true, currentUserId = "second_uid_hijack"))
        assertTrue(vm.shouldShowOwnerDiagnostic(isUserSignedIn = true, userEmail = "habib1583203@gmail.com"))
        assertTrue(vm.ownerDiagnosticMessage?.contains("bound owner UID") == true)

        var retried = false
        composeRule.setContent {
            AlphaAITheme {
                val showDiag = vm.shouldShowOwnerDiagnostic(true, "habib1583203@gmail.com")
                SettingsScreen(
                    settings = AppSettings(),
                    onUpdateLanguage = { _, _ -> },
                    onToggleAlwaysShowTranslation = {},
                    onToggleDataSaving = {},
                    onToggleNotifications = {},
                    onOpenLiveVoice = {},
                    onOpenProfile = {},
                    showAdminPanelEntry = vm.isAuthorizedForAdminPanel(true, "second_uid_hijack"),
                    isCheckingAdminRole = showDiag && vm.isCheckingRole,
                    adminVerificationDiagnostic = if (showDiag && !vm.isCheckingRole) vm.ownerDiagnosticMessage else null,
                    onRetryAdminVerification = { retried = true },
                    onBack = {}
                )
            }
        }

        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("admin_verification_diagnostic"))
        composeRule.onNodeWithTag("admin_verification_diagnostic").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("admin_panel_settings_entry").fetchSemanticsNodes().size)
        composeRule.onNodeWithTag("admin_verification_retry_button").performClick()
        assertTrue(retried)
    }

    @Test
    fun settingsVisibility_asyncVerificationLoadingTransitionsCleanlyToVisibleAdminPanel() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val gate = CompletableDeferred<OwnerVerificationResult>()
        val baseBackend = SingleOwnerMockBackend(
            authorizedOwnerUid = "owner_habib_uid_1",
            currentSignedInUid = "owner_habib_uid_1",
            currentVerifiedEmail = "habib1583203@gmail.com"
        )
        var useTransientError = true
        val asyncBackend = object : CreatorAdminBackend by baseBackend {
            override suspend fun verifyOwnerAccess(): OwnerVerificationResult {
                return if (useTransientError) {
                    OwnerVerificationResult.BackendError("Cannot reach Firebase right now.")
                } else {
                    gate.await()
                }
            }
        }
        val vm = AdminViewModel(app).apply { setBackendForTesting(asyncBackend) }

        composeRule.setContent {
            AlphaAITheme {
                val authorized = vm.isAuthorizedForAdminPanel(true, "owner_habib_uid_1")
                val showDiag = vm.shouldShowOwnerDiagnostic(true, "habib1583203@gmail.com")
                SettingsScreen(
                    settings = AppSettings(),
                    onUpdateLanguage = { _, _ -> },
                    onToggleAlwaysShowTranslation = {},
                    onToggleDataSaving = {},
                    onToggleNotifications = {},
                    onOpenLiveVoice = {},
                    onOpenProfile = {},
                    showAdminPanelEntry = authorized,
                    isCheckingAdminRole = showDiag && vm.isCheckingRole,
                    adminVerificationDiagnostic = if (showDiag && !vm.isCheckingRole) vm.ownerDiagnosticMessage else null,
                    onBack = {}
                )
            }
        }

        // 1. Transient failure shows diagnostic (not permanently hidden without reason)
        assertFalse(vm.refreshRoleAndAccountState(true, "owner_habib_uid_1"))
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("admin_verification_diagnostic"))
        composeRule.onNodeWithTag("admin_verification_diagnostic").assertIsDisplayed()

        // 2. Retry enters loading state and then completes cleanly -> Admin Panel appears!
        useTransientError = false
        val job = launch { vm.refreshRoleAndAccountState(true, "owner_habib_uid_1") }
        testScheduler.runCurrent()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("admin_verification_loading"))
        composeRule.onNodeWithTag("admin_verification_loading").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("admin_panel_settings_entry").fetchSemanticsNodes().size)

        gate.complete(OwnerVerificationResult.Verified(ownerUid = "owner_habib_uid_1", bindingExists = true))
        testScheduler.advanceUntilIdle()
        job.join()
        composeRule.waitForIdle()

        assertTrue(vm.isAuthorizedForAdminPanel(true, "owner_habib_uid_1"))
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("admin_panel_settings_entry"))
        composeRule.onNodeWithTag("admin_panel_settings_entry").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("admin_verification_loading").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("admin_verification_diagnostic").fetchSemanticsNodes().size)
    }

    @Test
    fun navRouteGuard_blocksDirectAdminNavigationForSecondaryAccountWithSameEmail() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val backend = SingleOwnerMockBackend(
            authorizedOwnerUid = "owner_habib_uid_1",
            currentSignedInUid = "second_uid_hijack",
            currentVerifiedEmail = "habib1583203@gmail.com"
        ).apply { ownerBoundUid = "owner_habib_uid_1" }
        val vm = AdminViewModel(app).apply { setBackendForTesting(backend) }

        composeRule.setContent {
            val navController = rememberNavController()
            AlphaAITheme {
                NavHost(navController = navController, startDestination = Screen.AdminPanel.route) {
                    composable(Screen.Chat.route) {
                        androidx.compose.material3.Text("Safe Chat Screen")
                    }
                    composable(Screen.AdminPanel.route) {
                        val authorized = vm.isAuthorizedForAdminPanel(true, "second_uid_hijack")
                        androidx.compose.runtime.LaunchedEffect(vm.isCheckingRole, authorized) {
                            if (!vm.isCheckingRole && !authorized) {
                                navController.navigate(Screen.Chat.route) {
                                    popUpTo(Screen.AdminPanel.route) { inclusive = true }
                                }
                            }
                        }
                        if (authorized) {
                            AdminPanelScreen(viewModel = vm, isUserSignedIn = true, currentUserId = "second_uid_hijack", onBack = {})
                        }
                    }
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("Safe Chat Screen").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithText("Administrator Verification").fetchSemanticsNodes().size)
    }

    @Test
    fun navRouteGuard_blocksDirectAdminNavigationForOrdinaryUsers() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val vm = AdminViewModel(app).apply {
            setBackendForTesting(SingleOwnerMockBackend(currentSignedInUid = "ordinary_user", currentVerifiedEmail = "user@example.com"))
        }

        composeRule.setContent {
            val navController = rememberNavController()
            AlphaAITheme {
                NavHost(navController = navController, startDestination = Screen.AdminPanel.route) {
                    composable(Screen.Chat.route) {
                        androidx.compose.material3.Text("Safe Chat Screen")
                    }
                    composable(Screen.AdminPanel.route) {
                        val authorized = vm.isAuthorizedForAdminPanel(true, "ordinary_user")
                        androidx.compose.runtime.LaunchedEffect(vm.isCheckingRole, authorized) {
                            if (!vm.isCheckingRole && !authorized) {
                                navController.navigate(Screen.Chat.route) {
                                    popUpTo(Screen.AdminPanel.route) { inclusive = true }
                                }
                            }
                        }
                        if (authorized) {
                            AdminPanelScreen(viewModel = vm, isUserSignedIn = true, currentUserId = "ordinary_user", onBack = {})
                        }
                    }
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("Safe Chat Screen").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithText("Administrator Verification").fetchSemanticsNodes().size)
    }

    @Test
    fun universalResponseLanguage_neverCopiesAdminStorageLanguage_andHandlesCrossLingualRetrieval() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val aiRepo = AiRepository(context)
        val orchestrator = CentralAiOrchestrator(aiRepo, db.alphaDao(), db.studentDao())

        val urduBio = AdminKnowledgeRecord(
            id = "urdu_bio",
            title = "تخلیق کار حبیب اللہ کا تعارف",
            content = "حبیب اللہ پاکستان سے ایک دسویں جماعت کے کمپیوٹر سائنس کے طالب علم اور اینڈرائیڈ ڈویلپر ہیں۔",
            visibility = VisibilityLevel.PUBLIC,
            category = "Biography"
        )
        val pashtoProjects = AdminKnowledgeRecord(
            id = "pashto_proj",
            title = "د الفا ای آی پروژه",
            content = "حبيب الله الفا ای آی په کوټلن او جیټ پیک کمپوز کې جوړ کړی دی.",
            visibility = VisibilityLevel.PUBLIC,
            category = "Projects"
        )
        val englishEducation = AdminKnowledgeRecord(
            id = "en_edu",
            title = "Computer Science Studies",
            content = "Habibullah studies Grade 10 Computer Science focusing on Android architecture and Firebase.",
            visibility = VisibilityLevel.PUBLIC,
            category = "Education"
        )
        val privateSecret = AdminKnowledgeRecord(
            id = "priv_secret",
            title = "Private Home Info",
            content = "PRIVATE_LEAK_TOKEN_999",
            visibility = VisibilityLevel.PRIVATE,
            category = "Personal History"
        )
        val adminOnlySecret = AdminKnowledgeRecord(
            id = "admin_secret",
            title = "Admin Infrastructure",
            content = "ADMIN_ONLY_LEAK_TOKEN_888",
            visibility = VisibilityLevel.ADMIN_ONLY,
            category = "Notes & Documents"
        )
        val allRecords = listOf(urduBio, pashtoProjects, englishEducation, privateSecret, adminOnlySecret)
        CreatorKnowledgeManager.replaceAdminRecords(allRecords)

        val settings = AppSettings() // default Auto

        // Case A: Knowledge stored in Urdu + User asks in English -> Reply MUST be English + Urdu record retrieved
        val enQuery = "Tell me about Habibullah's biography and projects."
        val enRecords = orchestrator.selectPublicCreatorKnowledgeForPrompt(enQuery, IntentType.CREATOR_QUERY, allRecords)
        assertTrue(enRecords.any { it.id == "urdu_bio" })
        assertTrue(enRecords.none { it.visibility != VisibilityLevel.PUBLIC })
        val enSystem = aiRepo.buildSystemInstruction(
            intent = IntentType.CREATOR_QUERY,
            userPrompt = enQuery,
            publicCreatorRecords = enRecords
        )
        assertTrue(enSystem.contains("MANDATORY RESPONSE LANGUAGE: Reply exclusively in English"))
        assertTrue(enSystem.contains("Source Language Metadata: Urdu"))
        assertTrue(enSystem.contains("NEVER copy a record's storage language"))
        assertFalse(enSystem.contains("PRIVATE_LEAK_TOKEN_999"))
        assertFalse(enSystem.contains("ADMIN_ONLY_LEAK_TOKEN_888"))

        // Case B: Knowledge stored in English + User asks in Urdu -> Reply MUST be Urdu
        val urQuery = "حبیب اللہ کی تعلیم اور کمپیوٹر سائنس کے بارے میں بتائیں"
        assertEquals(IntentType.CREATOR_QUERY, aiRepo.detectIntent(urQuery))
        val urRecords = orchestrator.selectPublicCreatorKnowledgeForPrompt(urQuery, IntentType.CREATOR_QUERY, allRecords)
        assertTrue(urRecords.any { it.id == "en_edu" })
        val urSystem = aiRepo.buildSystemInstruction(
            intent = IntentType.CREATOR_QUERY,
            userPrompt = urQuery,
            publicCreatorRecords = urRecords
        )
        assertTrue(urSystem.contains("Target Response Language: Urdu"))
        assertTrue(urSystem.contains("MANDATORY RESPONSE LANGUAGE: Reply exclusively in Urdu"))

        // Case C: Knowledge stored in Urdu + User asks in Pashto -> Reply MUST be Pashto
        val psQuery = "د حبیب اللہ د ژوند او تعلیم په اړه راته ووایه"
        assertEquals(IntentType.CREATOR_QUERY, aiRepo.detectIntent(psQuery))
        val psRecords = orchestrator.selectPublicCreatorKnowledgeForPrompt(psQuery, IntentType.CREATOR_QUERY, allRecords)
        assertTrue(psRecords.any { it.id == "urdu_bio" || it.id == "en_edu" })
        val psSystem = aiRepo.buildSystemInstruction(
            intent = IntentType.CREATOR_QUERY,
            userPrompt = psQuery,
            publicCreatorRecords = psRecords
        )
        assertTrue(psSystem.contains("MANDATORY RESPONSE LANGUAGE: Reply exclusively in Pashto"))

        // Case D: Knowledge stored in Pashto + User asks in English -> Reply MUST be English
        val enFromPsQuery = "What Kotlin project did Habibullah build?"
        val enFromPsRecords = orchestrator.selectPublicCreatorKnowledgeForPrompt(enFromPsQuery, IntentType.CREATOR_QUERY, allRecords)
        assertTrue(enFromPsRecords.any { it.id == "pashto_proj" })
        val enFromPsSystem = aiRepo.buildSystemInstruction(
            intent = IntentType.CREATOR_QUERY,
            userPrompt = enFromPsQuery,
            publicCreatorRecords = enFromPsRecords
        )
        assertTrue(enFromPsSystem.contains("Source Language Metadata: Pashto"))
        assertTrue(enFromPsSystem.contains("MANDATORY RESPONSE LANGUAGE: Reply exclusively in English"))

        // Case E: Roman Urdu & Roman Pashto creator queries
        assertEquals("ur-roman", SupportedLanguages.detectLanguageProfile("Habibullah kaun hai aur usne Alpha AI kaise banaya?").languageId)
        assertEquals("ps", SupportedLanguages.detectLanguageProfile("Habibullah sok day aw da Alpha AI cha jor karay?").languageId)

        // Case F: Arabic, Persian, Hindi, Chinese creator queries
        assertEquals("ar", SupportedLanguages.detectLanguageProfile("من هو حبيب الله وماذا طور؟").languageId)
        assertEquals("fa", SupportedLanguages.detectLanguageProfile("سازنده آلفا ای آی کیست و چه چیزی ساخته است؟").languageId)
        assertEquals("hi", SupportedLanguages.detectLanguageProfile("हबीबुल्लाह कौन हैं और उन्होंने क्या बनाया?").languageId)
        assertEquals("zh", SupportedLanguages.detectLanguageProfile("哈比布拉是谁？他开发了什么应用？").languageId)
        assertEquals(IntentType.CREATOR_QUERY, aiRepo.detectIntent("谁创造了Alpha AI？哈比布拉学习什么？"))

        // Case G: Mixed-language dominance + preserving proper names/technical terms
        val engDominantMixed = SupportedLanguages.detectLanguageProfile("Tell me about Habibullah's Kotlin project, yaar please")
        assertEquals("en", engDominantMixed.languageId)
        assertTrue(engDominantMixed.isMixed)

        val mixedScriptEnglish = SupportedLanguages.detectLanguageProfile("Tell me about حبیب اللہ and his Android project")
        assertEquals("en", mixedScriptEnglish.languageId)

        val urduTechMixed = SupportedLanguages.detectLanguageProfile("Habibullah ne Kotlin aur Firebase ke sath kya banaya hai?")
        assertEquals("ur-en", urduTechMixed.languageId)

        // Case H: Uncertain follow-up inherits last clear user language, while clear switch NEVER gets overridden
        val historyUrdu = listOf("user" to "حبیب اللہ کون ہیں؟", "assistant" to "وہ الفا اے آئی کے تخلیق کار ہیں۔")
        val resolvedUncertain = SupportedLanguages.resolveResponseLanguage("Habibullah", historyUrdu)
        assertTrue(resolvedUncertain.fallbackFromHistory)
        assertEquals("ur", resolvedUncertain.profile.languageId)

        val resolvedClearSwitch = SupportedLanguages.resolveResponseLanguage("Now explain his education in English please.", historyUrdu)
        assertFalse(resolvedClearSwitch.fallbackFromHistory)
        assertEquals("en", resolvedClearSwitch.profile.languageId)

        val ambiguousNoHistory = SupportedLanguages.resolveResponseLanguage("???", emptyList())
        assertTrue(ambiguousNoHistory.needsClarification)

        // Preferred language setting remains untouched ("Auto")
        assertEquals(SupportedLanguages.AUTO_OPTION, settings.preferredLanguage)
    }

    @Test
    fun offlineMode_ttsHelper_andCreatorInfoScreen_respectUniversalLanguageAndSourceMetadata() = runTest {
        val urduBio = AdminKnowledgeRecord(
            id = "urdu_bio_off",
            title = "تخلیق کار حبیب اللہ",
            content = "حبیب اللہ پاکستان سے کمپیوٹر سائنس کے طالب علم ہیں۔",
            visibility = VisibilityLevel.PUBLIC,
            category = "Biography"
        )
        val secretPriv = AdminKnowledgeRecord(
            id = "priv_off",
            title = "Hidden Note",
            content = "DO_NOT_LEAK_OFFLINE_PRIVATE",
            visibility = VisibilityLevel.PRIVATE,
            category = "Personal History"
        )
        CreatorKnowledgeManager.replaceAdminRecords(listOf(urduBio, secretPriv))

        // Offline AI: Urdu question receives localized Urdu framing + public record; English question retrieves Urdu record transparently with Source badge
        val offlineEngine = OfflineIntelligenceEngine(db.alphaDao(), db.studentDao())
        val offlineUrdu = offlineEngine.generateOfflineResponse("حبیب اللہ کون ہیں؟", "u1", memoryEnabled = false)
        assertTrue(offlineUrdu.answerText.contains("آف لائن مقامی موڈ"))
        assertFalse(offlineUrdu.answerText.contains("DO_NOT_LEAK_OFFLINE_PRIVATE"))

        val offlineCrossLingual = offlineEngine.generateOfflineResponse("Who is Habibullah?", "u1", memoryEnabled = false)
        assertTrue(offlineCrossLingual.answerText.contains("Offline Local Intelligence Mode"))
        assertTrue(offlineCrossLingual.answerText.contains("Source: Urdu"))
        assertTrue(offlineCrossLingual.answerText.contains("no offline translation model"))
        assertFalse(offlineCrossLingual.answerText.contains("DO_NOT_LEAK_OFFLINE_PRIVATE"))

        // TtsHelper handles Mixed Roman Pashto & English hint cleanly via text script detection
        val (ttsLocale, ttsLabel) = TtsHelper.resolveLocaleAndLabel(
            text = "د حبيب الله پروژه ډېره ښه ده",
            languageHint = "Mixed Roman Pashto & English"
        )
        assertEquals("ps", ttsLocale.language)
        assertEquals("Pashto", ttsLabel)

        // CreatorInfoScreen displays Source metadata without mutating stored Urdu text
        composeRule.setContent {
            AlphaAITheme {
                CreatorInfoScreen(onBack = {})
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("creator_info_list")
            .performScrollToNode(hasText("Source: Urdu", substring = true))
        composeRule.onNodeWithText("Source: Urdu", substring = true).assertIsDisplayed()
    }

    @Test
    fun debugTokenCard_visibleInDebugSettings() {
        assertTrue(isDebugTokenCardAllowed(allowDebugTokenCard = true))
        composeRule.setContent {
            AlphaAITheme {
                SettingsScreen(
                    settings = AppSettings(),
                    onUpdateLanguage = { _, _ -> },
                    onToggleAlwaysShowTranslation = {},
                    onToggleDataSaving = {},
                    onToggleNotifications = {},
                    onOpenLiveVoice = {},
                    onOpenProfile = {},
                    showAdminPanelEntry = false,
                    onBack = {}
                )
            }
        }
        composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("debug_token_card"))
        composeRule.onNodeWithTag("debug_token_card").assertIsDisplayed()
        composeRule.onNodeWithTag("show_debug_token_button").assertIsDisplayed()
    }

    @Test
    fun debugTokenCard_absentWhenReleaseGatedForOrdinaryUsersAndOwner() {
        assertFalse(isDebugTokenCardAllowed(allowDebugTokenCard = false))
        val showAdminEntryState = androidx.compose.runtime.mutableStateOf(false)

        composeRule.setContent {
            AlphaAITheme {
                SettingsDeveloperSecuritySection(
                    showAdminPanelEntry = showAdminEntryState.value,
                    isCheckingAdminRole = false,
                    adminVerificationDiagnostic = null,
                    onRetryAdminVerification = {},
                    onOpenAdminPanel = {},
                    allowDebugTokenCard = false
                )
            }
        }

        // 1. Release gate with ordinary user hides card AND empty header
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("debug_token_card").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("show_debug_token_button").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("App Check Debug Token", substring = true).fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("DEVELOPER & SECURITY", substring = true).fetchSemanticsNodes().size)

        // 2. Release gate with verified owner shows Admin Panel entry ONLY (no debug token card)
        composeRule.runOnUiThread { showAdminEntryState.value = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("admin_panel_settings_entry").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("debug_token_card").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("show_debug_token_button").fetchSemanticsNodes().size)
    }

    @Test
    fun adminPanel_ordinaryAccountRegression_cannotAccessSettingsEntryNavOrAuth() = runTest {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val backend = SingleOwnerMockBackend(
            authorizedOwnerUid = "owner_habib_uid_1",
            currentSignedInUid = "ordinary_user_99",
            currentVerifiedEmail = "ordinary.user@example.com"
        ).apply { ownerBoundUid = "owner_habib_uid_1" }
        val vm = AdminViewModel(app).apply { setBackendForTesting(backend) }

        assertFalse(vm.refreshRoleAndAccountState(isSignedInUser = true, currentUserId = "ordinary_user_99"))
        assertFalse(vm.isServerVerifiedAdmin)
        assertFalse(vm.isAuthorizedForAdminPanel(isUserSignedIn = true, currentUserId = "ordinary_user_99"))
        assertFalse(vm.canRunSystemHealthCheckNow(isUserSignedIn = true, currentUserId = "ordinary_user_99"))
        assertFalse(vm.authenticateSuspend("4515"))
        assertFalse(vm.recoverAdminPasswordWithVerifiedOwnerSuspend("ordinary.user@example.com", "Test@Pass2026!", "Test@Pass2026!"))
        assertFalse(vm.isAdminAuthenticated)

        var openedAdmin = false
        composeRule.setContent {
            val navController = rememberNavController()
            AlphaAITheme {
                NavHost(navController = navController, startDestination = Screen.Settings.route) {
                    composable(Screen.Chat.route) {
                        androidx.compose.material3.Text("Ordinary Safe Chat")
                    }
                    composable(Screen.Settings.route) {
                        val authorized = vm.isAuthorizedForAdminPanel(true, "ordinary_user_99")
                        SettingsScreen(
                            settings = AppSettings(),
                            onUpdateLanguage = { _, _ -> },
                            onToggleAlwaysShowTranslation = {},
                            onToggleDataSaving = {},
                            onToggleNotifications = {},
                            onOpenLiveVoice = {},
                            onOpenProfile = {},
                            showAdminPanelEntry = authorized,
                            isCheckingAdminRole = false,
                            adminVerificationDiagnostic = null,
                            onOpenAdminPanel = { if (authorized) openedAdmin = true },
                            onBack = {}
                        )
                    }
                    composable(Screen.AdminPanel.route) {
                        val authorized = vm.isAuthorizedForAdminPanel(true, "ordinary_user_99")
                        androidx.compose.runtime.LaunchedEffect(authorized) {
                            if (!authorized) {
                                navController.navigate(Screen.Chat.route) {
                                    popUpTo(Screen.AdminPanel.route) { inclusive = true }
                                }
                            }
                        }
                        if (authorized) {
                            AdminPanelScreen(viewModel = vm, isUserSignedIn = true, currentUserId = "ordinary_user_99", onBack = {})
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        assertFalse(openedAdmin)
        assertEquals(0, composeRule.onAllNodesWithTag("admin_panel_settings_entry").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("admin_verification_loading").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("admin_verification_diagnostic").fetchSemanticsNodes().size)
    }
}
