package com.example.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.ui.theme.AccentPalette
import com.example.ui.theme.ThemeMode
import org.json.JSONObject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "codepilot_settings")

enum class ApprovalMode(val label: String, val summary: String) {
    PLAN("Plan", "Read-only sandbox. Blocks writes, deletes, commands, Git, and web fetch."),
    ASK("Ask", "Prompts before file writes, commands, and once per domain for web fetch."),
    AUTO_EDIT("Auto Edit", "Auto-approves edits inside the project only; prompts for commands and external actions."),
    FULL_ACCESS("Full Access", "Broad execution without prompts (requires confirmation). App private files remain protected.")
}

enum class ReasoningEffort(val label: String) {
    AUTO("Auto"),
    LOW("Low"),
    MEDIUM("Medium"),
    HIGH("High")
}

data class GranularPermissions(
    val allowFileRead: Boolean = true,
    val allowFileWrite: Boolean = true,
    val allowFileDelete: Boolean = true,
    val allowTerminal: Boolean = true,
    val allowPackageInstall: Boolean = true,
    val allowNetwork: Boolean = true,
    val allowGit: Boolean = true,
    val allowExternalFolders: Boolean = false,
    val allowMcpTools: Boolean = true
)

data class SmartRoutingConfig(
    val autoRoutingEnabled: Boolean = true,
    val fallbackEnabled: Boolean = true,
    val planningProviderId: String = "",
    val codingProviderId: String = "",
    val debuggingProviderId: String = "",
    val reviewingProviderId: String = "",
    val quickTaskProviderId: String = ""
)

data class ModelPriceEntry(
    val inputPerMillionUsd: Double,
    val cachedInputPerMillionUsd: Double,
    val outputPerMillionUsd: Double
)

data class PermissionRulesConfig(
    val allowCommandPatterns: List<String> = emptyList(),
    val denyCommandPatterns: List<String> = DEFAULT_DENY_PATTERNS,
    val projectAllowedCapabilities: Map<String, Set<String>> = emptyMap(),
    val allowedWebDomains: Set<String> = emptySet()
) {
    companion object {
        val DEFAULT_DENY_PATTERNS: List<String> = listOf(
            "rm -rf /",
            "rm -rf ~",
            "rm -rf ..",
            "rm -rf /storage",
            "rm -rf /sdcard",
            "rm -rf /data",
            "write_outside_project",
            "read_app_private_files"
        )
    }
}

data class AppPreferences(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val accentPalette: AccentPalette = AccentPalette.CARBON_AMBER,
    val approvalMode: ApprovalMode = ApprovalMode.ASK,
    val allowAllPermissions: Boolean = false,
    val reasoningEffort: ReasoningEffort = ReasoningEffort.AUTO,
    val permissions: GranularPermissions = GranularPermissions(),
    val permissionRules: PermissionRulesConfig = PermissionRulesConfig(),
    val routing: SmartRoutingConfig = SmartRoutingConfig(),
    val showHiddenFiles: Boolean = false,
    val voiceAnnouncementsEnabled: Boolean = true,
    val backgroundExecutionEnabled: Boolean = true,
    val voiceMuted: Boolean = false,
    val notificationsEnabled: Boolean = true,
    val parallelSubagentsEnabled: Boolean = false,
    val autoCheckpointBeforeEdits: Boolean = true,
    val autoVerifyEdits: Boolean = true,
    val autoCompactContext: Boolean = true,
    val compactPromptModeEnabled: Boolean = false,
    val defaultContextBudgetTokens: Int = 128_000,
    val modelContextBudgets: Map<String, Int> = emptyMap(),
    val toolOutputMaxTokens: Int = 8_000,
    val progressNotesEnabled: Boolean = true,
    val promptCachingEnabled: Boolean = true,
    val modelPriceTable: Map<String, ModelPriceEntry> = emptyMap(),
    val taskTokenBudget: Int = 0, // 0 = unlimited/off; warn at 80%, stop at 100%
    val subagentsEnabled: Boolean = false,
    val helperModelId: String = "", // Empty = use active main model
    val autoReviewEnabled: Boolean = false,
    val bigTaskModeEnabled: Boolean = false,
    val hooksEnabled: Boolean = false,
    val approvedProjectHooksHashes: Map<String, String> = emptyMap(),
    val repoMapEnabled: Boolean = true,
    val repoMapMaxTokens: Int = 1_024,
    val webFetchEnabled: Boolean = true,
    val defaultExclusions: String = "node_modules,.git,build,dist,.gradle,__pycache__,.next,target",
    val developerModeEnabled: Boolean = false,
    val hasCompletedOnboarding: Boolean = false
)

class PreferencesRepository(private val context: Context) {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val ACCENT = stringPreferencesKey("accent_palette")
        val APPROVAL_MODE = stringPreferencesKey("approval_mode")
        val ALLOW_ALL_PERMISSIONS = booleanPreferencesKey("allow_all_permissions")
        val REASONING = stringPreferencesKey("reasoning_effort")
        val ALLOW_FILE_READ = booleanPreferencesKey("perm_file_read")
        val ALLOW_FILE_WRITE = booleanPreferencesKey("perm_file_write")
        val ALLOW_FILE_DELETE = booleanPreferencesKey("perm_file_delete")
        val ALLOW_TERMINAL = booleanPreferencesKey("perm_terminal")
        val ALLOW_PKG_INSTALL = booleanPreferencesKey("perm_pkg_install")
        val ALLOW_NETWORK = booleanPreferencesKey("perm_network")
        val ALLOW_GIT = booleanPreferencesKey("perm_git")
        val ALLOW_EXTERNAL = booleanPreferencesKey("perm_external")
        val ALLOW_MCP = booleanPreferencesKey("perm_mcp")
        val AUTO_ROUTING = booleanPreferencesKey("auto_routing")
        val FALLBACK_ENABLED = booleanPreferencesKey("fallback_enabled")
        val ROUTE_PLANNING = stringPreferencesKey("route_planning")
        val ROUTE_CODING = stringPreferencesKey("route_coding")
        val ROUTE_DEBUGGING = stringPreferencesKey("route_debugging")
        val ROUTE_REVIEWING = stringPreferencesKey("route_reviewing")
        val ROUTE_QUICK = stringPreferencesKey("route_quick")
        val SHOW_HIDDEN = booleanPreferencesKey("show_hidden_files")
        val VOICE_TTS = booleanPreferencesKey("voice_tts")
        val BACKGROUND_EXECUTION = booleanPreferencesKey("background_execution")
        val VOICE_MUTED = booleanPreferencesKey("voice_muted")
        val NOTIFICATIONS = booleanPreferencesKey("notifications_enabled")
        val PARALLEL_AGENTS = booleanPreferencesKey("parallel_agents")
        val AUTO_CHECKPOINT = booleanPreferencesKey("auto_checkpoint")
        val AUTO_VERIFY_EDITS = booleanPreferencesKey("auto_verify_edits")
        val AUTO_COMPACT_CONTEXT = booleanPreferencesKey("auto_compact_context")
        val COMPACT_PROMPT_MODE = booleanPreferencesKey("compact_prompt_mode")
        val DEFAULT_CONTEXT_BUDGET_TOKENS = intPreferencesKey("default_context_budget_tokens")
        val MODEL_CONTEXT_BUDGETS_JSON = stringPreferencesKey("model_context_budgets_json")
        val TOOL_OUTPUT_MAX_TOKENS = intPreferencesKey("tool_output_max_tokens")
        val PROGRESS_NOTES_ENABLED = booleanPreferencesKey("progress_notes_enabled")
        val PROMPT_CACHING_ENABLED = booleanPreferencesKey("prompt_caching_enabled")
        val MODEL_PRICE_TABLE_JSON = stringPreferencesKey("model_price_table_json")
        val TASK_TOKEN_BUDGET = intPreferencesKey("task_token_budget")
        val SUBAGENTS_ENABLED = booleanPreferencesKey("subagents_enabled")
        val HELPER_MODEL_ID = stringPreferencesKey("helper_model_id")
        val AUTO_REVIEW_ENABLED = booleanPreferencesKey("auto_review_enabled")
        val BIG_TASK_MODE_ENABLED = booleanPreferencesKey("big_task_mode_enabled")
        val ALLOW_CMD_PATTERNS_JSON = stringPreferencesKey("allow_cmd_patterns_json")
        val DENY_CMD_PATTERNS_JSON = stringPreferencesKey("deny_cmd_patterns_json")
        val PROJECT_ALLOWED_CAPS_JSON = stringPreferencesKey("project_allowed_caps_json")
        val ALLOWED_WEB_DOMAINS_JSON = stringPreferencesKey("allowed_web_domains_json")
        val HOOKS_ENABLED = booleanPreferencesKey("hooks_enabled")
        val APPROVED_PROJECT_HOOKS_HASHES_JSON = stringPreferencesKey("approved_project_hooks_hashes_json")
        val REPO_MAP_ENABLED = booleanPreferencesKey("repo_map_enabled")
        val REPO_MAP_MAX_TOKENS = intPreferencesKey("repo_map_max_tokens")
        val WEB_FETCH_ENABLED = booleanPreferencesKey("web_fetch_enabled")
        val DEFAULT_EXCLUSIONS = stringPreferencesKey("default_exclusions")
        val DEFAULT_OFF_TOOLS_MIGRATED_V1 = booleanPreferencesKey("default_off_tools_migrated_v1")
        val DEVELOPER_MODE = booleanPreferencesKey("developer_mode")
        val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
    }

    val preferencesFlow: Flow<AppPreferences> = context.dataStore.data.map { p ->
        AppPreferences(
            themeMode = runCatching { ThemeMode.valueOf(p[Keys.THEME_MODE] ?: "") }.getOrDefault(ThemeMode.DARK),
            accentPalette = runCatching { AccentPalette.valueOf(p[Keys.ACCENT] ?: "") }.getOrDefault(AccentPalette.CARBON_AMBER),
            approvalMode = runCatching { ApprovalMode.valueOf(p[Keys.APPROVAL_MODE] ?: "") }.getOrDefault(ApprovalMode.ASK),
            allowAllPermissions = p[Keys.ALLOW_ALL_PERMISSIONS] ?: false,
            reasoningEffort = runCatching { ReasoningEffort.valueOf(p[Keys.REASONING] ?: "") }.getOrDefault(ReasoningEffort.AUTO),
            permissions = GranularPermissions(
                allowFileRead = p[Keys.ALLOW_FILE_READ] ?: true,
                allowFileWrite = p[Keys.ALLOW_FILE_WRITE] ?: true,
                allowFileDelete = p[Keys.ALLOW_FILE_DELETE] ?: true,
                allowTerminal = p[Keys.ALLOW_TERMINAL] ?: true,
                allowPackageInstall = p[Keys.ALLOW_PKG_INSTALL] ?: true,
                allowNetwork = p[Keys.ALLOW_NETWORK] ?: true,
                allowGit = p[Keys.ALLOW_GIT] ?: true,
                allowExternalFolders = p[Keys.ALLOW_EXTERNAL] ?: false,
                allowMcpTools = p[Keys.ALLOW_MCP] ?: true
            ),
            permissionRules = PermissionRulesConfig(
                allowCommandPatterns = parseStringListJson(p[Keys.ALLOW_CMD_PATTERNS_JSON]),
                denyCommandPatterns = p[Keys.DENY_CMD_PATTERNS_JSON]?.let { parseStringListJson(it) }
                    ?: PermissionRulesConfig.DEFAULT_DENY_PATTERNS,
                projectAllowedCapabilities = parseProjectCapsJson(p[Keys.PROJECT_ALLOWED_CAPS_JSON]),
                allowedWebDomains = parseStringListJson(p[Keys.ALLOWED_WEB_DOMAINS_JSON]).toSet()
            ),
            routing = SmartRoutingConfig(
                autoRoutingEnabled = p[Keys.AUTO_ROUTING] ?: true,
                fallbackEnabled = p[Keys.FALLBACK_ENABLED] ?: true,
                planningProviderId = p[Keys.ROUTE_PLANNING] ?: "",
                codingProviderId = p[Keys.ROUTE_CODING] ?: "",
                debuggingProviderId = p[Keys.ROUTE_DEBUGGING] ?: "",
                reviewingProviderId = p[Keys.ROUTE_REVIEWING] ?: "",
                quickTaskProviderId = p[Keys.ROUTE_QUICK] ?: ""
            ),
            showHiddenFiles = p[Keys.SHOW_HIDDEN] ?: false,
            voiceAnnouncementsEnabled = p[Keys.VOICE_TTS] ?: true,
            backgroundExecutionEnabled = p[Keys.BACKGROUND_EXECUTION] ?: true,
            voiceMuted = p[Keys.VOICE_MUTED] ?: false,
            notificationsEnabled = p[Keys.NOTIFICATIONS] ?: true,
            parallelSubagentsEnabled = p[Keys.PARALLEL_AGENTS] ?: false,
            autoCheckpointBeforeEdits = p[Keys.AUTO_CHECKPOINT] ?: true,
            autoVerifyEdits = p[Keys.AUTO_VERIFY_EDITS] ?: true,
            autoCompactContext = p[Keys.AUTO_COMPACT_CONTEXT] ?: true,
            compactPromptModeEnabled = p[Keys.COMPACT_PROMPT_MODE] ?: false,
            defaultContextBudgetTokens = (p[Keys.DEFAULT_CONTEXT_BUDGET_TOKENS] ?: 128_000).coerceIn(2_000, 2_000_000),
            modelContextBudgets = parseModelBudgetsJson(p[Keys.MODEL_CONTEXT_BUDGETS_JSON]),
            toolOutputMaxTokens = (p[Keys.TOOL_OUTPUT_MAX_TOKENS] ?: 8_000).coerceIn(500, 64_000),
            progressNotesEnabled = p[Keys.PROGRESS_NOTES_ENABLED] ?: true,
            promptCachingEnabled = p[Keys.PROMPT_CACHING_ENABLED] ?: true,
            modelPriceTable = parseModelPriceTableJson(p[Keys.MODEL_PRICE_TABLE_JSON]),
            taskTokenBudget = (p[Keys.TASK_TOKEN_BUDGET] ?: 0).coerceIn(0, 10_000_000),
            subagentsEnabled = p[Keys.SUBAGENTS_ENABLED] ?: false,
            helperModelId = p[Keys.HELPER_MODEL_ID]?.trim().orEmpty(),
            autoReviewEnabled = p[Keys.AUTO_REVIEW_ENABLED] ?: false,
            bigTaskModeEnabled = p[Keys.BIG_TASK_MODE_ENABLED] ?: false,
            hooksEnabled = p[Keys.HOOKS_ENABLED] ?: false,
            approvedProjectHooksHashes = parseStringMapJson(p[Keys.APPROVED_PROJECT_HOOKS_HASHES_JSON]),
            repoMapEnabled = p[Keys.REPO_MAP_ENABLED] ?: true,
            repoMapMaxTokens = (p[Keys.REPO_MAP_MAX_TOKENS] ?: 1_024).coerceIn(256, 8_192),
            webFetchEnabled = p[Keys.WEB_FETCH_ENABLED] ?: true,
            defaultExclusions = p[Keys.DEFAULT_EXCLUSIONS] ?: "node_modules,.git,build,dist,.gradle,__pycache__,.next,target",
            developerModeEnabled = p[Keys.DEVELOPER_MODE] ?: false,
            hasCompletedOnboarding = p[Keys.ONBOARDING_COMPLETED] ?: false
        )
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.dataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setAccentPalette(palette: AccentPalette) {
        context.dataStore.edit { it[Keys.ACCENT] = palette.name }
    }

    suspend fun setApprovalMode(mode: ApprovalMode) {
        context.dataStore.edit {
            it[Keys.APPROVAL_MODE] = mode.name
            it[Keys.ALLOW_ALL_PERMISSIONS] = (mode == ApprovalMode.FULL_ACCESS)
        }
    }

    suspend fun setAllowAllPermissions(enabled: Boolean) {
        context.dataStore.edit {
            it[Keys.ALLOW_ALL_PERMISSIONS] = enabled
            if (enabled) {
                it[Keys.APPROVAL_MODE] = ApprovalMode.FULL_ACCESS.name
                it[Keys.ALLOW_FILE_READ] = true
                it[Keys.ALLOW_FILE_WRITE] = true
                it[Keys.ALLOW_FILE_DELETE] = true
                it[Keys.ALLOW_TERMINAL] = true
                it[Keys.ALLOW_PKG_INSTALL] = true
                it[Keys.ALLOW_NETWORK] = true
                it[Keys.ALLOW_GIT] = true
                it[Keys.ALLOW_EXTERNAL] = true
                it[Keys.ALLOW_MCP] = true
            } else {
                it[Keys.APPROVAL_MODE] = ApprovalMode.ASK.name
            }
        }
    }

    suspend fun setReasoningEffort(effort: ReasoningEffort) {
        context.dataStore.edit { it[Keys.REASONING] = effort.name }
    }

    suspend fun updatePermissions(perms: GranularPermissions) {
        context.dataStore.edit {
            it[Keys.ALLOW_FILE_READ] = perms.allowFileRead
            it[Keys.ALLOW_FILE_WRITE] = perms.allowFileWrite
            it[Keys.ALLOW_FILE_DELETE] = perms.allowFileDelete
            it[Keys.ALLOW_TERMINAL] = perms.allowTerminal
            it[Keys.ALLOW_PKG_INSTALL] = perms.allowPackageInstall
            it[Keys.ALLOW_NETWORK] = perms.allowNetwork
            it[Keys.ALLOW_GIT] = perms.allowGit
            it[Keys.ALLOW_EXTERNAL] = perms.allowExternalFolders
            it[Keys.ALLOW_MCP] = perms.allowMcpTools
        }
    }

    suspend fun updateRouting(routing: SmartRoutingConfig) {
        context.dataStore.edit {
            it[Keys.AUTO_ROUTING] = routing.autoRoutingEnabled
            it[Keys.FALLBACK_ENABLED] = routing.fallbackEnabled
            it[Keys.ROUTE_PLANNING] = routing.planningProviderId
            it[Keys.ROUTE_CODING] = routing.codingProviderId
            it[Keys.ROUTE_DEBUGGING] = routing.debuggingProviderId
            it[Keys.ROUTE_REVIEWING] = routing.reviewingProviderId
            it[Keys.ROUTE_QUICK] = routing.quickTaskProviderId
        }
    }

    suspend fun setShowHiddenFiles(show: Boolean) {
        context.dataStore.edit { it[Keys.SHOW_HIDDEN] = show }
    }

    suspend fun setVoiceSettings(enabled: Boolean, muted: Boolean) {
        context.dataStore.edit {
            it[Keys.VOICE_TTS] = enabled
            it[Keys.VOICE_MUTED] = muted
        }
    }

    suspend fun setNotificationsEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.NOTIFICATIONS] = enabled }
    }

    suspend fun setParallelSubagents(enabled: Boolean) {
        context.dataStore.edit { it[Keys.PARALLEL_AGENTS] = enabled }
    }

    suspend fun setAutoCheckpoint(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_CHECKPOINT] = enabled }
    }

    suspend fun setAutoVerifyEdits(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_VERIFY_EDITS] = enabled }
    }

    suspend fun setAutoCompactContext(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_COMPACT_CONTEXT] = enabled }
    }

    suspend fun setCompactPromptModeEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.COMPACT_PROMPT_MODE] = enabled }
    }

    suspend fun setDefaultContextBudgetTokens(tokens: Int) {
        context.dataStore.edit { it[Keys.DEFAULT_CONTEXT_BUDGET_TOKENS] = tokens.coerceIn(2_000, 2_000_000) }
    }

    suspend fun setModelContextBudget(modelId: String, tokens: Int) {
        val cleanModel = modelId.trim()
        if (cleanModel.isEmpty()) return
        val clamped = tokens.coerceIn(2_000, 2_000_000)
        context.dataStore.edit { prefs ->
            val current = parseModelBudgetsJson(prefs[Keys.MODEL_CONTEXT_BUDGETS_JSON]).toMutableMap()
            current[cleanModel] = clamped
            prefs[Keys.MODEL_CONTEXT_BUDGETS_JSON] = encodeModelBudgetsJson(current)
        }
    }

    suspend fun setToolOutputMaxTokens(tokens: Int) {
        context.dataStore.edit { it[Keys.TOOL_OUTPUT_MAX_TOKENS] = tokens.coerceIn(500, 64_000) }
    }

    suspend fun setProgressNotesEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.PROGRESS_NOTES_ENABLED] = enabled }
    }

    suspend fun setPromptCachingEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.PROMPT_CACHING_ENABLED] = enabled }
    }

    suspend fun setTaskTokenBudget(tokens: Int) {
        val normalized = if (tokens <= 0) 0 else tokens.coerceIn(1_000, 10_000_000)
        context.dataStore.edit { it[Keys.TASK_TOKEN_BUDGET] = normalized }
    }

    suspend fun upsertModelPrice(modelId: String, entry: ModelPriceEntry) {
        val cleanModel = modelId.trim()
        if (cleanModel.isEmpty()) return
        val sanitized = ModelPriceEntry(
            inputPerMillionUsd = entry.inputPerMillionUsd.coerceAtLeast(0.0),
            cachedInputPerMillionUsd = entry.cachedInputPerMillionUsd.coerceAtLeast(0.0),
            outputPerMillionUsd = entry.outputPerMillionUsd.coerceAtLeast(0.0)
        )
        context.dataStore.edit { prefs ->
            val current = parseModelPriceTableJson(prefs[Keys.MODEL_PRICE_TABLE_JSON]).toMutableMap()
            current[cleanModel] = sanitized
            prefs[Keys.MODEL_PRICE_TABLE_JSON] = encodeModelPriceTableJson(current)
        }
    }

    suspend fun removeModelPrice(modelId: String) {
        val cleanModel = modelId.trim()
        if (cleanModel.isEmpty()) return
        context.dataStore.edit { prefs ->
            val current = parseModelPriceTableJson(prefs[Keys.MODEL_PRICE_TABLE_JSON]).toMutableMap()
            current.remove(cleanModel)
            prefs[Keys.MODEL_PRICE_TABLE_JSON] = encodeModelPriceTableJson(current)
        }
    }

    suspend fun setSubagentsEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.SUBAGENTS_ENABLED] = enabled }
    }

    suspend fun setHelperModelId(modelId: String) {
        context.dataStore.edit { it[Keys.HELPER_MODEL_ID] = modelId.trim() }
    }

    suspend fun setAutoReviewEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_REVIEW_ENABLED] = enabled }
    }

    suspend fun setBigTaskModeEnabled(enabled: Boolean) {
        context.dataStore.edit {
            it[Keys.BIG_TASK_MODE_ENABLED] = enabled
            if (enabled) {
                it[Keys.AUTO_REVIEW_ENABLED] = true
            }
        }
    }

    suspend fun setHooksEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.HOOKS_ENABLED] = enabled }
    }

    suspend fun approveProjectHooksHash(projectId: String, sha256: String) {
        val cleanProj = projectId.trim()
        val cleanHash = sha256.trim().lowercase()
        if (cleanProj.isEmpty() || cleanHash.isEmpty()) return
        context.dataStore.edit { prefs ->
            val map = parseStringMapJson(prefs[Keys.APPROVED_PROJECT_HOOKS_HASHES_JSON]).toMutableMap()
            map[cleanProj] = cleanHash
            prefs[Keys.APPROVED_PROJECT_HOOKS_HASHES_JSON] = encodeStringMapJson(map)
        }
    }

    suspend fun revokeProjectHooksHash(projectId: String) {
        val cleanProj = projectId.trim()
        if (cleanProj.isEmpty()) return
        context.dataStore.edit { prefs ->
            val map = parseStringMapJson(prefs[Keys.APPROVED_PROJECT_HOOKS_HASHES_JSON]).toMutableMap()
            map.remove(cleanProj)
            prefs[Keys.APPROVED_PROJECT_HOOKS_HASHES_JSON] = encodeStringMapJson(map)
        }
    }

    suspend fun setRepoMapEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.REPO_MAP_ENABLED] = enabled }
    }

    suspend fun setRepoMapMaxTokens(tokens: Int) {
        context.dataStore.edit { it[Keys.REPO_MAP_MAX_TOKENS] = tokens.coerceIn(256, 8_192) }
    }

    suspend fun setWebFetchEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.WEB_FETCH_ENABLED] = enabled }
    }

    suspend fun addAllowCommandPattern(pattern: String) {
        val clean = pattern.trim()
        if (clean.isEmpty()) return
        context.dataStore.edit { prefs ->
            val list = parseStringListJson(prefs[Keys.ALLOW_CMD_PATTERNS_JSON]).toMutableList()
            if (list.none { it.equals(clean, ignoreCase = true) }) {
                list.add(clean)
            }
            prefs[Keys.ALLOW_CMD_PATTERNS_JSON] = encodeStringListJson(list)
        }
    }

    suspend fun removeAllowCommandPattern(pattern: String) {
        val clean = pattern.trim()
        context.dataStore.edit { prefs ->
            val list = parseStringListJson(prefs[Keys.ALLOW_CMD_PATTERNS_JSON])
                .filterNot { it.equals(clean, ignoreCase = true) }
            prefs[Keys.ALLOW_CMD_PATTERNS_JSON] = encodeStringListJson(list)
        }
    }

    suspend fun addDenyCommandPattern(pattern: String) {
        val clean = pattern.trim()
        if (clean.isEmpty()) return
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.DENY_CMD_PATTERNS_JSON]?.let { parseStringListJson(it) }
                ?: PermissionRulesConfig.DEFAULT_DENY_PATTERNS
            val list = current.toMutableList()
            if (list.none { it.equals(clean, ignoreCase = true) }) {
                list.add(clean)
            }
            prefs[Keys.DENY_CMD_PATTERNS_JSON] = encodeStringListJson(list)
        }
    }

    suspend fun removeDenyCommandPattern(pattern: String) {
        val clean = pattern.trim()
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.DENY_CMD_PATTERNS_JSON]?.let { parseStringListJson(it) }
                ?: PermissionRulesConfig.DEFAULT_DENY_PATTERNS
            val list = current.filterNot { it.equals(clean, ignoreCase = true) }
            prefs[Keys.DENY_CMD_PATTERNS_JSON] = encodeStringListJson(list)
        }
    }

    suspend fun resetDefaultDenyRules() {
        context.dataStore.edit { prefs ->
            prefs[Keys.DENY_CMD_PATTERNS_JSON] = encodeStringListJson(PermissionRulesConfig.DEFAULT_DENY_PATTERNS)
        }
    }

    suspend fun addProjectAllowedCapability(projectId: String, capabilityName: String) {
        val cleanProj = projectId.trim()
        val cleanCap = capabilityName.trim()
        if (cleanProj.isEmpty() || cleanCap.isEmpty()) return
        context.dataStore.edit { prefs ->
            val map = parseProjectCapsJson(prefs[Keys.PROJECT_ALLOWED_CAPS_JSON]).toMutableMap()
            val updated = (map[cleanProj].orEmpty() + cleanCap).toSet()
            map[cleanProj] = updated
            prefs[Keys.PROJECT_ALLOWED_CAPS_JSON] = encodeProjectCapsJson(map)
        }
    }

    suspend fun removeProjectAllowedCapability(projectId: String, capabilityName: String? = null) {
        val cleanProj = projectId.trim()
        if (cleanProj.isEmpty()) return
        context.dataStore.edit { prefs ->
            val map = parseProjectCapsJson(prefs[Keys.PROJECT_ALLOWED_CAPS_JSON]).toMutableMap()
            if (capabilityName == null) {
                map.remove(cleanProj)
            } else {
                val remaining = map[cleanProj].orEmpty() - capabilityName.trim()
                if (remaining.isEmpty()) map.remove(cleanProj) else map[cleanProj] = remaining
            }
            prefs[Keys.PROJECT_ALLOWED_CAPS_JSON] = encodeProjectCapsJson(map)
        }
    }

    suspend fun addAllowedWebDomain(domain: String) {
        val clean = domain.trim().lowercase()
        if (clean.isEmpty()) return
        context.dataStore.edit { prefs ->
            val set = parseStringListJson(prefs[Keys.ALLOWED_WEB_DOMAINS_JSON]).map { it.lowercase() }.toMutableSet()
            set.add(clean)
            prefs[Keys.ALLOWED_WEB_DOMAINS_JSON] = encodeStringListJson(set.sorted())
        }
    }

    suspend fun removeAllowedWebDomain(domain: String) {
        val clean = domain.trim().lowercase()
        context.dataStore.edit { prefs ->
            val list = parseStringListJson(prefs[Keys.ALLOWED_WEB_DOMAINS_JSON])
                .filterNot { it.equals(clean, ignoreCase = true) }
            prefs[Keys.ALLOWED_WEB_DOMAINS_JSON] = encodeStringListJson(list)
        }
    }

    suspend fun setBackgroundExecutionEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.BACKGROUND_EXECUTION] = enabled }
    }

    suspend fun setDefaultExclusions(csv: String) {
        context.dataStore.edit { it[Keys.DEFAULT_EXCLUSIONS] = csv }
    }

    suspend fun setDeveloperModeEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.DEVELOPER_MODE] = enabled }
    }

    private fun parseModelBudgetsJson(raw: String?): Map<String, Int> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            val out = LinkedHashMap<String, Int>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optInt(k, 0)
                if (k.isNotBlank() && v >= 2_000) {
                    out[k] = v.coerceIn(2_000, 2_000_000)
                }
            }
            out
        }.getOrDefault(emptyMap())
    }

    private fun encodeModelBudgetsJson(map: Map<String, Int>): String {
        val obj = JSONObject()
        map.forEach { (k, v) -> obj.put(k, v) }
        return obj.toString()
    }

    private fun parseModelPriceTableJson(raw: String?): Map<String, ModelPriceEntry> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            val out = LinkedHashMap<String, ModelPriceEntry>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val item = obj.optJSONObject(k) ?: continue
                val input = item.optDouble("input", -1.0)
                val cached = item.optDouble("cached", -1.0)
                val output = item.optDouble("output", -1.0)
                if (k.isNotBlank() && input >= 0.0 && output >= 0.0) {
                    out[k] = ModelPriceEntry(
                        inputPerMillionUsd = input,
                        cachedInputPerMillionUsd = if (cached >= 0.0) cached else input,
                        outputPerMillionUsd = output
                    )
                }
            }
            out
        }.getOrDefault(emptyMap())
    }

    private fun encodeModelPriceTableJson(map: Map<String, ModelPriceEntry>): String {
        val obj = JSONObject()
        map.entries.sortedBy { it.key.lowercase() }.forEach { (k, v) ->
            obj.put(
                k,
                JSONObject()
                    .put("input", v.inputPerMillionUsd)
                    .put("cached", v.cachedInputPerMillionUsd)
                    .put("output", v.outputPerMillionUsd)
            )
        }
        return obj.toString()
    }

    private fun parseStringListJson(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = org.json.JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i, "").trim()
                    if (s.isNotEmpty()) add(s)
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun encodeStringListJson(list: List<String>): String {
        val arr = org.json.JSONArray()
        list.forEach { arr.put(it) }
        return arr.toString()
    }

    private fun parseProjectCapsJson(raw: String?): Map<String, Set<String>> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            val out = LinkedHashMap<String, Set<String>>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val projId = keys.next()
                val arr = obj.optJSONArray(projId) ?: continue
                val caps = LinkedHashSet<String>()
                for (i in 0 until arr.length()) {
                    val c = arr.optString(i, "").trim()
                    if (c.isNotEmpty()) caps.add(c)
                }
                if (projId.isNotBlank() && caps.isNotEmpty()) out[projId] = caps
            }
            out
        }.getOrDefault(emptyMap())
    }

    private fun encodeProjectCapsJson(map: Map<String, Set<String>>): String {
        val obj = JSONObject()
        map.entries.sortedBy { it.key }.forEach { (projId, caps) ->
            val arr = org.json.JSONArray()
            caps.sorted().forEach { arr.put(it) }
            obj.put(projId, arr)
        }
        return obj.toString()
    }

    private fun parseStringMapJson(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            val out = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next().trim()
                val v = obj.optString(k, "").trim()
                if (k.isNotEmpty() && v.isNotEmpty()) out[k] = v
            }
            out
        }.getOrDefault(emptyMap())
    }

    private fun encodeStringMapJson(map: Map<String, String>): String {
        val obj = JSONObject()
        map.entries.sortedBy { it.key }.forEach { (k, v) -> obj.put(k, v) }
        return obj.toString()
    }

    suspend fun isDefaultOffToolsMigrated(): Boolean {
        return context.dataStore.data.map { it[Keys.DEFAULT_OFF_TOOLS_MIGRATED_V1] ?: false }.first()
    }

    suspend fun markDefaultOffToolsMigrated() {
        context.dataStore.edit { it[Keys.DEFAULT_OFF_TOOLS_MIGRATED_V1] = true }
    }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        context.dataStore.edit { it[Keys.ONBOARDING_COMPLETED] = completed }
    }

    /**
     * Scans DataStore preferences for any legacy plaintext secret keys (e.g. from older builds),
     * encrypts their values into [vault], and wipes the plaintext keys from DataStore.
     */
    suspend fun migrateLegacyPlaintextSecrets(vault: com.example.core.security.KeystoreVault): Int {
        var migrated = 0
        context.dataStore.edit { prefs ->
            val snapshot = prefs.asMap().entries.toList()
            for ((prefKey, rawVal) in snapshot) {
                val name = prefKey.name
                val lower = name.lowercase()
                val looksSecret = lower.contains("api_key") ||
                    lower.contains("apikey") ||
                    lower.contains("github_pat") ||
                    lower.contains("oauth_token") ||
                    lower.contains("client_secret") ||
                    lower.contains("access_token") ||
                    lower.contains("refresh_token") ||
                    lower.contains("bearer_token")
                if (looksSecret && rawVal is String) {
                    val trimmed = rawVal.trim()
                    if (trimmed.isNotEmpty()) {
                        val targetAlias = when {
                            lower.contains("github_pat") -> com.example.runtime.GitEngine.GITHUB_PAT_ALIAS
                            else -> "migrated_pref_$name"
                        }
                        if (!vault.hasSecret(targetAlias)) {
                            vault.storeSecret(targetAlias, trimmed)
                        }
                        migrated++
                    }
                    prefs.remove(prefKey)
                }
            }
        }
        return migrated
    }

    suspend fun clearAll() {
        context.dataStore.edit { it.clear() }
    }
}
