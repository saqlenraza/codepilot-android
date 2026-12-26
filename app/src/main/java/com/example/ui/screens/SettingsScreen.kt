package com.example.ui.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.agent.eval.EvalSuiteReport
import com.example.ai.MaskedApiKeyInfo
import com.example.ai.ProviderType
import com.example.ai.activeModelDisplayName
import com.example.ai.cleanDisplayName
import com.example.data.local.ProviderConfigEntity
import com.example.data.prefs.AppPreferences
import com.example.data.prefs.ApprovalMode
import com.example.data.prefs.ModelPriceEntry
import com.example.data.prefs.ReasoningEffort
import com.example.ui.components.Chip
import com.example.ui.components.ChipVariant
import com.example.ui.components.ConfirmDialog
import com.example.ui.components.DestructiveButton
import com.example.ui.components.ErrorBanner
import com.example.ui.components.IconAction
import com.example.ui.components.Panel
import com.example.ui.components.PrimaryButton
import com.example.ui.components.SecondaryButton
import com.example.ui.components.Toggle
import com.example.ui.components.flightDeckContentTransform
import com.example.ui.components.rememberReducedMotion
import com.example.ui.theme.AccentPalette
import com.example.ui.theme.FlightDeckRadii
import com.example.ui.theme.FlightDeckTheme
import com.example.ui.theme.MonoMetaTextStyle
import com.example.ui.theme.ThemeMode
import kotlinx.coroutines.delay
import java.io.File
import java.util.Locale

private val SettingsControlShape = RoundedCornerShape(FlightDeckRadii.Control)
private val SettingsSheetShape = RoundedCornerShape(FlightDeckRadii.Sheet)

private enum class SettingsSection(val title: String) {
    HUB("Settings"),
    PROVIDER("AI provider"),
    FALLBACK("Fallback order"),
    AGENT("Agent behavior"),
    ABOUT("About"),
    DEVELOPER("Developer"),
    ADVANCED("Advanced")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    prefs: AppPreferences,
    providers: List<ProviderConfigEntity>,
    discoveredModels: Map<String, List<String>>,
    isDiscoveringModels: Boolean,
    modelDiscoveryError: String?,
    isTestingConnection: Boolean = false,
    connectionTestMessage: String? = null,
    connectionTestSucceeded: Boolean? = null,
    hasKeyForType: (ProviderType) -> Boolean,
    hasKeyDecryptionErrorForType: (ProviderType) -> Boolean = { false },
    vaultVersion: Int = 0,
    maskedKey: (String) -> String,
    getMaskedKeysForType: (ProviderType) -> List<MaskedApiKeyInfo> = { emptyList() },
    keyCountForProvider: (ProviderConfigEntity) -> Int = { 0 },
    hasGitHubToken: Boolean,
    hasGitHubDecryptionError: Boolean = false,
    gitHubUsername: String = "",
    isVerifyingGitHub: Boolean = false,
    onSelectProviderType: (ProviderType) -> Unit,
    onSaveProvider: (ProviderType, String, String?, String, String?) -> Unit,
    onSaveProviderEndpoint: (ProviderType, String) -> Unit = { _, _ -> },
    onTestProviderConnection: (ProviderType, String, String, String?) -> Unit = { _, _, _, _ -> },
    onAddBackupKeyForType: (ProviderType, String, String) -> Unit = { _, _, _ -> },
    onAddBackupKeyForProvider: (String, String, String) -> Unit = { _, _, _ -> },
    onPromoteApiKey: (String, String) -> Unit = { _, _ -> },
    onRemoveApiKey: (String, String) -> Unit = { _, _ -> },
    onSetFallbackEnabled: (Boolean) -> Unit = {},
    onToggleProviderFallback: (String, Boolean) -> Unit = { _, _ -> },
    onMoveProviderPriority: (String, Boolean) -> Unit = { _, _ -> },
    onAddFallbackProvider: (String, ProviderType, String, String, String?) -> Unit = { _, _, _, _, _ -> },
    onDeleteFallbackProvider: (String) -> Unit = {},
    onDiscoverModels: (ProviderType, String, String?, Boolean) -> Unit,
    onSetThemeMode: (ThemeMode) -> Unit,
    onSetAccentPalette: (AccentPalette) -> Unit = {},
    onSetApprovalMode: (ApprovalMode) -> Unit,
    onSetAllowAllPermissions: (Boolean) -> Unit,
    onSetReasoningEffort: (ReasoningEffort) -> Unit,
    onSetAutoCheckpoint: (Boolean) -> Unit,
    onSetAutoVerifyEdits: (Boolean) -> Unit = {},
    onSetAutoCompactContext: (Boolean) -> Unit = {},
    onSetCompactPromptModeEnabled: (Boolean) -> Unit = {},
    onSetDefaultContextBudgetTokens: (Int) -> Unit = {},
    onSetModelContextBudget: (String, Int) -> Unit = { _, _ -> },
    onSetToolOutputMaxTokens: (Int) -> Unit = {},
    onSetProgressNotesEnabled: (Boolean) -> Unit = {},
    onSetPromptCachingEnabled: (Boolean) -> Unit = {},
    onSetTaskTokenBudget: (Int) -> Unit = {},
    onUpsertModelPrice: (String, ModelPriceEntry) -> Unit = { _, _ -> },
    onRemoveModelPrice: (String) -> Unit = {},
    onSetSubagentsEnabled: (Boolean) -> Unit = {},
    onSetHelperModelId: (String) -> Unit = {},
    onSetAutoReviewEnabled: (Boolean) -> Unit = {},
    onSetBigTaskModeEnabled: (Boolean) -> Unit = {},
    onAddAllowCommandPattern: (String) -> Unit = {},
    onRemoveAllowCommandPattern: (String) -> Unit = {},
    onAddDenyCommandPattern: (String) -> Unit = {},
    onRemoveDenyCommandPattern: (String) -> Unit = {},
    onResetDefaultDenyRules: () -> Unit = {},
    onRemoveProjectAllowedCapability: (String, String) -> Unit = { _, _ -> },
    onRemoveAllowedWebDomain: (String) -> Unit = {},
    onSetHooksEnabled: (Boolean) -> Unit = {},
    onRevokeProjectHooksHash: (String) -> Unit = {},
    onSetRepoMapEnabled: (Boolean) -> Unit = {},
    onSetRepoMapMaxTokens: (Int) -> Unit = {},
    onSetWebFetchEnabled: (Boolean) -> Unit = {},
    onSetVoiceAnnouncementsEnabled: (Boolean) -> Unit,
    onSetBackgroundExecutionEnabled: (Boolean) -> Unit,
    onSaveGitHubToken: (String, String) -> Unit,
    onDisconnectGitHub: () -> Unit = {},
    onClearAllKeys: () -> Unit,
    onWipeLocalData: () -> Unit,
    evalRunning: Boolean = false,
    evalProgressText: String = "",
    latestEvalReport: EvalSuiteReport? = null,
    evalHistory: List<EvalSuiteReport> = emptyList(),
    onSetDeveloperModeEnabled: (Boolean) -> Unit = {},
    onRunAgentEvals: () -> Unit = {},
    onCancelAgentEvals: () -> Unit = {}
) {
    val context = LocalContext.current
    val colors = FlightDeckTheme.colors
    val reducedMotion = rememberReducedMotion()
    var currentSection by remember { mutableStateOf(SettingsSection.HUB) }

    LaunchedEffect(prefs.developerModeEnabled) {
        if (!prefs.developerModeEnabled &&
            (currentSection == SettingsSection.DEVELOPER || currentSection == SettingsSection.ADVANCED)
        ) {
            currentSection = SettingsSection.HUB
        }
    }

    BackHandler(enabled = currentSection != SettingsSection.HUB) {
        currentSection = if (currentSection == SettingsSection.FALLBACK) {
            SettingsSection.PROVIDER
        } else {
            SettingsSection.HUB
        }
    }

    val activeEntity = providers.firstOrNull()
    val activeType = activeEntity?.let { ProviderType.fromId(it.providerType) } ?: ProviderType.OPENAI_COMPATIBLE

    var selectedType by remember(activeType) { mutableStateOf(activeType) }
    val selectedEntity = providers.firstOrNull { it.providerType == selectedType.id }

    var baseUrl by remember(selectedType, selectedEntity?.id) {
        mutableStateOf(selectedEntity?.baseUrl?.ifBlank { selectedType.defaultBaseUrl } ?: selectedType.defaultBaseUrl)
    }
    var modelId by remember(selectedType, selectedEntity?.id) {
        mutableStateOf(selectedEntity?.modelId ?: "")
    }
    var apiKeyDraft by remember(selectedType) { mutableStateOf("") }

    var providerMenuOpen by remember { mutableStateOf(false) }
    var showModelPickerDialog by remember { mutableStateOf(false) }
    var showGitHubDialog by remember { mutableStateOf(false) }
    var showClearKeysConfirm by remember { mutableStateOf(false) }
    var showResetConfirm by remember { mutableStateOf(false) }
    var showFullAccessConfirm by remember { mutableStateOf(false) }
    var versionTapCount by remember { mutableIntStateOf(0) }

    LaunchedEffect(activeType) {
        selectedType = activeType
    }

    val keyAlias = selectedEntity?.keyAlias?.ifBlank { "key_provider_${selectedType.id.lowercase()}" }
        ?: "key_provider_${selectedType.id.lowercase()}"
    val keyConfigured = remember(selectedType, providers, vaultVersion) { hasKeyForType(selectedType) }
    val keyDecryptionError = remember(selectedType, providers, vaultVersion) {
        hasKeyDecryptionErrorForType(selectedType)
    }
    val activeKeyReady = remember(activeType, providers, vaultVersion) { hasKeyForType(activeType) }
    val activeKeyError = remember(activeType, providers, vaultVersion) { hasKeyDecryptionErrorForType(activeType) }

    val fetchedModels = remember(selectedType, discoveredModels) {
        discoveredModels[selectedType.id].orEmpty()
    }

    LaunchedEffect(selectedType, baseUrl, apiKeyDraft, keyConfigured) {
        val cleanUrl = baseUrl.trim()
        val hasValidUrl = (cleanUrl.startsWith("http://") || cleanUrl.startsWith("https://")) && cleanUrl.length >= 12
        val hasCredentials = !selectedType.requiresApiKey || apiKeyDraft.trim().length >= 8 || keyConfigured
        if (hasValidUrl && hasCredentials) {
            delay(650)
            onDiscoverModels(
                selectedType,
                cleanUrl,
                apiKeyDraft.trim().takeIf { it.isNotEmpty() },
                true
            )
        }
    }

    LaunchedEffect(selectedType, fetchedModels) {
        if (fetchedModels.isEmpty()) return@LaunchedEffect
        val isStaleOrMissing = modelId.isBlank() ||
            (modelId !in fetchedModels && (modelId == selectedType.defaultModel || modelId == "gemini-2.5-flash"))
        if (isStaleOrMissing) {
            modelId = pickPreferredLiveModel(selectedType, fetchedModels)
        }
    }

    val effectivePermissionMode = if (prefs.allowAllPermissions) ApprovalMode.FULL_ACCESS else prefs.approvalMode

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.canvas)
    ) {
        // Top Header (Hub title vs Sub-screen back bar)
        if (currentSection == SettingsSection.HUB) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.panel)
                    .padding(horizontal = 20.dp, vertical = 16.dp)
            ) {
                Text(
                    text = "Settings",
                    style = MaterialTheme.typography.headlineLarge,
                    color = colors.textPrimary
                )
            }
            HorizontalDivider(color = colors.hairline, thickness = 1.dp)
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.panel)
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconAction(
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    tooltip = "Back",
                    onClick = {
                        currentSection = if (currentSection == SettingsSection.FALLBACK) {
                            SettingsSection.PROVIDER
                        } else {
                            SettingsSection.HUB
                        }
                    },
                    modifier = Modifier.testTag("settings_back_btn")
                )
                Text(
                    text = currentSection.title,
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
            HorizontalDivider(color = colors.hairline, thickness = 1.dp)
        }

        AnimatedContent(
            targetState = currentSection,
            transitionSpec = { flightDeckContentTransform(reducedMotion) },
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            label = "settings_section_content"
        ) { section ->
            when (section) {
                SettingsSection.HUB -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 680.dp)
                            .testTag("settings_hub_list"),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        item {
                            Panel(contentPadding = PaddingValues(0.dp), modifier = Modifier.fillMaxWidth()) {
                                val providerSummary = activeEntity?.cleanDisplayName(isPrimary = true) ?: activeType.displayName
                                val activeModelName = activeEntity?.activeModelDisplayName() ?: activeType.defaultModel
                                SettingsDrillRow(
                                    title = "AI provider",
                                    subtitle = "$providerSummary · $activeModelName",
                                    subtitleMono = true,
                                    badgeLabel = when {
                                        activeKeyError -> "Re-enter key"
                                        activeKeyReady || !activeType.requiresApiKey -> "Ready"
                                        else -> "Key needed"
                                    },
                                    badgeVariant = when {
                                        activeKeyError -> ChipVariant.Error
                                        activeKeyReady || !activeType.requiresApiKey -> ChipVariant.Success
                                        else -> ChipVariant.Caution
                                    },
                                    onClick = { currentSection = SettingsSection.PROVIDER },
                                    modifier = Modifier.testTag("settings_row_provider")
                                )

                                HorizontalDivider(color = colors.hairline, thickness = 1.dp)

                                val permLabel = when (effectivePermissionMode) {
                                    ApprovalMode.PLAN -> "Plan"
                                    ApprovalMode.ASK -> "Ask"
                                    ApprovalMode.AUTO_EDIT -> "Auto edit"
                                    ApprovalMode.FULL_ACCESS -> "Full access"
                                }
                                SettingsDrillRow(
                                    title = "Agent behavior",
                                    subtitle = "Approval, background tasks, snapshots, and checks",
                                    badgeLabel = permLabel,
                                    badgeVariant = if (effectivePermissionMode == ApprovalMode.FULL_ACCESS) {
                                        ChipVariant.Caution
                                    } else {
                                        ChipVariant.Neutral
                                    },
                                    onClick = { currentSection = SettingsSection.AGENT },
                                    modifier = Modifier.testTag("settings_row_agent")
                                )
                            }
                        }

                        // Appearance (inline on main Settings screen)
                        item {
                            Panel(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_section_appearance")
                            ) {
                                Text(
                                    text = "Appearance",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = colors.textPrimary
                                )
                                Spacer(Modifier.height(10.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ThemeMode.entries.forEach { mode ->
                                        val label = when (mode) {
                                            ThemeMode.DARK -> "Dark"
                                            ThemeMode.LIGHT -> "Light"
                                            ThemeMode.SYSTEM -> "System"
                                        }
                                        Chip(
                                            label = label,
                                            variant = if (prefs.themeMode == mode) ChipVariant.Selected else ChipVariant.Neutral,
                                            onClick = { onSetThemeMode(mode) },
                                            modifier = Modifier.testTag("theme_mode_${mode.name.lowercase()}")
                                        )
                                    }
                                }
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    text = "Accent",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.textMuted
                                )
                                Spacer(Modifier.height(8.dp))
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    AccentPalette.selectableEntries.forEach { palette ->
                                        val isSelected = prefs.accentPalette == palette ||
                                            (palette == AccentPalette.CARBON_AMBER && prefs.accentPalette == AccentPalette.DYNAMIC)
                                        Surface(
                                            onClick = { onSetAccentPalette(palette) },
                                            shape = SettingsControlShape,
                                            color = if (isSelected) colors.amberTint else colors.panelAlt,
                                            border = BorderStroke(
                                                width = 1.dp,
                                                color = if (isSelected) colors.amber else colors.hairline
                                            ),
                                            tonalElevation = 0.dp,
                                            shadowElevation = 0.dp,
                                            modifier = Modifier
                                                .defaultMinSize(minHeight = 36.dp)
                                                .testTag("accent_palette_${palette.name.lowercase()}")
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(8.dp)
                                                        .clip(CircleShape)
                                                        .background(palette.swatch)
                                                )
                                                Text(
                                                    text = palette.label,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = if (isSelected) colors.onAmberTint else colors.textMuted,
                                                    maxLines = 1
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // GitHub (inline on main Settings screen, below Appearance)
                        item {
                            Panel(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_section_github")
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "GitHub",
                                            style = MaterialTheme.typography.titleMedium,
                                            color = colors.textPrimary
                                        )
                                        Text(
                                            text = if (hasGitHubToken) {
                                                if (gitHubUsername.isNotBlank()) "@$gitHubUsername · Push, pull, and create repos"
                                                else "Connected for push, pull, and creating repos."
                                            } else {
                                                "Add a Personal Access Token to push and create repos."
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.textMuted
                                        )
                                    }
                                    if (isVerifyingGitHub) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            strokeWidth = 2.dp,
                                            color = colors.amber
                                        )
                                    } else if (hasGitHubToken) {
                                        Chip(label = "Connected", variant = ChipVariant.Success, showDot = true)
                                    }
                                }

                                if (hasGitHubDecryptionError) {
                                    Spacer(Modifier.height(10.dp))
                                    ErrorBanner(
                                        message = "Saved GitHub token could not be decrypted.",
                                        fixHint = "Tap Connect GitHub to enter your token again."
                                    )
                                }

                                Spacer(Modifier.height(12.dp))
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    PrimaryButton(
                                        text = if (hasGitHubToken) "Update account" else "Connect GitHub",
                                        enabled = !isVerifyingGitHub,
                                        onClick = { showGitHubDialog = true },
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("settings_connect_github_btn")
                                    )
                                    if (hasGitHubToken) {
                                        DestructiveButton(
                                            text = "Disconnect",
                                            filled = false,
                                            enabled = !isVerifyingGitHub,
                                            onClick = onDisconnectGitHub,
                                            modifier = Modifier.testTag("settings_disconnect_github_btn")
                                        )
                                    }
                                }
                            }
                        }

                        // Data and security / Clear keys (inline on main Settings screen)
                        item {
                            Panel(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("settings_section_data_security")
                            ) {
                                Text(
                                    text = "Data and security",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = colors.textPrimary
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "API keys and tokens are encrypted on device with Android Keystore.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textMuted
                                )
                                Spacer(Modifier.height(12.dp))
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    SecondaryButton(
                                        text = "Clear all keys",
                                        onClick = { showClearKeysConfirm = true },
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("clear_all_keys_btn")
                                    )
                                    DestructiveButton(
                                        text = "Reset app data",
                                        filled = false,
                                        onClick = { showResetConfirm = true },
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("wipe_local_data_btn")
                                    )
                                }
                            }
                        }

                        if (prefs.developerModeEnabled) {
                            item {
                                Panel(contentPadding = PaddingValues(0.dp), modifier = Modifier.fillMaxWidth()) {
                                    val evalSubtitle = when {
                                        evalRunning -> evalProgressText.ifBlank { "Running agent evals..." }
                                        latestEvalReport != null ->
                                            "Last run: ${latestEvalReport.passedCount}/${latestEvalReport.totalCount} passed"
                                        else -> "Agent evals and diagnostics"
                                    }
                                    SettingsDrillRow(
                                        title = "Developer",
                                        subtitle = evalSubtitle,
                                        badgeLabel = when {
                                            evalRunning -> "Running"
                                            latestEvalReport != null -> "${latestEvalReport.passedCount}/${latestEvalReport.totalCount}"
                                            else -> null
                                        },
                                        badgeVariant = if (evalRunning) ChipVariant.Selected else ChipVariant.Neutral,
                                        onClick = { currentSection = SettingsSection.DEVELOPER },
                                        modifier = Modifier.testTag("settings_row_developer")
                                    )
                                    HorizontalDivider(color = colors.hairline, thickness = 1.dp)
                                    SettingsDrillRow(
                                        title = "Advanced",
                                        subtitle = "Rules, subagents, context, hooks, and endpoint",
                                        onClick = { currentSection = SettingsSection.ADVANCED },
                                        modifier = Modifier.testTag("settings_row_advanced")
                                    )
                                }
                            }
                        }

                        // About (always at the very bottom)
                        item {
                            Panel(contentPadding = PaddingValues(0.dp), modifier = Modifier.fillMaxWidth()) {
                                SettingsDrillRow(
                                    title = "About",
                                    subtitle = "CodePilot ${BuildConfig.VERSION_NAME}",
                                    onClick = { currentSection = SettingsSection.ABOUT },
                                    modifier = Modifier.testTag("settings_row_about")
                                )
                            }
                        }

                        item { Spacer(Modifier.height(16.dp)) }
                    }
                }

                SettingsSection.PROVIDER -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 680.dp)
                            .testTag("settings_provider_list"),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        item {
                            Panel(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = "Provider",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.textMuted
                                )
                                Spacer(Modifier.height(8.dp))

                                Box(modifier = Modifier.fillMaxWidth()) {
                                    Surface(
                                        shape = SettingsControlShape,
                                        color = colors.panelAlt,
                                        border = BorderStroke(1.dp, colors.hairline),
                                        tonalElevation = 0.dp,
                                        shadowElevation = 0.dp,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(SettingsControlShape)
                                            .clickable { providerMenuOpen = true }
                                            .testTag("provider_dropdown_btn")
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 14.dp, vertical = 14.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(8.dp)
                                                    .clip(CircleShape)
                                                    .background(if (keyConfigured) colors.success else colors.textMuted)
                                            )
                                            Spacer(Modifier.width(10.dp))
                                            Text(
                                                text = selectedType.displayName,
                                                style = MaterialTheme.typography.titleSmall,
                                                color = colors.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Icon(
                                                Icons.Filled.KeyboardArrowDown,
                                                contentDescription = "Select provider",
                                                tint = colors.textMuted
                                            )
                                        }
                                    }

                                    DropdownMenu(
                                        expanded = providerMenuOpen,
                                        onDismissRequest = { providerMenuOpen = false },
                                        containerColor = colors.panelAlt,
                                        modifier = Modifier.fillMaxWidth(0.85f)
                                    ) {
                                        ProviderType.entries.forEach { type ->
                                            val ready = hasKeyForType(type)
                                            DropdownMenuItem(
                                                text = {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                    ) {
                                                        Box(
                                                            modifier = Modifier
                                                                .size(7.dp)
                                                                .clip(CircleShape)
                                                                .background(if (ready) colors.success else colors.hairline)
                                                        )
                                                        Text(type.displayName, color = colors.textPrimary)
                                                    }
                                                },
                                                trailingIcon = {
                                                    if (type == selectedType) {
                                                        Icon(
                                                            Icons.Filled.Check,
                                                            contentDescription = null,
                                                            tint = colors.amber,
                                                            modifier = Modifier.size(16.dp)
                                                        )
                                                    }
                                                },
                                                onClick = {
                                                    providerMenuOpen = false
                                                    selectedType = type
                                                    apiKeyDraft = ""
                                                    onSelectProviderType(type)
                                                }
                                            )
                                        }
                                    }
                                }

                                Spacer(Modifier.height(12.dp))

                                OutlinedTextField(
                                    value = baseUrl,
                                    onValueChange = { baseUrl = it },
                                    label = { Text("Base URL") },
                                    placeholder = { Text("https://api.example.com/v1") },
                                    textStyle = MonoMetaTextStyle,
                                    singleLine = true,
                                    shape = SettingsControlShape,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("provider_base_url_input")
                                )

                                if (selectedType.requiresApiKey) {
                                    Spacer(Modifier.height(10.dp))
                                    OutlinedTextField(
                                        value = apiKeyDraft,
                                        onValueChange = { apiKeyDraft = it },
                                        label = {
                                            Text(
                                                if (keyConfigured) {
                                                    "API key (${maskedKey(keyAlias)})"
                                                } else {
                                                    "API key"
                                                }
                                            )
                                        },
                                        visualTransformation = PasswordVisualTransformation(),
                                        singleLine = true,
                                        shape = SettingsControlShape,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("provider_api_key_input")
                                    )
                                    if (keyDecryptionError) {
                                        Spacer(Modifier.height(8.dp))
                                        ErrorBanner(
                                            message = "Please re-enter your API key.",
                                            fixHint = "Saved key could not be decrypted after a Keystore reset.",
                                            modifier = Modifier.testTag("provider_keystore_reset_notice")
                                        )
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    val providerKeys = remember(selectedType, providers, vaultVersion) {
                                        getMaskedKeysForType(selectedType)
                                    }
                                    val targetProviderId = selectedEntity?.id ?: "provider_${selectedType.id.lowercase()}"
                                    ProviderKeyPoolPanel(
                                        providerName = selectedType.displayName,
                                        keys = providerKeys,
                                        onAddBackupKey = { label, rawKey ->
                                            onAddBackupKeyForType(selectedType, label, rawKey)
                                        },
                                        onPromoteKey = { keyId ->
                                            onPromoteApiKey(targetProviderId, keyId)
                                        },
                                        onRemoveKey = { keyId ->
                                            onRemoveApiKey(targetProviderId, keyId)
                                        }
                                    )
                                }

                                Spacer(Modifier.height(12.dp))
                                HorizontalDivider(color = colors.hairline, thickness = 1.dp)
                                Spacer(Modifier.height(12.dp))

                                Text(
                                    text = "Model",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.textMuted
                                )
                                Spacer(Modifier.height(8.dp))

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Surface(
                                        shape = SettingsControlShape,
                                        color = colors.panelAlt,
                                        border = BorderStroke(1.dp, colors.hairline),
                                        tonalElevation = 0.dp,
                                        shadowElevation = 0.dp,
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(SettingsControlShape)
                                            .clickable(enabled = fetchedModels.isNotEmpty()) {
                                                showModelPickerDialog = true
                                            }
                                            .testTag("fetched_model_selector_btn")
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 14.dp, vertical = 14.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = when {
                                                        isDiscoveringModels -> "Fetching models..."
                                                        modelId.isNotBlank() -> modelId
                                                        fetchedModels.isNotEmpty() -> "Choose model (${fetchedModels.size})"
                                                        else -> "No models fetched yet"
                                                    },
                                                    style = if (modelId.isNotBlank() && !isDiscoveringModels) {
                                                        MonoMetaTextStyle
                                                    } else {
                                                        MaterialTheme.typography.bodyMedium
                                                    },
                                                    color = if (modelId.isNotBlank()) colors.textPrimary else colors.textMuted,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                if (fetchedModels.isNotEmpty()) {
                                                    Text(
                                                        text = "${fetchedModels.size} live models available",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = colors.success
                                                    )
                                                }
                                            }
                                            if (isDiscoveringModels) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(16.dp),
                                                    strokeWidth = 2.dp,
                                                    color = colors.amber
                                                )
                                            } else {
                                                Icon(
                                                    Icons.Filled.KeyboardArrowDown,
                                                    contentDescription = "Choose live model",
                                                    tint = colors.textMuted
                                                )
                                            }
                                        }
                                    }

                                    IconAction(
                                        icon = Icons.Filled.Refresh,
                                        tooltip = "Fetch live models",
                                        enabled = !isDiscoveringModels && baseUrl.isNotBlank(),
                                        onClick = {
                                            onDiscoverModels(
                                                selectedType,
                                                baseUrl,
                                                apiKeyDraft.trim().takeIf { it.isNotEmpty() },
                                                false
                                            )
                                        },
                                        modifier = Modifier.testTag("discover_models_btn")
                                    )
                                }

                                if (!modelDiscoveryError.isNullOrBlank()) {
                                    Spacer(Modifier.height(8.dp))
                                    ErrorBanner(
                                        message = modelDiscoveryError,
                                        fixHint = "Check your Base URL and API key, or enter a model ID below."
                                    )
                                }

                                Spacer(Modifier.height(10.dp))

                                OutlinedTextField(
                                    value = modelId,
                                    onValueChange = { modelId = it },
                                    label = { Text("Model ID") },
                                    placeholder = { Text("Enter or pick a live model ID") },
                                    textStyle = MonoMetaTextStyle,
                                    singleLine = true,
                                    shape = SettingsControlShape,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("provider_model_input")
                                )

                                if (!connectionTestMessage.isNullOrBlank()) {
                                    Spacer(Modifier.height(10.dp))
                                    Text(
                                        text = connectionTestMessage,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (connectionTestSucceeded == true) colors.success else colors.error,
                                        modifier = Modifier.testTag("connection_test_result")
                                    )
                                }

                                Spacer(Modifier.height(14.dp))

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    SecondaryButton(
                                        text = if (isTestingConnection) "Testing..." else "Test connection",
                                        enabled = !isTestingConnection && baseUrl.isNotBlank() && modelId.isNotBlank(),
                                        onClick = {
                                            onTestProviderConnection(
                                                selectedType,
                                                baseUrl,
                                                modelId,
                                                apiKeyDraft.takeIf { it.isNotBlank() }
                                            )
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("test_connection_btn")
                                    )
                                    PrimaryButton(
                                        text = "Save provider",
                                        enabled = baseUrl.isNotBlank() && modelId.isNotBlank(),
                                        onClick = {
                                            onSaveProvider(
                                                selectedType,
                                                baseUrl,
                                                null,
                                                modelId,
                                                apiKeyDraft.takeIf { it.isNotBlank() }
                                            )
                                            apiKeyDraft = ""
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("save_provider_btn")
                                    )
                                }
                            }
                        }

                        item {
                            val enabledCount = providers.count { it.isEnabled || it.priorityOrder == 0 }
                            Panel(contentPadding = PaddingValues(0.dp), modifier = Modifier.fillMaxWidth()) {
                                SettingsDrillRow(
                                    title = "Fallback order",
                                    subtitle = if (prefs.routing.fallbackEnabled) {
                                        "On · $enabledCount provider${if (enabledCount == 1) "" else "s"}"
                                    } else {
                                        "Off · primary provider only"
                                    },
                                    badgeLabel = if (prefs.routing.fallbackEnabled) "On" else "Off",
                                    badgeVariant = if (prefs.routing.fallbackEnabled) ChipVariant.Selected else ChipVariant.Neutral,
                                    onClick = { currentSection = SettingsSection.FALLBACK },
                                    modifier = Modifier.testTag("settings_row_fallback")
                                )
                            }
                        }
                    }
                }

                SettingsSection.FALLBACK -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 680.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        item {
                            FallbackChainCard(
                                providers = providers,
                                fallbackEnabled = prefs.routing.fallbackEnabled,
                                vaultVersion = vaultVersion,
                                keyCountForProvider = keyCountForProvider,
                                onSetFallbackEnabled = onSetFallbackEnabled,
                                onToggleProviderEnabled = onToggleProviderFallback,
                                onMoveProviderPriority = onMoveProviderPriority,
                                onAddKeyToProvider = onAddBackupKeyForProvider,
                                onAddFallbackProvider = onAddFallbackProvider,
                                onDeleteFallbackProvider = onDeleteFallbackProvider
                            )
                        }
                    }
                }

                SettingsSection.AGENT -> {
                    // Normal Agent behavior screen: ONLY these 5 controls, in exact order.
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 680.dp)
                            .testTag("settings_agent_behavior_list"),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        // 1. Approval mode
                        item {
                            Panel(
                                borderColor = if (effectivePermissionMode == ApprovalMode.FULL_ACCESS) {
                                    colors.cautionOutline
                                } else {
                                    colors.hairline
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("agent_control_approval_mode")
                            ) {
                                Text(
                                    text = "Approval mode",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = colors.textPrimary
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "Choose when the agent asks before making changes.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textMuted
                                )
                                Spacer(Modifier.height(12.dp))

                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ApprovalMode.entries.forEach { mode ->
                                        val isSelected = effectivePermissionMode == mode
                                        val isFull = mode == ApprovalMode.FULL_ACCESS
                                        val desc = when (mode) {
                                            ApprovalMode.PLAN -> "Read-only mode that never edits files or runs commands."
                                            ApprovalMode.ASK -> "Asks before editing files or running commands."
                                            ApprovalMode.AUTO_EDIT -> "Edits files in this project without asking."
                                            ApprovalMode.FULL_ACCESS -> "Runs edits and commands without prompts."
                                        }
                                        val rowBorder = when {
                                            isSelected && isFull -> colors.cautionOutline
                                            isSelected -> colors.amber
                                            else -> colors.hairline
                                        }
                                        val rowBg = when {
                                            isSelected && isFull -> colors.cautionTint
                                            isSelected -> colors.amberTint
                                            else -> colors.panelAlt
                                        }
                                        Surface(
                                            onClick = {
                                                if (isFull && effectivePermissionMode != ApprovalMode.FULL_ACCESS) {
                                                    showFullAccessConfirm = true
                                                } else {
                                                    onSetApprovalMode(mode)
                                                    onSetAllowAllPermissions(isFull)
                                                }
                                            },
                                            shape = SettingsControlShape,
                                            color = rowBg,
                                            border = BorderStroke(1.dp, rowBorder),
                                            tonalElevation = 0.dp,
                                            shadowElevation = 0.dp,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("permission_mode_${mode.name.lowercase()}")
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                                            ) {
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        text = when (mode) {
                                                            ApprovalMode.PLAN -> "Plan"
                                                            ApprovalMode.ASK -> "Ask"
                                                            ApprovalMode.AUTO_EDIT -> "Auto edit"
                                                            ApprovalMode.FULL_ACCESS -> "Full access"
                                                        },
                                                        style = MaterialTheme.typography.titleSmall,
                                                        color = if (isFull && isSelected) colors.caution else colors.textPrimary
                                                    )
                                                    Text(
                                                        text = desc,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = colors.textMuted
                                                    )
                                                }
                                                if (isSelected) {
                                                    Icon(
                                                        Icons.Filled.Check,
                                                        contentDescription = "Selected",
                                                        tint = if (isFull) colors.caution else colors.amber,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // 2-5. Run in background, Snapshot before edits, Voice alert, Check my code after edits
                        item {
                            Panel(modifier = Modifier.fillMaxWidth()) {
                                SettingsToggleRow(
                                    title = "Run in background",
                                    subtitle = "Keeps active tasks running when you switch apps.",
                                    checked = prefs.backgroundExecutionEnabled,
                                    onCheckedChange = onSetBackgroundExecutionEnabled,
                                    toggleTestTag = "background_execution_switch"
                                )
                                HorizontalDivider(
                                    color = colors.hairline,
                                    thickness = 1.dp,
                                    modifier = Modifier.padding(vertical = 10.dp)
                                )
                                SettingsToggleRow(
                                    title = "Snapshot before edits",
                                    subtitle = "Saves a restore point before modifying files.",
                                    checked = prefs.autoCheckpointBeforeEdits,
                                    onCheckedChange = onSetAutoCheckpoint,
                                    toggleTestTag = "auto_checkpoint_switch"
                                )
                                HorizontalDivider(
                                    color = colors.hairline,
                                    thickness = 1.dp,
                                    modifier = Modifier.padding(vertical = 10.dp)
                                )
                                SettingsToggleRow(
                                    title = "Voice alert",
                                    subtitle = "Speaks a short notice when a task finishes.",
                                    checked = prefs.voiceAnnouncementsEnabled,
                                    onCheckedChange = onSetVoiceAnnouncementsEnabled,
                                    toggleTestTag = "voice_alert_switch"
                                )
                                HorizontalDivider(
                                    color = colors.hairline,
                                    thickness = 1.dp,
                                    modifier = Modifier.padding(vertical = 10.dp)
                                )
                                SettingsToggleRow(
                                    title = "Check my code after edits",
                                    subtitle = "Runs quick syntax and project checks after edits.",
                                    checked = prefs.autoVerifyEdits,
                                    onCheckedChange = onSetAutoVerifyEdits,
                                    toggleTestTag = "auto_verify_edits_switch"
                                )
                            }
                        }
                    }
                }

                SettingsSection.ABOUT -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 680.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        item {
                            Panel(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = "CodePilot",
                                    style = MaterialTheme.typography.titleLarge,
                                    color = colors.textPrimary
                                )
                                Spacer(Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clip(SettingsControlShape)
                                        .clickable {
                                            if (!prefs.developerModeEnabled) {
                                                versionTapCount++
                                                if (versionTapCount >= 7) {
                                                    versionTapCount = 0
                                                    onSetDeveloperModeEnabled(true)
                                                    Toast.makeText(
                                                        context,
                                                        "Developer mode enabled",
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                }
                                            }
                                        }
                                        .padding(vertical = 8.dp)
                                        .testTag("about_version_row"),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "Version",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = colors.textPrimary
                                    )
                                    Text(
                                        text = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                                        style = MonoMetaTextStyle,
                                        color = colors.textMuted
                                    )
                                }
                                HorizontalDivider(
                                    color = colors.hairline,
                                    thickness = 1.dp,
                                    modifier = Modifier.padding(vertical = 8.dp)
                                )
                                Text(
                                    text = "Your keys stay on this device.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.textMuted
                                )
                            }
                        }
                    }
                }

                SettingsSection.DEVELOPER -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 680.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        item {
                            Panel(modifier = Modifier.fillMaxWidth()) {
                                val providerLabel = activeEntity?.cleanDisplayName(isPrimary = true) ?: activeType.displayName
                                val modelLabel = activeEntity?.activeModelDisplayName() ?: activeType.defaultModel
                                Text(
                                    text = "Agent eval harness",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = colors.textPrimary
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "Runs 12 isolated coding tasks against your active provider ($providerLabel · $modelLabel) and saves results as JSON.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textMuted
                                )
                                if (evalProgressText.isNotBlank()) {
                                    Spacer(Modifier.height(10.dp))
                                    Text(
                                        text = evalProgressText,
                                        style = MonoMetaTextStyle,
                                        color = if (evalRunning) colors.amber else colors.textMuted
                                    )
                                }
                                Spacer(Modifier.height(12.dp))
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    PrimaryButton(
                                        text = if (evalRunning) "Running evals..." else "Run agent evals",
                                        enabled = !evalRunning,
                                        onClick = onRunAgentEvals,
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("run_agent_evals_btn")
                                    )
                                    if (evalRunning) {
                                        DestructiveButton(
                                            text = "Stop",
                                            filled = false,
                                            onClick = onCancelAgentEvals,
                                            modifier = Modifier.testTag("cancel_agent_evals_btn")
                                        )
                                    }
                                }
                            }
                        }

                        if (latestEvalReport != null) {
                            item {
                                val r = latestEvalReport
                                val prev = evalHistory.getOrNull(1)
                                Panel(modifier = Modifier.fillMaxWidth()) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "Latest report (${r.passedCount}/${r.totalCount})",
                                            style = MaterialTheme.typography.titleMedium,
                                            color = colors.textPrimary
                                        )
                                        Chip(
                                            label = if (r.passedCount == r.totalCount) "All passed" else "${r.passedCount}/${r.totalCount}",
                                            variant = if (r.passedCount == r.totalCount) ChipVariant.Success else ChipVariant.Caution
                                        )
                                    }
                                    Spacer(Modifier.height(8.dp))
                                    Text(
                                        text = "Provider: ${r.providerName} · ${r.modelId}\n" +
                                            "Steps: ${r.totalSteps} · Tools: ${r.totalToolCalls} · Time: ${String.format(Locale.US, "%.1fs", r.totalDurationMs / 1000.0)}\n" +
                                            "Tokens: ${r.totalPromptTokens} prompt / ${r.totalOutputTokens} out / ${r.totalCachedTokens} cached",
                                        style = MonoMetaTextStyle,
                                        color = colors.textMuted
                                    )
                                    if (prev != null) {
                                        val passDelta = r.passedCount - prev.passedCount
                                        val tokenDelta = r.totalTokens - prev.totalTokens
                                        val passSign = if (passDelta >= 0) "+$passDelta" else "$passDelta"
                                        val tokSign = if (tokenDelta >= 0) "+$tokenDelta" else "$tokenDelta"
                                        Spacer(Modifier.height(6.dp))
                                        Text(
                                            text = "Vs previous run: $passSign pass · $tokSign tokens",
                                            style = MonoMetaTextStyle,
                                            color = colors.amber
                                        )
                                    }
                                    if (r.savedJsonPath.isNotBlank()) {
                                        Spacer(Modifier.height(6.dp))
                                        Text(
                                            text = "Saved: ${File(r.savedJsonPath).name}",
                                            style = MonoMetaTextStyle,
                                            color = colors.textMuted,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }

                            items(latestEvalReport.results, key = { it.taskId }) { taskResult ->
                                Panel(modifier = Modifier.fillMaxWidth()) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = taskResult.title,
                                                style = MaterialTheme.typography.titleSmall,
                                                color = colors.textPrimary
                                            )
                                            Text(
                                                text = "${taskResult.category} · ${taskResult.steps} steps · ${taskResult.toolCalls} tools · ${String.format(Locale.US, "%.1fs", taskResult.durationMs / 1000.0)}",
                                                style = MonoMetaTextStyle,
                                                color = colors.textMuted
                                            )
                                        }
                                        Chip(
                                            label = if (taskResult.passed) "PASS" else "FAIL",
                                            variant = if (taskResult.passed) ChipVariant.Success else ChipVariant.Error
                                        )
                                    }
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = "Tokens: ${taskResult.promptTokens} in / ${taskResult.outputTokens} out / ${taskResult.cachedTokens} cached",
                                        style = MonoMetaTextStyle,
                                        color = colors.textMuted
                                    )
                                    val detail = taskResult.failureReason ?: taskResult.checkSummary
                                    if (detail.isNotBlank()) {
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            text = detail,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (taskResult.passed) colors.textMuted else colors.error
                                        )
                                    }
                                }
                            }
                        }

                        item {
                            Panel(modifier = Modifier.fillMaxWidth()) {
                                SecondaryButton(
                                    text = "Turn off developer mode",
                                    onClick = { onSetDeveloperModeEnabled(false) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("turn_off_developer_mode_btn")
                                )
                            }
                        }
                    }
                }

                SettingsSection.ADVANCED -> {
                    SettingsAdvancedScreen(
                        prefs = prefs,
                        activeEntity = activeEntity,
                        activeType = activeType,
                        discoveredModels = discoveredModels,
                        onSetReasoningEffort = onSetReasoningEffort,
                        onSetAutoCompactContext = onSetAutoCompactContext,
                        onSetCompactPromptModeEnabled = onSetCompactPromptModeEnabled,
                        onSetDefaultContextBudgetTokens = onSetDefaultContextBudgetTokens,
                        onSetModelContextBudget = onSetModelContextBudget,
                        onSetToolOutputMaxTokens = onSetToolOutputMaxTokens,
                        onSetProgressNotesEnabled = onSetProgressNotesEnabled,
                        onSetPromptCachingEnabled = onSetPromptCachingEnabled,
                        onSetTaskTokenBudget = onSetTaskTokenBudget,
                        onUpsertModelPrice = onUpsertModelPrice,
                        onRemoveModelPrice = onRemoveModelPrice,
                        onSetSubagentsEnabled = onSetSubagentsEnabled,
                        onSetHelperModelId = onSetHelperModelId,
                        onSetAutoReviewEnabled = onSetAutoReviewEnabled,
                        onSetBigTaskModeEnabled = onSetBigTaskModeEnabled,
                        onAddAllowCommandPattern = onAddAllowCommandPattern,
                        onRemoveAllowCommandPattern = onRemoveAllowCommandPattern,
                        onAddDenyCommandPattern = onAddDenyCommandPattern,
                        onRemoveDenyCommandPattern = onRemoveDenyCommandPattern,
                        onResetDefaultDenyRules = onResetDefaultDenyRules,
                        onRemoveProjectAllowedCapability = onRemoveProjectAllowedCapability,
                        onRemoveAllowedWebDomain = onRemoveAllowedWebDomain,
                        onSetHooksEnabled = onSetHooksEnabled,
                        onRevokeProjectHooksHash = onRevokeProjectHooksHash,
                        onSetRepoMapEnabled = onSetRepoMapEnabled,
                        onSetRepoMapMaxTokens = onSetRepoMapMaxTokens,
                        onSetWebFetchEnabled = onSetWebFetchEnabled,
                        onSaveProviderEndpoint = onSaveProviderEndpoint
                    )
                }
            }
        }
    }

    // Searchable Live Model Picker Dialog
    if (showModelPickerDialog) {
        var searchQuery by remember { mutableStateOf("") }
        val filtered = remember(fetchedModels, searchQuery) {
            val q = searchQuery.trim()
            if (q.isEmpty()) fetchedModels else fetchedModels.filter { it.contains(q, ignoreCase = true) }
        }
        AlertDialog(
            onDismissRequest = { showModelPickerDialog = false },
            shape = SettingsSheetShape,
            containerColor = colors.panel,
            tonalElevation = 0.dp,
            title = {
                Text(
                    text = "Select model (${fetchedModels.size})",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.textPrimary
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Search models", color = colors.textMuted) },
                        leadingIcon = {
                            Icon(Icons.Filled.Search, contentDescription = null, tint = colors.textMuted, modifier = Modifier.size(18.dp))
                        },
                        textStyle = MonoMetaTextStyle,
                        singleLine = true,
                        shape = SettingsControlShape,
                        modifier = Modifier.fillMaxWidth()
                    )
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                    ) {
                        items(filtered, key = { it }) { candidate ->
                            val isSelected = candidate == modelId
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(SettingsControlShape)
                                    .clickable {
                                        modelId = candidate
                                        showModelPickerDialog = false
                                    }
                                    .padding(horizontal = 10.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = candidate,
                                    style = MonoMetaTextStyle,
                                    color = if (isSelected) colors.amber else colors.textPrimary,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (isSelected) {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = "Selected",
                                        tint = colors.amber,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            HorizontalDivider(color = colors.hairline.copy(alpha = 0.6f))
                        }
                    }
                }
            },
            confirmButton = { SecondaryButton(text = "Close", onClick = { showModelPickerDialog = false }) }
        )
    }

    if (showGitHubDialog) {
        var user by remember { mutableStateOf(gitHubUsername) }
        var pat by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showGitHubDialog = false },
            shape = SettingsSheetShape,
            containerColor = colors.panel,
            tonalElevation = 0.dp,
            title = {
                Text(
                    text = if (hasGitHubToken) "GitHub account" else "Connect GitHub",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.textPrimary
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Enter a GitHub Personal Access Token (classic with repo scope or fine-grained with Contents read/write). Your username is detected on verify.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted
                    )
                    OutlinedTextField(
                        value = user,
                        onValueChange = { user = it },
                        label = { Text("GitHub username (optional)") },
                        placeholder = { Text("Auto-detected from token") },
                        textStyle = MonoMetaTextStyle,
                        singleLine = true,
                        shape = SettingsControlShape,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = pat,
                        onValueChange = { pat = it },
                        label = { Text(if (hasGitHubToken) "New Personal Access Token" else "Personal Access Token") },
                        placeholder = { Text("ghp_... or github_pat_...") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        shape = SettingsControlShape,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                PrimaryButton(
                    text = "Verify & save",
                    enabled = pat.isNotBlank() || (hasGitHubToken && user.isNotBlank()),
                    onClick = {
                        onSaveGitHubToken(user, pat)
                        showGitHubDialog = false
                    }
                )
            },
            dismissButton = { SecondaryButton(text = "Cancel", onClick = { showGitHubDialog = false }) }
        )
    }

    if (showClearKeysConfirm) {
        ConfirmDialog(
            title = "Clear all stored keys?",
            message = "Removes all encrypted API keys, GitHub token, and MCP tokens from Android Keystore.",
            confirmLabel = "Clear keys",
            destructive = true,
            onConfirm = {
                showClearKeysConfirm = false
                onClearAllKeys()
            },
            onDismiss = { showClearKeysConfirm = false }
        )
    }

    if (showResetConfirm) {
        ConfirmDialog(
            title = "Reset app data?",
            message = "Clears stored keys, chat history, and recent projects. Your actual project folders stay untouched.",
            confirmLabel = "Reset",
            destructive = true,
            onConfirm = {
                showResetConfirm = false
                onWipeLocalData()
            },
            onDismiss = { showResetConfirm = false }
        )
    }

    if (showFullAccessConfirm) {
        ConfirmDialog(
            title = "Enable Full access?",
            message = "CodePilot will edit and delete files, run shell commands, and run Git commands without asking for confirmation first.",
            confirmLabel = "Enable Full access",
            destructive = true,
            onConfirm = {
                showFullAccessConfirm = false
                onSetApprovalMode(ApprovalMode.FULL_ACCESS)
                onSetAllowAllPermissions(true)
            },
            onDismiss = { showFullAccessConfirm = false }
        )
    }
}

@Composable
private fun SettingsDrillRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitleMono: Boolean = false,
    badgeLabel: String? = null,
    badgeVariant: ChipVariant = ChipVariant.Neutral
) {
    val colors = FlightDeckTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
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
                style = if (subtitleMono) MonoMetaTextStyle else MaterialTheme.typography.bodySmall,
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (badgeLabel != null) {
            Chip(label = badgeLabel, variant = badgeVariant)
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = colors.textMuted,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun SettingsToggleRow(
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
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = colors.textPrimary
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted
            )
        }
        Toggle(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = if (toggleTestTag != null) Modifier.testTag(toggleTestTag) else Modifier
        )
    }
}

private fun pickPreferredLiveModel(type: ProviderType, models: List<String>): String {
    if (type == ProviderType.GEMINI) {
        val chatCandidates = models.filter { m ->
            val lower = m.lowercase()
            !lower.contains("embedding") && !lower.contains("imagen") &&
                !lower.contains("veo") && !lower.contains("tts") &&
                !lower.contains("audio") && !lower.contains("aqa")
        }
        return chatCandidates.firstOrNull { it.equals("gemini-3.8-flash", ignoreCase = true) }
            ?: chatCandidates.lastOrNull { it.startsWith("gemini-3", ignoreCase = true) && it.contains("flash", ignoreCase = true) }
            ?: chatCandidates.lastOrNull { it.startsWith("gemini-3", ignoreCase = true) }
            ?: chatCandidates.lastOrNull { it.startsWith("gemini-2.5-pro", ignoreCase = true) }
            ?: chatCandidates.firstOrNull { it.contains("flash", ignoreCase = true) }
            ?: chatCandidates.firstOrNull()
            ?: models.first()
    }
    return models.firstOrNull { it.equals(type.defaultModel, ignoreCase = true) } ?: models.first()
}
