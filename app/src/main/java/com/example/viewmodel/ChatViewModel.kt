package com.example.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.AlphaDatabase
import com.example.data.local.ConversationEntity
import com.example.data.local.MessageEntity
import com.example.data.repository.ChatRepository
import com.example.data.repository.AiRepository
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

sealed interface ChatUiState {
    data object Idle : ChatUiState
    data object Loading : ChatUiState
    data class Streaming(val partialText: String) : ChatUiState
    data class Error(val message: String) : ChatUiState
}

class ChatViewModel(application: Application) : AndroidViewModel(application) {
    private val chatRepository: ChatRepository
    private val aiRepository = AiRepository()

    init {
        val db = AlphaDatabase.getDatabase(application)
        chatRepository = ChatRepository(db.alphaDao())
    }

    val conversations: StateFlow<List<ConversationEntity>> = chatRepository.allConversations
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _currentConversationId = MutableStateFlow<String?>(null)
    val currentConversationId: StateFlow<String?> = _currentConversationId.asStateFlow()

    private val _messages = MutableStateFlow<List<MessageEntity>>(emptyList())
    val messages: StateFlow<List<MessageEntity>> = _messages.asStateFlow()

    private val _chatUiState = MutableStateFlow<ChatUiState>(ChatUiState.Idle)
    val chatUiState: StateFlow<ChatUiState> = _chatUiState.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    val searchResults: StateFlow<List<ConversationEntity>> = _searchQuery
        .debounce(300)
        .flatMapLatest { query ->
            if (query.isBlank()) {
                chatRepository.allConversations
            } else {
                chatRepository.searchConversations(query)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun selectConversation(conversationId: String?) {
        _currentConversationId.value = conversationId
        if (conversationId != null) {
            viewModelScope.launch {
                chatRepository.getMessages(conversationId).collect { msgs ->
                    if (_currentConversationId.value == conversationId) {
                        _messages.value = msgs
                    }
                }
            }
        } else {
            _messages.value = emptyList()
        }
    }

    suspend fun startNewConversation(initialMessage: String? = null): String {
        val title = if (!initialMessage.isNullOrBlank()) {
            if (initialMessage.length > 30) initialMessage.take(28) + "..." else initialMessage
        } else {
            "New Alpha Session"
        }
        val convId = chatRepository.createConversation(title)
        _currentConversationId.value = convId
        selectConversation(convId)
        return convId
    }

    fun sendMessage(content: String) {
        if (content.isBlank()) return
        // Prevent duplicate sends while an existing request is processing
        if (_chatUiState.value is ChatUiState.Loading || _chatUiState.value is ChatUiState.Streaming) return

        viewModelScope.launch {
            var convId = _currentConversationId.value
            if (convId == null) {
                convId = startNewConversation(content)
            } else {
                val currentConv = conversations.value.find { it.id == convId }
                if (currentConv != null && currentConv.title == "New Alpha Session") {
                    val newTitle = if (content.length > 30) content.take(28) + "..." else content
                    chatRepository.updateConversationTitle(convId, newTitle)
                }
            }

            // Prepare isolated recent context history from current conversation only
            val historyContext = _messages.value.map { it.role to it.content }

            // Save user message locally
            chatRepository.addMessage(convId, "user", content)
            _chatUiState.value = ChatUiState.Loading

            try {
                var assistantReply = ""
                aiRepository.generateStream(
                    prompt = content,
                    recentHistory = historyContext
                ) { partial ->
                    assistantReply = partial
                    _chatUiState.value = ChatUiState.Streaming(partial)
                }

                if (assistantReply.isNotBlank()) {
                    chatRepository.addMessage(convId, "assistant", assistantReply)
                    _chatUiState.value = ChatUiState.Idle
                } else {
                    _chatUiState.value = ChatUiState.Error("Model returned an empty response.")
                }
            } catch (e: Exception) {
                _chatUiState.value = ChatUiState.Error(e.localizedMessage ?: "Failed to generate AI response.")
            }
        }
    }

    fun regenerateLastResponse() {
        val lastUserMessage = _messages.value.findLast { it.role == "user" } ?: return
        if (_chatUiState.value is ChatUiState.Loading || _chatUiState.value is ChatUiState.Streaming) return

        viewModelScope.launch {
            val convId = _currentConversationId.value ?: return@launch
            val historyContext = _messages.value.dropLast(1).map { it.role to it.content }

            _chatUiState.value = ChatUiState.Loading

            try {
                var assistantReply = ""
                aiRepository.generateStream(
                    prompt = lastUserMessage.content,
                    recentHistory = historyContext
                ) { partial ->
                    assistantReply = partial
                    _chatUiState.value = ChatUiState.Streaming(partial)
                }

                if (assistantReply.isNotBlank()) {
                    chatRepository.addMessage(convId, "assistant", assistantReply)
                    _chatUiState.value = ChatUiState.Idle
                } else {
                    _chatUiState.value = ChatUiState.Error("Model returned an empty response.")
                }
            } catch (e: Exception) {
                _chatUiState.value = ChatUiState.Error(e.localizedMessage ?: "Failed to regenerate AI response.")
            }
        }
    }

    fun deleteConversation(conversationId: String) {
        viewModelScope.launch {
            chatRepository.deleteConversation(conversationId)
            if (_currentConversationId.value == conversationId) {
                _currentConversationId.value = null
                _messages.value = emptyList()
            }
        }
    }
}
