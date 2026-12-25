package com.mobileagent.core.data.security

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

class AndroidKeystoreSecretStoreTest {

    private class InMemoryStorage : SecretStorageBackend {
        val map = ConcurrentHashMap<String, String>()
        override fun getString(key: String): String? = map[key]
        override fun putString(key: String, value: String) {
            map[key] = value
        }

        override fun remove(key: String) {
            map.remove(key)
        }
    }

    private class ScriptedCipherEngine(
        var failEncryptRemaining: Int = 0,
        var failDecrypt: Boolean = false,
    ) : SecretCipherEngine {
        var resetCount = 0

        override fun encrypt(plainBytes: ByteArray): String {
            if (failEncryptRemaining > 0) {
                failEncryptRemaining--
                throw IllegalStateException("KeyPermanentlyInvalidatedException simulated")
            }
            return "enc:" + Base64.getEncoder().encodeToString(plainBytes)
        }

        override fun decrypt(encoded: String): ByteArray {
            if (failDecrypt || !encoded.startsWith("enc:")) {
                throw IllegalStateException("AEADBadTagException simulated")
            }
            return Base64.getDecoder().decode(encoded.removePrefix("enc:"))
        }

        override fun resetKey() {
            resetCount++
        }
    }

    @Test
    fun selfHealsKeystoreInvalidationByResettingKeyAndRetryingEncrypt() = runTest {
        val storage = InMemoryStorage()
        val cipher = ScriptedCipherEngine(failEncryptRemaining = 1)
        val store = AndroidKeystoreSecretStore(storage, cipher)

        store.putSecret("api_key", "sk-live-secret")

        assertEquals(1, cipher.resetCount)
        assertFalse(store.isDegradedToMemoryOnly)
        assertTrue(storage.map["api_key"].orEmpty().startsWith("enc:"))
        assertEquals("sk-live-secret", store.getSecret("api_key"))
    }

    @Test
    fun degradesSafelyToMemoryOnlyWithoutWritingPlaintextWhenKeystoreBroken() = runTest {
        val storage = InMemoryStorage()
        storage.putString("api_key", "stale-broken-blob")
        val cipher = ScriptedCipherEngine(failEncryptRemaining = 10)
        val store = AndroidKeystoreSecretStore(storage, cipher)

        store.putSecret("api_key", "sk-sensitive-123")

        assertEquals(1, cipher.resetCount)
        assertTrue(store.isDegradedToMemoryOnly)
        assertNull("plaintext must never be persisted to storage", storage.getString("api_key"))
        assertEquals("sk-sensitive-123", store.getSecret("api_key"))

        store.putHeaders("mcp_hdr", mapOf("Authorization" to "Bearer tok"))
        assertEquals(mapOf("Authorization" to "Bearer tok"), store.getHeaders("mcp_hdr"))
        assertNull(storage.getString("mcp_hdr"))

        store.removeSecret("api_key")
        assertNull(store.getSecret("api_key"))
    }

    @Test
    fun corruptedDiskPayloadReturnsNullInsteadOfCrashingOnStartup() = runTest {
        val storage = InMemoryStorage()
        storage.putString("broken_key", "not-valid-ciphertext")
        val cipher = ScriptedCipherEngine(failDecrypt = true)
        val store = AndroidKeystoreSecretStore(storage, cipher)

        assertNull(store.getSecret("broken_key"))
        assertEquals(emptyMap<String, String>(), store.getHeaders("broken_key"))
    }

    @Test
    fun recoversFromDegradedModeOnceKeystoreBecomesHealthyAgain() = runTest {
        val storage = InMemoryStorage()
        val cipher = ScriptedCipherEngine(failEncryptRemaining = 2)
        val store = AndroidKeystoreSecretStore(storage, cipher)

        store.putSecret("k1", "v1")
        assertTrue(store.isDegradedToMemoryOnly)
        assertEquals("v1", store.getSecret("k1"))

        // Keystore is healthy on next save
        store.putSecret("k1", "v2")
        assertFalse(store.isDegradedToMemoryOnly)
        assertTrue(storage.map["k1"].orEmpty().startsWith("enc:"))
        assertEquals("v2", store.getSecret("k1"))
    }
}
