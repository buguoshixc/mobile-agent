package com.mobileagent.automation.perception

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure-Kotlin helpers for screenshot security (FLAG_SECURE black-screen detection on Android 11-13)
 * and memory-safe bitmap downsampling before decoding full-resolution frames.
 */
object ScreenshotSecurityDetector {
    private const val SAMPLE_GRID = 32
    private const val SMALL_DIMENSION_THRESHOLD = 32
    private const val CONTENT_INSET_X_RATIO = 0.04f
    private const val CONTENT_INSET_Y_RATIO = 0.08f

    /**
     * Returns true if the sampled content region of the screenshot is completely black or
     * transparent, which indicates a `FLAG_SECURE` surface blackout (especially on Android 11-13
     * where `AccessibilityService.takeScreenshot` returns a black frame with visible system bars
     * rather than `ERROR_TAKE_SCREENSHOT_SECURE_WINDOW`).
     */
    fun isBlankOrSecurePixels(
        width: Int,
        height: Int,
        pixelAt: (x: Int, y: Int) -> Int,
    ): Boolean {
        if (width <= 0 || height <= 0) return true
        val startX: Int
        val endX: Int
        val startY: Int
        val endY: Int
        if (width >= SMALL_DIMENSION_THRESHOLD && height >= SMALL_DIMENSION_THRESHOLD) {
            startX = (width * CONTENT_INSET_X_RATIO).roundToInt().coerceIn(0, width - 1)
            endX = (width * (1f - CONTENT_INSET_X_RATIO)).roundToInt().coerceIn(startX + 1, width)
            startY = (height * CONTENT_INSET_Y_RATIO).roundToInt().coerceIn(0, height - 1)
            endY = (height * (1f - CONTENT_INSET_Y_RATIO)).roundToInt().coerceIn(startY + 1, height)
        } else {
            startX = 0
            endX = width
            startY = 0
            endY = height
        }
        val regionWidth = (endX - startX).coerceAtLeast(1)
        val regionHeight = (endY - startY).coerceAtLeast(1)
        val stepX = (regionWidth / SAMPLE_GRID).coerceAtLeast(1)
        val stepY = (regionHeight / SAMPLE_GRID).coerceAtLeast(1)

        var totalSamples = 0
        var blankSamples = 0
        val coreStartX = (width * CORE_INSET_RATIO).roundToInt().coerceIn(startX, endX - 1)
        val coreEndX = (width * (1f - CORE_INSET_RATIO)).roundToInt().coerceIn(coreStartX + 1, endX)
        val coreStartY = (height * CORE_INSET_RATIO).roundToInt().coerceIn(startY, endY - 1)
        val coreEndY = (height * (1f - CORE_INSET_RATIO)).roundToInt().coerceIn(coreStartY + 1, endY)
        var y = startY
        while (y < endY) {
            var x = startX
            while (x < endX) {
                val pixel = pixelAt(x, y)
                val alpha = (pixel ushr 24) and 0xFF
                val rgb = pixel and 0x00FFFFFF
                val isBlank = alpha == 0 || rgb == 0
                // Any non-black pixel inside the interior core immediately indicates visible app UI.
                if (!isBlank && x in coreStartX until coreEndX && y in coreStartY until coreEndY) {
                    return false
                }
                totalSamples++
                if (isBlank) {
                    blankSamples++
                }
                x += stepX
            }
            y += stepY
        }
        if (totalSamples == 0) return true
        // Tolerate up to 1% non-black pixels near the outer margin (e.g. OEM edge gesture handles)
        // on Android 14 FLAG_SECURE redacted frames while rejecting any visible interior UI.
        return (blankSamples.toFloat() / totalSamples.toFloat()) >= SECURE_BLANK_RATIO_THRESHOLD
    }

    private const val CORE_INSET_RATIO = 0.12f
    private const val SECURE_BLANK_RATIO_THRESHOLD = 0.99f
}

object BitmapDownsampleCalculator {
    /**
     * Computes the largest power-of-2 `BitmapFactory.Options.inSampleSize` so that the decoded
     * long edge remains >= [maxLongEdgePx] (avoiding blurry over-downsampling while cutting native
     * bitmap memory by 4x-16x on high-DPI displays).
     */
    fun calculateInSampleSize(
        srcWidth: Int,
        srcHeight: Int,
        maxLongEdgePx: Int,
    ): Int {
        if (srcWidth <= 0 || srcHeight <= 0 || maxLongEdgePx <= 0) return 1
        val longEdge = max(srcWidth, srcHeight)
        var sampleSize = 1
        while ((longEdge / (sampleSize * 2)) >= maxLongEdgePx) {
            sampleSize *= 2
        }
        return sampleSize
    }
}

class ScreenshotRetryPolicy(
    val minCaptureIntervalMs: Long = DEFAULT_MIN_CAPTURE_INTERVAL_MS,
    private val backoffDelaysMs: LongArray = DEFAULT_BACKOFF_DELAYS_MS,
) {
    val maxRetries: Int
        get() = backoffDelaysMs.size

    fun requiredProactiveDelayMs(lastAttemptMs: Long, nowMs: Long): Long {
        if (lastAttemptMs <= 0L) return 0L
        val elapsed = nowMs - lastAttemptMs
        if (elapsed < 0L || elapsed >= minCaptureIntervalMs) return 0L
        return minCaptureIntervalMs - elapsed
    }

    fun retryDelayForAttempt(retryIndex: Int): Long? {
        if (retryIndex !in backoffDelaysMs.indices) return null
        return backoffDelaysMs[retryIndex]
    }

    companion object {
        const val DEFAULT_MIN_CAPTURE_INTERVAL_MS = 1_050L
        val DEFAULT_BACKOFF_DELAYS_MS = longArrayOf(1_100L, 1_500L, 2_000L)
    }
}
