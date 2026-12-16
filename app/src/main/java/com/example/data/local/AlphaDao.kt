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

    @Query("SELECT * FROM conversations WHERE isDeleted = 0 AND userId = :userId AND title LIKE '%' || :query || '%' ORDER BY updatedAt DESC")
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

    @Query("DELETE FROM conversations WHERE id = :conversationId")
    suspend fun permanentDeleteConversation(conversationId: String)

    // --- Messages ---
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY timestamp ASC")
    fun getMessagesForConversation(conversationId: String): Flow<List<MessageEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: MessageEntity)

    @Query("DELETE FROM messages WHERE conversationId = :conversationId")
    suspend fun deleteMessagesForConversation(conversationId: String)

    // --- Attachments (Images & Files, User Isolated) ---
    @Query("SELECT * FROM attachments WHERE userId = :userId ORDER BY createdAt DESC")
    fun getAttachmentsForUser(userId: String = "local_user_1"): Flow<List<AttachmentEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAttachment(attachment: AttachmentEntity)

    @Query("DELETE FROM attachments WHERE id = :attachmentId")
    suspend fun deleteAttachment(attachmentId: String)

    // --- Smart Memories (User Isolated & Filtered by isDeleted = 0) ---
    @Query("SELECT * FROM memories WHERE isDeleted = 0 AND userId = :userId ORDER BY updatedAt DESC")
    fun getAllMemories(userId: String = "local_user_1"): Flow<List<MemoryEntity>>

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

    // --- Delete My Data (Total User Wipe) ---
    @Query("DELETE FROM conversations WHERE userId = :userId")
    suspend fun deleteAllConversationsForUser(userId: String)

    @Query("DELETE FROM messages WHERE userId = :userId")
    suspend fun deleteAllMessagesForUser(userId: String)

    @Query("DELETE FROM memories WHERE userId = :userId")
    suspend fun deleteAllMemoriesForUser(userId: String)

    @Query("DELETE FROM attachments WHERE userId = :userId")
    suspend fun deleteAllAttachmentsForUser(userId: String)
}
