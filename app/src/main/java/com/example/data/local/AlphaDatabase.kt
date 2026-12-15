package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [ConversationEntity::class, MessageEntity::class, MemoryEntity::class],
    version = 2,
    exportSchema = false
)
abstract class AlphaDatabase : RoomDatabase() {
    abstract fun alphaDao(): AlphaDao

    companion object {
        @Volatile
        private var INSTANCE: AlphaDatabase? = null

        fun getDatabase(context: Context): AlphaDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AlphaDatabase::class.java,
                    "alpha_ai_database"
                )
                .fallbackToDestructiveMigration()
                .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
