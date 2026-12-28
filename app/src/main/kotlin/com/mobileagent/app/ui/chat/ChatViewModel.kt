package com.mobileagent.app.ui.chat

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mobileagent.app.runtime.AgentExecutionCoordinator
import com.mobileagent.app.voice.VoiceInputCoordinator
import com.mobileagent.core.data.repository.ChatRepository
import com.mobileagent.core.data.repository.McpConfigRepository
import com.mobileagent.core.data.repository.ModelProfileRepository
import com.mobileagent.core.data.repository.OverlayPreferencesRepository
import com.mobileagent.core.data.repository.SkillRepository
import com.mobileagent.core.model.AgentState
import com.mobileagent.core.model.ApprovalRequest
import com.mobileagent.core.model.ChatMessage
import com.mobileagent.core.model.ChatSession
import com.mobileagent.core.model.ExecutionStep
import com.mobileagent.core.model.McpServerConfig
import com.mobileagent.core.model.ModelProfile
import com.mobileagent.core.model.PhoneMcpServerStatus
import com.mobileagent.core.model.SkillDefinition
import com.mobileagent.core.model.TakeoverRequest
import com.mobileagent.core.model.VirtualDisplaySessionState
import com.mobileagent.core.model.VoiceState
import kotlinx.coroutines.Job
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ChatRunUiState(
    val isRunning: Boolean = false,
    val agentState: AgentState = AgentState.IDLE,
    val statusMessage: String = "",
    val streamingText: String = "",
    val streamingReasoning: String = "",
    val liveSteps: List<ExecutionStep> = emptyList(),
    val activeRunId: String? = null,
    val errorBanner: String? = null,
    val mcpWarnings: List<String> = emptyList(),
    val isPaused: Boolean = false,
    val displaySession: VirtualDisplaySessionState = VirtualDisplaySessionState(),
    val phoneMcpStatus: PhoneMcpServerStatus = PhoneMcpServerStatus(),
    val activeMacroName: String? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModel(
    private val savedStateHandle: SavedStateHandle,
    private val chatRepository: ChatRepository,
    private val modelProfileRepository: ModelProfileRepository,
    private val coordinator: AgentExecutionCoordinator,
    private val mcpConfigRepository: McpConfigRepository,
    private val overlayPreferencesRepository: OverlayPreferencesRepository,
    private val voiceInputEngine: VoiceInputCoordinator,
    private val skillRepository: SkillRepository,
) : ViewModel() {

    val sessions: StateFlow<List<ChatSession>> = chatRepository.observeSessions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val modelProfiles: StateFlow<List<ModelProfile>> = modelProfileRepository.observeProfiles()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val enabledMcpServers: StateFlow<List<McpServerConfig>> = mcpConfigRepository.observeServers()
        .map { servers -> servers.filter { it.enabled } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val macroSkills: StateFlow<List<SkillDefinition>> = skillRepository.observeAll()
        .map { skills -> skills.filter { it.enabled && it.hasMacro } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val selectedMcpServerIds: StateFlow<Set<String>?> =
        overlayPreferencesRepository.selectedMcpServerIds

    val floatingBallEnabled: StateFlow<Boolean> = overlayPreferencesRepository.floatingBallEnabled

    private val _voiceState = MutableStateFlow<VoiceState>(VoiceState.Idle)
    val voiceState: StateFlow<VoiceState> = _voiceState.asStateFlow()

    private var voiceJob: Job? = null
    private var voiceGeneration = 0L

    val pendingApproval: StateFlow<ApprovalRequest?> = coordinator.runtimeState
        .map { it.pendingApproval }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val pendingTakeover: StateFlow<TakeoverRequest?> = coordinator.runtimeState
        .map { it.pendingTakeover }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _activeSessionId = MutableStateFlow<String?>(savedStateHandle[KEY_ACTIVE_SESSION_ID])
    val activeSessionId: StateFlow<String?> = _activeSessionId.asStateFlow()

    val messages: StateFlow<List<ChatMessage>> = _activeSessionId
        .flatMapLatest { sid ->
            if (sid == null) flowOf(emptyList()) else chatRepository.observeMessages(sid)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val runUiState: StateFlow<ChatRunUiState> = combine(
        coordinator.runtimeState,
        coordinator.streamingText,
        coordinator.streamingReasoning,
    ) { runtime, streamingText, streamingReasoning ->
        ChatRunUiState(
            isRunning = runtime.isRunning,
            agentState = runtime.agentState,
            statusMessage = runtime.statusMessage,
            streamingText = streamingText,
            streamingReasoning = streamingReasoning,
            liveSteps = runtime.liveSteps,
            activeRunId = runtime.activeRunId,
            errorBanner = runtime.errorBanner,
            mcpWarnings = runtime.mcpWarnings,
            isPaused = runtime.isPaused,
            displaySession = runtime.displaySession,
            phoneMcpStatus = runtime.phoneMcpStatus,
            activeMacroName = runtime.activeMacroName,
        )
    }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ChatRunUiState())

    private fun updateActiveSessionId(sessionId: String?) {
        _activeSessionId.value = sessionId
        savedStateHandle[KEY_ACTIVE_SESSION_ID] = sessionId
    }

    init {
        viewModelScope.launch {
            sessions.collect { list ->
                val current = _activeSessionId.value
                if (current == null && list.isNotEmpty()) {
                    updateActiveSessionId(list.first().id)
                } else if (current != null && list.none { it.id == current }) {
                    updateActiveSessionId(list.firstOrNull()?.id)
                }
            }
        }
        viewModelScope.launch {
            coordinator.runtimeState.collect { runtime ->
                if (runtime.isRunning) {
                    val sid = runtime.activeSessionId
                    if (sid != null && _activeSessionId.value != sid) {
                        updateActiveSessionId(sid)
                    }
                }
            }
        }
    }

    fun selectSession(sessionId: String) {
        if (coordinator.runtimeState.value.isRunning) return
        updateActiveSessionId(sessionId)
        coordinator.clearLiveStepsForSessionSwitch()
        coordinator.dismissError()
    }

    fun createNewSession() {
        if (coordinator.runtimeState.value.isRunning) return
        viewModelScope.launch {
            val created = chatRepository.createSession()
            updateActiveSessionId(created.id)
            coordinator.clearLiveStepsForSessionSwitch()
            coordinator.dismissError()
        }
    }

    fun renameSession(sessionId: String, title: String) {
        viewModelScope.launch {
            chatRepository.renameSession(sessionId, title)
        }
    }

    fun deleteSession(sessionId: String) {
        if (coordinator.runtimeState.value.isRunning && _activeSessionId.value == sessionId) {
            stopCurrentRun()
        }
        viewModelScope.launch {
            chatRepository.deleteSession(sessionId)
        }
    }

    fun dismissError() {
        coordinator.dismissError()
    }

    fun sendMessage(rawText: String): Boolean {
        val text = rawText.trim()
        if (text.isEmpty() || coordinator.runtimeState.value.isRunning) return false
        return coordinator.startRun(
            sessionId = _activeSessionId.value,
            rawText = text,
            activeMcpServerIds = selectedMcpServerIds.value,
            onSessionResolved = { resolvedSessionId ->
                updateActiveSessionId(resolvedSessionId)
            },
        )
    }

    fun runMacroSkill(
        skill: SkillDefinition,
        parameterValues: Map<String, String> = emptyMap(),
    ): Boolean {
        if (coordinator.runtimeState.value.isRunning) return false
        return coordinator.startSkillMacro(
            skill = skill,
            sessionId = _activeSessionId.value,
            activeMcpServerIds = selectedMcpServerIds.value,
            parameterValues = parameterValues,
            onSessionResolved = { resolvedSessionId ->
                updateActiveSessionId(resolvedSessionId)
            },
        )
    }

    fun toggleMcpServerSelection(serverId: String) {
        val allIds = enabledMcpServers.value.map { it.id }.toSet()
        val selected = overlayPreferencesRepository.selectedMcpServerIds.value
        val current = if (selected == null) allIds else selected.intersect(allIds)
        val updated = if (serverId in current) current - serverId else current + serverId
        overlayPreferencesRepository.setSelectedMcpServerIds(if (updated == allIds) null else updated)
    }

    fun selectAllMcpServers() {
        overlayPreferencesRepository.setSelectedMcpServerIds(null)
    }

    fun startVoiceListening() {
        val generation = ++voiceGeneration
        voiceJob?.cancel()
        voiceJob = null
        voiceInputEngine.cancel()
        _voiceState.value = VoiceState.Preparing
        voiceJob = viewModelScope.launch {
            var terminal = false
            try {
                voiceInputEngine.startListening().collect { state ->
                    if (voiceGeneration != generation) return@collect
                    _voiceState.value = state
                    if (state is VoiceState.Final || state is VoiceState.Error) {
                        terminal = true
                    }
                }
            } finally {
                if (voiceGeneration == generation) {
                    if (!terminal && _voiceState.value.isActiveCapture()) {
                        _voiceState.value = VoiceState.Idle
                    }
                    voiceJob = null
                }
            }
        }
    }

    fun stopVoiceListening() {
        viewModelScope.launch {
            runCatching { voiceInputEngine.stopListening() }
        }
    }

    fun cancelVoiceListening() {
        voiceGeneration++
        voiceJob?.cancel()
        voiceJob = null
        voiceInputEngine.cancel()
        _voiceState.value = VoiceState.Idle
    }

    fun clearVoiceState() {
        if (_voiceState.value.isActiveCapture()) return
        _voiceState.value = VoiceState.Idle
    }

    fun togglePause() {
        coordinator.togglePause()
    }

    fun stopCurrentRun() {
        coordinator.emergencyStop()
    }

    fun respondApproval(approved: Boolean, reason: String? = null) {
        coordinator.respondApproval(approved = approved, reason = reason)
    }

    fun respondTakeover(resumed: Boolean, userNote: String? = null) {
        coordinator.respondTakeover(resumed = resumed, userNote = userNote)
    }

    fun bringTargetAppToMainScreen() {
        coordinator.bringTargetAppToMainScreen()
    }

    private companion object {
        const val KEY_ACTIVE_SESSION_ID = "active_session_id"
    }
}

private fun VoiceState.isActiveCapture(): Boolean =
    this is VoiceState.Preparing ||
        this is VoiceState.Recording ||
        this is VoiceState.Partial ||
        this is VoiceState.Transcribing
