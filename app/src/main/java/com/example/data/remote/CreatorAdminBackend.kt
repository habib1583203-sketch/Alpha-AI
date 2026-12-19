package com.example.data.remote

import android.content.Context
import android.net.Uri
import com.example.model.AdminAccountState
import com.example.model.AdminActivityEntry
import com.example.model.AdminKnowledgeRecord
import com.example.model.AdminMediaRecord
import com.example.model.AdminUserSummary
import com.example.model.VisibilityLevel

/**
 * Abstraction for the server-backed Creator Knowledge, Media Storage, and Admin Auth service.
 * Implemented in production by FirebaseCreatorRepository (Firestore + Firebase Storage).
 */
sealed interface OwnerVerificationResult {
    data class Verified(val ownerUid: String, val bindingExists: Boolean) : OwnerVerificationResult
    data object NotOwner : OwnerVerificationResult
    data class UnverifiedEmail(val email: String) : OwnerVerificationResult
    data class BindingInvalidOrMismatch(val reason: String) : OwnerVerificationResult
    data class BackendError(val reason: String) : OwnerVerificationResult
}

interface CreatorAdminBackend {
    suspend fun checkServerAdminRole(): Boolean
    suspend fun verifiedOwnerUid(): String? = null
    suspend fun verifyOwnerAccess(): OwnerVerificationResult {
        if (!checkServerAdminRole()) return OwnerVerificationResult.NotOwner
        val uid = verifiedOwnerUid()?.takeIf { it.isNotBlank() }
            ?: return OwnerVerificationResult.BindingInvalidOrMismatch(
                "Backend verified role without returning a valid owner UID."
            )
        return OwnerVerificationResult.Verified(ownerUid = uid, bindingExists = true)
    }
    suspend fun fetchAdminAccountState(): Result<AdminAccountState?>
    suspend fun saveStrongAdminPassword(newPassword: String, sessionTimeoutMinutes: Int = 15): Result<AdminAccountState>
    suspend fun recoverAdminPasswordWithVerifiedOwner(
        newPassword: String,
        sessionTimeoutMinutes: Int = 15
    ): Result<AdminAccountState> = saveStrongAdminPassword(newPassword, sessionTimeoutMinutes)
    suspend fun fetchRecentActivity(limit: Long = 20): Result<List<AdminActivityEntry>>
    suspend fun fetchRegisteredUsers(limit: Long = 50): Result<List<AdminUserSummary>>
    suspend fun fetchAllKnowledgeAdmin(): Result<List<AdminKnowledgeRecord>>
    suspend fun fetchPublicCreatorKnowledge(): Result<List<AdminKnowledgeRecord>>
    suspend fun saveKnowledgeRecord(record: AdminKnowledgeRecord): Result<AdminKnowledgeRecord>
    suspend fun deleteKnowledgeRecord(recordId: String): Result<Unit>
    suspend fun fetchAllMediaAdmin(): Result<List<AdminMediaRecord>>
    suspend fun fetchPublicCreatorMedia(): Result<List<AdminMediaRecord>>
    suspend fun uploadCreatorImageAndSave(
        context: Context,
        imageUri: Uri,
        title: String,
        caption: String,
        category: String,
        visibility: VisibilityLevel,
        linkedKnowledgeIds: List<String> = emptyList()
    ): Result<AdminMediaRecord>
    suspend fun saveMediaMetadata(record: AdminMediaRecord): Result<AdminMediaRecord>
    suspend fun deleteMediaRecord(media: AdminMediaRecord): Result<Unit>
    suspend fun logAdminAction(action: String, details: String)
}
