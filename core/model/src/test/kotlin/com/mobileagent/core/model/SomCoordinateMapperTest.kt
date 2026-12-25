package com.mobileagent.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SomCoordinateMapperTest {

    @Test
    fun pixelToNormalizedAndBackStaysAccurateWithinTwoPixels() {
        val width = 1080
        val height = 2400

        val normCenter = SomCoordinateMapper.toNormalized(540, 1200, width, height)
        assertEquals(NormalizedPoint(500, 500), normCenter)

        val (px, py) = SomCoordinateMapper.toPixel(normCenter, width, height)
        assertTrue(abs(px - 540) <= 2)
        assertTrue(abs(py - 1200) <= 2)

        val sample = SomCoordinateMapper.toNormalized(270, 600, width, height)
        assertEquals(NormalizedPoint(250, 250), sample)
        val (spx, spy) = SomCoordinateMapper.toPixel(sample, width, height)
        assertTrue(abs(spx - 270) <= 2)
        assertTrue(abs(spy - 600) <= 2)
    }

    @Test
    fun outOfRangeCoordinatesAreSafelyClamped() {
        val normNeg = SomCoordinateMapper.toNormalized(-50, -100, 1080, 2400)
        assertEquals(NormalizedPoint(0, 0), normNeg)

        val normOver = SomCoordinateMapper.toNormalized(5000, 9999, 1080, 2400)
        assertEquals(NormalizedPoint(1000, 1000), normOver)

        val (pxMin, pyMin) = SomCoordinateMapper.toPixel(-10, -20, 1080, 2400)
        assertEquals(0 to 0, pxMin to pyMin)

        val (pxMax, pyMax) = SomCoordinateMapper.toPixel(1500, 2000, 1080, 2400)
        assertEquals(1079 to 2399, pxMax to pyMax)
    }

    @Test
    fun zeroDimensionsDoNotDivideByZero() {
        assertEquals(NormalizedPoint(0, 0), SomCoordinateMapper.toNormalized(100, 200, 0, 0))
        assertEquals(0 to 0, SomCoordinateMapper.toPixel(500, 500, 0, 0))
        assertEquals(0 to 0, SomCoordinateMapper.scaleForSom(0, 2400, 1080))
    }

    @Test
    fun normalizedBoundsConversionPreservesOrdering() {
        val raw = UiBounds(left = 108, top = 240, right = 972, bottom = 1200)
        val norm = SomCoordinateMapper.toNormalizedBounds(raw, 1080, 2400)
        assertEquals(NormalizedBounds(100, 100, 900, 500), norm)

        val back = SomCoordinateMapper.toPixelBounds(norm, 1080, 2400)
        assertTrue(back.left <= back.right)
        assertTrue(back.top <= back.bottom)
        assertTrue(abs(back.left - 108) <= 2)
        assertTrue(abs(back.right - 972) <= 2)
        assertTrue(abs(back.bottom - 1200) <= 2)
    }

    @Test
    fun scaleForSomCapsLongestEdgePreservingAspectRatio() {
        // Portrait 1080x2400 -> 486x1080
        val (pw, ph) = SomCoordinateMapper.scaleForSom(1080, 2400, 1080)
        assertEquals(1080, ph)
        assertEquals(486, pw)

        // Landscape 2400x1080 -> 1080x486
        val (lw, lh) = SomCoordinateMapper.scaleForSom(2400, 1080, 1080)
        assertEquals(1080, lw)
        assertEquals(486, lh)

        // Already within limit -> unchanged
        assertEquals(720 to 1000, SomCoordinateMapper.scaleForSom(720, 1000, 1080))
    }

    @Test
    fun scaleBoundsToCanvasMapsCoordinatesProportionally() {
        val raw = UiBounds(108, 240, 540, 1200)
        val scaled = SomCoordinateMapper.scaleBoundsToCanvas(
            bounds = raw,
            screenWidth = 1080,
            screenHeight = 2400,
            canvasWidth = 486,
            canvasHeight = 1080,
        )
        assertEquals(UiBounds(49, 108, 243, 540), scaled)
    }
}
