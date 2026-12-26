package com.example.ai

import org.json.JSONArray
import org.json.JSONObject

/**
 * Google Gemini API adapter extracted from [ProviderClient].
 * Converts arbitrary JSON Schema Draft-07/2020-12 tool declarations into Gemini's
 * strict OpenAPI Schema subset so Gemini never rejects MCP tool schemas with HTTP 400.
 */
object GeminiAdapter {

    private val GEMINI_VALID_TYPES = setOf("object", "string", "number", "integer", "boolean", "array")

    fun sanitizeSchema(raw: JSONObject): JSONObject {
        val source = resolveUnionBranchIfNeeded(raw)
        val out = JSONObject()

        var resolvedType: String? = null
        var isNullable = source.optBoolean("nullable", false)
        when (val rawType = source.opt("type")) {
            is String -> {
                val lower = rawType.trim().lowercase()
                if (lower == "null") isNullable = true else resolvedType = lower
            }
            is JSONArray -> {
                for (i in 0 until rawType.length()) {
                    val t = rawType.optString(i).trim().lowercase()
                    if (t == "null") {
                        isNullable = true
                    } else if (resolvedType == null && t in GEMINI_VALID_TYPES) {
                        resolvedType = t
                    }
                }
            }
        }

        if (resolvedType !in GEMINI_VALID_TYPES) {
            resolvedType = when {
                source.optJSONObject("properties") != null -> "object"
                source.optJSONObject("items") != null -> "array"
                else -> "string"
            }
        }
        out.put("type", resolvedType)

        val desc = source.optString("description", "").trim()
        if (desc.isNotEmpty()) out.put("description", desc.take(512))
        if (isNullable) out.put("nullable", true)

        val enumArr = source.optJSONArray("enum")
        if (enumArr != null && enumArr.length() > 0 && resolvedType == "string") {
            val cleanEnum = JSONArray()
            for (i in 0 until enumArr.length()) {
                val v = enumArr.opt(i)
                if (v != null && v != JSONObject.NULL) cleanEnum.put(v.toString())
            }
            if (cleanEnum.length() > 0) out.put("enum", cleanEnum)
        }

        if (resolvedType == "object") {
            val rawProps = source.optJSONObject("properties")
            val cleanProps = JSONObject()
            if (rawProps != null) {
                val sortedKeys = buildList {
                    val it = rawProps.keys()
                    while (it.hasNext()) add(it.next())
                }.sorted()
                for (key in sortedKeys) {
                    val propVal = rawProps.optJSONObject(key)
                    if (propVal != null) {
                        cleanProps.put(key, sanitizeSchema(propVal))
                    }
                }
            }
            out.put("properties", cleanProps)

            val rawReq = source.optJSONArray("required")
            if (rawReq != null && rawReq.length() > 0) {
                val cleanReq = JSONArray()
                for (i in 0 until rawReq.length()) {
                    val reqKey = rawReq.optString(i).trim()
                    if (reqKey.isNotEmpty() && cleanProps.has(reqKey)) {
                        cleanReq.put(reqKey)
                    }
                }
                if (cleanReq.length() > 0) out.put("required", cleanReq)
            }
        } else if (resolvedType == "array") {
            val rawItems = source.optJSONObject("items")
            val cleanItems = if (rawItems != null) {
                sanitizeSchema(rawItems)
            } else {
                JSONObject().put("type", "string")
            }
            out.put("items", cleanItems)
        }

        return out
    }

    private fun resolveUnionBranchIfNeeded(node: JSONObject): JSONObject {
        if (node.has("type") || node.has("properties") || node.has("items")) return node
        val unionArr = node.optJSONArray("anyOf") ?: node.optJSONArray("oneOf") ?: return node
        var chosen: JSONObject? = null
        var nullable = false
        for (i in 0 until unionArr.length()) {
            val branch = unionArr.optJSONObject(i) ?: continue
            if (branch.optString("type").equals("null", ignoreCase = true)) {
                nullable = true
            } else if (chosen == null) {
                chosen = branch
            }
        }
        if (chosen == null) return node
        val merged = JSONObject(chosen.toString())
        if (!merged.has("description") && node.has("description")) {
            merged.put("description", node.optString("description"))
        }
        if (nullable) merged.put("nullable", true)
        return merged
    }
}
