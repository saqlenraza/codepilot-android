package com.example.ai

import com.example.core.security.KeystoreVault
import com.example.data.local.ProviderConfigEntity
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class ProviderApiKeyEntry(
    val id: String,
    val label: String,
    val key: String
)

data class MaskedApiKeyInfo(
    val id: String,
    val label: String,
    val maskedPreview: String,
    val isPrimary: Boolean,
    val isCoolingDown: Boolean,
    val cooldownRemainingSec: Int
)

/**
 * Manages an encrypted pool of multiple API keys per AI provider in Android KeystoreVault,
 * plus in-memory cooldown tracking so rate-limited or exhausted keys/providers are skipped
 * automatically during multi-step agent runs.
 */
class ApiKeyPoolManager(private val vault: KeystoreVault) {

    // key = "$providerId::$keyId" -> cooldown expiry epoch ms
    private val keyCooldownUntilMs = ConcurrentHashMap<String, Long>()

    // key = providerId -> cooldown expiry epoch ms
    private val providerCooldownUntilMs = ConcurrentHashMap<String, Long>()

    fun poolAlias(providerId: String): String = "key_pool_$providerId"

    /**
     * Returns all configured API keys for [provider] in priority order.
     * Transparently merges any legacy single key stored at [ProviderConfigEntity.keyAlias]
     * or [ProviderConfigEntity.secondaryKeyAlias] so existing users keep their saved keys.
     */
    fun getKeys(provider: ProviderConfigEntity): List<ProviderApiKeyEntry> {
        val result = mutableListOf<ProviderApiKeyEntry>()
        val seenValues = LinkedHashSet<String>()

        val rawPool = vault.getSecret(poolAlias(provider.id))
        if (!rawPool.isNullOrBlank()) {
            runCatching {
                val arr = JSONArray(rawPool)
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val keyVal = obj.optString("key").trim()
                    if (keyVal.isNotEmpty() && seenValues.add(keyVal)) {
                        val id = obj.optString("id").ifBlank { "k_$i" }
                        val label = obj.optString("label").ifBlank { "Key ${result.size + 1}" }
                        result.add(ProviderApiKeyEntry(id = id, label = label, key = keyVal))
                    }
                }
            }
        }

        if (provider.keyAlias.isNotBlank()) {
            val legacyPrimary = vault.getSecret(provider.keyAlias)?.trim()
            if (!legacyPrimary.isNullOrBlank() && seenValues.add(legacyPrimary)) {
                result.add(
                    0,
                    ProviderApiKeyEntry(
                        id = "legacy_primary_${provider.id}",
                        label = "Key 1",
                        key = legacyPrimary
                    )
                )
            }
        }

        if (provider.secondaryKeyAlias.isNotBlank()) {
            val legacySecondary = vault.getSecret(provider.secondaryKeyAlias)?.trim()
            if (!legacySecondary.isNullOrBlank() && seenValues.add(legacySecondary)) {
                result.add(
                    ProviderApiKeyEntry(
                        id = "legacy_secondary_${provider.id}",
                        label = "Key ${result.size + 1}",
                        key = legacySecondary
                    )
                )
            }
        }

        return result
    }

    /**
     * Returns keys ordered with healthy (non-cooling-down) keys first, followed by
     * cooling-down keys sorted by soonest expiry so transient burst limits still recover.
     */
    fun getKeysForExecution(provider: ProviderConfigEntity, nowMs: Long = System.currentTimeMillis()): List<ProviderApiKeyEntry> {
        val all = getKeys(provider)
        if (all.size <= 1) return all
        val healthy = mutableListOf<ProviderApiKeyEntry>()
        val cooling = mutableListOf<Pair<ProviderApiKeyEntry, Long>>()
        for (entry in all) {
            val until = keyCooldownUntilMs[cooldownKey(provider.id, entry.id)] ?: 0L
            if (until > nowMs) {
                cooling.add(entry to until)
            } else {
                keyCooldownUntilMs.remove(cooldownKey(provider.id, entry.id))
                healthy.add(entry)
            }
        }
        return healthy + cooling.sortedBy { it.second }.map { it.first }
    }

    fun hasAnyKey(provider: ProviderConfigEntity): Boolean {
        if (provider.authType == "NONE") return true
        return getKeys(provider).isNotEmpty()
    }

    fun hasDecryptionError(provider: ProviderConfigEntity): Boolean {
        if (vault.hasDecryptionError(poolAlias(provider.id))) return true
        if (provider.keyAlias.isNotBlank() && vault.hasDecryptionError(provider.keyAlias)) return true
        if (provider.secondaryKeyAlias.isNotBlank() && vault.hasDecryptionError(provider.secondaryKeyAlias)) return true
        return false
    }

    fun keyCount(provider: ProviderConfigEntity): Int = getKeys(provider).size

    fun getMaskedKeys(provider: ProviderConfigEntity, nowMs: Long = System.currentTimeMillis()): List<MaskedApiKeyInfo> {
        return getKeys(provider).mapIndexed { index, entry ->
            val until = keyCooldownUntilMs[cooldownKey(provider.id, entry.id)] ?: 0L
            val remainingMs = (until - nowMs).coerceAtLeast(0L)
            MaskedApiKeyInfo(
                id = entry.id,
                label = entry.label.ifBlank { "Key ${index + 1}" },
                maskedPreview = maskRawKey(entry.key),
                isPrimary = index == 0,
                isCoolingDown = remainingMs > 0L,
                cooldownRemainingSec = ((remainingMs + 999L) / 1000L).toInt()
            )
        }
    }

    /**
     * Adds a new key to [provider]'s encrypted key pool (or updates its label if already present).
     * When [makePrimary] is true, places the key at index 0 and updates the legacy primary alias.
     */
    fun addKey(
        provider: ProviderConfigEntity,
        rawKey: String,
        label: String? = null,
        makePrimary: Boolean = false
    ): List<ProviderApiKeyEntry> {
        val clean = rawKey.trim()
        if (clean.isEmpty()) return getKeys(provider)
        val current = getKeys(provider).toMutableList()
        val existingIdx = current.indexOfFirst { it.key == clean }
        val resolvedLabel = label?.trim()?.takeIf { it.isNotEmpty() }
            ?: if (existingIdx >= 0) current[existingIdx].label else "Key ${current.size + 1}"

        if (existingIdx >= 0) {
            val existing = current.removeAt(existingIdx).copy(label = resolvedLabel)
            if (makePrimary) current.add(0, existing) else current.add(existingIdx.coerceAtMost(current.size), existing)
        } else {
            val entry = ProviderApiKeyEntry(
                id = UUID.randomUUID().toString().take(8),
                label = resolvedLabel,
                key = clean
            )
            if (makePrimary) current.add(0, entry) else current.add(entry)
        }

        persistPool(provider, current)
        clearProviderCooldown(provider.id)
        return current
    }

    fun removeKey(provider: ProviderConfigEntity, keyId: String): List<ProviderApiKeyEntry> {
        val updated = getKeys(provider).filterNot { it.id == keyId }
        keyCooldownUntilMs.remove(cooldownKey(provider.id, keyId))
        persistPool(provider, updated)
        return updated
    }

    fun promoteKeyToPrimary(provider: ProviderConfigEntity, keyId: String): List<ProviderApiKeyEntry> {
        val current = getKeys(provider).toMutableList()
        val idx = current.indexOfFirst { it.id == keyId }
        if (idx <= 0) return current
        val chosen = current.removeAt(idx)
        current.add(0, chosen)
        persistPool(provider, current)
        clearProviderCooldown(provider.id)
        return current
    }

    fun clearKeysForProvider(provider: ProviderConfigEntity) {
        vault.deleteSecret(poolAlias(provider.id))
        if (provider.keyAlias.isNotBlank()) vault.deleteSecret(provider.keyAlias)
        if (provider.secondaryKeyAlias.isNotBlank()) vault.deleteSecret(provider.secondaryKeyAlias)
        clearProviderCooldown(provider.id)
    }

    fun markKeyCooldown(providerId: String, keyId: String, durationMs: Long, nowMs: Long = System.currentTimeMillis()) {
        if (durationMs <= 0L) return
        keyCooldownUntilMs[cooldownKey(providerId, keyId)] = nowMs + durationMs
    }

    fun markProviderCooldown(providerId: String, durationMs: Long, nowMs: Long = System.currentTimeMillis()) {
        if (durationMs <= 0L) return
        providerCooldownUntilMs[providerId] = nowMs + durationMs
    }

    fun isProviderCoolingDown(providerId: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val until = providerCooldownUntilMs[providerId] ?: return false
        if (until <= nowMs) {
            providerCooldownUntilMs.remove(providerId)
            return false
        }
        return true
    }

    fun providerCooldownRemainingSec(providerId: String, nowMs: Long = System.currentTimeMillis()): Int {
        val until = providerCooldownUntilMs[providerId] ?: return 0
        val rem = (until - nowMs).coerceAtLeast(0L)
        return ((rem + 999L) / 1000L).toInt()
    }

    fun clearProviderCooldown(providerId: String) {
        providerCooldownUntilMs.remove(providerId)
        val prefix = "$providerId::"
        keyCooldownUntilMs.keys.removeIf { it.startsWith(prefix) }
    }

    fun clearAllCooldowns() {
        keyCooldownUntilMs.clear()
        providerCooldownUntilMs.clear()
    }

    private fun persistPool(provider: ProviderConfigEntity, entries: List<ProviderApiKeyEntry>) {
        if (entries.isEmpty()) {
            vault.deleteSecret(poolAlias(provider.id))
            if (provider.keyAlias.isNotBlank()) vault.deleteSecret(provider.keyAlias)
            if (provider.secondaryKeyAlias.isNotBlank()) vault.deleteSecret(provider.secondaryKeyAlias)
            return
        }
        val arr = JSONArray()
        entries.forEach { entry ->
            arr.put(
                JSONObject()
                    .put("id", entry.id)
                    .put("label", entry.label)
                    .put("key", entry.key)
            )
        }
        vault.storeSecret(poolAlias(provider.id), arr.toString())
        // Keep legacy primary/secondary aliases synchronized for backward compatibility
        if (provider.keyAlias.isNotBlank()) {
            vault.storeSecret(provider.keyAlias, entries.first().key)
        }
        if (provider.secondaryKeyAlias.isNotBlank()) {
            val second = entries.getOrNull(1)?.key
            if (!second.isNullOrBlank()) {
                vault.storeSecret(provider.secondaryKeyAlias, second)
            } else {
                vault.deleteSecret(provider.secondaryKeyAlias)
            }
        }
    }

    private fun cooldownKey(providerId: String, keyId: String): String = "$providerId::$keyId"

    companion object {
        const val COOLDOWN_RATE_LIMIT_MS = 65_000L
        const val COOLDOWN_QUOTA_EXHAUSTED_MS = 5 * 60_000L
        const val COOLDOWN_AUTH_ERROR_MS = 10 * 60_000L
        const val COOLDOWN_SERVER_ERROR_MS = 30_000L

        fun maskRawKey(secret: String): String {
            val clean = secret.trim()
            if (clean.isEmpty()) return "Not configured"
            return if (clean.length <= 8) "••••••••" else "${clean.take(4)}••••${clean.takeLast(4)}"
        }
    }
}
