package com.mobileagent.core.agent

import com.mobileagent.core.agent.device.DeviceActionOutcome
import com.mobileagent.core.agent.device.DeviceAutomationGateway
import com.mobileagent.core.agent.device.DeviceToolFactory
import com.mobileagent.core.agent.device.DeviceToolNames
import com.mobileagent.core.llm.LlmGateway
import com.mobileagent.core.model.AgentState
import com.mobileagent.core.model.ApprovalRequest
import com.mobileagent.core.model.ApprovalResponse
import com.mobileagent.core.model.CompactUiNode
import com.mobileagent.core.model.ConnectionTestResult
import com.mobileagent.core.model.ExecutionRun
import com.mobileagent.core.model.ExecutionStep
import com.mobileagent.core.model.ExecutionStepType
import com.mobileagent.core.model.ForegroundAppInfo
import com.mobileagent.core.model.InstalledAppInfo
import com.mobileagent.core.model.LlmRequest
import com.mobileagent.core.model.LlmResponse
import com.mobileagent.core.model.LlmStreamEvent
import com.mobileagent.core.model.MacroNodeSelector
import com.mobileagent.core.model.MacroParameter
import com.mobileagent.core.model.MacroPlan
import com.mobileagent.core.model.MacroStep
import com.mobileagent.core.model.MacroStepType
import com.mobileagent.core.model.ModelProfile
import com.mobileagent.core.model.ModelRoutingConfig
import com.mobileagent.core.model.NormalizedBounds
import com.mobileagent.core.model.ResolvedModelConfig
import com.mobileagent.core.model.ScreenState
import com.mobileagent.core.model.SkillDefinition
import com.mobileagent.core.model.UiBounds
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ParameterizedMacroAndOpenUrlTest {

    @Test
    fun `extractFromTrace parameterizes input steps when parameterizeInputs is enabled`() {
        val run = ExecutionRun(
            id = "run_param",
            sessionId = "s1",
            status = AgentState.COMPLETED,
            plannerModel = "gpt-4o",
        )
        val preSnapshot = """
            App: 美团 (com.sankuai.meituan) | Screen: 1080x2400
            [1] input "搜索商家或商品" (40,120,960,220) [editable, id=com.sankuai.meituan:id/search_box]
        """.trimIndent()
        val steps = listOf(
            ExecutionStep(
                id = "st1",
                runId = run.id,
                stepIndex = 0,
                stepType = ExecutionStepType.TOOL_CALL,
                foregroundPackage = "com.sankuai.meituan",
                uiTreeSnapshot = preSnapshot,
                toolName = DeviceToolNames.OPEN_APP,
                toolArgsJson = """{"package_name":"com.sankuai.meituan"}""",
                toolResultJson = """{"success":true}""",
            ),
            ExecutionStep(
                id = "st2",
                runId = run.id,
                stepIndex = 1,
                stepType = ExecutionStepType.TOOL_CALL,
                foregroundPackage = "com.sankuai.meituan",
                uiTreeSnapshot = preSnapshot,
                toolName = DeviceToolNames.INPUT_TEXT,
                toolArgsJson = """{"node_id":1,"text":"瑞幸咖啡","submit":true}""",
                toolResultJson = """{"success":true}""",
            ),
        )

        val plan = MacroPlanExtractor.extractFromTrace(
            run = run,
            steps = steps,
            name = "美团搜索",
            originalGoal = "打开美团搜索瑞幸咖啡",
            parameterizeInputs = true,
        )
        assertNotNull(plan)
        assertTrue(plan!!.hasParameters)
        assertEquals(1, plan.parameters.size)
        assertEquals("query", plan.parameters.first().key)
        assertEquals("瑞幸咖啡", plan.parameters.first().defaultValue)
        assertEquals("{{query}}", plan.steps[1].textInput)
    }

    @Test
    fun `findMatchingMacroSkillWithParams extracts inline trailing argument and key-value slots`() {
        val searchSkill = SkillDefinition(
            id = "sk_search",
            name = "美团搜索",
            triggerKeywords = listOf("美团搜索"),
            macroPlan = MacroPlan(
                id = "m1",
                name = "美团搜索",
                steps = listOf(
                    MacroStep(
                        stepIndex = 0,
                        actionType = MacroStepType.INPUT_TEXT,
                        toolName = DeviceToolNames.INPUT_TEXT,
                        textInput = "{{query}}",
                    ),
                ),
                parameters = listOf(MacroParameter(key = "query", label = "关键词", defaultValue = "咖啡")),
            ),
        )
        val multiSkill = SkillDefinition(
            id = "sk_msg",
            name = "发消息",
            triggerKeywords = listOf("发消息"),
            macroPlan = MacroPlan(
                id = "m2",
                name = "发消息",
                steps = listOf(
                    MacroStep(
                        stepIndex = 0,
                        actionType = MacroStepType.INPUT_TEXT,
                        toolName = DeviceToolNames.INPUT_TEXT,
                        textInput = "{{recipient}}: {{body}}",
                    ),
                ),
                parameters = listOf(
                    MacroParameter(key = "recipient", label = "收件人", defaultValue = "张三"),
                    MacroParameter(key = "body", label = "内容", defaultValue = "你好"),
                ),
            ),
        )

        val singleMatch = SkillPromptInjector.findMatchingMacroSkillWithParams(
            skills = listOf(searchSkill, multiSkill),
            userText = "美团搜索 霸王茶姬",
        )
        assertEquals("sk_search", singleMatch?.skill?.id)
        assertEquals(mapOf("query" to "霸王茶姬"), singleMatch?.extractedParameters)

        val multiMatch = SkillPromptInjector.findMatchingMacroSkillWithParams(
            skills = listOf(searchSkill, multiSkill),
            userText = "发消息 收件人=李四 内容=\"明天见\"",
        )
        assertEquals("sk_msg", multiMatch?.skill?.id)
        assertEquals(mapOf("recipient" to "李四", "body" to "明天见"), multiMatch?.extractedParameters)
    }

    @Test
    fun `MacroReplayEngine substitutes runtime parameters and executes OPEN_URL with zero tokens`() = runTest {
        val recordedUrls = mutableListOf<String>()
        val recordedInputs = mutableListOf<String>()
        val searchNode = CompactUiNode(
            nodeId = 1,
            nodeKey = "w1:0/1",
            role = "input",
            label = "搜索",
            bounds = UiBounds(40, 100, 960, 200),
            normalizedBounds = NormalizedBounds(37, 42, 889, 83),
            isEditable = true,
            viewId = "com.demo:id/search",
        )
        val screen = ScreenState(
            foregroundApp = ForegroundAppInfo("com.demo", "Demo"),
            width = 1080,
            height = 2400,
            compactNodes = listOf(searchNode),
            compactTreeText = "App: Demo (com.demo) | Screen: 1080x2400\n[1] input \"搜索\" (40,100,960,200)",
            screenSignature = "sig_demo",
        )
        val gateway = FakeGateway(screen, recordedUrls, recordedInputs)
        val registry = ToolRegistry().apply { registerAll(DeviceToolFactory.createAll(gateway)) }
        val orchestrator = AgentOrchestrator(NoOpLlmGateway, registry)
        val replayEngine = MacroReplayEngine(orchestrator, registry)

        val plan = MacroPlan(
            id = "m_url_search",
            name = "直达搜索",
            parameters = listOf(MacroParameter(key = "query", label = "搜索词", defaultValue = "默认")),
            steps = listOf(
                MacroStep(
                    stepIndex = 0,
                    actionType = MacroStepType.OPEN_URL,
                    toolName = DeviceToolNames.OPEN_URL,
                    url = "https://example.com/search?q={{query}}",
                ),
                MacroStep(
                    stepIndex = 1,
                    actionType = MacroStepType.INPUT_TEXT,
                    toolName = DeviceToolNames.INPUT_TEXT,
                    selector = MacroNodeSelector(viewId = "com.demo:id/search", label = "搜索"),
                    textInput = "{{query}}",
                    submit = true,
                ),
            ),
        )

        val events = replayEngine.replayWithAgentFallback(
            plan = plan,
            sessionId = "s1",
            history = emptyList(),
            userGoal = "直达搜索 抹茶拿铁",
            routing = null,
            approvalHandler = object : ApprovalHandler {
                override suspend fun requestApproval(request: ApprovalRequest): ApprovalResponse =
                    ApprovalResponse(requestId = request.id, approved = true)
            },
            deviceGateway = gateway,
            parameterValues = mapOf("query" to "抹茶拿铁"),
        ).toList()

        val finished = events.filterIsInstance<AgentRunEvent.RunFinished>().single()
        assertEquals(AgentState.COMPLETED, finished.run.status)
        assertEquals(0, finished.run.totalInputTokens)
        assertEquals(listOf("https://example.com/search?q=抹茶拿铁"), recordedUrls)
        assertEquals(listOf("抹茶拿铁"), recordedInputs)
    }

    @Test
    fun `OpenUrlTool rejects blocked javascript scheme directly`() = runTest {
        val gateway = FakeGateway(ScreenState(), mutableListOf(), mutableListOf())
        val tool = DeviceToolFactory.createAll(gateway).first { it.definition.name == DeviceToolNames.OPEN_URL }

        val blocked = tool.execute("c1", buildJsonObject { put("url", "javascript:alert(1)") })
        assertTrue(blocked.isError)
        assertTrue(blocked.content.contains("URL_BLOCKED"))

        val allowed = tool.execute("c2", buildJsonObject { put("url", "https://example.com") })
        assertFalse(allowed.isError)
    }

    private class FakeGateway(
        private val screen: ScreenState,
        private val recordedUrls: MutableList<String>,
        private val recordedInputs: MutableList<String>,
    ) : DeviceAutomationGateway {
        override suspend fun isAvailable(): Boolean = true
        override suspend fun captureScreen(includeVisual: Boolean, forceVisual: Boolean, runId: String?, stepIndex: Int?) = screen
        override suspend fun listApps(query: String?): List<InstalledAppInfo> = emptyList()
        override suspend fun openApp(packageName: String) = DeviceActionOutcome(true, "opened", screen)
        override suspend fun openUrl(url: String): DeviceActionOutcome {
            recordedUrls.add(url)
            return DeviceActionOutcome(true, "opened url $url", screen)
        }
        override suspend fun clickNode(nodeId: Int) = DeviceActionOutcome(true, "clicked", screen)
        override suspend fun clickPoint(normX: Int, normY: Int) = DeviceActionOutcome(true, "clicked", screen)
        override suspend fun longPress(nodeId: Int?, normX: Int?, normY: Int?, durationMs: Long) = DeviceActionOutcome(true, "lp", screen)
        override suspend fun inputText(text: String, nodeId: Int?, submit: Boolean): DeviceActionOutcome {
            recordedInputs.add(text)
            return DeviceActionOutcome(true, "input", screen)
        }
        override suspend fun swipe(direction: String?, startX: Int?, startY: Int?, endX: Int?, endY: Int?, durationMs: Long) = DeviceActionOutcome(true, "swipe", screen)
        override suspend fun navigate(action: String) = DeviceActionOutcome(true, "nav", screen)
        override suspend fun waitSeconds(seconds: Double) = DeviceActionOutcome(true, "wait", screen)
        override fun getLatestScreenState(): ScreenState = screen
        override fun resolveNodeById(nodeId: Int): CompactUiNode? = screen.findNodeById(nodeId)
        override fun resolveNodeAtNormalizedPoint(normX: Int, normY: Int): CompactUiNode? = screen.findSmallestNodeAtNormalizedPoint(normX, normY)
    }

    private object NoOpLlmGateway : LlmGateway {
        override fun resolveTargetModel(routing: ModelRoutingConfig, request: LlmRequest): ResolvedModelConfig = routing.planner
        override suspend fun complete(routing: ModelRoutingConfig, request: LlmRequest): LlmResponse = error("unused")
        override fun stream(routing: ModelRoutingConfig, request: LlmRequest): Flow<LlmStreamEvent> = flowOf()
        override suspend fun testConnection(profile: ModelProfile, apiKey: String, customHeaders: Map<String, String>): ConnectionTestResult = error("unused")
    }
}
