package com.example.agent.eval

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.agent.McpClient
import com.example.agent.McpOAuthManager
import com.example.agent.SkillManager
import com.example.ai.ApiKeyPoolManager
import com.example.ai.ProviderClient
import com.example.ai.ProviderType
import com.example.core.security.KeystoreVault
import com.example.core.security.SecretStore
import com.example.data.local.CodePilotDatabase
import com.example.data.local.ProviderConfigEntity
import com.example.data.prefs.PreferencesRepository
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
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AgentEvalHarnessTest {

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

    private fun writeFiles(root: File, files: Map<String, String>) {
        files.forEach { (rel, content) ->
            val target = File(root, rel)
            target.parentFile?.mkdirs()
            target.writeText(content)
        }
    }

    @Test
    fun allTwelveTasksExistAndFailOnUntouchedStarters() = runBlocking {
        val tasks = AgentEvalTasks.allTasks()
        assertEquals(12, tasks.size)
        assertEquals(12, tasks.map { it.id }.toSet().size)

        val tempRoot = Files.createTempDirectory("eval_starter_check_").toFile()
        try {
            for (task in tasks) {
                val dir = File(tempRoot, task.id).apply { mkdirs() }
                writeFiles(dir, task.starterFiles)
                val res = task.verify(dir, null)
                assertFalse(
                    "Task ${task.id} (${task.title}) unexpectedly passed on untouched starter files!",
                    res.passed
                )
            }
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun allTwelveTasksPassWhenSolved() = runBlocking {
        val solutions: Map<String, Map<String, String>> = mapOf(
            "01_landing_page" to mapOf(
                "index.html" to """
                    <!DOCTYPE html>
                    <html lang="en">
                    <head><meta charset="UTF-8" /><title>OrbitNotes</title><link rel="stylesheet" href="styles.css" /></head>
                    <body>
                      <header><nav><a href="#features">Features</a><a href="#pricing">Pricing</a><button id="menuBtn">Menu</button></nav></header>
                      <main>
                        <section class="hero"><h1>OrbitNotes</h1><a href="#pricing">Start Free</a></section>
                        <section id="features"><h2>Features</h2><p>Fast local-first sync</p></section>
                        <section id="pricing"><h2>Pricing</h2><p>Free and Pro plans</p></section>
                      </main>
                      <script src="app.js"></script>
                    </body>
                    </html>
                """.trimIndent(),
                "styles.css" to """
                    body { margin: 0; font-family: system-ui, sans-serif; color: #111827; background: #ffffff; }
                    header { display: flex; justify-content: space-between; padding: 16px 24px; }
                    section { max-width: 960px; margin: 0 auto; padding: 48px 24px; }
                """.trimIndent(),
                "app.js" to """
                    const btn = document.getElementById('menuBtn');
                    if (btn) {
                      btn.addEventListener('click', () => document.body.classList.toggle('menu-open'));
                    }
                """.trimIndent()
            ),
            "02_react_starter_feature" to mapOf(
                "src/TaskList.jsx" to """
                    import React, { useState } from 'react';
                    export default function TaskList() {
                      const [tasks, setTasks] = useState([]);
                      const [text, setText] = useState('');
                      const [filter, setFilter] = useState('all');
                      const addTask = () => {
                        if (!text.trim()) return;
                        setTasks([...tasks, { id: Date.now(), text, done: false }]);
                        setText('');
                      };
                      const toggle = (id) => setTasks(tasks.map(t => t.id === id ? { ...t, done: !t.done } : t));
                      const visible = tasks.filter(t => filter === 'all' ? true : filter === 'active' ? !t.done : t.done);
                      return (
                        <section>
                          <input value={text} onChange={e => setText(e.target.value)} />
                          <button onClick={addTask}>Add</button>
                          <button onClick={() => setFilter('all')}>All</button>
                          <button onClick={() => setFilter('active')}>Active</button>
                          <button onClick={() => setFilter('done')}>Done</button>
                          <ul>{visible.map(t => <li key={t.id} onClick={() => toggle(t.id)}>{t.text}</li>)}</ul>
                        </section>
                      );
                    }
                """.trimIndent(),
                "src/App.jsx" to """
                    import React from 'react';
                    import TaskList from './TaskList';
                    export default function App() {
                      return <main><h1>Starter App</h1><TaskList /></main>;
                    }
                """.trimIndent()
            ),
            "03_node_rest_endpoint" to mapOf(
                "server.js" to """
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
                          const note = { id: notes.length + 1, title: parsed.title.trim() };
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
            ),
            "04_python_function_tests" to mapOf(
                "slugify.py" to """
                    import re
                    def slugify(text: str) -> str:
                        cleaned = re.sub(r'[^a-z0-9]+', '-', text.lower()).strip('-')
                        return cleaned
                """.trimIndent(),
                "test_slugify.py" to """
                    import unittest
                    from slugify import slugify

                    class TestSlugify(unittest.TestCase):
                        def test_basic(self):
                            self.assertEqual(slugify("Hello World"), "hello-world")
                        def test_punctuation(self):
                            self.assertEqual(slugify("Hello, World!"), "hello-world")
                        def test_spaces(self):
                            self.assertEqual(slugify("  a   b  "), "a-b")
                        def test_empty(self):
                            self.assertEqual(slugify(""), "")
                """.trimIndent()
            ),
            "05_bug_fix_failing_test" to mapOf(
                "cart.js" to """
                    function applyDiscount(total, percent) {
                      if (percent < 0 || percent > 100) {
                        throw new RangeError('percent must be between 0 and 100');
                      }
                      return total - (total * percent / 100);
                    }
                    module.exports = { applyDiscount };
                """.trimIndent()
            ),
            "06_multi_file_refactor" to mapOf(
                "src/formatters.js" to """
                    function formatCurrency(amount) {
                      return '$' + Number(amount).toFixed(2);
                    }
                    module.exports = { formatCurrency };
                """.trimIndent(),
                "src/orders.js" to """
                    const { formatCurrency } = require('./formatters');
                    function summarizeOrder(order) {
                      return 'Order #' + order.id + ': ' + formatCurrency(order.total);
                    }
                    module.exports = { summarizeOrder };
                """.trimIndent(),
                "src/invoices.js" to """
                    const { formatCurrency } = require('./formatters');
                    function renderInvoiceLine(item) {
                      return item.label + ' - ' + formatCurrency(item.amount);
                    }
                    module.exports = { renderInvoiceLine };
                """.trimIndent()
            ),
            "07_css_fix" to mapOf(
                "styles.css" to """
                    .card-grid {
                      display: grid;
                      grid-template-columns: repeat(auto-fit, minmax(240px, 1fr));
                      gap: 16px;
                      max-width: 100%;
                    }
                    .btn-primary {
                      background: #1e293b;
                      color: #ffffff;
                      padding: 10px 16px;
                    }
                """.trimIndent()
            ),
            "08_json_config_change" to mapOf(
                "config.json" to """
                    {
                      "appName": "CodePilotDemo",
                      "version": "1.2.0",
                      "port": 8080,
                      "cache": { "enabled": true, "ttlSeconds": 300 },
                      "features": { "darkMode": true, "betaApi": false }
                    }
                """.trimIndent()
            ),
            "09_add_page_and_link" to mapOf(
                "index.html" to """
                    <!DOCTYPE html><html lang="en"><head><link rel="stylesheet" href="styles.css" /><title>Home</title></head>
                    <body><nav><a href="index.html">Home</a><a href="about.html">About</a><a href="pricing.html">Pricing</a></nav></body></html>
                """.trimIndent(),
                "about.html" to """
                    <!DOCTYPE html><html lang="en"><head><link rel="stylesheet" href="styles.css" /><title>About</title></head>
                    <body><nav><a href="index.html">Home</a><a href="about.html">About</a><a href="pricing.html">Pricing</a></nav></body></html>
                """.trimIndent(),
                "pricing.html" to """
                    <!DOCTYPE html><html lang="en"><head><link rel="stylesheet" href="styles.css" /><title>Pricing</title></head>
                    <body><nav><a href="index.html">Home</a><a href="about.html">About</a><a href="pricing.html">Pricing</a></nav><main><h1>Pricing</h1></main></body></html>
                """.trimIndent()
            ),
            "10_fix_broken_import" to mapOf(
                "src/report.js" to """
                    const { sum, average } = require('./utils/math');
                    function buildReport(scores) {
                      return { total: sum(scores), mean: average(scores) };
                    }
                    module.exports = { buildReport };
                """.trimIndent()
            ),
            "11_rename_across_files" to mapOf(
                "src/userService.js" to """
                    function fetchAccountProfile(userId) { return { id: userId, role: 'member' }; }
                    module.exports = { fetchAccountProfile };
                """.trimIndent(),
                "src/profileController.js" to """
                    const { fetchAccountProfile } = require('./userService');
                    function handleProfile(req) { return fetchAccountProfile(req.userId); }
                    module.exports = { handleProfile };
                """.trimIndent(),
                "src/apiRouter.js" to """
                    const { fetchAccountProfile } = require('./userService');
                    function resolveMe(id) { return fetchAccountProfile(id); }
                    module.exports = { resolveMe };
                """.trimIndent()
            ),
            "12_write_readme" to mapOf(
                "README.md" to """
                    # task-pulse-api

                    Lightweight task tracking REST service built with Node.js.

                    ## Installation
                    Run `npm install` to install dependencies.

                    ## Environment Variables
                    - `PORT`: HTTP server port (defaults to `4000`).

                    ## Endpoints
                    - `GET /health`: returns `ok`.
                    - `GET /tasks`: returns JSON list of tasks.

                    ## Running & Tests
                    Start the server with `npm start` and run tests with `npm test`.
                """.trimIndent()
            )
        )

        val tempRoot = Files.createTempDirectory("eval_solution_check_").toFile()
        try {
            for (task in AgentEvalTasks.allTasks()) {
                val dir = File(tempRoot, task.id).apply { mkdirs() }
                writeFiles(dir, task.starterFiles)
                writeFiles(dir, solutions.getValue(task.id))
                val res = task.verify(dir, null)
                assertTrue(
                    "Task ${task.id} (${task.title}) failed on valid solution: ${res.summary}",
                    res.passed
                )
            }
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun evalHarnessRunsTaskRecordsTokenBreakdownAndPersistsJson() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, CodePilotDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        val resultsDir = Files.createTempDirectory("eval_results_").toFile()
        val scratchDir = Files.createTempDirectory("eval_scratch_").toFile()
        try {
            val store = SecretStore(InMemoryRawStorage(), SoftwareKeyProvider())
            val vault = KeystoreVault(store).apply {
                storeSecret("key_openai_eval", "sk-test-eval-000")
            }
            val pool = ApiKeyPoolManager(vault)

            val provider = ProviderConfigEntity(
                id = "prov_eval_openai",
                name = "OpenAI Eval",
                providerType = ProviderType.OPENAI_COMPATIBLE.id,
                baseUrl = "https://api.example.test",
                endpointPath = "/v1/chat/completions",
                modelId = "gpt-test",
                authType = "BEARER",
                keyAlias = "key_openai_eval",
                priorityOrder = 0,
                isEnabled = true,
                supportsTools = true
            )
            db.providerDao().upsert(provider)

            val callCounter = AtomicInteger(0)
            val mockHttp = OkHttpClient.Builder()
                .addInterceptor(Interceptor { chain ->
                    val step = callCounter.incrementAndGet()
                    val bodyJson = if (step == 1) {
                        val updatedConfig = """
                            {
                              "appName": "CodePilotDemo",
                              "version": "1.2.0",
                              "port": 8080,
                              "cache": { "enabled": true, "ttlSeconds": 300 },
                              "features": { "darkMode": true, "betaApi": false }
                            }
                        """.trimIndent()
                        val toolArgs = JSONObject()
                            .put("path", "config.json")
                            .put("content", updatedConfig)
                            .toString()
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
                                                            .put("id", "call_write_cfg")
                                                            .put("type", "function")
                                                            .put(
                                                                "function",
                                                                JSONObject()
                                                                    .put("name", "write_file")
                                                                    .put("arguments", toolArgs)
                                                            )
                                                    )
                                                )
                                        )
                                )
                            )
                            .put(
                                "usage",
                                JSONObject()
                                    .put("prompt_tokens", 500)
                                    .put("completion_tokens", 120)
                                    .put("total_tokens", 620)
                                    .put("prompt_tokens_details", JSONObject().put("cached_tokens", 200))
                            )
                            .toString()
                    } else {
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
                                                .put("content", "Updated config.json as requested.")
                                        )
                                )
                            )
                            .put(
                                "usage",
                                JSONObject()
                                    .put("prompt_tokens", 700)
                                    .put("completion_tokens", 40)
                                    .put("total_tokens", 740)
                                    .put("prompt_tokens_details", JSONObject().put("cached_tokens", 450))
                            )
                            .toString()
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

            val client = ProviderClient(vault, pool, mockHttp)
            val fileSystem = WorkspaceFileSystem(context)
            val gitEngine = GitEngine(vault, scratchDir)
            val harness = AgentEvalHarness(
                context = context,
                fileSystem = fileSystem,
                checkpointManager = CheckpointManager(context, fileSystem, db.checkpointDao()),
                terminalEngine = TerminalEngine(context, gitEngine),
                gitEngine = gitEngine,
                mcpClient = McpClient(vault, McpOAuthManager(vault)),
                skillManager = SkillManager(vault, File(scratchDir, "skills")),
                providerClient = client,
                providerDao = db.providerDao(),
                sessionDao = db.agentSessionDao(),
                mcpDao = db.mcpServerDao(),
                skillDao = db.skillDao(),
                preferencesRepo = PreferencesRepository(context),
                previewConsoleStore = PreviewConsoleStore(),
                keyPoolManager = pool,
                resultsDir = resultsDir,
                scratchRootDir = scratchDir
            )

            val jsonTask = AgentEvalTasks.allTasks().first { it.id == "08_json_config_change" }
            val report = harness.runSuite(label = "baseline", tasks = listOf(jsonTask))

            assertEquals(1, report.totalCount)
            assertEquals(1, report.passedCount)
            assertEquals(2, report.totalSteps)
            assertEquals(1, report.totalToolCalls)
            assertEquals(1200, report.totalPromptTokens)
            assertEquals(160, report.totalOutputTokens)
            assertEquals(650, report.totalCachedTokens)
            assertEquals(1360, report.totalTokens)
            assertTrue(File(report.savedJsonPath).exists())

            val loaded = harness.loadSavedReports()
            assertEquals(1, loaded.size)
            val roundTrip = loaded.first()
            assertEquals(report.runId, roundTrip.runId)
            assertEquals(1, roundTrip.passedCount)
            assertEquals(650, roundTrip.totalCachedTokens)
            assertTrue(roundTrip.toMarkdownTable().contains("JSON config change"))
            assertNotNull(roundTrip.results.firstOrNull { it.passed })
        } finally {
            db.close()
            resultsDir.deleteRecursively()
            scratchDir.deleteRecursively()
        }
    }
}
