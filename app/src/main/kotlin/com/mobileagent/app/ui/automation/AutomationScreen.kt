package com.mobileagent.app.ui.automation

import android.Manifest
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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.mobileagent.automation.ControllerBackend
import com.mobileagent.core.model.ToolDefinition
import com.mobileagent.core.model.ToolRiskHint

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
                title = { Text("操屏与权限体检") },
                actions = {
                    IconButton(onClick = { viewModel.refreshStatus() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新状态")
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
            item(key = "accessibility") {
                PermissionStatusCard(
                    title = "无障碍服务（默认操屏后端）",
                    description = "读取 UI 树、执行模拟点击/滑动/输入，并支持 API 30+ 截屏与 SoM 选点。",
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
                PermissionStatusCard(
                    title = "悬浮窗权限",
                    description = "显示运行态状态胶囊、高危操作确认卡片与人工接管横幅。",
                    granted = uiState.overlayPermissionGranted,
                    grantedText = "已授权",
                    notGrantedText = "未授权",
                    actionLabel = "打开悬浮窗权限设置",
                    onAction = {
                        val packageIntent = Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:${context.packageName}"),
                        )
                        if (!tryLaunchSettings(context, packageIntent)) {
                            tryLaunchSettings(
                                context,
                                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION),
                            )
                        }
                    },
                )
            }
            item(key = "notifications") {
                PermissionStatusCard(
                    title = "通知权限",
                    description = "前台保活通知与通知栏「暂停 / 急停」兜底控制。",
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
                    title = "电池优化白名单",
                    description = "避免长任务执行期间被系统冻结或后台清理导致中断。",
                    granted = uiState.batteryOptimizationIgnored,
                    grantedText = "已忽略优化",
                    notGrantedText = "未加入白名单",
                    actionLabel = "打开电池优化设置",
                    onAction = {
                        launchSettings(
                            context,
                            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                        )
                    },
                )
            }
            item(key = "shizuku") {
                ShizukuBackendCard(
                    uiState = uiState,
                    onRequestPermission = viewModel::requestShizukuPermission,
                    onSelectBackend = viewModel::setPreferredBackend,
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
private fun PermissionStatusCard(
    title: String,
    description: String,
    granted: Boolean,
    grantedText: String,
    notGrantedText: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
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
) {
    val ready = uiState.shizukuBinderAlive && uiState.shizukuPermissionGranted
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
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

@Composable
private fun ScreenDiagnosticCard(
    uiState: AutomationUiState,
    onTest: () -> Unit,
) {
    val previewScrollState = rememberScrollState()
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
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
                    text = "屏幕尺寸：${diagnostic.screenWidth} × ${diagnostic.screenHeight} · 精简节点：${diagnostic.nodeCount} 个",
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
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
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
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = tool.name,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = tool.riskHint.name,
                            style = MaterialTheme.typography.labelSmall,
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
