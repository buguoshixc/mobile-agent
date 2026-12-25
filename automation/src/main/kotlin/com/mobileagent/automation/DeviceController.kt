package com.mobileagent.automation

import com.mobileagent.core.model.ForegroundAppInfo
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
 * 统一跨 App 操屏控制抽象（Milestone 1 建立接口骨架，Milestone 2 实现 Accessibility 与 Shizuku 后端）。
 */
interface DeviceController {
    val backendType: ControllerBackend
    suspend fun isAvailable(): Boolean
    suspend fun getForegroundApp(): ForegroundAppInfo?
    suspend fun dumpUiNodes(): List<RawUiNode>
    suspend fun takeScreenshot(): ScreenshotResult
    suspend fun click(x: Int, y: Int): ActionResult
    suspend fun longPress(x: Int, y: Int, durationMs: Long = 600L): ActionResult
    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = 350L): ActionResult
    suspend fun inputText(text: String, targetNodeKey: String? = null): ActionResult
    suspend fun pressKey(key: SystemKey): ActionResult
    suspend fun openApp(packageName: String): ActionResult
}

/**
 * Milestone 1 占位实现：表明 GUI 操屏能力尚未启用，引导优先使用 MCP 工具。
 */
class NoOpDeviceController(
    override val backendType: ControllerBackend = ControllerBackend.ACCESSIBILITY,
) : DeviceController {
    private val unavailable = ActionResult.Failure("GUI 操屏后端尚未启用（将在 Milestone 2 中实现）")

    override suspend fun isAvailable(): Boolean = false
    override suspend fun getForegroundApp(): ForegroundAppInfo? = null
    override suspend fun dumpUiNodes(): List<RawUiNode> = emptyList()
    override suspend fun takeScreenshot(): ScreenshotResult =
        ScreenshotResult.Error("GUI 截屏能力尚未启用（Milestone 2）")

    override suspend fun click(x: Int, y: Int): ActionResult = unavailable
    override suspend fun longPress(x: Int, y: Int, durationMs: Long): ActionResult = unavailable
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult = unavailable
    override suspend fun inputText(text: String, targetNodeKey: String?): ActionResult = unavailable
    override suspend fun pressKey(key: SystemKey): ActionResult = unavailable
    override suspend fun openApp(packageName: String): ActionResult = unavailable
}
