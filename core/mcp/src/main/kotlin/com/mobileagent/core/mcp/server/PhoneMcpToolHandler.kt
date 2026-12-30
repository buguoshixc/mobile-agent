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

data class PhoneMcpResourceDescriptor(
    val uri: String,
    val name: String,
    val description: String,
    val mimeType: String = "text/plain",
)

data class PhoneMcpResourceContent(
    val uri: String,
    val mimeType: String = "text/plain",
    val text: String,
)

/**
 * Optional read-only MCP Resources provider exposing live on-device context
 * (current UI tree, installed apps, enabled skills catalog) to connected desktop MCP clients.
 */
interface PhoneMcpResourceHandler {
    fun listResources(): List<PhoneMcpResourceDescriptor>

    suspend fun readResource(
        uri: String,
        sessionId: String?,
    ): PhoneMcpResourceContent?
}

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
