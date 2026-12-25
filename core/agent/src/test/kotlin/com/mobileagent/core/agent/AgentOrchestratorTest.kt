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
import com.mobileagent.core.model.LlmMessage
import com.mobileagent.core.model.LlmRequest
import com.mobileagent.core.model.LlmResponse
import com.mobileagent.core.model.LlmStreamEvent
import com.mobileagent.core.model.MemoryEntry
import com.mobileagent.core.model.MemoryScope
import com.mobileagent.core.model.MessageRole
import com.mobileagent.core.model.ModelProfile
import com.mobileagent.core.model.ModelRoutingConfig
import com.mobileagent.core.model.ProviderType
import com.mobileagent.core.model.ResolvedModelConfig
import com.mobileagent.core.model.SafetyDecision
import com.mobileagent.core.model.ScreenState
import com.mobileagent.core.model.TokenUsage
import com.mobileagent.core.model.ToolCall
import com.mobileagent.core.model.ToolDefinition
import com.mobileagent.core.model.ToolExecutionResult
import com.mobileagent.core.model.ToolNamespace
import com.mobileagent.core.model.ToolRiskHint
import com.mobileagent.core.model.ToolRiskOverride
import com.mobileagent.core.model.ToolSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentOrchestratorTest {

    private val routing = ModelRoutingConfig(
        planner = ResolvedModelConfig(
            profile = ModelProfile(
                id = "planner-1",
                name = "Planner",
                providerType = ProviderType.OPENAI_COMPATIBLE,
                baseUrl = "https://mock.local/v1",
                modelId = "mock-planner",
                isDefaultPlanner = true,
            ),
            apiKey = "sk-mock",
        ),
    )

    private class ScriptedLlmGateway(
        private val responses: ArrayDeque<LlmResponse>,
        private val perChunkDelayMs: Long = 0L,
    ) : LlmGateway {
        val capturedRequests = mutableListOf<LlmRequest>()

        override fun resolveTargetModel(routing: ModelRoutingConfig, request: LlmRequest): ResolvedModelConfig =
            routing.planner

        override suspend fun complete(routing: ModelRoutingConfig, request: LlmRequest): LlmResponse {
            capturedRequests.add(request)
            return responses.removeFirst()
        }

        override fun stream(routing: ModelRoutingConfig, request: LlmRequest): Flow<LlmStreamEvent> = flow {
            capturedRequests.add(request)
            val resp = responses.removeFirst()
            if (resp.text.isNotEmpty()) {
                if (perChunkDelayMs > 0) delay(perChunkDelayMs)
                emit(LlmStreamEvent.TextDelta(resp.text))
            }
            emit(LlmStreamEvent.Completed(resp))
        }

        override suspend fun testConnection(
            profile: ModelProfile,
            apiKey: String,
            customHeaders: Map<String, String>,
        ): ConnectionTestResult = ConnectionTestResult(true, 10, "ok", profile.modelId)
    }

    private fun fakeTool(
        serverId: String,
        toolName: String,
        riskHint: ToolRiskHint = ToolRiskHint.READ_ONLY,
        riskOverride: ToolRiskOverride = ToolRiskOverride.AUTO,
        handler: suspend (JsonObject) -> String,
    ): AgentTool = object : AgentTool {
        override val definition = ToolDefinition(
            name = ToolNamespace.mcpToolName(serverId, toolName),
            description = "Fake $toolName",
            inputSchema = buildJsonObject { put("type", "object") },
            riskHint = riskHint,
            source = ToolSource.MCP,
            serverId = serverId,
            originalName = toolName,
            riskOverride = riskOverride,
        )

        override suspend fun execute(callId: String, arguments: JsonObject): ToolExecutionResult =
            ToolExecutionResult(callId = callId, toolName = definition.name, content = handler(arguments))
    }

    @Test
    fun multiStepReactCallsMultipleMcpToolsAndProducesFinalAnswer() = runTest {
        val registry = ToolRegistry()
        registry.register(
            fakeTool("notes", "search", ToolRiskHint.READ_ONLY) { args ->
                """{"notes":[{"id":"n1","title":"Shopping list","query":"${args["q"]?.jsonPrimitive?.content}"}]}"""
            },
        )
        registry.register(
            fakeTool("notes", "get_note", ToolRiskHint.READ_ONLY) {
                """{"id":"n1","body":"Buy coffee beans"}"""
            },
        )

        val llm = ScriptedLlmGateway(
            ArrayDeque(
                listOf(
                    LlmResponse(
                        text = "Searching notes...",
                        toolCalls = listOf(
                            ToolCall("c1", "mcp.notes.search", buildJsonObject { put("q", "shopping") }),
                        ),
                        usage = TokenUsage(100, 20),
                    ),
                    LlmResponse(
                        text = "Reading note n1...",
                        toolCalls = listOf(
                            ToolCall("c2", "mcp.notes.get_note", buildJsonObject { put("id", "n1") }),
                        ),
                        usage = TokenUsage(150, 25),
                    ),
                    LlmResponse(
                        text = "Your shopping list says: Buy coffee beans.",
                        toolCalls = emptyList(),
                        usage = TokenUsage(200, 30),
                    ),
                ),
            ),
        )

        val orchestrator = AgentOrchestrator(llm, registry)
        val approvalHandler = object : ApprovalHandler {
            override suspend fun requestApproval(request: ApprovalRequest): ApprovalResponse {
                error("Read-only tools should not trigger approval")
            }
        }

        val events = orchestrator.run(
            runId = "run-1",
            sessionId = "sess-1",
            history = emptyList(),
            userMessage = LlmMessage.user("Check my shopping list"),
            routing = routing,
            approvalHandler = approvalHandler,
        ).toList()

        val finished = events.filterIsInstance<AgentRunEvent.RunFinished>().single()
        assertEquals(AgentState.COMPLETED, finished.run.status)
        assertEquals("Your shopping list says: Buy coffee beans.", finished.finalAnswer)
        assertEquals(450, finished.run.totalInputTokens)
        assertEquals(75, finished.run.totalOutputTokens)

        val steps = events.filterIsInstance<AgentRunEvent.StepRecorded>().map { it.step }
        assertEquals(5, steps.size) // plan -> tool -> plan -> tool -> final
        assertEquals("mcp.notes.search", steps[1].toolName)
        assertEquals(SafetyDecision.SAFE, steps[1].safetyDecision)
        assertEquals("mcp.notes.get_note", steps[3].toolName)
    }

    @Test
    fun destructiveToolTriggersApprovalAndDeniedResultIsFedBackToModel() = runTest {
        var executed = false
        val registry = ToolRegistry()
        registry.register(
            fakeTool("github", "delete_repo", ToolRiskHint.DESTRUCTIVE) {
                executed = true
                "deleted"
            },
        )

        val llm = ScriptedLlmGateway(
            ArrayDeque(
                listOf(
                    LlmResponse(
                        text = "I will delete the repo.",
                        toolCalls = listOf(
                            ToolCall("c-del", "mcp.github.delete_repo", buildJsonObject { put("repo", "me/demo") }),
                        ),
                        usage = TokenUsage(80, 15),
                    ),
                    LlmResponse(
                        text = "Understood, I cancelled deleting me/demo per your decision.",
                        toolCalls = emptyList(),
                        usage = TokenUsage(120, 22),
                    ),
                ),
            ),
        )

        val orchestrator = AgentOrchestrator(llm, registry)
        val approvalRequests = mutableListOf<ApprovalRequest>()
        val denyHandler = object : ApprovalHandler {
            override suspend fun requestApproval(request: ApprovalRequest): ApprovalResponse {
                approvalRequests.add(request)
                return ApprovalResponse(request.id, approved = false, reason = "不要删除正式仓库")
            }
        }

        val events = orchestrator.run(
            runId = "run-deny",
            sessionId = "sess-1",
            history = emptyList(),
            userMessage = LlmMessage.user("Delete repo me/demo"),
            routing = routing,
            approvalHandler = denyHandler,
        ).toList()

        assertFalse(executed)
        assertEquals(1, approvalRequests.size)
        assertEquals("mcp.github.delete_repo", approvalRequests.single().toolName)
        assertTrue(events.any { it is AgentRunEvent.StateChanged && it.state == AgentState.WAITING_APPROVAL })

        val deniedStep = events.filterIsInstance<AgentRunEvent.StepRecorded>()
            .first { it.step.toolName == "mcp.github.delete_repo" }.step
        assertEquals(SafetyDecision.DENIED, deniedStep.safetyDecision)
        assertTrue(deniedStep.toolResultJson.orEmpty().contains("denied_by_user"))
        assertTrue(deniedStep.toolResultJson.orEmpty().contains("不要删除正式仓库"))

        // Verify the LLM received the denial message on turn 2.
        val secondLlmReq = llm.capturedRequests[1]
        assertTrue(secondLlmReq.messages.last().textContent.contains("denied_by_user"))

        val finished = events.filterIsInstance<AgentRunEvent.RunFinished>().single()
        assertEquals(AgentState.COMPLETED, finished.run.status)
        assertTrue(finished.finalAnswer.orEmpty().contains("cancelled deleting"))
    }

    @Test
    fun approvedDestructiveToolExecutesAndRecordsApprovedDecision() = runTest {
        var executed = false
        val registry = ToolRegistry()
        registry.register(
            fakeTool("db", "purge_cache", ToolRiskHint.READ_ONLY, ToolRiskOverride.ALWAYS_CONFIRM) {
                executed = true
                """{"purged":true}"""
            },
        )

        val llm = ScriptedLlmGateway(
            ArrayDeque(
                listOf(
                    LlmResponse(
                        text = "",
                        toolCalls = listOf(ToolCall("c1", "mcp.db.purge_cache", buildJsonObject {})),
                    ),
                    LlmResponse(text = "Cache purged.", toolCalls = emptyList()),
                ),
            ),
        )

        val flowApproval = FlowApprovalHandler()
        val orchestrator = AgentOrchestrator(llm, registry)
        val collected = mutableListOf<AgentRunEvent>()

        val approverJob = launch {
            flowApproval.pendingRequest.filterNotNull().first()
            flowApproval.submitDecision(approved = true)
        }

        val job = launch {
            orchestrator.run(
                runId = "run-approve",
                sessionId = "sess-1",
                history = emptyList(),
                userMessage = LlmMessage.user("Purge cache"),
                routing = routing,
                approvalHandler = flowApproval,
            ).collect { event ->
                collected.add(event)
            }
        }
        job.join()
        approverJob.join()

        assertTrue(executed)
        val toolStep = collected.filterIsInstance<AgentRunEvent.StepRecorded>()
            .first { it.step.toolName == "mcp.db.purge_cache" }.step
        assertEquals(SafetyDecision.APPROVED, toolStep.safetyDecision)
        assertEquals("""{"purged":true}""", toolStep.toolResultJson)
    }

    @Test
    fun stepBudgetExceededStopsLoopWithFailedStatus() = runTest {
        val registry = ToolRegistry()
        registry.register(fakeTool("loop", "ping", ToolRiskHint.READ_ONLY) { "pong" })

        val repeating = ArrayDeque<LlmResponse>().apply {
            repeat(10) {
                add(LlmResponse(text = "ping", toolCalls = listOf(ToolCall("c$it", "mcp.loop.ping", buildJsonObject {}))))
            }
        }
        val orchestrator = AgentOrchestrator(ScriptedLlmGateway(repeating), registry)

        val events = orchestrator.run(
            runId = "run-budget",
            sessionId = "sess-1",
            history = emptyList(),
            userMessage = LlmMessage.user("loop forever"),
            routing = routing,
            approvalHandler = FlowApprovalHandler(),
            config = AgentRunConfig(maxSteps = 2),
        ).toList()

        val finished = events.filterIsInstance<AgentRunEvent.RunFinished>().single()
        assertEquals(AgentState.FAILED, finished.run.status)
        assertTrue(finished.run.errorMessage.orEmpty().contains("最大步数上限"))
    }

    @Test
    fun taskCancellationInvokesOnCancelledCallbackWithCancelledStatus() = runTest {
        val registry = ToolRegistry()
        val llm = ScriptedLlmGateway(
            responses = ArrayDeque(listOf(LlmResponse(text = "slow response"))),
            perChunkDelayMs = 5_000L,
        )
        val orchestrator = AgentOrchestrator(llm, registry)
        var cancelledRun: ExecutionRun? = null

        val job = launch {
            try {
                orchestrator.run(
                    runId = "run-cancel",
                    sessionId = "sess-1",
                    history = emptyList(),
                    userMessage = LlmMessage.user("wait"),
                    routing = routing,
                    approvalHandler = FlowApprovalHandler(),
                    onCancelled = { cancelledRun = it },
                ).collect { }
            } catch (_: CancellationException) {
                // Expected
            }
        }

        delay(50)
        job.cancel()
        job.join()

        assertNotNull(cancelledRun)
        assertEquals(AgentState.CANCELLED, cancelledRun?.status)
    }

    @Test
    fun appHintsInjectedForInitialForegroundAndOnDemandWhenAppSwitches() = runTest {
        val gateway = SwitchableDeviceGateway(initialPackage = "com.demo.a")
        val registry = ToolRegistry()
        registry.registerAll(DeviceToolFactory.createAll(gateway))
        val llm = ScriptedLlmGateway(
            ArrayDeque(
                listOf(
                    LlmResponse(
                        text = "打开 B 应用",
                        toolCalls = listOf(
                            ToolCall(
                                "c-open",
                                DeviceToolNames.OPEN_APP,
                                buildJsonObject { put("package_name", "com.demo.b") },
                            ),
                        ),
                        usage = TokenUsage(90, 15),
                    ),
                    LlmResponse(
                        text = "已切换并完成",
                        toolCalls = emptyList(),
                        usage = TokenUsage(60, 10),
                    ),
                ),
            ),
        )
        val memories = listOf(
            MemoryEntry(
                id = "g1",
                scope = MemoryScope.GLOBAL,
                title = "全局偏好",
                content = "- 回答简洁\n- 优先中文",
            ),
            MemoryEntry(
                id = "a1",
                scope = MemoryScope.APP_HINT,
                packageName = "com.demo.a",
                title = "A 应用提示",
                content = "A 应用专属提示",
            ),
            MemoryEntry(
                id = "b1",
                scope = MemoryScope.APP_HINT,
                packageName = "com.demo.b",
                title = "B 应用提示",
                content = "B 应用专属提示",
            ),
            MemoryEntry(
                id = "c1",
                scope = MemoryScope.APP_HINT,
                packageName = "com.demo.c",
                title = "C 应用提示",
                content = "C 应用专属提示",
            ),
            MemoryEntry(
                id = "b2",
                scope = MemoryScope.APP_HINT,
                packageName = "com.demo.b",
                title = "B 应用禁用提示",
                content = "不应出现的禁用提示",
                enabled = false,
            ),
        )

        val orchestrator = AgentOrchestrator(llm, registry)
        val events = orchestrator.run(
            runId = "run-app-hints",
            sessionId = "sess-1",
            history = emptyList(),
            userMessage = LlmMessage.user("帮我切换应用"),
            routing = routing,
            approvalHandler = FlowApprovalHandler(),
            deviceGateway = gateway,
            config = AgentRunConfig(memories = memories),
        ).toList()

        val finished = events.filterIsInstance<AgentRunEvent.RunFinished>().single()
        assertEquals(AgentState.COMPLETED, finished.run.status)
        assertEquals(2, llm.capturedRequests.size)

        val systemPrompt = llm.capturedRequests[0].messages.first().textContent
        assertTrue(systemPrompt.contains("<user_preferences>"))
        assertTrue(systemPrompt.contains("全局偏好"))
        assertTrue(systemPrompt.contains("- 回答简洁"))
        assertTrue(systemPrompt.contains("<app_hints>"))
        assertTrue(systemPrompt.contains("A 应用专属提示"))
        assertFalse(systemPrompt.contains("B 应用专属提示"))
        assertFalse(systemPrompt.contains("C 应用专属提示"))
        assertFalse(systemPrompt.contains("不应出现的禁用提示"))

        val secondRequest = llm.capturedRequests[1]
        val injectedMessages = secondRequest.messages.filter {
            it.textContent.contains("B 应用专属提示")
        }
        assertEquals(1, injectedMessages.size)
        val injected = injectedMessages.single()
        assertEquals(MessageRole.USER, injected.role)
        assertTrue(injected.textContent.contains("<app_hints>"))
        assertTrue(injected.textContent.contains("B 应用提示"))
        assertTrue(injected.textContent.contains("com.demo.b"))
        assertEquals(
            1,
            secondRequest.messages.count { it.textContent.contains("A 应用专属提示") },
        )
        assertTrue(secondRequest.messages.none { it.textContent.contains("C 应用专属提示") })
        assertTrue(secondRequest.messages.none { it.textContent.contains("不应出现的禁用提示") })
    }

    @Test
    fun appHintInjectedFromOpenAppArgumentWhenLatestScreenStillShowsPreviousApp() = runTest {
        val gateway = SwitchableDeviceGateway(
            initialPackage = "com.demo.a",
            updateScreenOnOpenApp = false,
        )
        val registry = ToolRegistry()
        registry.registerAll(DeviceToolFactory.createAll(gateway))
        val llm = ScriptedLlmGateway(
            ArrayDeque(
                listOf(
                    LlmResponse(
                        text = "打开 C 应用",
                        toolCalls = listOf(
                            ToolCall(
                                "c-open",
                                DeviceToolNames.OPEN_APP,
                                buildJsonObject { put("package_name", "com.demo.c") },
                            ),
                        ),
                    ),
                    LlmResponse(text = "完成", toolCalls = emptyList()),
                ),
            ),
        )
        val memories = listOf(
            MemoryEntry(
                id = "a1",
                scope = MemoryScope.APP_HINT,
                packageName = "com.demo.a",
                title = "A 提示",
                content = "A 内容",
            ),
            MemoryEntry(
                id = "c1",
                scope = MemoryScope.APP_HINT,
                packageName = "com.demo.c",
                title = "C 提示",
                content = "C 应用专属提示",
            ),
        )
        val orchestrator = AgentOrchestrator(llm, registry)
        orchestrator.run(
            runId = "run-open-app-arg",
            sessionId = "sess-1",
            history = emptyList(),
            userMessage = LlmMessage.user("帮我切换应用"),
            routing = routing,
            approvalHandler = FlowApprovalHandler(),
            deviceGateway = gateway,
            config = AgentRunConfig(
                memories = memories,
                initialForegroundPackage = "com.demo.a",
            ),
        ).toList()

        val secondRequest = llm.capturedRequests[1]
        val injected = secondRequest.messages.filter { it.textContent.contains("C 应用专属提示") }
        assertEquals(1, injected.size)
        assertEquals(MessageRole.USER, injected.single().role)
        assertTrue(injected.single().textContent.contains("<app_hints>"))
        assertTrue(injected.single().textContent.contains("com.demo.c"))
    }

    @Test
    fun activeMcpServerIdsFiltersOnlyInactiveMcpToolsFromLlmRequest() = runTest {
        val registry = ToolRegistry()
        registry.register(
            fakeTool("notes", "search", ToolRiskHint.READ_ONLY) { """{"notes":[]}""" },
        )
        registry.register(
            fakeTool("github", "list_issues", ToolRiskHint.READ_ONLY) { """{"issues":[]}""" },
        )
        registry.register(
            object : AgentTool {
                override val definition = ToolDefinition(
                    name = DeviceToolNames.GET_SCREEN,
                    description = "Fake device screen",
                    inputSchema = buildJsonObject { put("type", "object") },
                    riskHint = ToolRiskHint.READ_ONLY,
                    source = ToolSource.DEVICE,
                )

                override suspend fun execute(
                    callId: String,
                    arguments: JsonObject,
                ): ToolExecutionResult = ToolExecutionResult(
                    callId = callId,
                    toolName = definition.name,
                    content = """{"success":true}""",
                )
            },
        )
        val llm = ScriptedLlmGateway(
            ArrayDeque(listOf(LlmResponse(text = "完成", toolCalls = emptyList()))),
        )
        val orchestrator = AgentOrchestrator(llm, registry)

        orchestrator.run(
            runId = "run-active-mcp",
            sessionId = "sess-1",
            history = emptyList(),
            userMessage = LlmMessage.user("查询笔记"),
            routing = routing,
            approvalHandler = FlowApprovalHandler(),
            config = AgentRunConfig(activeMcpServerIds = setOf("notes")),
        ).toList()

        val toolNames = llm.capturedRequests.single().tools.map { it.name }
        assertTrue(toolNames.contains("mcp.notes.search"))
        assertFalse(toolNames.contains("mcp.github.list_issues"))
        assertTrue(toolNames.contains(DeviceToolNames.GET_SCREEN))

        val emptyFilterLlm = ScriptedLlmGateway(
            ArrayDeque(listOf(LlmResponse(text = "完成", toolCalls = emptyList()))),
        )
        AgentOrchestrator(emptyFilterLlm, registry).run(
            runId = "run-empty-mcp",
            sessionId = "sess-1",
            history = emptyList(),
            userMessage = LlmMessage.user("查询笔记"),
            routing = routing,
            approvalHandler = FlowApprovalHandler(),
            config = AgentRunConfig(activeMcpServerIds = emptySet()),
        ).toList()

        val emptyFilterNames = emptyFilterLlm.capturedRequests.single().tools.map { it.name }
        assertFalse(emptyFilterNames.any { it.startsWith("mcp.") })
        assertTrue(emptyFilterNames.contains(DeviceToolNames.GET_SCREEN))
    }
}

private class SwitchableDeviceGateway(
    initialPackage: String,
    private val updateScreenOnOpenApp: Boolean = true,
) : DeviceAutomationGateway {
    var currentScreen: ScreenState = ScreenState(
        foregroundApp = ForegroundAppInfo(packageName = initialPackage, appName = initialPackage),
        width = 1080,
        height = 2400,
        compactTreeText = "[1] text \"$initialPackage\"",
        screenSignature = "sig-$initialPackage",
    )

    override suspend fun isAvailable(): Boolean = true

    override suspend fun captureScreen(
        includeVisual: Boolean,
        forceVisual: Boolean,
        runId: String?,
        stepIndex: Int?,
    ): ScreenState = currentScreen

    override suspend fun listApps(query: String?): List<InstalledAppInfo> = emptyList()

    override suspend fun openApp(packageName: String): DeviceActionOutcome {
        if (updateScreenOnOpenApp) {
            currentScreen = currentScreen.copy(
                foregroundApp = ForegroundAppInfo(packageName = packageName, appName = packageName),
                screenSignature = "sig-$packageName",
                compactTreeText = "[1] text \"$packageName\"",
            )
        }
        return DeviceActionOutcome(true, "opened $packageName", currentScreen)
    }

    override suspend fun clickNode(nodeId: Int): DeviceActionOutcome =
        DeviceActionOutcome(true, "clicked node $nodeId", currentScreen)

    override suspend fun clickPoint(normX: Int, normY: Int): DeviceActionOutcome =
        DeviceActionOutcome(true, "clicked point ($normX,$normY)", currentScreen)

    override suspend fun longPress(
        nodeId: Int?,
        normX: Int?,
        normY: Int?,
        durationMs: Long,
    ): DeviceActionOutcome = DeviceActionOutcome(true, "long pressed", currentScreen)

    override suspend fun inputText(
        text: String,
        nodeId: Int?,
        submit: Boolean,
    ): DeviceActionOutcome = DeviceActionOutcome(true, "input text", currentScreen)

    override suspend fun swipe(
        direction: String?,
        startX: Int?,
        startY: Int?,
        endX: Int?,
        endY: Int?,
        durationMs: Long,
    ): DeviceActionOutcome = DeviceActionOutcome(true, "swiped", currentScreen)

    override suspend fun navigate(action: String): DeviceActionOutcome =
        DeviceActionOutcome(true, "navigated $action", currentScreen)

    override suspend fun waitSeconds(seconds: Double): DeviceActionOutcome =
        DeviceActionOutcome(true, "waited $seconds", currentScreen)

    override fun getLatestScreenState(): ScreenState? = currentScreen

    override fun resolveNodeById(nodeId: Int): CompactUiNode? = currentScreen.findNodeById(nodeId)

    override fun resolveNodeAtNormalizedPoint(normX: Int, normY: Int): CompactUiNode? =
        currentScreen.findSmallestNodeAtNormalizedPoint(normX, normY)
}
