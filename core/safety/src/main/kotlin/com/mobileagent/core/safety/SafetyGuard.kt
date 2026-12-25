package com.mobileagent.core.safety

import com.mobileagent.core.model.SafetyDecision
import com.mobileagent.core.model.ToolCallRequest
import com.mobileagent.core.model.ToolDefinition
import com.mobileagent.core.model.ToolRiskHint
import com.mobileagent.core.model.ToolRiskOverride

data class SafetyEvaluation(
    val decision: SafetyDecision,
    val effectiveRisk: ToolRiskHint,
    val reason: String,
)

class SafetyGuard(
    private val inspectMutatingKeywords: Boolean = true,
) {
    fun evaluate(
        tool: ToolDefinition,
        request: ToolCallRequest,
    ): SafetyEvaluation {
        if (tool.riskHint == ToolRiskHint.HUMAN_TAKEOVER) {
            return SafetyEvaluation(
                decision = SafetyDecision.HUMAN_TAKEOVER,
                effectiveRisk = ToolRiskHint.HUMAN_TAKEOVER,
                reason = "该工具需要人工接管完成操作",
            )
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
}
