package com.mobileagent.core.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        SessionEntity::class,
        MessageEntity::class,
        ExecutionRunEntity::class,
        ExecutionStepEntity::class,
        McpServerEntity::class,
        McpToolEntity::class,
        ModelProfileEntity::class,
        MemoryEntryEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class MobileAgentDatabase : RoomDatabase() {
    abstract fun sessionDao(): SessionDao
    abstract fun messageDao(): MessageDao
    abstract fun executionRunDao(): ExecutionRunDao
    abstract fun executionStepDao(): ExecutionStepDao
    abstract fun mcpServerDao(): McpServerDao
    abstract fun mcpToolDao(): McpToolDao
    abstract fun modelProfileDao(): ModelProfileDao
    abstract fun memoryEntryDao(): MemoryEntryDao

    companion object {
        const val DATABASE_NAME = "mobile_agent.db"

        fun create(context: Context): MobileAgentDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                MobileAgentDatabase::class.java,
                DATABASE_NAME,
            )
                .fallbackToDestructiveMigration()
                .build()
    }
}
