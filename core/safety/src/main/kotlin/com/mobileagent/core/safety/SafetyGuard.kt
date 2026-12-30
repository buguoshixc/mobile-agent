package com.mobileagent.core.safety

import com.mobileagent.core.model.SafetyDecision
import com.mobileagent.core.model.TakeoverTriggerType
import com.mobileagent.core.model.ToolCallRequest
import com.mobileagent.core.model.ToolDefinition
import com.mobileagent.core.model.ToolRiskHint
import com.mobileagent.core.model.ToolRiskOverride
import com.mobileagent.core.model.ToolSource
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

data class SafetyEvaluation(
    val decision: SafetyDecision,
    val effectiveRisk: ToolRiskHint,
    val reason: String,
    val takeoverTriggerType: TakeoverTriggerType? = null,
)

class SafetyGuard(
    private val inspectMutatingKeywords: Boolean = true,
) {
    fun evaluate(
        tool: ToolDefinition,
        request: ToolCallRequest,
        guiContext: GuiSafetyContext? = null,
    ): SafetyEvaluation {
        if (tool.riskHint == ToolRiskHint.HUMAN_TAKEOVER) {
            val modelReason = (request.arguments["reason"] as? JsonPrimitive)
                ?.contentOrNull
                ?.takeIf { it.isNotBlank() }
            return SafetyEvaluation(
                decision = SafetyDecision.HUMAN_TAKEOVER,
                effectiveRisk = ToolRiskHint.HUMAN_TAKEOVER,
                reason = modelReason ?: "该工具需要人工接管完成操作",
                takeoverTriggerType = TakeoverTriggerType.MODEL_REQUESTED,
            )
        }

        if (tool.source == ToolSource.DEVICE) {
            val detected = HumanTakeoverDetector.detect(tool.name, request.arguments, guiContext)
            if (detected != null) {
                return SafetyEvaluation(
                    decision = SafetyDecision.HUMAN_TAKEOVER,
                    effectiveRisk = ToolRiskHint.HUMAN_TAKEOVER,
                    reason = detected.reason,
                    takeoverTriggerType = detected.triggerType,
                )
            }
        }

        if (tool.source == ToolSource.DEVICE && tool.name == "device.open_url") {
            val rawUrl = (request.arguments["url"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val urlRisk = UrlSafetyPolicy.assess(rawUrl)
            if (urlRisk is UrlRiskAssessment.Blocked) {
                return SafetyEvaluation(
                    decision = SafetyDecision.BLOCKED,
                    effectiveRisk = ToolRiskHint.DESTRUCTIVE,
                    reason = urlRisk.reason,
                )
            }
        }

        when (tool.riskOverride) {
            ToolRiskOverride.ALWAYS_CONFIRM -> {
                return SafetyEvaluation(
                    decision = SafetyDecision.CONFIRM_REQUIRED,
                    effectiveRisk = ToolRiskHint.DESTRUCTIVE,
                    reason = "用户已将工具 ${tool.name} 标记为「始终需确认」",
                )
            }

            ToolRiskOverride.ALWAYS_ALLOW -> {
                return SafetyEvaluation(
                    decision = SafetyDecision.SAFE,
                    effectiveRisk = tool.riskHint,
                    reason = "用户已将工具 ${tool.name} 标记为「始终免确认」",
                )
            }

            ToolRiskOverride.AUTO -> Unit
        }

        if (tool.source == ToolSource.DEVICE && tool.name == "device.open_url") {
            val rawUrl = (request.arguments["url"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            when (val urlRisk = UrlSafetyPolicy.assess(rawUrl)) {
                is UrlRiskAssessment.Blocked -> {
                    return SafetyEvaluation(
                        decision = SafetyDecision.BLOCKED,
                        effectiveRisk = ToolRiskHint.DESTRUCTIVE,
                        reason = urlRisk.reason,
                    )
                }

                is UrlRiskAssessment.ConfirmRequired -> {
                    return SafetyEvaluation(
                        decision = SafetyDecision.CONFIRM_REQUIRED,
                        effectiveRisk = ToolRiskHint.DESTRUCTIVE,
                        reason = urlRisk.reason,
                    )
                }

                UrlRiskAssessment.Safe -> {
                    return SafetyEvaluation(
                        decision = SafetyDecision.SAFE,
                        effectiveRisk = ToolRiskHint.MUTATING,
                        reason = "常规网页/应用链接未命中高危策略，自动放行",
                    )
                }
            }
        }

        if (tool.source == ToolSource.DEVICE && tool.name in interactiveDeviceTools) {
            val guiKeywordHit = detectGuiHighRiskAction(guiContext, request.arguments)
            if (guiKeywordHit != null) {
                return SafetyEvaluation(
                    decision = SafetyDecision.CONFIRM_REQUIRED,
                    effectiveRisk = ToolRiskHint.DESTRUCTIVE,
                    reason = guiKeywordHit,
                )
            }
        }

        return when (tool.riskHint) {
            ToolRiskHint.READ_ONLY -> SafetyEvaluation(
                decision = SafetyDecision.SAFE,
                effectiveRisk = ToolRiskHint.READ_ONLY,
                reason = "只读工具（readOnlyHint=true），自动放行",
            )

            ToolRiskHint.DESTRUCTIVE -> SafetyEvaluation(
                decision = SafetyDecision.CONFIRM_REQUIRED,
                effectiveRisk = ToolRiskHint.DESTRUCTIVE,
                reason = "检测到破坏性/高危工具（destructiveHint=true），需人工审批确认",
            )

            ToolRiskHint.MUTATING -> {
                if (inspectMutatingKeywords) {
                    val matchedInName = HighRiskKeywordDetector.findMatchedKeyword(tool.originalName)
                        ?: HighRiskKeywordDetector.findMatchedKeyword(tool.name)
                    if (matchedInName != null) {
                        return SafetyEvaluation(
                            decision = SafetyDecision.CONFIRM_REQUIRED,
                            effectiveRisk = ToolRiskHint.DESTRUCTIVE,
                            reason = "工具名命中高危操作关键词「$matchedInName」，需人工审批确认",
                        )
                    }
                    val matchedInArgs = HighRiskKeywordDetector.findMatchedKeyword(request.arguments.toString())
                    if (matchedInArgs != null) {
                        return SafetyEvaluation(
                            decision = SafetyDecision.CONFIRM_REQUIRED,
                            effectiveRisk = ToolRiskHint.DESTRUCTIVE,
                            reason = "工具参数命中高危操作关键词「$matchedInArgs」，需人工审批确认",
                        )
                    }
                }
                SafetyEvaluation(
                    decision = SafetyDecision.SAFE,
                    effectiveRisk = ToolRiskHint.MUTATING,
                    reason = "普通变更工具未命中高危策略，自动放行",
                )
            }

            ToolRiskHint.HUMAN_TAKEOVER -> SafetyEvaluation(
                decision = SafetyDecision.HUMAN_TAKEOVER,
                effectiveRisk = ToolRiskHint.HUMAN_TAKEOVER,
                reason = "该工具需要人工接管",
            )
        }
    }

    private fun detectGuiHighRiskAction(
        guiContext: GuiSafetyContext?,
        arguments: kotlinx.serialization.json.JsonObject,
    ): String? {
        val targetNode = guiContext?.targetNode
        val label = targetNode?.label.orEmpty()
        if (label.isNotBlank()) {
            val matched = HighRiskKeywordDetector.findMatchedKeyword(label)
            if (matched != null) {
                return "目标元素「$label」命中高危关键词「$matched」，需人工审批确认"
            }
        }

        val viewId = targetNode?.viewId.orEmpty()
        if (viewId.isNotBlank()) {
            val matched = HighRiskKeywordDetector.findMatchedKeyword(viewId)
            if (matched != null) {
                return "目标元素标识「$viewId」命中高危关键词「$matched」，需人工审批确认"
            }
        }

        val inputText = guiContext?.inputText.orEmpty()
        if (inputText.isNotBlank()) {
            val matched = HighRiskKeywordDetector.findMatchedKeyword(inputText)
            if (matched != null) {
                return "输入文本命中高危关键词「$matched」，需人工审批确认"
            }
        }

        val argsText = arguments.toString()
        val matchedInArgs = HighRiskKeywordDetector.findMatchedKeyword(argsText)
        if (matchedInArgs != null) {
            return "操作参数命中高危关键词「$matchedInArgs」，需人工审批确认"
        }
        return null
    }

    private companion object {
        val interactiveDeviceTools = setOf(
            "device.click_node",
            "device.click_point",
            "device.long_press",
            "device.input_text",
            "device.swipe",
        )
    }
}
