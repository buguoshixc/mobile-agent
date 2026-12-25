package com.mobileagent.automation.accessibility

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UiStabilityWaiterTest {

    private class FakeClock(startMs: Long = 1_000_000L) {
        var now: Long = startMs
        val delays = mutableListOf<Long>()
        val lastEvent = MutableStateFlow(0L)
        val delayFn: suspend (Long) -> Unit = { requestedMs ->
            delays.add(requestedMs)
            now += requestedMs
        }
    }

    @Test
    fun `waits at least minDelayMs even when ui is already quiet`() = runTest {
        val clock = FakeClock()
        clock.lastEvent.value = 0L
        val waiter = UiStabilityWaiter(nowMs = { clock.now }, delayFn = clock.delayFn)

        val elapsed = waiter.waitForStable(
            lastEventTimestamp = clock.lastEvent,
            minDelayMs = 400L,
            quietWindowMs = 350L,
            maxTimeoutMs = 2500L,
            pollIntervalMs = 50L,
        )

        assertEquals(400L, elapsed)
        assertEquals(listOf(400L), clock.delays)
        assertEquals(1_000_400L, clock.now)
    }

    @Test
    fun `polls until quiet window elapses after min delay`() = runTest {
        val start = 10_000L
        var now = start
        val lastEvent = MutableStateFlow(0L)
        val delays = mutableListOf<Long>()
        // An event lands 300ms into the wait, so after the 400ms min delay only 100ms of quiet passed.
        val delayFn: suspend (Long) -> Unit = { requestedMs ->
            delays.add(requestedMs)
            now += requestedMs
            if (now == start + 400L) {
                lastEvent.value = start + 300L
            }
        }
        val waiter = UiStabilityWaiter(nowMs = { now }, delayFn = delayFn)

        val elapsed = waiter.waitForStable(
            lastEventTimestamp = lastEvent,
            minDelayMs = 400L,
            quietWindowMs = 350L,
            maxTimeoutMs = 2500L,
            pollIntervalMs = 50L,
        )

        // Needs quietWindow - 100ms = 250ms more, polled in 50ms steps => 650ms total.
        assertEquals(650L, elapsed)
        assertEquals(start + 650L, now)
        assertEquals(400L, delays.first())
        assertEquals(listOf(50L, 50L, 50L, 50L, 50L), delays.drop(1))
        assertEquals(650L, delays.sum())
    }

    @Test
    fun `resets quiet window while new ui events arrive then completes after the last event`() = runTest {
        val start = 50_000L
        var now = start
        val lastEvent = MutableStateFlow(start)
        val delays = mutableListOf<Long>()
        // Events arrive every 50ms until t = start + 600ms, then stop.
        val delayFn: suspend (Long) -> Unit = { requestedMs ->
            delays.add(requestedMs)
            var remaining = requestedMs
            while (remaining > 0L) {
                val step = minOf(remaining, 50L)
                now += step
                remaining -= step
                if (now <= start + 600L) {
                    lastEvent.value = now
                }
            }
        }
        val waiter = UiStabilityWaiter(nowMs = { now }, delayFn = delayFn)

        val elapsed = waiter.waitForStable(
            lastEventTimestamp = lastEvent,
            minDelayMs = 400L,
            quietWindowMs = 350L,
            maxTimeoutMs = 2500L,
            pollIntervalMs = 50L,
        )

        // Last event at start + 600ms; quiet window 350ms => finishes at start + 950ms.
        assertEquals(950L, elapsed)
        assertEquals(start + 950L, now)
        assertEquals(start + 600L, lastEvent.value)
        assertEquals(950L, delays.sum())
        assertTrue(delays.first() >= 400L)
    }

    @Test
    fun `caps wait at maxTimeoutMs when ui events never stop`() = runTest {
        val start = 1_000L
        var now = start
        val lastEvent = MutableStateFlow(start)
        val delays = mutableListOf<Long>()
        // Every simulated tick produces a new UI event, so the quiet window never closes.
        val delayFn: suspend (Long) -> Unit = { requestedMs ->
            delays.add(requestedMs)
            var remaining = requestedMs
            while (remaining > 0L) {
                val step = minOf(remaining, 50L)
                now += step
                remaining -= step
                lastEvent.value = now
            }
        }
        val waiter = UiStabilityWaiter(nowMs = { now }, delayFn = delayFn)

        val elapsed = waiter.waitForStable(
            lastEventTimestamp = lastEvent,
            minDelayMs = 400L,
            quietWindowMs = 350L,
            maxTimeoutMs = 2500L,
            pollIntervalMs = 50L,
        )

        assertEquals(2500L, elapsed)
        assertEquals(2500L, delays.sum())
        assertEquals(start + 2500L, now)
        assertEquals(now, lastEvent.value)
    }

    @Test
    fun `respects hard cap when minDelayMs exceeds maxTimeoutMs`() = runTest {
        val clock = FakeClock(startMs = 5_000L)
        clock.lastEvent.value = 0L
        val waiter = UiStabilityWaiter(nowMs = { clock.now }, delayFn = clock.delayFn)

        val elapsed = waiter.waitForStable(
            lastEventTimestamp = clock.lastEvent,
            minDelayMs = 3_000L,
            quietWindowMs = 350L,
            maxTimeoutMs = 2_500L,
            pollIntervalMs = 50L,
        )

        assertEquals(2_500L, elapsed)
        assertEquals(listOf(2_500L), clock.delays)
    }

    @Test
    fun `returns after min delay when quiet window is zero`() = runTest {
        val clock = FakeClock(startMs = 20_000L)
        clock.lastEvent.value = 19_500L
        val waiter = UiStabilityWaiter(nowMs = { clock.now }, delayFn = clock.delayFn)

        val elapsed = waiter.waitForStable(
            lastEventTimestamp = clock.lastEvent,
            minDelayMs = 250L,
            quietWindowMs = 0L,
            maxTimeoutMs = 1_000L,
            pollIntervalMs = 50L,
        )

        assertEquals(250L, elapsed)
        assertEquals(listOf(250L), clock.delays)
    }
}
