package com.mobileagent.automation

import com.mobileagent.core.model.ForegroundAppInfo
import com.mobileagent.core.model.InstalledAppInfo
import com.mobileagent.core.model.RawUiNode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Routes every [DeviceController] call to the preferred backend when it is available and smoothly
 * falls back to the alternate backend if the preferred backend is unavailable or fails mid-flight
 * (e.g. Shizuku daemon dies or UserService fails to bind while Accessibility is healthy).
 */
class DeviceControllerRouter(
    private val accessibilityController: DeviceController,
    private val shizukuController: DeviceController,
) : DeviceController {
    private val _preferredBackend = MutableStateFlow(ControllerBackend.ACCESSIBILITY)
    val preferredBackend: StateFlow<ControllerBackend> = _preferredBackend.asStateFlow()

    /**
     * The configured preferred backend. Use [activeBackend] to know which backend is actually
     * serving requests right now.
     */
    override val backendType: ControllerBackend
        get() = _preferredBackend.value

    fun setPreferredBackend(backend: ControllerBackend) {
        _preferredBackend.value = backend
    }

    suspend fun activeBackend(): ControllerBackend = resolveController().backendType

    private fun controllerFor(backend: ControllerBackend): DeviceController = when (backend) {
        ControllerBackend.ACCESSIBILITY -> accessibilityController
        ControllerBackend.SHIZUKU -> shizukuController
    }

    private fun otherOf(backend: ControllerBackend): ControllerBackend = when (backend) {
        ControllerBackend.ACCESSIBILITY -> ControllerBackend.SHIZUKU
        ControllerBackend.SHIZUKU -> ControllerBackend.ACCESSIBILITY
    }

    private suspend fun resolveOrderedControllers(): Pair<DeviceController, DeviceController?> {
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
        val (primary, fallback) = resolveOrderedControllers()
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
            if (fallbackResult is ActionResult.Success) fallbackResult else primaryResult
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            primaryResult
        }
    }

    override suspend fun isAvailable(): Boolean =
        safeIsAvailable(accessibilityController) || safeIsAvailable(shizukuController)

    override suspend fun getDisplaySize(): Pair<Int, Int> = resolveController().getDisplaySize()

    override suspend fun getForegroundApp(): ForegroundAppInfo? =
        getForegroundApp(includeOwnApp = false)

    override suspend fun getForegroundApp(includeOwnApp: Boolean): ForegroundAppInfo? {
        val (primary, fallback) = resolveOrderedControllers()
        val first = try {
            primary.getForegroundApp(includeOwnApp)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
        if (first != null || fallback == null || !safeIsAvailable(fallback)) return first
        return try {
            fallback.getForegroundApp(includeOwnApp)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    override suspend fun listInstalledApps(query: String?): List<InstalledAppInfo> =
        resolveController().listInstalledApps(query)

    override suspend fun dumpUiNodes(): List<RawUiNode> =
        dumpUiNodes(includeOwnApp = false)

    override suspend fun dumpUiNodes(includeOwnApp: Boolean): List<RawUiNode> {
        val (primary, fallback) = resolveOrderedControllers()
        val first = try {
            primary.dumpUiNodes(includeOwnApp)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emptyList()
        }
        if (first.isNotEmpty() || fallback == null || !safeIsAvailable(fallback)) return first
        return try {
            fallback.dumpUiNodes(includeOwnApp)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emptyList()
        }
    }

    override suspend fun takeScreenshot(): ScreenshotResult {
        val (primary, fallback) = resolveOrderedControllers()
        val first = try {
            primary.takeScreenshot()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            ScreenshotResult.Error(t.message ?: t.javaClass.simpleName)
        }
        // Never bypass SecureScreenBlocked — FLAG_SECURE must immediately trigger human takeover.
        if (first is ScreenshotResult.Success || first is ScreenshotResult.SecureScreenBlocked || fallback == null) {
            return first
        }
        if (!safeIsAvailable(fallback)) {
            return first
        }
        return try {
            val second = fallback.takeScreenshot()
            if (second is ScreenshotResult.Success || second is ScreenshotResult.SecureScreenBlocked) {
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

    override suspend fun waitForUiStable(minDelayMs: Long, quietWindowMs: Long, maxTimeoutMs: Long) {
        resolveController().waitForUiStable(minDelayMs, quietWindowMs, maxTimeoutMs)
    }
}
