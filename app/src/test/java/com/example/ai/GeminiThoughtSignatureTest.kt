package com.example.ai

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.agent.CodingAgentEngine
import com.example.core.security.KeystoreVault
import com.example.core.security.SecretStore
import com.example.data.local.AgentMessageEntity
import com.example.data.local.AgentSessionEntity
import com.example.data.local.CodePilotDatabase
import com.example.data.local.ProjectEntity
import com.example.data.local.ProviderConfigEntity
import com.example.data.prefs.ReasoningEffort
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GeminiThoughtSignatureTest {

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

    private fun createVaultWithGeminiKey(): KeystoreVault {
        val store = SecretStore(InMemoryRawStorage(), SoftwareKeyProvider())
        return KeystoreVault(store).apply {
            storeSecret("key_gemini_test", "AIza-test-key-000000")
        }
    }

    private fun gemini35FlashProvider(): ProviderConfigEntity = ProviderConfigEntity(
        id = "prov_gemini_35_flash",
        name = "Google Gemini",
        providerType = ProviderType.GEMINI.id,
        baseUrl = "https://generativelanguage.googleapis.com",
        endpointPath = ProviderType.GEMINI.defaultEndpoint,
        modelId = "gemini-3.5-flash",
        authType = "API_KEY",
        keyAlias = "key_gemini_test",
        supportsTools = true,
        supportsReasoning = true
    )

    private fun geminiOkResponseJson(text: String): String = JSONObject()
        .put(
            "candidates",
            JSONArray().put(
                JSONObject()
                    .put("finishReason", "STOP")
                    .put(
                        "content",
                        JSONObject()
                            .put("role", "model")
                            .put("parts", JSONArray().put(JSONObject().put("text", text)))
                    )
            )
        )
        .put("usageMetadata", JSONObject().put("totalTokenCount", 42))
        .toString()

    private fun buildClientWithHandler(
        handler: (attemptIndex: Int, requestBodyJson: JSONObject) -> Pair<Int, String>
    ): Pair<ProviderClient, MutableList<JSONObject>> {
        val capturedBodies = mutableListOf<JSONObject>()
        val counter = AtomicInteger(0)
        val interceptor = Interceptor { chain ->
            val req = chain.request()
            val buf = Buffer()
            req.body?.writeTo(buf)
            val reqJson = JSONObject(buf.readUtf8())
            capturedBodies.add(reqJson)
            val attempt = counter.getAndIncrement()
            val (code, body) = handler(attempt, reqJson)
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message(if (code == 200) "OK" else "Bad Request")
                .header("Content-Type", "application/json")
                .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
                .build()
        }
        val okHttp = OkHttpClient.Builder().addInterceptor(interceptor).build()
        val vault = createVaultWithGeminiKey()
        val client = ProviderClient(vault, ApiKeyPoolManager(vault), okHttp)
        return client to capturedBodies
    }

    @Test
    fun failoverFromAnotherProvider_addsThoughtSignaturePlaceholder_andSucceedsOnGemini35Flash() = runBlocking {
        val (client, captured) = buildClientWithHandler { _, reqJson ->
            val contents = reqJson.getJSONArray("contents")
            val modelTurn = (0 until contents.length())
                .map { contents.getJSONObject(it) }
                .first { it.getString("role") == "model" }
            val fcPart = modelTurn.getJSONArray("parts").getJSONObject(0)
            assertTrue("functionCall part must exist", fcPart.has("functionCall"))
            assertEquals(
                ProviderClient.GEMINI_THOUGHT_SIGNATURE_PLACEHOLDER,
                fcPart.optString("thoughtSignature")
            )
            200 to geminiOkResponseJson("Failover succeeded cleanly.")
        }

        // History created by Anthropic/OpenAI (thoughtSignature = null) then switched to Gemini 3.5 Flash
        val history = listOf(
            LlmMessage(role = "user", content = "Inspect package.json"),
            LlmMessage(
                role = "assistant",
                content = "",
                toolCalls = listOf(
                    LlmToolCall(
                        id = "call_openai_1",
                        name = "read_file",
                        argumentsJson = """{"path":"package.json"}""",
                        thoughtSignature = null
                    )
                )
            ),
            LlmMessage(
                role = "tool",
                content = """{"name":"demo"}""",
                toolCallId = "call_openai_1",
                toolName = "read_file"
            ),
            LlmMessage(role = "user", content = "Now summarize it.")
        )

        val resp = client.chatCompletion(
            provider = gemini35FlashProvider(),
            messages = history,
            tools = emptyList(),
            reasoningEffort = ReasoningEffort.AUTO
        )
        assertEquals("Failover succeeded cleanly.", resp.text)
        assertEquals("gemini-3.5-flash", resp.modelId)
        assertEquals(1, captured.size)
    }

    @Test
    fun sessionReloadAfterRestart_persistsAndRestoresThoughtSignature_viaRoomMigration2To3() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()

        // 1. Verify non-destructive Room MIGRATION_2_3 on a real v2 SQLite database
        val dbFile = context.getDatabasePath("test_migration_2_3_${System.nanoTime()}.db")
        val openHelperConfig = androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbFile.name)
            .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(2) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        """CREATE TABLE IF NOT EXISTS `agent_messages` (
                            `id` TEXT NOT NULL,
                            `sessionId` TEXT NOT NULL,
                            `role` TEXT NOT NULL,
                            `content` TEXT NOT NULL,
                            `toolName` TEXT,
                            `toolArgsJson` TEXT,
                            `toolResultSummary` TEXT,
                            `diffPreview` TEXT,
                            `providerUsed` TEXT,
                            `modelUsed` TEXT,
                            `tokenCount` INTEGER NOT NULL,
                            `timestamp` INTEGER NOT NULL,
                            PRIMARY KEY(`id`)
                        )"""
                    )
                    db.execSQL(
                        "INSERT INTO agent_messages VALUES ('legacy_1','sess_1','USER','Keep me',NULL,NULL,NULL,NULL,NULL,NULL,0,1000)"
                    )
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
            })
            .build()

        val helper = FrameworkSQLiteOpenHelperFactory().create(openHelperConfig)
        try {
            val sqlite = helper.writableDatabase
            CodePilotDatabase.MIGRATION_2_3.migrate(sqlite)
            sqlite.query("SELECT id, toolCallsJson, toolCallId FROM agent_messages WHERE id = 'legacy_1'").use { cursor ->
                assertTrue("Existing message row must survive migration 2->3", cursor.moveToFirst())
                assertEquals("legacy_1", cursor.getString(0))
                assertTrue(cursor.isNull(1))
                assertTrue(cursor.isNull(2))
            }
        } finally {
            helper.close()
            dbFile.delete()
        }

        // 2. Persist real session messages (with real thoughtSignature AND unsigned call) into Room v3 DB,
        //    then reload from DAO and send to gemini-3.5-flash.
        val roomDb = Room.inMemoryDatabaseBuilder(context, CodePilotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val project = ProjectEntity(
                id = "proj_reload",
                displayName = "ReloadApp",
                accessMode = "APP_LOCAL",
                locationUriOrPath = "/tmp/reload",
                projectType = "Generic"
            )
            roomDb.projectDao().upsert(project)
            val session = AgentSessionEntity(
                id = "sess_reload",
                projectId = project.id,
                title = "Reload Test",
                agentId = "agent_developer",
                approvalMode = "ASK",
                reasoningEffort = "AUTO"
            )
            roomDb.agentSessionDao().upsertSession(session)

            val realSigCall = LlmToolCall(
                id = "gem_call_1",
                name = "list_files",
                argumentsJson = "{}",
                thoughtSignature = "real_gemini_sig_xyz789"
            )
            val unsignedCall = LlmToolCall(
                id = "claude_call_2",
                name = "read_file",
                argumentsJson = """{"path":"README.md"}""",
                thoughtSignature = null
            )

            val baseTime = 1_700_000_000_000L
            roomDb.agentSessionDao().insertMessage(
                AgentMessageEntity(id = "m1", sessionId = session.id, role = "USER", content = "Check project", timestamp = baseTime + 1)
            )
            roomDb.agentSessionDao().insertMessage(
                AgentMessageEntity(
                    id = "m2",
                    sessionId = session.id,
                    role = "ASSISTANT",
                    content = "",
                    toolCallsJson = CodingAgentEngine.serializeToolCalls(listOf(realSigCall)),
                    timestamp = baseTime + 2
                )
            )
            roomDb.agentSessionDao().insertMessage(
                AgentMessageEntity(
                    id = "m3",
                    sessionId = session.id,
                    role = "TOOL",
                    content = "README.md (42B)",
                    toolName = "list_files",
                    toolCallId = "gem_call_1",
                    timestamp = baseTime + 3
                )
            )
            roomDb.agentSessionDao().insertMessage(
                AgentMessageEntity(
                    id = "m4",
                    sessionId = session.id,
                    role = "ASSISTANT",
                    content = "",
                    toolCallsJson = CodingAgentEngine.serializeToolCalls(listOf(unsignedCall)),
                    timestamp = baseTime + 4
                )
            )
            roomDb.agentSessionDao().insertMessage(
                AgentMessageEntity(
                    id = "m5",
                    sessionId = session.id,
                    role = "TOOL",
                    content = "# Hello",
                    toolName = "read_file",
                    toolCallId = "claude_call_2",
                    timestamp = baseTime + 5
                )
            )
            roomDb.agentSessionDao().insertMessage(
                AgentMessageEntity(id = "m6", sessionId = session.id, role = "USER", content = "Continue", timestamp = baseTime + 6)
            )

            // Simulate app restart: reload rows from Room and reconstruct LLM history
            val reloadedRows = roomDb.agentSessionDao().getMessages(session.id)
            val restoredHistory = CodingAgentEngine.reconstructLlmHistory(reloadedRows)

            val restoredAssistantTurns = restoredHistory.filter { it.role == "assistant" }
            assertEquals(2, restoredAssistantTurns.size)
            assertEquals("real_gemini_sig_xyz789", restoredAssistantTurns[0].toolCalls.first().thoughtSignature)
            assertNull(restoredAssistantTurns[1].toolCalls.first().thoughtSignature)

            val (client, _) = buildClientWithHandler { _, reqJson ->
                val contents = reqJson.getJSONArray("contents")
                val modelTurns = (0 until contents.length())
                    .map { contents.getJSONObject(it) }
                    .filter { it.getString("role") == "model" }
                assertEquals(2, modelTurns.size)
                assertEquals(
                    "real_gemini_sig_xyz789",
                    modelTurns[0].getJSONArray("parts").getJSONObject(0).optString("thoughtSignature")
                )
                assertEquals(
                    ProviderClient.GEMINI_THOUGHT_SIGNATURE_PLACEHOLDER,
                    modelTurns[1].getJSONArray("parts").getJSONObject(0).optString("thoughtSignature")
                )
                200 to geminiOkResponseJson("Resumed session cleanly.")
            }

            val resp = client.chatCompletion(
                provider = gemini35FlashProvider(),
                messages = restoredHistory,
                tools = emptyList(),
                reasoningEffort = ReasoningEffort.AUTO
            )
            assertEquals("Resumed session cleanly.", resp.text)
        } finally {
            roomDb.close()
        }
    }

    @Test
    fun parallelToolCalls_addsPlaceholderOnlyOnFirstPart_andRetriesWithAllPlaceholdersOn400() = runBlocking {
        val parallelHistory = listOf(
            LlmMessage(role = "user", content = "Read both files"),
            LlmMessage(
                role = "assistant",
                content = "",
                toolCalls = listOf(
                    LlmToolCall(id = "p1", name = "read_file", argumentsJson = """{"path":"a.kt"}""", thoughtSignature = null),
                    LlmToolCall(id = "p2", name = "read_file", argumentsJson = """{"path":"b.kt"}""", thoughtSignature = null)
                )
            ),
            LlmMessage(role = "tool", content = "file a", toolCallId = "p1", toolName = "read_file"),
            LlmMessage(role = "tool", content = "file b", toolCallId = "p2", toolName = "read_file"),
            LlmMessage(role = "user", content = "Summarize both")
        )

        // Part 1: Normal parallel call succeeds on first attempt with placeholder ONLY on first functionCall part
        val (okClient, okCaptured) = buildClientWithHandler { _, reqJson ->
            val contents = reqJson.getJSONArray("contents")
            val modelTurn = (0 until contents.length())
                .map { contents.getJSONObject(it) }
                .first { it.getString("role") == "model" }
            val parts = modelTurn.getJSONArray("parts")
            assertEquals(2, parts.length())
            assertEquals(
                ProviderClient.GEMINI_THOUGHT_SIGNATURE_PLACEHOLDER,
                parts.getJSONObject(0).optString("thoughtSignature")
            )
            assertFalse(
                "Second parallel functionCall should not receive placeholder on initial request",
                parts.getJSONObject(1).has("thoughtSignature")
            )
            200 to geminiOkResponseJson("Parallel calls succeeded.")
        }

        val okResp = okClient.chatCompletion(
            provider = gemini35FlashProvider(),
            messages = parallelHistory,
            tools = emptyList(),
            reasoningEffort = ReasoningEffort.AUTO
        )
        assertEquals("Parallel calls succeeded.", okResp.text)
        assertEquals(1, okCaptured.size)

        // Part 2: Safety net — if Gemini still answers 400 with "thought_signature", retry ONCE with
        //         placeholder on EVERY functionCall part and emit friendly status message
        val progressMessages = mutableListOf<String>()
        val (retryClient, retryCaptured) = buildClientWithHandler { attempt, reqJson ->
            val contents = reqJson.getJSONArray("contents")
            val modelTurn = (0 until contents.length())
                .map { contents.getJSONObject(it) }
                .first { it.getString("role") == "model" }
            val parts = modelTurn.getJSONArray("parts")
            if (attempt == 0) {
                400 to """{"error":{"code":400,"message":"Function call is missing a thought_signature in functionCall parts. See https://ai.google.dev/gemini-api/docs/thought-signatures"}}"""
            } else {
                assertEquals(
                    ProviderClient.GEMINI_THOUGHT_SIGNATURE_PLACEHOLDER,
                    parts.getJSONObject(0).optString("thoughtSignature")
                )
                assertEquals(
                    ProviderClient.GEMINI_THOUGHT_SIGNATURE_PLACEHOLDER,
                    parts.getJSONObject(1).optString("thoughtSignature")
                )
                200 to geminiOkResponseJson("Recovered after automatic retry.")
            }
        }

        val retryResp = retryClient.chatCompletion(
            provider = gemini35FlashProvider(),
            messages = parallelHistory,
            tools = emptyList(),
            reasoningEffort = ReasoningEffort.AUTO,
            onProgress = { progressMessages.add(it) }
        )
        assertEquals("Recovered after automatic retry.", retryResp.text)
        assertEquals(2, retryCaptured.size)
        assertTrue(
            "Expected friendly progress notice during retry, got: $progressMessages",
            progressMessages.contains(ProviderClient.GEMINI_THOUGHT_SIGNATURE_FRIENDLY_ERROR)
        )

        // Part 3: If retry ALSO returns 400 thought_signature, surface ONLY the friendly error (no raw URLs)
        val (failClient, failCaptured) = buildClientWithHandler { _, _ ->
            400 to """{"error":{"code":400,"message":"Function call is missing a thought_signature in functionCall parts. See https://ai.google.dev/gemini-api/docs/thought-signatures"}}"""
        }
        try {
            failClient.chatCompletion(
                provider = gemini35FlashProvider(),
                messages = parallelHistory,
                tools = emptyList(),
                reasoningEffort = ReasoningEffort.AUTO
            )
            fail("Expected BadRequest exception when both initial request and retry fail")
        } catch (ex: ProviderCallException.BadRequest) {
            assertEquals(2, failCaptured.size)
            assertEquals(ProviderClient.GEMINI_THOUGHT_SIGNATURE_FRIENDLY_ERROR, ex.message)
            assertFalse("Friendly error must not contain raw URLs", ex.message.orEmpty().contains("http"))
        }
    }
}
