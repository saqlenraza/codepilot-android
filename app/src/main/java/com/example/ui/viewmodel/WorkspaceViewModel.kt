package com.example.ui.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.AppContainer
import com.example.agent.AgentPlanStep
import com.example.agent.ApprovalDecision
import com.example.agent.PendingApprovalRequest
import com.example.agent.PendingHooksTrustRequest
import com.example.ai.LlmMessage
import com.example.data.local.AgentMessageEntity
import com.example.data.local.AgentSessionEntity
import com.example.data.local.CheckpointEntity
import com.example.data.local.McpServerEntity
import com.example.data.local.ProjectEntity
import com.example.data.local.SkillEntity
import com.example.data.prefs.ApprovalMode
import com.example.data.prefs.ReasoningEffort
import com.example.editor.CodeLanguage
import com.example.editor.DiffEngine
import com.example.editor.DiffLine
import com.example.filesystem.CheckpointFileDiff
import com.example.filesystem.SearchMatch
import com.example.filesystem.WorkspaceFileSystem
import com.example.filesystem.WorkspaceNode
import com.example.runtime.GitCommitItem
import com.example.runtime.GitStatusSummary
import com.example.runtime.ManagedProcess
import com.example.runtime.PreviewServerState
import com.example.runtime.RuntimeVerificationEntry
import com.example.runtime.TerminalLine
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import com.example.ui.screens.workspace.formatShellDisplayPath

enum class WorkspacePane(val label: String) {
    AGENT("Chat"),
    EXPLORER("Files"),
    EDITOR("Code"),
    TERMINAL("Shell"),
    GIT("Git"),
    PREVIEW("Preview")
}

data class EditorTab(
    val relativePath: String,
    val fileName: String,
    val language: CodeLanguage,
    val originalContent: String,
    val currentContent: String,
    val undoStack: List<String> = emptyList(),
    val redoStack: List<String> = emptyList()
) {
    val isDirty: Boolean get() = currentContent != originalContent
}

data class WorkspaceUiState(
    val project: ProjectEntity? = null,
    val activePane: WorkspacePane = WorkspacePane.AGENT,
    val nodes: List<WorkspaceNode> = emptyList(),
    val stagedLargeFiles: Set<String> = emptySet(),
    val stagingFilePath: String? = null,
    val isLoadingTree: Boolean = false,
    val treeError: String? = null,
    val showHiddenFiles: Boolean = false,
    val fileFilterQuery: String = "",
    val contentSearchQuery: String = "",
    val searchMatches: List<SearchMatch> = emptyList(),
    val openTabs: List<EditorTab> = emptyList(),
    val activeTabPath: String? = null,
    val showDiffView: Boolean = false,
    val activeDiffLines: List<DiffLine> = emptyList(),
    val sessions: List<AgentSessionEntity> = emptyList(),
    val activeSessionId: String? = null,
    val messages: List<AgentMessageEntity> = emptyList(),
    val isAgentRunning: Boolean = false,
    val agentStatusText: String = "",
    val agentStreamingText: String = "",
    val agentPlanSteps: List<AgentPlanStep> = emptyList(),
    val agentStartedAtMs: Long = 0L,
    val terminalLines: List<TerminalLine> = emptyList(),
    val terminalWorkingDir: String = "",
    val isTerminalRunning: Boolean = false,
    val backgroundProcesses: List<ManagedProcess> = emptyList(),
    val sessionEnvVars: Map<String, String> = emptyMap(),
    val runtimeVerificationResults: List<RuntimeVerificationEntry> = emptyList(),
    val isVerifyingRuntimes: Boolean = false,
    val gitStatus: GitStatusSummary? = null,
    val gitBranches: List<String> = emptyList(),
    val gitCommits: List<GitCommitItem> = emptyList(),
    val gitDiffText: String = "",
    val isGitBusy: Boolean = false,
    val hasGitHubToken: Boolean = false,
    val gitHubUsername: String = "",
    val checkpoints: List<CheckpointEntity> = emptyList(),
    val previewState: PreviewServerState = PreviewServerState(),
    val previewConsoleLogs: List<String> = emptyList(),
    val pendingChatAttachments: List<String> = emptyList(),
    val availableSkills: List<SkillEntity> = emptyList(),
    val selectedSkillIds: List<String> = emptyList(),
    val availableMcpServers: List<McpServerEntity> = emptyList(),
    val selectedMcpIds: List<String> = emptyList(),
    val workspaceMutationTick: Long = 0L,
    val pendingPromptDraft: String? = null,
    val isGeneratingCommitMessage: Boolean = false,
    val generatedCommitMessage: String? = null,
    val toastMessage: String? = null,
    val interruptedRecoveryPrompt: String? = null,
    val pendingHunksByPath: Map<String, List<com.example.editor.DiffHunk>> = emptyMap(),
    val isDeploying: Boolean = false,
    val deployProgressText: String = "",
    val lastDeployResult: com.example.runtime.DeployResult? = null,
    val lastDeployError: String? = null
) {
    val activeTab: EditorTab? get() = openTabs.firstOrNull { it.relativePath == activeTabPath }
    val activePendingHunks: List<com.example.editor.DiffHunk>
        get() = activeTabPath?.let { pendingHunksByPath[it] }.orEmpty()
}

class WorkspaceViewModel(private val container: AppContainer) : ViewModel() {

    private val db = container.database
    private val _uiState = MutableStateFlow(WorkspaceUiState())
    val uiState: StateFlow<WorkspaceUiState> = _uiState.asStateFlow()

    val pendingApproval: StateFlow<PendingApprovalRequest?> = container.permissionGate.pendingRequest
    val pendingHooksTrust: StateFlow<PendingHooksTrustRequest?> = container.permissionGate.pendingHooksTrust

    private var sessionObserverJob: Job? = null
    private var messageObserverJob: Job? = null
    private var observedMessageSessionId: String? = null
    private var checkpointObserverJob: Job? = null
    private var activeTerminalJob: Job? = null
    private var mutationRefreshJob: Job? = null

    init {
        viewModelScope.launch {
            container.agentRunController.runsByProject.collect { runsMap ->
                _uiState.update { state ->
                    val currentProjectId = state.project?.id
                    val run = currentProjectId?.let { runsMap[it] }
                    val runningHere = run != null && run.isRunning
                    state.copy(
                        isAgentRunning = runningHere,
                        agentStatusText = if (runningHere) run.statusText else "",
                        agentStreamingText = if (runningHere) run.streamingText else "",
                        agentPlanSteps = if (runningHere) run.planSteps else state.agentPlanSteps.takeIf { it.isNotEmpty() && it.all { s -> s.status == "completed" } }.orEmpty(),
                        agentStartedAtMs = if (runningHere) run.startedAtMs else 0L
                    )
                }
            }
        }
        viewModelScope.launch {
            container.agentRunController.workspaceMutated.collect { mutatedProjectId ->
                if (mutatedProjectId == _uiState.value.project?.id) {
                    mutationRefreshJob?.cancel()
                    mutationRefreshJob = viewModelScope.launch {
                        delay(350L)
                        if (mutatedProjectId != _uiState.value.project?.id) return@launch
                        _uiState.update { it.copy(workspaceMutationTick = it.workspaceMutationTick + 1L) }
                        refreshFileTree()
                        reloadOpenTabsFromDisk()
                        refreshGit()
                    }
                }
            }
        }
        viewModelScope.launch {
            container.agentRunController.events.collect { msg ->
                _uiState.update { it.copy(toastMessage = msg) }
            }
        }
        viewModelScope.launch {
            db.skillDao().observeAll().collect { skillsList ->
                val validIds = skillsList.map { it.id }.toSet()
                _uiState.update { state ->
                    state.copy(
                        availableSkills = skillsList,
                        selectedSkillIds = state.selectedSkillIds.filter { it in validIds }
                    )
                }
            }
        }
        viewModelScope.launch {
            db.mcpServerDao().observeAll().collect { mcpList ->
                val validIds = mcpList.map { it.id }.toSet()
                _uiState.update { state ->
                    state.copy(
                        availableMcpServers = mcpList,
                        selectedMcpIds = state.selectedMcpIds.filter { it in validIds }
                    )
                }
            }
        }
        viewModelScope.launch {
            container.terminalEngine.processManager.processes.collect { allProcs ->
                _uiState.update { state ->
                    val pid = state.project?.id ?: return@update state
                    state.copy(backgroundProcesses = allProcs.filter { it.projectId == pid })
                }
            }
        }
    }

    fun clearToast() {
        _uiState.update { it.copy(toastMessage = null) }
    }

    fun selectPane(pane: WorkspacePane) {
        _uiState.value.project?.id?.let { lastPaneByProject[it] = pane }
        _uiState.update { it.copy(activePane = pane) }
        if (pane == WorkspacePane.GIT) refreshGit()
    }

    fun loadProject(projectId: String, initialPane: WorkspacePane = WorkspacePane.AGENT) {
        viewModelScope.launch {
            val project = db.projectDao().getById(projectId)
            if (project == null) {
                _uiState.update { it.copy(treeError = "Project not found in local database.") }
                return@launch
            }
            observedMessageSessionId = null
            messageObserverJob?.cancel()
            val prefs = container.preferences.preferencesFlow.first()
            val live = container.agentRunController.runsByProject.value[project.id]
            val runningHere = live != null && live.isRunning
            val currentSkills = _uiState.value.availableSkills
            val currentMcps = _uiState.value.availableMcpServers
            val projectProcs = container.terminalEngine.processManager.processes.value.filter { it.projectId == project.id }
            val sessionEnv = container.terminalEngine.getEnvVars(project.id)
            val projectRootPath = project.stagingPath ?: project.locationUriOrPath
            val savedCwd = formatShellDisplayPath(
                rawPath = container.terminalEngine.getCurrentWorkingDir(
                    project.id,
                    File(projectRootPath)
                ).absolutePath,
                projectRootPath = projectRootPath,
                projectName = project.displayName
            )
            val resolvedPane = if (initialPane != WorkspacePane.AGENT) {
                initialPane
            } else {
                lastPaneByProject[project.id] ?: initialPane
            }
            _uiState.value = WorkspaceUiState(
                project = project,
                activePane = resolvedPane,
                showHiddenFiles = prefs.showHiddenFiles,
                terminalWorkingDir = savedCwd,
                backgroundProcesses = projectProcs,
                sessionEnvVars = sessionEnv,
                isAgentRunning = runningHere,
                agentStatusText = if (runningHere) live.statusText else "",
                agentStreamingText = if (runningHere) live.streamingText else "",
                agentPlanSteps = if (runningHere) live.planSteps else emptyList(),
                agentStartedAtMs = if (runningHere) live.startedAtMs else 0L,
                previewConsoleLogs = container.previewConsoleStore.getLogs(project.id),
                hasGitHubToken = container.gitEngine.hasGitHubToken(),
                gitHubUsername = container.gitEngine.getGitHubUsername(),
                availableSkills = currentSkills,
                availableMcpServers = currentMcps
            )
            observeProjectStreams(project)
            refreshFileTree()
            refreshGit()
            val activeIds = container.agentRunController.runsByProject.value.keys
            runCatching {
                com.example.runtime.TaskRecoveryWorker.reconcileOrphanedSessions(db, activeIds)
            }
        }
    }

    private fun observeProjectStreams(project: ProjectEntity) {
        sessionObserverJob?.cancel()
        sessionObserverJob = viewModelScope.launch {
            db.agentSessionDao().observeByProject(project.id).collect { list ->
                var chosenId: String? = null
                _uiState.update { state ->
                    val currentSession = state.activeSessionId
                    val resolved = if (currentSession != null && list.any { it.id == currentSession }) {
                        currentSession
                    } else {
                        list.firstOrNull()?.id
                    }
                    chosenId = resolved
                    val chosenSession = list.firstOrNull { it.id == resolved }
                    val interruptedPrompt = if (
                        chosenSession?.recoveryState == com.example.runtime.TaskRecoveryWorker.RECOVERY_INTERRUPTED &&
                        !state.isAgentRunning
                    ) {
                        chosenSession.recoveryPrompt?.takeIf { it.isNotBlank() } ?: chosenSession.title
                    } else {
                        null
                    }
                    state.copy(
                        sessions = list,
                        activeSessionId = resolved,
                        interruptedRecoveryPrompt = interruptedPrompt
                    )
                }
                val targetSessionId = chosenId
                if (targetSessionId != null) {
                    if (observedMessageSessionId != targetSessionId) {
                        observeMessages(targetSessionId)
                    }
                } else {
                    observedMessageSessionId = null
                    messageObserverJob?.cancel()
                    createNewSession()
                }
            }
        }

        checkpointObserverJob?.cancel()
        checkpointObserverJob = viewModelScope.launch {
            db.checkpointDao().observeByProject(project.id).collect { cps ->
                _uiState.update { it.copy(checkpoints = cps) }
            }
        }
    }

    private fun observeMessages(sessionId: String) {
        if (observedMessageSessionId == sessionId && messageObserverJob?.isActive == true) return
        observedMessageSessionId = sessionId
        messageObserverJob?.cancel()
        messageObserverJob = viewModelScope.launch {
            db.agentSessionDao().observeMessages(sessionId).collect { msgs ->
                _uiState.update { it.copy(messages = msgs) }
            }
        }
    }

    // --- File Explorer ---

    fun refreshFileTree() {
        val project = _uiState.value.project ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingTree = true, treeError = null) }
            container.fileSystem.listTree(project, includeHidden = _uiState.value.showHiddenFiles).fold(
                onSuccess = { nodes ->
                    val stagedLarge = if (project.accessMode == WorkspaceFileSystem.ACCESS_SAF) {
                        nodes.filter {
                            !it.isDirectory &&
                                it.sizeBytes > WorkspaceFileSystem.DEFAULT_EAGER_MIRROR_LIMIT_BYTES &&
                                container.fileSystem.isFileStaged(project, it.relativePath)
                        }.map { it.relativePath }.toSet()
                    } else {
                        emptySet()
                    }
                    _uiState.update {
                        it.copy(
                            nodes = nodes,
                            stagedLargeFiles = stagedLarge,
                            isLoadingTree = false
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isLoadingTree = false,
                            treeError = err.message ?: "Unable to read project directory."
                        )
                    }
                }
            )
        }
    }

    fun stageLargeFileForShell(relativePath: String) {
        val project = _uiState.value.project ?: return
        if (_uiState.value.stagingFilePath != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(stagingFilePath = relativePath) }
            container.fileSystem.stageFile(project, relativePath).fold(
                onSuccess = { staged ->
                    val sizeLabel = WorkspaceFileSystem.formatSizeMb(staged.sizeBytes)
                    _uiState.update {
                        it.copy(
                            stagingFilePath = null,
                            stagedLargeFiles = it.stagedLargeFiles + staged.relativePath,
                            toastMessage = "Staged ${staged.relativePath} ($sizeLabel) for shell."
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            stagingFilePath = null,
                            toastMessage = "Stage failed: ${err.message}"
                        )
                    }
                }
            )
        }
    }

    fun toggleHiddenFiles() {
        val next = !_uiState.value.showHiddenFiles
        _uiState.update { it.copy(showHiddenFiles = next) }
        viewModelScope.launch { container.preferences.setShowHiddenFiles(next) }
        refreshFileTree()
    }

    fun updateFileFilter(query: String) {
        _uiState.update { it.copy(fileFilterQuery = query) }
    }

    fun runContentSearch(query: String) {
        val project = _uiState.value.project ?: return
        _uiState.update { it.copy(contentSearchQuery = query) }
        if (query.isBlank()) {
            _uiState.update { it.copy(searchMatches = emptyList()) }
            return
        }
        viewModelScope.launch {
            val matches = container.fileSystem.searchFiles(project, query).getOrDefault(emptyList())
            _uiState.update { it.copy(searchMatches = matches) }
        }
    }

    fun createNewFile(relativePath: String, initialContent: String = "") {
        val project = _uiState.value.project ?: return
        viewModelScope.launch {
            container.fileSystem.writeFile(project, relativePath, initialContent).fold(
                onSuccess = {
                    refreshFileTree()
                    openFile(relativePath)
                    _uiState.update { it.copy(toastMessage = "Created $relativePath") }
                },
                onFailure = { err -> _uiState.update { it.copy(toastMessage = "Create failed: ${err.message}") } }
            )
        }
    }

    fun createNewFolder(relativePath: String) {
        val project = _uiState.value.project ?: return
        viewModelScope.launch {
            container.fileSystem.createDirectory(project, relativePath).fold(
                onSuccess = {
                    refreshFileTree()
                    _uiState.update { it.copy(toastMessage = "Created folder $relativePath") }
                },
                onFailure = { err -> _uiState.update { it.copy(toastMessage = "Folder create failed: ${err.message}") } }
            )
        }
    }

    fun renameNode(relativePath: String, newName: String) {
        val project = _uiState.value.project ?: return
        viewModelScope.launch {
            container.fileSystem.renamePath(project, relativePath, newName).fold(
                onSuccess = { updatedPath ->
                    _uiState.update { state ->
                        val updatedTabs = state.openTabs.map { tab ->
                            if (tab.relativePath == relativePath) {
                                tab.copy(
                                    relativePath = updatedPath,
                                    fileName = updatedPath.substringAfterLast('/'),
                                    language = CodeLanguage.fromPath(updatedPath)
                                )
                            } else tab
                        }
                        state.copy(
                            openTabs = updatedTabs,
                            activeTabPath = if (state.activeTabPath == relativePath) updatedPath else state.activeTabPath,
                            toastMessage = "Renamed to $updatedPath"
                        )
                    }
                    refreshFileTree()
                },
                onFailure = { err -> _uiState.update { it.copy(toastMessage = "Rename failed: ${err.message}") } }
            )
        }
    }

    fun deleteNode(relativePath: String) {
        val project = _uiState.value.project ?: return
        viewModelScope.launch {
            container.fileSystem.deletePath(project, relativePath).fold(
                onSuccess = {
                    _uiState.update { state ->
                        val remaining = state.openTabs.filterNot { it.relativePath == relativePath }
                        state.copy(
                            openTabs = remaining,
                            activeTabPath = if (state.activeTabPath == relativePath) remaining.lastOrNull()?.relativePath else state.activeTabPath,
                            toastMessage = "Deleted $relativePath"
                        )
                    }
                    refreshFileTree()
                },
                onFailure = { err -> _uiState.update { it.copy(toastMessage = "Delete failed: ${err.message}") } }
            )
        }
    }

    fun importFileIntoProject(uri: Uri, fileName: String) {
        val project = _uiState.value.project ?: return
        viewModelScope.launch {
            container.fileSystem.importSingleFile(project, uri, fileName).fold(
                onSuccess = { savedName ->
                    refreshFileTree()
                    _uiState.update { it.copy(toastMessage = "Imported '$savedName'") }
                },
                onFailure = { err -> _uiState.update { it.copy(toastMessage = "Import failed: ${err.message}") } }
            )
        }
    }

    fun importMultipleFiles(items: List<Pair<Uri, String>>) {
        val project = _uiState.value.project ?: return
        if (items.isEmpty()) return
        viewModelScope.launch {
            var count = 0
            items.forEach { (uri, name) ->
                if (container.fileSystem.importSingleFile(project, uri, name).isSuccess) count++
            }
            refreshFileTree()
            _uiState.update { it.copy(toastMessage = "Imported $count file(s)") }
        }
    }

    fun importChatAttachments(items: List<Pair<Uri, String>>, targetSubfolder: String = "") {
        val project = _uiState.value.project ?: return
        if (items.isEmpty()) return
        viewModelScope.launch {
            val importedPaths = mutableListOf<String>()
            items.forEach { (uri, name) ->
                container.fileSystem.importSingleFile(project, uri, name, targetSubfolder).onSuccess { rel ->
                    importedPaths.add(rel)
                }
            }
            if (importedPaths.isNotEmpty()) {
                refreshFileTree()
                _uiState.update { state ->
                    state.copy(
                        pendingChatAttachments = (state.pendingChatAttachments + importedPaths).distinct(),
                        toastMessage = "Added ${importedPaths.size} item(s) to project."
                    )
                }
            } else {
                _uiState.update { it.copy(toastMessage = "Could not import selected item(s).") }
            }
        }
    }

    fun removeChatAttachment(relativePath: String) {
        _uiState.update { state ->
            state.copy(pendingChatAttachments = state.pendingChatAttachments.filterNot { it == relativePath })
        }
    }

    fun syncSafStagingBack() {
        val project = _uiState.value.project ?: return
        viewModelScope.launch {
            container.fileSystem.syncStagingBackToSaf(project).fold(
                onSuccess = { report ->
                    val conflictNote = if (report.conflicts.isEmpty()) "" else " (${report.conflicts.size} conflicts skipped)"
                    _uiState.update { it.copy(toastMessage = "Synced ${report.pushedFiles} file(s) to original SAF folder$conflictNote.") }
                    refreshFileTree()
                },
                onFailure = { err -> _uiState.update { it.copy(toastMessage = "SAF sync note: ${err.message}") } }
            )
        }
    }

    fun exportProjectZip(destUri: Uri) {
        val project = _uiState.value.project ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(toastMessage = "Packaging project ZIP...") }
            container.fileSystem.exportProjectToZip(project, destUri).fold(
                onSuccess = { count ->
                    _uiState.update {
                        it.copy(toastMessage = "Downloaded project ZIP ($count file(s)).")
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(toastMessage = "ZIP export failed: ${err.message}")
                    }
                }
            )
        }
    }

    // --- Code Editor ---

    fun openFile(relativePath: String) {
        val project = _uiState.value.project ?: return
        val existing = _uiState.value.openTabs.firstOrNull { it.relativePath == relativePath }
        if (existing != null) {
            _uiState.update { it.copy(activeTabPath = relativePath, activePane = WorkspacePane.EDITOR) }
            return
        }
        viewModelScope.launch {
            container.fileSystem.readFile(project, relativePath).fold(
                onSuccess = { content ->
                    val tab = EditorTab(
                        relativePath = relativePath,
                        fileName = relativePath.substringAfterLast('/'),
                        language = CodeLanguage.fromPath(relativePath),
                        originalContent = content,
                        currentContent = content
                    )
                    _uiState.update { state ->
                        val tabs = if (state.openTabs.any { it.relativePath == relativePath }) {
                            state.openTabs
                        } else {
                            state.openTabs + tab
                        }
                        state.copy(
                            openTabs = tabs,
                            activeTabPath = relativePath,
                            activePane = WorkspacePane.EDITOR,
                            showDiffView = false
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update { it.copy(toastMessage = err.message ?: "Unable to open file.") }
                }
            )
        }
    }

    fun selectTab(relativePath: String) {
        _uiState.update { state ->
            val tab = state.openTabs.firstOrNull { it.relativePath == relativePath } ?: return@update state
            val diff = if (state.showDiffView) DiffEngine.computeUnifiedDiff(tab.originalContent, tab.currentContent) else emptyList()
            state.copy(activeTabPath = relativePath, activeDiffLines = diff)
        }
    }

    fun closeTab(relativePath: String) {
        _uiState.update { state ->
            val remaining = state.openTabs.filterNot { it.relativePath == relativePath }
            val nextActive = if (state.activeTabPath == relativePath) remaining.lastOrNull()?.relativePath else state.activeTabPath
            state.copy(openTabs = remaining, activeTabPath = nextActive, showDiffView = false)
        }
    }

    fun updateActiveTabContent(newText: String) {
        _uiState.update { state ->
            val activePath = state.activeTabPath ?: return@update state
            val updated = state.openTabs.map { tab ->
                if (tab.relativePath == activePath && tab.currentContent != newText) {
                    tab.copy(
                        undoStack = (tab.undoStack + tab.currentContent).takeLast(40),
                        redoStack = emptyList(),
                        currentContent = newText
                    )
                } else tab
            }
            state.copy(openTabs = updated)
        }
    }

    fun undoActiveTab() {
        _uiState.update { state ->
            val activePath = state.activeTabPath ?: return@update state
            val updated = state.openTabs.map { tab ->
                if (tab.relativePath == activePath && tab.undoStack.isNotEmpty()) {
                    val previous = tab.undoStack.last()
                    tab.copy(
                        currentContent = previous,
                        undoStack = tab.undoStack.dropLast(1),
                        redoStack = (tab.redoStack + tab.currentContent).takeLast(40)
                    )
                } else tab
            }
            state.copy(openTabs = updated)
        }
    }

    fun redoActiveTab() {
        _uiState.update { state ->
            val activePath = state.activeTabPath ?: return@update state
            val updated = state.openTabs.map { tab ->
                if (tab.relativePath == activePath && tab.redoStack.isNotEmpty()) {
                    val next = tab.redoStack.last()
                    tab.copy(
                        currentContent = next,
                        redoStack = tab.redoStack.dropLast(1),
                        undoStack = (tab.undoStack + tab.currentContent).takeLast(40)
                    )
                } else tab
            }
            state.copy(openTabs = updated)
        }
    }

    fun findAndReplaceInActiveTab(find: String, replace: String, replaceAll: Boolean) {
        val tab = _uiState.value.activeTab ?: return
        if (find.isEmpty()) return
        val next = if (replaceAll) tab.currentContent.replace(find, replace) else tab.currentContent.replaceFirst(find, replace)
        if (next == tab.currentContent) {
            _uiState.update { it.copy(toastMessage = "No occurrences of '$find' found.") }
        } else {
            updateActiveTabContent(next)
            _uiState.update { it.copy(toastMessage = if (replaceAll) "Replaced all occurrences." else "Replaced first occurrence.") }
        }
    }

    fun toggleDiffView() {
        _uiState.update { state ->
            val tab = state.activeTab ?: return@update state
            val nextShow = !state.showDiffView
            val lines = if (nextShow) DiffEngine.computeUnifiedDiff(tab.originalContent, tab.currentContent) else emptyList()
            val nextHunks = if (nextShow) {
                state.pendingHunksByPath + (tab.relativePath to DiffEngine.computeDiffHunks(tab.originalContent, tab.currentContent))
            } else {
                state.pendingHunksByPath - tab.relativePath
            }
            state.copy(
                showDiffView = nextShow,
                activeDiffLines = lines,
                pendingHunksByPath = nextHunks
            )
        }
    }

    fun acceptDiffHunk(hunkId: String) {
        updateSingleHunkStatus(hunkId, com.example.editor.DiffHunkStatus.ACCEPTED)
    }

    fun rejectDiffHunk(hunkId: String) {
        updateSingleHunkStatus(hunkId, com.example.editor.DiffHunkStatus.REJECTED)
    }

    private fun updateSingleHunkStatus(hunkId: String, status: com.example.editor.DiffHunkStatus) {
        _uiState.update { state ->
            val tab = state.activeTab ?: return@update state
            val currentHunks = state.pendingHunksByPath[tab.relativePath]
                ?: DiffEngine.computeDiffHunks(tab.originalContent, tab.currentContent)
            val updatedHunks = currentHunks.map { if (it.id == hunkId) it.copy(status = status) else it }
            val resolvedText = DiffEngine.resolveContentWithHunkStates(
                oldText = tab.originalContent,
                hunks = updatedHunks,
                keepPendingAsNew = true
            )
            val updatedTabs = state.openTabs.map {
                if (it.relativePath == tab.relativePath) {
                    it.copy(currentContent = resolvedText)
                } else it
            }
            state.copy(
                openTabs = updatedTabs,
                pendingHunksByPath = state.pendingHunksByPath + (tab.relativePath to updatedHunks),
                activeDiffLines = DiffEngine.computeUnifiedDiff(tab.originalContent, resolvedText)
            )
        }
    }

    fun acceptAllDiffHunks() {
        val project = _uiState.value.project ?: return
        val tab = _uiState.value.activeTab ?: return
        viewModelScope.launch {
            container.checkpointManager.createCheckpoint(
                project = project,
                label = "Accept diff ${tab.fileName}",
                summary = "Accepted all diff hunks for ${tab.relativePath}",
                targetFiles = listOf(tab.relativePath),
                sessionId = _uiState.value.activeSessionId
            )
            container.fileSystem.writeFile(project, tab.relativePath, tab.currentContent).fold(
                onSuccess = {
                    _uiState.update { state ->
                        state.copy(
                            openTabs = state.openTabs.map {
                                if (it.relativePath == tab.relativePath) {
                                    it.copy(originalContent = tab.currentContent)
                                } else it
                            },
                            pendingHunksByPath = state.pendingHunksByPath - tab.relativePath,
                            showDiffView = false,
                            activeDiffLines = emptyList(),
                            toastMessage = "Accepted all changes in ${tab.fileName}."
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update { it.copy(toastMessage = "Save failed: ${err.message}") }
                }
            )
        }
    }

    fun rejectAllDiffHunks() {
        _uiState.update { state ->
            val tab = state.activeTab ?: return@update state
            state.copy(
                openTabs = state.openTabs.map {
                    if (it.relativePath == tab.relativePath) {
                        it.copy(currentContent = it.originalContent)
                    } else it
                },
                pendingHunksByPath = state.pendingHunksByPath - tab.relativePath,
                showDiffView = false,
                activeDiffLines = emptyList(),
                toastMessage = "Reverted changes in ${tab.fileName}."
            )
        }
    }

    fun resumeInterruptedTask() {
        val prompt = _uiState.value.interruptedRecoveryPrompt?.trim().orEmpty()
        val sessionId = _uiState.value.activeSessionId
        if (prompt.isEmpty()) return
        viewModelScope.launch {
            if (!sessionId.isNullOrBlank()) {
                db.agentSessionDao().updateRecoveryState(
                    sessionId = sessionId,
                    state = com.example.runtime.TaskRecoveryWorker.RECOVERY_IDLE,
                    prompt = null,
                    error = null
                )
            }
            _uiState.update { it.copy(interruptedRecoveryPrompt = null) }
            sendAgentPrompt("Continue from where the previous interrupted run stopped without repeating completed edits: $prompt")
        }
    }

    fun dismissRecoveryBanner() {
        val sessionId = _uiState.value.activeSessionId
        _uiState.update { it.copy(interruptedRecoveryPrompt = null) }
        if (!sessionId.isNullOrBlank()) {
            viewModelScope.launch {
                db.agentSessionDao().updateRecoveryState(
                    sessionId = sessionId,
                    state = com.example.runtime.TaskRecoveryWorker.RECOVERY_IDLE,
                    prompt = null,
                    error = null
                )
            }
        }
    }

    fun saveCapturedCameraBitmap(bitmap: android.graphics.Bitmap) {
        val project = _uiState.value.project ?: return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val rootPath = project.stagingPath ?: project.locationUriOrPath
                val attachDir = java.io.File(rootPath, ".codepilot_attachments")
                attachDir.mkdirs()
                val fileName = "capture_${System.currentTimeMillis()}.png"
                val outFile = java.io.File(attachDir, fileName)
                java.io.FileOutputStream(outFile).use { fos ->
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 92, fos)
                }
                val relPath = ".codepilot_attachments/$fileName"
                _uiState.update { state ->
                    state.copy(
                        pendingChatAttachments = (state.pendingChatAttachments + relPath).distinct(),
                        toastMessage = "Photo attached for Vision-to-Code."
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(toastMessage = "Could not save camera photo: ${err.message}") }
            }
        }
    }

    fun hasDeployToken(provider: com.example.runtime.DeployProvider): Boolean =
        container.deploymentEngine.hasToken(provider)

    fun saveDeployToken(provider: com.example.runtime.DeployProvider, rawToken: String) {
        container.deploymentEngine.saveToken(provider, rawToken)
    }

    fun deployProject(
        provider: com.example.runtime.DeployProvider,
        siteName: String,
        ownerRepo: String
    ) {
        val project = _uiState.value.project ?: return
        val dirPath = project.stagingPath ?: project.locationUriOrPath
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isDeploying = true,
                    deployProgressText = "Preparing ${provider.displayName} deployment...",
                    lastDeployError = null,
                    lastDeployResult = null
                )
            }
            val request = com.example.runtime.DeployRequest(
                provider = provider,
                projectDir = java.io.File(dirPath),
                siteName = siteName.ifBlank { project.displayName },
                githubOwnerRepo = ownerRepo
            )
            container.deploymentEngine.deploy(request) { progress ->
                _uiState.update { it.copy(deployProgressText = progress) }
            }.fold(
                onSuccess = { result ->
                    _uiState.update {
                        it.copy(
                            isDeploying = false,
                            deployProgressText = "",
                            lastDeployResult = result,
                            toastMessage = "Live at ${result.liveUrl}"
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isDeploying = false,
                            deployProgressText = "",
                            lastDeployError = err.message ?: "Deployment failed."
                        )
                    }
                }
            )
        }
    }

    fun clearDeployStatus() {
        _uiState.update { it.copy(lastDeployError = null, lastDeployResult = null, deployProgressText = "") }
    }

    fun saveActiveTab() {
        val project = _uiState.value.project ?: return
        val tab = _uiState.value.activeTab ?: return
        viewModelScope.launch {
            if (tab.isDirty) {
                container.checkpointManager.createCheckpoint(
                    project = project,
                    label = "Before editing ${tab.fileName}",
                    summary = "Manual edit to ${tab.relativePath}",
                    targetFiles = listOf(tab.relativePath),
                    sessionId = _uiState.value.activeSessionId
                )
            }
            container.fileSystem.writeFile(project, tab.relativePath, tab.currentContent).fold(
                onSuccess = {
                    _uiState.update { state ->
                        val updated = state.openTabs.map {
                            if (it.relativePath == tab.relativePath) it.copy(originalContent = tab.currentContent) else it
                        }
                        state.copy(
                            openTabs = updated,
                            activeDiffLines = emptyList(),
                            workspaceMutationTick = state.workspaceMutationTick + 1L,
                            toastMessage = "Saved ${tab.fileName} to original project folder."
                        )
                    }
                    refreshGit()
                },
                onFailure = { err ->
                    _uiState.update { it.copy(toastMessage = "Save failed: ${err.message}") }
                }
            )
        }
    }

    private fun reloadOpenTabsFromDisk(forceOverwriteDirty: Boolean = false) {
        val project = _uiState.value.project ?: return
        viewModelScope.launch {
            val currentTabs = _uiState.value.openTabs
            val reloaded = currentTabs.mapNotNull { tab ->
                val disk = container.fileSystem.readFile(project, tab.relativePath).getOrNull()
                when {
                    disk == null && forceOverwriteDirty -> null // file was deleted by undo
                    disk != null && (forceOverwriteDirty || !tab.isDirty) ->
                        tab.copy(originalContent = disk, currentContent = disk, undoStack = emptyList(), redoStack = emptyList())
                    else -> tab
                }
            }
            _uiState.update { state ->
                val nextActive = if (reloaded.any { it.relativePath == state.activeTabPath }) {
                    state.activeTabPath
                } else {
                    reloaded.lastOrNull()?.relativePath
                }
                state.copy(openTabs = reloaded, activeTabPath = nextActive)
            }
        }
    }

    // --- AI Coding Agent ---

    fun createNewSession(title: String = "Coding Session") {
        val project = _uiState.value.project ?: return
        viewModelScope.launch {
            val prefs = container.preferences.preferencesFlow.first()
            val session = AgentSessionEntity(
                id = UUID.randomUUID().toString(),
                projectId = project.id,
                title = title,
                agentId = "agent_auto",
                approvalMode = prefs.approvalMode.name,
                reasoningEffort = prefs.reasoningEffort.name
            )
            db.agentSessionDao().upsertSession(session)
            _uiState.update { it.copy(activeSessionId = session.id) }
            observeMessages(session.id)
        }
    }

    fun selectSession(sessionId: String) {
        _uiState.update { it.copy(activeSessionId = sessionId) }
        observeMessages(sessionId)
    }

    fun updateSessionApprovalMode(mode: ApprovalMode) {
        viewModelScope.launch {
            val isFull = mode == ApprovalMode.FULL_ACCESS
            container.permissionGate.setAlwaysAllowOverride(isFull)
            container.preferences.setAllowAllPermissions(isFull)
            container.preferences.setApprovalMode(mode)
            val sid = _uiState.value.activeSessionId ?: return@launch
            val s = db.agentSessionDao().getSession(sid) ?: return@launch
            db.agentSessionDao().upsertSession(s.copy(approvalMode = mode.name))
        }
    }

    fun updateSessionReasoning(effort: ReasoningEffort) {
        val sid = _uiState.value.activeSessionId ?: return
        viewModelScope.launch {
            container.preferences.setReasoningEffort(effort)
            val s = db.agentSessionDao().getSession(sid) ?: return@launch
            db.agentSessionDao().upsertSession(s.copy(reasoningEffort = effort.name))
        }
    }

    fun toggleChatSkillSelection(skillId: String) {
        _uiState.update { state ->
            val next = if (skillId in state.selectedSkillIds) state.selectedSkillIds - skillId else state.selectedSkillIds + skillId
            state.copy(selectedSkillIds = next)
        }
    }

    fun attachChatSkill(skillId: String) {
        _uiState.update { state ->
            if (skillId in state.selectedSkillIds) state else state.copy(selectedSkillIds = state.selectedSkillIds + skillId)
        }
    }

    fun removeChatSkill(skillId: String) {
        _uiState.update { state ->
            state.copy(selectedSkillIds = state.selectedSkillIds.filterNot { it == skillId })
        }
    }

    fun toggleSkillAlwaysOn(skillId: String, enabled: Boolean) {
        viewModelScope.launch {
            db.skillDao().setEnabled(skillId, enabled)
        }
    }

    fun toggleChatMcpSelection(serverId: String) {
        _uiState.update { state ->
            val next = if (serverId in state.selectedMcpIds) state.selectedMcpIds - serverId else state.selectedMcpIds + serverId
            state.copy(selectedMcpIds = next)
        }
    }

    fun attachChatMcp(serverId: String) {
        _uiState.update { state ->
            if (serverId in state.selectedMcpIds) state else state.copy(selectedMcpIds = state.selectedMcpIds + serverId)
        }
    }

    fun removeChatMcp(serverId: String) {
        _uiState.update { state ->
            state.copy(selectedMcpIds = state.selectedMcpIds.filterNot { it == serverId })
        }
    }

    fun toggleMcpAlwaysOn(serverId: String, enabled: Boolean) {
        viewModelScope.launch {
            db.mcpServerDao().setEnabled(serverId, enabled)
        }
    }

    fun sendAgentPrompt(prompt: String) {
        val rawClean = prompt.trim()
        val snapshot = _uiState.value
        val project = snapshot.project ?: return
        val attachments = snapshot.pendingChatAttachments
        val pickedSkillIds = snapshot.selectedSkillIds
        val pickedSkills = snapshot.availableSkills.filter { it.id in pickedSkillIds }
        val pickedMcpIds = snapshot.selectedMcpIds
        val pickedMcps = snapshot.availableMcpServers.filter { it.id in pickedMcpIds }
        if (rawClean.isEmpty() && attachments.isEmpty() && pickedSkills.isEmpty() && pickedMcps.isEmpty()) return

        // Check live controller ground truth (never drop a message because of a stale UI flag)
        if (container.agentRunController.isProjectRunning(project.id)) {
            _uiState.update {
                it.copy(
                    isAgentRunning = true,
                    pendingPromptDraft = rawClean.ifBlank { it.pendingPromptDraft },
                    toastMessage = "Agent is already running — tap Stop first."
                )
            }
            return
        }

        val finalPrompt = buildString {
            if (pickedMcps.isNotEmpty()) {
                appendLine("[Using MCP: ${pickedMcps.joinToString(", ") { it.name }}]")
            }
            if (pickedSkills.isNotEmpty()) {
                appendLine("[Using skill: ${pickedSkills.joinToString(", ") { it.name }}]")
            }
            if (attachments.isNotEmpty()) {
                appendLine("[Added to project folder: ${attachments.joinToString(", ")}]")
            }
            append(
                rawClean.ifBlank {
                    when {
                        pickedMcps.isNotEmpty() -> "Use the selected MCP server(s) (${pickedMcps.joinToString(", ") { it.name }}) for this project."
                        pickedSkills.isNotEmpty() -> "Apply the selected skill(s) (${pickedSkills.joinToString(", ") { it.name }}) to this project."
                        else -> "Inspect the newly added project files and let me know how you'd like to integrate them."
                    }
                }
            )
        }.trim()

        val imageExts = setOf("png", "jpg", "jpeg", "webp", "gif")
        val attachedImagePaths = attachments.filter { rel ->
            rel.substringAfterLast('.', "").lowercase() in imageExts
        }

        _uiState.update {
            it.copy(
                pendingChatAttachments = emptyList(),
                selectedSkillIds = emptyList(),
                selectedMcpIds = emptyList(),
                agentPlanSteps = emptyList(),
                isAgentRunning = true,
                agentStatusText = "Starting agent...",
                agentStreamingText = "",
                agentStartedAtMs = System.currentTimeMillis()
            )
        }

        val started = container.agentRunController.startRun(
            project = project,
            existingSessionId = snapshot.activeSessionId,
            prompt = finalPrompt,
            useSequentialOrchestration = false,
            selectedSkillIds = pickedSkillIds,
            selectedMcpIds = pickedMcpIds,
            attachedImagePaths = attachedImagePaths,
            activeOpenFilePath = snapshot.activeTabPath,
            onSessionCreated = { newSid ->
                viewModelScope.launch {
                    _uiState.update { it.copy(activeSessionId = newSid) }
                    observeMessages(newSid)
                }
            }
        )

        if (!started) {
            _uiState.update {
                it.copy(
                    isAgentRunning = container.agentRunController.isProjectRunning(project.id),
                    pendingChatAttachments = attachments,
                    selectedSkillIds = pickedSkillIds,
                    selectedMcpIds = pickedMcpIds,
                    pendingPromptDraft = rawClean.ifBlank { it.pendingPromptDraft },
                    toastMessage = "Agent is still stopping — tap Send again."
                )
            }
        }
    }

    fun cancelAgentRun() {
        val projectId = _uiState.value.project?.id ?: return
        _uiState.update {
            it.copy(
                isAgentRunning = false,
                agentStatusText = "",
                agentStreamingText = "",
                agentStartedAtMs = 0L
            )
        }
        container.agentRunController.cancelActiveRun(projectId)
    }

    fun stagePromptInChat(text: String, switchToChat: Boolean = true) {
        if (switchToChat) {
            _uiState.value.project?.id?.let { lastPaneByProject[it] = WorkspacePane.AGENT }
        }
        _uiState.update { state ->
            state.copy(
                activePane = if (switchToChat) WorkspacePane.AGENT else state.activePane,
                pendingPromptDraft = text
            )
        }
    }

    fun consumePendingPromptDraft() {
        _uiState.update { it.copy(pendingPromptDraft = null) }
    }

    fun sendQuickAiPrompt(prompt: String) {
        val clean = prompt.trim()
        if (clean.isEmpty()) return
        val projectId = _uiState.value.project?.id
        projectId?.let { lastPaneByProject[it] = WorkspacePane.AGENT }
        _uiState.update { it.copy(activePane = WorkspacePane.AGENT) }
        val busy = projectId != null && container.agentRunController.isProjectRunning(projectId)
        if (busy) {
            _uiState.update {
                it.copy(
                    pendingPromptDraft = clean,
                    toastMessage = "Agent is busy — prompt staged in Chat input."
                )
            }
            return
        }
        sendAgentPrompt(clean)
    }

    fun askAiAboutFile(action: String, relativePath: String) {
        val prompt = when (action.lowercase()) {
            "explain" -> "Read `$relativePath` and explain clearly how it works, its key functions/components, and any edge cases."
            "fix" -> "Inspect `$relativePath` carefully for bugs, logic errors, or edge cases. Fix any concrete issues you find and verify the changes."
            "refactor" -> "Read `$relativePath` and refactor it for better readability, modularity, and maintainability while preserving exact behavior."
            "tests" -> "Read `$relativePath` and write thorough, focused unit tests covering its core behavior and edge cases."
            else -> "Inspect `$relativePath` and help me improve it."
        }
        sendQuickAiPrompt(prompt)
    }

    fun fixPreviewConsoleErrors(errorLogs: String) {
        val trimmed = errorLogs.trim().take(2500)
        if (trimmed.isEmpty()) return
        sendQuickAiPrompt(
            "Live Preview reported these browser console errors. Inspect the relevant files, fix the root cause, and verify the preview renders cleanly:\n\n```\n$trimmed\n```"
        )
    }

    fun fixTerminalErrors(terminalSnippet: String) {
        val trimmed = terminalSnippet.trim().take(2500)
        if (trimmed.isEmpty()) return
        sendQuickAiPrompt(
            "The terminal command failed with the output below. Diagnose the root cause, fix the project files, and re-verify:\n\n```\n$trimmed\n```"
        )
    }

    fun regenerateAssistantMessage(messageId: String) {
        val projectId = _uiState.value.project?.id ?: return
        if (container.agentRunController.isProjectRunning(projectId)) return
        val activeSid = _uiState.value.activeSessionId ?: return
        val msgs = _uiState.value.messages
        val targetIdx = msgs.indexOfFirst { it.id == messageId }
        if (targetIdx < 0) return
        val precedingUser = msgs.take(targetIdx).lastOrNull { it.role == "USER" } ?: return
        viewModelScope.launch {
            db.agentSessionDao().deleteMessagesFrom(activeSid, precedingUser.timestamp)
            db.agentSessionDao().deleteCompactionsAfter(activeSid, precedingUser.timestamp)
            sendAgentPrompt(precedingUser.content)
        }
    }

    fun editAndResendUserMessage(messageId: String) {
        val projectId = _uiState.value.project?.id ?: return
        if (container.agentRunController.isProjectRunning(projectId)) return
        val activeSid = _uiState.value.activeSessionId ?: return
        val msgs = _uiState.value.messages
        val targetUser = msgs.firstOrNull { it.id == messageId && it.role == "USER" } ?: return
        viewModelScope.launch {
            db.agentSessionDao().deleteMessagesFrom(activeSid, targetUser.timestamp)
            db.agentSessionDao().deleteCompactionsAfter(activeSid, targetUser.timestamp)
            _uiState.update {
                it.copy(
                    pendingPromptDraft = targetUser.content,
                    toastMessage = "Edit your prompt and tap Send."
                )
            }
        }
    }

    fun submitHooksTrustDecision(trust: Boolean) {
        container.permissionGate.submitHooksTrustDecision(trust)
        _uiState.update {
            it.copy(toastMessage = if (trust) "Trusted project hooks." else "Project hooks skipped.")
        }
    }

    fun submitApproval(decision: ApprovalDecision) {
        val pending = container.permissionGate.pendingRequest.value
        when (decision) {
            ApprovalDecision.ALLOW_ALL -> {
                container.permissionGate.setAlwaysAllowOverride(true)
                viewModelScope.launch {
                    container.preferences.setAllowAllPermissions(true)
                }
                _uiState.update { it.copy(toastMessage = "All permissions allowed.") }
            }
            ApprovalDecision.ALWAYS_ALLOW_COMMAND -> {
                val msg = if (pending?.domain != null) {
                    "Always allowed domain ${pending.domain}."
                } else {
                    "Saved command to allow rules."
                }
                _uiState.update { it.copy(toastMessage = msg) }
            }
            ApprovalDecision.ALWAYS_ALLOW_IN_PROJECT -> {
                _uiState.update { it.copy(toastMessage = "Saved project approval rule.") }
            }
            else -> Unit
        }
        container.permissionGate.submitDecision(decision)
    }

    // --- Local Linux Execution Environment & Persistent Terminal ---

    fun runTerminalCommand(command: String, forceBackground: Boolean = false) {
        val clean = command.trim()
        val project = _uiState.value.project ?: return
        if (clean.isEmpty()) return

        val lower = clean.lowercase()
        val autoBackground = forceBackground ||
            (clean.endsWith("&") && !clean.endsWith("&&")) ||
            lower == "npm run dev" ||
            lower.startsWith("npm run dev ") ||
            lower == "npm start" ||
            lower.startsWith("python -m http.server") ||
            lower.startsWith("python3 -m http.server")

        if (autoBackground) {
            viewModelScope.launch {
                val workReport = container.fileSystem.ensurePosixWorkingDirWithReport(project).getOrElse { err ->
                    _uiState.update {
                        it.copy(terminalLines = it.terminalLines + TerminalLine("Error: ${err.message}", isError = true))
                    }
                    return@launch
                }
                val baseDir = workReport.directory
                val cwd = container.terminalEngine.getCurrentWorkingDir(project.id, baseDir)
                val promptHeader = TerminalLine("$ [${cwd.name}] $clean (persistent)")
                val noticeLines = workReport.formatSkippedNotice()
                    ?.lines()
                    ?.filter { it.isNotBlank() }
                    ?.map { TerminalLine(it) }
                    .orEmpty()
                _uiState.update {
                    it.copy(
                        terminalWorkingDir = formatShellDisplayPath(cwd.absolutePath, baseDir.absolutePath, project.displayName),
                        terminalLines = (it.terminalLines + promptHeader + noticeLines).takeLast(500)
                    )
                }
                val stripped = if (clean.endsWith("&") && !clean.endsWith("&&")) clean.dropLast(1).trimEnd() else clean
                val proc = container.terminalEngine.launchBackgroundCommand(
                    projectId = project.id,
                    command = stripped,
                    workingDir = cwd,
                    onLineMirror = { line ->
                        _uiState.update {
                            it.copy(terminalLines = (it.terminalLines + line).takeLast(500))
                        }
                    },
                    onUrlDetected = { url ->
                        _uiState.update {
                            it.copy(toastMessage = "Live server detected at $url — tap Preview to open.")
                        }
                    }
                )
                _uiState.update {
                    it.copy(terminalLines = (it.terminalLines + TerminalLine("[bg #${proc.id} running] ${proc.command}")).takeLast(500))
                }
            }
            return
        }

        activeTerminalJob?.cancel()
        activeTerminalJob = viewModelScope.launch {
            val workReport = container.fileSystem.ensurePosixWorkingDirWithReport(project).getOrElse { err ->
                _uiState.update {
                    it.copy(terminalLines = it.terminalLines + TerminalLine("Error: ${err.message}", isError = true))
                }
                return@launch
            }
            val baseDir = workReport.directory
            val cwd = container.terminalEngine.getCurrentWorkingDir(project.id, baseDir)
            val promptHeader = TerminalLine("$ [${cwd.name}] $clean")
            val noticeLines = workReport.formatSkippedNotice()
                ?.lines()
                ?.filter { it.isNotBlank() }
                ?.map { TerminalLine(it) }
                .orEmpty()
            _uiState.update {
                it.copy(
                    terminalWorkingDir = formatShellDisplayPath(cwd.absolutePath, baseDir.absolutePath, project.displayName),
                    isTerminalRunning = true,
                    terminalLines = (it.terminalLines + promptHeader + noticeLines).takeLast(500)
                )
            }
            try {
                container.terminalEngine.streamCommand(
                    command = clean,
                    workingDir = cwd,
                    projectId = project.id,
                    forceBackground = false,
                    onWorkingDirChanged = { nextDir ->
                        _uiState.update {
                            it.copy(
                                terminalWorkingDir = formatShellDisplayPath(
                                    nextDir.absolutePath,
                                    baseDir.absolutePath,
                                    project.displayName
                                )
                            )
                        }
                    },
                    onLocalServerDetected = { url ->
                        _uiState.update {
                            it.copy(toastMessage = "Local server detected at $url")
                        }
                    }
                ).collect { line ->
                    _uiState.update {
                        it.copy(terminalLines = (it.terminalLines + line).takeLast(500))
                    }
                }
            } finally {
                _uiState.update {
                    it.copy(
                        isTerminalRunning = false,
                        sessionEnvVars = container.terminalEngine.getEnvVars(project.id)
                    )
                }
                refreshFileTree()
                refreshGit()
            }
        }
    }

    fun stopTerminalCommand() {
        container.terminalEngine.stopActiveProcess()
        activeTerminalJob?.cancel()
        _uiState.update {
            it.copy(
                isTerminalRunning = false,
                terminalLines = it.terminalLines + TerminalLine("[Stopped by user]", isError = true)
            )
        }
    }

    fun stopBackgroundProcess(processId: Int) {
        if (container.terminalEngine.processManager.stopProcess(processId)) {
            _uiState.update { it.copy(toastMessage = "Stopped process #$processId.") }
        }
    }

    fun dismissBackgroundProcess(processId: Int) {
        container.terminalEngine.processManager.dismissFinishedProcess(processId)
    }

    fun setSessionEnvVar(key: String, value: String) {
        val project = _uiState.value.project ?: return
        container.terminalEngine.setEnvVar(project.id, key, value)
        _uiState.update {
            it.copy(
                sessionEnvVars = container.terminalEngine.getEnvVars(project.id),
                toastMessage = "Set $key"
            )
        }
    }

    fun removeSessionEnvVar(key: String) {
        val project = _uiState.value.project ?: return
        container.terminalEngine.removeEnvVar(project.id, key)
        _uiState.update {
            it.copy(sessionEnvVars = container.terminalEngine.getEnvVars(project.id))
        }
    }

    fun runRuntimeVerification() {
        val project = _uiState.value.project ?: return
        if (_uiState.value.isVerifyingRuntimes) return
        viewModelScope.launch {
            _uiState.update { it.copy(isVerifyingRuntimes = true) }
            val baseDir = container.fileSystem.ensurePosixWorkingDir(project).getOrNull() ?: File(project.locationUriOrPath)
            val results = container.terminalEngine.runVerificationSuite(baseDir)
            val summaryLines = results.flatMap { r ->
                listOf(
                    TerminalLine("$ ${r.command}"),
                    TerminalLine(r.output, isError = !r.supported),
                    TerminalLine("[exit code: ${r.exitCode}]", isError = r.exitCode != 0)
                )
            }
            _uiState.update {
                it.copy(
                    isVerifyingRuntimes = false,
                    runtimeVerificationResults = results,
                    terminalLines = (it.terminalLines + summaryLines).takeLast(500)
                )
            }
        }
    }

    fun clearTerminal() {
        _uiState.update { it.copy(terminalLines = emptyList()) }
    }

    // --- Git (Embedded JGit) ---

    fun refreshGit() {
        val project = _uiState.value.project ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isGitBusy = true) }
            val dir = container.fileSystem.ensurePosixWorkingDir(project).getOrNull()
            if (dir == null) {
                _uiState.update { it.copy(isGitBusy = false) }
                return@launch
            }
            val st = container.gitEngine.status(dir)
            val branches = if (st.isGitRepo) container.gitEngine.listBranches(dir).getOrDefault(emptyList()) else emptyList()
            val commits = if (st.isGitRepo) container.gitEngine.log(dir).getOrDefault(emptyList()) else emptyList()
            val diff = if (st.isGitRepo) container.gitEngine.diff(dir).getOrDefault("") else ""
            db.projectDao().updateMetadata(project.id, System.currentTimeMillis(), if (st.isGitRepo) st.branch else null, st.totalChanges)
            _uiState.update {
                it.copy(
                    gitStatus = st,
                    gitBranches = branches,
                    gitCommits = commits,
                    gitDiffText = diff,
                    isGitBusy = false,
                    hasGitHubToken = container.gitEngine.hasGitHubToken(),
                    gitHubUsername = container.gitEngine.getGitHubUsername()
                )
            }
        }
    }

    fun gitInit() = runGitAction { dir -> container.gitEngine.initRepo(dir) }
    fun gitCommitAll(message: String) = runGitAction { dir -> container.gitEngine.commitAll(dir, message) }
    fun gitCommitAndPush(message: String) = runGitAction { dir ->
        val commitRes = container.gitEngine.commitAll(dir, message)
        if (commitRes.isFailure) return@runGitAction commitRes
        container.gitEngine.push(dir)
    }
    fun gitCreateBranch(name: String) = runGitAction { dir -> container.gitEngine.createAndCheckoutBranch(dir, name) }
    fun gitCheckoutBranch(name: String) = runGitAction { dir -> container.gitEngine.checkoutBranch(dir, name) }
    fun gitPull() = runGitAction { dir -> container.gitEngine.pull(dir) }
    fun gitPush() = runGitAction { dir -> container.gitEngine.push(dir) }
    fun gitRevertCommit(hash: String) = runGitAction { dir -> container.gitEngine.revertCommit(dir, hash) }
    fun gitDiscardChanges() = runGitAction { dir -> container.gitEngine.discardWorkingChanges(dir) }
    fun setGitRemoteOrigin(url: String) = runGitAction { dir ->
        if (!File(dir, ".git").exists()) {
            container.gitEngine.initRepo(dir)
        }
        container.gitEngine.setRemoteOrigin(dir, url)
    }

    fun consumeGeneratedCommitMessage() {
        _uiState.update { it.copy(generatedCommitMessage = null) }
    }

    fun generateAiCommitMessage() {
        val project = _uiState.value.project ?: return
        if (_uiState.value.isGeneratingCommitMessage) return
        viewModelScope.launch {
            _uiState.update { it.copy(isGeneratingCommitMessage = true) }
            try {
                val dir = container.fileSystem.ensurePosixWorkingDir(project).getOrNull()
                if (dir == null) {
                    _uiState.update {
                        it.copy(
                            isGeneratingCommitMessage = false,
                            toastMessage = "Unable to inspect Git workspace."
                        )
                    }
                    return@launch
                }
                val status = container.gitEngine.status(dir)
                val diff = container.gitEngine.diff(dir).getOrDefault("")
                if (status.totalChanges == 0 && diff.isBlank()) {
                    _uiState.update {
                        it.copy(
                            isGeneratingCommitMessage = false,
                            toastMessage = "No uncommitted changes to summarize."
                        )
                    }
                    return@launch
                }
                val providers = db.providerDao().getAll().filter { it.isEnabled && it.modelId.isNotBlank() }
                val primary = providers.firstOrNull()
                if (primary == null) {
                    _uiState.update {
                        it.copy(
                            isGeneratingCommitMessage = false,
                            toastMessage = "Configure an AI provider in Settings first."
                        )
                    }
                    return@launch
                }
                val prefs = container.preferences.preferencesFlow.first()
                val providerForCommit = if (prefs.helperModelId.isNotBlank()) {
                    primary.copy(modelId = prefs.helperModelId.trim())
                } else {
                    primary
                }
                val summaryBlock = buildString {
                    if (status.modified.isNotEmpty()) appendLine("Modified: ${status.modified.joinToString(", ")}")
                    if (status.added.isNotEmpty()) appendLine("Added: ${status.added.joinToString(", ")}")
                    if (status.untracked.isNotEmpty()) appendLine("Untracked: ${status.untracked.joinToString(", ")}")
                    if (status.removed.isNotEmpty()) appendLine("Removed: ${status.removed.joinToString(", ")}")
                    if (diff.isNotBlank()) {
                        appendLine()
                        appendLine("Diff excerpt:")
                        appendLine(diff.take(3500))
                    }
                }.trim()
                val res = container.providerClient.chatCompletion(
                    provider = providerForCommit,
                    messages = listOf(
                        LlmMessage(
                            role = "system",
                            content = "Write a single-line Conventional Commit message (max 72 chars, e.g. 'feat(ui): add preview viewport switcher'). Output ONLY the commit message line with no quotes, markdown, or explanation."
                        ),
                        LlmMessage(role = "user", content = summaryBlock)
                    ),
                    tools = emptyList(),
                    reasoningEffort = ReasoningEffort.LOW,
                    promptCachingEnabled = false
                )
                val cleaned = res.text
                    .lineSequence()
                    .map { it.trim().trim('"', '\'', '`') }
                    .firstOrNull { it.isNotBlank() }
                    ?.take(72)
                    .orEmpty()
                if (cleaned.isNotBlank()) {
                    _uiState.update {
                        it.copy(
                            isGeneratingCommitMessage = false,
                            generatedCommitMessage = cleaned
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            isGeneratingCommitMessage = false,
                            toastMessage = "AI returned an empty commit message."
                        )
                    }
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isGeneratingCommitMessage = false,
                        toastMessage = "Commit message error: ${e.message?.take(80) ?: "unknown"}"
                    )
                }
            }
        }
    }

    fun saveGitHubAccount(username: String, token: String) {
        val cleanToken = token.trim()
        val cleanUser = username.trim()
        if (cleanToken.isBlank() && !container.gitEngine.hasGitHubToken()) {
            _uiState.update { it.copy(toastMessage = "Enter your GitHub Personal Access Token.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isGitBusy = true) }
            if (cleanToken.isNotBlank()) {
                val verified = container.gitEngine.verifyGitHubToken(cleanToken)
                verified.fold(
                    onSuccess = { login ->
                        val finalUser = cleanUser.ifBlank { login }
                        container.gitEngine.saveGitHubCredentials(finalUser, cleanToken)
                        _uiState.update {
                            it.copy(
                                isGitBusy = false,
                                hasGitHubToken = true,
                                gitHubUsername = finalUser,
                                toastMessage = "Connected GitHub as @$finalUser."
                            )
                        }
                    },
                    onFailure = { err ->
                        _uiState.update {
                            it.copy(
                                isGitBusy = false,
                                toastMessage = err.message ?: "Invalid GitHub token."
                            )
                        }
                    }
                )
            } else {
                container.gitEngine.saveGitHubCredentials(cleanUser, "")
                _uiState.update {
                    it.copy(
                        isGitBusy = false,
                        gitHubUsername = cleanUser,
                        toastMessage = "Updated GitHub username."
                    )
                }
            }
        }
    }

    fun disconnectGitHubAccount() {
        container.gitEngine.clearGitHubCredentials()
        _uiState.update {
            it.copy(
                hasGitHubToken = false,
                gitHubUsername = "",
                toastMessage = "Disconnected GitHub account."
            )
        }
    }

    fun createAndLinkGitHubRepo(name: String, description: String, isPrivate: Boolean) {
        val project = _uiState.value.project ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isGitBusy = true) }
            val dir = container.fileSystem.ensurePosixWorkingDir(project).getOrElse { err ->
                _uiState.update { it.copy(isGitBusy = false, toastMessage = err.message) }
                return@launch
            }
            // Auto-init git if not yet initialized
            if (!File(dir, ".git").exists()) {
                container.gitEngine.initRepo(dir)
            }
            container.gitEngine.createGitHubRepository(name, description, isPrivate).fold(
                onSuccess = { cloneUrl ->
                    container.gitEngine.setRemoteOrigin(dir, cloneUrl).fold(
                        onSuccess = {
                            _uiState.update { it.copy(toastMessage = "Created & linked GitHub repo '$name'.") }
                            refreshGit()
                        },
                        onFailure = { err ->
                            _uiState.update { it.copy(isGitBusy = false, toastMessage = "Repo created, link error: ${err.message}") }
                        }
                    )
                },
                onFailure = { err ->
                    _uiState.update { it.copy(isGitBusy = false, toastMessage = err.message ?: "GitHub repo creation failed.") }
                }
            )
        }
    }

    private fun runGitAction(action: suspend (File) -> Result<String>) {
        val project = _uiState.value.project ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isGitBusy = true) }
            val dir = container.fileSystem.ensurePosixWorkingDir(project).getOrElse { err ->
                _uiState.update { it.copy(isGitBusy = false, toastMessage = err.message) }
                return@launch
            }
            action(dir).fold(
                onSuccess = { msg ->
                    _uiState.update { it.copy(toastMessage = msg) }
                    refreshGit()
                    refreshFileTree()
                    reloadOpenTabsFromDisk()
                },
                onFailure = { err ->
                    _uiState.update { it.copy(isGitBusy = false, toastMessage = "Git error: ${err.message}") }
                }
            )
        }
    }

    // --- Checkpoints (Auto-undo support) ---

    fun createManualCheckpoint(label: String) {
        val project = _uiState.value.project ?: return
        viewModelScope.launch {
            container.checkpointManager.createCheckpoint(
                project = project,
                label = label.ifBlank { "Snapshot" },
                summary = "Saved in ${project.displayName}",
                sessionId = _uiState.value.activeSessionId,
                gitCommitHash = _uiState.value.gitCommits.firstOrNull()?.shortHash
            ).fold(
                onSuccess = { _uiState.update { it.copy(toastMessage = "Snapshot saved.") } },
                onFailure = { err -> _uiState.update { it.copy(toastMessage = "Snapshot error: ${err.message}") } }
            )
        }
    }

    fun restoreCheckpoint(checkpoint: CheckpointEntity, consumeCheckpoint: Boolean = true) {
        val project = _uiState.value.project ?: return
        viewModelScope.launch {
            container.checkpointManager.restoreCheckpointDetailed(project, checkpoint).fold(
                onSuccess = { summary ->
                    if (consumeCheckpoint) {
                        container.checkpointManager.deleteCheckpoint(checkpoint)
                    }
                    refreshFileTree()
                    reloadOpenTabsFromDisk(forceOverwriteDirty = true)
                    refreshGit()
                    val detailParts = buildList {
                        if (summary.restoredFiles.isNotEmpty()) {
                            add("restored ${summary.restoredFiles.size} file(s)")
                        }
                        if (summary.deletedFiles.isNotEmpty()) {
                            add("removed ${summary.deletedFiles.size} new file(s)")
                        }
                    }
                    val detail = if (detailParts.isEmpty()) {
                        "Reverted latest checkpoint."
                    } else {
                        "Undone: ${detailParts.joinToString(", ")}."
                    }
                    val touchedPreview = (summary.restoredFiles + summary.deletedFiles).take(4).joinToString(", ")
                    val activeSid = _uiState.value.activeSessionId
                    if (activeSid != null) {
                        db.agentSessionDao().insertMessage(
                            AgentMessageEntity(
                                id = UUID.randomUUID().toString(),
                                sessionId = activeSid,
                                role = "SYSTEM",
                                content = if (touchedPreview.isNotBlank()) "$detail ($touchedPreview)" else detail
                            )
                        )
                    }
                    _uiState.update { it.copy(toastMessage = detail) }
                },
                onFailure = { err -> _uiState.update { it.copy(toastMessage = "Undo failed: ${err.message}") } }
            )
        }
    }

    fun undoLatestCheckpoint() {
        val latest = _uiState.value.checkpoints.firstOrNull()
        if (latest != null) {
            restoreCheckpoint(latest, consumeCheckpoint = true)
            return
        }
        val activeSid = _uiState.value.activeSessionId
        val msgs = _uiState.value.messages
        if (activeSid != null && msgs.isNotEmpty()) {
            viewModelScope.launch {
                val lastUserMsg = msgs.lastOrNull { it.role == "USER" }
                val anchorTs = lastUserMsg?.timestamp ?: msgs.last().timestamp
                db.agentSessionDao().deleteMessagesFrom(activeSid, anchorTs)
                db.agentSessionDao().deleteCompactionsAfter(activeSid, anchorTs)
                _uiState.update { it.copy(toastMessage = "Undone last chat turn.") }
            }
            return
        }
        _uiState.update { it.copy(toastMessage = "Nothing to undo yet.") }
    }

    // --- Live Preview (Static Server + Persistent Dev Server Integration) ---

    fun startPreview(entryFile: String = "index.html") {
        val project = _uiState.value.project ?: return
        val trimmed = entryFile.trim()
        // Allow directly previewing a running localhost/127.0.0.1 dev server URL
        if (trimmed.startsWith("http://127.0.0.1:", ignoreCase = true) ||
            trimmed.startsWith("http://localhost:", ignoreCase = true)
        ) {
            openDevServerInPreview(trimmed)
            return
        }
        viewModelScope.launch {
            container.livePreviewServer.start(project, trimmed.ifBlank { "index.html" }).fold(
                onSuccess = { st ->
                    _uiState.update {
                        it.copy(
                            previewState = st,
                            toastMessage = "Live preview running on :${st.port}"
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            previewState = PreviewServerState(isRunning = false, entryFile = trimmed, error = err.message),
                            toastMessage = "Preview error: ${err.message}"
                        )
                    }
                }
            )
        }
    }

    fun openDevServerInPreview(url: String) {
        val parsed = runCatching { java.net.URI(url.trim()) }.getOrNull()
        val host = parsed?.host?.lowercase()
        val port = parsed?.port ?: -1
        if (parsed == null ||
            !parsed.scheme.equals("http", ignoreCase = true) ||
            parsed.userInfo != null ||
            (host != "127.0.0.1" && host != "localhost") ||
            port !in 1..65535
        ) {
            _uiState.update { it.copy(toastMessage = "Only localhost/127.0.0.1 dev servers can be opened in Live Preview.") }
            return
        }
        val path = parsed.rawPath?.takeIf { it.isNotBlank() } ?: "/"
        val query = parsed.rawQuery?.let { "?$it" }.orEmpty()
        val normalized = "http://127.0.0.1:$port$path$query"
        container.livePreviewServer.stop()
        _uiState.update {
            it.copy(
                activePane = WorkspacePane.PREVIEW,
                previewState = PreviewServerState(
                    isRunning = true,
                    port = port,
                    url = normalized,
                    entryFile = normalized
                ),
                toastMessage = "Connected Live Preview to $normalized"
            )
        }
    }

    fun stopPreview() {
        container.livePreviewServer.stop()
        _uiState.update { state ->
            state.copy(previewState = state.previewState.copy(isRunning = false, url = ""))
        }
    }

    fun appendPreviewConsole(entry: String) {
        _uiState.value.project?.id?.let { container.previewConsoleStore.append(it, entry) }
        _uiState.update { state ->
            state.copy(previewConsoleLogs = (state.previewConsoleLogs + entry).takeLast(120))
        }
    }

    fun clearPreviewConsole() {
        _uiState.value.project?.id?.let { container.previewConsoleStore.clear(it) }
        _uiState.update { it.copy(previewConsoleLogs = emptyList()) }
    }

    override fun onCleared() {
        super.onCleared()
        mutationRefreshJob?.cancel()
        container.terminalEngine.stopActiveProcess()
        container.livePreviewServer.stop()
    }

    class Factory(private val container: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = WorkspaceViewModel(container) as T
    }

    companion object {
        private val lastPaneByProject = ConcurrentHashMap<String, WorkspacePane>()
    }
}
