package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ProjectEntity::class,
        ProviderConfigEntity::class,
        AgentSessionEntity::class,
        AgentMessageEntity::class,
        CustomAgentEntity::class,
        McpServerEntity::class,
        SkillEntity::class,
        CheckpointEntity::class,
        SessionCompactionEntity::class
    ],
    version = 8,
    exportSchema = false
)
abstract class CodePilotDatabase : RoomDatabase() {
    abstract fun projectDao(): ProjectDao
    abstract fun providerDao(): ProviderDao
    abstract fun agentSessionDao(): AgentSessionDao
    abstract fun customAgentDao(): CustomAgentDao
    abstract fun mcpServerDao(): McpServerDao
    abstract fun skillDao(): SkillDao
    abstract fun checkpointDao(): CheckpointDao

    companion object {
        @Volatile
        private var instance: CodePilotDatabase? = null

        /**
         * Explicit non-destructive migration from schema v1 -> v2.
         * Ensures newer columns and the checkpoints table exist without ever wiping
         * projects, sessions, providers, MCP servers, or skills.
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                ensureColumn(db, "projects", "stagingPath", "TEXT")
                ensureColumn(db, "projects", "gitBranch", "TEXT")
                ensureColumn(db, "projects", "gitDirtyCount", "INTEGER NOT NULL DEFAULT 0")
                ensureColumn(
                    db,
                    "projects",
                    "excludedDirsCsv",
                    "TEXT NOT NULL DEFAULT 'node_modules,.git,build,dist,.gradle,__pycache__,.next,target'"
                )
                ensureColumn(db, "providers", "secondaryKeyAlias", "TEXT NOT NULL DEFAULT ''")
                ensureColumn(db, "providers", "totalTokensUsed", "INTEGER NOT NULL DEFAULT 0")
                ensureColumn(db, "providers", "totalRequests", "INTEGER NOT NULL DEFAULT 0")
                ensureColumn(db, "mcp_servers", "discoveredToolsJson", "TEXT NOT NULL DEFAULT '[]'")
                ensureColumn(db, "mcp_servers", "discoveredResourcesJson", "TEXT NOT NULL DEFAULT '[]'")
                ensureColumn(db, "mcp_servers", "discoveredPromptsJson", "TEXT NOT NULL DEFAULT '[]'")
                ensureColumn(db, "skills", "sourceLabel", "TEXT NOT NULL DEFAULT 'Local'")
                ensureColumn(db, "skills", "isValid", "INTEGER NOT NULL DEFAULT 1")
                ensureColumn(db, "skills", "validationNotes", "TEXT NOT NULL DEFAULT 'Validated SKILL.md'")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `checkpoints` (
                        `id` TEXT NOT NULL,
                        `projectId` TEXT NOT NULL,
                        `sessionId` TEXT,
                        `label` TEXT NOT NULL,
                        `summary` TEXT NOT NULL,
                        `gitCommitHash` TEXT,
                        `modifiedFilesCsv` TEXT NOT NULL,
                        `snapshotDirPath` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        /**
         * Explicit non-destructive migration from schema v2 -> v3.
         * Adds persisted tool call metadata (including Gemini thoughtSignature) to agent_messages.
         */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                ensureColumn(db, "agent_messages", "toolCallsJson", "TEXT")
                ensureColumn(db, "agent_messages", "toolCallId", "TEXT")
            }
        }

        /**
         * Explicit non-destructive migration from schema v3 -> v4.
         * Adds persisted session compaction summaries so reloaded sessions stay compact.
         */
        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `session_compactions` (
                        `id` TEXT NOT NULL,
                        `sessionId` TEXT NOT NULL,
                        `summaryMarkdown` TEXT NOT NULL,
                        `coveredUntilTimestamp` INTEGER NOT NULL,
                        `compactedMessageCount` INTEGER NOT NULL,
                        `estimatedTokensBefore` INTEGER NOT NULL,
                        `estimatedTokensAfter` INTEGER NOT NULL,
                        `modelId` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_session_compactions_sessionId` ON `session_compactions` (`sessionId`)"
                )
            }
        }

        /**
         * Explicit non-destructive migration from schema v4 -> v5.
         * Adds persisted per-session prompt, cached, output token counters and lastModelId.
         */
        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                ensureColumn(db, "agent_sessions", "promptTokens", "INTEGER NOT NULL DEFAULT 0")
                ensureColumn(db, "agent_sessions", "cachedTokens", "INTEGER NOT NULL DEFAULT 0")
                ensureColumn(db, "agent_sessions", "outputTokens", "INTEGER NOT NULL DEFAULT 0")
                ensureColumn(db, "agent_sessions", "lastModelId", "TEXT NOT NULL DEFAULT ''")
            }
        }

        /**
         * Explicit non-destructive migration from schema v5 -> v6.
         * Adds persisted per-session subagent token counters and subagentModelId for cost visibility.
         */
        val MIGRATION_5_6: Migration = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                ensureColumn(db, "agent_sessions", "subagentPromptTokens", "INTEGER NOT NULL DEFAULT 0")
                ensureColumn(db, "agent_sessions", "subagentCachedTokens", "INTEGER NOT NULL DEFAULT 0")
                ensureColumn(db, "agent_sessions", "subagentOutputTokens", "INTEGER NOT NULL DEFAULT 0")
                ensureColumn(db, "agent_sessions", "subagentModelId", "TEXT NOT NULL DEFAULT ''")
            }
        }

        /**
         * Explicit non-destructive migration from schema v6 -> v7.
         * Adds per-message prompt, cached, and output token columns to agent_messages.
         */
        val MIGRATION_6_7: Migration = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                ensureColumn(db, "agent_messages", "promptTokens", "INTEGER NOT NULL DEFAULT 0")
                ensureColumn(db, "agent_messages", "cachedTokens", "INTEGER NOT NULL DEFAULT 0")
                ensureColumn(db, "agent_messages", "outputTokens", "INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * Explicit non-destructive migration from schema v7 -> v8.
         * Adds WorkManager interruption recovery metadata to agent_sessions.
         */
        val MIGRATION_7_8: Migration = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                ensureColumn(db, "agent_sessions", "recoveryState", "TEXT NOT NULL DEFAULT 'IDLE'")
                ensureColumn(db, "agent_sessions", "recoveryPrompt", "TEXT")
                ensureColumn(db, "agent_sessions", "recoveryUpdatedAt", "INTEGER NOT NULL DEFAULT 0")
                ensureColumn(db, "agent_sessions", "recoveryError", "TEXT")
            }
        }

        private fun ensureColumn(
            db: SupportSQLiteDatabase,
            tableName: String,
            columnName: String,
            columnSpec: String
        ) {
            var tableExists = false
            var columnExists = false
            db.query("PRAGMA table_info(`$tableName`)").use { cursor ->
                val nameIdx = cursor.getColumnIndex("name")
                while (cursor.moveToNext()) {
                    tableExists = true
                    if (nameIdx >= 0 && cursor.getString(nameIdx) == columnName) {
                        columnExists = true
                        break
                    }
                }
            }
            if (tableExists && !columnExists) {
                db.execSQL("ALTER TABLE `$tableName` ADD COLUMN `$columnName` $columnSpec")
            }
        }

        fun getInstance(context: Context): CodePilotDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    CodePilotDatabase::class.java,
                    "codepilot_local.db"
                )
                    .addMigrations(
                        MIGRATION_1_2,
                        MIGRATION_2_3,
                        MIGRATION_3_4,
                        MIGRATION_4_5,
                        MIGRATION_5_6,
                        MIGRATION_6_7,
                        MIGRATION_7_8
                    )
                    .build()
                    .also { instance = it }
            }
        }
    }
}
