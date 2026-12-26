package com.example.runtime

import com.example.data.local.ProjectEntity
import com.example.filesystem.WorkspaceFileSystem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder

data class PreviewServerState(
    val isRunning: Boolean = false,
    val port: Int = 0,
    val url: String = "",
    val entryFile: String = "index.html",
    val error: String? = null
)

/**
 * Embedded local loopback (127.0.0.1) HTTP server for live previewing static web projects
 * (HTML/CSS/JS and built dist/ or build/ bundles) inside CodePilot's Preview pane.
 */
class LivePreviewServer(private val fileSystem: WorkspaceFileSystem) {

    private var scope: CoroutineScope? = null
    private var serverSocket: ServerSocket? = null
    private var rootDir: File? = null

    suspend fun start(project: ProjectEntity, entryFile: String = "index.html"): Result<PreviewServerState> =
        withContext(Dispatchers.IO) {
            runCatching {
                stop()
                val resolvedDir = fileSystem.ensurePosixWorkingDir(project).getOrThrow()
                rootDir = resolvedDir
                val socket = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
                serverSocket = socket
                val port = socket.localPort
                val cleanEntry = entryFile.trim().removePrefix("/").ifBlank { "index.html" }

                val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                scope = serverScope
                serverScope.launch {
                    while (!socket.isClosed) {
                        val client = runCatching { socket.accept() }.getOrNull() ?: break
                        launch { handleClient(client, resolvedDir, cleanEntry) }
                    }
                }

                PreviewServerState(
                    isRunning = true,
                    port = port,
                    url = "http://127.0.0.1:$port/$cleanEntry",
                    entryFile = cleanEntry
                )
            }
        }

    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { scope?.cancel() }
        scope = null
    }

    private fun handleClient(client: Socket, baseDir: File, defaultEntry: String) {
        client.use { sock ->
            runCatching {
                sock.soTimeout = SOCKET_READ_TIMEOUT_MS
                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                val requestLine = reader.readLine() ?: return
                val parts = requestLine.split(" ")
                val method = parts.getOrNull(0)?.uppercase().orEmpty()
                if (method != "GET" && method != "HEAD") {
                    writeTextResponse(sock, 405, "text/plain; charset=utf-8", "Method Not Allowed", sendBody = true)
                    return
                }
                val isHead = method == "HEAD"
                val rawPath = parts.getOrNull(1)?.substringBefore('?') ?: "/"
                val decoded = decodeUrlPath(rawPath).removePrefix("/")
                val relPath = decoded.ifBlank { defaultEntry }

                val canonicalRoot = baseDir.canonicalFile
                var target = File(canonicalRoot, relPath).canonicalFile
                if (!isWithinRoot(target, canonicalRoot)) {
                    writeTextResponse(sock, 403, "text/plain; charset=utf-8", "Forbidden", sendBody = !isHead)
                    return
                }
                if (target.isDirectory) {
                    target = File(target, "index.html").canonicalFile
                    if (!isWithinRoot(target, canonicalRoot)) {
                        writeTextResponse(sock, 403, "text/plain; charset=utf-8", "Forbidden", sendBody = !isHead)
                        return
                    }
                }
                if (!target.exists() || !target.isFile) {
                    val resolvedModule = resolveExtensionlessModule(canonicalRoot, relPath)
                    val distFallback = File(canonicalRoot, "dist/$relPath").canonicalFile
                    target = when {
                        resolvedModule != null -> resolvedModule
                        distFallback.exists() && distFallback.isFile && isWithinRoot(distFallback, canonicalRoot) -> distFallback
                        else -> {
                            val safePath = escapeHtml(relPath)
                            writeTextResponse(
                                sock = sock,
                                code = 404,
                                contentType = "text/html; charset=utf-8",
                                body = "<h3>404 Not Found: $safePath</h3>",
                                sendBody = !isHead
                            )
                            return
                        }
                    }
                }
                val ext = target.name.substringAfterLast('.', "").lowercase()
                when {
                    OnDeviceJsxTsxTranspiler.needsTranspilation(target.name) -> {
                        val rawSource = target.readText(Charsets.UTF_8)
                        val transpiled = OnDeviceJsxTsxTranspiler.transpileModule(rawSource, target.name)
                        writeTextResponse(
                            sock = sock,
                            code = 200,
                            contentType = "application/javascript; charset=utf-8",
                            body = transpiled,
                            sendBody = !isHead
                        )
                    }
                    ext == "html" || ext == "htm" -> {
                        val rawHtml = target.readText(Charsets.UTF_8)
                        val enhanced = OnDeviceJsxTsxTranspiler.enhanceHtmlForModulePreview(rawHtml, canonicalRoot)
                        writeTextResponse(
                            sock = sock,
                            code = 200,
                            contentType = "text/html; charset=utf-8",
                            body = enhanced,
                            sendBody = !isHead
                        )
                    }
                    else -> writeFileResponse(sock, target, mimeTypeFor(target.name), sendBody = !isHead)
                }
            }
        }
    }

    private fun resolveExtensionlessModule(canonicalRoot: File, relPath: String): File? {
        val candidates = listOf(
            "$relPath.tsx",
            "$relPath.ts",
            "$relPath.jsx",
            "$relPath.js",
            "$relPath/index.tsx",
            "$relPath/index.ts",
            "$relPath/index.jsx",
            "$relPath/index.js"
        )
        for (cand in candidates) {
            val file = File(canonicalRoot, cand).canonicalFile
            if (file.exists() && file.isFile && isWithinRoot(file, canonicalRoot)) {
                return file
            }
        }
        return null
    }

    private fun writeTextResponse(
        sock: Socket,
        code: Int,
        contentType: String,
        body: String,
        sendBody: Boolean
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val out = sock.getOutputStream()
        out.write(buildHeaders(code, contentType, bytes.size.toLong()).toByteArray(Charsets.UTF_8))
        if (sendBody) {
            out.write(bytes)
        }
        out.flush()
    }

    private fun writeFileResponse(
        sock: Socket,
        file: File,
        contentType: String,
        sendBody: Boolean
    ) {
        val length = file.length()
        val out = sock.getOutputStream()
        out.write(buildHeaders(200, contentType, length).toByteArray(Charsets.UTF_8))
        if (sendBody) {
            file.inputStream().buffered().use { input ->
                input.copyTo(out, bufferSize = STREAM_BUFFER_BYTES)
            }
        }
        out.flush()
    }

    private fun buildHeaders(code: Int, contentType: String, contentLength: Long): String {
        val statusText = when (code) {
            200 -> "OK"
            403 -> "Forbidden"
            405 -> "Method Not Allowed"
            else -> "Not Found"
        }
        return buildString {
            append("HTTP/1.1 $code $statusText\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: $contentLength\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("Cache-Control: no-cache, no-store, must-revalidate\r\n")
            append("Connection: close\r\n\r\n")
        }
    }

    private fun mimeTypeFor(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "html", "htm" -> "text/html; charset=utf-8"
        "css" -> "text/css; charset=utf-8"
        "js", "mjs" -> "application/javascript; charset=utf-8"
        "json", "map" -> "application/json; charset=utf-8"
        "webmanifest" -> "application/manifest+json; charset=utf-8"
        "xml" -> "application/xml; charset=utf-8"
        "txt", "md", "csv" -> "text/plain; charset=utf-8"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "avif" -> "image/avif"
        "bmp" -> "image/bmp"
        "ico" -> "image/x-icon"
        "woff2" -> "font/woff2"
        "woff" -> "font/woff"
        "ttf" -> "font/ttf"
        "otf" -> "font/otf"
        "eot" -> "application/vnd.ms-fontobject"
        "mp3" -> "audio/mpeg"
        "wav" -> "audio/wav"
        "ogg" -> "audio/ogg"
        "m4a" -> "audio/mp4"
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        "pdf" -> "application/pdf"
        "wasm" -> "application/wasm"
        else -> "application/octet-stream"
    }

    companion object {
        private const val SOCKET_READ_TIMEOUT_MS = 10_000
        private const val STREAM_BUFFER_BYTES = 8 * 1024

        internal fun isWithinRoot(candidate: File, canonicalRoot: File): Boolean {
            val rootPath = canonicalRoot.canonicalPath
            val rootPrefix = rootPath.trimEnd(File.separatorChar) + File.separatorChar
            val candPath = candidate.canonicalPath
            return candPath == rootPath || candPath.startsWith(rootPrefix)
        }

        internal fun decodeUrlPath(rawPath: String): String {
            return runCatching {
                URLDecoder.decode(rawPath.replace("+", "%2B"), "UTF-8")
            }.getOrDefault(rawPath)
        }

        internal fun escapeHtml(text: String): String {
            val sb = StringBuilder(text.length + 16)
            for (ch in text) {
                when (ch) {
                    '&' -> sb.append("&amp;")
                    '<' -> sb.append("&lt;")
                    '>' -> sb.append("&gt;")
                    '"' -> sb.append("&quot;")
                    '\'' -> sb.append("&#39;")
                    else -> sb.append(ch)
                }
            }
            return sb.toString()
        }
    }
}
