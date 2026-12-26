package com.example.runtime

import android.content.Context
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream

/**
 * Native embedded CPython 3.11 runtime powered by Chaquopy (signed `libpython3.11.so` bundled in APK)
 * plus a real PyPI pure-Python wheel installer (`pip`) for project-scoped `.pypackages`.
 */
class PythonRuntimeEngine(private val context: Context) {

    class CancellationHandle {
        val cancelled = AtomicBoolean(false)
        @Volatile
        var onCancel: (() -> Unit)? = null

        fun cancel() {
            if (cancelled.compareAndSet(false, true)) {
                runCatching { onCancel?.invoke() }
            }
        }
    }

    /**
     * Callable passed directly into Python (`codepilot_runner.py`) for real-time stdout/stderr streaming.
     */
    class PythonOutputEmitter(
        private val onLine: (String, Boolean) -> Unit,
        private val onUrlDetected: (String) -> Unit
    ) {
        fun emit(line: String, isError: Boolean) {
            onLine(line, isError)
            ShellCommandParser.detectLocalServerUrl(line)?.let(onUrlDetected)
        }
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val sharedSitePackagesDir: File
        get() = File(context.filesDir, "python_site_packages").apply { mkdirs() }

    private fun ensurePythonStarted(): Python {
        if (!Python.isStarted()) {
            Python.start(AndroidPlatform(context))
        }
        return Python.getInstance()
    }

    fun getEmbeddedPythonVersion(): Result<String> = runCatching {
        val py = ensurePythonStarted()
        val runner = py.getModule("codepilot_runner")
        runner.callAttr("get_version_string").toString()
    }

    /**
     * Executes `python` / `python3` commands using real embedded CPython 3.11.
     */
    suspend fun executePython(
        args: List<String>,
        workingDir: File,
        env: Map<String, String>,
        cancellation: CancellationHandle = CancellationHandle(),
        onLine: (String, Boolean) -> Unit,
        onUrlDetected: (String) -> Unit = {}
    ): Int = withContext(Dispatchers.IO) {
        if (args.isEmpty()) {
            onLine("Embedded Python interactive REPL is not supported in non-TTY mode. Use `python --version`, `python -c \"...\"`, `python <script.py>`, or `python -m <module>`.", true)
            return@withContext 2
        }

        val first = args.first()
        if (first == "-V" || first == "--version") {
            return@withContext getEmbeddedPythonVersion().fold(
                onSuccess = { v ->
                    onLine(v, false)
                    0
                },
                onFailure = { err ->
                    onLine("Failed to start embedded CPython runtime: ${err.message}", true)
                    1
                }
            )
        }

        if (first == "-h" || first == "--help") {
            onLine("Usage: python [option] [file | -c cmd | -m mod] [arg] ...", false)
            onLine("  -V, --version   print embedded CPython version", false)
            onLine("  -c cmd          execute Python code string", false)
            onLine("  -m mod          run library module as a script (e.g. http.server, unittest, json.tool)", false)
            return@withContext 0
        }

        // Special handling for `python -m pip ...`
        if (first == "-m" && args.getOrNull(1) == "pip") {
            return@withContext executePip(
                args = args.drop(2),
                workingDir = workingDir,
                onLine = onLine
            )
        }

        // Special handling for `python -m http.server [port]` so it runs cleanly with graceful Stop & Live Preview URL!
        if (first == "-m" && args.getOrNull(1) == "http.server") {
            return@withContext runEmbeddedPythonHttpServer(
                args = args.drop(2),
                workingDir = workingDir,
                env = env,
                cancellation = cancellation,
                onLine = onLine,
                onUrlDetected = onUrlDetected
            )
        }

        val py = try {
            ensurePythonStarted()
        } catch (t: Throwable) {
            onLine("Failed to initialize embedded CPython runtime: ${t.message}", true)
            return@withContext 1
        }

        val mode: String
        val target: String
        val extraArgs: List<String>

        when {
            first == "-c" -> {
                mode = "code"
                target = args.getOrNull(1) ?: ""
                extraArgs = args.drop(2)
            }
            first == "-m" -> {
                val mod = args.getOrNull(1)
                if (mod.isNullOrBlank()) {
                    onLine("python: argument expected for the -m option", true)
                    return@withContext 2
                }
                mode = "module"
                target = mod
                extraArgs = args.drop(2)
            }
            first.startsWith("-") -> {
                onLine("python: unrecognized option '$first'", true)
                return@withContext 2
            }
            else -> {
                mode = "file"
                target = first
                extraArgs = args.drop(1)
            }
        }

        val projectSite = File(workingDir, ".pypackages")
        val siteDirs = buildList {
            if (projectSite.exists()) add(projectSite.absolutePath)
            add(sharedSitePackagesDir.absolutePath)
        }

        val emitter = PythonOutputEmitter(onLine, onUrlDetected)
        val runner = py.getModule("codepilot_runner")
        val pyArgs = argsToPyList(py, extraArgs)
        val pySiteDirs = argsToPyList(py, siteDirs)
        val pyEnv = mapToPyDict(py, env)
        val emitCallback = PyObject.fromJava(emitter).get("emit")

        val cancelCallback: () -> Unit = {
            runCatching { runner.callAttr("request_cancel") }
        }
        cancellation.onCancel = cancelCallback
        if (cancellation.cancelled.get()) {
            onLine("Execution cancelled.", true)
            return@withContext 130
        }

        val timeoutSeconds = 30.0
        runCatching {
            val res = runner.callAttr(
                "execute_python",
                mode,
                target,
                pyArgs,
                workingDir.absolutePath,
                pySiteDirs,
                pyEnv,
                emitCallback,
                timeoutSeconds
            )
            res.toInt()
        }.getOrElse { err ->
            onLine("Python runtime error: ${err.message}", true)
            1
        }
    }

    /**
     * Runs a real CPython `http.server.ThreadingHTTPServer` in `workingDir` with instant shutdown on Stop
     * and automatic `http://127.0.0.1:<port>/` notification to Live Preview.
     */
    private suspend fun runEmbeddedPythonHttpServer(
        args: List<String>,
        workingDir: File,
        env: Map<String, String>,
        cancellation: CancellationHandle,
        onLine: (String, Boolean) -> Unit,
        onUrlDetected: (String) -> Unit
    ): Int = withContext(Dispatchers.IO) {
        val py = try {
            ensurePythonStarted()
        } catch (t: Throwable) {
            onLine("Failed to start embedded CPython runtime: ${t.message}", true)
            return@withContext 1
        }

        var port = 8000
        var directory = workingDir.absolutePath
        var i = 0
        while (i < args.size) {
            when (args[i]) {
                "-d", "--directory" -> {
                    val d = args.getOrNull(i + 1)
                    if (!d.isNullOrBlank()) {
                        val f = File(d)
                        directory = (if (f.isAbsolute) f else File(workingDir, d)).absolutePath
                        i++
                    }
                }
                "-b", "--bind" -> {
                    i++ // always bind loopback 127.0.0.1 for Android security
                }
                else -> {
                    args[i].toIntOrNull()?.takeIf { it in 1024..65535 }?.let { port = it }
                }
            }
            i++
        }

        // Verify port is free; if busy, pick a free ephemeral port and log honestly
        val boundPort = runCatching {
            ServerSocket(port, 5, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        }.getOrElse {
            ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        }
        if (boundPort != port) {
            onLine("Port $port is busy; bound to 127.0.0.1:$boundPort instead.", false)
        }

        // Run a real CPython ThreadingHTTPServer bound strictly to loopback 127.0.0.1 with clean stop event
        val stopHelperCode = """
import functools
import http.server
import threading

_cp_stop_flag = threading.Event()
_cp_httpd_ref = [None]

def start_server(directory, port, emit_fn):
    _cp_stop_flag.clear()
    class _Handler(http.server.SimpleHTTPRequestHandler):
        def log_message(self, format, *args):
            emit_fn(f"{self.address_string()} - {format % args}", False)
    handler = functools.partial(_Handler, directory=directory)
    httpd = http.server.ThreadingHTTPServer(("127.0.0.1", int(port)), handler)
    httpd.timeout = 0.3
    _cp_httpd_ref[0] = httpd
    emit_fn(f"Serving HTTP on 127.0.0.1 port {port} (http://127.0.0.1:{port}/) ...", False)
    try:
        while not _cp_stop_flag.is_set():
            httpd.handle_request()
    finally:
        httpd.server_close()
        _cp_httpd_ref[0] = None

def stop_server():
    _cp_stop_flag.set()
""".trimIndent()

        // Execute via a clean Python namespace dictionary
        val ns = py.getBuiltins().callAttr("dict")
        py.getBuiltins().callAttr("exec", stopHelperCode, ns)
        val startFn = ns.callAttr("get", "start_server")
        val stopFn = ns.callAttr("get", "stop_server")
        cancellation.onCancel = {
            runCatching { stopFn.call() }
        }
        val emitter = PythonOutputEmitter(onLine, onUrlDetected)
        val emitCallback = PyObject.fromJava(emitter).get("emit")
        onUrlDetected("http://127.0.0.1:$boundPort/")
        return@withContext runCatching {
            startFn.call(directory, boundPort, emitCallback)
            if (cancellation.cancelled.get()) 130 else 0
        }.getOrElse { err ->
            if (cancellation.cancelled.get()) 130 else {
                onLine("Python HTTP server error: ${err.message}", true)
                1
            }
        }
    }

    /**
     * Real pure-Python `pip` package manager backed by PyPI JSON API (`https://pypi.org/pypi/<pkg>/json`).
     * Installs pure-Python `.whl` wheels (`py3-none-any.whl`) with SHA-256 verification into `<project>/.pypackages`
     * and honestly rejects native C/Rust `.so` wheels that cannot be dynamically loaded on Android W^X.
     */
    suspend fun executePip(
        args: List<String>,
        workingDir: File,
        onLine: (String, Boolean) -> Unit
    ): Int = withContext(Dispatchers.IO) {
        val pyVersion = getEmbeddedPythonVersion().getOrDefault("Python 3.11").removePrefix("Python ").trim()
        val projectSite = File(workingDir, ".pypackages")

        if (args.isEmpty() || args.first() in setOf("-h", "--help")) {
            onLine("Usage: pip <command> [options]", false)
            onLine("  pip -V | --version          Show pip and embedded Python version", false)
            onLine("  pip install <pkg> [...]     Install pure-Python wheel(s) from PyPI into .pypackages", false)
            onLine("  pip install -r <file>       Install pure-Python packages listed in requirements.txt", false)
            onLine("  pip list                    List installed packages in .pypackages", false)
            onLine("  pip freeze                  Output installed packages in requirements format", false)
            onLine("  pip uninstall <pkg>         Remove an installed package", false)
            return@withContext 0
        }

        val cmd = args.first()
        if (cmd == "-V" || cmd == "--version") {
            onLine("pip 24.3-codepilot from ${projectSite.absolutePath} (python $pyVersion)", false)
            return@withContext 0
        }

        when (cmd) {
            "list", "freeze" -> {
                val installed = listInstalledPackages(projectSite)
                if (installed.isEmpty()) {
                    onLine("No third-party packages installed in ${projectSite.name} yet.", false)
                } else {
                    if (cmd == "list") {
                        onLine("Package                  Version", false)
                        onLine("------------------------ --------", false)
                        installed.forEach { (name, ver) ->
                            onLine(name.padEnd(25) + ver, false)
                        }
                    } else {
                        installed.forEach { (name, ver) -> onLine("$name==$ver", false) }
                    }
                }
                0
            }

            "install" -> {
                val specs = mutableListOf<String>()
                var i = 1
                while (i < args.size) {
                    val a = args[i]
                    if ((a == "-r" || a == "--requirement") && i + 1 < args.size) {
                        val reqFile = File(workingDir, args[i + 1])
                        if (!reqFile.exists()) {
                            onLine("ERROR: Could not open requirements file: ${args[i + 1]}", true)
                            return@withContext 1
                        }
                        reqFile.readLines()
                            .map { it.substringBefore('#').trim() }
                            .filter { it.isNotEmpty() && !it.startsWith("-") }
                            .forEach { specs.add(it) }
                        i += 2
                    } else if (!a.startsWith("-")) {
                        specs.add(a)
                        i++
                    } else {
                        i++
                    }
                }
                if (specs.isEmpty()) {
                    onLine("ERROR: You must give at least one requirement to install (e.g. `pip install requests`).", true)
                    return@withContext 2
                }
                projectSite.mkdirs()
                val visited = LinkedHashSet<String>()
                var failed = false
                for (spec in specs) {
                    val ok = installPyPiPackageRecursive(spec, projectSite, visited, depth = 0, onLine = onLine)
                    if (!ok) failed = true
                }
                if (failed) 1 else 0
            }

            "uninstall" -> {
                val targets = args.drop(1).filter { !it.startsWith("-") }
                if (targets.isEmpty()) {
                    onLine("ERROR: Specify package name(s) to uninstall.", true)
                    return@withContext 2
                }
                var removedAny = false
                for (rawName in targets) {
                    val norm = normalizePyPkgName(rawName)
                    val distDirs = projectSite.listFiles()?.filter {
                        it.name.endsWith(".dist-info") && normalizePyPkgName(it.name.substringBefore('-')) == norm
                    }.orEmpty()
                    if (distDirs.isEmpty()) {
                        onLine("WARNING: Skipping $rawName as it is not installed.", true)
                        continue
                    }
                    distDirs.forEach { distDir ->
                        val recordFile = File(distDir, "RECORD")
                        if (recordFile.exists()) {
                            recordFile.readLines().forEach { line ->
                                val rel = line.substringBefore(',').trim()
                                if (rel.isNotEmpty() && !rel.contains("..")) {
                                    runCatching { File(projectSite, rel).delete() }
                                }
                            }
                        }
                        distDir.deleteRecursively()
                    }
                    // Also delete matching package directory if empty or named directly
                    projectSite.listFiles()?.filter {
                        it.isDirectory && normalizePyPkgName(it.name) == norm
                    }?.forEach { it.deleteRecursively() }
                    onLine("Successfully uninstalled $rawName", false)
                    removedAny = true
                }
                if (removedAny) 0 else 1
            }

            else -> {
                onLine("pip: subcommand '$cmd' is not supported in embedded pure-Python mode. Supported: -V/--version, install, uninstall, list, freeze.", true)
                1
            }
        }
    }

    private fun installPyPiPackageRecursive(
        rawSpec: String,
        targetDir: File,
        visited: MutableSet<String>,
        depth: Int,
        onLine: (String, Boolean) -> Unit
    ): Boolean {
        if (depth > 8) return true
        // Strip environment markers (e.g. `; python_version < "3.8"` or `; extra == "dev"`)
        val markerPart = rawSpec.substringAfter(';', "").trim()
        if (markerPart.contains("extra ==", ignoreCase = true) ||
            markerPart.contains("sys_platform == 'win32'", ignoreCase = true) ||
            markerPart.contains("sys_platform == \"win32\"", ignoreCase = true) ||
            markerPart.contains("os_name == 'nt'", ignoreCase = true) ||
            markerPart.contains("platform_system == 'Windows'", ignoreCase = true)
        ) {
            return true
        }
        val cleanSpec = rawSpec.substringBefore(';').trim()
        val pkgName = cleanSpec.substringBefore("[").split(Regex("[=<>!~\\s]")).firstOrNull()?.trim().orEmpty()
        if (pkgName.isBlank()) return true
        val normName = normalizePyPkgName(pkgName)
        if (!visited.add(normName)) return true

        val pinnedVersion = Regex("==\\s*([A-Za-z0-9._+-]+)").find(cleanSpec)?.groupValues?.getOrNull(1)
        val metaUrl = if (pinnedVersion != null) {
            "https://pypi.org/pypi/$pkgName/$pinnedVersion/json"
        } else {
            "https://pypi.org/pypi/$pkgName/json"
        }

        onLine("Collecting $cleanSpec", false)
        val req = Request.Builder()
            .url(metaUrl)
            .header("Accept", "application/json")
            .header("User-Agent", "CodePilot-Android-Pip/1.8")
            .build()

        val metaJson = try {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    onLine("ERROR: Could not find package '$pkgName' on PyPI (HTTP ${resp.code}).", true)
                    return false
                }
                JSONObject(resp.body?.string().orEmpty())
            }
        } catch (e: Exception) {
            onLine("ERROR: Network failure fetching '$pkgName' from PyPI: ${e.message}", true)
            return false
        }

        val info = metaJson.optJSONObject("info")
        val resolvedVersion = info?.optString("version").orEmpty()
        val urls = metaJson.optJSONArray("urls")
        if (urls == null || urls.length() == 0) {
            onLine("ERROR: No downloadable distributions found for $pkgName $resolvedVersion.", true)
            return false
        }

        // Select pure-Python wheel (`none-any.whl`) — strictly compliant with Android W^X & Play DCL
        var chosenWheelUrl: String? = null
        var chosenSha256: String? = null
        var chosenFilename: String? = null
        for (idx in 0 until urls.length()) {
            val u = urls.optJSONObject(idx) ?: continue
            val packagetype = u.optString("packagetype")
            val filename = u.optString("filename")
            if (packagetype == "bdist_wheel" && filename.endsWith("-none-any.whl", ignoreCase = true)) {
                chosenWheelUrl = u.optString("url")
                chosenSha256 = u.optJSONObject("digests")?.optString("sha256")
                chosenFilename = filename
                break
            }
        }

        if (chosenWheelUrl.isNullOrBlank() || chosenFilename.isNullOrBlank()) {
            onLine(
                "ERROR: '$pkgName==$resolvedVersion' requires compiled native C/Rust extension binaries (no pure-Python `none-any.whl` available), " +
                    "which is not supported on-device. Use a pure-Python alternative, or run this build on a computer or CI.",
                true
            )
            return false
        }

        onLine("  Downloading $chosenFilename", false)
        val wheelReq = Request.Builder()
            .url(chosenWheelUrl)
            .header("User-Agent", "CodePilot-Android-Pip/1.8")
            .build()

        val wheelBytes = try {
            httpClient.newCall(wheelReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    onLine("ERROR: Failed to download wheel $chosenFilename (HTTP ${resp.code}).", true)
                    return false
                }
                resp.body?.bytes() ?: ByteArray(0)
            }
        } catch (e: Exception) {
            onLine("ERROR: Download failed for $chosenFilename: ${e.message}", true)
            return false
        }

        // Verify SHA-256 integrity
        if (!chosenSha256.isNullOrBlank()) {
            val actualHash = MessageDigest.getInstance("SHA-256")
                .digest(wheelBytes)
                .joinToString("") { "%02x".format(it) }
            if (!actualHash.equals(chosenSha256, ignoreCase = true)) {
                onLine("ERROR: SHA-256 integrity mismatch for $chosenFilename — aborting install.", true)
                return false
            }
        }

        // Extract wheel safely with canonical Zip-Slip protection
        val canonicalBase = targetDir.canonicalPath.trimEnd(File.separatorChar) + File.separatorChar
        try {
            ZipInputStream(BufferedInputStream(wheelBytes.inputStream())).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val outFile = File(targetDir, entry.name).canonicalFile
                    if (!outFile.path.startsWith(canonicalBase)) {
                        throw SecurityException("Blocked unsafe path in wheel: ${entry.name}")
                    }
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        FileOutputStream(outFile).use { fos ->
                            zis.copyTo(fos)
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        } catch (e: Exception) {
            onLine("ERROR: Failed extracting $chosenFilename: ${e.message}", true)
            return false
        }

        // Install pure-Python transitive dependencies
        val requires = info?.optJSONArray("requires_dist")
        var allDepsOk = true
        if (requires != null) {
            for (idx in 0 until requires.length()) {
                val depSpec = requires.optString(idx)
                if (depSpec.isNotBlank()) {
                    val ok = installPyPiPackageRecursive(depSpec, targetDir, visited, depth + 1, onLine)
                    if (!ok) allDepsOk = false
                }
            }
        }

        if (allDepsOk) {
            onLine("Successfully installed $pkgName-$resolvedVersion", false)
        }
        return allDepsOk
    }

    private fun listInstalledPackages(siteDir: File): List<Pair<String, String>> {
        if (!siteDir.exists() || !siteDir.isDirectory) return emptyList()
        return siteDir.listFiles()
            ?.filter { it.isDirectory && it.name.endsWith(".dist-info") }
            ?.mapNotNull { dir ->
                val stem = dir.name.removeSuffix(".dist-info")
                val dash = stem.lastIndexOf('-')
                if (dash > 0) stem.substring(0, dash) to stem.substring(dash + 1) else null
            }
            ?.sortedBy { it.first.lowercase() }
            .orEmpty()
    }

    private fun normalizePyPkgName(name: String): String =
        name.trim().lowercase().replace(Regex("[-_.]+"), "-")

    private fun argsToPyList(py: Python, items: List<String>): PyObject {
        val list = py.getBuiltins().callAttr("list")
        items.forEach { list.callAttr("append", it) }
        return list
    }

    private fun mapToPyDict(py: Python, map: Map<String, String>): PyObject {
        val dict = py.getBuiltins().callAttr("dict")
        map.forEach { (k, v) -> dict.callAttr("__setitem__", k, v) }
        return dict
    }
}
