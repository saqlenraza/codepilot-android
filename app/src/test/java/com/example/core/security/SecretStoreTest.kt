package com.example.core.security

import com.example.ai.ApiKeyPoolManager
import com.example.ai.ProviderType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class SecretStoreTest {

    private class InMemoryRawStorage : SecretStore.RawSecretStorage {
        val map = LinkedHashMap<String, String>()
        override fun getString(key: String): String? = map[key]
        override fun putString(key: String, value: String) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
        override fun clear() { map.clear() }
        override fun getAllStrings(): Map<String, String> = LinkedHashMap(map)
    }

    private class SoftwareAes256KeyProvider : SecretStore.SecretKeyProvider {
        private var currentKey: SecretKey? = null

        override fun getExistingKey(): SecretKey? = currentKey

        override fun getOrCreateKey(): SecretKey {
            currentKey?.let { return it }
            return generate().also { currentKey = it }
        }

        override fun recreateKey(): SecretKey {
            return generate().also { currentKey = it }
        }

        fun simulateKeystoreReset() {
            currentKey = generate()
        }

        private fun generate(): SecretKey {
            val kg = KeyGenerator.getInstance("AES")
            kg.init(256)
            return kg.generateKey()
        }
    }

    @Test
    fun encryptsWithAes256GcmRandomIv_andPersistsAcrossReopen() {
        val storage = InMemoryRawStorage()
        val keyProvider = SoftwareAes256KeyProvider()

        val secret = "sk-proj-TestSecretKeyValue1234567890"
        val store1 = SecretStore(storage, keyProvider)
        store1.put("key_provider_openai", secret)

        val stored1 = storage.getString("key_provider_openai")!!
        assertTrue("Ciphertext must use v2 prefix", stored1.startsWith(SecretStore.V2_PREFIX))
        assertFalse("Plaintext must never appear in stored value", stored1.contains(secret))

        // Encrypting the same secret again must produce a different IV & ciphertext
        store1.put("key_provider_openai_dup", secret)
        val stored2 = storage.getString("key_provider_openai_dup")!!
        assertNotEquals("Each encryption must use a fresh random IV", stored1, stored2)

        // Simulate app restart (new SecretStore & KeystoreVault instances reading same disk storage)
        val store2 = SecretStore(storage, keyProvider)
        val vault2 = KeystoreVault(store2)
        assertEquals(secret, vault2.getSecret("key_provider_openai"))
        assertTrue(vault2.hasSecret("key_provider_openai"))

        val masked = vault2.maskedPreview("key_provider_openai")
        assertFalse("Masked preview must not leak full secret", masked.contains("TestSecretKeyValue"))
        assertTrue(masked.startsWith("sk-p") && masked.endsWith("7890"))
    }

    @Test
    fun migratesPlaintextAndLegacyV1_andWipesPlaintextFromDisk() {
        val storage = InMemoryRawStorage()
        val keyProvider = SoftwareAes256KeyProvider()

        val plainApiKey = "AIzaSyOldPlaintextKey9876543210"
        val plainGitHubPat = "ghp_OldPlaintextToken1234567890abcdef"
        val plainOAuthPayload = """{"access_token":"tok_abc123","client_secret":"cs_xyz987"}"""

        // Seed old plaintext entries
        storage.putString("key_provider_gemini", plainApiKey)
        storage.putString("git_github_pat", plainGitHubPat)
        storage.putString("mcp_oauth_srv1", plainOAuthPayload)

        // Seed a legacy v1 ("<ivB64>:<ctB64>") encrypted entry
        val legacyKey = keyProvider.getOrCreateKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, legacyKey)
        val legacyPlain = "sk-ant-LegacyV1Secret9999"
        val legacyCt = cipher.doFinal(legacyPlain.toByteArray(Charsets.UTF_8))
        val legacyV1Encoded = SecretStore.encodeBase64(cipher.iv) + ":" + SecretStore.encodeBase64(legacyCt)
        storage.putString("key_provider_anthropic", legacyV1Encoded)

        val store = SecretStore(storage, keyProvider)
        val report = store.migrateAllEntries()

        assertEquals(3, report.migratedPlaintextCount)
        assertEquals(1, report.migratedLegacyCiphertextCount)
        assertTrue(report.failedAliases.isEmpty())

        // All secrets must still decrypt cleanly after migration
        assertEquals(plainApiKey, store.getOrNull("key_provider_gemini"))
        assertEquals(plainGitHubPat, store.getOrNull("git_github_pat"))
        assertEquals(plainOAuthPayload, store.getOrNull("mcp_oauth_srv1"))
        assertEquals(legacyPlain, store.getOrNull("key_provider_anthropic"))

        // Plaintext must be completely gone from every raw entry in storage
        val allRaw = storage.getAllStrings().values.joinToString("\n")
        assertFalse(allRaw.contains(plainApiKey))
        assertFalse(allRaw.contains(plainGitHubPat))
        assertFalse(allRaw.contains("tok_abc123"))
        assertFalse(allRaw.contains("cs_xyz987"))
        assertFalse(allRaw.contains(legacyPlain))
        assertTrue(storage.getAllStrings().values.all { it.startsWith(SecretStore.V2_PREFIX) })
    }

    @Test
    fun handlesKeystoreResetGracefullyWithoutCrashing_andRecoversOnReSave() {
        val storage = InMemoryRawStorage()
        val keyProvider = SoftwareAes256KeyProvider()
        val store = SecretStore(storage, keyProvider)
        val vault = KeystoreVault(store)
        val keyAlias = "key_provider_openai"

        vault.storeSecret(keyAlias, "sk-before-reset-1234567890")
        assertTrue(vault.hasSecret(keyAlias))

        // Simulate Android Keystore reset (master key invalidated/replaced)
        keyProvider.simulateKeystoreReset()

        val storeAfterReset = SecretStore(storage, keyProvider)
        val vaultAfterReset = KeystoreVault(storeAfterReset)

        val migration = storeAfterReset.migrateAllEntries()
        assertTrue("Failed aliases should be reported", keyAlias in migration.failedAliases)

        val readResult = storeAfterReset.read(keyAlias)
        assertTrue(readResult is SecretReadResult.DecryptionFailed)
        val failed = readResult as SecretReadResult.DecryptionFailed
        assertTrue(
            "Error message must ask user to re-enter API key",
            failed.reason.contains("please re-enter your API key", ignoreCase = true)
        )
        assertNull(vaultAfterReset.getSecret(keyAlias))
        assertTrue(vaultAfterReset.hasDecryptionError(keyAlias))
        assertEquals("Keystore reset — please re-enter key", vaultAfterReset.maskedPreview(keyAlias))

        // User re-enters a new API key -> recovers cleanly and clears error state
        vaultAfterReset.storeSecret(keyAlias, "sk-after-reset-abcdefghij")
        assertTrue(vaultAfterReset.hasSecret(keyAlias))
        assertFalse(vaultAfterReset.hasDecryptionError(keyAlias))
        assertEquals("sk-after-reset-abcdefghij", vaultAfterReset.getSecret(keyAlias))
    }

    @Test
    fun transientEncryptionFailure_neverRecreatesMasterKey_andPreservesExistingSecrets() {
        val storage = InMemoryRawStorage()
        var recreateCalls = 0
        var failNextGetOrCreate = false

        val flakyProvider = object : SecretStore.SecretKeyProvider {
            private val delegate = SoftwareAes256KeyProvider()
            override fun getExistingKey(): SecretKey? = delegate.getExistingKey()
            override fun getOrCreateKey(): SecretKey {
                if (failNextGetOrCreate) {
                    failNextGetOrCreate = false
                    throw IllegalStateException("Transient Keystore IPC error")
                }
                return delegate.getOrCreateKey()
            }

            override fun recreateKey(): SecretKey {
                recreateCalls++
                return delegate.recreateKey()
            }
        }

        val store = SecretStore(storage, flakyProvider)
        store.put("existing_key", "sk-existing-secret-must-survive")
        assertEquals("sk-existing-secret-must-survive", store.getOrNull("existing_key"))

        // Trigger a transient failure on the next encryption attempt
        failNextGetOrCreate = true
        store.put("new_key", "sk-new-secret-after-retry")

        assertEquals("Transient error must never recreate master key", 0, recreateCalls)
        assertEquals("sk-existing-secret-must-survive", store.getOrNull("existing_key"))
        assertEquals("sk-new-secret-after-retry", store.getOrNull("new_key"))
    }

    @Test
    fun secretRedactor_scrubsKnownPatternsAndExplicitValues() {
        val pat = "ghp_1234567890abcdefghijklmnop1234567890"
        val customSecret = "my-super-custom-client-secret-42"
        val rawErr = "Failed pushing with Authorization: Bearer $pat and client_secret=$customSecret"
        val redacted = SecretRedactor.redact(rawErr, listOf(customSecret))

        assertFalse(redacted.contains(pat))
        assertFalse(redacted.contains(customSecret))
        assertTrue(redacted.contains("[REDACTED]"))
    }
}
