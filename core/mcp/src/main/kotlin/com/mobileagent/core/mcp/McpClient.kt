package com.mobileagent.core.mcp

import com.mobileagent.core.model.McpConnectionTestResult
import com.mobileagent.core.model.McpServerConfig
import com.mobileagent.core.model.McpToolAnnotations
import com.mobileagent.core.model.McpTransportType
import com.mobileagent.core.model.ToolRiskHint
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

data class McpServerInfo(
    val name: String,
    val version: String = "",
    val protocolVersion: String = "2025-03-26",
)

data class McpDiscoveredTool(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val annotations: McpToolAnnotations?,
    val derivedRiskHint: ToolRiskHint,
)

data class McpToolCallResult(
    val contentText: String,
    val rawContent: JsonArray,
    val isError: Boolean,
)

data class McpSession(
    val serverConfig: McpServerConfig,
    val resolvedTransport: McpTransportType,
    val sessionId: String? = null,
    val messageEndpointUrl: String? = null,
    val serverInfo: McpServerInfo,
    val latencyMs: Long,
)

interface McpClient {
    suspend fun connect(
        config: McpServerConfig,
        authHeaders: Map<String, String> = emptyMap(),
    ): McpSession

    suspend fun listTools(
        session: McpSession,
        authHeaders: Map<String, String> = emptyMap(),
    ): List<McpDiscoveredTool>

    suspend fun callTool(
        session: McpSession,
        toolName: String,
        arguments: JsonObject,
        authHeaders: Map<String, String> = emptyMap(),
    ): McpToolCallResult

    suspend fun testConnection(
        config: McpServerConfig,
        authHeaders: Map<String, String> = emptyMap(),
    ): McpConnectionTestResult

    suspend fun disconnect(
        session: McpSession,
        authHeaders: Map<String, String> = emptyMap(),
    )

    fun isSessionAlive(session: McpSession): Boolean = true
}
