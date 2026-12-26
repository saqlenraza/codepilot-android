package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Settings
import com.example.ui.icons.AppIcons
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.ai.ProviderType
import com.example.ui.components.HooksTrustDialog
import com.example.ui.components.PermissionApprovalDialog
import com.example.ui.components.rememberReducedMotion
import com.example.ui.screens.AgentsScreen
import com.example.ui.screens.ProjectsScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.WorkspaceScreen
import androidx.compose.ui.text.style.TextOverflow
import com.example.ui.theme.CodePilotTheme
import com.example.ui.theme.FlightDeckTheme
import com.example.ui.viewmodel.MainViewModel
import com.example.ui.viewmodel.WorkspacePane
import com.example.ui.viewmodel.WorkspaceViewModel

private data class NavDestination(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
)

private val mainDestinations = listOf(
    NavDestination("projects", "Projects", AppIcons.Folder, AppIcons.FolderOutlined),
    NavDestination("tools", "Tools", AppIcons.Extension, AppIcons.ExtensionOutlined),
    NavDestination("settings", "Settings", Icons.Filled.Settings, Icons.Outlined.Settings)
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_MyApplication)
        super.onCreate(savedInstanceState)
        configureSplashExitAnimation()
        enableEdgeToEdge()
        val container = (application as CodePilotApp).container
        dispatchOAuthCallbackIfPresent(container, intent)
        setContent {
            CodePilotRoot(container = container)
        }
    }

    private fun configureSplashExitAnimation() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val animScale = runCatching {
                Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
            }.getOrDefault(1f)
            splashScreen.setOnExitAnimationListener { splashView ->
                if (animScale <= 0f) {
                    splashView.remove()
                } else {
                    splashView.animate()
                        .alpha(0f)
                        .translationY(-18f)
                        .setDuration(220L)
                        .withEndAction { splashView.remove() }
                        .start()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val container = (application as CodePilotApp).container
        dispatchOAuthCallbackIfPresent(container, intent)
    }

    private fun dispatchOAuthCallbackIfPresent(container: AppContainer, intent: Intent?) {
        val data = intent?.data ?: return
        if (
            data.scheme.equals(com.example.agent.McpOAuthManager.REDIRECT_SCHEME, ignoreCase = true) &&
            data.host.equals(com.example.agent.McpOAuthManager.REDIRECT_HOST, ignoreCase = true) &&
            data.path == com.example.agent.McpOAuthManager.REDIRECT_PATH
        ) {
            container.pendingOAuthCallbackUri.value = data
        }
    }
}

@Composable
private fun CodePilotRoot(container: AppContainer) {
    val context = LocalContext.current
    val mainVm: MainViewModel = viewModel(factory = MainViewModel.Factory(container))
    val workspaceVm: WorkspaceViewModel = viewModel(factory = WorkspaceViewModel.Factory(container))

    val prefs by mainVm.preferences.collectAsStateWithLifecycle()
    val projects by mainVm.projects.collectAsStateWithLifecycle()
    val providers by mainVm.providers.collectAsStateWithLifecycle()
    val mcpServers by mainVm.mcpServers.collectAsStateWithLifecycle()
    val skills by mainVm.skills.collectAsStateWithLifecycle()
    val pathValidation by mainVm.pathValidation.collectAsStateWithLifecycle()
    val discoveredModels by mainVm.discoveredModels.collectAsStateWithLifecycle()
    val isDiscoveringModels by mainVm.isDiscoveringModels.collectAsStateWithLifecycle()
    val modelDiscoveryError by mainVm.modelDiscoveryError.collectAsStateWithLifecycle()
    val isTestingConnection by mainVm.isTestingConnection.collectAsStateWithLifecycle()
    val connectionTestMessage by mainVm.connectionTestMessage.collectAsStateWithLifecycle()
    val connectionTestSucceeded by mainVm.connectionTestSucceeded.collectAsStateWithLifecycle()
    val hasGitHubToken by mainVm.hasGitHubToken.collectAsStateWithLifecycle()
    val gitHubUsername by mainVm.gitHubUsername.collectAsStateWithLifecycle()
    val isVerifyingGitHub by mainVm.isVerifyingGitHub.collectAsStateWithLifecycle()
    val vaultVersion by mainVm.vaultVersion.collectAsStateWithLifecycle()
    val evalRunning by mainVm.evalRunning.collectAsStateWithLifecycle()
    val evalProgressText by mainVm.evalProgressText.collectAsStateWithLifecycle()
    val latestEvalReport by mainVm.latestEvalReport.collectAsStateWithLifecycle()
    val evalHistory by mainVm.evalHistory.collectAsStateWithLifecycle()
    val runningProjectIds by mainVm.runningProjectIds.collectAsStateWithLifecycle()
    val banner by mainVm.statusBanner.collectAsStateWithLifecycle()
    val pendingOAuthUri by container.pendingOAuthCallbackUri.collectAsStateWithLifecycle()

    val workspaceState by workspaceVm.uiState.collectAsStateWithLifecycle()
    val pendingApproval by workspaceVm.pendingApproval.collectAsStateWithLifecycle()
    val pendingHooksTrust by workspaceVm.pendingHooksTrust.collectAsStateWithLifecycle()

    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }
    var pendingReauthProjectId by remember { mutableStateOf<String?>(null) }

    val activeProvider = providers.firstOrNull()
    val activeProviderType = activeProvider?.let { ProviderType.fromId(it.providerType) } ?: ProviderType.OPENAI_COMPATIBLE

    // SAF Native Folder Picker (ACTION_OPEN_DOCUMENT_TREE)
    val safTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { context.contentResolver.takePersistableUriPermission(uri, flags) }
            val reauthId = pendingReauthProjectId
            pendingReauthProjectId = null
            mainVm.registerSafProject(uri, reauthId) { project ->
                workspaceVm.loadProject(project.id, WorkspacePane.AGENT)
                navController.navigate("workspace/${project.id}/AGENT")
            }
        }
    }

    // Multi-file Import into active project (Files tab)
    val fileImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            workspaceVm.importMultipleFiles(uris.map { it to resolveFileName(context, it) })
        }
    }

    // Export entire active project as a ZIP archive (Files tab, zero-permission SAF CreateDocument)
    val projectZipExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri: Uri? ->
        if (uri != null) {
            workspaceVm.exportProjectZip(uri)
        }
    }

    // Import an existing project from a .zip archive (Projects > New project sheet)
    val zipImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            val cleanName = resolveFileName(context, uri)
                .removeSuffix(".zip")
                .removeSuffix(".ZIP")
                .ifBlank { "ImportedApp" }
            mainVm.importZipProject(uri, cleanName) { project ->
                workspaceVm.loadProject(project.id, WorkspacePane.AGENT)
                navController.navigate("workspace/${project.id}/AGENT")
            }
        }
    }

    // Chat "+" Photo Picker (Zero-permission Android Photo Picker -> saves to assets/ and attaches to chat)
    val chatPhotoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 10)
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            workspaceVm.importChatAttachments(
                items = uris.mapIndexed { idx, uri ->
                    val rawName = resolveFileName(context, uri)
                    val safePhotoName = if (rawName.contains('.')) rawName else "photo_${System.currentTimeMillis()}_$idx.jpg"
                    uri to safePhotoName
                },
                targetSubfolder = "assets"
            )
        }
    }

    // Direct Camera capture for Vision-to-Code (saves PNG into .codepilot_attachments/ and attaches to chat)
    val cameraCaptureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicturePreview()
    ) { bitmap ->
        if (bitmap != null) {
            workspaceVm.saveCapturedCameraBitmap(bitmap)
        }
    }

    // Chat "+" File Picker (Imports into project root and attaches to chat)
    val chatFilePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            workspaceVm.importChatAttachments(
                items = uris.map { it to resolveFileName(context, it) },
                targetSubfolder = ""
            )
        }
    }

    // Local SKILL.md File Import
    val skillFilePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            val fileName = resolveFileName(context, uri)
            val content = runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            }.getOrNull()
            if (!content.isNullOrBlank()) {
                mainVm.importSkillFromLocalFile(fileName, content)
            } else {
                mainVm.showBanner("Could not read selected file.")
            }
        }
    }

    // Android 13+ Notification Permission for Background Agent Foreground Service
    var promptedNotificationsThisSession by rememberSaveable { mutableStateOf(false) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            mainVm.showBanner("Allow notifications to see background agent progress.")
        }
    }

    LaunchedEffect(workspaceState.isAgentRunning, prefs.backgroundExecutionEnabled) {
        if (workspaceState.isAgentRunning &&
            prefs.backgroundExecutionEnabled &&
            !promptedNotificationsThisSession &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        ) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                promptedNotificationsThisSession = true
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    LaunchedEffect(banner) {
        banner?.let {
            snackbarHostState.showSnackbar(it)
            mainVm.clearBanner()
        }
    }

    LaunchedEffect(pendingOAuthUri) {
        val uri = pendingOAuthUri ?: return@LaunchedEffect
        container.pendingOAuthCallbackUri.value = null
        mainVm.handleMcpOAuthCallback(uri)
    }

    LaunchedEffect(workspaceState.toastMessage) {
        workspaceState.toastMessage?.let {
            snackbarHostState.showSnackbar(it)
            workspaceVm.clearToast()
        }
    }

    val navBackStack by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStack?.destination?.route ?: "projects"
    val inWorkspace = currentRoute.startsWith("workspace/")

    CodePilotTheme(themeMode = prefs.themeMode, accentPalette = prefs.accentPalette) {
        val deckColors = FlightDeckTheme.colors
        val navBarItemColors = NavigationBarItemDefaults.colors(
            selectedIconColor = deckColors.amber,
            selectedTextColor = deckColors.amber,
            indicatorColor = deckColors.amberTint,
            unselectedIconColor = deckColors.textMuted,
            unselectedTextColor = deckColors.textMuted
        )
        val navRailItemColors = NavigationRailItemDefaults.colors(
            selectedIconColor = deckColors.amber,
            selectedTextColor = deckColors.amber,
            indicatorColor = deckColors.amberTint,
            unselectedIconColor = deckColors.textMuted,
            unselectedTextColor = deckColors.textMuted
        )

        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useRail = maxWidth >= 600.dp && !inWorkspace

            Scaffold(
                containerColor = deckColors.canvas,
                contentWindowInsets = WindowInsets.safeDrawing,
                snackbarHost = { SnackbarHost(snackbarHostState) },
                bottomBar = {
                    if (!inWorkspace && !useRail) {
                        Column {
                            HorizontalDivider(color = deckColors.hairline, thickness = 1.dp)
                            NavigationBar(
                                containerColor = deckColors.panel,
                                tonalElevation = 0.dp,
                                modifier = Modifier.navigationBarsPadding()
                            ) {
                                mainDestinations.forEach { dest ->
                                    val selected = currentRoute == dest.route
                                    NavigationBarItem(
                                        selected = selected,
                                        onClick = {
                                            navController.navigate(dest.route) {
                                                popUpTo("projects") { saveState = true }
                                                launchSingleTop = true
                                                restoreState = true
                                            }
                                        },
                                        colors = navBarItemColors,
                                        icon = {
                                            Icon(
                                                imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                                contentDescription = dest.label
                                            )
                                        },
                                        label = {
                                            Text(
                                                text = dest.label,
                                                style = MaterialTheme.typography.labelSmall,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        },
                                        modifier = Modifier.testTag("nav_${dest.route}")
                                    )
                                }
                            }
                        }
                    }
                }
            ) { innerPadding ->
                Row(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                    if (useRail) {
                        NavigationRail(containerColor = deckColors.panel) {
                            mainDestinations.forEach { dest ->
                                val selected = currentRoute == dest.route
                                NavigationRailItem(
                                    selected = selected,
                                    onClick = {
                                        navController.navigate(dest.route) {
                                            popUpTo("projects") { saveState = true }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    },
                                    colors = navRailItemColors,
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                            contentDescription = dest.label
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = dest.label,
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                )
                            }
                        }
                        VerticalDivider(
                            color = deckColors.hairline,
                            thickness = 1.dp,
                            modifier = Modifier.fillMaxHeight()
                        )
                    }

                    Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                        val reducedMotion = rememberReducedMotion()
                        NavHost(
                            navController = navController,
                            startDestination = "projects",
                            enterTransition = {
                                if (reducedMotion) EnterTransition.None else fadeIn(animationSpec = tween(180))
                            },
                            exitTransition = {
                                if (reducedMotion) ExitTransition.None else fadeOut(animationSpec = tween(120))
                            },
                            popEnterTransition = {
                                if (reducedMotion) EnterTransition.None else fadeIn(animationSpec = tween(180))
                            },
                            popExitTransition = {
                                if (reducedMotion) ExitTransition.None else fadeOut(animationSpec = tween(120))
                            }
                        ) {
                            composable("projects") {
                                ProjectsScreen(
                                    projects = projects,
                                    runningProjectIds = runningProjectIds,
                                    providers = providers,
                                    discoveredModels = discoveredModels,
                                    activeProvider = activeProvider,
                                    hasActiveProviderKey = mainVm.hasKeyForType(activeProviderType),
                                    hasProviderKey = mainVm::hasProviderKey,
                                    pathValidation = pathValidation,
                                    onValidateAndOpenPath = { path ->
                                        mainVm.validateAndOpenLocalPath(path) { project ->
                                            workspaceVm.loadProject(project.id, WorkspacePane.AGENT)
                                            navController.navigate("workspace/${project.id}/AGENT")
                                        }
                                    },
                                    onClearPathValidation = mainVm::clearPathValidation,
                                    onLaunchSafPicker = { reauthId ->
                                        pendingReauthProjectId = reauthId
                                        safTreeLauncher.launch(null)
                                    },
                                    onCreateStarterProject = { name, tpl ->
                                        mainVm.createStarterProject(name, tpl) { project ->
                                            workspaceVm.loadProject(project.id, WorkspacePane.AGENT)
                                            navController.navigate("workspace/${project.id}/AGENT")
                                        }
                                    },
                                    onImportZipProject = {
                                        zipImportLauncher.launch(
                                            arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")
                                        )
                                    },
                                    onOpenProject = { project ->
                                        workspaceVm.loadProject(project.id, WorkspacePane.AGENT)
                                        navController.navigate("workspace/${project.id}/AGENT")
                                    },
                                    onRenameProject = mainVm::renameProjectEntry,
                                    onRemoveFromRecents = mainVm::removeProjectFromRecents,
                                    onSelectProviderById = mainVm::selectActiveProviderById,
                                    onSelectModelForActiveProvider = mainVm::selectModelForActiveProvider,
                                    onOpenSettings = {
                                        navController.navigate("settings") {
                                            popUpTo("projects") { saveState = true }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    },
                                    showOnboardingOnLaunch = !prefs.hasCompletedOnboarding &&
                                        !remember(providers, vaultVersion) { mainVm.hasAnyConfiguredApiKey() },
                                    isTestingOnboardingConnection = isTestingConnection,
                                    onboardingTestMessage = connectionTestMessage,
                                    onboardingTestSucceeded = connectionTestSucceeded,
                                    onValidateOnboardingProvider = { type, baseUrl, modelId, key ->
                                        mainVm.testProviderConnection(type, baseUrl, modelId, key)
                                    },
                                    onSaveOnboardingProvider = { type, baseUrl, modelId, key ->
                                        mainVm.saveActiveProvider(
                                            type = type,
                                            baseUrl = baseUrl,
                                            modelId = modelId,
                                            apiKey = key
                                        )
                                        mainVm.setOnboardingCompleted(true)
                                    },
                                    onDismissOnboarding = {
                                        mainVm.setOnboardingCompleted(true)
                                    }
                                )
                            }

                            composable("tools") {
                                AgentsScreen(
                                    mcpServers = mcpServers,
                                    skills = skills,
                                    vaultVersion = vaultVersion,
                                    hasMcpOAuthToken = mainVm::hasMcpOAuthToken,
                                    hasMcpStaticToken = mainVm::hasMcpStaticToken,
                                    skillCompanionCount = mainVm::skillCompanionCount,
                                    onSaveMcpServer = mainVm::saveMcpServer,
                                    onTestMcpServer = mainVm::testAndDiscoverMcp,
                                    onAuthorizeMcpServer = { server, clientId, scope ->
                                        mainVm.authorizeMcpServer(server, clientId, scope) { authUrl ->
                                            val launched = runCatching {
                                                context.startActivity(
                                                    Intent(Intent.ACTION_VIEW, Uri.parse(authUrl))
                                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                )
                                            }.isSuccess
                                            if (!launched) {
                                                mainVm.showBanner("No browser found to open OAuth sign-in.")
                                            }
                                        }
                                    },
                                    onDisconnectMcpAuth = mainVm::disconnectMcpAuth,
                                    onToggleMcpServer = mainVm::toggleMcpServer,
                                    onDeleteMcpServer = mainVm::deleteMcpServer,
                                    onSaveSkill = mainVm::saveSkillFromMarkdown,
                                    onImportSkillLocal = {
                                        skillFilePickerLauncher.launch(arrayOf("text/markdown", "text/plain", "*/*"))
                                    },
                                    onImportSkillGitHub = mainVm::importSkillFromGitHub,
                                    onRefreshSkillFiles = mainVm::refreshSkillFiles,
                                    onToggleSkill = mainVm::toggleSkill,
                                    onDeleteSkill = mainVm::deleteSkill
                                )
                            }

                            composable("settings") {
                                SettingsScreen(
                                    prefs = prefs,
                                    providers = providers,
                                    discoveredModels = discoveredModels,
                                    isDiscoveringModels = isDiscoveringModels,
                                    modelDiscoveryError = modelDiscoveryError,
                                    isTestingConnection = isTestingConnection,
                                    connectionTestMessage = connectionTestMessage,
                                    connectionTestSucceeded = connectionTestSucceeded,
                                    hasKeyForType = mainVm::hasKeyForType,
                                    hasKeyDecryptionErrorForType = mainVm::hasKeyDecryptionErrorForType,
                                    vaultVersion = vaultVersion,
                                    maskedKey = mainVm::maskedKey,
                                    getMaskedKeysForType = mainVm::getMaskedKeysForType,
                                    keyCountForProvider = mainVm::keyCountForProvider,
                                    hasGitHubToken = hasGitHubToken,
                                    hasGitHubDecryptionError = remember(vaultVersion, hasGitHubToken) {
                                        mainVm.hasGitHubDecryptionError()
                                    },
                                    gitHubUsername = gitHubUsername,
                                    isVerifyingGitHub = isVerifyingGitHub,
                                    onSelectProviderType = mainVm::selectActiveProviderType,
                                    onSaveProvider = mainVm::saveActiveProvider,
                                    onSaveProviderEndpoint = mainVm::saveProviderEndpointOverride,
                                    onTestProviderConnection = mainVm::testProviderConnection,
                                    onAddBackupKeyForType = { type, label, rawKey ->
                                        mainVm.addBackupKeyForType(type, label, rawKey, makePrimary = false)
                                    },
                                    onAddBackupKeyForProvider = { providerId, label, rawKey ->
                                        mainVm.addBackupKeyForProvider(providerId, label, rawKey, makePrimary = false)
                                    },
                                    onPromoteApiKey = mainVm::promoteApiKeyToPrimary,
                                    onRemoveApiKey = mainVm::removeApiKey,
                                    onSetFallbackEnabled = mainVm::setFallbackEnabled,
                                    onToggleProviderFallback = mainVm::toggleProviderFallbackEnabled,
                                    onMoveProviderPriority = mainVm::moveProviderPriority,
                                    onAddFallbackProvider = mainVm::addFallbackProvider,
                                    onDeleteFallbackProvider = mainVm::deleteFallbackProvider,
                                    onDiscoverModels = mainVm::discoverModelsForType,
                                    onSetThemeMode = mainVm::setThemeMode,
                                    onSetAccentPalette = mainVm::setAccentPalette,
                                    onSetApprovalMode = mainVm::setApprovalMode,
                                    onSetAllowAllPermissions = mainVm::setAllowAllPermissions,
                                    onSetReasoningEffort = mainVm::setReasoningEffort,
                                    onSetAutoCheckpoint = mainVm::setAutoCheckpoint,
                                    onSetAutoVerifyEdits = mainVm::setAutoVerifyEdits,
                                    onSetAutoCompactContext = mainVm::setAutoCompactContext,
                                    onSetCompactPromptModeEnabled = mainVm::setCompactPromptModeEnabled,
                                    onSetDefaultContextBudgetTokens = mainVm::setDefaultContextBudgetTokens,
                                    onSetModelContextBudget = mainVm::setModelContextBudget,
                                    onSetToolOutputMaxTokens = mainVm::setToolOutputMaxTokens,
                                    onSetProgressNotesEnabled = mainVm::setProgressNotesEnabled,
                                    onSetPromptCachingEnabled = mainVm::setPromptCachingEnabled,
                                    onSetTaskTokenBudget = mainVm::setTaskTokenBudget,
                                    onUpsertModelPrice = mainVm::upsertModelPrice,
                                    onRemoveModelPrice = mainVm::removeModelPrice,
                                    onSetSubagentsEnabled = mainVm::setSubagentsEnabled,
                                    onSetHelperModelId = mainVm::setHelperModelId,
                                    onSetAutoReviewEnabled = mainVm::setAutoReviewEnabled,
                                    onSetBigTaskModeEnabled = mainVm::setBigTaskModeEnabled,
                                    onAddAllowCommandPattern = mainVm::addAllowCommandPattern,
                                    onRemoveAllowCommandPattern = mainVm::removeAllowCommandPattern,
                                    onAddDenyCommandPattern = mainVm::addDenyCommandPattern,
                                    onRemoveDenyCommandPattern = mainVm::removeDenyCommandPattern,
                                    onResetDefaultDenyRules = mainVm::resetDefaultDenyRules,
                                    onRemoveProjectAllowedCapability = mainVm::removeProjectAllowedCapability,
                                    onRemoveAllowedWebDomain = mainVm::removeAllowedWebDomain,
                                    onSetHooksEnabled = mainVm::setHooksEnabled,
                                    onRevokeProjectHooksHash = mainVm::revokeProjectHooksHash,
                                    onSetRepoMapEnabled = mainVm::setRepoMapEnabled,
                                    onSetRepoMapMaxTokens = mainVm::setRepoMapMaxTokens,
                                    onSetWebFetchEnabled = mainVm::setWebFetchEnabled,
                                    onSetVoiceAnnouncementsEnabled = mainVm::setVoiceAnnouncementsEnabled,
                                    onSetBackgroundExecutionEnabled = { enabled ->
                                        mainVm.setBackgroundExecutionEnabled(enabled)
                                        if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                            val granted = ContextCompat.checkSelfPermission(
                                                context,
                                                Manifest.permission.POST_NOTIFICATIONS
                                            ) == PackageManager.PERMISSION_GRANTED
                                            if (!granted) {
                                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                            }
                                        }
                                    },
                                    onSaveGitHubToken = mainVm::saveGitHubToken,
                                    onDisconnectGitHub = mainVm::disconnectGitHubAccount,
                                    onClearAllKeys = mainVm::clearAllStoredKeys,
                                    onWipeLocalData = mainVm::wipeAllLocalAppData,
                                    evalRunning = evalRunning,
                                    evalProgressText = evalProgressText,
                                    latestEvalReport = latestEvalReport,
                                    evalHistory = evalHistory,
                                    onSetDeveloperModeEnabled = mainVm::setDeveloperModeEnabled,
                                    onRunAgentEvals = { mainVm.runAgentEvals(label = "baseline") },
                                    onCancelAgentEvals = mainVm::cancelAgentEvals
                                )
                            }

                            composable(
                                route = "workspace/{projectId}/{pane}",
                                arguments = listOf(
                                    navArgument("projectId") { type = NavType.StringType },
                                    navArgument("pane") { type = NavType.StringType }
                                )
                            ) { backStackEntry ->
                                val routeProjectId = backStackEntry.arguments?.getString("projectId")
                                val routePaneName = backStackEntry.arguments?.getString("pane")
                                val targetPane = remember(routePaneName) {
                                    WorkspacePane.entries.firstOrNull { it.name == routePaneName }
                                        ?: WorkspacePane.AGENT
                                }
                                LaunchedEffect(routeProjectId, targetPane) {
                                    if (!routeProjectId.isNullOrBlank() &&
                                        workspaceState.project?.id != routeProjectId
                                    ) {
                                        workspaceVm.loadProject(routeProjectId, targetPane)
                                    }
                                }
                                WorkspaceScreen(
                                    state = workspaceState,
                                    prefs = prefs,
                                    viewModel = workspaceVm,
                                    onBack = {
                                        workspaceVm.stopPreview()
                                        navController.popBackStack()
                                    },
                                    onImportFileClick = { fileImportLauncher.launch(arrayOf("*/*")) },
                                    onExportProjectZipClick = {
                                        val safeName = (workspaceState.project?.displayName ?: "project")
                                            .replace(Regex("[^A-Za-z0-9._-]"), "_")
                                            .ifBlank { "project" }
                                        projectZipExportLauncher.launch("$safeName.zip")
                                    },
                                    onAddChatPhotosClick = {
                                        chatPhotoPickerLauncher.launch(
                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                        )
                                    },
                                    onCaptureCameraClick = {
                                        cameraCaptureLauncher.launch(null)
                                    },
                                    onAddChatFilesClick = { chatFilePickerLauncher.launch(arrayOf("*/*")) },
                                    onOpenSettings = {
                                        workspaceVm.stopPreview()
                                        navController.navigate("settings") {
                                            popUpTo("projects") { saveState = true }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    },
                                    activeModelId = activeProvider?.modelId.orEmpty()
                                )
                            }
                        }
                    }
                }
            }
        }

        // Interactive Permission Approval Modal
        pendingApproval?.let { req ->
            PermissionApprovalDialog(
                request = req,
                onDecision = workspaceVm::submitApproval
            )
        }

        // Project Hooks Trust Modal
        pendingHooksTrust?.let { req ->
            HooksTrustDialog(
                request = req,
                onDecision = workspaceVm::submitHooksTrustDecision
            )
        }
    }
}

private fun resolveFileName(context: android.content.Context, uri: Uri): String {
    context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (nameIdx >= 0 && cursor.moveToFirst()) {
            return cursor.getString(nameIdx) ?: "imported_file"
        }
    }
    return uri.lastPathSegment?.substringAfterLast('/') ?: "imported_file"
}
