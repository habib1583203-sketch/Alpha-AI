package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface StudentDao {
    // --- Student Profile ---
    @Query("SELECT * FROM student_profiles WHERE userId = :userId LIMIT 1")
    fun observeProfile(userId: String): Flow<StudentProfileEntity?>

    @Query("SELECT * FROM student_profiles WHERE userId = :userId LIMIT 1")
    suspend fun getProfileOnce(userId: String): StudentProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProfile(profile: StudentProfileEntity)

    @Query("DELETE FROM student_profiles WHERE userId = :userId")
    suspend fun deleteProfile(userId: String)

    // --- Study Notes ---
    @Query("SELECT * FROM study_notes WHERE userId = :userId ORDER BY updatedAt DESC")
    fun getStudyNotes(userId: String): Flow<List<StudyNoteEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStudyNote(note: StudyNoteEntity)

    @Query("DELETE FROM study_notes WHERE id = :noteId")
    suspend fun deleteStudyNote(noteId: String)

    @Query("DELETE FROM study_notes WHERE userId = :userId")
    suspend fun deleteAllStudyNotesForUser(userId: String)

    // --- Flashcards ---
    @Query("SELECT * FROM flashcards WHERE userId = :userId ORDER BY nextReviewAt ASC, createdAt DESC")
    fun getFlashcards(userId: String): Flow<List<FlashcardEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFlashcard(card: FlashcardEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFlashcards(cards: List<FlashcardEntity>)

    @Query("DELETE FROM flashcards WHERE id = :cardId")
    suspend fun deleteFlashcard(cardId: String)

    @Query("DELETE FROM flashcards WHERE userId = :userId")
    suspend fun deleteAllFlashcardsForUser(userId: String)

    // --- Study Planner ---
    @Query("SELECT * FROM study_plan_items WHERE userId = :userId ORDER BY scheduledDateIso ASC, createdAt ASC")
    fun getStudyPlanItems(userId: String): Flow<List<StudyPlanItemEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStudyPlanItem(item: StudyPlanItemEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStudyPlanItems(items: List<StudyPlanItemEntity>)

    @Query("UPDATE study_plan_items SET isCompleted = :completed WHERE id = :itemId")
    suspend fun setPlanItemCompleted(itemId: String, completed: Boolean)

    @Query("DELETE FROM study_plan_items WHERE id = :itemId")
    suspend fun deletePlanItem(itemId: String)

    @Query("DELETE FROM study_plan_items WHERE userId = :userId")
    suspend fun deleteAllPlanItemsForUser(userId: String)

    // --- Quiz Results ---
    @Query("SELECT * FROM quiz_results WHERE userId = :userId ORDER BY createdAt DESC")
    fun getQuizResults(userId: String): Flow<List<QuizResultEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertQuizResult(result: QuizResultEntity)

    @Query("DELETE FROM quiz_results WHERE userId = :userId")
    suspend fun deleteAllQuizResultsForUser(userId: String)

    // --- Lesson Progress ---
    @Query("SELECT * FROM lesson_progress WHERE userId = :userId ORDER BY completedAt DESC")
    fun getLessonProgress(userId: String): Flow<List<LessonProgressEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLessonProgress(progress: LessonProgressEntity)

    @Query("DELETE FROM lesson_progress WHERE id = :progressId")
    suspend fun deleteLessonProgress(progressId: String)

    @Query("DELETE FROM lesson_progress WHERE userId = :userId")
    suspend fun deleteAllLessonProgressForUser(userId: String)

    // --- Student Study Files ---
    @Query("SELECT * FROM student_files WHERE userId = :userId ORDER BY createdAt DESC")
    fun getStudentFiles(userId: String): Flow<List<StudentFileEntity>>

    @Query("SELECT * FROM student_files WHERE userId = :userId ORDER BY createdAt DESC")
    suspend fun getStudentFilesOnce(userId: String): List<StudentFileEntity>

    @Query("SELECT * FROM study_notes WHERE userId = :userId ORDER BY updatedAt DESC")
    suspend fun getStudyNotesOnce(userId: String): List<StudyNoteEntity>

    @Query("SELECT * FROM study_notes WHERE userId = :userId AND (title LIKE '%' || :query || '%' OR subject LIKE '%' || :query || '%' OR content LIKE '%' || :query || '%') ORDER BY updatedAt DESC LIMIT 30")
    fun searchStudyNotes(query: String, userId: String): Flow<List<StudyNoteEntity>>

    @Query("SELECT * FROM flashcards WHERE userId = :userId ORDER BY nextReviewAt ASC")
    suspend fun getFlashcardsOnce(userId: String): List<FlashcardEntity>

    @Query("SELECT * FROM study_plan_items WHERE userId = :userId ORDER BY scheduledDateIso ASC")
    suspend fun getStudyPlanItemsOnce(userId: String): List<StudyPlanItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertStudentFile(file: StudentFileEntity)

    @Query("UPDATE student_files SET cachedSummary = :summary WHERE id = :fileId")
    suspend fun updateFileCachedSummary(fileId: String, summary: String)

    @Query("DELETE FROM student_files WHERE id = :fileId")
    suspend fun deleteStudentFile(fileId: String)

    @Query("DELETE FROM student_files WHERE userId = :userId")
    suspend fun deleteAllStudentFilesForUser(userId: String)
}
