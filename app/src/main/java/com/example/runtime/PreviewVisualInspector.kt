package com.example.runtime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Base64
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.example.ai.LlmImageAttachment
import com.example.data.local.ProjectEntity
import com.example.filesystem.WorkspaceFileSystem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayOutputStream

data class PreviewDomMetrics(
    val title: String = "",
    val bodyTextLength: Int = 0,
    val bodyTextSample: String = "",
    val scrollWidth: Int = 0,
    val clientWidth: Int = 0,
    val scrollHeight: Int = 0,
    val clientHeight: Int = 0,
    val hasHorizontalOverflow: Boolean = false,
    val visibleElementCount: Int = 0,
    val blankPageLikely: Boolean = false,
    val brokenImages: List<String> = emptyList()
)

data class PreviewVisualInspection(
    val entryFile: String,
    val url: String,
    val viewportWidthPx: Int,
    val viewportHeightPx: Int,
    val domMetrics: PreviewDomMetrics,
    val consoleErrors: List<String>,
    val screenshot: LlmImageAttachment?
) {
    fun formatAgentReport(): String = buildString {
        appendLine("Live Preview Visual & DOM Inspection ($entryFile @ ${viewportWidthPx}x${viewportHeightPx}px)")
        if (domMetrics.title.isNotBlank()) {
            appendLine("- Title: ${domMetrics.title}")
        }
        appendLine(
            "- Layout: viewport=${domMetrics.clientWidth}x${domMetrics.clientHeight}px, " +
                "content=${domMetrics.scrollWidth}x${domMetrics.scrollHeight}px, " +
                "horizontalOverflow=${domMetrics.hasHorizontalOverflow}, " +
                "visibleElements=${domMetrics.visibleElementCount}"
        )
        if (domMetrics.blankPageLikely) {
            appendLine("- WARNING: Rendered page appears BLANK or nearly empty (bodyTextLength=${domMetrics.bodyTextLength}, visibleElements=${domMetrics.visibleElementCount}).")
        } else if (domMetrics.bodyTextSample.isNotBlank()) {
            appendLine("- Visible text sample: \"${domMetrics.bodyTextSample}\"")
        }
        if (domMetrics.brokenImages.isNotEmpty()) {
            appendLine("- Broken <img> assets (${domMetrics.brokenImages.size}): ${domMetrics.brokenImages.joinToString(", ")}")
        }
        if (consoleErrors.isNotEmpty()) {
            appendLine("- Console/Resource Errors (${consoleErrors.size}):")
            consoleErrors.take(12).forEach { err -> appendLine("  * $err") }
        } else {
            appendLine("- Console/Resource Errors: 0")
        }
        if (screenshot != null) {
            appendLine("- Screenshot: Attached as JPEG image in the following message for visual inspection.")
        } else {
            appendLine("- Screenshot: Unavailable in current environment (use DOM & console telemetry above).")
        }
    }.trim()
}

/**
 * Off-screen Live Preview inspector that renders a project's web page on a local loopback server
 * inside a temporary Android WebView, captures structured DOM layout metrics + console errors,
 * and takes a scaled JPEG screenshot so vision-capable models can visually debug UI issues.
 */
class PreviewVisualInspector(
    private val context: Context,
    private val fileSystem: WorkspaceFileSystem,
    private val previewConsoleStore: PreviewConsoleStore? = null
) {

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun inspectProject(
        project: ProjectEntity,
        entryFile: String = "index.html",
        viewportWidthPx: Int = DEFAULT_VIEWPORT_WIDTH_PX,
        viewportHeightPx: Int = DEFAULT_VIEWPORT_HEIGHT_PX
    ): Result<PreviewVisualInspection> {
        val safeWidth = viewportWidthPx.coerceIn(320, 1280)
        val safeHeight = viewportHeightPx.coerceIn(480, 1600)
        val cleanEntry = entryFile.trim().removePrefix("/").ifBlank { "index.html" }

        val tempServer = LivePreviewServer(fileSystem)
        val started = tempServer.start(project, cleanEntry).getOrElse { err ->
            return Result.failure(err)
        }

        return try {
            val captured = withTimeoutOrNull(TOTAL_CAPTURE_TIMEOUT_MS) {
                captureOnMainThread(
                    projectId = project.id,
                    entryFile = cleanEntry,
                    url = started.url,
                    widthPx = safeWidth,
                    heightPx = safeHeight
                )
            } ?: return Result.failure(IllegalStateException("Timed out waiting for Live Preview WebView to render '$cleanEntry'."))

            Result.success(captured)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            tempServer.stop()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun captureOnMainThread(
        projectId: String,
        entryFile: String,
        url: String,
        widthPx: Int,
        heightPx: Int
    ): PreviewVisualInspection = withContext(Dispatchers.Main) {
        val consoleErrors = mutableListOf<String>()
        val pageFinished = CompletableDeferred<Unit>()
        var webView: WebView? = null
        // Always start a fresh visual inspection with clean console logs so stale errors
        // from prior edits never stick in PreviewConsoleStore and block run_checks forever.
        previewConsoleStore?.clear(projectId)
        try {
            webView = WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
                setLayerType(View.LAYER_TYPE_SOFTWARE, null)

                webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(cm: ConsoleMessage?): Boolean {
                        if (cm != null) {
                            val level = cm.messageLevel()?.name ?: "LOG"
                            val messageText = cm.message().orEmpty()
                            val line = "[$level] $messageText (${cm.sourceId().orEmpty().substringAfterLast('/')}:${cm.lineNumber()})"
                            previewConsoleStore?.append(projectId, line)
                            // Only treat real JS console ERRORs as blocking errors; harmless WARNINGs
                            // (e.g. Tailwind CDN notices, deprecations) must not trigger repair loops.
                            if (isBlockingConsoleMessage(level, messageText)) {
                                consoleErrors.add(line)
                            }
                        }
                        return true
                    }
                }

                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                        if (!pageFinished.isCompleted) {
                            pageFinished.complete(Unit)
                        }
                    }

                    override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        error: WebResourceError?
                    ) {
                        val reqUrl = request?.url?.toString().orEmpty()
                        if (isBenignResourceUrl(reqUrl)) return
                        val desc = error?.description?.toString().orEmpty()
                        if (isLocalLoopbackUrl(reqUrl)) {
                            val msg = "[ERROR] Resource failed ($reqUrl): $desc"
                            previewConsoleStore?.append(projectId, msg)
                            consoleErrors.add(msg)
                        } else {
                            // External CDN/font/image failures (offline or remote hiccup) are non-blocking warnings.
                            previewConsoleStore?.append(projectId, "[WARNING] External resource unavailable ($reqUrl): $desc")
                        }
                    }

                    override fun onReceivedHttpError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        errorResponse: WebResourceResponse?
                    ) {
                        val reqUrl = request?.url?.toString().orEmpty()
                        val code = errorResponse?.statusCode ?: 0
                        if (code < 400 || isBenignResourceUrl(reqUrl)) return
                        if (isLocalLoopbackUrl(reqUrl)) {
                            val msg = "[ERROR] HTTP $code for $reqUrl"
                            previewConsoleStore?.append(projectId, msg)
                            consoleErrors.add(msg)
                        } else {
                            previewConsoleStore?.append(projectId, "[WARNING] External HTTP $code for $reqUrl")
                        }
                    }
                }
            }

            val widthSpec = View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY)
            val heightSpec = View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY)
            webView.measure(widthSpec, heightSpec)
            webView.layout(0, 0, widthPx, heightPx)
            webView.loadUrl(url)

            withTimeoutOrNull(PAGE_LOAD_TIMEOUT_MS) { pageFinished.await() }
            // Allow JS frameworks / CSS transitions / async modules to mount and paint
            delay(RENDER_SETTLE_DELAY_MS)
            webView.measure(widthSpec, heightSpec)
            webView.layout(0, 0, widthPx, heightPx)

            val domMetrics = evaluateDomMetrics(webView)
            val screenshot = captureScaledJpegAttachment(webView, widthPx, heightPx, entryFile)

            PreviewVisualInspection(
                entryFile = entryFile,
                url = url,
                viewportWidthPx = widthPx,
                viewportHeightPx = heightPx,
                domMetrics = domMetrics,
                consoleErrors = consoleErrors.distinct(),
                screenshot = screenshot
            )
        } finally {
            runCatching {
                webView?.stopLoading()
                webView?.loadUrl("about:blank")
                webView?.destroy()
            }
        }
    }

    private suspend fun evaluateDomMetrics(webView: WebView): PreviewDomMetrics {
        val deferred = CompletableDeferred<String?>()
        runCatching {
            webView.evaluateJavascript(DOM_METRICS_JS) { raw ->
                if (!deferred.isCompleted) deferred.complete(raw)
            }
        }.onFailure {
            if (!deferred.isCompleted) deferred.complete(null)
        }
        val raw = withTimeoutOrNull(2_000L) { deferred.await() } ?: return PreviewDomMetrics()
        return parseDomMetricsJson(raw)
    }

    private fun captureScaledJpegAttachment(
        webView: WebView,
        widthPx: Int,
        heightPx: Int,
        entryFile: String
    ): LlmImageAttachment? {
        return runCatching {
            val rawBitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(rawBitmap)
                webView.draw(canvas)

                val finalBitmap = if (widthPx > MAX_SCREENSHOT_WIDTH_PX) {
                    val scale = MAX_SCREENSHOT_WIDTH_PX.toFloat() / widthPx.toFloat()
                    val targetH = (heightPx * scale).toInt().coerceAtLeast(1)
                    Bitmap.createScaledBitmap(rawBitmap, MAX_SCREENSHOT_WIDTH_PX, targetH, true)
                } else {
                    rawBitmap
                }

                try {
                    val out = ByteArrayOutputStream()
                    finalBitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                    val bytes = out.toByteArray()
                    if (bytes.isEmpty()) return null
                    val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                    LlmImageAttachment(
                        mimeType = "image/jpeg",
                        base64Data = b64,
                        label = "live_preview_$entryFile"
                    )
                } finally {
                    if (finalBitmap !== rawBitmap) finalBitmap.recycle()
                }
            } finally {
                rawBitmap.recycle()
            }
        }.getOrNull()
    }

    companion object {
        const val DEFAULT_VIEWPORT_WIDTH_PX = 412
        const val DEFAULT_VIEWPORT_HEIGHT_PX = 860
        private const val MAX_SCREENSHOT_WIDTH_PX = 640
        private const val JPEG_QUALITY = 76
        private const val PAGE_LOAD_TIMEOUT_MS = 8_000L
        private const val RENDER_SETTLE_DELAY_MS = 750L
        private const val TOTAL_CAPTURE_TIMEOUT_MS = 14_000L

        private val DOM_METRICS_JS = """
            (function() {
              try {
                var body = document.body;
                var docEl = document.documentElement;
                var txt = (body && body.innerText ? body.innerText : '').replace(/\s+/g, ' ').trim();
                var sw = Math.max(docEl ? docEl.scrollWidth : 0, body ? body.scrollWidth : 0);
                var cw = docEl ? docEl.clientWidth : window.innerWidth;
                var sh = Math.max(docEl ? docEl.scrollHeight : 0, body ? body.scrollHeight : 0);
                var ch = docEl ? docEl.clientHeight : window.innerHeight;
                var all = body ? body.querySelectorAll('*') : [];
                var visible = 0;
                for (var i = 0; i < all.length && i < 600; i++) {
                  var r = all[i].getBoundingClientRect();
                  if (r.width > 1 && r.height > 1) visible++;
                }
                var imgs = document.querySelectorAll('img');
                var broken = [];
                for (var j = 0; j < imgs.length && broken.length < 8; j++) {
                  if (imgs[j].complete && imgs[j].naturalWidth === 0) {
                    broken.push(imgs[j].getAttribute('src') || '(empty src)');
                  }
                }
                return JSON.stringify({
                  title: document.title || '',
                  bodyTextLength: txt.length,
                  bodyTextSample: txt.slice(0, 220),
                  scrollWidth: sw,
                  clientWidth: cw,
                  scrollHeight: sh,
                  clientHeight: ch,
                  hasHorizontalOverflow: sw > cw + 12,
                  visibleElementCount: visible,
                  blankPageLikely: (txt.length === 0 && visible <= 2),
                  brokenImages: broken
                });
              } catch (e) {
                return JSON.stringify({ title: '', bodyTextLength: 0, blankPageLikely: true });
              }
            })();
        """.trimIndent()

        internal fun isBenignResourceUrl(url: String): Boolean {
            val clean = url.substringBefore('?').substringBefore('#').lowercase()
            return clean.endsWith("/favicon.ico") ||
                clean.endsWith("favicon.ico") ||
                clean.endsWith("/robots.txt") ||
                clean.contains("apple-touch-icon") ||
                clean.endsWith(".map")
        }

        internal fun isLocalLoopbackUrl(url: String): Boolean {
            val lower = url.trim().lowercase()
            return lower.startsWith("http://127.0.0.1") ||
                lower.startsWith("https://127.0.0.1") ||
                lower.startsWith("http://localhost") ||
                lower.startsWith("https://localhost") ||
                lower.startsWith("http://[::1]")
        }

        internal fun isBlockingConsoleMessage(level: String, message: String): Boolean {
            if (!level.equals("ERROR", ignoreCase = true)) return false
            val lower = message.lowercase()
            if (lower.contains("favicon.ico")) return false
            return true
        }

        internal fun parseDomMetricsJson(rawEvalResult: String): PreviewDomMetrics {
            val cleaned = rawEvalResult.trim()
            if (cleaned.isEmpty() || cleaned == "null") return PreviewDomMetrics()
            // WebView.evaluateJavascript wraps returned Strings as JSON-escaped string literals
            val jsonText = if (cleaned.startsWith("\"") && cleaned.endsWith("\"")) {
                runCatching { JSONObject("{\"v\":$cleaned}").getString("v") }.getOrDefault(cleaned)
            } else {
                cleaned
            }
            return runCatching {
                val obj = JSONObject(jsonText)
                val brokenArr = obj.optJSONArray("brokenImages")
                val broken = mutableListOf<String>()
                if (brokenArr != null) {
                    for (i in 0 until brokenArr.length()) {
                        val s = brokenArr.optString(i).trim()
                        if (s.isNotEmpty()) broken.add(s)
                    }
                }
                PreviewDomMetrics(
                    title = obj.optString("title", ""),
                    bodyTextLength = obj.optInt("bodyTextLength", 0),
                    bodyTextSample = obj.optString("bodyTextSample", ""),
                    scrollWidth = obj.optInt("scrollWidth", 0),
                    clientWidth = obj.optInt("clientWidth", 0),
                    scrollHeight = obj.optInt("scrollHeight", 0),
                    clientHeight = obj.optInt("clientHeight", 0),
                    hasHorizontalOverflow = obj.optBoolean("hasHorizontalOverflow", false),
                    visibleElementCount = obj.optInt("visibleElementCount", 0),
                    blankPageLikely = obj.optBoolean("blankPageLikely", false),
                    brokenImages = broken
                )
            }.getOrDefault(PreviewDomMetrics())
        }
    }
}
