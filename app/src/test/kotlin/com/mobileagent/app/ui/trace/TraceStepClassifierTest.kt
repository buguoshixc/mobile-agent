package com.mobileagent.app.ui.trace

import com.mobileagent.core.model.ExecutionStep
import com.mobileagent.core.model.ExecutionStepType
import com.mobileagent.core.model.SafetyDecision
import org.junit.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TraceStepClassifierTest {

    @Test
    fun classifiesMcpAndGuiStepsAccurately() {
        val mcpStep = ExecutionStep(
            id = "s1",
            runId = "r1",
            stepIndex = 0,
            stepType = ExecutionStepType.TOOL_CALL,
            toolName = "mcp.notion.search_pages",
        )
        val guiStep = ExecutionStep(
            id = "s2",
            runId = "r1",
            stepIndex = 1,
            stepType = ExecutionStepType.TOOL_CALL,
            toolName = "device.click_node",
            safetyDecision = SafetyDecision.APPROVED,
        )

        assertTrue(TraceStepClassifier.isMcpStep(mcpStep))
        assertFalse(TraceStepClassifier.isGuiStep(mcpStep))
        assertTrue(TraceStepClassifier.matches(mcpStep, TraceStepFilter.ALL))
        assertTrue(TraceStepClassifier.matches(mcpStep, TraceStepFilter.MCP))
        assertFalse(TraceStepClassifier.matches(mcpStep, TraceStepFilter.GUI))

        assertTrue(TraceStepClassifier.isGuiStep(guiStep))
        assertFalse(TraceStepClassifier.isMcpStep(guiStep))
        assertTrue(TraceStepClassifier.matches(guiStep, TraceStepFilter.GUI))
        assertTrue(TraceStepClassifier.matches(guiStep, TraceStepFilter.SAFETY))
        assertFalse(TraceStepClassifier.matches(guiStep, TraceStepFilter.MCP))
    }

    @Test
    fun classifiesLlmSafetyAndErrorSteps() {
        val llmStep = ExecutionStep(
            id = "s3",
            runId = "r1",
            stepIndex = 2,
            stepType = ExecutionStepType.FINAL_ANSWER,
            thoughtText = "完成",
        )
        val takeoverStep = ExecutionStep(
            id = "s4",
            runId = "r1",
            stepIndex = 3,
            stepType = ExecutionStepType.HUMAN_TAKEOVER,
            safetyDecision = SafetyDecision.HUMAN_TAKEOVER,
        )
        val errorStep = ExecutionStep(
            id = "s5",
            runId = "r1",
            stepIndex = 4,
            stepType = ExecutionStepType.ERROR,
            thoughtText = "network timeout",
        )

        assertTrue(TraceStepClassifier.matches(llmStep, TraceStepFilter.LLM))
        assertFalse(TraceStepClassifier.matches(llmStep, TraceStepFilter.ERROR))

        assertTrue(TraceStepClassifier.matches(takeoverStep, TraceStepFilter.SAFETY))
        assertFalse(TraceStepClassifier.matches(takeoverStep, TraceStepFilter.LLM))

        assertTrue(TraceStepClassifier.matches(errorStep, TraceStepFilter.ERROR))
        assertFalse(TraceStepClassifier.matches(errorStep, TraceStepFilter.SAFETY))
    }
}
