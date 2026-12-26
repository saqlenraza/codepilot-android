package com.example.core.security

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

sealed class SecretReadResult {
    data class Found(val value: String) : SecretReadResult()
    data object NotFound : SecretReadResult()
    data class DecryptionFailed(val alias: String, val reason: String) : SecretReadResult()
}

data class SecretMigrationReport(
    val migratedPlaintextCount: Int = 0,
    val migratedLegacyCiphertextCount: Int = 0,
    val alreadyV2Count: Int = 0,
    val failedAliases: List<String> = emptyList()
)

/**
 * Hardware-backed Android Keystore secret store using AES-256-GCM.
 *
 * - Generates a 256-bit AES key inside AndroidKeyStore (key material never leaves the Keystore).
 * - Uses a fresh random 12-byte IV per encryption (enforced by GCM / setRandomizedEncryptionRequired).
 * - Persists only `"v2:" + Base64(IV[12] || ciphertext+authTag)` in private storage.
 * - Transparently migrates legacy plaintext or v1 (`iv:ct`) entries to v2 ciphertext and wipes plaintext.
 * - Never logs secrets and handles Keystore resets gracefully without crashing.
 */
class SecretStore internal constructor(
    private val storage: RawSecretStorage,
    private val keyProvider: SecretKeyProvider
) {

    constructor(context: Context, prefsName: String = DEFAULT_PREFS_NAME) : this(
        storage = SharedPrefsSecretStorage(
            context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        ),
        keyProvider = AndroidKeyStoreKeyProvider(MASTER_KEY_ALIAS)
    )

    private val failedAliases = ConcurrentHashMap.newKeySet<String>()

    fun put(alias: String, plaintext: String) {
        if (plaintext.isBlank()) {
            delete(alias)
            return
        }
        val encoded = encryptWithAutoRecovery(plaintext)
        storage.putString(alias, encoded)
        failedAliases.remove(alias)
    }

    fun read(alias: String): SecretReadResult {
        val raw = storage.getString(alias) ?: return SecretReadResult.NotFound
        if (raw.isEmpty()) return SecretReadResult.NotFound

        if (raw.startsWith(V2_PREFIX)) {
            val decrypted = decryptV2(raw.removePrefix(V2_PREFIX))
            return if (decrypted != null) {
                failedAliases.remove(alias)
                SecretReadResult.Found(decrypted)
            } else {
                failedAliases.add(alias)
                SecretReadResult.DecryptionFailed(
                    alias = alias,
                    reason = KEYSTORE_RESET_MESSAGE
                )
            }
        }

        // Legacy v1 format ("<ivB64>:<ciphertextB64>") from earlier builds
        if (looksLikeLegacyV1(raw)) {
            val decrypted = decryptLegacyV1(raw)
            return if (decrypted != null) {
                // Opportunistically upgrade to v2 single-Base64 format
                runCatching {
                    storage.putString(alias, encryptWithAutoRecovery(decrypted))
                }
                failedAliases.remove(alias)
                SecretReadResult.Found(decrypted)
            } else {
                failedAliases.add(alias)
                SecretReadResult.DecryptionFailed(
                    alias = alias,
                    reason = KEYSTORE_RESET_MESSAGE
                )
            }
        }

        // Legacy unencrypted plaintext value: encrypt immediately and wipe plaintext on disk
        return runCatching {
            val upgraded = encryptWithAutoRecovery(raw)
            storage.putString(alias, upgraded)
            failedAliases.remove(alias)
            SecretReadResult.Found(raw)
        }.getOrElse {
            failedAliases.add(alias)
            SecretReadResult.DecryptionFailed(alias, KEYSTORE_RESET_MESSAGE)
        }
    }

    fun getOrNull(alias: String): String? = (read(alias) as? SecretReadResult.Found)?.value

    fun hasReadableSecret(alias: String): Boolean = read(alias) is SecretReadResult.Found

    fun hasRawEntry(alias: String): Boolean = !storage.getString(alias).isNullOrBlank()

    fun hasDecryptionError(alias: String): Boolean {
        if (alias in failedAliases) return true
        return read(alias) is SecretReadResult.DecryptionFailed
    }

    fun failedDecryptionAliases(): Set<String> = failedAliases.toSet()

    fun delete(alias: String) {
        storage.remove(alias)
        failedAliases.remove(alias)
    }

    fun clearAll() {
        storage.clear()
        failedAliases.clear()
    }

    /**
     * One-time startup migration over all entries in the secret store:
     * - Plaintext values -> encrypted to `v2:` ciphertext and plaintext wiped on disk.
     * - Legacy `v1` (`iv:ct`) values -> re-encrypted to `v2:` ciphertext.
     * - Unreadable entries (after Keystore reset) -> recorded in [failedAliases] without crashing.
     */
    fun migrateAllEntries(): SecretMigrationReport {
        val all = storage.getAllStrings()
        var plaintextMigrated = 0
        var legacyV1Migrated = 0
        var alreadyV2 = 0
        val failed = mutableListOf<String>()

        for ((alias, raw) in all) {
            if (alias == MIGRATION_MARKER_KEY || raw.isEmpty()) continue
            when {
                raw.startsWith(V2_PREFIX) -> {
                    if (decryptV2(raw.removePrefix(V2_PREFIX)) != null) {
                        alreadyV2++
                        failedAliases.remove(alias)
                    } else {
                        failedAliases.add(alias)
                        failed.add(alias)
                    }
                }

                looksLikeLegacyV1(raw) -> {
                    val plain = decryptLegacyV1(raw)
                    if (plain != null) {
                        runCatching {
                            storage.putString(alias, encryptWithAutoRecovery(plain))
                            legacyV1Migrated++
                            failedAliases.remove(alias)
                        }.onFailure {
                            failedAliases.add(alias)
                            failed.add(alias)
                        }
                    } else {
                        failedAliases.add(alias)
                        failed.add(alias)
                    }
                }

                else -> {
                    runCatching {
                        storage.putString(alias, encryptWithAutoRecovery(raw))
                        plaintextMigrated++
                        failedAliases.remove(alias)
                    }.onFailure {
                        failedAliases.add(alias)
                        failed.add(alias)
                    }
                }
            }
        }
        return SecretMigrationReport(
            migratedPlaintextCount = plaintextMigrated,
            migratedLegacyCiphertextCount = legacyV1Migrated,
            alreadyV2Count = alreadyV2,
            failedAliases = failed
        )
    }

    private fun encryptWithAutoRecovery(plaintext: String): String {
        return try {
            encryptV2(plaintext, keyProvider.getOrCreateKey())
        } catch (ex: Exception) {
            if (isKeyPermanentlyInvalidated(ex)) {
                // Only recreate the master key when Android Keystore explicitly signals
                // permanent invalidation (e.g. lock-screen or security reset).
                keyProvider.recreateKey()
                encryptV2(plaintext, keyProvider.getOrCreateKey())
            } else {
                // Transient Keystore/cipher glitch: retry once with the existing master key
                // and NEVER delete or rotate it, so previously stored secrets stay readable.
                val existingKey = keyProvider.getExistingKey() ?: throw ex
                encryptV2(plaintext, existingKey)
            }
        }
    }

    private fun isKeyPermanentlyInvalidated(error: Throwable): Boolean {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < 8) {
            if (current is KeyPermanentlyInvalidatedException ||
                current.javaClass.name == "android.security.keystore.KeyPermanentlyInvalidatedException"
            ) {
                return true
            }
            current = current.cause
            depth++
        }
        return false
    }

    private fun encryptV2(plaintext: String, key: SecretKey): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        require(iv != null && iv.size == GCM_IV_LENGTH_BYTES) { "Unexpected GCM IV length" }
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + ciphertext.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(ciphertext, 0, combined, iv.size, ciphertext.size)
        return V2_PREFIX + encodeBase64(combined)
    }

    private fun decryptV2(payloadBase64: String): String? {
        return runCatching {
            val combined = decodeBase64(payloadBase64)
            if (combined.size <= GCM_IV_LENGTH_BYTES + 16) return null
            val iv = combined.copyOfRange(0, GCM_IV_LENGTH_BYTES)
            val ciphertext = combined.copyOfRange(GCM_IV_LENGTH_BYTES, combined.size)
            val key = keyProvider.getExistingKey() ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        }.getOrNull()
    }

    private fun looksLikeLegacyV1(raw: String): Boolean {
        val colon = raw.indexOf(':')
        if (colon <= 0 || raw.indexOf(':', colon + 1) != -1) return false
        val ivPart = raw.substring(0, colon)
        val ctPart = raw.substring(colon + 1)
        if (ivPart.length !in 16..24 || ctPart.length < 24) return false
        val ivBytes = runCatching { decodeBase64(ivPart) }.getOrNull() ?: return false
        val ctBytes = runCatching { decodeBase64(ctPart) }.getOrNull() ?: return false
        return ivBytes.size == GCM_IV_LENGTH_BYTES && ctBytes.size > 16
    }

    private fun decryptLegacyV1(raw: String): String? {
        val parts = raw.split(':')
        if (parts.size != 2) return null
        return runCatching {
            val iv = decodeBase64(parts[0])
            val ciphertext = decodeBase64(parts[1])
            val key = keyProvider.getExistingKey() ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        }.getOrNull()
    }

    interface RawSecretStorage {
        fun getString(key: String): String?
        fun putString(key: String, value: String)
        fun remove(key: String)
        fun clear()
        fun getAllStrings(): Map<String, String>
    }

    interface SecretKeyProvider {
        fun getExistingKey(): SecretKey?
        fun getOrCreateKey(): SecretKey
        fun recreateKey(): SecretKey
    }

    private class SharedPrefsSecretStorage(
        private val prefs: SharedPreferences
    ) : RawSecretStorage {
        override fun getString(key: String): String? = prefs.getString(key, null)

        override fun putString(key: String, value: String) {
            prefs.edit().putString(key, value).commit()
        }

        override fun remove(key: String) {
            prefs.edit().remove(key).commit()
        }

        override fun clear() {
            prefs.edit().clear().commit()
        }

        override fun getAllStrings(): Map<String, String> {
            val result = LinkedHashMap<String, String>()
            for ((k, v) in prefs.all) {
                if (v is String) result[k] = v
            }
            return result
        }
    }

    private class AndroidKeyStoreKeyProvider(
        private val keyAlias: String
    ) : SecretKeyProvider {

        override fun getExistingKey(): SecretKey? {
            return runCatching {
                val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                (ks.getEntry(keyAlias, null) as? KeyStore.SecretKeyEntry)?.secretKey
            }.getOrNull()
        }

        override fun getOrCreateKey(): SecretKey {
            getExistingKey()?.let { return it }
            return generateKey()
        }

        override fun recreateKey(): SecretKey {
            runCatching {
                val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                if (ks.containsAlias(keyAlias)) ks.deleteEntry(keyAlias)
            }
            return generateKey()
        }

        private fun generateKey(): SecretKey {
            val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build()
            keyGenerator.init(spec)
            return keyGenerator.generateKey()
        }
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val MASTER_KEY_ALIAS = "codepilot_master_aes_gcm_v1"
        const val DEFAULT_PREFS_NAME = "codepilot_encrypted_vault"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH_BYTES = 12
        private const val GCM_TAG_LENGTH_BITS = 128
        const val V2_PREFIX = "v2:"
        private const val MIGRATION_MARKER_KEY = "__codepilot_secret_store_v2"
        const val KEYSTORE_RESET_MESSAGE =
            "Stored secret could not be decrypted because Android Keystore was reset. Please re-enter your API key."

        private const val B64_ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

        private val B64_DECODE = IntArray(128) { -1 }.apply {
            for (i in B64_ALPHABET.indices) this[B64_ALPHABET[i].code] = i
        }

        internal fun encodeBase64(bytes: ByteArray): String {
            if (bytes.isEmpty()) return ""
            val sb = StringBuilder(((bytes.size + 2) / 3) * 4)
            var i = 0
            while (i < bytes.size) {
                val b0 = bytes[i].toInt() and 0xFF
                val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else -1
                val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else -1
                sb.append(B64_ALPHABET[b0 ushr 2])
                if (b1 >= 0) {
                    sb.append(B64_ALPHABET[((b0 and 0x03) shl 4) or (b1 ushr 4)])
                    if (b2 >= 0) {
                        sb.append(B64_ALPHABET[((b1 and 0x0F) shl 2) or (b2 ushr 6)])
                        sb.append(B64_ALPHABET[b2 and 0x3F])
                    } else {
                        sb.append(B64_ALPHABET[(b1 and 0x0F) shl 2])
                        sb.append('=')
                    }
                } else {
                    sb.append(B64_ALPHABET[(b0 and 0x03) shl 4])
                    sb.append("==")
                }
                i += 3
            }
            return sb.toString()
        }

        internal fun decodeBase64(input: String): ByteArray {
            val clean = input.filterNot { it.isWhitespace() }
            if (clean.isEmpty() || clean.length % 4 != 0) {
                throw IllegalArgumentException("Invalid Base64 length")
            }
            val out = ByteArray((clean.length / 4) * 3)
            var outIdx = 0
            var i = 0
            while (i < clean.length) {
                val c0 = decodeChar(clean[i])
                val c1 = decodeChar(clean[i + 1])
                val c2 = if (clean[i + 2] == '=') -2 else decodeChar(clean[i + 2])
                val c3 = if (clean[i + 3] == '=') -2 else decodeChar(clean[i + 3])
                if (c0 < 0 || c1 < 0 || c2 == -1 || c3 == -1) {
                    throw IllegalArgumentException("Invalid Base64 character")
                }
                out[outIdx++] = ((c0 shl 2) or (c1 ushr 4)).toByte()
                if (c2 >= 0) {
                    out[outIdx++] = (((c1 and 0x0F) shl 4) or (c2 ushr 2)).toByte()
                    if (c3 >= 0) {
                        out[outIdx++] = (((c2 and 0x03) shl 6) or c3).toByte()
                    }
                }
                i += 4
            }
            return if (outIdx == out.size) out else out.copyOf(outIdx)
        }

        private fun decodeChar(ch: Char): Int {
            val code = ch.code
            return if (code in 0..127) B64_DECODE[code] else -1
        }
    }
}
