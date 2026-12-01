package com.example.data.model

enum class PaperLayout(val displayName: String, val shortLabel: String) {
    AUTO("Auto Detect", "Auto"),
    LAYOUT_6X2("6x2 (5s/lead)", "6x2"),
    LAYOUT_3X4("3x4 + Rhythm", "3x4")
}

enum class PaperSpeed(val mmPerSec: Float, val displayName: String) {
    MM25(25f, "25 mm/s"),
    MM50(50f, "50 mm/s")
}

enum class PaperGain(val mmPerMv: Float, val displayName: String) {
    MM10(10f, "10 mm/mV"),
    MM5(5f, "5 mm/mV")
}

data class EcgScanConfig(
    val layout: PaperLayout = PaperLayout.LAYOUT_6X2,
    val speed: PaperSpeed = PaperSpeed.MM25,
    val gain: PaperGain = PaperGain.MM10
)

enum class LeadName(
    val index: Int,
    val label: String,
    val territory: AnatomicalTerritory,
    val isLimbLead: Boolean
) {
    I(0, "I", AnatomicalTerritory.LATERAL, true),
    II(1, "II", AnatomicalTerritory.INFERIOR, true),
    III(2, "III", AnatomicalTerritory.INFERIOR, true),
    AVR(3, "aVR", AnatomicalTerritory.LEFT_MAIN_RECIPROCAL, true),
    AVL(4, "aVL", AnatomicalTerritory.LATERAL, true),
    AVF(5, "aVF", AnatomicalTerritory.INFERIOR, true),
    V1(6, "V1", AnatomicalTerritory.ANTERIOR_SEPTAL, false),
    V2(7, "V2", AnatomicalTerritory.ANTERIOR_SEPTAL, false),
    V3(8, "V3", AnatomicalTerritory.ANTERIOR_SEPTAL, false),
    V4(9, "V4", AnatomicalTerritory.ANTERIOR_SEPTAL, false),
    V5(10, "V5", AnatomicalTerritory.LATERAL, false),
    V6(11, "V6", AnatomicalTerritory.LATERAL, false);

    companion object {
        val ordered: List<LeadName> = entries
        fun fromIndex(idx: Int): LeadName = entries[idx.coerceIn(0, 11)]
    }
}

enum class AnatomicalTerritory(val displayName: String, val leadsDescription: String) {
    ANTERIOR_SEPTAL("Anterior-Septal", "V1–V4"),
    LATERAL("Lateral", "I, aVL, V5–V6"),
    INFERIOR("Inferior", "II, III, aVF"),
    LEFT_MAIN_RECIPROCAL("Left Main / Reciprocal", "aVR")
}

data class UnetChannelMapping(
    val traceChannel: Int = 2,
    val gridChannel: Int = 0,
    val textChannel: Int = 1,
    val backgroundChannel: Int = 3,
    val autoDetect: Boolean = false
)

data class QualityAssessment(
    val sharpnessVariance: Float,
    val glareFraction: Float,
    val wasRotatedToLandscape: Boolean,
    val isBlurry: Boolean,
    val isOverexposed: Boolean,
    val summaryMessage: String
) {
    val hasWarning: Boolean get() = isBlurry || isOverexposed
}

data class CalibrationReport(
    val pixelsPerMmX: Float,
    val pixelsPerMmY: Float,
    val gridSpacingConfidence: Float,
    val calibrationPulseDetected: Boolean,
    val pulseHeightMm: Float,
    val pulseWidthMm: Float,
    val disagreementPercent: Float,
    val hasCalibrationWarning: Boolean,
    val detectedLayout: PaperLayout,
    val badgeSummary: String
)

enum class PipelineStage(val stepNumber: Int, val title: String, val subtitle: String) {
    STAGE_1_PREP(
        1,
        "Document Flattening & Quality Gate",
        "Orientation verification, Laplacian focus check & glare analysis"
    ),
    STAGE_2_UNET(
        2,
        "Letterboxed U-Net + High-Res Ink Extraction",
        "Single-pass 1024px U-Net, 1800px ink refinement, tilted baselines & 500 Hz tracking"
    ),
    STAGE_3_REAL_DSP(
        3,
        "0.05 Hz Real-Signal ST & Interval Analysis",
        "Zero-imputed diagnostic J+40ms ST deviations, intervals, axis & R-peak tiling"
    ),
    STAGE_4_IMPUTE(
        4,
        "Truth-Anchored ImputeECG Shield",
        "10s reconstruction, Einthoven physics lock & cross-lead temporal sync check"
    ),
    STAGE_5_FOUNDER(
        5,
        "Dual-Pass ECGFounder 150-Pattern Scan",
        "0.5–50 Hz pass on anchored & real-tiled tensors with asymmetric MI safety fusion"
    )
}

data class StageTiming(
    val stage: PipelineStage,
    val durationMs: Long,
    val acceleratorUsed: String
)

data class PipelineProgress(
    val isRunning: Boolean = false,
    val currentStage: PipelineStage = PipelineStage.STAGE_1_PREP,
    val completedStages: Set<PipelineStage> = emptySet(),
    val detailMessage: String = "",
    val elapsedMs: Long = 0L,
    val activeAccelerator: String = "CPU",
    val isPreviewMode: Boolean = false,
    val errorMessage: String? = null
)

data class ModelFileStatus(
    val fileName: String,
    val displayName: String,
    val expectedDescription: String,
    val isPresent: Boolean,
    val source: String,
    val sizeBytes: Long
) {
    val sizeMbFormatted: String
        get() = if (sizeBytes <= 0L) "Not installed" else String.format("%.1f MB", sizeBytes / (1024f * 1024f))
}

data class ModelPackState(
    val isReady: Boolean = false,
    val files: List<ModelFileStatus> = emptyList(),
    val isDownloading: Boolean = false,
    val isExtracting: Boolean = false,
    val downloadProgress: Float = 0f,
    val downloadedMb: Float = 0f,
    val totalMb: Float = 0f,
    val statusMessage: String = "Offline AI pack not yet installed",
    val errorMessage: String? = null,
    val activeAccelerator: String = "GPU (Auto CPU Fallback)",
    val lastTimings: List<StageTiming> = emptyList()
)
