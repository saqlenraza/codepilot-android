package com.example.runtime

import android.content.Context
import android.content.pm.PackageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

data class TerminalLine(
    val text: String,
    val isError: Boolean = false,
    val timestamp: Long = System.currentTimeMillis()
)

data class CommandExecutionResult(
    val command: String,
    val exitCode: Int,
    val output: String,
    val workingDir: String
)

data class RuntimeToolStatus(
    val name: String,
    val available: Boolean,
    val versionOrPath: String,
    val supportLevel: String = if (available) "Native" else "Unavailable",
    val note: String = ""
)

data class RuntimeVerificationEntry(
    val command: String,
    val exitCode: Int,
    val output: String,
    val supported: Boolean,
    val note: String
)

data class RuntimeDiagnostics(
    val shellAvailable: Boolean,
    val shellPath: String,
    val termuxInstalled: Boolean,
    val prootDetected: Boolean,
    val embeddedJGitReady: Boolean,
    val tools: List<RuntimeToolStatus>,
    val prootLimitationsNote: String
)

/**
 * Unified Android-compatible Linux Execution Environment connected to:
 * 1. Embedded Node-compatible JS runtime (QuickJS-NG ES2023 + Node core APIs)
 * 2. Embedded npm client (`registry.npmjs.org` + `package.json` scripts + `node_modules/.bin`)
 * 3. Embedded CPython 3.11 (Chaquopy signed `libpython3.11.so`) + PyPI pure-Python `pip`
 * 4. Embedded Git CLI (Eclipse JGit)
 * 5. Honest Android ART (`dalvikvm`) reporting for `java -version`
 * 6. Native Android POSIX `/system/bin/sh` with persistent per-project `cwd`, environment variables,
 *    and multi-process background execution via [PersistentProcessManager].
 */
class TerminalEngine(
    private val context: Context,
    gitEngine: GitEngine? = null,
    internal val shellBinary: String = "/system/bin/sh"
) {
    val nodeEngine = NodeJsRuntimeEngine()
    val npmManager = NpmPackageManager(nodeEngine)
    val pythonEngine = PythonRuntimeEngine(context)
    val processManager = PersistentProcessManager()

    @Volatile
    private var gitCliEngine: GitCliEngine? = gitEngine?.let { GitCliEngine(it) }

    private val runningPosixProcess = AtomicReference<Process?>(null)
    private val activeNodeCancel = AtomicReference<NodeJsRuntimeEngine.CancellationHandle?>(null)
    private val activePythonCancel = AtomicReference<PythonRuntimeEngine.CancellationHandle?>(null)

    private val sessionCwds = ConcurrentHashMap<String, File>()
    private val sessionEnvVars = ConcurrentHashMap<String, ConcurrentHashMap<String, String>>()

    fun attachGitEngine(gitEngine: GitEngine) {
        gitCliEngine = GitCliEngine(gitEngine)
    }

    fun getCurrentWorkingDir(projectId: String, defaultDir: File): File {
        val stored = sessionCwds[projectId]
        return if (stored != null && stored.exists() && stored.isDirectory) stored else defaultDir
    }

    fun resetSessionWorkingDir(projectId: String, dir: File) {
        sessionCwds[projectId] = dir
    }

    fun getEnvVars(projectId: String): Map<String, String> {
        val map = sessionEnvVars.computeIfAbsent(projectId) { ConcurrentHashMap() }
        return LinkedHashMap(map)
    }

    fun setEnvVar(projectId: String, key: String, value: String) {
        val cleanKey = key.trim()
        if (cleanKey.isEmpty() || !Regex("^[A-Za-z_][A-Za-z0-9_]*$").matches(cleanKey)) return
        sessionEnvVars.computeIfAbsent(projectId) { ConcurrentHashMap() }[cleanKey] = value
    }

    fun removeEnvVar(projectId: String, key: String) {
        sessionEnvVars[projectId]?.remove(key.trim())
    }

    fun cleanupProjectSession(projectId: String) {
        processManager.stopAllForProject(projectId)
        sessionCwds.remove(projectId)
        sessionEnvVars.remove(projectId)
    }

    private fun buildEffectiveEnv(projectId: String, workingDir: File, inlineEnv: Map<String, String> = emptyMap()): Map<String, String> {
        val env = LinkedHashMap<String, String>()
        env["HOME"] = context.filesDir.absolutePath
        env["PWD"] = workingDir.absolutePath
        env["TERM"] = "xterm-256color"
        env["LANG"] = "C.UTF-8"
        env["NODE_ENV"] = "development"
        env["PYTHONUNBUFFERED"] = "1"
        val pyPkgs = File(workingDir, ".pypackages")
        if (pyPkgs.exists()) {
            env["PYTHONPATH"] = pyPkgs.absolutePath
        }
        // Auto-load project .env if present (non-overriding user exports)
        val dotEnv = File(workingDir, ".env")
        if (dotEnv.isFile && dotEnv.length() <= 64_000L) {
            runCatching {
                dotEnv.readLines().forEach { raw ->
                    val line = raw.trim()
                    if (line.isNotEmpty() && !line.startsWith("#") && line.contains('=')) {
                        val eq = line.indexOf('=')
                        val k = line.substring(0, eq).trim()
                        val v = line.substring(eq + 1).trim().trim('"', '\'')
                        if (Regex("^[A-Za-z_][A-Za-z0-9_]*$").matches(k)) {
                            env[k] = v
                        }
                    }
                }
            }
        }
        // Apply session exports and inline overrides
        sessionEnvVars[projectId]?.forEach { (k, v) -> env[k] = v }
        inlineEnv.forEach { (k, v) -> env[k] = v }
        return env
    }

    /**
     * Streams a command interactively in the Shell pane, routing to the embedded runtimes
     * or launching a persistent background process when [forceBackground] is true or the command
     * ends with `&` / is a long-running dev server (`npm run dev`, `python -m http.server`).
     */
    fun streamCommand(
        command: String,
        workingDir: File,
        projectId: String = workingDir.absolutePath,
        forceBackground: Boolean = false,
        onWorkingDirChanged: (File) -> Unit = {},
        onLocalServerDetected: (String) -> Unit = {}
    ): Flow<TerminalLine> = channelFlow {
        val startDir = getCurrentWorkingDir(projectId, workingDir)
        val safeDir = if (startDir.exists() && startDir.isDirectory) startDir else context.filesDir
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return@channelFlow

        val isBackgroundRequest = forceBackground || (trimmed.endsWith("&") && !trimmed.endsWith("&&"))
        if (isBackgroundRequest) {
            val cleanCmd = if (trimmed.endsWith("&") && !trimmed.endsWith("&&")) {
                trimmed.dropLast(1).trimEnd()
            } else {
                trimmed
            }
            val proc = launchBackgroundCommand(
                projectId = projectId,
                command = cleanCmd,
                workingDir = safeDir,
                onLineMirror = { line -> trySend(line) },
                onUrlDetected = onLocalServerDetected
            )
            trySend(TerminalLine("[Started persistent process #${proc.id} (${proc.runtimeKind})] ${proc.command}"))
            trySend(TerminalLine("Use the Active Processes bar above to view logs, open Live Preview, or stop #${proc.id}."))
            return@channelFlow
        }

        val exitCode = executeCommandChain(
            command = trimmed,
            projectId = projectId,
            initialDir = safeDir,
            extraEnv = emptyMap(),
            onWorkingDirChanged = onWorkingDirChanged,
            onLine = { text, isErr -> trySend(TerminalLine(text, isError = isErr)) },
            onUrlDetected = onLocalServerDetected,
            isStillActive = { isActive }
        )
        trySend(TerminalLine("[exit code: $exitCode]", isError = exitCode != 0))
    }

    /**
     * Launches a persistent background process tracked by [processManager] (survives switching
     * tabs and allows running interactive shell commands concurrently).
     */
    fun launchBackgroundCommand(
        projectId: String,
        command: String,
        workingDir: File,
        onLineMirror: (TerminalLine) -> Unit = {},
        onUrlDetected: (String) -> Unit = {}
    ): ManagedProcess {
        val safeDir = if (workingDir.exists() && workingDir.isDirectory) workingDir else context.filesDir
        val parsed = ShellCommandParser.parseInvocation(command)
        val runtimeKind = classifyRuntimeKind(parsed.executable)
        val nodeCancel = NodeJsRuntimeEngine.CancellationHandle()
        val pyCancel = PythonRuntimeEngine.CancellationHandle()
        val posixProcRef = AtomicReference<Process?>(null)

        return processManager.launchProcess(
            projectId = projectId,
            command = command,
            runtimeKind = runtimeKind,
            workingDir = safeDir,
            onCancel = {
                nodeCancel.cancel()
                pyCancel.cancel()
                runCatching { posixProcRef.getAndSet(null)?.destroyForcibly() }
            },
            onLineMirror = onLineMirror,
            onUrlDetected = onUrlDetected
        ) { emitLine, notifyUrl ->
            executeCommandChain(
                command = command,
                projectId = projectId,
                initialDir = safeDir,
                extraEnv = emptyMap(),
                onWorkingDirChanged = {},
                onLine = emitLine,
                onUrlDetected = notifyUrl,
                nodeCancelOverride = nodeCancel,
                pyCancelOverride = pyCancel,
                posixRefOverride = posixProcRef,
                isStillActive = { !nodeCancel.isCancelled() && !pyCancel.cancelled.get() }
            )
        }
    }

    /**
     * Captures command output for the AI Coding Agent (`run_command` tool) and verification checks.
     */
    suspend fun runCommandCapture(
        command: String,
        workingDir: File,
        timeoutMs: Long = 35_000L,
        projectId: String = workingDir.absolutePath,
        extraEnv: Map<String, String> = emptyMap()
    ): CommandExecutionResult = withContext(Dispatchers.IO) {
        val startDir = getCurrentWorkingDir(projectId, workingDir)
        val safeDir = if (startDir.exists() && startDir.isDirectory) startDir else context.filesDir
        val sb = StringBuilder()
        var currentDir = safeDir
        val nodeCancel = NodeJsRuntimeEngine.CancellationHandle()
        val pyCancel = PythonRuntimeEngine.CancellationHandle()
        val posixProcRef = AtomicReference<Process?>(null)

        fun cancelThisInvocation() {
            nodeCancel.cancel()
            pyCancel.cancel()
            runCatching { posixProcRef.getAndSet(null)?.destroyForcibly() }
        }

        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) {
                cancelThisInvocation()
            }
        }

        val code = try {
            kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
                executeCommandChain(
                    command = command.trim(),
                    projectId = projectId,
                    initialDir = safeDir,
                    extraEnv = extraEnv,
                    onWorkingDirChanged = { currentDir = it },
                    onLine = { line, _ ->
                        if (sb.length < 32_000) {
                            sb.appendLine(line)
                        }
                    },
                    onUrlDetected = {},
                    nodeCancelOverride = nodeCancel,
                    pyCancelOverride = pyCancel,
                    posixRefOverride = posixProcRef,
                    isStillActive = { !nodeCancel.isCancelled() && !pyCancel.cancelled.get() }
                )
            } ?: run {
                cancelThisInvocation()
                sb.appendLine("[Timed out after ${timeoutMs / 1000}s]")
                124
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            cancelThisInvocation()
            throw e
        } finally {
            cancelHandle?.dispose()
        }

        CommandExecutionResult(
            command = command,
            exitCode = code,
            output = sb.toString().trim(),
            workingDir = currentDir.absolutePath
        )
    }

    fun stopActiveProcess(): Boolean {
        var stopped = false
        runningPosixProcess.getAndSet(null)?.let {
            runCatching { it.destroyForcibly() }
            stopped = true
        }
        activeNodeCancel.getAndSet(null)?.let {
            it.cancel()
            stopped = true
        }
        activePythonCancel.getAndSet(null)?.let {
            it.cancel()
            stopped = true
        }
        return stopped
    }

    /**
     * Runs real live verification commands on this device — zero mocked results.
     */
    suspend fun runVerificationSuite(workingDir: File): List<RuntimeVerificationEntry> = withContext(Dispatchers.IO) {
        val safeDir = if (workingDir.exists() && workingDir.isDirectory) workingDir else context.filesDir
        val checks = listOf(
            "node -v" to "Embedded QuickJS-NG ES2023 + Node APIs (fs, path, http, fetch, require, process)",
            "npm -v" to "Embedded npmjs.org registry installer & package.json script runner",
            "python --version" to "Embedded CPython 3.11 (Chaquopy native libpython3.11.so)",
            "pip --version" to "Pure-Python PyPI wheel installer (.pypackages); C-extension wheels blocked by Android W^X",
            "git --version" to "Embedded Eclipse JGit CLI (init, status, add, commit, branch, diff, pull, push, clone)",
            "java -version" to "Android Runtime (ART / dalvikvm); desktop OpenJDK javac compiler is not bundled on Android"
        )
        checks.map { (cmd, note) ->
            val res = runCommandCapture(cmd, safeDir, timeoutMs = 15_000L)
            RuntimeVerificationEntry(
                command = cmd,
                exitCode = res.exitCode,
                output = res.output.ifBlank { "(no output)" },
                supported = res.exitCode == 0,
                note = note
            )
        }
    }

    suspend fun inspectRuntime(): RuntimeDiagnostics = withContext(Dispatchers.IO) {
        val termuxInstalled = runCatching {
            context.packageManager.getPackageInfo("com.termux", 0)
            true
        }.getOrDefault(false)

        val shellFile = File("/system/bin/sh")
        val probes = listOf(
            Triple("node", "node -v", "Embedded QuickJS-NG ES2023 + Node core APIs"),
            Triple("npm", "npm -v", "Embedded npmjs.org installer & script runner"),
            Triple("python", "python --version", "Embedded Chaquopy CPython 3.11"),
            Triple("pip", "pip --version", "Pure-Python PyPI wheels (.pypackages)"),
            Triple("git", "git --version", "Embedded Eclipse JGit"),
            Triple("java", "java -version", "Android ART (dalvikvm); no desktop javac"),
            Triple("sh", "command -v sh", "Android POSIX shell (/system/bin/sh)")
        )
        val toolStatuses = probes.map { (label, cmd, note) ->
            val res = runCatching { runCommandCapture(cmd, context.filesDir, 10_000L) }.getOrNull()
            val ok = res != null && res.exitCode == 0 && res.output.isNotBlank()
            val support = when {
                !ok -> "Unavailable"
                label == "java" -> "ART Only"
                label == "pip" || label == "npm" -> "Pure-JS/Py"
                else -> "Embedded Native"
            }
            RuntimeToolStatus(
                name = label,
                available = ok,
                versionOrPath = if (ok) res.output.lines().first().take(72) else "Not available",
                supportLevel = support,
                note = note
            )
        }

        RuntimeDiagnostics(
            shellAvailable = shellFile.exists() && shellFile.canExecute(),
            shellPath = shellFile.absolutePath,
            termuxInstalled = termuxInstalled,
            prootDetected = false,
            embeddedJGitReady = true,
            tools = toolStatuses,
            prootLimitationsNote = "CodePilot bundles signed native QuickJS-NG ES2023 (Node-compatible APIs), CPython 3.11 (Chaquopy), Eclipse JGit, and Android POSIX sh inside the APK (100% Android 10–16 W^X & Google Play compliant). " +
                "Limitations: native Linux C/C++/Rust binary addons (esbuild/swc/sharp, compiled C-extension pip wheels like numpy/torch) and desktop OpenJDK javac are not supported on-device. Use pure Node.js/Python scripts, or run those builds on a computer or CI."
        )
    }

    // --- Core Execution Chain & Dispatcher ---

    private suspend fun executeCommandChain(
        command: String,
        projectId: String,
        initialDir: File,
        extraEnv: Map<String, String>,
        onWorkingDirChanged: (File) -> Unit,
        onLine: (String, Boolean) -> Unit,
        onUrlDetected: (String) -> Unit,
        nodeCancelOverride: NodeJsRuntimeEngine.CancellationHandle? = null,
        pyCancelOverride: PythonRuntimeEngine.CancellationHandle? = null,
        posixRefOverride: AtomicReference<Process?>? = null,
        isStillActive: () -> Boolean
    ): Int {
        var currentDir = initialDir
        val segments = ShellCommandParser.splitChainedCommands(command)
        if (segments.isEmpty()) return 0

        var lastExit = 0
        for (segment in segments) {
            if (!isStillActive()) return 130
            if (segment.operatorBefore == ShellCommandParser.ChainOperator.AND && lastExit != 0) {
                break
            }
            val (code, newDir) = executeSingleSegment(
                rawSegment = segment.rawCommand,
                projectId = projectId,
                workingDir = currentDir,
                extraEnv = extraEnv,
                onLine = onLine,
                onUrlDetected = onUrlDetected,
                nodeCancelOverride = nodeCancelOverride,
                pyCancelOverride = pyCancelOverride,
                posixRefOverride = posixRefOverride,
                isStillActive = isStillActive
            )
            lastExit = code
            if (newDir != currentDir) {
                currentDir = newDir
                sessionCwds[projectId] = newDir
                onWorkingDirChanged(newDir)
            }
        }
        return lastExit
    }

    private suspend fun executeSingleSegment(
        rawSegment: String,
        projectId: String,
        workingDir: File,
        extraEnv: Map<String, String>,
        onLine: (String, Boolean) -> Unit,
        onUrlDetected: (String) -> Unit,
        nodeCancelOverride: NodeJsRuntimeEngine.CancellationHandle?,
        pyCancelOverride: PythonRuntimeEngine.CancellationHandle?,
        posixRefOverride: AtomicReference<Process?>?,
        isStillActive: () -> Boolean
    ): Pair<Int, File> {
        // If segment uses pipes/redirections/subshells, check if first word is an embedded tool;
        // otherwise delegate directly to /system/bin/sh so full POSIX pipelines work.
        val hasShellMeta = ShellCommandParser.containsShellMetacharacters(rawSegment)
        val parsed = ShellCommandParser.parseInvocation(rawSegment)
        val mergedEnv = buildEffectiveEnv(projectId, workingDir, extraEnv + parsed.inlineEnv)

        // Pure `KEY=VAL` assignment with no command updates session env
        if (parsed.tokens.isEmpty() && parsed.inlineEnv.isNotEmpty() && !hasShellMeta) {
            parsed.inlineEnv.forEach { (k, v) -> setEnvVar(projectId, k, v) }
            return 0 to workingDir
        }

        val exe = parsed.executable
        val expandedArgs = parsed.args.map { ShellCommandParser.expandEnvVars(it, mergedEnv) }

        if (hasShellMeta && exe !in EMBEDDED_COMMANDS) {
            val code = executePosixShell(rawSegment, workingDir, mergedEnv, onLine, onUrlDetected, posixRefOverride, isStillActive)
            return code to workingDir
        }

        // Built-in shell state commands
        when (exe) {
            "cd" -> {
                val targetArg = expandedArgs.firstOrNull().orEmpty()
                val nextDir = when {
                    targetArg.isBlank() || targetArg == "~" -> context.filesDir
                    targetArg.startsWith("~/") -> File(context.filesDir, targetArg.removePrefix("~/"))
                    else -> {
                        val f = File(targetArg)
                        if (f.isAbsolute) f else File(workingDir, targetArg)
                    }
                }.canonicalFile
                return if (nextDir.exists() && nextDir.isDirectory) {
                    0 to nextDir
                } else {
                    onLine("cd: no such directory: $targetArg", true)
                    1 to workingDir
                }
            }

            "pwd" -> {
                onLine(workingDir.absolutePath, false)
                return 0 to workingDir
            }

            "export" -> {
                if (expandedArgs.isEmpty()) {
                    mergedEnv.entries.sortedBy { it.key }.forEach { (k, v) ->
                        onLine("export $k=\"$v\"", false)
                    }
                    return 0 to workingDir
                }
                for (arg in expandedArgs) {
                    val eq = arg.indexOf('=')
                    if (eq > 0) {
                        setEnvVar(projectId, arg.substring(0, eq), arg.substring(eq + 1))
                    }
                }
                return 0 to workingDir
            }

            "unset" -> {
                expandedArgs.forEach { removeEnvVar(projectId, it) }
                return 0 to workingDir
            }

            "env", "printenv" -> {
                if (expandedArgs.size == 1 && exe == "printenv") {
                    val v = mergedEnv[expandedArgs.first()]
                    if (v != null) {
                        onLine(v, false)
                        return 0 to workingDir
                    }
                    return 1 to workingDir
                }
                mergedEnv.entries.sortedBy { it.key }.forEach { (k, v) ->
                    onLine("$k=$v", false)
                }
                return 0 to workingDir
            }

            "jobs" -> {
                val procs = processManager.processes.value.filter { it.projectId == projectId }
                if (procs.isEmpty()) {
                    onLine("No background jobs in this project.", false)
                } else {
                    procs.forEach { p ->
                        val urlPart = p.detectedUrl?.let { " -> $it" }.orEmpty()
                        onLine("[#${p.id}] ${p.status.name.padEnd(7)} (${p.runtimeKind}) ${p.command}$urlPart", false)
                    }
                }
                return 0 to workingDir
            }

            "kill" -> {
                val targetStr = expandedArgs.lastOrNull()?.removePrefix("%")?.removePrefix("#")
                val id = targetStr?.toIntOrNull()
                if (id == null) {
                    onLine("usage: kill <job-id> (see `jobs`)", true)
                    return 1 to workingDir
                }
                val ok = processManager.stopProcess(id)
                if (ok) {
                    onLine("Stopped job #$id", false)
                    return 0 to workingDir
                } else {
                    onLine("kill: no active job #$id", true)
                    return 1 to workingDir
                }
            }

            "which" -> {
                if (expandedArgs.isEmpty()) return 1 to workingDir
                var allFound = true
                for (name in expandedArgs) {
                    val resolved = resolveWhich(name, workingDir)
                    if (resolved != null) {
                        onLine(resolved, false)
                    } else {
                        onLine("$name not found", true)
                        allFound = false
                    }
                }
                return (if (allFound) 0 else 1) to workingDir
            }

            "node", "nodejs" -> {
                val handle = nodeCancelOverride ?: NodeJsRuntimeEngine.CancellationHandle().also { activeNodeCancel.set(it) }
                val code = try {
                    nodeEngine.executeNode(
                        args = expandedArgs,
                        workingDir = workingDir,
                        env = mergedEnv,
                        cancellation = handle,
                        onLine = onLine,
                        onUrlDetected = onUrlDetected
                    )
                } finally {
                    if (nodeCancelOverride == null) activeNodeCancel.compareAndSet(handle, null)
                }
                return code to workingDir
            }

            "npm" -> {
                val code = npmManager.executeNpm(
                    args = expandedArgs,
                    workingDir = workingDir,
                    env = mergedEnv,
                    runSubCommand = { subCmd, subDir, subEnv ->
                        executeCommandChain(
                            command = subCmd,
                            projectId = projectId,
                            initialDir = subDir,
                            extraEnv = subEnv,
                            onWorkingDirChanged = {},
                            onLine = onLine,
                            onUrlDetected = onUrlDetected,
                            nodeCancelOverride = nodeCancelOverride,
                            pyCancelOverride = pyCancelOverride,
                            posixRefOverride = posixRefOverride,
                            isStillActive = isStillActive
                        )
                    },
                    onLine = onLine
                )
                return code to workingDir
            }

            "npx" -> {
                val binName = expandedArgs.firstOrNull()
                if (binName.isNullOrBlank()) {
                    onLine("usage: npx <local-bin> [args...]", true)
                    return 1 to workingDir
                }
                val binScript = npmManager.resolveLocalBinScript(binName, workingDir)
                if (binScript == null) {
                    onLine("npx: '$binName' is not installed in node_modules/.bin. Run `npm install $binName` first.", true)
                    return 127 to workingDir
                }
                val handle = nodeCancelOverride ?: NodeJsRuntimeEngine.CancellationHandle().also { activeNodeCancel.set(it) }
                val code = try {
                    nodeEngine.executeNode(
                        args = listOf(binScript.absolutePath) + expandedArgs.drop(1),
                        workingDir = workingDir,
                        env = mergedEnv,
                        cancellation = handle,
                        onLine = onLine,
                        onUrlDetected = onUrlDetected
                    )
                } finally {
                    if (nodeCancelOverride == null) activeNodeCancel.compareAndSet(handle, null)
                }
                return code to workingDir
            }

            "python", "python3" -> {
                val handle = pyCancelOverride ?: PythonRuntimeEngine.CancellationHandle().also { activePythonCancel.set(it) }
                val code = try {
                    pythonEngine.executePython(
                        args = expandedArgs,
                        workingDir = workingDir,
                        env = mergedEnv,
                        cancellation = handle,
                        onLine = onLine,
                        onUrlDetected = onUrlDetected
                    )
                } finally {
                    if (pyCancelOverride == null) activePythonCancel.compareAndSet(handle, null)
                }
                return code to workingDir
            }

            "pip", "pip3" -> {
                val code = pythonEngine.executePip(
                    args = expandedArgs,
                    workingDir = workingDir,
                    onLine = onLine
                )
                return code to workingDir
            }

            "git" -> {
                val cli = gitCliEngine
                if (cli == null) {
                    onLine("git: embedded JGit engine not initialized.", true)
                    return 127 to workingDir
                }
                val code = cli.execute(expandedArgs, workingDir, onLine)
                return code to workingDir
            }

            "java" -> {
                val code = handleJavaCommand(expandedArgs, workingDir, mergedEnv, onLine)
                return code to workingDir
            }

            "javac" -> {
                onLine(
                    "javac: not supported on-device. Android provides the ART runtime (`dalvikvm`), not a desktop OpenJDK compiler (`javac`). " +
                        "Use pure Node.js/Python scripts, or run JDK/Maven/Gradle builds on a computer or CI.",
                    true
                )
                return 127 to workingDir
            }
        }

        // Check if command matches a local `node_modules/.bin/<exe>` JS CLI tool!
        if (!hasShellMeta && exe.isNotBlank()) {
            val localBin = npmManager.resolveLocalBinScript(exe, workingDir)
            if (localBin != null) {
                val handle = nodeCancelOverride ?: NodeJsRuntimeEngine.CancellationHandle().also { activeNodeCancel.set(it) }
                val code = try {
                    nodeEngine.executeNode(
                        args = listOf(localBin.absolutePath) + expandedArgs,
                        workingDir = workingDir,
                        env = mergedEnv,
                        cancellation = handle,
                        onLine = onLine,
                        onUrlDetected = onUrlDetected
                    )
                } finally {
                    if (nodeCancelOverride == null) activeNodeCancel.compareAndSet(handle, null)
                }
                return code to workingDir
            }
        }

        // Default: execute real POSIX command via `/system/bin/sh`
        val code = executePosixShell(rawSegment, workingDir, mergedEnv, onLine, onUrlDetected, posixRefOverride, isStillActive)
        return code to workingDir
    }

    private suspend fun handleJavaCommand(
        args: List<String>,
        workingDir: File,
        env: Map<String, String>,
        onLine: (String, Boolean) -> Unit
    ): Int {
        // 1. If a real `java` binary exists in PATH, execute it directly
        val pathCheck = runPosixQuick("command -v java", workingDir, env)
        if (pathCheck.first == 0 && pathCheck.second.isNotBlank()) {
            val quotedArgs = args.joinToString(" ") { "'${it.replace("'", "'\\''")}'" }
            return executePosixShell("java $quotedArgs", workingDir, env, onLine, {}, null) { true }
        }

        // 2. For `java -version` / `java --version`, report real Android Runtime (ART / dalvikvm) honestly
        val first = args.firstOrNull().orEmpty()
        if (first == "-version" || first == "--version" || first == "-showversion") {
            val dalvikBin = File("/system/bin/dalvikvm")
            var dalvikLine: String? = null
            if (dalvikBin.exists() && dalvikBin.canExecute()) {
                val probe = runPosixQuick("/system/bin/dalvikvm -showversion 2>&1 | head -n 3", workingDir, env)
                if (probe.second.isNotBlank()) {
                    dalvikLine = probe.second.trim()
                }
            }
            val vmName = System.getProperty("java.vm.name") ?: "Android Runtime (ART)"
            val vmVer = System.getProperty("java.vm.version") ?: "unknown"
            val specVer = System.getProperty("java.specification.version") ?: "unknown"
            val arch = System.getProperty("os.arch") ?: "unknown"
            onLine("java runtime: $vmName $vmVer (Java spec $specVer, arch $arch)", false)
            if (!dalvikLine.isNullOrBlank()) {
                dalvikLine.lines().take(3).forEach { onLine(it, false) }
            }
            onLine("[compat note] Android includes ART (`dalvikvm`), not desktop OpenJDK (`javac` / standard desktop JVM).", false)
            return 0
        }

        onLine(
            "java: executing desktop JVM arguments (${args.joinToString(" ")}) is not supported on-device. " +
                "Android runs DEX bytecode on ART (`dalvikvm`), not desktop `.class`/`.jar` OpenJDK binaries. " +
                "Use `java -version` to inspect the local ART runtime, or run desktop JVM builds on a computer or CI.",
            true
        )
        return 127
    }

    private fun resolveShellBinary(): String = shellBinary

    private suspend fun executePosixShell(
        command: String,
        workingDir: File,
        env: Map<String, String>,
        onLine: (String, Boolean) -> Unit,
        onUrlDetected: (String) -> Unit,
        posixRefOverride: AtomicReference<Process?>?,
        isStillActive: () -> Boolean
    ): Int = withContext(Dispatchers.IO) {
        val shellBin = resolveShellBinary()
        val pb = ProcessBuilder(shellBin, "-c", command)
            .directory(workingDir)
            .redirectErrorStream(true)
        val pbEnv = pb.environment()
        env.forEach { (k, v) -> pbEnv[k] = v }

        val process = try {
            pb.start()
        } catch (e: Exception) {
            onLine("Failed to start $shellBin: ${e.message}", true)
            return@withContext 127
        }

        val targetRef = posixRefOverride ?: runningPosixProcess
        targetRef.set(process)
        val cancelHandle = kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]?.invokeOnCompletion { cause ->
            if (cause != null) {
                runCatching { process.destroyForcibly() }
            }
        }
        try {
            BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                var line = reader.readLine()
                while (line != null && isStillActive()) {
                    onLine(line, false)
                    ShellCommandParser.detectLocalServerUrl(line)?.let(onUrlDetected)
                    line = reader.readLine()
                }
            }
            process.waitFor()
        } catch (e: Exception) {
            onLine("Shell process interrupted: ${e.message}", true)
            130
        } finally {
            cancelHandle?.dispose()
            targetRef.compareAndSet(process, null)
            runCatching { process.destroyForcibly() }
        }
    }

    private fun runPosixQuick(command: String, workingDir: File, env: Map<String, String>): Pair<Int, String> {
        return runCatching {
            val pb = ProcessBuilder(resolveShellBinary(), "-c", command)
                .directory(workingDir)
                .redirectErrorStream(true)
            env.forEach { (k, v) -> pb.environment()[k] = v }
            val proc = pb.start()
            val out = proc.inputStream.bufferedReader().readText()
            val finished = proc.waitFor(3, TimeUnit.SECONDS)
            if (!finished) proc.destroyForcibly()
            (if (finished) proc.exitValue() else -1) to out.trim()
        }.getOrDefault(-1 to "")
    }

    private fun resolveWhich(name: String, workingDir: File): String? {
        return when (name) {
            "node", "nodejs" -> "embedded://quickjs-ng (Node-compatible ES2023 runtime)"
            "npm", "npx" -> "embedded://codepilot-npm (registry.npmjs.org + Node.js)"
            "python", "python3" -> "embedded://chaquopy-cpython-3.11 (libpython3.11.so)"
            "pip", "pip3" -> "embedded://codepilot-pip (PyPI pure-Python wheels)"
            "git" -> "embedded://eclipse-jgit"
            "java" -> if (File("/system/bin/dalvikvm").exists()) "/system/bin/dalvikvm (Android ART)" else "embedded://android-art"
            else -> {
                npmManager.resolveLocalBinScript(name, workingDir)?.absolutePath
                    ?: runPosixQuick("command -v $name", workingDir, emptyMap())
                        .takeIf { it.first == 0 && it.second.isNotBlank() }?.second
            }
        }
    }

    private fun classifyRuntimeKind(executable: String): String = when (executable) {
        "node", "nodejs" -> "Node.js"
        "npm", "npx" -> "npm"
        "python", "python3" -> "Python"
        "pip", "pip3" -> "pip"
        "git" -> "Git"
        "java" -> "ART"
        else -> "Shell"
    }

    companion object {
        private val EMBEDDED_COMMANDS = setOf(
            "cd", "pwd", "export", "unset", "env", "printenv", "jobs", "kill", "which",
            "node", "nodejs", "npm", "npx", "python", "python3", "pip", "pip3", "git", "java", "javac"
        )
    }
}
