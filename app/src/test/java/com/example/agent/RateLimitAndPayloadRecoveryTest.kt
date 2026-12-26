package com.example.agent

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.ai.ApiKeyPoolManager
import com.example.ai.LlmMessage
import com.example.ai.ProviderCallException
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
import com.example.data.prefs.GranularPermissions
import com.example.data.prefs.ReasoningEffort
import com.example.data.prefs.SmartRoutingConfig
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
class RateLimitAndPayloadRecoveryTest {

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

    @Test
    fun parsers_extractGroqTokenLimitAndRetryAfterSeconds() {
        val groq413 = "Request too large for model `openai/gpt-oss-120b` in organization `org_123` service tier `on_demand` on tokens per minute (TPM): Limit 8000, Requested 17848, please reduce your message size and try again."
        assertTrue(ProviderClient.isPayloadOrContextTooLargeMessage(groq413))
        assertEquals(8000, ProviderClient.parseReportedTokenLimit(groq413))

        val groq429 = "Rate limit reached for model `openai/gpt-oss-120b` on tokens per minute (TPM): Limit 8000, Used 6553, Requested 6898. Please try again in 40.8825s."
        assertEquals(8000, ProviderClient.parseReportedTokenLimit(groq429))
        val parsedSec = ProviderClient.parseRetryAfterSeconds(groq429, null)
        assertNotNull(parsedSec)
        assertEquals(40.8825, parsedSec!!, 0.01)

        assertEquals(65.0, ProviderClient.parseRetryAfterSeconds("Please try again in 1m 5s", null)!!, 0.01)
        assertEquals(12.0, ProviderClient.parseRetryAfterSeconds("Too many requests", "12")!!, 0.01)
        assertEquals(8192, ProviderClient.parseReportedTokenLimit("This model's maximum context length is 8192 tokens."))
    }

    @Test
    fun providerClient_mapsHttp413ToRetryablePayloadTooLargeWithLimit() = runBlocking {
        val store = SecretStore(InMemoryRawStorage(), SoftwareKeyProvider())
        val vault = KeystoreVault(store).apply { storeSecret("key_groq", "gsk_test") }
        val pool = ApiKeyPoolManager(vault)
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val errorJson = JSONObject().put(
                    "error",
                    JSONObject().put(
                        "message",
                        "Request too large for model `openai/gpt-oss-120b` on tokens per minute (TPM): Limit 8000, Requested 17848, please reduce your message size and try again."
                    )
                ).toString()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(413)
                    .message("Payload Too Large")
                    .header("Content-Type", "application/json")
                    .body(errorJson.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

        val client = ProviderClient(vault, pool, mockHttp)
        val groq = ProviderConfigEntity(
            id = "prov_groq",
            name = "Groq",
            providerType = ProviderType.GROQ.id,
            baseUrl = "https://api.groq.com/openai",
            endpointPath = "/v1/chat/completions",
            modelId = "openai/gpt-oss-120b",
            authType = "BEARER",
            keyAlias = "key_groq",
            priorityOrder = 0,
            isEnabled = true,
            supportsTools = true
        )

        var caught: ProviderCallException? = null
        try {
            client.chatCompletion(
                provider = groq,
                messages = listOf(LlmMessage(role = "user", content = "Hello")),
                tools = emptyList(),
                reasoningEffort = ReasoningEffort.AUTO
            )
        } catch (e: ProviderCallException) {
            caught = e
        }

        assertTrue("Expected PayloadTooLarge, got $caught", caught is ProviderCallException.PayloadTooLarge)
        val payloadErr = caught as ProviderCallException.PayloadTooLarge
        assertTrue(payloadErr.retryableForFallback)
        assertEquals(8000, payloadErr.reportedLimitTokens)
    }

    @Test
    fun stickyFallback_staysOnFallbackProviderAcrossStepsEvenWhenPrimaryCooldownExpires() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, CodePilotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val workspaceDir = Files.createTempDirectory("sticky_fb_ws_").toFile()
        val scratchDir = Files.createTempDirectory("sticky_fb_scratch_").toFile()
        try {
            val project = newLocalProject(workspaceDir)
            db.projectDao().upsert(project)

            val store = SecretStore(InMemoryRawStorage(), SoftwareKeyProvider())
            val vault = KeystoreVault(store).apply {
                storeSecret("key_groq", "gsk_primary")
                storeSecret("key_compat", "sk_fallback")
            }
            val pool = ApiKeyPoolManager(vault)
            db.providerDao().upsert(
                ProviderConfigEntity(
                    id = "prov_groq",
                    name = "Groq",
                    providerType = ProviderType.GROQ.id,
                    baseUrl = "https://groq.example.test",
                    endpointPath = "/v1/chat/completions",
                    modelId = "openai/gpt-oss-120b",
                    authType = "BEARER",
                    keyAlias = "key_groq",
                    priorityOrder = 0,
                    isEnabled = true,
                    supportsTools = true
                )
            )
            db.providerDao().upsert(
                ProviderConfigEntity(
                    id = "prov_compat",
                    name = "OpenAI Compatible",
                    providerType = ProviderType.OPENAI_COMPATIBLE.id,
                    baseUrl = "https://compat.example.test",
                    endpointPath = "/v1/chat/completions",
                    modelId = "deepseek-v4.1-flash:free",
                    authType = "BEARER",
                    keyAlias = "key_compat",
                    priorityOrder = 1,
                    isEnabled = true,
                    supportsTools = true
                )
            )

            val calledHosts = CopyOnWriteArrayList<String>()
            val compatStep = AtomicInteger(0)
            val mockHttp = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    val host = chain.request().url.host
                    calledHosts.add(host)
                    if (host == "groq.example.test") {
                        // First call hits Groq 429 TPM limit (Screenshot 1)
                        val err429 = JSONObject().put(
                            "error",
                            JSONObject().put(
                                "message",
                                "Rate limit reached for model `openai/gpt-oss-120b` on tokens per minute (TPM): Limit 8000, Used 6553, Requested 6898. Please try again in 40.8825s."
                            )
                        ).toString()
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(429)
                            .message("Too Many Requests")
                            .header("Content-Type", "application/json")
                            .body(err429.toResponseBody("application/json".toMediaType()))
                            .build()
                    } else {
                        // Simulate Groq's 65s cooldown expiring before step 2 begins!
                        pool.clearAllCooldowns()
                        val bodyJson = when (compatStep.incrementAndGet()) {
                            1 -> openAiToolCallResponse(
                                id = "call_write_1",
                                name = "write_file",
                                args = JSONObject().put("path", "app.js").put("content", "console.log('ok');\n").toString()
                            )
                            else -> openAiTextResponse("Created app.js cleanly.")
                        }
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .header("Content-Type", "application/json")
                            .body(bodyJson.toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                })
                .build()

            val engine = buildEngine(context, db, vault, pool, mockHttp, scratchDir)
            val outcome = engine.runUserPrompt(
                project = project,
                session = newSession(db, project),
                agent = newAgent(),
                userPrompt = "Create app.js",
                prefs = defaultPrefs()
            )

            assertTrue("Expected run to succeed, got: ${outcome.finalAssistantText}", outcome.succeeded)
            assertEquals("OpenAI Compatible", outcome.providerUsed)
            // Groq should only be called ONCE (initial 429); step 2 must stay pinned to compat.example.test!
            assertEquals(1, calledHosts.count { it == "groq.example.test" })
            assertEquals(2, calledHosts.count { it == "compat.example.test" })
            assertEquals(listOf("groq.example.test", "compat.example.test", "compat.example.test"), calledHosts)
        } finally {
            db.close()
            workspaceDir.deleteRecursively()
            scratchDir.deleteRecursively()
        }
    }

    @Test
    fun http413_triggersImmediateFallbackToSecondaryProviderWithoutHalting() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, CodePilotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val workspaceDir = Files.createTempDirectory("fb413_ws_").toFile()
        val scratchDir = Files.createTempDirectory("fb413_scratch_").toFile()
        try {
            val project = newLocalProject(workspaceDir)
            db.projectDao().upsert(project)

            val store = SecretStore(InMemoryRawStorage(), SoftwareKeyProvider())
            val vault = KeystoreVault(store).apply {
                storeSecret("key_groq", "gsk_primary")
                storeSecret("key_compat", "sk_fallback")
            }
            val pool = ApiKeyPoolManager(vault)
            db.providerDao().upsert(
                ProviderConfigEntity(
                    id = "prov_groq",
                    name = "Groq",
                    providerType = ProviderType.GROQ.id,
                    baseUrl = "https://groq.example.test",
                    endpointPath = "/v1/chat/completions",
                    modelId = "openai/gpt-oss-120b",
                    authType = "BEARER",
                    keyAlias = "key_groq",
                    priorityOrder = 0,
                    isEnabled = true,
                    supportsTools = true
                )
            )
            db.providerDao().upsert(
                ProviderConfigEntity(
                    id = "prov_compat",
                    name = "OpenAI Compatible",
                    providerType = ProviderType.OPENAI_COMPATIBLE.id,
                    baseUrl = "https://compat.example.test",
                    endpointPath = "/v1/chat/completions",
                    modelId = "deepseek-v4.1-flash:free",
                    authType = "BEARER",
                    keyAlias = "key_compat",
                    priorityOrder = 1,
                    isEnabled = true,
                    supportsTools = true
                )
            )

            val mockHttp = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    if (chain.request().url.host == "groq.example.test") {
                        val err413 = JSONObject().put(
                            "error",
                            JSONObject().put(
                                "message",
                                "Request too large for model `openai/gpt-oss-120b` on tokens per minute (TPM): Limit 8000, Requested 17848, please reduce your message size and try again."
                            )
                        ).toString()
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(413)
                            .message("Payload Too Large")
                            .header("Content-Type", "application/json")
                            .body(err413.toResponseBody("application/json".toMediaType()))
                            .build()
                    } else {
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .header("Content-Type", "application/json")
                            .body(openAiTextResponse("Handled seamlessly by fallback provider.").toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                })
                .build()

            val engine = buildEngine(context, db, vault, pool, mockHttp, scratchDir)
            val outcome = engine.runUserPrompt(
                project = project,
                session = newSession(db, project),
                agent = newAgent(),
                userPrompt = "Summarize this repo",
                prefs = defaultPrefs()
            )

            assertTrue("Expected HTTP 413 to fall back and succeed, got: ${outcome.finalAssistantText}", outcome.succeeded)
            assertEquals("OpenAI Compatible", outcome.providerUsed)
        } finally {
            db.close()
            workspaceDir.deleteRecursively()
            scratchDir.deleteRecursively()
        }
    }

    @Test
    fun singleProvider_http413AutoCompactsHistoryAndRetriesSuccessfully() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, CodePilotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val workspaceDir = Files.createTempDirectory("shrink413_ws_").toFile()
        val scratchDir = Files.createTempDirectory("shrink413_scratch_").toFile()
        try {
            val project = newLocalProject(workspaceDir)
            db.projectDao().upsert(project)

            val store = SecretStore(InMemoryRawStorage(), SoftwareKeyProvider())
            val vault = KeystoreVault(store).apply { storeSecret("key_only", "gsk_only") }
            val pool = ApiKeyPoolManager(vault)
            db.providerDao().upsert(
                ProviderConfigEntity(
                    id = "prov_only",
                    name = "Groq",
                    providerType = ProviderType.GROQ.id,
                    baseUrl = "https://groq-only.example.test",
                    endpointPath = "/v1/chat/completions",
                    modelId = "openai/gpt-oss-120b",
                    authType = "BEARER",
                    keyAlias = "key_only",
                    priorityOrder = 0,
                    isEnabled = true,
                    supportsTools = true
                )
            )

            val requestSizes = CopyOnWriteArrayList<Int>()
            val callNum = AtomicInteger(0)
            val bulkyContent = buildString {
                repeat(450) { idx ->
                    append("export const item_$idx = 'payload_row_data_${idx}_abcdefghijklmnopqrstuvwxyz_0123456789';\n")
                }
            }

            val mockHttp = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    val buf = Buffer()
                    chain.request().body?.writeTo(buf)
                    val bodyBytes = buf.size.toInt()
                    requestSizes.add(bodyBytes)

                    val n = callNum.incrementAndGet()
                    when (n) {
                        1 -> {
                            // Step 1 writes a bulky file, which goes into assistant tool_call arguments
                            val body = openAiToolCallResponse(
                                id = "call_big_write",
                                name = "write_file",
                                args = JSONObject().put("path", "data.js").put("content", bulkyContent).toString()
                            )
                            Response.Builder()
                                .request(chain.request())
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .header("Content-Type", "application/json")
                                .body(body.toResponseBody("application/json".toMediaType()))
                                .build()
                        }
                        2 -> {
                            // Step 2 rejects the oversized payload with Groq's exact HTTP 413 error
                            val err413 = JSONObject().put(
                                "error",
                                JSONObject().put(
                                    "message",
                                    "Request too large for model `openai/gpt-oss-120b` on tokens per minute (TPM): Limit 8000, Requested 17848, please reduce your message size and try again."
                                )
                            ).toString()
                            Response.Builder()
                                .request(chain.request())
                                .protocol(Protocol.HTTP_1_1)
                                .code(413)
                                .message("Payload Too Large")
                                .header("Content-Type", "application/json")
                                .body(err413.toResponseBody("application/json".toMediaType()))
                                .build()
                        }
                        else -> {
                            // Step 2 retry after emergency compaction succeeds
                            Response.Builder()
                                .request(chain.request())
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .header("Content-Type", "application/json")
                                .body(openAiTextResponse("Recovered after automatic compaction.").toResponseBody("application/json".toMediaType()))
                                .build()
                        }
                    }
                })
                .build()

            val engine = buildEngine(context, db, vault, pool, mockHttp, scratchDir)
            val outcome = engine.runUserPrompt(
                project = project,
                session = newSession(db, project),
                agent = newAgent(),
                userPrompt = "Generate data.js",
                prefs = defaultPrefs()
            )

            assertTrue("Expected auto-compaction recovery to succeed, got: ${outcome.finalAssistantText}", outcome.succeeded)
            assertTrue("Expected at least 3 HTTP requests (step1, 413, compacted retry), got ${requestSizes.size}", requestSizes.size >= 3)
            assertTrue(
                "Expected compacted retry body (${requestSizes[2]}) to be significantly smaller than 413 body (${requestSizes[1]})",
                requestSizes[2] < requestSizes[1] / 2
            )
            assertTrue("Expected compactionCount >= 1, got ${outcome.compactionCount}", outcome.compactionCount >= 1)
        } finally {
            db.close()
            workspaceDir.deleteRecursively()
            scratchDir.deleteRecursively()
        }
    }

    @Test
    fun singleProvider_http429WaitsRetryAfterAndRetriesSuccessfully() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, CodePilotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val workspaceDir = Files.createTempDirectory("retry429_ws_").toFile()
        val scratchDir = Files.createTempDirectory("retry429_scratch_").toFile()
        try {
            val project = newLocalProject(workspaceDir)
            db.projectDao().upsert(project)

            val store = SecretStore(InMemoryRawStorage(), SoftwareKeyProvider())
            val vault = KeystoreVault(store).apply { storeSecret("key_only", "gsk_only") }
            val pool = ApiKeyPoolManager(vault)
            db.providerDao().upsert(
                ProviderConfigEntity(
                    id = "prov_only",
                    name = "Groq",
                    providerType = ProviderType.GROQ.id,
                    baseUrl = "https://groq-rate.example.test",
                    endpointPath = "/v1/chat/completions",
                    modelId = "openai/gpt-oss-120b",
                    authType = "BEARER",
                    keyAlias = "key_only",
                    priorityOrder = 0,
                    isEnabled = true,
                    supportsTools = true
                )
            )

            val attempts = AtomicInteger(0)
            val mockHttp = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    if (attempts.incrementAndGet() == 1) {
                        val err429 = JSONObject().put(
                            "error",
                            JSONObject().put(
                                "message",
                                "Rate limit reached on tokens per minute (TPM): Limit 8000, Used 6553, Requested 6898. Please try again in 0.2s."
                            )
                        ).toString()
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(429)
                            .message("Too Many Requests")
                            .header("Content-Type", "application/json")
                            .body(err429.toResponseBody("application/json".toMediaType()))
                            .build()
                    } else {
                        Response.Builder()
                            .request(chain.request())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .header("Content-Type", "application/json")
                            .body(openAiTextResponse("Recovered after waiting for rate limit.").toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                })
                .build()

            val progressStatuses = CopyOnWriteArrayList<String>()
            val engine = buildEngine(context, db, vault, pool, mockHttp, scratchDir)
            val outcome = engine.runUserPrompt(
                project = project,
                session = newSession(db, project),
                agent = newAgent(),
                userPrompt = "Say hello",
                prefs = defaultPrefs(),
                onProgress = { _, status -> progressStatuses.add(status) }
            )

            assertTrue("Expected HTTP 429 retry to succeed, got: ${outcome.finalAssistantText}", outcome.succeeded)
            assertEquals(2, attempts.get())
            assertTrue(
                "Expected countdown progress message, got: $progressStatuses",
                progressStatuses.any { it.contains("Rate limited", ignoreCase = true) }
            )
        } finally {
            db.close()
            workspaceDir.deleteRecursively()
            scratchDir.deleteRecursively()
        }
    }

    private fun buildEngine(
        context: Context,
        db: CodePilotDatabase,
        vault: KeystoreVault,
        pool: ApiKeyPoolManager,
        mockHttp: OkHttpClient,
        scratchDir: File
    ): CodingAgentEngine {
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

    private fun newLocalProject(root: File): ProjectEntity = ProjectEntity(
        id = "proj_${UUID.randomUUID().toString().take(8)}",
        displayName = root.name,
        accessMode = WorkspaceFileSystem.ACCESS_LOCAL_PATH,
        locationUriOrPath = root.absolutePath,
        projectType = "Web"
    )

    private suspend fun newSession(db: CodePilotDatabase, project: ProjectEntity): AgentSessionEntity {
        val session = AgentSessionEntity(
            id = "sess_${UUID.randomUUID().toString().take(8)}",
            projectId = project.id,
            title = "Recovery Test",
            agentId = "agent_test",
            approvalMode = ApprovalMode.FULL_ACCESS.name,
            reasoningEffort = "AUTO"
        )
        db.agentSessionDao().upsertSession(session)
        return session
    }

    private fun newAgent(): CustomAgentEntity = CustomAgentEntity(
        id = "agent_test",
        name = "Coder",
        roleType = "DEVELOPER",
        description = "Test coding agent",
        systemInstructions = "Complete tasks concisely.",
        allowedToolsCsv = "read_file,write_file,patch_file"
    )

    private fun defaultPrefs(): AppPreferences = AppPreferences(
        approvalMode = ApprovalMode.FULL_ACCESS,
        allowAllPermissions = true,
        autoCheckpointBeforeEdits = false,
        autoVerifyEdits = false,
        routing = SmartRoutingConfig(autoRoutingEnabled = true, fallbackEnabled = true),
        permissions = GranularPermissions(allowTerminal = false)
    )

    private fun openAiToolCallResponse(id: String, name: String, args: String): String {
        val toolCall = JSONObject()
            .put("id", id)
            .put("type", "function")
            .put("function", JSONObject().put("name", name).put("arguments", args))
        val msg = JSONObject()
            .put("role", "assistant")
            .put("content", JSONObject.NULL)
            .put("tool_calls", JSONArray().put(toolCall))
        return JSONObject()
            .put("choices", JSONArray().put(JSONObject().put("message", msg).put("finish_reason", "tool_calls")))
            .put("usage", JSONObject().put("prompt_tokens", 120).put("completion_tokens", 40).put("total_tokens", 160))
            .toString()
    }

    private fun openAiTextResponse(text: String): String {
        val msg = JSONObject()
            .put("role", "assistant")
            .put("content", text)
        return JSONObject()
            .put("choices", JSONArray().put(JSONObject().put("message", msg).put("finish_reason", "stop")))
            .put("usage", JSONObject().put("prompt_tokens", 100).put("completion_tokens", 20).put("total_tokens", 120))
            .toString()
    }
}
