package com.example.data.repository

import com.example.data.local.AlphaDao
import com.example.data.local.MemoryEntity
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

class MemoryRepository(
    private val dao: AlphaDao,
    private val cloudSync: FirestoreMemorySyncService? = null
) {
    private val _syncState = MutableStateFlow<MemorySyncState>(MemorySyncState.LocalOnly)
    val syncState: StateFlow<MemorySyncState> = _syncState.asStateFlow()

    fun setLocalOnlyState() {
        _syncState.value = MemorySyncState.LocalOnly
    }

    fun getAllMemories(userId: String = "local_user_1"): Flow<List<MemoryRecord>> {
        return dao.getAllMemories(userId).map { entities ->
            entities.map { it.toRecord() }
        }
    }

    fun getTrashMemories(userId: String = "local_user_1"): Flow<List<MemoryRecord>> {
        return dao.getTrashMemories(userId).map { entities ->
            entities.map { it.toRecord() }
        }
    }

    suspend fun getMemoryByKey(key: String, userId: String = "local_user_1"): MemoryRecord? {
        return dao.getMemoryByKey(key, userId)?.toRecord()
    }

    suspend fun saveMemory(
        key: String,
        category: String,
        content: String,
        userId: String = "local_user_1"
    ) {
        val now = System.currentTimeMillis()
        val existing = dao.getMemoryByKey(key, userId)
        val entity = if (existing != null) {
            existing.copy(
                content = content,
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
                content = content,
                createdAt = now,
                updatedAt = now
            )
        }
        dao.insertMemory(entity)
        pushRecordIfCloudEnabled(entity.toRecord())
    }

    suspend fun savePreferredName(userId: String = "local_user_1", name: String) {
        saveMemory(
            key = "preferred_name",
            category = "preferred_name",
            content = name.trim(),
            userId = userId
        )
    }

    suspend fun getPreferredName(userId: String = "local_user_1"): String? {
        return dao.getMemoryByKey("preferred_name", userId)?.content
    }

    suspend fun updateMemory(memoryId: String, category: String, content: String) {
        val trimmed = content.trim()
        if (trimmed.isBlank()) return
        val now = System.currentTimeMillis()
        dao.updateMemory(memoryId, category, trimmed, now)
        dao.getMemoryById(memoryId)?.let { updated ->
            pushRecordIfCloudEnabled(updated.toRecord())
        }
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
            if (res?.isFailure == true) {
                _syncState.value = MemorySyncState.PendingOffline(
                    res.exceptionOrNull()?.localizedMessage ?: "Cloud delete pending reconnection."
                )
            }
        }
    }

    suspend fun deleteAllMemories(userId: String = "local_user_1") {
        dao.deleteAllMemoriesForUser(userId)
        if (shouldSyncUser(userId)) {
            val res = cloudSync?.deleteAllRemoteMemories(userId)
            if (res?.isSuccess == true) {
                _syncState.value = MemorySyncState.Synced(System.currentTimeMillis())
            } else if (res?.isFailure == true) {
                _syncState.value = MemorySyncState.Error(
                    res.exceptionOrNull()?.localizedMessage ?: "Failed to wipe cloud memories."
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
        val localRecords = dao.getAllMemoriesIncludingDeletedOnce(userId).map { it.toRecord() }
        val result = cloudSync.syncWithCloud(userId, localRecords)

        return result.onSuccess { summary ->
            for (pulled in summary.pulledRecords) {
                dao.insertMemory(pulled.toEntity())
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
            val localMap = dao.getAllMemoriesIncludingDeletedOnce(userId).associateBy {
                FirestoreMemorySyncService.sanitizeFirestoreDocId(it.id)
            }
            for (remote in remoteRecords) {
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
    }
}
