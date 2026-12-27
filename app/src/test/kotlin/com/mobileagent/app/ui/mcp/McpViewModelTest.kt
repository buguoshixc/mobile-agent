package com.mobileagent.app.ui.mcp

import com.mobileagent.app.runtime.McpRuntimeManager
import com.mobileagent.app.runtime.PhoneMcpServerManager
import com.mobileagent.app.ui.models.FakeTestContext
import com.mobileagent.app.ui.models.InMemorySecretStore
import com.mobileagent.automation.ActionResult
import com.mobileagent.automation.ControllerBackend
import com.mobileagent.automation.DeviceController
import com.mobileagent.automation.DeviceControllerRouter
import com.mobileagent.automation.ScreenshotResult
import com.mobileagent.automation.SystemKey
import com.mobileagent.core.agent.FlowApprovalHandler
import com.mobileagent.core.agent.ToolRegistry
import com.mobileagent.core.agent.device.DeviceActionOutcome
import com.mobileagent.core.agent.device.DeviceAutomationGateway
import com.mobileagent.core.data.local.McpServerDao
import com.mobileagent.core.data.local.McpServerEntity
import com.mobileagent.core.data.local.McpToolDao
import com.mobileagent.core.data.local.McpToolEntity
import com.mobileagent.core.data.repository.McpConfigRepository
import com.mobileagent.core.data.repository.PhoneMcpServerRepository
import com.mobileagent.core.mcp.McpClient
import com.mobileagent.core.mcp.McpDiscoveredTool
import com.mobileagent.core.mcp.McpServerInfo
import com.mobileagent.core.mcp.McpSession
import com.mobileagent.core.mcp.McpToolCallResult
import com.mobileagent.core.model.CompactUiNode
import com.mobileagent.core.model.ForegroundAppInfo
import com.mobileagent.core.model.InstalledAppInfo
import com.mobileagent.core.model.McpAuthType
import com.mobileagent.core.model.McpConnectionTestResult
import com.mobileagent.core.model.McpServerConfig
import com.mobileagent.core.model.McpTransportType
import com.mobileagent.core.model.RawUiNode
import com.mobileagent.core.model.ScreenState
import com.mobileagent.core.safety.SafetyGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class McpViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `saveServer blocks external cleartext http and allows LAN http or https`() = runTest {
        val serverDao = FakeMcpServerDao()
        val toolDao = FakeMcpToolDao()
        val secretStore = InMemorySecretStore()
        val repo = McpConfigRepository(serverDao, toolDao, secretStore)
        val runtimeManager = McpRuntimeManager(FakeMcpClient(), repo, secretStore, ToolRegistry())
        val phoneManager = createPhoneMcpServerManager(secretStore)
        val vm = McpViewModel(repo, runtimeManager, phoneManager)

        val blocked = vm.saveServer(
            existingId = null,
            name = "Public HTTP MCP",
            url = "http://mcp.example.com/mcp",
            transportType = McpTransportType.STREAMABLE_HTTP,
            authType = McpAuthType.NONE,
            timeoutMs = 30_000L,
            bearerToken = null,
            customHeaders = null,
        )
        assertFalse(blocked)
        assertTrue(vm.uiState.value.statusBanner.orEmpty().contains("https://"))
        assertTrue(serverDao.getAll().isEmpty())

        val lanAllowed = vm.saveServer(
            existingId = null,
            name = "Home LAN MCP",
            url = "http://192.168.1.20:8765/mcp",
            transportType = McpTransportType.STREAMABLE_HTTP,
            authType = McpAuthType.NONE,
            timeoutMs = 30_000L,
            bearerToken = null,
            customHeaders = null,
        )
        assertTrue(lanAllowed)
        advanceUntilIdle()
        assertEquals(1, serverDao.getAll().size)
    }

    @Test
    fun `testConnection clears busyServerIds cleanly when client throws`() = runTest {
        val serverDao = FakeMcpServerDao()
        val toolDao = FakeMcpToolDao()
        val secretStore = InMemorySecretStore()
        val repo = McpConfigRepository(serverDao, toolDao, secretStore)
        val throwingClient = FakeMcpClient(
            onTest = { throw IllegalStateException("network boom") },
        )
        val runtimeManager = McpRuntimeManager(throwingClient, repo, secretStore, ToolRegistry())
        val phoneManager = createPhoneMcpServerManager(secretStore)
        val vm = McpViewModel(repo, runtimeManager, phoneManager)

        val server = McpServerConfig(
            id = "srv-1",
            name = "Broken MCP",
            url = "https://mcp.example.com/mcp",
        )
        vm.testConnection(server)
        advanceUntilIdle()

        assertFalse("srv-1" in vm.uiState.value.busyServerIds)
        val res = vm.uiState.value.testResults["srv-1"]
        assertNotNull(res)
        assertFalse(res!!.success)
        assertTrue(res.message.contains("network boom"))
    }

    private fun createPhoneMcpServerManager(secretStore: InMemorySecretStore): PhoneMcpServerManager {
        val fakeContext = FakeTestContext()
        val repo = PhoneMcpServerRepository(fakeContext, secretStore)
        val dummyController = DummyDeviceController()
        val router = DeviceControllerRouter(dummyController, dummyController)
        return PhoneMcpServerManager(
            context = fakeContext,
            repository = repo,
            deviceGateway = DummyDeviceGateway(),
            deviceRouter = router,
            safetyGuard = SafetyGuard(),
            approvalHandler = FlowApprovalHandler(),
        )
    }
}

internal class FakeMcpServerDao : McpServerDao {
    private val state = MutableStateFlow<List<McpServerEntity>>(emptyList())

    override fun observeAll(): Flow<List<McpServerEntity>> = state
    override suspend fun getAll(): List<McpServerEntity> = state.value
    override suspend fun getById(id: String): McpServerEntity? = state.value.firstOrNull { it.id == id }
    override suspend fun upsert(entity: McpServerEntity) {
        state.value = state.value.filterNot { it.id == entity.id } + entity
    }

    override suspend fun setEnabled(id: String, enabled: Boolean, updatedAt: Long) {
        state.value = state.value.map { if (it.id == id) it.copy(enabled = enabled, updatedAt = updatedAt) else it }
    }

    override suspend fun updateStatus(id: String, latencyMs: Long?, lastError: String?, updatedAt: Long) {
        state.value = state.value.map {
            if (it.id == id) it.copy(lastLatencyMs = latencyMs, lastError = lastError, updatedAt = updatedAt) else it
        }
    }

    override suspend fun deleteById(id: String) {
        state.value = state.value.filterNot { it.id == id }
    }
}

internal class FakeMcpToolDao : McpToolDao {
    private val state = MutableStateFlow<List<McpToolEntity>>(emptyList())

    override fun observeAll(): Flow<List<McpToolEntity>> = state
    override fun observeByServer(serverId: String): Flow<List<McpToolEntity>> =
        state.map { list -> list.filter { it.serverId == serverId } }

    override suspend fun getByServer(serverId: String): List<McpToolEntity> =
        state.value.filter { it.serverId == serverId }

    override suspend fun upsertAll(entities: List<McpToolEntity>) {
        val keys = entities.map { it.serverId to it.toolName }.toSet()
        state.value = state.value.filterNot { (it.serverId to it.toolName) in keys } + entities
    }

    override suspend fun setEnabled(serverId: String, toolName: String, enabled: Boolean) {
        state.value = state.value.map {
            if (it.serverId == serverId && it.toolName == toolName) it.copy(enabled = enabled) else it
        }
    }

    override suspend fun setRiskOverride(serverId: String, toolName: String, riskOverride: String) {
        state.value = state.value.map {
            if (it.serverId == serverId && it.toolName == toolName) it.copy(riskOverride = riskOverride) else it
        }
    }

    override suspend fun deleteByServer(serverId: String) {
        state.value = state.value.filterNot { it.serverId == serverId }
    }
}

internal class FakeMcpClient(
    private val onTest: suspend () -> McpConnectionTestResult = {
        McpConnectionTestResult(success = true, latencyMs = 5L, toolCount = 0, message = "ok")
    },
) : McpClient {
    override suspend fun connect(config: McpServerConfig, authHeaders: Map<String, String>): McpSession =
        McpSession(
            serverConfig = config,
            resolvedTransport = McpTransportType.STREAMABLE_HTTP,
            serverInfo = McpServerInfo(name = config.name),
            latencyMs = 5L,
        )

    override suspend fun listTools(session: McpSession, authHeaders: Map<String, String>): List<McpDiscoveredTool> =
        emptyList()

    override suspend fun callTool(
        session: McpSession,
        toolName: String,
        arguments: JsonObject,
        authHeaders: Map<String, String>,
    ): McpToolCallResult = McpToolCallResult(contentText = "ok", rawContent = JsonArray(emptyList()), isError = false)

    override suspend fun testConnection(
        config: McpServerConfig,
        authHeaders: Map<String, String>,
    ): McpConnectionTestResult = onTest()

    override suspend fun disconnect(session: McpSession, authHeaders: Map<String, String>) = Unit
    override fun isSessionAlive(session: McpSession): Boolean = true
}

internal class DummyDeviceController : DeviceController {
    override val backendType: ControllerBackend = ControllerBackend.ACCESSIBILITY
    override suspend fun isAvailable(): Boolean = false
    override suspend fun getDisplaySize(): Pair<Int, Int> = 1080 to 2400
    override suspend fun getForegroundApp(): ForegroundAppInfo? = null
    override suspend fun listInstalledApps(query: String?): List<InstalledAppInfo> = emptyList()
    override suspend fun dumpUiNodes(): List<RawUiNode> = emptyList()
    override suspend fun takeScreenshot(): ScreenshotResult = ScreenshotResult.Error("unavailable")
    override suspend fun click(x: Int, y: Int): ActionResult = ActionResult.Success
    override suspend fun longPress(x: Int, y: Int, durationMs: Long): ActionResult = ActionResult.Success
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult = ActionResult.Success
    override suspend fun inputText(text: String, targetNodeKey: String?, submit: Boolean): ActionResult = ActionResult.Success
    override suspend fun pressKey(key: SystemKey): ActionResult = ActionResult.Success
    override suspend fun openApp(packageName: String): ActionResult = ActionResult.Success
    override suspend fun waitForUiStable(minDelayMs: Long, quietWindowMs: Long, maxTimeoutMs: Long) = Unit
}

internal class DummyDeviceGateway : DeviceAutomationGateway {
    override suspend fun isAvailable(): Boolean = false
    override suspend fun captureScreen(
        includeVisual: Boolean,
        forceVisual: Boolean,
        runId: String?,
        stepIndex: Int?,
    ): ScreenState = ScreenState()

    override suspend fun listApps(query: String?): List<InstalledAppInfo> = emptyList()
    override suspend fun openApp(packageName: String): DeviceActionOutcome = DeviceActionOutcome(true, "ok")
    override suspend fun clickNode(nodeId: Int): DeviceActionOutcome = DeviceActionOutcome(true, "ok")
    override suspend fun clickPoint(normX: Int, normY: Int): DeviceActionOutcome = DeviceActionOutcome(true, "ok")
    override suspend fun longPress(nodeId: Int?, normX: Int?, normY: Int?, durationMs: Long): DeviceActionOutcome =
        DeviceActionOutcome(true, "ok")

    override suspend fun inputText(text: String, nodeId: Int?, submit: Boolean): DeviceActionOutcome =
        DeviceActionOutcome(true, "ok")

    override suspend fun swipe(
        direction: String?,
        startX: Int?,
        startY: Int?,
        endX: Int?,
        endY: Int?,
        durationMs: Long,
    ): DeviceActionOutcome = DeviceActionOutcome(true, "ok")

    override suspend fun navigate(action: String): DeviceActionOutcome = DeviceActionOutcome(true, "ok")
    override suspend fun waitSeconds(seconds: Double): DeviceActionOutcome = DeviceActionOutcome(true, "ok")
    override fun getLatestScreenState(): ScreenState? = null
    override fun resolveNodeById(nodeId: Int): CompactUiNode? = null
    override fun resolveNodeAtNormalizedPoint(normX: Int, normY: Int): CompactUiNode? = null
}
