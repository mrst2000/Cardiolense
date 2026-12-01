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
 * Pure Kotlin Stage 2 Data-Driven Multi-Layout Slicer & Continuity-Guided Peak-Preserving Ridge Tracker:
 * 1. Suppresses printed lead-label pixels using `textMask` (`effectiveTrace = trace * (1 - 0.85 * text)`).
 * 2. Detects active ECG ink bounding box (`1%–99%` cumulative energy) & skips left-edge 1 mV pulse.
 * 3. Locates actual 6 (6x2) or 4 (3x4 + rhythm) horizontal baselines via Gaussian-smoothed row
 *    projection peak finding + non-maximum suppression, setting dynamic corridors between rows.
 * 4. Tracks each lead with a 2-pass continuity-guided ridge tracker that allows vertical jumps ONLY
 *    along connected vertical ink strokes (preserving steep QRS/S-wave extremal tips with 3-point
 *    parabolic sub-pixel refinement) and refuses to jump across blank space to adjacent leads.
 * 5. Maps time axis using calibrated `pixelsPerMmX * speed.mmPerSec` when grid confidence >= 0.20,
 *    with broken slew rejection removed and a gentle 3-point impulse-only despiker.
 */
object PureKotlinSignalExtractor {

    const val SAMPLE_RATE_HZ = 500
    const val DURATION_SECONDS = 10
    const val SAMPLES_PER_LEAD = SAMPLE_RATE_HZ * DURATION_SECONDS // 5000
    private const val TRACE_MIN_PROB = 0.20f

    data class ExtractedEcgData(
        val xReal: Array<FloatArray>,          // 12 x 5000 calibrated mV
        val mTotal: Array<FloatArray>,         // 12 x 5000 binary observation mask (1.0 or 0.0)
        val detectedLayout: PaperLayout,
        val overlayTraces: List<LeadOverlayTrace>,
        val detectedBaselineYNorm: FloatArray  // Normalized 0..1 baseline Y positions for visual overlay
    )

    private data class InkRun(
        val yMin: Int,
        val yMax: Int,
        val centerY: Float,
        val peakY: Int,
        val peakProb: Float
    )

    fun detectPaperLayout(
        requested: PaperLayout,
        traceMask: FloatArray,
        textMask: FloatArray,
        width: Int,
        height: Int
    ): PaperLayout {
        if (requested != PaperLayout.AUTO) return requested

        val effective = suppressTextPixels(traceMask, textMask)
        val rowEnergy = computeRowProjection(effective, width, height)
        val smoothed = gaussianSmooth1D(rowEnergy, sigma = (height * 0.012f).coerceAtLeast(2f))

        val peaks6 = findBaselinePeaks(smoothed, numRows = 6, inkTop = 0, inkBottom = height - 1)
        val peaks4 = findBaselinePeaks(smoothed, numRows = 4, inkTop = 0, inkBottom = height - 1)

        val score6 = evaluateBandFit(smoothed, peaks6)
        val score4 = evaluateBandFit(smoothed, peaks4)
        return if (score6 >= score4) PaperLayout.LAYOUT_6X2 else PaperLayout.LAYOUT_3X4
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
        // 1. Suppress lead labels (`I, II, V1..V6, 1mV`) so text never pulls traces upward
        val effectiveTrace = suppressTextPixels(traceMask, textMask)

        // 2. Data-driven active ECG bounding box (1%–99% cumulative energy)
        val colProj = computeColProjection(effectiveTrace, width, height)
        val rowProj = computeRowProjection(effectiveTrace, width, height)

        val (inkLeft, inkRight) = findCumulativeBounds(colProj, 0.01f, 0.99f, fallbackStart = (width * 0.03f).toInt(), fallbackEnd = (width * 0.97f).toInt())
        val (inkTop, inkBottom) = findCumulativeBounds(rowProj, 0.01f, 0.99f, fallbackStart = (height * 0.04f).toInt(), fallbackEnd = (height * 0.96f).toInt())

        // Skip left-edge 1 mV square calibration pulse so signalStartX begins cleanly on ECG trace
        val signalStartX = skipLeftCalibrationPulse(
            effectiveTrace = effectiveTrace,
            width = width,
            height = height,
            inkLeft = inkLeft,
            inkRight = inkRight,
            inkTop = inkTop,
            inkBottom = inkBottom,
            pixelsPerMmX = pixelsPerMmX,
            config = config
        )

        // 3. Detect actual horizontal baseline rows via Gaussian-smoothed peak finding + NMS
        val numRows = if (resolvedLayout == PaperLayout.LAYOUT_3X4) 4 else 6
        val smoothedRows = gaussianSmooth1D(rowProj, sigma = (height * 0.012f).coerceAtLeast(2f))
        val detectedBaselines = findBaselinePeaks(
            smoothedRowProj = smoothedRows,
            numRows = numRows,
            inkTop = inkTop,
            inkBottom = inkBottom
        )

        // Build dynamic vertical corridors between midpoints of adjacent detected baselines (+20% overlap for tall QRS)
        val corridors = buildDynamicCorridors(detectedBaselines, height)

        val xReal = Array(12) { FloatArray(SAMPLES_PER_LEAD) }
        val mTotal = Array(12) { FloatArray(SAMPLES_PER_LEAD) }
        val overlays = mutableListOf<LeadOverlayTrace>()
        val pxPerMv = (pixelsPerMmY * config.gain.mmPerMv).coerceAtLeast(6f)
        val refinedBaselinesNorm = FloatArray(numRows)

        if (resolvedLayout == PaperLayout.LAYOUT_6X2) {
            // Find true center split between Limb (0-5s) and Precordial (5-10s),
            // refined by checking textMask peak near 0.42..0.58 of [signalStartX, inkRight] where V1..V6 labels sit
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
                val (yMin, yMax) = corridors[row]
                val initialBaselineY = detectedBaselines[row]

                val limbLead = LeadName.fromIndex(row)
                val (limbOverlay, limbRefinedY) = trackAndExtractLead(
                    effectiveTrace = effectiveTrace,
                    width = width,
                    height = height,
                    xStart = signalStartX,
                    xEnd = midX,
                    yStart = yMin,
                    yEnd = yMax,
                    initialBaselineY = initialBaselineY,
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
                val (precOverlay, precRefinedY) = trackAndExtractLead(
                    effectiveTrace = effectiveTrace,
                    width = width,
                    height = height,
                    xStart = midX,
                    xEnd = inkRight,
                    yStart = yMin,
                    yEnd = yMax,
                    initialBaselineY = initialBaselineY,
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
                refinedBaselinesNorm[row] = ((limbRefinedY + precRefinedY) * 0.5f / height.coerceAtLeast(1)).coerceIn(0f, 1f)
            }
        } else {
            // 3x4 + Rhythm Strip (4 detected baseline rows)
            val usableW = (inkRight - signalStartX).coerceAtLeast(4)
            val colW = usableW / 4f
            val leadGrid = arrayOf(
                arrayOf(LeadName.I, LeadName.AVR, LeadName.V1, LeadName.V4),
                arrayOf(LeadName.II, LeadName.AVL, LeadName.V2, LeadName.V5),
                arrayOf(LeadName.III, LeadName.AVF, LeadName.V3, LeadName.V6)
            )

            for (row in 0 until 3) {
                val (yMin, yMax) = corridors[row]
                val initialBaselineY = detectedBaselines[row]
                var rowYAccum = 0f
                for (col in 0 until 4) {
                    val x0 = (signalStartX + col * colW).roundToInt().coerceIn(0, width - 2)
                    val x1 = (signalStartX + (col + 1) * colW).roundToInt().coerceIn(x0 + 2, width)
                    val lead = leadGrid[row][col]
                    val s0 = col * 1250
                    val s1 = s0 + 1250
                    val (ov, refY) = trackAndExtractLead(
                        effectiveTrace = effectiveTrace,
                        width = width,
                        height = height,
                        xStart = x0,
                        xEnd = x1,
                        yStart = yMin,
                        yEnd = yMax,
                        initialBaselineY = initialBaselineY,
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
                    rowYAccum += refY
                }
                refinedBaselinesNorm[row] = ((rowYAccum / 4f) / height.coerceAtLeast(1)).coerceIn(0f, 1f)
            }

            // Bottom rhythm strip populates full 10s Lead II
            val (ryMin, ryMax) = corridors[3]
            val rhythmMv = FloatArray(SAMPLES_PER_LEAD)
            val rhythmMask = FloatArray(SAMPLES_PER_LEAD)
            val (_, ryRefY) = trackAndExtractLead(
                effectiveTrace = effectiveTrace,
                width = width,
                height = height,
                xStart = signalStartX,
                xEnd = inkRight,
                yStart = ryMin,
                yEnd = ryMax,
                initialBaselineY = detectedBaselines[3],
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
            refinedBaselinesNorm[3] = (ryRefY / height.coerceAtLeast(1)).coerceIn(0f, 1f)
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
            detectedBaselineYNorm = refinedBaselinesNorm
        )
    }

    private fun suppressTextPixels(traceMask: FloatArray, textMask: FloatArray): FloatArray {
        val n = traceMask.size
        if (textMask.size != n) return traceMask.copyOf()
        return FloatArray(n) { i ->
            val t = textMask[i].coerceIn(0f, 1f)
            (traceMask[i] * (1f - 0.85f * t)).coerceIn(0f, 1f)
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

    private fun computeRowProjection(mask: FloatArray, width: Int, height: Int): FloatArray {
        val proj = FloatArray(height)
        for (y in 0 until height) {
            var s = 0f
            val off = y * width
            for (x in 0 until width) s += mask[off + x]
            proj[y] = s / width.coerceAtLeast(1)
        }
        return proj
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
     * Detects a printed 1 mV square calibration pulse at the far left of `[inkLeft, inkRight]`
     * and advances `signalStartX` cleanly past the pulse step so it never pollutes Lead I..aVF.
     */
    private fun skipLeftCalibrationPulse(
        effectiveTrace: FloatArray,
        width: Int,
        height: Int,
        inkLeft: Int,
        inkRight: Int,
        inkTop: Int,
        inkBottom: Int,
        pixelsPerMmX: Float,
        config: EcgScanConfig
    ): Int {
        val span = (inkRight - inkLeft).coerceAtLeast(1)
        val searchEnd = min(inkRight - 1, inkLeft + (span * 0.13f).roundToInt())
        if (searchEnd <= inkLeft + 12) return inkLeft

        val expectedPulsePx = (pixelsPerMmX * config.speed.mmPerSec * 0.2f).roundToInt().coerceIn(8, (span * 0.09f).roundToInt().coerceAtLeast(10))

        // Vertical edge density: the square calibration pulse creates two crisp vertical strokes separated by ~5 mm
        val vertEdgeStrength = FloatArray(searchEnd - inkLeft)
        for (dx in vertEdgeStrength.indices) {
            val x = inkLeft + dx
            var verticalInkRuns = 0
            var runLen = 0
            for (y in inkTop..inkBottom) {
                if (effectiveTrace[y * width + x] >= 0.25f) {
                    runLen++
                } else {
                    if (runLen >= 10) verticalInkRuns += runLen
                    runLen = 0
                }
            }
            vertEdgeStrength[dx] = verticalInkRuns.toFloat()
        }

        // Look for the rightmost strong vertical step within the left calibration zone
        val maxEdge = vertEdgeStrength.maxOrNull() ?: 0f
        if (maxEdge < 20f) return inkLeft

        var lastStepDx = -1
        for (dx in vertEdgeStrength.indices) {
            if (vertEdgeStrength[dx] >= maxEdge * 0.45f) {
                lastStepDx = dx
            }
        }

        // Advance just past the pulse trailing baseline (~1.5 mm) if pulse width is plausible
        return if (lastStepDx in (expectedPulsePx / 2)..(searchEnd - inkLeft - 2)) {
            (inkLeft + lastStepDx + (pixelsPerMmX * 1.5f).roundToInt()).coerceIn(inkLeft, searchEnd)
        } else {
            inkLeft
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

    /**
     * Locates the `numRows` true horizontal baseline peaks via local-maxima detection and
     * greedy non-maximum suppression with minimum spacing `inkHeight / (numRows * 1.45f)`.
     */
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

        // Fill any missing rows cleanly via evenly spaced anchors inside [inkTop, inkBottom]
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

        // Guarantee exact `numRows` sorted top-to-bottom
        while (chosen.size < numRows) {
            val r = chosen.size
            chosen += (inkTop + ((r + 0.5f) / numRows) * inkHeight).roundToInt().coerceIn(inkTop, inkBottom)
        }
        chosen.sort()
        return FloatArray(numRows) { chosen[it].toFloat() }
    }

    private fun evaluateBandFit(smoothed: FloatArray, peaks: FloatArray): Float {
        if (peaks.size < 2) return 0f
        var peakSum = 0f
        var valleySum = 0f
        for (i in peaks.indices) {
            peakSum += smoothed[peaks[i].roundToInt().coerceIn(0, smoothed.lastIndex)]
            if (i > 0) {
                val mid = ((peaks[i - 1] + peaks[i]) * 0.5f).roundToInt().coerceIn(0, smoothed.lastIndex)
                valleySum += smoothed[mid]
            }
        }
        return (peakSum / peaks.size) - (valleySum / (peaks.size - 1))
    }

    private fun buildDynamicCorridors(baselines: FloatArray, height: Int): List<Pair<Int, Int>> {
        val n = baselines.size
        val avgGap = if (n >= 2) (baselines.last() - baselines.first()) / (n - 1) else height / 6f
        val overlapMargin = avgGap * 0.20f // ±20% corridor overlap so tall QRS peaks are never clipped

        return List(n) { r ->
            val prevMid = if (r == 0) {
                baselines[0] - avgGap * 0.65f
            } else {
                (baselines[r - 1] + baselines[r]) * 0.5f
            }
            val nextMid = if (r == n - 1) {
                baselines[r] + avgGap * 0.65f
            } else {
                (baselines[r] + baselines[r + 1]) * 0.5f
            }
            val top = (prevMid - overlapMargin).roundToInt().coerceIn(0, height - 2)
            val bottom = (nextMid + overlapMargin).roundToInt().coerceIn(top + 2, height)
            top to bottom
        }
    }

    /**
     * Finds the horizontal split between left limb leads (I-aVF) and right precordial leads (V1-V6)
     * by checking for a vertical concentration of `textMask` labels near 42%..58% of the signal span.
     */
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

        val searchL = (signalStartX + span * 0.42f).roundToInt().coerceIn(signalStartX + 1, inkRight - 1)
        val searchR = (signalStartX + span * 0.58f).roundToInt().coerceIn(searchL + 1, inkRight - 1)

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
        // Only shift from geometric midpoint if significant label text (V1..V6) is detected there
        return if (bestTextSum > (inkBottom - inkTop) * 0.015f) bestX else geometricMid
    }

    /**
     * 2-Pass Continuity-Guided Peak-Preserving Ridge Tracker:
     * - Pass 1: Finds contiguous vertical ink runs per column & estimates robust row baselineY.
     * - Pass 2: Forward continuity tracking choosing minimum-cost run per column (cheap vertical jumps
     *   ONLY when continuous vertical ink connects prevY -> curY, rejecting cross-lead jumps across
     *   white space). Preserves extremal QRS/S-wave tips with 3-point sub-pixel parabolic fit.
     * - Applies gentle 3-point despiker ONLY on single-sample impulse glitches (> 1.5 mV).
     * - Maps pixels to time using calibrated `pixelsPerMmX * speedMmPerSec` when grid confidence >= 0.20.
     */
    private fun trackAndExtractLead(
        effectiveTrace: FloatArray,
        width: Int,
        height: Int,
        xStart: Int,
        xEnd: Int,
        yStart: Int,
        yEnd: Int,
        initialBaselineY: Float,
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
    ): Pair<LeadOverlayTrace, Float> {
        val cols = (xEnd - xStart).coerceAtLeast(2)

        // Pass 1: Extract all vertical connected ink runs (`effectiveTrace >= 0.20f`) for every column
        val colRuns = Array<List<InkRun>>(cols) { emptyList() }
        val strongestYs = ArrayList<Float>(cols)

        for (dx in 0 until cols) {
            val x = xStart + dx
            val runs = mutableListOf<InkRun>()
            var y = yStart
            while (y < yEnd) {
                if (effectiveTrace[y * width + x] >= TRACE_MIN_PROB) {
                    val runStart = y
                    var peakY = y
                    var peakP = effectiveTrace[y * width + x]
                    var wSum = 0f
                    var ySum = 0f
                    while (y < yEnd && effectiveTrace[y * width + x] >= TRACE_MIN_PROB) {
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
            colRuns[dx] = runs
            // Pick strongest run closest to initialBaselineY for baseline refinement
            val anchorRun = runs.minByOrNull { abs(it.centerY - initialBaselineY) - it.peakProb * 18f }
            if (anchorRun != null) {
                strongestYs += anchorRun.centerY
            }
        }

        // Refined robust baseline via median of tracked row positions
        val baselineY = if (strongestYs.size >= 8) {
            strongestYs.sort()
            strongestYs[strongestYs.size / 2]
        } else {
            initialBaselineY
        }

        // Pass 2: Continuity-guided ridge tracking with vertical ink-bridge check + extremal tip preservation
        val trackedY = FloatArray(cols) { Float.NaN }
        val trackedProb = FloatArray(cols)
        val ambiguousMask = BooleanArray(cols)
        var prevY = baselineY
        var hasPrev = false

        for (dx in 0 until cols) {
            val x = xStart + dx
            val runs = colRuns[dx]
            if (runs.isEmpty()) continue

            var bestRun: InkRun? = null
            var bestCost = Float.POSITIVE_INFINITY
            var secondBestCost = Float.POSITIVE_INFINITY

            for (run in runs) {
                val baseCost = -2.5f * run.peakProb + 0.012f * abs(run.centerY - baselineY)
                val jumpPenalty = if (hasPrev) {
                    val dist = abs(run.centerY - prevY)
                    if (dist <= 3.5f) {
                        0.004f * dist
                    } else {
                        val bridged = hasVerticalInkBridge(
                            effectiveTrace = effectiveTrace,
                            width = width,
                            x = x,
                            prevX = (x - 1).coerceAtLeast(xStart),
                            yA = prevY.roundToInt().coerceIn(yStart, yEnd - 1),
                            yB = run.centerY.roundToInt().coerceIn(yStart, yEnd - 1)
                        )
                        if (bridged) {
                            // Continuous vertical ink stroke (steep QRS spike) -> cheap jump!
                            0.004f * dist
                        } else {
                            // Blank white paper gap (adjacent lead like V2->V3) -> heavy penalty!
                            0.085f * dist + 0.65f
                        }
                    }
                } else {
                    0f
                }

                val cost = baseCost + jumpPenalty
                if (cost < bestCost) {
                    secondBestCost = bestCost
                    bestCost = cost
                    bestRun = run
                } else if (cost < secondBestCost) {
                    secondBestCost = cost
                }
            }

            if (bestRun != null) {
                // Detect unresolvable crossing ambiguity: two distinct runs with nearly identical cost
                val isCrossingAmbiguity = runs.size >= 2 &&
                    abs(secondBestCost - bestCost) < 0.06f &&
                    runs.maxOf { it.yMax } - runs.minOf { it.yMin } > 12

                if (isCrossingAmbiguity) {
                    ambiguousMask[dx] = true
                    trackedProb[dx] = 0f
                } else {
                    // Extremal Tip Preservation for steep vertical QRS/S-wave strokes!
                    val runHeight = bestRun.yMax - bestRun.yMin + 1
                    val refinedY = if (runHeight >= 4) {
                        // Pick tip furthest from baselineY inside this connected vertical ink stroke
                        val distTop = abs(bestRun.yMin - baselineY)
                        val distBot = abs(bestRun.yMax - baselineY)
                        val tipY = if (distTop >= distBot) bestRun.yMin else bestRun.yMax
                        parabolicSubPixelRefine(effectiveTrace, width, x, tipY, yStart, yEnd)
                    } else {
                        parabolicSubPixelRefine(effectiveTrace, width, x, bestRun.peakY, yStart, yEnd)
                    }
                    trackedY[dx] = refinedY
                    trackedProb[dx] = bestRun.peakProb
                    prevY = refinedY
                    hasPrev = true
                }
            }
        }

        // Convert tracked Y to calibrated mV (upward on paper = smaller Y = positive mV)
        val rawMv = FloatArray(cols) { i ->
            if (trackedY[i].isNaN()) Float.NaN else (baselineY - trackedY[i]) / pxPerMv
        }

        // Gentle 3-point impulse-only despike filter (> 1.5 mV single-sample spike that immediately returns)
        despikeSingleSampleImpulses(rawMv)

        // Build normalized overlay trace points (<= 180 points per lead) directly aligned with paper photo
        val overlayCount = min(180, cols)
        val ox = FloatArray(overlayCount)
        val oy = FloatArray(overlayCount)
        for (i in 0 until overlayCount) {
            val dx = ((i.toFloat() / (overlayCount - 1).coerceAtLeast(1)) * (cols - 1)).roundToInt()
            ox[i] = (xStart + dx).toFloat() / width.coerceAtLeast(1)
            val yVal = if (!trackedY[dx].isNaN()) trackedY[dx] else baselineY
            oy[i] = yVal / height.coerceAtLeast(1)
        }

        // Calibrated time-axis mapping:
        // Use `pixelsPerMmX * speedMmPerSec` when grid confidence >= 0.20, clamped cleanly to column span
        val calibratedDurationSec = if (gridConfidence >= 0.20f && pxPerMmX > 1.5f) {
            val pxPerSec = pxPerMmX * speedMmPerSec
            val measuredSec = cols / pxPerSec
            // Blend safely if measured duration is within plausible ±35% of standard strip duration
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
            val ambiguous = ambiguousMask[c0] || ambiguousMask[c1]

            if (!ambiguous && !v0.isNaN() && !v1.isNaN() && prob >= TRACE_MIN_PROB) {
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

        return LeadOverlayTrace(lead = lead, xNorm = ox, yNorm = oy) to baselineY
    }

    /**
     * Returns true iff `effectiveTrace` maintains a continuous vertical ink bridge between `yA` and `yB`
     * across column `x` or `prevX` (allowing at most a 1-pixel anti-aliasing break).
     */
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
            if (p >= TRACE_MIN_PROB * 0.75f) {
                consecutiveGaps = 0
            } else {
                consecutiveGaps++
                if (consecutiveGaps > 2) return false
            }
        }
        return true
    }

    /**
     * 3-point sub-pixel parabolic peak fit around integer pixel `centerY`.
     */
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

    /**
     * Removes ONLY isolated 1-sample impulse spikes (> 1.5 mV jump that immediately returns)
     * without smoothing real multi-sample QRS complexes.
     */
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
