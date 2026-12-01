package com.example.dsp

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import com.example.data.model.QualityAssessment
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure Kotlin Stage 1 capture quality gate & aspect-ratio-preserving image utilities:
 * - Normalizes portrait ECG captures by rotating -90° counter-clockwise by default
 *   (so Lead I + 1 mV calibration pulse sit top-left and time runs left-to-right).
 * - Measures image sharpness via discrete 3x3 Laplacian variance on luminance.
 * - Measures highlight clipping / flash glare fraction (luminance >= 248).
 * - Provides median paper RGB color estimation for aspect-ratio-preserving U-Net tile padding.
 */
object ImageQualityGate {

    private const val BLUR_VARIANCE_THRESHOLD = 42f
    private const val GLARE_FRACTION_THRESHOLD = 0.24f

    data class PreparedImage(
        val landscapeBitmap: Bitmap,
        val assessment: QualityAssessment
    )

    fun rotateBitmap(source: Bitmap, degrees: Float): Bitmap {
        val norm = ((degrees % 360f) + 360f) % 360f
        if (norm < 0.01f) return source
        val matrix = Matrix().apply { postRotate(norm) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    fun cropBitmapNormalized(
        source: Bitmap,
        leftNorm: Float,
        topNorm: Float,
        rightNorm: Float,
        bottomNorm: Float
    ): Bitmap {
        val l = (leftNorm.coerceIn(0f, 0.92f) * source.width).roundToInt().coerceIn(0, source.width - 2)
        val t = (topNorm.coerceIn(0f, 0.92f) * source.height).roundToInt().coerceIn(0, source.height - 2)
        val r = (rightNorm.coerceIn(0.08f, 1f) * source.width).roundToInt().coerceIn(l + 2, source.width)
        val b = (bottomNorm.coerceIn(0.08f, 1f) * source.height).roundToInt().coerceIn(t + 2, source.height)
        val cropW = (r - l).coerceAtLeast(2)
        val cropH = (b - t).coerceAtLeast(2)
        if (l == 0 && t == 0 && cropW == source.width && cropH == source.height) return source
        return Bitmap.createBitmap(source, l, t, cropW, cropH)
    }

    fun evaluateAndNormalize(
        source: Bitmap,
        autoRotatePortrait: Boolean = true
    ): PreparedImage {
        val wasPortrait = autoRotatePortrait && source.height > source.width
        // Default portrait auto-rotation is -90° counter-clockwise so Lead I + 1mV pulse sit top-left
        val landscape = if (wasPortrait) {
            rotateBitmap(source, -90f)
        } else {
            source
        }

        // Downsample to <= 512px wide for fast, deterministic O(N) quality inspection
        val evalW = min(512, landscape.width).coerceAtLeast(32)
        val evalH = ((landscape.height.toFloat() / landscape.width.toFloat()) * evalW).toInt().coerceAtLeast(32)
        val evalBmp = Bitmap.createScaledBitmap(landscape, evalW, evalH, true)

        val pixels = IntArray(evalW * evalH)
        evalBmp.getPixels(pixels, 0, evalW, 0, 0, evalW, evalH)
        if (evalBmp !== landscape) evalBmp.recycle()

        val luma = FloatArray(evalW * evalH)
        var clippedCount = 0
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            val y = 0.299f * r + 0.587f * g + 0.114f * b
            luma[i] = y
            if (r >= 250 && g >= 250 && b >= 250) {
                clippedCount++
            }
        }

        // Discrete 4-neighbor Laplacian variance
        var sumLap = 0.0
        var sumLapSq = 0.0
        var count = 0
        for (y in 1 until evalH - 1) {
            val rowOffset = y * evalW
            for (x in 1 until evalW - 1) {
                val idx = rowOffset + x
                val lap = (
                    -4.0 * luma[idx] +
                        luma[idx - 1] +
                        luma[idx + 1] +
                        luma[idx - evalW] +
                        luma[idx + evalW]
                    )
                sumLap += lap
                sumLapSq += lap * lap
                count++
            }
        }

        val meanLap = if (count > 0) sumLap / count else 0.0
        val variance = if (count > 0) ((sumLapSq / count) - meanLap * meanLap).toFloat().coerceAtLeast(0f) else 0f
        val glareFraction = clippedCount.toFloat() / pixels.size.coerceAtLeast(1)

        val isBlurry = variance < BLUR_VARIANCE_THRESHOLD
        val isOverexposed = glareFraction > GLARE_FRACTION_THRESHOLD

        val summary = when {
            isBlurry && isOverexposed ->
                "Image appears blurry and overexposed (glare ${(glareFraction * 100).toInt()}%). Rescan under even lighting for best ST accuracy."
            isBlurry ->
                "Low sharpness detected (focus score ${variance.toInt()}). Hold steady or rescan so thin ST-segment lines stay crisp."
            isOverexposed ->
                "High highlight glare detected (${(glareFraction * 100).toInt()}% clipped). Tilt slightly to eliminate overhead reflections."
            wasPortrait ->
                "Auto-rotated portrait sheet -90° to landscape. Sharpness and exposure verified."
            else ->
                "Capture quality verified (sharpness ${variance.toInt()}, glare ${(glareFraction * 100).toInt()}%)."
        }

        return PreparedImage(
            landscapeBitmap = landscape,
            assessment = QualityAssessment(
                sharpnessVariance = variance,
                glareFraction = glareFraction,
                wasRotatedToLandscape = wasPortrait,
                isBlurry = isBlurry,
                isOverexposed = isOverexposed,
                summaryMessage = summary
            )
        )
    }

    data class LetterboxFit(
        val fitW: Int,
        val fitH: Int,
        val padX: Int,
        val padY: Int,
        val boxSize: Int = 1024
    )

    /**
     * Fits an arbitrary landscape ECG bitmap proportionally inside `1024 x 1024` WITHOUT stretching,
     * centered for a fast single-pass U-Net inference.
     */
    fun computeLetterboxFit(
        origW: Int,
        origH: Int,
        boxSize: Int = 1024
    ): LetterboxFit {
        val safeW = origW.coerceAtLeast(1)
        val safeH = origH.coerceAtLeast(1)
        val scale = min(boxSize.toFloat() / safeW, boxSize.toFloat() / safeH)
        val fitW = (safeW * scale).roundToInt().coerceIn(1, boxSize)
        val fitH = (safeH * scale).roundToInt().coerceIn(1, boxSize)
        val padX = ((boxSize - fitW) / 2).coerceAtLeast(0)
        val padY = ((boxSize - fitH) / 2).coerceAtLeast(0)
        return LetterboxFit(fitW = fitW, fitH = fitH, padX = padX, padY = padY, boxSize = boxSize)
    }

    /**
     * Computes full-resolution local ink refinement working dimensions (`workW <= 1800`,
     * preserving exact cropped aspect ratio).
     */
    fun computeHighResWorkingDimensions(
        origW: Int,
        origH: Int,
        maxWorkWidth: Int = 1800
    ): Pair<Int, Int> {
        val safeW = origW.coerceAtLeast(1)
        val safeH = origH.coerceAtLeast(1)
        val workW = min(maxWorkWidth, safeW).coerceAtLeast(160)
        val workH = (workW * (safeH.toFloat() / safeW.toFloat())).roundToInt().coerceAtLeast(120)
        return workW to workH
    }

    /**
     * Estimates the median paper RGB color of an ECG sheet by sampling across a grid,
     * so border padding outside sliding 1024x1024 U-Net windows blends seamlessly as paper
     * instead of creating artificial black edges.
     */
    fun estimateMedianPaperColor(bitmap: Bitmap): Int {
        val w = bitmap.width
        val h = bitmap.height
        val stepX = (w / 32).coerceAtLeast(1)
        val stepY = (h / 24).coerceAtLeast(1)
        val rs = ArrayList<Int>(900)
        val gs = ArrayList<Int>(900)
        val bs = ArrayList<Int>(900)

        var y = stepY / 2
        while (y < h) {
            var x = stepX / 2
            while (x < w) {
                val px = bitmap.getPixel(x, y)
                rs.add((px shr 16) and 0xFF)
                gs.add((px shr 8) and 0xFF)
                bs.add(px and 0xFF)
                x += stepX
            }
            y += stepY
        }

        if (rs.isEmpty()) return Color.rgb(248, 242, 242)
        rs.sort()
        gs.sort()
        bs.sort()
        // 65th percentile favors paper background over darker ink traces
        val idx = (rs.size * 0.65f).toInt().coerceIn(0, rs.lastIndex)
        return Color.rgb(rs[idx], gs[idx], bs[idx])
    }
}
