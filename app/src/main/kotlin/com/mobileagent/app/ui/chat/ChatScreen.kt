package com.mobileagent.app.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobileagent.core.model.ApprovalRequest
import com.mobileagent.core.model.ChatMessage
import com.mobileagent.core.model.MessageRole
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

private val PrettyJson = Json { prettyPrint = true }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    onOpenTrace: (String) -> Unit,
    onNavigateToModels: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sessions by viewModel.sessions.collectAsStateWithLifecycle()
    val activeSessionId by viewModel.activeSessionId.collectAsStateWithLifecycle()
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val runState by viewModel.runUiState.collectAsStateWithLifecycle()
    val profiles by viewModel.modelProfiles.collectAsStateWithLifecycle()
    val pendingApproval by viewModel.pendingApproval.collectAsStateWithLifecycle()

    var inputText by remember { mutableStateOf("") }
    var showSessionMenu by remember { mutableStateOf(false) }

    val activeSession = sessions.firstOrNull { it.id == activeSessionId }
    val plannerProfile = profiles.firstOrNull { it.isDefaultPlanner } ?: profiles.firstOrNull()
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size, runState.streamingText.length, runState.liveSteps.size) {
        val total = messages.size + (if (runState.isRunning) 1 else 0)
        if (total > 0) {
            listState.animateScrollToItem(total - 1)
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Column {
                    Text(
                        text = activeSession?.title ?: "Mobile Agent",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = plannerProfile?.let { "规划模型: ${it.name} (${it.modelId})" }
                            ?: "未配置模型，请前往「模型」页添加",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            actions = {
                Box {
                    IconButton(onClick = { showSessionMenu = true }) {
                        Icon(Icons.Default.Forum, contentDescription = "切换会话")
                    }
                    DropdownMenu(
                        expanded = showSessionMenu,
                        onDismissRequest = { showSessionMenu = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("新建对话") },
                            leadingIcon = { Icon(Icons.Default.Add, contentDescription = null) },
                            onClick = {
                                showSessionMenu = false
                                viewModel.createNewSession()
                            },
                        )
                        sessions.forEach { session ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = session.title,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        fontWeight = if (session.id == activeSessionId) FontWeight.Bold else FontWeight.Normal,
                                    )
                                },
                                trailingIcon = {
                                    IconButton(
                                        onClick = {
                                            viewModel.deleteSession(session.id)
                                        },
                                        modifier = Modifier.size(28.dp),
                                    ) {
                                        Icon(
                                            Icons.Default.Delete,
                                            contentDescription = "删除会话",
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                },
                                onClick = {
                                    showSessionMenu = false
                                    viewModel.selectSession(session.id)
                                },
                            )
                        }
                    }
                }
                IconButton(
                    onClick = { viewModel.createNewSession() },
                    enabled = !runState.isRunning,
                ) {
                    Icon(Icons.Default.Add, contentDescription = "新建会话")
                }
            },
        )

        if (runState.errorBanner != null) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = runState.errorBanner.orEmpty(),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    if (plannerProfile == null) {
                        TextButton(onClick = onNavigateToModels) {
                            Text("去配置")
                        }
                    }
                    TextButton(onClick = { viewModel.dismissError() }) {
                        Text("关闭")
                    }
                }
            }
        }

        if (runState.mcpWarnings.isNotEmpty()) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "部分 MCP Server 未就绪：${runState.mcpWarnings.joinToString("；")}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (messages.isEmpty() && !runState.isRunning) {
                item {
                    EmptyChatPlaceholder(
                        hasModel = plannerProfile != null,
                        onNavigateToModels = onNavigateToModels,
                    )
                }
            }

            items(messages, key = { it.id }) { message ->
                ChatMessageBubble(
                    message = message,
                    onOpenTrace = onOpenTrace,
                )
            }

            if (runState.isRunning) {
                item(key = "live-run-card") {
                    LiveRunCard(
                        runState = runState,
                        onStop = { viewModel.stopCurrentRun() },
                        onOpenTrace = {
                            runState.activeRunId?.let(onOpenTrace)
                        },
                    )
                }
            }
        }

        Surface(
            tonalElevation = 3.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    placeholder = { Text("输入指令，优先通过已连 MCP 工具执行...") },
                    modifier = Modifier.weight(1f),
                    maxLines = 4,
                    enabled = !runState.isRunning,
                )
                Spacer(modifier = Modifier.width(8.dp))
                if (runState.isRunning) {
                    FilledIconButton(
                        onClick = { viewModel.stopCurrentRun() },
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = "一键停止")
                    }
                } else {
                    FilledIconButton(
                        onClick = {
                            val toSend = inputText
                            inputText = ""
                            viewModel.sendMessage(toSend)
                        },
                        enabled = inputText.isNotBlank(),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "发送")
                    }
                }
            }
        }
    }

    pendingApproval?.let { req ->
        HighRiskApprovalDialog(
            request = req,
            onApprove = { viewModel.respondApproval(approved = true) },
            onDeny = { reason -> viewModel.respondApproval(approved = false, reason = reason) },
        )
    }
}

@Composable
private fun EmptyChatPlaceholder(
    hasModel: Boolean,
    onNavigateToModels: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Text(
                text = "Mobile Agent · Milestone 1",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "端侧 ReAct 编排引擎 + 远程 MCP 工具闭环已就绪。支持多供应商大模型（OpenAI / Gemini / Anthropic）、流式输出、高危工具弹窗审批与完整轨迹回放。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!hasModel) {
                Spacer(modifier = Modifier.height(12.dp))
                Button(onClick = onNavigateToModels) {
                    Text("先去配置大模型 API Key")
                }
            }
        }
    }
}

@Composable
private fun ChatMessageBubble(
    message: ChatMessage,
    onOpenTrace: (String) -> Unit,
) {
    val isUser = message.role == MessageRole.USER
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
    ) {
        Column(
            horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
            modifier = Modifier.widthIn(max = 320.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(
                    topStart = 16.dp,
                    topEnd = 16.dp,
                    bottomStart = if (isUser) 16.dp else 4.dp,
                    bottomEnd = if (isUser) 4.dp else 16.dp,
                ),
                color = if (isUser) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
            ) {
                Text(
                    text = message.content,
                    color = if (isUser) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
            if (!isUser && !message.runId.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                AssistChip(
                    onClick = { onOpenTrace(message.runId!!) },
                    label = { Text("查看执行轨迹", style = MaterialTheme.typography.labelSmall) },
                    leadingIcon = {
                        Icon(
                            Icons.Default.Timeline,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun LiveRunCard(
    runState: ChatRunUiState,
    onStop: () -> Unit,
    onOpenTrace: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${runState.agentState.name} · 已执行 ${runState.liveSteps.size} 步",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = runState.statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                TextButton(onClick = onOpenTrace) {
                    Text("轨迹")
                }
                TextButton(
                    onClick = onStop,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Text("停止")
                }
            }

            if (runState.liveSteps.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                val latest = runState.liveSteps.last()
                Text(
                    text = buildString {
                        append("最近一步 #${latest.stepIndex + 1}: ")
                        append(latest.toolName ?: latest.stepType.name)
                        latest.safetyDecision?.let { append(" [$it]") }
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }

            if (runState.streamingText.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = runState.streamingText,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun HighRiskApprovalDialog(
    request: ApprovalRequest,
    onApprove: () -> Unit,
    onDeny: (String?) -> Unit,
) {
    var denyReason by remember(request.id) { mutableStateOf("") }
    val formattedArgs = remember(request.id) {
        runCatching { PrettyJson.encodeToString(JsonObject.serializer(), request.arguments) }
            .getOrDefault(request.arguments.toString())
    }

    AlertDialog(
        onDismissRequest = { /* 高危操作必须显式选择允许或拒绝 */ },
        icon = {
            Icon(
                Icons.Default.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
            )
        },
        title = {
            Text(text = "高危工具调用确认")
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "工具：${request.toolName}",
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = "风险级别：${request.riskHint.name}",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.labelMedium,
                )
                Text(
                    text = "拦截原因：${request.reason}",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = "调用参数：",
                    style = MaterialTheme.typography.labelMedium,
                )
                Text(
                    text = formattedArgs,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            MaterialTheme.colorScheme.surfaceVariant,
                            RoundedCornerShape(8.dp),
                        )
                        .padding(8.dp),
                )
                OutlinedTextField(
                    value = denyReason,
                    onValueChange = { denyReason = it },
                    label = { Text("拒绝原因（可选，将反馈给模型）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onApprove,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            ) {
                Text("允许本次")
            }
        },
        dismissButton = {
            OutlinedButton(onClick = { onDeny(denyReason.takeIf { it.isNotBlank() }) }) {
                Text("拒绝")
            }
        },
    )
}
