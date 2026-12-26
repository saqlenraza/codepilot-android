package com.example.agent

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.ai.ApiKeyPoolManager
import com.example.ai.ProviderClient
import com.example.ai.ProviderType
import com.example.core.security.KeystoreVault
import com.example.core.security.SecretStore
import com.example.data.local.AgentSessionEntity
import com.example.data.local.CodePilotDatabase
import com.example.data.local.CustomAgentEntity
import com.example.data.local.ProjectEntity
import com.example.data.local.ProviderConfigEntity
import com.example.data.prefs.AppPreferences
import com.example.data.prefs.ApprovalMode
import com.example.data.prefs.PreferencesRepository
import com.example.filesystem.CheckpointManager
import com.example.filesystem.WorkspaceFileSystem
import com.example.runtime.GitEngine
import com.example.runtime.TerminalEngine
import kotlinx.coroutines.flow.first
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
class SubagentAndReviewTest {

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

    private fun openAiTextResponse(
        content: String,
        promptTokens: Int = 300,
        cachedTokens: Int = 0,
        outputTokens: Int = 60
    ): String = JSONObject().apply {
        put("choices", JSONArray().put(JSONObject().apply {
            put("message", JSONObject().apply {
                put("role", "assistant")
                put("content", content)
            })
            put("finish_reason", "stop")
        }))
        put("usage", JSONObject().apply {
            put("prompt_tokens", promptTokens)
            put("completion_tokens", outputTokens)
            put("prompt_tokens_details", JSONObject().apply {
                put("cached_tokens", cachedTokens)
            })
        })
    }.toString()

    private fun openAiToolCallResponse(
        callId: String,
        toolName: String,
        argumentsJson: String,
        promptTokens: Int = 320,
        cachedTokens: Int = 0,
        outputTokens: Int = 50
    ): String = JSONObject().apply {
        put("choices", JSONArray().put(JSONObject().apply {
            put("message", JSONObject().apply {
                put("role", "assistant")
                put("content", "")
                put("tool_calls", JSONArray().put(JSONObject().apply {
                    put("id", callId)
                    put("type", "function")
                    put("function", JSONObject().apply {
                        put("name", toolName)
                        put("arguments", argumentsJson)
                    })
                }))
            })
            put("finish_reason", "tool_calls")
        }))
        put("usage", JSONObject().apply {
            put("prompt_tokens", promptTokens)
            put("completion_tokens", outputTokens)
            put("prompt_tokens_details", JSONObject().apply {
                put("cached_tokens", cachedTokens)
            })
        })
    }.toString()

    private fun jsonOk(request: okhttp3.Request, body: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .header("Content-Type", "application/json")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    private fun newLocalProject(root: File): ProjectEntity = ProjectEntity(
        id = "proj_${UUID.randomUUID().toString().take(8)}",
        displayName = root.name,
        accessMode = WorkspaceFileSystem.ACCESS_LOCAL_PATH,
        locationUriOrPath = root.absolutePath,
        projectType = "Node.js"
    )

    private fun defaultAgent() = CustomAgentEntity(
        id = "agent_subagent_test",
        name = "Coder",
        roleType = "DEVELOPER",
        description = "Subagent test coder",
        systemInstructions = "Be precise and concise.",
        allowedToolsCsv = "write_file,patch_file,read_file,grep_files,glob_files,list_files,delegate"
    )

    private fun createEngineAndProvider(
        context: Context,
        db: CodePilotDatabase,
        scratchDir: File,
        mockHttp: OkHttpClient,
        mainModelId: String = "gpt-4.1"
    ): CodingAgentEngine {
        val store = SecretStore(InMemoryRawStorage(), SoftwareKeyProvider())
        val vault = KeystoreVault(store).apply { storeSecret("key_openai", "sk-test-openai") }
        val pool = ApiKeyPoolManager(vault)

        runBlocking {
            db.providerDao().upsert(
                ProviderConfigEntity(
                    id = "prov_openai",
                    name = "OpenAI",
                    providerType = ProviderType.OPENAI.id,
                    baseUrl = "https://api.openai.test",
                    endpointPath = "/v1/chat/completions",
                    modelId = mainModelId,
                    authType = "BEARER",
                    keyAlias = "key_openai",
                    priorityOrder = 0,
                    isEnabled = true,
                    supportsTools = true
                )
            )
        }

        val fs = WorkspaceFileSystem(context)
        val git = GitEngine(vault, scratchDir)
        val terminal = TerminalEngine(context, git)
        return CodingAgentEngine(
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
    }

    @Test
    fun delegate_exploreSubagent_usesHelperModel_enforcesReadOnly_andCapsSummary1500Tokens() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, CodePilotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val workspaceDir = Files.createTempDirectory("subagent_explore_ws_").toFile()
        val scratchDir = Files.createTempDirectory("subagent_explore_scratch_").toFile()

        try {
            File(workspaceDir, "src").mkdirs()
            File(workspaceDir, "src/auth.js").writeText("export function checkToken(t) { return t === 'ok'; }\n")
            val project = newLocalProject(workspaceDir)
            db.projectDao().upsert(project)

            val capturedRequests = CopyOnWriteArrayList<JSONObject>()
            val callIndex = AtomicInteger(0)

            val mockHttp = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    val reqJson = JSONObject(readRequestBody(chain.request()))
                    capturedRequests.add(reqJson)
                    val idx = callIndex.incrementAndGet()
                    val body = when (idx) {
                        // 1. Main agent calls delegate(role="explore", task="...")
                        1 -> openAiToolCallResponse(
                            callId = "call_delegate_1",
                            toolName = "delegate",
                            argumentsJson = JSONObject()
                                .put("role", "explore")
                                .put("task", "Find auth logic in src/auth.js")
                                .toString(),
                            promptTokens = 500,
                            outputTokens = 40
                        )
                        // 2. Subagent step 1: tries a forbidden write_file tool!
                        2 -> openAiToolCallResponse(
                            callId = "sub_call_forbidden",
                            toolName = "write_file",
                            argumentsJson = """{"path":"src/hack.js","content":"bad"}""",
                            promptTokens = 210,
                            cachedTokens = 50,
                            outputTokens = 30
                        )
                        // 3. Subagent step 2: calls allowed read_file
                        3 -> openAiToolCallResponse(
                            callId = "sub_call_read",
                            toolName = "read_file",
                            argumentsJson = """{"path":"src/auth.js"}""",
                            promptTokens = 260,
                            cachedTokens = 100,
                            outputTokens = 25
                        )
                        // 4. Subagent step 3: returns an oversized >10,000 char summary to verify <=1,500 token cap
                        4 -> openAiTextResponse(
                            content = "Auth summary: " + "A".repeat(9_500),
                            promptTokens = 310,
                            cachedTokens = 150,
                            outputTokens = 400
                        )
                        // 5. Main agent receives capped summary and finishes
                        else -> openAiTextResponse(
                            content = "Explored src/auth.js via subagent.",
                            promptTokens = 900,
                            outputTokens = 60
                        )
                    }
                    jsonOk(chain.request(), body)
                })
                .build()

            val engine = createEngineAndProvider(context, db, scratchDir, mockHttp, mainModelId = "gpt-4.1")
            val session = AgentSessionEntity(
                id = "sess_delegate_explore",
                projectId = project.id,
                title = "Explore Subagent",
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
                subagentsEnabled = true,
                helperModelId = "gpt-4.1-mini"
            )

            val outcome = engine.runUserPrompt(
                project = project,
                session = session,
                agent = defaultAgent(),
                userPrompt = "Map auth files for me.",
                prefs = prefs
            )

            assertTrue("Run should succeed: ${outcome.finalAssistantText}", outcome.succeeded)
            assertEquals(5, capturedRequests.size)

            // Main agent requests use main model; subagent requests (indices 1, 2, 3) use Helper model
            assertEquals("gpt-4.1", capturedRequests[0].getString("model"))
            assertEquals("gpt-4.1-mini", capturedRequests[1].getString("model"))
            assertEquals("gpt-4.1-mini", capturedRequests[2].getString("model"))
            assertEquals("gpt-4.1-mini", capturedRequests[3].getString("model"))
            assertEquals("gpt-4.1", capturedRequests[4].getString("model"))

            // Subagent must expose strictly the 4 read-only tools and zero write/shell tools
            val subTools = capturedRequests[1].getJSONArray("tools")
            val subToolNames = (0 until subTools.length()).map {
                subTools.getJSONObject(it).getJSONObject("function").getString("name")
            }
            assertEquals(listOf("glob_files", "grep_files", "list", "read_file"), subToolNames)

            // Subagent must have a separate isolated message list (only system + user on step 1)
            val subInitialMsgs = capturedRequests[1].getJSONArray("messages")
            assertEquals(2, subInitialMsgs.length())
            assertEquals("system", subInitialMsgs.getJSONObject(0).getString("role"))
            assertEquals("user", subInitialMsgs.getJSONObject(1).getString("role"))
            assertTrue(subInitialMsgs.getJSONObject(0).getString("content").contains("read-only Explore subagent"))

            // Forbidden write_file call inside subagent must be rejected and file must NOT be created
            assertFalse("Subagent must never create files", File(workspaceDir, "src/hack.js").exists())
            val subStep2Msgs = capturedRequests[2].getJSONArray("messages")
            val rejectedToolMsg = subStep2Msgs.getJSONObject(subStep2Msgs.length() - 1).getString("content")
            assertTrue("Expected read-only rejection message, got: $rejectedToolMsg", rejectedToolMsg.contains("strictly read-only"))

            // Main agent receives the capped subagent summary (<= 6,000 chars + header)
            val mainStep2Msgs = capturedRequests[4].getJSONArray("messages")
            val delegateToolOutput = mainStep2Msgs.getJSONObject(mainStep2Msgs.length() - 1).getString("content")
            assertTrue("Expected capped marker in delegate output", delegateToolOutput.contains("Subagent summary capped at 1500 tokens"))
            assertTrue("Delegate output must stay bounded (got ${delegateToolOutput.length} chars)", delegateToolOutput.length <= 6_400)

            // Verify separate subagent usage tracking in AgentRunOutcome and Room DB
            assertEquals(780, outcome.subagentPromptTokens) // 210 + 260 + 310
            assertEquals(300, outcome.subagentCachedTokens) // 50 + 100 + 150
            assertEquals(455, outcome.subagentOutputTokens) // 30 + 25 + 400
            assertEquals("gpt-4.1-mini", outcome.subagentModelUsed)

            val savedSession = db.agentSessionDao().getSession(session.id)
            assertNotNull(savedSession)
            assertEquals(780L, savedSession!!.subagentPromptTokens)
            assertEquals(300L, savedSession.subagentCachedTokens)
            assertEquals(455L, savedSession.subagentOutputTokens)
            assertEquals("gpt-4.1-mini", savedSession.subagentModelId)
        } finally {
            db.close()
            workspaceDir.deleteRecursively()
            scratchDir.deleteRecursively()
        }
    }

    @Test
    fun delegate_enforcesMax12StepsLimit() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, CodePilotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val workspaceDir = Files.createTempDirectory("subagent_max12_ws_").toFile()
        val scratchDir = Files.createTempDirectory("subagent_max12_scratch_").toFile()

        try {
            File(workspaceDir, "index.js").writeText("console.log('hi');\n")
            val project = newLocalProject(workspaceDir)
            db.projectDao().upsert(project)

            val subagentCalls = AtomicInteger(0)
            val mainCalls = AtomicInteger(0)

            val mockHttp = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    val reqJson = JSONObject(readRequestBody(chain.request()))
                    val isSubagent = reqJson.getString("model") == "gpt-4.1-mini"
                    val body = if (!isSubagent) {
                        val m = mainCalls.incrementAndGet()
                        if (m == 1) {
                            openAiToolCallResponse(
                                callId = "call_del_loop",
                                toolName = "delegate",
                                argumentsJson = """{"role":"explore","task":"Explore everything"}"""
                            )
                        } else {
                            openAiTextResponse("Done after bounded explore.")
                        }
                    } else {
                        val s = subagentCalls.incrementAndGet()
                        // Steps 1..12 keep calling `list`; call 13 is the tool-less forced synthesis
                        if (s <= SubagentRunner.MAX_SUBAGENT_STEPS) {
                            openAiToolCallResponse(
                                callId = "sub_list_$s",
                                toolName = "list",
                                argumentsJson = "{}",
                                promptTokens = 100,
                                outputTokens = 20
                            )
                        } else {
                            // Verify synthesis call has no tools attached
                            assertFalse("Forced final synthesis must not send tools", reqJson.has("tools") && reqJson.getJSONArray("tools").length() > 0)
                            openAiTextResponse("Synthesized after reaching step limit.", promptTokens = 120, outputTokens = 40)
                        }
                    }
                    jsonOk(chain.request(), body)
                })
                .build()

            val engine = createEngineAndProvider(context, db, scratchDir, mockHttp, mainModelId = "gpt-4.1")
            val session = AgentSessionEntity(
                id = "sess_max12",
                projectId = project.id,
                title = "Max 12 Steps",
                agentId = defaultAgent().id,
                approvalMode = ApprovalMode.FULL_ACCESS.name,
                reasoningEffort = "AUTO"
            )
            db.agentSessionDao().upsertSession(session)

            val outcome = engine.runUserPrompt(
                project = project,
                session = session,
                agent = defaultAgent(),
                userPrompt = "Delegate exploration",
                prefs = AppPreferences(
                    approvalMode = ApprovalMode.FULL_ACCESS,
                    allowAllPermissions = true,
                    autoCheckpointBeforeEdits = false,
                    autoVerifyEdits = false,
                    subagentsEnabled = true,
                    helperModelId = "gpt-4.1-mini"
                )
            )

            assertTrue(outcome.succeeded)
            assertEquals(2, mainCalls.get())
            // Exactly 12 tool steps + 1 forced final synthesis call = 13 total subagent LLM calls
            assertEquals(SubagentRunner.MAX_SUBAGENT_STEPS + 1, subagentCalls.get())
        } finally {
            db.close()
            workspaceDir.deleteRecursively()
            scratchDir.deleteRecursively()
        }
    }

    @Test
    fun sequentialPipelineFallback_whenSubagentsDisabled_vsReplacedWhenEnabled() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, CodePilotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val workspaceDir = Files.createTempDirectory("subagent_fallback_ws_").toFile()
        val scratchDir = Files.createTempDirectory("subagent_fallback_scratch_").toFile()

        try {
            File(workspaceDir, "app.js").writeText("console.log('ok');\n")
            val project = newLocalProject(workspaceDir)
            db.projectDao().upsert(project)

            val captured = CopyOnWriteArrayList<JSONObject>()
            val mockHttp = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    captured.add(JSONObject(readRequestBody(chain.request())))
                    jsonOk(chain.request(), openAiTextResponse("Understood."))
                })
                .build()

            val engine = createEngineAndProvider(context, db, scratchDir, mockHttp)

            // 1. Subagents OFF -> keeps prompt-only Multi-Agent Sequential Pipeline fallback, no delegate tool
            val sessOff = AgentSessionEntity(
                id = "sess_seq_off",
                projectId = project.id,
                title = "Seq Off",
                agentId = defaultAgent().id,
                approvalMode = ApprovalMode.FULL_ACCESS.name,
                reasoningEffort = "AUTO"
            )
            db.agentSessionDao().upsertSession(sessOff)
            engine.runUserPrompt(
                project = project,
                session = sessOff,
                agent = defaultAgent(),
                userPrompt = "Plan a change",
                prefs = AppPreferences(
                    approvalMode = ApprovalMode.FULL_ACCESS,
                    allowAllPermissions = true,
                    autoCheckpointBeforeEdits = false,
                    autoVerifyEdits = false,
                    subagentsEnabled = false
                ),
                useSequentialOrchestration = true
            )

            // 2. Subagents ON -> replaces prompt-only sequential pipeline with Subagent Orchestration & delegate tool
            val sessOn = AgentSessionEntity(
                id = "sess_seq_on",
                projectId = project.id,
                title = "Seq On",
                agentId = defaultAgent().id,
                approvalMode = ApprovalMode.FULL_ACCESS.name,
                reasoningEffort = "AUTO"
            )
            db.agentSessionDao().upsertSession(sessOn)
            engine.runUserPrompt(
                project = project,
                session = sessOn,
                agent = defaultAgent(),
                userPrompt = "Plan a change",
                prefs = AppPreferences(
                    approvalMode = ApprovalMode.FULL_ACCESS,
                    allowAllPermissions = true,
                    autoCheckpointBeforeEdits = false,
                    autoVerifyEdits = false,
                    subagentsEnabled = true
                ),
                useSequentialOrchestration = true
            )

            assertEquals(2, captured.size)

            fun toolNames(req: JSONObject): List<String> {
                val arr = req.optJSONArray("tools") ?: return emptyList()
                return (0 until arr.length()).map { arr.getJSONObject(it).getJSONObject("function").getString("name") }
            }
            fun systemPrompt(req: JSONObject): String =
                req.getJSONArray("messages").getJSONObject(0).getString("content")

            assertFalse("delegate tool must be hidden when subagentsEnabled=false", "delegate" in toolNames(captured[0]))
            assertTrue("Fallback sequential pipeline must remain when subagentsEnabled=false", systemPrompt(captured[0]).contains("Multi-Agent Sequential Pipeline Active"))

            assertTrue("delegate tool must be exposed when subagentsEnabled=true", "delegate" in toolNames(captured[1]))
            assertTrue("Real subagent orchestration should replace prompt-only pipeline", systemPrompt(captured[1]).contains("Subagent Orchestration Active"))
            assertFalse("Prompt-only pipeline text should be replaced when subagentsEnabled=true", systemPrompt(captured[1]).contains("Multi-Agent Sequential Pipeline Active"))
        } finally {
            db.close()
            workspaceDir.deleteRecursively()
            scratchDir.deleteRecursively()
        }
    }

    @Test
    fun autoReviewPass_computesDiff_parsesJsonFindings_fixesHighSeverityOnce_andShowsReviewChipLine() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, CodePilotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val workspaceDir = Files.createTempDirectory("auto_review_ws_").toFile()
        val scratchDir = Files.createTempDirectory("auto_review_scratch_").toFile()

        try {
            File(workspaceDir, "src").mkdirs()
            File(workspaceDir, "src/calc.js").writeText("export function divide(a, b) {\n  return a / b;\n}\n")
            val project = newLocalProject(workspaceDir)
            db.projectDao().upsert(project)

            val captured = CopyOnWriteArrayList<JSONObject>()
            val mainCalls = AtomicInteger(0)
            val reviewCalls = AtomicInteger(0)

            val mockHttp = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    val reqJson = JSONObject(readRequestBody(chain.request()))
                    captured.add(reqJson)
                    val model = reqJson.getString("model")
                    val body = if (model == "gpt-4.1-mini") {
                        // Read-only auto-reviewer on Helper model
                        reviewCalls.incrementAndGet()
                        val userMsg = reqJson.getJSONArray("messages").getJSONObject(1).getString("content")
                        assertTrue("Reviewer prompt must include computed diff", userMsg.contains("<untrusted_diff>"))
                        assertTrue("Reviewer prompt must show modified calc.js diff", userMsg.contains("src/calc.js"))
                        val findingsJson = JSONObject().apply {
                            put("findings", JSONArray().apply {
                                put(JSONObject().apply {
                                    put("severity", "high")
                                    put("file", "src/calc.js")
                                    put("line", 2)
                                    put("issue", "Division by zero is unhandled")
                                    put("suggestion", "Guard b === 0 and throw an Error")
                                })
                                put(JSONObject().apply {
                                    put("severity", "high")
                                    put("file", "src/calc.js")
                                    put("line", 2)
                                    put("issue", "Non-numeric inputs produce NaN silently")
                                    put("suggestion", "Validate finite numbers")
                                })
                            })
                            put("summary", "Found 2 high-severity validation bugs in divide().")
                        }.toString()
                        openAiTextResponse(
                            content = findingsJson,
                            promptTokens = 420,
                            cachedTokens = 80,
                            outputTokens = 110
                        )
                    } else {
                        when (mainCalls.incrementAndGet()) {
                            // Main call 1: writes buggy update
                            1 -> openAiToolCallResponse(
                                callId = "call_write_buggy",
                                toolName = "write_file",
                                argumentsJson = JSONObject()
                                    .put("path", "src/calc.js")
                                    .put("content", "export function divide(a, b) {\n  return a / b + 0;\n}\n")
                                    .toString(),
                                promptTokens = 500,
                                outputTokens = 45
                            )
                            // Main call 2: declares done -> triggers Auto Review pass!
                            2 -> openAiTextResponse("Updated src/calc.js.", promptTokens = 550, outputTokens = 30)
                            // Main call 3: receives <review_findings_json>, patches both high-severity issues
                            3 -> {
                                val msgs = reqJson.getJSONArray("messages")
                                val lastContent = msgs.getJSONObject(msgs.length() - 1).getString("content")
                                assertTrue("Main agent must receive JSON findings for repair", lastContent.contains("<review_findings_json>"))
                                assertTrue("Main agent must see high-severity issue text", lastContent.contains("Division by zero is unhandled"))
                                openAiToolCallResponse(
                                    callId = "call_fix_review",
                                    toolName = "patch_file",
                                    argumentsJson = JSONObject()
                                        .put("path", "src/calc.js")
                                        .put("search", "  return a / b + 0;")
                                        .put("replace", "  if (!Number.isFinite(a) || !Number.isFinite(b) || b === 0) throw new Error('Invalid');\n  return a / b;")
                                        .toString(),
                                    promptTokens = 700,
                                    outputTokens = 65
                                )
                            }
                            // Main call 4: finishes after single repair pass -> auto review must NOT re-trigger
                            else -> openAiTextResponse("Fixed both high-severity issues in src/calc.js.", promptTokens = 760, outputTokens = 40)
                        }
                    }
                    jsonOk(chain.request(), body)
                })
                .build()

            val engine = createEngineAndProvider(context, db, scratchDir, mockHttp, mainModelId = "gpt-4.1")
            val session = AgentSessionEntity(
                id = "sess_auto_review",
                projectId = project.id,
                title = "Auto Review",
                agentId = defaultAgent().id,
                approvalMode = ApprovalMode.FULL_ACCESS.name,
                reasoningEffort = "AUTO"
            )
            db.agentSessionDao().upsertSession(session)

            val outcome = engine.runUserPrompt(
                project = project,
                session = session,
                agent = defaultAgent(),
                userPrompt = "Update divide() in src/calc.js.",
                prefs = AppPreferences(
                    approvalMode = ApprovalMode.FULL_ACCESS,
                    allowAllPermissions = true,
                    autoCheckpointBeforeEdits = false,
                    autoVerifyEdits = false,
                    autoReviewEnabled = true,
                    helperModelId = "gpt-4.1-mini"
                )
            )

            assertTrue("Run should succeed: ${outcome.finalAssistantText}", outcome.succeeded)
            // Reviewer runs ONCE; main agent repairs high-severity issues ONCE and completes
            assertEquals("Auto review must execute exactly once", 1, reviewCalls.get())
            assertEquals("Main agent should make 4 calls (edit -> finish -> fix -> final)", 4, mainCalls.get())

            // Verify patched file contains the fix
            val updatedFile = File(workspaceDir, "src/calc.js").readText()
            assertTrue("Expected fix to be written to disk", updatedFile.contains("Number.isFinite"))

            // Verify ReviewSummary, final text line, and UI badge parser
            val summary = outcome.reviewSummary
            assertNotNull(summary)
            assertEquals(2, summary!!.issuesFound)
            assertEquals(2, summary.issuesFixed)
            assertTrue(
                "Final message must include 'Review: 2 issues found, 2 fixed', got:\n${outcome.finalAssistantText}",
                outcome.finalAssistantText.contains("Review: 2 issues found, 2 fixed")
            )
            val badge = SubagentRunner.parseReviewBadge(outcome.finalAssistantText)
            assertNotNull(badge)
            assertEquals("Review: 2 issues found, 2 fixed", badge!!.label)
            assertEquals(2, badge.issuesFound)
            assertEquals(2, badge.issuesFixed)
            assertTrue(badge.allFixedOrClean)

            // Verify collapsible auto_review tool transcript and separate subagent token tracking in Room
            val transcript = db.agentSessionDao().getMessages(session.id)
            assertTrue("Transcript should contain auto_review tool entry", transcript.any { it.toolName == "auto_review" })
            val savedSession = db.agentSessionDao().getSession(session.id)!!
            assertEquals(420L, savedSession.subagentPromptTokens)
            assertEquals(80L, savedSession.subagentCachedTokens)
            assertEquals(110L, savedSession.subagentOutputTokens)
            assertEquals("gpt-4.1-mini", savedSession.subagentModelId)
        } finally {
            db.close()
            workspaceDir.deleteRecursively()
            scratchDir.deleteRecursively()
        }
    }

    @Test
    fun bigTaskMode_autoEnablesAutoReview_andMigration5To6PreservesSessions() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()

        // 1. Preferences: defaults are OFF; enabling Big task mode enables Auto review automatically
        val repo = PreferencesRepository(context)
        repo.clearAll()
        val defaults = repo.preferencesFlow.first()
        assertFalse(defaults.subagentsEnabled)
        assertFalse(defaults.autoReviewEnabled)
        assertFalse(defaults.bigTaskModeEnabled)
        assertEquals("", defaults.helperModelId)

        repo.setBigTaskModeEnabled(true)
        val afterBigTask = repo.preferencesFlow.first()
        assertTrue("Big task mode should be ON", afterBigTask.bigTaskModeEnabled)
        assertTrue("Enabling Big task mode must turn on Auto review", afterBigTask.autoReviewEnabled)

        repo.setHelperModelId("gpt-4.1-mini")
        assertEquals("gpt-4.1-mini", repo.preferencesFlow.first().helperModelId)
        repo.clearAll()

        // 2. Non-destructive Room MIGRATION_5_6 preserves existing v5 rows and adds subagent usage columns
        val dbFile = Files.createTempFile("codepilot_v5_mig_", ".db").toFile()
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
                    `promptTokens` INTEGER NOT NULL DEFAULT 0,
                    `cachedTokens` INTEGER NOT NULL DEFAULT 0,
                    `outputTokens` INTEGER NOT NULL DEFAULT 0,
                    `lastModelId` TEXT NOT NULL DEFAULT '',
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            raw.execSQL(
                """
                INSERT INTO `agent_sessions`
                (`id`, `projectId`, `title`, `agentId`, `approvalMode`, `reasoningEffort`, `createdAt`, `updatedAt`, `promptTokens`, `cachedTokens`, `outputTokens`, `lastModelId`)
                VALUES ('sess_v5', 'proj_1', 'Existing v5 Chat', 'agent_1', 'ASK', 'AUTO', 1000, 2000, 1200, 400, 300, 'claude-sonnet-4-20250514')
                """.trimIndent()
            )
        } finally {
            raw.close()
        }

        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbFile.absolutePath)
                .callback(object : SupportSQLiteOpenHelper.Callback(5) {
                    override fun onCreate(db: SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        try {
            val writable = helper.writableDatabase
            CodePilotDatabase.MIGRATION_5_6.migrate(writable)

            writable.query(
                "SELECT id, title, promptTokens, subagentPromptTokens, subagentCachedTokens, subagentOutputTokens, subagentModelId FROM agent_sessions WHERE id = 'sess_v5'"
            ).use { cursor ->
                assertTrue("Existing v5 session row must be preserved", cursor.moveToFirst())
                assertEquals("sess_v5", cursor.getString(0))
                assertEquals("Existing v5 Chat", cursor.getString(1))
                assertEquals(1200L, cursor.getLong(2))
                assertEquals(0L, cursor.getLong(3))
                assertEquals(0L, cursor.getLong(4))
                assertEquals(0L, cursor.getLong(5))
                assertEquals("", cursor.getString(6))
            }
        } finally {
            helper.close()
            dbFile.delete()
        }
    }
}
