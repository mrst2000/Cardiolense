package com.example

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.dsp.ImageQualityGate
import com.example.data.model.EcgDiagnosticReport
import com.example.data.model.EcgScanConfig
import com.example.data.model.ModelPackState
import com.example.data.model.PaperGain
import com.example.data.model.PaperLayout
import com.example.data.model.PaperSpeed
import com.example.data.model.PipelineProgress
import com.example.data.model.ScanHistoryItem
import com.example.data.model.UnetChannelMapping
import com.example.dsp.SyntheticEcgGenerator
import com.example.ml.LiteRtPipelineOrchestrator
import com.example.ml.ModelPackManager
import com.example.data.model.ScanHistoryRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CardioLensViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    val modelPackManager = ModelPackManager(appContext)
    val historyRepository = ScanHistoryRepository(appContext)
    private val orchestrator = LiteRtPipelineOrchestrator(appContext, modelPackManager)

    val modelPackState: StateFlow<ModelPackState> = modelPackManager.state
    val pipelineProgress: StateFlow<PipelineProgress> = orchestrator.progress
    val scanHistory: StateFlow<List<ScanHistoryItem>> = historyRepository.history

    val darkTheme: StateFlow<Boolean> = historyRepository.darkThemeFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = true
    )

    val modelPackUrl: StateFlow<String> = historyRepository.modelPackUrlFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ModelPackManager.DEFAULT_MODEL_PACK_URL
    )

    val scanConfig: StateFlow<EcgScanConfig> = historyRepository.scanConfigFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = EcgScanConfig()
    )

    val unetChannelMapping: StateFlow<UnetChannelMapping> =
        historyRepository.unetChannelMappingFlow.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = UnetChannelMapping()
        )

    private val _activeReport = MutableStateFlow<EcgDiagnosticReport?>(null)
    val activeReport: StateFlow<EcgDiagnosticReport?> = _activeReport.asStateFlow()

    private val _pendingReviewBitmap = MutableStateFlow<Bitmap?>(null)
    val pendingReviewBitmap: StateFlow<Bitmap?> = _pendingReviewBitmap.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _showModelSheet = MutableStateFlow(false)
    val showModelSheet: StateFlow<Boolean> = _showModelSheet.asStateFlow()

    init {
        modelPackManager.refreshModelStatus()
        viewModelScope.launch {
            historyRepository.loadHistory()
        }
    }

    fun toggleDarkTheme() {
        viewModelScope.launch {
            historyRepository.setDarkTheme(!darkTheme.value)
        }
    }

    fun setShowModelSheet(show: Boolean) {
        if (show) modelPackManager.refreshModelStatus()
        _showModelSheet.value = show
    }

    fun updatePaperLayout(layout: PaperLayout) {
        viewModelScope.launch {
            historyRepository.setScanConfig(scanConfig.value.copy(layout = layout))
        }
    }

    fun updatePaperSpeed(speed: PaperSpeed) {
        viewModelScope.launch {
            historyRepository.setScanConfig(scanConfig.value.copy(speed = speed))
        }
    }

    fun updatePaperGain(gain: PaperGain) {
        viewModelScope.launch {
            historyRepository.setScanConfig(scanConfig.value.copy(gain = gain))
        }
    }

    fun updateUnetChannelMapping(mapping: UnetChannelMapping) {
        viewModelScope.launch {
            historyRepository.setUnetChannelMapping(mapping)
        }
    }

    fun updateModelPackUrl(url: String) {
        viewModelScope.launch {
            historyRepository.setModelPackUrl(url)
        }
    }

    fun downloadModelPack(url: String = modelPackUrl.value) {
        viewModelScope.launch {
            historyRepository.setModelPackUrl(url)
            modelPackManager.downloadAndInstallFromUrl(url)
        }
    }

    fun cancelDownload() {
        modelPackManager.cancelDownload()
    }

    fun importLocalZip(uri: Uri) {
        viewModelScope.launch {
            modelPackManager.importLocalZip(uri)
        }
    }

    fun deleteCachedModels() {
        viewModelScope.launch {
            modelPackManager.deleteCachedModels()
        }
    }

    fun clearSnackbar() {
        _snackbarMessage.value = null
    }

    fun showMessage(message: String) {
        _snackbarMessage.value = message
    }

    fun prepareImageForReview(
        uri: Uri,
        onReady: () -> Unit
    ) {
        viewModelScope.launch {
            try {
                val decoded = decodeSafeBitmap(uri)
                    ?: throw IllegalStateException("Could not decode the selected ECG image.")
                // Default portrait auto-rotation is -90° counter-clockwise so Lead I + 1mV pulse sit top-left
                val initial = withContext(Dispatchers.Default) {
                    if (decoded.height > decoded.width) {
                        ImageQualityGate.rotateBitmap(decoded, -90f)
                    } else {
                        decoded
                    }
                }
                _pendingReviewBitmap.value = initial
                onReady()
            } catch (e: Exception) {
                _snackbarMessage.value = e.message ?: "Could not open the selected ECG photo."
            }
        }
    }

    fun rotatePendingReview(degrees: Float) {
        val current = _pendingReviewBitmap.value ?: return
        viewModelScope.launch(Dispatchers.Default) {
            val rotated = ImageQualityGate.rotateBitmap(current, degrees)
            _pendingReviewBitmap.value = rotated
        }
    }

    fun clearPendingReview() {
        _pendingReviewBitmap.value = null
    }

    fun analyzeReviewedBitmap(
        cropLeft: Float,
        cropTop: Float,
        cropRight: Float,
        cropBottom: Float,
        onNavigateToProcessing: () -> Unit,
        onNavigateToReport: () -> Unit,
        onFailureBack: () -> Unit
    ) {
        val source = _pendingReviewBitmap.value ?: run {
            _snackbarMessage.value = "No ECG image ready to analyze."
            onFailureBack()
            return
        }
        onNavigateToProcessing()
        viewModelScope.launch {
            try {
                val cropped = withContext(Dispatchers.Default) {
                    ImageQualityGate.cropBitmapNormalized(
                        source = source,
                        leftNorm = cropLeft,
                        topNorm = cropTop,
                        rightNorm = cropRight,
                        bottomNorm = cropBottom
                    )
                }
                val report = orchestrator.runFullPipeline(
                    sourceBitmap = cropped,
                    config = scanConfig.value,
                    channelMapping = unetChannelMapping.value,
                    forcePreviewMode = false,
                    autoRotatePortrait = false
                )
                _activeReport.value = report
                _pendingReviewBitmap.value = null
                historyRepository.saveReport(report)
                onNavigateToReport()
            } catch (e: Exception) {
                _snackbarMessage.value = e.message ?: "ECG analysis failed. Please try another image."
                onFailureBack()
            }
        }
    }

    fun analyzeImageUri(
        uri: Uri,
        onNavigateToProcessing: () -> Unit,
        onNavigateToReport: () -> Unit,
        onFailureBack: () -> Unit
    ) {
        onNavigateToProcessing()
        viewModelScope.launch {
            try {
                val bitmap = decodeSafeBitmap(uri)
                    ?: throw IllegalStateException("Could not decode the selected ECG image.")
                val report = orchestrator.runFullPipeline(
                    sourceBitmap = bitmap,
                    config = scanConfig.value,
                    channelMapping = unetChannelMapping.value,
                    forcePreviewMode = false
                )
                _activeReport.value = report
                historyRepository.saveReport(report)
                onNavigateToReport()
            } catch (e: Exception) {
                _snackbarMessage.value = e.message ?: "ECG analysis failed. Please try another image."
                onFailureBack()
            }
        }
    }

    fun runPreviewShowcase(
        caseType: SyntheticEcgGenerator.PreviewCase,
        onNavigateToProcessing: () -> Unit,
        onNavigateToReport: () -> Unit,
        onFailureBack: () -> Unit
    ) {
        onNavigateToProcessing()
        viewModelScope.launch {
            try {
                val report = orchestrator.runPreviewShowcase(
                    previewCase = caseType,
                    config = scanConfig.value,
                    channelMapping = unetChannelMapping.value
                )
                _activeReport.value = report
                historyRepository.saveReport(report)
                onNavigateToReport()
            } catch (e: Exception) {
                _snackbarMessage.value = e.message ?: "Preview analysis failed."
                onFailureBack()
            }
        }
    }

    fun openSavedReport(
        scanId: String,
        onLoaded: () -> Unit
    ) {
        viewModelScope.launch {
            val loaded = historyRepository.loadFullReport(scanId)
            if (loaded != null) {
                _activeReport.value = loaded
                onLoaded()
            } else {
                _snackbarMessage.value = "Saved scan data is no longer available."
            }
        }
    }

    fun deleteSavedScan(scanId: String) {
        viewModelScope.launch {
            historyRepository.deleteHistoryItem(scanId)
        }
    }

    fun buildShareSummaryText(report: EcgDiagnosticReport): String {
        val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(report.timestampMillis))
        val sb = StringBuilder()
        sb.appendLine("CARDIOLENS 12-LEAD ECG DIAGNOSTIC SUMMARY")
        sb.appendLine("Timestamp: $dateStr")
        sb.appendLine("Mode: ${if (report.isPreviewMode) "Preview DSP Simulation" else "100% Offline LiteRT AI (${report.activeAccelerator})"}")
        sb.appendLine("Paper: ${report.calibration.detectedLayout.displayName} | ${report.calibration.badgeSummary}")
        sb.appendLine("------------------------------------------------")
        sb.appendLine("Heart Rate: ${report.intervals.heartRateBpm} bpm (${report.intervals.rrRegularity.label})")
        sb.appendLine("Primary Rhythm: ${report.primaryRhythm}")
        sb.appendLine("Urgency: ${report.overallUrgency.label}")
        sb.appendLine("Imputation Trust Score: ${report.trustReport.scorePercent}% (${report.trustReport.trustLevel.label})")
        sb.appendLine("------------------------------------------------")
        sb.appendLine("INTERVALS & AXIS (0.05 Hz Real-Only Signal):")
        sb.appendLine("PR: ${report.intervals.prMs} ms | QRS: ${report.intervals.qrsMs} ms | QT: ${report.intervals.qtMs} ms")
        sb.appendLine("QTc Bazett: ${report.intervals.qtcBazettMs} ms | QTc Fridericia: ${report.intervals.qtcFridericiaMs} ms")
        sb.appendLine("Frontal Axis: ${report.intervals.frontalAxisDeg}° (${report.intervals.axisClassification.label})")
        sb.appendLine("Sokolow-Lyon: ${String.format(Locale.US, "%.2f", report.intervals.sokolowLyonMv)} mV | Cornell: ${String.format(Locale.US, "%.2f", report.intervals.cornellIndexMv)} mV")

        if (report.criticalAlerts.isNotEmpty()) {
            sb.appendLine("------------------------------------------------")
            sb.appendLine("CRITICAL & ST ALERTS:")
            report.criticalAlerts.forEach { a ->
                sb.appendLine("- [${a.confirmationType.badgeLabel}] ${a.title}: ${a.detail}")
            }
        }

        val positives = report.diagnoses.filter { it.isPositive }.take(8)
        if (positives.isNotEmpty()) {
            sb.appendLine("------------------------------------------------")
            sb.appendLine("TOP DETECTED PATTERNS (Dual-Pass ECGFounder):")
            positives.forEach { d ->
                sb.appendLine(
                    "- ${d.label} (Fused ${(d.fusedProb * 100).toInt()}% | Real ${(d.realTiledProb * 100).toInt()}% | Imputed ${(d.imputedProb * 100).toInt()}%)"
                )
            }
        }

        sb.appendLine("------------------------------------------------")
        sb.appendLine("Disclaimer: Clinical decision support & research tool only; not a standalone medical diagnosis.")
        return sb.toString()
    }

    suspend fun createShareIntent(report: EcgDiagnosticReport): Intent = withContext(Dispatchers.IO) {
        val summaryText = buildShareSummaryText(report)
        val imageUri = renderReportSummaryPng(report)
        if (imageUri != null) {
            Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_SUBJECT, "CardioLens 12-Lead ECG Report (${report.intervals.heartRateBpm} bpm)")
                putExtra(Intent.EXTRA_TEXT, summaryText)
                putExtra(Intent.EXTRA_STREAM, imageUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "CardioLens 12-Lead ECG Report")
                putExtra(Intent.EXTRA_TEXT, summaryText)
            }
        }
    }

    private fun renderReportSummaryPng(report: EcgDiagnosticReport): Uri? {
        return runCatching {
            val w = 1280
            val h = 920
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(Color.rgb(10, 14, 23))

            val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(0, 229, 195)
                textSize = 36f
                isFakeBoldText = true
            }
            val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(226, 232, 240)
                textSize = 22f
            }
            val mutedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(148, 163, 184)
                textSize = 18f
            }
            val gridPaint = Paint().apply {
                color = Color.rgb(34, 46, 70)
                strokeWidth = 1f
            }
            val realTracePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(0, 229, 195)
                style = Paint.Style.STROKE
                strokeWidth = 2.4f
            }
            val impTracePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(167, 139, 250)
                style = Paint.Style.STROKE
                strokeWidth = 2.0f
            }

            c.drawText("CardioLens 12-Lead ECG Summary", 36f, 56f, headerPaint)
            c.drawText(
                "HR ${report.intervals.heartRateBpm} bpm  •  ${report.primaryRhythm}  •  Trust ${report.trustReport.scorePercent}%",
                36f,
                92f,
                subPaint
            )
            c.drawText(
                "PR ${report.intervals.prMs}ms  |  QRS ${report.intervals.qrsMs}ms  |  QT/QTcF ${report.intervals.qtMs}/${report.intervals.qtcFridericiaMs}ms  |  Axis ${report.intervals.frontalAxisDeg}°",
                36f,
                122f,
                mutedPaint
            )

            // Draw compact 6x2 digital grid snapshot
            val top = 152f
            val bottom = 850f
            val left = 36f
            val right = w - 36f
            var gx = left
            while (gx <= right) {
                c.drawLine(gx, top, gx, bottom, gridPaint)
                gx += 28f
            }
            var gy = top
            while (gy <= bottom) {
                c.drawLine(left, gy, right, gy, gridPaint)
                gy += 28f
            }

            val rowH = (bottom - top) / 6f
            val midX = (left + right) * 0.5f
            for (r in 0 until 6) {
                val baseY = top + (r + 0.55f) * rowH
                drawExportLead(c, report, r, left + 8f, midX - 8f, baseY, realTracePaint, impTracePaint, subPaint)
                drawExportLead(c, report, r + 6, midX + 8f, right - 8f, baseY, realTracePaint, impTracePaint, subPaint)
            }

            c.drawText(
                "Decision support only — verify clinically on calibrated paper ECG.",
                36f,
                h - 22f,
                mutedPaint
            )

            val outDir = File(appContext.cacheDir, "reports").apply { mkdirs() }
            val outFile = File(outDir, "cardiolens_report_${report.id.take(8)}.png")
            FileOutputStream(outFile).use { fos ->
                bmp.compress(Bitmap.CompressFormat.PNG, 95, fos)
            }
            bmp.recycle()
            FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", outFile)
        }.getOrNull()
    }

    private fun drawExportLead(
        c: Canvas,
        report: EcgDiagnosticReport,
        leadIdx: Int,
        x0: Float,
        x1: Float,
        baseY: Float,
        realPaint: Paint,
        impPaint: Paint,
        labelPaint: Paint
    ) {
        val data = report.displayWaveformsMv.getOrNull(leadIdx) ?: return
        val mask = report.displayObservedMask.getOrNull(leadIdx) ?: return
        c.drawText(com.example.data.model.LeadName.fromIndex(leadIdx).label, x0 + 4f, baseY - 26f, labelPaint)
        val n = data.size.coerceAtLeast(2)
        val scaleY = 26f
        for (i in 1 until n) {
            val px0 = x0 + ((i - 1).toFloat() / (n - 1)) * (x1 - x0)
            val px1 = x0 + (i.toFloat() / (n - 1)) * (x1 - x0)
            val py0 = baseY - data[i - 1].coerceIn(-2.2f, 2.2f) * scaleY
            val py1 = baseY - data[i].coerceIn(-2.2f, 2.2f) * scaleY
            c.drawLine(px0, py0, px1, py1, if (mask[i]) realPaint else impPaint)
        }
    }

    /**
     * EXIF-safe image decoding:
     * - On Android 9+ (API 28+), uses `ImageDecoder.createSource` with `ALLOCATOR_SOFTWARE`
     *   scaled to max 2400px so camera EXIF rotation metadata is honored automatically.
     * - Falls back safely to downsampled `BitmapFactory` on API 24–27.
     */
    private suspend fun decodeSafeBitmap(uri: Uri): Bitmap? = withContext(Dispatchers.IO) {
        val resolver = appContext.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return@withContext runCatching {
                val source = ImageDecoder.createSource(resolver, uri)
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.isMutableRequired = false
                    val srcW = info.size.width.coerceAtLeast(1)
                    val srcH = info.size.height.coerceAtLeast(1)
                    val maxDim = maxOf(srcW, srcH)
                    if (maxDim > 2400) {
                        val scale = 2400f / maxDim.toFloat()
                        val dstW = (srcW * scale).toInt().coerceAtLeast(1)
                        val dstH = (srcH * scale).toInt().coerceAtLeast(1)
                        decoder.setTargetSize(dstW, dstH)
                    }
                }
            }.getOrNull()
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null

        val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
        var sampleSize = 1
        while (maxDim / sampleSize > 2400) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    }
}
