package com.mobileagent.app.ui.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mobileagent.app.runtime.McpRuntimeManager
import com.mobileagent.core.agent.AgentOrchestrator
import com.mobileagent.core.agent.AgentRunConfig
import com.mobileagent.core.agent.AgentRunEvent
import com.mobileagent.core.agent.FlowApprovalHandler
import com.mobileagent.core.data.repository.ChatRepository
import com.mobileagent.core.data.repository.MemoryRepository
import com.mobileagent.core.data.repository.ModelProfileRepository
import com.mobileagent.core.model.AgentState
import com.mobileagent.core.model.ApprovalRequest
import com.mobileagent.core.model.ChatMessage
import com.mobileagent.core.model.ChatSession
import com.mobileagent.core.model.ExecutionRun
import com.mobileagent.core.model.ExecutionStep
import com.mobileagent.core.model.LlmMessage
import com.mobileagent.core.model.MessageRole
import com.mobileagent.core.model.ModelProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

data class ChatRunUiState(
    val isRunning: Boolean = false,
    val agentState: AgentState = AgentState.IDLE,
    val statusMessage: String = "",
    val streamingText: String = "",
    val liveSteps: List<ExecutionStep> = emptyList(),
    val activeRunId: String? = null,
    val errorBanner: String? = null,
    val mcpWarnings: List<String> = emptyList(),
)

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModel(
    private val chatRepository: ChatRepository,
    private val modelProfileRepository: ModelProfileRepository,
    private val memoryRepository: MemoryRepository,
    private val mcpRuntimeManager: McpRuntimeManager,
    private val orchestrator: AgentOrchestrator,
    private val approvalHandler: FlowApprovalHandler,
    private val toolRegistry: com.mobileagent.core.agent.ToolRegistry,
) : ViewModel() {

    val sessions: StateFlow<List<ChatSession>> = chatRepository.observeSessions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val modelProfiles: StateFlow<List<ModelProfile>> = modelProfileRepository.observeProfiles()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val pendingApproval: StateFlow<ApprovalRequest?> = approvalHandler.pendingRequest

    private val _activeSessionId = MutableStateFlow<String?>(null)
    val activeSessionId: StateFlow<String?> = _activeSessionId.asStateFlow()

    val messages: StateFlow<List<ChatMessage>> = _activeSessionId
        .flatMapLatest { sid ->
            if (sid == null) flowOf(emptyList()) else chatRepository.observeMessages(sid)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _runUiState = MutableStateFlow(ChatRunUiState())
    val runUiState: StateFlow<ChatRunUiState> = _runUiState.asStateFlow()

    private var activeRunJob: Job? = null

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
    }

    fun selectSession(sessionId: String) {
        if (_runUiState.value.isRunning) return
        _activeSessionId.value = sessionId
        _runUiState.update { it.copy(errorBanner = null, liveSteps = emptyList(), streamingText = "") }
    }

    fun createNewSession() {
        if (_runUiState.value.isRunning) return
        viewModelScope.launch {
            val created = chatRepository.createSession()
            _activeSessionId.value = created.id
            _runUiState.update { ChatRunUiState() }
        }
    }

    fun renameSession(sessionId: String, title: String) {
        viewModelScope.launch {
            chatRepository.renameSession(sessionId, title)
        }
    }

    fun deleteSession(sessionId: String) {
        if (_runUiState.value.isRunning && _activeSessionId.value == sessionId) {
            stopCurrentRun()
        }
        viewModelScope.launch {
            chatRepository.deleteSession(sessionId)
        }
    }

    fun dismissError() {
        _runUiState.update { it.copy(errorBanner = null) }
    }

    fun sendMessage(rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty() || _runUiState.value.isRunning) return

        activeRunJob = viewModelScope.launch {
            val routing = modelProfileRepository.resolveRoutingConfig()
            if (routing == null) {
                _runUiState.update {
                    it.copy(errorBanner = "请先在「模型」页面添加并配置至少一个大模型 API Profile。")
                }
                return@launch
            }

            val sessionId = _activeSessionId.value ?: chatRepository.createSession(
                title = text.take(24),
            ).also { _activeSessionId.value = it.id }.id

            val priorMessages = chatRepository.getMessages(sessionId)
            if (priorMessages.isEmpty()) {
                chatRepository.renameSession(sessionId, text.take(24))
            }

            val runId = UUID.randomUUID().toString()
            val userMsg = ChatMessage(
                id = UUID.randomUUID().toString(),
                sessionId = sessionId,
                role = MessageRole.USER,
                content = text,
                timestamp = System.currentTimeMillis(),
            )
            chatRepository.addMessage(userMsg)

            _runUiState.value = ChatRunUiState(
                isRunning = true,
                agentState = AgentState.PLANNING,
                statusMessage = "正在同步远程 MCP 工具...",
                activeRunId = runId,
            )

            val warnings = mcpRuntimeManager.syncAllEnabledServers()
            val toolCount = toolRegistry.size()
            _runUiState.update {
                it.copy(
                    mcpWarnings = warnings,
                    statusMessage = "已就绪（可用工具 $toolCount 个），开始规划...",
                )
            }

            val initialRun = ExecutionRun(
                id = runId,
                sessionId = sessionId,
                status = AgentState.PLANNING,
                plannerModel = routing.planner.profile.modelId,
                visionModel = routing.vision?.profile?.modelId,
                startedAt = System.currentTimeMillis(),
            )
            chatRepository.upsertRun(initialRun)

            val historyLlm = priorMessages.mapNotNull { msg ->
                when (msg.role) {
                    MessageRole.USER -> LlmMessage.user(msg.content)
                    MessageRole.ASSISTANT -> LlmMessage.assistant(msg.content)
                    else -> null
                }
            }
            val memories = memoryRepository.getEnabledMemories()

            try {
                orchestrator.run(
                    runId = runId,
                    sessionId = sessionId,
                    history = historyLlm,
                    userMessage = LlmMessage.user(text),
                    routing = routing,
                    approvalHandler = approvalHandler,
                    config = AgentRunConfig(maxSteps = 25, memories = memories),
                    onCancelled = { cancelledRun ->
                        chatRepository.upsertRun(cancelledRun)
                    },
                ).collect { event ->
                    when (event) {
                        is AgentRunEvent.StateChanged -> {
                            _runUiState.update {
                                it.copy(
                                    agentState = event.state,
                                    statusMessage = event.statusMessage,
                                    streamingText = if (event.state == AgentState.PLANNING) "" else it.streamingText,
                                )
                            }
                        }

                        is AgentRunEvent.TextDelta -> {
                            _runUiState.update {
                                it.copy(streamingText = it.streamingText + event.delta)
                            }
                        }

                        is AgentRunEvent.StepRecorded -> {
                            chatRepository.recordStep(event.step)
                            _runUiState.update {
                                it.copy(liveSteps = it.liveSteps + event.step)
                            }
                        }

                        is AgentRunEvent.ApprovalRequested -> Unit

                        is AgentRunEvent.RunFinished -> {
                            chatRepository.upsertRun(event.run)
                            val finalAnswer = event.finalAnswer
                            val replyText = when {
                                !finalAnswer.isNullOrBlank() -> finalAnswer
                                event.run.status == AgentState.FAILED ->
                                    "执行失败：${event.run.errorMessage ?: "未知错误"}"
                                else -> "任务已结束。"
                            }
                            chatRepository.addMessage(
                                ChatMessage(
                                    id = UUID.randomUUID().toString(),
                                    sessionId = sessionId,
                                    role = MessageRole.ASSISTANT,
                                    content = replyText,
                                    runId = event.run.id,
                                    timestamp = System.currentTimeMillis(),
                                ),
                            )
                            _runUiState.update {
                                it.copy(
                                    isRunning = false,
                                    agentState = event.run.status,
                                    statusMessage = if (event.run.status == AgentState.COMPLETED) "已完成" else event.run.errorMessage.orEmpty(),
                                    streamingText = "",
                                    errorBanner = if (event.run.status == AgentState.FAILED) event.run.errorMessage else null,
                                )
                            }
                        }
                    }
                }
            } catch (_: CancellationException) {
                chatRepository.addMessage(
                    ChatMessage(
                        id = UUID.randomUUID().toString(),
                        sessionId = sessionId,
                        role = MessageRole.ASSISTANT,
                        content = "任务已被手动停止。",
                        runId = runId,
                        timestamp = System.currentTimeMillis(),
                    ),
                )
                _runUiState.update {
                    it.copy(
                        isRunning = false,
                        agentState = AgentState.CANCELLED,
                        statusMessage = "已停止",
                        streamingText = "",
                    )
                }
            } catch (e: Exception) {
                val msg = e.message ?: "执行异常"
                _runUiState.update {
                    it.copy(
                        isRunning = false,
                        agentState = AgentState.FAILED,
                        statusMessage = msg,
                        streamingText = "",
                        errorBanner = msg,
                    )
                }
            }
        }
    }

    fun stopCurrentRun() {
        approvalHandler.cancelPending()
        activeRunJob?.cancel()
        activeRunJob = null
    }

    fun respondApproval(approved: Boolean, reason: String? = null) {
        approvalHandler.submitDecision(approved = approved, reason = reason)
    }
}
