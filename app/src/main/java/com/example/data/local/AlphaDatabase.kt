package com.example.data.local

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ConversationEntity::class,
        MessageEntity::class,
        MemoryEntity::class,
        AttachmentEntity::class,
        StudentProfileEntity::class,
        StudyNoteEntity::class,
        FlashcardEntity::class,
        StudyPlanItemEntity::class,
        QuizResultEntity::class,
        LessonProgressEntity::class,
        StudentFileEntity::class,
        PendingSyncOpEntity::class,
        WorkspaceFileEntity::class
    ],
    version = 8,
    exportSchema = false
)
abstract class AlphaDatabase : RoomDatabase() {
    abstract fun alphaDao(): AlphaDao
    abstract fun studentDao(): StudentDao

    companion object {
        @Volatile
        private var INSTANCE: AlphaDatabase? = null

        internal val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN attachmentName TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN attachmentMimeType TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN attachmentPath TEXT")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `attachments` (
                        `id` TEXT NOT NULL,
                        `conversationId` TEXT NOT NULL,
                        `userId` TEXT NOT NULL,
                        `fileName` TEXT NOT NULL,
                        `mimeType` TEXT NOT NULL,
                        `localPath` TEXT NOT NULL,
                        `sizeBytes` INTEGER NOT NULL,
                        `isImage` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        internal val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN detectedLanguage TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN translatedContent TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN translationTargetLanguage TEXT")
            }
        }

        internal val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `student_profiles` (
                        `userId` TEXT NOT NULL,
                        `educationLevel` TEXT NOT NULL,
                        `gradeClass` TEXT NOT NULL,
                        `boardOrInstitution` TEXT NOT NULL,
                        `subjectsCsv` TEXT NOT NULL,
                        `preferredLanguage` TEXT NOT NULL,
                        `learningPreferences` TEXT NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`userId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `study_notes` (
                        `id` TEXT NOT NULL,
                        `userId` TEXT NOT NULL,
                        `subject` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `noteType` TEXT NOT NULL,
                        `language` TEXT NOT NULL,
                        `content` TEXT NOT NULL,
                        `sourceSummary` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `flashcards` (
                        `id` TEXT NOT NULL,
                        `userId` TEXT NOT NULL,
                        `subject` TEXT NOT NULL,
                        `frontQuestion` TEXT NOT NULL,
                        `backAnswer` TEXT NOT NULL,
                        `nextReviewAt` INTEGER NOT NULL,
                        `intervalDays` INTEGER NOT NULL,
                        `repetitions` INTEGER NOT NULL,
                        `easeFactor` REAL NOT NULL,
                        `lastReviewedAt` INTEGER,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `study_plan_items` (
                        `id` TEXT NOT NULL,
                        `userId` TEXT NOT NULL,
                        `subject` TEXT NOT NULL,
                        `goalTitle` TEXT NOT NULL,
                        `scheduledDateIso` TEXT NOT NULL,
                        `scheduledTimeLabel` TEXT NOT NULL,
                        `durationMinutes` INTEGER NOT NULL,
                        `examDateIso` TEXT NOT NULL,
                        `isCompleted` INTEGER NOT NULL,
                        `reminderEnabled` INTEGER NOT NULL,
                        `reminderTriggerMillis` INTEGER,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `quiz_results` (
                        `id` TEXT NOT NULL,
                        `userId` TEXT NOT NULL,
                        `subject` TEXT NOT NULL,
                        `topic` TEXT NOT NULL,
                        `difficulty` TEXT NOT NULL,
                        `questionCount` INTEGER NOT NULL,
                        `score` INTEGER NOT NULL,
                        `totalQuestions` INTEGER NOT NULL,
                        `weakAreas` TEXT NOT NULL,
                        `summaryFeedback` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `lesson_progress` (
                        `id` TEXT NOT NULL,
                        `userId` TEXT NOT NULL,
                        `subject` TEXT NOT NULL,
                        `topic` TEXT NOT NULL,
                        `completed` INTEGER NOT NULL,
                        `completedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `student_files` (
                        `id` TEXT NOT NULL,
                        `userId` TEXT NOT NULL,
                        `fileName` TEXT NOT NULL,
                        `mimeType` TEXT NOT NULL,
                        `localPath` TEXT NOT NULL,
                        `sizeBytes` INTEGER NOT NULL,
                        `isImage` INTEGER NOT NULL,
                        `cachedSummary` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        internal val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE student_profiles ADD COLUMN country TEXT NOT NULL DEFAULT 'Pakistan'")
                db.execSQL("ALTER TABLE student_profiles ADD COLUMN regionOrState TEXT NOT NULL DEFAULT 'Khyber Pakhtunkhwa'")
                db.execSQL("ALTER TABLE student_profiles ADD COLUMN curriculum TEXT NOT NULL DEFAULT 'Pakistani Matric & Intermediate'")
                db.execSQL("ALTER TABLE student_profiles ADD COLUMN learningLevel TEXT NOT NULL DEFAULT 'Intermediate / Balanced'")
                db.execSQL("ALTER TABLE student_files ADD COLUMN fileTypeTag TEXT NOT NULL DEFAULT 'STUDY_FILE'")
                db.execSQL("ALTER TABLE student_files ADD COLUMN subject TEXT NOT NULL DEFAULT 'General'")
                db.execSQL("ALTER TABLE student_files ADD COLUMN activeChapterOrPage TEXT NOT NULL DEFAULT ''")
            }
        }

        internal val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `pending_sync_ops` (
                        `id` TEXT NOT NULL,
                        `userId` TEXT NOT NULL,
                        `targetId` TEXT NOT NULL,
                        `opType` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        internal val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN personalityLabel TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN generatedImagePath TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN generatedImagePrompt TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN isAiGeneratedImage INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE messages ADD COLUMN structuredPayloadJson TEXT")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `workspace_files` (
                        `id` TEXT NOT NULL,
                        `userId` TEXT NOT NULL,
                        `projectName` TEXT NOT NULL,
                        `fileName` TEXT NOT NULL,
                        `relativePath` TEXT NOT NULL,
                        `language` TEXT NOT NULL,
                        `category` TEXT NOT NULL,
                        `content` TEXT NOT NULL,
                        `localPath` TEXT NOT NULL,
                        `sizeBytes` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        fun getDatabase(context: Context): AlphaDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AlphaDatabase::class.java,
                    "alpha_ai_database"
                )
                    .addMigrations(
                        MIGRATION_2_3,
                        MIGRATION_3_4,
                        MIGRATION_4_5,
                        MIGRATION_5_6,
                        MIGRATION_6_7,
                        MIGRATION_7_8
                    )
                    .fallbackToDestructiveMigration(true)
                    .build()
                INSTANCE = instance
                instance
            }
        }

        @VisibleForTesting
        internal fun resetInstanceForTesting() {
            synchronized(this) {
                INSTANCE?.close()
                INSTANCE = null
            }
        }
    }
}
