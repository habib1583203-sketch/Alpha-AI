package com.example.data.remote

import android.content.Context
import android.net.Uri
import android.util.Log
import com.aistudio.alphaai.phrone.R
import com.example.model.AdminAccountState
import com.example.model.AdminActivityEntry
import com.example.model.AdminKnowledgeRecord
import com.example.model.AdminMediaRecord
import com.example.model.AdminUserSummary
import com.example.model.CreatorKnowledgeCategories
import com.example.model.VisibilityLevel
import com.example.util.PasswordSecurityHelper
import com.example.util.ensureFirebaseInitialized
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import com.google.firebase.storage.FirebaseStorage
import com.google.firebase.storage.StorageException
import com.google.firebase.storage.storage
import com.google.firebase.storage.storageMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.UUID

private const val CREATOR_REPO_TAG = "FirebaseCreatorRepo"

class FirebaseCreatorRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth,
    private val storage: FirebaseStorage = Firebase.storage
) : CreatorAdminBackend {
    constructor(context: Context) : this(
        db = run {
            val appCtx = context.applicationContext
            ensureFirebaseInitialized(appCtx)
            FirebaseFirestore.getInstance(appCtx.getString(R.string.firestore_database_id))
        }
    )

    companion object {
        const val BOOTSTRAP_ADMIN_EMAIL = "habib1583203@gmail.com"
        const val DEFAULT_SESSION_TIMEOUT_MINUTES = 15

        fun sanitizeDocId(raw: String): String {
            val cleaned = raw.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").take(128)
            return cleaned.ifBlank { "rec_${System.currentTimeMillis()}" }
        }

        fun storageFolderForVisibility(visibility: VisibilityLevel): String {
            return when (visibility) {
                VisibilityLevel.PUBLIC -> "public"
                VisibilityLevel.PRIVATE -> "private"
                VisibilityLevel.ADMIN_ONLY -> "admin_only"
            }
        }
    }

    fun currentUser(): FirebaseUser? = auth.currentUser

    /**
     * Checks server-backed single-owner admin authorization:
     * 1) Verified Google account matching `BOOTSTRAP_ADMIN_EMAIL` (`email_verified == true`).
     * 2) Once `/admin_owner/primary` exists, `request.auth.uid` MUST match the immutable `ownerUid`.
     * 3) If `/admins/{uid}` exists, `isAdmin == true && adminUid == user.uid`.
     */
    override suspend fun checkServerAdminRole(): Boolean =
        verifyOwnerAccess(auth.currentUser) is OwnerVerificationResult.Verified

    override suspend fun verifiedOwnerUid(): String? {
        return when (val result = verifyOwnerAccess(auth.currentUser)) {
            is OwnerVerificationResult.Verified -> result.ownerUid
            else -> null
        }
    }

    override suspend fun verifyOwnerAccess(): OwnerVerificationResult =
        verifyOwnerAccess(auth.currentUser)

    suspend fun checkServerAdminRole(user: FirebaseUser? = auth.currentUser): Boolean =
        verifyOwnerAccess(user) is OwnerVerificationResult.Verified

    suspend fun verifyOwnerAccess(user: FirebaseUser? = auth.currentUser): OwnerVerificationResult {
        if (user == null) return OwnerVerificationResult.NotOwner
        val isEmailMatch = user.email?.equals(BOOTSTRAP_ADMIN_EMAIL, ignoreCase = true) == true
        if (!isEmailMatch) return OwnerVerificationResult.NotOwner

        // Re-check cached emailVerified flag once via server reload for the configured owner account.
        val verifiedUser = if (!user.isEmailVerified) {
            try {
                user.reload().await()
                auth.currentUser ?: user
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(CREATOR_REPO_TAG, "Owner email verification reload failed: ${e.message}")
                user
            }
        } else {
            user
        }

        if (!verifiedUser.isEmailVerified) {
            return OwnerVerificationResult.UnverifiedEmail(verifiedUser.email.orEmpty())
        }

        val uid = verifiedUser.uid
        if (uid.isBlank() || uid != uid.trim() || !Regex("^[a-zA-Z0-9_-]{1,128}$").matches(uid)) {
            return OwnerVerificationResult.BindingInvalidOrMismatch("Signed-in Firebase UID is invalid.")
        }

        return try {
            val ownerDoc = db.collection("admin_owner").document("primary").get().await()
            val bindingExists = ownerDoc.exists()
            if (bindingExists) {
                val locked = ownerDoc.getBoolean("isOwnerLocked") == true
                val boundUid = ownerDoc.getString("ownerUid").orEmpty()
                val boundEmail = ownerDoc.getString("ownerEmail")
                val emailOk = boundEmail == null || boundEmail.equals(BOOTSTRAP_ADMIN_EMAIL, ignoreCase = true)
                if (!locked || boundUid.isBlank() || !emailOk) {
                    return OwnerVerificationResult.BindingInvalidOrMismatch(
                        "The /admin_owner/primary binding document is invalid or unlocked."
                    )
                }
                if (boundUid != uid) {
                    return OwnerVerificationResult.BindingInvalidOrMismatch(
                        "This Google account UID does not match the permanently bound owner UID."
                    )
                }
            }
            val doc = db.collection("admins").document(uid).get().await()
            if (doc.exists()) {
                val isAdminFlag = doc.getBoolean("isAdmin") == true
                val docUid = doc.getString("adminUid") ?: uid
                if (!isAdminFlag || docUid != uid) {
                    return OwnerVerificationResult.BindingInvalidOrMismatch(
                        "The /admins document is disabled or does not match the owner UID."
                    )
                }
            }
            OwnerVerificationResult.Verified(ownerUid = uid, bindingExists = bindingExists)
        } catch (e: CancellationException) {
            throw e
        } catch (e: com.google.firebase.firestore.FirebaseFirestoreException) {
            Log.w(CREATOR_REPO_TAG, "Admin role lookup error (${e.code}): ${e.message}")
            when (e.code) {
                com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED ->
                    OwnerVerificationResult.BackendError(
                        "Firestore denied owner verification (PERMISSION_DENIED). Confirm security rules are deployed, App Check is valid, and this account matches /admin_owner/primary."
                    )
                com.google.firebase.firestore.FirebaseFirestoreException.Code.UNAVAILABLE,
                com.google.firebase.firestore.FirebaseFirestoreException.Code.DEADLINE_EXCEEDED ->
                    OwnerVerificationResult.BackendError(
                        "Cannot reach Firebase right now. Check your connection and tap Retry."
                    )
                com.google.firebase.firestore.FirebaseFirestoreException.Code.UNAUTHENTICATED ->
                    OwnerVerificationResult.BackendError(
                        "Firebase authentication or App Check verification failed. Sign in again and retry."
                    )
                else ->
                    OwnerVerificationResult.BackendError(
                        "Owner verification failed (${e.code.name}). Tap Retry to try again."
                    )
            }
        } catch (e: Exception) {
            Log.w(CREATOR_REPO_TAG, "Admin role lookup error: ${e.message}")
            OwnerVerificationResult.BackendError(
                "Owner verification could not complete. Check connectivity and tap Retry."
            )
        }
    }

    private suspend fun ensureOwnerBindingDocument(user: FirebaseUser) {
        val ownerRef = db.collection("admin_owner").document("primary")
        val ownerSnap = ownerRef.get().await()
        if (!ownerSnap.exists()) {
            ownerRef.set(
                mapOf(
                    "ownerUid" to user.uid,
                    "ownerEmail" to BOOTSTRAP_ADMIN_EMAIL,
                    "isOwnerLocked" to true,
                    "boundAt" to FieldValue.serverTimestamp()
                )
            ).await()
        } else {
            val locked = ownerSnap.getBoolean("isOwnerLocked") == true
            val boundUid = ownerSnap.getString("ownerUid").orEmpty()
            val boundEmail = ownerSnap.getString("ownerEmail")
            val emailOk = boundEmail == null || boundEmail.equals(BOOTSTRAP_ADMIN_EMAIL, ignoreCase = true)
            if (!locked || boundUid.isBlank() || boundUid != user.uid || !emailOk) {
                throw SecurityException("Administrator ownership is permanently locked to the authorized owner UID.")
            }
        }
    }

    private suspend fun requireVerifiedAdmin(): FirebaseUser {
        val user = auth.currentUser
            ?: throw SecurityException("Google Sign-In with the administrator account is required.")
        when (val result = verifyOwnerAccess(user)) {
            is OwnerVerificationResult.Verified -> return user
            is OwnerVerificationResult.UnverifiedEmail ->
                throw SecurityException("Owner Google account email must be verified.")
            is OwnerVerificationResult.BindingInvalidOrMismatch ->
                throw SecurityException(result.reason)
            is OwnerVerificationResult.BackendError ->
                throw SecurityException(result.reason)
            OwnerVerificationResult.NotOwner ->
                throw SecurityException("Permission denied: verified administrator role is required.")
        }
    }

    override suspend fun fetchAdminAccountState(): Result<AdminAccountState?> {
        return try {
            val user = requireVerifiedAdmin()
            val snap = db.collection("admins").document(user.uid).get().await()
            if (!snap.exists()) {
                Result.success(null)
            } else {
                Result.success(docToAdminAccount(snap))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(CREATOR_REPO_TAG, "Failed to load admin account state", e)
            Result.failure(e)
        }
    }

    /**
     * Completes first-time setup or updates admin password using salted PBKDF2WithHmacSHA256.
     * Never writes plaintext passwords or the initial setup PIN to Firestore.
     */
    override suspend fun saveStrongAdminPassword(
        newPassword: String,
        sessionTimeoutMinutes: Int
    ): Result<AdminAccountState> = upsertAdminPasswordInternal(
        newPassword = newPassword,
        sessionTimeoutMinutes = sessionTimeoutMinutes,
        auditAction = null
    )

    /**
     * Owner-only password recovery gated by verified Google owner identity + immutable owner UID lock.
     * Ordinary users or unverified sessions cannot invoke this path in client or Firestore rules.
     */
    override suspend fun recoverAdminPasswordWithVerifiedOwner(
        newPassword: String,
        sessionTimeoutMinutes: Int
    ): Result<AdminAccountState> = upsertAdminPasswordInternal(
        newPassword = newPassword,
        sessionTimeoutMinutes = sessionTimeoutMinutes,
        auditAction = "ADMIN_PASSWORD_RECOVERED" to "Administrator password recovered via verified single-owner Google account."
    )

    private suspend fun upsertAdminPasswordInternal(
        newPassword: String,
        sessionTimeoutMinutes: Int,
        auditAction: Pair<String, String>?
    ): Result<AdminAccountState> {
        return try {
            val user = requireVerifiedAdmin()
            val validation = PasswordSecurityHelper.validateStrongPassword(newPassword)
            if (!validation.isValid) {
                return Result.failure(IllegalArgumentException(validation.errorMessage ?: "Weak password."))
            }
            ensureOwnerBindingDocument(user)
            val hashed = PasswordSecurityHelper.hashPassword(newPassword)
            val safeTimeout = sessionTimeoutMinutes.coerceIn(1, 120)
            val docRef = db.collection("admins").document(user.uid)
            val existing = docRef.get().await()
            val email = (user.email ?: BOOTSTRAP_ADMIN_EMAIL).take(200)

            if (!existing.exists()) {
                val createPayload = mapOf(
                    "adminUid" to user.uid,
                    "adminEmail" to email,
                    "isAdmin" to true,
                    "passwordHash" to hashed.hashHex,
                    "passwordSalt" to hashed.saltHex,
                    "hashAlgorithm" to hashed.algorithm,
                    "mustChangeInitialPin" to false,
                    "sessionTimeoutMinutes" to safeTimeout,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                docRef.set(createPayload).await()
                val (act, det) = auditAction ?: ("INITIAL_SETUP_COMPLETED" to "Bound owner UID and replaced temporary setup PIN with salted PBKDF2 password.")
                logAdminActivity(user.uid, act, det)
            } else {
                val updatePayload = mapOf(
                    "adminEmail" to email,
                    "passwordHash" to hashed.hashHex,
                    "passwordSalt" to hashed.saltHex,
                    "hashAlgorithm" to hashed.algorithm,
                    "mustChangeInitialPin" to false,
                    "sessionTimeoutMinutes" to safeTimeout,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                docRef.update(updatePayload).await()
                val (act, det) = auditAction ?: ("PASSWORD_CHANGED" to "Administrator password rotated with PBKDF2WithHmacSHA256.")
                logAdminActivity(user.uid, act, det)
            }

            Result.success(
                AdminAccountState(
                    adminUid = user.uid,
                    adminEmail = email,
                    isAdmin = true,
                    passwordHash = hashed.hashHex,
                    passwordSalt = hashed.saltHex,
                    hashAlgorithm = hashed.algorithm,
                    mustChangeInitialPin = false,
                    sessionTimeoutMinutes = safeTimeout,
                    updatedAtMs = System.currentTimeMillis(),
                    verifiedOwnerUid = user.uid,
                    ownerLocked = true
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(CREATOR_REPO_TAG, "Failed saving admin password", e)
            Result.failure(e)
        }
    }

    override suspend fun logAdminAction(action: String, details: String) {
        val uid = auth.currentUser?.uid ?: return
        logAdminActivity(uid, action, details)
    }

    suspend fun logAdminActivity(adminUid: String, action: String, details: String) {
        try {
            val actId = sanitizeDocId("act_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}")
            db.collection("admins").document(adminUid)
                .collection("activity").document(actId)
                .set(
                    mapOf(
                        "adminUid" to adminUid,
                        "action" to action.take(80),
                        "details" to details.take(500),
                        "createdAt" to FieldValue.serverTimestamp()
                    )
                ).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(CREATOR_REPO_TAG, "Audit log skipped: ${e.message}")
        }
    }

    override suspend fun fetchRecentActivity(limit: Long): Result<List<AdminActivityEntry>> {
        return try {
            val user = requireVerifiedAdmin()
            val snap = db.collection("admins").document(user.uid)
                .collection("activity")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .limit(limit)
                .get()
                .await()
            val list = snap.documents.mapNotNull { doc ->
                AdminActivityEntry(
                    id = doc.id,
                    action = doc.getString("action") ?: return@mapNotNull null,
                    details = doc.getString("details") ?: "",
                    timestampMs = doc.getTimestamp("createdAt")?.toDate()?.time ?: System.currentTimeMillis()
                )
            }
            Result.success(list)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun fetchRegisteredUsers(limit: Long): Result<List<AdminUserSummary>> {
        return try {
            requireVerifiedAdmin()
            val snap = db.collection("users").limit(limit).get().await()
            val users = snap.documents.mapNotNull { doc ->
                val uid = doc.getString("userId") ?: doc.id
                AdminUserSummary(
                    userId = uid,
                    displayName = doc.getString("displayName") ?: "Alpha User",
                    email = doc.getString("email") ?: "Hidden / Not Provided",
                    updatedAtMs = doc.getTimestamp("updatedAt")?.toDate()?.time ?: 0L
                )
            }.sortedByDescending { it.updatedAtMs }
            Result.success(users)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Admin-only full list (PUBLIC + PRIVATE + ADMIN_ONLY).
     */
    override suspend fun fetchAllKnowledgeAdmin(): Result<List<AdminKnowledgeRecord>> {
        return try {
            requireVerifiedAdmin()
            val snap = db.collection("creator_knowledge").get().await()
            val list = snap.documents.mapNotNull { docToKnowledgeRecord(it) }
                .sortedByDescending { it.updatedAt }
            Result.success(list)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Public-only query allowed for ALL authenticated ordinary users via Firestore rule `whereEqualTo("visibility", "PUBLIC")`.
     */
    override suspend fun fetchPublicCreatorKnowledge(): Result<List<AdminKnowledgeRecord>> {
        if (auth.currentUser == null) {
            return Result.success(emptyList())
        }
        return try {
            val snap = db.collection("creator_knowledge")
                .whereEqualTo("visibility", VisibilityLevel.PUBLIC.name)
                .get()
                .await()
            val publicOnly = snap.documents
                .mapNotNull { docToKnowledgeRecord(it) }
                .filter { it.visibility == VisibilityLevel.PUBLIC }
                .sortedByDescending { it.updatedAt }
            Result.success(publicOnly)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(CREATOR_REPO_TAG, "Public knowledge fetch error: ${e.message}")
            Result.failure(e)
        }
    }

    fun observePublicCreatorKnowledge(): Flow<List<AdminKnowledgeRecord>> = flow {
        if (auth.currentUser == null) {
            emit(emptyList())
            return@flow
        }
        emitAll(
            db.collection("creator_knowledge")
                .whereEqualTo("visibility", VisibilityLevel.PUBLIC.name)
                .snapshots()
                .map { snap ->
                    snap.documents
                        .mapNotNull { docToKnowledgeRecord(it) }
                        .filter { it.visibility == VisibilityLevel.PUBLIC }
                        .sortedByDescending { it.updatedAt }
                }
                .catch { e ->
                    if (e is CancellationException) throw e
                    Log.w(CREATOR_REPO_TAG, "Public knowledge listener error: ${e.message}")
                    emit(emptyList())
                }
        )
    }

    override suspend fun saveKnowledgeRecord(record: AdminKnowledgeRecord): Result<AdminKnowledgeRecord> {
        return try {
            val user = requireVerifiedAdmin()
            val safeId = sanitizeDocId(record.id)
            val safeCategory = if (record.category in CreatorKnowledgeCategories.ALL) {
                record.category
            } else {
                "Biography"
            }
            val safeTitle = record.title.trim().take(200)
            val safeContent = record.content.trim().take(20_000)
            require(safeTitle.isNotBlank() && safeContent.isNotBlank()) {
                "Title and content are required."
            }
            val safeTags = record.tags.map { it.trim().take(40) }.filter { it.isNotBlank() }.distinct().take(10)
            val safeLinkedMedia = record.linkedMediaIds.map { sanitizeDocId(it) }.distinct().take(10)
            val docRef = db.collection("creator_knowledge").document(safeId)
            val existing = docRef.get().await()

            if (!existing.exists()) {
                val createMap = mutableMapOf<String, Any?>(
                    "title" to safeTitle,
                    "content" to safeContent,
                    "category" to safeCategory,
                    "visibility" to record.visibility.name,
                    "tags" to safeTags,
                    "eventDate" to record.eventDate.trim().take(100),
                    "linkedMediaIds" to safeLinkedMedia,
                    "documentName" to record.documentName?.trim()?.take(255)?.takeIf { it.isNotBlank() },
                    "documentText" to record.documentText?.trim()?.take(20_000)?.takeIf { it.isNotBlank() },
                    "authorUid" to user.uid,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                ).filterValues { it != null } as Map<String, Any>
                docRef.set(createMap).await()
                logAdminActivity(user.uid, "KNOWLEDGE_CREATED", "Created ${record.visibility.name} [$safeCategory] $safeTitle")
            } else {
                val updateMap = mutableMapOf<String, Any?>(
                    "title" to safeTitle,
                    "content" to safeContent,
                    "category" to safeCategory,
                    "visibility" to record.visibility.name,
                    "tags" to safeTags,
                    "eventDate" to record.eventDate.trim().take(100),
                    "linkedMediaIds" to safeLinkedMedia,
                    "documentName" to (record.documentName?.trim()?.take(255)?.takeIf { it.isNotBlank() } ?: FieldValue.delete()),
                    "documentText" to (record.documentText?.trim()?.take(20_000)?.takeIf { it.isNotBlank() } ?: FieldValue.delete()),
                    "updatedAt" to FieldValue.serverTimestamp()
                ).filterValues { it != null } as Map<String, Any>
                docRef.update(updateMap).await()
                logAdminActivity(user.uid, "KNOWLEDGE_UPDATED", "Updated ${record.visibility.name} [$safeCategory] $safeTitle")
            }

            Result.success(
                record.copy(
                    id = safeId,
                    title = safeTitle,
                    content = safeContent,
                    category = safeCategory,
                    tags = safeTags,
                    linkedMediaIds = safeLinkedMedia,
                    authorUid = user.uid,
                    updatedAt = System.currentTimeMillis()
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(CREATOR_REPO_TAG, "Failed saving knowledge record", e)
            Result.failure(e)
        }
    }

    override suspend fun deleteKnowledgeRecord(recordId: String): Result<Unit> {
        return try {
            val user = requireVerifiedAdmin()
            val safeId = sanitizeDocId(recordId)
            db.collection("creator_knowledge").document(safeId).delete().await()
            logAdminActivity(user.uid, "KNOWLEDGE_DELETED", "Deleted knowledge record $safeId")
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun fetchAllMediaAdmin(): Result<List<AdminMediaRecord>> {
        return try {
            requireVerifiedAdmin()
            val snap = db.collection("creator_media").get().await()
            val list = snap.documents.mapNotNull { docToMediaRecord(it) }
                .sortedByDescending { it.updatedAt }
            Result.success(list)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun fetchPublicCreatorMedia(): Result<List<AdminMediaRecord>> {
        if (auth.currentUser == null) return Result.success(emptyList())
        return try {
            val snap = db.collection("creator_media")
                .whereEqualTo("visibility", VisibilityLevel.PUBLIC.name)
                .get()
                .await()
            val publicMedia = snap.documents
                .mapNotNull { docToMediaRecord(it) }
                .filter { it.visibility == VisibilityLevel.PUBLIC }
                .sortedByDescending { it.updatedAt }
            Result.success(publicMedia)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun uploadCreatorImageAndSave(
        context: Context,
        imageUri: Uri,
        title: String,
        caption: String,
        category: String,
        visibility: VisibilityLevel,
        linkedKnowledgeIds: List<String>
    ): Result<AdminMediaRecord> {
        return try {
            val user = requireVerifiedAdmin()
            val resolver = context.contentResolver
            val mimeType = resolver.getType(imageUri)?.takeIf { it.startsWith("image/") } ?: "image/jpeg"
            val bytes = withContext(Dispatchers.IO) {
                resolver.openInputStream(imageUri)?.use { it.readBytes() }
            } ?: return Result.failure(IllegalArgumentException("Unable to read selected image."))

            require(bytes.size <= 15 * 1024 * 1024) {
                "Selected media exceeds 15 MB Firebase Storage limit."
            }

            val mediaId = sanitizeDocId("media_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}")
            val ext = when {
                mimeType.contains("png") -> "png"
                mimeType.contains("webp") -> "webp"
                else -> "jpg"
            }
            val folder = storageFolderForVisibility(visibility)
            val storagePath = "creator_media/$folder/${mediaId}.$ext"
            val ref = storage.reference.child(storagePath)
            val meta = storageMetadata {
                contentType = mimeType
                setCustomMetadata("visibility", visibility.name)
                setCustomMetadata("authorUid", user.uid)
            }
            ref.putBytes(bytes, meta).await()
            val downloadUrl = ref.downloadUrl.await().toString()

            saveMediaMetadata(
                AdminMediaRecord(
                    id = mediaId,
                    title = title,
                    url = downloadUrl,
                    storagePath = storagePath,
                    mimeType = mimeType,
                    caption = caption,
                    category = category,
                    visibility = visibility,
                    linkedKnowledgeIds = linkedKnowledgeIds,
                    authorUid = user.uid
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(CREATOR_REPO_TAG, "Failed uploading creator media", e)
            Result.failure(e)
        }
    }

    override suspend fun saveMediaMetadata(record: AdminMediaRecord): Result<AdminMediaRecord> {
        return try {
            val user = requireVerifiedAdmin()
            val safeId = sanitizeDocId(record.id)
            val safeTitle = record.title.trim().take(200)
            val safeUrl = record.url.trim().take(2000)
            require(safeTitle.isNotBlank() && safeUrl.isNotBlank()) {
                "Media title and URL/file are required."
            }
            val docRef = db.collection("creator_media").document(safeId)
            val existing = docRef.get().await()

            val authoritativeOldPath = if (existing.exists()) {
                existing.getString("storagePath")?.takeIf { it.isNotBlank() } ?: record.storagePath
            } else {
                record.storagePath
            }
            if (authoritativeOldPath.isBlank()) {
                require(safeUrl.startsWith("https://", ignoreCase = true)) {
                    "External media URLs must use HTTPS."
                }
            }

            var finalStoragePath = authoritativeOldPath
            var finalDownloadUrl = safeUrl

            // If visibility folder changed on an existing Storage-backed file, relocate it so
            // PRIVATE/ADMIN_ONLY objects are never left inside creator_media/public/.
            if (existing.exists() && authoritativeOldPath.startsWith("creator_media/")) {
                val expectedPrefix = "creator_media/${storageFolderForVisibility(record.visibility)}/"
                if (!authoritativeOldPath.startsWith(expectedPrefix)) {
                    val oldRef = storage.reference.child(authoritativeOldPath)
                    val fileName = authoritativeOldPath.substringAfterLast('/')
                    val newPath = "$expectedPrefix$fileName"
                    val newRef = storage.reference.child(newPath)
                    val bytes = oldRef.getBytes(15 * 1024 * 1024L).await()
                    val meta = storageMetadata {
                        contentType = record.mimeType
                        setCustomMetadata("visibility", record.visibility.name)
                        setCustomMetadata("authorUid", user.uid)
                    }
                    newRef.putBytes(bytes, meta).await()
                    val nextUrl = newRef.downloadUrl.await().toString()
                    try {
                        oldRef.delete().await()
                    } catch (delErr: StorageException) {
                        if (delErr.errorCode != StorageException.ERROR_OBJECT_NOT_FOUND) {
                            runCatching { newRef.delete().await() }
                            throw delErr
                        }
                    }
                    finalDownloadUrl = nextUrl
                    finalStoragePath = newPath
                }
            }

            val safeLinked = record.linkedKnowledgeIds.map { sanitizeDocId(it) }.distinct().take(10)
            if (!existing.exists()) {
                val createMap = mutableMapOf<String, Any?>(
                    "title" to safeTitle,
                    "caption" to record.caption.trim().take(1000),
                    "category" to record.category.ifBlank { "Gallery" }.take(80),
                    "visibility" to record.visibility.name,
                    "storagePath" to finalStoragePath.takeIf { it.isNotBlank() }?.take(500),
                    "downloadUrl" to finalDownloadUrl,
                    "mimeType" to record.mimeType.ifBlank { "image/jpeg" }.take(100),
                    "linkedKnowledgeIds" to safeLinked,
                    "authorUid" to user.uid,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                ).filterValues { it != null } as Map<String, Any>
                docRef.set(createMap).await()
                logAdminActivity(user.uid, "MEDIA_UPLOADED", "Published ${record.visibility.name} media: $safeTitle")
            } else {
                val updateMap = mutableMapOf<String, Any?>(
                    "title" to safeTitle,
                    "caption" to record.caption.trim().take(1000),
                    "category" to record.category.ifBlank { "Gallery" }.take(80),
                    "visibility" to record.visibility.name,
                    "storagePath" to finalStoragePath.takeIf { it.isNotBlank() }?.take(500),
                    "downloadUrl" to finalDownloadUrl,
                    "mimeType" to record.mimeType.ifBlank { "image/jpeg" }.take(100),
                    "linkedKnowledgeIds" to safeLinked,
                    "updatedAt" to FieldValue.serverTimestamp()
                ).filterValues { it != null } as Map<String, Any>
                docRef.update(updateMap).await()
                logAdminActivity(user.uid, "MEDIA_UPDATED", "Updated ${record.visibility.name} media: $safeTitle")
            }

            Result.success(
                record.copy(
                    id = safeId,
                    title = safeTitle,
                    url = finalDownloadUrl,
                    storagePath = finalStoragePath,
                    linkedKnowledgeIds = safeLinked,
                    authorUid = user.uid,
                    updatedAt = System.currentTimeMillis()
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun deleteMediaRecord(media: AdminMediaRecord): Result<Unit> {
        return try {
            val user = requireVerifiedAdmin()
            val safeId = sanitizeDocId(media.id)
            val docRef = db.collection("creator_media").document(safeId)
            val serverStoragePath = runCatching { docRef.get().await().getString("storagePath") }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: media.storagePath
            if (serverStoragePath.startsWith("creator_media/")) {
                try {
                    storage.reference.child(serverStoragePath).delete().await()
                } catch (delErr: StorageException) {
                    if (delErr.errorCode != StorageException.ERROR_OBJECT_NOT_FOUND) {
                        throw delErr
                    }
                }
            }
            docRef.delete().await()
            logAdminActivity(user.uid, "MEDIA_DELETED", "Deleted media ${media.title} ($safeId)")
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun docToAdminAccount(doc: DocumentSnapshot): AdminAccountState? {
        val uid = doc.getString("adminUid") ?: doc.id
        return AdminAccountState(
            adminUid = uid,
            adminEmail = doc.getString("adminEmail").orEmpty(),
            isAdmin = doc.getBoolean("isAdmin") == true,
            passwordHash = doc.getString("passwordHash").orEmpty(),
            passwordSalt = doc.getString("passwordSalt").orEmpty(),
            hashAlgorithm = doc.getString("hashAlgorithm") ?: PasswordSecurityHelper.ALGORITHM_PBKDF2,
            mustChangeInitialPin = doc.getBoolean("mustChangeInitialPin") ?: true,
            sessionTimeoutMinutes = (doc.getLong("sessionTimeoutMinutes") ?: 15L).toInt(),
            updatedAtMs = doc.getTimestamp("updatedAt")?.toDate()?.time ?: 0L
        )
    }

    private fun docToKnowledgeRecord(doc: DocumentSnapshot): AdminKnowledgeRecord? {
        val title = doc.getString("title")?.takeIf { it.isNotBlank() } ?: return null
        val content = doc.getString("content")?.takeIf { it.isNotBlank() } ?: return null
        val visRaw = doc.getString("visibility") ?: VisibilityLevel.PUBLIC.name
        val visibility = runCatching { VisibilityLevel.valueOf(visRaw) }.getOrDefault(VisibilityLevel.PRIVATE)
        @Suppress("UNCHECKED_CAST")
        val tags = (doc.get("tags") as? List<*>)?.filterIsInstance<String>() ?: emptyList()
        @Suppress("UNCHECKED_CAST")
        val linkedMedia = (doc.get("linkedMediaIds") as? List<*>)?.filterIsInstance<String>() ?: emptyList()
        val createdMs = doc.getTimestamp("createdAt")?.toDate()?.time ?: System.currentTimeMillis()
        val updatedMs = doc.getTimestamp("updatedAt")?.toDate()?.time ?: createdMs

        return AdminKnowledgeRecord(
            id = doc.id,
            title = title,
            content = content,
            visibility = visibility,
            category = doc.getString("category") ?: "Biography",
            tags = tags,
            eventDate = doc.getString("eventDate").orEmpty(),
            linkedMediaIds = linkedMedia,
            documentName = doc.getString("documentName"),
            documentText = doc.getString("documentText"),
            authorUid = doc.getString("authorUid").orEmpty(),
            createdAt = createdMs,
            updatedAt = updatedMs
        )
    }

    private fun docToMediaRecord(doc: DocumentSnapshot): AdminMediaRecord? {
        val title = doc.getString("title")?.takeIf { it.isNotBlank() } ?: return null
        val url = doc.getString("downloadUrl")?.takeIf { it.isNotBlank() } ?: return null
        val visRaw = doc.getString("visibility") ?: VisibilityLevel.PRIVATE.name
        val visibility = runCatching { VisibilityLevel.valueOf(visRaw) }.getOrDefault(VisibilityLevel.PRIVATE)
        @Suppress("UNCHECKED_CAST")
        val linkedKnowledge = (doc.get("linkedKnowledgeIds") as? List<*>)?.filterIsInstance<String>() ?: emptyList()
        val createdMs = doc.getTimestamp("createdAt")?.toDate()?.time ?: System.currentTimeMillis()
        val updatedMs = doc.getTimestamp("updatedAt")?.toDate()?.time ?: createdMs

        return AdminMediaRecord(
            id = doc.id,
            title = title,
            url = url,
            storagePath = doc.getString("storagePath").orEmpty(),
            mimeType = doc.getString("mimeType") ?: "image/jpeg",
            caption = doc.getString("caption").orEmpty(),
            category = doc.getString("category") ?: "General",
            visibility = visibility,
            linkedKnowledgeIds = linkedKnowledge,
            authorUid = doc.getString("authorUid").orEmpty(),
            createdAt = createdMs,
            updatedAt = updatedMs
        )
    }
}
