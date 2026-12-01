package com.example.dsp

import com.example.data.model.CalibrationReport
import com.example.data.model.EcgScanConfig
import com.example.data.model.PaperLayout
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure Kotlin Stage 2 Grid Calibration & 1 mV Square Pulse Cross-Check:
 * - Projects the stitched U-Net grid probability mask horizontally & vertically.
 * - Uses 1D normalized autocorrelation to locate the dominant 5 mm major grid box spacing.
 * - Scans the left calibration margin for the printed 1 mV square pulse (10 mm tall x 5 mm wide
 *   at 25 mm/s, 10 mm/mV) and flags a Calibration Warning if grid and pulse disagree by >10%.
 */
object CalibrationVerifier {

    fun calibrate(
        gridMask: FloatArray,
        traceMask: FloatArray,
        width: Int,
        height: Int,
        config: EcgScanConfig,
        detectedLayout: PaperLayout
    ): CalibrationReport {
        // 1. Horizontal & vertical 1D projections of grid probability map
        val projX = FloatArray(width)
        val projY = FloatArray(height)
        for (y in 0 until height) {
            val rowOff = y * width
            var rowSum = 0f
            for (x in 0 until width) {
                val g = gridMask[rowOff + x]
                projX[x] += g
                rowSum += g
            }
            projY[y] = rowSum / width.coerceAtLeast(1)
        }
        for (x in 0 until width) {
            projX[x] /= height.coerceAtLeast(1)
        }

        // Standard 12-lead ECG paper is ~265 mm wide (10s @ 25 mm/s + margins) x ~190 mm tall
        val fallbackPxPerMmX = (width / 265f).coerceIn(2.0f, 30f)
        val fallbackPxPerMmY = (height / 190f).coerceIn(2.0f, 30f)

        val (lagX, confX) = findMajorGridPeriodAutocorrelation(
            signal = projX,
            minLag = max(10, (fallbackPxPerMmX * 2.5f).toInt()),
            maxLag = min(width / 4, (fallbackPxPerMmX * 10f).toInt())
        )
        val (lagY, confY) = findMajorGridPeriodAutocorrelation(
            signal = projY,
            minLag = max(10, (fallbackPxPerMmY * 2.5f).toInt()),
            maxLag = min(height / 4, (fallbackPxPerMmY * 10f).toInt())
        )

        val pxPerMmX = if (confX >= 0.14f && lagX > 0) lagX / 5f else fallbackPxPerMmX
        val pxPerMmY = if (confY >= 0.14f && lagY > 0) lagY / 5f else fallbackPxPerMmY
        val gridConf = ((confX + confY) * 0.5f).coerceIn(0f, 1f)

        // 2. Scan left margin (0..12% width) of trace mask for the 1 mV square calibration pulse
        val expectedHeightMm = config.gain.mmPerMv // 10 mm @ 10 mm/mV, 5 mm @ 5 mm/mV
        val expectedWidthMm = config.speed.mmPerSec * 0.2f // 5 mm @ 25 mm/s, 10 mm @ 50 mm/s

        val pulseCheck = detectCalibrationPulse(
            traceMask = traceMask,
            width = width,
            height = height,
            pxPerMmX = pxPerMmX,
            pxPerMmY = pxPerMmY,
            expectedHeightMm = expectedHeightMm,
            expectedWidthMm = expectedWidthMm
        )

        val disagreementPct = if (pulseCheck.detected) {
            (abs(pulseCheck.heightMm - expectedHeightMm) / expectedHeightMm * 100f)
        } else {
            0f
        }
        val hasWarning = (pulseCheck.detected && disagreementPct > 10f) || gridConf < 0.08f

        val pulseLabel = when {
            pulseCheck.detected && !hasWarning -> "1mV Pulse OK"
            pulseCheck.detected && hasWarning -> "Pulse Check ${disagreementPct.toInt()}% Off"
            else -> "Grid Calibrated"
        }

        val badgeSummary = "${config.speed.displayName} • ${config.gain.displayName} • $pulseLabel"

        return CalibrationReport(
            pixelsPerMmX = pxPerMmX,
            pixelsPerMmY = pxPerMmY,
            gridSpacingConfidence = gridConf,
            calibrationPulseDetected = pulseCheck.detected,
            pulseHeightMm = pulseCheck.heightMm,
            pulseWidthMm = pulseCheck.widthMm,
            disagreementPercent = disagreementPct,
            hasCalibrationWarning = hasWarning,
            detectedLayout = detectedLayout,
            badgeSummary = badgeSummary
        )
    }

    private fun findMajorGridPeriodAutocorrelation(
        signal: FloatArray,
        minLag: Int,
        maxLag: Int
    ): Pair<Int, Float> {
        val n = signal.size
        if (n < 32 || minLag >= maxLag) return 0 to 0f

        var mean = 0.0
        for (v in signal) mean += v
        mean /= n

        val centered = DoubleArray(n) { signal[it] - mean }
        var zeroLagEnergy = 0.0
        for (v in centered) zeroLagEnergy += v * v
        if (zeroLagEnergy < 1e-8) return 0 to 0f

        var bestLag = 0
        var bestScore = -1.0
        val upper = min(maxLag, n / 2)
        for (lag in minLag..upper) {
            var corr = 0.0
            val count = n - lag
            for (i in 0 until count) {
                corr += centered[i] * centered[i + lag]
            }
            val norm = corr / (zeroLagEnergy * (count.toDouble() / n.toDouble())).coerceAtLeast(1e-8)
            if (norm > bestScore) {
                bestScore = norm
                bestLag = lag
            }
        }
        return bestLag to bestScore.toFloat().coerceIn(0f, 1f)
    }

    private data class PulseDetection(
        val detected: Boolean,
        val heightMm: Float,
        val widthMm: Float
    )

    private fun detectCalibrationPulse(
        traceMask: FloatArray,
        width: Int,
        height: Int,
        pxPerMmX: Float,
        pxPerMmY: Float,
        expectedHeightMm: Float,
        expectedWidthMm: Float
    ): PulseDetection {
        val marginWidth = (width * 0.12f).toInt().coerceIn(16, width)
        // Inspect the upper-middle lead band region for a rectangular pulse step
        val bandTop = (height * 0.08f).toInt()
        val bandBottom = (height * 0.35f).toInt().coerceAtLeast(bandTop + 16)

        val colCentroid = FloatArray(marginWidth) { Float.NaN }
        for (x in 0 until marginWidth) {
            var wSum = 0f
            var ySum = 0f
            for (y in bandTop until bandBottom) {
                val p = traceMask[y * width + x]
                if (p >= 0.30f) {
                    wSum += p
                    ySum += y * p
                }
            }
            if (wSum > 0.4f) {
                colCentroid[x] = ySum / wSum
            }
        }

        val validYs = colCentroid.filter { !it.isNaN() }.sorted()
        if (validYs.size < 8) {
            return PulseDetection(false, expectedHeightMm, expectedWidthMm)
        }

        // Baseline is near the 75th percentile Y (lower on screen), pulse plateau near 15th percentile Y (higher)
        val baselineY = validYs[(validYs.size * 0.78f).toInt().coerceIn(0, validYs.lastIndex)]
        val topY = validYs[(validYs.size * 0.15f).toInt().coerceIn(0, validYs.lastIndex)]
        val stepPx = (baselineY - topY).coerceAtLeast(0f)
        val heightMm = stepPx / pxPerMmY.coerceAtLeast(1f)

        // Count contiguous columns near the pulse plateau
        val plateauThresholdY = baselineY - stepPx * 0.65f
        var plateauCols = 0
        var maxRun = 0
        for (y in colCentroid) {
            if (!y.isNaN() && y <= plateauThresholdY) {
                plateauCols++
                if (plateauCols > maxRun) maxRun = plateauCols
            } else {
                plateauCols = 0
            }
        }
        val widthMm = maxRun / pxPerMmX.coerceAtLeast(1f)

        val plausible = heightMm in (expectedHeightMm * 0.55f)..(expectedHeightMm * 1.45f) &&
            widthMm in (expectedWidthMm * 0.45f)..(expectedWidthMm * 1.75f)

        return if (plausible) {
            PulseDetection(true, heightMm, widthMm)
        } else {
            PulseDetection(false, expectedHeightMm, expectedWidthMm)
        }
    }
}
