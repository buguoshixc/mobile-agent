package com.mobileagent.core.data.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import com.mobileagent.core.model.SecretStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.security.KeyStore
import java.security.UnrecoverableEntryException
import java.security.UnrecoverableKeyException
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal interface SecretStorageBackend {
    fun getString(key: String): String?
    fun putString(key: String, value: String): Boolean
    fun remove(key: String): Boolean
}

internal interface SecretCipherEngine {
    fun encrypt(plainBytes: ByteArray): String
    fun decrypt(encoded: String): ByteArray
    fun resetKey()
    fun isPermanentKeyInvalidation(error: Throwable): Boolean = false
}

/**
 * 基于 Android Keystore（AES-256-GCM）的本地敏感凭据加密存储，用于保护模型 API Key 与 MCP 鉴权 Headers。
 *
 * 真机容错策略：
 * 1. 读取（decrypt）路径仅查找已有密钥，绝不删除或重建 Keystore 别名，避免瞬态锁屏/TEE 异常误删主密钥；
 * 2. 写入（encrypt）路径仅在明确的永久密钥失效异常（KeyPermanentlyInvalidatedException / UnrecoverableKeyException）
 *    时才重置密钥别名并重试一次，瞬态错误安全降级至内存缓存而不破坏其余已存密文；
 * 3. 落盘写入使用同步 `commit()` 校验结果，若 Keystore 或磁盘写入失败则安全降级至仅内存会话缓存，绝不以明文落盘。
 */
class AndroidKeystoreSecretStore internal constructor(
    private val storage: SecretStorageBackend,
    private val cipherEngine: SecretCipherEngine,
) : SecretStore {

    constructor(
        context: Context,
        keyAlias: String = DEFAULT_KEY_ALIAS,
        prefsName: String = DEFAULT_PREFS_NAME,
    ) : this(
        storage = SharedPreferencesSecretStorage(context, prefsName),
        cipherEngine = AndroidKeystoreCipherEngine(keyAlias),
    )

    private val json = Json { encodeDefaults = true }
    private val mapSerializer = MapSerializer(String.serializer(), String.serializer())
    private val memoryFallback = ConcurrentHashMap<String, String>()
    private val cryptoLock = Any()

    @Volatile
    var isDegradedToMemoryOnly: Boolean = false
        private set

    override suspend fun putSecret(key: String, value: String): Unit = withContext(Dispatchers.IO) {
        synchronized(cryptoLock) {
            if (value.isEmpty()) {
                memoryFallback.remove(key)
                runCatching { storage.remove(key) }
                isDegradedToMemoryOnly = memoryFallback.isNotEmpty()
                return@synchronized
            }
            val plainBytes = value.toByteArray(Charsets.UTF_8)
            val encrypted = encryptWithSelfHealingLocked(plainBytes)
            if (encrypted != null) {
                val persisted = runCatching { storage.putString(key, encrypted) }.getOrDefault(false)
                if (persisted) {
                    memoryFallback.remove(key)
                    isDegradedToMemoryOnly = memoryFallback.isNotEmpty()
                    return@synchronized
                }
            }
            // Keystore 或持久化层不可用：安全降级至仅内存缓存，避免明文落盘和崩溃。
            memoryFallback[key] = value
            runCatching { storage.remove(key) }
            isDegradedToMemoryOnly = true
        }
    }

    override suspend fun getSecret(key: String): String? = withContext(Dispatchers.IO) {
        synchronized(cryptoLock) {
            memoryFallback[key]?.let { return@synchronized it }
            val raw = runCatching { storage.getString(key) }.getOrNull() ?: return@synchronized null
            runCatching { cipherEngine.decrypt(raw).toString(Charsets.UTF_8) }.getOrNull()
        }
    }

    override suspend fun removeSecret(key: String): Unit = withContext(Dispatchers.IO) {
        synchronized(cryptoLock) {
            memoryFallback.remove(key)
            runCatching { storage.remove(key) }
            isDegradedToMemoryOnly = memoryFallback.isNotEmpty()
        }
    }

    override suspend fun putHeaders(key: String, headers: Map<String, String>) {
        if (headers.isEmpty()) {
            removeSecret(key)
        } else {
            val encoded = json.encodeToString(mapSerializer, headers)
            putSecret(key, encoded)
        }
    }

    override suspend fun getHeaders(key: String): Map<String, String> {
        val raw = getSecret(key) ?: return emptyMap()
        return runCatching { json.decodeFromString(mapSerializer, raw) }.getOrDefault(emptyMap())
    }

    override suspend fun removeHeaders(key: String) {
        removeSecret(key)
    }

    private fun encryptWithSelfHealingLocked(plainBytes: ByteArray): String? {
        val firstTry = runCatching { cipherEngine.encrypt(plainBytes) }
        if (firstTry.isSuccess) return firstTry.getOrNull()

        val error = firstTry.exceptionOrNull()
        if (error != null && cipherEngine.isPermanentKeyInvalidation(error)) {
            // 仅在明确密钥永久失效/不可恢复时重置别名并重试一次，避免瞬态错误误删主密钥导致所有凭据丢失。
            runCatching { cipherEngine.resetKey() }
            return runCatching { cipherEngine.encrypt(plainBytes) }.getOrNull()
        }
        return null
    }

    private class SharedPreferencesSecretStorage(
        context: Context,
        prefsName: String,
    ) : SecretStorageBackend {
        private val prefs by lazy {
            context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        }

        override fun getString(key: String): String? = prefs.getString(key, null)

        override fun putString(key: String, value: String): Boolean =
            prefs.edit().putString(key, value).commit()

        override fun remove(key: String): Boolean =
            prefs.edit().remove(key).commit()
    }

    private class AndroidKeystoreCipherEngine(
        private val keyAlias: String,
    ) : SecretCipherEngine {

        override fun encrypt(plainBytes: ByteArray): String {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val iv = cipher.iv
            if (iv == null || iv.size !in MIN_IV_BYTES..MAX_IV_BYTES) {
                throw IllegalStateException("Keystore generated invalid GCM IV length: ${iv?.size ?: -1}")
            }
            val cipherBytes = cipher.doFinal(plainBytes)
            val combined = ByteArray(1 + iv.size + cipherBytes.size)
            combined[0] = iv.size.toByte()
            System.arraycopy(iv, 0, combined, 1, iv.size)
            System.arraycopy(cipherBytes, 0, combined, 1 + iv.size, cipherBytes.size)
            return Base64.encodeToString(combined, Base64.NO_WRAP)
        }

        override fun decrypt(encoded: String): ByteArray {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size < 1 + MIN_IV_BYTES + GCM_TAG_BYTES) {
                throw IllegalArgumentException("Corrupted encrypted secret payload")
            }
            val ivLength = combined[0].toInt() and 0xFF
            if (ivLength !in MIN_IV_BYTES..MAX_IV_BYTES || combined.size < 1 + ivLength + GCM_TAG_BYTES) {
                throw IllegalArgumentException("Invalid GCM IV length: $ivLength")
            }
            val iv = combined.copyOfRange(1, 1 + ivLength)
            val cipherBytes = combined.copyOfRange(1 + ivLength, combined.size)
            val key = getExistingKey()
                ?: throw IllegalStateException("Keystore key '$keyAlias' is not available")
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            return cipher.doFinal(cipherBytes)
        }

        override fun resetKey() {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(keyAlias)) {
                keyStore.deleteEntry(keyAlias)
            }
        }

        override fun isPermanentKeyInvalidation(error: Throwable): Boolean {
            var current: Throwable? = error
            var depth = 0
            while (current != null && depth < 8) {
                if (current is KeyPermanentlyInvalidatedException ||
                    current is UnrecoverableKeyException ||
                    current is UnrecoverableEntryException
                ) {
                    return true
                }
                current = current.cause
                depth++
            }
            return false
        }

        private fun getExistingKey(): SecretKey? {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (!keyStore.containsAlias(keyAlias)) return null
            return keyStore.getKey(keyAlias, null) as? SecretKey
        }

        private fun getOrCreateKey(): SecretKey {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(keyAlias)) {
                val existing = keyStore.getKey(keyAlias, null) as? SecretKey
                if (existing != null) return existing
                throw UnrecoverableKeyException("Existing Keystore alias '$keyAlias' returned non-SecretKey")
            }

            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            generator.init(spec)
            return generator.generateKey()
        }
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val DEFAULT_KEY_ALIAS = "mobile_agent_keystore_aes_v1"
        private const val DEFAULT_PREFS_NAME = "mobile_agent_encrypted_secrets"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val GCM_TAG_BYTES = GCM_TAG_BITS / 8
        private const val MIN_IV_BYTES = 12
        private const val MAX_IV_BYTES = 16
    }
}
