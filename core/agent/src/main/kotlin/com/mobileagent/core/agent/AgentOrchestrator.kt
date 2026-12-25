package com.mobileagent.core.agent

import com.mobileagent.core.llm.LlmGateway
import com.mobileagent.core.model.AgentState
import com.mobileagent.core.model.ApprovalRequest
import com.mobileagent.core.model.ExecutionRun
import com.mobileagent.core.model.ExecutionStep
import com.mobileagent.core.model.ExecutionStepType
import com.mobileagent.core.model.LlmMessage
import com.mobileagent.core.model.LlmRequest
import com.mobileagent.core.model.LlmResponse
import com.mobileagent.core.model.LlmStreamEvent
import com.mobileagent.core.model.MemoryEntry
import com.mobileagent.core.model.MemoryScope
import com.mobileagent.core.model.ModelRoutingConfig
import com.mobileagent.core.model.SafetyDecision
import com.mobileagent.core.model.TokenUsage
import com.mobileagent.core.model.ToolCallRequest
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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

data class AgentRunConfig(
    val maxSteps: Int = 25,
    val systemPromptOverride: String? = null,
    val activeMcpServerIds: Set<String>? = null,
    val memories: List<MemoryEntry> = emptyList(),
)

sealed interface AgentRunEvent {
    data class StateChanged(
        val runId: String,
        val state: AgentState,
        val statusMessage: String,
    ) : AgentRunEvent

    data class TextDelta(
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

    data class RunFinished(
        val run: ExecutionRun,
        val finalAnswer: String?,
    ) : AgentRunEvent
}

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
    ): Flow<AgentRunEvent> = flow {
        val startedAt = System.currentTimeMillis()
        var totalUsage = TokenUsage()
        var stepIndex = 0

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

        val systemPrompt = buildSystemPrompt(config)
        val workingMessages = mutableListOf<LlmMessage>().apply {
            add(LlmMessage.system(systemPrompt))
            addAll(history)
            add(userMessage)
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

                val availableTools = toolRegistry.listDefinitions(config.activeMcpServerIds)
                emit(AgentRunEvent.StateChanged(runId, AgentState.PLANNING, "第 ${stepIndex + 1} 步：模型思考与规划中..."))

                val llmStart = System.currentTimeMillis()
                var completedResponse: LlmResponse? = null

                llmGateway.stream(
                    routing = routing,
                    request = LlmRequest(
                        messages = workingMessages.toList(),
                        tools = availableTools,
                    ),
                ).collect { streamEvent ->
                    currentCoroutineContext().ensureActive()
                    when (streamEvent) {
                        is LlmStreamEvent.TextDelta -> {
                            emit(AgentRunEvent.TextDelta(runId, stepIndex, streamEvent.delta))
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
                    val finalStep = ExecutionStep(
                        id = UUID.randomUUID().toString(),
                        runId = runId,
                        stepIndex = stepIndex,
                        stepType = ExecutionStepType.FINAL_ANSWER,
                        thoughtText = response.text,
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
                val planStep = ExecutionStep(
                    id = UUID.randomUUID().toString(),
                    runId = runId,
                    stepIndex = stepIndex,
                    stepType = ExecutionStepType.LLM_RESPONSE,
                    thoughtText = response.text.ifBlank {
                        "计划调用工具：${response.toolCalls.joinToString(", ") { it.name }}"
                    },
                    inputTokens = response.usage.inputTokens,
                    outputTokens = response.usage.outputTokens,
                    durationMs = llmDurationMs,
                )
                emit(AgentRunEvent.StepRecorded(planStep))
                stepIndex++

                workingMessages.add(LlmMessage.assistant(response.text, response.toolCalls))

                for (toolCall in response.toolCalls) {
                    currentCoroutineContext().ensureActive()
                    if (stepIndex >= config.maxSteps) {
                        break
                    }

                    val argsJson = json.encodeToString(JsonObject.serializer(), toolCall.arguments)
                    val agentTool = toolRegistry.getTool(toolCall.name)
                    if (agentTool == null) {
                        val missingContent = json.encodeToString(
                            JsonObject.serializer(),
                            buildJsonObject {
                                put("error", "TOOL_NOT_FOUND")
                                put("message", "未找到已注册的工具: ${toolCall.name}")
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
                        continue
                    }

                    val evaluation = safetyGuard.evaluate(
                        tool = agentTool.definition,
                        request = ToolCallRequest(toolCall.id, toolCall.name, toolCall.arguments),
                    )

                    val effectiveDecision: SafetyDecision = when (evaluation.decision) {
                        SafetyDecision.CONFIRM_REQUIRED -> {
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
                                continue
                            }
                            SafetyDecision.APPROVED
                        }

                        SafetyDecision.HUMAN_TAKEOVER -> {
                            val takeoverPayload = json.encodeToString(
                                JsonObject.serializer(),
                                buildJsonObject {
                                    put("status", "human_takeover_required")
                                    put("reason", evaluation.reason)
                                },
                            )
                            emit(
                                AgentRunEvent.StateChanged(
                                    runId = runId,
                                    state = AgentState.WAITING_HUMAN_TAKEOVER,
                                    statusMessage = evaluation.reason,
                                ),
                            )
                            val takeoverStep = ExecutionStep(
                                id = UUID.randomUUID().toString(),
                                runId = runId,
                                stepIndex = stepIndex,
                                stepType = ExecutionStepType.HUMAN_TAKEOVER,
                                toolName = toolCall.name,
                                toolArgsJson = argsJson,
                                toolResultJson = takeoverPayload,
                                safetyDecision = SafetyDecision.HUMAN_TAKEOVER,
                            )
                            emit(AgentRunEvent.StepRecorded(takeoverStep))
                            workingMessages.add(LlmMessage.toolResult(toolCall.id, toolCall.name, takeoverPayload))
                            stepIndex++
                            continue
                        }

                        else -> SafetyDecision.SAFE
                    }

                    emit(
                        AgentRunEvent.StateChanged(
                            runId = runId,
                            state = AgentState.EXECUTING_TOOL,
                            statusMessage = "正在调用工具：${toolCall.name}",
                        ),
                    )
                    val toolStart = System.currentTimeMillis()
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

                    val step = ExecutionStep(
                        id = UUID.randomUUID().toString(),
                        runId = runId,
                        stepIndex = stepIndex,
                        stepType = ExecutionStepType.TOOL_CALL,
                        toolName = toolCall.name,
                        toolArgsJson = argsJson,
                        toolResultJson = result.content,
                        thoughtText = evaluation.reason,
                        safetyDecision = effectiveDecision,
                        durationMs = toolDuration,
                    )
                    emit(AgentRunEvent.StepRecorded(step))
                    workingMessages.add(LlmMessage.toolResult(toolCall.id, toolCall.name, result.content))
                    stepIndex++
                }
            }
        } catch (ce: CancellationException) {
            withContext(NonCancellable) {
                val cancelledRun = buildRun(
                    status = AgentState.CANCELLED,
                    errorMessage = "任务已被用户停止",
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
        }
    }

    private fun buildSystemPrompt(config: AgentRunConfig): String {
        if (!config.systemPromptOverride.isNullOrBlank()) {
            return config.systemPromptOverride
        }
        val sb = StringBuilder()
        sb.appendLine(
            """
            你是运行在 Android 手机端侧的个人智能助手（Mobile Agent）。
            请严格遵循以下执行原则：
            1. 工具优先策略：如果已连接的远程 MCP 工具（命名空间 mcp.<serverId>.<toolName>）能够直接查询信息或完成任务，必须优先调用 MCP 工具。
            2. 安全协作：当高危工具调用被用户拒绝时，尊重用户的决定，不得绕过安全确认重复强制执行，应向用户说明情况或提供替代方案。
            3. 高效收敛：在收集到足够信息后，直接给出清晰、简洁、准确的最终回答。
            """.trimIndent(),
        )

        val globalMemories = config.memories.filter { it.enabled && it.scope == MemoryScope.GLOBAL }
        if (globalMemories.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("<user_preferences>")
            globalMemories.forEach { entry ->
                sb.appendLine("- ${entry.title}: ${entry.content}")
            }
            sb.appendLine("</user_preferences>")
        }

        val appHints = config.memories.filter { it.enabled && it.scope == MemoryScope.APP_HINT }
        if (appHints.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("<app_hints>")
            appHints.forEach { entry ->
                sb.appendLine("- [${entry.packageName ?: "app"}] ${entry.title}: ${entry.content}")
            }
            sb.appendLine("</app_hints>")
        }

        return sb.toString().trim()
    }
}
