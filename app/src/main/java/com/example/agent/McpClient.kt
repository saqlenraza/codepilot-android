package com.example.agent

import com.example.core.security.KeystoreVault
import com.example.core.security.SecretRedactor
import com.example.data.local.McpServerEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class McpToolInfo(
    val serverId: String,
    val serverName: String,
    val name: String,
    val description: String,
    val inputSchemaJson: String
)

data class McpDiscoveryResult(
    val tools: List<McpToolInfo>,
    val resources: List<String>,
    val prompts: List<String>,
    val serverBanner: String
)

class McpAuthRequiredException(
    message: String,
    val wwwAuthenticate: String? = null
) : IllegalStateException(message)

/**
 * Native Kotlin Model Context Protocol (MCP) JSON-RPC 2.0 client supporting
 * Streamable HTTP / SSE servers (OkHttp, Mcp-Session-Id, OAuth 2.1 Bearer tokens, API keys)
 * and local STDIO processes.
 * Protects credentials via KeystoreVault and redacts sensitive tokens from diagnostics.
 */
class McpClient(
    private val vault: KeystoreVault,
    private val oauthManager: McpOAuthManager = McpOAuthManager(vault)
) {

    private val idCounter = AtomicInteger(1)
    private val sessionIds = ConcurrentHashMap<String, String>()
    private val stdioSessions = ConcurrentHashMap<String, StdioSession>()
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    fun closeStdioSession(serverId: String) {
        stdioSessions.remove(serverId)?.close()
    }

    fun closeAllStdioSessions() {
        val keys = stdioSessions.keys.toList()
        keys.forEach { closeStdioSession(it) }
    }

    suspend fun discover(server: McpServerEntity): Result<McpDiscoveryResult> = withContext(Dispatchers.IO) {
        runCatching {
            // Reset any stale session before a fresh initialize handshake
            sessionIds.remove(server.id)
            if (server.transport == "STDIO") {
                closeStdioSession(server.id)
            }
            val initResp = performInitialize(server)
            val serverInfo = initResp.optJSONObject("serverInfo")
            val banner = "${serverInfo?.optString("name", server.name)} ${serverInfo?.optString("version", "")}".trim()

            val toolsResp = runCatching { sendRpc(server, "tools/list", JSONObject()) }.getOrNull()
            val tools = mutableListOf<McpToolInfo>()
            val toolsArr = toolsResp?.optJSONArray("tools")
            if (toolsArr != null) {
                for (i in 0 until toolsArr.length()) {
                    val t = toolsArr.optJSONObject(i) ?: continue
                    tools.add(
                        McpToolInfo(
                            serverId = server.id,
                            serverName = server.name,
                            name = t.optString("name"),
                            description = t.optString("description", "MCP tool"),
                            inputSchemaJson = t.optJSONObject("inputSchema")?.toString()
                                ?: """{"type":"object","properties":{}}"""
                        )
                    )
                }
            }

            val resResp = runCatching { sendRpc(server, "resources/list", JSONObject()) }.getOrNull()
            val resources = mutableListOf<String>()
            val resArr = resResp?.optJSONArray("resources")
            if (resArr != null) {
                for (i in 0 until resArr.length()) {
                    val r = resArr.optJSONObject(i) ?: continue
                    resources.add(r.optString("uri").ifBlank { r.optString("name") })
                }
            }

            val promptResp = runCatching { sendRpc(server, "prompts/list", JSONObject()) }.getOrNull()
            val prompts = mutableListOf<String>()
            val promptArr = promptResp?.optJSONArray("prompts")
            if (promptArr != null) {
                for (i in 0 until promptArr.length()) {
                    val p = promptArr.optJSONObject(i) ?: continue
                    prompts.add(p.optString("name"))
                }
            }

            McpDiscoveryResult(tools = tools, resources = resources, prompts = prompts, serverBanner = banner)
        }
    }

    suspend fun callTool(
        server: McpServerEntity,
        toolName: String,
        argumentsJson: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            // Ensure server has a live initialized session (both Streamable HTTP and STDIO)
            if (server.transport == "STDIO") {
                val live = stdioSessions[server.id]
                if (live == null || !live.isAlive() || !live.initialized) {
                    closeStdioSession(server.id)
                    performInitialize(server)
                }
            } else if (!sessionIds.containsKey(server.id)) {
                runCatching { performInitialize(server) }
            }
            val argsObj = runCatching { JSONObject(argumentsJson) }.getOrDefault(JSONObject())
            val params = JSONObject()
                .put("name", toolName)
                .put("arguments", argsObj)
            val result = try {
                sendRpc(server = server, method = "tools/call", params = params)
            } catch (e: McpAuthRequiredException) {
                throw e
            } catch (e: Exception) {
                val msg = e.message.orEmpty()
                if (server.transport == "STDIO") {
                    // Restart dead/stale STDIO process once and retry
                    closeStdioSession(server.id)
                    performInitialize(server)
                    sendRpc(server = server, method = "tools/call", params = params)
                } else if (msg.contains("404") || msg.contains("400") || msg.contains("session", ignoreCase = true)) {
                    // If remote HTTP session expired, re-initialize once and retry
                    sessionIds.remove(server.id)
                    performInitialize(server)
                    sendRpc(server = server, method = "tools/call", params = params)
                } else {
                    throw e
                }
            }
            val contentArr = result.optJSONArray("content")
            if (contentArr != null && contentArr.length() > 0) {
                buildString {
                    for (i in 0 until contentArr.length()) {
                        val item = contentArr.optJSONObject(i) ?: continue
                        val text = item.optString("text")
                        if (text.isNotBlank()) appendLine(text)
                    }
                }.trim().ifBlank { result.toString() }
            } else {
                result.toString()
            }
        }
    }

    private fun performInitialize(server: McpServerEntity): JSONObject {
        val initResp = sendRpc(
            server = server,
            method = "initialize",
            params = JSONObject()
                .put("protocolVersion", "2025-03-26")
                .put("capabilities", JSONObject())
                .put("clientInfo", JSONObject().put("name", "CodePilot-Android").put("version", "1.5.0"))
        )
        val notif = JSONObject()
            .put("jsonrpc", "2.0")
            .put("method", "notifications/initialized")
        if (server.transport == "STDIO") {
            stdioSessions[server.id]?.let { session ->
                runCatching { session.sendNotification(notif) }
                session.initialized = true
            }
        } else {
            // Required by MCP Streamable HTTP spec before tools/list or tools/call
            runCatching { sendViaHttp(server, notif, expectBody = false) }
        }
        return initResp
    }

    private fun sendRpc(server: McpServerEntity, method: String, params: JSONObject): JSONObject {
        val reqId = idCounter.getAndIncrement()
        val payload = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", reqId)
            .put("method", method)
            .put("params", params)
        return if (server.transport == "STDIO") {
            sendViaStdio(server, reqId, payload)
        } else {
            sendViaHttp(server, payload, expectBody = true)
        }
    }

    private fun sendViaHttp(server: McpServerEntity, payload: JSONObject, expectBody: Boolean): JSONObject {
        val url = McpOAuthManager.sanitizeEndpointUrl(server.endpointOrCommand)
        require(url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) {
            "Streamable HTTP MCP server requires a valid http(s):// endpoint URL."
        }
        val secret = oauthManager.getValidAuthSecret(server)
        val hasOAuth = oauthManager.hasOAuthToken(server.id)
        if (secret.isNullOrBlank() && (
                vault.hasDecryptionError(McpOAuthManager.oauthVaultAlias(server.id)) ||
                    (server.authKeyAlias.isNotBlank() && vault.hasDecryptionError(server.authKeyAlias))
                )
        ) {
            throw McpAuthRequiredException(
                message = "Stored credentials for '${server.name}' could not be decrypted because Android Keystore was reset. Please re-authorize or re-enter your API token.",
                wwwAuthenticate = null
            )
        }
        val builder = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMedia))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .header("User-Agent", "CodePilot-Android")
        sessionIds[server.id]?.takeIf { it.isNotBlank() }?.let { sid ->
            builder.header("Mcp-Session-Id", sid)
        }
        if (!secret.isNullOrBlank()) {
            val headerName = if (hasOAuth) "Authorization" else server.authHeaderName.ifBlank { "Authorization" }
            val headerVal = if (headerName.equals("Authorization", ignoreCase = true) && !secret.startsWith("Bearer ", ignoreCase = true)) {
                "Bearer $secret"
            } else {
                secret
            }
            builder.header(headerName, headerVal)
        }
        httpClient.newCall(builder.build()).execute().use { resp ->
            resp.header("Mcp-Session-Id")?.takeIf { it.isNotBlank() }?.let { sid ->
                sessionIds[server.id] = sid
            }
            val raw = resp.body?.string().orEmpty()
            val safeRaw = SecretRedactor.redact(raw.take(400), listOfNotNull(secret))
            if (resp.code == 401 || resp.code == 403) {
                val wwwAuth = resp.header("WWW-Authenticate")
                throw McpAuthRequiredException(
                    message = "Authorization required (HTTP ${resp.code}). Tap Authorize to sign in with OAuth or add a Bearer token in Edit.",
                    wwwAuthenticate = wwwAuth
                )
            }
            if (!resp.isSuccessful) {
                throw IllegalStateException("MCP HTTP ${resp.code}: $safeRaw")
            }
            if (!expectBody || raw.isBlank()) {
                return JSONObject()
            }
            val jsonLine = if (raw.trimStart().startsWith("data:") || raw.contains("\ndata:")) {
                raw.lines()
                    .filter { it.startsWith("data:") }
                    .map { it.removePrefix("data:").trim() }
                    .lastOrNull { it.startsWith("{") }
                    ?: throw IllegalStateException("Empty SSE JSON-RPC frame from MCP server.")
            } else {
                raw
            }
            val root = JSONObject(jsonLine)
            if (root.has("error") && !root.isNull("error")) {
                val errMsg = root.optJSONObject("error")?.optString("message") ?: "MCP JSON-RPC error"
                throw IllegalStateException(SecretRedactor.redact(errMsg, listOfNotNull(secret)))
            }
            return root.optJSONObject("result") ?: JSONObject()
        }
    }

    private fun getOrStartStdioSession(server: McpServerEntity): StdioSession {
        val cmdLine = server.endpointOrCommand.trim()
        require(cmdLine.isNotEmpty()) { "STDIO MCP server requires an executable command." }
        val existing = stdioSessions[server.id]
        if (existing != null && existing.isAlive() && existing.commandKey == cmdLine) {
            return existing
        }
        existing?.close()

        val tokens = parseCommandLineTokens(cmdLine)
        require(tokens.isNotEmpty()) { "STDIO MCP server requires an executable command." }
        val pb = ProcessBuilder(tokens).redirectErrorStream(false)
        val envRaw = vault.getSecret(KeystoreVault.mcpEnvAlias(server.id))
            ?.takeIf { it.isNotBlank() }
            ?: server.envJson
        val envObj = runCatching { JSONObject(envRaw) }.getOrNull()
        val envSecrets = mutableListOf<String>()
        envObj?.keys()?.forEach { k ->
            val v = envObj.optString(k, "")
            pb.environment()[k] = v
            if (v.length >= 6) envSecrets.add(v)
        }

        val session = StdioSession(
            commandKey = cmdLine,
            process = pb.start(),
            envSecrets = envSecrets
        )
        stdioSessions[server.id] = session
        return session
    }

    private fun sendViaStdio(server: McpServerEntity, reqId: Int, payload: JSONObject): JSONObject {
        val session = getOrStartStdioSession(server)
        return try {
            session.sendRequest(reqId, payload, STDIO_TIMEOUT_SECONDS)
        } catch (t: Throwable) {
            if (!session.isAlive()) {
                stdioSessions.remove(server.id, session)
                session.close()
            }
            throw t
        }
    }

    private class StdioSession(
        val commandKey: String,
        private val process: Process,
        private val envSecrets: List<String>
    ) {
        @Volatile
        var initialized: Boolean = false

        private val writeLock = Any()
        private val writer = BufferedWriter(OutputStreamWriter(process.outputStream, Charsets.UTF_8))
        private val pending = ConcurrentHashMap<Int, java.util.concurrent.CompletableFuture<JSONObject>>()
        private val stderrBuffer = StringBuilder()

        private val stderrThread = Thread {
            runCatching {
                BufferedReader(InputStreamReader(process.errorStream, Charsets.UTF_8)).use { errReader ->
                    val buf = CharArray(1024)
                    var read = errReader.read(buf)
                    while (read != -1) {
                        synchronized(stderrBuffer) {
                            if (stderrBuffer.length < 4096) {
                                stderrBuffer.append(buf, 0, minOf(read, 4096 - stderrBuffer.length))
                            }
                        }
                        read = errReader.read(buf)
                    }
                }
            }
        }.apply {
            isDaemon = true
            name = "mcp-stdio-stderr"
            start()
        }

        private val stdoutThread = Thread {
            try {
                BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8)).use { reader ->
                    while (true) {
                        val rawLine = reader.readLine() ?: break
                        val trimmed = rawLine.trim()
                        if (!trimmed.startsWith("{")) continue
                        val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: continue
                        if (!obj.has("id") || obj.isNull("id")) continue
                        val id = obj.optInt("id", Int.MIN_VALUE)
                        if (id != Int.MIN_VALUE) {
                            pending.remove(id)?.complete(obj)
                        }
                    }
                }
            } catch (t: Throwable) {
                failAllPending(t)
            } finally {
                val snippet = stderrSnippet()
                val extra = if (snippet.isNotBlank()) " (stderr: $snippet)" else ""
                failAllPending(IllegalStateException("STDIO MCP process closed before responding$extra."))
            }
        }.apply {
            isDaemon = true
            name = "mcp-stdio-stdout"
            start()
        }

        fun isAlive(): Boolean = runCatching { process.isAlive }.getOrDefault(false)

        fun sendNotification(payload: JSONObject) {
            synchronized(writeLock) {
                writer.write(payload.toString())
                writer.newLine()
                writer.flush()
            }
        }

        fun sendRequest(reqId: Int, payload: JSONObject, timeoutSeconds: Long): JSONObject {
            val future = java.util.concurrent.CompletableFuture<JSONObject>()
            pending[reqId] = future
            try {
                synchronized(writeLock) {
                    writer.write(payload.toString())
                    writer.newLine()
                    writer.flush()
                }
                val root = try {
                    future.get(timeoutSeconds, TimeUnit.SECONDS)
                } catch (_: java.util.concurrent.TimeoutException) {
                    throw IllegalStateException("STDIO MCP process timed out after ${timeoutSeconds}s.")
                } catch (e: java.util.concurrent.ExecutionException) {
                    val cause = e.cause
                    if (cause is IllegalStateException) throw cause
                    throw IllegalStateException("STDIO MCP read failed: ${cause?.message ?: e.message}")
                }
                if (root.has("error") && !root.isNull("error")) {
                    val rawErr = root.optJSONObject("error")?.optString("message") ?: "MCP STDIO error"
                    throw IllegalStateException(SecretRedactor.redact(rawErr, envSecrets))
                }
                return root.optJSONObject("result") ?: JSONObject()
            } finally {
                pending.remove(reqId)
            }
        }

        private fun stderrSnippet(): String = synchronized(stderrBuffer) {
            SecretRedactor.redact(stderrBuffer.toString().trim().take(300), envSecrets)
        }

        private fun failAllPending(error: Throwable) {
            val keys = pending.keys.toList()
            for (k in keys) {
                pending.remove(k)?.completeExceptionally(error)
            }
        }

        fun close() {
            initialized = false
            failAllPending(IllegalStateException("STDIO MCP session closed."))
            runCatching { writer.close() }
            runCatching { process.destroyForcibly() }
            runCatching { stdoutThread.interrupt() }
            runCatching { stderrThread.interrupt() }
        }
    }

    companion object {
        private const val STDIO_TIMEOUT_SECONDS = 30L

        internal fun parseCommandLineTokens(cmdLine: String): List<String> {
            val tokens = mutableListOf<String>()
            val current = StringBuilder()
            var inSingle = false
            var inDouble = false
            var escaping = false
            var hasToken = false

            for (ch in cmdLine) {
                when {
                    escaping -> {
                        current.append(ch)
                        escaping = false
                        hasToken = true
                    }
                    ch == '\\' && !inSingle -> {
                        escaping = true
                    }
                    ch == '\'' && !inDouble -> {
                        inSingle = !inSingle
                        hasToken = true
                    }
                    ch == '"' && !inSingle -> {
                        inDouble = !inDouble
                        hasToken = true
                    }
                    ch.isWhitespace() && !inSingle && !inDouble -> {
                        if (hasToken || current.isNotEmpty()) {
                            tokens.add(current.toString())
                            current.setLength(0)
                            hasToken = false
                        }
                    }
                    else -> {
                        current.append(ch)
                        hasToken = true
                    }
                }
            }
            if (escaping) current.append('\\')
            if (hasToken || current.isNotEmpty()) {
                tokens.add(current.toString())
            }
            return tokens
        }
    }

    fun serializeTools(tools: List<McpToolInfo>): String {
        val arr = JSONArray()
        tools.forEach { t ->
            arr.put(
                JSONObject()
                    .put("name", t.name)
                    .put("description", t.description)
                    .put("inputSchema", t.inputSchemaJson)
            )
        }
        return arr.toString()
    }

    fun deserializeTools(server: McpServerEntity): List<McpToolInfo> {
        val arr = runCatching { JSONArray(server.discoveredToolsJson) }.getOrNull() ?: return emptyList()
        val list = mutableListOf<McpToolInfo>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            list.add(
                McpToolInfo(
                    serverId = server.id,
                    serverName = server.name,
                    name = o.optString("name"),
                    description = o.optString("description"),
                    inputSchemaJson = o.optString("inputSchema", """{"type":"object","properties":{}}""")
                )
            )
        }
        return list
    }
}
