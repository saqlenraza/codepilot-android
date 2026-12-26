package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ProjectDao {
    @Query("SELECT * FROM projects ORDER BY lastOpenedAt DESC")
    fun observeAll(): Flow<List<ProjectEntity>>

    @Query("SELECT * FROM projects WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ProjectEntity?

    @Query("SELECT * FROM projects WHERE locationUriOrPath = :location LIMIT 1")
    suspend fun getByLocation(location: String): ProjectEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(project: ProjectEntity)

    @Query("UPDATE projects SET displayName = :newName WHERE id = :id")
    suspend fun rename(id: String, newName: String)

    @Query("UPDATE projects SET lastOpenedAt = :timestamp, gitBranch = :branch, gitDirtyCount = :dirtyCount WHERE id = :id")
    suspend fun updateMetadata(id: String, timestamp: Long, branch: String?, dirtyCount: Int)

    @Query("DELETE FROM projects WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM projects")
    suspend fun deleteAll()
}

@Dao
interface ProviderDao {
    @Query("SELECT * FROM providers ORDER BY priorityOrder ASC, name ASC")
    fun observeAll(): Flow<List<ProviderConfigEntity>>

    @Query("SELECT * FROM providers ORDER BY priorityOrder ASC, name ASC")
    suspend fun getAll(): List<ProviderConfigEntity>

    @Query("SELECT * FROM providers WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ProviderConfigEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(provider: ProviderConfigEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(providers: List<ProviderConfigEntity>)

    @Query("UPDATE providers SET totalTokensUsed = totalTokensUsed + :tokens, totalRequests = totalRequests + 1 WHERE id = :id")
    suspend fun recordUsage(id: String, tokens: Long)

    @Query("DELETE FROM providers WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM providers")
    suspend fun deleteAll()
}

@Dao
interface AgentSessionDao {
    @Query("SELECT * FROM agent_sessions ORDER BY updatedAt DESC")
    fun observeAllSessions(): Flow<List<AgentSessionEntity>>

    @Query("SELECT * FROM agent_sessions WHERE projectId = :projectId ORDER BY updatedAt DESC")
    fun observeByProject(projectId: String): Flow<List<AgentSessionEntity>>

    @Query("SELECT * FROM agent_sessions WHERE id = :id LIMIT 1")
    suspend fun getSession(id: String): AgentSessionEntity?

    @Query("SELECT * FROM agent_sessions WHERE id = :id LIMIT 1")
    fun observeSession(id: String): Flow<AgentSessionEntity?>

    @Query(
        "UPDATE agent_sessions SET " +
            "promptTokens = promptTokens + :promptTokens, " +
            "cachedTokens = cachedTokens + :cachedTokens, " +
            "outputTokens = outputTokens + :outputTokens, " +
            "lastModelId = CASE WHEN :modelId != '' THEN :modelId ELSE lastModelId END, " +
            "updatedAt = :updatedAt " +
            "WHERE id = :sessionId"
    )
    suspend fun recordSessionUsage(
        sessionId: String,
        promptTokens: Long,
        cachedTokens: Long,
        outputTokens: Long,
        modelId: String,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE agent_sessions SET " +
            "subagentPromptTokens = subagentPromptTokens + :promptTokens, " +
            "subagentCachedTokens = subagentCachedTokens + :cachedTokens, " +
            "subagentOutputTokens = subagentOutputTokens + :outputTokens, " +
            "subagentModelId = CASE WHEN :modelId != '' THEN :modelId ELSE subagentModelId END, " +
            "updatedAt = :updatedAt " +
            "WHERE id = :sessionId"
    )
    suspend fun recordSubagentUsage(
        sessionId: String,
        promptTokens: Long,
        cachedTokens: Long,
        outputTokens: Long,
        modelId: String,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSession(session: AgentSessionEntity)

    @Query(
        "UPDATE agent_sessions SET " +
            "recoveryState = :state, " +
            "recoveryPrompt = :prompt, " +
            "recoveryError = :error, " +
            "recoveryUpdatedAt = :updatedAt " +
            "WHERE id = :sessionId"
    )
    suspend fun updateRecoveryState(
        sessionId: String,
        state: String,
        prompt: String?,
        error: String?,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("SELECT * FROM agent_sessions WHERE recoveryState = :state ORDER BY recoveryUpdatedAt DESC")
    suspend fun getSessionsByRecoveryState(state: String): List<AgentSessionEntity>

    @Query("DELETE FROM agent_sessions WHERE id = :id")
    suspend fun deleteSession(id: String)

    @Query("SELECT * FROM agent_messages WHERE sessionId = :sessionId ORDER BY timestamp ASC")
    fun observeMessages(sessionId: String): Flow<List<AgentMessageEntity>>

    @Query("SELECT * FROM agent_messages WHERE sessionId = :sessionId ORDER BY timestamp ASC")
    suspend fun getMessages(sessionId: String): List<AgentMessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: AgentMessageEntity)

    @Query("DELETE FROM agent_messages WHERE sessionId = :sessionId")
    suspend fun deleteMessagesForSession(sessionId: String)

    @Query("DELETE FROM agent_messages WHERE sessionId = :sessionId AND timestamp >= :fromTimestamp")
    suspend fun deleteMessagesFrom(sessionId: String, fromTimestamp: Long)

    @Query("DELETE FROM agent_messages")
    suspend fun deleteAllMessages()

    @Query("DELETE FROM agent_sessions")
    suspend fun deleteAllSessions()

    @Query("SELECT * FROM session_compactions WHERE sessionId = :sessionId ORDER BY createdAt DESC LIMIT 1")
    suspend fun getLatestCompaction(sessionId: String): SessionCompactionEntity?

    @Query("SELECT * FROM session_compactions WHERE sessionId = :sessionId ORDER BY createdAt DESC LIMIT 1")
    fun observeLatestCompaction(sessionId: String): Flow<SessionCompactionEntity?>

    @Query("SELECT * FROM session_compactions WHERE sessionId = :sessionId ORDER BY createdAt ASC")
    suspend fun getCompactions(sessionId: String): List<SessionCompactionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCompaction(compaction: SessionCompactionEntity)

    @Query("DELETE FROM session_compactions WHERE sessionId = :sessionId")
    suspend fun deleteCompactionsForSession(sessionId: String)

    @Query("DELETE FROM session_compactions WHERE sessionId = :sessionId AND coveredUntilTimestamp >= :fromTimestamp")
    suspend fun deleteCompactionsAfter(sessionId: String, fromTimestamp: Long)

    @Query("DELETE FROM agent_messages WHERE sessionId IN (SELECT id FROM agent_sessions WHERE projectId = :projectId)")
    suspend fun deleteMessagesByProject(projectId: String)

    @Query("DELETE FROM session_compactions WHERE sessionId IN (SELECT id FROM agent_sessions WHERE projectId = :projectId)")
    suspend fun deleteCompactionsByProject(projectId: String)

    @Query("DELETE FROM agent_sessions WHERE projectId = :projectId")
    suspend fun deleteSessionsByProject(projectId: String)

    @Query("DELETE FROM session_compactions")
    suspend fun deleteAllCompactions()
}


@Dao
interface CustomAgentDao {
    @Query("SELECT * FROM custom_agents ORDER BY isBuiltIn DESC, name ASC")
    fun observeAll(): Flow<List<CustomAgentEntity>>

    @Query("SELECT * FROM custom_agents ORDER BY isBuiltIn DESC, name ASC")
    suspend fun getAll(): List<CustomAgentEntity>

    @Query("SELECT * FROM custom_agents WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): CustomAgentEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(agent: CustomAgentEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(agents: List<CustomAgentEntity>)

    @Query("UPDATE custom_agents SET isEnabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: String, enabled: Boolean)

    @Query("DELETE FROM custom_agents WHERE id = :id AND isBuiltIn = 0")
    suspend fun deleteCustom(id: String)

    @Query("DELETE FROM custom_agents")
    suspend fun deleteAll()
}

@Dao
interface McpServerDao {
    @Query("SELECT * FROM mcp_servers ORDER BY name ASC")
    fun observeAll(): Flow<List<McpServerEntity>>

    @Query("SELECT * FROM mcp_servers ORDER BY name ASC")
    suspend fun getAll(): List<McpServerEntity>

    @Query("SELECT * FROM mcp_servers WHERE isEnabled = 1 ORDER BY name ASC")
    suspend fun getEnabled(): List<McpServerEntity>

    @Query("SELECT * FROM mcp_servers WHERE id IN (:ids)")
    suspend fun getByIds(ids: List<String>): List<McpServerEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(server: McpServerEntity)

    @Query("UPDATE mcp_servers SET isEnabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: String, enabled: Boolean)

    @Query("UPDATE mcp_servers SET isEnabled = 0")
    suspend fun disableAll()

    @Query("DELETE FROM mcp_servers WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM mcp_servers")
    suspend fun deleteAll()
}

@Dao
interface SkillDao {
    @Query("SELECT * FROM skills ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<SkillEntity>>

    @Query("SELECT * FROM skills ORDER BY updatedAt DESC")
    suspend fun getAll(): List<SkillEntity>

    @Query("SELECT * FROM skills WHERE isEnabled = 1 AND isValid = 1 AND (scope = 'GLOBAL' OR projectId = :projectId)")
    suspend fun getActiveSkills(projectId: String?): List<SkillEntity>

    @Query("SELECT * FROM skills WHERE id IN (:ids)")
    suspend fun getByIds(ids: List<String>): List<SkillEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(skill: SkillEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(skills: List<SkillEntity>)

    @Query("UPDATE skills SET isEnabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: String, enabled: Boolean)

    @Query("UPDATE skills SET isEnabled = 0")
    suspend fun disableAll()

    @Query("DELETE FROM skills WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM skills")
    suspend fun deleteAll()
}

@Dao
interface CheckpointDao {
    @Query("SELECT * FROM checkpoints ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<CheckpointEntity>>

    @Query("SELECT * FROM checkpoints WHERE projectId = :projectId ORDER BY createdAt DESC")
    fun observeByProject(projectId: String): Flow<List<CheckpointEntity>>

    @Query("SELECT * FROM checkpoints WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): CheckpointEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(checkpoint: CheckpointEntity)

    @Query("SELECT * FROM checkpoints WHERE projectId = :projectId ORDER BY createdAt DESC")
    suspend fun getByProject(projectId: String): List<CheckpointEntity>

    @Query("DELETE FROM checkpoints WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM checkpoints WHERE projectId = :projectId")
    suspend fun deleteByProject(projectId: String)

    @Query("DELETE FROM checkpoints")
    suspend fun deleteAll()
}


