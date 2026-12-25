package com.mobileagent.app.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceGesturePolicyTest {

    @Test
    fun detectsSwipeUpCancelThreshold() {
        assertFalse(VoiceGesturePolicy.isInSwipeCancelZone(deltaY = 0f, thresholdPx = 120f))
        assertFalse(VoiceGesturePolicy.isInSwipeCancelZone(deltaY = -119f, thresholdPx = 120f))
        assertTrue(VoiceGesturePolicy.isInSwipeCancelZone(deltaY = -120f, thresholdPx = 120f))
        assertTrue(VoiceGesturePolicy.isInSwipeCancelZone(deltaY = -200f, thresholdPx = 120f))
        assertFalse(VoiceGesturePolicy.isInSwipeCancelZone(deltaY = -200f, thresholdPx = 0f))
    }

    @Test
    fun resolvesReleaseOutcomesInPriorityOrder() {
        assertEquals(
            VoiceReleaseOutcome.CANCEL_BY_SYSTEM,
            VoiceGesturePolicy.resolveReleaseOutcome(
                holdDurationMs = 1_500L,
                inSwipeCancelZone = false,
                gestureCancelled = true,
            ),
        )
        assertEquals(
            VoiceReleaseOutcome.CANCEL_BY_SWIPE,
            VoiceGesturePolicy.resolveReleaseOutcome(
                holdDurationMs = 1_500L,
                inSwipeCancelZone = true,
                gestureCancelled = false,
            ),
        )
        assertEquals(
            VoiceReleaseOutcome.TOO_SHORT,
            VoiceGesturePolicy.resolveReleaseOutcome(
                holdDurationMs = VoiceGesturePolicy.MIN_HOLD_DURATION_MS - 1L,
                inSwipeCancelZone = false,
                gestureCancelled = false,
            ),
        )
        assertEquals(
            VoiceReleaseOutcome.COMPLETE,
            VoiceGesturePolicy.resolveReleaseOutcome(
                holdDurationMs = VoiceGesturePolicy.MIN_HOLD_DURATION_MS,
                inSwipeCancelZone = false,
                gestureCancelled = false,
            ),
        )
    }
}
