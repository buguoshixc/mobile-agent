package com.mobileagent.core.data.repository

import android.content.Context
import com.mobileagent.core.model.SecretKeys
import com.mobileagent.core.model.SecretStore
import com.mobileagent.core.model.VoiceSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

class VoiceSettingsRepository(
    context: Context,
    private val secretStore: SecretStore,
) {
    private val appContext = context.applicationContext
    private val prefs by lazy {
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }
    private val saveMutex = Mutex()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val _settings: MutableStateFlow<VoiceSettings> by lazy {
        MutableStateFlow(loadSettings())
    }
    val settings: StateFlow<VoiceSettings>
        get() = _settings.asStateFlow()

    fun getSettings(): VoiceSettings = _settings.value

    suspend fun saveSettings(settings: VoiceSettings, apiKey: String? = null) = saveMutex.withLock {
        val encoded = json.encodeToString(VoiceSettings.serializer(), settings)
        withContext(Dispatchers.IO) {
            prefs.edit()
                .putString(KEY_SETTINGS, encoded)
                .commit()
        }
        _settings.value = settings
        if (apiKey != null) {
            val trimmed = apiKey.trim()
            if (trimmed.isEmpty()) {
                secretStore.removeSecret(SecretKeys.voiceAsrApiKey())
            } else {
                secretStore.putSecret(SecretKeys.voiceAsrApiKey(), trimmed)
            }
        }
    }

    suspend fun getApiKey(): String = secretStore.getSecret(SecretKeys.voiceAsrApiKey()).orEmpty()

    private fun loadSettings(): VoiceSettings {
        val raw = prefs.getString(KEY_SETTINGS, null) ?: return VoiceSettings()
        return runCatching {
            json.decodeFromString(VoiceSettings.serializer(), raw)
        }.getOrDefault(VoiceSettings())
    }

    private companion object {
        const val PREFS_NAME = "mobile_agent_voice_settings"
        const val KEY_SETTINGS = "voice_settings"
    }
}
