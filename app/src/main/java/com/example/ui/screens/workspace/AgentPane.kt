package com.example.ui.screens.workspace

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale
import org.json.JSONObject
import com.example.agent.AgentPlanStep
import com.example.agent.SubagentRunner
import com.example.agent.VerificationRunner
import com.example.agent.VerificationStatus
import com.example.ai.CostEstimator
import com.example.data.local.AgentMessageEntity
import com.example.data.local.McpServerEntity
import com.example.data.local.SkillEntity
import com.example.data.prefs.ModelPriceEntry
import com.example.ui.components.Chip
import com.example.ui.components.ChipVariant
import com.example.ui.components.MarkdownMessageContent
import com.example.ui.components.CodePilotMark
import com.example.ui.components.ConfirmDialog
import com.example.ui.components.ErrorBanner
import com.example.ui.components.IconAction
import com.example.ui.components.Panel
import com.example.ui.components.PrimaryButton
import com.example.ui.components.Toggle
import com.example.ui.icons.AppIcons
import com.example.ui.theme.CodeTextStyle
import com.example.ui.theme.FlightDeckRadii
import com.example.ui.theme.FlightDeckTheme
import com.example.ui.theme.MonoMetaTextStyle
import kotlinx.coroutines.delay
import org.json.JSONArray
import com.example.runtime.VoiceInputController
import com.example.runtime.VoiceInputState
import com.example.runtime.VoiceInputStateReducer

private val AgentControlShape = RoundedCornerShape(FlightDeckRadii.Control)
private val AgentSheetShape = RoundedCornerShape(FlightDeckRadii.Sheet)

@Composable
fun AgentPane(
    messages: List<AgentMessageEntity>,
    isRunning: Boolean,
    agentStatusText: String = "",
    agentStartedAtMs: Long = 0L,
    streamingText: String = "",
    planSteps: List<AgentPlanStep> = emptyList(),
    hasCheckpoints: Boolean,
    latestCheckpointSummary: String? = null,
    sessionPromptTokens: Long = 0L,
    sessionCachedTokens: Long = 0L,
    sessionOutputTokens: Long = 0L,
    sessionModelId: String = "",
    sessionSubagentPromptTokens: Long = 0L,
    sessionSubagentCachedTokens: Long = 0L,
    sessionSubagentOutputTokens: Long = 0L,
    sessionSubagentModelId: String = "",
    modelPriceTable: Map<String, ModelPriceEntry> = emptyMap(),
    taskTokenBudget: Int = 0,
    onOpenSettings: () -> Unit = {},
    pendingAttachments: List<String>,
    availableSkills: List<SkillEntity> = emptyList(),
    selectedSkillIds: List<String> = emptyList(),
    availableMcpServers: List<McpServerEntity> = emptyList(),
    selectedMcpIds: List<String> = emptyList(),
    onNewSession: () -> Unit,
    onUndoLastEdit: () -> Unit,
    onAddPhotosClick: () -> Unit,
    onCaptureCameraClick: () -> Unit = {},
    onAddFilesClick: () -> Unit,
    onRemoveAttachment: (String) -> Unit,
    projectRootPath: String? = null,
    onToggleSelectSkill: (String) -> Unit = {},
    onAttachSkill: (String) -> Unit = {},
    onRemoveSkill: (String) -> Unit = {},
    onToggleSkillAlwaysOn: (String, Boolean) -> Unit = { _, _ -> },
    onToggleSelectMcp: (String) -> Unit = {},
    onAttachMcp: (String) -> Unit = {},
    onRemoveMcp: (String) -> Unit = {},
    onToggleMcpAlwaysOn: (String, Boolean) -> Unit = { _, _ -> },
    externalPromptDraft: String? = null,
    onConsumeExternalPromptDraft: () -> Unit = {},
    interruptedRecoveryPrompt: String? = null,
    onResumeInterruptedTask: () -> Unit = {},
    onDismissRecoveryBanner: () -> Unit = {},
    onRegenerateMessage: (String) -> Unit = {},
    onEditUserMessage: (String) -> Unit = {},
    onOpenChangedFile: (String) -> Unit = {},
    onSendPrompt: (String) -> Unit,
    onCancelRun: () -> Unit
) {
    val colors = FlightDeckTheme.colors
    val haptic = LocalHapticFeedback.current
    val context = LocalContext.current
    var promptDraft by remember { mutableStateOf("") }
    var voiceBaseDraft by remember { mutableStateOf("") }
    var attachMenuOpen by remember { mutableStateOf(false) }
    var visionMenuOpen by remember { mutableStateOf(false) }
    var showSkillsPicker by remember { mutableStateOf(false) }
    var showMcpPicker by remember { mutableStateOf(false) }
    var planExpanded by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    LaunchedEffect(externalPromptDraft) {
        if (!externalPromptDraft.isNullOrBlank()) {
            promptDraft = externalPromptDraft
            onConsumeExternalPromptDraft()
        }
    }

    val voiceController = remember(context) {
        VoiceInputController(
            context = context,
            onPartialResult = { partial ->
                promptDraft = VoiceInputStateReducer.mergeTranscript(voiceBaseDraft, partial)
            },
            onFinalResult = { spoken ->
                promptDraft = VoiceInputStateReducer.mergeTranscript(voiceBaseDraft, spoken)
                voiceBaseDraft = promptDraft
            }
        )
    }
    val voiceState by voiceController.state.collectAsState()
    var activeVoiceLocale by remember { mutableStateOf(voiceController.activeLocaleTag) }

    DisposableEffect(voiceController) {
        onDispose { voiceController.destroy() }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            voiceBaseDraft = promptDraft
            voiceController.startListening(activeVoiceLocale)
        } else {
            Toast.makeText(
                context,
                "Microphone permission is required for voice-to-code.",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    val orderedSkills = remember(availableSkills) {
        availableSkills.sortedWith(compareBy<SkillEntity>({ it.sourceLabel == "Built-in" }, { it.name.lowercase() }))
    }
    val selectedSkills = remember(availableSkills, selectedSkillIds) {
        availableSkills.filter { it.id in selectedSkillIds }
    }
    val orderedMcps = remember(availableMcpServers) {
        availableMcpServers.sortedBy { it.name.lowercase() }
    }
    val selectedMcps = remember(availableMcpServers, selectedMcpIds) {
        availableMcpServers.filter { it.id in selectedMcpIds }
    }

    val trailingTokenInfo = remember(promptDraft) {
        if (promptDraft.isEmpty() || promptDraft.last().isWhitespace()) null
        else {
            val splitIdx = promptDraft.indexOfLast { it.isWhitespace() }
            val startIdx = splitIdx + 1
            val token = promptDraft.substring(startIdx)
            if (token.startsWith("/") || token.startsWith("@")) startIdx to token else null
        }
    }

    val slashMatches = remember(trailingTokenInfo, orderedSkills) {
        val info = trailingTokenInfo ?: return@remember emptyList()
        if (!info.second.startsWith("/")) return@remember emptyList()
        val query = info.second.substring(1).lowercase()
        orderedSkills.filter { skill ->
            query.isEmpty() ||
                skill.name.lowercase().contains(query) ||
                skill.description.lowercase().contains(query)
        }.take(6)
    }

    val isTypingAtTrigger = trailingTokenInfo?.second?.startsWith("@") == true
    val atMcpMatches = remember(trailingTokenInfo, orderedMcps) {
        val info = trailingTokenInfo ?: return@remember emptyList()
        if (!info.second.startsWith("@")) return@remember emptyList()
        val query = info.second.substring(1).lowercase()
        orderedMcps.filter { srv ->
            query.isEmpty() ||
                srv.name.lowercase().contains(query) ||
                srv.endpointOrCommand.lowercase().contains(query)
        }.take(6)
    }

    fun stripTrailingTriggerToken(text: String): String {
        val info = trailingTokenInfo ?: return text
        return text.substring(0, info.first)
    }

    var elapsedSeconds by remember { mutableLongStateOf(0L) }
    LaunchedEffect(isRunning, agentStartedAtMs) {
        if (!isRunning) {
            elapsedSeconds = 0L
            return@LaunchedEffect
        }
        val base = if (agentStartedAtMs > 0L) agentStartedAtMs else System.currentTimeMillis()
        while (isRunning) {
            elapsedSeconds = ((System.currentTimeMillis() - base) / 1000L).coerceAtLeast(0L)
            delay(1000L)
        }
    }

    val visibleMessages = remember(messages) {
        messages.filterNot { it.role == "ASSISTANT" && it.content.isBlank() && !it.toolCallsJson.isNullOrBlank() }
    }
    val turnChangedFiles = remember(messages) {
        extractTurnChangedFiles(messages)
    }
    val followUpSuggestions = remember(visibleMessages, turnChangedFiles) {
        deriveFollowUpSuggestions(visibleMessages, turnChangedFiles)
    }

    LaunchedEffect(visibleMessages.size, isRunning, streamingText.length / 80) {
        val extra = (if (isRunning && streamingText.isNotBlank()) 1 else 0) +
            (if (isRunning) 1 else 0) +
            (if (!isRunning && turnChangedFiles.isNotEmpty()) 1 else 0) +
            (if (!isRunning && followUpSuggestions.isNotEmpty()) 1 else 0)
        val total = visibleMessages.size + extra
        if (total > 0) {
            runCatching { listState.animateScrollToItem(total - 1) }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.canvas)
    ) {
        // Per-chat Token Usage, Prompt Cache Hit, Subagent Extra Cost & Estimated Cost Bar (Steps 3 & 5)
        val subagentTotalTokens = sessionSubagentPromptTokens + sessionSubagentOutputTokens
        if (sessionPromptTokens > 0L || sessionOutputTokens > 0L || subagentTotalTokens > 0L || taskTokenBudget > 0) {
            val cachePct = CostEstimator.cacheHitPercent(sessionPromptTokens, sessionCachedTokens)
            val mainEstimatedUsd = CostEstimator.estimateCostUsd(
                modelId = sessionModelId,
                promptTokens = sessionPromptTokens,
                cachedTokens = sessionCachedTokens,
                outputTokens = sessionOutputTokens,
                priceTable = modelPriceTable
            )
            val resolvedSubModel = sessionSubagentModelId.ifBlank { sessionModelId }
            val subagentEstimatedUsd = if (subagentTotalTokens > 0L) {
                CostEstimator.estimateCostUsd(
                    modelId = resolvedSubModel,
                    promptTokens = sessionSubagentPromptTokens,
                    cachedTokens = sessionSubagentCachedTokens,
                    outputTokens = sessionSubagentOutputTokens,
                    priceTable = modelPriceTable
                )
            } else {
                null
            }
            val totalEstimatedUsd = when {
                mainEstimatedUsd != null && subagentEstimatedUsd != null -> mainEstimatedUsd + subagentEstimatedUsd
                mainEstimatedUsd != null -> mainEstimatedUsd
                else -> subagentEstimatedUsd
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.panelAlt)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 5.dp)
                    .testTag("chat_usage_cost_bar"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "In ${CostEstimator.formatTokensCompact(sessionPromptTokens)}",
                    style = MonoMetaTextStyle,
                    color = colors.textMuted,
                    maxLines = 1
                )
                Text(
                    text = if (sessionCachedTokens > 0L) {
                        "Cached ${CostEstimator.formatTokensCompact(sessionCachedTokens)} ($cachePct%)"
                    } else {
                        "Cached 0"
                    },
                    style = MonoMetaTextStyle,
                    color = if (sessionCachedTokens > 0L) colors.success else colors.textMuted,
                    maxLines = 1
                )
                Text(
                    text = "Out ${CostEstimator.formatTokensCompact(sessionOutputTokens)}",
                    style = MonoMetaTextStyle,
                    color = colors.textMuted,
                    maxLines = 1
                )
                if (subagentTotalTokens > 0L) {
                    val subCostNote = subagentEstimatedUsd?.let { " (+${CostEstimator.formatUsd(it)})" }.orEmpty()
                    Text(
                        text = "Subagents +${CostEstimator.formatTokensCompact(subagentTotalTokens)}$subCostNote",
                        style = MonoMetaTextStyle,
                        color = colors.caution,
                        maxLines = 1,
                        modifier = Modifier.testTag("chat_subagent_cost_text")
                    )
                }
                if (totalEstimatedUsd != null) {
                    Text(
                        text = "Est ${CostEstimator.formatUsd(totalEstimatedUsd)}",
                        style = MonoMetaTextStyle,
                        color = colors.amber,
                        maxLines = 1,
                        modifier = Modifier.testTag("chat_estimated_cost_text")
                    )
                }
                if (taskTokenBudget > 0) {
                    Text(
                        text = "Cap ${CostEstimator.formatTokensCompact(taskTokenBudget.toLong())}/task",
                        style = MonoMetaTextStyle,
                        color = colors.textMuted,
                        maxLines = 1
                    )
                }
            }
            HorizontalDivider(color = colors.hairline, thickness = 1.dp)
        }

        // Live Task Plan Banner
        if (planSteps.isNotEmpty()) {
            val doneCount = planSteps.count { it.status == "completed" }
            val totalCount = planSteps.size
            val allDone = doneCount == totalCount
            val activeStep = planSteps.firstOrNull { it.status == "in_progress" }
                ?: planSteps.firstOrNull { it.status == "pending" }
            Surface(
                color = colors.panel,
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { planExpanded = !planExpanded }
                    .testTag("agent_plan_banner")
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Chip(
                            label = "$doneCount/$totalCount",
                            variant = if (allDone) ChipVariant.Success else ChipVariant.Selected
                        )
                        Text(
                            text = activeStep?.title ?: "All planned steps completed",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = if (planExpanded) AppIcons.ExpandLess else AppIcons.ExpandMore,
                            contentDescription = if (planExpanded) "Collapse plan" else "Expand plan",
                            tint = colors.textMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { doneCount.toFloat() / totalCount.coerceAtLeast(1) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(2.dp)),
                        color = if (allDone) colors.success else colors.amber,
                        trackColor = colors.hairline
                    )
                    if (planExpanded) {
                        Spacer(Modifier.height(10.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            planSteps.forEach { step ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    when (step.status) {
                                        "completed" -> Icon(
                                            Icons.Filled.CheckCircle,
                                            contentDescription = "Completed",
                                            tint = colors.success,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        "in_progress" -> CircularProgressIndicator(
                                            modifier = Modifier.size(14.dp),
                                            strokeWidth = 1.8.dp,
                                            color = colors.amber
                                        )
                                        else -> Icon(
                                            AppIcons.RadioButtonUnchecked,
                                            contentDescription = "Pending",
                                            tint = colors.textMuted,
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                    Text(
                                        text = step.title,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (step.status == "in_progress") colors.textPrimary else colors.textMuted,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
            HorizontalDivider(color = colors.hairline, thickness = 1.dp)
        }

        // Chat Stream
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (visibleMessages.isEmpty() && !(isRunning && streamingText.isNotBlank())) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 56.dp, horizontal = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CodePilotMark(size = 48.dp, contentDescription = null)
                        Text(
                            text = "Ready to build",
                            style = MaterialTheme.typography.titleLarge,
                            color = colors.textPrimary
                        )
                        Text(
                            text = "Describe a feature or bug fix. Type @ for MCP servers, / for skills, or tap + to attach files.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textMuted,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                items(visibleMessages, key = { it.id }) { msg ->
                    FlightDeckChatMessage(
                        msg = msg,
                        modelPriceTable = modelPriceTable,
                        actionsEnabled = !isRunning,
                        onRegenerate = { onRegenerateMessage(msg.id) },
                        onEditUser = { onEditUserMessage(msg.id) }
                    )
                }

                if (!isRunning && turnChangedFiles.isNotEmpty()) {
                    item(key = "turn_changed_files_summary") {
                        ChangedFilesSummaryCard(
                            files = turnChangedFiles,
                            onOpenFile = onOpenChangedFile
                        )
                    }
                }

                if (!isRunning && followUpSuggestions.isNotEmpty()) {
                    item(key = "smart_followup_chips") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(top = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            followUpSuggestions.forEachIndexed { idx, suggestion ->
                                Chip(
                                    label = suggestion,
                                    icon = AppIcons.AutoAwesome,
                                    variant = ChipVariant.Neutral,
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onSendPrompt(suggestion)
                                    },
                                    modifier = Modifier.testTag("chat_followup_chip_$idx")
                                )
                            }
                        }
                    }
                }
            }

            if (isRunning && streamingText.isNotBlank()) {
                item(key = "live_streaming_bubble") {
                    Panel(
                        borderColor = colors.amber.copy(alpha = 0.6f),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("agent_streaming_bubble")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(colors.amber)
                            )
                            Text(
                                text = "Live response",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.amber
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        MarkdownMessageContent(
                            markdown = streamingText,
                            isStreaming = true
                        )
                    }
                }
            }

            if (isRunning) {
                item(key = "agent_running_status") {
                    val mins = elapsedSeconds / 60
                    val secs = elapsedSeconds % 60
                    val timeLabel = "%d:%02d".format(mins, secs)
                    val phase = deriveAgentStatusPhase(
                        isRunning = true,
                        statusText = agentStatusText,
                        streamingText = streamingText,
                        planSteps = planSteps,
                        hasCompletedOutput = false
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = colors.amber
                        )
                        Text(
                            text = agentStatusText.ifBlank { phase.label },
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = timeLabel,
                            style = MonoMetaTextStyle,
                            color = colors.textMuted
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = colors.hairline, thickness = 1.dp)

        // "@" MCP Server suggestions
        if (isTypingAtTrigger) {
            Surface(
                color = colors.panel,
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(
                        text = "Tap an MCP server to attach",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textMuted,
                        modifier = Modifier.padding(bottom = 6.dp)
                    )
                    if (atMcpMatches.isEmpty()) {
                        Text(
                            text = if (orderedMcps.isEmpty()) {
                                "No MCP servers saved yet. Add one in Tools."
                            } else {
                                "No matching MCP server found."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textMuted,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp)
                        )
                    } else {
                        atMcpMatches.forEach { server ->
                            val toolCount = runCatching { JSONArray(server.discoveredToolsJson).length() }.getOrDefault(0)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(AgentControlShape)
                                    .clickable {
                                        onAttachMcp(server.id)
                                        promptDraft = stripTrailingTriggerToken(promptDraft)
                                    }
                                    .padding(horizontal = 8.dp, vertical = 8.dp)
                                    .testTag("at_mcp_suggestion_${server.id}"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    AppIcons.Hub,
                                    contentDescription = null,
                                    tint = colors.amber,
                                    modifier = Modifier.size(16.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "@${server.name}",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${formatMcpStatusLabel(server.status)} · $toolCount tools · ${server.endpointOrCommand}",
                                        style = MonoMetaTextStyle,
                                        color = colors.textMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
            HorizontalDivider(color = colors.hairline, thickness = 1.dp)
        }

        // "/" Skill suggestions
        if (slashMatches.isNotEmpty()) {
            Surface(
                color = colors.panel,
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(
                        text = "Tap a skill to attach",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textMuted,
                        modifier = Modifier.padding(bottom = 6.dp)
                    )
                    slashMatches.forEach { skill ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(AgentControlShape)
                                .clickable {
                                    onAttachSkill(skill.id)
                                    promptDraft = stripTrailingTriggerToken(promptDraft)
                                }
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                AppIcons.Bolt,
                                contentDescription = null,
                                tint = colors.amber,
                                modifier = Modifier.size(16.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = skill.name,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (skill.description.isNotBlank()) {
                                    Text(
                                        text = skill.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
            HorizontalDivider(color = colors.hairline, thickness = 1.dp)
        }

        // Pending Selected MCPs + Skills + File Attachments + Vision Thumbnail Strip
        val imageAttachments = remember(pendingAttachments) {
            pendingAttachments.filter { isVisionImagePath(it) }
        }
        val nonImageAttachments = remember(pendingAttachments) {
            pendingAttachments.filterNot { isVisionImagePath(it) }
        }
        if (imageAttachments.isNotEmpty()) {
            VisionAttachmentStrip(
                imagePaths = imageAttachments,
                projectRootPath = projectRootPath,
                onRemoveImage = onRemoveAttachment,
                onSelectQuickPrompt = { quickText ->
                    promptDraft = quickText
                }
            )
        }
        if (selectedMcps.isNotEmpty() || selectedSkills.isNotEmpty() || nonImageAttachments.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.panel)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                selectedMcps.forEach { server ->
                    RemovableAttachmentChip(
                        label = "@${server.name}",
                        icon = AppIcons.Hub,
                        accent = true,
                        removeDescription = "Remove MCP",
                        onRemove = { onRemoveMcp(server.id) }
                    )
                }
                selectedSkills.forEach { skill ->
                    RemovableAttachmentChip(
                        label = skill.name,
                        icon = AppIcons.Bolt,
                        accent = true,
                        removeDescription = "Remove skill",
                        onRemove = { onRemoveSkill(skill.id) }
                    )
                }
                nonImageAttachments.forEach { relPath ->
                    RemovableAttachmentChip(
                        label = relPath.substringAfterLast('/'),
                        icon = AppIcons.AttachFile,
                        accent = false,
                        removeDescription = "Remove attachment",
                        onRemove = { onRemoveAttachment(relPath) }
                    )
                }
            }
        }

        // WorkManager Interruption Recovery Banner
        if (!isRunning && !interruptedRecoveryPrompt.isNullOrBlank()) {
            Surface(
                color = colors.cautionTint,
                border = BorderStroke(1.dp, colors.cautionOutline),
                shape = AgentControlShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .testTag("resume_interrupted_banner")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Task interrupted by OS",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.caution
                        )
                        Text(
                            text = interruptedRecoveryPrompt,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Surface(
                        onClick = onResumeInterruptedTask,
                        shape = RoundedCornerShape(999.dp),
                        color = colors.amber,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 40.dp)
                            .testTag("resume_interrupted_btn")
                    ) {
                        Text(
                            text = "Resume",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onAmber,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                        )
                    }
                    IconButton(
                        onClick = onDismissRecoveryBanner,
                        modifier = Modifier.testTag("dismiss_interrupted_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Dismiss interrupted task notice",
                            tint = colors.textMuted,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        // Live Voice-to-Code waveform & partial transcript bar
        VoiceListeningBar(
            voiceState = voiceState,
            activeLocaleTag = activeVoiceLocale,
            onCycleLocale = {
                activeVoiceLocale = voiceController.cycleLocale()
                if (voiceState is VoiceInputState.Listening || voiceState is VoiceInputState.Partial) {
                    voiceBaseDraft = promptDraft
                    voiceController.startListening(activeVoiceLocale)
                }
            },
            onStop = { voiceController.stopListening() },
            onDismissError = { voiceController.dismissError() }
        )

        // Prompt Composer
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.panel)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = promptDraft,
                onValueChange = { promptDraft = it },
                placeholder = {
                    Text(
                        text = "Ask anything · / skills · @ mcp",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                leadingIcon = {
                    Box {
                        IconButton(
                            onClick = { attachMenuOpen = true },
                            modifier = Modifier.testTag("chat_add_attachment_btn")
                        ) {
                            Icon(
                                Icons.Filled.Add,
                                contentDescription = "Add files, photos, or skills",
                                tint = colors.textPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        DropdownMenu(
                            expanded = attachMenuOpen,
                            onDismissRequest = { attachMenuOpen = false },
                            containerColor = colors.panelAlt
                        ) {
                            DropdownMenuItem(
                                text = { Text("Use MCP (@)", color = colors.textPrimary) },
                                leadingIcon = { Icon(AppIcons.Hub, contentDescription = null, tint = colors.textPrimary) },
                                onClick = {
                                    attachMenuOpen = false
                                    showMcpPicker = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Use skill (/)", color = colors.textPrimary) },
                                leadingIcon = { Icon(AppIcons.Bolt, contentDescription = null, tint = colors.textPrimary) },
                                onClick = {
                                    attachMenuOpen = false
                                    showSkillsPicker = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Add photos", color = colors.textPrimary) },
                                leadingIcon = { Icon(AppIcons.PhotoLibrary, contentDescription = null, tint = colors.textPrimary) },
                                onClick = {
                                    attachMenuOpen = false
                                    onAddPhotosClick()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Add files", color = colors.textPrimary) },
                                leadingIcon = { Icon(AppIcons.AttachFile, contentDescription = null, tint = colors.textPrimary) },
                                onClick = {
                                    attachMenuOpen = false
                                    onAddFilesClick()
                                }
                            )
                        }
                    }
                },
                trailingIcon = {
                    if (!isRunning) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // Direct Vision-to-Code button (Gallery + Camera)
                            Box {
                                IconButton(
                                    onClick = { visionMenuOpen = true },
                                    modifier = Modifier.testTag("chat_vision_attach_btn")
                                ) {
                                    Icon(
                                        imageVector = AppIcons.PhotoLibrary,
                                        contentDescription = "Attach screenshot or take photo",
                                        tint = if (imageAttachments.isNotEmpty()) colors.amber else colors.textMuted,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                DropdownMenu(
                                    expanded = visionMenuOpen,
                                    onDismissRequest = { visionMenuOpen = false },
                                    containerColor = colors.panelAlt
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Choose from Gallery", color = colors.textPrimary) },
                                        leadingIcon = { Icon(AppIcons.PhotoLibrary, contentDescription = null, tint = colors.textPrimary) },
                                        onClick = {
                                            visionMenuOpen = false
                                            onAddPhotosClick()
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Take Photo", color = colors.textPrimary) },
                                        leadingIcon = { Icon(AppIcons.AutoAwesome, contentDescription = null, tint = colors.amber) },
                                        onClick = {
                                            visionMenuOpen = false
                                            onCaptureCameraClick()
                                        }
                                    )
                                }
                            }
                            val isListening = voiceState is VoiceInputState.Listening ||
                                voiceState is VoiceInputState.Partial
                            IconButton(
                                onClick = {
                                    if (isListening) {
                                        voiceController.stopListening()
                                    } else {
                                        val granted = ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.RECORD_AUDIO
                                        ) == PackageManager.PERMISSION_GRANTED
                                        if (granted) {
                                            voiceBaseDraft = promptDraft
                                            voiceController.startListening(activeVoiceLocale)
                                        } else {
                                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        }
                                    }
                                },
                                modifier = Modifier.testTag("chat_voice_input_btn")
                            ) {
                                Icon(
                                    imageVector = AppIcons.Mic,
                                    contentDescription = if (isListening) "Stop voice input" else "Voice input",
                                    tint = if (isListening) colors.amber else colors.textMuted,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                },
                maxLines = 4,
                shape = AgentControlShape,
                colors = OutlinedTextFieldDefaults.colors(
                    unfocusedBorderColor = colors.hairline,
                    focusedBorderColor = colors.amber,
                    unfocusedContainerColor = colors.canvas,
                    focusedContainerColor = colors.canvas,
                    focusedTextColor = colors.textPrimary,
                    unfocusedTextColor = colors.textPrimary
                ),
                modifier = Modifier
                    .weight(1f)
                    .testTag("agent_prompt_input")
            )

            if (isRunning) {
                Surface(
                    shape = AgentControlShape,
                    color = colors.error,
                    tonalElevation = 0.dp,
                    shadowElevation = 0.dp,
                    modifier = Modifier.size(48.dp)
                ) {
                    IconButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onCancelRun()
                        },
                        modifier = Modifier.testTag("agent_stop_btn")
                    ) {
                        Icon(AppIcons.Stop, contentDescription = "Stop agent", tint = colors.onError)
                    }
                }
            } else {
                val canSend = promptDraft.isNotBlank() ||
                    pendingAttachments.isNotEmpty() ||
                    selectedSkills.isNotEmpty() ||
                    selectedMcps.isNotEmpty()
                Surface(
                    shape = AgentControlShape,
                    color = if (canSend) colors.amber else colors.panelAlt,
                    border = if (canSend) null else BorderStroke(1.dp, colors.hairline),
                    tonalElevation = 0.dp,
                    shadowElevation = 0.dp,
                    modifier = Modifier.size(48.dp)
                ) {
                    IconButton(
                        onClick = {
                            val toSend = promptDraft.trim()
                            if (toSend.isNotEmpty() || pendingAttachments.isNotEmpty() || selectedSkills.isNotEmpty() || selectedMcps.isNotEmpty()) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                promptDraft = ""
                                onSendPrompt(toSend)
                            }
                        },
                        enabled = canSend,
                        modifier = Modifier.testTag("agent_send_btn")
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.Send,
                            contentDescription = "Send prompt",
                            tint = if (canSend) colors.onAmber else colors.textMuted
                        )
                    }
                }
            }
        }
    }

    if (showSkillsPicker) {
        AlertDialog(
            onDismissRequest = { showSkillsPicker = false },
            shape = AgentSheetShape,
            containerColor = colors.panel,
            tonalElevation = 0.dp,
            title = { Text("Skills", style = MaterialTheme.typography.titleLarge, color = colors.textPrimary) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Tap a skill to attach it to your next message, or toggle Auto to keep it active.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted
                    )
                    if (orderedSkills.isEmpty()) {
                        Text(
                            text = "No skills saved yet. Add a skill in Tools first.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textMuted,
                            modifier = Modifier.padding(vertical = 12.dp)
                        )
                    } else {
                        orderedSkills.forEach { skill ->
                            val isSelected = skill.id in selectedSkillIds
                            Surface(
                                shape = AgentControlShape,
                                color = if (isSelected) colors.amberTint else colors.panelAlt,
                                border = BorderStroke(1.dp, if (isSelected) colors.amber else colors.hairline),
                                tonalElevation = 0.dp,
                                shadowElevation = 0.dp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(AgentControlShape)
                                    .clickable { onToggleSelectSkill(skill.id) }
                                    .testTag("chat_skill_item_${skill.id}")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = if (isSelected) Icons.Filled.Check else AppIcons.Bolt,
                                        contentDescription = null,
                                        tint = if (isSelected) colors.onAmberTint else colors.textMuted,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = skill.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = colors.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (skill.description.isNotBlank()) {
                                            Text(
                                                text = skill.description,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colors.textMuted,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Text(
                                            text = when {
                                                isSelected -> "Attached to next message"
                                                skill.isEnabled -> "Auto-active"
                                                else -> "Tap to attach"
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = when {
                                                isSelected -> colors.onAmberTint
                                                skill.isEnabled -> colors.success
                                                else -> colors.textMuted
                                            }
                                        )
                                    }
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(
                                            text = "Auto",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.textMuted
                                        )
                                        Toggle(
                                            checked = skill.isEnabled,
                                            onCheckedChange = { onToggleSkillAlwaysOn(skill.id, it) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { PrimaryButton(text = "Done", onClick = { showSkillsPicker = false }) }
        )
    }

    if (showMcpPicker) {
        AlertDialog(
            onDismissRequest = { showMcpPicker = false },
            shape = AgentSheetShape,
            containerColor = colors.panel,
            tonalElevation = 0.dp,
            title = { Text("MCP servers", style = MaterialTheme.typography.titleLarge, color = colors.textPrimary) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Tap an MCP server to attach it to your next message (or type @), or toggle Auto to keep it active.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted
                    )
                    if (orderedMcps.isEmpty()) {
                        Text(
                            text = "No MCP servers added yet. Add one in Tools first.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textMuted,
                            modifier = Modifier.padding(vertical = 12.dp)
                        )
                    } else {
                        orderedMcps.forEach { server ->
                            val isSelected = server.id in selectedMcpIds
                            val toolCount = runCatching { JSONArray(server.discoveredToolsJson).length() }.getOrDefault(0)
                            Surface(
                                shape = AgentControlShape,
                                color = if (isSelected) colors.amberTint else colors.panelAlt,
                                border = BorderStroke(1.dp, if (isSelected) colors.amber else colors.hairline),
                                tonalElevation = 0.dp,
                                shadowElevation = 0.dp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(AgentControlShape)
                                    .clickable { onToggleSelectMcp(server.id) }
                                    .testTag("chat_mcp_item_${server.id}")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = if (isSelected) Icons.Filled.Check else AppIcons.Hub,
                                        contentDescription = null,
                                        tint = if (isSelected) colors.onAmberTint else colors.textMuted,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "@${server.name}",
                                            style = MaterialTheme.typography.titleSmall,
                                            color = colors.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${formatMcpStatusLabel(server.status)} · $toolCount tools",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.textMuted,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = when {
                                                isSelected -> "Attached to next message"
                                                server.isEnabled -> "Auto-active"
                                                else -> "Tap to attach"
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = when {
                                                isSelected -> colors.onAmberTint
                                                server.isEnabled -> colors.success
                                                else -> colors.textMuted
                                            }
                                        )
                                    }
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(
                                            text = "Auto",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.textMuted
                                        )
                                        Toggle(
                                            checked = server.isEnabled,
                                            onCheckedChange = { onToggleMcpAlwaysOn(server.id, it) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { PrimaryButton(text = "Done", onClick = { showMcpPicker = false }) }
        )
    }
}

enum class AgentStatusPhase(val label: String) {
    IDLE("Idle"),
    PLANNING("Planning"),
    WRITING_FILES("Writing files"),
    RUNNING("Running"),
    DONE("Done")
}

internal fun deriveAgentStatusPhase(
    isRunning: Boolean,
    statusText: String,
    streamingText: String,
    planSteps: List<AgentPlanStep>,
    hasCompletedOutput: Boolean
): AgentStatusPhase {
    if (!isRunning) {
        val allPlanDone = planSteps.isNotEmpty() && planSteps.all { it.status == "completed" }
        return if (hasCompletedOutput || allPlanDone) AgentStatusPhase.DONE else AgentStatusPhase.IDLE
    }
    val lower = statusText.lowercase()
    return when {
        lower.contains("plan") ||
            lower.contains("think") ||
            lower.contains("analyz") -> AgentStatusPhase.PLANNING

        lower.contains("write") ||
            lower.contains("writing") ||
            lower.contains("edit") ||
            lower.contains("patch") ||
            lower.contains("create") ||
            lower.contains("saving") ||
            lower.contains("apply") -> AgentStatusPhase.WRITING_FILES

        lower.contains("run") ||
            lower.contains("exec") ||
            lower.contains("shell") ||
            lower.contains("command") ||
            lower.contains("npm") ||
            lower.contains("node") ||
            lower.contains("python") ||
            lower.contains("git") ||
            lower.contains("test") ||
            lower.contains("build") ||
            lower.contains("mcp") ||
            lower.contains("tool") -> AgentStatusPhase.RUNNING

        lower.contains("inspect") ||
            lower.contains("read") ||
            lower.contains("search") ||
            lower.contains("connect") ||
            lower.contains("prepare") -> AgentStatusPhase.PLANNING

        streamingText.isNotBlank() -> AgentStatusPhase.WRITING_FILES
        else -> AgentStatusPhase.PLANNING
    }
}

@Composable
private fun RemovableAttachmentChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    accent: Boolean,
    removeDescription: String,
    onRemove: () -> Unit
) {
    val colors = FlightDeckTheme.colors
    val bg = if (accent) colors.amberTint else colors.panelAlt
    val border = if (accent) colors.amber else colors.hairline
    val fg = if (accent) colors.onAmberTint else colors.textPrimary

    Surface(
        shape = AgentControlShape,
        color = bg,
        border = BorderStroke(1.dp, border),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            IconButton(
                onClick = onRemove,
                modifier = Modifier.size(24.dp)
            ) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = removeDescription,
                    tint = fg,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

@Composable
internal fun FlightDeckChatMessage(
    msg: AgentMessageEntity,
    modelPriceTable: Map<String, ModelPriceEntry> = emptyMap(),
    actionsEnabled: Boolean = true,
    onRegenerate: () -> Unit = {},
    onEditUser: () -> Unit = {}
) {
    val colors = FlightDeckTheme.colors
    val clipboard = LocalClipboardManager.current
    var expanded by remember(msg.id) { mutableStateOf(false) }
    var copiedRecently by remember(msg.id) { mutableStateOf(false) }

    LaunchedEffect(copiedRecently) {
        if (copiedRecently) {
            delay(1600L)
            copiedRecently = false
        }
    }

    when (msg.role) {
        "USER" -> {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Surface(
                    shape = AgentControlShape,
                    color = colors.amberTint,
                    border = BorderStroke(1.dp, colors.amber.copy(alpha = 0.45f)),
                    tonalElevation = 0.dp,
                    shadowElevation = 0.dp,
                    modifier = Modifier.widthIn(max = 320.dp)
                ) {
                    Text(
                        text = msg.content,
                        style = MaterialTheme.typography.bodyLarge,
                        color = colors.textPrimary,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MessageActionPill(
                        label = if (copiedRecently) "Copied" else "Copy",
                        icon = if (copiedRecently) Icons.Filled.Check else AppIcons.ContentCopy,
                        onClick = {
                            clipboard.setText(AnnotatedString(msg.content))
                            copiedRecently = true
                        },
                        modifier = Modifier.testTag("chat_copy_user_${msg.id}")
                    )
                    if (actionsEnabled) {
                        MessageActionPill(
                            label = "Edit",
                            icon = Icons.Filled.Edit,
                            onClick = onEditUser,
                            modifier = Modifier.testTag("chat_edit_user_${msg.id}")
                        )
                    }
                }
            }
        }
        "TOOL" -> {
            val rawSummary = msg.toolResultSummary ?: "Done"
            val hookStartIdx = rawSummary.indexOf(" · [Hook: ")
            val summary = if (hookStartIdx >= 0) rawSummary.substring(0, hookStartIdx).trim() else rawSummary
            val hookBadgeText = if (hookStartIdx >= 0) {
                rawSummary.substring(hookStartIdx + " · [Hook: ".length).removeSuffix("]").trim()
            } else {
                null
            }
            val isFailure = summary.contains("error", ignoreCase = true) ||
                summary.contains("failed", ignoreCase = true) ||
                summary.contains("denied", ignoreCase = true) ||
                summary.contains("blocked", ignoreCase = true) ||
                summary.contains("check failures", ignoreCase = true)
            val isNotVerified = summary.contains("not verified", ignoreCase = true)
            Panel(
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                onClick = { expanded = !expanded },
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        Icons.Filled.Build,
                        contentDescription = null,
                        tint = colors.textMuted,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = msg.toolName ?: "tool",
                        style = MonoMetaTextStyle,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.labelSmall,
                        color = when {
                            isFailure -> colors.error
                            isNotVerified -> colors.caution
                            else -> colors.success
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        if (expanded) AppIcons.ExpandLess else AppIcons.ExpandMore,
                        contentDescription = if (expanded) "Collapse" else "Expand",
                        tint = colors.textMuted,
                        modifier = Modifier.size(16.dp)
                    )
                }
                if (!hookBadgeText.isNullOrBlank()) {
                    Spacer(Modifier.height(6.dp))
                    val hookVariant = when {
                        hookBadgeText.contains("blocked", ignoreCase = true) || hookBadgeText.contains("✗") -> ChipVariant.Error
                        hookBadgeText.contains("timeout", ignoreCase = true) -> ChipVariant.Caution
                        else -> ChipVariant.Success
                    }
                    Chip(
                        label = "Hook: $hookBadgeText",
                        variant = hookVariant,
                        showDot = true,
                        modifier = Modifier.testTag("tool_hook_activity_badge")
                    )
                }
                if (expanded) {
                    if (!msg.toolArgsJson.isNullOrBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = msg.toolArgsJson,
                            style = CodeTextStyle,
                            color = colors.textMuted
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = msg.content.take(1200),
                        style = CodeTextStyle,
                        color = colors.textPrimary
                    )
                }
            }
        }
        "FALLBACK_NOTICE" -> {
            Surface(
                shape = AgentControlShape,
                color = colors.cautionTint,
                border = BorderStroke(1.dp, colors.cautionOutline),
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        AppIcons.SwapHoriz,
                        contentDescription = null,
                        tint = colors.caution,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = msg.content,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.caution
                    )
                }
            }
        }
        "SYSTEM" -> {
            ErrorBanner(message = msg.content)
        }
        else -> {
            val verificationBadge = remember(msg.id, msg.content) {
                VerificationRunner.parseVerificationBadge(msg.content)
            }
            val reviewBadge = remember(msg.id, msg.content) {
                SubagentRunner.parseReviewBadge(msg.content)
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MarkdownMessageContent(
                    markdown = msg.content,
                    isStreaming = false
                )
                val tokenFooter = remember(msg.id, msg.tokenCount, msg.promptTokens, msg.cachedTokens, msg.outputTokens, msg.modelUsed, modelPriceTable) {
                    formatAssistantTokenFooter(msg, modelPriceTable)
                }
                if (verificationBadge != null || reviewBadge != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                    ) {
                        if (verificationBadge != null) {
                            val badgeVariant = when (verificationBadge.status) {
                                VerificationStatus.PASSED -> ChipVariant.Success
                                VerificationStatus.FAILED -> ChipVariant.Error
                                VerificationStatus.NOT_VERIFIED -> ChipVariant.Caution
                            }
                            Chip(
                                label = verificationBadge.label,
                                variant = badgeVariant,
                                showDot = verificationBadge.status != VerificationStatus.NOT_VERIFIED,
                                modifier = Modifier.testTag("verification_status_chip")
                            )
                        }
                        if (reviewBadge != null) {
                            Chip(
                                label = reviewBadge.label,
                                variant = if (reviewBadge.allFixedOrClean) ChipVariant.Success else ChipVariant.Caution,
                                showDot = true,
                                modifier = Modifier.testTag("review_status_chip")
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    if (!tokenFooter.isNullOrBlank()) {
                        Text(
                            text = tokenFooter,
                            style = MonoMetaTextStyle,
                            color = colors.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("assistant_token_footer")
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MessageActionPill(
                            label = if (copiedRecently) "Copied" else "Copy",
                            icon = if (copiedRecently) Icons.Filled.Check else AppIcons.ContentCopy,
                            onClick = {
                                clipboard.setText(AnnotatedString(msg.content))
                                copiedRecently = true
                            },
                            modifier = Modifier.testTag("chat_copy_assistant_${msg.id}")
                        )
                        if (actionsEnabled) {
                            MessageActionPill(
                                label = "Retry",
                                icon = Icons.Filled.Refresh,
                                onClick = onRegenerate,
                                modifier = Modifier.testTag("chat_regen_assistant_${msg.id}")
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageActionPill(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = FlightDeckTheme.colors
    Row(
        modifier = modifier
            .clip(AgentControlShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = colors.textMuted,
            modifier = Modifier.size(13.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = colors.textMuted
        )
    }
}

data class TurnChangedFile(
    val path: String,
    val addedLines: Int,
    val removedLines: Int,
    val diffPreview: String,
    val deleted: Boolean = false
)

@Composable
private fun ChangedFilesSummaryCard(
    files: List<TurnChangedFile>,
    onOpenFile: (String) -> Unit
) {
    val colors = FlightDeckTheme.colors
    var expanded by remember(files) { mutableStateOf(false) }
    var expandedDiffPath by remember(files) { mutableStateOf<String?>(null) }
    val totalAdded = remember(files) { files.sumOf { it.addedLines } }
    val totalRemoved = remember(files) { files.sumOf { it.removedLines } }

    Panel(
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        borderColor = colors.amber.copy(alpha = 0.35f),
        onClick = { expanded = !expanded },
        modifier = Modifier
            .fillMaxWidth()
            .testTag("chat_changed_files_card")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = AppIcons.CompareArrows,
                contentDescription = null,
                tint = colors.amber,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = "${files.size} file${if (files.size == 1) "" else "s"} changed",
                style = MaterialTheme.typography.labelLarge,
                color = colors.textPrimary,
                modifier = Modifier.weight(1f)
            )
            if (totalAdded > 0) {
                Text(
                    text = "+$totalAdded",
                    style = MonoMetaTextStyle,
                    color = colors.success
                )
            }
            if (totalRemoved > 0) {
                Text(
                    text = "-$totalRemoved",
                    style = MonoMetaTextStyle,
                    color = colors.error
                )
            }
            Icon(
                imageVector = if (expanded) AppIcons.ExpandLess else AppIcons.ExpandMore,
                contentDescription = if (expanded) "Collapse changed files" else "Expand changed files",
                tint = colors.textMuted,
                modifier = Modifier.size(16.dp)
            )
        }
        if (expanded) {
            Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = colors.hairline, thickness = 1.dp)
            Spacer(Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                files.forEach { file ->
                    val diffShown = expandedDiffPath == file.path
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = file.path,
                                style = MonoMetaTextStyle,
                                color = if (file.deleted) colors.error else colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (file.addedLines > 0) {
                                Text(
                                    text = "+${file.addedLines}",
                                    style = MonoMetaTextStyle,
                                    color = colors.success
                                )
                            }
                            if (file.removedLines > 0) {
                                Text(
                                    text = "-${file.removedLines}",
                                    style = MonoMetaTextStyle,
                                    color = colors.error
                                )
                            }
                            if (file.diffPreview.isNotBlank()) {
                                Text(
                                    text = if (diffShown) "Hide" else "Diff",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.amber,
                                    modifier = Modifier
                                        .clip(AgentControlShape)
                                        .clickable {
                                            expandedDiffPath = if (diffShown) null else file.path
                                        }
                                        .padding(horizontal = 6.dp, vertical = 3.dp)
                                )
                            }
                            if (!file.deleted) {
                                Text(
                                    text = "Open",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textPrimary,
                                    modifier = Modifier
                                        .clip(AgentControlShape)
                                        .background(colors.panelAlt)
                                        .clickable { onOpenFile(file.path) }
                                        .padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                        if (diffShown && file.diffPreview.isNotBlank()) {
                            Surface(
                                shape = AgentControlShape,
                                color = colors.canvas,
                                border = BorderStroke(1.dp, colors.hairline),
                                tonalElevation = 0.dp,
                                shadowElevation = 0.dp,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(8.dp)) {
                                    file.diffPreview.lines().take(40).forEach { line ->
                                        val lineColor = when {
                                            line.startsWith("+") && !line.startsWith("+++") -> colors.success
                                            line.startsWith("-") && !line.startsWith("---") -> colors.error
                                            line.startsWith("@@") -> colors.amber
                                            else -> colors.textMuted
                                        }
                                        Text(
                                            text = line,
                                            style = CodeTextStyle,
                                            color = lineColor,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun extractTurnChangedFiles(messages: List<AgentMessageEntity>): List<TurnChangedFile> {
    if (messages.isEmpty()) return emptyList()
    val lastUserIdx = messages.indexOfLast { it.role == "USER" }
    val turnMessages = if (lastUserIdx >= 0) messages.drop(lastUserIdx + 1) else messages
    val mutatingTools = setOf("write_file", "patch_file", "multi_edit", "delete_file")

    data class Acc(
        var added: Int = 0,
        var removed: Int = 0,
        var diff: String = "",
        var deleted: Boolean = false
    )

    val byPath = linkedMapOf<String, Acc>()
    for (msg in turnMessages) {
        if (msg.role != "TOOL") continue
        val tName = msg.toolName.orEmpty()
        if (tName !in mutatingTools) continue
        val summary = msg.toolResultSummary.orEmpty()
        if (summary.contains("failed", ignoreCase = true) || summary.contains("denied", ignoreCase = true)) continue

        val path = runCatching {
            msg.toolArgsJson?.let { JSONObject(it).optString("path").trim() }.orEmpty()
        }.getOrDefault("").ifBlank {
            summary.substringAfter(" ", "").trim()
        }
        if (path.isBlank()) continue

        val diffText = msg.diffPreview.orEmpty()
        var added = 0
        var removed = 0
        if (diffText.isNotBlank()) {
            diffText.lineSequence().forEach { ln ->
                when {
                    ln.startsWith("+") && !ln.startsWith("+++") -> added++
                    ln.startsWith("-") && !ln.startsWith("---") -> removed++
                }
            }
        }
        val acc = byPath.getOrPut(path) { Acc() }
        acc.added += added
        acc.removed += removed
        if (diffText.isNotBlank()) acc.diff = diffText
        acc.deleted = (tName == "delete_file")
    }

    return byPath.entries.map { (path, acc) ->
        TurnChangedFile(
            path = path,
            addedLines = acc.added,
            removedLines = acc.removed,
            diffPreview = acc.diff,
            deleted = acc.deleted
        )
    }
}

internal fun deriveFollowUpSuggestions(
    visibleMessages: List<AgentMessageEntity>,
    changedFiles: List<TurnChangedFile>
): List<String> {
    val lastMsg = visibleMessages.lastOrNull() ?: return emptyList()
    if (lastMsg.role != "ASSISTANT" || lastMsg.content.isBlank()) return emptyList()

    val lower = lastMsg.content.lowercase()
    val webExts = setOf("html", "htm", "css", "scss", "js", "jsx", "ts", "tsx")
    val editedWebUi = changedFiles.any {
        it.path.substringAfterLast('.', "").lowercase() in webExts
    }
    return when {
        lower.contains("failed") || lower.contains("error") || lower.contains("warning") -> listOf(
            "Fix remaining issues",
            "Run all checks",
            "Explain the root cause"
        )
        editedWebUi -> listOf(
            "Inspect mobile preview",
            "Polish UI & responsiveness",
            "Run all checks"
        )
        changedFiles.isNotEmpty() -> listOf(
            "Run verification checks",
            "Add unit tests",
            "Review changes for edge cases"
        )
        else -> listOf(
            "Implement this now",
            "Inspect related project files",
            "Suggest next improvements"
        )
    }
}

internal fun formatAssistantTokenFooter(
    msg: AgentMessageEntity,
    modelPriceTable: Map<String, ModelPriceEntry>
): String? {
    val totalTokens = when {
        msg.tokenCount > 0 -> msg.tokenCount
        msg.promptTokens + msg.outputTokens > 0 -> msg.promptTokens + msg.outputTokens
        else -> 0
    }
    if (totalTokens <= 0) return null
    val base = "Tokens: $totalTokens (cached ${msg.cachedTokens})"
    val promptForCost = if (msg.promptTokens > 0) msg.promptTokens.toLong() else totalTokens.toLong()
    val outputForCost = msg.outputTokens.toLong()
    val estimatedCost = CostEstimator.estimateCostUsd(
        modelId = msg.modelUsed.orEmpty(),
        promptTokens = promptForCost,
        cachedTokens = msg.cachedTokens.toLong(),
        outputTokens = outputForCost,
        priceTable = modelPriceTable
    )
    return if (estimatedCost != null) {
        "$base · ${CostEstimator.formatUsd(estimatedCost)}"
    } else {
        base
    }
}

private fun formatMcpStatusLabel(raw: String): String = when (raw.uppercase()) {
    "CONNECTED" -> "Connected"
    "AUTH_REQUIRED" -> "Sign in required"
    "ERROR" -> "Error"
    "DISCONNECTED" -> "Disconnected"
    else -> raw.lowercase().replaceFirstChar { it.uppercase() }
}
