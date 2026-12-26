package com.example.ai

import com.example.data.local.ProviderConfigEntity
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Anthropic Messages API adapter extracted from [ProviderClient].
 * Handles response block decoding, cache token accounting, and tool-use conversion.
 */
object AnthropicAdapter {

    fun parseJsonBody(provider: ProviderConfigEntity, bodyText: String): LlmResponse {
        val root = JSONObject(bodyText)
        val contentBlocks = root.optJSONArray("content") ?: JSONArray()
        val textParts = mutableListOf<String>()
        val toolCalls = mutableListOf<LlmToolCall>()
        for (i in 0 until contentBlocks.length()) {
            val block = contentBlocks.optJSONObject(i) ?: continue
            when (block.optString("type")) {
                "text" -> textParts.add(block.optString("text", ""))
                "tool_use" -> toolCalls.add(
                    LlmToolCall(
                        id = block.optString("id", "tool_${UUID.randomUUID().toString().take(8)}"),
                        name = block.optString("name", ""),
                        argumentsJson = block.optJSONObject("input")?.toString() ?: "{}"
                    )
                )
            }
        }
        val usage = root.optJSONObject("usage")
        val cacheRead = usage?.optInt("cache_read_input_tokens", 0) ?: 0
        val cacheCreate = usage?.optInt("cache_creation_input_tokens", 0) ?: 0
        val promptTokens = (usage?.optInt("input_tokens", 0) ?: 0) + cacheRead + cacheCreate
        val outputTokens = usage?.optInt("output_tokens", 0) ?: 0
        val totalTokens = promptTokens + outputTokens
        return LlmResponse(
            text = textParts.joinToString("\n").trim(),
            toolCalls = toolCalls,
            providerId = provider.id,
            providerName = provider.name,
            modelId = provider.modelId,
            totalTokens = totalTokens,
            finishReason = root.optString("stop_reason").takeIf { it.isNotBlank() },
            promptTokens = promptTokens,
            outputTokens = outputTokens,
            cachedTokens = cacheRead
        )
    }
}
