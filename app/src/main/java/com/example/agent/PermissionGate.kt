package com.example.agent

import com.example.data.prefs.ApprovalMode
import com.example.data.prefs.GranularPermissions
import com.example.data.prefs.PermissionRulesConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

enum class ToolCapability {
    FILE_READ,
    FILE_WRITE,
    FILE_DELETE,
    TERMINAL_COMMAND,
    PACKAGE_INSTALL,
    NETWORK,
    GIT,
    EXTERNAL_FOLDER,
    MCP_TOOL
}

enum class RiskLevel(val label: String) {
    LOW("Low Risk"),
    MEDIUM("Medium Risk"),
    HIGH("High Risk")
}

enum class ApprovalDecision {
    APPROVE_ONCE,
    APPROVE_FOR_SESSION,
    ALWAYS_ALLOW_COMMAND,
    ALWAYS_ALLOW_IN_PROJECT,
    ALLOW_ALL,
    DENY
}

data class PendingApprovalRequest(
    val id: String = UUID.randomUUID().toString(),
    val actionTitle: String,
    val capability: ToolCapability,
    val target: String,
    val commandOrDetail: String,
    val diffPreview: String? = null,
    val riskLevel: RiskLevel,
    val projectId: String = "",
    val projectRootPath: String? = null,
    val isInsideProject: Boolean = true,
    val domain: String? = null,
    val commandPattern: String? = null
)

data class PendingHooksTrustRequest(
    val id: String = UUID.randomUUID().toString(),
    val projectId: String,
    val projectName: String,
    val sha256: String,
    val rules: List<HookRule>
)

sealed class RuleEvaluation {
    data class Denied(val reason: String, val rule: String) : RuleEvaluation()
    data class Allowed(val rule: String) : RuleEvaluation()
    data object NoMatch : RuleEvaluation()
}

/**
 * Enforces sandbox levels (Plan / Ask / Auto Edit / Full Access), allow/deny command rules,
 * hard private-app-file protections, per-domain web approval in Ask mode, and persistent
 * DataStore approvals ("Always allow this command" / "Always allow in this project").
 */
class PermissionGate {

    private val sessionApprovals = ConcurrentHashMap.newKeySet<ToolCapability>()
    private val sessionApprovedDomains = ConcurrentHashMap.newKeySet<String>()
    private val sessionAllowedPatterns = ConcurrentHashMap.newKeySet<String>()
    private val sessionProjectApprovals = ConcurrentHashMap<String, MutableSet<String>>()
    private val sessionApprovedHooksHashes = ConcurrentHashMap<String, String>()
    private val sessionDeclinedHooksHashes = ConcurrentHashMap<String, String>()

    private val approvalMutex = Mutex()
    private val hooksTrustMutex = Mutex()

    @Volatile
    private var alwaysAllowOverride: Boolean = false
    private val activeDeferred = AtomicReference<CompletableDeferred<ApprovalDecision>?>(null)
    private val activeHooksTrustDeferred = AtomicReference<CompletableDeferred<Boolean>?>(null)

    private val _pendingRequest = MutableStateFlow<PendingApprovalRequest?>(null)
    val pendingRequest: StateFlow<PendingApprovalRequest?> = _pendingRequest.asStateFlow()

    private val _pendingHooksTrust = MutableStateFlow<PendingHooksTrustRequest?>(null)
    val pendingHooksTrust: StateFlow<PendingHooksTrustRequest?> = _pendingHooksTrust.asStateFlow()

    fun setAlwaysAllowOverride(enabled: Boolean) {
        alwaysAllowOverride = enabled
        if (enabled) {
            activeDeferred.get()?.complete(ApprovalDecision.ALLOW_ALL)
        }
    }

    fun clearSessionApprovals() {
        sessionApprovals.clear()
        sessionApprovedDomains.clear()
        sessionAllowedPatterns.clear()
        sessionProjectApprovals.clear()
        sessionApprovedHooksHashes.clear()
        sessionDeclinedHooksHashes.clear()
    }

    /**
     * Checks whether a project's current `.codepilot/hooks.json` SHA-256 has been trusted by the user.
     * Never auto-approves, even in Full Access mode. If unapproved or modified, suspends until the
     * user chooses "Trust these hooks" or "Don't run" in the trust dialog.
     */
    suspend fun ensureProjectHooksTrusted(
        projectId: String,
        projectName: String,
        sha256: String,
        rules: List<HookRule>,
        persistedApprovedHashes: Map<String, String>,
        onPersistApproval: (suspend (projectId: String, sha256: String) -> Unit)? = null
    ): Boolean {
        val cleanProj = projectId.trim()
        val cleanHash = sha256.trim().lowercase()
        if (cleanProj.isEmpty() || cleanHash.isEmpty() || rules.isEmpty()) return false

        if (persistedApprovedHashes[cleanProj]?.equals(cleanHash, ignoreCase = true) == true) {
            return true
        }
        if (sessionApprovedHooksHashes[cleanProj]?.equals(cleanHash, ignoreCase = true) == true) {
            return true
        }
        if (sessionDeclinedHooksHashes[cleanProj]?.equals(cleanHash, ignoreCase = true) == true) {
            return false
        }

        // Serialize interactive trust prompts so concurrent project runs never overwrite each other
        return hooksTrustMutex.withLock {
            if (persistedApprovedHashes[cleanProj]?.equals(cleanHash, ignoreCase = true) == true) {
                return@withLock true
            }
            if (sessionApprovedHooksHashes[cleanProj]?.equals(cleanHash, ignoreCase = true) == true) {
                return@withLock true
            }
            if (sessionDeclinedHooksHashes[cleanProj]?.equals(cleanHash, ignoreCase = true) == true) {
                return@withLock false
            }

            val deferred = CompletableDeferred<Boolean>()
            activeHooksTrustDeferred.set(deferred)
            _pendingHooksTrust.value = PendingHooksTrustRequest(
                projectId = cleanProj,
                projectName = projectName.ifBlank { cleanProj },
                sha256 = cleanHash,
                rules = rules
            )
            val trusted = try {
                deferred.await()
            } finally {
                _pendingHooksTrust.value = null
                activeHooksTrustDeferred.compareAndSet(deferred, null)
            }

            if (trusted) {
                sessionDeclinedHooksHashes.remove(cleanProj)
                sessionApprovedHooksHashes[cleanProj] = cleanHash
                onPersistApproval?.invoke(cleanProj, cleanHash)
            } else {
                sessionApprovedHooksHashes.remove(cleanProj)
                sessionDeclinedHooksHashes[cleanProj] = cleanHash
            }
            trusted
        }
    }

    fun submitHooksTrustDecision(trust: Boolean) {
        activeHooksTrustDeferred.get()?.complete(trust)
    }

    suspend fun checkAndApprove(
        mode: ApprovalMode,
        perms: GranularPermissions,
        request: PendingApprovalRequest,
        allowAllPermissions: Boolean = false,
        rules: PermissionRulesConfig = PermissionRulesConfig(),
        onPersistDecision: (suspend (ApprovalDecision, PendingApprovalRequest) -> Unit)? = null,
        onPromptVoice: () -> Unit = {}
    ): Result<Unit> {
        // 0. Always enforce non-negotiable app private file protection & explicit deny rules first
        val ruleEval = evaluateRules(request, rules)
        if (ruleEval is RuleEvaluation.Denied) {
            return Result.failure(SecurityException("Blocked by safety rule (${ruleEval.rule}): ${ruleEval.reason}"))
        }

        // 1. Check granular capability switch (unless global allowAll/Full Access is explicitly active)
        val isFullAccess = allowAllPermissions || alwaysAllowOverride || mode == ApprovalMode.FULL_ACCESS
        if (!isFullAccess) {
            val capabilityAllowed = when (request.capability) {
                ToolCapability.FILE_READ -> perms.allowFileRead
                ToolCapability.FILE_WRITE -> perms.allowFileWrite
                ToolCapability.FILE_DELETE -> perms.allowFileDelete
                ToolCapability.TERMINAL_COMMAND -> perms.allowTerminal
                ToolCapability.PACKAGE_INSTALL -> perms.allowPackageInstall
                ToolCapability.NETWORK -> perms.allowNetwork
                ToolCapability.GIT -> perms.allowGit
                ToolCapability.EXTERNAL_FOLDER -> perms.allowExternalFolders
                ToolCapability.MCP_TOOL -> perms.allowMcpTools
            }
            if (!capabilityAllowed) {
                return Result.failure(SecurityException("Capability '${request.capability.name}' is disabled in permissions."))
            }
        }

        // 2. Plan sandbox level strictly blocks all non-read actions (even if an allow rule exists)
        if (mode == ApprovalMode.PLAN && !isFullAccess && request.capability != ToolCapability.FILE_READ) {
            return Result.failure(
                SecurityException("Blocked in Plan mode (read-only sandbox). Switch to Ask, Auto Edit, or Full Access to execute '${request.actionTitle}'.")
            )
        }

        // 3. Full Access sandbox level (requires ConfirmDialog to enable in UI) — skips interactive prompts
        //    while still honoring hard deny rules checked in step 0.
        if (isFullAccess) {
            return Result.success(Unit)
        }

        // 4. Safe reads inside project are always auto-allowed
        if (request.capability == ToolCapability.FILE_READ && request.isInsideProject) {
            return Result.success(Unit)
        }

        // 5. Explicit allow rules (Settings > Rules, persisted "Always allow this command",
        //    persisted "Always allow in this project", or per-domain web approvals)
        if (ruleEval is RuleEvaluation.Allowed) {
            return Result.success(Unit)
        }
        val normalizedDomain = request.domain?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (normalizedDomain != null &&
            (normalizedDomain in sessionApprovedDomains || normalizedDomain in rules.allowedWebDomains)
        ) {
            return Result.success(Unit)
        }
        if (request.projectId.isNotBlank()) {
            val persistedProjCaps = rules.projectAllowedCapabilities[request.projectId].orEmpty()
            val sessionProjCaps = sessionProjectApprovals[request.projectId].orEmpty()
            val capKey = request.capability.name
            if ("*" in persistedProjCaps || capKey in persistedProjCaps || "*" in sessionProjCaps || capKey in sessionProjCaps) {
                if (request.isInsideProject || request.capability == ToolCapability.TERMINAL_COMMAND || request.capability == ToolCapability.GIT) {
                    return Result.success(Unit)
                }
            }
        }
        val cmdKey = normalizedCommandPattern(request)
        if (cmdKey != null && sessionAllowedPatterns.any { matchesRulePattern(it, cmdKey) }) {
            return Result.success(Unit)
        }

        // 6. Sandbox tier decision:
        //    - Ask: prompt for writes, commands, and once per domain for web_fetch
        //    - Auto Edit: auto-approve file writes strictly inside the project only; prompt for external writes, deletes, commands, Git, MCP, web_fetch
        val needsPrompt = when (mode) {
            ApprovalMode.PLAN -> true
            ApprovalMode.ASK -> {
                if (normalizedDomain != null) {
                    true // domain wasn't in approved sets above -> ask once per domain
                } else {
                    request.capability !in sessionApprovals
                }
            }
            ApprovalMode.AUTO_EDIT -> {
                if (request.capability == ToolCapability.FILE_WRITE &&
                    request.isInsideProject &&
                    request.riskLevel != RiskLevel.HIGH
                ) {
                    false
                } else if (normalizedDomain != null) {
                    true // ask once per domain
                } else {
                    request.capability !in sessionApprovals
                }
            }
            ApprovalMode.FULL_ACCESS -> false
        }

        if (!needsPrompt) return Result.success(Unit)

        // 7. Serialize interactive approval prompts so concurrent project runs queue cleanly in FIFO order
        val decision = approvalMutex.withLock {
            // Re-check if an earlier queued prompt already satisfied this request
            if (alwaysAllowOverride) return@withLock ApprovalDecision.ALLOW_ALL
            if (normalizedDomain != null && normalizedDomain in sessionApprovedDomains) {
                return@withLock ApprovalDecision.APPROVE_ONCE
            }
            if (request.projectId.isNotBlank()) {
                val sessionProjCaps = sessionProjectApprovals[request.projectId].orEmpty()
                if (("*" in sessionProjCaps || request.capability.name in sessionProjCaps) &&
                    (request.isInsideProject || request.capability == ToolCapability.TERMINAL_COMMAND || request.capability == ToolCapability.GIT)
                ) {
                    return@withLock ApprovalDecision.APPROVE_ONCE
                }
            }
            if (cmdKey != null && sessionAllowedPatterns.any { matchesRulePattern(it, cmdKey) }) {
                return@withLock ApprovalDecision.APPROVE_ONCE
            }
            if (normalizedDomain == null && request.capability in sessionApprovals) {
                return@withLock ApprovalDecision.APPROVE_ONCE
            }

            val deferred = CompletableDeferred<ApprovalDecision>()
            activeDeferred.set(deferred)
            _pendingRequest.value = request
            onPromptVoice()

            val chosen = try {
                deferred.await()
            } finally {
                _pendingRequest.value = null
                activeDeferred.compareAndSet(deferred, null)
            }

            when (chosen) {
                ApprovalDecision.APPROVE_ONCE -> {
                    if (normalizedDomain != null) {
                        sessionApprovedDomains.add(normalizedDomain)
                    }
                }
                ApprovalDecision.APPROVE_FOR_SESSION -> {
                    if (normalizedDomain != null) {
                        sessionApprovedDomains.add(normalizedDomain)
                    } else {
                        sessionApprovals.add(request.capability)
                    }
                }
                ApprovalDecision.ALWAYS_ALLOW_COMMAND -> {
                    if (normalizedDomain != null) {
                        sessionApprovedDomains.add(normalizedDomain)
                    } else if (cmdKey != null) {
                        sessionAllowedPatterns.add(cmdKey)
                    }
                    onPersistDecision?.invoke(chosen, request)
                }
                ApprovalDecision.ALWAYS_ALLOW_IN_PROJECT -> {
                    if (request.projectId.isNotBlank()) {
                        sessionProjectApprovals
                            .computeIfAbsent(request.projectId) { ConcurrentHashMap.newKeySet() }
                            .add(request.capability.name)
                    }
                    if (normalizedDomain != null) {
                        sessionApprovedDomains.add(normalizedDomain)
                    }
                    onPersistDecision?.invoke(chosen, request)
                }
                ApprovalDecision.ALLOW_ALL -> {
                    alwaysAllowOverride = true
                    onPersistDecision?.invoke(chosen, request)
                }
                ApprovalDecision.DENY -> Unit
            }
            chosen
        }

        return if (decision == ApprovalDecision.DENY) {
            Result.failure(SecurityException("User denied '${request.actionTitle}' on ${request.target}."))
        } else {
            Result.success(Unit)
        }
    }

    fun submitDecision(decision: ApprovalDecision) {
        if (decision == ApprovalDecision.ALLOW_ALL) {
            alwaysAllowOverride = true
        }
        activeDeferred.get()?.complete(decision)
    }

    /**
     * Dismisses an active permission or hooks-trust dialog only if it belongs to [projectId].
     * Prevents stuck dialogs when cancelling one project while another project continues running.
     */
    fun denyPendingForProject(projectId: String) {
        if (projectId.isBlank()) return
        if (_pendingRequest.value?.projectId == projectId) {
            activeDeferred.get()?.complete(ApprovalDecision.DENY)
        }
        if (_pendingHooksTrust.value?.projectId == projectId) {
            activeHooksTrustDeferred.get()?.complete(false)
        }
    }

    fun classifyShellCommand(command: String): Pair<ToolCapability, RiskLevel> {
        val lower = command.lowercase()
        val isPackageInstall = listOf("npm install", "npm i ", "yarn add", "pnpm add", "pip install", "pkg install", "apt install")
            .any { lower.contains(it) }
        val isDestructive = listOf("rm -rf", "rm -fr", "rm -r", "rm --recursive", "mkfs", "dd if=", "chmod -R 777", "git reset --hard", "git push --force", "drop table")
            .any { lower.contains(it) }
        val isReadOnly = listOf("ls", "pwd", "cat ", "echo ", "head ", "tail ", "wc ", "find ", "which ", "uname")
            .any { lower.trim().startsWith(it) } && !lower.contains(">") && !lower.contains(";") && !lower.contains("&&")

        val cap = if (isPackageInstall) ToolCapability.PACKAGE_INSTALL else ToolCapability.TERMINAL_COMMAND
        val risk = when {
            isDestructive -> RiskLevel.HIGH
            isPackageInstall -> RiskLevel.HIGH
            isReadOnly -> RiskLevel.LOW
            else -> RiskLevel.MEDIUM
        }
        return cap to risk
    }

    companion object {
        // Always-blocked app-internal store names and Android private app data roots (outside project)
        private val ALWAYS_BLOCKED_PRIVATE_MARKERS = listOf(
            "codepilot_secrets",
            "codepilot_local.db",
            "codepilot_db",
            "codepilot_database",
            "codepilot_settings",
            "preferences_pb",
            "androidkeystore",
            "/data/data/",
            "/data/user/",
            "/data/user_de/"
        )

        // Generic folder/store names that are only private when referenced outside the active project
        private val CONTEXTUAL_PRIVATE_MARKERS = listOf(
            "shared_prefs",
            "databases",
            "datastore",
            "secretstore",
            "secret_store"
        )

        fun normalizedCommandPattern(request: PendingApprovalRequest): String? {
            request.commandPattern?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
            request.domain?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { return "web_fetch:$it" }
            return when (request.capability) {
                ToolCapability.TERMINAL_COMMAND, ToolCapability.PACKAGE_INSTALL -> {
                    request.commandOrDetail.trim().replace(Regex("\\s+"), " ").take(160).takeIf { it.isNotEmpty() }
                }
                else -> "${request.actionTitle}:${request.target}".take(160)
            }
        }

        fun evaluateRules(
            request: PendingApprovalRequest,
            rules: PermissionRulesConfig
        ): RuleEvaluation {
            val targetText = request.target.trim()
            val detailText = request.commandOrDetail.trim()

            // 1. Non-negotiable protection of the app's private files (SecretStore, databases, DataStore)
            if (isAccessingAppPrivateFiles(request)) {
                return RuleEvaluation.Denied(
                    reason = "Reading or modifying the app's private files (SecretStore, databases, preferences) is prohibited.",
                    rule = "read_app_private_files"
                )
            }

            // 2. Built-in default deny rules (editable via denyCommandPatterns)
            val denyPatterns = rules.denyCommandPatterns

            if (denyPatterns.any { it.equals("write_outside_project", ignoreCase = true) }) {
                if ((request.capability == ToolCapability.FILE_WRITE || request.capability == ToolCapability.FILE_DELETE) &&
                    !request.isInsideProject
                ) {
                    return RuleEvaluation.Denied(
                        reason = "Writing or deleting outside the active project directory is blocked by default deny rules.",
                        rule = "write_outside_project"
                    )
                }
                if (request.capability == ToolCapability.TERMINAL_COMMAND &&
                    shellWritesOutsideProject(detailText, request.projectRootPath)
                ) {
                    return RuleEvaluation.Denied(
                        reason = "Shell command attempts to write outside the active project directory.",
                        rule = "write_outside_project"
                    )
                }
            }

            if (request.capability == ToolCapability.TERMINAL_COMMAND &&
                isDangerousRmOutsideProject(detailText, request.projectRootPath)
            ) {
                val hasRmDeny = denyPatterns.any { it.lowercase().startsWith("rm ") || it.equals("rm_outside_project", ignoreCase = true) }
                if (hasRmDeny) {
                    return RuleEvaluation.Denied(
                        reason = "Destructive recursive delete targeting root, home, or outside the project directory is blocked.",
                        rule = "rm -rf outside project"
                    )
                }
            }

            // 3. Explicit user/default deny pattern matching (always takes precedence over allow rules)
            for (pattern in denyPatterns) {
                val cleanPat = pattern.trim()
                if (cleanPat.isEmpty() ||
                    cleanPat.equals("write_outside_project", ignoreCase = true) ||
                    cleanPat.equals("read_app_private_files", ignoreCase = true)
                ) continue
                if (matchesRulePattern(cleanPat, detailText) || matchesRulePattern(cleanPat, targetText)) {
                    return RuleEvaluation.Denied(
                        reason = "Matched deny rule '$cleanPat'.",
                        rule = cleanPat
                    )
                }
            }

            // 4. Explicit allow patterns (Settings > Rules or "Always allow this command")
            val cmdKey = normalizedCommandPattern(request)
            for (allowPat in rules.allowCommandPatterns) {
                val cleanAllow = allowPat.trim()
                if (cleanAllow.isEmpty()) continue
                if (matchesRulePattern(cleanAllow, detailText) ||
                    (cmdKey != null && matchesRulePattern(cleanAllow, cmdKey))
                ) {
                    return RuleEvaluation.Allowed(cleanAllow)
                }
            }

            return RuleEvaluation.NoMatch
        }

        private fun stripProjectRoot(textLower: String, normalizedRoot: String): String {
            return if (normalizedRoot.isNotEmpty()) {
                textLower.replace('\\', '/').replace(normalizedRoot, "<project>")
            } else {
                textLower.replace('\\', '/')
            }
        }

        private fun tokenEscapesProject(token: String): Boolean {
            return token.startsWith("/") ||
                token.startsWith("~/") ||
                token == "~" ||
                token.startsWith("\$home") ||
                token.startsWith("\${home}") ||
                token.startsWith("..") ||
                token.contains("/../")
        }

        fun isAccessingAppPrivateFiles(request: PendingApprovalRequest): Boolean {
            val normalizedRoot = request.projectRootPath?.replace('\\', '/')?.trimEnd('/')?.lowercase().orEmpty()
            val cleanTarget = stripProjectRoot(request.target.trim().lowercase(), normalizedRoot)
            val cleanDetail = stripProjectRoot(request.commandOrDetail.trim().lowercase(), normalizedRoot)
            val combined = "$cleanTarget $cleanDetail"

            if (ALWAYS_BLOCKED_PRIVATE_MARKERS.any { combined.contains(it) }) {
                return true
            }

            if (!request.isInsideProject) {
                return CONTEXTUAL_PRIVATE_MARKERS.any { combined.contains(it) }
            }

            if (request.capability == ToolCapability.TERMINAL_COMMAND) {
                val tokens = cleanDetail.split(Regex("""[\s"'=;|&()<>]+""")).filter { it.isNotEmpty() }
                return tokens.any { tok ->
                    val mentionsPrivateDir = CONTEXTUAL_PRIVATE_MARKERS.any { marker -> tok.contains(marker) }
                    if (!mentionsPrivateDir) return@any false
                    tokenEscapesProject(tok) ||
                        tok.contains("shared_prefs/") ||
                        tok.contains("secretstore.xml") ||
                        tok.contains("secret_store.xml")
                }
            }

            // Inside-project file operations: only block if target path escapes project or targets private app XML
            if (tokenEscapesProject(cleanTarget) && CONTEXTUAL_PRIVATE_MARKERS.any { cleanTarget.contains(it) }) {
                return true
            }
            return false
        }

        fun isAccessingAppPrivateFiles(textLower: String, projectRootPath: String?): Boolean {
            val normalizedRoot = projectRootPath?.replace('\\', '/')?.trimEnd('/')?.lowercase().orEmpty()
            val cleaned = stripProjectRoot(textLower.lowercase(), normalizedRoot)
            if (ALWAYS_BLOCKED_PRIVATE_MARKERS.any { cleaned.contains(it) }) return true
            val tokens = cleaned.split(Regex("""[\s"'=;|&()<>]+""")).filter { it.isNotEmpty() }
            return tokens.any { tok ->
                CONTEXTUAL_PRIVATE_MARKERS.any { tok.contains(it) } && tokenEscapesProject(tok)
            }
        }

        fun isDangerousRmOutsideProject(command: String, projectRootPath: String?): Boolean {
            val normalizedRoot = projectRootPath?.replace('\\', '/')?.trimEnd('/')
            val segments = command.split(Regex("""(?:\r?\n|&&|\|\||[;|])"""))
            for (rawSegment in segments) {
                val tokens = rawSegment.trim()
                    .split(Regex("\\s+"))
                    .map { it.trim().trim('"', '\'') }
                    .filter { it.isNotEmpty() }
                if (tokens.isEmpty()) continue

                // Skip leading env assignments or `sudo`/`env` prefixes to locate the executable
                var idx = 0
                while (idx < tokens.size && (tokens[idx].contains('=') || tokens[idx] == "env" || tokens[idx] == "sudo")) {
                    idx++
                }
                if (idx >= tokens.size) continue
                val exe = tokens[idx].substringAfterLast('/').lowercase()
                if (exe != "rm") continue

                var hasRecursive = false
                var afterDoubleDash = false
                val targets = mutableListOf<String>()
                for (i in (idx + 1) until tokens.size) {
                    val tok = tokens[i]
                    if (!afterDoubleDash && tok == "--") {
                        afterDoubleDash = true
                        continue
                    }
                    if (!afterDoubleDash && tok.startsWith("-")) {
                        if (tok.equals("--recursive", ignoreCase = true) ||
                            (!tok.startsWith("--") && (tok.contains('r') || tok.contains('R')))
                        ) {
                            hasRecursive = true
                        }
                    } else {
                        targets.add(tok)
                    }
                }
                if (!hasRecursive || targets.isEmpty()) continue

                val escapes = targets.any { target ->
                    when {
                        target == "/" || target == "/*" || target == "~" || target.startsWith("~/") -> true
                        target.startsWith("\$HOME") || target.startsWith("\${HOME}") -> true
                        target == ".." || target.startsWith("../") || target.contains("/../") -> true
                        target.startsWith("/") -> {
                            normalizedRoot.isNullOrBlank() ||
                                (target != normalizedRoot && !target.startsWith("$normalizedRoot/"))
                        }
                        else -> false
                    }
                }
                if (escapes) return true
            }
            return false
        }

        fun shellWritesOutsideProject(command: String, projectRootPath: String?): Boolean {
            val normalizedRoot = projectRootPath?.replace('\\', '/')?.trimEnd('/')
            // Detect output redirection (`>`, `>>`, `tee`) targeting absolute paths, ~, $HOME, or `..`
            val redirectRegex = Regex("""(?:>>?|\btee\s+(?:-a\s+)?)\s*["']?([^\s"'|;&]+)""")
            for (m in redirectRegex.findAll(command)) {
                val dest = m.groupValues[1].trim()
                if (dest == "/dev/null") continue
                val escapes = dest.startsWith("~/") ||
                    dest == "~" ||
                    dest.startsWith("\$HOME") ||
                    dest.startsWith("../") ||
                    dest.contains("/../") ||
                    (dest.startsWith("/") && (normalizedRoot.isNullOrBlank() || !dest.startsWith("$normalizedRoot/")))
                if (escapes) return true
            }
            return false
        }

        fun matchesRulePattern(pattern: String, candidate: String): Boolean {
            val pat = pattern.trim()
            val text = candidate.trim()
            if (pat.isEmpty() || text.isEmpty()) return false
            if (pat == "*") return true
            return if (pat.contains('*') || pat.contains('?')) {
                val regexStr = buildString {
                    append("^")
                    pat.forEach { ch ->
                        when (ch) {
                            '*' -> append(".*")
                            '?' -> append(".")
                            else -> append(Regex.escape(ch.toString()))
                        }
                    }
                    append("$")
                }
                Regex(regexStr, setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).matches(text)
            } else {
                text.equals(pat, ignoreCase = true) ||
                    text.startsWith("$pat ", ignoreCase = true) ||
                    text.contains(pat, ignoreCase = true)
            }
        }
    }
}
