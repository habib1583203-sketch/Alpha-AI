package com.example.data.repository

import com.example.data.local.AlphaDao
import com.example.data.local.ConversationEntity
import com.example.data.local.MessageEntity
import kotlinx.coroutines.flow.Flow

class ChatRepository(private val dao: AlphaDao) {
    val allConversations: Flow<List<ConversationEntity>> = dao.getAllConversations()

    fun searchConversations(query: String): Flow<List<ConversationEntity>> {
        return dao.searchConversations(query)
    }

    fun getMessages(conversationId: String): Flow<List<MessageEntity>> {
        return dao.getMessagesForConversation(conversationId)
    }

    suspend fun createConversation(title: String): String {
        val conversation = ConversationEntity(title = title)
        dao.insertConversation(conversation)
        return conversation.id
    }

    suspend fun updateConversationTitle(conversationId: String, title: String) {
        val existing = dao.getConversationById(conversationId)
        if (existing != null) {
            dao.insertConversation(existing.copy(title = title, updatedAt = System.currentTimeMillis()))
        }
    }

    suspend fun addMessage(conversationId: String, role: String, content: String) {
        val message = MessageEntity(conversationId = conversationId, role = role, content = content)
        dao.insertMessage(message)
        // Update conversation timestamp
        val conv = dao.getConversationById(conversationId)
        if (conv != null) {
            dao.insertConversation(conv.copy(updatedAt = System.currentTimeMillis()))
        }
    }

    suspend fun deleteConversation(conversationId: String) {
        dao.deleteMessagesForConversation(conversationId)
        dao.deleteConversation(conversationId)
    }
}
