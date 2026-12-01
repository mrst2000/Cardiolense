package com.example.dsp

import com.example.data.model.EcgScanConfig
import com.example.data.model.LeadName
import com.example.data.model.LeadOverlayTrace
import com.example.data.model.PaperLayout
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure Kotlin Stage 2 Multi-Layout Slicer & 1D Calibrated Signal Extractor:
 * - Supports 6x2 (6 rows: Limb I-aVF 0-5s, Precordial V1-V6 5-10s),
 *   3x4 + Rhythm (3 rows x 4 columns @ 2.5s/lead + 10s Lead II rhythm strip), and Auto detection.
 * - Computes column-wise weighted vertical centroid of the U-Net trace probability map.
 * - Converts pixels to calibrated millivolts (mV) and resamples to 500 Hz (12 x 5000).
 * - Builds joint layout + confidence observation mask M_total[12][5000]:
 *   1.0f iff inside active window AND finite AND traceProb >= 0.35 AND |dV| < slewMax.
 */
object PureKotlinSignalExtractor {

    const val SAMPLE_RATE_HZ = 500
    const val DURATION_SECONDS = 10
    const val SAMPLES_PER_LEAD = SAMPLE_RATE_HZ * DURATION_SECONDS // 5000
    private const val TRACE_CONFIDENCE_THRESHOLD = 0.35f
    private const val SLEW_MAX_MV_PER_SAMPLE = 1.4f // Reject impossible jumps / overlapping-lead dropouts

    data class ExtractedEcgData(
        val xReal: Array<FloatArray>,          // 12 x 5000 calibrated mV
        val mTotal: Array<FloatArray>,         // 12 x 5000 binary observation mask (1.0 or 0.0)
        val detectedLayout: PaperLayout,
        val overlayTraces: List<LeadOverlayTrace>
    )

    fun detectPaperLayout(
        requested: PaperLayout,
        traceMask: FloatArray,
        width: Int,
        height: Int
    ): PaperLayout {
        if (requested != PaperLayout.AUTO) return requested

        // Project trace probability vertically to count horizontal lead bands (6 bands vs 4 bands)
        val rowEnergy = FloatArray(height)
        for (y in 0 until height) {
            var sum = 0f
            val off = y * width
            for (x in 0 until width) sum += traceMask[off + x]
            rowEnergy[y] = sum / width.coerceAtLeast(1)
        }

        val score6 = periodicityScore(rowEnergy, bands = 6)
        val score4 = periodicityScore(rowEnergy, bands = 4)
        return if (score6 >= score4) PaperLayout.LAYOUT_6X2 else PaperLayout.LAYOUT_3X4
    }

    private fun periodicityScore(rowEnergy: FloatArray, bands: Int): Float {
        val h = rowEnergy.size
        if (h < bands * 4) return 0f
        val bandH = (h * 0.84f) / bands
        val topMargin = h * 0.08f
        var centerEnergy = 0f
        var gapEnergy = 0f
        for (b in 0 until bands) {
            val cy = (topMargin + (b + 0.5f) * bandH).toInt().coerceIn(0, h - 1)
            val gy = (topMargin + b * bandH).toInt().coerceIn(0, h - 1)
            centerEnergy += rowEnergy[cy]
            gapEnergy += rowEnergy[gy]
        }
        return (centerEnergy - gapEnergy) / bands
    }

    fun extract12LeadSignal(
        traceMask: FloatArray,
        width: Int,
        height: Int,
        pixelsPerMmY: Float,
        config: EcgScanConfig,
        resolvedLayout: PaperLayout
    ): ExtractedEcgData {
        val xReal = Array(12) { FloatArray(SAMPLES_PER_LEAD) }
        val mTotal = Array(12) { FloatArray(SAMPLES_PER_LEAD) }
        val overlays = mutableListOf<LeadOverlayTrace>()

        val pxPerMv = (pixelsPerMmY * config.gain.mmPerMv).coerceAtLeast(6f)
        // Margins excluding calibration pulse on left and border margins
        val sheetLeft = (width * 0.08f).toInt().coerceIn(0, width - 2)
        val sheetRight = (width * 0.96f).toInt().coerceIn(sheetLeft + 2, width)
        val sheetTop = (height * 0.08f).toInt().coerceIn(0, height - 2)
        val sheetBottom = (height * 0.94f).toInt().coerceIn(sheetTop + 2, height)
        val usableW = (sheetRight - sheetLeft).coerceAtLeast(1)
        val usableH = (sheetBottom - sheetTop).coerceAtLeast(1)

        if (resolvedLayout == PaperLayout.LAYOUT_6X2) {
            // 6 rows x 2 columns (5 seconds per lead)
            // Left half (0..2499): I, II, III, aVR, aVL, aVF
            // Right half (2500..4999): V1, V2, V3, V4, V5, V6
            val rowH = usableH / 6f
            val midX = sheetLeft + usableW / 2
            for (row in 0 until 6) {
                val y0 = (sheetTop + row * rowH).toInt().coerceIn(0, height - 1)
                val y1 = (sheetTop + (row + 1) * rowH).toInt().coerceIn(y0 + 1, height)

                // Left limb lead (0..5s)
                val limbLead = LeadName.fromIndex(row)
                overlays += extractWindowIntoLead(
                    traceMask = traceMask,
                    width = width,
                    height = height,
                    xStart = sheetLeft,
                    xEnd = midX,
                    yStart = y0,
                    yEnd = y1,
                    sampleStart = 0,
                    sampleEnd = 2500,
                    pxPerMv = pxPerMv,
                    lead = limbLead,
                    outMv = xReal[limbLead.index],
                    outMask = mTotal[limbLead.index]
                )

                // Right precordial lead (5..10s)
                val precLead = LeadName.fromIndex(row + 6)
                overlays += extractWindowIntoLead(
                    traceMask = traceMask,
                    width = width,
                    height = height,
                    xStart = midX,
                    xEnd = sheetRight,
                    yStart = y0,
                    yEnd = y1,
                    sampleStart = 2500,
                    sampleEnd = 5000,
                    pxPerMv = pxPerMv,
                    lead = precLead,
                    outMv = xReal[precLead.index],
                    outMask = mTotal[precLead.index]
                )
            }
        } else {
            // 3x4 + Rhythm Strip (4 horizontal bands total):
            // Bands 0..2: 4 columns of 2.5s each (1250 samples)
            //   Col 0 (0..2.5s): I, II, III
            //   Col 1 (2.5..5.0s): aVR, aVL, aVF
            //   Col 2 (5.0..7.5s): V1, V2, V3
            //   Col 3 (7.5..10.0s): V4, V5, V6
            // Band 3: Full 10s Lead II rhythm strip (0..5000)
            val rowH = usableH / 4f
            val colW = usableW / 4f
            val leadGrid = arrayOf(
                arrayOf(LeadName.I, LeadName.AVR, LeadName.V1, LeadName.V4),
                arrayOf(LeadName.II, LeadName.AVL, LeadName.V2, LeadName.V5),
                arrayOf(LeadName.III, LeadName.AVF, LeadName.V3, LeadName.V6)
            )

            for (row in 0 until 3) {
                val y0 = (sheetTop + row * rowH).toInt().coerceIn(0, height - 1)
                val y1 = (sheetTop + (row + 1) * rowH).toInt().coerceIn(y0 + 1, height)
                for (col in 0 until 4) {
                    val x0 = (sheetLeft + col * colW).toInt().coerceIn(0, width - 1)
                    val x1 = (sheetLeft + (col + 1) * colW).toInt().coerceIn(x0 + 1, width)
                    val lead = leadGrid[row][col]
                    val s0 = col * 1250
                    val s1 = s0 + 1250
                    overlays += extractWindowIntoLead(
                        traceMask = traceMask,
                        width = width,
                        height = height,
                        xStart = x0,
                        xEnd = x1,
                        yStart = y0,
                        yEnd = y1,
                        sampleStart = s0,
                        sampleEnd = s1,
                        pxPerMv = pxPerMv,
                        lead = lead,
                        outMv = xReal[lead.index],
                        outMask = mTotal[lead.index]
                    )
                }
            }

            // Bottom rhythm strip populates full 10s Lead II (preserving 0..2.5s if higher confidence)
            val ry0 = (sheetTop + 3f * rowH).toInt().coerceIn(0, height - 1)
            val ry1 = sheetBottom.coerceIn(ry0 + 1, height)
            val rhythmMv = FloatArray(SAMPLES_PER_LEAD)
            val rhythmMask = FloatArray(SAMPLES_PER_LEAD)
            extractWindowIntoLead(
                traceMask = traceMask,
                width = width,
                height = height,
                xStart = sheetLeft,
                xEnd = sheetRight,
                yStart = ry0,
                yEnd = ry1,
                sampleStart = 0,
                sampleEnd = SAMPLES_PER_LEAD,
                pxPerMv = pxPerMv,
                lead = LeadName.II,
                outMv = rhythmMv,
                outMask = rhythmMask
            )
            // Merge 10s Lead II rhythm strip into Lead II observed windows
            for (i in 0 until SAMPLES_PER_LEAD) {
                if (rhythmMask[i] > 0.5f) {
                    xReal[LeadName.II.index][i] = rhythmMv[i]
                    mTotal[LeadName.II.index][i] = 1.0f
                }
            }
        }

        return ExtractedEcgData(
            xReal = xReal,
            mTotal = mTotal,
            detectedLayout = resolvedLayout,
            overlayTraces = overlays.sortedBy { it.lead.index }
        )
    }

    private fun extractWindowIntoLead(
        traceMask: FloatArray,
        width: Int,
        height: Int,
        xStart: Int,
        xEnd: Int,
        yStart: Int,
        yEnd: Int,
        sampleStart: Int,
        sampleEnd: Int,
        pxPerMv: Float,
        lead: LeadName,
        outMv: FloatArray,
        outMask: FloatArray
    ): LeadOverlayTrace {
        val cols = (xEnd - xStart).coerceAtLeast(1)
        val rawY = FloatArray(cols) { Float.NaN }
        val rawProb = FloatArray(cols)

        for (dx in 0 until cols) {
            val x = xStart + dx
            var wSum = 0f
            var ySum = 0f
            var peakP = 0f
            for (y in yStart until yEnd) {
                val p = traceMask[y * width + x]
                if (p > peakP) peakP = p
                if (p >= 0.22f) {
                    val weight = p * p
                    wSum += weight
                    ySum += y * weight
                }
            }
            rawProb[dx] = peakP
            if (wSum > 0.05f && peakP >= 0.22f) {
                rawY[dx] = ySum / wSum
            }
        }

        // Isoelectric baseline via median of valid Y coordinates in this lead band
        val validYs = rawY.filter { !it.isNaN() }.sorted()
        val baselineY = if (validYs.isNotEmpty()) {
            validYs[validYs.size / 2]
        } else {
            (yStart + yEnd) * 0.5f
        }

        // Convert to calibrated mV (upward on ECG paper = smaller Y = positive mV)
        val rawMv = FloatArray(cols) { i ->
            if (rawY[i].isNaN()) Float.NaN else (baselineY - rawY[i]) / pxPerMv
        }

        // Build downsampled overlay points (<= 160 points per lead) in normalized 0..1 image coords
        val overlayCount = min(160, cols)
        val ox = FloatArray(overlayCount)
        val oy = FloatArray(overlayCount)
        for (i in 0 until overlayCount) {
            val dx = ((i.toFloat() / (overlayCount - 1).coerceAtLeast(1)) * (cols - 1)).toInt()
            ox[i] = (xStart + dx).toFloat() / width.coerceAtLeast(1)
            val yVal = if (!rawY[dx].isNaN()) rawY[dx] else baselineY
            oy[i] = yVal / height.coerceAtLeast(1)
        }

        // Resample column signal onto target 500 Hz sample range [sampleStart, sampleEnd)
        val targetLen = (sampleEnd - sampleStart).coerceAtLeast(1)
        var prevValidMv = 0f
        var hasPrev = false
        for (i in 0 until targetLen) {
            val pos = (i.toFloat() / (targetLen - 1).coerceAtLeast(1)) * (cols - 1)
            val c0 = pos.toInt().coerceIn(0, cols - 1)
            val c1 = min(c0 + 1, cols - 1)
            val frac = pos - c0

            val v0 = rawMv[c0]
            val v1 = rawMv[c1]
            val p0 = rawProb[c0]
            val p1 = rawProb[c1]
            val prob = p0 * (1f - frac) + p1 * frac

            val sampleIdx = sampleStart + i
            if (!v0.isNaN() && !v1.isNaN() && prob >= TRACE_CONFIDENCE_THRESHOLD) {
                val mv = (v0 * (1f - frac) + v1 * frac).coerceIn(-6f, 6f)
                val slewOk = !hasPrev || abs(mv - prevValidMv) < SLEW_MAX_MV_PER_SAMPLE
                if (mv.isFinite() && slewOk) {
                    outMv[sampleIdx] = mv
                    outMask[sampleIdx] = 1.0f
                    prevValidMv = mv
                    hasPrev = true
                } else {
                    // Dropout from overlapping leads -> leave as 0.0 so ImputeECG heals cleanly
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
}
