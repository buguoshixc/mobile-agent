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
    val isTestingDraft: Boolean = false,
    val draftTestResult: ConnectionTestResult? = null,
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
        setAsDefaultPlanner: Boolean? = null,
        setAsDefaultVision: Boolean? = null,
    ) {
        viewModelScope.launch {
            val existing = existingId?.let { id -> profiles.value.firstOrNull { it.id == id } }
            val resolvedPlanner = setAsDefaultPlanner ?: existing?.isDefaultPlanner ?: false
            val resolvedVision = (setAsDefaultVision ?: existing?.isDefaultVision ?: false) && supportsVision
            val profile = ModelProfile(
                id = existing?.id ?: UUID.randomUUID().toString(),
                name = name.trim().ifBlank { modelId.trim() },
                providerType = providerType,
                baseUrl = baseUrl.trim().ifBlank { providerType.defaultBaseUrl() },
                modelId = modelId.trim(),
                supportsVision = supportsVision,
                maxContextTokens = maxContextTokens.coerceAtLeast(1024),
                isDefaultPlanner = resolvedPlanner,
                isDefaultVision = resolvedVision,
                createdAt = existing?.createdAt ?: System.currentTimeMillis(),
                updatedAt = System.currentTimeMillis(),
            )
            repository.saveProfile(
                profile = profile,
                apiKey = apiKey,
                customHeaders = customHeaders,
            )
            _uiState.update {
                it.copy(
                    draftTestResult = null,
                    message = "已保存模型配置：${profile.name}",
                )
            }
        }
    }

    fun testDraftConnection(
        name: String,
        providerType: ProviderType,
        baseUrl: String,
        modelId: String,
        apiKey: String,
        supportsVision: Boolean,
        maxContextTokens: Int,
        customHeaders: Map<String, String>,
    ) {
        val trimmedModel = modelId.trim()
        val trimmedBaseUrl = baseUrl.trim().ifBlank { providerType.defaultBaseUrl() }
        if (trimmedModel.isEmpty() || trimmedBaseUrl.isEmpty()) {
            _uiState.update {
                it.copy(
                    draftTestResult = ConnectionTestResult(
                        success = false,
                        latencyMs = 0L,
                        message = "请先填写 Base URL 与 Model ID",
                    ),
                )
            }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isTestingDraft = true, draftTestResult = null) }
            val draft = ModelProfile(
                id = "draft-test-${UUID.randomUUID()}",
                name = name.trim().ifBlank { trimmedModel },
                providerType = providerType,
                baseUrl = trimmedBaseUrl,
                modelId = trimmedModel,
                supportsVision = supportsVision,
                maxContextTokens = maxContextTokens.coerceAtLeast(1024),
            )
            val result = llmGateway.testConnection(
                profile = draft,
                apiKey = apiKey.trim(),
                customHeaders = customHeaders,
            )
            _uiState.update {
                it.copy(
                    isTestingDraft = false,
                    draftTestResult = result,
                )
            }
        }
    }

    fun clearDraftTestResult() {
        _uiState.update { it.copy(isTestingDraft = false, draftTestResult = null) }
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
