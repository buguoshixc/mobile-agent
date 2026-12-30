package com.mobileagent.app.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.mobileagent.app.MainActivity
import com.mobileagent.app.R
import com.mobileagent.app.overlay.OverlayMode
import com.mobileagent.app.overlay.OverlayModeReducer
import com.mobileagent.app.overlay.RuntimeOverlayManager
import com.mobileagent.app.runtime.AgentExecutionCoordinator
import com.mobileagent.app.runtime.AgentRuntimeState
import com.mobileagent.automation.shizuku.ShizukuDeviceController
import com.mobileagent.core.data.repository.OverlayPreferencesRepository
import com.mobileagent.core.model.AgentState
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.koin.core.context.GlobalContext

/**
 * Pure projection of [AgentRuntimeState] fields that actually affect the foreground notification,
 * used with `distinctUntilChanged` + throttling so high-frequency non-notification updates never
 * hit Android's notification rate limit.
 */
internal data class NotificationSnapshot(
    val isRunning: Boolean,
    val isPaused: Boolean,
    val agentState: AgentState,
    val stepCount: Int,
    val statusMessage: String,
    val pendingApprovalId: String?,
    val pendingApprovalToolName: String?,
    val pendingTakeoverId: String?,
    val pendingTakeoverReason: String?,
    val isVirtualDisplayActive: Boolean,
    val displayId: Int,
    val phoneMcpRunning: Boolean,
    val phoneMcpActiveToolCall: String?,
    val phoneMcpEndpointUrl: String?,
    val phoneMcpPort: Int,
) {
    fun isUrgentTransitionFrom(previous: NotificationSnapshot?): Boolean {
        if (previous == null) return true
        return isRunning != previous.isRunning ||
            isPaused != previous.isPaused ||
            agentState != previous.agentState ||
            pendingApprovalId != previous.pendingApprovalId ||
            pendingTakeoverId != previous.pendingTakeoverId ||
            isVirtualDisplayActive != previous.isVirtualDisplayActive ||
            phoneMcpRunning != previous.phoneMcpRunning ||
            phoneMcpActiveToolCall != previous.phoneMcpActiveToolCall
    }
}

internal fun AgentRuntimeState.toNotificationSnapshot(): NotificationSnapshot = NotificationSnapshot(
    isRunning = isRunning,
    isPaused = isPaused,
    agentState = agentState,
    stepCount = stepCount,
    statusMessage = statusMessage,
    pendingApprovalId = pendingApproval?.id,
    pendingApprovalToolName = pendingApproval?.toolName,
    pendingTakeoverId = pendingTakeover?.id,
    pendingTakeoverReason = pendingTakeover?.reason,
    isVirtualDisplayActive = displaySession.isVirtualDisplayActive,
    displayId = displaySession.displayId,
    phoneMcpRunning = phoneMcpStatus.isRunning,
    phoneMcpActiveToolCall = phoneMcpStatus.activeToolCall,
    phoneMcpEndpointUrl = phoneMcpStatus.endpointUrl,
    phoneMcpPort = phoneMcpStatus.port,
)

internal class NotificationUpdateGate(
    private val minIntervalMs: Long = 250L,
) {
    private var lastSnapshot: NotificationSnapshot? = null
    private var lastNotifyMs: Long = Long.MIN_VALUE

    fun shouldNotify(snapshot: NotificationSnapshot, nowMs: Long): Boolean {
        val prev = lastSnapshot
        if (snapshot == prev) return false
        val urgent = snapshot.isUrgentTransitionFrom(prev)
        if (!urgent && lastNotifyMs != Long.MIN_VALUE && (nowMs - lastNotifyMs) < minIntervalMs) {
            return false
        }
        lastSnapshot = snapshot
        lastNotifyMs = nowMs
        return true
    }

    fun reset() {
        lastSnapshot = null
        lastNotifyMs = Long.MIN_VALUE
    }
}

/**
 * Keeps an agent run alive while the main Activity is backgrounded, mirrors live progress into an
 * ongoing notification with pause/emergency-stop actions, and owns the runtime overlay lifecycle.
 * When the persistent floating ball is enabled the service also stays alive in standby mode after
 * a run ends so the ball remains available.
 */
class AgentForegroundService : LifecycleService() {

    private val coordinator: AgentExecutionCoordinator by inject()
    private val overlayManager: RuntimeOverlayManager by inject()
    private val overlayPreferencesRepository: OverlayPreferencesRepository by inject()
    private val shizukuController: ShizukuDeviceController by inject()

    private var stateObserverJob: Job? = null
    private var foregroundStarted = false
    private val notificationUpdateGate = NotificationUpdateGate()

    override fun onCreate() {
        super.onCreate()
        isServiceAlive = true
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_START -> handleStartAction()
            ACTION_PHONE_MCP_STARTED -> handleStartAction()
            ACTION_PHONE_MCP_STOPPED -> handleRunFinishedAction()
            ACTION_DISCONNECT_PHONE_MCP -> {
                ensureForegroundIfNeeded()
                coordinator.disconnectPhoneMcpServer()
                handleRunFinishedAction()
            }
            ACTION_ENABLE_FLOATING_BALL -> handleEnableFloatingBallAction()
            ACTION_DISABLE_FLOATING_BALL -> handleDisableFloatingBallAction()
            ACTION_RUN_FINISHED -> handleRunFinishedAction()
            ACTION_REFRESH_FGS_TYPE -> {
                if (foregroundStarted) {
                    val state = coordinator.runtimeState.value
                    val notification = if (state.hasActiveOverlayWork) {
                        buildNotification(state)
                    } else {
                        buildStandbyNotification()
                    }
                    startForegroundWithNotification(notification)
                }
            }
            ACTION_TOGGLE_PAUSE -> {
                ensureForegroundIfNeeded()
                coordinator.togglePause()
            }

            ACTION_EMERGENCY_STOP -> {
                ensureForegroundIfNeeded()
                handleEmergencyStop()
            }

            ACTION_STOP -> {
                ensureForegroundIfNeeded()
                stopCleanly()
            }
            null -> {
                if (!coordinator.runtimeState.value.hasActiveOverlayWork &&
                    !overlayPreferencesRepository.floatingBallEnabled.value
                ) {
                    ensureForegroundIfNeeded()
                    stopCleanly()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isServiceAlive = false
        stateObserverJob?.cancel()
        stateObserverJob = null
        notificationUpdateGate.reset()
        overlayManager.hide()
        if (!coordinator.runtimeState.value.isRunning) {
            runCatching { shizukuController.unbind() }
        }
        if (foregroundStarted) {
            runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
            foregroundStarted = false
        }
        runCatching { NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID) }
        super.onDestroy()
    }

    private fun handleStartAction() {
        val state = coordinator.runtimeState.value
        startForegroundWithNotification(buildNotification(state))
        if (!state.hasActiveOverlayWork) {
            // Run finished/failed before ACTION_START was delivered: avoid stranding a zombie
            // service and stuck RUNNING overlay.
            handleRunEnded()
            return
        }
        showOverlay(OverlayMode.RUNNING)
        startObservingRuntimeState()
    }

    private fun handleEnableFloatingBallAction() {
        overlayPreferencesRepository.setFloatingBallEnabled(true)
        val state = coordinator.runtimeState.value
        if (state.isRunning) {
            startForegroundWithNotification(buildNotification(state))
            showOverlay(OverlayMode.RUNNING)
        } else {
            startForegroundWithNotification(buildStandbyNotification())
            showOverlay(OverlayMode.FLOATING_BALL)
        }
        startObservingRuntimeState()
    }

    private fun handleDisableFloatingBallAction() {
        overlayPreferencesRepository.setFloatingBallEnabled(false)
        val state = coordinator.runtimeState.value
        if (state.isRunning) {
            if (!foregroundStarted) {
                startForegroundWithNotification(buildNotification(state))
            }
            showOverlay(OverlayMode.RUNNING)
            if (stateObserverJob == null) {
                startObservingRuntimeState()
            }
        } else {
            if (!foregroundStarted) {
                startForegroundWithNotification(buildStandbyNotification())
            }
            stopCleanly()
        }
    }

    private fun handleRunFinishedAction() {
        val state = coordinator.runtimeState.value
        if (state.hasActiveOverlayWork) {
            if (!foregroundStarted) {
                startForegroundWithNotification(buildNotification(state))
            }
            return
        }
        handleRunEnded()
    }

    private fun handleRunEnded() {
        if (overlayPreferencesRepository.floatingBallEnabled.value) {
            enterFloatingBallStandby()
        } else {
            // Satisfy Android 12+ startForegroundService() contract even if stopping immediately.
            ensureForegroundIfNeeded()
            stopCleanly()
        }
    }

    private fun enterFloatingBallStandby() {
        notificationUpdateGate.reset()
        val standbyNotification = buildStandbyNotification()
        if (!foregroundStarted) {
            startForegroundWithNotification(standbyNotification)
        } else {
            notifyNotification(standbyNotification)
        }
        showOverlay(OverlayMode.FLOATING_BALL)
        if (stateObserverJob == null) {
            startObservingRuntimeState()
        }
    }

    private fun showOverlay(mode: OverlayMode) {
        overlayManager.show(
            stateFlow = coordinator.runtimeState,
            previewBytesFlow = coordinator.virtualDisplayPreviewBytes,
            onSubmitCommand = { text, selectedMcpIds ->
                coordinator.startRun(
                    sessionId = null,
                    rawText = text,
                    activeMcpServerIds = selectedMcpIds,
                )
            },
            onRunMacroSkill = { skill, selectedMcpIds ->
                coordinator.startSkillMacro(
                    skill = skill,
                    sessionId = null,
                    activeMcpServerIds = selectedMcpIds,
                )
            },
            onTogglePause = { coordinator.togglePause() },
            onEmergencyStop = { handleEmergencyStop() },
            onApprove = { coordinator.respondApproval(approved = true) },
            onDeny = { coordinator.respondApproval(approved = false) },
            onTakeoverResume = { coordinator.respondTakeover(resumed = true) },
            onTakeoverCancel = { coordinator.respondTakeover(resumed = false) },
            onBringToMainScreen = { coordinator.bringTargetAppToMainScreen() },
            onRefreshVirtualPreview = { coordinator.refreshVirtualDisplayPreview() },
            onDisconnectPhoneMcp = { coordinator.disconnectPhoneMcpServer() },
            onDismissError = { coordinator.dismissError() },
            mode = mode,
        )
    }

    private fun ensureForegroundIfNeeded() {
        if (foregroundStarted) return
        val state = coordinator.runtimeState.value
        val notification = if (state.hasActiveOverlayWork) buildNotification(state) else buildStandbyNotification()
        startForegroundWithNotification(notification)
    }

    private fun startForegroundWithNotification(notification: Notification): Boolean {
        val hasMicPermission = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        val baseType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        val preferredType = if (hasMicPermission) {
            baseType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            baseType
        }
        return try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                preferredType,
            )
            foregroundStarted = true
            true
        } catch (_: SecurityException) {
            // Some OEMs/Android 14+ background policies reject adding FOREGROUND_SERVICE_TYPE_MICROPHONE
            // from background start states; fall back to specialUse-only FGS before degrading.
            if (preferredType != baseType) {
                try {
                    ServiceCompat.startForeground(
                        this,
                        NOTIFICATION_ID,
                        notification,
                        baseType,
                    )
                    foregroundStarted = true
                    return true
                } catch (_: Throwable) {
                    // Fall through to best-effort notification.
                }
            }
            foregroundStarted = false
            notifyNotification(notification)
            false
        } catch (_: Throwable) {
            // Android 12-15 may reject FGS starts from restricted background states or ROM policies.
            // Never crash: degrade to best-effort notification while keeping in-process execution alive.
            foregroundStarted = false
            notifyNotification(notification)
            false
        }
    }

    private fun startObservingRuntimeState() {
        stateObserverJob?.cancel()
        notificationUpdateGate.reset()
        stateObserverJob = lifecycleScope.launch {
            var observedActive = coordinator.runtimeState.value.hasActiveOverlayWork
            if (observedActive) {
                showOverlay(OverlayMode.RUNNING)
            }
            coordinator.runtimeState.collect { state ->
                if (state.hasActiveOverlayWork) {
                    observedActive = true
                    val snapshot = state.toNotificationSnapshot()
                    if (notificationUpdateGate.shouldNotify(snapshot, SystemClock.elapsedRealtime())) {
                        updateNotification(state)
                    }
                    val desired = OverlayModeReducer.resolveForRuntime(
                        current = overlayManager.overlayMode.value,
                        isRunning = true,
                        floatingBallEnabled = overlayPreferencesRepository.floatingBallEnabled.value,
                    )
                    if (overlayManager.overlayMode.value != desired) {
                        showOverlay(desired)
                    }
                } else if (observedActive) {
                    observedActive = false
                    handleRunEnded()
                }
            }
        }
    }

    private fun updateNotification(state: AgentRuntimeState) {
        notifyNotification(buildNotification(state))
    }

    private fun notifyNotification(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val manager = NotificationManagerCompat.from(this)
        if (!manager.areNotificationsEnabled()) return
        try {
            manager.notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // Ignored when notification permission is revoked concurrently.
        }
    }

    private fun handleEmergencyStop() {
        coordinator.emergencyStop(notifyService = false)
        if (overlayPreferencesRepository.floatingBallEnabled.value) {
            enterFloatingBallStandby()
        } else {
            stopCleanly()
        }
    }

    private fun stopCleanly() {
        val observer = stateObserverJob
        stateObserverJob = null
        observer?.cancel()
        overlayManager.hide()
        if (foregroundStarted) {
            runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
            foregroundStarted = false
        }
        runCatching { NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID) }
        stopSelf()
    }

    private fun buildNotification(state: AgentRuntimeState): Notification {
        val title = when {
            state.pendingApproval != null -> "Mobile Agent · 等待高危操作审批"
            state.pendingTakeover != null -> "Mobile Agent · 等待人工接管"
            state.isPaused -> "Mobile Agent · 任务已暂停"
            state.isRunning && state.displaySession.isVirtualDisplayActive ->
                "Mobile Agent · 后台虚拟屏 #${state.displaySession.displayId} 执行中"
            state.isRunning -> "Mobile Agent · 正在执行"
            state.phoneMcpStatus.isRunning -> "Mobile Agent · 手机 MCP Server 运行中"
            else -> "Mobile Agent · 任务已结束"
        }
        val stepPrefix = if (state.stepCount > 0) "第 ${state.stepCount} 步 · " else ""
        val body = when {
            state.pendingApproval != null ->
                "${stepPrefix}等待确认：${state.pendingApproval.toolName}"

            state.pendingTakeover != null ->
                "${stepPrefix}${state.pendingTakeover.reason}"

            state.phoneMcpStatus.isRunning && !state.isRunning ->
                state.phoneMcpStatus.activeToolCall?.let { "远程 MCP 调用中：$it" }
                    ?: (state.phoneMcpStatus.endpointUrl ?: "监听端口 :${state.phoneMcpStatus.port}")

            state.statusMessage.isNotBlank() -> "$stepPrefix${state.statusMessage}"
            else -> state.agentState.name
        }

        val contentIntent = PendingIntent.getActivity(
            this,
            REQUEST_CONTENT,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val pauseIntent = PendingIntent.getService(
            this,
            REQUEST_TOGGLE_PAUSE,
            Intent(this, AgentForegroundService::class.java).setAction(ACTION_TOGGLE_PAUSE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            REQUEST_EMERGENCY_STOP,
            Intent(this, AgentForegroundService::class.java).setAction(ACTION_EMERGENCY_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val pauseLabel = if (state.isPaused) "继续" else "暂停"
        val pauseIcon = if (state.isPaused) {
            R.drawable.ic_notification_play
        } else {
            R.drawable.ic_notification_pause
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_agent)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setAutoCancel(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(contentIntent)
            .addAction(pauseIcon, pauseLabel, pauseIntent)
            .addAction(R.drawable.ic_notification_stop, "急停", stopIntent)
            .build()
    }

    private fun buildStandbyNotification(): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            REQUEST_CONTENT,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val disableIntent = PendingIntent.getService(
            this,
            REQUEST_DISABLE_BALL,
            Intent(this, AgentForegroundService::class.java).setAction(ACTION_DISABLE_FLOATING_BALL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val body = "点击悬浮球可快速输入文字或按住语音下达指令"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_agent)
            .setContentTitle("Mobile Agent · 悬浮球已开启")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setAutoCancel(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(contentIntent)
            .addAction(R.drawable.ic_notification_agent, "打开主界面", contentIntent)
            .addAction(R.drawable.ic_notification_stop, "关闭悬浮球", disableIntent)
            .build()
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "操屏任务执行",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "显示跨应用任务执行进度及暂停/急停控制，以及悬浮球待命状态"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        const val ACTION_START = "com.mobileagent.app.action.START_EXECUTION"
        const val ACTION_STOP = "com.mobileagent.app.action.STOP_EXECUTION"
        const val ACTION_TOGGLE_PAUSE = "com.mobileagent.app.action.TOGGLE_PAUSE"
        const val ACTION_EMERGENCY_STOP = "com.mobileagent.app.action.EMERGENCY_STOP"
        const val ACTION_ENABLE_FLOATING_BALL = "com.mobileagent.app.action.ENABLE_FLOATING_BALL"
        const val ACTION_DISABLE_FLOATING_BALL = "com.mobileagent.app.action.DISABLE_FLOATING_BALL"
        const val ACTION_RUN_FINISHED = "com.mobileagent.app.action.RUN_FINISHED"
        const val ACTION_PHONE_MCP_STARTED = "com.mobileagent.app.action.PHONE_MCP_STARTED"
        const val ACTION_PHONE_MCP_STOPPED = "com.mobileagent.app.action.PHONE_MCP_STOPPED"
        const val ACTION_DISCONNECT_PHONE_MCP = "com.mobileagent.app.action.DISCONNECT_PHONE_MCP"
        const val ACTION_REFRESH_FGS_TYPE = "com.mobileagent.app.action.REFRESH_FGS_TYPE"
        const val CHANNEL_ID = "mobile_agent_execution"
        const val NOTIFICATION_ID = 2001

        @Volatile
        private var isServiceAlive: Boolean = false

        private const val REQUEST_CONTENT = 2001
        private const val REQUEST_TOGGLE_PAUSE = 2002
        private const val REQUEST_EMERGENCY_STOP = 2003
        private const val REQUEST_DISABLE_BALL = 2004

        fun refreshForegroundServiceTypeIfRunning(context: Context) {
            if (!isServiceAlive) return
            val appContext = context.applicationContext
            val intent = Intent(appContext, AgentForegroundService::class.java)
                .setAction(ACTION_REFRESH_FGS_TYPE)
            runCatching { appContext.startService(intent) }
        }

        fun start(context: Context): Boolean {
            val appContext = context.applicationContext
            val intent = Intent(appContext, AgentForegroundService::class.java).setAction(ACTION_START)
            return startForegroundServiceSafely(appContext, intent)
        }

        fun stop(context: Context) {
            val appContext = context.applicationContext
            try {
                appContext.stopService(Intent(appContext, AgentForegroundService::class.java))
            } catch (_: Throwable) {
                // Service was already stopped.
            }
        }

        fun enableFloatingBall(context: Context) {
            val appContext = context.applicationContext
            updateFloatingBallPreference(appContext, true)
            val intent = Intent(appContext, AgentForegroundService::class.java)
                .setAction(ACTION_ENABLE_FLOATING_BALL)
            if (!startForegroundServiceSafely(appContext, intent)) {
                updateFloatingBallPreference(appContext, false)
            }
        }

        fun disableFloatingBall(context: Context) {
            val appContext = context.applicationContext
            updateFloatingBallPreference(appContext, false)
            if (!isServiceAlive) {
                return
            }
            val intent = Intent(appContext, AgentForegroundService::class.java)
                .setAction(ACTION_DISABLE_FLOATING_BALL)
            if (!startForegroundServiceSafely(appContext, intent)) {
                stop(appContext)
            }
        }

        fun onPhoneMcpServerStarted(context: Context) {
            val appContext = context.applicationContext
            val intent = Intent(appContext, AgentForegroundService::class.java)
                .setAction(ACTION_PHONE_MCP_STARTED)
            startForegroundServiceSafely(appContext, intent)
        }

        fun onPhoneMcpServerStopped(context: Context) {
            onRunFinished(context)
        }

        fun onRunFinished(context: Context) {
            val appContext = context.applicationContext
            val keepForMcp = runCatching {
                GlobalContext.get()
                    .get<com.mobileagent.app.runtime.PhoneMcpServerManager>()
                    .status.value.isRunning
            }.getOrDefault(false)
            val floatingBallEnabled = runCatching {
                GlobalContext.get()
                    .get<OverlayPreferencesRepository>()
                    .floatingBallEnabled.value
            }.getOrDefault(false)
            if (!floatingBallEnabled && !keepForMcp) {
                stop(appContext)
                return
            }
            if (!isServiceAlive) {
                return
            }
            val intent = Intent(appContext, AgentForegroundService::class.java)
                .setAction(ACTION_RUN_FINISHED)
            startForegroundServiceSafely(appContext, intent)
        }

        private fun startForegroundServiceSafely(appContext: Context, intent: Intent): Boolean {
            return try {
                ContextCompat.startForegroundService(appContext, intent)
                true
            } catch (_: Throwable) {
                // Fallback to regular startService if FGS start is restricted from background.
                runCatching {
                    appContext.startService(intent)
                    true
                }.getOrDefault(false)
            }
        }

        private fun updateFloatingBallPreference(context: Context, enabled: Boolean) {
            runCatching {
                GlobalContext.get()
                    .get<OverlayPreferencesRepository>()
                    .setFloatingBallEnabled(enabled)
            }
            MobileAgentTileService.requestTileRefresh(context)
        }
    }
}
