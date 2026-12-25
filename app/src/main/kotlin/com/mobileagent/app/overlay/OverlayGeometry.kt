package com.mobileagent.app.overlay

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class OverlayMode {
    HIDDEN,
    FLOATING_BALL,
    QUICK_INPUT,
    RUNNING,
}

enum class SnapEdge {
    LEFT,
    RIGHT,
}

data class BallAnchor(
    val edge: SnapEdge,
    val x: Int,
    val y: Int,
)

/**
 * Pure-Kotlin policy governing WindowManager focusability and touchability flags for every
 * overlay mode. Ensures FLOATING_BALL and RUNNING strictly keep FLAG_NOT_FOCUSABLE (never stealing
 * focus or IME from the underlying app), and ONLY QUICK_INPUT becomes focusable while visible.
 */
object OverlayWindowFocusPolicy {
    fun isFocusable(mode: OverlayMode, hidden: Boolean): Boolean =
        !hidden && mode == OverlayMode.QUICK_INPUT

    fun isTouchable(mode: OverlayMode, hidden: Boolean): Boolean =
        !hidden && mode != OverlayMode.HIDDEN

    fun watchesOutsideTouch(mode: OverlayMode, hidden: Boolean): Boolean =
        !hidden && mode == OverlayMode.QUICK_INPUT

    /**
     * Required alongside [watchesOutsideTouch] on focusable overlay windows: without
     * FLAG_NOT_TOUCH_MODAL, Android treats a focusable window as touch-modal and never delivers
     * MotionEvent.ACTION_OUTSIDE when tapping outside the quick-input sheet.
     */
    fun isNotTouchModal(mode: OverlayMode, hidden: Boolean): Boolean =
        !hidden && mode == OverlayMode.QUICK_INPUT

    fun shouldFitImeInsets(mode: OverlayMode, hidden: Boolean): Boolean =
        !hidden && mode == OverlayMode.QUICK_INPUT

    fun shouldDismissImeOnTransition(from: OverlayMode, to: OverlayMode): Boolean =
        from == OverlayMode.QUICK_INPUT && to != OverlayMode.QUICK_INPUT
}

/**
 * Tracks whether the in-app [ChatScreen] is currently resumed and hosting full-featured approval /
 * human-takeover dialogs so the system overlay does not render a duplicate card on top of it.
 */
object InAppDialogHostTracker {
    private val _chatDialogHostActive = MutableStateFlow(false)
    val chatDialogHostActive: StateFlow<Boolean> = _chatDialogHostActive.asStateFlow()

    fun setChatDialogHostActive(active: Boolean) {
        _chatDialogHostActive.value = active
    }
}

/**
 * Reference-counted avoidance gate shared between screenshots and simulated gestures.
 *
 * Increments [hiddenDepth] BEFORE invoking [onHide] so concurrent mode updates on the main thread
 * during the hide settle window cannot accidentally unhide the overlay. Both hide and restore
 * transitions execute under [NonCancellable] so cancelled/throwing actions always restore the
 * overlay cleanly.
 */
class OverlayAvoidanceGate(
    private val onHide: suspend () -> Unit,
    private val onRestore: suspend () -> Unit,
) {
    private val mutex = Mutex()

    @Volatile
    private var hiddenDepth = 0

    val isHidden: Boolean
        get() = hiddenDepth > 0

    suspend fun <T> withHidden(block: suspend () -> T): T {
        mutex.withLock {
            val shouldHide = hiddenDepth == 0
            hiddenDepth++
            if (shouldHide) {
                try {
                    withContext(NonCancellable) {
                        onHide()
                    }
                } catch (t: Throwable) {
                    hiddenDepth--
                    throw t
                }
            }
        }
        try {
            return block()
        } finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    if (hiddenDepth > 0) {
                        hiddenDepth--
                        if (hiddenDepth == 0) {
                            onRestore()
                        }
                    }
                }
            }
        }
    }
}

object OverlayEdgeSnapper {
    fun clampPosition(
        x: Int,
        y: Int,
        screenWidth: Int,
        screenHeight: Int,
        viewWidth: Int,
        viewHeight: Int,
        topMargin: Int = 0,
        bottomMargin: Int = 0,
    ): Pair<Int, Int> {
        val maxX = (screenWidth - viewWidth).coerceAtLeast(0)
        val maxY = (screenHeight - viewHeight - bottomMargin).coerceAtLeast(topMargin)
        return x.coerceIn(0, maxX) to y.coerceIn(topMargin, maxY)
    }

    /**
     * Clamps the running status pill (which uses Gravity.TOP | Gravity.CENTER_HORIZONTAL where
     * x = 0 is horizontally centered) so the user can never drag the emergency-stop button off
     * screen.
     */
    fun clampRunningPosition(
        x: Int,
        y: Int,
        screenWidth: Int,
        screenHeight: Int,
        viewWidth: Int,
        viewHeight: Int,
        topMargin: Int = 0,
        bottomMargin: Int = 0,
    ): Pair<Int, Int> {
        val maxHalfOffsetX = ((screenWidth - viewWidth) / 2).coerceAtLeast(0)
        val maxY = (screenHeight - viewHeight - bottomMargin).coerceAtLeast(topMargin)
        return x.coerceIn(-maxHalfOffsetX, maxHalfOffsetX) to y.coerceIn(topMargin, maxY)
    }

    fun snapToNearestEdge(
        currentX: Int,
        currentY: Int,
        screenWidth: Int,
        screenHeight: Int,
        viewWidth: Int,
        viewHeight: Int,
        edgeMarginPx: Int = 0,
        topMargin: Int = 0,
        bottomMargin: Int = 0,
    ): BallAnchor {
        val centerX = currentX + viewWidth / 2
        val edge = if (centerX < screenWidth / 2) SnapEdge.LEFT else SnapEdge.RIGHT
        val x = if (edge == SnapEdge.LEFT) {
            edgeMarginPx.coerceAtLeast(0)
        } else {
            (screenWidth - viewWidth - edgeMarginPx).coerceAtLeast(0)
        }
        val maxY = (screenHeight - viewHeight - bottomMargin).coerceAtLeast(topMargin)
        val y = currentY.coerceIn(topMargin, maxY)
        return BallAnchor(edge = edge, x = x, y = y)
    }
}

object OverlayModeReducer {
    fun resolveForRuntime(
        current: OverlayMode,
        isRunning: Boolean,
        floatingBallEnabled: Boolean,
    ): OverlayMode = when {
        isRunning -> OverlayMode.RUNNING
        current == OverlayMode.RUNNING -> {
            if (floatingBallEnabled) OverlayMode.FLOATING_BALL else OverlayMode.HIDDEN
        }

        !floatingBallEnabled -> OverlayMode.HIDDEN
        current == OverlayMode.HIDDEN -> OverlayMode.FLOATING_BALL
        else -> current
    }

    fun onBallTap(): OverlayMode = OverlayMode.QUICK_INPUT

    fun onCollapseQuickInput(floatingBallEnabled: Boolean): OverlayMode =
        if (floatingBallEnabled) OverlayMode.FLOATING_BALL else OverlayMode.HIDDEN
}
