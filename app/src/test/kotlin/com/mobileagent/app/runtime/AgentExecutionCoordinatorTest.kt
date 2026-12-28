package com.mobileagent.app.runtime

import com.mobileagent.app.ui.mcp.DummyDeviceController
import com.mobileagent.app.ui.mcp.DummyDeviceGateway
import com.mobileagent.app.ui.mcp.FakeMcpClient
import com.mobileagent.app.ui.mcp.FakeMcpServerDao
import com.mobileagent.app.ui.mcp.FakeMcpToolDao
import com.mobileagent.app.ui.models.FakeTestContext
import com.mobileagent.app.ui.models.InMemorySecretStore
import com.mobileagent.automation.ActionResult
import com.mobileagent.automation.ControllerBackend
import com.mobileagent.automation.DeviceControllerRouter
import com.mobileagent.automation.ScreenshotResult
import com.mobileagent.automation.SystemKey
import com.mobileagent.automation.VirtualDisplayAllocation
import com.mobileagent.automation.VirtualDisplayCapableController
import com.mobileagent.automation.VirtualDisplayCreateResult
import com.mobileagent.core.agent.AgentOrchestrator
import com.mobileagent.core.agent.FlowApprovalHandler
import com.mobileagent.core.agent.FlowHumanTakeoverHandler
import com.mobileagent.core.agent.MacroReplayEngine
import com.mobileagent.core.agent.RunPauseController
import com.mobileagent.core.agent.ToolRegistry
import com.mobileagent.core.data.local.ExecutionRunDao
import com.mobileagent.core.data.local.ExecutionRunEntity
import com.mobileagent.core.data.local.ExecutionStepDao
import com.mobileagent.core.data.local.ExecutionStepEntity
import com.mobileagent.core.data.local.MemoryEntryDao
import com.mobileagent.core.data.local.MemoryEntryEntity
import com.mobileagent.core.data.local.MessageDao
import com.mobileagent.core.data.local.MessageEntity
import com.mobileagent.core.data.local.ModelProfileDao
import com.mobileagent.core.data.local.ModelProfileEntity
import com.mobileagent.core.data.local.SessionDao
import com.mobileagent.core.data.local.SessionEntity
import com.mobileagent.core.data.local.SkillDao
import com.mobileagent.core.data.local.SkillEntity
import com.mobileagent.core.data.repository.ChatRepository
import com.mobileagent.core.data.repository.McpConfigRepository
import com.mobileagent.core.data.repository.MemoryRepository
import com.mobileagent.core.data.repository.ModelProfileRepository
import com.mobileagent.core.data.repository.OverlayPreferencesRepository
import com.mobileagent.core.data.repository.PhoneMcpServerRepository
import com.mobileagent.core.data.repository.SkillRepository
import com.mobileagent.core.llm.LlmGateway
import com.mobileagent.core.model.AgentState
import com.mobileagent.core.model.ConnectionTestResult
import com.mobileagent.core.model.ExecutionDisplayMode
import com.mobileagent.core.model.ForegroundAppInfo
import com.mobileagent.core.model.InstalledAppInfo
import com.mobileagent.core.model.LlmRequest
import com.mobileagent.core.model.LlmResponse
import com.mobileagent.core.model.LlmStreamEvent
import com.mobileagent.core.model.ModelProfile
import com.mobileagent.core.model.ModelRoutingConfig
import com.mobileagent.core.model.ProviderType
import com.mobileagent.core.model.RawUiNode
import com.mobileagent.core.model.ResolvedModelConfig
import com.mobileagent.core.safety.SafetyGuard
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class AgentExecutionCoordinatorTest {

    @Test
    fun `startRun rejects blank input and concurrent runs, finalizes ExecutionRun on uncaught exception`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val runDao = InMemoryExecutionRunDao()
        val sessionDao = InMemorySessionDao()
        val messageDao = InMemoryMessageDao()
        val stepDao = InMemoryExecutionStepDao()
        val profileDao = InMemoryProfileDao(
            initial = listOf(
                ModelProfileEntity(
                    id = "planner-1",
                    name = "Planner",
                    providerType = ProviderType.OPENAI_COMPATIBLE.name,
                    baseUrl = "https://api.example.com/v1",
                    modelId = "gpt-4o",
                    supportsVision = true,
                    maxContextTokens = 128_000,
                    temperature = null,
                    isDefaultPlanner = true,
                    isDefaultVision = false,
                    createdAt = 1L,
                    updatedAt = 1L,
                ),
            ),
        )
        val secretStore = InMemorySecretStore()
        val fakeContext = FakeTestContext()
        val overlayPrefs = OverlayPreferencesRepository(fakeContext)
        val chatRepo = ChatRepository(sessionDao, messageDao, runDao, stepDao)
        val modelRepo = ModelProfileRepository(profileDao, secretStore)
        val memoryRepo = MemoryRepository(InMemoryMemoryDao())
        val skillRepo = SkillRepository(InMemorySkillDao())
        val mcpRepo = McpConfigRepository(FakeMcpServerDao(), FakeMcpToolDao(), secretStore)
        val toolRegistry = ToolRegistry()
        val mcpRuntime = McpRuntimeManager(FakeMcpClient(), mcpRepo, secretStore, toolRegistry)

        val throwingGateway = object : LlmGateway {
            override fun resolveTargetModel(routing: ModelRoutingConfig, request: LlmRequest): ResolvedModelConfig =
                routing.planner

            override suspend fun complete(routing: ModelRoutingConfig, request: LlmRequest): LlmResponse {
                throw IllegalStateException("unexpected upstream crash")
            }

            override fun stream(routing: ModelRoutingConfig, request: LlmRequest): Flow<LlmStreamEvent> = flow {
                throw IllegalStateException("unexpected stream crash")
            }

            override suspend fun testConnection(
                profile: ModelProfile,
                apiKey: String,
                customHeaders: Map<String, String>,
            ): ConnectionTestResult = ConnectionTestResult(false, 0L, "fail")
        }

        val safetyGuard = SafetyGuard()
        val orchestrator = AgentOrchestrator(throwingGateway, toolRegistry, safetyGuard)
        val macroEngine = MacroReplayEngine(orchestrator, toolRegistry, safetyGuard)
        val dummyController = DummyDeviceController()
        val router = DeviceControllerRouter(dummyController, dummyController)
        val gateway = DummyDeviceGateway()
        val approvalHandler = FlowApprovalHandler()
        val phoneManager = PhoneMcpServerManager(
            context = fakeContext,
            repository = PhoneMcpServerRepository(fakeContext, secretStore),
            deviceGateway = gateway,
            deviceRouter = router,
            safetyGuard = safetyGuard,
            approvalHandler = approvalHandler,
        )

        var startedCount = 0
        var finishedCount = 0
        val finishedSignal = CompletableDeferred<Unit>()
        val serviceBridge = object : AgentServiceLifecycleBridge {
            override fun onRunStarted() {
                startedCount++
            }

            override fun onRunFinished() {
                finishedCount++
                finishedSignal.complete(Unit)
            }
        }

        val coordinator = AgentExecutionCoordinator(
            serviceBridge = serviceBridge,
            chatRepository = chatRepo,
            modelProfileRepository = modelRepo,
            memoryRepository = memoryRepo,
            skillRepository = skillRepo,
            mcpRuntimeManager = mcpRuntime,
            orchestrator = orchestrator,
            macroReplayEngine = macroEngine,
            approvalHandler = approvalHandler,
            takeoverHandler = FlowHumanTakeoverHandler(),
            pauseController = RunPauseController(),
            toolRegistry = toolRegistry,
            deviceGateway = gateway,
            deviceRouter = router,
            overlayPreferencesRepository = overlayPrefs,
            phoneMcpServerManager = phoneManager,
            executionDispatcher = dispatcher,
        )

        assertFalse("Blank input must be rejected", coordinator.startRun(null, "   "))

        val accepted = coordinator.startRun(null, "帮我查一下天气")
        assertTrue(accepted)
        assertFalse("Concurrent run must be rejected", coordinator.startRun(null, "另一个任务"))

        advanceUntilIdle()
        awaitRealSignal(finishedSignal) { advanceUntilIdle() }
        advanceUntilIdle()

        assertFalse(coordinator.runtimeState.value.isRunning)
        assertEquals(AgentState.FAILED, coordinator.runtimeState.value.agentState)
        assertEquals(1, startedCount)
        assertEquals(1, finishedCount)

        val persistedRun = runDao.allRuns().singleOrNull()
        assertNotNull("ExecutionRun must be persisted", persistedRun)
        assertEquals(AgentState.FAILED.name, persistedRun!!.status)
        assertNotNull("finishedAt must be populated so trace duration does not tick forever", persistedRun.finishedAt)
        assertFalse("errorMessage must be recorded on FAILED run", persistedRun.errorMessage.isNullOrBlank())
    }

    @Test
    fun `streaming text deltas stay isolated from AgentRuntimeState`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val runDao = InMemoryExecutionRunDao()
        val sessionDao = InMemorySessionDao()
        val messageDao = InMemoryMessageDao()
        val stepDao = InMemoryExecutionStepDao()
        val profileDao = InMemoryProfileDao(
            initial = listOf(
                ModelProfileEntity(
                    id = "planner-1",
                    name = "Planner",
                    providerType = ProviderType.OPENAI_COMPATIBLE.name,
                    baseUrl = "https://api.example.com/v1",
                    modelId = "gpt-4o",
                    supportsVision = true,
                    maxContextTokens = 128_000,
                    temperature = null,
                    isDefaultPlanner = true,
                    isDefaultVision = false,
                    createdAt = 1L,
                    updatedAt = 1L,
                ),
            ),
        )
        val secretStore = InMemorySecretStore()
        val fakeContext = FakeTestContext()
        val streamingGateway = object : LlmGateway {
            override fun resolveTargetModel(routing: ModelRoutingConfig, request: LlmRequest): ResolvedModelConfig =
                routing.planner

            override suspend fun complete(routing: ModelRoutingConfig, request: LlmRequest): LlmResponse =
                LlmResponse(text = "hello world")

            override fun stream(routing: ModelRoutingConfig, request: LlmRequest): Flow<LlmStreamEvent> = flow {
                emit(LlmStreamEvent.TextDelta("hello "))
                emit(LlmStreamEvent.TextDelta("world"))
                emit(LlmStreamEvent.Completed(LlmResponse(text = "hello world")))
            }

            override suspend fun testConnection(
                profile: ModelProfile,
                apiKey: String,
                customHeaders: Map<String, String>,
            ): ConnectionTestResult = ConnectionTestResult(true, 5L, "ok")
        }

        val safetyGuard = SafetyGuard()
        val toolRegistry = ToolRegistry()
        val orchestrator = AgentOrchestrator(streamingGateway, toolRegistry, safetyGuard)
        val macroEngine = MacroReplayEngine(orchestrator, toolRegistry, safetyGuard)
        val dummyController = DummyDeviceController()
        val router = DeviceControllerRouter(dummyController, dummyController)
        val gateway = DummyDeviceGateway()
        val approvalHandler = FlowApprovalHandler()
        val mcpRepo = McpConfigRepository(FakeMcpServerDao(), FakeMcpToolDao(), secretStore)
        val finishedSignal = CompletableDeferred<Unit>()
        val coordinator = AgentExecutionCoordinator(
            serviceBridge = object : AgentServiceLifecycleBridge {
                override fun onRunStarted() = Unit
                override fun onRunFinished() {
                    finishedSignal.complete(Unit)
                }
            },
            chatRepository = ChatRepository(sessionDao, messageDao, runDao, stepDao),
            modelProfileRepository = ModelProfileRepository(profileDao, secretStore),
            memoryRepository = MemoryRepository(InMemoryMemoryDao()),
            skillRepository = SkillRepository(InMemorySkillDao()),
            mcpRuntimeManager = McpRuntimeManager(FakeMcpClient(), mcpRepo, secretStore, toolRegistry),
            orchestrator = orchestrator,
            macroReplayEngine = macroEngine,
            approvalHandler = approvalHandler,
            takeoverHandler = FlowHumanTakeoverHandler(),
            pauseController = RunPauseController(),
            toolRegistry = toolRegistry,
            deviceGateway = gateway,
            deviceRouter = router,
            overlayPreferencesRepository = OverlayPreferencesRepository(fakeContext),
            phoneMcpServerManager = PhoneMcpServerManager(
                context = fakeContext,
                repository = PhoneMcpServerRepository(fakeContext, secretStore),
                deviceGateway = gateway,
                deviceRouter = router,
                safetyGuard = safetyGuard,
                approvalHandler = approvalHandler,
            ),
            executionDispatcher = dispatcher,
        )

        assertTrue(coordinator.startRun(null, "你好"))
        advanceUntilIdle()
        awaitRealSignal(finishedSignal) { advanceUntilIdle() }
        advanceUntilIdle()

        assertEquals(AgentState.COMPLETED, coordinator.runtimeState.value.agentState)
        assertEquals("", coordinator.streamingText.value)
        val persistedRun = runDao.allRuns().singleOrNull()
        assertNotNull(persistedRun)
        assertEquals(AgentState.COMPLETED.name, persistedRun!!.status)
    }

    @Test
    fun `cancelled run cleanup does not release a newer active run's VirtualDisplay`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val runDao = InMemoryExecutionRunDao()
        val sessionDao = InMemorySessionDao()
        val run1CancelPersistStarted = CompletableDeferred<Unit>()
        val allowRun1CancelPersistToFinish = CompletableDeferred<Unit>()
        val run1EnteredStream = CompletableDeferred<Unit>()
        val run2EnteredStream = CompletableDeferred<Unit>()
        val allowRun2ToFinish = CompletableDeferred<Unit>()
        val run2Finished = CompletableDeferred<Unit>()

        val messageDao = object : InMemoryMessageDao() {
            override suspend fun upsert(entity: MessageEntity) {
                super.upsert(entity)
                if (entity.role == "ASSISTANT" && !run1CancelPersistStarted.isCompleted) {
                    run1CancelPersistStarted.complete(Unit)
                    allowRun1CancelPersistToFinish.await()
                }
            }
        }
        val stepDao = InMemoryExecutionStepDao()
        val profileDao = InMemoryProfileDao(
            initial = listOf(
                ModelProfileEntity(
                    id = "planner-1",
                    name = "Planner",
                    providerType = ProviderType.OPENAI_COMPATIBLE.name,
                    baseUrl = "https://api.example.com/v1",
                    modelId = "gpt-4o",
                    supportsVision = true,
                    maxContextTokens = 128_000,
                    temperature = null,
                    isDefaultPlanner = true,
                    isDefaultVision = false,
                    createdAt = 1L,
                    updatedAt = 1L,
                ),
            ),
        )
        val secretStore = InMemorySecretStore()
        val fakeContext = FakeTestContext()
        val overlayPrefs = OverlayPreferencesRepository(fakeContext).apply {
            setExecutionDisplayMode(ExecutionDisplayMode.VIRTUAL_DISPLAY)
        }
        val vdController = CountingVirtualDisplayController()
        val router = DeviceControllerRouter(DummyDeviceController(), vdController)
        val streamCalls = AtomicInteger(0)
        val controlledGateway = object : LlmGateway {
            override fun resolveTargetModel(routing: ModelRoutingConfig, request: LlmRequest): ResolvedModelConfig =
                routing.planner

            override suspend fun complete(routing: ModelRoutingConfig, request: LlmRequest): LlmResponse =
                LlmResponse(text = "ok")

            override fun stream(routing: ModelRoutingConfig, request: LlmRequest): Flow<LlmStreamEvent> = flow {
                val callNum = streamCalls.incrementAndGet()
                if (callNum == 1) {
                    run1EnteredStream.complete(Unit)
                    awaitCancellation()
                } else {
                    run2EnteredStream.complete(Unit)
                    allowRun2ToFinish.await()
                    emit(LlmStreamEvent.Completed(LlmResponse(text = "run2 done")))
                }
            }

            override suspend fun testConnection(
                profile: ModelProfile,
                apiKey: String,
                customHeaders: Map<String, String>,
            ): ConnectionTestResult = ConnectionTestResult(true, 5L, "ok")
        }

        val safetyGuard = SafetyGuard()
        val toolRegistry = ToolRegistry()
        val orchestrator = AgentOrchestrator(controlledGateway, toolRegistry, safetyGuard)
        val macroEngine = MacroReplayEngine(orchestrator, toolRegistry, safetyGuard)
        val gateway = DummyDeviceGateway()
        val approvalHandler = FlowApprovalHandler()
        val mcpRepo = McpConfigRepository(FakeMcpServerDao(), FakeMcpToolDao(), secretStore)
        val phoneManager = PhoneMcpServerManager(
            context = fakeContext,
            repository = PhoneMcpServerRepository(fakeContext, secretStore),
            deviceGateway = gateway,
            deviceRouter = router,
            safetyGuard = safetyGuard,
            approvalHandler = approvalHandler,
        )

        val coordinator = AgentExecutionCoordinator(
            serviceBridge = object : AgentServiceLifecycleBridge {
                override fun onRunStarted() = Unit
                override fun onRunFinished() {
                    if (streamCalls.get() >= 2) {
                        run2Finished.complete(Unit)
                    }
                }
            },
            chatRepository = ChatRepository(sessionDao, messageDao, runDao, stepDao),
            modelProfileRepository = ModelProfileRepository(profileDao, secretStore),
            memoryRepository = MemoryRepository(InMemoryMemoryDao()),
            skillRepository = SkillRepository(InMemorySkillDao()),
            mcpRuntimeManager = McpRuntimeManager(FakeMcpClient(), mcpRepo, secretStore, toolRegistry),
            orchestrator = orchestrator,
            macroReplayEngine = macroEngine,
            approvalHandler = approvalHandler,
            takeoverHandler = FlowHumanTakeoverHandler(),
            pauseController = RunPauseController(),
            toolRegistry = toolRegistry,
            deviceGateway = gateway,
            deviceRouter = router,
            overlayPreferencesRepository = overlayPrefs,
            phoneMcpServerManager = phoneManager,
            executionDispatcher = dispatcher,
        )

        // Start Run 1 on VirtualDisplay, then emergency-stop it while it's streaming.
        assertTrue(coordinator.startRun(null, "run 1"))
        testScheduler.runCurrent()
        withTimeout(5_000L) { run1EnteredStream.await() }
        assertTrue(router.displaySessionState.value.isVirtualDisplayActive)

        coordinator.emergencyStop(notifyService = false)
        testScheduler.runCurrent()
        withTimeout(5_000L) { run1CancelPersistStarted.await() }

        // Start Run 2 immediately before Run 1's catch/finally completes.
        assertTrue(coordinator.startRun(null, "run 2"))
        testScheduler.runCurrent()
        withTimeout(5_000L) { run2EnteredStream.await() }

        // Let Run 1's catch + finally finish while Run 2 is still running.
        allowRun1CancelPersistToFinish.complete(Unit)
        testScheduler.runCurrent()

        assertEquals(
            "Superseded Run 1 finally must NOT release Run 2's active VirtualDisplay",
            0,
            vdController.releaseCount.get(),
        )
        assertTrue(router.displaySessionState.value.isVirtualDisplayActive)

        // Now let Run 2 finish normally -> VirtualDisplay should be released once.
        allowRun2ToFinish.complete(Unit)
        advanceUntilIdle()
        awaitRealSignal(run2Finished) { advanceUntilIdle() }
        advanceUntilIdle()

        assertEquals(1, vdController.releaseCount.get())
    }

    private suspend fun awaitRealSignal(
        signal: CompletableDeferred<Unit>,
        pump: () -> Unit,
    ) {
        withContext(Dispatchers.Default.limitedParallelism(1)) {
            withTimeout(5_000L) {
                while (!signal.isCompleted) {
                    pump()
                    kotlinx.coroutines.delay(10L)
                }
            }
        }
    }
}

private class CountingVirtualDisplayController : VirtualDisplayCapableController {
    override val backendType: ControllerBackend = ControllerBackend.SHIZUKU
    val releaseCount = AtomicInteger(0)
    @Volatile
    private var activeDisplayId: Int? = null

    override suspend fun isAvailable(): Boolean = true
    override suspend fun getDisplaySize(): Pair<Int, Int> = 720 to 1280
    override suspend fun getForegroundApp(): ForegroundAppInfo? = null
    override suspend fun listInstalledApps(query: String?): List<InstalledAppInfo> = emptyList()
    override suspend fun dumpUiNodes(): List<RawUiNode> = emptyList()
    override suspend fun takeScreenshot(): ScreenshotResult = ScreenshotResult.Error("none")
    override suspend fun click(x: Int, y: Int): ActionResult = ActionResult.Success
    override suspend fun longPress(x: Int, y: Int, durationMs: Long): ActionResult = ActionResult.Success
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult = ActionResult.Success
    override suspend fun inputText(text: String, targetNodeKey: String?, submit: Boolean): ActionResult = ActionResult.Success
    override suspend fun pressKey(key: SystemKey): ActionResult = ActionResult.Success
    override suspend fun openApp(packageName: String): ActionResult = ActionResult.Success
    override suspend fun waitForUiStable(minDelayMs: Long, quietWindowMs: Long, maxTimeoutMs: Long) = Unit

    override suspend fun ensureVirtualDisplay(
        name: String,
        width: Int,
        height: Int,
        densityDpi: Int,
    ): VirtualDisplayCreateResult {
        activeDisplayId = 7
        return VirtualDisplayCreateResult.Created(
            VirtualDisplayAllocation(displayId = 7, width = width, height = height, densityDpi = densityDpi),
        )
    }

    override suspend fun releaseVirtualDisplay(): Boolean {
        releaseCount.incrementAndGet()
        activeDisplayId = null
        return true
    }

    override fun activeVirtualDisplayId(): Int? = activeDisplayId
    override suspend fun setTargetDisplayId(displayId: Int) = Unit
    override suspend fun bringAppToMainDisplay(packageName: String): ActionResult = ActionResult.Success
    override suspend fun captureDisplayPreviewJpeg(displayId: Int): ByteArray? = null
}

private class InMemorySessionDao : SessionDao {
    private val state = MutableStateFlow<List<SessionEntity>>(emptyList())
    override fun observeAll(): Flow<List<SessionEntity>> = state
    override suspend fun getById(id: String): SessionEntity? = state.value.firstOrNull { it.id == id }
    override suspend fun upsert(entity: SessionEntity) {
        state.value = state.value.filterNot { it.id == entity.id } + entity
    }

    override suspend fun updateTitle(id: String, title: String, updatedAt: Long) {
        state.value = state.value.map { if (it.id == id) it.copy(title = title, updatedAt = updatedAt) else it }
    }

    override suspend fun touch(id: String, updatedAt: Long) {
        state.value = state.value.map { if (it.id == id) it.copy(updatedAt = updatedAt) else it }
    }

    override suspend fun deleteById(id: String) {
        state.value = state.value.filterNot { it.id == id }
    }
}

private open class InMemoryMessageDao : MessageDao {
    private val state = MutableStateFlow<List<MessageEntity>>(emptyList())
    override fun observeBySession(sessionId: String): Flow<List<MessageEntity>> =
        state.map { list -> list.filter { it.sessionId == sessionId } }

    override suspend fun getBySession(sessionId: String): List<MessageEntity> =
        state.value.filter { it.sessionId == sessionId }

    override suspend fun upsert(entity: MessageEntity) {
        state.value = state.value.filterNot { it.id == entity.id } + entity
    }

    override suspend fun touchSession(sessionId: String, updatedAt: Long) = Unit

    override suspend fun deleteBySession(sessionId: String) {
        state.value = state.value.filterNot { it.sessionId == sessionId }
    }
}

private class InMemoryExecutionRunDao : ExecutionRunDao {
    private val state = MutableStateFlow<List<ExecutionRunEntity>>(emptyList())
    fun allRuns(): List<ExecutionRunEntity> = state.value
    override fun observeBySession(sessionId: String): Flow<List<ExecutionRunEntity>> =
        state.map { list -> list.filter { it.sessionId == sessionId } }

    override fun observeRecentRuns(limit: Int): Flow<List<ExecutionRunEntity>> =
        state.map { list -> list.sortedByDescending { it.startedAt }.take(limit) }

    override fun observeById(runId: String): Flow<ExecutionRunEntity?> =
        state.map { list -> list.firstOrNull { it.id == runId } }

    override suspend fun getById(runId: String): ExecutionRunEntity? =
        state.value.firstOrNull { it.id == runId }

    override suspend fun upsert(entity: ExecutionRunEntity) {
        state.value = state.value.filterNot { it.id == entity.id } + entity
    }
}

private class InMemoryExecutionStepDao : ExecutionStepDao {
    private val state = MutableStateFlow<List<ExecutionStepEntity>>(emptyList())
    override fun observeByRun(runId: String): Flow<List<ExecutionStepEntity>> =
        state.map { list -> list.filter { it.runId == runId } }

    override suspend fun getByRun(runId: String): List<ExecutionStepEntity> =
        state.value.filter { it.runId == runId }

    override suspend fun upsert(entity: ExecutionStepEntity) {
        state.value = state.value.filterNot { it.id == entity.id } + entity
    }
}

private class InMemoryProfileDao(
    initial: List<ModelProfileEntity> = emptyList(),
) : ModelProfileDao {
    private val state = MutableStateFlow(initial)
    override fun observeAll(): Flow<List<ModelProfileEntity>> = state
    override suspend fun getAll(): List<ModelProfileEntity> = state.value
    override suspend fun getById(id: String): ModelProfileEntity? = state.value.firstOrNull { it.id == id }
    override suspend fun upsert(entity: ModelProfileEntity) {
        state.value = state.value.filterNot { it.id == entity.id } + entity
    }

    override suspend fun clearDefaultPlanner() {
        state.value = state.value.map { it.copy(isDefaultPlanner = false) }
    }

    override suspend fun markDefaultPlanner(id: String, updatedAt: Long) {
        state.value = state.value.map {
            if (it.id == id) it.copy(isDefaultPlanner = true, updatedAt = updatedAt) else it
        }
    }

    override suspend fun clearDefaultVision() {
        state.value = state.value.map { it.copy(isDefaultVision = false) }
    }

    override suspend fun markDefaultVision(id: String, updatedAt: Long) {
        state.value = state.value.map {
            if (it.id == id) it.copy(isDefaultVision = true, updatedAt = updatedAt) else it
        }
    }

    override suspend fun deleteById(id: String) {
        state.value = state.value.filterNot { it.id == id }
    }
}

private class InMemoryMemoryDao : MemoryEntryDao {
    private val state = MutableStateFlow<List<MemoryEntryEntity>>(emptyList())
    override fun observeAll(): Flow<List<MemoryEntryEntity>> = state
    override suspend fun getEnabled(): List<MemoryEntryEntity> = state.value.filter { it.enabled }
    override suspend fun upsert(entity: MemoryEntryEntity) {
        state.value = state.value.filterNot { it.id == entity.id } + entity
    }

    override suspend fun deleteById(id: String) {
        state.value = state.value.filterNot { it.id == id }
    }
}

private class InMemorySkillDao : SkillDao {
    private val state = MutableStateFlow<List<SkillEntity>>(emptyList())
    override fun observeAll(): Flow<List<SkillEntity>> = state
    override suspend fun getEnabled(): List<SkillEntity> = state.value.filter { it.enabled }
    override suspend fun getById(id: String): SkillEntity? = state.value.firstOrNull { it.id == id }
    override suspend fun upsert(entity: SkillEntity) {
        state.value = state.value.filterNot { it.id == entity.id } + entity
    }

    override suspend fun upsertAll(entities: List<SkillEntity>) {
        val ids = entities.map { it.id }.toSet()
        state.value = state.value.filterNot { it.id in ids } + entities
    }

    override suspend fun deleteById(id: String) {
        state.value = state.value.filterNot { it.id == id }
    }
}
