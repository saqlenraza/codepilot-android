package com.example.agent

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.ai.ApiKeyPoolManager
import com.example.ai.LlmMessage
import com.example.ai.LlmToolCall
import com.example.ai.LlmToolDefinition
import com.example.ai.ProviderClient
import com.example.ai.ProviderType
import com.example.core.security.KeystoreVault
import com.example.core.security.SecretStore
import com.example.data.local.AgentMessageEntity
import com.example.data.local.AgentSessionEntity
import com.example.data.local.CodePilotDatabase
import com.example.data.local.CustomAgentEntity
import com.example.data.local.ProjectEntity
import com.example.data.local.ProviderConfigEntity
import com.example.data.local.SessionCompactionEntity
import com.example.data.prefs.AppPreferences
import com.example.data.prefs.ApprovalMode
import com.example.data.prefs.GranularPermissions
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
class ContextManagementTest {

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

    private fun newLocalProject(root: File, type: String = "Web"): ProjectEntity = ProjectEntity(
        id = "proj_${UUID.randomUUID().toString().take(8)}",
        displayName = root.name,
        accessMode = WorkspaceFileSystem.ACCESS_LOCAL_PATH,
        locationUriOrPath = root.absolutePath,
        projectType = type
    )

    private fun readRequestBody(request: okhttp3.Request): String {
        val body = request.body ?: return ""
        val buffer = Buffer()
        body.writeTo(buffer)
        return buffer.readUtf8()
    }

    @Test
    fun sixtyTurnSession_staysUnderBudgetRemembersEarlyDecisionAndPersistsCompactionAcrossReload() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, CodePilotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val workspaceDir = Files.createTempDirectory("ctx_60turn_ws_").toFile()
        val scratchDir = Files.createTempDirectory("ctx_60turn_scratch_").toFile()

        try {
            val originalAgentsMd = "# Team Rules\nNEVER_TOUCH_AGENTS_MD_MARKER\nAlways keep handlers pure.\n"
            File(workspaceDir, "AGENTS.md").writeText(originalAgentsMd)
            File(workspaceDir, "notes.txt").writeText("Starter project file\n")

            val project = newLocalProject(workspaceDir, "Web")
            db.projectDao().upsert(project)

            val store = SecretStore(InMemoryRawStorage(), SoftwareKeyProvider())
            val vault = KeystoreVault(store).apply { storeSecret("key_ctx", "sk-ctx-test") }
            val pool = ApiKeyPoolManager(vault)

            val budgetTokens = 5_000
            db.providerDao().upsert(
                ProviderConfigEntity(
                    id = "prov_ctx",
                    name = "Mock Context Model",
                    providerType = ProviderType.OPENAI_COMPATIBLE.id,
                    baseUrl = "https://api.example.test",
                    endpointPath = "/v1/chat/completions",
                    modelId = "gpt-test-ctx",
                    authType = "BEARER",
                    keyAlias = "key_ctx",
                    priorityOrder = 0,
                    isEnabled = true,
                    supportsTools = true,
                    contextLength = 128_000
                )
            )

            val observedNormalPromptTokens = CopyOnWriteArrayList<Int>()
            val observedNormalRequests = CopyOnWriteArrayList<String>()
            val compactionCallCount = AtomicInteger(0)

            val mockHttp = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    val rawReq = readRequestBody(chain.request())
                    val reqJson = JSONObject(rawReq)
                    val msgs = reqJson.optJSONArray("messages") ?: JSONArray()
                    val firstSys = msgs.optJSONObject(0)?.optString("content").orEmpty()
                    val hasTools = reqJson.has("tools") && (reqJson.optJSONArray("tools")?.length() ?: 0) > 0
                    val isCompactionCall = !hasTools && firstSys.contains("technical context compactor", ignoreCase = true)

                    val approxPromptTokens = (rawReq.length + 3) / 4
                    val bodyJson = if (isCompactionCall) {
                        compactionCallCount.incrementAndGet()
                        val userPayload = msgs.optJSONObject(1)?.optString("content").orEmpty()
                        val mentionsEarlyDecision = userPayload.contains("DECISION_ALPHA_42") || userPayload.contains("9443")
                        assertTrue(
                            "Compaction input must preserve early decision either directly or via <previous_summary>",
                            mentionsEarlyDecision
                        )
                        openAiTextResponse(
                            text = """
                                ## Goal
                                Build and iteratively refine the local service over 60 turns.
                                ## Decisions
                                - DECISION_ALPHA_42: Use SQLite WAL mode and bind HTTP listener on port 9443.
                                ## Files Touched
                                - notes.txt
                                ## Open TODOs
                                - Continue incremental feature checks.
                                ## Errors Seen
                                - None.
                                ## Commands That Work
                                - run_checks
                            """.trimIndent(),
                            promptTokens = approxPromptTokens,
                            completionTokens = 75
                        )
                    } else {
                        observedNormalPromptTokens.add(approxPromptTokens)
                        observedNormalRequests.add(rawReq)
                        val turnMatch = Regex("Turn #(\\d+)").find(rawReq)
                        val turnNo = turnMatch?.groupValues?.getOrNull(1) ?: "unknown"
                        val remembered = rawReq.contains("DECISION_ALPHA_42") && rawReq.contains("9443")
                        val filler = "Detailed engineering checkpoint for turn $turnNo verifying WAL mode and port 9443 handling. ".repeat(5)
                        openAiTextResponse(
                            text = "Completed turn $turnNo (remembersEarlyDecision=$remembered). $filler",
                            promptTokens = approxPromptTokens,
                            completionTokens = 90
                        )
                    }

                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Type", "application/json")
                        .body(bodyJson.toResponseBody("application/json".toMediaType()))
                        .build()
                })
                .build()

            val fs = WorkspaceFileSystem(context)
            val git = GitEngine(vault, scratchDir)
            val terminal = TerminalEngine(context, git)
            fun buildEngine() = CodingAgentEngine(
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
                id = "sess_60_turn",
                projectId = project.id,
                title = "60 Turn Session",
                agentId = "agent_ctx",
                approvalMode = ApprovalMode.FULL_ACCESS.name,
                reasoningEffort = "AUTO"
            )
            db.agentSessionDao().upsertSession(session)

            val agent = CustomAgentEntity(
                id = "agent_ctx",
                name = "Coder",
                roleType = "DEVELOPER",
                description = "Context test agent",
                systemInstructions = "Be concise.",
                allowedToolsCsv = "read_file"
            )
            val prefs = AppPreferences(
                approvalMode = ApprovalMode.FULL_ACCESS,
                allowAllPermissions = true,
                autoCheckpointBeforeEdits = false,
                autoVerifyEdits = false,
                showHiddenFiles = false,
                autoCompactContext = true,
                progressNotesEnabled = true,
                defaultContextBudgetTokens = 128_000,
                modelContextBudgets = mapOf("gpt-test-ctx" to budgetTokens)
            )

            val engine = buildEngine()
            var totalCompactions = 0
            for (turn in 1..60) {
                val prompt = if (turn == 1) {
                    "Turn #1: Architectural decision — DECISION_ALPHA_42: Use SQLite WAL mode on port 9443. Acknowledge this decision and keep it for later turns."
                } else {
                    "Turn #$turn: Continue step $turn of the modular rollout and confirm we still track all prior configuration constraints. " +
                        "Context payload block $turn: " + "alpha-beta-gamma-delta-".repeat(8)
                }
                val outcome = engine.runUserPrompt(
                    project = project,
                    session = session,
                    agent = agent,
                    userPrompt = prompt,
                    prefs = prefs
                )
                assertTrue("Turn $turn failed: ${outcome.finalAssistantText}", outcome.succeeded)
                totalCompactions += outcome.compactionCount
            }

            // 1. Compaction must have triggered via the same model and persisted to Room
            assertTrue("Expected at least one compaction across 60 turns", compactionCallCount.get() >= 1)
            assertTrue("Expected totalCompactions >= 1", totalCompactions >= 1)
            val latestCompaction = db.agentSessionDao().getLatestCompaction(session.id)
            assertNotNull("Expected persisted compaction in Room", latestCompaction)
            assertTrue(latestCompaction!!.summaryMarkdown.contains("DECISION_ALPHA_42"))

            // 2. Every single turn stayed under the configured model context budget
            val maxPromptTokens = observedNormalPromptTokens.maxOrNull() ?: 0
            assertTrue(
                "Expected all 60 turns to stay under budget ($budgetTokens), but peaked at $maxPromptTokens",
                maxPromptTokens <= budgetTokens
            )

            // 3. Turn 60 still remembers the Turn 1 architectural decision via summary
            val turn60Req = observedNormalRequests.last()
            assertTrue("Turn 60 request should retain DECISION_ALPHA_42", turn60Req.contains("DECISION_ALPHA_42"))
            assertTrue("Turn 60 request should retain port 9443", turn60Req.contains("9443"))
            assertTrue("Turn 60 request should include compacted summary header", turn60Req.contains(ContextManager.COMPACTED_SUMMARY_HEADER))
            // Raw Turn #2 message should no longer be re-sent verbatim by Turn 60
            assertFalse("Turn 60 request should have compacted away raw Turn #2", turn60Req.contains("Context payload block 2:"))

            // 4. Progress notes updated and AGENTS.md NEVER auto-overwritten
            val progressFile = File(workspaceDir, ContextManager.PROGRESS_NOTES_PATH)
            assertTrue("Expected .codepilot/progress.md to be created", progressFile.exists())
            assertTrue(progressFile.readText().contains("CodePilot Session Progress Notes"))
            assertEquals(originalAgentsMd, File(workspaceDir, "AGENTS.md").readText())

            // 5. Simulate reloading the session on a brand-new engine instance (Turn 61)
            val reloadedEngine = buildEngine()
            val reloadOutcome = reloadedEngine.runUserPrompt(
                project = project,
                session = session,
                agent = agent,
                userPrompt = "Turn #61: After app restart, what database mode and port did we decide on in Turn #1?",
                prefs = prefs
            )
            assertTrue("Reloaded turn failed: ${reloadOutcome.finalAssistantText}", reloadOutcome.succeeded)
            val turn61Req = observedNormalRequests.last()
            val turn61Messages = JSONObject(turn61Req).getJSONArray("messages")
            val turn61SystemMessages = (0 until turn61Messages.length())
                .map { turn61Messages.getJSONObject(it) }
                .filter { it.optString("role") == "system" }
                .joinToString("\n") { it.optString("content") }
            val turn61LastUserContent = (0 until turn61Messages.length())
                .map { turn61Messages.getJSONObject(it) }
                .lastOrNull { it.optString("role") == "user" }
                ?.optString("content")
                .orEmpty()
            assertTrue("Reloaded session must inject persisted compacted summary", turn61Req.contains(ContextManager.COMPACTED_SUMMARY_HEADER))
            assertTrue("Reloaded session must remember DECISION_ALPHA_42", turn61Req.contains("DECISION_ALPHA_42"))
            assertTrue("Reloaded session must remember port 9443", turn61Req.contains("9443"))
            assertTrue("Reloaded session must load .codepilot/progress.md even with showHiddenFiles=false", turn61LastUserContent.contains("### .codepilot/progress.md"))
            assertTrue("Reloaded session must include progress notes body", turn61LastUserContent.contains("CodePilot Session Progress Notes"))
            assertTrue("Reloaded session must also load AGENTS.md in stable system prefix", turn61SystemMessages.contains("NEVER_TOUCH_AGENTS_MD_MARKER"))
            assertFalse("Reloaded session should not replay compacted raw Turn #2", turn61Req.contains("Context payload block 2:"))
            assertTrue(
                "Reloaded turn must stay under budget ($budgetTokens), got ${observedNormalPromptTokens.last()}",
                observedNormalPromptTokens.last() <= budgetTokens
            )
        } finally {
            db.close()
            workspaceDir.deleteRecursively()
            scratchDir.deleteRecursively()
        }
    }

    @Test
    fun compaction_preservesToolCallPairingAndGeminiThoughtSignatures() = runBlocking {
        val messages = mutableListOf<LlmMessage>()
        messages.add(LlmMessage(role = "system", content = "You are a coding assistant."))
        // Add 10 turns with tool calls & Gemini thoughtSignatures
        for (i in 1..10) {
            messages.add(LlmMessage(role = "user", content = "Task step $i: " + "requirement-detail-".repeat(25)))
            messages.add(
                LlmMessage(
                    role = "assistant",
                    content = "",
                    toolCalls = listOf(
                        LlmToolCall(
                            id = "call_$i",
                            name = "read_file",
                            argumentsJson = """{"path":"file_$i.kt"}""",
                            thoughtSignature = "sig_gemini_$i"
                        )
                    )
                )
            )
            messages.add(
                LlmMessage(
                    role = "tool",
                    content = "Contents of file_$i.kt: " + "val x$i = $i; ".repeat(30),
                    toolCallId = "call_$i",
                    toolName = "read_file"
                )
            )
            messages.add(LlmMessage(role = "assistant", content = "Reviewed file_$i.kt successfully."))
        }

        val result = ContextManager.compactIfNeeded(
            messages = messages,
            tools = emptyList(),
            contextBudgetTokens = 2_500,
            keepRecentTurns = 4
        ) { transcript, _ ->
            assertTrue(transcript.contains("Task step 1"))
            """
                ## Goal
                Review files 1..10.
                ## Decisions
                - Keep Gemini thoughtSignature intact.
                ## Files Touched
                - file_1.kt
                ## Open TODOs
                - Finish remaining review.
                ## Errors Seen
                - None.
                ## Commands That Work
                - run_checks
            """.trimIndent()
        }

        assertTrue(result.compacted)
        assertFalse(result.usedFallback)
        assertTrue(result.estimatedTokensAfter < result.estimatedTokensBefore)

        // Verify summary sits right after system prompt
        assertEquals("system", messages[0].role)
        assertEquals("user", messages[1].role)
        assertTrue(messages[1].content.startsWith(ContextManager.COMPACTED_SUMMARY_HEADER))

        // Verify every kept tool response has an immediately preceding assistant message with matching toolCallId & thoughtSignature
        val keptTail = messages.drop(2)
        assertTrue(keptTail.isNotEmpty())
        assertFalse("Kept tail must never start with an orphan tool message", keptTail.first().role == "tool")

        var seenThoughtSignature = false
        for (idx in keptTail.indices) {
            val msg = keptTail[idx]
            if (msg.role == "assistant" && msg.toolCalls.isNotEmpty()) {
                val tc = msg.toolCalls.first()
                assertTrue(tc.thoughtSignature?.startsWith("sig_gemini_") == true)
                seenThoughtSignature = true
                assertTrue("Assistant toolCall must be followed by paired tool response", idx + 1 < keptTail.size)
                assertEquals("tool", keptTail[idx + 1].role)
                assertEquals(tc.id, keptTail[idx + 1].toolCallId)
            }
            if (msg.role == "tool") {
                val prev = keptTail[idx - 1]
                assertEquals("assistant", prev.role)
                assertTrue(prev.toolCalls.any { it.id == msg.toolCallId })
            }
        }
        assertTrue("Expected at least one kept assistant toolCall with Gemini thoughtSignature", seenThoughtSignature)

        // Also verify Room history reconstruction preserves thoughtSignature and drops rows covered by compaction
        val stored = listOf(
            AgentMessageEntity("m1", "s1", "USER", "Old turn 1", timestamp = 100L),
            AgentMessageEntity("m2", "s1", "ASSISTANT", "Old reply 1", timestamp = 101L),
            AgentMessageEntity(
                id = "m3",
                sessionId = "s1",
                role = "ASSISTANT",
                content = "",
                toolCallsJson = CodingAgentEngine.serializeToolCalls(
                    listOf(LlmToolCall("call_recent", "read_file", """{"path":"a.kt"}""", "sig_persisted_99"))
                ),
                timestamp = 200L
            ),
            AgentMessageEntity(
                id = "m4",
                sessionId = "s1",
                role = "TOOL",
                content = "file body",
                toolName = "read_file",
                toolCallId = "call_recent",
                timestamp = 201L
            )
        )
        val persistedCompaction = SessionCompactionEntity(
            id = "cmp_1",
            sessionId = "s1",
            summaryMarkdown = "## Goal\nRestored summary",
            coveredUntilTimestamp = 101L,
            compactedMessageCount = 2,
            estimatedTokensBefore = 2000,
            estimatedTokensAfter = 400,
            modelId = "gemini-2.5-pro"
        )
        val reconstructed = CodingAgentEngine.reconstructLlmHistory(stored, maxMessages = 40, latestCompaction = persistedCompaction)
        assertEquals(3, reconstructed.size) // summary + assistant(toolCall) + tool
        assertTrue(reconstructed[0].content.startsWith(ContextManager.COMPACTED_SUMMARY_HEADER))
        assertEquals("sig_persisted_99", reconstructed[1].toolCalls.first().thoughtSignature)
        assertEquals("call_recent", reconstructed[2].toolCallId)
    }

    @Test
    fun compaction_fallsBackToLegacyTruncationWhenSummarizerFails() = runBlocking {
        val messages = mutableListOf<LlmMessage>()
        messages.add(LlmMessage(role = "system", content = "System prompt"))
        messages.add(LlmMessage(role = "user", content = "Start task"))
        for (i in 1..6) {
            messages.add(
                LlmMessage(
                    role = "assistant",
                    content = "",
                    toolCalls = listOf(LlmToolCall("c_$i", "read_file", """{"path":"f$i.txt"}""", "sig_$i"))
                )
            )
            messages.add(
                LlmMessage(
                    role = "tool",
                    content = "LARGE_TOOL_OUTPUT_$i " + "x".repeat(2_000),
                    toolCallId = "c_$i",
                    toolName = "read_file"
                )
            )
        }

        val res = ContextManager.compactIfNeeded(
            messages = messages,
            tools = emptyList(),
            contextBudgetTokens = 3_000,
            keepRecentTurns = 2
        ) { _, _ ->
            throw IllegalStateException("Simulated summarization failure")
        }

        assertTrue(res.compacted)
        assertTrue(res.usedFallback)
        assertTrue(messages.any { it.role == "tool" && it.content.contains("...[older tool output compacted]...") })
        // Thought signatures must remain untouched on fallback
        val assistantCalls = messages.filter { it.role == "assistant" }.flatMap { it.toolCalls }
        assertEquals(6, assistantCalls.size)
        assertTrue(assistantCalls.all { it.thoughtSignature?.startsWith("sig_") == true })
    }

    @Test
    fun tokenEstimationAndPerModelBudgetResolution() {
        val msgs = listOf(
            LlmMessage(role = "system", content = "a".repeat(400)), // ~100 tokens + 6
            LlmMessage(role = "user", content = "b".repeat(800))    // ~200 tokens + 6
        )
        val tools = listOf(
            LlmToolDefinition("read_file", "Read a file from workspace", JSONObject().put("type", "object"))
        )

        // Fallback chars/4 estimation when provider usage is unavailable
        val fallbackEstimate = ContextManager.estimateContextUsage(
            messages = msgs,
            tools = tools,
            contextBudgetTokens = 10_000
        )
        assertFalse(fallbackEstimate.usedProviderUsage)
        assertEquals(7_000, fallbackEstimate.thresholdTokens)
        assertTrue(fallbackEstimate.estimatedTokens in 300..450)
        assertFalse(fallbackEstimate.shouldCompact)

        // Provider-reported usage takes precedence + adds delta since last report
        val providerEstimate = ContextManager.estimateContextUsage(
            messages = msgs,
            tools = tools,
            contextBudgetTokens = 10_000,
            lastReportedPromptTokens = 6_800,
            addedTokensSinceReport = 350
        )
        assertTrue(providerEstimate.usedProviderUsage)
        assertEquals(7_150, providerEstimate.estimatedTokens)
        assertTrue(providerEstimate.shouldCompact)

        // Per-model override > provider contextLength > editable default
        val provider = ProviderConfigEntity(
            id = "p1",
            name = "Test",
            providerType = ProviderType.OPENAI_COMPATIBLE.id,
            baseUrl = "https://api.example.test",
            endpointPath = "/v1/chat/completions",
            modelId = "custom-model-v1",
            authType = "BEARER",
            keyAlias = "k1",
            contextLength = 64_000
        )
        val prefsWithOverride = AppPreferences(
            defaultContextBudgetTokens = 32_000,
            modelContextBudgets = mapOf("custom-model-v1" to 48_000)
        )
        assertEquals(48_000, ContextManager.resolveContextBudget(provider, prefsWithOverride))

        val prefsWithoutOverride = AppPreferences(defaultContextBudgetTokens = 32_000)
        assertEquals(64_000, ContextManager.resolveContextBudget(provider, prefsWithoutOverride))

        val providerDefaultCtx = provider.copy(contextLength = ContextManager.DEFAULT_CONTEXT_BUDGET)
        assertEquals(32_000, ContextManager.resolveContextBudget(providerDefaultCtx, prefsWithoutOverride))
    }

    @Test
    fun toolOutputCapAndPagingForReadGrepAndGlob() = runBlocking {
        // 1. Global tool output cap at 8,000 tokens (~32,000 chars) with actionable narrowing hint
        val hugeOutput = (1..2_000).joinToString("\n") { "line $it: " + "payload_data_".repeat(4) }
        val capped = ContextManager.capToolOutput("grep_files", hugeOutput, maxTokens = 8_000)
        assertTrue(capped.length <= 8_000 * 4 + 256)
        assertTrue(capped.contains("Output truncated at 8000-token cap"))
        assertTrue(capped.contains("offset="))

        // 2. Real tool paging for read_file, grep_files, glob_files through CodingAgentEngine
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, CodePilotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val workspaceDir = Files.createTempDirectory("ctx_paging_ws_").toFile()
        val scratchDir = Files.createTempDirectory("ctx_paging_scratch_").toFile()

        try {
            val bigLines = (1..120).joinToString("\n") { "const item_$it = 'MATCH_TOKEN_$it';" }
            File(workspaceDir, "big.js").writeText(bigLines)
            val srcDir = File(workspaceDir, "src").apply { mkdirs() }
            for (i in 1..15) {
                File(srcDir, "mod_${i.toString().padStart(2, '0')}.js")
                    .writeText("export const id = $i;\n// MATCH_TOKEN_MOD_$i\n")
            }

            val project = newLocalProject(workspaceDir, "Web")
            db.projectDao().upsert(project)

            val store = SecretStore(InMemoryRawStorage(), SoftwareKeyProvider())
            val vault = KeystoreVault(store).apply { storeSecret("key_pg", "sk-pg-test") }
            val pool = ApiKeyPoolManager(vault)
            db.providerDao().upsert(
                ProviderConfigEntity(
                    id = "prov_pg",
                    name = "Paging Mock",
                    providerType = ProviderType.OPENAI_COMPATIBLE.id,
                    baseUrl = "https://api.example.test",
                    endpointPath = "/v1/chat/completions",
                    modelId = "gpt-test",
                    authType = "BEARER",
                    keyAlias = "key_pg",
                    priorityOrder = 0,
                    isEnabled = true,
                    supportsTools = true
                )
            )

            val step = AtomicInteger(0)
            val observedToolResults = CopyOnWriteArrayList<String>()
            val mockHttp = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    val rawReq = readRequestBody(chain.request())
                    val msgs = JSONObject(rawReq).optJSONArray("messages") ?: JSONArray()
                    for (i in 0 until msgs.length()) {
                        val m = msgs.optJSONObject(i) ?: continue
                        if (m.optString("role") == "tool") {
                            val c = m.optString("content")
                            if (c !in observedToolResults) observedToolResults.add(c)
                        }
                    }

                    val bodyJson = when (step.incrementAndGet()) {
                        1 -> openAiToolCallResponse(
                            "c1", "read_file",
                            JSONObject().put("path", "big.js").put("offset", 21).put("limit", 10).toString()
                        )
                        2 -> openAiToolCallResponse(
                            "c2", "grep_files",
                            JSONObject().put("pattern", "MATCH_TOKEN_").put("glob", "src/*.js").put("max_results", 5).put("offset", 0).toString()
                        )
                        3 -> openAiToolCallResponse(
                            "c3", "glob_files",
                            JSONObject().put("pattern", "src/*.js").put("max_results", 4).put("offset", 4).toString()
                        )
                        else -> openAiTextResponse("Checked paged outputs.")
                    }
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Type", "application/json")
                        .body(bodyJson.toResponseBody("application/json".toMediaType()))
                        .build()
                })
                .build()

            val fs = WorkspaceFileSystem(context)
            val git = GitEngine(vault, scratchDir)
            val engine = CodingAgentEngine(
                fileSystem = fs,
                checkpointManager = CheckpointManager(context, fs, db.checkpointDao()),
                terminalEngine = TerminalEngine(context, git),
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
                id = "sess_paging",
                projectId = project.id,
                title = "Paging",
                agentId = "agent_pg",
                approvalMode = ApprovalMode.FULL_ACCESS.name,
                reasoningEffort = "AUTO"
            )
            db.agentSessionDao().upsertSession(session)

            val agent = CustomAgentEntity(
                id = "agent_pg",
                name = "Coder",
                roleType = "DEVELOPER",
                description = "Paging tester",
                systemInstructions = "Inspect files.",
                allowedToolsCsv = "read_file,grep_files,glob_files"
            )

            val outcome = engine.runUserPrompt(
                project = project,
                session = session,
                agent = agent,
                userPrompt = "Page through big.js and src/*.js",
                prefs = AppPreferences(
                    approvalMode = ApprovalMode.FULL_ACCESS,
                    allowAllPermissions = true,
                    autoCheckpointBeforeEdits = false,
                    autoVerifyEdits = false
                )
            )
            assertTrue("Expected paging turn to succeed: ${outcome.finalAssistantText}", outcome.succeeded)
            assertEquals(3, observedToolResults.size)

            // read_file(offset=21, limit=10)
            val readOut = observedToolResults[0]
            assertTrue(readOut.contains("lines 21..30 of 120"))
            assertTrue(readOut.contains("21: const item_21"))
            assertTrue(readOut.contains("90 more line(s)"))
            assertTrue(readOut.contains("offset=31, limit=10"))

            // grep_files(glob="src/*.js", max_results=5, offset=0) -> 15 matches in src/, 10 remaining
            val grepOut = observedToolResults[1]
            assertTrue("Expected 10 more matches notice, got: $grepOut", grepOut.contains("10 more matches"))
            assertTrue(grepOut.contains("narrow with path or glob"))
            assertTrue(grepOut.contains("use offset=5, max_results=5"))

            // glob_files(pattern="src/*.js", max_results=4, offset=4) -> 15 total, showing 4..8, 7 remaining
            val globOut = observedToolResults[2]
            assertTrue("Expected 7 more matches notice, got: $globOut", globOut.contains("7 more matches"))
            assertTrue(globOut.contains("narrow with path or glob"))
            assertTrue(globOut.contains("use offset=8, max_results=4"))
        } finally {
            db.close()
            workspaceDir.deleteRecursively()
            scratchDir.deleteRecursively()
        }
    }

    @Test
    fun roomMigration3To4_preservesExistingDataAndCreatesSessionCompactionsTable() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_3_4_test_${UUID.randomUUID()}.db"
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbName)
                .callback(object : SupportSQLiteOpenHelper.Callback(3) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            """
                            CREATE TABLE `agent_sessions` (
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
                        db.execSQL(
                            """
                            CREATE TABLE `agent_messages` (
                                `id` TEXT NOT NULL,
                                `sessionId` TEXT NOT NULL,
                                `role` TEXT NOT NULL,
                                `content` TEXT NOT NULL,
                                `toolName` TEXT,
                                `toolArgsPreview` TEXT,
                                `diffText` TEXT,
                                `toolCallsJson` TEXT,
                                `toolCallId` TEXT,
                                `timestamp` INTEGER NOT NULL,
                                PRIMARY KEY(`id`)
                            )
                            """.trimIndent()
                        )
                        db.execSQL(
                            "INSERT INTO `agent_sessions` VALUES ('s_legacy', 'p_legacy', 'Legacy Chat', 'a1', 'FULL_ACCESS', 'AUTO', 1000, 1000)"
                        )
                        db.execSQL(
                            "INSERT INTO `agent_messages` VALUES ('m_legacy', 's_legacy', 'USER', 'Keep my data', NULL, NULL, NULL, NULL, NULL, 1001)"
                        )
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )

        try {
            val v3Db = helper.writableDatabase
            CodePilotDatabase.MIGRATION_3_4.migrate(v3Db)

            // Verify existing rows were NOT wiped
            v3Db.query("SELECT content FROM agent_messages WHERE id = 'm_legacy'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("Keep my data", cursor.getString(0))
            }

            // Verify session_compactions table and index were created and accept inserts
            v3Db.execSQL(
                "INSERT INTO `session_compactions` " +
                    "(`id`, `sessionId`, `summaryMarkdown`, `coveredUntilTimestamp`, `compactedMessageCount`, " +
                    "`estimatedTokensBefore`, `estimatedTokensAfter`, `modelId`, `createdAt`) " +
                    "VALUES ('c1', 's_legacy', '## Goal\nMigrated', 1001, 4, 9000, 1200, 'gpt-test', 2000)"
            )
            v3Db.query("SELECT summaryMarkdown, coveredUntilTimestamp FROM session_compactions WHERE sessionId = 's_legacy'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("## Goal\nMigrated", cursor.getString(0))
                assertEquals(1001L, cursor.getLong(1))
            }
            var foundIndex = false
            v3Db.query("PRAGMA index_list(`session_compactions`)").use { cursor ->
                val nameCol = cursor.getColumnIndex("name")
                while (cursor.moveToNext()) {
                    if (nameCol >= 0 && cursor.getString(nameCol) == "index_session_compactions_sessionId") {
                        foundIndex = true
                    }
                }
            }
            assertTrue("Expected index_session_compactions_sessionId to exist", foundIndex)
        } finally {
            helper.close()
            SQLiteDatabase.deleteDatabase(context.getDatabasePath(dbName))
        }
    }

    private fun openAiToolCallResponse(id: String, name: String, args: String): String =
        JSONObject()
            .put(
                "choices",
                JSONArray().put(
                    JSONObject()
                        .put("finish_reason", "tool_calls")
                        .put(
                            "message",
                            JSONObject()
                                .put("role", "assistant")
                                .put("content", "")
                                .put(
                                    "tool_calls",
                                    JSONArray().put(
                                        JSONObject()
                                            .put("id", id)
                                            .put("type", "function")
                                            .put(
                                                "function",
                                                JSONObject()
                                                    .put("name", name)
                                                    .put("arguments", args)
                                            )
                                    )
                                )
                        )
                )
            )
            .put("usage", JSONObject().put("prompt_tokens", 120).put("completion_tokens", 30).put("total_tokens", 150))
            .toString()

    private fun openAiTextResponse(
        text: String,
        promptTokens: Int = 100,
        completionTokens: Int = 25
    ): String =
        JSONObject()
            .put(
                "choices",
                JSONArray().put(
                    JSONObject()
                        .put("finish_reason", "stop")
                        .put(
                            "message",
                            JSONObject()
                                .put("role", "assistant")
                                .put("content", text)
                        )
                )
            )
            .put(
                "usage",
                JSONObject()
                    .put("prompt_tokens", promptTokens)
                    .put("completion_tokens", completionTokens)
                    .put("total_tokens", promptTokens + completionTokens)
            )
            .toString()
}
