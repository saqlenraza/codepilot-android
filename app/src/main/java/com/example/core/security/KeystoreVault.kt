package com.example.core.security

import android.content.Context

/**
 * Hardware-backed Android Keystore vault delegating to [SecretStore] (AES-256-GCM).
 * Secrets are encrypted with a random 12-byte IV per write before persisting in private storage,
 * decrypted only at the moment of use, never stored in plaintext in Room/DataStore, and never logged.
 */
class KeystoreVault(
    private val store: SecretStore
) {

    constructor(context: Context) : this(SecretStore(context))

    fun storeSecret(alias: String, secret: String) {
        store.put(alias, secret)
    }

    fun readSecret(alias: String): SecretReadResult = store.read(alias)

    fun getSecret(alias: String): String? = store.getOrNull(alias)

    fun hasSecret(alias: String): Boolean = store.hasReadableSecret(alias)

    fun hasDecryptionError(alias: String): Boolean = store.hasDecryptionError(alias)

    fun hasAnyDecryptionError(): Boolean = store.failedDecryptionAliases().isNotEmpty()

    fun failedDecryptionAliases(): Set<String> = store.failedDecryptionAliases()

    fun deleteSecret(alias: String) {
        store.delete(alias)
    }

    fun clearAllSecrets() {
        store.clearAll()
    }

    fun migrateLegacySecrets(): SecretMigrationReport = store.migrateAllEntries()

    fun maskedPreview(alias: String): String {
        return when (val result = readSecret(alias)) {
            is SecretReadResult.Found -> {
                val secret = result.value
                if (secret.length <= 8) "••••••••" else "${secret.take(4)}••••${secret.takeLast(4)}"
            }
            is SecretReadResult.DecryptionFailed -> "Keystore reset — please re-enter key"
            SecretReadResult.NotFound -> "Not configured"
        }
    }

    companion object {
        fun providerHeadersAlias(providerId: String): String = "provider_headers_$providerId"
        fun mcpEnvAlias(serverId: String): String = "mcp_env_$serverId"
    }
}

/**
 * Strips API keys, bearer tokens, OAuth secrets, and sensitive query parameters
 * before displaying UI messages or error diagnostics.
 */
object SecretRedactor {
    private val keyPatterns = listOf(
        Regex("""(sk-proj-[A-Za-z0-9_\-]{12,})"""),
        Regex("""(sk-ant-[A-Za-z0-9_\-]{12,})"""),
        Regex("""(sk-or-[A-Za-z0-9_\-]{12,})"""),
        Regex("""(sk-[A-Za-z0-9_\-]{12,})"""),
        Regex("""(AIza[0-9A-Za-z_\-]{20,})"""),
        Regex("""(gh[pousr]_[0-9A-Za-z]{20,})"""),
        Regex("""(github_pat_[0-9A-Za-z_]{20,})"""),
        Regex("""(gsk_[0-9A-Za-z]{16,})"""),
        Regex("""(xox[baprs]-[0-9A-Za-z\-]{10,})"""),
        Regex("""(Bearer\s+[A-Za-z0-9._\-]{12,})""", RegexOption.IGNORE_CASE),
        Regex("""((?:x-api-key|x-goog-api-key)\s*[:=]\s*)[A-Za-z0-9._\-]{8,}""", RegexOption.IGNORE_CASE),
        Regex("""([?&](?:key|api_key|access_token|refresh_token|client_secret)=)[^&\s]+""", RegexOption.IGNORE_CASE),
        Regex("""("(?:access_token|refresh_token|client_secret|api_key|apiKey)"\s*:\s*")[^"]+(")""", RegexOption.IGNORE_CASE)
    )

    fun redact(input: String, knownSecrets: Collection<String> = emptyList()): String {
        var result = input
        for (secret in knownSecrets) {
            if (secret.length >= 6) {
                result = result.replace(secret, "[REDACTED]")
            }
        }
        for (pattern in keyPatterns) {
            result = pattern.replace(result) { match ->
                when {
                    match.groupValues.size >= 3 && match.groupValues[2] == "\"" ->
                        "${match.groupValues[1]}[REDACTED]\""
                    match.groupValues.size > 1 && (
                        match.value.contains("=", ignoreCase = true) ||
                            match.value.contains(":", ignoreCase = true)
                        ) -> "${match.groupValues[1]}[REDACTED]"
                    else -> "[REDACTED]"
                }
            }
        }
        return result
    }
}
