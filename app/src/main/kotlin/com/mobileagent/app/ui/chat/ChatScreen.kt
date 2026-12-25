package com.mobileagent.app.ui.chat

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.platform.LocalDensity
import com.mobileagent.app.voice.VoiceGesturePolicy
import com.mobileagent.app.voice.VoiceReleaseOutcome
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledIconButton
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
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobileagent.app.overlay.InAppDialogHostTracker
import com.mobileagent.app.service.AgentForegroundService
import com.mobileagent.app.voice.VoicePermissionBridge
import com.mobileagent.core.model.ApprovalRequest
import com.mobileagent.core.model.ChatMessage
import com.mobileagent.core.model.MessageRole
import com.mobileagent.core.model.TakeoverRequest
import com.mobileagent.core.model.TakeoverTriggerType
import com.mobileagent.core.model.VoiceState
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
    val pendingTakeover by viewModel.pendingTakeover.collectAsStateWithLifecycle()
    val enabledMcpServers by viewModel.enabledMcpServers.collectAsStateWithLifecycle()
    val selectedMcpServerIds by viewModel.selectedMcpServerIds.collectAsStateWithLifecycle()
    val floatingBallEnabled by viewModel.floatingBallEnabled.collectAsStateWithLifecycle()
    val voiceState by viewModel.voiceState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val isResumedNow = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        InAppDialogHostTracker.setChatDialogHostActive(isResumedNow)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> InAppDialogHostTracker.setChatDialogHostActive(true)
                Lifecycle.Event.ON_PAUSE,
                Lifecycle.Event.ON_STOP,
                Lifecycle.Event.ON_DESTROY,
                -> InAppDialogHostTracker.setChatDialogHostActive(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            InAppDialogHostTracker.setChatDialogHostActive(false)
        }
    }

    var inputText by remember { mutableStateOf("") }
    var showSessionMenu by remember { mutableStateOf(false) }
    var overlayPermissionMessage by remember { mutableStateOf<String?>(null) }
    var voiceReadyHint by remember { mutableStateOf<String?>(null) }
    var micPressed by remember { mutableStateOf(false) }
    var micCancelZone by remember { mutableStateOf(false) }

    val voicePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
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

        if (overlayPermissionMessage != null) {
            Surface(
                color = MaterialTheme.colorScheme.tertiaryContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = overlayPermissionMessage.orEmpty(),
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = openOverlaySettings) {
                        Text("去授权")
                    }
                    TextButton(onClick = { overlayPermissionMessage = null }) {
                        Text("关闭")
                    }
                }
            }
        }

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
            runState.isRunning -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            else -> MaterialTheme.colorScheme.surfaceVariant
        }
        val micTint = when {
            micPressed && micCancelZone -> MaterialTheme.colorScheme.onError
            micPressed -> MaterialTheme.colorScheme.onTertiary
            runState.isRunning -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }

        Surface(
            tonalElevation = 3.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (enabledMcpServers.isNotEmpty()) {
                    val enabledIds = enabledMcpServers.map { it.id }.toSet()
                    val selection = selectedMcpServerIds
                    val allSelected = selection == null || enabledIds.all { it in selection }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilterChip(
                            selected = allSelected,
                            onClick = { viewModel.selectAllMcpServers() },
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

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    OutlinedTextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        placeholder = { Text("输入指令，优先通过已选 MCP 工具执行...") },
                        modifier = Modifier.weight(1f),
                        maxLines = 4,
                        enabled = !runState.isRunning,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .size(48.dp)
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
    }

    pendingApproval?.let { req ->
        HighRiskApprovalDialog(
            request = req,
            onApprove = { viewModel.respondApproval(approved = true) },
            onDeny = { reason -> viewModel.respondApproval(approved = false, reason = reason) },
        )
    }

    pendingTakeover?.let { req ->
        HumanTakeoverDialog(
            request = req,
            isVirtualDisplayActive = runState.displaySession.isVirtualDisplayActive,
            onBringToMainScreen = { viewModel.bringTargetAppToMainScreen() },
            onResume = { note -> viewModel.respondTakeover(resumed = true, userNote = note) },
            onCancel = { viewModel.respondTakeover(resumed = false) },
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
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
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
                text = "Mobile Agent · Milestone 3",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "GUI 操屏 + 常驻悬浮球 + 语音输入 + 安全接管闭环已就绪。支持无障碍 / Shizuku 双后端跨 App 操屏、精简 UI 树与 SoM 视觉感知、悬浮球拖动吸边与快捷输入（文字 / 按住说话语音 / MCP Server 勾选）、运行状态条（暂停 / 急停）、高危操作确认与人工接管恢复。",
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
    onTogglePause: () -> Unit,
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
                        text = "${runState.agentState.name}${if (runState.isPaused) " · 已暂停" else ""} · 已执行 ${runState.liveSteps.size} 步",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = runState.statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onTogglePause) {
                    Icon(
                        imageVector = if (runState.isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (runState.isPaused) "继续" else "暂停")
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

private fun VoiceState.isVoiceUiActive(): Boolean =
    this is VoiceState.Preparing ||
        this is VoiceState.Recording ||
        this is VoiceState.Partial ||
        this is VoiceState.Transcribing ||
        this is VoiceState.Error

@Composable
private fun HumanTakeoverDialog(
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
