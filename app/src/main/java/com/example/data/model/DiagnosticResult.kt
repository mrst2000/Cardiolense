package com.example.data.model

enum class UrgencyLevel(val label: String, val priority: Int) {
    CRITICAL("Critical — Immediate Review", 3),
    CAUTION("Caution — Verify Visually", 2),
    BORDERLINE("Borderline Findings", 1),
    NORMAL("Routine / Normal Limits", 0)
}

enum class AlertConfirmationType(val badgeLabel: String) {
    CONFIRMED_REAL_ALERT("CONFIRMED (REAL SIGNAL)"),
    IMPUTED_ONLY_VERIFY_VISUALLY("IMPUTED ONLY — VERIFY VISUALLY"),
    STANDARD_FINDING("AI FUSED FINDING")
}

enum class DiagnosisCategory(val displayName: String) {
    ALL("All"),
    ACUTE_ISCHEMIC("Acute & Ischemic"),
    RHYTHM("Rhythm"),
    CONDUCTION("Conduction"),
    HYPERTROPHY("Hypertrophy"),
    OTHER("Other")
}

enum class TrustLevel(val label: String, val weightForImputed: Float) {
    HIGH("High Trust", 0.80f),
    MEDIUM("Moderate Trust", 0.58f),
    LOW("Low Trust", 0.35f)
}

data class ImputationTrustReport(
    val scorePercent: Int,
    val trustLevel: TrustLevel,
    val medianRPeakErrorMs: Float,
    val amplitudeRatio: Float,
    val einthovenMaxResidualMv: Float,
    val summary: String
)

data class PatternDiagnosis(
    val index: Int,
    val label: String,
    val category: DiagnosisCategory,
    val isAcuteMiOrSt: Boolean,
    val threshold: Float,
    val realTiledProb: Float,
    val imputedProb: Float,
    val fusedProb: Float,
    val isPositive: Boolean,
    val confirmationType: AlertConfirmationType,
    val urgency: UrgencyLevel,
    val clinicalNote: String
)

data class CriticalAlertItem(
    val title: String,
    val territoryLabel: String,
    val detail: String,
    val confirmationType: AlertConfirmationType,
    val peakStMm: Float? = null
)

/**
 * Downsampled normalized trace points for rendering overlay directly on top of the scanned paper photo.
 * Each point is (xNorm 0..1, yNorm 0..1) inside the landscape paper bitmap.
 */
data class LeadOverlayTrace(
    val lead: LeadName,
    val xNorm: FloatArray,
    val yNorm: FloatArray,
    val displayTag: String = lead.label
)

/**
 * Compact downsampled raw U-Net probability maps (in-memory only, not persisted to history JSON)
 * for visual verification in WaveformViewer's Photo Trace Overlay debug toggles.
 */
data class UnetMaskPreview(
    val width: Int,
    val height: Int,
    val traceAlpha: ByteArray,
    val gridAlpha: ByteArray
)

data class EcgDiagnosticReport(
    val id: String,
    val timestampMillis: Long,
    val isPreviewMode: Boolean,
    val sourceImagePath: String?,
    val config: EcgScanConfig,
    val quality: QualityAssessment,
    val calibration: CalibrationReport,
    val intervals: ClinicalIntervals,
    val trustReport: ImputationTrustReport,
    val primaryRhythm: String,
    val overallUrgency: UrgencyLevel,
    val criticalAlerts: List<CriticalAlertItem>,
    val diagnoses: List<PatternDiagnosis>,
    val stageTimings: List<StageTiming>,
    val activeAccelerator: String,
    // Downsampled 10s waveforms (12 x 1000 @ 100 Hz) for smooth 60fps Compose Canvas rendering
    val displayWaveformsMv: List<FloatArray>,
    // Corresponding observed mask (12 x 1000: true = real observed paper trace, false = imputed)
    val displayObservedMask: List<BooleanArray>,
    // Normalized overlay traces in photo coordinates for Photo Trace Overlay inspection
    val overlayTraces: List<LeadOverlayTrace>,
    // Detected horizontal/tilted baseline row centers (normalized 0..1 at left & right photo edges)
    val detectedBaselineYNorm: FloatArray = FloatArray(0),
    val detectedBaselineRightYNorm: FloatArray = FloatArray(0),
    // In-memory compact preview of stitched U-Net trace & grid masks (after process_sparse_prob)
    val unetMaskPreview: UnetMaskPreview? = null
)

data class ScanHistoryItem(
    val id: String,
    val timestampMillis: Long,
    val heartRateBpm: Int,
    val primaryRhythm: String,
    val overallUrgency: UrgencyLevel,
    val layoutLabel: String,
    val isPreviewMode: Boolean,
    val topAlertSummary: String?,
    val trustScorePercent: Int
)
