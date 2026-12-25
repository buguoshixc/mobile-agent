package com.mobileagent.core.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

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
        SkillEntity::class,
    ],
    version = 2,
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
    abstract fun skillDao(): SkillDao

    companion object {
        const val DATABASE_NAME = "mobile_agent.db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `skills` (
                        `id` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `description` TEXT NOT NULL,
                        `triggerKeywordsJson` TEXT NOT NULL,
                        `packageNamesJson` TEXT NOT NULL,
                        `instructionsMarkdown` TEXT NOT NULL,
                        `mcpToolsJson` TEXT NOT NULL,
                        `macroPlanJson` TEXT,
                        `enabled` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent(),
                )
            }
        }

        fun create(context: Context): MobileAgentDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                MobileAgentDatabase::class.java,
                DATABASE_NAME,
            )
                .addMigrations(MIGRATION_1_2)
                .fallbackToDestructiveMigration()
                .build()
    }
}
