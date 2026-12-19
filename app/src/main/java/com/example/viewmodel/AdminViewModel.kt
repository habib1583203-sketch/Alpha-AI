package com.example.viewmodel

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.remote.CreatorAdminBackend
import com.example.data.remote.FirebaseCreatorRepository
import com.example.data.remote.OwnerVerificationResult
import com.example.model.AdminAccountState
import com.example.model.AdminActivityEntry
import com.example.model.AdminDashboardStats
import com.example.model.AdminKnowledgeRecord
import com.example.model.AdminMediaRecord
import com.example.model.AdminUserSummary
import com.example.model.SystemHealthCommand
import com.example.model.SystemHealthReport
import com.example.model.VisibilityLevel
import com.example.util.AttachmentHelper
import com.example.util.CreatorKnowledgeManager
import com.example.util.PasswordSecurityHelper
import com.example.util.SystemHealthCommandParser
import com.example.util.SystemSelfInspector
import com.example.util.ensureFirebaseInitialized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val ADMIN_VM_TAG = "AdminViewModel"

class AdminViewModel(application: Application) : AndroidViewModel(application) {

    private var customBackend: CreatorAdminBackend? = null
    internal fun setBackendForTesting(backend: CreatorAdminBackend) {
        customBackend = backend
    }

    private fun resolveBackend(): CreatorAdminBackend? {
        customBackend?.let { return it }
        val ctx = getApplication<Application>()
        return try {
            if (ensureFirebaseInitialized(ctx)) FirebaseCreatorRepository(ctx) else null
        } catch (e: Exception) {
            Log.w(ADMIN_VM_TAG, "Firebase creator backend unavailable: ${e.message}")
            null
        }
    }

    private var lastCheckedUserId: String? = null
    private var verificationGeneration: Long = 0L

    var isCheckingRole by mutableStateOf(false)
        private set

    var isServerVerifiedAdmin by mutableStateOf(false)
        private set

    var verifiedOwnerUid by mutableStateOf<String?>(null)
        private set

    var ownerVerificationState by mutableStateOf<OwnerVerificationResult>(OwnerVerificationResult.NotOwner)
        private set

    var ownerDiagnosticMessage by mutableStateOf<String?>(null)
        private set

    var isOwnerBindingPending by mutableStateOf(false)
        private set

    var isInitialSetupPending by mutableStateOf(true)
        private set

    var mustCreateStrongPassword by mutableStateOf(false)
        private set

    var isAdminAuthenticated by mutableStateOf(false)
        private set

    var sessionExpiresAtMs by mutableStateOf(0L)
        private set

    var adminAccountState by mutableStateOf<AdminAccountState?>(null)
        private set

    var isBusy by mutableStateOf(false)
        private set

    var authError by mutableStateOf<String?>(null)
        private set

    var statusMessage by mutableStateOf<String?>(null)
        private set

    var searchQuery by mutableStateOf("")
        private set

    var selectedCategoryFilter by mutableStateOf("All")
        private set

    var selectedVisibilityFilter by mutableStateOf<VisibilityLevel?>(null)
        private set

    var knowledgeRecords by mutableStateOf<List<AdminKnowledgeRecord>>(emptyList())
        private set

    var mediaRecords by mutableStateOf<List<AdminMediaRecord>>(emptyList())
        private set

    var usersList by mutableStateOf<List<AdminUserSummary>>(emptyList())
        private set

    var activityLog by mutableStateOf<List<AdminActivityEntry>>(emptyList())
        private set

    var stats by mutableStateOf(AdminDashboardStats())
        private set

    var systemHealthReport by mutableStateOf<SystemHealthReport?>(null)
        private set

    var isRunningHealthCheck by mutableStateOf(false)
        private set

    var healthCheckError by mutableStateOf<String?>(null)
        private set

    var healthCommandInput by mutableStateOf("")
        private set

    val filteredKnowledgeRecords: List<AdminKnowledgeRecord>
        get() {
            val q = searchQuery.trim().lowercase()
            return knowledgeRecords.filter { rec ->
                val catOk = selectedCategoryFilter == "All" || rec.category.equals(selectedCategoryFilter, ignoreCase = true)
                val visOk = selectedVisibilityFilter == null || rec.visibility == selectedVisibilityFilter
                val searchOk = q.isBlank() ||
                    rec.title.lowercase().contains(q) ||
                    rec.content.lowercase().contains(q) ||
                    rec.category.lowercase().contains(q) ||
                    rec.eventDate.lowercase().contains(q) ||
                    rec.tags.any { it.lowercase().contains(q) } ||
                    (rec.documentName?.lowercase()?.contains(q) == true)
                catOk && visOk && searchOk
            }
        }

    val filteredMediaRecords: List<AdminMediaRecord>
        get() {
            val q = searchQuery.trim().lowercase()
            return mediaRecords.filter { media ->
                val visOk = selectedVisibilityFilter == null || media.visibility == selectedVisibilityFilter
                val searchOk = q.isBlank() ||
                    media.title.lowercase().contains(q) ||
                    media.caption.lowercase().contains(q) ||
                    media.category.lowercase().contains(q)
                visOk && searchOk
            }
        }

    fun clearMessages() {
        authError = null
        statusMessage = null
    }

    fun updateSearchQuery(query: String) {
        searchQuery = query
        touchSessionIfActive()
    }

    fun updateCategoryFilter(category: String) {
        selectedCategoryFilter = category
        touchSessionIfActive()
    }

    fun updateVisibilityFilter(visibility: VisibilityLevel?) {
        selectedVisibilityFilter = visibility
        touchSessionIfActive()
    }

    companion object {
        // Matches firestore.rules isValidId(id) and blocks local offline placeholder IDs.
        private val FIREBASE_UID_REGEX = Regex("^[a-zA-Z0-9_-]{1,128}$")
        private const val LOCAL_OFFLINE_USER_ID = "local_user_1"

        internal fun isValidFirebaseUid(uid: String?): Boolean {
            if (uid.isNullOrBlank()) return false
            if (uid != uid.trim()) return false
            if (uid == LOCAL_OFFLINE_USER_ID) return false
            return FIREBASE_UID_REGEX.matches(uid)
        }
    }

    fun isAuthorizedForAdminPanel(isUserSignedIn: Boolean, currentUserId: String? = null): Boolean {
        if (!isUserSignedIn || !isServerVerifiedAdmin) return false
        val expectedUid = verifiedOwnerUid
        if (!isValidFirebaseUid(expectedUid) || !isValidFirebaseUid(currentUserId)) return false
        return expectedUid == currentUserId
    }

    fun shouldShowOwnerDiagnostic(isUserSignedIn: Boolean, userEmail: String?): Boolean {
        if (!isUserSignedIn) return false
        if (!userEmail.equals(FirebaseCreatorRepository.BOOTSTRAP_ADMIN_EMAIL, ignoreCase = true)) return false
        return isCheckingRole || !ownerDiagnosticMessage.isNullOrBlank()
    }

    suspend fun refreshRoleAndAccountState(
        isSignedInUser: Boolean,
        currentUserId: String? = null
    ): Boolean {
        val generation = ++verificationGeneration
        val accountChanged = !currentUserId.isNullOrBlank() && currentUserId != lastCheckedUserId
        if (!isSignedInUser || accountChanged) {
            isServerVerifiedAdmin = false
            verifiedOwnerUid = null
            ownerVerificationState = OwnerVerificationResult.NotOwner
            ownerDiagnosticMessage = null
            isOwnerBindingPending = false
            resetLockState()
        }
        lastCheckedUserId = currentUserId

        if (!isSignedInUser) {
            if (generation == verificationGeneration) {
                isCheckingRole = false
            }
            return false
        }
        val backend = resolveBackend() ?: run {
            if (generation == verificationGeneration) {
                resetLockState()
                isServerVerifiedAdmin = false
                verifiedOwnerUid = null
                ownerVerificationState = OwnerVerificationResult.BackendError(
                    "Firebase is not initialized in this build, so owner verification cannot run."
                )
                ownerDiagnosticMessage =
                    "Firebase is not initialized in this build, so owner verification cannot run."
                isOwnerBindingPending = false
                isCheckingRole = false
            }
            return false
        }
        isCheckingRole = true
        return try {
            val result = backend.verifyOwnerAccess()
            if (generation != verificationGeneration) {
                return isAuthorizedForAdminPanel(isSignedInUser, currentUserId)
            }
            when (result) {
                is OwnerVerificationResult.Verified -> {
                    if (!isValidFirebaseUid(result.ownerUid)) {
                        isServerVerifiedAdmin = false
                        verifiedOwnerUid = null
                        ownerVerificationState = OwnerVerificationResult.BindingInvalidOrMismatch(
                            "Verified owner UID is missing or invalid."
                        )
                        ownerDiagnosticMessage = "Verified owner UID is missing or invalid."
                        isOwnerBindingPending = false
                        resetLockState()
                        false
                    } else if (!currentUserId.isNullOrBlank() && result.ownerUid != currentUserId) {
                        isServerVerifiedAdmin = false
                        verifiedOwnerUid = null
                        ownerVerificationState = OwnerVerificationResult.BindingInvalidOrMismatch(
                            "Signed-in account UID does not match the bound owner UID."
                        )
                        ownerDiagnosticMessage =
                            "Signed-in account UID does not match the bound owner UID."
                        isOwnerBindingPending = false
                        resetLockState()
                        false
                    } else {
                        isServerVerifiedAdmin = true
                        verifiedOwnerUid = result.ownerUid
                        ownerVerificationState = result
                        ownerDiagnosticMessage = null
                        isOwnerBindingPending = !result.bindingExists

                        val accountRes = backend.fetchAdminAccountState()
                        if (generation != verificationGeneration) {
                            return isAuthorizedForAdminPanel(isSignedInUser, currentUserId)
                        }
                        val account = accountRes.getOrNull()
                        val accountBoundUid = account?.verifiedOwnerUid?.takeIf { it.isNotBlank() }
                        if (accountBoundUid != null && accountBoundUid != result.ownerUid) {
                            isServerVerifiedAdmin = false
                            verifiedOwnerUid = null
                            ownerVerificationState = OwnerVerificationResult.BindingInvalidOrMismatch(
                                "Stored admin account UID does not match the verified owner UID."
                            )
                            ownerDiagnosticMessage =
                                "Stored admin account UID does not match the verified owner UID."
                            isOwnerBindingPending = false
                            resetLockState()
                            return false
                        }
                        adminAccountState = account
                        isInitialSetupPending = account == null || account.mustChangeInitialPin || account.passwordHash.isBlank()
                        if (isInitialSetupPending && isAdminAuthenticated) {
                            isAdminAuthenticated = false
                        }
                        true
                    }
                }
                OwnerVerificationResult.NotOwner -> {
                    isServerVerifiedAdmin = false
                    verifiedOwnerUid = null
                    ownerVerificationState = result
                    ownerDiagnosticMessage = null
                    isOwnerBindingPending = false
                    resetLockState()
                    false
                }
                is OwnerVerificationResult.UnverifiedEmail -> {
                    isServerVerifiedAdmin = false
                    verifiedOwnerUid = null
                    ownerVerificationState = result
                    ownerDiagnosticMessage =
                        "Your Google email is not marked as verified in Firebase Auth. Verify your email, sign in again, and tap Retry."
                    isOwnerBindingPending = false
                    resetLockState()
                    false
                }
                is OwnerVerificationResult.BindingInvalidOrMismatch -> {
                    isServerVerifiedAdmin = false
                    verifiedOwnerUid = null
                    ownerVerificationState = result
                    ownerDiagnosticMessage = result.reason
                    isOwnerBindingPending = false
                    resetLockState()
                    false
                }
                is OwnerVerificationResult.BackendError -> {
                    isServerVerifiedAdmin = false
                    verifiedOwnerUid = null
                    ownerVerificationState = result
                    ownerDiagnosticMessage = result.reason
                    isOwnerBindingPending = false
                    resetLockState()
                    false
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (generation == verificationGeneration) {
                Log.w(ADMIN_VM_TAG, "Role verification error: ${e.message}")
                isServerVerifiedAdmin = false
                verifiedOwnerUid = null
                ownerVerificationState = OwnerVerificationResult.BackendError(
                    "Owner verification failed. Check connectivity and tap Retry."
                )
                ownerDiagnosticMessage =
                    "Owner verification failed. Check connectivity and tap Retry."
                isOwnerBindingPending = false
                resetLockState()
            }
            false
        } finally {
            if (generation == verificationGeneration) {
                isCheckingRole = false
            }
        }
    }

    fun checkSessionTimeout(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (isAdminAuthenticated && sessionExpiresAtMs > 0L && nowMs > sessionExpiresAtMs) {
            logout(reason = "Admin session expired after inactivity. Please re-authenticate.")
            return true
        }
        return false
    }

    fun remainingSessionMinutes(nowMs: Long = System.currentTimeMillis()): Int {
        if (!isAdminAuthenticated || sessionExpiresAtMs <= nowMs) return 0
        return ((sessionExpiresAtMs - nowMs) / 60_000L).toInt().coerceAtLeast(1)
    }

    private fun touchSessionIfActive(nowMs: Long = System.currentTimeMillis()) {
        if (!isAdminAuthenticated) return
        val timeoutMinutes = (adminAccountState?.sessionTimeoutMinutes ?: 15).coerceIn(1, 120)
        sessionExpiresAtMs = nowMs + timeoutMinutes * 60_000L
    }

    suspend fun authenticateSuspend(input: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        authError = null
        statusMessage = null
        val backend = resolveBackend() ?: run {
            authError = "Firebase backend is unavailable."
            return false
        }
        isBusy = true
        return try {
            val verified = backend.checkServerAdminRole()
            isServerVerifiedAdmin = verified
            if (!verified) {
                authError = "Access denied: signed-in account does not hold verified administrator role."
                return false
            }

            val account = backend.fetchAdminAccountState().getOrElse { err ->
                authError = err.localizedMessage ?: "Failed verifying administrator credentials from Firestore."
                return false
            }
            adminAccountState = account
            val setupRequired = account == null || account.mustChangeInitialPin || account.passwordHash.isBlank()
            isInitialSetupPending = setupRequired

            if (setupRequired) {
                if (PasswordSecurityHelper.verifyInitialSetupPin(input)) {
                    mustCreateStrongPassword = true
                    isAdminAuthenticated = false
                    statusMessage = "Initial setup verified. Create a strong administrator password to continue."
                    true
                } else {
                    authError = "Invalid initial setup credentials."
                    false
                }
            } else {
                val safeAccount = account!!
                if (PasswordSecurityHelper.verifyPassword(input, safeAccount.passwordHash, safeAccount.passwordSalt)) {
                    mustCreateStrongPassword = false
                    isAdminAuthenticated = true
                    val timeoutMin = safeAccount.sessionTimeoutMinutes.coerceIn(1, 120)
                    sessionExpiresAtMs = nowMs + timeoutMin * 60_000L
                    backend.logAdminAction("ADMIN_LOGIN", "Verified administrator session opened (${timeoutMin}m TTL).")
                    loadDashboardDataInternal(backend)
                    true
                } else {
                    authError = "Incorrect administrator password."
                    false
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            authError = e.localizedMessage ?: "Authentication error."
            false
        } finally {
            isBusy = false
        }
    }

    fun authenticate(input: String) {
        viewModelScope.launch { authenticateSuspend(input) }
    }

    suspend fun completeInitialStrongPasswordSetupSuspend(
        newPassword: String,
        confirmPassword: String,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        authError = null
        statusMessage = null
        if (!isServerVerifiedAdmin || !mustCreateStrongPassword) {
            authError = "Initial setup step is not active."
            return false
        }
        if (newPassword != confirmPassword) {
            authError = "Passwords do not match."
            return false
        }
        val validation = PasswordSecurityHelper.validateStrongPassword(newPassword)
        if (!validation.isValid) {
            authError = validation.errorMessage
            return false
        }
        val backend = resolveBackend() ?: run {
            authError = "Firebase backend is unavailable."
            return false
        }
        isBusy = true
        return try {
            val saved = backend.saveStrongAdminPassword(newPassword).getOrElse { err ->
                authError = err.localizedMessage ?: "Could not save strong password."
                return false
            }
            adminAccountState = saved
            isInitialSetupPending = false
            mustCreateStrongPassword = false
            isAdminAuthenticated = true
            sessionExpiresAtMs = nowMs + saved.sessionTimeoutMinutes * 60_000L
            statusMessage = "Strong administrator password saved in Firestore."
            loadDashboardDataInternal(backend)
            true
        } catch (e: CancellationException) {
            throw e
        } finally {
            isBusy = false
        }
    }

    fun completeInitialStrongPasswordSetup(newPassword: String, confirmPassword: String) {
        viewModelScope.launch {
            completeInitialStrongPasswordSetupSuspend(newPassword, confirmPassword)
        }
    }

    suspend fun changePasswordSuspend(
        currentPassword: String,
        newPassword: String,
        confirmPassword: String
    ): Boolean {
        authError = null
        statusMessage = null
        if (!ensureActiveSession()) return false
        val account = adminAccountState ?: run {
            authError = "Admin account metadata not loaded."
            return false
        }
        if (!PasswordSecurityHelper.verifyPassword(currentPassword, account.passwordHash, account.passwordSalt)) {
            authError = "Current administrator password is incorrect."
            return false
        }
        if (newPassword != confirmPassword) {
            authError = "New passwords do not match."
            return false
        }
        if (newPassword == currentPassword) {
            authError = "Choose a different password than your current password."
            return false
        }
        val backend = resolveBackend() ?: return false
        isBusy = true
        return try {
            val saved = backend.saveStrongAdminPassword(newPassword, account.sessionTimeoutMinutes).getOrElse { err ->
                authError = err.localizedMessage ?: "Failed to update password."
                return false
            }
            adminAccountState = saved
            touchSessionIfActive()
            statusMessage = "Administrator password updated securely."
            backend.fetchRecentActivity().getOrNull()?.let { activityLog = it }
            true
        } catch (e: CancellationException) {
            throw e
        } finally {
            isBusy = false
        }
    }

    fun changePassword(currentPassword: String, newPassword: String, confirmPassword: String) {
        viewModelScope.launch { changePasswordSuspend(currentPassword, newPassword, confirmPassword) }
    }

    /**
     * Legitimate owner recovery flow: only available to the already server-verified bound owner
     * UID matching the authorized Google email. Never bypasses server verification and forces
     * a new strong PBKDF2 password.
     */
    suspend fun recoverAdminPasswordWithVerifiedOwnerSuspend(
        confirmedOwnerEmail: String,
        newPassword: String,
        confirmPassword: String,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        authError = null
        statusMessage = null
        if (!isServerVerifiedAdmin) {
            authError = "Recovery denied: only the server-verified owner account may recover admin access."
            return false
        }
        val backend = resolveBackend() ?: run {
            authError = "Firebase backend is unavailable."
            return false
        }
        val stillVerified = try {
            backend.checkServerAdminRole()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (!stillVerified) {
            isServerVerifiedAdmin = false
            verifiedOwnerUid = null
            resetLockState()
            authError = "Server verification failed: signed-in account is not the authorized owner."
            return false
        }
        val expectedEmail = adminAccountState?.adminEmail
            ?.takeIf { it.isNotBlank() }
            ?: FirebaseCreatorRepository.BOOTSTRAP_ADMIN_EMAIL
        if (!confirmedOwnerEmail.trim().equals(expectedEmail, ignoreCase = true)) {
            authError = "Owner email confirmation does not match the authorized owner account."
            return false
        }
        if (newPassword != confirmPassword) {
            authError = "New passwords do not match."
            return false
        }
        val validation = PasswordSecurityHelper.validateStrongPassword(newPassword)
        if (!validation.isValid) {
            authError = validation.errorMessage
            return false
        }
        isBusy = true
        return try {
            val saved = backend.recoverAdminPasswordWithVerifiedOwner(
                newPassword = newPassword,
                sessionTimeoutMinutes = adminAccountState?.sessionTimeoutMinutes ?: 15
            ).getOrElse { err ->
                authError = err.localizedMessage ?: "Owner password recovery failed."
                return false
            }
            adminAccountState = saved
            isInitialSetupPending = false
            mustCreateStrongPassword = false
            isAdminAuthenticated = true
            sessionExpiresAtMs = nowMs + saved.sessionTimeoutMinutes * 60_000L
            statusMessage = "Administrator password recovered cleanly via verified owner account."
            loadDashboardDataInternal(backend)
            true
        } catch (e: CancellationException) {
            throw e
        } finally {
            isBusy = false
        }
    }

    fun recoverAdminPasswordWithVerifiedOwner(
        confirmedOwnerEmail: String,
        newPassword: String,
        confirmPassword: String
    ) {
        viewModelScope.launch {
            recoverAdminPasswordWithVerifiedOwnerSuspend(confirmedOwnerEmail, newPassword, confirmPassword)
        }
    }

    fun logout(reason: String? = null) {
        val backend = resolveBackend()
        if (isAdminAuthenticated && backend != null) {
            viewModelScope.launch {
                runCatching { backend.logAdminAction("ADMIN_LOGOUT", reason ?: "Manual secure logout.") }
            }
        }
        resetLockState()
        if (!reason.isNullOrBlank()) {
            authError = reason
        }
    }

    private fun resetLockState() {
        isAdminAuthenticated = false
        mustCreateStrongPassword = false
        sessionExpiresAtMs = 0L
        adminAccountState = null
        knowledgeRecords = emptyList()
        mediaRecords = emptyList()
        usersList = emptyList()
        activityLog = emptyList()
        systemHealthReport = null
        healthCheckError = null
        isRunningHealthCheck = false
        healthCommandInput = ""
        CreatorKnowledgeManager.clearAdminOnlyRecords()
    }

    private fun ensureActiveSession(): Boolean {
        if (!isServerVerifiedAdmin || !isAdminAuthenticated) {
            authError = "Authenticated administrator session required."
            return false
        }
        if (checkSessionTimeout()) return false
        touchSessionIfActive()
        return true
    }

    fun refreshDashboardData() {
        viewModelScope.launch {
            if (!ensureActiveSession()) return@launch
            val backend = resolveBackend() ?: return@launch
            isBusy = true
            try {
                loadDashboardDataInternal(backend)
            } finally {
                isBusy = false
            }
        }
    }

    private suspend fun loadDashboardDataInternal(backend: CreatorAdminBackend) {
        val knowledgeRes = backend.fetchAllKnowledgeAdmin()
        val mediaRes = backend.fetchAllMediaAdmin()
        val usersRes = backend.fetchRegisteredUsers()
        val activityRes = backend.fetchRecentActivity()

        knowledgeRes.getOrNull()?.let { list ->
            knowledgeRecords = list
            CreatorKnowledgeManager.replaceAdminRecords(list)
        }
        mediaRes.getOrNull()?.let { list ->
            mediaRecords = list
            CreatorKnowledgeManager.replaceSyncedPublicMedia(list.filter { it.visibility == VisibilityLevel.PUBLIC })
        }
        usersRes.getOrNull()?.let { usersList = it }
        activityRes.getOrNull()?.let { activityLog = it }

        val firstErr = knowledgeRes.exceptionOrNull() ?: mediaRes.exceptionOrNull()
        if (firstErr != null) {
            authError = "Cloud sync error: ${firstErr.localizedMessage}"
        }
        refreshStats()
    }

    suspend fun saveKnowledgeRecordSuspend(record: AdminKnowledgeRecord): Boolean {
        if (!ensureActiveSession()) return false
        val backend = resolveBackend() ?: return false
        isBusy = true
        authError = null
        return try {
            val saved = backend.saveKnowledgeRecord(record).getOrElse { err ->
                authError = err.localizedMessage ?: "Failed saving knowledge record."
                return false
            }
            val updatedList = (knowledgeRecords.filterNot { it.id == saved.id } + saved)
                .sortedByDescending { it.updatedAt }
            knowledgeRecords = updatedList
            CreatorKnowledgeManager.replaceAdminRecords(updatedList)
            backend.fetchRecentActivity().getOrNull()?.let { activityLog = it }
            refreshStats()
            statusMessage = "Saved \"${saved.title}\" (${saved.visibility.name})."
            true
        } catch (e: CancellationException) {
            throw e
        } finally {
            isBusy = false
        }
    }

    fun saveKnowledgeRecord(record: AdminKnowledgeRecord) {
        viewModelScope.launch { saveKnowledgeRecordSuspend(record) }
    }

    suspend fun extractDocumentForKnowledge(uri: Uri): Result<Pair<String, String>> {
        val ctx = getApplication<Application>()
        val pending = AttachmentHelper.inspectUri(ctx, uri)
        val prepared = AttachmentHelper.persistAndPrepareForAi(ctx, pending, "creator_admin_docs")
            ?: return Result.failure(IllegalArgumentException("Unable to open selected document."))
        val warning = prepared.rejectionOrLimitMessage
        val extracted = prepared.textSnippet?.trim().orEmpty()
        return if (extracted.isNotBlank()) {
            Result.success(Pair(prepared.fileName, extracted.take(20_000)))
        } else {
            Result.failure(
                IllegalArgumentException(
                    warning ?: "Document '${prepared.fileName}' contains no extractable plain text."
                )
            )
        }
    }

    suspend fun deleteKnowledgeRecordSuspend(id: String): Boolean {
        if (!ensureActiveSession()) return false
        val backend = resolveBackend() ?: return false
        isBusy = true
        authError = null
        return try {
            backend.deleteKnowledgeRecord(id).getOrElse { err ->
                authError = err.localizedMessage ?: "Failed deleting record."
                return false
            }
            val updatedList = knowledgeRecords.filterNot { it.id == id }
            knowledgeRecords = updatedList
            CreatorKnowledgeManager.replaceAdminRecords(updatedList)
            backend.fetchRecentActivity().getOrNull()?.let { activityLog = it }
            refreshStats()
            statusMessage = "Knowledge record deleted."
            true
        } catch (e: CancellationException) {
            throw e
        } finally {
            isBusy = false
        }
    }

    fun deleteKnowledgeRecord(id: String) {
        viewModelScope.launch { deleteKnowledgeRecordSuspend(id) }
    }

    suspend fun uploadMediaFromUriSuspend(
        uri: Uri,
        title: String,
        caption: String,
        category: String,
        visibility: VisibilityLevel,
        linkedKnowledgeIds: List<String> = emptyList()
    ): Boolean {
        if (!ensureActiveSession()) return false
        val backend = resolveBackend() ?: return false
        isBusy = true
        authError = null
        return try {
            val saved = backend.uploadCreatorImageAndSave(
                context = getApplication(),
                imageUri = uri,
                title = title,
                caption = caption,
                category = category,
                visibility = visibility,
                linkedKnowledgeIds = linkedKnowledgeIds
            ).getOrElse { err ->
                authError = err.localizedMessage ?: "Failed uploading photo to Firebase Storage."
                return false
            }
            val updatedMedia = (mediaRecords.filterNot { it.id == saved.id } + saved)
                .sortedByDescending { it.updatedAt }
            mediaRecords = updatedMedia
            CreatorKnowledgeManager.replaceSyncedPublicMedia(updatedMedia.filter { it.visibility == VisibilityLevel.PUBLIC })
            backend.fetchRecentActivity().getOrNull()?.let { activityLog = it }
            refreshStats()
            statusMessage = "Uploaded \"${saved.title}\" (${saved.visibility.name})."
            true
        } catch (e: CancellationException) {
            throw e
        } finally {
            isBusy = false
        }
    }

    fun uploadMediaFromUri(
        uri: Uri,
        title: String,
        caption: String,
        category: String,
        visibility: VisibilityLevel,
        linkedKnowledgeIds: List<String> = emptyList()
    ) {
        viewModelScope.launch {
            uploadMediaFromUriSuspend(uri, title, caption, category, visibility, linkedKnowledgeIds)
        }
    }

    suspend fun saveMediaMetadataSuspend(record: AdminMediaRecord): Boolean {
        if (!ensureActiveSession()) return false
        val backend = resolveBackend() ?: return false
        isBusy = true
        authError = null
        return try {
            val saved = backend.saveMediaMetadata(record).getOrElse { err ->
                authError = err.localizedMessage ?: "Failed saving media metadata."
                return false
            }
            val updatedMedia = (mediaRecords.filterNot { it.id == saved.id } + saved)
                .sortedByDescending { it.updatedAt }
            mediaRecords = updatedMedia
            CreatorKnowledgeManager.replaceSyncedPublicMedia(updatedMedia.filter { it.visibility == VisibilityLevel.PUBLIC })
            backend.fetchRecentActivity().getOrNull()?.let { activityLog = it }
            refreshStats()
            statusMessage = "Saved media \"${saved.title}\" (${saved.visibility.name})."
            true
        } catch (e: CancellationException) {
            throw e
        } finally {
            isBusy = false
        }
    }

    fun saveMediaMetadata(record: AdminMediaRecord) {
        viewModelScope.launch { saveMediaMetadataSuspend(record) }
    }

    suspend fun deleteMediaRecordSuspend(media: AdminMediaRecord): Boolean {
        if (!ensureActiveSession()) return false
        val backend = resolveBackend() ?: return false
        isBusy = true
        authError = null
        return try {
            backend.deleteMediaRecord(media).getOrElse { err ->
                authError = err.localizedMessage ?: "Failed removing media."
                return false
            }
            val updatedMedia = mediaRecords.filterNot { it.id == media.id }
            mediaRecords = updatedMedia
            CreatorKnowledgeManager.replaceSyncedPublicMedia(updatedMedia.filter { it.visibility == VisibilityLevel.PUBLIC })
            backend.fetchRecentActivity().getOrNull()?.let { activityLog = it }
            refreshStats()
            statusMessage = "Removed media \"${media.title}\"."
            true
        } catch (e: CancellationException) {
            throw e
        } finally {
            isBusy = false
        }
    }

    fun deleteMediaRecord(media: AdminMediaRecord) {
        viewModelScope.launch { deleteMediaRecordSuspend(media) }
    }

    private fun refreshStats() {
        val pubKnowledge = knowledgeRecords.count { it.visibility == VisibilityLevel.PUBLIC }
        val privKnowledge = knowledgeRecords.count { it.visibility == VisibilityLevel.PRIVATE }
        val adminOnlyKnowledge = knowledgeRecords.count { it.visibility == VisibilityLevel.ADMIN_ONLY }
        val pubMedia = mediaRecords.count { it.visibility == VisibilityLevel.PUBLIC }
        val restrictedMedia = mediaRecords.count { it.visibility != VisibilityLevel.PUBLIC }
        stats = AdminDashboardStats(
            totalUsers = usersList.size,
            activeUsers = usersList.size,
            totalPublicKnowledge = pubKnowledge,
            totalPrivateKnowledge = privKnowledge,
            totalAdminOnlyKnowledge = adminOnlyKnowledge,
            totalPublicMedia = pubMedia,
            totalRestrictedMedia = restrictedMedia,
            totalMedia = mediaRecords.size,
            securityStatus = if (isServerVerifiedAdmin) {
                "Verified Admin • PBKDF2 + Zero-Trust Rules"
            } else {
                "Restricted"
            }
        )
    }

    // --- System Self-Inspection & Health Check (Admin-Only) ---

    fun updateHealthCommandInput(value: String) {
        healthCommandInput = value
        touchSessionIfActive()
    }

    fun clearHealthMessages() {
        healthCheckError = null
    }

    fun canRunSystemHealthCheckNow(isUserSignedIn: Boolean, currentUserId: String?): Boolean {
        if (checkSessionTimeout()) return false
        return isAuthorizedForAdminPanel(isUserSignedIn, currentUserId) && isAdminAuthenticated
    }

    suspend fun runSystemHealthCheckSuspend(
        rawCommand: String = "Check your complete system.",
        currentUserId: String = verifiedOwnerUid ?: "local_user_1",
        workspaceRootOverride: java.io.File? = null
    ): Result<SystemHealthReport> {
        healthCheckError = null
        if (!ensureActiveSession()) {
            val msg = "Verified and unlocked Administrator session is required for system self-inspection."
            healthCheckError = msg
            return Result.failure(SecurityException(msg))
        }

        val parsed: SystemHealthCommand = SystemHealthCommandParser.parse(rawCommand)
            ?: SystemHealthCommand(
                category = com.example.model.DiagnosticCategory.FULL_REPORT,
                label = "Complete System Check",
                rawInput = rawCommand.ifBlank { "Check your complete system." }
            )

        isRunningHealthCheck = true
        return try {
            val result = SystemSelfInspector.runInspection(
                context = getApplication(),
                command = parsed,
                currentUserId = currentUserId,
                isAuthorizedAdmin = isServerVerifiedAdmin && isAdminAuthenticated,
                workspaceRootOverride = workspaceRootOverride
            )
            result.onSuccess { report ->
                systemHealthReport = report
                statusMessage = "System check complete (${report.overallScore}/100 • ${report.issues.size} advisory item(s))."
                val backend = resolveBackend()
                if (backend != null) {
                    runCatching {
                        backend.logAdminAction(
                            "SYSTEM_HEALTH_CHECK",
                            "Ran ${parsed.category.name} inspection (score ${report.overallScore}/100, ${report.passedTestsCount}/${report.selfTests.size} self-tests passed)."
                        )
                    }
                    runCatching {
                        backend.fetchRecentActivity().getOrNull()?.let { activityLog = it }
                    }
                }
            }.onFailure { err ->
                healthCheckError = err.localizedMessage ?: "System self-inspection failed."
            }
            result
        } catch (e: CancellationException) {
            throw e
        } finally {
            isRunningHealthCheck = false
        }
    }

    fun runSystemHealthCheck(rawCommand: String, currentUserId: String? = null) {
        val uid = currentUserId ?: verifiedOwnerUid ?: "local_user_1"
        viewModelScope.launch {
            runSystemHealthCheckSuspend(rawCommand = rawCommand, currentUserId = uid)
        }
    }
}
