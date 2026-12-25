package com.mobileagent.core.mcp

import com.mobileagent.core.model.McpToolAnnotations
import com.mobileagent.core.model.ToolRiskHint

object McpRiskMapper {
    fun deriveRiskHint(annotations: McpToolAnnotations?): ToolRiskHint {
        if (annotations?.destructiveHint == true) return ToolRiskHint.DESTRUCTIVE
        if (annotations?.readOnlyHint == true) return ToolRiskHint.READ_ONLY
        return ToolRiskHint.MUTATING
    }
}
