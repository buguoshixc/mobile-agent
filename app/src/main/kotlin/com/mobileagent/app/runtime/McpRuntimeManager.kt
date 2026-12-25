package com.mobileagent.app.runtime

import com.mobileagent.core.agent.McpToolAdapterFactory
import com.mobileagent.core.agent.ToolRegistry
import com.mobileagent.core.data.repository.McpConfigRepository
import com.mobileagent.core.mcp.McpAuthHeaderBuilder
import com.mobileagent.core.mcp.McpClient
import com.mobileagent.core.mcp.McpDiscoveredTool
import com.mobileagent.core.mcp.McpSession
import com.mobileagent.core.model.McpAuthType
import com.mobileagent.core.model.McpConnectionTestResult
import com.mobileagent.core.model.McpServerConfig
import com.mobileagent.core.model.McpToolConfig
import com.mobileagent.core.model.SecretStore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.util.concurrent.ConcurrentHashMap

class McpRuntimeManager(
    private val mcpClient: McpClient,
    private val mcpConfigRepository: McpConfigRepository,
    private val secretStore: SecretStore,
    private val toolRegistry: ToolRegistry,
) {
    private val activeSessions = ConcurrentHashMap<String, McpSession>()
    private val cachedDiscovered = ConcurrentHashMap<String, List<McpDiscoveredTool>>()
    private val syncMutex = Mutex()
    private val json = Json { encodeDefaults = true }

    suspend fun testServerConnection(
        config: McpServerConfig,
        bearerToken: String? = null,
        customHeaders: Map<String, String>? = null,
    ): McpConnectionTestResult {
        val headers = resolveHeaders(config, bearerToken, customHeaders)
        val result = mcpClient.testConnection(config, headers)
        if (mcpConfigRepository.getAllServers().any { it.id == config.id }) {
            mcpConfigRepository.updateServerStatus(
                serverId = config.id,
                latencyMs = if (result.success) result.latencyMs else null,
                error = if (result.success) null else result.message,
            )
        }
        return result
    }

    suspend fun refreshServerTools(serverId: String): Result<List<McpToolConfig>> = syncMutex.withLock {
        val server = mcpConfigRepository.getAllServers().firstOrNull { it.id == serverId }
            ?: return Result.failure(IllegalArgumentException("未找到 MCP Server: $serverId"))

        return try {
            val headers = McpAuthHeaderBuilder.buildHeaders(server, secretStore)
            activeSessions.remove(serverId)?.let { old ->
                runCatching { mcpClient.disconnect(old, headers) }
            }
            val session = mcpClient.connect(server, headers)
            val discovered = mcpClient.listTools(session, headers)
            activeSessions[serverId] = session
            cachedDiscovered[serverId] = discovered

            val freshConfigs = discovered.map { tool ->
                McpToolConfig(
                    serverId = serverId,
                    toolName = tool.name,
                    description = tool.description,
                    inputSchemaJson = json.encodeToString(JsonObject.serializer(), tool.inputSchema),
                    annotations = tool.annotations,
                    derivedRiskHint = tool.derivedRiskHint,
                )
            }
            mcpConfigRepository.replaceServerToolsPreservingOverrides(serverId, freshConfigs)
            mcpConfigRepository.updateServerStatus(serverId, session.latencyMs, null)

            val savedTools = mcpConfigRepository.getToolsByServer(serverId)
            registerToolsForServer(server, session, discovered, savedTools, headers)
            Result.success(savedTools)
        } catch (e: Exception) {
            val msg = e.message ?: "刷新 MCP 工具失败"
            mcpConfigRepository.updateServerStatus(serverId, null, msg)
            Result.failure(e)
        }
    }

    /**
     * 在执行 Agent 任务前，确保目标 MCP Server（默认全部已启用，传入 [activeServerIds] 时仅同步选中的
     * 已启用 Server）已连接并将其已启用的工具注册到 ToolRegistry。
     * 返回单个 Server 连接失败的告警列表（不阻塞其他可用 Server）。
     */
    suspend fun syncAllEnabledServers(activeServerIds: Set<String>? = null): List<String> =
        syncMutex.withLock {
            val warnings = mutableListOf<String>()
            val servers = mcpConfigRepository.getAllServers()
            val enabledIds = servers.filter { it.enabled }.map { it.id }.toSet()
            val targetServers = servers.filter {
                it.enabled && (activeServerIds == null || it.id in activeServerIds)
            }

            // 清理已禁用或删除的 Server
            for (serverId in activeSessions.keys.toList()) {
                if (serverId !in enabledIds) {
                    toolRegistry.unregisterServer(serverId)
                    activeSessions.remove(serverId)?.let { session ->
                        runCatching { mcpClient.disconnect(session) }
                    }
                    cachedDiscovered.remove(serverId)
                }
            }
            servers.filter { !it.enabled }.forEach { toolRegistry.unregisterServer(it.id) }

            for (server in targetServers) {
                try {
                    val headers = McpAuthHeaderBuilder.buildHeaders(server, secretStore)
                    val existingSession = activeSessions[server.id]
                    val session = if (existingSession != null && existingSession.serverConfig.url == server.url &&
                        existingSession.serverConfig.transportType == server.transportType
                    ) {
                        existingSession
                    } else {
                        existingSession?.let { runCatching { mcpClient.disconnect(it, headers) } }
                        mcpClient.connect(server, headers).also { activeSessions[server.id] = it }
                    }

                    val discovered = cachedDiscovered[server.id]
                        ?: mcpClient.listTools(session, headers).also { fresh ->
                            cachedDiscovered[server.id] = fresh
                            val freshConfigs = fresh.map { tool ->
                                McpToolConfig(
                                    serverId = server.id,
                                    toolName = tool.name,
                                    description = tool.description,
                                    inputSchemaJson = json.encodeToString(
                                        JsonObject.serializer(),
                                        tool.inputSchema,
                                    ),
                                    annotations = tool.annotations,
                                    derivedRiskHint = tool.derivedRiskHint,
                                )
                            }
                            mcpConfigRepository.replaceServerToolsPreservingOverrides(server.id, freshConfigs)
                        }

                    val persisted = mcpConfigRepository.getToolsByServer(server.id)
                    registerToolsForServer(server, session, discovered, persisted, headers)
                    mcpConfigRepository.updateServerStatus(server.id, session.latencyMs, null)
                } catch (e: Exception) {
                    val msg = e.message ?: "连接失败"
                    mcpConfigRepository.updateServerStatus(server.id, null, msg)
                    toolRegistry.unregisterServer(server.id)
                    warnings.add("${server.name}: $msg")
                }
            }
            warnings
        }

    suspend fun reapplyToolOverrides(serverId: String) = syncMutex.withLock {
        val server = mcpConfigRepository.getAllServers().firstOrNull { it.id == serverId } ?: return
        if (!server.enabled) {
            toolRegistry.unregisterServer(serverId)
            return
        }
        val session = activeSessions[serverId] ?: return
        val discovered = cachedDiscovered[serverId] ?: return
        val persisted = mcpConfigRepository.getToolsByServer(serverId)
        val headers = McpAuthHeaderBuilder.buildHeaders(server, secretStore)
        registerToolsForServer(server, session, discovered, persisted, headers)
    }

    suspend fun removeServer(serverId: String) = syncMutex.withLock {
        toolRegistry.unregisterServer(serverId)
        cachedDiscovered.remove(serverId)
        activeSessions.remove(serverId)?.let { session ->
            runCatching { mcpClient.disconnect(session) }
        }
    }

    private fun registerToolsForServer(
        server: McpServerConfig,
        session: McpSession,
        discovered: List<McpDiscoveredTool>,
        persisted: List<McpToolConfig>,
        headers: Map<String, String>,
    ) {
        val persistedMap = persisted.associateBy { it.toolName }
        val agentTools = McpToolAdapterFactory.buildAgentTools(
            serverConfig = server,
            session = session,
            discoveredTools = discovered,
            persistedToolConfigs = persistedMap,
            mcpClient = mcpClient,
            authHeaders = headers,
        )
        toolRegistry.replaceServerTools(server.id, agentTools)
    }

    private suspend fun resolveHeaders(
        config: McpServerConfig,
        bearerOverride: String?,
        headersOverride: Map<String, String>?,
    ): Map<String, String> = when (config.authType) {
        McpAuthType.NONE -> emptyMap()
        McpAuthType.BEARER -> {
            val token = bearerOverride?.trim()?.takeIf { it.isNotEmpty() }
                ?: mcpConfigRepository.getBearerToken(config.id)
            if (token.isNotBlank()) mapOf("Authorization" to "Bearer $token") else emptyMap()
        }

        McpAuthType.CUSTOM_HEADERS -> {
            headersOverride ?: mcpConfigRepository.getCustomHeaders(config.id)
        }
    }
}
