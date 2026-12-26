package com.example.ai

import com.example.data.prefs.ModelPriceEntry
import java.util.Locale

/**
 * Pure helper for calculating estimated BYOK API costs exclusively from the
 * user-edited model price table in Settings (never hard-coded prices) and
 * formatting compact per-chat token/cache summaries.
 */
object CostEstimator {

    fun findPriceEntry(
        modelId: String,
        priceTable: Map<String, ModelPriceEntry>
    ): ModelPriceEntry? {
        val clean = modelId.trim()
        if (clean.isEmpty() || priceTable.isEmpty()) return null
        priceTable[clean]?.let { return it }
        priceTable.entries.firstOrNull { it.key.equals(clean, ignoreCase = true) }?.let { return it.value }
        val shortName = clean.substringAfterLast('/')
        if (shortName != clean) {
            priceTable.entries.firstOrNull {
                it.key.equals(shortName, ignoreCase = true) ||
                    it.key.substringAfterLast('/').equals(shortName, ignoreCase = true)
            }?.let { return it.value }
        }
        return null
    }

    /**
     * Returns estimated USD cost using ONLY the user's configured [priceTable],
     * or `null` when no price entry exists for [modelId].
     */
    fun estimateCostUsd(
        modelId: String,
        promptTokens: Long,
        cachedTokens: Long,
        outputTokens: Long,
        priceTable: Map<String, ModelPriceEntry>
    ): Double? {
        val entry = findPriceEntry(modelId, priceTable) ?: return null
        val safePrompt = promptTokens.coerceAtLeast(0L)
        val safeCached = cachedTokens.coerceIn(0L, safePrompt)
        val uncachedPrompt = (safePrompt - safeCached).coerceAtLeast(0L)
        val safeOutput = outputTokens.coerceAtLeast(0L)
        val inputCost = (uncachedPrompt.toDouble() / 1_000_000.0) * entry.inputPerMillionUsd.coerceAtLeast(0.0)
        val cachedCost = (safeCached.toDouble() / 1_000_000.0) * entry.cachedInputPerMillionUsd.coerceAtLeast(0.0)
        val outputCost = (safeOutput.toDouble() / 1_000_000.0) * entry.outputPerMillionUsd.coerceAtLeast(0.0)
        return inputCost + cachedCost + outputCost
    }

    fun cacheHitPercent(promptTokens: Long, cachedTokens: Long): Int {
        if (promptTokens <= 0L || cachedTokens <= 0L) return 0
        return ((cachedTokens.coerceAtMost(promptTokens) * 100L) / promptTokens).toInt().coerceIn(0, 100)
    }

    fun formatTokensCompact(tokens: Long): String {
        val safe = tokens.coerceAtLeast(0L)
        return when {
            safe >= 1_000_000L -> String.format(Locale.US, "%.2fM", safe / 1_000_000.0)
            safe >= 10_000L -> String.format(Locale.US, "%.1fk", safe / 1_000.0)
            safe >= 1_000L -> String.format(Locale.US, "%.2fk", safe / 1_000.0)
            else -> safe.toString()
        }
    }

    fun formatUsd(usd: Double): String {
        val safe = usd.coerceAtLeast(0.0)
        return when {
            safe == 0.0 -> "$0.00"
            safe < 0.01 -> String.format(Locale.US, "$%.4f", safe)
            safe < 1.0 -> String.format(Locale.US, "$%.3f", safe)
            else -> String.format(Locale.US, "$%.2f", safe)
        }
    }
}
