package com.example.ui.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.AppContainer
import com.example.agent.McpAuthRequiredException
import com.example.agent.McpOAuthManager
import com.example.agent.eval.EvalSuiteReport
import com.example.ai.MaskedApiKeyInfo
import com.example.ai.ProviderType
import com.example.ai.cleanDisplayName
import com.example.data.local.McpServerEntity
import com.example.data.local.ProjectEntity
import com.example.data.local.ProviderConfigEntity
import com.example.data.local.SkillEntity
import com.example.data.prefs.AppPreferences
import com.example.data.prefs.ApprovalMode
import com.example.data.prefs.ModelPriceEntry
import com.example.data.prefs.ReasoningEffort
import com.example.filesystem.LocalPathValidation
import com.example.filesystem.ProjectTemplate
import com.example.filesystem.WorkspaceFileSystem
import com.example.ui.theme.AccentPalette
import com.example.ui.theme.ThemeMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.io.File
import java.util.UUID

class MainViewModel(val container: AppContainer) : ViewModel() {

    private val db = container.database

    val preferences: StateFlow<AppPreferences> = container.preferences.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppPreferences())

    val projects: StateFlow<List<ProjectEntity>> = db.projectDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val providers: StateFlow<List<ProviderConfigEntity>> = db.providerDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val mcpServers: StateFlow<List<McpServerEntity>> = db.mcpServerDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val skills: StateFlow<List<SkillEntity>> = db.skillDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _pathValidation = MutableStateFlow<LocalPathValidation?>(null)
    val pathValidation: StateFlow<LocalPathValidation?> = _pathValidation.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private val _discoveredModels = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    val discoveredModels: StateFlow<Map<String, List<String>>> = _discoveredModels.asStateFlow()

    private val _isDiscoveringModels = MutableStateFlow(false)
    val isDiscoveringModels: StateFlow<Boolean> = _isDiscoveringModels.asStateFlow()

    private val _modelDiscoveryError = MutableStateFlow<String?>(null)
    val modelDiscoveryError: StateFlow<String?> = _modelDiscoveryError.asStateFlow()

    private val _isTestingConnection = MutableStateFlow(false)
    val isTestingConnection: StateFlow<Boolean> = _isTestingConnection.asStateFlow()

    private val _connectionTestMessage = MutableStateFlow<String?>(null)
    val connectionTestMessage: StateFlow<String?> = _connectionTestMessage.asStateFlow()

    private val _connectionTestSucceeded = MutableStateFlow<Boolean?>(null)
    val connectionTestSucceeded: StateFlow<Boolean?> = _connectionTestSucceeded.asStateFlow()

    private val _isCloningRepo = MutableStateFlow(false)
    val isCloningRepo: StateFlow<Boolean> = _isCloningRepo.asStateFlow()

    private val _hasGitHubToken = MutableStateFlow(container.gitEngine.hasGitHubToken())
    val hasGitHubToken: StateFlow<Boolean> = _hasGitHubToken.asStateFlow()

    private val _gitHubUsername = MutableStateFlow(container.gitEngine.getGitHubUsername())
    val gitHubUsername: StateFlow<String> = _gitHubUsername.asStateFlow()

    private val _isVerifyingGitHub = MutableStateFlow(false)
    val isVerifyingGitHub: StateFlow<Boolean> = _isVerifyingGitHub.asStateFlow()

    private val _vaultVersion = MutableStateFlow(0)
    val vaultVersion: StateFlow<Int> = _vaultVersion.asStateFlow()

    private val _evalRunning = MutableStateFlow(false)
    val evalRunning: StateFlow<Boolean> = _evalRunning.asStateFlow()

    private val _evalProgressText = MutableStateFlow("")
    val evalProgressText: StateFlow<String> = _evalProgressText.asStateFlow()

    private val _evalHistory = MutableStateFlow<List<EvalSuiteReport>>(emptyList())
    val evalHistory: StateFlow<List<EvalSuiteReport>> = _evalHistory.asStateFlow()

    private val _latestEvalReport = MutableStateFlow<EvalSuiteReport?>(null)
    val latestEvalReport: StateFlow<EvalSuiteReport?> = _latestEvalReport.asStateFlow()

    private var evalJob: Job? = null

    val runningProjectIds: StateFlow<Set<String>> = container.agentRunController.runsByProject
        .map { it.keys }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    init {
        viewModelScope.launch {
            container.keystoreResetNotice.collect { notice ->
                if (!notice.isNullOrBlank()) {
                    _statusBanner.value = notice
                    container.keystoreResetNotice.value = null
                }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            val saved = container.evalHarness.loadSavedReports()
            _evalHistory.value = saved
            _latestEvalReport.value = saved.firstOrNull()
        }
    }

    fun clearBanner() {
        _statusBanner.value = null
    }

    fun showBanner(msg: String) {
        _statusBanner.value = msg
    }

    fun clearPathValidation() {
        _pathValidation.value = null
    }

    // --- Project Access ---

    fun validateAndOpenLocalPath(rawPath: String, onOpened: (ProjectEntity) -> Unit) {
        viewModelScope.launch {
            val validation = container.fileSystem.validateLocalPath(rawPath)
            _pathValidation.value = validation
            if (validation is LocalPathValidation.Accessible) {
                val existing = db.projectDao().getByLocation(validation.canonicalPath)
                val git = container.gitEngine.status(File(validation.canonicalPath))
                val entity = existing?.copy(
                    lastOpenedAt = System.currentTimeMillis(),
                    gitBranch = if (git.isGitRepo) git.branch else null,
                    gitDirtyCount = git.totalChanges
                ) ?: ProjectEntity(
                    id = UUID.randomUUID().toString(),
                    displayName = validation.folderName,
                    accessMode = WorkspaceFileSystem.ACCESS_LOCAL_PATH,
                    locationUriOrPath = validation.canonicalPath,
                    projectType = validation.projectType,
                    lastOpenedAt = System.currentTimeMillis(),
                    gitBranch = if (git.isGitRepo) git.branch else null,
                    gitDirtyCount = git.totalChanges
                )
                db.projectDao().upsert(entity)
                onOpened(entity)
            }
        }
    }

    fun registerSafProject(treeUri: Uri, existingProjectIdToReauth: String? = null, onOpened: (ProjectEntity) -> Unit) {
        viewModelScope.launch {
            val info = container.fileSystem.inspectSafTree(treeUri)
            if (info == null) {
                _statusBanner.value = "Selected folder is unreadable."
                return@launch
            }
            val (folderName, stack) = info
            val uriStr = treeUri.toString()
            val targetExisting = existingProjectIdToReauth?.let { db.projectDao().getById(it) }
                ?: db.projectDao().getByLocation(uriStr)

            val entity = targetExisting?.copy(
                accessMode = WorkspaceFileSystem.ACCESS_SAF,
                locationUriOrPath = uriStr,
                projectType = stack,
                lastOpenedAt = System.currentTimeMillis()
            ) ?: ProjectEntity(
                id = UUID.randomUUID().toString(),
                displayName = folderName,
                accessMode = WorkspaceFileSystem.ACCESS_SAF,
                locationUriOrPath = uriStr,
                projectType = stack,
                lastOpenedAt = System.currentTimeMillis()
            )
            db.projectDao().upsert(entity)
            onOpened(entity)
        }
    }

    fun createStarterProject(name: String, template: ProjectTemplate, onCreated: (ProjectEntity) -> Unit) {
        viewModelScope.launch {
            container.fileSystem.createStarterProject(name, template).fold(
                onSuccess = { entity ->
                    db.projectDao().upsert(entity)
                    onCreated(entity)
                },
                onFailure = { _statusBanner.value = "Create failed: ${it.message}" }
            )
        }
    }

    fun importZipProject(zipUri: Uri, name: String, onCreated: (ProjectEntity) -> Unit) {
        viewModelScope.launch {
            container.fileSystem.importZipToNewProject(zipUri, name).fold(
                onSuccess = { entity ->
                    db.projectDao().upsert(entity)
                    onCreated(entity)
                },
                onFailure = { _statusBanner.value = "ZIP import failed: ${it.message}" }
            )
        }
    }

    fun cloneGitProject(remoteUrl: String, folderName: String, onCreated: (ProjectEntity) -> Unit) {
        if (_isCloningRepo.value) return
        viewModelScope.launch {
            val normalized = container.gitEngine.normalizeGitUrl(remoteUrl)
            val inferredSlug = normalized
                .trimEnd('/')
                .substringAfterLast('/')
                .removeSuffix(".git")
                .ifBlank { "cloned_repo" }
            val baseSlug = folderName.trim().ifBlank { inferredSlug }
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .ifBlank { "cloned_repo" }

            // Ensure destination directory is unique and empty so JGit never crashes on re-cloning
            val rootDir = container.fileSystem.workspacesRootDir()
            var dest = File(rootDir, baseSlug)
            var suffix = 2
            while (dest.exists() && !dest.listFiles().isNullOrEmpty()) {
                dest = File(rootDir, "${baseSlug}_$suffix")
                suffix++
            }

            _isCloningRepo.value = true
            _statusBanner.value = "Cloning $baseSlug..."
            try {
                container.gitEngine.cloneRepo(normalized, dest).fold(
                    onSuccess = {
                        val names = dest.listFiles()?.map { it.name }.orEmpty()
                        val git = container.gitEngine.status(dest)
                        val entity = ProjectEntity(
                            id = UUID.randomUUID().toString(),
                            displayName = folderName.trim().ifBlank { dest.name },
                            accessMode = WorkspaceFileSystem.ACCESS_APP_LOCAL,
                            locationUriOrPath = dest.canonicalPath,
                            projectType = container.fileSystem.detectProjectTypeFromFiles(names),
                            gitBranch = if (git.isGitRepo) git.branch else null,
                            gitDirtyCount = git.totalChanges
                        )
                        db.projectDao().upsert(entity)
                        _statusBanner.value = "Cloned '${entity.displayName}'."
                        onCreated(entity)
                    },
                    onFailure = { _statusBanner.value = "Clone failed: ${it.message}" }
                )
            } finally {
                _isCloningRepo.value = false
            }
        }
    }

    fun renameProjectEntry(projectId: String, newName: String) {
        if (newName.isBlank()) return
        viewModelScope.launch {
            db.projectDao().rename(projectId, newName.trim())
        }
    }

    fun removeProjectFromRecents(projectId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            // 1. Stop any active agent run, background terminal processes, and preview console logs
            container.agentRunController.cancelActiveRun(projectId)
            container.terminalEngine.cleanupProjectSession(projectId)
            container.previewConsoleStore.clear(projectId)

            val existing = db.projectDao().getById(projectId)

            // 2. Delete all Room child records & checkpoint snapshot directories for this project
            runCatching { container.checkpointManager.deleteAllForProject(projectId) }
            runCatching { db.agentSessionDao().deleteMessagesByProject(projectId) }
            runCatching { db.agentSessionDao().deleteCompactionsByProject(projectId) }
            runCatching { db.agentSessionDao().deleteSessionsByProject(projectId) }
            db.projectDao().deleteById(projectId)

            // 3. Remove SAF staging mirror directory if present
            runCatching {
                val stagingRoot = container.fileSystem.stagingRootDir().canonicalFile
                val stagingPrefix = stagingRoot.path.trimEnd(File.separatorChar) + File.separatorChar
                val stagedDir = File(stagingRoot, projectId).canonicalFile
                if (stagedDir.exists() && stagedDir.path.startsWith(stagingPrefix)) {
                    stagedDir.deleteRecursively()
                }
            }

            // 4. Delete app-local workspace directory if no longer referenced by any project
            if (existing != null && existing.accessMode == WorkspaceFileSystem.ACCESS_APP_LOCAL) {
                val stillReferenced = db.projectDao().getByLocation(existing.locationUriOrPath) != null
                if (!stillReferenced) {
                    runCatching {
                        val rootCanonical = container.fileSystem.workspacesRootDir().canonicalPath.trimEnd(File.separatorChar) + File.separatorChar
                        val target = File(existing.locationUriOrPath).canonicalFile
                        if (target.exists() && target.isDirectory && target.path.startsWith(rootCanonical)) {
                            target.deleteRecursively()
                        }
                    }
                }
            }
            _statusBanner.value = "Removed project and cleaned up local data."
        }
    }

    // --- Providers, Multi-Key Pools & Automatic Fallback Chain ---

    fun hasProviderKey(provider: ProviderConfigEntity): Boolean =
        container.apiKeyPoolManager.hasAnyKey(provider)

    fun hasKeyForType(type: ProviderType): Boolean {
        if (!type.requiresApiKey) return true
        val existing = providers.value.firstOrNull { it.providerType == type.id }
        if (existing != null) {
            return container.apiKeyPoolManager.hasAnyKey(existing)
        }
        return container.vault.hasSecret("key_provider_${type.id.lowercase()}")
    }

    fun hasAnyConfiguredApiKey(): Boolean {
        val list = providers.value
        if (list.any { provider ->
                val type = ProviderType.fromId(provider.providerType)
                !type.requiresApiKey || container.apiKeyPoolManager.hasAnyKey(provider)
            }
        ) {
            return true
        }
        return ProviderType.entries.any { type ->
            type.requiresApiKey && container.vault.hasSecret("key_provider_${type.id.lowercase()}")
        }
    }

    fun setOnboardingCompleted(completed: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            container.preferences.setOnboardingCompleted(completed)
        }
    }

    fun hasKeyDecryptionErrorForType(type: ProviderType): Boolean {
        if (!type.requiresApiKey) return false
        val existing = providers.value.firstOrNull { it.providerType == type.id }
        if (existing != null) {
            return container.apiKeyPoolManager.hasDecryptionError(existing)
        }
        return container.vault.hasDecryptionError("key_provider_${type.id.lowercase()}")
    }

    fun hasGitHubDecryptionError(): Boolean =
        container.vault.hasDecryptionError(com.example.runtime.GitEngine.GITHUB_PAT_ALIAS)

    fun getMaskedKeysForProvider(provider: ProviderConfigEntity): List<MaskedApiKeyInfo> =
        container.apiKeyPoolManager.getMaskedKeys(provider)

    fun getMaskedKeysForType(type: ProviderType): List<MaskedApiKeyInfo> {
        val existing = providers.value.firstOrNull { it.providerType == type.id }
            ?: ProviderType.createPreset(type, priority = 0, enabled = true)
        return container.apiKeyPoolManager.getMaskedKeys(existing)
    }

    fun keyCountForProvider(provider: ProviderConfigEntity): Int =
        container.apiKeyPoolManager.keyCount(provider)

    fun maskedKey(alias: String): String = container.vault.maskedPreview(alias)

    fun selectActiveProviderType(type: ProviderType) {
        _modelDiscoveryError.value = null
        _connectionTestMessage.value = null
        _connectionTestSucceeded.value = null
        viewModelScope.launch(Dispatchers.IO) {
            val all = db.providerDao().getAll()
            val existing = all.firstOrNull { it.providerType == type.id }
            val preset = ProviderType.createPreset(type, priority = 0, enabled = true)
            val target = if (existing != null) {
                existing.copy(
                    name = existing.cleanDisplayName(isPrimary = true),
                    authType = type.defaultAuthType,
                    endpointPath = existing.endpointPath.ifBlank { type.defaultEndpoint },
                    priorityOrder = 0,
                    isEnabled = true
                )
            } else {
                preset
            }

            // Preserve enabled status for other configured fallback providers instead of wiping them
            val reordered = buildList {
                add(target)
                var nextOrder = 1
                all.filter { it.id != target.id }
                    .sortedBy { it.priorityOrder }
                    .forEach { other ->
                        val keepEnabled = other.isEnabled && container.apiKeyPoolManager.hasAnyKey(other)
                        add(other.copy(priorityOrder = nextOrder++, isEnabled = keepEnabled))
                    }
            }
            db.providerDao().upsertAll(reordered)
        }
    }

    fun selectActiveProviderById(providerId: String) {
        _modelDiscoveryError.value = null
        viewModelScope.launch(Dispatchers.IO) {
            val all = db.providerDao().getAll().sortedBy { it.priorityOrder }
            val existing = all.firstOrNull { it.id == providerId } ?: return@launch
            val primary = existing.copy(
                name = existing.cleanDisplayName(isPrimary = true),
                priorityOrder = 0,
                isEnabled = true
            )
            val reordered = buildList {
                add(primary)
                var nextOrder = 1
                all.filter { it.id != primary.id }.forEach { other ->
                    val keepEnabled = other.isEnabled && container.apiKeyPoolManager.hasAnyKey(other)
                    add(other.copy(priorityOrder = nextOrder++, isEnabled = keepEnabled))
                }
            }
            db.providerDao().upsertAll(reordered)
        }
    }

    fun selectModelForActiveProvider(modelId: String) {
        val cleaned = modelId.trim()
        if (cleaned.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val all = db.providerDao().getAll().sortedBy { it.priorityOrder }
            val active = all.firstOrNull() ?: return@launch
            val type = ProviderType.fromId(active.providerType)
            val normalizedModel = if (type == ProviderType.GEMINI) cleaned.removePrefix("models/") else cleaned
            val modelInfo = type.knownModels.firstOrNull { it.modelId.equals(normalizedModel, ignoreCase = true) }
            db.providerDao().upsert(
                active.copy(
                    name = active.cleanDisplayName(isPrimary = true),
                    modelId = normalizedModel,
                    supportsReasoning = modelInfo?.supportsReasoning ?: active.supportsReasoning
                )
            )
        }
    }

    fun saveActiveProvider(
        type: ProviderType,
        baseUrl: String,
        endpointPathOverride: String? = null,
        modelId: String,
        apiKey: String?
    ) {
        _modelDiscoveryError.value = null
        viewModelScope.launch(Dispatchers.IO) {
            val all = db.providerDao().getAll()
            val existing = all.firstOrNull { it.providerType == type.id }
            val base = existing ?: ProviderType.createPreset(type, priority = 0, enabled = true)
            val alias = base.keyAlias.ifBlank { "key_provider_${type.id.lowercase()}" }
            val cleanedModel = modelId.trim().let { raw ->
                if (type == ProviderType.GEMINI) raw.removePrefix("models/") else raw
            }
            // Existing providers keep their saved endpointPath untouched unless explicitly overridden in Advanced
            val resolvedEndpoint = when {
                endpointPathOverride != null -> endpointPathOverride.trim().ifBlank { type.defaultEndpoint }
                existing != null && existing.endpointPath.isNotBlank() -> existing.endpointPath
                else -> type.defaultEndpoint
            }
            val modelInfo = type.knownModels.firstOrNull { it.modelId.equals(cleanedModel, ignoreCase = true) }
                ?: type.knownModels.firstOrNull()
            val updated = base.copy(
                name = base.cleanDisplayName(isPrimary = true),
                providerType = type.id,
                baseUrl = baseUrl.trim().ifBlank { type.defaultBaseUrl },
                endpointPath = resolvedEndpoint,
                authType = type.defaultAuthType,
                modelId = cleanedModel.ifBlank { type.defaultModel },
                supportsTools = true,
                supportsReasoning = modelInfo?.supportsReasoning ?: base.supportsReasoning,
                timeoutSeconds = base.timeoutSeconds.coerceAtLeast(120),
                keyAlias = alias,
                priorityOrder = 0,
                isEnabled = true
            )
            if (!apiKey.isNullOrBlank()) {
                val existingCount = container.apiKeyPoolManager.keyCount(updated)
                container.apiKeyPoolManager.addKey(
                    provider = updated,
                    rawKey = apiKey.trim(),
                    label = if (existingCount == 0) "Key 1" else "Key ${existingCount + 1}",
                    makePrimary = true
                )
                _vaultVersion.value++
            }
            val reordered = buildList {
                add(updated)
                var nextOrder = 1
                all.filter { it.id != updated.id }
                    .sortedBy { it.priorityOrder }
                    .forEach { other ->
                        val keepEnabled = other.isEnabled && container.apiKeyPoolManager.hasAnyKey(other)
                        add(other.copy(priorityOrder = nextOrder++, isEnabled = keepEnabled))
                    }
            }
            db.providerDao().upsertAll(reordered)
            val keyCount = container.apiKeyPoolManager.keyCount(updated)
            val keyNote = if (updated.authType != "NONE" && keyCount > 1) " ($keyCount keys ready)" else ""
            _statusBanner.value = "Saved ${updated.name} (${updated.modelId})$keyNote."
        }
    }

    fun saveProviderEndpointOverride(type: ProviderType, endpointPath: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val all = db.providerDao().getAll()
            val existing = all.firstOrNull { it.providerType == type.id }
                ?: ProviderType.createPreset(type, priority = 0, enabled = true)
            val cleaned = endpointPath.trim().ifBlank { type.defaultEndpoint }
            db.providerDao().upsert(existing.copy(endpointPath = cleaned))
            _statusBanner.value = "Saved endpoint path $cleaned for ${existing.cleanDisplayName(isPrimary = existing.priorityOrder == 0)}."
        }
    }

    fun testProviderConnection(
        type: ProviderType,
        baseUrl: String,
        modelId: String,
        apiKey: String?
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val cleanBase = baseUrl.trim().ifBlank { type.defaultBaseUrl }
            if (!cleanBase.startsWith("http://") && !cleanBase.startsWith("https://")) {
                _connectionTestSucceeded.value = false
                _connectionTestMessage.value = "Enter a valid http:// or https:// Base URL."
                return@launch
            }
            val all = db.providerDao().getAll()
            val existing = all.firstOrNull { it.providerType == type.id }
            val base = existing ?: ProviderType.createPreset(type, priority = 0, enabled = true)
            val alias = base.keyAlias.ifBlank { "key_provider_${type.id.lowercase()}" }
            val cleanedModel = modelId.trim().let { raw ->
                if (type == ProviderType.GEMINI) raw.removePrefix("models/") else raw
            }.ifBlank { base.modelId.ifBlank { type.defaultModel } }
            val effectiveEndpoint = existing?.endpointPath?.ifBlank { type.defaultEndpoint } ?: type.defaultEndpoint
            val probe = base.copy(
                providerType = type.id,
                baseUrl = cleanBase,
                endpointPath = effectiveEndpoint,
                modelId = cleanedModel,
                authType = type.defaultAuthType,
                keyAlias = alias
            )

            _isTestingConnection.value = true
            _connectionTestMessage.value = null
            _connectionTestSucceeded.value = null
            container.providerClient.testConnection(probe, apiKeyOverride = apiKey?.trim()).fold(
                onSuccess = { res ->
                    if (res.workingEndpointPath != null) {
                        val toPersist = (existing ?: probe).copy(
                            baseUrl = res.workingBaseUrl?.takeIf { it.isNotBlank() } ?: cleanBase,
                            endpointPath = res.workingEndpointPath,
                            modelId = cleanedModel
                        )
                        db.providerDao().upsert(toPersist)
                    }
                    _isTestingConnection.value = false
                    _connectionTestSucceeded.value = true
                    _connectionTestMessage.value = res.message
                    _statusBanner.value = res.message
                },
                onFailure = { err ->
                    val msg = err.message ?: "Connection failed."
                    _isTestingConnection.value = false
                    _connectionTestSucceeded.value = false
                    _connectionTestMessage.value = msg
                    _statusBanner.value = "Test failed: $msg"
                }
            )
        }
    }

    fun addBackupKeyForType(type: ProviderType, label: String, rawKey: String, makePrimary: Boolean = false) {
        val cleanKey = rawKey.trim()
        if (cleanKey.isEmpty()) {
            _statusBanner.value = "Enter a valid API key."
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val all = db.providerDao().getAll()
            val existing = all.firstOrNull { it.providerType == type.id }
            val target = existing ?: ProviderType.createPreset(
                type = type,
                priority = all.size,
                enabled = true
            ).also { db.providerDao().upsert(it) }

            val keys = container.apiKeyPoolManager.addKey(
                provider = target,
                rawKey = cleanKey,
                label = label.trim().takeIf { it.isNotEmpty() },
                makePrimary = makePrimary
            )
            _vaultVersion.value++
            _statusBanner.value = "Added key to ${target.name} (${keys.size} key(s) in pool)."
        }
    }

    fun addBackupKeyForProvider(providerId: String, label: String, rawKey: String, makePrimary: Boolean = false) {
        val cleanKey = rawKey.trim()
        if (cleanKey.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val target = db.providerDao().getById(providerId) ?: return@launch
            val keys = container.apiKeyPoolManager.addKey(
                provider = target,
                rawKey = cleanKey,
                label = label.trim().takeIf { it.isNotEmpty() },
                makePrimary = makePrimary
            )
            _vaultVersion.value++
            _statusBanner.value = "Added key to ${target.name} (${keys.size} key(s) in pool)."
        }
    }

    fun removeApiKey(providerId: String, keyId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val target = db.providerDao().getById(providerId) ?: return@launch
            val remaining = container.apiKeyPoolManager.removeKey(target, keyId)
            _vaultVersion.value++
            _statusBanner.value = "Removed key from ${target.name} (${remaining.size} left)."
        }
    }

    fun promoteApiKeyToPrimary(providerId: String, keyId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val target = db.providerDao().getById(providerId) ?: return@launch
            container.apiKeyPoolManager.promoteKeyToPrimary(target, keyId)
            _vaultVersion.value++
            _statusBanner.value = "Set primary key for ${target.name}."
        }
    }

    fun setFallbackEnabled(enabled: Boolean) {
        viewModelScope.launch {
            val current = preferences.value.routing
            container.preferences.updateRouting(current.copy(fallbackEnabled = enabled))
            _statusBanner.value = if (enabled) "Auto-fallback enabled." else "Auto-fallback disabled."
        }
    }

    fun addFallbackProvider(
        name: String,
        type: ProviderType,
        baseUrl: String,
        modelId: String,
        apiKey: String?
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val all = db.providerDao().getAll().sortedBy { it.priorityOrder }
            val nextOrder = (all.maxOfOrNull { it.priorityOrder } ?: -1) + 1
            val newId = "provider_fb_${UUID.randomUUID().toString().take(8)}"
            val alias = "key_$newId"
            val cleanedModel = modelId.trim().let { raw ->
                if (type == ProviderType.GEMINI) raw.removePrefix("models/") else raw
            }.ifBlank { type.defaultModel }
            val modelInfo = type.knownModels.firstOrNull { it.modelId.equals(cleanedModel, ignoreCase = true) }
                ?: type.knownModels.firstOrNull()
            val entity = ProviderConfigEntity(
                id = newId,
                name = name.trim().ifBlank { type.displayName },
                providerType = type.id,
                baseUrl = baseUrl.trim().ifBlank { type.defaultBaseUrl },
                endpointPath = type.defaultEndpoint,
                modelId = cleanedModel,
                authType = type.defaultAuthType,
                timeoutSeconds = 120,
                priorityOrder = nextOrder,
                isEnabled = true,
                supportsTools = true,
                supportsReasoning = modelInfo?.supportsReasoning ?: false,
                supportsVision = true,
                keyAlias = alias
            )
            if (!apiKey.isNullOrBlank()) {
                container.apiKeyPoolManager.addKey(entity, apiKey.trim(), label = "Key 1", makePrimary = true)
                _vaultVersion.value++
            }
            db.providerDao().upsert(entity)
            _statusBanner.value = "Added fallback provider '${entity.name}' (${entity.modelId})."
        }
    }

    fun toggleProviderFallbackEnabled(providerId: String, enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val target = db.providerDao().getById(providerId) ?: return@launch
            if (enabled && target.authType != "NONE" && !container.apiKeyPoolManager.hasAnyKey(target)) {
                _statusBanner.value = "Add an API key for ${target.name} before enabling fallback."
                return@launch
            }
            db.providerDao().upsert(target.copy(isEnabled = enabled))
        }
    }

    fun moveProviderPriority(providerId: String, moveUp: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val ordered = db.providerDao().getAll().sortedBy { it.priorityOrder }.toMutableList()
            val idx = ordered.indexOfFirst { it.id == providerId }
            if (idx < 0) return@launch
            val swapIdx = if (moveUp) idx - 1 else idx + 1
            if (swapIdx !in ordered.indices) return@launch
            val item = ordered.removeAt(idx)
            ordered.add(swapIdx, item)
            val reindexed = ordered.mapIndexed { i, p ->
                if (i == 0) {
                    p.copy(
                        name = p.cleanDisplayName(isPrimary = true),
                        priorityOrder = 0,
                        isEnabled = true
                    )
                } else {
                    p.copy(priorityOrder = i)
                }
            }
            db.providerDao().upsertAll(reindexed)
        }
    }

    fun deleteFallbackProvider(providerId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val all = db.providerDao().getAll().sortedBy { it.priorityOrder }
            if (all.size <= 1) {
                _statusBanner.value = "At least one AI provider must remain."
                return@launch
            }
            val target = all.firstOrNull { it.id == providerId } ?: return@launch
            container.apiKeyPoolManager.clearKeysForProvider(target)
            container.vault.deleteSecret(com.example.core.security.KeystoreVault.providerHeadersAlias(target.id))
            db.providerDao().deleteById(providerId)
            val remaining = all.filter { it.id != providerId }.mapIndexed { idx, p ->
                if (idx == 0) {
                    p.copy(
                        name = p.cleanDisplayName(isPrimary = true),
                        priorityOrder = 0,
                        isEnabled = true
                    )
                } else {
                    p.copy(priorityOrder = idx)
                }
            }
            db.providerDao().upsertAll(remaining)
            _vaultVersion.value++
            _statusBanner.value = "Removed '${target.cleanDisplayName(false)}' from fallback chain."
        }
    }

    fun discoverModelsForType(
        type: ProviderType,
        baseUrl: String,
        apiKey: String?,
        silent: Boolean = false
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val cleanBase = baseUrl.trim().ifBlank { type.defaultBaseUrl }
            if (!cleanBase.startsWith("http://") && !cleanBase.startsWith("https://")) {
                if (!silent) {
                    _modelDiscoveryError.value = "Enter a valid http:// or https:// Base URL."
                }
                return@launch
            }
            val existing = db.providerDao().getAll().firstOrNull { it.providerType == type.id }
                ?: ProviderType.createPreset(type, priority = 0, enabled = true)
            val alias = existing.keyAlias.ifBlank { "key_provider_${type.id.lowercase()}" }
            val probe = existing.copy(
                providerType = type.id,
                baseUrl = cleanBase,
                endpointPath = type.defaultEndpoint,
                authType = type.defaultAuthType,
                keyAlias = alias
            )
            _isDiscoveringModels.value = true
            _modelDiscoveryError.value = null
            if (!silent) {
                _statusBanner.value = "Fetching models..."
            }
            container.providerClient.discoverModels(probe, apiKeyOverride = apiKey?.trim()).fold(
                onSuccess = { models ->
                    _discoveredModels.value = _discoveredModels.value + (type.id to models)
                    _isDiscoveringModels.value = false
                    if (models.isEmpty()) {
                        _modelDiscoveryError.value = "No models returned by endpoint."
                        if (!silent) _statusBanner.value = "No models returned."
                    } else {
                        _modelDiscoveryError.value = null
                        if (!silent) _statusBanner.value = "Found ${models.size} model(s)."
                    }
                },
                onFailure = { err ->
                    _isDiscoveringModels.value = false
                    val msg = err.message ?: "Unable to fetch models."
                    _modelDiscoveryError.value = msg
                    if (!silent) _statusBanner.value = "Fetch failed: $msg"
                }
            )
        }
    }

    // --- MCP Servers & Skills ---

    fun hasMcpOAuthToken(serverId: String): Boolean = container.mcpOAuthManager.hasOAuthToken(serverId)

    fun hasMcpStaticToken(server: McpServerEntity): Boolean =
        server.authKeyAlias.isNotBlank() && container.vault.hasSecret(server.authKeyAlias)

    fun skillCompanionCount(skill: SkillEntity): Int = container.skillManager.listSkillFiles(skill).size

    fun saveMcpServer(server: McpServerEntity, authToken: String?, clearStaticToken: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            val cleanedEndpoint = if (server.transport == "STREAMABLE_HTTP") {
                McpOAuthManager.sanitizeEndpointUrl(server.endpointOrCommand)
            } else {
                server.endpointOrCommand.trim()
            }
            val alias = server.authKeyAlias.ifBlank { "mcp_${server.id}" }
            if (clearStaticToken) {
                container.vault.deleteSecret(alias)
                _vaultVersion.value++
            } else if (!authToken.isNullOrBlank()) {
                container.vault.storeSecret(alias, authToken.trim())
                _vaultVersion.value++
            }
            val rawEnv = server.envJson.trim()
            if (rawEnv.isNotEmpty() && rawEnv != "{}") {
                container.vault.storeSecret(com.example.core.security.KeystoreVault.mcpEnvAlias(server.id), rawEnv)
            }
            val saved = server.copy(endpointOrCommand = cleanedEndpoint, authKeyAlias = alias, envJson = "{}")
            db.mcpServerDao().upsert(saved)
            _statusBanner.value = "Saved '${saved.name}'. Connecting..."
            testAndDiscoverMcp(saved)
        }
    }

    fun testAndDiscoverMcp(server: McpServerEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            val cleanedEndpoint = if (server.transport == "STREAMABLE_HTTP") {
                McpOAuthManager.sanitizeEndpointUrl(server.endpointOrCommand)
            } else {
                server.endpointOrCommand.trim()
            }
            val normalizedServer = if (cleanedEndpoint != server.endpointOrCommand) {
                server.copy(endpointOrCommand = cleanedEndpoint).also { db.mcpServerDao().upsert(it) }
            } else {
                server
            }
            _statusBanner.value = "Connecting '${normalizedServer.name}'..."
            container.mcpClient.discover(normalizedServer).fold(
                onSuccess = { res ->
                    db.mcpServerDao().upsert(
                        normalizedServer.copy(
                            status = "CONNECTED",
                            lastError = null,
                            discoveredToolsJson = container.mcpClient.serializeTools(res.tools),
                            discoveredResourcesJson = JSONArray(res.resources).toString(),
                            discoveredPromptsJson = JSONArray(res.prompts).toString()
                        )
                    )
                    _statusBanner.value = "Connected '${normalizedServer.name}': ${res.tools.size} tool(s)."
                },
                onFailure = { err ->
                    val status = if (err is McpAuthRequiredException) "AUTH_REQUIRED" else "ERROR"
                    db.mcpServerDao().upsert(normalizedServer.copy(status = status, lastError = err.message))
                    _statusBanner.value = if (err is McpAuthRequiredException) {
                        "'${normalizedServer.name}' requires sign-in. Tap Authorize on the card."
                    } else {
                        "MCP error: ${err.message}"
                    }
                }
            )
        }
    }

    fun authorizeMcpServer(
        server: McpServerEntity,
        customClientId: String? = null,
        customScope: String? = null,
        onLaunchAuthUrl: (String) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val cleanedEndpoint = McpOAuthManager.sanitizeEndpointUrl(server.endpointOrCommand)
            val alias = server.authKeyAlias.ifBlank { "mcp_${server.id}" }
            val saved = server.copy(endpointOrCommand = cleanedEndpoint, authKeyAlias = alias)
            db.mcpServerDao().upsert(saved)
            _statusBanner.value = "Starting OAuth for '${saved.name}'..."
            container.mcpOAuthManager.beginAuthorization(
                server = saved,
                customClientId = customClientId,
                customScope = customScope,
                onLoopbackComplete = { outcomeResult ->
                    viewModelScope.launch(Dispatchers.IO) {
                        outcomeResult.fold(
                            onSuccess = { outcome ->
                                _vaultVersion.value++
                                val refreshedServer = db.mcpServerDao().getByIds(listOf(outcome.serverId)).firstOrNull()
                                if (refreshedServer != null) {
                                    _statusBanner.value = "Authorized '${refreshedServer.name}'. Discovering tools..."
                                    testAndDiscoverMcp(refreshedServer)
                                } else {
                                    _statusBanner.value = "MCP authorized."
                                }
                            },
                            onFailure = { err ->
                                db.mcpServerDao().upsert(saved.copy(status = "AUTH_REQUIRED", lastError = err.message))
                                _statusBanner.value = "Authorization failed: ${err.message}"
                            }
                        )
                    }
                }
            ).fold(
                onSuccess = { authUrl ->
                    kotlinx.coroutines.withContext(Dispatchers.Main) {
                        onLaunchAuthUrl(authUrl)
                    }
                },
                onFailure = { err ->
                    db.mcpServerDao().upsert(saved.copy(status = "AUTH_REQUIRED", lastError = err.message))
                    _statusBanner.value = "OAuth setup failed: ${err.message}"
                }
            )
        }
    }

    fun handleMcpOAuthCallback(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            _statusBanner.value = "Completing MCP authorization..."
            container.mcpOAuthManager.completeAuthorization(uri).fold(
                onSuccess = { outcome ->
                    _vaultVersion.value++
                    val server = db.mcpServerDao().getByIds(listOf(outcome.serverId)).firstOrNull()
                    if (server != null) {
                        _statusBanner.value = "Authorized '${server.name}'. Discovering tools..."
                        testAndDiscoverMcp(server)
                    } else {
                        _statusBanner.value = "MCP authorized."
                    }
                },
                onFailure = { err ->
                    _statusBanner.value = "Authorization failed: ${err.message}"
                }
            )
        }
    }

    fun disconnectMcpAuth(server: McpServerEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            container.mcpOAuthManager.clearOAuthToken(server.id)
            if (server.authKeyAlias.isNotBlank()) container.vault.deleteSecret(server.authKeyAlias)
            _vaultVersion.value++
            db.mcpServerDao().upsert(
                server.copy(
                    status = "DISCONNECTED",
                    lastError = null,
                    discoveredToolsJson = "[]"
                )
            )
            _statusBanner.value = "Cleared credentials for '${server.name}'."
        }
    }

    fun toggleMcpServer(server: McpServerEntity, enabled: Boolean) {
        viewModelScope.launch { db.mcpServerDao().upsert(server.copy(isEnabled = enabled)) }
    }

    fun deleteMcpServer(server: McpServerEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            container.mcpOAuthManager.clearOAuthToken(server.id)
            if (server.authKeyAlias.isNotBlank()) container.vault.deleteSecret(server.authKeyAlias)
            container.vault.deleteSecret(com.example.core.security.KeystoreVault.mcpEnvAlias(server.id))
            _vaultVersion.value++
            db.mcpServerDao().deleteById(server.id)
        }
    }

    fun saveSkillFromMarkdown(
        existingId: String?,
        markdown: String,
        scope: String,
        projectId: String?,
        sourceLabel: String = "Local"
    ) {
        viewModelScope.launch {
            val report = container.skillManager.validateSkillMarkdown(markdown)
            val existing = existingId?.let { id -> db.skillDao().getAll().firstOrNull { it.id == id } }
            val entity = SkillEntity(
                id = existingId ?: UUID.randomUUID().toString(),
                name = report.parsedName,
                description = report.parsedDescription,
                scope = scope,
                projectId = if (scope == "PROJECT") projectId else null,
                sourceLabel = sourceLabel,
                markdownContent = markdown,
                isValid = report.isValid,
                validationNotes = report.notes,
                isEnabled = existing?.isEnabled ?: false
            )
            db.skillDao().upsert(entity)
            _statusBanner.value = "Saved skill '${entity.name}'."
        }
    }

    fun importSkillFromGitHub(url: String, scope: String, projectId: String?) {
        viewModelScope.launch {
            _statusBanner.value = "Downloading skill..."
            container.skillManager.importSkillsFromSource(url, scope, projectId).fold(
                onSuccess = { imported ->
                    val existingAll = db.skillDao().getAll()
                    val savedSkills = mutableListOf<SkillEntity>()
                    imported.distinctBy { it.name.trim().lowercase() }.forEach { skill ->
                        val existingMatch = existingAll.firstOrNull {
                            it.name.trim().equals(skill.name.trim(), ignoreCase = true) ||
                                (it.sourceLabel.isNotBlank() && it.sourceLabel == skill.sourceLabel)
                        }
                        val toSave = if (existingMatch != null) {
                            container.skillManager.migrateCompanionFiles(skill.id, existingMatch.id)
                            skill.copy(
                                id = existingMatch.id,
                                isEnabled = existingMatch.isEnabled,
                                updatedAt = System.currentTimeMillis()
                            )
                        } else {
                            skill.copy(isEnabled = false)
                        }
                        db.skillDao().upsert(toSave)
                        savedSkills.add(toSave)
                    }
                    _vaultVersion.value++
                    val first = savedSkills.firstOrNull()
                    val refCount = first?.let { container.skillManager.listSkillFiles(it).size } ?: 0
                    val refNote = if (refCount > 0) " (+$refCount reference files)" else ""
                    _statusBanner.value = if (savedSkills.size == 1 && first != null) {
                        "Added skill '${first.name}'$refNote."
                    } else {
                        "Added ${savedSkills.size} skills from repository."
                    }
                },
                onFailure = { err -> _statusBanner.value = "Import failed: ${err.message}" }
            )
        }
    }

    fun refreshSkillFiles(skill: SkillEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            _statusBanner.value = "Syncing skill files for '${skill.name}'..."
            container.skillManager.deleteCompanionFiles(skill.id)
            val files = container.skillManager.hydrateCompanionFilesIfNeeded(skill)
            _vaultVersion.value++
            _statusBanner.value = if (files.isNotEmpty()) {
                "Synced ${files.size} reference file(s) for '${skill.name}'."
            } else {
                "'${skill.name}' is up to date (SKILL.md ready)."
            }
        }
    }

    fun importSkillFromLocalFile(fileName: String, markdown: String, scope: String = "GLOBAL", projectId: String? = null) {
        saveSkillFromMarkdown(
            existingId = null,
            markdown = markdown,
            scope = scope,
            projectId = projectId,
            sourceLabel = "Local: $fileName"
        )
    }

    fun toggleSkill(skillId: String, enabled: Boolean) {
        viewModelScope.launch { db.skillDao().setEnabled(skillId, enabled) }
    }

    fun deleteSkill(skillId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            container.skillManager.deleteCompanionFiles(skillId)
            db.skillDao().deleteById(skillId)
        }
    }

    // --- Minimal Settings ---

    fun setThemeMode(mode: ThemeMode) = viewModelScope.launch { container.preferences.setThemeMode(mode) }
    fun setAccentPalette(palette: AccentPalette) = viewModelScope.launch { container.preferences.setAccentPalette(palette) }
    fun setApprovalMode(mode: ApprovalMode) = viewModelScope.launch {
        container.permissionGate.setAlwaysAllowOverride(mode == ApprovalMode.FULL_ACCESS)
        container.preferences.setApprovalMode(mode)
    }
    fun setAllowAllPermissions(enabled: Boolean) = viewModelScope.launch {
        container.permissionGate.setAlwaysAllowOverride(enabled)
        container.preferences.setAllowAllPermissions(enabled)
        _statusBanner.value = if (enabled) "All permissions allowed." else "Permission prompts restored."
    }
    fun setReasoningEffort(effort: ReasoningEffort) = viewModelScope.launch { container.preferences.setReasoningEffort(effort) }
    fun setAutoCheckpoint(enabled: Boolean) = viewModelScope.launch { container.preferences.setAutoCheckpoint(enabled) }
    fun setAutoVerifyEdits(enabled: Boolean) = viewModelScope.launch { container.preferences.setAutoVerifyEdits(enabled) }
    fun setAutoCompactContext(enabled: Boolean) = viewModelScope.launch { container.preferences.setAutoCompactContext(enabled) }
    fun setCompactPromptModeEnabled(enabled: Boolean) = viewModelScope.launch {
        container.preferences.setCompactPromptModeEnabled(enabled)
        _statusBanner.value = if (enabled) {
            "Compact prompt mode enabled for small-context models."
        } else {
            "Full coding prompt mode restored."
        }
    }
    fun setDefaultContextBudgetTokens(tokens: Int) = viewModelScope.launch {
        container.preferences.setDefaultContextBudgetTokens(tokens)
        _statusBanner.value = "Default context budget set to ${tokens.coerceIn(2_000, 2_000_000)} tokens."
    }
    fun setModelContextBudget(modelId: String, tokens: Int) = viewModelScope.launch(Dispatchers.IO) {
        val cleanModel = modelId.trim()
        if (cleanModel.isEmpty()) return@launch
        val clamped = tokens.coerceIn(2_000, 2_000_000)
        container.preferences.setModelContextBudget(cleanModel, clamped)
        val matching = db.providerDao().getAll().filter { it.modelId.equals(cleanModel, ignoreCase = true) }
        matching.forEach { prov ->
            db.providerDao().upsert(prov.copy(contextLength = clamped))
        }
        _statusBanner.value = "Context budget for $cleanModel set to $clamped tokens."
    }
    fun setToolOutputMaxTokens(tokens: Int) = viewModelScope.launch {
        container.preferences.setToolOutputMaxTokens(tokens)
        _statusBanner.value = "Max tool output set to ${tokens.coerceIn(500, 64_000)} tokens."
    }
    fun setProgressNotesEnabled(enabled: Boolean) = viewModelScope.launch { container.preferences.setProgressNotesEnabled(enabled) }
    fun setPromptCachingEnabled(enabled: Boolean) = viewModelScope.launch {
        container.preferences.setPromptCachingEnabled(enabled)
        _statusBanner.value = if (enabled) "Prompt caching enabled." else "Prompt caching disabled."
    }
    fun setTaskTokenBudget(tokens: Int) = viewModelScope.launch {
        val clean = if (tokens <= 0) 0 else tokens.coerceIn(1_000, 10_000_000)
        container.preferences.setTaskTokenBudget(clean)
        _statusBanner.value = if (clean <= 0) {
            "Per-task token budget disabled."
        } else {
            "Per-task token budget set to $clean tokens."
        }
    }
    fun upsertModelPrice(modelId: String, entry: ModelPriceEntry) = viewModelScope.launch {
        val clean = modelId.trim()
        if (clean.isEmpty()) return@launch
        container.preferences.upsertModelPrice(clean, entry)
        _statusBanner.value = "Saved price for $clean."
    }
    fun removeModelPrice(modelId: String) = viewModelScope.launch {
        val clean = modelId.trim()
        if (clean.isEmpty()) return@launch
        container.preferences.removeModelPrice(clean)
        _statusBanner.value = "Removed price for $clean."
    }
    fun setSubagentsEnabled(enabled: Boolean) = viewModelScope.launch {
        container.preferences.setSubagentsEnabled(enabled)
        _statusBanner.value = if (enabled) "Subagents enabled (adds extra API calls when delegated)." else "Subagents disabled."
    }
    fun setHelperModelId(modelId: String) = viewModelScope.launch {
        val clean = modelId.trim()
        container.preferences.setHelperModelId(clean)
        _statusBanner.value = if (clean.isEmpty()) "Helper model reset to main model." else "Helper model set to $clean."
    }
    fun setAutoReviewEnabled(enabled: Boolean) = viewModelScope.launch {
        container.preferences.setAutoReviewEnabled(enabled)
        _statusBanner.value = if (enabled) "Auto review enabled (runs diff review after edits)." else "Auto review disabled."
    }
    fun setBigTaskModeEnabled(enabled: Boolean) = viewModelScope.launch {
        container.preferences.setBigTaskModeEnabled(enabled)
        _statusBanner.value = if (enabled) "Big task mode enabled (Auto review turned on)." else "Big task mode disabled."
    }
    fun addAllowCommandPattern(pattern: String) = viewModelScope.launch {
        val clean = pattern.trim()
        if (clean.isEmpty()) return@launch
        container.preferences.addAllowCommandPattern(clean)
        _statusBanner.value = "Added allow rule: $clean"
    }
    fun removeAllowCommandPattern(pattern: String) = viewModelScope.launch {
        container.preferences.removeAllowCommandPattern(pattern)
        _statusBanner.value = "Removed allow rule."
    }
    fun addDenyCommandPattern(pattern: String) = viewModelScope.launch {
        val clean = pattern.trim()
        if (clean.isEmpty()) return@launch
        container.preferences.addDenyCommandPattern(clean)
        _statusBanner.value = "Added deny rule: $clean"
    }
    fun removeDenyCommandPattern(pattern: String) = viewModelScope.launch {
        container.preferences.removeDenyCommandPattern(pattern)
        _statusBanner.value = "Removed deny rule."
    }
    fun resetDefaultDenyRules() = viewModelScope.launch {
        container.preferences.resetDefaultDenyRules()
        _statusBanner.value = "Restored default deny safety rules."
    }
    fun removeProjectAllowedCapability(projectId: String, capability: String) = viewModelScope.launch {
        container.preferences.removeProjectAllowedCapability(projectId, capability)
        _statusBanner.value = "Removed project approval."
    }
    fun removeAllowedWebDomain(domain: String) = viewModelScope.launch {
        container.preferences.removeAllowedWebDomain(domain)
        _statusBanner.value = "Removed allowed domain $domain."
    }
    fun setHooksEnabled(enabled: Boolean) = viewModelScope.launch {
        container.preferences.setHooksEnabled(enabled)
        _statusBanner.value = if (enabled) "Project hooks enabled." else "Project hooks disabled."
    }
    fun setRepoMapEnabled(enabled: Boolean) = viewModelScope.launch {
        container.preferences.setRepoMapEnabled(enabled)
        _statusBanner.value = if (enabled) "Repo map enabled." else "Repo map disabled."
    }
    fun setRepoMapMaxTokens(tokens: Int) = viewModelScope.launch {
        val clamped = tokens.coerceIn(256, 4_096)
        container.preferences.setRepoMapMaxTokens(clamped)
        _statusBanner.value = "Repo map budget set to $clamped tokens."
    }
    fun setWebFetchEnabled(enabled: Boolean) = viewModelScope.launch {
        container.preferences.setWebFetchEnabled(enabled)
        _statusBanner.value = if (enabled) "Web fetch (HTTPS) enabled." else "Web fetch disabled."
    }
    fun setVoiceAnnouncementsEnabled(enabled: Boolean) = viewModelScope.launch {
        container.preferences.setVoiceSettings(enabled, false)
    }
    fun setBackgroundExecutionEnabled(enabled: Boolean) = viewModelScope.launch {
        container.preferences.setBackgroundExecutionEnabled(enabled)
        _statusBanner.value = if (enabled) {
            "Background execution enabled."
        } else {
            "Background execution disabled."
        }
    }

    fun setDeveloperModeEnabled(enabled: Boolean) = viewModelScope.launch {
        container.preferences.setDeveloperModeEnabled(enabled)
        _statusBanner.value = if (enabled) "Developer mode enabled." else "Developer mode turned off."
    }

    fun revokeProjectHooksHash(projectId: String) = viewModelScope.launch {
        container.preferences.revokeProjectHooksHash(projectId)
        container.permissionGate.clearSessionApprovals()
        _statusBanner.value = "Revoked trusted hooks for project."
    }

    fun runAgentEvals(label: String = "eval") {
        if (_evalRunning.value) return
        evalJob?.cancel()
        evalJob = viewModelScope.launch(Dispatchers.IO) {
            _evalRunning.value = true
            _evalProgressText.value = "Preparing 12-task eval suite..."
            try {
                val report = container.evalHarness.runSuite(
                    label = label,
                    onTaskProgress = { idx, total, title, detail ->
                        _evalProgressText.value = "Task $idx/$total · $title ($detail)"
                    }
                )
                val updatedHistory = container.evalHarness.loadSavedReports()
                _evalHistory.value = updatedHistory
                _latestEvalReport.value = report
                _evalProgressText.value = "Finished: ${report.passedCount}/${report.totalCount} passed."
                _statusBanner.value = "Agent evals finished: ${report.passedCount}/${report.totalCount} passed."
            } catch (ce: CancellationException) {
                _evalProgressText.value = "Eval run cancelled."
                _statusBanner.value = "Agent evals cancelled."
                throw ce
            } catch (e: Exception) {
                val msg = e.message ?: "Eval failed"
                _evalProgressText.value = "Error: $msg"
                _statusBanner.value = "Agent evals failed: $msg"
            } finally {
                _evalRunning.value = false
            }
        }
    }

    fun cancelAgentEvals() {
        evalJob?.cancel()
        evalJob = null
    }

    fun saveGitHubToken(username: String, token: String) {
        val cleanToken = token.trim()
        val cleanUser = username.trim()
        if (cleanToken.isEmpty() && !container.gitEngine.hasGitHubToken()) {
            _statusBanner.value = "Enter your GitHub Personal Access Token."
            return
        }
        viewModelScope.launch {
            _isVerifyingGitHub.value = true
            try {
                if (cleanToken.isNotEmpty()) {
                    container.gitEngine.verifyGitHubToken(cleanToken).fold(
                        onSuccess = { verifiedLogin ->
                            val resolvedUser = verifiedLogin.ifBlank { cleanUser.ifBlank { "git" } }
                            container.gitEngine.saveGitHubCredentials(resolvedUser, cleanToken)
                            _vaultVersion.value++
                            _hasGitHubToken.value = true
                            _gitHubUsername.value = resolvedUser
                            _statusBanner.value = "Connected GitHub as @$resolvedUser."
                        },
                        onFailure = { err ->
                            _statusBanner.value = "GitHub verification failed: ${err.message}"
                        }
                    )
                } else {
                    val savedToken = container.vault.getSecret(com.example.runtime.GitEngine.GITHUB_PAT_ALIAS).orEmpty()
                    val resolvedUser = cleanUser.ifBlank { container.gitEngine.getGitHubUsername() }
                    container.gitEngine.saveGitHubCredentials(resolvedUser, savedToken)
                    _vaultVersion.value++
                    _hasGitHubToken.value = savedToken.isNotBlank()
                    _gitHubUsername.value = resolvedUser
                    _statusBanner.value = "GitHub username updated to @$resolvedUser."
                }
            } finally {
                _isVerifyingGitHub.value = false
            }
        }
    }

    fun disconnectGitHubAccount() {
        container.gitEngine.clearGitHubCredentials()
        _vaultVersion.value++
        _hasGitHubToken.value = false
        _gitHubUsername.value = ""
        _statusBanner.value = "GitHub account disconnected."
    }

    fun clearAllStoredKeys() {
        container.vault.clearAllSecrets()
        container.apiKeyPoolManager.clearAllCooldowns()
        _vaultVersion.value++
        _hasGitHubToken.value = false
        _gitHubUsername.value = ""
        _statusBanner.value = "All keys cleared."
    }

    fun wipeAllLocalAppData() {
        viewModelScope.launch(Dispatchers.IO) {
            // 1. Stop all active agent runs, preview server, and terminal/background processes
            container.agentRunController.cancelActiveRun()
            container.livePreviewServer.stop()
            container.terminalEngine.stopActiveProcess()
            container.terminalEngine.processManager.stopAll()
            container.permissionGate.clearSessionApprovals()

            // 2. Wipe secrets, cooldowns, checkpoints, and preview logs
            container.vault.clearAllSecrets()
            container.apiKeyPoolManager.clearAllCooldowns()
            _vaultVersion.value++
            _hasGitHubToken.value = false
            _gitHubUsername.value = ""
            container.checkpointManager.clearAllCheckpoints()

            // 3. Wipe Room tables and restore clean starter defaults
            db.agentSessionDao().deleteAllCompactions()
            db.agentSessionDao().deleteAllMessages()
            db.agentSessionDao().deleteAllSessions()
            db.mcpServerDao().deleteAll()
            db.skillDao().deleteAll()
            db.skillDao().upsertAll(com.example.agent.SkillManager.defaultStarterSkills().map { it.copy(isEnabled = false) })
            db.customAgentDao().deleteAll()
            db.customAgentDao().upsertAll(com.example.agent.AgentCatalog.builtInSpecialists())
            db.projectDao().deleteAll()
            db.providerDao().deleteAll()
            db.providerDao().upsertAll(ProviderType.defaultStarterConfigs())

            // 4. Delete app-managed workspaces, SAF staging mirrors, and imported skills on disk
            runCatching {
                container.fileSystem.workspacesRootDir().listFiles()?.forEach { it.deleteRecursively() }
            }
            runCatching {
                container.fileSystem.stagingRootDir().listFiles()?.forEach { it.deleteRecursively() }
            }
            runCatching {
                File(container.fileSystem.workspacesRootDir().parentFile, "skills")
                    .takeIf { it.exists() }
                    ?.listFiles()
                    ?.forEach { it.deleteRecursively() }
            }

            // 5. Reset DataStore preferences
            container.preferences.clearAll()
            _statusBanner.value = "Reset complete."
        }
    }

    class Factory(private val container: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = MainViewModel(container) as T
    }
}
