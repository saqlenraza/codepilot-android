package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "projects")
data class ProjectEntity(
    @PrimaryKey val id: String,
    val displayName: String,
    val accessMode: String, // LOCAL_PATH, SAF_URI, APP_LOCAL
    val locationUriOrPath: String,
    val stagingPath: String? = null,
    val projectType: String = "Generic",
    val lastOpenedAt: Long = System.currentTimeMillis(),
    val gitBranch: String? = null,
    val gitDirtyCount: Int = 0,
    val excludedDirsCsv: String = "node_modules,.git,build,dist,.gradle,__pycache__,.next,target"
)

@Entity(tableName = "providers")
data class ProviderConfigEntity(
    @PrimaryKey val id: String,
    val name: String,
    val providerType: String, // ANTHROPIC, OPENAI, GEMINI, MISTRAL, DEEPSEEK, OPENROUTER, GROQ, TOGETHER, FIREWORKS, OLLAMA, LM_STUDIO, CUSTOM
    val baseUrl: String,
    val endpointPath: String,
    val modelId: String,
    val authType: String, // BEARER, X_API_KEY, GEMINI_KEY, NONE
    val customHeadersJson: String = "{}",
    val timeoutSeconds: Int = 60,
    val maxRetries: Int = 2,
    val priorityOrder: Int = 0,
    val isEnabled: Boolean = true,
    val supportsTools: Boolean = true,
    val supportsReasoning: Boolean = false,
    val supportsVision: Boolean = false,
    val supportsStreaming: Boolean = true,
    val contextLength: Int = 128000,
    val keyAlias: String = "",
    val secondaryKeyAlias: String = "",
    val totalTokensUsed: Long = 0L,
    val totalRequests: Int = 0
)

@Entity(tableName = "agent_sessions")
data class AgentSessionEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val title: String,
    val agentId: String,
    val approvalMode: String, // PLAN, ASK, AUTO_EDIT, FULL_ACCESS
    val reasoningEffort: String, // LOW, MEDIUM, HIGH, AUTO
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val promptTokens: Long = 0L,
    val cachedTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val lastModelId: String = "",
    val subagentPromptTokens: Long = 0L,
    val subagentCachedTokens: Long = 0L,
    val subagentOutputTokens: Long = 0L,
    val subagentModelId: String = "",
    val recoveryState: String = "IDLE", // IDLE, RUNNING, INTERRUPTED
    val recoveryPrompt: String? = null,
    val recoveryUpdatedAt: Long = 0L,
    val recoveryError: String? = null
)

@Entity(tableName = "agent_messages")
data class AgentMessageEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val role: String, // USER, ASSISTANT, TOOL, SYSTEM, FALLBACK_NOTICE
    val content: String,
    val toolName: String? = null,
    val toolArgsJson: String? = null,
    val toolResultSummary: String? = null,
    val diffPreview: String? = null,
    val providerUsed: String? = null,
    val modelUsed: String? = null,
    val tokenCount: Int = 0,
    val promptTokens: Int = 0,
    val cachedTokens: Int = 0,
    val outputTokens: Int = 0,
    val timestamp: Long = System.currentTimeMillis(),
    val toolCallsJson: String? = null,
    val toolCallId: String? = null
)


@Entity(tableName = "custom_agents")
data class CustomAgentEntity(
    @PrimaryKey val id: String,
    val name: String,
    val roleType: String, // PLANNER, DEVELOPER, TESTER, REVIEWER, DEBUGGER, RESEARCHER, CUSTOM
    val description: String,
    val systemInstructions: String,
    val preferredProviderId: String? = null,
    val preferredModelId: String? = null,
    val reasoningEffort: String = "AUTO",
    val allowedToolsCsv: String = "list_files,read_file,write_file,patch_file,search_files,run_command,git_status,git_diff,mcp_call",
    val attachedSkillIdsCsv: String = "",
    val attachedMcpIdsCsv: String = "",
    val isBuiltIn: Boolean = false,
    val isEnabled: Boolean = true
)

@Entity(tableName = "mcp_servers")
data class McpServerEntity(
    @PrimaryKey val id: String,
    val name: String,
    val transport: String, // STREAMABLE_HTTP, STDIO
    val endpointOrCommand: String,
    val envJson: String = "{}",
    val authHeaderName: String = "Authorization",
    val authKeyAlias: String = "",
    val isEnabled: Boolean = false,
    val status: String = "DISCONNECTED", // CONNECTED, DISCONNECTED, ERROR
    val lastError: String? = null,
    val discoveredToolsJson: String = "[]",
    val discoveredResourcesJson: String = "[]",
    val discoveredPromptsJson: String = "[]"
)

@Entity(tableName = "skills")
data class SkillEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String,
    val scope: String, // GLOBAL, PROJECT
    val projectId: String? = null,
    val sourceLabel: String = "Local",
    val markdownContent: String,
    val isValid: Boolean = true,
    val validationNotes: String = "Validated SKILL.md",
    val isEnabled: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "checkpoints")
data class CheckpointEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val sessionId: String? = null,
    val label: String,
    val summary: String,
    val gitCommitHash: String? = null,
    val modifiedFilesCsv: String = "",
    val snapshotDirPath: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "session_compactions",
    indices = [androidx.room.Index(value = ["sessionId"])]
)
data class SessionCompactionEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val summaryMarkdown: String,
    val coveredUntilTimestamp: Long,
    val compactedMessageCount: Int,
    val estimatedTokensBefore: Int,
    val estimatedTokensAfter: Int,
    val modelId: String,
    val createdAt: Long = System.currentTimeMillis()
)



