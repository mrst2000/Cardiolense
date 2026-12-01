package com.example.dsp

import com.example.data.model.CalibrationReport
import com.example.data.model.EcgScanConfig
import com.example.data.model.PaperLayout
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure Kotlin Stage 2 Grid Calibration & 1 mV Square Pulse Cross-Check:
 * - Operates on the aspect-ratio-preserving stitched gridMask (`targetW x targetH`).
 * - Measures BOTH 1 mm fine grid and 5 mm major grid autocorrelation periods on horizontal and
 *   vertical projections, verifying harmonic consistency (`5 * lag1mm ≈ lag5mm`) so calibration
 *   stays locked even on faint pink or grey grids.
 * - Scans the FULL height of the left 15% strip across overlapping horizontal bands to locate
 *   the printed 1 mV square calibration pulse regardless of which row it sits on.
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

        // Standard 12-lead ECG paper is ~265 mm wide x ~190 mm tall (approximate priors)
        val fallbackPxPerMmX = (width / 265f).coerceIn(2.0f, 30f)
        val fallbackPxPerMmY = (height / 190f).coerceIn(2.0f, 30f)

        val (pxPerMmX, confX) = estimateAxisPxPerMm(projX, fallbackPxPerMmX, width)
        val (pxPerMmY, confY) = estimateAxisPxPerMm(projY, fallbackPxPerMmY, height)
        val gridConf = ((confX + confY) * 0.5f).coerceIn(0f, 1f)

        // 2. Scan FULL height of left 15% strip of traceMask for the 1 mV square calibration pulse
        val expectedHeightMm = config.gain.mmPerMv // 10 mm @ 10 mm/mV, 5 mm @ 5 mm/mV
        val expectedWidthMm = config.speed.mmPerSec * 0.2f // 5 mm @ 25 mm/s, 10 mm @ 50 mm/s

        val pulseCheck = detectCalibrationPulseFullHeight(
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

    /**
     * Checks BOTH 1 mm fine grid lag and 5 mm major grid lag via normalized 1D autocorrelation.
     * Boosts confidence when the 5 mm major peak aligns with 5x the 1 mm fine peak.
     */
    private fun estimateAxisPxPerMm(
        projection: FloatArray,
        fallbackPxPerMm: Float,
        axisLength: Int
    ): Pair<Float, Float> {
        val minLag1mm = max(2, (fallbackPxPerMm * 0.45f).roundToInt())
        val maxLag1mm = min(axisLength / 15, (fallbackPxPerMm * 2.2f).roundToInt()).coerceAtLeast(minLag1mm + 1)

        val minLag5mm = max(10, (fallbackPxPerMm * 2.5f).roundToInt())
        val maxLag5mm = min(axisLength / 4, (fallbackPxPerMm * 9.5f).roundToInt()).coerceAtLeast(minLag5mm + 1)

        val (lag1, conf1) = findAutocorrelationPeak(projection, minLag1mm, maxLag1mm)
        val (lag5, conf5) = findAutocorrelationPeak(projection, minLag5mm, maxLag5mm)

        // Check harmonic consistency: 5 * lag1 ≈ lag5 (within 12%)
        val harmonicMatch = lag1 > 0 && lag5 > 0 &&
            abs(lag5 - 5f * lag1) / max(lag5.toFloat(), 1f) <= 0.12f

        return when {
            harmonicMatch && max(conf1, conf5) >= 0.12f -> {
                val refinedPxPerMm = (lag5 / 5f) * 0.7f + lag1.toFloat() * 0.3f
                refinedPxPerMm to min(1f, max(conf5, conf1) * 1.2f)
            }
            conf5 >= 0.14f && lag5 > 0 -> {
                (lag5 / 5f) to conf5
            }
            conf1 >= 0.16f && lag1 > 0 -> {
                lag1.toFloat() to (conf1 * 0.9f)
            }
            else -> {
                fallbackPxPerMm to max(conf5, conf1)
            }
        }
    }

    private fun findAutocorrelationPeak(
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

        val upper = min(maxLag, n / 2)
        val scores = FloatArray(upper + 1) { Float.NEGATIVE_INFINITY }
        for (lag in minLag..upper) {
            var corr = 0.0
            val count = n - lag
            for (i in 0 until count) {
                corr += centered[i] * centered[i + lag]
            }
            scores[lag] = (corr / (zeroLagEnergy * (count.toDouble() / n.toDouble())).coerceAtLeast(1e-8)).toFloat()
        }

        // Prefer true local maxima over monotonic boundary slopes
        var bestLag = 0
        var bestScore = -1f
        for (lag in (minLag + 1) until upper) {
            if (scores[lag] >= scores[lag - 1] && scores[lag] >= scores[lag + 1] && scores[lag] > bestScore) {
                bestScore = scores[lag]
                bestLag = lag
            }
        }
        if (bestLag == 0) {
            for (lag in minLag..upper) {
                if (scores[lag] > bestScore) {
                    bestScore = scores[lag]
                    bestLag = lag
                }
            }
        }
        return bestLag to bestScore.coerceIn(0f, 1f)
    }

    private data class PulseDetection(
        val detected: Boolean,
        val heightMm: Float,
        val widthMm: Float,
        val errorRatio: Float
    )

    /**
     * Scans across the FULL height of the left 15% strip in overlapping horizontal bands
     * so the 1 mV square calibration pulse is found regardless of which row it is printed on.
     */
    private fun detectCalibrationPulseFullHeight(
        traceMask: FloatArray,
        width: Int,
        height: Int,
        pxPerMmX: Float,
        pxPerMmY: Float,
        expectedHeightMm: Float,
        expectedWidthMm: Float
    ): PulseDetection {
        val marginWidth = (width * 0.15f).toInt().coerceIn(16, width)
        val bandH = (height * 0.22f).toInt().coerceIn(28, height)
        val stepY = (bandH * 0.5f).toInt().coerceAtLeast(12)

        var bestMatch: PulseDetection? = null
        var bandTop = 0
        while (bandTop < height - 16) {
            val bandBottom = min(height, bandTop + bandH)
            val candidate = checkBandForSquarePulse(
                traceMask = traceMask,
                width = width,
                marginWidth = marginWidth,
                bandTop = bandTop,
                bandBottom = bandBottom,
                pxPerMmX = pxPerMmX,
                pxPerMmY = pxPerMmY,
                expectedHeightMm = expectedHeightMm,
                expectedWidthMm = expectedWidthMm
            )
            if (candidate != null && (bestMatch == null || candidate.errorRatio < bestMatch.errorRatio)) {
                bestMatch = candidate
            }
            if (bandBottom >= height) break
            bandTop += stepY
        }

        return bestMatch ?: PulseDetection(
            detected = false,
            heightMm = expectedHeightMm,
            widthMm = expectedWidthMm,
            errorRatio = 1f
        )
    }

    private fun checkBandForSquarePulse(
        traceMask: FloatArray,
        width: Int,
        marginWidth: Int,
        bandTop: Int,
        bandBottom: Int,
        pxPerMmX: Float,
        pxPerMmY: Float,
        expectedHeightMm: Float,
        expectedWidthMm: Float
    ): PulseDetection? {
        val colTopY = FloatArray(marginWidth) { Float.NaN }
        for (x in 0 until marginWidth) {
            var bestY = -1
            var bestP = 0f
            for (y in bandTop until bandBottom) {
                val p = traceMask[y * width + x]
                if (p >= 0.24f && p > bestP) {
                    bestP = p
                    bestY = y
                }
            }
            if (bestY >= 0) colTopY[x] = bestY.toFloat()
        }

        val validYs = colTopY.filter { !it.isNaN() }.sorted()
        if (validYs.size < 10) return null

        val baselineY = validYs[(validYs.size * 0.78f).toInt().coerceIn(0, validYs.lastIndex)]
        val topY = validYs[(validYs.size * 0.15f).toInt().coerceIn(0, validYs.lastIndex)]
        val stepPx = (baselineY - topY).coerceAtLeast(0f)
        val heightMm = stepPx / pxPerMmY.coerceAtLeast(1f)
        if (heightMm !in (expectedHeightMm * 0.60f)..(expectedHeightMm * 1.45f)) return null

        val plateauThresholdY = baselineY - stepPx * 0.72f
        var bestRunStart = -1
        var bestRunEnd = -1
        var runStart = -1
        for (x in 0 until marginWidth) {
            val y = colTopY[x]
            if (!y.isNaN() && y <= plateauThresholdY) {
                if (runStart < 0) runStart = x
                val runLen = x - runStart + 1
                if (runLen > (bestRunEnd - bestRunStart + 1)) {
                    bestRunStart = runStart
                    bestRunEnd = x
                }
            } else {
                runStart = -1
            }
        }
        if (bestRunStart < 0) return null

        val runCols = bestRunEnd - bestRunStart + 1
        val widthMm = runCols / pxPerMmX.coerceAtLeast(1f)
        if (widthMm !in (expectedWidthMm * 0.55f)..(expectedWidthMm * 1.65f)) return null

        // Verify truly flat top plateau (reject pointed QRS peaks!)
        var minPlatY = Float.POSITIVE_INFINITY
        var maxPlatY = Float.NEGATIVE_INFINITY
        val trim = (runCols / 6).coerceAtLeast(0)
        for (x in (bestRunStart + trim)..(bestRunEnd - trim)) {
            val y = colTopY[x]
            if (!y.isNaN()) {
                if (y < minPlatY) minPlatY = y
                if (y > maxPlatY) maxPlatY = y
            }
        }
        val plateauSpreadMm = (maxPlatY - minPlatY) / pxPerMmY.coerceAtLeast(1f)
        if (!plateauSpreadMm.isFinite() || plateauSpreadMm > 1.8f) return null

        // Verify falling edge back near baseline within ~3 mm after plateau ends
        val postEnd = min(marginWidth - 1, bestRunEnd + (pxPerMmX * 3.5f).roundToInt().coerceAtLeast(4))
        var returnedToBaseline = false
        for (x in (bestRunEnd + 1)..postEnd) {
            val y = colTopY[x]
            if (!y.isNaN() && abs(y - baselineY) <= pxPerMmY * 2.5f) {
                returnedToBaseline = true
                break
            }
        }
        if (!returnedToBaseline) return null

        val hErr = abs(heightMm - expectedHeightMm) / expectedHeightMm.coerceAtLeast(1f)
        val wErr = abs(widthMm - expectedWidthMm) / expectedWidthMm.coerceAtLeast(1f)
        return PulseDetection(
            detected = true,
            heightMm = heightMm,
            widthMm = widthMm,
            errorRatio = hErr * 0.7f + wErr * 0.3f
        )
    }
}
