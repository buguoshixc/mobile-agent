package com.mobileagent.automation.accessibility

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.max

/**
 * Waits for the UI to settle after an automation action: always waits at least `minDelayMs`,
 * then polls until no UI event has been observed for `quietWindowMs` or `maxTimeoutMs` elapses.
 *
 * Pure Kotlin (no Android dependencies) so it can be driven by a fake clock and delay function
 * in JVM unit tests.
 */
class UiStabilityWaiter(
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val delayFn: suspend (Long) -> Unit = { delay(it) },
) {
    suspend fun waitForStable(
        lastEventTimestamp: StateFlow<Long>,
        minDelayMs: Long = 400L,
        quietWindowMs: Long = 350L,
        maxTimeoutMs: Long = 2500L,
        pollIntervalMs: Long = 50L,
    ): Long {
        val minDelay = minDelayMs.coerceAtLeast(0L)
        val quietWindow = quietWindowMs.coerceAtLeast(0L)
        val maxTimeout = maxTimeoutMs.coerceAtLeast(0L)
        val pollInterval = pollIntervalMs.coerceAtLeast(1L)

        val startMs = nowMs()
        var sleptMs = 0L

        // Phase 1: guarantee the minimum delay, capped by the hard timeout.
        val initialWait = minOf(minDelay, maxTimeout)
        if (initialWait > 0L) {
            delayFn(initialWait)
            sleptMs += initialWait
        }

        // Phase 2: poll until the quiet window is satisfied or the hard timeout is reached.
        while (true) {
            val now = nowMs()
            val elapsedByClock = (now - startMs).coerceAtLeast(0L)
            // Track slept time as well so an injected clock that does not advance with delayFn
            // still respects maxTimeoutMs.
            val elapsed = max(elapsedByClock, sleptMs)
            if (elapsed >= maxTimeout) return elapsed

            val sinceLastEvent = (now - lastEventTimestamp.value).coerceAtLeast(0L)
            if (sinceLastEvent >= quietWindow) return elapsed

            val quietRemaining = quietWindow - sinceLastEvent
            val timeoutRemaining = maxTimeout - elapsed
            val sleepMs = minOf(pollInterval, quietRemaining, timeoutRemaining).coerceAtLeast(1L)
            delayFn(sleepMs)
            sleptMs += sleepMs
        }
    }
}
