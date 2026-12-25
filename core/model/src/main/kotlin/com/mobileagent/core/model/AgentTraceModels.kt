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
