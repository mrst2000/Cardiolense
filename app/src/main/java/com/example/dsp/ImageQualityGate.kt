package com.example.dsp

import android.graphics.Bitmap
import android.graphics.Matrix
import com.example.data.model.QualityAssessment
import kotlin.math.min

/**
 * Pure Kotlin Stage 1 capture quality gate:
 * - Normalizes portrait ECG captures by rotating 90° clockwise to landscape (time runs left-to-right).
 * - Measures image sharpness via discrete 3x3 Laplacian variance on luminance.
 * - Measures highlight clipping / flash glare fraction (luminance >= 248).
 */
object ImageQualityGate {

    private const val BLUR_VARIANCE_THRESHOLD = 42f
    private const val GLARE_FRACTION_THRESHOLD = 0.24f

    data class PreparedImage(
        val landscapeBitmap: Bitmap,
        val assessment: QualityAssessment
    )

    fun evaluateAndNormalize(source: Bitmap): PreparedImage {
        val wasPortrait = source.height > source.width
        val landscape = if (wasPortrait) {
            val matrix = Matrix().apply { postRotate(90f) }
            Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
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
                "Auto-rotated portrait sheet to landscape. Sharpness and exposure verified."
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

    /**
     * Prepares two overlapping 1024x1024 landscape tiles (left half & right half with 12% center overlap)
     * so thin 0.5-1.0 mm ST-segment deviations are preserved at full U-Net input resolution.
     */
    data class DualTiles(
        val leftTile: Bitmap,
        val rightTile: Bitmap,
        val overlapFraction: Float = 0.12f
    )

    fun buildOverlappingTiles(landscape: Bitmap, tileSize: Int = 1024): DualTiles {
        val w = landscape.width
        val h = landscape.height
        val overlapFraction = 0.12f
        val leftWidth = ((w * (0.5f + overlapFraction / 2f)).toInt()).coerceIn(1, w)
        val rightStartX = ((w * (0.5f - overlapFraction / 2f)).toInt()).coerceIn(0, (w - 1).coerceAtLeast(0))
        val rightWidth = (w - rightStartX).coerceAtLeast(1)

        val leftCrop = Bitmap.createBitmap(landscape, 0, 0, leftWidth, h)
        val rightCrop = Bitmap.createBitmap(landscape, rightStartX, 0, rightWidth, h)

        val leftTile = Bitmap.createScaledBitmap(leftCrop, tileSize, tileSize, true)
        val rightTile = Bitmap.createScaledBitmap(rightCrop, tileSize, tileSize, true)

        if (leftCrop !== landscape) leftCrop.recycle()
        if (rightCrop !== landscape) rightCrop.recycle()

        return DualTiles(leftTile = leftTile, rightTile = rightTile, overlapFraction = overlapFraction)
    }
}
