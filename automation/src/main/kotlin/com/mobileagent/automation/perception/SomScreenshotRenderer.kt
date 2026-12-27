package com.mobileagent.automation.perception

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.util.Base64
import com.mobileagent.core.model.CompactUiNode
import com.mobileagent.core.model.SomCoordinateMapper
import com.mobileagent.core.model.TraceAttachmentCacheManager
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min

data class SomRenderResult(
    val imageBytes: ByteArray,
    val imageBase64: String,
    val width: Int,
    val height: Int,
    val screenshotPath: String? = null,
)

/**
 * Renders numbered Set-of-Mark (SoM) bounding boxes and high-contrast corner badges onto a
 * screenshot for every interactive [CompactUiNode]. The screenshot is scaled proportionally to a
 * long edge of at most [maxLongEdgePx] and compressed as JPEG.
 */
class SomScreenshotRenderer(
    private val maxLongEdgePx: Int = DEFAULT_MAX_LONG_EDGE_PX,
    private val jpegQuality: Int = DEFAULT_JPEG_QUALITY,
    private val maxCacheBytes: Long = MAX_TRACE_CACHE_BYTES,
    private val maxCacheAgeMs: Long = TraceAttachmentCacheManager.DEFAULT_MAX_AGE_MS,
) {
    val targetMaxLongEdgePx: Int
        get() = maxLongEdgePx

    /**
     * Avoids a redundant JPEG decode/re-encode pass when there are no interactive SoM marks to
     * draw and the incoming JPEG is already within [maxLongEdgePx].
     */
    fun passThroughUnmarkedJpeg(
        jpegBytes: ByteArray,
        width: Int,
        height: Int,
        traceCacheDir: File? = null,
        runId: String? = null,
        stepIndex: Int? = null,
        timestampMs: Long = System.currentTimeMillis(),
    ): SomRenderResult? {
        if (jpegBytes.isEmpty() || width <= 0 || height <= 0) return null
        if (max(width, height) > maxLongEdgePx) return null
        val base64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
        val savedPath = writeToTraceCacheIfNeeded(
            traceCacheDir = traceCacheDir,
            bytes = jpegBytes,
            runId = runId,
            stepIndex = stepIndex,
            timestampMs = timestampMs,
        )
        return SomRenderResult(
            imageBytes = jpegBytes,
            imageBase64 = base64,
            width = width,
            height = height,
            screenshotPath = savedPath,
        )
    }

    fun render(
        screenshot: Bitmap,
        nodes: List<CompactUiNode>,
        screenWidth: Int,
        screenHeight: Int,
        traceCacheDir: File? = null,
        runId: String? = null,
        stepIndex: Int? = null,
        timestampMs: Long = System.currentTimeMillis(),
    ): SomRenderResult? {
        if (screenshot.isRecycled || screenshot.width <= 0 || screenshot.height <= 0) return null
        val (canvasWidth, canvasHeight) = SomCoordinateMapper.scaleForSom(
            originalWidth = screenshot.width,
            originalHeight = screenshot.height,
            maxLongEdgePx = maxLongEdgePx,
        )
        if (canvasWidth <= 0 || canvasHeight <= 0) return null

        // Node bounds are in display pixel coordinates; fall back to screenshot size if unknown.
        val sourceWidth = if (screenWidth > 0) screenWidth else screenshot.width
        val sourceHeight = if (screenHeight > 0) screenHeight else screenshot.height

        val canvasBitmap = try {
            Bitmap.createBitmap(canvasWidth, canvasHeight, Bitmap.Config.ARGB_8888)
        } catch (t: Throwable) {
            return null
        }
        try {
            val canvas = Canvas(canvasBitmap)
            val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(screenshot, null, Rect(0, 0, canvasWidth, canvasHeight), bitmapPaint)
            drawMarks(canvas, nodes, sourceWidth, sourceHeight, canvasWidth, canvasHeight)

            val bytes = ByteArrayOutputStream().use { out ->
                val compressed = canvasBitmap.compress(
                    Bitmap.CompressFormat.JPEG,
                    jpegQuality.coerceIn(1, 100),
                    out,
                )
                if (!compressed) return null
                out.toByteArray()
            }
            if (bytes.isEmpty()) return null
            val base64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            val savedPath = writeToTraceCacheIfNeeded(
                traceCacheDir = traceCacheDir,
                bytes = bytes,
                runId = runId,
                stepIndex = stepIndex,
                timestampMs = timestampMs,
            )
            return SomRenderResult(
                imageBytes = bytes,
                imageBase64 = base64,
                width = canvasWidth,
                height = canvasHeight,
                screenshotPath = savedPath,
            )
        } catch (t: Throwable) {
            return null
        } finally {
            runCatching { canvasBitmap.recycle() }
        }
    }

    private fun drawMarks(
        canvas: Canvas,
        nodes: List<CompactUiNode>,
        sourceWidth: Int,
        sourceHeight: Int,
        canvasWidth: Int,
        canvasHeight: Int,
    ) {
        val interactiveNodes = nodes.filter { it.isInteractive }.sortedBy { it.nodeId }
        if (interactiveNodes.isEmpty()) return

        val minEdge = min(canvasWidth, canvasHeight).toFloat()
        val strokeWidth = (minEdge * 0.0045f).coerceIn(2.5f, 6f)
        val badgeTextSize = (minEdge * 0.034f).coerceIn(22f, 46f)

        val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(170, 0, 0, 0)
            this.strokeWidth = strokeWidth + 2.5f
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            this.strokeWidth = strokeWidth
        }
        val badgeBackgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        val badgeOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            this.strokeWidth = max(1.5f, strokeWidth * 0.5f)
            color = Color.argb(200, 0, 0, 0)
        }
        val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.LEFT
            typeface = Typeface.DEFAULT_BOLD
            textSize = badgeTextSize
            isFakeBoldText = true
        }

        val textBounds = Rect()
        val paddingH = badgeTextSize * 0.32f
        val paddingV = badgeTextSize * 0.20f
        val minBadgeSize = badgeTextSize * 1.15f

        interactiveNodes.forEachIndexed { index, node ->
            val box = SomCoordinateMapper.scaleBoundsToCanvas(
                bounds = node.bounds,
                screenWidth = sourceWidth,
                screenHeight = sourceHeight,
                canvasWidth = canvasWidth,
                canvasHeight = canvasHeight,
            )
            if (box.width <= 0 || box.height <= 0) return@forEachIndexed

            val color = PALETTE[index % PALETTE.size]
            val boxRect = RectF(box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat())
            canvas.drawRect(boxRect, haloPaint)
            borderPaint.color = color
            canvas.drawRect(boxRect, borderPaint)

            val label = node.nodeId.toString()
            badgeTextPaint.getTextBounds(label, 0, label.length, textBounds)
            val badgeWidth = (textBounds.width() + paddingH * 2f).coerceAtLeast(minBadgeSize)
            val badgeHeight = (textBounds.height() + paddingV * 2f).coerceAtLeast(minBadgeSize)
            val badgeLeft = box.left.toFloat().coerceIn(0f, max(0f, canvasWidth - badgeWidth))
            val badgeTop = box.top.toFloat().coerceIn(0f, max(0f, canvasHeight - badgeHeight))
            val badgeRect = RectF(badgeLeft, badgeTop, badgeLeft + badgeWidth, badgeTop + badgeHeight)
            val cornerRadius = badgeHeight * 0.2f
            badgeBackgroundPaint.color = color
            canvas.drawRoundRect(badgeRect, cornerRadius, cornerRadius, badgeBackgroundPaint)
            canvas.drawRoundRect(badgeRect, cornerRadius, cornerRadius, badgeOutlinePaint)

            val baselineX = badgeLeft + (badgeWidth - textBounds.width()) / 2f - textBounds.left
            val baselineY = badgeTop + (badgeHeight - textBounds.height()) / 2f - textBounds.top
            canvas.drawText(label, baselineX, baselineY, badgeTextPaint)
        }
    }

    private fun writeToTraceCacheIfNeeded(
        traceCacheDir: File?,
        bytes: ByteArray,
        runId: String?,
        stepIndex: Int?,
        timestampMs: Long,
    ): String? {
        if (traceCacheDir == null) return null
        return try {
            if (!traceCacheDir.exists() && !traceCacheDir.mkdirs()) return null
            val safeRunId = sanitizeFileToken(runId) ?: DEFAULT_RUN_TOKEN
            val step = stepIndex?.coerceAtLeast(0) ?: 0
            val file = File(traceCacheDir, "som_${safeRunId}_${step}_${timestampMs}.jpg")
            FileOutputStream(file).use { out -> out.write(bytes) }
            val cacheManager = TraceAttachmentCacheManager(
                cacheDir = traceCacheDir,
                maxBytes = maxCacheBytes,
                maxAgeMs = maxCacheAgeMs,
            )
            cacheManager.touch(file)
            cacheManager.cleanup(keepFile = file)
            file.absolutePath
        } catch (t: Throwable) {
            null
        }
    }

    private fun sanitizeFileToken(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return trimmed.replace(UNSAFE_FILE_CHARS, "_").take(MAX_RUN_ID_LENGTH).takeIf { it.isNotEmpty() }
    }

    companion object {
        const val DEFAULT_MAX_LONG_EDGE_PX = 1080
        const val DEFAULT_JPEG_QUALITY = 75
        const val MAX_TRACE_CACHE_BYTES = 200L * 1024L * 1024L

        private const val DEFAULT_RUN_TOKEN = "run"
        private const val MAX_RUN_ID_LENGTH = 64
        private val UNSAFE_FILE_CHARS = Regex("[^A-Za-z0-9._-]")
        private val PALETTE = intArrayOf(
            0xFFD32F2F.toInt(),
            0xFF1976D2.toInt(),
            0xFF388E3C.toInt(),
            0xFFF57C00.toInt(),
            0xFF7B1FA2.toInt(),
            0xFF0097A7.toInt(),
            0xFFC2185B.toInt(),
            0xFF303F9F.toInt(),
        )
    }
}
