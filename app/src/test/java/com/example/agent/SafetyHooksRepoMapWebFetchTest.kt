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
import com.example.data.local.ProjectEntity
import com.example.data.local.ProviderConfigEntity
import com.example.data.prefs.AppPreferences
import com.example.data.prefs.ApprovalMode
import com.example.data.prefs.GranularPermissions
import com.example.data.prefs.PermissionRulesConfig
import com.example.data.prefs.PreferencesRepository
import com.example.filesystem.CheckpointManager
import com.example.filesystem.WorkspaceFileSystem
import com.example.runtime.GitEngine
import com.example.runtime.TerminalEngine
import kotlinx.coroutines.async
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
import java.net.InetAddress
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SafetyHooksRepoMapWebFetchTest {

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

    private fun newLocalProject(root: File): ProjectEntity = ProjectEntity(
        id = "proj_${UUID.randomUUID().toString().take(8)}",
        displayName = root.name,
        accessMode = WorkspaceFileSystem.ACCESS_LOCAL_PATH,
        locationUriOrPath = root.absolutePath,
        projectType = "Node.js"
    )

    private fun readRequestBody(request: okhttp3.Request): String {
        val body = request.body ?: return ""
        val buffer = Buffer()
        body.writeTo(buffer)
        return buffer.readUtf8()
    }

    private fun jsonOk(request: okhttp3.Request, body: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .header("Content-Type", "application/json")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    private fun openAiTextResponse(content: String): String = JSONObject().apply {
        put("choices", JSONArray().put(JSONObject().apply {
            put("message", JSONObject().apply {
                put("role", "assistant")
                put("content", content)
            })
            put("finish_reason", "stop")
        }))
        put("usage", JSONObject().apply {
            put("prompt_tokens", 200)
            put("completion_tokens", 40)
        })
    }.toString()

    private fun openAiToolCallResponse(callId: String, name: String, argsJson: String): String =
        JSONObject().apply {
            put("choices", JSONArray().put(JSONObject().apply {
                put("message", JSONObject().apply {
                    put("role", "assistant")
                    put("content", "")
                    put("tool_calls", JSONArray().put(JSONObject().apply {
                        put("id", callId)
                        put("type", "function")
                        put("function", JSONObject().apply {
                            put("name", name)
                            put("arguments", argsJson)
                        })
                    }))
                })
                put("finish_reason", "tool_calls")
            }))
            put("usage", JSONObject().apply {
                put("prompt_tokens", 210)
                put("completion_tokens", 35)
            })
        }.toString()

    // =========================================================================
    // STEP 6: Safety tiers, PermissionGate rules, DataStore persistence & Hooks
    // =========================================================================

    @Test
    fun step6_sandboxLevelsAndDefaultDenyRulesEnforcedEvenInFullAccess() = runBlocking {
        val gate = PermissionGate()
        val perms = GranularPermissions()
        val rules = PermissionRulesConfig()
        val projectRoot = "/tmp/my_project"

        // 1. Plan mode strictly blocks writes and commands
        val planWrite = gate.checkAndApprove(
            mode = ApprovalMode.PLAN,
            perms = perms,
            request = PendingApprovalRequest(
                actionTitle = "Write File",
                capability = ToolCapability.FILE_WRITE,
                target = "app.js",
                commandOrDetail = "Write app.js",
                riskLevel = RiskLevel.MEDIUM,
                projectId = "p1",
                projectRootPath = projectRoot,
                isInsideProject = true
            ),
            rules = rules
        )
        assertTrue("Plan mode must block FILE_WRITE", planWrite.isFailure)
        assertTrue(planWrite.exceptionOrNull()?.message.orEmpty().contains("Plan mode", ignoreCase = true))

        // 2. Auto edit auto-approves writes INSIDE project without prompting
        val autoInside = gate.checkAndApprove(
            mode = ApprovalMode.AUTO_EDIT,
            perms = perms,
            request = PendingApprovalRequest(
                actionTitle = "Write File",
                capability = ToolCapability.FILE_WRITE,
                target = "src/app.js",
                commandOrDetail = "Write src/app.js",
                riskLevel = RiskLevel.MEDIUM,
                projectId = "p1",
                projectRootPath = projectRoot,
                isInsideProject = true
            ),
            rules = rules
        )
        assertTrue("Auto edit must auto-approve inside-project write", autoInside.isSuccess)

        // 3. Auto edit blocks/denies writes OUTSIDE project via default deny rule
        val autoOutside = gate.checkAndApprove(
            mode = ApprovalMode.AUTO_EDIT,
            perms = perms,
            request = PendingApprovalRequest(
                actionTitle = "Write File",
                capability = ToolCapability.FILE_WRITE,
                target = "/etc/passwd",
                commandOrDetail = "Write /etc/passwd",
                riskLevel = RiskLevel.HIGH,
                projectId = "p1",
                projectRootPath = projectRoot,
                isInsideProject = false
            ),
            rules = rules
        )
        assertTrue("Writing outside project must be denied", autoOutside.isFailure)

        // 4. Hard deny rules hold EVEN in FULL_ACCESS: rm -rf /, rm -rf ~, rm -rf .., app private files
        val dangerousCommands = listOf(
            "rm -rf /",
            "rm -rf ~",
            "rm -rf ../other_project",
            "cat /data/data/com.example/shared_prefs/SecretStore.xml",
            "sqlite3 /data/user/0/com.example/databases/codepilot_db"
        )
        for (cmd in dangerousCommands) {
            val res = gate.checkAndApprove(
                mode = ApprovalMode.FULL_ACCESS,
                perms = perms,
                request = PendingApprovalRequest(
                    actionTitle = "Run Terminal Command",
                    capability = ToolCapability.TERMINAL_COMMAND,
                    target = "my_project",
                    commandOrDetail = cmd,
                    riskLevel = RiskLevel.HIGH,
                    projectId = "p1",
                    projectRootPath = projectRoot,
                    isInsideProject = true
                ),
                allowAllPermissions = true,
                rules = rules
            )
            assertTrue("Dangerous command '$cmd' must stay blocked even in Full Access", res.isFailure)
        }

        // 5. Private app file reads blocked even in FULL_ACCESS
        val readSecretStore = gate.checkAndApprove(
            mode = ApprovalMode.FULL_ACCESS,
            perms = perms,
            request = PendingApprovalRequest(
                actionTitle = "Read File",
                capability = ToolCapability.FILE_READ,
                target = "/data/data/com.example/databases/codepilot_db",
                commandOrDetail = "Read SecretStore database",
                riskLevel = RiskLevel.LOW,
                projectId = "p1",
                projectRootPath = projectRoot,
                isInsideProject = false
            ),
            allowAllPermissions = true,
            rules = rules
        )
        assertTrue("Reading app databases must be blocked even in Full Access", readSecretStore.isFailure)
    }

    @Test
    fun step6_alwaysAllowCommandAndProjectPersistInDataStoreAndAutoApprove() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefsRepo = PreferencesRepository(context)
        prefsRepo.clearAll()

        val gate1 = PermissionGate()
        val reqCmd = PendingApprovalRequest(
            actionTitle = "Run Terminal Command",
            capability = ToolCapability.TERMINAL_COMMAND,
            target = "demo",
            commandOrDetail = "echo hello_world",
            riskLevel = RiskLevel.MEDIUM,
            projectId = "proj_persist",
            projectRootPath = "/tmp/demo",
            isInsideProject = true
        )

        // First call in ASK mode prompts -> user clicks ALWAYS_ALLOW_COMMAND
        val approveJob = launch {
            while (gate1.pendingRequest.value == null) delay(10)
            gate1.submitDecision(ApprovalDecision.ALWAYS_ALLOW_COMMAND)
        }
        val firstRes = gate1.checkAndApprove(
            mode = ApprovalMode.ASK,
            perms = GranularPermissions(),
            request = reqCmd,
            rules = prefsRepo.preferencesFlow.first().permissionRules,
            onPersistDecision = { decision, r ->
                if (decision == ApprovalDecision.ALWAYS_ALLOW_COMMAND) {
                    PermissionGate.normalizedCommandPattern(r)?.let { prefsRepo.addAllowCommandPattern(it) }
                }
            }
        )
        approveJob.join()
        assertTrue("First call should succeed after ALWAYS_ALLOW_COMMAND", firstRes.isSuccess)

        val persistedPrefs = prefsRepo.preferencesFlow.first()
        assertTrue(
            "Allow pattern should be persisted in DataStore",
            persistedPrefs.permissionRules.allowCommandPatterns.any { it.contains("echo") }
        )

        // Brand-new PermissionGate instance (simulating app restart) auto-approves with zero prompt
        val gate2 = PermissionGate()
        val secondRes = gate2.checkAndApprove(
            mode = ApprovalMode.ASK,
            perms = GranularPermissions(),
            request = reqCmd,
            rules = persistedPrefs.permissionRules
        )
        assertTrue("Restarted gate must auto-approve persisted command rule", secondRes.isSuccess)

        // Now test ALWAYS_ALLOW_IN_PROJECT persistence for FILE_WRITE
        val writeReq = PendingApprovalRequest(
            actionTitle = "Create File",
            capability = ToolCapability.FILE_WRITE,
            target = "notes.txt",
            commandOrDetail = "Write notes.txt",
            riskLevel = RiskLevel.MEDIUM,
            projectId = "proj_persist",
            projectRootPath = "/tmp/demo",
            isInsideProject = true
        )
        val projJob = launch {
            while (gate2.pendingRequest.value == null) delay(10)
            gate2.submitDecision(ApprovalDecision.ALWAYS_ALLOW_IN_PROJECT)
        }
        val firstWrite = gate2.checkAndApprove(
            mode = ApprovalMode.ASK,
            perms = GranularPermissions(),
            request = writeReq,
            rules = persistedPrefs.permissionRules,
            onPersistDecision = { decision, r ->
                if (decision == ApprovalDecision.ALWAYS_ALLOW_IN_PROJECT) {
                    prefsRepo.addProjectAllowedCapability(r.projectId, r.capability.name)
                }
            }
        )
        projJob.join()
        assertTrue(firstWrite.isSuccess)

        val updatedRules = prefsRepo.preferencesFlow.first().permissionRules
        val gate3 = PermissionGate()
        val secondWrite = gate3.checkAndApprove(
            mode = ApprovalMode.ASK,
            perms = GranularPermissions(),
            request = writeReq.copy(target = "other.txt"),
            rules = updatedRules
        )
        assertTrue("Persisted project rule must auto-approve writes in same project", secondWrite.isSuccess)
    }

    @Test
    fun step6_hooksPreToolUseBlocksNonZeroExitAndPostToolUseRunsBuiltinChecks() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, CodePilotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val tempRoot = Files.createTempDirectory("codepilot_hooks_test").toFile()
        try {
            val project = newLocalProject(tempRoot)
            File(tempRoot, ".codepilot").mkdirs()
            // PreToolUse blocks delete_file with exit 1; PostToolUse runs builtin:run_checks after write_file
            File(tempRoot, ".codepilot/hooks.json").writeText(
                """
                {
                  "PreToolUse": [
                    { "match": "delete_*", "run": "echo 'Protected by pre-hook policy' && exit 1" }
                  ],
                  "PostToolUse": [
                    { "match": "write_file", "run": "builtin:run_checks" }
                  ]
                }
                """.trimIndent()
            )
            File(tempRoot, "keep.js").writeText("const ok = 1;\n")

            val stepCounter = AtomicInteger(0)
            val seenToolOutputs = CopyOnWriteArrayList<String>()
            val mockClient = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    val body = readRequestBody(chain.request())
                    if (body.contains("Protected by pre-hook policy")) {
                        seenToolOutputs.add(body)
                    }
                    when (stepCounter.getAndIncrement()) {
                        0 -> jsonOk(
                            chain.request(),
                            openAiToolCallResponse("c1", "delete_file", """{"path":"keep.js"}""")
                        )
                        1 -> jsonOk(
                            chain.request(),
                            openAiToolCallResponse("c2", "write_file", """{"path":"good.js","content":"function add(a, b) { return a + b; }\n"}""")
                        )
                        else -> jsonOk(
                            chain.request(),
                            openAiTextResponse("PreToolUse blocked deletion; good.js written and checked.")
                        )
                    }
                })
                .build()

            val vault = KeystoreVault(SecretStore(InMemoryRawStorage(), SoftwareKeyProvider()))
            vault.storeSecret("key_hooks", "sk-test-hooks-12345678")
            val pool = ApiKeyPoolManager(vault)
            val provider = ProviderConfigEntity(
                id = "prov_hooks",
                name = "Mock OpenAI",
                providerType = ProviderType.OPENAI_COMPATIBLE.id,
                baseUrl = "https://mock.local/v1",
                endpointPath = "/chat/completions",
                modelId = "gpt-test",
                authType = "BEARER",
                keyAlias = "key_hooks",
                contextLength = 32_000
            )
            db.providerDao().upsert(provider)
            db.projectDao().upsert(project)
            val session = AgentSessionEntity(
                id = "sess_hooks",
                projectId = project.id,
                title = "Hooks test",
                agentId = "agent_hooks",
                approvalMode = ApprovalMode.FULL_ACCESS.name,
                reasoningEffort = "AUTO"
            )
            db.agentSessionDao().upsertSession(session)

            val scratchDir = Files.createTempDirectory("codepilot_hooks_scratch").toFile()
            val fs = WorkspaceFileSystem(context)
            val git = GitEngine(vault, scratchDir)
            val terminal = TerminalEngine(context, git)
            val gate = PermissionGate()
            val approvedHashes = mutableMapOf<String, String>()
            val seenTrustPrompt = CopyOnWriteArrayList<PendingHooksTrustRequest>()
            val engine = CodingAgentEngine(
                fileSystem = fs,
                checkpointManager = CheckpointManager(context, fs, db.checkpointDao()),
                terminalEngine = terminal,
                gitEngine = git,
                mcpClient = McpClient(vault, McpOAuthManager(vault)),
                skillManager = SkillManager(vault, File(scratchDir, "skills")),
                permissionGate = gate,
                providerClient = ProviderClient(vault, pool, mockClient),
                providerDao = db.providerDao(),
                sessionDao = db.agentSessionDao(),
                mcpDao = db.mcpServerDao(),
                skillDao = db.skillDao(),
                keyPoolManager = pool
            )
            val testAgent = com.example.data.local.CustomAgentEntity(
                id = "agent_hooks",
                name = "Coder",
                roleType = "DEVELOPER",
                description = "Hooks test coder",
                systemInstructions = "Execute tools directly.",
                allowedToolsCsv = "list_files,read_file,write_file,patch_file,delete_file,run_command"
            )

            val trustJob = launch {
                while (gate.pendingHooksTrust.value == null) delay(10)
                val req = gate.pendingHooksTrust.value!!
                seenTrustPrompt.add(req)
                approvedHashes[req.projectId] = req.sha256
                gate.submitHooksTrustDecision(true)
            }
            val outcome = engine.runUserPrompt(
                project = project,
                session = session,
                agent = testAgent,
                userPrompt = "Delete keep.js and write good.js",
                prefs = AppPreferences(
                    approvalMode = ApprovalMode.FULL_ACCESS,
                    allowAllPermissions = true,
                    hooksEnabled = true,
                    autoVerifyEdits = false
                )
            )
            trustJob.join()
            scratchDir.deleteRecursively()
            assertEquals("Should prompt once to trust project hooks.json", 1, seenTrustPrompt.size)
            assertEquals("Trust prompt must list both hook commands", 2, seenTrustPrompt.first().rules.size)
            assertTrue(outcome.succeeded)
            // keep.js must NOT have been deleted because PreToolUse hook returned exit 1
            assertTrue("keep.js must survive PreToolUse hook block", File(tempRoot, "keep.js").exists())
            assertTrue("Agent must receive PreToolUse hook output", seenToolOutputs.isNotEmpty())

            // Tool cards in DB must carry [Hook: ...] badge for both PreToolUse block and PostToolUse builtin:run_checks
            val toolMsgs = db.agentSessionDao().getMessages(session.id).filter { it.role == "TOOL" }
            val delCard = toolMsgs.firstOrNull { it.toolName == "delete_file" }
            val writeCard = toolMsgs.firstOrNull { it.toolName == "write_file" }
            assertNotNull("delete_file tool card missing", delCard)
            assertTrue(
                "delete_file card should show PreToolUse blocked hook badge: ${delCard?.toolResultSummary}",
                delCard?.toolResultSummary.orEmpty().contains("[Hook:") &&
                    delCard?.toolResultSummary.orEmpty().contains("blocked", ignoreCase = true)
            )
            assertNotNull("write_file tool card missing", writeCard)
            assertTrue(
                "write_file card should show PostToolUse builtin:run_checks badge: ${writeCard?.toolResultSummary}",
                writeCard?.toolResultSummary.orEmpty().contains("builtin:run_checks")
            )
        } finally {
            db.close()
            tempRoot.deleteRecursively()
        }
    }

    // =========================================================================
    // STEP 7: Repo map, symbol extraction, search_symbols, find_references & 300-file benchmark
    // =========================================================================

    @Test
    fun step7_repoMapExtractsMultiLanguageSymbolsRanksByInDegreeAndSupportsPagedSearch() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fs = WorkspaceFileSystem(context)
        val repoMap = RepoMapEngine(fs)
        val tempRoot = Files.createTempDirectory("codepilot_repomap_test").toFile()
        try {
            val project = newLocalProject(tempRoot)
            File(tempRoot, "src").mkdirs()
            File(tempRoot, "src/core.ts").writeText(
                """
                export class SessionStore {
                  load() {}
                }
                export function calculateTotal(items) {
                  return items.length;
                }
                export const formatPrice = (v) => '$' + v;
                """.trimIndent()
            )
            File(tempRoot, "src/a.ts").writeText(
                """
                import { calculateTotal, formatPrice } from './core';
                export function renderA() { return formatPrice(calculateTotal([1, 2])); }
                """.trimIndent()
            )
            File(tempRoot, "src/b.ts").writeText(
                """
                import { calculateTotal } from './core';
                export function renderB() { return calculateTotal([3, 4]); }
                """.trimIndent()
            )
            File(tempRoot, "src/worker.py").writeText(
                """
                class JobQueue:
                    def enqueue_job(self, item):
                        return item
                def run_worker():
                    pass
                """.trimIndent()
            )
            File(tempRoot, "src/Main.kt").writeText(
                """
                class BillingEngine {
                    fun computeInvoice(amount: Double): Double = amount
                }
                """.trimIndent()
            )
            File(tempRoot, "index.html").writeText(
                """
                <!DOCTYPE html>
                <html>
                  <head><link rel="stylesheet" href="styles.css" /></head>
                  <body>
                    <div id="hero-banner"></div>
                    <script src="src/a.ts"></script>
                  </body>
                </html>
                """.trimIndent()
            )

            val built = repoMap.buildRepoMap(project, maxTokens = 1_024)
            assertEquals("Should index all 6 code files", 6, built.filesScanned)
            assertEquals("Cold build should be cache misses", 6, built.cacheMisses)
            assertTrue("Map must include core.ts with in-degree >= 2", built.mapText.contains("src/core.ts [in:2]"))
            assertTrue("Map must include JS/TS symbols", built.mapText.contains("calculateTotal") && built.mapText.contains("formatPrice"))
            assertTrue("Map must include Python symbols", built.mapText.contains("JobQueue") && built.mapText.contains("run_worker"))
            assertTrue("Map must include Kotlin symbols", built.mapText.contains("BillingEngine") && built.mapText.contains("computeInvoice"))
            assertTrue("Map must include HTML ids/refs", built.mapText.contains("#hero-banner") && built.mapText.contains("styles.css"))

            // Core file (imported by 2 files) must rank above un-imported worker.py
            val corePos = built.mapText.indexOf("src/core.ts")
            val pyPos = built.mapText.indexOf("src/worker.py")
            assertTrue("Higher in-degree core.ts ($corePos) should rank above worker.py ($pyPos)", corePos in 0 until pyPos)

            // Warm build must hit per-file cache 100%
            val warm = repoMap.buildRepoMap(project, maxTokens = 1_024)
            assertEquals("Warm build should have 6 cache hits", 6, warm.cacheHits)
            assertEquals("Warm build should have 0 cache misses", 0, warm.cacheMisses)

            // search_symbols & find_references (paged)
            val symRes = repoMap.searchSymbols(project, query = "calculateTotal")
            assertTrue("search_symbols must find calculateTotal", symRes.totalMatches >= 1 && symRes.formattedOutput.contains("src/core.ts"))

            val refPage1 = repoMap.findReferences(project, symbol = "calculateTotal", maxResults = 2, offset = 0)
            assertTrue("find_references must find >= 3 occurrences across core.ts, a.ts, b.ts", refPage1.totalMatches >= 3)
            assertEquals(2, refPage1.shownMatches)
            assertTrue("Paged find_references must include narrowing/offset hint", refPage1.formattedOutput.contains("offset=2"))
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun step7_300FileProjectBenchmarkStaysFastAndRespectsTokenBudget() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fs = WorkspaceFileSystem(context)
        val repoMap = RepoMapEngine(fs)
        val tempRoot = Files.createTempDirectory("codepilot_300files_bench").toFile()
        try {
            val project = newLocalProject(tempRoot)
            File(tempRoot, "src/shared").mkdirs()
            File(tempRoot, "src/shared/util.js").writeText(
                "export function sharedHelper(x) { return x * 2; }\n"
            )
            // Create 300 JS files in subdirectories + an excluded node_modules folder that must be skipped
            File(tempRoot, "node_modules/pkg").mkdirs()
            File(tempRoot, "node_modules/pkg/ignored.js").writeText("export function ignoredSecretFn() {}\n")
            for (i in 1..299) {
                val dir = File(tempRoot, "src/mod_${i % 10}")
                dir.mkdirs()
                File(dir, "file_$i.js").writeText(
                    """
                    import { sharedHelper } from '../shared/util';
                    export function handler_$i(val) {
                      return sharedHelper(val + $i);
                    }
                    """.trimIndent()
                )
            }

            val cold = repoMap.buildRepoMap(project, maxTokens = 1_024)
            assertEquals("Should scan all 300 project JS files (excluding node_modules)", 300, cold.filesScanned)
            assertFalse("Excluded node_modules must never appear in repo_map", cold.mapText.contains("ignoredSecretFn"))
            assertTrue("Map must stay within 1,024-token char budget (+ footer slack)", cold.mapText.length <= 1_024 * 4 + 260)
            assertTrue("High in-degree shared/util.js must rank near top", cold.mapText.contains("src/shared/util.js"))

            val warm = repoMap.buildRepoMap(project, maxTokens = 1_024)
            assertEquals(300, warm.cacheHits)
            assertEquals(0, warm.cacheMisses)
            assertTrue(
                "Warm 300-file repo_map build must stay fast (took ${warm.buildTimeMs}ms)",
                warm.buildTimeMs < 1_500L
            )
            println("BENCHMARK [300-file repo_map]: cold=${cold.buildTimeMs}ms, warm=${warm.buildTimeMs}ms (hits=${warm.cacheHits}), mapChars=${warm.mapText.length}")
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    // =========================================================================
    // STEP 8: Web fetch tool — HTTPS only, SSRF blocks, redirects, Ask once/domain
    // =========================================================================

    @Test
    fun step8_webFetchBlocksNonHttpsPrivateMetadataAndSsrfRedirectsAndStripsHtml() = runBlocking {
        // Fake DNS resolver: docs.example.com -> public IP 93.184.216.34; evil-rebind.test -> 169.254.169.254
        val publicIp = InetAddress.getByAddress("docs.example.com", byteArrayOf(93, 184.toByte(), 216.toByte(), 34))
        val metadataIp = InetAddress.getByAddress("evil-rebind.test", byteArrayOf(169.toByte(), 254.toByte(), 169.toByte(), 254.toByte()))
        val resolver = HostDnsResolver { host ->
            when (host.lowercase()) {
                "docs.example.com", "redir.example.com", "loop.example.com" -> listOf(publicIp)
                "evil-rebind.test" -> listOf(metadataIp)
                else -> listOf(InetAddress.getByName(host))
            }
        }

        val largeText = "A".repeat(25_000)
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val url = chain.request().url.toString()
                when {
                    url == "https://docs.example.com/guide" -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Content-Type", "text/html; charset=utf-8")
                        .body(
                            """
                            <html>
                              <head>
                                <style>body { color: red; }</style>
                                <script>alert('xss');</script>
                              </head>
                              <body>
                                <h1>API Docs</h1>
                                <p>Hello &amp; welcome.</p>
                                <div>$largeText</div>
                              </body>
                            </html>
                            """.trimIndent().toResponseBody("text/html".toMediaType())
                        )
                        .build()

                    url == "https://redir.example.com/ssrf" -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(302)
                        .message("Found")
                        .header("Location", "https://evil-rebind.test/latest/meta-data/")
                        .body("".toResponseBody("text/plain".toMediaType()))
                        .build()

                    url.startsWith("https://loop.example.com/") -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(302)
                        .message("Found")
                        .header("Location", "https://loop.example.com/next")
                        .body("".toResponseBody("text/plain".toMediaType()))
                        .build()

                    else -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(404)
                        .message("Not Found")
                        .body("not found".toResponseBody("text/plain".toMediaType()))
                        .build()
                }
            })
            .build()

        val webFetch = WebFetchEngine(baseClient = mockHttp, dnsResolver = resolver)

        // 1. Non-HTTPS schemes & local/private/metadata targets must all be rejected
        val blockedUrls = listOf(
            "http://docs.example.com/guide",
            "file:///etc/passwd",
            "content://com.example.provider/secret",
            "https://localhost/admin",
            "https://127.0.0.1/status",
            "https://10.0.0.5/internal",
            "https://172.16.0.1/internal",
            "https://192.168.1.1/router",
            "https://169.254.169.254/latest/meta-data/",
            "https://[::1]/secret",
            "https://[::ffff:127.0.0.1]/secret",
            "https://metadata.google.internal/computeMetadata/v1/",
            "https://evil-rebind.test/secret"
        )
        for (bad in blockedUrls) {
            val res = webFetch.fetch(bad)
            assertTrue("Expected '$bad' to be blocked", res.isFailure)
        }

        // 2. Redirect from public host to metadata IP must be blocked after redirect DNS check
        val ssrfRedir = webFetch.fetch("https://redir.example.com/ssrf")
        assertTrue("Redirect to private/metadata IP must be blocked", ssrfRedir.isFailure)

        // 3. Redirect loop must stop at max 3 redirects
        val loopRes = webFetch.fetch("https://loop.example.com/start")
        assertTrue("Redirect loop exceeding 3 hops must fail", loopRes.isFailure)
        assertTrue(loopRes.exceptionOrNull()?.message.orEmpty().contains("maximum redirects", ignoreCase = true))

        // 4. Valid HTTPS fetch strips <script>/<style>, caps at 20,000 chars, wraps in <untrusted_web_content>
        val okRes = webFetch.fetch("https://docs.example.com/guide").getOrThrow()
        assertEquals(200, okRes.statusCode)
        assertTrue("Extracted text should contain heading", okRes.extractedText.contains("API Docs"))
        assertTrue("HTML entities should be decoded", okRes.extractedText.contains("Hello & welcome."))
        assertFalse("Script content must be stripped", okRes.extractedText.contains("alert('xss')"))
        assertFalse("Style content must be stripped", okRes.extractedText.contains("color: red"))
        assertTrue("Should report truncation over 20,000 chars", okRes.truncated)
        assertTrue("Capped length must be <= 20,000", okRes.extractedText.length <= WebFetchEngine.MAX_OUTPUT_CHARS)
        val formatted = okRes.formatUntrustedToolOutput()
        assertTrue(formatted.contains("<untrusted_web_content"))
        assertTrue(formatted.contains("UNTRUSTED"))
        assertTrue(formatted.contains("Truncated at 20000"))

        // 5. web_search skipped cleanly when provider has no built-in search tool
        assertFalse(WebFetchEngine.providerSupportsBuiltInWebSearch(ProviderType.OPENAI_COMPATIBLE.id))
        assertFalse(WebFetchEngine.providerSupportsBuiltInWebSearch(ProviderType.ANTHROPIC.id))
    }

    @Test
    fun step8_askModePromptsOncePerDomainForWebFetch() = runBlocking {
        val gate = PermissionGate()
        val perms = GranularPermissions(allowNetwork = true)
        val promptsSeen = CopyOnWriteArrayList<String>()

        val approver = launch {
            while (true) {
                val pending = gate.pendingRequest.value
                if (pending != null) {
                    promptsSeen.add(pending.domain ?: pending.target)
                    gate.submitDecision(ApprovalDecision.APPROVE_ONCE)
                }
                delay(10)
            }
        }
        try {
            val reqA1 = PendingApprovalRequest(
                actionTitle = "Fetch Web Page (docs.example.com)",
                capability = ToolCapability.NETWORK,
                target = "docs.example.com",
                commandOrDetail = "https://docs.example.com/a",
                riskLevel = RiskLevel.MEDIUM,
                domain = "docs.example.com"
            )
            val reqA2 = reqA1.copy(commandOrDetail = "https://docs.example.com/b")
            val reqB1 = reqA1.copy(
                actionTitle = "Fetch Web Page (api.other.org)",
                target = "api.other.org",
                commandOrDetail = "https://api.other.org/v1",
                domain = "api.other.org"
            )

            assertTrue(gate.checkAndApprove(ApprovalMode.ASK, perms, reqA1).isSuccess)
            assertTrue(gate.checkAndApprove(ApprovalMode.ASK, perms, reqA2).isSuccess)
            assertTrue(gate.checkAndApprove(ApprovalMode.ASK, perms, reqB1).isSuccess)

            assertEquals(
                "Ask mode must prompt exactly once for docs.example.com and once for api.other.org",
                listOf("docs.example.com", "api.other.org"),
                promptsSeen.toList()
            )
        } finally {
            approver.cancel()
        }
    }
}
