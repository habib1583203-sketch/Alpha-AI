package com.example.data.repository

import com.example.data.local.AlphaDao
import com.example.data.local.MemoryEntity
import com.example.model.MemoryRecord
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID

class MemoryRepository(private val dao: AlphaDao) {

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
        val existing = dao.getMemoryByKey(key, userId)
        val entity = if (existing != null) {
            existing.copy(
                content = content,
                category = category,
                isDeleted = false,
                deletedAt = null,
                updatedAt = System.currentTimeMillis()
            )
        } else {
            MemoryEntity(
                id = UUID.randomUUID().toString(),
                userId = userId,
                key = key,
                category = category,
                content = content,
                createdAt = System.currentTimeMillis(),
                updatedAt = System.currentTimeMillis()
            )
        }
        dao.insertMemory(entity)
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
        dao.updateMemory(memoryId, category, trimmed, System.currentTimeMillis())
    }

    suspend fun softDeleteMemory(memoryId: String) {
        dao.softDeleteMemory(memoryId, System.currentTimeMillis())
    }

    suspend fun restoreMemory(memoryId: String) {
        dao.restoreMemory(memoryId)
    }

    suspend fun permanentDeleteMemory(memoryId: String) {
        dao.permanentDeleteMemory(memoryId)
    }

    suspend fun deleteAllMemories(userId: String = "local_user_1") {
        dao.deleteAllMemoriesForUser(userId)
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
}
