package com.example

import android.app.Service
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.example.agent.ApprovalDecision
import com.example.agent.HookEvent
import com.example.agent.HookRule
import com.example.agent.McpClient
import com.example.agent.McpOAuthManager
import com.example.agent.PendingApprovalRequest
import com.example.agent.PermissionGate
import com.example.agent.RiskLevel
import com.example.agent.RuleEvaluation
import com.example.agent.ToolCapability
import com.example.core.security.KeystoreVault
import com.example.core.security.SecretStore
import com.example.data.local.McpServerEntity
import com.example.data.local.ProjectEntity
import com.example.data.prefs.ApprovalMode
import com.example.data.prefs.GranularPermissions
import com.example.data.prefs.PermissionRulesConfig
import com.example.filesystem.ProjectTemplate
import com.example.filesystem.WorkspaceFileSystem
import com.example.runtime.AgentBackgroundService
import com.example.runtime.LivePreviewServer
import com.example.runtime.TerminalEngine
import com.example.ui.theme.AccentPalette
import com.example.ui.theme.resolveColorScheme
import com.example.ui.theme.resolveFlightDeckColors
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuditBugFixesTest {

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

    // =========================================================================
    // 1. LivePreviewServer: boundary confinement, HTML escaping, '+' decoding,
    //    no wildcard CORS, HEAD/405 support
    // =========================================================================

    @Test
    fun livePreviewServer_blocksSiblingPrefixBypassEscapes404AndPreservesPlus() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val parentDir = Files.createTempDirectory("codepilot_preview_parent").toFile()
        val projectDir = File(parentDir, "app").apply { mkdirs() }
        val siblingDir = File(parentDir, "app_secret").apply { mkdirs() }
        try {
            File(projectDir, "index.html").writeText("<h1>Hello</h1>")
            File(projectDir, "c++_guide.txt").writeText("C++ content OK")
            File(siblingDir, "leak.txt").writeText("TOP_SECRET")

            // Direct boundary check: sibling directory with matching prefix MUST fail confinement
            assertFalse(
                "Sibling directory prefix must be rejected",
                LivePreviewServer.isWithinRoot(File(siblingDir, "leak.txt"), projectDir)
            )
            assertTrue(
                "Child file inside root must be allowed",
                LivePreviewServer.isWithinRoot(File(projectDir, "index.html"), projectDir)
            )

            // '+' preservation
            assertEquals("/c++_guide.txt", LivePreviewServer.decodeUrlPath("/c++_guide.txt"))
            assertEquals("/a b+c.txt", LivePreviewServer.decodeUrlPath("/a%20b+c.txt"))

            // HTML escaping
            assertEquals(
                "&lt;script&gt;alert(&quot;x&quot;)&lt;/script&gt;",
                LivePreviewServer.escapeHtml("""<script>alert("x")</script>""")
            )

            // Live HTTP server verification
            val fs = WorkspaceFileSystem(context)
            val server = LivePreviewServer(fs)
            val project = ProjectEntity(
                id = "p_prev",
                displayName = "app",
                accessMode = WorkspaceFileSystem.ACCESS_LOCAL_PATH,
                locationUriOrPath = projectDir.absolutePath,
                projectType = "Web"
            )
            val state = server.start(project, "index.html").getOrThrow()
            try {
                val baseUrl = "http://127.0.0.1:${state.port}"

                // 1) Sibling traversal via raw socket/URL -> 403 Forbidden (not 200 TOP_SECRET)
                val traversalConn = (URL("$baseUrl/%2e%2e/app_secret/leak.txt").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 3000
                    readTimeout = 3000
                }
                assertEquals(403, traversalConn.responseCode)
                assertEquals(null, traversalConn.getHeaderField("Access-Control-Allow-Origin"))
                assertEquals("nosniff", traversalConn.getHeaderField("X-Content-Type-Options"))
                traversalConn.disconnect()

                // 2) '+' in filename -> 200 OK
                val plusConn = (URL("$baseUrl/c++_guide.txt").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 3000
                    readTimeout = 3000
                }
                assertEquals(200, plusConn.responseCode)
                assertEquals("C++ content OK", plusConn.inputStream.bufferedReader().readText())
                assertEquals(null, plusConn.getHeaderField("Access-Control-Allow-Origin"))
                plusConn.disconnect()

                // 3) 404 reflects escaped HTML, never raw <script>
                val xssConn = (URL("$baseUrl/%3Cscript%3Ealert(1)%3C/script%3E").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 3000
                    readTimeout = 3000
                }
                assertEquals(404, xssConn.responseCode)
                val errBody = xssConn.errorStream.bufferedReader().readText()
                assertFalse("404 must not contain unescaped <script>", errBody.contains("<script>"))
                assertTrue("404 must contain escaped &lt;script&gt;", errBody.contains("&lt;script&gt;"))
                xssConn.disconnect()

                // 4) HEAD returns 200 with empty body
                val headConn = (URL("$baseUrl/index.html").openConnection() as HttpURLConnection).apply {
                    requestMethod = "HEAD"
                    connectTimeout = 3000
                    readTimeout = 3000
                }
                assertEquals(200, headConn.responseCode)
                assertEquals("", headConn.inputStream.bufferedReader().readText())
                headConn.disconnect()

                // 5) POST returns 405 Method Not Allowed
                val postConn = (URL("$baseUrl/index.html").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 3000
                    readTimeout = 3000
                }
                assertEquals(405, postConn.responseCode)
                postConn.disconnect()
            } finally {
                server.stop()
            }
        } finally {
            parentDir.deleteRecursively()
        }
    }

    // =========================================================================
    // 2. AgentBackgroundService: START_NOT_STICKY, null intent, onTimeout, stopService
    // =========================================================================

    @Test
    fun agentBackgroundService_usesStartNotStickyHandlesNullAndTimeoutAndStopService() {
        val controller = Robolectric.buildService(AgentBackgroundService::class.java).create()
        val service = controller.get()

        // Null intent (OS restart) returns START_NOT_STICKY and stops self
        val nullResult = service.onStartCommand(null, 0, 1)
        assertEquals(Service.START_NOT_STICKY, nullResult)
        assertTrue(Shadows.shadowOf(service).isStoppedBySelf)

        // Normal start intent also returns START_NOT_STICKY (never zombie START_STICKY)
        val controller2 = Robolectric.buildService(AgentBackgroundService::class.java).create()
        val service2 = controller2.get()
        val startIntent = Intent(service2, AgentBackgroundService::class.java).apply {
            action = AgentBackgroundService.ACTION_START_OR_UPDATE
            putExtra(AgentBackgroundService.EXTRA_TITLE, "Working")
            putExtra(AgentBackgroundService.EXTRA_DETAIL, "Step 1")
        }
        val startResult = service2.onStartCommand(startIntent, 0, 2)
        assertEquals(Service.START_NOT_STICKY, startResult)

        // Android 15+ onTimeout stops self cleanly
        service2.onTimeout(2, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        assertTrue("onTimeout must stop the service", Shadows.shadowOf(service2).isStoppedBySelf)

        // Static stop(context) invokes stopService rather than startService
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val shadowApp = Shadows.shadowOf(app)
        shadowApp.clearStartedServices()
        AgentBackgroundService.stop(app)
        val stoppedIntent = shadowApp.nextStoppedService
        assertEquals(AgentBackgroundService::class.java.name, stoppedIntent?.component?.className)
        assertEquals(null, shadowApp.nextStartedService)
    }

    // =========================================================================
    // 3. PermissionGate: concurrent FIFO serialization, no false-positive project
    //    paths, and --recursive detection
    // =========================================================================

    @Test
    fun permissionGate_serializesConcurrentApprovalsWithoutDeadlock() = runBlocking {
        val gate = PermissionGate()
        val perms = GranularPermissions()
        val rules = PermissionRulesConfig()

        val req1 = PendingApprovalRequest(
            actionTitle = "Run Command 1",
            capability = ToolCapability.TERMINAL_COMMAND,
            target = "proj1",
            commandOrDetail = "echo one",
            riskLevel = RiskLevel.MEDIUM,
            projectId = "proj1",
            projectRootPath = "/tmp/proj1",
            isInsideProject = true
        )
        val req2 = PendingApprovalRequest(
            actionTitle = "Run Command 2",
            capability = ToolCapability.TERMINAL_COMMAND,
            target = "proj2",
            commandOrDetail = "echo two",
            riskLevel = RiskLevel.MEDIUM,
            projectId = "proj2",
            projectRootPath = "/tmp/proj2",
            isInsideProject = true
        )

        val d1 = async { gate.checkAndApprove(ApprovalMode.ASK, perms, req1, rules = rules) }
        val d2 = async { gate.checkAndApprove(ApprovalMode.ASK, perms, req2, rules = rules) }

        val responder = launch {
            withTimeout(5_000L) {
                var handled = 0
                val seenIds = mutableSetOf<String>()
                while (handled < 2) {
                    val pending = gate.pendingRequest.value
                    if (pending != null && seenIds.add(pending.id)) {
                        // Approve first, deny second so we verify each coroutine gets its exact answer
                        val decision = if (pending.projectId == "proj1") {
                            ApprovalDecision.APPROVE_ONCE
                        } else {
                            ApprovalDecision.DENY
                        }
                        gate.submitDecision(decision)
                        handled++
                    } else {
                        delay(10)
                    }
                }
            }
        }

        val (res1, res2) = withTimeout(5_000L) { d1.await() to d2.await() }
        responder.join()
        assertTrue("First concurrent request must be approved", res1.isSuccess)
        assertTrue("Second concurrent request must be denied cleanly without deadlock", res2.isFailure)
    }

    @Test
    fun permissionGate_serializesConcurrentHooksTrustWithoutDeadlock() = runBlocking {
        val gate = PermissionGate()
        val rules = listOf(HookRule(HookEvent.PRE_TOOL_USE, "write_file", "echo hi"))

        val h1 = async {
            gate.ensureProjectHooksTrusted("p1", "Proj 1", "hash1", rules, emptyMap())
        }
        val h2 = async {
            gate.ensureProjectHooksTrusted("p2", "Proj 2", "hash2", rules, emptyMap())
        }

        val responder = launch {
            withTimeout(5_000L) {
                var handled = 0
                val seen = mutableSetOf<String>()
                while (handled < 2) {
                    val req = gate.pendingHooksTrust.value
                    if (req != null && seen.add(req.id)) {
                        gate.submitHooksTrustDecision(req.projectId == "p1")
                        handled++
                    } else {
                        delay(10)
                    }
                }
            }
        }

        val (ok1, ok2) = withTimeout(5_000L) { h1.await() to h2.await() }
        responder.join()
        assertTrue(ok1)
        assertFalse(ok2)
    }

    @Test
    fun permissionGate_allowsNormalProjectDatabaseFilesAndBlocksPrivateFilesAndRmRecursive() {
        val rules = PermissionRulesConfig()
        val projectRoot = "/data/user/0/com.example/files/workspaces/my_app"

        // Normal user project files with words like databases / secretStore / datastore MUST NOT be blocked
        val benignProjectFiles = listOf(
            "src/databases/schema.sql",
            "src/utils/secretStore.ts",
            "app/datastore/cache.kt",
            "$projectRoot/src/databases/migrations.sql"
        )
        for (path in benignProjectFiles) {
            val eval = PermissionGate.evaluateRules(
                PendingApprovalRequest(
                    actionTitle = "Write File",
                    capability = ToolCapability.FILE_WRITE,
                    target = path,
                    commandOrDetail = "Write $path",
                    riskLevel = RiskLevel.MEDIUM,
                    projectId = "p1",
                    projectRootPath = projectRoot,
                    isInsideProject = true
                ),
                rules
            )
            assertFalse("Project file '$path' must NOT be falsely blocked (got $eval)", eval is RuleEvaluation.Denied)
        }

        // Real private app paths MUST stay strictly blocked
        val blockedRequests = listOf(
            PendingApprovalRequest(
                actionTitle = "Run Command",
                capability = ToolCapability.TERMINAL_COMMAND,
                target = "my_app",
                commandOrDetail = "cat ../shared_prefs/secretstore.xml",
                riskLevel = RiskLevel.HIGH,
                projectId = "p1",
                projectRootPath = projectRoot,
                isInsideProject = true
            ),
            PendingApprovalRequest(
                actionTitle = "Run Command",
                capability = ToolCapability.TERMINAL_COMMAND,
                target = "my_app",
                commandOrDetail = "sqlite3 /data/user/0/com.example/databases/codepilot_local.db",
                riskLevel = RiskLevel.HIGH,
                projectId = "p1",
                projectRootPath = projectRoot,
                isInsideProject = true
            ),
            PendingApprovalRequest(
                actionTitle = "Run Command",
                capability = ToolCapability.TERMINAL_COMMAND,
                target = "my_app",
                commandOrDetail = "cat \$HOME/databases/app.db",
                riskLevel = RiskLevel.HIGH,
                projectId = "p1",
                projectRootPath = projectRoot,
                isInsideProject = true
            )
        )
        for (req in blockedRequests) {
            val eval = PermissionGate.evaluateRules(req, rules)
            assertTrue("Private access '${req.commandOrDetail}' must be denied", eval is RuleEvaluation.Denied)
        }

        // Long option --recursive and chained rm outside project MUST be blocked
        val dangerousRms = listOf(
            "rm --recursive /",
            "rm -f --recursive ~",
            "rm --force --recursive /tmp/other",
            "echo ok && rm --recursive ../sibling",
            "/bin/rm --recursive --force /etc"
        )
        for (cmd in dangerousRms) {
            assertTrue(
                "Command '$cmd' must be detected as dangerous rm outside project",
                PermissionGate.isDangerousRmOutsideProject(cmd, projectRoot)
            )
        }

        // Inside-project rm -rf build/ stays allowed by isDangerousRmOutsideProject
        assertFalse(
            PermissionGate.isDangerousRmOutsideProject("rm --recursive build/", projectRoot)
        )
    }

    // =========================================================================
    // 4. TerminalEngine: timeout returns 124 and isolates concurrent commands
    // =========================================================================

    @Test
    fun terminalEngine_timeoutReturns124AndDoesNotKillConcurrentCommand() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = Files.createTempDirectory("codepilot_term_iso").toFile()
        try {
            val sh = if (File("/system/bin/sh").canExecute()) "/system/bin/sh" else "/bin/sh"
            val engine = TerminalEngine(context, shellBinary = sh)

            // Slow command times out at 300ms (exit 124) while concurrent command sleeps 500ms and succeeds
            val slowJob = async {
                engine.runCommandCapture(
                    command = "sleep 5",
                    workingDir = tempDir,
                    timeoutMs = 300L,
                    projectId = "proj_slow"
                )
            }
            val fastJob = async {
                engine.runCommandCapture(
                    command = "sleep 0.5 && echo concurrent_ok",
                    workingDir = tempDir,
                    timeoutMs = 5_000L,
                    projectId = "proj_fast"
                )
            }

            val slowRes = slowJob.await()
            val fastRes = fastJob.await()

            assertEquals("Timeout must return POSIX exit code 124", 124, slowRes.exitCode)
            assertTrue(slowRes.output.contains("Timed out", ignoreCase = true))
            assertEquals("Concurrent command must NOT be killed by slow timeout", 0, fastRes.exitCode)
            assertTrue("Concurrent command output must be preserved", fastRes.output.contains("concurrent_ok"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    // =========================================================================
    // 5. McpClient: quoted argument parsing + STDIO heavy stderr drain without deadlock
    // =========================================================================

    @Test
    fun mcpClient_parsesQuotedStdioArgsAndDrainsHeavyStderrWithoutDeadlock() = runBlocking {
        val tokens = McpClient.parseCommandLineTokens("""node "/my folder/mcp server.js" --label 'hello world' --flag=a\ b""")
        assertEquals(
            listOf("node", "/my folder/mcp server.js", "--label", "hello world", "--flag=a b"),
            tokens
        )

        // Verify real STDIO process emitting >80KB on stderr before writing JSON-RPC response does NOT deadlock
        val sh = File("/bin/sh").takeIf { it.canExecute() } ?: File("/system/bin/sh")
        if (sh.canExecute()) {
            val scriptFile = Files.createTempFile("mcp_stdio_test", ".sh").toFile()
            try {
                scriptFile.writeText(
                    """
                    #!/bin/sh
                    while IFS= read -r line; do
                      req_id=${'$'}(printf '%s' "${'$'}line" | sed -n 's/.*"id"[[:space:]]*:[[:space:]]*\([0-9][0-9]*\).*/\1/p')
                      case "${'$'}line" in
                        *notifications*initialized*)
                          continue
                          ;;
                        *initialize*)
                          echo '{"jsonrpc":"2.0","id":'${'$'}req_id',"result":{"protocolVersion":"2025-03-26","capabilities":{},"serverInfo":{"name":"mock","version":"1.0"}}}'
                          ;;
                        *tools*call*)
                          i=0
                          while [ "${'$'}i" -lt 1200 ]; do
                            echo "stderr_padding_line_0123456789_0123456789_0123456789_0123456789_0123456789" >&2
                            i=${'$'}((i + 1))
                          done
                          echo '{"jsonrpc":"2.0","id":'${'$'}req_id',"result":{"content":[{"type":"text","text":"stdio_ok"}]}}'
                          exit 0
                          ;;
                      esac
                    done
                    """.trimIndent() + "\n"
                )
                scriptFile.setExecutable(true)

                val vault = KeystoreVault(SecretStore(InMemoryRawStorage(), SoftwareKeyProvider()))
                val client = McpClient(vault, McpOAuthManager(vault))
                val server = McpServerEntity(
                    id = "mcp_stdio_1",
                    name = "Test STDIO",
                    transport = "STDIO",
                    endpointOrCommand = "${sh.absolutePath} \"${scriptFile.absolutePath}\""
                )

                val res = withTimeout(10_000L) {
                    client.callTool(server, "ping", "{}")
                }
                assertTrue("STDIO call with heavy stderr must succeed: ${res.exceptionOrNull()?.message}", res.isSuccess)
                assertEquals("stdio_ok", res.getOrThrow())
            } finally {
                scriptFile.delete()
            }
        }
    }

    // =========================================================================
    // 6. Feature polish: AccentPalette, FILE_DELETE gate enforcement, runnable templates
    // =========================================================================

    @Test
    fun accentPalette_producesDistinctDarkAndLightThemes() {
        val selectable = AccentPalette.selectableEntries
        assertEquals(4, selectable.size)

        val darkPrimaries = selectable.map { resolveFlightDeckColors(darkTheme = true, accentPalette = it).amber }.toSet()
        val lightPrimaries = selectable.map { resolveFlightDeckColors(darkTheme = false, accentPalette = it).amber }.toSet()
        val darkSchemes = selectable.map { resolveColorScheme(darkTheme = true, accentPalette = it).primary }.toSet()
        val lightSchemes = selectable.map { resolveColorScheme(darkTheme = false, accentPalette = it).primary }.toSet()

        assertEquals("Each dark accent palette must resolve to a distinct color", 4, darkPrimaries.size)
        assertEquals("Each light accent palette must resolve to a distinct color", 4, lightPrimaries.size)
        assertEquals("Each dark Material3 ColorScheme must have a distinct primary", 4, darkSchemes.size)
        assertEquals("Each light Material3 ColorScheme must have a distinct primary", 4, lightSchemes.size)

        // Legacy DYNAMIC preference falls back safely to CARBON_AMBER
        assertEquals(
            resolveFlightDeckColors(darkTheme = true, accentPalette = AccentPalette.CARBON_AMBER).amber,
            resolveFlightDeckColors(darkTheme = true, accentPalette = AccentPalette.DYNAMIC).amber
        )
    }

    @Test
    fun permissionGate_enforcesAllowFileDeleteToggle() = runBlocking {
        val gate = PermissionGate()
        val deleteReq = PendingApprovalRequest(
            actionTitle = "Delete File",
            capability = ToolCapability.FILE_DELETE,
            target = "temp.txt",
            commandOrDetail = "Delete temp.txt",
            riskLevel = RiskLevel.HIGH,
            projectId = "p1",
            projectRootPath = "/tmp/p1",
            isInsideProject = true
        )

        // When allowFileDelete = false, FILE_DELETE MUST be denied even in AUTO_EDIT mode
        val denied = gate.checkAndApprove(
            mode = ApprovalMode.AUTO_EDIT,
            perms = GranularPermissions(allowFileDelete = false),
            request = deleteReq,
            rules = PermissionRulesConfig()
        )
        assertTrue("FILE_DELETE must be denied when allowFileDelete = false", denied.isFailure)

        // Default GranularPermissions has allowFileDelete = true and asks/succeeds cleanly
        assertTrue(GranularPermissions().allowFileDelete)
        val allowJob = async {
            gate.checkAndApprove(
                mode = ApprovalMode.ASK,
                perms = GranularPermissions(),
                request = deleteReq,
                rules = PermissionRulesConfig()
            )
        }
        val responder = launch {
            withTimeout(3_000L) {
                while (gate.pendingRequest.value == null) delay(10)
                gate.submitDecision(ApprovalDecision.APPROVE_ONCE)
            }
        }
        val allowed = withTimeout(3_000L) { allowJob.await() }
        responder.join()
        assertTrue("FILE_DELETE must succeed when allowFileDelete = true and approved", allowed.isSuccess)
    }

    @Test
    fun projectTemplates_hidesNonRunnableKotlinLibAndKeepsRunnableTemplates() {
        val visible = ProjectTemplate.entries.filter { it.isRunnableOnDevice }
        assertFalse("KOTLIN_LIB must be hidden from on-device runnable templates", ProjectTemplate.KOTLIN_LIB in visible)
        assertEquals(
            setOf(
                ProjectTemplate.EMPTY,
                ProjectTemplate.WEB_STARTER,
                ProjectTemplate.NODE_API,
                ProjectTemplate.PYTHON_APP,
                ProjectTemplate.REACT_VITE
            ),
            visible.toSet()
        )
    }

    @Test
    fun permissionGate_packageInstallPromptsInAskAndAutoEditAndBlocksInPlan() = runBlocking {
        val gate = PermissionGate()
        val pkgReq = PendingApprovalRequest(
            actionTitle = "Install Package",
            capability = ToolCapability.PACKAGE_INSTALL,
            target = "app",
            commandOrDetail = "npm install lodash",
            riskLevel = RiskLevel.HIGH,
            projectId = "p1",
            projectRootPath = "/tmp/p1",
            isInsideProject = true
        )

        // Plan mode MUST still block package installs
        val planResult = gate.checkAndApprove(
            mode = ApprovalMode.PLAN,
            perms = GranularPermissions(),
            request = pkgReq,
            rules = PermissionRulesConfig()
        )
        assertTrue("Plan mode must block PACKAGE_INSTALL", planResult.isFailure)

        // Default GranularPermissions in AUTO_EDIT must prompt user (not silently hard-fail)
        val promptJob = async {
            gate.checkAndApprove(
                mode = ApprovalMode.AUTO_EDIT,
                perms = GranularPermissions(),
                request = pkgReq,
                rules = PermissionRulesConfig()
            )
        }
        val responder = launch {
            withTimeout(3_000L) {
                while (gate.pendingRequest.value == null) delay(10)
                gate.submitDecision(ApprovalDecision.APPROVE_ONCE)
            }
        }
        val approved = withTimeout(3_000L) { promptJob.await() }
        responder.join()
        assertTrue("PACKAGE_INSTALL should prompt and succeed when user approves", approved.isSuccess)
    }
}
