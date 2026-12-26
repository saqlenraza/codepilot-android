package com.example.agent

import com.example.ai.LlmToolCall
import com.example.core.security.SecretRedactor
import org.json.JSONArray
import org.json.JSONObject

/**
 * Extracted tool metadata, serialization, and core-tool filtering registry
 * for [CodingAgentEngine].
 */
object AgentToolRegistry {

    val CORE_COMPACT_TOOL_NAMES: Set<String> = setOf(
        "read_file", "write_file", "patch_file", "list_files", "grep_files", "run_command"
    )

    private val WEB_UI_EXTENSIONS: Set<String> = setOf(
        "html", "htm", "css", "scss", "js", "jsx", "ts", "tsx", "svg"
    )

    fun isWebUiAssetPath(relativePath: String): Boolean {
        val ext = relativePath.substringAfterLast('.', "").lowercase()
        return ext in WEB_UI_EXTENSIONS
    }

    fun serializeToolCalls(toolCalls: List<LlmToolCall>): String? {
        if (toolCalls.isEmpty()) return null
        val arr = JSONArray()
        toolCalls.forEach { tc ->
            arr.put(
                JSONObject().apply {
                    put("id", tc.id)
                    put("name", tc.name)
                    put("argumentsJson", SecretRedactor.redact(tc.argumentsJson))
                    if (!tc.thoughtSignature.isNullOrBlank()) {
                        put("thoughtSignature", tc.thoughtSignature)
                    }
                }
            )
        }
        return arr.toString()
    }

    fun deserializeToolCalls(rawJson: String?): List<LlmToolCall> {
        if (rawJson.isNullOrBlank()) return emptyList()
        val arr = runCatching { JSONArray(rawJson) }.getOrNull() ?: return emptyList()
        val out = mutableListOf<LlmToolCall>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("id", "").trim()
            val name = obj.optString("name", "").trim()
            if (name.isEmpty()) continue
            val args = obj.optString("argumentsJson", "{}").ifBlank { "{}" }
            val sig = obj.optString("thoughtSignature", "").takeIf { it.isNotBlank() }
            out.add(
                LlmToolCall(
                    id = id.ifBlank { "restored_$i" },
                    name = name,
                    argumentsJson = args,
                    thoughtSignature = sig
                )
            )
        }
        return out
    }
}
