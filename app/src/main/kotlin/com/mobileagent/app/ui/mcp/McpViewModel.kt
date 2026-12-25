package com.mobileagent.app.ui.mcp

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mobileagent.app.runtime.McpRuntimeManager
import com.mobileagent.core.data.repository.McpConfigRepository
import com.mobileagent.core.model.McpAuthType
import com.mobileagent.core.model.McpConnectionTestResult
import com.mobileagent.core.model.McpServerConfig
import com.mobileagent.core.model.McpToolConfig
import com.mobileagent.core.model.McpTransportType
import com.mobileagent.core.model.ToolRiskOverride
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

data class McpUiState(
    val busyServerIds: Set<String> = emptySet(),
    val testResults: Map<String, McpConnectionTestResult> = emptyMap(),
    val statusBanner: String? = null,
)

class McpViewModel(
    private val repository: McpConfigRepository,
    private val runtimeManager: McpRuntimeManager,
) : ViewModel() {

    val servers: StateFlow<List<McpServerConfig>> = repository.observeServers()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val toolsByServer: StateFlow<Map<String, List<McpToolConfig>>> = repository.observeAllTools()
        .map { tools -> tools.groupBy { it.serverId } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    private val _uiState = MutableStateFlow(McpUiState())
    val uiState: StateFlow<McpUiState> = _uiState.asStateFlow()

    fun saveServer(
        existingId: String?,
        name: String,
        url: String,
        transportType: McpTransportType,
        authType: McpAuthType,
        timeoutMs: Long,
        bearerToken: String?,
        customHeaders: Map<String, String>?,
    ) {
        viewModelScope.launch {
            val existing = existingId?.let { id -> servers.value.firstOrNull { it.id == id } }
            val serverId = existing?.id ?: generateReadableServerId(name)
            val config = McpServerConfig(
                id = serverId,
                name = name.trim().ifBlank { serverId },
                url = url.trim(),
                transportType = transportType,
                authType = authType,
                enabled = existing?.enabled ?: true,
                timeoutMs = timeoutMs.coerceIn(3_000L, 120_000L),
                lastLatencyMs = existing?.lastLatencyMs,
                lastError = existing?.lastError,
                createdAt = existing?.createdAt ?: System.currentTimeMillis(),
                updatedAt = System.currentTimeMillis(),
            )
            repository.saveServer(config, bearerToken = bearerToken, customHeaders = customHeaders)
            _uiState.update { it.copy(statusBanner = "已保存 MCP Server：${config.name}") }
        }
    }

    suspend fun loadServerSecrets(serverId: String): Pair<String, Map<String, String>> {
        val token = repository.getBearerToken(serverId)
        val headers = repository.getCustomHeaders(serverId)
        return token to headers
    }

    fun toggleServerEnabled(serverId: String, enabled: Boolean) {
        viewModelScope.launch {
            repository.setServerEnabled(serverId, enabled)
            if (!enabled) {
                runtimeManager.removeServer(serverId)
            } else {
                runtimeManager.reapplyToolOverrides(serverId)
            }
        }
    }

    fun deleteServer(serverId: String) {
        viewModelScope.launch {
            runtimeManager.removeServer(serverId)
            repository.deleteServer(serverId)
            _uiState.update {
                it.copy(
                    testResults = it.testResults - serverId,
                    statusBanner = "已删除 MCP Server",
                )
            }
        }
    }

    fun testConnection(server: McpServerConfig) {
        viewModelScope.launch {
            _uiState.update { it.copy(busyServerIds = it.busyServerIds + server.id) }
            val result = runtimeManager.testServerConnection(server)
            _uiState.update {
                it.copy(
                    busyServerIds = it.busyServerIds - server.id,
                    testResults = it.testResults + (server.id to result),
                    statusBanner = if (result.success) {
                        "${server.name} 连接成功（${result.latencyMs}ms，发现 ${result.toolCount} 个工具）"
                    } else {
                        "${server.name} 连接失败：${result.message}"
                    },
                )
            }
        }
    }

    fun refreshTools(server: McpServerConfig) {
        viewModelScope.launch {
            _uiState.update { it.copy(busyServerIds = it.busyServerIds + server.id) }
            val result = runtimeManager.refreshServerTools(server.id)
            _uiState.update { state ->
                state.copy(
                    busyServerIds = state.busyServerIds - server.id,
                    statusBanner = result.fold(
                        onSuccess = { tools -> "${server.name} 已同步 ${tools.size} 个工具" },
                        onFailure = { err -> "${server.name} 刷新工具失败：${err.message}" },
                    ),
                )
            }
        }
    }

    fun toggleToolEnabled(serverId: String, toolName: String, enabled: Boolean) {
        viewModelScope.launch {
            repository.setToolEnabled(serverId, toolName, enabled)
            runtimeManager.reapplyToolOverrides(serverId)
        }
    }

    fun updateToolRiskOverride(serverId: String, toolName: String, override: ToolRiskOverride) {
        viewModelScope.launch {
            repository.setToolRiskOverride(serverId, toolName, override)
            runtimeManager.reapplyToolOverrides(serverId)
        }
    }

    fun clearBanner() {
        _uiState.update { it.copy(statusBanner = null) }
    }

    private fun generateReadableServerId(name: String): String {
        val slug = name.lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(18)
        val suffix = UUID.randomUUID().toString().take(4)
        return if (slug.isNotBlank()) "${slug}_$suffix" else "srv_$suffix"
    }
}
