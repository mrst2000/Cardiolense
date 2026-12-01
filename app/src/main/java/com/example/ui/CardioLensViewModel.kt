package com.example.ui

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.model.EcgDiagnosticReport
import com.example.data.model.EcgScanConfig
import com.example.data.model.ModelPackState
import com.example.data.model.PaperGain
import com.example.data.model.PaperLayout
import com.example.data.model.PaperSpeed
import com.example.data.model.PipelineProgress
import com.example.data.model.ScanHistoryItem
import com.example.data.model.ScanHistoryRepository
import com.example.data.model.UnetChannelMapping
import com.example.dsp.SyntheticEcgGenerator
import com.example.ml.LiteRtPipelineOrchestrator
import com.example.ml.ModelPackManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CardioLensViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    val repository = ScanHistoryRepository(appContext)
    val modelPackManager = ModelPackManager(appContext)
    val orchestrator = LiteRtPipelineOrchestrator(appContext, modelPackManager)

    val darkTheme: StateFlow<Boolean> = repository.darkThemeFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    val modelPackUrl: StateFlow<String> = repository.modelPackUrlFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, ModelPackManager.DEFAULT_MODEL_PACK_URL)

    val scanConfig: StateFlow<EcgScanConfig> = repository.scanConfigFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, EcgScanConfig())

    val unetChannelMapping: StateFlow<UnetChannelMapping> = repository.unetChannelMappingFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, UnetChannelMapping())

    val history: StateFlow<List<ScanHistoryItem>> = repository.history
    val modelPackState: StateFlow<ModelPackState> = modelPackManager.state
    val pipelineProgress: StateFlow<PipelineProgress> = orchestrator.progress

    private val _activeReport = MutableStateFlow<EcgDiagnosticReport?>(null)
    val activeReport: StateFlow<EcgDiagnosticReport?> = _activeReport.asStateFlow()

    private val _uiMessage = MutableStateFlow<String?>(null)
    val uiMessage: StateFlow<String?> = _uiMessage.asStateFlow()

    init {
        modelPackManager.refreshModelStatus()
        viewModelScope.launch {
            repository.loadHistory()
        }
    }

    fun toggleDarkTheme() {
        viewModelScope.launch {
            repository.setDarkTheme(!darkTheme.value)
        }
    }

    fun updateLayout(layout: PaperLayout) {
        viewModelScope.launch {
            repository.setScanConfig(scanConfig.value.copy(layout = layout))
        }
    }

    fun updateSpeed(speed: PaperSpeed) {
        viewModelScope.launch {
            repository.setScanConfig(scanConfig.value.copy(speed = speed))
        }
    }

    fun updateGain(gain: PaperGain) {
        viewModelScope.launch {
            repository.setScanConfig(scanConfig.value.copy(gain = gain))
        }
    }

    fun updateModelPackUrl(url: String) {
        viewModelScope.launch {
            repository.setModelPackUrl(url)
        }
    }

    fun updateUnetChannelMapping(mapping: UnetChannelMapping) {
        viewModelScope.launch {
            repository.setUnetChannelMapping(mapping)
        }
    }

    fun startModelPackDownload(urlOverride: String? = null) {
        val targetUrl = (urlOverride ?: modelPackUrl.value).trim()
        viewModelScope.launch {
            if (urlOverride != null) repository.setModelPackUrl(targetUrl)
            modelPackManager.downloadAndInstallFromUrl(targetUrl)
        }
    }

    fun cancelModelPackDownload() {
        modelPackManager.cancelDownload()
    }

    fun importLocalModelZip(uri: Uri) {
        viewModelScope.launch {
            modelPackManager.importLocalZip(uri)
        }
    }

    fun deleteCachedModels() {
        viewModelScope.launch {
            modelPackManager.deleteCachedModels()
        }
    }

    fun clearMessage() {
        _uiMessage.value = null
    }

    fun showMessage(msg: String) {
        _uiMessage.value = msg
    }

    fun analyzeImageUri(
        uri: Uri,
        onNavigateToProcessing: () -> Unit,
        onNavigateToReport: () -> Unit
    ) {
        onNavigateToProcessing()
        viewModelScope.launch {
            try {
                val bitmap = decodeUriToBitmap(uri)
                    ?: throw IllegalArgumentException("Could not decode selected ECG image.")
                val report = orchestrator.runFullPipeline(
                    sourceBitmap = bitmap,
                    config = scanConfig.value,
                    channelMapping = unetChannelMapping.value,
                    forcePreviewMode = false
                )
                _activeReport.value = report
                repository.saveReport(report)
                onNavigateToReport()
            } catch (e: Exception) {
                _uiMessage.value = e.message ?: "ECG scan analysis failed."
            }
        }
    }

    fun runPreviewMode(
        previewCase: SyntheticEcgGenerator.PreviewCase = SyntheticEcgGenerator.PreviewCase.ANTERIOR_STEMI,
        onNavigateToProcessing: () -> Unit,
        onNavigateToReport: () -> Unit
    ) {
        onNavigateToProcessing()
        viewModelScope.launch {
            try {
                val report = orchestrator.runPreviewShowcase(
                    previewCase = previewCase,
                    config = scanConfig.value,
                    channelMapping = unetChannelMapping.value
                )
                _activeReport.value = report
                repository.saveReport(report)
                onNavigateToReport()
            } catch (e: Exception) {
                _uiMessage.value = e.message ?: "Preview analysis failed."
            }
        }
    }

    fun openHistoryReport(
        scanId: String,
        onNavigateToReport: () -> Unit
    ) {
        viewModelScope.launch {
            val loaded = repository.loadFullReport(scanId)
            if (loaded != null) {
                _activeReport.value = loaded
                onNavigateToReport()
            } else {
                _uiMessage.value = "Saved scan data is no longer available on device."
            }
        }
    }

    fun deleteHistoryItem(scanId: String) {
        viewModelScope.launch {
            repository.deleteHistoryItem(scanId)
        }
    }

    fun reanalyzeActiveReportWithConfig(
        newConfig: EcgScanConfig,
        onNavigateToProcessing: () -> Unit,
        onNavigateToReport: () -> Unit
    ) {
        val current = _activeReport.value ?: return
        val path = current.sourceImagePath ?: return
        viewModelScope.launch {
            repository.setScanConfig(newConfig)
            onNavigateToProcessing()
            try {
                val bmp = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(path) }
                    ?: throw IllegalStateException("Original ECG image snapshot not found.")
                val report = orchestrator.runFullPipeline(
                    sourceBitmap = bmp,
                    config = newConfig,
                    channelMapping = unetChannelMapping.value,
                    forcePreviewMode = current.isPreviewMode && !modelPackState.value.isReady
                )
                _activeReport.value = report
                repository.saveReport(report)
                onNavigateToReport()
            } catch (e: Exception) {
                _uiMessage.value = e.message ?: "Re-analysis failed."
            }
        }
    }

    fun buildShareSummaryIntent(report: EcgDiagnosticReport): Intent {
        val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
            .format(Date(report.timestampMillis))
        val alertsBlock = if (report.criticalAlerts.isEmpty()) {
            "None detected"
        } else {
            report.criticalAlerts.joinToString("\n") { a ->
                "• [${a.confirmationType.badgeLabel}] ${a.title} — ${a.detail}"
            }
        }
        val positives = report.diagnoses.filter { it.isPositive }.take(8)
        val diagBlock = if (positives.isEmpty()) {
            "• No high-probability abnormalities above threshold"
        } else {
            positives.joinToString("\n") { d ->
                "• ${d.label}: Fused ${(d.fusedProb * 100).toInt()}% (Real ${(d.realTiledProb * 100).toInt()}% / Imputed ${(d.imputedProb * 100).toInt()}%)"
            }
        }
        val leadStBlock = report.intervals.leadMeasurements.joinToString(" | ") { lm ->
            val sign = if (lm.stDeviationMm >= 0f) "+" else ""
            "${lm.lead.label}:${sign}${String.format(Locale.US, "%.1f", lm.stDeviationMm)}mm"
        }

        val summaryText = buildString {
            appendLine("=== CardioLens 12-Lead Offline ECG Report ===")
            appendLine("Timestamp: $dateStr")
            appendLine("Mode: ${if (report.isPreviewMode) "Preview DSP Showcase" else "100% Offline LiteRT AI (${report.activeAccelerator})"}")
            appendLine("Calibration: ${report.calibration.badgeSummary} • Layout ${report.calibration.detectedLayout.shortLabel}")
            appendLine("Imputation Trust Score: ${report.trustReport.scorePercent}% (${report.trustReport.trustLevel.label})")
            appendLine()
            appendLine("--- Vitals & Clinical Intervals (0.05 Hz Real-Only) ---")
            appendLine("Heart Rate: ${report.intervals.heartRateBpm} bpm (${report.intervals.rrRegularity.label})")
            appendLine("Primary Rhythm: ${report.primaryRhythm}")
            appendLine("Urgency: ${report.overallUrgency.label}")
            appendLine("PR: ${report.intervals.prMs} ms | QRS: ${report.intervals.qrsMs} ms | QT: ${report.intervals.qtMs} ms")
            appendLine("QTc Bazett: ${report.intervals.qtcBazettMs} ms | QTc Fridericia: ${report.intervals.qtcFridericiaMs} ms")
            appendLine("Frontal QRS Axis: ${report.intervals.frontalAxisDeg}° (${report.intervals.axisClassification.label})")
            appendLine("Sokolow-Lyon: ${String.format(Locale.US, "%.2f", report.intervals.sokolowLyonMv)} mV | Cornell: ${String.format(Locale.US, "%.2f", report.intervals.cornellIndexMv)} mV")
            appendLine()
            appendLine("--- ST-Segment Deviations (J+40ms) ---")
            appendLine(leadStBlock)
            appendLine()
            appendLine("--- Priority Clinical Alerts ---")
            appendLine(alertsBlock)
            appendLine()
            appendLine("--- Detected AI Patterns (Dual-Pass Fusion) ---")
            appendLine(diagBlock)
            appendLine()
            appendLine("Disclaimer: Clinical decision support & educational review only; not a standalone medical diagnosis.")
        }

        return Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "CardioLens 12-Lead ECG Report (${report.intervals.heartRateBpm} bpm)")
            putExtra(Intent.EXTRA_TEXT, summaryText)
        }
    }

    private suspend fun decodeUriToBitmap(uri: Uri): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val source = ImageDecoder.createSource(appContext.contentResolver, uri)
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.isMutableRequired = false
                    // Keep high resolution up to 2400px wide while avoiding excessive OOM bitmaps
                    val maxDim = 2400
                    val w = info.size.width
                    val h = info.size.height
                    if (w > maxDim || h > maxDim) {
                        val scale = maxDim.toFloat() / maxOf(w, h)
                        decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
                    }
                }
            } else {
                appContext.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream)
                }
            }
        }.getOrNull()
    }
}
