package com.mobileagent.core.data.repository

import android.content.Context
import com.mobileagent.core.model.PhoneMcpBindMode
import com.mobileagent.core.model.PhoneMcpServerConfig
import com.mobileagent.core.model.SecretStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Stores non-sensitive Phone MCP Server configuration in SharedPreferences (default OFF) and
 * persists the random LAN Bearer Token encrypted in Android Keystore via [SecretStore].
 */
class PhoneMcpServerRepository(
    context: Context,
    private val secretStore: SecretStore,
) {
    private val appContext = context.applicationContext
    private val prefs by lazy {
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }
    private val tokenMutex = Mutex()

    private val _config: MutableStateFlow<PhoneMcpServerConfig> by lazy {
        MutableStateFlow(loadConfig())
    }
    val config: StateFlow<PhoneMcpServerConfig>
        get() = _config.asStateFlow()

    @Synchronized
    fun updateConfig(update: (PhoneMcpServerConfig) -> PhoneMcpServerConfig): PhoneMcpServerConfig {
        val next = normalizeConfig(update(_config.value))
        prefs.edit()
            .putBoolean(KEY_ENABLED, next.enabled)
            .putInt(KEY_PORT, next.port)
            .putBoolean(KEY_MDNS_ENABLED, next.mdnsEnabled)
            .putBoolean(KEY_USE_VIRTUAL_DISPLAY, next.useVirtualDisplay)
            .putString(KEY_SERVICE_NAME, next.serviceName)
            .putString(KEY_BIND_MODE, next.bindMode.name)
            .apply()
        _config.value = next
        return next
    }

    suspend fun getOrCreateBearerToken(generator: () -> String): String = tokenMutex.withLock {
        val existing = secretStore.getSecret(SECRET_KEY_BEARER_TOKEN)?.trim()
        if (!existing.isNullOrEmpty()) return@withLock existing
        val created = generator()
        secretStore.putSecret(SECRET_KEY_BEARER_TOKEN, created)
        created
    }

    suspend fun regenerateBearerToken(generator: () -> String): String = tokenMutex.withLock {
        val fresh = generator()
        secretStore.putSecret(SECRET_KEY_BEARER_TOKEN, fresh)
        fresh
    }

    private fun loadConfig(): PhoneMcpServerConfig {
        val rawBindMode = prefs.getString(KEY_BIND_MODE, PhoneMcpBindMode.LAN_IPV4.name)
        val bindMode = runCatching { PhoneMcpBindMode.valueOf(rawBindMode.orEmpty()) }
            .getOrDefault(PhoneMcpBindMode.LAN_IPV4)
        return normalizeConfig(
            PhoneMcpServerConfig(
                enabled = prefs.getBoolean(KEY_ENABLED, false),
                port = prefs.getInt(KEY_PORT, PhoneMcpServerConfig.DEFAULT_PORT),
                mdnsEnabled = prefs.getBoolean(KEY_MDNS_ENABLED, false),
                useVirtualDisplay = prefs.getBoolean(KEY_USE_VIRTUAL_DISPLAY, false),
                serviceName = prefs.getString(KEY_SERVICE_NAME, PhoneMcpServerConfig.DEFAULT_SERVICE_NAME)
                    ?: PhoneMcpServerConfig.DEFAULT_SERVICE_NAME,
                bindMode = bindMode,
            ),
        )
    }

    private fun normalizeConfig(config: PhoneMcpServerConfig): PhoneMcpServerConfig = config.copy(
        port = config.port.coerceIn(PhoneMcpServerConfig.MIN_PORT, PhoneMcpServerConfig.MAX_PORT),
        serviceName = config.serviceName.trim().ifEmpty { PhoneMcpServerConfig.DEFAULT_SERVICE_NAME },
    )

    companion object {
        private const val PREFS_NAME = "mobile_agent_phone_mcp_server_prefs"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_PORT = "port"
        private const val KEY_MDNS_ENABLED = "mdnsEnabled"
        private const val KEY_USE_VIRTUAL_DISPLAY = "useVirtualDisplay"
        private const val KEY_SERVICE_NAME = "serviceName"
        private const val KEY_BIND_MODE = "bindMode"
        const val SECRET_KEY_BEARER_TOKEN = "phone_mcp_server_bearer_token"
    }
}
