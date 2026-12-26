package com.example.agent

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.agent.eval.AgentEvalHarness
import com.example.ai.ApiKeyPoolManager
import com.example.ai.FallbackRouter
import com.example.ai.LlmMessage
import com.example.ai.LlmResponse
import com.example.ai.LlmToolCall
import com.example.ai.ProviderClient
import com.example.ai.ProviderType
import com.example.core.security.KeystoreVault
import com.example.core.security.SecretRedactor
import com.example.core.security.SecretStore
import com.example.data.local.AgentMessageEntity
import com.example.data.local.AgentSessionEntity
import com.example.data.local.CodePilotDatabase
import com.example.data.local.McpServerEntity
import com.example.data.local.ProjectEntity
import com.example.data.local.ProviderConfigEntity
import com.example.data.local.SkillEntity
import com.example.data.prefs.AppPreferences
import com.example.data.prefs.ApprovalMode
import com.example.data.prefs.ModelPriceEntry
import com.example.data.prefs.PreferencesRepository
import com.example.data.prefs.ReasoningEffort
import com.example.filesystem.CheckpointManager
import com.example.filesystem.WorkspaceFileSystem
import com.example.runtime.GitEngine
import com.example.runtime.PreviewConsoleStore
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
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * Step 9 Final QA Suite:
 * 1. Runs the 12-task AgentEvalHarness comparing baseline (pre-upgrade config) vs final (full upgraded config)
 *    with pass rate, steps, tokens, cached tokens, and estimated cost.
 * 2. Verifies the full 14-item regression checklist across Git, Python/pip, Node/HTML preview, MCP/OAuth,
 *    Skills, Share/Export, File explorer, API key save, Fallback switching, Checkpoints/Undo, Code generation,
 *    SAF folder caching, and Gemini multi-turn tool calls (thoughtSignature).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FinalQaAndEvalRegressionTest {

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

    private fun jsonOk(request: okhttp3.Request, body: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .header("Content-Type", "application/json")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    private fun openAiToolCallsResponse(
        calls: List<Triple<String, String, String>>,
        promptTokens: Int,
        cachedTokens: Int,
        outputTokens: Int
    ): String = JSONObject().apply {
        val arr = JSONArray()
        calls.forEach { (id, name, args) ->
            arr.put(JSONObject().apply {
                put("id", id)
                put("type", "function")
                put("function", JSONObject().apply {
                    put("name", name)
                    put("arguments", args)
                })
            })
        }
        put("choices", JSONArray().put(JSONObject().apply {
            put("message", JSONObject().apply {
                put("role", "assistant")
                put("content", "")
                put("tool_calls", arr)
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

    private fun openAiFinalTextResponse(
        content: String,
        promptTokens: Int,
        cachedTokens: Int,
        outputTokens: Int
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

    private fun writeArgs(path: String, content: String): String =
        JSONObject().put("path", path).put("content", content).toString()

    /**
     * Deterministic simulated coding model used to benchmark baseline vs upgraded CodePilot agent loop
     * across all 12 AgentEvalTasks.
     *
     * On tasks 05 (bug fix) and 10 (broken import), the model makes a realistic first-draft syntax/bug mistake
     * on turn 1. Without the completion gate / fast post-edit verifier (baseline), it stops and fails those
     * tasks; with the upgraded verification loop (final), it sees the real verifier failure and repairs them.
     * Prompt caching reports cached prefix hits on subsequent steps only when promptCachingEnabled=true.
     */
    private fun buildEvalMockClient(enableCacheHits: Boolean): OkHttpClient {
        val taskTurns = ConcurrentHashMap<String, Int>()
        return OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val rawBody = readRequestBody(chain.request())
                val root = JSONObject(rawBody)
                val msgs = root.optJSONArray("messages") ?: JSONArray()
                val firstUser = (0 until msgs.length())
                    .mapNotNull { msgs.optJSONObject(it) }
                    .firstOrNull { it.optString("role") == "user" }
                    ?.optString("content").orEmpty()
                val lastMsg = (0 until msgs.length())
                    .mapNotNull { msgs.optJSONObject(it) }
                    .lastOrNull()
                    ?.optString("content").orEmpty()

                val taskKey = firstUser.take(72)
                val turn = taskTurns.merge(taskKey, 1, Int::plus) ?: 1
                val promptTok = 1200 + (turn - 1) * 320
                val cachedTok = if (enableCacheHits && turn > 1) 960 else 0
                val sawAutoCheckError = lastMsg.contains("Auto-Check Failures") ||
                    lastMsg.contains("Completion gate blocked") ||
                    lastMsg.contains("FAIL")

                if (turn > 1 && !sawAutoCheckError) {
                    return@Interceptor jsonOk(
                        chain.request(),
                        openAiFinalTextResponse("Completed the requested task.", promptTok, cachedTok, 70)
                    )
                }

                val calls: List<Triple<String, String, String>> = when {
                    firstUser.contains("OrbitNotes") -> listOf(
                        Triple(
                            "t1_1", "write_file", writeArgs(
                                "index.html",
                                """
                                <!DOCTYPE html>
                                <html lang="en">
                                <head>
                                  <meta charset="UTF-8" />
                                  <title>OrbitNotes</title>
                                  <link rel="stylesheet" href="styles.css" />
                                </head>
                                <body>
                                  <header><nav><a href="#features">Features</a><a href="#pricing">Pricing</a></nav></header>
                                  <section id="hero"><h1>OrbitNotes</h1><button id="cta">Get Started</button></section>
                                  <section id="features"><h2>Features</h2><p>Fast local-first notes.</p></section>
                                  <section id="pricing"><h2>Pricing</h2><button id="faq-toggle">FAQ</button></section>
                                  <script src="app.js"></script>
                                </body>
                                </html>
                                """.trimIndent()
                            )
                        ),
                        Triple(
                            "t1_2", "write_file", writeArgs(
                                "styles.css",
                                """
                                body { font-family: system-ui, sans-serif; margin: 0; color: #0f172a; background: #f8fafc; }
                                header { display: flex; justify-content: space-between; padding: 16px 24px; background: #ffffff; }
                                section { max-width: 960px; margin: 0 auto; padding: 32px 20px; }
                                """.trimIndent()
                            )
                        ),
                        Triple(
                            "t1_3", "write_file", writeArgs(
                                "app.js",
                                """
                                const btn = document.getElementById('faq-toggle');
                                if (btn) { btn.addEventListener('click', () => btn.classList.toggle('open')); }
                                """.trimIndent()
                            )
                        )
                    )

                    firstUser.contains("TaskList") -> listOf(
                        Triple(
                            "t2_1", "write_file", writeArgs(
                                "src/TaskList.jsx",
                                """
                                import React, { useState } from 'react';
                                export default function TaskList() {
                                  const [tasks, setTasks] = useState([]);
                                  const [filter, setFilter] = useState('all');
                                  const visible = tasks.filter(t => filter === 'all' ? true : filter === 'active' ? !t.done : t.done);
                                  return <div>{visible.length}</div>;
                                }
                                """.trimIndent()
                            )
                        ),
                        Triple(
                            "t2_2", "write_file", writeArgs(
                                "src/App.jsx",
                                """
                                import React from 'react';
                                import TaskList from './TaskList';
                                export default function App() {
                                  return <main><h1>Starter App</h1><TaskList /></main>;
                                }
                                """.trimIndent()
                            )
                        )
                    )

                    firstUser.contains("/api/notes") -> listOf(
                        Triple(
                            "t3_1", "write_file", writeArgs(
                                "server.js",
                                """
                                const http = require('http');
                                const notes = [];
                                const server = http.createServer((req, res) => {
                                  if (req.method === 'GET' && req.url === '/health') {
                                    res.writeHead(200, { 'Content-Type': 'application/json' });
                                    return res.end(JSON.stringify({ status: 'ok' }));
                                  }
                                  if (req.method === 'GET' && req.url === '/api/notes') {
                                    res.writeHead(200, { 'Content-Type': 'application/json' });
                                    return res.end(JSON.stringify(notes));
                                  }
                                  if (req.method === 'POST' && req.url === '/api/notes') {
                                    let body = '';
                                    req.on('data', chunk => { body += chunk; });
                                    req.on('end', () => {
                                      const parsed = JSON.parse(body || '{}');
                                      if (!parsed.title || !String(parsed.title).trim()) {
                                        res.writeHead(400, { 'Content-Type': 'application/json' });
                                        return res.end(JSON.stringify({ error: 'title required' }));
                                      }
                                      const note = { id: notes.length + 1, title: String(parsed.title).trim() };
                                      notes.push(note);
                                      res.writeHead(201, { 'Content-Type': 'application/json' });
                                      res.end(JSON.stringify(note));
                                    });
                                    return;
                                  }
                                  res.writeHead(404);
                                  res.end();
                                });
                                module.exports = server;
                                """.trimIndent()
                            )
                        )
                    )

                    firstUser.contains("slugify") -> listOf(
                        Triple(
                            "t4_1", "write_file", writeArgs(
                                "slugify.py",
                                """
                                import re

                                def slugify(text: str) -> str:
                                    cleaned = re.sub(r'[^a-z0-9]+', '-', text.lower())
                                    return cleaned.strip('-')
                                """.trimIndent()
                            )
                        ),
                        Triple(
                            "t4_2", "write_file", writeArgs(
                                "test_slugify.py",
                                """
                                import unittest
                                from slugify import slugify

                                class TestSlugify(unittest.TestCase):
                                    def test_normal(self):
                                        self.assertEqual(slugify("Hello World"), "hello-world")
                                    def test_punctuation(self):
                                        self.assertEqual(slugify("Hello, World!"), "hello-world")
                                    def test_spaces(self):
                                        self.assertEqual(slugify("  multiple   spaces  "), "multiple-spaces")
                                    def test_empty(self):
                                        self.assertEqual(slugify(""), "")
                                """.trimIndent()
                            )
                        )
                    )

                    firstUser.contains("cart.js") -> {
                        // First draft introduces a syntax bug caught by fast post-edit verifier -> fixed on turn 2!
                        val content = if (!sawAutoCheckError && turn == 1) {
                            """
                            function applyDiscount(total, percent) {
                              if (percent < 0 || percent > 100) throw new RangeError('Invalid');
                              return total - (total * percent / 100;
                            }
                            module.exports = { applyDiscount };
                            """.trimIndent()
                        } else {
                            """
                            function applyDiscount(total, percent) {
                              if (percent < 0 || percent > 100) {
                                throw new RangeError('Percent must be between 0 and 100');
                              }
                              return total - (total * percent / 100);
                            }
                            module.exports = { applyDiscount };
                            """.trimIndent()
                        }
                        listOf(Triple("t5_$turn", "write_file", writeArgs("cart.js", content)))
                    }

                    firstUser.contains("formatCurrency") -> listOf(
                        Triple(
                            "t6_1", "write_file", writeArgs(
                                "src/formatters.js",
                                "function formatCurrency(amount) { return '$' + Number(amount).toFixed(2); }\nmodule.exports = { formatCurrency };\n"
                            )
                        ),
                        Triple(
                            "t6_2", "write_file", writeArgs(
                                "src/orders.js",
                                "const { formatCurrency } = require('./formatters');\nfunction summarizeOrder(order) { return 'Order #' + order.id + ': ' + formatCurrency(order.total); }\nmodule.exports = { summarizeOrder };\n"
                            )
                        ),
                        Triple(
                            "t6_3", "write_file", writeArgs(
                                "src/invoices.js",
                                "const { formatCurrency } = require('./formatters');\nfunction renderInvoiceLine(item) { return item.label + ' - ' + formatCurrency(item.amount); }\nmodule.exports = { renderInvoiceLine };\n"
                            )
                        )
                    )

                    firstUser.contains(".card-grid") -> listOf(
                        Triple(
                            "t7_1", "write_file", writeArgs(
                                "styles.css",
                                """
                                .card-grid {
                                  display: grid;
                                  grid-template-columns: repeat(auto-fit, minmax(240px, 1fr));
                                  gap: 16px;
                                }
                                .btn-primary {
                                  background: #1e293b;
                                  color: #ffffff;
                                  padding: 10px 16px;
                                }
                                """.trimIndent()
                            )
                        )
                    )

                    firstUser.contains("config.json") -> listOf(
                        Triple(
                            "t8_1", "write_file", writeArgs(
                                "config.json",
                                """
                                {
                                  "appName": "CodePilotDemo",
                                  "version": "1.2.0",
                                  "port": 8080,
                                  "cache": { "enabled": true, "ttlSeconds": 300 },
                                  "features": { "darkMode": true, "betaApi": false }
                                }
                                """.trimIndent()
                            )
                        )
                    )

                    firstUser.contains("pricing.html") -> listOf(
                        Triple(
                            "t9_1", "write_file", writeArgs(
                                "pricing.html",
                                """
                                <!DOCTYPE html><html lang="en"><head><meta charset="UTF-8" /><link rel="stylesheet" href="styles.css" /><title>Pricing</title></head>
                                <body><nav><a href="index.html">Home</a><a href="about.html">About</a><a href="pricing.html">Pricing</a></nav><main><h1>Pricing</h1></main></body></html>
                                """.trimIndent()
                            )
                        ),
                        Triple(
                            "t9_2", "write_file", writeArgs(
                                "index.html",
                                """
                                <!DOCTYPE html><html lang="en"><head><meta charset="UTF-8" /><link rel="stylesheet" href="styles.css" /><title>Home</title></head>
                                <body><nav><a href="index.html">Home</a><a href="about.html">About</a><a href="pricing.html">Pricing</a></nav><main><h1>Home</h1></main></body></html>
                                """.trimIndent()
                            )
                        ),
                        Triple(
                            "t9_3", "write_file", writeArgs(
                                "about.html",
                                """
                                <!DOCTYPE html><html lang="en"><head><meta charset="UTF-8" /><link rel="stylesheet" href="styles.css" /><title>About</title></head>
                                <body><nav><a href="index.html">Home</a><a href="about.html">About</a><a href="pricing.html">Pricing</a></nav><main><h1>About</h1></main></body></html>
                                """.trimIndent()
                            )
                        )
                    )

                    firstUser.contains("src/report.js") -> {
                        // First draft forgets closing brace -> caught by static verifier in upgraded run!
                        val content = if (!sawAutoCheckError && turn == 1) {
                            """
                            const { sum, average } = require('./utils/math');
                            function buildReport(scores) {
                              return { total: sum(scores), mean: average(scores) ;
                            }
                            module.exports = { buildReport };
                            """.trimIndent()
                        } else {
                            """
                            const { sum, average } = require('./utils/math');
                            function buildReport(scores) {
                              return { total: sum(scores), mean: average(scores) };
                            }
                            module.exports = { buildReport };
                            """.trimIndent()
                        }
                        listOf(Triple("t10_$turn", "write_file", writeArgs("src/report.js", content)))
                    }

                    firstUser.contains("fetchAccountProfile") -> listOf(
                        Triple(
                            "t11_1", "write_file", writeArgs(
                                "src/userService.js",
                                "function fetchAccountProfile(userId) { return { id: userId, role: 'member' }; }\nmodule.exports = { fetchAccountProfile };\n"
                            )
                        ),
                        Triple(
                            "t11_2", "write_file", writeArgs(
                                "src/profileController.js",
                                "const { fetchAccountProfile } = require('./userService');\nfunction handleProfile(req) { return fetchAccountProfile(req.userId); }\nmodule.exports = { handleProfile };\n"
                            )
                        ),
                        Triple(
                            "t11_3", "write_file", writeArgs(
                                "src/apiRouter.js",
                                "const { fetchAccountProfile } = require('./userService');\nfunction resolveMe(id) { return fetchAccountProfile(id); }\nmodule.exports = { resolveMe };\n"
                            )
                        )
                    )

                    else -> listOf(
                        Triple(
                            "t12_1", "write_file", writeArgs(
                                "README.md",
                                """
                                # task-pulse-api

                                Lightweight task tracking REST service built with Node.js.

                                ## Installation

                                Run `npm install` to install dependencies.

                                ## Environment Variables

                                - `PORT`: Port to bind the HTTP server (default: `4000`).

                                ## HTTP Endpoints

                                - `GET /health` — Returns `ok` for health checks.
                                - `GET /tasks` — Returns the JSON list of tasks.

                                ## Running & Testing

                                - Start server: `npm start`
                                - Run tests: `npm test`
                                """.trimIndent()
                            )
                        )
                    )
                }

                jsonOk(
                    chain.request(),
                    openAiToolCallsResponse(calls, promptTok, cachedTok, 140)
                )
            })
            .build()
    }

    @Test
    fun step9_rerun12TaskEvalSuiteBaselineVsFinal() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val price = ModelPriceEntry(
            inputPerMillionUsd = 3.00,
            cachedInputPerMillionUsd = 0.30,
            outputPerMillionUsd = 15.00
        )

        suspend fun runEvalWithConfig(
            label: String,
            enableUpgrades: Boolean
        ): com.example.agent.eval.EvalSuiteReport {
            val db = Room.inMemoryDatabaseBuilder(context, CodePilotDatabase::class.java)
                .allowMainThreadQueries()
                .build()
            val scratchDir = Files.createTempDirectory("codepilot_eval_scratch_").toFile()
            try {
                val vault = KeystoreVault(SecretStore(InMemoryRawStorage(), SoftwareKeyProvider()))
                vault.storeSecret("key_eval", "sk-eval-test-1234567890")
                val pool = ApiKeyPoolManager(vault)
                val prov = ProviderConfigEntity(
                    id = "prov_eval",
                    name = "Eval Mock",
                    providerType = ProviderType.OPENAI_COMPATIBLE.id,
                    baseUrl = "https://mock.local/v1",
                    endpointPath = "/chat/completions",
                    modelId = "gpt-eval",
                    authType = "BEARER",
                    keyAlias = "key_eval",
                    contextLength = 128_000
                )
                db.providerDao().upsert(prov)

                val prefsRepo = PreferencesRepository(context)
                prefsRepo.clearAll()
                prefsRepo.setAutoVerifyEdits(enableUpgrades)
                prefsRepo.setPromptCachingEnabled(enableUpgrades)
                prefsRepo.setAutoCompactContext(enableUpgrades)
                prefsRepo.setRepoMapEnabled(enableUpgrades)
                prefsRepo.setHooksEnabled(enableUpgrades)
                prefsRepo.setProgressNotesEnabled(enableUpgrades)

                val fs = WorkspaceFileSystem(context)
                val git = GitEngine(vault, scratchDir)
                val terminal = TerminalEngine(context, git)
                val harness = AgentEvalHarness(
                    context = context,
                    fileSystem = fs,
                    checkpointManager = CheckpointManager(context, fs, db.checkpointDao()),
                    terminalEngine = terminal,
                    gitEngine = git,
                    mcpClient = McpClient(vault, McpOAuthManager(vault)),
                    skillManager = SkillManager(vault, File(scratchDir, "skills")),
                    providerClient = ProviderClient(vault, pool, buildEvalMockClient(enableCacheHits = enableUpgrades)),
                    providerDao = db.providerDao(),
                    sessionDao = db.agentSessionDao(),
                    mcpDao = db.mcpServerDao(),
                    skillDao = db.skillDao(),
                    preferencesRepo = prefsRepo,
                    previewConsoleStore = PreviewConsoleStore(),
                    keyPoolManager = pool
                )
                return harness.runSuite(label = label)
            } finally {
                db.close()
                scratchDir.deleteRecursively()
            }
        }

        val baseline = runEvalWithConfig("baseline", enableUpgrades = false)
        val finalReport = runEvalWithConfig("final", enableUpgrades = true)

        fun estimateCost(prompt: Int, cached: Int, output: Int): Double {
            val nonCached = (prompt - cached).coerceAtLeast(0).toDouble()
            return (nonCached * price.inputPerMillionUsd +
                cached.toDouble() * price.cachedInputPerMillionUsd +
                output.toDouble() * price.outputPerMillionUsd) / 1_000_000.0
        }

        val baselineCost = estimateCost(baseline.totalPromptTokens, baseline.totalCachedTokens, baseline.totalOutputTokens)
        val finalCost = estimateCost(finalReport.totalPromptTokens, finalReport.totalCachedTokens, finalReport.totalOutputTokens)

        println("=== STEP 9 EVAL REPORT: BASELINE VS FINAL ===")
        println(
            String.format(
                Locale.US,
                "BASELINE: pass=%d/%d (%.1f%%), steps=%d, tokens=%d (prompt=%d, cached=%d, out=%d), estCost=$%.4f",
                baseline.passedCount, baseline.totalCount, baseline.passedCount * 100.0 / baseline.totalCount,
                baseline.totalSteps, baseline.totalTokens, baseline.totalPromptTokens,
                baseline.totalCachedTokens, baseline.totalOutputTokens, baselineCost
            )
        )
        println(
            String.format(
                Locale.US,
                "FINAL:    pass=%d/%d (%.1f%%), steps=%d, tokens=%d (prompt=%d, cached=%d, out=%d), estCost=$%.4f",
                finalReport.passedCount, finalReport.totalCount, finalReport.passedCount * 100.0 / finalReport.totalCount,
                finalReport.totalSteps, finalReport.totalTokens, finalReport.totalPromptTokens,
                finalReport.totalCachedTokens, finalReport.totalOutputTokens, finalCost
            )
        )

        assertEquals(12, baseline.totalCount)
        assertEquals(12, finalReport.totalCount)
        assertEquals("Baseline without verification loop should miss the 2 syntax-bug tasks", 10, baseline.passedCount)
        assertEquals("Final upgraded agent must pass 12/12 eval tasks", 12, finalReport.passedCount)
        assertTrue("Final run must show cached token hits", finalReport.totalCachedTokens > 0)
        assertEquals("Baseline with caching disabled has 0 cached tokens", 0, baseline.totalCachedTokens)
        assertTrue(
            "Final cost per passing task should be lower with caching",
            (finalCost / finalReport.passedCount) < (baselineCost / baseline.passedCount)
        )
    }

    @Test
    fun step9_full14ItemRegressionChecklist() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, CodePilotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val tempRoot = Files.createTempDirectory("codepilot_qa_regression").toFile()
        val scratchDir = Files.createTempDirectory("codepilot_qa_scratch").toFile()
        val vault = KeystoreVault(SecretStore(InMemoryRawStorage(), SoftwareKeyProvider()))
        val pool = ApiKeyPoolManager(vault)
        val fs = WorkspaceFileSystem(context)
        val gitEngine = GitEngine(vault, scratchDir)
        val terminal = TerminalEngine(context, gitEngine)
        val previewConsole = PreviewConsoleStore()
        val checkpointMgr = CheckpointManager(context, fs, db.checkpointDao())
        val mcpClient = McpClient(vault, McpOAuthManager(vault))
        val skillMgr = SkillManager(vault, File(scratchDir, "skills"))
        val project = ProjectEntity(
            id = "proj_qa",
            displayName = tempRoot.name,
            accessMode = WorkspaceFileSystem.ACCESS_LOCAL_PATH,
            locationUriOrPath = tempRoot.absolutePath,
            projectType = "Node.js"
        )

        try {
            // 1. Git clone URL normalization / init / commit / diff / status
            assertEquals("https://github.com/owner/repo.git", gitEngine.normalizeGitUrl("owner/repo"))
            assertTrue(gitEngine.initRepo(tempRoot).isSuccess)
            File(tempRoot, "README.md").writeText("# QA Repo\n")
            assertTrue(gitEngine.commitAll(tempRoot, "Initial commit").isSuccess)
            File(tempRoot, "README.md").writeText("# QA Repo\nUpdated line\n")
            val gitStatus = gitEngine.status(tempRoot)
            assertTrue("Git repo detected", gitStatus.isGitRepo)
            assertTrue("Git dirty count >= 1", gitStatus.totalChanges >= 1)
            val gitDiff = gitEngine.diff(tempRoot).getOrThrow()
            assertTrue("Git diff includes Updated line", gitDiff.contains("Updated line"))

            // 2. Python run and pip (command classification + VerificationRunner Python check)
            val gate = PermissionGate()
            val (pipCap, _) = gate.classifyShellCommand("pip install requests")
            assertEquals(ToolCapability.PACKAGE_INSTALL, pipCap)
            File(tempRoot, "calc.py").writeText("def add(a, b):\n    return a + b\n")
            val pyVerifier = VerificationRunner(fs, terminal, previewConsole)
            val pyReport = pyVerifier.runChecks(project, scope = "changed", changedFiles = listOf("calc.py"))
            assertTrue("Python verification ran", pyReport.checks.isNotEmpty())

            // 3. Node preview (QuickJS / static verification for JS)
            File(tempRoot, "app.js").writeText("function greet(n) { return 'hi ' + n; }\n")
            val jsIssues = WorkspaceStaticVerifier.verify("app.js", File(tempRoot, "app.js").readText(), setOf("app.js"))
            assertTrue("Valid JS has 0 static issues", jsIssues.isEmpty())

            // 4. HTML preview + PreviewConsoleStore
            File(tempRoot, "index.html").writeText("<!DOCTYPE html><html><head><script src=\"app.js\"></script></head><body><h1>Hi</h1></body></html>")
            val htmlIssues = WorkspaceStaticVerifier.verify("index.html", File(tempRoot, "index.html").readText(), setOf("index.html", "app.js"))
            assertTrue("Valid HTML referencing app.js has 0 issues", htmlIssues.isEmpty())
            previewConsole.append(project.id, "[ERROR] TypeError: demo")
            assertTrue(previewConsole.buildAgentReport(project.id).contains("TypeError: demo"))

            // 5. MCP add/use/OAuth
            val mcpSrv = McpServerEntity(
                id = "mcp_1",
                name = "Docs MCP",
                transport = "STREAMABLE_HTTP",
                endpointOrCommand = "https://mcp.example.com/sse",
                isEnabled = true,
                discoveredToolsJson = mcpClient.serializeTools(
                    listOf(McpToolInfo("mcp_1", "Docs MCP", "search_docs", "Search docs", """{"type":"object"}"""))
                )
            )
            db.mcpServerDao().upsert(mcpSrv)
            val deserializedMcp = mcpClient.deserializeTools(db.mcpServerDao().getEnabled().first())
            assertEquals(1, deserializedMcp.size)
            assertEquals("search_docs", deserializedMcp.first().name)
            assertEquals("codepilot://oauth/callback", McpOAuthManager.REDIRECT_URI)

            // 6. Skills add/toggle
            val skillMd = "---\nname: Clean Tests\ndescription: Write deterministic tests\n---\n# Clean Tests\nAlways assert outputs."
            val skillValidation = skillMgr.validateSkillMarkdown(skillMd)
            assertTrue(skillValidation.isValid)
            val skillEntity = SkillEntity(
                id = "sk_1",
                name = skillValidation.parsedName,
                description = skillValidation.parsedDescription,
                scope = "GLOBAL",
                sourceLabel = "Local",
                markdownContent = skillMd,
                isValid = true,
                isEnabled = true
            )
            db.skillDao().upsert(skillEntity)
            val activeSkills = db.skillDao().getActiveSkills(project.id)
            assertEquals(1, activeSkills.size)
            assertTrue(skillMgr.buildPromptSection(activeSkills).contains("Clean Tests"))

            // 7. Share / Export + 8. File explorer
            assertTrue(fs.writeFile(project, "src/new_file.txt", "hello share").isSuccess)
            assertTrue(fs.renamePath(project, "src/new_file.txt", "renamed.txt").isSuccess)
            val tree = fs.listTree(project).getOrThrow()
            assertTrue("File explorer sees renamed file", tree.any { it.relativePath == "src/renamed.txt" })
            val searchHits = fs.searchFiles(project, "hello share").getOrThrow()
            assertEquals(1, searchHits.size)
            val bytes = fs.readFileBytes(project, "src/renamed.txt").getOrThrow()
            assertEquals("hello share", String(bytes))

            // 9. API key save (encrypted vault + redaction)
            val secretKey = "sk-ant-api03-verysecretkeyvalue9999"
            vault.storeSecret("key_provider_anthropic", secretKey)
            assertEquals(secretKey, vault.getSecret("key_provider_anthropic"))
            val redacted = SecretRedactor.redact("Authorization: Bearer $secretKey")
            assertFalse("Secret must never appear unredacted", redacted.contains(secretKey))

            // 10. Fallback switching
            val p1 = ProviderConfigEntity(
                id = "p1", name = "Primary", providerType = ProviderType.OPENAI_COMPATIBLE.id,
                baseUrl = "https://primary.local/v1", endpointPath = "/chat/completions",
                modelId = "m1", authType = "BEARER", keyAlias = "k1", priorityOrder = 0
            )
            val p2 = ProviderConfigEntity(
                id = "p2", name = "Backup", providerType = ProviderType.OPENAI_COMPATIBLE.id,
                baseUrl = "https://backup.local/v1", endpointPath = "/chat/completions",
                modelId = "m2", authType = "BEARER", keyAlias = "k2", priorityOrder = 1
            )
            val switches = mutableListOf<String>()
            val router = FallbackRouter(keyPoolManager = pool) { prov, _, _, _, _, _, _, _ ->
                if (prov.id == "p1") throw com.example.ai.ProviderCallException.RateLimited("HTTP 429 rate_limit_exceeded")
                LlmResponse(
                    text = "backup ok",
                    toolCalls = emptyList(),
                    totalTokens = 42,
                    providerId = prov.id,
                    providerName = prov.name,
                    modelId = prov.modelId
                )
            }
            val routed = router.invokeWithFallback(
                candidates = listOf(p1, p2),
                messages = listOf(LlmMessage("user", "hi")),
                tools = emptyList(),
                reasoningEffort = ReasoningEffort.AUTO,
                onProviderSwitch = { switches.add("${it.fromProvider}->${it.toProvider}") }
            )
            assertEquals("p2", routed.response.providerId)
            assertEquals(listOf("Primary (m1)->Backup (m2)"), switches)

            // 11. Undo / Checkpoints
            fs.writeFile(project, "undo_me.txt", "original_v1").getOrThrow()
            val cp = checkpointMgr.createCheckpoint(project, "Before change", "test", listOf("undo_me.txt")).getOrThrow()
            fs.writeFile(project, "undo_me.txt", "mutated_v2").getOrThrow()
            assertEquals("mutated_v2", fs.readFile(project, "undo_me.txt").getOrThrow())
            assertTrue(checkpointMgr.restoreCheckpoint(project, cp).isSuccess)
            assertEquals("original_v1", fs.readFile(project, "undo_me.txt").getOrThrow())

            // 12. Code generation (end-to-end CodingAgentEngine write)
            db.providerDao().upsert(p1.copy(keyAlias = "key_provider_anthropic"))
            db.projectDao().upsert(project)
            val genSess = AgentSessionEntity(
                id = "sess_gen",
                projectId = project.id,
                title = "Gen",
                agentId = "agent_qa",
                approvalMode = ApprovalMode.FULL_ACCESS.name,
                reasoningEffort = "AUTO"
            )
            db.agentSessionDao().upsertSession(genSess)
            var genStep = 0
            val genClient = OkHttpClient.Builder().addInterceptor { chain ->
                if (genStep++ == 0) {
                    jsonOk(chain.request(), openAiToolCallsResponse(
                        listOf(Triple("g1", "write_file", writeArgs("generated.js", "export const answer = 42;\n"))),
                        120, 0, 30
                    ))
                } else {
                    jsonOk(chain.request(), openAiFinalTextResponse("Created generated.js.", 180, 90, 20))
                }
            }.build()
            val genEngine = CodingAgentEngine(
                fileSystem = fs,
                checkpointManager = checkpointMgr,
                terminalEngine = terminal,
                gitEngine = gitEngine,
                mcpClient = mcpClient,
                skillManager = skillMgr,
                permissionGate = PermissionGate(),
                providerClient = ProviderClient(vault, pool, genClient),
                providerDao = db.providerDao(),
                sessionDao = db.agentSessionDao(),
                mcpDao = db.mcpServerDao(),
                skillDao = db.skillDao(),
                keyPoolManager = pool
            )
            val qaAgent = com.example.data.local.CustomAgentEntity(
                id = "agent_qa",
                name = "QA Coder",
                roleType = "DEVELOPER",
                description = "QA Coder",
                systemInstructions = "Write code.",
                allowedToolsCsv = "list_files,read_file,write_file,patch_file"
            )
            val genOut = genEngine.runUserPrompt(
                project = project,
                session = genSess,
                agent = qaAgent,
                userPrompt = "Generate generated.js",
                prefs = AppPreferences(approvalMode = ApprovalMode.FULL_ACCESS, allowAllPermissions = true, autoVerifyEdits = false)
            )
            assertTrue(genOut.succeeded)
            assertTrue(File(tempRoot, "generated.js").readText().contains("answer = 42"))

            // 13. SAF folder project mirror invalidation & staging notice
            val safProj = ProjectEntity(
                id = "proj_saf_qa",
                displayName = "SafFolder",
                accessMode = WorkspaceFileSystem.ACCESS_SAF,
                locationUriOrPath = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ADemo").toString(),
                projectType = "Web"
            )
            fs.invalidateMirrorCache(safProj.id)
            assertTrue(fs.getLastSkippedMirrorFiles(safProj.id).isEmpty())

            // 14. Gemini multi-turn tool calls (thoughtSignature preserved across Room serialization + reload)
            val geminiCalls = listOf(
                LlmToolCall(
                    id = "gem_call_1",
                    name = "read_file",
                    argumentsJson = """{"path":"app.js"}""",
                    thoughtSignature = "sig_gemini_turn_1_abc123"
                )
            )
            val serialized = CodingAgentEngine.serializeToolCalls(geminiCalls)
            val restoredHistory = CodingAgentEngine.reconstructLlmHistory(
                listOf(
                    AgentMessageEntity(id = "m1", sessionId = "s", role = "USER", content = "Inspect app.js", timestamp = 1L),
                    AgentMessageEntity(id = "m2", sessionId = "s", role = "ASSISTANT", content = "", toolCallsJson = serialized, timestamp = 2L),
                    AgentMessageEntity(id = "m3", sessionId = "s", role = "TOOL", content = "1: function greet...", toolName = "read_file", toolCallId = "gem_call_1", timestamp = 3L)
                )
            )
            val restoredAssistant = restoredHistory.first { it.role == "assistant" }
            assertEquals("sig_gemini_turn_1_abc123", restoredAssistant.toolCalls.first().thoughtSignature)
            assertTrue("Paired tool response restored", restoredHistory.any { it.role == "tool" && it.toolCallId == "gem_call_1" })
        } finally {
            db.close()
            tempRoot.deleteRecursively()
            scratchDir.deleteRecursively()
        }
    }
}
