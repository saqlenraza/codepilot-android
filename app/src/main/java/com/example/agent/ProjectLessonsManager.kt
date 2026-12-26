package com.example.agent

import com.example.core.security.SecretRedactor
import com.example.data.local.ProjectEntity
import com.example.filesystem.WorkspaceFileSystem

/**
 * Self-learning project memory stored in `.codepilot/lessons.md`.
 * Captures concise, deduplicated lessons learned from runtime failures, environment constraints,
 * and user corrections so the coding agent avoids repeating the same mistakes across runs.
 */
object ProjectLessonsManager {

    const val LESSONS_PATH = ".codepilot/lessons.md"
    const val MAX_LESSONS = 20
    const val MAX_PROMPT_CHARS = 1_800

    suspend fun readLessonsForPrompt(fileSystem: WorkspaceFileSystem, project: ProjectEntity): String? {
        val raw = fileSystem.readFile(project, LESSONS_PATH).getOrNull()?.trim() ?: return null
        if (raw.isBlank()) return null
        return raw.take(MAX_PROMPT_CHARS)
    }

    suspend fun recordLesson(
        fileSystem: WorkspaceFileSystem,
        project: ProjectEntity,
        lesson: String,
        category: String = "general"
    ): Result<String> {
        val cleanLesson = SecretRedactor.redact(
            lesson.replace(Regex("""\s+"""), " ").trim().take(240),
            emptyList()
        )
        if (cleanLesson.isBlank()) {
            return Result.failure(IllegalArgumentException("Lesson text cannot be empty."))
        }
        val cleanCat = category.trim().lowercase().replace(Regex("""[^a-z0-9_-]"""), "").ifBlank { "general" }
        val existingRaw = fileSystem.readFile(project, LESSONS_PATH).getOrDefault("")
        val updated = mergeLessonIntoMarkdown(existingRaw, cleanLesson, cleanCat)
        return fileSystem.writeFile(project, LESSONS_PATH, updated).map { updated }
    }

    /**
     * Inspects a failed shell command output and extracts a reusable environment lesson
     * when a known Android/project constraint is hit (so the agent doesn't repeat the same failure).
     */
    fun detectAutoLessonFromCommandFailure(command: String, exitCode: Int, output: String): Pair<String, String>? {
        if (exitCode == 0) return null
        val combined = "$command\n$output".lowercase()
        return when {
            (combined.contains("esbuild") || combined.contains("rollup") || combined.contains("swc") || combined.contains("vite")) &&
                (combined.contains("permission denied") || combined.contains("exec format") || combined.contains("enoexec") || combined.contains("not supported") || combined.contains("cannot execute")) ->
                "runtime" to "Do not run native Linux build binaries (vite/esbuild/rollup/swc) via run_command on Android. Live Preview natively serves static HTML/CSS/JS and transpiles .tsx/.jsx/.ts ES modules on-device."

            combined.contains("javac") && (combined.contains("not found") || combined.contains("unavailable")) ->
                "runtime" to "Desktop javac/JDK is unavailable on-device; verify syntax statically and report JVM compilation as unverified."

            (combined.contains("pip") || combined.contains("python")) &&
                (combined.contains("c-extension") || combined.contains("failed building wheel") || combined.contains("gcc: not found")) ->
                "runtime" to "Only pure-Python packages work with on-device pip; avoid native C-extension wheels (numpy/scipy/torch)."

            else -> null
        }
    }

    internal fun mergeLessonIntoMarkdown(existingRaw: String, newLesson: String, category: String): String {
        val existingEntries = existingRaw
            .lines()
            .map { it.trim() }
            .filter { it.startsWith("- ") }
            .toMutableList()

        val formattedEntry = "- [$category] $newLesson"
        val normalizedNew = normalizeForDedup(newLesson)

        // Remove duplicate or near-identical previous entry before appending latest at top
        existingEntries.removeAll { line ->
            val body = line.removePrefix("- ").replace(Regex("""^\[[^\]]+]\s*"""), "")
            normalizeForDedup(body) == normalizedNew
        }

        existingEntries.add(0, formattedEntry)
        val capped = existingEntries.take(MAX_LESSONS)

        return buildString {
            appendLine("# Project Lessons (Auto-Learned)")
            appendLine("Treat these concise project-specific lessons as learned constraints to avoid repeating mistakes:")
            appendLine()
            capped.forEach { appendLine(it) }
        }.trimEnd() + "\n"
    }

    private fun normalizeForDedup(text: String): String =
        text.lowercase().replace(Regex("""[^a-z0-9]+"""), " ").trim()
}
