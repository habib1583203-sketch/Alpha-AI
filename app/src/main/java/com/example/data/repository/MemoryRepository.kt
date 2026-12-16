package com.example.data.repository

import com.example.data.local.AlphaDao
import com.example.data.local.MemoryEntity
import com.example.data.local.PendingSyncOpEntity
import com.example.data.remote.CloudSyncSummary
import com.example.data.remote.FirestoreMemorySyncService
import com.example.model.MemoryRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import java.util.UUID

sealed interface MemorySyncState {
    data object LocalOnly : MemorySyncState
    data object Syncing : MemorySyncState
    data class Synced(val lastSyncedAtMillis: Long) : MemorySyncState
    data class PendingOffline(val reason: String = "Offline changes queued locally; will sync when online.") : MemorySyncState
    data class Error(val message: String) : MemorySyncState
}

enum class SaveMemoryStatus {
    SAVED,
    UPDATED_EXISTING,
    REJECTED_SENSITIVE,
    REJECTED_BLANK
}

class MemoryRepository(
    private val dao: AlphaDao,
    private val cloudSync: FirestoreMemorySyncService? = null
) {
    private val _syncState = MutableStateFlow<MemorySyncState>(MemorySyncState.LocalOnly)
    val syncState: StateFlow<MemorySyncState> = _syncState.asStateFlow()

    fun setLocalOnlyState() {
        _syncState.value = MemorySyncState.LocalOnly
    }

    fun getAllMemories(userId: String = LOCAL_USER_ID): Flow<List<MemoryRecord>> {
        return dao.getAllMemories(userId).map { entities ->
            entities.map { it.toRecord() }
        }
    }

    fun searchMemories(query: String, userId: String = LOCAL_USER_ID): Flow<List<MemoryRecord>> {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return getAllMemories(userId)
        return dao.searchMemories(trimmed, userId).map { entities ->
            entities.map { it.toRecord() }
        }
    }

    fun getTrashMemories(userId: String = LOCAL_USER_ID): Flow<List<MemoryRecord>> {
        return dao.getTrashMemories(userId).map { entities ->
            entities.map { it.toRecord() }
        }
    }

    suspend fun getMemoryByKey(key: String, userId: String = LOCAL_USER_ID): MemoryRecord? {
        return dao.getMemoryByKey(key, userId)?.toRecord()
    }

    suspend fun getPendingSyncCount(userId: String = LOCAL_USER_ID): Int {
        return dao.getPendingSyncOpsOnce(userId).size
    }

    suspend fun saveMemoryDetailed(
        key: String,
        category: String,
        content: String,
        userId: String = LOCAL_USER_ID
    ): SaveMemoryStatus {
        val cleaned = content.trim()
        if (cleaned.isBlank()) return SaveMemoryStatus.REJECTED_BLANK
        if (containsSensitiveData(cleaned)) return SaveMemoryStatus.REJECTED_SENSITIVE

        val now = System.currentTimeMillis()
        val existingByKey = dao.getMemoryByKey(key, userId)
        val normalizedCandidate = normalizeForComparison(cleaned)

        val duplicateByContent = if (existingByKey == null) {
            dao.getActiveMemoriesOnce(userId).firstOrNull {
                it.category == category && normalizeForComparison(it.content) == normalizedCandidate
            }
        } else null

        val target = existingByKey ?: duplicateByContent
        val entity = if (target != null) {
            target.copy(
                content = cleaned,
                category = category,
                isDeleted = false,
                deletedAt = null,
                updatedAt = now
            )
        } else {
            MemoryEntity(
                id = UUID.randomUUID().toString(),
                userId = userId,
                key = key,
                category = category,
                content = cleaned,
                createdAt = now,
                updatedAt = now
            )
        }
        dao.insertMemory(entity)
        pushRecordIfCloudEnabled(entity.toRecord())
        return if (target != null) SaveMemoryStatus.UPDATED_EXISTING else SaveMemoryStatus.SAVED
    }

    suspend fun saveMemory(
        key: String,
        category: String,
        content: String,
        userId: String = LOCAL_USER_ID
    ) {
        saveMemoryDetailed(key, category, content, userId)
    }

    suspend fun savePreferredName(userId: String = LOCAL_USER_ID, name: String) {
        val trimmed = name.trim()
        if (trimmed.isBlank() || containsSensitiveData(trimmed)) return
        saveMemoryDetailed(
            key = "preferred_name",
            category = "preferred_name",
            content = trimmed,
            userId = userId
        )
    }

    suspend fun getPreferredName(userId: String = LOCAL_USER_ID): String? {
        return dao.getMemoryByKey("preferred_name", userId)?.content
    }

    suspend fun updateMemory(memoryId: String, category: String, content: String): SaveMemoryStatus {
        val trimmed = content.trim()
        if (trimmed.isBlank()) return SaveMemoryStatus.REJECTED_BLANK
        if (containsSensitiveData(trimmed)) return SaveMemoryStatus.REJECTED_SENSITIVE
        val now = System.currentTimeMillis()
        dao.updateMemory(memoryId, category, trimmed, now)
        dao.getMemoryById(memoryId)?.let { updated ->
            pushRecordIfCloudEnabled(updated.toRecord())
        }
        return SaveMemoryStatus.UPDATED_EXISTING
    }

    suspend fun softDeleteMemory(memoryId: String) {
        val now = System.currentTimeMillis()
        dao.softDeleteMemory(memoryId, now)
        dao.getMemoryById(memoryId)?.let { deleted ->
            pushRecordIfCloudEnabled(deleted.toRecord())
        }
    }

    suspend fun restoreMemory(memoryId: String) {
        dao.restoreMemory(memoryId)
        val now = System.currentTimeMillis()
        dao.getMemoryById(memoryId)?.let { restored ->
            val updated = restored.copy(isDeleted = false, deletedAt = null, updatedAt = now)
            dao.insertMemory(updated)
            pushRecordIfCloudEnabled(updated.toRecord())
        }
    }

    suspend fun permanentDeleteMemory(memoryId: String) {
        val existing = dao.getMemoryById(memoryId)
        dao.permanentDeleteMemory(memoryId)
        if (existing != null && shouldSyncUser(existing.userId)) {
            val res = cloudSync?.deleteMemoryPermanently(existing.userId, memoryId)
            if (res == null || res.isFailure) {
                dao.insertPendingSyncOp(
                    PendingSyncOpEntity(
                        id = "del_${existing.userId}_$memoryId",
                        userId = existing.userId,
                        targetId = memoryId,
                        opType = OP_DELETE_MEMORY
                    )
                )
                _syncState.value = MemorySyncState.PendingOffline(
                    res?.exceptionOrNull()?.localizedMessage ?: "Cloud delete queued until reconnection."
                )
            }
        }
    }

    suspend fun deleteAllMemories(userId: String = LOCAL_USER_ID) {
        dao.deleteAllMemoriesForUser(userId)
        if (shouldSyncUser(userId)) {
            val res = cloudSync?.deleteAllRemoteMemories(userId)
            if (res?.isSuccess == true) {
                dao.deletePendingSyncOpsForUser(userId)
                _syncState.value = MemorySyncState.Synced(System.currentTimeMillis())
            } else {
                dao.insertPendingSyncOp(
                    PendingSyncOpEntity(
                        id = "wipe_$userId",
                        userId = userId,
                        targetId = userId,
                        opType = OP_DELETE_ALL_MEMORIES
                    )
                )
                _syncState.value = MemorySyncState.PendingOffline(
                    res?.exceptionOrNull()?.localizedMessage ?: "Cloud wipe queued until reconnection."
                )
            }
        }
    }

    suspend fun syncWithCloud(userId: String): Result<CloudSyncSummary> {
        if (!shouldSyncUser(userId) || cloudSync == null) {
            _syncState.value = MemorySyncState.LocalOnly
            return Result.success(CloudSyncSummary(pushedCount = 0, pulledRecords = emptyList()))
        }

        _syncState.value = MemorySyncState.Syncing

        // 1. Flush queued offline permanent deletes BEFORE pulling so deleted docs cannot resurrect.
        val pendingOps = dao.getPendingSyncOpsOnce(userId)
        val flushedDeletedIds = mutableSetOf<String>()
        for (op in pendingOps) {
            val opRes = when (op.opType) {
                OP_DELETE_MEMORY -> cloudSync.deleteMemoryPermanently(userId, op.targetId).also {
                    if (it.isSuccess) flushedDeletedIds.add(op.targetId)
                }
                OP_DELETE_ALL_MEMORIES -> cloudSync.deleteAllRemoteMemories(userId)
                else -> Result.success(Unit)
            }
            if (opRes.isSuccess) {
                dao.deletePendingSyncOp(op.id)
            } else {
                val err = opRes.exceptionOrNull()
                if (err is CancellationException) throw err
                val msg = err?.localizedMessage ?: "Queued delete sync paused until connection resumes."
                _syncState.value = MemorySyncState.PendingOffline(msg)
                return Result.failure(err ?: IllegalStateException(msg))
            }
        }

        // 2. Bidirectional LWW sync for active & soft-deleted records
        val localRecords = dao.getAllMemoriesIncludingDeletedOnce(userId).map { it.toRecord() }
        val result = cloudSync.syncWithCloud(userId, localRecords)

        return result.onSuccess { summary ->
            val pendingAfter = dao.getPendingSyncOpsOnce(userId).map { it.targetId }.toSet()
            for (pulled in summary.pulledRecords) {
                if (pulled.id !in flushedDeletedIds && pulled.id !in pendingAfter) {
                    dao.insertMemory(pulled.toEntity())
                }
            }
            _syncState.value = MemorySyncState.Synced(summary.syncedAtMillis)
        }.onFailure { err ->
            if (err is CancellationException) throw err
            _syncState.value = MemorySyncState.PendingOffline(
                err.localizedMessage ?: "Cloud sync paused until connection resumes."
            )
        }
    }

    fun observeCloudMemories(userId: String): Flow<List<MemoryRecord>> {
        if (!shouldSyncUser(userId) || cloudSync == null) {
            return emptyFlow()
        }
        return cloudSync.observeRemoteMemories(userId).onEach { remoteRecords ->
            val pendingDeletes = dao.getPendingSyncOpsOnce(userId)
                .filter { it.opType == OP_DELETE_MEMORY }
                .map { FirestoreMemorySyncService.sanitizeFirestoreDocId(it.targetId) }
                .toSet()

            val localMap = dao.getAllMemoriesIncludingDeletedOnce(userId).associateBy {
                FirestoreMemorySyncService.sanitizeFirestoreDocId(it.id)
            }
            for (remote in remoteRecords) {
                if (remote.id in pendingDeletes) continue
                val local = localMap[remote.id]
                val remoteStamp = maxOf(remote.updatedAt, remote.deletedAt ?: 0L)
                val localStamp = if (local != null) maxOf(local.updatedAt, local.deletedAt ?: 0L) else -1L
                if (local == null || remoteStamp > localStamp) {
                    dao.insertMemory(remote.toEntity())
                }
            }
            _syncState.value = MemorySyncState.Synced(System.currentTimeMillis())
        }
    }

    private suspend fun pushRecordIfCloudEnabled(record: MemoryRecord) {
        if (!shouldSyncUser(record.userId) || cloudSync == null) {
            _syncState.value = MemorySyncState.LocalOnly
            return
        }
        val res = cloudSync.pushMemory(record)
        _syncState.value = if (res.isSuccess) {
            MemorySyncState.Synced(System.currentTimeMillis())
        } else {
            MemorySyncState.PendingOffline(
                res.exceptionOrNull()?.localizedMessage ?: "Saved offline; will sync when reconnected."
            )
        }
    }

    private fun shouldSyncUser(userId: String): Boolean {
        return cloudSync != null && userId.isNotBlank() && userId != LOCAL_USER_ID && userId != "guest_session"
    }

    private fun MemoryEntity.toRecord(): MemoryRecord = MemoryRecord(
        id = id,
        userId = userId,
        key = key,
        category = category,
        content = content,
        isDeleted = isDeleted,
        deletedAt = deletedAt,
        createdAt = createdAt,
        updatedAt = updatedAt
    )

    private fun MemoryRecord.toEntity(): MemoryEntity = MemoryEntity(
        id = id,
        userId = userId,
        key = key,
        category = category,
        content = content,
        isDeleted = isDeleted,
        deletedAt = deletedAt,
        createdAt = createdAt,
        updatedAt = updatedAt
    )

    companion object {
        const val LOCAL_USER_ID = "local_user_1"
        const val OP_DELETE_MEMORY = "DELETE_MEMORY"
        const val OP_DELETE_ALL_MEMORIES = "DELETE_ALL_MEMORIES"

        private val SENSITIVE_KEY_VALUE_REGEX = Regex(
            "(?:password|passwd|passcode|otp|one[-\\s]?time[-\\s]?code|pin\\s+code|secret\\s*key|api\\s*key|private\\s*key|bearer\\s+token|cvv|card\\s*number|credit\\s*card|ssn|social\\s*security)\\s*(?:is|=|:)\\s*\\S+",
            RegexOption.IGNORE_CASE
        )
        private val SECRET_TOKEN_REGEX = Regex(
            "(?:AIza[0-9A-Za-z_\\-]{20,}|sk-[A-Za-z0-9]{16,}|ghp_[A-Za-z0-9]{20,}|-----BEGIN [A-Z ]+PRIVATE KEY-----)"
        )
        private val CARD_NUMBER_REGEX = Regex("\\b(?:\\d[ -]*?){13,19}\\b")

        fun containsSensitiveData(text: String): Boolean {
            if (text.isBlank()) return false
            if (SENSITIVE_KEY_VALUE_REGEX.containsMatchIn(text)) return true
            if (SECRET_TOKEN_REGEX.containsMatchIn(text)) return true
            val digitsOnly = text.replace(Regex("[^0-9]"), "")
            if (CARD_NUMBER_REGEX.containsMatchIn(text) && digitsOnly.length in 13..19) {
                val lower = text.lowercase()
                if ("card" in lower || "visa" in lower || "mastercard" in lower || "account" in lower || "cvv" in lower) {
                    return true
                }
            }
            return false
        }

        fun normalizeForComparison(text: String): String {
            return text.lowercase()
                .replace(Regex("[^a-z0-9\\u0600-\\u06ff\\s]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
        }

        /**
         * Selects the most contextually relevant memories instead of dumping every stored row blindly.
         * Communication preferences & active projects stay prioritized; remaining slots go to keyword matches & recency.
         */
        fun retrieveRelevantMemories(
            query: String,
            memories: List<MemoryRecord>,
            limit: Int = 12
        ): List<MemoryRecord> {
            val active = memories.filter { !it.isDeleted && it.category != "preferred_name" && it.content.isNotBlank() }
            if (active.isEmpty() || limit <= 0) return emptyList()

            val queryTokens = normalizeForComparison(query)
                .split(" ")
                .filter { it.length >= 3 }
                .toSet()

            val ranked = active.sortedByDescending { mem ->
                val baseWeight = when (mem.category.lowercase()) {
                    "preference" -> 40
                    "project" -> 35
                    "summary" -> 25
                    "learning" -> 20
                    "personal" -> 15
                    else -> 10
                }
                val memTokens = normalizeForComparison(mem.content).split(" ").toSet()
                val overlapScore = if (queryTokens.isEmpty()) 0 else queryTokens.count { q ->
                    memTokens.any { m -> m.contains(q) || q.contains(m) }
                } * 30
                val recencyBonus = (mem.updatedAt / 1_000_000L).toInt().coerceAtLeast(0) % 10
                baseWeight + overlapScore + recencyBonus
            }

            return ranked
                .distinctBy { "${it.category}:${normalizeForComparison(it.content)}" }
                .take(limit)
        }
    }
}

