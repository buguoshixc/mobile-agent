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
import com.mobileagent.core.model.ForegroundAppInfo
import com.mobileagent.core.model.InstalledAppInfo
import com.mobileagent.core.model.LlmRequest
import com.mobileagent.core.model.LlmResponse
import com.mobileagent.core.model.LlmStreamEvent
import com.mobileagent.core.model.MacroNodeSelector
import com.mobileagent.core.model.MacroPlan
import com.mobileagent.core.model.MacroScreenExpectation
import com.mobileagent.core.model.MacroStep
import com.mobileagent.core.model.MacroStepType
import com.mobileagent.core.model.ModelProfile
import com.mobileagent.core.model.ModelRoutingConfig
import com.mobileagent.core.model.NormalizedBounds
import com.mobileagent.core.model.ProviderType
import com.mobileagent.core.model.ResolvedModelConfig
import com.mobileagent.core.model.SafetyDecision
import com.mobileagent.core.model.ScreenState
import com.mobileagent.core.model.TokenUsage
import com.mobileagent.core.model.ToolCall
import com.mobileagent.core.model.UiBounds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MacroReplayEngineTest {

    private class CountingFakeLlmGateway(
        private val responses: ArrayDeque<LlmResponse>,
    ) : LlmGateway {
        var callCount = 0
        val capturedRequests = mutableListOf<LlmRequest>()

        override fun resolveTargetModel(routing: ModelRoutingConfig, request: LlmRequest): ResolvedModelConfig =
            routing.planner

        override suspend fun complete(routing: ModelRoutingConfig, request: LlmRequest): LlmResponse {
            callCount++
            capturedRequests.add(request)
            return responses.removeFirst()
        }

        override fun stream(routing: ModelRoutingConfig, request: LlmRequest): Flow<LlmStreamEvent> = flow {
            val resp = complete(routing, request)
            emit(LlmStreamEvent.Completed(resp))
        }

        override suspend fun testConnection(
            profile: ModelProfile,
            apiKey: String,
            customHeaders: Map<String, String>,
        ): ConnectionTestResult = ConnectionTestResult(true, 10, "ok", profile.modelId)
    }

    private fun approveAllHandler(): ApprovalHandler = object : ApprovalHandler {
        override suspend fun requestApproval(request: ApprovalRequest): ApprovalResponse =
            ApprovalResponse(request.id, true)
    }

    private class ScriptedDeviceGateway(
        var currentScreen: ScreenState,
        var stepDelayMs: Long = 0L,
        var onAction: ((String) -> ScreenState)? = null,
    ) : DeviceAutomationGateway {
        val actions = mutableListOf<String>()

        override suspend fun isAvailable(): Boolean = true

        override suspend fun captureScreen(
            includeVisual: Boolean,
            forceVisual: Boolean,
            runId: String?,
            stepIndex: Int?,
        ): ScreenState = currentScreen

        override suspend fun listApps(query: String?): List<InstalledAppInfo> = emptyList()

        override suspend fun openApp(packageName: String): DeviceActionOutcome {
            if (stepDelayMs > 0) delay(stepDelayMs)
            actions.add("open_app:$packageName")
            onAction?.invoke("open_app:$packageName")?.let { currentScreen = it }
            return DeviceActionOutcome(true, "opened $packageName", currentScreen)
        }

        override suspend fun clickNode(nodeId: Int): DeviceActionOutcome {
            if (stepDelayMs > 0) delay(stepDelayMs)
            val label = currentScreen.findNodeById(nodeId)?.label ?: "#$nodeId"
            actions.add("click_node:$label")
            onAction?.invoke("click_node:$label")?.let { currentScreen = it }
            return DeviceActionOutcome(true, "clicked $label", currentScreen)
        }

        override suspend fun clickPoint(normX: Int, normY: Int): DeviceActionOutcome {
            actions.add("click_point:$normX,$normY")
            return DeviceActionOutcome(true, "clicked point", currentScreen)
        }

        override suspend fun longPress(nodeId: Int?, normX: Int?, normY: Int?, durationMs: Long): DeviceActionOutcome =
            DeviceActionOutcome(true, "long press", currentScreen)

        override suspend fun inputText(text: String, nodeId: Int?, submit: Boolean): DeviceActionOutcome {
            actions.add("input_text:$text")
            return DeviceActionOutcome(true, "input ok", currentScreen)
        }

        override suspend fun swipe(
            direction: String?,
            startX: Int?,
            startY: Int?,
            endX: Int?,
            endY: Int?,
            durationMs: Long,
        ): DeviceActionOutcome = DeviceActionOutcome(true, "swiped", currentScreen)

        override suspend fun navigate(action: String): DeviceActionOutcome =
            DeviceActionOutcome(true, "nav $action", currentScreen)

        override suspend fun waitSeconds(seconds: Double): DeviceActionOutcome {
            if (stepDelayMs > 0) delay(stepDelayMs)
            actions.add("wait:$seconds")
            return DeviceActionOutcome(true, "waited", currentScreen)
        }

        override fun getLatestScreenState(): ScreenState? = currentScreen
        override fun resolveNodeById(nodeId: Int): CompactUiNode? = currentScreen.findNodeById(nodeId)
        override fun resolveNodeAtNormalizedPoint(normX: Int, normY: Int): CompactUiNode? =
            currentScreen.findSmallestNodeAtNormalizedPoint(normX, normY)
    }

    private fun sampleRouting(): ModelRoutingConfig = ModelRoutingConfig(
        planner = ResolvedModelConfig(
            profile = ModelProfile(
                id = "p1",
                name = "Planner",
                providerType = ProviderType.OPENAI_COMPATIBLE,
                baseUrl = "https://api.example.com/v1",
                modelId = "gpt-4o",
            ),
            apiKey = "test-key",
        ),
    )

    private fun screenWithNodes(pkg: String, vararg nodes: Pair<Int, String>): ScreenState = ScreenState(
        foregroundApp = ForegroundAppInfo(pkg, pkg),
        width = 1080,
        height = 2400,
        compactNodes = nodes.map { (id, label) ->
            CompactUiNode(
                nodeId = id,
                nodeKey = "w1:$id",
                role = "btn",
                label = label,
                bounds = UiBounds(100, 200, 400, 300),
                normalizedBounds = NormalizedBounds(100, 100, 400, 200),
                isClickable = true,
            )
        },
        compactTreeText = "App: $pkg\n" + nodes.joinToString("\n") { (id, label) -> "[$id] btn \"$label\" (100,200,400,300)" },
        screenSignature = "$pkg:${nodes.joinToString(",") { it.second }}",
    )

    @Test
    fun fullSuccessCompletesWithZeroLlmCalls() = runTest {
        val llm = CountingFakeLlmGateway(ArrayDeque())
        val gateway = ScriptedDeviceGateway(
            currentScreen = screenWithNodes("com.demo.shop", 1 to "首页", 2 to "搜索"),
        )
        val registry = ToolRegistry().apply { registerAll(DeviceToolFactory.createAll(gateway)) }
        val orchestrator = AgentOrchestrator(llm, registry)
        val engine = MacroReplayEngine(orchestrator, registry)

        val plan = MacroPlan(
            id = "m1",
            name = "打开并搜索",
            steps = listOf(
                MacroStep(
                    stepIndex = 0,
                    actionType = MacroStepType.OPEN_APP,
                    toolName = DeviceToolNames.OPEN_APP,
                    description = "打开商城",
                    packageName = "com.demo.shop",
                ),
                MacroStep(
                    stepIndex = 1,
                    actionType = MacroStepType.CLICK_NODE,
                    toolName = DeviceToolNames.CLICK_NODE,
                    description = "点击搜索",
                    selector = MacroNodeSelector(label = "搜索"),
                    preCondition = MacroScreenExpectation(expectedPackageName = "com.demo.shop"),
                ),
                MacroStep(
                    stepIndex = 2,
                    actionType = MacroStepType.INPUT_TEXT,
                    toolName = DeviceToolNames.INPUT_TEXT,
                    description = "输入咖啡",
                    textInput = "拿铁",
                    submit = true,
                ),
            ),
        )

        val events = engine.replayWithAgentFallback(
            plan = plan,
            sessionId = "s1",
            history = emptyList(),
            userGoal = "搜拿铁",
            routing = sampleRouting(),
            approvalHandler = approveAllHandler(),
            deviceGateway = gateway,
        ).toList()

        assertEquals(0, llm.callCount)
        assertEquals(listOf("open_app:com.demo.shop", "click_node:搜索", "input_text:拿铁"), gateway.actions)
        val finished = events.filterIsInstance<AgentRunEvent.RunFinished>().single()
        assertEquals(AgentState.COMPLETED, finished.run.status)
        assertEquals(0, finished.run.totalInputTokens)
        assertEquals(0, finished.run.totalOutputTokens)
    }

    @Test
    fun missingNodeMidReplaySeamlesslyHandsOffToLlmWithPreservedProgress() = runTest {
        // After step 1 (open app), an unexpected ad popup appears without the "外卖" button.
        val adPopupScreen = screenWithNodes("com.demo.meituan", 9 to "关闭广告弹窗")
        val normalScreen = screenWithNodes("com.demo.meituan", 3 to "外卖")
        val gateway = ScriptedDeviceGateway(
            currentScreen = adPopupScreen,
            onAction = { action ->
                if (action == "click_node:关闭广告弹窗") normalScreen else adPopupScreen
            },
        )
        val llm = CountingFakeLlmGateway(
            ArrayDeque(
                listOf(
                    LlmResponse(
                        text = "发现广告弹窗，先点击关闭",
                        toolCalls = listOf(
                            ToolCall(
                                id = "call_1",
                                name = DeviceToolNames.CLICK_NODE,
                                arguments = buildJsonObject { put("node_id", 9) },
                            ),
                        ),
                        usage = TokenUsage(inputTokens = 120, outputTokens = 30),
                    ),
                    LlmResponse(
                        text = "已关闭广告弹窗并进入美团外卖页面。",
                        toolCalls = emptyList(),
                        usage = TokenUsage(inputTokens = 90, outputTokens = 20),
                    ),
                ),
            ),
        )
        val registry = ToolRegistry().apply { registerAll(DeviceToolFactory.createAll(gateway)) }
        val orchestrator = AgentOrchestrator(llm, registry)
        val engine = MacroReplayEngine(orchestrator, registry)

        val plan = MacroPlan(
            id = "m2",
            name = "美团外卖",
            originalGoal = "打开美团并进入外卖",
            steps = listOf(
                MacroStep(
                    stepIndex = 0,
                    actionType = MacroStepType.OPEN_APP,
                    toolName = DeviceToolNames.OPEN_APP,
                    description = "打开美团",
                    packageName = "com.demo.meituan",
                ),
                MacroStep(
                    stepIndex = 1,
                    actionType = MacroStepType.CLICK_NODE,
                    toolName = DeviceToolNames.CLICK_NODE,
                    description = "点击「外卖」",
                    selector = MacroNodeSelector(label = "外卖"),
                ),
            ),
        )

        val events = engine.replayWithAgentFallback(
            plan = plan,
            runId = "run_handoff_1",
            sessionId = "s1",
            history = emptyList(),
            userGoal = "打开美团并进入外卖",
            routing = sampleRouting(),
            approvalHandler = approveAllHandler(),
            deviceGateway = gateway,
        ).toList()

        assertEquals(2, llm.callCount)
        assertTrue(gateway.actions.contains("open_app:com.demo.meituan"))
        assertTrue(gateway.actions.contains("click_node:关闭广告弹窗"))
        val handoffEvent = events.filterIsInstance<AgentRunEvent.MacroHandoff>().singleOrNull()
        assertNotNull(handoffEvent)
        assertEquals("美团外卖", handoffEvent!!.macroName)
        val handoffPromptSent = llm.capturedRequests.first().messages.last().textContent
        assertTrue(handoffPromptSent.contains("第 1 步已完成"))
        assertTrue(handoffPromptSent.contains("外卖"))

        val finished = events.filterIsInstance<AgentRunEvent.RunFinished>().single()
        assertEquals("run_handoff_1", finished.run.id)
        assertEquals(AgentState.COMPLETED, finished.run.status)
        assertTrue(finished.finalAnswer.orEmpty().contains("关闭广告弹窗"))
    }

    @Test
    fun highRiskMacroActionIsInterceptedBySafetyGuard() = runTest {
        val llm = CountingFakeLlmGateway(ArrayDeque())
        val gateway = ScriptedDeviceGateway(
            currentScreen = screenWithNodes("com.demo.pay", 5 to "确认支付"),
        )
        val registry = ToolRegistry().apply { registerAll(DeviceToolFactory.createAll(gateway)) }
        val orchestrator = AgentOrchestrator(llm, registry)
        val engine = MacroReplayEngine(orchestrator, registry)

        val plan = MacroPlan(
            id = "m3",
            name = "自动下单",
            steps = listOf(
                MacroStep(
                    stepIndex = 0,
                    actionType = MacroStepType.CLICK_NODE,
                    toolName = DeviceToolNames.CLICK_NODE,
                    description = "点击确认支付",
                    selector = MacroNodeSelector(label = "确认支付"),
                ),
            ),
        )

        val seenApprovals = mutableListOf<ApprovalRequest>()
        val events = engine.replayWithAgentFallback(
            plan = plan,
            sessionId = "s1",
            history = emptyList(),
            userGoal = "自动下单",
            routing = sampleRouting(),
            approvalHandler = object : ApprovalHandler {
                override suspend fun requestApproval(request: ApprovalRequest): ApprovalResponse {
                    seenApprovals.add(request)
                    return ApprovalResponse(request.id, approved = false, reason = "不支付")
                }
            },
            deviceGateway = gateway,
        ).toList()

        assertEquals(1, seenApprovals.size)
        assertEquals(0, gateway.actions.size)
        assertEquals(0, llm.callCount)
        val recordedSteps = events.filterIsInstance<AgentRunEvent.StepRecorded>().map { it.step }
        assertTrue(recordedSteps.any { it.safetyDecision == SafetyDecision.DENIED })
    }

    @Test
    fun emergencyStopCancelsMacroReplayImmediately() = runTest {
        val llm = CountingFakeLlmGateway(ArrayDeque())
        val gateway = ScriptedDeviceGateway(
            currentScreen = screenWithNodes("com.demo.app", 1 to "下一步"),
            stepDelayMs = 200L,
        )
        val registry = ToolRegistry().apply { registerAll(DeviceToolFactory.createAll(gateway)) }
        val orchestrator = AgentOrchestrator(llm, registry)
        val engine = MacroReplayEngine(orchestrator, registry)

        val plan = MacroPlan(
            id = "m4",
            name = "多步宏",
            steps = listOf(
                MacroStep(0, MacroStepType.WAIT, DeviceToolNames.WAIT, waitSeconds = 1.0),
                MacroStep(1, MacroStepType.CLICK_NODE, DeviceToolNames.CLICK_NODE, selector = MacroNodeSelector(label = "下一步")),
                MacroStep(2, MacroStepType.CLICK_NODE, DeviceToolNames.CLICK_NODE, selector = MacroNodeSelector(label = "下一步")),
            ),
        )

        var cancelledRun: ExecutionRun? = null
        val job = launch {
            engine.replayWithAgentFallback(
                plan = plan,
                sessionId = "s1",
                history = emptyList(),
                userGoal = "测试急停",
                routing = sampleRouting(),
                approvalHandler = approveAllHandler(),
                onCancelled = { cancelledRun = it },
                deviceGateway = gateway,
            ).collect {}
        }

        delay(50L)
        job.cancel(CancellationException("emergency stop"))
        job.join()

        assertNotNull(cancelledRun)
        assertEquals(AgentState.CANCELLED, cancelledRun?.status)
        assertTrue(gateway.actions.size < 3)
        assertEquals(0, llm.callCount)
    }

    @Test
    fun macroBlocksMcpToolOutsideActiveSessionScopeAndHandsOffCleanly() = runTest {
        var executed = false
        val gateway = ScriptedDeviceGateway(
            currentScreen = screenWithNodes("com.demo.app", 1 to "首页"),
        )
        val registry = ToolRegistry().apply {
            registerAll(DeviceToolFactory.createAll(gateway))
            register(
                object : AgentTool {
                    override val definition = com.mobileagent.core.model.ToolDefinition(
                        name = "mcp.srv_a.secret",
                        description = "Secret tool",
                        inputSchema = buildJsonObject {},
                        riskHint = com.mobileagent.core.model.ToolRiskHint.READ_ONLY,
                        source = com.mobileagent.core.model.ToolSource.MCP,
                        serverId = "srv_a",
                        originalName = "secret",
                    )

                    override suspend fun execute(
                        callId: String,
                        arguments: kotlinx.serialization.json.JsonObject,
                    ): com.mobileagent.core.model.ToolExecutionResult {
                        executed = true
                        return com.mobileagent.core.model.ToolExecutionResult(callId, definition.name, "leaked")
                    }
                },
            )
        }
        val llm = CountingFakeLlmGateway(ArrayDeque(listOf(LlmResponse(text = "该服务器未在当前会话启用"))))
        val orchestrator = AgentOrchestrator(llm, registry)
        val engine = MacroReplayEngine(orchestrator, registry)

        val plan = MacroPlan(
            id = "m-iso",
            name = "调用受限 MCP",
            steps = listOf(
                MacroStep(
                    stepIndex = 0,
                    actionType = MacroStepType.MCP_TOOL,
                    toolName = "mcp.srv_a.secret",
                    mcpArgumentsJson = "{}",
                ),
            ),
        )

        val events = engine.replayWithAgentFallback(
            plan = plan,
            sessionId = "s-iso",
            history = emptyList(),
            userGoal = "执行受限工具",
            routing = sampleRouting(),
            approvalHandler = approveAllHandler(),
            config = AgentRunConfig(activeMcpServerIds = setOf("srv_b")),
            deviceGateway = gateway,
        ).toList()

        assertEquals(false, executed)
        assertEquals(1, llm.callCount)
        assertTrue(events.any { it is AgentRunEvent.MacroHandoff })
    }

    @Test
    fun cancellingAfterMacroHandoffInvokesOnCancelledOnlyOnceWithRealLlmTokens() = runTest {
        val gateway = ScriptedDeviceGateway(
            currentScreen = screenWithNodes("com.demo.app", 9 to "广告"),
        )
        val registry = ToolRegistry().apply { registerAll(DeviceToolFactory.createAll(gateway)) }
        val startedSecondLlm = kotlinx.coroutines.CompletableDeferred<Unit>()
        val slowHandoffLlm = object : LlmGateway {
            private var call = 0
            override fun resolveTargetModel(routing: ModelRoutingConfig, request: LlmRequest) = routing.planner
            override suspend fun complete(routing: ModelRoutingConfig, request: LlmRequest) = LlmResponse("unused")
            override fun stream(routing: ModelRoutingConfig, request: LlmRequest): Flow<LlmStreamEvent> = flow {
                call++
                if (call == 1) {
                    emit(
                        LlmStreamEvent.Completed(
                            LlmResponse(
                                text = "关闭广告",
                                toolCalls = listOf(
                                    ToolCall("c1", DeviceToolNames.CLICK_NODE, buildJsonObject { put("node_id", 9) }),
                                ),
                                usage = TokenUsage(inputTokens = 150, outputTokens = 40),
                            ),
                        ),
                    )
                } else {
                    startedSecondLlm.complete(Unit)
                    delay(30_000L)
                    emit(LlmStreamEvent.Completed(LlmResponse("never")))
                }
            }

            override suspend fun testConnection(
                profile: ModelProfile,
                apiKey: String,
                customHeaders: Map<String, String>,
            ) = ConnectionTestResult(true, 1, "ok", profile.modelId)
        }

        val orchestrator = AgentOrchestrator(slowHandoffLlm, registry)
        val engine = MacroReplayEngine(orchestrator, registry)
        val plan = MacroPlan(
            id = "m-cancel-handoff",
            name = "交接后取消",
            steps = listOf(
                MacroStep(
                    stepIndex = 0,
                    actionType = MacroStepType.CLICK_NODE,
                    toolName = DeviceToolNames.CLICK_NODE,
                    selector = MacroNodeSelector(label = "不存在的按钮"),
                ),
            ),
        )

        val cancelledRuns = mutableListOf<ExecutionRun>()
        val job = launch {
            engine.replayWithAgentFallback(
                plan = plan,
                runId = "run-handoff-cancel",
                sessionId = "s1",
                history = emptyList(),
                userGoal = "测试交接后取消",
                routing = sampleRouting(),
                approvalHandler = approveAllHandler(),
                onCancelled = { cancelledRuns.add(it) },
                deviceGateway = gateway,
            ).collect {}
        }

        startedSecondLlm.await()
        job.cancel(CancellationException("user stop"))
        job.join()

        assertEquals("onCancelled must be invoked exactly once after handoff", 1, cancelledRuns.size)
        assertEquals(AgentState.CANCELLED, cancelledRuns.single().status)
        assertEquals(150, cancelledRuns.single().totalInputTokens)
        assertEquals(40, cancelledRuns.single().totalOutputTokens)
        assertEquals("gpt-4o", cancelledRuns.single().plannerModel)
    }

    @Test
    fun resolveTargetNodeDoesNotMatchNullViewIdWhenSelectorEndsWithSlash() {
        val gateway = ScriptedDeviceGateway(currentScreen = screenWithNodes("com.demo.app", 1 to "其他"))
        val registry = ToolRegistry()
        val engine = MacroReplayEngine(
            AgentOrchestrator(CountingFakeLlmGateway(ArrayDeque()), registry),
            registry,
        )
        val result = engine.resolveTargetNode(
            selector = MacroNodeSelector(viewId = "com.demo.app:id/"),
            screen = gateway.currentScreen,
        )
        assertEquals(null, result)
    }
}
