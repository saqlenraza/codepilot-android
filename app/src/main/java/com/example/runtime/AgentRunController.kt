package com.example.runtime

import android.app.Application
import com.example.agent.AgentCatalog
import com.example.agent.AgentPlanStep
import com.example.agent.ApprovalDecision
import com.example.agent.CodingAgentEngine
import com.example.agent.PermissionGate
import com.example.data.local.AgentSessionEntity
import com.example.data.local.CodePilotDatabase
import com.example.data.local.CustomAgentEntity
import com.example.data.local.ProjectEntity
import com.example.data.prefs.ApprovalMode
import com.example.data.prefs.PreferencesRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class AgentRunLiveState(
    val runId: String = "",
    val isRunning: Boolean = false,
    val projectId: String? = null,
    val projectName: String = "",
    val sessionId: String? = null,
    val stepNumber: Int = 0,
    val statusText: String = "",
    val startedAtMs: Long = 0L,
    val streamingText: String = "",
    val planSteps: List<AgentPlanStep> = emptyList()
)

/**
 * Application-scoped controller that runs multiple CodingAgentEngine tasks concurrently
 * (one independent run per project), backed by AgentBackgroundService (dataSync Foreground Service)
 * while any project has an active run so agent tasks keep progressing even when switching projects
 * or leaving the app.
 */
class AgentRunController(
    private val app: Application,
    private val agentEngine: CodingAgentEngine,
    private val database: CodePilotDatabase,
    private val preferences: PreferencesRepository,
    private val permissionGate: PermissionGate
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _runsByProject = MutableStateFlow<Map<String, AgentRunLiveState>>(emptyMap())
    val runsByProject: StateFlow<Map<String, AgentRunLiveState>> = _runsByProject.asStateFlow()

    private val _workspaceMutated = MutableSharedFlow<String>(extraBufferCapacity = 32)
    val workspaceMutated: SharedFlow<String> = _workspaceMutated.asSharedFlow()

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 32)
    val events: SharedFlow<String> = _events.asSharedFlow()

    private val stateLock = Any()
    private val activeJobs = ConcurrentHashMap<String, Job>()

    @Volatile
    private var lastNotifUpdateMs: Long = 0L

    private fun pruneDeadRunsLocked() {
        val deadIds = mutableListOf<String>()
        for ((pid, job) in activeJobs.entries) {
            if (!job.isActive) {
                deadIds.add(pid)
            }
        }
        deadIds.forEach { pid -> activeJobs.remove(pid) }
        val currentMap = _runsByProject.value
        val staleMapIds = currentMap.keys.filter { pid ->
            val job = activeJobs[pid]
            job == null || !job.isActive
        }
        if (staleMapIds.isNotEmpty()) {
            _runsByProject.update { map -> map - staleMapIds.toSet() }
        }
    }

    fun isProjectRunning(projectId: String): Boolean = synchronized(stateLock) {
        pruneDeadRunsLocked()
        activeJobs[projectId]?.isActive == true && _runsByProject.value[projectId]?.isRunning == true
    }

    fun hasAnyActiveRun(): Boolean = synchronized(stateLock) {
        pruneDeadRunsLocked()
        activeJobs.values.any { it.isActive } && _runsByProject.value.values.any { it.isRunning }
    }

    fun startRun(
        project: ProjectEntity,
        existingSessionId: String?,
        prompt: String,
        useSequentialOrchestration: Boolean,
        selectedSkillIds: List<String> = emptyList(),
        selectedMcpIds: List<String> = emptyList(),
        attachedImagePaths: List<String> = emptyList(),
        activeOpenFilePath: String? = null,
        onSessionCreated: (String) -> Unit
    ): Boolean {
        val runId = UUID.randomUUID().toString()
        val startedAt = System.currentTimeMillis()
        lateinit var launchedJob: Job

        launchedJob = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            fun isCurrentRunActive(): Boolean =
                activeJobs[project.id] === launchedJob &&
                    _runsByProject.value[project.id]?.runId == runId &&
                    launchedJob.isActive

            var bgEnabled = false
            var notifGen: Long? = null

            try {
                if (!isCurrentRunActive()) return@launch
                val prefs = preferences.preferencesFlow.first()
                bgEnabled = prefs.backgroundExecutionEnabled
                var activeSessionId = existingSessionId

                if (bgEnabled && isCurrentRunActive()) {
                    val activeCount = _runsByProject.value.size.coerceAtLeast(1)
                    val title = if (activeCount > 1) {
                        "CodePilot · $activeCount projects running"
                    } else {
                        "CodePilot · ${project.displayName}"
                    }
                    notifGen = AgentBackgroundService.startOrUpdate(
                        context = app,
                        title = title,
                        detail = "Starting: ${prompt.take(70)}"
                    )
                    // If Stop happened concurrently while calling startOrUpdate, immediately tear down
                    if (!isCurrentRunActive()) {
                        if (!hasAnyActiveRun()) {
                            AgentBackgroundService.stop(app)
                        }
                        return@launch
                    }
                }

                var session = activeSessionId?.let { database.agentSessionDao().getSession(it) }
                val effectiveMode = if (prefs.allowAllPermissions) ApprovalMode.FULL_ACCESS else prefs.approvalMode
                if (session == null) {
                    session = AgentSessionEntity(
                        id = UUID.randomUUID().toString(),
                        projectId = project.id,
                        title = prompt.take(40),
                        agentId = "agent_auto",
                        approvalMode = effectiveMode.name,
                        reasoningEffort = prefs.reasoningEffort.name
                    )
                    database.agentSessionDao().upsertSession(session)
                    activeSessionId = session.id
                    if (isCurrentRunActive()) {
                        synchronized(stateLock) {
                            _runsByProject.update { map ->
                                val prev = map[project.id]?.takeIf { it.runId == runId } ?: return@update map
                                map + (project.id to prev.copy(sessionId = session.id))
                            }
                        }
                        onSessionCreated(session.id)
                    }
                }

                val trackedSessionId = session.id
                runCatching {
                    database.agentSessionDao().updateRecoveryState(
                        sessionId = trackedSessionId,
                        state = TaskRecoveryWorker.RECOVERY_RUNNING,
                        prompt = prompt.take(240),
                        error = null
                    )
                }
                TaskRecoveryWorker.scheduleRecoveryCheck(
                    context = app,
                    projectId = project.id,
                    projectName = project.displayName,
                    sessionId = trackedSessionId,
                    promptPreview = prompt.take(240),
                    delaySeconds = 20L
                )

                val enabledAgents = database.customAgentDao().getAll().filter { it.isEnabled }
                val chosenAgent = resolveAutoAgent(prompt, enabledAgents)
                val customExtras = enabledAgents.filter { !it.isBuiltIn && it.id != chosenAgent.id }

                val outcome = agentEngine.runUserPrompt(
                    project = project,
                    session = session,
                    agent = chosenAgent,
                    userPrompt = prompt,
                    prefs = prefs,
                    useSequentialOrchestration = useSequentialOrchestration || prefs.bigTaskModeEnabled,
                    activeCustomAgents = customExtras,
                    selectedSkillIds = selectedSkillIds,
                    selectedMcpIds = selectedMcpIds,
                    attachedImagePaths = attachedImagePaths,
                    activeOpenFilePath = activeOpenFilePath,
                    onProgress = { step, status ->
                        if (!isCurrentRunActive()) return@runUserPrompt
                        val label = if (step > 0) "Step $step · $status" else status
                        _runsByProject.update { map ->
                            val prev = map[project.id]?.takeIf { it.runId == runId } ?: return@update map
                            map + (project.id to prev.copy(stepNumber = step, statusText = label))
                        }
                        if (bgEnabled && isCurrentRunActive()) {
                            val now = System.currentTimeMillis()
                            if (now - lastNotifUpdateMs >= 900L) {
                                lastNotifUpdateMs = now
                                val activeCount = _runsByProject.value.size
                                if (activeCount > 0) {
                                    val title = if (activeCount > 1) {
                                        "CodePilot · $activeCount projects running"
                                    } else {
                                        "CodePilot · ${project.displayName}"
                                    }
                                    AgentBackgroundService.updateProgressNotification(
                                        context = app,
                                        title = title,
                                        detail = if (activeCount > 1) "${project.displayName}: $label" else label,
                                        expectedGen = notifGen
                                    )
                                }
                            }
                        }
                    },
                    onStreamingText = { liveText ->
                        if (!isCurrentRunActive()) return@runUserPrompt
                        _runsByProject.update { map ->
                            val prev = map[project.id]?.takeIf { it.runId == runId } ?: return@update map
                            if (prev.streamingText == liveText) map else map + (project.id to prev.copy(streamingText = liveText))
                        }
                    },
                    onPlanUpdated = { steps ->
                        if (!isCurrentRunActive()) return@runUserPrompt
                        _runsByProject.update { map ->
                            val prev = map[project.id]?.takeIf { it.runId == runId } ?: return@update map
                            map + (project.id to prev.copy(planSteps = steps))
                        }
                    },
                    onWorkspaceChanged = {
                        _workspaceMutated.tryEmit(project.id)
                    }
                )

                if (isCurrentRunActive()) {
                    if (outcome.modifiedFiles.isNotEmpty()) {
                        _events.tryEmit("${project.displayName}: updated ${outcome.modifiedFiles.size} file(s).")
                    }
                    if (bgEnabled && outcome.succeeded) {
                        val doneText = if (outcome.modifiedFiles.isNotEmpty()) {
                            "Updated ${outcome.modifiedFiles.size} file(s): ${outcome.modifiedFiles.take(3).joinToString(", ")}"
                        } else {
                            outcome.finalAssistantText.take(120).ifBlank { "Task completed." }
                        }
                        AgentBackgroundService.notifyTaskFinished(app, project.displayName, doneText)
                    }
                }
            } catch (_: CancellationException) {
                // Cancellation notice is already emitted immediately by cancelActiveRun()
            } catch (e: Throwable) {
                if (isCurrentRunActive()) {
                    _events.tryEmit("${project.displayName}: agent stopped unexpectedly (${e.message?.take(80) ?: "error"}).")
                }
            } finally {
                val trackedSid = _runsByProject.value[project.id]?.takeIf { it.runId == runId }?.sessionId
                    ?: existingSessionId
                if (!trackedSid.isNullOrBlank()) {
                    runCatching {
                        database.agentSessionDao().updateRecoveryState(
                            sessionId = trackedSid,
                            state = TaskRecoveryWorker.RECOVERY_IDLE,
                            prompt = null,
                            error = null
                        )
                    }
                }
                TaskRecoveryWorker.cancelRecoveryCheck(app, project.id)

                val remainingSnapshot: Map<String, AgentRunLiveState>
                val ownedJobSlot: Boolean
                synchronized(stateLock) {
                    ownedJobSlot = activeJobs.remove(project.id, launchedJob)
                    _runsByProject.update { map ->
                        if (map[project.id]?.runId == runId) map - project.id else map
                    }
                    pruneDeadRunsLocked()
                    remainingSnapshot = _runsByProject.value
                }
                if (remainingSnapshot.isEmpty()) {
                    // Always stop the foreground service when no active runs remain (even if cancelActiveRun already cleared the slot)
                    if (bgEnabled || notifGen != null || ownedJobSlot) {
                        AgentBackgroundService.stop(app)
                    }
                } else if (bgEnabled && ownedJobSlot) {
                    val next = remainingSnapshot.values.first()
                    val title = if (remainingSnapshot.size > 1) {
                        "CodePilot · ${remainingSnapshot.size} projects running"
                    } else {
                        "CodePilot · ${next.projectName}"
                    }
                    AgentBackgroundService.updateProgressNotification(
                        context = app,
                        title = title,
                        detail = next.statusText.ifBlank { "Running..." }
                    )
                }
            }
        }

        // Atomically prune any stale state and claim the slot for this project before starting
        val claimed = synchronized(stateLock) {
            pruneDeadRunsLocked()
            val currentExisting = activeJobs[project.id]
            if (currentExisting != null && currentExisting.isActive && _runsByProject.value[project.id]?.isRunning == true) {
                false
            } else {
                if (currentExisting != null) {
                    activeJobs.remove(project.id, currentExisting)
                    if (currentExisting.isActive) currentExisting.cancel()
                }
                activeJobs[project.id] = launchedJob
                _runsByProject.update { current ->
                    current + (
                        project.id to AgentRunLiveState(
                            runId = runId,
                            isRunning = true,
                            projectId = project.id,
                            projectName = project.displayName,
                            sessionId = existingSessionId,
                            stepNumber = 1,
                            statusText = "Starting agent...",
                            startedAtMs = startedAt
                        )
                    )
                }
                true
            }
        }

        if (!claimed) {
            launchedJob.cancel()
            return false
        }

        launchedJob.start()
        return true
    }

    fun cancelActiveRun(projectId: String? = null) {
        if (projectId == null) {
            val jobsToCancel: List<Job>
            val hadLiveRuns: Boolean
            synchronized(stateLock) {
                jobsToCancel = activeJobs.values.toList()
                hadLiveRuns = jobsToCancel.isNotEmpty() || _runsByProject.value.isNotEmpty()
                activeJobs.clear()
                _runsByProject.value = emptyMap()
            }
            jobsToCancel.forEach { it.cancel() }
            permissionGate.submitDecision(ApprovalDecision.DENY)
            permissionGate.submitHooksTrustDecision(false)
            AgentBackgroundService.stop(app)
            if (hadLiveRuns) {
                _events.tryEmit("All agent runs cancelled.")
            }
            return
        }

        val jobToCancel: Job?
        val removedState: AgentRunLiveState?
        val remainingSnapshot: Map<String, AgentRunLiveState>
        synchronized(stateLock) {
            jobToCancel = activeJobs.remove(projectId)
            removedState = _runsByProject.value[projectId]
            _runsByProject.update { map -> map - projectId }
            pruneDeadRunsLocked()
            remainingSnapshot = _runsByProject.value
        }

        jobToCancel?.cancel()
        permissionGate.denyPendingForProject(projectId)

        if (remainingSnapshot.isEmpty()) {
            permissionGate.submitDecision(ApprovalDecision.DENY)
            permissionGate.submitHooksTrustDecision(false)
            AgentBackgroundService.stop(app)
        } else {
            val next = remainingSnapshot.values.first()
            val title = if (remainingSnapshot.size > 1) {
                "CodePilot · ${remainingSnapshot.size} projects running"
            } else {
                "CodePilot · ${next.projectName}"
            }
            AgentBackgroundService.updateProgressNotification(
                context = app,
                title = title,
                detail = next.statusText.ifBlank { "Running..." }
            )
        }

        if (jobToCancel != null || removedState != null) {
            val label = removedState?.projectName?.takeIf { it.isNotBlank() }?.let { "$it: " }.orEmpty()
            _events.tryEmit("${label}Agent run cancelled.")
        }
    }

    private fun resolveAutoAgent(
        prompt: String,
        enabledAgents: List<CustomAgentEntity>
    ): CustomAgentEntity {
        val lower = prompt.lowercase()

        val customAgents = enabledAgents.filter { !it.isBuiltIn }
        val matchedCustom = customAgents.firstOrNull { custom ->
            val nameTokens = custom.name.lowercase().split(Regex("\\s+")).filter { it.length >= 3 }
            val descTokens = custom.description.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 4 }
            (custom.name.isNotBlank() && lower.contains(custom.name.lowercase())) ||
                nameTokens.any { lower.contains(it) } ||
                descTokens.count { lower.contains(it) } >= 2
        }
        if (matchedCustom != null) {
            return matchedCustom
        }

        val devFallback = enabledAgents.firstOrNull { it.id == "agent_developer" }
            ?: enabledAgents.firstOrNull()
            ?: AgentCatalog.builtInSpecialists().first()

        val chosen = when {
            listOf("bug", "crash", "error", "exception", "stacktrace", "not working", "fix ", "broken", "debug")
                .any { lower.contains(it) } ->
                enabledAgents.firstOrNull { it.id == "agent_debugger" } ?: devFallback
            listOf("unit test", "write test", "run test", "test case")
                .any { lower.contains(it) } ->
                enabledAgents.firstOrNull { it.id == "agent_tester" } ?: devFallback
            listOf("review ", "audit ", "security check", "code review")
                .any { lower.contains(it) } && !lower.contains("fix") && !lower.contains("edit") ->
                enabledAgents.firstOrNull { it.id == "agent_reviewer" } ?: devFallback
            else -> devFallback
        }

        val fullTools = AgentCatalog.allAvailableTools.joinToString(",")
        return if (chosen.id == "agent_reviewer") {
            chosen
        } else {
            chosen.copy(allowedToolsCsv = fullTools)
        }
    }
}
