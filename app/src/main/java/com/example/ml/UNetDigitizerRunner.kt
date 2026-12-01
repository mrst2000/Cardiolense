package com.example.ml

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import com.example.data.model.UnetChannelMapping
import com.example.data.model.UnetMaskPreview
import com.example.dsp.ImageQualityGate
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Stage 2 Sequential LiteRT CompiledModel Runner for `open_ecg_unet_int8.tflite`:
 * - Verified Open-ECG-Digitizer 4-channel output order (`weights/unet_weights_07072025.pt`):
 *   Channel 0 = GRID, Channel 1 = TEXT, Channel 2 = SIGNAL / TRACE, Channel 3 = BACKGROUND.
 * - Aspect-ratio-preserving horizontal sliding 1024x1024 windows (~20% overlap) with median
 *   paper RGB color padding (never stretches/squashes non-square ECG sheets).
 * - Exact `inference_wrapper.py` per-tile min-max input normalization `(v - min) / (max - min + 1e-6)`.
 * - Exact `process_sparse_prob` post-processing on stitched `traceMask`, `gridMask`, and `textMask`.
 * - Optional automatic 4-channel role detection (`mapping.autoDetect == true`).
 * - Strictly closes all TensorBuffers and `CompiledModel` immediately after inference (6 GB RAM safe).
 */
class UNetDigitizerRunner(private val modelPackManager: ModelPackManager) {

    companion object {
        private const val TILE_SIZE = 1024
        private const val TILE_PIXELS = TILE_SIZE * TILE_SIZE
        private const val TILE_OVERLAP_FRACTION = 0.20f
        private const val PREVIEW_MAX_WIDTH = 480
    }

    data class DigitizerMaps(
        val traceMask: FloatArray, // width * height (post process_sparse_prob)
        val gridMask: FloatArray,  // width * height (post process_sparse_prob)
        val textMask: FloatArray,  // width * height (post process_sparse_prob)
        val width: Int,
        val height: Int,
        val acceleratorUsed: String,
        val maskPreview: UnetMaskPreview
    )

    fun runSequentialUnet(
        landscapeBitmap: Bitmap,
        channelMapping: UnetChannelMapping,
        useRealModel: Boolean
    ): DigitizerMaps {
        val (targetW, targetH) = ImageQualityGate.computeAspectPreservingDimensions(
            width = landscapeBitmap.width,
            height = landscapeBitmap.height,
            maxHeight = TILE_SIZE,
            maxWidth = 2400
        )

        val scaledBitmap = if (landscapeBitmap.width == targetW && landscapeBitmap.height == targetH) {
            landscapeBitmap
        } else {
            Bitmap.createScaledBitmap(landscapeBitmap, targetW, targetH, true)
        }

        try {
            if (!useRealModel) {
                return extractPreviewProbabilityMaps(scaledBitmap, targetW, targetH)
            }

            val paperPadColor = ImageQualityGate.estimateMedianPaperColor(scaledBitmap)
            val windowStarts = computeHorizontalWindowStarts(targetW)
            val totalPixels = targetW * targetH

            // Accumulate all 4 channels cleanly with horizontal feather weights so exact
            // aspect-ratio targetW x targetH stitching has zero tile seam steps.
            val chAccum = Array(4) { FloatArray(totalPixels) }
            val weightAccum = FloatArray(totalPixels)

            val loaded = modelPackManager.loadCompiledModel(ModelPackManager.FILE_UNET)
            val model = loaded.model
            val inputBuffers = model.createInputBuffers()
            val outputBuffers = model.createOutputBuffers()
            val tileBitmap = Bitmap.createBitmap(TILE_SIZE, TILE_SIZE, Bitmap.Config.ARGB_8888)
            val tileCanvas = Canvas(tileBitmap)
            val tilePaint = Paint(Paint.FILTER_BITMAP_FLAG)
            val inputTensor = FloatArray(3 * TILE_PIXELS)

            try {
                for ((winIdx, startX) in windowStarts.withIndex()) {
                    // Fill 1024x1024 tile with median paper color (never black zeros!)
                    tileCanvas.drawColor(paperPadColor)

                    val copyW = min(TILE_SIZE, targetW - startX).coerceAtLeast(1)
                    val copyH = min(TILE_SIZE, targetH).coerceAtLeast(1)
                    val srcRect = android.graphics.Rect(startX, 0, startX + copyW, copyH)
                    val dstRect = android.graphics.Rect(0, 0, copyW, copyH)
                    tileCanvas.drawBitmap(scaledBitmap, srcRect, dstRect, tilePaint)

                    // Exact inference_wrapper.py L172: RGB/255f + per-tile min-max normalization
                    bitmapToMinMaxChwTensor(tileBitmap, inputTensor)
                    inputBuffers[0].writeFloat(inputTensor)
                    model.run(inputBuffers, outputBuffers)
                    val rawOut = outputBuffers[0].readFloat()

                    val hasLeftOverlap = winIdx > 0
                    val hasRightOverlap = winIdx < windowStarts.lastIndex
                    val featherPx = (TILE_SIZE * TILE_OVERLAP_FRACTION).roundToInt().coerceAtLeast(1)

                    accumulateTileIntoStitched(
                        rawOut = rawOut,
                        startX = startX,
                        copyW = copyW,
                        copyH = copyH,
                        targetW = targetW,
                        hasLeftOverlap = hasLeftOverlap,
                        hasRightOverlap = hasRightOverlap,
                        featherPx = featherPx,
                        chAccum = chAccum,
                        weightAccum = weightAccum
                    )
                }
            } finally {
                // CRITICAL MEMORY RULE: immediately free buffers, tile bitmap, and close CompiledModel
                inputBuffers.forEach { runCatching { it.close() } }
                outputBuffers.forEach { runCatching { it.close() } }
                runCatching { model.close() }
                tileBitmap.recycle()
            }

            // Normalize stitched channels by accumulated feather weights
            for (i in 0 until totalPixels) {
                val invW = 1f / weightAccum[i].coerceAtLeast(1e-6f)
                for (c in 0 until 4) {
                    chAccum[c][i] = (chAccum[c][i] * invW).coerceIn(0f, 1f)
                }
            }

            // Resolve channel roles: verified (2:Trace, 0:Grid, 1:Text, 3:Bg) or Auto-Detect
            val resolvedMapping = if (channelMapping.autoDetect) {
                autoDetectChannelRoles(chAccum, targetW, targetH)
            } else {
                channelMapping
            }

            val traceMask = chAccum[resolvedMapping.traceChannel.coerceIn(0, 3)].copyOf()
            val gridMask = chAccum[resolvedMapping.gridChannel.coerceIn(0, 3)].copyOf()
            val textMask = chAccum[resolvedMapping.textChannel.coerceIn(0, 3)].copyOf()

            // Exact Open-ECG-Digitizer `process_sparse_prob` (inference_wrapper.py L303-320)
            applyProcessSparseProb(traceMask)
            applyProcessSparseProb(gridMask)
            applyProcessSparseProb(textMask)

            val preview = buildMaskPreview(traceMask, gridMask, targetW, targetH)

            return DigitizerMaps(
                traceMask = traceMask,
                gridMask = gridMask,
                textMask = textMask,
                width = targetW,
                height = targetH,
                acceleratorUsed = loaded.acceleratorName,
                maskPreview = preview
            )
        } finally {
            if (scaledBitmap !== landscapeBitmap) {
                scaledBitmap.recycle()
            }
        }
    }

    private fun computeHorizontalWindowStarts(targetW: Int): List<Int> {
        if (targetW <= TILE_SIZE) return listOf(0)
        val step = (TILE_SIZE * (1f - TILE_OVERLAP_FRACTION)).roundToInt().coerceAtLeast(256)
        val starts = mutableListOf<Int>()
        var x = 0
        while (x + TILE_SIZE < targetW) {
            starts += x
            x += step
        }
        val lastStart = (targetW - TILE_SIZE).coerceAtLeast(0)
        if (starts.isEmpty() || starts.last() != lastStart) {
            starts += lastStart
        }
        return starts
    }

    /**
     * Exact `inference_wrapper.py` L172 preprocessing:
     * RGB pixels -> float `[0, 1]` -> per-tile min-max normalization `(v - minVal) / (maxVal - minVal + 1e-6f)`.
     */
    private fun bitmapToMinMaxChwTensor(bitmap: Bitmap, dst: FloatArray) {
        val pixels = IntArray(TILE_PIXELS)
        bitmap.getPixels(pixels, 0, TILE_SIZE, 0, 0, TILE_SIZE, TILE_SIZE)
        val planeG = TILE_PIXELS
        val planeB = 2 * TILE_PIXELS
        val inv255 = 1f / 255f

        var minVal = Float.POSITIVE_INFINITY
        var maxVal = Float.NEGATIVE_INFINITY

        for (i in 0 until TILE_PIXELS) {
            val c = pixels[i]
            val r = ((c shr 16) and 0xFF) * inv255
            val g = ((c shr 8) and 0xFF) * inv255
            val b = (c and 0xFF) * inv255
            dst[i] = r
            dst[planeG + i] = g
            dst[planeB + i] = b
            if (r < minVal) minVal = r
            if (g < minVal) minVal = g
            if (b < minVal) minVal = b
            if (r > maxVal) maxVal = r
            if (g > maxVal) maxVal = g
            if (b > maxVal) maxVal = b
        }

        val invSpan = 1f / ((maxVal - minVal) + 1e-6f)
        for (i in dst.indices) {
            dst[i] = ((dst[i] - minVal) * invSpan).coerceIn(0f, 1f)
        }
    }

    private fun accumulateTileIntoStitched(
        rawOut: FloatArray,
        startX: Int,
        copyW: Int,
        copyH: Int,
        targetW: Int,
        hasLeftOverlap: Boolean,
        hasRightOverlap: Boolean,
        featherPx: Int,
        chAccum: Array<FloatArray>,
        weightAccum: FloatArray
    ) {
        if (rawOut.size < 4 * TILE_PIXELS) return

        // Precompute 1D horizontal linear feather weights for this window
        val colWeights = FloatArray(copyW) { lx ->
            var w = 1f
            if (hasLeftOverlap && lx < featherPx) {
                w = min(w, (lx + 1f) / (featherPx + 1f))
            }
            if (hasRightOverlap && lx >= copyW - featherPx) {
                val distFromRight = (copyW - 1 - lx).coerceAtLeast(0)
                w = min(w, (distFromRight + 1f) / (featherPx + 1f))
            }
            w.coerceAtLeast(0.02f)
        }

        val chOff0 = 0
        val chOff1 = TILE_PIXELS
        val chOff2 = 2 * TILE_PIXELS
        val chOff3 = 3 * TILE_PIXELS

        for (y in 0 until copyH) {
            val srcRow = y * TILE_SIZE
            val dstRow = y * targetW + startX
            for (lx in 0 until copyW) {
                val w = colWeights[lx]
                val sIdx = srcRow + lx
                val dIdx = dstRow + lx
                chAccum[0][dIdx] += rawOut[chOff0 + sIdx].coerceIn(0f, 1f) * w
                chAccum[1][dIdx] += rawOut[chOff1 + sIdx].coerceIn(0f, 1f) * w
                chAccum[2][dIdx] += rawOut[chOff2 + sIdx].coerceIn(0f, 1f) * w
                chAccum[3][dIdx] += rawOut[chOff3 + sIdx].coerceIn(0f, 1f) * w
                weightAccum[dIdx] += w
            }
        }
    }

    /**
     * Exact Open-ECG-Digitizer `process_sparse_prob` (`inference_wrapper.py` L303-320):
     * Subtracts global channel mean, clamps negatives to 0, and normalizes to [0, 1].
     */
    private fun applyProcessSparseProb(mask: FloatArray) {
        if (mask.isEmpty()) return
        var sum = 0.0
        for (v in mask) sum += v
        val mean = (sum / mask.size).toFloat()
        var maxVal = 0f
        for (i in mask.indices) {
            val v = (mask[i] - mean).coerceAtLeast(0f)
            mask[i] = v
            if (v > maxVal) maxVal = v
        }
        val invMax = 1f / (maxVal + 1e-9f)
        for (i in mask.indices) mask[i] *= invMax
    }

    /**
     * Automatic 4-channel role verification on stitched [4, H, W] probabilities:
     * - Background = highest mean area (> 0.45).
     * - Trace = among remaining 3 channels, strongest 6-band / 4-band row-projection peak-to-valley
     *   ratio covering 0.5%–14% area.
     * - Grid = among remaining 2 channels, strongest 2D periodic autocorrelation (5 mm grid lines).
     * - Text = remaining channel.
     */
    private fun autoDetectChannelRoles(
        ch: Array<FloatArray>,
        width: Int,
        height: Int
    ): UnetChannelMapping {
        val total = (width * height).coerceAtLeast(1)
        val means = FloatArray(4) { c ->
            var s = 0.0
            for (v in ch[c]) s += v
            (s / total).toFloat()
        }

        val bgChannel = (0..3).maxByOrNull { means[it] } ?: 3
        val remaining = (0..3).filter { it != bgChannel }

        // Score trace channel: 6-band / 4-band row projection contrast with realistic 0.5%..14% coverage
        val traceChannel = remaining.maxByOrNull { c ->
            val coverage = means[c]
            val coverageFactor = if (coverage in 0.004f..0.18f) 1.0f else 0.35f
            val bandScore = computeHorizontalBandContrast(ch[c], width, height)
            bandScore * coverageFactor
        } ?: 2

        val remAfterTrace = remaining.filter { it != traceChannel }
        val gridChannel = remAfterTrace.maxByOrNull { c ->
            computeGridPeriodicityScore(ch[c], width, height)
        } ?: 0

        val textChannel = remAfterTrace.firstOrNull { it != gridChannel } ?: 1

        return UnetChannelMapping(
            traceChannel = traceChannel,
            gridChannel = gridChannel,
            textChannel = textChannel,
            backgroundChannel = bgChannel,
            autoDetect = true
        )
    }

    private fun computeHorizontalBandContrast(mask: FloatArray, width: Int, height: Int): Float {
        val rowMean = FloatArray(height)
        for (y in 0 until height) {
            var s = 0f
            val off = y * width
            for (x in 0 until width) s += mask[off + x]
            rowMean[y] = s / width.coerceAtLeast(1)
        }
        fun bandRatio(bands: Int): Float {
            val bandH = (height * 0.84f) / bands
            val top = height * 0.08f
            var peakSum = 0f
            var valleySum = 0f
            for (b in 0 until bands) {
                val py = (top + (b + 0.5f) * bandH).toInt().coerceIn(0, height - 1)
                val vy = (top + b * bandH).toInt().coerceIn(0, height - 1)
                peakSum += rowMean[py]
                valleySum += rowMean[vy]
            }
            return (peakSum + 1e-4f) / (valleySum + 1e-4f)
        }
        return max(bandRatio(6), bandRatio(4))
    }

    private fun computeGridPeriodicityScore(mask: FloatArray, width: Int, height: Int): Float {
        val projX = FloatArray(width)
        for (y in 0 until height step 2) {
            val off = y * width
            for (x in 0 until width) projX[x] += mask[off + x]
        }
        val mean = projX.average()
        val centered = DoubleArray(width) { projX[it] - mean }
        var energy = 0.0
        for (v in centered) energy += v * v
        if (energy < 1e-8) return 0f

        val minLag = max(8, width / 120)
        val maxLag = min(width / 6, width / 18)
        var best = 0.0
        for (lag in minLag..maxLag) {
            var corr = 0.0
            val count = width - lag
            for (i in 0 until count) corr += centered[i] * centered[i + lag]
            val norm = corr / (energy * (count.toDouble() / width.toDouble())).coerceAtLeast(1e-8)
            if (norm > best) best = norm
        }
        return best.toFloat()
    }

    private fun buildMaskPreview(
        traceMask: FloatArray,
        gridMask: FloatArray,
        width: Int,
        height: Int
    ): UnetMaskPreview {
        val pW = min(PREVIEW_MAX_WIDTH, width).coerceAtLeast(32)
        val pH = ((height.toFloat() / width.coerceAtLeast(1)) * pW).roundToInt().coerceAtLeast(32)
        val traceBytes = ByteArray(pW * pH)
        val gridBytes = ByteArray(pW * pH)

        for (py in 0 until pH) {
            val sy = ((py.toFloat() / (pH - 1).coerceAtLeast(1)) * (height - 1)).roundToInt().coerceIn(0, height - 1)
            val sRow = sy * width
            val dRow = py * pW
            for (px in 0 until pW) {
                val sx = ((px.toFloat() / (pW - 1).coerceAtLeast(1)) * (width - 1)).roundToInt().coerceIn(0, width - 1)
                val tAlpha = (traceMask[sRow + sx].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
                val gAlpha = (gridMask[sRow + sx].coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
                traceBytes[dRow + px] = tAlpha.toByte()
                gridBytes[dRow + px] = gAlpha.toByte()
            }
        }
        return UnetMaskPreview(
            width = pW,
            height = pH,
            traceAlpha = traceBytes,
            gridAlpha = gridBytes
        )
    }

    /**
     * Graceful Emulator / Preview Mode probability map generator:
     * Preserves exact aspect ratio (`targetW x targetH`), separates dark ink traces from pink/red
     * millimeter grid lines, applies `process_sparse_prob`, and builds `UnetMaskPreview`.
     */
    private fun extractPreviewProbabilityMaps(
        scaledBitmap: Bitmap,
        width: Int,
        height: Int
    ): DigitizerMaps {
        val total = width * height
        val pixels = IntArray(total)
        scaledBitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        val trace = FloatArray(total)
        val grid = FloatArray(total)
        val text = FloatArray(total)

        for (i in 0 until total) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF

            val luma = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
            val chromaRed = ((r - (g + b) * 0.5f) / 255f).coerceAtLeast(0f)

            val inkScore = ((0.55f - luma) / 0.42f).coerceIn(0f, 1f) * (1f - min(1f, chromaRed * 2.5f))
            trace[i] = inkScore

            val gridScore = (chromaRed * 3.8f).coerceIn(0f, 1f) * (1f - inkScore)
            grid[i] = max(0f, gridScore - abs(0.82f - luma) * 0.4f).coerceIn(0f, 1f)
            text[i] = 0f
        }

        applyProcessSparseProb(trace)
        applyProcessSparseProb(grid)

        return DigitizerMaps(
            traceMask = trace,
            gridMask = grid,
            textMask = text,
            width = width,
            height = height,
            acceleratorUsed = "Preview DSP (CPU)",
            maskPreview = buildMaskPreview(trace, grid, width, height)
        )
    }
}
