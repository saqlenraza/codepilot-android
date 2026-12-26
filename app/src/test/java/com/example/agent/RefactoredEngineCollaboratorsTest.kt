package com.example.agent

import com.example.ai.AnthropicAdapter
import com.example.ai.GeminiAdapter
import com.example.ai.LlmMessage
import com.example.ai.LlmToolCall
import com.example.ai.OpenAiCompatibleAdapter
import com.example.data.local.ProviderConfigEntity
import com.example.runtime.OnDeviceJsxTsxTranspiler
import com.example.ui.screens.workspace.isStrictLoopbackOrigin
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RefactoredEngineCollaboratorsTest {

    private val testProvider = ProviderConfigEntity(
        id = "p_test",
        name = "TestProvider",
        providerType = "OPENAI",
        baseUrl = "https://example.com/v1",
        endpointPath = "/chat/completions",
        modelId = "test-model",
        authType = "BEARER",
        keyAlias = "alias_test",
        isEnabled = true
    )

    @Test
    fun agentSystemPromptBuilder_classifiesAndStripsContext() {
        assertTrue(AgentSystemPromptBuilder.isSimpleConversationalPrompt("Hi, how are you?"))
        assertFalse(AgentSystemPromptBuilder.isSimpleConversationalPrompt("Fix bug in index.html"))
        assertFalse(AgentSystemPromptBuilder.isSimpleConversationalPrompt("Hi", hasAttachedImages = true))
        assertTrue(AgentSystemPromptBuilder.isActionableWorkPrompt("Build a todo app"))
        assertFalse(AgentSystemPromptBuilder.isActionableWorkPrompt("What is Kotlin?"))
        assertTrue(
            AgentSystemPromptBuilder.shouldNudgeContinuation(
                assistantText = "Here is the code:\n```js\nconsole.log(1)\n```",
                anyToolExecuted = false,
                anyFileModified = false
            )
        )

        val msgs = mutableListOf(
            LlmMessage(role = "user", content = "Hello <workspace_context>big map</workspace_context> friend")
        )
        AgentSystemPromptBuilder.stripVolatileWorkspaceContextFromMessages(msgs)
        assertEquals("Hello  friend".replace("  ", " "), msgs[0].content.replace(Regex("\\s+"), " "))
    }

    @Test
    fun agentToolRegistry_roundTripsToolCallsAndChecksWebAssets() {
        assertTrue(AgentToolRegistry.isWebUiAssetPath("src/App.tsx"))
        assertFalse(AgentToolRegistry.isWebUiAssetPath("src/main.py"))

        val calls = listOf(
            LlmToolCall(id = "c1", name = "write_file", argumentsJson = """{"path":"index.html"}""", thoughtSignature = "sig_abc")
        )
        val raw = AgentToolRegistry.serializeToolCalls(calls)
        assertNotNull(raw)
        val restored = AgentToolRegistry.deserializeToolCalls(raw)
        assertEquals(1, restored.size)
        assertEquals("c1", restored[0].id)
        assertEquals("write_file", restored[0].name)
        assertEquals("sig_abc", restored[0].thoughtSignature)
    }

    @Test
    fun agentVerificationLoop_matchesGlobsAndDetectsProbes() {
        assertTrue(AgentVerificationLoop.isRepetitiveNetworkProbe("""{"command":"curl https://example.com"}"""))
        assertFalse(AgentVerificationLoop.isRepetitiveNetworkProbe("""{"command":"python3 -m unittest"}"""))
        assertTrue(AgentVerificationLoop.shouldHaltVerificationLoop(2, 0))
        assertTrue(AgentVerificationLoop.shouldHaltVerificationLoop(0, 4))
        assertFalse(AgentVerificationLoop.shouldHaltVerificationLoop(1, 2))

        val regex = AgentVerificationLoop.globToRegex("src/**/*.kt")
        assertTrue(regex.matches("src/main/App.kt"))
        assertTrue(regex.matches("src/App.kt"))
        assertFalse(regex.matches("src/main/App.js"))
    }

    @Test
    fun officialMcpCatalog_containsUniqueHttpsServers() {
        val entries = OfficialMcpCatalog.entries
        assertTrue(entries.size >= 7)
        assertEquals(entries.size, entries.map { it.id }.toSet().size)
        entries.forEach { entry ->
            assertTrue("Expected https URL for ${entry.id}", entry.endpointUrl.startsWith("https://"))
            assertTrue(entry.authHint.label.isNotBlank())
        }
    }

    @Test
    fun openAiAdapter_parsesInlineToolCallAndCachedTokens() {
        val body = """
            {
              "choices": [{
                "finish_reason": "stop",
                "message": {
                  "content": "Calling tool.\n<tool_call>{\"name\":\"read_file\",\"arguments\":{\"path\":\"a.kt\"}}</tool_call>"
                }
              }],
              "usage": {
                "prompt_tokens": 100,
                "completion_tokens": 25,
                "total_tokens": 125,
                "prompt_tokens_details": { "cached_tokens": 60 }
              }
            }
        """.trimIndent()
        val resp = OpenAiCompatibleAdapter.parseJsonBody(testProvider, body)
        assertEquals("Calling tool.", resp.text)
        assertEquals(1, resp.toolCalls.size)
        assertEquals("read_file", resp.toolCalls[0].name)
        assertEquals(60, resp.cachedTokens)

        val cleaned = OpenAiCompatibleAdapter.sanitizeSchema(
            JSONObject("""{"${"$"}schema":"draft","properties":{}}""")
        )
        assertFalse(cleaned.has("\$schema"))
        assertEquals("object", cleaned.getString("type"))
    }

    @Test
    fun anthropicAdapter_parsesTextToolUseAndCacheRead() {
        val body = """
            {
              "content": [
                {"type": "text", "text": "Checking files."},
                {"type": "tool_use", "id": "tu_1", "name": "list_files", "input": {"path": "."}}
              ],
              "stop_reason": "tool_use",
              "usage": {
                "input_tokens": 40,
                "cache_read_input_tokens": 80,
                "output_tokens": 15
              }
            }
        """.trimIndent()
        val resp = AnthropicAdapter.parseJsonBody(testProvider, body)
        assertEquals("Checking files.", resp.text)
        assertEquals(1, resp.toolCalls.size)
        assertEquals("list_files", resp.toolCalls[0].name)
        assertEquals(80, resp.cachedTokens)
        assertEquals(120, resp.promptTokens)
    }

    @Test
    fun geminiAdapter_resolvesAnyOfNullableUnion() {
        val schema = JSONObject(
            """
            {
              "type": "object",
              "properties": {
                "count": {
                  "description": "Item count",
                  "anyOf": [{"type": "integer"}, {"type": "null"}]
                }
              }
            }
            """.trimIndent()
        )
        val clean = GeminiAdapter.sanitizeSchema(schema)
        val countProp = clean.getJSONObject("properties").getJSONObject("count")
        assertEquals("integer", countProp.getString("type"))
        assertTrue(countProp.getBoolean("nullable"))
        assertEquals("Item count", countProp.getString("description"))
    }

    @Test
    fun jsxTranspiler_handlesNestedGenericsOptionalChainingAndErrorOverlay() {
        val tsx = """
            import React, { useState } from 'react';
            interface User { name: string; }
            export function App() {
              const [users, setUsers] = useState<Record<string, User[]>>({});
              const label = users?.admin?.[0]?.name ?? 'Guest';
              return (
                <div
                  // multiline comment inside JSX props
                  className="card"
                >
                  <span>{label}</span>
                </div>
              );
            }
        """.trimIndent()

        val js = OnDeviceJsxTsxTranspiler.transpileModule(tsx, "App.tsx")
        assertFalse("Nested generic should be stripped: $js", js.contains("Record<string, User[]>"))
        assertTrue("Optional chaining must remain intact: $js", js.contains("users?.admin?.[0]?.name"))
        assertTrue("JSX should compile to React.createElement: $js", js.contains("React.createElement(\"div\""))

        val html = OnDeviceJsxTsxTranspiler.enhanceHtmlForModulePreview(
            "<html><head></head><body><script type=\"module\" src=\"/src/main.tsx\"></script></body></html>",
            java.io.File(".")
        )
        assertTrue(html.contains("__cpErrorOverlayInstalled"))
        assertTrue(html.contains("console.warn"))
    }

    @Test
    fun strictLoopbackOrigin_allowsExactMatchAndRejectsSpoofedOrigins() {
        assertTrue(isStrictLoopbackOrigin("http://127.0.0.1:4173/index.html", "http://127.0.0.1:4173/"))
        assertTrue(isStrictLoopbackOrigin("http://localhost:3000/about", "http://localhost:3000"))
        assertFalse(isStrictLoopbackOrigin("http://127.0.0.1:4174/", "http://127.0.0.1:4173/"))
        assertFalse(isStrictLoopbackOrigin("http://localhost:4173/", "http://127.0.0.1:4173/"))
        assertFalse(isStrictLoopbackOrigin("https://127.0.0.1:4173/", "http://127.0.0.1:4173/"))
        assertFalse(isStrictLoopbackOrigin("http://user@127.0.0.1:4173/", "http://127.0.0.1:4173/"))
        assertFalse(isStrictLoopbackOrigin("https://evil.example.com/", "http://127.0.0.1:4173/"))
    }
}
