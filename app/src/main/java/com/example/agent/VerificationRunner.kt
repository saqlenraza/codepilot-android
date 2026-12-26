package com.example.agent

import com.example.data.local.ProjectEntity
import com.example.filesystem.WorkspaceFileSystem
import com.example.runtime.NodeJsRuntimeEngine
import com.example.runtime.PreviewConsoleStore
import com.example.runtime.TerminalEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

enum class VerificationStatus {
    PASSED,
    FAILED,
    NOT_VERIFIED
}

data class VerificationCheckEntry(
    val name: String,
    val status: VerificationStatus,
    val summary: String,
    val errorLines: List<String> = emptyList()
)

data class VerificationReport(
    val scope: String,
    val overallStatus: VerificationStatus,
    val checks: List<VerificationCheckEntry>,
    val passedCount: Int,
    val failedCount: Int,
    val notVerifiedCount: Int,
    val errorLines: List<String>,
    val reason: String
) {
    /**
     * Compact, structured output returned to the coding agent from `run_checks`.
     * Caps error output to at most [MAX_ERROR_LINES] lines.
     */
    fun toToolOutput(): String = buildString {
        appendLine("status: ${overallStatus.name} (scope=$scope, passed=$passedCount, failed=$failedCount, not_verified=$notVerifiedCount)")
        if (reason.isNotBlank()) {
            appendLine("summary: $reason")
        }
        if (checks.isNotEmpty()) {
            appendLine("checks:")
            checks.forEach { entry ->
                val tag = when (entry.status) {
                    VerificationStatus.PASSED -> "PASS"
                    VerificationStatus.FAILED -> "FAIL"
                    VerificationStatus.NOT_VERIFIED -> "NOT_VERIFIED"
                }
                appendLine("- [$tag] ${entry.name}: ${entry.summary}")
            }
        }
        if (errorLines.isNotEmpty()) {
            appendLine("errors (first ${errorLines.size} of up to $MAX_ERROR_LINES lines):")
            errorLines.take(MAX_ERROR_LINES).forEach { appendLine("  $it") }
        }
    }.trim()

    fun toShortSummary(): String = when (overallStatus) {
        VerificationStatus.PASSED -> "Passed $passedCount check${if (passedCount == 1) "" else "s"}"
        VerificationStatus.FAILED -> "Failed $failedCount/${checks.size} check${if (checks.size == 1) "" else "s"}"
        VerificationStatus.NOT_VERIFIED -> "Not verified"
    }

    /**
     * Produces the mandatory canonical verification line enforced on the final assistant message.
     */
    fun toFinalStatusLine(repairAttemptsUsed: Int = 0): String = when (overallStatus) {
        VerificationStatus.PASSED -> {
            val names = checks.filter { it.status == VerificationStatus.PASSED }.joinToString(", ") { it.name }
            val checkWord = if (passedCount == 1) "check" else "checks"
            if (names.isNotBlank()) {
                "Verified: Passed $passedCount $checkWord ($names)."
            } else {
                "Verified: Passed $passedCount $checkWord."
            }
        }
        VerificationStatus.FAILED -> {
            val failedNames = checks.filter { it.status == VerificationStatus.FAILED }.joinToString(", ") { it.name }
            val attemptNote = if (repairAttemptsUsed > 0) " after $repairAttemptsUsed repair attempt${if (repairAttemptsUsed == 1) "" else "s"}" else ""
            val detail = errorLines.firstOrNull()?.take(140)?.let { " — $it" }.orEmpty()
            "Not verified (checks failed$attemptNote): $failedNames$detail"
        }
        VerificationStatus.NOT_VERIFIED -> {
            val why = reason.ifBlank { "cannot verify on device" }
            "Not verified ($why)."
        }
    }

    companion object {
        const val MAX_ERROR_LINES = 20
    }
}

data class VerificationBadgeInfo(
    val status: VerificationStatus,
    val label: String
)

/**
 * Multi-runtime verification engine backing:
 * 1. The `run_checks(scope: changed|all)` agent tool.
 * 2. Fast post-edit checks appended to `write_file`, `patch_file`, and `multi_edit`.
 * 3. Code-enforced completion gate verification before finishing a task.
 *
 * Strictly honest: never fakes a pass for languages without an on-device compiler
 * (e.g., Kotlin, Java, Rust, Swift, Go, C/C++).
 */
class VerificationRunner(
    private val fileSystem: WorkspaceFileSystem,
    private val terminalEngine: TerminalEngine,
    private val previewConsoleStore: PreviewConsoleStore? = null,
    private val jsSyntaxChecker: (suspend (fileName: String, source: String) -> NodeJsRuntimeEngine.JsSyntaxCheckResult)? = null
) {

    /**
     * Fast, compile-only post-edit check run immediately after `write_file`, `patch_file`, or `multi_edit`.
     * Never executes user code. Returns up to 20 error lines (empty list = clean).
     */
    suspend fun runFastPostEditChecks(
        project: ProjectEntity,
        relativePath: String,
        content: String,
        workspaceFilePaths: Set<String>
    ): List<String> = withContext(Dispatchers.IO) {
        val errors = mutableListOf<String>()

        // 1. Static verifier (<20ms): JSON, XML, HTML links/duplicate IDs, JS/TS/JSX/CSS delimiters
        errors.addAll(WorkspaceStaticVerifier.verify(relativePath, content, workspaceFilePaths))

        val ext = relativePath.substringAfterLast('.', "").lowercase()

        // 2. Compile-only QuickJS syntax parse for plain JS/MJS/CJS (no execution)
        if (ext in PLAIN_JS_EXTENSIONS && content.isNotBlank()) {
            val jsRes = checkJsSyntax(relativePath, content)
            if (jsRes is NodeJsRuntimeEngine.JsSyntaxCheckResult.SyntaxError) {
                errors.add("JS syntax error in $relativePath: ${jsRes.message}")
            }
        }

        // 3. Compile-only Python syntax check via `python3 -m py_compile` (no execution of module body)
        if (ext == "py" && content.isNotBlank()) {
            val workDir = fileSystem.ensurePosixWorkingDirWithReport(project).getOrNull()?.directory
            if (workDir != null) {
                val targetFile = File(workDir, relativePath)
                if (targetFile.isFile) {
                    val pyRes = terminalEngine.runCommandCapture(
                        command = "python3 -m py_compile ${shellQuote(relativePath)}",
                        workingDir = workDir,
                        timeoutMs = 12_000L,
                        projectId = project.id
                    )
                    if (pyRes.exitCode != 0 && !isRuntimeUnavailableOutput(pyRes.output)) {
                        val lines = extractNonEmptyLines(pyRes.output, limit = 10)
                        if (lines.isNotEmpty()) {
                            errors.addAll(lines.map { "py_compile ($relativePath): $it" })
                        } else {
                            errors.add("py_compile failed for $relativePath (exit ${pyRes.exitCode}).")
                        }
                    }
                }
            }
        }

        errors.distinct().take(VerificationReport.MAX_ERROR_LINES)
    }

    /**
     * Full project-aware verification suite for `run_checks(scope: changed|all)` and completion gate.
     */
    suspend fun runChecks(
        project: ProjectEntity,
        scope: String = "changed",
        changedFiles: Collection<String> = emptyList(),
        includeHidden: Boolean = false,
        allowCodeExecution: Boolean = true
    ): VerificationReport = withContext(Dispatchers.IO) {
        val normalizedScope = if (scope.equals("all", ignoreCase = true)) "all" else "changed"
        val allNodes = fileSystem.listTree(project, includeHidden = includeHidden, maxEntries = 500)
            .getOrDefault(emptyList())
        val allFiles = allNodes
            .filter { !it.isDirectory }
            .map { it.relativePath.trimStart('/').replace('\\', '/') }
            .filterNot { isExcludedPath(it) }
        val allFileSet = allFiles.toSet()

        val normalizedChanged = changedFiles
            .map { it.trimStart('/').replace('\\', '/') }
            .filter { it.isNotBlank() && it in allFileSet }
            .distinct()

        val targetFiles = if (normalizedScope == "changed" && normalizedChanged.isNotEmpty()) {
            normalizedChanged
        } else {
            allFiles
        }

        if (targetFiles.isEmpty()) {
            return@withContext VerificationReport(
                scope = normalizedScope,
                overallStatus = VerificationStatus.NOT_VERIFIED,
                checks = emptyList(),
                passedCount = 0,
                failedCount = 0,
                notVerifiedCount = 1,
                errorLines = emptyList(),
                reason = "no project files to check"
            )
        }

        val checks = mutableListOf<VerificationCheckEntry>()
        val allErrorLines = mutableListOf<String>()

        fun addCheck(entry: VerificationCheckEntry) {
            checks.add(entry)
            if (entry.status == VerificationStatus.FAILED && allErrorLines.size < VerificationReport.MAX_ERROR_LINES) {
                for (line in entry.errorLines) {
                    if (allErrorLines.size >= VerificationReport.MAX_ERROR_LINES) break
                    allErrorLines.add("[${entry.name}] $line")
                }
            }
        }

        val targetExts = targetFiles.map { it.substringAfterLast('.', "").lowercase() }.toSet()
        val allExts = allFiles.map { it.substringAfterLast('.', "").lowercase() }.toSet()

        val hasWebOrConfigTargets = targetExts.any { it in STATIC_VERIFIABLE_EXTENSIONS }
        val plainJsTargets = targetFiles.filter { it.substringAfterLast('.', "").lowercase() in PLAIN_JS_EXTENSIONS }
        val htmlTargetsOrProject = targetExts.any { it in HTML_EXTENSIONS } || allExts.any { it in HTML_EXTENSIONS }
        val pythonTargets = targetFiles.filter { it.substringAfterLast('.', "").lowercase() == "py" }
        val hasPythonProject = pythonTargets.isNotEmpty() || (normalizedScope == "all" && allExts.contains("py"))
        val hasPackageJson = "package.json" in allFileSet
        val unverifiableTargets = targetFiles.filter { it.substringAfterLast('.', "").lowercase() in UNVERIFIABLE_ON_DEVICE_EXTENSIONS }

        // 1. Static verifier (HTML, CSS, JS, JSX, TS, TSX, JSON, XML, SVG)
        val staticTargetFiles = targetFiles.filter { it.substringAfterLast('.', "").lowercase() in STATIC_VERIFIABLE_EXTENSIONS }
        if (hasWebOrConfigTargets && staticTargetFiles.isNotEmpty()) {
            val staticErrors = mutableListOf<String>()
            for (rel in staticTargetFiles.take(120)) {
                val content = fileSystem.readFile(project, rel).getOrNull() ?: continue
                staticErrors.addAll(WorkspaceStaticVerifier.verify(rel, content, allFileSet))
                if (staticErrors.size >= VerificationReport.MAX_ERROR_LINES) break
            }
            if (staticErrors.isEmpty()) {
                addCheck(
                    VerificationCheckEntry(
                        name = "static_verifier",
                        status = VerificationStatus.PASSED,
                        summary = "${staticTargetFiles.size} file(s) passed static checks"
                    )
                )
            } else {
                addCheck(
                    VerificationCheckEntry(
                        name = "static_verifier",
                        status = VerificationStatus.FAILED,
                        summary = "${staticErrors.size} issue(s) across ${staticTargetFiles.size} file(s)",
                        errorLines = staticErrors.take(VerificationReport.MAX_ERROR_LINES)
                    )
                )
            }
        }

        // 2. QuickJS compile-only JS syntax check (NO execution)
        val jsFilesToParse = LinkedHashSet<String>().apply {
            addAll(plainJsTargets)
            if (hasPackageJson && isEmpty()) {
                addAll(discoverNodeEntryFiles(project, allFileSet))
            }
        }
        if (jsFilesToParse.isNotEmpty()) {
            val jsErrors = mutableListOf<String>()
            var jsUnavailableReason: String? = null
            var checkedCount = 0
            for (rel in jsFilesToParse.take(80)) {
                val content = fileSystem.readFile(project, rel).getOrNull() ?: continue
                when (val res = checkJsSyntax(rel, content)) {
                    is NodeJsRuntimeEngine.JsSyntaxCheckResult.Valid -> checkedCount++
                    is NodeJsRuntimeEngine.JsSyntaxCheckResult.SyntaxError -> {
                        checkedCount++
                        jsErrors.add("$rel: ${res.message}")
                    }
                    is NodeJsRuntimeEngine.JsSyntaxCheckResult.Unavailable -> {
                        jsUnavailableReason = res.reason
                        break
                    }
                }
                if (jsErrors.size >= VerificationReport.MAX_ERROR_LINES) break
            }
            when {
                jsUnavailableReason != null && checkedCount == 0 -> addCheck(
                    VerificationCheckEntry(
                        name = "js_syntax",
                        status = VerificationStatus.NOT_VERIFIED,
                        summary = "QuickJS parser unavailable ($jsUnavailableReason)"
                    )
                )
                jsErrors.isEmpty() -> addCheck(
                    VerificationCheckEntry(
                        name = "js_syntax",
                        status = VerificationStatus.PASSED,
                        summary = "$checkedCount JS file(s) parsed cleanly (compile-only)"
                    )
                )
                else -> addCheck(
                    VerificationCheckEntry(
                        name = "js_syntax",
                        status = VerificationStatus.FAILED,
                        summary = "${jsErrors.size} JS syntax error(s)",
                        errorLines = jsErrors.take(VerificationReport.MAX_ERROR_LINES)
                    )
                )
            }
        }

        // 3. Live Preview console error check (for HTML/web projects when preview has loaded)
        if (htmlTargetsOrProject && previewConsoleStore != null) {
            val logs = previewConsoleStore.getLogs(project.id)
            if (logs.isNotEmpty()) {
                val previewErrors = logs.filter { line ->
                    val lower = line.lowercase()
                    val isBenignNoise = lower.contains("favicon.ico") ||
                        lower.contains("apple-touch-icon") ||
                        lower.contains(".map")
                    !isBenignNoise && (
                        line.startsWith("[ERROR]", ignoreCase = true) ||
                            line.contains("Uncaught", ignoreCase = true) ||
                            line.contains("TypeError", ignoreCase = true) ||
                            line.contains("ReferenceError", ignoreCase = true) ||
                            line.contains("SyntaxError", ignoreCase = true)
                        )
                }
                if (previewErrors.isEmpty()) {
                    addCheck(
                        VerificationCheckEntry(
                            name = "preview_errors",
                            status = VerificationStatus.PASSED,
                            summary = "No runtime errors in Live Preview (${logs.size} log entries)"
                        )
                    )
                } else {
                    addCheck(
                        VerificationCheckEntry(
                            name = "preview_errors",
                            status = VerificationStatus.FAILED,
                            summary = "${previewErrors.size} Live Preview runtime error(s)",
                            errorLines = previewErrors.take(VerificationReport.MAX_ERROR_LINES)
                        )
                    )
                }
            }
        }

        // Resolve POSIX working directory only if needed for Python/Node runtime checks
        val needsWorkDir = hasPythonProject || hasPackageJson
        val workDir: File? = if (needsWorkDir) {
            fileSystem.ensurePosixWorkingDirWithReport(project).getOrNull()?.directory
        } else {
            null
        }

        // 4. Python checks: py_compile + unittest/pytest when test files exist
        if (hasPythonProject && workDir != null) {
            val pyFilesToCompile = (if (pythonTargets.isNotEmpty()) pythonTargets else allFiles.filter { it.endsWith(".py", ignoreCase = true) })
                .take(40)
            if (pyFilesToCompile.isNotEmpty()) {
                val quotedFiles = pyFilesToCompile.joinToString(" ") { shellQuote(it) }
                val compileRes = terminalEngine.runCommandCapture(
                    command = "python3 -m py_compile $quotedFiles",
                    workingDir = workDir,
                    timeoutMs = 20_000L,
                    projectId = project.id
                )
                when {
                    compileRes.exitCode == 0 -> addCheck(
                        VerificationCheckEntry(
                            name = "python_py_compile",
                            status = VerificationStatus.PASSED,
                            summary = "${pyFilesToCompile.size} Python file(s) compiled cleanly"
                        )
                    )
                    isRuntimeUnavailableOutput(compileRes.output) -> addCheck(
                        VerificationCheckEntry(
                            name = "python_py_compile",
                            status = VerificationStatus.NOT_VERIFIED,
                            summary = "Python runtime unavailable on this environment"
                        )
                    )
                    else -> addCheck(
                        VerificationCheckEntry(
                            name = "python_py_compile",
                            status = VerificationStatus.FAILED,
                            summary = "py_compile failed (exit ${compileRes.exitCode})",
                            errorLines = extractNonEmptyLines(compileRes.output, VerificationReport.MAX_ERROR_LINES)
                        )
                    )
                }
            }

            val pythonTestFiles = allFiles.filter { rel ->
                val name = rel.substringAfterLast('/')
                rel.endsWith(".py", ignoreCase = true) && (
                    name.startsWith("test_", ignoreCase = true) ||
                        name.endsWith("_test.py", ignoreCase = true) ||
                        rel.startsWith("tests/", ignoreCase = true)
                    )
            }
            if (pythonTestFiles.isNotEmpty() && allowCodeExecution) {
                val pytestInstalled = isPytestAvailable(workDir, project.id)
                val testCmd = if (pytestInstalled) {
                    "python3 -m pytest -q"
                } else {
                    "python3 -m unittest discover -s . -p \"test*.py\""
                }
                val checkName = if (pytestInstalled) "python_pytest" else "python_unittest"
                val testRes = terminalEngine.runCommandCapture(
                    command = testCmd,
                    workingDir = workDir,
                    timeoutMs = 25_000L,
                    projectId = project.id
                )
                when {
                    testRes.exitCode == 0 -> addCheck(
                        VerificationCheckEntry(
                            name = checkName,
                            status = VerificationStatus.PASSED,
                            summary = "Python tests passed (${pythonTestFiles.size} test file(s))"
                        )
                    )
                    isRuntimeUnavailableOutput(testRes.output) -> addCheck(
                        VerificationCheckEntry(
                            name = checkName,
                            status = VerificationStatus.NOT_VERIFIED,
                            summary = "Python runtime unavailable to run tests"
                        )
                    )
                    else -> addCheck(
                        VerificationCheckEntry(
                            name = checkName,
                            status = VerificationStatus.FAILED,
                            summary = "$checkName failed (exit ${testRes.exitCode})",
                            errorLines = extractNonEmptyLines(testRes.output, VerificationReport.MAX_ERROR_LINES)
                        )
                    )
                }
            }
        }

        // 5. Node checks: `npm test` if package.json defines a real test script (else compile-only entry check handled above)
        if (hasPackageJson && workDir != null) {
            val testScript = readPackageJsonTestScript(project)
            if (!testScript.isNullOrBlank() && allowCodeExecution) {
                val npmRes = terminalEngine.runCommandCapture(
                    command = "npm test",
                    workingDir = workDir,
                    timeoutMs = 30_000L,
                    projectId = project.id
                )
                when {
                    npmRes.exitCode == 0 -> addCheck(
                        VerificationCheckEntry(
                            name = "npm_test",
                            status = VerificationStatus.PASSED,
                            summary = "npm test passed"
                        )
                    )
                    isRuntimeUnavailableOutput(npmRes.output) -> addCheck(
                        VerificationCheckEntry(
                            name = "npm_test",
                            status = VerificationStatus.NOT_VERIFIED,
                            summary = "Node test runner unavailable (${npmRes.output.lines().firstOrNull()?.take(80).orEmpty()})"
                        )
                    )
                    else -> addCheck(
                        VerificationCheckEntry(
                            name = "npm_test",
                            status = VerificationStatus.FAILED,
                            summary = "npm test failed (exit ${npmRes.exitCode})",
                            errorLines = extractNonEmptyLines(npmRes.output, VerificationReport.MAX_ERROR_LINES)
                        )
                    )
                }
            }
        }

        // 6. Kotlin / Java / Swift / Rust / Go / C / C++ — honest "cannot verify on device"
        if (unverifiableTargets.isNotEmpty()) {
            val extSummary = unverifiableTargets
                .map { it.substringAfterLast('.', "").lowercase() }
                .distinct()
                .sorted()
                .joinToString(", ") { ".$it" }
            addCheck(
                VerificationCheckEntry(
                    name = "on_device_compiler",
                    status = VerificationStatus.NOT_VERIFIED,
                    summary = "cannot verify on device (no on-device compiler for $extSummary)"
                )
            )
        }

        // 7. Fallback when none of the target files matched any verifier (e.g. plain Markdown/txt/unknown)
        if (checks.isEmpty()) {
            val extSummary = targetExts.filter { it.isNotBlank() }.sorted().joinToString(", ") { ".$it" }
            val why = if (extSummary.isNotBlank()) {
                "cannot verify on device (no automated verifier for $extSummary)"
            } else {
                "cannot verify on device"
            }
            addCheck(
                VerificationCheckEntry(
                    name = "verifier",
                    status = VerificationStatus.NOT_VERIFIED,
                    summary = why
                )
            )
        }

        val passedCount = checks.count { it.status == VerificationStatus.PASSED }
        val failedCount = checks.count { it.status == VerificationStatus.FAILED }
        val notVerifiedCount = checks.count { it.status == VerificationStatus.NOT_VERIFIED }

        val overallStatus = when {
            failedCount > 0 -> VerificationStatus.FAILED
            unverifiableTargets.isNotEmpty() -> VerificationStatus.NOT_VERIFIED
            passedCount > 0 -> VerificationStatus.PASSED
            else -> VerificationStatus.NOT_VERIFIED
        }

        val reason = when (overallStatus) {
            VerificationStatus.PASSED -> "Passed $passedCount check${if (passedCount == 1) "" else "s"}"
            VerificationStatus.FAILED -> "$failedCount check${if (failedCount == 1) "" else "s"} failed"
            VerificationStatus.NOT_VERIFIED -> {
                checks.firstOrNull { it.status == VerificationStatus.NOT_VERIFIED }?.summary
                    ?: "cannot verify on device"
            }
        }

        VerificationReport(
            scope = normalizedScope,
            overallStatus = overallStatus,
            checks = checks,
            passedCount = passedCount,
            failedCount = failedCount,
            notVerifiedCount = notVerifiedCount,
            errorLines = allErrorLines.take(VerificationReport.MAX_ERROR_LINES),
            reason = reason
        )
    }

    private suspend fun checkJsSyntax(fileName: String, source: String): NodeJsRuntimeEngine.JsSyntaxCheckResult {
        val custom = jsSyntaxChecker
        if (custom != null) return custom(fileName, source)
        return terminalEngine.nodeEngine.checkJsSyntaxOnly(fileName, source)
    }

    private suspend fun isPytestAvailable(workDir: File, projectId: String): Boolean {
        val pyPkgs = File(workDir, ".pypackages")
        if (pyPkgs.isDirectory && File(pyPkgs, "pytest").exists()) return true
        val probe = terminalEngine.runCommandCapture(
            command = "python3 -c \"import pytest\"",
            workingDir = workDir,
            timeoutMs = 5_000L,
            projectId = projectId
        )
        return probe.exitCode == 0
    }

    private suspend fun readPackageJsonTestScript(project: ProjectEntity): String? {
        val raw = fileSystem.readFile(project, "package.json").getOrNull() ?: return null
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val scripts = obj.optJSONObject("scripts") ?: return null
        val testCmd = scripts.optString("test", "").trim()
        if (testCmd.isBlank()) return null
        // Ignore default `npm init` placeholder script
        if (testCmd.contains("no test specified", ignoreCase = true)) return null
        return testCmd
    }

    private suspend fun discoverNodeEntryFiles(project: ProjectEntity, allFileSet: Set<String>): List<String> {
        val candidates = LinkedHashSet<String>()
        val raw = fileSystem.readFile(project, "package.json").getOrNull()
        val mainField = raw?.let { runCatching { JSONObject(it).optString("main", "").trim() }.getOrNull() }
            ?.removePrefix("./")
            ?.trimStart('/')
        if (!mainField.isNullOrBlank() && mainField in allFileSet && mainField.substringAfterLast('.', "").lowercase() in PLAIN_JS_EXTENSIONS) {
            candidates.add(mainField)
        }
        listOf("index.js", "server.js", "app.js", "main.js", "src/index.js", "src/server.js", "src/app.js")
            .filter { it in allFileSet }
            .forEach { candidates.add(it) }
        return candidates.toList()
    }

    private fun extractNonEmptyLines(output: String, limit: Int): List<String> =
        output.replace("\r\n", "\n")
            .lines()
            .map { it.trimEnd() }
            .filter { it.isNotBlank() }
            .take(limit)

    private fun isRuntimeUnavailableOutput(output: String): Boolean {
        val lower = output.lowercase()
        return lower.contains("failed to initialize embedded") ||
            lower.contains("failed to start embedded") ||
            lower.contains("unsatisfiedlinkerror") ||
            lower.contains("chaquopy") && lower.contains("not started") ||
            lower.contains("cannot load library") ||
            lower.contains("not found") && (lower.contains("python3") || lower.contains("node"))
    }

    private fun isExcludedPath(relPath: String): Boolean {
        val segments = relPath.split('/')
        return segments.any { seg ->
            seg in EXCLUDED_SEGMENTS
        }
    }

    private fun shellQuote(arg: String): String = "'${arg.replace("'", "'\\''")}'"

    companion object {
        private val PLAIN_JS_EXTENSIONS = setOf("js", "mjs", "cjs")
        private val HTML_EXTENSIONS = setOf("html", "htm")
        private val STATIC_VERIFIABLE_EXTENSIONS = setOf(
            "html", "htm", "css", "scss", "js", "mjs", "cjs", "jsx", "ts", "tsx", "json", "xml", "svg", "xhtml"
        )
        private val UNVERIFIABLE_ON_DEVICE_EXTENSIONS = setOf(
            "kt", "kts", "java", "swift", "rs", "go", "c", "cc", "cpp", "cxx", "h", "hpp", "cs", "dart"
        )
        private val EXCLUDED_SEGMENTS = setOf(
            "node_modules", ".git", "build", "dist", ".gradle", "__pycache__", ".next", "target", ".pypackages", ".codepilot"
        )

        private val VERIFIED_LINE_REGEX = Regex("""(?im)^\s*(?:\*{1,2}|_{1,2})?Verified:(?:\*{1,2}|_{1,2})?\s*(.+)$""")
        private val NOT_VERIFIED_LINE_REGEX = Regex("""(?im)^\s*(?:\*{1,2}|_{1,2})?Not verified\s*\(([^)]+)\)\s*:?(?:\*{1,2}|_{1,2})?(.*)$""")
        private val INLINE_VERIFICATION_CLAIM_REGEX = Regex(
            """(?i)\s+(?:\*{1,2}|_{1,2})?(?:Verified:|Not verified\s*\([^)]+\)\s*:?)(?:\*{1,2}|_{1,2})?.*$"""
        )

        /**
         * Enforces in code that the final assistant message contains an honest
         * `Verified:` or `Not verified (reason):` line matching the actual [report].
         * Strips dishonest `Verified:` claims if checks failed or could not run.
         */
        fun enforceFinalVerificationLine(
            rawAssistantText: String,
            report: VerificationReport?,
            repairAttemptsUsed: Int = 0,
            autoVerifyDisabled: Boolean = false,
            anyFilesModified: Boolean = false
        ): String {
            val trimmed = rawAssistantText.trim()
            if (report == null && !anyFilesModified) {
                return trimmed
            }

            val canonicalLine = when {
                report != null -> report.toFinalStatusLine(repairAttemptsUsed)
                autoVerifyDisabled -> "Not verified (auto-verification disabled in Settings)."
                else -> "Not verified (no checks ran)."
            }

            // Remove any model-invented Verified / Not verified lines or inline claims so we always emit ground truth
            val cleaned = trimmed
                .lines()
                .mapNotNull { line ->
                    if (VERIFIED_LINE_REGEX.matches(line) || NOT_VERIFIED_LINE_REGEX.matches(line)) {
                        null
                    } else {
                        INLINE_VERIFICATION_CLAIM_REGEX.replace(line, "").trimEnd()
                    }
                }
                .joinToString("\n")
                .trimEnd()

            return if (cleaned.isBlank()) {
                canonicalLine
            } else {
                "$cleaned\n\n$canonicalLine"
            }
        }

        /**
         * Parses the enforced `Verified:` / `Not verified (reason):` line from an assistant message
         * to render the verification chip in the Chat UI.
         */
        fun parseVerificationBadge(messageContent: String): VerificationBadgeInfo? {
            if (messageContent.isBlank()) return null
            val verifiedMatch = VERIFIED_LINE_REGEX.findAll(messageContent).lastOrNull()
            val notVerifiedMatch = NOT_VERIFIED_LINE_REGEX.findAll(messageContent).lastOrNull()

            // Prefer whichever appears later in the message
            val useNotVerified = when {
                notVerifiedMatch != null && verifiedMatch != null ->
                    notVerifiedMatch.range.first > verifiedMatch.range.first
                notVerifiedMatch != null -> true
                else -> false
            }

            if (useNotVerified && notVerifiedMatch != null) {
                val reason = notVerifiedMatch.groupValues.getOrElse(1) { "" }.lowercase()
                return if (reason.contains("fail")) {
                    VerificationBadgeInfo(VerificationStatus.FAILED, "Failed")
                } else {
                    VerificationBadgeInfo(VerificationStatus.NOT_VERIFIED, "Not verified")
                }
            }

            if (verifiedMatch != null) {
                val detail = verifiedMatch.groupValues.getOrElse(1) { "" }
                val countMatch = Regex("""(\d+)\s+check""", RegexOption.IGNORE_CASE).find(detail)
                val count = countMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
                val label = if (count != null && count > 0) {
                    "Passed $count check${if (count == 1) "" else "s"}"
                } else {
                    "Passed checks"
                }
                return VerificationBadgeInfo(VerificationStatus.PASSED, label)
            }
            return null
        }
    }
}
