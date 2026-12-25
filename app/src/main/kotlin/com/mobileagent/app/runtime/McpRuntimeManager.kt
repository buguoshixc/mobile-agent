package com.mobileagent.app.runtime

import com.mobileagent.core.agent.McpSessionBinding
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
import com.mobileagent.core.model.TraceSanitizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
    private val sessionFingerprints = ConcurrentHashMap<String, Int>()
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
                error = if (result.success) null else TraceSanitizer.sanitizeText(result.message),
            )
        }
        return result
    }

    suspend fun refreshServerTools(serverId: String): Result<List<McpToolConfig>> = syncMutex.withLock {
        val server = mcpConfigRepository.getAllServers().firstOrNull { it.id == serverId }
            ?: return Result.failure(IllegalArgumentException("未找到 MCP Server: $serverId"))

        return try {
            val headers = McpAuthHeaderBuilder.buildHeaders(server, secretStore)
            disconnectExistingLocked(serverId, headers)
            val session = mcpClient.connect(server, headers)
            val discovered = mcpClient.listTools(session, headers)
            activeSessions[serverId] = session
            sessionFingerprints[serverId] = computeSessionFingerprint(server, headers)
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
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            val msg = TraceSanitizer.sanitizeText(e.message ?: "刷新 MCP 工具失败")
            disconnectExistingLocked(serverId)
            cachedDiscovered.remove(serverId)
            toolRegistry.unregisterServer(serverId)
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
                    disconnectExistingLocked(serverId)
                    cachedDiscovered.remove(serverId)
                }
            }
            servers.filter { !it.enabled }.forEach { toolRegistry.unregisterServer(it.id) }

            for (server in targetServers) {
                try {
                    val headers = McpAuthHeaderBuilder.buildHeaders(server, secretStore)
                    val desiredFingerprint = computeSessionFingerprint(server, headers)
                    val existingSession = activeSessions[server.id]
                    val canReuse = existingSession != null &&
                        sessionFingerprints[server.id] == desiredFingerprint &&
                        mcpClient.isSessionAlive(existingSession)

                    var session = if (canReuse) {
                        existingSession!!
                    } else {
                        disconnectExistingLocked(server.id, headers)
                        mcpClient.connect(server, headers).also { fresh ->
                            activeSessions[server.id] = fresh
                            sessionFingerprints[server.id] = desiredFingerprint
                        }
                    }

                    val discovered = cachedDiscovered[server.id]
                        ?: try {
                            mcpClient.listTools(session, headers)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: Exception) {
                            if (canReuse) {
                                // Cached session likely expired on the remote server; reconnect once.
                                disconnectExistingLocked(server.id, headers)
                                session = mcpClient.connect(server, headers).also { fresh ->
                                    activeSessions[server.id] = fresh
                                    sessionFingerprints[server.id] = desiredFingerprint
                                }
                                mcpClient.listTools(session, headers)
                            } else {
                                throw e
                            }
                        }.also { fresh ->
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
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    val msg = TraceSanitizer.sanitizeText(e.message ?: "连接失败")
                    disconnectExistingLocked(server.id)
                    cachedDiscovered.remove(server.id)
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
        if (!mcpClient.isSessionAlive(session)) {
            disconnectExistingLocked(serverId)
            toolRegistry.unregisterServer(serverId)
            return
        }
        val discovered = cachedDiscovered[serverId] ?: return
        val persisted = mcpConfigRepository.getToolsByServer(serverId)
        val headers = McpAuthHeaderBuilder.buildHeaders(server, secretStore)
        registerToolsForServer(server, session, discovered, persisted, headers)
    }

    suspend fun removeServer(serverId: String) = syncMutex.withLock {
        toolRegistry.unregisterServer(serverId)
        cachedDiscovered.remove(serverId)
        disconnectExistingLocked(serverId)
    }

    private suspend fun resolveOrReconnectSession(
        serverId: String,
        forceReconnect: Boolean,
    ): McpSessionBinding? = syncMutex.withLock {
        val server = mcpConfigRepository.getAllServers().firstOrNull { it.id == serverId }
            ?: return@withLock null
        if (!server.enabled) return@withLock null
        val headers = McpAuthHeaderBuilder.buildHeaders(server, secretStore)
        val desiredFingerprint = computeSessionFingerprint(server, headers)
        val existing = activeSessions[serverId]
        if (!forceReconnect &&
            existing != null &&
            sessionFingerprints[serverId] == desiredFingerprint &&
            mcpClient.isSessionAlive(existing)
        ) {
            return@withLock McpSessionBinding(existing, headers)
        }
        disconnectExistingLocked(serverId, headers)
        val fresh = mcpClient.connect(server, headers)
        activeSessions[serverId] = fresh
        sessionFingerprints[serverId] = desiredFingerprint
        mcpConfigRepository.updateServerStatus(serverId, fresh.latencyMs, null)
        McpSessionBinding(fresh, headers)
    }

    private suspend fun disconnectExistingLocked(
        serverId: String,
        headers: Map<String, String> = emptyMap(),
    ) {
        sessionFingerprints.remove(serverId)
        val old = activeSessions.remove(serverId) ?: return
        withContext(NonCancellable) {
            runCatching { mcpClient.disconnect(old, headers) }
        }
    }

    private fun computeSessionFingerprint(
        server: McpServerConfig,
        headers: Map<String, String>,
    ): Int {
        var hash = server.url.hashCode()
        hash = 31 * hash + server.transportType.hashCode()
        hash = 31 * hash + server.authType.hashCode()
        hash = 31 * hash + server.timeoutMs.hashCode()
        hash = 31 * hash + headers.entries
            .sortedBy { it.key.lowercase() }
            .fold(0) { acc, (k, v) -> 31 * (31 * acc + k.hashCode()) + v.hashCode() }
        return hash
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
            sessionResolver = { forceReconnect ->
                resolveOrReconnectSession(server.id, forceReconnect)
            },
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
