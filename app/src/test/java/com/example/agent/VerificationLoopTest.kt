package com.example.agent

import android.content.Context
import androidx.room.Room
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
import com.example.data.prefs.GranularPermissions
import com.example.filesystem.CheckpointManager
import com.example.filesystem.WorkspaceFileSystem
import com.example.runtime.GitEngine
import com.example.runtime.NodeJsRuntimeEngine
import com.example.runtime.PreviewConsoleStore
import com.example.runtime.TerminalEngine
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VerificationLoopTest {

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

    @Test
    fun runChecks_webProjectChecksStaticJsSyntaxAndPreviewErrors() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = Files.createTempDirectory("verify_web_").toFile()
        try {
            File(root, "index.html").writeText(
                """<!DOCTYPE html><html><head><link rel="stylesheet" href="styles.css"></head><body><script src="app.js"></script></body></html>"""
            )
            File(root, "styles.css").writeText("body { color: #111; }")
            File(root, "app.js").writeText("const x = 1; console.log(x);")

            val project = newLocalProject(root, "Web")
            val fs = WorkspaceFileSystem(context)
            val terminal = TerminalEngine(context, null)
            val previewStore = PreviewConsoleStore()
            previewStore.append(project.id, "[LOG] App mounted")

            val runner = VerificationRunner(
                fileSystem = fs,
                terminalEngine = terminal,
                previewConsoleStore = previewStore,
                jsSyntaxChecker = { _, src ->
                    if (src.contains("SYNTAX_BROKEN")) {
                        NodeJsRuntimeEngine.JsSyntaxCheckResult.SyntaxError("Unexpected token")
                    } else {
                        NodeJsRuntimeEngine.JsSyntaxCheckResult.Valid
                    }
                }
            )

            val passReport = runner.runChecks(project, scope = "all")
            assertEquals(VerificationStatus.PASSED, passReport.overallStatus)
            assertEquals(3, passReport.passedCount)
            assertEquals(0, passReport.failedCount)

            // Inject a real preview runtime error and verify run_checks catches it
            previewStore.append(project.id, "[ERROR] Uncaught TypeError: Cannot read properties of null")
            val failReport = runner.runChecks(project, scope = "all")
            assertEquals(VerificationStatus.FAILED, failReport.overallStatus)
            assertEquals(1, failReport.failedCount)
            assertTrue(failReport.errorLines.any { it.contains("Uncaught TypeError") })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun runChecks_kotlinProjectReturnsCannotVerifyOnDeviceNeverFakesPass() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = Files.createTempDirectory("verify_kt_").toFile()
        try {
            File(root, "Main.kt").writeText("fun main() { println(\"hello\") }")
            val project = newLocalProject(root, "Kotlin")
            val fs = WorkspaceFileSystem(context)
            val terminal = TerminalEngine(context, null)
            val runner = VerificationRunner(fs, terminal)

            val report = runner.runChecks(project, scope = "changed", changedFiles = listOf("Main.kt"))
            assertEquals(VerificationStatus.NOT_VERIFIED, report.overallStatus)
            assertEquals(0, report.passedCount)
            assertTrue(report.reason.contains("cannot verify on device", ignoreCase = true))

            val finalLine = report.toFinalStatusLine()
            assertTrue(finalLine.startsWith("Not verified ("))
            assertTrue(finalLine.contains("cannot verify on device", ignoreCase = true))

            val badge = VerificationRunner.parseVerificationBadge(finalLine)
            assertNotNull(badge)
            assertEquals(VerificationStatus.NOT_VERIFIED, badge!!.status)
            assertEquals("Not verified", badge.label)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun enforceFinalVerificationLine_overridesDishonestModelClaimAndParsesBadge() {
        val failedReport = VerificationReport(
            scope = "changed",
            overallStatus = VerificationStatus.FAILED,
            checks = listOf(
                VerificationCheckEntry(
                    name = "static_verifier",
                    status = VerificationStatus.FAILED,
                    summary = "1 issue",
                    errorLines = listOf("JSON syntax error in config.json")
                )
            ),
            passedCount = 0,
            failedCount = 1,
            notVerifiedCount = 0,
            errorLines = listOf("[static_verifier] JSON syntax error in config.json"),
            reason = "1 check failed"
        )

        val enforced = VerificationRunner.enforceFinalVerificationLine(
            rawAssistantText = "All done!\nVerified: Passed 5 checks.",
            report = failedReport,
            repairAttemptsUsed = 3,
            anyFilesModified = true
        )
        assertFalse(enforced.contains("Verified: Passed 5 checks"))
        assertTrue(enforced.contains("Not verified (checks failed after 3 repair attempts):"))

        val badge = VerificationRunner.parseVerificationBadge(enforced)
        assertNotNull(badge)
        assertEquals(VerificationStatus.FAILED, badge!!.status)
        assertEquals("Failed", badge.label)

        val passedReport = VerificationReport(
            scope = "changed",
            overallStatus = VerificationStatus.PASSED,
            checks = listOf(
                VerificationCheckEntry("static_verifier", VerificationStatus.PASSED, "ok"),
                VerificationCheckEntry("js_syntax", VerificationStatus.PASSED, "ok")
            ),
            passedCount = 2,
            failedCount = 0,
            notVerifiedCount = 0,
            errorLines = emptyList(),
            reason = "Passed 2 checks"
        )
        val enforcedPass = VerificationRunner.enforceFinalVerificationLine(
            rawAssistantText = "Updated app.js.",
            report = passedReport,
            anyFilesModified = true
        )
        assertTrue(enforcedPass.contains("Verified: Passed 2 checks (static_verifier, js_syntax)."))
        val passBadge = VerificationRunner.parseVerificationBadge(enforcedPass)
        assertNotNull(passBadge)
        assertEquals(VerificationStatus.PASSED, passBadge!!.status)
        assertEquals("Passed 2 checks", passBadge.label)
    }

    @Test
    fun completionGate_blocksBrokenJsonAndLoopsUntilAgentRepairsIt() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, CodePilotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val workspaceDir = Files.createTempDirectory("gate_repair_ws_").toFile()
        val scratchDir = Files.createTempDirectory("gate_repair_scratch_").toFile()
        try {
            File(workspaceDir, "config.json").writeText("""{"port": 3000}""")
            val project = newLocalProject(workspaceDir, "Web")
            db.projectDao().upsert(project)

            val store = SecretStore(InMemoryRawStorage(), SoftwareKeyProvider())
            val vault = KeystoreVault(store).apply { storeSecret("key_gate", "sk-gate-test") }
            val pool = ApiKeyPoolManager(vault)
            db.providerDao().upsert(
                ProviderConfigEntity(
                    id = "prov_gate",
                    name = "Mock OpenAI",
                    providerType = ProviderType.OPENAI_COMPATIBLE.id,
                    baseUrl = "https://api.example.test",
                    endpointPath = "/v1/chat/completions",
                    modelId = "gpt-test",
                    authType = "BEARER",
                    keyAlias = "key_gate",
                    priorityOrder = 0,
                    isEnabled = true,
                    supportsTools = true
                )
            )

            val stepCounter = AtomicInteger(0)
            val mockHttp = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    val n = stepCounter.incrementAndGet()
                    val bodyJson = when (n) {
                        1 -> openAiToolCallResponse(
                            id = "call_1",
                            name = "write_file",
                            args = JSONObject().put("path", "config.json").put("content", """{"port": 8080,}""").toString()
                        )
                        2 -> openAiTextResponse("Updated config.json. Verified: looks fine.")
                        3 -> openAiToolCallResponse(
                            id = "call_2",
                            name = "write_file",
                            args = JSONObject().put("path", "config.json").put("content", """{"port": 8080}""").toString()
                        )
                        else -> openAiTextResponse("Fixed trailing comma in config.json.")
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
                id = "sess_gate_1",
                projectId = project.id,
                title = "Gate Test",
                agentId = "agent_gate",
                approvalMode = ApprovalMode.FULL_ACCESS.name,
                reasoningEffort = "AUTO"
            )
            db.agentSessionDao().upsertSession(session)

            val agent = CustomAgentEntity(
                id = "agent_gate",
                name = "Coder",
                roleType = "DEVELOPER",
                description = "Test coding agent",
                systemInstructions = "Fix files.",
                allowedToolsCsv = "read_file,write_file,patch_file,run_checks"
            )
            val prefs = AppPreferences(
                approvalMode = ApprovalMode.FULL_ACCESS,
                allowAllPermissions = true,
                autoCheckpointBeforeEdits = false,
                autoVerifyEdits = true,
                permissions = GranularPermissions(allowTerminal = true)
            )

            val outcome = engine.runUserPrompt(
                project = project,
                session = session,
                agent = agent,
                userPrompt = "Change port to 8080 in config.json",
                prefs = prefs
            )

            assertTrue(outcome.succeeded)
            assertEquals(4, stepCounter.get()) // Blocked premature stop at step 2 -> repaired at step 3 -> finished at step 4
            assertEquals(VerificationStatus.PASSED, outcome.verificationReport?.overallStatus)
            assertTrue(outcome.finalAssistantText.contains("Verified: Passed 1 check (static_verifier)."))
            assertEquals("""{"port": 8080}""", File(workspaceDir, "config.json").readText().trim())
        } finally {
            db.close()
            workspaceDir.deleteRecursively()
            scratchDir.deleteRecursively()
        }
    }

    @Test
    fun completionGate_stopsHonestlyAfterMaxThreeRepairAttempts() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, CodePilotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val workspaceDir = Files.createTempDirectory("gate_max3_ws_").toFile()
        val scratchDir = Files.createTempDirectory("gate_max3_scratch_").toFile()
        try {
            File(workspaceDir, "config.json").writeText("""{"port": 3000}""")
            val project = newLocalProject(workspaceDir, "Web")
            db.projectDao().upsert(project)

            val store = SecretStore(InMemoryRawStorage(), SoftwareKeyProvider())
            val vault = KeystoreVault(store).apply { storeSecret("key_gate2", "sk-gate-test2") }
            val pool = ApiKeyPoolManager(vault)
            db.providerDao().upsert(
                ProviderConfigEntity(
                    id = "prov_gate2",
                    name = "Mock OpenAI",
                    providerType = ProviderType.OPENAI_COMPATIBLE.id,
                    baseUrl = "https://api.example.test",
                    endpointPath = "/v1/chat/completions",
                    modelId = "gpt-test",
                    authType = "BEARER",
                    keyAlias = "key_gate2",
                    priorityOrder = 0,
                    isEnabled = true,
                    supportsTools = true
                )
            )

            val stepCounter = AtomicInteger(0)
            val mockHttp = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    val n = stepCounter.incrementAndGet()
                    val bodyJson = if (n == 1) {
                        openAiToolCallResponse(
                            id = "call_bad",
                            name = "write_file",
                            args = JSONObject().put("path", "config.json").put("content", """{"broken": }""").toString()
                        )
                    } else {
                        // Stubbornly refuses to fix and tries to claim Verified
                        openAiTextResponse("Done! Verified: all checks passed.")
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
                id = "sess_gate_2",
                projectId = project.id,
                title = "Gate Max 3 Test",
                agentId = "agent_gate2",
                approvalMode = ApprovalMode.FULL_ACCESS.name,
                reasoningEffort = "AUTO"
            )
            db.agentSessionDao().upsertSession(session)

            val agent = CustomAgentEntity(
                id = "agent_gate2",
                name = "Coder",
                roleType = "DEVELOPER",
                description = "Test coding agent",
                systemInstructions = "Fix files.",
                allowedToolsCsv = "read_file,write_file,patch_file,run_checks"
            )
            val prefs = AppPreferences(
                approvalMode = ApprovalMode.FULL_ACCESS,
                allowAllPermissions = true,
                autoCheckpointBeforeEdits = false,
                autoVerifyEdits = true
            )

            val outcome = engine.runUserPrompt(
                project = project,
                session = session,
                agent = agent,
                userPrompt = "Update config.json",
                prefs = prefs
            )

            // Step 1 write broken -> Step 2 (repair 1) -> Step 3 (repair 2) -> Step 4 (repair 3) -> Step 5 stops honestly
            assertEquals(5, stepCounter.get())
            assertEquals(VerificationStatus.FAILED, outcome.verificationReport?.overallStatus)
            assertFalse(outcome.finalAssistantText.contains("Verified: all checks passed"))
            assertTrue(outcome.finalAssistantText.contains("Not verified (checks failed after 3 repair attempts):"))
            val badge = VerificationRunner.parseVerificationBadge(outcome.finalAssistantText)
            assertEquals(VerificationStatus.FAILED, badge?.status)
            assertEquals("Failed", badge?.label)
        } finally {
            db.close()
            workspaceDir.deleteRecursively()
            scratchDir.deleteRecursively()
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
            .put("usage", JSONObject().put("prompt_tokens", 100).put("completion_tokens", 30).put("total_tokens", 130))
            .toString()

    private fun openAiTextResponse(text: String): String =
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
            .put("usage", JSONObject().put("prompt_tokens", 100).put("completion_tokens", 20).put("total_tokens", 120))
            .toString()
}
