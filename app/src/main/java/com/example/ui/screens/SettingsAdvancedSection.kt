package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ai.ProviderType
import com.example.ai.cleanDisplayName
import com.example.data.local.ProviderConfigEntity
import com.example.data.prefs.AppPreferences
import com.example.data.prefs.ModelPriceEntry
import com.example.data.prefs.ReasoningEffort
import com.example.ui.components.Chip
import com.example.ui.components.ChipVariant
import com.example.ui.components.IconAction
import com.example.ui.components.Panel
import com.example.ui.components.SecondaryButton
import com.example.ui.components.Toggle
import com.example.ui.theme.FlightDeckRadii
import com.example.ui.theme.FlightDeckTheme
import com.example.ui.theme.MonoMetaTextStyle

private val AdvancedControlShape = RoundedCornerShape(FlightDeckRadii.Control)

@Composable
internal fun SettingsAdvancedScreen(
    prefs: AppPreferences,
    activeEntity: ProviderConfigEntity?,
    activeType: ProviderType,
    discoveredModels: Map<String, List<String>>,
    onSetReasoningEffort: (ReasoningEffort) -> Unit,
    onSetAutoCompactContext: (Boolean) -> Unit,
    onSetCompactPromptModeEnabled: (Boolean) -> Unit = {},
    onSetDefaultContextBudgetTokens: (Int) -> Unit,
    onSetModelContextBudget: (String, Int) -> Unit,
    onSetToolOutputMaxTokens: (Int) -> Unit,
    onSetProgressNotesEnabled: (Boolean) -> Unit,
    onSetPromptCachingEnabled: (Boolean) -> Unit,
    onSetTaskTokenBudget: (Int) -> Unit,
    onUpsertModelPrice: (String, ModelPriceEntry) -> Unit,
    onRemoveModelPrice: (String) -> Unit,
    onSetSubagentsEnabled: (Boolean) -> Unit,
    onSetHelperModelId: (String) -> Unit,
    onSetAutoReviewEnabled: (Boolean) -> Unit,
    onSetBigTaskModeEnabled: (Boolean) -> Unit,
    onAddAllowCommandPattern: (String) -> Unit,
    onRemoveAllowCommandPattern: (String) -> Unit,
    onAddDenyCommandPattern: (String) -> Unit,
    onRemoveDenyCommandPattern: (String) -> Unit,
    onResetDefaultDenyRules: () -> Unit,
    onRemoveProjectAllowedCapability: (String, String) -> Unit,
    onRemoveAllowedWebDomain: (String) -> Unit,
    onSetHooksEnabled: (Boolean) -> Unit,
    onRevokeProjectHooksHash: (String) -> Unit,
    onSetRepoMapEnabled: (Boolean) -> Unit,
    onSetRepoMapMaxTokens: (Int) -> Unit,
    onSetWebFetchEnabled: (Boolean) -> Unit,
    onSaveProviderEndpoint: (ProviderType, String) -> Unit
) {
    val colors = FlightDeckTheme.colors

    // All collapsible sections default to collapsed
    var rulesExpanded by remember { mutableStateOf(false) }
    var subagentsExpanded by remember { mutableStateOf(false) }
    var contextCostExpanded by remember { mutableStateOf(false) }
    var codeIntelExpanded by remember { mutableStateOf(false) }
    var hooksExpanded by remember { mutableStateOf(false) }
    var endpointExpanded by remember { mutableStateOf(false) }

    val activeModelId = activeEntity?.modelId?.trim().orEmpty()
    var allowRuleDraft by remember { mutableStateOf("") }
    var denyRuleDraft by remember { mutableStateOf("") }
    var helperModelDraft by remember(prefs.helperModelId) { mutableStateOf(prefs.helperModelId) }
    var defaultBudgetDraft by remember(prefs.defaultContextBudgetTokens) {
        mutableStateOf(prefs.defaultContextBudgetTokens.toString())
    }
    var modelBudgetDraft by remember(activeType, activeEntity?.id, activeModelId, prefs.modelContextBudgets, prefs.defaultContextBudgetTokens) {
        val catalogBudget = activeType.knownModels
            .firstOrNull { it.modelId.equals(activeModelId, ignoreCase = true) }
            ?.contextLength
        val resolved = prefs.modelContextBudgets[activeModelId]
            ?: activeEntity?.contextLength?.takeIf { it > 0 && (it != 128_000 || prefs.defaultContextBudgetTokens == 128_000) }
            ?: catalogBudget
            ?: prefs.defaultContextBudgetTokens
        mutableStateOf(resolved.toString())
    }
    var toolCapDraft by remember(prefs.toolOutputMaxTokens) {
        mutableStateOf(prefs.toolOutputMaxTokens.toString())
    }
    var taskBudgetDraft by remember(prefs.taskTokenBudget) {
        mutableStateOf(if (prefs.taskTokenBudget > 0) prefs.taskTokenBudget.toString() else "")
    }
    var priceModelDraft by remember(activeModelId) { mutableStateOf(activeModelId) }
    var priceInputDraft by remember { mutableStateOf("") }
    var priceCachedDraft by remember { mutableStateOf("") }
    var priceOutputDraft by remember { mutableStateOf("") }
    var endpointDraft by remember(activeType, activeEntity?.id, activeEntity?.endpointPath) {
        mutableStateOf(activeEntity?.endpointPath?.ifBlank { activeType.defaultEndpoint } ?: activeType.defaultEndpoint)
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .widthIn(max = 680.dp)
            .testTag("settings_advanced_list"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Rules
        item {
            CollapsibleAdvancedSection(
                title = "Rules",
                subtitle = "${prefs.permissionRules.allowCommandPatterns.size} allow · ${prefs.permissionRules.denyCommandPatterns.size} deny",
                expanded = rulesExpanded,
                onToggle = { rulesExpanded = !rulesExpanded },
                headerTestTag = "advanced_section_rules"
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Command allow/deny patterns (* wildcards). Deny rules always win.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = onResetDefaultDenyRules,
                        modifier = Modifier.testTag("reset_deny_rules_btn")
                    ) {
                        Text("Reset defaults", style = MaterialTheme.typography.labelSmall, color = colors.amber)
                    }
                }
                Spacer(Modifier.height(10.dp))

                Text("Allow patterns", style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = allowRuleDraft,
                        onValueChange = { allowRuleDraft = it },
                        label = { Text("e.g. npm test*") },
                        textStyle = MonoMetaTextStyle,
                        singleLine = true,
                        shape = AdvancedControlShape,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("allow_rule_input")
                    )
                    SecondaryButton(
                        text = "Add",
                        enabled = allowRuleDraft.trim().isNotEmpty(),
                        onClick = {
                            val p = allowRuleDraft.trim()
                            if (p.isNotEmpty()) {
                                onAddAllowCommandPattern(p)
                                allowRuleDraft = ""
                            }
                        },
                        modifier = Modifier.testTag("add_allow_rule_btn")
                    )
                }
                if (prefs.permissionRules.allowCommandPatterns.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        prefs.permissionRules.allowCommandPatterns.forEach { pat ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = pat,
                                    style = MonoMetaTextStyle,
                                    color = colors.success,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                IconAction(
                                    icon = Icons.Filled.Delete,
                                    tooltip = "Remove allow rule",
                                    onClick = { onRemoveAllowCommandPattern(pat) }
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(color = colors.hairline, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))

                Text("Deny patterns", style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = denyRuleDraft,
                        onValueChange = { denyRuleDraft = it },
                        label = { Text("e.g. git push --force*") },
                        textStyle = MonoMetaTextStyle,
                        singleLine = true,
                        shape = AdvancedControlShape,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("deny_rule_input")
                    )
                    SecondaryButton(
                        text = "Add",
                        enabled = denyRuleDraft.trim().isNotEmpty(),
                        onClick = {
                            val p = denyRuleDraft.trim()
                            if (p.isNotEmpty()) {
                                onAddDenyCommandPattern(p)
                                denyRuleDraft = ""
                            }
                        },
                        modifier = Modifier.testTag("add_deny_rule_btn")
                    )
                }
                if (prefs.permissionRules.denyCommandPatterns.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        prefs.permissionRules.denyCommandPatterns.forEach { pat ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = pat,
                                    style = MonoMetaTextStyle,
                                    color = colors.error,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                IconAction(
                                    icon = Icons.Filled.Delete,
                                    tooltip = "Remove deny rule",
                                    onClick = { onRemoveDenyCommandPattern(pat) }
                                )
                            }
                        }
                    }
                }

                if (prefs.permissionRules.allowedWebDomains.isNotEmpty()) {
                    HorizontalDivider(color = colors.hairline, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
                    Text("Always-allowed web domains", style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
                    Spacer(Modifier.height(6.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        prefs.permissionRules.allowedWebDomains.sorted().forEach { domain ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(domain, style = MonoMetaTextStyle, color = colors.textPrimary, modifier = Modifier.weight(1f))
                                IconAction(
                                    icon = Icons.Filled.Delete,
                                    tooltip = "Remove domain",
                                    onClick = { onRemoveAllowedWebDomain(domain) }
                                )
                            }
                        }
                    }
                }

                if (prefs.permissionRules.projectAllowedCapabilities.isNotEmpty()) {
                    HorizontalDivider(color = colors.hairline, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
                    Text("Saved project approvals", style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
                    Spacer(Modifier.height(6.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        prefs.permissionRules.projectAllowedCapabilities.forEach { (projId, caps) ->
                            caps.sorted().forEach { cap ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = "${projId.take(8)} · $cap",
                                        style = MonoMetaTextStyle,
                                        color = colors.textPrimary,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconAction(
                                        icon = Icons.Filled.Delete,
                                        tooltip = "Remove project approval",
                                        onClick = { onRemoveProjectAllowedCapability(projId, cap) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. Subagents and review
        item {
            CollapsibleAdvancedSection(
                title = "Subagents and review",
                subtitle = if (prefs.subagentsEnabled || prefs.autoReviewEnabled) "Enabled" else "Off",
                expanded = subagentsExpanded,
                onToggle = { subagentsExpanded = !subagentsExpanded },
                headerTestTag = "advanced_section_subagents"
            ) {
                AdvancedToggleRow(
                    title = "Subagents (delegate tool)",
                    subtitle = "Runs read-only explore/review subagents (extra API calls).",
                    checked = prefs.subagentsEnabled,
                    onCheckedChange = onSetSubagentsEnabled,
                    toggleTestTag = "subagents_enabled_switch"
                )
                HorizontalDivider(color = colors.hairline, thickness = 1.dp, modifier = Modifier.padding(vertical = 10.dp))
                AdvancedToggleRow(
                    title = "Auto review after edits",
                    subtitle = "Reviews diffs after edits and fixes high-severity issues once.",
                    checked = prefs.autoReviewEnabled,
                    onCheckedChange = onSetAutoReviewEnabled,
                    toggleTestTag = "auto_review_switch"
                )
                HorizontalDivider(color = colors.hairline, thickness = 1.dp, modifier = Modifier.padding(vertical = 10.dp))
                AdvancedToggleRow(
                    title = "Big task mode",
                    subtitle = "Enables auto review for larger multi-file tasks.",
                    checked = prefs.bigTaskModeEnabled,
                    onCheckedChange = onSetBigTaskModeEnabled,
                    toggleTestTag = "big_task_mode_switch"
                )
                HorizontalDivider(color = colors.hairline, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))

                Text("Helper model", style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
                Text(
                    text = "Optional model ID for subagents and review. Blank uses the main model.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted
                )
                Spacer(Modifier.height(8.dp))
                val helperSuggestions = remember(activeType, activeModelId, discoveredModels) {
                    val live = discoveredModels[activeType.id].orEmpty()
                    val known = activeType.knownModels.map { it.modelId }
                    (live + known)
                        .distinct()
                        .filter { id ->
                            val l = id.lowercase()
                            l.contains("mini") || l.contains("haiku") || l.contains("flash") || l.contains("nano") || l.contains("small")
                        }
                        .take(2)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Chip(
                        label = "Use main model",
                        variant = if (prefs.helperModelId.isBlank()) ChipVariant.Selected else ChipVariant.Neutral,
                        onClick = {
                            helperModelDraft = ""
                            onSetHelperModelId("")
                        },
                        modifier = Modifier.testTag("helper_model_use_main_chip")
                    )
                    helperSuggestions.forEach { suggestion ->
                        Chip(
                            label = suggestion.substringAfterLast('/').take(20),
                            variant = if (prefs.helperModelId.equals(suggestion, ignoreCase = true)) ChipVariant.Selected else ChipVariant.Neutral,
                            onClick = {
                                helperModelDraft = suggestion
                                onSetHelperModelId(suggestion)
                            }
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = helperModelDraft,
                        onValueChange = { helperModelDraft = it },
                        label = { Text("Helper model ID") },
                        placeholder = { Text(activeModelId.ifBlank { "Same as main model" }) },
                        textStyle = MonoMetaTextStyle,
                        singleLine = true,
                        shape = AdvancedControlShape,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("helper_model_input")
                    )
                    SecondaryButton(
                        text = "Save",
                        enabled = helperModelDraft.trim() != prefs.helperModelId,
                        onClick = { onSetHelperModelId(helperModelDraft.trim()) },
                        modifier = Modifier.testTag("save_helper_model_btn")
                    )
                }

                HorizontalDivider(color = colors.hairline, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
                Text("Reasoning effort", style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ReasoningEffort.entries.forEach { effort ->
                        Chip(
                            label = effort.label,
                            variant = if (prefs.reasoningEffort == effort) ChipVariant.Selected else ChipVariant.Neutral,
                            onClick = { onSetReasoningEffort(effort) }
                        )
                    }
                }
            }
        }

        // 3. Context and cost
        item {
            CollapsibleAdvancedSection(
                title = "Context and cost",
                subtitle = "${prefs.defaultContextBudgetTokens / 1000}K budget · ${prefs.modelPriceTable.size} price(s)",
                expanded = contextCostExpanded,
                onToggle = { contextCostExpanded = !contextCostExpanded },
                headerTestTag = "advanced_section_context_cost"
            ) {
                AdvancedToggleRow(
                    title = "Auto-compact context at 70%",
                    subtitle = "Summarizes older turns before the context window fills.",
                    checked = prefs.autoCompactContext,
                    onCheckedChange = onSetAutoCompactContext,
                    toggleTestTag = "auto_compact_context_switch"
                )
                HorizontalDivider(color = colors.hairline, thickness = 1.dp, modifier = Modifier.padding(vertical = 10.dp))
                AdvancedToggleRow(
                    title = "Compact prompt mode (4K–8K / Colab)",
                    subtitle = "Uses a short system prompt & core tools only (~1.2K tokens instead of ~5K+) for small-context local/Colab models.",
                    checked = prefs.compactPromptModeEnabled,
                    onCheckedChange = onSetCompactPromptModeEnabled,
                    toggleTestTag = "compact_prompt_mode_switch"
                )
                HorizontalDivider(color = colors.hairline, thickness = 1.dp, modifier = Modifier.padding(vertical = 10.dp))
                AdvancedToggleRow(
                    title = "Session progress notes",
                    subtitle = "Updates .codepilot/progress.md without overwriting AGENTS.md.",
                    checked = prefs.progressNotesEnabled,
                    onCheckedChange = onSetProgressNotesEnabled,
                    toggleTestTag = "progress_notes_switch"
                )
                HorizontalDivider(color = colors.hairline, thickness = 1.dp, modifier = Modifier.padding(vertical = 10.dp))
                AdvancedToggleRow(
                    title = "Prompt caching",
                    subtitle = "Keeps static prefix stable and adds Anthropic cache breakpoints.",
                    checked = prefs.promptCachingEnabled,
                    onCheckedChange = onSetPromptCachingEnabled,
                    toggleTestTag = "prompt_caching_switch"
                )

                HorizontalDivider(color = colors.hairline, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
                Text("Default context budget (tokens)", style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(
                        4_096 to "4K",
                        8_192 to "8K",
                        16_384 to "16K",
                        32_000 to "32K",
                        64_000 to "64K",
                        128_000 to "128K",
                        200_000 to "200K"
                    ).forEach { (preset, label) ->
                        Chip(
                            label = label,
                            variant = if (prefs.defaultContextBudgetTokens == preset) ChipVariant.Selected else ChipVariant.Neutral,
                            onClick = {
                                defaultBudgetDraft = preset.toString()
                                onSetDefaultContextBudgetTokens(preset)
                            }
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val parsedDefaultBudget = defaultBudgetDraft.trim().toIntOrNull()
                    OutlinedTextField(
                        value = defaultBudgetDraft,
                        onValueChange = { raw -> defaultBudgetDraft = raw.filter { it.isDigit() }.take(7) },
                        label = { Text("Default tokens") },
                        textStyle = MonoMetaTextStyle,
                        singleLine = true,
                        shape = AdvancedControlShape,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("default_context_budget_input")
                    )
                    SecondaryButton(
                        text = "Save",
                        enabled = parsedDefaultBudget != null && parsedDefaultBudget >= 2_000 && parsedDefaultBudget != prefs.defaultContextBudgetTokens,
                        onClick = {
                            if (parsedDefaultBudget != null && parsedDefaultBudget >= 2_000) {
                                onSetDefaultContextBudgetTokens(parsedDefaultBudget)
                            }
                        },
                        modifier = Modifier.testTag("save_default_context_budget_btn")
                    )
                }

                if (activeModelId.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text("Per-model context budget ($activeModelId)", style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val parsedModelBudget = modelBudgetDraft.trim().toIntOrNull()
                        OutlinedTextField(
                            value = modelBudgetDraft,
                            onValueChange = { raw -> modelBudgetDraft = raw.filter { it.isDigit() }.take(7) },
                            label = { Text("Model tokens") },
                            textStyle = MonoMetaTextStyle,
                            singleLine = true,
                            shape = AdvancedControlShape,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("provider_context_budget_input")
                        )
                        SecondaryButton(
                            text = "Save",
                            enabled = parsedModelBudget != null && parsedModelBudget >= 2_000,
                            onClick = {
                                if (parsedModelBudget != null && parsedModelBudget >= 2_000) {
                                    onSetModelContextBudget(activeModelId, parsedModelBudget)
                                }
                            },
                            modifier = Modifier.testTag("save_model_context_budget_btn")
                        )
                    }
                }

                HorizontalDivider(color = colors.hairline, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
                Text("Max tool output (tokens)", style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(4_000 to "4K", 8_000 to "8K", 16_000 to "16K").forEach { (preset, label) ->
                        Chip(
                            label = label,
                            variant = if (prefs.toolOutputMaxTokens == preset) ChipVariant.Selected else ChipVariant.Neutral,
                            onClick = {
                                toolCapDraft = preset.toString()
                                onSetToolOutputMaxTokens(preset)
                            }
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val parsedToolCap = toolCapDraft.trim().toIntOrNull()
                    OutlinedTextField(
                        value = toolCapDraft,
                        onValueChange = { raw -> toolCapDraft = raw.filter { it.isDigit() }.take(5) },
                        label = { Text("Tokens") },
                        textStyle = MonoMetaTextStyle,
                        singleLine = true,
                        shape = AdvancedControlShape,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("tool_output_cap_input")
                    )
                    SecondaryButton(
                        text = "Save",
                        enabled = parsedToolCap != null && parsedToolCap >= 500 && parsedToolCap != prefs.toolOutputMaxTokens,
                        onClick = {
                            if (parsedToolCap != null && parsedToolCap >= 500) {
                                onSetToolOutputMaxTokens(parsedToolCap)
                            }
                        },
                        modifier = Modifier.testTag("save_tool_output_cap_btn")
                    )
                }

                HorizontalDivider(color = colors.hairline, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
                Text("Per-task token budget", style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
                Text(
                    text = "Warns at 80% and stops at 100%. Use 0 for unlimited.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "Off", 50_000 to "50K", 100_000 to "100K", 250_000 to "250K").forEach { (preset, label) ->
                        Chip(
                            label = label,
                            variant = if (prefs.taskTokenBudget == preset) ChipVariant.Selected else ChipVariant.Neutral,
                            onClick = {
                                taskBudgetDraft = if (preset == 0) "" else preset.toString()
                                onSetTaskTokenBudget(preset)
                            }
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val parsedTaskBudget = taskBudgetDraft.trim().toIntOrNull() ?: 0
                    val isValidTaskBudget = taskBudgetDraft.isBlank() || parsedTaskBudget == 0 || parsedTaskBudget >= 1_000
                    OutlinedTextField(
                        value = taskBudgetDraft,
                        onValueChange = { raw -> taskBudgetDraft = raw.filter { it.isDigit() }.take(7) },
                        label = { Text("Max tokens / task") },
                        placeholder = { Text("0 (unlimited)") },
                        textStyle = MonoMetaTextStyle,
                        singleLine = true,
                        shape = AdvancedControlShape,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("task_token_budget_input")
                    )
                    SecondaryButton(
                        text = "Save",
                        enabled = isValidTaskBudget && parsedTaskBudget != prefs.taskTokenBudget,
                        onClick = { onSetTaskTokenBudget(parsedTaskBudget) },
                        modifier = Modifier.testTag("save_task_token_budget_btn")
                    )
                }

                HorizontalDivider(color = colors.hairline, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
                Text("Model price table ($ / 1M tokens)", style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
                Text(
                    text = "Estimated cost appears in chat only for models listed here.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = priceModelDraft,
                    onValueChange = { priceModelDraft = it },
                    label = { Text("Model ID") },
                    placeholder = { Text("e.g. claude-sonnet-4-20250514") },
                    textStyle = MonoMetaTextStyle,
                    singleLine = true,
                    shape = AdvancedControlShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("price_table_model_input")
                )
                Spacer(Modifier.height(8.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    fun filterDecimal(raw: String): String {
                        var dotSeen = false
                        return buildString {
                            for (ch in raw.take(10)) {
                                if (ch.isDigit()) append(ch)
                                else if (ch == '.' && !dotSeen) {
                                    dotSeen = true
                                    append(ch)
                                }
                            }
                        }
                    }
                    OutlinedTextField(
                        value = priceInputDraft,
                        onValueChange = { priceInputDraft = filterDecimal(it) },
                        label = { Text("Input $") },
                        placeholder = { Text("0.00") },
                        textStyle = MonoMetaTextStyle,
                        singleLine = true,
                        shape = AdvancedControlShape,
                        modifier = Modifier.weight(1f).testTag("price_table_input_usd")
                    )
                    OutlinedTextField(
                        value = priceCachedDraft,
                        onValueChange = { priceCachedDraft = filterDecimal(it) },
                        label = { Text("Cached $") },
                        placeholder = { Text("0.00") },
                        textStyle = MonoMetaTextStyle,
                        singleLine = true,
                        shape = AdvancedControlShape,
                        modifier = Modifier.weight(1f).testTag("price_table_cached_usd")
                    )
                    OutlinedTextField(
                        value = priceOutputDraft,
                        onValueChange = { priceOutputDraft = filterDecimal(it) },
                        label = { Text("Output $") },
                        placeholder = { Text("0.00") },
                        textStyle = MonoMetaTextStyle,
                        singleLine = true,
                        shape = AdvancedControlShape,
                        modifier = Modifier.weight(1f).testTag("price_table_output_usd")
                    )
                }
                Spacer(Modifier.height(8.dp))
                val parsedIn = priceInputDraft.toDoubleOrNull()
                val parsedCached = priceCachedDraft.toDoubleOrNull() ?: 0.0
                val parsedOut = priceOutputDraft.toDoubleOrNull()
                val canSavePrice = priceModelDraft.trim().isNotEmpty() &&
                    parsedIn != null && parsedIn >= 0.0 &&
                    parsedCached >= 0.0 &&
                    parsedOut != null && parsedOut >= 0.0
                SecondaryButton(
                    text = "Save model price",
                    enabled = canSavePrice,
                    onClick = {
                        if (parsedIn != null && parsedOut != null) {
                            onUpsertModelPrice(
                                priceModelDraft.trim(),
                                ModelPriceEntry(
                                    inputPerMillionUsd = parsedIn,
                                    cachedInputPerMillionUsd = parsedCached,
                                    outputPerMillionUsd = parsedOut
                                )
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth().testTag("save_model_price_btn")
                )
                if (prefs.modelPriceTable.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        prefs.modelPriceTable.entries.sortedBy { it.key.lowercase() }.forEach { (mId, entry) ->
                            Surface(
                                shape = AdvancedControlShape,
                                color = colors.panelAlt,
                                border = BorderStroke(1.dp, colors.hairline),
                                tonalElevation = 0.dp,
                                shadowElevation = 0.dp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        priceModelDraft = mId
                                        priceInputDraft = entry.inputPerMillionUsd.toString()
                                        priceCachedDraft = entry.cachedInputPerMillionUsd.toString()
                                        priceOutputDraft = entry.outputPerMillionUsd.toString()
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(mId, style = MonoMetaTextStyle, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            text = "In $${entry.inputPerMillionUsd} · Cached $${entry.cachedInputPerMillionUsd} · Out $${entry.outputPerMillionUsd} / 1M",
                                            style = MonoMetaTextStyle,
                                            color = colors.textMuted,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    IconAction(
                                        icon = Icons.Filled.Delete,
                                        tooltip = "Remove price",
                                        onClick = { onRemoveModelPrice(mId) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4. Code intelligence
        item {
            CollapsibleAdvancedSection(
                title = "Code intelligence",
                subtitle = if (prefs.repoMapEnabled) "Repo map ${prefs.repoMapMaxTokens} tok" else "Repo map off",
                expanded = codeIntelExpanded,
                onToggle = { codeIntelExpanded = !codeIntelExpanded },
                headerTestTag = "advanced_section_code_intel"
            ) {
                AdvancedToggleRow(
                    title = "Repo map & symbol tools",
                    subtitle = "Indexes workspace symbols and enables search_symbols / find_references.",
                    checked = prefs.repoMapEnabled,
                    onCheckedChange = onSetRepoMapEnabled,
                    toggleTestTag = "repo_map_enabled_switch"
                )
                if (prefs.repoMapEnabled) {
                    Spacer(Modifier.height(8.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Map budget:", style = MaterialTheme.typography.labelMedium, color = colors.textMuted)
                        listOf(512, 1_024, 2_048).forEach { budget ->
                            Chip(
                                label = "$budget tok",
                                variant = if (prefs.repoMapMaxTokens == budget) ChipVariant.Selected else ChipVariant.Neutral,
                                onClick = { onSetRepoMapMaxTokens(budget) },
                                modifier = Modifier.testTag("repo_map_budget_$budget")
                            )
                        }
                    }
                }
                HorizontalDivider(color = colors.hairline, thickness = 1.dp, modifier = Modifier.padding(vertical = 10.dp))
                AdvancedToggleRow(
                    title = "Web fetch (HTTPS only)",
                    subtitle = "Fetches public HTTPS pages and asks once per domain in Ask mode.",
                    checked = prefs.webFetchEnabled,
                    onCheckedChange = onSetWebFetchEnabled,
                    toggleTestTag = "web_fetch_enabled_switch"
                )
            }
        }

        // 5. Hooks
        item {
            CollapsibleAdvancedSection(
                title = "Hooks",
                subtitle = if (prefs.hooksEnabled) "On · ${prefs.approvedProjectHooksHashes.size} trusted" else "Off (default)",
                expanded = hooksExpanded,
                onToggle = { hooksExpanded = !hooksExpanded },
                headerTestTag = "advanced_section_hooks"
            ) {
                AdvancedToggleRow(
                    title = "Project hooks (.codepilot/hooks.json)",
                    subtitle = "Off by default. Requires approving each project's hooks file before running.",
                    checked = prefs.hooksEnabled,
                    onCheckedChange = onSetHooksEnabled,
                    toggleTestTag = "hooks_enabled_switch"
                )
                if (prefs.approvedProjectHooksHashes.isNotEmpty()) {
                    HorizontalDivider(color = colors.hairline, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
                    Text("Trusted project hook files", style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
                    Spacer(Modifier.height(6.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        prefs.approvedProjectHooksHashes.entries.sortedBy { it.key }.forEach { (projId, hash) ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "${projId.take(10)} · sha256:${hash.take(12)}",
                                    style = MonoMetaTextStyle,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                IconAction(
                                    icon = Icons.Filled.Delete,
                                    tooltip = "Revoke trust",
                                    onClick = { onRevokeProjectHooksHash(projId) }
                                )
                            }
                        }
                    }
                }
            }
        }

        // 6. AI provider Endpoint
        item {
            val providerTitle = activeEntity?.cleanDisplayName(isPrimary = true) ?: activeType.displayName
            val savedEndpoint = activeEntity?.endpointPath?.ifBlank { activeType.defaultEndpoint } ?: activeType.defaultEndpoint
            CollapsibleAdvancedSection(
                title = "AI provider Endpoint",
                subtitle = savedEndpoint,
                expanded = endpointExpanded,
                onToggle = { endpointExpanded = !endpointExpanded },
                headerTestTag = "advanced_section_endpoint"
            ) {
                Text(
                    text = "Override the request path for $providerTitle when using non-standard servers.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = endpointDraft,
                    onValueChange = { endpointDraft = it },
                    label = { Text("Endpoint path") },
                    placeholder = { Text(activeType.defaultEndpoint) },
                    textStyle = MonoMetaTextStyle,
                    singleLine = true,
                    shape = AdvancedControlShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("advanced_provider_endpoint_input")
                )
                Spacer(Modifier.height(10.dp))
                SecondaryButton(
                    text = "Save endpoint",
                    enabled = endpointDraft.trim().isNotEmpty() && endpointDraft.trim() != savedEndpoint,
                    onClick = { onSaveProviderEndpoint(activeType, endpointDraft.trim()) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("advanced_save_endpoint_btn")
                )
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun CollapsibleAdvancedSection(
    title: String,
    subtitle: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    headerTestTag: String,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = FlightDeckTheme.colors
    Panel(contentPadding = PaddingValues(0.dp), modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 56.dp)
                .clickable(onClick = onToggle)
                .padding(horizontal = 16.dp, vertical = 14.dp)
                .testTag(headerTestTag),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MonoMetaTextStyle,
                    color = colors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                imageVector = if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = if (expanded) "Collapse $title" else "Expand $title",
                tint = colors.textMuted,
                modifier = Modifier.size(20.dp)
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
            ) {
                HorizontalDivider(color = colors.hairline, thickness = 1.dp)
                Spacer(Modifier.height(12.dp))
                content()
            }
        }
    }
}

@Composable
private fun AdvancedToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    toggleTestTag: String? = null
) {
    val colors = FlightDeckTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
            Text(text = title, style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
            Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = colors.textMuted)
        }
        Toggle(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = if (toggleTestTag != null) Modifier.testTag(toggleTestTag) else Modifier
        )
    }
}
