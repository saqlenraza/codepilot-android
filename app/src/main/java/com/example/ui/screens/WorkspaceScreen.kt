package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.prefs.AppPreferences
import com.example.data.prefs.ApprovalMode
import com.example.filesystem.WorkspaceFileSystem
import com.example.filesystem.WorkspaceNode
import com.example.ui.components.Chip
import com.example.ui.components.ChipVariant
import com.example.ui.components.ConfirmDialog
import com.example.ui.components.EmptyState
import com.example.ui.components.IconAction
import com.example.ui.components.Panel
import com.example.ui.components.PrimaryButton
import com.example.ui.components.SecondaryButton
import com.example.ui.components.flightDeckContentTransform
import com.example.ui.components.rememberReducedMotion
import com.example.ui.icons.AppIcons
import com.example.ui.screens.workspace.AgentPane
import com.example.ui.screens.workspace.AgentStatusPhase
import com.example.ui.screens.workspace.DeploySheetContent
import com.example.ui.screens.workspace.EditorPane
import com.example.ui.screens.workspace.GitPane
import com.example.ui.screens.workspace.PreviewPane
import com.example.ui.screens.workspace.TerminalPane
import com.example.ui.screens.workspace.deriveAgentStatusPhase
import com.example.ui.theme.CodeTextStyle
import com.example.ui.theme.FlightDeckRadii
import com.example.ui.theme.FlightDeckTheme
import com.example.ui.theme.MonoMetaTextStyle
import com.example.ui.viewmodel.WorkspacePane
import com.example.ui.viewmodel.WorkspaceUiState
import com.example.ui.viewmodel.WorkspaceViewModel
import kotlinx.coroutines.delay

private val WorkspaceControlShape = RoundedCornerShape(FlightDeckRadii.Control)
private val WorkspaceSheetShape = RoundedCornerShape(FlightDeckRadii.Sheet)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkspaceScreen(
    state: WorkspaceUiState,
    prefs: AppPreferences,
    viewModel: WorkspaceViewModel,
    onBack: () -> Unit,
    onImportFileClick: () -> Unit,
    onExportProjectZipClick: () -> Unit = {},
    onAddChatPhotosClick: () -> Unit,
    onCaptureCameraClick: () -> Unit = {},
    onAddChatFilesClick: () -> Unit,
    onOpenSettings: () -> Unit = {},
    activeModelId: String = ""
) {
    BackHandler { onBack() }

    val colors = FlightDeckTheme.colors
    val reducedMotion = rememberReducedMotion()
    val project = state.project
    var showMoreSheet by remember { mutableStateOf(false) }
    var showDeploySheet by remember { mutableStateOf(false) }
    var confirmUndo by remember { mutableStateOf(false) }

    val hasCompletedOutput = remember(state.messages) {
        state.messages.any { it.role == "ASSISTANT" }
    }
    val agentPhase = remember(
        state.isAgentRunning,
        state.agentStatusText,
        state.agentStreamingText,
        state.agentPlanSteps,
        hasCompletedOutput
    ) {
        deriveAgentStatusPhase(
            isRunning = state.isAgentRunning,
            statusText = state.agentStatusText,
            streamingText = state.agentStreamingText,
            planSteps = state.agentPlanSteps,
            hasCompletedOutput = hasCompletedOutput
        )
    }

    var elapsedSeconds by remember { mutableLongStateOf(0L) }
    LaunchedEffect(state.isAgentRunning, state.agentStartedAtMs) {
        if (!state.isAgentRunning) {
            elapsedSeconds = 0L
            return@LaunchedEffect
        }
        val base = if (state.agentStartedAtMs > 0L) state.agentStartedAtMs else System.currentTimeMillis()
        while (state.isAgentRunning) {
            elapsedSeconds = ((System.currentTimeMillis() - base) / 1000L).coerceAtLeast(0L)
            delay(1000L)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.canvas)
    ) {
        // Flight Deck Workspace Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.panel)
                .padding(start = 4.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            IconAction(
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                tooltip = "Back to projects",
                onClick = onBack,
                modifier = Modifier.testTag("workspace_back_btn")
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp)
            ) {
                Text(
                    text = project?.displayName ?: "Workspace",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val subtitle = buildList {
                    project?.projectType
                        ?.takeIf { it.isNotBlank() && !it.equals("Generic", ignoreCase = true) }
                        ?.let { add(it) }
                    if (state.activePane == WorkspacePane.TERMINAL || state.activePane == WorkspacePane.GIT) {
                        add(state.activePane.label)
                    }
                    state.gitStatus?.takeIf { it.isGitRepo }?.let { git ->
                        val suffix = if (git.totalChanges > 0) " (${git.totalChanges})" else ""
                        add("${git.branch}$suffix")
                    }
                }.joinToString(" · ")
                if (subtitle.isNotEmpty()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            val hasCheckpoints = state.checkpoints.isNotEmpty()
            val hasUndoableMessages = state.messages.any {
                !(it.role == "ASSISTANT" && it.content.isBlank() && !it.toolCallsJson.isNullOrBlank())
            }
            val canUndo = !state.isAgentRunning && (hasCheckpoints || hasUndoableMessages)
            IconAction(
                icon = AppIcons.Undo,
                tooltip = "Undo last edit",
                enabled = !state.isAgentRunning,
                selected = canUndo,
                onClick = {
                    if (canUndo) confirmUndo = true else viewModel.undoLatestCheckpoint()
                },
                modifier = Modifier.testTag("agent_undo_checkpoint_btn")
            )
        }

        // Show Agent Status Strip only on non-Chat tabs while an agent run is active
        // (Chat pane already shows live step status, elapsed timer, and Stop at the bottom).
        if (state.activePane != WorkspacePane.AGENT && state.isAgentRunning) {
            AgentStatusStrip(
                phase = agentPhase,
                isRunning = state.isAgentRunning,
                detailText = state.agentStatusText,
                elapsedSeconds = elapsedSeconds,
                reducedMotion = reducedMotion,
                onStop = viewModel::cancelAgentRun
            )
        }
        HorizontalDivider(color = colors.hairline, thickness = 1.dp)

        // Adaptive Body: Side-by-side Files + Active Pane on Tablets (>=720dp)
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            val isWide = maxWidth >= 720.dp
            if (isWide && state.activePane != WorkspacePane.EXPLORER) {
                Row(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .width(280.dp)
                            .fillMaxHeight()
                    ) {
                        ExplorerPane(
                            state = state,
                            viewModel = viewModel,
                            onImportFileClick = onImportFileClick,
                            onExportProjectZipClick = onExportProjectZipClick
                        )
                    }
                    VerticalDivider(color = colors.hairline, thickness = 1.dp)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    ) {
                        AnimatedContent(
                            targetState = state.activePane,
                            transitionSpec = { flightDeckContentTransform(reducedMotion) },
                            label = "workspace_pane_wide"
                        ) { targetPane ->
                            ActivePaneBody(
                                targetPane = targetPane,
                                state = state,
                                prefs = prefs,
                                activeModelId = activeModelId,
                                viewModel = viewModel,
                                onImportFileClick = onImportFileClick,
                                onExportProjectZipClick = onExportProjectZipClick,
                                onAddChatPhotosClick = onAddChatPhotosClick,
                                onCaptureCameraClick = onCaptureCameraClick,
                                onAddChatFilesClick = onAddChatFilesClick,
                                onOpenSettings = onOpenSettings
                            )
                        }
                    }
                }
            } else {
                AnimatedContent(
                    targetState = state.activePane,
                    transitionSpec = { flightDeckContentTransform(reducedMotion) },
                    label = "workspace_pane_compact"
                ) { targetPane ->
                    ActivePaneBody(
                        targetPane = targetPane,
                        state = state,
                        prefs = prefs,
                        activeModelId = activeModelId,
                        viewModel = viewModel,
                        onImportFileClick = onImportFileClick,
                        onExportProjectZipClick = onExportProjectZipClick,
                        onAddChatPhotosClick = onAddChatPhotosClick,
                        onCaptureCameraClick = onCaptureCameraClick,
                        onAddChatFilesClick = onAddChatFilesClick,
                        onOpenSettings = onOpenSettings
                    )
                }
            }
        }

        // Flight Deck 5-Item Workspace Bottom Bar (Chat, Files, Code, Preview, More)
        HorizontalDivider(color = colors.hairline, thickness = 1.dp)
        WorkspaceBottomBar(
            activePane = state.activePane,
            onSelectPane = viewModel::selectPane,
            onOpenMore = { showMoreSheet = true }
        )
    }

    if (showMoreSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showMoreSheet = false },
            sheetState = sheetState,
            shape = WorkspaceSheetShape,
            containerColor = colors.panel,
            tonalElevation = 0.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "More workspace tools",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.textPrimary
                )

                val runningBgCount = state.backgroundProcesses.count {
                    it.status == com.example.runtime.ProcessStatus.RUNNING
                }
                val shellSubtitle = buildString {
                    append(state.terminalWorkingDir.ifBlank { "~/${project?.displayName ?: "project"}" })
                    if (runningBgCount > 0) {
                        append(" · $runningBgCount running")
                    }
                }
                MoreSheetRow(
                    icon = AppIcons.Terminal,
                    title = "Shell",
                    subtitle = shellSubtitle,
                    subtitleMono = true,
                    selected = state.activePane == WorkspacePane.TERMINAL,
                    onClick = {
                        showMoreSheet = false
                        viewModel.selectPane(WorkspacePane.TERMINAL)
                    },
                    modifier = Modifier.testTag("workspace_tab_terminal")
                )

                val gitSummary = state.gitStatus?.let { git ->
                    if (git.isGitRepo) {
                        val changes = when (git.totalChanges) {
                            0 -> "Clean working tree"
                            1 -> "1 changed file"
                            else -> "${git.totalChanges} changed files"
                        }
                        "${git.branch} · $changes"
                    } else {
                        "Git not initialized"
                    }
                } ?: "Version control and commits"

                MoreSheetRow(
                    icon = AppIcons.AccountTree,
                    title = "Git",
                    subtitle = gitSummary,
                    selected = state.activePane == WorkspacePane.GIT,
                    onClick = {
                        showMoreSheet = false
                        viewModel.selectPane(WorkspacePane.GIT)
                    },
                    modifier = Modifier.testTag("workspace_tab_git")
                )

                MoreSheetRow(
                    icon = AppIcons.BookmarkAdd,
                    title = "Save snapshot",
                    subtitle = "Save a rollback checkpoint of the current project files",
                    selected = false,
                    onClick = {
                        showMoreSheet = false
                        viewModel.createManualCheckpoint("Snapshot")
                    }
                )

                MoreSheetRow(
                    icon = AppIcons.CloudUpload,
                    title = "Deploy site",
                    subtitle = "Publish static project to GitHub Pages, Vercel, or Netlify",
                    selected = false,
                    onClick = {
                        showMoreSheet = false
                        viewModel.clearDeployStatus()
                        showDeploySheet = true
                    },
                    modifier = Modifier.testTag("workspace_deploy_btn")
                )

                Spacer(Modifier.height(16.dp))
            }
        }
    }

    if (showDeploySheet && project != null) {
        val deploySheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showDeploySheet = false },
            sheetState = deploySheetState,
            shape = WorkspaceSheetShape,
            containerColor = colors.panel,
            tonalElevation = 0.dp
        ) {
            DeploySheetContent(
                projectName = project.displayName,
                isDeploying = state.isDeploying,
                progressText = state.deployProgressText,
                lastResult = state.lastDeployResult,
                lastError = state.lastDeployError,
                hasToken = viewModel::hasDeployToken,
                onSaveToken = viewModel::saveDeployToken,
                onDeploy = viewModel::deployProject,
                onDismiss = { showDeploySheet = false }
            )
        }
    }

    if (confirmUndo) {
        val hasCheckpoints = state.checkpoints.isNotEmpty()
        val latestSummary = state.checkpoints.firstOrNull()?.let { cp ->
            val files = cp.modifiedFilesCsv.split(",").map { it.trim() }.filter { it.isNotBlank() }
            if (files.isNotEmpty()) {
                "${cp.label} (${files.take(3).joinToString(", ")}${if (files.size > 3) " +${files.size - 3} more" else ""})"
            } else {
                cp.label
            }
        }
        val undoTitle = if (hasCheckpoints) "Undo last file edit?" else "Undo last chat turn?"
        val undoBody = if (hasCheckpoints) {
            if (!latestSummary.isNullOrBlank()) {
                "Reverts files from: $latestSummary."
            } else {
                "Reverts all files changed in the latest edit back to their previous state."
            }
        } else {
            "Removes the latest message turn from this chat."
        }
        ConfirmDialog(
            title = undoTitle,
            message = undoBody,
            confirmLabel = "Undo",
            destructive = false,
            onConfirm = {
                confirmUndo = false
                viewModel.undoLatestCheckpoint()
            },
            onDismiss = { confirmUndo = false }
        )
    }
}

@Composable
private fun AgentStatusStrip(
    phase: AgentStatusPhase,
    isRunning: Boolean,
    detailText: String,
    elapsedSeconds: Long,
    reducedMotion: Boolean,
    onStop: () -> Unit
) {
    val colors = FlightDeckTheme.colors
    val dotAlpha = if (isRunning && !reducedMotion) {
        val transition = rememberInfiniteTransition(label = "agent_status_pulse")
        val animated by transition.animateFloat(
            initialValue = 1f,
            targetValue = 0.25f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 850),
                repeatMode = RepeatMode.Reverse
            ),
            label = "agent_dot_alpha"
        )
        animated
    } else {
        1f
    }

    val (dotColor, phaseColor, fallbackDetail) = when (phase) {
        AgentStatusPhase.IDLE -> Triple(colors.textMuted, colors.textMuted, "Ready")
        AgentStatusPhase.PLANNING -> Triple(colors.amber, colors.amber, "Reviewing context")
        AgentStatusPhase.WRITING_FILES -> Triple(colors.amber, colors.amber, "Updating workspace")
        AgentStatusPhase.RUNNING -> Triple(colors.amber, colors.amber, "Executing tool")
        AgentStatusPhase.DONE -> Triple(colors.success, colors.success, "Latest run complete")
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.panel)
            .padding(horizontal = 14.dp, vertical = 6.dp)
            .testTag("agent_status_strip"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .alpha(dotAlpha)
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = phase.label,
            style = MaterialTheme.typography.labelMedium,
            color = phaseColor,
            maxLines = 1
        )
        val detail = if (isRunning) detailText.ifBlank { fallbackDetail } else fallbackDetail
        Text(
            text = "· $detail",
            style = MaterialTheme.typography.bodySmall,
            color = colors.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (isRunning) {
            val mins = elapsedSeconds / 60
            val secs = elapsedSeconds % 60
            Text(
                text = "%d:%02d".format(mins, secs),
                style = MonoMetaTextStyle,
                color = colors.textMuted
            )
            Surface(
                onClick = onStop,
                shape = WorkspaceControlShape,
                color = colors.errorTint,
                border = BorderStroke(1.dp, colors.error.copy(alpha = 0.7f)),
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
                modifier = Modifier.testTag("agent_status_stop_btn")
            ) {
                Text(
                    text = "Stop",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.error,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun WorkspaceBottomBar(
    activePane: WorkspacePane,
    onSelectPane: (WorkspacePane) -> Unit,
    onOpenMore: () -> Unit
) {
    val colors = FlightDeckTheme.colors
    val isMoreActive = activePane == WorkspacePane.TERMINAL || activePane == WorkspacePane.GIT

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.panel)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        WorkspaceNavItem(
            label = "Chat",
            icon = AppIcons.AutoAwesome,
            selected = activePane == WorkspacePane.AGENT,
            onClick = { onSelectPane(WorkspacePane.AGENT) },
            modifier = Modifier
                .weight(1f)
                .testTag("workspace_tab_agent")
        )
        WorkspaceNavItem(
            label = "Files",
            icon = AppIcons.Folder,
            selected = activePane == WorkspacePane.EXPLORER,
            onClick = { onSelectPane(WorkspacePane.EXPLORER) },
            modifier = Modifier
                .weight(1f)
                .testTag("workspace_tab_explorer")
        )
        WorkspaceNavItem(
            label = "Code",
            icon = AppIcons.Code,
            selected = activePane == WorkspacePane.EDITOR,
            onClick = { onSelectPane(WorkspacePane.EDITOR) },
            modifier = Modifier
                .weight(1f)
                .testTag("workspace_tab_editor")
        )
        WorkspaceNavItem(
            label = "Preview",
            icon = AppIcons.Public,
            selected = activePane == WorkspacePane.PREVIEW,
            onClick = { onSelectPane(WorkspacePane.PREVIEW) },
            modifier = Modifier
                .weight(1f)
                .testTag("workspace_tab_preview")
        )
        WorkspaceNavItem(
            label = if (isMoreActive) activePane.label else "More",
            icon = when (activePane) {
                WorkspacePane.TERMINAL -> AppIcons.Terminal
                WorkspacePane.GIT -> AppIcons.AccountTree
                else -> Icons.Filled.MoreVert
            },
            selected = isMoreActive,
            onClick = onOpenMore,
            modifier = Modifier
                .weight(1f)
                .testTag("workspace_tab_more")
        )
    }
}

@Composable
private fun WorkspaceNavItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = FlightDeckTheme.colors
    val contentColor = if (selected) colors.amber else colors.textMuted

    Column(
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .clip(WorkspaceControlShape)
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Box(
            modifier = Modifier
                .clip(WorkspaceControlShape)
                .background(if (selected) colors.amberTint else Color.Transparent)
                .padding(horizontal = 12.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = contentColor,
                modifier = Modifier.size(20.dp)
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun MoreSheetRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitleMono: Boolean = false
) {
    val colors = FlightDeckTheme.colors
    Surface(
        onClick = onClick,
        shape = WorkspaceControlShape,
        color = if (selected) colors.amberTint else colors.panelAlt,
        border = BorderStroke(1.dp, if (selected) colors.amber else colors.hairline),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 56.dp)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) colors.amber else colors.textPrimary,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = if (subtitleMono) MonoMetaTextStyle else MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = "Active",
                    tint = colors.amber,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun ActivePaneBody(
    targetPane: WorkspacePane,
    state: WorkspaceUiState,
    prefs: AppPreferences,
    activeModelId: String,
    viewModel: WorkspaceViewModel,
    onImportFileClick: () -> Unit,
    onExportProjectZipClick: () -> Unit,
    onAddChatPhotosClick: () -> Unit,
    onCaptureCameraClick: () -> Unit = {},
    onAddChatFilesClick: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val activeSession = state.sessions.firstOrNull { it.id == state.activeSessionId }
    when (targetPane) {
        WorkspacePane.AGENT -> AgentPane(
            messages = state.messages,
            isRunning = state.isAgentRunning,
            agentStatusText = state.agentStatusText,
            agentStartedAtMs = state.agentStartedAtMs,
            streamingText = state.agentStreamingText,
            planSteps = state.agentPlanSteps,
            hasCheckpoints = state.checkpoints.isNotEmpty(),
            latestCheckpointSummary = state.checkpoints.firstOrNull()?.let { cp ->
                val files = cp.modifiedFilesCsv.split(",").map { it.trim() }.filter { it.isNotBlank() }
                if (files.isNotEmpty()) {
                    "${cp.label} (${files.take(3).joinToString(", ")}${if (files.size > 3) " +${files.size - 3} more" else ""})"
                } else {
                    cp.label
                }
            },
            sessionPromptTokens = activeSession?.promptTokens ?: 0L,
            sessionCachedTokens = activeSession?.cachedTokens ?: 0L,
            sessionOutputTokens = activeSession?.outputTokens ?: 0L,
            sessionModelId = activeSession?.lastModelId?.ifBlank { activeModelId } ?: activeModelId,
            sessionSubagentPromptTokens = activeSession?.subagentPromptTokens ?: 0L,
            sessionSubagentCachedTokens = activeSession?.subagentCachedTokens ?: 0L,
            sessionSubagentOutputTokens = activeSession?.subagentOutputTokens ?: 0L,
            sessionSubagentModelId = activeSession?.subagentModelId.orEmpty(),
            modelPriceTable = prefs.modelPriceTable,
            taskTokenBudget = prefs.taskTokenBudget,
            onOpenSettings = onOpenSettings,
            pendingAttachments = state.pendingChatAttachments,
            availableSkills = state.availableSkills,
            selectedSkillIds = state.selectedSkillIds,
            availableMcpServers = state.availableMcpServers,
            selectedMcpIds = state.selectedMcpIds,
            onNewSession = { viewModel.createNewSession() },
            onUndoLastEdit = viewModel::undoLatestCheckpoint,
            onAddPhotosClick = onAddChatPhotosClick,
            onCaptureCameraClick = onCaptureCameraClick,
            onAddFilesClick = onAddChatFilesClick,
            onRemoveAttachment = viewModel::removeChatAttachment,
            projectRootPath = state.project?.stagingPath ?: state.project?.locationUriOrPath,
            onToggleSelectSkill = viewModel::toggleChatSkillSelection,
            onAttachSkill = viewModel::attachChatSkill,
            onRemoveSkill = viewModel::removeChatSkill,
            onToggleSkillAlwaysOn = viewModel::toggleSkillAlwaysOn,
            onToggleSelectMcp = viewModel::toggleChatMcpSelection,
            onAttachMcp = viewModel::attachChatMcp,
            onRemoveMcp = viewModel::removeChatMcp,
            onToggleMcpAlwaysOn = viewModel::toggleMcpAlwaysOn,
            externalPromptDraft = state.pendingPromptDraft,
            onConsumeExternalPromptDraft = viewModel::consumePendingPromptDraft,
            interruptedRecoveryPrompt = state.interruptedRecoveryPrompt,
            onResumeInterruptedTask = viewModel::resumeInterruptedTask,
            onDismissRecoveryBanner = viewModel::dismissRecoveryBanner,
            onRegenerateMessage = viewModel::regenerateAssistantMessage,
            onEditUserMessage = viewModel::editAndResendUserMessage,
            onOpenChangedFile = viewModel::openFile,
            onSendPrompt = viewModel::sendAgentPrompt,
            onCancelRun = viewModel::cancelAgentRun
        )
        WorkspacePane.EXPLORER -> ExplorerPane(state, viewModel, onImportFileClick, onExportProjectZipClick)
        WorkspacePane.EDITOR -> EditorPane(
            openTabs = state.openTabs,
            activeTab = state.activeTab,
            showDiffView = state.showDiffView,
            diffLines = state.activeDiffLines,
            pendingHunks = state.activePendingHunks,
            onAcceptHunk = viewModel::acceptDiffHunk,
            onRejectHunk = viewModel::rejectDiffHunk,
            onAcceptAllHunks = viewModel::acceptAllDiffHunks,
            onRejectAllHunks = viewModel::rejectAllDiffHunks,
            onSelectTab = viewModel::selectTab,
            onCloseTab = viewModel::closeTab,
            onUpdateContent = viewModel::updateActiveTabContent,
            onUndo = viewModel::undoActiveTab,
            onRedo = viewModel::redoActiveTab,
            onSave = viewModel::saveActiveTab,
            onToggleDiff = viewModel::toggleDiffView,
            onFindReplace = viewModel::findAndReplaceInActiveTab,
            onOpenExplorer = { viewModel.selectPane(WorkspacePane.EXPLORER) },
            onAskAiAboutFile = viewModel::askAiAboutFile
        )
        WorkspacePane.TERMINAL -> TerminalPane(
            lines = state.terminalLines,
            workingDir = state.terminalWorkingDir,
            projectRootPath = state.project?.stagingPath ?: state.project?.locationUriOrPath,
            projectName = state.project?.displayName,
            isRunning = state.isTerminalRunning,
            backgroundProcesses = state.backgroundProcesses,
            envVars = state.sessionEnvVars,
            verificationResults = state.runtimeVerificationResults,
            isVerifyingRuntimes = state.isVerifyingRuntimes,
            onRunCommand = viewModel::runTerminalCommand,
            onStopCommand = viewModel::stopTerminalCommand,
            onStopBackgroundProcess = viewModel::stopBackgroundProcess,
            onDismissBackgroundProcess = viewModel::dismissBackgroundProcess,
            onOpenDevServerInPreview = viewModel::openDevServerInPreview,
            onSetEnvVar = viewModel::setSessionEnvVar,
            onRemoveEnvVar = viewModel::removeSessionEnvVar,
            onRunRuntimeVerification = viewModel::runRuntimeVerification,
            onFixTerminalErrorWithAi = viewModel::fixTerminalErrors,
            onClear = viewModel::clearTerminal
        )
        WorkspacePane.GIT -> GitPane(
            projectName = state.project?.displayName ?: "my-project",
            status = state.gitStatus,
            branches = state.gitBranches,
            commits = state.gitCommits,
            diffText = state.gitDiffText,
            isBusy = state.isGitBusy,
            hasGitHubToken = state.hasGitHubToken,
            gitHubUsername = state.gitHubUsername,
            onRefresh = viewModel::refreshGit,
            onInit = viewModel::gitInit,
            onCommit = viewModel::gitCommitAll,
            onCommitAndPush = viewModel::gitCommitAndPush,
            onCreateBranch = viewModel::gitCreateBranch,
            onCheckoutBranch = viewModel::gitCheckoutBranch,
            onPull = viewModel::gitPull,
            onPush = viewModel::gitPush,
            onRevertCommit = viewModel::gitRevertCommit,
            onDiscardChanges = viewModel::gitDiscardChanges,
            onSetRemoteOrigin = viewModel::setGitRemoteOrigin,
            onCreateAndLinkGitHubRepo = viewModel::createAndLinkGitHubRepo,
            isGeneratingCommitMessage = state.isGeneratingCommitMessage,
            generatedCommitMessage = state.generatedCommitMessage,
            onGenerateCommitMessage = viewModel::generateAiCommitMessage,
            onConsumeGeneratedCommitMessage = viewModel::consumeGeneratedCommitMessage,
            onOpenSettings = onOpenSettings
        )
        WorkspacePane.PREVIEW -> PreviewPane(
            previewState = state.previewState,
            consoleLogs = state.previewConsoleLogs,
            activeDevServers = state.backgroundProcesses,
            workspaceMutationTick = state.workspaceMutationTick,
            onStart = viewModel::startPreview,
            onOpenDevServer = viewModel::openDevServerInPreview,
            onStop = viewModel::stopPreview,
            onConsoleLog = viewModel::appendPreviewConsole,
            onClearConsole = viewModel::clearPreviewConsole,
            onFixConsoleErrorsWithAi = viewModel::fixPreviewConsoleErrors,
            onInspectElementPicked = { prompt -> viewModel.stagePromptInChat(prompt, switchToChat = true) }
        )
    }
}

@Composable
private fun ExplorerPane(
    state: WorkspaceUiState,
    viewModel: WorkspaceViewModel,
    onImportFileClick: () -> Unit,
    onExportProjectZipClick: () -> Unit
) {
    val colors = FlightDeckTheme.colors
    val clipboard = LocalClipboardManager.current
    val projectId = state.project?.id
    var currentFolder by remember(projectId) { mutableStateOf("") }
    var addMenuOpen by remember { mutableStateOf(false) }
    var overflowMenuOpen by remember { mutableStateOf(false) }
    var showCreateFile by remember { mutableStateOf(false) }
    var showCreateFolder by remember { mutableStateOf(false) }
    var showSearchDialog by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<WorkspaceNode?>(null) }
    var deleteTarget by remember { mutableStateOf<WorkspaceNode?>(null) }

    BackHandler(enabled = state.activePane == WorkspacePane.EXPLORER && currentFolder.isNotEmpty()) {
        currentFolder = currentFolder.substringBeforeLast('/', "")
    }

    val isSearching = state.fileFilterQuery.trim().isNotEmpty()

    val childCounts = remember(state.nodes) {
        val counts = mutableMapOf<String, Int>()
        state.nodes.forEach { node ->
            val parent = node.relativePath.substringBeforeLast('/', "")
            if (parent.isNotEmpty()) {
                counts[parent] = (counts[parent] ?: 0) + 1
            }
        }
        counts
    }

    val displayedNodes = remember(state.nodes, state.fileFilterQuery, currentFolder) {
        val q = state.fileFilterQuery.trim()
        val list = if (q.isNotEmpty()) {
            state.nodes.filter { it.relativePath.contains(q, ignoreCase = true) }
        } else {
            state.nodes.filter { node ->
                val parent = node.relativePath.substringBeforeLast('/', "")
                parent == currentFolder
            }
        }
        list.sortedWith(compareByDescending<WorkspaceNode> { it.isDirectory }.thenBy { it.name.lowercase() })
    }

    val modifiedSet = state.gitStatus?.modified?.toSet().orEmpty()
    val untrackedSet = state.gitStatus?.untracked?.toSet().orEmpty()
    val projectRootName = state.project?.displayName ?: "Project"
    val breadcrumbs = remember(currentFolder) {
        if (currentFolder.isEmpty()) emptyList() else currentFolder.split('/')
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.canvas)
    ) {
        // Filter & Action Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.panel)
                .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            OutlinedTextField(
                value = state.fileFilterQuery,
                onValueChange = viewModel::updateFileFilter,
                placeholder = {
                    Text(
                        text = "Filter files",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textMuted
                    )
                },
                leadingIcon = {
                    Icon(
                        Icons.Filled.Search,
                        contentDescription = null,
                        tint = colors.textMuted,
                        modifier = Modifier.size(18.dp)
                    )
                },
                trailingIcon = {
                    if (isSearching) {
                        IconButton(onClick = { viewModel.updateFileFilter("") }) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = "Clear filter",
                                tint = colors.textMuted,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                },
                singleLine = true,
                shape = WorkspaceControlShape,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.amber,
                    unfocusedBorderColor = colors.hairline,
                    focusedContainerColor = colors.canvas,
                    unfocusedContainerColor = colors.canvas,
                    focusedTextColor = colors.textPrimary,
                    unfocusedTextColor = colors.textPrimary
                ),
                modifier = Modifier
                    .weight(1f)
                    .testTag("explorer_filter_input")
            )

            Box {
                IconAction(
                    icon = Icons.Filled.Add,
                    tooltip = "New file or folder",
                    onClick = { addMenuOpen = true },
                    modifier = Modifier.testTag("explorer_new_file_btn")
                )
                DropdownMenu(
                    expanded = addMenuOpen,
                    onDismissRequest = { addMenuOpen = false },
                    containerColor = colors.panelAlt
                ) {
                    DropdownMenuItem(
                        text = { Text("New file", color = colors.textPrimary) },
                        leadingIcon = { Icon(AppIcons.NoteAdd, contentDescription = null, tint = colors.textPrimary) },
                        onClick = { addMenuOpen = false; showCreateFile = true }
                    )
                    DropdownMenuItem(
                        text = { Text("New folder", color = colors.textPrimary) },
                        leadingIcon = { Icon(AppIcons.CreateNewFolder, contentDescription = null, tint = colors.textPrimary) },
                        onClick = { addMenuOpen = false; showCreateFolder = true }
                    )
                    DropdownMenuItem(
                        text = { Text("Import files", color = colors.textPrimary) },
                        leadingIcon = { Icon(AppIcons.UploadFile, contentDescription = null, tint = colors.textPrimary) },
                        onClick = { addMenuOpen = false; onImportFileClick() }
                    )
                }
            }

            Box {
                IconAction(
                    icon = Icons.Filled.MoreVert,
                    tooltip = "More file options",
                    onClick = { overflowMenuOpen = true }
                )
                DropdownMenu(
                    expanded = overflowMenuOpen,
                    onDismissRequest = { overflowMenuOpen = false },
                    containerColor = colors.panelAlt
                ) {
                    DropdownMenuItem(
                        text = { Text("Export project as zip", color = colors.textPrimary) },
                        leadingIcon = { Icon(AppIcons.FolderZip, contentDescription = null, tint = colors.textPrimary) },
                        onClick = { overflowMenuOpen = false; onExportProjectZipClick() },
                        modifier = Modifier.testTag("explorer_download_zip_btn")
                    )
                    DropdownMenuItem(
                        text = { Text("Search inside code", color = colors.textPrimary) },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = colors.textPrimary) },
                        onClick = { overflowMenuOpen = false; showSearchDialog = true }
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                if (state.showHiddenFiles) "Hide dot files" else "Show dot files",
                                color = colors.textPrimary
                            )
                        },
                        leadingIcon = {
                            Icon(
                                if (state.showHiddenFiles) AppIcons.VisibilityOff else AppIcons.Visibility,
                                contentDescription = null,
                                tint = colors.textPrimary
                            )
                        },
                        onClick = { overflowMenuOpen = false; viewModel.toggleHiddenFiles() }
                    )
                    if (state.project?.accessMode == WorkspaceFileSystem.ACCESS_SAF) {
                        DropdownMenuItem(
                            text = { Text("Sync to folder", color = colors.textPrimary) },
                            leadingIcon = { Icon(AppIcons.Sync, contentDescription = null, tint = colors.amber) },
                            onClick = { overflowMenuOpen = false; viewModel.syncSafStagingBack() }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Refresh", color = colors.textPrimary) },
                        leadingIcon = { Icon(Icons.Filled.Refresh, contentDescription = null, tint = colors.textPrimary) },
                        onClick = { overflowMenuOpen = false; viewModel.refreshFileTree() }
                    )
                }
            }
        }

        // Breadcrumb bar
        if (!isSearching) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.panel)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Chip(
                    label = projectRootName,
                    icon = AppIcons.FolderOpen,
                    variant = if (currentFolder.isEmpty()) ChipVariant.Selected else ChipVariant.Neutral,
                    onClick = { currentFolder = "" }
                )

                breadcrumbs.forEachIndexed { idx, segment ->
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = colors.textMuted,
                        modifier = Modifier.size(16.dp)
                    )
                    val targetPath = breadcrumbs.take(idx + 1).joinToString("/")
                    val isCurrent = idx == breadcrumbs.lastIndex
                    Chip(
                        label = segment,
                        variant = if (isCurrent) ChipVariant.Selected else ChipVariant.Neutral,
                        onClick = { currentFolder = targetPath }
                    )
                }
            }
            HorizontalDivider(color = colors.hairline, thickness = 1.dp)
        } else {
            HorizontalDivider(color = colors.hairline, thickness = 1.dp)
        }

        // Main File / Folder List
        if (state.isLoadingTree) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = colors.amber)
            }
        } else if (state.treeError != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                contentAlignment = Alignment.Center
            ) {
                EmptyState(
                    icon = AppIcons.Folder,
                    title = "Cannot open folder",
                    description = state.treeError,
                    actionLabel = "Retry",
                    onAction = viewModel::refreshFileTree
                )
            }
        } else if (displayedNodes.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(20.dp),
                contentAlignment = Alignment.Center
            ) {
                EmptyState(
                    icon = AppIcons.FolderOpen,
                    title = if (isSearching) "No matching files" else "Empty folder",
                    description = if (isSearching) {
                        "Try a different filter term."
                    } else {
                        "Create a new file or import files into this folder."
                    },
                    actionLabel = if (isSearching) "Clear filter" else "New file",
                    onAction = {
                        if (isSearching) viewModel.updateFileFilter("") else showCreateFile = true
                    }
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(displayedNodes, key = { it.relativePath }) { node ->
                    var menuOpen by remember { mutableStateOf(false) }
                    val gitBadge = when {
                        node.relativePath in modifiedSet -> "M"
                        node.relativePath in untrackedSet -> "U"
                        else -> null
                    }
                    val extLabel = remember(node.name, node.isDirectory) {
                        fileExtensionLabel(node.name, node.isDirectory)
                    }
                    val folderItemCount = if (node.isDirectory) childCounts[node.relativePath] ?: 0 else 0
                    val parentSubtitle = if (isSearching) {
                        node.relativePath.substringBeforeLast('/', "")
                    } else ""
                    val isSafLargeFile = state.project?.accessMode == WorkspaceFileSystem.ACCESS_SAF &&
                        !node.isDirectory &&
                        node.sizeBytes > WorkspaceFileSystem.DEFAULT_EAGER_MIRROR_LIMIT_BYTES
                    val isStagedLargeFile = node.relativePath in state.stagedLargeFiles
                    val isStagingThis = state.stagingFilePath == node.relativePath
                    val canStageForShell = isSafLargeFile &&
                        !isStagedLargeFile &&
                        node.sizeBytes <= WorkspaceFileSystem.MAX_STAGE_FILE_BYTES

                    Surface(
                        shape = WorkspaceControlShape,
                        color = colors.panel,
                        border = BorderStroke(1.dp, colors.hairline),
                        tonalElevation = 0.dp,
                        shadowElevation = 0.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(WorkspaceControlShape)
                            .clickable {
                                if (node.isDirectory) {
                                    currentFolder = node.relativePath
                                    if (isSearching) viewModel.updateFileFilter("")
                                } else {
                                    viewModel.openFile(node.relativePath)
                                }
                            }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)
                        ) {
                            if (node.isDirectory) {
                                Surface(
                                    shape = WorkspaceControlShape,
                                    color = colors.amberTint,
                                    border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.35f)),
                                    tonalElevation = 0.dp,
                                    shadowElevation = 0.dp,
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = AppIcons.Folder,
                                            contentDescription = null,
                                            tint = colors.amber,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            } else {
                                Surface(
                                    shape = WorkspaceControlShape,
                                    color = colors.panelAlt,
                                    border = BorderStroke(1.dp, colors.hairline),
                                    tonalElevation = 0.dp,
                                    shadowElevation = 0.dp,
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            text = extLabel,
                                            style = MonoMetaTextStyle,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.textMuted,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }

                            Spacer(Modifier.width(12.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = node.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val metaLine = when {
                                    isSearching && parentSubtitle.isNotEmpty() -> parentSubtitle
                                    node.isDirectory -> if (folderItemCount == 1) "1 item" else "$folderItemCount items"
                                    else -> formatFileSize(node.sizeBytes)
                                }
                                Text(
                                    text = metaLine,
                                    style = if (isSearching && parentSubtitle.isNotEmpty()) MonoMetaTextStyle else MaterialTheme.typography.labelSmall,
                                    color = colors.textMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (isSafLargeFile) {
                                    Spacer(Modifier.height(4.dp))
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (isStagedLargeFile) {
                                            Chip(
                                                label = "Staged for shell",
                                                variant = ChipVariant.Success
                                            )
                                        } else {
                                            Chip(
                                                label = if (isStagingThis) "Staging..." else "Large file, not synced",
                                                variant = ChipVariant.Caution,
                                                modifier = Modifier.testTag("saf_large_badge_${node.name}")
                                            )
                                            if (canStageForShell && !isStagingThis) {
                                                Chip(
                                                    label = "Stage for shell",
                                                    variant = ChipVariant.Selected,
                                                    onClick = { viewModel.stageLargeFileForShell(node.relativePath) },
                                                    modifier = Modifier.testTag("stage_for_shell_${node.name}")
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            if (gitBadge != null) {
                                Chip(
                                    label = gitBadge,
                                    variant = if (gitBadge == "M") ChipVariant.Caution else ChipVariant.Success,
                                    modifier = Modifier.padding(end = 4.dp)
                                )
                            }

                            if (node.isDirectory) {
                                Icon(
                                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = "Open folder",
                                    tint = colors.textMuted,
                                    modifier = Modifier.size(18.dp)
                                )
                            }

                            Box {
                                IconAction(
                                    icon = Icons.Filled.MoreVert,
                                    tooltip = "File actions",
                                    onClick = { menuOpen = true }
                                )
                                DropdownMenu(
                                    expanded = menuOpen,
                                    onDismissRequest = { menuOpen = false },
                                    containerColor = colors.panelAlt
                                ) {
                                    if (canStageForShell) {
                                        DropdownMenuItem(
                                            text = { Text("Stage for shell", color = colors.amber) },
                                            leadingIcon = { Icon(AppIcons.Sync, contentDescription = null, tint = colors.amber) },
                                            onClick = {
                                                menuOpen = false
                                                viewModel.stageLargeFileForShell(node.relativePath)
                                            }
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text("Copy path", color = colors.textPrimary) },
                                        leadingIcon = { Icon(AppIcons.ContentCopy, contentDescription = null, tint = colors.textPrimary) },
                                        onClick = {
                                            menuOpen = false
                                            clipboard.setText(AnnotatedString(node.relativePath))
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Rename", color = colors.textPrimary) },
                                        leadingIcon = { Icon(AppIcons.DriveFileRenameOutline, contentDescription = null, tint = colors.textPrimary) },
                                        onClick = {
                                            menuOpen = false
                                            renameTarget = node
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Delete", color = colors.error) },
                                        leadingIcon = { Icon(AppIcons.DeleteOutline, contentDescription = null, tint = colors.error) },
                                        onClick = {
                                            menuOpen = false
                                            deleteTarget = node
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateFile) {
        var nameInput by remember { mutableStateOf("") }
        val prefix = if (currentFolder.isEmpty()) "" else "$currentFolder/"
        AlertDialog(
            onDismissRequest = { showCreateFile = false },
            shape = WorkspaceSheetShape,
            containerColor = colors.panel,
            tonalElevation = 0.dp,
            title = { Text("New file", style = MaterialTheme.typography.titleLarge, color = colors.textPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (prefix.isNotEmpty()) {
                        Text(
                            text = "In $prefix",
                            style = MonoMetaTextStyle,
                            color = colors.amber
                        )
                    }
                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = { nameInput = it },
                        label = { Text("File name (e.g. app.ts)") },
                        textStyle = MonoMetaTextStyle,
                        singleLine = true,
                        shape = WorkspaceControlShape,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                PrimaryButton(
                    text = "Create",
                    enabled = nameInput.trim().removePrefix("/").isNotEmpty(),
                    onClick = {
                        val clean = nameInput.trim().removePrefix("/")
                        if (clean.isNotEmpty()) {
                            viewModel.createNewFile("$prefix$clean")
                            showCreateFile = false
                        }
                    }
                )
            },
            dismissButton = { SecondaryButton(text = "Cancel", onClick = { showCreateFile = false }) }
        )
    }

    if (showCreateFolder) {
        var nameInput by remember { mutableStateOf("") }
        val prefix = if (currentFolder.isEmpty()) "" else "$currentFolder/"
        AlertDialog(
            onDismissRequest = { showCreateFolder = false },
            shape = WorkspaceSheetShape,
            containerColor = colors.panel,
            tonalElevation = 0.dp,
            title = { Text("New folder", style = MaterialTheme.typography.titleLarge, color = colors.textPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (prefix.isNotEmpty()) {
                        Text(
                            text = "In $prefix",
                            style = MonoMetaTextStyle,
                            color = colors.amber
                        )
                    }
                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = { nameInput = it },
                        label = { Text("Folder name") },
                        textStyle = MonoMetaTextStyle,
                        singleLine = true,
                        shape = WorkspaceControlShape,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                PrimaryButton(
                    text = "Create",
                    enabled = nameInput.trim().removePrefix("/").isNotEmpty(),
                    onClick = {
                        val clean = nameInput.trim().removePrefix("/")
                        if (clean.isNotEmpty()) {
                            viewModel.createNewFolder("$prefix$clean")
                            showCreateFolder = false
                        }
                    }
                )
            },
            dismissButton = { SecondaryButton(text = "Cancel", onClick = { showCreateFolder = false }) }
        )
    }

    if (showSearchDialog) {
        var query by remember { mutableStateOf(state.contentSearchQuery) }
        AlertDialog(
            onDismissRequest = { showSearchDialog = false },
            shape = WorkspaceSheetShape,
            containerColor = colors.panel,
            tonalElevation = 0.dp,
            title = { Text("Search inside code", style = MaterialTheme.typography.titleLarge, color = colors.textPrimary) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            label = { Text("Query") },
                            textStyle = CodeTextStyle,
                            singleLine = true,
                            shape = WorkspaceControlShape,
                            modifier = Modifier.weight(1f)
                        )
                        PrimaryButton(
                            text = "Find",
                            onClick = { viewModel.runContentSearch(query) }
                        )
                    }
                    if (state.searchMatches.isEmpty() && state.contentSearchQuery.isNotBlank()) {
                        Text(
                            text = "No matches found.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textMuted
                        )
                    }
                    state.searchMatches.take(15).forEach { m ->
                        Panel(
                            elevated = true,
                            contentPadding = PaddingValues(12.dp),
                            onClick = {
                                showSearchDialog = false
                                viewModel.openFile(m.relativePath)
                            }
                        ) {
                            Text(
                                text = "${m.relativePath}:${m.lineNumber}",
                                style = MonoMetaTextStyle,
                                color = colors.amber,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = m.linePreview,
                                style = CodeTextStyle,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            },
            confirmButton = { SecondaryButton(text = "Close", onClick = { showSearchDialog = false }) }
        )
    }

    renameTarget?.let { node ->
        var newName by remember(node.relativePath) { mutableStateOf(node.name) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            shape = WorkspaceSheetShape,
            containerColor = colors.panel,
            tonalElevation = 0.dp,
            title = { Text("Rename", style = MaterialTheme.typography.titleLarge, color = colors.textPrimary) },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("New name") },
                    textStyle = MonoMetaTextStyle,
                    singleLine = true,
                    shape = WorkspaceControlShape,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                PrimaryButton(
                    text = "Rename",
                    enabled = newName.trim().isNotEmpty(),
                    onClick = {
                        viewModel.renameNode(node.relativePath, newName)
                        renameTarget = null
                    }
                )
            },
            dismissButton = { SecondaryButton(text = "Cancel", onClick = { renameTarget = null }) }
        )
    }

    deleteTarget?.let { node ->
        ConfirmDialog(
            title = "Delete '${node.name}'?",
            message = "This permanently removes '${node.relativePath}' from your project.",
            confirmLabel = "Delete",
            destructive = true,
            onConfirm = {
                viewModel.deleteNode(node.relativePath)
                deleteTarget = null
            },
            onDismiss = { deleteTarget = null }
        )
    }
}

private fun fileExtensionLabel(fileName: String, isDirectory: Boolean): String {
    if (isDirectory) return "dir"
    val ext = fileName.substringAfterLast('.', "").lowercase()
    return when (ext) {
        "kt", "kts" -> "kt"
        "java" -> "java"
        "js", "mjs", "cjs" -> "js"
        "ts" -> "ts"
        "tsx" -> "tsx"
        "jsx" -> "jsx"
        "html", "htm" -> "html"
        "css", "scss" -> "css"
        "json" -> "json"
        "py" -> "py"
        "xml" -> "xml"
        "md", "markdown" -> "md"
        "sh", "bash" -> "sh"
        "yaml", "yml", "toml" -> "cfg"
        "png", "jpg", "jpeg", "svg", "webp" -> "img"
        else -> ext.take(4).ifBlank { "file" }
    }
}

private fun formatFileSize(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> "${"%.1f".format(bytes / 1024.0)} KB"
    else -> "${"%.1f".format(bytes / (1024.0 * 1024.0))} MB"
}
