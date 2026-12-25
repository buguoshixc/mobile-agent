package com.mobileagent.core.agent

import com.mobileagent.core.mcp.McpClient
import com.mobileagent.core.mcp.McpDiscoveredTool
import com.mobileagent.core.mcp.McpException
import com.mobileagent.core.mcp.McpSession
import com.mobileagent.core.model.McpServerConfig
import com.mobileagent.core.model.McpToolConfig
import com.mobileagent.core.model.ToolDefinition
import com.mobileagent.core.model.ToolExecutionResult
import com.mobileagent.core.model.ToolNamespace
import com.mobileagent.core.model.ToolRiskOverride
import com.mobileagent.core.model.ToolSource
import com.mobileagent.core.model.TraceSanitizer
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject

interface AgentTool {
    val definition: ToolDefinition
    suspend fun execute(callId: String, arguments: JsonObject): ToolExecutionResult
}

data class McpSessionBinding(
    val session: McpSession,
    val authHeaders: Map<String, String> = emptyMap(),
)

class McpAgentTool(
    override val definition: ToolDefinition,
    private val mcpClient: McpClient,
    session: McpSession,
    authHeaders: Map<String, String> = emptyMap(),
    private val sessionResolver: (suspend (forceReconnect: Boolean) -> McpSessionBinding?)? = null,
) : AgentTool {
    @Volatile
    private var currentBinding: McpSessionBinding = McpSessionBinding(session, authHeaders)

    override suspend fun execute(callId: String, arguments: JsonObject): ToolExecutionResult {
        return try {
            val binding = resolveActiveBinding(forceReconnect = false)
            val result = try {
                callWithBinding(binding, arguments)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (sessionResolver != null && shouldAttemptReconnect(e, binding.session)) {
                    val recovered = resolveActiveBinding(forceReconnect = true)
                    callWithBinding(recovered, arguments)
                } else {
                    throw e
                }
            }
            ToolExecutionResult(
                callId = callId,
                toolName = definition.name,
                content = result.contentText,
                isError = result.isError,
                metadata = mapOf(
                    "serverId" to (definition.serverId ?: currentBinding.session.serverConfig.id),
                    "transport" to currentBinding.session.resolvedTransport.name,
                ),
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            val safeMsg = TraceSanitizer.sanitizeText(e.message ?: e::class.simpleName ?: "未知错误")
            ToolExecutionResult(
                callId = callId,
                toolName = definition.name,
                content = "MCP 工具调用异常: $safeMsg",
                isError = true,
                metadata = mapOf("serverId" to (definition.serverId ?: currentBinding.session.serverConfig.id)),
            )
        }
    }

    private suspend fun resolveActiveBinding(forceReconnect: Boolean): McpSessionBinding {
        val current = currentBinding
        if (!forceReconnect && mcpClient.isSessionAlive(current.session)) {
            return current
        }
        val resolver = sessionResolver ?: return current
        val updated = resolver(forceReconnect || !mcpClient.isSessionAlive(current.session)) ?: return current
        currentBinding = updated
        return updated
    }

    private suspend fun callWithBinding(
        binding: McpSessionBinding,
        arguments: JsonObject,
    ) = mcpClient.callTool(
        session = binding.session,
        toolName = definition.originalName,
        arguments = arguments,
        authHeaders = binding.authHeaders,
    )

    private fun shouldAttemptReconnect(error: Exception, session: McpSession): Boolean {
        if (!mcpClient.isSessionAlive(session)) return true
        if (error is McpException) {
            if (error.httpStatus == 404 || error.httpStatus == 410) return true
            val msg = error.message.orEmpty()
            if (msg.contains("已关闭") || msg.contains("不存在") || msg.contains("session", ignoreCase = true)) {
                return true
            }
        }
        return false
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
        sessionResolver: (suspend (forceReconnect: Boolean) -> McpSessionBinding?)? = null,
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
                sessionResolver = sessionResolver,
            )
        }
    }
}
