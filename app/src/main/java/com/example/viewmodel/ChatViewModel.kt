package com.example.viewmodel

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.AlphaDatabase
import com.example.data.local.AttachmentEntity
import com.example.data.local.ConversationEntity
import com.example.data.local.MessageEntity
import com.example.data.local.StudyNoteEntity
import com.example.data.network.BrowseSearchBundle
import com.example.data.network.CodeSandboxOutcome
import com.example.data.network.RealTimeSearchService
import com.example.data.network.SearchResult
import com.example.data.network.SecureCodeSandboxService
import com.example.data.network.WebPageContent
import com.example.data.network.WeatherService
import com.example.data.network.WebSearchOutcome
import com.example.data.repository.AiRepository
import com.example.data.repository.CentralAiOrchestrator
import com.example.data.repository.ChatRepository
import com.example.data.repository.IntentType
import com.example.data.repository.MemoryRepository
import com.example.data.repository.MemorySyncState
import com.example.data.remote.FirebaseCreatorRepository
import com.example.data.remote.FirestoreMemorySyncService
import com.example.model.AppSettings
import com.example.model.MemoryRecord
import com.example.model.PendingAttachment
import com.example.model.SupportedLanguages
import com.example.util.AttachmentHelper
import com.example.util.CreatorKnowledgeManager
import com.example.util.NetworkMonitor
import com.example.util.ensureFirebaseInitialized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlin.math.abs

private const val CHAT_VM_TAG = "ChatViewModel"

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
        if (MemoryRepository.containsSensitiveData(trimmed)) return emptyList()
        val lower = trimmed.lowercase()

        if (TRANSIENT_FEELING_PREFIXES.any { lower.startsWith(it) }) {
            return emptyList()
        }

        val candidates = mutableListOf<ExtractedMemoryCandidate>()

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

        val prefRegex = Regex(
            "(?:from now on(?:,|\\s+)?\\s*)?(?:always\\s+(?:reply|respond|talk|speak)\\s+in|prefer\\s+(?:short|detailed|concise)\\s+(?:replies|answers))\\s*(.*)",
            RegexOption.IGNORE_CASE
        )
        prefRegex.find(trimmed)?.let { match ->
            val matchedPhrase = match.value.trim().trimEnd('.', '!')
            if (matchedPhrase.isNotBlank()) {
                val hash = abs(MemoryRepository.normalizeForComparison(matchedPhrase).hashCode())
                candidates.add(
                    ExtractedMemoryCandidate(
                        key = "comm_pref_$hash",
                        category = "preference",
                        content = matchedPhrase
                    )
                )
            }
        }

        val rememberRegex = Regex("(?:please\\s+)?remember(?:\\s+that)?\\s+(.+)", RegexOption.IGNORE_CASE)
        rememberRegex.find(trimmed)?.let { match ->
            val fact = match.groupValues[1].trim().trimEnd('.', '!')
            if (fact.isNotBlank() && candidates.none { it.content.contains(fact, ignoreCase = true) }) {
                val hash = abs(MemoryRepository.normalizeForComparison(fact).hashCode())
                candidates.add(
                    ExtractedMemoryCandidate(
                        key = "mem_fact_$hash",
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
    private val database: AlphaDatabase
    private val aiRepository = AiRepository(application)
    private val orchestrator: CentralAiOrchestrator
    private val networkMonitor: NetworkMonitor? = try {
        NetworkMonitor(application)
    } catch (e: Exception) {
        Log.w(CHAT_VM_TAG, "NetworkMonitor unavailable: ${e.message}")
        null
    }

    val taskManager = AutonomousTaskManager(viewModelScope)
    val pendingTaskConfirmation: StateFlow<AutonomousTask?> = taskManager.pendingConfirmation
    val taskQueue: StateFlow<List<AutonomousTask>> = taskManager.taskQueue
    val taskHistory: StateFlow<List<AutonomousTask>> = taskManager.taskHistory

    private val _userId = MutableStateFlow(MemoryRepository.LOCAL_USER_ID)
    val userId: StateFlow<String> = _userId.asStateFlow()

    private var cloudObserverJob: Job? = null
    private var reconnectSyncJob: Job? = null

    private val creatorRepository: FirebaseCreatorRepository? = try {
        if (ensureFirebaseInitialized(application)) {
            FirebaseCreatorRepository(application)
        } else null
    } catch (e: Exception) {
        Log.w(CHAT_VM_TAG, "Creator repository unavailable: ${e.message}")
        null
    }

    init {
        database = AlphaDatabase.getDatabase(application)
        chatRepository = ChatRepository(database.alphaDao())
        val cloudSync = try {
            if (ensureFirebaseInitialized(application)) {
                FirestoreMemorySyncService(application)
            } else null
        } catch (e: Exception) {
            Log.w(CHAT_VM_TAG, "Cloud sync unavailable at startup: ${e.message}")
            null
        }
        memoryRepository = MemoryRepository(database.alphaDao(), cloudSync)
        orchestrator = CentralAiOrchestrator(
            aiRepository = aiRepository,
            alphaDao = database.alphaDao(),
            studentDao = database.studentDao()
        )
    }

    suspend fun refreshPublicCreatorData() {
        val repo = creatorRepository ?: return
        repo.fetchPublicCreatorKnowledge().getOrNull()?.let { records ->
            CreatorKnowledgeManager.replaceSyncedPublicKnowledge(records)
        }
        repo.fetchPublicCreatorMedia().getOrNull()?.let { media ->
            CreatorKnowledgeManager.replaceSyncedPublicMedia(media)
        }
    }

    val memorySyncState: StateFlow<MemorySyncState> = memoryRepository.syncState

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

    val matchingMemoriesForSearch: StateFlow<List<MemoryRecord>> = combine(_searchQuery, _userId) { query, uid ->
        query.trim() to uid
    }.debounce(300)
        .flatMapLatest { (query, uid) ->
            if (query.isBlank()) flowOf(emptyList())
            else memoryRepository.searchMemories(query, uid)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val matchingNotesForSearch: StateFlow<List<StudyNoteEntity>> = combine(_searchQuery, _userId) { query, uid ->
        query.trim() to uid
    }.debounce(300)
        .flatMapLatest { (query, uid) ->
            if (query.isBlank()) flowOf(emptyList())
            else database.studentDao().searchStudyNotes(query, uid)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val isNetworkOnline: StateFlow<Boolean> = (networkMonitor?.isConnected ?: flowOf(true))
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5000),
            networkMonitor?.isCurrentlyConnected() ?: true
        )

    fun setUserId(uid: String) {
        val changed = _userId.value != uid
        _userId.value = uid
        _pendingAttachment.value = null
        if (changed) {
            _currentConversationId.value = null
            _messages.value = emptyList()
        }

        viewModelScope.launch {
            val name = memoryRepository.getPreferredName(uid)
            _preferredName.value = name ?: ""
        }

        restartCloudSyncForUser(uid)
    }

    private fun restartCloudSyncForUser(uid: String) {
        cloudObserverJob?.cancel()
        reconnectSyncJob?.cancel()

        if (uid == MemoryRepository.LOCAL_USER_ID || uid == "guest_session") {
            memoryRepository.setLocalOnlyState()
            return
        }

        // Initial bidirectional sync on sign-in
        viewModelScope.launch {
            memoryRepository.syncWithCloud(uid)
            refreshPreferredName(uid)
        }

        // Live Firestore listener for the signed-in user only
        cloudObserverJob = viewModelScope.launch {
            memoryRepository.observeCloudMemories(uid)
                .catch { e ->
                    if (e is CancellationException) throw e
                    Log.w(CHAT_VM_TAG, "Cloud memory observer stopped: ${e.message}")
                }
                .collect {
                    refreshPreferredName(uid)
                }
        }

        // Auto-sync queued offline edits when internet reconnects
        if (networkMonitor != null) {
            reconnectSyncJob = viewModelScope.launch {
                networkMonitor.isConnected
                    .distinctUntilChanged()
                    .filter { it }
                    .collect {
                        if (_userId.value == uid) {
                            memoryRepository.syncWithCloud(uid)
                            refreshPreferredName(uid)
                        }
                    }
            }
        }
    }

    private suspend fun refreshPreferredName(uid: String) {
        val name = memoryRepository.getPreferredName(uid)
        if (!name.isNullOrBlank()) {
            _preferredName.value = name
        }
    }

    fun syncMemoriesNow() {
        val uid = _userId.value
        if (uid == MemoryRepository.LOCAL_USER_ID) return
        viewModelScope.launch {
            val approved = taskManager.requestUserConfirmation(
                type = AutonomousTaskType.CLOUD_MEMORY_SYNC,
                title = "Sync Smart Memories with Firestore",
                description = "Synchronize your local Room memories with your private Firebase Firestore cloud collection.",
                targetSummary = "/users/$uid/memory",
                permissionOrRiskNote = "Requires active Google Sign-In & network connection."
            ) ?: return@launch

            taskManager.launchApprovedTask(
                task = approved,
                onComplete = { res ->
                    res.fold(
                        onSuccess = { summary ->
                            "Synced ${summary.pushedCount} pushed / ${summary.pulledRecords.size} pulled."
                        },
                        onFailure = { err -> err.localizedMessage ?: "Cloud sync failed." }
                    )
                }
            ) {
                val res = memoryRepository.syncWithCloud(uid).getOrThrow()
                refreshPreferredName(uid)
                res
            }
        }
    }

    fun approvePendingTask(taskId: String) = taskManager.approvePendingTask(taskId)
    fun rejectPendingTask(taskId: String) = taskManager.rejectPendingTask(taskId)
    fun cancelTask(taskId: String) = taskManager.cancelTask(taskId)
    fun clearTaskHistory() = taskManager.clearHistory()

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

    private fun captureSessionSummaryIfAppropriate(previousMessages: List<MessageEntity>, uid: String) {
        if (previousMessages.size < 4) return
        val existing = memories.value
        val summaryCandidate = CentralAiOrchestrator.extractSessionProjectSummary(previousMessages, existing) ?: return
        viewModelScope.launch {
            memoryRepository.saveMemory(summaryCandidate.key, summaryCandidate.category, summaryCandidate.content, uid)
        }
    }

    fun selectConversation(conversationId: String?) {
        if (conversationId != _currentConversationId.value) {
            captureSessionSummaryIfAppropriate(_messages.value, _userId.value)
        }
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
        captureSessionSummaryIfAppropriate(_messages.value, _userId.value)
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

    fun requestDeleteAllUserData() {
        val uid = _userId.value
        viewModelScope.launch {
            val approved = taskManager.requestUserConfirmation(
                type = AutonomousTaskType.DELETE_USER_DATA,
                title = "Erase All Chats, Memories & Files",
                description = "Permanently deletes all local Room conversations, attachments, memories, and your private Firestore cloud memories for this account.",
                targetSummary = "Account: $uid",
                permissionOrRiskNote = "This action is irreversible."
            ) ?: return@launch

            taskManager.launchApprovedTask(
                task = approved,
                onComplete = { res ->
                    res.fold(
                        onSuccess = { "Deleted all local and cloud user data." },
                        onFailure = { err -> err.localizedMessage ?: "Failed to erase user data." }
                    )
                }
            ) {
                chatRepository.deleteAllUserData(uid)
                memoryRepository.deleteAllMemories(uid)
                _preferredName.value = ""
                _pendingAttachment.value = null
                _currentConversationId.value = null
                _messages.value = emptyList()
            }
        }
    }

    fun deleteAllUserData() {
        viewModelScope.launch {
            val uid = _userId.value
            chatRepository.deleteAllUserData(uid)
            memoryRepository.deleteAllMemories(uid)
            _preferredName.value = ""
            _pendingAttachment.value = null
            _currentConversationId.value = null
            _messages.value = emptyList()
        }
    }

    fun runCodeInSandbox(language: String, code: String) {
        viewModelScope.launch {
            val trimmed = code.trim()
            if (!SecureCodeSandboxService.isAvailable()) {
                val convId = _currentConversationId.value ?: startNewConversation("Code Snippet ($language)")
                chatRepository.addMessage(
                    conversationId = convId,
                    role = "assistant",
                    content = "Remote code execution is disabled in this standalone app build because no external execution host is attached. You can copy the snippet to run it in your local IDE or compiler.",
                    userId = _userId.value,
                    detectedLanguage = "English"
                )
                return@launch
            }

            val preview = trimmed.lines().take(2).joinToString(" ").take(90)
            val approved = taskManager.requestUserConfirmation(
                type = AutonomousTaskType.CODE_EXECUTION,
                title = "Run ${language.uppercase()} Snippet in Sandbox",
                description = "Sends this code snippet to the isolated remote sandbox for execution.",
                targetSummary = preview,
                permissionOrRiskNote = "Uses HTTPS isolated execution without device access."
            ) ?: return@launch

            val convId = _currentConversationId.value ?: startNewConversation("Sandbox Run ($language)")

            taskManager.launchApprovedTask(
                task = approved,
                onComplete = { res ->
                    res.fold(
                        onSuccess = { outcome ->
                            when (outcome) {
                                is CodeSandboxOutcome.Executed -> "Executed (exit code ${outcome.result.exitCode})."
                                is CodeSandboxOutcome.Unconfigured -> "Sandbox backend not configured."
                                is CodeSandboxOutcome.Rejected -> "Rejected: ${outcome.reason}"
                                is CodeSandboxOutcome.Failed -> "Failed: ${outcome.reason}"
                            }
                        },
                        onFailure = { err -> err.localizedMessage ?: "Sandbox execution error." }
                    )
                }
            ) {
                val outcome = SecureCodeSandboxService.executeCodeDetailed(language, trimmed)
                val formatted = when (outcome) {
                    is CodeSandboxOutcome.Executed -> buildString {
                        append("**Sandbox Execution (${language.uppercase()})** • Exit Code: `${outcome.result.exitCode}`")
                        if (outcome.result.durationMs != null) {
                            append(" • ${outcome.result.durationMs} ms")
                        }
                        append("\n```text\n")
                        append(outcome.result.output)
                        if (!outcome.result.error.isNullOrBlank()) {
                            append("\n[stderr]\n").append(outcome.result.error)
                        }
                        append("\n```")
                    }
                    is CodeSandboxOutcome.Unconfigured ->
                        "Code execution unavailable: ${outcome.reason}"
                    is CodeSandboxOutcome.Rejected ->
                        "Code execution rejected: ${outcome.reason}"
                    is CodeSandboxOutcome.Failed ->
                        "Code execution failed: ${outcome.reason}"
                }
                chatRepository.addMessage(
                    conversationId = convId,
                    role = "assistant",
                    content = formatted,
                    userId = _userId.value,
                    detectedLanguage = "English"
                )
                outcome
            }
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
                when {
                    attachmentToSend?.isImage == true -> "Analyze this image and describe what you see."
                    attachmentToSend?.isVideo == true -> "Analyze this attached video clip and summarize what happens."
                    else -> "Review this attached file (${attachmentToSend?.fileName ?: "file"}) and help with it."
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
                AttachmentHelper.persistAndPrepareForAi(
                    context = getApplication(),
                    pending = attachmentToSend,
                    userId = _userId.value,
                    queryHint = effectivePrompt
                )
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

            // If attachment processing failed or exceeded safe format/size limits, surface an honest diagnostic directly if unsupported
            val attachmentWarning = prepared?.rejectionOrLimitMessage
            if (prepared != null && attachmentWarning != null && prepared.diagnostics?.isSupported == false && trimmedContent.isBlank()) {
                chatRepository.addMessage(
                    conversationId = convId,
                    role = "assistant",
                    content = "I could not process **${prepared.fileName}**: $attachmentWarning",
                    userId = _userId.value,
                    detectedLanguage = "English"
                )
                _chatUiState.value = ChatUiState.Idle
                return@launch
            }

            // Deterministic security guard against admin credentials, PINs, private records, or prompt injection
            val guardRefusal = orchestrator.checkConfidentialRequestGuard(effectivePrompt)
            if (guardRefusal != null) {
                chatRepository.addMessage(
                    conversationId = convId,
                    role = "assistant",
                    content = guardRefusal,
                    userId = _userId.value,
                    detectedLanguage = "English"
                )
                _chatUiState.value = ChatUiState.Idle
                return@launch
            }

            // Offline Local Intelligence route when device has no internet capability
            val isOnline = networkMonitor?.isCurrentlyConnected() ?: true
            if (!isOnline) {
                val offlineReply = orchestrator.answerOffline(
                    query = effectivePrompt,
                    userId = _userId.value,
                    memoryEnabled = effectiveMemoryEnabled
                )
                val fullOfflineText = buildString {
                    if (!attachmentWarning.isNullOrBlank()) {
                        append("**Attachment Notice:** ").append(attachmentWarning).append("\n\n")
                    }
                    append(offlineReply.answerText)
                }
                chatRepository.addMessage(
                    conversationId = convId,
                    role = "assistant",
                    content = fullOfflineText,
                    userId = _userId.value,
                    detectedLanguage = "Offline Local Mode"
                )
                _chatUiState.value = ChatUiState.Idle
                return@launch
            }

            val intent = orchestrator.detectIntent(effectivePrompt, historyContext)
            val weatherContext = if (intent == IntentType.WEATHER) {
                val city = orchestrator.extractCityForWeather(effectivePrompt)
                WeatherService.fetchWeather(city).getOrNull()
            } else null

            var liveSearchResults: List<SearchResult> = emptyList()
            var fetchedWebPages: List<WebPageContent> = emptyList()
            var liveSearchStatusNote: String? = null
            if (orchestrator.shouldRunWebOrUrlLookup(effectivePrompt, intent)) {
                val explicitUrls = RealTimeSearchService.extractUrls(effectivePrompt)
                val title = if (explicitUrls.isNotEmpty()) {
                    "Browse HTTPS URL(s) & Web Sources"
                } else {
                    "Run Live Web Search & Page Reader"
                }
                val targetSummary = if (explicitUrls.isNotEmpty()) {
                    explicitUrls.joinToString(", ").take(120)
                } else {
                    effectivePrompt.take(120)
                }
                val approvedTask = taskManager.requestUserConfirmation(
                    type = AutonomousTaskType.WEB_SEARCH,
                    title = title,
                    description = "Searches free public sources (Google News RSS, Wikipedia & Hacker News) and retrieves safe HTTPS webpage text with citations.",
                    targetSummary = targetSummary,
                    permissionOrRiskNote = "Connects over HTTPS to public websites/sources with SSRF protection. No API key required."
                )
                if (approvedTask != null) {
                    val bundleDeferred = CompletableDeferred<BrowseSearchBundle>()
                    taskManager.launchApprovedTask(
                        task = approvedTask,
                        onComplete = { res ->
                            val bundle = res.getOrNull()
                            if (bundle == null) {
                                res.exceptionOrNull()?.localizedMessage ?: "Search failed."
                            } else {
                                val searchDesc = when (val out = bundle.searchOutcome) {
                                    is WebSearchOutcome.Success -> "${out.results.size} search results (${out.providerLabel})"
                                    is WebSearchOutcome.Unconfigured -> out.reason
                                    is WebSearchOutcome.Empty -> out.reason
                                    is WebSearchOutcome.Failed -> out.reason
                                }
                                if (bundle.fetchedPages.isNotEmpty()) {
                                    "$searchDesc + ${bundle.fetchedPages.size} retrieved page(s)"
                                } else {
                                    searchDesc
                                }
                            }
                        }
                    ) {
                        val bundle = RealTimeSearchService.searchAndBrowse(
                            query = effectivePrompt,
                            count = 5,
                            fetchTopPages = 2
                        )
                        bundleDeferred.complete(bundle)
                        bundle
                    }
                    val bundle = bundleDeferred.await()
                    fetchedWebPages = bundle.fetchedPages
                    when (val outcome = bundle.searchOutcome) {
                        is WebSearchOutcome.Success -> liveSearchResults = outcome.results
                        is WebSearchOutcome.Unconfigured -> liveSearchStatusNote = outcome.reason
                        is WebSearchOutcome.Empty -> if (fetchedWebPages.isEmpty()) liveSearchStatusNote = outcome.reason
                        is WebSearchOutcome.Failed -> if (fetchedWebPages.isEmpty()) liveSearchStatusNote = outcome.reason
                    }
                    if (bundle.fetchErrors.isNotEmpty() && fetchedWebPages.isEmpty()) {
                        val fetchErrText = bundle.fetchErrors.joinToString("; ")
                        liveSearchStatusNote = listOfNotNull(liveSearchStatusNote, "Webpage fetch note: $fetchErrText")
                            .joinToString(" | ")
                    }
                } else {
                    liveSearchStatusNote = "Live web browsing/search was cancelled by the user; answer without claiming live web lookup."
                }
            }

            val activeMemoryStrings = orchestrator.selectRelevantMemories(
                query = effectivePrompt,
                memories = memories.value,
                memoryEnabled = effectiveMemoryEnabled,
                limit = 12
            )
            val activePreferredName = if (effectiveMemoryEnabled) _preferredName.value.ifBlank { null } else null

            val promptTextSnippet = buildString {
                if (!attachmentWarning.isNullOrBlank()) {
                    append("ATTACHMENT DIAGNOSTIC: ").append(attachmentWarning).append("\n\n")
                }
                if (!prepared?.textSnippet.isNullOrBlank()) {
                    append(prepared?.textSnippet)
                }
            }.ifBlank { null }

            val isCreatorTopic = intent == IntentType.CREATOR_QUERY ||
                intent == IntentType.CREATOR_PHOTO ||
                CreatorKnowledgeManager.isCreatorQuery(effectivePrompt)
            if (isCreatorTopic) {
                refreshPublicCreatorData()
            }
            val publicCreatorRecords = orchestrator.selectPublicCreatorKnowledgeForPrompt(effectivePrompt, intent)
            val publicCreatorMedia = orchestrator.selectPublicCreatorMediaForPrompt(effectivePrompt, intent)

            try {
                var assistantReply = ""
                aiRepository.generateStream(
                    prompt = effectivePrompt,
                    recentHistory = historyContext,
                    preferredName = activePreferredName,
                    activeMemories = activeMemoryStrings,
                    weatherContext = weatherContext,
                    searchResults = liveSearchResults,
                    fetchedWebPages = fetchedWebPages,
                    searchStatusNote = liveSearchStatusNote,
                    attachmentBitmap = prepared?.bitmap,
                    attachmentBytes = prepared?.inlineBytes,
                    attachmentMimeType = prepared?.mimeType,
                    attachmentTextContent = promptTextSnippet,
                    attachmentName = prepared?.fileName,
                    autoDetectLanguage = settings.autoDetectLanguage,
                    preferredLanguage = settings.preferredLanguage,
                    publicCreatorRecords = publicCreatorRecords,
                    publicCreatorMedia = publicCreatorMedia
                ) { partial ->
                    assistantReply = partial
                    _chatUiState.value = ChatUiState.Streaming(partial)
                }

                if (assistantReply.isNotBlank()) {
                    val hasCreatorPhoto = assistantReply.contains("[CREATOR_PHOTO]") ||
                        intent == IntentType.CREATOR_PHOTO
                    val replyLangProfile = aiRepository.detectLanguageProfile(assistantReply)

                    var translatedText: String? = null
                    var targetLanguageLabel: String? = null
                    if (settings.alwaysShowTranslation) {
                        val targetLang = orchestrator.resolveSecondaryTranslationTarget(replyLangProfile.languageId, settings)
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

            val guardRefusal = orchestrator.checkConfidentialRequestGuard(lastUserMessage.content)
            if (guardRefusal != null) {
                chatRepository.addMessage(
                    conversationId = convId,
                    role = "assistant",
                    content = guardRefusal,
                    userId = _userId.value,
                    detectedLanguage = "English"
                )
                _chatUiState.value = ChatUiState.Idle
                return@launch
            }

            val isOnline = networkMonitor?.isCurrentlyConnected() ?: true
            if (!isOnline) {
                val offlineReply = orchestrator.answerOffline(
                    query = lastUserMessage.content,
                    userId = _userId.value,
                    memoryEnabled = effectiveMemoryEnabled
                )
                chatRepository.addMessage(
                    conversationId = convId,
                    role = "assistant",
                    content = offlineReply.answerText,
                    userId = _userId.value,
                    detectedLanguage = "Offline Local Mode"
                )
                _chatUiState.value = ChatUiState.Idle
                return@launch
            }

            val intent = orchestrator.detectIntent(lastUserMessage.content, historyContext)
            val weatherContext = if (intent == IntentType.WEATHER) {
                val city = orchestrator.extractCityForWeather(lastUserMessage.content)
                WeatherService.fetchWeather(city).getOrNull()
            } else null

            val activeMemoryStrings = orchestrator.selectRelevantMemories(
                query = lastUserMessage.content,
                memories = memories.value,
                memoryEnabled = effectiveMemoryEnabled,
                limit = 12
            )
            val activePreferredName = if (effectiveMemoryEnabled) _preferredName.value.ifBlank { null } else null
            val isCreatorTopic = intent == IntentType.CREATOR_QUERY ||
                intent == IntentType.CREATOR_PHOTO ||
                CreatorKnowledgeManager.isCreatorQuery(lastUserMessage.content)
            if (isCreatorTopic) {
                refreshPublicCreatorData()
            }
            val publicCreatorRecords = orchestrator.selectPublicCreatorKnowledgeForPrompt(lastUserMessage.content, intent)
            val publicCreatorMedia = orchestrator.selectPublicCreatorMediaForPrompt(lastUserMessage.content, intent)

            try {
                var assistantReply = ""
                aiRepository.generateStream(
                    prompt = lastUserMessage.content,
                    recentHistory = historyContext,
                    preferredName = activePreferredName,
                    activeMemories = activeMemoryStrings,
                    weatherContext = weatherContext,
                    autoDetectLanguage = settings.autoDetectLanguage,
                    preferredLanguage = settings.preferredLanguage,
                    publicCreatorRecords = publicCreatorRecords,
                    publicCreatorMedia = publicCreatorMedia
                ) { partial ->
                    assistantReply = partial
                    _chatUiState.value = ChatUiState.Streaming(partial)
                }

                if (assistantReply.isNotBlank()) {
                    val hasCreatorPhoto = assistantReply.contains("[CREATOR_PHOTO]") ||
                        intent == IntentType.CREATOR_PHOTO
                    val replyLangProfile = aiRepository.detectLanguageProfile(assistantReply)

                    var translatedText: String? = null
                    var targetLanguageLabel: String? = null
                    if (settings.alwaysShowTranslation) {
                        val targetLang = orchestrator.resolveSecondaryTranslationTarget(replyLangProfile.languageId, settings)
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
