package com.mobileagent.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
enum class ToolRiskHint {
    READ_ONLY,
    MUTATING,
    DESTRUCTIVE,
    HUMAN_TAKEOVER,
}

@Serializable
enum class ToolRiskOverride {
    AUTO,
    ALWAYS_ALLOW,
    ALWAYS_CONFIRM,
}

@Serializable
enum class ToolSource {
    DEVICE,
    MCP,
}

@Serializable
data class ToolDefinition(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val riskHint: ToolRiskHint = ToolRiskHint.MUTATING,
    val source: ToolSource = ToolSource.MCP,
    val serverId: String? = null,
    val originalName: String = name,
    val riskOverride: ToolRiskOverride = ToolRiskOverride.AUTO,
)

@Serializable
data class ToolCallRequest(
    val callId: String,
    val toolName: String,
    val arguments: JsonObject,
)

@Serializable
data class ToolExecutionResult(
    val callId: String,
    val toolName: String,
    val content: String,
    val isError: Boolean = false,
    val metadata: Map<String, String> = emptyMap(),
)

object ToolNamespace {
    const val MCP_PREFIX = "mcp."
    const val DEVICE_PREFIX = "device."

    fun mcpToolName(serverId: String, toolName: String): String {
        val cleanServer = serverId.trim().replace(Regex("[^a-zA-Z0-9_-]"), "_")
        return "$MCP_PREFIX$cleanServer.$toolName"
    }

    fun parseMcpToolName(canonicalName: String): Pair<String, String>? {
        if (!canonicalName.startsWith(MCP_PREFIX)) return null
        val remainder = canonicalName.removePrefix(MCP_PREFIX)
        val dotIndex = remainder.indexOf('.')
        if (dotIndex <= 0 || dotIndex >= remainder.lastIndex) return null
        return remainder.substring(0, dotIndex) to remainder.substring(dotIndex + 1)
    }
}
