package com.mobileagent.app.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mobileagent.app.runtime.AgentExecutionCoordinator
import com.mobileagent.core.data.repository.ChatRepository
import com.mobileagent.core.data.repository.ModelProfileRepository
import com.mobileagent.core.model.AgentState
import com.mobileagent.core.model.ApprovalRequest
import com.mobileagent.core.model.ChatMessage
import com.mobileagent.core.model.ChatSession
import com.mobileagent.core.model.ExecutionStep
import com.mobileagent.core.model.ModelProfile
import com.mobileagent.core.model.TakeoverRequest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    val liveSteps: List<ExecutionStep> = emptyList(),
    val activeRunId: String? = null,
    val errorBanner: String? = null,
    val mcpWarnings: List<String> = emptyList(),
    val isPaused: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModel(
    private val chatRepository: ChatRepository,
    private val modelProfileRepository: ModelProfileRepository,
    private val coordinator: AgentExecutionCoordinator,
) : ViewModel() {

    val sessions: StateFlow<List<ChatSession>> = chatRepository.observeSessions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val modelProfiles: StateFlow<List<ModelProfile>> = modelProfileRepository.observeProfiles()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val pendingApproval: StateFlow<ApprovalRequest?> = coordinator.runtimeState
        .map { it.pendingApproval }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val pendingTakeover: StateFlow<TakeoverRequest?> = coordinator.runtimeState
        .map { it.pendingTakeover }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _activeSessionId = MutableStateFlow<String?>(null)
    val activeSessionId: StateFlow<String?> = _activeSessionId.asStateFlow()

    val messages: StateFlow<List<ChatMessage>> = _activeSessionId
        .flatMapLatest { sid ->
            if (sid == null) flowOf(emptyList()) else chatRepository.observeMessages(sid)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val runUiState: StateFlow<ChatRunUiState> = coordinator.runtimeState
        .map { runtime ->
            ChatRunUiState(
                isRunning = runtime.isRunning,
                agentState = runtime.agentState,
                statusMessage = runtime.statusMessage,
                streamingText = runtime.streamingText,
                liveSteps = runtime.liveSteps,
                activeRunId = runtime.activeRunId,
                errorBanner = runtime.errorBanner,
                mcpWarnings = runtime.mcpWarnings,
                isPaused = runtime.isPaused,
            )
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ChatRunUiState())

    init {
        viewModelScope.launch {
            sessions.collect { list ->
                val current = _activeSessionId.value
                if (current == null && list.isNotEmpty()) {
                    _activeSessionId.value = list.first().id
                } else if (current != null && list.none { it.id == current }) {
                    _activeSessionId.value = list.firstOrNull()?.id
                }
            }
        }
        viewModelScope.launch {
            coordinator.runtimeState.collect { runtime ->
                if (runtime.isRunning) {
                    val sid = runtime.activeSessionId
                    if (sid != null && _activeSessionId.value != sid) {
                        _activeSessionId.value = sid
                    }
                }
            }
        }
    }

    fun selectSession(sessionId: String) {
        if (coordinator.runtimeState.value.isRunning) return
        _activeSessionId.value = sessionId
        coordinator.clearLiveStepsForSessionSwitch()
        coordinator.dismissError()
    }

    fun createNewSession() {
        if (coordinator.runtimeState.value.isRunning) return
        viewModelScope.launch {
            val created = chatRepository.createSession()
            _activeSessionId.value = created.id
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

    fun sendMessage(rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty() || coordinator.runtimeState.value.isRunning) return
        coordinator.startRun(
            sessionId = _activeSessionId.value,
            rawText = text,
            onSessionResolved = { resolvedSessionId ->
                _activeSessionId.value = resolvedSessionId
            },
        )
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
}
