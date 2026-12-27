package com.mobileagent.automation

import com.mobileagent.core.model.VirtualDisplaySessionState

data class VirtualDisplayAllocation(
    val displayId: Int,
    val width: Int,
    val height: Int,
    val densityDpi: Int,
)

sealed interface VirtualDisplayCreateResult {
    data class Created(val allocation: VirtualDisplayAllocation) : VirtualDisplayCreateResult
    data class Unavailable(val reason: String) : VirtualDisplayCreateResult
}

/**
 * Extended [DeviceController] capability for backends (such as Shizuku) that can create and drive
 * an isolated headless Android VirtualDisplay while the user continues using Display 0.
 */
interface VirtualDisplayCapableController : DeviceController {
    suspend fun ensureVirtualDisplay(
        name: String = DEFAULT_VIRTUAL_DISPLAY_NAME,
        width: Int = DEFAULT_VIRTUAL_DISPLAY_WIDTH,
        height: Int = DEFAULT_VIRTUAL_DISPLAY_HEIGHT,
        densityDpi: Int = DEFAULT_VIRTUAL_DISPLAY_DPI,
    ): VirtualDisplayCreateResult

    suspend fun releaseVirtualDisplay(): Boolean

    fun activeVirtualDisplayId(): Int?

    suspend fun setTargetDisplayId(displayId: Int)

    fun resetTargetDisplayIdImmediate() = Unit

    fun requestReleaseVirtualDisplayAsync() = Unit

    suspend fun bringAppToMainDisplay(packageName: String): ActionResult

    suspend fun captureDisplayPreviewJpeg(displayId: Int): ByteArray?

    companion object {
        const val DEFAULT_DISPLAY_ID = VirtualDisplaySessionState.DEFAULT_DISPLAY_ID
        const val DEFAULT_VIRTUAL_DISPLAY_NAME = "MobileAgentVirtualDisplay"
        const val DEFAULT_VIRTUAL_DISPLAY_WIDTH = 720
        const val DEFAULT_VIRTUAL_DISPLAY_HEIGHT = 1600
        const val DEFAULT_VIRTUAL_DISPLAY_DPI = 320
    }
}
