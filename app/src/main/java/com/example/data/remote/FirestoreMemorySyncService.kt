package com.example.data.remote

import android.content.Context
import androidx.annotation.Keep
import com.aistudio.alphaai.phrone.R
import com.example.model.MemoryRecord
import com.example.util.ensureFirebaseInitialized
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.PropertyName
import com.google.firebase.firestore.ServerTimestamp
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

@Keep
@IgnoreExtraProperties
data class FirestoreMemoryDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val key: String = "",
    val category: String = "fact",
    val content: String = "",
    @get:PropertyName("isDeleted")
    @PropertyName("isDeleted")
    val isDeleted: Boolean = false,
    val deletedAt: Timestamp? = null,
    val clientUpdatedAtMs: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

data class CloudSyncSummary(
    val pushedCount: Int,
    val pulledRecords: List<MemoryRecord>,
    val syncedAtMillis: Long = System.currentTimeMillis()
)

class FirestoreMemorySyncService(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context) : this(
        db = run {
            ensureFirebaseInitialized(context.applicationContext)
            FirebaseFirestore.getInstance(
                context.applicationContext.getString(R.string.firestore_database_id)
            )
        }
    )

    private fun requireAuthenticatedUid(expectedUserId: String): String {
        val uid = auth.currentUser?.uid
            ?: throw IllegalStateException("Google Sign-In is required before accessing cloud memory.")
        check(uid == expectedUserId) { "Authenticated user mismatch; refusing cross-user cloud operation." }
        return uid
    }

    suspend fun upsertUserProfile(
        user: FirebaseUser,
        preferredName: String? = null
    ): Result<Unit> {
        val docPath = "users/${user.uid}"
        return try {
            val uid = requireAuthenticatedUid(user.uid)
            val docRef = db.collection("users").document(uid)
            val existing = docRef.get().await()
            val safeName = (user.displayName?.takeIf { it.isNotBlank() } ?: "Alpha User").take(100)

            if (!existing.exists()) {
                val createPayload = mutableMapOf<String, Any?>(
                    "userId" to uid,
                    "displayName" to safeName,
                    "email" to user.email?.take(200),
                    "preferredName" to preferredName?.trim()?.take(100)?.takeIf { it.isNotBlank() },
                    "photoUrl" to user.photoUrl?.toString()?.take(500),
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                ).filterValues { it != null } as Map<String, Any>
                docRef.set(createPayload).await()
            } else {
                val updatePayload = mutableMapOf<String, Any?>(
                    "displayName" to safeName,
                    "email" to user.email?.take(200),
                    "preferredName" to preferredName?.trim()?.take(100)?.takeIf { it.isNotBlank() },
                    "photoUrl" to user.photoUrl?.toString()?.take(500),
                    "updatedAt" to FieldValue.serverTimestamp()
                ).filterValues { it != null } as Map<String, Any>
                docRef.update(updatePayload).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    fun observeRemoteMemories(userId: String): Flow<List<MemoryRecord>> = flow {
        val uid = requireAuthenticatedUid(userId)
        val path = "users/$uid/memory"
        emitAll(
            db.collection("users").document(uid).collection("memory")
                .snapshots()
                .map { snapshot ->
                    snapshot.documents.mapNotNull { doc -> docToMemoryRecord(doc) }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun pushMemory(record: MemoryRecord): Result<Unit> {
        val sanitizedId = sanitizeFirestoreDocId(record.id)
        val path = "users/${record.userId}/memory/$sanitizedId"
        return try {
            val uid = requireAuthenticatedUid(record.userId)
            val safeCategory = ALLOWED_CATEGORIES.firstOrNull { it == record.category } ?: "fact"
            val safeKey = record.key.ifBlank { sanitizedId }.take(128)
            val safeContent = record.content.trim().take(4000)
            require(safeContent.isNotBlank()) { "Memory content must not be blank." }

            val docRef = db.collection("users").document(uid).collection("memory").document(sanitizedId)
            val existing = docRef.get().await()

            if (!existing.exists()) {
                val createMap = mutableMapOf<String, Any?>(
                    "userId" to uid,
                    "key" to safeKey,
                    "category" to safeCategory,
                    "content" to safeContent,
                    "isDeleted" to record.isDeleted,
                    "deletedAt" to if (record.isDeleted) FieldValue.serverTimestamp() else null,
                    "clientUpdatedAtMs" to record.updatedAt.coerceAtLeast(0L),
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                ).filterValues { it != null } as Map<String, Any>
                docRef.set(createMap).await()
            } else {
                val updateMap = mutableMapOf<String, Any>(
                    "key" to safeKey,
                    "category" to safeCategory,
                    "content" to safeContent,
                    "isDeleted" to record.isDeleted,
                    "clientUpdatedAtMs" to record.updatedAt.coerceAtLeast(0L),
                    "updatedAt" to FieldValue.serverTimestamp(),
                    "deletedAt" to if (record.isDeleted) FieldValue.serverTimestamp() else FieldValue.delete()
                )
                docRef.update(updateMap).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteMemoryPermanently(userId: String, memoryId: String): Result<Unit> {
        val sanitizedId = sanitizeFirestoreDocId(memoryId)
        val path = "users/$userId/memory/$sanitizedId"
        return try {
            val uid = requireAuthenticatedUid(userId)
            db.collection("users").document(uid).collection("memory").document(sanitizedId).delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteAllRemoteMemories(userId: String): Result<Unit> {
        val path = "users/$userId/memory"
        return try {
            val uid = requireAuthenticatedUid(userId)
            val snapshot = db.collection("users").document(uid).collection("memory").get().await()
            for (doc in snapshot.documents) {
                doc.reference.delete().await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    suspend fun syncWithCloud(
        userId: String,
        localRecords: List<MemoryRecord>
    ): Result<CloudSyncSummary> {
        val path = "users/$userId/memory"
        return try {
            val uid = requireAuthenticatedUid(userId)
            val snapshot = db.collection("users").document(uid).collection("memory").get().await()
            val remoteById = snapshot.documents
                .mapNotNull { doc -> docToMemoryRecord(doc) }
                .associateBy { it.id }

            val localById = localRecords.associateBy { sanitizeFirestoreDocId(it.id) }
            var pushed = 0

            // 1. Push local changes that are absent remotely or newer locally
            for (local in localRecords) {
                val normalizedId = sanitizeFirestoreDocId(local.id)
                val remote = remoteById[normalizedId]
                val effectiveLocalDeletedAt = local.deletedAt ?: 0L
                val effectiveRemoteDeletedAt = remote?.deletedAt ?: 0L
                val localStamp = maxOf(local.updatedAt, effectiveLocalDeletedAt)
                val remoteStamp = if (remote != null) maxOf(remote.updatedAt, effectiveRemoteDeletedAt) else -1L

                if (remote == null || localStamp > remoteStamp) {
                    val pushRes = pushMemory(local.copy(id = normalizedId))
                    if (pushRes.isSuccess) pushed++
                }
            }

            // 2. Pull remote items that are newer or missing locally
            val toPull = mutableListOf<MemoryRecord>()
            for ((remoteId, remote) in remoteById) {
                val local = localById[remoteId]
                val remoteStamp = maxOf(remote.updatedAt, remote.deletedAt ?: 0L)
                val localStamp = if (local != null) maxOf(local.updatedAt, local.deletedAt ?: 0L) else -1L
                if (local == null || remoteStamp > localStamp) {
                    toPull.add(remote)
                }
            }

            Result.success(CloudSyncSummary(pushedCount = pushed, pulledRecords = toPull))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, path)
            Result.failure(e)
        }
    }

    private fun docToMemoryRecord(doc: DocumentSnapshot): MemoryRecord? {
        val parsed = try {
            doc.toObject(FirestoreMemoryDoc::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        } catch (_: Exception) {
            null
        } ?: return null

        val userId = parsed.userId.ifBlank { return null }
        val key = parsed.key.ifBlank { doc.id }
        val content = parsed.content.ifBlank { return null }
        val serverUpdatedMs = parsed.updatedAt?.toDate()?.time ?: 0L
        val updatedMs = maxOf(parsed.clientUpdatedAtMs, serverUpdatedMs).takeIf { it > 0L }
            ?: System.currentTimeMillis()
        val createdMs = parsed.createdAt?.toDate()?.time ?: updatedMs
        val deletedMs = parsed.deletedAt?.toDate()?.time ?: if (parsed.isDeleted) updatedMs else null

        return MemoryRecord(
            id = doc.id,
            userId = userId,
            key = key,
            category = parsed.category,
            content = content,
            isDeleted = parsed.isDeleted,
            deletedAt = deletedMs,
            createdAt = createdMs,
            updatedAt = updatedMs
        )
    }

    companion object {
        private val ALLOWED_CATEGORIES = setOf(
            "preferred_name", "preference", "project", "learning", "fact", "summary", "personal"
        )

        fun sanitizeFirestoreDocId(rawId: String): String {
            val cleaned = rawId.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").take(128)
            return cleaned.ifBlank { "mem_${System.currentTimeMillis()}" }
        }
    }
}
