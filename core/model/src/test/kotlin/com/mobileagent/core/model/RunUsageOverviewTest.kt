package com.mobileagent.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RunUsageOverviewTest {

    @Test
    fun `aggregates totals, macro fast-path runs, success rate, and per-model breakdown`() {
        val runs = listOf(
            ExecutionRun(
                id = "r1",
                sessionId = "s1",
                status = AgentState.COMPLETED,
                plannerModel = "gpt-4o",
                totalInputTokens = 1_200,
                totalOutputTokens = 300,
            ),
            ExecutionRun(
                id = "r2",
                sessionId = "s1",
                status = AgentState.COMPLETED,
                plannerModel = "gpt-4o",
                totalInputTokens = 800,
                totalOutputTokens = 200,
            ),
            ExecutionRun(
                id = "r3",
                sessionId = "s1",
                status = AgentState.FAILED,
                plannerModel = "deepseek-reasoner",
                totalInputTokens = 5_000,
                totalOutputTokens = 1_000,
            ),
            ExecutionRun(
                id = "r4",
                sessionId = "s1",
                status = AgentState.COMPLETED,
                plannerModel = "macro:每日签到",
                totalInputTokens = 0,
                totalOutputTokens = 0,
            ),
            ExecutionRun(
                id = "r5",
                sessionId = "s1",
                status = AgentState.CANCELLED,
                plannerModel = "gemini-2.5-flash",
                totalInputTokens = 400,
                totalOutputTokens = 50,
            ),
        )

        val overview = RunUsageOverview.fromRuns(runs)
        assertEquals(5, overview.totalRuns)
        assertEquals(3, overview.completedRuns)
        assertEquals(1, overview.failedRuns)
        assertEquals(1, overview.cancelledRuns)
        assertEquals(1, overview.macroFastPathRuns)
        assertEquals(7_400L, overview.totalInputTokens)
        assertEquals(1_550L, overview.totalOutputTokens)
        assertEquals(8_950L, overview.totalTokens)
        // 3 completed / (3 completed + 1 failed) = 75%
        assertEquals(75, overview.successRatePercent)
        // Highest token consumer comes first
        assertEquals("deepseek-reasoner", overview.modelBreakdown.first().modelId)
        assertEquals(6_000L, overview.modelBreakdown.first().totalTokens)
        assertEquals("gpt-4o", overview.modelBreakdown[1].modelId)
        assertEquals(2, overview.modelBreakdown[1].runCount)
    }

    @Test
    fun `handles empty run list gracefully`() {
        val overview = RunUsageOverview.fromRuns(emptyList())
        assertEquals(0, overview.totalRuns)
        assertEquals(0, overview.successRatePercent)
        assertEquals(0L, overview.totalTokens)
        assertTrue(overview.modelBreakdown.isEmpty())
    }
}
