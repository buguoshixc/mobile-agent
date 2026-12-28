package com.mobileagent.core.agent.device

import com.mobileagent.core.model.CompactUiNode
import com.mobileagent.core.model.InstalledAppInfo
import com.mobileagent.core.model.ScreenState

data class DeviceActionOutcome(
    val success: Boolean,
    val message: String,
    val updatedScreen: ScreenState? = null,
)

interface DeviceAutomationGateway {
    suspend fun isAvailable(): Boolean

    suspend fun captureScreen(
        includeVisual: Boolean = false,
        forceVisual: Boolean = false,
        runId: String? = null,
        stepIndex: Int? = null,
    ): ScreenState

    suspend fun captureDiagnosticScreen(): ScreenState = captureScreen(includeVisual = false)

    suspend fun listApps(query: String? = null): List<InstalledAppInfo>

    suspend fun openApp(packageName: String): DeviceActionOutcome

    suspend fun openUrl(url: String): DeviceActionOutcome =
        DeviceActionOutcome(false, "当前网关不支持打开链接")

    suspend fun clickNode(nodeId: Int): DeviceActionOutcome

    suspend fun clickPoint(normX: Int, normY: Int): DeviceActionOutcome

    suspend fun longPress(
        nodeId: Int? = null,
        normX: Int? = null,
        normY: Int? = null,
        durationMs: Long = 600L,
    ): DeviceActionOutcome

    suspend fun inputText(
        text: String,
        nodeId: Int? = null,
        submit: Boolean = false,
    ): DeviceActionOutcome

    suspend fun swipe(
        direction: String? = null,
        startX: Int? = null,
        startY: Int? = null,
        endX: Int? = null,
        endY: Int? = null,
        durationMs: Long = 350L,
    ): DeviceActionOutcome

    suspend fun navigate(action: String): DeviceActionOutcome

    suspend fun waitSeconds(seconds: Double): DeviceActionOutcome

    fun getLatestScreenState(): ScreenState?

    fun updateRunContext(runId: String?, stepIndex: Int?) = Unit

    fun resolveNodeById(nodeId: Int): CompactUiNode?

    fun resolveNodeAtNormalizedPoint(normX: Int, normY: Int): CompactUiNode?
}
