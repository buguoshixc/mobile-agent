package com.mobileagent.app.ui.mcp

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobileagent.app.ui.models.parseHeadersLines
import com.mobileagent.core.model.McpAuthType
import com.mobileagent.core.model.McpConnectionTestResult
import com.mobileagent.core.model.McpServerConfig
import com.mobileagent.core.model.McpToolConfig
import com.mobileagent.core.model.McpTransportType
import com.mobileagent.core.model.ToolNamespace
import com.mobileagent.core.model.ToolRiskHint
import com.mobileagent.core.model.ToolRiskOverride
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun McpScreen(
    viewModel: McpViewModel,
    modifier: Modifier = Modifier,
) {
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    val toolsByServer by viewModel.toolsByServer.collectAsStateWithLifecycle()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var editingServer by remember { mutableStateOf<McpServerConfig?>(null) }
    var editingBearer by remember { mutableStateOf("") }
    var editingHeaders by remember { mutableStateOf("") }
    var showEditor by remember { mutableStateOf(false) }

    LaunchedEffect(uiState.statusBanner) {
        uiState.statusBanner?.let { banner ->
            snackbarHostState.showSnackbar(banner)
            viewModel.clearBanner()
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(title = { Text("远程 MCP 服务管理") })
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    editingServer = null
                    editingBearer = ""
                    editingHeaders = ""
                    showEditor = true
                },
            ) {
                Icon(Icons.Default.Add, contentDescription = "添加 MCP Server")
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (servers.isEmpty()) {
                item {
                    Text(
                        text = "尚未配置远程 MCP Server。点击右下角 + 添加支持 Streamable HTTP 或 Legacy HTTP+SSE 的远程工具服务。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                            editingServer = server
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
        }
    }

    if (showEditor) {
        McpServerEditorDialog(
            initial = editingServer,
            initialBearer = editingBearer,
            initialHeadersText = editingHeaders,
            onDismiss = { showEditor = false },
            onSave = { name, url, transport, auth, timeoutMs, bearer, headers ->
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
                showEditor = false
            },
        )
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

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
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
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var url by remember { mutableStateOf(initial?.url ?: "") }
    var transport by remember { mutableStateOf(initial?.transportType ?: McpTransportType.AUTO) }
    var auth by remember { mutableStateOf(initial?.authType ?: McpAuthType.NONE) }
    var timeoutText by remember { mutableStateOf((initial?.timeoutMs ?: 30_000L).toString()) }
    var bearer by remember { mutableStateOf(initialBearer) }
    var headersText by remember { mutableStateOf(initialHeadersText) }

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
                enabled = url.isNotBlank() && name.isNotBlank(),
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
