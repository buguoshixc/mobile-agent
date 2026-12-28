package com.mobileagent.automation

import com.mobileagent.core.model.ForegroundAppInfo
import com.mobileagent.core.model.InstalledAppInfo
import com.mobileagent.core.model.RawUiNode

enum class ControllerBackend {
    ACCESSIBILITY,
    SHIZUKU,
}

enum class SystemKey {
    BACK,
    HOME,
    RECENTS,
}

sealed interface ActionResult {
    data object Success : ActionResult
    data class Failure(val reason: String) : ActionResult
}

sealed interface ScreenshotResult {
    data class Success(
        val width: Int,
        val height: Int,
        val imageBytes: ByteArray,
        val mimeType: String = "image/jpeg",
    ) : ScreenshotResult {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Success) return false
            return width == other.width &&
                height == other.height &&
                mimeType == other.mimeType &&
                imageBytes.contentEquals(other.imageBytes)
        }

        override fun hashCode(): Int {
            var result = width
            result = 31 * result + height
            result = 31 * result + mimeType.hashCode()
            result = 31 * result + imageBytes.contentHashCode()
            return result
        }
    }

    data object SecureScreenBlocked : ScreenshotResult
    data class Error(val reason: String) : ScreenshotResult
}

/**
 * Coordinates hiding/disabling touches on the floating overlay while taking screenshots
 * or dispatching touch gestures so the agent never captures or clicks its own UI.
 */
interface OverlayAvoidanceController {
    suspend fun <T> withHiddenForAction(block: suspend () -> T): T
}

object NoOpOverlayAvoidanceController : OverlayAvoidanceController {
    override suspend fun <T> withHiddenForAction(block: suspend () -> T): T = block()
}

/**
 * Unified cross-app GUI automation control abstraction supporting Accessibility (default)
 * and Shizuku UserService (optional enhanced) backends.
 */
interface DeviceController {
    val backendType: ControllerBackend
    suspend fun isAvailable(): Boolean
    suspend fun getDisplaySize(): Pair<Int, Int>
    suspend fun getForegroundApp(): ForegroundAppInfo?
    suspend fun getForegroundApp(includeOwnApp: Boolean): ForegroundAppInfo? = getForegroundApp()
    suspend fun listInstalledApps(query: String? = null): List<InstalledAppInfo>
    suspend fun dumpUiNodes(): List<RawUiNode>
    suspend fun dumpUiNodes(includeOwnApp: Boolean): List<RawUiNode> = dumpUiNodes()
    suspend fun takeScreenshot(): ScreenshotResult
    suspend fun click(x: Int, y: Int): ActionResult
    suspend fun longPress(x: Int, y: Int, durationMs: Long = 600L): ActionResult
    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = 350L): ActionResult
    suspend fun inputText(text: String, targetNodeKey: String? = null, submit: Boolean = false): ActionResult
    suspend fun pressKey(key: SystemKey): ActionResult
    suspend fun openApp(packageName: String): ActionResult
    suspend fun openUrl(url: String): ActionResult = ActionResult.Failure("当前操屏后端不支持打开 URL")
    suspend fun waitForUiStable(
        minDelayMs: Long = 400L,
        quietWindowMs: Long = 350L,
        maxTimeoutMs: Long = 2500L,
    )
}

class NoOpDeviceController(
    override val backendType: ControllerBackend = ControllerBackend.ACCESSIBILITY,
) : DeviceController {
    private val unavailable = ActionResult.Failure("GUI 操屏后端尚未启用")

    override suspend fun isAvailable(): Boolean = false
    override suspend fun getDisplaySize(): Pair<Int, Int> = 1080 to 2400
    override suspend fun getForegroundApp(): ForegroundAppInfo? = null
    override suspend fun listInstalledApps(query: String?): List<InstalledAppInfo> = emptyList()
    override suspend fun dumpUiNodes(): List<RawUiNode> = emptyList()
    override suspend fun takeScreenshot(): ScreenshotResult =
        ScreenshotResult.Error("GUI 截屏能力尚未启用")

    override suspend fun click(x: Int, y: Int): ActionResult = unavailable
    override suspend fun longPress(x: Int, y: Int, durationMs: Long): ActionResult = unavailable
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult = unavailable
    override suspend fun inputText(text: String, targetNodeKey: String?, submit: Boolean): ActionResult = unavailable
    override suspend fun pressKey(key: SystemKey): ActionResult = unavailable
    override suspend fun openApp(packageName: String): ActionResult = unavailable
    override suspend fun openUrl(url: String): ActionResult = unavailable
    override suspend fun waitForUiStable(minDelayMs: Long, quietWindowMs: Long, maxTimeoutMs: Long) = Unit
}
