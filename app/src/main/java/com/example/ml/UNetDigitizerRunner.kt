package com.example.ml

import android.graphics.Bitmap
import com.example.data.model.UnetChannelMapping
import com.example.dsp.ImageQualityGate
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Stage 2 Sequential LiteRT CompiledModel Runner for `open_ecg_unet_int8.tflite`:
 * - Input: Float32 `[1, 3, 1024, 1024]` normalized to `[0, 1]` (CHW layout)
 * - Output: Float32 `[1, 4, 1024, 1024]` 4-channel class probabilities (trace, grid, text, background)
 * - Runs on 2 overlapping 1024x1024 landscape tiles and stitches full-resolution trace & grid maps.
 * - Strictly closes all TensorBuffers and `CompiledModel` immediately after execution (6 GB RAM safe).
 */
class UNetDigitizerRunner(private val modelPackManager: ModelPackManager) {

    companion object {
        private const val TILE_SIZE = 1024
        private const val TILE_PIXELS = TILE_SIZE * TILE_SIZE
        private const val STITCH_WIDTH = 1600
        private const val STITCH_HEIGHT = 1024
    }

    data class DigitizerMaps(
        val traceMask: FloatArray, // STITCH_WIDTH * STITCH_HEIGHT
        val gridMask: FloatArray,  // STITCH_WIDTH * STITCH_HEIGHT
        val width: Int,
        val height: Int,
        val acceleratorUsed: String
    )

    fun runSequentialUnet(
        landscapeBitmap: Bitmap,
        channelMapping: UnetChannelMapping,
        useRealModel: Boolean
    ): DigitizerMaps {
        if (!useRealModel) {
            return extractPreviewProbabilityMaps(landscapeBitmap)
        }

        val tiles = ImageQualityGate.buildOverlappingTiles(landscapeBitmap, TILE_SIZE)
        val loaded = modelPackManager.loadCompiledModel(ModelPackManager.FILE_UNET)
        val model = loaded.model
        val inputBuffers = model.createInputBuffers()
        val outputBuffers = model.createOutputBuffers()

        try {
            // Prepare reusable CHW Float32 tensor [1, 3, 1024, 1024]
            val inputTensor = FloatArray(3 * TILE_PIXELS)

            // Tile 1: Left half
            bitmapToChwNormalized(tiles.leftTile, inputTensor)
            inputBuffers[0].writeFloat(inputTensor)
            model.run(inputBuffers, outputBuffers)
            val leftOut = outputBuffers[0].readFloat()
            val (leftTrace, leftGrid) = extractMappedChannels(leftOut, channelMapping)

            // Tile 2: Right half
            bitmapToChwNormalized(tiles.rightTile, inputTensor)
            inputBuffers[0].writeFloat(inputTensor)
            model.run(inputBuffers, outputBuffers)
            val rightOut = outputBuffers[0].readFloat()
            val (rightTrace, rightGrid) = extractMappedChannels(rightOut, channelMapping)

            val (stitchedTrace, stitchedGrid) = stitchDualTiles(
                leftTrace = leftTrace,
                leftGrid = leftGrid,
                rightTrace = rightTrace,
                rightGrid = rightGrid,
                overlapFraction = tiles.overlapFraction
            )

            return DigitizerMaps(
                traceMask = stitchedTrace,
                gridMask = stitchedGrid,
                width = STITCH_WIDTH,
                height = STITCH_HEIGHT,
                acceleratorUsed = loaded.acceleratorName
            )
        } finally {
            // CRITICAL MEMORY RULE: immediately free buffers, tiles, and close CompiledModel
            inputBuffers.forEach { runCatching { it.close() } }
            outputBuffers.forEach { runCatching { it.close() } }
            runCatching { model.close() }
            if (tiles.leftTile !== landscapeBitmap) tiles.leftTile.recycle()
            if (tiles.rightTile !== landscapeBitmap) tiles.rightTile.recycle()
        }
    }

    private fun bitmapToChwNormalized(bitmap: Bitmap, dst: FloatArray) {
        val pixels = IntArray(TILE_PIXELS)
        bitmap.getPixels(pixels, 0, TILE_SIZE, 0, 0, TILE_SIZE, TILE_SIZE)
        val planeG = TILE_PIXELS
        val planeB = 2 * TILE_PIXELS
        val inv255 = 1f / 255f
        for (i in 0 until TILE_PIXELS) {
            val c = pixels[i]
            dst[i] = ((c shr 16) and 0xFF) * inv255
            dst[planeG + i] = ((c shr 8) and 0xFF) * inv255
            dst[planeB + i] = (c and 0xFF) * inv255
        }
    }

    private fun extractMappedChannels(
        output4x1024x1024: FloatArray,
        mapping: UnetChannelMapping
    ): Pair<FloatArray, FloatArray> {
        val expectedMin = 4 * TILE_PIXELS
        if (output4x1024x1024.size < expectedMin) {
            return FloatArray(TILE_PIXELS) to FloatArray(TILE_PIXELS)
        }
        val traceCh = mapping.traceChannel.coerceIn(0, 3)
        val gridCh = mapping.gridChannel.coerceIn(0, 3)
        val traceOff = traceCh * TILE_PIXELS
        val gridOff = gridCh * TILE_PIXELS

        val trace = FloatArray(TILE_PIXELS) { i ->
            output4x1024x1024[traceOff + i].coerceIn(0f, 1f)
        }
        val grid = FloatArray(TILE_PIXELS) { i ->
            output4x1024x1024[gridOff + i].coerceIn(0f, 1f)
        }
        return trace to grid
    }

    private fun stitchDualTiles(
        leftTrace: FloatArray,
        leftGrid: FloatArray,
        rightTrace: FloatArray,
        rightGrid: FloatArray,
        overlapFraction: Float
    ): Pair<FloatArray, FloatArray> {
        val outW = STITCH_WIDTH
        val outH = STITCH_HEIGHT
        val outTrace = FloatArray(outW * outH)
        val outGrid = FloatArray(outW * outH)

        val leftSpanNorm = 0.5f + overlapFraction * 0.5f
        val rightStartNorm = 0.5f - overlapFraction * 0.5f
        val rightSpanNorm = 1f - rightStartNorm

        for (y in 0 until outH) {
            val srcRow = y * TILE_SIZE
            val dstRow = y * outW
            for (x in 0 until outW) {
                val u = x.toFloat() / (outW - 1)
                val inLeft = u <= leftSpanNorm
                val inRight = u >= rightStartNorm

                when {
                    inLeft && !inRight -> {
                        val lx = ((u / leftSpanNorm) * (TILE_SIZE - 1)).toInt().coerceIn(0, TILE_SIZE - 1)
                        outTrace[dstRow + x] = leftTrace[srcRow + lx]
                        outGrid[dstRow + x] = leftGrid[srcRow + lx]
                    }
                    !inLeft && inRight -> {
                        val rx = (((u - rightStartNorm) / rightSpanNorm) * (TILE_SIZE - 1)).toInt().coerceIn(0, TILE_SIZE - 1)
                        outTrace[dstRow + x] = rightTrace[srcRow + rx]
                        outGrid[dstRow + x] = rightGrid[srcRow + rx]
                    }
                    else -> {
                        // Smooth linear feather across center overlap band
                        val alpha = ((u - rightStartNorm) / (leftSpanNorm - rightStartNorm).coerceAtLeast(1e-4f))
                            .coerceIn(0f, 1f)
                        val lx = ((u / leftSpanNorm) * (TILE_SIZE - 1)).toInt().coerceIn(0, TILE_SIZE - 1)
                        val rx = (((u - rightStartNorm) / rightSpanNorm) * (TILE_SIZE - 1)).toInt().coerceIn(0, TILE_SIZE - 1)
                        outTrace[dstRow + x] = leftTrace[srcRow + lx] * (1f - alpha) + rightTrace[srcRow + rx] * alpha
                        outGrid[dstRow + x] = leftGrid[srcRow + lx] * (1f - alpha) + rightGrid[srcRow + rx] * alpha
                    }
                }
            }
        }
        return outTrace to outGrid
    }

    /**
     * Graceful Emulator / Preview Mode probability map generator:
     * Uses pure-Kotlin pixel chromaticity & luminance contrast on the actual ECG sheet bitmap
     * to separate dark thermal ink traces from pink/red millimeter paper grids.
     */
    private fun extractPreviewProbabilityMaps(landscapeBitmap: Bitmap): DigitizerMaps {
        val scaled = Bitmap.createScaledBitmap(landscapeBitmap, STITCH_WIDTH, STITCH_HEIGHT, true)
        val total = STITCH_WIDTH * STITCH_HEIGHT
        val pixels = IntArray(total)
        scaled.getPixels(pixels, 0, STITCH_WIDTH, 0, 0, STITCH_WIDTH, STITCH_HEIGHT)
        if (scaled !== landscapeBitmap) scaled.recycle()

        val trace = FloatArray(total)
        val grid = FloatArray(total)

        for (i in 0 until total) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF

            val luma = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
            val chromaRed = ((r - (g + b) * 0.5f) / 255f).coerceAtLeast(0f)

            // Dark neutral ink -> high trace probability
            val inkScore = ((0.55f - luma) / 0.42f).coerceIn(0f, 1f) * (1f - min(1f, chromaRed * 2.5f))
            trace[i] = inkScore

            // Pink/red grid lines -> high red chromaticity & mid-high luminance
            val gridScore = (chromaRed * 3.8f).coerceIn(0f, 1f) * (1f - inkScore)
            grid[i] = max(0f, gridScore - abs(0.82f - luma) * 0.4f).coerceIn(0f, 1f)
        }

        return DigitizerMaps(
            traceMask = trace,
            gridMask = grid,
            width = STITCH_WIDTH,
            height = STITCH_HEIGHT,
            acceleratorUsed = "Preview DSP (CPU)"
        )
    }
}
