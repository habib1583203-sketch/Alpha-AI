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
    val personalityLabel: String? = null,
    val generatedImagePath: String? = null,
    val generatedImagePrompt: String? = null,
    val isAiGeneratedImage: Boolean = false,
    val structuredPayloadJson: String? = null,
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

@Entity(tableName = "student_profiles")
data class StudentProfileEntity(
    @PrimaryKey val userId: String = "local_user_1",
    val country: String = "Pakistan",
    val regionOrState: String = "Khyber Pakhtunkhwa",
    val curriculum: String = "Pakistani Matric & Intermediate",
    val educationLevel: String = "Matric (Class 9–10)",
    val gradeClass: String = "Class 10 (Matric II)",
    val boardOrInstitution: String = "Abbottabad Board (BISE Abbottabad)",
    val subjectsCsv: String = "Algebra,Physics,Chemistry,Computer Fundamentals,English,Urdu",
    val preferredLanguage: String = "Auto (Match My Message)",
    val learningLevel: String = "Intermediate / Balanced",
    val learningPreferences: String = "Step-by-step simple explanations with real-life examples",
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "study_notes")
data class StudyNoteEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val userId: String = "local_user_1",
    val subject: String,
    val title: String,
    val noteType: String, // SUMMARY, DEFINITIONS, KEY_CONCEPTS, REVISION, QA_NOTES
    val language: String = "English",
    val content: String,
    val sourceSummary: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "flashcards")
data class FlashcardEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val userId: String = "local_user_1",
    val subject: String,
    val frontQuestion: String,
    val backAnswer: String,
    val nextReviewAt: Long = System.currentTimeMillis(),
    val intervalDays: Int = 0,
    val repetitions: Int = 0,
    val easeFactor: Double = 2.5,
    val lastReviewedAt: Long? = null,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "study_plan_items")
data class StudyPlanItemEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val userId: String = "local_user_1",
    val subject: String,
    val goalTitle: String,
    val scheduledDateIso: String, // YYYY-MM-DD
    val scheduledTimeLabel: String = "05:00 PM",
    val durationMinutes: Int = 45,
    val examDateIso: String = "",
    val isCompleted: Boolean = false,
    val reminderEnabled: Boolean = false,
    val reminderTriggerMillis: Long? = null,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "quiz_results")
data class QuizResultEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val userId: String = "local_user_1",
    val subject: String,
    val topic: String,
    val difficulty: String,
    val questionCount: Int,
    val score: Int,
    val totalQuestions: Int,
    val weakAreas: String = "",
    val summaryFeedback: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "lesson_progress")
data class LessonProgressEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val userId: String = "local_user_1",
    val subject: String,
    val topic: String,
    val completed: Boolean = true,
    val completedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "student_files")
data class StudentFileEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val userId: String = "local_user_1",
    val fileName: String,
    val mimeType: String,
    val localPath: String,
    val sizeBytes: Long,
    val isImage: Boolean,
    val fileTypeTag: String = "STUDY_FILE", // "BOOK", "NOTES", "DOC", "IMAGE"
    val subject: String = "General",
    val activeChapterOrPage: String = "",
    val cachedSummary: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "pending_sync_ops")
data class PendingSyncOpEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val userId: String,
    val targetId: String,
    val opType: String, // "DELETE_MEMORY" or "DELETE_ALL_MEMORIES"
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "workspace_files")
data class WorkspaceFileEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val userId: String = "local_user_1",
    val projectName: String = "Default Workspace",
    val fileName: String,
    val relativePath: String,
    val language: String = "markdown",
    val category: String = "Documents", // Documents, Code, Projects, Images, Archives
    val content: String,
    val localPath: String,
    val sizeBytes: Long = 0L,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)
