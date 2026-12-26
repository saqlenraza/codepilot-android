package com.example.ai

import com.example.data.local.ProviderConfigEntity
import com.example.data.prefs.ReasoningEffort
import com.example.data.prefs.SmartRoutingConfig
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

enum class TaskRoutingCategory(val label: String) {
    PLANNING("Planning"),
    CODING("Coding"),
    DEBUGGING("Debugging"),
    REVIEWING("Reviewing"),
    QUICK("Quick Tasks")
}

data class FallbackSwitchEvent(
    val fromProvider: String,
    val toProvider: String,
    val reason: String
)

data class RoutedLlmResult(
    val response: LlmResponse,
    val fallbackEvents: List<FallbackSwitchEvent>
)

/**
 * Orchestrates Smart Model Routing and Automatic Provider Fallback.
 * Guarantees:
 * - Never silently falls back on invalid credentials (401/403).
 * - Checks tool-calling & reasoning capability compatibility before switching.
 * - Retries only eligible transient failures (429, 5xx, timeouts, network failures).
 */
class FallbackRouter(
    private val keyPoolManager: ApiKeyPoolManager? = null,
    private val executeProvider: suspend (
        provider: ProviderConfigEntity,
        messages: List<LlmMessage>,
        tools: List<LlmToolDefinition>,
        reasoning: ReasoningEffort,
        promptCachingEnabled: Boolean,
        onProgress: (String) -> Unit,
        onTokenDelta: (String) -> Unit,
        onKeySwitch: suspend (FallbackSwitchEvent) -> Unit
    ) -> LlmResponse
) {

    constructor(
        executeSimple: suspend (
            provider: ProviderConfigEntity,
            messages: List<LlmMessage>,
            tools: List<LlmToolDefinition>,
            reasoning: ReasoningEffort
        ) -> LlmResponse
    ) : this(null, { p, m, t, r, _, _, _, _ -> executeSimple(p, m, t, r) })

    fun selectOrderedCandidates(
        allProviders: List<ProviderConfigEntity>,
        routing: SmartRoutingConfig,
        category: TaskRoutingCategory,
        explicitPreferredProviderId: String? = null,
        requireTools: Boolean = false
    ): List<ProviderConfigEntity> {
        val enabled = allProviders
            .filter { it.isEnabled }
            .filter { !requireTools || it.supportsTools }
            .sortedBy { it.priorityOrder }

        if (enabled.isEmpty()) return emptyList()

        val routedId = explicitPreferredProviderId?.takeIf { it.isNotBlank() }
            ?: if (!routing.autoRoutingEnabled) {
                when (category) {
                    TaskRoutingCategory.PLANNING -> routing.planningProviderId
                    TaskRoutingCategory.CODING -> routing.codingProviderId
                    TaskRoutingCategory.DEBUGGING -> routing.debuggingProviderId
                    TaskRoutingCategory.REVIEWING -> routing.reviewingProviderId
                    TaskRoutingCategory.QUICK -> routing.quickTaskProviderId
                }.takeIf { it.isNotBlank() }
            } else {
                // Always prioritize the user's active selected provider (lowest priorityOrder)
                enabled.firstOrNull()?.id
            }

        val primary = enabled.firstOrNull { it.id == routedId } ?: enabled.first()
        val ordered = if (routing.fallbackEnabled) {
            listOf(primary) + enabled.filter { it.id != primary.id }
        } else {
            listOf(primary)
        }

        // Put providers that aren't currently cooling down ahead of rate-limited ones,
        // while keeping cooling-down providers as last resort so burst limits still recover.
        val pool = keyPoolManager ?: return ordered
        if (ordered.size <= 1) return ordered
        val (cooling, healthy) = ordered.partition { pool.isProviderCoolingDown(it.id) }
        return healthy + cooling
    }

    suspend fun invokeWithFallback(
        candidates: List<ProviderConfigEntity>,
        messages: List<LlmMessage>,
        tools: List<LlmToolDefinition>,
        reasoningEffort: ReasoningEffort,
        promptCachingEnabled: Boolean = true,
        onProviderSwitch: suspend (FallbackSwitchEvent) -> Unit = {},
        onProgress: (String) -> Unit = {},
        onTokenDelta: (String) -> Unit = {}
    ): RoutedLlmResult {
        if (candidates.isEmpty()) {
            throw ProviderCallException.InvalidCredentials(
                "No enabled AI provider found. Configure a BYOK API key or local Ollama/LM Studio endpoint in Settings."
            )
        }

        val events = mutableListOf<FallbackSwitchEvent>()
        var lastError: Throwable? = null

        for (index in candidates.indices) {
            currentCoroutineContext().ensureActive()
            val provider = candidates[index]
            val effectiveReasoning = if (provider.supportsReasoning) reasoningEffort else ReasoningEffort.AUTO
            try {
                val response = executeProvider(
                    provider,
                    messages,
                    tools,
                    effectiveReasoning,
                    promptCachingEnabled,
                    onProgress,
                    onTokenDelta
                ) { keySwitchEvent ->
                    events.add(keySwitchEvent)
                    onProviderSwitch(keySwitchEvent)
                }
                return RoutedLlmResult(response = response, fallbackEvents = events)
            } catch (e: ProviderCallException) {
                currentCoroutineContext().ensureActive()
                lastError = e
                val next = candidates.getOrNull(index + 1)
                // Allow seamless failover on rate limit, quota, server/network failure, or unavailable model.
                // Never silently switch away on single-provider invalid credentials or bad request.
                if (!e.retryableForFallback || next == null) {
                    throw e
                }
                val cooldownMs = when (e) {
                    is ProviderCallException.PayloadTooLarge -> ApiKeyPoolManager.COOLDOWN_QUOTA_EXHAUSTED_MS
                    is ProviderCallException.RateLimited -> {
                        val hintedMs = e.retryAfterSeconds?.let { ((it + 5.0) * 1000.0).toLong() }
                        if (hintedMs != null) {
                            hintedMs.coerceIn(
                                ApiKeyPoolManager.COOLDOWN_RATE_LIMIT_MS,
                                ApiKeyPoolManager.COOLDOWN_QUOTA_EXHAUSTED_MS
                            )
                        } else {
                            ApiKeyPoolManager.COOLDOWN_RATE_LIMIT_MS
                        }
                    }
                    is ProviderCallException.CapabilityMismatch -> ApiKeyPoolManager.COOLDOWN_QUOTA_EXHAUSTED_MS
                    else -> ApiKeyPoolManager.COOLDOWN_SERVER_ERROR_MS
                }
                keyPoolManager?.markProviderCooldown(provider.id, cooldownMs)
                val event = FallbackSwitchEvent(
                    fromProvider = "${provider.name} (${provider.modelId})",
                    toProvider = "${next.name} (${next.modelId})",
                    reason = e.message ?: "Temporary upstream failure"
                )
                events.add(event)
                onProviderSwitch(event)
            }
        }
        throw lastError ?: ProviderCallException.ServerFailure("All configured providers failed.")
    }
}
