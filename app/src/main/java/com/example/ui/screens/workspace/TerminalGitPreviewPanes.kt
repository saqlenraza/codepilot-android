package com.example.ui.screens.workspace

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONObject
import com.example.runtime.GitCommitItem
import com.example.runtime.GitStatusSummary
import com.example.runtime.ManagedProcess
import com.example.runtime.PreviewServerState
import com.example.runtime.ProcessStatus
import com.example.runtime.RuntimeVerificationEntry
import com.example.runtime.TerminalLine
import com.example.ui.components.Chip
import com.example.ui.components.ChipVariant
import com.example.ui.components.ConfirmDialog
import com.example.ui.components.DestructiveButton
import com.example.ui.components.EmptyState
import com.example.ui.components.IconAction
import com.example.ui.components.Panel
import com.example.ui.components.PrimaryButton
import com.example.ui.components.SecondaryButton
import com.example.ui.components.SectionHeader
import com.example.ui.components.Toggle
import com.example.ui.components.formatRelativeTime
import com.example.ui.icons.AppIcons
import com.example.ui.theme.CodeTextStyle
import com.example.ui.theme.FlightDeckRadii
import com.example.ui.theme.FlightDeckTheme
import com.example.ui.theme.MonoMetaTextStyle

private val PaneControlShape = RoundedCornerShape(FlightDeckRadii.Control)
private val PaneSheetShape = RoundedCornerShape(FlightDeckRadii.Sheet)

internal fun formatShellDisplayPath(
    rawPath: String,
    projectRootPath: String? = null,
    projectName: String? = null
): String {
    val norm = rawPath.replace('\\', '/').trim().let {
        if (it.length > 1) it.trimEnd('/') else it
    }
    val rootNorm = projectRootPath?.replace('\\', '/')?.trim()?.let {
        if (it.length > 1) it.trimEnd('/') else it
    }?.takeIf { it.isNotBlank() }

    val safeName = projectName?.trim()?.takeIf { it.isNotBlank() }
        ?: rootNorm?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        ?: "project"

    if (norm.isBlank()) return "~/$safeName"
    if (norm.startsWith("~/")) return norm

    if (rootNorm != null) {
        if (norm == rootNorm) return "~/$safeName"
        if (norm.startsWith("$rootNorm/")) {
            val rel = norm.removePrefix("$rootNorm/").trimStart('/')
            return if (rel.isEmpty()) "~/$safeName" else "~/$safeName/$rel"
        }
    }

    val projectsMarker = "/files/projects/"
    val projectsIdx = norm.indexOf(projectsMarker)
    if (projectsIdx >= 0) {
        val after = norm.substring(projectsIdx + projectsMarker.length).trimStart('/')
        return if (after.isEmpty()) "~/$safeName" else "~/$after"
    }

    val stagingMarker = "/files/saf_staging/"
    val stagingIdx = norm.indexOf(stagingMarker)
    if (stagingIdx >= 0) {
        val after = norm.substring(stagingIdx + stagingMarker.length).trimStart('/')
        val slashIdx = after.indexOf('/')
        return if (slashIdx >= 0) {
            val sub = after.substring(slashIdx + 1).trimStart('/')
            if (sub.isEmpty()) "~/$safeName" else "~/$safeName/$sub"
        } else {
            "~/$safeName"
        }
    }

    if (norm.startsWith("/data/data/") || norm.startsWith("/data/user/")) {
        val filesMarker = "/files/"
        val filesIdx = norm.indexOf(filesMarker)
        if (filesIdx >= 0) {
            val after = norm.substring(filesIdx + filesMarker.length).trimStart('/')
            if (after.isNotBlank()) return "~/$after"
        }
        return "~/$safeName"
    }

    return norm
}

@Composable
fun TerminalPane(
    lines: List<TerminalLine>,
    workingDir: String,
    projectRootPath: String? = null,
    projectName: String? = null,
    isRunning: Boolean,
    backgroundProcesses: List<ManagedProcess> = emptyList(),
    envVars: Map<String, String> = emptyMap(),
    verificationResults: List<RuntimeVerificationEntry> = emptyList(),
    isVerifyingRuntimes: Boolean = false,
    onRunCommand: (String, Boolean) -> Unit,
    onStopCommand: () -> Unit,
    onStopBackgroundProcess: (Int) -> Unit = {},
    onDismissBackgroundProcess: (Int) -> Unit = {},
    onOpenDevServerInPreview: (String) -> Unit = {},
    onSetEnvVar: (String, String) -> Unit = { _, _ -> },
    onRemoveEnvVar: (String) -> Unit = {},
    onRunRuntimeVerification: () -> Unit = {},
    onFixTerminalErrorWithAi: (String) -> Unit = {},
    onClear: () -> Unit
) {
    val colors = FlightDeckTheme.colors
    var cmdInput by remember { mutableStateOf("") }
    var showRuntimeDialog by remember { mutableStateOf(false) }
    var showEnvDialog by remember { mutableStateOf(false) }
    var inspectingProcessId by remember { mutableStateOf<Int?>(null) }
    val displayWorkingDir = remember(workingDir, projectRootPath, projectName) {
        formatShellDisplayPath(workingDir, projectRootPath, projectName)
    }
    val hasRecentTerminalError = remember(lines) {
        detectTerminalError(lines)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.canvas)
    ) {
        // CWD + Fix-with-AI + Runtime Verification + Env Vars + Clear Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.panel)
                .padding(start = 12.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = displayWorkingDir,
                style = MonoMetaTextStyle,
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .testTag("terminal_cwd_text")
            )
            if (!isRunning && hasRecentTerminalError) {
                Chip(
                    label = "Fix with AI",
                    icon = AppIcons.AutoAwesome,
                    variant = ChipVariant.Error,
                    onClick = {
                        val snippet = lines.takeLast(25).joinToString("\n") { it.text }
                        onFixTerminalErrorWithAi(snippet)
                    },
                    modifier = Modifier
                        .padding(end = 4.dp)
                        .testTag("terminal_fix_ai_btn")
                )
            }
            IconAction(
                icon = AppIcons.Memory,
                tooltip = "Runtime environment",
                onClick = { showRuntimeDialog = true },
                modifier = Modifier.testTag("terminal_runtime_check_btn")
            )
            IconAction(
                icon = AppIcons.Tune,
                tooltip = "Environment variables",
                selected = envVars.isNotEmpty(),
                onClick = { showEnvDialog = true },
                modifier = Modifier.testTag("terminal_env_vars_btn")
            )
            IconAction(
                icon = AppIcons.DeleteSweep,
                tooltip = "Clear shell",
                onClick = onClear
            )
        }
        HorizontalDivider(color = colors.hairline, thickness = 1.dp)

        // Persistent Background Processes Strip
        if (backgroundProcesses.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.panel)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                backgroundProcesses.forEach { proc ->
                    val running = proc.status == ProcessStatus.RUNNING
                    Surface(
                        shape = PaneControlShape,
                        color = colors.panelAlt,
                        border = BorderStroke(
                            1.dp,
                            if (running) colors.success.copy(alpha = 0.55f) else colors.hairline
                        ),
                        tonalElevation = 0.dp,
                        shadowElevation = 0.dp
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 8.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Chip(
                                label = "#${proc.id} ${proc.runtimeKind}",
                                variant = if (running) ChipVariant.Success else ChipVariant.Caution,
                                showDot = running,
                                onClick = { inspectingProcessId = proc.id }
                            )
                            Text(
                                text = proc.command.take(20),
                                style = MonoMetaTextStyle,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .clip(PaneControlShape)
                                    .clickable { inspectingProcessId = proc.id }
                                    .padding(horizontal = 4.dp, vertical = 4.dp)
                            )
                            if (running && !proc.detectedUrl.isNullOrBlank()) {
                                Chip(
                                    label = "Preview",
                                    icon = AppIcons.Public,
                                    variant = ChipVariant.Success,
                                    onClick = { onOpenDevServerInPreview(proc.detectedUrl) }
                                )
                            }
                            if (running) {
                                IconButton(
                                    onClick = { onStopBackgroundProcess(proc.id) },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        AppIcons.Stop,
                                        contentDescription = "Stop process #${proc.id}",
                                        tint = colors.error,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            } else {
                                IconButton(
                                    onClick = { onDismissBackgroundProcess(proc.id) },
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Icon(
                                        Icons.Filled.Close,
                                        contentDescription = "Dismiss process #${proc.id}",
                                        tint = colors.textMuted,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
            HorizontalDivider(color = colors.hairline, thickness = 1.dp)
        }

        // Quick Command Chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.panel)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(
                "node -v",
                "npm -v",
                "python --version",
                "pip --version",
                "git --version",
                "npm install",
                "npm run dev",
                "npm run build",
                "ls -la"
            ).forEach { quick ->
                Surface(
                    onClick = { onRunCommand(quick, false) },
                    shape = PaneControlShape,
                    color = colors.panelAlt,
                    border = BorderStroke(1.dp, colors.hairline),
                    tonalElevation = 0.dp,
                    shadowElevation = 0.dp,
                    modifier = Modifier.defaultMinSize(minHeight = 36.dp)
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = quick,
                            style = MonoMetaTextStyle,
                            color = colors.textPrimary,
                            maxLines = 1
                        )
                    }
                }
            }
        }
        HorizontalDivider(color = colors.hairline, thickness = 1.dp)

        // Output Buffer
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(colors.canvas),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            if (lines.isEmpty()) {
                item {
                    Text(
                        text = "$ CodePilot embedded shell ready (node · npm · python 3.11 · pip · git · sh)",
                        style = CodeTextStyle,
                        color = colors.textMuted
                    )
                }
            } else {
                items(lines) { line ->
                    Text(
                        text = line.text,
                        style = CodeTextStyle,
                        color = if (line.isError) colors.error else colors.textPrimary
                    )
                }
            }
        }

        HorizontalDivider(color = colors.hairline, thickness = 1.dp)

        // Command Input Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.panel)
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedTextField(
                value = cmdInput,
                onValueChange = { cmdInput = it },
                placeholder = {
                    Text(
                        text = "Run command...",
                        style = CodeTextStyle,
                        color = colors.textMuted
                    )
                },
                textStyle = CodeTextStyle.copy(color = colors.textPrimary),
                singleLine = true,
                shape = PaneControlShape,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.amber,
                    unfocusedBorderColor = colors.hairline,
                    focusedContainerColor = colors.canvas,
                    unfocusedContainerColor = colors.canvas
                ),
                modifier = Modifier
                    .weight(1f)
                    .testTag("terminal_command_input")
            )
            if (isRunning) {
                IconAction(
                    icon = AppIcons.Stop,
                    tooltip = "Stop command",
                    destructive = true,
                    onClick = onStopCommand,
                    modifier = Modifier.testTag("terminal_stop_btn")
                )
            } else {
                SecondaryButton(
                    text = "Bg",
                    enabled = cmdInput.isNotBlank(),
                    onClick = {
                        val c = cmdInput.trim()
                        if (c.isNotEmpty()) {
                            cmdInput = ""
                            onRunCommand(c, true)
                        }
                    },
                    modifier = Modifier.testTag("terminal_run_bg_btn")
                )
                PrimaryButton(
                    text = "Run",
                    icon = Icons.Filled.PlayArrow,
                    enabled = cmdInput.isNotBlank(),
                    onClick = {
                        val c = cmdInput.trim()
                        if (c.isNotEmpty()) {
                            cmdInput = ""
                            onRunCommand(c, false)
                        }
                    },
                    modifier = Modifier.testTag("terminal_run_btn")
                )
            }
        }
    }

    if (showRuntimeDialog) {
        RuntimeVerificationDialog(
            results = verificationResults,
            isRunning = isVerifyingRuntimes,
            onRunVerification = onRunRuntimeVerification,
            onDismiss = { showRuntimeDialog = false }
        )
    }

    if (showEnvDialog) {
        EnvVarsEditorDialog(
            envVars = envVars,
            onAddOrUpdate = onSetEnvVar,
            onRemove = onRemoveEnvVar,
            onDismiss = { showEnvDialog = false }
        )
    }

    inspectingProcessId?.let { pid ->
        val proc = backgroundProcesses.firstOrNull { it.id == pid }
        if (proc != null) {
            ProcessLogsDialog(
                process = proc,
                onOpenInPreview = onOpenDevServerInPreview,
                onStop = { onStopBackgroundProcess(proc.id) },
                onDismiss = { inspectingProcessId = null }
            )
        } else {
            inspectingProcessId = null
        }
    }
}

@Composable
fun GitPane(
    projectName: String,
    status: GitStatusSummary?,
    branches: List<String>,
    commits: List<GitCommitItem>,
    diffText: String,
    isBusy: Boolean,
    hasGitHubToken: Boolean,
    gitHubUsername: String,
    onRefresh: () -> Unit,
    onInit: () -> Unit,
    onCommit: (String) -> Unit,
    onCommitAndPush: (String) -> Unit,
    onCreateBranch: (String) -> Unit,
    onCheckoutBranch: (String) -> Unit,
    onPull: () -> Unit,
    onPush: () -> Unit,
    onRevertCommit: (String) -> Unit,
    onDiscardChanges: () -> Unit,
    onSetRemoteOrigin: (String) -> Unit,
    onCreateAndLinkGitHubRepo: (String, String, Boolean) -> Unit,
    isGeneratingCommitMessage: Boolean = false,
    generatedCommitMessage: String? = null,
    onGenerateCommitMessage: () -> Unit = {},
    onConsumeGeneratedCommitMessage: () -> Unit = {},
    onOpenSettings: () -> Unit = {}
) {
    val colors = FlightDeckTheme.colors
    var commitMessage by remember { mutableStateOf("") }
    LaunchedEffect(generatedCommitMessage) {
        if (!generatedCommitMessage.isNullOrBlank()) {
            commitMessage = generatedCommitMessage
            onConsumeGeneratedCommitMessage()
        }
    }
    var showBranchDialog by remember { mutableStateOf(false) }
    var showRemoteDialog by remember { mutableStateOf(false) }
    var showCreateRepoDialog by remember { mutableStateOf(false) }
    var showNeedGitHubDialog by remember { mutableStateOf(false) }
    var showDiffExpanded by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var confirmRevertHash by remember { mutableStateOf<String?>(null) }

    val hasRemote = !status?.remoteUrl.isNullOrBlank()
    val compactRemoteLabel = remember(status?.remoteUrl) {
        status?.remoteUrl
            ?.removePrefix("https://")
            ?.removePrefix("http://")
            ?.removeSuffix(".git")
            .orEmpty()
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.canvas),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Repository (origin) Panel
        item {
            Panel(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Repository",
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.textPrimary
                        )
                        Text(
                            text = if (hasRemote) compactRemoteLabel else "No remote linked yet",
                            style = if (hasRemote) MonoMetaTextStyle else MaterialTheme.typography.bodySmall,
                            color = if (hasRemote) colors.amber else colors.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (hasGitHubToken && gitHubUsername.isNotBlank()) {
                        Chip(
                            label = "@$gitHubUsername",
                            variant = ChipVariant.Success,
                            showDot = true
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SecondaryButton(
                        text = if (hasRemote) "Edit remote" else "Add URL",
                        enabled = !isBusy,
                        onClick = { showRemoteDialog = true },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("git_link_remote_btn")
                    )
                    PrimaryButton(
                        text = "New repo",
                        icon = Icons.Filled.Add,
                        enabled = !isBusy,
                        onClick = {
                            if (hasGitHubToken) {
                                showCreateRepoDialog = true
                            } else {
                                showNeedGitHubDialog = true
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("git_new_github_repo_btn")
                    )
                }
            }
        }

        if (status == null || !status.isGitRepo) {
            item {
                EmptyState(
                    icon = AppIcons.AccountTree,
                    title = "Git not initialized",
                    description = "Initialize Git to commit, branch, and sync this project with GitHub.",
                    actionLabel = "Initialize Git",
                    onAction = onInit
                )
            }
            return@LazyColumn
        }

        // 2. Branch & Sync Panel
        item {
            Panel(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Chip(
                            label = status.branch,
                            variant = ChipVariant.Selected,
                            showDot = true
                        )
                        Chip(
                            label = if (status.totalChanges == 0) "Clean" else "${status.totalChanges} changed",
                            variant = if (status.totalChanges > 0) ChipVariant.Caution else ChipVariant.Success
                        )
                    }
                    if (isBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .padding(12.dp)
                                .size(18.dp),
                            strokeWidth = 2.dp,
                            color = colors.amber
                        )
                    } else {
                        IconAction(
                            icon = Icons.Filled.Refresh,
                            tooltip = "Refresh Git status",
                            onClick = onRefresh
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    SecondaryButton(
                        text = "Pull",
                        icon = AppIcons.CloudDownload,
                        enabled = !isBusy,
                        onClick = onPull,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("git_pull_btn")
                    )
                    SecondaryButton(
                        text = "Push",
                        icon = AppIcons.CloudUpload,
                        enabled = !isBusy,
                        onClick = onPush,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("git_push_btn")
                    )
                    SecondaryButton(
                        text = "Branch",
                        icon = Icons.Filled.Add,
                        enabled = !isBusy,
                        onClick = { showBranchDialog = true },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("git_branch_btn")
                    )
                }

                if (branches.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        branches.forEach { b ->
                            val isCurrent = b == status.branch
                            Chip(
                                label = b,
                                variant = if (isCurrent) ChipVariant.Selected else ChipVariant.Neutral,
                                onClick = { if (!isCurrent) onCheckoutBranch(b) }
                            )
                        }
                    }
                }
            }
        }

        // 3. Commit & Push Panel
        item {
            Panel(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = commitMessage,
                    onValueChange = { commitMessage = it },
                    placeholder = { Text("Commit message", color = colors.textMuted) },
                    singleLine = true,
                    shape = PaneControlShape,
                    trailingIcon = {
                        if (isGeneratingCommitMessage) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = colors.amber
                            )
                        } else {
                            val canGenerate = !isBusy && status.totalChanges > 0
                            IconButton(
                                onClick = onGenerateCommitMessage,
                                enabled = canGenerate,
                                modifier = Modifier.testTag("git_generate_commit_btn")
                            ) {
                                Icon(
                                    imageVector = AppIcons.AutoAwesome,
                                    contentDescription = "Generate AI commit message",
                                    tint = if (canGenerate) colors.amber else colors.textMuted,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.amber,
                        unfocusedBorderColor = colors.hairline,
                        focusedContainerColor = colors.canvas,
                        unfocusedContainerColor = colors.canvas
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("git_commit_input")
                )
                Spacer(Modifier.height(10.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    PrimaryButton(
                        text = "Commit",
                        icon = Icons.Filled.Check,
                        enabled = !isBusy && commitMessage.isNotBlank(),
                        onClick = {
                            if (commitMessage.isNotBlank()) {
                                onCommit(commitMessage)
                                commitMessage = ""
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("git_commit_btn")
                    )
                    if (hasRemote) {
                        SecondaryButton(
                            text = "Commit & push",
                            icon = AppIcons.CloudUpload,
                            enabled = !isBusy && commitMessage.isNotBlank(),
                            onClick = {
                                if (commitMessage.isNotBlank()) {
                                    onCommitAndPush(commitMessage)
                                    commitMessage = ""
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("git_commit_push_btn")
                        )
                    } else if (status.totalChanges > 0) {
                        DestructiveButton(
                            text = "Discard",
                            filled = false,
                            enabled = !isBusy,
                            onClick = { confirmDiscard = true }
                        )
                    }
                }
                if (hasRemote && status.totalChanges > 0) {
                    Spacer(Modifier.height(6.dp))
                    TextButton(
                        onClick = { confirmDiscard = true },
                        enabled = !isBusy,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = "Discard unstaged changes",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.error
                        )
                    }
                }
            }
        }

        // 4. Changes & Collapsible Diff
        if (status.totalChanges > 0 || (diffText.isNotBlank() && !diffText.startsWith("Working tree matches"))) {
            item {
                Panel(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Changes (${status.totalChanges})",
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.textPrimary
                        )
                        if (diffText.isNotBlank()) {
                            TextButton(onClick = { showDiffExpanded = !showDiffExpanded }) {
                                Text(
                                    text = if (showDiffExpanded) "Hide diff" else "View diff",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.amber
                                )
                            }
                        }
                    }
                    if (status.modified.isNotEmpty()) {
                        Text(
                            text = "M  ${status.modified.joinToString(", ")}",
                            style = MonoMetaTextStyle,
                            color = colors.caution
                        )
                    }
                    if (status.added.isNotEmpty()) {
                        Text(
                            text = "A  ${status.added.joinToString(", ")}",
                            style = MonoMetaTextStyle,
                            color = colors.success
                        )
                    }
                    if (status.untracked.isNotEmpty()) {
                        Text(
                            text = "U  ${status.untracked.joinToString(", ")}",
                            style = MonoMetaTextStyle,
                            color = colors.textMuted
                        )
                    }
                    if (status.removed.isNotEmpty()) {
                        Text(
                            text = "D  ${status.removed.joinToString(", ")}",
                            style = MonoMetaTextStyle,
                            color = colors.error
                        )
                    }
                    if (showDiffExpanded && diffText.isNotBlank()) {
                        Spacer(Modifier.height(8.dp))
                        HorizontalDivider(color = colors.hairline, thickness = 1.dp)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = diffText.take(3000),
                            style = CodeTextStyle,
                            color = colors.textPrimary
                        )
                    }
                }
            }
        }

        // 5. Commit History
        if (commits.isNotEmpty()) {
            item { SectionHeader("Commits (${commits.size})") }
            item {
                Panel(contentPadding = PaddingValues(0.dp)) {
                    commits.forEachIndexed { idx, c ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = c.message,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${c.shortHash} · ${c.author} · ${formatRelativeTime(c.timestampMs)}",
                                    style = MonoMetaTextStyle,
                                    color = colors.textMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            TextButton(onClick = { confirmRevertHash = c.fullHash }) {
                                Text("Revert", color = colors.amber)
                            }
                        }
                        if (idx < commits.lastIndex) {
                            HorizontalDivider(color = colors.hairline, thickness = 1.dp)
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(12.dp)) }
    }

    if (showNeedGitHubDialog) {
        ConfirmDialog(
            title = "Connect GitHub account",
            message = "Add your GitHub account in Settings first to create repositories directly from CodePilot.",
            confirmLabel = "Open settings",
            onConfirm = {
                showNeedGitHubDialog = false
                onOpenSettings()
            },
            onDismiss = { showNeedGitHubDialog = false }
        )
    }

    if (showRemoteDialog) {
        var remoteInput by remember(status?.remoteUrl) { mutableStateOf(status?.remoteUrl.orEmpty()) }
        AlertDialog(
            onDismissRequest = { showRemoteDialog = false },
            shape = PaneSheetShape,
            containerColor = colors.panel,
            tonalElevation = 0.dp,
            title = {
                Text("Link GitHub repository", style = MaterialTheme.typography.titleLarge, color = colors.textPrimary)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Paste a repository URL or owner/repo shorthand.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted
                    )
                    OutlinedTextField(
                        value = remoteInput,
                        onValueChange = { remoteInput = it },
                        label = { Text("Repository URL or owner/repo") },
                        placeholder = { Text("https://github.com/username/repo") },
                        textStyle = MonoMetaTextStyle,
                        singleLine = true,
                        shape = PaneControlShape,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                PrimaryButton(
                    text = "Save remote",
                    enabled = remoteInput.isNotBlank(),
                    onClick = {
                        if (remoteInput.isNotBlank()) {
                            onSetRemoteOrigin(remoteInput)
                            showRemoteDialog = false
                        }
                    }
                )
            },
            dismissButton = { SecondaryButton(text = "Cancel", onClick = { showRemoteDialog = false }) }
        )
    }

    if (showCreateRepoDialog) {
        var repoName by remember(projectName) {
            mutableStateOf(projectName.trim().replace(Regex("[^A-Za-z0-9._-]"), "-").ifBlank { "my-project" })
        }
        var repoDesc by remember { mutableStateOf("") }
        var isPrivate by remember { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { showCreateRepoDialog = false },
            shape = PaneSheetShape,
            containerColor = colors.panel,
            tonalElevation = 0.dp,
            title = {
                Text("Create GitHub repository", style = MaterialTheme.typography.titleLarge, color = colors.textPrimary)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = repoName,
                        onValueChange = { repoName = it },
                        label = { Text("Repository name") },
                        textStyle = MonoMetaTextStyle,
                        singleLine = true,
                        shape = PaneControlShape,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = repoDesc,
                        onValueChange = { repoDesc = it },
                        label = { Text("Description (optional)") },
                        singleLine = true,
                        shape = PaneControlShape,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Private repository",
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.textPrimary
                        )
                        Toggle(
                            checked = isPrivate,
                            onCheckedChange = { isPrivate = it }
                        )
                    }
                }
            },
            confirmButton = {
                PrimaryButton(
                    text = "Create & link",
                    enabled = repoName.isNotBlank(),
                    onClick = {
                        if (repoName.isNotBlank()) {
                            onCreateAndLinkGitHubRepo(repoName, repoDesc, isPrivate)
                            showCreateRepoDialog = false
                        }
                    }
                )
            },
            dismissButton = { SecondaryButton(text = "Cancel", onClick = { showCreateRepoDialog = false }) }
        )
    }

    if (showBranchDialog) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showBranchDialog = false },
            shape = PaneSheetShape,
            containerColor = colors.panel,
            tonalElevation = 0.dp,
            title = { Text("New branch", style = MaterialTheme.typography.titleLarge, color = colors.textPrimary) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Branch name") },
                    textStyle = MonoMetaTextStyle,
                    singleLine = true,
                    shape = PaneControlShape,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                PrimaryButton(
                    text = "Create",
                    enabled = name.isNotBlank(),
                    onClick = {
                        if (name.isNotBlank()) {
                            onCreateBranch(name)
                            showBranchDialog = false
                        }
                    }
                )
            },
            dismissButton = { SecondaryButton(text = "Cancel", onClick = { showBranchDialog = false }) }
        )
    }

    if (confirmDiscard) {
        ConfirmDialog(
            title = "Discard changes?",
            message = "This reverts all tracked files back to the latest commit.",
            confirmLabel = "Discard",
            destructive = true,
            onConfirm = {
                confirmDiscard = false
                onDiscardChanges()
            },
            onDismiss = { confirmDiscard = false }
        )
    }

    confirmRevertHash?.let { hash ->
        ConfirmDialog(
            title = "Revert ${hash.take(7)}?",
            message = "Creates a new commit that undoes changes from ${hash.take(7)}.",
            confirmLabel = "Revert",
            onConfirm = {
                confirmRevertHash = null
                onRevertCommit(hash)
            },
            onDismiss = { confirmRevertHash = null }
        )
    }
}

private enum class PreviewViewport(val label: String, val widthDp: Int?) {
    FIT("Fit", null),
    PHONE("390", 390),
    TABLET("768", 768),
    DESKTOP("1280", 1280)
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PreviewPane(
    previewState: PreviewServerState,
    consoleLogs: List<String>,
    activeDevServers: List<ManagedProcess> = emptyList(),
    workspaceMutationTick: Long = 0L,
    onStart: (String) -> Unit,
    onOpenDevServer: (String) -> Unit = {},
    onStop: () -> Unit,
    onConsoleLog: (String) -> Unit,
    onClearConsole: () -> Unit,
    onFixConsoleErrorsWithAi: (String) -> Unit = {},
    onInspectElementPicked: (String) -> Unit = {}
) {
    val colors = FlightDeckTheme.colors
    var entryFile by remember(previewState.entryFile) { mutableStateOf(previewState.entryFile) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var showConsole by remember { mutableStateOf(false) }
    var inspectMode by remember { mutableStateOf(false) }
    var selectedViewport by remember { mutableStateOf(PreviewViewport.FIT) }
    var lastReloadedTick by remember { mutableLongStateOf(workspaceMutationTick) }

    val latestOnInspectPicked by rememberUpdatedState(onInspectElementPicked)
    val latestInspectMode by rememberUpdatedState(inspectMode)

    val liveServerUrls = remember(activeDevServers) {
        activeDevServers.filter { it.status == ProcessStatus.RUNNING && !it.detectedUrl.isNullOrBlank() }
    }
    val consoleErrorLogs = remember(consoleLogs) {
        consoleLogs.filter {
            it.startsWith("[ERROR]", ignoreCase = true) ||
                it.contains("Uncaught", ignoreCase = true) ||
                it.contains("TypeError:", ignoreCase = true) ||
                it.contains("ReferenceError:", ignoreCase = true) ||
                it.contains("SyntaxError:", ignoreCase = true)
        }
    }

    val latestOnConsoleLog by rememberUpdatedState(onConsoleLog)
    val latestOnClearConsole by rememberUpdatedState(onClearConsole)

    // Auto-reload Live Preview whenever workspace files are mutated by AI or saved in Code Editor
    LaunchedEffect(workspaceMutationTick, previewState.isRunning) {
        if (previewState.isRunning && workspaceMutationTick > lastReloadedTick) {
            lastReloadedTick = workspaceMutationTick
            latestOnClearConsole()
            webViewRef?.reload()
        }
    }

    // Toggle JS Tap-to-Fix Element Picker inside the live WebView
    LaunchedEffect(inspectMode, previewState.isRunning) {
        if (previewState.isRunning) {
            webViewRef?.evaluateJavascript(buildElementPickerScript(inspectMode), null)
        } else {
            inspectMode = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.canvas)
    ) {
        // Preview Control Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.panel)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedTextField(
                value = entryFile,
                onValueChange = { entryFile = it },
                placeholder = {
                    Text(
                        text = "index.html or http://127.0.0.1:3000",
                        style = MonoMetaTextStyle,
                        color = colors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                textStyle = MonoMetaTextStyle.copy(color = colors.textPrimary),
                singleLine = true,
                shape = PaneControlShape,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.amber,
                    unfocusedBorderColor = colors.hairline,
                    focusedContainerColor = colors.canvas,
                    unfocusedContainerColor = colors.canvas
                ),
                modifier = Modifier
                    .weight(1f)
                    .testTag("preview_entry_input")
            )
            if (previewState.isRunning) {
                IconAction(
                    icon = AppIcons.TouchApp,
                    tooltip = "Tap element to fix in Chat",
                    selected = inspectMode,
                    onClick = { inspectMode = !inspectMode },
                    modifier = Modifier.testTag("preview_inspect_toggle_btn")
                )
                IconAction(
                    icon = Icons.Filled.Refresh,
                    tooltip = "Reload preview",
                    onClick = {
                        onClearConsole()
                        webViewRef?.reload()
                    },
                    modifier = Modifier.testTag("preview_reload_btn")
                )
                IconAction(
                    icon = AppIcons.Terminal,
                    tooltip = "Toggle console",
                    selected = showConsole,
                    onClick = { showConsole = !showConsole },
                    modifier = Modifier.testTag("preview_console_toggle_btn")
                )
                IconAction(
                    icon = AppIcons.Stop,
                    tooltip = "Stop preview",
                    destructive = true,
                    onClick = {
                        inspectMode = false
                        onStop()
                    },
                    modifier = Modifier.testTag("preview_stop_btn")
                )
            } else {
                PrimaryButton(
                    text = "Run",
                    icon = Icons.Filled.PlayArrow,
                    onClick = { onStart(entryFile.ifBlank { "index.html" }) },
                    modifier = Modifier.testTag("preview_start_btn")
                )
            }
        }

        // Running Dev-Server Quick Switcher
        if (liveServerUrls.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.panel)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                liveServerUrls.forEach { srv ->
                    val url = srv.detectedUrl.orEmpty()
                    val isCurrent = previewState.isRunning && previewState.url == url
                    Chip(
                        label = "${srv.runtimeKind} ${url.removePrefix("http://")}",
                        variant = if (isCurrent) ChipVariant.Selected else ChipVariant.Neutral,
                        showDot = isCurrent,
                        onClick = { onOpenDevServer(url) }
                    )
                }
            }
        }

        HorizontalDivider(color = colors.hairline, thickness = 1.dp)

        if (previewState.isRunning && previewState.url.isNotBlank()) {
            // URL + Viewport Switcher + Console Error Fix-with-AI strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.panelAlt)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                PreviewViewport.entries.forEach { vp ->
                    Chip(
                        label = vp.label,
                        variant = if (selectedViewport == vp) ChipVariant.Selected else ChipVariant.Neutral,
                        onClick = { selectedViewport = vp },
                        modifier = Modifier.testTag("preview_viewport_${vp.name.lowercase()}")
                    )
                }
                if (consoleErrorLogs.isNotEmpty()) {
                    Chip(
                        label = "Fix ${consoleErrorLogs.size} error${if (consoleErrorLogs.size > 1) "s" else ""}",
                        icon = AppIcons.AutoAwesome,
                        variant = ChipVariant.Error,
                        onClick = {
                            onFixConsoleErrorsWithAi(consoleErrorLogs.takeLast(10).joinToString("\n"))
                        },
                        modifier = Modifier.testTag("preview_fix_ai_btn")
                    )
                }
                Text(
                    text = previewState.url.removePrefix("http://"),
                    style = MonoMetaTextStyle,
                    color = colors.success,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (inspectMode) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.amberTint)
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .testTag("preview_inspect_banner"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Tap-to-Fix active — tap any element to send it to Chat",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onAmberTint,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "Cancel",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.amber,
                        modifier = Modifier
                            .clip(PaneControlShape)
                            .clickable { inspectMode = false }
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }

            var lastLoadedUrl by remember { mutableStateOf("") }
            val viewportWidthDp = selectedViewport.widthDp
            val horizontalScrollState = rememberScrollState()
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .background(if (viewportWidthDp != null) colors.panel else colors.canvas)
                    .horizontalScroll(horizontalScrollState, enabled = viewportWidthDp != null),
                contentAlignment = Alignment.TopCenter
            ) {
                val webModifier = if (viewportWidthDp == null) {
                    Modifier.fillMaxSize()
                } else {
                    Modifier
                        .width(viewportWidthDp.dp)
                        .fillMaxHeight()
                        .border(1.dp, colors.hairline)
                }
                val latestPreviewUrl by rememberUpdatedState(previewState.url)
                AndroidView(
                    modifier = webModifier,
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            settings.useWideViewPort = true
                            settings.loadWithOverviewMode = true
                            addJavascriptInterface(
                                object {
                                    @JavascriptInterface
                                    fun onElementPicked(jsonPayload: String) {
                                        if (jsonPayload.length > 16_384) return
                                        post {
                                            if (!latestInspectMode || !isStrictLoopbackOrigin(url, latestPreviewUrl)) {
                                                return@post
                                            }
                                            inspectMode = false
                                            evaluateJavascript(buildElementPickerScript(false), null)
                                            latestOnInspectPicked(formatPickedElementPrompt(jsonPayload))
                                        }
                                    }
                                },
                                "CodePilotPicker"
                            )
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): Boolean {
                                    val targetUrl = request?.url?.toString()
                                    if (!isLocalPreviewUrl(targetUrl)) {
                                        latestOnConsoleLog("[INFO] Blocked external link inside Preview: ${targetUrl.orEmpty()}")
                                        return true
                                    }
                                    return false
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    if (latestInspectMode && isStrictLoopbackOrigin(url, latestPreviewUrl)) {
                                        view?.evaluateJavascript(buildElementPickerScript(true), null)
                                    }
                                }
                            }
                            webChromeClient = object : WebChromeClient() {
                                override fun onConsoleMessage(msg: ConsoleMessage?): Boolean {
                                    msg?.let {
                                        latestOnConsoleLog("[${it.messageLevel()}] ${it.message()} (:${it.lineNumber()})")
                                    }
                                    return true
                                }
                            }
                            lastLoadedUrl = previewState.url
                            loadUrl(previewState.url)
                            webViewRef = this
                        }
                    },
                    update = { view ->
                        webViewRef = view
                        if (lastLoadedUrl != previewState.url) {
                            lastLoadedUrl = previewState.url
                            latestOnClearConsole()
                            view.loadUrl(previewState.url)
                        }
                    },
                    onRelease = { view ->
                        if (webViewRef === view) {
                            webViewRef = null
                        }
                        view.removeJavascriptInterface("CodePilotPicker")
                        view.stopLoading()
                        view.webChromeClient = null
                        view.destroy()
                    }
                )
            }

            if (showConsole) {
                HorizontalDivider(color = colors.hairline, thickness = 1.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.panel)
                        .padding(start = 12.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Console (${consoleLogs.size})",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.textPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    if (consoleErrorLogs.isNotEmpty()) {
                        Chip(
                            label = "Fix with AI",
                            icon = AppIcons.AutoAwesome,
                            variant = ChipVariant.Error,
                            onClick = {
                                onFixConsoleErrorsWithAi(consoleErrorLogs.takeLast(10).joinToString("\n"))
                            },
                            modifier = Modifier.padding(end = 4.dp)
                        )
                    }
                    IconAction(
                        icon = AppIcons.DeleteSweep,
                        tooltip = "Clear console",
                        onClick = onClearConsole
                    )
                }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp)
                        .background(colors.canvas),
                    contentPadding = PaddingValues(10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    if (consoleLogs.isEmpty()) {
                        item {
                            Text(
                                text = "No console output yet.",
                                style = CodeTextStyle,
                                color = colors.textMuted
                            )
                        }
                    } else {
                        items(consoleLogs) { log ->
                            Text(
                                text = log,
                                style = CodeTextStyle,
                                color = if (log.startsWith("[ERROR]")) colors.error else colors.textPrimary
                            )
                        }
                    }
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(20.dp),
                contentAlignment = Alignment.Center
            ) {
                EmptyState(
                    icon = AppIcons.Public,
                    title = "Live web preview",
                    description = previewState.error
                        ?: "Preview HTML, CSS, and JavaScript files live on localhost from your project folder.",
                    actionLabel = "Start preview",
                    onAction = { onStart(entryFile.ifBlank { "index.html" }) }
                )
            }
        }
    }
}

internal fun detectTerminalError(lines: List<TerminalLine>): Boolean {
    if (lines.isEmpty()) return false
    val tail = lines.takeLast(20)
    return tail.any { line ->
        if (line.isError && !line.text.startsWith("[Stopped by user]")) return@any true
        val t = line.text
        val nonZeroExit = Regex("""\[exit code:\s*([1-9][0-9]*)\]""", RegexOption.IGNORE_CASE).containsMatchIn(t)
        nonZeroExit ||
            t.contains("SyntaxError", ignoreCase = true) ||
            t.contains("ReferenceError", ignoreCase = true) ||
            t.contains("TypeError:", ignoreCase = true) ||
            t.contains("Traceback (most recent", ignoreCase = true) ||
            t.contains("npm ERR!", ignoreCase = true)
    }
}

internal fun buildElementPickerScript(enabled: Boolean): String {
    if (!enabled) {
        return """
            (function() {
              if (window.__cpPickerHandler) {
                document.removeEventListener('click', window.__cpPickerHandler, true);
                window.__cpPickerHandler = null;
              }
              if (window.__cpPickerOutlineEl) {
                window.__cpPickerOutlineEl.style.outline = window.__cpPickerPrevOutline || '';
                window.__cpPickerOutlineEl = null;
              }
            })();
        """.trimIndent()
    }
    return """
        (function() {
          if (window.__cpPickerHandler) {
            document.removeEventListener('click', window.__cpPickerHandler, true);
          }
          function buildSelector(el) {
            if (!el || el.nodeType !== 1) return '';
            if (el.id) return '#' + el.id;
            var tag = el.tagName.toLowerCase();
            var cls = (el.className && typeof el.className === 'string')
              ? el.className.trim().split(/\s+/).filter(Boolean).slice(0, 3).join('.')
              : '';
            return cls ? (tag + '.' + cls) : tag;
          }
          window.__cpPickerHandler = function(e) {
            e.preventDefault();
            e.stopPropagation();
            var el = e.target;
            if (!el || el.nodeType !== 1) return;
            if (window.__cpPickerOutlineEl) {
              window.__cpPickerOutlineEl.style.outline = window.__cpPickerPrevOutline || '';
            }
            window.__cpPickerOutlineEl = el;
            window.__cpPickerPrevOutline = el.style.outline;
            el.style.outline = '2px solid #F59E0B';
            var rect = el.getBoundingClientRect();
            var cs = window.getComputedStyle ? window.getComputedStyle(el) : null;
            var payload = {
              tag: el.tagName.toLowerCase(),
              id: el.id || '',
              classes: (typeof el.className === 'string') ? el.className.trim() : '',
              selector: buildSelector(el),
              text: (el.innerText || el.textContent || '').trim().slice(0, 120),
              width: Math.round(rect.width),
              height: Math.round(rect.height),
              color: cs ? cs.color : '',
              background: cs ? cs.backgroundColor : '',
              fontSize: cs ? cs.fontSize : ''
            };
            if (window.CodePilotPicker && window.CodePilotPicker.onElementPicked) {
              window.CodePilotPicker.onElementPicked(JSON.stringify(payload));
            }
          };
          document.addEventListener('click', window.__cpPickerHandler, true);
        })();
    """.trimIndent()
}

internal fun formatPickedElementPrompt(jsonPayload: String): String {
    val obj = runCatching { JSONObject(jsonPayload) }.getOrNull()
        ?: return "Fix this UI element from Live Preview: "
    val selector = obj.optString("selector").ifBlank { obj.optString("tag", "element") }
    val text = obj.optString("text").replace('\n', ' ').trim().take(80)
    val width = obj.optInt("width", 0)
    val height = obj.optInt("height", 0)
    val fontSize = obj.optString("fontSize").trim()
    val color = obj.optString("color").trim()
    val bg = obj.optString("background").trim()
    val details = buildList {
        if (text.isNotEmpty()) add("text=\"$text\"")
        if (width > 0 || height > 0) add("size=${width}x${height}px")
        if (fontSize.isNotEmpty()) add("font=$fontSize")
        if (color.isNotEmpty()) add("color=$color")
        if (bg.isNotEmpty() && bg != "rgba(0, 0, 0, 0)") add("bg=$bg")
    }.joinToString(", ")
    return "In Live Preview, update element `$selector`" +
        (if (details.isNotEmpty()) " ($details)" else "") +
        ": "
}

internal fun isLocalPreviewUrl(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
    if (!uri.userInfo.isNullOrEmpty()) return false
    val scheme = uri.scheme?.lowercase() ?: return false
    if (scheme != "http" && scheme != "https") return false
    val host = uri.host?.lowercase() ?: return false
    return host == "127.0.0.1" || host == "localhost" || host == "::1" || host == "[::1]"
}

/**
 * Strictly validates that a WebView document URL shares the exact loopback `http://127.0.0.1:<port>`
 * or `http://localhost:<port>` origin with the active local preview server (rejecting userInfo,
 * foreign hosts, and mismatched ports) before honoring `@JavascriptInterface` bridge calls.
 */
internal fun isStrictLoopbackOrigin(candidateUrl: String?, expectedPreviewUrl: String?): Boolean {
    if (candidateUrl.isNullOrBlank() || expectedPreviewUrl.isNullOrBlank()) return false
    val candidate = runCatching { Uri.parse(candidateUrl) }.getOrNull() ?: return false
    val expected = runCatching { Uri.parse(expectedPreviewUrl) }.getOrNull() ?: return false
    if (!candidate.userInfo.isNullOrEmpty() || !expected.userInfo.isNullOrEmpty()) return false
    val cScheme = candidate.scheme?.lowercase() ?: return false
    val eScheme = expected.scheme?.lowercase() ?: return false
    if (cScheme != "http" || eScheme != "http") return false
    val cHost = candidate.host?.lowercase() ?: return false
    val eHost = expected.host?.lowercase() ?: return false
    val allowedLoopbacks = setOf("127.0.0.1", "localhost")
    if (cHost !in allowedLoopbacks || eHost !in allowedLoopbacks) return false
    if (cHost != eHost) return false
    val cPort = if (candidate.port >= 0) candidate.port else 80
    val ePort = if (expected.port >= 0) expected.port else 80
    return cPort == ePort
}

