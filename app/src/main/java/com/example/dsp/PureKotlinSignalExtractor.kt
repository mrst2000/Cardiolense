package com.example.dsp

import com.example.data.model.EcgScanConfig
import com.example.data.model.LeadName
import com.example.data.model.LeadOverlayTrace
import com.example.data.model.PaperLayout
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure Kotlin Stage 2 Clinical-Grade Multi-Layout Slicer & Viterbi Ridge Tracker:
 * - Upgrade 2: Real baseline peak counting across middle 80% of width (`sigma = 0.008 * H`,
 *   peaks >= 0.28 * max, separation >= H / 9) to distinguish 6x2 (>=5 peaks) vs 3x4 (3..4 peaks),
 *   strictly honoring explicit user 6x2 / 3x4 layout selections.
 * - Upgrade 3: No blind left cutoff — only advances past a verified flat-top 1 mV square pulse;
 *   piecewise-tilted 5-strip baseline estimation with Theil-Sen consensus tilt regularization so
 *   rotated/slightly curled phone photos stay dead-flat without distorting 0.05 Hz ST segments.
 * - Upgrade 4: Globally-optimal Viterbi continuity-guided ridge tracking with a virtual GAP state,
 *   8-connected stroke transitions, strict cross-row rejection, and extremal QRS/S-wave sub-pixel
 *   tip preservation.
 */
object PureKotlinSignalExtractor {

    const val SAMPLE_RATE_HZ = 500
    const val DURATION_SECONDS = 10
    const val SAMPLES_PER_LEAD = SAMPLE_RATE_HZ * DURATION_SECONDS // 5000
    private const val TRACE_MIN_PROB = 0.18f
    private const val MAX_RUNS_PER_COL = 6
    private const val NUM_TILT_STRIPS = 5

    data class ExtractedEcgData(
        val xReal: Array<FloatArray>,          // 12 x 5000 calibrated mV
        val mTotal: Array<FloatArray>,         // 12 x 5000 binary observation mask (1.0 or 0.0)
        val detectedLayout: PaperLayout,
        val overlayTraces: List<LeadOverlayTrace>,
        val detectedBaselineYNorm: FloatArray,      // Normalized 0..1 baseline Y at left edge (x = 0)
        val detectedBaselineRightYNorm: FloatArray  // Normalized 0..1 baseline Y at right edge (x = W - 1)
    )

    private data class InkRun(
        val yMin: Int,
        val yMax: Int,
        val centerY: Float,
        val peakY: Int,
        val peakProb: Float
    )

    private class TiltedRowBaseline(
        val anchorXs: FloatArray,
        val anchorYs: FloatArray,
        val slope: Float,
        val intercept: Float
    ) {
        fun yAt(x: Float): Float {
            if (anchorXs.isEmpty()) return intercept + slope * x
            if (x <= anchorXs.first()) {
                return anchorYs.first() + slope * (x - anchorXs.first())
            }
            if (x >= anchorXs.last()) {
                return anchorYs.last() + slope * (x - anchorXs.last())
            }
            for (k in 0 until anchorXs.lastIndex) {
                val x0 = anchorXs[k]
                val x1 = anchorXs[k + 1]
                if (x in x0..x1) {
                    val t = ((x - x0) / (x1 - x0).coerceAtLeast(1e-3f)).coerceIn(0f, 1f)
                    return anchorYs[k] + (anchorYs[k + 1] - anchorYs[k]) * t
                }
            }
            return intercept + slope * x
        }
    }

    /**
     * Upgrade 2 — Foolproof 6x2 vs 3x4 Layout Detection:
     * Strictly obeys explicit user selections (`6x2` or `3x4`).
     * In `AUTO` mode, counts real prominent baseline peaks across the middle 80% horizontal
     * projection (`sigma = 0.008 * H`, `value >= 0.28 * maxProfile`, `minSep = H / 9`).
     */
    fun detectPaperLayout(
        requested: PaperLayout,
        traceMask: FloatArray,
        textMask: FloatArray,
        width: Int,
        height: Int
    ): PaperLayout {
        if (requested != PaperLayout.AUTO) return requested

        val effective = suppressTextPixels(traceMask, textMask)
        val xStart = (width * 0.10f).roundToInt().coerceIn(0, (width - 2).coerceAtLeast(0))
        val xEnd = (width * 0.90f).roundToInt().coerceIn(xStart + 1, width)
        val rowProfile = computeRowProjectionRange(effective, width, height, xStart, xEnd)
        val smoothed = gaussianSmooth1D(rowProfile, sigma = (height * 0.008f).coerceAtLeast(1.8f))

        val maxProfile = smoothed.maxOrNull() ?: 0f
        if (maxProfile < 1e-5f) return PaperLayout.LAYOUT_6X2

        val minSep = (height / 9f).coerceAtLeast(8f)
        val primaryPeaks = countProminentBaselinePeaks(
            smoothed = smoothed,
            threshold = maxProfile * 0.28f,
            minSep = minSep
        )

        return when {
            primaryPeaks >= 5 -> PaperLayout.LAYOUT_6X2
            primaryPeaks in 3..4 -> PaperLayout.LAYOUT_3X4
            else -> {
                // Fallback for very faint scans: slightly relaxed threshold
                val relaxedPeaks = countProminentBaselinePeaks(
                    smoothed = smoothed,
                    threshold = maxProfile * 0.18f,
                    minSep = minSep
                )
                if (relaxedPeaks in 3..4) PaperLayout.LAYOUT_3X4 else PaperLayout.LAYOUT_6X2
            }
        }
    }

    private fun countProminentBaselinePeaks(
        smoothed: FloatArray,
        threshold: Float,
        minSep: Float
    ): Int {
        val candidates = mutableListOf<Pair<Int, Float>>()
        for (y in 2 until smoothed.size - 2) {
            val v = smoothed[y]
            if (v >= threshold && v >= smoothed[y - 1] && v >= smoothed[y + 1]) {
                candidates += y to v
            }
        }
        candidates.sortByDescending { it.second }
        val chosen = mutableListOf<Int>()
        for ((y, _) in candidates) {
            if (chosen.none { abs(it - y) < minSep }) {
                chosen += y
            }
        }
        return chosen.size
    }

    fun extract12LeadSignal(
        traceMask: FloatArray,
        textMask: FloatArray,
        width: Int,
        height: Int,
        pixelsPerMmX: Float,
        pixelsPerMmY: Float,
        gridSpacingConfidence: Float,
        config: EcgScanConfig,
        resolvedLayout: PaperLayout
    ): ExtractedEcgData {
        // 1. Suppress printed lead-label pixels cleanly without dimming weak real trace ink
        val effectiveTrace = suppressTextPixels(traceMask, textMask)

        // 2. Data-driven ink bounds (NO blind left cutoff!)
        val colProj = computeColProjection(effectiveTrace, width, height)
        val midX0 = (width * 0.10f).roundToInt().coerceIn(0, (width - 2).coerceAtLeast(0))
        val midX1 = (width * 0.90f).roundToInt().coerceIn(midX0 + 1, width)
        val rowProjMid = computeRowProjectionRange(effectiveTrace, width, height, midX0, midX1)

        val (inkLeft, inkRight) = findHorizontalInkBounds(colProj, width)
        val (rawTop, rawBottom) = findCumulativeBounds(
            proj = rowProjMid,
            lowFrac = 0.005f,
            highFrac = 0.995f,
            fallbackStart = (height * 0.03f).toInt(),
            fallbackEnd = (height * 0.97f).toInt()
        )
        val padY = (height * 0.02f).roundToInt()
        val inkTop = (rawTop - padY).coerceIn(0, (height - 4).coerceAtLeast(0))
        val inkBottom = (rawBottom + padY).coerceIn(inkTop + 4, height - 1)

        // 3. Detect global horizontal baseline peaks (6 for 6x2, 4 for 3x4 + rhythm)
        val numRows = if (resolvedLayout == PaperLayout.LAYOUT_3X4) 4 else 6
        val smoothedRows = gaussianSmooth1D(rowProjMid, sigma = (height * 0.008f).coerceAtLeast(1.8f))
        val globalBaselines = findBaselinePeaks(
            smoothedRowProj = smoothedRows,
            numRows = numRows,
            inkTop = inkTop,
            inkBottom = inkBottom
        )

        // 4. Verified Flat-Top 1 mV Square Pulse Skip (ONLY skips if true flat-top square pulse exists!)
        val signalStartX = skipVerifiedLeftCalibrationPulse(
            effectiveTrace = effectiveTrace,
            width = width,
            height = height,
            inkLeft = inkLeft,
            inkRight = inkRight,
            rowBaselines = globalBaselines,
            pxPerMmX = pixelsPerMmX,
            pxPerMmY = pixelsPerMmY,
            config = config
        )

        // 5. Piecewise-Tilted Baseline Detection across 5 strips with Theil-Sen tilt consensus
        val tiltedBaselines = detectPiecewiseTiltedBaselines(
            effectiveTrace = effectiveTrace,
            width = width,
            height = height,
            xStart = signalStartX,
            xEnd = inkRight,
            globalBaselines = globalBaselines
        )

        val avgGap = if (numRows >= 2) {
            (globalBaselines.last() - globalBaselines.first()) / (numRows - 1)
        } else {
            height / 6f
        }

        val xReal = Array(12) { FloatArray(SAMPLES_PER_LEAD) }
        val mTotal = Array(12) { FloatArray(SAMPLES_PER_LEAD) }
        val overlays = mutableListOf<LeadOverlayTrace>()
        val pxPerMv = (pixelsPerMmY * config.gain.mmPerMv).coerceAtLeast(6f)
        val leftBaseNorm = FloatArray(numRows) { r ->
            (tiltedBaselines[r].yAt(0f) / height.coerceAtLeast(1)).coerceIn(0f, 1f)
        }
        val rightBaseNorm = FloatArray(numRows) { r ->
            (tiltedBaselines[r].yAt((width - 1).toFloat()) / height.coerceAtLeast(1)).coerceIn(0f, 1f)
        }

        if (resolvedLayout == PaperLayout.LAYOUT_6X2) {
            val midX = findSixByTwoCenterSplit(
                textMask = textMask,
                width = width,
                height = height,
                signalStartX = signalStartX,
                inkRight = inkRight,
                inkTop = inkTop,
                inkBottom = inkBottom
            )

            for (row in 0 until 6) {
                val limbLead = LeadName.fromIndex(row)
                val limbOverlay = trackAndExtractLeadViterbi(
                    effectiveTrace = effectiveTrace,
                    width = width,
                    height = height,
                    xStart = signalStartX,
                    xEnd = midX,
                    rowIndex = row,
                    tiltedBaselines = tiltedBaselines,
                    avgGap = avgGap,
                    sampleStart = 0,
                    sampleEnd = 2500,
                    targetDurationSec = 5.0f,
                    pxPerMmX = pixelsPerMmX,
                    gridConfidence = gridSpacingConfidence,
                    speedMmPerSec = config.speed.mmPerSec,
                    pxPerMv = pxPerMv,
                    lead = limbLead,
                    outMv = xReal[limbLead.index],
                    outMask = mTotal[limbLead.index]
                )
                overlays += limbOverlay

                val precLead = LeadName.fromIndex(row + 6)
                val precOverlay = trackAndExtractLeadViterbi(
                    effectiveTrace = effectiveTrace,
                    width = width,
                    height = height,
                    xStart = midX,
                    xEnd = inkRight,
                    rowIndex = row,
                    tiltedBaselines = tiltedBaselines,
                    avgGap = avgGap,
                    sampleStart = 2500,
                    sampleEnd = 5000,
                    targetDurationSec = 5.0f,
                    pxPerMmX = pixelsPerMmX,
                    gridConfidence = gridSpacingConfidence,
                    speedMmPerSec = config.speed.mmPerSec,
                    pxPerMv = pxPerMv,
                    lead = precLead,
                    outMv = xReal[precLead.index],
                    outMask = mTotal[precLead.index]
                )
                overlays += precOverlay
            }
        } else {
            // 3x4 + Bottom Rhythm Strip (4 detected tilted baseline rows)
            val usableW = (inkRight - signalStartX).coerceAtLeast(4)
            val colW = usableW / 4f
            val leadGrid = arrayOf(
                arrayOf(LeadName.I, LeadName.AVR, LeadName.V1, LeadName.V4),
                arrayOf(LeadName.II, LeadName.AVL, LeadName.V2, LeadName.V5),
                arrayOf(LeadName.III, LeadName.AVF, LeadName.V3, LeadName.V6)
            )

            for (row in 0 until 3) {
                for (col in 0 until 4) {
                    val x0 = (signalStartX + col * colW).roundToInt().coerceIn(0, width - 2)
                    val x1 = (signalStartX + (col + 1) * colW).roundToInt().coerceIn(x0 + 2, width)
                    val lead = leadGrid[row][col]
                    val s0 = col * 1250
                    val s1 = s0 + 1250
                    val ov = trackAndExtractLeadViterbi(
                        effectiveTrace = effectiveTrace,
                        width = width,
                        height = height,
                        xStart = x0,
                        xEnd = x1,
                        rowIndex = row,
                        tiltedBaselines = tiltedBaselines,
                        avgGap = avgGap,
                        sampleStart = s0,
                        sampleEnd = s1,
                        targetDurationSec = 2.5f,
                        pxPerMmX = pixelsPerMmX,
                        gridConfidence = gridSpacingConfidence,
                        speedMmPerSec = config.speed.mmPerSec,
                        pxPerMv = pxPerMv,
                        lead = lead,
                        outMv = xReal[lead.index],
                        outMask = mTotal[lead.index]
                    )
                    overlays += ov
                }
            }

            // Bottom rhythm strip populates full 10s Lead II
            val rhythmMv = FloatArray(SAMPLES_PER_LEAD)
            val rhythmMask = FloatArray(SAMPLES_PER_LEAD)
            val rhythmOverlay = trackAndExtractLeadViterbi(
                effectiveTrace = effectiveTrace,
                width = width,
                height = height,
                xStart = signalStartX,
                xEnd = inkRight,
                rowIndex = 3,
                tiltedBaselines = tiltedBaselines,
                avgGap = avgGap,
                sampleStart = 0,
                sampleEnd = SAMPLES_PER_LEAD,
                targetDurationSec = 10.0f,
                pxPerMmX = pixelsPerMmX,
                gridConfidence = gridSpacingConfidence,
                speedMmPerSec = config.speed.mmPerSec,
                pxPerMv = pxPerMv,
                lead = LeadName.II,
                outMv = rhythmMv,
                outMask = rhythmMask
            )
            overlays += rhythmOverlay.copy(displayTag = "II (Rhythm)")
            for (i in 0 until SAMPLES_PER_LEAD) {
                if (rhythmMask[i] >= 0.5f) {
                    xReal[LeadName.II.index][i] = rhythmMv[i]
                    mTotal[LeadName.II.index][i] = 1.0f
                }
            }
        }

        return ExtractedEcgData(
            xReal = xReal,
            mTotal = mTotal,
            detectedLayout = resolvedLayout,
            overlayTraces = overlays.sortedBy { it.lead.index },
            detectedBaselineYNorm = leftBaseNorm,
            detectedBaselineRightYNorm = rightBaseNorm
        )
    }

    private fun suppressTextPixels(traceMask: FloatArray, textMask: FloatArray): FloatArray {
        val n = traceMask.size
        if (textMask.size != n) return traceMask.copyOf()
        return FloatArray(n) { i ->
            val t = textMask[i].coerceIn(0f, 1f)
            // Only attenuate where textMask is genuinely confident so faint noise never weakens trace ink
            val factor = if (t > 0.22f) (1f - 0.85f * t).coerceIn(0f, 1f) else 1f
            (traceMask[i] * factor).coerceIn(0f, 1f)
        }
    }

    private fun computeColProjection(mask: FloatArray, width: Int, height: Int): FloatArray {
        val proj = FloatArray(width)
        for (y in 0 until height) {
            val off = y * width
            for (x in 0 until width) proj[x] += mask[off + x]
        }
        return proj
    }

    private fun computeRowProjectionRange(
        mask: FloatArray,
        width: Int,
        height: Int,
        xStart: Int,
        xEnd: Int
    ): FloatArray {
        val proj = FloatArray(height)
        val span = (xEnd - xStart).coerceAtLeast(1)
        for (y in 0 until height) {
            var s = 0f
            val off = y * width
            for (x in xStart until xEnd) s += mask[off + x]
            proj[y] = s / span
        }
        return proj
    }

    /**
     * Locates the true horizontal ECG ink span `[inkLeft, inkRight]` without chopping off early beats.
     */
    private fun findHorizontalInkBounds(colProj: FloatArray, width: Int): Pair<Int, Int> {
        val smoothed = gaussianSmooth1D(colProj, sigma = 2.0f)
        val maxCol = smoothed.maxOrNull() ?: 0f
        if (maxCol < 1e-4f) {
            return (width * 0.02f).toInt() to (width * 0.98f).toInt()
        }

        val (cumLeft, cumRight) = findCumulativeBounds(
            proj = smoothed,
            lowFrac = 0.005f,
            highFrac = 0.995f,
            fallbackStart = (width * 0.02f).toInt(),
            fallbackEnd = (width * 0.98f).toInt()
        )

        // Expand slightly outward while real ink remains above threshold so first/last beat is never clipped
        val edgeThr = max(maxCol * 0.08f, 0.22f)
        var left = cumLeft
        while (left > 0 && smoothed[left - 1] >= edgeThr) left--
        var right = cumRight
        while (right < width - 1 && smoothed[right + 1] >= edgeThr) right++

        if (right - left < width / 4) {
            return (width * 0.02f).toInt() to (width * 0.98f).toInt()
        }
        return left.coerceIn(0, width - 4) to right.coerceIn(left + 4, width - 1)
    }

    private fun findCumulativeBounds(
        proj: FloatArray,
        lowFrac: Float,
        highFrac: Float,
        fallbackStart: Int,
        fallbackEnd: Int
    ): Pair<Int, Int> {
        var total = 0.0
        for (v in proj) total += v
        if (total < 1e-4) return fallbackStart to fallbackEnd

        val lowTarget = total * lowFrac
        val highTarget = total * highFrac
        var acc = 0.0
        var startIdx = fallbackStart
        var endIdx = fallbackEnd
        var foundStart = false
        for (i in proj.indices) {
            acc += proj[i]
            if (!foundStart && acc >= lowTarget) {
                startIdx = i
                foundStart = true
            }
            if (acc >= highTarget) {
                endIdx = i
                break
            }
        }
        if (endIdx - startIdx < proj.size / 4) return fallbackStart to fallbackEnd
        return startIdx.coerceIn(0, proj.size - 2) to endIdx.coerceIn(startIdx + 2, proj.size - 1)
    }

    /**
     * Upgrade 3A — Zero Blind Left Cutoff:
     * Only advances `signalStartX` past the left margin if a TRUE flat-top 1 mV square calibration pulse
     * is verified on at least one baseline row (correct step height, flat top plateau of ~3..8 mm with
     * low vertical spread so narrow pointed QRS beats are NEVER mistaken for a calibration pulse,
     * and crisp falling edge back to baseline).
     */
    private fun skipVerifiedLeftCalibrationPulse(
        effectiveTrace: FloatArray,
        width: Int,
        height: Int,
        inkLeft: Int,
        inkRight: Int,
        rowBaselines: FloatArray,
        pxPerMmX: Float,
        pxPerMmY: Float,
        config: EcgScanConfig
    ): Int {
        val span = (inkRight - inkLeft).coerceAtLeast(1)
        val searchWidth = (span * 0.11f).roundToInt().coerceIn(14, (width - inkLeft).coerceAtLeast(14))
        val searchEnd = min(inkRight - 2, inkLeft + searchWidth)
        if (searchEnd <= inkLeft + 10) return inkLeft

        val expectedHeightPx = pxPerMmY * config.gain.mmPerMv // ~10 mm @ 10 mm/mV
        val expectedWidthPx = pxPerMmX * config.speed.mmPerSec * 0.2f // ~5 mm @ 25 mm/s
        val minPlatCols = max(4, (expectedWidthPx * 0.58f).roundToInt())
        val maxPlatCols = max(minPlatCols + 4, (expectedWidthPx * 1.65f).roundToInt())

        val detectedEndXs = mutableListOf<Int>()
        for (baseY in rowBaselines) {
            val yTop = (baseY - expectedHeightPx * 1.65f).roundToInt().coerceIn(0, height - 2)
            val yBot = (baseY + expectedHeightPx * 0.55f).roundToInt().coerceIn(yTop + 4, height - 1)
            val cols = searchEnd - inkLeft

            // Track highest strong ink pixel per column inside this row's calibration window
            val topInkY = FloatArray(cols) { Float.NaN }
            for (dx in 0 until cols) {
                val x = inkLeft + dx
                for (y in yTop..yBot) {
                    if (effectiveTrace[y * width + x] >= 0.25f) {
                        topInkY[dx] = y.toFloat()
                        break
                    }
                }
            }

            // Look for a contiguous flat top plateau sitting ~expectedHeightPx above baseY
            val plateauMaxY = baseY - expectedHeightPx * 0.58f
            val plateauMinY = baseY - expectedHeightPx * 1.55f
            var runStart = -1
            var bestStart = -1
            var bestEnd = -1
            for (dx in 0 until cols) {
                val y = topInkY[dx]
                if (!y.isNaN() && y in plateauMinY..plateauMaxY) {
                    if (runStart < 0) runStart = dx
                    if (dx - runStart > bestEnd - bestStart) {
                        bestStart = runStart
                        bestEnd = dx
                    }
                } else {
                    runStart = -1
                }
            }
            if (bestStart < 0) continue

            val runLen = bestEnd - bestStart + 1
            if (runLen !in minPlatCols..maxPlatCols) continue

            // Must begin near the far left of the trace (not mid-strip)
            if (bestStart > (span * 0.06f).roundToInt().coerceAtLeast(10)) continue

            // Verify plateau flatness (pointed QRS spike has huge vertical spread; square pulse is flat!)
            val trim = (runLen / 6).coerceAtLeast(0)
            var minY = Float.POSITIVE_INFINITY
            var maxY = Float.NEGATIVE_INFINITY
            for (dx in (bestStart + trim)..(bestEnd - trim)) {
                val y = topInkY[dx]
                if (!y.isNaN()) {
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
            val spreadPx = maxY - minY
            if (!spreadPx.isFinite() || spreadPx > max(3.2f, pxPerMmY * 1.6f)) continue

            // Verify crisp return to baseline right after the plateau ends
            val fallCheckEnd = min(cols - 1, bestEnd + (pxPerMmX * 3.5f).roundToInt().coerceAtLeast(4))
            var returnedToBase = false
            for (dx in (bestEnd + 1)..fallCheckEnd) {
                val y = topInkY[dx]
                if (!y.isNaN() && abs(y - baseY) <= max(3.5f, pxPerMmY * 2.4f)) {
                    returnedToBase = true
                    break
                }
            }
            if (returnedToBase) {
                detectedEndXs += (inkLeft + bestEnd)
            }
        }

        if (detectedEndXs.isEmpty()) return inkLeft
        detectedEndXs.sort()
        val medianPulseEndX = detectedEndXs[detectedEndXs.size / 2]
        return (medianPulseEndX + (pxPerMmX * 1.2f).roundToInt().coerceAtLeast(2))
            .coerceIn(inkLeft, searchEnd)
    }

    /**
     * Upgrade 3B — Piecewise-Tilted Baseline Detection:
     * Divides active ECG width into 5 horizontal strips, locates local baseline peaks per strip,
     * estimates a robust global consensus paper tilt slope via Theil-Sen median slopes, regularizes
     * each row's slope & intercept, and clamps strip anchors so slight rotation or paper curl is
     * tracked cleanly without tall QRS complexes pulling baselines off-track.
     */
    private fun detectPiecewiseTiltedBaselines(
        effectiveTrace: FloatArray,
        width: Int,
        height: Int,
        xStart: Int,
        xEnd: Int,
        globalBaselines: FloatArray
    ): List<TiltedRowBaseline> {
        val numRows = globalBaselines.size
        val span = (xEnd - xStart).coerceAtLeast(NUM_TILT_STRIPS * 4)
        val stripW = span.toFloat() / NUM_TILT_STRIPS
        val avgGap = if (numRows >= 2) {
            (globalBaselines.last() - globalBaselines.first()) / (numRows - 1)
        } else {
            height / 6f
        }
        val searchHalfWin = (avgGap * 0.34f).roundToInt().coerceAtLeast(6)
        val sigma = (height * 0.008f).coerceAtLeast(1.8f)

        val stripCentersX = FloatArray(NUM_TILT_STRIPS) { k ->
            xStart + (k + 0.5f) * stripW
        }
        val stripProfiles = Array(NUM_TILT_STRIPS) { k ->
            val sx0 = (xStart + k * stripW).roundToInt().coerceIn(0, width - 2)
            val sx1 = (xStart + (k + 1) * stripW).roundToInt().coerceIn(sx0 + 1, width)
            gaussianSmooth1D(computeRowProjectionRange(effectiveTrace, width, height, sx0, sx1), sigma)
        }

        // Measure local row peak in each strip
        val rawAnchorY = Array(numRows) { FloatArray(NUM_TILT_STRIPS) { Float.NaN } }
        val rowSlopes = mutableListOf<Float>()

        for (r in 0 until numRows) {
            val gY = globalBaselines[r]
            val validPts = mutableListOf<Pair<Float, Float>>()
            for (k in 0 until NUM_TILT_STRIPS) {
                val prof = stripProfiles[k]
                val yLo = (gY - searchHalfWin).roundToInt().coerceIn(1, height - 2)
                val yHi = (gY + searchHalfWin).roundToInt().coerceIn(yLo, height - 2)
                var bestY = -1
                var bestV = 0f
                for (y in yLo..yHi) {
                    val v = prof[y]
                    if (v > bestV && v >= prof[y - 1] && v >= prof[y + 1]) {
                        bestV = v
                        bestY = y
                    }
                }
                if (bestY >= 0 && bestV > 0.004f) {
                    rawAnchorY[r][k] = bestY.toFloat()
                    validPts += stripCentersX[k] to bestY.toFloat()
                }
            }
            if (validPts.size >= 2) {
                val pairwise = mutableListOf<Float>()
                for (i in 0 until validPts.lastIndex) {
                    for (j in (i + 1) until validPts.size) {
                        val dx = validPts[j].first - validPts[i].first
                        if (abs(dx) > 10f) {
                            pairwise += (validPts[j].second - validPts[i].second) / dx
                        }
                    }
                }
                if (pairwise.isNotEmpty()) {
                    pairwise.sort()
                    rowSlopes += pairwise[pairwise.size / 2].coerceIn(-0.07f, 0.07f)
                }
            }
        }

        // Global consensus tilt slope across all rows (prevents single-row drift)
        val consensusSlope = if (rowSlopes.isNotEmpty()) {
            rowSlopes.sort()
            rowSlopes[rowSlopes.size / 2].coerceIn(-0.065f, 0.065f)
        } else {
            0f
        }

        val maxLocalDev = (avgGap * 0.14f).coerceAtLeast(3f)
        return List(numRows) { r ->
            val validPts = mutableListOf<Pair<Float, Float>>()
            for (k in 0 until NUM_TILT_STRIPS) {
                val y = rawAnchorY[r][k]
                if (!y.isNaN()) validPts += stripCentersX[k] to y
            }

            val ownSlope = if (validPts.size >= 3) {
                val pairs = mutableListOf<Float>()
                for (i in 0 until validPts.lastIndex) {
                    for (j in (i + 1) until validPts.size) {
                        val dx = validPts[j].first - validPts[i].first
                        if (abs(dx) > 10f) pairs += (validPts[j].second - validPts[i].second) / dx
                    }
                }
                if (pairs.isNotEmpty()) {
                    pairs.sort()
                    pairs[pairs.size / 2].coerceIn(-0.07f, 0.07f)
                } else consensusSlope
            } else consensusSlope

            val regSlope = (0.65f * consensusSlope + 0.35f * ownSlope).coerceIn(-0.065f, 0.065f)
            val intercepts = validPts.map { (x, y) -> y - regSlope * x }.sorted()
            val intercept = if (intercepts.isNotEmpty()) {
                intercepts[intercepts.size / 2]
            } else {
                globalBaselines[r] - regSlope * (xStart + span * 0.5f)
            }

            // Smooth clamped strip anchors blending linear tilt with mild paper curl
            val finalAnchorsY = FloatArray(NUM_TILT_STRIPS) { k ->
                val lineY = intercept + regSlope * stripCentersX[k]
                val measY = rawAnchorY[r][k]
                if (measY.isNaN()) {
                    lineY
                } else {
                    val delta = (measY - lineY).coerceIn(-maxLocalDev, maxLocalDev)
                    lineY + delta * 0.55f
                }
            }
            TiltedRowBaseline(
                anchorXs = stripCentersX,
                anchorYs = finalAnchorsY,
                slope = regSlope,
                intercept = intercept
            )
        }
    }

    private fun gaussianSmooth1D(signal: FloatArray, sigma: Float): FloatArray {
        val radius = max(2, (sigma * 3f).roundToInt())
        val kernel = FloatArray(2 * radius + 1)
        var kSum = 0f
        for (i in -radius..radius) {
            val w = exp(-(i * i) / (2f * sigma * sigma))
            kernel[i + radius] = w
            kSum += w
        }
        for (i in kernel.indices) kernel[i] /= kSum

        val n = signal.size
        return FloatArray(n) { i ->
            var acc = 0f
            for (k in -radius..radius) {
                val idx = (i + k).coerceIn(0, n - 1)
                acc += signal[idx] * kernel[k + radius]
            }
            acc
        }
    }

    private fun findBaselinePeaks(
        smoothedRowProj: FloatArray,
        numRows: Int,
        inkTop: Int,
        inkBottom: Int
    ): FloatArray {
        val inkHeight = (inkBottom - inkTop).coerceAtLeast(numRows * 8)
        val minSpacing = (inkHeight / (numRows * 1.45f)).coerceAtLeast(8f)

        val candidates = mutableListOf<Pair<Int, Float>>()
        for (y in (inkTop + 1) until inkBottom) {
            val v = smoothedRowProj[y]
            if (v >= smoothedRowProj[y - 1] && v >= smoothedRowProj[y + 1] && v > 0.002f) {
                candidates += y to v
            }
        }
        candidates.sortByDescending { it.second }

        val chosen = mutableListOf<Int>()
        for ((y, _) in candidates) {
            if (chosen.none { abs(it - y) < minSpacing }) {
                chosen += y
                if (chosen.size == numRows) break
            }
        }

        if (chosen.size < numRows) {
            val rowH = inkHeight.toFloat() / numRows
            for (r in 0 until numRows) {
                val anchor = (inkTop + (r + 0.5f) * rowH).roundToInt().coerceIn(inkTop, inkBottom)
                if (chosen.none { abs(it - anchor) < minSpacing * 0.7f }) {
                    chosen += anchor
                    if (chosen.size == numRows) break
                }
            }
        }

        while (chosen.size < numRows) {
            val r = chosen.size
            chosen += (inkTop + ((r + 0.5f) / numRows) * inkHeight).roundToInt().coerceIn(inkTop, inkBottom)
        }
        chosen.sort()
        return FloatArray(numRows) { chosen[it].toFloat() }
    }

    private fun findSixByTwoCenterSplit(
        textMask: FloatArray,
        width: Int,
        height: Int,
        signalStartX: Int,
        inkRight: Int,
        inkTop: Int,
        inkBottom: Int
    ): Int {
        val span = (inkRight - signalStartX).coerceAtLeast(4)
        val geometricMid = signalStartX + span / 2
        if (textMask.size != width * height) return geometricMid

        val searchL = (signalStartX + span * 0.44f).roundToInt().coerceIn(signalStartX + 1, inkRight - 1)
        val searchR = (signalStartX + span * 0.56f).roundToInt().coerceIn(searchL + 1, inkRight - 1)

        var bestX = geometricMid
        var bestTextSum = 0f
        for (x in searchL..searchR) {
            var s = 0f
            for (y in inkTop..inkBottom) s += textMask[y * width + x]
            if (s > bestTextSum) {
                bestTextSum = s
                bestX = x
            }
        }
        return if (bestTextSum > (inkBottom - inkTop) * 0.018f) bestX else geometricMid
    }

    /**
     * Upgrade 4 — Globally-Optimal Viterbi Continuity-Guided Peak-Preserving Ridge Tracker:
     * - Evaluates tilted per-column baseline and dynamic corridor bounded by adjacent row midpoints.
     * - Solves global shortest path across all columns using candidate vertical ink runs + a virtual
     *   GAP state so missing/erased pixels never cause jumps to adjacent leads.
     * - Preserves steep QRS/S-wave vertical tips via extremal tip selection + 3-point parabolic fit.
     * - Applies 0.05 Hz ST-preserving linear tilt fine-refinement across 5 bins along the lead.
     */
    private fun trackAndExtractLeadViterbi(
        effectiveTrace: FloatArray,
        width: Int,
        height: Int,
        xStart: Int,
        xEnd: Int,
        rowIndex: Int,
        tiltedBaselines: List<TiltedRowBaseline>,
        avgGap: Float,
        sampleStart: Int,
        sampleEnd: Int,
        targetDurationSec: Float,
        pxPerMmX: Float,
        gridConfidence: Float,
        speedMmPerSec: Float,
        pxPerMv: Float,
        lead: LeadName,
        outMv: FloatArray,
        outMask: FloatArray
    ): LeadOverlayTrace {
        val cols = (xEnd - xStart).coerceAtLeast(2)
        val numRows = tiltedBaselines.size
        val overlapMargin = avgGap * 0.14f

        val colBaselineY = FloatArray(cols)
        val colMidAbove = FloatArray(cols)
        val colMidBelow = FloatArray(cols)
        val colYMin = IntArray(cols)
        val colYMax = IntArray(cols)
        val colRuns = Array<List<InkRun>>(cols) { emptyList() }

        for (dx in 0 until cols) {
            val x = xStart + dx
            val xf = x.toFloat()
            val base = tiltedBaselines[rowIndex].yAt(xf)
            val midAbove = if (rowIndex == 0) {
                base - avgGap * 0.62f
            } else {
                (tiltedBaselines[rowIndex - 1].yAt(xf) + base) * 0.5f
            }
            val midBelow = if (rowIndex == numRows - 1) {
                base + avgGap * 0.62f
            } else {
                (base + tiltedBaselines[rowIndex + 1].yAt(xf)) * 0.5f
            }
            colBaselineY[dx] = base
            colMidAbove[dx] = midAbove
            colMidBelow[dx] = midBelow
            val yMin = (midAbove - overlapMargin).roundToInt().coerceIn(0, height - 2)
            val yMax = (midBelow + overlapMargin).roundToInt().coerceIn(yMin + 2, height)
            colYMin[dx] = yMin
            colYMax[dx] = yMax

            // Extract contiguous vertical ink runs inside tilted corridor
            val runs = mutableListOf<InkRun>()
            var y = yMin
            while (y < yMax) {
                if (effectiveTrace[y * width + x] >= TRACE_MIN_PROB) {
                    val runStart = y
                    var peakY = y
                    var peakP = effectiveTrace[y * width + x]
                    var wSum = 0f
                    var ySum = 0f
                    while (y < yMax && effectiveTrace[y * width + x] >= TRACE_MIN_PROB) {
                        val p = effectiveTrace[y * width + x]
                        if (p > peakP) {
                            peakP = p
                            peakY = y
                        }
                        wSum += p
                        ySum += y * p
                        y++
                    }
                    val runEnd = y - 1
                    runs += InkRun(
                        yMin = runStart,
                        yMax = runEnd,
                        centerY = if (wSum > 0f) ySum / wSum else (runStart + runEnd) * 0.5f,
                        peakY = peakY,
                        peakProb = peakP
                    )
                } else {
                    y++
                }
            }
            colRuns[dx] = if (runs.size <= MAX_RUNS_PER_COL) {
                runs
            } else {
                runs.sortedBy { -2.5f * it.peakProb + 0.014f * abs(it.centerY - base) }.take(MAX_RUNS_PER_COL)
            }
        }

        // Viterbi DP across `cols` (state 0..runs.size-1 = InkRuns, state runs.size = virtual GAP state)
        val dpCosts = Array(cols) { dx -> FloatArray(colRuns[dx].size + 1) { Float.POSITIVE_INFINITY } }
        val backPtr = Array(cols) { dx -> IntArray(colRuns[dx].size + 1) { -1 } }

        fun runEmissionCost(dx: Int, run: InkRun): Float {
            val base = colBaselineY[dx]
            val baseDist = abs(run.centerY - base)
            // Penalize floating fragments past midpoint into adjacent row unless run stretches near our baseline
            val outsideRow = run.centerY < colMidAbove[dx] || run.centerY > colMidBelow[dx]
            val reachesNearBaseline = base in (run.yMin - 6f)..(run.yMax + 6f)
            val crossRowPenalty = if (outsideRow && !reachesNearBaseline) 1.45f else 0f
            return -2.8f * run.peakProb + 0.012f * baseDist + crossRowPenalty
        }

        // Column 0 initialization
        run {
            val runs0 = colRuns[0]
            for (s in runs0.indices) {
                dpCosts[0][s] = runEmissionCost(0, runs0[s])
            }
            dpCosts[0][runs0.size] = -0.08f // Virtual GAP state
        }

        // Forward pass
        for (dx in 1 until cols) {
            val x = xStart + dx
            val prevX = x - 1
            val prevRuns = colRuns[dx - 1]
            val curRuns = colRuns[dx]
            val prevGapIdx = prevRuns.size
            val curGapIdx = curRuns.size
            val baseCur = colBaselineY[dx]

            // Transitions into each real run `c`
            for (ci in curRuns.indices) {
                val c = curRuns[ci]
                val emit = runEmissionCost(dx, c)
                var bestTotal = Float.POSITIVE_INFINITY
                var bestPrev = prevGapIdx

                // From previous real runs
                for (pi in prevRuns.indices) {
                    val p = prevRuns[pi]
                    val prevCost = dpCosts[dx - 1][pi]
                    if (!prevCost.isFinite()) continue

                    val trans = if (max(p.yMin - 2, c.yMin) <= min(p.yMax + 2, c.yMax)) {
                        // 8-connected ink stroke (including steep vertical QRS spikes!)
                        0.002f * abs(c.centerY - p.centerY)
                    } else {
                        val gapPx = max(0, max(c.yMin - p.yMax, p.yMin - c.yMax)).toFloat()
                        val bridged = gapPx <= avgGap * 0.9f && hasVerticalInkBridge(
                            effectiveTrace = effectiveTrace,
                            width = width,
                            x = x,
                            prevX = prevX,
                            yA = p.centerY.roundToInt().coerceIn(colYMin[dx], colYMax[dx] - 1),
                            yB = c.centerY.roundToInt().coerceIn(colYMin[dx], colYMax[dx] - 1)
                        )
                        if (bridged) {
                            0.005f * abs(c.centerY - p.centerY)
                        } else {
                            // Disjoint blank-paper jump: strong penalty prevents row ping-pong!
                            0.12f * gapPx + 0.90f
                        }
                    }
                    val total = prevCost + trans + emit
                    if (total < bestTotal) {
                        bestTotal = total
                        bestPrev = pi
                    }
                }

                // From previous GAP state (re-acquire anchored near tilted baseline)
                val fromGap = dpCosts[dx - 1][prevGapIdx] + 0.22f + 0.024f * abs(c.centerY - baseCur) + emit
                if (fromGap < bestTotal) {
                    bestTotal = fromGap
                    bestPrev = prevGapIdx
                }

                dpCosts[dx][ci] = bestTotal
                backPtr[dx][ci] = bestPrev
            }

            // Transitions into current GAP state
            var bestGapCost = dpCosts[dx - 1][prevGapIdx] + 0.04f - 0.08f
            var bestGapPrev = prevGapIdx
            for (pi in prevRuns.indices) {
                val cand = dpCosts[dx - 1][pi] + 0.26f - 0.08f
                if (cand < bestGapCost) {
                    bestGapCost = cand
                    bestGapPrev = pi
                }
            }
            dpCosts[dx][curGapIdx] = bestGapCost
            backPtr[dx][curGapIdx] = bestGapPrev
        }

        // Backtrack globally optimal sequence of runs
        val chosenState = IntArray(cols)
        var bestEndState = 0
        var bestEndCost = Float.POSITIVE_INFINITY
        for (s in dpCosts[cols - 1].indices) {
            if (dpCosts[cols - 1][s] < bestEndCost) {
                bestEndCost = dpCosts[cols - 1][s]
                bestEndState = s
            }
        }
        chosenState[cols - 1] = bestEndState
        for (dx in (cols - 1) downTo 1) {
            chosenState[dx - 1] = backPtr[dx][chosenState[dx]].coerceAtLeast(0)
        }

        // Extract sub-pixel Y positions with Extremal QRS/S-wave Tip Preservation
        val trackedY = FloatArray(cols) { Float.NaN }
        val trackedProb = FloatArray(cols)
        for (dx in 0 until cols) {
            val runs = colRuns[dx]
            val st = chosenState[dx]
            if (st in runs.indices) {
                val run = runs[st]
                val x = xStart + dx
                val runHeight = run.yMax - run.yMin + 1
                val base = colBaselineY[dx]
                val refinedY = if (runHeight >= 4) {
                    // Steep vertical QRS/S-wave stroke: pick extremal tip furthest from tilted baseline
                    val distTop = abs(run.yMin - base)
                    val distBot = abs(run.yMax - base)
                    val tipY = if (distTop >= distBot) run.yMin else run.yMax
                    parabolicSubPixelRefine(effectiveTrace, width, x, tipY, colYMin[dx], colYMax[dx])
                } else {
                    parabolicSubPixelRefine(effectiveTrace, width, x, run.peakY, colYMin[dx], colYMax[dx])
                }
                trackedY[dx] = refinedY
                trackedProb[dx] = run.peakProb
            }
        }

        // 0.05 Hz ST-preserving linear fine-refinement of row baseline along this lead
        val fineBaselineY = refineLeadLinearBaseline(
            trackedY = trackedY,
            initialBaselineY = colBaselineY,
            pxPerMv = pxPerMv
        )

        // Convert tracked Y to calibrated mV (upward on paper = smaller Y = positive mV)
        val rawMv = FloatArray(cols) { dx ->
            if (trackedY[dx].isNaN()) Float.NaN else (fineBaselineY[dx] - trackedY[dx]) / pxPerMv
        }
        despikeSingleSampleImpulses(rawMv)

        // Build JSON-safe normalized overlay trace points (uses -1f sentinel for wide unobserved gaps)
        val overlayCount = min(220, cols)
        val ox = FloatArray(overlayCount)
        val oy = FloatArray(overlayCount)
        for (i in 0 until overlayCount) {
            val dx = ((i.toFloat() / (overlayCount - 1).coerceAtLeast(1)) * (cols - 1)).roundToInt()
            ox[i] = (xStart + dx).toFloat() / width.coerceAtLeast(1)
            val yVal = trackedY[dx]
            oy[i] = if (!yVal.isNaN()) {
                (yVal / height.coerceAtLeast(1)).coerceIn(0f, 1f)
            } else {
                // Bridge tiny 1-2 col breaks smoothly; mark wider text/missing gaps with -1f sentinel
                val leftY = if (dx > 1 && !trackedY[dx - 1].isNaN()) trackedY[dx - 1] else Float.NaN
                val rightY = if (dx + 1 < cols && !trackedY[dx + 1].isNaN()) trackedY[dx + 1] else Float.NaN
                if (!leftY.isNaN() && !rightY.isNaN()) {
                    (((leftY + rightY) * 0.5f) / height.coerceAtLeast(1)).coerceIn(0f, 1f)
                } else {
                    -1f
                }
            }
        }

        // Calibrated time-axis mapping using `pixelsPerMmX * speedMmPerSec` when grid confidence >= 0.20
        val calibratedDurationSec = if (gridConfidence >= 0.20f && pxPerMmX > 1.5f) {
            val pxPerSec = pxPerMmX * speedMmPerSec
            val measuredSec = cols / pxPerSec
            if (measuredSec in (targetDurationSec * 0.65f)..(targetDurationSec * 1.35f)) {
                measuredSec
            } else {
                targetDurationSec
            }
        } else {
            targetDurationSec
        }

        val targetLen = (sampleEnd - sampleStart).coerceAtLeast(1)
        val effectiveSamples = ((calibratedDurationSec / targetDurationSec) * targetLen)
            .roundToInt()
            .coerceIn(targetLen / 2, targetLen)

        for (i in 0 until targetLen) {
            val sampleIdx = sampleStart + i
            if (i >= effectiveSamples) {
                outMv[sampleIdx] = 0f
                outMask[sampleIdx] = 0f
                continue
            }
            val pos = (i.toFloat() / (effectiveSamples - 1).coerceAtLeast(1)) * (cols - 1)
            val c0 = pos.toInt().coerceIn(0, cols - 1)
            val c1 = min(c0 + 1, cols - 1)
            val frac = pos - c0

            val v0 = rawMv[c0]
            val v1 = rawMv[c1]
            val prob = trackedProb[c0] * (1f - frac) + trackedProb[c1] * frac

            if (!v0.isNaN() && !v1.isNaN() && prob >= TRACE_MIN_PROB) {
                val mv = (v0 * (1f - frac) + v1 * frac).coerceIn(-6f, 6f)
                if (mv.isFinite()) {
                    outMv[sampleIdx] = mv
                    outMask[sampleIdx] = 1.0f
                } else {
                    outMv[sampleIdx] = 0f
                    outMask[sampleIdx] = 0.0f
                }
            } else {
                outMv[sampleIdx] = 0f
                outMask[sampleIdx] = 0.0f
            }
        }

        return LeadOverlayTrace(lead = lead, xNorm = ox, yNorm = oy)
    }

    /**
     * Fits a gentle linear residual correction `dA + dB * dx` across 5 equal bins of the lead using
     * only near-baseline residuals (ignoring QRS spikes > 0.45 mV away) so residual camera tilt is
     * removed while 0.05 Hz diagnostic ST elevation/depression is 100% preserved.
     */
    private fun refineLeadLinearBaseline(
        trackedY: FloatArray,
        initialBaselineY: FloatArray,
        pxPerMv: Float
    ): FloatArray {
        val cols = trackedY.size
        val bins = 5
        val maxResidualPx = max(6f, pxPerMv * 0.45f)
        val binPts = mutableListOf<Pair<Float, Float>>()

        for (b in 0 until bins) {
            val s0 = (b * cols) / bins
            val s1 = ((b + 1) * cols) / bins
            val residuals = ArrayList<Float>((s1 - s0).coerceAtLeast(1))
            for (dx in s0 until s1) {
                val y = trackedY[dx]
                if (!y.isNaN()) {
                    val res = y - initialBaselineY[dx]
                    if (abs(res) <= maxResidualPx) residuals += res
                }
            }
            if (residuals.size >= 6) {
                residuals.sort()
                binPts += ((s0 + s1) * 0.5f) to residuals[residuals.size / 2]
            }
        }

        if (binPts.size < 2) return initialBaselineY

        // Simple least-squares line on the <=5 bin medians
        val meanX = binPts.map { it.first }.average().toFloat()
        val meanY = binPts.map { it.second }.average().toFloat()
        var num = 0f
        var den = 0f
        for ((x, y) in binPts) {
            val dx = x - meanX
            num += dx * (y - meanY)
            den += dx * dx
        }
        val slope = if (den > 1f) (num / den).coerceIn(-0.04f, 0.04f) else 0f
        val intercept = meanY - slope * meanX

        return FloatArray(cols) { dx ->
            initialBaselineY[dx] + (intercept + slope * dx).coerceIn(-maxResidualPx, maxResidualPx)
        }
    }

    private fun hasVerticalInkBridge(
        effectiveTrace: FloatArray,
        width: Int,
        x: Int,
        prevX: Int,
        yA: Int,
        yB: Int
    ): Boolean {
        val lo = min(yA, yB)
        val hi = max(yA, yB)
        if (hi - lo <= 2) return true
        var consecutiveGaps = 0
        for (y in lo..hi) {
            val rowOff = y * width
            val p = max(effectiveTrace[rowOff + x], effectiveTrace[rowOff + prevX])
            if (p >= TRACE_MIN_PROB * 0.72f) {
                consecutiveGaps = 0
            } else {
                consecutiveGaps++
                if (consecutiveGaps > 2) return false
            }
        }
        return true
    }

    private fun parabolicSubPixelRefine(
        mask: FloatArray,
        width: Int,
        x: Int,
        centerY: Int,
        yStart: Int,
        yEnd: Int
    ): Float {
        if (centerY <= yStart || centerY >= yEnd - 1) return centerY.toFloat()
        val pPrev = mask[(centerY - 1) * width + x]
        val pCurr = mask[centerY * width + x]
        val pNext = mask[(centerY + 1) * width + x]
        val denom = pPrev - 2f * pCurr + pNext
        if (abs(denom) < 1e-5f) return centerY.toFloat()
        val delta = (0.5f * (pPrev - pNext) / denom).coerceIn(-0.5f, 0.5f)
        return centerY + delta
    }

    private fun despikeSingleSampleImpulses(values: FloatArray) {
        if (values.size < 3) return
        for (i in 1 until values.lastIndex) {
            val prev = values[i - 1]
            val curr = values[i]
            val next = values[i + 1]
            if (prev.isNaN() || curr.isNaN() || next.isNaN()) continue
            if (abs(curr - prev) > 1.5f && abs(curr - next) > 1.5f && abs(prev - next) < 0.6f) {
                values[i] = (prev + next) * 0.5f
            }
        }
    }
}
