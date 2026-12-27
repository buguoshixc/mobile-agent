package com.mobileagent.app.service

import com.mobileagent.app.runtime.AgentRuntimeState
import com.mobileagent.core.model.AgentState
import com.mobileagent.core.model.ApprovalRequest
import com.mobileagent.core.model.ExecutionStep
import com.mobileagent.core.model.ExecutionStepType
import com.mobileagent.core.model.PhoneMcpServerStatus
import com.mobileagent.core.model.ToolRiskHint
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationUpdateGateTest {

    @Test
    fun `throttles rapid non-urgent status changes and deduplicates identical snapshots`() {
        val gate = NotificationUpdateGate(minIntervalMs = 250L)

        val base = AgentRuntimeState(
            isRunning = true,
            agentState = AgentState.EXECUTING_TOOL,
            stepCount = 1,
            statusMessage = "正在执行第 1 步",
        )
        assertTrue(gate.shouldNotify(base.toNotificationSnapshot(), nowMs = 1_000L))

        // Live steps list changes alone do not alter the notification projection.
        val sameNotificationFields = base.copy(
            liveSteps = listOf(
                ExecutionStep(
                    id = "s1",
                    runId = "r1",
                    stepIndex = 0,
                    stepType = ExecutionStepType.TOOL_CALL,
                    toolName = "device.click_node",
                ),
            ),
        )
        assertFalse(gate.shouldNotify(sameNotificationFields.toNotificationSnapshot(), nowMs = 1_500L))

        // Rapid status text update within throttle interval is dropped.
        val rapidUpdate = base.copy(statusMessage = "正在执行第 2 步", stepCount = 2)
        assertFalse(gate.shouldNotify(rapidUpdate.toNotificationSnapshot(), nowMs = 1_100L))

        // After throttle window passes, status text update is delivered.
        assertTrue(gate.shouldNotify(rapidUpdate.toNotificationSnapshot(), nowMs = 1_300L))
    }

    @Test
    fun `always delivers urgent state transitions immediately without waiting for throttle window`() {
        val gate = NotificationUpdateGate(minIntervalMs = 500L)

        val running = AgentRuntimeState(
            isRunning = true,
            agentState = AgentState.EXECUTING_TOOL,
            stepCount = 1,
            statusMessage = "点击按钮",
        )
        assertTrue(gate.shouldNotify(running.toNotificationSnapshot(), nowMs = 1_000L))

        // Approval popup arrives 10ms later -> must bypass throttle immediately.
        val approval = running.copy(
            pendingApproval = ApprovalRequest(
                id = "appr-1",
                runId = "r1",
                stepIndex = 1,
                toolName = "device.click_node",
                arguments = JsonObject(emptyMap()),
                riskHint = ToolRiskHint.DESTRUCTIVE,
                reason = "确认支付",
            ),
        )
        assertTrue(gate.shouldNotify(approval.toNotificationSnapshot(), nowMs = 1_010L))

        // Pause toggle arrives 5ms later -> must bypass throttle immediately.
        val paused = approval.copy(pendingApproval = null, isPaused = true)
        assertTrue(gate.shouldNotify(paused.toNotificationSnapshot(), nowMs = 1_015L))

        // Phone MCP active tool call update -> urgent.
        val remoteTool = paused.copy(
            phoneMcpStatus = PhoneMcpServerStatus(
                isRunning = true,
                port = 8765,
                activeToolCall = "device.get_screen",
            ),
        )
        assertTrue(gate.shouldNotify(remoteTool.toNotificationSnapshot(), nowMs = 1_020L))

        // Duplicate snapshot stays suppressed.
        assertFalse(gate.shouldNotify(remoteTool.toNotificationSnapshot(), nowMs = 2_000L))
        assertEquals(true, remoteTool.hasActiveOverlayWork)
    }
}
