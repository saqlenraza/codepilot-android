package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ai.ProviderType
import com.example.ai.activeModelDisplayName
import com.example.ai.cleanDisplayName
import com.example.ai.formatModelIdForDisplay
import com.example.data.local.ProjectEntity
import com.example.data.local.ProviderConfigEntity
import com.example.filesystem.LocalPathValidation
import com.example.filesystem.ProjectTemplate
import com.example.filesystem.WorkspaceFileSystem
import com.example.ui.components.Chip
import com.example.ui.components.ChipVariant
import com.example.ui.components.CodePilotWordmark
import com.example.ui.components.ConfirmDialog
import com.example.ui.components.EmptyState
import com.example.ui.components.ErrorBanner
import com.example.ui.components.IconAction
import com.example.ui.components.Panel
import com.example.ui.components.PrimaryButton
import com.example.ui.components.SecondaryButton
import com.example.ui.components.SectionHeader
import com.example.ui.components.formatRelativeTime
import com.example.ui.icons.AppIcons
import com.example.ui.icons.projectTypeVisualFor
import com.example.ui.theme.CodeTextStyle
import com.example.ui.theme.FlightDeckRadii
import com.example.ui.theme.FlightDeckTheme
import com.example.ui.theme.MonoMetaTextStyle

private val ControlShape = RoundedCornerShape(FlightDeckRadii.Control)
private val SheetTopShape = RoundedCornerShape(
    topStart = FlightDeckRadii.Sheet,
    topEnd = FlightDeckRadii.Sheet
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectsScreen(
    projects: List<ProjectEntity>,
    runningProjectIds: Set<String> = emptySet(),
    providers: List<ProviderConfigEntity> = emptyList(),
    discoveredModels: Map<String, List<String>> = emptyMap(),
    activeProvider: ProviderConfigEntity?,
    hasActiveProviderKey: Boolean,
    hasProviderKey: (ProviderConfigEntity) -> Boolean = { true },
    pathValidation: LocalPathValidation?,
    onValidateAndOpenPath: (String) -> Unit,
    onClearPathValidation: () -> Unit,
    onLaunchSafPicker: (reauthProjectId: String?) -> Unit,
    onCreateStarterProject: (String, ProjectTemplate) -> Unit,
    onImportZipProject: () -> Unit = {},
    onOpenProject: (ProjectEntity) -> Unit,
    onRenameProject: (String, String) -> Unit,
    onRemoveFromRecents: (String) -> Unit,
    onSelectProviderById: (String) -> Unit = {},
    onSelectModelForActiveProvider: (String) -> Unit = {},
    onOpenSettings: () -> Unit,
    showOnboardingOnLaunch: Boolean = false,
    isTestingOnboardingConnection: Boolean = false,
    onboardingTestMessage: String? = null,
    onboardingTestSucceeded: Boolean? = null,
    onValidateOnboardingProvider: (ProviderType, String, String, String?) -> Unit = { _, _, _, _ -> },
    onSaveOnboardingProvider: (ProviderType, String, String, String?) -> Unit = { _, _, _, _ -> },
    onDismissOnboarding: () -> Unit = {}
) {
    val colors = FlightDeckTheme.colors
    val spacing = FlightDeckTheme.spacing

    var showPasteDrawer by remember { mutableStateOf(false) }
    var pastedPath by remember { mutableStateOf("/storage/emulated/0/Download/") }
    var showNewProjectSheet by remember { mutableStateOf(false) }
    var showModelSwitcherSheet by remember { mutableStateOf(false) }
    var showOnboardingSheet by remember(showOnboardingOnLaunch) { mutableStateOf(showOnboardingOnLaunch) }
    var renamingProject by remember { mutableStateOf<ProjectEntity?>(null) }
    var removingProject by remember { mutableStateOf<ProjectEntity?>(null) }

    val modelChipLabel = remember(activeProvider, hasActiveProviderKey) {
        if (!hasActiveProviderKey) {
            "Add API key"
        } else {
            activeProvider?.activeModelDisplayName() ?: "Select model"
        }
    }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp),
            contentPadding = PaddingValues(horizontal = spacing.lg, vertical = spacing.lg),
            verticalArrangement = Arrangement.spacedBy(spacing.lg)
        ) {
            // Flight Deck Header: CodePilot Wordmark + Tappable Active Model Chip
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CodePilotWordmark(markSize = 28.dp)
                    Spacer(Modifier.width(spacing.sm))
                    Surface(
                        onClick = { showModelSwitcherSheet = true },
                        shape = ControlShape,
                        color = if (hasActiveProviderKey) colors.panel else colors.cautionTint,
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (hasActiveProviderKey) colors.hairline else colors.cautionOutline
                        ),
                        tonalElevation = 0.dp,
                        shadowElevation = 0.dp,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 40.dp)
                            .widthIn(max = 196.dp)
                            .testTag("header_provider_pill")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(if (hasActiveProviderKey) colors.success else colors.caution)
                            )
                            Text(
                                text = modelChipLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (hasActiveProviderKey) colors.textPrimary else colors.caution,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            Icon(
                                imageVector = AppIcons.ExpandMore,
                                contentDescription = "Switch model or provider",
                                tint = if (hasActiveProviderKey) colors.textMuted else colors.caution,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            // Quick-start setup banner when active provider lacks a key
            if (!hasActiveProviderKey) {
                item {
                    Panel(
                        modifier = Modifier.fillMaxWidth(),
                        borderColor = colors.amber.copy(alpha = 0.55f),
                        contentPadding = PaddingValues(14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Quick setup (60s)",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colors.textPrimary
                                )
                                Text(
                                    text = "Add a Gemini/OpenRouter/Local key or launch a sample project.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textMuted
                                )
                            }
                            SecondaryButton(
                                text = "Setup",
                                onClick = { showOnboardingSheet = true },
                                modifier = Modifier.testTag("open_onboarding_btn")
                            )
                        }
                    }
                }
            }

            // Action Deck: Primary "Open folder", Secondary "New project" + "Open by path"
            item {
                Column(verticalArrangement = Arrangement.spacedBy(spacing.sm)) {
                    PrimaryButton(
                        text = "Open folder",
                        icon = AppIcons.FolderOpen,
                        onClick = { onLaunchSafPicker(null) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("browse_saf_folder_btn")
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(spacing.sm)
                    ) {
                        SecondaryButton(
                            text = "New project",
                            icon = Icons.Filled.Add,
                            onClick = { showNewProjectSheet = true },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("create_new_project_btn")
                        )
                        val pathDrawerActive = showPasteDrawer || pathValidation != null
                        OutlinedButton(
                            onClick = {
                                showPasteDrawer = !showPasteDrawer
                                if (!showPasteDrawer && pathValidation != null) {
                                    onClearPathValidation()
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("toggle_paste_path_btn"),
                            shape = ControlShape,
                            border = BorderStroke(
                                width = 1.dp,
                                color = if (pathDrawerActive) colors.amber else colors.hairline
                            ),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (pathDrawerActive) colors.amberTint else colors.panel,
                                contentColor = if (pathDrawerActive) colors.onAmberTint else colors.textPrimary
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp)
                        ) {
                            Icon(
                                imageVector = AppIcons.ContentPasteGo,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "Open by path",
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // Collapsible "Open by path" Panel
            item {
                AnimatedVisibility(visible = showPasteDrawer || pathValidation != null) {
                    Panel(
                        modifier = Modifier.fillMaxWidth(),
                        borderColor = colors.amber.copy(alpha = 0.55f),
                        contentPadding = PaddingValues(spacing.md)
                    ) {
                        Text(
                            text = "Folder path",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.textPrimary
                        )
                        Spacer(Modifier.height(spacing.sm))
                        OutlinedTextField(
                            value = pastedPath,
                            onValueChange = {
                                pastedPath = it
                                if (pathValidation != null) onClearPathValidation()
                            },
                            placeholder = {
                                Text(
                                    text = "/storage/emulated/0/Download/MyProject",
                                    style = MonoMetaTextStyle,
                                    color = colors.textMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            textStyle = CodeTextStyle.copy(color = colors.textPrimary),
                            singleLine = true,
                            shape = ControlShape,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = colors.amber,
                                unfocusedBorderColor = colors.hairline,
                                focusedContainerColor = colors.panelAlt,
                                unfocusedContainerColor = colors.panelAlt,
                                cursorColor = colors.amber
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("paste_path_input")
                        )
                        Spacer(Modifier.height(spacing.md))
                        PrimaryButton(
                            text = "Open folder",
                            onClick = { onValidateAndOpenPath(pastedPath) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("open_local_path_btn")
                        )

                        when (pathValidation) {
                            is LocalPathValidation.PermissionDenied -> {
                                Spacer(Modifier.height(spacing.md))
                                ErrorBanner(
                                    message = "Direct path access blocked",
                                    fixHint = "Use Android's folder picker to grant access to this folder.",
                                    actionLabel = "Pick folder",
                                    onAction = { onLaunchSafPicker(null) }
                                )
                            }
                            is LocalPathValidation.NotFound -> {
                                Spacer(Modifier.height(spacing.md))
                                ErrorBanner(
                                    message = "Folder not found",
                                    fixHint = "Check the path spelling or open it with the folder picker."
                                )
                            }
                            is LocalPathValidation.NotDirectory -> {
                                Spacer(Modifier.height(spacing.md))
                                ErrorBanner(
                                    message = "Path points to a file",
                                    fixHint = "Enter the parent folder path instead of a file path."
                                )
                            }
                            is LocalPathValidation.EmptyInput -> {
                                Spacer(Modifier.height(spacing.md))
                                ErrorBanner(
                                    message = "Enter a folder path",
                                    fixHint = "Paste a full path such as /storage/emulated/0/Download/MyProject."
                                )
                            }
                            else -> {}
                        }
                    }
                }
            }

            // Recent Projects Section
            if (projects.isEmpty()) {
                item {
                    EmptyState(
                        title = "No projects yet",
                        description = "Open an existing folder or start a new project on this device.",
                        showBrandMark = true,
                        actionLabel = "New project",
                        onAction = { showNewProjectSheet = true }
                    )
                }
            } else {
                item {
                    SectionHeader(
                        title = "Recent projects",
                        trailing = {
                            Chip(
                                label = "${projects.size}",
                                variant = ChipVariant.Neutral
                            )
                        }
                    )
                }
                item {
                    Panel(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(0.dp)
                    ) {
                        projects.forEachIndexed { index, project ->
                            CompactProjectRow(
                                project = project,
                                isRunning = project.id in runningProjectIds,
                                onOpen = { onOpenProject(project) },
                                onRename = { renamingProject = project },
                                onReauthorize = { onLaunchSafPicker(project.id) },
                                onRemove = { removingProject = project }
                            )
                            if (index < projects.lastIndex) {
                                HorizontalDivider(
                                    color = colors.hairline,
                                    thickness = 1.dp,
                                    modifier = Modifier.padding(start = 66.dp)
                                )
                            }
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(spacing.md)) }
        }
    }

    // Quick Provider & Model Switcher Sheet
    if (showModelSwitcherSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showModelSwitcherSheet = false },
            sheetState = sheetState,
            shape = SheetTopShape,
            containerColor = colors.panel,
            tonalElevation = 0.dp
        ) {
            ModelSwitcherSheetContent(
                providers = providers,
                activeProvider = activeProvider,
                discoveredModels = discoveredModels,
                hasProviderKey = hasProviderKey,
                onSelectModel = { modelId ->
                    onSelectModelForActiveProvider(modelId)
                    showModelSwitcherSheet = false
                },
                onSelectProvider = { providerId ->
                    onSelectProviderById(providerId)
                    showModelSwitcherSheet = false
                },
                onOpenSettings = {
                    showModelSwitcherSheet = false
                    onOpenSettings()
                }
            )
        }
    }

    // New Project Sheet
    if (showNewProjectSheet) {
        val suggestedName = remember(projects) {
            val existingNames = projects.map { it.displayName.lowercase() }.toSet()
            if ("myapp" !in existingNames) "MyApp"
            else {
                var n = 2
                while ("myapp$n" in existingNames) n++
                "MyApp$n"
            }
        }
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showNewProjectSheet = false },
            sheetState = sheetState,
            shape = SheetTopShape,
            containerColor = colors.panel,
            tonalElevation = 0.dp
        ) {
            NewProjectSheetContent(
                suggestedName = suggestedName,
                onCancel = { showNewProjectSheet = false },
                onCreate = { name, template ->
                    showNewProjectSheet = false
                    onCreateStarterProject(name, template)
                },
                onImportZip = {
                    showNewProjectSheet = false
                    onImportZipProject()
                }
            )
        }
    }

    // 60-Second Quick-Start Onboarding Sheet
    if (showOnboardingSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = {
                showOnboardingSheet = false
                onDismissOnboarding()
            },
            sheetState = sheetState,
            shape = SheetTopShape,
            containerColor = colors.panel,
            tonalElevation = 0.dp
        ) {
            OnboardingQuickStartContent(
                isTestingConnection = isTestingOnboardingConnection,
                connectionTestMessage = onboardingTestMessage,
                connectionTestSucceeded = onboardingTestSucceeded,
                onValidateProvider = onValidateOnboardingProvider,
                onSaveProvider = { type, url, model, key ->
                    onSaveOnboardingProvider(type, url, model, key)
                    showOnboardingSheet = false
                    onDismissOnboarding()
                },
                onTrySampleProject = { template ->
                    showOnboardingSheet = false
                    onDismissOnboarding()
                    val sampleName = if (template == ProjectTemplate.PYTHON_APP) "PythonSample" else "WebSample"
                    onCreateStarterProject(sampleName, template)
                },
                onSkip = {
                    showOnboardingSheet = false
                    onDismissOnboarding()
                }
            )
        }
    }

    // Rename Project Dialog
    renamingProject?.let { target ->
        var newName by remember(target.id) { mutableStateOf(target.displayName) }
        AlertDialog(
            onDismissRequest = { renamingProject = null },
            shape = RoundedCornerShape(FlightDeckRadii.Sheet),
            containerColor = colors.panel,
            tonalElevation = 0.dp,
            title = {
                Text(
                    text = "Rename project",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.textPrimary
                )
            },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("Project name") },
                    singleLine = true,
                    shape = ControlShape,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.amber,
                        unfocusedBorderColor = colors.hairline,
                        focusedContainerColor = colors.panelAlt,
                        unfocusedContainerColor = colors.panelAlt,
                        cursorColor = colors.amber
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                PrimaryButton(
                    text = "Save",
                    enabled = newName.isNotBlank(),
                    onClick = {
                        onRenameProject(target.id, newName)
                        renamingProject = null
                    }
                )
            },
            dismissButton = {
                SecondaryButton(
                    text = "Cancel",
                    onClick = { renamingProject = null }
                )
            }
        )
    }

    // Remove Project Confirmation
    removingProject?.let { target ->
        val deletesFiles = target.accessMode == WorkspaceFileSystem.ACCESS_APP_LOCAL
        ConfirmDialog(
            title = "Remove \"${target.displayName}\"?",
            message = if (deletesFiles) {
                "This project is stored inside CodePilot and its files will be permanently deleted."
            } else {
                "This removes the project from your recent list. Your files on disk stay untouched."
            },
            confirmLabel = if (deletesFiles) "Delete project" else "Remove",
            destructive = true,
            onConfirm = {
                onRemoveFromRecents(target.id)
                removingProject = null
            },
            onDismiss = { removingProject = null }
        )
    }
}

@Composable
private fun CompactProjectRow(
    project: ProjectEntity,
    isRunning: Boolean,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onReauthorize: () -> Unit,
    onRemove: () -> Unit
) {
    val colors = FlightDeckTheme.colors
    val visual = remember(project.projectType) { projectTypeVisualFor(project.projectType) }
    var menuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .clickable(onClick = onOpen)
            .padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp)
            .testTag("project_card_${project.id}"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Distinct Project Type Icon Tile
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(ControlShape)
                .background(if (isRunning) colors.amberTint else colors.panelAlt)
                .border(
                    width = 1.dp,
                    color = if (isRunning) colors.amber else colors.hairline,
                    shape = ControlShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = visual.icon,
                contentDescription = visual.shortLabel,
                tint = if (isRunning) colors.amber else colors.textPrimary,
                modifier = Modifier.size(20.dp)
            )
        }

        Spacer(Modifier.width(12.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = project.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (isRunning) {
                    Chip(
                        label = "Working",
                        variant = ChipVariant.Selected,
                        showDot = true
                    )
                }
            }

            val metaParts = buildList {
                add(visual.shortLabel)
                project.gitBranch?.takeIf { it.isNotBlank() }?.let { add(it) }
                add(formatRelativeTime(project.lastOpenedAt))
            }
            Text(
                text = metaParts.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Box {
            IconAction(
                icon = Icons.Filled.MoreVert,
                tooltip = "Project options",
                onClick = { menuExpanded = true }
            )
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                containerColor = colors.panelAlt
            ) {
                DropdownMenuItem(
                    text = { Text("Rename", color = colors.textPrimary) },
                    leadingIcon = {
                        Icon(
                            AppIcons.DriveFileRenameOutline,
                            contentDescription = null,
                            tint = colors.textMuted
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onRename()
                    }
                )
                if (project.accessMode == WorkspaceFileSystem.ACCESS_SAF) {
                    DropdownMenuItem(
                        text = { Text("Reauthorize folder", color = colors.textPrimary) },
                        leadingIcon = {
                            Icon(
                                AppIcons.LockOpen,
                                contentDescription = null,
                                tint = colors.textMuted
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onReauthorize()
                        }
                    )
                }
                DropdownMenuItem(
                    text = { Text("Remove", color = colors.error) },
                    leadingIcon = {
                        Icon(
                            AppIcons.DeleteOutline,
                            contentDescription = null,
                            tint = colors.error
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onRemove()
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelSwitcherSheetContent(
    providers: List<ProviderConfigEntity>,
    activeProvider: ProviderConfigEntity?,
    discoveredModels: Map<String, List<String>>,
    hasProviderKey: (ProviderConfigEntity) -> Boolean,
    onSelectModel: (String) -> Unit,
    onSelectProvider: (String) -> Unit,
    onOpenSettings: () -> Unit
) {
    val colors = FlightDeckTheme.colors
    val spacing = FlightDeckTheme.spacing
    val sortedProviders = remember(providers) { providers.sortedBy { it.priorityOrder } }

    val activeType = activeProvider?.let { ProviderType.fromId(it.providerType) }
    val modelChoices = remember(activeProvider, discoveredModels) {
        if (activeProvider == null || activeType == null) {
            emptyList()
        } else {
            val discovered = discoveredModels[activeType.id].orEmpty()
            val knownIds = activeType.knownModels.map { it.modelId }
            val currentId = activeProvider.modelId.takeIf { it.isNotBlank() }
            buildList {
                currentId?.let { add(it) }
                addAll(knownIds)
                addAll(discovered.take(8))
            }.distinctBy { it.lowercase() }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = spacing.lg)
            .navigationBarsPadding()
            .padding(bottom = spacing.xl),
        verticalArrangement = Arrangement.spacedBy(spacing.md)
    ) {
        Text(
            text = "Switch model & provider",
            style = MaterialTheme.typography.titleLarge,
            color = colors.textPrimary
        )

        if (activeProvider != null && modelChoices.isNotEmpty()) {
            Text(
                text = "Models for ${activeProvider.cleanDisplayName(isPrimary = true)}",
                style = MaterialTheme.typography.labelLarge,
                color = colors.textMuted
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                verticalArrangement = Arrangement.spacedBy(spacing.sm)
            ) {
                modelChoices.forEach { modelId ->
                    val isCurrent = modelId.equals(activeProvider.modelId, ignoreCase = true)
                    val label = activeType?.knownModels
                        ?.firstOrNull { it.modelId.equals(modelId, ignoreCase = true) }
                        ?.displayName ?: formatModelIdForDisplay(modelId)
                    Chip(
                        label = label,
                        variant = if (isCurrent) ChipVariant.Selected else ChipVariant.Neutral,
                        icon = if (isCurrent) Icons.Filled.Check else null,
                        onClick = { onSelectModel(modelId) }
                    )
                }
            }
        }

        if (sortedProviders.isNotEmpty()) {
            HorizontalDivider(color = colors.hairline)
            Text(
                text = "Configured providers",
                style = MaterialTheme.typography.labelLarge,
                color = colors.textMuted
            )
            Column(verticalArrangement = Arrangement.spacedBy(spacing.sm)) {
                sortedProviders.forEachIndexed { index, provider ->
                    val isPrimary = index == 0
                    val ready = hasProviderKey(provider)
                    Panel(
                        modifier = Modifier.fillMaxWidth(),
                        elevated = !isPrimary,
                        borderColor = if (isPrimary) colors.amber else colors.hairline,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                        onClick = { onSelectProvider(provider.id) }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(if (ready) colors.success else colors.caution)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = provider.cleanDisplayName(isPrimary = isPrimary),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = provider.modelId.ifBlank { "No model selected" },
                                    style = MonoMetaTextStyle,
                                    color = colors.textMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (isPrimary) {
                                Chip(label = "Primary", variant = ChipVariant.Selected)
                            } else if (!ready) {
                                Chip(label = "Add key", variant = ChipVariant.Caution)
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(spacing.xs))
        SecondaryButton(
            text = "Manage providers & API keys",
            icon = AppIcons.Key,
            onClick = onOpenSettings,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun NewProjectSheetContent(
    suggestedName: String,
    onCancel: () -> Unit,
    onCreate: (String, ProjectTemplate) -> Unit,
    onImportZip: () -> Unit = {}
) {
    val colors = FlightDeckTheme.colors
    val spacing = FlightDeckTheme.spacing
    var name by remember { mutableStateOf(suggestedName) }
    var selectedTemplate by remember { mutableStateOf(ProjectTemplate.EMPTY) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = spacing.lg)
            .navigationBarsPadding()
            .padding(bottom = spacing.xl),
        verticalArrangement = Arrangement.spacedBy(spacing.md)
    ) {
        Text(
            text = "New project",
            style = MaterialTheme.typography.titleLarge,
            color = colors.textPrimary
        )

        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("Project name") },
            singleLine = true,
            shape = ControlShape,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = colors.amber,
                unfocusedBorderColor = colors.hairline,
                focusedContainerColor = colors.panelAlt,
                unfocusedContainerColor = colors.panelAlt,
                cursorColor = colors.amber
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("new_project_name_input")
        )

        Text(
            text = "Template",
            style = MaterialTheme.typography.labelLarge,
            color = colors.textMuted
        )

        Column(verticalArrangement = Arrangement.spacedBy(spacing.sm)) {
            ProjectTemplate.entries.filter { it.isRunnableOnDevice }.forEach { tpl ->
                val selected = selectedTemplate == tpl
                val visual = projectTypeVisualFor(tpl)
                Surface(
                    onClick = { selectedTemplate = tpl },
                    shape = ControlShape,
                    color = if (selected) colors.amberTint else colors.panelAlt,
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (selected) colors.amber else colors.hairline
                    ),
                    tonalElevation = 0.dp,
                    shadowElevation = 0.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(ControlShape)
                                .background(if (selected) colors.panel else colors.panel)
                                .border(
                                    width = 1.dp,
                                    color = if (selected) colors.amber else colors.hairline,
                                    shape = ControlShape
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = visual.icon,
                                contentDescription = null,
                                tint = if (selected) colors.amber else colors.textPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = tpl.label,
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (tpl == ProjectTemplate.EMPTY) {
                                    "Blank folder with zero files"
                                } else {
                                    tpl.description
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textMuted,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (selected) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = "Selected",
                                tint = colors.amber,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(spacing.xs))
        SecondaryButton(
            text = "Import .zip archive",
            icon = AppIcons.FolderOpen,
            onClick = onImportZip,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("import_zip_project_btn")
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing.sm)
        ) {
            SecondaryButton(
                text = "Cancel",
                onClick = onCancel,
                modifier = Modifier.weight(1f)
            )
            PrimaryButton(
                text = "Create project",
                enabled = name.isNotBlank(),
                onClick = { onCreate(name.trim(), selectedTemplate) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("confirm_create_project_btn")
            )
        }
    }
}
