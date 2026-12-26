package com.example.ai

import com.example.data.local.ProviderConfigEntity
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * OpenAI-compatible protocol adapter extracted from [ProviderClient].
 * Handles response parsing, cached-token extraction, inline `<tool_call>` fallback parsing,
 * and JSON Schema sanitization shared across OpenAI, OpenRouter, DeepSeek, Groq, Ollama, etc.
 */
object OpenAiCompatibleAdapter {

    fun parseJsonBody(provider: ProviderConfigEntity, bodyText: String): LlmResponse {
        val root = JSONObject(bodyText)
        val choice = root.optJSONArray("choices")?.optJSONObject(0)
            ?: throw ProviderCallException.ServerFailure("${provider.name} returned empty choices.")
        val finishReason = choice.optString("finish_reason", "").takeIf { it.isNotBlank() && it != "null" }
        val messageObj = choice.optJSONObject("message") ?: JSONObject()
        val rawContent = if (messageObj.isNull("content")) "" else messageObj.optString("content", "")
        val parsedCalls = mutableListOf<LlmToolCall>()
        val tcArray = messageObj.optJSONArray("tool_calls")
        if (tcArray != null) {
            for (i in 0 until tcArray.length()) {
                val tc = tcArray.optJSONObject(i) ?: continue
                val fn = tc.optJSONObject("function") ?: continue
                val fnName = fn.optString("name", "").trim()
                if (fnName.isEmpty()) continue
                val argsRaw = fn.opt("arguments")
                val argsJson = when (argsRaw) {
                    is JSONObject -> argsRaw.toString()
                    is String -> argsRaw.ifBlank { "{}" }
                    else -> "{}"
                }
                parsedCalls.add(
                    LlmToolCall(
                        id = tc.optString("id", "call_${UUID.randomUUID().toString().take(8)}"),
                        name = fnName,
                        argumentsJson = argsJson
                    )
                )
            }
        }

        val (cleanContent, finalCalls) = parseInlineToolCallsFallback(rawContent, parsedCalls)
        val usageObj = root.optJSONObject("usage")
        val promptTokens = usageObj?.optInt("prompt_tokens", 0) ?: 0
        val outputTokens = usageObj?.optInt("completion_tokens", 0) ?: 0
        val cachedTokens = usageObj?.let { parseCachedTokens(it) } ?: 0
        val usageTokens = (usageObj?.optInt("total_tokens", 0) ?: 0).let {
            if (it > 0) it else promptTokens + outputTokens
        }
        return LlmResponse(
            text = cleanContent,
            toolCalls = finalCalls,
            providerId = provider.id,
            providerName = provider.name,
            modelId = provider.modelId,
            totalTokens = usageTokens,
            finishReason = finishReason,
            promptTokens = promptTokens,
            outputTokens = outputTokens,
            cachedTokens = cachedTokens
        )
    }

    fun parseInlineToolCallsFallback(
        rawContent: String,
        existingCalls: MutableList<LlmToolCall>
    ): Pair<String, List<LlmToolCall>> {
        var cleanContent = rawContent
        if (existingCalls.isEmpty() && rawContent.contains("<tool_call>")) {
            val regex = Regex("<tool_call>\\s*(\\{[\\s\\S]*?\\})\\s*</tool_call>")
            regex.findAll(rawContent).forEach { match ->
                val obj = runCatching { JSONObject(match.groupValues[1]) }.getOrNull() ?: return@forEach
                val fnName = obj.optString("name", "").trim()
                if (fnName.isNotEmpty()) {
                    val argsObj = obj.optJSONObject("arguments") ?: obj.optJSONObject("parameters") ?: JSONObject()
                    existingCalls.add(
                        LlmToolCall(
                            id = "call_${UUID.randomUUID().toString().take(8)}",
                            name = fnName,
                            argumentsJson = argsObj.toString()
                        )
                    )
                }
            }
            if (existingCalls.isNotEmpty()) {
                cleanContent = rawContent.replace(regex, "").trim()
            }
        }
        return cleanContent to existingCalls
    }

    fun parseCachedTokens(usageObj: JSONObject): Int {
        val promptDetailsCached = usageObj.optJSONObject("prompt_tokens_details")?.optInt("cached_tokens", 0) ?: 0
        if (promptDetailsCached > 0) return promptDetailsCached
        val inputDetailsCached = usageObj.optJSONObject("input_tokens_details")?.optInt("cached_tokens", 0) ?: 0
        if (inputDetailsCached > 0) return inputDetailsCached
        val deepSeekHit = usageObj.optInt("prompt_cache_hit_tokens", 0)
        if (deepSeekHit > 0) return deepSeekHit
        return 0
    }

    fun sanitizeSchema(raw: JSONObject): JSONObject {
        val cleaned = stripMetaKeysRecursive(raw)
        if (!cleaned.has("type")) cleaned.put("type", "object")
        if (cleaned.optString("type") == "object" && !cleaned.has("properties")) {
            cleaned.put("properties", JSONObject())
        }
        return cleaned
    }

    private fun stripMetaKeysRecursive(obj: JSONObject): JSONObject {
        val out = JSONObject()
        val sortedKeys = buildList {
            val it = obj.keys()
            while (it.hasNext()) add(it.next())
        }.sorted()
        for (k in sortedKeys) {
            if (k == "\$schema" || k == "\$id") continue
            when (val v = obj.opt(k)) {
                is JSONObject -> out.put(k, stripMetaKeysRecursive(v))
                is JSONArray -> {
                    val newArr = JSONArray()
                    for (i in 0 until v.length()) {
                        val item = v.opt(i)
                        if (item is JSONObject) newArr.put(stripMetaKeysRecursive(item)) else newArr.put(item)
                    }
                    out.put(k, newArr)
                }
                else -> out.put(k, v)
            }
        }
        return out
    }
}
