package com.mobileagent.core.safety

import com.mobileagent.core.model.SafetyDecision
import com.mobileagent.core.model.ToolCallRequest
import com.mobileagent.core.model.ToolDefinition
import com.mobileagent.core.model.ToolRiskHint
import com.mobileagent.core.model.ToolRiskOverride
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyGuardTest {

    private val guard = SafetyGuard()

    private fun tool(
        name: String = "mcp.demo.action",
        originalName: String = "action",
        riskHint: ToolRiskHint = ToolRiskHint.MUTATING,
        override: ToolRiskOverride = ToolRiskOverride.AUTO,
    ) = ToolDefinition(
        name = name,
        description = "test tool",
        inputSchema = buildJsonObject { put("type", "object") },
        riskHint = riskHint,
        originalName = originalName,
        riskOverride = override,
    )

    @Test
    fun readOnlyToolIsSafeByDefault() {
        val result = guard.evaluate(
            tool = tool(riskHint = ToolRiskHint.READ_ONLY),
            request = ToolCallRequest("c1", "mcp.demo.action", buildJsonObject {}),
        )
        assertEquals(SafetyDecision.SAFE, result.decision)
    }

    @Test
    fun destructiveToolRequiresConfirmation() {
        val result = guard.evaluate(
            tool = tool(riskHint = ToolRiskHint.DESTRUCTIVE),
            request = ToolCallRequest("c1", "mcp.demo.action", buildJsonObject {}),
        )
        assertEquals(SafetyDecision.CONFIRM_REQUIRED, result.decision)
    }

    @Test
    fun userAlwaysConfirmOverridesReadOnlyTool() {
        val result = guard.evaluate(
            tool = tool(riskHint = ToolRiskHint.READ_ONLY, override = ToolRiskOverride.ALWAYS_CONFIRM),
            request = ToolCallRequest("c1", "mcp.demo.action", buildJsonObject {}),
        )
        assertEquals(SafetyDecision.CONFIRM_REQUIRED, result.decision)
        assertTrue(result.reason.contains("始终需确认"))
    }

    @Test
    fun userAlwaysAllowOverridesDestructiveTool() {
        val result = guard.evaluate(
            tool = tool(riskHint = ToolRiskHint.DESTRUCTIVE, override = ToolRiskOverride.ALWAYS_ALLOW),
            request = ToolCallRequest("c1", "mcp.demo.action", buildJsonObject {}),
        )
        assertEquals(SafetyDecision.SAFE, result.decision)
    }

    @Test
    fun mutatingToolMatchingHighRiskKeywordRequiresConfirmation() {
        val nameHit = guard.evaluate(
            tool = tool(name = "mcp.fs.delete_file", originalName = "delete_file", riskHint = ToolRiskHint.MUTATING),
            request = ToolCallRequest("c1", "mcp.fs.delete_file", buildJsonObject { put("path", "/tmp/a") }),
        )
        assertEquals(SafetyDecision.CONFIRM_REQUIRED, nameHit.decision)

        val argHit = guard.evaluate(
            tool = tool(name = "mcp.shop.click", originalName = "click", riskHint = ToolRiskHint.MUTATING),
            request = ToolCallRequest("c2", "mcp.shop.click", buildJsonObject { put("label", "确认订单并支付") }),
        )
        assertEquals(SafetyDecision.CONFIRM_REQUIRED, argHit.decision)
    }

    @Test
    fun humanTakeoverAlwaysTriggersHumanTakeoverEvenIfAlwaysAllow() {
        val result = guard.evaluate(
            tool = tool(riskHint = ToolRiskHint.HUMAN_TAKEOVER, override = ToolRiskOverride.ALWAYS_ALLOW),
            request = ToolCallRequest("c1", "device.request_human_takeover", buildJsonObject {}),
        )
        assertEquals(SafetyDecision.HUMAN_TAKEOVER, result.decision)
    }
}
