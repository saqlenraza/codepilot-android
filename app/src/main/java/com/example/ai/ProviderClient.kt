package com.example.ai

import com.example.core.security.KeystoreVault
import com.example.core.security.SecretRedactor
import com.example.data.local.ProviderConfigEntity
import com.example.data.prefs.ReasoningEffort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.TimeUnit

data class LlmToolDefinition(
    val name: String,
    val description: String,
    val parametersSchema: JSONObject
)

data class LlmToolCall(
    val id: String,
    val name: String,
    val argumentsJson: String,
    val thoughtSignature: String? = null
)

data class LlmImageAttachment(
    val mimeType: String,
    val base64Data: String,
    val label: String = ""
)

data class LlmMessage(
    val role: String, // system, user, assistant, tool
    val content: String,
    val toolCalls: List<LlmToolCall> = emptyList(),
    val toolCallId: String? = null,
    val toolName: String? = null,
    val images: List<LlmImageAttachment> = emptyList(),
    val cacheable: Boolean = false
)

data class LlmResponse(
    val text: String,
    val toolCalls: List<LlmToolCall>,
    val providerId: String,
    val providerName: String,
    val modelId: String,
    val totalTokens: Int,
    val finishReason: String? = null,
    val promptTokens: Int = 0,
    val outputTokens: Int = 0,
    val cachedTokens: Int = 0
)

data class ConnectionTestResult(
    val message: String,
    val resolvedUrl: String,
    val workingEndpointPath: String? = null,
    val workingBaseUrl: String? = null,
    val retriedWithAlternatePath: Boolean = false
)

sealed class ProviderCallException(message: String, val retryableForFallback: Boolean) : Exception(message) {
    class InvalidCredentials(message: String) : ProviderCallException(message, retryableForFallback = false)
    class RateLimited(
        message: String,
        val retryAfterSeconds: Double? = null,
        val reportedLimitTokens: Int? = null
    ) : ProviderCallException(message, retryableForFallback = true)
    class PayloadTooLarge(
        message: String,
        val reportedLimitTokens: Int? = null
    ) : ProviderCallException(message, retryableForFallback = true)
    class ServerFailure(message: String) : ProviderCallException(message, retryableForFallback = true)
    class NetworkFailure(message: String) : ProviderCallException(message, retryableForFallback = true)
    class CapabilityMismatch(message: String) : ProviderCallException(message, retryableForFallback = true)
    class BadRequest(message: String) : ProviderCallException(message, retryableForFallback = false)
}

/**
 * Direct native HTTP client for Anthropic, OpenAI-compatible (OpenAI, Mistral, DeepSeek,
 * OpenRouter, Groq, Together, Fireworks, Ollama, LM Studio, Custom), and Google Gemini APIs.
 * Supports real SSE streaming with live progress updates and instant coroutine cancellation.
 * Reads encrypted BYOK keys from KeystoreVault on demand and never logs credentials.
 */
class ProviderClient internal constructor(
    private val vault: KeystoreVault,
    private val keyPoolManager: ApiKeyPoolManager = ApiKeyPoolManager(vault),
    private val baseHttpClient: OkHttpClient = defaultHttpClient()
) {

    constructor(
        vault: KeystoreVault,
        keyPoolManager: ApiKeyPoolManager = ApiKeyPoolManager(vault)
    ) : this(vault, keyPoolManager, defaultHttpClient())

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private fun buildHttpClient(timeoutSeconds: Int): OkHttpClient {
        val readSec = timeoutSeconds.toLong().coerceIn(120, 240)
        return if (readSec == 180L) {
            baseHttpClient
        } else {
            baseHttpClient.newBuilder()
                .readTimeout(readSec, TimeUnit.SECONDS)
                .build()
        }
    }

    suspend fun chatCompletion(
        provider: ProviderConfigEntity,
        messages: List<LlmMessage>,
        tools: List<LlmToolDefinition>,
        reasoningEffort: ReasoningEffort,
        onProgress: (String) -> Unit = {},
        onTokenDelta: (String) -> Unit = {},
        onKeySwitch: suspend (FallbackSwitchEvent) -> Unit = {},
        promptCachingEnabled: Boolean = true
    ): LlmResponse = withContext(Dispatchers.IO) {
        val requiresKey = provider.authType != "NONE"

        if (provider.modelId.isBlank()) {
            throw ProviderCallException.BadRequest(
                "No model selected for ${provider.name}. Open Settings and select a model."
            )
        }

        val keyEntries = if (requiresKey) {
            keyPoolManager.getKeysForExecution(provider)
        } else {
            listOf(ProviderApiKeyEntry(id = "none", label = "No Auth", key = ""))
        }

        if (requiresKey && keyEntries.isEmpty()) {
            val msg = if (keyPoolManager.hasDecryptionError(provider)) {
                "Your saved API key for ${provider.name} could not be decrypted because Android Keystore was reset. Please re-enter your API key in Settings -> AI Provider."
            } else {
                "${provider.name} requires an API key. Add your key in Settings -> AI Provider."
            }
            throw ProviderCallException.InvalidCredentials(msg)
        }

        val knownSecrets = keyEntries.map { it.key }.filter { it.isNotBlank() }
        var lastError: ProviderCallException? = null

        for (index in keyEntries.indices) {
            val entry = keyEntries[index]
            var socketRetryUsed = false
            var busyRetryAttempt = 0
            while (true) {
                try {
                    return@withContext executeWithKey(
                        provider = provider,
                        apiKey = entry.key,
                        messages = messages,
                        tools = tools,
                        reasoningEffort = reasoningEffort,
                        knownSecrets = knownSecrets,
                        onProgress = onProgress,
                        onTokenDelta = onTokenDelta,
                        promptCachingEnabled = promptCachingEnabled
                    )
                } catch (e: ProviderCallException) {
                    if (e is ProviderCallException.NetworkFailure &&
                        !socketRetryUsed &&
                        isTransientSocketDrop(e.message.orEmpty())
                    ) {
                        socketRetryUsed = true
                        onProgress("Connection dropped — reconnecting...")
                        kotlinx.coroutines.delay(TRANSIENT_SOCKET_RETRY_DELAY_MS)
                        continue
                    }
                    if (e is ProviderCallException.ServerFailure &&
                        busyRetryAttempt < BUSY_SERVER_RETRY_DELAYS_MS.size &&
                        isBusyOrOverloadedServer(e.message.orEmpty())
                    ) {
                        val waitMs = BUSY_SERVER_RETRY_DELAYS_MS[busyRetryAttempt]
                        busyRetryAttempt++
                        var remainingMs = waitMs
                        while (remainingMs > 0L) {
                            val secLeft = ((remainingMs + 999L) / 1000L).coerceAtLeast(1L)
                            onProgress("Server busy — retrying in ${secLeft}s (${busyRetryAttempt}/${BUSY_SERVER_RETRY_DELAYS_MS.size})...")
                            val stepMs = minOf(remainingMs, 1_000L)
                            kotlinx.coroutines.delay(stepMs)
                            remainingMs -= stepMs
                        }
                        continue
                    }
                    lastError = e
                    val nextEntry = keyEntries.getOrNull(index + 1)
                    val shouldRotateKey = when (e) {
                        is ProviderCallException.RateLimited -> true
                        is ProviderCallException.ServerFailure -> true
                        is ProviderCallException.NetworkFailure -> true
                        // If a backup key exists on this same provider, rotate past an expired/revoked key too
                        is ProviderCallException.InvalidCredentials -> nextEntry != null
                        else -> false
                    }
                    if (requiresKey && shouldRotateKey) {
                        val cooldownMs = when {
                            e is ProviderCallException.InvalidCredentials -> ApiKeyPoolManager.COOLDOWN_AUTH_ERROR_MS
                            e is ProviderCallException.RateLimited && isQuotaOrBillingMessage(e.message.orEmpty()) ->
                                ApiKeyPoolManager.COOLDOWN_QUOTA_EXHAUSTED_MS
                            e is ProviderCallException.RateLimited -> ApiKeyPoolManager.COOLDOWN_RATE_LIMIT_MS
                            else -> ApiKeyPoolManager.COOLDOWN_SERVER_ERROR_MS
                        }
                        keyPoolManager.markKeyCooldown(provider.id, entry.id, cooldownMs)
                    }
                    if (shouldRotateKey && nextEntry != null) {
                        val reason = (e.message ?: "Key limit reached").take(140)
                        onProgress("Switching to ${nextEntry.label}...")
                        onKeySwitch(
                            FallbackSwitchEvent(
                                fromProvider = "${provider.name} (${entry.label})",
                                toProvider = "${provider.name} (${nextEntry.label})",
                                reason = reason
                            )
                        )
                        break
                    }
                    throw e
                }
            }
        }
        throw lastError ?: ProviderCallException.ServerFailure("${provider.name} failed across all configured keys.")
    }

    private suspend fun executeWithKey(
        provider: ProviderConfigEntity,
        apiKey: String,
        messages: List<LlmMessage>,
        tools: List<LlmToolDefinition>,
        reasoningEffort: ReasoningEffort,
        knownSecrets: List<String>,
        onProgress: (String) -> Unit,
        onTokenDelta: (String) -> Unit,
        promptCachingEnabled: Boolean = true
    ): LlmResponse {
        val type = ProviderType.fromId(provider.providerType)
        // Always sort tool definitions deterministically by name for byte-stable prefix caching
        val orderedTools = tools.sortedBy { it.name }
        return when (type) {
            ProviderType.ANTHROPIC -> callAnthropic(
                provider = provider,
                apiKey = apiKey,
                messages = messages,
                tools = orderedTools,
                reasoningEffort = reasoningEffort,
                knownSecrets = knownSecrets,
                onProgress = onProgress,
                onTokenDelta = onTokenDelta,
                promptCachingEnabled = promptCachingEnabled
            )
            ProviderType.GEMINI -> callGemini(
                provider = provider,
                apiKey = apiKey,
                messages = messages,
                tools = orderedTools,
                reasoningEffort = reasoningEffort,
                knownSecrets = knownSecrets,
                onProgress = onProgress,
                onTokenDelta = onTokenDelta
            )
            else -> callOpenAiCompatible(
                provider = provider,
                apiKey = apiKey,
                messages = messages,
                tools = orderedTools,
                reasoningEffort = reasoningEffort,
                knownSecrets = knownSecrets,
                onProgress = onProgress,
                onTokenDelta = onTokenDelta
            )
        }
    }

    private class ToolCallAccumulator {
        var id: String = ""
        val name = StringBuilder()
        val arguments = StringBuilder()
    }

    private suspend fun callOpenAiCompatible(
        provider: ProviderConfigEntity,
        apiKey: String,
        messages: List<LlmMessage>,
        tools: List<LlmToolDefinition>,
        reasoningEffort: ReasoningEffort,
        knownSecrets: List<String>,
        onProgress: (String) -> Unit,
        onTokenDelta: (String) -> Unit
    ): LlmResponse {
        val url = joinUrl(provider.baseUrl, provider.endpointPath)
        val providerType = ProviderType.fromId(provider.providerType)
        val supportsStreamUsageOptions = providerType in STREAM_OPTIONS_PROVIDERS
        val hasAnyImages = messages.any { it.images.isNotEmpty() }

        // OpenAI-compatible, DeepSeek, Mistral, OpenRouter, Groq, etc. rely on automatic prefix caching:
        // NEVER emit Anthropic-specific `cache_control` fields here (unknown fields cause HTTP 400).
        fun buildPayload(
            includeReasoning: Boolean,
            useStreaming: Boolean,
            includeImages: Boolean,
            includeStreamOptions: Boolean
        ): JSONObject = JSONObject().apply {
            put("model", provider.modelId)
            put("stream", useStreaming)
            if (useStreaming && includeStreamOptions && supportsStreamUsageOptions) {
                put("stream_options", JSONObject().put("include_usage", true))
            }
            val normalizedMessages = mergeConsecutiveUserMessages(messages)
            val msgArray = JSONArray()
            normalizedMessages.forEach { msg ->
                val obj = JSONObject().put("role", msg.role)
                if (msg.role == "tool") {
                    obj.put("tool_call_id", msg.toolCallId ?: "call_0")
                    if (!msg.toolName.isNullOrBlank()) {
                        obj.put("name", msg.toolName)
                    }
                    obj.put("content", msg.content)
                } else if (msg.role == "user" && msg.images.isNotEmpty() && includeImages) {
                    val contentParts = JSONArray()
                    contentParts.put(
                        JSONObject()
                            .put("type", "text")
                            .put("text", msg.content.ifBlank { "Analyze the attached image(s)." })
                    )
                    msg.images.forEach { img ->
                        contentParts.put(
                            JSONObject()
                                .put("type", "image_url")
                                .put("image_url", JSONObject().put("url", "data:${img.mimeType};base64,${img.base64Data}"))
                        )
                    }
                    obj.put("content", contentParts)
                } else {
                    // Always send a string (empty string rather than JSON null) for universal OpenAI-compat proxy support
                    val textBody = if (msg.role == "user" && msg.images.isNotEmpty() && !includeImages) {
                        val labels = msg.images.mapNotNull { it.label.takeIf(String::isNotBlank) }.joinToString(", ")
                        val suffix = if (labels.isNotBlank()) " ($labels)" else ""
                        "${msg.content}\n[Note: ${msg.images.size} attached image(s)$suffix omitted because this endpoint does not support vision inputs.]".trim()
                    } else {
                        msg.content
                    }
                    obj.put("content", textBody)
                    if (msg.toolCalls.isNotEmpty()) {
                        val tcArr = JSONArray()
                        msg.toolCalls.forEach { tc ->
                            tcArr.put(
                                JSONObject()
                                    .put("id", tc.id)
                                    .put("type", "function")
                                    .put(
                                        "function",
                                        JSONObject().put("name", tc.name).put("arguments", tc.argumentsJson)
                                    )
                            )
                        }
                        obj.put("tool_calls", tcArr)
                    }
                }
                msgArray.put(obj)
            }
            put("messages", msgArray)

            if (provider.supportsTools && tools.isNotEmpty()) {
                val toolsArray = JSONArray()
                tools.forEach { tool ->
                    toolsArray.put(
                        JSONObject()
                            .put("type", "function")
                            .put(
                                "function",
                                JSONObject()
                                    .put("name", tool.name)
                                    .put("description", tool.description)
                                    .put("parameters", sanitizeSchemaForOpenAi(tool.parametersSchema))
                            )
                    )
                }
                put("tools", toolsArray)
                put("tool_choice", "auto")
            }

            if (includeReasoning && provider.supportsReasoning && reasoningEffort != ReasoningEffort.AUTO) {
                put("reasoning_effort", reasoningEffort.name.lowercase())
            }
            // Request an explicit context window for local Ollama servers (whose default is often 2048/4096)
            if (provider.providerType == ProviderType.OLLAMA.id) {
                val targetCtx = provider.contextLength.takeIf { it >= 4096 }?.coerceAtMost(65_536) ?: 16_384
                put("options", JSONObject().put("num_ctx", targetCtx))
            }
        }

        suspend fun executeRequest(
            includeReasoning: Boolean,
            useStreaming: Boolean,
            includeImages: Boolean,
            includeStreamOptions: Boolean
        ): LlmResponse {
            val payload = buildPayload(
                includeReasoning = includeReasoning,
                useStreaming = useStreaming,
                includeImages = includeImages,
                includeStreamOptions = includeStreamOptions
            )
            val reqBuilder = Request.Builder()
                .url(url)
                .post(payload.toString().toRequestBody(jsonMediaType))
                .header("Content-Type", "application/json")
                .header("Accept", if (useStreaming) "text/event-stream, application/json" else "application/json")
            applyAuthHeaders(reqBuilder, provider, apiKey)
            applyCustomHeaders(reqBuilder, provider)

            onProgress("Waiting for ${provider.modelId.substringAfterLast('/')}...")
            return executeHttpStreamAware(provider, reqBuilder.build(), knownSecrets) { response, isCancelled ->
                val contentType = response.header("Content-Type").orEmpty().lowercase()
                if (useStreaming && (contentType.contains("text/event-stream") || contentType.contains("event-stream"))) {
                    parseOpenAiSseStream(provider, response, onProgress, onTokenDelta, isCancelled)
                } else {
                    val bodyText = response.body?.string().orEmpty()
                    val trimmed = bodyText.trimStart()
                    if (trimmed.startsWith("data:") || trimmed.contains("\ndata:")) {
                        parseOpenAiSseLines(provider, bodyText.lineSequence(), onProgress, onTokenDelta, isCancelled)
                    } else {
                        parseOpenAiJsonBody(provider, bodyText)
                    }
                }
            }
        }

        var includeReasoning = true
        var useStreaming = true
        var includeImages = hasAnyImages
        var includeStreamOptions = supportsStreamUsageOptions
        var attempts = 0
        while (true) {
            try {
                return executeRequest(includeReasoning, useStreaming, includeImages, includeStreamOptions)
            } catch (badReq: ProviderCallException.BadRequest) {
                attempts++
                if (attempts >= 4) throw badReq
                val msgLower = badReq.message.orEmpty().lowercase()
                when {
                    includeStreamOptions && (msgLower.contains("stream_options") || msgLower.contains("include_usage")) -> {
                        includeStreamOptions = false
                    }
                    includeImages && (msgLower.contains("image") || msgLower.contains("vision") || msgLower.contains("multimodal") || msgLower.contains("content") || msgLower.contains("array")) -> {
                        includeImages = false
                    }
                    useStreaming && msgLower.contains("stream") -> {
                        useStreaming = false
                        includeStreamOptions = false
                        if (msgLower.contains("reasoning")) includeReasoning = false
                    }
                    includeReasoning && (msgLower.contains("reasoning") || msgLower.contains("unsupported")) -> {
                        includeReasoning = false
                    }
                    else -> throw badReq
                }
            }
        }
    }

    private fun parseOpenAiSseStream(
        provider: ProviderConfigEntity,
        response: Response,
        onProgress: (String) -> Unit,
        onTokenDelta: (String) -> Unit,
        isCancelled: () -> Boolean = { false }
    ): LlmResponse {
        val source = response.body?.charStream()?.buffered()
            ?: throw ProviderCallException.ServerFailure("${provider.name} returned empty stream.")
        source.use { reader ->
            val seq = generateSequence {
                if (isCancelled()) throw CancellationException("Request cancelled")
                reader.readLine()
            }
            return parseOpenAiSseLines(provider, seq, onProgress, onTokenDelta, isCancelled)
        }
    }

    private fun parseOpenAiSseLines(
        provider: ProviderConfigEntity,
        lines: Sequence<String>,
        onProgress: (String) -> Unit,
        onTokenDelta: (String) -> Unit,
        isCancelled: () -> Boolean = { false }
    ): LlmResponse {
        val contentBuilder = StringBuilder()
        var reasoningChars = 0
        val toolAccumulators = TreeMap<Int, ToolCallAccumulator>()
        var totalTokens = 0
        var promptTokens = 0
        var outputTokens = 0
        var cachedTokens = 0
        var finishReason: String? = null
        var lastEmitAt = 0L

        fun maybeEmitProgress(force: Boolean = false) {
            val now = System.currentTimeMillis()
            if (!force && now - lastEmitAt < 280L) return
            lastEmitAt = now
            val status = when {
                toolAccumulators.isNotEmpty() -> {
                    val latest = toolAccumulators.values.last()
                    val fn = latest.name.toString().ifBlank { "tool" }
                    val argLen = latest.arguments.length
                    val pathHint = extractPartialPathHint(latest.arguments.toString())
                    val sizeText = formatBytesCompact(argLen)
                    when {
                        fn == "write_file" && pathHint != null -> "Writing $pathHint ($sizeText)..."
                        fn == "patch_file" && pathHint != null -> "Patching $pathHint ($sizeText)..."
                        fn == "write_file" -> "Generating file ($sizeText)..."
                        else -> "Preparing $fn ($sizeText)..."
                    }
                }
                contentBuilder.isNotEmpty() -> {
                    "Writing response (${formatBytesCompact(contentBuilder.length)})..."
                }
                reasoningChars > 0 -> {
                    "Thinking (${formatBytesCompact(reasoningChars)})..."
                }
                else -> "Connected to ${provider.modelId.substringAfterLast('/')}..."
            }
            onProgress(status)
        }

        for (rawLine in lines) {
            if (isCancelled()) throw CancellationException("Request cancelled")
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith(":")) continue
            if (!line.startsWith("data:")) continue
            val data = line.removePrefix("data:").trim()
            if (data == "[DONE]") break
            if (!data.startsWith("{")) continue

            val chunk = runCatching { JSONObject(data) }.getOrNull() ?: continue

            // Surface inline SSE error objects cleanly
            if (chunk.has("error") && !chunk.isNull("error")) {
                val errObj = chunk.optJSONObject("error")
                val errMsg = errObj?.optString("message")?.ifBlank { null }
                    ?: chunk.optString("error", "Upstream stream error")
                throw ProviderCallException.ServerFailure("${provider.name}: $errMsg")
            }

            chunk.optJSONObject("usage")?.let { u ->
                val pt = u.optInt("prompt_tokens", 0)
                val ct = u.optInt("completion_tokens", 0)
                val tt = u.optInt("total_tokens", 0)
                val cached = parseOpenAiCachedTokens(u)
                if (pt > 0) promptTokens = pt
                if (ct > 0) outputTokens = ct
                if (cached > 0) cachedTokens = cached
                if (tt > 0) {
                    totalTokens = tt
                } else if (pt + ct > 0) {
                    totalTokens = pt + ct
                }
            }

            val choice = chunk.optJSONArray("choices")?.optJSONObject(0) ?: continue
            val fr = choice.optString("finish_reason", "")
            if (fr.isNotBlank() && fr != "null") finishReason = fr

            val delta = choice.optJSONObject("delta") ?: choice.optJSONObject("message") ?: continue
            if (!delta.isNull("content")) {
                val piece = delta.optString("content", "")
                if (piece.isNotEmpty()) {
                    contentBuilder.append(piece)
                    onTokenDelta(piece)
                    maybeEmitProgress()
                }
            }
            if (!delta.isNull("reasoning_content")) {
                val r = delta.optString("reasoning_content", "")
                if (r.isNotEmpty()) {
                    reasoningChars += r.length
                    maybeEmitProgress()
                }
            } else if (!delta.isNull("reasoning")) {
                val r = delta.optString("reasoning", "")
                if (r.isNotEmpty()) {
                    reasoningChars += r.length
                    maybeEmitProgress()
                }
            }

            val tcArr = delta.optJSONArray("tool_calls")
            if (tcArr != null) {
                for (i in 0 until tcArr.length()) {
                    val tc = tcArr.optJSONObject(i) ?: continue
                    val idx = tc.optInt("index", i)
                    val acc = toolAccumulators.getOrPut(idx) { ToolCallAccumulator() }
                    val id = tc.optString("id", "")
                    if (id.isNotBlank()) acc.id = id
                    val fn = tc.optJSONObject("function")
                    if (fn != null) {
                        val fnName = fn.optString("name", "")
                        if (fnName.isNotEmpty()) acc.name.append(fnName)
                        val argsPart = fn.opt("arguments")
                        when (argsPart) {
                            is String -> if (argsPart.isNotEmpty()) acc.arguments.append(argsPart)
                            is JSONObject -> acc.arguments.append(argsPart.toString())
                        }
                    }
                }
                maybeEmitProgress()
            }
        }

        val parsedCalls = mutableListOf<LlmToolCall>()
        toolAccumulators.values.forEach { acc ->
            val fnName = acc.name.toString().trim()
            if (fnName.isNotEmpty()) {
                parsedCalls.add(
                    LlmToolCall(
                        id = acc.id.ifBlank { "call_${UUID.randomUUID().toString().take(8)}" },
                        name = fnName,
                        argumentsJson = acc.arguments.toString().ifBlank { "{}" }
                    )
                )
            }
        }

        val rawContent = contentBuilder.toString()
        val (cleanContent, finalCalls) = parseInlineToolCallsFallback(rawContent, parsedCalls)

        return LlmResponse(
            text = cleanContent,
            toolCalls = finalCalls,
            providerId = provider.id,
            providerName = provider.name,
            modelId = provider.modelId,
            totalTokens = if (totalTokens > 0) totalTokens else promptTokens + outputTokens,
            finishReason = finishReason,
            promptTokens = promptTokens,
            outputTokens = outputTokens,
            cachedTokens = cachedTokens
        )
    }

    private fun parseOpenAiJsonBody(provider: ProviderConfigEntity, bodyText: String): LlmResponse =
        OpenAiCompatibleAdapter.parseJsonBody(provider, bodyText)

    private fun parseInlineToolCallsFallback(
        rawContent: String,
        existingCalls: MutableList<LlmToolCall>
    ): Pair<String, List<LlmToolCall>> =
        OpenAiCompatibleAdapter.parseInlineToolCallsFallback(rawContent, existingCalls)

    private fun extractPartialPathHint(partialArgs: String): String? {
        val match = Regex(""""path"\s*:\s*"([^"\\]{1,80})"""").find(partialArgs) ?: return null
        return match.groupValues[1].substringAfterLast('/')
    }

    private fun formatBytesCompact(chars: Int): String = when {
        chars < 1024 -> "$chars B"
        else -> "${"%.1f".format(chars / 1024.0)} KB"
    }

    private suspend fun callAnthropic(
        provider: ProviderConfigEntity,
        apiKey: String,
        messages: List<LlmMessage>,
        tools: List<LlmToolDefinition>,
        reasoningEffort: ReasoningEffort,
        knownSecrets: List<String>,
        onProgress: (String) -> Unit,
        onTokenDelta: (String) -> Unit,
        promptCachingEnabled: Boolean = true
    ): LlmResponse {
        val url = joinUrl(provider.baseUrl, provider.endpointPath.ifBlank { "/v1/messages" })
        val systemMessages = messages.filter { it.role == "system" && it.content.isNotBlank() }
        val nonSystem = mergeConsecutiveUserMessages(messages.filter { it.role != "system" })
        val hasAnyImages = nonSystem.any { it.images.isNotEmpty() }

        fun buildAnthropicMessages(includeImages: Boolean): JSONArray {
            val msgArray = JSONArray()
            fun appendAnthropicBlockMessage(role: String, newBlocks: List<JSONObject>) {
                if (newBlocks.isEmpty()) return
                val lastIdx = msgArray.length() - 1
                if (lastIdx >= 0) {
                    val prev = msgArray.optJSONObject(lastIdx)
                    if (prev != null && prev.optString("role") == role) {
                        val prevContent = prev.opt("content")
                        val arr = when (prevContent) {
                            is JSONArray -> prevContent
                            is String -> JSONArray().apply {
                                if (prevContent.isNotBlank()) put(JSONObject().put("type", "text").put("text", prevContent))
                            }.also { prev.put("content", it) }
                            else -> JSONArray().also { prev.put("content", it) }
                        }
                        newBlocks.forEach { arr.put(it) }
                        return
                    }
                }
                val arr = JSONArray()
                newBlocks.forEach { arr.put(it) }
                msgArray.put(JSONObject().put("role", role).put("content", arr))
            }

            nonSystem.forEach { msg ->
                when (msg.role) {
                    "tool" -> {
                        val block = JSONObject()
                            .put("type", "tool_result")
                            .put("tool_use_id", msg.toolCallId ?: "tool_0")
                            .put("content", msg.content)
                        appendAnthropicBlockMessage("user", listOf(block))
                    }
                    "assistant" -> {
                        val blocks = mutableListOf<JSONObject>()
                        if (msg.content.isNotBlank()) {
                            blocks.add(JSONObject().put("type", "text").put("text", msg.content))
                        }
                        msg.toolCalls.forEach { tc ->
                            val inputObj = runCatching { JSONObject(tc.argumentsJson) }.getOrDefault(JSONObject())
                            blocks.add(
                                JSONObject()
                                    .put("type", "tool_use")
                                    .put("id", tc.id)
                                    .put("name", tc.name)
                                    .put("input", inputObj)
                            )
                        }
                        appendAnthropicBlockMessage("assistant", blocks)
                    }
                    else -> {
                        val blocks = mutableListOf<JSONObject>()
                        if (includeImages && msg.images.isNotEmpty()) {
                            msg.images.forEach { img ->
                                blocks.add(
                                    JSONObject()
                                        .put("type", "image")
                                        .put(
                                            "source",
                                            JSONObject()
                                                .put("type", "base64")
                                                .put("media_type", img.mimeType)
                                                .put("data", img.base64Data)
                                        )
                                )
                            }
                        }
                        val textVal = msg.content.ifBlank {
                            if (msg.images.isNotEmpty()) "Analyze the attached image(s)." else ""
                        }
                        if (textVal.isNotBlank()) {
                            blocks.add(JSONObject().put("type", "text").put("text", textVal))
                        }
                        appendAnthropicBlockMessage("user", blocks)
                    }
                }
            }
            return msgArray
        }

        fun buildAnthropicPayload(
            includeThinking: Boolean,
            useStreaming: Boolean,
            usePromptCache: Boolean,
            includeImages: Boolean
        ): JSONObject = JSONObject().apply {
            val maxCacheBreakpoints = 4
            var cacheBreakpointsUsed = 0

            put("model", provider.modelId)
            put("max_tokens", 8192)
            put("stream", useStreaming)

            // Breakpoint 1 (Anthropic evaluation order: tools -> system -> messages): tools
            if (provider.supportsTools && tools.isNotEmpty()) {
                val arr = JSONArray()
                tools.forEachIndexed { idx, tool ->
                    val toolObj = JSONObject()
                        .put("name", tool.name)
                        .put("description", tool.description)
                        .put("input_schema", sanitizeSchemaForOpenAi(tool.parametersSchema))
                    if (usePromptCache && idx == tools.lastIndex && cacheBreakpointsUsed < maxCacheBreakpoints) {
                        toolObj.put("cache_control", JSONObject().put("type", "ephemeral"))
                        cacheBreakpointsUsed++
                    }
                    arr.put(toolObj)
                }
                put("tools", arr)
            }

            // Breakpoint 2: last stable cacheable system block (covers static system prompt + AGENTS.md + skills index)
            if (systemMessages.isNotEmpty()) {
                if (usePromptCache) {
                    val lastCacheableSystemIdx = systemMessages.indexOfLast { it.cacheable }
                    val sysArr = JSONArray()
                    systemMessages.forEachIndexed { idx, sm ->
                        val block = JSONObject()
                            .put("type", "text")
                            .put("text", sm.content)
                        if (idx == lastCacheableSystemIdx && cacheBreakpointsUsed < maxCacheBreakpoints) {
                            block.put("cache_control", JSONObject().put("type", "ephemeral"))
                            cacheBreakpointsUsed++
                        }
                        sysArr.put(block)
                    }
                    put("system", sysArr)
                } else {
                    put("system", systemMessages.joinToString("\n\n") { it.content })
                }
            }

            // Breakpoint 3: last stable history message (immediately preceding the current user turn / volatile context)
            val builtMessages = buildAnthropicMessages(includeImages)
            if (usePromptCache && builtMessages.length() >= 2 && cacheBreakpointsUsed < maxCacheBreakpoints) {
                val lastStableMsg = builtMessages.optJSONObject(builtMessages.length() - 2)
                val contentArr = lastStableMsg?.optJSONArray("content")
                if (contentArr != null && contentArr.length() > 0) {
                    val targetBlock = contentArr.optJSONObject(contentArr.length() - 1)
                    val blockType = targetBlock?.optString("type").orEmpty()
                    if (targetBlock != null && blockType in setOf("text", "tool_use", "tool_result", "image")) {
                        targetBlock.put("cache_control", JSONObject().put("type", "ephemeral"))
                        cacheBreakpointsUsed++
                    }
                }
            }
            put("messages", builtMessages)

            if (includeThinking && provider.supportsReasoning && reasoningEffort != ReasoningEffort.AUTO) {
                val budget = when (reasoningEffort) {
                    ReasoningEffort.LOW -> 1024
                    ReasoningEffort.MEDIUM -> 4096
                    ReasoningEffort.HIGH -> 10000
                    ReasoningEffort.AUTO -> 0
                }
                if (budget > 0) {
                    put("thinking", JSONObject().put("type", "enabled").put("budget_tokens", budget))
                }
            }
        }

        fun parseAnthropicJsonBody(bodyText: String): LlmResponse =
            AnthropicAdapter.parseJsonBody(provider, bodyText)

        fun parseAnthropicSseLines(
            lines: Sequence<String>,
            isCancelled: () -> Boolean = { false }
        ): LlmResponse {
            val textBuilder = StringBuilder()
            val toolAccumulators = TreeMap<Int, ToolCallAccumulator>()
            var inputTokens = 0
            var outputTokens = 0
            var cachedTokens = 0
            var thinkingChars = 0
            var finishReason: String? = null
            var lastEmitAt = 0L

            fun emitProgress(status: String, force: Boolean = false) {
                val now = System.currentTimeMillis()
                if (!force && now - lastEmitAt < 280L) return
                lastEmitAt = now
                onProgress(status)
            }

            for (rawLine in lines) {
                if (isCancelled()) throw CancellationException("Request cancelled")
                val line = rawLine.trim()
                if (!line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (!data.startsWith("{")) continue
                val obj = runCatching { JSONObject(data) }.getOrNull() ?: continue
                val eventType = obj.optString("type", "")
                when (eventType) {
                    "error" -> {
                        val errMsg = obj.optJSONObject("error")?.optString("message")
                            ?: obj.optString("message", "Anthropic stream error")
                        throw ProviderCallException.ServerFailure("${provider.name}: $errMsg")
                    }
                    "message_start" -> {
                        val u = obj.optJSONObject("message")?.optJSONObject("usage")
                        if (u != null) {
                            val cacheRead = u.optInt("cache_read_input_tokens", 0)
                            val cacheCreate = u.optInt("cache_creation_input_tokens", 0)
                            cachedTokens = cacheRead
                            inputTokens = u.optInt("input_tokens", 0) + cacheRead + cacheCreate
                        }
                    }
                    "content_block_start" -> {
                        val idx = obj.optInt("index", 0)
                        val cb = obj.optJSONObject("content_block") ?: continue
                        if (cb.optString("type") == "tool_use") {
                            val acc = toolAccumulators.getOrPut(idx) { ToolCallAccumulator() }
                            acc.id = cb.optString("id", "tool_${UUID.randomUUID().toString().take(8)}")
                            val fnName = cb.optString("name", "")
                            if (fnName.isNotBlank()) acc.name.append(fnName)
                            emitProgress("Preparing ${fnName.ifBlank { "tool" }}...", force = true)
                        }
                    }
                    "content_block_delta" -> {
                        val idx = obj.optInt("index", 0)
                        val delta = obj.optJSONObject("delta") ?: continue
                        when (delta.optString("type")) {
                            "text_delta" -> {
                                val piece = delta.optString("text", "")
                                if (piece.isNotEmpty()) {
                                    textBuilder.append(piece)
                                    onTokenDelta(piece)
                                    emitProgress("Writing response (${formatBytesCompact(textBuilder.length)})...")
                                }
                            }
                            "thinking_delta" -> {
                                val piece = delta.optString("thinking", "")
                                if (piece.isNotEmpty()) {
                                    thinkingChars += piece.length
                                    emitProgress("Thinking (${formatBytesCompact(thinkingChars)})...")
                                }
                            }
                            "input_json_delta" -> {
                                val partial = delta.optString("partial_json", "")
                                if (partial.isNotEmpty()) {
                                    val acc = toolAccumulators.getOrPut(idx) { ToolCallAccumulator() }
                                    acc.arguments.append(partial)
                                    val fn = acc.name.toString().ifBlank { "tool" }
                                    val hint = extractPartialPathHint(acc.arguments.toString())
                                    val sz = formatBytesCompact(acc.arguments.length)
                                    val msg = if (hint != null) "Editing $hint ($sz)..." else "Preparing $fn ($sz)..."
                                    emitProgress(msg)
                                }
                            }
                        }
                    }
                    "message_delta" -> {
                        val sr = obj.optJSONObject("delta")?.optString("stop_reason", "")
                        if (!sr.isNullOrBlank() && sr != "null") finishReason = sr
                        obj.optJSONObject("usage")?.let { u ->
                            val outTok = u.optInt("output_tokens", 0)
                            if (outTok > 0) outputTokens = outTok
                            val cacheRead = u.optInt("cache_read_input_tokens", 0)
                            val cacheCreate = u.optInt("cache_creation_input_tokens", 0)
                            val inTok = u.optInt("input_tokens", 0)
                            if (cacheRead > 0) cachedTokens = cacheRead
                            if (inTok + cacheRead + cacheCreate > 0) {
                                inputTokens = inTok + cacheRead + cacheCreate
                            }
                        }
                    }
                }
            }

            val parsedCalls = toolAccumulators.values.mapNotNull { acc ->
                val fnName = acc.name.toString().trim()
                if (fnName.isEmpty()) null else LlmToolCall(
                    id = acc.id.ifBlank { "tool_${UUID.randomUUID().toString().take(8)}" },
                    name = fnName,
                    argumentsJson = acc.arguments.toString().ifBlank { "{}" }
                )
            }
            return LlmResponse(
                text = textBuilder.toString().trim(),
                toolCalls = parsedCalls,
                providerId = provider.id,
                providerName = provider.name,
                modelId = provider.modelId,
                totalTokens = inputTokens + outputTokens,
                finishReason = finishReason,
                promptTokens = inputTokens,
                outputTokens = outputTokens,
                cachedTokens = cachedTokens
            )
        }

        suspend fun executeAnthropic(
            includeThinking: Boolean,
            useStreaming: Boolean,
            usePromptCache: Boolean,
            includeImages: Boolean
        ): LlmResponse {
            val payload = buildAnthropicPayload(includeThinking, useStreaming, usePromptCache, includeImages)
            val reqBuilder = Request.Builder()
                .url(url)
                .post(payload.toString().toRequestBody(jsonMediaType))
                .header("Content-Type", "application/json")
                .header("Accept", if (useStreaming) "text/event-stream, application/json" else "application/json")
                .header("x-api-key", apiKey)
                .header("anthropic-version", "2023-06-01")
            applyCustomHeaders(reqBuilder, provider)
            onProgress("Waiting for ${provider.modelId}...")
            return executeHttpStreamAware(provider, reqBuilder.build(), knownSecrets) { response, isCancelled ->
                val contentType = response.header("Content-Type").orEmpty().lowercase()
                if (useStreaming && (contentType.contains("text/event-stream") || contentType.contains("event-stream"))) {
                    val reader = response.body?.charStream()?.buffered()
                        ?: throw ProviderCallException.ServerFailure("${provider.name} returned empty stream.")
                    reader.use { br ->
                        parseAnthropicSseLines(
                            lines = generateSequence {
                                if (isCancelled()) throw CancellationException("Request cancelled")
                                br.readLine()
                            },
                            isCancelled = isCancelled
                        )
                    }
                } else {
                    val bodyText = response.body?.string().orEmpty()
                    val trimmed = bodyText.trimStart()
                    if (trimmed.startsWith("event:") || trimmed.startsWith("data:") || trimmed.contains("\ndata:")) {
                        parseAnthropicSseLines(bodyText.lineSequence(), isCancelled)
                    } else {
                        parseAnthropicJsonBody(bodyText)
                    }
                }
            }
        }

        var includeThinking = true
        var useStreaming = true
        var usePromptCache = promptCachingEnabled
        var includeImages = hasAnyImages
        var attempts = 0
        while (true) {
            try {
                return executeAnthropic(includeThinking, useStreaming, usePromptCache, includeImages)
            } catch (badReq: ProviderCallException.BadRequest) {
                attempts++
                if (attempts >= 4) throw badReq
                val lower = badReq.message.orEmpty().lowercase()
                when {
                    usePromptCache && (lower.contains("cache_control") || lower.contains("ephemeral")) -> {
                        usePromptCache = false
                    }
                    includeThinking && (lower.contains("thinking") || lower.contains("budget_tokens")) -> {
                        includeThinking = false
                    }
                    includeImages && (lower.contains("image") || lower.contains("media_type")) -> {
                        includeImages = false
                    }
                    useStreaming && lower.contains("stream") -> {
                        useStreaming = false
                    }
                    else -> throw badReq
                }
            }
        }
    }

    private suspend fun callGemini(
        provider: ProviderConfigEntity,
        apiKey: String,
        messages: List<LlmMessage>,
        tools: List<LlmToolDefinition>,
        reasoningEffort: ReasoningEffort,
        knownSecrets: List<String>,
        onProgress: (String) -> Unit,
        onTokenDelta: (String) -> Unit
    ): LlmResponse {
        val cleanModelId = provider.modelId.trim().removePrefix("models/")
        val rawEndpoint = provider.endpointPath.ifBlank { ProviderType.GEMINI.defaultEndpoint }
        val nonStreamEndpoint = rawEndpoint.replace("{model}", cleanModelId)
        val streamEndpoint = if (nonStreamEndpoint.contains(":generateContent")) {
            nonStreamEndpoint.replace(":generateContent", ":streamGenerateContent")
        } else {
            "/v1beta/models/$cleanModelId:streamGenerateContent"
        }
        val nonStreamUrl = "${joinUrl(provider.baseUrl, nonStreamEndpoint)}?key=$apiKey"
        val streamUrl = "${joinUrl(provider.baseUrl, streamEndpoint)}?alt=sse&key=$apiKey"
        val systemText = messages.filter { it.role == "system" }.joinToString("\n\n") { it.content }

        fun buildGeminiPayload(
            includeThinking: Boolean,
            forcePlaceholderOnAllFunctionCalls: Boolean
        ): JSONObject = JSONObject().apply {
            if (systemText.isNotBlank()) {
                put(
                    "systemInstruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemText)))
                )
            }
            put(
                "contents",
                buildGeminiContents(
                    messages = messages,
                    forcePlaceholderOnAllFunctionCalls = forcePlaceholderOnAllFunctionCalls
                )
            )
            if (provider.supportsTools && tools.isNotEmpty()) {
                val decls = JSONArray()
                tools.forEach { tool ->
                    val cleanParams = sanitizeSchemaForGemini(tool.parametersSchema)
                    val decl = JSONObject()
                        .put("name", tool.name)
                        .put("description", tool.description.take(1024))
                    val props = cleanParams.optJSONObject("properties")
                    if (props != null && props.length() > 0) {
                        decl.put("parameters", cleanParams)
                    } else {
                        decl.put("parameters", JSONObject().put("type", "object").put("properties", JSONObject()))
                    }
                    decls.put(decl)
                }
                put("tools", JSONArray().put(JSONObject().put("functionDeclarations", decls)))
            }
            if (includeThinking && provider.supportsReasoning && reasoningEffort != ReasoningEffort.AUTO) {
                val budget = when (reasoningEffort) {
                    ReasoningEffort.LOW -> 1024
                    ReasoningEffort.MEDIUM -> 4096
                    ReasoningEffort.HIGH -> 8192
                    ReasoningEffort.AUTO -> 0
                }
                put("generationConfig", JSONObject().put("thinkingConfig", JSONObject().put("thinkingBudget", budget)))
            }
        }

        fun extractGeminiPartsFromChunk(
            chunk: JSONObject,
            texts: StringBuilder,
            toolCalls: MutableList<LlmToolCall>,
            onThoughtChars: (Int) -> Unit,
            onTextPiece: (String) -> Unit,
            onToolSeen: (String) -> Unit,
            onTokens: (total: Int, prompt: Int, output: Int, cached: Int) -> Unit,
            onFinish: (String) -> Unit,
            carryThoughtSig: () -> String?,
            setCarryThoughtSig: (String?) -> Unit
        ) {
            chunk.optJSONObject("usageMetadata")?.let { um ->
                val prompt = um.optInt("promptTokenCount", 0)
                val output = um.optInt("candidatesTokenCount", 0)
                val cached = um.optInt("cachedContentTokenCount", 0)
                val total = um.optInt("totalTokenCount", 0).let { if (it > 0) it else prompt + output }
                if (total > 0 || prompt > 0 || output > 0 || cached > 0) {
                    onTokens(total, prompt, output, cached)
                }
            }
            val candidate = chunk.optJSONArray("candidates")?.optJSONObject(0) ?: return
            val fr = candidate.optString("finishReason", "")
            if (fr.isNotBlank() && fr != "null") onFinish(fr)
            val parts = candidate.optJSONObject("content")?.optJSONArray("parts") ?: return
            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue
                val partSig = part.optString("thoughtSignature", "").ifBlank {
                    part.optString("thought_signature", "")
                }.takeIf { it.isNotBlank() }
                if (partSig != null) {
                    setCarryThoughtSig(partSig)
                }
                val isThought = part.optBoolean("thought", false)
                if (part.has("text")) {
                    val piece = part.optString("text", "")
                    if (piece.isNotEmpty()) {
                        if (isThought) {
                            onThoughtChars(piece.length)
                        } else {
                            texts.append(piece)
                            onTextPiece(piece)
                        }
                    }
                }
                val fc = part.optJSONObject("functionCall")
                if (fc != null) {
                    val fnName = fc.optString("name", "").trim()
                    if (fnName.isNotEmpty()) {
                        val effectiveSig = partSig ?: carryThoughtSig()
                        toolCalls.add(
                            LlmToolCall(
                                id = "gem_${UUID.randomUUID().toString().take(8)}",
                                name = fnName,
                                argumentsJson = fc.optJSONObject("args")?.toString() ?: "{}",
                                thoughtSignature = effectiveSig
                            )
                        )
                        onToolSeen(fnName)
                    }
                }
            }
        }

        suspend fun runGeminiRequest(
            includeThinking: Boolean,
            useStreaming: Boolean,
            forcePlaceholderOnAllFunctionCalls: Boolean
        ): LlmResponse {
            val payload = buildGeminiPayload(includeThinking, forcePlaceholderOnAllFunctionCalls)
            val targetUrl = if (useStreaming) streamUrl else nonStreamUrl
            val reqBuilder = Request.Builder()
                .url(targetUrl)
                .post(payload.toString().toRequestBody(jsonMediaType))
                .header("Content-Type", "application/json")
                .header("Accept", if (useStreaming) "text/event-stream, application/json" else "application/json")
            applyCustomHeaders(reqBuilder, provider)
            onProgress("Waiting for $cleanModelId...")

            return executeHttpStreamAware(provider, reqBuilder.build(), knownSecrets) { response, isCancelled ->
                val contentType = response.header("Content-Type").orEmpty().lowercase()
                val textBuilder = StringBuilder()
                val toolCalls = mutableListOf<LlmToolCall>()
                var totalTokens = 0
                var promptTokens = 0
                var outputTokens = 0
                var cachedTokens = 0
                var finishReason: String? = null
                var thoughtChars = 0
                var lastThoughtSig: String? = null
                var lastEmitAt = 0L

                fun recordGeminiUsage(total: Int, prompt: Int, output: Int, cached: Int) {
                    if (total > 0) totalTokens = total
                    if (prompt > 0) promptTokens = prompt
                    if (output > 0) outputTokens = output
                    if (cached > 0) cachedTokens = cached
                }

                fun emitProgress(status: String, force: Boolean = false) {
                    val now = System.currentTimeMillis()
                    if (!force && now - lastEmitAt < 280L) return
                    lastEmitAt = now
                    onProgress(status)
                }

                if (useStreaming && (contentType.contains("text/event-stream") || contentType.contains("event-stream"))) {
                    val reader = response.body?.charStream()?.buffered()
                        ?: throw ProviderCallException.ServerFailure("Gemini returned empty stream.")
                    reader.use { br ->
                        var line = br.readLine()
                        while (line != null) {
                            if (isCancelled()) throw CancellationException("Request cancelled")
                            val trimmed = line.trim()
                            if (trimmed.startsWith("data:")) {
                                val data = trimmed.removePrefix("data:").trim()
                                if (data.startsWith("{")) {
                                    val chunk = runCatching { JSONObject(data) }.getOrNull()
                                    if (chunk != null) {
                                        if (chunk.has("error") && !chunk.isNull("error")) {
                                            val errMsg = extractReadableError(chunk.toString())
                                            throw ProviderCallException.ServerFailure("${provider.name}: $errMsg")
                                        }
                                        extractGeminiPartsFromChunk(
                                            chunk = chunk,
                                            texts = textBuilder,
                                            toolCalls = toolCalls,
                                            onThoughtChars = { n ->
                                                thoughtChars += n
                                                emitProgress("Thinking (${formatBytesCompact(thoughtChars)})...")
                                            },
                                            onTextPiece = { piece ->
                                                onTokenDelta(piece)
                                                emitProgress("Writing response (${formatBytesCompact(textBuilder.length)})...")
                                            },
                                            onToolSeen = { fn ->
                                                emitProgress("Preparing $fn...", force = true)
                                            },
                                            onTokens = ::recordGeminiUsage,
                                            onFinish = { finishReason = it },
                                            carryThoughtSig = { lastThoughtSig },
                                            setCarryThoughtSig = { lastThoughtSig = it }
                                        )
                                    }
                                }
                            }
                            line = br.readLine()
                        }
                    }
                } else {
                    val bodyText = response.body?.string().orEmpty()
                    val trimmed = bodyText.trimStart()
                    if (trimmed.startsWith("data:") || trimmed.contains("\ndata:")) {
                        trimmed.lineSequence().forEach { l ->
                            val t = l.trim()
                            if (t.startsWith("data:")) {
                                val data = t.removePrefix("data:").trim()
                                if (data.startsWith("{")) {
                                    runCatching { JSONObject(data) }.getOrNull()?.let { chunk ->
                                        extractGeminiPartsFromChunk(
                                            chunk = chunk,
                                            texts = textBuilder,
                                            toolCalls = toolCalls,
                                            onThoughtChars = { thoughtChars += it },
                                            onTextPiece = { onTokenDelta(it) },
                                            onToolSeen = {},
                                            onTokens = ::recordGeminiUsage,
                                            onFinish = { finishReason = it },
                                            carryThoughtSig = { lastThoughtSig },
                                            setCarryThoughtSig = { lastThoughtSig = it }
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        val root = JSONObject(bodyText)
                        val hasCandidates = (root.optJSONArray("candidates")?.length() ?: 0) > 0
                        if (!hasCandidates) {
                            throw ProviderCallException.ServerFailure("Gemini returned no candidates.")
                        }
                        extractGeminiPartsFromChunk(
                            chunk = root,
                            texts = textBuilder,
                            toolCalls = toolCalls,
                            onThoughtChars = { thoughtChars += it },
                            onTextPiece = {},
                            onToolSeen = {},
                            onTokens = ::recordGeminiUsage,
                            onFinish = { finishReason = it },
                            carryThoughtSig = { lastThoughtSig },
                            setCarryThoughtSig = { lastThoughtSig = it }
                        )
                    }
                }

                LlmResponse(
                    text = textBuilder.toString().trim(),
                    toolCalls = toolCalls,
                    providerId = provider.id,
                    providerName = provider.name,
                    modelId = provider.modelId,
                    totalTokens = if (totalTokens > 0) totalTokens else promptTokens + outputTokens,
                    finishReason = finishReason,
                    promptTokens = promptTokens,
                    outputTokens = outputTokens,
                    cachedTokens = cachedTokens
                )
            }
        }

        var includeThinking = true
        var useStreaming = true
        var forceAllPlaceholders = false
        var retriedThoughtSignature = false

        while (true) {
            try {
                return runGeminiRequest(
                    includeThinking = includeThinking,
                    useStreaming = useStreaming,
                    forcePlaceholderOnAllFunctionCalls = forceAllPlaceholders
                )
            } catch (badReq: ProviderCallException.BadRequest) {
                val lower = badReq.message.orEmpty().lowercase()
                val isThoughtSigError = lower.contains("thought_signature") || lower.contains("thoughtsignature")
                when {
                    isThoughtSigError && !retriedThoughtSignature -> {
                        retriedThoughtSignature = true
                        forceAllPlaceholders = true
                        onProgress(GEMINI_THOUGHT_SIGNATURE_FRIENDLY_ERROR)
                    }
                    isThoughtSigError -> {
                        throw ProviderCallException.BadRequest(GEMINI_THOUGHT_SIGNATURE_FRIENDLY_ERROR)
                    }
                    includeThinking && (lower.contains("thinking") || lower.contains("thinkingconfig") || lower.contains("thinkingbudget")) -> {
                        includeThinking = false
                    }
                    useStreaming && (lower.contains("stream") || lower.contains("alt=sse")) -> {
                        useStreaming = false
                    }
                    else -> throw badReq
                }
            }
        }
    }

    internal fun buildGeminiContents(
        messages: List<LlmMessage>,
        forcePlaceholderOnAllFunctionCalls: Boolean = false
    ): JSONArray {
        val contents = JSONArray()

        fun lastModelTurnHasFunctionCall(): Boolean {
            val lastIdx = contents.length() - 1
            if (lastIdx < 0) return false
            val prev = contents.optJSONObject(lastIdx) ?: return false
            if (prev.optString("role") != "model") return false
            val prevParts = prev.optJSONArray("parts") ?: return false
            for (i in 0 until prevParts.length()) {
                val p = prevParts.optJSONObject(i) ?: continue
                if (p.has("functionCall")) return true
            }
            return false
        }

        // Build Gemini contents while merging consecutive entries of the same role (e.g. multiple tool responses or user retries)
        fun appendGeminiContent(role: String, newParts: List<JSONObject>) {
            if (newParts.isEmpty()) return
            val lastIdx = contents.length() - 1
            if (lastIdx >= 0) {
                val prev = contents.optJSONObject(lastIdx)
                if (prev != null && prev.optString("role") == role) {
                    val prevParts = prev.optJSONArray("parts") ?: JSONArray().also { prev.put("parts", it) }
                    newParts.forEach { prevParts.put(it) }
                    return
                }
            }
            val arr = JSONArray()
            newParts.forEach { arr.put(it) }
            contents.put(JSONObject().put("role", role).put("parts", arr))
        }

        messages.filter { it.role != "system" }.forEach { msg ->
            when (msg.role) {
                "tool" -> {
                    val part = JSONObject().put(
                        "functionResponse",
                        JSONObject()
                            .put("name", msg.toolName ?: "tool")
                            .put("response", JSONObject().put("result", msg.content))
                    )
                    appendGeminiContent("user", listOf(part))
                }
                "assistant" -> {
                    val partsList = mutableListOf<JSONObject>()
                    if (msg.content.isNotBlank()) partsList.add(JSONObject().put("text", msg.content))
                    var turnHasFunctionCall = lastModelTurnHasFunctionCall()
                    msg.toolCalls.forEach { tc ->
                        val args = runCatching { JSONObject(tc.argumentsJson) }.getOrDefault(JSONObject())
                        val fcPart = JSONObject().put(
                            "functionCall",
                            JSONObject().put("name", tc.name).put("args", args)
                        )
                        // Preserve real Gemini thoughtSignature when present.
                        // When absent (e.g. failover from another provider or reloaded history),
                        // attach the documented bypass placeholder on the FIRST functionCall part
                        // of each model turn (or on every functionCall part during safety-net retry).
                        val realSig = tc.thoughtSignature?.takeIf { it.isNotBlank() }
                        val effectiveSig = when {
                            realSig != null -> realSig
                            forcePlaceholderOnAllFunctionCalls -> GEMINI_THOUGHT_SIGNATURE_PLACEHOLDER
                            !turnHasFunctionCall -> GEMINI_THOUGHT_SIGNATURE_PLACEHOLDER
                            else -> null
                        }
                        if (effectiveSig != null) {
                            fcPart.put("thoughtSignature", effectiveSig)
                        }
                        turnHasFunctionCall = true
                        partsList.add(fcPart)
                    }
                    appendGeminiContent("model", partsList)
                }
                else -> {
                    val userParts = mutableListOf<JSONObject>()
                    msg.images.forEach { img ->
                        userParts.add(
                            JSONObject().put(
                                "inlineData",
                                JSONObject()
                                    .put("mimeType", img.mimeType)
                                    .put("data", img.base64Data)
                            )
                        )
                    }
                    val textVal = msg.content.ifBlank {
                        if (msg.images.isNotEmpty()) "Analyze the attached image(s)." else ""
                    }
                    if (textVal.isNotBlank()) {
                        userParts.add(JSONObject().put("text", textVal))
                    }
                    appendGeminiContent("user", userParts)
                }
            }
        }
        return contents
    }

    /**
     * Discovers available models live from OpenAI-compatible `/v1/models` (or `/models`),
     * Ollama `/api/tags`, Anthropic `/v1/models`, or Gemini `/v1beta/models`.
     */
    suspend fun discoverModels(
        provider: ProviderConfigEntity,
        apiKeyOverride: String? = null
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val apiKey = apiKeyOverride?.trim()?.takeIf { it.isNotBlank() }
                ?: keyPoolManager.getKeysForExecution(provider).firstOrNull()?.key
                ?: if (provider.keyAlias.isNotBlank()) vault.getSecret(provider.keyAlias).orEmpty() else ""
            if (apiKey.isBlank() && provider.authType != "NONE" && keyPoolManager.hasDecryptionError(provider)) {
                throw ProviderCallException.InvalidCredentials(
                    "Your saved API key for ${provider.name} could not be decrypted because Android Keystore was reset. Please re-enter your API key in Settings -> AI Provider."
                )
            }
            val type = ProviderType.fromId(provider.providerType)
            val modelsBase = stripKnownEndpointForModels(provider.baseUrl)
            val candidateUrls = when (type) {
                ProviderType.OLLAMA -> listOf(
                    joinUrl(modelsBase, "/api/tags"),
                    joinUrl(modelsBase, "/v1/models")
                )
                ProviderType.GEMINI -> listOf(
                    "${joinUrl(modelsBase, "/v1beta/models")}?key=$apiKey&pageSize=100"
                )
                ProviderType.ANTHROPIC -> listOf(
                    joinUrl(modelsBase, "/v1/models")
                )
                else -> listOf(
                    joinUrl(modelsBase, "/v1/models"),
                    joinUrl(modelsBase, "/models")
                ).distinct()
            }

            var lastError: Exception? = null
            for (url in candidateUrls) {
                try {
                    val req = Request.Builder().url(url).get()
                    if (type == ProviderType.ANTHROPIC) {
                        if (apiKey.isNotBlank()) req.header("x-api-key", apiKey)
                        req.header("anthropic-version", "2023-06-01")
                    } else if (type != ProviderType.GEMINI) {
                        applyAuthHeaders(req, provider, apiKey)
                    }
                    applyCustomHeaders(req, provider)

                    val responseBody = executeHttp(provider, req.build(), listOfNotNull(apiKey.takeIf { it.isNotBlank() }))
                    val discovered = parseModelsFromBody(responseBody)
                    if (discovered.isNotEmpty() || url == candidateUrls.last()) {
                        return@runCatching discovered
                    }
                } catch (e: Exception) {
                    lastError = e
                    if (e is ProviderCallException.InvalidCredentials) throw e
                }
            }
            throw (lastError ?: IllegalStateException("No models returned from endpoint."))
        }
    }

    /**
     * Tests connectivity to the configured provider with a minimal request.
     * For OpenAI-compatible chat endpoints, if the first request returns HTTP 404, retries once
     * with the alternative common path (/chat/completions vs /v1/chat/completions) and reports the
     * working path so the caller can persist it automatically.
     */
    suspend fun testConnection(
        provider: ProviderConfigEntity,
        apiKeyOverride: String? = null
    ): Result<ConnectionTestResult> = withContext(Dispatchers.IO) {
        runCatching {
            val apiKey = apiKeyOverride?.trim()?.takeIf { it.isNotBlank() }
                ?: keyPoolManager.getKeysForExecution(provider).firstOrNull()?.key
                ?: if (provider.keyAlias.isNotBlank()) vault.getSecret(provider.keyAlias).orEmpty() else ""
            if (apiKey.isBlank() && provider.authType != "NONE") {
                if (keyPoolManager.hasDecryptionError(provider)) {
                    throw ProviderCallException.InvalidCredentials(
                        "Saved API key for ${provider.name} could not be decrypted. Please re-enter your API key."
                    )
                }
                throw ProviderCallException.InvalidCredentials("Enter an API key for ${provider.name} first.")
            }

            val type = ProviderType.fromId(provider.providerType)
            val effectiveModel = provider.modelId.trim().ifBlank { type.defaultModel }
            val knownSecrets = listOfNotNull(apiKey.takeIf { it.isNotBlank() })
            val primaryEndpoint = provider.endpointPath.trim().ifBlank { type.defaultEndpoint }

            fun executeRawProbe(url: String, bodyJson: String): Pair<Int, String> {
                val reqBuilder = Request.Builder()
                    .url(url)
                    .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                when (type) {
                    ProviderType.ANTHROPIC -> {
                        if (apiKey.isNotBlank()) reqBuilder.header("x-api-key", apiKey)
                        reqBuilder.header("anthropic-version", "2023-06-01")
                    }
                    ProviderType.GEMINI -> Unit
                    else -> applyAuthHeaders(reqBuilder, provider, apiKey)
                }
                applyCustomHeaders(reqBuilder, provider)
                val client = buildHttpClient(provider.timeoutSeconds.coerceIn(15, 45))
                return client.newCall(reqBuilder.build()).execute().use { resp ->
                    resp.code to resp.body?.string().orEmpty()
                }
            }

            when (type) {
                ProviderType.GEMINI -> {
                    val cleanModel = effectiveModel.removePrefix("models/")
                    val ep = primaryEndpoint.replace("{model}", cleanModel)
                    val url = "${joinUrl(provider.baseUrl, ep)}?key=$apiKey"
                    val payload = JSONObject()
                        .put(
                            "contents",
                            JSONArray().put(
                                JSONObject().put("role", "user").put(
                                    "parts",
                                    JSONArray().put(JSONObject().put("text", "Hi"))
                                )
                            )
                        )
                        .put("generationConfig", JSONObject().put("maxOutputTokens", 1))
                        .toString()
                    val (code, body) = executeRawProbe(url, payload)
                    if (code in 200..299) {
                        return@runCatching ConnectionTestResult(
                            message = "Connected to ${provider.name} ($cleanModel).",
                            resolvedUrl = joinUrl(provider.baseUrl, ep)
                        )
                    }
                    throw mapProbeHttpFailure(provider, code, body, knownSecrets)
                }

                ProviderType.ANTHROPIC -> {
                    val url = joinUrl(provider.baseUrl, primaryEndpoint)
                    val payload = JSONObject()
                        .put("model", effectiveModel)
                        .put("max_tokens", 1)
                        .put(
                            "messages",
                            JSONArray().put(JSONObject().put("role", "user").put("content", "Hi"))
                        )
                        .toString()
                    val (code, body) = executeRawProbe(url, payload)
                    if (code in 200..299) {
                        return@runCatching ConnectionTestResult(
                            message = "Connected to ${provider.name} ($effectiveModel).",
                            resolvedUrl = url
                        )
                    }
                    throw mapProbeHttpFailure(provider, code, body, knownSecrets)
                }

                else -> {
                    val payload = JSONObject()
                        .put("model", effectiveModel)
                        .put("max_tokens", 1)
                        .put("stream", false)
                        .put(
                            "messages",
                            JSONArray().put(JSONObject().put("role", "user").put("content", "Hi"))
                        )
                        .toString()
                    val primaryUrl = joinUrl(provider.baseUrl, primaryEndpoint)
                    val (firstCode, firstBody) = executeRawProbe(primaryUrl, payload)
                    if (firstCode in 200..299) {
                        return@runCatching ConnectionTestResult(
                            message = "Connected to ${provider.name} ($effectiveModel).",
                            resolvedUrl = primaryUrl
                        )
                    }

                    // On HTTP 404, retry once with the alternative common path (/chat/completions vs /v1/chat/completions)
                    if (firstCode == 404) {
                        val alt = computeAlternateChatEndpoint(provider.baseUrl, primaryEndpoint, primaryUrl)
                        if (alt != null && !alt.resolvedUrl.equals(primaryUrl, ignoreCase = true)) {
                            val (retryCode, retryBody) = executeRawProbe(alt.resolvedUrl, payload)
                            if (retryCode in 200..299) {
                                return@runCatching ConnectionTestResult(
                                    message = "Connected to ${provider.name} (saved path ${alt.endpointPath}).",
                                    resolvedUrl = alt.resolvedUrl,
                                    workingEndpointPath = alt.endpointPath,
                                    workingBaseUrl = alt.updatedBaseUrl,
                                    retriedWithAlternatePath = true
                                )
                            }
                            throw mapProbeHttpFailure(provider, retryCode, retryBody, knownSecrets)
                        }
                    }

                    throw mapProbeHttpFailure(provider, firstCode, firstBody, knownSecrets)
                }
            }
        }
    }

    private fun mapProbeHttpFailure(
        provider: ProviderConfigEntity,
        code: Int,
        rawBody: String,
        knownSecrets: List<String>
    ): ProviderCallException {
        val safeBody = SecretRedactor.redact(extractReadableError(rawBody).take(300), knownSecrets)
        return when {
            code == 401 || code == 403 -> ProviderCallException.InvalidCredentials(
                "${provider.name} authentication failed (HTTP $code). Verify your API key."
            )
            code == 413 || (code == 400 && isPayloadOrContextTooLargeMessage(rawBody)) ->
                ProviderCallException.PayloadTooLarge(
                    message = "${provider.name} request too large (HTTP $code): $safeBody",
                    reportedLimitTokens = parseReportedTokenLimit(rawBody)
                )
            code == 429 || code == 402 -> ProviderCallException.RateLimited(
                message = "${provider.name} limit reached (HTTP $code): $safeBody",
                retryAfterSeconds = parseRetryAfterSeconds(rawBody, null),
                reportedLimitTokens = parseReportedTokenLimit(rawBody)
            )
            code in 500..599 -> ProviderCallException.ServerFailure(
                "${provider.name} server error (HTTP $code): $safeBody"
            )
            else -> ProviderCallException.BadRequest(
                "${provider.name} request failed (HTTP $code): $safeBody"
            )
        }
    }

    private fun parseModelsFromBody(responseBody: String): List<String> {
        val discovered = mutableListOf<String>()
        val trimmed = responseBody.trim()
        if (trimmed.startsWith("[")) {
            val arr = JSONArray(trimmed)
            for (i in 0 until arr.length()) {
                val item = arr.opt(i)
                when (item) {
                    is JSONObject -> {
                        val id = item.optString("id").ifBlank { item.optString("name").removePrefix("models/") }
                        if (id.isNotBlank()) discovered.add(id)
                    }
                    is String -> if (item.isNotBlank()) discovered.add(item)
                }
            }
            return discovered.distinct().sorted()
        }

        val root = JSONObject(trimmed)
        when {
            root.has("data") -> {
                val arr = root.optJSONArray("data") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id").ifBlank { obj.optString("name").removePrefix("models/") }
                    if (id.isNotBlank()) discovered.add(id)
                }
            }
            root.has("models") -> {
                val arr = root.optJSONArray("models") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val methods = obj.optJSONArray("supportedGenerationMethods")
                    if (methods != null && methods.length() > 0) {
                        var supportsChat = false
                        for (m in 0 until methods.length()) {
                            if (methods.optString(m) == "generateContent") {
                                supportsChat = true
                                break
                            }
                        }
                        if (!supportsChat) continue
                    }
                    val name = obj.optString("name").removePrefix("models/").ifBlank { obj.optString("id") }
                    if (name.isNotBlank()) discovered.add(name)
                }
            }
        }
        return discovered.distinct().sorted()
    }

    private suspend fun executeHttp(
        provider: ProviderConfigEntity,
        request: Request,
        knownSecrets: List<String>
    ): String = executeHttpStreamAware(provider, request, knownSecrets) { response, _ ->
        response.body?.string().orEmpty()
    }

    private suspend fun <T> executeHttpStreamAware(
        provider: ProviderConfigEntity,
        request: Request,
        knownSecrets: List<String>,
        handleSuccess: (Response, () -> Boolean) -> T
    ): T {
        val coroutineJob = currentCoroutineContext()[Job]
        if (coroutineJob != null && !coroutineJob.isActive) {
            throw CancellationException("Request cancelled")
        }
        val client = buildHttpClient(provider.timeoutSeconds)
        val call = client.newCall(request)
        val isCancelled: () -> Boolean = {
            call.isCanceled() || (coroutineJob != null && !coroutineJob.isActive)
        }
        val cancelHandle = coroutineJob?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        try {
            if (isCancelled()) {
                call.cancel()
                throw CancellationException("Request cancelled")
            }
            call.execute().use { response ->
                if (isCancelled()) throw CancellationException("Request cancelled")
                if (response.isSuccessful) {
                    return handleSuccess(response, isCancelled)
                }
                val rawBody = response.body?.string().orEmpty()
                val readableBody = extractReadableError(rawBody)
                val safeBody = SecretRedactor.redact(readableBody.take(400), knownSecrets)
                val retryAfterHeader = response.header("Retry-After")
                when {
                    response.code == 413 || (response.code == 400 && isPayloadOrContextTooLargeMessage(readableBody)) ->
                        throw ProviderCallException.PayloadTooLarge(
                            message = "${provider.name} request too large (HTTP ${response.code}): $safeBody",
                            reportedLimitTokens = parseReportedTokenLimit(readableBody)
                        )
                    response.code == 429 || response.code == 402 -> throw ProviderCallException.RateLimited(
                        message = "${provider.name} limit/quota reached (HTTP ${response.code}): $safeBody",
                        retryAfterSeconds = parseRetryAfterSeconds(readableBody, retryAfterHeader),
                        reportedLimitTokens = parseReportedTokenLimit(readableBody)
                    )
                    (response.code == 403 || response.code == 400) && isQuotaOrBillingMessage(safeBody) ->
                        throw ProviderCallException.RateLimited(
                            message = "${provider.name} quota/billing limit reached (HTTP ${response.code}): $safeBody",
                            retryAfterSeconds = parseRetryAfterSeconds(readableBody, retryAfterHeader),
                            reportedLimitTokens = parseReportedTokenLimit(readableBody)
                        )
                    response.code == 401 || response.code == 403 -> throw ProviderCallException.InvalidCredentials(
                        "${provider.name} authentication failed (HTTP ${response.code}). Verify your API key."
                    )
                    response.code == 404 && isModelUnavailableMessage(safeBody) ->
                        throw ProviderCallException.CapabilityMismatch(
                            "${provider.name} model unavailable (HTTP 404): $safeBody"
                        )
                    response.code in 500..599 -> throw ProviderCallException.ServerFailure(
                        "${provider.name} upstream error (HTTP ${response.code}): $safeBody"
                    )
                    else -> throw ProviderCallException.BadRequest(
                        "${provider.name} request rejected (HTTP ${response.code}): $safeBody"
                    )
                }
            }
        } catch (e: CancellationException) {
            call.cancel()
            throw e
        } catch (e: ProviderCallException) {
            if (isCancelled()) throw CancellationException("Request cancelled")
            throw e
        } catch (e: SocketTimeoutException) {
            if (isCancelled()) throw CancellationException("Request cancelled")
            throw ProviderCallException.NetworkFailure("${provider.name} timed out waiting for model response.")
        } catch (e: IOException) {
            if (isCancelled()) throw CancellationException("Request cancelled")
            throw ProviderCallException.NetworkFailure(
                SecretRedactor.redact("${provider.name} connection failed: ${e.message}", knownSecrets)
            )
        } finally {
            cancelHandle?.dispose()
        }
    }

    private fun applyAuthHeaders(builder: Request.Builder, provider: ProviderConfigEntity, apiKey: String) {
        if (apiKey.isBlank()) return
        when (provider.authType) {
            "BEARER" -> builder.header("Authorization", "Bearer $apiKey")
            "X_API_KEY" -> builder.header("x-api-key", apiKey)
        }
    }

    private fun applyCustomHeaders(builder: Request.Builder, provider: ProviderConfigEntity) {
        val rawJson = vault.getSecret(KeystoreVault.providerHeadersAlias(provider.id))
            ?.takeIf { it.isNotBlank() }
            ?: provider.customHeadersJson
        val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = obj.optString(k, "")
            if (k.isNotBlank() && v.isNotBlank()) builder.header(k, v)
        }
    }

    private fun joinUrl(base: String, endpoint: String): String =
        joinEndpointUrl(base, endpoint)

    private fun mergeConsecutiveUserMessages(messages: List<LlmMessage>): List<LlmMessage> {
        val result = mutableListOf<LlmMessage>()
        messages.forEach { msg ->
            val prev = result.lastOrNull()
            if (prev != null && prev.role == "user" && msg.role == "user" && prev.toolCalls.isEmpty() && msg.toolCalls.isEmpty()) {
                result[result.lastIndex] = prev.copy(
                    content = "${prev.content}\n\n${msg.content}".trim(),
                    images = prev.images + msg.images
                )
            } else {
                result.add(msg)
            }
        }
        return result
    }

    private fun extractReadableError(rawBody: String): String {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return "Empty error response"
        if (trimmed.startsWith("{")) {
            val parsed = runCatching { JSONObject(trimmed) }.getOrNull()
            if (parsed != null) {
                val errObj = parsed.optJSONObject("error")
                val msg = errObj?.optString("message")?.takeIf { it.isNotBlank() }
                    ?: parsed.optString("message").takeIf { it.isNotBlank() }
                    ?: parsed.optString("detail").takeIf { it.isNotBlank() }
                    ?: parsed.optString("error").takeIf { it.isNotBlank() && !it.startsWith("{") }
                if (!msg.isNullOrBlank()) return msg
            }
        }
        return trimmed
    }

    private fun isQuotaOrBillingMessage(message: String): Boolean {
        val lower = message.lowercase()
        return lower.contains("quota") ||
            lower.contains("rate limit") ||
            lower.contains("rate_limit") ||
            lower.contains("resource_exhausted") ||
            lower.contains("resource exhausted") ||
            lower.contains("insufficient_quota") ||
            lower.contains("insufficient balance") ||
            lower.contains("insufficient credit") ||
            lower.contains("out of credits") ||
            lower.contains("credit balance") ||
            lower.contains("billing") ||
            lower.contains("limit reached") ||
            lower.contains("limit exceeded") ||
            lower.contains("too many requests") ||
            lower.contains("payment required")
    }

    private fun isModelUnavailableMessage(message: String): Boolean {
        val lower = message.lowercase()
        return lower.contains("model") && (
            lower.contains("not found") ||
                lower.contains("no longer available") ||
                lower.contains("deprecated") ||
                lower.contains("does not exist") ||
                lower.contains("not supported")
            )
    }

    companion object {
        private const val TRANSIENT_SOCKET_RETRY_DELAY_MS = 1_200L
        private val BUSY_SERVER_RETRY_DELAYS_MS = longArrayOf(3_000L, 5_000L, 7_000L)

        internal data class AlternateChatEndpoint(
            val resolvedUrl: String,
            val endpointPath: String,
            val updatedBaseUrl: String? = null
        )

        /**
         * Smart URL joining for AI provider endpoints:
         * - If [base] already ends with a full endpoint path (/chat/completions, /v1/messages,
         *   /messages, /v1beta/models, :generateContent, :streamGenerateContent), uses it without duplication.
         * - If [base] ends with /v1 or /v1beta and [endpoint] starts with the same segment, avoids duplicating it.
         * - Otherwise appends [endpoint].
         */
        fun joinEndpointUrl(base: String, endpoint: String): String {
            val cleanBase = base.trim().trimEnd('/')
            var cleanEndpoint = endpoint.trim().let { if (it.startsWith("/")) it else "/$it" }
            if (cleanBase.isEmpty()) return cleanEndpoint

            val lowerBase = cleanBase.lowercase()
            val lowerEndpoint = cleanEndpoint.lowercase()

            // Full Gemini generateContent URL already pasted into Base URL
            if (lowerBase.endsWith(":generatecontent") || lowerBase.endsWith(":streamgeneratecontent")) {
                return if (lowerEndpoint.endsWith(":streamgeneratecontent") && lowerBase.endsWith(":generatecontent")) {
                    cleanBase.dropLast(":generateContent".length) + ":streamGenerateContent"
                } else if (lowerEndpoint.endsWith(":generatecontent") && lowerBase.endsWith(":streamgeneratecontent")) {
                    cleanBase.dropLast(":streamGenerateContent".length) + ":generateContent"
                } else {
                    cleanBase
                }
            }

            // Full OpenAI/Anthropic endpoint already pasted into Base URL
            if (lowerBase.endsWith("/chat/completions") ||
                lowerBase.endsWith("/v1/messages") ||
                lowerBase.endsWith("/messages")
            ) {
                return cleanBase
            }

            // Gemini Base URL ending with /v1beta/models
            if (lowerBase.endsWith("/v1beta/models")) {
                if (lowerEndpoint == "/v1beta/models") return cleanBase
                if (lowerEndpoint.startsWith("/v1beta/models/")) {
                    return cleanBase + cleanEndpoint.substring("/v1beta/models".length)
                }
            }

            // Exact endpoint suffix already present on Base URL
            if (lowerBase.endsWith(lowerEndpoint)) {
                return cleanBase
            }

            // Prevent duplicating /v1beta or /v1
            val versionSuffixes = listOf("/v1beta", "/v1")
            for (suffix in versionSuffixes) {
                if (lowerBase.endsWith(suffix) && lowerEndpoint.startsWith("$suffix/")) {
                    cleanEndpoint = cleanEndpoint.substring(suffix.length)
                    break
                }
            }
            return "$cleanBase$cleanEndpoint"
        }

        internal fun stripKnownEndpointForModels(base: String): String {
            val clean = base.trim().trimEnd('/')
            val lower = clean.lowercase()
            return when {
                lower.endsWith("/v1/chat/completions") -> clean.dropLast("/chat/completions".length)
                lower.endsWith("/chat/completions") -> clean.dropLast("/chat/completions".length)
                lower.endsWith("/v1/messages") -> clean.dropLast("/messages".length)
                lower.endsWith("/messages") -> clean.dropLast("/messages".length)
                else -> clean
            }
        }

        internal fun computeAlternateChatEndpoint(
            baseUrl: String,
            currentEndpoint: String,
            primaryResolvedUrl: String
        ): AlternateChatEndpoint? {
            val cleanBase = baseUrl.trim().trimEnd('/')
            val lowerResolved = primaryResolvedUrl.lowercase()
            return when {
                lowerResolved.endsWith("/v1/chat/completions") -> {
                    val altUrl = primaryResolvedUrl.dropLast("/v1/chat/completions".length) + "/chat/completions"
                    val baseHadV1 = cleanBase.lowercase().endsWith("/v1") ||
                        cleanBase.lowercase().endsWith("/v1/chat/completions")
                    val newBase = if (baseHadV1) {
                        cleanBase
                            .replace(Regex("(?i)/v1/chat/completions$"), "")
                            .replace(Regex("(?i)/v1$"), "")
                    } else {
                        null
                    }
                    AlternateChatEndpoint(
                        resolvedUrl = altUrl,
                        endpointPath = "/chat/completions",
                        updatedBaseUrl = newBase
                    )
                }
                lowerResolved.endsWith("/chat/completions") -> {
                    val altUrl = primaryResolvedUrl.dropLast("/chat/completions".length) + "/v1/chat/completions"
                    val baseHadFull = cleanBase.lowercase().endsWith("/chat/completions")
                    val newBase = if (baseHadFull) {
                        cleanBase.replace(Regex("(?i)/chat/completions$"), "")
                    } else {
                        null
                    }
                    AlternateChatEndpoint(
                        resolvedUrl = altUrl,
                        endpointPath = "/v1/chat/completions",
                        updatedBaseUrl = newBase
                    )
                }
                else -> {
                    val altEp = if (currentEndpoint.trim().equals("/chat/completions", ignoreCase = true)) {
                        "/v1/chat/completions"
                    } else {
                        "/chat/completions"
                    }
                    AlternateChatEndpoint(
                        resolvedUrl = joinEndpointUrl(cleanBase, altEp),
                        endpointPath = altEp
                    )
                }
            }
        }

        const val GEMINI_THOUGHT_SIGNATURE_PLACEHOLDER = "skip_thought_signature_validator"
        const val GEMINI_THOUGHT_SIGNATURE_FRIENDLY_ERROR =
            "Gemini rejected the saved tool history. Retried automatically."

        fun isPayloadOrContextTooLargeMessage(message: String): Boolean {
            val lower = message.lowercase()
            return lower.contains("request too large") ||
                lower.contains("payload too large") ||
                lower.contains("entity too large") ||
                lower.contains("reduce your message size") ||
                lower.contains("maximum context length") ||
                lower.contains("context_length_exceeded") ||
                lower.contains("longer than the context length") ||
                lower.contains("context length currently available") ||
                lower.contains("exceeds the available context") ||
                lower.contains("exceeds context") ||
                lower.contains("context window") ||
                lower.contains("context size") ||
                lower.contains("context limit") ||
                lower.contains("shorten the prompt") ||
                lower.contains("adjust the context length") ||
                lower.contains("prompt is too long") ||
                lower.contains("input is too long") ||
                lower.contains("too long for context") ||
                lower.contains("too many tokens") ||
                lower.contains("n_ctx") ||
                lower.contains("num_ctx") ||
                lower.contains("max_model_len") ||
                lower.contains("max_seq_len") ||
                (lower.contains("tokens per minute") && lower.contains("requested"))
        }

        fun parseReportedTokenLimit(message: String): Int? {
            val patterns = listOf(
                Regex("""(?i)\blimit\s*[:=]?\s*(\d{3,7})\b"""),
                Regex("""(?i)\bmaximum\s+context\s+length\s+is\s+(\d{3,7})\b"""),
                Regex("""(?i)\blimit\s+of\s+(\d{3,7})\s*tokens?\b"""),
                Regex("""(?i)\bmax(?:imum)?\s+(?:input\s+)?tokens?\s*(?:is|of|:)\s*(\d{3,7})\b""")
            )
            for (regex in patterns) {
                val matched = regex.find(message)?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (matched != null && matched in 500..4_000_000) return matched
            }
            return null
        }

        fun parseRetryAfterSeconds(message: String, headerValue: String?): Double? {
            headerValue?.trim()?.toDoubleOrNull()?.takeIf { it > 0.0 && it <= 600.0 }?.let { return it }
            val minSecMatch = Regex("""(?i)\b(?:try again|retry|wait)\s+(?:in|after)\s+(\d+)m\s*(\d+(?:\.\d+)?)s""").find(message)
            if (minSecMatch != null) {
                val mins = minSecMatch.groupValues[1].toDoubleOrNull() ?: 0.0
                val secs = minSecMatch.groupValues[2].toDoubleOrNull() ?: 0.0
                val total = mins * 60.0 + secs
                if (total > 0.0 && total <= 600.0) return total
            }
            val secMatch = Regex("""(?i)\b(?:try again|retry|wait)\s+(?:in|after)\s+(\d+(?:\.\d+)?)\s*(?:s|sec|secs|second|seconds)\b""").find(message)
            if (secMatch != null) {
                val secs = secMatch.groupValues[1].toDoubleOrNull()
                if (secs != null && secs > 0.0 && secs <= 600.0) return secs
            }
            val msMatch = Regex("""(?i)\b(?:try again|retry|wait)\s+(?:in|after)\s+(\d+(?:\.\d+)?)\s*ms\b""").find(message)
            if (msMatch != null) {
                val ms = msMatch.groupValues[1].toDoubleOrNull()
                if (ms != null && ms > 0.0) return (ms / 1000.0).coerceAtLeast(0.5)
            }
            return null
        }

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(180, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        private val STREAM_OPTIONS_PROVIDERS = setOf(
            ProviderType.OPENAI,
            ProviderType.DEEPSEEK,
            ProviderType.OPENROUTER,
            ProviderType.GROQ,
            ProviderType.TOGETHER,
            ProviderType.FIREWORKS
        )

        private fun parseOpenAiCachedTokens(usageObj: JSONObject): Int =
            OpenAiCompatibleAdapter.parseCachedTokens(usageObj)

        /**
         * Recursively converts arbitrary JSON Schema Draft-07/2020-12 into Google Gemini's
         * strict OpenAPI Schema subset so Gemini never rejects tools with HTTP 400.
         */
        fun sanitizeSchemaForGemini(raw: JSONObject): JSONObject =
            GeminiAdapter.sanitizeSchema(raw)

        /**
         * Strips JSON Schema meta keys (`$schema`, `$id`) that break strict OpenAI-compatible proxies
         * and Anthropic tool validation while preserving full schema structure.
         */
        fun sanitizeSchemaForOpenAi(raw: JSONObject): JSONObject =
            OpenAiCompatibleAdapter.sanitizeSchema(raw)

        internal fun isTransientSocketDrop(errorMessage: String): Boolean {
            val lower = errorMessage.lowercase()
            return lower.contains("software caused connection abort") ||
                lower.contains("connection reset") ||
                lower.contains("broken pipe") ||
                lower.contains("unexpected end of stream") ||
                lower.contains("stream was reset") ||
                lower.contains("eofexception")
        }

        internal fun isBusyOrOverloadedServer(errorMessage: String): Boolean {
            val lower = errorMessage.lowercase()
            // Never wait on quota, billing, balance, or credential failures — fail over immediately.
            val isQuotaOrAuth = lower.contains("insufficient") ||
                lower.contains("balance") ||
                lower.contains("credit") ||
                lower.contains("quota") ||
                lower.contains("payment required") ||
                lower.contains("http 402") ||
                lower.contains("http 401") ||
                lower.contains("http 403") ||
                lower.contains("http 429") ||
                lower.contains("rate limit") ||
                lower.contains("billing") ||
                lower.contains("invalid api key") ||
                lower.contains("unauthorized")
            if (isQuotaOrAuth) return false

            return lower.contains("http 503") ||
                lower.contains("http 529") ||
                lower.contains("http 502") ||
                lower.contains("service is busy") ||
                lower.contains("server is busy") ||
                lower.contains("server busy") ||
                lower.contains("service unavailable") ||
                lower.contains("temporarily unavailable") ||
                lower.contains("overloaded") ||
                lower.contains("admission queue") ||
                lower.contains("queue is full") ||
                lower.contains("high demand") ||
                lower.contains("at capacity") ||
                lower.contains("try again shortly") ||
                lower.contains("retry shortly") ||
                lower.contains("too many concurrent")
        }
    }
}
