package com.example.data.repository

import com.example.data.local.AlphaDao
import com.example.data.local.AttachmentEntity
import com.example.data.local.ConversationEntity
import com.example.data.local.MessageEntity
import kotlinx.coroutines.flow.Flow

class ChatRepository(private val dao: AlphaDao) {
    val allConversations: Flow<List<ConversationEntity>>
        get() = dao.getAllConversations("local_user_1")

    fun getConversations(userId: String = "local_user_1"): Flow<List<ConversationEntity>> {
        return dao.getAllConversations(userId)
    }

    fun searchConversations(query: String, userId: String = "local_user_1"): Flow<List<ConversationEntity>> {
        return dao.searchConversations(query, userId)
    }

    fun getTrashConversations(userId: String = "local_user_1"): Flow<List<ConversationEntity>> {
        return dao.getTrashConversations(userId)
    }

    fun getMessages(conversationId: String): Flow<List<MessageEntity>> {
        return dao.getMessagesForConversation(conversationId)
    }

    fun getAttachments(userId: String = "local_user_1"): Flow<List<AttachmentEntity>> {
        return dao.getAttachmentsForUser(userId)
    }

    suspend fun createConversation(title: String, userId: String = "local_user_1"): String {
        val conversation = ConversationEntity(title = title, userId = userId)
        dao.insertConversation(conversation)
        return conversation.id
    }

    suspend fun renameConversation(conversationId: String, newTitle: String) {
        dao.renameConversation(conversationId, newTitle)
    }

    suspend fun updateConversationTitle(conversationId: String, newTitle: String) {
        dao.renameConversation(conversationId, newTitle)
    }

    fun getWorkspaceFiles(userId: String = "local_user_1") = dao.getWorkspaceFiles(userId)

    suspend fun getWorkspaceFilesOnce(userId: String = "local_user_1") = dao.getWorkspaceFilesOnce(userId)

    suspend fun saveWorkspaceFile(file: com.example.data.local.WorkspaceFileEntity) {
        dao.insertWorkspaceFile(file)
    }

    suspend fun deleteWorkspaceFile(fileId: String, userId: String) {
        dao.deleteWorkspaceFile(fileId, userId)
    }

    suspend fun addMessage(
        conversationId: String,
        role: String,
        content: String,
        userId: String = "local_user_1",
        hasCreatorPhoto: Boolean = false,
        attachmentName: String? = null,
        attachmentMimeType: String? = null,
        attachmentPath: String? = null,
        detectedLanguage: String? = null,
        translatedContent: String? = null,
        translationTargetLanguage: String? = null,
        personalityLabel: String? = null,
        generatedImagePath: String? = null,
        generatedImagePrompt: String? = null,
        isAiGeneratedImage: Boolean = false,
        structuredPayloadJson: String? = null
    ) {
        val message = MessageEntity(
            conversationId = conversationId,
            userId = userId,
            role = role,
            content = content,
            hasCreatorPhoto = hasCreatorPhoto,
            attachmentName = attachmentName,
            attachmentMimeType = attachmentMimeType,
            attachmentPath = attachmentPath,
            detectedLanguage = detectedLanguage,
            translatedContent = translatedContent,
            translationTargetLanguage = translationTargetLanguage,
            personalityLabel = personalityLabel,
            generatedImagePath = generatedImagePath,
            generatedImagePrompt = generatedImagePrompt,
            isAiGeneratedImage = isAiGeneratedImage,
            structuredPayloadJson = structuredPayloadJson,
            timestamp = System.currentTimeMillis()
        )
        dao.insertMessage(message)

        val conv = dao.getConversationById(conversationId)
        if (conv != null) {
            dao.insertConversation(conv.copy(updatedAt = System.currentTimeMillis()))
        }
    }

    suspend fun saveAttachment(attachment: AttachmentEntity) {
        dao.insertAttachment(attachment)
    }

    suspend fun deleteAttachment(attachmentId: String) {
        dao.deleteAttachment(attachmentId)
    }

    suspend fun deleteConversation(conversationId: String) {
        dao.softDeleteConversation(conversationId, System.currentTimeMillis())
    }

    suspend fun softDeleteConversation(conversationId: String) {
        dao.softDeleteConversation(conversationId, System.currentTimeMillis())
    }

    suspend fun restoreConversation(conversationId: String) {
        dao.restoreConversation(conversationId)
    }

    suspend fun permanentDeleteConversation(conversationId: String) {
        dao.deleteMessagesForConversation(conversationId)
        dao.permanentDeleteConversation(conversationId)
    }

    suspend fun deleteAllUserData(userId: String = "local_user_1") {
        dao.deleteAllConversationsForUser(userId)
        dao.deleteAllMessagesForUser(userId)
        dao.deleteAllMemoriesForUser(userId)
        dao.deleteAllAttachmentsForUser(userId)
        dao.deleteAllWorkspaceFilesForUser(userId)
    }
}
