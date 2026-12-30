package com.mobileagent.app.service

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.service.quicksettings.PendingIntentActivityWrapper
import androidx.core.service.quicksettings.TileServiceCompat
import com.mobileagent.app.MainActivity
import com.mobileagent.app.runtime.AgentExecutionCoordinator
import com.mobileagent.core.data.repository.OverlayPreferencesRepository
import org.koin.core.context.GlobalContext

/**
 * Android Quick Settings Tile allowing 1-tap toggle of Mobile Agent's edge-docked floating ball
 * from anywhere in the OS without returning to the launcher.
 */
class MobileAgentTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTileState()
    }

    override fun onTileAdded() {
        super.onTileAdded()
        refreshTileState()
    }

    override fun onClick() {
        super.onClick()
        val prefs = resolveOverlayPrefs()
        val isBallEnabled = prefs?.floatingBallEnabled?.value == true
        if (isBallEnabled) {
            AgentForegroundService.disableFloatingBall(this)
            refreshTileState()
            return
        }

        if (Settings.canDrawOverlays(this)) {
            AgentForegroundService.enableFloatingBall(this)
            refreshTileState()
        } else {
            // Open MainActivity so the user can grant overlay permission directly.
            val launchIntent = Intent(this, MainActivity::class.java).apply {
                action = MainActivity.ACTION_TOGGLE_FLOATING_BALL
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val wrapper = PendingIntentActivityWrapper(
                this,
                TILE_REQUEST_CODE,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT,
                false,
            )
            TileServiceCompat.startActivityAndCollapse(this, wrapper)
        }
    }

    private fun refreshTileState() {
        val tile = qsTile ?: return
        val isBallEnabled = resolveOverlayPrefs()?.floatingBallEnabled?.value == true
        val isRunning = resolveCoordinator()?.runtimeState?.value?.isRunning == true
        tile.state = if (isBallEnabled || isRunning) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = when {
            isRunning -> "任务运行中"
            isBallEnabled -> "悬浮球已开启"
            else -> "点击开启悬浮球"
        }
        tile.updateTile()
    }

    private fun resolveOverlayPrefs(): OverlayPreferencesRepository? =
        runCatching { GlobalContext.get().get<OverlayPreferencesRepository>() }.getOrNull()

    private fun resolveCoordinator(): AgentExecutionCoordinator? =
        runCatching { GlobalContext.get().get<AgentExecutionCoordinator>() }.getOrNull()

    companion object {
        private const val TILE_REQUEST_CODE = 4201

        fun requestTileRefresh(context: Context) {
            runCatching {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, MobileAgentTileService::class.java),
                )
            }
        }
    }
}
