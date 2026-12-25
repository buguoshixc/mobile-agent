package com.mobileagent.automation

import com.mobileagent.automation.accessibility.AccessibilityDeviceController
import com.mobileagent.automation.shizuku.ShizukuDeviceController
import com.mobileagent.core.model.ForegroundAppInfo
import com.mobileagent.core.model.InstalledAppInfo
import com.mobileagent.core.model.RawUiNode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Routes every [DeviceController] call to the preferred backend when it is available and to the
 * other backend otherwise. Falls back to the preferred backend when neither is available so
 * operations report the preferred backend's error messages.
 */
class DeviceControllerRouter(
    private val accessibilityController: AccessibilityDeviceController,
    private val shizukuController: ShizukuDeviceController,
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

    private suspend fun resolveController(): DeviceController {
        val preferred = controllerFor(_preferredBackend.value)
        if (preferred.isAvailable()) return preferred
        val fallback = controllerFor(otherOf(_preferredBackend.value))
        if (fallback.isAvailable()) return fallback
        return preferred
    }

    override suspend fun isAvailable(): Boolean =
        accessibilityController.isAvailable() || shizukuController.isAvailable()

    override suspend fun getDisplaySize(): Pair<Int, Int> = resolveController().getDisplaySize()

    override suspend fun getForegroundApp(): ForegroundAppInfo? = resolveController().getForegroundApp()

    override suspend fun listInstalledApps(query: String?): List<InstalledAppInfo> =
        resolveController().listInstalledApps(query)

    override suspend fun dumpUiNodes(): List<RawUiNode> = resolveController().dumpUiNodes()

    override suspend fun takeScreenshot(): ScreenshotResult = resolveController().takeScreenshot()

    override suspend fun click(x: Int, y: Int): ActionResult = resolveController().click(x, y)

    override suspend fun longPress(x: Int, y: Int, durationMs: Long): ActionResult =
        resolveController().longPress(x, y, durationMs)

    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult =
        resolveController().swipe(x1, y1, x2, y2, durationMs)

    override suspend fun inputText(text: String, targetNodeKey: String?, submit: Boolean): ActionResult =
        resolveController().inputText(text, targetNodeKey, submit)

    override suspend fun pressKey(key: SystemKey): ActionResult = resolveController().pressKey(key)

    override suspend fun openApp(packageName: String): ActionResult = resolveController().openApp(packageName)

    override suspend fun waitForUiStable(minDelayMs: Long, quietWindowMs: Long, maxTimeoutMs: Long) {
        resolveController().waitForUiStable(minDelayMs, quietWindowMs, maxTimeoutMs)
    }
}
