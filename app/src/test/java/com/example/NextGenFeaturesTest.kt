package com.example

import androidx.test.core.app.ApplicationProvider
import com.example.agent.CodingAgentEngine
import com.example.agent.RepoMapEngine
import com.example.ai.ProviderClient
import com.example.data.local.AgentMessageEntity
import com.example.data.local.ProjectEntity
import com.example.filesystem.WorkspaceFileSystem
import com.example.runtime.TerminalLine
import com.example.ui.screens.workspace.TurnChangedFile
import com.example.ui.screens.workspace.buildElementPickerScript
import com.example.ui.screens.workspace.deriveFollowUpSuggestions
import com.example.ui.screens.workspace.detectTerminalError
import com.example.ui.screens.workspace.extractTurnChangedFiles
import com.example.ui.screens.workspace.formatPickedElementPrompt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
class NextGenFeaturesTest {

    @Test
    fun busyServerClassifierMatches503QueueFullButNot402BalanceOr429RateLimit() {
        // Exact error from user's screenshot -> MUST retry same model with backoff before switching
        assertTrue(
            ProviderClient.isBusyOrOverloadedServer(
                "OpenAI Compatible upstream error (HTTP 503): The service is busy and the admission queue is full. Please retry shortly."
            )
        )
        assertTrue(ProviderClient.isBusyOrOverloadedServer("HTTP 529: Anthropic API is temporarily overloaded"))
        assertTrue(ProviderClient.isBusyOrOverloadedServer("HTTP 502 Bad Gateway: server busy"))

        // Quota / balance / auth / rate-limit errors -> MUST NOT wait, should switch immediately
        assertFalse(
            ProviderClient.isBusyOrOverloadedServer(
                "OpenAI Compatible limit/quota reached (HTTP 402): Insufficient USD or Diem balance to complete request."
            )
        )
        assertFalse(ProviderClient.isBusyOrOverloadedServer("HTTP 429: Rate limit exceeded for requests per minute"))
        assertFalse(ProviderClient.isBusyOrOverloadedServer("HTTP 401: Unauthorized invalid API key"))
        assertFalse(ProviderClient.isBusyOrOverloadedServer("HTTP 403: Forbidden access denied"))
    }

    @Test
    fun semanticSearchCodebaseRanksRelevantAuthModuleFirst() = runBlocking {
        val tempDir = Files.createTempDirectory("codepilot_sem_test").toFile()
        try {
            File(tempDir, "src/auth").mkdirs()
            File(tempDir, "src/ui").mkdirs()
            File(tempDir, "src/auth/tokenRefresher.ts").writeText(
                """
                export async function refreshAuthToken(sessionId: string) {
                    const token = await fetch('/api/refresh');
                    return token.json();
                }
                """.trimIndent()
            )
            File(tempDir, "src/ui/ThemeBanner.tsx").writeText(
                """
                export function ThemeBanner() {
                    return <div className="banner">Welcome to Dashboard</div>;
                }
                """.trimIndent()
            )
            File(tempDir, "src/ui/Button.tsx").writeText(
                """
                export const PrimaryButton = () => <button>Click</button>;
                """.trimIndent()
            )

            val fs = WorkspaceFileSystem(ApplicationProvider.getApplicationContext())
            val repoMap = RepoMapEngine(fs)
            val project = ProjectEntity(
                id = "proj_sem",
                displayName = "SemanticDemo",
                locationUriOrPath = tempDir.absolutePath,
                accessMode = WorkspaceFileSystem.ACCESS_APP_LOCAL
            )

            val tokens = RepoMapEngine.tokenizeSemanticQuery("where is refreshAuthToken handled?")
            assertTrue(tokens.contains("refresh"))
            assertTrue(tokens.contains("auth"))
            assertTrue(tokens.contains("token"))
            assertFalse(tokens.contains("where"))

            val res = repoMap.searchCodebase(project, "where is auth token refreshed?")
            assertTrue(res.shownMatches >= 1)
            val firstResultLine = res.formattedOutput.lines().first { it.startsWith("1. ") }
            assertTrue(
                "Expected tokenRefresher.ts to rank #1, got: $firstResultLine",
                firstResultLine.contains("src/auth/tokenRefresher.ts")
            )
            assertTrue(res.formattedOutput.contains("refreshAuthToken"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun webUiAssetPathClassifierMatchesFrontendFilesOnly() {
        assertTrue(CodingAgentEngine.isWebUiAssetPath("index.html"))
        assertTrue(CodingAgentEngine.isWebUiAssetPath("src/App.tsx"))
        assertTrue(CodingAgentEngine.isWebUiAssetPath("styles/main.css"))
        assertFalse(CodingAgentEngine.isWebUiAssetPath("app/MainActivity.kt"))
        assertFalse(CodingAgentEngine.isWebUiAssetPath("server/worker.py"))
    }

    @Test
    fun extractTurnChangedFilesAggregatesCurrentTurnDiffsOnly() {
        val msgs = listOf(
            AgentMessageEntity(id = "u1", sessionId = "s1", role = "USER", content = "Old prompt", timestamp = 1),
            AgentMessageEntity(
                id = "t1",
                sessionId = "s1",
                role = "TOOL",
                toolName = "write_file",
                toolArgsJson = """{"path":"old.js"}""",
                toolResultSummary = "Wrote old.js",
                diffPreview = "+console.log('old');",
                content = "ok",
                timestamp = 2
            ),
            AgentMessageEntity(id = "u2", sessionId = "s1", role = "USER", content = "New prompt", timestamp = 3),
            AgentMessageEntity(
                id = "t2",
                sessionId = "s1",
                role = "TOOL",
                toolName = "patch_file",
                toolArgsJson = """{"path":"src/App.tsx"}""",
                toolResultSummary = "Patched src/App.tsx",
                diffPreview = "--- a/src/App.tsx\n+++ b/src/App.tsx\n@@ -1,2 +1,3 @@\n-old\n+new1\n+new2",
                content = "ok",
                timestamp = 4
            ),
            AgentMessageEntity(
                id = "t3",
                sessionId = "s1",
                role = "TOOL",
                toolName = "multi_edit",
                toolArgsJson = """{"path":"src/App.tsx"}""",
                toolResultSummary = "Edited src/App.tsx",
                diffPreview = "+new3",
                content = "ok",
                timestamp = 5
            ),
            AgentMessageEntity(
                id = "t4",
                sessionId = "s1",
                role = "TOOL",
                toolName = "delete_file",
                toolArgsJson = """{"path":"src/unused.css"}""",
                toolResultSummary = "Deleted src/unused.css",
                diffPreview = "-body {}",
                content = "ok",
                timestamp = 6
            ),
            AgentMessageEntity(
                id = "t5",
                sessionId = "s1",
                role = "TOOL",
                toolName = "write_file",
                toolArgsJson = """{"path":"blocked.js"}""",
                toolResultSummary = "Denied",
                content = "denied",
                timestamp = 7
            )
        )

        val changed = extractTurnChangedFiles(msgs)
        assertEquals(2, changed.size)
        val appFile = changed.first { it.path == "src/App.tsx" }
        assertEquals(3, appFile.addedLines)
        assertEquals(1, appFile.removedLines)
        assertFalse(appFile.deleted)

        val deletedFile = changed.first { it.path == "src/unused.css" }
        assertTrue(deletedFile.deleted)
        assertEquals(1, deletedFile.removedLines)
    }

    @Test
    fun followUpSuggestionsAdaptToContext() {
        val assistantWeb = listOf(
            AgentMessageEntity(id = "a1", sessionId = "s1", role = "ASSISTANT", content = "Updated hero layout.", timestamp = 1)
        )
        val webSuggestions = deriveFollowUpSuggestions(
            assistantWeb,
            listOf(TurnChangedFile("index.html", 12, 2, "+<div>"))
        )
        assertTrue(webSuggestions.any { it.contains("preview", ignoreCase = true) })

        val assistantErr = listOf(
            AgentMessageEntity(id = "a2", sessionId = "s1", role = "ASSISTANT", content = "Build failed with 2 errors.", timestamp = 2)
        )
        val errSuggestions = deriveFollowUpSuggestions(assistantErr, emptyList())
        assertTrue(errSuggestions.any { it.contains("Fix", ignoreCase = true) })

        val userOnly = listOf(
            AgentMessageEntity(id = "u1", sessionId = "s1", role = "USER", content = "Hello", timestamp = 3)
        )
        assertTrue(deriveFollowUpSuggestions(userOnly, emptyList()).isEmpty())
    }

    @Test
    fun elementPickerAndTerminalErrorDetectorWorkCleanly() {
        val enableJs = buildElementPickerScript(true)
        assertTrue(enableJs.contains("CodePilotPicker.onElementPicked"))
        assertTrue(enableJs.contains("addEventListener('click'"))

        val disableJs = buildElementPickerScript(false)
        assertTrue(disableJs.contains("removeEventListener('click'"))

        val formatted = formatPickedElementPrompt(
            """{"tag":"button","id":"cta-btn","selector":"#cta-btn","text":"Start Free","width":180,"height":48,"fontSize":"16px","color":"rgb(255, 255, 255)","background":"rgb(245, 158, 11)"}"""
        )
        assertTrue(formatted.contains("#cta-btn"))
        assertTrue(formatted.contains("Start Free"))
        assertTrue(formatted.contains("180x48px"))

        assertFalse(detectTerminalError(listOf(TerminalLine("$ ls"), TerminalLine("index.html"))))
        assertFalse(detectTerminalError(listOf(TerminalLine("[Stopped by user]", isError = true))))
        assertTrue(detectTerminalError(listOf(TerminalLine("SyntaxError: Unexpected token '}'"))))
        assertTrue(detectTerminalError(listOf(TerminalLine("[exit code: 1]"))))
    }
}

