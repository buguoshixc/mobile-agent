package com.mobileagent.core.agent

import com.mobileagent.core.agent.device.DeviceActionOutcome
import com.mobileagent.core.agent.device.DeviceAutomationGateway
import com.mobileagent.core.agent.device.DeviceToolNames
import com.mobileagent.core.model.AgentState
import com.mobileagent.core.model.ApprovalRequest
import com.mobileagent.core.model.CompactUiNode
import com.mobileagent.core.model.ExecutionRun
import com.mobileagent.core.model.ExecutionStep
import com.mobileagent.core.model.ExecutionStepType
import com.mobileagent.core.model.LlmMessage
import com.mobileagent.core.model.MacroNodeSelector
import com.mobileagent.core.model.MacroPlan
import com.mobileagent.core.model.MacroScreenExpectation
import com.mobileagent.core.model.MacroStep
import com.mobileagent.core.model.MacroStepType
import com.mobileagent.core.model.ModelRoutingConfig
import com.mobileagent.core.model.SafetyDecision
import com.mobileagent.core.model.ScreenState
import com.mobileagent.core.model.TakeoverRequest
import com.mobileagent.core.model.TakeoverTriggerType
import com.mobileagent.core.model.ToolCallRequest
import com.mobileagent.core.model.ToolDefinition
import com.mobileagent.core.model.ToolRiskHint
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID
import kotlin.math.hypot

/**
 * Deterministic zero-token fast-path replay engine for solidified [MacroPlan] workflows.
 *
 * - Executes every macro step directly against [DeviceAutomationGateway] / [ToolRegistry] with
 *   ZERO LLM API calls when screens and target controls match expectations.
 * - Still enforces the full [SafetyGuard] risk check (approval dialogs & human takeover) and
 *   [RunPauseController] / coroutine cancellation (Emergency Stop) on every single step.
 * - If any step fails to find its target control, fails page verification, hits an unexpected
 *   ad/popup, or returns a tool error, it preserves all completed progress and seamlessly hands
 *   off to [AgentOrchestrator] (LLM fallback) to recover and complete the user's goal.
 */
class MacroReplayEngine(
    private val orchestrator: AgentOrchestrator,
    private val toolRegistry: ToolRegistry,
    private val safetyGuard: SafetyGuard = SafetyGuard(),
    private val json: Json = Json { prettyPrint = false; encodeDefaults = true; ignoreUnknownKeys = true },
) {

    fun replayWithAgentFallback(
        plan: MacroPlan,
        runId: String = UUID.randomUUID().toString(),
        sessionId: String,
        history: List<LlmMessage>,
        userGoal: String,
        routing: ModelRoutingConfig?,
        approvalHandler: ApprovalHandler,
        config: AgentRunConfig = AgentRunConfig(),
        onCancelled: (suspend (ExecutionRun) -> Unit)? = null,
        takeoverHandler: HumanTakeoverHandler? = null,
        pauseController: RunPauseController? = null,
        deviceGateway: DeviceAutomationGateway? = null,
        parameterValues: Map<String, String> = emptyMap(),
    ): Flow<AgentRunEvent> = flow {
        val resolvedParamMap = resolveParameterMap(plan, parameterValues)
        val startedAt = System.currentTimeMillis()
        var stepIndex = 0
        val completedSummaries = mutableListOf<String>()
        var latestScreen: ScreenState? = deviceGateway?.getLatestScreenState()

        fun buildMacroRun(
            status: AgentState,
            errorMessage: String? = null,
            finishedAt: Long? = null,
        ): ExecutionRun = ExecutionRun(
            id = runId,
            sessionId = sessionId,
            status = status,
            plannerModel = "macro:${plan.name}",
            visionModel = null,
            totalInputTokens = 0,
            totalOutputTokens = 0,
            errorMessage = errorMessage,
            startedAt = startedAt,
            finishedAt = finishedAt,
        )

        suspend fun awaitPauseIfNeeded() {
            pauseController?.awaitIfPaused(
                onPaused = {
                    emit(
                        AgentRunEvent.StateChanged(
                            runId = runId,
                            state = AgentState.PAUSED,
                            statusMessage = "快捷宏已暂停，点击继续恢复",
                        ),
                    )
                },
                onResumed = {
                    emit(
                        AgentRunEvent.StateChanged(
                            runId = runId,
                            state = AgentState.EXECUTING_GUI,
                            statusMessage = "快捷宏已恢复，继续重放...",
                        ),
                    )
                },
            )
        }

        suspend fun handleTakeover(
            reason: String,
            triggerType: TakeoverTriggerType,
            macroStep: MacroStep,
            argsJson: String,
            screen: ScreenState?,
        ): ScreenState? {
            val request = TakeoverRequest(
                id = UUID.randomUUID().toString(),
                runId = runId,
                stepIndex = stepIndex,
                reason = reason,
                triggerType = triggerType,
                foregroundPackage = screen?.foregroundApp?.packageName,
            )
            emit(AgentRunEvent.StateChanged(runId, AgentState.WAITING_HUMAN_TAKEOVER, request.reason))
            emit(AgentRunEvent.TakeoverRequested(request))
            emit(
                AgentRunEvent.StepRecorded(
                    ExecutionStep(
                        id = UUID.randomUUID().toString(),
                        runId = runId,
                        stepIndex = stepIndex,
                        stepType = ExecutionStepType.HUMAN_TAKEOVER,
                        foregroundPackage = screen?.foregroundApp?.packageName,
                        uiTreeSnapshot = screen?.buildAuditTreeSnapshot(),
                        screenshotPath = screen?.screenshotPath,
                        toolName = macroStep.toolName,
                        toolArgsJson = argsJson,
                        thoughtText = reason,
                        safetyDecision = SafetyDecision.HUMAN_TAKEOVER,
                    ),
                ),
            )
            stepIndex++

            if (takeoverHandler == null) {
                throw CancellationException("快捷宏触发人工接管但未配置接管处理器")
            }
            val response = takeoverHandler.requestTakeover(request)
            if (!response.resumed) {
                throw CancellationException("用户在人工接管阶段取消了任务")
            }
            val recaptured = deviceGateway?.captureScreen(
                includeVisual = false,
                runId = runId,
                stepIndex = stepIndex,
            )
            emit(AgentRunEvent.StateChanged(runId, AgentState.EXECUTING_GUI, "人工接管已完成，继续重放快捷宏..."))
            return recaptured ?: screen
        }

        var handoffReason: String? = null
        var failedMacroStepIdx = -1
        var handedOffToOrchestrator = false

        try {
            emit(
                AgentRunEvent.StateChanged(
                    runId = runId,
                    state = AgentState.EXECUTING_GUI,
                    statusMessage = "启动快捷宏「${plan.name}」（零 Token 快路径，共 ${plan.steps.size} 步）...",
                ),
            )

            macroLoop@ for ((idx, rawMacroStep) in plan.steps.withIndex()) {
                currentCoroutineContext().ensureActive()
                awaitPauseIfNeeded()

                val macroStep = applyParametersToStep(rawMacroStep, resolvedParamMap)

                val isGuiStep = macroStep.actionType != MacroStepType.MCP_TOOL
                if (isGuiStep && deviceGateway == null) {
                    failedMacroStepIdx = idx
                    handoffReason = "设备操屏网关不可用，无法执行宏步骤 #${idx + 1}"
                    break@macroLoop
                }

                // Refresh live screen before steps that depend on UI state or preCondition checks.
                val needsScreenBeforeStep = isGuiStep && (
                    macroStep.actionType == MacroStepType.CLICK_NODE ||
                        macroStep.actionType == MacroStepType.LONG_PRESS ||
                        macroStep.actionType == MacroStepType.INPUT_TEXT ||
                        macroStep.preCondition?.isEmpty == false
                    )
                if (needsScreenBeforeStep && deviceGateway != null) {
                    latestScreen = try {
                        deviceGateway.captureScreen(
                            includeVisual = false,
                            runId = runId,
                            stepIndex = stepIndex,
                        )
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        failedMacroStepIdx = idx
                        handoffReason = "第 ${idx + 1} 步采集屏幕失败：${e.message ?: e::class.simpleName}"
                        break@macroLoop
                    }
                    if (latestScreen?.isSecureScreen == true) {
                        latestScreen = handleTakeover(
                            reason = "当前界面受 FLAG_SECURE 保护，需人工接管完成操作",
                            triggerType = TakeoverTriggerType.SECURE_SCREEN,
                            macroStep = macroStep,
                            argsJson = "{}",
                            screen = latestScreen,
                        )
                    }
                }

                // Validate pre-condition (foreground package + page anchor labels).
                val preCheckError = validateExpectation(macroStep.preCondition, latestScreen)
                if (preCheckError != null) {
                    failedMacroStepIdx = idx
                    handoffReason = "第 ${idx + 1} 步页面校验失败：$preCheckError"
                    break@macroLoop
                }

                // Resolve target UI node if needed.
                var resolvedNode: CompactUiNode? = null
                if (macroStep.selector != null && isGuiStep) {
                    val selector = macroStep.selector!!
                    val screen = latestScreen
                    if (selector.hasSemanticLocator) {
                        resolvedNode = screen?.let { resolveTargetNode(selector, it) }
                        if (resolvedNode == null) {
                            failedMacroStepIdx = idx
                            val targetDesc = selector.label ?: selector.viewId ?: "目标控件"
                            handoffReason = "未在当前界面找到控件「$targetDesc」（可能出现广告弹窗或界面变化）"
                            break@macroLoop
                        }
                    } else if (selector.hasNormalizedCoordinates && screen != null) {
                        resolvedNode = screen.findSmallestNodeAtNormalizedPoint(
                            selector.normalizedX!!,
                            selector.normalizedY!!,
                        )
                    }
                }

                val args = buildToolArguments(macroStep, resolvedNode)
                val argsJson = json.encodeToString(JsonObject.serializer(), args)
                val toolDef = resolveToolDefinition(macroStep, config.activeMcpServerIds)
                if (toolDef == null) {
                    failedMacroStepIdx = idx
                    val isMcpDisabledForSession = macroStep.actionType == MacroStepType.MCP_TOOL &&
                        toolRegistry.getTool(macroStep.toolName)?.definition?.serverId?.let { sid ->
                            config.activeMcpServerIds != null && sid !in config.activeMcpServerIds
                        } == true
                    handoffReason = if (isMcpDisabledForSession) {
                        "工具 ${macroStep.toolName} 所属 MCP Server 未在当前会话启用"
                    } else {
                        "未找到宏步骤所需工具：${macroStep.toolName}"
                    }
                    break@macroLoop
                }

                // Enforce SafetyGuard on EVERY deterministic macro step!
                val guiContext = if (isGuiStep) {
                    GuiSafetyContext(
                        screenState = latestScreen,
                        targetNode = resolvedNode,
                        inputText = macroStep.textInput,
                        isSecureScreen = latestScreen?.isSecureScreen ?: false,
                    )
                } else {
                    null
                }
                val safetyEval = safetyGuard.evaluate(
                    tool = toolDef,
                    request = ToolCallRequest("macro_$idx", toolDef.name, args),
                    guiContext = guiContext,
                )

                if (safetyEval.decision == SafetyDecision.HUMAN_TAKEOVER) {
                    latestScreen = handleTakeover(
                        reason = safetyEval.reason,
                        triggerType = safetyEval.takeoverTriggerType ?: TakeoverTriggerType.MODEL_REQUESTED,
                        macroStep = macroStep,
                        argsJson = argsJson,
                        screen = latestScreen,
                    )
                    completedSummaries.add("第 ${idx + 1} 步（人工接管）：${macroStep.description.ifBlank { macroStep.toolName }}")
                    continue@macroLoop
                }

                if (safetyEval.decision == SafetyDecision.BLOCKED) {
                    emit(
                        AgentRunEvent.StepRecorded(
                            ExecutionStep(
                                id = UUID.randomUUID().toString(),
                                runId = runId,
                                stepIndex = stepIndex,
                                stepType = ExecutionStepType.SAFETY_CHECK,
                                foregroundPackage = latestScreen?.foregroundApp?.packageName,
                                uiTreeSnapshot = latestScreen?.buildAuditTreeSnapshot(),
                                screenshotPath = latestScreen?.screenshotPath,
                                toolName = toolDef.name,
                                toolArgsJson = argsJson,
                                toolResultJson = json.encodeToString(
                                    JsonObject.serializer(),
                                    buildJsonObject {
                                        put("status", "blocked_by_safety_policy")
                                        put("reason", safetyEval.reason)
                                    },
                                ),
                                thoughtText = "快捷宏步骤被安全策略硬拦截：${safetyEval.reason}",
                                safetyDecision = SafetyDecision.BLOCKED,
                            ),
                        ),
                    )
                    val blockedAnswer = "已中止快捷宏「${plan.name}」：安全策略拦截了第 ${idx + 1} 步（${safetyEval.reason}）"
                    emit(AgentRunEvent.StateChanged(runId, AgentState.FAILED, blockedAnswer))
                    emit(
                        AgentRunEvent.RunFinished(
                            run = buildMacroRun(
                                status = AgentState.FAILED,
                                errorMessage = safetyEval.reason,
                                finishedAt = System.currentTimeMillis(),
                            ),
                            finalAnswer = blockedAnswer,
                        ),
                    )
                    return@flow
                }

                var effectiveSafetyDecision = SafetyDecision.SAFE
                if (safetyEval.decision == SafetyDecision.CONFIRM_REQUIRED) {
                    val approvalReq = ApprovalRequest(
                        id = UUID.randomUUID().toString(),
                        runId = runId,
                        stepIndex = stepIndex,
                        toolName = toolDef.name,
                        arguments = args,
                        riskHint = safetyEval.effectiveRisk,
                        reason = safetyEval.reason,
                        serverId = toolDef.serverId,
                    )
                    emit(
                        AgentRunEvent.StateChanged(
                            runId = runId,
                            state = AgentState.WAITING_APPROVAL,
                            statusMessage = "快捷宏等待高危确认：${macroStep.description.ifBlank { toolDef.name }}",
                        ),
                    )
                    emit(AgentRunEvent.ApprovalRequested(approvalReq))
                    val approvalStart = System.currentTimeMillis()
                    val resp = approvalHandler.requestApproval(approvalReq)
                    val approvalDuration = (System.currentTimeMillis() - approvalStart).coerceAtLeast(1L)

                    if (!resp.approved) {
                        val denyReason = resp.reason?.takeIf { it.isNotBlank() } ?: "用户拒绝了快捷宏中的高危操作"
                        emit(
                            AgentRunEvent.StepRecorded(
                                ExecutionStep(
                                    id = UUID.randomUUID().toString(),
                                    runId = runId,
                                    stepIndex = stepIndex,
                                    stepType = ExecutionStepType.APPROVAL,
                                    foregroundPackage = latestScreen?.foregroundApp?.packageName,
                                    uiTreeSnapshot = latestScreen?.buildAuditTreeSnapshot(),
                                    screenshotPath = latestScreen?.screenshotPath,
                                    toolName = toolDef.name,
                                    toolArgsJson = argsJson,
                                    toolResultJson = json.encodeToString(
                                        JsonObject.serializer(),
                                        buildJsonObject {
                                            put("status", "denied_by_user")
                                            put("reason", denyReason)
                                        },
                                    ),
                                    thoughtText = "快捷宏高危操作被用户拒绝：${safetyEval.reason}",
                                    safetyDecision = SafetyDecision.DENIED,
                                    durationMs = approvalDuration,
                                ),
                            ),
                        )
                        val denialAnswer = "已中止快捷宏「${plan.name}」：$denyReason"
                        emit(AgentRunEvent.StateChanged(runId, AgentState.COMPLETED, denialAnswer))
                        emit(
                            AgentRunEvent.RunFinished(
                                run = buildMacroRun(
                                    status = AgentState.COMPLETED,
                                    finishedAt = System.currentTimeMillis(),
                                ),
                                finalAnswer = denialAnswer,
                            ),
                        )
                        return@flow
                    }
                    effectiveSafetyDecision = SafetyDecision.APPROVED
                }

                currentCoroutineContext().ensureActive()
                awaitPauseIfNeeded()

                emit(
                    AgentRunEvent.StateChanged(
                        runId = runId,
                        state = if (isGuiStep) AgentState.EXECUTING_GUI else AgentState.EXECUTING_TOOL,
                        statusMessage = "宏重放 ${idx + 1}/${plan.steps.size}：${macroStep.description.ifBlank { macroStep.toolName }}",
                    ),
                )

                val stepStart = System.currentTimeMillis()
                val executionOutcome = executeMacroStep(
                    macroStep = macroStep,
                    resolvedNode = resolvedNode,
                    args = args,
                    deviceGateway = deviceGateway,
                    activeMcpServerIds = config.activeMcpServerIds,
                    runId = runId,
                    stepIndex = stepIndex,
                )
                val stepDuration = (System.currentTimeMillis() - stepStart).coerceAtLeast(1L)

                if (executionOutcome.updatedScreen != null) {
                    latestScreen = executionOutcome.updatedScreen
                }

                emit(
                    AgentRunEvent.StepRecorded(
                        ExecutionStep(
                            id = UUID.randomUUID().toString(),
                            runId = runId,
                            stepIndex = stepIndex,
                            stepType = ExecutionStepType.TOOL_CALL,
                            foregroundPackage = latestScreen?.foregroundApp?.packageName,
                            uiTreeSnapshot = latestScreen?.buildAuditTreeSnapshot(),
                            screenshotPath = latestScreen?.screenshotPath,
                            toolName = macroStep.toolName,
                            toolArgsJson = argsJson,
                            toolResultJson = executionOutcome.resultJson,
                            thoughtText = "[Macro Fast-Path ${idx + 1}/${plan.steps.size}] ${macroStep.description}",
                            safetyDecision = effectiveSafetyDecision,
                            inputTokens = 0,
                            outputTokens = 0,
                            durationMs = stepDuration,
                        ),
                    ),
                )
                stepIndex++

                if (!executionOutcome.success) {
                    failedMacroStepIdx = idx
                    handoffReason = "第 ${idx + 1} 步执行失败：${executionOutcome.message}"
                    break@macroLoop
                }

                if (latestScreen?.isSecureScreen == true) {
                    latestScreen = handleTakeover(
                        reason = "当前界面受 FLAG_SECURE 保护，需人工接管完成操作",
                        triggerType = TakeoverTriggerType.SECURE_SCREEN,
                        macroStep = macroStep,
                        argsJson = argsJson,
                        screen = latestScreen,
                    )
                }

                val postCheckError = validateExpectation(macroStep.postExpectation, latestScreen)
                if (postCheckError != null) {
                    failedMacroStepIdx = idx
                    handoffReason = "第 ${idx + 1} 步执行后页面校验不通过：$postCheckError"
                    break@macroLoop
                }

                completedSummaries.add("第 ${idx + 1} 步已完成：${macroStep.description.ifBlank { macroStep.toolName }}")
            }

            // Fast-path succeeded completely — zero LLM tokens used!
            if (handoffReason == null) {
                val finalAnswer = "已通过快捷宏「${plan.name}」快速完成全部 ${plan.steps.size} 步操作（零 Token 消耗）。"
                emit(
                    AgentRunEvent.StepRecorded(
                        ExecutionStep(
                            id = UUID.randomUUID().toString(),
                            runId = runId,
                            stepIndex = stepIndex,
                            stepType = ExecutionStepType.FINAL_ANSWER,
                            foregroundPackage = latestScreen?.foregroundApp?.packageName,
                            thoughtText = finalAnswer,
                            inputTokens = 0,
                            outputTokens = 0,
                        ),
                    ),
                )
                emit(AgentRunEvent.StateChanged(runId, AgentState.COMPLETED, "快捷宏执行完成"))
                emit(
                    AgentRunEvent.RunFinished(
                        run = buildMacroRun(
                            status = AgentState.COMPLETED,
                            finishedAt = System.currentTimeMillis(),
                        ),
                        finalAnswer = finalAnswer,
                    ),
                )
                return@flow
            }

            // Deterministic fast-path diverged -> seamlessly hand off to LLM Agent with preserved progress!
            val reason = handoffReason!!
            if (routing == null) {
                val noModelMsg = "快捷宏在第 ${failedMacroStepIdx + 1} 步中断（$reason），且未配置大模型用于自动纠偏。"
                emit(
                    AgentRunEvent.StepRecorded(
                        ExecutionStep(
                            id = UUID.randomUUID().toString(),
                            runId = runId,
                            stepIndex = stepIndex,
                            stepType = ExecutionStepType.ERROR,
                            foregroundPackage = latestScreen?.foregroundApp?.packageName,
                            thoughtText = noModelMsg,
                        ),
                    ),
                )
                emit(AgentRunEvent.StateChanged(runId, AgentState.FAILED, noModelMsg))
                emit(
                    AgentRunEvent.RunFinished(
                        run = buildMacroRun(
                            status = AgentState.FAILED,
                            errorMessage = noModelMsg,
                            finishedAt = System.currentTimeMillis(),
                        ),
                        finalAnswer = null,
                    ),
                )
                return@flow
            }

            emit(
                AgentRunEvent.MacroHandoff(
                    runId = runId,
                    macroName = plan.name,
                    reason = reason,
                ),
            )
            emit(
                AgentRunEvent.StateChanged(
                    runId = runId,
                    state = AgentState.PLANNING,
                    statusMessage = "快捷宏第 ${failedMacroStepIdx + 1} 步异常，已无缝交由 LLM Agent 接管纠偏...",
                ),
            )
            emit(
                AgentRunEvent.StepRecorded(
                    ExecutionStep(
                        id = UUID.randomUUID().toString(),
                        runId = runId,
                        stepIndex = stepIndex,
                        stepType = ExecutionStepType.PLANNING,
                        foregroundPackage = latestScreen?.foregroundApp?.packageName,
                        uiTreeSnapshot = latestScreen?.buildAuditTreeSnapshot(),
                        thoughtText = "快捷宏自动交接给 LLM 纠偏：$reason（已完成 ${completedSummaries.size}/${plan.steps.size} 步）",
                    ),
                ),
            )
            stepIndex++

            val handoffPrompt = buildHandoffUserMessage(
                plan = plan,
                userGoal = userGoal,
                completedSummaries = completedSummaries,
                failedStepIndex = failedMacroStepIdx,
                failureReason = reason,
                latestScreen = latestScreen,
                resolvedParameters = resolvedParamMap,
            )

            handedOffToOrchestrator = true
            orchestrator.run(
                runId = runId,
                sessionId = sessionId,
                history = history,
                userMessage = LlmMessage.user(handoffPrompt),
                routing = routing,
                approvalHandler = approvalHandler,
                config = config.copy(
                    maxSteps = maxOf(config.maxSteps, stepIndex + MIN_HANDOFF_RECOVERY_STEPS),
                    startingStepIndex = stepIndex,
                    startedAtOverride = startedAt,
                    initialForegroundPackage = latestScreen?.foregroundApp?.packageName
                        ?: config.initialForegroundPackage,
                ),
                onCancelled = onCancelled,
                takeoverHandler = takeoverHandler,
                pauseController = pauseController,
                deviceGateway = deviceGateway,
            ).collect { event ->
                emit(event)
            }
        } catch (ce: CancellationException) {
            if (!handedOffToOrchestrator) {
                withContext(NonCancellable) {
                    val cancelledRun = buildMacroRun(
                        status = AgentState.CANCELLED,
                        errorMessage = ce.message?.takeIf { it.isNotBlank() } ?: "任务已被用户停止",
                        finishedAt = System.currentTimeMillis(),
                    )
                    onCancelled?.invoke(cancelledRun)
                }
            }
            throw ce
        } catch (e: Exception) {
            val errMsg = e.message ?: e::class.simpleName ?: "快捷宏执行异常"
            emit(
                AgentRunEvent.StepRecorded(
                    ExecutionStep(
                        id = UUID.randomUUID().toString(),
                        runId = runId,
                        stepIndex = stepIndex,
                        stepType = ExecutionStepType.ERROR,
                        foregroundPackage = latestScreen?.foregroundApp?.packageName,
                        thoughtText = errMsg,
                    ),
                ),
            )
            emit(AgentRunEvent.StateChanged(runId, AgentState.FAILED, "快捷宏执行失败：$errMsg"))
            emit(
                AgentRunEvent.RunFinished(
                    run = buildMacroRun(
                        status = AgentState.FAILED,
                        errorMessage = errMsg,
                        finishedAt = System.currentTimeMillis(),
                    ),
                    finalAnswer = null,
                ),
            )
        } finally {
            deviceGateway?.updateRunContext(runId = null, stepIndex = null)
        }
    }

    internal fun resolveTargetNode(
        selector: MacroNodeSelector,
        screen: ScreenState,
    ): CompactUiNode? {
        val nodes = screen.compactNodes
        if (nodes.isEmpty()) return null

        val targetViewId = selector.viewId?.trim()?.takeIf { it.isNotEmpty() }
        if (targetViewId != null) {
            val targetSuffix = targetViewId.substringAfterLast('/')
            val viewIdMatches = nodes.filter { node ->
                val vid = node.viewId?.trim().orEmpty()
                vid.isNotEmpty() && (
                    vid.equals(targetViewId, ignoreCase = true) ||
                        (targetSuffix.isNotEmpty() &&
                            vid.substringAfterLast('/').equals(targetSuffix, ignoreCase = true))
                    )
            }
            if (viewIdMatches.isNotEmpty()) {
                return pickClosestNode(viewIdMatches, selector)
            }
        }

        val targetLabel = selector.label?.trim()?.takeIf { it.isNotEmpty() }
        if (targetLabel != null) {
            val exactMatches = nodes.filter { it.label.trim().equals(targetLabel, ignoreCase = true) }
            if (exactMatches.isNotEmpty()) {
                return pickClosestNode(exactMatches, selector)
            }
            val interactiveContains = nodes.filter {
                it.isInteractive && it.label.trim().contains(targetLabel, ignoreCase = true)
            }
            if (interactiveContains.isNotEmpty()) {
                return pickClosestNode(interactiveContains, selector)
            }
        }
        return null
    }

    private fun pickClosestNode(
        candidates: List<CompactUiNode>,
        selector: MacroNodeSelector,
    ): CompactUiNode {
        if (candidates.size == 1) return candidates.first()
        val roleFiltered = selector.role?.let { role ->
            candidates.filter { it.role.equals(role, ignoreCase = true) }.takeIf { it.isNotEmpty() }
        } ?: candidates
        val nx = selector.normalizedX
        val ny = selector.normalizedY
        if (nx == null || ny == null) return roleFiltered.first()
        return roleFiltered.minByOrNull { node ->
            hypot(
                (node.normalizedBounds.centerX - nx).toDouble(),
                (node.normalizedBounds.centerY - ny).toDouble(),
            )
        } ?: roleFiltered.first()
    }

    internal fun validateExpectation(
        expectation: MacroScreenExpectation?,
        screen: ScreenState?,
    ): String? {
        if (expectation == null || expectation.isEmpty || screen == null) return null
        val expectedPkg = expectation.expectedPackageName?.trim()?.takeIf { it.isNotEmpty() }
        val actualPkg = screen.foregroundApp?.packageName?.trim()?.takeIf { it.isNotEmpty() }
        if (expectedPkg != null && actualPkg != null && !expectedPkg.equals(actualPkg, ignoreCase = true)) {
            return "当前前台应用为 $actualPkg，与预期 $expectedPkg 不符"
        }
        if (expectation.requiredViewIds.isNotEmpty()) {
            val existingIds = screen.compactNodes.mapNotNull { it.viewId?.trim() }.toSet()
            val missingId = expectation.requiredViewIds.firstOrNull { req ->
                existingIds.none { it.equals(req, ignoreCase = true) }
            }
            if (missingId != null) {
                return "当前页面缺少预期控件标识 $missingId"
            }
        }
        if (expectation.requiredNodeLabels.isNotEmpty()) {
            val labels = screen.compactNodes.map { it.label.trim() }.filter { it.isNotEmpty() }
            val hasAnyAnchor = expectation.requiredNodeLabels.any { req ->
                labels.any { it.contains(req, ignoreCase = true) }
            }
            if (!hasAnyAnchor && labels.isNotEmpty()) {
                return "当前页面未检测到预期特征元素（${expectation.requiredNodeLabels.joinToString("/")}）"
            }
        }
        return null
    }

    private fun resolveToolDefinition(
        macroStep: MacroStep,
        activeMcpServerIds: Set<String>?,
    ): ToolDefinition? {
        val registered = toolRegistry.getTool(macroStep.toolName)?.definition
        if (registered != null) {
            if (macroStep.actionType == MacroStepType.MCP_TOOL &&
                activeMcpServerIds != null &&
                registered.serverId != null &&
                registered.serverId !in activeMcpServerIds
            ) {
                return null
            }
            return registered
        }
        if (macroStep.actionType == MacroStepType.MCP_TOOL) return null
        val hint = when (macroStep.actionType) {
            MacroStepType.WAIT -> ToolRiskHint.READ_ONLY
            else -> ToolRiskHint.MUTATING
        }
        return ToolDefinition(
            name = macroStep.toolName,
            description = macroStep.description,
            inputSchema = JsonObject(emptyMap()),
            riskHint = hint,
            source = ToolSource.DEVICE,
        )
    }

    private fun buildToolArguments(
        step: MacroStep,
        resolvedNode: CompactUiNode?,
    ): JsonObject = when (step.actionType) {
        MacroStepType.OPEN_APP -> buildJsonObject {
            put("package_name", step.packageName.orEmpty())
        }

        MacroStepType.OPEN_URL -> buildJsonObject {
            put("url", step.url.orEmpty())
        }

        MacroStepType.CLICK_NODE -> buildJsonObject {
            if (resolvedNode != null) {
                put("node_id", resolvedNode.nodeId)
            }
        }

        MacroStepType.CLICK_POINT -> buildJsonObject {
            put("x", step.selector?.normalizedX ?: 0)
            put("y", step.selector?.normalizedY ?: 0)
        }

        MacroStepType.LONG_PRESS -> buildJsonObject {
            if (resolvedNode != null) {
                put("node_id", resolvedNode.nodeId)
            } else {
                step.selector?.normalizedX?.let { put("x", it) }
                step.selector?.normalizedY?.let { put("y", it) }
            }
            put("duration_ms", step.durationMs ?: 600L)
        }

        MacroStepType.INPUT_TEXT -> buildJsonObject {
            put("text", step.textInput.orEmpty())
            if (resolvedNode != null) {
                put("node_id", resolvedNode.nodeId)
            }
            put("submit", step.submit)
        }

        MacroStepType.SWIPE -> buildJsonObject {
            step.swipeDirection?.let { put("direction", it) }
            step.swipeStartX?.let { put("start_x", it) }
            step.swipeStartY?.let { put("start_y", it) }
            step.swipeEndX?.let { put("end_x", it) }
            step.swipeEndY?.let { put("end_y", it) }
            put("duration_ms", step.durationMs ?: 350L)
        }

        MacroStepType.SCROLL_TO_TEXT -> buildJsonObject {
            put("text", step.targetText.orEmpty())
            put("direction", step.swipeDirection ?: "up")
            put("max_swipes", step.maxSwipes ?: 5)
        }

        MacroStepType.NAVIGATE -> buildJsonObject {
            put("action", step.navigateAction ?: "back")
        }

        MacroStepType.WAIT -> buildJsonObject {
            put("seconds", step.waitSeconds ?: 1.0)
        }

        MacroStepType.MCP_TOOL -> {
            val raw = step.mcpArgumentsJson
            if (raw.isNullOrBlank()) {
                JsonObject(emptyMap())
            } else {
                runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
                    ?: JsonObject(emptyMap())
            }
        }
    }

    private data class StepExecOutcome(
        val success: Boolean,
        val message: String,
        val resultJson: String,
        val updatedScreen: ScreenState? = null,
    )

    private suspend fun executeMacroStep(
        macroStep: MacroStep,
        resolvedNode: CompactUiNode?,
        args: JsonObject,
        deviceGateway: DeviceAutomationGateway?,
        activeMcpServerIds: Set<String>?,
        runId: String,
        stepIndex: Int,
    ): StepExecOutcome {
        if (macroStep.actionType == MacroStepType.MCP_TOOL) {
            val tool = toolRegistry.getTool(macroStep.toolName)
                ?: return StepExecOutcome(
                    success = false,
                    message = "MCP 工具未连接：${macroStep.toolName}",
                    resultJson = """{"success":false,"error":"TOOL_NOT_FOUND"}""",
                )
            val serverId = tool.definition.serverId
            if (activeMcpServerIds != null && serverId != null && serverId !in activeMcpServerIds) {
                return StepExecOutcome(
                    success = false,
                    message = "工具 ${macroStep.toolName} 所属 MCP Server 未在当前会话启用",
                    resultJson = """{"success":false,"error":"TOOL_DISABLED_FOR_SESSION"}""",
                )
            }
            val result = try {
                tool.execute("macro_${stepIndex}", args)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                return StepExecOutcome(
                    success = false,
                    message = e.message ?: "MCP 工具调用异常",
                    resultJson = """{"success":false,"error":"MCP_EXCEPTION"}""",
                )
            }
            return StepExecOutcome(
                success = !result.isError,
                message = if (result.isError) result.content else "MCP 调用成功",
                resultJson = result.content,
            )
        }

        val gateway = deviceGateway
            ?: return StepExecOutcome(false, "操屏网关未初始化", """{"success":false}""")
        gateway.updateRunContext(runId = runId, stepIndex = stepIndex)

        val outcome: DeviceActionOutcome = try {
            when (macroStep.actionType) {
                MacroStepType.OPEN_APP -> gateway.openApp(macroStep.packageName.orEmpty())
                MacroStepType.OPEN_URL -> gateway.openUrl(macroStep.url.orEmpty())
                MacroStepType.CLICK_NODE -> {
                    val targetId = resolvedNode?.nodeId
                        ?: return StepExecOutcome(false, "未找到目标节点", """{"success":false}""")
                    gateway.clickNode(targetId)
                }

                MacroStepType.CLICK_POINT -> gateway.clickPoint(
                    normX = macroStep.selector?.normalizedX ?: 0,
                    normY = macroStep.selector?.normalizedY ?: 0,
                )

                MacroStepType.LONG_PRESS -> gateway.longPress(
                    nodeId = resolvedNode?.nodeId,
                    normX = if (resolvedNode == null) macroStep.selector?.normalizedX else null,
                    normY = if (resolvedNode == null) macroStep.selector?.normalizedY else null,
                    durationMs = macroStep.durationMs ?: 600L,
                )

                MacroStepType.INPUT_TEXT -> gateway.inputText(
                    text = macroStep.textInput.orEmpty(),
                    nodeId = resolvedNode?.nodeId,
                    submit = macroStep.submit,
                )

                MacroStepType.SWIPE -> gateway.swipe(
                    direction = macroStep.swipeDirection,
                    startX = macroStep.swipeStartX,
                    startY = macroStep.swipeStartY,
                    endX = macroStep.swipeEndX,
                    endY = macroStep.swipeEndY,
                    durationMs = macroStep.durationMs ?: 350L,
                )

                MacroStepType.SCROLL_TO_TEXT -> {
                    val scrollOutcome = gateway.scrollToText(
                        text = macroStep.targetText.orEmpty(),
                        direction = macroStep.swipeDirection ?: "up",
                        maxSwipes = macroStep.maxSwipes ?: 5,
                    )
                    DeviceActionOutcome(
                        success = scrollOutcome.success && scrollOutcome.found,
                        message = scrollOutcome.message,
                        updatedScreen = scrollOutcome.updatedScreen,
                    )
                }

                MacroStepType.NAVIGATE -> gateway.navigate(macroStep.navigateAction ?: "back")
                MacroStepType.WAIT -> gateway.waitSeconds(macroStep.waitSeconds ?: 1.0)
                MacroStepType.MCP_TOOL -> error("unreachable")
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            return StepExecOutcome(
                success = false,
                message = e.message ?: e::class.simpleName ?: "设备操作异常",
                resultJson = json.encodeToString(
                    JsonObject.serializer(),
                    buildJsonObject {
                        put("success", false)
                        put("error", "DEVICE_EXCEPTION")
                        put("message", e.message ?: e::class.simpleName ?: "设备操作异常")
                    },
                ),
            )
        }

        val payload = json.encodeToString(
            JsonObject.serializer(),
            buildJsonObject {
                put("success", outcome.success)
                put("message", outcome.message)
                put("foregroundPackage", outcome.updatedScreen?.foregroundApp?.packageName ?: "")
            },
        )
        return StepExecOutcome(
            success = outcome.success,
            message = outcome.message,
            resultJson = payload,
            updatedScreen = outcome.updatedScreen,
        )
    }

    private fun buildHandoffUserMessage(
        plan: MacroPlan,
        userGoal: String,
        completedSummaries: List<String>,
        failedStepIndex: Int,
        failureReason: String,
        latestScreen: ScreenState?,
        resolvedParameters: Map<String, String> = emptyMap(),
    ): String = buildString {
        appendLine("【快捷宏自动交接（Macro Handoff）】")
        appendLine("用户原始目标：${userGoal.ifBlank { plan.originalGoal.ifBlank { plan.name } }}")
        appendLine("正在执行的快捷宏：「${plan.name}」（共 ${plan.steps.size} 步）")
        if (resolvedParameters.isNotEmpty()) {
            appendLine(
                "本次运行参数：${resolvedParameters.entries.joinToString(", ") { "${it.key}=${it.value}" }}",
            )
        }
        appendLine()
        if (completedSummaries.isNotEmpty()) {
            appendLine("已确定性完成的步骤（请勿重复执行）：")
            completedSummaries.forEach { appendLine("- $it") }
            appendLine()
        }
        val failedStep = plan.steps.getOrNull(failedStepIndex)
        appendLine("中断位置：第 ${failedStepIndex + 1} 步（${failedStep?.description ?: failedStep?.toolName ?: "未知"}）")
        appendLine("中断原因：$failureReason")
        appendLine()
        val remaining = plan.steps.drop(failedStepIndex)
        if (remaining.isNotEmpty()) {
            appendLine("剩余待完成步骤参考：")
            remaining.forEachIndexed { offset, step ->
                appendLine("${failedStepIndex + offset + 1}. ${step.description.ifBlank { step.toolName }}")
            }
            appendLine()
        }
        latestScreen?.let { screen ->
            appendLine("当前实时屏幕状态：")
            appendLine("前台应用：${screen.foregroundApp?.packageName ?: "unknown"}")
            if (screen.compactTreeText.isNotBlank()) {
                appendLine(screen.compactTreeText.take(2500))
            }
        }
        appendLine()
        append("请基于当前界面直接处理弹窗/异常并继续完成剩余目标；若需重新查看界面可调用 device.get_screen。")
    }

    internal fun resolveParameterMap(
        plan: MacroPlan,
        overrides: Map<String, String>,
    ): Map<String, String> {
        if (plan.parameters.isEmpty() && overrides.isEmpty()) return emptyMap()
        val resolved = LinkedHashMap<String, String>()
        for (param in plan.parameters) {
            val overrideValue = overrides[param.key]?.takeIf { it.isNotEmpty() }
            resolved[param.key] = overrideValue ?: param.defaultValue
        }
        for ((k, v) in overrides) {
            if (k.isNotBlank() && k !in resolved) {
                resolved[k] = v
            }
        }
        return resolved
    }

    internal fun substituteTemplateText(
        template: String,
        params: Map<String, String>,
    ): String {
        if (params.isEmpty() || !template.contains("{{")) return template
        return TEMPLATE_PLACEHOLDER_REGEX.replace(template) { match ->
            val key = match.groupValues[1].trim()
            params[key] ?: match.value
        }
    }

    internal fun substituteJsonTemplates(
        rawJson: String,
        params: Map<String, String>,
    ): String {
        if (params.isEmpty() || !rawJson.contains("{{")) return rawJson
        val parsed = runCatching { json.parseToJsonElement(rawJson) }.getOrNull() ?: return rawJson
        val replaced = substituteJsonElement(parsed, params)
        return json.encodeToString(JsonElement.serializer(), replaced)
    }

    private fun substituteJsonElement(
        element: JsonElement,
        params: Map<String, String>,
    ): JsonElement = when (element) {
        is JsonObject -> JsonObject(element.mapValues { (_, v) -> substituteJsonElement(v, params) })
        is JsonArray -> JsonArray(element.map { substituteJsonElement(it, params) })
        is JsonPrimitive -> if (element.isString) {
            JsonPrimitive(substituteTemplateText(element.content, params))
        } else {
            element
        }
    }

    private fun applyParametersToStep(
        step: MacroStep,
        params: Map<String, String>,
    ): MacroStep {
        if (params.isEmpty()) return step
        return step.copy(
            description = substituteTemplateText(step.description, params),
            textInput = step.textInput?.let { substituteTemplateText(it, params) },
            targetText = step.targetText?.let { substituteTemplateText(it, params) },
            url = step.url?.let { substituteTemplateText(it, params) },
            mcpArgumentsJson = step.mcpArgumentsJson?.let { substituteJsonTemplates(it, params) },
        )
    }

    private companion object {
        const val MIN_HANDOFF_RECOVERY_STEPS = 6
        val TEMPLATE_PLACEHOLDER_REGEX = Regex("""\{\{\s*([A-Za-z0-9_.\-\u4e00-\u9fa5]+)\s*}}""")
    }
}
