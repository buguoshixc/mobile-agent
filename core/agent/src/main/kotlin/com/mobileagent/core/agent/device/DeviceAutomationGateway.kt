package com.mobileagent.core.agent.device

import com.mobileagent.core.model.CompactUiNode
import com.mobileagent.core.model.InstalledAppInfo
import com.mobileagent.core.model.ScreenState

data class DeviceActionOutcome(
    val success: Boolean,
    val message: String,
    val updatedScreen: ScreenState? = null,
)

data class ScrollToTextOutcome(
    val success: Boolean,
    val found: Boolean,
    val message: String,
    val matchedNodeId: Int? = null,
    val matchedLabel: String? = null,
    val swipesPerformed: Int = 0,
    val reachedEdge: Boolean = false,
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

    /**
     * Deterministically scrolls on-device without burning extra LLM turns until [text] appears
     * in the current pruned UI tree, a scroll edge is reached, a `FLAG_SECURE` screen appears,
     * or [maxSwipes] is exhausted.
     */
    suspend fun scrollToText(
        text: String,
        direction: String = "up",
        maxSwipes: Int = 5,
    ): ScrollToTextOutcome {
        val query = text.trim()
        if (query.isEmpty()) {
            return ScrollToTextOutcome(
                success = false,
                found = false,
                message = "目标文本不能为空",
            )
        }
        val clampedSwipes = maxSwipes.coerceIn(1, 8)
        val normalizedDir = direction.trim().lowercase().ifEmpty { "up" }

        fun findMatch(screen: ScreenState): CompactUiNode? {
            val matches = screen.compactNodes.filter { node ->
                node.label.contains(query, ignoreCase = true)
            }
            if (matches.isEmpty()) return null
            return matches.firstOrNull { it.isInteractive && it.label.equals(query, ignoreCase = true) }
                ?: matches.firstOrNull { it.isInteractive }
                ?: matches.first()
        }

        var currentScreen = getLatestScreenState() ?: captureScreen(includeVisual = false)
        if (currentScreen.isSecureScreen) {
            return ScrollToTextOutcome(
                success = false,
                found = false,
                message = "当前界面受 FLAG_SECURE 保护，停止滚动等待人工接管",
                updatedScreen = currentScreen,
            )
        }
        findMatch(currentScreen)?.let { hit ->
            return ScrollToTextOutcome(
                success = true,
                found = true,
                message = "当前界面已找到包含「$query」的元素 #${hit.nodeId}（${hit.label}）",
                matchedNodeId = hit.nodeId,
                matchedLabel = hit.label,
                swipesPerformed = 0,
                updatedScreen = currentScreen,
            )
        }

        var unchangedStreak = 0
        var lastSignature = currentScreen.screenSignature
        var performed = 0

        for (attempt in 1..clampedSwipes) {
            val swipeOutcome = swipe(direction = normalizedDir, durationMs = 380L)
            if (!swipeOutcome.success) {
                return ScrollToTextOutcome(
                    success = false,
                    found = false,
                    message = "第 $attempt 次滚动失败：${swipeOutcome.message}",
                    swipesPerformed = performed,
                    updatedScreen = swipeOutcome.updatedScreen ?: currentScreen,
                )
            }
            performed = attempt
            currentScreen = swipeOutcome.updatedScreen ?: captureScreen(includeVisual = false)

            if (currentScreen.isSecureScreen) {
                return ScrollToTextOutcome(
                    success = false,
                    found = false,
                    message = "滚动过程中遇到 FLAG_SECURE 安全界面，停止滚动等待人工接管",
                    swipesPerformed = performed,
                    updatedScreen = currentScreen,
                )
            }

            findMatch(currentScreen)?.let { hit ->
                return ScrollToTextOutcome(
                    success = true,
                    found = true,
                    message = "向 $normalizedDir 滚动 $performed 次后找到「${hit.label}」（节点 #${hit.nodeId}）",
                    matchedNodeId = hit.nodeId,
                    matchedLabel = hit.label,
                    swipesPerformed = performed,
                    updatedScreen = currentScreen,
                )
            }

            val sig = currentScreen.screenSignature
            if (sig.isNotBlank() && sig == lastSignature) {
                unchangedStreak++
                if (unchangedStreak >= 2) {
                    return ScrollToTextOutcome(
                        success = true,
                        found = false,
                        message = "已滚动至列表边界（向 $normalizedDir 滚动 $performed 次），未找到包含「$query」的元素",
                        swipesPerformed = performed,
                        reachedEdge = true,
                        updatedScreen = currentScreen,
                    )
                }
            } else {
                unchangedStreak = 0
                lastSignature = sig
            }
        }

        return ScrollToTextOutcome(
            success = true,
            found = false,
            message = "向 $normalizedDir 滚动 $performed 次后仍未找到包含「$query」的元素",
            swipesPerformed = performed,
            reachedEdge = false,
            updatedScreen = currentScreen,
        )
    }

    suspend fun navigate(action: String): DeviceActionOutcome

    suspend fun waitSeconds(seconds: Double): DeviceActionOutcome

    fun getLatestScreenState(): ScreenState?

    fun updateRunContext(runId: String?, stepIndex: Int?) = Unit

    fun resolveNodeById(nodeId: Int): CompactUiNode?

    fun resolveNodeAtNormalizedPoint(normX: Int, normY: Int): CompactUiNode?
}
