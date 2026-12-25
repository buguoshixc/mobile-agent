package com.mobileagent.app.overlay

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobileagent.app.runtime.AgentRuntimeState
import com.mobileagent.app.ui.theme.MobileAgentTheme
import com.mobileagent.core.model.AgentState
import com.mobileagent.core.model.TakeoverTriggerType
import com.mobileagent.core.model.VoiceState
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject

private val Amber = Color(0xFFF59E0B)
private val AmberContainer = Color(0xFFFEF3C7)
private val AmberContent = Color(0xFF78350F)
private val AmberStrong = Color(0xFFD97706)

@Composable
fun RuntimeOverlayContent(
    uiSnapshot: StateFlow<OverlayUiSnapshot>,
    stateFlow: StateFlow<AgentRuntimeState>,
    onBallTap: () -> Unit,
    onBallLongPressStart: () -> Unit,
    onBallLongPressEnd: () -> Unit,
    onBallDrag: (Float, Float) -> Unit,
    onBallDragEnd: () -> Unit,
    onQuickInputTextChange: (String) -> Unit,
    onCollapseQuickInput: () -> Unit,
    onOpenApp: () -> Unit,
    onStartVoiceInput: () -> Unit,
    onStopVoiceInput: () -> Unit,
    onCancelVoiceInput: () -> Unit,
    onRequestVoicePermission: () -> Unit,
    onDismissVoiceError: () -> Unit,
    onToggleMcpServer: (String) -> Unit,
    onSelectAllMcpServers: () -> Unit,
    onRecentCommandSelected: (String) -> Unit,
    onSubmitCommand: (String) -> Unit,
    onTogglePause: () -> Unit,
    onEmergencyStop: () -> Unit,
    onApprove: () -> Unit,
    onDeny: () -> Unit,
    onTakeoverResume: () -> Unit,
    onTakeoverCancel: () -> Unit,
) {
    val snapshot by uiSnapshot.collectAsStateWithLifecycle()
    val state by stateFlow.collectAsStateWithLifecycle()

    MobileAgentTheme {
        when (snapshot.overlayMode) {
            OverlayMode.HIDDEN -> Unit

            OverlayMode.FLOATING_BALL -> FloatingBallOverlay(
                snapshot = snapshot,
                onBallTap = onBallTap,
                onBallLongPressStart = onBallLongPressStart,
                onBallLongPressEnd = onBallLongPressEnd,
                onBallDrag = onBallDrag,
                onBallDragEnd = onBallDragEnd,
            )

            OverlayMode.QUICK_INPUT -> QuickInputOverlay(
                snapshot = snapshot,
                onQuickInputTextChange = onQuickInputTextChange,
                onCollapseQuickInput = onCollapseQuickInput,
                onOpenApp = onOpenApp,
                onStartVoiceInput = onStartVoiceInput,
                onStopVoiceInput = onStopVoiceInput,
                onCancelVoiceInput = onCancelVoiceInput,
                onRequestVoicePermission = onRequestVoicePermission,
                onDismissVoiceError = onDismissVoiceError,
                onToggleMcpServer = onToggleMcpServer,
                onSelectAllMcpServers = onSelectAllMcpServers,
                onRecentCommandSelected = onRecentCommandSelected,
                onSubmitCommand = onSubmitCommand,
            )

            OverlayMode.RUNNING -> RunningOverlay(
                state = state,
                onTogglePause = onTogglePause,
                onEmergencyStop = onEmergencyStop,
                onApprove = onApprove,
                onDeny = onDeny,
                onTakeoverResume = onTakeoverResume,
                onTakeoverCancel = onTakeoverCancel,
                onDrag = onBallDrag,
            )
        }
    }
}

@Composable
private fun FloatingBallOverlay(
    snapshot: OverlayUiSnapshot,
    onBallTap: () -> Unit,
    onBallLongPressStart: () -> Unit,
    onBallLongPressEnd: () -> Unit,
    onBallDrag: (Float, Float) -> Unit,
    onBallDragEnd: () -> Unit,
) {
    val currentOnTap by rememberUpdatedState(onBallTap)
    val currentOnLongPressStart by rememberUpdatedState(onBallLongPressStart)
    val currentOnLongPressEnd by rememberUpdatedState(onBallLongPressEnd)
    val currentOnDrag by rememberUpdatedState(onBallDrag)
    val currentOnDragEnd by rememberUpdatedState(onBallDragEnd)

    val voice = snapshot.voiceState
    val showVoicePill = snapshot.directVoiceActive || voice.isActiveCapture()
    val voiceActive = showVoicePill

    Column(
        horizontalAlignment = if (snapshot.ballEdge == SnapEdge.LEFT) Alignment.Start else Alignment.End,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.padding(2.dp),
    ) {
        if (showVoicePill) {
            DirectVoicePill(
                voiceState = voice,
                directVoiceActive = snapshot.directVoiceActive,
            )
        }
        Box(
            modifier = Modifier
                .size(56.dp)
                .shadow(8.dp, CircleShape)
                .clip(CircleShape)
                .background(if (voiceActive) AmberStrong else MaterialTheme.colorScheme.primary)
                .pointerInput(Unit) {
                    detectBallGestures(
                        onDrag = { dx, dy -> currentOnDrag(dx, dy) },
                        onDragEnd = { currentOnDragEnd() },
                        onLongPressStart = { currentOnLongPressStart() },
                        onLongPressEnd = { currentOnLongPressEnd() },
                        onTap = { currentOnTap() },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Default.SmartToy,
                contentDescription = "Mobile Agent 悬浮球",
                tint = Color.White,
                modifier = Modifier.size(28.dp),
            )
        }
    }
}

private suspend fun PointerInputScope.detectBallGestures(
    onDrag: (Float, Float) -> Unit,
    onDragEnd: () -> Unit,
    onLongPressStart: () -> Unit,
    onLongPressEnd: () -> Unit,
    onTap: () -> Unit,
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        var dragged = false
        var longPressed = false
        try {
            val timeoutResult = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id }
                        ?: return@withTimeoutOrNull BallGesturePhase.RELEASED
                    if (!change.pressed) return@withTimeoutOrNull BallGesturePhase.RELEASED
                    val totalMove = change.position - down.position
                    if (totalMove.getDistance() > viewConfiguration.touchSlop) {
                        dragged = true
                        val delta = change.positionChange()
                        if (delta.x != 0f || delta.y != 0f) {
                            onDrag(delta.x, delta.y)
                            change.consume()
                        }
                        return@withTimeoutOrNull BallGesturePhase.DRAGGED
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                BallGesturePhase.RELEASED
            }
            if (timeoutResult == null) {
                longPressed = true
                onLongPressStart()
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                }
            } else if (timeoutResult == BallGesturePhase.DRAGGED) {
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    val delta = change.positionChange()
                    if (delta.x != 0f || delta.y != 0f) {
                        onDrag(delta.x, delta.y)
                        change.consume()
                    }
                }
            } else {
                onTap()
            }
        } finally {
            if (longPressed) {
                onLongPressEnd()
            } else if (dragged) {
                onDragEnd()
            }
        }
    }
}

private enum class BallGesturePhase {
    RELEASED,
    DRAGGED,
}

@Composable
private fun DirectVoicePill(
    voiceState: VoiceState,
    directVoiceActive: Boolean,
) {
    val amplitude = when (voiceState) {
        is VoiceState.Recording -> voiceState.amplitude
        is VoiceState.Partial -> voiceState.amplitude
        else -> 0f
    }
    val showingLevel = voiceState is VoiceState.Recording ||
        voiceState is VoiceState.Partial ||
        (voiceState == VoiceState.Idle && directVoiceActive)
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 4.dp,
        shadowElevation = 6.dp,
        modifier = Modifier.widthIn(max = 190.dp),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            when (voiceState) {
                VoiceState.Preparing -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(12.dp),
                            strokeWidth = 1.5.dp,
                        )
                        Text(
                            text = "正在准备语音...",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                is VoiceState.Recording -> {
                    Text(
                        text = if (directVoiceActive) "正在聆听，松开结束" else "正在聆听...",
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                is VoiceState.Partial -> {
                    Text(
                        text = voiceState.text.ifBlank {
                            if (directVoiceActive) "正在聆听，松开结束" else "正在聆听..."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                VoiceState.Transcribing -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(12.dp),
                            strokeWidth = 1.5.dp,
                        )
                        Text(
                            text = "正在转写...",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                is VoiceState.Error -> {
                    Text(
                        text = voiceState.message,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                is VoiceState.Final -> {
                    Text(
                        text = "已识别",
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                    )
                }

                VoiceState.Idle -> {
                    Text(
                        text = if (directVoiceActive) "正在聆听，松开结束" else "正在聆听...",
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (showingLevel) {
                LinearProgressIndicator(
                    progress = { amplitude.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .width(130.dp)
                        .height(4.dp),
                )
            }
        }
    }
}

@Composable
private fun QuickInputOverlay(
    snapshot: OverlayUiSnapshot,
    onQuickInputTextChange: (String) -> Unit,
    onCollapseQuickInput: () -> Unit,
    onOpenApp: () -> Unit,
    onStartVoiceInput: () -> Unit,
    onStopVoiceInput: () -> Unit,
    onCancelVoiceInput: () -> Unit,
    onRequestVoicePermission: () -> Unit,
    onDismissVoiceError: () -> Unit,
    onToggleMcpServer: (String) -> Unit,
    onSelectAllMcpServers: () -> Unit,
    onRecentCommandSelected: (String) -> Unit,
    onSubmitCommand: (String) -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 6.dp,
        shadowElevation = 12.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Mobile Agent 快捷浮层",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                IconButton(
                    onClick = onOpenApp,
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = "打开主界面",
                        modifier = Modifier.size(18.dp),
                    )
                }
                IconButton(
                    onClick = onCollapseQuickInput,
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowDown,
                        contentDescription = "收起",
                        modifier = Modifier.size(22.dp),
                    )
                }
            }

            val servers = snapshot.enabledMcpServers
            if (servers.isNotEmpty()) {
                val selectedIds = snapshot.selectedMcpServerIds
                val enabledIds = servers.map { it.id }.toSet()
                val allSelected = selectedIds == null || enabledIds.all { it in selectedIds }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilterChip(
                        selected = allSelected,
                        onClick = onSelectAllMcpServers,
                        label = {
                            Text(
                                text = "全部启用 (${servers.size})",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        },
                    )
                    servers.forEach { server ->
                        val isSelected = selectedIds == null || server.id in selectedIds
                        FilterChip(
                            selected = isSelected,
                            onClick = { onToggleMcpServer(server.id) },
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

            if (snapshot.recentCommands.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    snapshot.recentCommands.forEach { command ->
                        AssistChip(
                            onClick = { onRecentCommandSelected(command) },
                            label = {
                                Text(
                                    text = command,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 140.dp),
                                )
                            },
                        )
                    }
                }
            }

            val voice = snapshot.voiceState
            if (voice is VoiceState.Error || voice.isActiveCapture()) {
                VoiceStatusBanner(
                    voiceState = voice,
                    onRequestVoicePermission = onRequestVoicePermission,
                    onCancelVoiceInput = onCancelVoiceInput,
                    onDismissVoiceError = onDismissVoiceError,
                )
            } else if (!snapshot.permissionNotice.isNullOrBlank()) {
                PermissionReadyBanner(message = snapshot.permissionNotice)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = snapshot.quickInputText,
                    onValueChange = onQuickInputTextChange,
                    placeholder = { Text("输入指令，或按住麦克风说话...") },
                    modifier = Modifier.weight(1f),
                    maxLines = 4,
                    textStyle = MaterialTheme.typography.bodyMedium,
                )
                Spacer(modifier = Modifier.width(4.dp))
                HoldToTalkMicButton(
                    voiceState = voice,
                    onStart = onStartVoiceInput,
                    onStop = onStopVoiceInput,
                    onCancel = onCancelVoiceInput,
                )
                Spacer(modifier = Modifier.width(4.dp))
                FilledIconButton(
                    onClick = { onSubmitCommand(snapshot.quickInputText) },
                    enabled = snapshot.quickInputText.isNotBlank(),
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "发送")
                }
            }
        }
    }
}

@Composable
private fun HoldToTalkMicButton(
    voiceState: VoiceState,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onCancel: () -> Unit,
) {
    var pressed by remember { mutableStateOf(false) }
    var inCancelZone by remember { mutableStateOf(false) }
    val currentOnStart by rememberUpdatedState(onStart)
    val currentOnStop by rememberUpdatedState(onStop)
    val currentOnCancel by rememberUpdatedState(onCancel)
    val cancelSlideUpPx = with(LocalDensity.current) {
        VoiceGesturePolicy.CANCEL_SLIDE_UP_THRESHOLD_DP.dp.toPx()
    }
    val capturing = voiceState.isActiveCapture()
    val active = pressed || capturing
    val label = when {
        pressed && inCancelZone -> "松开取消"
        pressed -> "松开结束"
        else -> "按住说话"
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(
                    when {
                        pressed && inCancelZone -> MaterialTheme.colorScheme.error
                        pressed -> MaterialTheme.colorScheme.tertiary
                        capturing -> MaterialTheme.colorScheme.tertiaryContainer
                        else -> MaterialTheme.colorScheme.surfaceVariant
                    },
                )
                .pointerInput(cancelSlideUpPx) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        val downTimeMs = System.currentTimeMillis()
                        pressed = true
                        inCancelZone = false
                        currentOnStart()
                        var cancelBySwipe = false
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
                                cancelBySwipe = VoiceGesturePolicy.isInSwipeCancelZone(dy, cancelSlideUpPx)
                                inCancelZone = cancelBySwipe
                            }
                        } catch (_: Throwable) {
                            gestureCancelled = true
                        } finally {
                            val durationMs = (System.currentTimeMillis() - downTimeMs).coerceAtLeast(0L)
                            pressed = false
                            inCancelZone = false
                            when (
                                VoiceGesturePolicy.resolveReleaseOutcome(
                                    holdDurationMs = durationMs,
                                    inSwipeCancelZone = cancelBySwipe,
                                    gestureCancelled = gestureCancelled,
                                )
                            ) {
                                VoiceReleaseOutcome.COMPLETE -> currentOnStop()
                                VoiceReleaseOutcome.CANCEL_BY_SWIPE,
                                VoiceReleaseOutcome.CANCEL_BY_SYSTEM,
                                VoiceReleaseOutcome.TOO_SHORT,
                                -> currentOnCancel()
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Default.Mic,
                contentDescription = label,
                tint = when {
                    pressed && inCancelZone -> MaterialTheme.colorScheme.onError
                    pressed -> MaterialTheme.colorScheme.onTertiary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = when {
                pressed && inCancelZone -> MaterialTheme.colorScheme.error
                active -> MaterialTheme.colorScheme.tertiary
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
        )
    }
}

@Composable
private fun VoiceStatusBanner(
    voiceState: VoiceState,
    onRequestVoicePermission: () -> Unit,
    onCancelVoiceInput: () -> Unit,
    onDismissVoiceError: () -> Unit,
) {
    val isError = voiceState is VoiceState.Error
    val containerColor = if (isError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val contentColor = if (isError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = containerColor,
        contentColor = contentColor,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            when (voiceState) {
                VoiceState.Preparing -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(12.dp),
                            strokeWidth = 1.5.dp,
                            color = contentColor,
                        )
                        Text(
                            text = "正在准备语音识别...",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = onCancelVoiceInput,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        ) {
                            Text("取消")
                        }
                    }
                }

                is VoiceState.Recording -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "正在聆听，松开结束",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = onCancelVoiceInput,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        ) {
                            Text("取消")
                        }
                    }
                    LinearProgressIndicator(
                        progress = { voiceState.amplitude.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp),
                    )
                }

                is VoiceState.Partial -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = voiceState.text.ifBlank { "正在聆听..." },
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        TextButton(
                            onClick = onCancelVoiceInput,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        ) {
                            Text("取消")
                        }
                    }
                    LinearProgressIndicator(
                        progress = { voiceState.amplitude.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp),
                    )
                }

                VoiceState.Transcribing -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(12.dp),
                            strokeWidth = 1.5.dp,
                            color = contentColor,
                        )
                        Text(
                            text = "正在转写语音...",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = onCancelVoiceInput,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        ) {
                            Text("取消")
                        }
                    }
                }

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
                        TextButton(
                            onClick = onDismissVoiceError,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        ) {
                            Text("关闭")
                        }
                    }
                    if (voiceState.requiresPermission) {
                        Button(
                            onClick = onRequestVoicePermission,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text("授权麦克风")
                        }
                    }
                }

                is VoiceState.Final, VoiceState.Idle -> Unit
            }
        }
    }
}

@Composable
private fun PermissionReadyBanner(message: String) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun RunningOverlay(
    state: AgentRuntimeState,
    onTogglePause: () -> Unit,
    onEmergencyStop: () -> Unit,
    onApprove: () -> Unit,
    onDeny: () -> Unit,
    onTakeoverResume: () -> Unit,
    onTakeoverCancel: () -> Unit,
    onDrag: (Float, Float) -> Unit,
) {
    val currentOnDrag by rememberUpdatedState(onDrag)
    val suppressDialogCards by InAppDialogHostTracker.chatDialogHostActive.collectAsStateWithLifecycle()
    val approval = state.pendingApproval
    val takeover = state.pendingTakeover
    val isPaused = state.isPaused
    val active = state.isRunning
    val indicatorColor = when {
        approval != null -> MaterialTheme.colorScheme.error
        takeover != null || isPaused -> Amber
        active -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.outline
    }
    val stepNumber = state.stepCount.coerceAtLeast(1)
    val statusLine = when {
        approval != null -> "第 $stepNumber 步 · 等待审批：${approval.toolName}"
        takeover != null -> "第 $stepNumber 步 · 等待人工接管"
        isPaused -> "第 $stepNumber 步 · 任务已暂停"
        state.statusMessage.isNotBlank() -> "第 $stepNumber 步 · ${state.statusMessage}"
        else -> "第 $stepNumber 步 · ${state.agentState.name}"
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
            contentColor = MaterialTheme.colorScheme.onSurface,
            tonalElevation = 4.dp,
            shadowElevation = 8.dp,
            modifier = Modifier
                .widthIn(max = 360.dp)
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        currentOnDrag(dragAmount.x, dragAmount.y)
                    }
                },
        ) {
            Row(
                modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (active && approval == null && takeover == null && !isPaused) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = indicatorColor,
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(indicatorColor),
                    )
                }
                Text(
                    text = statusLine,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .widthIn(max = 210.dp),
                )
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable(
                            enabled = active || isPaused || state.agentState == AgentState.PAUSED,
                            onClick = onTogglePause,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                        contentDescription = if (isPaused) "继续" else "暂停",
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.error)
                        .clickable(onClick = onEmergencyStop),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.Stop,
                        contentDescription = "急停",
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onError,
                    )
                }
            }
        }

        if (approval != null && !suppressDialogCards) {
            val argsPreview = remember(approval.id) { formatArgsPreview(approval.arguments) }
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                tonalElevation = 4.dp,
                shadowElevation = 8.dp,
                modifier = Modifier.widthIn(min = 280.dp, max = 360.dp),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "高危操作确认",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "工具：${approval.toolName}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "原因：${approval.reason}",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = argsPreview,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                MaterialTheme.colorScheme.surface.copy(alpha = 0.6f),
                                RoundedCornerShape(8.dp),
                            )
                            .padding(8.dp),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = onDeny,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            Text("拒绝")
                        }
                        Button(
                            onClick = onApprove,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            Text("允许本次")
                        }
                    }
                }
            }
        }

        if (takeover != null && !suppressDialogCards) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = AmberContainer,
                contentColor = AmberContent,
                tonalElevation = 4.dp,
                shadowElevation = 8.dp,
                modifier = Modifier.widthIn(min = 280.dp, max = 360.dp),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = AmberStrong,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "需要人工接管 · ${takeoverTriggerLabel(takeover.triggerType)}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = AmberContent,
                        )
                    }
                    Text(
                        text = takeover.reason,
                        style = MaterialTheme.typography.bodySmall,
                        color = AmberContent,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    takeover.foregroundPackage?.takeIf { it.isNotBlank() }?.let { pkg ->
                        Text(
                            text = "当前应用：$pkg",
                            style = MaterialTheme.typography.labelSmall,
                            color = AmberContent.copy(alpha = 0.85f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = onTakeoverCancel,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error,
                            ),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        ) {
                            Text("急停")
                        }
                        Button(
                            onClick = onTakeoverResume,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AmberStrong,
                                contentColor = Color.White,
                            ),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        ) {
                            Text("我已完成，继续")
                        }
                    }
                }
            }
        }
    }
}

private fun VoiceState.isActiveCapture(): Boolean =
    this is VoiceState.Preparing ||
        this is VoiceState.Recording ||
        this is VoiceState.Partial ||
        this is VoiceState.Transcribing

private fun takeoverTriggerLabel(type: TakeoverTriggerType): String = when (type) {
    TakeoverTriggerType.SECURE_SCREEN -> "FLAG_SECURE 安全页面"
    TakeoverTriggerType.PASSWORD_INPUT -> "密码输入"
    TakeoverTriggerType.CAPTCHA_OR_OTP -> "验证码/生物识别"
    TakeoverTriggerType.MODEL_REQUESTED -> "模型请求人工协助"
}

private fun formatArgsPreview(arguments: JsonObject): String {
    val raw = arguments.toString()
    return if (raw.length > 180) raw.take(177) + "..." else raw
}
