package com.mobileagent.automation.perception

import com.mobileagent.automation.ActionResult
import com.mobileagent.automation.ControllerBackend
import com.mobileagent.automation.DeviceController
import com.mobileagent.automation.ScreenshotResult
import com.mobileagent.automation.SystemKey
import com.mobileagent.core.model.ForegroundAppInfo
import com.mobileagent.core.model.InstalledAppInfo
import com.mobileagent.core.model.RawUiNode
import com.mobileagent.core.model.UiBounds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HybridScreenPerceptorTest {

    private class FakeDeviceController(
        var foreground: ForegroundAppInfo? = ForegroundAppInfo("com.example.shop", "Shop"),
        var nodes: List<RawUiNode> = emptyList(),
        var screenshotHandler: suspend () -> ScreenshotResult = {
            ScreenshotResult.Error("unexpected screenshot")
        },
        var dumpHandler: (suspend () -> List<RawUiNode>)? = null,
    ) : DeviceController {
        override val backendType: ControllerBackend = ControllerBackend.ACCESSIBILITY
        var screenshotCalls = 0

        override suspend fun isAvailable(): Boolean = true
        override suspend fun getDisplaySize(): Pair<Int, Int> = 1080 to 2400
        override suspend fun getForegroundApp(): ForegroundAppInfo? = foreground
        override suspend fun listInstalledApps(query: String?): List<InstalledAppInfo> = emptyList()
        override suspend fun dumpUiNodes(): List<RawUiNode> = dumpHandler?.invoke() ?: nodes
        override suspend fun takeScreenshot(): ScreenshotResult {
            screenshotCalls++
            return screenshotHandler()
        }

        override suspend fun click(x: Int, y: Int): ActionResult = ActionResult.Success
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
    fun suppressesAutoVisualUpgradeWhenOwnAppIsInForegroundAndExcluded() = runTest {
        val controller = FakeDeviceController(
            foreground = ForegroundAppInfo("com.mobileagent.app", "MobileAgent"),
            nodes = emptyList(),
        )
        val perceptor = HybridScreenPerceptor(
            deviceController = controller,
            ownPackageName = "com.mobileagent.app",
        )

        val state = perceptor.captureScreen(includeVisual = false, includeOwnApp = false)
        assertEquals(0, controller.screenshotCalls)
        assertFalse(state.isSecureScreen)
        assertNull(perceptor.lastVisualCaptureError.value)
    }

    @Test
    fun propagatesSecureScreenBlockedAndRecordsDiagnosticError() = runTest {
        val controller = FakeDeviceController(
            nodes = listOf(
                RawUiNode(
                    nodeKey = "w1:0",
                    packageName = "com.example.shop",
                    className = "android.webkit.WebView",
                    bounds = UiBounds(0, 0, 1080, 2400),
                ),
            ),
            screenshotHandler = { ScreenshotResult.SecureScreenBlocked },
        )
        val perceptor = HybridScreenPerceptor(
            deviceController = controller,
            ownPackageName = "com.mobileagent.app",
        )

        val state = perceptor.captureScreen(includeVisual = false)
        assertEquals(1, controller.screenshotCalls)
        assertTrue(state.isSecureScreen)
        assertEquals("FLAG_SECURE", perceptor.lastVisualCaptureError.value)
    }

    @Test
    fun recordsScreenshotErrorReasonAndClearsOnNonVisualCapture() = runTest {
        val threeButtons = (0 until 3).map { i ->
            RawUiNode(
                nodeKey = "w1:0.$i",
                packageName = "com.example.shop",
                text = "Btn$i",
                bounds = UiBounds(40, 100 + i * 120, 400, 180 + i * 120),
                isClickable = true,
            )
        }
        val controller = FakeDeviceController(
            nodes = threeButtons,
            screenshotHandler = { ScreenshotResult.Error("rate-limited") },
        )
        val perceptor = HybridScreenPerceptor(
            deviceController = controller,
            ownPackageName = "com.mobileagent.app",
        )

        val failedVisual = perceptor.captureScreen(includeVisual = true)
        assertNull(failedVisual.somImageBase64)
        assertEquals("rate-limited", perceptor.lastVisualCaptureError.value)

        val textOnly = perceptor.captureScreen(includeVisual = false)
        assertNull(textOnly.somImageBase64)
        assertNull(perceptor.lastVisualCaptureError.value)
    }

    @Test
    fun rethrowsCancellationExceptionFromDeviceController() = runTest {
        val controller = FakeDeviceController(
            dumpHandler = { throw CancellationException("cancelled") },
        )
        val perceptor = HybridScreenPerceptor(
            deviceController = controller,
            ownPackageName = "com.mobileagent.app",
        )

        val thrown = runCatching { perceptor.captureScreen() }.exceptionOrNull()
        assertTrue(thrown is CancellationException)
    }
}
