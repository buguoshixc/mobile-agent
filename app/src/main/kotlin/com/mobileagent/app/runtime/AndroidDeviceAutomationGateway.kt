package com.mobileagent.app.runtime

import com.mobileagent.automation.ActionResult
import com.mobileagent.automation.DeviceController
import com.mobileagent.automation.SystemKey
import com.mobileagent.automation.perception.HybridScreenPerceptor
import com.mobileagent.core.agent.device.DeviceActionOutcome
import com.mobileagent.core.agent.device.DeviceAutomationGateway
import com.mobileagent.core.model.CompactUiNode
import com.mobileagent.core.model.InstalledAppInfo
import com.mobileagent.core.model.ScreenState
import com.mobileagent.core.model.SomCoordinateMapper
import kotlinx.coroutines.delay

/**
 * Bridges the Android [DeviceController] + [HybridScreenPerceptor] pipeline to the pure-Kotlin
 * [DeviceAutomationGateway] consumed by `device.*` Agent tools.
 */
class AndroidDeviceAutomationGateway(
    private val deviceController: DeviceController,
    private val perceptor: HybridScreenPerceptor,
) : DeviceAutomationGateway {

    @Volatile
    private var latestScreen: ScreenState? = null

    @Volatile
    private var activeRunId: String? = null

    @Volatile
    private var activeStepIndex: Int? = null

    override fun updateRunContext(runId: String?, stepIndex: Int?) {
        activeRunId = runId
        activeStepIndex = stepIndex
    }

    override suspend fun isAvailable(): Boolean = deviceController.isAvailable()

    override suspend fun captureScreen(
        includeVisual: Boolean,
        forceVisual: Boolean,
        runId: String?,
        stepIndex: Int?,
    ): ScreenState {
        val screen = perceptor.captureScreen(
            includeVisual = includeVisual,
            forceVisual = forceVisual,
            runId = runId ?: activeRunId,
            stepIndex = stepIndex ?: activeStepIndex,
        )
        latestScreen = screen
        return screen
    }

    override suspend fun captureDiagnosticScreen(): ScreenState {
        return perceptor.captureScreen(
            includeVisual = false,
            forceVisual = false,
            includeOwnApp = true,
        )
    }

    override suspend fun listApps(query: String?): List<InstalledAppInfo> =
        deviceController.listInstalledApps(query)

    override suspend fun openApp(packageName: String): DeviceActionOutcome {
        return when (val result = deviceController.openApp(packageName)) {
            is ActionResult.Success -> {
                val screen = captureScreen(includeVisual = false)
                DeviceActionOutcome(
                    success = true,
                    message = "已打开应用 $packageName",
                    updatedScreen = screen,
                )
            }

            is ActionResult.Failure -> DeviceActionOutcome(false, result.reason)
        }
    }

    override suspend fun openUrl(url: String): DeviceActionOutcome {
        return when (val result = deviceController.openUrl(url)) {
            is ActionResult.Success -> {
                val screen = captureScreen(includeVisual = false)
                DeviceActionOutcome(
                    success = true,
                    message = "已打开链接 $url",
                    updatedScreen = screen,
                )
            }

            is ActionResult.Failure -> DeviceActionOutcome(false, result.reason)
        }
    }

    override suspend fun clickNode(nodeId: Int): DeviceActionOutcome {
        if (latestScreen == null) {
            captureScreen(includeVisual = false)
        }
        val node = resolveNodeById(nodeId)
            ?: return DeviceActionOutcome(
                success = false,
                message = "未找到编号为 #$nodeId 的元素，请先调用 device.get_screen 刷新界面",
            )
        return when (val result = deviceController.click(node.bounds.centerX, node.bounds.centerY)) {
            is ActionResult.Success -> {
                val screen = captureScreen(includeVisual = false)
                val label = node.label.ifBlank { node.role }
                DeviceActionOutcome(true, "已点击节点 #$nodeId（$label）", screen)
            }

            is ActionResult.Failure -> DeviceActionOutcome(false, result.reason)
        }
    }

    override suspend fun clickPoint(normX: Int, normY: Int): DeviceActionOutcome {
        val (width, height) = resolveScreenSize()
        val (px, py) = SomCoordinateMapper.toPixel(normX, normY, width, height)
        return when (val result = deviceController.click(px, py)) {
            is ActionResult.Success -> {
                val screen = captureScreen(includeVisual = false)
                DeviceActionOutcome(true, "已点击坐标 ($normX, $normY)", screen)
            }

            is ActionResult.Failure -> DeviceActionOutcome(false, result.reason)
        }
    }

    override suspend fun longPress(
        nodeId: Int?,
        normX: Int?,
        normY: Int?,
        durationMs: Long,
    ): DeviceActionOutcome {
        val (px, py) = when {
            nodeId != null -> {
                if (latestScreen == null) {
                    captureScreen(includeVisual = false)
                }
                val node = resolveNodeById(nodeId)
                    ?: return DeviceActionOutcome(
                        success = false,
                        message = "未找到编号为 #$nodeId 的元素，请先调用 device.get_screen 刷新界面",
                    )
                node.bounds.centerX to node.bounds.centerY
            }

            normX != null && normY != null -> {
                val (width, height) = resolveScreenSize()
                SomCoordinateMapper.toPixel(normX, normY, width, height)
            }

            else -> return DeviceActionOutcome(false, "长按需要提供 node_id 或归一化坐标 x/y")
        }
        return when (val result = deviceController.longPress(px, py, durationMs)) {
            is ActionResult.Success -> {
                val screen = captureScreen(includeVisual = false)
                DeviceActionOutcome(true, "已长按 $durationMs ms", screen)
            }

            is ActionResult.Failure -> DeviceActionOutcome(false, result.reason)
        }
    }

    override suspend fun inputText(
        text: String,
        nodeId: Int?,
        submit: Boolean,
    ): DeviceActionOutcome {
        val targetNodeKey = if (nodeId != null) {
            if (latestScreen == null) {
                captureScreen(includeVisual = false)
            }
            val node = resolveNodeById(nodeId)
                ?: return DeviceActionOutcome(
                    success = false,
                    message = "未找到编号为 #$nodeId 的元素，请先调用 device.get_screen 刷新界面",
                )
            node.nodeKey
        } else {
            null
        }
        return when (val result = deviceController.inputText(text, targetNodeKey, submit)) {
            is ActionResult.Success -> {
                val screen = captureScreen(includeVisual = false)
                DeviceActionOutcome(
                    success = true,
                    message = if (submit) "已输入文本并提交" else "已输入文本",
                    updatedScreen = screen,
                )
            }

            is ActionResult.Failure -> DeviceActionOutcome(false, result.reason)
        }
    }

    override suspend fun swipe(
        direction: String?,
        startX: Int?,
        startY: Int?,
        endX: Int?,
        endY: Int?,
        durationMs: Long,
    ): DeviceActionOutcome {
        val path = when {
            startX != null && startY != null && endX != null && endY != null ->
                SwipePath(startX, startY, endX, endY)

            direction != null -> when (direction.trim().lowercase()) {
                "up" -> SwipePath(500, 780, 500, 220)
                "down" -> SwipePath(500, 220, 500, 780)
                "left" -> SwipePath(820, 500, 180, 500)
                "right" -> SwipePath(180, 500, 820, 500)
                else -> return DeviceActionOutcome(
                    success = false,
                    message = "不支持的滑动方向: $direction，可选 up/down/left/right",
                )
            }

            else -> return DeviceActionOutcome(
                success = false,
                message = "滑动需要提供 direction 或完整的 start_x/start_y/end_x/end_y 归一化坐标",
            )
        }
        val (width, height) = resolveScreenSize()
        val (x1, y1) = SomCoordinateMapper.toPixel(path.startX, path.startY, width, height)
        val (x2, y2) = SomCoordinateMapper.toPixel(path.endX, path.endY, width, height)
        return when (val result = deviceController.swipe(x1, y1, x2, y2, durationMs)) {
            is ActionResult.Success -> {
                val screen = captureScreen(includeVisual = false)
                val message = direction?.trim()?.lowercase()?.let { "已向 $it 滑动" }
                    ?: "已滑动 ($x1, $y1) -> ($x2, $y2)"
                DeviceActionOutcome(true, message, screen)
            }

            is ActionResult.Failure -> DeviceActionOutcome(false, result.reason)
        }
    }

    override suspend fun navigate(action: String): DeviceActionOutcome {
        val normalized = action.trim().lowercase()
        val key = when (normalized) {
            "back" -> SystemKey.BACK
            "home" -> SystemKey.HOME
            "recents" -> SystemKey.RECENTS
            else -> return DeviceActionOutcome(
                success = false,
                message = "不支持的导航动作: $action，可选 back/home/recents",
            )
        }
        return when (val result = deviceController.pressKey(key)) {
            is ActionResult.Success -> {
                val screen = captureScreen(includeVisual = false)
                DeviceActionOutcome(true, "已执行系统导航：$normalized", screen)
            }

            is ActionResult.Failure -> DeviceActionOutcome(false, result.reason)
        }
    }

    override suspend fun waitSeconds(seconds: Double): DeviceActionOutcome {
        val clamped = seconds.coerceIn(0.5, 10.0)
        delay((clamped * 1000).toLong())
        val screen = captureScreen(includeVisual = false)
        return DeviceActionOutcome(true, "已等待 ${clamped} 秒", screen)
    }

    override fun getLatestScreenState(): ScreenState? = latestScreen

    override fun resolveNodeById(nodeId: Int): CompactUiNode? =
        latestScreen?.findNodeById(nodeId)

    override fun resolveNodeAtNormalizedPoint(normX: Int, normY: Int): CompactUiNode? =
        latestScreen?.findSmallestNodeAtNormalizedPoint(normX, normY)

    private suspend fun resolveScreenSize(): Pair<Int, Int> {
        val screen = latestScreen
        if (screen != null && screen.width > 0 && screen.height > 0) {
            return screen.width to screen.height
        }
        return deviceController.getDisplaySize()
    }

    private data class SwipePath(
        val startX: Int,
        val startY: Int,
        val endX: Int,
        val endY: Int,
    )
}
