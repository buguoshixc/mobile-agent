package com.mobileagent.automation

import com.mobileagent.core.model.ExecutionDisplayMode
import com.mobileagent.core.model.ForegroundAppInfo
import com.mobileagent.core.model.InstalledAppInfo
import com.mobileagent.core.model.RawUiNode
import com.mobileagent.core.model.UiBounds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VirtualDisplayRoutingTest {

    private class FakeAccessibilityController(
        var available: Boolean = true,
    ) : DeviceController {
        override val backendType: ControllerBackend = ControllerBackend.ACCESSIBILITY
        var clickCalls = 0
        var openAppCalls = mutableListOf<String>()

        override suspend fun isAvailable(): Boolean = available
        override suspend fun getDisplaySize(): Pair<Int, Int> = 1080 to 2400
        override suspend fun getForegroundApp(): ForegroundAppInfo? =
            ForegroundAppInfo("com.main.app", "MainApp")

        override suspend fun listInstalledApps(query: String?): List<InstalledAppInfo> = emptyList()
        override suspend fun dumpUiNodes(): List<RawUiNode> = listOf(
            RawUiNode(nodeKey = "w1:0", text = "Main", bounds = UiBounds(0, 0, 100, 100), isClickable = true),
        )

        override suspend fun takeScreenshot(): ScreenshotResult =
            ScreenshotResult.Success(1080, 2400, byteArrayOf(7, 7, 7))

        override suspend fun click(x: Int, y: Int): ActionResult {
            clickCalls++
            return ActionResult.Success
        }

        override suspend fun longPress(x: Int, y: Int, durationMs: Long): ActionResult = ActionResult.Success
        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult =
            ActionResult.Success

        override suspend fun inputText(text: String, targetNodeKey: String?, submit: Boolean): ActionResult =
            ActionResult.Success

        override suspend fun pressKey(key: SystemKey): ActionResult = ActionResult.Success
        override suspend fun openApp(packageName: String): ActionResult {
            openAppCalls.add(packageName)
            return ActionResult.Success
        }

        override suspend fun waitForUiStable(minDelayMs: Long, quietWindowMs: Long, maxTimeoutMs: Long) = Unit
    }

    private class FakeVirtualShizukuController(
        var available: Boolean = true,
        var createResult: VirtualDisplayCreateResult = VirtualDisplayCreateResult.Created(
            VirtualDisplayAllocation(displayId = 9, width = 720, height = 1600, densityDpi = 320),
        ),
        var screenshotResult: ScreenshotResult = ScreenshotResult.Success(720, 1600, byteArrayOf(1, 2, 3, 4)),
    ) : VirtualDisplayCapableController {
        override val backendType: ControllerBackend = ControllerBackend.SHIZUKU
        var activeDisplayId: Int? = null
        var targetDisplayId: Int = 0
        var clickCalls = 0
        var clickDisplayIds = mutableListOf<Int>()
        var clickHandler: (suspend (Int, Int, Int) -> ActionResult)? = null
        var previewHandler: (suspend (Int) -> ByteArray?)? = null
        var broughtToMainPackages = mutableListOf<String>()
        var releasedCount = 0
        var asyncReleaseRequests = 0

        override suspend fun ensureVirtualDisplay(
            name: String,
            width: Int,
            height: Int,
            densityDpi: Int,
        ): VirtualDisplayCreateResult {
            if (createResult is VirtualDisplayCreateResult.Created) {
                activeDisplayId = (createResult as VirtualDisplayCreateResult.Created).allocation.displayId
            }
            return createResult
        }

        override suspend fun releaseVirtualDisplay(): Boolean {
            releasedCount++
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
            asyncReleaseRequests++
            activeDisplayId = null
            targetDisplayId = 0
        }

        override suspend fun bringAppToMainDisplay(packageName: String): ActionResult {
            broughtToMainPackages.add(packageName)
            return ActionResult.Success
        }

        override suspend fun captureDisplayPreviewJpeg(displayId: Int): ByteArray? =
            previewHandler?.invoke(displayId) ?: if (displayId > 0) byteArrayOf(9, 8, 7) else null

        override suspend fun isAvailable(): Boolean = available
        override suspend fun getDisplaySize(): Pair<Int, Int> =
            if (targetDisplayId > 0) 720 to 1600 else 1080 to 2400

        override suspend fun getForegroundApp(): ForegroundAppInfo? =
            ForegroundAppInfo("com.virtual.app", "VirtualApp")

        override suspend fun listInstalledApps(query: String?): List<InstalledAppInfo> = emptyList()
        override suspend fun dumpUiNodes(): List<RawUiNode> = emptyList()
        override suspend fun takeScreenshot(): ScreenshotResult = screenshotResult
        override suspend fun click(x: Int, y: Int): ActionResult {
            if (!available) return ActionResult.Failure("Shizuku disconnected")
            clickCalls++
            clickDisplayIds.add(targetDisplayId)
            return clickHandler?.invoke(targetDisplayId, x, y) ?: ActionResult.Success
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
    fun mainScreenModeUsesMainDisplayWithoutCreatingVirtualDisplay() = runTest {
        val a11y = FakeAccessibilityController()
        val shizuku = FakeVirtualShizukuController()
        val router = DeviceControllerRouter(a11y, shizuku)
        router.setExecutionDisplayMode(ExecutionDisplayMode.MAIN_SCREEN)

        val state = router.prepareDisplayForRun()
        assertFalse(state.isVirtualDisplayActive)
        assertEquals(ExecutionDisplayMode.MAIN_SCREEN, state.activeMode)
        assertNull(state.fallbackReason)
        assertNull(shizuku.activeVirtualDisplayId())
    }

    @Test
    fun virtualDisplayModeRoutesActionsAndUpdatesPreviewAndBringsAppToMain() = runTest {
        val a11y = FakeAccessibilityController()
        val shizuku = FakeVirtualShizukuController()
        val router = DeviceControllerRouter(a11y, shizuku)
        router.setExecutionDisplayMode(ExecutionDisplayMode.VIRTUAL_DISPLAY)

        val state = router.prepareDisplayForRun()
        assertTrue(state.isVirtualDisplayActive)
        assertEquals(9, state.displayId)
        assertEquals(720 to 1600, router.getDisplaySize())
        assertNull(state.fallbackReason)

        assertEquals(ActionResult.Success, router.click(200, 300))
        assertEquals(listOf(9), shizuku.clickDisplayIds)
        assertEquals(0, a11y.clickCalls)

        val shot = router.takeScreenshot()
        assertTrue(shot is ScreenshotResult.Success)
        assertNotNull(router.virtualDisplayPreviewFrame.value)

        assertEquals(ActionResult.Success, router.bringAppToMainScreen("com.virtual.app"))
        assertEquals(listOf("com.virtual.app"), shizuku.broughtToMainPackages)

        router.releaseVirtualDisplay()
        assertEquals(1, shizuku.releasedCount)
        assertFalse(router.displaySessionState.value.isVirtualDisplayActive)
    }

    @Test
    fun degradesGracefullyWithReasonWhenRomRejectsVirtualDisplay() = runTest {
        val a11y = FakeAccessibilityController()
        val shizuku = FakeVirtualShizukuController(
            createResult = VirtualDisplayCreateResult.Unavailable("MIUI SecurityException: virtual display denied"),
        )
        val router = DeviceControllerRouter(a11y, shizuku)
        router.setExecutionDisplayMode(ExecutionDisplayMode.VIRTUAL_DISPLAY)

        val state = router.prepareDisplayForRun()
        assertFalse(state.isVirtualDisplayActive)
        assertEquals(ExecutionDisplayMode.MAIN_SCREEN, state.activeMode)
        assertNotNull(state.fallbackReason)
        assertTrue(state.fallbackReason!!.contains("MIUI SecurityException"))

        assertEquals(ActionResult.Success, router.click(100, 100))
        assertEquals(1, a11y.clickCalls)
    }

    @Test
    fun degradesGracefullyWhenShizukuUnavailableInAutoMode() = runTest {
        val a11y = FakeAccessibilityController()
        val shizuku = FakeVirtualShizukuController(available = false)
        val router = DeviceControllerRouter(a11y, shizuku)
        router.setExecutionDisplayMode(ExecutionDisplayMode.AUTO)

        val state = router.prepareDisplayForRun()
        assertFalse(state.isVirtualDisplayActive)
        assertEquals(ExecutionDisplayMode.MAIN_SCREEN, state.activeMode)
        assertNotNull(state.fallbackReason)
        assertTrue(state.fallbackReason!!.contains("Shizuku"))
    }

    @Test
    fun degradesMidFlightToAccessibilityWhenShizukuDropsDuringAutoVirtualDisplayRun() = runTest {
        val a11y = FakeAccessibilityController()
        val shizuku = FakeVirtualShizukuController()
        val router = DeviceControllerRouter(a11y, shizuku)
        router.setExecutionDisplayMode(ExecutionDisplayMode.AUTO)

        val prepared = router.prepareDisplayForRun()
        assertTrue(prepared.isVirtualDisplayActive)

        // Simulate Shizuku dying mid-run in AUTO mode: must degrade cleanly WITHOUT replaying
        // VirtualDisplay coordinates onto physical Display 0.
        shizuku.available = false
        val firstResult = router.click(50, 50)
        assertTrue(firstResult is ActionResult.Failure)
        assertEquals(0, a11y.clickCalls)
        assertFalse(router.displaySessionState.value.isVirtualDisplayActive)
        assertNotNull(router.displaySessionState.value.fallbackReason)

        // Without re-perceiving the main screen, actions remain blocked by the perception barrier.
        val blockedRetry = router.click(100, 200)
        assertTrue(blockedRetry is ActionResult.Failure)
        assertEquals(0, a11y.clickCalls)

        // Once the caller re-perceives the main screen, actions operate normally on main-screen Accessibility.
        assertEquals("com.main.app", router.getForegroundApp()?.packageName)
        assertTrue(router.dumpUiNodes().isNotEmpty())
        val nextResult = router.click(100, 200)
        assertEquals(ActionResult.Success, nextResult)
        assertEquals(1, a11y.clickCalls)
    }

    @Test
    fun refusesSilentDisplayZeroExecutionWhenUserServiceDiesWhileShizukuBinderRemainsAlive() = runTest {
        val a11y = FakeAccessibilityController()
        val shizuku = FakeVirtualShizukuController()
        val router = DeviceControllerRouter(a11y, shizuku)
        router.setExecutionDisplayMode(ExecutionDisplayMode.VIRTUAL_DISPLAY)
        assertTrue(router.prepareDisplayForRun().isVirtualDisplayActive)

        // Simulate Shizuku UserService crash: Shizuku binder is still alive (available=true),
        // but activeVirtualDisplayId becomes null and targetDisplayId resets to 0.
        shizuku.activeDisplayId = null
        shizuku.targetDisplayId = 0

        val result = router.click(200, 300)
        assertTrue(result is ActionResult.Failure)
        assertEquals(0, shizuku.clickCalls)
        assertEquals(0, a11y.clickCalls)
        assertFalse(router.displaySessionState.value.isVirtualDisplayActive)
        assertNotNull(router.displaySessionState.value.fallbackReason)
    }

    @Test
    fun neverReplaysFailedVirtualDisplayActionOntoMainScreenWhenVirtualDisplayIsAlive() = runTest {
        val a11y = FakeAccessibilityController()
        val shizuku = FakeVirtualShizukuController().apply {
            clickHandler = { _, _, _ -> ActionResult.Failure("transient input timeout") }
        }
        val router = DeviceControllerRouter(a11y, shizuku)
        router.setExecutionDisplayMode(ExecutionDisplayMode.VIRTUAL_DISPLAY)
        assertTrue(router.prepareDisplayForRun().isVirtualDisplayActive)

        val result = router.click(360, 800)
        assertEquals(ActionResult.Failure("transient input timeout"), result)
        assertEquals(1, shizuku.clickCalls)
        assertEquals(0, a11y.clickCalls)
        assertTrue(router.displaySessionState.value.isVirtualDisplayActive)
    }

    @Test
    fun setExecutionDisplayModeMainScreenResetsTargetAndReleasesVirtualDisplay() = runTest {
        val a11y = FakeAccessibilityController()
        val shizuku = FakeVirtualShizukuController()
        val router = DeviceControllerRouter(a11y, shizuku)
        router.setPreferredBackend(ControllerBackend.SHIZUKU)
        router.setExecutionDisplayMode(ExecutionDisplayMode.VIRTUAL_DISPLAY)
        assertTrue(router.prepareDisplayForRun().isVirtualDisplayActive)
        assertEquals(9, shizuku.targetDisplayId)

        router.setExecutionDisplayMode(ExecutionDisplayMode.MAIN_SCREEN)

        assertFalse(router.displaySessionState.value.isVirtualDisplayActive)
        assertEquals(0, shizuku.targetDisplayId)
        assertEquals(1, shizuku.asyncReleaseRequests)
        assertNull(shizuku.activeVirtualDisplayId())
        assertNull(router.virtualDisplayPreviewFrame.value)

        // Subsequent Shizuku click operates on Display 0, not stale Display 9.
        assertEquals(ActionResult.Success, router.click(100, 200))
        assertEquals(listOf(0), shizuku.clickDisplayIds)
    }

    @Test
    fun releaseVirtualDisplayCompletesEvenInsideCancelledCoroutineFinally() = runTest {
        val a11y = FakeAccessibilityController()
        val shizuku = FakeVirtualShizukuController()
        val router = DeviceControllerRouter(a11y, shizuku)
        router.setExecutionDisplayMode(ExecutionDisplayMode.VIRTUAL_DISPLAY)
        assertTrue(router.prepareDisplayForRun().isVirtualDisplayActive)

        val entered = CompletableDeferred<Unit>()
        val job = launch {
            try {
                entered.complete(Unit)
                CompletableDeferred<Unit>().await()
            } finally {
                router.releaseVirtualDisplay()
            }
        }
        entered.await()
        job.cancel(CancellationException("emergency stop"))
        job.join()

        assertEquals(1, shizuku.releasedCount)
        assertNull(shizuku.activeVirtualDisplayId())
        assertFalse(router.displaySessionState.value.isVirtualDisplayActive)
    }

    @Test
    fun stalePreviewCaptureDoesNotRepopulatePreviewAfterReleaseVirtualDisplay() = runTest {
        val a11y = FakeAccessibilityController()
        val previewStarted = CompletableDeferred<Unit>()
        val allowPreviewFinish = CompletableDeferred<Unit>()
        val shizuku = FakeVirtualShizukuController().apply {
            previewHandler = { _ ->
                previewStarted.complete(Unit)
                allowPreviewFinish.await()
                byteArrayOf(42, 43, 44)
            }
        }
        val router = DeviceControllerRouter(a11y, shizuku)
        router.setExecutionDisplayMode(ExecutionDisplayMode.VIRTUAL_DISPLAY)
        assertTrue(router.prepareDisplayForRun().isVirtualDisplayActive)

        val previewJob = launch { router.refreshVirtualDisplayPreview() }
        previewStarted.await()

        router.releaseVirtualDisplay()
        assertNull(router.virtualDisplayPreviewFrame.value)

        allowPreviewFinish.complete(Unit)
        previewJob.join()

        assertNull(router.virtualDisplayPreviewFrame.value)
        assertFalse(router.displaySessionState.value.isVirtualDisplayActive)
    }

    @Test
    fun neverBypassesFlagSecureOnVirtualDisplay() = runTest {
        val a11y = FakeAccessibilityController()
        val shizuku = FakeVirtualShizukuController(
            screenshotResult = ScreenshotResult.SecureScreenBlocked,
        )
        val router = DeviceControllerRouter(a11y, shizuku)
        router.setExecutionDisplayMode(ExecutionDisplayMode.VIRTUAL_DISPLAY)
        router.prepareDisplayForRun()

        val shot = router.takeScreenshot()
        assertEquals(ScreenshotResult.SecureScreenBlocked, shot)
    }

    @Test
    fun bringAppToMainScreenTransitionsSessionBackToMainScreenForTakeoverResume() = runTest {
        val a11y = FakeAccessibilityController()
        val shizuku = FakeVirtualShizukuController()
        val router = DeviceControllerRouter(a11y, shizuku)
        router.setExecutionDisplayMode(ExecutionDisplayMode.VIRTUAL_DISPLAY)

        val prepared = router.prepareDisplayForRun()
        assertTrue(prepared.isVirtualDisplayActive)
        assertEquals(9, shizuku.targetDisplayId)
        assertEquals(ActionResult.Success, router.click(100, 100))
        assertEquals(listOf(9), shizuku.clickDisplayIds)

        val shot = router.takeScreenshot()
        assertTrue(shot is ScreenshotResult.Success)
        assertNotNull(router.virtualDisplayPreviewFrame.value)

        // User taps "切回主屏人工接管"
        assertEquals(ActionResult.Success, router.bringAppToMainScreen("com.virtual.app"))
        assertEquals(listOf("com.virtual.app"), shizuku.broughtToMainPackages)

        // Session must now route to main screen (Display 0) so resume operates on physical display.
        val afterTakeoverState = router.displaySessionState.value
        assertFalse(afterTakeoverState.isVirtualDisplayActive)
        assertEquals(ExecutionDisplayMode.MAIN_SCREEN, afterTakeoverState.activeMode)
        assertEquals(0, afterTakeoverState.displayId)
        assertEquals(0, shizuku.targetDisplayId)
        assertNull(router.virtualDisplayPreviewFrame.value)
        assertTrue(afterTakeoverState.fallbackReason.orEmpty().contains("com.virtual.app"))

        // Subsequent screen queries and clicks operate on Display 0, not Display 9.
        assertEquals(1080 to 2400, router.getDisplaySize())
        assertEquals("com.main.app", router.getForegroundApp()?.packageName)
        assertEquals(ActionResult.Success, router.click(300, 400))
        assertEquals(1, a11y.clickCalls)
        assertEquals(listOf(9), shizuku.clickDisplayIds)

        // Even when preferred backend is Shizuku, targetDisplayId stays 0 (main display).
        router.setPreferredBackend(ControllerBackend.SHIZUKU)
        assertEquals(ActionResult.Success, router.click(320, 420))
        assertEquals(listOf(9, 0), shizuku.clickDisplayIds)
    }

    @Test
    fun mainScreenLocalRunThenRestoreVirtualDisplayRebindsTargetDisplay() = runTest {
        val a11y = FakeAccessibilityController()
        val shizuku = FakeVirtualShizukuController()
        val router = DeviceControllerRouter(a11y, shizuku)

        // 1. Phone MCP Server prepares VirtualDisplay
        val mcpState = router.prepareDisplayForRun(ExecutionDisplayMode.VIRTUAL_DISPLAY)
        assertTrue(mcpState.isVirtualDisplayActive)
        assertEquals(9, shizuku.targetDisplayId)

        // 2. Local run temporarily uses MAIN_SCREEN
        val localState = router.prepareDisplayForRun(ExecutionDisplayMode.MAIN_SCREEN)
        assertFalse(localState.isVirtualDisplayActive)
        assertEquals(0, shizuku.targetDisplayId)

        // 3. After local run finishes, Phone MCP restores VIRTUAL_DISPLAY cleanly
        val restored = router.prepareDisplayForRun(ExecutionDisplayMode.VIRTUAL_DISPLAY)
        assertTrue(restored.isVirtualDisplayActive)
        assertEquals(9, restored.displayId)
        assertEquals(9, shizuku.targetDisplayId)
        assertEquals(ActionResult.Success, router.click(120, 240))
        assertEquals(listOf(9), shizuku.clickDisplayIds)
    }
}
