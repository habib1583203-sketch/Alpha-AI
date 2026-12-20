package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface AlphaDao {
    // --- Active Conversations (User Isolated & Filtered by isDeleted = 0) ---
    @Query("SELECT * FROM conversations WHERE isDeleted = 0 AND userId = :userId ORDER BY updatedAt DESC")
    fun getAllConversations(userId: String = "local_user_1"): Flow<List<ConversationEntity>>

    @Query(
        """
        SELECT DISTINCT c.* FROM conversations c
        LEFT JOIN messages m ON m.conversationId = c.id
        WHERE c.isDeleted = 0 AND c.userId = :userId
          AND (c.title LIKE '%' || :query || '%' OR m.content LIKE '%' || :query || '%')
        ORDER BY c.updatedAt DESC
        """
    )
    fun searchConversations(query: String, userId: String = "local_user_1"): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE id = :conversationId")
    suspend fun getConversationById(conversationId: String): ConversationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertConversation(conversation: ConversationEntity)

    @Query("UPDATE conversations SET title = :newTitle, updatedAt = :updatedAt WHERE id = :conversationId")
    suspend fun renameConversation(conversationId: String, newTitle: String, updatedAt: Long = System.currentTimeMillis())

    // --- Soft Delete & Recovery for Conversations ---
    @Query("UPDATE conversations SET isDeleted = 1, deletedAt = :deletedAt WHERE id = :conversationId")
    suspend fun softDeleteConversation(conversationId: String, deletedAt: Long = System.currentTimeMillis())

    @Query("UPDATE conversations SET isDeleted = 0, deletedAt = NULL WHERE id = :conversationId")
    suspend fun restoreConversation(conversationId: String)

    @Query("SELECT * FROM conversations WHERE isDeleted = 1 AND userId = :userId ORDER BY deletedAt DESC")
    fun getTrashConversations(userId: String = "local_user_1"): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE userId = :userId ORDER BY updatedAt DESC")
    suspend fun getAllConversationsIncludingDeletedOnce(userId: String = "local_user_1"): List<ConversationEntity>

    @Query("DELETE FROM conversations WHERE id = :conversationId")
    suspend fun permanentDeleteConversation(conversationId: String)

    // --- Messages ---
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY timestamp ASC")
    fun getMessagesForConversation(conversationId: String): Flow<List<MessageEntity>>

    @Query(
        """
        SELECT m.* FROM messages m
        INNER JOIN conversations c ON c.id = m.conversationId
        WHERE c.isDeleted = 0 AND m.userId = :userId AND m.content LIKE '%' || :query || '%'
        ORDER BY m.timestamp DESC LIMIT 50
        """
    )
    fun searchMessages(query: String, userId: String = "local_user_1"): Flow<List<MessageEntity>>

    @Query(
        """
        SELECT m.* FROM messages m
        INNER JOIN conversations c ON c.id = m.conversationId
        WHERE c.isDeleted = 0 AND m.userId = :userId AND m.content LIKE '%' || :query || '%'
        ORDER BY m.timestamp DESC LIMIT :limit
        """
    )
    suspend fun searchMessagesOnce(query: String, userId: String = "local_user_1", limit: Int = 15): List<MessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: MessageEntity)

    @Query("DELETE FROM messages WHERE conversationId = :conversationId")
    suspend fun deleteMessagesForConversation(conversationId: String)

    // --- Attachments (Images & Files, User Isolated) ---
    @Query("SELECT * FROM attachments WHERE userId = :userId ORDER BY createdAt DESC")
    fun getAttachmentsForUser(userId: String = "local_user_1"): Flow<List<AttachmentEntity>>

    @Query("SELECT * FROM attachments WHERE userId = :userId ORDER BY createdAt DESC")
    suspend fun getAttachmentsOnce(userId: String = "local_user_1"): List<AttachmentEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAttachment(attachment: AttachmentEntity)

    @Query("DELETE FROM attachments WHERE id = :attachmentId")
    suspend fun deleteAttachment(attachmentId: String)

    // --- Smart Memories (User Isolated & Filtered by isDeleted = 0) ---
    @Query("SELECT * FROM memories WHERE isDeleted = 0 AND userId = :userId ORDER BY updatedAt DESC")
    fun getAllMemories(userId: String = "local_user_1"): Flow<List<MemoryEntity>>

    @Query("SELECT * FROM memories WHERE isDeleted = 0 AND userId = :userId ORDER BY updatedAt DESC")
    suspend fun getActiveMemoriesOnce(userId: String = "local_user_1"): List<MemoryEntity>

    @Query("SELECT * FROM memories WHERE isDeleted = 0 AND userId = :userId AND (content LIKE '%' || :query || '%' OR category LIKE '%' || :query || '%' OR `key` LIKE '%' || :query || '%') ORDER BY updatedAt DESC")
    fun searchMemories(query: String, userId: String = "local_user_1"): Flow<List<MemoryEntity>>

    @Query("SELECT * FROM memories WHERE isDeleted = 0 AND userId = :userId AND category = :category ORDER BY updatedAt DESC")
    fun getMemoriesByCategory(category: String, userId: String = "local_user_1"): Flow<List<MemoryEntity>>

    @Query("SELECT * FROM memories WHERE isDeleted = 0 AND userId = :userId AND `key` = :key LIMIT 1")
    suspend fun getMemoryByKey(key: String, userId: String = "local_user_1"): MemoryEntity?

    @Query("SELECT * FROM memories WHERE id = :memoryId LIMIT 1")
    suspend fun getMemoryById(memoryId: String): MemoryEntity?

    @Query("SELECT * FROM memories WHERE userId = :userId ORDER BY updatedAt DESC")
    suspend fun getAllMemoriesIncludingDeletedOnce(userId: String = "local_user_1"): List<MemoryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMemory(memory: MemoryEntity)

    @Query("UPDATE memories SET category = :category, content = :content, updatedAt = :updatedAt WHERE id = :memoryId")
    suspend fun updateMemory(memoryId: String, category: String, content: String, updatedAt: Long = System.currentTimeMillis())

    // --- Soft Delete & Recovery for Memories ---
    @Query("UPDATE memories SET isDeleted = 1, deletedAt = :deletedAt WHERE id = :memoryId")
    suspend fun softDeleteMemory(memoryId: String, deletedAt: Long = System.currentTimeMillis())

    @Query("UPDATE memories SET isDeleted = 0, deletedAt = NULL WHERE id = :memoryId")
    suspend fun restoreMemory(memoryId: String)

    @Query("SELECT * FROM memories WHERE isDeleted = 1 AND userId = :userId ORDER BY deletedAt DESC")
    fun getTrashMemories(userId: String = "local_user_1"): Flow<List<MemoryEntity>>

    @Query("DELETE FROM memories WHERE id = :memoryId")
    suspend fun permanentDeleteMemory(memoryId: String)

    // --- Persistent Offline Sync Queue ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPendingSyncOp(op: PendingSyncOpEntity)

    @Query("SELECT * FROM pending_sync_ops WHERE userId = :userId ORDER BY createdAt ASC")
    suspend fun getPendingSyncOpsOnce(userId: String): List<PendingSyncOpEntity>

    @Query("DELETE FROM pending_sync_ops WHERE id = :opId")
    suspend fun deletePendingSyncOp(opId: String)

    @Query("DELETE FROM pending_sync_ops WHERE userId = :userId")
    suspend fun deletePendingSyncOpsForUser(userId: String)

    // --- Workspace Documents & Multi-File Projects (User Isolated) ---
    @Query("SELECT * FROM workspace_files WHERE userId = :userId ORDER BY updatedAt DESC")
    fun getWorkspaceFiles(userId: String = "local_user_1"): Flow<List<WorkspaceFileEntity>>

    @Query("SELECT * FROM workspace_files WHERE userId = :userId ORDER BY updatedAt DESC")
    suspend fun getWorkspaceFilesOnce(userId: String = "local_user_1"): List<WorkspaceFileEntity>

    @Query("SELECT * FROM workspace_files WHERE userId = :userId AND projectName = :projectName ORDER BY relativePath ASC")
    suspend fun getProjectFilesOnce(userId: String, projectName: String): List<WorkspaceFileEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWorkspaceFile(file: WorkspaceFileEntity)

    @Query("DELETE FROM workspace_files WHERE id = :fileId AND userId = :userId")
    suspend fun deleteWorkspaceFile(fileId: String, userId: String)

    // --- Delete My Data (Total User Wipe) ---
    @Query("DELETE FROM conversations WHERE userId = :userId")
    suspend fun deleteAllConversationsForUser(userId: String)

    @Query("DELETE FROM messages WHERE userId = :userId")
    suspend fun deleteAllMessagesForUser(userId: String)

    @Query("DELETE FROM memories WHERE userId = :userId")
    suspend fun deleteAllMemoriesForUser(userId: String)

    @Query("DELETE FROM attachments WHERE userId = :userId")
    suspend fun deleteAllAttachmentsForUser(userId: String)

    @Query("DELETE FROM workspace_files WHERE userId = :userId")
    suspend fun deleteAllWorkspaceFilesForUser(userId: String)
}
