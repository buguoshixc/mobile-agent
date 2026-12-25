package com.mobileagent.core.model

import kotlinx.serialization.Serializable

/**
 * Execution display mode for GUI automation runs.
 * - [MAIN_SCREEN]: Always operate on the physical main display (Display 0).
 * - [VIRTUAL_DISPLAY]: Prefer an isolated Shizuku-managed headless VirtualDisplay so the user
 *   can keep using the main screen undisturbed; automatically degrades to [MAIN_SCREEN] with a
 *   diagnostic reason if Shizuku or the ROM blocks virtual display creation.
 * - [AUTO]: Automatically use a Shizuku virtual display when Shizuku is ready and supported,
 *   otherwise smoothly execute on [MAIN_SCREEN].
 */
@Serializable
enum class ExecutionDisplayMode {
    MAIN_SCREEN,
    VIRTUAL_DISPLAY,
    AUTO;

    fun displayName(): String = when (this) {
        MAIN_SCREEN -> "主屏模式"
        VIRTUAL_DISPLAY -> "后台虚拟屏"
        AUTO -> "自动 (优先虚拟屏)"
    }
}

/**
 * Live runtime status of the display target backing an automation run.
 */
@Serializable
data class VirtualDisplaySessionState(
    val configuredMode: ExecutionDisplayMode = ExecutionDisplayMode.MAIN_SCREEN,
    val activeMode: ExecutionDisplayMode = ExecutionDisplayMode.MAIN_SCREEN,
    val displayId: Int = DEFAULT_DISPLAY_ID,
    val width: Int = 0,
    val height: Int = 0,
    val densityDpi: Int = 0,
    val fallbackReason: String? = null,
    val previewUpdatedAtMs: Long = 0L,
) {
    val isVirtualDisplayActive: Boolean
        get() = activeMode == ExecutionDisplayMode.VIRTUAL_DISPLAY && displayId > DEFAULT_DISPLAY_ID

    companion object {
        const val DEFAULT_DISPLAY_ID = 0
    }
}
