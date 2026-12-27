package com.mobileagent.app.ui.models

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mobileagent.core.data.repository.ModelProfileRepository
import com.mobileagent.core.data.repository.VoiceSettingsRepository
import com.mobileagent.core.llm.LlmGateway
import com.mobileagent.core.model.ConnectionTestResult
import com.mobileagent.core.model.EndpointSecurityPolicy
import com.mobileagent.core.model.ModelProfile
import com.mobileagent.core.model.ProviderType
import com.mobileagent.core.model.TraceSanitizer
import com.mobileagent.core.model.VoiceEngineType
import com.mobileagent.core.model.VoiceSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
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

    private var draftTestJob: Job? = null
    private var draftTestGeneration = 0L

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
    ): Boolean {
        val resolvedBaseUrl = baseUrl.trim().ifBlank { providerType.defaultBaseUrl() }
        val urlValidation = EndpointSecurityPolicy.validateEndpointUrl(resolvedBaseUrl)
        if (urlValidation.isFailure) {
            _uiState.update {
                it.copy(
                    message = urlValidation.exceptionOrNull()?.message
                        ?: "Base URL 不合法：外部地址必须使用 https://",
                )
            }
            return false
        }
        val validatedBaseUrl = urlValidation.getOrThrow()
        viewModelScope.launch {
            try {
                val existing = existingId?.let { id -> profiles.value.firstOrNull { it.id == id } }
                val resolvedPlanner = setAsDefaultPlanner ?: existing?.isDefaultPlanner ?: false
                val resolvedVision = (setAsDefaultVision ?: existing?.isDefaultVision ?: false) && supportsVision
                val profile = ModelProfile(
                    id = existing?.id ?: UUID.randomUUID().toString(),
                    name = name.trim().ifBlank { modelId.trim() },
                    providerType = providerType,
                    baseUrl = validatedBaseUrl,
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
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val msg = TraceSanitizer.sanitizeText(e.message ?: e.javaClass.simpleName)
                _uiState.update { it.copy(message = "保存模型配置失败：$msg") }
            }
        }
        return true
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
        val urlValidation = EndpointSecurityPolicy.validateEndpointUrl(trimmedBaseUrl)
        if (urlValidation.isFailure) {
            _uiState.update {
                it.copy(
                    draftTestResult = ConnectionTestResult(
                        success = false,
                        latencyMs = 0L,
                        message = urlValidation.exceptionOrNull()?.message
                            ?: "Base URL 不合法：外部地址必须使用 https://",
                    ),
                )
            }
            return
        }
        val validatedBaseUrl = urlValidation.getOrThrow()

        draftTestJob?.cancel()
        val generation = ++draftTestGeneration
        draftTestJob = viewModelScope.launch {
            _uiState.update { it.copy(isTestingDraft = true, draftTestResult = null) }
            try {
                val draft = ModelProfile(
                    id = "draft-test-${UUID.randomUUID()}",
                    name = name.trim().ifBlank { trimmedModel },
                    providerType = providerType,
                    baseUrl = validatedBaseUrl,
                    modelId = trimmedModel,
                    supportsVision = supportsVision,
                    maxContextTokens = maxContextTokens.coerceAtLeast(1024),
                )
                val result = llmGateway.testConnection(
                    profile = draft,
                    apiKey = apiKey.trim(),
                    customHeaders = customHeaders,
                )
                if (draftTestGeneration == generation) {
                    _uiState.update {
                        it.copy(
                            isTestingDraft = false,
                            draftTestResult = result,
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (draftTestGeneration == generation) {
                    val msg = TraceSanitizer.sanitizeText(e.message ?: e.javaClass.simpleName)
                    _uiState.update {
                        it.copy(
                            isTestingDraft = false,
                            draftTestResult = ConnectionTestResult(
                                success = false,
                                latencyMs = 0L,
                                message = msg,
                            ),
                        )
                    }
                }
            } finally {
                if (draftTestGeneration == generation) {
                    _uiState.update { it.copy(isTestingDraft = false) }
                    draftTestJob = null
                }
            }
        }
    }

    fun clearDraftTestResult() {
        draftTestGeneration++
        draftTestJob?.cancel()
        draftTestJob = null
        _uiState.update { it.copy(isTestingDraft = false, draftTestResult = null) }
    }

    suspend fun loadSecrets(profileId: String): Pair<String, Map<String, String>> {
        val key = repository.getApiKey(profileId)
        val headers = repository.getCustomHeaders(profileId)
        return key to headers
    }

    suspend fun loadVoiceApiKey(): String = voiceSettingsRepository.getApiKey()

    fun saveVoiceSettings(settings: VoiceSettings, apiKey: String?): Boolean {
        if (settings.engineType != VoiceEngineType.SYSTEM_SPEECH_RECOGNIZER) {
            val resolvedUrl = settings.remoteBaseUrl.trim().ifBlank { settings.engineType.defaultBaseUrl() }
            val urlValidation = EndpointSecurityPolicy.validateEndpointUrl(resolvedUrl)
            if (urlValidation.isFailure) {
                _uiState.update {
                    it.copy(
                        message = urlValidation.exceptionOrNull()?.message
                            ?: "远程 ASR Base URL 不合法：外部地址必须使用 https://",
                    )
                }
                return false
            }
        }
        viewModelScope.launch {
            try {
                voiceSettingsRepository.saveSettings(settings, apiKey = apiKey)
                _uiState.update {
                    it.copy(message = "已保存语音识别设置：${settings.engineType.displayName()}")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val msg = TraceSanitizer.sanitizeText(e.message ?: e.javaClass.simpleName)
                _uiState.update { it.copy(message = "保存语音识别设置失败：$msg") }
            }
        }
        return true
    }

    fun setDefaultPlanner(profileId: String) {
        viewModelScope.launch {
            try {
                repository.setDefaultPlanner(profileId)
                _uiState.update { it.copy(message = "已切换默认规划模型") }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val msg = TraceSanitizer.sanitizeText(e.message ?: e.javaClass.simpleName)
                _uiState.update { it.copy(message = "切换规划模型失败：$msg") }
            }
        }
    }

    fun toggleDefaultVision(profile: ModelProfile) {
        viewModelScope.launch {
            try {
                if (profile.isDefaultVision) {
                    repository.setDefaultVision(null)
                    _uiState.update { it.copy(message = "已取消独立视觉模型（恢复单模型模式）") }
                } else if (!profile.supportsVision) {
                    _uiState.update { it.copy(message = "该模型未开启视觉能力，请先编辑开启 supportsVision") }
                } else {
                    repository.setDefaultVision(profile.id)
                    _uiState.update { it.copy(message = "已设「${profile.name}」为视觉模型") }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val msg = TraceSanitizer.sanitizeText(e.message ?: e.javaClass.simpleName)
                _uiState.update { it.copy(message = "切换视觉模型失败：$msg") }
            }
        }
    }

    fun deleteProfile(profileId: String) {
        viewModelScope.launch {
            try {
                repository.deleteProfile(profileId)
                _uiState.update {
                    it.copy(
                        testResults = it.testResults - profileId,
                        message = "已删除模型配置",
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val msg = TraceSanitizer.sanitizeText(e.message ?: e.javaClass.simpleName)
                _uiState.update { it.copy(message = "删除模型配置失败：$msg") }
            }
        }
    }

    fun testProfile(profile: ModelProfile) {
        viewModelScope.launch {
            _uiState.update { it.copy(testingProfileIds = it.testingProfileIds + profile.id) }
            try {
                val apiKey = repository.getApiKey(profile.id)
                val headers = repository.getCustomHeaders(profile.id)
                val result = llmGateway.testConnection(profile, apiKey, headers)
                _uiState.update {
                    it.copy(
                        testResults = it.testResults + (profile.id to result),
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val msg = TraceSanitizer.sanitizeText(e.message ?: e.javaClass.simpleName)
                _uiState.update {
                    it.copy(
                        testResults = it.testResults + (
                            profile.id to ConnectionTestResult(
                                success = false,
                                latencyMs = 0L,
                                message = msg,
                            )
                        ),
                    )
                }
            } finally {
                _uiState.update { it.copy(testingProfileIds = it.testingProfileIds - profile.id) }
            }
        }
    }

    fun clearMessage() {
        _uiState.update { it.copy(message = null) }
    }
}
