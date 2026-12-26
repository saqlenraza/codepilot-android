package com.example.runtime

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/**
 * Real npm-compatible package manager and script runner backed by `https://registry.npmjs.org`
 * and CodePilot's embedded QuickJS-NG Node-compatible runtime.
 *
 * - Downloads real `.tgz` tarballs from npmjs.org, verifies SHA-1/SHA-512 integrity,
 *   and safely extracts into `<project>/node_modules/<pkg>` (with Tar-Slip confinement).
 * - Resolves SemVer ranges and transitive dependencies, updates `package.json` & `package-lock.json`.
 * - Runs `npm run <script>`, `npm start`, `npm test`, and `npx <bin>` against real `package.json` scripts.
 * - Honestly warns on native C/C++ addons (`binding.gyp`, `@esbuild`, `swc`, `sharp`, etc.) that
 *   cannot compile or execute native ELF binaries under Android W^X / Bionic libc.
 */
class NpmPackageManager(
    private val nodeEngine: NodeJsRuntimeEngine
) {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    data class InstalledPackageInfo(
        val name: String,
        val version: String,
        val hasNativeAddon: Boolean
    )

    suspend fun executeNpm(
        args: List<String>,
        workingDir: File,
        env: Map<String, String>,
        runSubCommand: suspend (String, File, Map<String, String>) -> Int,
        onLine: (String, Boolean) -> Unit
    ): Int = withContext(Dispatchers.IO) {
        if (args.isEmpty() || args.first() in setOf("-h", "--help", "help")) {
            onLine("Usage: npm <command> [args] (CodePilot embedded npm)", false)
            onLine("  npm -v | --version              Print embedded npm version", false)
            onLine("  npm init [-y]                   Create package.json in current directory", false)
            onLine("  npm install [pkg[@ver]...]      Install dependencies from registry.npmjs.org (aliases: i, add)", false)
            onLine("  npm uninstall <pkg>             Remove package from node_modules & package.json (aliases: rm, remove, un)", false)
            onLine("  npm list                        Show installed packages (alias: ls)", false)
            onLine("  npm run <script>                Run script defined in package.json (alias: run-script)", false)
            onLine("  npm start | npm test            Run start / test script from package.json (alias: t)", false)
            return@withContext 0
        }

        val cmd = args.first()
        if (cmd == "-v" || cmd == "--version") {
            val nodeVer = nodeEngine.getEmbeddedNodeVersion().getOrNull()
            if (nodeVer == null) {
                onLine("npm: embedded Node.js runtime failed to initialize.", true)
                return@withContext 1
            }
            onLine("$NPM_COMPAT_VERSION (node $nodeVer)", false)
            return@withContext 0
        }

        when (cmd) {
            "init" -> handleInit(workingDir, onLine)
            "install", "i", "add" -> handleInstall(args.drop(1), workingDir, onLine)
            "uninstall", "rm", "remove", "un" -> handleUninstall(args.drop(1), workingDir, onLine)
            "list", "ls" -> handleList(workingDir, onLine)
            "run", "run-script" -> {
                val scriptName = args.getOrNull(1)
                if (scriptName.isNullOrBlank()) {
                    return@withContext printAvailableScripts(workingDir, onLine)
                }
                val extraArgs = args.drop(2).filterNot { it == "--" }
                handleRunScript(scriptName, extraArgs, workingDir, env, runSubCommand, onLine)
            }
            "start" -> handleRunScript("start", args.drop(1), workingDir, env, runSubCommand, onLine)
            "test", "t" -> handleRunScript("test", args.drop(1), workingDir, env, runSubCommand, onLine)
            else -> {
                onLine(
                    "npm: subcommand '$cmd' is not supported in CodePilot's embedded npm client. Supported: -v/--version, init, install (i/add), uninstall (rm/remove/un), list (ls), run (run-script), start, test (t).",
                    true
                )
                1
            }
        }
    }

    /**
     * Resolves and runs a JS binary from `node_modules/.bin` or a package's `"bin"` entry via real Node.js.
     */
    fun resolveLocalBinScript(commandName: String, workingDir: File): File? {
        val nodeModules = File(workingDir, "node_modules")
        if (!nodeModules.isDirectory) return null

        // Check direct .bin metadata file created by NpmPackageManager
        val binMeta = File(File(nodeModules, ".bin"), "$commandName.cpbin")
        if (binMeta.isFile) {
            val relTarget = binMeta.readText().trim()
            val candidate = File(nodeModules, relTarget)
            if (candidate.isFile) return candidate
        }

        // Fallback scan of top-level & scoped packages' package.json "bin" entries
        val pkgDirs = mutableListOf<File>()
        nodeModules.listFiles()?.forEach { child ->
            if (!child.isDirectory || child.name.startsWith(".")) return@forEach
            if (child.name.startsWith("@")) {
                child.listFiles()?.filter { it.isDirectory }?.let { pkgDirs.addAll(it) }
            } else {
                pkgDirs.add(child)
            }
        }
        for (dir in pkgDirs) {
            val pkgJsonFile = File(dir, "package.json")
            if (!pkgJsonFile.isFile) continue
            val obj = runCatching { JSONObject(pkgJsonFile.readText()) }.getOrNull() ?: continue
            val binVal = obj.opt("bin") ?: continue
            val targetRel: String? = when (binVal) {
                is String -> if (obj.optString("name").substringAfterLast('/') == commandName) binVal else null
                is JSONObject -> binVal.optString(commandName).takeIf { it.isNotBlank() }
                else -> null
            }
            if (!targetRel.isNullOrBlank()) {
                val targetFile = File(dir, targetRel)
                if (targetFile.isFile) return targetFile
            }
        }
        return null
    }

    private fun handleInit(workingDir: File, onLine: (String, Boolean) -> Unit): Int {
        val pkgFile = File(workingDir, "package.json")
        if (pkgFile.exists()) {
            onLine("package.json already exists in ${workingDir.name}.", false)
            return 0
        }
        val safeName = workingDir.name.lowercase().replace(Regex("[^a-z0-9._-]"), "-").ifBlank { "my-app" }
        val json = JSONObject()
            .put("name", safeName)
            .put("version", "1.0.0")
            .put("description", "")
            .put("main", "index.js")
            .put(
                "scripts",
                JSONObject()
                    .put("start", "node index.js")
                    .put("dev", "node index.js")
                    .put("build", "node -e \"console.log('Build script ready')\"")
            )
            .put("dependencies", JSONObject())
        pkgFile.writeText(json.toString(2) + "\n", Charsets.UTF_8)
        onLine("Wrote ${pkgFile.absolutePath}", false)
        return 0
    }

    private fun handleList(workingDir: File, onLine: (String, Boolean) -> Unit): Int {
        val nodeModules = File(workingDir, "node_modules")
        if (!nodeModules.isDirectory) {
            onLine("${workingDir.name} (empty — no node_modules installed)", false)
            return 0
        }
        val installed = mutableListOf<Pair<String, String>>()
        nodeModules.listFiles()?.sortedBy { it.name }?.forEach { child ->
            if (!child.isDirectory || child.name.startsWith(".")) return@forEach
            if (child.name.startsWith("@")) {
                child.listFiles()?.sortedBy { it.name }?.forEach { scoped ->
                    readPkgVersion(scoped)?.let { installed.add("${child.name}/${scoped.name}" to it) }
                }
            } else {
                readPkgVersion(child)?.let { installed.add(child.name to it) }
            }
        }
        onLine("${workingDir.name}@${readPkgVersion(workingDir) ?: "1.0.0"} ${workingDir.absolutePath}", false)
        if (installed.isEmpty()) {
            onLine("└── (empty)", false)
        } else {
            installed.forEachIndexed { idx, (name, ver) ->
                val branch = if (idx == installed.lastIndex) "└──" else "├──"
                onLine("$branch $name@$ver", false)
            }
        }
        return 0
    }

    private fun handleUninstall(args: List<String>, workingDir: File, onLine: (String, Boolean) -> Unit): Int {
        val targets = args.filter { !it.startsWith("-") }
        if (targets.isEmpty()) {
            onLine("npm uninstall: specify at least one package name.", true)
            return 1
        }
        val nodeModules = File(workingDir, "node_modules")
        val pkgFile = File(workingDir, "package.json")
        val pkgJson = if (pkgFile.isFile) runCatching { JSONObject(pkgFile.readText()) }.getOrNull() else null
        var removedCount = 0
        for (pkg in targets) {
            val dir = File(nodeModules, pkg)
            if (dir.exists()) {
                dir.deleteRecursively()
                removedCount++
                onLine("removed $pkg", false)
            } else {
                onLine("npm warn: package '$pkg' not found in node_modules", true)
            }
            pkgJson?.optJSONObject("dependencies")?.remove(pkg)
            pkgJson?.optJSONObject("devDependencies")?.remove(pkg)
        }
        if (pkgJson != null) {
            pkgFile.writeText(pkgJson.toString(2) + "\n", Charsets.UTF_8)
        }
        onLine("removed $removedCount package(s)", false)
        return 0
    }

    private fun handleInstall(
        args: List<String>,
        workingDir: File,
        onLine: (String, Boolean) -> Unit
    ): Int {
        val saveDev = "-D" in args || "--save-dev" in args
        val requestedSpecs = args.filter { !it.startsWith("-") }
        val pkgFile = File(workingDir, "package.json")
        val pkgJson: JSONObject = if (pkgFile.isFile) {
            runCatching { JSONObject(pkgFile.readText()) }.getOrElse {
                onLine("npm ERR! Invalid package.json: ${it.message}", true)
                return 1
            }
        } else {
            if (requestedSpecs.isEmpty()) {
                onLine("npm ERR! enoent Could not read package.json in ${workingDir.absolutePath}", true)
                return 1
            }
            JSONObject()
                .put("name", workingDir.name.lowercase().replace(Regex("[^a-z0-9._-]"), "-").ifBlank { "app" })
                .put("version", "1.0.0")
                .put("dependencies", JSONObject())
        }

        val toInstall = LinkedHashMap<String, String>()
        if (requestedSpecs.isNotEmpty()) {
            for (spec in requestedSpecs) {
                val (name, range) = splitPackageSpec(spec)
                if (name.isNotBlank()) toInstall[name] = range
            }
        } else {
            pkgJson.optJSONObject("dependencies")?.let { deps ->
                deps.keys().forEach { k -> toInstall[k] = deps.optString(k, "latest") }
            }
            pkgJson.optJSONObject("devDependencies")?.let { devDeps ->
                devDeps.keys().forEach { k -> if (k !in toInstall) toInstall[k] = devDeps.optString(k, "latest") }
            }
        }

        if (toInstall.isEmpty()) {
            onLine("up to date (no dependencies declared in package.json)", false)
            return 0
        }

        val nodeModules = File(workingDir, "node_modules").apply { mkdirs() }
        val binDir = File(nodeModules, ".bin").apply { mkdirs() }
        val lockPackages = JSONObject()
        val visited = LinkedHashSet<String>()
        val installedList = mutableListOf<InstalledPackageInfo>()
        val nativeWarnings = mutableListOf<String>()
        val metadataCache = HashMap<String, JSONObject>()
        var hadError = false

        val startMs = System.currentTimeMillis()
        for ((pkgName, range) in toInstall) {
            val info = installSingleRecursive(
                pkgName = pkgName,
                versionRange = range,
                nodeModules = nodeModules,
                binDir = binDir,
                visited = visited,
                metadataCache = metadataCache,
                lockPackages = lockPackages,
                installedList = installedList,
                nativeWarnings = nativeWarnings,
                depth = 0,
                onLine = onLine
            )
            if (info == null) {
                hadError = true
            } else if (requestedSpecs.isNotEmpty()) {
                val sectionKey = if (saveDev) "devDependencies" else "dependencies"
                val section = pkgJson.optJSONObject(sectionKey) ?: JSONObject().also { pkgJson.put(sectionKey, it) }
                section.put(info.name, "^${info.version}")
            }
        }

        if (requestedSpecs.isNotEmpty() && !hadError) {
            pkgFile.writeText(pkgJson.toString(2) + "\n", Charsets.UTF_8)
        }

        // Write package-lock.json snapshot
        if (installedList.isNotEmpty()) {
            val lockObj = JSONObject()
                .put("name", pkgJson.optString("name", workingDir.name))
                .put("version", pkgJson.optString("version", "1.0.0"))
                .put("lockfileVersion", 3)
                .put("packages", lockPackages)
            runCatching {
                File(workingDir, "package-lock.json").writeText(lockObj.toString(2) + "\n", Charsets.UTF_8)
            }
        }

        val elapsedSec = ((System.currentTimeMillis() - startMs) / 1000.0)
        if (nativeWarnings.isNotEmpty()) {
            onLine(
                "[compat notice] Native binary/C++ addon package(s) detected: ${nativeWarnings.distinct().take(6).joinToString(", ")}. " +
                    "Pure-JS APIs run natively on Android, while native ELF/node-gyp binaries (e.g. esbuild/swc/sharp) cannot execute under Android W^X.",
                true
            )
        }
        onLine("added ${installedList.size} package(s) in ${"%.1f".format(elapsedSec)}s", false)
        return if (hadError) 1 else 0
    }

    private fun installSingleRecursive(
        pkgName: String,
        versionRange: String,
        nodeModules: File,
        binDir: File,
        visited: MutableSet<String>,
        metadataCache: MutableMap<String, JSONObject>,
        lockPackages: JSONObject,
        installedList: MutableList<InstalledPackageInfo>,
        nativeWarnings: MutableList<String>,
        depth: Int,
        onLine: (String, Boolean) -> Unit
    ): InstalledPackageInfo? {
        if (depth > 12 || installedList.size >= 180) return null
        if (!visited.add(pkgName)) {
            val existingVer = readPkgVersion(File(nodeModules, pkgName))
            return existingVer?.let { InstalledPackageInfo(pkgName, it, false) }
        }

        val meta = metadataCache[pkgName] ?: fetchNpmMetadata(pkgName, onLine)?.also { metadataCache[pkgName] = it }
            ?: return null

        val resolvedVer = resolveNpmVersion(meta, versionRange)
        if (resolvedVer == null) {
            onLine("npm ERR! No matching version found for $pkgName@$versionRange", true)
            return null
        }

        val versionsObj = meta.optJSONObject("versions") ?: return null
        val verObj = versionsObj.optJSONObject(resolvedVer) ?: return null
        val distObj = verObj.optJSONObject("dist")
        val tarballUrl = distObj?.optString("tarball").orEmpty()
        val shasum = distObj?.optString("shasum").orEmpty()
        val integrity = distObj?.optString("integrity").orEmpty()
        if (tarballUrl.isBlank()) {
            onLine("npm ERR! Missing tarball URL for $pkgName@$resolvedVer", true)
            return null
        }

        val targetPkgDir = File(nodeModules, pkgName)
        val alreadyVersion = readPkgVersion(targetPkgDir)
        var hasNative = false
        if (alreadyVersion != resolvedVer) {
            onLine("  fetch $pkgName@$resolvedVer", false)
            val tgzBytes = downloadBytes(tarballUrl, onLine) ?: return null
            if (!verifyIntegrity(tgzBytes, shasum, integrity)) {
                onLine("npm ERR! Integrity verification failed for $pkgName@$resolvedVer", true)
                return null
            }
            if (targetPkgDir.exists()) targetPkgDir.deleteRecursively()
            targetPkgDir.mkdirs()
            val extractedOk = extractTarGz(tgzBytes, targetPkgDir, onLine)
            if (!extractedOk) return null
        }

        // Link package binaries into node_modules/.bin/<cmd>.cpbin for pure-JS CLI execution
        registerPackageBins(pkgName, verObj, binDir)

        // Detect native addons honestly
        val scriptsObj = verObj.optJSONObject("scripts")
        val hasGyp = File(targetPkgDir, "binding.gyp").exists() ||
            scriptsObj?.optString("install").orEmpty().contains("node-gyp", ignoreCase = true) ||
            scriptsObj?.optString("postinstall").orEmpty().contains("esbuild", ignoreCase = true) ||
            pkgName.startsWith("@esbuild/") ||
            pkgName.startsWith("@swc/") ||
            pkgName.startsWith("@rollup/rollup-") ||
            pkgName in setOf("esbuild", "sharp", "better-sqlite3", "sqlite3", "canvas", "bcrypt", "lightningcss")
        if (hasGyp) {
            hasNative = true
            nativeWarnings.add("$pkgName@$resolvedVer")
        }

        val info = InstalledPackageInfo(pkgName, resolvedVer, hasNative)
        installedList.add(info)
        lockPackages.put(
            "node_modules/$pkgName",
            JSONObject().put("version", resolvedVer).put("resolved", tarballUrl)
        )

        // Recursively install runtime dependencies
        val deps = verObj.optJSONObject("dependencies")
        if (deps != null) {
            deps.keys().forEach { depName ->
                val depRange = deps.optString(depName, "latest")
                installSingleRecursive(
                    pkgName = depName,
                    versionRange = depRange,
                    nodeModules = nodeModules,
                    binDir = binDir,
                    visited = visited,
                    metadataCache = metadataCache,
                    lockPackages = lockPackages,
                    installedList = installedList,
                    nativeWarnings = nativeWarnings,
                    depth = depth + 1,
                    onLine = onLine
                )
            }
        }
        return info
    }

    private fun registerPackageBins(pkgName: String, verObj: JSONObject, binDir: File) {
        val binVal = verObj.opt("bin") ?: return
        when (binVal) {
            is String -> {
                val cmdName = pkgName.substringAfterLast('/')
                val rel = "$pkgName/${binVal.removePrefix("./")}"
                runCatching { File(binDir, "$cmdName.cpbin").writeText(rel, Charsets.UTF_8) }
            }
            is JSONObject -> {
                binVal.keys().forEach { cmdName ->
                    val target = binVal.optString(cmdName)
                    if (target.isNotBlank()) {
                        val rel = "$pkgName/${target.removePrefix("./")}"
                        runCatching { File(binDir, "$cmdName.cpbin").writeText(rel, Charsets.UTF_8) }
                    }
                }
            }
        }
    }

    private suspend fun handleRunScript(
        scriptName: String,
        extraArgs: List<String>,
        workingDir: File,
        env: Map<String, String>,
        runSubCommand: suspend (String, File, Map<String, String>) -> Int,
        onLine: (String, Boolean) -> Unit
    ): Int {
        val pkgFile = File(workingDir, "package.json")
        if (!pkgFile.isFile) {
            onLine("npm ERR! Missing package.json in ${workingDir.absolutePath}", true)
            return 1
        }
        val pkgJson = runCatching { JSONObject(pkgFile.readText()) }.getOrElse {
            onLine("npm ERR! Invalid package.json: ${it.message}", true)
            return 1
        }
        val scripts = pkgJson.optJSONObject("scripts")
        val rawScript = scripts?.optString(scriptName)?.takeIf { it.isNotBlank() }
        if (rawScript == null) {
            onLine("npm ERR! Missing script: \"$scriptName\"", true)
            printAvailableScripts(workingDir, onLine)
            return 1
        }

        val fullCmd = if (extraArgs.isEmpty()) rawScript else "$rawScript ${extraArgs.joinToString(" ")}"
        val pkgName = pkgJson.optString("name", workingDir.name)
        val pkgVer = pkgJson.optString("version", "1.0.0")
        onLine("> $pkgName@$pkgVer $scriptName", false)
        onLine("> $fullCmd", false)

        val scriptEnv = LinkedHashMap(env)
        scriptEnv["npm_lifecycle_event"] = scriptName
        scriptEnv["npm_package_name"] = pkgName
        scriptEnv["npm_package_version"] = pkgVer

        val code = runSubCommand(fullCmd, workingDir, scriptEnv)
        if (code != 0 && looksLikeNativeBundlerCommand(rawScript)) {
            onLine(
                "[compat note] '$rawScript' invokes a bundler/tool that requires native Linux ELF binaries (such as esbuild/swc/rollup native bindings), " +
                    "which are not supported on-device under Android W^X & Bionic libc. Use pure Node.js scripts (e.g. `node server.js`, `node build.js`, `tsc`), " +
                    "static Live Preview, or run this build on a computer or CI.",
                true
            )
        }
        return code
    }

    private fun printAvailableScripts(workingDir: File, onLine: (String, Boolean) -> Unit): Int {
        val pkgFile = File(workingDir, "package.json")
        if (!pkgFile.isFile) {
            onLine("No package.json found in ${workingDir.name}.", true)
            return 1
        }
        val scripts = runCatching { JSONObject(pkgFile.readText()).optJSONObject("scripts") }.getOrNull()
        if (scripts == null || scripts.length() == 0) {
            onLine("No scripts defined in package.json.", false)
            return 0
        }
        onLine("Available scripts in package.json:", false)
        scripts.keys().forEach { k ->
            onLine("  $k: ${scripts.optString(k)}", false)
        }
        return 0
    }

    private fun looksLikeNativeBundlerCommand(script: String): Boolean {
        val lower = script.lowercase()
        return lower.startsWith("vite") ||
            lower.contains(" vite ") ||
            lower.startsWith("next ") ||
            lower.startsWith("esbuild") ||
            lower.startsWith("parcel") ||
            lower.startsWith("turbopack") ||
            lower.startsWith("astro")
    }

    private fun fetchNpmMetadata(pkgName: String, onLine: (String, Boolean) -> Unit): JSONObject? {
        val encoded = if (pkgName.startsWith("@")) {
            "@" + URLEncoder.encode(pkgName.substring(1), "UTF-8").replace("%2F", "%2f")
        } else {
            URLEncoder.encode(pkgName, "UTF-8")
        }
        val url = "https://registry.npmjs.org/$encoded"
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.npm.install-v1+json, application/json")
            .header("User-Agent", "CodePilot-Android-Npm/1.8")
            .build()
        return try {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    onLine("npm ERR! 404 / HTTP ${resp.code} fetching '$pkgName' from registry.npmjs.org", true)
                    return null
                }
                JSONObject(resp.body?.string().orEmpty())
            }
        } catch (e: Exception) {
            onLine("npm ERR! Network error fetching '$pkgName': ${e.message}", true)
            null
        }
    }

    private fun downloadBytes(url: String, onLine: (String, Boolean) -> Unit): ByteArray? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "CodePilot-Android-Npm/1.8")
            .build()
        return try {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    onLine("npm ERR! Failed to download tarball (HTTP ${resp.code}): $url", true)
                    return null
                }
                resp.body?.bytes()
            }
        } catch (e: Exception) {
            onLine("npm ERR! Tarball download failed: ${e.message}", true)
            null
        }
    }

    private fun verifyIntegrity(bytes: ByteArray, shasumHex: String, sriIntegrity: String): Boolean {
        if (sriIntegrity.startsWith("sha512-")) {
            val expectedB64 = sriIntegrity.removePrefix("sha512-").trim()
            val actualB64 = encodeBase64(MessageDigest.getInstance("SHA-512").digest(bytes))
            return actualB64 == expectedB64
        }
        if (shasumHex.isNotBlank()) {
            val actualHex = MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }
            return actualHex.equals(shasumHex.trim(), ignoreCase = true)
        }
        return true
    }

    /**
     * Pure Kotlin POSIX USTAR/PAX `.tar.gz` extractor with strict canonical path confinement (Tar-Slip safe).
     * Strips the standard leading `package/` folder inside npm tarballs.
     */
    private fun extractTarGz(tgzBytes: ByteArray, destDir: File, onLine: (String, Boolean) -> Unit): Boolean {
        val canonicalBase = destDir.canonicalPath.trimEnd(File.separatorChar) + File.separatorChar
        return try {
            GZIPInputStream(BufferedInputStream(ByteArrayInputStream(tgzBytes))).use { gzis ->
                val header = ByteArray(512)
                var nextLongName: String? = null
                while (true) {
                    val read = readFully(gzis, header)
                    if (read < 512 || header.all { it == 0.toByte() }) break

                    val rawName = readTarString(header, 0, 100)
                    val prefix = readTarString(header, 345, 155)
                    val size = parseTarOctal(header, 124, 12)
                    val typeFlag = header[156].toInt().toChar()

                    var entryName = nextLongName ?: if (prefix.isNotBlank()) "$prefix/$rawName" else rawName
                    nextLongName = null

                    // GNU LongLink ('L') or PAX extended header ('x')
                    if (typeFlag == 'L' || typeFlag == 'x' || typeFlag == 'g') {
                        val metaBytes = ByteArray(size.toInt().coerceAtMost(65_536))
                        readFully(gzis, metaBytes)
                        skipTarPadding(gzis, size)
                        if (typeFlag == 'L') {
                            nextLongName = String(metaBytes, Charsets.UTF_8).trimEnd('\u0000', '\n', '\r')
                        } else if (typeFlag == 'x') {
                            val pax = String(metaBytes, Charsets.UTF_8)
                            Regex("""\d+ path=([^\n]+)""").find(pax)?.groupValues?.getOrNull(1)?.let {
                                nextLongName = it.trim()
                            }
                        }
                        continue
                    }

                    // Strip leading "package/" or top-level archive prefix
                    entryName = entryName.replace('\\', '/').removePrefix("./")
                    val slashIdx = entryName.indexOf('/')
                    val relPath = if (slashIdx >= 0) entryName.substring(slashIdx + 1) else entryName

                    if (relPath.isBlank() || typeFlag == '2' || typeFlag == '1') {
                        // Skip root dir or symlinks safely
                        skipBytesExact(gzis, size)
                        skipTarPadding(gzis, size)
                        continue
                    }

                    val targetFile = File(destDir, relPath).canonicalFile
                    if (!targetFile.path.startsWith(canonicalBase)) {
                        throw SecurityException("Blocked unsafe path in npm tarball: $entryName")
                    }

                    if (typeFlag == '5' || entryName.endsWith("/")) {
                        targetFile.mkdirs()
                        skipBytesExact(gzis, size)
                        skipTarPadding(gzis, size)
                    } else {
                        targetFile.parentFile?.mkdirs()
                        FileOutputStream(targetFile).use { fos ->
                            copyExact(gzis, fos, size)
                        }
                        skipTarPadding(gzis, size)
                    }
                }
            }
            true
        } catch (e: Exception) {
            onLine("npm ERR! Failed extracting tarball: ${e.message}", true)
            false
        }
    }

    private fun readFully(input: InputStream, buf: ByteArray): Int {
        var offset = 0
        while (offset < buf.size) {
            val n = input.read(buf, offset, buf.size - offset)
            if (n < 0) break
            offset += n
        }
        return offset
    }

    private fun copyExact(input: InputStream, output: FileOutputStream, length: Long) {
        val buf = ByteArray(8192)
        var remaining = length
        while (remaining > 0) {
            val toRead = minOf(buf.size.toLong(), remaining).toInt()
            val n = input.read(buf, 0, toRead)
            if (n <= 0) break
            output.write(buf, 0, n)
            remaining -= n
        }
    }

    private fun skipBytesExact(input: InputStream, length: Long) {
        val buf = ByteArray(4096)
        var remaining = length
        while (remaining > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
            if (n <= 0) break
            remaining -= n
        }
    }

    private fun skipTarPadding(input: InputStream, size: Long) {
        val rem = (size % 512L).toInt()
        if (rem != 0) {
            skipBytesExact(input, (512 - rem).toLong())
        }
    }

    private fun readTarString(header: ByteArray, offset: Int, length: Int): String {
        var end = offset
        val max = (offset + length).coerceAtMost(header.size)
        while (end < max && header[end] != 0.toByte()) end++
        return String(header, offset, end - offset, Charsets.UTF_8).trim()
    }

    private fun parseTarOctal(header: ByteArray, offset: Int, length: Int): Long {
        val raw = readTarString(header, offset, length).trim()
        if (raw.isEmpty()) return 0L
        return raw.toLongOrNull(8) ?: 0L
    }

    private fun readPkgVersion(dir: File): String? {
        val f = File(dir, "package.json")
        if (!f.isFile) return null
        return runCatching { JSONObject(f.readText()).optString("version").takeIf { it.isNotBlank() } }.getOrNull()
    }

    companion object {
        const val NPM_COMPAT_VERSION = "10.9.0-codepilot"

        fun splitPackageSpec(raw: String): Pair<String, String> {
            val clean = raw.trim()
            if (clean.startsWith("@")) {
                val secondAt = clean.indexOf('@', startIndex = 1)
                return if (secondAt > 0) {
                    clean.substring(0, secondAt) to clean.substring(secondAt + 1).ifBlank { "latest" }
                } else {
                    clean to "latest"
                }
            }
            val at = clean.indexOf('@')
            return if (at > 0) {
                clean.substring(0, at) to clean.substring(at + 1).ifBlank { "latest" }
            } else {
                clean to "latest"
            }
        }

        private data class SemVer(val major: Int, val minor: Int, val patch: Int, val raw: String) : Comparable<SemVer> {
            override fun compareTo(other: SemVer): Int {
                if (major != other.major) return major.compareTo(other.major)
                if (minor != other.minor) return minor.compareTo(other.minor)
                return patch.compareTo(other.patch)
            }
        }

        private fun parseSemVer(raw: String): SemVer? {
            val clean = raw.trim().removePrefix("v")
            if (clean.contains("-")) return null // skip prereleases unless explicitly requested
            val parts = clean.split('.')
            if (parts.size < 3) return null
            val maj = parts[0].toIntOrNull() ?: return null
            val min = parts[1].toIntOrNull() ?: return null
            val pat = parts[2].toIntOrNull() ?: return null
            return SemVer(maj, min, pat, raw)
        }

        fun resolveNpmVersion(meta: JSONObject, rangeRaw: String): String? {
            val distTagsObj = meta.optJSONObject("dist-tags")
            val versionsObj = meta.optJSONObject("versions") ?: return null
            val versions = mutableListOf<String>()
            versionsObj.keys().forEach { versions.add(it) }
            val distTags = LinkedHashMap<String, String>()
            distTagsObj?.keys()?.forEach { k ->
                val v = distTagsObj.optString(k)
                if (v.isNotBlank()) distTags[k] = v
            }
            return resolveSemVerFromList(versions, distTags, rangeRaw)
        }

        fun resolveSemVerFromList(
            availableVersions: List<String>,
            distTags: Map<String, String>,
            rangeRaw: String
        ): String? {
            val versionSet = availableVersions.toSet()
            val range = rangeRaw.trim().ifBlank { "latest" }

            // Direct dist-tag match (`latest`, `next`, etc.)
            distTags[range]?.takeIf { it in versionSet }?.let { return it }
            if (range == "*" || range == "x" || range == "X") {
                distTags["latest"]?.takeIf { it in versionSet }?.let { return it }
            }
            // Exact version match
            val exactClean = range.removePrefix("=").removePrefix("v").trim()
            if (exactClean in versionSet) return exactClean

            val stableVersions = availableVersions.mapNotNull { parseSemVer(it) }.sortedDescending()

            // Support simple OR ranges (`^1.0.0 || ^2.0.0`) by taking highest matching branch
            val orBranches = range.split("||").map { it.trim() }.filter { it.isNotEmpty() }
            for (ver in stableVersions) {
                if (orBranches.any { satisfiesSingleBranch(ver, it) }) {
                    return ver.raw
                }
            }
            return distTags["latest"]?.takeIf { it in versionSet }
                ?: stableVersions.firstOrNull()?.raw
        }

        private const val B64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

        fun encodeBase64(data: ByteArray): String {
            if (data.isEmpty()) return ""
            val out = StringBuilder(((data.size + 2) / 3) * 4)
            var i = 0
            while (i < data.size) {
                val b0 = data[i].toInt() and 0xFF
                val b1 = if (i + 1 < data.size) data[i + 1].toInt() and 0xFF else -1
                val b2 = if (i + 2 < data.size) data[i + 2].toInt() and 0xFF else -1

                out.append(B64_ALPHABET[(b0 ushr 2) and 0x3F])
                if (b1 < 0) {
                    out.append(B64_ALPHABET[(b0 shl 4) and 0x3F])
                    out.append("==")
                } else {
                    out.append(B64_ALPHABET[((b0 shl 4) or (b1 ushr 4)) and 0x3F])
                    if (b2 < 0) {
                        out.append(B64_ALPHABET[(b1 shl 2) and 0x3F])
                        out.append('=')
                    } else {
                        out.append(B64_ALPHABET[((b1 shl 2) or (b2 ushr 6)) and 0x3F])
                        out.append(B64_ALPHABET[b2 and 0x3F])
                    }
                }
                i += 3
            }
            return out.toString()
        }

        private fun satisfiesSingleBranch(v: SemVer, branch: String): Boolean {
            val parts = branch.split(Regex("\\s+")).filter { it.isNotBlank() }
            if (parts.isEmpty()) return true
            return parts.all { token -> satisfiesComparator(v, token) }
        }

        private fun satisfiesComparator(v: SemVer, token: String): Boolean {
            val t = token.trim()
            if (t == "*" || t == "x" || t == "X" || t == "latest") return true
            val match = Regex("""^(\^|~|>=|<=|>|<|=)?v?(\d+)(?:\.(\d+|x|\*))?(?:\.(\d+|x|\*))?""").find(t)
                ?: return false
            val op = match.groupValues[1]
            val maj = match.groupValues[2].toIntOrNull() ?: return false
            val min = match.groupValues[3].toIntOrNull()
            val pat = match.groupValues[4].toIntOrNull()
            val target = SemVer(maj, min ?: 0, pat ?: 0, "")

            return when (op) {
                "^" -> when {
                    maj > 0 -> v >= target && v.major == maj
                    (min ?: 0) > 0 -> v >= target && v.major == 0 && v.minor == (min ?: 0)
                    else -> v >= target && v.major == 0 && v.minor == 0 && v.patch == (pat ?: 0)
                }
                "~" -> v >= target && v.major == maj && (min == null || v.minor == min)
                ">=" -> v >= target
                ">" -> v > target
                "<=" -> v <= target
                "<" -> v < target
                else -> {
                    v.major == maj &&
                        (min == null || v.minor == min) &&
                        (pat == null || v.patch == pat)
                }
            }
        }
    }
}
