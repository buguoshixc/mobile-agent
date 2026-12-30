package com.mobileagent.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
enum class ProviderType {
    OPENAI_COMPATIBLE,
    GEMINI_NATIVE,
    ANTHROPIC_NATIVE;

    fun defaultBaseUrl(): String = when (this) {
        OPENAI_COMPATIBLE -> "https://api.openai.com/v1"
        GEMINI_NATIVE -> "https://generativelanguage.googleapis.com/v1beta"
        ANTHROPIC_NATIVE -> "https://api.anthropic.com"
    }

    fun displayName(): String = when (this) {
        OPENAI_COMPATIBLE -> "OpenAI-Compatible"
        GEMINI_NATIVE -> "Gemini 原生"
        ANTHROPIC_NATIVE -> "Anthropic 原生"
    }
}

@Serializable
data class ModelProfile(
    val id: String,
    val name: String,
    val providerType: ProviderType,
    val baseUrl: String,
    val modelId: String,
    val supportsVision: Boolean = true,
    val maxContextTokens: Int = 128_000,
    val temperature: Float? = null,
    val isDefaultPlanner: Boolean = false,
    val isDefaultVision: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

data class ResolvedModelConfig(
    val profile: ModelProfile,
    val apiKey: String,
    val customHeaders: Map<String, String> = emptyMap(),
)

data class ModelRoutingConfig(
    val planner: ResolvedModelConfig,
    val vision: ResolvedModelConfig? = null,
)

@Serializable
enum class MessageRole {
    SYSTEM,
    USER,
    ASSISTANT,
    TOOL,
}

@Serializable
sealed interface ContentPart {
    @Serializable
    data class Text(val text: String) : ContentPart

    @Serializable
    data class Image(
        val mimeType: String,
        val base64Data: String,
    ) : ContentPart
}

@Serializable
data class ToolCall(
    val id: String,
    val name: String,
    val arguments: JsonObject,
    val thoughtSignature: String? = null,
)

@Serializable
data class LlmMessage(
    val role: MessageRole,
    val parts: List<ContentPart> = emptyList(),
    val toolCalls: List<ToolCall> = emptyList(),
    val toolCallId: String? = null,
    val toolName: String? = null,
    val reasoningContent: String? = null,
) {
    val textContent: String
        get() = parts.filterIsInstance<ContentPart.Text>().joinToString("\n") { it.text }

    val hasImages: Boolean
        get() = parts.any { it is ContentPart.Image }

    companion object {
        fun system(text: String): LlmMessage =
            LlmMessage(role = MessageRole.SYSTEM, parts = listOf(ContentPart.Text(text)))

        fun user(text: String, images: List<ContentPart.Image> = emptyList()): LlmMessage =
            LlmMessage(
                role = MessageRole.USER,
                parts = buildList {
                    if (text.isNotEmpty()) add(ContentPart.Text(text))
                    addAll(images)
                },
            )

        fun assistant(
            text: String = "",
            toolCalls: List<ToolCall> = emptyList(),
            reasoningContent: String? = null,
        ): LlmMessage =
            LlmMessage(
                role = MessageRole.ASSISTANT,
                parts = if (text.isNotEmpty()) listOf(ContentPart.Text(text)) else emptyList(),
                toolCalls = toolCalls,
                reasoningContent = reasoningContent?.takeIf { it.isNotBlank() },
            )

        fun toolResult(
            toolCallId: String,
            toolName: String,
            content: String,
        ): LlmMessage = LlmMessage(
            role = MessageRole.TOOL,
            parts = listOf(ContentPart.Text(content)),
            toolCallId = toolCallId,
            toolName = toolName,
        )
    }
}

@Serializable
data class TokenUsage(
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    val cachedInputTokens: Int = 0,
) {
    val totalTokens: Int get() = inputTokens + outputTokens

    operator fun plus(other: TokenUsage): TokenUsage = TokenUsage(
        inputTokens = inputTokens + other.inputTokens,
        outputTokens = outputTokens + other.outputTokens,
        cachedInputTokens = cachedInputTokens + other.cachedInputTokens,
    )
}

data class LlmRequest(
    val messages: List<LlmMessage>,
    val tools: List<ToolDefinition> = emptyList(),
    val temperature: Float? = null,
    val maxTokens: Int? = null,
    val preferVision: Boolean = false,
) {
    val requiresVision: Boolean
        get() = preferVision || messages.any { it.hasImages }
}

data class LlmResponse(
    val text: String,
    val toolCalls: List<ToolCall> = emptyList(),
    val usage: TokenUsage = TokenUsage(),
    val finishReason: String? = null,
    val modelId: String = "",
    val reasoningText: String = "",
)

sealed interface LlmStreamEvent {
    data class TextDelta(val delta: String) : LlmStreamEvent
    data class ReasoningDelta(val delta: String) : LlmStreamEvent
    data class Completed(val response: LlmResponse) : LlmStreamEvent
    data class Error(val message: String, val cause: Throwable? = null) : LlmStreamEvent
}

data class ConnectionTestResult(
    val success: Boolean,
    val latencyMs: Long,
    val message: String,
    val modelId: String = "",
)
