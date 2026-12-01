package com.example.dsp

import com.example.data.model.AlertConfirmationType
import com.example.data.model.AnatomicalTerritory
import com.example.data.model.ClassThresholdConfig
import com.example.data.model.ClinicalIntervals
import com.example.data.model.CriticalAlertItem
import com.example.data.model.DefaultEcgLabels
import com.example.data.model.DiagnosisCategory
import com.example.data.model.ImputationTrustReport
import com.example.data.model.PatternDiagnosis
import com.example.data.model.RhythmRegularity
import com.example.data.model.UrgencyLevel
import kotlin.math.max

/**
 * Pure Kotlin Stage 5 Asymmetric Clinical Safety Fusion Engine:
 * Combines Dual-Pass ECGFounder probabilities (`P_imputed` from Pass A and `P_real_tiled` from Pass B)
 * with Stage 3 Real-Only 0.05 Hz ST-segment/voltage measurements and Stage 4 Imputation Trust:
 *
 * - Acute MI / STEMI / OMI / ST Elevation / ST Depression / Hyperacute T / Acute Ischemia:
 *   * If `P_real_tiled >= threshold` OR Real-Only 0.05 Hz ST Engine triggers -> `CONFIRMED_REAL_ALERT` (Crimson).
 *   * If ONLY `P_imputed >= threshold` while real pass & ST engine are silent -> `IMPUTED_ONLY_VERIFY_VISUALLY` (Amber).
 * - Rhythm & Conduction:
 *   * Trust-weighted blend: `w * P_imputed + (1 - w) * P_real_tiled` (w = 0.80 High, 0.58 Med, 0.35 Low).
 * - Hypertrophy / Chronic Morphology:
 *   * 50/50 blend cross-referenced with calibrated real Sokolow-Lyon / Cornell voltage & Q-wave checks.
 */
object ClinicalFusionEngine {

    data class FusionOutput(
        val primaryRhythm: String,
        val overallUrgency: UrgencyLevel,
        val criticalAlerts: List<CriticalAlertItem>,
        val diagnoses: List<PatternDiagnosis>
    )

    fun fuse(
        labels: List<String>,
        thresholds: Map<String, ClassThresholdConfig>,
        pImputed: FloatArray,
        pRealTiled: FloatArray,
        intervals: ClinicalIntervals,
        trustReport: ImputationTrustReport
    ): FusionOutput {
        val count = minOf(labels.size, pImputed.size, pRealTiled.size)
        val stAlerts = intervals.territorialStAlerts
        val hasRealStElev = stAlerts.any { it.isElevation }
        val hasRealStDep = stAlerts.any { !it.isElevation }
        val hasRealLeftMain = stAlerts.any { it.isReciprocalLeftMain }
        val hasLvhVoltage = intervals.sokolowLyonMv >= 3.5f || intervals.cornellIndexMv >= 2.4f
        val hasAnyPathQ = intervals.leadMeasurements.any { it.hasPathologicalQ }

        val diagnoses = mutableListOf<PatternDiagnosis>()
        val criticalAlerts = mutableListOf<CriticalAlertItem>()

        // Always surface Real-Only 0.05 Hz Territorial ST-Segment Engine Alerts first (zero imputed data!)
        for (st in stAlerts) {
            val title = when {
                st.isReciprocalLeftMain -> "Left Main / Diffuse Subendocardial Ischemia"
                st.isElevation -> "${st.territory.displayName} ST-Elevation (STEMI Criteria)"
                else -> "${st.territory.displayName} ST-Segment Depression (Ischemia)"
            }
            criticalAlerts += CriticalAlertItem(
                title = title,
                territoryLabel = "${st.territory.displayName} (${st.affectedLeads.joinToString(", ") { it.label }})",
                detail = st.description + " • Verified on 0.05 Hz real paper trace",
                confirmationType = AlertConfirmationType.CONFIRMED_REAL_ALERT,
                peakStMm = st.peakStDeviationMm
            )
        }

        val wImputed = trustReport.trustLevel.weightForImputed

        for (i in 0 until count) {
            val label = labels[i]
            val cfg = thresholds[label]
            val thr = cfg?.threshold ?: DefaultEcgLabels.defaultThresholdFor(label)
            val isAcute = cfg?.isAcuteMiSt ?: DefaultEcgLabels.isAcuteMiOrStLabel(label)
            val category = DefaultEcgLabels.categorize(label)

            val pImp = pImputed[i].coerceIn(0f, 1f)
            val pReal = pRealTiled[i].coerceIn(0f, 1f)
            val lower = label.lowercase()

            // Determine whether Stage 3 Real-Only ST Engine directly corroborates this acute label
            val realStEngineTriggersThis = when {
                !isAcute -> false
                lower.contains("left main") || lower.contains("subendocardial") -> hasRealLeftMain || hasRealStDep
                lower.contains("anterior") || lower.contains("anteroseptal") ->
                    stAlerts.any { it.territory == AnatomicalTerritory.ANTERIOR_SEPTAL && it.isElevation }
                lower.contains("inferior") ->
                    stAlerts.any { it.territory == AnatomicalTerritory.INFERIOR && it.isElevation }
                lower.contains("lateral") ->
                    stAlerts.any { it.territory == AnatomicalTerritory.LATERAL && it.isElevation }
                lower.contains("stemi") || lower.contains("st-segment elevation") || lower.contains("omi") ->
                    hasRealStElev
                lower.contains("st-segment depression") || lower.contains("nstemi") || lower.contains("ischemia") ->
                    hasRealStDep || hasRealStElev
                else -> false
            }

            val fusedProb: Float
            val isPositive: Boolean
            val confirmType: AlertConfirmationType
            val urgency: UrgencyLevel

            when {
                isAcute -> {
                    val realPositive = pReal >= thr || realStEngineTriggersThis
                    val impPositive = pImp >= thr
                    fusedProb = if (realStEngineTriggersThis) {
                        max(max(pReal, pImp), (thr + 0.38f).coerceAtMost(0.96f))
                    } else if (realPositive) {
                        max(pReal, 0.55f * pReal + 0.45f * pImp)
                    } else {
                        0.35f * pReal + 0.65f * pImp
                    }

                    when {
                        realPositive -> {
                            isPositive = true
                            confirmType = AlertConfirmationType.CONFIRMED_REAL_ALERT
                            urgency = UrgencyLevel.CRITICAL
                        }
                        impPositive -> {
                            isPositive = true
                            confirmType = AlertConfirmationType.IMPUTED_ONLY_VERIFY_VISUALLY
                            urgency = UrgencyLevel.CAUTION
                        }
                        else -> {
                            isPositive = false
                            confirmType = AlertConfirmationType.STANDARD_FINDING
                            urgency = UrgencyLevel.NORMAL
                        }
                    }
                }

                category == DiagnosisCategory.RHYTHM || category == DiagnosisCategory.CONDUCTION -> {
                    fusedProb = (wImputed * pImp + (1f - wImputed) * pReal).coerceIn(0f, 1f)
                    isPositive = fusedProb >= thr
                    confirmType = AlertConfirmationType.STANDARD_FINDING
                    urgency = when {
                        !isPositive -> UrgencyLevel.NORMAL
                        lower.contains("ventricular tachycardia") || lower.contains("fibrillation") ||
                            lower.contains("third-degree") || lower.contains("complete) av block") -> UrgencyLevel.CRITICAL
                        lower.contains("normal sinus") -> UrgencyLevel.NORMAL
                        lower.contains("atrial fibrillation") || lower.contains("flutter") ||
                            lower.contains("mobitz") || lower.contains("lbbb") -> UrgencyLevel.CAUTION
                        else -> UrgencyLevel.BORDERLINE
                    }
                }

                category == DiagnosisCategory.HYPERTROPHY || lower.startsWith("old ") || lower.contains("q wave") -> {
                    var avg = 0.50f * pImp + 0.50f * pReal
                    // Cross-reference with calibrated real voltage / Q-wave criteria
                    if (lower.contains("lvh") || lower.contains("left ventricular hypertrophy")) {
                        if (hasLvhVoltage) avg = max(avg, thr + 0.14f).coerceAtMost(0.95f)
                        else avg *= 0.85f
                    }
                    if (lower.contains("q wave") && hasAnyPathQ) {
                        avg = max(avg, thr + 0.12f).coerceAtMost(0.92f)
                    }
                    fusedProb = avg.coerceIn(0f, 1f)
                    isPositive = fusedProb >= thr
                    confirmType = AlertConfirmationType.STANDARD_FINDING
                    urgency = if (isPositive) UrgencyLevel.BORDERLINE else UrgencyLevel.NORMAL
                }

                else -> {
                    fusedProb = (0.50f * pImp + 0.50f * pReal).coerceIn(0f, 1f)
                    isPositive = fusedProb >= thr
                    confirmType = AlertConfirmationType.STANDARD_FINDING
                    urgency = when {
                        !isPositive || lower.contains("normal") -> UrgencyLevel.NORMAL
                        lower.contains("prolonged qt") || lower.contains("long qt") -> UrgencyLevel.CAUTION
                        else -> UrgencyLevel.BORDERLINE
                    }
                }
            }

            diagnoses += PatternDiagnosis(
                index = i,
                label = label,
                category = category,
                isAcuteMiOrSt = isAcute,
                threshold = thr,
                realTiledProb = pReal,
                imputedProb = pImp,
                fusedProb = fusedProb,
                isPositive = isPositive,
                confirmationType = confirmType,
                urgency = urgency,
                clinicalNote = DefaultEcgLabels.clinicalNoteFor(label, isAcute)
            )
        }

        // Add AI-detected acute or critical alerts that aren't already represented by the ST Engine
        val existingTitlesLower = criticalAlerts.map { it.title.lowercase() }
        diagnoses
            .filter {
                it.isPositive && (
                    it.confirmationType == AlertConfirmationType.CONFIRMED_REAL_ALERT ||
                        it.confirmationType == AlertConfirmationType.IMPUTED_ONLY_VERIFY_VISUALLY ||
                        it.urgency == UrgencyLevel.CRITICAL
                    )
            }
            .sortedByDescending { it.fusedProb }
            .take(5)
            .forEach { diag ->
                val dup = existingTitlesLower.any { existing ->
                    existing.contains("stemi") && diag.label.lowercase().contains("stemi") ||
                        existing.contains("anterior") && diag.label.lowercase().contains("anterior")
                }
                if (!dup) {
                    val detailText = if (diag.confirmationType == AlertConfirmationType.IMPUTED_ONLY_VERIFY_VISUALLY) {
                        "Flagged on imputed pass (${(diag.imputedProb * 100).toInt()}%) while real-only pass was ${(diag.realTiledProb * 100).toInt()}%. Inspect original paper leads directly."
                    } else {
                        "Dual-pass confirmed (Real ${(diag.realTiledProb * 100).toInt()}% • Imputed ${(diag.imputedProb * 100).toInt()}%). ${diag.clinicalNote}"
                    }
                    criticalAlerts += CriticalAlertItem(
                        title = diag.label,
                        territoryLabel = diag.category.displayName,
                        detail = detailText,
                        confirmationType = diag.confirmationType
                    )
                }
            }

        // Sort all 150 patterns by: Positive first -> Urgency priority -> Acute flag -> Fused probability
        val sortedDiagnoses = diagnoses.sortedWith(
            compareByDescending<PatternDiagnosis> { it.isPositive }
                .thenByDescending { it.urgency.priority }
                .thenByDescending { it.isAcuteMiOrSt }
                .thenByDescending { it.fusedProb }
        )

        val primaryRhythm = resolvePrimaryRhythm(sortedDiagnoses, intervals)

        val overallUrgency = when {
            criticalAlerts.any { it.confirmationType == AlertConfirmationType.CONFIRMED_REAL_ALERT } -> UrgencyLevel.CRITICAL
            sortedDiagnoses.any { it.isPositive && it.urgency == UrgencyLevel.CRITICAL } -> UrgencyLevel.CRITICAL
            criticalAlerts.any { it.confirmationType == AlertConfirmationType.IMPUTED_ONLY_VERIFY_VISUALLY } -> UrgencyLevel.CAUTION
            sortedDiagnoses.any { it.isPositive && it.urgency == UrgencyLevel.CAUTION } -> UrgencyLevel.CAUTION
            sortedDiagnoses.any { it.isPositive && it.urgency == UrgencyLevel.BORDERLINE } -> UrgencyLevel.BORDERLINE
            else -> UrgencyLevel.NORMAL
        }

        return FusionOutput(
            primaryRhythm = primaryRhythm,
            overallUrgency = overallUrgency,
            criticalAlerts = criticalAlerts.distinctBy { it.title }.take(6),
            diagnoses = sortedDiagnoses
        )
    }

    private fun resolvePrimaryRhythm(
        sortedDiagnoses: List<PatternDiagnosis>,
        intervals: ClinicalIntervals
    ): String {
        val topRhythm = sortedDiagnoses.firstOrNull {
            it.isPositive && it.category == DiagnosisCategory.RHYTHM && !it.label.lowercase().contains("pvc") &&
                !it.label.lowercase().contains("pac")
        }
        if (topRhythm != null) return topRhythm.label

        return when {
            intervals.rrRegularity == RhythmRegularity.IRREGULARLY_IRREGULAR -> "Atrial Fibrillation (Suspect)"
            intervals.heartRateBpm < 60 -> "Sinus Bradycardia"
            intervals.heartRateBpm > 100 -> "Sinus Tachycardia"
            else -> "Normal Sinus Rhythm"
        }
    }
}
