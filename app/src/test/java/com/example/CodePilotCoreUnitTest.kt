package com.example

import com.example.agent.PendingApprovalRequest
import com.example.agent.PermissionGate
import com.example.agent.RiskLevel
import com.example.agent.SkillManager
import com.example.agent.ToolCapability
import com.example.ai.FallbackRouter
import com.example.ai.LlmMessage
import com.example.ai.LlmResponse
import com.example.ai.ProviderCallException
import com.example.ai.ProviderType
import com.example.ai.TaskRoutingCategory
import com.example.core.security.SecretRedactor
import com.example.data.local.ProviderConfigEntity
import com.example.data.prefs.ApprovalMode
import com.example.data.prefs.GranularPermissions
import com.example.data.prefs.ReasoningEffort
import com.example.data.prefs.SmartRoutingConfig
import com.example.editor.DiffEngine
import com.example.editor.DiffLineType
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CodePilotCoreUnitTest {

    @Test
    fun fallbackRouter_switchesOnRateLimitAndNotifies() = runTest {
        val primary = ProviderType.createPreset(ProviderType.ANTHROPIC, priority = 0, enabled = true)
        val backup = ProviderType.createPreset(ProviderType.OPENAI, priority = 1, enabled = true)

        val switches = mutableListOf<String>()
        val router = FallbackRouter { provider, _, _, _ ->
            if (provider.id == primary.id) {
                throw ProviderCallException.RateLimited("429 Too Many Requests")
            }
            LlmResponse("Recovered via OpenAI", emptyList(), provider.id, provider.name, provider.modelId, 42)
        }

        val candidates = router.selectOrderedCandidates(
            allProviders = listOf(primary, backup),
            routing = SmartRoutingConfig(autoRoutingEnabled = false, fallbackEnabled = true, codingProviderId = primary.id),
            category = TaskRoutingCategory.CODING
        )
        val result = router.invokeWithFallback(
            candidates = candidates,
            messages = listOf(LlmMessage("user", "Hello")),
            tools = emptyList(),
            reasoningEffort = com.example.data.prefs.ReasoningEffort.AUTO,
            onProviderSwitch = { switches.add("${it.fromProvider}->${it.toProvider}") }
        )

        assertEquals(backup.id, result.response.providerId)
        assertEquals(1, switches.size)
        assertEquals(1, result.fallbackEvents.size)
    }

    @Test
    fun fallbackRouter_doesNotSilentlySwitchOnInvalidCredentials() = runTest {
        val primary = ProviderType.createPreset(ProviderType.ANTHROPIC, priority = 0, enabled = true)
        val backup = ProviderType.createPreset(ProviderType.OPENAI, priority = 1, enabled = true)
        var backupCalled = false

        val router = FallbackRouter { provider, _, _, _ ->
            if (provider.id == primary.id) {
                throw ProviderCallException.InvalidCredentials("HTTP 401 Unauthorized")
            }
            backupCalled = true
            LlmResponse("Should not reach", emptyList(), provider.id, provider.name, provider.modelId, 0)
        }

        try {
            router.invokeWithFallback(
                candidates = listOf(primary, backup),
                messages = listOf(LlmMessage("user", "Hi")),
                tools = emptyList(),
                reasoningEffort = com.example.data.prefs.ReasoningEffort.AUTO
            )
            fail("Expected InvalidCredentials exception")
        } catch (_: ProviderCallException.InvalidCredentials) {
            assertFalse("Must never silently fall back on invalid credentials", backupCalled)
        }
    }

    @Test
    fun secretRedactor_redactsApiKeysAndTokens() {
        val raw = "Authorization: Bearer sk-ant-api03-1234567890abcdef and ?key=AIzaSyDummyKeyValue1234567890"
        val redacted = SecretRedactor.redact(raw)
        assertFalse(redacted.contains("sk-ant-"))
        assertFalse(redacted.contains("AIzaSyDummyKeyValue"))
        assertTrue(redacted.contains("[REDACTED]"))
    }

    @Test
    fun diffEngine_detectsAddedAndRemovedLines() {
        val oldText = "line1\nline2\nline3"
        val newText = "line1\nline2_updated\nline3\nline4"
        val diff = DiffEngine.computeUnifiedDiff(oldText, newText)
        assertEquals(1, diff.count { it.type == DiffLineType.REMOVED })
        assertEquals(2, diff.count { it.type == DiffLineType.ADDED })
    }

    @Test
    fun skillManager_validatesFrontmatterAndFlagsPassiveShellFences() {
        val sm = SkillManager()
        val md = """
            ---
            name: Build Hygiene
            description: Keep builds deterministic
            ---
            # Rules
            ```bash
            echo test
            ```
        """.trimIndent()
        val report = sm.validateSkillMarkdown(md)
        assertTrue(report.isValid)
        assertEquals("Build Hygiene", report.parsedName)
        assertTrue(report.notes.contains("never auto-executed", ignoreCase = true))
    }

    @Test
    fun permissionGate_classifiesDestructiveAndPackageCommands() {
        val gate = PermissionGate()
        val (pkgCap, pkgRisk) = gate.classifyShellCommand("npm install react")
        assertEquals(ToolCapability.PACKAGE_INSTALL, pkgCap)
        assertEquals(RiskLevel.HIGH, pkgRisk)

        val (rmCap, rmRisk) = gate.classifyShellCommand("rm -rf build/")
        assertEquals(ToolCapability.TERMINAL_COMMAND, rmCap)
        assertEquals(RiskLevel.HIGH, rmRisk)

        val (_, readRisk) = gate.classifyShellCommand("ls -la")
        assertEquals(RiskLevel.LOW, readRisk)
    }

    @Test
    fun skillManager_selectsSinglePrimarySkillAndIgnoresInternalDotSkills() {
        val sm = SkillManager()
        val paths = listOf(
            ".claude/skills/rea-tool-design/SKILL.md",
            ".claude/skills/rea-ci-tests-audit/SKILL.md",
            ".claude/skills/rea-changelog-update/SKILL.md",
            "skills/reverse-engineer-anything/SKILL.md"
        )
        val picked = sm.selectPrimarySkillPath(paths, repoName = "reverse-engineer-anything", filter = null)
        assertEquals("skills/reverse-engineer-anything/SKILL.md", picked)

        val withRoot = paths + "SKILL.md"
        val pickedRoot = sm.selectPrimarySkillPath(withRoot, repoName = "reverse-engineer-anything", filter = null)
        assertEquals("SKILL.md", pickedRoot)
    }

    @Test
    fun mcpOAuthManager_sanitizesMarkdownUrlsAndValidatesHttps() {
        val mdLink = "[https://mcp.canva.com/mcp](https://mcp.canva.com/mcp)"
        assertEquals(
            "https://mcp.canva.com/mcp",
            com.example.agent.McpOAuthManager.sanitizeEndpointUrl(mdLink)
        )
        assertEquals(
            "https://mcp.canva.com/mcp",
            com.example.agent.McpOAuthManager.sanitizeEndpointUrl(" <https://mcp.canva.com/mcp> ")
        )
        assertTrue(com.example.agent.McpOAuthManager.isAllowedOAuthUrl("https://mcp.canva.com/mcp"))
        assertTrue(com.example.agent.McpOAuthManager.isAllowedOAuthUrl("http://localhost:8787/mcp"))
        assertFalse(com.example.agent.McpOAuthManager.isAllowedOAuthUrl("http://insecure.example.com/oauth"))
        assertFalse(com.example.agent.McpOAuthManager.isAllowedOAuthUrl("javascript:alert(1)"))
    }

    @Test
    fun skillManager_blocksPathTraversalAndParsesGitHubRawCoords() {
        val sm = SkillManager()
        assertEquals("references/guide.md", sm.sanitizeRelativeSkillPath("./references/guide.md"))
        try {
            sm.sanitizeRelativeSkillPath("../../etc/passwd")
            fail("Expected IllegalArgumentException for path traversal")
        } catch (_: IllegalArgumentException) {
            // expected
        }
        val coords = sm.parseGitHubRawCoordinates(
            "https://raw.githubusercontent.com/owner/repo/main/.claude/skills/rea-tool-design/SKILL.md"
        )
        assertEquals("owner", coords?.owner)
        assertEquals("repo", coords?.repo)
        assertEquals("main", coords?.branch)
        assertEquals(".claude/skills/rea-tool-design", coords?.skillFolderPath)
    }

    @Test
    fun smartPatchEngine_handlesExactWhitespaceNormalizedAndAtomicMultiEdit() {
        val src = "fun greet() {\n    val x = 1\n    println(x)\n}\n"

        // Pass 1: exact
        val exact = com.example.agent.SmartPatchEngine.applyPatch(src, "val x = 1", "val x = 2")
        assertTrue(exact is com.example.agent.SmartPatchEngine.PatchResult.Applied)
        assertTrue((exact as com.example.agent.SmartPatchEngine.PatchResult.Applied).content.contains("val x = 2"))

        // Pass 3: whitespace-tolerant indentation match
        val fuzzy = com.example.agent.SmartPatchEngine.applyPatch(
            src,
            "  val x = 1\n  println(x)",
            "  val x = 42\n  println(x)"
        )
        assertTrue(fuzzy is com.example.agent.SmartPatchEngine.PatchResult.Applied)
        val fuzzyApplied = fuzzy as com.example.agent.SmartPatchEngine.PatchResult.Applied
        assertEquals("whitespace-normalized", fuzzyApplied.matchMode)
        assertTrue(fuzzyApplied.content.contains("    val x = 42"))

        // Atomic multi_edit success
        val multiOk = com.example.agent.SmartPatchEngine.applyMultiEdit(
            src,
            listOf("val x = 1" to "val x = 10", "println(x)" to "println(\"Value: \$x\")")
        )
        assertTrue(multiOk is com.example.agent.SmartPatchEngine.PatchResult.Applied)
        val multiText = (multiOk as com.example.agent.SmartPatchEngine.PatchResult.Applied).content
        assertTrue(multiText.contains("val x = 10") && multiText.contains("Value:"))

        // Atomic multi_edit rollback when second hunk fails
        val multiFail = com.example.agent.SmartPatchEngine.applyMultiEdit(
            src,
            listOf("val x = 1" to "val x = 99", "nonexistent_line()" to "replaced()")
        )
        assertTrue(multiFail is com.example.agent.SmartPatchEngine.PatchResult.Failed)
    }

    @Test
    fun workspaceStaticVerifier_detectsJsonXmlHtmlAndJsErrors() {
        // JSON error vs valid
        assertTrue(com.example.agent.WorkspaceStaticVerifier.verify("config.json", "{\"a\": 1,}").isNotEmpty())
        assertTrue(com.example.agent.WorkspaceStaticVerifier.verify("config.json", "{\"a\": 1}").isEmpty())

        // XML malformed vs valid
        assertTrue(com.example.agent.WorkspaceStaticVerifier.verify("layout.xml", "<root><child></root>").isNotEmpty())
        assertTrue(com.example.agent.WorkspaceStaticVerifier.verify("layout.xml", "<root><child/></root>").isEmpty())

        // HTML missing relative script & duplicate id
        val badHtml = "<html><body><div id=\"app\"></div><div id=\"app\"></div><script src=\"missing.js\"></script></body></html>"
        val htmlWarnings = com.example.agent.WorkspaceStaticVerifier.verify(
            "index.html",
            badHtml,
            workspaceFilePaths = setOf("index.html", "app.js")
        )
        assertTrue(htmlWarnings.any { it.contains("duplicate id", ignoreCase = true) })
        assertTrue(htmlWarnings.any { it.contains("missing.js") })

        // JS unbalanced braces vs valid JS with braces inside strings/comments/regex
        assertTrue(com.example.agent.WorkspaceStaticVerifier.verify("app.js", "function f() { const a = [1, 2; }").isNotEmpty())
        val trickyValidJs = """
            // comment with unmatched { ( [
            const s = "string with } ) ]";
            const t = `template ${'$'}{1 + 2} with {`;
            const re = /\)\]/g;
            function ok() { return [s, t, re]; }
        """.trimIndent()
        assertTrue(com.example.agent.WorkspaceStaticVerifier.verify("app.js", trickyValidJs).isEmpty())
    }

    @Test
    fun previewConsoleStore_isolatesProjectsAndCapsHistory() {
        val store = com.example.runtime.PreviewConsoleStore(maxEntriesPerProject = 3)
        store.append("p1", "[LOG] boot")
        store.append("p1", "[ERROR] ReferenceError: foo is not defined")
        store.append("p1", "[LOG] step 2")
        store.append("p1", "[LOG] step 3")
        store.append("p2", "[LOG] other project")

        assertEquals(3, store.getLogs("p1").size)
        assertEquals(1, store.getLogs("p2").size)
        val report = store.buildAgentReport("p1")
        assertTrue(report.contains("1 error(s)"))
        assertTrue(report.contains("ReferenceError"))
        store.clear("p1")
        assertTrue(store.getLogs("p1").isEmpty())
    }

    @Test
    fun mcpOAuth_validatesLoopbackAndHttpsUrlsSafely() {
        assertTrue(com.example.agent.McpOAuthManager.DEFAULT_LOOPBACK_REDIRECT_URI.startsWith("http://127.0.0.1:"))
        assertTrue(com.example.agent.McpOAuthManager.isAllowedOAuthUrl("https://mcp.canva.com/mcp"))
        assertTrue(com.example.agent.McpOAuthManager.isAllowedOAuthUrl("http://127.0.0.1:18923/oauth/callback"))
        assertTrue(com.example.agent.McpOAuthManager.isAllowedOAuthUrl("http://localhost:18923/oauth/callback"))
        assertFalse(com.example.agent.McpOAuthManager.isAllowedOAuthUrl("http://evil.example.com/oauth"))
        assertFalse(com.example.agent.McpOAuthManager.isAllowedOAuthUrl("javascript:alert(1)"))
    }

    @Test
    fun apiKeyPool_masksSecretsWithoutLeakingRawValues() {
        val masked = com.example.ai.ApiKeyPoolManager.maskRawKey("AIzaSyABCDEF1234567890XYZ")
        assertTrue(masked.startsWith("AIza"))
        assertTrue(masked.endsWith("0XYZ"))
        assertFalse(masked.contains("ABCDEF"))
        assertEquals("••••••••", com.example.ai.ApiKeyPoolManager.maskRawKey("short"))
    }

    @Test
    fun shellCommandParser_tokenizesChainsInlineEnvAndDetectsLocalServerUrls() {
        val tokens = com.example.runtime.ShellCommandParser.tokenize(
            "PORT=4000 node -e \"console.log('hi there')\" &"
        )
        assertEquals(listOf("PORT=4000", "node", "-e", "console.log('hi there')", "&"), tokens)

        val inv = com.example.runtime.ShellCommandParser.parseInvocation(
            "PORT=4000 NODE_ENV=development node server.js &"
        )
        assertEquals("node", inv.executable)
        assertEquals(listOf("server.js"), inv.args)
        assertEquals("4000", inv.inlineEnv["PORT"])
        assertEquals("development", inv.inlineEnv["NODE_ENV"])
        assertTrue(inv.runInBackground)

        val segments = com.example.runtime.ShellCommandParser.splitChainedCommands(
            "npm install && echo \"a && b\"; node -v"
        )
        assertEquals(3, segments.size)
        assertEquals("npm install", segments[0].rawCommand)
        assertEquals(com.example.runtime.ShellCommandParser.ChainOperator.AND, segments[1].operatorBefore)
        assertEquals(com.example.runtime.ShellCommandParser.ChainOperator.SEMICOLON, segments[2].operatorBefore)

        assertEquals(
            "http://127.0.0.1:3000/",
            com.example.runtime.ShellCommandParser.detectLocalServerUrl("Server listening on http://localhost:3000/")
        )
        assertEquals(
            "http://127.0.0.1:8000/",
            com.example.runtime.ShellCommandParser.detectLocalServerUrl("Serving HTTP on 0.0.0.0 port 8000")
        )
    }

    @Test
    fun npmPackageManager_parsesSpecsResolvesSemVerAndEncodesBase64() {
        assertEquals("lodash" to "^4.17.0", com.example.runtime.NpmPackageManager.splitPackageSpec("lodash@^4.17.0"))
        assertEquals("@types/node" to "20.11.0", com.example.runtime.NpmPackageManager.splitPackageSpec("@types/node@20.11.0"))
        assertEquals("@scope/pkg" to "latest", com.example.runtime.NpmPackageManager.splitPackageSpec("@scope/pkg"))

        val versions = listOf("1.0.0", "1.2.0", "1.2.5", "1.4.0", "2.0.0", "2.1.3-beta.1")
        val tags = mapOf("latest" to "2.0.0")
        assertEquals("1.4.0", com.example.runtime.NpmPackageManager.resolveSemVerFromList(versions, tags, "^1.2.0"))
        assertEquals("1.2.5", com.example.runtime.NpmPackageManager.resolveSemVerFromList(versions, tags, "~1.2.0"))
        assertEquals("2.0.0", com.example.runtime.NpmPackageManager.resolveSemVerFromList(versions, tags, "latest"))
        assertEquals("1.2.0", com.example.runtime.NpmPackageManager.resolveSemVerFromList(versions, tags, "1.2.0"))

        assertEquals("aGVsbG8=", com.example.runtime.NpmPackageManager.encodeBase64("hello".toByteArray()))
        assertEquals("YWJj", com.example.runtime.NpmPackageManager.encodeBase64("abc".toByteArray()))
    }

    @Test
    fun workspaceStaticVerifier_acceptsValidSvgWithAndWithoutDeclarationAndDoctype() {
        val plainSvg = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><circle cx="12" cy="12" r="10"/></svg>"""
        val declSvg = """<?xml version="1.0" encoding="UTF-8"?>
$plainSvg"""
        val doctypeSvg = """<!DOCTYPE svg PUBLIC "-//W3C//DTD SVG 1.1//EN" "http://www.w3.org/Graphics/SVG/1.1/DTD/svg11.dtd">$plainSvg"""
        val brokenSvg = """<svg><circle cx="12"></svg>"""

        assertTrue(com.example.agent.WorkspaceStaticVerifier.verify("logo.svg", plainSvg).isEmpty())
        assertTrue(com.example.agent.WorkspaceStaticVerifier.verify("logo-decl.svg", declSvg).isEmpty())
        assertTrue(com.example.agent.WorkspaceStaticVerifier.verify("logo-dt.svg", doctypeSvg).isEmpty())
        assertTrue(com.example.agent.WorkspaceStaticVerifier.verify("broken.svg", brokenSvg).isNotEmpty())
    }

    @Test
    fun previewVisualInspector_filtersWarningsFaviconAndExternalUrls() {
        assertTrue(com.example.runtime.PreviewVisualInspector.isBenignResourceUrl("http://127.0.0.1:8080/favicon.ico"))
        assertTrue(com.example.runtime.PreviewVisualInspector.isBenignResourceUrl("http://127.0.0.1:8080/app.js.map"))
        assertFalse(com.example.runtime.PreviewVisualInspector.isBenignResourceUrl("http://127.0.0.1:8080/app.js"))

        assertTrue(com.example.runtime.PreviewVisualInspector.isLocalLoopbackUrl("http://127.0.0.1:5173/styles.css"))
        assertTrue(com.example.runtime.PreviewVisualInspector.isLocalLoopbackUrl("http://localhost:8080/index.html"))
        assertFalse(com.example.runtime.PreviewVisualInspector.isLocalLoopbackUrl("https://cdn.tailwindcss.com"))

        assertFalse(com.example.runtime.PreviewVisualInspector.isBlockingConsoleMessage("WARNING", "cdn.tailwindcss.com should not be used in production"))
        assertFalse(com.example.runtime.PreviewVisualInspector.isBlockingConsoleMessage("ERROR", "Failed to load resource: /favicon.ico 404"))
        assertTrue(com.example.runtime.PreviewVisualInspector.isBlockingConsoleMessage("ERROR", "Uncaught ReferenceError: initApp is not defined"))
    }

    @Test
    fun agentLoopGuardConstants_areBoundedAgainstRunawayFixes() {
        assertTrue(com.example.agent.CodingAgentEngine.MAX_AGENT_STEPS in 20..40)
        assertTrue(com.example.agent.CodingAgentEngine.MAX_VISUAL_INSPECTIONS_PER_TURN <= 2)
        assertTrue(com.example.agent.CodingAgentEngine.MAX_STAGNANT_VERIFICATION_FAILS <= 3)
        assertTrue(com.example.agent.CodingAgentEngine.MAX_TOTAL_FAILED_VERIFICATIONS <= 5)
    }

    @Test
    fun jsxTsxTranspiler_preservesStringsAndImportAliasesWhileStrippingTypes() {
        val tsx = """
            import { Home as HomeIcon } from 'lucide-react';
            const label: string = "Sign in as Admin, or Guest";
            const shout = "Hello (world)!";
            const el = document.getElementById('root')! as HTMLElement;
            export function App() { return <div>{label} {shout}</div>; }
        """.trimIndent()

        val output = com.example.runtime.OnDeviceJsxTsxTranspiler.transpileModule(tsx, "App.tsx")
        assertTrue("Expected aliased import preserved, got:\n$output", output.contains("import { Home as HomeIcon } from 'lucide-react'"))
        assertTrue("Expected string with 'as' preserved, got:\n$output", output.contains("\"Sign in as Admin, or Guest\""))
        assertTrue("Expected string with ')!' preserved, got:\n$output", output.contains("\"Hello (world)!\""))
        assertFalse("Expected TS 'as HTMLElement' stripped, got:\n$output", output.contains("as HTMLElement"))
        assertFalse("Expected TS non-null '!' stripped, got:\n$output", output.contains("getElementById('root')!"))
    }

    @Test
    fun workspaceStaticVerifier_acceptsJsxApostrophesAndCatchesRealUnclosedStrings() {
        val validJsx = """
            export function Hero() {
              return (
                <section>
                  <p>Don't worry, let's build users' favorite '90s hits!</p>
                </section>
              );
            }
        """.trimIndent()
        val brokenJsx = """
            export function Broken() {
              const title = 'unclosed string;
              return <p>{title}</p>;
            }
        """.trimIndent()

        assertTrue(
            "Valid JSX apostrophes should not fail verification",
            com.example.agent.WorkspaceStaticVerifier.verify("Hero.tsx", validJsx).isEmpty()
        )
        assertTrue(
            "Real unclosed string in JSX must still be caught",
            com.example.agent.WorkspaceStaticVerifier.verify("Broken.tsx", brokenJsx).isNotEmpty()
        )
    }

    @Test
    fun permissionGate_denyPendingForProjectOnlyCancelsTargetProject() = kotlinx.coroutines.runBlocking {
        val gate = com.example.agent.PermissionGate()
        val job = launch {
            gate.checkAndApprove(
                mode = com.example.data.prefs.ApprovalMode.ASK,
                perms = com.example.data.prefs.GranularPermissions(),
                request = com.example.agent.PendingApprovalRequest(
                    actionTitle = "Run command",
                    capability = com.example.agent.ToolCapability.TERMINAL_COMMAND,
                    target = "echo hi",
                    commandOrDetail = "echo hi",
                    riskLevel = com.example.agent.RiskLevel.MEDIUM,
                    projectId = "proj-A"
                )
            )
        }
        // Wait briefly for pendingRequest to appear
        var waited = 0
        while (gate.pendingRequest.value == null && waited < 50) {
            kotlinx.coroutines.delay(10)
            waited++
        }
        assertEquals("proj-A", gate.pendingRequest.value?.projectId)

        // Cancelling a different project must NOT dismiss proj-A's dialog
        gate.denyPendingForProject("proj-B")
        kotlinx.coroutines.delay(20)
        assertEquals("proj-A", gate.pendingRequest.value?.projectId)

        // Cancelling proj-A MUST dismiss its pending dialog and unblock the coroutine
        gate.denyPendingForProject("proj-A")
        job.join()
        assertEquals(null, gate.pendingRequest.value)
    }

    @Test
    fun providerClient_detectsColabAndLocalContextLengthErrors() {
        val colabError =
            "the prompt is longer than the context length currently available to the model; " +
                "shorten the prompt, adjust the context length in settings, or use a model with a longer context length"
        assertTrue(com.example.ai.ProviderClient.isPayloadOrContextTooLargeMessage(colabError))
        assertTrue(com.example.ai.ProviderClient.isPayloadOrContextTooLargeMessage("exceeds the available context size (n_ctx=4096)"))
        assertTrue(com.example.ai.ProviderClient.isPayloadOrContextTooLargeMessage("Prompt length exceeds max_model_len"))
        assertFalse(com.example.ai.ProviderClient.isPayloadOrContextTooLargeMessage("Invalid API key provided"))
    }

    @Test
    fun codingAgent_identifiesSimpleConversationalPromptsVsCodingTasks() {
        assertTrue(
            com.example.agent.CodingAgentEngine.isSimpleConversationalPrompt(
                "Hi, how are you and which model are you?"
            )
        )
        assertTrue(
            com.example.agent.CodingAgentEngine.isSimpleConversationalPrompt(
                "Hello! What can you do?"
            )
        )
        assertFalse(
            com.example.agent.CodingAgentEngine.isSimpleConversationalPrompt(
                "Create an index.html landing page"
            )
        )
        assertFalse(
            com.example.agent.CodingAgentEngine.isSimpleConversationalPrompt(
                "Fix the bug in app.js"
            )
        )
        assertFalse(
            com.example.agent.CodingAgentEngine.isSimpleConversationalPrompt(
                "/skill help"
            )
        )
        assertFalse(
            com.example.agent.CodingAgentEngine.isSimpleConversationalPrompt(
                "@mcp test"
            )
        )
        assertFalse(
            com.example.agent.CodingAgentEngine.isSimpleConversationalPrompt(
                "Hi there",
                hasAttachedImages = true
            )
        )
    }

    @Test
    fun codingAgent_stripsVolatileWorkspaceContextDuringStepDown() {
        val msgs = mutableListOf(
            LlmMessage("system", "sys"),
            LlmMessage(
                "user",
                "Hi, how are you?\n\n<workspace_context>\nFiles:\n- index.html\n</workspace_context>"
            )
        )
        com.example.agent.CodingAgentEngine.stripVolatileWorkspaceContextFromMessages(msgs)
        assertEquals("Hi, how are you?", msgs[1].content)
    }

    @Test
    fun reconstructLlmHistory_prunesOrphanedToolCallsAfterCancelledRun() {
        val tc1 = com.example.ai.LlmToolCall("call_1", "read_file", "{\"path\":\"styles.css\"}")
        val tc2 = com.example.ai.LlmToolCall("call_2", "read_file", "{\"path\":\"app.js\"}")
        val fakeDeserializer: (String?) -> List<com.example.ai.LlmToolCall> = { key ->
            when (key) {
                "TWO_CALLS" -> listOf(tc1, tc2)
                "ONE_CALL" -> listOf(tc2)
                else -> emptyList()
            }
        }

        // Scenario 1: Partial completion before user hit Stop (call_1 answered, call_2 cancelled)
        val partialRows = listOf(
            com.example.data.local.AgentMessageEntity(
                id = "m1", sessionId = "s1", role = "USER", content = "Inspect the page", timestamp = 1L
            ),
            com.example.data.local.AgentMessageEntity(
                id = "m2", sessionId = "s1", role = "ASSISTANT", content = "Checking styles and app.js",
                toolCallsJson = "TWO_CALLS", timestamp = 2L
            ),
            com.example.data.local.AgentMessageEntity(
                id = "m3", sessionId = "s1", role = "TOOL", content = "body { overflow: hidden; }",
                toolName = "read_file", toolCallId = "call_1", timestamp = 3L
            ),
            com.example.data.local.AgentMessageEntity(
                id = "m4", sessionId = "s1", role = "USER", content = "Continue now", timestamp = 4L
            )
        )
        val restoredPartial = com.example.agent.CodingAgentEngine.reconstructLlmHistory(
            stored = partialRows,
            toolCallDeserializer = fakeDeserializer
        )
        assertEquals(4, restoredPartial.size)
        assertEquals(listOf("call_1"), restoredPartial[1].toolCalls.map { it.id })
        assertEquals("call_1", restoredPartial[2].toolCallId)
        assertEquals("Continue now", restoredPartial[3].content)

        // Scenario 2: Stopped before ANY tool completed (0 TOOL rows at tail of history)
        val zeroToolRows = listOf(
            com.example.data.local.AgentMessageEntity(
                id = "z1", sessionId = "s1", role = "USER", content = "Fix blank page", timestamp = 1L
            ),
            com.example.data.local.AgentMessageEntity(
                id = "z2", sessionId = "s1", role = "ASSISTANT", content = "Reading app.js now",
                toolCallsJson = "ONE_CALL", timestamp = 2L
            )
        )
        val restoredZero = com.example.agent.CodingAgentEngine.reconstructLlmHistory(
            stored = zeroToolRows,
            toolCallDeserializer = fakeDeserializer
        )
        assertEquals(2, restoredZero.size)
        assertTrue(restoredZero[1].toolCalls.isEmpty())
        assertEquals("Reading app.js now", restoredZero[1].content)

        // Scenario 3: Stopped with empty assistant text and 0 completed tools -> drop dangling assistant message
        val emptyAssistantRows = listOf(
            com.example.data.local.AgentMessageEntity(
                id = "e1", sessionId = "s1", role = "USER", content = "Fix blank page", timestamp = 1L
            ),
            com.example.data.local.AgentMessageEntity(
                id = "e2", sessionId = "s1", role = "ASSISTANT", content = "",
                toolCallsJson = "ONE_CALL", timestamp = 2L
            )
        )
        val restoredEmpty = com.example.agent.CodingAgentEngine.reconstructLlmHistory(
            stored = emptyAssistantRows,
            toolCallDeserializer = fakeDeserializer
        )
        assertEquals(1, restoredEmpty.size)
        assertEquals("user", restoredEmpty[0].role)
    }

    @Test
    fun fallbackRouter_doesNotSwitchProvidersAfterCoroutineCancellation() = runTest {
        val invokedProviders = mutableListOf<String>()
        val firstProvider = ProviderType.createPreset(ProviderType.ANTHROPIC, priority = 0, enabled = true)
        val secondProvider = ProviderType.createPreset(ProviderType.OPENAI, priority = 1, enabled = true)
        var jobRef: kotlinx.coroutines.Job? = null
        val router = FallbackRouter { provider, _, _, _ ->
            invokedProviders.add(provider.id)
            // Simulate user pressing Stop right as a network failure occurs on Primary
            jobRef?.cancel()
            throw ProviderCallException.NetworkFailure("Socket closed during stop")
        }

        var caughtCancellation = false
        val job = launch {
            try {
                router.invokeWithFallback(
                    candidates = listOf(firstProvider, secondProvider),
                    messages = listOf(LlmMessage(role = "user", content = "hello")),
                    tools = emptyList(),
                    reasoningEffort = ReasoningEffort.LOW
                )
            } catch (_: kotlinx.coroutines.CancellationException) {
                caughtCancellation = true
            }
        }
        jobRef = job
        job.join()

        assertTrue("Expected CancellationException to propagate", caughtCancellation)
        assertEquals(listOf(firstProvider.id), invokedProviders)
    }

    @Test
    fun permissionGate_denyPendingForProject_unblocksCancelledRun() = runTest {
        val gate = PermissionGate()
        val request = PendingApprovalRequest(
            actionTitle = "Run command",
            capability = ToolCapability.TERMINAL_COMMAND,
            target = "npm test",
            commandOrDetail = "npm test",
            riskLevel = RiskLevel.MEDIUM,
            projectId = "proj_stop_test"
        )
        val deferred = async {
            gate.checkAndApprove(
                mode = ApprovalMode.ASK,
                perms = GranularPermissions(),
                request = request,
                allowAllPermissions = false
            )
        }
        var waited = 0
        while (gate.pendingRequest.value == null && waited < 50) {
            delay(10)
            waited++
        }
        assertEquals("proj_stop_test", gate.pendingRequest.value?.projectId)
        gate.denyPendingForProject("proj_stop_test")
        val result = deferred.await()
        assertTrue(result.isFailure)
        assertEquals(null, gate.pendingRequest.value)
    }
}

