package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AlphaDatabase
import com.example.data.network.RealTimeSearchService
import com.example.data.network.SecureCodeSandboxService
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoomAndServiceVerificationTest {

    private lateinit var context: Context
    private val testDbName = "migration_verify_db"

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        AlphaDatabase.resetInstanceForTesting()
        context.deleteDatabase(testDbName)
    }

    @After
    fun tearDown() {
        AlphaDatabase.resetInstanceForTesting()
        context.deleteDatabase(testDbName)
    }

    @Test
    fun roomMigrationsFromV2ThroughV7PreserveDataAndMatchSchema() = runBlocking {
        // Create a version-2 SQLite schema before opening Room at version 7
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(testDbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(2) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `conversations` (
                            `id` TEXT NOT NULL,
                            `userId` TEXT NOT NULL,
                            `title` TEXT NOT NULL,
                            `isDeleted` INTEGER NOT NULL,
                            `deletedAt` INTEGER,
                            `createdAt` INTEGER NOT NULL,
                            `updatedAt` INTEGER NOT NULL,
                            PRIMARY KEY(`id`)
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `messages` (
                            `id` TEXT NOT NULL,
                            `conversationId` TEXT NOT NULL,
                            `userId` TEXT NOT NULL,
                            `role` TEXT NOT NULL,
                            `content` TEXT NOT NULL,
                            `hasCreatorPhoto` INTEGER NOT NULL,
                            `timestamp` INTEGER NOT NULL,
                            PRIMARY KEY(`id`)
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `memories` (
                            `id` TEXT NOT NULL,
                            `userId` TEXT NOT NULL,
                            `key` TEXT NOT NULL,
                            `category` TEXT NOT NULL,
                            `content` TEXT NOT NULL,
                            `isDeleted` INTEGER NOT NULL,
                            `deletedAt` INTEGER,
                            `createdAt` INTEGER NOT NULL,
                            `updatedAt` INTEGER NOT NULL,
                            PRIMARY KEY(`id`)
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        "INSERT INTO conversations VALUES ('c_v2', 'local_user_1', 'Legacy Chat', 0, NULL, 1000, 1000)"
                    )
                    db.execSQL(
                        "INSERT INTO messages VALUES ('m_v2', 'c_v2', 'local_user_1', 'user', 'Hello from v2', 0, 1000)"
                    )
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
            })
            .build()

        FrameworkSQLiteOpenHelperFactory().create(config).use { helper ->
            helper.writableDatabase.close()
        }

        val migratedDb = Room.databaseBuilder(context, AlphaDatabase::class.java, testDbName)
            .addMigrations(
                AlphaDatabase.MIGRATION_2_3,
                AlphaDatabase.MIGRATION_3_4,
                AlphaDatabase.MIGRATION_4_5,
                AlphaDatabase.MIGRATION_5_6,
                AlphaDatabase.MIGRATION_6_7,
                AlphaDatabase.MIGRATION_7_8
            )
            .allowMainThreadQueries()
            .build()

        try {
            val conversations = migratedDb.alphaDao().getAllConversations("local_user_1").first()
            assertEquals(1, conversations.size)
            assertEquals("Legacy Chat", conversations[0].title)

            val messages = migratedDb.alphaDao().getMessagesForConversation("c_v2").first()
            assertEquals(1, messages.size)
            assertEquals("Hello from v2", messages[0].content)

            val syncOps = migratedDb.alphaDao().getPendingSyncOpsOnce("local_user_1")
            assertTrue(syncOps.isEmpty())

            val workspaceFiles = migratedDb.alphaDao().getWorkspaceFilesOnce("local_user_1")
            assertTrue(workspaceFiles.isEmpty())
        } finally {
            migratedDb.close()
        }
    }

    @Test
    fun singletonGetDatabaseInitializesAndReadsCleanly() = runBlocking {
        val db = AlphaDatabase.getDatabase(context)
        assertNotNull(db.alphaDao())
        assertNotNull(db.studentDao())
        val conversations = db.alphaDao().getAllConversations("local_user_1").first()
        assertNotNull(conversations)
    }

    @Test
    fun searchAndCodeSandboxValidateBlankInputsDeterministically() = runBlocking {
        val emptySearch = RealTimeSearchService.searchWeb("   ")
        assertTrue(emptySearch.isSuccess)
        assertTrue(emptySearch.getOrThrow().isEmpty())

        val emptyCode = SecureCodeSandboxService.executeCode("python", "   ")
        assertTrue(emptyCode.isSuccess)
        val execResult = emptyCode.getOrThrow()
        assertFalse(execResult.isExecuted)
        assertEquals(-1, execResult.exitCode)
        assertEquals("Code is empty.", execResult.error)
    }
}
