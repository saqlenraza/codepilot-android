package com.example.runtime

import java.util.concurrent.ConcurrentHashMap

/**
 * Thread-safe per-project ring buffer of WebView Live Preview console messages.
 * Populated by WorkspaceViewModel as Preview runs, and queried by CodingAgentEngine's
 * `check_preview_errors` tool so the AI can self-heal runtime JS/CSS errors.
 */
class PreviewConsoleStore(private val maxEntriesPerProject: Int = 120) {

    private val logsByProject = ConcurrentHashMap<String, ArrayDeque<String>>()

    fun append(projectId: String, entry: String) {
        val clean = entry.trim()
        if (projectId.isBlank() || clean.isEmpty()) return
        val queue = logsByProject.computeIfAbsent(projectId) { ArrayDeque() }
        synchronized(queue) {
            queue.addLast(clean)
            while (queue.size > maxEntriesPerProject) {
                queue.removeFirst()
            }
        }
    }

    fun clear(projectId: String) {
        if (projectId.isBlank()) return
        logsByProject.remove(projectId)
    }

    fun getLogs(projectId: String): List<String> {
        val queue = logsByProject[projectId] ?: return emptyList()
        return synchronized(queue) { queue.toList() }
    }

    fun buildAgentReport(projectId: String): String {
        val logs = getLogs(projectId)
        if (logs.isEmpty()) {
            return "No Live Preview console messages captured for this project yet. (If the user opens the Preview tab, console.log / console.warn / uncaught JS errors will appear here.)"
        }
        val errors = logs.filter { it.startsWith("[ERROR]", ignoreCase = true) || it.contains("Uncaught", ignoreCase = true) || it.contains("TypeError", ignoreCase = true) || it.contains("ReferenceError", ignoreCase = true) }
        val warnings = logs.filter { it.startsWith("[WARNING]", ignoreCase = true) || it.startsWith("[WARN]", ignoreCase = true) }
        return buildString {
            appendLine("Live Preview Console Summary: ${errors.size} error(s), ${warnings.size} warning(s), ${logs.size} total entry(ies).")
            if (errors.isNotEmpty()) {
                appendLine()
                appendLine("Errors:")
                errors.takeLast(25).forEach { appendLine("- $it") }
            }
            if (warnings.isNotEmpty()) {
                appendLine()
                appendLine("Warnings:")
                warnings.takeLast(15).forEach { appendLine("- $it") }
            }
            appendLine()
            appendLine("Recent Console Tail:")
            logs.takeLast(20).forEach { appendLine("  $it") }
        }.trim()
    }
}
