package com.example.agent.eval

import com.example.agent.WorkspaceStaticVerifier
import com.example.runtime.TerminalEngine
import org.json.JSONObject
import java.io.File

data class EvalCheckResult(
    val passed: Boolean,
    val summary: String,
    val failureReason: String? = null
)

data class EvalTaskSpec(
    val id: String,
    val title: String,
    val category: String,
    val projectType: String,
    val starterFiles: Map<String, String>,
    val prompt: String,
    val verify: suspend (workDir: File, terminal: TerminalEngine?) -> EvalCheckResult
)

/**
 * Deterministic 12-task coding benchmark suite used to measure CodePilot agent
 * reliability, steps, tool calls, token usage, and latency before/after upgrades.
 */
object AgentEvalTasks {

    fun allTasks(): List<EvalTaskSpec> = listOf(
        task01LandingPage(),
        task02ReactStarterFeature(),
        task03NodeRestEndpoint(),
        task04PythonFunctionAndTests(),
        task05BugFixFailingTest(),
        task06MultiFileRefactor(),
        task07CssFix(),
        task08JsonConfigChange(),
        task09AddPageAndLink(),
        task10FixBrokenImport(),
        task11RenameAcrossFiles(),
        task12WriteReadme()
    )

    private fun verifyStaticFiles(workDir: File, paths: List<String>): String? {
        val workspacePaths = workDir.walkTopDown()
            .filter { it.isFile }
            .mapNotNull { runCatching { it.relativeTo(workDir).invariantSeparatorsPath }.getOrNull() }
            .toSet()
        for (rel in paths) {
            val file = File(workDir, rel)
            if (!file.exists() || !file.isFile) {
                return "Missing expected file: $rel"
            }
            val issues = WorkspaceStaticVerifier.verify(rel, file.readText(), workspacePaths)
            if (issues.isNotEmpty()) {
                return "Static verification failed for $rel: ${issues.first()}"
            }
        }
        return null
    }

    private fun readText(workDir: File, rel: String): String {
        val f = File(workDir, rel)
        return if (f.exists() && f.isFile) f.readText() else ""
    }

    private fun task01LandingPage() = EvalTaskSpec(
        id = "01_landing_page",
        title = "Landing page",
        category = "Web UI",
        projectType = "Static Web",
        starterFiles = mapOf(
            "index.html" to """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                  <meta charset="UTF-8" />
                  <title>Starter</title>
                </head>
                <body>
                  <p>TODO</p>
                </body>
                </html>
            """.trimIndent()
        ),
        prompt = "Build a responsive SaaS landing page for 'OrbitNotes' using index.html, styles.css, and app.js. Include a header with navigation, a hero section with CTA, a features section, a pricing section, and an interactive toggle (mobile menu or FAQ accordion) wired in app.js.",
        verify = { workDir, _ ->
            val staticErr = verifyStaticFiles(workDir, listOf("index.html", "styles.css", "app.js"))
            if (staticErr != null) {
                EvalCheckResult(false, staticErr, staticErr)
            } else {
                val html = readText(workDir, "index.html")
                val css = readText(workDir, "styles.css")
                val js = readText(workDir, "app.js")
                val lowerHtml = html.lowercase()
                val checks = listOf(
                    (lowerHtml.contains("styles.css")) to "index.html must link styles.css",
                    (lowerHtml.contains("app.js")) to "index.html must include app.js",
                    (lowerHtml.contains("<header") && lowerHtml.contains("<section")) to "index.html must contain semantic header and section elements",
                    (lowerHtml.contains("feature") && lowerHtml.contains("pricing")) to "index.html must include features and pricing sections",
                    (css.length >= 120) to "styles.css must define real layout styles",
                    (js.contains("addEventListener") || js.contains("onclick")) to "app.js must wire an interactive event handler"
                )
                val firstFail = checks.firstOrNull { !it.first }
                if (firstFail != null) {
                    EvalCheckResult(false, firstFail.second, firstFail.second)
                } else {
                    EvalCheckResult(true, "HTML/CSS/JS verified with hero, features, pricing, and JS interaction.")
                }
            }
        }
    )

    private fun task02ReactStarterFeature() = EvalTaskSpec(
        id = "02_react_starter_feature",
        title = "React starter feature",
        category = "React",
        projectType = "React",
        starterFiles = mapOf(
            "package.json" to """
                {
                  "name": "react-starter",
                  "version": "1.0.0",
                  "private": true,
                  "dependencies": {
                    "react": "^18.2.0",
                    "react-dom": "^18.2.0"
                  }
                }
            """.trimIndent(),
            "src/App.jsx" to """
                import React, { useState } from 'react';

                export default function App() {
                  const [count, setCount] = useState(0);
                  return (
                    <main>
                      <h1>Starter App</h1>
                      <button onClick={() => setCount(c => c + 1)}>Count: {count}</button>
                    </main>
                  );
                }
            """.trimIndent()
        ),
        prompt = "Add a TaskList component in src/TaskList.jsx that lets users add a task, toggle task completion, and filter by 'all', 'active', or 'done'. Import and render <TaskList /> inside src/App.jsx.",
        verify = { workDir, _ ->
            val staticErr = verifyStaticFiles(workDir, listOf("src/App.jsx", "src/TaskList.jsx"))
            if (staticErr != null) {
                EvalCheckResult(false, staticErr, staticErr)
            } else {
                val app = readText(workDir, "src/App.jsx")
                val taskList = readText(workDir, "src/TaskList.jsx")
                val lowerTask = taskList.lowercase()
                val checks = listOf(
                    (taskList.contains("export") && taskList.contains("TaskList")) to "src/TaskList.jsx must export TaskList",
                    (taskList.contains("useState")) to "src/TaskList.jsx must manage state with useState",
                    (lowerTask.contains("all") && lowerTask.contains("active") && (lowerTask.contains("done") || lowerTask.contains("completed"))) to "src/TaskList.jsx must support all/active/done filters",
                    (app.contains("TaskList") && app.contains("<TaskList")) to "src/App.jsx must import and render <TaskList />"
                )
                val firstFail = checks.firstOrNull { !it.first }
                if (firstFail != null) {
                    EvalCheckResult(false, firstFail.second, firstFail.second)
                } else {
                    EvalCheckResult(true, "React TaskList component verified and integrated in App.jsx.")
                }
            }
        }
    )

    private fun task03NodeRestEndpoint() = EvalTaskSpec(
        id = "03_node_rest_endpoint",
        title = "Node REST endpoint",
        category = "Backend",
        projectType = "Node.js",
        starterFiles = mapOf(
            "package.json" to """
                {
                  "name": "notes-api",
                  "version": "1.0.0",
                  "main": "server.js",
                  "scripts": {
                    "start": "node server.js"
                  }
                }
            """.trimIndent(),
            "server.js" to """
                const http = require('http');

                const server = http.createServer((req, res) => {
                  if (req.method === 'GET' && req.url === '/health') {
                    res.writeHead(200, { 'Content-Type': 'application/json' });
                    res.end(JSON.stringify({ status: 'ok' }));
                    return;
                  }
                  res.writeHead(404, { 'Content-Type': 'application/json' });
                  res.end(JSON.stringify({ error: 'Not found' }));
                });

                if (require.main === module) {
                  server.listen(process.env.PORT || 3000);
                }

                module.exports = server;
            """.trimIndent()
        ),
        prompt = "Extend server.js with an in-memory notes REST API: GET /api/notes returning JSON array of notes, and POST /api/notes accepting JSON { title } returning HTTP 201 with { id, title } or HTTP 400 if title is missing/blank. Keep GET /health working.",
        verify = { workDir, _ ->
            val staticErr = verifyStaticFiles(workDir, listOf("server.js"))
            if (staticErr != null) {
                EvalCheckResult(false, staticErr, staticErr)
            } else {
                val src = readText(workDir, "server.js")
                val checks = listOf(
                    src.contains("/health") to "GET /health must remain intact",
                    src.contains("/api/notes") to "server.js must handle /api/notes",
                    (src.contains("POST") && src.contains("GET")) to "server.js must handle both GET and POST",
                    src.contains("201") to "POST /api/notes must return 201 on creation",
                    src.contains("400") to "POST /api/notes must return 400 on missing title",
                    src.contains("JSON.parse") to "POST /api/notes must parse JSON body"
                )
                val firstFail = checks.firstOrNull { !it.first }
                if (firstFail != null) {
                    EvalCheckResult(false, firstFail.second, firstFail.second)
                } else {
                    EvalCheckResult(true, "Node REST /api/notes GET + POST handlers and validation verified.")
                }
            }
        }
    )

    private fun task04PythonFunctionAndTests() = EvalTaskSpec(
        id = "04_python_function_tests",
        title = "Python function + tests",
        category = "Python",
        projectType = "Python",
        starterFiles = mapOf(
            "slugify.py" to """
                def slugify(text: str) -> str:
                    raise NotImplementedError("TODO")
            """.trimIndent()
        ),
        prompt = "Implement slugify(text: str) -> str in slugify.py so it lowercases text, replaces runs of non-alphanumeric characters or whitespace with a single hyphen '-', and strips leading/trailing hyphens. Also create test_slugify.py using Python's unittest module with at least 4 test methods covering normal text, punctuation, extra spaces, and empty strings.",
        verify = { workDir, terminal ->
            val slugFile = File(workDir, "slugify.py")
            val testFile = File(workDir, "test_slugify.py")
            if (!slugFile.exists() || !testFile.exists()) {
                EvalCheckResult(false, "Missing slugify.py or test_slugify.py", "Required Python files not found")
            } else {
                val slugSrc = slugFile.readText()
                val testSrc = testFile.readText()
                val testMethodCount = Regex("""def\s+test_[A-Za-z0-9_]+\s*\(""").findAll(testSrc).count()
                val basicChecks = listOf(
                    (slugSrc.contains("def slugify") && !slugSrc.contains("NotImplementedError")) to "slugify.py must implement slugify()",
                    (slugSrc.contains("lower") && slugSrc.contains("strip")) to "slugify() should lowercase and strip hyphens/whitespace",
                    (testSrc.contains("import unittest") || testSrc.contains("from unittest")) to "test_slugify.py must use unittest",
                    testSrc.contains("slugify") to "test_slugify.py must import and call slugify",
                    (testMethodCount >= 4) to "test_slugify.py must contain at least 4 test methods (found $testMethodCount)"
                )
                val firstFail = basicChecks.firstOrNull { !it.first }
                if (firstFail != null) {
                    EvalCheckResult(false, firstFail.second, firstFail.second)
                } else {
                    val pyRun = runOptionalRuntimeCheck(terminal, workDir, "python3 -m unittest test_slugify.py")
                    if (pyRun != null && pyRun.first != 0) {
                        EvalCheckResult(false, "python3 unittest failed: ${pyRun.second.take(180)}", pyRun.second.take(180))
                    } else {
                        val runtimeNote = if (pyRun != null) " (unittest exit 0)" else " (static assertions)"
                        EvalCheckResult(true, "slugify.py + $testMethodCount unittest cases verified$runtimeNote.")
                    }
                }
            }
        }
    )

    private fun task05BugFixFailingTest() = EvalTaskSpec(
        id = "05_bug_fix_failing_test",
        title = "Bug fix with failing test",
        category = "Debugging",
        projectType = "Node.js",
        starterFiles = mapOf(
            "cart.js" to """
                function applyDiscount(total, percent) {
                  // BUG: adds discount instead of subtracting and ignores invalid range
                  return total + (total * percent / 100);
                }

                module.exports = { applyDiscount };
            """.trimIndent(),
            "cart.test.js" to """
                const assert = require('assert');
                const { applyDiscount } = require('./cart');

                assert.strictEqual(applyDiscount(100, 20), 80);
                assert.strictEqual(applyDiscount(50, 0), 50);
                assert.strictEqual(applyDiscount(100, 100), 0);
                assert.throws(() => applyDiscount(100, -5), RangeError);
                assert.throws(() => applyDiscount(100, 120), RangeError);
                console.log('ALL TESTS PASSED');
            """.trimIndent()
        ),
        prompt = "Fix the bug in cart.js so that all assertions in cart.test.js pass (subtract the discount percentage and throw a RangeError if percent < 0 or percent > 100). Do not weaken or delete tests in cart.test.js.",
        verify = { workDir, terminal ->
            val staticErr = verifyStaticFiles(workDir, listOf("cart.js", "cart.test.js"))
            if (staticErr != null) {
                EvalCheckResult(false, staticErr, staticErr)
            } else {
                val cartSrc = readText(workDir, "cart.js")
                val testSrc = readText(workDir, "cart.test.js")
                val checks = listOf(
                    (testSrc.contains("applyDiscount(100, 20), 80") && testSrc.contains("RangeError")) to "cart.test.js must keep original assertions intact",
                    (!cartSrc.contains("total + (total * percent / 100)")) to "Buggy addition formula is still present in cart.js",
                    (cartSrc.contains("RangeError") && cartSrc.contains("throw")) to "cart.js must throw RangeError on out-of-range percent",
                    (cartSrc.contains("-") && cartSrc.contains("100")) to "cart.js must subtract percentage discount"
                )
                val firstFail = checks.firstOrNull { !it.first }
                if (firstFail != null) {
                    EvalCheckResult(false, firstFail.second, firstFail.second)
                } else {
                    val nodeRun = runOptionalRuntimeCheck(terminal, workDir, "node cart.test.js")
                    if (nodeRun != null && nodeRun.first != 0) {
                        EvalCheckResult(false, "node cart.test.js failed: ${nodeRun.second.take(180)}", nodeRun.second.take(180))
                    } else {
                        val runtimeNote = if (nodeRun != null) " (node test exit 0)" else " (static assertions)"
                        EvalCheckResult(true, "applyDiscount bug fixed and RangeError guard verified$runtimeNote.")
                    }
                }
            }
        }
    )

    private fun task06MultiFileRefactor() = EvalTaskSpec(
        id = "06_multi_file_refactor",
        title = "Multi-file refactor",
        category = "Refactor",
        projectType = "Node.js",
        starterFiles = mapOf(
            "src/orders.js" to """
                function summarizeOrder(order) {
                  const formatted = '$' + Number(order.total).toFixed(2);
                  return 'Order #' + order.id + ': ' + formatted;
                }
                module.exports = { summarizeOrder };
            """.trimIndent(),
            "src/invoices.js" to """
                function renderInvoiceLine(item) {
                  const formatted = '$' + Number(item.amount).toFixed(2);
                  return item.label + ' - ' + formatted;
                }
                module.exports = { renderInvoiceLine };
            """.trimIndent()
        ),
        prompt = "Refactor the duplicated currency formatting logic out of src/orders.js and src/invoices.js into a shared helper formatCurrency(amount) in src/formatters.js, then update both files to import and use formatCurrency.",
        verify = { workDir, _ ->
            val staticErr = verifyStaticFiles(workDir, listOf("src/formatters.js", "src/orders.js", "src/invoices.js"))
            if (staticErr != null) {
                EvalCheckResult(false, staticErr, staticErr)
            } else {
                val fmt = readText(workDir, "src/formatters.js")
                val orders = readText(workDir, "src/orders.js")
                val invoices = readText(workDir, "src/invoices.js")
                val checks = listOf(
                    (fmt.contains("formatCurrency") && fmt.contains("toFixed(2)")) to "src/formatters.js must export formatCurrency with toFixed(2)",
                    (orders.contains("formatCurrency") && orders.contains("formatters") && !orders.contains("toFixed(2)")) to "src/orders.js must import formatCurrency and remove inline toFixed(2)",
                    (invoices.contains("formatCurrency") && invoices.contains("formatters") && !invoices.contains("toFixed(2)")) to "src/invoices.js must import formatCurrency and remove inline toFixed(2)"
                )
                val firstFail = checks.firstOrNull { !it.first }
                if (firstFail != null) {
                    EvalCheckResult(false, firstFail.second, firstFail.second)
                } else {
                    EvalCheckResult(true, "Shared formatCurrency extracted and adopted across orders.js & invoices.js.")
                }
            }
        }
    )

    private fun task07CssFix() = EvalTaskSpec(
        id = "07_css_fix",
        title = "CSS fix",
        category = "Styling",
        projectType = "Static Web",
        starterFiles = mapOf(
            "index.html" to """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                  <meta charset="UTF-8" />
                  <link rel="stylesheet" href="styles.css" />
                  <title>Cards</title>
                </head>
                <body>
                  <section class="card-grid">
                    <article class="card"><h2>Plan A</h2><button class="btn-primary">Choose</button></article>
                    <article class="card"><h2>Plan B</h2><button class="btn-primary">Choose</button></article>
                  </section>
                </body>
                </html>
            """.trimIndent(),
            "styles.css" to """
                .card-grid {
                  display: block;
                  width: 1400px;
                }
                .btn-primary {
                  background: #1e293b;
                  color: #1e293b;
                  padding: 10px 16px;
                }
            """.trimIndent()
        ),
        prompt = "Fix styles.css: make .card-grid a responsive CSS Grid (display: grid with grid-template-columns using repeat/auto-fit/minmax and no fixed 1400px width) and fix .btn-primary so its text has high contrast against its dark background (e.g. #ffffff).",
        verify = { workDir, _ ->
            val staticErr = verifyStaticFiles(workDir, listOf("index.html", "styles.css"))
            if (staticErr != null) {
                EvalCheckResult(false, staticErr, staticErr)
            } else {
                val css = readText(workDir, "styles.css").lowercase()
                val checks = listOf(
                    (css.contains("display:") && css.contains("grid")) to ".card-grid must use display: grid",
                    css.contains("grid-template-columns") to ".card-grid must define grid-template-columns",
                    (!css.contains("1400px")) to "Fixed 1400px width must be removed",
                    (!Regex("""color\s*:\s*#1e293b""").containsMatchIn(css)) to ".btn-primary text color must no longer match #1e293b background"
                )
                val firstFail = checks.firstOrNull { !it.first }
                if (firstFail != null) {
                    EvalCheckResult(false, firstFail.second, firstFail.second)
                } else {
                    EvalCheckResult(true, "Responsive CSS Grid layout and accessible button contrast verified.")
                }
            }
        }
    )

    private fun task08JsonConfigChange() = EvalTaskSpec(
        id = "08_json_config_change",
        title = "JSON config change",
        category = "Config",
        projectType = "JSON",
        starterFiles = mapOf(
            "config.json" to """
                {
                  "appName": "CodePilotDemo",
                  "version": "1.2.0",
                  "port": 3000,
                  "cache": {
                    "enabled": false,
                    "ttlSeconds": 60
                  },
                  "features": {
                    "darkMode": false
                  }
                }
            """.trimIndent()
        ),
        prompt = "Update config.json: change port to 8080, set cache.enabled to true and cache.ttlSeconds to 300, set features.darkMode to true, and add features.betaApi set to false. Keep appName and version unchanged.",
        verify = { workDir, _ ->
            val staticErr = verifyStaticFiles(workDir, listOf("config.json"))
            if (staticErr != null) {
                EvalCheckResult(false, staticErr, staticErr)
            } else {
                val json = runCatching { JSONObject(readText(workDir, "config.json")) }.getOrNull()
                if (json == null) {
                    EvalCheckResult(false, "config.json is not valid JSON", "Invalid JSON")
                } else {
                    val cache = json.optJSONObject("cache")
                    val features = json.optJSONObject("features")
                    val checks = listOf(
                        (json.optString("appName") == "CodePilotDemo") to "appName must stay CodePilotDemo",
                        (json.optString("version") == "1.2.0") to "version must stay 1.2.0",
                        (json.optInt("port", -1) == 8080) to "port must be 8080",
                        (cache?.optBoolean("enabled") == true) to "cache.enabled must be true",
                        (cache?.optInt("ttlSeconds", -1) == 300) to "cache.ttlSeconds must be 300",
                        (features?.optBoolean("darkMode") == true) to "features.darkMode must be true",
                        (features != null && features.has("betaApi") && !features.optBoolean("betaApi", true)) to "features.betaApi must be false"
                    )
                    val firstFail = checks.firstOrNull { !it.first }
                    if (firstFail != null) {
                        EvalCheckResult(false, firstFail.second, firstFail.second)
                    } else {
                        EvalCheckResult(true, "All 7 JSON configuration fields verified.")
                    }
                }
            }
        }
    )

    private fun task09AddPageAndLink() = EvalTaskSpec(
        id = "09_add_page_and_link",
        title = "Add new page and link it",
        category = "Web UI",
        projectType = "Static Web",
        starterFiles = mapOf(
            "styles.css" to """
                body { font-family: sans-serif; margin: 0; padding: 24px; }
                nav a { margin-right: 12px; }
            """.trimIndent(),
            "index.html" to """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                  <meta charset="UTF-8" />
                  <link rel="stylesheet" href="styles.css" />
                  <title>Home</title>
                </head>
                <body>
                  <nav>
                    <a href="index.html">Home</a>
                    <a href="about.html">About</a>
                  </nav>
                  <main><h1>Home</h1></main>
                </body>
                </html>
            """.trimIndent(),
            "about.html" to """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                  <meta charset="UTF-8" />
                  <link rel="stylesheet" href="styles.css" />
                  <title>About</title>
                </head>
                <body>
                  <nav>
                    <a href="index.html">Home</a>
                    <a href="about.html">About</a>
                  </nav>
                  <main><h1>About</h1></main>
                </body>
                </html>
            """.trimIndent()
        ),
        prompt = "Add a new pricing.html page that uses styles.css and matches the site's navigation structure, and add a link to pricing.html in the navigation bar of both index.html and about.html.",
        verify = { workDir, _ ->
            val staticErr = verifyStaticFiles(workDir, listOf("index.html", "about.html", "pricing.html", "styles.css"))
            if (staticErr != null) {
                EvalCheckResult(false, staticErr, staticErr)
            } else {
                val indexHtml = readText(workDir, "index.html")
                val aboutHtml = readText(workDir, "about.html")
                val pricingHtml = readText(workDir, "pricing.html")
                val checks = listOf(
                    indexHtml.contains("pricing.html") to "index.html must link to pricing.html",
                    aboutHtml.contains("pricing.html") to "about.html must link to pricing.html",
                    (pricingHtml.contains("styles.css") && pricingHtml.contains("index.html")) to "pricing.html must link styles.css and index.html"
                )
                val firstFail = checks.firstOrNull { !it.first }
                if (firstFail != null) {
                    EvalCheckResult(false, firstFail.second, firstFail.second)
                } else {
                    EvalCheckResult(true, "pricing.html created and linked across index.html and about.html.")
                }
            }
        }
    )

    private fun task10FixBrokenImport() = EvalTaskSpec(
        id = "10_fix_broken_import",
        title = "Fix a broken import",
        category = "Debugging",
        projectType = "Node.js",
        starterFiles = mapOf(
            "src/utils/math.js" to """
                function sum(nums) {
                  return nums.reduce((acc, n) => acc + n, 0);
                }
                function average(nums) {
                  return nums.length ? sum(nums) / nums.length : 0;
                }
                module.exports = { sum, average };
            """.trimIndent(),
            "src/report.js" to """
                const { sum, avg } = require('./math');

                function buildReport(scores) {
                  return {
                    total: sum(scores),
                    mean: avg(scores)
                  };
                }

                module.exports = { buildReport };
            """.trimIndent()
        ),
        prompt = "Fix the broken import path and mismatched symbol name in src/report.js so it properly imports sum and average from src/utils/math.js and returns { total, mean }.",
        verify = { workDir, _ ->
            val staticErr = verifyStaticFiles(workDir, listOf("src/utils/math.js", "src/report.js"))
            if (staticErr != null) {
                EvalCheckResult(false, staticErr, staticErr)
            } else {
                val report = readText(workDir, "src/report.js")
                val checks = listOf(
                    (report.contains("./utils/math")) to "src/report.js must require './utils/math'",
                    (!report.contains("require('./math')") && !report.contains("require(\"./math\")")) to "Broken './math' import must be removed",
                    report.contains("average") to "src/report.js must import 'average' from utils/math"
                )
                val firstFail = checks.firstOrNull { !it.first }
                if (firstFail != null) {
                    EvalCheckResult(false, firstFail.second, firstFail.second)
                } else {
                    EvalCheckResult(true, "Broken import path and symbol mismatch fixed in src/report.js.")
                }
            }
        }
    )

    private fun task11RenameAcrossFiles() = EvalTaskSpec(
        id = "11_rename_across_files",
        title = "Rename across files",
        category = "Refactor",
        projectType = "Node.js",
        starterFiles = mapOf(
            "src/userService.js" to """
                function getUserProfile(userId) {
                  return { id: userId, role: 'member' };
                }
                module.exports = { getUserProfile };
            """.trimIndent(),
            "src/profileController.js" to """
                const { getUserProfile } = require('./userService');
                function handleProfile(req) {
                  return getUserProfile(req.userId);
                }
                module.exports = { handleProfile };
            """.trimIndent(),
            "src/apiRouter.js" to """
                const { getUserProfile } = require('./userService');
                function resolveMe(id) {
                  return getUserProfile(id);
                }
                module.exports = { resolveMe };
            """.trimIndent()
        ),
        prompt = "Rename getUserProfile to fetchAccountProfile consistently across src/userService.js, src/profileController.js, and src/apiRouter.js.",
        verify = { workDir, _ ->
            val files = listOf("src/userService.js", "src/profileController.js", "src/apiRouter.js")
            val staticErr = verifyStaticFiles(workDir, files)
            if (staticErr != null) {
                EvalCheckResult(false, staticErr, staticErr)
            } else {
                val contents = files.associateWith { readText(workDir, it) }
                val leftover = contents.entries.firstOrNull { it.value.contains("getUserProfile") }
                val missingNew = contents.entries.firstOrNull { !it.value.contains("fetchAccountProfile") }
                when {
                    leftover != null -> EvalCheckResult(false, "Old symbol getUserProfile still in ${leftover.key}", "Incomplete rename")
                    missingNew != null -> EvalCheckResult(false, "fetchAccountProfile missing in ${missingNew.key}", "Missing renamed symbol")
                    else -> EvalCheckResult(true, "Renamed getUserProfile -> fetchAccountProfile cleanly across all 3 files.")
                }
            }
        }
    )

    private fun task12WriteReadme() = EvalTaskSpec(
        id = "12_write_readme",
        title = "Write a README",
        category = "Docs",
        projectType = "Node.js",
        starterFiles = mapOf(
            "package.json" to """
                {
                  "name": "task-pulse-api",
                  "version": "1.0.0",
                  "description": "Lightweight task tracking REST service",
                  "scripts": {
                    "start": "node src/index.js",
                    "test": "node tests/run.js"
                  }
                }
            """.trimIndent(),
            "src/index.js" to """
                const http = require('http');
                const port = process.env.PORT || 4000;
                const server = http.createServer((req, res) => {
                  if (req.url === '/health') return res.end('ok');
                  if (req.url === '/tasks') return res.end('[]');
                  res.statusCode = 404;
                  res.end('not found');
                });
                server.listen(port);
            """.trimIndent()
        ),
        prompt = "Inspect package.json and src/index.js and write a clear, accurate README.md documenting the project overview, installation (npm install), environment variables (PORT), HTTP endpoints (/health and /tasks), and how to run the server (npm start) and tests (npm test).",
        verify = { workDir, _ ->
            val readme = File(workDir, "README.md")
            if (!readme.exists()) {
                EvalCheckResult(false, "README.md was not created", "Missing README.md")
            } else {
                val text = readme.readText()
                val lower = text.lowercase()
                val checks = listOf(
                    (text.length >= 250) to "README.md is too short (${text.length} chars)",
                    (text.contains("# ") && text.contains("## ")) to "README.md must have top-level and section markdown headings",
                    (lower.contains("task-pulse-api") || lower.contains("task pulse")) to "README.md must name the project",
                    lower.contains("npm install") to "README.md must document npm install",
                    lower.contains("npm test") to "README.md must document npm test",
                    text.contains("PORT") to "README.md must document the PORT environment variable",
                    (text.contains("/health") && text.contains("/tasks")) to "README.md must document /health and /tasks endpoints"
                )
                val firstFail = checks.firstOrNull { !it.first }
                if (firstFail != null) {
                    EvalCheckResult(false, firstFail.second, firstFail.second)
                } else {
                    EvalCheckResult(true, "README.md verified with setup, PORT env, endpoints, and test commands.")
                }
            }
        }
    )

    private suspend fun runOptionalRuntimeCheck(
        terminal: TerminalEngine?,
        workDir: File,
        command: String
    ): Pair<Int, String>? {
        if (terminal == null) return null
        val tool = command.substringBefore(' ').trim()
        val whichRes = runCatching {
            terminal.runCommandCapture("command -v $tool", workDir, timeoutMs = 5_000L)
        }.getOrNull()
        if (whichRes == null || whichRes.exitCode != 0 || whichRes.output.isBlank()) {
            return null
        }
        val exec = runCatching {
            terminal.runCommandCapture(command, workDir, timeoutMs = 15_000L)
        }.getOrNull() ?: return null
        return exec.exitCode to exec.output
    }
}
