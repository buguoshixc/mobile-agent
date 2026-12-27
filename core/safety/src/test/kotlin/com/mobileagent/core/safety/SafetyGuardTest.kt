package com.mobileagent.core.safety

import com.mobileagent.core.model.CompactUiNode
import com.mobileagent.core.model.ForegroundAppInfo
import com.mobileagent.core.model.NormalizedBounds
import com.mobileagent.core.model.SafetyDecision
import com.mobileagent.core.model.ScreenState
import com.mobileagent.core.model.TakeoverTriggerType
import com.mobileagent.core.model.ToolCallRequest
import com.mobileagent.core.model.ToolDefinition
import com.mobileagent.core.model.ToolRiskHint
import com.mobileagent.core.model.ToolRiskOverride
import com.mobileagent.core.model.ToolSource
import com.mobileagent.core.model.UiBounds
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    private fun deviceTool(
        name: String,
        riskHint: ToolRiskHint = ToolRiskHint.MUTATING,
        override: ToolRiskOverride = ToolRiskOverride.AUTO,
    ) = ToolDefinition(
        name = name,
        description = "test device tool",
        inputSchema = buildJsonObject { put("type", "object") },
        riskHint = riskHint,
        source = ToolSource.DEVICE,
        originalName = name,
        riskOverride = override,
    )

    private fun node(
        nodeId: Int = 1,
        label: String = "",
        viewId: String? = null,
        isPassword: Boolean = false,
        isClickable: Boolean = true,
        isEditable: Boolean = false,
    ) = CompactUiNode(
        nodeId = nodeId,
        nodeKey = "key-$nodeId",
        role = if (isEditable) "input" else "btn",
        label = label,
        bounds = UiBounds(0, 0, 100, 100),
        normalizedBounds = NormalizedBounds(0, 0, 100, 100),
        isClickable = isClickable,
        isEditable = isEditable,
        isPassword = isPassword,
        viewId = viewId,
    )

    private fun screen(
        isSecureScreen: Boolean = false,
        hasPasswordField: Boolean = false,
        compactTreeText: String = "",
        compactNodes: List<CompactUiNode> = emptyList(),
    ) = ScreenState(
        foregroundApp = ForegroundAppInfo(packageName = "com.demo.app", appName = "Demo"),
        width = 1080,
        height = 2400,
        compactNodes = compactNodes,
        compactTreeText = compactTreeText,
        screenSignature = "sig-demo",
        hasPasswordField = hasPasswordField,
        isSecureScreen = isSecureScreen,
    )

    private fun request(
        callId: String,
        toolName: String,
        arguments: kotlinx.serialization.json.JsonObject = buildJsonObject {},
    ) = ToolCallRequest(callId, toolName, arguments)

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

    @Test
    fun modelRequestedHumanTakeoverExtractsReasonAndTriggerType() {
        val result = guard.evaluate(
            tool = deviceTool(
                name = "device.request_human_takeover",
                riskHint = ToolRiskHint.HUMAN_TAKEOVER,
                override = ToolRiskOverride.ALWAYS_ALLOW,
            ),
            request = request(
                "c1",
                "device.request_human_takeover",
                buildJsonObject { put("reason", "请手动完成登录") },
            ),
        )
        assertEquals(SafetyDecision.HUMAN_TAKEOVER, result.decision)
        assertEquals(TakeoverTriggerType.MODEL_REQUESTED, result.takeoverTriggerType)
        assertEquals("请手动完成登录", result.reason)
    }

    @Test
    fun flagSecureTriggersHumanTakeoverEvenWithAlwaysAllow() {
        val secureScreen = screen(isSecureScreen = true)
        val result = guard.evaluate(
            tool = deviceTool(
                name = "device.get_screen",
                riskHint = ToolRiskHint.READ_ONLY,
                override = ToolRiskOverride.ALWAYS_ALLOW,
            ),
            request = request("c1", "device.get_screen"),
            guiContext = GuiSafetyContext(screenState = secureScreen),
        )
        assertEquals(SafetyDecision.HUMAN_TAKEOVER, result.decision)
        assertEquals(ToolRiskHint.HUMAN_TAKEOVER, result.effectiveRisk)
        assertEquals(TakeoverTriggerType.SECURE_SCREEN, result.takeoverTriggerType)
        assertTrue(result.reason.contains("FLAG_SECURE"))

        val onScreen = HumanTakeoverDetector.detectOnScreen(secureScreen)
        assertNotNull(onScreen)
        assertEquals(TakeoverTriggerType.SECURE_SCREEN, onScreen?.triggerType)
    }

    @Test
    fun passwordInputAndPasswordLabelsTriggerHumanTakeover() {
        val byPasswordFlag = guard.evaluate(
            tool = deviceTool("device.click_node"),
            request = request("c1", "device.click_node", buildJsonObject { put("node_id", 1) }),
            guiContext = GuiSafetyContext(
                screenState = screen(hasPasswordField = true),
                targetNode = node(label = "输入框", isPassword = true, isEditable = true),
            ),
        )
        assertEquals(SafetyDecision.HUMAN_TAKEOVER, byPasswordFlag.decision)
        assertEquals(TakeoverTriggerType.PASSWORD_INPUT, byPasswordFlag.takeoverTriggerType)

        val byLabel = guard.evaluate(
            tool = deviceTool("device.click_node"),
            request = request("c2", "device.click_node", buildJsonObject { put("node_id", 2) }),
            guiContext = GuiSafetyContext(
                screenState = screen(),
                targetNode = node(nodeId = 2, label = "登录密码"),
            ),
        )
        assertEquals(SafetyDecision.HUMAN_TAKEOVER, byLabel.decision)
        assertEquals(TakeoverTriggerType.PASSWORD_INPUT, byLabel.takeoverTriggerType)

        val byViewId = guard.evaluate(
            tool = deviceTool("device.click_node"),
            request = request("c3", "device.click_node", buildJsonObject { put("node_id", 3) }),
            guiContext = GuiSafetyContext(
                screenState = screen(),
                targetNode = node(
                    nodeId = 3,
                    label = "输入框",
                    viewId = "com.demo.app:id/password_input",
                ),
            ),
        )
        assertEquals(SafetyDecision.HUMAN_TAKEOVER, byViewId.decision)
        assertEquals(TakeoverTriggerType.PASSWORD_INPUT, byViewId.takeoverTriggerType)

        val byPasswordScreenInput = guard.evaluate(
            tool = deviceTool("device.input_text"),
            request = request("c4", "device.input_text", buildJsonObject { put("text", "123456") }),
            guiContext = GuiSafetyContext(
                screenState = screen(hasPasswordField = true),
                targetNode = node(nodeId = 4, label = "输入框", isEditable = true, isClickable = false),
            ),
        )
        assertEquals(SafetyDecision.HUMAN_TAKEOVER, byPasswordScreenInput.decision)
        assertEquals(TakeoverTriggerType.PASSWORD_INPUT, byPasswordScreenInput.takeoverTriggerType)
    }

    @Test
    fun captchaOtpAndBiometricVerificationTriggerHumanTakeover() {
        val byOtpLabel = guard.evaluate(
            tool = deviceTool("device.input_text"),
            request = request("c1", "device.input_text", buildJsonObject { put("text", "123456") }),
            guiContext = GuiSafetyContext(
                screenState = screen(),
                targetNode = node(label = "请输入短信验证码", isEditable = true, isClickable = false),
            ),
        )
        assertEquals(SafetyDecision.HUMAN_TAKEOVER, byOtpLabel.decision)
        assertEquals(TakeoverTriggerType.CAPTCHA_OR_OTP, byOtpLabel.takeoverTriggerType)

        val byScreenText = guard.evaluate(
            tool = deviceTool("device.click_node"),
            request = request("c2", "device.click_node", buildJsonObject { put("node_id", 2) }),
            guiContext = GuiSafetyContext(
                screenState = screen(compactTreeText = "[1] btn \"确定\"\n[2] text \"请完成滑块验证\""),
                targetNode = node(nodeId = 2, label = "确定"),
            ),
        )
        assertEquals(SafetyDecision.HUMAN_TAKEOVER, byScreenText.decision)
        assertEquals(TakeoverTriggerType.CAPTCHA_OR_OTP, byScreenText.takeoverTriggerType)

        val byBiometric = guard.evaluate(
            tool = deviceTool("device.click_node"),
            request = request("c3", "device.click_node", buildJsonObject { put("node_id", 3) }),
            guiContext = GuiSafetyContext(
                screenState = screen(),
                targetNode = node(nodeId = 3, label = "指纹验证"),
            ),
        )
        assertEquals(SafetyDecision.HUMAN_TAKEOVER, byBiometric.decision)
        assertEquals(TakeoverTriggerType.CAPTCHA_OR_OTP, byBiometric.takeoverTriggerType)

        val readOnlyMentioningVerification = guard.evaluate(
            tool = deviceTool("device.get_screen", riskHint = ToolRiskHint.READ_ONLY),
            request = request("c4", "device.get_screen"),
            guiContext = GuiSafetyContext(
                screenState = screen(compactTreeText = "[1] text \"短信验证码设置\""),
            ),
        )
        assertEquals(SafetyDecision.SAFE, readOnlyMentioningVerification.decision)
    }

    @Test
    fun guiHighRiskKeywordsRequireConfirmation() {
        val payByLabel = guard.evaluate(
            tool = deviceTool("device.click_node"),
            request = request("c1", "device.click_node", buildJsonObject { put("node_id", 1) }),
            guiContext = GuiSafetyContext(
                screenState = screen(),
                targetNode = node(nodeId = 1, label = "立即支付"),
            ),
        )
        assertEquals(SafetyDecision.CONFIRM_REQUIRED, payByLabel.decision)
        assertEquals(ToolRiskHint.DESTRUCTIVE, payByLabel.effectiveRisk)
        assertEquals(
            "目标元素「立即支付」命中高危关键词「支付」，需人工审批确认",
            payByLabel.reason,
        )

        val submitOrderByLabel = guard.evaluate(
            tool = deviceTool("device.click_node"),
            request = request("c2", "device.click_node", buildJsonObject { put("node_id", 2) }),
            guiContext = GuiSafetyContext(
                screenState = screen(),
                targetNode = node(nodeId = 2, label = "提交订单"),
            ),
        )
        assertEquals(SafetyDecision.CONFIRM_REQUIRED, submitOrderByLabel.decision)
        assertTrue(submitOrderByLabel.reason.contains("提交订单"))

        val sendByInputText = guard.evaluate(
            tool = deviceTool("device.input_text"),
            request = request("c3", "device.input_text", buildJsonObject { put("text", "立即发送给好友") }),
            guiContext = GuiSafetyContext(
                screenState = screen(),
                targetNode = node(nodeId = 3, label = "输入框", isEditable = true, isClickable = false),
                inputText = "立即发送给好友",
            ),
        )
        assertEquals(SafetyDecision.CONFIRM_REQUIRED, sendByInputText.decision)
        assertTrue(sendByInputText.reason.contains("发送"))

        val deleteByArguments = guard.evaluate(
            tool = deviceTool("device.click_node"),
            request = request(
                "c4",
                "device.click_node",
                buildJsonObject {
                    put("node_id", 4)
                    put("hint", "确认删除")
                },
            ),
            guiContext = GuiSafetyContext(
                screenState = screen(),
                targetNode = node(nodeId = 4, label = "普通按钮"),
            ),
        )
        assertEquals(SafetyDecision.CONFIRM_REQUIRED, deleteByArguments.decision)
        assertTrue(deleteByArguments.reason.contains("删除"))
    }

    @Test
    fun safeGuiActionsRemainSafe() {
        val normalScreen = screen(compactTreeText = "[1] btn \"外卖\"\n[2] text \"美食\"")

        val getScreen = guard.evaluate(
            tool = deviceTool("device.get_screen", riskHint = ToolRiskHint.READ_ONLY),
            request = request("c1", "device.get_screen"),
            guiContext = GuiSafetyContext(screenState = normalScreen),
        )
        assertEquals(SafetyDecision.SAFE, getScreen.decision)

        val swipe = guard.evaluate(
            tool = deviceTool("device.swipe"),
            request = request("c2", "device.swipe", buildJsonObject { put("direction", "up") }),
            guiContext = GuiSafetyContext(screenState = normalScreen),
        )
        assertEquals(SafetyDecision.SAFE, swipe.decision)

        val normalClick = guard.evaluate(
            tool = deviceTool("device.click_node"),
            request = request("c3", "device.click_node", buildJsonObject { put("node_id", 1) }),
            guiContext = GuiSafetyContext(
                screenState = normalScreen,
                targetNode = node(nodeId = 1, label = "外卖"),
            ),
        )
        assertEquals(SafetyDecision.SAFE, normalClick.decision)
    }

    @Test
    fun highRiskKeywordDetectorRespectsEnglishWordBoundariesAndChineseSubstrings() {
        assertNull(HighRiskKeywordDetector.findMatchedKeyword("sender"))
        assertNull(HighRiskKeywordDetector.findMatchedKeyword("displayName"))
        assertEquals("send", HighRiskKeywordDetector.findMatchedKeyword("send now"))
        assertEquals("send_email", HighRiskKeywordDetector.findMatchedKeyword("send_email"))
        assertEquals("send_email", HighRiskKeywordDetector.findMatchedKeyword("sendEmail"))
        assertEquals("delete", HighRiskKeywordDetector.findMatchedKeyword("deleteFile"))
        assertEquals("place_order", HighRiskKeywordDetector.findMatchedKeyword("placeOrder"))
        assertEquals("pay", HighRiskKeywordDetector.findMatchedKeyword("com.shop.app:id/btnPayNow"))
        assertEquals("transfer", HighRiskKeywordDetector.findMatchedKeyword("HTTPTransferFunds"))
        assertEquals("支付", HighRiskKeywordDetector.findMatchedKeyword("立即支付"))
        assertEquals("支付", HighRiskKeywordDetector.findMatchedKeyword("支付100元"))
        assertNull(HumanTakeoverDetector.detectOnScreen(screen(compactTreeText = "[1] text \"验证码设置\"")))
    }

    @Test
    fun deviceSwipeTriggersHumanTakeoverOnSliderCaptchaAndPasswordScreens() {
        val sliderCaptchaScreen = screen(
            compactTreeText = "[1] text \"请向右拖动滑块验证\"",
            compactNodes = listOf(node(nodeId = 1, label = "请向右拖动滑块验证")),
        )
        val captchaResult = guard.evaluate(
            tool = deviceTool("device.swipe"),
            request = request(
                "c-swipe-captcha",
                "device.swipe",
                buildJsonObject {
                    put("start_x", 100)
                    put("start_y", 500)
                    put("end_x", 850)
                    put("end_y", 500)
                },
            ),
            guiContext = GuiSafetyContext(screenState = sliderCaptchaScreen),
        )
        assertEquals(SafetyDecision.HUMAN_TAKEOVER, captchaResult.decision)
        assertEquals(TakeoverTriggerType.CAPTCHA_OR_OTP, captchaResult.takeoverTriggerType)

        val passwordScreen = screen(hasPasswordField = true)
        val passwordSwipeResult = guard.evaluate(
            tool = deviceTool("device.swipe"),
            request = request("c-swipe-pw", "device.swipe", buildJsonObject { put("direction", "right") }),
            guiContext = GuiSafetyContext(screenState = passwordScreen),
        )
        assertEquals(SafetyDecision.HUMAN_TAKEOVER, passwordSwipeResult.decision)
        assertEquals(TakeoverTriggerType.PASSWORD_INPUT, passwordSwipeResult.takeoverTriggerType)

        val swipeToPayResult = guard.evaluate(
            tool = deviceTool("device.swipe"),
            request = request(
                "c-swipe-pay",
                "device.swipe",
                buildJsonObject {
                    put("direction", "right")
                    put("hint", "滑动确认支付")
                },
            ),
            guiContext = GuiSafetyContext(
                screenState = screen(),
                targetNode = node(nodeId = 9, label = "滑动确认支付"),
            ),
        )
        assertEquals(SafetyDecision.CONFIRM_REQUIRED, swipeToPayResult.decision)
    }

    @Test
    fun camelCaseMutatingMcpToolAndViewIdRequireConfirmation() {
        val camelCaseTool = guard.evaluate(
            tool = tool(name = "mcp.fs.deleteFile", originalName = "deleteFile", riskHint = ToolRiskHint.MUTATING),
            request = request("c-cc1", "mcp.fs.deleteFile", buildJsonObject { put("path", "/tmp/a") }),
        )
        assertEquals(SafetyDecision.CONFIRM_REQUIRED, camelCaseTool.decision)

        val camelCaseViewId = guard.evaluate(
            tool = deviceTool("device.click_node"),
            request = request("c-cc2", "device.click_node", buildJsonObject { put("node_id", 7) }),
            guiContext = GuiSafetyContext(
                screenState = screen(),
                targetNode = node(nodeId = 7, label = "确认", viewId = "com.shop.app:id/btnPayNow"),
            ),
        )
        assertEquals(SafetyDecision.CONFIRM_REQUIRED, camelCaseViewId.decision)
    }
}
