package com.example.ml

import android.content.Context
import android.graphics.Bitmap
import com.example.data.model.EcgDiagnosticReport
import com.example.data.model.EcgScanConfig
import com.example.data.model.PipelineProgress
import com.example.data.model.PipelineStage
import com.example.data.model.StageTiming
import com.example.data.model.UnetChannelMapping
import com.example.dsp.ButterworthFilter
import com.example.dsp.CalibrationVerifier
import com.example.dsp.ClinicalFusionEngine
import com.example.dsp.ClinicalStIntervalEngine
import com.example.dsp.ImageQualityGate
import com.example.dsp.PureKotlinSignalExtractor
import com.example.dsp.RealSignalTiler
import com.example.dsp.SyntheticEcgGenerator
import com.example.dsp.TruthAnchoredImputationShield
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Strict Sequential 5-Stage AI + Clinical DSP Pipeline Orchestrator (6 GB RAM Safe).
 * Confines all LiteRT CompiledModel calls to a single dedicated background thread and guarantees
 * Model 1 -> close -> Model 2 -> close -> Model 3 -> close execution order so peak RAM stays < 650 MB.
 */
class LiteRtPipelineOrchestrator(
    private val context: Context,
    private val modelPackManager: ModelPackManager
) {
    private val unetRunner = UNetDigitizerRunner(modelPackManager)
    private val imputeRunner = ImputeEcgRunner(modelPackManager)
    private val founderRunner = EcgFounderRunner(modelPackManager)

    // Single-threaded execution guarantees LiteRT thread confinement & strict sequential RAM release
    private val pipelineDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "CardioLens-LiteRT-Worker").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    private val _progress = MutableStateFlow(PipelineProgress())
    val progress: StateFlow<PipelineProgress> = _progress.asStateFlow()

    suspend fun runFullPipeline(
        sourceBitmap: Bitmap,
        config: EcgScanConfig,
        channelMapping: UnetChannelMapping,
        forcePreviewMode: Boolean = false,
        autoRotatePortrait: Boolean = true
    ): EcgDiagnosticReport = withContext(pipelineDispatcher) {
        val pipelineStart = System.currentTimeMillis()
        val useRealModels = !forcePreviewMode && modelPackManager.state.value.isReady
        val isPreview = !useRealModels
        val completed = mutableSetOf<PipelineStage>()
        val timings = mutableListOf<StageTiming>()
        var primaryAccelerator = if (useRealModels) "CPU (XNNPACK)" else "Preview DSP (CPU)"

        fun emitStage(stage: PipelineStage, detail: String, acc: String = primaryAccelerator) {
            _progress.value = PipelineProgress(
                isRunning = true,
                currentStage = stage,
                completedStages = completed.toSet(),
                detailMessage = detail,
                elapsedMs = System.currentTimeMillis() - pipelineStart,
                activeAccelerator = acc,
                isPreviewMode = isPreview,
                errorMessage = null
            )
        }

        try {
            // =========================================================================
            // STAGE 1: Document Flattening, Landscape Rotation & Capture Quality Gate
            // =========================================================================
            val s1Start = System.currentTimeMillis()
            emitStage(
                PipelineStage.STAGE_1_PREP,
                "Normalizing landscape orientation, Laplacian focus check & glare analysis..."
            )
            val prepared = ImageQualityGate.evaluateAndNormalize(
                source = sourceBitmap,
                autoRotatePortrait = autoRotatePortrait
            )
            val savedImagePath = saveLandscapeSnapshot(prepared.landscapeBitmap)
            if (isPreview) delay(280)
            timings += StageTiming(PipelineStage.STAGE_1_PREP, System.currentTimeMillis() - s1Start, "Pure Kotlin")
            completed += PipelineStage.STAGE_1_PREP

            // =========================================================================
            // STAGE 2: Open-ECG-Digitizer U-Net (Load -> Run -> Close) + 1D Extraction
            // =========================================================================
            val s2Start = System.currentTimeMillis()
            emitStage(
                PipelineStage.STAGE_2_UNET,
                if (useRealModels) "Running single-pass letterboxed U-Net + high-res ink refinement..."
                else "Running high-res ink/grid separation & 1D grid autocorrelation..."
            )
            val maps = unetRunner.runSequentialUnet(
                landscapeBitmap = prepared.landscapeBitmap,
                channelMapping = channelMapping,
                useRealModel = useRealModels
            )
            primaryAccelerator = maps.acceleratorUsed

            val resolvedLayout = PureKotlinSignalExtractor.detectPaperLayout(
                requested = config.layout,
                traceMask = maps.traceMask,
                textMask = maps.textMask,
                width = maps.width,
                height = maps.height
            )
            val calibration = CalibrationVerifier.calibrate(
                gridMask = maps.gridMask,
                traceMask = maps.traceMask,
                width = maps.width,
                height = maps.height,
                config = config,
                detectedLayout = resolvedLayout
            )
            val extracted = PureKotlinSignalExtractor.extract12LeadSignal(
                traceMask = maps.traceMask,
                textMask = maps.textMask,
                width = maps.width,
                height = maps.height,
                pixelsPerMmX = calibration.pixelsPerMmX,
                pixelsPerMmY = calibration.pixelsPerMmY,
                gridSpacingConfidence = calibration.gridSpacingConfidence,
                config = config,
                resolvedLayout = resolvedLayout
            )
            if (isPreview) delay(340)
            timings += StageTiming(PipelineStage.STAGE_2_UNET, System.currentTimeMillis() - s2Start, maps.acceleratorUsed)
            completed += PipelineStage.STAGE_2_UNET

            // =========================================================================
            // STAGE 3: Real-Only 0.05 Hz Diagnostic ST & Interval Engine (Zero Imputed)
            // =========================================================================
            val s3Start = System.currentTimeMillis()
            emitStage(
                PipelineStage.STAGE_3_REAL_DSP,
                "Measuring 0.05 Hz real-signal J+40ms ST deviations, PR/QRS/QTc & phase tiling..."
            )
            val intervals = ClinicalStIntervalEngine.analyzeRealSignals(
                xReal = extracted.xReal,
                mTotal = extracted.mTotal
            )
            val refRrSamples = (intervals.rrMeanMs / 2).coerceIn(150, 900)
            val xRealTiled = RealSignalTiler.buildRealTiledTensor(
                xReal = extracted.xReal,
                mTotal = extracted.mTotal,
                referenceRrSamples = refRrSamples
            )
            if (isPreview) delay(280)
            timings += StageTiming(PipelineStage.STAGE_3_REAL_DSP, System.currentTimeMillis() - s3Start, "Pure Kotlin")
            completed += PipelineStage.STAGE_3_REAL_DSP

            // =========================================================================
            // STAGE 4: ImputeECG (Load -> Run -> Close) + Truth-Anchored Shield
            // =========================================================================
            val s4Start = System.currentTimeMillis()
            emitStage(
                PipelineStage.STAGE_4_IMPUTE,
                "Reconstructing 10s 12-lead ECG & applying Einthoven Truth-Anchored Shield..."
            )
            val imputeOut = imputeRunner.runSequentialImpute(
                xReal = extracted.xReal,
                mTotal = extracted.mTotal,
                referenceRrSamples = refRrSamples,
                useRealModel = useRealModels
            )
            val shielded = TruthAnchoredImputationShield.applyShield(
                xReal = extracted.xReal,
                xImputed = imputeOut.xImputed,
                mTotal = extracted.mTotal
            )
            if (isPreview) delay(320)
            timings += StageTiming(PipelineStage.STAGE_4_IMPUTE, System.currentTimeMillis() - s4Start, imputeOut.acceleratorUsed)
            completed += PipelineStage.STAGE_4_IMPUTE

            // =========================================================================
            // STAGE 5: Dual-Pass ECGFounder (Load -> Pass A & B -> Close) + Safety Fusion
            // =========================================================================
            val s5Start = System.currentTimeMillis()
            emitStage(
                PipelineStage.STAGE_5_FOUNDER,
                "Running Dual-Pass ECGFounder (0.5–50 Hz) across 150 cardiac patterns..."
            )
            val passATensor = ButterworthFilter.preprocessForEcgFounder(shielded.xAnchored)
            val passBTensor = ButterworthFilter.preprocessForEcgFounder(xRealTiled)
            val labels = modelPackManager.loadTaskLabels()
            val thresholds = modelPackManager.loadThresholds(labels)

            val dualPass = founderRunner.runDualPass(
                anchoredPreprocessed = passATensor,
                realTiledPreprocessed = passBTensor,
                intervals = intervals,
                labels = labels,
                useRealModel = useRealModels
            )
            val fusion = ClinicalFusionEngine.fuse(
                labels = labels,
                thresholds = thresholds,
                pImputed = dualPass.pImputed,
                pRealTiled = dualPass.pRealTiled,
                intervals = intervals,
                trustReport = shielded.trustReport
            )
            if (isPreview) delay(300)
            timings += StageTiming(PipelineStage.STAGE_5_FOUNDER, System.currentTimeMillis() - s5Start, dualPass.acceleratorUsed)
            completed += PipelineStage.STAGE_5_FOUNDER

            modelPackManager.recordRunTelemetry(dualPass.acceleratorUsed, timings)

            // Downsample 12 x 5000 (500 Hz) -> 12 x 1000 (100 Hz) for smooth 60fps Canvas display
            val displayWaveforms = downsample12Lead(shielded.xAnchored, stride = 5)
            val displayMask = downsampleMask12Lead(extracted.mTotal, stride = 5)

            _progress.value = PipelineProgress(
                isRunning = false,
                currentStage = PipelineStage.STAGE_5_FOUNDER,
                completedStages = completed.toSet(),
                detailMessage = "Analysis complete • All AI buffers released",
                elapsedMs = System.currentTimeMillis() - pipelineStart,
                activeAccelerator = dualPass.acceleratorUsed,
                isPreviewMode = isPreview
            )

            EcgDiagnosticReport(
                id = UUID.randomUUID().toString(),
                timestampMillis = System.currentTimeMillis(),
                isPreviewMode = isPreview,
                sourceImagePath = savedImagePath,
                config = config,
                quality = prepared.assessment,
                calibration = calibration,
                intervals = intervals,
                trustReport = shielded.trustReport,
                primaryRhythm = fusion.primaryRhythm,
                overallUrgency = fusion.overallUrgency,
                criticalAlerts = fusion.criticalAlerts,
                diagnoses = fusion.diagnoses,
                stageTimings = timings,
                activeAccelerator = dualPass.acceleratorUsed,
                displayWaveformsMv = displayWaveforms,
                displayObservedMask = displayMask,
                overlayTraces = extracted.overlayTraces,
                detectedBaselineYNorm = extracted.detectedBaselineYNorm,
                detectedBaselineRightYNorm = extracted.detectedBaselineRightYNorm,
                unetMaskPreview = maps.maskPreview
            )
        } catch (e: Exception) {
            _progress.value = _progress.value.copy(
                isRunning = false,
                errorMessage = e.message ?: "Unexpected error during ECG analysis."
            )
            throw e
        }
    }

    suspend fun runPreviewShowcase(
        previewCase: SyntheticEcgGenerator.PreviewCase,
        config: EcgScanConfig,
        channelMapping: UnetChannelMapping
    ): EcgDiagnosticReport {
        val bundle = withContext(pipelineDispatcher) {
            SyntheticEcgGenerator.generate(caseType = previewCase, config = config)
        }
        return runFullPipeline(
            sourceBitmap = bundle.paperBitmap,
            config = config,
            channelMapping = channelMapping,
            forcePreviewMode = true
        )
    }

    private fun saveLandscapeSnapshot(bitmap: Bitmap): String? {
        return runCatching {
            val dir = File(context.filesDir, "scan_images").apply { mkdirs() }
            // Keep max 20 snapshots on disk to prevent unbounded storage growth
            val existing = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: emptyList()
            if (existing.size >= 20) {
                existing.drop(19).forEach { it.delete() }
            }
            val file = File(dir, "ecg_${System.currentTimeMillis()}.jpg")
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
            }
            file.absolutePath
        }.getOrNull()
    }

    private fun downsample12Lead(data: Array<FloatArray>, stride: Int): List<FloatArray> {
        return data.map { lead ->
            val len = lead.size / stride
            FloatArray(len) { i ->
                // Preserve sharp QRS peaks using peak-magnitude sample within each 5-sample window
                val base = i * stride
                var best = lead[base]
                var bestAbs = kotlin.math.abs(best)
                for (k in 1 until stride) {
                    val v = lead[base + k]
                    val a = kotlin.math.abs(v)
                    if (a > bestAbs) {
                        bestAbs = a
                        best = v
                    }
                }
                best
            }
        }
    }

    private fun downsampleMask12Lead(mask: Array<FloatArray>, stride: Int): List<BooleanArray> {
        return mask.map { lead ->
            val len = lead.size / stride
            BooleanArray(len) { i ->
                val base = i * stride
                var obsCount = 0
                for (k in 0 until stride) {
                    if (lead[base + k] >= 0.5f) obsCount++
                }
                obsCount >= (stride + 1) / 2
            }
        }
    }
}
