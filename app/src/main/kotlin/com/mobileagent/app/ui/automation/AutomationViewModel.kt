package com.mobileagent.app.ui.automation

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mobileagent.app.rom.RomFamily
import com.mobileagent.app.rom.RomGuideProfile
import com.mobileagent.app.rom.RomKeepAliveGuide
import com.mobileagent.app.service.AgentForegroundService
import com.mobileagent.app.ui.trace.formatByteSize
import com.mobileagent.automation.ControllerBackend
import com.mobileagent.automation.DeviceControllerRouter
import com.mobileagent.automation.accessibility.AccessibilityServiceHolder
import com.mobileagent.automation.shizuku.ShizukuDeviceController
import com.mobileagent.core.agent.ToolRegistry
import com.mobileagent.core.agent.device.DeviceAutomationGateway
import com.mobileagent.core.agent.device.DeviceToolFactory
import com.mobileagent.core.data.repository.ChatRepository
import com.mobileagent.core.data.repository.OverlayPreferencesRepository
import com.mobileagent.core.model.ExecutionDisplayMode
import com.mobileagent.core.model.RunUsageOverview
import com.mobileagent.core.model.ScreenState
import com.mobileagent.core.model.ToolDefinition
import com.mobileagent.core.model.ToolSource
import com.mobileagent.core.model.TraceAttachmentCacheManager
import com.mobileagent.core.model.TraceCacheStats
import com.mobileagent.core.model.VirtualDisplaySessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ScreenDiagnostic(
    val foregroundAppLabel: String,
    val foregroundPackage: String,
    val screenWidth: Int,
    val screenHeight: Int,
    val nodeCount: Int,
    val captureDurationMs: Long,
    val hasPasswordField: Boolean,
    val isSecureScreen: Boolean,
    val screenSignature: String,
    val compactTreePreview: String,
)

data class AutomationUiState(
    val accessibilityConnected: Boolean = false,
    val overlayPermissionGranted: Boolean = false,
    val floatingBallEnabled: Boolean = false,
    val notificationsEnabled: Boolean = false,
    val batteryOptimizationIgnored: Boolean = false,
    val recordAudioGranted: Boolean = false,
    val shizukuBinderAlive: Boolean = false,
    val shizukuPermissionGranted: Boolean = false,
    val preferredBackend: ControllerBackend = ControllerBackend.ACCESSIBILITY,
    val activeBackend: ControllerBackend? = null,
    val executionDisplayMode: ExecutionDisplayMode = ExecutionDisplayMode.MAIN_SCREEN,
    val maxAgentSteps: Int = OverlayPreferencesRepository.DEFAULT_MAX_AGENT_STEPS,
    val displaySession: VirtualDisplaySessionState = VirtualDisplaySessionState(),
    val deviceGatewayAvailable: Boolean = false,
    val deviceManufacturerModel: String = "",
    val detectedRomFamily: RomFamily = RomFamily.GENERIC_ANDROID,
    val selectedRomFamily: RomFamily = RomFamily.GENERIC_ANDROID,
    val traceCacheStats: TraceCacheStats? = null,
    val usageOverview: RunUsageOverview = RunUsageOverview(),
    val isCapturingScreen: Boolean = false,
    val diagnostic: ScreenDiagnostic? = null,
    val diagnosticError: String? = null,
    val deviceTools: List<ToolDefinition> = emptyList(),
    val statusMessage: String? = null,
) {
    val requiredReadyCount: Int
        get() = listOf(accessibilityConnected, notificationsEnabled, batteryOptimizationIgnored).count { it }

    val requiredTotalCount: Int get() = 3

    val recommendedReadyCount: Int
        get() = listOf(overlayPermissionGranted, recordAudioGranted, shizukuBinderAlive && shizukuPermissionGranted).count { it }

    val recommendedTotalCount: Int get() = 3

    val selectedRomGuide: RomGuideProfile
        get() = RomKeepAliveGuide.getGuide(selectedRomFamily)
}

class AutomationViewModel(
    context: Context,
    private val deviceGateway: DeviceAutomationGateway,
    private val deviceRouter: DeviceControllerRouter,
    private val shizukuController: ShizukuDeviceController,
    private val toolRegistry: ToolRegistry,
    private val overlayPreferencesRepository: OverlayPreferencesRepository,
    private val traceAttachmentCacheManager: TraceAttachmentCacheManager,
    private val chatRepository: ChatRepository? = null,
) : ViewModel() {

    private val appContext = context.applicationContext
    private val detectedFamily: RomFamily = RomKeepAliveGuide.detectRom(
        manufacturer = Build.MANUFACTURER,
        brand = Build.BRAND,
        display = Build.DISPLAY,
    )
    private val deviceLabel: String = listOf(Build.MANUFACTURER, Build.MODEL)
        .filter { !it.isNullOrBlank() }
        .distinct()
        .joinToString(" ")
        .ifBlank { "Android 设备" }

    private val _uiState = MutableStateFlow(
        AutomationUiState(
            deviceManufacturerModel = deviceLabel,
            detectedRomFamily = detectedFamily,
            selectedRomFamily = detectedFamily,
            floatingBallEnabled = overlayPreferencesRepository.floatingBallEnabled.value,
            preferredBackend = parseControllerBackend(overlayPreferencesRepository.preferredBackendName.value),
            executionDisplayMode = overlayPreferencesRepository.executionDisplayMode.value,
            maxAgentSteps = overlayPreferencesRepository.maxAgentSteps.value,
            displaySession = deviceRouter.displaySessionState.value,
        ),
    )
    val uiState: StateFlow<AutomationUiState> = _uiState.asStateFlow()

    init {
        toolRegistry.registerAll(DeviceToolFactory.createAll(deviceGateway))
        deviceRouter.setPreferredBackend(
            parseControllerBackend(overlayPreferencesRepository.preferredBackendName.value),
        )
        deviceRouter.setExecutionDisplayMode(overlayPreferencesRepository.executionDisplayMode.value)
        viewModelScope.launch {
            AccessibilityServiceHolder.isConnected.collect { connected ->
                _uiState.update { it.copy(accessibilityConnected = connected) }
            }
        }
        viewModelScope.launch {
            overlayPreferencesRepository.floatingBallEnabled.collect { enabled ->
                _uiState.update { it.copy(floatingBallEnabled = enabled) }
            }
        }
        viewModelScope.launch {
            overlayPreferencesRepository.preferredBackendName.collect { name ->
                val backend = parseControllerBackend(name)
                deviceRouter.setPreferredBackend(backend)
                _uiState.update { it.copy(preferredBackend = backend) }
            }
        }
        viewModelScope.launch {
            overlayPreferencesRepository.executionDisplayMode.collect { mode ->
                _uiState.update { it.copy(executionDisplayMode = mode) }
            }
        }
        viewModelScope.launch {
            overlayPreferencesRepository.maxAgentSteps.collect { steps ->
                _uiState.update { it.copy(maxAgentSteps = steps) }
            }
        }
        viewModelScope.launch {
            deviceRouter.displaySessionState.collect { session ->
                _uiState.update { it.copy(displaySession = session) }
            }
        }
        chatRepository?.let { repo ->
            viewModelScope.launch {
                repo.observeUsageOverview().collect { overview ->
                    _uiState.update { it.copy(usageOverview = overview) }
                }
            }
        }
    }

    fun refreshStatus() {
        viewModelScope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                val overlayGranted = runCatching { Settings.canDrawOverlays(appContext) }.getOrDefault(false)
                val notificationsEnabled = areNotificationsEnabled()
                val ignoringBattery = isIgnoringBatteryOptimizations()
                val recordAudioGranted = ContextCompat.checkSelfPermission(
                    appContext,
                    Manifest.permission.RECORD_AUDIO,
                ) == PackageManager.PERMISSION_GRANTED
                val binderAlive = runCatching { shizukuController.isShizukuBinderAlive() }.getOrDefault(false)
                val shizukuPermission = runCatching { shizukuController.hasShizukuPermission() }.getOrDefault(false)
                val preferred = deviceRouter.preferredBackend.value
                val active = runCatching { deviceRouter.activeBackend() }.getOrNull()
                val available = runCatching { deviceGateway.isAvailable() }.getOrDefault(false)
                val tools = collectDeviceTools()
                val cacheStats = runCatching { traceAttachmentCacheManager.getStats() }.getOrNull()
                RefreshStatusSnapshot(
                    overlayGranted = overlayGranted,
                    notificationsEnabled = notificationsEnabled,
                    ignoringBattery = ignoringBattery,
                    recordAudioGranted = recordAudioGranted,
                    binderAlive = binderAlive,
                    shizukuPermission = shizukuPermission,
                    preferred = preferred,
                    active = active,
                    available = available,
                    tools = tools,
                    cacheStats = cacheStats,
                )
            }
            _uiState.update { state ->
                state.copy(
                    accessibilityConnected = AccessibilityServiceHolder.isConnected.value,
                    overlayPermissionGranted = snapshot.overlayGranted,
                    floatingBallEnabled = overlayPreferencesRepository.floatingBallEnabled.value,
                    notificationsEnabled = snapshot.notificationsEnabled,
                    batteryOptimizationIgnored = snapshot.ignoringBattery,
                    recordAudioGranted = snapshot.recordAudioGranted,
                    shizukuBinderAlive = snapshot.binderAlive,
                    shizukuPermissionGranted = snapshot.shizukuPermission,
                    preferredBackend = snapshot.preferred,
                    activeBackend = snapshot.active,
                    deviceGatewayAvailable = snapshot.available,
                    traceCacheStats = snapshot.cacheStats,
                    deviceTools = snapshot.tools,
                )
            }
        }
    }

    fun toggleFloatingBall(enable: Boolean) {
        if (enable && !Settings.canDrawOverlays(appContext)) {
            _uiState.update { it.copy(statusMessage = "请先授予「悬浮窗权限」，再开启贴边悬浮球") }
            return
        }
        if (enable) {
            AgentForegroundService.enableFloatingBall(appContext)
            _uiState.update { it.copy(statusMessage = "已开启贴边悬浮球（点击展开快捷输入，长按直接语音）") }
        } else {
            AgentForegroundService.disableFloatingBall(appContext)
            _uiState.update { it.copy(statusMessage = "已关闭贴边悬浮球") }
        }
        refreshStatus()
    }

    fun selectRomFamily(family: RomFamily) {
        _uiState.update { it.copy(selectedRomFamily = family) }
    }

    fun cleanupTraceCache() {
        viewModelScope.launch {
            val report = withContext(Dispatchers.IO) {
                traceAttachmentCacheManager.cleanup()
            }
            val stats = withContext(Dispatchers.IO) {
                traceAttachmentCacheManager.getStats()
            }
            val deleted = report.deletedExpiredCount + report.deletedLruCount
            _uiState.update {
                it.copy(
                    traceCacheStats = stats,
                    statusMessage = if (deleted > 0) {
                        "已按 LRU/14天 策略清理 $deleted 张旧截图，释放 ${formatByteSize(report.freedBytes)}"
                    } else {
                        "缓存处于健康范围（${stats.fileCount} 张，${formatByteSize(stats.totalBytes)}）"
                    },
                )
            }
        }
    }

    fun clearAllTraceCache() {
        viewModelScope.launch {
            val report = withContext(Dispatchers.IO) {
                traceAttachmentCacheManager.clearAll()
            }
            val stats = withContext(Dispatchers.IO) {
                traceAttachmentCacheManager.getStats()
            }
            _uiState.update {
                it.copy(
                    traceCacheStats = stats,
                    statusMessage = "已清空本地 SoM 截图缓存，释放 ${formatByteSize(report.freedBytes)}",
                )
            }
        }
    }

    fun setPreferredBackend(backend: ControllerBackend) {
        overlayPreferencesRepository.setPreferredBackendName(backend.name)
        deviceRouter.setPreferredBackend(backend)
        _uiState.update {
            it.copy(
                preferredBackend = backend,
                statusMessage = when (backend) {
                    ControllerBackend.ACCESSIBILITY -> "已将首选操屏后端设为无障碍服务（重启后保持）"
                    ControllerBackend.SHIZUKU -> "已将首选操屏后端设为 Shizuku 增强（重启后保持）"
                },
            )
        }
        refreshStatus()
    }

    fun setMaxAgentSteps(maxSteps: Int) {
        overlayPreferencesRepository.setMaxAgentSteps(maxSteps)
        val clamped = overlayPreferencesRepository.maxAgentSteps.value
        _uiState.update {
            it.copy(
                maxAgentSteps = clamped,
                statusMessage = "已将单次任务步数上限设为 $clamped 步（接近上限将自动提醒模型收敛）",
            )
        }
    }

    fun setExecutionDisplayMode(mode: ExecutionDisplayMode) {
        overlayPreferencesRepository.setExecutionDisplayMode(mode)
        deviceRouter.setExecutionDisplayMode(mode)
        _uiState.update {
            it.copy(
                executionDisplayMode = mode,
                statusMessage = when (mode) {
                    ExecutionDisplayMode.MAIN_SCREEN -> "已切换为主屏操屏模式"
                    ExecutionDisplayMode.VIRTUAL_DISPLAY ->
                        "已切换为后台虚拟屏模式（Shizuku 不可用或 ROM 限制时将平滑回退主屏）"
                    ExecutionDisplayMode.AUTO ->
                        "已切换为自动模式（Shizuku 就绪时优先后台虚拟屏，否则回退主屏）"
                },
            )
        }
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
                val diagnostic = withContext(Dispatchers.IO) {
                    val startMs = SystemClock.elapsedRealtime()
                    val screen = deviceGateway.captureDiagnosticScreen()
                    val elapsedMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(0L)
                    buildDiagnostic(screen, elapsedMs)
                }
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

    fun notifyMessage(message: String) {
        _uiState.update { it.copy(statusMessage = message) }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    private fun collectDeviceTools(): List<ToolDefinition> =
        toolRegistry.listDefinitions()
            .filter { it.source == ToolSource.DEVICE || it.name.startsWith("device.") }
            .sortedBy { it.name }

    private fun buildDiagnostic(screen: ScreenState, captureDurationMs: Long): ScreenDiagnostic {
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
            captureDurationMs = captureDurationMs,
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

    private fun parseControllerBackend(raw: String): ControllerBackend =
        if (raw.equals(OverlayPreferencesRepository.BACKEND_SHIZUKU, ignoreCase = true)) {
            ControllerBackend.SHIZUKU
        } else {
            ControllerBackend.ACCESSIBILITY
        }

    private data class RefreshStatusSnapshot(
        val overlayGranted: Boolean,
        val notificationsEnabled: Boolean,
        val ignoringBattery: Boolean,
        val recordAudioGranted: Boolean,
        val binderAlive: Boolean,
        val shizukuPermission: Boolean,
        val preferred: ControllerBackend,
        val active: ControllerBackend?,
        val available: Boolean,
        val tools: List<ToolDefinition>,
        val cacheStats: TraceCacheStats?,
    )

    private companion object {
        const val MAX_DIAGNOSTIC_TREE_CHARS = 4000
    }
}
