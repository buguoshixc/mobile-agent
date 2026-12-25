package com.mobileagent.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.mobileagent.app.MainActivity
import com.mobileagent.app.R
import com.mobileagent.app.overlay.RuntimeOverlayManager
import com.mobileagent.app.runtime.AgentExecutionCoordinator
import com.mobileagent.app.runtime.AgentRuntimeState
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

/**
 * Keeps an agent run alive while the main Activity is backgrounded, mirrors live progress into an
 * ongoing notification with pause/emergency-stop actions, and owns the runtime overlay lifecycle.
 */
class AgentForegroundService : LifecycleService() {

    private val coordinator: AgentExecutionCoordinator by inject()
    private val overlayManager: RuntimeOverlayManager by inject()

    private var stateObserverJob: Job? = null
    private var foregroundStarted = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_START -> handleStartAction()
            ACTION_TOGGLE_PAUSE -> coordinator.togglePause()
            ACTION_EMERGENCY_STOP -> handleEmergencyStop()
            ACTION_STOP -> stopCleanly()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stateObserverJob?.cancel()
        stateObserverJob = null
        overlayManager.hide()
        if (foregroundStarted) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            foregroundStarted = false
        }
        runCatching { NotificationManagerCompat.from(this).cancel(NOTIFICATION_ID) }
        super.onDestroy()
    }

    private fun handleStartAction() {
        startForegroundWithNotification(buildNotification(coordinator.runtimeState.value))
        startObservingRuntimeState()
        overlayManager.show(
            stateFlow = coordinator.runtimeState,
            onTogglePause = { coordinator.togglePause() },
            onEmergencyStop = { handleEmergencyStop() },
            onApprove = { coordinator.respondApproval(approved = true) },
            onDeny = { coordinator.respondApproval(approved = false) },
            onTakeoverResume = { coordinator.respondTakeover(resumed = true) },
            onTakeoverCancel = { coordinator.respondTakeover(resumed = false) },
        )
    }

    private fun startForegroundWithNotification(notification: Notification) {
        val foregroundType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            foregroundType,
        )
        foregroundStarted = true
    }

    private fun startObservingRuntimeState() {
        stateObserverJob?.cancel()
        stateObserverJob = lifecycleScope.launch {
            var observedRunning = false
            coordinator.runtimeState.collect { state ->
                if (state.isRunning) {
                    observedRunning = true
                }
                updateNotification(state)
                if (!state.isRunning && observedRunning) {
                    stopCleanly()
                }
            }
        }
    }

    private fun updateNotification(state: AgentRuntimeState) {
        val notification = buildNotification(state)
        val manager = NotificationManagerCompat.from(this)
        if (!manager.areNotificationsEnabled()) return
        runCatching { manager.notify(NOTIFICATION_ID, notification) }
    }

    private fun handleEmergencyStop() {
        coordinator.emergencyStop()
        stopCleanly()
    }

    private fun stopCleanly() {
        val observer = stateObserverJob
        stateObserverJob = null
        observer?.cancel()
        overlayManager.hide()
        if (foregroundStarted) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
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
            state.isRunning -> "Mobile Agent · 正在执行"
            else -> "Mobile Agent · 任务已结束"
        }
        val stepPrefix = if (state.stepCount > 0) "第 ${state.stepCount} 步 · " else ""
        val body = when {
            state.pendingApproval != null ->
                "${stepPrefix}等待确认：${state.pendingApproval.toolName}"

            state.pendingTakeover != null ->
                "${stepPrefix}${state.pendingTakeover.reason}"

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

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "操屏任务执行",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "显示跨应用任务执行进度及暂停/急停控制"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        const val ACTION_START = "com.mobileagent.app.action.START_EXECUTION"
        const val ACTION_STOP = "com.mobileagent.app.action.STOP_EXECUTION"
        const val ACTION_TOGGLE_PAUSE = "com.mobileagent.app.action.TOGGLE_PAUSE"
        const val ACTION_EMERGENCY_STOP = "com.mobileagent.app.action.EMERGENCY_STOP"
        const val CHANNEL_ID = "mobile_agent_execution"
        const val NOTIFICATION_ID = 2001

        private const val REQUEST_CONTENT = 2001
        private const val REQUEST_TOGGLE_PAUSE = 2002
        private const val REQUEST_EMERGENCY_STOP = 2003

        fun start(context: Context) {
            val appContext = context.applicationContext
            val intent = Intent(appContext, AgentForegroundService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(appContext, intent)
        }

        fun stop(context: Context) {
            val appContext = context.applicationContext
            try {
                appContext.stopService(Intent(appContext, AgentForegroundService::class.java))
            } catch (_: Throwable) {
                // Service was already stopped.
            }
        }
    }
}
