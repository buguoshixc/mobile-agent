package com.mobileagent.app.runtime

import android.content.Context
import com.mobileagent.app.service.AgentForegroundService
import com.mobileagent.automation.ControllerBackend
import com.mobileagent.automation.DeviceControllerRouter
import com.mobileagent.core.agent.AgentOrchestrator
import com.mobileagent.core.agent.AgentRunConfig
import com.mobileagent.core.agent.AgentRunEvent
import com.mobileagent.core.agent.FlowApprovalHandler
import com.mobileagent.core.agent.FlowHumanTakeoverHandler
import com.mobileagent.core.agent.MacroReplayEngine
import com.mobileagent.core.agent.RunPauseController
import com.mobileagent.core.agent.SkillPromptInjector
import com.mobileagent.core.agent.ToolRegistry
import com.mobileagent.core.agent.device.DeviceAutomationGateway
import com.mobileagent.core.agent.device.DeviceToolFactory
import com.mobileagent.core.data.repository.ChatRepository
import com.mobileagent.core.data.repository.MemoryRepository
import com.mobileagent.core.data.repository.ModelProfileRepository
import com.mobileagent.core.data.repository.OverlayPreferencesRepository
import com.mobileagent.core.data.repository.SkillRepository
import com.mobileagent.core.model.AgentState
import com.mobileagent.core.model.ApprovalRequest
import com.mobileagent.core.model.ChatMessage
import com.mobileagent.core.model.ExecutionRun
import com.mobileagent.core.model.ExecutionStep
import com.mobileagent.core.model.LlmMessage
import com.mobileagent.core.model.MessageRole
import com.mobileagent.core.model.PhoneMcpServerStatus
import com.mobileagent.core.model.SkillDefinition
import com.mobileagent.core.model.TakeoverRequest
import com.mobileagent.core.model.TraceSanitizer
import com.mobileagent.core.model.VirtualDisplaySessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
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
    val liveSteps: List<ExecutionStep> = emptyList(),
    val errorBanner: String? = null,
    val mcpWarnings: List<String> = emptyList(),
    val isPaused: Boolean = false,
    val pendingApproval: ApprovalRequest? = null,
    val pendingTakeover: TakeoverRequest? = null,
    val displaySession: VirtualDisplaySessionState = VirtualDisplaySessionState(),
    val phoneMcpStatus: PhoneMcpServerStatus = PhoneMcpServerStatus(),
    val activeMacroName: String? = null,
) {
    val hasActiveOverlayWork: Boolean
        get() = isRunning || phoneMcpStatus.isRunning || pendingApproval != null || pendingTakeover != null
}

internal interface AgentServiceLifecycleBridge {
    fun onRunStarted()
    fun onRunFinished()
}

private class AndroidAgentServiceLifecycleBridge(
    private val appContext: Context,
) : AgentServiceLifecycleBridge {
    override fun onRunStarted() {
        AgentForegroundService.start(appContext)
    }

    override fun onRunFinished() {
        AgentForegroundService.onRunFinished(appContext)
    }
}

/**
 * Application-level singleton that owns active agent & macro runs, coordinates Shizuku virtual
 * display lifecycle, mirrors remote Phone MCP Server state, and drives both the Chat UI and the
 * system floating overlay from a single source of truth.
 */
class AgentExecutionCoordinator internal constructor(
    private val serviceBridge: AgentServiceLifecycleBridge,
    private val chatRepository: ChatRepository,
    private val modelProfileRepository: ModelProfileRepository,
    private val memoryRepository: MemoryRepository,
    private val skillRepository: SkillRepository,
    private val mcpRuntimeManager: McpRuntimeManager,
    private val orchestrator: AgentOrchestrator,
    private val macroReplayEngine: MacroReplayEngine,
    private val approvalHandler: FlowApprovalHandler,
    private val takeoverHandler: FlowHumanTakeoverHandler,
    private val pauseController: RunPauseController,
    private val toolRegistry: ToolRegistry,
    private val deviceGateway: DeviceAutomationGateway,
    private val deviceRouter: DeviceControllerRouter,
    private val overlayPreferencesRepository: OverlayPreferencesRepository,
    private val phoneMcpServerManager: PhoneMcpServerManager,
    executionDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    constructor(
        context: Context,
        chatRepository: ChatRepository,
        modelProfileRepository: ModelProfileRepository,
        memoryRepository: MemoryRepository,
        skillRepository: SkillRepository,
        mcpRuntimeManager: McpRuntimeManager,
        orchestrator: AgentOrchestrator,
        macroReplayEngine: MacroReplayEngine,
        approvalHandler: FlowApprovalHandler,
        takeoverHandler: FlowHumanTakeoverHandler,
        pauseController: RunPauseController,
        toolRegistry: ToolRegistry,
        deviceGateway: DeviceAutomationGateway,
        deviceRouter: DeviceControllerRouter,
        overlayPreferencesRepository: OverlayPreferencesRepository,
        phoneMcpServerManager: PhoneMcpServerManager,
    ) : this(
        serviceBridge = AndroidAgentServiceLifecycleBridge(context.applicationContext),
        chatRepository = chatRepository,
        modelProfileRepository = modelProfileRepository,
        memoryRepository = memoryRepository,
        skillRepository = skillRepository,
        mcpRuntimeManager = mcpRuntimeManager,
        orchestrator = orchestrator,
        macroReplayEngine = macroReplayEngine,
        approvalHandler = approvalHandler,
        takeoverHandler = takeoverHandler,
        pauseController = pauseController,
        toolRegistry = toolRegistry,
        deviceGateway = deviceGateway,
        deviceRouter = deviceRouter,
        overlayPreferencesRepository = overlayPreferencesRepository,
        phoneMcpServerManager = phoneMcpServerManager,
        executionDispatcher = Dispatchers.Default,
    )

    private val scope = CoroutineScope(SupervisorJob() + executionDispatcher)
    private val runLock = Any()

    private val _runtimeState = MutableStateFlow(AgentRuntimeState())
    val runtimeState: StateFlow<AgentRuntimeState> = _runtimeState.asStateFlow()

    // Kept separate from runtimeState so high-frequency token deltas and 1.8s virtual-display
    // preview frames never trigger AgentForegroundService notification updates or RunningOverlay
    // recomposition storms.
    private val _streamingText = MutableStateFlow("")
    val streamingText: StateFlow<String> = _streamingText.asStateFlow()

    private val _streamingReasoning = MutableStateFlow("")
    val streamingReasoning: StateFlow<String> = _streamingReasoning.asStateFlow()

    val virtualDisplayPreviewBytes: StateFlow<ByteArray?> = deviceRouter.virtualDisplayPreviewFrame

    private var activeRunJob: Job? = null
    private var activeRunGeneration = 0L

    init {
        registerDeviceTools()
        deviceRouter.setPreferredBackend(
            parsePreferredBackend(overlayPreferencesRepository.preferredBackendName.value),
        )
        deviceRouter.setExecutionDisplayMode(overlayPreferencesRepository.executionDisplayMode.value)
        phoneMcpServerManager.setLocalRunActiveProvider { _runtimeState.value.isRunning }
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
        scope.launch {
            deviceRouter.displaySessionState.collect { displaySession ->
                _runtimeState.update { it.copy(displaySession = displaySession) }
            }
        }
        scope.launch {
            phoneMcpServerManager.status.collect { mcpStatus ->
                _runtimeState.update { it.copy(phoneMcpStatus = mcpStatus) }
            }
        }
    }

    fun startSkillMacro(
        skill: SkillDefinition,
        sessionId: String? = null,
        activeMcpServerIds: Set<String>? = null,
        parameterValues: Map<String, String> = emptyMap(),
        onSessionResolved: (String) -> Unit = {},
    ): Boolean {
        val basePrompt = skill.macroPlan?.originalGoal?.takeIf { it.isNotBlank() }
            ?: skill.triggerKeywords.firstOrNull()?.takeIf { it.isNotBlank() }
            ?: skill.name
        val prompt = if (parameterValues.isEmpty()) {
            basePrompt
        } else {
            val suffix = parameterValues.entries
                .filter { it.value.isNotBlank() }
                .joinToString(", ") { "${it.key}=${it.value}" }
            if (suffix.isNotEmpty()) "$basePrompt ($suffix)" else basePrompt
        }
        return startRunInternal(
            sessionId = sessionId,
            rawText = prompt,
            activeMcpServerIds = activeMcpServerIds,
            explicitMacroSkill = skill,
            explicitMacroParameters = parameterValues,
            onSessionResolved = onSessionResolved,
        )
    }

    fun startRun(
        sessionId: String?,
        rawText: String,
        activeMcpServerIds: Set<String>? = null,
        onSessionResolved: (String) -> Unit = {},
    ): Boolean {
        return startRunInternal(
            sessionId = sessionId,
            rawText = rawText,
            activeMcpServerIds = activeMcpServerIds,
            explicitMacroSkill = null,
            explicitMacroParameters = emptyMap(),
            onSessionResolved = onSessionResolved,
        )
    }

    private fun startRunInternal(
        sessionId: String?,
        rawText: String,
        activeMcpServerIds: Set<String>?,
        explicitMacroSkill: SkillDefinition?,
        explicitMacroParameters: Map<String, String> = emptyMap(),
        onSessionResolved: (String) -> Unit,
    ): Boolean {
        val text = rawText.trim()
        if (text.isEmpty()) return false

        val previousJob: Job?
        val generation: Long
        synchronized(runLock) {
            if (_runtimeState.value.isRunning) return false
            val activeRemoteTool = phoneMcpServerManager.status.value.activeToolCall
            if (!activeRemoteTool.isNullOrBlank()) {
                _runtimeState.update {
                    it.copy(
                        errorBanner = "当前正在处理局域网远程 MCP 调用（$activeRemoteTool），请稍候或先断开手机 MCP Server",
                    )
                }
                return false
            }
            overlayPreferencesRepository.recordRecentCommand(text)
            _streamingText.value = ""
            _streamingReasoning.value = ""

            val currentPhoneMcp = _runtimeState.value.phoneMcpStatus
            val currentDisplay = _runtimeState.value.displaySession
            _runtimeState.value = AgentRuntimeState(
                isRunning = true,
                activeSessionId = sessionId,
                activeRunId = null,
                agentState = AgentState.PLANNING,
                statusMessage = "正在准备执行环境与技能匹配...",
                displaySession = currentDisplay,
                phoneMcpStatus = currentPhoneMcp,
                activeMacroName = explicitMacroSkill?.macroPlan?.name,
            )

            previousJob = activeRunJob
            activeRunJob = null
            generation = ++activeRunGeneration
        }
        previousJob?.cancel()

        val job = scope.launch(start = CoroutineStart.LAZY) {
            var runId: String? = null
            var resolvedSessionId: String? = null
            var persistedRun: ExecutionRun? = null
            var runFinished = false
            var cancelledRun: ExecutionRun? = null
            var startedVirtualDisplayForRun = false

            try {
                val enabledSkills = skillRepository.getEnabledSkills()
                val autoMacroMatch = if (explicitMacroSkill?.hasMacro == true) {
                    null
                } else {
                    SkillPromptInjector.findMatchingMacroSkillWithParams(enabledSkills, text)
                }
                val matchedMacroSkill = explicitMacroSkill?.takeIf { it.hasMacro } ?: autoMacroMatch?.skill
                val resolvedMacroParams = if (explicitMacroSkill?.hasMacro == true) {
                    explicitMacroParameters
                } else {
                    autoMacroMatch?.extractedParameters.orEmpty()
                }

                val routing = modelProfileRepository.resolveRoutingConfig()
                if (routing == null && matchedMacroSkill == null) {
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
                        activeMacroName = matchedMacroSkill?.macroPlan?.name,
                        statusMessage = "正在准备显示模式与任务...",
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

                val desiredDisplayMode = overlayPreferencesRepository.executionDisplayMode.value
                val displayState = deviceRouter.prepareDisplayForRun(desiredDisplayMode)
                startedVirtualDisplayForRun = displayState.isVirtualDisplayActive
                _runtimeState.update {
                    it.copy(
                        activeSessionId = sid,
                        displaySession = displayState,
                        statusMessage = if (displayState.isVirtualDisplayActive) {
                            "后台虚拟屏 #${displayState.displayId} 已就绪，同步 MCP 工具..."
                        } else if (!displayState.fallbackReason.isNullOrBlank()) {
                            "${displayState.fallbackReason}，正在启动服务..."
                        } else {
                            "正在启动操屏服务并同步远程 MCP 工具..."
                        },
                    )
                }
                serviceBridge.onRunStarted()

                pauseController.reset()
                registerDeviceTools()
                val warnings = mcpRuntimeManager.syncAllEnabledServers(activeMcpServerIds)
                val toolCount = toolRegistry.listDefinitions(activeMcpServerIds).size
                _runtimeState.update {
                    it.copy(
                        mcpWarnings = warnings,
                        statusMessage = if (matchedMacroSkill != null) {
                            "命中快捷宏「${matchedMacroSkill.name}」，启动零 Token 快路径..."
                        } else {
                            "已就绪（可用工具 $toolCount 个），开始规划..."
                        },
                    )
                }

                val initialRun = ExecutionRun(
                    id = newRunId,
                    sessionId = sid,
                    status = AgentState.PLANNING,
                    plannerModel = routing?.planner?.profile?.modelId
                        ?: "macro:${matchedMacroSkill?.name ?: "fast"}",
                    visionModel = routing?.vision?.profile?.modelId,
                    startedAt = System.currentTimeMillis(),
                )
                chatRepository.upsertRun(initialRun)
                persistedRun = initialRun

                val historyLlm = priorMessages.mapNotNull { msg ->
                    when (msg.role) {
                        MessageRole.USER -> LlmMessage.user(msg.content)
                        MessageRole.ASSISTANT -> LlmMessage.assistant(msg.content)
                        else -> null
                    }
                }
                val memories = memoryRepository.getEnabledMemories()
                val runConfig = AgentRunConfig(
                    maxSteps = overlayPreferencesRepository.maxAgentSteps.value,
                    activeMcpServerIds = activeMcpServerIds,
                    memories = memories,
                    skills = enabledSkills,
                    initialForegroundPackage = deviceGateway.getLatestScreenState()?.foregroundApp?.packageName,
                )

                val eventFlow = if (matchedMacroSkill?.macroPlan != null) {
                    macroReplayEngine.replayWithAgentFallback(
                        plan = matchedMacroSkill.macroPlan!!,
                        runId = newRunId,
                        sessionId = sid,
                        history = historyLlm,
                        userGoal = text,
                        routing = routing,
                        approvalHandler = approvalHandler,
                        config = runConfig,
                        onCancelled = { cancelled ->
                            cancelledRun = cancelled
                            chatRepository.upsertRun(cancelled)
                        },
                        takeoverHandler = takeoverHandler,
                        pauseController = pauseController,
                        deviceGateway = deviceGateway,
                        parameterValues = resolvedMacroParams,
                    )
                } else {
                    orchestrator.run(
                        runId = newRunId,
                        sessionId = sid,
                        history = historyLlm,
                        userMessage = LlmMessage.user(text),
                        routing = routing!!,
                        approvalHandler = approvalHandler,
                        config = runConfig,
                        onCancelled = { cancelled ->
                            cancelledRun = cancelled
                            chatRepository.upsertRun(cancelled)
                        },
                        takeoverHandler = takeoverHandler,
                        pauseController = pauseController,
                        deviceGateway = deviceGateway,
                    )
                }

                eventFlow.collect { event ->
                    when (event) {
                        is AgentRunEvent.MacroHandoff -> {
                            _runtimeState.update {
                                it.copy(activeMacroName = null)
                            }
                        }

                        is AgentRunEvent.StateChanged -> {
                            if (event.state == AgentState.PLANNING) {
                                _streamingText.value = ""
                                _streamingReasoning.value = ""
                            }
                            _runtimeState.update {
                                it.copy(
                                    agentState = event.state,
                                    statusMessage = event.statusMessage,
                                )
                            }
                        }

                        is AgentRunEvent.TextDelta -> {
                            _streamingText.update { it + event.delta }
                        }

                        is AgentRunEvent.ReasoningDelta -> {
                            _streamingReasoning.update { it + event.delta }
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
                            _streamingText.value = ""
                            _streamingReasoning.value = ""
                            _runtimeState.update {
                                it.copy(
                                    isRunning = false,
                                    agentState = event.run.status,
                                    statusMessage = when (event.run.status) {
                                        AgentState.COMPLETED -> "已完成"
                                        AgentState.FAILED -> event.run.errorMessage.orEmpty()
                                        else -> "任务已结束"
                                    },
                                    errorBanner = if (event.run.status == AgentState.FAILED) {
                                        event.run.errorMessage
                                    } else {
                                        null
                                    },
                                    isPaused = false,
                                    pendingApproval = null,
                                    pendingTakeover = null,
                                    activeMacroName = null,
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
                    if (cancelledRun == null && !runFinished) {
                        persistedRun?.let { baseRun ->
                            runCatching {
                                chatRepository.upsertRun(
                                    baseRun.copy(
                                        status = AgentState.CANCELLED,
                                        errorMessage = cancelText,
                                        finishedAt = System.currentTimeMillis(),
                                    ),
                                )
                            }
                        }
                    }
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
                        if (_runtimeState.value.activeRunId == rid) {
                            _streamingText.value = ""
                            _streamingReasoning.value = ""
                        }
                        _runtimeState.update { state ->
                            if (state.activeRunId == rid) {
                                state.copy(
                                    isRunning = false,
                                    agentState = AgentState.CANCELLED,
                                    statusMessage = cancelText,
                                    errorBanner = null,
                                    isPaused = false,
                                    pendingApproval = null,
                                    pendingTakeover = null,
                                    activeMacroName = null,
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
                    if (!runFinished) {
                        persistedRun?.let { baseRun ->
                            runCatching {
                                chatRepository.upsertRun(
                                    baseRun.copy(
                                        status = AgentState.FAILED,
                                        errorMessage = msg,
                                        finishedAt = System.currentTimeMillis(),
                                    ),
                                )
                            }
                        }
                    }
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
                    if (rid == null || _runtimeState.value.activeRunId == rid) {
                        _streamingText.value = ""
                        _streamingReasoning.value = ""
                    }
                    _runtimeState.update { state ->
                        if (rid == null || state.activeRunId == rid) {
                            state.copy(
                                isRunning = false,
                                agentState = AgentState.FAILED,
                                statusMessage = msg,
                                errorBanner = msg,
                                isPaused = false,
                                pendingApproval = null,
                                pendingTakeover = null,
                                activeMacroName = null,
                            )
                        } else {
                            state
                        }
                    }
                }
            } finally {
                val rid = runId
                withContext(NonCancellable) {
                    val shouldRestoreDisplay = synchronized(runLock) {
                        generation == activeRunGeneration || !_runtimeState.value.isRunning
                    }
                    if (shouldRestoreDisplay) {
                        runCatching {
                            phoneMcpServerManager.restoreDisplayModeAfterLocalRun(
                                localRunStartedVirtualDisplay = startedVirtualDisplayForRun,
                            )
                        }
                    }
                    val isCurrent = synchronized(runLock) {
                        if (generation == activeRunGeneration) {
                            activeRunJob = null
                            true
                        } else {
                            false
                        }
                    }
                    if (isCurrent) {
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
                                    activeMacroName = null,
                                )
                            } else {
                                state
                            }
                        }
                        serviceBridge.onRunFinished()
                    }
                }
            }
        }
        synchronized(runLock) {
            if (generation == activeRunGeneration) {
                activeRunJob = job
            } else {
                job.cancel()
                return false
            }
        }
        job.start()
        return true
    }

    fun bringTargetAppToMainScreen() {
        val targetPackage = _runtimeState.value.pendingTakeover?.foregroundPackage
            ?.takeIf { it.isNotBlank() }
            ?: deviceGateway.getLatestScreenState()?.foregroundApp?.packageName
                ?.takeIf { it.isNotBlank() }
            ?: return
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                deviceRouter.bringAppToMainScreen(targetPackage)
            }
            if (result is com.mobileagent.automation.ActionResult.Success) {
                _runtimeState.update {
                    it.copy(statusMessage = "已将 $targetPackage 切回主屏并切换为主屏路由，请完成后点击「我已完成，继续」")
                }
            } else if (result is com.mobileagent.automation.ActionResult.Failure) {
                _runtimeState.update { it.copy(statusMessage = result.reason) }
            }
        }
    }

    fun refreshVirtualDisplayPreview() {
        scope.launch(Dispatchers.IO) {
            deviceRouter.refreshVirtualDisplayPreview()
        }
    }

    fun disconnectPhoneMcpServer() {
        phoneMcpServerManager.emergencyStopAndDisconnect()
    }

    fun togglePause() {
        val paused = pauseController.toggle()
        _runtimeState.update { it.copy(isPaused = paused) }
    }

    fun emergencyStop(notifyService: Boolean = true) {
        approvalHandler.cancelPending()
        takeoverHandler.cancelPending()
        pauseController.reset()
        val job: Job?
        synchronized(runLock) {
            job = activeRunJob
            activeRunJob = null
            activeRunGeneration++
        }
        job?.cancel()
        if (phoneMcpServerManager.status.value.activeToolCall != null) {
            phoneMcpServerManager.emergencyStopAndDisconnect()
        }
        _streamingText.value = ""
        _streamingReasoning.value = ""
        _runtimeState.update {
            it.copy(
                isRunning = false,
                agentState = AgentState.CANCELLED,
                statusMessage = "已急停",
                isPaused = false,
                pendingApproval = null,
                pendingTakeover = null,
                activeMacroName = null,
            )
        }
        if (notifyService) {
            serviceBridge.onRunFinished()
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
        _streamingText.value = ""
        _streamingReasoning.value = ""
        _runtimeState.update {
            it.copy(
                liveSteps = emptyList(),
                stepCount = 0,
            )
        }
    }

    private fun registerDeviceTools() {
        toolRegistry.registerAll(DeviceToolFactory.createAll(deviceGateway))
    }

    private fun parsePreferredBackend(raw: String): ControllerBackend =
        if (raw.equals(OverlayPreferencesRepository.BACKEND_SHIZUKU, ignoreCase = true)) {
            ControllerBackend.SHIZUKU
        } else {
            ControllerBackend.ACCESSIBILITY
        }
}
