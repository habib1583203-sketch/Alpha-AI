package com.example.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.*
import com.example.data.repository.StudentAiService
import com.example.data.repository.StudentRepository
import com.example.model.*
import com.example.util.AttachmentHelper
import com.example.util.PreparedAttachmentPayload
import com.example.util.StudyReminderScheduler
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.*

data class StudentTutorMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: String, // "user" or "assistant"
    val content: String,
    val attachmentName: String? = null,
    val timestamp: Long = System.currentTimeMillis()
)

sealed interface StudentOperationState {
    data object Idle : StudentOperationState
    data object Loading : StudentOperationState
    data class Streaming(val partialText: String) : StudentOperationState
    data class Error(val message: String) : StudentOperationState
    data class Success(val message: String) : StudentOperationState
}

@OptIn(ExperimentalCoroutinesApi::class)
class StudentViewModel(application: Application) : AndroidViewModel(application) {
    companion object {
        const val MAX_STUDENT_FILE_BYTES = 10L * 1024L * 1024L // 10 MB limit for privacy & performance
    }

    private val repository: StudentRepository
    private var aiService = StudentAiService(application)

    internal fun setAiServiceForTesting(service: StudentAiService) {
        aiService = service
    }

    private val _userId = MutableStateFlow("local_user_1")
    val userId: StateFlow<String> = _userId.asStateFlow()

    init {
        val db = AlphaDatabase.getDatabase(application)
        repository = StudentRepository(db.studentDao())
    }

    val studentProfile: StateFlow<StudentProfileEntity> = _userId
        .flatMapLatest { uid ->
            repository.observeProfile(uid).map { it ?: StudentProfileEntity(userId = uid) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), StudentProfileEntity())

    val studyNotes: StateFlow<List<StudyNoteEntity>> = _userId
        .flatMapLatest { uid -> repository.getStudyNotes(uid) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val flashcards: StateFlow<List<FlashcardEntity>> = _userId
        .flatMapLatest { uid -> repository.getFlashcards(uid) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val studyPlanItems: StateFlow<List<StudyPlanItemEntity>> = _userId
        .flatMapLatest { uid -> repository.getStudyPlanItems(uid) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val quizResults: StateFlow<List<QuizResultEntity>> = _userId
        .flatMapLatest { uid -> repository.getQuizResults(uid) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val lessonProgress: StateFlow<List<LessonProgressEntity>> = _userId
        .flatMapLatest { uid -> repository.getLessonProgress(uid) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val studentFiles: StateFlow<List<StudentFileEntity>> = _userId
        .flatMapLatest { uid -> repository.getStudentFiles(uid) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // --- Active Tutor State ---
    private val _tutorMode = MutableStateFlow(StudentTutorMode.PERSONAL_TUTOR)
    val tutorMode: StateFlow<StudentTutorMode> = _tutorMode.asStateFlow()

    private val _selectedSubject = MutableStateFlow("Algebra")
    val selectedSubject: StateFlow<String> = _selectedSubject.asStateFlow()

    private val _hintsOnly = MutableStateFlow(false)
    val hintsOnly: StateFlow<Boolean> = _hintsOnly.asStateFlow()

    private val _tutorMessages = MutableStateFlow<List<StudentTutorMessage>>(emptyList())
    val tutorMessages: StateFlow<List<StudentTutorMessage>> = _tutorMessages.asStateFlow()

    private val _tutorPendingAttachment = MutableStateFlow<PendingAttachment?>(null)
    val tutorPendingAttachment: StateFlow<PendingAttachment?> = _tutorPendingAttachment.asStateFlow()

    private val _tutorState = MutableStateFlow<StudentOperationState>(StudentOperationState.Idle)
    val tutorState: StateFlow<StudentOperationState> = _tutorState.asStateFlow()

    // --- Active Quiz State ---
    private val _activeQuizQuestions = MutableStateFlow<List<GeneratedQuizQuestion>>(emptyList())
    val activeQuizQuestions: StateFlow<List<GeneratedQuizQuestion>> = _activeQuizQuestions.asStateFlow()

    private val _quizOpState = MutableStateFlow<StudentOperationState>(StudentOperationState.Idle)
    val quizOpState: StateFlow<StudentOperationState> = _quizOpState.asStateFlow()

    // --- Notes / Flashcards / Planner / Files States ---
    private val _notesOpState = MutableStateFlow<StudentOperationState>(StudentOperationState.Idle)
    val notesOpState: StateFlow<StudentOperationState> = _notesOpState.asStateFlow()

    private val _flashcardsOpState = MutableStateFlow<StudentOperationState>(StudentOperationState.Idle)
    val flashcardsOpState: StateFlow<StudentOperationState> = _flashcardsOpState.asStateFlow()

    private val _plannerOpState = MutableStateFlow<StudentOperationState>(StudentOperationState.Idle)
    val plannerOpState: StateFlow<StudentOperationState> = _plannerOpState.asStateFlow()

    private val _filesOpState = MutableStateFlow<StudentOperationState>(StudentOperationState.Idle)
    val filesOpState: StateFlow<StudentOperationState> = _filesOpState.asStateFlow()

    // --- Book Tutor State ---
    private val _selectedBookFileId = MutableStateFlow<String?>(null)
    val selectedBookFile: StateFlow<StudentFileEntity?> = combine(studentFiles, _selectedBookFileId) { list, id ->
        list.find { it.id == id } ?: list.firstOrNull()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private val _bookChapterOrPage = MutableStateFlow("")
    val bookChapterOrPage: StateFlow<String> = _bookChapterOrPage.asStateFlow()

    private val _bookMessages = MutableStateFlow<List<StudentTutorMessage>>(emptyList())
    val bookMessages: StateFlow<List<StudentTutorMessage>> = _bookMessages.asStateFlow()

    private val _bookOpState = MutableStateFlow<StudentOperationState>(StudentOperationState.Idle)
    val bookOpState: StateFlow<StudentOperationState> = _bookOpState.asStateFlow()

    fun setUserId(uid: String) {
        if (_userId.value == uid) return
        _userId.value = uid
        _tutorMessages.value = emptyList()
        _activeQuizQuestions.value = emptyList()
        viewModelScope.launch {
            val profile = repository.getOrCreateProfile(uid)
            val firstSubj = profile.subjectsCsv.split(",").map { it.trim() }.firstOrNull { it.isNotBlank() }
            if (!firstSubj.isNullOrBlank()) _selectedSubject.value = firstSubj
        }
    }

    fun selectTutorMode(
        mode: StudentTutorMode,
        subject: String? = null,
        starterPrompt: String? = null,
        dataSaving: Boolean = false
    ) {
        _tutorMode.value = mode
        if (!subject.isNullOrBlank()) _selectedSubject.value = subject
        _tutorState.value = StudentOperationState.Idle
        if (!starterPrompt.isNullOrBlank()) {
            sendTutorMessage(starterPrompt, dataSaving = dataSaving)
        }
    }

    fun setSelectedSubject(subject: String) {
        _selectedSubject.value = subject
    }

    fun setHintsOnly(enabled: Boolean) {
        _hintsOnly.value = enabled
    }

    fun clearTutorChat() {
        _tutorMessages.value = emptyList()
        _tutorState.value = StudentOperationState.Idle
        _tutorPendingAttachment.value = null
    }

    fun attachTutorUri(uri: Uri) {
        val inspected = AttachmentHelper.inspectUri(getApplication(), uri)
        if (inspected.sizeBytes > MAX_STUDENT_FILE_BYTES) {
            _tutorState.value = StudentOperationState.Error("File exceeds 10 MB limit for student uploads.")
            return
        }
        _tutorPendingAttachment.value = inspected
    }

    fun clearTutorAttachment() {
        _tutorPendingAttachment.value = null
    }

    fun sendTutorMessage(promptText: String, dataSaving: Boolean = false) {
        val pending = _tutorPendingAttachment.value
        val trimmed = promptText.trim()
        if (trimmed.isBlank() && pending == null) return
        if (_tutorState.value is StudentOperationState.Loading || _tutorState.value is StudentOperationState.Streaming) return

        _tutorPendingAttachment.value = null

        viewModelScope.launch {
            val effectivePrompt = trimmed.ifBlank {
                if (pending?.isImage == true) "Read this question image and explain the solution step by step."
                else "Read this uploaded study file (${pending?.fileName ?: "document"}) and explain its key points."
            }

            val prepared: PreparedAttachmentPayload? = if (pending != null) {
                AttachmentHelper.persistAndPrepareForAi(getApplication(), pending, _userId.value)
            } else null

            val history = _tutorMessages.value.map { it.role to it.content }
            val userMsg = StudentTutorMessage(
                role = "user",
                content = effectivePrompt,
                attachmentName = prepared?.fileName ?: pending?.fileName
            )
            _tutorMessages.value = _tutorMessages.value + userMsg
            _tutorState.value = StudentOperationState.Loading

            try {
                var fullReply = ""
                val profile = studentProfile.value
                aiService.streamTutorResponse(
                    prompt = effectivePrompt,
                    history = history,
                    mode = _tutorMode.value,
                    profile = profile,
                    selectedSubject = _selectedSubject.value,
                    hintsOnly = _hintsOnly.value,
                    explanationLanguage = profile.preferredLanguage,
                    attachmentBitmap = prepared?.bitmap,
                    attachmentBytes = prepared?.inlineBytes,
                    attachmentMimeType = prepared?.mimeType,
                    attachmentTextSnippet = prepared?.textSnippet,
                    attachmentName = prepared?.fileName,
                    dataSaving = dataSaving
                ) { partial ->
                    fullReply = partial
                    _tutorState.value = StudentOperationState.Streaming(partial)
                }

                if (fullReply.isNotBlank()) {
                    _tutorMessages.value = _tutorMessages.value + StudentTutorMessage(
                        role = "assistant",
                        content = fullReply
                    )
                    _tutorState.value = StudentOperationState.Idle
                } else {
                    _tutorState.value = StudentOperationState.Error("AI returned an empty response. Please check your connection and try again.")
                }
            } catch (e: Exception) {
                _tutorState.value = StudentOperationState.Error(
                    e.localizedMessage ?: "Unable to reach AI tutor. Check your internet connection."
                )
            }
        }
    }

    // --- Profile & Subject Personalization ---
    fun updateStudentProfile(
        country: String,
        regionOrState: String,
        curriculum: String,
        educationLevel: String,
        gradeClass: String,
        boardOrInstitution: String,
        subjects: List<String>,
        preferredLanguage: String,
        learningLevel: String,
        learningPreferences: String
    ) {
        viewModelScope.launch {
            val cleanSubjects = subjects.distinct().ifEmpty { listOf("English", "Algebra") }
            repository.saveProfile(
                StudentProfileEntity(
                    userId = _userId.value,
                    country = country.trim().ifBlank { "Global" },
                    regionOrState = regionOrState.trim().ifBlank { "General" },
                    curriculum = curriculum.trim().ifBlank { "National / Regional Curriculum" },
                    educationLevel = educationLevel.trim(),
                    gradeClass = gradeClass.trim(),
                    boardOrInstitution = boardOrInstitution.trim(),
                    subjectsCsv = cleanSubjects.joinToString(","),
                    preferredLanguage = preferredLanguage,
                    learningLevel = learningLevel,
                    learningPreferences = learningPreferences.trim()
                )
            )
            if (_selectedSubject.value !in cleanSubjects) {
                _selectedSubject.value = cleanSubjects.first()
            }
        }
    }

    fun toggleEnrolledSubject(subject: String) {
        val current = studentProfile.value
        val list = current.subjectsCsv.split(",").map { it.trim() }.filter { it.isNotBlank() }.toMutableList()
        if (subject in list) {
            if (list.size > 1) list.remove(subject)
        } else {
            list.add(subject)
        }
        viewModelScope.launch {
            repository.saveProfile(current.copy(subjectsCsv = list.joinToString(",")))
        }
    }

    fun markTopicCompleted(subject: String, topic: String) {
        viewModelScope.launch {
            repository.markLessonCompleted(_userId.value, subject, topic)
        }
    }

    // --- Smart Notes ---
    fun generateAndSaveStudyNote(
        subject: String,
        title: String,
        sourceText: String,
        format: NoteFormatType,
        language: String
    ) {
        if (sourceText.isBlank()) {
            _notesOpState.value = StudentOperationState.Error("Enter a chapter name, topic, or paste study text.")
            return
        }
        viewModelScope.launch {
            _notesOpState.value = StudentOperationState.Loading
            val result = aiService.generateStudyNotes(
                subject = subject,
                sourceText = sourceText,
                format = format,
                language = language,
                profile = studentProfile.value
            )
            result.onSuccess { generatedContent ->
                repository.saveStudyNote(
                    StudyNoteEntity(
                        userId = _userId.value,
                        subject = subject,
                        title = title.ifBlank { "$subject • ${format.label}" },
                        noteType = format.name,
                        language = language,
                        content = generatedContent,
                        sourceSummary = sourceText.take(120)
                    )
                )
                _notesOpState.value = StudentOperationState.Success("Study notes saved locally for offline revision.")
            }.onFailure { err ->
                _notesOpState.value = StudentOperationState.Error(
                    err.localizedMessage ?: "Failed to generate notes. Check your internet connection."
                )
            }
        }
    }

    fun saveDirectNote(subject: String, title: String, content: String, format: NoteFormatType = NoteFormatType.REVISION, language: String = "English") {
        if (content.isBlank()) return
        viewModelScope.launch {
            repository.saveStudyNote(
                StudyNoteEntity(
                    userId = _userId.value,
                    subject = subject,
                    title = title.ifBlank { "$subject Study Note" },
                    noteType = format.name,
                    language = language,
                    content = content
                )
            )
            _notesOpState.value = StudentOperationState.Success("Saved to Smart Notes.")
        }
    }

    fun deleteNote(noteId: String) {
        viewModelScope.launch { repository.deleteStudyNote(noteId) }
    }

    // --- Smart Flashcards ---
    fun createOrUpdateFlashcard(id: String? = null, subject: String, front: String, back: String) {
        if (front.isBlank() || back.isBlank()) return
        viewModelScope.launch {
            val existing = if (id != null) flashcards.value.find { it.id == id } else null
            val card = existing?.copy(subject = subject, frontQuestion = front.trim(), backAnswer = back.trim())
                ?: FlashcardEntity(userId = _userId.value, subject = subject, frontQuestion = front.trim(), backAnswer = back.trim())
            repository.saveFlashcard(card)
        }
    }

    fun generateAiFlashcards(subject: String, topicOrNote: String, count: Int = 5, language: String = "English") {
        if (topicOrNote.isBlank()) {
            _flashcardsOpState.value = StudentOperationState.Error("Enter a topic or note content to generate flashcards.")
            return
        }
        viewModelScope.launch {
            _flashcardsOpState.value = StudentOperationState.Loading
            aiService.generateFlashcards(subject, topicOrNote, count, language, studentProfile.value)
                .onSuccess { items ->
                    val entities = items.map { item ->
                        FlashcardEntity(
                            userId = _userId.value,
                            subject = subject,
                            frontQuestion = item.front,
                            backAnswer = item.back
                        )
                    }
                    repository.saveFlashcards(entities)
                    _flashcardsOpState.value = StudentOperationState.Success("Generated ${entities.size} flashcards!")
                }
                .onFailure { err ->
                    _flashcardsOpState.value = StudentOperationState.Error(
                        err.localizedMessage ?: "Failed to generate flashcards."
                    )
                }
        }
    }

    fun reviewFlashcard(card: FlashcardEntity, quality: Int) {
        viewModelScope.launch { repository.recordFlashcardReview(card, quality) }
    }

    fun deleteFlashcard(cardId: String) {
        viewModelScope.launch { repository.deleteFlashcard(cardId) }
    }

    // --- Quiz Generator ---
    fun generateQuiz(
        subject: String,
        topic: String,
        difficulty: QuizDifficulty,
        questionType: QuizQuestionType,
        count: Int,
        language: String = "English"
    ) {
        if (topic.isBlank()) {
            _quizOpState.value = StudentOperationState.Error("Please enter a chapter or topic for the quiz.")
            return
        }
        viewModelScope.launch {
            _quizOpState.value = StudentOperationState.Loading
            aiService.generateQuiz(subject, topic, difficulty, questionType, count, language, studentProfile.value)
                .onSuccess { questions ->
                    _activeQuizQuestions.value = questions
                    _quizOpState.value = StudentOperationState.Success("Quiz ready (${questions.size} questions).")
                }
                .onFailure { err ->
                    _quizOpState.value = StudentOperationState.Error(
                        err.localizedMessage ?: "Failed to generate quiz. Check your internet connection."
                    )
                }
        }
    }

    fun submitQuizResult(
        subject: String,
        topic: String,
        difficulty: QuizDifficulty,
        score: Int,
        total: Int,
        weakAreas: List<String>
    ) {
        viewModelScope.launch {
            val pct = if (total > 0) (score * 100) / total else 0
            val feedback = when {
                pct >= 80 -> "Strong mastery! Keep revising periodically."
                pct >= 50 -> "Good effort — review the missed explanations and retry."
                else -> "Needs more practice — study the topic step by step with AI Tutor."
            }
            repository.saveQuizResult(
                QuizResultEntity(
                    userId = _userId.value,
                    subject = subject,
                    topic = topic,
                    difficulty = difficulty.label,
                    questionCount = total,
                    score = score,
                    totalQuestions = total,
                    weakAreas = weakAreas.distinct().joinToString(", "),
                    summaryFeedback = feedback
                )
            )
        }
    }

    fun clearActiveQuiz() {
        _activeQuizQuestions.value = emptyList()
        _quizOpState.value = StudentOperationState.Idle
    }

    // --- Study Planner & Notifications ---
    fun addStudyPlanItem(
        subject: String,
        goalTitle: String,
        scheduledDateIso: String,
        scheduledTimeLabel: String,
        durationMinutes: Int,
        examDateIso: String,
        enableReminder: Boolean
    ) {
        if (goalTitle.isBlank()) return
        viewModelScope.launch {
            val id = UUID.randomUUID().toString()
            val triggerMillis = if (enableReminder) computeReminderMillis(scheduledDateIso) else null
            val reminderActive = if (enableReminder && triggerMillis != null) {
                StudyReminderScheduler.scheduleReminder(
                    context = getApplication(),
                    itemId = id,
                    title = "Study Session: $subject",
                    body = "$goalTitle ($durationMinutes min)",
                    triggerAtMillis = triggerMillis
                )
            } else false

            repository.saveStudyPlanItem(
                StudyPlanItemEntity(
                    id = id,
                    userId = _userId.value,
                    subject = subject,
                    goalTitle = goalTitle.trim(),
                    scheduledDateIso = scheduledDateIso.ifBlank { todayIso() },
                    scheduledTimeLabel = scheduledTimeLabel.ifBlank { "05:00 PM" },
                    durationMinutes = durationMinutes.coerceIn(15, 240),
                    examDateIso = examDateIso.trim(),
                    isCompleted = false,
                    reminderEnabled = reminderActive,
                    reminderTriggerMillis = triggerMillis
                )
            )
        }
    }

    fun togglePlanItemCompleted(item: StudyPlanItemEntity) {
        viewModelScope.launch {
            val next = !item.isCompleted
            repository.setPlanItemCompleted(item.id, next)
            if (next && item.reminderEnabled) {
                StudyReminderScheduler.cancelReminder(getApplication(), item.id)
            }
        }
    }

    fun togglePlanItemReminder(item: StudyPlanItemEntity, enable: Boolean) {
        viewModelScope.launch {
            val triggerMillis = if (enable) computeReminderMillis(item.scheduledDateIso) else null
            val scheduled = if (enable && triggerMillis != null) {
                StudyReminderScheduler.scheduleReminder(
                    context = getApplication(),
                    itemId = item.id,
                    title = "Study Session: ${item.subject}",
                    body = "${item.goalTitle} (${item.durationMinutes} min)",
                    triggerAtMillis = triggerMillis
                )
            } else {
                StudyReminderScheduler.cancelReminder(getApplication(), item.id)
                false
            }
            repository.saveStudyPlanItem(
                item.copy(reminderEnabled = scheduled, reminderTriggerMillis = triggerMillis)
            )
        }
    }

    fun rescheduleMissedPlanItems() {
        viewModelScope.launch {
            val count = repository.rescheduleMissedSessions(studyPlanItems.value)
            _plannerOpState.value = if (count > 0) {
                StudentOperationState.Success("Rebalanced $count missed session(s) cleanly starting today.")
            } else {
                StudentOperationState.Success("You are all caught up — no overdue sessions.")
            }
        }
    }

    fun generateAiStudyPlan(subjects: List<String>, dailyHours: Double, examDateIso: String, goalNote: String) {
        if (subjects.isEmpty()) {
            _plannerOpState.value = StudentOperationState.Error("Select at least one subject.")
            return
        }
        viewModelScope.launch {
            _plannerOpState.value = StudentOperationState.Loading
            aiService.generateStudyPlan(subjects, dailyHours, examDateIso, goalNote, studentProfile.value)
                .onSuccess { entries ->
                    val entities = entries.map { entry ->
                        StudyPlanItemEntity(
                            userId = _userId.value,
                            subject = entry.subject,
                            goalTitle = entry.goalTitle,
                            scheduledDateIso = entry.scheduledDateIso,
                            scheduledTimeLabel = entry.scheduledTimeLabel,
                            durationMinutes = entry.durationMinutes,
                            examDateIso = examDateIso
                        )
                    }
                    repository.saveStudyPlanItems(entities)
                    _plannerOpState.value = StudentOperationState.Success("Added ${entities.size} balanced study sessions.")
                }
                .onFailure { err ->
                    _plannerOpState.value = StudentOperationState.Error(
                        err.localizedMessage ?: "Failed to generate study schedule."
                    )
                }
        }
    }

    fun deletePlanItem(itemId: String) {
        viewModelScope.launch {
            StudyReminderScheduler.cancelReminder(getApplication(), itemId)
            repository.deletePlanItem(itemId)
        }
    }

    // --- Student Files & Book Tutor ---
    fun selectBookFile(file: StudentFileEntity?) {
        _selectedBookFileId.value = file?.id
        _bookChapterOrPage.value = file?.activeChapterOrPage ?: ""
        _bookMessages.value = emptyList()
        _bookOpState.value = StudentOperationState.Idle
    }

    fun setBookChapterOrPage(chapterOrPage: String) {
        _bookChapterOrPage.value = chapterOrPage
    }

    fun clearBookChat() {
        _bookMessages.value = emptyList()
        _bookOpState.value = StudentOperationState.Idle
    }

    fun uploadStudentFile(
        uri: Uri,
        fileTypeTag: String = "BOOK",
        subject: String = _selectedSubject.value
    ) {
        val pending = AttachmentHelper.inspectUri(getApplication(), uri)
        if (pending.sizeBytes > MAX_STUDENT_FILE_BYTES) {
            val err = StudentOperationState.Error("File exceeds 10 MB limit. Choose a smaller PDF, image, or document.")
            _filesOpState.value = err
            _bookOpState.value = err
            return
        }
        viewModelScope.launch {
            _filesOpState.value = StudentOperationState.Loading
            _bookOpState.value = StudentOperationState.Loading
            val prepared = AttachmentHelper.persistAndPrepareForAi(getApplication(), pending, "${_userId.value}_student")
            if (prepared == null) {
                val err = StudentOperationState.Error("Could not read selected file. Check document access permissions.")
                _filesOpState.value = err
                _bookOpState.value = err
                return@launch
            }
            val effectiveTag = if (prepared.isImage && fileTypeTag == "BOOK") "LESSON_IMAGE" else fileTypeTag
            val entity = StudentFileEntity(
                userId = _userId.value,
                fileName = prepared.fileName,
                mimeType = prepared.mimeType,
                localPath = prepared.localPath,
                sizeBytes = prepared.sizeBytes,
                isImage = prepared.isImage,
                fileTypeTag = effectiveTag,
                subject = subject
            )
            repository.saveStudentFile(entity)
            _selectedBookFileId.value = entity.id
            _bookMessages.value = emptyList()
            val ok = StudentOperationState.Success("Saved \"${prepared.fileName}\" privately to your study library.")
            _filesOpState.value = ok
            _bookOpState.value = StudentOperationState.Idle
        }
    }

    private suspend fun loadLocalPayload(fileEntity: StudentFileEntity): PreparedAttachmentPayload? {
        val localFile = File(fileEntity.localPath)
        if (!localFile.exists()) return null
        val pending = PendingAttachment(
            uriString = Uri.fromFile(localFile).toString(),
            fileName = fileEntity.fileName,
            mimeType = fileEntity.mimeType,
            sizeBytes = fileEntity.sizeBytes,
            isImage = fileEntity.isImage
        )
        return AttachmentHelper.persistAndPrepareForAi(getApplication(), pending, "${_userId.value}_tmp")
    }

    fun sendBookQuestion(promptText: String, dataSaving: Boolean = false) {
        val book = selectedBookFile.value
        val trimmed = promptText.trim()
        if (book == null) {
            _bookOpState.value = StudentOperationState.Error("Upload or select a PDF textbook, study notes, or lesson image first.")
            return
        }
        if (trimmed.isBlank()) return
        if (_bookOpState.value is StudentOperationState.Loading || _bookOpState.value is StudentOperationState.Streaming) return

        val focus = _bookChapterOrPage.value.trim()
        viewModelScope.launch {
            val payload = loadLocalPayload(book)
            if (payload == null) {
                _bookOpState.value = StudentOperationState.Error("Uploaded file could not be opened on this device.")
                return@launch
            }
            val history = _bookMessages.value.map { it.role to it.content }
            _bookMessages.value = _bookMessages.value + StudentTutorMessage(
                role = "user",
                content = trimmed,
                attachmentName = if (focus.isNotBlank()) "${book.fileName} ($focus)" else book.fileName
            )
            _bookOpState.value = StudentOperationState.Loading
            try {
                var fullReply = ""
                aiService.streamBookTutorResponse(
                    bookTitle = book.fileName,
                    chapterOrPageFocus = focus,
                    prompt = trimmed,
                    history = history,
                    profile = studentProfile.value,
                    bitmap = payload.bitmap,
                    inlineBytes = payload.inlineBytes,
                    mimeType = book.mimeType,
                    textSnippet = payload.textSnippet,
                    dataSaving = dataSaving
                ) { partial ->
                    fullReply = partial
                    _bookOpState.value = StudentOperationState.Streaming(partial)
                }
                if (payload.localPath != book.localPath) File(payload.localPath).delete()

                if (fullReply.isNotBlank()) {
                    _bookMessages.value = _bookMessages.value + StudentTutorMessage(role = "assistant", content = fullReply)
                    _bookOpState.value = StudentOperationState.Idle
                } else {
                    _bookOpState.value = StudentOperationState.Error("Book Tutor returned an empty response. Try again.")
                }
            } catch (e: Exception) {
                if (payload.localPath != book.localPath) File(payload.localPath).delete()
                _bookOpState.value = StudentOperationState.Error(
                    e.localizedMessage ?: "Unable to analyze uploaded book. Check your internet connection."
                )
            }
        }
    }

    fun runBookQuickAction(
        action: BookTutorAction,
        dataSaving: Boolean = false,
        onOpenQuiz: () -> Unit = {}
    ) {
        val book = selectedBookFile.value
        if (book == null) {
            _bookOpState.value = StudentOperationState.Error("Upload or select a book/document first.")
            return
        }
        val focus = _bookChapterOrPage.value.trim()
        when (action) {
            BookTutorAction.ASK_QUESTION -> {
                sendBookQuestion("Give me a quick overview of what is covered in ${focus.ifBlank { "this uploaded material" }} and what I can ask next.", dataSaving)
            }
            BookTutorAction.EXPLAIN_CHAPTER -> {
                val target = focus.ifBlank { "the main chapter or section shown" }
                sendBookQuestion("Explain $target from '${book.fileName}' step by step in simple language. Mention page numbers/headings if visible, and clearly separate book content from additional examples.", dataSaving)
            }
            BookTutorAction.CHAPTER_SUMMARY -> {
                if (_bookOpState.value is StudentOperationState.Loading ||
                    _bookOpState.value is StudentOperationState.Streaming
                ) return
                val summaryPrompt =
                    "Create a clear, structured summary for ${focus.ifBlank { "this uploaded material" }} with key bullet points, citing visible page numbers or headings and distinguishing book facts from extra notes."
                viewModelScope.launch {
                    val payload = loadLocalPayload(book)
                    if (payload == null) {
                        _bookOpState.value = StudentOperationState.Error("Uploaded file could not be opened on this device.")
                        return@launch
                    }
                    val history = _bookMessages.value.map { it.role to it.content }
                    _bookMessages.value = _bookMessages.value + StudentTutorMessage(
                        role = "user",
                        content = summaryPrompt,
                        attachmentName = if (focus.isNotBlank()) "${book.fileName} ($focus)" else book.fileName
                    )
                    _bookOpState.value = StudentOperationState.Loading
                    try {
                        var fullReply = ""
                        val profile = studentProfile.value
                        aiService.streamBookTutorResponse(
                            bookTitle = book.fileName,
                            chapterOrPageFocus = focus,
                            prompt = summaryPrompt,
                            history = history,
                            profile = profile,
                            bitmap = payload.bitmap,
                            inlineBytes = payload.inlineBytes,
                            mimeType = book.mimeType,
                            textSnippet = payload.textSnippet,
                            dataSaving = dataSaving
                        ) { partial ->
                            fullReply = partial
                            _bookOpState.value = StudentOperationState.Streaming(partial)
                        }
                        if (payload.localPath != book.localPath) File(payload.localPath).delete()

                        if (fullReply.isNotBlank()) {
                            _bookMessages.value = _bookMessages.value + StudentTutorMessage(
                                role = "assistant",
                                content = fullReply
                            )
                            repository.updateFileCachedSummary(book.id, fullReply)
                            repository.saveStudyNote(
                                StudyNoteEntity(
                                    userId = _userId.value,
                                    subject = book.subject.ifBlank { _selectedSubject.value },
                                    title = "Summary: ${book.fileName}",
                                    noteType = NoteFormatType.SUMMARY.name,
                                    language = profile.preferredLanguage,
                                    content = fullReply,
                                    sourceSummary = focus.ifBlank { book.fileName }
                                )
                            )
                            _bookOpState.value = StudentOperationState.Success("Chapter summary saved to Smart Notes.")
                        } else {
                            _bookOpState.value = StudentOperationState.Error("Book Tutor returned an empty summary. Try again.")
                        }
                    } catch (e: Exception) {
                        if (payload.localPath != book.localPath) File(payload.localPath).delete()
                        _bookOpState.value = StudentOperationState.Error(
                            e.localizedMessage ?: "Unable to summarize uploaded book. Check your internet connection."
                        )
                    }
                }
            }
            BookTutorAction.IMPORTANT_DEFINITIONS -> {
                viewModelScope.launch {
                    _bookOpState.value = StudentOperationState.Loading
                    val payload = loadLocalPayload(book)
                    if (payload == null) {
                        _bookOpState.value = StudentOperationState.Error("Uploaded file could not be opened on this device.")
                        return@launch
                    }
                    val profile = studentProfile.value
                    val res = aiService.analyzeStudentDocument(
                        fileName = book.fileName,
                        instructionPrompt = "Identify all important definitions, terms, and formulas from ${focus.ifBlank { "this uploaded material" }}. Mention section/page numbers if visible.",
                        language = profile.preferredLanguage,
                        profile = profile,
                        bitmap = payload.bitmap,
                        inlineBytes = payload.inlineBytes,
                        mimeType = book.mimeType,
                        textSnippet = payload.textSnippet
                    )
                    if (payload.localPath != book.localPath) File(payload.localPath).delete()
                    res.onSuccess { text ->
                        repository.saveStudyNote(
                            StudyNoteEntity(
                                userId = _userId.value,
                                subject = book.subject.ifBlank { _selectedSubject.value },
                                title = "Definitions: ${book.fileName}",
                                noteType = NoteFormatType.DEFINITIONS.name,
                                language = profile.preferredLanguage,
                                content = text,
                                sourceSummary = focus.ifBlank { book.fileName }
                            )
                        )
                        _bookMessages.value = _bookMessages.value + StudentTutorMessage(role = "assistant", content = text)
                        _bookOpState.value = StudentOperationState.Success("Definitions saved to Smart Notes.")
                    }.onFailure { err ->
                        _bookOpState.value = StudentOperationState.Error(err.localizedMessage ?: "Failed to extract definitions.")
                    }
                }
            }
            BookTutorAction.CREATE_MCQS -> {
                viewModelScope.launch {
                    _bookOpState.value = StudentOperationState.Loading
                    val payload = loadLocalPayload(book)
                    if (payload == null) {
                        _bookOpState.value = StudentOperationState.Error("Uploaded file could not be opened on this device.")
                        return@launch
                    }
                    val res = aiService.generateQuizFromBook(
                        bookTitle = book.fileName,
                        chapterOrPageFocus = focus,
                        count = 5,
                        difficulty = QuizDifficulty.MEDIUM,
                        profile = studentProfile.value,
                        bitmap = payload.bitmap,
                        inlineBytes = payload.inlineBytes,
                        mimeType = book.mimeType,
                        textSnippet = payload.textSnippet
                    )
                    if (payload.localPath != book.localPath) File(payload.localPath).delete()
                    res.onSuccess { qs ->
                        _activeQuizQuestions.value = qs
                        _bookOpState.value = StudentOperationState.Success("Created ${qs.size} practice questions from ${book.fileName}!")
                        onOpenQuiz()
                    }.onFailure { err ->
                        _bookOpState.value = StudentOperationState.Error(err.localizedMessage ?: "Failed to generate MCQs from book.")
                    }
                }
            }
            BookTutorAction.GENERATE_FLASHCARDS -> {
                viewModelScope.launch {
                    _bookOpState.value = StudentOperationState.Loading
                    val payload = loadLocalPayload(book)
                    if (payload == null) {
                        _bookOpState.value = StudentOperationState.Error("Uploaded file could not be opened on this device.")
                        return@launch
                    }
                    val res = aiService.generateFlashcardsFromBook(
                        bookTitle = book.fileName,
                        chapterOrPageFocus = focus,
                        count = 5,
                        profile = studentProfile.value,
                        bitmap = payload.bitmap,
                        inlineBytes = payload.inlineBytes,
                        mimeType = book.mimeType,
                        textSnippet = payload.textSnippet
                    )
                    if (payload.localPath != book.localPath) File(payload.localPath).delete()
                    res.onSuccess { items ->
                        val entities = items.map {
                            FlashcardEntity(
                                userId = _userId.value,
                                subject = book.subject.ifBlank { _selectedSubject.value },
                                frontQuestion = it.front,
                                backAnswer = it.back
                            )
                        }
                        repository.saveFlashcards(entities)
                        _bookOpState.value = StudentOperationState.Success("Saved ${entities.size} flashcards from ${book.fileName}!")
                    }.onFailure { err ->
                        _bookOpState.value = StudentOperationState.Error(err.localizedMessage ?: "Failed to create flashcards from book.")
                    }
                }
            }
        }
    }

    fun analyzeSavedStudentFile(
        fileEntity: StudentFileEntity,
        actionPrompt: String,
        saveAsSummaryCache: Boolean = false,
        saveAsNote: Boolean = false
    ) {
        viewModelScope.launch {
            _filesOpState.value = StudentOperationState.Loading
            val localFile = File(fileEntity.localPath)
            if (!localFile.exists()) {
                _filesOpState.value = StudentOperationState.Error("Local file no longer exists on device.")
                return@launch
            }

            val pending = PendingAttachment(
                uriString = Uri.fromFile(localFile).toString(),
                fileName = fileEntity.fileName,
                mimeType = fileEntity.mimeType,
                sizeBytes = fileEntity.sizeBytes,
                isImage = fileEntity.isImage
            )
            val payload = AttachmentHelper.persistAndPrepareForAi(getApplication(), pending, "${_userId.value}_tmp")
            val profile = studentProfile.value
            val result = aiService.analyzeStudentDocument(
                fileName = fileEntity.fileName,
                instructionPrompt = actionPrompt,
                language = profile.preferredLanguage,
                profile = profile,
                bitmap = payload?.bitmap,
                inlineBytes = payload?.inlineBytes,
                mimeType = fileEntity.mimeType,
                textSnippet = payload?.textSnippet
            )
            // Cleanup temp duplicate file if created
            payload?.localPath?.let { tmpPath ->
                if (tmpPath != fileEntity.localPath) File(tmpPath).delete()
            }

            result.onSuccess { text ->
                if (saveAsSummaryCache) {
                    repository.updateFileCachedSummary(fileEntity.id, text)
                }
                if (saveAsNote) {
                    repository.saveStudyNote(
                        StudyNoteEntity(
                            userId = _userId.value,
                            subject = _selectedSubject.value,
                            title = "Summary: ${fileEntity.fileName}",
                            noteType = NoteFormatType.SUMMARY.name,
                            language = profile.preferredLanguage,
                            content = text,
                            sourceSummary = fileEntity.fileName
                        )
                    )
                }
                _filesOpState.value = StudentOperationState.Success(text)
            }.onFailure { err ->
                _filesOpState.value = StudentOperationState.Error(
                    err.localizedMessage ?: "Failed to analyze document. Check internet connection."
                )
            }
        }
    }

    fun deleteStudentFile(fileEntity: StudentFileEntity) {
        viewModelScope.launch {
            File(fileEntity.localPath).delete()
            repository.deleteStudentFile(fileEntity.id)
        }
    }

    fun clearOperationStates() {
        _notesOpState.value = StudentOperationState.Idle
        _flashcardsOpState.value = StudentOperationState.Idle
        _plannerOpState.value = StudentOperationState.Idle
        _filesOpState.value = StudentOperationState.Idle
        _quizOpState.value = StudentOperationState.Idle
        _bookOpState.value = StudentOperationState.Idle
    }

    fun deleteAllStudentData() {
        viewModelScope.launch {
            studentFiles.value.forEach { File(it.localPath).delete() }
            studyPlanItems.value.forEach { StudyReminderScheduler.cancelReminder(getApplication(), it.id) }
            repository.deleteAllStudentData(_userId.value)
            _tutorMessages.value = emptyList()
            _bookMessages.value = emptyList()
            _selectedBookFileId.value = null
            _activeQuizQuestions.value = emptyList()
        }
    }

    private fun todayIso(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun computeReminderMillis(dateIso: String): Long {
        return try {
            val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            val parsed = sdf.parse(dateIso)
            val cal = Calendar.getInstance()
            if (parsed != null) {
                cal.time = parsed
                cal.set(Calendar.HOUR_OF_DAY, 17)
                cal.set(Calendar.MINUTE, 0)
                cal.set(Calendar.SECOND, 0)
            }
            maxOf(cal.timeInMillis, System.currentTimeMillis() + 60_000L)
        } catch (_: Exception) {
            System.currentTimeMillis() + 60_000L
        }
    }

    @androidx.annotation.VisibleForTesting
    internal fun viewModelScopeJobForTesting(): kotlinx.coroutines.Job? =
        viewModelScope.coroutineContext[kotlinx.coroutines.Job]
}
