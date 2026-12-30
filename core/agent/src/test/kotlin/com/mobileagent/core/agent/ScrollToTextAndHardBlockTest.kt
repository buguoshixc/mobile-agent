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
import com.mobileagent.core.model.LlmMessage
import com.mobileagent.core.model.LlmRequest
import com.mobileagent.core.model.LlmResponse
import com.mobileagent.core.model.LlmStreamEvent
import com.mobileagent.core.model.MacroParameter
import com.mobileagent.core.model.MacroPlan
import com.mobileagent.core.model.MacroStep
import com.mobileagent.core.model.MacroStepType
import com.mobileagent.core.model.ModelProfile
import com.mobileagent.core.model.ModelRoutingConfig
import com.mobileagent.core.model.NormalizedBounds
import com.mobileagent.core.model.ResolvedModelConfig
import com.mobileagent.core.model.SafetyDecision
import com.mobileagent.core.model.ScreenState
import com.mobileagent.core.model.ToolCall
import com.mobileagent.core.model.UiBounds
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrollToTextAndHardBlockTest {

    private fun screen(
        signature: String,
        labels: List<String>,
        isSecure: Boolean = false,
    ): ScreenState {
        val nodes = labels.mapIndexed { idx, label ->
            CompactUiNode(
                nodeId = idx + 1,
                nodeKey = "k_${idx + 1}",
                role = "btn",
                label = label,
                bounds = UiBounds(0, idx * 100, 1000, (idx + 1) * 100),
                normalizedBounds = NormalizedBounds(0, idx * 50, 1000, (idx + 1) * 50),
                isClickable = true,
            )
        }
        return ScreenState(
            foregroundApp = ForegroundAppInfo("com.android.settings", "设置"),
            width = 1080,
            height = 2400,
            compactNodes = nodes,
            compactTreeText = nodes.joinToString("\n") { "[${it.nodeId}] btn \"${it.label}\"" },
            screenSignature = signature,
            isSecureScreen = isSecure,
        )
    }

    private class ScriptedScrollGateway(
        private val screens: List<ScreenState>,
    ) : DeviceAutomationGateway {
        var cursor = 0
        var swipeCount = 0

        override suspend fun isAvailable(): Boolean = true

        override suspend fun captureScreen(
            includeVisual: Boolean,
            forceVisual: Boolean,
            runId: String?,
            stepIndex: Int?,
        ): ScreenState = screens[cursor.coerceIn(0, screens.lastIndex)]

        override suspend fun listApps(query: String?): List<InstalledAppInfo> = emptyList()
        override suspend fun openApp(packageName: String) = DeviceActionOutcome(true, "ok", captureScreen())
        override suspend fun openUrl(url: String) = DeviceActionOutcome(true, "ok", captureScreen())
        override suspend fun clickNode(nodeId: Int) = DeviceActionOutcome(true, "ok", captureScreen())
        override suspend fun clickPoint(normX: Int, normY: Int) = DeviceActionOutcome(true, "ok", captureScreen())
        override suspend fun longPress(nodeId: Int?, normX: Int?, normY: Int?, durationMs: Long) =
            DeviceActionOutcome(true, "ok", captureScreen())

        override suspend fun inputText(text: String, nodeId: Int?, submit: Boolean) =
            DeviceActionOutcome(true, "ok", captureScreen())

        override suspend fun swipe(
            direction: String?,
            startX: Int?,
            startY: Int?,
            endX: Int?,
            endY: Int?,
            durationMs: Long,
        ): DeviceActionOutcome {
            swipeCount++
            if (cursor < screens.lastIndex) cursor++
            return DeviceActionOutcome(true, "swiped $direction", screens[cursor])
        }

        override suspend fun navigate(action: String) = DeviceActionOutcome(true, "ok", captureScreen())
        override suspend fun waitSeconds(seconds: Double) = DeviceActionOutcome(true, "ok", captureScreen())
        override fun getLatestScreenState(): ScreenState = screens[cursor.coerceIn(0, screens.lastIndex)]
        override fun resolveNodeById(nodeId: Int): CompactUiNode? = getLatestScreenState().findNodeById(nodeId)
        override fun resolveNodeAtNormalizedPoint(normX: Int, normY: Int): CompactUiNode? = null
    }

    @Test
    fun scrollToTextFindsTargetAfterSwipesAndStopsOnEdge() = runTest {
        val gateway = ScriptedScrollGateway(
            listOf(
                screen("sig_1", listOf("WLAN", "蓝牙")),
                screen("sig_2", listOf("显示", "声音")),
                screen("sig_3", listOf("电池优化", "应用管理")),
            ),
        )
        val tool = DeviceToolFactory.createAll(gateway).first { it.definition.name == DeviceToolNames.SCROLL_TO_TEXT }
        val res = tool.execute(
            "c1",
            buildJsonObject {
                put("text", "电池优化")
                put("direction", "up")
                put("max_swipes", 5)
            },
        )
        assertFalse(res.isError)
        val obj = Json.parseToJsonElement(res.content).jsonObject
        assertTrue(obj["found"]!!.jsonPrimitive.boolean)
        assertEquals(1, obj["matchedNodeId"]!!.jsonPrimitive.int)
        assertEquals(2, obj["swipesPerformed"]!!.jsonPrimitive.int)
        assertEquals(2, gateway.swipeCount)

        // Edge detection when bottom repeats
        val edgeGateway = ScriptedScrollGateway(
            listOf(
                screen("sig_top", listOf("A")),
                screen("sig_end", listOf("B")),
                screen("sig_end", listOf("B")),
                screen("sig_end", listOf("B")),
            ),
        )
        val edgeTool = DeviceToolFactory.createAll(edgeGateway).first { it.definition.name == DeviceToolNames.SCROLL_TO_TEXT }
        val edgeRes = edgeTool.execute(
            "c2",
            buildJsonObject {
                put("text", "不存在的设置")
                put("max_swipes", 8)
            },
        )
        val edgeObj = Json.parseToJsonElement(edgeRes.content).jsonObject
        assertFalse(edgeObj["found"]!!.jsonPrimitive.boolean)
        assertTrue(edgeObj["reachedEdge"]!!.jsonPrimitive.boolean)
        assertEquals(3, edgeObj["swipesPerformed"]!!.jsonPrimitive.int)
    }

    @Test
    fun stuckDetectorCatchesOscillationAndRepeatedToolCalls() {
        val detector = StuckDetector(threshold = 3)
        // Ping-pong oscillation: A -> B -> A -> B
        assertEquals(StuckEscalation.NONE, detector.recordPostActionSignature("sig_A", alreadyVisual = false))
        assertEquals(StuckEscalation.NONE, detector.recordPostActionSignature("sig_B", alreadyVisual = false))
        assertEquals(StuckEscalation.NONE, detector.recordPostActionSignature("sig_A", alreadyVisual = false))
        assertEquals(StuckEscalation.UPGRADE_TO_SOM, detector.recordPostActionSignature("sig_B", alreadyVisual = false))
        assertEquals(StuckCause.SCREEN_OSCILLATION, detector.lastCause)

        // Continuing oscillation escalates to recovery hint
        assertEquals(StuckEscalation.INJECT_RECOVERY_HINT, detector.recordPostActionSignature("sig_A", alreadyVisual = true))

        // Repeated identical tool calls
        detector.reset()
        assertEquals(StuckEscalation.NONE, detector.recordToolCall("mcp.demo.search", """{"q":"a"}"""))
        assertEquals(StuckEscalation.NONE, detector.recordToolCall("mcp.demo.search", """{"q":"a"}"""))
        assertEquals(StuckEscalation.INJECT_RECOVERY_HINT, detector.recordToolCall("mcp.demo.search", """{"q":"a"}"""))
        assertEquals(StuckCause.REPEATED_TOOL_CALL, detector.lastCause)
    }

    @Test
    fun orchestratorHardBlocksDangerousUrlWithoutPromptingApproval() = runTest {
        val gateway = ScriptedScrollGateway(listOf(screen("sig_1", listOf("主页"))))
        val registry = ToolRegistry().apply { registerAll(DeviceToolFactory.createAll(gateway)) }
        var llmTurns = 0
        val fakeLlm = object : LlmGateway {
            override fun resolveTargetModel(routing: ModelRoutingConfig, request: LlmRequest) = routing.planner
            override suspend fun complete(routing: ModelRoutingConfig, request: LlmRequest) = LlmResponse("done")
            override fun stream(routing: ModelRoutingConfig, request: LlmRequest): Flow<LlmStreamEvent> {
                llmTurns++
                return if (llmTurns == 1) {
                    flowOf(
                        LlmStreamEvent.Completed(
                            LlmResponse(
                                text = "",
                                toolCalls = listOf(
                                    ToolCall(
                                        id = "call_bad_url",
                                        name = DeviceToolNames.OPEN_URL,
                                        arguments = buildJsonObject { put("url", "javascript:alert(1)") },
                                    ),
                                ),
                            ),
                        ),
                    )
                } else {
                    flowOf(LlmStreamEvent.Completed(LlmResponse(text = "该危险协议已被安全策略拦截。")))
                }
            }

            override suspend fun testConnection(
                profile: ModelProfile,
                apiKey: String,
                customHeaders: Map<String, String>,
            ) = ConnectionTestResult(true, 1, "ok")
        }

        var approvalCalled = false
        val approvalHandler = object : ApprovalHandler {
            override suspend fun requestApproval(request: ApprovalRequest): ApprovalResponse {
                approvalCalled = true
                return ApprovalResponse(request.id, approved = true)
            }
        }
        val routing = ModelRoutingConfig(
            planner = ResolvedModelConfig(
                profile = ModelProfile("p1", "Test", com.mobileagent.core.model.ProviderType.OPENAI_COMPATIBLE, "https://api.example.com/v1", "gpt-4o"),
                apiKey = "sk-test",
            ),
        )
        val orchestrator = AgentOrchestrator(fakeLlm, registry)
        val events = orchestrator.run(
            sessionId = "s1",
            history = emptyList(),
            userMessage = LlmMessage.user("打开危险链接"),
            routing = routing,
            approvalHandler = approvalHandler,
            deviceGateway = gateway,
        ).toList()

        assertFalse("Blocked URL must NEVER prompt approval dialog", approvalCalled)
        val blockedSteps = events.filterIsInstance<AgentRunEvent.StepRecorded>()
            .map { it.step }
            .filter { it.safetyDecision == SafetyDecision.BLOCKED }
        assertEquals(1, blockedSteps.size)
        assertEquals(ExecutionStepType.SAFETY_CHECK, blockedSteps.single().stepType)
    }

    @Test
    fun macroPlanExtractorAndReplaySupportScrollToTextWithParameters() = runTest {
        val run = ExecutionRun("r1", "s1", AgentState.COMPLETED, "gpt-4o")
        val steps = listOf(
            ExecutionStep(
                id = "st1",
                runId = "r1",
                stepIndex = 0,
                stepType = ExecutionStepType.TOOL_CALL,
                foregroundPackage = "com.android.settings",
                toolName = DeviceToolNames.SCROLL_TO_TEXT,
                toolArgsJson = """{"text":"电池优化","direction":"up","max_swipes":6}""",
                toolResultJson = """{"success":true,"found":true}""",
            ),
        )
        val extracted = MacroPlanExtractor.extractFromTrace(run, steps, name = "找设置")
        assertNotNull(extracted)
        assertEquals(MacroStepType.SCROLL_TO_TEXT, extracted!!.steps.single().actionType)
        assertEquals("电池优化", extracted.steps.single().targetText)
        assertEquals(6, extracted.steps.single().maxSwipes)

        val gateway = ScriptedScrollGateway(
            listOf(
                screen("sig_1", listOf("WLAN")),
                screen("sig_2", listOf("关于手机")),
            ),
        )
        val registry = ToolRegistry().apply { registerAll(DeviceToolFactory.createAll(gateway)) }
        val fakeLlm = object : LlmGateway {
            override fun resolveTargetModel(routing: ModelRoutingConfig, request: LlmRequest) = routing.planner
            override suspend fun complete(routing: ModelRoutingConfig, request: LlmRequest) = LlmResponse("unused")
            override fun stream(routing: ModelRoutingConfig, request: LlmRequest) = flowOf<LlmStreamEvent>()
            override suspend fun testConnection(profile: ModelProfile, apiKey: String, customHeaders: Map<String, String>) =
                ConnectionTestResult(true, 1, "ok")
        }
        val engine = MacroReplayEngine(AgentOrchestrator(fakeLlm, registry), registry)
        val paramPlan = MacroPlan(
            id = "m_scroll",
            name = "滚动找设置",
            steps = listOf(
                MacroStep(
                    stepIndex = 0,
                    actionType = MacroStepType.SCROLL_TO_TEXT,
                    toolName = DeviceToolNames.SCROLL_TO_TEXT,
                    targetText = "{{item}}",
                    swipeDirection = "up",
                    maxSwipes = 4,
                ),
            ),
            parameters = listOf(MacroParameter("item", "目标项", "电池")),
        )
        val approvalHandler = object : ApprovalHandler {
            override suspend fun requestApproval(request: ApprovalRequest) = ApprovalResponse(request.id, true)
        }
        val events = engine.replayWithAgentFallback(
            plan = paramPlan,
            sessionId = "s1",
            history = emptyList(),
            userGoal = "找关于手机",
            routing = null,
            approvalHandler = approvalHandler,
            deviceGateway = gateway,
            parameterValues = mapOf("item" to "关于手机"),
        ).toList()

        val finished = events.filterIsInstance<AgentRunEvent.RunFinished>().single()
        assertEquals(AgentState.COMPLETED, finished.run.status)
        assertEquals(1, gateway.swipeCount)
    }
}
