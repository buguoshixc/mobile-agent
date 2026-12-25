package com.mobileagent.automation.perception

import android.graphics.BitmapFactory
import com.mobileagent.automation.DeviceController
import com.mobileagent.automation.ScreenshotResult
import com.mobileagent.core.model.ScreenState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Hybrid screen perception pipeline:
 * 1. Always dumps the UI hierarchy and compresses it with [UiTreePruner].
 * 2. Captures a screenshot and renders Set-of-Mark annotations via [SomScreenshotRenderer] when
 *    explicitly requested (`includeVisual` / `forceVisual`) or automatically recommended by
 *    [VisualUpgradePolicy].
 * 3. Immediately flags `FLAG_SECURE` screens through `ScreenState.isSecureScreen`.
 */
class HybridScreenPerceptor(
    private val deviceController: DeviceController,
    private val ownPackageName: String,
    private val pruner: UiTreePruner = UiTreePruner(),
    private val somRenderer: SomScreenshotRenderer = SomScreenshotRenderer(),
    private val traceCacheDir: File? = null,
) {
    suspend fun captureScreen(
        includeVisual: Boolean = false,
        forceVisual: Boolean = false,
        runId: String? = null,
        stepIndex: Int? = null,
        includeOwnApp: Boolean = false,
    ): ScreenState {
        val foregroundApp = attemptOr(defaultValue = null) {
            deviceController.getForegroundApp(includeOwnApp)
        }
        val (displayWidth, displayHeight) = attemptOr(defaultValue = 0 to 0) { deviceController.getDisplaySize() }
        val rawNodes = attemptOr(defaultValue = emptyList()) {
            deviceController.dumpUiNodes(includeOwnApp)
        }

        val pruned = pruner.prune(
            rawNodes = rawNodes,
            screenWidth = displayWidth,
            screenHeight = displayHeight,
            foregroundApp = foregroundApp,
            excludedPackages = if (includeOwnApp) emptySet() else setOf(ownPackageName),
        )

        val baseState = ScreenState(
            foregroundApp = foregroundApp,
            width = displayWidth,
            height = displayHeight,
            nodes = rawNodes,
            compactNodes = pruned.compactNodes,
            compactTreeText = pruned.compactTreeText,
            screenSignature = pruned.screenSignature,
            hasPasswordField = pruned.hasPasswordField,
            visualRecommended = pruned.visualRecommended,
            visualRecommendationReason = pruned.visualRecommendationReason,
        )

        // When Mobile Agent itself is in foreground and own-app nodes were excluded, rawNodes is
        // intentionally empty — do not auto-upgrade to a wasted SoM screenshot of our own UI.
        val autoVisualAllowed = pruned.visualRecommended &&
            (includeOwnApp || foregroundApp?.packageName != ownPackageName)
        val shouldCaptureVisual = includeVisual || forceVisual || autoVisualAllowed
        if (!shouldCaptureVisual) return baseState

        val screenshot = attemptOr<ScreenshotResult>(
            defaultValue = ScreenshotResult.Error("获取屏幕截图失败"),
        ) {
            deviceController.takeScreenshot()
        }
        return when (screenshot) {
            is ScreenshotResult.SecureScreenBlocked -> baseState.copy(isSecureScreen = true)
            is ScreenshotResult.Error -> baseState
            is ScreenshotResult.Success -> {
                val rendered = withContext(Dispatchers.Default) {
                    renderSomOverlay(
                        screenshot = screenshot,
                        pruned = pruned,
                        displayWidth = displayWidth,
                        displayHeight = displayHeight,
                        runId = runId,
                        stepIndex = stepIndex,
                    )
                }
                if (rendered == null) {
                    baseState
                } else {
                    baseState.copy(
                        somImageBase64 = rendered.imageBase64,
                        somImageMimeType = SOM_IMAGE_MIME_TYPE,
                        screenshotPath = rendered.screenshotPath,
                    )
                }
            }
        }
    }

    private fun renderSomOverlay(
        screenshot: ScreenshotResult.Success,
        pruned: PrunedScreenResult,
        displayWidth: Int,
        displayHeight: Int,
        runId: String?,
        stepIndex: Int?,
    ): SomRenderResult? {
        val bytes = screenshot.imageBytes
        val bitmap = try {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
            val sampleSize = BitmapDownsampleCalculator.calculateInSampleSize(
                srcWidth = boundsOpts.outWidth,
                srcHeight = boundsOpts.outHeight,
                maxLongEdgePx = somRenderer.targetMaxLongEdgePx,
            )
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
        } catch (t: Throwable) {
            null
        } ?: return null
        return try {
            somRenderer.render(
                screenshot = bitmap,
                nodes = pruned.compactNodes,
                screenWidth = displayWidth,
                screenHeight = displayHeight,
                traceCacheDir = traceCacheDir,
                runId = runId,
                stepIndex = stepIndex,
            )
        } finally {
            runCatching { bitmap.recycle() }
        }
    }

    private suspend fun <T> attemptOr(defaultValue: T, block: suspend () -> T): T {
        return try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            defaultValue
        }
    }

    companion object {
        private const val SOM_IMAGE_MIME_TYPE = "image/jpeg"
    }
}
