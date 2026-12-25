package com.mobileagent.core.mcp.server

import com.mobileagent.core.model.ToolDefinition
import kotlinx.serialization.json.JsonObject

data class PhoneMcpImageContent(
    val base64Data: String,
    val mimeType: String = "image/jpeg",
)

data class PhoneMcpToolCallResult(
    val textContent: String,
    val isError: Boolean = false,
    val images: List<PhoneMcpImageContent> = emptyList(),
)

/**
 * Callback interface bridging the pure-Kotlin embedded MCP server to on-device capabilities
 * (DeviceController + HybridScreenPerceptor + SafetyGuard approval).
 */
interface PhoneMcpToolHandler {
    fun listTools(): List<ToolDefinition>

    suspend fun callTool(
        name: String,
        arguments: JsonObject,
        sessionId: String?,
    ): PhoneMcpToolCallResult
}
