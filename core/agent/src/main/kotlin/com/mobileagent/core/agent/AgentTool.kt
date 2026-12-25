package com.mobileagent.core.agent

import com.mobileagent.core.mcp.McpClient
import com.mobileagent.core.mcp.McpDiscoveredTool
import com.mobileagent.core.mcp.McpSession
import com.mobileagent.core.model.McpServerConfig
import com.mobileagent.core.model.McpToolConfig
import com.mobileagent.core.model.ToolDefinition
import com.mobileagent.core.model.ToolExecutionResult
import com.mobileagent.core.model.ToolNamespace
import com.mobileagent.core.model.ToolRiskOverride
import com.mobileagent.core.model.ToolSource
import kotlinx.serialization.json.JsonObject

interface AgentTool {
    val definition: ToolDefinition
    suspend fun execute(callId: String, arguments: JsonObject): ToolExecutionResult
}

class McpAgentTool(
    override val definition: ToolDefinition,
    private val mcpClient: McpClient,
    private val session: McpSession,
    private val authHeaders: Map<String, String> = emptyMap(),
) : AgentTool {
    override suspend fun execute(callId: String, arguments: JsonObject): ToolExecutionResult {
        return try {
            val result = mcpClient.callTool(
                session = session,
                toolName = definition.originalName,
                arguments = arguments,
                authHeaders = authHeaders,
            )
            ToolExecutionResult(
                callId = callId,
                toolName = definition.name,
                content = result.contentText,
                isError = result.isError,
                metadata = mapOf(
                    "serverId" to (definition.serverId ?: session.serverConfig.id),
                    "transport" to session.resolvedTransport.name,
                ),
            )
        } catch (e: Exception) {
            ToolExecutionResult(
                callId = callId,
                toolName = definition.name,
                content = "MCP 工具调用异常: ${e.message ?: e::class.simpleName}",
                isError = true,
                metadata = mapOf("serverId" to (definition.serverId ?: session.serverConfig.id)),
            )
        }
    }
}

object McpToolAdapterFactory {
    fun buildAgentTools(
        serverConfig: McpServerConfig,
        session: McpSession,
        discoveredTools: List<McpDiscoveredTool>,
        persistedToolConfigs: Map<String, McpToolConfig> = emptyMap(),
        mcpClient: McpClient,
        authHeaders: Map<String, String> = emptyMap(),
    ): List<AgentTool> {
        if (!serverConfig.enabled) return emptyList()
        return discoveredTools.mapNotNull { discovered ->
            val saved = persistedToolConfigs[discovered.name]
            if (saved != null && !saved.enabled) {
                return@mapNotNull null
            }
            val canonicalName = ToolNamespace.mcpToolName(serverConfig.id, discovered.name)
            val definition = ToolDefinition(
                name = canonicalName,
                description = discovered.description.ifBlank { "MCP tool ${discovered.name} from ${serverConfig.name}" },
                inputSchema = discovered.inputSchema,
                riskHint = discovered.derivedRiskHint,
                source = ToolSource.MCP,
                serverId = serverConfig.id,
                originalName = discovered.name,
                riskOverride = saved?.riskOverride ?: ToolRiskOverride.AUTO,
            )
            McpAgentTool(
                definition = definition,
                mcpClient = mcpClient,
                session = session,
                authHeaders = authHeaders,
            )
        }
    }
}
