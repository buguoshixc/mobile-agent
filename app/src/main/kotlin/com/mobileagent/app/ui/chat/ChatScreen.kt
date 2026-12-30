package com.mobileagent.app.ui.chat

import android.Manifest
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.platform.LocalDensity
import com.mobileagent.app.voice.VoiceGesturePolicy
import com.mobileagent.app.voice.VoiceReleaseOutcome
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobileagent.app.runtime.AppLaunchCommand
import com.mobileagent.app.runtime.AppLaunchCommandBus
import com.mobileagent.app.service.AgentForegroundService
import com.mobileagent.app.ui.common.MacroParameterInputDialog
import com.mobileagent.app.ui.trace.TraceExportCacheCleaner
import com.mobileagent.app.voice.VoicePermissionBridge
import com.mobileagent.core.model.ApprovalRequest
import com.mobileagent.core.model.ChatMessage
import com.mobileagent.core.model.ChatSession
import com.mobileagent.core.model.ChatSessionExporter
import com.mobileagent.core.model.MessageRole
import com.mobileagent.core.model.SkillDefinition
import com.mobileagent.core.model.TakeoverRequest
import com.mobileagent.core.model.TakeoverTriggerType
import com.mobileagent.core.model.VoiceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File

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
    val enabledMcpServers by viewModel.enabledMcpServers.collectAsStateWithLifecycle()
    val selectedMcpServerIds by viewModel.selectedMcpServerIds.collectAsStateWithLifecycle()
    val macroSkills by viewModel.macroSkills.collectAsStateWithLifecycle()
    val floatingBallEnabled by viewModel.floatingBallEnabled.collectAsStateWithLifecycle()
    val voiceState by viewModel.voiceState.collectAsStateWithLifecycle()
    val pendingLaunchCommand by AppLaunchCommandBus.pendingCommand.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val exportScope = rememberCoroutineScope()

    var inputText by rememberSaveable { mutableStateOf("") }
    var showSessionMenu by remember { mutableStateOf(false) }
    var sessionSearchQuery by rememberSaveable { mutableStateOf("") }
    var showMacroMenu by remember { mutableStateOf(false) }
    var pendingParamMacroSkill by remember { mutableStateOf<SkillDefinition?>(null) }
    var renamingSession by remember { mutableStateOf<ChatSession?>(null) }
    var renameDraft by rememberSaveable { mutableStateOf("") }
    var overlayPermissionMessage by remember { mutableStateOf<String?>(null) }
    var voiceReadyHint by remember { mutableStateOf<String?>(null) }
    var micPressed by remember { mutableStateOf(false) }
    var micCancelZone by remember { mutableStateOf(false) }

    val voicePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            AgentForegroundService.refreshForegroundServiceTypeIfRunning(context)
            viewModel.clearVoiceState()
            voiceReadyHint = "麦克风权限已授予，按住麦克风按钮开始说话"
        } else {
            voiceReadyHint = "未授予麦克风权限，无法使用语音输入"
        }
    }

    val openOverlaySettings: () -> Unit = {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}"),
        )
        runCatching { context.startActivity(intent) }.onFailure {
            runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)) }
        }
    }

    LaunchedEffect(voiceState) {
        val state = voiceState
        if (state is VoiceState.Final) {
            val recognized = state.text.trim()
            if (recognized.isNotEmpty()) {
                inputText = if (inputText.isBlank()) {
                    recognized
                } else {
                    inputText.trimEnd() + " " + recognized
                }
            }
            voiceReadyHint = null
            viewModel.clearVoiceState()
        }
    }

    LaunchedEffect(pendingLaunchCommand) {
        when (val cmd = pendingLaunchCommand) {
            is AppLaunchCommand.PrefillSharedText -> {
                inputText = if (inputText.isBlank()) {
                    cmd.prompt
                } else {
                    inputText.trimEnd() + "\n" + cmd.prompt
                }
                AppLaunchCommandBus.consume(cmd)
            }

            AppLaunchCommand.NewChatSession -> {
                viewModel.createNewSession()
                AppLaunchCommandBus.consume(cmd)
            }

            null -> Unit
        }
    }

    val activeSession = sessions.firstOrNull { it.id == activeSessionId }
    val plannerProfile = profiles.firstOrNull { it.isDefaultPlanner } ?: profiles.firstOrNull()
    val listState = rememberLazyListState()
    val isNearBottom by remember {
        derivedStateOf {
            val layoutInfo = listState.layoutInfo
            val totalItems = layoutInfo.totalItemsCount
            if (totalItems <= 1) {
                true
            } else {
                val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                lastVisible >= totalItems - 2
            }
        }
    }

    LaunchedEffect(messages.size) {
        val total = messages.size + (if (runState.isRunning) 1 else 0)
        if (total > 0) {
            listState.animateScrollToItem(total - 1)
        }
    }

    LaunchedEffect(runState.streamingText.length, runState.liveSteps.size) {
        val total = messages.size + (if (runState.isRunning) 1 else 0)
        if (total > 0 && isNearBottom && !listState.isScrollInProgress) {
            listState.scrollToItem(total - 1)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding(),
    ) {
        TopAppBar(
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background,
            ),
            title = {
                Column {
                    Text(
                        text = activeSession?.title ?: "Mobile Agent",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(
                                    if (plannerProfile != null) {
                                        MaterialTheme.colorScheme.secondary
                                    } else {
                                        MaterialTheme.colorScheme.tertiary
                                    },
                                ),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = plannerProfile?.let { "${it.name} · ${it.modelId}" }
                                ?: "未配置模型，请前往「模型」页添加",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            actions = {
                if (macroSkills.isNotEmpty()) {
                    Box {
                        IconButton(
                            onClick = { showMacroMenu = true },
                            enabled = !runState.isRunning,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Bolt,
                                contentDescription = "一键快捷宏",
                                tint = if (runState.isRunning) {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                            )
                        }
                        DropdownMenu(
                            expanded = showMacroMenu,
                            onDismissRequest = { showMacroMenu = false },
                        ) {
                            macroSkills.forEach { skill ->
                                val stepCount = skill.macroPlan?.steps?.size ?: 0
                                val paramCount = skill.macroPlan?.parameters?.size ?: 0
                                DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(
                                                text = skill.name,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                fontWeight = FontWeight.Medium,
                                            )
                                            Text(
                                                text = buildString {
                                                    append("零 Token 快路径 · $stepCount 步")
                                                    if (paramCount > 0) append(" · $paramCount 个参数")
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.Bolt,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                    },
                                    onClick = {
                                        showMacroMenu = false
                                        if (skill.macroPlan?.hasParameters == true) {
                                            pendingParamMacroSkill = skill
                                        } else {
                                            viewModel.runMacroSkill(skill)
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
                IconButton(
                    onClick = {
                        if (floatingBallEnabled) {
                            AgentForegroundService.disableFloatingBall(context)
                            overlayPermissionMessage = null
                        } else if (Settings.canDrawOverlays(context)) {
                            AgentForegroundService.enableFloatingBall(context)
                            overlayPermissionMessage = null
                        } else {
                            overlayPermissionMessage = "开启悬浮球需要「显示在其他应用上层」权限，请先在系统设置中授权"
                            openOverlaySettings()
                        }
                    },
                    colors = if (floatingBallEnabled) {
                        IconButtonDefaults.iconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    } else {
                        IconButtonDefaults.iconButtonColors()
                    },
                ) {
                    Icon(
                        imageVector = Icons.Default.PictureInPictureAlt,
                        contentDescription = if (floatingBallEnabled) "关闭悬浮球" else "开启悬浮球",
                    )
                }
                Box {
                    IconButton(onClick = { showSessionMenu = true }) {
                        Icon(Icons.Default.Forum, contentDescription = "切换会话")
                    }
                    DropdownMenu(
                        expanded = showSessionMenu,
                        onDismissRequest = {
                            showSessionMenu = false
                            sessionSearchQuery = ""
                        },
                    ) {
                        DropdownMenuItem(
                            text = { Text("新建对话") },
                            leadingIcon = { Icon(Icons.Default.Add, contentDescription = null) },
                            onClick = {
                                showSessionMenu = false
                                sessionSearchQuery = ""
                                viewModel.createNewSession()
                            },
                        )
                        if (activeSession != null && messages.isNotEmpty()) {
                            DropdownMenuItem(
                                text = { Text("导出当前对话 (Markdown)") },
                                leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                                onClick = {
                                    val sessionToExport = activeSession
                                    val messagesToExport = messages
                                    showSessionMenu = false
                                    sessionSearchQuery = ""
                                    exportScope.launch {
                                        val fileResult = withContext(Dispatchers.IO) {
                                            runCatching {
                                                TraceExportCacheCleaner.prune(context.cacheDir)
                                                val exportDir = File(
                                                    context.cacheDir,
                                                    TraceExportCacheCleaner.EXPORTS_DIR_NAME,
                                                ).apply { mkdirs() }
                                                val file = File(
                                                    exportDir,
                                                    ChatSessionExporter.suggestedFileName(sessionToExport),
                                                )
                                                val markdown = ChatSessionExporter.toSanitizedMarkdown(
                                                    session = sessionToExport,
                                                    messages = messagesToExport,
                                                )
                                                file.writeText(markdown, Charsets.UTF_8)
                                                file
                                            }
                                        }
                                        fileResult.onSuccess { file ->
                                            runCatching {
                                                val uri = FileProvider.getUriForFile(
                                                    context,
                                                    "${context.packageName}.fileprovider",
                                                    file,
                                                )
                                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                                    type = "text/markdown"
                                                    putExtra(Intent.EXTRA_STREAM, uri)
                                                    putExtra(Intent.EXTRA_SUBJECT, sessionToExport.title)
                                                    clipData = ClipData.newRawUri(file.name, uri)
                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                }
                                                val chooser = Intent.createChooser(shareIntent, "导出脱敏对话 Markdown").apply {
                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                }
                                                context.startActivity(chooser)
                                            }.onFailure { err ->
                                                overlayPermissionMessage = "导出分享失败：${err.message ?: "无法启动分享"}"
                                            }
                                        }.onFailure { err ->
                                            overlayPermissionMessage = "导出对话失败：${err.message ?: "未知错误"}"
                                        }
                                    }
                                },
                            )
                        }
                        if (sessions.size > 3) {
                            OutlinedTextField(
                                value = sessionSearchQuery,
                                onValueChange = { sessionSearchQuery = it },
                                placeholder = { Text("搜索会话…", style = MaterialTheme.typography.bodySmall) },
                                leadingIcon = {
                                    Icon(
                                        Icons.Default.Search,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodySmall,
                                modifier = Modifier
                                    .widthIn(min = 220.dp, max = 260.dp)
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                        val filteredSessions = remember(sessions, sessionSearchQuery) {
                            val q = sessionSearchQuery.trim()
                            if (q.isEmpty()) sessions else sessions.filter { it.title.contains(q, ignoreCase = true) }
                        }
                        filteredSessions.forEach { session ->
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
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconButton(
                                            onClick = {
                                                showSessionMenu = false
                                                sessionSearchQuery = ""
                                                renamingSession = session
                                                renameDraft = session.title
                                            },
                                            modifier = Modifier.size(28.dp),
                                        ) {
                                            Icon(
                                                Icons.Default.Edit,
                                                contentDescription = "重命名会话",
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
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
                                    }
                                },
                                onClick = {
                                    showSessionMenu = false
                                    sessionSearchQuery = ""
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

        if (overlayPermissionMessage != null) {
            InlineBanner(
                icon = Icons.Default.Info,
                text = overlayPermissionMessage.orEmpty(),
                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
            ) {
                TextButton(onClick = openOverlaySettings) {
                    Text("去授权")
                }
                TextButton(onClick = { overlayPermissionMessage = null }) {
                    Text("关闭")
                }
            }
        }

        if (runState.errorBanner != null) {
            InlineBanner(
                icon = Icons.Default.ErrorOutline,
                text = runState.errorBanner.orEmpty(),
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            ) {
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

        if (runState.mcpWarnings.isNotEmpty()) {
            InlineBanner(
                icon = Icons.Default.Extension,
                text = "部分 MCP Server 未就绪：${runState.mcpWarnings.joinToString("；")}",
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (messages.isEmpty() && !runState.isRunning) {
                item {
                    EmptyChatPlaceholder(
                        hasModel = plannerProfile != null,
                        macroSkills = macroSkills,
                        onNavigateToModels = onNavigateToModels,
                        onPickSuggestion = { inputText = it },
                        onRunMacroSkill = { skill ->
                            if (skill.macroPlan?.hasParameters == true) {
                                pendingParamMacroSkill = skill
                            } else {
                                viewModel.runMacroSkill(skill)
                            }
                        },
                    )
                }
            }

            items(messages, key = { it.id }) { message ->
                ChatMessageBubble(
                    message = message,
                    isRunning = runState.isRunning,
                    onCopy = { text ->
                        clipboard.setText(AnnotatedString(text))
                    },
                    onResend = { text ->
                        if (!runState.isRunning) {
                            viewModel.sendMessage(text)
                        }
                    },
                    onEditReuse = { text ->
                        if (!runState.isRunning) {
                            inputText = text
                        }
                    },
                    onOpenTrace = onOpenTrace,
                )
            }

            if (runState.isRunning) {
                item(key = "live-run-card") {
                    LiveRunCard(
                        runState = runState,
                        onTogglePause = { viewModel.togglePause() },
                        onStop = { viewModel.stopCurrentRun() },
                        onOpenTrace = {
                            runState.activeRunId?.let(onOpenTrace)
                        },
                    )
                }
            }
        }

        val currentStartVoice by rememberUpdatedState(viewModel::startVoiceListening)
        val currentStopVoice by rememberUpdatedState(viewModel::stopVoiceListening)
        val currentCancelVoice by rememberUpdatedState(viewModel::cancelVoiceListening)
        val currentIsRunning by rememberUpdatedState(runState.isRunning)
        val currentPermissionLauncher by rememberUpdatedState(voicePermissionLauncher)
        val cancelSlideUpPx = with(LocalDensity.current) {
            VoiceGesturePolicy.CANCEL_SLIDE_UP_THRESHOLD_DP.dp.toPx()
        }
        val voiceBarVisible = voiceState.isVoiceUiActive() ||
            (voiceState is VoiceState.Idle && !voiceReadyHint.isNullOrBlank())
        val voiceActiveUi = voiceState.isVoiceUiActive()
        val micBackground = when {
            micPressed && micCancelZone -> MaterialTheme.colorScheme.error
            micPressed -> MaterialTheme.colorScheme.tertiary
            voiceActiveUi -> MaterialTheme.colorScheme.tertiaryContainer
            else -> Color.Transparent
        }
        val micTint = when {
            micPressed && micCancelZone -> MaterialTheme.colorScheme.onError
            micPressed -> MaterialTheme.colorScheme.onTertiary
            runState.isRunning -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }

        Surface(
            color = MaterialTheme.colorScheme.background,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 4.dp),
            ) {
                if (enabledMcpServers.isNotEmpty()) {
                    val enabledIds = enabledMcpServers.map { it.id }.toSet()
                    val selection = selectedMcpServerIds
                    val allSelected = selection == null || enabledIds.all { it in selection }
                    val chipColors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilterChip(
                            selected = allSelected,
                            onClick = { viewModel.selectAllMcpServers() },
                            shape = CircleShape,
                            colors = chipColors,
                            leadingIcon = {
                                Icon(
                                    Icons.Default.Extension,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                )
                            },
                            label = {
                                Text(
                                    text = "全部 MCP",
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            },
                        )
                        enabledMcpServers.forEach { server ->
                            val selected = selection == null || server.id in selection
                            FilterChip(
                                selected = selected,
                                onClick = { viewModel.toggleMcpServerSelection(server.id) },
                                shape = CircleShape,
                                colors = chipColors,
                                label = {
                                    Text(
                                        text = server.name,
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.widthIn(max = 120.dp),
                                    )
                                },
                            )
                        }
                    }
                }

                if (voiceBarVisible) {
                    ChatVoiceStatusBar(
                        voiceState = voiceState,
                        hint = voiceReadyHint,
                        inCancelZone = micPressed && micCancelZone,
                        onRequestPermission = {
                            voicePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        },
                        onCancel = { viewModel.cancelVoiceListening() },
                        onDismissError = { viewModel.clearVoiceState() },
                        onDismissHint = { voiceReadyHint = null },
                    )
                }

                val pillShape = RoundedCornerShape(28.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .shadow(elevation = 2.dp, shape = pillShape)
                        .clip(pillShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, pillShape)
                        .padding(start = 4.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    TextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        placeholder = {
                            Text(
                                text = if (runState.isRunning) "任务执行中…" else "告诉 Agent 你想做什么…",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        modifier = Modifier.weight(1f),
                        maxLines = 5,
                        enabled = !runState.isRunning,
                        textStyle = MaterialTheme.typography.bodyLarge,
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            disabledContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            disabledIndicatorColor = Color.Transparent,
                        ),
                    )
                    Box(
                        modifier = Modifier
                            .padding(bottom = 4.dp)
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(micBackground)
                            .pointerInput(cancelSlideUpPx) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    if (currentIsRunning) return@awaitEachGesture
                                    if (!VoicePermissionBridge.hasRecordAudioPermission(context)) {
                                        down.consume()
                                        currentPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        return@awaitEachGesture
                                    }
                                    down.consume()
                                    val downTimeMs = System.currentTimeMillis()
                                    micPressed = true
                                    micCancelZone = false
                                    voiceReadyHint = null
                                    currentStartVoice()
                                    var inCancel = false
                                    var gestureCancelled = false
                                    try {
                                        while (true) {
                                            val event = awaitPointerEvent()
                                            val change = event.changes.firstOrNull { it.id == down.id }
                                            if (change == null) {
                                                gestureCancelled = true
                                                break
                                            }
                                            if (!change.pressed) {
                                                change.consume()
                                                break
                                            }
                                            if (change.isConsumed) {
                                                gestureCancelled = true
                                                break
                                            }
                                            val dy = change.position.y - down.position.y
                                            inCancel = VoiceGesturePolicy.isInSwipeCancelZone(dy, cancelSlideUpPx)
                                            micCancelZone = inCancel
                                        }
                                    } catch (_: Throwable) {
                                        gestureCancelled = true
                                    } finally {
                                        val durationMs = (System.currentTimeMillis() - downTimeMs).coerceAtLeast(0L)
                                        micPressed = false
                                        micCancelZone = false
                                        when (
                                            VoiceGesturePolicy.resolveReleaseOutcome(
                                                holdDurationMs = durationMs,
                                                inSwipeCancelZone = inCancel,
                                                gestureCancelled = gestureCancelled,
                                            )
                                        ) {
                                            VoiceReleaseOutcome.COMPLETE -> currentStopVoice()
                                            VoiceReleaseOutcome.CANCEL_BY_SWIPE -> {
                                                currentCancelVoice()
                                                voiceReadyHint = "已取消语音输入"
                                            }

                                            VoiceReleaseOutcome.CANCEL_BY_SYSTEM -> {
                                                currentCancelVoice()
                                            }

                                            VoiceReleaseOutcome.TOO_SHORT -> {
                                                currentCancelVoice()
                                                voiceReadyHint = "录音时间过短，请按住说话"
                                            }
                                        }
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Mic,
                            contentDescription = when {
                                micPressed && micCancelZone -> "松开取消"
                                micPressed -> "松开结束，上滑取消"
                                else -> "按住说话"
                            },
                            tint = micTint,
                        )
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    if (runState.isRunning) {
                        FilledIconButton(
                            onClick = { viewModel.stopCurrentRun() },
                            modifier = Modifier
                                .padding(bottom = 4.dp)
                                .size(44.dp),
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
                                if (viewModel.sendMessage(toSend)) {
                                    inputText = ""
                                }
                            },
                            enabled = inputText.isNotBlank(),
                            modifier = Modifier
                                .padding(bottom = 4.dp)
                                .size(44.dp),
                            colors = IconButtonDefaults.filledIconButtonColors(
                                disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                            ),
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.Send,
                                contentDescription = "发送",
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    pendingParamMacroSkill?.let { skill ->
        MacroParameterInputDialog(
            skill = skill,
            onDismiss = { pendingParamMacroSkill = null },
            onConfirm = { params ->
                pendingParamMacroSkill = null
                viewModel.runMacroSkill(skill, parameterValues = params)
            },
        )
    }

    renamingSession?.let { target ->
        AlertDialog(
            onDismissRequest = { renamingSession = null },
            title = { Text("重命名会话") },
            text = {
                OutlinedTextField(
                    value = renameDraft,
                    onValueChange = { renameDraft = it.take(40) },
                    singleLine = true,
                    label = { Text("会话标题") },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val cleaned = renameDraft.trim()
                        if (cleaned.isNotEmpty()) {
                            viewModel.renameSession(target.id, cleaned)
                        }
                        renamingSession = null
                    },
                    enabled = renameDraft.trim().isNotEmpty(),
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { renamingSession = null }) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun ChatVoiceStatusBar(
    voiceState: VoiceState,
    hint: String?,
    inCancelZone: Boolean = false,
    onRequestPermission: () -> Unit,
    onCancel: () -> Unit,
    onDismissError: () -> Unit,
    onDismissHint: () -> Unit,
) {
    val isError = voiceState is VoiceState.Error
    val isHint = voiceState is VoiceState.Idle && !hint.isNullOrBlank()
    val containerColor = when {
        inCancelZone || isError -> MaterialTheme.colorScheme.errorContainer
        isHint -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.secondaryContainer
    }
    val contentColor = when {
        inCancelZone || isError -> MaterialTheme.colorScheme.onErrorContainer
        isHint -> MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.onSecondaryContainer
    }
    Surface(
        color = containerColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Column(
            modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            when (voiceState) {
                VoiceState.Preparing -> VoiceRow(
                    message = if (inCancelZone) "松开手指，取消发送" else "正在准备语音识别，上滑可取消...",
                    onCancel = onCancel,
                )

                is VoiceState.Recording -> {
                    VoiceRow(
                        message = if (inCancelZone) "松开手指，取消发送" else "正在聆听，松开结束 / 上滑取消",
                        onCancel = onCancel,
                    )
                    LinearProgressIndicator(
                        progress = { voiceState.amplitude.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp),
                    )
                }

                is VoiceState.Partial -> {
                    VoiceRow(
                        message = if (inCancelZone) {
                            "松开手指，取消发送"
                        } else {
                            voiceState.text.ifBlank { "正在聆听，松开结束 / 上滑取消" }
                        },
                        onCancel = onCancel,
                    )
                    LinearProgressIndicator(
                        progress = { voiceState.amplitude.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp),
                    )
                }

                VoiceState.Transcribing -> VoiceRow(
                    message = "正在转写语音...",
                    onCancel = onCancel,
                )

                is VoiceState.Error -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = voiceState.message,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        if (voiceState.requiresPermission) {
                            TextButton(onClick = onRequestPermission) {
                                Text("授权麦克风")
                            }
                        }
                        TextButton(onClick = onDismissError) {
                            Text("关闭")
                        }
                    }
                }

                is VoiceState.Final -> Unit

                VoiceState.Idle -> {
                    if (!hint.isNullOrBlank()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = hint,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = onDismissHint) {
                                Text("关闭")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VoiceRow(
    message: String,
    onCancel: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onCancel) {
            Text("取消")
        }
    }
}

@Composable
private fun InlineBanner(
    icon: ImageVector,
    text: String,
    containerColor: Color,
    contentColor: Color,
    actions: @Composable () -> Unit = {},
) {
    Surface(
        color = containerColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 6.dp),
            )
            actions()
        }
    }
}

private val ChatSuggestions = listOf(
    "打开设置，查看当前电池电量",
    "打开浏览器，搜索今天的天气",
    "打开微信，给文件传输助手发送“你好”",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EmptyChatPlaceholder(
    hasModel: Boolean,
    macroSkills: List<SkillDefinition>,
    onNavigateToModels: () -> Unit,
    onPickSuggestion: (String) -> Unit,
    onRunMacroSkill: (SkillDefinition) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 32.dp, bottom = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(Brush.linearGradient(listOf(colors.primary, colors.secondary))),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Default.AutoAwesome,
                contentDescription = null,
                tint = colors.onPrimary,
                modifier = Modifier.size(34.dp),
            )
        }
        Spacer(modifier = Modifier.height(20.dp))
        Text(
            text = "今天想让我帮你做什么？",
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "用一句话描述任务，Agent 会跨 App 操作手机、调用 MCP 工具，遇到高危操作会先征得你的同意。",
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
        Spacer(modifier = Modifier.height(16.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            CapabilityPill(Icons.Default.TouchApp, "跨 App 操屏")
            CapabilityPill(Icons.Default.Mic, "按住说话")
            CapabilityPill(Icons.Default.Extension, "MCP 工具")
            CapabilityPill(Icons.Default.Security, "安全接管")
        }

        if (macroSkills.isNotEmpty()) {
            Spacer(modifier = Modifier.height(22.dp))
            Text(
                text = "一键快捷宏（零 Token 快路径）",
                style = MaterialTheme.typography.labelLarge,
                color = colors.primary,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, bottom = 8.dp),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                macroSkills.take(8).forEach { skill ->
                    Surface(
                        onClick = { onRunMacroSkill(skill) },
                        shape = RoundedCornerShape(14.dp),
                        color = colors.primaryContainer.copy(alpha = 0.55f),
                        contentColor = colors.onPrimaryContainer,
                        border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.28f)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Default.Bolt,
                                contentDescription = null,
                                tint = colors.primary,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = skill.name,
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        if (!hasModel) {
            Spacer(modifier = Modifier.height(24.dp))
            Button(
                onClick = onNavigateToModels,
                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
            ) {
                Text("先去配置大模型 API Key")
            }
        } else {
            Spacer(modifier = Modifier.height(28.dp))
            Text(
                text = "试试这些",
                style = MaterialTheme.typography.labelLarge,
                color = colors.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, bottom = 8.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ChatSuggestions.forEach { suggestion ->
                    Surface(
                        onClick = { onPickSuggestion(suggestion) },
                        shape = RoundedCornerShape(16.dp),
                        color = colors.surfaceContainerLow,
                        border = BorderStroke(1.dp, colors.outlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Default.AutoAwesome,
                                contentDescription = null,
                                tint = colors.primary,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = suggestion,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CapabilityPill(icon: ImageVector, label: String) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(text = label, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun ChatMessageBubble(
    message: ChatMessage,
    isRunning: Boolean,
    onCopy: (String) -> Unit,
    onResend: (String) -> Unit,
    onEditReuse: (String) -> Unit,
    onOpenTrace: (String) -> Unit,
) {
    val isUser = message.role == MessageRole.USER
    val colors = MaterialTheme.colorScheme
    var copiedFeedback by remember(message.id) { mutableStateOf(false) }
    LaunchedEffect(copiedFeedback) {
        if (copiedFeedback) {
            kotlinx.coroutines.delay(1500)
            copiedFeedback = false
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Top,
    ) {
        if (!isUser) {
            Box(
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(Brush.linearGradient(listOf(colors.primary, colors.secondary))),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Default.SmartToy,
                    contentDescription = null,
                    tint = colors.onPrimary,
                    modifier = Modifier.size(17.dp),
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
        }
        Column(
            horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
            modifier = Modifier.widthIn(max = if (isUser) 300.dp else 296.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(
                    topStart = if (isUser) 20.dp else 6.dp,
                    topEnd = if (isUser) 6.dp else 20.dp,
                    bottomStart = 20.dp,
                    bottomEnd = 20.dp,
                ),
                color = if (isUser) colors.primary else colors.surfaceContainerLow,
                border = if (isUser) null else BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.7f)),
            ) {
                SelectionContainer {
                    if (isUser) {
                        Text(
                            text = message.content,
                            color = colors.onPrimary,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    } else {
                        ChatMarkdownText(
                            content = message.content,
                            textColor = colors.onSurface,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!isUser && !message.runId.isNullOrBlank()) {
                    Surface(
                        onClick = { onOpenTrace(message.runId!!) },
                        shape = CircleShape,
                        color = colors.primaryContainer.copy(alpha = 0.6f),
                        contentColor = colors.onPrimaryContainer,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Default.Timeline,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("查看执行轨迹", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                if (isUser && !isRunning) {
                    Surface(
                        onClick = { onResend(message.content) },
                        shape = CircleShape,
                        color = colors.surfaceContainerHigh,
                        contentColor = colors.onSurfaceVariant,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Default.Replay, contentDescription = null, modifier = Modifier.size(13.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("重发", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    Surface(
                        onClick = { onEditReuse(message.content) },
                        shape = CircleShape,
                        color = colors.surfaceContainerHigh,
                        contentColor = colors.onSurfaceVariant,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(13.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("填入", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                Surface(
                    onClick = {
                        onCopy(message.content)
                        copiedFeedback = true
                    },
                    shape = CircleShape,
                    color = colors.surfaceContainerHigh,
                    contentColor = if (copiedFeedback) colors.primary else colors.onSurfaceVariant,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = if (copiedFeedback) Icons.Default.Check else Icons.Default.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(13.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(if (copiedFeedback) "已复制" else "复制", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveRunCard(
    runState: ChatRunUiState,
    onTogglePause: () -> Unit,
    onStop: () -> Unit,
    onOpenTrace: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var reasoningExpanded by remember(runState.activeRunId) { mutableStateOf(false) }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, colors.primary.copy(alpha = 0.35f)),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(colors.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    if (runState.isPaused) {
                        Icon(
                            Icons.Default.Pause,
                            contentDescription = null,
                            tint = colors.onPrimaryContainer,
                            modifier = Modifier.size(18.dp),
                        )
                    } else {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = colors.primary,
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${runState.agentState.name}${if (runState.isPaused) " · 已暂停" else ""} · 已执行 ${runState.liveSteps.size} 步",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = runState.statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }

            runState.activeMacroName?.takeIf { it.isNotBlank() }?.let { macroName ->
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    shape = CircleShape,
                    color = colors.secondaryContainer.copy(alpha = 0.7f),
                    contentColor = colors.onSecondaryContainer,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Default.Bolt, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "零 Token 快捷宏 · $macroName",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }

            if (runState.liveSteps.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                val latest = runState.liveSteps.last()
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = colors.primaryContainer.copy(alpha = 0.45f),
                    contentColor = colors.onPrimaryContainer,
                ) {
                    Text(
                        text = buildString {
                            append("最近一步 #${latest.stepIndex + 1}: ")
                            append(latest.toolName ?: latest.stepType.name)
                            latest.safetyDecision?.let { append(" [$it]") }
                        },
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }

            if (runState.streamingReasoning.isNotBlank()) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    onClick = { reasoningExpanded = !reasoningExpanded },
                    shape = RoundedCornerShape(12.dp),
                    color = colors.tertiaryContainer.copy(alpha = 0.45f),
                    contentColor = colors.onTertiaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Default.Psychology,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "深度思考（${runState.streamingReasoning.length} 字）",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                            Icon(
                                imageVector = if (reasoningExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = if (reasoningExpanded) "收起思考过程" else "展开思考过程",
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        if (reasoningExpanded) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = runState.streamingReasoning,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        } else {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = runState.streamingReasoning.trim().replace("\n", " "),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }

            if (runState.streamingText.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.surfaceContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    ChatMarkdownText(
                        content = runState.streamingText,
                        textColor = colors.onSurface,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledTonalButton(
                    onClick = onTogglePause,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Icon(
                        imageVector = if (runState.isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (runState.isPaused) "继续" else "暂停")
                }
                OutlinedButton(
                    onClick = onOpenTrace,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Icon(
                        Icons.Default.Timeline,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("轨迹")
                }
                Spacer(modifier = Modifier.weight(1f))
                TextButton(
                    onClick = onStop,
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.error),
                ) {
                    Icon(
                        Icons.Default.Stop,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("停止")
                }
            }
        }
    }
}

@Composable
internal fun HighRiskApprovalDialog(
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

private fun VoiceState.isVoiceUiActive(): Boolean =
    this is VoiceState.Preparing ||
        this is VoiceState.Recording ||
        this is VoiceState.Partial ||
        this is VoiceState.Transcribing ||
        this is VoiceState.Error

@Composable
internal fun HumanTakeoverDialog(
    request: TakeoverRequest,
    isVirtualDisplayActive: Boolean = false,
    onBringToMainScreen: () -> Unit = {},
    onResume: (String?) -> Unit,
    onCancel: () -> Unit,
) {
    var note by remember(request.id) { mutableStateOf("") }
    val triggerLabel = remember(request.triggerType) {
        when (request.triggerType) {
            TakeoverTriggerType.SECURE_SCREEN -> "FLAG_SECURE 安全页面"
            TakeoverTriggerType.PASSWORD_INPUT -> "密码输入"
            TakeoverTriggerType.CAPTCHA_OR_OTP -> "验证码/生物识别"
            TakeoverTriggerType.MODEL_REQUESTED -> "模型请求人工协助"
        }
    }

    AlertDialog(
        onDismissRequest = { /* 必须显式选择继续或取消任务 */ },
        icon = {
            Icon(
                Icons.Default.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.tertiary,
            )
        },
        title = {
            Text(text = "需要人工接管")
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Text(
                        text = "触发类型：$triggerLabel",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                Text(
                    text = "接管原因：${request.reason}",
                    style = MaterialTheme.typography.bodySmall,
                )
                request.foregroundPackage?.takeIf { it.isNotBlank() }?.let { pkg ->
                    Text(
                        text = "当前前台应用：$pkg",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (isVirtualDisplayActive) {
                    Button(
                        onClick = onBringToMainScreen,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            Icons.Default.PictureInPictureAlt,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("将目标 App 切回主屏人工接管")
                    }
                }
                Text(
                    text = "悬浮窗保持非阻断模式，请直接在当前页面完成登录、验证或安全操作，完成后点击下方按钮继续执行。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("给模型的补充说明（可选）") },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onResume(note.takeIf { it.isNotBlank() }) },
            ) {
                Text("我已完成，继续")
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = onCancel,
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = MaterialTheme.colorScheme.error,
                ),
            ) {
                Text("取消任务")
            }
        },
    )
}
