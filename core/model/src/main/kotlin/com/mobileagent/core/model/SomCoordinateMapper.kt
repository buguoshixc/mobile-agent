package com.mobileagent.core.model

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure-Kotlin Set-of-Mark (SoM) coordinate mapping between real screen pixels and the
 * normalized [0, 1000] coordinate space exposed to Vision-Language Models.
 */
object SomCoordinateMapper {
    const val NORMALIZED_MIN = 0
    const val NORMALIZED_MAX = 1000

    fun toNormalized(
        pixelX: Int,
        pixelY: Int,
        screenWidth: Int,
        screenHeight: Int,
    ): NormalizedPoint {
        val nx = mapPixelAxisToNormalized(pixelX, screenWidth)
        val ny = mapPixelAxisToNormalized(pixelY, screenHeight)
        return NormalizedPoint(nx, ny)
    }

    fun toPixel(
        normX: Int,
        normY: Int,
        screenWidth: Int,
        screenHeight: Int,
    ): Pair<Int, Int> {
        val px = mapNormalizedAxisToPixel(normX, screenWidth)
        val py = mapNormalizedAxisToPixel(normY, screenHeight)
        return px to py
    }

    fun toPixel(
        point: NormalizedPoint,
        screenWidth: Int,
        screenHeight: Int,
    ): Pair<Int, Int> = toPixel(point.x, point.y, screenWidth, screenHeight)

    fun toNormalizedBounds(
        bounds: UiBounds,
        screenWidth: Int,
        screenHeight: Int,
    ): NormalizedBounds {
        val left = mapPixelAxisToNormalized(bounds.left, screenWidth)
        val top = mapPixelAxisToNormalized(bounds.top, screenHeight)
        val right = mapPixelAxisToNormalized(bounds.right, screenWidth).coerceAtLeast(left)
        val bottom = mapPixelAxisToNormalized(bounds.bottom, screenHeight).coerceAtLeast(top)
        return NormalizedBounds(left = left, top = top, right = right, bottom = bottom)
    }

    fun toPixelBounds(
        bounds: NormalizedBounds,
        screenWidth: Int,
        screenHeight: Int,
    ): UiBounds {
        val left = mapNormalizedAxisToPixel(bounds.left, screenWidth)
        val top = mapNormalizedAxisToPixel(bounds.top, screenHeight)
        val right = mapNormalizedAxisToPixel(bounds.right, screenWidth).coerceAtLeast(left)
        val bottom = mapNormalizedAxisToPixel(bounds.bottom, screenHeight).coerceAtLeast(top)
        return UiBounds(left = left, top = top, right = right, bottom = bottom)
    }

    /**
     * Scales a screenshot proportionally so that its longest edge does not exceed [maxLongEdgePx].
     */
    fun scaleForSom(
        originalWidth: Int,
        originalHeight: Int,
        maxLongEdgePx: Int = 1080,
    ): Pair<Int, Int> {
        if (originalWidth <= 0 || originalHeight <= 0) return 0 to 0
        val limit = maxLongEdgePx.coerceAtLeast(1)
        val longEdge = max(originalWidth, originalHeight)
        if (longEdge <= limit) return originalWidth to originalHeight
        val ratio = limit.toDouble() / longEdge.toDouble()
        val scaledW = (originalWidth * ratio).roundToInt().coerceAtLeast(1)
        val scaledH = (originalHeight * ratio).roundToInt().coerceAtLeast(1)
        return scaledW to scaledH
    }

    /**
     * Maps a pixel bounding box from the original display coordinates onto a scaled SoM canvas.
     */
    fun scaleBoundsToCanvas(
        bounds: UiBounds,
        screenWidth: Int,
        screenHeight: Int,
        canvasWidth: Int,
        canvasHeight: Int,
    ): UiBounds {
        if (screenWidth <= 0 || screenHeight <= 0 || canvasWidth <= 0 || canvasHeight <= 0) {
            return UiBounds(0, 0, 0, 0)
        }
        val sx = canvasWidth.toDouble() / screenWidth.toDouble()
        val sy = canvasHeight.toDouble() / screenHeight.toDouble()
        val left = (bounds.left * sx).roundToInt().coerceIn(0, canvasWidth)
        val top = (bounds.top * sy).roundToInt().coerceIn(0, canvasHeight)
        val right = (bounds.right * sx).roundToInt().coerceIn(left, canvasWidth)
        val bottom = (bounds.bottom * sy).roundToInt().coerceIn(top, canvasHeight)
        return UiBounds(left, top, right, bottom)
    }

    private fun mapPixelAxisToNormalized(pixel: Int, axisSize: Int): Int {
        if (axisSize <= 0) return NORMALIZED_MIN
        val clamped = pixel.coerceIn(0, axisSize)
        return ((clamped.toDouble() / axisSize.toDouble()) * NORMALIZED_MAX)
            .roundToInt()
            .coerceIn(NORMALIZED_MIN, NORMALIZED_MAX)
    }

    private fun mapNormalizedAxisToPixel(normalized: Int, axisSize: Int): Int {
        if (axisSize <= 0) return 0
        val clamped = normalized.coerceIn(NORMALIZED_MIN, NORMALIZED_MAX)
        val maxPixel = (axisSize - 1).coerceAtLeast(0)
        return ((clamped.toDouble() / NORMALIZED_MAX.toDouble()) * maxPixel)
            .roundToInt()
            .coerceIn(0, maxPixel)
    }
}
