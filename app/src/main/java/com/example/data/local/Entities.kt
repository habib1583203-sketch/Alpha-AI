package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val userId: String = "local_user_1",
    val title: String,
    val isDeleted: Boolean = false,
    val deletedAt: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "messages")
data class MessageEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val conversationId: String,
    val userId: String = "local_user_1",
    val role: String, // "user", "assistant", "system"
    val content: String,
    val hasCreatorPhoto: Boolean = false,
    val attachmentName: String? = null,
    val attachmentMimeType: String? = null,
    val attachmentPath: String? = null,
    val detectedLanguage: String? = null,
    val translatedContent: String? = null,
    val translationTargetLanguage: String? = null,
    val timestamp: Long = System.currentTimeMillis()
)

@Entity(tableName = "memories")
data class MemoryEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val userId: String = "local_user_1",
    val key: String,
    val category: String, // preferred_name, preference, project, learning, personal
    val content: String,
    val isDeleted: Boolean = false,
    val deletedAt: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "attachments")
data class AttachmentEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val conversationId: String,
    val userId: String = "local_user_1",
    val fileName: String,
    val mimeType: String,
    val localPath: String,
    val sizeBytes: Long,
    val isImage: Boolean,
    val createdAt: Long = System.currentTimeMillis()
)
