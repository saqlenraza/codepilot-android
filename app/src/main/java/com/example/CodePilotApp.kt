package com.example

import android.app.Application
import android.net.Uri
import com.example.agent.AgentCatalog
import com.example.agent.CodingAgentEngine
import com.example.agent.McpClient
import com.example.agent.McpOAuthManager
import com.example.agent.PermissionGate
import com.example.agent.SkillManager
import com.example.agent.eval.AgentEvalHarness
import com.example.ai.ApiKeyPoolManager
import com.example.ai.ProviderClient
import com.example.ai.ProviderType
import com.example.core.security.KeystoreVault
import com.example.data.local.CodePilotDatabase
import com.example.data.prefs.PreferencesRepository
import com.example.filesystem.CheckpointManager
import com.example.filesystem.WorkspaceFileSystem
import com.example.runtime.AgentRunController
import com.example.runtime.GitEngine
import com.example.runtime.LivePreviewServer
import com.example.runtime.PreviewConsoleStore
import com.example.runtime.PreviewVisualInspector
import com.example.runtime.TaskVoiceNotifier
import com.example.runtime.TerminalEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File

class AppContainer(private val app: Application) {
    val vault = KeystoreVault(app)
    val database = CodePilotDatabase.getInstance(app)
    val preferences = PreferencesRepository(app)
    val fileSystem = WorkspaceFileSystem(app)
    val checkpointManager = CheckpointManager(app, fileSystem, database.checkpointDao())
    val gitEngine = GitEngine(vault, app.filesDir)
    val deploymentEngine = com.example.runtime.DeploymentEngine(vault)
    val terminalEngine = TerminalEngine(app, gitEngine)
    val livePreviewServer = LivePreviewServer(fileSystem)
    val previewConsoleStore = PreviewConsoleStore()
    val previewVisualInspector = PreviewVisualInspector(app, fileSystem, previewConsoleStore)
    val voiceNotifier = TaskVoiceNotifier(app)
    val permissionGate = PermissionGate()
    val apiKeyPoolManager = ApiKeyPoolManager(vault)
    val providerClient = ProviderClient(vault, apiKeyPoolManager)
    val mcpOAuthManager = McpOAuthManager(vault)
    val mcpClient = McpClient(vault, mcpOAuthManager)
    val skillManager = SkillManager(vault, File(app.filesDir, "skills"))
    val pendingOAuthCallbackUri = MutableStateFlow<Uri?>(null)
    val keystoreResetNotice = MutableStateFlow<String?>(null)

    val agentEngine = CodingAgentEngine(
        fileSystem = fileSystem,
        checkpointManager = checkpointManager,
        terminalEngine = terminalEngine,
        gitEngine = gitEngine,
        mcpClient = mcpClient,
        skillManager = skillManager,
        permissionGate = permissionGate,
        providerClient = providerClient,
        providerDao = database.providerDao(),
        sessionDao = database.agentSessionDao(),
        mcpDao = database.mcpServerDao(),
        skillDao = database.skillDao(),
        voiceNotifier = voiceNotifier,
        preferencesRepo = preferences,
        previewConsoleStore = previewConsoleStore,
        previewVisualInspector = previewVisualInspector,
        keyPoolManager = apiKeyPoolManager
    )

    val agentRunController = AgentRunController(
        app = app,
        agentEngine = agentEngine,
        database = database,
        preferences = preferences,
        permissionGate = permissionGate
    )

    val evalHarness = AgentEvalHarness(
        context = app,
        fileSystem = fileSystem,
        checkpointManager = checkpointManager,
        terminalEngine = terminalEngine,
        gitEngine = gitEngine,
        mcpClient = mcpClient,
        skillManager = skillManager,
        providerClient = providerClient,
        providerDao = database.providerDao(),
        sessionDao = database.agentSessionDao(),
        mcpDao = database.mcpServerDao(),
        skillDao = database.skillDao(),
        preferencesRepo = preferences,
        previewConsoleStore = previewConsoleStore,
        keyPoolManager = apiKeyPoolManager
    )

    private val bootstrapScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun bootstrapDefaults() {
        bootstrapScope.launch {
            preferences.preferencesFlow.collect { prefs ->
                permissionGate.setAlwaysAllowOverride(
                    prefs.allowAllPermissions || prefs.approvalMode == com.example.data.prefs.ApprovalMode.FULL_ACCESS
                )
            }
        }
        bootstrapScope.launch {
            // 1. Migrate legacy plaintext or v1 encrypted entries to v2 AES-256-GCM SecretStore
            val vaultReport = vault.migrateLegacySecrets()
            preferences.migrateLegacyPlaintextSecrets(vault)

            if (database.providerDao().getAll().isEmpty()) {
                database.providerDao().upsertAll(ProviderType.defaultStarterConfigs())
            }
            if (database.customAgentDao().getAll().isEmpty()) {
                database.customAgentDao().upsertAll(AgentCatalog.builtInSpecialists())
            }
            if (database.skillDao().getAll().isEmpty()) {
                database.skillDao().upsertAll(SkillManager.defaultStarterSkills())
            }

            // 2. Migrate any plaintext customHeadersJson in ProviderConfigEntity into encrypted SecretStore and wipe Room copy
            val providers = database.providerDao().getAll()
            for (provider in providers) {
                val rawHeaders = provider.customHeadersJson.trim()
                if (rawHeaders.isNotEmpty() && rawHeaders != "{}") {
                    val alias = KeystoreVault.providerHeadersAlias(provider.id)
                    if (!vault.hasSecret(alias)) {
                        vault.storeSecret(alias, rawHeaders)
                    }
                    database.providerDao().upsert(provider.copy(customHeadersJson = "{}"))
                }
            }

            // 3. Migrate any plaintext envJson in McpServerEntity into encrypted SecretStore and wipe Room copy
            val mcpServers = database.mcpServerDao().getAll()
            for (server in mcpServers) {
                val rawEnv = server.envJson.trim()
                if (rawEnv.isNotEmpty() && rawEnv != "{}") {
                    val alias = KeystoreVault.mcpEnvAlias(server.id)
                    if (!vault.hasSecret(alias)) {
                        vault.storeSecret(alias, rawEnv)
                    }
                    database.mcpServerDao().upsert(server.copy(envJson = "{}"))
                }
            }

            if (vaultReport.failedAliases.isNotEmpty()) {
                keystoreResetNotice.value =
                    "Some saved credentials could not be decrypted because Android Keystore was reset. Please re-enter your API key in Settings."
            }

            if (!preferences.isDefaultOffToolsMigrated()) {
                database.skillDao().disableAll()
                database.mcpServerDao().disableAll()
                preferences.markDefaultOffToolsMigrated()
            }
        }
    }
}

class CodePilotApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.bootstrapDefaults()
    }
}
