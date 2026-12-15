package com.example.data.repository

import com.example.data.local.*
import kotlinx.coroutines.flow.Flow
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.roundToInt

class StudentRepository(private val studentDao: StudentDao) {

    fun observeProfile(userId: String): Flow<StudentProfileEntity?> = studentDao.observeProfile(userId)

    suspend fun getOrCreateProfile(userId: String): StudentProfileEntity {
        val existing = studentDao.getProfileOnce(userId)
        if (existing != null) return existing
        val defaultProfile = StudentProfileEntity(userId = userId)
        studentDao.upsertProfile(defaultProfile)
        return defaultProfile
    }

    suspend fun saveProfile(profile: StudentProfileEntity) {
        studentDao.upsertProfile(profile.copy(updatedAt = System.currentTimeMillis()))
    }

    // --- Notes ---
    fun getStudyNotes(userId: String): Flow<List<StudyNoteEntity>> = studentDao.getStudyNotes(userId)

    suspend fun saveStudyNote(note: StudyNoteEntity) {
        studentDao.upsertStudyNote(note.copy(updatedAt = System.currentTimeMillis()))
    }

    suspend fun deleteStudyNote(noteId: String) {
        studentDao.deleteStudyNote(noteId)
    }

    // --- Flashcards & SM-2 Spaced Repetition ---
    fun getFlashcards(userId: String): Flow<List<FlashcardEntity>> = studentDao.getFlashcards(userId)

    suspend fun saveFlashcard(card: FlashcardEntity) {
        studentDao.upsertFlashcard(card)
    }

    suspend fun saveFlashcards(cards: List<FlashcardEntity>) {
        if (cards.isNotEmpty()) {
            studentDao.upsertFlashcards(cards)
        }
    }

    suspend fun deleteFlashcard(cardId: String) {
        studentDao.deleteFlashcard(cardId)
    }

    /**
     * Applies SM-2 spaced repetition scheduling based on review quality (0=Again, 3=Hard, 4=Good, 5=Easy).
     */
    suspend fun recordFlashcardReview(card: FlashcardEntity, quality: Int) {
        val q = quality.coerceIn(0, 5)
        val now = System.currentTimeMillis()
        val dayMillis = 24L * 60L * 60L * 1000L

        val (newReps, newInterval, newEase) = if (q < 3) {
            Triple(0, 1, maxOf(1.3, card.easeFactor - 0.2))
        } else {
            val nextReps = card.repetitions + 1
            val nextInterval = when (nextReps) {
                1 -> 1
                2 -> 6
                else -> (card.intervalDays * card.easeFactor).roundToInt().coerceAtLeast(1)
            }
            val delta = 0.1 - (5 - q) * (0.08 + (5 - q) * 0.02)
            val nextEase = maxOf(1.3, card.easeFactor + delta)
            Triple(nextReps, nextInterval, nextEase)
        }

        val nextReviewAt = if (q < 3) {
            now + 10L * 60L * 1000L // Retry soon (10 min) for "Again"
        } else {
            now + newInterval * dayMillis
        }

        studentDao.upsertFlashcard(
            card.copy(
                repetitions = newReps,
                intervalDays = newInterval,
                easeFactor = newEase,
                lastReviewedAt = now,
                nextReviewAt = nextReviewAt
            )
        )
    }

    // --- Study Planner ---
    fun getStudyPlanItems(userId: String): Flow<List<StudyPlanItemEntity>> = studentDao.getStudyPlanItems(userId)

    suspend fun saveStudyPlanItem(item: StudyPlanItemEntity) {
        studentDao.upsertStudyPlanItem(item)
    }

    suspend fun saveStudyPlanItems(items: List<StudyPlanItemEntity>) {
        if (items.isNotEmpty()) {
            studentDao.upsertStudyPlanItems(items)
        }
    }

    suspend fun setPlanItemCompleted(itemId: String, completed: Boolean) {
        studentDao.setPlanItemCompleted(itemId, completed)
    }

    suspend fun deletePlanItem(itemId: String) {
        studentDao.deletePlanItem(itemId)
    }

    /**
     * Automatically shifts incomplete past sessions forward starting from today so missed days stay balanced.
     */
    suspend fun rescheduleMissedSessions(currentItems: List<StudyPlanItemEntity>): Int {
        val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val todayStr = dateFormat.format(Date())
        val overdue = currentItems.filter { !it.isCompleted && it.scheduledDateIso < todayStr }
        if (overdue.isEmpty()) return 0

        val cal = Calendar.getInstance()
        val updated = overdue.mapIndexed { index, item ->
            cal.time = Date()
            cal.add(Calendar.DAY_OF_YEAR, index % 4) // spread realistically across next few days
            item.copy(scheduledDateIso = dateFormat.format(cal.time))
        }
        studentDao.upsertStudyPlanItems(updated)
        return updated.size
    }

    // --- Quiz Results ---
    fun getQuizResults(userId: String): Flow<List<QuizResultEntity>> = studentDao.getQuizResults(userId)

    suspend fun saveQuizResult(result: QuizResultEntity) {
        studentDao.insertQuizResult(result)
    }

    // --- Lesson Progress ---
    fun getLessonProgress(userId: String): Flow<List<LessonProgressEntity>> = studentDao.getLessonProgress(userId)

    suspend fun markLessonCompleted(userId: String, subject: String, topic: String) {
        val deterministicId = "${userId}_${subject.lowercase()}_${topic.lowercase()}".replace(Regex("\\s+"), "_")
        studentDao.upsertLessonProgress(
            LessonProgressEntity(
                id = deterministicId,
                userId = userId,
                subject = subject,
                topic = topic,
                completed = true,
                completedAt = System.currentTimeMillis()
            )
        )
    }

    // --- Student Files ---
    fun getStudentFiles(userId: String): Flow<List<StudentFileEntity>> = studentDao.getStudentFiles(userId)

    suspend fun saveStudentFile(file: StudentFileEntity) {
        studentDao.upsertStudentFile(file)
    }

    suspend fun updateFileCachedSummary(fileId: String, summary: String) {
        studentDao.updateFileCachedSummary(fileId, summary)
    }

    suspend fun deleteStudentFile(fileId: String) {
        studentDao.deleteStudentFile(fileId)
    }

    // --- Privacy Wipe ---
    suspend fun deleteAllStudentData(userId: String) {
        studentDao.deleteProfile(userId)
        studentDao.deleteAllStudyNotesForUser(userId)
        studentDao.deleteAllFlashcardsForUser(userId)
        studentDao.deleteAllPlanItemsForUser(userId)
        studentDao.deleteAllQuizResultsForUser(userId)
        studentDao.deleteAllLessonProgressForUser(userId)
        studentDao.deleteAllStudentFilesForUser(userId)
    }
}
