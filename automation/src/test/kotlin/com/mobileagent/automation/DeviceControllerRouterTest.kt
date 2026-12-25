package com.mobileagent.automation

import com.mobileagent.core.model.ForegroundAppInfo
import com.mobileagent.core.model.InstalledAppInfo
import com.mobileagent.core.model.RawUiNode
import com.mobileagent.core.model.UiBounds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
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
        var screenshotCalls = 0

        override suspend fun isAvailable(): Boolean = available
        override suspend fun getDisplaySize(): Pair<Int, Int> = 1080 to 2400
        override suspend fun getForegroundApp(): ForegroundAppInfo? = foregroundHandler()
        override suspend fun listInstalledApps(query: String?): List<InstalledAppInfo> = emptyList()
        override suspend fun dumpUiNodes(): List<RawUiNode> = dumpNodesHandler()
        override suspend fun takeScreenshot(): ScreenshotResult {
            screenshotCalls++
            return screenshotHandler()
        }

        override suspend fun click(x: Int, y: Int): ActionResult {
            clickCalls++
            return clickHandler(x, y)
        }

        override suspend fun longPress(x: Int, y: Int, durationMs: Long): ActionResult = ActionResult.Success
        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult =
            ActionResult.Success

        override suspend fun inputText(text: String, targetNodeKey: String?, submit: Boolean): ActionResult =
            ActionResult.Success

        override suspend fun pressKey(key: SystemKey): ActionResult = ActionResult.Success
        override suspend fun openApp(packageName: String): ActionResult = ActionResult.Success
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
}
