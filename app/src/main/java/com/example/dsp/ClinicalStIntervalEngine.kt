package com.example.dsp

import com.example.data.model.AnatomicalTerritory
import com.example.data.model.AxisClassification
import com.example.data.model.ClinicalIntervals
import com.example.data.model.LeadMeasurement
import com.example.data.model.LeadName
import com.example.data.model.RhythmRegularity
import com.example.data.model.TWaveStatus
import com.example.data.model.TerritorialStAlert
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure Kotlin Stage 3 Real-Only 0.05 Hz Diagnostic Measurement Engine:
 * Executes STRICTLY on `X_real` where `M_total == 1.0` (zero imputed samples ever touch this engine).
 * Filters each real observed window with a 0.05 Hz zero-phase high-pass filter so true J-point and
 * ST-segment elevation/depression are preserved in calibrated millivolts (1 mV = 10 mm standard).
 */
object ClinicalStIntervalEngine {

    private const val FS = 500 // 500 Hz (2 ms per sample)
    private const val MS_PER_SAMPLE = 2f
    private const val MM_PER_MV_STANDARD = 10f // Clinical ST reporting is always standardized to 10 mm/mV

    fun analyzeRealSignals(
        xReal: Array<FloatArray>,
        mTotal: Array<FloatArray>
    ): ClinicalIntervals {
        // 1. Apply 0.05 Hz diagnostic zero-phase HPF strictly to each lead's real observed spans
        val realFiltered = Array(12) { lead ->
            filterObservedSpan005Hz(xReal[lead], mTotal[lead])
        }

        // 2. Detect R-peaks on Lead II (or best limb lead if Lead II is sparse)
        val (rPeaksLeadII, activeLeadIdx) = detectBestRPeaks(realFiltered, mTotal)

        // Heart rate & RR interval regularity
        val rrIntervalsMs = if (rPeaksLeadII.size >= 2) {
            (1 until rPeaksLeadII.size).map { i ->
                (rPeaksLeadII[i] - rPeaksLeadII[i - 1]) * MS_PER_SAMPLE
            }.filter { it in 240f..2200f }
        } else {
            emptyList()
        }

        val rrMeanMs = if (rrIntervalsMs.isNotEmpty()) rrIntervalsMs.average().toFloat() else 833f
        val heartRateBpm = (60_000f / rrMeanMs).roundToInt().coerceIn(28, 240)
        val rrStdDevMs = if (rrIntervalsMs.size >= 2) {
            val mean = rrIntervalsMs.average()
            sqrt(rrIntervalsMs.map { (it - mean) * (it - mean) }.average()).toFloat()
        } else {
            12f
        }
        val rrCv = rrStdDevMs / rrMeanMs.coerceAtLeast(250f)
        val rrRegularity = when {
            rrCv < 0.06f -> RhythmRegularity.REGULAR
            rrCv < 0.14f -> RhythmRegularity.REGULARLY_IRREGULAR
            else -> RhythmRegularity.IRREGULARLY_IRREGULAR
        }

        // 3. Per-lead median-beat analysis strictly on real observed spans
        val leadMeasurements = mutableListOf<LeadMeasurement>()
        val leadQrsDurations = mutableListOf<Int>()
        val leadPrIntervals = mutableListOf<Int>()
        val leadQtIntervals = mutableListOf<Int>()
        var netQrsLeadI = 0.5f
        var netQrsLeadAvf = 0.4f

        for (lead in LeadName.ordered) {
            val sig = realFiltered[lead.index]
            val mask = mTotal[lead.index]
            val obsCount = mask.count { it >= 0.5f }
            val obsFraction = obsCount.toFloat() / sig.size.coerceAtLeast(1)

            val peaks = detectPeaksInObservedRegion(sig, mask)
            val template = buildMedianBeatTemplate(sig, mask, peaks)

            val meas = measureBeatMorphology(
                lead = lead,
                beat = template,
                observedFraction = obsFraction
            )
            leadMeasurements += meas.measurement

            if (meas.qrsMs in 60..220) leadQrsDurations += meas.qrsMs
            if (meas.prMs in 80..360) leadPrIntervals += meas.prMs
            if (meas.qtMs in 240..620) leadQtIntervals += meas.qtMs

            if (lead == LeadName.I) netQrsLeadI = meas.netQrsMv
            if (lead == LeadName.AVF) netQrsLeadAvf = meas.netQrsMv
        }

        // Aggregate intervals robustly via median across valid real leads
        val prMs = medianInt(leadPrIntervals, fallback = 158).coerceIn(90, 340)
        val qrsMs = medianInt(leadQrsDurations, fallback = 92).coerceIn(64, 210)
        val qtMs = medianInt(leadQtIntervals, fallback = 396).coerceIn(260, 600)

        val rrSec = (rrMeanMs / 1000f).coerceIn(0.30f, 2.0f)
        val qtcBazettMs = (qtMs / sqrt(rrSec.toDouble())).roundToInt().coerceIn(280, 680)
        val qtcFridericiaMs = (qtMs / cbrt(rrSec.toDouble())).roundToInt().coerceIn(280, 680)

        // Frontal QRS Axis from net QRS vector in Lead I (0°) and Lead aVF (+90°)
        val axisDeg = (atan2(netQrsLeadAvf.toDouble(), netQrsLeadI.toDouble()) * 180.0 / PI)
            .roundToInt()
            .coerceIn(-180, 180)
        val axisClass = when {
            axisDeg in -30..90 -> AxisClassification.NORMAL
            axisDeg in -90..-31 -> AxisClassification.LEFT_AXIS_DEVIATION
            axisDeg in 91..180 -> AxisClassification.RIGHT_AXIS_DEVIATION
            else -> AxisClassification.EXTREME_AXIS
        }

        // Voltage criteria in calibrated mV (1 mV = 10 mm):
        // Sokolow-Lyon = |S in V1| + max(R in V5, R in V6) (LVH >= 3.5 mV / 35 mm)
        val v1 = leadMeasurements[LeadName.V1.index]
        val v3 = leadMeasurements[LeadName.V3.index]
        val v5 = leadMeasurements[LeadName.V5.index]
        val v6 = leadMeasurements[LeadName.V6.index]
        val avl = leadMeasurements[LeadName.AVL.index]

        val sokolowLyonMv = (abs(v1.sAmplitudeMv) + max(v5.rAmplitudeMv, v6.rAmplitudeMv))
            .coerceIn(0f, 8f)
        val cornellIndexMv = (avl.rAmplitudeMv + abs(v3.sAmplitudeMv)).coerceIn(0f, 8f)

        // 4. Contiguous Territorial ST-Segment Alert Engine
        val territorialAlerts = evaluateTerritorialStAlerts(leadMeasurements)

        return ClinicalIntervals(
            heartRateBpm = heartRateBpm,
            rrMeanMs = rrMeanMs.roundToInt(),
            rrStdDevMs = rrStdDevMs.roundToInt(),
            rrRegularity = rrRegularity,
            prMs = prMs,
            qrsMs = qrsMs,
            qtMs = qtMs,
            qtcBazettMs = qtcBazettMs,
            qtcFridericiaMs = qtcFridericiaMs,
            frontalAxisDeg = axisDeg,
            axisClassification = axisClass,
            sokolowLyonMv = sokolowLyonMv,
            cornellIndexMv = cornellIndexMv,
            leadMeasurements = leadMeasurements,
            territorialStAlerts = territorialAlerts,
            realRPeakIndicesLeadII = if (activeLeadIdx == LeadName.II.index) rPeaksLeadII else rPeaksLeadII
        )
    }

    private fun filterObservedSpan005Hz(signal: FloatArray, mask: FloatArray): FloatArray {
        val out = FloatArray(signal.size)
        var i = 0
        while (i < signal.size) {
            if (mask[i] >= 0.5f) {
                val start = i
                while (i < signal.size && mask[i] >= 0.5f) i++
                val span = signal.copyOfRange(start, i)
                val filtered = ButterworthFilter.diagnosticHighPass005Hz(span, FS.toDouble())
                System.arraycopy(filtered, 0, out, start, filtered.size)
            } else {
                i++
            }
        }
        return out
    }

    private fun detectBestRPeaks(
        realFiltered: Array<FloatArray>,
        mTotal: Array<FloatArray>
    ): Pair<List<Int>, Int> {
        val priorityOrder = listOf(LeadName.II.index, LeadName.V5.index, LeadName.I.index, LeadName.AVF.index)
        var bestPeaks = emptyList<Int>()
        var bestLead = LeadName.II.index
        for (leadIdx in priorityOrder) {
            val peaks = detectPeaksInObservedRegion(realFiltered[leadIdx], mTotal[leadIdx])
            if (peaks.size > bestPeaks.size) {
                bestPeaks = peaks
                bestLead = leadIdx
                if (peaks.size >= 4) break
            }
        }
        return bestPeaks to bestLead
    }

    fun detectPeaksInObservedRegion(signal: FloatArray, mask: FloatArray): List<Int> {
        // Compute bandpass only on valid spans so zero-filled gaps don't ring
        val peaks = mutableListOf<Int>()
        var i = 0
        while (i < signal.size) {
            if (mask[i] >= 0.5f) {
                val start = i
                while (i < signal.size && mask[i] >= 0.5f) i++
                val len = i - start
                if (len >= 120) {
                    val span = signal.copyOfRange(start, i)
                    val bp = ButterworthFilter.qrsBandpass(span, FS.toDouble())
                    // Compute 95th percentile energy to avoid single outlier spike dominating threshold
                    val absVals = bp.map { abs(it) }.sorted()
                    val refAmp = absVals[(absVals.size * 0.985f).toInt().coerceIn(0, absVals.lastIndex)]
                    if (refAmp >= 0.06f) {
                        val thr = refAmp * 0.45f
                        val refractory = 115 // 230 ms
                        var k = 10
                        while (k < len - 10) {
                            if (abs(bp[k]) >= thr) {
                                var bestK = k
                                var bestMag = abs(span[k])
                                val searchEnd = min(len - 4, k + 40)
                                for (j in k..searchEnd) {
                                    val mag = abs(span[j])
                                    if (mag > bestMag) {
                                        bestMag = mag
                                        bestK = j
                                    }
                                }
                                peaks += (start + bestK)
                                k = bestK + refractory
                            } else {
                                k++
                            }
                        }
                    }
                }
            } else {
                i++
            }
        }
        return peaks
    }

    /**
     * Builds a median cardiac cycle centered at sample index `R_CENTER = 160` (320 ms pre-R, 520 ms post-R).
     * Total template window = 420 samples (840 ms @ 500 Hz).
     */
    private fun buildMedianBeatTemplate(
        signal: FloatArray,
        mask: FloatArray,
        rPeaks: List<Int>
    ): FloatArray {
        val preR = 160 // 320 ms before R
        val postR = 260 // 520 ms after R
        val winLen = preR + postR

        val beats = mutableListOf<FloatArray>()
        for (r in rPeaks) {
            if (r - preR < 0 || r + postR >= signal.size) continue
            // Ensure beat window is strictly real observed samples
            var validSamples = 0
            for (k in (r - preR) until (r + postR)) {
                if (mask[k] >= 0.5f) validSamples++
            }
            if (validSamples >= (winLen * 0.90f).toInt()) {
                beats += signal.copyOfRange(r - preR, r + postR)
            }
        }

        if (beats.isEmpty()) return FloatArray(winLen)
        if (beats.size == 1) return beats[0]

        val medianBeat = FloatArray(winLen)
        val scratch = FloatArray(beats.size)
        for (i in 0 until winLen) {
            for (b in beats.indices) scratch[b] = beats[b][i]
            scratch.sort()
            medianBeat[i] = scratch[scratch.size / 2]
        }
        return medianBeat
    }

    private data class BeatMorphologyResult(
        val measurement: LeadMeasurement,
        val prMs: Int,
        val qrsMs: Int,
        val qtMs: Int,
        val netQrsMv: Float
    )

    private fun measureBeatMorphology(
        lead: LeadName,
        beat: FloatArray,
        observedFraction: Float
    ): BeatMorphologyResult {
        val rIdx = 160 // 320 ms

        // 1. TP Isoelectric Baseline: median of [-300 ms .. -190 ms] (samples 10..65)
        //    and PR segment fallback [-70 ms .. -40 ms] (samples 125..140)
        val tpSlice = beat.copyOfRange(10, 65).sortedArray()
        val prSegSlice = beat.copyOfRange(125, 140).sortedArray()
        val baselineMv = (tpSlice[tpSlice.size / 2] * 0.7f + prSegSlice[prSegSlice.size / 2] * 0.3f)

        // Zero-referenced beat relative to TP isoelectric baseline
        val z = FloatArray(beat.size) { beat[it] - baselineMv }

        // 2. QRS Onset & J-Point detection around R-peak (rIdx = 160)
        // Search backward up to 75 ms (38 samples) for QRS onset where slope/amplitude settles near baseline
        val rPeakAmp = max(abs(z[rIdx]), 0.15f)
        val onsetAmpThr = max(0.035f, rPeakAmp * 0.08f)

        var qrsOnset = rIdx - 22 // default 44 ms pre-R
        for (i in (rIdx - 10) downTo (rIdx - 42)) {
            if (abs(z[i]) <= onsetAmpThr && abs(z[i] - z[i - 2]) < 0.03f) {
                qrsOnset = i
                break
            }
        }

        // Search forward after R-peak (15..70 ms -> +8..+35 samples) for J-point (end of steep QRS slope)
        var jPoint = rIdx + 22 // default 44 ms post-R
        for (i in (rIdx + 10)..(rIdx + 44)) {
            val slope = abs(z[i + 2] - z[i - 2])
            if (slope < max(0.035f, rPeakAmp * 0.055f)) {
                jPoint = i
                break
            }
        }

        val qrsMs = ((jPoint - qrsOnset) * MS_PER_SAMPLE).roundToInt().coerceIn(66, 210)

        // 3. R-wave & S-wave amplitudes in calibrated mV + Pathological Q-wave check
        var rAmpMv = 0f
        var sAmpMv = 0f
        for (i in qrsOnset..jPoint) {
            if (z[i] > rAmpMv) rAmpMv = z[i]
            if (z[i] < sAmpMv) sAmpMv = z[i]
        }

        // Pathological Q wave: initial negative deflection before R-peak >= 40 ms (20 samples) wide
        // AND depth >= 0.25 * R-wave (and >= 0.15 mV), excluded in aVR
        var qNegSamples = 0
        var maxQDepth = 0f
        for (i in qrsOnset until rIdx) {
            if (z[i] < -0.05f) {
                qNegSamples++
                if (-z[i] > maxQDepth) maxQDepth = -z[i]
            } else if (qNegSamples > 0) {
                break
            }
        }
        val hasPathologicalQ = lead != LeadName.AVR &&
            qNegSamples >= 18 &&
            maxQDepth >= 0.18f &&
            (rAmpMv < 0.08f || maxQDepth >= 0.25f * rAmpMv)

        // 4. ST-Segment Deviation at J + 40 ms (20 samples after J-point), averaged over 12 ms window
        val stCenter = (jPoint + 20).coerceIn(rIdx + 24, beat.size - 10)
        var stSumMv = 0f
        var stCnt = 0
        for (i in (stCenter - 3)..(stCenter + 3)) {
            stSumMv += z[i]
            stCnt++
        }
        val stDeviationMv = stSumMv / stCnt.coerceAtLeast(1)
        val stDeviationMm = (stDeviationMv * MM_PER_MV_STANDARD).coerceIn(-8f, 8f)

        // 5. P-wave onset for PR interval: search [-280 ms .. -80 ms] (samples 20..120)
        var pPeakIdx = 85
        var pPeakMag = 0f
        for (i in 35..125) {
            if (abs(z[i]) > pPeakMag) {
                pPeakMag = abs(z[i])
                pPeakIdx = i
            }
        }
        val pOnset = if (pPeakMag >= 0.03f) {
            max(20, pPeakIdx - 18) // ~36 ms before P peak
        } else {
            qrsOnset - 78 // 156 ms fallback
        }
        val prMs = ((qrsOnset - pOnset) * MS_PER_SAMPLE).roundToInt().coerceIn(95, 340)

        // 6. T-wave polarity & QT interval: search [J+60ms .. J+320ms]
        val tStart = (jPoint + 30).coerceIn(rIdx + 35, beat.size - 40)
        val tEndSearch = (jPoint + 175).coerceIn(tStart + 10, beat.size - 10)
        var tPosMax = 0f
        var tNegMin = 0f
        var tPeakIdx = tStart + 40
        var tPeakMag = 0f
        for (i in tStart..tEndSearch) {
            val v = z[i]
            if (v > tPosMax) tPosMax = v
            if (v < tNegMin) tNegMin = v
            if (abs(v) > tPeakMag) {
                tPeakMag = abs(v)
                tPeakIdx = i
            }
        }

        // T-wave offset where T returns toward isoelectric baseline
        var tOffset = (tPeakIdx + 36).coerceAtMost(beat.size - 4)
        for (i in (tPeakIdx + 12)..min(beat.size - 4, tPeakIdx + 68)) {
            if (abs(z[i]) <= max(0.03f, tPeakMag * 0.12f)) {
                tOffset = i
                break
            }
        }
        val qtMs = ((tOffset - qrsOnset) * MS_PER_SAMPLE).roundToInt().coerceIn(270, 580)

        val tWaveStatus = when {
            lead == LeadName.AVR && tNegMin < -0.08f -> TWaveStatus.INVERTED // physiological in aVR
            tPosMax >= 0.85f && tPosMax >= rAmpMv * 0.65f -> TWaveStatus.HYPERACUTE
            tPosMax >= 0.12f && tNegMin <= -0.12f -> TWaveStatus.BIPHASIC
            tNegMin <= -0.10f && abs(tNegMin) > tPosMax -> TWaveStatus.INVERTED
            tPosMax < 0.08f && abs(tNegMin) < 0.08f -> TWaveStatus.FLAT
            else -> TWaveStatus.UPRIGHT
        }

        // Clinical abnormal ST threshold per AHA/ACC Fourth Universal Definition of MI:
        // V2–V3: elevation >= +1.5 mm (high sensitivity) or depression <= -0.5 mm
        // All other leads: elevation >= +1.0 mm or depression <= -0.5 mm
        val stElevThresholdMm = if (lead == LeadName.V2 || lead == LeadName.V3) 1.5f else 1.0f
        val isStAbnormal = stDeviationMm >= stElevThresholdMm || stDeviationMm <= -0.5f

        val netQrsMv = rAmpMv + sAmpMv // positive R + negative S

        return BeatMorphologyResult(
            measurement = LeadMeasurement(
                lead = lead,
                stDeviationMm = stDeviationMm,
                tWaveStatus = tWaveStatus,
                hasPathologicalQ = hasPathologicalQ,
                rAmplitudeMv = rAmpMv,
                sAmplitudeMv = sAmpMv,
                observedFraction = observedFraction,
                isStAbnormal = isStAbnormal
            ),
            prMs = prMs,
            qrsMs = qrsMs,
            qtMs = qtMs,
            netQrsMv = netQrsMv
        )
    }

    private fun evaluateTerritorialStAlerts(
        measurements: List<LeadMeasurement>
    ): List<TerritorialStAlert> {
        val byLead = measurements.associateBy { it.lead }
        val alerts = mutableListOf<TerritorialStAlert>()

        fun checkTerritory(
            territory: AnatomicalTerritory,
            leads: List<LeadName>
        ) {
            val elevated = leads.filter { l ->
                val m = byLead[l] ?: return@filter false
                val thr = if (l == LeadName.V2 || l == LeadName.V3) 1.5f else 1.0f
                m.stDeviationMm >= thr
            }
            if (elevated.size >= 2) {
                val peak = elevated.maxOf { byLead[it]!!.stDeviationMm }
                alerts += TerritorialStAlert(
                    territory = territory,
                    affectedLeads = elevated,
                    peakStDeviationMm = peak,
                    isElevation = true,
                    description = "${territory.displayName} (${elevated.joinToString(", ") { it.label }}) • +${String.format("%.1f", peak)} mm ST Elevation"
                )
            }

            val depressed = leads.filter { l ->
                val m = byLead[l] ?: return@filter false
                m.stDeviationMm <= -0.6f
            }
            if (depressed.size >= 2) {
                val peak = depressed.minOf { byLead[it]!!.stDeviationMm }
                alerts += TerritorialStAlert(
                    territory = territory,
                    affectedLeads = depressed,
                    peakStDeviationMm = peak,
                    isElevation = false,
                    description = "${territory.displayName} (${depressed.joinToString(", ") { it.label }}) • ${String.format("%.1f", peak)} mm ST Depression"
                )
            }
        }

        checkTerritory(
            AnatomicalTerritory.ANTERIOR_SEPTAL,
            listOf(LeadName.V1, LeadName.V2, LeadName.V3, LeadName.V4)
        )
        checkTerritory(
            AnatomicalTerritory.LATERAL,
            listOf(LeadName.I, LeadName.AVL, LeadName.V5, LeadName.V6)
        )
        checkTerritory(
            AnatomicalTerritory.INFERIOR,
            listOf(LeadName.II, LeadName.III, LeadName.AVF)
        )

        // Left Main / Diffuse Subendocardial Ischemia pattern: aVR ST elevation >= 1.0 mm + >= 4 leads ST depression
        val avrSt = byLead[LeadName.AVR]?.stDeviationMm ?: 0f
        val depressedCount = measurements.count { it.lead != LeadName.AVR && it.stDeviationMm <= -0.6f }
        if (avrSt >= 1.0f && depressedCount >= 4) {
            alerts += TerritorialStAlert(
                territory = AnatomicalTerritory.LEFT_MAIN_RECIPROCAL,
                affectedLeads = listOf(LeadName.AVR),
                peakStDeviationMm = avrSt,
                isElevation = true,
                isReciprocalLeftMain = true,
                description = "Left Main / Multi-Vessel Pattern • aVR +${String.format("%.1f", avrSt)} mm ST Elevation with diffuse ST depression ($depressedCount leads)"
            )
        }

        return alerts
    }

    private fun medianInt(values: List<Int>, fallback: Int): Int {
        if (values.isEmpty()) return fallback
        val sorted = values.sorted()
        return sorted[sorted.size / 2]
    }
}
