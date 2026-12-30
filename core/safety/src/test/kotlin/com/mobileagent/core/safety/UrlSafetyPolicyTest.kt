package com.mobileagent.core.safety

import com.mobileagent.core.model.SafetyDecision
import com.mobileagent.core.model.ToolCallRequest
import com.mobileagent.core.model.ToolDefinition
import com.mobileagent.core.model.ToolRiskHint
import com.mobileagent.core.model.ToolRiskOverride
import com.mobileagent.core.model.ToolSource
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlSafetyPolicyTest {

    @Test
    fun `allows standard https and benign app deep links`() {
        assertEquals(UrlRiskAssessment.Safe, UrlSafetyPolicy.assess("https://github.com/buguoshixc/mobile-agent"))
        assertEquals(UrlRiskAssessment.Safe, UrlSafetyPolicy.assess("bilibili://video/BV1xx411c7mD"))
        assertEquals(UrlRiskAssessment.Safe, UrlSafetyPolicy.assess("meituan://www.meituan.com/search?q=coffee"))
        assertTrue(UrlSafetyPolicy.isAllowedToOpen("https://example.com"))
    }

    @Test
    fun `blocks dangerous injection and local file schemes`() {
        assertTrue(UrlSafetyPolicy.assess("javascript:alert(1)") is UrlRiskAssessment.Blocked)
        assertTrue(UrlSafetyPolicy.assess("file:///etc/passwd") is UrlRiskAssessment.Blocked)
        assertTrue(UrlSafetyPolicy.assess("content://com.android.contacts/data") is UrlRiskAssessment.Blocked)
        assertTrue(UrlSafetyPolicy.assess("intent://scan/#Intent;scheme=zxing;end") is UrlRiskAssessment.Blocked)
        assertTrue(UrlSafetyPolicy.assess("https://example.com/\nnewline") is UrlRiskAssessment.Blocked)
        assertFalse(UrlSafetyPolicy.isAllowedToOpen("javascript:void(0)"))
    }

    @Test
    fun `requires confirmation for payment, call, sms, and transfer deep links`() {
        assertTrue(UrlSafetyPolicy.assess("alipays://platformapi/startapp?appId=20000056") is UrlRiskAssessment.ConfirmRequired)
        assertTrue(UrlSafetyPolicy.assess("weixin://wxpay/bizpayurl?pr=abc") is UrlRiskAssessment.ConfirmRequired)
        assertTrue(UrlSafetyPolicy.assess("tel:10086") is UrlRiskAssessment.ConfirmRequired)
        assertTrue(UrlSafetyPolicy.assess("sms:10086") is UrlRiskAssessment.ConfirmRequired)
        assertTrue(UrlSafetyPolicy.assess("https://shop.example.com/checkout?item=1") is UrlRiskAssessment.ConfirmRequired)
    }

    @Test
    fun `SafetyGuard integrates UrlSafetyPolicy for device open_url`() {
        val guard = SafetyGuard()
        val tool = ToolDefinition(
            name = "device.open_url",
            description = "Open URL",
            inputSchema = JsonObject(emptyMap()),
            riskHint = ToolRiskHint.MUTATING,
            source = ToolSource.DEVICE,
        )

        val safeEval = guard.evaluate(
            tool = tool,
            request = ToolCallRequest("1", "device.open_url", buildJsonObject { put("url", "https://example.com/docs") }),
        )
        assertEquals(SafetyDecision.SAFE, safeEval.decision)

        val payEval = guard.evaluate(
            tool = tool,
            request = ToolCallRequest("2", "device.open_url", buildJsonObject { put("url", "alipays://platformapi/startapp") }),
        )
        assertEquals(SafetyDecision.CONFIRM_REQUIRED, payEval.decision)

        val blockedEval = guard.evaluate(
            tool = tool,
            request = ToolCallRequest("3", "device.open_url", buildJsonObject { put("url", "javascript:alert(1)") }),
        )
        assertEquals(SafetyDecision.BLOCKED, blockedEval.decision)

        val alwaysAllowTool = tool.copy(riskOverride = ToolRiskOverride.ALWAYS_ALLOW)
        val blockedDespiteAlwaysAllow = guard.evaluate(
            tool = alwaysAllowTool,
            request = ToolCallRequest("4", "device.open_url", buildJsonObject { put("url", "file:///etc/passwd") }),
        )
        assertEquals(SafetyDecision.BLOCKED, blockedDespiteAlwaysAllow.decision)
    }
}
