package com.mobileagent.app.ui.automation

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mobileagent.automation.ControllerBackend
import com.mobileagent.automation.DeviceControllerRouter
import com.mobileagent.automation.accessibility.AccessibilityServiceHolder
import com.mobileagent.automation.shizuku.ShizukuDeviceController
import com.mobileagent.core.agent.ToolRegistry
import com.mobileagent.core.agent.device.DeviceAutomationGateway
import com.mobileagent.core.agent.device.DeviceToolFactory
import com.mobileagent.core.model.ScreenState
import com.mobileagent.core.model.ToolDefinition
import com.mobileagent.core.model.ToolSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ScreenDiagnostic(
    val foregroundAppLabel: String,
    val foregroundPackage: String,
    val screenWidth: Int,
    val screenHeight: Int,
    val nodeCount: Int,
    val hasPasswordField: Boolean,
    val isSecureScreen: Boolean,
    val screenSignature: String,
    val compactTreePreview: String,
)

data class AutomationUiState(
    val accessibilityConnected: Boolean = false,
    val overlayPermissionGranted: Boolean = false,
    val notificationsEnabled: Boolean = false,
    val batteryOptimizationIgnored: Boolean = false,
    val shizukuBinderAlive: Boolean = false,
    val shizukuPermissionGranted: Boolean = false,
    val preferredBackend: ControllerBackend = ControllerBackend.ACCESSIBILITY,
    val activeBackend: ControllerBackend? = null,
    val deviceGatewayAvailable: Boolean = false,
    val isCapturingScreen: Boolean = false,
    val diagnostic: ScreenDiagnostic? = null,
    val diagnosticError: String? = null,
    val deviceTools: List<ToolDefinition> = emptyList(),
    val statusMessage: String? = null,
)

class AutomationViewModel(
    context: Context,
    private val deviceGateway: DeviceAutomationGateway,
    private val deviceRouter: DeviceControllerRouter,
    private val shizukuController: ShizukuDeviceController,
    private val toolRegistry: ToolRegistry,
) : ViewModel() {

    private val appContext = context.applicationContext
    private val _uiState = MutableStateFlow(AutomationUiState())
    val uiState: StateFlow<AutomationUiState> = _uiState.asStateFlow()

    init {
        // Idempotent: guarantees the diagnostics list is populated even if this ViewModel is the
        // first component to touch the shared ToolRegistry.
        toolRegistry.registerAll(DeviceToolFactory.createAll(deviceGateway))
        viewModelScope.launch {
            AccessibilityServiceHolder.isConnected.collect { connected ->
                _uiState.update { it.copy(accessibilityConnected = connected) }
            }
        }
        refreshStatus()
    }

    fun refreshStatus() {
        viewModelScope.launch {
            val overlayGranted = runCatching { Settings.canDrawOverlays(appContext) }.getOrDefault(false)
            val notificationsEnabled = areNotificationsEnabled()
            val ignoringBattery = isIgnoringBatteryOptimizations()
            val binderAlive = runCatching { shizukuController.isShizukuBinderAlive() }.getOrDefault(false)
            val shizukuPermission = runCatching { shizukuController.hasShizukuPermission() }.getOrDefault(false)
            val preferred = deviceRouter.preferredBackend.value
            val active = runCatching { deviceRouter.activeBackend() }.getOrNull()
            val available = runCatching { deviceGateway.isAvailable() }.getOrDefault(false)
            val tools = collectDeviceTools()
            _uiState.update { state ->
                state.copy(
                    accessibilityConnected = AccessibilityServiceHolder.isConnected.value,
                    overlayPermissionGranted = overlayGranted,
                    notificationsEnabled = notificationsEnabled,
                    batteryOptimizationIgnored = ignoringBattery,
                    shizukuBinderAlive = binderAlive,
                    shizukuPermissionGranted = shizukuPermission,
                    preferredBackend = preferred,
                    activeBackend = active,
                    deviceGatewayAvailable = available,
                    deviceTools = tools,
                )
            }
        }
    }

    fun setPreferredBackend(backend: ControllerBackend) {
        deviceRouter.setPreferredBackend(backend)
        _uiState.update { it.copy(preferredBackend = backend) }
        refreshStatus()
    }

    fun requestShizukuPermission() {
        val binderAlive = runCatching { shizukuController.isShizukuBinderAlive() }.getOrDefault(false)
        if (!binderAlive) {
            _uiState.update { it.copy(statusMessage = "未检测到 Shizuku 服务，请先安装并启动 Shizuku") }
            return
        }
        runCatching { shizukuController.requestShizukuPermission() }
        _uiState.update { it.copy(statusMessage = "已发起 Shizuku 授权请求，授权完成后返回本页即可刷新状态") }
        refreshStatus()
    }

    fun testCaptureScreen() {
        if (_uiState.value.isCapturingScreen) return
        viewModelScope.launch {
            _uiState.update { it.copy(isCapturingScreen = true, diagnosticError = null) }
            try {
                val screen = deviceGateway.captureScreen(includeVisual = false)
                val diagnostic = buildDiagnostic(screen)
                _uiState.update {
                    it.copy(
                        isCapturingScreen = false,
                        diagnostic = diagnostic,
                        diagnosticError = null,
                    )
                }
                refreshStatus()
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isCapturingScreen = false,
                        diagnosticError = e.message ?: "抓取屏幕失败：${e.javaClass.simpleName}",
                    )
                }
            }
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    private fun collectDeviceTools(): List<ToolDefinition> =
        toolRegistry.listDefinitions()
            .filter { it.source == ToolSource.DEVICE || it.name.startsWith("device.") }
            .sortedBy { it.name }

    private fun buildDiagnostic(screen: ScreenState): ScreenDiagnostic {
        val foreground = screen.foregroundApp
        val foregroundLabel = when {
            foreground == null -> "未获取到前台应用（请确认无障碍服务已连接）"
            foreground.appName.isNullOrBlank() -> foreground.packageName
            else -> "${foreground.appName} (${foreground.packageName})"
        }
        val rawTree = screen.compactTreeText.takeIf { it.isNotBlank() }
            ?: "（未获取到精简 UI 树：请确认无障碍服务已开启且当前页面包含可交互节点）"
        val preview = if (rawTree.length > MAX_DIAGNOSTIC_TREE_CHARS) {
            rawTree.take(MAX_DIAGNOSTIC_TREE_CHARS) + "\n…（预览已截断，共 ${rawTree.length} 字符）"
        } else {
            rawTree
        }
        return ScreenDiagnostic(
            foregroundAppLabel = foregroundLabel,
            foregroundPackage = foreground?.packageName ?: "unknown",
            screenWidth = screen.width,
            screenHeight = screen.height,
            nodeCount = screen.compactNodes.size,
            hasPasswordField = screen.hasPasswordField,
            isSecureScreen = screen.isSecureScreen,
            screenSignature = screen.screenSignature,
            compactTreePreview = preview,
        )
    }

    private fun areNotificationsEnabled(): Boolean {
        val enabled = runCatching {
            NotificationManagerCompat.from(appContext).areNotificationsEnabled()
        }.getOrDefault(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val permissionGranted = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            return enabled && permissionGranted
        }
        return enabled
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        return try {
            val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            powerManager?.isIgnoringBatteryOptimizations(appContext.packageName) ?: false
        } catch (_: Throwable) {
            false
        }
    }

    private companion object {
        const val MAX_DIAGNOSTIC_TREE_CHARS = 4000
    }
}
