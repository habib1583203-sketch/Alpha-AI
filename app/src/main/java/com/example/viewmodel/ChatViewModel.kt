package com.example.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.AlphaDatabase
import com.example.data.local.ConversationEntity
import com.example.data.local.MessageEntity
import com.example.data.network.WeatherService
import com.example.data.repository.AiRepository
import com.example.data.repository.ChatRepository
import com.example.data.repository.MemoryRepository
import com.example.model.MemoryRecord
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
    private val memoryRepository: MemoryRepository
    private val aiRepository = AiRepository()

    private val _userId = MutableStateFlow("local_user_1")
    val userId: StateFlow<String> = _userId.asStateFlow()

    init {
        val db = AlphaDatabase.getDatabase(application)
        chatRepository = ChatRepository(db.alphaDao())
        memoryRepository = MemoryRepository(db.alphaDao())
    }

    val conversations: StateFlow<List<ConversationEntity>> = _userId
        .flatMapLatest { uid -> chatRepository.getConversations(uid) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val trashConversations: StateFlow<List<ConversationEntity>> = _userId
        .flatMapLatest { uid -> chatRepository.getTrashConversations(uid) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val memories: StateFlow<List<MemoryRecord>> = _userId
        .flatMapLatest { uid -> memoryRepository.getAllMemories(uid) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val trashMemories: StateFlow<List<MemoryRecord>> = _userId
        .flatMapLatest { uid -> memoryRepository.getTrashMemories(uid) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _preferredName = MutableStateFlow("")
    val preferredName: StateFlow<String> = _preferredName.asStateFlow()

    init {
        viewModelScope.launch {
            val name = memoryRepository.getPreferredName(_userId.value)
            if (!name.isNullOrBlank()) {
                _preferredName.value = name
            }
        }
    }

    private val _currentConversationId = MutableStateFlow<String?>(null)
    val currentConversationId: StateFlow<String?> = _currentConversationId.asStateFlow()

    private val _messages = MutableStateFlow<List<MessageEntity>>(emptyList())
    val messages: StateFlow<List<MessageEntity>> = _messages.asStateFlow()

    private val _chatUiState = MutableStateFlow<ChatUiState>(ChatUiState.Idle)
    val chatUiState: StateFlow<ChatUiState> = _chatUiState.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    val searchResults: StateFlow<List<ConversationEntity>> = combine(_searchQuery, _userId) { query, uid ->
        query to uid
    }.debounce(300)
        .flatMapLatest { (query, uid) ->
            if (query.isBlank()) {
                chatRepository.getConversations(uid)
            } else {
                chatRepository.searchConversations(query, uid)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun setUserId(uid: String) {
        _userId.value = uid
        viewModelScope.launch {
            val name = memoryRepository.getPreferredName(uid)
            _preferredName.value = name ?: ""
        }
    }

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
        val convId = chatRepository.createConversation(title, _userId.value)
        _currentConversationId.value = convId
        selectConversation(convId)
        return convId
    }

    fun renameConversation(conversationId: String, newTitle: String) {
        if (newTitle.isBlank()) return
        viewModelScope.launch {
            chatRepository.renameConversation(conversationId, newTitle.trim())
        }
    }

    fun setPreferredName(name: String) {
        val trimmed = name.trim()
        _preferredName.value = trimmed
        viewModelScope.launch {
            memoryRepository.savePreferredName(_userId.value, trimmed)
        }
    }

    fun saveMemory(key: String, category: String, content: String) {
        viewModelScope.launch {
            memoryRepository.saveMemory(key, category, content, _userId.value)
        }
    }

    fun softDeleteMemory(memoryId: String) {
        viewModelScope.launch {
            memoryRepository.softDeleteMemory(memoryId)
        }
    }

    fun restoreMemory(memoryId: String) {
        viewModelScope.launch {
            memoryRepository.restoreMemory(memoryId)
        }
    }

    fun permanentDeleteMemory(memoryId: String) {
        viewModelScope.launch {
            memoryRepository.permanentDeleteMemory(memoryId)
        }
    }

    fun softDeleteConversation(conversationId: String) {
        viewModelScope.launch {
            chatRepository.softDeleteConversation(conversationId)
            if (_currentConversationId.value == conversationId) {
                _currentConversationId.value = null
                _messages.value = emptyList()
            }
        }
    }

    fun deleteConversation(conversationId: String) {
        softDeleteConversation(conversationId)
    }

    fun restoreConversation(conversationId: String) {
        viewModelScope.launch {
            chatRepository.restoreConversation(conversationId)
        }
    }

    fun permanentDeleteConversation(conversationId: String) {
        viewModelScope.launch {
            chatRepository.permanentDeleteConversation(conversationId)
            if (_currentConversationId.value == conversationId) {
                _currentConversationId.value = null
                _messages.value = emptyList()
            }
        }
    }

    fun deleteAllUserData() {
        viewModelScope.launch {
            val uid = _userId.value
            chatRepository.deleteAllUserData(uid)
            _preferredName.value = ""
            _currentConversationId.value = null
            _messages.value = emptyList()
        }
    }

    private fun detectAndProcessMemoryCommand(userText: String) {
        val lower = userText.lowercase().trim()

        // 1. Preferred Name commands
        val callMeRegex = Regex("(?:from now on(?:,|\\s+)?\\s*)?(?:please\\s+)?(?:call me|my name is)\\s+([A-Za-z0-9_\\-\\s]+)", RegexOption.IGNORE_CASE)
        val match = callMeRegex.find(userText)
        if (match != null) {
            val extractedName = match.groupValues[1].trim().trimEnd('.', '!', ',')
            if (extractedName.length in 2..30 && !extractedName.equals("alpha", ignoreCase = true)) {
                setPreferredName(extractedName)
                saveMemory("preferred_name", "preferred_name", "User's preferred name is $extractedName")
            }
        }

        // 2. Explicit "Remember that ..." commands
        val rememberRegex = Regex("(?:please\\s+)?remember(?:\\s+that)?\\s+(.+)", RegexOption.IGNORE_CASE)
        val rememberMatch = rememberRegex.find(userText)
        if (rememberMatch != null) {
            val fact = rememberMatch.groupValues[1].trim().trimEnd('.', '!')
            if (fact.isNotBlank()) {
                val key = "mem_" + System.currentTimeMillis()
                saveMemory(key, "fact", fact)
            }
        }
    }

    private fun extractCityForWeather(prompt: String): String {
        val lower = prompt.lowercase()
        val inRegex = Regex("(?:weather|temperature|forecast|mausam)\\s+(?:in|of|for|at)\\s+([A-Za-z\\s]+)", RegexOption.IGNORE_CASE)
        val match = inRegex.find(prompt)
        if (match != null) {
            val city = match.groupValues[1].trim().trimEnd('?', '.', '!')
            if (city.isNotBlank()) return city
        }
        return "Islamabad"
    }

    fun sendMessage(content: String) {
        if (content.isBlank()) return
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

            // Detect and persist memories if user gave a memory command
            detectAndProcessMemoryCommand(content)

            // Prepare isolated recent context history from current conversation only
            val historyContext = _messages.value.map { it.role to it.content }

            // Save user message locally
            chatRepository.addMessage(convId, "user", content, _userId.value)
            _chatUiState.value = ChatUiState.Loading

            // Weather live lookup if needed
            val intent = aiRepository.detectIntent(content, historyContext)
            val weatherContext = if (intent == com.example.data.repository.IntentType.WEATHER) {
                val city = extractCityForWeather(content)
                WeatherService.fetchWeather(city).getOrNull()
            } else null

            // Active memories string list
            val activeMemoryStrings = memories.value.map { it.content }

            try {
                var assistantReply = ""
                aiRepository.generateStream(
                    prompt = content,
                    recentHistory = historyContext,
                    preferredName = _preferredName.value.ifBlank { null },
                    activeMemories = activeMemoryStrings,
                    weatherContext = weatherContext
                ) { partial ->
                    assistantReply = partial
                    _chatUiState.value = ChatUiState.Streaming(partial)
                }

                if (assistantReply.isNotBlank()) {
                    val hasCreatorPhoto = assistantReply.contains("[CREATOR_PHOTO]") ||
                            intent == com.example.data.repository.IntentType.CREATOR_PHOTO
                    chatRepository.addMessage(
                        conversationId = convId,
                        role = "assistant",
                        content = assistantReply,
                        userId = _userId.value,
                        hasCreatorPhoto = hasCreatorPhoto
                    )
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

            val intent = aiRepository.detectIntent(lastUserMessage.content, historyContext)
            val weatherContext = if (intent == com.example.data.repository.IntentType.WEATHER) {
                val city = extractCityForWeather(lastUserMessage.content)
                WeatherService.fetchWeather(city).getOrNull()
            } else null

            val activeMemoryStrings = memories.value.map { it.content }

            try {
                var assistantReply = ""
                aiRepository.generateStream(
                    prompt = lastUserMessage.content,
                    recentHistory = historyContext,
                    preferredName = _preferredName.value.ifBlank { null },
                    activeMemories = activeMemoryStrings,
                    weatherContext = weatherContext
                ) { partial ->
                    assistantReply = partial
                    _chatUiState.value = ChatUiState.Streaming(partial)
                }

                if (assistantReply.isNotBlank()) {
                    val hasCreatorPhoto = assistantReply.contains("[CREATOR_PHOTO]") ||
                            intent == com.example.data.repository.IntentType.CREATOR_PHOTO
                    chatRepository.addMessage(
                        conversationId = convId,
                        role = "assistant",
                        content = assistantReply,
                        userId = _userId.value,
                        hasCreatorPhoto = hasCreatorPhoto
                    )
                    _chatUiState.value = ChatUiState.Idle
                } else {
                    _chatUiState.value = ChatUiState.Error("Model returned an empty response.")
                }
            } catch (e: Exception) {
                _chatUiState.value = ChatUiState.Error(e.localizedMessage ?: "Failed to regenerate AI response.")
            }
        }
    }
}
