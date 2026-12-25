package com.mobileagent.app.overlay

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
