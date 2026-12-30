package com.mobileagent.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
enum class AgentState {
    IDLE,
    PLANNING,
    EXECUTING_TOOL,
    EXECUTING_GUI,
    WAITING_APPROVAL,
    WAITING_HUMAN_TAKEOVER,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED;

    val isTerminal: Boolean
        get() = this == COMPLETED || this == FAILED || this == CANCELLED

    val isActive: Boolean
        get() = this != IDLE && !isTerminal
}

@Serializable
enum class SafetyDecision {
    SAFE,
    CONFIRM_REQUIRED,
    HUMAN_TAKEOVER,
    APPROVED,
    DENIED,
    BLOCKED,
}

@Serializable
data class ApprovalRequest(
    val id: String,
    val runId: String,
    val stepIndex: Int,
    val toolName: String,
    val arguments: JsonObject,
    val riskHint: ToolRiskHint,
    val reason: String,
    val serverId: String? = null,
)

@Serializable
data class ApprovalResponse(
    val requestId: String,
    val approved: Boolean,
    val reason: String? = null,
)

@Serializable
enum class TakeoverTriggerType {
    SECURE_SCREEN,
    PASSWORD_INPUT,
    CAPTCHA_OR_OTP,
    MODEL_REQUESTED,
}

@Serializable
data class TakeoverRequest(
    val id: String,
    val runId: String,
    val stepIndex: Int,
    val reason: String,
    val triggerType: TakeoverTriggerType = TakeoverTriggerType.MODEL_REQUESTED,
    val foregroundPackage: String? = null,
)

@Serializable
data class TakeoverResponse(
    val requestId: String,
    val resumed: Boolean,
    val userNote: String? = null,
)

@Serializable
enum class ExecutionStepType {
    PLANNING,
    LLM_RESPONSE,
    TOOL_CALL,
    SAFETY_CHECK,
    APPROVAL,
    HUMAN_TAKEOVER,
    ERROR,
    FINAL_ANSWER,
}

@Serializable
data class ExecutionStep(
    val id: String,
    val runId: String,
    val stepIndex: Int,
    val stepType: ExecutionStepType,
    val foregroundPackage: String? = null,
    val uiTreeSnapshot: String? = null,
    val screenshotPath: String? = null,
    val toolName: String? = null,
    val toolArgsJson: String? = null,
    val toolResultJson: String? = null,
    val thoughtText: String? = null,
    val safetyDecision: SafetyDecision? = null,
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    val durationMs: Long = 0L,
    val timestamp: Long = System.currentTimeMillis(),
)

@Serializable
data class ExecutionRun(
    val id: String,
    val sessionId: String,
    val status: AgentState,
    val plannerModel: String,
    val visionModel: String? = null,
    val totalInputTokens: Int = 0,
    val totalOutputTokens: Int = 0,
    val errorMessage: String? = null,
    val startedAt: Long = System.currentTimeMillis(),
    val finishedAt: Long? = null,
)

@Serializable
data class ChatSession(
    val id: String,
    val title: String,
    val activeMcpServerIds: List<String> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Serializable
data class ChatMessage(
    val id: String,
    val sessionId: String,
    val role: MessageRole,
    val content: String,
    val runId: String? = null,
    val timestamp: Long = System.currentTimeMillis(),
)

@Serializable
enum class MemoryScope {
    GLOBAL,
    APP_HINT,
}

@Serializable
data class MemoryEntry(
    val id: String,
    val scope: MemoryScope,
    val packageName: String? = null,
    val title: String,
    val content: String,
    val enabled: Boolean = true,
    val updatedAt: Long = System.currentTimeMillis(),
)

/**
 * Aggregated per-model token and execution statistics computed strictly from local Room runs.
 */
data class ModelTokenStat(
    val modelId: String,
    val runCount: Int,
    val inputTokens: Long,
    val outputTokens: Long,
) {
    val totalTokens: Long get() = inputTokens + outputTokens
}

/**
 * Local-only execution and token consumption overview shown on the diagnostics/automation screen.
 */
data class RunUsageOverview(
    val totalRuns: Int = 0,
    val completedRuns: Int = 0,
    val failedRuns: Int = 0,
    val cancelledRuns: Int = 0,
    val macroFastPathRuns: Int = 0,
    val totalInputTokens: Long = 0L,
    val totalOutputTokens: Long = 0L,
    val modelBreakdown: List<ModelTokenStat> = emptyList(),
) {
    val totalTokens: Long get() = totalInputTokens + totalOutputTokens

    val successRatePercent: Int
        get() {
            val finished = completedRuns + failedRuns
            return if (finished <= 0) 0 else ((completedRuns * 100.0) / finished).toInt().coerceIn(0, 100)
        }

    companion object {
        fun fromRuns(runs: List<ExecutionRun>): RunUsageOverview {
            if (runs.isEmpty()) return RunUsageOverview()
            var completed = 0
            var failed = 0
            var cancelled = 0
            var macroRuns = 0
            var inputSum = 0L
            var outputSum = 0L

            data class MutableAcc(var count: Int = 0, var input: Long = 0L, var output: Long = 0L)
            val byModel = LinkedHashMap<String, MutableAcc>()

            for (run in runs) {
                when (run.status) {
                    AgentState.COMPLETED -> completed++
                    AgentState.FAILED -> failed++
                    AgentState.CANCELLED -> cancelled++
                    else -> Unit
                }
                val isMacroOnly = run.plannerModel.startsWith("macro:") &&
                    run.totalInputTokens == 0 &&
                    run.totalOutputTokens == 0
                if (isMacroOnly) {
                    macroRuns++
                }
                val inTok = run.totalInputTokens.coerceAtLeast(0).toLong()
                val outTok = run.totalOutputTokens.coerceAtLeast(0).toLong()
                inputSum += inTok
                outputSum += outTok

                val modelKey = run.plannerModel.trim().ifEmpty { "unknown" }
                val acc = byModel.getOrPut(modelKey) { MutableAcc() }
                acc.count++
                acc.input += inTok
                acc.output += outTok
            }

            val breakdown = byModel.entries
                .map { (model, acc) ->
                    ModelTokenStat(
                        modelId = model,
                        runCount = acc.count,
                        inputTokens = acc.input,
                        outputTokens = acc.output,
                    )
                }
                .sortedWith(compareByDescending<ModelTokenStat> { it.totalTokens }.thenByDescending { it.runCount })

            return RunUsageOverview(
                totalRuns = runs.size,
                completedRuns = completed,
                failedRuns = failed,
                cancelledRuns = cancelled,
                macroFastPathRuns = macroRuns,
                totalInputTokens = inputSum,
                totalOutputTokens = outputSum,
                modelBreakdown = breakdown,
            )
        }
    }
}
