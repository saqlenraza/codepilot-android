package com.example.agent

import android.net.Uri
import android.util.Base64
import com.example.core.security.KeystoreVault
import com.example.core.security.SecretRedactor
import com.example.data.local.McpServerEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class McpOAuthCallbackOutcome(
    val serverId: String,
    val scope: String
)

/**
 * Native MCP Authorization Manager implementing the Model Context Protocol OAuth 2.1 specification:
 * - RFC 9728 OAuth Protected Resource Metadata (`WWW-Authenticate` + `/.well-known/oauth-protected-resource`)
 * - RFC 8414 Authorization Server Metadata (`/.well-known/oauth-authorization-server` + OIDC fallback)
 * - RFC 8252 Section 7.3 Loopback Redirect Interface (`http://127.0.0.1:<port>/oauth/callback` & `localhost` fallback)
 * - RFC 7591 Dynamic Client Registration (public native client with PKCE + automatic redirect URI fallback)
 * - RFC 7636 PKCE (S256) + single-use cryptographic `state` validation
 * - Automatic access token refresh and AES-256-GCM storage via KeystoreVault
 */
class McpOAuthManager(private val vault: KeystoreVault) {

    private data class PendingAuthSession(
        val serverId: String,
        val tokenEndpoint: String,
        val clientId: String,
        val clientSecret: String?,
        val codeVerifier: String,
        val redirectUri: String,
        val resourceUrl: String?,
        val createdAtMs: Long = System.currentTimeMillis()
    )

    private data class AuthServerMetadata(
        val authorizationEndpoint: String,
        val tokenEndpoint: String,
        val registrationEndpoint: String?,
        val scopesSupported: List<String>,
        val resourceUrl: String?
    )

    private data class RegistrationOutcome(
        val clientId: String,
        val clientSecret: String?,
        val registeredRedirectUri: String
    )

    private val pendingSessions = ConcurrentHashMap<String, PendingAuthSession>()
    private val secureRandom = SecureRandom()
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val loopbackScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var activeLoopbackSocket: ServerSocket? = null

    @Volatile
    private var activeLoopbackJob: Job? = null

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun hasOAuthToken(serverId: String): Boolean {
        val raw = vault.getSecret(oauthVaultAlias(serverId)) ?: return false
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return false
        return obj.optString("access_token").isNotBlank() || obj.optString("refresh_token").isNotBlank()
    }

    fun clearOAuthToken(serverId: String) {
        vault.deleteSecret(oauthVaultAlias(serverId))
    }

    /**
     * Returns a valid access token for the MCP server (auto-refreshing if expired),
     * or falls back to the user's static Bearer/API Key stored in KeystoreVault.
     */
    fun getValidAuthSecret(server: McpServerEntity): String? {
        val oauthRaw = vault.getSecret(oauthVaultAlias(server.id))
        if (!oauthRaw.isNullOrBlank()) {
            val obj = runCatching { JSONObject(oauthRaw) }.getOrNull()
            if (obj != null) {
                val accessToken = obj.optString("access_token")
                val refreshToken = obj.optString("refresh_token")
                val expiresAtMs = obj.optLong("expires_at_ms", 0L)
                val now = System.currentTimeMillis()
                val isStillFresh = accessToken.isNotBlank() && (expiresAtMs == 0L || now < expiresAtMs - 60_000L)
                if (isStillFresh) return accessToken

                if (refreshToken.isNotBlank()) {
                    val refreshed = refreshAccessToken(server.id, obj)
                    if (!refreshed.isNullOrBlank()) return refreshed
                }
                if (accessToken.isNotBlank()) return accessToken
            }
        }
        return if (server.authKeyAlias.isNotBlank()) vault.getSecret(server.authKeyAlias) else null
    }

    /**
     * Discovers the MCP server's OAuth 2.1 endpoints, binds an RFC 8252 loopback HTTP callback
     * listener on `127.0.0.1`, performs Dynamic Client Registration with the exact active redirect URI,
     * generates PKCE S256 + state, and returns the validated HTTPS browser authorization URL.
     */
    suspend fun beginAuthorization(
        server: McpServerEntity,
        customClientId: String? = null,
        customScope: String? = null,
        onLoopbackComplete: (Result<McpOAuthCallbackOutcome>) -> Unit = {}
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val endpoint = sanitizeEndpointUrl(server.endpointOrCommand)
            require(isAllowedOAuthUrl(endpoint)) {
                "MCP endpoint must be a valid https:// URL (or http://localhost for local dev)."
            }

            // Clean up any stale pending sessions older than 10 minutes
            val cutoff = System.currentTimeMillis() - SESSION_TTL_MS
            pendingSessions.entries.removeIf { it.value.createdAtMs < cutoff }

            val metadata = discoverOAuthMetadata(endpoint)
            require(isAllowedOAuthUrl(metadata.authorizationEndpoint)) {
                "Authorization server returned an unsafe authorization endpoint."
            }
            require(isAllowedOAuthUrl(metadata.tokenEndpoint)) {
                "Authorization server returned an unsafe token endpoint."
            }

            // Bind a loopback-only (127.0.0.1) callback server per RFC 8252 Section 7.3
            // so strict MCP servers (Canva, Cloudflare, Stripe, Notion, Linear, Figma) accept our redirect_uri.
            stopLoopbackListener()
            val loopbackSocket = bindLoopbackSocket()
            val loopbackPort = loopbackSocket.localPort
            val loopbackIpRedirect = "http://127.0.0.1:$loopbackPort$REDIRECT_PATH"
            val loopbackHostRedirect = "http://localhost:$loopbackPort$REDIRECT_PATH"

            try {
                // Resolve client_id & matching redirect_uri
                val existingStored = vault.getSecret(oauthVaultAlias(server.id))
                    ?.let { runCatching { JSONObject(it) }.getOrNull() }
                val storedClientId = existingStored?.optString("client_id")?.takeIf { it.isNotBlank() }
                val storedClientSecret = existingStored?.optString("client_secret")?.takeIf { it.isNotBlank() }
                val storedRedirectUri = existingStored?.optString("registered_redirect_uri")?.takeIf { it.isNotBlank() }

                val cleanCustomClientId = customClientId?.trim()?.takeIf { it.isNotEmpty() }
                val registration: RegistrationOutcome = when {
                    cleanCustomClientId != null -> RegistrationOutcome(
                        clientId = cleanCustomClientId,
                        clientSecret = null,
                        registeredRedirectUri = loopbackIpRedirect
                    )
                    storedClientId != null && (storedRedirectUri == loopbackIpRedirect || storedRedirectUri == loopbackHostRedirect) ->
                        RegistrationOutcome(
                            clientId = storedClientId,
                            clientSecret = storedClientSecret,
                            registeredRedirectUri = storedRedirectUri
                        )
                    else -> {
                        val regEndpoint = metadata.registrationEndpoint
                        if (regEndpoint.isNullOrBlank() || !isAllowedOAuthUrl(regEndpoint)) {
                            throw IllegalStateException(
                                "This MCP server does not advertise Dynamic Client Registration. Tap Edit on this server to enter a Bearer Token / API Key or a custom OAuth Client ID (Redirect URL: $loopbackIpRedirect)."
                            )
                        }
                        registerWithFallbackRedirectUris(
                            registrationEndpoint = regEndpoint,
                            candidates = listOf(loopbackIpRedirect, loopbackHostRedirect, REDIRECT_URI)
                        )
                    }
                }

                val activeRedirectUri = registration.registeredRedirectUri
                val usesLoopback = activeRedirectUri.startsWith("http://127.0.0.1:", ignoreCase = true) ||
                    activeRedirectUri.startsWith("http://localhost:", ignoreCase = true)

                if (usesLoopback) {
                    startLoopbackListener(loopbackSocket, loopbackPort, onLoopbackComplete)
                } else {
                    runCatching { loopbackSocket.close() }
                }

                val codeVerifier = generateRandomBase64Url(32)
                val codeChallenge = sha256Base64Url(codeVerifier)
                val state = generateRandomBase64Url(24)

                pendingSessions[state] = PendingAuthSession(
                    serverId = server.id,
                    tokenEndpoint = metadata.tokenEndpoint,
                    clientId = registration.clientId,
                    clientSecret = registration.clientSecret,
                    codeVerifier = codeVerifier,
                    redirectUri = activeRedirectUri,
                    resourceUrl = metadata.resourceUrl ?: endpoint
                )

                val resolvedScope = customScope?.trim()?.takeIf { it.isNotEmpty() }
                    ?: metadata.scopesSupported.takeIf { it.isNotEmpty() }?.joinToString(" ")

                val authUriBuilder = Uri.parse(metadata.authorizationEndpoint).buildUpon()
                    .appendQueryParameter("response_type", "code")
                    .appendQueryParameter("client_id", registration.clientId)
                    .appendQueryParameter("redirect_uri", activeRedirectUri)
                    .appendQueryParameter("code_challenge", codeChallenge)
                    .appendQueryParameter("code_challenge_method", "S256")
                    .appendQueryParameter("state", state)
                if (!resolvedScope.isNullOrBlank()) {
                    authUriBuilder.appendQueryParameter("scope", resolvedScope)
                }
                if (!metadata.resourceUrl.isNullOrBlank()) {
                    authUriBuilder.appendQueryParameter("resource", metadata.resourceUrl)
                }

                val finalUrl = authUriBuilder.build().toString()
                require(isAllowedOAuthUrl(finalUrl)) { "Refused to open non-HTTPS authorization URL." }
                finalUrl
            } catch (e: Throwable) {
                runCatching { loopbackSocket.close() }
                throw e
            }
        }
    }

    /**
     * Handles both loopback (`http://127.0.0.1:<port>/oauth/callback` / `localhost`) and custom-scheme
     * (`codepilot://oauth/callback`) OAuth callbacks, verifies cryptographic state,
     * exchanges the authorization code + PKCE verifier for tokens, and stores them encrypted.
     */
    suspend fun completeAuthorization(callbackUri: Uri): Result<McpOAuthCallbackOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            val isCustomSchemeCallback =
                callbackUri.scheme.equals(REDIRECT_SCHEME, ignoreCase = true) &&
                    callbackUri.host.equals(REDIRECT_HOST, ignoreCase = true) &&
                    callbackUri.path == REDIRECT_PATH
            val isLoopbackCallback =
                callbackUri.scheme.equals("http", ignoreCase = true) &&
                    (callbackUri.host.equals("127.0.0.1", ignoreCase = true) ||
                        callbackUri.host.equals("localhost", ignoreCase = true)) &&
                    callbackUri.path == REDIRECT_PATH

            require(isCustomSchemeCallback || isLoopbackCallback) {
                "Invalid OAuth callback URI."
            }

            val error = callbackUri.getQueryParameter("error")
            if (!error.isNullOrBlank()) {
                val desc = callbackUri.getQueryParameter("error_description").orEmpty()
                throw IllegalStateException("Authorization declined ($error)${if (desc.isNotBlank()) ": $desc" else ""}")
            }

            val state = callbackUri.getQueryParameter("state").orEmpty()
            val code = callbackUri.getQueryParameter("code").orEmpty()
            require(state.isNotBlank() && code.isNotBlank()) {
                "OAuth callback is missing authorization code or state."
            }

            val session = pendingSessions.remove(state)
                ?: throw IllegalStateException("OAuth state verification failed or expired. Please tap Authorize again.")
            if (System.currentTimeMillis() - session.createdAtMs > SESSION_TTL_MS) {
                throw IllegalStateException("OAuth session expired. Please tap Authorize again.")
            }

            val formBuilder = FormBody.Builder()
                .add("grant_type", "authorization_code")
                .add("code", code)
                .add("redirect_uri", session.redirectUri)
                .add("client_id", session.clientId)
                .add("code_verifier", session.codeVerifier)
            if (!session.clientSecret.isNullOrBlank()) {
                formBuilder.add("client_secret", session.clientSecret)
            }
            if (!session.resourceUrl.isNullOrBlank()) {
                formBuilder.add("resource", session.resourceUrl)
            }

            val req = Request.Builder()
                .url(session.tokenEndpoint)
                .post(formBuilder.build())
                .header("Accept", "application/json")
                .header("User-Agent", "CodePilot-Android")
                .build()

            httpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val safeMsg = SecretRedactor.redact(raw.take(280), listOfNotNull(session.clientSecret))
                    throw IllegalStateException("Token exchange failed (HTTP ${resp.code}): $safeMsg")
                }
                val json = JSONObject(raw)
                val accessToken = json.optString("access_token")
                require(accessToken.isNotBlank()) { "Token endpoint response did not include an access_token." }
                val refreshToken = json.optString("refresh_token")
                val expiresInSec = json.optLong("expires_in", 3600L).coerceAtLeast(60L)
                val scope = json.optString("scope")

                val bundle = JSONObject()
                    .put("access_token", accessToken)
                    .put("refresh_token", refreshToken)
                    .put("expires_at_ms", System.currentTimeMillis() + expiresInSec * 1000L)
                    .put("token_endpoint", session.tokenEndpoint)
                    .put("client_id", session.clientId)
                    .put("client_secret", session.clientSecret.orEmpty())
                    .put("registered_redirect_uri", session.redirectUri)
                    .put("scope", scope)
                vault.storeSecret(oauthVaultAlias(session.serverId), bundle.toString())

                McpOAuthCallbackOutcome(serverId = session.serverId, scope = scope)
            }
        }
    }

    private fun bindLoopbackSocket(): ServerSocket {
        val loopbackAddr = InetAddress.getByName("127.0.0.1")
        return runCatching {
            ServerSocket(PREFERRED_LOOPBACK_PORT, 5, loopbackAddr).apply {
                reuseAddress = true
                soTimeout = LOOPBACK_LISTEN_TIMEOUT_MS
            }
        }.getOrElse {
            ServerSocket(0, 5, loopbackAddr).apply {
                reuseAddress = true
                soTimeout = LOOPBACK_LISTEN_TIMEOUT_MS
            }
        }
    }

    private fun stopLoopbackListener() {
        activeLoopbackJob?.cancel()
        activeLoopbackJob = null
        runCatching { activeLoopbackSocket?.close() }
        activeLoopbackSocket = null
    }

    private fun startLoopbackListener(
        serverSocket: ServerSocket,
        port: Int,
        onLoopbackComplete: (Result<McpOAuthCallbackOutcome>) -> Unit
    ) {
        activeLoopbackSocket = serverSocket
        activeLoopbackJob = loopbackScope.launch {
            val deadlineMs = System.currentTimeMillis() + LOOPBACK_LISTEN_TIMEOUT_MS
            try {
                while (!serverSocket.isClosed && System.currentTimeMillis() < deadlineMs) {
                    val client = try {
                        serverSocket.accept()
                    } catch (_: SocketTimeoutException) {
                        break
                    } catch (_: Throwable) {
                        break
                    }

                    var handledCallback = false
                    client.use { sock ->
                        sock.soTimeout = 5_000
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                        val requestLine = reader.readLine()?.take(4096).orEmpty()
                        // Drain headers cleanly
                        var headerLines = 0
                        while (headerLines < 64) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            headerLines++
                        }

                        val parts = requestLine.split(" ")
                        val method = parts.getOrNull(0).orEmpty()
                        val rawTarget = parts.getOrNull(1).orEmpty()
                        val pathOnly = rawTarget.substringBefore('?')

                        if (!method.equals("GET", ignoreCase = true) || pathOnly != REDIRECT_PATH) {
                            writeHttpResponse(
                                sock.getOutputStream(),
                                status = "404 Not Found",
                                bodyHtml = "<!DOCTYPE html><html><body>Not found</body></html>"
                            )
                        } else {
                            handledCallback = true
                            val callbackUri = Uri.parse("http://127.0.0.1:$port$rawTarget")
                            val outcome = completeAuthorization(callbackUri)
                            val html = buildCallbackLandingHtml(
                                success = outcome.isSuccess,
                                detail = outcome.exceptionOrNull()?.message.orEmpty()
                            )
                            writeHttpResponse(
                                sock.getOutputStream(),
                                status = if (outcome.isSuccess) "200 OK" else "400 Bad Request",
                                bodyHtml = html
                            )
                            onLoopbackComplete(outcome)
                        }
                    }

                    if (handledCallback) break
                }
            } finally {
                runCatching { serverSocket.close() }
                if (activeLoopbackSocket === serverSocket) {
                    activeLoopbackSocket = null
                }
            }
        }
    }

    private fun writeHttpResponse(out: java.io.OutputStream, status: String, bodyHtml: String) {
        val bytes = bodyHtml.toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 ").append(status).append("\r\n")
            append("Content-Type: text/html; charset=utf-8\r\n")
            append("Content-Length: ").append(bytes.size).append("\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        runCatching {
            out.write(headers.toByteArray(Charsets.US_ASCII))
            out.write(bytes)
            out.flush()
        }
    }

    private fun buildCallbackLandingHtml(success: Boolean, detail: String): String {
        val title = if (success) "Authorized" else "Authorization Failed"
        val safeDetail = if (success) {
            "Sign-in complete! Returning to CodePilot..."
        } else {
            escapeHtml(detail.ifBlank { "Please return to CodePilot and try again." }.take(240))
        }
        val accent = if (success) "#22c55e" else "#ef4444"
        return """<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width, initial-scale=1" />
<title>CodePilot OAuth</title>
<style>
  body { font-family: system-ui, -apple-system, sans-serif; background: #0f1117; color: #f3f4f6; display: flex; align-items: center; justify-content: center; min-height: 100vh; margin: 0; padding: 24px; }
  .card { max-width: 380px; width: 100%; background: #181c26; border: 1px solid #2b3142; border-radius: 16px; padding: 24px; text-align: center; }
  h1 { font-size: 20px; margin: 0 0 10px 0; color: $accent; }
  p { font-size: 14px; color: #cbd5e1; line-height: 1.5; margin: 0 0 20px 0; }
  a.btn { display: inline-block; background: #6366f1; color: #ffffff; text-decoration: none; font-weight: 600; padding: 12px 20px; border-radius: 10px; }
</style>
</head>
<body>
  <div class="card">
    <h1>$title</h1>
    <p>$safeDetail</p>
    <a class="btn" href="$RETURN_TO_APP_URI">Return to CodePilot</a>
  </div>
  <script>setTimeout(function(){ window.location.href = "$RETURN_TO_APP_URI"; }, 450);</script>
</body>
</html>"""
    }

    private fun escapeHtml(input: String): String = input
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

    private fun refreshAccessToken(serverId: String, existing: JSONObject): String? {
        val tokenEndpoint = existing.optString("token_endpoint")
        val refreshToken = existing.optString("refresh_token")
        val clientId = existing.optString("client_id")
        val clientSecret = existing.optString("client_secret")
        if (tokenEndpoint.isBlank() || refreshToken.isBlank() || clientId.isBlank()) return null
        if (!isAllowedOAuthUrl(tokenEndpoint)) return null

        val formBuilder = FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("refresh_token", refreshToken)
            .add("client_id", clientId)
        if (clientSecret.isNotBlank()) {
            formBuilder.add("client_secret", clientSecret)
        }
        val req = Request.Builder()
            .url(tokenEndpoint)
            .post(formBuilder.build())
            .header("Accept", "application/json")
            .header("User-Agent", "CodePilot-Android")
            .build()

        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val json = JSONObject(resp.body?.string().orEmpty())
                val newAccess = json.optString("access_token").takeIf { it.isNotBlank() } ?: return@use null
                val newRefresh = json.optString("refresh_token").ifBlank { refreshToken }
                val expiresInSec = json.optLong("expires_in", 3600L).coerceAtLeast(60L)
                val updated = JSONObject(existing.toString())
                    .put("access_token", newAccess)
                    .put("refresh_token", newRefresh)
                    .put("expires_at_ms", System.currentTimeMillis() + expiresInSec * 1000L)
                vault.storeSecret(oauthVaultAlias(serverId), updated.toString())
                newAccess
            }
        }.getOrNull()
    }

    private fun discoverOAuthMetadata(endpoint: String): AuthServerMetadata {
        val parsedUrl = endpoint.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Invalid MCP URL: $endpoint")
        val origin = buildString {
            append(parsedUrl.scheme)
            append("://")
            append(parsedUrl.host)
            val defaultPort = if (parsedUrl.scheme == "https") 443 else 80
            if (parsedUrl.port != defaultPort) append(":${parsedUrl.port}")
        }
        val endpointPath = parsedUrl.encodedPath.trimEnd('/')

        var resourceMetadataUrl: String? = null
        var challengeScopes: List<String> = emptyList()

        // 1. Probe MCP endpoint to capture RFC 9728 WWW-Authenticate header
        runCatching {
            val probeBody = JSONObject()
                .put("jsonrpc", "2.0")
                .put("id", 1)
                .put("method", "initialize")
                .put(
                    "params",
                    JSONObject()
                        .put("protocolVersion", "2025-03-26")
                        .put("capabilities", JSONObject())
                        .put("clientInfo", JSONObject().put("name", "CodePilot-Android").put("version", "1.7.0"))
                )
                .toString()
            val req = Request.Builder()
                .url(endpoint)
                .post(probeBody.toRequestBody(jsonMedia))
                .header("Accept", "application/json, text/event-stream")
                .header("User-Agent", "CodePilot-Android")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val wwwAuth = resp.header("WWW-Authenticate").orEmpty()
                if (wwwAuth.isNotBlank()) {
                    Regex("""resource_metadata="([^"]+)"""").find(wwwAuth)?.groupValues?.getOrNull(1)?.let {
                        if (isAllowedOAuthUrl(it)) resourceMetadataUrl = it
                    }
                    Regex("""scope="([^"]+)"""").find(wwwAuth)?.groupValues?.getOrNull(1)?.let { rawScopes ->
                        challengeScopes = rawScopes.split(Regex("\\s+")).filter { it.isNotBlank() }
                    }
                }
            }
        }

        // 2. Fetch Protected Resource Metadata (RFC 9728)
        val resourceCandidates = buildList {
            resourceMetadataUrl?.let { add(it) }
            if (endpointPath.isNotBlank() && endpointPath != "/") {
                add("$origin/.well-known/oauth-protected-resource$endpointPath")
            }
            add("$origin/.well-known/oauth-protected-resource")
        }.distinct()

        var authServerBase: String? = null
        var resourceUrl: String? = endpoint
        var resourceScopes: List<String> = challengeScopes

        for (candidate in resourceCandidates) {
            val meta = fetchJsonObject(candidate) ?: continue
            val authServers = meta.optJSONArray("authorization_servers")
            val firstAuthServer = authServers?.optString(0)?.takeIf { it.isNotBlank() }
            if (firstAuthServer != null && isAllowedOAuthUrl(firstAuthServer)) {
                authServerBase = firstAuthServer.trimEnd('/')
            }
            meta.optString("resource").takeIf { it.isNotBlank() }?.let { resourceUrl = it }
            if (resourceScopes.isEmpty()) {
                resourceScopes = jsonArrayToStrings(meta.optJSONArray("scopes_supported"))
            }
            if (authServerBase != null) break
        }

        // 3. Fetch Authorization Server Metadata (RFC 8414 + OIDC discovery)
        val authBase = authServerBase ?: origin
        val authParsed = authBase.toHttpUrlOrNull()
        val authOrigin = if (authParsed != null) {
            buildString {
                append(authParsed.scheme).append("://").append(authParsed.host)
                val defPort = if (authParsed.scheme == "https") 443 else 80
                if (authParsed.port != defPort) append(":${authParsed.port}")
            }
        } else {
            origin
        }
        val authPath = authParsed?.encodedPath?.trimEnd('/').orEmpty()

        val asCandidates = buildList {
            if (authPath.isNotBlank() && authPath != "/") {
                add("$authOrigin/.well-known/oauth-authorization-server$authPath")
                add("$authOrigin/.well-known/openid-configuration$authPath")
                add("$authBase/.well-known/openid-configuration")
            }
            add("$authOrigin/.well-known/oauth-authorization-server")
            add("$authOrigin/.well-known/openid-configuration")
            if (authOrigin != origin) {
                add("$origin/.well-known/oauth-authorization-server")
            }
        }.distinct()

        for (candidate in asCandidates) {
            val meta = fetchJsonObject(candidate) ?: continue
            val authEp = meta.optString("authorization_endpoint")
            val tokenEp = meta.optString("token_endpoint")
            if (authEp.isNotBlank() && tokenEp.isNotBlank()) {
                val regEp = meta.optString("registration_endpoint").takeIf { it.isNotBlank() }
                val scopes = resourceScopes.ifEmpty { jsonArrayToStrings(meta.optJSONArray("scopes_supported")) }
                return AuthServerMetadata(
                    authorizationEndpoint = authEp,
                    tokenEndpoint = tokenEp,
                    registrationEndpoint = regEp,
                    scopesSupported = scopes,
                    resourceUrl = resourceUrl
                )
            }
        }

        throw IllegalStateException(
            "Could not discover OAuth endpoints for $origin. If this server uses an API key or Bearer token, tap Edit and enter the token directly."
        )
    }

    private fun registerWithFallbackRedirectUris(
        registrationEndpoint: String,
        candidates: List<String>
    ): RegistrationOutcome {
        var lastError: Throwable? = null
        for (redirectUri in candidates) {
            try {
                val (clientId, clientSecret, echoedRedirect) = performDynamicClientRegistration(
                    registrationEndpoint = registrationEndpoint,
                    redirectUri = redirectUri
                )
                return RegistrationOutcome(
                    clientId = clientId,
                    clientSecret = clientSecret,
                    registeredRedirectUri = echoedRedirect ?: redirectUri
                )
            } catch (e: Throwable) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("OAuth dynamic client registration failed.")
    }

    private fun performDynamicClientRegistration(
        registrationEndpoint: String,
        redirectUri: String
    ): Triple<String, String?, String?> {
        val body = JSONObject()
            .put("client_name", "CodePilot Android")
            .put("redirect_uris", JSONArray().put(redirectUri))
            .put("grant_types", JSONArray().put("authorization_code").put("refresh_token"))
            .put("response_types", JSONArray().put("code"))
            .put("token_endpoint_auth_method", "none")
            .toString()
        val req = Request.Builder()
            .url(registrationEndpoint)
            .post(body.toRequestBody(jsonMedia))
            .header("Accept", "application/json")
            .header("User-Agent", "CodePilot-Android")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("OAuth client registration failed (HTTP ${resp.code}): ${SecretRedactor.redact(raw.take(240))}")
            }
            val json = JSONObject(raw)
            val clientId = json.optString("client_id")
            require(clientId.isNotBlank()) { "OAuth dynamic registration returned no client_id." }
            val clientSecret = json.optString("client_secret").takeIf { it.isNotBlank() }
            val echoedRedirects = jsonArrayToStrings(json.optJSONArray("redirect_uris"))
            val echoedMatch = echoedRedirects.firstOrNull { it == redirectUri } ?: echoedRedirects.firstOrNull()
            return Triple(clientId, clientSecret, echoedMatch)
        }
    }

    private fun fetchJsonObject(url: String): JSONObject? {
        if (!isAllowedOAuthUrl(url)) return null
        val req = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/json")
            .header("User-Agent", "CodePilot-Android")
            .build()
        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val raw = resp.body?.string().orEmpty().trim()
                if (!raw.startsWith("{")) return@use null
                JSONObject(raw)
            }
        }.getOrNull()
    }

    private fun jsonArrayToStrings(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optString(i).trim()
            if (s.isNotEmpty()) out.add(s)
        }
        return out
    }

    private fun generateRandomBase64Url(numBytes: Int): String {
        val bytes = ByteArray(numBytes)
        secureRandom.nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    private fun sha256Base64Url(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.US_ASCII))
        return Base64.encodeToString(digest, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    companion object {
        const val REDIRECT_SCHEME = "codepilot"
        const val REDIRECT_HOST = "oauth"
        const val REDIRECT_PATH = "/callback"
        const val DONE_PATH = "/done"
        const val REDIRECT_URI = "$REDIRECT_SCHEME://$REDIRECT_HOST$REDIRECT_PATH"
        const val RETURN_TO_APP_URI = "$REDIRECT_SCHEME://$REDIRECT_HOST$DONE_PATH"
        const val PREFERRED_LOOPBACK_PORT = 18923
        const val DEFAULT_LOOPBACK_REDIRECT_URI = "http://127.0.0.1:$PREFERRED_LOOPBACK_PORT$REDIRECT_PATH"
        private const val SESSION_TTL_MS = 10 * 60 * 1000L
        private const val LOOPBACK_LISTEN_TIMEOUT_MS = 5 * 60 * 1000

        fun oauthVaultAlias(serverId: String): String = "mcp_oauth_$serverId"

        /**
         * Cleans user-pasted MCP URLs, including Markdown links such as
         * `[https://mcp.canva.com/mcp](https://mcp.canva.com/mcp)` or `<https://mcp.canva.com/mcp>`.
         */
        fun sanitizeEndpointUrl(raw: String): String {
            var cleaned = raw.trim()
            if (cleaned.isEmpty()) return ""
            // Markdown link: [label](https://...)
            val mdLinkRegex = Regex("""\[[^\]]*]\((https?://[^)\s]+)\)""", RegexOption.IGNORE_CASE)
            mdLinkRegex.find(cleaned)?.groupValues?.getOrNull(1)?.let { extracted ->
                cleaned = extracted.trim()
            }
            // Angle-bracketed or quoted URL
            cleaned = cleaned.trim('<', '>', '"', '\'', '`', ' ')
            // If pasted with surrounding prose, pull out the first http(s) URL
            if (!cleaned.startsWith("http://", ignoreCase = true) && !cleaned.startsWith("https://", ignoreCase = true)) {
                Regex("""https?://[^\s\]\)"'<>`]+""", RegexOption.IGNORE_CASE).find(cleaned)?.value?.let {
                    cleaned = it
                }
            }
            return cleaned.trimEnd('.', ',', ';')
        }

        fun isAllowedOAuthUrl(url: String): Boolean {
            val parsed = url.toHttpUrlOrNull() ?: return false
            if (parsed.scheme.equals("https", ignoreCase = true)) return true
            if (parsed.scheme.equals("http", ignoreCase = true)) {
                val host = parsed.host.lowercase()
                return host == "localhost" || host == "127.0.0.1"
            }
            return false
        }
    }
}
