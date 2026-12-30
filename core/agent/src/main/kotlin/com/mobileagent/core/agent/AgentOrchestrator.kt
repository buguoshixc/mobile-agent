package com.mobileagent.core.agent

import com.mobileagent.core.agent.device.DeviceAutomationGateway
import com.mobileagent.core.agent.device.DeviceToolNames
import com.mobileagent.core.agent.device.foregroundAppLabel
import com.mobileagent.core.llm.LlmGateway
import com.mobileagent.core.llm.ModelPresetSupport
import com.mobileagent.core.model.AgentState
import com.mobileagent.core.model.ApprovalRequest
import com.mobileagent.core.model.ContentPart
import com.mobileagent.core.model.ExecutionRun
import com.mobileagent.core.model.ExecutionStep
import com.mobileagent.core.model.ExecutionStepType
import com.mobileagent.core.model.LlmMessage
import com.mobileagent.core.model.LlmRequest
import com.mobileagent.core.model.LlmResponse
import com.mobileagent.core.model.LlmStreamEvent
import com.mobileagent.core.model.MemoryEntry
import com.mobileagent.core.model.MessageRole
import com.mobileagent.core.model.ModelRoutingConfig
import com.mobileagent.core.model.SafetyDecision
import com.mobileagent.core.model.ScreenState
import com.mobileagent.core.model.SkillDefinition
import com.mobileagent.core.model.TakeoverRequest
import com.mobileagent.core.model.TakeoverTriggerType
import com.mobileagent.core.model.TokenUsage
import com.mobileagent.core.model.ToolCall
import com.mobileagent.core.model.ToolCallRequest
import com.mobileagent.core.model.ToolSource
import com.mobileagent.core.safety.GuiSafetyContext
import com.mobileagent.core.safety.SafetyGuard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.util.UUID

data class AgentRunConfig(
    val maxSteps: Int = 25,
    val systemPromptOverride: String? = null,
    val activeMcpServerIds: Set<String>? = null,
    val memories: List<MemoryEntry> = emptyList(),
    val skills: List<SkillDefinition> = emptyList(),
    val maxRetainedImageSteps: Int = 2,
    val maxRetainedFullScreenSteps: Int = ContextWindowCompactor.DEFAULT_MAX_RETAINED_FULL_SCREENS,
    val maxToolResultChars: Int = ContextWindowCompactor.DEFAULT_MAX_TOOL_RESULT_CHARS,
    val stuckThreshold: Int = 3,
    val initialForegroundPackage: String? = null,
    val startingStepIndex: Int = 0,
    val convergenceWarningRemainingSteps: Int = 3,
    val startedAtOverride: Long? = null,
)

sealed interface AgentRunEvent {
    data class StateChanged(
        val runId: String,
        val state: AgentState,
        val statusMessage: String,
    ) : AgentRunEvent

    data class MacroHandoff(
        val runId: String,
        val macroName: String,
        val reason: String,
    ) : AgentRunEvent

    data class TextDelta(
        val runId: String,
        val stepIndex: Int,
        val delta: String,
    ) : AgentRunEvent

    data class ReasoningDelta(
        val runId: String,
        val stepIndex: Int,
        val delta: String,
    ) : AgentRunEvent

    data class StepRecorded(
        val step: ExecutionStep,
    ) : AgentRunEvent

    data class ApprovalRequested(
        val request: ApprovalRequest,
    ) : AgentRunEvent

    data class TakeoverRequested(
        val request: TakeoverRequest,
    ) : AgentRunEvent

    data class RunFinished(
        val run: ExecutionRun,
        val finalAnswer: String?,
    ) : AgentRunEvent
}

private val screenProducingGuiToolNames = setOf(
    DeviceToolNames.GET_SCREEN,
    DeviceToolNames.OPEN_APP,
    DeviceToolNames.OPEN_URL,
    DeviceToolNames.CLICK_NODE,
    DeviceToolNames.CLICK_POINT,
    DeviceToolNames.LONG_PRESS,
    DeviceToolNames.INPUT_TEXT,
    DeviceToolNames.SWIPE,
    DeviceToolNames.SCROLL_TO_TEXT,
    DeviceToolNames.NAVIGATE,
    DeviceToolNames.WAIT,
)

private val mutatingGuiToolNames = setOf(
    DeviceToolNames.OPEN_APP,
    DeviceToolNames.OPEN_URL,
    DeviceToolNames.CLICK_NODE,
    DeviceToolNames.CLICK_POINT,
    DeviceToolNames.LONG_PRESS,
    DeviceToolNames.INPUT_TEXT,
    DeviceToolNames.SWIPE,
    DeviceToolNames.SCROLL_TO_TEXT,
    DeviceToolNames.NAVIGATE,
)

class AgentOrchestrator(
    private val llmGateway: LlmGateway,
    private val toolRegistry: ToolRegistry,
    private val safetyGuard: SafetyGuard = SafetyGuard(),
    private val json: Json = Json { prettyPrint = false; encodeDefaults = true },
) {

    fun run(
        runId: String = UUID.randomUUID().toString(),
        sessionId: String,
        history: List<LlmMessage>,
        userMessage: LlmMessage,
        routing: ModelRoutingConfig,
        approvalHandler: ApprovalHandler,
        config: AgentRunConfig = AgentRunConfig(),
        onCancelled: (suspend (ExecutionRun) -> Unit)? = null,
        takeoverHandler: HumanTakeoverHandler? = null,
        pauseController: RunPauseController? = null,
        deviceGateway: DeviceAutomationGateway? = null,
    ): Flow<AgentRunEvent> = flow {
        val startedAt = config.startedAtOverride ?: System.currentTimeMillis()
        var totalUsage = TokenUsage()
        var stepIndex = config.startingStepIndex.coerceAtLeast(0)
        val stuckDetector = StuckDetector(config.stuckThreshold)
        var convergenceHintInjected = false

        fun buildRun(status: AgentState, errorMessage: String? = null, finishedAt: Long? = null): ExecutionRun =
            ExecutionRun(
                id = runId,
                sessionId = sessionId,
                status = status,
                plannerModel = routing.planner.profile.modelId,
                visionModel = routing.vision?.profile?.modelId,
                totalInputTokens = totalUsage.inputTokens,
                totalOutputTokens = totalUsage.outputTokens,
                errorMessage = errorMessage,
                startedAt = startedAt,
                finishedAt = finishedAt,
            )

        val initialForegroundPackage = config.initialForegroundPackage
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: deviceGateway?.getLatestScreenState()?.foregroundApp?.packageName
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        val conversationTexts = (history + userMessage).map { it.textContent }
        val injectedAppHintIds = mutableSetOf<String>()
        val initialAppHints = MemoryPromptInjector.matchRelevantAppHints(
            memories = config.memories,
            foregroundPackage = initialForegroundPackage,
            conversationTexts = conversationTexts,
            alreadyInjectedIds = injectedAppHintIds,
        )
        injectedAppHintIds.addAll(initialAppHints.map { it.id })
        val injectedSkillIds = mutableSetOf<String>()
        val initialSkills = SkillPromptInjector.matchRelevantSkills(
            skills = config.skills,
            foregroundPackage = initialForegroundPackage,
            conversationTexts = conversationTexts,
            alreadyInjectedIds = injectedSkillIds,
        )
        injectedSkillIds.addAll(initialSkills.map { it.id })
        val systemPrompt = buildSystemPrompt(
            config = config,
            routing = routing,
            initialAppHints = initialAppHints,
            initialSkills = initialSkills,
            initialForegroundPackage = initialForegroundPackage,
        )
        val workingMessages = mutableListOf<LlmMessage>().apply {
            add(LlmMessage.system(systemPrompt))
            addAll(history)
            add(userMessage)
        }

        val emitEvent: suspend (AgentRunEvent) -> Unit = { event -> emit(event) }
        var lastAppendedSomKey: String? = null
        var hasNewImageForNextTurn = userMessage.hasImages

        fun appendSomObservation(
            screen: ScreenState?,
            force: Boolean = false,
            textOverride: String? = null,
            sink: MutableList<LlmMessage> = workingMessages,
        ) {
            if (screen == null) return
            val base64 = screen.somImageBase64?.takeIf { it.isNotBlank() } ?: return
            val imageKey = "${screen.screenSignature}|${base64.length}|${base64.hashCode()}"
            if (!force && imageKey == lastAppendedSomKey) return
            lastAppendedSomKey = imageKey
            hasNewImageForNextTurn = true
            val text = textOverride
                ?: "[SoM 视觉截图观测] 当前应用: ${screen.foregroundApp?.packageName ?: "unknown"}。编号角标与 UI 树 node_id 一致，坐标空间为归一化 [0, 1000]。"
            sink.add(
                LlmMessage.user(
                    text = text,
                    images = listOf(
                        ContentPart.Image(
                            mimeType = screen.somImageMimeType ?: "image/jpeg",
                            base64Data = base64,
                        ),
                    ),
                ),
            )
        }

        fun injectMatchedAppHints(
            toolCall: ToolCall,
            postScreen: ScreenState?,
            sink: MutableList<LlmMessage> = workingMessages,
        ) {
            val candidatePackages = buildList {
                postScreen?.foregroundApp?.packageName
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let(::add)
                if (toolCall.name == DeviceToolNames.OPEN_APP) {
                    toolCall.arguments.stringArgOrNull("package_name")
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let(::add)
                }
            }.distinct()
            if (candidatePackages.isEmpty()) return

            val newHints = mutableListOf<MemoryEntry>()
            val newSkills = mutableListOf<SkillDefinition>()
            var matchedPackage: String? = null
            for (pkg in candidatePackages) {
                val matched = MemoryPromptInjector.matchRelevantAppHints(
                    memories = config.memories,
                    foregroundPackage = pkg,
                    conversationTexts = conversationTexts,
                    alreadyInjectedIds = injectedAppHintIds + newHints.map { it.id }.toSet(),
                )
                newHints.addAll(matched)
                val matchedSkills = SkillPromptInjector.matchRelevantSkills(
                    skills = config.skills,
                    foregroundPackage = pkg,
                    conversationTexts = conversationTexts,
                    alreadyInjectedIds = injectedSkillIds + newSkills.map { it.id }.toSet(),
                )
                newSkills.addAll(matchedSkills)
                if (matched.isNotEmpty() || matchedSkills.isNotEmpty()) {
                    matchedPackage = pkg
                }
            }
            val blockPackage = matchedPackage ?: candidatePackages.first()
            if (newHints.isNotEmpty()) {
                injectedAppHintIds.addAll(newHints.map { it.id })
                MemoryPromptInjector.renderAppHintsBlock(newHints, blockPackage)?.let {
                    sink.add(LlmMessage.user(it))
                }
            }
            if (newSkills.isNotEmpty()) {
                injectedSkillIds.addAll(newSkills.map { it.id })
                SkillPromptInjector.renderSkillsBlock(newSkills, blockPackage)?.let {
                    sink.add(LlmMessage.user(it))
                }
            }
        }

        suspend fun awaitPauseIfNeeded() {
            pauseController?.awaitIfPaused(
                onPaused = {
                    emitEvent(
                        AgentRunEvent.StateChanged(
                            runId = runId,
                            state = AgentState.PAUSED,
                            statusMessage = "任务已暂停，点击继续恢复",
                        ),
                    )
                },
                onResumed = {
                    emitEvent(
                        AgentRunEvent.StateChanged(
                            runId = runId,
                            state = AgentState.PLANNING,
                            statusMessage = "任务已恢复，继续规划...",
                        ),
                    )
                },
            )
        }

        suspend fun performHumanTakeover(
            reason: String,
            triggerType: TakeoverTriggerType,
            takeoverStepIndex: Int,
            toolCall: ToolCall,
            argsJson: String,
            latestScreen: ScreenState?,
            followUpSink: MutableList<LlmMessage> = workingMessages,
        ): Boolean {
            val foregroundPackage = latestScreen?.foregroundApp?.packageName
            val request = TakeoverRequest(
                id = UUID.randomUUID().toString(),
                runId = runId,
                stepIndex = takeoverStepIndex,
                reason = reason,
                triggerType = triggerType,
                foregroundPackage = foregroundPackage,
            )
            emitEvent(
                AgentRunEvent.StateChanged(
                    runId = runId,
                    state = AgentState.WAITING_HUMAN_TAKEOVER,
                    statusMessage = request.reason,
                ),
            )
            emitEvent(AgentRunEvent.TakeoverRequested(request))

            val waitingPayload = json.encodeToString(
                JsonObject.serializer(),
                buildJsonObject {
                    put("status", "human_takeover_required")
                    put("reason", reason)
                    put("triggerType", triggerType.name)
                },
            )
            val takeoverStep = ExecutionStep(
                id = UUID.randomUUID().toString(),
                runId = runId,
                stepIndex = takeoverStepIndex,
                stepType = ExecutionStepType.HUMAN_TAKEOVER,
                foregroundPackage = foregroundPackage,
                uiTreeSnapshot = latestScreen?.buildAuditTreeSnapshot(),
                screenshotPath = latestScreen?.screenshotPath,
                toolName = toolCall.name,
                toolArgsJson = argsJson,
                toolResultJson = waitingPayload,
                thoughtText = reason,
                safetyDecision = SafetyDecision.HUMAN_TAKEOVER,
            )
            emitEvent(AgentRunEvent.StepRecorded(takeoverStep))

            if (takeoverHandler != null) {
                val response = takeoverHandler.requestTakeover(request)
                if (!response.resumed) {
                    throw CancellationException("用户在人工接管阶段取消了任务")
                }
                val recapturedScreen = deviceGateway?.captureScreen(
                    includeVisual = false,
                    runId = runId,
                    stepIndex = takeoverStepIndex,
                )
                stuckDetector.reset()
                val screen = recapturedScreen ?: latestScreen
                val resumedPayload = json.encodeToString(
                    JsonObject.serializer(),
                    buildJsonObject {
                        put("status", "resumed_after_human_takeover")
                        put("tool", toolCall.name)
                        put("userNote", response.userNote ?: "")
                        put("foregroundApp", foregroundAppLabel(screen?.foregroundApp))
                        put("foregroundPackage", screen?.foregroundApp?.packageName ?: "")
                        put("screenWidth", screen?.width ?: 0)
                        put("screenHeight", screen?.height ?: 0)
                        put("compactTree", screen?.compactTreeText ?: "")
                        put("nodeCount", screen?.compactNodes?.size ?: 0)
                        put("screenSignature", screen?.screenSignature ?: "")
                        put("screenshotPath", screen?.screenshotPath ?: "")
                        put("isSecureScreen", screen?.isSecureScreen ?: false)
                        put("coordinateSpace", "[0, 1000]")
                    },
                )
                workingMessages.removeAll { message ->
                    message.role == MessageRole.TOOL && message.toolCallId == toolCall.id
                }
                workingMessages.add(LlmMessage.toolResult(toolCall.id, toolCall.name, resumedPayload))
                if (recapturedScreen?.hasSomImage == true) {
                    appendSomObservation(recapturedScreen, force = true, sink = followUpSink)
                }
                emitEvent(
                    AgentRunEvent.StateChanged(
                        runId = runId,
                        state = AgentState.PLANNING,
                        statusMessage = "人工接管已完成，已重采屏幕，继续规划...",
                    ),
                )
                return true
            }

            workingMessages.removeAll { message ->
                message.role == MessageRole.TOOL && message.toolCallId == toolCall.id
            }
            workingMessages.add(LlmMessage.toolResult(toolCall.id, toolCall.name, waitingPayload))
            return false
        }

        try {
            while (true) {
                currentCoroutineContext().ensureActive()

                if (stepIndex >= config.maxSteps) {
                    val reason = "已达到最大步数上限（${config.maxSteps} 步），自动停止执行。"
                    val errStep = ExecutionStep(
                        id = UUID.randomUUID().toString(),
                        runId = runId,
                        stepIndex = stepIndex,
                        stepType = ExecutionStepType.ERROR,
                        thoughtText = reason,
                    )
                    emit(AgentRunEvent.StepRecorded(errStep))
                    emit(AgentRunEvent.StateChanged(runId, AgentState.FAILED, reason))
                    emit(
                        AgentRunEvent.RunFinished(
                            run = buildRun(AgentState.FAILED, errorMessage = reason, finishedAt = System.currentTimeMillis()),
                            finalAnswer = null,
                        ),
                    )
                    return@flow
                }

                awaitPauseIfNeeded()

                val remainingSteps = config.maxSteps - stepIndex
                val warningThreshold = config.convergenceWarningRemainingSteps.coerceAtLeast(0)
                if (!convergenceHintInjected &&
                    warningThreshold > 0 &&
                    stepIndex > config.startingStepIndex &&
                    remainingSteps in 1..warningThreshold
                ) {
                    convergenceHintInjected = true
                    workingMessages.add(
                        LlmMessage.user(
                            "[系统步数预算提醒] 当前任务剩余步数仅剩 $remainingSteps 步（上限 ${config.maxSteps} 步）。请尽快收敛：如已收集到足够信息请直接给出最终答复；若仍需关键人工操作请调用 device.request_human_takeover，避免继续发散探索导致超限中断。",
                        ),
                    )
                }

                val availableTools = toolRegistry.listDefinitions(config.activeMcpServerIds)
                emit(AgentRunEvent.StateChanged(runId, AgentState.PLANNING, "第 ${stepIndex + 1} 步：模型思考与规划中..."))

                val visionConfig = routing.vision
                val hasDedicatedVision = visionConfig != null && visionConfig.profile.supportsVision
                val preferVisionTurn = hasNewImageForNextTurn
                hasNewImageForNextTurn = false
                val targetSupportsVision = if (preferVisionTurn && hasDedicatedVision) {
                    true
                } else {
                    routing.planner.profile.supportsVision
                }
                // Prevent dual-model routing from staying permanently pinned to the vision model on
                // subsequent non-visual turns, and strip images whenever the resolved model is text-only.
                val effectiveImageBudget = if (!targetSupportsVision || (hasDedicatedVision && !preferVisionTurn)) {
                    0
                } else {
                    config.maxRetainedImageSteps
                }
                val resolvedContextTokens = if (preferVisionTurn && hasDedicatedVision) {
                    visionConfig!!.profile.maxContextTokens
                } else {
                    routing.planner.profile.maxContextTokens
                }
                val trimmedMessages = ContextWindowCompactor.compact(
                    messages = workingMessages.toList(),
                    maxRetainedImageMessages = effectiveImageBudget,
                    maxRetainedFullScreenToolResults = config.maxRetainedFullScreenSteps,
                    maxToolResultChars = config.maxToolResultChars,
                    maxContextTokens = resolvedContextTokens,
                )
                val llmStart = System.currentTimeMillis()
                var completedResponse: LlmResponse? = null

                llmGateway.stream(
                    routing = routing,
                    request = LlmRequest(
                        messages = trimmedMessages,
                        tools = availableTools,
                        preferVision = preferVisionTurn && trimmedMessages.any { it.hasImages },
                    ),
                ).collect { streamEvent ->
                    currentCoroutineContext().ensureActive()
                    when (streamEvent) {
                        is LlmStreamEvent.TextDelta -> {
                            emit(AgentRunEvent.TextDelta(runId, stepIndex, streamEvent.delta))
                        }

                        is LlmStreamEvent.ReasoningDelta -> {
                            emit(AgentRunEvent.ReasoningDelta(runId, stepIndex, streamEvent.delta))
                        }

                        is LlmStreamEvent.Completed -> {
                            completedResponse = streamEvent.response
                        }

                        is LlmStreamEvent.Error -> {
                            throw IllegalStateException(streamEvent.message, streamEvent.cause)
                        }
                    }
                }

                val response = completedResponse
                    ?: throw IllegalStateException("LLM 流结束但未收到 Completed 事件")
                val llmDurationMs = (System.currentTimeMillis() - llmStart).coerceAtLeast(1)
                totalUsage += response.usage

                if (response.toolCalls.isEmpty()) {
                    val finalThought = formatStepThought(
                        reasoning = response.reasoningText,
                        primaryText = response.text,
                    )
                    val finalStep = ExecutionStep(
                        id = UUID.randomUUID().toString(),
                        runId = runId,
                        stepIndex = stepIndex,
                        stepType = ExecutionStepType.FINAL_ANSWER,
                        thoughtText = finalThought,
                        inputTokens = response.usage.inputTokens,
                        outputTokens = response.usage.outputTokens,
                        durationMs = llmDurationMs,
                    )
                    emit(AgentRunEvent.StepRecorded(finalStep))
                    emit(AgentRunEvent.StateChanged(runId, AgentState.COMPLETED, "任务已完成"))
                    emit(
                        AgentRunEvent.RunFinished(
                            run = buildRun(AgentState.COMPLETED, finishedAt = System.currentTimeMillis()),
                            finalAnswer = response.text,
                        ),
                    )
                    return@flow
                }

                // Record LLM planning step that requested tools.
                val planThought = formatStepThought(
                    reasoning = response.reasoningText,
                    primaryText = response.text.ifBlank {
                        "计划调用工具：${response.toolCalls.joinToString(", ") { it.name }}"
                    },
                )
                val planStep = ExecutionStep(
                    id = UUID.randomUUID().toString(),
                    runId = runId,
                    stepIndex = stepIndex,
                    stepType = ExecutionStepType.LLM_RESPONSE,
                    thoughtText = planThought,
                    inputTokens = response.usage.inputTokens,
                    outputTokens = response.usage.outputTokens,
                    durationMs = llmDurationMs,
                )
                emit(AgentRunEvent.StepRecorded(planStep))
                stepIndex++

                workingMessages.add(
                    LlmMessage.assistant(
                        text = response.text,
                        toolCalls = response.toolCalls,
                        reasoningContent = response.reasoningText.takeIf { it.isNotBlank() },
                    ),
                )

                val appendSkippedAfterTakeover: (Int) -> Unit = { currentIdx ->
                    val skippedPayload = json.encodeToString(
                        JsonObject.serializer(),
                        buildJsonObject {
                            put("status", "skipped_after_human_takeover")
                            put("reason", "屏幕状态已因人工接管更新，请基于最新屏幕重新规划")
                        },
                    )
                    for (remainingIdx in (currentIdx + 1) until response.toolCalls.size) {
                        val skipped = response.toolCalls[remainingIdx]
                        workingMessages.add(LlmMessage.toolResult(skipped.id, skipped.name, skippedPayload))
                    }
                }

                // Queue follow-up user messages (SoM screenshots, App hints, stuck recovery hints)
                // until AFTER every tool_result for this assistant turn has been appended, so
                // OpenAI / Gemini / Anthropic never see a user message interleaved between tool results.
                val deferredFollowUpMessages = mutableListOf<LlmMessage>()

                toolLoop@ for ((toolIdx, toolCall) in response.toolCalls.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    if (stepIndex >= config.maxSteps) {
                        break
                    }

                    awaitPauseIfNeeded()

                    val argsJson = json.encodeToString(JsonObject.serializer(), toolCall.arguments)
                    val registeredTool = toolRegistry.getTool(toolCall.name)
                    val isBlockedBySessionScope = registeredTool != null &&
                        config.activeMcpServerIds != null &&
                        registeredTool.definition.serverId != null &&
                        registeredTool.definition.serverId !in config.activeMcpServerIds
                    val agentTool = if (isBlockedBySessionScope) null else registeredTool
                    if (agentTool == null) {
                        val missingContent = json.encodeToString(
                            JsonObject.serializer(),
                            buildJsonObject {
                                put("error", if (isBlockedBySessionScope) "TOOL_DISABLED_FOR_SESSION" else "TOOL_NOT_FOUND")
                                put(
                                    "message",
                                    if (isBlockedBySessionScope) {
                                        "工具 ${toolCall.name} 所属 MCP Server 未在当前会话启用"
                                    } else {
                                        "未找到已注册的工具: ${toolCall.name}"
                                    },
                                )
                            },
                        )
                        val missingStep = ExecutionStep(
                            id = UUID.randomUUID().toString(),
                            runId = runId,
                            stepIndex = stepIndex,
                            stepType = ExecutionStepType.ERROR,
                            toolName = toolCall.name,
                            toolArgsJson = argsJson,
                            toolResultJson = missingContent,
                        )
                        emit(AgentRunEvent.StepRecorded(missingStep))
                        workingMessages.add(LlmMessage.toolResult(toolCall.id, toolCall.name, missingContent))
                        stepIndex++
                        continue@toolLoop
                    }

                    val isDeviceTool = agentTool.definition.source == ToolSource.DEVICE
                    val latestScreen = if (isDeviceTool) deviceGateway?.getLatestScreenState() else null
                    val guiContext = if (isDeviceTool) {
                        val nodeId = toolCall.arguments.intArgOrNull("node_id")
                        val pointX = toolCall.arguments.intArgOrNull("x")
                        val pointY = toolCall.arguments.intArgOrNull("y")
                        val targetNode = when {
                            nodeId != null -> deviceGateway?.resolveNodeById(nodeId)
                            pointX != null && pointY != null ->
                                deviceGateway?.resolveNodeAtNormalizedPoint(pointX, pointY)
                            else -> null
                        }
                        GuiSafetyContext(
                            screenState = latestScreen,
                            targetNode = targetNode,
                            inputText = toolCall.arguments.stringArgOrNull("text"),
                            isSecureScreen = latestScreen?.isSecureScreen ?: false,
                        )
                    } else {
                        null
                    }

                    val evaluation = safetyGuard.evaluate(
                        tool = agentTool.definition,
                        request = ToolCallRequest(toolCall.id, toolCall.name, toolCall.arguments),
                        guiContext = guiContext,
                    )

                    if (evaluation.decision == SafetyDecision.HUMAN_TAKEOVER) {
                        val resumed = performHumanTakeover(
                            reason = evaluation.reason,
                            triggerType = evaluation.takeoverTriggerType ?: TakeoverTriggerType.MODEL_REQUESTED,
                            takeoverStepIndex = stepIndex,
                            toolCall = toolCall,
                            argsJson = argsJson,
                            latestScreen = latestScreen,
                            followUpSink = deferredFollowUpMessages,
                        )
                        stepIndex++
                        if (resumed) {
                            appendSkippedAfterTakeover(toolIdx)
                            break@toolLoop
                        }
                        continue@toolLoop
                    }

                    if (evaluation.decision == SafetyDecision.BLOCKED) {
                        val blockedPayload = json.encodeToString(
                            JsonObject.serializer(),
                            buildJsonObject {
                                put("status", "blocked_by_safety_policy")
                                put("tool", toolCall.name)
                                put("reason", evaluation.reason)
                            },
                        )
                        val blockedStep = ExecutionStep(
                            id = UUID.randomUUID().toString(),
                            runId = runId,
                            stepIndex = stepIndex,
                            stepType = ExecutionStepType.SAFETY_CHECK,
                            foregroundPackage = latestScreen?.foregroundApp?.packageName,
                            uiTreeSnapshot = latestScreen?.buildAuditTreeSnapshot(),
                            screenshotPath = latestScreen?.screenshotPath,
                            toolName = toolCall.name,
                            toolArgsJson = argsJson,
                            toolResultJson = blockedPayload,
                            thoughtText = "安全策略硬拦截：${evaluation.reason}",
                            safetyDecision = SafetyDecision.BLOCKED,
                        )
                        emit(AgentRunEvent.StepRecorded(blockedStep))
                        workingMessages.add(LlmMessage.toolResult(toolCall.id, toolCall.name, blockedPayload))
                        stepIndex++
                        continue@toolLoop
                    }

                    var effectiveDecision = SafetyDecision.SAFE
                    if (evaluation.decision == SafetyDecision.CONFIRM_REQUIRED) {
                        val approvalReq = ApprovalRequest(
                            id = UUID.randomUUID().toString(),
                            runId = runId,
                            stepIndex = stepIndex,
                            toolName = toolCall.name,
                            arguments = toolCall.arguments,
                            riskHint = evaluation.effectiveRisk,
                            reason = evaluation.reason,
                            serverId = agentTool.definition.serverId,
                        )
                        emit(
                            AgentRunEvent.StateChanged(
                                runId = runId,
                                state = AgentState.WAITING_APPROVAL,
                                statusMessage = "等待人工确认高危工具：${toolCall.name}",
                            ),
                        )
                        emit(AgentRunEvent.ApprovalRequested(approvalReq))

                        val approvalStart = System.currentTimeMillis()
                        val approvalResp = approvalHandler.requestApproval(approvalReq)
                        val approvalDuration = (System.currentTimeMillis() - approvalStart).coerceAtLeast(1)

                        if (!approvalResp.approved) {
                            val denyReason = approvalResp.reason?.takeIf { it.isNotBlank() } ?: "用户拒绝了该高危操作"
                            val denialPayload = json.encodeToString(
                                JsonObject.serializer(),
                                buildJsonObject {
                                    put("status", "denied_by_user")
                                    put("tool", toolCall.name)
                                    put("reason", denyReason)
                                },
                            )
                            val deniedStep = ExecutionStep(
                                id = UUID.randomUUID().toString(),
                                runId = runId,
                                stepIndex = stepIndex,
                                stepType = ExecutionStepType.APPROVAL,
                                foregroundPackage = latestScreen?.foregroundApp?.packageName,
                                uiTreeSnapshot = latestScreen?.buildAuditTreeSnapshot(),
                                screenshotPath = latestScreen?.screenshotPath,
                                toolName = toolCall.name,
                                toolArgsJson = argsJson,
                                toolResultJson = denialPayload,
                                thoughtText = "用户拒绝执行：${evaluation.reason}",
                                safetyDecision = SafetyDecision.DENIED,
                                durationMs = approvalDuration,
                            )
                            emit(AgentRunEvent.StepRecorded(deniedStep))
                            workingMessages.add(LlmMessage.toolResult(toolCall.id, toolCall.name, denialPayload))
                            stepIndex++
                            continue@toolLoop
                        }
                        effectiveDecision = SafetyDecision.APPROVED
                    }

                    awaitPauseIfNeeded()

                    emit(
                        AgentRunEvent.StateChanged(
                            runId = runId,
                            state = if (isDeviceTool) AgentState.EXECUTING_GUI else AgentState.EXECUTING_TOOL,
                            statusMessage = if (isDeviceTool) {
                                "正在执行设备操作：${toolCall.name}"
                            } else {
                                "正在调用工具：${toolCall.name}"
                            },
                        ),
                    )
                    val toolStart = System.currentTimeMillis()
                    if (isDeviceTool) {
                        deviceGateway?.updateRunContext(runId = runId, stepIndex = stepIndex)
                    }
                    val result = try {
                        agentTool.execute(toolCall.id, toolCall.arguments)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        com.mobileagent.core.model.ToolExecutionResult(
                            callId = toolCall.id,
                            toolName = toolCall.name,
                            content = "工具执行失败: ${e.message ?: e::class.simpleName}",
                            isError = true,
                        )
                    }
                    val toolDuration = (System.currentTimeMillis() - toolStart).coerceAtLeast(1)

                    val capturesScreen = isDeviceTool && toolCall.name in screenProducingGuiToolNames
                    val postScreen = if (capturesScreen) deviceGateway?.getLatestScreenState() else null
                    val step = ExecutionStep(
                        id = UUID.randomUUID().toString(),
                        runId = runId,
                        stepIndex = stepIndex,
                        stepType = ExecutionStepType.TOOL_CALL,
                        foregroundPackage = postScreen?.foregroundApp?.packageName,
                        uiTreeSnapshot = postScreen?.buildAuditTreeSnapshot(),
                        screenshotPath = postScreen?.screenshotPath,
                        toolName = toolCall.name,
                        toolArgsJson = argsJson,
                        toolResultJson = result.content,
                        thoughtText = evaluation.reason,
                        safetyDecision = effectiveDecision,
                        durationMs = toolDuration,
                    )
                    emit(AgentRunEvent.StepRecorded(step))

                    if (capturesScreen) {
                        if (postScreen?.isSecureScreen == true) {
                            stepIndex++
                            val resumed = performHumanTakeover(
                                reason = "当前界面受 FLAG_SECURE 保护，需人工接管完成操作",
                                triggerType = TakeoverTriggerType.SECURE_SCREEN,
                                takeoverStepIndex = stepIndex,
                                toolCall = toolCall,
                                argsJson = argsJson,
                                latestScreen = postScreen,
                                followUpSink = deferredFollowUpMessages,
                            )
                            stepIndex++
                            if (resumed) {
                                appendSkippedAfterTakeover(toolIdx)
                                break@toolLoop
                            }
                            continue@toolLoop
                        }

                        workingMessages.add(LlmMessage.toolResult(toolCall.id, toolCall.name, result.content))
                        injectMatchedAppHints(toolCall, postScreen, sink = deferredFollowUpMessages)

                        if (postScreen?.hasSomImage == true) {
                            appendSomObservation(
                                screen = postScreen,
                                force = toolCall.name == DeviceToolNames.GET_SCREEN,
                                sink = deferredFollowUpMessages,
                            )
                        }

                        if (toolCall.name in mutatingGuiToolNames) {
                            val signature = postScreen?.screenSignature.orEmpty()
                            if (signature.isNotBlank()) {
                                when (
                                    stuckDetector.recordPostActionSignature(
                                        signature = signature,
                                        alreadyVisual = postScreen?.hasSomImage == true,
                                    )
                                ) {
                                    StuckEscalation.UPGRADE_TO_SOM -> {
                                        val somScreen = deviceGateway?.captureScreen(
                                            includeVisual = true,
                                            forceVisual = true,
                                            runId = runId,
                                            stepIndex = stepIndex,
                                        )
                                        if (somScreen != null) {
                                            if (somScreen.isSecureScreen) {
                                                stepIndex++
                                                val resumed = performHumanTakeover(
                                                    reason = "当前界面受 FLAG_SECURE 保护，需人工接管完成操作",
                                                    triggerType = TakeoverTriggerType.SECURE_SCREEN,
                                                    takeoverStepIndex = stepIndex,
                                                    toolCall = toolCall,
                                                    argsJson = argsJson,
                                                    latestScreen = somScreen,
                                                    followUpSink = deferredFollowUpMessages,
                                                )
                                                stepIndex++
                                                if (resumed) {
                                                    appendSkippedAfterTakeover(toolIdx)
                                                    break@toolLoop
                                                }
                                                continue@toolLoop
                                            }
                                            appendSomObservation(
                                                screen = somScreen,
                                                force = true,
                                                textOverride = "[SoM 视觉截图观测] 当前应用: ${somScreen.foregroundApp?.packageName ?: "unknown"}。连续 ${config.stuckThreshold} 次操作后屏幕仍未发生变化，已自动采集 Set-of-Mark 标注截图辅助视觉定位。编号角标与 UI 树 node_id 一致，坐标空间为归一化 [0, 1000]。",
                                                sink = deferredFollowUpMessages,
                                            )
                                        }
                                    }

                                    StuckEscalation.INJECT_RECOVERY_HINT -> {
                                        val hintMessage = when (stuckDetector.lastCause) {
                                            StuckCause.SCREEN_OSCILLATION ->
                                                "系统观察提示：检测到界面在两个状态之间来回震荡（A->B->A->B）。请跳出当前路径，尝试 device.navigate(action=\"back\")、device.scroll_to_text 查找目标、改用其他入口，或调用 device.request_human_takeover 请求人工接管。"
                                            else ->
                                                "系统观察提示：当前屏幕在连续 ${config.stuckThreshold} 次操作后仍未发生变化。请尝试调用 device.navigate(action=\"back\") 返回上一页、使用 device.swipe / device.scroll_to_text 滚动页面、切换其他执行路径，或调用 device.request_human_takeover 请求人工接管；请勿继续重复相同的无效操作。"
                                        }
                                        deferredFollowUpMessages.add(LlmMessage.user(hintMessage))
                                    }

                                    StuckEscalation.NONE -> Unit
                                }
                            }
                        }
                        if (stuckDetector.recordToolCall(toolCall.name, argsJson) == StuckEscalation.INJECT_RECOVERY_HINT &&
                            deferredFollowUpMessages.none { it.textContent.startsWith("系统观察提示：") }
                        ) {
                            deferredFollowUpMessages.add(
                                LlmMessage.user(
                                    "系统观察提示：检测到连续多次以完全相同的参数调用 ${toolCall.name}。请更换操作参数、调整思路或直接向用户说明当前阻碍，避免陷入死循环。",
                                ),
                            )
                        }
                        stepIndex++
                    } else {
                        workingMessages.add(LlmMessage.toolResult(toolCall.id, toolCall.name, result.content))
                        if (stuckDetector.recordToolCall(toolCall.name, argsJson) == StuckEscalation.INJECT_RECOVERY_HINT) {
                            deferredFollowUpMessages.add(
                                LlmMessage.user(
                                    "系统观察提示：检测到连续多次以完全相同的参数调用 ${toolCall.name}。请更换参数、改用其他工具或直接向用户总结当前结果。",
                                ),
                            )
                        }
                        stepIndex++
                    }
                }
                if (deferredFollowUpMessages.isNotEmpty()) {
                    workingMessages.addAll(deferredFollowUpMessages)
                }
            }
        } catch (ce: CancellationException) {
            withContext(NonCancellable) {
                val cancellationMessage = if (ce.message == "用户在人工接管阶段取消了任务") {
                    ce.message ?: "任务已被用户停止"
                } else {
                    "任务已被用户停止"
                }
                val cancelledRun = buildRun(
                    status = AgentState.CANCELLED,
                    errorMessage = cancellationMessage,
                    finishedAt = System.currentTimeMillis(),
                )
                onCancelled?.invoke(cancelledRun)
            }
            throw ce
        } catch (e: Exception) {
            val errMsg = e.message ?: e::class.simpleName ?: "未知执行错误"
            val errStep = ExecutionStep(
                id = UUID.randomUUID().toString(),
                runId = runId,
                stepIndex = stepIndex,
                stepType = ExecutionStepType.ERROR,
                thoughtText = errMsg,
            )
            emit(AgentRunEvent.StepRecorded(errStep))
            emit(AgentRunEvent.StateChanged(runId, AgentState.FAILED, "执行失败：$errMsg"))
            emit(
                AgentRunEvent.RunFinished(
                    run = buildRun(AgentState.FAILED, errorMessage = errMsg, finishedAt = System.currentTimeMillis()),
                    finalAnswer = null,
                ),
            )
        } finally {
            deviceGateway?.updateRunContext(runId = null, stepIndex = null)
        }
    }

    private fun buildSystemPrompt(
        config: AgentRunConfig,
        routing: ModelRoutingConfig? = null,
        initialAppHints: List<MemoryEntry> = emptyList(),
        initialSkills: List<SkillDefinition> = emptyList(),
        initialForegroundPackage: String? = null,
    ): String {
        val globalPreferencesBlock = MemoryPromptInjector.renderGlobalPreferences(config.memories)
        val appHintsBlock = MemoryPromptInjector.renderAppHintsBlock(
            hints = initialAppHints,
            foregroundPackage = initialForegroundPackage,
        )
        val skillsBlock = SkillPromptInjector.renderSkillsBlock(
            skills = initialSkills,
            foregroundPackage = initialForegroundPackage,
        )
        if (!config.systemPromptOverride.isNullOrBlank()) {
            val memoryBlocks = listOfNotNull(globalPreferencesBlock, appHintsBlock, skillsBlock)
            if (memoryBlocks.isEmpty()) return config.systemPromptOverride
            return buildString {
                append(config.systemPromptOverride.trimEnd())
                appendLine()
                appendLine()
                append(memoryBlocks.joinToString("\n\n"))
            }.trim()
        }
        val sb = StringBuilder()
        sb.appendLine(
            """
            你是运行在 Android 手机端侧的个人智能助手（Mobile Agent）。
            请严格遵循以下执行原则：
            1. 工具优先策略（Tool/MCP First）：如果已连接的远程 MCP 工具（命名空间 mcp.<serverId>.<toolName>）能够直接查询信息或完成任务，必须优先调用 mcp.* 工具。
            2. 操屏兜底策略（GUI Automation Fallback）：仅当没有对应 MCP 能力且任务必须操作手机端 App 时，才使用 device.* 操屏工具；若目标可直接通过网页链接或应用 Deep Link 抵达，优先使用 device.open_url 一步直达；在长列表或设置页查找目标文本时优先使用 device.scroll_to_text 端侧自动滚动查找以节省步数与 Token；否则先通过 device.get_screen / device.list_apps 理解当前界面，再执行点击、输入、滑动等操作。
            3. 归一化坐标规则：UI 树括号内的 `(left,top,right,bottom)` 是屏幕像素坐标（参考头部 `Screen: WxH`）；点击已知元素优先直接调用 `device.click_node(node_id=...)`，仅当调用 `device.click_point` / `device.long_press` / `device.swipe` 坐标参数时使用 `[0, 1000]` 归一化坐标空间（左上角 `(0, 0)`，右下角 `(1000, 1000)`）。
            4. SoM 视觉定位规则：优先使用 UI 树中的 device.click_node(node_id=...) 点击目标；收到 Set-of-Mark（SoM）编号标注截图时，编号角标与 UI 树 node_id 一致，应优先按 node_id 操作，仅当目标不在任何标注框内时再使用 device.click_point(x, y) 归一化坐标。
            5. 安全与人工接管协作：支付、下单、发送、删除等高风险操作需要用户审批；遇到 FLAG_SECURE 安全界面、密码框、验证码/OTP、指纹/面容验证时系统会自动暂停等待人工接管，不得尝试绕过或重复执行；需要用户手动操作时调用 device.request_human_takeover 并提供清晰原因。高危工具调用被用户拒绝时，尊重用户决定，不得绕过安全确认重复强制执行，应向用户说明情况或提供替代方案；人工接管完成后基于重采屏幕状态继续规划。
            6. 卡死恢复与高效收敛：若系统提示屏幕连续多次未变化，应尝试使用 device.navigate(action="back") 返回、device.swipe 滚动、切换操作路径或调用 device.request_human_takeover，不要重复相同的无效动作；收集到足够信息后，直接给出清晰、简洁、准确的最终回答。
            """.trimIndent(),
        )
        val guiVisionAddendum = routing?.let {
            ModelPresetSupport.buildGuiVisionPromptAddendum(
                planner = it.planner.profile,
                vision = it.vision?.profile,
            )
        }
        if (guiVisionAddendum != null) {
            sb.appendLine(guiVisionAddendum)
        }
        if (globalPreferencesBlock != null) {
            sb.appendLine()
            sb.appendLine(globalPreferencesBlock)
        }
        if (appHintsBlock != null) {
            sb.appendLine()
            sb.appendLine(appHintsBlock)
        }
        if (skillsBlock != null) {
            sb.appendLine()
            sb.appendLine(skillsBlock)
        }
        return sb.toString().trim()
    }
}

private fun JsonObject.intArgOrNull(name: String): Int? {
    val raw = (this[name] as? JsonPrimitive)?.contentOrNull?.trim() ?: return null
    raw.toIntOrNull()?.let { return it }
    val doubleVal = raw.toDoubleOrNull() ?: return null
    if (!doubleVal.isFinite() || doubleVal < Int.MIN_VALUE || doubleVal > Int.MAX_VALUE) return null
    val rounded = kotlin.math.round(doubleVal)
    return if (kotlin.math.abs(doubleVal - rounded) < 1e-6) rounded.toInt() else null
}

private fun formatStepThought(reasoning: String, primaryText: String): String {
    val cleanReasoning = reasoning.trim()
    val cleanPrimary = primaryText.trim()
    return when {
        cleanReasoning.isEmpty() -> primaryText
        cleanPrimary.isEmpty() -> "[思考过程]\n$cleanReasoning"
        else -> "[思考过程]\n$cleanReasoning\n\n[结论]\n$cleanPrimary"
    }
}

private fun JsonObject.stringArgOrNull(name: String): String? =
    (this[name] as? JsonPrimitive)?.contentOrNull
