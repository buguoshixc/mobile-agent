package com.mobileagent.automation

import com.mobileagent.core.model.ExecutionDisplayMode
import com.mobileagent.core.model.ForegroundAppInfo
import com.mobileagent.core.model.InstalledAppInfo
import com.mobileagent.core.model.RawUiNode
import com.mobileagent.core.model.VirtualDisplaySessionState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Routes every [DeviceController] call according to both:
 * 1. Preferred backend ([ControllerBackend.ACCESSIBILITY] vs [ControllerBackend.SHIZUKU]);
 * 2. Execution display mode ([ExecutionDisplayMode.MAIN_SCREEN], [ExecutionDisplayMode.VIRTUAL_DISPLAY],
 *    [ExecutionDisplayMode.AUTO]).
 *
 * When a Shizuku VirtualDisplay is active, actions are routed to its isolated `displayId`. If
 * virtual display creation is blocked by the Android version/ROM or Shizuku drops mid-flight,
 * this router automatically and smoothly degrades to main-screen Accessibility mode and exposes
 * the explicit degradation reason via [displaySessionState].
 */
class DeviceControllerRouter(
    private val accessibilityController: DeviceController,
    private val shizukuController: DeviceController,
) : DeviceController {
    private val _preferredBackend = MutableStateFlow(ControllerBackend.ACCESSIBILITY)
    val preferredBackend: StateFlow<ControllerBackend> = _preferredBackend.asStateFlow()

    private val _executionDisplayMode = MutableStateFlow(ExecutionDisplayMode.MAIN_SCREEN)
    val executionDisplayMode: StateFlow<ExecutionDisplayMode> = _executionDisplayMode.asStateFlow()

    private val _displaySessionState = MutableStateFlow(VirtualDisplaySessionState())
    val displaySessionState: StateFlow<VirtualDisplaySessionState> = _displaySessionState.asStateFlow()

    private val _virtualDisplayPreviewFrame = MutableStateFlow<ByteArray?>(null)
    val virtualDisplayPreviewFrame: StateFlow<ByteArray?> = _virtualDisplayPreviewFrame.asStateFlow()

    private data class MidFlightGuardState(
        val virtualDisplayInterruptedReason: String? = null,
        val awaitingMainScreenPerception: Boolean = false,
        val degradedGeneration: Long = 0L,
        val mainForegroundPerceived: Boolean = false,
        val mainContentPerceived: Boolean = false,
    )

    private val sessionGeneration = AtomicLong(0L)
    private val midFlightGuard = AtomicReference(MidFlightGuardState())

    override val backendType: ControllerBackend
        get() = _preferredBackend.value

    fun setPreferredBackend(backend: ControllerBackend) {
        _preferredBackend.value = backend
    }

    fun setExecutionDisplayMode(mode: ExecutionDisplayMode) {
        _executionDisplayMode.value = mode
        if (mode == ExecutionDisplayMode.MAIN_SCREEN) {
            val wasVirtual = isVirtualDisplaySessionActive()
            sessionGeneration.incrementAndGet()
            clearMidFlightGuards()
            val vdController = shizukuController as? VirtualDisplayCapableController
            vdController?.resetTargetDisplayIdImmediate()
            if (wasVirtual) {
                vdController?.requestReleaseVirtualDisplayAsync()
            }
            _displaySessionState.value = VirtualDisplaySessionState(
                configuredMode = mode,
                activeMode = ExecutionDisplayMode.MAIN_SCREEN,
                displayId = VirtualDisplaySessionState.DEFAULT_DISPLAY_ID,
                fallbackReason = null,
            )
            _virtualDisplayPreviewFrame.value = null
        } else {
            _displaySessionState.update { current -> current.copy(configuredMode = mode) }
        }
    }

    /**
     * Resolves and prepares the target display before starting a task run (or Phone MCP session).
     * Never throws on ROM/Shizuku limitations — degrades cleanly to [ExecutionDisplayMode.MAIN_SCREEN]
     * with an explanatory [VirtualDisplaySessionState.fallbackReason].
     */
    suspend fun prepareDisplayForRun(
        requestedMode: ExecutionDisplayMode = _executionDisplayMode.value,
    ): VirtualDisplaySessionState {
        if (requestedMode == ExecutionDisplayMode.MAIN_SCREEN) {
            sessionGeneration.incrementAndGet()
            clearMidFlightGuards()
            resetVirtualTargetQuietly()
            val state = VirtualDisplaySessionState(
                configuredMode = requestedMode,
                activeMode = ExecutionDisplayMode.MAIN_SCREEN,
                displayId = VirtualDisplaySessionState.DEFAULT_DISPLAY_ID,
                fallbackReason = null,
            )
            _displaySessionState.value = state
            _virtualDisplayPreviewFrame.value = null
            return state
        }

        val vdController = shizukuController as? VirtualDisplayCapableController
        if (vdController == null) {
            return degradeToMainScreen(
                configuredMode = requestedMode,
                reason = "当前后端不支持虚拟屏，已自动回退至主屏无障碍模式",
            )
        }
        if (!safeIsAvailable(vdController)) {
            return degradeToMainScreen(
                configuredMode = requestedMode,
                reason = "Shizuku 未运行或未授权，已平滑回退至主屏无障碍模式",
            )
        }

        val result = try {
            vdController.ensureVirtualDisplay()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            VirtualDisplayCreateResult.Unavailable(t.message ?: t.javaClass.simpleName)
        }

        return when (result) {
            is VirtualDisplayCreateResult.Created -> {
                val alloc = result.allocation
                runQuietly { vdController.setTargetDisplayId(alloc.displayId) }
                sessionGeneration.incrementAndGet()
                clearMidFlightGuards()
                val state = VirtualDisplaySessionState(
                    configuredMode = requestedMode,
                    activeMode = ExecutionDisplayMode.VIRTUAL_DISPLAY,
                    displayId = alloc.displayId,
                    width = alloc.width,
                    height = alloc.height,
                    densityDpi = alloc.densityDpi,
                    fallbackReason = null,
                )
                _displaySessionState.value = state
                state
            }

            is VirtualDisplayCreateResult.Unavailable -> {
                degradeToMainScreen(
                    configuredMode = requestedMode,
                    reason = "后台虚拟屏创建失败（${result.reason}），已自动回退至主屏无障碍模式",
                )
            }
        }
    }

    suspend fun releaseVirtualDisplay() {
        sessionGeneration.incrementAndGet()
        clearMidFlightGuards()
        _virtualDisplayPreviewFrame.value = null
        _displaySessionState.value = VirtualDisplaySessionState(
            configuredMode = _executionDisplayMode.value,
            activeMode = ExecutionDisplayMode.MAIN_SCREEN,
            displayId = VirtualDisplaySessionState.DEFAULT_DISPLAY_ID,
            fallbackReason = null,
        )
        val vdController = shizukuController as? VirtualDisplayCapableController
        if (vdController != null) {
            vdController.resetTargetDisplayIdImmediate()
            withContext(NonCancellable) {
                runCatching { vdController.setTargetDisplayId(VirtualDisplaySessionState.DEFAULT_DISPLAY_ID) }
                runCatching { vdController.releaseVirtualDisplay() }
            }
        }
    }

    /**
     * Moves [packageName] from the background VirtualDisplay onto the physical main screen
     * (Display 0) so the user can handle login/payment/CAPTCHA/FLAG_SECURE manually.
     *
     * When a VirtualDisplay session is active and the app is successfully moved to Display 0,
     * this router also transitions the active display session back to [ExecutionDisplayMode.MAIN_SCREEN]
     * (Display 0) so subsequent screen captures and actions after takeover resume operate on the
     * main screen instead of the now-empty virtual display.
     */
    suspend fun bringAppToMainScreen(packageName: String): ActionResult {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return ActionResult.Failure("目标应用包名为空")
        val wasVirtual = isVirtualDisplaySessionActive()
        val wasInterrupted = isVirtualDisplayInterrupted()
        val configuredMode = _displaySessionState.value.configuredMode
        val vdController = shizukuController as? VirtualDisplayCapableController
        if (vdController != null && safeIsAvailable(vdController)) {
            val moved = try {
                vdController.bringAppToMainDisplay(pkg)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                ActionResult.Failure(t.message ?: t.javaClass.simpleName)
            }
            if (moved is ActionResult.Success) {
                if (wasVirtual || wasInterrupted) {
                    degradeToMainScreen(
                        configuredMode = configuredMode,
                        reason = "已将 $pkg 切回主屏供人工接管，后续步骤将在主屏继续执行",
                        requireMainScreenPerception = false,
                    )
                }
                return moved
            }
        }
        if (safeIsAvailable(accessibilityController)) {
            val opened = accessibilityController.openApp(pkg)
            if (opened is ActionResult.Success && (wasVirtual || wasInterrupted)) {
                degradeToMainScreen(
                    configuredMode = configuredMode,
                    reason = "已将 $pkg 切回主屏供人工接管，后续步骤将在主屏继续执行",
                    requireMainScreenPerception = false,
                )
            }
            return opened
        }
        return ActionResult.Failure("无法将 $pkg 切回主屏，请手动打开目标应用")
    }

    suspend fun refreshVirtualDisplayPreview(): ByteArray? {
        val gen = sessionGeneration.get()
        val session = _displaySessionState.value
        if (!session.isVirtualDisplayActive) {
            _virtualDisplayPreviewFrame.value = null
            return null
        }
        val vdController = shizukuController as? VirtualDisplayCapableController ?: return null
        if (!isVirtualDisplayHealthy(vdController, session.displayId)) {
            handleMidFlightVirtualDisplayLoss(
                configuredMode = session.configuredMode,
                reason = "Shizuku 连接中断",
            )
            return null
        }
        val frame = try {
            vdController.captureDisplayPreviewJpeg(session.displayId)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
        if (frame != null && frame.isNotEmpty()) {
            commitVirtualPreviewIfCurrent(gen, session.displayId, frame)
        }
        return frame
    }

    suspend fun activeBackend(): ControllerBackend {
        if (isVirtualDisplayInterrupted()) return _preferredBackend.value
        return resolveController().backendType
    }

    private fun clearMidFlightGuards() {
        midFlightGuard.set(MidFlightGuardState())
    }

    private fun isVirtualDisplayInterrupted(): Boolean =
        midFlightGuard.get().virtualDisplayInterruptedReason != null

    private fun markMainForegroundPerceived(expectedDegradedGeneration: Long) {
        midFlightGuard.updateAndGet { current ->
            if (!current.awaitingMainScreenPerception || current.degradedGeneration != expectedDegradedGeneration) {
                current
            } else {
                current.copy(
                    mainForegroundPerceived = true,
                    awaitingMainScreenPerception = !current.mainContentPerceived,
                )
            }
        }
    }

    private fun markMainContentPerceived(expectedDegradedGeneration: Long) {
        midFlightGuard.updateAndGet { current ->
            if (!current.awaitingMainScreenPerception || current.degradedGeneration != expectedDegradedGeneration) {
                current
            } else {
                current.copy(
                    mainContentPerceived = true,
                    awaitingMainScreenPerception = !current.mainForegroundPerceived,
                )
            }
        }
    }

    private suspend fun checkStrictVirtualDisplayBlock(reason: String): String? {
        midFlightGuard.get().virtualDisplayInterruptedReason?.let { return it }
        val session = _displaySessionState.value
        if (!session.isVirtualDisplayActive) return null
        val vdController = shizukuController as? VirtualDisplayCapableController
        if (isVirtualDisplayHealthy(vdController, session.displayId)) return null
        handleMidFlightVirtualDisplayLoss(
            configuredMode = session.configuredMode,
            reason = reason,
        )
        return midFlightGuard.get().virtualDisplayInterruptedReason
    }

    private fun isVirtualDisplaySessionActive(): Boolean =
        _displaySessionState.value.isVirtualDisplayActive

    private suspend fun isVirtualDisplayHealthy(
        vdController: VirtualDisplayCapableController?,
        expectedDisplayId: Int,
    ): Boolean {
        if (vdController == null || expectedDisplayId <= VirtualDisplaySessionState.DEFAULT_DISPLAY_ID) {
            return false
        }
        if (!safeIsAvailable(vdController)) return false
        return vdController.activeVirtualDisplayId() == expectedDisplayId
    }

    private fun commitVirtualPreviewIfCurrent(
        expectedGeneration: Long,
        expectedDisplayId: Int,
        frame: ByteArray,
    ) {
        if (sessionGeneration.get() != expectedGeneration) return
        val current = _displaySessionState.value
        if (!current.isVirtualDisplayActive || current.displayId != expectedDisplayId) return
        _virtualDisplayPreviewFrame.value = frame
        _displaySessionState.update { state ->
            if (sessionGeneration.get() == expectedGeneration &&
                state.isVirtualDisplayActive &&
                state.displayId == expectedDisplayId
            ) {
                state.copy(previewUpdatedAtMs = System.currentTimeMillis())
            } else {
                state
            }
        }
    }

    private suspend fun runQuietly(block: suspend () -> Unit) {
        try {
            block()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Best-effort helper; never swallow coroutine cancellation.
        }
    }

    private suspend fun resetVirtualTargetQuietly() {
        val vdController = shizukuController as? VirtualDisplayCapableController ?: return
        vdController.resetTargetDisplayIdImmediate()
        runQuietly { vdController.setTargetDisplayId(VirtualDisplaySessionState.DEFAULT_DISPLAY_ID) }
    }

    private suspend fun degradeToMainScreen(
        configuredMode: ExecutionDisplayMode,
        reason: String,
        requireMainScreenPerception: Boolean = false,
    ): VirtualDisplaySessionState {
        val gen = sessionGeneration.incrementAndGet()
        resetVirtualTargetQuietly()
        _virtualDisplayPreviewFrame.value = null
        if (requireMainScreenPerception) {
            midFlightGuard.set(
                MidFlightGuardState(
                    virtualDisplayInterruptedReason = null,
                    awaitingMainScreenPerception = true,
                    degradedGeneration = gen,
                    mainForegroundPerceived = false,
                    mainContentPerceived = false,
                ),
            )
        } else {
            clearMidFlightGuards()
        }
        val state = VirtualDisplaySessionState(
            configuredMode = configuredMode,
            activeMode = ExecutionDisplayMode.MAIN_SCREEN,
            displayId = VirtualDisplaySessionState.DEFAULT_DISPLAY_ID,
            fallbackReason = reason,
        )
        _displaySessionState.value = state
        return state
    }

    private suspend fun handleMidFlightVirtualDisplayLoss(
        configuredMode: ExecutionDisplayMode,
        reason: String,
    ): VirtualDisplaySessionState {
        if (configuredMode == ExecutionDisplayMode.VIRTUAL_DISPLAY) {
            val gen = sessionGeneration.incrementAndGet()
            resetVirtualTargetQuietly()
            _virtualDisplayPreviewFrame.value = null
            val interruptReason = "$reason，虚拟屏会话已中断，严禁自动回退并误触物理主屏"
            midFlightGuard.set(
                MidFlightGuardState(
                    virtualDisplayInterruptedReason = interruptReason,
                    awaitingMainScreenPerception = false,
                    degradedGeneration = gen,
                ),
            )
            val state = VirtualDisplaySessionState(
                configuredMode = configuredMode,
                activeMode = ExecutionDisplayMode.MAIN_SCREEN,
                displayId = VirtualDisplaySessionState.DEFAULT_DISPLAY_ID,
                fallbackReason = interruptReason,
            )
            _displaySessionState.value = state
            return state
        }
        return degradeToMainScreen(
            configuredMode = configuredMode,
            reason = "$reason，已自动降级至主屏无障碍模式（请先重新感知主屏后再执行操作）",
            requireMainScreenPerception = true,
        )
    }

    private fun controllerFor(backend: ControllerBackend): DeviceController = when (backend) {
        ControllerBackend.ACCESSIBILITY -> accessibilityController
        ControllerBackend.SHIZUKU -> shizukuController
    }

    private fun otherOf(backend: ControllerBackend): ControllerBackend = when (backend) {
        ControllerBackend.ACCESSIBILITY -> ControllerBackend.SHIZUKU
        ControllerBackend.SHIZUKU -> ControllerBackend.ACCESSIBILITY
    }

    private suspend fun resolveOrderedControllers(): Pair<DeviceController, DeviceController?> {
        val session = _displaySessionState.value
        if (session.isVirtualDisplayActive) {
            val vdController = shizukuController as? VirtualDisplayCapableController
            val virtualHealthy = isVirtualDisplayHealthy(vdController, session.displayId)
            val a11yOk = safeIsAvailable(accessibilityController)
            return if (virtualHealthy) {
                shizukuController to if (a11yOk) accessibilityController else null
            } else {
                handleMidFlightVirtualDisplayLoss(
                    configuredMode = session.configuredMode,
                    reason = "Shizuku 虚拟屏会话失效",
                )
                accessibilityController to null
            }
        }
        val preferred = controllerFor(_preferredBackend.value)
        val alternate = controllerFor(otherOf(_preferredBackend.value))
        val preferredOk = safeIsAvailable(preferred)
        val alternateOk = safeIsAvailable(alternate)
        return when {
            preferredOk && alternateOk -> preferred to alternate
            preferredOk -> preferred to null
            alternateOk -> alternate to null
            else -> preferred to null
        }
    }

    private suspend fun resolveController(): DeviceController = resolveOrderedControllers().first

    private suspend fun safeIsAvailable(controller: DeviceController): Boolean = try {
        controller.isAvailable()
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        false
    }

    private suspend fun executeActionWithFallback(
        action: suspend (DeviceController) -> ActionResult,
    ): ActionResult {
        checkStrictVirtualDisplayBlock("Shizuku 虚拟屏会话已断开")?.let { blockReason ->
            return ActionResult.Failure(blockReason)
        }
        if (midFlightGuard.get().awaitingMainScreenPerception) {
            return ActionResult.Failure(
                "Shizuku 虚拟屏已降级至主屏无障碍模式，请先重新感知主屏后再执行操作",
            )
        }
        val session = _displaySessionState.value
        if (session.isVirtualDisplayActive) {
            val vdController = shizukuController as? VirtualDisplayCapableController
            if (!isVirtualDisplayHealthy(vdController, session.displayId)) {
                handleMidFlightVirtualDisplayLoss(
                    configuredMode = session.configuredMode,
                    reason = "Shizuku 虚拟屏会话已断开",
                )
                val failureMessage = midFlightGuard.get().virtualDisplayInterruptedReason
                    ?: "Shizuku 虚拟屏已断开并降级至主屏无障碍模式，请先重新感知主屏后再执行操作"
                // Never replay stale VirtualDisplay-space coordinates/actions onto Display 0.
                return ActionResult.Failure(failureMessage)
            }
            val primaryResult = try {
                action(shizukuController)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                ActionResult.Failure(t.message ?: t.javaClass.simpleName)
            }
            if (primaryResult is ActionResult.Success) {
                return primaryResult
            }
            if (!isVirtualDisplayHealthy(vdController, session.displayId)) {
                val failureDetail = (primaryResult as? ActionResult.Failure)?.reason ?: "连接断开"
                handleMidFlightVirtualDisplayLoss(
                    configuredMode = session.configuredMode,
                    reason = "Shizuku 虚拟屏执行失败（$failureDetail）",
                )
            }
            // Even on failure, never silently replay VirtualDisplay coordinates onto physical Display 0.
            return primaryResult
        }

        val (primary, fallback) = resolveOrderedControllers()
        midFlightGuard.get().virtualDisplayInterruptedReason?.let { blockReason ->
            return ActionResult.Failure(blockReason)
        }
        if (midFlightGuard.get().awaitingMainScreenPerception) {
            return ActionResult.Failure(
                "Shizuku 虚拟屏已降级至主屏无障碍模式，请先重新感知主屏后再执行操作",
            )
        }
        val primaryResult = try {
            action(primary)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            ActionResult.Failure(t.message ?: t.javaClass.simpleName)
        }
        if (primaryResult is ActionResult.Success || fallback == null) {
            return primaryResult
        }
        if (!safeIsAvailable(fallback)) {
            return primaryResult
        }
        return try {
            val fallbackResult = action(fallback)
            if (fallbackResult is ActionResult.Success) {
                fallbackResult
            } else {
                primaryResult
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            primaryResult
        }
    }

    override suspend fun isAvailable(): Boolean =
        safeIsAvailable(accessibilityController) || safeIsAvailable(shizukuController)

    override suspend fun getDisplaySize(): Pair<Int, Int> {
        if (checkStrictVirtualDisplayBlock("Shizuku 虚拟屏会话失效") != null) {
            return 0 to 0
        }
        return resolveController().getDisplaySize()
    }

    override suspend fun getForegroundApp(): ForegroundAppInfo? =
        getForegroundApp(includeOwnApp = false)

    override suspend fun getForegroundApp(includeOwnApp: Boolean): ForegroundAppInfo? {
        val session = _displaySessionState.value
        val wasVirtual = session.isVirtualDisplayActive
        if (checkStrictVirtualDisplayBlock("Shizuku 虚拟屏会话失效") != null) {
            return null
        }
        val guardBefore = midFlightGuard.get()
        val (primary, fallback) = resolveOrderedControllers()
        if (isVirtualDisplayInterrupted()) {
            return null
        }
        var primarySucceeded = false
        val first = try {
            val result = primary.getForegroundApp(includeOwnApp)
            primarySucceeded = true
            result
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
        if (first != null || fallback == null || !safeIsAvailable(fallback)) {
            if (!wasVirtual && primarySucceeded && safeIsAvailable(primary)) {
                markMainForegroundPerceived(guardBefore.degradedGeneration)
            }
            return first
        }
        val vdController = shizukuController as? VirtualDisplayCapableController
        // When virtual display is healthy & active, don't leak main screen foreground app unless Shizuku died.
        if (wasVirtual && primary === shizukuController) {
            if (isVirtualDisplayHealthy(vdController, session.displayId)) {
                return null
            }
            handleMidFlightVirtualDisplayLoss(
                configuredMode = session.configuredMode,
                reason = "Shizuku 虚拟屏会话失效",
            )
            if (isVirtualDisplayInterrupted()) {
                return null
            }
        }
        return try {
            val second = fallback.getForegroundApp(includeOwnApp)
            if (!wasVirtual) {
                markMainForegroundPerceived(guardBefore.degradedGeneration)
            }
            second
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    override suspend fun listInstalledApps(query: String?): List<InstalledAppInfo> {
        if (checkStrictVirtualDisplayBlock("Shizuku 虚拟屏会话失效") != null) {
            return emptyList()
        }
        return resolveController().listInstalledApps(query)
    }

    override suspend fun dumpUiNodes(): List<RawUiNode> =
        dumpUiNodes(includeOwnApp = false)

    override suspend fun dumpUiNodes(includeOwnApp: Boolean): List<RawUiNode> {
        val session = _displaySessionState.value
        val wasVirtual = session.isVirtualDisplayActive
        if (checkStrictVirtualDisplayBlock("Shizuku 虚拟屏会话失效") != null) {
            return emptyList()
        }
        val guardBefore = midFlightGuard.get()
        val (primary, fallback) = resolveOrderedControllers()
        if (isVirtualDisplayInterrupted()) {
            return emptyList()
        }
        var primarySucceeded = false
        val first = try {
            val result = primary.dumpUiNodes(includeOwnApp)
            primarySucceeded = true
            result
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emptyList()
        }
        if (first.isNotEmpty() || fallback == null || !safeIsAvailable(fallback)) {
            if (!wasVirtual && primarySucceeded && safeIsAvailable(primary)) {
                markMainContentPerceived(guardBefore.degradedGeneration)
            }
            return first
        }
        val vdController = shizukuController as? VirtualDisplayCapableController
        if (wasVirtual && primary === shizukuController) {
            if (isVirtualDisplayHealthy(vdController, session.displayId)) {
                return emptyList()
            }
            handleMidFlightVirtualDisplayLoss(
                configuredMode = session.configuredMode,
                reason = "Shizuku 虚拟屏会话失效",
            )
            if (isVirtualDisplayInterrupted()) {
                return emptyList()
            }
        }
        return try {
            val second = fallback.dumpUiNodes(includeOwnApp)
            if (!wasVirtual) {
                markMainContentPerceived(guardBefore.degradedGeneration)
            }
            second
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emptyList()
        }
    }

    override suspend fun takeScreenshot(): ScreenshotResult {
        val gen = sessionGeneration.get()
        val session = _displaySessionState.value
        val wasVirtual = session.isVirtualDisplayActive
        checkStrictVirtualDisplayBlock("Shizuku 截屏连接中断")?.let { blockReason ->
            _virtualDisplayPreviewFrame.value = null
            return ScreenshotResult.Error(blockReason)
        }
        val guardBefore = midFlightGuard.get()
        val (primary, fallback) = resolveOrderedControllers()
        midFlightGuard.get().virtualDisplayInterruptedReason?.let { blockReason ->
            _virtualDisplayPreviewFrame.value = null
            return ScreenshotResult.Error(blockReason)
        }
        val first = try {
            primary.takeScreenshot()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            ScreenshotResult.Error(t.message ?: t.javaClass.simpleName)
        }
        if (first is ScreenshotResult.Success) {
            if (wasVirtual && primary === shizukuController) {
                commitVirtualPreviewIfCurrent(gen, session.displayId, first.imageBytes)
            } else if (!wasVirtual) {
                markMainContentPerceived(guardBefore.degradedGeneration)
            }
            return first
        }
        // Never bypass SecureScreenBlocked — FLAG_SECURE must immediately trigger human takeover.
        if (first is ScreenshotResult.SecureScreenBlocked || fallback == null) {
            return first
        }
        val vdController = shizukuController as? VirtualDisplayCapableController
        if (wasVirtual && primary === shizukuController) {
            if (!isVirtualDisplayHealthy(vdController, session.displayId)) {
                handleMidFlightVirtualDisplayLoss(
                    configuredMode = session.configuredMode,
                    reason = "Shizuku 截屏连接中断",
                )
                midFlightGuard.get().virtualDisplayInterruptedReason?.let { blockReason ->
                    _virtualDisplayPreviewFrame.value = null
                    return ScreenshotResult.Error(blockReason)
                }
            } else {
                // Virtual display is still alive; don't screenshot Display 0 into a virtual-display task.
                return first
            }
        }
        if (!safeIsAvailable(fallback)) {
            return first
        }
        return try {
            val second = fallback.takeScreenshot()
            if (second is ScreenshotResult.Success) {
                if (!wasVirtual) {
                    markMainContentPerceived(guardBefore.degradedGeneration)
                }
                second
            } else if (second is ScreenshotResult.SecureScreenBlocked) {
                second
            } else {
                first
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            first
        }
    }

    override suspend fun click(x: Int, y: Int): ActionResult =
        executeActionWithFallback { it.click(x, y) }

    override suspend fun longPress(x: Int, y: Int, durationMs: Long): ActionResult =
        executeActionWithFallback { it.longPress(x, y, durationMs) }

    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult =
        executeActionWithFallback { it.swipe(x1, y1, x2, y2, durationMs) }

    override suspend fun inputText(text: String, targetNodeKey: String?, submit: Boolean): ActionResult =
        executeActionWithFallback { it.inputText(text, targetNodeKey, submit) }

    override suspend fun pressKey(key: SystemKey): ActionResult =
        executeActionWithFallback { it.pressKey(key) }

    override suspend fun openApp(packageName: String): ActionResult =
        executeActionWithFallback { it.openApp(packageName) }

    override suspend fun openUrl(url: String): ActionResult =
        executeActionWithFallback { it.openUrl(url) }

    override suspend fun waitForUiStable(minDelayMs: Long, quietWindowMs: Long, maxTimeoutMs: Long) {
        if (checkStrictVirtualDisplayBlock("Shizuku 虚拟屏会话失效") != null) {
            return
        }
        resolveController().waitForUiStable(minDelayMs, quietWindowMs, maxTimeoutMs)
    }
}
