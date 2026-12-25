package com.mobileagent.app.runtime

import android.content.Context
import com.mobileagent.app.service.AgentForegroundService
import com.mobileagent.core.agent.AgentOrchestrator
import com.mobileagent.core.agent.AgentRunConfig
import com.mobileagent.core.agent.AgentRunEvent
import com.mobileagent.core.agent.FlowApprovalHandler
import com.mobileagent.core.agent.FlowHumanTakeoverHandler
import com.mobileagent.core.agent.RunPauseController
import com.mobileagent.core.agent.ToolRegistry
import com.mobileagent.core.agent.device.DeviceAutomationGateway
import com.mobileagent.core.agent.device.DeviceToolFactory
import com.mobileagent.core.data.repository.ChatRepository
import com.mobileagent.core.data.repository.MemoryRepository
import com.mobileagent.core.data.repository.ModelProfileRepository
import com.mobileagent.core.data.repository.OverlayPreferencesRepository
import com.mobileagent.core.model.AgentState
import com.mobileagent.core.model.ApprovalRequest
import com.mobileagent.core.model.ChatMessage
import com.mobileagent.core.model.ExecutionRun
import com.mobileagent.core.model.ExecutionStep
import com.mobileagent.core.model.LlmMessage
import com.mobileagent.core.model.MessageRole
import com.mobileagent.core.model.TakeoverRequest
import com.mobileagent.core.model.TraceSanitizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

data class AgentRuntimeState(
    val isRunning: Boolean = false,
    val activeSessionId: String? = null,
    val activeRunId: String? = null,
    val agentState: AgentState = AgentState.IDLE,
    val stepCount: Int = 0,
    val statusMessage: String = "",
    val streamingText: String = "",
    val liveSteps: List<ExecutionStep> = emptyList(),
    val errorBanner: String? = null,
    val mcpWarnings: List<String> = emptyList(),
    val isPaused: Boolean = false,
    val pendingApproval: ApprovalRequest? = null,
    val pendingTakeover: TakeoverRequest? = null,
)

/**
 * Application-level singleton that owns active agent runs so execution keeps progressing after
 * [com.mobileagent.app.MainActivity] is backgrounded. Both the chat UI and the overlay observe
 * [runtimeState] as the single source of truth.
 */
class AgentExecutionCoordinator(
    context: Context,
    private val chatRepository: ChatRepository,
    private val modelProfileRepository: ModelProfileRepository,
    private val memoryRepository: MemoryRepository,
    private val mcpRuntimeManager: McpRuntimeManager,
    private val orchestrator: AgentOrchestrator,
    private val approvalHandler: FlowApprovalHandler,
    private val takeoverHandler: FlowHumanTakeoverHandler,
    private val pauseController: RunPauseController,
    private val toolRegistry: ToolRegistry,
    private val deviceGateway: DeviceAutomationGateway,
    private val overlayPreferencesRepository: OverlayPreferencesRepository,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _runtimeState = MutableStateFlow(AgentRuntimeState())
    val runtimeState: StateFlow<AgentRuntimeState> = _runtimeState.asStateFlow()

    private var activeRunJob: Job? = null
    private var activeRunGeneration = 0L

    init {
        registerDeviceTools()
        scope.launch {
            approvalHandler.pendingRequest.collect { request ->
                _runtimeState.update { it.copy(pendingApproval = request) }
            }
        }
        scope.launch {
            takeoverHandler.pendingRequest.collect { request ->
                _runtimeState.update { it.copy(pendingTakeover = request) }
            }
        }
        scope.launch {
            pauseController.isPaused.collect { paused ->
                _runtimeState.update { it.copy(isPaused = paused) }
            }
        }
    }

    fun startRun(
        sessionId: String?,
        rawText: String,
        activeMcpServerIds: Set<String>? = null,
        onSessionResolved: (String) -> Unit = {},
    ) {
        val text = rawText.trim()
        if (text.isEmpty() || _runtimeState.value.isRunning) return
        overlayPreferencesRepository.recordRecentCommand(text)

        // Reserve the running state synchronously so rapid taps cannot start duplicate runs while
        // routing config / session resolution is still suspended.
        _runtimeState.value = AgentRuntimeState(
            isRunning = true,
            activeSessionId = sessionId,
            activeRunId = null,
            agentState = AgentState.PLANNING,
            statusMessage = "正在校验模型路由配置...",
        )

        val previousJob = activeRunJob
        activeRunJob = null
        previousJob?.cancel()
        val generation = ++activeRunGeneration

        val job = scope.launch(start = CoroutineStart.LAZY) {
            var runId: String? = null
            var resolvedSessionId: String? = null
            var runFinished = false
            var cancelledRun: ExecutionRun? = null

            try {
                val routing = modelProfileRepository.resolveRoutingConfig()
                if (routing == null) {
                    _runtimeState.update {
                        it.copy(
                            isRunning = false,
                            agentState = AgentState.IDLE,
                            statusMessage = "",
                            errorBanner = "请先在「模型」页面添加并配置至少一个大模型 API Profile。",
                        )
                    }
                    return@launch
                }

                val newRunId = UUID.randomUUID().toString()
                runId = newRunId
                _runtimeState.update {
                    it.copy(
                        activeRunId = newRunId,
                        statusMessage = "正在准备任务...",
                    )
                }

                val sid = sessionId ?: chatRepository.createSession(title = text.take(24)).id
                resolvedSessionId = sid
                onSessionResolved(sid)

                val priorMessages = chatRepository.getMessages(sid)
                if (priorMessages.isEmpty()) {
                    chatRepository.renameSession(sid, text.take(24))
                }
                chatRepository.addMessage(
                    ChatMessage(
                        id = UUID.randomUUID().toString(),
                        sessionId = sid,
                        role = MessageRole.USER,
                        content = text,
                        timestamp = System.currentTimeMillis(),
                    ),
                )

                _runtimeState.update {
                    it.copy(
                        activeSessionId = sid,
                        statusMessage = "正在启动操屏服务并同步远程 MCP 工具...",
                    )
                }
                AgentForegroundService.start(appContext)

                pauseController.reset()
                registerDeviceTools()
                val warnings = mcpRuntimeManager.syncAllEnabledServers(activeMcpServerIds)
                val toolCount = toolRegistry.listDefinitions(activeMcpServerIds).size
                _runtimeState.update {
                    it.copy(
                        mcpWarnings = warnings,
                        statusMessage = "已就绪（可用工具 $toolCount 个），开始规划...",
                    )
                }

                val initialRun = ExecutionRun(
                    id = newRunId,
                    sessionId = sid,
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

                orchestrator.run(
                    runId = newRunId,
                    sessionId = sid,
                    history = historyLlm,
                    userMessage = LlmMessage.user(text),
                    routing = routing,
                    approvalHandler = approvalHandler,
                    config = AgentRunConfig(
                        maxSteps = 25,
                        activeMcpServerIds = activeMcpServerIds,
                        memories = memories,
                        initialForegroundPackage = deviceGateway.getLatestScreenState()?.foregroundApp?.packageName,
                    ),
                    onCancelled = { cancelled ->
                        cancelledRun = cancelled
                        chatRepository.upsertRun(cancelled)
                    },
                    takeoverHandler = takeoverHandler,
                    pauseController = pauseController,
                    deviceGateway = deviceGateway,
                ).collect { event ->
                    when (event) {
                        is AgentRunEvent.StateChanged -> {
                            _runtimeState.update {
                                it.copy(
                                    agentState = event.state,
                                    statusMessage = event.statusMessage,
                                    streamingText = if (event.state == AgentState.PLANNING) "" else it.streamingText,
                                )
                            }
                        }

                        is AgentRunEvent.TextDelta -> {
                            _runtimeState.update {
                                it.copy(streamingText = it.streamingText + event.delta)
                            }
                        }

                        is AgentRunEvent.StepRecorded -> {
                            chatRepository.recordStep(event.step)
                            _runtimeState.update {
                                val steps = it.liveSteps + event.step
                                it.copy(liveSteps = steps, stepCount = steps.size)
                            }
                        }

                        is AgentRunEvent.ApprovalRequested -> Unit

                        is AgentRunEvent.TakeoverRequested -> Unit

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
                                    sessionId = sid,
                                    role = MessageRole.ASSISTANT,
                                    content = replyText,
                                    runId = event.run.id,
                                    timestamp = System.currentTimeMillis(),
                                ),
                            )
                            runFinished = true
                            _runtimeState.update {
                                it.copy(
                                    isRunning = false,
                                    agentState = event.run.status,
                                    statusMessage = when (event.run.status) {
                                        AgentState.COMPLETED -> "已完成"
                                        AgentState.FAILED -> event.run.errorMessage.orEmpty()
                                        else -> "任务已结束"
                                    },
                                    streamingText = "",
                                    errorBanner = if (event.run.status == AgentState.FAILED) {
                                        event.run.errorMessage
                                    } else {
                                        null
                                    },
                                    isPaused = false,
                                    pendingApproval = null,
                                    pendingTakeover = null,
                                )
                            }
                        }
                    }
                }
            } catch (ce: CancellationException) {
                val rid = runId
                withContext(NonCancellable) {
                    val cancelText = cancelledRun?.errorMessage?.takeIf { it.isNotBlank() }
                        ?: "任务已被手动停止。"
                    val sid = resolvedSessionId
                    if (sid != null && rid != null && !runFinished) {
                        runCatching {
                            chatRepository.addMessage(
                                ChatMessage(
                                    id = UUID.randomUUID().toString(),
                                    sessionId = sid,
                                    role = MessageRole.ASSISTANT,
                                    content = cancelText,
                                    runId = rid,
                                    timestamp = System.currentTimeMillis(),
                                ),
                            )
                        }
                    }
                    if (rid != null) {
                        _runtimeState.update { state ->
                            if (state.activeRunId == rid) {
                                state.copy(
                                    isRunning = false,
                                    agentState = AgentState.CANCELLED,
                                    statusMessage = cancelText,
                                    streamingText = "",
                                    errorBanner = null,
                                    isPaused = false,
                                    pendingApproval = null,
                                    pendingTakeover = null,
                                )
                            } else {
                                state
                            }
                        }
                    }
                }
                throw ce
            } catch (e: Exception) {
                val rid = runId
                val msg = TraceSanitizer.sanitizeText(e.message ?: "执行异常")
                withContext(NonCancellable) {
                    val sid = resolvedSessionId
                    if (sid != null && rid != null && !runFinished) {
                        runCatching {
                            chatRepository.addMessage(
                                ChatMessage(
                                    id = UUID.randomUUID().toString(),
                                    sessionId = sid,
                                    role = MessageRole.ASSISTANT,
                                    content = "执行异常：$msg",
                                    runId = rid,
                                    timestamp = System.currentTimeMillis(),
                                ),
                            )
                        }
                    }
                    _runtimeState.update { state ->
                        if (rid == null || state.activeRunId == rid) {
                            state.copy(
                                isRunning = false,
                                agentState = AgentState.FAILED,
                                statusMessage = msg,
                                streamingText = "",
                                errorBanner = msg,
                                isPaused = false,
                                pendingApproval = null,
                                pendingTakeover = null,
                            )
                        } else {
                            state
                        }
                    }
                }
            } finally {
                val rid = runId
                withContext(NonCancellable) {
                    if (generation == activeRunGeneration) {
                        activeRunJob = null
                        approvalHandler.cancelPending()
                        takeoverHandler.cancelPending()
                        pauseController.reset()
                        _runtimeState.update { state ->
                            if (rid == null || state.activeRunId == rid) {
                                state.copy(
                                    isRunning = false,
                                    isPaused = false,
                                    pendingApproval = null,
                                    pendingTakeover = null,
                                )
                            } else {
                                state
                            }
                        }
                        AgentForegroundService.onRunFinished(appContext)
                    }
                }
            }
        }
        activeRunJob = job
        job.start()
    }

    fun togglePause() {
        val paused = pauseController.toggle()
        _runtimeState.update { it.copy(isPaused = paused) }
    }

    fun emergencyStop(notifyService: Boolean = true) {
        approvalHandler.cancelPending()
        takeoverHandler.cancelPending()
        pauseController.reset()
        val job = activeRunJob
        activeRunJob = null
        activeRunGeneration++
        job?.cancel()
        _runtimeState.update {
            it.copy(
                isRunning = false,
                agentState = AgentState.CANCELLED,
                statusMessage = "已急停",
                streamingText = "",
                isPaused = false,
                pendingApproval = null,
                pendingTakeover = null,
            )
        }
        if (notifyService) {
            AgentForegroundService.onRunFinished(appContext)
        }
    }

    fun respondApproval(approved: Boolean, reason: String? = null) {
        approvalHandler.submitDecision(approved = approved, reason = reason)
    }

    fun respondTakeover(resumed: Boolean, userNote: String? = null) {
        if (resumed) {
            takeoverHandler.submitResume(userNote)
        } else {
            takeoverHandler.submitCancel()
        }
    }

    fun dismissError() {
        _runtimeState.update { it.copy(errorBanner = null) }
    }

    fun clearLiveStepsForSessionSwitch() {
        _runtimeState.update {
            it.copy(
                liveSteps = emptyList(),
                stepCount = 0,
                streamingText = "",
            )
        }
    }

    private fun registerDeviceTools() {
        toolRegistry.registerAll(DeviceToolFactory.createAll(deviceGateway))
    }
}
