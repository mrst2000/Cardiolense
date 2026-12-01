package com.example.ml

import com.example.data.model.AnatomicalTerritory
import com.example.data.model.AxisClassification
import com.example.data.model.ClinicalIntervals
import com.example.data.model.RhythmRegularity
import com.example.data.model.TWaveStatus
import kotlin.math.exp

/**
 * Stage 5 Sequential LiteRT CompiledModel Runner for `ecgfounder_12lead_int8.tflite`:
 * - Input: Float32 `[1, 12, 5000]` (500 Hz x 10s, 0.5-50 Hz bandpass + z-score normalized)
 * - Output: Float32 `[1, 150]` sigmoid probabilities across 150 cardiac diagnoses.
 * - Executes Pass A (`X_anchored`) and Pass B (`X_real_tiled`) back-to-back inside one single
 *   model lifecycle, then IMMEDIATELY closes buffers and calls `model.close()`.
 */
class EcgFounderRunner(private val modelPackManager: ModelPackManager) {

    companion object {
        private const val LEADS = 12
        private const val SAMPLES = 5000
        private const val TOTAL = LEADS * SAMPLES
        private const val NUM_CLASSES = 150
    }

    data class DualPassProbabilities(
        val pImputed: FloatArray,    // Pass A (Truth-Anchored 10s reconstructed ECG)
        val pRealTiled: FloatArray,  // Pass B (100% real-data tiled ECG)
        val acceleratorUsed: String
    )

    fun runDualPass(
        anchoredPreprocessed: Array<FloatArray>,
        realTiledPreprocessed: Array<FloatArray>,
        intervals: ClinicalIntervals,
        labels: List<String>,
        useRealModel: Boolean
    ): DualPassProbabilities {
        if (!useRealModel) {
            return simulateFeatureDrivenDualPass(intervals, labels)
        }

        val loaded = modelPackManager.loadCompiledModel(ModelPackManager.FILE_FOUNDER)
        val model = loaded.model
        val inputBuffers = model.createInputBuffers()
        val outputBuffers = model.createOutputBuffers()

        try {
            // Pass A: Truth-Anchored Imputed 12-Lead Tensor
            inputBuffers[0].writeFloat(flatten12x5000(anchoredPreprocessed))
            model.run(inputBuffers, outputBuffers)
            val passA = normalizeToProbabilities(outputBuffers[0].readFloat())

            // Pass B: 100% Real-Data Tiled 12-Lead Tensor
            inputBuffers[0].writeFloat(flatten12x5000(realTiledPreprocessed))
            model.run(inputBuffers, outputBuffers)
            val passB = normalizeToProbabilities(outputBuffers[0].readFloat())

            return DualPassProbabilities(
                pImputed = passA,
                pRealTiled = passB,
                acceleratorUsed = loaded.acceleratorName
            )
        } finally {
            inputBuffers.forEach { runCatching { it.close() } }
            outputBuffers.forEach { runCatching { it.close() } }
            runCatching { model.close() }
        }
    }

    private fun flatten12x5000(src: Array<FloatArray>): FloatArray {
        val dst = FloatArray(TOTAL)
        for (lead in 0 until LEADS) {
            System.arraycopy(src[lead], 0, dst, lead * SAMPLES, SAMPLES)
        }
        return dst
    }

    /**
     * Handles both sigmoid-activated [0, 1] outputs and raw logits gracefully.
     */
    private fun normalizeToProbabilities(raw: FloatArray): FloatArray {
        val needsSigmoid = raw.any { it < -0.001f || it > 1.001f }
        val count = maxOf(NUM_CLASSES, raw.size)
        return FloatArray(count) { i ->
            if (i >= raw.size) {
                0f
            } else {
                val v = if (raw[i].isFinite()) raw[i] else 0f
                if (needsSigmoid) {
                    (1.0 / (1.0 + exp(-v.toDouble().coerceIn(-20.0, 20.0)))).toFloat()
                } else {
                    v.coerceIn(0f, 1f)
                }
            }
        }
    }

    /**
     * Preview Mode deterministic projection from Stage 3 calibrated DSP measurements into
     * 150-class Pass A & Pass B probabilities so all 150 patterns, dual-pass comparisons,
     * and asymmetric safety fusion behave authentically in emulator preview without downloaded weights.
     */
    private fun simulateFeatureDrivenDualPass(
        intervals: ClinicalIntervals,
        labels: List<String>
    ): DualPassProbabilities {
        val n = maxOf(NUM_CLASSES, labels.size)
        val pImp = FloatArray(n) { 0.02f }
        val pReal = FloatArray(n) { 0.02f }

        fun setScore(keyword: String, realScore: Float, impScore: Float) {
            labels.forEachIndexed { idx, label ->
                if (label.lowercase().contains(keyword.lowercase())) {
                    pReal[idx] = maxOf(pReal[idx], realScore.coerceIn(0.01f, 0.98f))
                    pImp[idx] = maxOf(pImp[idx], impScore.coerceIn(0.01f, 0.98f))
                }
            }
        }

        val stAlerts = intervals.territorialStAlerts
        val hasAnteriorElev = stAlerts.any { it.territory == AnatomicalTerritory.ANTERIOR_SEPTAL && it.isElevation }
        val hasInferiorElev = stAlerts.any { it.territory == AnatomicalTerritory.INFERIOR && it.isElevation }
        val hasLateralElev = stAlerts.any { it.territory == AnatomicalTerritory.LATERAL && it.isElevation }
        val hasAnyDep = stAlerts.any { !it.isElevation }
        val hasHyperacuteT = intervals.leadMeasurements.any { it.tWaveStatus == TWaveStatus.HYPERACUTE }

        if (hasAnteriorElev) {
            setScore("st-elevation myocardial infarction", 0.91f, 0.89f)
            setScore("acute anterior myocardial infarction", 0.88f, 0.86f)
            setScore("acute anteroseptal myocardial infarction", 0.84f, 0.82f)
            setScore("occlusion myocardial infarction", 0.86f, 0.85f)
            setScore("st-segment elevation", 0.93f, 0.90f)
            setScore("acute myocardial ischemia", 0.82f, 0.80f)
            if (hasHyperacuteT) setScore("hyperacute t waves", 0.64f, 0.61f)
            // Demonstrate an imputed-only subtle lateral extension warning for educational transparency
            setScore("acute anterolateral myocardial infarction", 0.19f, 0.36f)
        }
        if (hasInferiorElev) {
            setScore("st-elevation myocardial infarction", 0.89f, 0.87f)
            setScore("acute inferior myocardial infarction", 0.88f, 0.85f)
            setScore("st-segment elevation", 0.90f, 0.88f)
        }
        if (hasLateralElev) {
            setScore("acute lateral myocardial infarction", 0.84f, 0.82f)
            setScore("st-segment elevation", 0.87f, 0.85f)
        }
        if (hasAnyDep) {
            setScore("st-segment depression", 0.72f, 0.69f)
            setScore("subendocardial injury", 0.58f, 0.54f)
        }

        // Rhythm classification from measured HR & RR regularity
        when {
            intervals.rrRegularity == RhythmRegularity.IRREGULARLY_IRREGULAR -> {
                setScore("atrial fibrillation", 0.82f, 0.86f)
            }
            intervals.heartRateBpm < 60 -> {
                setScore("sinus bradycardia", 0.86f, 0.88f)
            }
            intervals.heartRateBpm > 100 -> {
                setScore("sinus tachycardia", 0.85f, 0.87f)
            }
            else -> {
                setScore("normal sinus rhythm", 0.92f, 0.94f)
            }
        }

        // Conduction, Axis & Hypertrophy
        if (intervals.prMs > 200) setScore("first-degree av block", 0.76f, 0.78f)
        if (intervals.qrsMs >= 120) setScore("intraventricular conduction delay", 0.68f, 0.70f)
        if (intervals.qtcFridericiaMs >= 460) setScore("prolonged qt", 0.74f, 0.72f)
        if (intervals.axisClassification == AxisClassification.LEFT_AXIS_DEVIATION) {
            setScore("left axis deviation", 0.79f, 0.77f)
        } else if (intervals.axisClassification == AxisClassification.RIGHT_AXIS_DEVIATION) {
            setScore("right axis deviation", 0.79f, 0.77f)
        }
        if (intervals.sokolowLyonMv >= 3.5f || intervals.cornellIndexMv >= 2.4f) {
            setScore("left ventricular hypertrophy", 0.77f, 0.74f)
        }

        val noAbnormality = stAlerts.isEmpty() &&
            intervals.heartRateBpm in 60..100 &&
            intervals.prMs in 120..200 &&
            intervals.qrsMs < 120 &&
            intervals.qtcFridericiaMs < 460
        if (noAbnormality) {
            setScore("normal 12-lead ecg", 0.91f, 0.93f)
        }

        return DualPassProbabilities(
            pImputed = pImp,
            pRealTiled = pReal,
            acceleratorUsed = "Preview DSP (CPU)"
        )
    }
}
