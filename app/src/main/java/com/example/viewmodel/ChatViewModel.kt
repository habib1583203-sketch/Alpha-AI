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
import com.example.data.network.CurrencyAndUnitConverterService
import com.example.data.network.CurrencyConversionOutcome
import com.example.data.network.DictionaryOutcome
import com.example.data.network.DictionaryService
import com.example.data.network.ExternalApiStatus
import com.example.data.network.OnlineTranslationOutcome
import com.example.data.network.OnlineTranslatorService
import com.example.data.network.PrayerTimesOutcome
import com.example.data.network.PrayerTimesService
import com.example.data.network.QuotesJokesFactsService
import com.example.data.network.QuranOutcome
import com.example.data.network.QuranService
import com.example.data.network.WorkerProxyService
import com.example.data.network.WorkerQuotaSnapshot
import com.example.data.remote.CloudBackupService
import com.example.data.remote.CloudBackupState
import com.example.data.remote.FirebaseCreatorRepository
import com.example.data.remote.FirestoreCloudBackupAdapter
import com.example.data.remote.FirestoreMemorySyncService
import com.example.data.remote.SharedPrefsBackupCursorStore
import com.example.data.repository.AiRepository
import com.example.data.repository.CentralAiOrchestrator
import com.example.data.repository.ChatRepository
import com.example.data.repository.ExecutionPlan
import com.example.data.repository.ExecutionRecord
import com.example.data.repository.ExecutionRoute
import com.example.data.repository.ExecutionStatus
import com.example.data.repository.IntentType
import com.example.data.repository.MemoryRepository
import com.example.data.repository.MemorySyncState
import com.example.data.repository.ServiceExecutionTracker
import com.example.model.AppSettings
import com.example.model.AssistantRichPayload
import com.example.model.EmailDraftPayload
import com.example.model.HtmlPreviewPayload
import com.example.model.MemoryRecord
import com.example.model.PendingAttachment
import com.example.model.SupportedLanguages
import com.example.model.WeatherInfo
import com.example.util.AttachmentHelper
import com.example.util.PreparedAttachmentPayload
import com.example.util.AutomationActionKind
import com.example.util.CodingTaskKind
import com.example.util.CreatorKnowledgeManager
import com.example.util.CreativeStudioOutcome
import com.example.util.CreativeStudioService
import com.example.util.IntentLaunchOutcome
import com.example.util.NetworkMonitor
import com.example.util.ProjectWorkspaceManager
import com.example.util.SmartTaskAutomationService
import com.example.util.TimeService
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
    private var serviceGateway: CapabilityServiceGateway = LiveCapabilityServiceGateway(
        aiRepository = aiRepository,
        networkMonitor = networkMonitor
    )
    private var activeExecutionJob: Job? = null
    private var conversationMessagesJob: Job? = null

    private val _lastExecutionRecord = MutableStateFlow<ExecutionRecord?>(null)
    val lastExecutionRecord: StateFlow<ExecutionRecord?> = _lastExecutionRecord.asStateFlow()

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
        RealTimeSearchService.initWorkerClient(application)
        CreativeStudioService.initWorkerClient(application)
        WeatherService.initPersistentCache(application)
        CurrencyAndUnitConverterService.initPersistentCache(application)
        PrayerTimesService.initPersistentCache(application)
        QuranService.initPersistentCache(application)
        DictionaryService.initPersistentCache(application)
    }

    internal fun setCapabilityGatewayForTesting(gateway: CapabilityServiceGateway) {
        serviceGateway = gateway
    }

    internal fun activeExecutionJobForTesting(): Job? = activeExecutionJob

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
    val workerQuotaSnapshot: StateFlow<WorkerQuotaSnapshot> = WorkerProxyService.quotaSnapshot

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

        cloudBackupService.setIdle()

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
        conversationMessagesJob?.cancel()
        conversationMessagesJob = null
        _currentConversationId.value = conversationId
        if (conversationId != null) {
            conversationMessagesJob = viewModelScope.launch {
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

    internal fun activeConversationObserverJobForTesting(): Job? = conversationMessagesJob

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
                conversationMessagesJob?.cancel()
                conversationMessagesJob = null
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
                conversationMessagesJob?.cancel()
                conversationMessagesJob = null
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
                conversationMessagesJob?.cancel()
                conversationMessagesJob = null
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
            conversationMessagesJob?.cancel()
            conversationMessagesJob = null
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

    fun stopGeneration() {
        val job = activeExecutionJob
        val convId = _currentConversationId.value
        val partialText = (_chatUiState.value as? ChatUiState.Streaming)?.partialText
        activeExecutionJob = null
        job?.cancel()
        if (_chatUiState.value is ChatUiState.Loading || _chatUiState.value is ChatUiState.Streaming) {
            _chatUiState.value = ChatUiState.Idle
        }
        if (!partialText.isNullOrBlank() && !convId.isNullOrBlank()) {
            viewModelScope.launch {
                chatRepository.addMessage(
                    conversationId = convId,
                    role = "assistant",
                    content = "${partialText.trimEnd()}\n\n_[Stopped by user]_",
                    userId = _userId.value,
                    detectedLanguage = aiRepository.detectLanguageProfile(partialText).displayName
                )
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

        activeExecutionJob = viewModelScope.launch {
            try {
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

            val attachmentWarning = prepared?.rejectionOrLimitMessage
            val unsupportedFile = if (prepared != null && attachmentWarning != null &&
                prepared.diagnostics?.isSupported == false && trimmedContent.isBlank()
            ) prepared.fileName else null

            val latestImagePathInHistory = _messages.value.lastOrNull {
                !it.generatedImagePath.isNullOrBlank() ||
                    (it.attachmentMimeType?.startsWith("image/") == true && !it.attachmentPath.isNullOrBlank())
            }?.let { msg -> msg.generatedImagePath ?: msg.attachmentPath }

            val hasSourceImageForCreative = (prepared?.isImage == true && prepared.bitmap != null) ||
                !latestImagePathInHistory.isNullOrBlank()

            val plan = orchestrator.buildExecutionPlan(
                prompt = effectivePrompt,
                recentHistory = historyContext,
                settings = settings,
                hasSourceImageInTurnOrHistory = hasSourceImageForCreative,
                hasCurrentTurnAttachment = prepared != null,
                unsupportedAttachmentFileName = unsupportedFile,
                unsupportedAttachmentReason = attachmentWarning
            )

            _lastExecutionRecord.value = executeExecutionPlan(
                convId = convId,
                effectivePrompt = effectivePrompt,
                plan = plan,
                historyContext = historyContext,
                prepared = prepared,
                attachmentWarning = attachmentWarning,
                latestImagePathInHistory = latestImagePathInHistory,
                effectiveMemoryEnabled = effectiveMemoryEnabled,
                settings = settings,
                isRegeneration = false
            )
            } catch (ce: CancellationException) {
                if (_chatUiState.value is ChatUiState.Loading || _chatUiState.value is ChatUiState.Streaming) {
                    _chatUiState.value = ChatUiState.Idle
                }
                throw ce
            }
        }
    }

    fun regenerateLastResponse(
        memoryEnabled: Boolean = true,
        settings: AppSettings = AppSettings(memoryEnabled = memoryEnabled)
    ) {
        val snapshot = _messages.value
        val lastUserIndex = snapshot.indexOfLast { it.role == "user" }
        if (lastUserIndex < 0) return
        val lastUserMessage = snapshot[lastUserIndex]
        if (_chatUiState.value is ChatUiState.Loading || _chatUiState.value is ChatUiState.Streaming) return

        val effectiveMemoryEnabled = settings.memoryEnabled && memoryEnabled

        activeExecutionJob = viewModelScope.launch {
            try {
            val convId = _currentConversationId.value ?: return@launch
            // Pass strict prior conversation context before lastUserMessage so the prompt is never duplicated in history.
            val historyContext = snapshot.take(lastUserIndex).map { it.role to it.content }
            val latestImagePathInHistory = snapshot.take(lastUserIndex + 1).lastOrNull {
                !it.generatedImagePath.isNullOrBlank() ||
                    (it.attachmentMimeType?.startsWith("image/") == true && !it.attachmentPath.isNullOrBlank())
            }?.let { msg -> msg.generatedImagePath ?: msg.attachmentPath }

            _chatUiState.value = ChatUiState.Loading

            val plan = orchestrator.buildExecutionPlan(
                prompt = lastUserMessage.content,
                recentHistory = historyContext,
                settings = settings,
                hasSourceImageInTurnOrHistory = !latestImagePathInHistory.isNullOrBlank(),
                hasCurrentTurnAttachment = false
            )

            _lastExecutionRecord.value = executeExecutionPlan(
                convId = convId,
                effectivePrompt = lastUserMessage.content,
                plan = plan,
                historyContext = historyContext,
                prepared = null,
                attachmentWarning = null,
                latestImagePathInHistory = latestImagePathInHistory,
                effectiveMemoryEnabled = effectiveMemoryEnabled,
                settings = settings,
                isRegeneration = true
            )
            } catch (ce: CancellationException) {
                if (_chatUiState.value is ChatUiState.Loading || _chatUiState.value is ChatUiState.Streaming) {
                    _chatUiState.value = ChatUiState.Idle
                }
                throw ce
            }
        }
    }

    private suspend fun executeExecutionPlan(
        convId: String,
        effectivePrompt: String,
        plan: ExecutionPlan,
        historyContext: List<Pair<String, String>>,
        prepared: PreparedAttachmentPayload?,
        attachmentWarning: String?,
        latestImagePathInHistory: String?,
        effectiveMemoryEnabled: Boolean,
        settings: AppSettings,
        isRegeneration: Boolean
    ): ExecutionRecord {
        val tracker = ServiceExecutionTracker()
        val isOnline = serviceGateway.isNetworkOnline()
        val detectedLangName = plan.languageContextRequirement.detectedProfile.displayName

        suspend fun recordOfflineFallback(uncachedReason: String? = null): ExecutionRecord {
            tracker.tryAcquire(ExecutionRoute.OFFLINE_INTELLIGENCE)
            val offlineReply = orchestrator.answerOffline(
                query = effectivePrompt,
                userId = _userId.value,
                memoryEnabled = effectiveMemoryEnabled,
                executionPlan = plan,
                uncachedReason = uncachedReason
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
                detectedLanguage = detectedLangName
            )
            _chatUiState.value = ChatUiState.Idle
            return ExecutionRecord(
                plan = plan,
                executedRoutes = tracker.executedRoutes(),
                finalStatus = ExecutionStatus.OFFLINE_LIMITED,
                statusDetail = uncachedReason ?: offlineReply.category.label,
                geminiInvoked = false,
                isRegeneration = isRegeneration,
                historyCountPassedToLlm = 0
            )
        }

        suspend fun emitDirectReply(
            replyText: String,
            status: ExecutionStatus,
            detectedLanguage: String = detectedLangName,
            statusDetail: String? = null
        ): ExecutionRecord {
            chatRepository.addMessage(
                conversationId = convId,
                role = "assistant",
                content = replyText,
                userId = _userId.value,
                detectedLanguage = detectedLanguage,
                personalityLabel = plan.activePersonality.displayName
            )
            _chatUiState.value = ChatUiState.Idle
            return ExecutionRecord(
                plan = plan,
                executedRoutes = tracker.executedRoutes(),
                finalStatus = status,
                statusDetail = statusDetail,
                geminiInvoked = tracker.hasExecuted(ExecutionRoute.GEMINI_PRIMARY) ||
                    tracker.hasExecuted(ExecutionRoute.GEMINI_FLASH_LITE) ||
                    tracker.hasExecuted(ExecutionRoute.CREATIVE_STUDIO),
                isRegeneration = isRegeneration,
                historyCountPassedToLlm = 0
            )
        }

        when (plan.primaryRoute) {
            ExecutionRoute.SECURITY_GUARD -> {
                tracker.tryAcquire(ExecutionRoute.SECURITY_GUARD)
                return emitDirectReply(
                    replyText = plan.securityRefusalText.orEmpty(),
                    status = ExecutionStatus.SUCCESS,
                    detectedLanguage = "English"
                )
            }

            ExecutionRoute.UNSUPPORTED_ATTACHMENT -> {
                tracker.tryAcquire(ExecutionRoute.UNSUPPORTED_ATTACHMENT)
                return emitDirectReply(
                    replyText = plan.unsupportedAttachmentReply.orEmpty(),
                    status = ExecutionStatus.UNSUPPORTED,
                    detectedLanguage = "English"
                )
            }

            ExecutionRoute.QR_SCANNER -> {
                tracker.tryAcquire(ExecutionRoute.QR_SCANNER)
                _openQrScannerEvent.tryEmit(Unit)
                return emitDirectReply(
                    replyText = "Opening the **QR & Barcode Scanner** (free on-device Google ML Kit). External links will always ask for your confirmation before opening.",
                    status = ExecutionStatus.SUCCESS,
                    detectedLanguage = detectedLangName
                )
            }

            ExecutionRoute.UNIT_CONVERSION -> {
                val unit = plan.conversionQuery as CurrencyAndUnitConverterService.ParsedConversionQuery.Unit
                tracker.tryAcquire(ExecutionRoute.UNIT_CONVERSION)
                val unitRes = serviceGateway.convertUnit(unit.amount, unit.from, unit.to)
                val status = if (unitRes.isSuccess) ExecutionStatus.SUCCESS else ExecutionStatus.FAILED
                return emitDirectReply(
                    replyText = CurrencyAndUnitConverterService.formatUnitReply(unitRes),
                    status = status,
                    detectedLanguage = detectedLangName
                )
            }

            ExecutionRoute.CURRENCY_CONVERSION -> {
                val curr = plan.conversionQuery as CurrencyAndUnitConverterService.ParsedConversionQuery.Currency
                if (!isOnline) {
                    tracker.tryAcquire(ExecutionRoute.OFFLINE_CACHE)
                    val cached = serviceGateway.getCachedCurrency(curr.amount, curr.from, curr.to)
                    if (cached != null) {
                        return emitDirectReply(
                            replyText = CurrencyAndUnitConverterService.formatCurrencyReply(cached),
                            status = ExecutionStatus.OFFLINE_CACHE_ONLY,
                            detectedLanguage = detectedLangName
                        )
                    }
                    return recordOfflineFallback("No unexpired cached exchange rate stored locally for ${curr.from}→${curr.to}.")
                }
                if (!tracker.tryAcquire(ExecutionRoute.CURRENCY_CONVERSION)) {
                    return recordOfflineFallback("Duplicate currency call prevented.")
                }
                val outcome = serviceGateway.convertCurrency(curr.amount, curr.from, curr.to)
                val status = when (outcome) {
                    is CurrencyConversionOutcome.Success ->
                        if (outcome.result.isCached) ExecutionStatus.CACHED else ExecutionStatus.SUCCESS
                    is CurrencyConversionOutcome.Failed -> ExecutionStatus.FAILED
                }
                return emitDirectReply(
                    replyText = CurrencyAndUnitConverterService.formatCurrencyReply(outcome),
                    status = status,
                    detectedLanguage = detectedLangName
                )
            }

            ExecutionRoute.TIME_DIRECT -> {
                tracker.tryAcquire(ExecutionRoute.TIME_DIRECT)
                val directReply = TimeService.buildDirectTimeDateReply(effectivePrompt)
                if (!directReply.isNullOrBlank()) {
                    return emitDirectReply(
                        replyText = directReply,
                        status = ExecutionStatus.SUCCESS,
                        detectedLanguage = detectedLangName
                    )
                }
                return runGeminiPath(
                    convId = convId,
                    effectivePrompt = effectivePrompt,
                    plan = plan,
                    historyContext = historyContext,
                    prepared = prepared,
                    attachmentWarning = attachmentWarning,
                    effectiveMemoryEnabled = effectiveMemoryEnabled,
                    settings = settings,
                    tracker = tracker,
                    isRegeneration = isRegeneration
                )
            }

            ExecutionRoute.PRAYER_TIMES -> {
                val prayer = plan.prayerQuery!!
                if (!isOnline) {
                    tracker.tryAcquire(ExecutionRoute.OFFLINE_CACHE)
                    val cachedPrayer = serviceGateway.getCachedPrayerTimes(prayer.city, prayer.country)
                    if (cachedPrayer != null) {
                        return emitDirectReply(
                            replyText = PrayerTimesService.formatReply(
                                outcome = cachedPrayer,
                                userPrompt = effectivePrompt,
                                usedDefaultCity = prayer.usedDefaultCity
                            ),
                            status = ExecutionStatus.OFFLINE_CACHE_ONLY,
                            detectedLanguage = detectedLangName
                        )
                    }
                    return recordOfflineFallback("No cached prayer times stored locally for ${prayer.city}.")
                }
                tracker.tryAcquire(ExecutionRoute.PRAYER_TIMES)
                val prayerOutcome = serviceGateway.fetchPrayerTimes(prayer.city, prayer.country)
                return emitDirectReply(
                    replyText = PrayerTimesService.formatReply(
                        outcome = prayerOutcome,
                        userPrompt = effectivePrompt,
                        usedDefaultCity = prayer.usedDefaultCity
                    ),
                    status = mapExternalApiStatus(prayerOutcome.status),
                    detectedLanguage = detectedLangName
                )
            }

            ExecutionRoute.QURAN_RETRIEVAL -> {
                val quran = plan.quranQuery!!
                if (!isOnline) {
                    tracker.tryAcquire(ExecutionRoute.OFFLINE_CACHE)
                    val cachedQuran = serviceGateway.getCachedQuran(
                        surahNumber = quran.surahNumber,
                        ayahNumber = quran.ayahNumber,
                        limitAyahs = quran.limitAyahs
                    )
                    if (cachedQuran != null) {
                        return emitDirectReply(
                            replyText = QuranService.formatReply(cachedQuran, effectivePrompt),
                            status = ExecutionStatus.OFFLINE_CACHE_ONLY,
                            detectedLanguage = detectedLangName
                        )
                    }
                    val passageLabel = quran.ayahNumber?.let { "Surah ${quran.surahNumber}:$it" } ?: "Surah ${quran.surahNumber}"
                    return recordOfflineFallback("No cached Quran passage stored locally for $passageLabel.")
                }
                tracker.tryAcquire(ExecutionRoute.QURAN_RETRIEVAL)
                val quranOutcome = serviceGateway.fetchQuranPassage(
                    surahNumber = quran.surahNumber,
                    ayahNumber = quran.ayahNumber,
                    limitAyahs = quran.limitAyahs
                )
                return emitDirectReply(
                    replyText = QuranService.formatReply(quranOutcome, effectivePrompt),
                    status = mapExternalApiStatus(quranOutcome.status),
                    detectedLanguage = detectedLangName
                )
            }

            ExecutionRoute.DICTIONARY_ENGLISH -> {
                val word = plan.dictionaryQuery?.word.orEmpty()
                if (!isOnline) {
                    tracker.tryAcquire(ExecutionRoute.OFFLINE_CACHE)
                    val cachedDict = serviceGateway.getCachedDictionary(word)
                    if (cachedDict != null) {
                        return emitDirectReply(
                            replyText = DictionaryService.formatReply(cachedDict),
                            status = ExecutionStatus.OFFLINE_CACHE_ONLY,
                            detectedLanguage = "English"
                        )
                    }
                    return recordOfflineFallback("No cached English dictionary entry stored locally for \"$word\".")
                }
                tracker.tryAcquire(ExecutionRoute.DICTIONARY_ENGLISH)
                val dictOutcome = serviceGateway.lookupDictionary(word)
                if (dictOutcome is DictionaryOutcome.Success || dictOutcome is DictionaryOutcome.Cached) {
                    return emitDirectReply(
                        replyText = DictionaryService.formatReply(dictOutcome),
                        status = mapExternalApiStatus(dictOutcome.status),
                        detectedLanguage = "English"
                    )
                }
                Log.w(CHAT_VM_TAG, "DictionaryService unavailable (${dictOutcome.status.label}); falling back to Gemini.")
                return runGeminiPath(
                    convId = convId,
                    effectivePrompt = effectivePrompt,
                    plan = plan,
                    historyContext = historyContext,
                    prepared = prepared,
                    attachmentWarning = attachmentWarning,
                    effectiveMemoryEnabled = effectiveMemoryEnabled,
                    settings = settings,
                    tracker = tracker,
                    isRegeneration = isRegeneration,
                    fallbackFromRouteStatus = ExecutionStatus.FALLBACK_SUCCEEDED
                )
            }

            ExecutionRoute.FUN_CONTENT -> {
                val kind = plan.funContentKind!!
                tracker.tryAcquire(ExecutionRoute.FUN_CONTENT)
                val item = serviceGateway.fetchFunContent(
                    kind = kind,
                    preferUrdu = plan.funContentLanguage == com.example.data.network.FunContentLanguage.URDU,
                    language = plan.funContentLanguage,
                    allowNetwork = isOnline
                )
                val status = when {
                    item.isLive -> ExecutionStatus.SUCCESS
                    !isOnline -> ExecutionStatus.OFFLINE_CACHE_ONLY
                    item.status == ExternalApiStatus.QUOTA_EXCEEDED -> ExecutionStatus.QUOTA_EXCEEDED
                    else -> ExecutionStatus.FALLBACK_SUCCEEDED
                }
                return emitDirectReply(
                    replyText = QuotesJokesFactsService.formatReply(item),
                    status = status,
                    detectedLanguage = item.language
                )
            }

            ExecutionRoute.WEATHER_DIRECT -> {
                val city = plan.weatherCity ?: orchestrator.extractCityForWeather(effectivePrompt)
                if (!isOnline) {
                    tracker.tryAcquire(ExecutionRoute.OFFLINE_CACHE)
                    val cached = serviceGateway.getCachedWeather(city)
                    if (cached != null) {
                        return emitDirectReply(
                            replyText = WeatherService.formatWeatherReply(cached, effectivePrompt),
                            status = ExecutionStatus.OFFLINE_CACHE_ONLY,
                            detectedLanguage = detectedLangName
                        )
                    }
                    return recordOfflineFallback("No unexpired cached weather stored locally for $city.")
                }
                tracker.tryAcquire(ExecutionRoute.WEATHER_DIRECT)
                val res = serviceGateway.fetchWeather(city)
                return res.fold(
                    onSuccess = { info ->
                        emitDirectReply(
                            replyText = WeatherService.formatWeatherReply(info, effectivePrompt),
                            status = if (info.isCached) ExecutionStatus.CACHED else ExecutionStatus.SUCCESS,
                            detectedLanguage = detectedLangName
                        )
                    },
                    onFailure = { err ->
                        val reason = err.localizedMessage ?: "Could not reach Open-Meteo weather service for $city."
                        emitDirectReply(
                            replyText = WeatherService.formatWeatherUnavailableReply(city, reason, effectivePrompt),
                            status = ExecutionStatus.FAILED,
                            detectedLanguage = detectedLangName
                        )
                    }
                )
            }

            ExecutionRoute.WEATHER_WITH_GEMINI -> {
                val city = plan.weatherCity ?: orchestrator.extractCityForWeather(effectivePrompt)
                if (!isOnline) {
                    tracker.tryAcquire(ExecutionRoute.OFFLINE_CACHE)
                    val cached = serviceGateway.getCachedWeather(city)
                    if (cached != null) {
                        val reply = WeatherService.formatWeatherReply(cached, effectivePrompt) +
                            "\n\n_Note: Full AI weather recommendation requires internet; showing cached measurements only._"
                        return emitDirectReply(
                            replyText = reply,
                            status = ExecutionStatus.OFFLINE_CACHE_ONLY,
                            detectedLanguage = detectedLangName
                        )
                    }
                    return recordOfflineFallback("No cached weather stored locally for $city, and AI explanation requires internet.")
                }
                tracker.tryAcquire(ExecutionRoute.WEATHER_WITH_GEMINI)
                val res = serviceGateway.fetchWeather(city)
                val weatherInfo = res.getOrNull()
                if (weatherInfo == null) {
                    val reason = res.exceptionOrNull()?.localizedMessage
                        ?: "Could not reach Open-Meteo weather service for $city."
                    return emitDirectReply(
                        replyText = WeatherService.formatWeatherUnavailableReply(city, reason, effectivePrompt),
                        status = ExecutionStatus.FAILED,
                        detectedLanguage = detectedLangName
                    )
                }
                return runGeminiPath(
                    convId = convId,
                    effectivePrompt = effectivePrompt,
                    plan = plan,
                    historyContext = historyContext,
                    prepared = prepared,
                    attachmentWarning = attachmentWarning,
                    weatherContext = weatherInfo,
                    effectiveMemoryEnabled = effectiveMemoryEnabled,
                    settings = settings,
                    tracker = tracker,
                    isRegeneration = isRegeneration
                )
            }

            ExecutionRoute.TRANSLATION -> {
                if (!isOnline) {
                    return recordOfflineFallback("Live online translation requires an internet connection; no offline translation dictionary is bundled locally.")
                }
                val transReq = plan.translationRequest!!
                val phrase = plan.translationPhrase!!
                tracker.tryAcquire(ExecutionRoute.TRANSLATION)
                when (val outcome = serviceGateway.translateOnline(phrase, transReq.sourceLanguage, transReq.targetLanguage)) {
                    is OnlineTranslationOutcome.Success -> {
                        val r = outcome.result
                        val detectedLine = r.detectedSourceLabel?.let { "\n- **Detected Source:** $it" }.orEmpty()
                        if (r.isRomanUrduNotice) {
                            tracker.tryAcquire(ExecutionRoute.GEMINI_FLASH_LITE)
                            val aiTranslit = serviceGateway.translateWithGemini(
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
                                        append("\n- _Note: MyMemory returns Urdu script for Urdu; Roman Urdu AI transliteration failed (${err.localizedMessage ?: "service unavailable"})._")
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
                            return ExecutionRecord(
                                plan = plan,
                                executedRoutes = tracker.executedRoutes(),
                                finalStatus = if (aiTranslit.isSuccess) ExecutionStatus.SUCCESS else ExecutionStatus.FALLBACK_SUCCEEDED,
                                geminiInvoked = true,
                                isRegeneration = isRegeneration,
                                historyCountPassedToLlm = 0
                            )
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
                            },
                            userId = _userId.value,
                            detectedLanguage = transReq.targetLanguage,
                            translatedContent = r.translatedText,
                            translationTargetLanguage = transReq.targetLanguage,
                            personalityLabel = plan.activePersonality.displayName
                        )
                        _chatUiState.value = ChatUiState.Idle
                        return ExecutionRecord(
                            plan = plan,
                            executedRoutes = tracker.executedRoutes(),
                            finalStatus = ExecutionStatus.SUCCESS,
                            geminiInvoked = false,
                            isRegeneration = isRegeneration,
                            historyCountPassedToLlm = 0
                        )
                    }
                    is OnlineTranslationOutcome.QuotaExceeded,
                    is OnlineTranslationOutcome.Failed -> {
                        val reason = when (outcome) {
                            is OnlineTranslationOutcome.QuotaExceeded -> outcome.reason
                            is OnlineTranslationOutcome.Failed -> outcome.reason
                            else -> ""
                        }
                        tracker.tryAcquire(ExecutionRoute.GEMINI_FLASH_LITE)
                        val aiFallback = serviceGateway.translateWithGemini(
                            text = phrase,
                            sourceLanguageName = transReq.sourceLanguage,
                            targetLanguageName = transReq.targetLanguage,
                            dataSaving = settings.dataSaving
                        )
                        val fallbackText = aiFallback.fold(
                            onSuccess = { translated ->
                                "### Translation (AI Fallback)\n**$translated**\n\n- _${reason}_"
                            },
                            onFailure = { err ->
                                "Translation could not be completed: $reason Fallback AI translation also failed (${err.localizedMessage ?: "service unavailable"})."
                            }
                        )
                        chatRepository.addMessage(
                            conversationId = convId,
                            role = "assistant",
                            content = fallbackText,
                            userId = _userId.value,
                            detectedLanguage = transReq.targetLanguage,
                            translatedContent = aiFallback.getOrNull(),
                            translationTargetLanguage = if (aiFallback.isSuccess) transReq.targetLanguage else null,
                            personalityLabel = plan.activePersonality.displayName
                        )
                        _chatUiState.value = ChatUiState.Idle
                        return ExecutionRecord(
                            plan = plan,
                            executedRoutes = tracker.executedRoutes(),
                            finalStatus = if (aiFallback.isSuccess) ExecutionStatus.FALLBACK_SUCCEEDED else ExecutionStatus.FAILED,
                            statusDetail = reason,
                            geminiInvoked = true,
                            isRegeneration = isRegeneration,
                            historyCountPassedToLlm = 0
                        )
                    }
                }
            }

            ExecutionRoute.CREATIVE_STUDIO -> {
                if (!isOnline) {
                    val offlineMsg = if (settings.pollinationsImageGenerationEnabled) {
                        "AI image generation (Pollinations) requires an internet connection."
                    } else {
                        "AI image generation and editing are currently disabled. Authentic photograph search and Vision AI image analysis require an internet connection."
                    }
                    return recordOfflineFallback(offlineMsg)
                }
                return executeCreativeStudioRoute(
                    convId = convId,
                    effectivePrompt = effectivePrompt,
                    plan = plan,
                    prepared = prepared,
                    latestImagePathInHistory = latestImagePathInHistory,
                    settings = settings,
                    tracker = tracker,
                    isRegeneration = isRegeneration
                )
            }

            ExecutionRoute.REAL_PHOTO_SEARCH -> {
                if (!isOnline) {
                    return recordOfflineFallback("Authentic Wikimedia photograph search requires an internet connection.")
                }
                return executeRealPhotoSearchRoute(
                    convId = convId,
                    effectivePrompt = effectivePrompt,
                    plan = plan,
                    tracker = tracker,
                    isRegeneration = isRegeneration
                )
            }

            ExecutionRoute.AUTOMATION_FILE_ORG -> {
                return executeFileOrganizationRoute(convId, plan, tracker, isRegeneration)
            }

            ExecutionRoute.AUTOMATION_REMINDER -> {
                return executeReminderRoute(convId, effectivePrompt, plan, tracker, isRegeneration)
            }

            ExecutionRoute.WEB_SEARCH -> {
                if (!isOnline) {
                    tracker.tryAcquire(ExecutionRoute.OFFLINE_CACHE)
                    val cachedSearch = serviceGateway.getCachedWebSearch(effectivePrompt, count = 5)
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
                            cachedSearch.localeNote?.takeIf { it.isNotBlank() }?.let { append("_Note: ${it}_\n") }
                            append("\n")
                            cachedSearch.results.forEachIndexed { idx, res ->
                                append("${idx + 1}. **${res.title}**\n")
                                if (res.snippet.isNotBlank()) append("   ${res.snippet}\n")
                                if (!res.publishedDate.isNullOrBlank()) append("   _Date:_ ${res.publishedDate}\n")
                                append("   ${res.link}\n\n")
                            }
                        }
                        return emitDirectReply(
                            replyText = text,
                            status = ExecutionStatus.OFFLINE_CACHE_ONLY,
                            detectedLanguage = detectedLangName
                        )
                    }
                    return recordOfflineFallback("No unexpired cached web search results stored locally for \"${effectivePrompt.take(60)}\".")
                }

                var liveSearchResults: List<SearchResult> = emptyList()
                var fetchedWebPages: List<WebPageContent> = emptyList()
                var liveSearchStatusNote: String? = null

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
                    description = if (RealTimeSearchService.currentWorkerConfig().isConfigured && _userId.value != MemoryRepository.LOCAL_USER_ID) {
                        "Searches live web results via authenticated Alpha Worker proxy (Exa / Tavily) with public source fallback and HTTPS page citations."
                    } else {
                        "Searches free public sources (Google News RSS, Wikipedia, Hacker News, and MDN Docs) and retrieves safe HTTPS webpage text with citations."
                    },
                    targetSummary = targetSummary,
                    permissionOrRiskNote = "Connects over HTTPS with SSRF protection and Firebase token authentication when cloud proxy is active."
                )
                if (approvedTask != null && tracker.tryAcquire(ExecutionRoute.WEB_SEARCH)) {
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
                        val bundle = serviceGateway.searchAndBrowseWeb(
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

                return runGeminiPath(
                    convId = convId,
                    effectivePrompt = effectivePrompt,
                    plan = plan,
                    historyContext = historyContext,
                    prepared = prepared,
                    attachmentWarning = attachmentWarning,
                    liveSearchResults = liveSearchResults,
                    fetchedWebPages = fetchedWebPages,
                    liveSearchStatusNote = liveSearchStatusNote,
                    effectiveMemoryEnabled = effectiveMemoryEnabled,
                    settings = settings,
                    tracker = tracker,
                    isRegeneration = isRegeneration
                )
            }

            ExecutionRoute.DICTIONARY_MULTILINGUAL_GEMINI,
            ExecutionRoute.STUDENT_TUTORING,
            ExecutionRoute.CODING_AND_DEBUGGING,
            ExecutionRoute.CREATOR_KNOWLEDGE,
            ExecutionRoute.MULTIMODAL_VISION,
            ExecutionRoute.GEMINI_PRIMARY,
            ExecutionRoute.GEMINI_FLASH_LITE,
            ExecutionRoute.OFFLINE_CACHE,
            ExecutionRoute.OFFLINE_INTELLIGENCE -> {
                if (!isOnline) {
                    return recordOfflineFallback()
                }
                return runGeminiPath(
                    convId = convId,
                    effectivePrompt = effectivePrompt,
                    plan = plan,
                    historyContext = historyContext,
                    prepared = prepared,
                    attachmentWarning = attachmentWarning,
                    effectiveMemoryEnabled = effectiveMemoryEnabled,
                    settings = settings,
                    tracker = tracker,
                    isRegeneration = isRegeneration
                )
            }
        }
    }

    private suspend fun executeCreativeStudioRoute(
        convId: String,
        effectivePrompt: String,
        plan: ExecutionPlan,
        prepared: PreparedAttachmentPayload?,
        latestImagePathInHistory: String?,
        settings: AppSettings,
        tracker: ServiceExecutionTracker,
        isRegeneration: Boolean
    ): ExecutionRecord {
        val mode = plan.creativeMode!!
        val isEdit = prepared?.bitmap != null || (
            mode in setOf(
                com.example.util.CreativeStudioMode.PHOTO_EDIT,
                com.example.util.CreativeStudioMode.BACKGROUND_REPLACEMENT,
                com.example.util.CreativeStudioMode.PHOTO_RESTORATION
            ) && !latestImagePathInHistory.isNullOrBlank()
            )
        val sourceBitmap = prepared?.bitmap
            ?: if (isEdit) CreativeStudioService.decodeBitmapFromPath(latestImagePathInHistory) else null

        if (settings.pollinationsImageGenerationEnabled) {
            if (isEdit || mode in setOf(
                    com.example.util.CreativeStudioMode.PHOTO_EDIT,
                    com.example.util.CreativeStudioMode.BACKGROUND_REPLACEMENT,
                    com.example.util.CreativeStudioMode.PHOTO_RESTORATION
                )
            ) {
                tracker.tryAcquire(ExecutionRoute.CREATIVE_STUDIO)
                val unsupportedMsg =
                    "Pollinations supports text-to-image generation only and cannot edit, restore, or replace backgrounds in existing photos. You can still attach a photo to analyze it with Vision AI."
                chatRepository.addMessage(
                    conversationId = convId,
                    role = "assistant",
                    content = unsupportedMsg,
                    userId = _userId.value,
                    detectedLanguage = "English",
                    personalityLabel = plan.activePersonality.displayName
                )
                _chatUiState.value = ChatUiState.Idle
                return ExecutionRecord(
                    plan = plan,
                    executedRoutes = tracker.executedRoutes(),
                    finalStatus = ExecutionStatus.UNSUPPORTED,
                    statusDetail = unsupportedMsg,
                    geminiInvoked = false,
                    isRegeneration = isRegeneration,
                    historyCountPassedToLlm = 0
                )
            }

            val approvedPollinations = taskManager.requestUserConfirmation(
                type = AutonomousTaskType.IMAGE_GENERATION,
                title = "Generate Image with Pollinations (${mode.label})",
                description = "Sends your URL-encoded text prompt to https://image.pollinations.ai/prompt/ (free keyless public endpoint, separate from Gemini text AI).",
                targetSummary = effectivePrompt.trim().take(120),
                permissionOrRiskNote = "No API key, billing, or x402 payment is used. Public endpoint may enforce rate limits or temporary HTTP 402 cooldowns."
            )
            if (approvedPollinations == null) {
                chatRepository.addMessage(
                    conversationId = convId,
                    role = "assistant",
                    content = "Pollinations image generation request was cancelled.",
                    userId = _userId.value,
                    detectedLanguage = "English",
                    personalityLabel = plan.activePersonality.displayName
                )
                _chatUiState.value = ChatUiState.Idle
                return ExecutionRecord(
                    plan = plan,
                    executedRoutes = tracker.executedRoutes(),
                    finalStatus = ExecutionStatus.CANCELLED,
                    geminiInvoked = false,
                    isRegeneration = isRegeneration,
                    historyCountPassedToLlm = 0
                )
            }

            tracker.tryAcquire(ExecutionRoute.CREATIVE_STUDIO)
            val outcomeDeferred = CompletableDeferred<CreativeStudioOutcome>()
            taskManager.launchApprovedTask(
                task = approvedPollinations,
                onComplete = { res ->
                    when (val out = res.getOrNull()) {
                        is CreativeStudioOutcome.Success -> "Generated ${out.fileName} via Pollinations"
                        is CreativeStudioOutcome.Failed -> out.reason
                        null -> res.exceptionOrNull()?.localizedMessage ?: "Pollinations image generation failed."
                    }
                }
            ) {
                val outcome = serviceGateway.generateImageWithPollinations(
                    context = getApplication(),
                    userId = _userId.value,
                    userPrompt = effectivePrompt,
                    mode = mode,
                    dataSaving = settings.dataSaving
                )
                outcomeDeferred.complete(outcome)
                outcome
            }

            val (finalStatus, statusDetail) = when (val outcome = outcomeDeferred.await()) {
                is CreativeStudioOutcome.Success -> {
                    chatRepository.saveAttachment(
                        AttachmentEntity(
                            conversationId = convId,
                            userId = _userId.value,
                            fileName = outcome.fileName,
                            mimeType = outcome.mimeType,
                            localPath = outcome.localFilePath,
                            sizeBytes = outcome.sizeBytes,
                            isImage = true
                        )
                    )
                    val richPayload = AssistantRichPayload(
                        activePersonalityBadge = plan.activePersonality.badgeLabel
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
                    ExecutionStatus.SUCCESS to null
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
                    val lowerReason = outcome.reason.lowercase()
                    val status = if (
                        lowerReason.contains("http 429") ||
                        lowerReason.contains("http 402") ||
                        lowerReason.contains("rate limit") ||
                        lowerReason.contains("cooldown")
                    ) {
                        ExecutionStatus.QUOTA_EXCEEDED
                    } else {
                        ExecutionStatus.FAILED
                    }
                    status to outcome.reason
                }
            }
            _chatUiState.value = ChatUiState.Idle
            return ExecutionRecord(
                plan = plan,
                executedRoutes = tracker.executedRoutes(),
                finalStatus = finalStatus,
                statusDetail = statusDetail,
                geminiInvoked = false,
                isRegeneration = isRegeneration,
                historyCountPassedToLlm = 0
            )
        }

        if (!CreativeStudioService.IMAGE_GENERATION_ENABLED) {
            tracker.tryAcquire(ExecutionRoute.CREATIVE_STUDIO)
            val outcome = serviceGateway.generateOrEditImage(
                context = getApplication(),
                userId = _userId.value,
                userPrompt = effectivePrompt,
                mode = mode,
                sourceBitmap = sourceBitmap
            )
            return when (outcome) {
                is CreativeStudioOutcome.Success -> {
                    chatRepository.saveAttachment(
                        AttachmentEntity(
                            conversationId = convId,
                            userId = _userId.value,
                            fileName = outcome.fileName,
                            mimeType = outcome.mimeType,
                            localPath = outcome.localFilePath,
                            sizeBytes = outcome.sizeBytes,
                            isImage = true
                        )
                    )
                    val richPayload = AssistantRichPayload(
                        activePersonalityBadge = plan.activePersonality.badgeLabel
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
                    _chatUiState.value = ChatUiState.Idle
                    ExecutionRecord(
                        plan = plan,
                        executedRoutes = tracker.executedRoutes(),
                        finalStatus = ExecutionStatus.SUCCESS,
                        geminiInvoked = false,
                        isRegeneration = isRegeneration,
                        historyCountPassedToLlm = 0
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
                    _chatUiState.value = ChatUiState.Idle
                    ExecutionRecord(
                        plan = plan,
                        executedRoutes = tracker.executedRoutes(),
                        finalStatus = ExecutionStatus.UNSUPPORTED,
                        statusDetail = outcome.reason,
                        geminiInvoked = false,
                        isRegeneration = isRegeneration,
                        historyCountPassedToLlm = 0
                    )
                }
            }
        }

        val approvedCreative = taskManager.requestUserConfirmation(
            type = AutonomousTaskType.IMAGE_GENERATION,
            title = "Run Creative Studio (${mode.label})",
            description = "AI image generation is currently disabled in this build.",
            targetSummary = effectivePrompt.take(120),
            permissionOrRiskNote = "No external image model will be invoked."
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
            return ExecutionRecord(
                plan = plan,
                executedRoutes = tracker.executedRoutes(),
                finalStatus = ExecutionStatus.CANCELLED,
                geminiInvoked = false,
                isRegeneration = isRegeneration,
                historyCountPassedToLlm = 0
            )
        }

        tracker.tryAcquire(ExecutionRoute.CREATIVE_STUDIO)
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
            val outcome = serviceGateway.generateOrEditImage(
                context = getApplication(),
                userId = _userId.value,
                userPrompt = effectivePrompt,
                mode = mode,
                sourceBitmap = sourceBitmap
            )
            outcomeDeferred.complete(outcome)
            outcome
        }

        val finalStatus = when (val outcome = outcomeDeferred.await()) {
            is CreativeStudioOutcome.Success -> {
                chatRepository.saveAttachment(
                    AttachmentEntity(
                        conversationId = convId,
                        userId = _userId.value,
                        fileName = outcome.fileName,
                        mimeType = outcome.mimeType,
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
                ExecutionStatus.SUCCESS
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
                ExecutionStatus.FAILED
            }
        }
        _chatUiState.value = ChatUiState.Idle
        return ExecutionRecord(
            plan = plan,
            executedRoutes = tracker.executedRoutes(),
            finalStatus = finalStatus,
            geminiInvoked = false,
            isRegeneration = isRegeneration,
            historyCountPassedToLlm = 0
        )
    }

    private suspend fun executeRealPhotoSearchRoute(
        convId: String,
        effectivePrompt: String,
        plan: ExecutionPlan,
        tracker: ServiceExecutionTracker,
        isRegeneration: Boolean
    ): ExecutionRecord {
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
            return ExecutionRecord(
                plan = plan,
                executedRoutes = tracker.executedRoutes(),
                finalStatus = ExecutionStatus.CANCELLED,
                geminiInvoked = false,
                isRegeneration = isRegeneration,
                historyCountPassedToLlm = 0
            )
        }

        tracker.tryAcquire(ExecutionRoute.REAL_PHOTO_SEARCH)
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
            val out = serviceGateway.searchRealPhotographs(effectivePrompt, limit = 4)
            photoDeferred.complete(out)
            out
        }

        val status = when (val photoOutcome = photoDeferred.await()) {
            is RealPhotoSearchOutcome.Success -> {
                val richPayload = AssistantRichPayload(
                    activePersonalityBadge = plan.activePersonality.badgeLabel,
                    realPhotos = photoOutcome.photos
                )
                val citationText = buildString {
                    append("Here are **real, authentic photographs** retrieved from **${photoOutcome.providerLabel}** (clearly separated from AI-generated images):\n\n")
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
                ExecutionStatus.SUCCESS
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
                ExecutionStatus.SUCCESS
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
                ExecutionStatus.FAILED
            }
        }
        _chatUiState.value = ChatUiState.Idle
        return ExecutionRecord(
            plan = plan,
            executedRoutes = tracker.executedRoutes(),
            finalStatus = status,
            geminiInvoked = false,
            isRegeneration = isRegeneration,
            historyCountPassedToLlm = 0
        )
    }

    private suspend fun executeFileOrganizationRoute(
        convId: String,
        plan: ExecutionPlan,
        tracker: ServiceExecutionTracker,
        isRegeneration: Boolean
    ): ExecutionRecord {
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
            return ExecutionRecord(
                plan = plan,
                executedRoutes = tracker.executedRoutes(),
                finalStatus = ExecutionStatus.CANCELLED,
                geminiInvoked = false,
                isRegeneration = isRegeneration,
                historyCountPassedToLlm = 0
            )
        }

        tracker.tryAcquire(ExecutionRoute.AUTOMATION_FILE_ORG)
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
        return ExecutionRecord(
            plan = plan,
            executedRoutes = tracker.executedRoutes(),
            finalStatus = ExecutionStatus.SUCCESS,
            geminiInvoked = false,
            isRegeneration = isRegeneration,
            historyCountPassedToLlm = 0
        )
    }

    private suspend fun executeReminderRoute(
        convId: String,
        effectivePrompt: String,
        plan: ExecutionPlan,
        tracker: ServiceExecutionTracker,
        isRegeneration: Boolean
    ): ExecutionRecord {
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
            return ExecutionRecord(
                plan = plan,
                executedRoutes = tracker.executedRoutes(),
                finalStatus = ExecutionStatus.CANCELLED,
                geminiInvoked = false,
                isRegeneration = isRegeneration,
                historyCountPassedToLlm = 0
            )
        }

        tracker.tryAcquire(ExecutionRoute.AUTOMATION_REMINDER)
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
        return ExecutionRecord(
            plan = plan,
            executedRoutes = tracker.executedRoutes(),
            finalStatus = if (scheduledOk) ExecutionStatus.SUCCESS else ExecutionStatus.FAILED,
            geminiInvoked = false,
            isRegeneration = isRegeneration,
            historyCountPassedToLlm = 0
        )
    }

    private suspend fun runGeminiPath(
        convId: String,
        effectivePrompt: String,
        plan: ExecutionPlan,
        historyContext: List<Pair<String, String>>,
        prepared: PreparedAttachmentPayload?,
        attachmentWarning: String?,
        weatherContext: WeatherInfo? = null,
        liveSearchResults: List<SearchResult> = emptyList(),
        fetchedWebPages: List<WebPageContent> = emptyList(),
        liveSearchStatusNote: String? = null,
        effectiveMemoryEnabled: Boolean,
        settings: AppSettings,
        tracker: ServiceExecutionTracker,
        isRegeneration: Boolean,
        fallbackFromRouteStatus: ExecutionStatus? = null
    ): ExecutionRecord {
        val llmRoute = if (plan.primaryRoute == ExecutionRoute.GEMINI_FLASH_LITE) {
            ExecutionRoute.GEMINI_FLASH_LITE
        } else {
            ExecutionRoute.GEMINI_PRIMARY
        }
        if (!tracker.tryAcquire(llmRoute)) {
            return ExecutionRecord(
                plan = plan,
                executedRoutes = tracker.executedRoutes(),
                finalStatus = ExecutionStatus.FAILED,
                statusDetail = "Duplicate Gemini invocation prevented for this request.",
                geminiInvoked = false,
                isRegeneration = isRegeneration,
                historyCountPassedToLlm = 0
            )
        }

        val activeMemoryStrings = if (plan.languageContextRequirement.requiresMemoryContext || effectiveMemoryEnabled) {
            orchestrator.selectRelevantMemories(
                query = effectivePrompt,
                memories = memories.value,
                memoryEnabled = effectiveMemoryEnabled,
                limit = 12
            )
        } else emptyList()
        val activePreferredName = if (effectiveMemoryEnabled) _preferredName.value.ifBlank { null } else null

        val promptTextSnippet = buildString {
            if (!attachmentWarning.isNullOrBlank()) {
                append("ATTACHMENT DIAGNOSTIC: ").append(attachmentWarning).append("\n\n")
            }
            if (!prepared?.textSnippet.isNullOrBlank()) {
                append(prepared?.textSnippet)
            }
        }.ifBlank { null }

        val intent = plan.intent
        val isCreatorTopic = plan.languageContextRequirement.requiresPublicCreatorKnowledge ||
            intent == IntentType.CREATOR_QUERY ||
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
            if (plan.primaryRoute == ExecutionRoute.STUDENT_TUTORING) {
                append("Student Tutoring Mode: Explain clearly step by step using relevant formulas, intuition, and examples, matching the user's language.\n")
            }
            if (plan.primaryRoute == ExecutionRoute.DICTIONARY_ENGLISH ||
                plan.primaryRoute == ExecutionRoute.DICTIONARY_MULTILINGUAL_GEMINI
            ) {
                append("Dictionary Explanation: Give clear meaning, pronunciation/transliteration, Urdu/Pashto equivalents if requested, and natural example sentences.\n")
            }
        }.ifBlank { null }

        return try {
            var assistantReply = ""
            serviceGateway.generateGeminiStream(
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
                automationContextNote = automationNote,
                dataSaving = settings.dataSaving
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
                        translatedText = serviceGateway.translateWithGemini(
                            text = assistantReply,
                            sourceLanguageName = replyLangProfile.displayName,
                            targetLanguageName = targetLang,
                            dataSaving = settings.dataSaving
                        ).getOrNull()
                    }
                }

                val emailDraftPayload: EmailDraftPayload? =
                    if (plan.automationAction == AutomationActionKind.EMAIL_DRAFT) {
                        SmartTaskAutomationService.extractEmailDraftFromText(effectivePrompt, assistantReply)
                    } else null

                var documentArtifactPayload: com.example.model.DocumentArtifactPayload? = null
                if (!isRegeneration && plan.automationAction == AutomationActionKind.DOCUMENT_CREATION) {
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
                val shouldBundleProject = !isRegeneration && (
                    plan.codingTaskKind == CodingTaskKind.MULTI_FILE_PROJECT ||
                        plan.automationAction == AutomationActionKind.PROJECT_SCAFFOLD
                    )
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

                if (!isRegeneration && plan.voiceConversationIntent?.wantsVoiceConversation == true) {
                    _openVoiceConversationEvent.tryEmit(plan.voiceConversationIntent.targetLanguageDisplayName)
                }

                ExecutionRecord(
                    plan = plan,
                    executedRoutes = tracker.executedRoutes(),
                    finalStatus = fallbackFromRouteStatus ?: ExecutionStatus.SUCCESS,
                    geminiInvoked = true,
                    isRegeneration = isRegeneration,
                    historyCountPassedToLlm = historyContext.size
                )
            } else {
                _chatUiState.value = ChatUiState.Error("Model returned an empty response.")
                ExecutionRecord(
                    plan = plan,
                    executedRoutes = tracker.executedRoutes(),
                    finalStatus = ExecutionStatus.FAILED,
                    statusDetail = "Model returned an empty response.",
                    geminiInvoked = true,
                    isRegeneration = isRegeneration,
                    historyCountPassedToLlm = historyContext.size
                )
            }
        } catch (e: CancellationException) {
            throw e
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
            val finalStatus = if (e is com.example.data.repository.AllFreeModelsUnavailableException && e.isQuotaExhausted) {
                ExecutionStatus.QUOTA_EXCEEDED
            } else {
                ExecutionStatus.FAILED
            }
            ExecutionRecord(
                plan = plan,
                executedRoutes = tracker.executedRoutes(),
                finalStatus = finalStatus,
                statusDetail = honestError,
                geminiInvoked = true,
                isRegeneration = isRegeneration,
                historyCountPassedToLlm = historyContext.size
            )
        }
    }

    private fun mapExternalApiStatus(status: ExternalApiStatus): ExecutionStatus = when (status) {
        ExternalApiStatus.SUCCESS -> ExecutionStatus.SUCCESS
        ExternalApiStatus.CACHED -> ExecutionStatus.CACHED
        ExternalApiStatus.UNCONFIGURED -> ExecutionStatus.UNCONFIGURED
        ExternalApiStatus.QUOTA_EXCEEDED -> ExecutionStatus.QUOTA_EXCEEDED
        ExternalApiStatus.FAILED -> ExecutionStatus.FAILED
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
}
