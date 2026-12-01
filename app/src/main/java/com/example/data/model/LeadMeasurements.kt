package com.example.data.model

enum class TWaveStatus(val label: String) {
    UPRIGHT("Upright"),
    FLAT("Flattened"),
    INVERTED("Inverted"),
    HYPERACUTE("Hyperacute"),
    BIPHASIC("Biphasic")
}

enum class RhythmRegularity(val label: String) {
    REGULAR("Regular"),
    REGULARLY_IRREGULAR("Regularly Irregular"),
    IRREGULARLY_IRREGULAR("Irregularly Irregular")
}

enum class AxisClassification(val label: String) {
    NORMAL("Normal Axis"),
    LEFT_AXIS_DEVIATION("Left Axis Deviation"),
    RIGHT_AXIS_DEVIATION("Right Axis Deviation"),
    EXTREME_AXIS("Extreme / Northwest Axis")
}

data class LeadMeasurement(
    val lead: LeadName,
    val stDeviationMm: Float,
    val tWaveStatus: TWaveStatus,
    val hasPathologicalQ: Boolean,
    val rAmplitudeMv: Float,
    val sAmplitudeMv: Float,
    val observedFraction: Float,
    val isStAbnormal: Boolean
)

data class TerritorialStAlert(
    val territory: AnatomicalTerritory,
    val affectedLeads: List<LeadName>,
    val peakStDeviationMm: Float,
    val isElevation: Boolean,
    val isReciprocalLeftMain: Boolean = false,
    val description: String
)

data class ClinicalIntervals(
    val heartRateBpm: Int,
    val rrMeanMs: Int,
    val rrStdDevMs: Int,
    val rrRegularity: RhythmRegularity,
    val prMs: Int,
    val qrsMs: Int,
    val qtMs: Int,
    val qtcBazettMs: Int,
    val qtcFridericiaMs: Int,
    val frontalAxisDeg: Int,
    val axisClassification: AxisClassification,
    val sokolowLyonMv: Float,
    val cornellIndexMv: Float,
    val leadMeasurements: List<LeadMeasurement>,
    val territorialStAlerts: List<TerritorialStAlert>,
    val realRPeakIndicesLeadII: List<Int>
)
