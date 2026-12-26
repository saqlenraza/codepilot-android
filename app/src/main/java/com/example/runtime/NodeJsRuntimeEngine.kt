package com.example.runtime

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.define
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Lightweight native JavaScript + Node.js-compatible runtime powered by QuickJS-NG (`quickjs-kt`).
 *
 * Uses ~1.5 MB of native `.so` code (instead of 245 MB monolithic libnode) so the APK stays fast
 * to install on both physical Android devices and cloud emulators, while genuinely executing:
 * - ES2023 JavaScript (`async`/`await`, Promises, classes, BigInt, Map/Set, etc.)
 * - Node.js core APIs via [NodeJsBootstrapShim]: `process`, `console`, binary-safe `Buffer`,
 *   `require()` (CommonJS + `package.json` `"exports"`/`"main"` + `node_modules`),
 *   binary-safe `fs` & `fs/promises` (with `createReadStream`/`createWriteStream`), `path`, `os`,
 *   WHATWG `URL`/`URLSearchParams` & `url.parse`, binary-safe `crypto` (`createHash`, `createHmac`,
 *   `randomBytes`, `randomUUID`), `events`, `querystring`, `util`, `assert`,
 *   async `http.createServer().listen(...)` (real loopback 127.0.0.1 HTTP server with Live Preview integration),
 *   `http.get`/`http.request` & `https.get`/`https.request` (OkHttp client bridge),
 *   `fetch()`, and `setTimeout` / `setInterval`.
 */
class NodeJsRuntimeEngine {

    class CancellationHandle {
        private val cancelled = AtomicBoolean(false)
        @Volatile
        var onCancel: (() -> Unit)? = null

        fun isCancelled(): Boolean = cancelled.get()

        fun cancel() {
            if (cancelled.compareAndSet(false, true)) {
                runCatching { onCancel?.invoke() }
            }
        }
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun getEmbeddedNodeVersion(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val engineVer = QuickJs.create(Dispatchers.IO).use { qjs ->
                val check = qjs.evaluate<String>("typeof Object + ':' + (1 + 1)")
                require(check == "function:2") { "QuickJS self-check failed: $check" }
                qjs.version
            }
            "$NODE_COMPAT_VERSION (QuickJS $engineVer)"
        }
    }

    sealed class JsSyntaxCheckResult {
        data object Valid : JsSyntaxCheckResult()
        data class SyntaxError(val message: String) : JsSyntaxCheckResult()
        data class Unavailable(val reason: String) : JsSyntaxCheckResult()
    }

    /**
     * Compile-only JavaScript syntax check powered by QuickJS bytecode compilation
     * (never executes user code). Supports both CommonJS/classic scripts and ES modules.
     */
    suspend fun checkJsSyntaxOnly(fileName: String, source: String): JsSyntaxCheckResult = withContext(Dispatchers.IO) {
        val clean = stripShebang(source)
        if (clean.isBlank()) return@withContext JsSyntaxCheckResult.Valid
        val isMjs = fileName.endsWith(".mjs", ignoreCase = true)
        val looksLikeModule = isMjs || Regex("""(?m)^\s*(import\s+[\w*{'"(]|export\s+(default|const|let|var|function|async|class|\{|\*))""").containsMatchIn(clean)
        try {
            QuickJs.create(Dispatchers.IO).use { qjs ->
                fun tryCompile(asModule: Boolean): Throwable? = runCatching {
                    qjs.compile(code = clean, filename = fileName, asModule = asModule)
                }.exceptionOrNull()

                val firstErr = tryCompile(looksLikeModule)
                if (firstErr == null) return@withContext JsSyntaxCheckResult.Valid

                // Retry opposite script/module mode once for ambiguous .js files
                if (!isMjs && !fileName.endsWith(".cjs", ignoreCase = true)) {
                    val secondErr = tryCompile(!looksLikeModule)
                    if (secondErr == null) return@withContext JsSyntaxCheckResult.Valid
                }
                JsSyntaxCheckResult.SyntaxError(
                    firstErr.message?.trim()?.ifBlank { firstErr.javaClass.simpleName } ?: "JavaScript syntax error"
                )
            }
        } catch (ule: UnsatisfiedLinkError) {
            JsSyntaxCheckResult.Unavailable("QuickJS native library unavailable: ${ule.message ?: "JVM test environment"}")
        } catch (ncd: NoClassDefFoundError) {
            JsSyntaxCheckResult.Unavailable("QuickJS runtime unavailable: ${ncd.message ?: "missing class"}")
        } catch (t: Throwable) {
            JsSyntaxCheckResult.SyntaxError(t.message?.trim()?.ifBlank { t.javaClass.simpleName } ?: "JavaScript syntax error")
        }
    }

    suspend fun executeNode(
        args: List<String>,
        workingDir: File,
        env: Map<String, String>,
        cancellation: CancellationHandle = CancellationHandle(),
        onLine: (String, Boolean) -> Unit,
        onUrlDetected: (String) -> Unit = {}
    ): Int = withContext(Dispatchers.IO) {
        if (args.isEmpty()) {
            onLine(
                "Embedded Node interactive REPL is not supported in non-TTY mode. Use `node -v`, `node -e \"...\"`, or `node <script.js>`.",
                true
            )
            return@withContext 2
        }

        val first = args.first()
        if (first == "-v" || first == "--version") {
            return@withContext getEmbeddedNodeVersion().fold(
                onSuccess = { v -> onLine(v, false); 0 },
                onFailure = { err -> onLine("Failed to initialize embedded JS runtime: ${err.message}", true); 1 }
            )
        }

        if (first == "-h" || first == "--help") {
            onLine("Usage: node [options] [script.js | -e code | -p code | -c script.js] [args...]", false)
            onLine("  -v, --version      Print embedded Node-compatible runtime version", false)
            onLine("  -e, --eval <code>  Evaluate JavaScript code", false)
            onLine("  -p, --print <code> Evaluate and print result", false)
            onLine("  -c, --check <file> Syntax-check script without executing", false)
            return@withContext 0
        }

        var evalCode: String? = null
        var printEval = false
        var checkOnly = false
        var scriptFile: File? = null
        val scriptArgs = mutableListOf<String>()

        var i = 0
        while (i < args.size) {
            val a = args[i]
            when {
                (a == "-e" || a == "--eval") && evalCode == null && scriptFile == null -> {
                    evalCode = args.getOrNull(i + 1) ?: ""
                    i += 2
                }
                (a == "-p" || a == "--print") && evalCode == null && scriptFile == null -> {
                    evalCode = args.getOrNull(i + 1) ?: ""
                    printEval = true
                    i += 2
                }
                (a == "-c" || a == "--check") && scriptFile == null -> {
                    checkOnly = true
                    i++
                }
                a.startsWith("-") && scriptFile == null && evalCode == null -> {
                    i++
                }
                scriptFile == null && evalCode == null -> {
                    val candidate = File(a)
                    scriptFile = if (candidate.isAbsolute) candidate else File(workingDir, a)
                    scriptArgs.addAll(args.drop(i + 1))
                    break
                }
                else -> {
                    scriptArgs.add(a)
                    i++
                }
            }
        }

        if (evalCode == null && scriptFile == null) {
            onLine("node: missing script file or -e expression.", true)
            return@withContext 2
        }

        if (scriptFile != null && !scriptFile.exists()) {
            onLine("Error: Cannot find module '${scriptFile.absolutePath}'", true)
            return@withContext 1
        }

        if (checkOnly && scriptFile != null) {
            val source = scriptFile.readText(Charsets.UTF_8)
            return@withContext when (val res = checkJsSyntaxOnly(scriptFile.name, source)) {
                JsSyntaxCheckResult.Valid -> 0
                is JsSyntaxCheckResult.SyntaxError -> {
                    onLine("SyntaxError in ${scriptFile.name}: ${res.message}", true)
                    1
                }
                is JsSyntaxCheckResult.Unavailable -> {
                    onLine("Unable to syntax-check ${scriptFile.name}: ${res.reason}", true)
                    1
                }
            }
        }

        runScriptSession(
            workingDir = workingDir,
            scriptFile = scriptFile,
            evalCode = evalCode,
            printEval = printEval,
            scriptArgs = scriptArgs,
            env = env,
            cancellation = cancellation,
            onLine = onLine,
            onUrlDetected = onUrlDetected
        )
    }

    private suspend fun runScriptSession(
        workingDir: File,
        scriptFile: File?,
        evalCode: String?,
        printEval: Boolean,
        scriptArgs: List<String>,
        env: Map<String, String>,
        cancellation: CancellationHandle,
        onLine: (String, Boolean) -> Unit,
        onUrlDetected: (String) -> Unit
    ): Int {
        val exitCodeRef = AtomicInteger(0)
        val exitedRef = AtomicBoolean(false)
        var currentCwd = workingDir.canonicalFile

        val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val activeServers = ConcurrentHashMap<Int, ServerSocket>()
        val pendingHttpResponses = ConcurrentHashMap<Int, CompletableDeferred<String>>()
        val httpReqSeq = AtomicInteger(1)
        val eventLoopWakeup = Channel<Unit>(Channel.CONFLATED)
        val activeServerCount = AtomicInteger(0)
        val activeAsyncCount = AtomicInteger(0)
        val secureRandom = SecureRandom()

        fun wakeEventLoop() {
            eventLoopWakeup.trySend(Unit)
        }

        fun cancelPendingHttpResponses(reason: String) {
            val snapshot = pendingHttpResponses.entries.toList()
            pendingHttpResponses.clear()
            for ((_, deferred) in snapshot) {
                if (!deferred.isCompleted) {
                    deferred.completeExceptionally(IllegalStateException(reason))
                }
            }
        }

        fun resolvePath(raw: String): File {
            val f = File(raw)
            return if (f.isAbsolute) f else File(currentCwd, raw)
        }

        fun emitLine(text: String, isError: Boolean) {
            text.replace("\r\n", "\n").replace("\r", "\n").split("\n").forEach { line ->
                onLine(line, isError)
                ShellCommandParser.detectLocalServerUrl(line)?.let(onUrlDetected)
            }
        }

        cancellation.onCancel = {
            activeServers.values.forEach { runCatching { it.close() } }
            activeServers.clear()
            cancelPendingHttpResponses("Node execution cancelled")
            wakeEventLoop()
            sessionScope.cancel()
        }

        val qjs = QuickJs.create(Dispatchers.IO)
        try {
            // 1. Native Kotlin <-> QuickJS host bridge
            qjs.define("__cp") {
                function("out") { args ->
                    emitLine(args.getOrNull(0)?.toString().orEmpty(), false)
                }
                function("err") { args ->
                    emitLine(args.getOrNull(0)?.toString().orEmpty(), true)
                }
                function("exit") { args ->
                    val code = (args.getOrNull(0) as? Number)?.toInt() ?: 0
                    exitCodeRef.set(code)
                    exitedRef.set(true)
                    activeServers.values.forEach { runCatching { it.close() } }
                    activeServers.clear()
                    cancelPendingHttpResponses("Process exited with code $code")
                    wakeEventLoop()
                }
                function("cwd") { currentCwd.absolutePath }
                function("chdir") { args ->
                    val target = resolvePath(args.getOrNull(0)?.toString().orEmpty()).canonicalFile
                    if (!target.exists() || !target.isDirectory) {
                        throw IllegalArgumentException("ENOENT: no such directory '${target.absolutePath}'")
                    }
                    currentCwd = target
                    currentCwd.absolutePath
                }
                function("exists") { args ->
                    resolvePath(args.getOrNull(0)?.toString().orEmpty()).exists()
                }
                function("isDir") { args ->
                    resolvePath(args.getOrNull(0)?.toString().orEmpty()).isDirectory
                }
                function("isFile") { args ->
                    resolvePath(args.getOrNull(0)?.toString().orEmpty()).isFile
                }
                function("statJson") { args ->
                    val f = resolvePath(args.getOrNull(0)?.toString().orEmpty())
                    if (!f.exists()) {
                        JSONObject().put("exists", false).toString()
                    } else {
                        JSONObject()
                            .put("exists", true)
                            .put("isFile", f.isFile)
                            .put("isDirectory", f.isDirectory)
                            .put("size", f.length())
                            .put("mtimeMs", f.lastModified())
                            .toString()
                    }
                }
                function("readFile") { args ->
                    val f = resolvePath(args.getOrNull(0)?.toString().orEmpty())
                    if (!f.isFile) throw IllegalArgumentException("ENOENT: no such file '${f.absolutePath}'")
                    f.readText(Charsets.UTF_8)
                }
                function("readFileBase64") { args ->
                    val f = resolvePath(args.getOrNull(0)?.toString().orEmpty())
                    if (!f.isFile) throw IllegalArgumentException("ENOENT: no such file '${f.absolutePath}'")
                    NpmPackageManager.encodeBase64(f.readBytes())
                }
                function("writeFile") { args ->
                    val f = resolvePath(args.getOrNull(0)?.toString().orEmpty())
                    val data = args.getOrNull(1)?.toString().orEmpty()
                    f.parentFile?.mkdirs()
                    f.writeText(data, Charsets.UTF_8)
                    true
                }
                function("writeFileBase64") { args ->
                    val f = resolvePath(args.getOrNull(0)?.toString().orEmpty())
                    val b64 = args.getOrNull(1)?.toString().orEmpty()
                    f.parentFile?.mkdirs()
                    f.writeBytes(decodeBase64(b64))
                    true
                }
                function("appendFile") { args ->
                    val f = resolvePath(args.getOrNull(0)?.toString().orEmpty())
                    val data = args.getOrNull(1)?.toString().orEmpty()
                    f.parentFile?.mkdirs()
                    f.appendText(data, Charsets.UTF_8)
                    true
                }
                function("appendFileBase64") { args ->
                    val f = resolvePath(args.getOrNull(0)?.toString().orEmpty())
                    val b64 = args.getOrNull(1)?.toString().orEmpty()
                    f.parentFile?.mkdirs()
                    f.appendBytes(decodeBase64(b64))
                    true
                }
                function("mkdir") { args ->
                    val f = resolvePath(args.getOrNull(0)?.toString().orEmpty())
                    val recursive = args.getOrNull(1) as? Boolean ?: false
                    if (recursive) f.mkdirs() else f.mkdir()
                    true
                }
                function("readdir") { args ->
                    val f = resolvePath(args.getOrNull(0)?.toString().orEmpty())
                    if (!f.isDirectory) throw IllegalArgumentException("ENOTDIR: '${f.absolutePath}'")
                    val arr = JSONArray()
                    f.listFiles()?.sortedBy { it.name }?.forEach { arr.put(it.name) }
                    arr.toString()
                }
                function("unlink") { args ->
                    val f = resolvePath(args.getOrNull(0)?.toString().orEmpty())
                    if (f.exists()) f.delete() else false
                }
                function("rm") { args ->
                    val f = resolvePath(args.getOrNull(0)?.toString().orEmpty())
                    val recursive = args.getOrNull(1) as? Boolean ?: false
                    if (!f.exists()) true else if (recursive) f.deleteRecursively() else f.delete()
                }
                function("copyFile") { args ->
                    val src = resolvePath(args.getOrNull(0)?.toString().orEmpty())
                    val dst = resolvePath(args.getOrNull(1)?.toString().orEmpty())
                    dst.parentFile?.mkdirs()
                    src.copyTo(dst, overwrite = true)
                    true
                }
                function("rename") { args ->
                    val src = resolvePath(args.getOrNull(0)?.toString().orEmpty())
                    val dst = resolvePath(args.getOrNull(1)?.toString().orEmpty())
                    dst.parentFile?.mkdirs()
                    src.renameTo(dst)
                }
                function("realpath") { args ->
                    resolvePath(args.getOrNull(0)?.toString().orEmpty()).canonicalPath
                }
                function("hashBase64") { args ->
                    val algoRaw = args.getOrNull(0)?.toString()?.lowercase().orEmpty()
                    val dataB64 = args.getOrNull(1)?.toString().orEmpty()
                    val jAlgo = when (algoRaw) {
                        "sha256", "sha-256" -> "SHA-256"
                        "sha512", "sha-512" -> "SHA-512"
                        "sha384", "sha-384" -> "SHA-384"
                        "sha1", "sha-1" -> "SHA-1"
                        "md5" -> "MD5"
                        else -> algoRaw.uppercase()
                    }
                    val digest = MessageDigest.getInstance(jAlgo).digest(decodeBase64(dataB64))
                    NpmPackageManager.encodeBase64(digest)
                }
                function("hmacBase64") { args ->
                    val algoRaw = args.getOrNull(0)?.toString()?.lowercase().orEmpty()
                    val keyB64 = args.getOrNull(1)?.toString().orEmpty()
                    val dataB64 = args.getOrNull(2)?.toString().orEmpty()
                    val jAlgo = when (algoRaw) {
                        "sha256", "sha-256" -> "HmacSHA256"
                        "sha512", "sha-512" -> "HmacSHA512"
                        "sha384", "sha-384" -> "HmacSHA384"
                        "sha1", "sha-1" -> "HmacSHA1"
                        "md5" -> "HmacMD5"
                        else -> "Hmac" + algoRaw.replace("-", "").uppercase()
                    }
                    val rawKey = decodeBase64(keyB64)
                    val safeKey = if (rawKey.isEmpty()) ByteArray(1) else rawKey
                    val mac = Mac.getInstance(jAlgo)
                    mac.init(SecretKeySpec(safeKey, jAlgo))
                    NpmPackageManager.encodeBase64(mac.doFinal(decodeBase64(dataB64)))
                }
                function("randomBytesBase64") { args ->
                    val count = ((args.getOrNull(0) as? Number)?.toInt() ?: 16).coerceIn(0, 1_048_576)
                    val bytes = ByteArray(count)
                    if (count > 0) secureRandom.nextBytes(bytes)
                    NpmPackageManager.encodeBase64(bytes)
                }
                function("randomUUID") { UUID.randomUUID().toString() }
                function("nowMs") { System.currentTimeMillis().toDouble() }
                asyncFunction("sleep") { args ->
                    val ms = ((args.getOrNull(0) as? Number)?.toLong() ?: 0L).coerceAtLeast(0L)
                    activeAsyncCount.incrementAndGet()
                    try {
                        delay(ms)
                        true
                    } finally {
                        activeAsyncCount.decrementAndGet()
                        wakeEventLoop()
                    }
                }
                asyncFunction("httpFetch") { args ->
                    val url = args.getOrNull(0)?.toString().orEmpty()
                    val method = args.getOrNull(1)?.toString()?.uppercase().orEmpty().ifBlank { "GET" }
                    val headersJson = args.getOrNull(2)?.toString().orEmpty()
                    val bodyStr = args.getOrNull(3)?.toString()
                    activeAsyncCount.incrementAndGet()
                    try {
                        withContext(Dispatchers.IO) {
                            val reqBuilder = Request.Builder().url(url)
                            var contentType: String? = null
                            if (headersJson.isNotBlank()) {
                                runCatching {
                                    val hObj = JSONObject(headersJson)
                                    hObj.keys().forEach { k ->
                                        val v = hObj.optString(k)
                                        if (k.equals("content-type", ignoreCase = true)) contentType = v
                                        reqBuilder.header(k, v)
                                    }
                                }
                            }
                            if (method in setOf("POST", "PUT", "PATCH", "DELETE") && bodyStr != null) {
                                reqBuilder.method(
                                    method,
                                    bodyStr.toRequestBody((contentType ?: "text/plain; charset=utf-8").toMediaTypeOrNull())
                                )
                            } else if (method != "GET" && method != "HEAD") {
                                reqBuilder.method(method, ByteArray(0).toRequestBody(null))
                            } else {
                                reqBuilder.method(method, null)
                            }
                            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                                val respHeaders = JSONObject()
                                resp.headers.names().forEach { name ->
                                    respHeaders.put(name.lowercase(), resp.header(name).orEmpty())
                                }
                                val respBytes = resp.body?.bytes() ?: ByteArray(0)
                                JSONObject()
                                    .put("status", resp.code)
                                    .put("statusText", resp.message)
                                    .put("ok", resp.isSuccessful)
                                    .put("headers", respHeaders)
                                    .put("bodyBase64", NpmPackageManager.encodeBase64(respBytes))
                                    .put("body", respBytes.toString(Charsets.UTF_8))
                                    .toString()
                            }
                        }
                    } finally {
                        activeAsyncCount.decrementAndGet()
                        wakeEventLoop()
                    }
                }
                function("finishHttpResponse") { args ->
                    val reqId = (args.getOrNull(0) as? Number)?.toInt() ?: return@function false
                    val respJson = args.getOrNull(1)?.toString().orEmpty()
                    pendingHttpResponses.remove(reqId)?.complete(respJson)
                    true
                }
                function("startHttpServer") { args ->
                    val serverId = (args.getOrNull(0) as? Number)?.toInt() ?: 1
                    val requestedPort = ((args.getOrNull(1) as? Number)?.toInt() ?: 3000).coerceIn(0, 65535)
                    val ss = try {
                        ServerSocket(requestedPort, 20, InetAddress.getByName("127.0.0.1"))
                    } catch (_: Exception) {
                        ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"))
                    }
                    val actualPort = ss.localPort
                    activeServers[serverId] = ss
                    activeServerCount.incrementAndGet()
                    onUrlDetected("http://127.0.0.1:$actualPort/")

                    sessionScope.launch {
                        try {
                            while (!ss.isClosed && !cancellation.isCancelled() && !exitedRef.get()) {
                                val client = try {
                                    ss.accept()
                                } catch (_: Exception) {
                                    break
                                }
                                launch {
                                    handleHttpClient(client, serverId, qjs, pendingHttpResponses, httpReqSeq)
                                }
                            }
                        } finally {
                            runCatching { ss.close() }
                            activeServers.remove(serverId)
                            activeServerCount.decrementAndGet()
                            wakeEventLoop()
                        }
                    }
                    actualPort
                }
                function("stopHttpServer") { args ->
                    val serverId = (args.getOrNull(0) as? Number)?.toInt() ?: 1
                    activeServers.remove(serverId)?.let { runCatching { it.close() } }
                    wakeEventLoop()
                    true
                }
            }

            // 2. Inject Node-compatible standard runtime shim
            val argvJson = JSONArray().apply {
                put("node")
                put(scriptFile?.absolutePath ?: "[eval]")
                scriptArgs.forEach { put(it) }
            }.toString()
            val envJson = JSONObject().apply {
                env.forEach { (k, v) -> put(k, v) }
            }.toString()

            qjs.evaluate<Any?>(NodeJsBootstrapShim.build(argvJson, envJson, NODE_COMPAT_VERSION))

            // 3. Execute script or eval expression
            if (evalCode != null) {
                if (printEval) {
                    qjs.evaluate<Any?>(
                        """
                        (async () => {
                          const __r = eval(${JSONObject.quote(evalCode)});
                          const __resolved = (__r && typeof __r.then === 'function') ? await __r : __r;
                          console.log(__resolved);
                        })();
                        """.trimIndent()
                    )
                } else {
                    qjs.evaluate<Any?>(evalCode)
                }
            } else if (scriptFile != null) {
                val absPath = scriptFile.canonicalPath
                qjs.evaluate<Any?>(
                    """
                    globalThis.__cpRunMain(${JSONObject.quote(absPath)});
                    """.trimIndent()
                )
            }

            // 4. Keep event loop alive while HTTP servers or async timers/fetches are active
            while (!cancellation.isCancelled() && !exitedRef.get()) {
                if (activeServerCount.get() > 0 || activeAsyncCount.get() > 0) {
                    eventLoopWakeup.receive()
                    continue
                }
                // Drain pending microtasks on the JS thread; if they schedule new async work, continue loop
                runCatching {
                    qjs.evaluate<Any?>("new Promise(r => Promise.resolve().then(r))")
                }
                if (activeServerCount.get() == 0 && activeAsyncCount.get() == 0) {
                    break
                }
            }

            if (cancellation.isCancelled() && !exitedRef.get()) {
                exitCodeRef.set(130)
            }
            return exitCodeRef.get()
        } catch (t: Throwable) {
            val msg = t.message ?: t.javaClass.simpleName
            if (!msg.contains("__CODEPILOT_PROCESS_EXIT__") && !cancellation.isCancelled()) {
                emitLine(msg, true)
                if (!exitedRef.get()) exitCodeRef.set(1)
            }
            return if (cancellation.isCancelled() && !exitedRef.get()) 130 else exitCodeRef.get()
        } finally {
            activeServers.values.forEach { runCatching { it.close() } }
            activeServers.clear()
            cancelPendingHttpResponses("Node session closed")
            eventLoopWakeup.close()
            sessionScope.cancel()
            runCatching { qjs.close() }
        }
    }

    private suspend fun handleHttpClient(
        socket: Socket,
        serverId: Int,
        qjs: QuickJs,
        pendingHttpResponses: ConcurrentHashMap<Int, CompletableDeferred<String>>,
        httpReqSeq: AtomicInteger
    ) {
        val reqId = httpReqSeq.getAndIncrement()
        try {
            socket.soTimeout = 15_000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            val method = parts.getOrNull(0) ?: "GET"
            val urlPath = parts.getOrNull(1) ?: "/"

            val headers = JSONObject()
            var contentLength = 0
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    val k = line.substring(0, colon).trim().lowercase()
                    val v = line.substring(colon + 1).trim()
                    headers.put(k, v)
                    if (k == "content-length") contentLength = v.toIntOrNull() ?: 0
                }
            }
            val bodyChars = if (contentLength > 0 && contentLength <= 1_048_576) {
                val buf = CharArray(contentLength)
                var total = 0
                while (total < contentLength) {
                    val n = reader.read(buf, total, contentLength - total)
                    if (n <= 0) break
                    total += n
                }
                String(buf, 0, total)
            } else {
                ""
            }

            val reqPayload = JSONObject()
                .put("method", method)
                .put("url", urlPath)
                .put("headers", headers)
                .put("body", bodyChars)
                .toString()

            val responseDeferred = CompletableDeferred<String>()
            pendingHttpResponses[reqId] = responseDeferred

            val respJsonStr = try {
                qjs.evaluate<Any?>(
                    "globalThis.__cpDispatchHttpRequest($serverId, $reqId, ${JSONObject.quote(reqPayload)})"
                )
                withTimeout(15_000L) {
                    responseDeferred.await()
                }
            } catch (err: Throwable) {
                JSONObject()
                    .put("status", 500)
                    .put("statusMessage", "Internal Server Error")
                    .put("headers", JSONObject().put("content-type", "text/plain; charset=utf-8"))
                    .put("body", "Internal Server Error: ${err.message}")
                    .toString()
            } finally {
                pendingHttpResponses.remove(reqId)
            }

            val respObj = runCatching { JSONObject(respJsonStr) }.getOrElse {
                JSONObject().put("status", 200).put("body", respJsonStr)
            }
            val status = respObj.optInt("status", 200)
            val statusMsg = respObj.optString("statusMessage", "").ifBlank { statusTextFor(status) }
            val bodyBytes = if (respObj.has("bodyBase64")) {
                decodeBase64(respObj.optString("bodyBase64", ""))
            } else {
                respObj.optString("body", "").toByteArray(Charsets.UTF_8)
            }
            val respHeaders = respObj.optJSONObject("headers") ?: JSONObject()

            val out: OutputStream = socket.getOutputStream()
            val headerSb = StringBuilder()
            headerSb.append("HTTP/1.1 $status $statusMsg\r\n")
            var hasContentType = false
            respHeaders.keys().forEach { k ->
                if (k.equals("content-type", ignoreCase = true)) hasContentType = true
                if (!k.equals("content-length", ignoreCase = true) && !k.equals("connection", ignoreCase = true)) {
                    headerSb.append("$k: ${respHeaders.optString(k)}\r\n")
                }
            }
            if (!hasContentType) {
                headerSb.append("Content-Type: text/html; charset=utf-8\r\n")
            }
            headerSb.append("Content-Length: ${bodyBytes.size}\r\n")
            headerSb.append("Connection: close\r\n\r\n")
            out.write(headerSb.toString().toByteArray(Charsets.UTF_8))
            out.write(bodyBytes)
            out.flush()
        } catch (_: Exception) {
            // Client closed connection
        } finally {
            pendingHttpResponses.remove(reqId)
            runCatching { socket.close() }
        }
    }

    private fun statusTextFor(code: Int): String = when (code) {
        100 -> "Continue"
        101 -> "Switching Protocols"
        200 -> "OK"
        201 -> "Created"
        202 -> "Accepted"
        204 -> "No Content"
        206 -> "Partial Content"
        301 -> "Moved Permanently"
        302 -> "Found"
        303 -> "See Other"
        304 -> "Not Modified"
        307 -> "Temporary Redirect"
        308 -> "Permanent Redirect"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        408 -> "Request Timeout"
        409 -> "Conflict"
        410 -> "Gone"
        413 -> "Payload Too Large"
        415 -> "Unsupported Media Type"
        418 -> "I'm a Teapot"
        422 -> "Unprocessable Entity"
        429 -> "Too Many Requests"
        500 -> "Internal Server Error"
        501 -> "Not Implemented"
        502 -> "Bad Gateway"
        503 -> "Service Unavailable"
        504 -> "Gateway Timeout"
        else -> "OK"
    }

    private fun stripShebang(source: String): String =
        if (source.startsWith("#!")) source.substringAfter('\n', "") else source

    companion object {
        const val NODE_COMPAT_VERSION = "v20.18.0-codepilot"

        private val B64_DECODE = IntArray(128) { -1 }.apply {
            val alpha = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
            for (i in alpha.indices) this[alpha[i].code] = i
        }

        fun decodeBase64(input: String): ByteArray {
            val clean = input.replace(Regex("\\s+"), "")
            val out = ArrayList<Byte>((clean.length * 3) / 4)
            var i = 0
            while (i + 3 < clean.length) {
                val c0 = clean[i].code.let { if (it < 128) B64_DECODE[it] else -1 }
                val c1 = clean[i + 1].code.let { if (it < 128) B64_DECODE[it] else -1 }
                val c2 = if (clean[i + 2] == '=') -2 else clean[i + 2].code.let { if (it < 128) B64_DECODE[it] else -1 }
                val c3 = if (clean[i + 3] == '=') -2 else clean[i + 3].code.let { if (it < 128) B64_DECODE[it] else -1 }
                if (c0 < 0 || c1 < 0) break
                out.add(((c0 shl 2) or (c1 ushr 4)).toByte())
                if (c2 >= 0) {
                    out.add((((c1 and 0xF) shl 4) or (c2 ushr 2)).toByte())
                    if (c3 >= 0) {
                        out.add((((c2 and 0x3) shl 6) or c3).toByte())
                    }
                }
                i += 4
            }
            return out.toByteArray()
        }
    }
}
