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
import com.mobileagent.core.model.ContentPart
import com.mobileagent.core.model.ExecutionStepType
import com.mobileagent.core.model.ForegroundAppInfo
import com.mobileagent.core.model.InstalledAppInfo
import com.mobileagent.core.model.LlmMessage
import com.mobileagent.core.model.LlmRequest
import com.mobileagent.core.model.LlmResponse
import com.mobileagent.core.model.LlmStreamEvent
import com.mobileagent.core.model.MessageRole
import com.mobileagent.core.model.ModelProfile
import com.mobileagent.core.model.ModelRoutingConfig
import com.mobileagent.core.model.NormalizedBounds
import com.mobileagent.core.model.ProviderType
import com.mobileagent.core.model.ResolvedModelConfig
import com.mobileagent.core.model.SafetyDecision
import com.mobileagent.core.model.ScreenState
import com.mobileagent.core.model.TakeoverTriggerType
import com.mobileagent.core.model.TokenUsage
import com.mobileagent.core.model.ToolCall
import com.mobileagent.core.model.ToolRiskHint
import com.mobileagent.core.model.ToolSource
import com.mobileagent.core.model.UiBounds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val FAKE_SOM_BASE64 = "ZmFrZS1zb20taW1hZ2U="

private data class CaptureCall(
    val includeVisual: Boolean,
    val forceVisual: Boolean,
    val runId: String?,
    val stepIndex: Int?,
)

private data class LongPressCall(
    val nodeId: Int?,
    val normX: Int?,
    val normY: Int?,
    val durationMs: Long,
)

private data class InputTextCall(
    val text: String,
    val nodeId: Int?,
    val submit: Boolean,
)

private data class SwipeCall(
    val direction: String?,
    val startX: Int?,
    val startY: Int?,
    val endX: Int?,
    val endY: Int?,
    val durationMs: Long,
)

private class FakeDeviceAutomationGateway(
    initialScreen: ScreenState,
) : DeviceAutomationGateway {
    var currentScreen: ScreenState = initialScreen
    val captureQueue = ArrayDeque<ScreenState>()
    val captureCalls = mutableListOf<CaptureCall>()
    val openAppCalls = mutableListOf<String>()
    val clickNodeCalls = mutableListOf<Int>()
    val clickPointCalls = mutableListOf<Pair<Int, Int>>()
    val longPressCalls = mutableListOf<LongPressCall>()
    val inputTextCalls = mutableListOf<InputTextCall>()
    val swipeCalls = mutableListOf<SwipeCall>()
    val navigateCalls = mutableListOf<String>()
    val waitCalls = mutableListOf<Double>()
    var available: Boolean = true

    override suspend fun isAvailable(): Boolean = available

    override suspend fun captureScreen(
        includeVisual: Boolean,
        forceVisual: Boolean,
        runId: String?,
        stepIndex: Int?,
    ): ScreenState {
        captureCalls.add(
            CaptureCall(
                includeVisual = includeVisual,
                forceVisual = forceVisual,
                runId = runId,
                stepIndex = stepIndex,
            ),
        )
        if (captureQueue.isNotEmpty()) {
            val queued = captureQueue.removeFirst()
            currentScreen = queued
            return queued
        }
        if ((includeVisual || forceVisual) && !currentScreen.hasSomImage) {
            currentScreen = currentScreen.copy(
                somImageBase64 = FAKE_SOM_BASE64,
                somImageMimeType = "image/jpeg",
                screenshotPath = "/tmp/traces/som-${captureCalls.size}.jpg",
            )
        }
        return currentScreen
    }

    override suspend fun listApps(query: String?): List<InstalledAppInfo> {
        val apps = listOf(
            InstalledAppInfo(packageName = "com.sankuai.meituan", appName = "美团"),
            InstalledAppInfo(packageName = "com.tencent.mm", appName = "微信"),
        )
        if (query.isNullOrBlank()) return apps
        return apps.filter {
            it.appName.contains(query, ignoreCase = true) ||
                it.packageName.contains(query, ignoreCase = true)
        }
    }

    override suspend fun openApp(packageName: String): DeviceActionOutcome {
        openAppCalls.add(packageName)
        return DeviceActionOutcome(true, "opened $packageName", currentScreen)
    }

    override suspend fun clickNode(nodeId: Int): DeviceActionOutcome {
        clickNodeCalls.add(nodeId)
        return DeviceActionOutcome(true, "clicked node $nodeId", currentScreen)
    }

    override suspend fun clickPoint(normX: Int, normY: Int): DeviceActionOutcome {
        clickPointCalls.add(normX to normY)
        return DeviceActionOutcome(true, "clicked point ($normX,$normY)", currentScreen)
    }

    override suspend fun longPress(
        nodeId: Int?,
        normX: Int?,
        normY: Int?,
        durationMs: Long,
    ): DeviceActionOutcome {
        longPressCalls.add(LongPressCall(nodeId, normX, normY, durationMs))
        return DeviceActionOutcome(true, "long pressed", currentScreen)
    }

    override suspend fun inputText(
        text: String,
        nodeId: Int?,
        submit: Boolean,
    ): DeviceActionOutcome {
        inputTextCalls.add(InputTextCall(text, nodeId, submit))
        return DeviceActionOutcome(true, "input text", currentScreen)
    }

    override suspend fun swipe(
        direction: String?,
        startX: Int?,
        startY: Int?,
        endX: Int?,
        endY: Int?,
        durationMs: Long,
    ): DeviceActionOutcome {
        swipeCalls.add(SwipeCall(direction, startX, startY, endX, endY, durationMs))
        return DeviceActionOutcome(true, "swiped", currentScreen)
    }

    override suspend fun navigate(action: String): DeviceActionOutcome {
        navigateCalls.add(action)
        return DeviceActionOutcome(true, "navigated $action", currentScreen)
    }

    override suspend fun waitSeconds(seconds: Double): DeviceActionOutcome {
        waitCalls.add(seconds)
        return DeviceActionOutcome(true, "waited $seconds", currentScreen)
    }

    override fun getLatestScreenState(): ScreenState? = currentScreen

    override fun resolveNodeById(nodeId: Int): CompactUiNode? = currentScreen.findNodeById(nodeId)

    override fun resolveNodeAtNormalizedPoint(normX: Int, normY: Int): CompactUiNode? =
        currentScreen.findSmallestNodeAtNormalizedPoint(normX, normY)
}

private class ScriptedLlmGateway(
    private val responses: ArrayDeque<LlmResponse>,
) : LlmGateway {
    val capturedRequests = mutableListOf<LlmRequest>()
    val resolvedModelIds = mutableListOf<String>()

    override fun resolveTargetModel(
        routing: ModelRoutingConfig,
        request: LlmRequest,
    ): ResolvedModelConfig {
        val vision = routing.vision
        return if (request.requiresVision && vision != null && vision.profile.supportsVision) {
            vision
        } else {
            routing.planner
        }
    }

    override suspend fun complete(
        routing: ModelRoutingConfig,
        request: LlmRequest,
    ): LlmResponse {
        capturedRequests.add(request)
        resolvedModelIds.add(resolveTargetModel(routing, request).profile.modelId)
        return responses.removeFirst()
    }

    override fun stream(
        routing: ModelRoutingConfig,
        request: LlmRequest,
    ): Flow<LlmStreamEvent> = flow {
        capturedRequests.add(request)
        resolvedModelIds.add(resolveTargetModel(routing, request).profile.modelId)
        val response = responses.removeFirst()
        if (response.text.isNotEmpty()) {
            emit(LlmStreamEvent.TextDelta(response.text))
        }
        emit(LlmStreamEvent.Completed(response))
    }

    override suspend fun testConnection(
        profile: ModelProfile,
        apiKey: String,
        customHeaders: Map<String, String>,
    ): ConnectionTestResult = ConnectionTestResult(true, 1, "ok", profile.modelId)
}

class DeviceToolsAndStateMachineTest {

    private val plannerConfig = ResolvedModelConfig(
        profile = ModelProfile(
            id = "planner-1",
            name = "Planner",
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://mock.local/v1",
            modelId = "mock-planner",
            supportsVision = false,
            isDefaultPlanner = true,
        ),
        apiKey = "sk-mock",
    )

    private val visionConfig = ResolvedModelConfig(
        profile = ModelProfile(
            id = "vision-1",
            name = "Vision",
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://mock.local/v1",
            modelId = "mock-vision",
            supportsVision = true,
            isDefaultVision = true,
        ),
        apiKey = "sk-mock",
    )

    private val routing = ModelRoutingConfig(
        planner = plannerConfig,
        vision = visionConfig,
    )

    private fun compactNode(
        id: Int,
        label: String,
        role: String = "btn",
        isClickable: Boolean = true,
        isEditable: Boolean = false,
        isPassword: Boolean = false,
        viewId: String? = null,
        normalizedBounds: NormalizedBounds = NormalizedBounds(0, 0, 500, 500),
    ) = CompactUiNode(
        nodeId = id,
        nodeKey = "node-$id",
        role = role,
        label = label,
        bounds = UiBounds(0, 0, 540, 1200),
        normalizedBounds = normalizedBounds,
        isClickable = isClickable,
        isEditable = isEditable,
        isPassword = isPassword,
        viewId = viewId,
    )

    private fun screen(
        packageName: String = "com.demo.app",
        appName: String = "Demo",
        signature: String = "sig-home",
        compactTreeText: String = "[1] btn \"外卖\"",
        compactNodes: List<CompactUiNode> = listOf(compactNode(1, "外卖")),
        isSecureScreen: Boolean = false,
        hasPasswordField: Boolean = false,
        somBase64: String? = null,
    ) = ScreenState(
        foregroundApp = ForegroundAppInfo(packageName = packageName, appName = appName),
        width = 1080,
        height = 2400,
        compactNodes = compactNodes,
        compactTreeText = compactTreeText,
        screenSignature = signature,
        hasPasswordField = hasPasswordField,
        isSecureScreen = isSecureScreen,
        somImageBase64 = somBase64,
        somImageMimeType = if (somBase64 != null) "image/jpeg" else null,
        screenshotPath = if (somBase64 != null) "/tmp/som.jpg" else null,
    )

    @Test
    fun deviceToolSuiteInvokesAllGatewayCapabilities() = runTest {
        val initialScreen = screen(
            packageName = "com.sankuai.meituan",
            appName = "美团",
            signature = "sig-meituan",
            compactTreeText = "[1] btn \"外卖\"\n[2] input \"搜索商家或商品\"",
            compactNodes = listOf(
                compactNode(1, "外卖"),
                compactNode(
                    id = 2,
                    label = "搜索商家或商品",
                    role = "input",
                    isClickable = false,
                    isEditable = true,
                ),
            ),
        )
        val gateway = FakeDeviceAutomationGateway(initialScreen)
        val tools = DeviceToolFactory.createAll(gateway)
        assertEquals(13, tools.size)
        assertEquals(DeviceToolNames.ALL, tools.map { it.definition.name }.toSet())
        tools.forEach { tool ->
            assertEquals(ToolSource.DEVICE, tool.definition.source)
        }
        val byName = tools.associateBy { it.definition.name }
        assertEquals(ToolRiskHint.READ_ONLY, byName.getValue(DeviceToolNames.GET_SCREEN).definition.riskHint)
        assertEquals(ToolRiskHint.READ_ONLY, byName.getValue(DeviceToolNames.LIST_APPS).definition.riskHint)
        assertEquals(ToolRiskHint.READ_ONLY, byName.getValue(DeviceToolNames.WAIT).definition.riskHint)
        assertEquals(
            ToolRiskHint.HUMAN_TAKEOVER,
            byName.getValue(DeviceToolNames.REQUEST_HUMAN_TAKEOVER).definition.riskHint,
        )

        val getScreen = byName.getValue(DeviceToolNames.GET_SCREEN)
        val getScreenResult = getScreen.execute("call-1", buildJsonObject {})
        assertFalse(getScreenResult.isError)
        val screenJson = Json.parseToJsonElement(getScreenResult.content).jsonObject
        assertEquals("[0, 1000]", screenJson.getValue("coordinateSpace").jsonPrimitive.content)
        assertEquals("1080", screenJson.getValue("screenWidth").jsonPrimitive.content)
        assertEquals("2400", screenJson.getValue("screenHeight").jsonPrimitive.content)
        assertEquals(initialScreen.compactTreeText, screenJson.getValue("compactTree").jsonPrimitive.content)
        assertEquals("2", screenJson.getValue("nodeCount").jsonPrimitive.content)
        assertEquals("false", screenJson.getValue("visualIncluded").jsonPrimitive.content)
        assertEquals("false", screenJson.getValue("isSecureScreen").jsonPrimitive.content)
        assertTrue(screenJson.getValue("foregroundApp").jsonPrimitive.content.contains("美团"))
        assertTrue(screenJson.getValue("foregroundApp").jsonPrimitive.content.contains("com.sankuai.meituan"))
        assertEquals("sig-meituan", getScreenResult.metadata["screenSignature"])
        assertEquals("false", getScreenResult.metadata["hasSomImage"])
        assertEquals("false", getScreenResult.metadata["isSecureScreen"])
        assertEquals("com.sankuai.meituan", getScreenResult.metadata["foregroundPackage"])
        assertEquals("", getScreenResult.metadata["screenshotPath"])

        val visualResult = getScreen.execute("call-1b", buildJsonObject { put("include_visual", true) })
        assertFalse(visualResult.isError)
        val visualJson = Json.parseToJsonElement(visualResult.content).jsonObject
        assertEquals("true", visualJson.getValue("visualIncluded").jsonPrimitive.content)
        assertEquals("true", visualResult.metadata["hasSomImage"])
        assertTrue(gateway.captureCalls.last().includeVisual)

        val listApps = byName.getValue(DeviceToolNames.LIST_APPS)
        val listResult = listApps.execute("call-2", buildJsonObject { put("query", "美") })
        assertFalse(listResult.isError)
        val appsJson = Json.parseToJsonElement(listResult.content).jsonObject
        assertEquals("1", appsJson.getValue("count").jsonPrimitive.content)
        val appsArray = appsJson.getValue("apps").jsonArray
        assertEquals("com.sankuai.meituan", appsArray.single().jsonObject.getValue("packageName").jsonPrimitive.content)

        val openAppResult = byName.getValue(DeviceToolNames.OPEN_APP).execute(
            "call-3",
            buildJsonObject { put("package_name", "com.sankuai.meituan") },
        )
        assertFalse(openAppResult.isError)
        assertEquals(listOf("com.sankuai.meituan"), gateway.openAppCalls)
        assertTrue(openAppResult.content.contains("updatedScreen"))
        assertEquals(initialScreen.compactTreeText, updatedScreenCompactTree(openAppResult.content))

        val clickNodeResult = byName.getValue(DeviceToolNames.CLICK_NODE).execute(
            "call-4",
            buildJsonObject { put("node_id", 1) },
        )
        assertFalse(clickNodeResult.isError)
        assertEquals(listOf(1), gateway.clickNodeCalls)
        assertEquals(initialScreen.compactTreeText, updatedScreenCompactTree(clickNodeResult.content))

        val clickPointResult = byName.getValue(DeviceToolNames.CLICK_POINT).execute(
            "call-5",
            buildJsonObject {
                put("x", 500)
                put("y", 750)
            },
        )
        assertFalse(clickPointResult.isError)
        assertEquals(listOf(500 to 750), gateway.clickPointCalls)
        assertTrue(clickPointResult.content.contains("updatedScreen"))

        val longPressResult = byName.getValue(DeviceToolNames.LONG_PRESS).execute(
            "call-6",
            buildJsonObject {
                put("node_id", 1)
                put("duration_ms", 700)
            },
        )
        assertFalse(longPressResult.isError)
        assertEquals(1, gateway.longPressCalls.size)
        assertEquals(1, gateway.longPressCalls.single().nodeId)
        assertEquals(700L, gateway.longPressCalls.single().durationMs)

        val inputResult = byName.getValue(DeviceToolNames.INPUT_TEXT).execute(
            "call-7",
            buildJsonObject {
                put("text", "咖啡")
                put("node_id", 2)
                put("submit", true)
            },
        )
        assertFalse(inputResult.isError)
        assertEquals(InputTextCall("咖啡", 2, true), gateway.inputTextCalls.single())
        assertTrue(inputResult.content.contains("updatedScreen"))

        val swipeResult = byName.getValue(DeviceToolNames.SWIPE).execute(
            "call-8",
            buildJsonObject {
                put("direction", "up")
                put("duration_ms", 400)
            },
        )
        assertFalse(swipeResult.isError)
        assertEquals(1, gateway.swipeCalls.size)
        assertEquals("up", gateway.swipeCalls.single().direction)
        assertEquals(400L, gateway.swipeCalls.single().durationMs)

        val navigateResult = byName.getValue(DeviceToolNames.NAVIGATE).execute(
            "call-9",
            buildJsonObject { put("action", "back") },
        )
        assertFalse(navigateResult.isError)
        assertEquals(listOf("back"), gateway.navigateCalls)
        assertTrue(navigateResult.content.contains("updatedScreen"))

        val waitResult = byName.getValue(DeviceToolNames.WAIT).execute(
            "call-10",
            buildJsonObject { put("seconds", 2.5) },
        )
        assertFalse(waitResult.isError)
        assertEquals(listOf(2.5), gateway.waitCalls)

        val takeoverResult = byName.getValue(DeviceToolNames.REQUEST_HUMAN_TAKEOVER).execute(
            "call-11",
            buildJsonObject { put("reason", "请手动完成登录") },
        )
        assertFalse(takeoverResult.isError)
        val takeoverJson = Json.parseToJsonElement(takeoverResult.content).jsonObject
        assertEquals("human_takeover_requested", takeoverJson.getValue("status").jsonPrimitive.content)
        assertEquals("请手动完成登录", takeoverJson.getValue("reason").jsonPrimitive.content)
    }

    @Test
    fun highRiskGuiClickRequiresApprovalDenialFeedsBackAndApprovalExecutes() = runTest {
        val payScreen = screen(
            signature = "sig-pay",
            compactTreeText = "[1] btn \"立即支付\"",
            compactNodes = listOf(compactNode(1, "立即支付")),
        )
        val gateway = FakeDeviceAutomationGateway(payScreen)
        val registry = ToolRegistry()
        registry.registerAll(DeviceToolFactory.createAll(gateway))

        val llm = ScriptedLlmGateway(
            ArrayDeque(
                listOf(
                    LlmResponse(
                        text = "准备点击立即支付",
                        toolCalls = listOf(
                            ToolCall("c1", DeviceToolNames.CLICK_NODE, buildJsonObject { put("node_id", 1) }),
                        ),
                        usage = TokenUsage(80, 10),
                    ),
                    LlmResponse(
                        text = "用户拒绝后再次请求确认",
                        toolCalls = listOf(
                            ToolCall("c2", DeviceToolNames.CLICK_NODE, buildJsonObject { put("node_id", 1) }),
                        ),
                        usage = TokenUsage(100, 12),
                    ),
                    LlmResponse(
                        text = "已完成支付确认后的操作",
                        toolCalls = emptyList(),
                        usage = TokenUsage(50, 8),
                    ),
                ),
            ),
        )
        val approvalReasons = mutableListOf<String>()
        var approvalCount = 0
        val approvalHandler = object : ApprovalHandler {
            override suspend fun requestApproval(request: ApprovalRequest): ApprovalResponse {
                approvalCount++
                approvalReasons.add(request.reason)
                return if (approvalCount == 1) {
                    ApprovalResponse(request.id, approved = false, reason = "先不要支付")
                } else {
                    ApprovalResponse(request.id, approved = true)
                }
            }
        }

        val orchestrator = AgentOrchestrator(llm, registry)
        val events = orchestrator.run(
            runId = "run-approval",
            sessionId = "sess-1",
            history = emptyList(),
            userMessage = LlmMessage.user("帮我完成支付"),
            routing = routing,
            approvalHandler = approvalHandler,
            deviceGateway = gateway,
        ).let { flowEvents ->
            val collected = mutableListOf<AgentRunEvent>()
            flowEvents.collect { collected.add(it) }
            collected
        }

        assertEquals(2, approvalReasons.size)
        assertEquals(
            "目标元素「立即支付」命中高危关键词「支付」，需人工审批确认",
            approvalReasons.first(),
        )
        assertEquals(listOf(1), gateway.clickNodeCalls)
        assertTrue(
            events.any {
                it is AgentRunEvent.StateChanged && it.state == AgentState.WAITING_APPROVAL
            },
        )
        assertTrue(
            events.any {
                it is AgentRunEvent.StateChanged && it.state == AgentState.EXECUTING_GUI
            },
        )

        val deniedStep = events.filterIsInstance<AgentRunEvent.StepRecorded>()
            .map { it.step }
            .first { it.toolName == DeviceToolNames.CLICK_NODE && it.safetyDecision == SafetyDecision.DENIED }
        assertTrue(deniedStep.toolResultJson.orEmpty().contains("denied_by_user"))
        assertTrue(deniedStep.toolResultJson.orEmpty().contains("先不要支付"))

        val approvedStep = events.filterIsInstance<AgentRunEvent.StepRecorded>()
            .map { it.step }
            .first { it.toolName == DeviceToolNames.CLICK_NODE && it.safetyDecision == SafetyDecision.APPROVED }
        assertEquals(ExecutionStepType.TOOL_CALL, approvedStep.stepType)
        assertTrue(approvedStep.toolResultJson.orEmpty().contains("updatedScreen"))

        val secondLlmMessages = llm.capturedRequests[1].messages
        assertTrue(secondLlmMessages.last().textContent.contains("denied_by_user"))
        assertTrue(secondLlmMessages.last().textContent.contains("先不要支付"))

        val finished = events.filterIsInstance<AgentRunEvent.RunFinished>().single()
        assertEquals(AgentState.COMPLETED, finished.run.status)
        assertEquals("已完成支付确认后的操作", finished.finalAnswer)
    }

    @Test
    fun flagSecureTriggersHumanTakeoverRecapturesScreenAndResumes() = runTest {
        val secureScreen = screen(
            packageName = "com.bank.app",
            appName = "银行",
            signature = "sig-secure",
            compactTreeText = "[FLAG_SECURE]",
            compactNodes = emptyList(),
            isSecureScreen = true,
        )
        val freshScreen = screen(
            packageName = "com.bank.app",
            appName = "银行",
            signature = "sig-fresh",
            compactTreeText = "[1] text \"账户首页\"",
            compactNodes = listOf(compactNode(1, "账户首页", isClickable = false)),
        )
        val gateway = FakeDeviceAutomationGateway(secureScreen)
        gateway.captureQueue.add(freshScreen)
        val registry = ToolRegistry()
        registry.registerAll(DeviceToolFactory.createAll(gateway))

        val llm = ScriptedLlmGateway(
            ArrayDeque(
                listOf(
                    LlmResponse(
                        text = "查看当前屏幕",
                        toolCalls = listOf(
                            ToolCall("c1", DeviceToolNames.GET_SCREEN, buildJsonObject {}),
                        ),
                    ),
                    LlmResponse(text = "已回到账户首页", toolCalls = emptyList()),
                ),
            ),
        )
        val takeoverHandler = FlowHumanTakeoverHandler()
        val orchestrator = AgentOrchestrator(llm, registry)
        val collected = mutableListOf<AgentRunEvent>()
        val runJob = launch {
            orchestrator.run(
                runId = "run-secure",
                sessionId = "sess-1",
                history = emptyList(),
                userMessage = LlmMessage.user("打开银行账户"),
                routing = routing,
                approvalHandler = FlowApprovalHandler(),
                takeoverHandler = takeoverHandler,
                deviceGateway = gateway,
            ).collect { collected.add(it) }
        }

        val pendingRequest = withTimeout(5_000) {
            takeoverHandler.pendingRequest.filterNotNull().first()
        }
        assertEquals(TakeoverTriggerType.SECURE_SCREEN, pendingRequest.triggerType)
        assertEquals("com.bank.app", pendingRequest.foregroundPackage)
        assertTrue(pendingRequest.reason.contains("FLAG_SECURE"))
        assertTrue(
            collected.any {
                it is AgentRunEvent.StateChanged && it.state == AgentState.WAITING_HUMAN_TAKEOVER
            },
        )
        assertTrue(
            collected.any {
                it is AgentRunEvent.TakeoverRequested && it.request.id == pendingRequest.id
            },
        )
        assertTrue(
            collected.filterIsInstance<AgentRunEvent.StepRecorded>().any {
                it.step.stepType == ExecutionStepType.HUMAN_TAKEOVER &&
                    it.step.safetyDecision == SafetyDecision.HUMAN_TAKEOVER
            },
        )

        takeoverHandler.submitResume("我已完成登录")
        runJob.join()

        assertEquals(1, gateway.captureCalls.size)
        val recapture = gateway.captureCalls.single()
        assertEquals(false, recapture.includeVisual)
        assertEquals(false, recapture.forceVisual)
        assertEquals("run-secure", recapture.runId)

        val resumedRequest = llm.capturedRequests[1]
        val resumedContent = resumedRequest.messages.last().textContent
        val resumedJson = Json.parseToJsonElement(resumedContent).jsonObject
        assertEquals("resumed_after_human_takeover", resumedJson.getValue("status").jsonPrimitive.content)
        assertEquals("我已完成登录", resumedJson.getValue("userNote").jsonPrimitive.content)
        assertEquals(freshScreen.compactTreeText, resumedJson.getValue("compactTree").jsonPrimitive.content)
        assertTrue(
            collected.any {
                it is AgentRunEvent.StateChanged &&
                    it.state == AgentState.PLANNING &&
                    it.statusMessage.contains("人工接管已完成")
            },
        )
        val finished = collected.filterIsInstance<AgentRunEvent.RunFinished>().single()
        assertEquals(AgentState.COMPLETED, finished.run.status)
        assertEquals("已回到账户首页", finished.finalAnswer)
    }

    @Test
    fun passwordFieldAndModelRequestedTakeoverBothPauseAndResume() = runTest {
        val passwordScreen = screen(
            packageName = "com.pay.app",
            appName = "支付",
            signature = "sig-password",
            compactTreeText = "[1] input \"支付密码\"",
            compactNodes = listOf(
                compactNode(
                    id = 1,
                    label = "支付密码",
                    role = "input",
                    isClickable = false,
                    isEditable = true,
                    isPassword = true,
                    viewId = "com.pay.app:id/password",
                ),
            ),
            hasPasswordField = true,
        )
        val freshPasswordScreen = screen(
            packageName = "com.pay.app",
            appName = "支付",
            signature = "sig-password-done",
            compactTreeText = "[1] text \"已进入支付结果页\"",
            compactNodes = listOf(compactNode(1, "已进入支付结果页", isClickable = false)),
        )
        val passwordGateway = FakeDeviceAutomationGateway(passwordScreen)
        passwordGateway.captureQueue.add(freshPasswordScreen)
        val passwordRegistry = ToolRegistry()
        passwordRegistry.registerAll(DeviceToolFactory.createAll(passwordGateway))
        val passwordLlm = ScriptedLlmGateway(
            ArrayDeque(
                listOf(
                    LlmResponse(
                        text = "点击密码框",
                        toolCalls = listOf(
                            ToolCall("c1", DeviceToolNames.CLICK_NODE, buildJsonObject { put("node_id", 1) }),
                        ),
                    ),
                    LlmResponse(text = "支付密码已由用户完成", toolCalls = emptyList()),
                ),
            ),
        )
        val passwordTakeoverHandler = FlowHumanTakeoverHandler()
        val passwordOrchestrator = AgentOrchestrator(passwordLlm, passwordRegistry)
        val passwordEvents = mutableListOf<AgentRunEvent>()
        val passwordJob = launch {
            passwordOrchestrator.run(
                runId = "run-password",
                sessionId = "sess-1",
                history = emptyList(),
                userMessage = LlmMessage.user("输入支付密码"),
                routing = routing,
                approvalHandler = FlowApprovalHandler(),
                takeoverHandler = passwordTakeoverHandler,
                deviceGateway = passwordGateway,
            ).collect { passwordEvents.add(it) }
        }
        val passwordRequest = withTimeout(5_000) {
            passwordTakeoverHandler.pendingRequest.filterNotNull().first()
        }
        assertEquals(TakeoverTriggerType.PASSWORD_INPUT, passwordRequest.triggerType)
        assertTrue(passwordRequest.reason.contains("密码"))
        passwordTakeoverHandler.submitResume("已输入密码")
        passwordJob.join()
        assertTrue(passwordGateway.clickNodeCalls.isEmpty())
        assertEquals(1, passwordGateway.captureCalls.size)
        val passwordResumedJson = Json.parseToJsonElement(
            passwordLlm.capturedRequests[1].messages.last().textContent,
        ).jsonObject
        assertEquals(
            freshPasswordScreen.compactTreeText,
            passwordResumedJson.getValue("compactTree").jsonPrimitive.content,
        )
        assertEquals(
            AgentState.COMPLETED,
            passwordEvents.filterIsInstance<AgentRunEvent.RunFinished>().single().run.status,
        )

        val modelGateway = FakeDeviceAutomationGateway(
            screen(
                signature = "sig-model",
                compactTreeText = "[1] btn \"登录\"",
                compactNodes = listOf(compactNode(1, "登录")),
            ),
        )
        val modelFreshScreen = screen(
            signature = "sig-model-done",
            compactTreeText = "[1] text \"登录成功\"",
            compactNodes = listOf(compactNode(1, "登录成功", isClickable = false)),
        )
        modelGateway.captureQueue.add(modelFreshScreen)
        val modelRegistry = ToolRegistry()
        modelRegistry.registerAll(DeviceToolFactory.createAll(modelGateway))
        val modelLlm = ScriptedLlmGateway(
            ArrayDeque(
                listOf(
                    LlmResponse(
                        text = "需要用户手动登录",
                        toolCalls = listOf(
                            ToolCall(
                                "c1",
                                DeviceToolNames.REQUEST_HUMAN_TAKEOVER,
                                buildJsonObject { put("reason", "请手动完成短信验证登录") },
                            ),
                        ),
                    ),
                    LlmResponse(text = "登录已完成，继续下一步", toolCalls = emptyList()),
                ),
            ),
        )
        val modelTakeoverHandler = FlowHumanTakeoverHandler()
        val modelOrchestrator = AgentOrchestrator(modelLlm, modelRegistry)
        val modelEvents = mutableListOf<AgentRunEvent>()
        val modelJob = launch {
            modelOrchestrator.run(
                runId = "run-model-takeover",
                sessionId = "sess-1",
                history = emptyList(),
                userMessage = LlmMessage.user("登录 App"),
                routing = routing,
                approvalHandler = FlowApprovalHandler(),
                takeoverHandler = modelTakeoverHandler,
                deviceGateway = modelGateway,
            ).collect { modelEvents.add(it) }
        }
        val modelRequest = withTimeout(5_000) {
            modelTakeoverHandler.pendingRequest.filterNotNull().first()
        }
        assertEquals(TakeoverTriggerType.MODEL_REQUESTED, modelRequest.triggerType)
        assertEquals("请手动完成短信验证登录", modelRequest.reason)
        modelTakeoverHandler.submitResume("登录好了")
        modelJob.join()
        assertEquals(1, modelGateway.captureCalls.size)
        val modelResumedContent = modelLlm.capturedRequests[1].messages.last().textContent
        val modelResumedJson = Json.parseToJsonElement(modelResumedContent).jsonObject
        assertEquals("resumed_after_human_takeover", modelResumedJson.getValue("status").jsonPrimitive.content)
        assertEquals("登录好了", modelResumedJson.getValue("userNote").jsonPrimitive.content)
        assertEquals(
            modelFreshScreen.compactTreeText,
            modelResumedJson.getValue("compactTree").jsonPrimitive.content,
        )
        assertEquals(
            AgentState.COMPLETED,
            modelEvents.filterIsInstance<AgentRunEvent.RunFinished>().single().run.status,
        )
    }

    @Test
    fun postExecutionSecureScreenTriggersTakeoverAfterToolStep() = runTest {
        val normalScreen = screen(signature = "sig-normal", compactTreeText = "[1] btn \"外卖\"")
        val secureScreen = screen(
            packageName = "com.bank.app",
            appName = "银行",
            signature = "sig-secure",
            compactTreeText = "[FLAG_SECURE]",
            compactNodes = emptyList(),
            isSecureScreen = true,
        )
        val freshScreen = screen(
            packageName = "com.bank.app",
            appName = "银行",
            signature = "sig-recaptured",
            compactTreeText = "[1] text \"银行首页\"",
            compactNodes = listOf(compactNode(1, "银行首页", isClickable = false)),
        )
        val gateway = FakeDeviceAutomationGateway(normalScreen)
        gateway.captureQueue.add(secureScreen)
        gateway.captureQueue.add(freshScreen)
        val registry = ToolRegistry()
        registry.registerAll(DeviceToolFactory.createAll(gateway))
        val llm = ScriptedLlmGateway(
            ArrayDeque(
                listOf(
                    LlmResponse(
                        text = "获取屏幕",
                        toolCalls = listOf(ToolCall("c1", DeviceToolNames.GET_SCREEN, buildJsonObject {})),
                    ),
                    LlmResponse(text = "已恢复", toolCalls = emptyList()),
                ),
            ),
        )
        val takeoverHandler = FlowHumanTakeoverHandler()
        val orchestrator = AgentOrchestrator(llm, registry)
        val collected = mutableListOf<AgentRunEvent>()
        val runJob = launch {
            orchestrator.run(
                runId = "run-post-secure",
                sessionId = "sess-1",
                history = emptyList(),
                userMessage = LlmMessage.user("查看银行页面"),
                routing = routing,
                approvalHandler = FlowApprovalHandler(),
                takeoverHandler = takeoverHandler,
                deviceGateway = gateway,
            ).collect { collected.add(it) }
        }
        val request = withTimeout(5_000) {
            takeoverHandler.pendingRequest.filterNotNull().first()
        }
        assertEquals(TakeoverTriggerType.SECURE_SCREEN, request.triggerType)
        takeoverHandler.submitResume("已处理")
        runJob.join()

        assertEquals(2, gateway.captureCalls.size)
        assertEquals("run-post-secure", gateway.captureCalls[1].runId)
        assertFalse(gateway.captureCalls[1].includeVisual)
        assertTrue(
            collected.filterIsInstance<AgentRunEvent.StepRecorded>().any {
                it.step.stepType == ExecutionStepType.TOOL_CALL &&
                    it.step.toolName == DeviceToolNames.GET_SCREEN &&
                    it.step.isSecureScreenSnapshot()
            },
        )
        val resumedContent = llm.capturedRequests[1].messages.last().textContent
        val resumedJson = Json.parseToJsonElement(resumedContent).jsonObject
        assertEquals("resumed_after_human_takeover", resumedJson.getValue("status").jsonPrimitive.content)
        assertEquals(freshScreen.compactTreeText, resumedJson.getValue("compactTree").jsonPrimitive.content)
    }

    private fun com.mobileagent.core.model.ExecutionStep.isSecureScreenSnapshot(): Boolean {
        return toolResultJson.orEmpty().contains("\"isSecureScreen\":true")
    }

    private fun updatedScreenCompactTree(content: String): String =
        Json.parseToJsonElement(content)
            .jsonObject.getValue("updatedScreen")
            .jsonObject.getValue("compactTree")
            .jsonPrimitive.content

    @Test
    fun stuckDetectionUpgradesToSomThenInjectsRecoveryHintAndRoutesVision() = runTest {
        val staticScreen = screen(
            signature = "sig-static",
            compactTreeText = "[1] btn \"刷新\"",
            compactNodes = listOf(compactNode(1, "刷新")),
        )
        val gateway = FakeDeviceAutomationGateway(staticScreen)
        val registry = ToolRegistry()
        registry.registerAll(DeviceToolFactory.createAll(gateway))

        val responses = ArrayDeque<LlmResponse>()
        repeat(6) { index ->
            responses.add(
                LlmResponse(
                    text = "点击刷新 $index",
                    toolCalls = listOf(
                        ToolCall("c$index", DeviceToolNames.CLICK_NODE, buildJsonObject { put("node_id", 1) }),
                    ),
                    usage = TokenUsage(40, 5),
                ),
            )
        }
        responses.add(LlmResponse(text = "已停止重复操作并等待下一步指示", toolCalls = emptyList()))
        val llm = ScriptedLlmGateway(responses)
        val orchestrator = AgentOrchestrator(llm, registry)
        val events = orchestrator.run(
            runId = "run-stuck",
            sessionId = "sess-1",
            history = emptyList(),
            userMessage = LlmMessage.user("不断刷新"),
            routing = routing,
            approvalHandler = FlowApprovalHandler(),
            deviceGateway = gateway,
        ).toList()

        val forcedCapture = gateway.captureCalls.filter { it.forceVisual }
        assertEquals(1, forcedCapture.size)
        assertTrue(forcedCapture.single().includeVisual)
        assertEquals("run-stuck", forcedCapture.single().runId)
        assertEquals(6, gateway.clickNodeCalls.size)

        val requestAfterUpgrade = llm.capturedRequests[3]
        assertTrue(requestAfterUpgrade.requiresVision)
        assertTrue(requestAfterUpgrade.preferVision)
        assertTrue(
            requestAfterUpgrade.messages.any { message ->
                message.parts.any { part -> part is ContentPart.Image }
            },
        )
        assertTrue(
            requestAfterUpgrade.messages.any { message ->
                message.textContent.contains("Set-of-Mark")
            },
        )
        assertEquals("mock-vision", llm.resolvedModelIds[3])
        assertEquals("mock-planner", llm.resolvedModelIds[0])

        val requestAfterRecoveryHint = llm.capturedRequests[6]
        val recoveryText = requestAfterRecoveryHint.messages.last().textContent
        assertTrue(recoveryText.contains("连续 3 次操作"))
        assertTrue(recoveryText.contains("device.navigate"))
        assertTrue(recoveryText.contains("device.request_human_takeover"))

        val finished = events.filterIsInstance<AgentRunEvent.RunFinished>().single()
        assertEquals(AgentState.COMPLETED, finished.run.status)
    }

    @Test
    fun stuckDetectorEscalatesAndResetsOnNewSignature() {
        val detector = StuckDetector(threshold = 3)
        assertEquals(StuckEscalation.NONE, detector.recordPostActionSignature("sig-a", alreadyVisual = false))
        assertEquals(StuckEscalation.NONE, detector.recordPostActionSignature("sig-a", alreadyVisual = false))
        assertEquals(StuckEscalation.UPGRADE_TO_SOM, detector.recordPostActionSignature("sig-a", alreadyVisual = false))
        assertEquals(StuckEscalation.NONE, detector.recordPostActionSignature("sig-a", alreadyVisual = true))
        assertEquals(StuckEscalation.NONE, detector.recordPostActionSignature("sig-a", alreadyVisual = true))
        assertEquals(
            StuckEscalation.INJECT_RECOVERY_HINT,
            detector.recordPostActionSignature("sig-a", alreadyVisual = true),
        )

        assertEquals(StuckEscalation.NONE, detector.recordPostActionSignature("sig-b", alreadyVisual = false))
        assertEquals(StuckEscalation.NONE, detector.recordPostActionSignature("sig-b", alreadyVisual = false))
        assertEquals(StuckEscalation.UPGRADE_TO_SOM, detector.recordPostActionSignature("sig-b", alreadyVisual = false))

        val alreadyVisualDetector = StuckDetector(threshold = 3)
        assertEquals(StuckEscalation.NONE, alreadyVisualDetector.recordPostActionSignature("sig-v", alreadyVisual = true))
        assertEquals(StuckEscalation.NONE, alreadyVisualDetector.recordPostActionSignature("sig-v", alreadyVisual = true))
        assertEquals(
            StuckEscalation.INJECT_RECOVERY_HINT,
            alreadyVisualDetector.recordPostActionSignature("sig-v", alreadyVisual = true),
        )

        detector.reset()
        assertEquals(StuckEscalation.NONE, detector.recordPostActionSignature("sig-b", alreadyVisual = false))
        assertEquals(StuckEscalation.NONE, detector.recordPostActionSignature("sig-b", alreadyVisual = false))
        assertEquals(StuckEscalation.UPGRADE_TO_SOM, detector.recordPostActionSignature("sig-b", alreadyVisual = false))
    }

    @Test
    fun contextImageTrimmerRetainsRecentScreenshotsAndReplacesOldOnes() {
        val first = LlmMessage.user(
            "screenshot 1",
            listOf(ContentPart.Image("image/jpeg", "aaaa")),
        )
        val second = LlmMessage.user(
            "screenshot 2",
            listOf(ContentPart.Image("image/jpeg", "bbbb")),
        )
        val third = LlmMessage.user(
            "screenshot 3",
            listOf(ContentPart.Image("image/jpeg", "cccc")),
        )
        val messages = listOf(
            LlmMessage.system("sys"),
            first,
            LlmMessage.user("plain"),
            second,
            third,
        )

        val trimmed = ContextImageTrimmer.trimImages(messages, maxRetainedImageMessages = 2)
        assertEquals(messages.size, trimmed.size)
        assertFalse(trimmed[1].hasImages)
        assertTrue(trimmed[1].parts.any { part ->
            part is ContentPart.Text && part.text == ContextImageTrimmer.OMITTED_PLACEHOLDER
        })
        assertTrue(trimmed[1].textContent.contains("screenshot 1"))
        assertTrue(trimmed[3].hasImages)
        assertTrue(trimmed[4].hasImages)
        assertEquals(
            "bbbb",
            trimmed[3].parts.filterIsInstance<ContentPart.Image>().single().base64Data,
        )
        assertEquals(
            "cccc",
            trimmed[4].parts.filterIsInstance<ContentPart.Image>().single().base64Data,
        )

        val allTrimmed = ContextImageTrimmer.trimImages(messages, maxRetainedImageMessages = 0)
        assertTrue(allTrimmed.none { it.hasImages })
        assertTrue(allTrimmed[1].textContent.contains(ContextImageTrimmer.OMITTED_PLACEHOLDER))

        val multiImage = LlmMessage.user(
            "multi",
            listOf(
                ContentPart.Image("image/jpeg", "1"),
                ContentPart.Image("image/jpeg", "2"),
            ),
        )
        val trimmedMulti = ContextImageTrimmer.trimImages(listOf(multiImage), maxRetainedImageMessages = 0)
        assertFalse(trimmedMulti.single().hasImages)
        assertEquals(3, trimmedMulti.single().parts.size)
        assertEquals(
            2,
            trimmedMulti.single().parts.count {
                it is ContentPart.Text && it.text == ContextImageTrimmer.OMITTED_PLACEHOLDER
            },
        )
    }

    @Test
    fun humanTakeoverCancelInvokesOnCancelledCallback() = runTest {
        val secureScreen = screen(isSecureScreen = true, compactTreeText = "[FLAG_SECURE]")
        val gateway = FakeDeviceAutomationGateway(secureScreen)
        val registry = ToolRegistry()
        registry.registerAll(DeviceToolFactory.createAll(gateway))
        val llm = ScriptedLlmGateway(
            ArrayDeque(
                listOf(
                    LlmResponse(
                        text = "获取屏幕",
                        toolCalls = listOf(ToolCall("c1", DeviceToolNames.GET_SCREEN, buildJsonObject {})),
                    ),
                ),
            ),
        )
        val takeoverHandler = FlowHumanTakeoverHandler()
        val orchestrator = AgentOrchestrator(llm, registry)
        var cancelledRun: com.mobileagent.core.model.ExecutionRun? = null
        val collected = mutableListOf<AgentRunEvent>()
        val job = launch {
            orchestrator.run(
                runId = "run-cancel-takeover",
                sessionId = "sess-1",
                history = emptyList(),
                userMessage = LlmMessage.user("查看安全页面"),
                routing = routing,
                approvalHandler = FlowApprovalHandler(),
                takeoverHandler = takeoverHandler,
                deviceGateway = gateway,
                onCancelled = { cancelledRun = it },
            ).collect { collected.add(it) }
        }
        withTimeout(5_000) {
            takeoverHandler.pendingRequest.filterNotNull().first()
        }
        takeoverHandler.submitCancel()
        job.join()

        assertTrue(cancelledRun?.status == AgentState.CANCELLED)
        assertTrue(cancelledRun?.errorMessage.orEmpty().contains("取消"))
        assertTrue(collected.none { it is AgentRunEvent.RunFinished })
    }

    @Test
    fun pauseControllerPausesRunUntilResumedAndThenCompletes() = runTest {
        val llm = ScriptedLlmGateway(
            ArrayDeque(
                listOf(
                    LlmResponse(
                        text = "暂停后继续完成",
                        toolCalls = emptyList(),
                        usage = TokenUsage(20, 6),
                    ),
                ),
            ),
        )
        val orchestrator = AgentOrchestrator(llm, ToolRegistry())
        val pauseController = RunPauseController()
        pauseController.pause()
        assertTrue(pauseController.isPaused.value)

        val collected = mutableListOf<AgentRunEvent>()
        val job = launch {
            orchestrator.run(
                runId = "run-paused",
                sessionId = "sess-1",
                history = emptyList(),
                userMessage = LlmMessage.user("测试暂停"),
                routing = routing,
                approvalHandler = FlowApprovalHandler(),
                pauseController = pauseController,
            ).collect { collected.add(it) }
        }

        delay(50)
        assertTrue(
            collected.any {
                it is AgentRunEvent.StateChanged && it.state == AgentState.PAUSED
            },
        )
        assertTrue(collected.none { it is AgentRunEvent.RunFinished })
        assertTrue(llm.capturedRequests.isEmpty())

        pauseController.resume()
        job.join()
        assertFalse(pauseController.isPaused.value)
        assertTrue(
            collected.any {
                it is AgentRunEvent.StateChanged &&
                    it.state == AgentState.PLANNING &&
                    it.statusMessage.contains("任务已恢复")
            },
        )
        val finished = collected.filterIsInstance<AgentRunEvent.RunFinished>().single()
        assertEquals(AgentState.COMPLETED, finished.run.status)
        assertEquals("暂停后继续完成", finished.finalAnswer)

        assertTrue(pauseController.toggle())
        assertTrue(pauseController.isPaused.value)
        assertFalse(pauseController.toggle())
        pauseController.pause()
        pauseController.reset()
        assertFalse(pauseController.isPaused.value)
    }

    @Test
    fun multiToolCallTurnEmitsSkippedResultsForRemainingCallsAfterTakeoverResume() = runTest {
        val initialScreen = screen(
            packageName = "com.bank.app",
            appName = "银行",
            signature = "sig-multi-1",
            compactTreeText = "[1] btn \"确认\"",
            compactNodes = listOf(compactNode(1, "确认")),
        )
        val freshScreen = screen(
            packageName = "com.bank.app",
            appName = "银行",
            signature = "sig-multi-2",
            compactTreeText = "[1] text \"验证完成\"",
            compactNodes = listOf(compactNode(1, "验证完成", isClickable = false)),
        )
        val gateway = FakeDeviceAutomationGateway(initialScreen)
        gateway.captureQueue.add(freshScreen)
        val registry = ToolRegistry()
        registry.registerAll(DeviceToolFactory.createAll(gateway))

        val llm = ScriptedLlmGateway(
            ArrayDeque(
                listOf(
                    LlmResponse(
                        text = "先请求接管，再点击节点",
                        toolCalls = listOf(
                            ToolCall(
                                "c-takeover",
                                DeviceToolNames.REQUEST_HUMAN_TAKEOVER,
                                buildJsonObject { put("reason", "请完成人脸验证") },
                            ),
                            ToolCall(
                                "c-after",
                                DeviceToolNames.CLICK_NODE,
                                buildJsonObject { put("node_id", 1) },
                            ),
                        ),
                    ),
                    LlmResponse(text = "验证已完成", toolCalls = emptyList()),
                ),
            ),
        )

        val takeoverHandler = FlowHumanTakeoverHandler()
        val orchestrator = AgentOrchestrator(llm, registry)
        val events = mutableListOf<AgentRunEvent>()
        val job = launch {
            orchestrator.run(
                runId = "run-multi-takeover",
                sessionId = "sess-1",
                history = emptyList(),
                userMessage = LlmMessage.user("完成验证并继续"),
                routing = routing,
                approvalHandler = FlowApprovalHandler(),
                takeoverHandler = takeoverHandler,
                deviceGateway = gateway,
            ).collect { events.add(it) }
        }

        withTimeout(5_000) {
            takeoverHandler.pendingRequest.filterNotNull().first()
        }
        takeoverHandler.submitResume("已完成")
        job.join()

        // Second tool call must not execute against stale screen, yet must receive a skipped tool_result
        assertTrue(gateway.clickNodeCalls.isEmpty())
        val turn2ToolMessages = llm.capturedRequests[1].messages.filter { it.role == MessageRole.TOOL }
        assertEquals(listOf("c-takeover", "c-after"), turn2ToolMessages.map { it.toolCallId })
        assertTrue(turn2ToolMessages[0].textContent.contains("resumed_after_human_takeover"))
        assertTrue(turn2ToolMessages[1].textContent.contains("skipped_after_human_takeover"))
        assertEquals(
            AgentState.COMPLETED,
            events.filterIsInstance<AgentRunEvent.RunFinished>().single().run.status,
        )
    }

    @Test
    fun multiToolCallTurnDefersSomUserMessageUntilAfterAllToolResultsAndAcceptsFloatInts() = runTest {
        val somScreen = screen(
            packageName = "mark.via",
            appName = "Via",
            signature = "sig-via-som",
            compactTreeText = "[1] btn \"搜索\"",
            compactNodes = listOf(compactNode(1, "搜索")),
            somBase64 = FAKE_SOM_BASE64,
        )
        val gateway = FakeDeviceAutomationGateway(somScreen)
        val registry = ToolRegistry()
        registry.registerAll(DeviceToolFactory.createAll(gateway))

        val llm = ScriptedLlmGateway(
            ArrayDeque(
                listOf(
                    LlmResponse(
                        text = "同时截屏并点击坐标",
                        toolCalls = listOf(
                            ToolCall("c1", DeviceToolNames.GET_SCREEN, buildJsonObject { put("include_visual", true) }),
                            ToolCall(
                                "c2",
                                DeviceToolNames.CLICK_POINT,
                                buildJsonObject {
                                    put("x", 500.0)
                                    put("y", 300.0)
                                },
                            ),
                        ),
                    ),
                    LlmResponse(text = "完成", toolCalls = emptyList()),
                ),
            ),
        )

        val orchestrator = AgentOrchestrator(llm, registry)
        val events = orchestrator.run(
            runId = "run-multi-som",
            sessionId = "sess-1",
            history = emptyList(),
            userMessage = LlmMessage.user("执行多工具测试"),
            routing = routing,
            approvalHandler = FlowApprovalHandler(),
            deviceGateway = gateway,
        ).toList()

        assertEquals(listOf(500 to 300), gateway.clickPointCalls)
        val turn2Messages = llm.capturedRequests[1].messages
        val assistantIdx = turn2Messages.indexOfLast { it.role == MessageRole.ASSISTANT }
        assertTrue(assistantIdx >= 0)
        // Both TOOL results must immediately follow the ASSISTANT message before any USER SoM message.
        assertEquals(MessageRole.TOOL, turn2Messages[assistantIdx + 1].role)
        assertEquals("c1", turn2Messages[assistantIdx + 1].toolCallId)
        assertEquals(MessageRole.TOOL, turn2Messages[assistantIdx + 2].role)
        assertEquals("c2", turn2Messages[assistantIdx + 2].toolCallId)
        assertEquals(MessageRole.USER, turn2Messages[assistantIdx + 3].role)
        assertTrue(turn2Messages[assistantIdx + 3].hasImages)
        assertEquals(
            AgentState.COMPLETED,
            events.filterIsInstance<AgentRunEvent.RunFinished>().single().run.status,
        )
    }

    @Test
    fun listAppsDoesNotInheritStaleSomScreenshotInTraceSteps() = runTest {
        val somScreen = screen(
            packageName = "com.mobileagent.app",
            signature = "sig-stale",
            somBase64 = FAKE_SOM_BASE64,
        )
        val gateway = FakeDeviceAutomationGateway(somScreen)
        val registry = ToolRegistry()
        registry.registerAll(DeviceToolFactory.createAll(gateway))
        val llm = ScriptedLlmGateway(
            ArrayDeque(
                listOf(
                    LlmResponse(
                        text = "列出应用",
                        toolCalls = listOf(ToolCall("c1", DeviceToolNames.LIST_APPS, buildJsonObject {})),
                    ),
                    LlmResponse(text = "完成", toolCalls = emptyList()),
                ),
            ),
        )
        val events = AgentOrchestrator(llm, registry).run(
            runId = "run-list-apps",
            sessionId = "sess-1",
            history = emptyList(),
            userMessage = LlmMessage.user("查看应用"),
            routing = routing,
            approvalHandler = FlowApprovalHandler(),
            deviceGateway = gateway,
        ).toList()

        val listStep = events.filterIsInstance<AgentRunEvent.StepRecorded>()
            .map { it.step }
            .first { it.toolName == DeviceToolNames.LIST_APPS }
        assertEquals(null, listStep.screenshotPath)
        assertFalse(llm.capturedRequests[1].messages.any { it.hasImages })
    }

    @Test
    fun dualModelRoutingReturnsToPlannerAfterVisualTurnAndStripsImagesForTextOnlyPlanner() = runTest {
        val somScreen = screen(
            packageName = "com.demo.app",
            signature = "sig-som",
            compactTreeText = "[1] btn \"搜索\"",
            compactNodes = listOf(compactNode(1, "搜索")),
            somBase64 = FAKE_SOM_BASE64,
        )
        val plainScreen = screen(
            packageName = "com.demo.app",
            signature = "sig-plain",
            compactTreeText = "[1] text \"结果\"",
            compactNodes = listOf(compactNode(1, "结果", isClickable = false)),
            somBase64 = null,
        )
        val gateway = FakeDeviceAutomationGateway(somScreen)
        val registry = ToolRegistry().apply { registerAll(DeviceToolFactory.createAll(gateway)) }
        val llm = ScriptedLlmGateway(
            ArrayDeque(
                listOf(
                    LlmResponse(
                        text = "看图",
                        toolCalls = listOf(
                            ToolCall("c1", DeviceToolNames.GET_SCREEN, buildJsonObject { put("include_visual", true) }),
                        ),
                    ),
                    LlmResponse(
                        text = "点击",
                        toolCalls = listOf(
                            ToolCall("c2", DeviceToolNames.CLICK_NODE, buildJsonObject { put("node_id", 1) }),
                        ),
                    ),
                    LlmResponse(text = "完成", toolCalls = emptyList()),
                ),
            ),
        )
        val orchestrator = AgentOrchestrator(llm, registry)
        orchestrator.run(
            runId = "run-dual-return",
            sessionId = "sess-1",
            history = emptyList(),
            userMessage = LlmMessage.user("看图并总结"),
            routing = routing,
            approvalHandler = FlowApprovalHandler(),
            deviceGateway = gateway,
        ).collect { event ->
            if (event is AgentRunEvent.StepRecorded && event.step.toolName == DeviceToolNames.GET_SCREEN) {
                gateway.currentScreen = plainScreen
            }
        }

        // Turn 0: text -> planner; Turn 1: fresh SoM image -> vision; Turn 2: no new image -> returns to planner!
        assertEquals(listOf("mock-planner", "mock-vision", "mock-planner"), llm.resolvedModelIds)
        assertTrue(llm.capturedRequests[1].messages.any { it.hasImages })
        assertFalse(llm.capturedRequests[2].messages.any { it.hasImages })

        // Text-only planner without dedicated vision must strip images so provider never sends image_url.
        val textOnlyGateway = FakeDeviceAutomationGateway(somScreen)
        val textOnlyRegistry = ToolRegistry().apply { registerAll(DeviceToolFactory.createAll(textOnlyGateway)) }
        val textOnlyLlm = ScriptedLlmGateway(
            ArrayDeque(
                listOf(
                    LlmResponse(
                        text = "看图",
                        toolCalls = listOf(
                            ToolCall("c1", DeviceToolNames.GET_SCREEN, buildJsonObject { put("include_visual", true) }),
                        ),
                    ),
                    LlmResponse(text = "完成", toolCalls = emptyList()),
                ),
            ),
        )
        AgentOrchestrator(textOnlyLlm, textOnlyRegistry).run(
            runId = "run-text-only",
            sessionId = "sess-1",
            history = emptyList(),
            userMessage = LlmMessage.user("看图"),
            routing = ModelRoutingConfig(planner = plannerConfig, vision = null),
            approvalHandler = FlowApprovalHandler(),
            deviceGateway = textOnlyGateway,
        ).toList()
        assertFalse(textOnlyLlm.capturedRequests[1].messages.any { it.hasImages })
    }

    @Test
    fun deviceToolsValidateNaNWaitAndMissingLongPressOrSwipeArgs() = runTest {
        val gateway = FakeDeviceAutomationGateway(screen())
        val tools = DeviceToolFactory.createAll(gateway).associateBy { it.definition.name }

        val nanWait = tools.getValue(DeviceToolNames.WAIT)
            .execute("w1", buildJsonObject { put("seconds", "NaN") })
        assertTrue(nanWait.isError)
        assertTrue(gateway.waitCalls.isEmpty())

        val emptyLongPress = tools.getValue(DeviceToolNames.LONG_PRESS)
            .execute("lp1", buildJsonObject {})
        assertTrue(emptyLongPress.isError)
        assertTrue(gateway.longPressCalls.isEmpty())

        val halfCoordsLongPress = tools.getValue(DeviceToolNames.LONG_PRESS)
            .execute("lp2", buildJsonObject { put("x", 100) })
        assertTrue(halfCoordsLongPress.isError)

        val emptySwipe = tools.getValue(DeviceToolNames.SWIPE)
            .execute("sw1", buildJsonObject {})
        assertTrue(emptySwipe.isError)
        assertTrue(gateway.swipeCalls.isEmpty())

        val partialSwipe = tools.getValue(DeviceToolNames.SWIPE)
            .execute("sw2", buildJsonObject { put("start_x", 100); put("start_y", 200) })
        assertTrue(partialSwipe.isError)
    }
}
