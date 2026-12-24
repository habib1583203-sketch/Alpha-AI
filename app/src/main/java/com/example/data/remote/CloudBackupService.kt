package com.example.data.remote

import android.content.Context
import android.content.SharedPreferences
import com.aistudio.alphaai.phrone.R
import com.example.data.local.AlphaDao
import com.example.data.local.ConversationEntity
import com.example.data.local.MessageEntity
import com.example.data.local.StudentDao
import com.example.data.local.StudyNoteEntity
import com.example.data.repository.MemoryRepository
import com.example.util.ensureFirebaseInitialized
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await
import org.json.JSONObject

sealed interface CloudBackupState {
    data object LocalOnly : CloudBackupState
    data object Idle : CloudBackupState
    data object Syncing : CloudBackupState
    data class Synced(
        val notesSynced: Int,
        val conversationsSynced: Int,
        val messagesSynced: Int,
        val lastSyncedAtMillis: Long,
        val deferredConversations: Int = 0,
        val deferredMessages: Int = 0,
        val warningMessage: String? = null
    ) : CloudBackupState
    data class Offline(val reason: String) : CloudBackupState
    data class Error(val message: String) : CloudBackupState
}

data class NoteChunkPayload(
    val docId: String,
    val key: String,
    val contentJson: String,
    val partIndex: Int,
    val totalParts: Int
)

data class EncodedNoteChunksResult(
    val chunks: List<NoteChunkPayload>,
    val wasTruncatedAtMaxChunks: Boolean
)

data class RemoteNoteRecord(
    val docId: String,
    val key: String,
    val contentJson: String,
    val isDeleted: Boolean,
    val clientUpdatedAtMs: Long
)

data class CloudBackupSummary(
    val notesPushed: Int,
    val notesPulled: Int,
    val notesDeletedSynced: Int = 0,
    val conversationsPushed: Int,
    val conversationsPulled: Int = 0,
    val messagesPushed: Int,
    val messagesPulled: Int = 0,
    val skippedUnchanged: Int,
    val deferredConversations: Int = 0,
    val deferredMessages: Int = 0,
    val warnings: List<String> = emptyList(),
    val syncedAtMillis: Long = System.currentTimeMillis()
)

interface CloudBackupRemotePort {
    fun currentAuthenticatedUid(): String?
    suspend fun upsertNoteAsMemory(userId: String, docId: String, key: String, contentJson: String, updatedAtMs: Long)
    suspend fun markNoteDeletedInMemory(userId: String, docId: String, key: String, updatedAtMs: Long) {}
    suspend fun fetchBackedUpNotes(userId: String): List<StudyNoteEntity>
    suspend fun fetchBackedUpNoteRecords(userId: String): List<RemoteNoteRecord> = emptyList()
    suspend fun upsertConversation(userId: String, conv: ConversationEntity)
    suspend fun fetchConversations(userId: String): List<ConversationEntity> = emptyList()
    suspend fun createMessageIfAbsent(userId: String, conversationId: String, msg: MessageEntity): Boolean
    suspend fun fetchMessages(userId: String, conversationId: String): List<MessageEntity> = emptyList()
}

interface BackupCursorStore {
    fun getNoteUpdatedAt(userId: String, noteId: String): Long
    fun markNoteSynced(userId: String, noteId: String, updatedAtMs: Long)
    fun getKnownNoteIds(userId: String): Set<String> = emptySet()
    fun getSyncedNoteChunkIds(userId: String, noteId: String): Set<String> = emptySet()
    fun setSyncedNoteChunkIds(userId: String, noteId: String, chunkDocIds: Set<String>) {}
    fun removeNoteCursor(userId: String, noteId: String) {}
    fun getConversationUpdatedAt(userId: String, convId: String): Long
    fun markConversationSynced(userId: String, convId: String, updatedAtMs: Long)
    fun isMessageUploaded(userId: String, messageId: String): Boolean
    fun markMessageUploaded(userId: String, messageId: String)
    fun getConversationMessagesCheckedAt(userId: String, convId: String): Long = -1L
    fun markConversationMessagesChecked(userId: String, convId: String, updatedAtMs: Long) {}
}

class SharedPrefsBackupCursorStore(context: Context) : BackupCursorStore {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("alpha_cloud_backup_cursor", Context.MODE_PRIVATE)

    override fun getNoteUpdatedAt(userId: String, noteId: String): Long =
        prefs.getLong("note_${userId}_$noteId", -1L)

    override fun markNoteSynced(userId: String, noteId: String, updatedAtMs: Long) {
        val known = getKnownNoteIds(userId).toMutableSet()
        known.add(noteId)
        prefs.edit()
            .putLong("note_${userId}_$noteId", updatedAtMs)
            .putStringSet("known_notes_$userId", known)
            .apply()
    }

    override fun getKnownNoteIds(userId: String): Set<String> =
        prefs.getStringSet("known_notes_$userId", emptySet())?.toSet().orEmpty()

    override fun getSyncedNoteChunkIds(userId: String, noteId: String): Set<String> =
        prefs.getStringSet("note_chunks_${userId}_$noteId", emptySet())?.toSet().orEmpty()

    override fun setSyncedNoteChunkIds(userId: String, noteId: String, chunkDocIds: Set<String>) {
        prefs.edit().putStringSet("note_chunks_${userId}_$noteId", chunkDocIds).apply()
    }

    override fun removeNoteCursor(userId: String, noteId: String) {
        val known = getKnownNoteIds(userId).toMutableSet()
        known.remove(noteId)
        prefs.edit()
            .remove("note_${userId}_$noteId")
            .remove("note_chunks_${userId}_$noteId")
            .putStringSet("known_notes_$userId", known)
            .apply()
    }

    override fun getConversationUpdatedAt(userId: String, convId: String): Long =
        prefs.getLong("conv_${userId}_$convId", -1L)

    override fun markConversationSynced(userId: String, convId: String, updatedAtMs: Long) {
        prefs.edit().putLong("conv_${userId}_$convId", updatedAtMs).apply()
    }

    override fun isMessageUploaded(userId: String, messageId: String): Boolean =
        prefs.getBoolean("msg_${userId}_$messageId", false)

    override fun markMessageUploaded(userId: String, messageId: String) {
        prefs.edit().putBoolean("msg_${userId}_$messageId", true).apply()
    }

    override fun getConversationMessagesCheckedAt(userId: String, convId: String): Long =
        prefs.getLong("conv_msgchk_${userId}_$convId", -1L)

    override fun markConversationMessagesChecked(userId: String, convId: String, updatedAtMs: Long) {
        prefs.edit().putLong("conv_msgchk_${userId}_$convId", updatedAtMs).apply()
    }
}

/**
 * Production Firestore adapter using ONLY existing permitted paths from firestore.rules:
 * - Study Notes: /users/{uid}/memory/note_{sanitizedId} (or _p0/_p1 chunks when > 4000 chars JSON)
 * - Conversations: /users/{uid}/conversations/{convId}
 * - Messages: /users/{uid}/conversations/{convId}/messages/{msgId} (immutable create-only)
 *
 * Strictly checks authenticated UID == target userId on every operation.
 * Does NOT require any changes to firestore.rules or paid Blaze billing.
 */
class FirestoreCloudBackupAdapter(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) : CloudBackupRemotePort {
    constructor(context: Context) : this(
        db = run {
            ensureFirebaseInitialized(context.applicationContext)
            FirebaseFirestore.getInstance(
                context.applicationContext.getString(R.string.firestore_database_id)
            )
        }
    )

    override fun currentAuthenticatedUid(): String? = auth.currentUser?.uid

    private fun requireMatchingUid(expectedUserId: String): String {
        val current = auth.currentUser?.uid
            ?: throw SecurityException("Google Sign-In is required before syncing cloud backup.")
        if (current != expectedUserId) {
            throw SecurityException("Cross-user cloud backup refused: signed-in user does not match target account.")
        }
        return current
    }

    override suspend fun upsertNoteAsMemory(
        userId: String,
        docId: String,
        key: String,
        contentJson: String,
        updatedAtMs: Long
    ) {
        val uid = requireMatchingUid(userId)
        val safeDocId = FirestoreMemorySyncService.sanitizeFirestoreDocId(docId)
        val safeKey = key.take(128).ifBlank { safeDocId }
        require(contentJson.length <= MAX_MEMORY_CONTENT_CHARS) {
            "Note chunk exceeds Firestore 4000-character memory content limit."
        }
        val docRef = db.collection("users").document(uid).collection("memory").document(safeDocId)
        val existing = docRef.get().await()
        if (!existing.exists()) {
            val payload = mapOf(
                "userId" to uid,
                "key" to safeKey,
                "category" to "learning",
                "content" to contentJson,
                "isDeleted" to false,
                "clientUpdatedAtMs" to updatedAtMs.coerceAtLeast(0L),
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.set(payload).await()
        } else {
            val update = mapOf(
                "key" to safeKey,
                "category" to "learning",
                "content" to contentJson,
                "isDeleted" to false,
                "clientUpdatedAtMs" to updatedAtMs.coerceAtLeast(0L),
                "updatedAt" to FieldValue.serverTimestamp(),
                "deletedAt" to FieldValue.delete()
            )
            docRef.update(update).await()
        }
    }

    override suspend fun markNoteDeletedInMemory(
        userId: String,
        docId: String,
        key: String,
        updatedAtMs: Long
    ) {
        val uid = requireMatchingUid(userId)
        val safeDocId = FirestoreMemorySyncService.sanitizeFirestoreDocId(docId)
        val docRef = db.collection("users").document(uid).collection("memory").document(safeDocId)
        val existing = docRef.get().await()
        if (!existing.exists()) return
        val update = mapOf(
            "key" to key.take(128).ifBlank { safeDocId },
            "category" to "learning",
            "isDeleted" to true,
            "deletedAt" to FieldValue.serverTimestamp(),
            "clientUpdatedAtMs" to updatedAtMs.coerceAtLeast(0L),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        docRef.update(update).await()
    }

    override suspend fun fetchBackedUpNoteRecords(userId: String): List<RemoteNoteRecord> {
        val uid = requireMatchingUid(userId)
        val snapshot = db.collection("users").document(uid).collection("memory")
            .whereEqualTo("category", "learning")
            .get()
            .await()

        return snapshot.documents.mapNotNull { doc ->
            val key = doc.getString("key").orEmpty()
            if (!key.startsWith(NOTE_KEY_PREFIX)) return@mapNotNull null
            RemoteNoteRecord(
                docId = doc.id,
                key = key,
                contentJson = doc.getString("content").orEmpty(),
                isDeleted = doc.getBoolean("isDeleted") ?: false,
                clientUpdatedAtMs = doc.getLong("clientUpdatedAtMs") ?: 0L
            )
        }
    }

    override suspend fun fetchBackedUpNotes(userId: String): List<StudyNoteEntity> {
        val uid = requireMatchingUid(userId)
        val records = fetchBackedUpNoteRecords(uid)
        return CloudBackupService.decodeAndMergeNoteRecords(uid, records).activeNotes
    }

    override suspend fun upsertConversation(userId: String, conv: ConversationEntity) {
        val uid = requireMatchingUid(userId)
        if (conv.userId != uid) {
            throw SecurityException("Refusing to upload conversation belonging to a different user.")
        }
        val safeConvId = FirestoreMemorySyncService.sanitizeFirestoreDocId(conv.id)
        val safeTitle = conv.title.trim().ifBlank { "Alpha Session" }.take(200)
        val docRef = db.collection("users").document(uid).collection("conversations").document(safeConvId)
        val existing = docRef.get().await()
        if (!existing.exists()) {
            val createMap = buildMap<String, Any> {
                put("userId", uid)
                put("title", safeTitle)
                put("isDeleted", conv.isDeleted)
                if (conv.isDeleted) put("deletedAt", FieldValue.serverTimestamp())
                put("createdAt", FieldValue.serverTimestamp())
                put("updatedAt", FieldValue.serverTimestamp())
            }
            docRef.set(createMap).await()
        } else {
            val updateMap = mapOf(
                "title" to safeTitle,
                "isDeleted" to conv.isDeleted,
                "deletedAt" to if (conv.isDeleted) FieldValue.serverTimestamp() else FieldValue.delete(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.update(updateMap).await()
        }
    }

    override suspend fun fetchConversations(userId: String): List<ConversationEntity> {
        val uid = requireMatchingUid(userId)
        val snapshot = db.collection("users").document(uid).collection("conversations")
            .get()
            .await()

        return snapshot.documents.mapNotNull { doc ->
            val docUid = doc.getString("userId").orEmpty()
            if (docUid != uid) return@mapNotNull null
            val title = doc.getString("title")?.trim().orEmpty().ifBlank { "Restored Chat" }
            val createdMs = doc.getTimestamp("createdAt")?.toDate()?.time ?: System.currentTimeMillis()
            val updatedMs = doc.getTimestamp("updatedAt")?.toDate()?.time ?: createdMs
            val isDeleted = doc.getBoolean("isDeleted") ?: false
            val deletedMs = doc.getTimestamp("deletedAt")?.toDate()?.time
            ConversationEntity(
                id = doc.id,
                userId = uid,
                title = title,
                createdAt = createdMs,
                updatedAt = updatedMs,
                isDeleted = isDeleted,
                deletedAt = deletedMs
            )
        }.sortedByDescending { it.updatedAt }
    }

    override suspend fun createMessageIfAbsent(
        userId: String,
        conversationId: String,
        msg: MessageEntity
    ): Boolean {
        val uid = requireMatchingUid(userId)
        if (msg.userId != uid) {
            throw SecurityException("Refusing to upload message belonging to a different user.")
        }
        val safeConvId = FirestoreMemorySyncService.sanitizeFirestoreDocId(conversationId)
        val safeMsgId = FirestoreMemorySyncService.sanitizeFirestoreDocId(msg.id)
        val docRef = db.collection("users").document(uid)
            .collection("conversations").document(safeConvId)
            .collection("messages").document(safeMsgId)

        // Messages are immutable (allow update: if false in firestore.rules); only create if missing.
        val existing = docRef.get().await()
        if (existing.exists()) return false

        val safeRole = when (msg.role.lowercase()) {
            "user", "assistant", "system" -> msg.role.lowercase()
            else -> "assistant"
        }
        val safeContent = msg.content.trim().take(MAX_MESSAGE_CONTENT_CHARS).ifBlank { return false }
        val payload = mapOf(
            "userId" to uid,
            "conversationId" to safeConvId,
            "role" to safeRole,
            "content" to safeContent,
            "hasCreatorPhoto" to msg.hasCreatorPhoto,
            "createdAt" to FieldValue.serverTimestamp()
        )
        docRef.set(payload).await()
        return true
    }

    override suspend fun fetchMessages(userId: String, conversationId: String): List<MessageEntity> {
        val uid = requireMatchingUid(userId)
        val safeConvId = FirestoreMemorySyncService.sanitizeFirestoreDocId(conversationId)
        val snapshot = db.collection("users").document(uid)
            .collection("conversations").document(safeConvId)
            .collection("messages")
            .get()
            .await()

        return snapshot.documents.mapNotNull { doc ->
            val docUid = doc.getString("userId").orEmpty()
            if (docUid != uid) return@mapNotNull null
            val content = doc.getString("content")?.trim().orEmpty()
            if (content.isBlank()) return@mapNotNull null
            val role = doc.getString("role")?.lowercase()?.takeIf { it in setOf("user", "assistant", "system") }
                ?: "assistant"
            val ts = doc.getTimestamp("createdAt")?.toDate()?.time ?: System.currentTimeMillis()
            MessageEntity(
                id = doc.id,
                conversationId = doc.getString("conversationId").orEmpty().ifBlank { safeConvId },
                userId = uid,
                role = role,
                content = content,
                timestamp = ts,
                hasCreatorPhoto = doc.getBoolean("hasCreatorPhoto") ?: false
            )
        }
    }

    companion object {
        const val NOTE_KEY_PREFIX = "study_note_"
        const val NOTE_DOC_PREFIX = "note_"
        const val MAX_MEMORY_CONTENT_CHARS = 4000
        const val MAX_MESSAGE_CONTENT_CHARS = 32000
        const val MAX_NOTE_CHUNKS = 8
    }
}

/**
 * Quota-conscious incremental backup & restore coordinator for user Study Notes and Chat History.
 * Keeps Room as the offline source of truth and enforces strict per-user isolation.
 */
class CloudBackupService(
    private val alphaDao: AlphaDao,
    private val studentDao: StudentDao,
    private val remote: CloudBackupRemotePort?,
    private val cursorStore: BackupCursorStore,
    private val maxMessagesPerRun: Int = 40,
    private val maxConversationsPerRun: Int = 10,
    private val maxRetries: Int = 2,
    private val baseRetryDelayMs: Long = 350L
) {
    private val _state = MutableStateFlow<CloudBackupState>(CloudBackupState.LocalOnly)
    val state: StateFlow<CloudBackupState> = _state.asStateFlow()

    fun setLocalOnly() {
        _state.value = CloudBackupState.LocalOnly
    }

    fun setIdle() {
        if (_state.value is CloudBackupState.LocalOnly) {
            _state.value = CloudBackupState.Idle
        }
    }

    suspend fun syncBackup(
        userId: String,
        isOnline: Boolean = true
    ): Result<CloudBackupSummary> {
        if (userId.isBlank() || userId == MemoryRepository.LOCAL_USER_ID || userId == "guest_session") {
            _state.value = CloudBackupState.LocalOnly
            return Result.failure(IllegalStateException("Sign in with Google to enable cloud backup. Local Room storage remains active."))
        }
        val activeRemote = remote
            ?: run {
                val msg = "Firebase cloud backup is not configured in this build."
                _state.value = CloudBackupState.Error(msg)
                return Result.failure(IllegalStateException(msg))
            }

        val authUid = activeRemote.currentAuthenticatedUid()
        if (authUid.isNullOrBlank() || authUid != userId) {
            val msg = "Cloud backup denied: Google Sign-In session does not match this account."
            _state.value = CloudBackupState.Error(msg)
            return Result.failure(SecurityException(msg))
        }

        if (!isOnline) {
            val reason = "Offline — notes and chats remain safely saved in local Room storage until you reconnect."
            _state.value = CloudBackupState.Offline(reason)
            return Result.failure(IllegalStateException(reason))
        }

        _state.value = CloudBackupState.Syncing
        var notesPushed = 0
        var notesPulled = 0
        var notesDeletedSynced = 0
        var convsPushed = 0
        var convsPulled = 0
        var msgsPushed = 0
        var msgsPulled = 0
        var skipped = 0
        var deferredConversations = 0
        var deferredMessages = 0
        val warnings = mutableListOf<String>()

        return try {
            // 1. Incremental Study Notes backup (safely split into chunks; never silently truncated)
            val localNotes = studentDao.getStudyNotesOnce(userId).filter { it.userId == userId }
            val localNoteIds = localNotes.map { it.id }.toSet()

            for (note in localNotes) {
                val lastStamp = cursorStore.getNoteUpdatedAt(userId, note.id)
                if (note.updatedAt <= lastStamp) {
                    skipped++
                    continue
                }
                val encoded = encodeNoteToMemoryChunks(note)
                if (encoded.wasTruncatedAtMaxChunks) {
                    warnings.add(
                        "Note \"${note.title}\" exceeded ${FirestoreCloudBackupAdapter.MAX_NOTE_CHUNKS} cloud chunks and could not be fully backed up."
                    )
                }
                val previousChunkIds = cursorStore.getSyncedNoteChunkIds(userId, note.id)
                val newChunkIds = encoded.chunks.map { it.docId }.toSet()
                for (chunk in encoded.chunks) {
                    withTransientRetry {
                        activeRemote.upsertNoteAsMemory(
                            userId = userId,
                            docId = chunk.docId,
                            key = chunk.key,
                            contentJson = chunk.contentJson,
                            updatedAtMs = note.updatedAt
                        )
                    }
                }
                // Soft-delete obsolete chunk docs if note shrank
                for (oldChunkId in (previousChunkIds - newChunkIds)) {
                    val oldKey = "${FirestoreCloudBackupAdapter.NOTE_KEY_PREFIX}${oldChunkId.removePrefix(FirestoreCloudBackupAdapter.NOTE_DOC_PREFIX)}".take(128)
                    withTransientRetry {
                        activeRemote.markNoteDeletedInMemory(userId, oldChunkId, oldKey, note.updatedAt)
                    }
                }
                cursorStore.setSyncedNoteChunkIds(userId, note.id, newChunkIds)
                cursorStore.markNoteSynced(userId, note.id, note.updatedAt)
                notesPushed++
            }

            // 1b. Safe note deletion sync: previously synced notes removed locally are soft-deleted remotely
            val deletedLocallyNoteIds = cursorStore.getKnownNoteIds(userId) - localNoteIds
            val deleteStamp = System.currentTimeMillis()
            for (deletedId in deletedLocallyNoteIds) {
                val trackedChunks = cursorStore.getSyncedNoteChunkIds(userId, deletedId).ifEmpty {
                    setOf("${FirestoreCloudBackupAdapter.NOTE_DOC_PREFIX}${FirestoreMemorySyncService.sanitizeFirestoreDocId(deletedId)}".take(128))
                }
                for (chunkDocId in trackedChunks) {
                    val chunkKey = "${FirestoreCloudBackupAdapter.NOTE_KEY_PREFIX}${chunkDocId.removePrefix(FirestoreCloudBackupAdapter.NOTE_DOC_PREFIX)}".take(128)
                    withTransientRetry {
                        activeRemote.markNoteDeletedInMemory(userId, chunkDocId, chunkKey, deleteStamp)
                    }
                }
                cursorStore.removeNoteCursor(userId, deletedId)
                notesDeletedSynced++
            }

            // 2. Pull notes & soft-deletions from cloud (merging multi-part chunks cleanly)
            val localNoteMap = localNotes.associateBy { it.id }
            val remoteRecords = withTransientRetry { activeRemote.fetchBackedUpNoteRecords(userId) }
            val merged = if (remoteRecords.isNotEmpty()) {
                decodeAndMergeNoteRecords(userId, remoteRecords)
            } else {
                // Compatibility path for test ports implementing only fetchBackedUpNotes()
                MergedNotesResult(
                    activeNotes = withTransientRetry { activeRemote.fetchBackedUpNotes(userId) },
                    deletedNoteIdsToUpdatedAt = emptyMap(),
                    incompleteWarnings = emptyList()
                )
            }
            warnings.addAll(merged.incompleteWarnings)

            for ((deletedNoteId, deletedAtMs) in merged.deletedNoteIdsToUpdatedAt) {
                val existing = localNoteMap[deletedNoteId]
                if (existing != null && deletedAtMs >= existing.updatedAt) {
                    studentDao.deleteStudyNote(deletedNoteId)
                    cursorStore.removeNoteCursor(userId, deletedNoteId)
                    notesDeletedSynced++
                }
            }
            for (remoteNote in merged.activeNotes) {
                if (remoteNote.userId != userId) continue
                val existing = localNoteMap[remoteNote.id]
                if (existing == null || remoteNote.updatedAt > existing.updatedAt) {
                    studentDao.upsertStudyNote(remoteNote)
                    cursorStore.markNoteSynced(userId, remoteNote.id, remoteNote.updatedAt)
                    notesPulled++
                }
            }

            // 3. Push local conversations (including soft-deleted conversations) & immutable messages
            val allLocalConvs = alphaDao.getAllConversationsIncludingDeletedOnce(userId)
                .filter { it.userId == userId }
            val knownLocalConvMap = allLocalConvs.associateBy { it.id }.toMutableMap()
            val pendingPushConvs = mutableListOf<Pair<ConversationEntity, List<MessageEntity>>>()
            for (conv in allLocalConvs) {
                val lastConvStamp = cursorStore.getConversationUpdatedAt(userId, conv.id)
                val convNeedsPush = conv.updatedAt > lastConvStamp
                val messages = firstOrNullSafe(alphaDao.getMessagesForConversation(conv.id))
                    .orEmpty()
                    .filter { it.userId == userId }
                val unsyncedMsgs = messages.filter { !cursorStore.isMessageUploaded(userId, it.id) }
                if (!convNeedsPush && unsyncedMsgs.isEmpty()) {
                    skipped += 1 + messages.size
                } else {
                    skipped += (messages.size - unsyncedMsgs.size)
                    pendingPushConvs.add(conv to unsyncedMsgs)
                }
            }
            val convsToProcess = pendingPushConvs.take(maxConversationsPerRun)
            if (pendingPushConvs.size > convsToProcess.size) {
                val deferredPushCount = pendingPushConvs.size - convsToProcess.size
                deferredConversations += deferredPushCount
                warnings.add(
                    "$deferredPushCount older conversation(s) were deferred by the per-run limit ($maxConversationsPerRun). Run backup again to continue."
                )
            }

            for ((conv, unsyncedMsgs) in convsToProcess) {
                val lastConvStamp = cursorStore.getConversationUpdatedAt(userId, conv.id)
                if (conv.updatedAt > lastConvStamp) {
                    withTransientRetry { activeRemote.upsertConversation(userId, conv) }
                    cursorStore.markConversationSynced(userId, conv.id, conv.updatedAt)
                    convsPushed++
                } else {
                    skipped++
                }

                val remainingMsgBudget = (maxMessagesPerRun - msgsPushed).coerceAtLeast(0)
                if (unsyncedMsgs.size > remainingMsgBudget) {
                    deferredMessages += (unsyncedMsgs.size - remainingMsgBudget)
                }
                for (msg in unsyncedMsgs.take(remainingMsgBudget)) {
                    val created = withTransientRetry {
                        activeRemote.createMessageIfAbsent(userId, conv.id, msg)
                    }
                    cursorStore.markMessageUploaded(userId, msg.id)
                    if (created) msgsPushed++ else skipped++
                }
            }
            if (deferredMessages > 0) {
                warnings.add(
                    "$deferredMessages message(s) were deferred by the per-run limit ($maxMessagesPerRun). Run backup again to finish uploading."
                )
            }

            // 4. Restore missing/newer conversations & messages from cloud (newest-first, strict per-user isolation, no silent skipping)
            val remoteConvs = withTransientRetry { activeRemote.fetchConversations(userId) }
                .filter { it.userId == userId }
                .sortedByDescending { it.updatedAt }
            val pendingRestoreConvs = remoteConvs.filter { rConv ->
                val localConv = knownLocalConvMap[rConv.id]
                val checkedStamp = cursorStore.getConversationMessagesCheckedAt(userId, rConv.id)
                localConv == null || rConv.updatedAt > localConv.updatedAt || rConv.updatedAt > checkedStamp
            }
            val restoreBatch = pendingRestoreConvs.take(maxConversationsPerRun)
            val deferredRestoreCount = (pendingRestoreConvs.size - restoreBatch.size).coerceAtLeast(0)
            if (deferredRestoreCount > 0) {
                deferredConversations += deferredRestoreCount
                warnings.add(
                    "$deferredRestoreCount remote conversation(s) were deferred during restore by the per-run limit ($maxConversationsPerRun). Run backup again to continue restoring."
                )
            }
            for (rConv in restoreBatch) {
                val localConv = knownLocalConvMap[rConv.id]
                if (localConv == null || rConv.updatedAt > localConv.updatedAt) {
                    alphaDao.insertConversation(rConv)
                    cursorStore.markConversationSynced(userId, rConv.id, rConv.updatedAt)
                    knownLocalConvMap[rConv.id] = rConv
                    convsPulled++
                }
                val localMsgs = firstOrNullSafe(alphaDao.getMessagesForConversation(rConv.id))
                    .orEmpty()
                    .map { it.id }
                    .toSet()
                val remoteMsgs = withTransientRetry { activeRemote.fetchMessages(userId, rConv.id) }
                    .filter { it.userId == userId }
                for (rMsg in remoteMsgs) {
                    if (rMsg.id !in localMsgs) {
                        alphaDao.insertMessage(rMsg)
                        cursorStore.markMessageUploaded(userId, rMsg.id)
                        msgsPulled++
                    }
                }
                cursorStore.markConversationMessagesChecked(userId, rConv.id, rConv.updatedAt)
            }

            val now = System.currentTimeMillis()
            val summary = CloudBackupSummary(
                notesPushed = notesPushed,
                notesPulled = notesPulled,
                notesDeletedSynced = notesDeletedSynced,
                conversationsPushed = convsPushed,
                conversationsPulled = convsPulled,
                messagesPushed = msgsPushed,
                messagesPulled = msgsPulled,
                skippedUnchanged = skipped,
                deferredConversations = deferredConversations,
                deferredMessages = deferredMessages,
                warnings = warnings,
                syncedAtMillis = now
            )
            _state.value = CloudBackupState.Synced(
                notesSynced = notesPushed + notesPulled + notesDeletedSynced,
                conversationsSynced = convsPushed + convsPulled,
                messagesSynced = msgsPushed + msgsPulled,
                lastSyncedAtMillis = now,
                deferredConversations = deferredConversations,
                deferredMessages = deferredMessages,
                warningMessage = warnings.joinToString(" ").ifBlank { null }
            )
            Result.success(summary)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            _state.value = CloudBackupState.Error(e.message ?: "Unauthorized cloud backup access.")
            Result.failure(e)
        } catch (e: Exception) {
            val friendly = when {
                e is FirebaseFirestoreException && e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED ->
                    "Firestore denied cloud backup access (PERMISSION_DENIED). Confirm you are signed in and rules are deployed."
                e is FirebaseFirestoreException && e.code == FirebaseFirestoreException.Code.RESOURCE_EXHAUSTED ->
                    "Firebase Spark free-tier daily quota reached. Your notes and chats stay safe locally in Room."
                else -> e.localizedMessage ?: "Cloud backup failed. Local Room data is intact."
            }
            _state.value = CloudBackupState.Error(friendly)
            Result.failure(e)
        }
    }

    private suspend fun <T> withTransientRetry(block: suspend () -> T): T {
        var attempt = 0
        var lastError: Exception? = null
        while (attempt <= maxRetries) {
            try {
                return block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: SecurityException) {
                throw e
            } catch (e: FirebaseFirestoreException) {
                if (e.code !in setOf(
                        FirebaseFirestoreException.Code.UNAVAILABLE,
                        FirebaseFirestoreException.Code.DEADLINE_EXCEEDED,
                        FirebaseFirestoreException.Code.ABORTED
                    )
                ) {
                    throw e
                }
                lastError = e
            } catch (e: Exception) {
                lastError = e
            }
            if (attempt < maxRetries) {
                delay(baseRetryDelayMs * (1L shl attempt))
            }
            attempt++
        }
        throw lastError ?: IllegalStateException("Cloud backup failed after retries.")
    }

    data class MergedNotesResult(
        val activeNotes: List<StudyNoteEntity>,
        val deletedNoteIdsToUpdatedAt: Map<String, Long>,
        val incompleteWarnings: List<String>
    )

    companion object {
        private const val FORMAT_TAG = "alpha_note_v1"

        private fun noteHeaderTemplate(note: StudyNoteEntity, partIndex: Int, totalParts: Int): JSONObject {
            return JSONObject().apply {
                put("fmt", FORMAT_TAG)
                put("id", note.id.take(100))
                put("subject", note.subject.take(80))
                put("title", note.title.take(160))
                put("noteType", note.noteType.take(40))
                put("language", note.language.take(40))
                put("createdAt", note.createdAt)
                put("updatedAt", note.updatedAt)
                put("part", partIndex)
                put("parts", totalParts)
                put("content", "")
            }
        }

        fun encodeNoteToMemoryJson(note: StudyNoteEntity): String {
            return encodeNoteToMemoryChunks(note).chunks.first().contentJson
        }

        fun encodeNoteToMemoryChunks(note: StudyNoteEntity): EncodedNoteChunksResult {
            val sanitizedId = FirestoreMemorySyncService.sanitizeFirestoreDocId(note.id)
            val baseDocId = "${FirestoreCloudBackupAdapter.NOTE_DOC_PREFIX}$sanitizedId".take(120)
            val baseKey = "${FirestoreCloudBackupAdapter.NOTE_KEY_PREFIX}$sanitizedId".take(120)

            val probeHeader = noteHeaderTemplate(note, 0, FirestoreCloudBackupAdapter.MAX_NOTE_CHUNKS)
            val maxContentPerChunk = (FirestoreCloudBackupAdapter.MAX_MEMORY_CONTENT_CHARS - probeHeader.toString().length - 128)
                .coerceAtLeast(256)

            val rawPieces = if (note.content.isEmpty()) {
                listOf("")
            } else {
                note.content.chunked(maxContentPerChunk)
            }
            val wasTruncated = rawPieces.size > FirestoreCloudBackupAdapter.MAX_NOTE_CHUNKS
            val boundedPieces = rawPieces.take(FirestoreCloudBackupAdapter.MAX_NOTE_CHUNKS)
            val totalParts = boundedPieces.size

            val chunks = boundedPieces.mapIndexed { idx, piece ->
                val obj = noteHeaderTemplate(note, idx, totalParts).apply {
                    put("content", piece)
                    if (wasTruncated && idx == totalParts - 1) {
                        put("truncated", true)
                    }
                }
                val docId = if (totalParts == 1) baseDocId else "${baseDocId}_p$idx".take(128)
                val key = if (totalParts == 1) baseKey else "${baseKey}_p$idx".take(128)
                NoteChunkPayload(
                    docId = docId,
                    key = key,
                    contentJson = obj.toString(),
                    partIndex = idx,
                    totalParts = totalParts
                )
            }
            return EncodedNoteChunksResult(chunks = chunks, wasTruncatedAtMaxChunks = wasTruncated)
        }

        fun decodeNoteFromMemoryJson(
            expectedUserId: String,
            fallbackId: String,
            jsonStr: String
        ): StudyNoteEntity? {
            return try {
                val obj = JSONObject(jsonStr)
                if (obj.optString("fmt") != FORMAT_TAG) return null
                val noteId = obj.optString("id").ifBlank {
                    fallbackId.removePrefix(FirestoreCloudBackupAdapter.NOTE_DOC_PREFIX)
                }
                val title = obj.optString("title").trim().ifBlank { return null }
                val content = obj.optString("content").ifBlank { return null }
                val sourceSummary = if (obj.optBoolean("truncated", false)) {
                    "Restored from Firebase Cloud Backup (warning: note exceeded max cloud chunk limit)"
                } else {
                    "Restored from Firebase Cloud Backup"
                }
                StudyNoteEntity(
                    id = noteId,
                    userId = expectedUserId,
                    subject = obj.optString("subject", "General"),
                    title = title,
                    noteType = obj.optString("noteType", "SUMMARY"),
                    language = obj.optString("language", "English"),
                    content = content,
                    sourceSummary = sourceSummary,
                    createdAt = obj.optLong("createdAt", System.currentTimeMillis()),
                    updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
                )
            } catch (_: Exception) {
                null
            }
        }

        fun decodeAndMergeNoteRecords(
            expectedUserId: String,
            records: List<RemoteNoteRecord>
        ): MergedNotesResult {
            val activeChunksByNoteId = mutableMapOf<String, MutableList<Pair<Int, JSONObject>>>()
            val expectedPartsByNoteId = mutableMapOf<String, Int>()
            val deletedByNoteId = mutableMapOf<String, Long>()
            val warnings = mutableListOf<String>()

            for (record in records) {
                val obj = try {
                    JSONObject(record.contentJson)
                } catch (_: Exception) {
                    null
                }
                val rawNoteId = obj?.optString("id")?.takeIf { it.isNotBlank() }
                    ?: record.docId
                        .removePrefix(FirestoreCloudBackupAdapter.NOTE_DOC_PREFIX)
                        .replace(Regex("_p\\d+$"), "")
                if (record.isDeleted) {
                    val prev = deletedByNoteId[rawNoteId] ?: 0L
                    if (record.clientUpdatedAtMs >= prev) {
                        deletedByNoteId[rawNoteId] = record.clientUpdatedAtMs
                    }
                    continue
                }
                if (obj == null || obj.optString("fmt") != FORMAT_TAG) continue
                val partIdx = obj.optInt("part", 0)
                val totalParts = obj.optInt("parts", 1).coerceAtLeast(1)
                expectedPartsByNoteId[rawNoteId] = maxOf(expectedPartsByNoteId[rawNoteId] ?: 1, totalParts)
                activeChunksByNoteId.getOrPut(rawNoteId) { mutableListOf() }.add(partIdx to obj)
            }

            val restoredNotes = mutableListOf<StudyNoteEntity>()
            for ((noteId, parts) in activeChunksByNoteId) {
                val sortedDistinct = parts.distinctBy { it.first }.sortedBy { it.first }
                val firstObj = sortedDistinct.first().second
                val title = firstObj.optString("title").trim()
                if (title.isBlank()) continue
                val expectedParts = expectedPartsByNoteId[noteId] ?: 1
                val hasTruncatedFlag = sortedDistinct.any { it.second.optBoolean("truncated", false) }
                val combinedContent = sortedDistinct.joinToString(separator = "") { it.second.optString("content") }
                if (combinedContent.isBlank()) continue

                val summaryNote = when {
                    sortedDistinct.size < expectedParts -> {
                        warnings.add("Restored note \"$title\" is incomplete (${sortedDistinct.size}/$expectedParts chunks found).")
                        "Restored from Firebase Cloud Backup (incomplete: ${sortedDistinct.size}/$expectedParts parts)"
                    }
                    hasTruncatedFlag -> {
                        warnings.add("Restored note \"$title\" reached the maximum cloud chunk limit.")
                        "Restored from Firebase Cloud Backup (warning: note exceeded max cloud chunk limit)"
                    }
                    else -> "Restored from Firebase Cloud Backup"
                }

                restoredNotes.add(
                    StudyNoteEntity(
                        id = noteId,
                        userId = expectedUserId,
                        subject = firstObj.optString("subject", "General"),
                        title = title,
                        noteType = firstObj.optString("noteType", "SUMMARY"),
                        language = firstObj.optString("language", "English"),
                        content = combinedContent,
                        sourceSummary = summaryNote,
                        createdAt = firstObj.optLong("createdAt", System.currentTimeMillis()),
                        updatedAt = firstObj.optLong("updatedAt", System.currentTimeMillis())
                    )
                )
            }

            // Do not mark a note deleted if an active chunk has a newer timestamp
            val finalDeleted = deletedByNoteId.filter { (noteId, delMs) ->
                val active = restoredNotes.find { it.id == noteId }
                active == null || delMs >= active.updatedAt
            }
            return MergedNotesResult(
                activeNotes = restoredNotes,
                deletedNoteIdsToUpdatedAt = finalDeleted,
                incompleteWarnings = warnings
            )
        }
    }
}

private suspend fun <T> firstOrNullSafe(flow: kotlinx.coroutines.flow.Flow<T>): T? {
    return try {
        var result: T? = null
        var emitted = false
        try {
            flow.collect { value ->
                if (!emitted) {
                    emitted = true
                    result = value
                    throw FirstItemCapturedException()
                }
            }
        } catch (_: FirstItemCapturedException) {
            // Expected short-circuit so Room Flow does not stay open
        }
        result
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

private class FirstItemCapturedException : CancellationException("First item captured")
