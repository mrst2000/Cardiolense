package com.example.dsp

import kotlin.math.PI
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Pure Kotlin double-precision 2nd-order Butterworth IIR filters with zero-phase forward-backward
 * (filtfilt) execution to eliminate phase distortion on J-points, QRS complexes, and ST segments.
 */
object ButterworthFilter {

    private data class BiquadCoeffs(
        val b0: Double,
        val b1: Double,
        val b2: Double,
        val a1: Double,
        val a2: Double
    )

    private fun designHighPass2ndOrder(cutoffHz: Double, sampleRateHz: Double): BiquadCoeffs {
        val k = tan(PI * cutoffHz / sampleRateHz)
        val k2 = k * k
        val norm = 1.0 / (1.0 + sqrt(2.0) * k + k2)
        val b0 = 1.0 * norm
        val b1 = -2.0 * norm
        val b2 = 1.0 * norm
        val a1 = 2.0 * (k2 - 1.0) * norm
        val a2 = (1.0 - sqrt(2.0) * k + k2) * norm
        return BiquadCoeffs(b0, b1, b2, a1, a2)
    }

    private fun designLowPass2ndOrder(cutoffHz: Double, sampleRateHz: Double): BiquadCoeffs {
        val k = tan(PI * cutoffHz / sampleRateHz)
        val k2 = k * k
        val norm = 1.0 / (1.0 + sqrt(2.0) * k + k2)
        val b0 = k2 * norm
        val b1 = 2.0 * k2 * norm
        val b2 = k2 * norm
        val a1 = 2.0 * (k2 - 1.0) * norm
        val a2 = (1.0 - sqrt(2.0) * k + k2) * norm
        return BiquadCoeffs(b0, b1, b2, a1, a2)
    }

    private fun applyBiquadForward(input: DoubleArray, c: BiquadCoeffs): DoubleArray {
        val out = DoubleArray(input.size)
        var x1 = input.firstOrNull() ?: 0.0
        var x2 = x1
        var y1 = 0.0
        var y2 = 0.0
        for (i in input.indices) {
            val x0 = input[i]
            val y0 = c.b0 * x0 + c.b1 * x1 + c.b2 * x2 - c.a1 * y1 - c.a2 * y2
            out[i] = y0
            x2 = x1
            x1 = x0
            y2 = y1
            y1 = y0
        }
        return out
    }

    private fun filtfilt(signal: DoubleArray, coeffs: BiquadCoeffs): DoubleArray {
        val n = signal.size
        if (n < 16) return signal.copyOf()

        // Reflect-pad edges to suppress startup transients
        val pad = minOf(150, n - 1)
        val padded = DoubleArray(n + 2 * pad)
        val first = signal[0]
        val last = signal[n - 1]
        for (i in 0 until pad) {
            padded[i] = 2.0 * first - signal[pad - i]
        }
        System.arraycopy(signal, 0, padded, pad, n)
        for (i in 0 until pad) {
            padded[pad + n + i] = 2.0 * last - signal[n - 2 - i]
        }

        // Forward pass
        val fwd = applyBiquadForward(padded, coeffs)

        // Reverse pass
        val revIn = DoubleArray(fwd.size) { fwd[fwd.size - 1 - it] }
        val revOut = applyBiquadForward(revIn, coeffs)

        return DoubleArray(n) { i ->
            val v = revOut[revOut.size - 1 - (pad + i)]
            if (v.isFinite()) v else signal[i]
        }
    }

    /**
     * Diagnostic 0.05 Hz zero-phase high-pass filter for Stage 3 ST-segment & interval engine.
     * Removes baseline wander while strictly preserving true J-point & ST-segment elevation/depression.
     */
    fun diagnosticHighPass005Hz(signal: FloatArray, sampleRateHz: Double = 500.0): FloatArray {
        if (signal.size < 16) return signal.copyOf()
        val dc = signal.average()
        val dbl = DoubleArray(signal.size) { (signal[it] - dc) }
        val hp = designHighPass2ndOrder(0.05, sampleRateHz)
        val filtered = filtfilt(dbl, hp)
        return FloatArray(signal.size) { filtered[it].toFloat() }
    }

    /**
     * ECGFounder exact preprocessing: 0.5–50 Hz 2nd-order Butterworth bandpass + z-score normalization
     * applied independently to each of the 12 leads (12 x 5000 @ 500 Hz).
     */
    fun preprocessForEcgFounder(
        leads12x5000: Array<FloatArray>,
        sampleRateHz: Double = 500.0
    ): Array<FloatArray> {
        val hp = designHighPass2ndOrder(0.5, sampleRateHz)
        val lp = designLowPass2ndOrder(50.0, sampleRateHz)

        return Array(leads12x5000.size) { leadIdx ->
            val src = leads12x5000[leadIdx]
            val dbl = DoubleArray(src.size) { if (src[it].isFinite()) src[it].toDouble() else 0.0 }
            val highPassed = filtfilt(dbl, hp)
            val bandPassed = filtfilt(highPassed, lp)

            // Z-score normalize per lead
            var sum = 0.0
            for (v in bandPassed) sum += v
            val mean = sum / bandPassed.size.coerceAtLeast(1)

            var varSum = 0.0
            for (v in bandPassed) {
                val d = v - mean
                varSum += d * d
            }
            val std = sqrt(varSum / bandPassed.size.coerceAtLeast(1)).coerceAtLeast(1e-4)

            FloatArray(bandPassed.size) { i ->
                ((bandPassed[i] - mean) / std).toFloat().coerceIn(-12f, 12f)
            }
        }
    }

    /**
     * Gentle 5–22 Hz bandpass used internally by the R-peak detector to isolate QRS slopes.
     */
    fun qrsBandpass(signal: FloatArray, sampleRateHz: Double = 500.0): FloatArray {
        if (signal.size < 32) return signal.copyOf()
        val dbl = DoubleArray(signal.size) { if (signal[it].isFinite()) signal[it].toDouble() else 0.0 }
        val hp = designHighPass2ndOrder(5.0, sampleRateHz)
        val lp = designLowPass2ndOrder(22.0, sampleRateHz)
        val bp = filtfilt(filtfilt(dbl, hp), lp)
        return FloatArray(bp.size) { bp[it].toFloat() }
    }
}
