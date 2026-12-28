package com.mobileagent.app.ui.mcp

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mobileagent.app.runtime.McpRuntimeManager
import com.mobileagent.app.runtime.PhoneMcpServerManager
import com.mobileagent.core.data.repository.McpConfigRepository
import com.mobileagent.core.model.EndpointSecurityPolicy
import com.mobileagent.core.model.McpAuthType
import com.mobileagent.core.model.McpConnectionTestResult
import com.mobileagent.core.model.McpServerConfig
import com.mobileagent.core.model.McpToolConfig
import com.mobileagent.core.model.McpTransportType
import com.mobileagent.core.model.PhoneMcpBindMode
import com.mobileagent.core.model.PhoneMcpServerConfig
import com.mobileagent.core.model.PhoneMcpServerStatus
import com.mobileagent.core.model.ToolDefinition
import com.mobileagent.core.model.ToolRiskOverride
import com.mobileagent.core.model.TraceSanitizer
import kotlinx.coroutines.CancellationException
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
    val phoneServerBusy: Boolean = false,
    val statusBanner: String? = null,
)

class McpViewModel(
    private val repository: McpConfigRepository,
    private val runtimeManager: McpRuntimeManager,
    private val phoneMcpServerManager: PhoneMcpServerManager,
) : ViewModel() {

    val servers: StateFlow<List<McpServerConfig>> = repository.observeServers()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val toolsByServer: StateFlow<Map<String, List<McpToolConfig>>> = repository.observeAllTools()
        .map { tools -> tools.groupBy { it.serverId } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val phoneServerConfig: StateFlow<PhoneMcpServerConfig> = phoneMcpServerManager.config
    val phoneServerStatus: StateFlow<PhoneMcpServerStatus> = phoneMcpServerManager.status
    val phoneServerToken: StateFlow<String> = phoneMcpServerManager.bearerToken

    private val _uiState = MutableStateFlow(McpUiState())
    val uiState: StateFlow<McpUiState> = _uiState.asStateFlow()

    fun listExposedPhoneTools(): List<ToolDefinition> =
        phoneMcpServerManager.listExposedToolDefinitions()

    // region Phone MCP Server Mode (Bidirectional MCP)

    fun togglePhoneMcpServer(enable: Boolean) {
        viewModelScope.launch {
            _uiState.update { it.copy(phoneServerBusy = true) }
            try {
                if (enable) {
                    val result = phoneMcpServerManager.startServer()
                    _uiState.update { state ->
                        state.copy(
                            statusBanner = result.fold(
                                onSuccess = { st ->
                                    "手机 MCP Server 已启动：${st.endpointUrl}"
                                },
                                onFailure = { err ->
                                    "启动手机 MCP Server 失败：${err.message ?: "未知错误"}"
                                },
                            ),
                        )
                    }
                } else {
                    phoneMcpServerManager.stopServer(updatePreference = true)
                    _uiState.update {
                        it.copy(statusBanner = "已关闭手机 MCP Server")
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val msg = TraceSanitizer.sanitizeText(e.message ?: e.javaClass.simpleName)
                _uiState.update { it.copy(statusBanner = "操作手机 MCP Server 失败：$msg") }
            } finally {
                _uiState.update { it.copy(phoneServerBusy = false) }
            }
        }
    }

    fun updatePhoneServerBindMode(bindMode: PhoneMcpBindMode) {
        viewModelScope.launch {
            _uiState.update { it.copy(phoneServerBusy = true) }
            try {
                val result = phoneMcpServerManager.updateConfig(bindMode = bindMode)
                _uiState.update {
                    it.copy(
                        statusBanner = result.fold(
                            onSuccess = {
                                when (bindMode) {
                                    PhoneMcpBindMode.LAN_IPV4 -> "已切换为 Wi-Fi 局域网监听模式"
                                    PhoneMcpBindMode.USB_LOOPBACK ->
                                        "已切换为 USB 回环模式（127.0.0.1），配合 adb forward 无需 Wi-Fi"
                                }
                            },
                            onFailure = { err -> "切换监听模式并重启失败：${err.message ?: "未知错误"}" },
                        ),
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val msg = TraceSanitizer.sanitizeText(e.message ?: e.javaClass.simpleName)
                _uiState.update { it.copy(statusBanner = "切换监听模式失败：$msg") }
            } finally {
                _uiState.update { it.copy(phoneServerBusy = false) }
            }
        }
    }

    fun updatePhoneServerPort(port: Int) {
        viewModelScope.launch {
            _uiState.update { it.copy(phoneServerBusy = true) }
            try {
                val result = phoneMcpServerManager.updateConfig(port = port)
                _uiState.update {
                    it.copy(
                        statusBanner = result.fold(
                            onSuccess = { "已更新监听端口为 $port" },
                            onFailure = { err -> "更新端口并重启失败：${err.message ?: "未知错误"}" },
                        ),
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val msg = TraceSanitizer.sanitizeText(e.message ?: e.javaClass.simpleName)
                _uiState.update { it.copy(statusBanner = "更新监听端口失败：$msg") }
            } finally {
                _uiState.update { it.copy(phoneServerBusy = false) }
            }
        }
    }

    fun togglePhoneServerMdns(enabled: Boolean) {
        viewModelScope.launch {
            _uiState.update { it.copy(phoneServerBusy = true) }
            try {
                val result = phoneMcpServerManager.updateConfig(mdnsEnabled = enabled)
                _uiState.update {
                    it.copy(
                        statusBanner = result.fold(
                            onSuccess = {
                                if (enabled) "已开启 mDNS/NSD 局域网服务发现" else "已关闭 mDNS/NSD 发现"
                            },
                            onFailure = { err -> "更新 mDNS 设置并重启失败：${err.message ?: "未知错误"}" },
                        ),
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val msg = TraceSanitizer.sanitizeText(e.message ?: e.javaClass.simpleName)
                _uiState.update { it.copy(statusBanner = "更新 mDNS 设置失败：$msg") }
            } finally {
                _uiState.update { it.copy(phoneServerBusy = false) }
            }
        }
    }

    fun togglePhoneServerVirtualDisplay(enabled: Boolean) {
        viewModelScope.launch {
            _uiState.update { it.copy(phoneServerBusy = true) }
            try {
                val result = phoneMcpServerManager.updateConfig(useVirtualDisplay = enabled)
                _uiState.update {
                    it.copy(
                        statusBanner = result.fold(
                            onSuccess = {
                                if (enabled) {
                                    "已开启远程 MCP 虚拟屏模式（Shizuku 不可用时自动回退主屏）"
                                } else {
                                    "已切换为远程 MCP 主屏模式"
                                }
                            },
                            onFailure = { err -> "切换远程 MCP 显示模式失败：${err.message ?: "未知错误"}" },
                        ),
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val msg = TraceSanitizer.sanitizeText(e.message ?: e.javaClass.simpleName)
                _uiState.update { it.copy(statusBanner = "切换远程 MCP 显示模式失败：$msg") }
            } finally {
                _uiState.update { it.copy(phoneServerBusy = false) }
            }
        }
    }

    fun regeneratePhoneServerToken() {
        viewModelScope.launch {
            try {
                phoneMcpServerManager.regenerateToken()
                _uiState.update { it.copy(statusBanner = "已重新生成并加密保存 Bearer Token，请更新桌面端配置") }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val msg = TraceSanitizer.sanitizeText(e.message ?: e.javaClass.simpleName)
                _uiState.update { it.copy(statusBanner = "重置 Token 失败：$msg") }
            }
        }
    }

    suspend fun buildPhoneClientConfigJson(): String = phoneMcpServerManager.buildClientConfigJson()

    fun emergencyDisconnectPhoneServer() {
        phoneMcpServerManager.emergencyStopAndDisconnect()
        _uiState.update { it.copy(statusBanner = "已急停并断开手机 MCP Server") }
    }

    fun notifyBanner(message: String) {
        _uiState.update { it.copy(statusBanner = message) }
    }

    // endregion

    // region Remote MCP Client Management

    fun saveServer(
        existingId: String?,
        name: String,
        url: String,
        transportType: McpTransportType,
        authType: McpAuthType,
        timeoutMs: Long,
        bearerToken: String?,
        customHeaders: Map<String, String>?,
    ): Boolean {
        val urlValidation = EndpointSecurityPolicy.validateEndpointUrl(url.trim())
        if (urlValidation.isFailure) {
            _uiState.update {
                it.copy(
                    statusBanner = urlValidation.exceptionOrNull()?.message
                        ?: "Endpoint URL 不合法：外部地址必须使用 https://",
                )
            }
            return false
        }
        val validatedUrl = urlValidation.getOrThrow()
        viewModelScope.launch {
            try {
                val existing = existingId?.let { id -> servers.value.firstOrNull { it.id == id } }
                val serverId = existing?.id ?: generateReadableServerId(name)
                val config = McpServerConfig(
                    id = serverId,
                    name = name.trim().ifBlank { serverId },
                    url = validatedUrl,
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
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val msg = TraceSanitizer.sanitizeText(e.message ?: e.javaClass.simpleName)
                _uiState.update { it.copy(statusBanner = "保存 MCP Server 失败：$msg") }
            }
        }
        return true
    }

    suspend fun loadServerSecrets(serverId: String): Pair<String, Map<String, String>> {
        val token = repository.getBearerToken(serverId)
        val headers = repository.getCustomHeaders(serverId)
        return token to headers
    }

    fun toggleServerEnabled(serverId: String, enabled: Boolean) {
        viewModelScope.launch {
            try {
                repository.setServerEnabled(serverId, enabled)
                if (!enabled) {
                    runtimeManager.removeServer(serverId)
                } else {
                    runtimeManager.reapplyToolOverrides(serverId)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val msg = TraceSanitizer.sanitizeText(e.message ?: e.javaClass.simpleName)
                _uiState.update { it.copy(statusBanner = "切换 MCP Server 状态失败：$msg") }
            }
        }
    }

    fun deleteServer(serverId: String) {
        viewModelScope.launch {
            try {
                runtimeManager.removeServer(serverId)
                repository.deleteServer(serverId)
                _uiState.update {
                    it.copy(
                        testResults = it.testResults - serverId,
                        statusBanner = "已删除 MCP Server",
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val msg = TraceSanitizer.sanitizeText(e.message ?: e.javaClass.simpleName)
                _uiState.update { it.copy(statusBanner = "删除 MCP Server 失败：$msg") }
            }
        }
    }

    fun testConnection(server: McpServerConfig) {
        viewModelScope.launch {
            _uiState.update { it.copy(busyServerIds = it.busyServerIds + server.id) }
            try {
                val result = runtimeManager.testServerConnection(server)
                _uiState.update {
                    it.copy(
                        testResults = it.testResults + (server.id to result),
                        statusBanner = if (result.success) {
                            "${server.name} 连接成功（${result.latencyMs}ms，发现 ${result.toolCount} 个工具）"
                        } else {
                            "${server.name} 连接失败：${result.message}"
                        },
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val msg = TraceSanitizer.sanitizeText(e.message ?: e.javaClass.simpleName)
                _uiState.update {
                    it.copy(
                        testResults = it.testResults + (
                            server.id to McpConnectionTestResult(
                                success = false,
                                latencyMs = 0L,
                                toolCount = 0,
                                message = msg,
                            )
                        ),
                        statusBanner = "${server.name} 连接测试异常：$msg",
                    )
                }
            } finally {
                _uiState.update { it.copy(busyServerIds = it.busyServerIds - server.id) }
            }
        }
    }

    fun refreshTools(server: McpServerConfig) {
        viewModelScope.launch {
            _uiState.update { it.copy(busyServerIds = it.busyServerIds + server.id) }
            try {
                val result = runtimeManager.refreshServerTools(server.id)
                _uiState.update { state ->
                    state.copy(
                        statusBanner = result.fold(
                            onSuccess = { tools -> "${server.name} 已同步 ${tools.size} 个工具" },
                            onFailure = { err -> "${server.name} 刷新工具失败：${err.message}" },
                        ),
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val msg = TraceSanitizer.sanitizeText(e.message ?: e.javaClass.simpleName)
                _uiState.update { it.copy(statusBanner = "${server.name} 刷新工具异常：$msg") }
            } finally {
                _uiState.update { it.copy(busyServerIds = it.busyServerIds - server.id) }
            }
        }
    }

    fun toggleToolEnabled(serverId: String, toolName: String, enabled: Boolean) {
        viewModelScope.launch {
            try {
                repository.setToolEnabled(serverId, toolName, enabled)
                runtimeManager.reapplyToolOverrides(serverId)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val msg = TraceSanitizer.sanitizeText(e.message ?: e.javaClass.simpleName)
                _uiState.update { it.copy(statusBanner = "更新工具开关失败：$msg") }
            }
        }
    }

    fun updateToolRiskOverride(serverId: String, toolName: String, override: ToolRiskOverride) {
        viewModelScope.launch {
            try {
                repository.setToolRiskOverride(serverId, toolName, override)
                runtimeManager.reapplyToolOverrides(serverId)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val msg = TraceSanitizer.sanitizeText(e.message ?: e.javaClass.simpleName)
                _uiState.update { it.copy(statusBanner = "更新工具风险策略失败：$msg") }
            }
        }
    }

    fun clearBanner() {
        _uiState.update { it.copy(statusBanner = null) }
    }

    // endregion

    private fun generateReadableServerId(name: String): String {
        val slug = name.lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(18)
        val suffix = UUID.randomUUID().toString().take(4)
        return if (slug.isNotBlank()) "${slug}_$suffix" else "srv_$suffix"
    }
}
