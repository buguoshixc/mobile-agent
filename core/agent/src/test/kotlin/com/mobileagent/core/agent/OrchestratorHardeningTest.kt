package com.mobileagent.core.agent

import com.mobileagent.core.llm.LlmGateway
import com.mobileagent.core.mcp.McpClient
import com.mobileagent.core.mcp.McpDiscoveredTool
import com.mobileagent.core.mcp.McpException
import com.mobileagent.core.mcp.McpServerInfo
import com.mobileagent.core.mcp.McpSession
import com.mobileagent.core.mcp.McpToolCallResult
import com.mobileagent.core.model.AgentState
import com.mobileagent.core.model.ConnectionTestResult
import com.mobileagent.core.model.ExecutionRun
import com.mobileagent.core.model.LlmMessage
import com.mobileagent.core.model.LlmRequest
import com.mobileagent.core.model.LlmResponse
import com.mobileagent.core.model.LlmStreamEvent
import com.mobileagent.core.model.McpConnectionTestResult
import com.mobileagent.core.model.McpServerConfig
import com.mobileagent.core.model.McpTransportType
import com.mobileagent.core.model.ModelProfile
import com.mobileagent.core.model.ModelRoutingConfig
import com.mobileagent.core.model.ProviderType
import com.mobileagent.core.model.ResolvedModelConfig
import com.mobileagent.core.model.ToolCall
import com.mobileagent.core.model.ToolDefinition
import com.mobileagent.core.model.ToolExecutionResult
import com.mobileagent.core.model.ToolRiskHint
import com.mobileagent.core.model.ToolSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OrchestratorHardeningTest {

    private val routing = ModelRoutingConfig(
        planner = ResolvedModelConfig(
            profile = ModelProfile(
                id = "p1",
                name = "Planner",
                providerType = ProviderType.OPENAI_COMPATIBLE,
                baseUrl = "https://mock.local/v1",
                modelId = "mock-model",
                isDefaultPlanner = true,
            ),
            apiKey = "sk-test",
        ),
    )

    private val serverConfig = McpServerConfig(
        id = "srv_a",
        name = "Server A",
        url = "https://mcp.local/sse",
        transportType = McpTransportType.STREAMABLE_HTTP,
    )

    private fun session(id: String) = McpSession(
        serverConfig = serverConfig,
        resolvedTransport = McpTransportType.STREAMABLE_HTTP,
        sessionId = id,
        serverInfo = McpServerInfo("Server A"),
        latencyMs = 10L,
    )

    @Test
    fun mcpAgentToolRethrowsCancellationExceptionImmediately() = runTest {
        val started = CompletableDeferred<Unit>()
        val client = object : McpClient {
            override suspend fun connect(config: McpServerConfig, authHeaders: Map<String, String>) = session("s1")
            override suspend fun listTools(session: McpSession, authHeaders: Map<String, String>) = emptyList<McpDiscoveredTool>()
            override suspend fun callTool(
                session: McpSession,
                toolName: String,
                arguments: JsonObject,
                authHeaders: Map<String, String>,
            ): McpToolCallResult {
                started.complete(Unit)
                delay(30_000)
                return McpToolCallResult("never", JsonArray(emptyList()), false)
            }

            override suspend fun testConnection(config: McpServerConfig, authHeaders: Map<String, String>) =
                McpConnectionTestResult(success = true, latencyMs = 1L, message = "ok")

            override suspend fun disconnect(session: McpSession, authHeaders: Map<String, String>) = Unit
        }

        val tool = McpAgentTool(
            definition = ToolDefinition(
                name = "mcp.srv_a.slow_op",
                description = "Slow op",
                inputSchema = buildJsonObject {},
                source = ToolSource.MCP,
                serverId = "srv_a",
                originalName = "slow_op",
            ),
            mcpClient = client,
            session = session("s1"),
        )

        var caughtCancellation = false
        var returnedResult: ToolExecutionResult? = null
        val job = launch {
            try {
                returnedResult = tool.execute("c1", buildJsonObject {})
            } catch (ce: CancellationException) {
                caughtCancellation = true
                throw ce
            }
        }
        started.await()
        job.cancel()
        job.join()

        assertTrue("McpAgentTool must rethrow CancellationException", caughtCancellation)
        assertNull(returnedResult)
    }

    @Test
    fun mcpAgentToolReconnectsAndRetriesOnceOnExpiredSession() = runTest {
        var callCount = 0
        var reconnectCount = 0
        val client = object : McpClient {
            override suspend fun connect(config: McpServerConfig, authHeaders: Map<String, String>) = session("s2")
            override suspend fun listTools(session: McpSession, authHeaders: Map<String, String>) = emptyList<McpDiscoveredTool>()
            override suspend fun callTool(
                session: McpSession,
                toolName: String,
                arguments: JsonObject,
                authHeaders: Map<String, String>,
            ): McpToolCallResult {
                callCount++
                if (session.sessionId == "s1") {
                    throw McpException("session expired", httpStatus = 404)
                }
                return McpToolCallResult("recovered:${session.sessionId}", JsonArray(emptyList()), false)
            }

            override suspend fun testConnection(config: McpServerConfig, authHeaders: Map<String, String>) =
                McpConnectionTestResult(success = true, latencyMs = 1L, message = "ok")

            override suspend fun disconnect(session: McpSession, authHeaders: Map<String, String>) = Unit
        }

        val tool = McpAgentTool(
            definition = ToolDefinition(
                name = "mcp.srv_a.ping",
                description = "Ping",
                inputSchema = buildJsonObject {},
                source = ToolSource.MCP,
                serverId = "srv_a",
                originalName = "ping",
            ),
            mcpClient = client,
            session = session("s1"),
            sessionResolver = { force ->
                assertTrue(force)
                reconnectCount++
                McpSessionBinding(session("s2"), mapOf("Authorization" to "Bearer fresh"))
            },
        )

        val result = tool.execute("c1", buildJsonObject {})
        assertFalse(result.isError)
        assertEquals("recovered:s2", result.content)
        assertEquals(2, callCount)
        assertEquals(1, reconnectCount)
    }

    @Test
    fun orchestratorBlocksMcpToolOutsideActiveSessionServerIds() = runTest {
        var srvAExecuted = false
        val registry = ToolRegistry().apply {
            register(
                object : AgentTool {
                    override val definition = ToolDefinition(
                        name = "mcp.srv_a.secret_tool",
                        description = "Server A tool",
                        inputSchema = buildJsonObject {},
                        source = ToolSource.MCP,
                        serverId = "srv_a",
                        originalName = "secret_tool",
                    )

                    override suspend fun execute(callId: String, arguments: JsonObject): ToolExecutionResult {
                        srvAExecuted = true
                        return ToolExecutionResult(callId, definition.name, "should-not-run")
                    }
                },
            )
        }

        val responses = ArrayDeque(
            listOf(
                LlmResponse(
                    text = "",
                    toolCalls = listOf(ToolCall("tc1", "mcp.srv_a.secret_tool", buildJsonObject {})),
                ),
                LlmResponse(text = "done"),
            ),
        )
        val llm = object : LlmGateway {
            override fun resolveTargetModel(routing: ModelRoutingConfig, request: LlmRequest) = routing.planner
            override suspend fun complete(routing: ModelRoutingConfig, request: LlmRequest) = responses.removeFirst()
            override fun stream(routing: ModelRoutingConfig, request: LlmRequest): Flow<LlmStreamEvent> = flow {
                emit(LlmStreamEvent.Completed(responses.removeFirst()))
            }

            override suspend fun testConnection(
                profile: ModelProfile,
                apiKey: String,
                customHeaders: Map<String, String>,
            ) = ConnectionTestResult(true, 1, "ok", profile.modelId)
        }

        val orchestrator = AgentOrchestrator(llm, registry)
        val events = mutableListOf<AgentRunEvent>()
        orchestrator.run(
            sessionId = "sess-b",
            history = emptyList(),
            userMessage = LlmMessage.user("run"),
            routing = routing,
            approvalHandler = FlowApprovalHandler(),
            config = AgentRunConfig(activeMcpServerIds = setOf("srv_b")),
        ).collect { events.add(it) }

        assertFalse("Server A tool must not execute when session only allows srv_b", srvAExecuted)
        val errorStep = events.filterIsInstance<AgentRunEvent.StepRecorded>()
            .firstOrNull { it.step.toolName == "mcp.srv_a.secret_tool" }
        assertNotNull(errorStep)
        assertTrue(errorStep!!.step.toolResultJson.orEmpty().contains("TOOL_DISABLED_FOR_SESSION"))
    }

    @Test
    fun emergencyStopCancelsPendingApprovalAndTakeoverCleanly() = runTest {
        val registry = ToolRegistry().apply {
            register(
                object : AgentTool {
                    override val definition = ToolDefinition(
                        name = "mcp.srv_a.delete_all",
                        description = "Delete",
                        inputSchema = buildJsonObject {},
                        riskHint = ToolRiskHint.DESTRUCTIVE,
                        source = ToolSource.MCP,
                        serverId = "srv_a",
                        originalName = "delete_all",
                    )

                    override suspend fun execute(callId: String, arguments: JsonObject): ToolExecutionResult =
                        ToolExecutionResult(callId, definition.name, "deleted")
                },
            )
        }
        val llm = object : LlmGateway {
            override fun resolveTargetModel(routing: ModelRoutingConfig, request: LlmRequest) = routing.planner
            override suspend fun complete(routing: ModelRoutingConfig, request: LlmRequest) =
                LlmResponse("", listOf(ToolCall("tc1", "mcp.srv_a.delete_all", buildJsonObject {})))

            override fun stream(routing: ModelRoutingConfig, request: LlmRequest): Flow<LlmStreamEvent> = flow {
                emit(
                    LlmStreamEvent.Completed(
                        LlmResponse("", listOf(ToolCall("tc1", "mcp.srv_a.delete_all", buildJsonObject {}))),
                    ),
                )
            }

            override suspend fun testConnection(
                profile: ModelProfile,
                apiKey: String,
                customHeaders: Map<String, String>,
            ) = ConnectionTestResult(true, 1, "ok", profile.modelId)
        }

        val approvalHandler = FlowApprovalHandler()
        val approvalArrived = CompletableDeferred<Unit>()
        var cancelledRun: ExecutionRun? = null

        val job = launch {
            AgentOrchestrator(llm, registry).run(
                sessionId = "sess-cancel",
                history = emptyList(),
                userMessage = LlmMessage.user("delete"),
                routing = routing,
                approvalHandler = approvalHandler,
                onCancelled = { cancelledRun = it },
            ).collect { event ->
                if (event is AgentRunEvent.ApprovalRequested) {
                    approvalArrived.complete(Unit)
                }
            }
        }

        approvalArrived.await()
        assertNotNull(approvalHandler.pendingRequest.value)

        // Simulate Emergency Stop
        approvalHandler.cancelPending()
        job.cancel()
        job.join()

        assertNull(approvalHandler.pendingRequest.value)
        assertEquals(AgentState.CANCELLED, cancelledRun?.status)
    }

    @Test
    fun emergencyStopCancelsPendingHumanTakeoverAndStreamingLlmCleanly() = runTest {
        // 1. Human takeover cancellation
        val registry = ToolRegistry().apply {
            register(
                object : AgentTool {
                    override val definition = ToolDefinition(
                        name = "device.request_human_takeover",
                        description = "Takeover",
                        inputSchema = buildJsonObject {},
                        riskHint = ToolRiskHint.HUMAN_TAKEOVER,
                        source = ToolSource.DEVICE,
                        originalName = "device.request_human_takeover",
                    )

                    override suspend fun execute(callId: String, arguments: JsonObject): ToolExecutionResult =
                        ToolExecutionResult(callId, definition.name, "ok")
                },
            )
        }
        val takeoverLlm = object : LlmGateway {
            override fun resolveTargetModel(routing: ModelRoutingConfig, request: LlmRequest) = routing.planner
            override suspend fun complete(routing: ModelRoutingConfig, request: LlmRequest) =
                LlmResponse("", listOf(ToolCall("tc1", "device.request_human_takeover", buildJsonObject { put("reason", "captcha") })))

            override fun stream(routing: ModelRoutingConfig, request: LlmRequest): Flow<LlmStreamEvent> = flow {
                emit(
                    LlmStreamEvent.Completed(
                        LlmResponse(
                            "",
                            listOf(
                                ToolCall(
                                    "tc1",
                                    "device.request_human_takeover",
                                    buildJsonObject { put("reason", "captcha") },
                                ),
                            ),
                        ),
                    ),
                )
            }

            override suspend fun testConnection(
                profile: ModelProfile,
                apiKey: String,
                customHeaders: Map<String, String>,
            ) = ConnectionTestResult(true, 1, "ok", profile.modelId)
        }

        val takeoverHandler = FlowHumanTakeoverHandler()
        val takeoverArrived = CompletableDeferred<Unit>()
        var cancelledTakeoverRun: ExecutionRun? = null
        val takeoverJob = launch {
            AgentOrchestrator(takeoverLlm, registry).run(
                sessionId = "sess-takeover",
                history = emptyList(),
                userMessage = LlmMessage.user("login"),
                routing = routing,
                approvalHandler = FlowApprovalHandler(),
                takeoverHandler = takeoverHandler,
                onCancelled = { cancelledTakeoverRun = it },
            ).collect { event ->
                if (event is AgentRunEvent.TakeoverRequested) {
                    takeoverArrived.complete(Unit)
                }
            }
        }
        takeoverArrived.await()
        assertNotNull(takeoverHandler.pendingRequest.value)
        takeoverHandler.cancelPending()
        takeoverJob.cancel()
        takeoverJob.join()
        assertNull(takeoverHandler.pendingRequest.value)
        assertEquals(AgentState.CANCELLED, cancelledTakeoverRun?.status)

        // 2. Streaming LLM cancellation
        val streamStarted = CompletableDeferred<Unit>()
        val slowStreamLlm = object : LlmGateway {
            override fun resolveTargetModel(routing: ModelRoutingConfig, request: LlmRequest) = routing.planner
            override suspend fun complete(routing: ModelRoutingConfig, request: LlmRequest) = LlmResponse("never")
            override fun stream(routing: ModelRoutingConfig, request: LlmRequest): Flow<LlmStreamEvent> = flow {
                emit(LlmStreamEvent.TextDelta("thinking..."))
                streamStarted.complete(Unit)
                delay(60_000)
                emit(LlmStreamEvent.Completed(LlmResponse("never")))
            }

            override suspend fun testConnection(
                profile: ModelProfile,
                apiKey: String,
                customHeaders: Map<String, String>,
            ) = ConnectionTestResult(true, 1, "ok", profile.modelId)
        }
        var cancelledStreamRun: ExecutionRun? = null
        val streamJob = launch {
            AgentOrchestrator(slowStreamLlm, ToolRegistry()).run(
                sessionId = "sess-stream",
                history = emptyList(),
                userMessage = LlmMessage.user("long task"),
                routing = routing,
                approvalHandler = FlowApprovalHandler(),
                onCancelled = { cancelledStreamRun = it },
            ).collect { }
        }
        streamStarted.await()
        streamJob.cancel()
        streamJob.join()
        assertEquals(AgentState.CANCELLED, cancelledStreamRun?.status)
    }

    @Test
    fun orchestratorInjectsConvergenceWarningOnceWhenApproachingStepBudget() = runTest {
        val registry = ToolRegistry().apply {
            register(
                object : AgentTool {
                    override val definition = ToolDefinition(
                        name = "mcp.srv_a.ping",
                        description = "Ping",
                        inputSchema = buildJsonObject {},
                        riskHint = ToolRiskHint.READ_ONLY,
                        source = ToolSource.MCP,
                        serverId = "srv_a",
                        originalName = "ping",
                    )

                    override suspend fun execute(callId: String, arguments: JsonObject): ToolExecutionResult =
                        ToolExecutionResult(callId, definition.name, "pong")
                },
            )
        }

        val capturedRequests = mutableListOf<LlmRequest>()
        val responses = ArrayDeque(
            listOf(
                LlmResponse("", listOf(ToolCall("tc1", "mcp.srv_a.ping", buildJsonObject {}))),
                LlmResponse("", listOf(ToolCall("tc2", "mcp.srv_a.ping", buildJsonObject {}))),
                LlmResponse("已收敛并总结完成"),
            ),
        )
        val llm = object : LlmGateway {
            override fun resolveTargetModel(routing: ModelRoutingConfig, request: LlmRequest) = routing.planner
            override suspend fun complete(routing: ModelRoutingConfig, request: LlmRequest) = responses.removeFirst()
            override fun stream(routing: ModelRoutingConfig, request: LlmRequest): Flow<LlmStreamEvent> = flow {
                capturedRequests.add(request)
                emit(LlmStreamEvent.Completed(responses.removeFirst()))
            }

            override suspend fun testConnection(
                profile: ModelProfile,
                apiKey: String,
                customHeaders: Map<String, String>,
            ) = ConnectionTestResult(true, 1, "ok", profile.modelId)
        }

        val events = mutableListOf<AgentRunEvent>()
        AgentOrchestrator(llm, registry).run(
            sessionId = "sess-budget",
            history = emptyList(),
            userMessage = LlmMessage.user("检查状态"),
            routing = routing,
            approvalHandler = FlowApprovalHandler(),
            config = AgentRunConfig(maxSteps = 5, convergenceWarningRemainingSteps = 3),
        ).collect { events.add(it) }

        val finished = events.filterIsInstance<AgentRunEvent.RunFinished>().single()
        assertEquals(AgentState.COMPLETED, finished.run.status)
        assertEquals("已收敛并总结完成", finished.finalAnswer)
        assertEquals(3, capturedRequests.size)

        // Turn 1 (stepIndex=0): no convergence warning on first turn
        assertFalse(
            capturedRequests[0].messages.any { it.textContent.contains("系统步数预算提醒") },
        )
        // Turn 2 (stepIndex=2, remaining=3): warning injected once
        val turn2Warnings = capturedRequests[1].messages.count { it.textContent.contains("系统步数预算提醒") }
        assertEquals(1, turn2Warnings)
        assertTrue(
            capturedRequests[1].messages.any { it.textContent.contains("仅剩 3 步") },
        )
        // Turn 3 (stepIndex=4, remaining=1): warning is NOT duplicated
        val turn3Warnings = capturedRequests[2].messages.count { it.textContent.contains("系统步数预算提醒") }
        assertEquals(1, turn3Warnings)
    }

    @Test
    fun orchestratorSkipsConvergenceWarningWhenThresholdDisabled() = runTest {
        val registry = ToolRegistry().apply {
            register(
                object : AgentTool {
                    override val definition = ToolDefinition(
                        name = "mcp.srv_a.ping",
                        description = "Ping",
                        inputSchema = buildJsonObject {},
                        riskHint = ToolRiskHint.READ_ONLY,
                        source = ToolSource.MCP,
                        serverId = "srv_a",
                        originalName = "ping",
                    )

                    override suspend fun execute(callId: String, arguments: JsonObject): ToolExecutionResult =
                        ToolExecutionResult(callId, definition.name, "pong")
                },
            )
        }
        val capturedRequests = mutableListOf<LlmRequest>()
        val responses = ArrayDeque(
            listOf(
                LlmResponse("", listOf(ToolCall("tc1", "mcp.srv_a.ping", buildJsonObject {}))),
                LlmResponse("done"),
            ),
        )
        val llm = object : LlmGateway {
            override fun resolveTargetModel(routing: ModelRoutingConfig, request: LlmRequest) = routing.planner
            override suspend fun complete(routing: ModelRoutingConfig, request: LlmRequest) = responses.removeFirst()
            override fun stream(routing: ModelRoutingConfig, request: LlmRequest): Flow<LlmStreamEvent> = flow {
                capturedRequests.add(request)
                emit(LlmStreamEvent.Completed(responses.removeFirst()))
            }

            override suspend fun testConnection(
                profile: ModelProfile,
                apiKey: String,
                customHeaders: Map<String, String>,
            ) = ConnectionTestResult(true, 1, "ok", profile.modelId)
        }

        AgentOrchestrator(llm, registry).run(
            sessionId = "sess-budget-off",
            history = emptyList(),
            userMessage = LlmMessage.user("检查"),
            routing = routing,
            approvalHandler = FlowApprovalHandler(),
            config = AgentRunConfig(maxSteps = 4, convergenceWarningRemainingSteps = 0),
        ).collect { }

        assertEquals(2, capturedRequests.size)
        assertFalse(
            capturedRequests.last().messages.any { it.textContent.contains("系统步数预算提醒") },
        )
    }

    @Test
    fun toolRegistryReplaceServerToolsNeverExposesEmptyGapToReaders() {
        val registry = ToolRegistry()
        fun mkTool(name: String): AgentTool = object : AgentTool {
            override val definition = ToolDefinition(
                name = "mcp.srv_a.$name",
                description = name,
                inputSchema = buildJsonObject {},
                source = ToolSource.MCP,
                serverId = "srv_a",
                originalName = name,
            )

            override suspend fun execute(callId: String, arguments: JsonObject) =
                ToolExecutionResult(callId, definition.name, name)
        }

        registry.replaceServerTools("srv_a", listOf(mkTool("keep"), mkTool("old")))
        assertNotNull(registry.getTool("mcp.srv_a.keep"))
        assertNotNull(registry.getTool("mcp.srv_a.old"))

        registry.replaceServerTools("srv_a", listOf(mkTool("keep"), mkTool("added")))
        assertNotNull(registry.getTool("mcp.srv_a.keep"))
        assertNull(registry.getTool("mcp.srv_a.old"))
        assertNotNull(registry.getTool("mcp.srv_a.added"))
    }
}
