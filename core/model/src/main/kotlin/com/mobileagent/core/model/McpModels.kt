package com.mobileagent.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class McpTransportType {
    AUTO,
    STREAMABLE_HTTP,
    LEGACY_SSE;

    fun displayName(): String = when (this) {
        AUTO -> "自动 (Streamable HTTP -> SSE)"
        STREAMABLE_HTTP -> "Streamable HTTP"
        LEGACY_SSE -> "Legacy HTTP + SSE"
    }
}

@Serializable
enum class McpAuthType {
    NONE,
    BEARER,
    CUSTOM_HEADERS;

    fun displayName(): String = when (this) {
        NONE -> "无鉴权"
        BEARER -> "Bearer Token"
        CUSTOM_HEADERS -> "自定义 Headers"
    }
}

@Serializable
data class McpServerConfig(
    val id: String,
    val name: String,
    val url: String,
    val transportType: McpTransportType = McpTransportType.AUTO,
    val authType: McpAuthType = McpAuthType.NONE,
    val enabled: Boolean = true,
    val timeoutMs: Long = 30_000L,
    val lastLatencyMs: Long? = null,
    val lastError: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Serializable
data class McpToolAnnotations(
    val title: String? = null,
    val readOnlyHint: Boolean? = null,
    val destructiveHint: Boolean? = null,
    val idempotentHint: Boolean? = null,
    val openWorldHint: Boolean? = null,
)

@Serializable
data class McpToolConfig(
    val serverId: String,
    val toolName: String,
    val description: String = "",
    val inputSchemaJson: String = """{"type":"object","properties":{}}""",
    val annotations: McpToolAnnotations? = null,
    val derivedRiskHint: ToolRiskHint = ToolRiskHint.MUTATING,
    val enabled: Boolean = true,
    val riskOverride: ToolRiskOverride = ToolRiskOverride.AUTO,
)

data class McpConnectionTestResult(
    val success: Boolean,
    val latencyMs: Long,
    val serverName: String? = null,
    val serverVersion: String? = null,
    val protocolVersion: String? = null,
    val resolvedTransport: McpTransportType? = null,
    val toolCount: Int = 0,
    val message: String,
)
