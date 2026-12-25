package com.mobileagent.app.overlay

import org.junit.Test
import kotlin.test.assertEquals

class OverlayGeometryTest {

    @Test
    fun clampPositionKeepsViewInsideScreenAndMargins() {
        val (x1, y1) = OverlayEdgeSnapper.clampPosition(
            x = -30,
            y = 10,
            screenWidth = 1080,
            screenHeight = 2400,
            viewWidth = 150,
            viewHeight = 150,
            topMargin = 100,
            bottomMargin = 200,
        )
        assertEquals(0, x1)
        assertEquals(100, y1)

        val (x2, y2) = OverlayEdgeSnapper.clampPosition(
            x = 2000,
            y = 4000,
            screenWidth = 1080,
            screenHeight = 2400,
            viewWidth = 150,
            viewHeight = 150,
            topMargin = 100,
            bottomMargin = 200,
        )
        assertEquals(930, x2)
        assertEquals(2050, y2)
    }

    @Test
    fun snapToNearestEdgeUsesCenterXAndEdgeMargin() {
        val left = OverlayEdgeSnapper.snapToNearestEdge(
            currentX = 100,
            currentY = 500,
            screenWidth = 1080,
            screenHeight = 2400,
            viewWidth = 150,
            viewHeight = 150,
            edgeMarginPx = 12,
            topMargin = 40,
            bottomMargin = 80,
        )
        assertEquals(SnapEdge.LEFT, left.edge)
        assertEquals(12, left.x)
        assertEquals(500, left.y)

        val right = OverlayEdgeSnapper.snapToNearestEdge(
            currentX = 600,
            currentY = 500,
            screenWidth = 1080,
            screenHeight = 2400,
            viewWidth = 150,
            viewHeight = 150,
            edgeMarginPx = 12,
            topMargin = 40,
            bottomMargin = 80,
        )
        assertEquals(SnapEdge.RIGHT, right.edge)
        assertEquals(918, right.x)
    }

    @Test
    fun snapToNearestEdgeClampsYIntoScreenMargins() {
        val top = OverlayEdgeSnapper.snapToNearestEdge(
            currentX = 900,
            currentY = -50,
            screenWidth = 1080,
            screenHeight = 2400,
            viewWidth = 150,
            viewHeight = 150,
            topMargin = 40,
            bottomMargin = 80,
        )
        assertEquals(40, top.y)

        val bottom = OverlayEdgeSnapper.snapToNearestEdge(
            currentX = 900,
            currentY = 2350,
            screenWidth = 1080,
            screenHeight = 2400,
            viewWidth = 150,
            viewHeight = 150,
            topMargin = 40,
            bottomMargin = 80,
        )
        assertEquals(2170, bottom.y)
    }

    @Test
    fun modeReducerHandlesRuntimeAndFloatingBallLifecycle() {
        assertEquals(
            OverlayMode.RUNNING,
            OverlayModeReducer.resolveForRuntime(
                current = OverlayMode.FLOATING_BALL,
                isRunning = true,
                floatingBallEnabled = true,
            ),
        )
        assertEquals(
            OverlayMode.FLOATING_BALL,
            OverlayModeReducer.resolveForRuntime(
                current = OverlayMode.RUNNING,
                isRunning = false,
                floatingBallEnabled = true,
            ),
        )
        assertEquals(
            OverlayMode.HIDDEN,
            OverlayModeReducer.resolveForRuntime(
                current = OverlayMode.RUNNING,
                isRunning = false,
                floatingBallEnabled = false,
            ),
        )
        assertEquals(
            OverlayMode.HIDDEN,
            OverlayModeReducer.resolveForRuntime(
                current = OverlayMode.QUICK_INPUT,
                isRunning = false,
                floatingBallEnabled = false,
            ),
        )
        assertEquals(
            OverlayMode.QUICK_INPUT,
            OverlayModeReducer.resolveForRuntime(
                current = OverlayMode.QUICK_INPUT,
                isRunning = false,
                floatingBallEnabled = true,
            ),
        )
        assertEquals(
            OverlayMode.FLOATING_BALL,
            OverlayModeReducer.resolveForRuntime(
                current = OverlayMode.HIDDEN,
                isRunning = false,
                floatingBallEnabled = true,
            ),
        )
    }

    @Test
    fun modeReducerTapAndCollapse() {
        assertEquals(OverlayMode.QUICK_INPUT, OverlayModeReducer.onBallTap())
        assertEquals(OverlayMode.FLOATING_BALL, OverlayModeReducer.onCollapseQuickInput(true))
        assertEquals(OverlayMode.HIDDEN, OverlayModeReducer.onCollapseQuickInput(false))
    }
}
