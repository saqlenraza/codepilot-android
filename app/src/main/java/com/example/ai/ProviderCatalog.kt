package com.example.ai

import com.example.data.local.ProviderConfigEntity

data class ModelCapabilityInfo(
    val modelId: String,
    val displayName: String,
    val contextLength: Int,
    val supportsTools: Boolean,
    val supportsReasoning: Boolean,
    val supportsVision: Boolean,
    val supportsStreaming: Boolean = true
)

enum class ProviderType(
    val id: String,
    val displayName: String,
    val defaultBaseUrl: String,
    val defaultEndpoint: String,
    val defaultAuthType: String,
    val requiresApiKey: Boolean,
    val defaultModel: String,
    val knownModels: List<ModelCapabilityInfo>
) {
    OPENAI_COMPATIBLE(
        id = "OPENAI_COMPATIBLE",
        displayName = "OpenAI Compatible",
        defaultBaseUrl = "https://api.openai.com",
        defaultEndpoint = "/v1/chat/completions",
        defaultAuthType = "BEARER",
        requiresApiKey = true,
        defaultModel = "gpt-4.1",
        knownModels = listOf(
            ModelCapabilityInfo("gpt-4.1", "GPT-4.1", 1_000_000, true, false, true),
            ModelCapabilityInfo("gpt-4o-mini", "GPT-4o mini", 128_000, true, false, true),
            ModelCapabilityInfo("o3-mini", "o3-mini", 200_000, true, true, false)
        )
    ),
    OPENAI(
        id = "OPENAI",
        displayName = "OpenAI",
        defaultBaseUrl = "https://api.openai.com",
        defaultEndpoint = "/v1/chat/completions",
        defaultAuthType = "BEARER",
        requiresApiKey = true,
        defaultModel = "gpt-4.1",
        knownModels = listOf(
            ModelCapabilityInfo("gpt-4.1", "GPT-4.1", 1_000_000, true, false, true),
            ModelCapabilityInfo("o3-mini", "o3-mini", 200_000, true, true, false),
            ModelCapabilityInfo("gpt-4o-mini", "GPT-4o mini", 128_000, true, false, true)
        )
    ),
    ANTHROPIC(
        id = "ANTHROPIC",
        displayName = "Anthropic Claude",
        defaultBaseUrl = "https://api.anthropic.com",
        defaultEndpoint = "/v1/messages",
        defaultAuthType = "X_API_KEY",
        requiresApiKey = true,
        defaultModel = "claude-sonnet-4-20250514",
        knownModels = listOf(
            ModelCapabilityInfo("claude-sonnet-4-20250514", "Claude Sonnet 4", 200_000, true, true, true),
            ModelCapabilityInfo("claude-3-7-sonnet-latest", "Claude 3.7 Sonnet", 200_000, true, true, true),
            ModelCapabilityInfo("claude-3-5-haiku-latest", "Claude 3.5 Haiku", 200_000, true, false, true)
        )
    ),
    GEMINI(
        id = "GEMINI",
        displayName = "Google Gemini",
        defaultBaseUrl = "https://generativelanguage.googleapis.com",
        defaultEndpoint = "/v1beta/models/{model}:generateContent",
        defaultAuthType = "GEMINI_KEY",
        requiresApiKey = true,
        defaultModel = "gemini-3.8-flash",
        knownModels = listOf(
            ModelCapabilityInfo("gemini-3.8-flash", "Gemini 3.8 Flash", 1_000_000, true, true, true),
            ModelCapabilityInfo("gemini-2.5-pro", "Gemini 2.5 Pro", 1_000_000, true, true, true)
        )
    ),
    OPENROUTER(
        id = "OPENROUTER",
        displayName = "OpenRouter",
        defaultBaseUrl = "https://openrouter.ai/api",
        defaultEndpoint = "/v1/chat/completions",
        defaultAuthType = "BEARER",
        requiresApiKey = true,
        defaultModel = "anthropic/claude-sonnet-4",
        knownModels = listOf(
            ModelCapabilityInfo("anthropic/claude-sonnet-4", "Claude Sonnet 4", 200_000, true, true, true),
            ModelCapabilityInfo("openai/gpt-4.1", "GPT-4.1", 1_000_000, true, false, true),
            ModelCapabilityInfo("qwen/qwen-2.5-coder-32b-instruct", "Qwen 2.5 Coder 32B", 128_000, true, false, false)
        )
    ),
    DEEPSEEK(
        id = "DEEPSEEK",
        displayName = "DeepSeek",
        defaultBaseUrl = "https://api.deepseek.com",
        defaultEndpoint = "/v1/chat/completions",
        defaultAuthType = "BEARER",
        requiresApiKey = true,
        defaultModel = "deepseek-chat",
        knownModels = listOf(
            ModelCapabilityInfo("deepseek-chat", "DeepSeek V3", 128_000, true, false, false),
            ModelCapabilityInfo("deepseek-reasoner", "DeepSeek R1", 128_000, true, true, false)
        )
    ),
    GROQ(
        id = "GROQ",
        displayName = "Groq",
        defaultBaseUrl = "https://api.groq.com/openai",
        defaultEndpoint = "/v1/chat/completions",
        defaultAuthType = "BEARER",
        requiresApiKey = true,
        defaultModel = "llama-3.3-70b-versatile",
        knownModels = listOf(
            ModelCapabilityInfo("llama-3.3-70b-versatile", "Llama 3.3 70B", 128_000, true, false, false),
            ModelCapabilityInfo("deepseek-r1-distill-llama-70b", "DeepSeek R1 70B", 128_000, true, true, false)
        )
    ),
    MISTRAL(
        id = "MISTRAL",
        displayName = "Mistral AI",
        defaultBaseUrl = "https://api.mistral.ai",
        defaultEndpoint = "/v1/chat/completions",
        defaultAuthType = "BEARER",
        requiresApiKey = true,
        defaultModel = "codestral-latest",
        knownModels = listOf(
            ModelCapabilityInfo("codestral-latest", "Codestral", 256_000, true, false, false),
            ModelCapabilityInfo("mistral-large-latest", "Mistral Large", 128_000, true, false, false)
        )
    ),
    TOGETHER(
        id = "TOGETHER",
        displayName = "Together AI",
        defaultBaseUrl = "https://api.together.xyz",
        defaultEndpoint = "/v1/chat/completions",
        defaultAuthType = "BEARER",
        requiresApiKey = true,
        defaultModel = "Qwen/Qwen2.5-Coder-32B-Instruct",
        knownModels = listOf(
            ModelCapabilityInfo("Qwen/Qwen2.5-Coder-32B-Instruct", "Qwen 2.5 Coder 32B", 32_768, true, false, false)
        )
    ),
    FIREWORKS(
        id = "FIREWORKS",
        displayName = "Fireworks AI",
        defaultBaseUrl = "https://api.fireworks.ai/inference",
        defaultEndpoint = "/v1/chat/completions",
        defaultAuthType = "BEARER",
        requiresApiKey = true,
        defaultModel = "accounts/fireworks/models/deepseek-v3",
        knownModels = listOf(
            ModelCapabilityInfo("accounts/fireworks/models/deepseek-v3", "DeepSeek V3", 128_000, true, false, false)
        )
    ),
    OLLAMA(
        id = "OLLAMA",
        displayName = "Ollama (Local)",
        defaultBaseUrl = "http://127.0.0.1:11434",
        defaultEndpoint = "/v1/chat/completions",
        defaultAuthType = "NONE",
        requiresApiKey = false,
        defaultModel = "qwen2.5-coder:7b",
        knownModels = listOf(
            ModelCapabilityInfo("qwen2.5-coder:7b", "Qwen 2.5 Coder 7B", 32_768, true, false, false),
            ModelCapabilityInfo("llama3.2:latest", "Llama 3.2", 128_000, true, false, false)
        )
    ),
    LM_STUDIO(
        id = "LM_STUDIO",
        displayName = "LM Studio (Local)",
        defaultBaseUrl = "http://127.0.0.1:1234",
        defaultEndpoint = "/v1/chat/completions",
        defaultAuthType = "NONE",
        requiresApiKey = false,
        defaultModel = "local-model",
        knownModels = listOf(
            ModelCapabilityInfo("local-model", "Loaded Model", 32_768, true, false, false)
        )
    );

    companion object {
        fun fromId(id: String): ProviderType = entries.firstOrNull { it.id == id } ?: OPENAI_COMPATIBLE

        fun defaultStarterConfigs(): List<ProviderConfigEntity> = listOf(
            createPreset(OPENAI_COMPATIBLE, priority = 0, enabled = true)
        )

        fun createPreset(type: ProviderType, priority: Int, enabled: Boolean): ProviderConfigEntity {
            val info = type.knownModels.firstOrNull()
            return ProviderConfigEntity(
                id = "provider_${type.id.lowercase()}",
                name = type.displayName,
                providerType = type.id,
                baseUrl = type.defaultBaseUrl,
                endpointPath = type.defaultEndpoint,
                modelId = type.defaultModel,
                authType = type.defaultAuthType,
                priorityOrder = priority,
                isEnabled = enabled,
                supportsTools = info?.supportsTools ?: true,
                supportsReasoning = info?.supportsReasoning ?: false,
                supportsVision = info?.supportsVision ?: false,
                supportsStreaming = info?.supportsStreaming ?: true,
                contextLength = info?.contextLength ?: 128_000,
                keyAlias = "key_provider_${type.id.lowercase()}",
                secondaryKeyAlias = "key2_provider_${type.id.lowercase()}"
            )
        }
    }
}

private val BackupSuffixRegex = Regex("""\s+(backup|fallback)$""", RegexOption.IGNORE_CASE)

/**
 * Returns a clean provider display name.
 * A #1 Primary provider must never be displayed with a stale "Backup" or "Fallback" suffix.
 */
fun ProviderConfigEntity.cleanDisplayName(isPrimary: Boolean = priorityOrder == 0): String {
    val fallback = ProviderType.fromId(providerType).displayName
    val raw = name.trim().ifBlank { fallback }
    if (!isPrimary) return raw
    return raw.replace(BackupSuffixRegex, "").trim().ifBlank { fallback }
}

/**
 * Formats the active model name for crisp cockpit display (e.g. "Gemini 3.8 Flash", "GPT-4.1").
 */
fun ProviderConfigEntity.activeModelDisplayName(): String {
    val type = ProviderType.fromId(providerType)
    val cleanId = modelId.trim().removePrefix("models/")
    if (cleanId.isEmpty()) return type.displayName

    val known = type.knownModels.firstOrNull {
        it.modelId.equals(cleanId, ignoreCase = true) ||
            it.modelId.substringAfterLast('/').equals(cleanId.substringAfterLast('/'), ignoreCase = true)
    }
    if (known != null) return known.displayName

    return formatModelIdForDisplay(cleanId)
}

fun formatModelIdForDisplay(rawModelId: String): String {
    val leaf = rawModelId.trim()
        .removePrefix("models/")
        .substringAfterLast('/')
        .replace(Regex("""-\d{8}$"""), "")
        .removeSuffix("-latest")
    if (leaf.isBlank()) return rawModelId.trim()
    val tokens = leaf.split('-', '_', ':').filter { it.isNotBlank() }
    if (tokens.isEmpty()) return leaf
    return tokens.joinToString(" ") { token ->
        when (token.lowercase()) {
            "gpt" -> "GPT"
            "o1", "o3", "o4" -> token.lowercase()
            "ai", "pro", "mini", "nano", "lite", "flash", "thinking", "coder", "chat", "sonnet", "haiku", "opus", "preview" ->
                if (token.equals("ai", ignoreCase = true)) "AI"
                else if (token.equals("mini", ignoreCase = true)) "mini"
                else token.replaceFirstChar { it.uppercase() }
            "deepseek" -> "DeepSeek"
            "codestral" -> "Codestral"
            "qwen" -> "Qwen"
            "llama" -> "Llama"
            "gemini" -> "Gemini"
            "claude" -> "Claude"
            "mistral" -> "Mistral"
            else -> if (token.first().isDigit()) token else token.replaceFirstChar { it.uppercase() }
        }
    }
}

