package com.example.ml

import com.example.dsp.RealSignalTiler

/**
 * Stage 4 Sequential LiteRT CompiledModel Runner for `impute_ecg_int8.tflite`:
 * - Inputs: `x_real` Float32 `[1, 12, 5000]` + binary observation `mask` Float32 `[1, 12, 5000]`
 * - Output: Reconstructed 10-second 12-lead ECG Float32 `[1, 12, 5000]`
 * - Strictly closes all TensorBuffers and calls `model.close()` immediately after execution.
 */
class ImputeEcgRunner(private val modelPackManager: ModelPackManager) {

    companion object {
        private const val LEADS = 12
        private const val SAMPLES = 5000
        private const val TOTAL = LEADS * SAMPLES
    }

    data class ImputeOutput(
        val xImputed: Array<FloatArray>,
        val acceleratorUsed: String
    )

    fun runSequentialImpute(
        xReal: Array<FloatArray>,
        mTotal: Array<FloatArray>,
        referenceRrSamples: Int,
        useRealModel: Boolean
    ): ImputeOutput {
        if (!useRealModel) {
            // Preview Mode: realistic phase-aligned reconstruction across unmeasured 5s windows
            // so TruthAnchoredImputationShield executes clamping, seam blending, Einthoven lock & sync gate.
            val tiled = RealSignalTiler.buildRealTiledTensor(xReal, mTotal, referenceRrSamples)
            return ImputeOutput(
                xImputed = tiled,
                acceleratorUsed = "Preview DSP (CPU)"
            )
        }

        val loaded = modelPackManager.loadCompiledModel(ModelPackManager.FILE_IMPUTE)
        val model = loaded.model
        val inputBuffers = model.createInputBuffers()
        val outputBuffers = model.createOutputBuffers()

        try {
            val flatReal = flatten12x5000(xReal)
            val flatMask = flatten12x5000(mTotal)

            inputBuffers[0].writeFloat(flatReal)
            if (inputBuffers.size > 1) {
                inputBuffers[1].writeFloat(flatMask)
            }

            model.run(inputBuffers, outputBuffers)
            val rawOut = outputBuffers[0].readFloat()

            return ImputeOutput(
                xImputed = unflatten12x5000(rawOut),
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

    private fun unflatten12x5000(src: FloatArray): Array<FloatArray> {
        return Array(LEADS) { lead ->
            val off = lead * SAMPLES
            FloatArray(SAMPLES) { t ->
                val v = if (off + t < src.size) src[off + t] else 0f
                if (v.isFinite()) v else 0f
            }
        }
    }
}
