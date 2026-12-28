package com.mobileagent.app.ui.automation

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mobileagent.app.ui.theme.appCardBorder
import com.mobileagent.app.ui.theme.appCardColors
import com.mobileagent.app.ui.theme.appTintedCardBorder
import com.mobileagent.app.ui.theme.appTopAppBarColors
import com.mobileagent.app.rom.KeepAliveChecklistStep
import com.mobileagent.app.rom.RomFamily
import com.mobileagent.app.rom.RomIntentTarget
import com.mobileagent.app.service.AgentForegroundService
import com.mobileagent.app.ui.trace.formatByteSize
import com.mobileagent.automation.ControllerBackend
import com.mobileagent.core.data.repository.OverlayPreferencesRepository
import com.mobileagent.core.model.ExecutionDisplayMode
import com.mobileagent.core.model.RunUsageOverview
import com.mobileagent.core.model.ToolDefinition
import com.mobileagent.core.model.ToolRiskHint
import com.mobileagent.core.model.TraceCacheStats

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutomationScreen(
    viewModel: AutomationViewModel,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val snackbarHostState = remember { SnackbarHostState() }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { viewModel.refreshStatus() }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            AgentForegroundService.refreshForegroundServiceTypeIfRunning(context)
        }
        viewModel.notifyMessage(
            if (granted) "已授予麦克风权限，可使用悬浮窗与对话语音输入" else "未授予麦克风权限，仍可正常使用纯文字输入",
        )
        viewModel.refreshStatus()
    }

    LaunchedEffect(Unit) { viewModel.refreshStatus() }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(uiState.statusMessage) {
        uiState.statusMessage?.let { message ->
            snackbarHostState.showSnackbar(message)
            viewModel.clearStatusMessage()
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("权限体检与保活引导") },
                colors = appTopAppBarColors(),
                actions = {
                    IconButton(onClick = { viewModel.refreshStatus() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新体检状态")
                    }
                },
            )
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
            item(key = "health-overview") {
                HealthOverviewCard(uiState = uiState)
            }
            item(key = "accessibility") {
                PermissionStatusCard(
                    title = "无障碍服务（必需 · 默认操屏后端）",
                    description = "读取 UI 树、执行模拟点击/滑动/输入，并支持 API 30+ 截屏与 SoM 标注选点。",
                    granted = uiState.accessibilityConnected,
                    grantedText = "已连接",
                    notGrantedText = "未开启",
                    actionLabel = "打开无障碍设置",
                    onAction = {
                        launchSettings(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    },
                )
            }
            item(key = "overlay") {
                OverlayAndFloatingBallCard(
                    overlayGranted = uiState.overlayPermissionGranted,
                    floatingBallEnabled = uiState.floatingBallEnabled,
                    onOpenOverlaySettings = { openOverlayPermissionSettings(context) },
                    onToggleFloatingBall = { viewModel.toggleFloatingBall(it) },
                )
            }
            item(key = "notifications") {
                PermissionStatusCard(
                    title = "通知权限（必需 · 前台保活与兜底急停）",
                    description = "维持前台服务保活并在通知栏提供「暂停 / 急停」兜底控制入口。",
                    granted = uiState.notificationsEnabled,
                    grantedText = "已开启",
                    notGrantedText = "未开启",
                    actionLabel = "开启通知权限",
                    onAction = {
                        val needsRuntimePermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.POST_NOTIFICATIONS,
                            ) != PackageManager.PERMISSION_GRANTED
                        if (needsRuntimePermission) {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            tryLaunchSettings(
                                context,
                                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                            )
                        }
                    },
                )
            }
            item(key = "battery") {
                PermissionStatusCard(
                    title = "电池优化白名单（必需 · 防止后台被杀）",
                    description = "避免长任务跨 App 执行期间被系统冻结或后台回收导致中断。",
                    granted = uiState.batteryOptimizationIgnored,
                    grantedText = "已忽略优化",
                    notGrantedText = "未加入白名单",
                    actionLabel = if (uiState.batteryOptimizationIgnored) "查看电池设置" else "申请忽略电池优化",
                    onAction = { requestBatteryOptimizationExemption(context) },
                )
            }
            item(key = "record-audio") {
                PermissionStatusCard(
                    title = "麦克风权限（可选 · 按住说话语音转写）",
                    description = "用于悬浮球长按及快捷输入浮层的语音转写；未授予时仍可顺畅使用纯文字模式。",
                    granted = uiState.recordAudioGranted,
                    grantedText = "已授权",
                    notGrantedText = "未授权（按需）",
                    actionLabel = if (uiState.recordAudioGranted) "打开应用权限页" else "动态申请麦克风权限",
                    onAction = {
                        if (uiState.recordAudioGranted) {
                            openAppDetailsSettings(context)
                        } else {
                            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    },
                )
            }
            item(key = "rom-keep-alive") {
                RomKeepAliveGuideCard(
                    uiState = uiState,
                    onSelectRomFamily = viewModel::selectRomFamily,
                    onLaunchStepTargets = { step ->
                        val launched = launchRomIntentTargets(context, step.intentTargets)
                        if (!launched) {
                            openAppDetailsSettings(context)
                            viewModel.notifyMessage("该 ROM 未暴露直达页面，已回退打开系统「应用详情」页")
                        }
                    },
                )
            }
            item(key = "trace-cache") {
                TraceCacheManagementCard(
                    stats = uiState.traceCacheStats,
                    onCleanup = viewModel::cleanupTraceCache,
                    onClearAll = viewModel::clearAllTraceCache,
                )
            }
            item(key = "usage-analytics") {
                LocalUsageAnalyticsCard(overview = uiState.usageOverview)
            }
            item(key = "shizuku") {
                ShizukuBackendCard(
                    uiState = uiState,
                    onRequestPermission = viewModel::requestShizukuPermission,
                    onSelectBackend = viewModel::setPreferredBackend,
                    onSelectDisplayMode = viewModel::setExecutionDisplayMode,
                )
            }
            item(key = "step-budget") {
                StepBudgetCard(
                    maxAgentSteps = uiState.maxAgentSteps,
                    onSelectMaxSteps = viewModel::setMaxAgentSteps,
                )
            }
            item(key = "diagnostic") {
                ScreenDiagnosticCard(
                    uiState = uiState,
                    onTest = viewModel::testCaptureScreen,
                )
            }
            item(key = "device-tools") {
                DeviceToolsCard(tools = uiState.deviceTools)
            }
        }
    }
}

@Composable
private fun HealthOverviewCard(uiState: AutomationUiState) {
    val allRequiredReady = uiState.requiredReadyCount == uiState.requiredTotalCount
    val progress = uiState.requiredReadyCount.toFloat() / uiState.requiredTotalCount.toFloat()
    val accent = if (allRequiredReady) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (allRequiredReady) {
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
            } else {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
            },
        ),
        border = appTintedCardBorder(accent),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (allRequiredReady) Icons.Default.CheckCircle else Icons.Default.HealthAndSafety,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (allRequiredReady) "核心权限已就绪" else "建议完成核心权限体检",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "当前设备：${uiState.deviceManufacturerModel} · ${uiState.detectedRomFamily.displayName} (${uiState.detectedRomFamily.systemName})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(999.dp)),
            )
            Text(
                text = "必需项 ${uiState.requiredReadyCount}/${uiState.requiredTotalCount} · 推荐/可选增强项 ${uiState.recommendedReadyCount}/${uiState.recommendedTotalCount}",
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
private fun OverlayAndFloatingBallCard(
    overlayGranted: Boolean,
    floatingBallEnabled: Boolean,
    onOpenOverlaySettings: () -> Unit,
    onToggleFloatingBall: (Boolean) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth(), colors = appCardColors(), border = appCardBorder()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "悬浮窗权限与贴边悬浮球（推荐）",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "支持贴边吸附悬浮球（点击展开快捷输入浮层，长按直接语音输入）、运行态步骤条与审批/接管卡片。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                StatusBadge(
                    granted = overlayGranted,
                    text = if (overlayGranted) "已授权" else "未授权",
                )
            }
            HorizontalDivider()
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "常驻贴边悬浮球",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = if (floatingBallEnabled) "已开启，可在任意 App 随时唤起指令" else "开启后无需切回主 App 即可发指令",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = floatingBallEnabled,
                    onCheckedChange = onToggleFloatingBall,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                if (overlayGranted) {
                    OutlinedButton(onClick = onOpenOverlaySettings) {
                        Text("管理悬浮窗权限")
                    }
                } else {
                    Button(onClick = onOpenOverlaySettings) {
                        Text("开启悬浮窗权限")
                    }
                }
            }
        }
    }
}

@Composable
private fun RomKeepAliveGuideCard(
    uiState: AutomationUiState,
    onSelectRomFamily: (RomFamily) -> Unit,
    onLaunchStepTargets: (KeepAliveChecklistStep) -> Unit,
) {
    val guide = uiState.selectedRomGuide
    val romListState = rememberLazyListState()
    LaunchedEffect(uiState.selectedRomFamily) {
        val targetIndex = RomFamily.entries.indexOf(uiState.selectedRomFamily)
        if (targetIndex >= 0) {
            romListState.animateScrollToItem(targetIndex)
        }
    }
    Card(modifier = Modifier.fillMaxWidth(), colors = appCardColors(), border = appCardBorder()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.PhoneAndroid,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "国产 ROM 后台保活体检引导",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "自动识别：${uiState.detectedRomFamily.displayName}（可手动切换查阅其他 ROM）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            LazyRow(
                state = romListState,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(RomFamily.entries) { family ->
                    FilterChip(
                        selected = uiState.selectedRomFamily == family,
                        onClick = { onSelectRomFamily(family) },
                        label = {
                            Text(
                                text = if (family == uiState.detectedRomFamily) {
                                    "${family.displayName} (本机)"
                                } else {
                                    family.displayName
                                },
                                style = MaterialTheme.typography.labelSmall,
                            )
                        },
                    )
                }
            }

            Text(
                text = guide.headline,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
            )

            Surface(
                color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = guide.riskNote,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                    )
                }
            }

            guide.steps.forEachIndexed { index, step ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "${index + 1}. ${step.title}",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = step.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        step.actionLabel?.let { label ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                OutlinedButton(
                                    onClick = { onLaunchStepTargets(step) },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(label, style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TraceCacheManagementCard(
    stats: TraceCacheStats?,
    onCleanup: () -> Unit,
    onClearAll: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth(), colors = appCardColors(), border = appCardBorder()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "轨迹附件缓存管理（SoM 截图 LRU）",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = if (stats != null) {
                    "当前占用：${formatByteSize(stats.totalBytes)} / ${formatByteSize(stats.maxBytes)} · 共 ${stats.fileCount} 张截图（自动按 ${stats.maxAgeDays} 天 TTL + LRU 淘汰）。"
                } else {
                    "默认上限 200MB / 14 天自动清理。"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                OutlinedButton(onClick = onCleanup) {
                    Icon(
                        imageVector = Icons.Default.CleaningServices,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("立即 LRU 清理")
                }
                OutlinedButton(
                    onClick = onClearAll,
                    enabled = (stats?.fileCount ?: 0) > 0,
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteSweep,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("清空缓存")
                }
            }
        }
    }
}

@Composable
private fun PermissionStatusCard(
    title: String,
    description: String,
    granted: Boolean,
    grantedText: String,
    notGrantedText: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth(), colors = appCardColors(), border = appCardBorder()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                StatusBadge(
                    granted = granted,
                    text = if (granted) grantedText else notGrantedText,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                if (granted) {
                    OutlinedButton(onClick = onAction) {
                        Text(actionLabel)
                    }
                } else {
                    Button(onClick = onAction) {
                        Text(actionLabel)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShizukuBackendCard(
    uiState: AutomationUiState,
    onRequestPermission: () -> Unit,
    onSelectBackend: (ControllerBackend) -> Unit,
    onSelectDisplayMode: (ExecutionDisplayMode) -> Unit,
) {
    val ready = uiState.shizukuBinderAlive && uiState.shizukuPermissionGranted
    Card(modifier = Modifier.fillMaxWidth(), colors = appCardColors(), border = appCardBorder()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "Shizuku 可选增强后端",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Shell 级点击/截屏增强；不可用时自动回退至无障碍后端。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                StatusBadge(
                    granted = ready,
                    text = when {
                        ready -> "已就绪"
                        uiState.shizukuBinderAlive -> "未授权"
                        else -> "未运行"
                    },
                )
            }
            Text(
                text = "Shizuku 服务：${
                    if (uiState.shizukuBinderAlive) "Binder 已连接" else "未检测到（请先安装并启动 Shizuku）"
                }",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = "授权状态：${
                    when {
                        uiState.shizukuPermissionGranted -> "已授权"
                        uiState.shizukuBinderAlive -> "未授权"
                        else -> "不可用"
                    }
                }",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = "首选操屏后端",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilterChip(
                    selected = uiState.preferredBackend == ControllerBackend.ACCESSIBILITY,
                    onClick = { onSelectBackend(ControllerBackend.ACCESSIBILITY) },
                    label = { Text("无障碍（默认）") },
                )
                FilterChip(
                    selected = uiState.preferredBackend == ControllerBackend.SHIZUKU,
                    onClick = { onSelectBackend(ControllerBackend.SHIZUKU) },
                    label = { Text("Shizuku 增强") },
                )
            }
            Text(
                text = "当前生效后端：${backendLabel(uiState.activeBackend)} · 操屏网关可用：${
                    if (uiState.deviceGatewayAvailable) "是" else "否"
                }",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider()
            Text(
                text = "执行显示模式（Headless Virtual Display）",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = "启用后台虚拟屏后，Agent 可在隔离虚拟屏中运行任务，主屏继续正常使用；若 ROM 限制或 Shizuku 掉线将自动平滑回退主屏。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ExecutionDisplayMode.entries.forEach { mode ->
                    FilterChip(
                        selected = uiState.executionDisplayMode == mode,
                        onClick = { onSelectDisplayMode(mode) },
                        label = { Text(mode.displayName()) },
                    )
                }
            }
            if (uiState.displaySession.isVirtualDisplayActive) {
                Text(
                    text = "当前活跃虚拟屏：Display #${uiState.displaySession.displayId} (${uiState.displaySession.width}x${uiState.displaySession.height})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary,
                )
            }
            uiState.displaySession.fallbackReason?.takeIf { it.isNotBlank() }?.let { reason ->
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.6f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "降级提示：$reason",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                OutlinedButton(
                    onClick = onRequestPermission,
                    enabled = !uiState.shizukuPermissionGranted,
                ) {
                    Text(if (uiState.shizukuPermissionGranted) "已授权" else "请求 Shizuku 权限")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StepBudgetCard(
    maxAgentSteps: Int,
    onSelectMaxSteps: (Int) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth(), colors = appCardColors(), border = appCardBorder()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "单次任务步数预算（Step Budget）",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "限制单次 ReAct 编排最大步数，剩余不足 3 步时自动注入收敛提醒，防止死循环或异常耗尽 Token。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                StatusBadge(
                    granted = true,
                    text = "${maxAgentSteps} 步",
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                OverlayPreferencesRepository.STEP_BUDGET_PRESETS.forEach { preset ->
                    val label = if (preset == OverlayPreferencesRepository.DEFAULT_MAX_AGENT_STEPS) {
                        "${preset} 步（推荐）"
                    } else {
                        "${preset} 步"
                    }
                    FilterChip(
                        selected = maxAgentSteps == preset,
                        onClick = { onSelectMaxSteps(preset) },
                        label = { Text(label) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ScreenDiagnosticCard(
    uiState: AutomationUiState,
    onTest: () -> Unit,
) {
    val previewScrollState = rememberScrollState()
    Card(modifier = Modifier.fillMaxWidth(), colors = appCardColors(), border = appCardBorder()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "屏幕感知诊断",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "实时抓取当前前台应用的界面结构与精简 UI 树，验证操屏权限和混合感知管线。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onTest, enabled = !uiState.isCapturingScreen) {
                if (uiState.isCapturingScreen) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("正在抓取...")
                } else {
                    Icon(
                        imageVector = Icons.Default.TouchApp,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("测试抓取当前屏幕")
                }
            }
            uiState.diagnosticError?.let { error ->
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            uiState.diagnostic?.let { diagnostic ->
                HorizontalDivider()
                Text(
                    text = "前台应用：${diagnostic.foregroundAppLabel}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = "前台包名：${diagnostic.foregroundPackage}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "屏幕尺寸：${diagnostic.screenWidth} × ${diagnostic.screenHeight} · 精简节点：${diagnostic.nodeCount} 个 · 耗时：${diagnostic.captureDurationMs} ms",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (diagnostic.screenSignature.isNotBlank()) {
                    Text(
                        text = "屏幕签名：${diagnostic.screenSignature}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (diagnostic.isSecureScreen || diagnostic.hasPasswordField) {
                    Text(
                        text = buildString {
                            if (diagnostic.isSecureScreen) append("FLAG_SECURE 安全界面；")
                            if (diagnostic.hasPasswordField) append("检测到密码输入框；")
                            append("任务执行时将自动触发人工接管。")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Text(
                    text = "精简 UI 树预览：",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = diagnostic.compactTreePreview,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp)
                        .background(
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                            RoundedCornerShape(8.dp),
                        )
                        .padding(8.dp)
                        .verticalScroll(previewScrollState),
                )
            }
        }
    }
}

@Composable
private fun DeviceToolsCard(tools: List<ToolDefinition>) {
    Card(modifier = Modifier.fillMaxWidth(), colors = appCardColors(), border = appCardBorder()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "已注册 device.* 操屏工具（${tools.size}）",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            if (tools.isEmpty()) {
                Text(
                    text = "暂无已注册的 device.* 工具",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            tools.forEach { tool ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            RoundedCornerShape(8.dp),
                        )
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = tool.name,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = tool.riskHint.name,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            softWrap = false,
                            color = when (tool.riskHint) {
                                ToolRiskHint.READ_ONLY -> MaterialTheme.colorScheme.secondary
                                ToolRiskHint.MUTATING -> MaterialTheme.colorScheme.primary
                                ToolRiskHint.DESTRUCTIVE -> MaterialTheme.colorScheme.error
                                ToolRiskHint.HUMAN_TAKEOVER -> MaterialTheme.colorScheme.tertiary
                            },
                        )
                    }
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

@Composable
private fun StatusBadge(
    granted: Boolean,
    text: String,
) {
    Surface(
        color = if (granted) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.errorContainer
        },
        contentColor = if (granted) {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.onErrorContainer
        },
        shape = RoundedCornerShape(999.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

private fun backendLabel(backend: ControllerBackend?): String = when (backend) {
    ControllerBackend.ACCESSIBILITY -> "无障碍"
    ControllerBackend.SHIZUKU -> "Shizuku"
    null -> "无可用后端"
}

private fun openOverlayPermissionSettings(context: Context) {
    val packageIntent = Intent(
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Uri.parse("package:${context.packageName}"),
    )
    if (!tryLaunchSettings(context, packageIntent)) {
        tryLaunchSettings(context, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
    }
}

@SuppressLint("BatteryLife")
private fun requestBatteryOptimizationExemption(context: Context) {
    val directIntent = Intent(
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.parse("package:${context.packageName}"),
    )
    if (!tryLaunchSettings(context, directIntent)) {
        tryLaunchSettings(context, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }
}

private fun openAppDetailsSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.parse("package:${context.packageName}"),
    )
    tryLaunchSettings(context, intent)
}

// Accessibility/overlay automation agents explicitly guide users to system battery exemption settings.
@SuppressLint("BatteryLife")
private fun launchRomIntentTargets(context: Context, targets: List<RomIntentTarget>): Boolean {
    for (target in targets) {
        val intent = when {
            !target.className.isNullOrBlank() -> Intent().apply {
                component = ComponentName(target.packageName, target.className)
            }

            !target.action.isNullOrBlank() -> Intent(target.action).apply {
                if (target.action == Settings.ACTION_MANAGE_OVERLAY_PERMISSION ||
                    target.action == Settings.ACTION_APPLICATION_DETAILS_SETTINGS ||
                    target.action == Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
                ) {
                    data = Uri.parse("package:${context.packageName}")
                } else if (target.packageName.isNotBlank() && target.packageName != "com.android.settings") {
                    setPackage(target.packageName)
                }
            }

            else -> continue
        }
        if (tryLaunchSettings(context, intent)) {
            return true
        }
    }
    return false
}

private fun launchSettings(context: Context, intent: Intent) {
    tryLaunchSettings(context, intent)
}

private fun tryLaunchSettings(context: Context, intent: Intent): Boolean {
    return try {
        context.startActivity(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: Throwable) {
        false
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LocalUsageAnalyticsCard(overview: RunUsageOverview) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = appCardColors(),
        border = appCardBorder(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Analytics,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "本地执行与 Token 统计",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "纯本机 Room 统计（最近 500 次运行），无云端上报",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (overview.totalRuns == 0) {
                Text(
                    text = "暂无历史执行记录。发起对话或运行快捷宏后，这里会自动统计成功率、零 Token 宏次数与各模型 Token 消耗。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    UsageMetricChip("总运行 ${overview.totalRuns} 次")
                    UsageMetricChip("成功率 ${overview.successRatePercent}%")
                    if (overview.macroFastPathRuns > 0) {
                        UsageMetricChip("零 Token 宏 ${overview.macroFastPathRuns} 次")
                    }
                    UsageMetricChip("总 Token ${formatTokenCount(overview.totalTokens)}")
                }

                Text(
                    text = "输入 ${formatTokenCount(overview.totalInputTokens)} · 输出 ${formatTokenCount(overview.totalOutputTokens)}（完成 ${overview.completedRuns} / 失败 ${overview.failedRuns} / 取消 ${overview.cancelledRuns}）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                val topModels = overview.modelBreakdown.take(4)
                val maxTokens = topModels.maxOfOrNull { it.totalTokens }?.coerceAtLeast(1L) ?: 1L
                if (topModels.isNotEmpty()) {
                    HorizontalDivider()
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "按模型 / 宏分布",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        topModels.forEach { stat ->
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = stat.modelId,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "${stat.runCount} 次 · ${formatTokenCount(stat.totalTokens)} tok",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                LinearProgressIndicator(
                                    progress = { (stat.totalTokens.toFloat() / maxTokens.toFloat()).coerceIn(0.03f, 1f) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(999.dp)),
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
private fun UsageMetricChip(label: String) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

private fun formatTokenCount(count: Long): String = when {
    count >= 1_000_000L -> String.format(java.util.Locale.US, "%.2fM", count / 1_000_000.0)
    count >= 1_000L -> String.format(java.util.Locale.US, "%.1fK", count / 1_000.0)
    else -> count.toString()
}
