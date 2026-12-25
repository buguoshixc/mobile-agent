package com.mobileagent.app.voice

enum class VoiceReleaseOutcome {
    COMPLETE,
    CANCEL_BY_SWIPE,
    CANCEL_BY_SYSTEM,
    TOO_SHORT,
}

/**
 * Pure-Kotlin gesture decision policy for hold-to-talk voice controls across ChatScreen and the
 * quick-input floating overlay.
 */
object VoiceGesturePolicy {
    const val MIN_HOLD_DURATION_MS = 300L
    const val CANCEL_SLIDE_UP_THRESHOLD_DP = 64f

    fun isInSwipeCancelZone(deltaY: Float, thresholdPx: Float): Boolean =
        thresholdPx > 0f && deltaY <= -thresholdPx

    fun resolveReleaseOutcome(
        holdDurationMs: Long,
        inSwipeCancelZone: Boolean,
        gestureCancelled: Boolean,
    ): VoiceReleaseOutcome = when {
        gestureCancelled -> VoiceReleaseOutcome.CANCEL_BY_SYSTEM
        inSwipeCancelZone -> VoiceReleaseOutcome.CANCEL_BY_SWIPE
        holdDurationMs < MIN_HOLD_DURATION_MS -> VoiceReleaseOutcome.TOO_SHORT
        else -> VoiceReleaseOutcome.COMPLETE
    }
}
