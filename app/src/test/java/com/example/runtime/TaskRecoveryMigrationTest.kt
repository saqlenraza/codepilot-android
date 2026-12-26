package com.example.runtime

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AgentSessionEntity
import com.example.data.local.CodePilotDatabase
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TaskRecoveryMigrationTest {

    @Test
    fun migration7To8_addsRecoveryColumnsWithoutDataLoss() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_7_8_test.db"
        context.deleteDatabase(dbName)

        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(7) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE IF NOT EXISTS `agent_sessions` (
                                `id` TEXT NOT NULL,
                                `projectId` TEXT NOT NULL,
                                `title` TEXT NOT NULL,
                                `agentId` TEXT NOT NULL,
                                `approvalMode` TEXT NOT NULL,
                                `reasoningEffort` TEXT NOT NULL,
                                `createdAt` INTEGER NOT NULL,
                                `updatedAt` INTEGER NOT NULL,
                                `promptTokens` INTEGER NOT NULL,
                                `cachedTokens` INTEGER NOT NULL,
                                `outputTokens` INTEGER NOT NULL,
                                `lastModelId` TEXT NOT NULL,
                                `subagentPromptTokens` INTEGER NOT NULL,
                                `subagentCachedTokens` INTEGER NOT NULL,
                                `subagentOutputTokens` INTEGER NOT NULL,
                                `subagentModelId` TEXT NOT NULL,
                                PRIMARY KEY(`id`)
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            "INSERT INTO `agent_sessions` VALUES ('sess_1','proj_1','Build UI','agent_default','ASK','AUTO',100,200,30,10,20,'gemini',0,0,0,'')"
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )

        val sqliteDb = helper.writableDatabase
        CodePilotDatabase.MIGRATION_7_8.migrate(sqliteDb)

        sqliteDb.query("SELECT id, title, recoveryState, recoveryPrompt, recoveryUpdatedAt, recoveryError FROM agent_sessions").use { c ->
            assertEquals(1, c.count)
            c.moveToFirst()
            assertEquals("sess_1", c.getString(0))
            assertEquals("Build UI", c.getString(1))
            assertEquals("IDLE", c.getString(2))
            assertNull(c.getString(3))
            assertEquals(0L, c.getLong(4))
            assertNull(c.getString(5))
        }
        helper.close()
        context.deleteDatabase(dbName)
    }

    @Test
    fun reconcileOrphanedSessions_marksOnlyInactiveRunningSessionsInterrupted() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, CodePilotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.agentSessionDao()
            dao.upsertSession(
                AgentSessionEntity(
                    id = "s_orphan",
                    projectId = "proj_killed",
                    title = "Orphan",
                    agentId = "agent_default",
                    approvalMode = "ASK",
                    reasoningEffort = "AUTO",
                    createdAt = 1L,
                    updatedAt = 2L,
                    recoveryState = TaskRecoveryWorker.RECOVERY_RUNNING,
                    recoveryPrompt = "Finish dashboard"
                )
            )
            dao.upsertSession(
                AgentSessionEntity(
                    id = "s_active",
                    projectId = "proj_live",
                    title = "Live",
                    agentId = "agent_default",
                    approvalMode = "ASK",
                    reasoningEffort = "AUTO",
                    createdAt = 1L,
                    updatedAt = 2L,
                    recoveryState = TaskRecoveryWorker.RECOVERY_RUNNING,
                    recoveryPrompt = "Still running"
                )
            )

            val marked = TaskRecoveryWorker.reconcileOrphanedSessions(
                db = db,
                activeProjectIds = setOf("proj_live")
            )
            assertEquals(1, marked)
            assertEquals(TaskRecoveryWorker.RECOVERY_INTERRUPTED, dao.getSession("s_orphan")?.recoveryState)
            assertEquals("Finish dashboard", dao.getSession("s_orphan")?.recoveryPrompt)
            assertEquals(TaskRecoveryWorker.RECOVERY_RUNNING, dao.getSession("s_active")?.recoveryState)
        } finally {
            db.close()
        }
    }
}
