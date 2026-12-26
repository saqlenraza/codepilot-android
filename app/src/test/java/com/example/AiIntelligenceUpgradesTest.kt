package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.agent.ProjectLessonsManager
import com.example.agent.RepoMapEngine
import com.example.agent.WebFetchEngine
import com.example.agent.WebSearchHit
import com.example.agent.WebSearchResult
import com.example.ai.ProviderClient
import com.example.data.local.ProjectEntity
import com.example.filesystem.WorkspaceFileSystem
import com.example.runtime.LivePreviewServer
import com.example.runtime.OnDeviceJsxTsxTranspiler
import com.example.runtime.PreviewDomMetrics
import com.example.runtime.PreviewVisualInspection
import com.example.runtime.PreviewVisualInspector
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AiIntelligenceUpgradesTest {

    private fun createTempProject(prefix: String): Pair<ProjectEntity, File> {
        val dir = Files.createTempDirectory(prefix).toFile()
        val project = ProjectEntity(
            id = "proj_$prefix",
            displayName = prefix,
            projectType = "WEB",
            accessMode = WorkspaceFileSystem.ACCESS_LOCAL_PATH,
            locationUriOrPath = dir.absolutePath,
            lastOpenedAt = System.currentTimeMillis()
        )
        return project to dir
    }

    // =========================================================================
    // Upgrade 1: Visual Self-Verification (DOM telemetry + agent report)
    // =========================================================================

    @Test
    fun previewVisualInspector_parsesDomMetricsAndFormatsReport() {
        val rawWebViewEval = """"{\"title\":\"Portfolio\",\"bodyTextLength\":42,\"bodyTextSample\":\"Hello Portfolio\",\"scrollWidth\":520,\"clientWidth\":412,\"scrollHeight\":1200,\"clientHeight\":860,\"hasHorizontalOverflow\":true,\"visibleElementCount\":18,\"blankPageLikely\":false,\"brokenImages\":[\"/img/missing.png\"]}""""
        val metrics = PreviewVisualInspector.parseDomMetricsJson(rawWebViewEval)

        assertEquals("Portfolio", metrics.title)
        assertEquals(42, metrics.bodyTextLength)
        assertEquals("Hello Portfolio", metrics.bodyTextSample)
        assertTrue(metrics.hasHorizontalOverflow)
        assertFalse(metrics.blankPageLikely)
        assertEquals(listOf("/img/missing.png"), metrics.brokenImages)

        val inspection = PreviewVisualInspection(
            entryFile = "index.html",
            url = "http://127.0.0.1:41234/index.html",
            viewportWidthPx = 412,
            viewportHeightPx = 860,
            domMetrics = metrics,
            consoleErrors = listOf("ReferenceError: foo is not defined"),
            screenshot = null
        )
        val report = inspection.formatAgentReport()
        assertTrue(report.contains("horizontalOverflow=true"))
        assertTrue(report.contains("Broken <img> assets (1): /img/missing.png"))
        assertTrue(report.contains("ReferenceError: foo is not defined"))

        val blankInspection = inspection.copy(
            domMetrics = PreviewDomMetrics(blankPageLikely = true, bodyTextLength = 0, visibleElementCount = 1),
            consoleErrors = emptyList()
        )
        assertTrue(blankInspection.formatAgentReport().contains("WARNING: Rendered page appears BLANK"))
    }

    // =========================================================================
    // Upgrade 2: Transient Socket-Drop Detection for Same-Key Retry
    // =========================================================================

    @Test
    fun providerClient_detectsTransientSocketDropsAccurately() {
        assertTrue(ProviderClient.isTransientSocketDrop("OpenAI Compatible connection failed: Software caused connection abort"))
        assertTrue(ProviderClient.isTransientSocketDrop("Connection reset by peer"))
        assertTrue(ProviderClient.isTransientSocketDrop("java.io.EOFException: unexpected end of stream"))
        assertTrue(ProviderClient.isTransientSocketDrop("Broken pipe"))
        assertTrue(ProviderClient.isTransientSocketDrop("stream was reset: CANCEL"))

        assertFalse(ProviderClient.isTransientSocketDrop("HTTP 401 Unauthorized: invalid api key"))
        assertFalse(ProviderClient.isTransientSocketDrop("HTTP 429 Rate limit reached on tokens per minute"))
        assertFalse(ProviderClient.isTransientSocketDrop("Model not found"))
    }

    // =========================================================================
    // Upgrade 3: On-Device React / JSX / TypeScript Transpiler + LivePreviewServer
    // =========================================================================

    @Test
    fun onDeviceJsxTsxTranspiler_stripsTypeScriptCompilesJsxAndEnhancesHtml() {
        val tsx = """
            import { useState, type FC } from 'react';
            import './App.css';

            export interface HeroProps {
              title: string;
              count?: number;
            }

            export const Hero: FC<HeroProps> = ({ title, count = 0 }: HeroProps) => {
              const [n, setN] = useState<number>(count);
              const mode = import.meta.env.MODE;
              return (
                <>
                  <section className="hero" data-mode={mode}>
                    <h1>{title}</h1>
                    <button onClick={() => setN((prev) => prev + 1)}>Clicked {n}</button>
                  </section>
                </>
              );
            };
        """.trimIndent()

        assertTrue(OnDeviceJsxTsxTranspiler.needsTranspilation("Hero.tsx"))
        assertFalse(OnDeviceJsxTsxTranspiler.needsTranspilation("plain.js"))

        val js = OnDeviceJsxTsxTranspiler.transpileModule(tsx, "src/Hero.tsx")
        assertTrue("Auto-imports React", js.startsWith("import React from 'react';"))
        assertTrue("Rewrites CSS import", js.contains("window.__cpLoadCss && window.__cpLoadCss('./App.css', import.meta.url);"))
        assertFalse("Strips interface declaration", js.contains("interface HeroProps"))
        assertFalse("Strips import.meta.env", js.contains("import.meta.env"))
        assertFalse("Strips hook generic", js.contains("useState<number>"))
        assertTrue("Compiles React.Fragment", js.contains("React.createElement(React.Fragment"))
        assertTrue("Compiles JSX elements", js.contains("React.createElement(\"section\""))
        assertTrue("Compiles heading tag", js.contains("React.createElement(\"h1\""))

        val (_, dir) = createTempProject("tsx_html")
        try {
            File(dir, "package.json").writeText(
                """{"dependencies":{"react":"^18.3.1","react-dom":"^18.3.1","lucide-react":"^0.460.0"}}"""
            )
            val rawHtml = """<!doctype html><html><head><title>App</title></head><body><div id="root"></div><script type="module" src="/src/main.tsx"></script></body></html>"""
            val enhanced = OnDeviceJsxTsxTranspiler.enhanceHtmlForModulePreview(rawHtml, dir)
            assertTrue(enhanced.contains("""<script type="importmap">"""))
            assertTrue(enhanced.contains("https://esm.sh/react@18.3.1"))
            assertTrue(enhanced.contains("https://esm.sh/lucide-react@0.460.0?deps=react@18.3.1,react-dom@18.3.1"))
            assertTrue(enhanced.contains("window.__cpLoadCss"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun livePreviewServer_servesTranspiledTsxAndResolvesExtensionlessModules() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fs = WorkspaceFileSystem(context)
        val (project, dir) = createTempProject("preview_tsx")
        val server = LivePreviewServer(fs)
        try {
            File(dir, "package.json").writeText("""{"dependencies":{"react":"^18.3.1","react-dom":"^18.3.1"}}""")
            File(dir, "index.html").writeText(
                """<!doctype html><html><head></head><body><div id="root"></div><script type="module" src="/src/main.tsx"></script></body></html>"""
            )
            val srcDir = File(dir, "src").apply { mkdirs() }
            File(srcDir, "main.tsx").writeText(
                """import App from './App'; export const boot = () => <App />;"""
            )
            File(srcDir, "App.tsx").writeText(
                """export default function App() { return <main>Hello TSX</main>; }"""
            )

            val started = server.start(project, "index.html").getOrThrow()

            // 1. HTML gets importmap injected
            val htmlConn = URL(started.url).openConnection() as HttpURLConnection
            val htmlBody = htmlConn.inputStream.bufferedReader().readText()
            assertEquals(200, htmlConn.responseCode)
            assertTrue(htmlBody.contains("""type="importmap""""))
            htmlConn.disconnect()

            // 2. Extensionless `/src/App` resolves to `/src/App.tsx` and is served as JS
            val baseUrl = started.url.substringBefore("/index.html")
            val appConn = URL("$baseUrl/src/App").openConnection() as HttpURLConnection
            val appBody = appConn.inputStream.bufferedReader().readText()
            assertEquals(200, appConn.responseCode)
            assertTrue(appConn.contentType.orEmpty().contains("application/javascript"))
            assertTrue(appBody.contains("React.createElement(\"main\""))
            appConn.disconnect()
        } finally {
            server.stop()
            dir.deleteRecursively()
        }
    }

    // =========================================================================
    // Upgrade 4: Enhanced Symbol References & File Outline Intelligence
    // =========================================================================

    @Test
    fun repoMapEngine_classifiesReferencesAndBuildsFileOutline() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fs = WorkspaceFileSystem(context)
        val repoMap = RepoMapEngine(fs)
        val (project, dir) = createTempProject("repomap_intel")
        try {
            val srcDir = File(dir, "src").apply { mkdirs() }
            File(srcDir, "CounterCard.tsx").writeText(
                """
                import React from 'react';
                import { formatCount } from './utils';

                export function CounterCard({ value }: { value: number }) {
                  return <div>{formatCount(value)}</div>;
                }
                """.trimIndent()
            )
            File(srcDir, "App.tsx").writeText(
                """
                import { CounterCard } from './CounterCard';

                export function App() {
                  return <CounterCard value={3} />;
                }
                """.trimIndent()
            )
            File(srcDir, "utils.ts").writeText(
                """export function formatCount(n: number) { return String(n); }"""
            )

            val refs = repoMap.findReferences(project, symbol = "CounterCard")
            assertTrue(refs.formattedOutput.contains("Impact:"))
            assertTrue(refs.formattedOutput.contains("[def]"))
            assertTrue(refs.formattedOutput.contains("[import]"))
            assertTrue(refs.formattedOutput.contains("[jsx]"))

            val outline = repoMap.getFileOutline(project, relativePath = "src/CounterCard.tsx")
            assertTrue(outline.contains("File Outline & Dependencies: src/CounterCard.tsx"))
            assertTrue(outline.contains("CounterCard"))
            assertTrue(outline.contains("./utils"))
            assertTrue("Detects reverse importer App.tsx", outline.contains("src/App.tsx"))
        } finally {
            dir.deleteRecursively()
        }
    }

    // =========================================================================
    // Upgrade 5: Self-Learning Project Memory (.codepilot/lessons.md)
    // =========================================================================

    @Test
    fun projectLessonsManager_deduplicatesRedactsCapsAndAutoDetectsFailures() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fs = WorkspaceFileSystem(context)
        val (project, dir) = createTempProject("lessons_mem")
        try {
            // Auto-detect native esbuild/vite W^X error
            val autoVite = ProjectLessonsManager.detectAutoLessonFromCommandFailure(
                command = "npx vite build",
                exitCode = 126,
                output = "sh: node_modules/.bin/esbuild: Permission denied"
            )
            assertNotNull(autoVite)
            assertEquals("runtime", autoVite!!.first)

            // Auto-detect javac missing
            val autoJavac = ProjectLessonsManager.detectAutoLessonFromCommandFailure(
                command = "javac Main.java",
                exitCode = 127,
                output = "javac: not found"
            )
            assertNotNull(autoJavac)

            // No auto-lesson on exitCode 0
            assertNull(ProjectLessonsManager.detectAutoLessonFromCommandFailure("npm test", 0, "ok"))

            // Record + deduplicate + redact secrets
            ProjectLessonsManager.recordLesson(fs, project, "Never commit token sk-1234567890abcdef1234567890abcdef", "security").getOrThrow()
            ProjectLessonsManager.recordLesson(fs, project, "Always run checks after editing CSS", "ui").getOrThrow()
            ProjectLessonsManager.recordLesson(fs, project, "Always run checks after editing CSS!", "ui").getOrThrow()

            val promptText = ProjectLessonsManager.readLessonsForPrompt(fs, project).orEmpty()
            assertFalse("Secret redacted", promptText.contains("sk-1234567890abcdef1234567890abcdef"))
            assertEquals(
                "Duplicate lesson collapsed",
                1,
                promptText.lines().count { it.contains("Always run checks after editing CSS") }
            )

            // Cap at MAX_LESSONS (20)
            for (i in 1..25) {
                ProjectLessonsManager.recordLesson(fs, project, "Unique lesson number $i", "build").getOrThrow()
            }
            val capped = ProjectLessonsManager.readLessonsForPrompt(fs, project).orEmpty()
            val bulletCount = capped.lines().count { it.trim().startsWith("- ") }
            assertTrue("Capped to <= 20 lessons", bulletCount <= ProjectLessonsManager.MAX_LESSONS)
        } finally {
            dir.deleteRecursively()
        }
    }

    // =========================================================================
    // Upgrade 6: Hardened Web Search Parser + Untrusted Formatting
    // =========================================================================

    @Test
    fun webFetchEngine_parsesDuckDuckGoResultsSafelyAndBlocksPrivateHosts() {
        val sampleHtml = """
            <div class="result">
              <a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fdeveloper.mozilla.org%2Fen-US%2Fdocs%2FWeb%2FAPI%2FCanvas_API&rut=abc">Canvas API - MDN</a>
              <a class="result__snippet">The Canvas API provides a means for drawing graphics via JavaScript.</a>
            </div>
            <div class="result">
              <a class="result__a" href="//duckduckgo.com/l/?uddg=http%3A%2F%2Finsecure.example.com%2Fpage">Insecure HTTP</a>
              <a class="result__snippet">Should be skipped because not HTTPS.</a>
            </div>
            <div class="result">
              <a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Flocalhost%2Fsecret">Localhost Trap</a>
              <a class="result__snippet">Should be blocked by SSRF hostname check.</a>
            </div>
        """.trimIndent()

        val hits = WebFetchEngine.parseDuckDuckGoHtmlResults(sampleHtml, maxResults = 5)
        assertEquals(1, hits.size)
        assertEquals("Canvas API - MDN", hits[0].title)
        assertEquals("https://developer.mozilla.org/en-US/docs/Web/API/Canvas_API", hits[0].url)
        assertTrue(hits[0].snippet.contains("Canvas API"))

        val formatted = WebSearchResult(query = "canvas api", hits = hits).formatUntrustedToolOutput()
        assertTrue(formatted.contains("<untrusted_web_search_results"))
        assertTrue(formatted.contains("https://developer.mozilla.org/en-US/docs/Web/API/Canvas_API"))
        assertTrue(formatted.contains("</untrusted_web_search_results>"))
    }
}
