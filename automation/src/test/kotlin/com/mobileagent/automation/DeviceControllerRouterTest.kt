package com.mobileagent.automation

import com.mobileagent.core.model.ExecutionDisplayMode
import com.mobileagent.core.model.ForegroundAppInfo
import com.mobileagent.core.model.InstalledAppInfo
import com.mobileagent.core.model.RawUiNode
import com.mobileagent.core.model.UiBounds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceControllerRouterTest {

    private class FakeController(
        override val backendType: ControllerBackend,
        var available: Boolean = true,
        var clickHandler: suspend (Int, Int) -> ActionResult = { _, _ -> ActionResult.Success },
        var screenshotHandler: suspend () -> ScreenshotResult = {
            ScreenshotResult.Success(100, 200, byteArrayOf(1, 2, 3))
        },
        var dumpNodesHandler: suspend () -> List<RawUiNode> = { emptyList() },
        var foregroundHandler: suspend () -> ForegroundAppInfo? = { null },
    ) : DeviceController {
        var clickCalls = 0
        var swipeCalls = 0
        var openAppCalls = 0
        var screenshotCalls = 0
        var foregroundCalls = 0
        var dumpNodesCalls = 0

        override suspend fun isAvailable(): Boolean = available
        override suspend fun getDisplaySize(): Pair<Int, Int> = 1080 to 2400
        override suspend fun getForegroundApp(): ForegroundAppInfo? {
            foregroundCalls++
            return foregroundHandler()
        }

        override suspend fun listInstalledApps(query: String?): List<InstalledAppInfo> = emptyList()
        override suspend fun dumpUiNodes(): List<RawUiNode> {
            dumpNodesCalls++
            return dumpNodesHandler()
        }

        override suspend fun takeScreenshot(): ScreenshotResult {
            screenshotCalls++
            return screenshotHandler()
        }

        override suspend fun click(x: Int, y: Int): ActionResult {
            clickCalls++
            return clickHandler(x, y)
        }

        override suspend fun longPress(x: Int, y: Int, durationMs: Long): ActionResult = ActionResult.Success
        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult {
            swipeCalls++
            return ActionResult.Success
        }

        override suspend fun inputText(text: String, targetNodeKey: String?, submit: Boolean): ActionResult =
            ActionResult.Success

        override suspend fun pressKey(key: SystemKey): ActionResult = ActionResult.Success
        override suspend fun openApp(packageName: String): ActionResult {
            openAppCalls++
            return ActionResult.Success
        }

        override suspend fun waitForUiStable(minDelayMs: Long, quietWindowMs: Long, maxTimeoutMs: Long) = Unit
    }

    private class FakeVirtualDisplayController(
        var available: Boolean = true,
        var allocation: VirtualDisplayAllocation = VirtualDisplayAllocation(
            displayId = 7,
            width = 720,
            height = 1600,
            densityDpi = 320,
        ),
        var screenshotResult: ScreenshotResult = ScreenshotResult.Success(720, 1600, byteArrayOf(11, 22, 33)),
    ) : VirtualDisplayCapableController {
        override val backendType: ControllerBackend = ControllerBackend.SHIZUKU
        var activeDisplayId: Int? = null
        var targetDisplayId: Int = 0

        override suspend fun ensureVirtualDisplay(
            name: String,
            width: Int,
            height: Int,
            densityDpi: Int,
        ): VirtualDisplayCreateResult {
            if (!available) return VirtualDisplayCreateResult.Unavailable("Shizuku unavailable")
            activeDisplayId = allocation.displayId
            return VirtualDisplayCreateResult.Created(allocation)
        }

        override suspend fun releaseVirtualDisplay(): Boolean {
            activeDisplayId = null
            targetDisplayId = 0
            return true
        }

        override fun activeVirtualDisplayId(): Int? = activeDisplayId
        override suspend fun setTargetDisplayId(displayId: Int) {
            targetDisplayId = displayId
        }

        override fun resetTargetDisplayIdImmediate() {
            targetDisplayId = 0
        }

        override fun requestReleaseVirtualDisplayAsync() {
            activeDisplayId = null
            targetDisplayId = 0
        }

        override suspend fun bringAppToMainDisplay(packageName: String): ActionResult = ActionResult.Success
        override suspend fun captureDisplayPreviewJpeg(displayId: Int): ByteArray? =
            if (available && displayId > 0) byteArrayOf(4, 5, 6) else null

        override suspend fun isAvailable(): Boolean = available
        override suspend fun getDisplaySize(): Pair<Int, Int> =
            if (targetDisplayId > 0) allocation.width to allocation.height else 1080 to 2400

        override suspend fun getForegroundApp(): ForegroundAppInfo? =
            if (available) ForegroundAppInfo("com.virtual.app", "Virtual") else null

        override suspend fun listInstalledApps(query: String?): List<InstalledAppInfo> = emptyList()
        override suspend fun dumpUiNodes(): List<RawUiNode> = emptyList()
        override suspend fun takeScreenshot(): ScreenshotResult =
            if (available) screenshotResult else ScreenshotResult.Error("Shizuku disconnected")

        override suspend fun click(x: Int, y: Int): ActionResult =
            if (available) ActionResult.Success else ActionResult.Failure("Shizuku disconnected")

        override suspend fun longPress(x: Int, y: Int, durationMs: Long): ActionResult =
            if (available) ActionResult.Success else ActionResult.Failure("Shizuku disconnected")

        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult =
            if (available) ActionResult.Success else ActionResult.Failure("Shizuku disconnected")

        override suspend fun inputText(text: String, targetNodeKey: String?, submit: Boolean): ActionResult =
            if (available) ActionResult.Success else ActionResult.Failure("Shizuku disconnected")

        override suspend fun pressKey(key: SystemKey): ActionResult =
            if (available) ActionResult.Success else ActionResult.Failure("Shizuku disconnected")

        override suspend fun openApp(packageName: String): ActionResult =
            if (available) ActionResult.Success else ActionResult.Failure("Shizuku disconnected")

        override suspend fun waitForUiStable(minDelayMs: Long, quietWindowMs: Long, maxTimeoutMs: Long) = Unit
    }

    @Test
    fun fallsBackToAccessibilityWhenShizukuFailsMidFlight() = runTest {
        val accessibility = FakeController(
            backendType = ControllerBackend.ACCESSIBILITY,
            clickHandler = { _, _ -> ActionResult.Success },
            screenshotHandler = { ScreenshotResult.Success(540, 1200, byteArrayOf(9, 8, 7)) },
            dumpNodesHandler = {
                listOf(
                    RawUiNode(
                        nodeKey = "w1:0",
                        bounds = UiBounds(0, 0, 100, 100),
                        isClickable = true,
                    ),
                )
            },
            foregroundHandler = { ForegroundAppInfo("com.target.app", "Target") },
        )
        val shizuku = FakeController(
            backendType = ControllerBackend.SHIZUKU,
            clickHandler = { _, _ -> ActionResult.Failure("Shizuku 用户服务未连接") },
            screenshotHandler = { ScreenshotResult.Error("Shizuku 截屏失败") },
            dumpNodesHandler = { emptyList() },
            foregroundHandler = { null },
        )
        val router = DeviceControllerRouter(accessibility, shizuku)
        router.setPreferredBackend(ControllerBackend.SHIZUKU)

        assertEquals(ActionResult.Success, router.click(100, 200))
        assertEquals(1, shizuku.clickCalls)
        assertEquals(1, accessibility.clickCalls)

        val shot = router.takeScreenshot()
        assertTrue(shot is ScreenshotResult.Success)
        assertEquals(1, shizuku.screenshotCalls)
        assertEquals(1, accessibility.screenshotCalls)

        assertEquals(1, router.dumpUiNodes().size)
        assertEquals("com.target.app", router.getForegroundApp()?.packageName)
    }

    @Test
    fun neverBypassesSecureScreenBlockedViaFallback() = runTest {
        val accessibility = FakeController(
            backendType = ControllerBackend.ACCESSIBILITY,
            screenshotHandler = { ScreenshotResult.Success(540, 1200, byteArrayOf(1)) },
        )
        val shizuku = FakeController(
            backendType = ControllerBackend.SHIZUKU,
            screenshotHandler = { ScreenshotResult.SecureScreenBlocked },
        )
        val router = DeviceControllerRouter(accessibility, shizuku)
        router.setPreferredBackend(ControllerBackend.SHIZUKU)

        val shot = router.takeScreenshot()
        assertEquals(ScreenshotResult.SecureScreenBlocked, shot)
        assertEquals(1, shizuku.screenshotCalls)
        assertEquals(0, accessibility.screenshotCalls)
    }

    @Test
    fun rethrowsCancellationWithoutInvokingFallback() = runTest {
        val accessibility = FakeController(backendType = ControllerBackend.ACCESSIBILITY)
        val shizuku = FakeController(
            backendType = ControllerBackend.SHIZUKU,
            clickHandler = { _, _ -> throw CancellationException("emergency stop") },
        )
        val router = DeviceControllerRouter(accessibility, shizuku)
        router.setPreferredBackend(ControllerBackend.SHIZUKU)

        val thrown = runCatching { router.click(10, 20) }.exceptionOrNull()
        assertTrue(thrown is CancellationException)
        assertEquals(0, accessibility.clickCalls)
    }

    @Test
    fun strictVirtualDisplayBlocksAllActionsAndMainReadsAfterDisconnectEvenAfterPreviewOrReadOps() = runTest {
        val accessibility = FakeController(
            backendType = ControllerBackend.ACCESSIBILITY,
            foregroundHandler = { ForegroundAppInfo("com.main.app", "Main") },
            dumpNodesHandler = {
                listOf(
                    RawUiNode(
                        nodeKey = "main:0",
                        bounds = UiBounds(0, 0, 1080, 2400),
                        isClickable = true,
                    ),
                )
            },
            screenshotHandler = { ScreenshotResult.Success(1080, 2400, byteArrayOf(9, 9, 9)) },
        )
        val shizuku = FakeVirtualDisplayController()
        val router = DeviceControllerRouter(accessibility, shizuku)
        router.setExecutionDisplayMode(ExecutionDisplayMode.VIRTUAL_DISPLAY)

        val prepared = router.prepareDisplayForRun()
        assertTrue(prepared.isVirtualDisplayActive)
        assertNotNull(router.refreshVirtualDisplayPreview())
        assertNotNull(router.virtualDisplayPreviewFrame.value)

        // Simulate shizuku_server killed mid-flight.
        shizuku.available = false

        // Trigger read / preview operations first (which previously silently degraded activeMode).
        assertNull(router.refreshVirtualDisplayPreview())
        assertNull(router.virtualDisplayPreviewFrame.value)
        assertNull(router.getForegroundApp())
        assertTrue(router.dumpUiNodes().isEmpty())
        assertTrue(router.takeScreenshot() is ScreenshotResult.Error)

        // Subsequent actions must all fail and never touch physical Display 0 Accessibility backend.
        val clickRes = router.click(360, 800)
        val swipeRes = router.swipe(360, 1200, 360, 400, 300)
        val openRes = router.openApp("com.target.app")

        assertTrue(clickRes is ActionResult.Failure)
        assertTrue(swipeRes is ActionResult.Failure)
        assertTrue(openRes is ActionResult.Failure)
        assertFalse(router.displaySessionState.value.isVirtualDisplayActive)
        assertNotNull(router.displaySessionState.value.fallbackReason)
        assertNull(router.virtualDisplayPreviewFrame.value)

        assertEquals(0, accessibility.clickCalls)
        assertEquals(0, accessibility.swipeCalls)
        assertEquals(0, accessibility.openAppCalls)
        assertEquals(0, accessibility.foregroundCalls)
        assertEquals(0, accessibility.dumpNodesCalls)
        assertEquals(0, accessibility.screenshotCalls)
    }

    @Test
    fun autoModeBlocksActionsAfterPreviewTriggeredDegradeUntilMainScreenRePerceived() = runTest {
        val accessibility = FakeController(
            backendType = ControllerBackend.ACCESSIBILITY,
            foregroundHandler = { ForegroundAppInfo("com.main.app", "Main") },
            dumpNodesHandler = {
                listOf(
                    RawUiNode(
                        nodeKey = "main:1",
                        bounds = UiBounds(100, 200, 400, 500),
                        isClickable = true,
                    ),
                )
            },
        )
        val shizuku = FakeVirtualDisplayController()
        val router = DeviceControllerRouter(accessibility, shizuku)
        router.setExecutionDisplayMode(ExecutionDisplayMode.AUTO)

        assertTrue(router.prepareDisplayForRun().isVirtualDisplayActive)
        assertNotNull(router.refreshVirtualDisplayPreview())
        assertNotNull(router.virtualDisplayPreviewFrame.value)

        // Shizuku disconnects mid-flight and preview refresh triggers degradation to MAIN_SCREEN.
        shizuku.available = false
        assertNull(router.refreshVirtualDisplayPreview())
        assertFalse(router.displaySessionState.value.isVirtualDisplayActive)
        assertEquals(ExecutionDisplayMode.MAIN_SCREEN, router.displaySessionState.value.activeMode)
        assertNull(router.virtualDisplayPreviewFrame.value)

        // Stale VirtualDisplay-planned click must be blocked until main screen is explicitly perceived.
        val blockedBeforePerception = router.click(360, 800)
        assertTrue(blockedBeforePerception is ActionResult.Failure)
        assertEquals(0, accessibility.clickCalls)

        // Partial perception (foreground app alone) is still insufficient to lift the coordinate barrier.
        assertEquals("com.main.app", router.getForegroundApp()?.packageName)
        val stillBlockedAfterForegroundOnly = router.click(360, 800)
        assertTrue(stillBlockedAfterForegroundOnly is ActionResult.Failure)
        assertEquals(0, accessibility.clickCalls)

        // Completing main-screen UI perception lifts the barrier so fresh main-screen actions succeed.
        assertEquals(1, router.dumpUiNodes().size)
        assertEquals(ActionResult.Success, router.click(540, 1200))
        assertEquals(1, accessibility.clickCalls)
    }

    @Test
    fun degradedTakeScreenshotNeverWritesDisplayZeroFrameIntoVirtualDisplayPreview() = runTest {
        val accessibility = FakeController(
            backendType = ControllerBackend.ACCESSIBILITY,
            screenshotHandler = { ScreenshotResult.Success(1080, 2400, byteArrayOf(7, 7, 7, 7)) },
        )
        val shizuku = FakeVirtualDisplayController()
        val router = DeviceControllerRouter(accessibility, shizuku)
        router.setExecutionDisplayMode(ExecutionDisplayMode.AUTO)

        assertTrue(router.prepareDisplayForRun().isVirtualDisplayActive)
        assertTrue(router.takeScreenshot() is ScreenshotResult.Success)
        assertNotNull(router.virtualDisplayPreviewFrame.value)

        // Shizuku drops mid-flight; calling takeScreenshot degrades to Display 0 without leaking into preview.
        shizuku.available = false
        val degradedShot = router.takeScreenshot()
        assertTrue(degradedShot is ScreenshotResult.Success)
        assertEquals(1, accessibility.screenshotCalls)
        assertFalse(router.displaySessionState.value.isVirtualDisplayActive)
        assertNull(router.virtualDisplayPreviewFrame.value)

        // Even a subsequent Display 0 screenshot after degradation must never populate virtualDisplayPreviewFrame.
        val secondMainShot = router.takeScreenshot()
        assertTrue(secondMainShot is ScreenshotResult.Success)
        assertNull(router.virtualDisplayPreviewFrame.value)
    }
}
