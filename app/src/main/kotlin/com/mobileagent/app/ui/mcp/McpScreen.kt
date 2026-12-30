package com.mobileagent.app.ui.mcp

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobileagent.app.ui.theme.AppEmptyStateCard
import com.mobileagent.app.ui.theme.AppFabShape
import com.mobileagent.app.ui.theme.appCardBorder
import com.mobileagent.app.ui.theme.appCardColors
import com.mobileagent.app.ui.theme.appSegmentedButtonColors
import com.mobileagent.app.ui.theme.appTintedCardBorder
import com.mobileagent.app.ui.theme.appTopAppBarColors
import com.mobileagent.app.ui.models.parseHeadersLines
import com.mobileagent.core.model.EndpointSecurityPolicy
import com.mobileagent.core.model.McpAuthType
import com.mobileagent.core.model.McpConnectionTestResult
import com.mobileagent.core.model.McpServerConfig
import com.mobileagent.core.model.McpToolConfig
import com.mobileagent.core.model.McpTransportType
import com.mobileagent.core.model.PhoneMcpBindMode
import com.mobileagent.core.model.PhoneMcpCallRecord
import com.mobileagent.core.model.PhoneMcpServerConfig
import com.mobileagent.core.model.PhoneMcpServerStatus
import com.mobileagent.core.model.SafetyDecision
import com.mobileagent.core.model.ToolDefinition
import com.mobileagent.core.model.ToolNamespace
import com.mobileagent.core.model.ToolRiskHint
import com.mobileagent.core.model.ToolRiskOverride
import kotlinx.coroutines.launch

private enum class McpTab(val label: String) {
    REMOTE_CLIENT("远程 MCP 客户端"),
    PHONE_SERVER("手机 MCP Server"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun McpScreen(
    viewModel: McpViewModel,
    modifier: Modifier = Modifier,
) {
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val toolsByServer by viewModel.toolsByServer.collectAsStateWithLifecycle()
    val phoneConfig by viewModel.phoneServerConfig.collectAsStateWithLifecycle()
    val phoneStatus by viewModel.phoneServerStatus.collectAsStateWithLifecycle()
    val phoneToken by viewModel.phoneServerToken.collectAsStateWithLifecycle()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var selectedTab by rememberSaveable { mutableStateOf(McpTab.REMOTE_CLIENT) }
    var editingServerId by rememberSaveable { mutableStateOf<String?>(null) }
    var editingBearer by rememberSaveable { mutableStateOf("") }
    var editingHeaders by rememberSaveable { mutableStateOf("") }
    var showEditor by rememberSaveable { mutableStateOf(false) }

    val editingServer = editingServerId?.let { id -> servers.firstOrNull { it.id == id } }

    val exposedPhoneTools = remember { viewModel.listExposedPhoneTools() }

    LaunchedEffect(uiState.statusBanner) {
        uiState.statusBanner?.let { banner ->
            snackbarHostState.showSnackbar(banner)
            viewModel.clearBanner()
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("双向 MCP 管理") },
                colors = appTopAppBarColors(),
            )
        },
        floatingActionButton = {
            if (selectedTab == McpTab.REMOTE_CLIENT) {
                FloatingActionButton(
                    onClick = {
                        editingServerId = null
                        editingBearer = ""
                        editingHeaders = ""
                        showEditor = true
                    },
                    shape = AppFabShape,
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ) {
                    Icon(Icons.Default.Add, contentDescription = "添加远程 MCP Server")
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "mcp-mode-switcher") {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    McpTab.entries.forEachIndexed { index, tab ->
                        SegmentedButton(
                            selected = selectedTab == tab,
                            onClick = { selectedTab = tab },
                            colors = appSegmentedButtonColors(),
                            shape = SegmentedButtonDefaults.itemShape(
                                index = index,
                                count = McpTab.entries.size,
                            ),
                            label = { Text(tab.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
            }

            if (selectedTab == McpTab.REMOTE_CLIENT) {
                if (servers.isEmpty()) {
                    item(key = "empty-remote") {
                        AppEmptyStateCard(
                            icon = Icons.Default.Extension,
                            title = "尚未配置远程 MCP Server",
                            description = "支持 Streamable HTTP 或 Legacy HTTP+SSE 协议，接入后 Agent 可直接调用外部工具服务。",
                            actionLabel = "添加远程 MCP Server",
                            onAction = {
                                editingServerId = null
                                editingBearer = ""
                                editingHeaders = ""
                                showEditor = true
                            },
                        )
                    }
                }

                items(servers, key = { it.id }) { server ->
                    McpServerCard(
                        server = server,
                        tools = toolsByServer[server.id].orEmpty(),
                        isBusy = server.id in uiState.busyServerIds,
                        testResult = uiState.testResults[server.id],
                        onToggleEnabled = { viewModel.toggleServerEnabled(server.id, it) },
                        onTest = { viewModel.testConnection(server) },
                        onRefreshTools = { viewModel.refreshTools(server) },
                        onEdit = {
                            scope.launch {
                                val (token, headers) = viewModel.loadServerSecrets(server.id)
                                editingServerId = server.id
                                editingBearer = token
                                editingHeaders = headers.entries.joinToString("\n") { "${it.key}: ${it.value}" }
                                showEditor = true
                            }
                        },
                        onDelete = { viewModel.deleteServer(server.id) },
                        onToggleTool = { toolName, enabled -> viewModel.toggleToolEnabled(server.id, toolName, enabled) },
                        onChangeToolRisk = { toolName, override ->
                            viewModel.updateToolRiskOverride(server.id, toolName, override)
                        },
                    )
                }
            } else {
                item(key = "phone-mcp-server") {
                    PhoneMcpServerControlCard(
                        config = phoneConfig,
                        status = phoneStatus,
                        busy = uiState.phoneServerBusy,
                        onToggleServer = viewModel::togglePhoneMcpServer,
                        onEmergencyDisconnect = viewModel::emergencyDisconnectPhoneServer,
                        onChangeBindMode = viewModel::updatePhoneServerBindMode,
                        onUpdatePort = viewModel::updatePhoneServerPort,
                        onToggleMdns = viewModel::togglePhoneServerMdns,
                        onToggleVirtualDisplay = viewModel::togglePhoneServerVirtualDisplay,
                        onCopyAdbCommand = { cmd ->
                            copySensitiveToClipboard(context, "ADB Forward Command", cmd)
                            viewModel.notifyBanner("已复制 USB 端口转发命令：$cmd")
                        },
                    )
                }
                item(key = "phone-mcp-auth") {
                    PhoneMcpAuthAndClientConfigCard(
                        token = phoneToken,
                        status = phoneStatus,
                        config = phoneConfig,
                        onRegenerateToken = viewModel::regeneratePhoneServerToken,
                        onCopyToken = {
                            if (phoneToken.isNotBlank()) {
                                copySensitiveToClipboard(context, "Phone MCP Bearer Token", phoneToken)
                                viewModel.notifyBanner("已复制 Bearer Token（已标记敏感内容）")
                            }
                        },
                        onCopyClientConfig = {
                            scope.launch {
                                val json = viewModel.buildPhoneClientConfigJson()
                                copySensitiveToClipboard(context, "Phone MCP Client Config", json)
                                viewModel.notifyBanner("已复制标准 MCP 客户端配置 JSON（支持 Claude Code / Cursor / Antigravity）")
                            }
                        },
                    )
                }
                item(key = "phone-mcp-tools") {
                    ExposedPhoneToolsCard(tools = exposedPhoneTools)
                }
                if (phoneStatus.recentCalls.isNotEmpty()) {
                    item(key = "phone-mcp-audit") {
                        PhoneMcpAuditLogCard(records = phoneStatus.recentCalls)
                    }
                }
            }
        }
    }

    if (showEditor) {
        McpServerEditorDialog(
            initial = editingServer,
            initialBearer = editingBearer,
            initialHeadersText = editingHeaders,
            onDismiss = { showEditor = false },
            onSave = { name, url, transport, auth, timeoutMs, bearer, headers ->
                if (
                    viewModel.saveServer(
                        existingId = editingServer?.id,
                        name = name,
                        url = url,
                        transportType = transport,
                        authType = auth,
                        timeoutMs = timeoutMs,
                        bearerToken = bearer,
                        customHeaders = headers,
                    )
                ) {
                    showEditor = false
                }
            },
        )
    }
}

@Composable
private fun PhoneMcpServerControlCard(
    config: PhoneMcpServerConfig,
    status: PhoneMcpServerStatus,
    busy: Boolean,
    onToggleServer: (Boolean) -> Unit,
    onEmergencyDisconnect: () -> Unit,
    onChangeBindMode: (PhoneMcpBindMode) -> Unit,
    onUpdatePort: (Int) -> Unit,
    onToggleMdns: (Boolean) -> Unit,
    onToggleVirtualDisplay: (Boolean) -> Unit,
    onCopyAdbCommand: (String) -> Unit,
) {
    var portInput by remember(config.port) { mutableStateOf(config.port.toString()) }
    val activeBindMode = if (status.isRunning) status.bindMode else config.bindMode
    val activePort = if (status.isRunning) status.port else config.port
    val adbCommand = status.adbForwardCommand
        ?: if (activeBindMode == PhoneMcpBindMode.USB_LOOPBACK) {
            "adb forward tcp:$activePort tcp:$activePort"
        } else {
            null
        }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = if (status.isRunning) {
            CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
            )
        } else {
            appCardColors()
        },
        border = if (status.isRunning) {
            appTintedCardBorder(MaterialTheme.colorScheme.secondary)
        } else {
            appCardBorder()
        },
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Lan,
                    contentDescription = null,
                    tint = if (status.isRunning) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "手机 MCP Server 模式（局域网 / USB）",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "默认关闭。暴露标准 Streamable HTTP（/mcp），强制 Bearer Token 与 Origin/Host 防 DNS 重绑定校验，供 Claude Code / Cursor / Antigravity 直接操控真机。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                } else {
                    Switch(checked = status.isRunning, onCheckedChange = onToggleServer)
                }
            }

            if (status.isRunning) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "Endpoint：${status.endpointUrl ?: "http://${status.lanIp}:${status.port}/mcp"}",
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = buildString {
                                append("累计调用：${status.totalCalls} 次")
                                if (status.mdnsRegistered) {
                                    append(" · mDNS 已广播 (${status.mdnsServiceName ?: config.serviceName}._mcp._tcp)")
                                }
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        status.activeToolCall?.let { active ->
                            Text(
                                text = "● 正在执行远程调用：$active",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        status.lastCallSummary?.takeIf { it.isNotBlank() }?.let { summary ->
                            Text(
                                text = summary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                Button(
                    onClick = onEmergencyDisconnect,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("一键急停并断开 MCP Server")
                }
            }

            status.lastError?.takeIf { it.isNotBlank() }?.let { err ->
                Text(
                    text = "最近错误：$err",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            HorizontalDivider()

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("连接绑定模式", style = MaterialTheme.typography.labelLarge)
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    PhoneMcpBindMode.entries.forEachIndexed { index, mode ->
                        SegmentedButton(
                            selected = config.bindMode == mode,
                            onClick = { if (!busy && config.bindMode != mode) onChangeBindMode(mode) },
                            colors = appSegmentedButtonColors(),
                            shape = SegmentedButtonDefaults.itemShape(
                                index = index,
                                count = PhoneMcpBindMode.entries.size,
                            ),
                            label = { Text(mode.displayName(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
                Text(
                    text = when (config.bindMode) {
                        PhoneMcpBindMode.LAN_IPV4 -> "仅绑定 Wi-Fi/以太网局域网 IPv4（跳过蜂窝网络），适合同局域网无线连接。"
                        PhoneMcpBindMode.USB_LOOPBACK -> "仅绑定本机 127.0.0.1 回环，零局域网暴露面，连接数据线后执行 adb forward 即可直连。"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (adbCommand != null) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "电脑端先执行端口转发：",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = adbCommand,
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        IconButton(onClick = { onCopyAdbCommand(adbCommand) }, modifier = Modifier.size(32.dp)) {
                            Icon(
                                Icons.Default.ContentCopy,
                                contentDescription = "复制 adb forward 命令",
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = portInput,
                    onValueChange = { portInput = it.filter(Char::isDigit).take(5) },
                    label = { Text("监听端口") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = {
                        val parsed = portInput.toIntOrNull()
                        if (parsed != null && parsed in PhoneMcpServerConfig.MIN_PORT..PhoneMcpServerConfig.MAX_PORT) {
                            onUpdatePort(parsed)
                        }
                    },
                    enabled = portInput.toIntOrNull() != config.port &&
                        (portInput.toIntOrNull() ?: 0) in PhoneMcpServerConfig.MIN_PORT..PhoneMcpServerConfig.MAX_PORT,
                ) {
                    Text("应用端口")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("mDNS / NSD 局域网自动发现", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = if (config.bindMode == PhoneMcpBindMode.USB_LOOPBACK) {
                            "USB 回环模式下自动停用局域网广播"
                        } else {
                            "可选注册 _mcp._tcp. 服务供同局域网客户端发现"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = config.mdnsEnabled && config.bindMode == PhoneMcpBindMode.LAN_IPV4,
                    enabled = config.bindMode == PhoneMcpBindMode.LAN_IPV4,
                    onCheckedChange = onToggleMdns,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("在 Shizuku 后台虚拟屏执行远程操屏", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = "Shizuku 就绪时隔离执行；不可用或受限时平滑回退主屏",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = config.useVirtualDisplay, onCheckedChange = onToggleVirtualDisplay)
            }
        }
    }
}

@Composable
private fun PhoneMcpAuthAndClientConfigCard(
    token: String,
    status: PhoneMcpServerStatus,
    config: PhoneMcpServerConfig,
    onRegenerateToken: () -> Unit,
    onCopyToken: () -> Unit,
    onCopyClientConfig: () -> Unit,
) {
    var revealToken by remember { mutableStateOf(false) }
    val maskedToken = remember(token, revealToken) {
        when {
            token.isBlank() -> "（生成中...）"
            revealToken -> token
            token.length <= 8 -> "••••••••"
            else -> "${token.take(4)}••••••••••••${token.takeLast(4)}"
        }
    }
    val activeBindMode = if (status.isRunning) status.bindMode else config.bindMode
    val displayIp = if (activeBindMode == PhoneMcpBindMode.USB_LOOPBACK) {
        PhoneMcpServerConfig.LOOPBACK_HOST
    } else {
        status.lanIp ?: "192.168.1.100"
    }
    val displayPort = if (status.isRunning) status.port else config.port

    Card(modifier = Modifier.fillMaxWidth(), colors = appCardColors(), border = appCardBorder()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.Key, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    text = "强制 Bearer Token 鉴权与客户端配置",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(
                text = "随机 Token 使用 Android Keystore 加密持久化，仅绑定局域网地址；所有远程触发的高危操作均强制走本机 SafetyGuard 弹窗审批。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = maskedToken,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { revealToken = !revealToken }, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = if (revealToken) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = if (revealToken) "隐藏 Token" else "显示 Token",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(onClick = onCopyToken, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "复制 Token", modifier = Modifier.size(18.dp))
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onRegenerateToken,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("重置 Token")
                }
                Button(
                    onClick = onCopyClientConfig,
                    modifier = Modifier.weight(1.3f),
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("复制客户端配置 JSON")
                }
            }

            Text(
                text = "预览：http://$displayIp:$displayPort/mcp (Authorization: Bearer <token>)",
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                        RoundedCornerShape(6.dp),
                    )
                    .padding(8.dp),
            )
        }
    }
}

@Composable
private fun ExposedPhoneToolsCard(tools: List<ToolDefinition>) {
    var expanded by remember { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth(), colors = appCardColors(), border = appCardBorder()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "本机暴露的标准 MCP 工具与资源（${tools.size} 工具 · 3 资源）",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "含 DeviceController / SoM 截图工具，以及 mobile://screen/current、apps/installed、skills/catalog 只读资源",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                )
            }
            if (expanded) {
                Spacer(modifier = Modifier.height(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    tools.forEach { tool ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = "${tool.name} [${tool.riskHint.name}]",
                                    fontFamily = FontFamily.Monospace,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = tool.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PhoneMcpAuditLogCard(records: List<PhoneMcpCallRecord>) {
    var expanded by remember { mutableStateOf(true) }
    val timeFormat = remember { java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()) }

    Card(modifier = Modifier.fillMaxWidth(), colors = appCardColors(), border = appCardBorder()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "远程 MCP 调用审计日志（最近 ${records.size} 条）",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "实时记录桌面端每一次工具执行与资源读取的安全判定、耗时与结果",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                )
            }
            if (expanded) {
                Spacer(modifier = Modifier.height(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    records.take(15).forEach { record ->
                        val statusColor = when {
                            record.isError ||
                                record.safetyDecision == SafetyDecision.DENIED ||
                                record.safetyDecision == SafetyDecision.BLOCKED -> MaterialTheme.colorScheme.errorContainer
                            record.safetyDecision == SafetyDecision.APPROVED -> MaterialTheme.colorScheme.tertiaryContainer
                            else -> MaterialTheme.colorScheme.secondaryContainer
                        }
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "#${record.id} ${record.target}",
                                        fontFamily = FontFamily.Monospace,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Surface(color = statusColor, shape = RoundedCornerShape(6.dp)) {
                                        Text(
                                            text = buildString {
                                                append(record.safetyDecision?.name ?: if (record.isError) "ERR" else "OK")
                                                append(" · ${record.durationMs}ms")
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                                Text(
                                    text = "${timeFormat.format(java.util.Date(record.timestampMs))} · ${record.summary}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun McpServerCard(
    server: McpServerConfig,
    tools: List<McpToolConfig>,
    isBusy: Boolean,
    testResult: McpConnectionTestResult?,
    onToggleEnabled: (Boolean) -> Unit,
    onTest: () -> Unit,
    onRefreshTools: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onToggleTool: (String, Boolean) -> Unit,
    onChangeToolRisk: (String, ToolRiskOverride) -> Unit,
) {
    var expandTools by remember(server.id) { mutableStateOf(false) }

    Card(modifier = Modifier.fillMaxWidth(), colors = appCardColors(), border = appCardBorder()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = server.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = server.url,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "${server.transportType.displayName()} · ${server.authType.displayName()}" +
                            (server.lastLatencyMs?.let { " · ${it}ms" } ?: ""),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = server.enabled, onCheckedChange = onToggleEnabled)
            }

            server.lastError?.let { err ->
                Text(
                    text = "最近错误：$err",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            testResult?.let { res ->
                Text(
                    text = (if (res.success) "✓ " else "✗ ") + res.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (res.success) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FlowRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AssistChip(
                        onClick = onTest,
                        enabled = !isBusy,
                        label = { Text("连接测试") },
                        leadingIcon = {
                            if (isBusy) {
                                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Default.NetworkCheck, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                        },
                    )
                    AssistChip(
                        onClick = onRefreshTools,
                        enabled = !isBusy,
                        label = { Text("刷新工具 (${tools.size})") },
                        leadingIcon = {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        },
                    )
                }
                IconButton(onClick = onEdit, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Edit, contentDescription = "编辑", modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Delete, contentDescription = "删除", modifier = Modifier.size(18.dp))
                }
            }

            if (tools.isNotEmpty()) {
                HorizontalDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { expandTools = !expandTools }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "已发现工具列表（${tools.count { it.enabled }}/${tools.size} 已启用）",
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Icon(
                        if (expandTools) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                    )
                }

                if (expandTools) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        tools.forEach { tool ->
                            McpToolRow(
                                serverId = server.id,
                                tool = tool,
                                onToggleEnabled = { onToggleTool(tool.toolName, it) },
                                onChangeRisk = { onChangeToolRisk(tool.toolName, it) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun McpToolRow(
    serverId: String,
    tool: McpToolConfig,
    onToggleEnabled: (Boolean) -> Unit,
    onChangeRisk: (ToolRiskOverride) -> Unit,
) {
    val riskColor = when (tool.derivedRiskHint) {
        ToolRiskHint.READ_ONLY -> MaterialTheme.colorScheme.secondaryContainer
        ToolRiskHint.DESTRUCTIVE, ToolRiskHint.HUMAN_TAKEOVER -> MaterialTheme.colorScheme.errorContainer
        ToolRiskHint.MUTATING -> MaterialTheme.colorScheme.surfaceVariant
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = ToolNamespace.mcpToolName(serverId, tool.toolName),
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (tool.description.isNotBlank()) {
                        Text(
                            text = tool.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Switch(checked = tool.enabled, onCheckedChange = onToggleEnabled)
            }

            Spacer(modifier = Modifier.height(6.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Surface(color = riskColor, shape = RoundedCornerShape(6.dp)) {
                    Text(
                        text = "MCP标注: ${tool.derivedRiskHint.name}",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val options = listOf(
                    ToolRiskOverride.AUTO to "自动策略",
                    ToolRiskOverride.ALWAYS_ALLOW to "始终免确认",
                    ToolRiskOverride.ALWAYS_CONFIRM to "始终需确认",
                )
                options.forEach { (override, label) ->
                    FilterChip(
                        selected = tool.riskOverride == override,
                        onClick = { onChangeRisk(override) },
                        label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun McpServerEditorDialog(
    initial: McpServerConfig?,
    initialBearer: String,
    initialHeadersText: String,
    onDismiss: () -> Unit,
    onSave: (
        name: String,
        url: String,
        transport: McpTransportType,
        auth: McpAuthType,
        timeoutMs: Long,
        bearer: String?,
        headers: Map<String, String>?,
    ) -> Unit,
) {
    var name by rememberSaveable(initial?.id) { mutableStateOf(initial?.name ?: "") }
    var url by rememberSaveable(initial?.id) { mutableStateOf(initial?.url ?: "") }
    var transport by rememberSaveable(initial?.id) { mutableStateOf(initial?.transportType ?: McpTransportType.AUTO) }
    var auth by rememberSaveable(initial?.id) { mutableStateOf(initial?.authType ?: McpAuthType.NONE) }
    var timeoutText by rememberSaveable(initial?.id) { mutableStateOf((initial?.timeoutMs ?: 30_000L).toString()) }
    var bearer by rememberSaveable(initial?.id) { mutableStateOf(initialBearer) }
    var headersText by rememberSaveable(initial?.id) { mutableStateOf(initialHeadersText) }

    val urlError = remember(url) {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) {
            null
        } else {
            EndpointSecurityPolicy.validateEndpointUrl(trimmed).exceptionOrNull()?.message
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "添加远程 MCP Server" else "编辑 MCP Server") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("名称") },
                    placeholder = { Text("例如 Home Gateway / Notion MCP") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("远程 Endpoint URL") },
                    placeholder = { Text("https://example.com/mcp") },
                    singleLine = true,
                    isError = urlError != null,
                    supportingText = urlError?.let { err -> { Text(err) } },
                    modifier = Modifier.fillMaxWidth(),
                )

                Text("传输协议", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    McpTransportType.entries.forEach { t ->
                        FilterChip(
                            selected = transport == t,
                            onClick = { transport = t },
                            label = { Text(t.displayName()) },
                        )
                    }
                }

                Text("鉴权方式（Keystore 加密保存）", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    McpAuthType.entries.forEach { a ->
                        FilterChip(
                            selected = auth == a,
                            onClick = { auth = a },
                            label = { Text(a.displayName()) },
                        )
                    }
                }

                when (auth) {
                    McpAuthType.NONE -> Unit
                    McpAuthType.BEARER -> {
                        OutlinedTextField(
                            value = bearer,
                            onValueChange = { bearer = it },
                            label = { Text("Bearer Token") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    McpAuthType.CUSTOM_HEADERS -> {
                        OutlinedTextField(
                            value = headersText,
                            onValueChange = { headersText = it },
                            label = { Text("自定义 Headers（每行 Key: Value）") },
                            minLines = 2,
                            maxLines = 5,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                OutlinedTextField(
                    value = timeoutText,
                    onValueChange = { timeoutText = it.filter { ch -> ch.isDigit() } },
                    label = { Text("超时时间 (ms)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        name,
                        url,
                        transport,
                        auth,
                        timeoutText.toLongOrNull() ?: 30_000L,
                        if (auth == McpAuthType.BEARER) bearer else null,
                        if (auth == McpAuthType.CUSTOM_HEADERS) parseHeadersLines(headersText) else null,
                    )
                },
                enabled = url.isNotBlank() && urlError == null && name.isNotBlank(),
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}

private fun copySensitiveToClipboard(context: Context, label: String, text: String) {
    val manager = context.getSystemService(ClipboardManager::class.java) ?: return
    val clip = ClipData.newPlainText(label, text)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
    manager.setPrimaryClip(clip)
}
