package com.mobileagent.automation.perception

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenshotHardeningTest {

    @Test
    fun secureDetectorCatchesFullBlackAndAndroid11To13BlackContentWithStatusBar() {
        val width = 1080
        val height = 2400

        // Completely black screenshot
        assertTrue(
            ScreenshotSecurityDetector.isBlankOrSecurePixels(width, height) { _, _ -> 0xFF000000.toInt() },
        )

        // Completely transparent screenshot
        assertTrue(
            ScreenshotSecurityDetector.isBlankOrSecurePixels(width, height) { _, _ -> 0x00000000 },
        )

        // Android 11-13 FLAG_SECURE blackout: white system status bar & nav bar, pure black app content
        assertTrue(
            ScreenshotSecurityDetector.isBlankOrSecurePixels(width, height) { _, y ->
                if (y < 120 || y >= 2280) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
            },
        )

        // Normal dark-mode app with UI pixels in the interior content area
        assertFalse(
            ScreenshotSecurityDetector.isBlankOrSecurePixels(width, height) { x, y ->
                if (x in 400..600 && y in 1000..1200) 0xFF1E88E5.toInt() else 0xFF000000.toInt()
            },
        )

        // Invalid dimensions
        assertTrue(ScreenshotSecurityDetector.isBlankOrSecurePixels(0, 100) { _, _ -> 0xFFFFFFFF.toInt() })
        assertTrue(ScreenshotSecurityDetector.isBlankOrSecurePixels(100, 0) { _, _ -> 0xFFFFFFFF.toInt() })

        // Android 14 FLAG_SECURE blackout with a thin OEM sidebar handle near the right edge
        assertTrue(
            ScreenshotSecurityDetector.isBlankOrSecurePixels(width, height) { x, y ->
                if (x >= 1020 && y in 900..1100) 0xFFCCCCCC.toInt() else 0xFF000000.toInt()
            },
        )
    }

    @Test
    fun downsampleCalculatorPicksPowerOfTwoPreservingTargetLongEdge() {
        assertEquals(2, BitmapDownsampleCalculator.calculateInSampleSize(1440, 3200, 1080))
        assertEquals(2, BitmapDownsampleCalculator.calculateInSampleSize(1080, 2400, 1080))
        assertEquals(1, BitmapDownsampleCalculator.calculateInSampleSize(1080, 1920, 1080))
        assertEquals(4, BitmapDownsampleCalculator.calculateInSampleSize(2160, 4800, 1080))
        assertEquals(1, BitmapDownsampleCalculator.calculateInSampleSize(0, 0, 1080))
    }

    @Test
    fun retryPolicyComputesProactivePacingAndSteppedBackoff() {
        val policy = ScreenshotRetryPolicy()
        assertEquals(0L, policy.requiredProactiveDelayMs(lastAttemptMs = 0L, nowMs = 5_000L))
        assertEquals(650L, policy.requiredProactiveDelayMs(lastAttemptMs = 5_000L, nowMs = 5_400L))
        assertEquals(0L, policy.requiredProactiveDelayMs(lastAttemptMs = 5_000L, nowMs = 6_050L))
        assertEquals(0L, policy.requiredProactiveDelayMs(lastAttemptMs = 5_000L, nowMs = 7_500L))

        assertEquals(3, policy.maxRetries)
        assertEquals(1_100L, policy.retryDelayForAttempt(0))
        assertEquals(1_500L, policy.retryDelayForAttempt(1))
        assertEquals(2_000L, policy.retryDelayForAttempt(2))
        assertNull(policy.retryDelayForAttempt(3))
    }
}
