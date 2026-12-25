package com.mobileagent.app.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.mobileagent.app.R
import com.mobileagent.app.runtime.AgentRuntimeState
import com.mobileagent.automation.OverlayAvoidanceController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Owns the application-overlay [ComposeView] shown while an agent run is in progress and also
 * implements [OverlayAvoidanceController] so screenshots and gestures never capture or hit the
 * overlay itself.
 */
class RuntimeOverlayManager(context: Context) : OverlayAvoidanceController {

    private val appContext = context.applicationContext
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val hiddenMutex = Mutex()
    private var hiddenDepth = 0

    // All view/WindowManager fields are only touched on the main thread.
    private var windowManager: WindowManager? = null
    private var composeView: ComposeView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var viewTreeOwner: OverlayViewTreeOwner? = null

    fun show(
        stateFlow: StateFlow<AgentRuntimeState>,
        onTogglePause: () -> Unit,
        onEmergencyStop: () -> Unit,
        onApprove: () -> Unit,
        onDeny: () -> Unit,
        onTakeoverResume: () -> Unit,
        onTakeoverCancel: () -> Unit,
    ) {
        mainScope.launch {
            if (!Settings.canDrawOverlays(appContext)) return@launch
            detachOverlayInternal()
            attachOverlayInternal(
                stateFlow = stateFlow,
                onTogglePause = onTogglePause,
                onEmergencyStop = onEmergencyStop,
                onApprove = onApprove,
                onDeny = onDeny,
                onTakeoverResume = onTakeoverResume,
                onTakeoverCancel = onTakeoverCancel,
            )
        }
    }

    fun hide() {
        mainScope.launch {
            detachOverlayInternal()
        }
    }

    override suspend fun <T> withHiddenForAction(block: suspend () -> T): T {
        hiddenMutex.withLock {
            if (hiddenDepth == 0) {
                // Keep the hide transition non-cancellable so a cancelled caller can never leave
                // the overlay stuck in GONE / FLAG_NOT_TOUCHABLE state.
                withContext(NonCancellable) {
                    setOverlayHidden(true)
                }
            }
            hiddenDepth++
        }
        try {
            return block()
        } finally {
            withContext(NonCancellable) {
                hiddenMutex.withLock {
                    if (hiddenDepth > 0) {
                        hiddenDepth--
                        if (hiddenDepth == 0) {
                            setOverlayHidden(false)
                        }
                    }
                }
            }
        }
    }

    private fun attachOverlayInternal(
        stateFlow: StateFlow<AgentRuntimeState>,
        onTogglePause: () -> Unit,
        onEmergencyStop: () -> Unit,
        onApprove: () -> Unit,
        onDeny: () -> Unit,
        onTakeoverResume: () -> Unit,
        onTakeoverCancel: () -> Unit,
    ) {
        if (!Settings.canDrawOverlays(appContext)) return
        val wm = appContext.getSystemService(WindowManager::class.java) ?: return

        val owner = OverlayViewTreeOwner()
        val themedContext = ContextThemeWrapper(appContext, R.style.Theme_MobileAgent)
        val view = ComposeView(themedContext).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent {
                RuntimeOverlayContent(
                    stateFlow = stateFlow,
                    onTogglePause = onTogglePause,
                    onEmergencyStop = onEmergencyStop,
                    onApprove = onApprove,
                    onDeny = onDeny,
                    onTakeoverResume = onTakeoverResume,
                    onTakeoverCancel = onTakeoverCancel,
                    onDrag = { dx, dy -> moveOverlayBy(dx, dy) },
                )
            }
        }

        val density = appContext.resources.displayMetrics.density
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = (72 * density).toInt()
        }

        try {
            wm.addView(view, params)
        } catch (_: Throwable) {
            owner.destroy()
            return
        }
        windowManager = wm
        composeView = view
        layoutParams = params
        viewTreeOwner = owner
    }

    private fun detachOverlayInternal() {
        val view = composeView
        val wm = windowManager
        composeView = null
        windowManager = null
        layoutParams = null
        if (view != null && wm != null) {
            try {
                wm.removeViewImmediate(view)
            } catch (_: Throwable) {
                try {
                    wm.removeView(view)
                } catch (_: Throwable) {
                    // Window was already removed by the system.
                }
            }
        }
        viewTreeOwner?.destroy()
        viewTreeOwner = null
    }

    private fun moveOverlayBy(dx: Float, dy: Float) {
        val view = composeView ?: return
        val params = layoutParams ?: return
        val wm = windowManager ?: return
        params.x += dx.toInt()
        params.y = (params.y + dy.toInt()).coerceAtLeast(0)
        try {
            wm.updateViewLayout(view, params)
        } catch (_: Throwable) {
            // Ignore layout updates racing with window removal.
        }
    }

    private suspend fun setOverlayHidden(hidden: Boolean): Boolean =
        withContext(Dispatchers.Main.immediate) {
            val view = composeView ?: return@withContext false
            val params = layoutParams ?: return@withContext false
            val wm = windowManager ?: return@withContext false
            if (hidden) {
                view.visibility = View.GONE
                params.flags = params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                try {
                    wm.updateViewLayout(view, params)
                } catch (_: Throwable) {
                    // Window may be mid-detach; nothing else to hide.
                }
                // Let the window compositor finish removing the overlay frame before the action.
                delay(OVERLAY_HIDE_SETTLE_DELAY_MS)
                true
            } else {
                params.flags = params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                view.visibility = View.VISIBLE
                try {
                    wm.updateViewLayout(view, params)
                } catch (_: Throwable) {
                    // Window may have been detached while the action was running.
                }
                true
            }
        }

    private companion object {
        const val OVERLAY_HIDE_SETTLE_DELAY_MS = 80L
    }
}

internal class OverlayViewTreeOwner :
    LifecycleOwner,
    ViewModelStoreOwner,
    SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateRegistryController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle
        get() = lifecycleRegistry

    override val viewModelStore: ViewModelStore = ViewModelStore()

    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateRegistryController.savedStateRegistry

    init {
        savedStateRegistryController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
    }

    fun destroy() {
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        viewModelStore.clear()
    }
}
