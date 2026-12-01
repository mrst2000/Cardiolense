package com.example.dsp

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/**
 * Pure Kotlin Stage 3 Real-Signal Tiler:
 * Constructs `X_real_tiled[12][5000]` using 100% REAL recorded paper data (zero imputed samples).
 * For each lead, locates clean R-peaks inside its real observed window and tiles full cardiac cycles
 * phase-aligned across all 10 seconds (5000 samples @ 500 Hz) with smooth raised-cosine seams.
 */
object RealSignalTiler {

    private const val SAMPLES = 5000
    private const val BLEND_SAMPLES = 16 // 32 ms raised-cosine seam blend

    fun buildRealTiledTensor(
        xReal: Array<FloatArray>,
        mTotal: Array<FloatArray>,
        referenceRrSamples: Int
    ): Array<FloatArray> {
        val defaultRr = referenceRrSamples.coerceIn(150, 900) // 33–200 bpm

        return Array(12) { lead ->
            val signal = xReal[lead]
            val mask = mTotal[lead]
            tileSingleLead(signal, mask, defaultRr)
        }
    }

    private fun tileSingleLead(
        signal: FloatArray,
        mask: FloatArray,
        defaultRr: Int
    ): FloatArray {
        // Find largest contiguous observed segment
        var bestStart = -1
        var bestLen = 0
        var curStart = -1
        var curLen = 0

        for (i in signal.indices) {
            if (mask[i] >= 0.5f) {
                if (curStart == -1) curStart = i
                curLen++
                if (curLen > bestLen) {
                    bestLen = curLen
                    bestStart = curStart
                }
            } else {
                curStart = -1
                curLen = 0
            }
        }

        if (bestStart < 0 || bestLen < 100) {
            return signal.copyOf()
        }

        // If almost the entire 10s is already real (e.g. Lead II rhythm strip), return clean copy
        if (bestLen >= SAMPLES - 80) {
            return signal.copyOf()
        }

        val segment = signal.copyOfRange(bestStart, bestStart + bestLen)
        val localRPeaks = detectLocalPeaks(segment)

        // Choose clean cycle boundaries anchored ~35% of RR before R-peak (TP isoelectric segment)
        val (cycleStart, cycleEnd) = if (localRPeaks.size >= 2) {
            val firstR = localRPeaks.first()
            val lastR = localRPeaks.last()
            val avgRr = ((lastR - firstR) / (localRPeaks.size - 1)).coerceIn(150, 900)
            val preOffset = (avgRr * 0.35f).toInt()
            val s = max(0, firstR - preOffset)
            val e = min(segment.size, lastR - preOffset)
            if (e - s >= 120) s to e else 0 to segment.size
        } else {
            val len = min(segment.size, defaultRr * max(1, segment.size / defaultRr))
            0 to max(100, len)
        }

        val cycleLen = (cycleEnd - cycleStart).coerceAtLeast(100)
        val out = FloatArray(SAMPLES)

        // Anchor the original real window directly in place first
        for (i in 0 until bestLen) {
            out[bestStart + i] = segment[i]
        }

        // Tile backward from bestStart to 0
        var writePos = bestStart
        while (writePos > 0) {
            val copyLen = min(cycleLen, writePos)
            val dstStart = writePos - copyLen
            val srcStart = cycleEnd - copyLen
            for (k in 0 until copyLen) {
                out[dstStart + k] = segment[srcStart + k]
            }
            blendSeam(out, seamIndex = writePos)
            writePos -= copyLen
        }

        // Tile forward from bestStart + bestLen to SAMPLES
        writePos = bestStart + bestLen
        while (writePos < SAMPLES) {
            val copyLen = min(cycleLen, SAMPLES - writePos)
            for (k in 0 until copyLen) {
                out[writePos + k] = segment[cycleStart + k]
            }
            blendSeam(out, seamIndex = writePos)
            writePos += copyLen
        }

        return out
    }

    private fun blendSeam(arr: FloatArray, seamIndex: Int) {
        if (seamIndex <= 1 || seamIndex >= arr.size - 1) return
        val leftVal = arr[seamIndex - 1]
        val rightVal = arr[seamIndex]
        val delta = leftVal - rightVal
        val half = min(BLEND_SAMPLES, arr.size - seamIndex)
        for (k in 0 until half) {
            val weight = 0.5f * (1f + cos(PI * k / half).toFloat())
            arr[seamIndex + k] += delta * weight
        }
    }

    private fun detectLocalPeaks(segment: FloatArray): List<Int> {
        val bp = ButterworthFilter.qrsBandpass(segment)
        var maxAbs = 0f
        for (v in bp) {
            val a = kotlin.math.abs(v)
            if (a > maxAbs) maxAbs = a
        }
        if (maxAbs < 0.05f) return emptyList()

        val threshold = maxAbs * 0.48f
        val refractory = 120 // 240 ms @ 500 Hz
        val peaks = mutableListOf<Int>()
        var i = 5
        while (i < bp.size - 5) {
            if (kotlin.math.abs(bp[i]) >= threshold) {
                var bestIdx = i
                var bestVal = kotlin.math.abs(bp[i])
                val endSearch = min(bp.size - 2, i + 45)
                for (j in i..endSearch) {
                    val v = kotlin.math.abs(bp[j])
                    if (v > bestVal) {
                        bestVal = v
                        bestIdx = j
                    }
                }
                peaks += bestIdx
                i = bestIdx + refractory
            } else {
                i++
            }
        }
        return peaks
    }
}
