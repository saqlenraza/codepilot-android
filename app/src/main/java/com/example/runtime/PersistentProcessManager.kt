package com.example.runtime

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

enum class ProcessStatus {
    RUNNING,
    EXITED,
    STOPPED
}

data class ManagedProcess(
    val id: Int,
    val projectId: String,
    val command: String,
    val runtimeKind: String,
    val workingDir: String,
    val status: ProcessStatus = ProcessStatus.RUNNING,
    val exitCode: Int? = null,
    val startedAtMs: Long = System.currentTimeMillis(),
    val detectedUrl: String? = null,
    val logs: List<TerminalLine> = emptyList()
)

/**
 * Tracks persistent long-running processes (e.g., `npm run dev`, `node server.js`,
 * `python -m http.server`, or trailing `&` background commands) independently of foreground
 * terminal commands, capturing live logs, exit codes, and auto-detected localhost preview URLs.
 */
class PersistentProcessManager {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val nextId = AtomicInteger(1)
    private val activeJobs = ConcurrentHashMap<Int, Job>()
    private val cancelCallbacks = ConcurrentHashMap<Int, () -> Unit>()

    private val _processes = MutableStateFlow<List<ManagedProcess>>(emptyList())
    val processes: StateFlow<List<ManagedProcess>> = _processes.asStateFlow()

    fun launchProcess(
        projectId: String,
        command: String,
        runtimeKind: String,
        workingDir: File,
        onCancel: () -> Unit,
        onLineMirror: (TerminalLine) -> Unit = {},
        onUrlDetected: (String) -> Unit = {},
        runner: suspend (
            emitLine: (String, Boolean) -> Unit,
            notifyUrl: (String) -> Unit
        ) -> Int
    ): ManagedProcess {
        val pid = nextId.getAndIncrement()
        val initial = ManagedProcess(
            id = pid,
            projectId = projectId,
            command = command,
            runtimeKind = runtimeKind,
            workingDir = workingDir.absolutePath,
            status = ProcessStatus.RUNNING,
            logs = listOf(TerminalLine("[bg #$pid started] $command"))
        )
        _processes.update { (it + initial).takeLast(20) }
        cancelCallbacks[pid] = onCancel

        val job = scope.launch {
            var code = 0
            try {
                code = runner(
                    { text, isErr ->
                        val line = TerminalLine(text, isError = isErr)
                        appendLog(pid, line)
                        onLineMirror(line)
                    },
                    { url ->
                        setDetectedUrl(pid, url)
                        onUrlDetected(url)
                    }
                )
            } catch (t: Throwable) {
                val errLine = TerminalLine("[bg #$pid error] ${t.message}", isError = true)
                appendLog(pid, errLine)
                onLineMirror(errLine)
                code = 1
            } finally {
                activeJobs.remove(pid)
                cancelCallbacks.remove(pid)
                _processes.update { list ->
                    list.map { p ->
                        if (p.id == pid) {
                            val finalStatus = if (p.status == ProcessStatus.STOPPED) {
                                ProcessStatus.STOPPED
                            } else {
                                ProcessStatus.EXITED
                            }
                            p.copy(
                                status = finalStatus,
                                exitCode = code,
                                logs = (p.logs + TerminalLine("[bg #$pid exited with code $code]", isError = code != 0)).takeLast(300)
                            )
                        } else p
                    }
                }
            }
        }
        activeJobs[pid] = job
        return initial
    }

    fun stopProcess(id: Int): Boolean {
        val cancelFn = cancelCallbacks.remove(id)
        val job = activeJobs.remove(id)
        if (cancelFn == null && job == null) return false
        _processes.update { list ->
            list.map { p ->
                if (p.id == id) {
                    p.copy(
                        status = ProcessStatus.STOPPED,
                        logs = (p.logs + TerminalLine("[Stopped by user]", isError = true)).takeLast(300)
                    )
                } else p
            }
        }
        runCatching { cancelFn?.invoke() }
        runCatching { job?.cancel() }
        return true
    }

    fun dismissFinishedProcess(id: Int) {
        _processes.update { list ->
            list.filterNot { it.id == id && it.status != ProcessStatus.RUNNING }
        }
    }

    fun stopAllForProject(projectId: String) {
        _processes.value
            .filter { it.projectId == projectId && it.status == ProcessStatus.RUNNING }
            .forEach { stopProcess(it.id) }
    }

    fun stopAll() {
        _processes.value
            .filter { it.status == ProcessStatus.RUNNING }
            .forEach { stopProcess(it.id) }
    }

    fun runningForProject(projectId: String): List<ManagedProcess> =
        _processes.value.filter { it.projectId == projectId && it.status == ProcessStatus.RUNNING }

    private fun appendLog(id: Int, line: TerminalLine) {
        _processes.update { list ->
            list.map { p ->
                if (p.id == id) p.copy(logs = (p.logs + line).takeLast(300)) else p
            }
        }
    }

    private fun setDetectedUrl(id: Int, url: String) {
        _processes.update { list ->
            list.map { p ->
                if (p.id == id) p.copy(detectedUrl = url) else p
            }
        }
    }
}
