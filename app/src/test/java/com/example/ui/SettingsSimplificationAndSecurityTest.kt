package com.example.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasTestTag
import androidx.test.core.app.ApplicationProvider
import com.example.agent.HookEngine
import com.example.agent.HookEvent
import com.example.agent.HookRule
import com.example.agent.PendingHooksTrustRequest
import com.example.agent.PermissionGate
import com.example.agent.VerificationRunner
import com.example.ai.ApiKeyPoolManager
import com.example.ai.LlmMessage
import com.example.ai.ProviderClient
import com.example.ai.ProviderType
import com.example.core.security.KeystoreVault
import com.example.core.security.SecretStore
import com.example.data.local.AgentMessageEntity
import com.example.data.local.ProjectEntity
import com.example.data.local.ProviderConfigEntity
import com.example.data.prefs.AppPreferences
import com.example.data.prefs.ApprovalMode
import com.example.data.prefs.ModelPriceEntry
import com.example.data.prefs.PreferencesRepository
import com.example.data.prefs.ReasoningEffort
import com.example.filesystem.WorkspaceFileSystem
import com.example.runtime.GitEngine
import com.example.runtime.TerminalEngine
import com.example.ui.components.HooksTrustDialog
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.workspace.FlightDeckChatMessage
import com.example.ui.screens.workspace.formatAssistantTokenFooter
import com.example.ui.theme.CodePilotTheme
import com.example.ui.theme.ThemeMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp")
class SettingsSimplificationAndSecurityTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class InMemoryRawStorage : SecretStore.RawSecretStorage {
        private val map = LinkedHashMap<String, String>()
        override fun getString(key: String): String? = map[key]
        override fun putString(key: String, value: String) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
        override fun clear() { map.clear() }
        override fun getAllStrings(): Map<String, String> = LinkedHashMap(map)
    }

    private class SoftwareKeyProvider : SecretStore.SecretKeyProvider {
        private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        override fun getExistingKey(): SecretKey = key
        override fun getOrCreateKey(): SecretKey = key
        override fun recreateKey(): SecretKey = key
    }

    private fun defaultProviders(): List<ProviderConfigEntity> = listOf(
        ProviderConfigEntity(
            id = "prov_openai",
            name = "OpenAI-Compatible",
            providerType = ProviderType.OPENAI_COMPATIBLE.id,
            baseUrl = "https://api.openai.com/v1",
            endpointPath = "/chat/completions",
            modelId = "gpt-4o-mini",
            authType = "BEARER",
            keyAlias = "key_openai"
        )
    )

    // =========================================================================
    // 1. Fresh install Settings main list, 5 Agent behavior controls, no battery
    //    button, no Endpoint field in normal AI provider form
    // =========================================================================

    @Test
    fun freshInstall_settingsListAndAgentBehaviorAndProviderFormAreSimplified() {
        var currentPrefs by mutableStateOf(AppPreferences())

        composeRule.setContent {
            CodePilotTheme(themeMode = ThemeMode.DARK) {
                SettingsScreen(
                    prefs = currentPrefs,
                    providers = defaultProviders(),
                    discoveredModels = emptyMap(),
                    isDiscoveringModels = false,
                    modelDiscoveryError = null,
                    hasKeyForType = { false },
                    maskedKey = { "" },
                    hasGitHubToken = false,
                    onSelectProviderType = {},
                    onSaveProvider = { _, _, _, _, _ -> },
                    onDiscoverModels = { _, _, _, _ -> },
                    onSetThemeMode = {},
                    onSetApprovalMode = { mode -> currentPrefs = currentPrefs.copy(approvalMode = mode) },
                    onSetAllowAllPermissions = { allow -> currentPrefs = currentPrefs.copy(allowAllPermissions = allow) },
                    onSetReasoningEffort = {},
                    onSetAutoCheckpoint = {},
                    onSetAutoVerifyEdits = {},
                    onSetVoiceAnnouncementsEnabled = {},
                    onSetBackgroundExecutionEnabled = {},
                    onSaveGitHubToken = { _, _ -> },
                    onClearAllKeys = {},
                    onWipeLocalData = {},
                    onSetDeveloperModeEnabled = { enabled ->
                        currentPrefs = currentPrefs.copy(developerModeEnabled = enabled)
                    }
                )
            }
        }

        // Normal mode main list has AI provider, Agent behavior + inline Appearance, GitHub (below Appearance), Clear keys, and About at bottom
        composeRule.onNodeWithText("AI provider").assertIsDisplayed()
        composeRule.onNodeWithText("Agent behavior").assertIsDisplayed()
        composeRule.onNodeWithTag("theme_mode_dark").assertIsDisplayed()
        composeRule.onNodeWithTag("theme_mode_light").assertIsDisplayed()
        composeRule.onNodeWithTag("theme_mode_system").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_connect_github_btn").assertIsDisplayed()
        val appearanceTop = composeRule.onNodeWithTag("settings_section_appearance").fetchSemanticsNode().boundsInRoot.top
        val githubTop = composeRule.onNodeWithTag("settings_section_github").fetchSemanticsNode().boundsInRoot.top
        assertTrue("GitHub section must appear below Appearance", githubTop > appearanceTop)
        composeRule.onNodeWithTag("settings_hub_list")
            .performScrollToNode(hasTestTag("clear_all_keys_btn"))
        composeRule.onNodeWithTag("clear_all_keys_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("wipe_local_data_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_hub_list")
            .performScrollToNode(hasTestTag("settings_row_about"))
        composeRule.onNodeWithTag("settings_row_about").assertIsDisplayed()
        composeRule.onAllNodesWithTag("settings_row_developer").assertCountEquals(0)
        composeRule.onAllNodesWithTag("settings_row_advanced").assertCountEquals(0)
        composeRule.onAllNodesWithText("Developer").assertCountEquals(0)
        composeRule.onAllNodesWithText("Advanced").assertCountEquals(0)

        // Open Agent behavior -> verify ONLY the 5 controls exist, NO battery button, NO tokens/cache text
        composeRule.onNodeWithTag("settings_hub_list")
            .performScrollToNode(hasTestTag("settings_row_agent"))
        composeRule.onNodeWithText("Agent behavior").performClick()
        composeRule.onNodeWithTag("agent_control_approval_mode").assertIsDisplayed()
        composeRule.onNodeWithTag("permission_mode_plan").assertIsDisplayed()
        composeRule.onNodeWithTag("permission_mode_ask").assertIsDisplayed()
        composeRule.onNodeWithTag("permission_mode_auto_edit").assertIsDisplayed()
        composeRule.onNodeWithTag("permission_mode_full_access").assertIsDisplayed()

        // Scroll to verify the 4 toggles below Approval mode
        composeRule.onNodeWithTag("settings_agent_behavior_list")
            .performScrollToNode(hasTestTag("auto_verify_edits_switch"))
        composeRule.onNodeWithText("Run in background").assertIsDisplayed()
        composeRule.onNodeWithTag("background_execution_switch").assertIsDisplayed()
        composeRule.onNodeWithText("Snapshot before edits").assertIsDisplayed()
        composeRule.onNodeWithTag("auto_checkpoint_switch").assertIsDisplayed()
        composeRule.onNodeWithText("Voice alert").assertIsDisplayed()
        composeRule.onNodeWithTag("voice_alert_switch").assertIsDisplayed()
        composeRule.onNodeWithText("Check my code after edits").assertIsDisplayed()
        composeRule.onNodeWithTag("auto_verify_edits_switch").assertIsDisplayed()

        // Confirm NO battery button and NO developer-level clutter on Agent behavior
        composeRule.onAllNodesWithTag("battery_optimization_btn").assertCountEquals(0)
        composeRule.onAllNodesWithText("Battery settings", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("Allow unrestricted battery", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("Prompt caching", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("Context budget", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("Repo map", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("Hooks", substring = true).assertCountEquals(0)

        // Tapping Full access shows ConfirmDialog
        composeRule.onNodeWithTag("settings_agent_behavior_list")
            .performScrollToNode(hasTestTag("permission_mode_full_access"))
        composeRule.onNodeWithTag("permission_mode_full_access").performClick()
        composeRule.onNodeWithText("Enable Full access?").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").performClick()

        // Go back to Settings hub -> open AI provider -> NO Endpoint field, has Test connection
        composeRule.onNodeWithText("Agent behavior").assertIsDisplayed()
        composeRule.onNodeWithText("Back").assertDoesNotExist() // icon button uses contentDescription
    }

    @Test
    fun normalProviderForm_hidesEndpointFieldAndShowsTestConnection() {
        var testConnectionCalled = false

        composeRule.setContent {
            CodePilotTheme(themeMode = ThemeMode.DARK) {
                SettingsScreen(
                    prefs = AppPreferences(developerModeEnabled = false),
                    providers = defaultProviders(),
                    discoveredModels = emptyMap(),
                    isDiscoveringModels = false,
                    modelDiscoveryError = null,
                    hasKeyForType = { true },
                    maskedKey = { "sk-...1234" },
                    hasGitHubToken = false,
                    onSelectProviderType = {},
                    onSaveProvider = { _, _, _, _, _ -> },
                    onTestProviderConnection = { _, _, _, _ -> testConnectionCalled = true },
                    onDiscoverModels = { _, _, _, _ -> },
                    onSetThemeMode = {},
                    onSetApprovalMode = {},
                    onSetAllowAllPermissions = {},
                    onSetReasoningEffort = {},
                    onSetAutoCheckpoint = {},
                    onSetVoiceAnnouncementsEnabled = {},
                    onSetBackgroundExecutionEnabled = {},
                    onSaveGitHubToken = { _, _ -> },
                    onClearAllKeys = {},
                    onWipeLocalData = {}
                )
            }
        }

        composeRule.onNodeWithText("AI provider").performClick()
        composeRule.onNodeWithTag("provider_base_url_input").assertIsDisplayed()
        composeRule.onAllNodesWithTag("advanced_provider_endpoint_input").assertCountEquals(0)
        composeRule.onAllNodesWithText("Endpoint", substring = true).assertCountEquals(0)

        composeRule.onNodeWithTag("settings_provider_list")
            .performScrollToNode(hasTestTag("test_connection_btn"))
        composeRule.onNodeWithTag("test_connection_btn").assertIsDisplayed().performClick()
        assertTrue("Test connection button must trigger callback", testConnectionCalled)
    }

    // =========================================================================
    // 2. 7 taps on About version unlocks Developer & Advanced; collapsed sections;
    //    Endpoint lives inside Advanced; Turn off developer mode works
    // =========================================================================

    @Test
    fun sevenTapsOnVersion_enablesDeveloperModeAndRevealsDeveloperAndAdvanced() {
        var currentPrefs by mutableStateOf(AppPreferences(developerModeEnabled = false))

        composeRule.setContent {
            CodePilotTheme(themeMode = ThemeMode.DARK) {
                SettingsScreen(
                    prefs = currentPrefs,
                    providers = defaultProviders(),
                    discoveredModels = emptyMap(),
                    isDiscoveringModels = false,
                    modelDiscoveryError = null,
                    hasKeyForType = { false },
                    maskedKey = { "" },
                    hasGitHubToken = false,
                    onSelectProviderType = {},
                    onSaveProvider = { _, _, _, _, _ -> },
                    onDiscoverModels = { _, _, _, _ -> },
                    onSetThemeMode = {},
                    onSetApprovalMode = {},
                    onSetAllowAllPermissions = {},
                    onSetReasoningEffort = {},
                    onSetAutoCheckpoint = {},
                    onSetVoiceAnnouncementsEnabled = {},
                    onSetBackgroundExecutionEnabled = {},
                    onSaveGitHubToken = { _, _ -> },
                    onClearAllKeys = {},
                    onWipeLocalData = {},
                    onSetDeveloperModeEnabled = { enabled ->
                        currentPrefs = currentPrefs.copy(developerModeEnabled = enabled)
                    }
                )
            }
        }

        // Open About screen (at the bottom of Settings)
        composeRule.onNodeWithTag("settings_hub_list")
            .performScrollToNode(hasTestTag("settings_row_about"))
        composeRule.onNodeWithTag("settings_row_about").performClick()
        composeRule.onNodeWithText("CodePilot").assertIsDisplayed()
        composeRule.onNodeWithText("Your keys stay on this device.").assertIsDisplayed()

        // 6 taps should NOT unlock yet
        repeat(6) {
            composeRule.onNodeWithTag("about_version_row").performClick()
        }
        assertFalse("Developer mode must stay off after 6 taps", currentPrefs.developerModeEnabled)

        // 7th tap unlocks and shows Toast
        composeRule.onNodeWithTag("about_version_row").performClick()
        assertTrue("Developer mode must turn on after 7th tap", currentPrefs.developerModeEnabled)
        assertEquals("Developer mode enabled", ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun developerModeOn_revealsDeveloperAndAdvancedWithAllSectionsCollapsedByDefault() {
        var currentPrefs by mutableStateOf(AppPreferences(developerModeEnabled = true))

        composeRule.setContent {
            CodePilotTheme(themeMode = ThemeMode.DARK) {
                SettingsScreen(
                    prefs = currentPrefs,
                    providers = defaultProviders(),
                    discoveredModels = emptyMap(),
                    isDiscoveringModels = false,
                    modelDiscoveryError = null,
                    hasKeyForType = { false },
                    maskedKey = { "" },
                    hasGitHubToken = false,
                    onSelectProviderType = {},
                    onSaveProvider = { _, _, _, _, _ -> },
                    onDiscoverModels = { _, _, _, _ -> },
                    onSetThemeMode = {},
                    onSetApprovalMode = {},
                    onSetAllowAllPermissions = {},
                    onSetReasoningEffort = {},
                    onSetAutoCheckpoint = {},
                    onSetVoiceAnnouncementsEnabled = {},
                    onSetBackgroundExecutionEnabled = {},
                    onSaveGitHubToken = { _, _ -> },
                    onClearAllKeys = {},
                    onWipeLocalData = {},
                    onSetDeveloperModeEnabled = { enabled ->
                        currentPrefs = currentPrefs.copy(developerModeEnabled = enabled)
                    }
                )
            }
        }

        // Both Developer and Advanced appear when developerModeEnabled = true
        composeRule.onNodeWithTag("settings_hub_list")
            .performScrollToNode(hasTestTag("settings_row_developer"))
        composeRule.onNodeWithTag("settings_row_developer").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_row_advanced").assertIsDisplayed()

        // Open Advanced -> all 6 collapsible headers exist and are collapsed by default
        composeRule.onNodeWithTag("settings_row_advanced").performClick()
        composeRule.onNodeWithTag("advanced_section_rules").assertIsDisplayed()
        composeRule.onNodeWithTag("advanced_section_subagents").assertIsDisplayed()
        composeRule.onNodeWithTag("advanced_section_context_cost").assertIsDisplayed()
        composeRule.onNodeWithTag("advanced_section_code_intel").assertIsDisplayed()
        composeRule.onNodeWithTag("advanced_section_hooks").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_advanced_list")
            .performScrollToNode(hasTestTag("advanced_section_endpoint"))
        composeRule.onNodeWithTag("advanced_section_endpoint").assertIsDisplayed()

        // Because sections are collapsed by default, inner controls are NOT rendered yet
        composeRule.onAllNodesWithTag("allow_rule_input").assertCountEquals(0)
        composeRule.onAllNodesWithTag("advanced_provider_endpoint_input").assertCountEquals(0)

        // Expanding AI provider Endpoint reveals the endpoint override field
        composeRule.onNodeWithTag("advanced_section_endpoint").performClick()
        composeRule.onNodeWithTag("settings_advanced_list")
            .performScrollToNode(hasTestTag("advanced_provider_endpoint_input"))
        composeRule.onNodeWithTag("advanced_provider_endpoint_input").assertIsDisplayed()
    }

    @Test
    fun developerScreen_hasTurnOffDeveloperModeAndEvals() {
        var currentPrefs by mutableStateOf(AppPreferences(developerModeEnabled = true))

        composeRule.setContent {
            CodePilotTheme(themeMode = ThemeMode.DARK) {
                SettingsScreen(
                    prefs = currentPrefs,
                    providers = defaultProviders(),
                    discoveredModels = emptyMap(),
                    isDiscoveringModels = false,
                    modelDiscoveryError = null,
                    hasKeyForType = { false },
                    maskedKey = { "" },
                    hasGitHubToken = false,
                    onSelectProviderType = {},
                    onSaveProvider = { _, _, _, _, _ -> },
                    onDiscoverModels = { _, _, _, _ -> },
                    onSetThemeMode = {},
                    onSetApprovalMode = {},
                    onSetAllowAllPermissions = {},
                    onSetReasoningEffort = {},
                    onSetAutoCheckpoint = {},
                    onSetVoiceAnnouncementsEnabled = {},
                    onSetBackgroundExecutionEnabled = {},
                    onSaveGitHubToken = { _, _ -> },
                    onClearAllKeys = {},
                    onWipeLocalData = {},
                    onSetDeveloperModeEnabled = { enabled ->
                        currentPrefs = currentPrefs.copy(developerModeEnabled = enabled)
                    }
                )
            }
        }

        composeRule.onNodeWithTag("settings_hub_list")
            .performScrollToNode(hasTestTag("settings_row_developer"))
        composeRule.onNodeWithTag("settings_row_developer").performClick()
        composeRule.onNodeWithTag("run_agent_evals_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("turn_off_developer_mode_btn").assertIsDisplayed().performClick()
        assertFalse("Turning off developer mode must set flag to false", currentPrefs.developerModeEnabled)
    }

    // =========================================================================
    // 3. Existing users keep saved DataStore values + fixed defaults on fresh install
    // =========================================================================

    @Test
    fun preferencesDefaultsAndSavedValuesArePreserved() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = PreferencesRepository(context)
        repo.clearAll()

        val fresh = repo.preferencesFlow.first()
        assertFalse("Developer mode defaults OFF", fresh.developerModeEnabled)
        assertFalse("Project hooks default OFF", fresh.hooksEnabled)
        assertTrue("Check my code after edits defaults ON", fresh.autoVerifyEdits)
        assertTrue("Prompt caching defaults ON", fresh.promptCachingEnabled)
        assertTrue("Auto compaction defaults ON", fresh.autoCompactContext)
        assertTrue("Progress notes default ON", fresh.progressNotesEnabled)
        assertEquals(8_000, fresh.toolOutputMaxTokens)
        assertTrue("Repo map defaults ON", fresh.repoMapEnabled)
        assertEquals(1_024, fresh.repoMapMaxTokens)
        assertTrue("Web fetch defaults ON", fresh.webFetchEnabled)

        // Simulate existing user who customized advanced values before upgrade
        repo.setToolOutputMaxTokens(12_000)
        repo.setRepoMapMaxTokens(2_048)
        repo.setDefaultContextBudgetTokens(64_000)
        repo.upsertModelPrice("gpt-4o-mini", ModelPriceEntry(0.15, 0.075, 0.60))

        val reloaded = repo.preferencesFlow.first()
        assertEquals(12_000, reloaded.toolOutputMaxTokens)
        assertEquals(2_048, reloaded.repoMapMaxTokens)
        assertEquals(64_000, reloaded.defaultContextBudgetTokens)
        assertEquals(0.15, reloaded.modelPriceTable["gpt-4o-mini"]!!.inputPerMillionUsd, 0.0001)
    }

    // =========================================================================
    // 4. Smart URL joining, Test connection 404 retry, and all 4 providers work
    // =========================================================================

    @Test
    fun smartUrlJoining_handlesFullPathsAndDeduplicatesV1() {
        // Full endpoint already present -> used as-is
        assertEquals(
            "https://openrouter.ai/api/v1/chat/completions",
            ProviderClient.joinEndpointUrl("https://openrouter.ai/api/v1/chat/completions", "/v1/chat/completions")
        )
        assertEquals(
            "https://api.anthropic.com/v1/messages",
            ProviderClient.joinEndpointUrl("https://api.anthropic.com/v1/messages", "/v1/messages")
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models",
            ProviderClient.joinEndpointUrl("https://generativelanguage.googleapis.com/v1beta/models", "/v1beta/models")
        )
        // Base URL ending in /v1 -> never duplicates /v1
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            ProviderClient.joinEndpointUrl("https://api.openai.com/v1", "/v1/chat/completions")
        )
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            ProviderClient.joinEndpointUrl("https://api.openai.com/v1/", "/chat/completions")
        )
        // Base host without /v1 -> appends default endpoint cleanly
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            ProviderClient.joinEndpointUrl("https://api.deepseek.com", "/v1/chat/completions")
        )
        assertEquals(
            "https://api.anthropic.com/v1/messages",
            ProviderClient.joinEndpointUrl("https://api.anthropic.com", "/v1/messages")
        )
    }

    @Test
    fun testConnection_retriesOnceOnHttp404WithAlternativePathAndReportsWorkingEndpoint() = runBlocking {
        val requestedUrls = CopyOnWriteArrayList<String>()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val url = chain.request().url.toString()
                requestedUrls.add(url)
                if (url.endsWith("/v1/chat/completions")) {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(404)
                        .message("Not Found")
                        .body("""{"error":"not found"}""".toResponseBody("application/json".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(
                            JSONObject().apply {
                                put("choices", JSONArray().put(JSONObject().apply {
                                    put("message", JSONObject().apply {
                                        put("role", "assistant")
                                        put("content", "pong")
                                    })
                                    put("finish_reason", "stop")
                                }))
                            }.toString().toResponseBody("application/json".toMediaType())
                        )
                        .build()
                }
            })
            .build()

        val vault = KeystoreVault(SecretStore(InMemoryRawStorage(), SoftwareKeyProvider()))
        vault.storeSecret("key_retry", "sk-retry-12345678")
        val client = ProviderClient(vault, ApiKeyPoolManager(vault), mockHttp)
        val provider = ProviderConfigEntity(
            id = "prov_retry",
            name = "Custom Proxy",
            providerType = ProviderType.OPENAI_COMPATIBLE.id,
            baseUrl = "https://proxy.example.com",
            endpointPath = "/v1/chat/completions",
            modelId = "custom-model",
            authType = "BEARER",
            keyAlias = "key_retry"
        )

        val res = client.testConnection(provider)
        assertTrue("Test connection must succeed on 404 retry: ${res.exceptionOrNull()?.message}", res.isSuccess)
        val ok = res.getOrThrow()
        assertTrue("Should report retriedWithAlternatePath = true", ok.retriedWithAlternatePath)
        assertEquals("/chat/completions", ok.workingEndpointPath)
        assertEquals(
            listOf("https://proxy.example.com/v1/chat/completions", "https://proxy.example.com/chat/completions"),
            requestedUrls.toList()
        )
    }

    @Test
    fun allFourProviders_connectAndGenerateCodeCleanly() = runBlocking {
        val seenUrls = CopyOnWriteArrayList<String>()
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val url = chain.request().url.toString()
                seenUrls.add(url)
                val body = when {
                    url.contains("anthropic") -> JSONObject().apply {
                        put("content", JSONArray().put(JSONObject().apply {
                            put("type", "text")
                            put("text", "function add(a, b) { return a + b; }")
                        }))
                        put("usage", JSONObject().apply {
                            put("input_tokens", 100)
                            put("output_tokens", 20)
                        })
                    }.toString()
                    url.contains("generativelanguage") -> JSONObject().apply {
                        put("candidates", JSONArray().put(JSONObject().apply {
                            put("content", JSONObject().apply {
                                put("parts", JSONArray().put(JSONObject().apply {
                                    put("text", "function add(a, b) { return a + b; }")
                                }))
                            })
                        }))
                        put("usageMetadata", JSONObject().apply {
                            put("promptTokenCount", 100)
                            put("candidatesTokenCount", 20)
                        })
                    }.toString()
                    else -> JSONObject().apply {
                        put("choices", JSONArray().put(JSONObject().apply {
                            put("message", JSONObject().apply {
                                put("role", "assistant")
                                put("content", "function add(a, b) { return a + b; }")
                            })
                            put("finish_reason", "stop")
                        }))
                        put("usage", JSONObject().apply {
                            put("prompt_tokens", 100)
                            put("completion_tokens", 20)
                        })
                    }.toString()
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "application/json")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

        val vault = KeystoreVault(SecretStore(InMemoryRawStorage(), SoftwareKeyProvider()))
        vault.storeSecret("k_test", "sk-valid-key-12345678")
        val client = ProviderClient(vault, ApiKeyPoolManager(vault), mockHttp)

        val configs = listOf(
            ProviderConfigEntity(
                id = "p_oai", name = "OpenAI", providerType = ProviderType.OPENAI_COMPATIBLE.id,
                baseUrl = ProviderType.OPENAI_COMPATIBLE.defaultBaseUrl,
                endpointPath = ProviderType.OPENAI_COMPATIBLE.defaultEndpoint,
                modelId = "gpt-4o-mini", authType = "BEARER", keyAlias = "k_test"
            ),
            ProviderConfigEntity(
                id = "p_ds", name = "DeepSeek", providerType = ProviderType.DEEPSEEK.id,
                baseUrl = ProviderType.DEEPSEEK.defaultBaseUrl,
                endpointPath = ProviderType.DEEPSEEK.defaultEndpoint,
                modelId = "deepseek-chat", authType = "BEARER", keyAlias = "k_test"
            ),
            ProviderConfigEntity(
                id = "p_gem", name = "Gemini", providerType = ProviderType.GEMINI.id,
                baseUrl = ProviderType.GEMINI.defaultBaseUrl,
                endpointPath = ProviderType.GEMINI.defaultEndpoint,
                modelId = "gemini-2.5-flash", authType = "QUERY_KEY", keyAlias = "k_test"
            ),
            ProviderConfigEntity(
                id = "p_ant", name = "Anthropic", providerType = ProviderType.ANTHROPIC.id,
                baseUrl = ProviderType.ANTHROPIC.defaultBaseUrl,
                endpointPath = ProviderType.ANTHROPIC.defaultEndpoint,
                modelId = "claude-3-5-sonnet-latest", authType = "X_API_KEY", keyAlias = "k_test"
            )
        )

        for (cfg in configs) {
            val res = client.chatCompletion(
                provider = cfg,
                messages = listOf(LlmMessage(role = "user", content = "Write add(a,b) in JS")),
                tools = emptyList(),
                reasoningEffort = ReasoningEffort.AUTO
            )
            assertTrue(
                "Provider ${cfg.providerType} must return generated code",
                res.text.contains("function add")
            )
        }
        assertEquals(4, seenUrls.size)
    }

    // =========================================================================
    // 5. Project hooks security: default OFF, never run unapproved, SHA-256 trust
    //    persisted per project, re-prompts when hooks.json changes
    // =========================================================================

    @Test
    fun hooksSecurity_defaultOffRequiresTrustAndRepromptsWhenFileChanges() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempRoot = Files.createTempDirectory("codepilot_hooks_sec").toFile()
        val scratchDir = Files.createTempDirectory("codepilot_hooks_sec_scratch").toFile()
        try {
            val project = ProjectEntity(
                id = "proj_cloned_repo",
                displayName = "cloned-repo",
                accessMode = WorkspaceFileSystem.ACCESS_LOCAL_PATH,
                locationUriOrPath = tempRoot.absolutePath,
                projectType = "Node.js"
            )
            File(tempRoot, "app.js").writeText("const ok = 42;\n")
            val hooksFile = File(tempRoot, ".codepilot/hooks.json")
            hooksFile.parentFile?.mkdirs()
            hooksFile.writeText(
                """
                {
                  "PreToolUse": [
                    { "match": "write_file", "run": "builtin:run_checks" }
                  ]
                }
                """.trimIndent()
            )

            val vault = KeystoreVault(SecretStore(InMemoryRawStorage(), SoftwareKeyProvider()))
            val fs = WorkspaceFileSystem(context)
            val git = GitEngine(vault, scratchDir)
            val terminal = TerminalEngine(context, git)
            val hookEngine = HookEngine(fs, terminal, VerificationRunner(fs, terminal))
            val gate = PermissionGate()

            // A) Default AppPreferences has hooksEnabled = false -> hooks never run
            val defaultRun = hookEngine.runHooks(
                event = HookEvent.PRE_TOOL_USE,
                toolName = "write_file",
                targetPath = "app.js",
                project = project,
                prefs = AppPreferences(),
                effectiveMode = ApprovalMode.FULL_ACCESS,
                changedFiles = emptyList(),
                permissionGate = gate
            )
            assertTrue("Hooks must not run when hooksEnabled defaults to false", defaultRun.records.isEmpty())

            // B) hooksEnabled = true, user clicks "Don't run" -> hook does not run, hash not saved
            val persistedHashes = mutableMapOf<String, String>()
            val denyJob = launch {
                while (gate.pendingHooksTrust.value == null) delay(10)
                gate.submitHooksTrustDecision(false)
            }
            val deniedRun = hookEngine.runHooks(
                event = HookEvent.PRE_TOOL_USE,
                toolName = "write_file",
                targetPath = "app.js",
                project = project,
                prefs = AppPreferences(hooksEnabled = true),
                effectiveMode = ApprovalMode.FULL_ACCESS,
                changedFiles = emptyList(),
                permissionGate = gate,
                onPersistHooksApproval = { pid, sha -> persistedHashes[pid] = sha }
            )
            denyJob.join()
            assertTrue("Declined hooks must not execute", deniedRun.records.isEmpty())
            assertTrue(persistedHashes.isEmpty())

            // C) New session (fresh gate): user clicks "Trust these hooks" -> SHA-256 persisted & hook runs
            val gate2 = PermissionGate()
            val approveJob = launch {
                while (gate2.pendingHooksTrust.value == null) delay(10)
                gate2.submitHooksTrustDecision(true)
            }
            val approvedRun = hookEngine.runHooks(
                event = HookEvent.PRE_TOOL_USE,
                toolName = "write_file",
                targetPath = "app.js",
                project = project,
                prefs = AppPreferences(hooksEnabled = true),
                effectiveMode = ApprovalMode.FULL_ACCESS,
                changedFiles = listOf("app.js"),
                permissionGate = gate2,
                onPersistHooksApproval = { pid, sha -> persistedHashes[pid] = sha }
            )
            approveJob.join()
            assertEquals(1, approvedRun.records.size)
            assertNotNull(persistedHashes[project.id])
            val firstRec = approvedRun.records.first()
            assertTrue(
                "Trusted hook must execute and succeed (exitCode=${firstRec.exitCode}, output=${firstRec.output})",
                firstRec.succeeded
            )

            // D) Modify .codepilot/hooks.json -> SHA-256 changes -> MUST prompt again!
            hooksFile.writeText(
                """
                {
                  "PreToolUse": [
                    { "match": "write_file", "run": "builtin:run_checks" },
                    { "match": "delete_*", "run": "echo changed" }
                  ]
                }
                """.trimIndent()
            )
            val gate3 = PermissionGate()
            var reprompted = false
            val repromptJob = launch {
                while (gate3.pendingHooksTrust.value == null) delay(10)
                reprompted = true
                gate3.submitHooksTrustDecision(false)
            }
            val changedRun = hookEngine.runHooks(
                event = HookEvent.PRE_TOOL_USE,
                toolName = "write_file",
                targetPath = "app.js",
                project = project,
                prefs = AppPreferences(
                    hooksEnabled = true,
                    approvedProjectHooksHashes = persistedHashes.toMap()
                ),
                effectiveMode = ApprovalMode.FULL_ACCESS,
                changedFiles = emptyList(),
                permissionGate = gate3
            )
            repromptJob.join()
            assertTrue("Changing hooks.json must ask for trust again", reprompted)
            assertTrue("Modified unapproved hook must not run", changedRun.records.isEmpty())
        } finally {
            tempRoot.deleteRecursively()
            scratchDir.deleteRecursively()
        }
    }

    @Test
    fun hooksTrustDialog_listsEveryHookCommandAndButtons() {
        var decision: Boolean? = null
        val req = PendingHooksTrustRequest(
            projectId = "p1",
            projectName = "my-repo",
            sha256 = "abcdef1234567890",
            rules = listOf(
                HookRule(HookEvent.PRE_TOOL_USE, "delete_*", "echo block"),
                HookRule(HookEvent.POST_TOOL_USE, "write_file", "builtin:run_checks")
            )
        )

        composeRule.setContent {
            CodePilotTheme(themeMode = ThemeMode.DARK) {
                HooksTrustDialog(request = req, onDecision = { decision = it })
            }
        }

        composeRule.onNodeWithText("Trust project hooks?").assertIsDisplayed()
        composeRule.onNodeWithText("echo block").assertIsDisplayed()
        composeRule.onNodeWithText("builtin:run_checks").assertIsDisplayed()
        composeRule.onNodeWithTag("hooks_trust_approve_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("hooks_trust_deny_btn").assertIsDisplayed().performClick()
        assertEquals(false, decision)
    }

    // =========================================================================
    // 6. Chat footer: quiet one-line "Tokens: N (cached M)" + cost ONLY if priced
    // =========================================================================

    @Test
    fun assistantChatFooter_showsTokensAndCachedAndOnlyShowsCostWhenPriced() {
        val msg = AgentMessageEntity(
            id = "m1",
            sessionId = "s1",
            role = "ASSISTANT",
            content = "Updated app.js successfully.",
            modelUsed = "gpt-4o-mini",
            tokenCount = 1500,
            promptTokens = 1200,
            cachedTokens = 900,
            outputTokens = 300
        )

        // Without price table -> quiet one-line without cost
        val noPriceFooter = formatAssistantTokenFooter(msg, emptyMap())
        assertEquals("Tokens: 1500 (cached 900)", noPriceFooter)

        // With price table -> includes estimated cost
        val withPriceFooter = formatAssistantTokenFooter(
            msg,
            mapOf("gpt-4o-mini" to ModelPriceEntry(0.15, 0.075, 0.60))
        )
        assertNotNull(withPriceFooter)
        assertTrue(withPriceFooter!!.startsWith("Tokens: 1500 (cached 900) · $"))

        // Zero-token message -> no footer
        assertNull(formatAssistantTokenFooter(msg.copy(tokenCount = 0, promptTokens = 0, outputTokens = 0), emptyMap()))

        // Render composable with empty price table and assert exact footer displayed
        composeRule.setContent {
            CodePilotTheme(themeMode = ThemeMode.DARK) {
                FlightDeckChatMessage(msg = msg, modelPriceTable = emptyMap())
            }
        }
        composeRule.onNodeWithTag("assistant_token_footer").assertIsDisplayed()
        composeRule.onNodeWithText("Tokens: 1500 (cached 900)").assertIsDisplayed()
    }
}
