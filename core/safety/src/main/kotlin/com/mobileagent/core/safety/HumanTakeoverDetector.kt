package com.mobileagent.core.safety

import com.mobileagent.core.model.CompactUiNode
import com.mobileagent.core.model.ScreenState
import com.mobileagent.core.model.TakeoverTriggerType
import kotlinx.serialization.json.JsonObject

data class GuiSafetyContext(
    val screenState: ScreenState? = null,
    val targetNode: CompactUiNode? = null,
    val inputText: String? = null,
    val isSecureScreen: Boolean = screenState?.isSecureScreen ?: false,
)

data class TakeoverDetectionResult(
    val triggerType: TakeoverTriggerType,
    val reason: String,
)

object HumanTakeoverDetector {
    private val interactiveDeviceTools = setOf(
        "device.click_node",
        "device.click_point",
        "device.long_press",
        "device.input_text",
        "device.swipe",
    )

    private val passwordKeywords = listOf(
        "支付密码",
        "交易密码",
        "登录密码",
        "密码",
        "password",
        "passcode",
        "pin码",
    )

    private val verificationKeywords = listOf(
        "图形验证码",
        "滑动验证",
        "滑块验证",
        "拼图验证",
        "安全验证",
        "短信验证码",
        "动态口令",
        "人机验证",
        "指纹验证",
        "面容id",
        "人脸识别",
        "刷脸验证",
        "验证码",
        "captcha",
        "verify you are human",
        "verification code",
        "one-time password",
        "biometric",
        "fingerprint",
        "face id",
        "2fa",
        "otp",
    )

    fun detect(
        toolName: String,
        arguments: JsonObject,
        guiContext: GuiSafetyContext?,
    ): TakeoverDetectionResult? {
        if (guiContext == null) return null
        val screen = guiContext.screenState

        if (guiContext.isSecureScreen || screen?.isSecureScreen == true) {
            return TakeoverDetectionResult(
                triggerType = TakeoverTriggerType.SECURE_SCREEN,
                reason = "检测到 FLAG_SECURE 安全界面，需人工接管完成操作",
            )
        }

        val isInteractiveAction = toolName in interactiveDeviceTools
        val targetNode = guiContext.targetNode

        val passwordKeyword = targetNode?.let { node ->
            findPasswordKeyword(node.label) ?: findPasswordKeyword(node.viewId.orEmpty())
        }
        val targetRequiresPasswordInput = targetNode == null ||
            targetNode.isEditable ||
            targetNode.isClickable ||
            targetNode.role.equals("input", ignoreCase = true) ||
            toolName == "device.input_text"

        when {
            targetNode?.isPassword == true -> {
                return TakeoverDetectionResult(
                    triggerType = TakeoverTriggerType.PASSWORD_INPUT,
                    reason = "检测到密码输入框，需人工接管输入",
                )
            }

            passwordKeyword != null -> {
                val targetLabel = targetNode?.label?.takeIf { it.isNotBlank() }
                    ?: targetNode?.viewId
                    ?: passwordKeyword
                return TakeoverDetectionResult(
                    triggerType = TakeoverTriggerType.PASSWORD_INPUT,
                    reason = "检测到密码相关元素「$targetLabel」，需人工接管输入",
                )
            }

            isInteractiveAction &&
                screen?.hasPasswordField == true &&
                targetRequiresPasswordInput -> {
                return TakeoverDetectionResult(
                    triggerType = TakeoverTriggerType.PASSWORD_INPUT,
                    reason = "当前界面包含密码输入框，需人工接管完成输入",
                )
            }
        }

        if (isInteractiveAction) {
            val targetVerificationKeyword = targetNode?.let { node ->
                findVerificationKeyword(node.label) ?: findVerificationKeyword(node.viewId.orEmpty())
            }
            if (targetVerificationKeyword != null) {
                return TakeoverDetectionResult(
                    triggerType = TakeoverTriggerType.CAPTCHA_OR_OTP,
                    reason = "检测到验证/人机校验元素（命中「$targetVerificationKeyword」），需人工接管完成验证",
                )
            }

            val screenVerificationKeyword = screen?.let { state ->
                findVerificationKeyword(collectVisibleScreenText(state))
            }
            if (screenVerificationKeyword != null) {
                return TakeoverDetectionResult(
                    triggerType = TakeoverTriggerType.CAPTCHA_OR_OTP,
                    reason = "检测到验证码/安全验证界面（命中「$screenVerificationKeyword」），需人工接管完成验证",
                )
            }
        }

        return null
    }

    fun detectOnScreen(screenState: ScreenState): TakeoverDetectionResult? {
        if (screenState.isSecureScreen) {
            return TakeoverDetectionResult(
                triggerType = TakeoverTriggerType.SECURE_SCREEN,
                reason = "检测到 FLAG_SECURE 安全界面，需人工接管完成操作",
            )
        }
        return null
    }

    private fun collectVisibleScreenText(screenState: ScreenState): String = buildString {
        if (screenState.compactTreeText.isNotBlank()) {
            append(screenState.compactTreeText)
            append(' ')
        }
        screenState.compactNodes.forEach { node ->
            if (node.label.isNotBlank()) {
                append(node.label)
                append(' ')
            }
            if (!node.viewId.isNullOrBlank()) {
                append(node.viewId)
                append(' ')
            }
        }
        screenState.nodes.forEach { node ->
            listOf(node.text, node.contentDescription, node.hintText)
                .filterNotNull()
                .filter { it.isNotBlank() }
                .forEach { value ->
                    append(value)
                    append(' ')
                }
        }
    }

    private fun findPasswordKeyword(text: String): String? {
        if (text.isBlank()) return null
        return passwordKeywords.firstOrNull { keyword -> matchesKeyword(text, keyword) }
    }

    private fun findVerificationKeyword(text: String): String? {
        if (text.isBlank()) return null
        return verificationKeywords.firstOrNull { keyword -> matchesKeyword(text, keyword) }
    }

    private fun matchesKeyword(text: String, keyword: String): Boolean {
        if (text.isBlank()) return false
        val lowerText = text.lowercase()
        val lowerKeyword = keyword.lowercase()
        val isAsciiWord = lowerKeyword.all { ch ->
            ch.code < 128 && (ch.isLetterOrDigit() || ch == '_' || ch == '-' || ch == ' ')
        }
        return if (isAsciiWord) {
            Regex("""(^|[^a-z0-9])${Regex.escape(lowerKeyword)}([^a-z0-9]|$)""")
                .containsMatchIn(lowerText)
        } else {
            lowerText.contains(lowerKeyword)
        }
    }
}
