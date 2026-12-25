package com.mobileagent.core.data.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.mobileagent.core.model.SecretStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal interface SecretStorageBackend {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
}

internal interface SecretCipherEngine {
    fun encrypt(plainBytes: ByteArray): String
    fun decrypt(encoded: String): ByteArray
    fun resetKey()
}

/**
 * 基于 Android Keystore（AES-256-GCM）的本地敏感凭据加密存储，用于保护模型 API Key 与 MCP 鉴权 Headers。
 *
 * 真机容错策略：
 * 1. 当 Keystore 密钥失效/损坏（如锁屏变更、系统升级或 TEE 异常）导致加密失败时，自动删除损坏别名并重建密钥重试一次；
 * 2. 若底层 Keystore 仍完全不可用，则安全降级至仅内存会话缓存，绝不以明文落盘且不导致启动或保存闪退；
 * 3. 读取到损坏或旧密钥加密的不可解密数据时返回 null，避免启动即崩溃。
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
        if (value.isEmpty()) {
            memoryFallback.remove(key)
            runCatching { storage.remove(key) }
            return@withContext
        }
        val plainBytes = value.toByteArray(Charsets.UTF_8)
        val encrypted = encryptWithSelfHealing(plainBytes)
        if (encrypted != null) {
            memoryFallback.remove(key)
            val persisted = runCatching { storage.putString(key, encrypted) }.isSuccess
            if (persisted) {
                isDegradedToMemoryOnly = false
                return@withContext
            }
        }
        // Keystore 或持久化层不可用：安全降级至仅内存缓存，避免明文落盘和崩溃。
        isDegradedToMemoryOnly = true
        memoryFallback[key] = value
        runCatching { storage.remove(key) }
        Unit
    }

    override suspend fun getSecret(key: String): String? = withContext(Dispatchers.IO) {
        memoryFallback[key]?.let { return@withContext it }
        val raw = runCatching { storage.getString(key) }.getOrNull() ?: return@withContext null
        val decrypted = synchronized(cryptoLock) {
            runCatching { cipherEngine.decrypt(raw).toString(Charsets.UTF_8) }.getOrNull()
        }
        decrypted
    }

    override suspend fun removeSecret(key: String): Unit = withContext(Dispatchers.IO) {
        memoryFallback.remove(key)
        runCatching { storage.remove(key) }
        Unit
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

    private fun encryptWithSelfHealing(plainBytes: ByteArray): String? = synchronized(cryptoLock) {
        val firstTry = runCatching { cipherEngine.encrypt(plainBytes) }
        if (firstTry.isSuccess) return@synchronized firstTry.getOrNull()

        // 密钥可能因锁屏重置或系统升级失效：重置别名并重试一次。
        runCatching { cipherEngine.resetKey() }
        runCatching { cipherEngine.encrypt(plainBytes) }.getOrNull()
    }

    private class SharedPreferencesSecretStorage(
        context: Context,
        prefsName: String,
    ) : SecretStorageBackend {
        private val prefs = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

        override fun getString(key: String): String? = prefs.getString(key, null)

        override fun putString(key: String, value: String) {
            prefs.edit().putString(key, value).apply()
        }

        override fun remove(key: String) {
            prefs.edit().remove(key).apply()
        }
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
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            return cipher.doFinal(cipherBytes)
        }

        override fun resetKey() {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(keyAlias)) {
                keyStore.deleteEntry(keyAlias)
            }
        }

        private fun getOrCreateKey(): SecretKey {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = runCatching { keyStore.getKey(keyAlias, null) as? SecretKey }.getOrNull()
            if (existing != null) return existing

            if (runCatching { keyStore.containsAlias(keyAlias) }.getOrDefault(false)) {
                runCatching { keyStore.deleteEntry(keyAlias) }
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
