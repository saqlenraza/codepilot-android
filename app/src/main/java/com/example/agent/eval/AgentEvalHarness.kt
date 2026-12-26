package com.example.agent.eval

import android.content.Context
import com.example.agent.AgentCatalog
import com.example.agent.CodingAgentEngine
import com.example.agent.McpClient
import com.example.agent.PermissionGate
import com.example.agent.SkillManager
import com.example.ai.ApiKeyPoolManager
import com.example.ai.ProviderClient
import com.example.data.local.AgentSessionDao
import com.example.data.local.AgentSessionEntity
import com.example.data.local.McpServerDao
import com.example.data.local.ProjectEntity
import com.example.data.local.ProviderDao
import com.example.data.local.SkillDao
import com.example.data.prefs.AppPreferences
import com.example.data.prefs.ApprovalMode
import com.example.data.prefs.GranularPermissions
import com.example.data.prefs.PreferencesRepository
import com.example.filesystem.CheckpointManager
import com.example.filesystem.WorkspaceFileSystem
import com.example.runtime.GitEngine
import com.example.runtime.PreviewConsoleStore
import com.example.runtime.TerminalEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class EvalTaskResult(
    val taskId: String,
    val title: String,
    val category: String,
    val passed: Boolean,
    val failureReason: String? = null,
    val checkSummary: String = "",
    val steps: Int = 0,
    val toolCalls: Int = 0,
    val promptTokens: Int = 0,
    val outputTokens: Int = 0,
    val cachedTokens: Int = 0,
    val totalTokens: Int = 0,
    val durationMs: Long = 0L,
    val providerUsed: String = "",
    val modelUsed: String = ""
)

data class EvalSuiteReport(
    val runId: String,
    val label: String,
    val timestampMs: Long,
    val providerName: String,
    val modelId: String,
    val passedCount: Int,
    val totalCount: Int,
    val totalSteps: Int,
    val totalToolCalls: Int,
    val totalPromptTokens: Int,
    val totalOutputTokens: Int,
    val totalCachedTokens: Int,
    val totalTokens: Int,
    val totalDurationMs: Long,
    val results: List<EvalTaskResult>,
    val savedJsonPath: String = ""
) {
    fun toJsonString(): String {
        val arr = JSONArray()
        results.forEach { r ->
            arr.put(
                JSONObject().apply {
                    put("taskId", r.taskId)
                    put("title", r.title)
                    put("category", r.category)
                    put("passed", r.passed)
                    put("failureReason", r.failureReason ?: JSONObject.NULL)
                    put("checkSummary", r.checkSummary)
                    put("steps", r.steps)
                    put("toolCalls", r.toolCalls)
                    put("promptTokens", r.promptTokens)
                    put("outputTokens", r.outputTokens)
                    put("cachedTokens", r.cachedTokens)
                    put("totalTokens", r.totalTokens)
                    put("durationMs", r.durationMs)
                    put("providerUsed", r.providerUsed)
                    put("modelUsed", r.modelUsed)
                }
            )
        }
        return JSONObject().apply {
            put("runId", runId)
            put("label", label)
            put("timestampMs", timestampMs)
            put("providerName", providerName)
            put("modelId", modelId)
            put("passedCount", passedCount)
            put("totalCount", totalCount)
            put("totalSteps", totalSteps)
            put("totalToolCalls", totalToolCalls)
            put("totalPromptTokens", totalPromptTokens)
            put("totalOutputTokens", totalOutputTokens)
            put("totalCachedTokens", totalCachedTokens)
            put("totalTokens", totalTokens)
            put("totalDurationMs", totalDurationMs)
            put("results", arr)
        }.toString(2)
    }

    fun toMarkdownTable(): String {
        val sb = StringBuilder()
        sb.appendLine("| # | Task | Result | Steps | Tools | Prompt / Output / Cached | Time |")
        sb.appendLine("|---|---|---|---|---|---|---|")
        results.forEachIndexed { idx, r ->
            val status = if (r.passed) "PASS" else "FAIL"
            val sec = String.format(Locale.US, "%.1fs", r.durationMs / 1000.0)
            sb.appendLine(
                "| ${idx + 1} | ${r.title} | $status | ${r.steps} | ${r.toolCalls} | " +
                    "${r.promptTokens} / ${r.outputTokens} / ${r.cachedTokens} | $sec |"
            )
        }
        val totalSec = String.format(Locale.US, "%.1fs", totalDurationMs / 1000.0)
        sb.appendLine(
            "| — | **Total ($passedCount/$totalCount)** | — | **$totalSteps** | **$totalToolCalls** | " +
                "**$totalPromptTokens / $totalOutputTokens / $totalCachedTokens** | **$totalSec** |"
        )
        return sb.toString()
    }

    companion object {
        fun fromJsonString(json: String, savedPath: String = ""): EvalSuiteReport? {
            return runCatching {
                val root = JSONObject(json)
                val arr = root.optJSONArray("results") ?: JSONArray()
                val items = buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        add(
                            EvalTaskResult(
                                taskId = obj.optString("taskId", ""),
                                title = obj.optString("title", ""),
                                category = obj.optString("category", ""),
                                passed = obj.optBoolean("passed", false),
                                failureReason = if (obj.isNull("failureReason")) null else obj.optString("failureReason", "").ifBlank { null },
                                checkSummary = obj.optString("checkSummary", ""),
                                steps = obj.optInt("steps", 0),
                                toolCalls = obj.optInt("toolCalls", 0),
                                promptTokens = obj.optInt("promptTokens", 0),
                                outputTokens = obj.optInt("outputTokens", 0),
                                cachedTokens = obj.optInt("cachedTokens", 0),
                                totalTokens = obj.optInt("totalTokens", 0),
                                durationMs = obj.optLong("durationMs", 0L),
                                providerUsed = obj.optString("providerUsed", ""),
                                modelUsed = obj.optString("modelUsed", "")
                            )
                        )
                    }
                }
                EvalSuiteReport(
                    runId = root.optString("runId", ""),
                    label = root.optString("label", "run"),
                    timestampMs = root.optLong("timestampMs", 0L),
                    providerName = root.optString("providerName", ""),
                    modelId = root.optString("modelId", ""),
                    passedCount = root.optInt("passedCount", items.count { it.passed }),
                    totalCount = root.optInt("totalCount", items.size),
                    totalSteps = root.optInt("totalSteps", items.sumOf { it.steps }),
                    totalToolCalls = root.optInt("totalToolCalls", items.sumOf { it.toolCalls }),
                    totalPromptTokens = root.optInt("totalPromptTokens", items.sumOf { it.promptTokens }),
                    totalOutputTokens = root.optInt("totalOutputTokens", items.sumOf { it.outputTokens }),
                    totalCachedTokens = root.optInt("totalCachedTokens", items.sumOf { it.cachedTokens }),
                    totalTokens = root.optInt("totalTokens", items.sumOf { it.totalTokens }),
                    totalDurationMs = root.optLong("totalDurationMs", items.sumOf { it.durationMs }),
                    results = items,
                    savedJsonPath = savedPath
                )
            }.getOrNull()
        }
    }
}

/**
 * Isolated on-device benchmark runner for the 12-task coding eval suite.
 * Uses a private PermissionGate and ephemeral workspaces/sessions so real
 * user projects, chats, checkpoints, and permissions are never modified.
 */
class AgentEvalHarness(
    private val context: Context,
    private val fileSystem: WorkspaceFileSystem,
    private val checkpointManager: CheckpointManager,
    private val terminalEngine: TerminalEngine,
    private val gitEngine: GitEngine,
    private val mcpClient: McpClient,
    private val skillManager: SkillManager,
    private val providerClient: ProviderClient,
    private val providerDao: ProviderDao,
    private val sessionDao: AgentSessionDao,
    private val mcpDao: McpServerDao,
    private val skillDao: SkillDao,
    private val preferencesRepo: PreferencesRepository,
    private val previewConsoleStore: PreviewConsoleStore,
    private val keyPoolManager: ApiKeyPoolManager,
    private val resultsDir: File = File(context.filesDir, "eval_runs"),
    private val scratchRootDir: File = File(context.cacheDir, "eval_workspaces")
) {

    fun loadSavedReports(): List<EvalSuiteReport> {
        if (!resultsDir.exists() || !resultsDir.isDirectory) return emptyList()
        return resultsDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            .orEmpty()
            .sortedByDescending { it.lastModified() }
            .mapNotNull { file ->
                runCatching { EvalSuiteReport.fromJsonString(file.readText(), file.absolutePath) }.getOrNull()
            }
    }

    suspend fun runSuite(
        label: String = "baseline",
        tasks: List<EvalTaskSpec> = AgentEvalTasks.allTasks(),
        perTaskTimeoutMs: Long = 120_000L,
        onTaskProgress: (index: Int, total: Int, taskTitle: String, detail: String) -> Unit = { _, _, _, _ -> }
    ): EvalSuiteReport = withContext(Dispatchers.IO) {
        val nowMs = System.currentTimeMillis()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowMs))
        val runId = "${label.replace(Regex("[^A-Za-z0-9_-]"), "_")}_$stamp"

        val basePrefs = runCatching { preferencesRepo.preferencesFlow.first() }.getOrDefault(AppPreferences())
        val evalPrefs = basePrefs.copy(
            approvalMode = ApprovalMode.FULL_ACCESS,
            allowAllPermissions = true,
            autoCheckpointBeforeEdits = false,
            voiceAnnouncementsEnabled = false,
            permissions = GranularPermissions(
                allowFileRead = true,
                allowFileWrite = true,
                allowFileDelete = true,
                allowTerminal = true,
                allowPackageInstall = false,
                allowNetwork = false,
                allowGit = false,
                allowExternalFolders = false,
                allowMcpTools = false
            )
        )

        val isolatedGate = PermissionGate().apply { setAlwaysAllowOverride(true) }
        val evalEngine = CodingAgentEngine(
            fileSystem = fileSystem,
            checkpointManager = checkpointManager,
            terminalEngine = terminalEngine,
            gitEngine = gitEngine,
            mcpClient = mcpClient,
            skillManager = skillManager,
            permissionGate = isolatedGate,
            providerClient = providerClient,
            providerDao = providerDao,
            sessionDao = sessionDao,
            mcpDao = mcpDao,
            skillDao = skillDao,
            voiceNotifier = null,
            preferencesRepo = null,
            previewConsoleStore = previewConsoleStore,
            keyPoolManager = keyPoolManager
        )

        val activeProvider = providerDao.getAll().sortedBy { it.priorityOrder }.firstOrNull()
        var reportedProviderName = activeProvider?.name ?: "Unconfigured"
        var reportedModelId = activeProvider?.modelId ?: ""

        val defaultAgent = AgentCatalog.builtInSpecialists().firstOrNull { it.roleType == "DEVELOPER" }
            ?: AgentCatalog.builtInSpecialists().first()

        val runScratchDir = File(scratchRootDir, runId).apply { mkdirs() }
        val results = mutableListOf<EvalTaskResult>()

        try {
            tasks.forEachIndexed { idx, task ->
                val workDir = File(runScratchDir, task.id).apply {
                    deleteRecursively()
                    mkdirs()
                }
                task.starterFiles.forEach { (rel, content) ->
                    val target = File(workDir, rel)
                    target.parentFile?.mkdirs()
                    target.writeText(content)
                }

                val ephemeralProject = ProjectEntity(
                    id = "eval_proj_${UUID.randomUUID().toString().take(8)}",
                    displayName = "Eval: ${task.title}",
                    accessMode = WorkspaceFileSystem.ACCESS_APP_LOCAL,
                    locationUriOrPath = workDir.canonicalPath,
                    projectType = task.projectType
                )
                val ephemeralSession = AgentSessionEntity(
                    id = "eval_sess_${UUID.randomUUID().toString().take(8)}",
                    projectId = ephemeralProject.id,
                    title = task.title,
                    agentId = defaultAgent.id,
                    approvalMode = evalPrefs.approvalMode.name,
                    reasoningEffort = evalPrefs.reasoningEffort.name
                )
                sessionDao.upsertSession(ephemeralSession)

                onTaskProgress(idx + 1, tasks.size, task.title, "Starting...")
                val taskStart = System.currentTimeMillis()
                try {
                    val outcome = withTimeout(perTaskTimeoutMs) {
                        evalEngine.runUserPrompt(
                            project = ephemeralProject,
                            session = ephemeralSession,
                            agent = defaultAgent,
                            userPrompt = task.prompt,
                            prefs = evalPrefs,
                            onProgress = { step, status ->
                                onTaskProgress(idx + 1, tasks.size, task.title, "Step $step · $status")
                            }
                        )
                    }
                    if (outcome.providerUsed.isNotBlank() && outcome.providerUsed != "None") {
                        reportedProviderName = outcome.providerUsed
                        reportedModelId = outcome.modelUsed
                    }
                    val check = task.verify(workDir, terminalEngine)
                    val passed = outcome.succeeded && check.passed
                    val failureReason = when {
                        !outcome.succeeded -> outcome.finalAssistantText.take(240).ifBlank { "Agent run failed" }
                        !check.passed -> check.failureReason ?: check.summary
                        else -> null
                    }
                    results.add(
                        EvalTaskResult(
                            taskId = task.id,
                            title = task.title,
                            category = task.category,
                            passed = passed,
                            failureReason = failureReason,
                            checkSummary = check.summary,
                            steps = outcome.steps,
                            toolCalls = outcome.toolCallCount,
                            promptTokens = outcome.promptTokens,
                            outputTokens = outcome.outputTokens,
                            cachedTokens = outcome.cachedTokens,
                            totalTokens = outcome.totalTokens,
                            durationMs = outcome.durationMs.takeIf { it > 0L }
                                ?: (System.currentTimeMillis() - taskStart),
                            providerUsed = outcome.providerUsed,
                            modelUsed = outcome.modelUsed
                        )
                    )
                } catch (ce: CancellationException) {
                    if (ce is TimeoutCancellationException) {
                        results.add(
                            EvalTaskResult(
                                taskId = task.id,
                                title = task.title,
                                category = task.category,
                                passed = false,
                                failureReason = "Timed out after ${perTaskTimeoutMs / 1000}s",
                                checkSummary = "Timeout",
                                durationMs = System.currentTimeMillis() - taskStart,
                                providerUsed = reportedProviderName,
                                modelUsed = reportedModelId
                            )
                        )
                    } else {
                        throw ce
                    }
                } catch (e: Exception) {
                    results.add(
                        EvalTaskResult(
                            taskId = task.id,
                            title = task.title,
                            category = task.category,
                            passed = false,
                            failureReason = e.message?.take(240) ?: "Eval execution error",
                            checkSummary = "Error",
                            durationMs = System.currentTimeMillis() - taskStart,
                            providerUsed = reportedProviderName,
                            modelUsed = reportedModelId
                        )
                    )
                } finally {
                    runCatching { sessionDao.deleteCompactionsForSession(ephemeralSession.id) }
                    runCatching { sessionDao.deleteMessagesForSession(ephemeralSession.id) }
                    runCatching { sessionDao.deleteSession(ephemeralSession.id) }
                    runCatching { workDir.deleteRecursively() }
                }
            }
        } finally {
            runCatching { runScratchDir.deleteRecursively() }
        }

        resultsDir.mkdirs()
        val outFile = File(resultsDir, "eval_${runId}.json")
        val report = EvalSuiteReport(
            runId = runId,
            label = label,
            timestampMs = nowMs,
            providerName = reportedProviderName,
            modelId = reportedModelId,
            passedCount = results.count { it.passed },
            totalCount = results.size,
            totalSteps = results.sumOf { it.steps },
            totalToolCalls = results.sumOf { it.toolCalls },
            totalPromptTokens = results.sumOf { it.promptTokens },
            totalOutputTokens = results.sumOf { it.outputTokens },
            totalCachedTokens = results.sumOf { it.cachedTokens },
            totalTokens = results.sumOf { it.totalTokens },
            totalDurationMs = results.sumOf { it.durationMs },
            results = results,
            savedJsonPath = outFile.absolutePath
        )
        outFile.writeText(report.toJsonString())
        report
    }
}
