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
import com.example.data.local.WorkspaceFileEntity
import com.example.data.network.BrowseSearchBundle
import com.example.data.network.CodeSandboxOutcome
import com.example.data.network.RealPhotoSearchOutcome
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
import com.example.data.network.CurrencyAndUnitConverterService
import com.example.data.network.OnlineTranslationOutcome
import com.example.data.network.OnlineTranslatorService
import com.example.data.network.QuotesJokesFactsService
import com.example.data.remote.CloudBackupService
import com.example.data.remote.CloudBackupState
import com.example.data.remote.FirebaseCreatorRepository
import com.example.data.remote.FirestoreCloudBackupAdapter
import com.example.data.remote.FirestoreMemorySyncService
import com.example.data.remote.SharedPrefsBackupCursorStore
import com.example.model.AppSettings
import com.example.model.AssistantRichPayload
import com.example.model.EmailDraftPayload
import com.example.model.HtmlPreviewPayload
import com.example.model.MemoryRecord
import com.example.model.PendingAttachment
import com.example.model.SupportedLanguages
import com.example.util.AttachmentHelper
import com.example.util.AutomationActionKind
import com.example.util.CodingTaskKind
import com.example.util.CreatorKnowledgeManager
import com.example.util.CreativeStudioOutcome
import com.example.util.CreativeStudioService
import com.example.util.IntentLaunchOutcome
import com.example.util.NetworkMonitor
import com.example.util.ProjectWorkspaceManager
import com.example.util.SmartTaskAutomationService
import com.example.util.UniversalCodingEngine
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
    private val cloudBackupService: CloudBackupService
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
        val backupAdapter = try {
            if (ensureFirebaseInitialized(application)) {
                FirestoreCloudBackupAdapter(application)
            } else null
        } catch (e: Exception) {
            Log.w(CHAT_VM_TAG, "Cloud backup adapter unavailable at startup: ${e.message}")
            null
        }
        cloudBackupService = CloudBackupService(
            alphaDao = database.alphaDao(),
            studentDao = database.studentDao(),
            remote = backupAdapter,
            cursorStore = SharedPrefsBackupCursorStore(application)
        )
        orchestrator = CentralAiOrchestrator(
            aiRepository = aiRepository,
            alphaDao = database.alphaDao(),
            studentDao = database.studentDao()
        )
        RealTimeSearchService.initPersistentCache(application)
        WeatherService.initPersistentCache(application)
        CurrencyAndUnitConverterService.initPersistentCache(application)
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
    val cloudBackupState: StateFlow<CloudBackupState> = cloudBackupService.state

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

    val workspaceFiles: StateFlow<List<WorkspaceFileEntity>> = _userId
        .flatMapLatest { uid -> chatRepository.getWorkspaceFiles(uid) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _statusBannerEvent = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val statusBannerEvent: SharedFlow<String> = _statusBannerEvent.asSharedFlow()

    private val _openVoiceConversationEvent = MutableSharedFlow<String?>(extraBufferCapacity = 2)
    val openVoiceConversationEvent: SharedFlow<String?> = _openVoiceConversationEvent.asSharedFlow()

    private val _openQrScannerEvent = MutableSharedFlow<Unit>(extraBufferCapacity = 2)
    val openQrScannerEvent: SharedFlow<Unit> = _openQrScannerEvent.asSharedFlow()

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
            cloudBackupService.setLocalOnly()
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

    fun backupNotesAndChatsNow() {
        val uid = _userId.value
        if (uid == MemoryRepository.LOCAL_USER_ID || uid == "guest_session") {
            cloudBackupService.setLocalOnly()
            _statusBannerEvent.tryEmit("Sign in with Google to enable cloud notes & chat backup.")
            return
        }
        val online = networkMonitor?.isCurrentlyConnected() ?: true
        viewModelScope.launch {
            val result = cloudBackupService.syncBackup(userId = uid, isOnline = online)
            result.fold(
                onSuccess = { summary ->
                    val deferredNote = if (summary.deferredConversations > 0 || summary.deferredMessages > 0) {
                        " (${summary.deferredConversations} chat(s), ${summary.deferredMessages} msg(s) deferred to next sync)"
                    } else ""
                    val warnNote = summary.warnings.firstOrNull()?.let { " Warning: $it" }.orEmpty()
                    _statusBannerEvent.tryEmit(
                        "Backup done: ${summary.notesPushed} note(s) up, ${summary.notesPulled} pulled, ${summary.notesDeletedSynced} deleted, ${summary.conversationsPulled} chat(s) & ${summary.messagesPulled} msg(s) restored, ${summary.messagesPushed} msg(s) up$deferredNote.$warnNote"
                    )
                },
                onFailure = { err ->
                    _statusBannerEvent.tryEmit(err.localizedMessage ?: "Cloud backup failed.")
                }
            )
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

    fun deleteWorkspaceFile(fileId: String) {
        viewModelScope.launch {
            chatRepository.deleteWorkspaceFile(fileId, _userId.value)
        }
    }

    fun checkCodeSyntax(language: String, code: String) {
        viewModelScope.launch {
            val report = UniversalCodingEngine.checkSyntax(language, code)
            val convId = _currentConversationId.value ?: startNewConversation("Syntax Check (${report.language.displayName})")
            val messageBody = buildString {
                append("**Static Syntax & Structure Check (${report.language.displayName})**\n")
                append(report.summary).append("\n")
                if (report.issues.isNotEmpty()) {
                    append("\n")
                    report.issues.take(12).forEach { issue ->
                        append("- **[${issue.severity}] Line ${issue.line}:** ${issue.message}\n")
                    }
                }
                if (!report.remoteExecutionAvailable) {
                    append("\n_Execution Note:_ ").append(report.language.executionModelNote)
                    append(" Runtime execution is currently disabled until an external sandbox host is attached.")
                }
            }
            chatRepository.addMessage(
                conversationId = convId,
                role = "assistant",
                content = messageBody,
                userId = _userId.value,
                detectedLanguage = "English",
                personalityLabel = com.example.model.SmartPersonality.CODING_EXPERT.displayName
            )
        }
    }

    fun saveCodeSnippetToWorkspace(language: String, code: String) {
        viewModelScope.launch {
            val spec = UniversalCodingEngine.findLanguage(language)
            val ext = spec?.primaryExtension ?: language.lowercase().ifBlank { "txt" }
            val fileName = "snippet_${System.currentTimeMillis().toString().takeLast(5)}.$ext"
            val saved = ProjectWorkspaceManager.createOrUpdateWorkspaceFile(
                context = getApplication(),
                chatRepository = chatRepository,
                userId = _userId.value,
                projectName = "Saved_Snippets",
                relativePath = fileName,
                language = spec?.displayName ?: language,
                category = "Code",
                content = code
            )
            _statusBannerEvent.tryEmit("Saved ${saved.fileName} to Workspace (${saved.category})")
        }
    }

    fun launchDraftedEmail(draft: EmailDraftPayload) {
        val outcome = SmartTaskAutomationService.launchEmailClient(getApplication(), draft)
        when (outcome) {
            is IntentLaunchOutcome.Launched -> _statusBannerEvent.tryEmit(outcome.note)
            is IntentLaunchOutcome.Unavailable -> _statusBannerEvent.tryEmit(outcome.reason)
        }
    }

    fun shareLocalArtifact(localPath: String, mimeType: String) {
        val outcome = SmartTaskAutomationService.shareWorkspaceFile(getApplication(), localPath, mimeType)
        when (outcome) {
            is IntentLaunchOutcome.Launched -> _statusBannerEvent.tryEmit(outcome.note)
            is IntentLaunchOutcome.Unavailable -> _statusBannerEvent.tryEmit(outcome.reason)
        }
    }

    fun requestFileOrganizationAutomation() {
        viewModelScope.launch {
            val approved = taskManager.requestUserConfirmation(
                type = AutonomousTaskType.FILE_ORGANIZATION,
                title = "Organize Files & Workspace",
                description = "Scans your saved attachments and workspace documents, categorizing them into Images, Code, Documents, Media, and Archives folders.",
                targetSummary = "${attachments.value.size} attachment(s), ${workspaceFiles.value.size} workspace file(s)",
                permissionOrRiskNote = "Works safely inside your private app workspace folder without deleting original chats."
            ) ?: return@launch

            taskManager.launchApprovedTask(
                task = approved,
                onComplete = { res ->
                    res.fold(
                        onSuccess = { r -> "Organized ${r.organizedCount} file(s) across ${r.breakdownByCategory.size} categories." },
                        onFailure = { e -> e.localizedMessage ?: "File organization failed." }
                    )
                }
            ) {
                val report = SmartTaskAutomationService.organizeUserFiles(
                    context = getApplication(),
                    chatRepository = chatRepository,
                    userId = _userId.value,
                    attachments = attachments.value,
                    existingWorkspaceFiles = workspaceFiles.value
                )
                _statusBannerEvent.tryEmit("Organized ${report.organizedCount} file(s) into workspace categories.")
                report
            }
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

    fun recordAdminHealthReply(userPrompt: String, assistantReply: String) {
        viewModelScope.launch {
            val convId = _currentConversationId.value ?: startNewConversation("System Health Check")
            chatRepository.addMessage(
                conversationId = convId,
                role = "user",
                content = userPrompt,
                userId = _userId.value,
                detectedLanguage = "English"
            )
            chatRepository.addMessage(
                conversationId = convId,
                role = "assistant",
                content = assistantReply,
                userId = _userId.value,
                detectedLanguage = "English"
            )
            _chatUiState.value = ChatUiState.Idle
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

            // Feature 8 — QR & Barcode Scanner intent (works offline & online via on-device ML Kit)
            if (com.example.util.QrLinkSafetyHelper.isQrScannerPrompt(effectivePrompt)) {
                chatRepository.addMessage(
                    conversationId = convId,
                    role = "assistant",
                    content = "Opening the **QR & Barcode Scanner** (free on-device Google ML Kit). External links will always ask for your confirmation before opening.",
                    userId = _userId.value,
                    detectedLanguage = "English"
                )
                _openQrScannerEvent.tryEmit(Unit)
                _chatUiState.value = ChatUiState.Idle
                return@launch
            }

            // Feature 5 — Currency & Unit Converter (units work 100% offline; currency uses live API with cached fallback)
            val parsedConversion = CurrencyAndUnitConverterService.parseConversionQuery(effectivePrompt)
            if (parsedConversion != null) {
                val reply = when (parsedConversion) {
                    is CurrencyAndUnitConverterService.ParsedConversionQuery.Unit -> {
                        val unitRes = CurrencyAndUnitConverterService.convertUnit(
                            parsedConversion.amount,
                            parsedConversion.from,
                            parsedConversion.to
                        )
                        CurrencyAndUnitConverterService.formatUnitReply(unitRes)
                    }
                    is CurrencyAndUnitConverterService.ParsedConversionQuery.Currency -> {
                        val currRes = CurrencyAndUnitConverterService.convertCurrency(
                            parsedConversion.amount,
                            parsedConversion.from,
                            parsedConversion.to
                        )
                        CurrencyAndUnitConverterService.formatCurrencyReply(currRes)
                    }
                }
                chatRepository.addMessage(
                    conversationId = convId,
                    role = "assistant",
                    content = reply,
                    userId = _userId.value,
                    detectedLanguage = "English"
                )
                _chatUiState.value = ChatUiState.Idle
                return@launch
            }

            // Feature 6 — Quotes, Jokes & Tech Facts (Live free APIs with clearly labeled Urdu, Pashto & English curated fallback)
            val funKind = QuotesJokesFactsService.detectKind(effectivePrompt)
            if (funKind != null) {
                val detectedLang = QuotesJokesFactsService.detectRequestedLanguage(effectivePrompt)
                val item = QuotesJokesFactsService.fetch(
                    kind = funKind,
                    preferUrdu = detectedLang == com.example.data.network.FunContentLanguage.URDU,
                    language = detectedLang
                )
                chatRepository.addMessage(
                    conversationId = convId,
                    role = "assistant",
                    content = QuotesJokesFactsService.formatReply(item),
                    userId = _userId.value,
                    detectedLanguage = item.language
                )
                _chatUiState.value = ChatUiState.Idle
                return@launch
            }

            // Offline Local Intelligence route when device has no internet capability
            val isOnline = networkMonitor?.isCurrentlyConnected() ?: true
            if (!isOnline) {
                val offlineIntent = orchestrator.detectIntent(effectivePrompt, historyContext)
                if (offlineIntent == IntentType.WEATHER) {
                    val city = orchestrator.extractCityForWeather(effectivePrompt)
                    val cachedWeather = WeatherService.getCachedWeather(city)
                    if (cachedWeather != null) {
                        val ageMin = ((System.currentTimeMillis() - cachedWeather.fetchedAtMillis) / 60_000L).coerceAtLeast(0L)
                        val humidityPart = cachedWeather.humidityPercent?.let { "\n- **Humidity:** $it%" }.orEmpty()
                        val feelsPart = cachedWeather.apparentTempC?.let { "\n- **Feels Like:** ${"%.1f".format(it)}°C" }.orEmpty()
                        val text = buildString {
                            if (!attachmentWarning.isNullOrBlank()) {
                                append("**Attachment Notice:** ").append(attachmentWarning).append("\n\n")
                            }
                            append("### Cached Weather — ${cachedWeather.cityName}")
                            if (!cachedWeather.country.isNullOrBlank()) append(", ${cachedWeather.country}")
                            append("\n- **Condition:** ${cachedWeather.conditionDescription}")
                            append("\n- **Temperature:** ${"%.1f".format(cachedWeather.temperatureC)}°C")
                            append(feelsPart)
                            append(humidityPart)
                            append("\n- **Wind:** ${"%.1f".format(cachedWeather.windSpeed)} km/h")
                            append("\n- _Offline CACHED result (saved ~${ageMin} min ago, within 15-minute freshness window)._")
                        }
                        chatRepository.addMessage(
                            conversationId = convId,
                            role = "assistant",
                            content = text,
                            userId = _userId.value,
                            detectedLanguage = "Offline Cached Mode"
                        )
                        _chatUiState.value = ChatUiState.Idle
                        return@launch
                    }
                } else if (orchestrator.shouldRunWebOrUrlLookup(effectivePrompt, offlineIntent)) {
                    val cachedSearch = RealTimeSearchService.getCachedSearch(effectivePrompt, count = 5)
                    if (cachedSearch != null && cachedSearch.results.isNotEmpty()) {
                        val ageMin = cachedSearch.cachedAtMillis?.let {
                            ((System.currentTimeMillis() - it) / 60_000L).coerceAtLeast(0L)
                        } ?: 0L
                        val text = buildString {
                            if (!attachmentWarning.isNullOrBlank()) {
                                append("**Attachment Notice:** ").append(attachmentWarning).append("\n\n")
                            }
                            append("### Cached Web Search Results\n")
                            append("_Offline CACHED results (${cachedSearch.providerLabel}, saved ~${ageMin} min ago)._\n")
                            cachedSearch.localeNote?.takeIf { it.isNotBlank() }?.let {
                                append("_Note: ${it}_\n")
                            }
                            append("\n")
                            cachedSearch.results.forEachIndexed { idx, res ->
                                append("${idx + 1}. **${res.title}**\n")
                                if (res.snippet.isNotBlank()) append("   ${res.snippet}\n")
                                if (!res.publishedDate.isNullOrBlank()) append("   _Date:_ ${res.publishedDate}\n")
                                append("   ${res.link}\n\n")
                            }
                        }
                        chatRepository.addMessage(
                            conversationId = convId,
                            role = "assistant",
                            content = text,
                            userId = _userId.value,
                            detectedLanguage = "Offline Cached Mode"
                        )
                        _chatUiState.value = ChatUiState.Idle
                        return@launch
                    }
                }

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

            val latestImagePathInHistory = _messages.value.lastOrNull {
                !it.generatedImagePath.isNullOrBlank() ||
                    (it.attachmentMimeType?.startsWith("image/") == true && !it.attachmentPath.isNullOrBlank())
            }?.let { msg -> msg.generatedImagePath ?: msg.attachmentPath }

            val hasSourceImageForCreative = (prepared?.isImage == true && prepared.bitmap != null) ||
                !latestImagePathInHistory.isNullOrBlank()

            val plan = orchestrator.planRequest(
                prompt = effectivePrompt,
                recentHistory = historyContext,
                settings = settings,
                hasSourceImageInTurnOrHistory = hasSourceImageForCreative
            )
            val intent = plan.intent

            // SYSTEM 4 — Creative Studio AI Image Generation & Conversational Editing
            if (plan.creativeMode != null) {
                val mode = plan.creativeMode
                val isEdit = prepared?.bitmap != null || (
                    mode in setOf(
                        com.example.util.CreativeStudioMode.PHOTO_EDIT,
                        com.example.util.CreativeStudioMode.BACKGROUND_REPLACEMENT,
                        com.example.util.CreativeStudioMode.PHOTO_RESTORATION
                    ) && !latestImagePathInHistory.isNullOrBlank()
                    )
                val sourceBitmap = prepared?.bitmap
                    ?: if (isEdit) CreativeStudioService.decodeBitmapFromPath(latestImagePathInHistory) else null

                val approvedCreative = taskManager.requestUserConfirmation(
                    type = AutonomousTaskType.IMAGE_GENERATION,
                    title = "Run Creative Studio (${mode.label})",
                    description = if (sourceBitmap != null) {
                        "Sends the attached/previous image and your edit instructions to Gemini Image Generation."
                    } else {
                        "Generates an original AI visual via Firebase AI Logic (`gemini-nano-banana-2.1`)."
                    },
                    targetSummary = effectivePrompt.take(120),
                    permissionOrRiskNote = "Uses Firebase AI Logic cloud image model (requires network and active Firebase Blaze quota)."
                )
                if (approvedCreative == null) {
                    chatRepository.addMessage(
                        conversationId = convId,
                        role = "assistant",
                        content = "Creative Studio request was cancelled.",
                        userId = _userId.value,
                        detectedLanguage = "English",
                        personalityLabel = plan.activePersonality.displayName
                    )
                    _chatUiState.value = ChatUiState.Idle
                    return@launch
                }

                val outcomeDeferred = CompletableDeferred<CreativeStudioOutcome>()
                taskManager.launchApprovedTask(
                    task = approvedCreative,
                    onComplete = { res ->
                        when (val out = res.getOrNull()) {
                            is CreativeStudioOutcome.Success -> "Generated ${out.fileName} (${out.mode.label})"
                            is CreativeStudioOutcome.Failed -> out.reason
                            null -> res.exceptionOrNull()?.localizedMessage ?: "Creative Studio failed."
                        }
                    }
                ) {
                    val outcome = CreativeStudioService.generateOrEditImage(
                        context = getApplication(),
                        userId = _userId.value,
                        userPrompt = effectivePrompt,
                        mode = mode,
                        sourceBitmap = sourceBitmap
                    )
                    outcomeDeferred.complete(outcome)
                    outcome
                }

                when (val outcome = outcomeDeferred.await()) {
                    is CreativeStudioOutcome.Success -> {
                        chatRepository.saveAttachment(
                            AttachmentEntity(
                                conversationId = convId,
                                userId = _userId.value,
                                fileName = outcome.fileName,
                                mimeType = "image/png",
                                localPath = outcome.localFilePath,
                                sizeBytes = outcome.sizeBytes,
                                isImage = true
                            )
                        )
                        val richPayload = AssistantRichPayload(
                            activePersonalityBadge = plan.activePersonality.badgeLabel,
                            editFollowUpPromptHint = "Want adjustments? Reply with an edit like \"Make the background gold\" or \"Enhance lighting\"."
                        )
                        chatRepository.addMessage(
                            conversationId = convId,
                            role = "assistant",
                            content = outcome.caption,
                            userId = _userId.value,
                            detectedLanguage = "English",
                            personalityLabel = plan.activePersonality.displayName,
                            generatedImagePath = outcome.localFilePath,
                            generatedImagePrompt = outcome.refinedPrompt,
                            isAiGeneratedImage = true,
                            structuredPayloadJson = richPayload.toJsonString()
                        )
                    }
                    is CreativeStudioOutcome.Failed -> {
                        chatRepository.addMessage(
                            conversationId = convId,
                            role = "assistant",
                            content = outcome.reason,
                            userId = _userId.value,
                            detectedLanguage = "English",
                            personalityLabel = plan.activePersonality.displayName
                        )
                    }
                }
                _chatUiState.value = ChatUiState.Idle
                return@launch
            }

            // SYSTEM 4 / SYSTEM 2 — Authentic Photograph Search (Wikimedia Commons, strictly distinct from AI art)
            if (plan.shouldSearchRealPhotos) {
                val approvedPhotoSearch = taskManager.requestUserConfirmation(
                    type = AutonomousTaskType.WEB_SEARCH,
                    title = "Search Authentic Photographs",
                    description = "Searches free, open-licensed real photographs via Wikimedia Commons with photographer and license attribution.",
                    targetSummary = RealTimeSearchService.cleanPhotoQuery(effectivePrompt).take(120),
                    permissionOrRiskNote = "Connects over HTTPS to Wikimedia Commons public API. Returns real photographs only, not AI art."
                )
                if (approvedPhotoSearch == null) {
                    chatRepository.addMessage(
                        conversationId = convId,
                        role = "assistant",
                        content = "Authentic photograph search was cancelled.",
                        userId = _userId.value,
                        detectedLanguage = "English",
                        personalityLabel = plan.activePersonality.displayName
                    )
                    _chatUiState.value = ChatUiState.Idle
                    return@launch
                }

                val photoDeferred = CompletableDeferred<RealPhotoSearchOutcome>()
                taskManager.launchApprovedTask(
                    task = approvedPhotoSearch,
                    onComplete = { res ->
                        when (val out = res.getOrNull()) {
                            is RealPhotoSearchOutcome.Success -> "Found ${out.photos.size} real photograph(s)"
                            is RealPhotoSearchOutcome.Empty -> out.reason
                            is RealPhotoSearchOutcome.Failed -> out.reason
                            null -> "Photo search failed."
                        }
                    }
                ) {
                    val out = RealTimeSearchService.searchRealPhotographs(effectivePrompt, limit = 4)
                    photoDeferred.complete(out)
                    out
                }

                when (val photoOutcome = photoDeferred.await()) {
                    is RealPhotoSearchOutcome.Success -> {
                        val richPayload = AssistantRichPayload(
                            activePersonalityBadge = plan.activePersonality.badgeLabel,
                            realPhotos = photoOutcome.photos
                        )
                        val citationText = buildString {
                            append("Here are **real, authentic photographs** retrieved from **Wikimedia Commons** (clearly separated from AI-generated images):\n\n")
                            photoOutcome.photos.forEachIndexed { idx, p ->
                                append("${idx + 1}. [${p.title}](${p.pageUrl}) — By *${p.artist}* (${p.license})\n")
                            }
                        }
                        chatRepository.addMessage(
                            conversationId = convId,
                            role = "assistant",
                            content = citationText,
                            userId = _userId.value,
                            detectedLanguage = "English",
                            personalityLabel = plan.activePersonality.displayName,
                            structuredPayloadJson = richPayload.toJsonString()
                        )
                    }
                    is RealPhotoSearchOutcome.Empty -> {
                        chatRepository.addMessage(
                            conversationId = convId,
                            role = "assistant",
                            content = photoOutcome.reason,
                            userId = _userId.value,
                            detectedLanguage = "English",
                            personalityLabel = plan.activePersonality.displayName
                        )
                    }
                    is RealPhotoSearchOutcome.Failed -> {
                        chatRepository.addMessage(
                            conversationId = convId,
                            role = "assistant",
                            content = photoOutcome.reason,
                            userId = _userId.value,
                            detectedLanguage = "English",
                            personalityLabel = plan.activePersonality.displayName
                        )
                    }
                }
                _chatUiState.value = ChatUiState.Idle
                return@launch
            }

            // SYSTEM 5 — File Organization Automation
            if (plan.automationAction == AutomationActionKind.FILE_ORGANIZATION) {
                val approvedOrganize = taskManager.requestUserConfirmation(
                    type = AutonomousTaskType.FILE_ORGANIZATION,
                    title = "Organize Project & User Files",
                    description = "Categorizes your attachments and workspace documents into clean Images, Code, Documents, Media, and Archives folders.",
                    targetSummary = "${attachments.value.size} attachment(s), ${workspaceFiles.value.size} workspace file(s)",
                    permissionOrRiskNote = "Reorganizes files inside your isolated app workspace without erasing existing conversations."
                )
                if (approvedOrganize == null) {
                    chatRepository.addMessage(
                        conversationId = convId,
                        role = "assistant",
                        content = "File organization task was cancelled.",
                        userId = _userId.value,
                        detectedLanguage = "English",
                        personalityLabel = plan.activePersonality.displayName
                    )
                    _chatUiState.value = ChatUiState.Idle
                    return@launch
                }

                val reportDeferred = CompletableDeferred<com.example.util.FileOrganizationReport>()
                taskManager.launchApprovedTask(
                    task = approvedOrganize,
                    onComplete = { res ->
                        res.getOrNull()?.let { "Organized ${it.organizedCount} file(s)." }
                            ?: (res.exceptionOrNull()?.localizedMessage ?: "File organization failed.")
                    }
                ) {
                    val report = SmartTaskAutomationService.organizeUserFiles(
                        context = getApplication(),
                        chatRepository = chatRepository,
                        userId = _userId.value,
                        attachments = attachments.value,
                        existingWorkspaceFiles = workspaceFiles.value
                    )
                    reportDeferred.complete(report)
                    report
                }
                val report = reportDeferred.await()
                val body = buildString {
                    if (report.totalItems == 0) {
                        append("No saved attachments or workspace files were found for this account yet. Attach files via **+** or generate a project/document first, and I can organize them into folders.")
                    } else {
                        append("**Workspace File Organization Complete**\n")
                        append("Scanned **${report.totalItems}** item(s) and organized **${report.organizedCount}** file(s):\n\n")
                        report.breakdownByCategory.forEach { (cat, count) ->
                            append("- **$cat:** $count file(s)\n")
                        }
                        if (report.categorySummaryLines.isNotEmpty()) {
                            append("\n**Organized Paths:**\n")
                            report.categorySummaryLines.forEach { append(it).append("\n") }
                        }
                    }
                }
                chatRepository.addMessage(
                    conversationId = convId,
                    role = "assistant",
                    content = body,
                    userId = _userId.value,
                    detectedLanguage = "English",
                    personalityLabel = plan.activePersonality.displayName
                )
                _chatUiState.value = ChatUiState.Idle
                return@launch
            }

            // SYSTEM 5 — Scheduled Reminder Automation
            if (plan.automationAction == AutomationActionKind.SCHEDULED_REMINDER) {
                val previewSpec = SmartTaskAutomationService.parseReminderSpec(effectivePrompt)
                val approvedReminder = taskManager.requestUserConfirmation(
                    type = AutonomousTaskType.SCHEDULED_REMINDER,
                    title = "Schedule Background Reminder",
                    description = "Schedules an Android AlarmManager notification ${previewSpec.humanScheduleLabel}.",
                    targetSummary = previewSpec.body,
                    permissionOrRiskNote = "Requires POST_NOTIFICATIONS permission on Android 13+."
                )
                if (approvedReminder == null) {
                    chatRepository.addMessage(
                        conversationId = convId,
                        role = "assistant",
                        content = "Reminder scheduling was cancelled.",
                        userId = _userId.value,
                        detectedLanguage = "English",
                        personalityLabel = plan.activePersonality.displayName
                    )
                    _chatUiState.value = ChatUiState.Idle
                    return@launch
                }

                val (spec, scheduledOk) = SmartTaskAutomationService.scheduleAutomatedReminder(getApplication(), effectivePrompt)
                val reply = if (scheduledOk) {
                    "**Scheduled Reminder Confirmed**\n- **Task:** ${spec.body}\n- **When:** ${spec.humanScheduleLabel}"
                } else {
                    "Could not schedule the system notification because notification permission (`POST_NOTIFICATIONS`) is not granted yet. Enable Notifications in Settings and try again."
                }
                chatRepository.addMessage(
                    conversationId = convId,
                    role = "assistant",
                    content = reply,
                    userId = _userId.value,
                    detectedLanguage = "English",
                    personalityLabel = plan.activePersonality.displayName
                )
                _chatUiState.value = ChatUiState.Idle
                return@launch
            }

            // Feature 4 — Free Online Multilingual Translator (MyMemory API with honest quota note & AI fallback)
            if (intent == IntentType.TRANSLATION && prepared == null) {
                val transReq = aiRepository.detectTranslationRequest(effectivePrompt)
                val phrase = OnlineTranslatorService.extractPhraseToTranslate(effectivePrompt)
                if (transReq != null && !phrase.isNullOrBlank()) {
                    val onlineOutcome = OnlineTranslatorService.translate(
                        text = phrase,
                        sourceLanguage = transReq.sourceLanguage,
                        targetLanguage = transReq.targetLanguage
                    )
                    when (onlineOutcome) {
                        is OnlineTranslationOutcome.Success -> {
                            val r = onlineOutcome.result
                            val detectedLine = r.detectedSourceLabel?.let { "\n- **Detected Source:** $it" }.orEmpty()
                            val romanNote = if (r.isRomanUrduNotice) {
                                "\n- _Note: MyMemory returns Urdu script for Urdu; Roman Urdu transliteration requires AI fallback._"
                            } else ""

                            if (r.isRomanUrduNotice) {
                                val aiTranslit = aiRepository.translateText(
                                    text = phrase,
                                    sourceLanguageName = transReq.sourceLanguage,
                                    targetLanguageName = "Roman Urdu",
                                    dataSaving = settings.dataSaving
                                )
                                val content = aiTranslit.fold(
                                    onSuccess = { roman ->
                                        buildString {
                                            append("### Translation (Roman Urdu via AI)\n")
                                            append("**$roman**\n")
                                            append("\n- **Urdu Script Reference (${r.providerLabel}):** ${r.translatedText}")
                                            append(detectedLine)
                                            append("\n- _${r.usageNote}_")
                                        }
                                    },
                                    onFailure = { err ->
                                        buildString {
                                            append("### Online Translation (Urdu Script)\n")
                                            append("**${r.translatedText}**\n")
                                            append(detectedLine)
                                            append("\n- **Source:** ${r.providerLabel}")
                                            append("\n- _${r.usageNote}_")
                                            append(romanNote)
                                            append("\n- _AI Roman Urdu transliteration unavailable: ${err.localizedMessage ?: "service unavailable"}._")
                                        }
                                    }
                                )
                                val finalTranslated = aiTranslit.getOrNull() ?: r.translatedText
                                chatRepository.addMessage(
                                    conversationId = convId,
                                    role = "assistant",
                                    content = content,
                                    userId = _userId.value,
                                    detectedLanguage = transReq.targetLanguage,
                                    translatedContent = finalTranslated,
                                    translationTargetLanguage = transReq.targetLanguage,
                                    personalityLabel = plan.activePersonality.displayName
                                )
                                _chatUiState.value = ChatUiState.Idle
                                return@launch
                            }

                            chatRepository.addMessage(
                                conversationId = convId,
                                role = "assistant",
                                content = buildString {
                                    append("### Online Translation\n")
                                    append("**${r.translatedText}**\n")
                                    append(detectedLine)
                                    append("\n- **Source:** ${r.providerLabel}")
                                    append("\n- _${r.usageNote}_")
                                    append(romanNote)
                                },
                                userId = _userId.value,
                                detectedLanguage = transReq.targetLanguage,
                                translatedContent = r.translatedText,
                                translationTargetLanguage = transReq.targetLanguage,
                                personalityLabel = plan.activePersonality.displayName
                            )
                            _chatUiState.value = ChatUiState.Idle
                            return@launch
                        }
                        is OnlineTranslationOutcome.QuotaExceeded -> {
                            val aiFallback = aiRepository.translateText(
                                text = phrase,
                                sourceLanguageName = transReq.sourceLanguage,
                                targetLanguageName = transReq.targetLanguage,
                                dataSaving = settings.dataSaving
                            )
                            val fallbackText = aiFallback.fold(
                                onSuccess = { translated ->
                                    "### Translation (AI Fallback)\n**$translated**\n\n- _${onlineOutcome.reason}_"
                                },
                                onFailure = { err ->
                                    "Translation could not be completed: ${onlineOutcome.reason} Fallback AI translation also failed (${err.localizedMessage ?: "service unavailable"})."
                                }
                            )
                            chatRepository.addMessage(
                                conversationId = convId,
                                role = "assistant",
                                content = fallbackText,
                                userId = _userId.value,
                                detectedLanguage = transReq.targetLanguage,
                                personalityLabel = plan.activePersonality.displayName
                            )
                            _chatUiState.value = ChatUiState.Idle
                            return@launch
                        }
                        is OnlineTranslationOutcome.Failed -> {
                            // Fall through to Firebase AI translation path honestly; never fake success
                            Log.w(CHAT_VM_TAG, "MyMemory translator unavailable, falling back to AI: ${onlineOutcome.reason}")
                        }
                    }
                }
            }

            // Feature 2 — Live Weather (Open-Meteo with humidity, wind, apparent temp, cache fallback & honest failure)
            var weatherFailureMessage: String? = null
            val weatherContext = if (intent == IntentType.WEATHER) {
                val city = orchestrator.extractCityForWeather(effectivePrompt)
                val res = WeatherService.fetchWeather(city)
                if (res.isFailure) {
                    weatherFailureMessage = res.exceptionOrNull()?.localizedMessage
                        ?: "Could not reach Open-Meteo weather service for $city."
                }
                res.getOrNull()
            } else null

            if (intent == IntentType.WEATHER && weatherContext == null && weatherFailureMessage != null) {
                chatRepository.addMessage(
                    conversationId = convId,
                    role = "assistant",
                    content = "### Weather Unavailable\n$weatherFailureMessage\n\nPlease check the city name and internet connection, then try again.",
                    userId = _userId.value,
                    detectedLanguage = "English",
                    personalityLabel = plan.activePersonality.displayName
                )
                _chatUiState.value = ChatUiState.Idle
                return@launch
            }

            var liveSearchResults: List<SearchResult> = emptyList()
            var fetchedWebPages: List<WebPageContent> = emptyList()
            var liveSearchStatusNote: String? = null
            if (plan.shouldRunWebLookup) {
                val explicitUrls = RealTimeSearchService.extractUrls(effectivePrompt)
                val title = if (explicitUrls.isNotEmpty()) {
                    "Browse HTTPS URL(s) & Web Sources"
                } else {
                    "Run Live Web Search & Documentation Lookup"
                }
                val targetSummary = if (explicitUrls.isNotEmpty()) {
                    explicitUrls.joinToString(", ").take(120)
                } else {
                    effectivePrompt.take(120)
                }
                val approvedTask = taskManager.requestUserConfirmation(
                    type = AutonomousTaskType.WEB_SEARCH,
                    title = title,
                    description = "Searches free public sources (Google News RSS, Wikipedia, Hacker News, and MDN Docs) and retrieves safe HTTPS webpage text with citations.",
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
                        is WebSearchOutcome.Success -> {
                            liveSearchResults = outcome.results
                            liveSearchStatusNote = RealTimeSearchService.formatStatusNote(outcome)
                        }
                        is WebSearchOutcome.Unconfigured -> liveSearchStatusNote = outcome.reason
                        is WebSearchOutcome.Empty -> if (fetchedWebPages.isEmpty()) liveSearchStatusNote = RealTimeSearchService.formatStatusNote(outcome)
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

            val automationNote = buildString {
                when (plan.automationAction) {
                    AutomationActionKind.EMAIL_DRAFT -> append("User asked to draft an email. Include a clean `Subject: ...` line followed by the ready-to-send body. Do NOT claim the email was already sent.\n")
                    AutomationActionKind.DOCUMENT_CREATION -> append("User asked to create/edit a document. Structure it cleanly with Markdown headings so it saves cleanly as a document.\n")
                    AutomationActionKind.PROJECT_SCAFFOLD -> append("User requested a multi-file project. Put each file in a separate labeled fenced code block whose first comment line names the path (e.g. `// app/MainActivity.kt` or `# main.py`).\n")
                    else -> Unit
                }
                if (plan.codingTaskKind == CodingTaskKind.MULTI_FILE_PROJECT &&
                    plan.automationAction != AutomationActionKind.PROJECT_SCAFFOLD
                ) {
                    append("Provide clean multi-file structure with each file in its own labeled fenced code block and path comment on line 1.\n")
                }
                if (plan.voiceConversationIntent?.wantsVoiceConversation == true) {
                    val langLabel = plan.voiceConversationIntent.targetLanguageDisplayName ?: "their latest language"
                    append("User asked for a spoken voice conversation in $langLabel. Reply naturally in $langLabel and keep sentences smooth for spoken voice playback.\n")
                }
            }.ifBlank { null }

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
                    publicCreatorMedia = publicCreatorMedia,
                    preferredPersonality = settings.resolvedPreferredPersonality(),
                    automationContextNote = automationNote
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

                    // Build rich payloads for automated email drafts, saved documents, multi-file projects, or HTML previews
                    var emailDraftPayload: EmailDraftPayload? = null
                    if (plan.automationAction == AutomationActionKind.EMAIL_DRAFT) {
                        emailDraftPayload = SmartTaskAutomationService.extractEmailDraftFromText(effectivePrompt, assistantReply)
                    }

                    var documentArtifactPayload: com.example.model.DocumentArtifactPayload? = null
                    if (plan.automationAction == AutomationActionKind.DOCUMENT_CREATION) {
                        val approvedDoc = taskManager.requestUserConfirmation(
                            type = AutonomousTaskType.DOCUMENT_AUTOMATION,
                            title = "Save Automated Document to Workspace",
                            description = "Saves this generated Markdown document locally into your private workspace so you can share or export it anytime.",
                            targetSummary = "document_${System.currentTimeMillis().toString().takeLast(5)}.md",
                            permissionOrRiskNote = "Writes strictly to your private app workspace folder."
                        )
                        if (approvedDoc != null) {
                            val titleSeed = effectivePrompt.take(45).ifBlank { "Alpha AI Document" }
                            val fileName = "doc_${System.currentTimeMillis().toString().takeLast(5)}.md"
                            documentArtifactPayload = ProjectWorkspaceManager.saveDocumentArtifact(
                                context = getApplication(),
                                chatRepository = chatRepository,
                                userId = _userId.value,
                                title = titleSeed,
                                fileName = fileName,
                                mimeType = "text/markdown",
                                content = assistantReply,
                                formatLabel = "Markdown Document"
                            )
                        }
                    }

                    var projectWorkspacePayload: com.example.model.ProjectWorkspacePayload? = null
                    val shouldBundleProject = plan.codingTaskKind == CodingTaskKind.MULTI_FILE_PROJECT ||
                        plan.automationAction == AutomationActionKind.PROJECT_SCAFFOLD
                    if (shouldBundleProject) {
                        val rootLang = plan.detectedCodingLanguages.firstOrNull()?.displayName ?: "Kotlin"
                        val extractedFiles = ProjectWorkspaceManager.extractCodeBlocksToProjectFiles(
                            markdownResponse = assistantReply,
                            defaultLanguage = plan.detectedCodingLanguages.firstOrNull()?.id ?: "kotlin"
                        )
                        if (extractedFiles.isNotEmpty()) {
                            val approvedProj = taskManager.requestUserConfirmation(
                                type = AutonomousTaskType.PROJECT_SCAFFOLD,
                                title = "Save Multi-File $rootLang Project & ZIP",
                                description = "Saves ${extractedFiles.size} generated source file(s) and creates an exportable ZIP bundle in your workspace.",
                                targetSummary = extractedFiles.joinToString(", ") { it.relativePath }.take(120),
                                permissionOrRiskNote = "Stores files inside your private app workspace only."
                            )
                            if (approvedProj != null) {
                                val projName = "AlphaProject_${System.currentTimeMillis().toString().takeLast(5)}"
                                projectWorkspacePayload = ProjectWorkspaceManager.saveMultiFileProject(
                                    context = getApplication(),
                                    chatRepository = chatRepository,
                                    userId = _userId.value,
                                    projectName = projName,
                                    rootLanguage = rootLang,
                                    files = extractedFiles,
                                    alsoBundleZip = true
                                )
                            }
                        }
                    }

                    val htmlBlock = extractHtmlPreviewIfPresent(assistantReply)

                    val richPayload = AssistantRichPayload(
                        activePersonalityBadge = plan.activePersonality.badgeLabel,
                        emailDraft = emailDraftPayload,
                        documentArtifact = documentArtifactPayload,
                        projectWorkspace = projectWorkspacePayload,
                        htmlPreview = htmlBlock
                    )

                    val displayedReply = if (liveSearchResults.isNotEmpty() && !liveSearchStatusNote.isNullOrBlank()) {
                        "$assistantReply\n\n---\n_Search note: $liveSearchStatusNote" + "_"
                    } else {
                        assistantReply
                    }

                    chatRepository.addMessage(
                        conversationId = convId,
                        role = "assistant",
                        content = displayedReply,
                        userId = _userId.value,
                        hasCreatorPhoto = hasCreatorPhoto,
                        detectedLanguage = replyLangProfile.displayName,
                        translatedContent = translatedText,
                        translationTargetLanguage = targetLanguageLabel,
                        personalityLabel = plan.activePersonality.displayName,
                        structuredPayloadJson = richPayload.toJsonString()
                    )
                    _chatUiState.value = ChatUiState.Idle

                    if (plan.voiceConversationIntent?.wantsVoiceConversation == true) {
                        _openVoiceConversationEvent.tryEmit(plan.voiceConversationIntent.targetLanguageDisplayName)
                    }
                } else {
                    _chatUiState.value = ChatUiState.Error("Model returned an empty response.")
                }
            } catch (e: Exception) {
                val honestError = AiRepository.formatServiceFailureMessage(
                    e = e,
                    isImageRequest = prepared?.isImage == true
                )
                chatRepository.addMessage(
                    conversationId = convId,
                    role = "assistant",
                    content = honestError,
                    userId = _userId.value,
                    detectedLanguage = "English"
                )
                _chatUiState.value = ChatUiState.Error(honestError)
            }
        }
    }

    private fun extractHtmlPreviewIfPresent(markdown: String): HtmlPreviewPayload? {
        val parts = markdown.split("```")
        for (i in parts.indices) {
            if (i % 2 != 1) continue
            val lines = parts[i].trim().lines()
            val header = lines.firstOrNull()?.trim()?.lowercase().orEmpty()
            if (header == "html" || header == "htm") {
                val htmlCode = lines.drop(1).joinToString("\n").trim()
                if (htmlCode.contains("<html", ignoreCase = true) || htmlCode.contains("<body", ignoreCase = true) || htmlCode.contains("<div", ignoreCase = true)) {
                    return HtmlPreviewPayload(title = "Interactive HTML/CSS Preview", htmlDocument = htmlCode)
                }
            }
        }
        return null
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
