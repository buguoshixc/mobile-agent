package com.mobileagent.core.model

import kotlinx.serialization.Serializable

/**
 * Structured reusable Skill package extending the v0.1 lightweight memory system.
 * Combines trigger matching (keywords + Android package names), Markdown operational guidelines,
 * optional associated MCP tool names, and an optional deterministic [MacroPlan] for zero-token
 * fast-path replay with automatic LLM agent handoff on failure.
 */
@Serializable
data class SkillDefinition(
    val id: String,
    val name: String,
    val description: String = "",
    val triggerKeywords: List<String> = emptyList(),
    val packageNames: List<String> = emptyList(),
    val instructionsMarkdown: String = "",
    val mcpTools: List<String> = emptyList(),
    val macroPlan: MacroPlan? = null,
    val enabled: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
) {
    val hasMacro: Boolean
        get() = macroPlan != null && macroPlan.steps.isNotEmpty()
}

/**
 * Wrapper used for exporting/importing one or multiple skills in JSON format.
 */
@Serializable
data class SkillBundle(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val exportedAt: Long = System.currentTimeMillis(),
    val skills: List<SkillDefinition>,
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

@Serializable
enum class MacroStepType {
    OPEN_APP,
    OPEN_URL,
    CLICK_NODE,
    CLICK_POINT,
    LONG_PRESS,
    INPUT_TEXT,
    SWIPE,
    SCROLL_TO_TEXT,
    NAVIGATE,
    WAIT,
    MCP_TOOL,
}

/**
 * Reusable template parameter for a parameterized [MacroPlan] (referenced via `{{key}}` inside
 * `textInput`, `url`, or `mcpArgumentsJson`).
 */
@Serializable
data class MacroParameter(
    val key: String,
    val label: String,
    val defaultValue: String = "",
    val description: String = "",
)

/**
 * Deterministic UI target selector extracted from an execution trace.
 * During replay, [MacroReplayEngine] resolves targets by viewId -> exact label -> fuzzy label
 * before falling back to normalized coordinates (only when no semantic selector exists).
 */
@Serializable
data class MacroNodeSelector(
    val label: String? = null,
    val viewId: String? = null,
    val role: String? = null,
    val className: String? = null,
    val normalizedX: Int? = null,
    val normalizedY: Int? = null,
) {
    val hasSemanticLocator: Boolean
        get() = !viewId.isNullOrBlank() || !label.isNullOrBlank()

    val hasNormalizedCoordinates: Boolean
        get() = normalizedX != null && normalizedY != null
}

/**
 * Lightweight screen verification anchor checked before or after a deterministic macro step.
 */
@Serializable
data class MacroScreenExpectation(
    val expectedPackageName: String? = null,
    val requiredNodeLabels: List<String> = emptyList(),
    val requiredViewIds: List<String> = emptyList(),
) {
    val isEmpty: Boolean
        get() = expectedPackageName.isNullOrBlank() &&
            requiredNodeLabels.isEmpty() &&
            requiredViewIds.isEmpty()
}

@Serializable
data class MacroStep(
    val stepIndex: Int,
    val actionType: MacroStepType,
    val toolName: String,
    val description: String = "",
    val packageName: String? = null,
    val url: String? = null,
    val selector: MacroNodeSelector? = null,
    val textInput: String? = null,
    val submit: Boolean = false,
    val swipeDirection: String? = null,
    val swipeStartX: Int? = null,
    val swipeStartY: Int? = null,
    val swipeEndX: Int? = null,
    val swipeEndY: Int? = null,
    val targetText: String? = null,
    val maxSwipes: Int? = null,
    val durationMs: Long? = null,
    val navigateAction: String? = null,
    val waitSeconds: Double? = null,
    val mcpArgumentsJson: String? = null,
    val preCondition: MacroScreenExpectation? = null,
    val postExpectation: MacroScreenExpectation? = null,
)

@Serializable
data class MacroPlan(
    val id: String,
    val name: String,
    val sourceRunId: String? = null,
    val originalGoal: String = "",
    val targetPackageName: String? = null,
    val steps: List<MacroStep>,
    val parameters: List<MacroParameter> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
) {
    val hasParameters: Boolean
        get() = parameters.isNotEmpty()
}
