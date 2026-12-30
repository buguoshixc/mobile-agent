package com.mobileagent.app.runtime

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.mobileagent.app.service.AgentForegroundService
import com.mobileagent.automation.DeviceControllerRouter
import com.mobileagent.core.agent.FlowApprovalHandler
import com.mobileagent.core.agent.device.DeviceAutomationGateway
import com.mobileagent.core.agent.device.DeviceToolFactory
import com.mobileagent.core.agent.device.DeviceToolNames
import com.mobileagent.core.data.repository.PhoneMcpServerRepository
import com.mobileagent.core.data.repository.SkillRepository
import com.mobileagent.core.mcp.server.KtorPhoneMcpServer
import com.mobileagent.core.mcp.server.McpClientConfigGenerator
import com.mobileagent.core.mcp.server.PhoneMcpBearerAuth
import com.mobileagent.core.mcp.server.PhoneMcpImageContent
import com.mobileagent.core.mcp.server.PhoneMcpJsonRpcHandler
import com.mobileagent.core.mcp.server.PhoneMcpResourceContent
import com.mobileagent.core.mcp.server.PhoneMcpResourceDescriptor
import com.mobileagent.core.mcp.server.PhoneMcpResourceHandler
import com.mobileagent.core.mcp.server.PhoneMcpToolCallResult
import com.mobileagent.core.mcp.server.PhoneMcpToolHandler
import com.mobileagent.core.model.ApprovalRequest
import com.mobileagent.core.model.ExecutionDisplayMode
import com.mobileagent.core.model.PhoneMcpBindMode
import com.mobileagent.core.model.PhoneMcpCallRecord
import com.mobileagent.core.model.PhoneMcpServerConfig
import com.mobileagent.core.model.PhoneMcpServerStatus
import com.mobileagent.core.model.SafetyDecision
import com.mobileagent.core.model.ToolCallRequest
import com.mobileagent.core.model.ToolDefinition
import com.mobileagent.core.model.TraceSanitizer
import com.mobileagent.core.safety.GuiSafetyContext
import com.mobileagent.core.safety.SafetyGuard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Manages the optional on-device LAN Streamable HTTP MCP Server (default OFF):
 * - Binds strictly to LAN IPv4 (or local interface) on a configurable port with mandatory random
 *   Bearer Token authentication stored in Android Keystore.
 * - Exposes [DeviceToolFactory] device & hybrid-perception tools (including SoM screenshots as
 *   MCP image content blocks) and optionally routes execution to a Shizuku VirtualDisplay.
 * - Enforces [SafetyGuard] + local [FlowApprovalHandler] approval popups on every remote high-risk
 *   action, mirrors live call status to the floating overlay, and supports one-click emergency
 *   disconnect.
 */
class PhoneMcpServerManager(
    context: Context,
    private val repository: PhoneMcpServerRepository,
    private val deviceGateway: DeviceAutomationGateway,
    private val deviceRouter: DeviceControllerRouter,
    private val safetyGuard: SafetyGuard,
    private val approvalHandler: FlowApprovalHandler,
    private val skillRepository: SkillRepository? = null,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycleMutex = Mutex()
    private val callMutex = Mutex()
    private val callCounter = AtomicInteger(0)
    private val resourceJson = Json { encodeDefaults = true }

    private val exposedToolsByName: Map<String, com.mobileagent.core.agent.AgentTool> by lazy {
        DeviceToolFactory.createAll(deviceGateway)
            .filterNot { it.definition.name == DeviceToolNames.REQUEST_HUMAN_TAKEOVER }
            .associateBy { it.definition.name }
    }

    private var server: KtorPhoneMcpServer? = null
    private var nsdManager: NsdManager? = null
    private var nsdRegistrationListener: NsdManager.RegistrationListener? = null
    private var ownsVirtualDisplay = false

    @Volatile
    private var cachedBearerToken: String = ""

    @Volatile
    private var inFlightCallJob: Job? = null

    @Volatile
    private var localRunActiveProvider: () -> Boolean = { false }

    val config: StateFlow<PhoneMcpServerConfig> = repository.config

    private val _status = MutableStateFlow(
        PhoneMcpServerStatus(
            bindMode = repository.config.value.bindMode,
            port = repository.config.value.port,
            adbForwardCommand = if (repository.config.value.bindMode == PhoneMcpBindMode.USB_LOOPBACK) {
                McpClientConfigGenerator.adbForwardCommand(repository.config.value.port)
            } else {
                null
            },
        ),
    )
    val status: StateFlow<PhoneMcpServerStatus> = _status.asStateFlow()

    private val _bearerToken = MutableStateFlow("")
    val bearerToken: StateFlow<String> = _bearerToken.asStateFlow()

    init {
        scope.launch {
            ensureTokenLoaded()
            val lanIp = resolveLanIpv4Address()
            _status.update { it.copy(lanIp = lanIp) }
        }
    }

    suspend fun ensureTokenLoaded(): String {
        val token = repository.getOrCreateBearerToken { PhoneMcpBearerAuth.generateSecureToken() }
        cachedBearerToken = token
        _bearerToken.value = token
        return token
    }

    suspend fun regenerateToken(): String {
        val fresh = repository.regenerateBearerToken { PhoneMcpBearerAuth.generateSecureToken() }
        cachedBearerToken = fresh
        _bearerToken.value = fresh
        return fresh
    }

    fun listExposedToolDefinitions(): List<ToolDefinition> =
        exposedToolsByName.values.map { it.definition }.sortedBy { it.name }

    suspend fun buildClientConfigJson(): String {
        val token = ensureTokenLoaded()
        val current = _status.value
        val cfg = repository.config.value
        val activeBindMode = if (current.isRunning) current.bindMode else cfg.bindMode
        val host = if (activeBindMode == PhoneMcpBindMode.USB_LOOPBACK) {
            PhoneMcpServerConfig.LOOPBACK_HOST
        } else {
            current.lanIp ?: resolveLanIpv4Address() ?: "192.168.1.100"
        }
        val port = if (current.isRunning) current.port else cfg.port
        return McpClientConfigGenerator.generateClientConfigJson(
            lanIp = host,
            port = port,
            bearerToken = token,
        )
    }

    fun setLocalRunActiveProvider(provider: () -> Boolean) {
        localRunActiveProvider = provider
    }

    suspend fun restoreDisplayModeAfterLocalRun(localRunStartedVirtualDisplay: Boolean) {
        lifecycleMutex.withLock {
            withContext(Dispatchers.IO) {
                if (localRunActiveProvider()) {
                    // A newer local agent run is already active and owns the display lifecycle;
                    // never release or reconfigure its VirtualDisplay from a superseded run's cleanup.
                    return@withContext
                }
                if (!_status.value.isRunning) {
                    if (localRunStartedVirtualDisplay) {
                        runCatching { deviceRouter.releaseVirtualDisplay() }
                    }
                    return@withContext
                }
                val cfg = repository.config.value
                if (cfg.useVirtualDisplay) {
                    val vdState = deviceRouter.prepareDisplayForRun(ExecutionDisplayMode.VIRTUAL_DISPLAY)
                    ownsVirtualDisplay = vdState.isVirtualDisplayActive
                } else {
                    ownsVirtualDisplay = false
                    if (localRunStartedVirtualDisplay) {
                        runCatching { deviceRouter.releaseVirtualDisplay() }
                    }
                }
            }
        }
    }

    suspend fun updateConfig(
        port: Int? = null,
        mdnsEnabled: Boolean? = null,
        useVirtualDisplay: Boolean? = null,
        serviceName: String? = null,
        bindMode: PhoneMcpBindMode? = null,
    ): Result<Unit> = lifecycleMutex.withLock {
        withContext(Dispatchers.IO) {
            val updated = repository.updateConfig { old ->
                old.copy(
                    port = port ?: old.port,
                    mdnsEnabled = mdnsEnabled ?: old.mdnsEnabled,
                    useVirtualDisplay = useVirtualDisplay ?: old.useVirtualDisplay,
                    serviceName = serviceName ?: old.serviceName,
                    bindMode = bindMode ?: old.bindMode,
                )
            }
            if (!_status.value.isRunning) {
                _status.update {
                    it.copy(
                        bindMode = updated.bindMode,
                        port = updated.port,
                        lanIp = resolveLanIpv4Address(),
                        adbForwardCommand = if (updated.bindMode == PhoneMcpBindMode.USB_LOOPBACK) {
                            McpClientConfigGenerator.adbForwardCommand(updated.port)
                        } else {
                            null
                        },
                    )
                }
                return@withContext Result.success(Unit)
            }
            if (localRunActiveProvider()) {
                _status.update {
                    it.copy(
                        port = updated.port,
                        lastCallSummary = "配置已保存，待当前本地任务结束后生效",
                    )
                }
                return@withContext Result.success(Unit)
            }
            // Restart atomically inside lifecycleMutex without tearing down the foreground service
            // mid-restart; only notify stop if restarting fails.
            try {
                startServerInternalLocked(updated)
                Result.success(Unit)
            } catch (ce: CancellationException) {
                withContext(NonCancellable) {
                    stopInternalLocked()
                    _status.update {
                        it.copy(
                            isRunning = false,
                            mdnsRegistered = false,
                            mdnsServiceName = null,
                            activeToolCall = null,
                        )
                    }
                    AgentForegroundService.onPhoneMcpServerStopped(appContext)
                }
                throw ce
            } catch (err: Exception) {
                withContext(NonCancellable) {
                    stopInternalLocked()
                    val msg = err.message ?: err.javaClass.simpleName
                    _status.update {
                        it.copy(
                            isRunning = false,
                            mdnsRegistered = false,
                            mdnsServiceName = null,
                            activeToolCall = null,
                            lastError = msg,
                        )
                    }
                    AgentForegroundService.onPhoneMcpServerStopped(appContext)
                }
                Result.failure(err)
            }
        }
    }

    suspend fun startServer(explicitConfig: PhoneMcpServerConfig? = null): Result<PhoneMcpServerStatus> =
        lifecycleMutex.withLock {
            withContext(Dispatchers.IO) {
                try {
                    val cfg = explicitConfig ?: repository.config.value
                    val running = startServerInternalLocked(cfg)
                    Result.success(running)
                } catch (ce: CancellationException) {
                    withContext(NonCancellable) {
                        stopInternalLocked()
                        _status.update {
                            it.copy(
                                isRunning = false,
                                mdnsRegistered = false,
                                mdnsServiceName = null,
                                activeToolCall = null,
                            )
                        }
                    }
                    throw ce
                } catch (err: Exception) {
                    withContext(NonCancellable) {
                        stopInternalLocked()
                        val msg = err.message ?: err.javaClass.simpleName
                        _status.update {
                            it.copy(
                                isRunning = false,
                                mdnsRegistered = false,
                                mdnsServiceName = null,
                                activeToolCall = null,
                                lastError = msg,
                            )
                        }
                    }
                    Result.failure(err)
                }
            }
        }

    private suspend fun startServerInternalLocked(cfg: PhoneMcpServerConfig): PhoneMcpServerStatus {
        stopInternalLocked()
        ensureTokenLoaded()

        val lanIp = resolveLanIpv4Address()
        val bindHost = when (cfg.bindMode) {
            PhoneMcpBindMode.USB_LOOPBACK -> PhoneMcpServerConfig.LOOPBACK_HOST
            PhoneMcpBindMode.LAN_IPV4 -> lanIp
                ?: error("未检测到局域网 Wi-Fi/以太网 IPv4 地址，请连接 Wi-Fi 或切换至「USB 调试 (adb)」模式")
        }

        if (cfg.useVirtualDisplay && !localRunActiveProvider()) {
            val vdState = deviceRouter.prepareDisplayForRun(ExecutionDisplayMode.VIRTUAL_DISPLAY)
            ownsVirtualDisplay = vdState.isVirtualDisplayActive
        } else {
            ownsVirtualDisplay = false
        }

        val rpcHandler = PhoneMcpJsonRpcHandler(
            toolHandler = createToolHandler(),
            resourceHandler = createResourceHandler(),
        )
        val ktorServer = KtorPhoneMcpServer(
            rpcHandler = rpcHandler,
            tokenProvider = { cachedBearerToken },
            host = bindHost,
            port = cfg.port,
        )
        val boundPort = ktorServer.start()
        server = ktorServer

        repository.updateConfig { it.copy(enabled = true, port = boundPort) }
        val endpoint = "http://$bindHost:$boundPort${KtorPhoneMcpServer.MCP_PATH}"
        val adbCmd = if (cfg.bindMode == PhoneMcpBindMode.USB_LOOPBACK) {
            McpClientConfigGenerator.adbForwardCommand(boundPort)
        } else {
            null
        }
        val runningStatus = PhoneMcpServerStatus(
            isRunning = true,
            bindMode = cfg.bindMode,
            bindHost = bindHost,
            lanIp = lanIp,
            port = boundPort,
            endpointUrl = endpoint,
            adbForwardCommand = adbCmd,
            mdnsRegistered = false,
            mdnsServiceName = null,
            activeToolCall = null,
            lastCallSummary = if (cfg.bindMode == PhoneMcpBindMode.USB_LOOPBACK) {
                "USB 回环已就绪，请在电脑端执行 $adbCmd"
            } else {
                "等待局域网 MCP 客户端连接..."
            },
            totalCalls = callCounter.get(),
            lastError = null,
        )
        _status.value = runningStatus

        if (cfg.mdnsEnabled && cfg.bindMode == PhoneMcpBindMode.LAN_IPV4) {
            registerMdnsService(cfg.serviceName, boundPort)
        }
        AgentForegroundService.onPhoneMcpServerStarted(appContext)
        return _status.value
    }

    suspend fun stopServer(updatePreference: Boolean = true) {
        lifecycleMutex.withLock {
            withContext(Dispatchers.IO) {
                stopInternalLocked()
                if (updatePreference) {
                    repository.updateConfig { it.copy(enabled = false) }
                }
                _status.update {
                    it.copy(
                        isRunning = false,
                        mdnsRegistered = false,
                        mdnsServiceName = null,
                        activeToolCall = null,
                        lastCallSummary = "手机 MCP Server 已停止",
                    )
                }
                AgentForegroundService.onPhoneMcpServerStopped(appContext)
            }
        }
    }

    /**
     * Immediate emergency stop & disconnect invoked from the floating status bar or MCP page.
     * Cancels any in-flight remote tool call, cancels pending approvals, shuts down Ktor and NSD.
     */
    fun emergencyStopAndDisconnect() {
        approvalHandler.cancelPending()
        inFlightCallJob?.cancel(CancellationException("用户在本机点击了 MCP Server 急停/断开"))
        inFlightCallJob = null
        scope.launch {
            stopServer(updatePreference = true)
        }
    }

    private suspend fun stopInternalLocked() {
        unregisterMdnsService()
        inFlightCallJob?.cancel(CancellationException("手机 MCP Server 已关闭"))
        inFlightCallJob = null
        server?.stop()
        server = null
        if (ownsVirtualDisplay) {
            ownsVirtualDisplay = false
            runCatching { deviceRouter.releaseVirtualDisplay() }
        }
    }

    private fun createToolHandler(): PhoneMcpToolHandler = object : PhoneMcpToolHandler {
        override fun listTools(): List<ToolDefinition> = listExposedToolDefinitions()

        override suspend fun callTool(
            name: String,
            arguments: JsonObject,
            sessionId: String?,
        ): PhoneMcpToolCallResult = callMutex.withLock {
            if (localRunActiveProvider()) {
                val busyMsg = "手机端正在执行本地 Agent 任务，暂不接受远程 MCP 操屏调用，请等待本地任务完成或急停后再试"
                _status.update { it.copy(lastCallSummary = busyMsg) }
                return@withLock PhoneMcpToolCallResult(busyMsg, isError = true)
            }
            if (ownsVirtualDisplay && !deviceRouter.displaySessionState.value.isVirtualDisplayActive) {
                val restored = deviceRouter.prepareDisplayForRun(ExecutionDisplayMode.VIRTUAL_DISPLAY)
                ownsVirtualDisplay = restored.isVirtualDisplayActive
            }
            val tool = exposedToolsByName[name]
                ?: return@withLock PhoneMcpToolCallResult("未找到工具: $name", isError = true)

            val job = kotlinx.coroutines.currentCoroutineContext()[Job]
            inFlightCallJob = job
            val callIndex = callCounter.incrementAndGet()
            val startedMs = System.currentTimeMillis()
            _status.update {
                it.copy(
                    activeToolCall = name,
                    totalCalls = callIndex,
                    lastCallSummary = "远程调用 #$callIndex: $name",
                )
            }
            var recordedSafetyDecision: SafetyDecision? = null
            var recordedError = false
            var recordedSummary = "远程调用 #$callIndex ($name)"
            try {
                // Evaluate SafetyGuard on every remote MCP tool call.
                val latestScreen = deviceGateway.getLatestScreenState()
                val nodeId = arguments.intArgOrNull("node_id")
                val px = arguments.intArgOrNull("x")
                val py = arguments.intArgOrNull("y")
                val targetNode = when {
                    nodeId != null -> deviceGateway.resolveNodeById(nodeId)
                    px != null && py != null -> deviceGateway.resolveNodeAtNormalizedPoint(px, py)
                    else -> null
                }
                val guiCtx = GuiSafetyContext(
                    screenState = latestScreen,
                    targetNode = targetNode,
                    inputText = arguments.stringArgOrNull("text"),
                    isSecureScreen = latestScreen?.isSecureScreen ?: false,
                )
                val evaluation = safetyGuard.evaluate(
                    tool = tool.definition,
                    request = ToolCallRequest("remote_mcp_$callIndex", name, arguments),
                    guiContext = guiCtx,
                )
                recordedSafetyDecision = evaluation.decision

                if (evaluation.decision == SafetyDecision.HUMAN_TAKEOVER) {
                    val msg = "安全护栏已拦截远程调用（需要本机人工接管）：${evaluation.reason}"
                    recordedError = true
                    recordedSummary = msg
                    _status.update { it.copy(lastCallSummary = msg) }
                    return@withLock PhoneMcpToolCallResult(msg, isError = true)
                }

                if (evaluation.decision == SafetyDecision.BLOCKED) {
                    val msg = "安全策略已硬拦截远程调用（不可放行）：${evaluation.reason}"
                    recordedError = true
                    recordedSummary = msg
                    _status.update { it.copy(lastCallSummary = msg) }
                    return@withLock PhoneMcpToolCallResult(msg, isError = true)
                }

                if (evaluation.decision == SafetyDecision.CONFIRM_REQUIRED) {
                    val approvalReq = ApprovalRequest(
                        id = UUID.randomUUID().toString(),
                        runId = "phone_mcp_server",
                        stepIndex = callIndex,
                        toolName = "远程 MCP · $name",
                        arguments = arguments,
                        riskHint = evaluation.effectiveRisk,
                        reason = "[局域网远程 MCP 调用] ${evaluation.reason}",
                        serverId = "phone-mcp-server",
                    )
                    _status.update {
                        it.copy(lastCallSummary = "等待本机审批远程高危操作：$name")
                    }
                    val resp = withTimeoutOrNull(REMOTE_APPROVAL_TIMEOUT_MS) {
                        approvalHandler.requestApproval(approvalReq)
                    }
                    if (resp == null) {
                        val timeoutMsg = "本机审批超时（${REMOTE_APPROVAL_TIMEOUT_MS / 1000}s 未确认），已自动拒绝远程 MCP 高危操作：$name"
                        recordedSafetyDecision = SafetyDecision.DENIED
                        recordedError = true
                        recordedSummary = timeoutMsg
                        _status.update { it.copy(lastCallSummary = timeoutMsg) }
                        return@withLock PhoneMcpToolCallResult(timeoutMsg, isError = true)
                    }
                    if (!resp.approved) {
                        val denyMsg = resp.reason?.takeIf { it.isNotBlank() }
                            ?: "本机用户已拒绝远程 MCP 高危操作：$name"
                        recordedSafetyDecision = SafetyDecision.DENIED
                        recordedError = true
                        recordedSummary = denyMsg
                        _status.update { it.copy(lastCallSummary = denyMsg) }
                        return@withLock PhoneMcpToolCallResult(denyMsg, isError = true)
                    }
                    recordedSafetyDecision = SafetyDecision.APPROVED
                }

                val execResult = tool.execute("remote_mcp_$callIndex", arguments)
                val images = if (name == DeviceToolNames.GET_SCREEN) {
                    val screen = deviceGateway.getLatestScreenState()
                    val b64 = screen?.somImageBase64?.takeIf { it.isNotBlank() }
                    if (b64 != null) {
                        listOf(
                            PhoneMcpImageContent(
                                base64Data = b64,
                                mimeType = screen.somImageMimeType ?: "image/jpeg",
                            ),
                        )
                    } else {
                        emptyList()
                    }
                } else {
                    emptyList()
                }
                recordedError = execResult.isError
                recordedSummary = if (execResult.isError) {
                    "远程调用 #$callIndex ($name) 失败"
                } else {
                    "远程调用 #$callIndex ($name) 已完成"
                }
                _status.update { it.copy(lastCallSummary = recordedSummary) }
                PhoneMcpToolCallResult(
                    textContent = execResult.content,
                    isError = execResult.isError,
                    images = images,
                )
            } finally {
                if (inFlightCallJob === job) {
                    inFlightCallJob = null
                }
                val durationMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L)
                recordAuditCall(
                    id = callIndex,
                    target = name,
                    summary = recordedSummary,
                    safetyDecision = recordedSafetyDecision,
                    isError = recordedError,
                    durationMs = durationMs,
                )
                _status.update { it.copy(activeToolCall = null) }
            }
        }
    }

    private fun createResourceHandler(): PhoneMcpResourceHandler = object : PhoneMcpResourceHandler {
        override fun listResources(): List<PhoneMcpResourceDescriptor> = listOf(
            PhoneMcpResourceDescriptor(
                uri = RESOURCE_SCREEN_CURRENT,
                name = "Current Android Screen UI Tree",
                description = "Live pruned Android UI hierarchy of the active display (redacted on FLAG_SECURE screens).",
                mimeType = "text/plain",
            ),
            PhoneMcpResourceDescriptor(
                uri = RESOURCE_APPS_INSTALLED,
                name = "Installed Launchable Android Apps",
                description = "JSON list of installed launchable apps (packageName + appName).",
                mimeType = "application/json",
            ),
            PhoneMcpResourceDescriptor(
                uri = RESOURCE_SKILLS_CATALOG,
                name = "Enabled Mobile Agent Skills & Macros",
                description = "JSON catalog of enabled local skills, trigger keywords, and macro parameter schemas.",
                mimeType = "application/json",
            ),
        )

        override suspend fun readResource(
            uri: String,
            sessionId: String?,
        ): PhoneMcpResourceContent? = callMutex.withLock {
            val startedMs = System.currentTimeMillis()
            val callIndex = callCounter.incrementAndGet()
            var isError = false
            var summary = "读取资源 $uri"
            try {
                when (uri) {
                    RESOURCE_SCREEN_CURRENT -> {
                        if (localRunActiveProvider()) {
                            isError = true
                            summary = "本地任务运行中，拒绝读取实时屏幕资源"
                            error(summary)
                        }
                        val screen = deviceGateway.captureScreen(includeVisual = false)
                        val text = if (screen.isSecureScreen) {
                            "[FLAG_SECURE] 当前屏幕受系统安全保护，已阻断远程资源读取。"
                        } else {
                            screen.compactTreeText.ifBlank { "(empty screen tree)" }
                        }
                        summary = "读取屏幕资源（${screen.compactNodes.size} 个节点）"
                        PhoneMcpResourceContent(
                            uri = uri,
                            mimeType = "text/plain",
                            text = text,
                        )
                    }

                    RESOURCE_APPS_INSTALLED -> {
                        val apps = deviceGateway.listApps(null)
                        val payload = buildJsonObject {
                            put("count", apps.size)
                            put(
                                "apps",
                                buildJsonArray {
                                    apps.forEach { app ->
                                        add(
                                            buildJsonObject {
                                                put("packageName", app.packageName)
                                                put("appName", app.appName)
                                            },
                                        )
                                    }
                                },
                            )
                        }
                        summary = "读取已安装应用列表（${apps.size} 个）"
                        PhoneMcpResourceContent(
                            uri = uri,
                            mimeType = "application/json",
                            text = resourceJson.encodeToString(JsonObject.serializer(), payload),
                        )
                    }

                    RESOURCE_SKILLS_CATALOG -> {
                        val skills = skillRepository?.getEnabledSkills().orEmpty()
                        val payload = buildJsonObject {
                            put("count", skills.size)
                            put(
                                "skills",
                                buildJsonArray {
                                    skills.forEach { skill ->
                                        add(
                                            buildJsonObject {
                                                put("id", skill.id)
                                                put("name", skill.name)
                                                put("description", skill.description)
                                                put("hasMacro", skill.hasMacro)
                                                put(
                                                    "triggerKeywords",
                                                    buildJsonArray {
                                                        skill.triggerKeywords.forEach { add(JsonPrimitive(it)) }
                                                    },
                                                )
                                                put(
                                                    "packageNames",
                                                    buildJsonArray {
                                                        skill.packageNames.forEach { add(JsonPrimitive(it)) }
                                                    },
                                                )
                                                skill.macroPlan?.let { macro ->
                                                    put("macroStepCount", macro.steps.size)
                                                    put(
                                                        "parameters",
                                                        buildJsonArray {
                                                            macro.parameters.forEach { p ->
                                                                add(
                                                                    buildJsonObject {
                                                                        put("key", p.key)
                                                                        put("label", p.label)
                                                                        put("defaultValue", p.defaultValue)
                                                                    },
                                                                )
                                                            }
                                                        },
                                                    )
                                                }
                                            },
                                        )
                                    }
                                },
                            )
                        }
                        summary = "读取本地技能目录（${skills.size} 项）"
                        PhoneMcpResourceContent(
                            uri = uri,
                            mimeType = "application/json",
                            text = resourceJson.encodeToString(JsonObject.serializer(), payload),
                        )
                    }

                    else -> {
                        isError = true
                        summary = "未知资源 URI：$uri"
                        null
                    }
                }
            } finally {
                val durationMs = (System.currentTimeMillis() - startedMs).coerceAtLeast(1L)
                recordAuditCall(
                    id = callIndex,
                    target = "resource:$uri",
                    summary = summary,
                    safetyDecision = SafetyDecision.SAFE,
                    isError = isError,
                    durationMs = durationMs,
                )
            }
        }
    }

    private fun recordAuditCall(
        id: Int,
        target: String,
        summary: String,
        safetyDecision: SafetyDecision?,
        isError: Boolean,
        durationMs: Long,
    ) {
        val record = PhoneMcpCallRecord(
            id = id,
            target = target,
            summary = TraceSanitizer.sanitizeText(summary).take(160),
            safetyDecision = safetyDecision,
            isError = isError,
            durationMs = durationMs,
            timestampMs = System.currentTimeMillis(),
        )
        _status.update { current ->
            current.copy(
                totalCalls = maxOf(current.totalCalls, id),
                recentCalls = (listOf(record) + current.recentCalls).take(MAX_RECENT_AUDIT_CALLS),
            )
        }
    }

    private fun registerMdnsService(serviceName: String, port: Int) {
        runCatching {
            val manager = appContext.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
            val info = NsdServiceInfo().apply {
                this.serviceName = serviceName.ifBlank { PhoneMcpServerConfig.DEFAULT_SERVICE_NAME }
                this.serviceType = MDNS_SERVICE_TYPE
                this.port = port
            }
            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(nsdServiceInfo: NsdServiceInfo) {
                    _status.update {
                        it.copy(
                            mdnsRegistered = true,
                            mdnsServiceName = nsdServiceInfo.serviceName,
                        )
                    }
                }

                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    _status.update {
                        it.copy(
                            mdnsRegistered = false,
                            mdnsServiceName = null,
                        )
                    }
                }

                override fun onServiceUnregistered(arg0: NsdServiceInfo) {
                    _status.update { it.copy(mdnsRegistered = false, mdnsServiceName = null) }
                }

                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
            }
            nsdManager = manager
            nsdRegistrationListener = listener
            manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        }
    }

    private fun unregisterMdnsService() {
        val manager = nsdManager
        val listener = nsdRegistrationListener
        nsdManager = null
        nsdRegistrationListener = null
        if (manager != null && listener != null) {
            runCatching { manager.unregisterService(listener) }
        }
    }

    private fun resolveLanIpv4Address(): String? {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            val candidates = mutableListOf<Pair<Int, String>>()
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val ifaceName = iface.name.orEmpty().lowercase()
                val priority = when {
                    ifaceName.startsWith("wlan") -> 1
                    ifaceName.startsWith("eth") -> 2
                    ifaceName.startsWith("ap") || ifaceName.startsWith("swlan") -> 3
                    ifaceName.startsWith("rmnet") || ifaceName.startsWith("ccmni") -> continue // Never bind cellular WAN
                    else -> 4
                }
                for (addr in iface.inetAddresses.toList()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress && addr.isSiteLocalAddress) {
                        val hostAddress = addr.hostAddress?.takeIf { it.isNotBlank() } ?: continue
                        candidates.add(priority to hostAddress)
                    }
                }
            }
            candidates.minByOrNull { it.first }?.second
        }.getOrNull()
    }

    private fun JsonObject.stringArgOrNull(name: String): String? =
        (this[name] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.intArgOrNull(name: String): Int? =
        stringArgOrNull(name)?.trim()?.toIntOrNull()

    companion object {
        private const val MDNS_SERVICE_TYPE = "_mcp._tcp."
        private const val REMOTE_APPROVAL_TIMEOUT_MS = 120_000L
        private const val MAX_RECENT_AUDIT_CALLS = 30
        const val RESOURCE_SCREEN_CURRENT = "mobile://screen/current"
        const val RESOURCE_APPS_INSTALLED = "mobile://apps/installed"
        const val RESOURCE_SKILLS_CATALOG = "mobile://skills/catalog"
    }
}
