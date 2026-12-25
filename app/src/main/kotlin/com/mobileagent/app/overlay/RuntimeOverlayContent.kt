package com.mobileagent.app.overlay

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobileagent.app.runtime.AgentRuntimeState
import com.mobileagent.app.ui.theme.MobileAgentTheme
import com.mobileagent.core.model.AgentState
import com.mobileagent.core.model.TakeoverTriggerType
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject

private val Amber = Color(0xFFF59E0B)
private val AmberContainer = Color(0xFFFEF3C7)
private val AmberContent = Color(0xFF78350F)
private val AmberStrong = Color(0xFFD97706)

@Composable
fun RuntimeOverlayContent(
    stateFlow: StateFlow<AgentRuntimeState>,
    onTogglePause: () -> Unit,
    onEmergencyStop: () -> Unit,
    onApprove: () -> Unit,
    onDeny: () -> Unit,
    onTakeoverResume: () -> Unit,
    onTakeoverCancel: () -> Unit,
    onDrag: (Float, Float) -> Unit,
) {
    val state by stateFlow.collectAsStateWithLifecycle()

    MobileAgentTheme {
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
                            onDrag(dragAmount.x, dragAmount.y)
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

            if (approval != null) {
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

            if (takeover != null) {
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
}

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
