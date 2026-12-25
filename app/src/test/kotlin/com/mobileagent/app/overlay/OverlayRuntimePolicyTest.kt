package com.mobileagent.app.overlay

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayRuntimePolicyTest {

    @Test
    fun focusPolicyKeepsFloatingBallAndRunningStrictlyNonFocusable() {
        assertFalse(OverlayWindowFocusPolicy.isFocusable(OverlayMode.FLOATING_BALL, hidden = false))
        assertFalse(OverlayWindowFocusPolicy.isFocusable(OverlayMode.RUNNING, hidden = false))
        assertFalse(OverlayWindowFocusPolicy.isFocusable(OverlayMode.HIDDEN, hidden = false))
        assertTrue(OverlayWindowFocusPolicy.isFocusable(OverlayMode.QUICK_INPUT, hidden = false))

        // While hidden for screenshot/gesture avoidance, even QUICK_INPUT must be non-focusable and non-touchable.
        assertFalse(OverlayWindowFocusPolicy.isFocusable(OverlayMode.QUICK_INPUT, hidden = true))
        assertFalse(OverlayWindowFocusPolicy.isTouchable(OverlayMode.QUICK_INPUT, hidden = true))
        assertFalse(OverlayWindowFocusPolicy.isTouchable(OverlayMode.RUNNING, hidden = true))
        assertFalse(OverlayWindowFocusPolicy.watchesOutsideTouch(OverlayMode.QUICK_INPUT, hidden = true))

        assertTrue(OverlayWindowFocusPolicy.isTouchable(OverlayMode.FLOATING_BALL, hidden = false))
        assertTrue(OverlayWindowFocusPolicy.isTouchable(OverlayMode.RUNNING, hidden = false))
        assertTrue(OverlayWindowFocusPolicy.watchesOutsideTouch(OverlayMode.QUICK_INPUT, hidden = false))
        assertFalse(OverlayWindowFocusPolicy.watchesOutsideTouch(OverlayMode.FLOATING_BALL, hidden = false))
        assertFalse(OverlayWindowFocusPolicy.watchesOutsideTouch(OverlayMode.RUNNING, hidden = false))

        assertTrue(OverlayWindowFocusPolicy.isNotTouchModal(OverlayMode.QUICK_INPUT, hidden = false))
        assertFalse(OverlayWindowFocusPolicy.isNotTouchModal(OverlayMode.QUICK_INPUT, hidden = true))
        assertFalse(OverlayWindowFocusPolicy.isNotTouchModal(OverlayMode.FLOATING_BALL, hidden = false))
        assertFalse(OverlayWindowFocusPolicy.isNotTouchModal(OverlayMode.RUNNING, hidden = false))

        assertTrue(OverlayWindowFocusPolicy.shouldFitImeInsets(OverlayMode.QUICK_INPUT, hidden = false))
        assertFalse(OverlayWindowFocusPolicy.shouldFitImeInsets(OverlayMode.QUICK_INPUT, hidden = true))
        assertFalse(OverlayWindowFocusPolicy.shouldFitImeInsets(OverlayMode.FLOATING_BALL, hidden = false))
        assertFalse(OverlayWindowFocusPolicy.shouldFitImeInsets(OverlayMode.RUNNING, hidden = false))

        InAppDialogHostTracker.setChatDialogHostActive(true)
        assertTrue(InAppDialogHostTracker.chatDialogHostActive.value)
        InAppDialogHostTracker.setChatDialogHostActive(false)
        assertFalse(InAppDialogHostTracker.chatDialogHostActive.value)

        assertTrue(
            OverlayWindowFocusPolicy.shouldDismissImeOnTransition(
                from = OverlayMode.QUICK_INPUT,
                to = OverlayMode.FLOATING_BALL,
            ),
        )
        assertTrue(
            OverlayWindowFocusPolicy.shouldDismissImeOnTransition(
                from = OverlayMode.QUICK_INPUT,
                to = OverlayMode.RUNNING,
            ),
        )
        assertTrue(
            OverlayWindowFocusPolicy.shouldDismissImeOnTransition(
                from = OverlayMode.QUICK_INPUT,
                to = OverlayMode.HIDDEN,
            ),
        )
        assertFalse(
            OverlayWindowFocusPolicy.shouldDismissImeOnTransition(
                from = OverlayMode.FLOATING_BALL,
                to = OverlayMode.QUICK_INPUT,
            ),
        )
    }

    @Test
    fun avoidanceGateMarksHiddenBeforeHideSettleCompletesAndRestoresOnException() = runTest {
        var hideCount = 0
        var restoreCount = 0
        var hiddenSeenInsideOnHide = false
        lateinit var gate: OverlayAvoidanceGate
        gate = OverlayAvoidanceGate(
            onHide = {
                hideCount++
                hiddenSeenInsideOnHide = gate.isHidden
                delay(50)
            },
            onRestore = {
                restoreCount++
            },
        )

        val thrown = runCatching {
            gate.withHidden {
                assertTrue(gate.isHidden)
                throw IllegalStateException("simulated gesture failure")
            }
        }.exceptionOrNull()

        assertTrue(thrown is IllegalStateException)
        assertTrue("isHidden must already be true while onHide settles", hiddenSeenInsideOnHide)
        assertFalse("overlay must be restored after exception", gate.isHidden)
        assertEquals(1, hideCount)
        assertEquals(1, restoreCount)
    }

    @Test
    fun avoidanceGateRestoresOnCoroutineCancellationAndHandlesNestedCalls() = runTest {
        var hideCount = 0
        var restoreCount = 0
        val actionEntered = CompletableDeferred<Unit>()
        val gate = OverlayAvoidanceGate(
            onHide = { hideCount++ },
            onRestore = { restoreCount++ },
        )

        val job = launch {
            gate.withHidden {
                actionEntered.complete(Unit)
                delay(10_000)
            }
        }
        actionEntered.await()
        assertTrue(gate.isHidden)
        job.cancel(CancellationException("emergency stop"))
        job.join()

        assertFalse("overlay must be restored after cancellation", gate.isHidden)
        assertEquals(1, hideCount)
        assertEquals(1, restoreCount)

        // Nested/concurrent avoidance must hide once and restore once when the last caller exits.
        val firstReady = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val d1 = async {
            gate.withHidden {
                firstReady.complete(Unit)
                releaseFirst.await()
            }
        }
        firstReady.await()
        val d2 = async {
            gate.withHidden {
                assertTrue(gate.isHidden)
            }
        }
        d2.await()
        assertTrue("still hidden while first action is active", gate.isHidden)
        assertEquals(1, restoreCount)
        releaseFirst.complete(Unit)
        d1.await()
        assertFalse(gate.isHidden)
        assertEquals(2, hideCount)
        assertEquals(2, restoreCount)
    }

    @Test
    fun clampRunningPositionKeepsStatusPillReachableOnScreen() {
        val (leftX, topY) = OverlayEdgeSnapper.clampRunningPosition(
            x = -2000,
            y = -100,
            screenWidth = 1080,
            screenHeight = 2400,
            viewWidth = 360,
            viewHeight = 120,
            topMargin = 80,
            bottomMargin = 160,
        )
        assertEquals(-360, leftX)
        assertEquals(80, topY)

        val (rightX, bottomY) = OverlayEdgeSnapper.clampRunningPosition(
            x = 2000,
            y = 5000,
            screenWidth = 1080,
            screenHeight = 2400,
            viewWidth = 360,
            viewHeight = 120,
            topMargin = 80,
            bottomMargin = 160,
        )
        assertEquals(360, rightX)
        assertEquals(2120, bottomY)
    }
}
