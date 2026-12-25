package com.mobileagent.app.ui.models

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mobileagent.core.data.repository.ModelProfileRepository
import com.mobileagent.core.data.repository.VoiceSettingsRepository
import com.mobileagent.core.llm.LlmGateway
import com.mobileagent.core.model.ConnectionTestResult
import com.mobileagent.core.model.ModelProfile
import com.mobileagent.core.model.ProviderType
import com.mobileagent.core.model.VoiceSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

data class ModelsUiState(
    val testingProfileIds: Set<String> = emptySet(),
    val testResults: Map<String, ConnectionTestResult> = emptyMap(),
    val message: String? = null,
)

class ModelsViewModel(
    private val repository: ModelProfileRepository,
    private val llmGateway: LlmGateway,
    private val voiceSettingsRepository: VoiceSettingsRepository,
) : ViewModel() {

    val profiles: StateFlow<List<ModelProfile>> = repository.observeProfiles()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val voiceSettings: StateFlow<VoiceSettings> = voiceSettingsRepository.settings

    private val _uiState = MutableStateFlow(ModelsUiState())
    val uiState: StateFlow<ModelsUiState> = _uiState.asStateFlow()

    fun saveProfile(
        existingId: String?,
        name: String,
        providerType: ProviderType,
        baseUrl: String,
        modelId: String,
        apiKey: String?,
        supportsVision: Boolean,
        maxContextTokens: Int,
        customHeaders: Map<String, String>,
    ) {
        viewModelScope.launch {
            val existing = existingId?.let { id -> profiles.value.firstOrNull { it.id == id } }
            val profile = ModelProfile(
                id = existing?.id ?: UUID.randomUUID().toString(),
                name = name.trim().ifBlank { modelId.trim() },
                providerType = providerType,
                baseUrl = baseUrl.trim().ifBlank { providerType.defaultBaseUrl() },
                modelId = modelId.trim(),
                supportsVision = supportsVision,
                maxContextTokens = maxContextTokens.coerceAtLeast(1024),
                isDefaultPlanner = existing?.isDefaultPlanner ?: false,
                isDefaultVision = existing?.isDefaultVision ?: false,
                createdAt = existing?.createdAt ?: System.currentTimeMillis(),
                updatedAt = System.currentTimeMillis(),
            )
            repository.saveProfile(
                profile = profile,
                apiKey = apiKey,
                customHeaders = customHeaders,
            )
            _uiState.update { it.copy(message = "已保存模型配置：${profile.name}") }
        }
    }

    suspend fun loadSecrets(profileId: String): Pair<String, Map<String, String>> {
        val key = repository.getApiKey(profileId)
        val headers = repository.getCustomHeaders(profileId)
        return key to headers
    }

    suspend fun loadVoiceApiKey(): String = voiceSettingsRepository.getApiKey()

    fun saveVoiceSettings(settings: VoiceSettings, apiKey: String?) {
        viewModelScope.launch {
            voiceSettingsRepository.saveSettings(settings, apiKey = apiKey)
            _uiState.update {
                it.copy(message = "已保存语音识别设置：${settings.engineType.displayName()}")
            }
        }
    }

    fun setDefaultPlanner(profileId: String) {
        viewModelScope.launch {
            repository.setDefaultPlanner(profileId)
            _uiState.update { it.copy(message = "已切换默认规划模型") }
        }
    }

    fun toggleDefaultVision(profile: ModelProfile) {
        viewModelScope.launch {
            if (profile.isDefaultVision) {
                repository.setDefaultVision(null)
                _uiState.update { it.copy(message = "已取消独立视觉模型（恢复单模型模式）") }
            } else if (!profile.supportsVision) {
                _uiState.update { it.copy(message = "该模型未开启视觉能力，请先编辑开启 supportsVision") }
            } else {
                repository.setDefaultVision(profile.id)
                _uiState.update { it.copy(message = "已设「${profile.name}」为视觉模型") }
            }
        }
    }

    fun deleteProfile(profileId: String) {
        viewModelScope.launch {
            repository.deleteProfile(profileId)
            _uiState.update {
                it.copy(
                    testResults = it.testResults - profileId,
                    message = "已删除模型配置",
                )
            }
        }
    }

    fun testProfile(profile: ModelProfile) {
        viewModelScope.launch {
            _uiState.update { it.copy(testingProfileIds = it.testingProfileIds + profile.id) }
            val apiKey = repository.getApiKey(profile.id)
            val headers = repository.getCustomHeaders(profile.id)
            val result = llmGateway.testConnection(profile, apiKey, headers)
            _uiState.update {
                it.copy(
                    testingProfileIds = it.testingProfileIds - profile.id,
                    testResults = it.testResults + (profile.id to result),
                )
            }
        }
    }

    fun clearMessage() {
        _uiState.update { it.copy(message = null) }
    }
}
