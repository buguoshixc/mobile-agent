package com.mobileagent.core.data.security

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.UnrecoverableKeyException
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

class AndroidKeystoreSecretStoreTest {

    private class InMemoryStorage(
        var failPut: Boolean = false,
    ) : SecretStorageBackend {
        val map = ConcurrentHashMap<String, String>()
        override fun getString(key: String): String? = map[key]
        override fun putString(key: String, value: String): Boolean {
            if (failPut) return false
            map[key] = value
            return true
        }

        override fun remove(key: String): Boolean {
            map.remove(key)
            return true
        }
    }

    private class ScriptedCipherEngine(
        var failEncryptRemaining: Int = 0,
        var permanentInvalidation: Boolean = true,
        var failDecrypt: Boolean = false,
    ) : SecretCipherEngine {
        var resetCount = 0

        override fun encrypt(plainBytes: ByteArray): String {
            if (failEncryptRemaining > 0) {
                failEncryptRemaining--
                if (permanentInvalidation) {
                    throw UnrecoverableKeyException("KeyPermanentlyInvalidatedException simulated")
                }
                throw IllegalStateException("Transient Keystore daemon busy")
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

        override fun isPermanentKeyInvalidation(error: Throwable): Boolean =
            error is UnrecoverableKeyException
    }

    @Test
    fun selfHealsPermanentKeystoreInvalidationByResettingKeyAndRetryingEncrypt() = runTest {
        val storage = InMemoryStorage()
        val cipher = ScriptedCipherEngine(failEncryptRemaining = 1, permanentInvalidation = true)
        val store = AndroidKeystoreSecretStore(storage, cipher)

        store.putSecret("api_key", "sk-live-secret")

        assertEquals(1, cipher.resetCount)
        assertFalse(store.isDegradedToMemoryOnly)
        assertTrue(storage.map["api_key"].orEmpty().startsWith("enc:"))
        assertEquals("sk-live-secret", store.getSecret("api_key"))
    }

    @Test
    fun transientEncryptErrorDoesNotResetKeystoreMasterKey() = runTest {
        val storage = InMemoryStorage()
        val cipher = ScriptedCipherEngine(failEncryptRemaining = 1, permanentInvalidation = false)
        val store = AndroidKeystoreSecretStore(storage, cipher)

        store.putSecret("api_key", "sk-transient")

        assertEquals("Transient error must NOT delete Keystore master key", 0, cipher.resetCount)
        assertTrue(store.isDegradedToMemoryOnly)
        assertNull(storage.getString("api_key"))
        assertEquals("sk-transient", store.getSecret("api_key"))
    }

    @Test
    fun degradesSafelyToMemoryOnlyWithoutWritingPlaintextWhenKeystoreBroken() = runTest {
        val storage = InMemoryStorage()
        storage.putString("api_key", "stale-broken-blob")
        val cipher = ScriptedCipherEngine(failEncryptRemaining = 10, permanentInvalidation = true)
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
        // mcp_hdr is still only in memoryFallback, so degraded flag stays true
        assertTrue(store.isDegradedToMemoryOnly)
        store.removeHeaders("mcp_hdr")
        assertFalse(store.isDegradedToMemoryOnly)
    }

    @Test
    fun failedDiskCommitDegradesToMemoryOnly() = runTest {
        val storage = InMemoryStorage(failPut = true)
        val cipher = ScriptedCipherEngine()
        val store = AndroidKeystoreSecretStore(storage, cipher)

        store.putSecret("k1", "v1")
        assertTrue(store.isDegradedToMemoryOnly)
        assertEquals("v1", store.getSecret("k1"))
        assertNull(storage.getString("k1"))
    }

    @Test
    fun corruptedDiskPayloadReturnsNullInsteadOfCrashingOnStartup() = runTest {
        val storage = InMemoryStorage()
        storage.putString("broken_key", "not-valid-ciphertext")
        val cipher = ScriptedCipherEngine(failDecrypt = true)
        val store = AndroidKeystoreSecretStore(storage, cipher)

        assertNull(store.getSecret("broken_key"))
        assertEquals(emptyMap<String, String>(), store.getHeaders("broken_key"))
        assertEquals("Decrypt failure must never reset master key", 0, cipher.resetCount)
    }

    @Test
    fun recoversFromDegradedModeOnceAllMemoryFallbackKeysArePersisted() = runTest {
        val storage = InMemoryStorage()
        val cipher = ScriptedCipherEngine(failEncryptRemaining = 2, permanentInvalidation = true)
        val store = AndroidKeystoreSecretStore(storage, cipher)

        store.putSecret("k1", "v1")
        assertTrue(store.isDegradedToMemoryOnly)
        assertEquals("v1", store.getSecret("k1"))

        // Saving a DIFFERENT key must keep degraded=true while k1 is still memory-only
        store.putSecret("k2", "v2")
        assertTrue(store.isDegradedToMemoryOnly)
        assertTrue(storage.map["k2"].orEmpty().startsWith("enc:"))

        // Persisting k1 clears the last memory-only entry
        store.putSecret("k1", "v1-persisted")
        assertFalse(store.isDegradedToMemoryOnly)
        assertTrue(storage.map["k1"].orEmpty().startsWith("enc:"))
        assertEquals("v1-persisted", store.getSecret("k1"))
    }
}
