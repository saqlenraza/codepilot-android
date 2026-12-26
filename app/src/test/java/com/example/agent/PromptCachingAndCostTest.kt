package com.example.agent

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.ai.ApiKeyPoolManager
import com.example.ai.CostEstimator
import com.example.ai.ProviderClient
import com.example.ai.ProviderType
import com.example.core.security.KeystoreVault
import com.example.core.security.SecretStore
import com.example.data.local.AgentSessionEntity
import com.example.data.local.CodePilotDatabase
import com.example.data.local.CustomAgentEntity
import com.example.data.local.ProjectEntity
import com.example.data.local.ProviderConfigEntity
import com.example.data.local.SkillEntity
import com.example.data.prefs.AppPreferences
import com.example.data.prefs.ApprovalMode
import com.example.data.prefs.ModelPriceEntry
import com.example.filesystem.CheckpointManager
import com.example.filesystem.WorkspaceFileSystem
import com.example.runtime.GitEngine
import com.example.runtime.TerminalEngine
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PromptCachingAndCostTest {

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

    private fun readRequestBody(request: okhttp3.Request): String {
        val body = request.body ?: return ""
        val buffer = Buffer()
        body.writeTo(buffer)
        return buffer.readUtf8()
    }

    private fun countOccurrences(haystack: String, needle: String): Int {
        var count = 0
        var idx = 0
        while (true) {
            idx = haystack.indexOf(needle, idx)
            if (idx < 0) break
            count++
            idx += needle.length
        }
        return count
    }

    private fun newLocalProject(root: File): ProjectEntity = ProjectEntity(
        id = "proj_${UUID.randomUUID().toString().take(8)}",
        displayName = root.name,
        accessMode = WorkspaceFileSystem.ACCESS_LOCAL_PATH,
        locationUriOrPath = root.absolutePath,
        projectType = "Node.js"
    )

    private fun defaultAgent() = CustomAgentEntity(
        id = "agent_cache_test",
        name = "Coder",
        roleType = "DEVELOPER",
        description = "Prompt caching test agent",
        systemInstructions = "Answer concisely.",
        allowedToolsCsv = "write_file,read_file,grep_files,glob_files,patch_file"
    )

    @Test
    fun secondTurn_anthropicShowsCacheHit_byteStablePrefix_andAtMostFourCacheControlBreakpoints() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, CodePilotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val workspaceDir = Files.createTempDirectory("cache_anthropic_ws_").toFile()
        val scratchDir = Files.createTempDirectory("cache_anthropic_scratch_").toFile()

        try {
            File(workspaceDir, "AGENTS.md").writeText("# Project Memory\nSTATIC_AGENTS_MEMORY_TOKEN\n")
            File(workspaceDir, "src").mkdirs()
            File(workspaceDir, "src/first.js").writeText("console.log('first');\n")

            val project = newLocalProject(workspaceDir)
            db.projectDao().upsert(project)

            // Seed skills in reverse order to verify deterministic alphabetical ordering
            db.skillDao().upsert(
                SkillEntity(
                    id = "skill_z",
                    name = "zebra-skill",
                    description = "Zebra guidelines",
                    scope = "GLOBAL",
                    markdownContent = "---\nname: zebra-skill\ndescription: Zebra guidelines\n---\nZebra body",
                    isEnabled = true
                )
            )
            db.skillDao().upsert(
                SkillEntity(
                    id = "skill_a",
                    name = "alpha-skill",
                    description = "Alpha guidelines",
                    scope = "GLOBAL",
                    markdownContent = "---\nname: alpha-skill\ndescription: Alpha guidelines\n---\nAlpha body",
                    isEnabled = true
                )
            )

            val store = SecretStore(InMemoryRawStorage(), SoftwareKeyProvider())
            val vault = KeystoreVault(store).apply { storeSecret("key_anthropic", "sk-ant-test-key") }
            val pool = ApiKeyPoolManager(vault)

            db.providerDao().upsert(
                ProviderConfigEntity(
                    id = "prov_anthropic",
                    name = "Anthropic",
                    providerType = ProviderType.ANTHROPIC.id,
                    baseUrl = "https://api.anthropic.test",
                    endpointPath = "/v1/messages",
                    modelId = "claude-sonnet-4-20250514",
                    authType = "X_API_KEY",
                    keyAlias = "key_anthropic",
                    priorityOrder = 0,
                    isEnabled = true,
                    supportsTools = true
                )
            )

            val capturedRequests = CopyOnWriteArrayList<String>()
            val callIndex = AtomicInteger(0)

            val mockHttp = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    val rawReq = readRequestBody(chain.request())
                    capturedRequests.add(rawReq)
                    val turn = callIndex.incrementAndGet()
                    val cacheRead = if (turn >= 2) 1_450 else 0
                    val cacheCreate = if (turn == 1) 1_450 else 0
                    val responseBody = JSONObject().apply {
                        put("id", "msg_test_$turn")
                        put("type", "message")
                        put("role", "assistant")
                        put("content", JSONArray().put(JSONObject().apply {
                            put("type", "text")
                            put("text", "Completed turn $turn.")
                        }))
                        put("usage", JSONObject().apply {
                            put("input_tokens", 200)
                            put("cache_creation_input_tokens", cacheCreate)
                            put("cache_read_input_tokens", cacheRead)
                            put("output_tokens", 50)
                        })
                    }.toString()
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Type", "application/json")
                        .body(responseBody.toResponseBody("application/json".toMediaType()))
                        .build()
                })
                .build()

            val fs = WorkspaceFileSystem(context)
            val git = GitEngine(vault, scratchDir)
            val terminal = TerminalEngine(context, git)
            val engine = CodingAgentEngine(
                fileSystem = fs,
                checkpointManager = CheckpointManager(context, fs, db.checkpointDao()),
                terminalEngine = terminal,
                gitEngine = git,
                mcpClient = McpClient(vault, McpOAuthManager(vault)),
                skillManager = SkillManager(vault, File(scratchDir, "skills")),
                permissionGate = PermissionGate(),
                providerClient = ProviderClient(vault, pool, mockHttp),
                providerDao = db.providerDao(),
                sessionDao = db.agentSessionDao(),
                mcpDao = db.mcpServerDao(),
                skillDao = db.skillDao(),
                keyPoolManager = pool
            )

            val session = AgentSessionEntity(
                id = "sess_anthropic_cache",
                projectId = project.id,
                title = "Anthropic Cache Session",
                agentId = defaultAgent().id,
                approvalMode = ApprovalMode.FULL_ACCESS.name,
                reasoningEffort = "AUTO"
            )
            db.agentSessionDao().upsertSession(session)

            val prefs = AppPreferences(
                approvalMode = ApprovalMode.FULL_ACCESS,
                allowAllPermissions = true,
                autoCheckpointBeforeEdits = false,
                autoVerifyEdits = false,
                progressNotesEnabled = true,
                promptCachingEnabled = true
            )

            // Turn 1
            val turn1 = engine.runUserPrompt(
                project = project,
                session = session,
                agent = defaultAgent(),
                userPrompt = "Turn 1: Explain src/first.js briefly.",
                prefs = prefs,
                activeOpenFilePath = "src/first.js"
            )
            assertTrue("Turn 1 should succeed: ${turn1.finalAssistantText}", turn1.succeeded)
            assertEquals(0, turn1.cachedTokens)

            // Mutate volatile workspace state before Turn 2 (new file + different open file + progress notes)
            File(workspaceDir, "src/added_later.js").writeText("console.log('second');\n")
            File(workspaceDir, ".codepilot").mkdirs()
            File(workspaceDir, ContextManager.PROGRESS_NOTES_PATH).writeText(
                "# CodePilot Session Progress Notes\n- Volatile progress item\n"
            )

            // Turn 2 in the same chat session
            val turn2 = engine.runUserPrompt(
                project = project,
                session = session,
                agent = defaultAgent(),
                userPrompt = "Turn 2: Now explain src/added_later.js briefly.",
                prefs = prefs,
                activeOpenFilePath = "src/added_later.js"
            )
            assertTrue("Turn 2 should succeed: ${turn2.finalAssistantText}", turn2.succeeded)
            assertEquals("Second turn must report Anthropic cache hit", 1_450, turn2.cachedTokens)

            // Verify persisted Room usage on the session
            val persistedSession = db.agentSessionDao().getSession(session.id)
            assertNotNull(persistedSession)
            assertEquals(1_450L, persistedSession!!.cachedTokens)
            assertEquals(100L, persistedSession.outputTokens)
            assertTrue("Persisted prompt tokens should include both turns", persistedSession.promptTokens >= 1_650L)
            assertEquals("claude-sonnet-4-20250514", persistedSession.lastModelId)

            assertEquals(2, capturedRequests.size)
            val req1 = JSONObject(capturedRequests[0])
            val req2 = JSONObject(capturedRequests[1])

            // 1. Tools array is deterministically sorted and 100% byte-identical between turns
            val tools1 = req1.getJSONArray("tools")
            val tools2 = req2.getJSONArray("tools")
            assertEquals("Tools definition payload must be byte-identical across turns", tools1.toString(), tools2.toString())
            val toolNames = (0 until tools1.length()).map { tools1.getJSONObject(it).getString("name") }
            assertEquals("Tools must be sorted alphabetically", toolNames.sorted(), toolNames)

            // 2. System prefix is 100% byte-identical between turns (even after file tree & open file changed!)
            val sys1 = req1.getJSONArray("system")
            val sys2 = req2.getJSONArray("system")
            assertEquals("System prefix must be byte-identical across turns", sys1.toString(), sys2.toString())

            val sysText = (0 until sys1.length()).joinToString("\n") { sys1.getJSONObject(it).getString("text") }
            val idxSystem = sysText.indexOf("CodePilot")
            val idxAgents = sysText.indexOf("STATIC_AGENTS_MEMORY_TOKEN")
            val idxAlphaSkill = sysText.indexOf("alpha-skill")
            val idxZebraSkill = sysText.indexOf("zebra-skill")
            assertTrue("System prompt must come first", idxSystem >= 0)
            assertTrue("AGENTS.md must follow system prompt", idxAgents > idxSystem)
            assertTrue("Skills index must follow AGENTS.md", idxAlphaSkill > idxAgents)
            assertTrue("Skills index must be sorted deterministically", idxZebraSkill > idxAlphaSkill)

            // No volatile data in the static prefix
            assertFalse("No timestamps in prefix", sysText.contains("Local Time:"))
            assertFalse("No open file in prefix", sysText.contains("Active Open File:"))
            assertFalse("No file listing in prefix", sysText.contains("src/first.js"))
            assertFalse("No newly added file in prefix", sysText.contains("src/added_later.js"))
            assertFalse("No progress.md in prefix", sysText.contains("Volatile progress item"))

            // 3. Volatile context appears ONLY on the final user message of Turn 2, NOT persisted in Turn 1 history
            fun extractAnthropicMsgText(msgObj: JSONObject): String {
                val content = msgObj.opt("content")
                return when (content) {
                    is String -> content
                    is JSONArray -> (0 until content.length()).joinToString("\n") { i ->
                        content.optJSONObject(i)?.optString("text").orEmpty()
                    }
                    else -> content?.toString().orEmpty()
                }
            }
            val msgs2 = req2.getJSONArray("messages")
            val turn1ReplayedMsg = extractAnthropicMsgText(msgs2.getJSONObject(0))
            val turn2FinalMsg = extractAnthropicMsgText(msgs2.getJSONObject(msgs2.length() - 1))
            assertFalse("Turn 1 history must NOT contain ephemeral workspace_context", turn1ReplayedMsg.contains("<workspace_context>"))
            assertTrue("Final user turn must contain volatile workspace_context", turn2FinalMsg.contains("<workspace_context>"))
            assertTrue("Final user turn must contain updated open file", turn2FinalMsg.contains("src/added_later.js"))
            assertTrue("Final user turn must contain Local Time", turn2FinalMsg.contains("Local Time:"))
            assertTrue("Final user turn must contain progress notes", turn2FinalMsg.contains("Volatile progress item"))

            // 4. Anthropic cache_control breakpoints strictly <= 4 (Turn 1 = 2, Turn 2 = 3)
            val ccTurn1 = countOccurrences(capturedRequests[0], "\"cache_control\"")
            val ccTurn2 = countOccurrences(capturedRequests[1], "\"cache_control\"")
            assertEquals("Turn 1 should place 2 breakpoints (tools + system)", 2, ccTurn1)
            assertEquals("Turn 2 should place 3 breakpoints (tools + system + last stable history msg)", 3, ccTurn2)
            assertTrue("Anthropic cache_control breakpoints must never exceed 4", ccTurn2 <= 4)

            // 5. Turning promptCachingEnabled = false suppresses ALL cache_control fields
            val turn3 = engine.runUserPrompt(
                project = project,
                session = session,
                agent = defaultAgent(),
                userPrompt = "Turn 3 with caching disabled",
                prefs = prefs.copy(promptCachingEnabled = false),
                activeOpenFilePath = "src/added_later.js"
            )
            assertTrue(turn3.succeeded)
            assertEquals(
                "Disabling promptCachingEnabled must send 0 cache_control markers",
                0,
                countOccurrences(capturedRequests[2], "\"cache_control\"")
            )
        } finally {
            db.close()
            workspaceDir.deleteRecursively()
            scratchDir.deleteRecursively()
        }
    }

    @Test
    fun nonAnthropicProviders_sendZeroCacheControl_andReportSecondTurnCacheHits() = runBlocking {
        data class ProviderCase(
            val type: ProviderType,
            val modelId: String,
            val baseUrl: String,
            val endpointPath: String,
            val authType: String,
            val responseBuilder: (turn: Int) -> String
        )

        val cases = listOf(
            ProviderCase(
                type = ProviderType.OPENAI,
                modelId = "gpt-4.1",
                baseUrl = "https://api.openai.test",
                endpointPath = "/v1/chat/completions",
                authType = "BEARER",
                responseBuilder = { turn ->
                    JSONObject().apply {
                        put("choices", JSONArray().put(JSONObject().apply {
                            put("message", JSONObject().apply {
                                put("role", "assistant")
                                put("content", "OpenAI turn $turn reply.")
                            })
                            put("finish_reason", "stop")
                        }))
                        put("usage", JSONObject().apply {
                            put("prompt_tokens", 1_600)
                            put("completion_tokens", 40)
                            put("prompt_tokens_details", JSONObject().apply {
                                put("cached_tokens", if (turn >= 2) 1_100 else 0)
                            })
                        })
                    }.toString()
                }
            ),
            ProviderCase(
                type = ProviderType.DEEPSEEK,
                modelId = "deepseek-chat",
                baseUrl = "https://api.deepseek.test",
                endpointPath = "/v1/chat/completions",
                authType = "BEARER",
                responseBuilder = { turn ->
                    JSONObject().apply {
                        put("choices", JSONArray().put(JSONObject().apply {
                            put("message", JSONObject().apply {
                                put("role", "assistant")
                                put("content", "DeepSeek turn $turn reply.")
                            })
                            put("finish_reason", "stop")
                        }))
                        put("usage", JSONObject().apply {
                            put("prompt_tokens", 1_600)
                            put("completion_tokens", 40)
                            put("prompt_cache_hit_tokens", if (turn >= 2) 1_250 else 0)
                            put("prompt_cache_miss_tokens", if (turn >= 2) 350 else 1_600)
                        })
                    }.toString()
                }
            ),
            ProviderCase(
                type = ProviderType.GEMINI,
                modelId = "gemini-2.5-flash",
                baseUrl = "https://generativelanguage.test/v1beta",
                endpointPath = "/models/{model}:generateContent",
                authType = "QUERY_KEY",
                responseBuilder = { turn ->
                    JSONObject().apply {
                        put("candidates", JSONArray().put(JSONObject().apply {
                            put("content", JSONObject().apply {
                                put("role", "model")
                                put("parts", JSONArray().put(JSONObject().apply {
                                    put("text", "Gemini turn $turn reply.")
                                }))
                            })
                            put("finishReason", "STOP")
                        }))
                        put("usageMetadata", JSONObject().apply {
                            put("promptTokenCount", 1_600)
                            put("candidatesTokenCount", 40)
                            if (turn >= 2) put("cachedContentTokenCount", 1_300)
                        })
                    }.toString()
                }
            )
        )

        val context = ApplicationProvider.getApplicationContext<Context>()
        for (spec in cases) {
            val db = Room.inMemoryDatabaseBuilder(context, CodePilotDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            val workspaceDir = Files.createTempDirectory("cache_${spec.type.id.lowercase()}_ws_").toFile()
            val scratchDir = Files.createTempDirectory("cache_${spec.type.id.lowercase()}_scratch_").toFile()

            try {
                File(workspaceDir, "AGENTS.md").writeText("# Rules\nSTABLE_PREFIX_MARKER\n")
                File(workspaceDir, "index.js").writeText("console.log('hi');\n")
                val project = newLocalProject(workspaceDir)
                db.projectDao().upsert(project)

                val store = SecretStore(InMemoryRawStorage(), SoftwareKeyProvider())
                val vault = KeystoreVault(store).apply { storeSecret("key_p", "sk-test-key") }
                val pool = ApiKeyPoolManager(vault)

                db.providerDao().upsert(
                    ProviderConfigEntity(
                        id = "prov_${spec.type.id.lowercase()}",
                        name = spec.type.displayName,
                        providerType = spec.type.id,
                        baseUrl = spec.baseUrl,
                        endpointPath = spec.endpointPath,
                        modelId = spec.modelId,
                        authType = spec.authType,
                        keyAlias = "key_p",
                        priorityOrder = 0,
                        isEnabled = true,
                        supportsTools = true
                    )
                )

                val captured = CopyOnWriteArrayList<String>()
                val callNum = AtomicInteger(0)
                val mockHttp = OkHttpClient.Builder()
                    .addInterceptor(Interceptor { chain ->
                        captured.add(readRequestBody(chain.request()))
                        val turn = callNum.incrementAndGet()
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .header("Content-Type", "application/json")
                            .body(spec.responseBuilder(turn).toResponseBody("application/json".toMediaType()))
                            .build()
                    })
                    .build()

                val fs = WorkspaceFileSystem(context)
                val git = GitEngine(vault, scratchDir)
                val terminal = TerminalEngine(context, git)
                val engine = CodingAgentEngine(
                    fileSystem = fs,
                    checkpointManager = CheckpointManager(context, fs, db.checkpointDao()),
                    terminalEngine = terminal,
                    gitEngine = git,
                    mcpClient = McpClient(vault, McpOAuthManager(vault)),
                    skillManager = SkillManager(vault, File(scratchDir, "skills")),
                    permissionGate = PermissionGate(),
                    providerClient = ProviderClient(vault, pool, mockHttp),
                    providerDao = db.providerDao(),
                    sessionDao = db.agentSessionDao(),
                    mcpDao = db.mcpServerDao(),
                    skillDao = db.skillDao(),
                    keyPoolManager = pool
                )

                val session = AgentSessionEntity(
                    id = "sess_${spec.type.id.lowercase()}",
                    projectId = project.id,
                    title = "Session ${spec.type.id}",
                    agentId = defaultAgent().id,
                    approvalMode = ApprovalMode.FULL_ACCESS.name,
                    reasoningEffort = "AUTO"
                )
                db.agentSessionDao().upsertSession(session)

                val prefs = AppPreferences(
                    approvalMode = ApprovalMode.FULL_ACCESS,
                    allowAllPermissions = true,
                    autoCheckpointBeforeEdits = false,
                    autoVerifyEdits = false,
                    promptCachingEnabled = true
                )

                val t1 = engine.runUserPrompt(project, session, defaultAgent(), "Turn 1: Explain index.js briefly.", prefs, activeOpenFilePath = "index.js")
                assertTrue("${spec.type} turn 1 failed: ${t1.finalAssistantText}", t1.succeeded)
                assertEquals(0, t1.cachedTokens)

                File(workspaceDir, "extra_turn2.js").writeText("export const x = 1;\n")
                val t2 = engine.runUserPrompt(project, session, defaultAgent(), "Turn 2: Explain extra_turn2.js briefly.", prefs, activeOpenFilePath = "extra_turn2.js")
                assertTrue("${spec.type} turn 2 failed: ${t2.finalAssistantText}", t2.succeeded)
                assertTrue("${spec.type} turn 2 must report cache hit > 0, got ${t2.cachedTokens}", t2.cachedTokens > 0)

                val saved = db.agentSessionDao().getSession(session.id)!!
                assertEquals(t2.cachedTokens.toLong(), saved.cachedTokens)

                assertEquals(2, captured.size)
                // NEVER send cache_control to non-Anthropic providers (prevents HTTP 400)
                assertEquals("${spec.type} must send 0 cache_control on turn 1", 0, countOccurrences(captured[0], "cache_control"))
                assertEquals("${spec.type} must send 0 cache_control on turn 2", 0, countOccurrences(captured[1], "cache_control"))

                val j1 = JSONObject(captured[0])
                val j2 = JSONObject(captured[1])
                assertEquals("${spec.type} tools must be byte-identical", j1.getJSONArray("tools").toString(), j2.getJSONArray("tools").toString())

                if (spec.type == ProviderType.GEMINI) {
                    assertEquals(
                        "Gemini systemInstruction must be byte-identical across turns",
                        j1.getJSONObject("systemInstruction").toString(),
                        j2.getJSONObject("systemInstruction").toString()
                    )
                } else {
                    val sys1 = j1.getJSONArray("messages").getJSONObject(0).getString("content")
                    val sys2 = j2.getJSONArray("messages").getJSONObject(0).getString("content")
                    assertEquals("${spec.type} system prefix must be byte-identical across turns", sys1, sys2)
                    assertFalse("${spec.type} prefix must not contain Local Time", sys1.contains("Local Time:"))
                }
            } finally {
                db.close()
                workspaceDir.deleteRecursively()
                scratchDir.deleteRecursively()
            }
        }
    }

    @Test
    fun costEstimator_hasNoHardCodedPrices_andComputesFromUserPriceTable() {
        // Empty table -> always null (zero hard-coded prices)
        assertNull(CostEstimator.estimateCostUsd("claude-sonnet-4-20250514", 10_000, 5_000, 1_000, emptyMap()))
        assertNull(CostEstimator.estimateCostUsd("gpt-4.1", 10_000, 5_000, 1_000, emptyMap()))
        assertNull(CostEstimator.estimateCostUsd("gemini-2.5-pro", 10_000, 5_000, 1_000, emptyMap()))
        assertNull(CostEstimator.estimateCostUsd("deepseek-chat", 10_000, 5_000, 1_000, emptyMap()))

        val userTable = mapOf(
            "claude-sonnet-4-20250514" to ModelPriceEntry(
                inputPerMillionUsd = 3.00,
                cachedInputPerMillionUsd = 0.30,
                outputPerMillionUsd = 15.00
            )
        )
        // 1,000,000 prompt tokens (800k cached + 200k uncached) + 100k output tokens:
        // uncached: 0.2 * 3.00 = $0.60
        // cached:   0.8 * 0.30 = $0.24
        // output:   0.1 * 15.00 = $1.50
        // total = $2.34
        val cost = CostEstimator.estimateCostUsd(
            modelId = "anthropic/claude-sonnet-4-20250514",
            promptTokens = 1_000_000L,
            cachedTokens = 800_000L,
            outputTokens = 100_000L,
            priceTable = userTable
        )
        assertNotNull(cost)
        assertEquals(2.34, cost!!, 0.0001)
        assertEquals(80, CostEstimator.cacheHitPercent(1_000_000L, 800_000L))
        assertEquals("$2.34", CostEstimator.formatUsd(cost))
    }

    @Test
    fun taskTokenBudget_warnsAt80Percent_andStopsAt100Percent() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, CodePilotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val workspaceDir = Files.createTempDirectory("budget_ws_").toFile()
        val scratchDir = Files.createTempDirectory("budget_scratch_").toFile()

        try {
            File(workspaceDir, "readme.txt").writeText("hello budget test\n")
            val project = newLocalProject(workspaceDir)
            db.projectDao().upsert(project)

            val store = SecretStore(InMemoryRawStorage(), SoftwareKeyProvider())
            val vault = KeystoreVault(store).apply { storeSecret("key_budget", "sk-budget-test") }
            val pool = ApiKeyPoolManager(vault)

            db.providerDao().upsert(
                ProviderConfigEntity(
                    id = "prov_budget",
                    name = "OpenAI",
                    providerType = ProviderType.OPENAI.id,
                    baseUrl = "https://api.openai.test",
                    endpointPath = "/v1/chat/completions",
                    modelId = "gpt-4.1",
                    authType = "BEARER",
                    keyAlias = "key_budget",
                    priorityOrder = 0,
                    isEnabled = true,
                    supportsTools = true
                )
            )

            val llmCalls = AtomicInteger(0)
            val mockHttp = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    val step = llmCalls.incrementAndGet()
                    // Step 1 uses 850 tokens (85% -> triggers 80% warning)
                    // Step 2 uses 200 tokens (cumulative 1050 >= 1000 -> stops before Step 3!)
                    val promptTok = if (step == 1) 700 else 150
                    val outputTok = if (step == 1) 150 else 50
                    val body = JSONObject().apply {
                        put("choices", JSONArray().put(JSONObject().apply {
                            put("message", JSONObject().apply {
                                put("role", "assistant")
                                put("content", "")
                                put("tool_calls", JSONArray().put(JSONObject().apply {
                                    put("id", "call_step_$step")
                                    put("type", "function")
                                    put("function", JSONObject().apply {
                                        put("name", "read_file")
                                        put("arguments", """{"path":"readme.txt"}""")
                                    })
                                }))
                            })
                            put("finish_reason", "tool_calls")
                        }))
                        put("usage", JSONObject().apply {
                            put("prompt_tokens", promptTok)
                            put("completion_tokens", outputTok)
                        })
                    }.toString()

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

            val fs = WorkspaceFileSystem(context)
            val git = GitEngine(vault, scratchDir)
            val terminal = TerminalEngine(context, git)
            val engine = CodingAgentEngine(
                fileSystem = fs,
                checkpointManager = CheckpointManager(context, fs, db.checkpointDao()),
                terminalEngine = terminal,
                gitEngine = git,
                mcpClient = McpClient(vault, McpOAuthManager(vault)),
                skillManager = SkillManager(vault, File(scratchDir, "skills")),
                permissionGate = PermissionGate(),
                providerClient = ProviderClient(vault, pool, mockHttp),
                providerDao = db.providerDao(),
                sessionDao = db.agentSessionDao(),
                mcpDao = db.mcpServerDao(),
                skillDao = db.skillDao(),
                keyPoolManager = pool
            )

            val session = AgentSessionEntity(
                id = "sess_budget",
                projectId = project.id,
                title = "Budget Test",
                agentId = defaultAgent().id,
                approvalMode = ApprovalMode.FULL_ACCESS.name,
                reasoningEffort = "AUTO"
            )
            db.agentSessionDao().upsertSession(session)

            val prefs = AppPreferences(
                approvalMode = ApprovalMode.FULL_ACCESS,
                allowAllPermissions = true,
                autoCheckpointBeforeEdits = false,
                autoVerifyEdits = false,
                taskTokenBudget = 1_000
            )

            val outcome = engine.runUserPrompt(project, session, defaultAgent(), "Read readme repeatedly", prefs)

            assertEquals("Loop must stop at 100% budget after 2 calls without making a 3rd call", 2, llmCalls.get())
            assertTrue("80% warning must have been issued", outcome.budgetWarningIssued)
            assertTrue("100% budget stop flag must be set", outcome.budgetExceeded)

            val messages = db.agentSessionDao().getMessages(session.id)
            assertTrue(
                "Expected 80% warning SYSTEM message",
                messages.any { it.role == "SYSTEM" && it.content.contains("Token budget warning") }
            )
            assertTrue(
                "Expected 100% budget stop SYSTEM message",
                messages.any { it.role == "SYSTEM" && it.content.contains("Stopped at 100% of per-task token budget") }
            )
        } finally {
            db.close()
            workspaceDir.deleteRecursively()
            scratchDir.deleteRecursively()
        }
    }

    @Test
    fun roomMigration4To5_addsSessionUsageColumnsPreservingExistingSessions() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = Files.createTempFile("codepilot_v4_mig_", ".db").toFile()
        dbFile.delete()

        val raw = SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            raw.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `agent_sessions` (
                    `id` TEXT NOT NULL,
                    `projectId` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `agentId` TEXT NOT NULL,
                    `approvalMode` TEXT NOT NULL,
                    `reasoningEffort` TEXT NOT NULL,
                    `createdAt` INTEGER NOT NULL,
                    `updatedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            raw.execSQL(
                """
                INSERT INTO `agent_sessions`
                (`id`, `projectId`, `title`, `agentId`, `approvalMode`, `reasoningEffort`, `createdAt`, `updatedAt`)
                VALUES ('sess_existing', 'proj_1', 'Legacy Chat', 'agent_1', 'ASK', 'AUTO', 1000, 2000)
                """.trimIndent()
            )
        } finally {
            raw.close()
        }

        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbFile.absolutePath)
                .callback(object : SupportSQLiteOpenHelper.Callback(4) {
                    override fun onCreate(db: SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        try {
            val writable = helper.writableDatabase
            CodePilotDatabase.MIGRATION_4_5.migrate(writable)

            writable.query(
                "SELECT id, title, promptTokens, cachedTokens, outputTokens, lastModelId FROM agent_sessions WHERE id = 'sess_existing'"
            ).use { cursor ->
                assertTrue("Existing session row must be preserved", cursor.moveToFirst())
                assertEquals("sess_existing", cursor.getString(0))
                assertEquals("Legacy Chat", cursor.getString(1))
                assertEquals(0L, cursor.getLong(2))
                assertEquals(0L, cursor.getLong(3))
                assertEquals(0L, cursor.getLong(4))
                assertEquals("", cursor.getString(5))
            }
        } finally {
            helper.close()
            dbFile.delete()
        }
    }
}
