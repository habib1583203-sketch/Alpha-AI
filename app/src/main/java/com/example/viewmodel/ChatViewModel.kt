package com.example.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.AlphaDatabase
import com.example.data.local.AttachmentEntity
import com.example.data.local.ConversationEntity
import com.example.data.local.MessageEntity
import com.example.data.network.WeatherService
import com.example.data.repository.AiRepository
import com.example.data.repository.ChatRepository
import com.example.data.repository.MemoryRepository
import com.example.model.AppSettings
import com.example.model.MemoryRecord
import com.example.model.PendingAttachment
import com.example.model.SupportedLanguages
import com.example.util.AttachmentHelper
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

sealed interface ChatUiState {
    data object Idle : ChatUiState
    data object Loading : ChatUiState
    data class Streaming(val partialText: String) : ChatUiState
    data class Error(val message: String) : ChatUiState
}

data class ExtractedMemoryCandidate(
    val key: String,
    val category: String,
    val content: String,
    val isPreferredName: Boolean = false
)

object SmartMemoryExtractor {
    private val TRANSIENT_FEELING_PREFIXES = listOf(
        "i am sad", "i am happy", "i am tired", "i am bored", "i am angry",
        "i feel ", "i'm feeling ", "im feeling ", "today i am", "aaj main "
    )

    fun extractExplicitMemories(userText: String): List<ExtractedMemoryCandidate> {
        val trimmed = userText.trim()
        if (trimmed.isBlank()) return emptyList()
        val lower = trimmed.lowercase()

        // Never treat transient emotional or casual personal statements as permanent memory directives
        if (TRANSIENT_FEELING_PREFIXES.any { lower.startsWith(it) }) {
            return emptyList()
        }

        val candidates = mutableListOf<ExtractedMemoryCandidate>()

        // 1. Explicit preferred name / nickname commands
        val callMeRegex = Regex(
            "(?:from now on(?:,|\\s+)?\\s*)?(?:please\\s+)?(?:call me|my name is)\\s+([A-Za-z0-9_\\-\\s]{2,30})",
            RegexOption.IGNORE_CASE
        )
        callMeRegex.find(trimmed)?.let { match ->
            val name = match.groupValues[1].trim().trimEnd('.', '!', ',', '?')
            if (name.length in 2..30 && !name.equals("alpha", ignoreCase = true) && !lower.contains("friend's name")) {
                candidates.add(
                    ExtractedMemoryCandidate(
                        key = "preferred_name",
                        category = "preferred_name",
                        content = name,
                        isPreferredName = true
                    )
                )
            }
        }

        // 2. Explicit ongoing project save commands
        val projectRegex = Regex(
            "(?:remember(?:\\s+that)?\\s+my\\s+(?:ongoing\\s+)?project\\s+is|my\\s+ongoing\\s+project\\s+is|save\\s+project:)\\s*(.+)",
            RegexOption.IGNORE_CASE
        )
        projectRegex.find(trimmed)?.let { match ->
            val project = match.groupValues[1].trim().trimEnd('.', '!')
            if (project.isNotBlank()) {
                candidates.add(
                    ExtractedMemoryCandidate(
                        key = "ongoing_project",
                        category = "project",
                        content = "Ongoing project: $project"
                    )
                )
                return candidates
            }
        }

        // 3. Explicit language / communication preference commands
        val prefRegex = Regex(
            "(?:from now on(?:,|\\s+)?\\s*)?(?:always\\s+(?:reply|respond|talk|speak)\\s+in|prefer\\s+(?:short|detailed|concise)\\s+(?:replies|answers))\\s*(.*)",
            RegexOption.IGNORE_CASE
        )
        prefRegex.find(trimmed)?.let { match ->
            val matchedPhrase = match.value.trim().trimEnd('.', '!')
            if (matchedPhrase.isNotBlank()) {
                candidates.add(
                    ExtractedMemoryCandidate(
                        key = "comm_pref_" + matchedPhrase.hashCode(),
                        category = "preference",
                        content = matchedPhrase
                    )
                )
            }
        }

        // 4. Explicit "Remember that ..." commands
        val rememberRegex = Regex("(?:please\\s+)?remember(?:\\s+that)?\\s+(.+)", RegexOption.IGNORE_CASE)
        rememberRegex.find(trimmed)?.let { match ->
            val fact = match.groupValues[1].trim().trimEnd('.', '!')
            if (fact.isNotBlank() && candidates.none { it.content.contains(fact, ignoreCase = true) }) {
                candidates.add(
                    ExtractedMemoryCandidate(
                        key = "mem_" + System.currentTimeMillis(),
                        category = "fact",
                        content = fact
                    )
                )
            }
        }

        return candidates
    }
}

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class ChatViewModel(application: Application) : AndroidViewModel(application) {
    private val chatRepository: ChatRepository
    private val memoryRepository: MemoryRepository
    private val aiRepository = AiRepository(application)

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

    val attachments: StateFlow<List<AttachmentEntity>> = _userId
        .flatMapLatest { uid -> chatRepository.getAttachments(uid) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _preferredName = MutableStateFlow("")
    val preferredName: StateFlow<String> = _preferredName.asStateFlow()

    private val _pendingAttachment = MutableStateFlow<PendingAttachment?>(null)
    val pendingAttachment: StateFlow<PendingAttachment?> = _pendingAttachment.asStateFlow()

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
        _pendingAttachment.value = null
        viewModelScope.launch {
            val name = memoryRepository.getPreferredName(uid)
            _preferredName.value = name ?: ""
        }
    }

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun attachUri(uri: Uri) {
        val pending = AttachmentHelper.inspectUri(getApplication(), uri)
        _pendingAttachment.value = pending
    }

    fun clearPendingAttachment() {
        _pendingAttachment.value = null
    }

    fun deleteAttachment(attachmentId: String) {
        viewModelScope.launch {
            chatRepository.deleteAttachment(attachmentId)
        }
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

    fun updateMemory(memoryId: String, category: String, content: String) {
        viewModelScope.launch {
            memoryRepository.updateMemory(memoryId, category, content)
            val updated = memories.value.find { it.id == memoryId }
            if (updated?.category == "preferred_name") {
                _preferredName.value = content.trim()
            }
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
            _pendingAttachment.value = null
            _currentConversationId.value = null
            _messages.value = emptyList()
        }
    }

    private fun detectAndProcessMemoryCommand(userText: String, memoryEnabled: Boolean) {
        if (!memoryEnabled) return
        val candidates = SmartMemoryExtractor.extractExplicitMemories(userText)
        for (candidate in candidates) {
            if (candidate.isPreferredName) {
                setPreferredName(candidate.content)
            } else {
                saveMemory(candidate.key, candidate.category, candidate.content)
            }
        }
    }

    private fun extractCityForWeather(prompt: String): String {
        val inRegex = Regex("(?:weather|temperature|forecast|mausam)\\s+(?:in|of|for|at)\\s+([A-Za-z\\s]+)", RegexOption.IGNORE_CASE)
        val match = inRegex.find(prompt)
        if (match != null) {
            val city = match.groupValues[1].trim().trimEnd('?', '.', '!')
            if (city.isNotBlank()) return city
        }
        return "Islamabad"
    }

    private fun resolveSecondaryTranslationTarget(
        replyLanguageId: String,
        settings: AppSettings
    ): String {
        if (settings.secondaryTranslationLanguage.isNotBlank()) {
            return settings.secondaryTranslationLanguage
        }
        if (!settings.preferredLanguage.equals(SupportedLanguages.AUTO_OPTION, ignoreCase = true) &&
            !settings.preferredLanguage.equals(replyLanguageId, ignoreCase = true)
        ) {
            return settings.preferredLanguage
        }
        return if (replyLanguageId == "en") "Urdu" else "English"
    }

    fun sendMessage(
        content: String,
        memoryEnabled: Boolean = true,
        settings: AppSettings = AppSettings(memoryEnabled = memoryEnabled)
    ) {
        val attachmentToSend = _pendingAttachment.value
        val trimmedContent = content.trim()
        if (trimmedContent.isBlank() && attachmentToSend == null) return
        if (_chatUiState.value is ChatUiState.Loading || _chatUiState.value is ChatUiState.Streaming) return

        val effectiveMemoryEnabled = settings.memoryEnabled && memoryEnabled
        _pendingAttachment.value = null

        viewModelScope.launch {
            val effectivePrompt = trimmedContent.ifBlank {
                if (attachmentToSend?.isImage == true) {
                    "Analyze this image and describe what you see."
                } else {
                    "Review this attached file (${attachmentToSend?.fileName ?: "file"}) and help with it."
                }
            }

            var convId = _currentConversationId.value
            if (convId == null) {
                val titleSeed = trimmedContent.ifBlank { attachmentToSend?.fileName ?: "Attachment" }
                convId = startNewConversation(titleSeed)
            } else {
                val currentConv = conversations.value.find { it.id == convId }
                if (currentConv != null && currentConv.title == "New Alpha Session") {
                    val titleSeed = trimmedContent.ifBlank { attachmentToSend?.fileName ?: "Attachment" }
                    val newTitle = if (titleSeed.length > 30) titleSeed.take(28) + "..." else titleSeed
                    chatRepository.updateConversationTitle(convId, newTitle)
                }
            }

            val prepared = if (attachmentToSend != null) {
                AttachmentHelper.persistAndPrepareForAi(getApplication(), attachmentToSend, _userId.value)
            } else null

            if (prepared != null) {
                chatRepository.saveAttachment(
                    AttachmentEntity(
                        conversationId = convId,
                        userId = _userId.value,
                        fileName = prepared.fileName,
                        mimeType = prepared.mimeType,
                        localPath = prepared.localPath,
                        sizeBytes = prepared.sizeBytes,
                        isImage = prepared.isImage
                    )
                )
            }

            detectAndProcessMemoryCommand(effectivePrompt, effectiveMemoryEnabled)

            val historyContext = _messages.value.map { it.role to it.content }
            val userLangProfile = aiRepository.detectLanguageProfile(effectivePrompt)

            chatRepository.addMessage(
                conversationId = convId,
                role = "user",
                content = effectivePrompt,
                userId = _userId.value,
                attachmentName = prepared?.fileName ?: attachmentToSend?.fileName,
                attachmentMimeType = prepared?.mimeType ?: attachmentToSend?.mimeType,
                attachmentPath = prepared?.localPath,
                detectedLanguage = userLangProfile.displayName
            )
            _chatUiState.value = ChatUiState.Loading

            val intent = aiRepository.detectIntent(effectivePrompt, historyContext)
            val weatherContext = if (intent == com.example.data.repository.IntentType.WEATHER) {
                val city = extractCityForWeather(effectivePrompt)
                WeatherService.fetchWeather(city).getOrNull()
            } else null

            val activeMemoryStrings = if (effectiveMemoryEnabled) memories.value.map { it.content } else emptyList()
            val activePreferredName = if (effectiveMemoryEnabled) _preferredName.value.ifBlank { null } else null

            try {
                var assistantReply = ""
                aiRepository.generateStream(
                    prompt = effectivePrompt,
                    recentHistory = historyContext,
                    preferredName = activePreferredName,
                    activeMemories = activeMemoryStrings,
                    weatherContext = weatherContext,
                    attachmentBitmap = prepared?.bitmap,
                    attachmentBytes = prepared?.inlineBytes,
                    attachmentMimeType = prepared?.mimeType,
                    attachmentTextContent = prepared?.textSnippet,
                    attachmentName = prepared?.fileName,
                    autoDetectLanguage = settings.autoDetectLanguage,
                    preferredLanguage = settings.preferredLanguage
                ) { partial ->
                    assistantReply = partial
                    _chatUiState.value = ChatUiState.Streaming(partial)
                }

                if (assistantReply.isNotBlank()) {
                    val hasCreatorPhoto = assistantReply.contains("[CREATOR_PHOTO]") ||
                        intent == com.example.data.repository.IntentType.CREATOR_PHOTO
                    val replyLangProfile = aiRepository.detectLanguageProfile(assistantReply)

                    var translatedText: String? = null
                    var targetLanguageLabel: String? = null
                    if (settings.alwaysShowTranslation) {
                        val targetLang = resolveSecondaryTranslationTarget(replyLangProfile.languageId, settings)
                        val targetLangInfo = SupportedLanguages.findByNameOrCode(targetLang)
                        val sameLanguage = targetLangInfo != null && targetLangInfo.id == replyLangProfile.languageId
                        if (!sameLanguage) {
                            targetLanguageLabel = targetLang
                            translatedText = aiRepository.translateText(
                                text = assistantReply,
                                sourceLanguageName = replyLangProfile.displayName,
                                targetLanguageName = targetLang,
                                dataSaving = settings.dataSaving
                            ).getOrNull()
                        }
                    }

                    chatRepository.addMessage(
                        conversationId = convId,
                        role = "assistant",
                        content = assistantReply,
                        userId = _userId.value,
                        hasCreatorPhoto = hasCreatorPhoto,
                        detectedLanguage = replyLangProfile.displayName,
                        translatedContent = translatedText,
                        translationTargetLanguage = targetLanguageLabel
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

    fun regenerateLastResponse(
        memoryEnabled: Boolean = true,
        settings: AppSettings = AppSettings(memoryEnabled = memoryEnabled)
    ) {
        val lastUserMessage = _messages.value.findLast { it.role == "user" } ?: return
        if (_chatUiState.value is ChatUiState.Loading || _chatUiState.value is ChatUiState.Streaming) return

        val effectiveMemoryEnabled = settings.memoryEnabled && memoryEnabled

        viewModelScope.launch {
            val convId = _currentConversationId.value ?: return@launch
            val historyContext = _messages.value.dropLast(1).map { it.role to it.content }

            _chatUiState.value = ChatUiState.Loading

            val intent = aiRepository.detectIntent(lastUserMessage.content, historyContext)
            val weatherContext = if (intent == com.example.data.repository.IntentType.WEATHER) {
                val city = extractCityForWeather(lastUserMessage.content)
                WeatherService.fetchWeather(city).getOrNull()
            } else null

            val activeMemoryStrings = if (effectiveMemoryEnabled) memories.value.map { it.content } else emptyList()
            val activePreferredName = if (effectiveMemoryEnabled) _preferredName.value.ifBlank { null } else null

            try {
                var assistantReply = ""
                aiRepository.generateStream(
                    prompt = lastUserMessage.content,
                    recentHistory = historyContext,
                    preferredName = activePreferredName,
                    activeMemories = activeMemoryStrings,
                    weatherContext = weatherContext,
                    autoDetectLanguage = settings.autoDetectLanguage,
                    preferredLanguage = settings.preferredLanguage
                ) { partial ->
                    assistantReply = partial
                    _chatUiState.value = ChatUiState.Streaming(partial)
                }

                if (assistantReply.isNotBlank()) {
                    val hasCreatorPhoto = assistantReply.contains("[CREATOR_PHOTO]") ||
                        intent == com.example.data.repository.IntentType.CREATOR_PHOTO
                    val replyLangProfile = aiRepository.detectLanguageProfile(assistantReply)

                    var translatedText: String? = null
                    var targetLanguageLabel: String? = null
                    if (settings.alwaysShowTranslation) {
                        val targetLang = resolveSecondaryTranslationTarget(replyLangProfile.languageId, settings)
                        val targetLangInfo = SupportedLanguages.findByNameOrCode(targetLang)
                        val sameLanguage = targetLangInfo != null && targetLangInfo.id == replyLangProfile.languageId
                        if (!sameLanguage) {
                            targetLanguageLabel = targetLang
                            translatedText = aiRepository.translateText(
                                text = assistantReply,
                                sourceLanguageName = replyLangProfile.displayName,
                                targetLanguageName = targetLang,
                                dataSaving = settings.dataSaving
                            ).getOrNull()
                        }
                    }

                    chatRepository.addMessage(
                        conversationId = convId,
                        role = "assistant",
                        content = assistantReply,
                        userId = _userId.value,
                        hasCreatorPhoto = hasCreatorPhoto,
                        detectedLanguage = replyLangProfile.displayName,
                        translatedContent = translatedText,
                        translationTargetLanguage = targetLanguageLabel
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
