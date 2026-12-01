package com.example.data.model

import org.json.JSONObject

data class ClassThresholdConfig(
    val index: Int,
    val label: String,
    val threshold: Float,
    val isAcuteMiSt: Boolean
)

/**
 * Complete 150-class ECGFounder clinical diagnosis taxonomy with calibrated fallback thresholds,
 * anatomical/clinical category routing, and concise clinical decision-support interpretations.
 */
object DefaultEcgLabels {

    val LABELS_150: List<String> = listOf(
        // 0..24: Acute MI, STEMI, OMI, ST-Segment & Acute Ischemia
        "ST-Elevation Myocardial Infarction (STEMI)",
        "Acute Anterior Myocardial Infarction",
        "Acute Anteroseptal Myocardial Infarction",
        "Acute Anterolateral Myocardial Infarction",
        "Acute Inferior Myocardial Infarction",
        "Acute Lateral Myocardial Infarction",
        "Acute Posterior Myocardial Infarction",
        "Acute Inferolateral Myocardial Infarction",
        "Acute Right Ventricular Infarction",
        "Left Main / Diffuse Subendocardial Ischemia",
        "Occlusion Myocardial Infarction (OMI)",
        "Non-ST Elevation Myocardial Infarction (NSTEMI)",
        "ST-Segment Elevation",
        "ST-Segment Depression",
        "Acute Myocardial Ischemia",
        "Hyperacute T Waves",
        "Wellens Syndrome Pattern",
        "De Winter ST-T Pattern",
        "Diffuse T-Wave Inversion",
        "Anterior T-Wave Inversion",
        "Inferior T-Wave Inversion",
        "Lateral T-Wave Inversion",
        "Non-Specific ST-T Abnormality",
        "Subendocardial Injury Pattern",
        "Acute Pericarditis ST Pattern",
        // 25..44: Prior / Chronic Infarction & Q-Waves
        "Old Anterior Myocardial Infarction",
        "Old Inferior Myocardial Infarction",
        "Old Lateral Myocardial Infarction",
        "Old Anteroseptal Myocardial Infarction",
        "Old Posterior Myocardial Infarction",
        "Pathological Q Waves (Anterior)",
        "Pathological Q Waves (Inferior)",
        "Pathological Q Waves (Lateral)",
        "Poor R-Wave Progression",
        "QS Complex in V1–V3",
        "Ventricular Aneurysm Pattern",
        "Early Repolarization Pattern",
        "J-Point Elevation (Benign)",
        "Biphasic T Waves",
        "Flattened T Waves",
        "Peaked T Waves (Hyperkalemia Suspect)",
        "Prominent U Waves (Hypokalemia Suspect)",
        "Digitalis Effect (Scooped ST)",
        "Osborn (J) Wave Pattern",
        "Brugada Type 1 Pattern",
        // 45..79: Cardiac Rhythms & Ectopy
        "Normal Sinus Rhythm",
        "Sinus Bradycardia",
        "Sinus Tachycardia",
        "Sinus Arrhythmia",
        "Atrial Fibrillation",
        "Atrial Fibrillation with Rapid Ventricular Response",
        "Atrial Fibrillation with Slow Ventricular Response",
        "Atrial Flutter",
        "Atrial Flutter with 2:1 Conduction",
        "Atrial Flutter with Variable Block",
        "Supraventricular Tachycardia (SVT)",
        "Atrial Tachycardia",
        "Multifocal Atrial Tachycardia",
        "Junctional Rhythm",
        "Accelerated Junctional Rhythm",
        "Junctional Tachycardia",
        "Idioventricular Rhythm",
        "Accelerated Idioventricular Rhythm",
        "Ventricular Tachycardia (VT)",
        "Polymorphic Ventricular Tachycardia",
        "Torsades de Pointes Pattern",
        "Ventricular Fibrillation",
        "Premature Ventricular Contraction (PVC)",
        "Frequent PVCs / Ventricular Bigeminy",
        "Ventricular Trigeminy",
        "Ventricular Couplet",
        "Multiform PVCs",
        "Premature Atrial Contraction (PAC)",
        "Blocked PAC",
        "Atrial Bigeminy",
        "Premature Junctional Contraction (PJC)",
        "Sinus Pause / Arrest",
        "Sinoatrial Exit Block",
        "Wandering Atrial Pacemaker",
        "Ectopic Atrial Rhythm",
        // 80..109: Conduction Blocks & Fascicular Delays
        "First-Degree AV Block",
        "Second-Degree AV Block Mobitz Type I (Wenckebach)",
        "Second-Degree AV Block Mobitz Type II",
        "High-Grade AV Block (2:1 or Greater)",
        "Third-Degree (Complete) AV Block",
        "AV Dissociation",
        "Left Bundle Branch Block (LBBB)",
        "Incomplete Left Bundle Branch Block",
        "Right Bundle Branch Block (RBBB)",
        "Incomplete Right Bundle Branch Block",
        "Left Anterior Fascicular Block (LAFB)",
        "Left Posterior Fascicular Block (LPFB)",
        "Bifascicular Block",
        "Trifascicular Block",
        "Intraventricular Conduction Delay (IVCD)",
        "Non-Specific Intraventricular Conduction Delay",
        "Wolff-Parkinson-White (WPW) Pattern",
        "Short PR Interval / Pre-Excitation",
        "Delta Wave Present",
        "Aberrant Ventricular Conduction",
        "Ashman Phenomenon",
        "Atrial Paced Rhythm",
        "Ventricular Paced Rhythm",
        "Dual-Chamber (AV Sequential) Paced Rhythm",
        "Biventricular (CRT) Paced Rhythm",
        "Pacemaker Malfunction / Failure to Capture",
        "Sgarbossa Criteria Positive in LBBB",
        "Modified Sgarbossa Positive",
        "RSR' Pattern in V1",
        "Fragmented QRS Complex",
        // 110..129: Chamber Hypertrophy, Enlargement & Axis
        "Left Ventricular Hypertrophy (LVH)",
        "LVH with Secondary Repolarization (Strain)",
        "Right Ventricular Hypertrophy (RVH)",
        "RVH with Strain Pattern",
        "Biventricular Hypertrophy",
        "Left Atrial Enlargement (P Mitrale)",
        "Right Atrial Enlargement (P Pulmonale)",
        "Biatrial Enlargement",
        "Left Axis Deviation (LAD)",
        "Right Axis Deviation (RAD)",
        "Extreme (Northwest) Axis Deviation",
        "Clockwise Electrical Rotation",
        "Counterclockwise Electrical Rotation",
        "Low QRS Voltage (Limb Leads)",
        "Low QRS Voltage (Diffuse)",
        "High Left Ventricular Voltage",
        "S1Q3T3 Pattern (RV Strain / PE Suspect)",
        "Right Ventricular Overload",
        "Pulmonary Disease ECG Pattern",
        "Electrical Alternans",
        // 130..149: Repolarization, Intervals, Technical & Misc
        "Prolonged QT / QTc Interval",
        "Borderline QTc Prolongation",
        "Short QT Interval",
        "Long QT Syndrome Pattern",
        "Brugada Type 2 / Saddleback Pattern",
        "Epsilon Wave (ARVC Suspect)",
        "Hypertrophic Cardiomyopathy (HCM) Pattern",
        "Takotsubo Cardiomyopathy Pattern",
        "Myocarditis Repolarization Pattern",
        "Acute Stroke / Cerebral T Waves",
        "Hypothermia ECG Pattern",
        "Lead Reversal (LA/RA Suspect)",
        "Dextrocardia Pattern",
        "Baseline Wander Artifact",
        "Muscle Tremor / EMG Artifact",
        "AC Powerline Interference",
        "Tall R Wave in V1",
        "Notched P Wave",
        "Borderline ECG",
        "Normal 12-Lead ECG"
    )

    private val ACUTE_KEYWORDS = listOf(
        "stemi", "myocardial infarction", "omi", "nstemi", "st-segment elevation",
        "st-segment depression", "st elevation", "st depression", "ischemia",
        "hyperacute", "wellens", "de winter", "subendocardial", "sgarbossa",
        "t-wave inversion", "pericarditis", "ventricular tachycardia",
        "ventricular fibrillation", "torsades", "complete) av block", "third-degree"
    )

    private val RHYTHM_KEYWORDS = listOf(
        "sinus", "fibrillation", "flutter", "tachycardia", "bradycardia",
        "junctional", "idioventricular", "pvc", "pac", "pjc", "bigeminy",
        "trigeminy", "couplet", "pause", "arrest", "wandering", "ectopic", "torsades"
    )

    private val CONDUCTION_KEYWORDS = listOf(
        "block", "lbbb", "rbbb", "lafb", "lpfb", "fascicular", "ivcd",
        "conduction", "wpw", "pre-excitation", "delta", "paced", "pacemaker",
        "dissociation", "sgarbossa", "rsr'", "fragmented", "pr interval"
    )

    private val HYPERTROPHY_KEYWORDS = listOf(
        "hypertrophy", "lvh", "rvh", "enlargement", "axis", "voltage",
        "strain", "rotation", "s1q3t3", "overload", "cardiomyopathy"
    )

    fun isAcuteMiOrStLabel(label: String): Boolean {
        val lower = label.lowercase()
        if (lower.startsWith("old ")) return false
        return ACUTE_KEYWORDS.any { lower.contains(it) }
    }

    fun categorize(label: String): DiagnosisCategory {
        val lower = label.lowercase()
        return when {
            isAcuteMiOrStLabel(label) || lower.contains("infarction") || lower.contains("q wave") ||
                lower.contains("t wave") || lower.contains("st-t") -> DiagnosisCategory.ACUTE_ISCHEMIC
            RHYTHM_KEYWORDS.any { lower.contains(it) } -> DiagnosisCategory.RHYTHM
            CONDUCTION_KEYWORDS.any { lower.contains(it) } -> DiagnosisCategory.CONDUCTION
            HYPERTROPHY_KEYWORDS.any { lower.contains(it) } -> DiagnosisCategory.HYPERTROPHY
            else -> DiagnosisCategory.OTHER
        }
    }

    fun defaultThresholdFor(label: String): Float {
        val lower = label.lowercase()
        return when {
            isAcuteMiOrStLabel(label) -> 0.28f // High-sensitivity threshold to prevent missed MI/ST
            lower.contains("ventricular") || lower.contains("av block") -> 0.35f
            lower.contains("atrial fibrillation") || lower.contains("flutter") -> 0.40f
            lower.contains("normal") -> 0.50f
            else -> 0.45f
        }
    }

    fun buildDefaultThresholds(labels: List<String> = LABELS_150): Map<String, ClassThresholdConfig> {
        return labels.mapIndexed { idx, label ->
            label to ClassThresholdConfig(
                index = idx,
                label = label,
                threshold = defaultThresholdFor(label),
                isAcuteMiSt = isAcuteMiOrStLabel(label)
            )
        }.toMap()
    }

    fun parseThresholdsJson(
        rawJson: String,
        labels: List<String>
    ): Map<String, ClassThresholdConfig> {
        val defaults = buildDefaultThresholds(labels).toMutableMap()
        return try {
            val root = JSONObject(rawJson)
            val keys = root.keys()
            while (keys.hasNext()) {
                val label = keys.next()
                val obj = root.optJSONObject(label) ?: continue
                val idx = obj.optInt("index", labels.indexOf(label).coerceAtLeast(0))
                val threshold = obj.optDouble("threshold", defaultThresholdFor(label).toDouble()).toFloat()
                    .coerceIn(0.05f, 0.95f)
                val isAcute = obj.optBoolean("is_acute_mi_st", isAcuteMiOrStLabel(label))
                defaults[label] = ClassThresholdConfig(idx, label, threshold, isAcute)
            }
            defaults
        } catch (_: Exception) {
            defaults
        }
    }

    fun clinicalNoteFor(label: String, isAcute: Boolean): String {
        val lower = label.lowercase()
        return when {
            lower.contains("stemi") || (lower.contains("acute") && lower.contains("infarction")) ->
                "High-priority ischemic elevation pattern. Correlate immediately with patient symptoms, serial 12-lead ECGs, and troponin."
            lower.contains("st-segment elevation") ->
                "Elevated J-point/ST segment detected relative to TP baseline. Differentiate acute coronary occlusion from pericarditis or early repolarization."
            lower.contains("st-segment depression") || lower.contains("subendocardial") ->
                "Horizontal or downsloping ST depression suggests subendocardial ischemia or reciprocal injury; evaluate contiguous and opposite territories."
            lower.contains("hyperacute") ->
                "Broad, tall, asymmetric T waves may represent hyperacute early phase of coronary occlusion before classic ST elevation."
            lower.contains("t-wave inversion") ->
                "Inverted T waves in contiguous leads warrant correlation for ischemia, Wellens evolution, LVH strain, or post-ischemic changes."
            lower.contains("atrial fibrillation") ->
                "Irregularly irregular RR intervals without discrete organized P waves. Assess ventricular rate, hemodynamic stability, and stroke risk."
            lower.contains("atrial flutter") ->
                "Organized atrial macro-reentry (~300 bpm) typically presenting with sawtooth F waves and fixed or variable AV block."
            lower.contains("lbbb") || lower.contains("left bundle") ->
                "Wide QRS (>=120 ms) with delayed left ventricular activation. Apply modified Sgarbossa criteria when evaluating suspected acute ischemia."
            lower.contains("rbbb") || lower.contains("right bundle") ->
                "Wide QRS (>=120 ms) with RSR' in V1–V3 and slurred S wave in I and V6. Verify secondary ST-T discordance."
            lower.contains("av block") ->
                "Delayed or interrupted atrioventricular conduction. Measure PR stability across the full rhythm strip to differentiate Mobitz I vs II or complete block."
            lower.contains("lvh") || lower.contains("left ventricular hypertrophy") ->
                "Elevated left ventricular voltage criteria (Sokolow-Lyon / Cornell). Cross-check calibrated paper gain (10 mm/mV vs 5 mm/mV)."
            lower.contains("long qt") || lower.contains("prolonged qt") ->
                "Prolonged repolarization (QTc Fridericia / Bazett). Review QT-prolonging medications and serum K+/Mg2+."
            lower.contains("normal sinus") || lower.contains("normal 12-lead") ->
                "Regular sinus rhythm (60–100 bpm) with physiological P-QRS-T progression and no significant ST-segment deviation."
            isAcute ->
                "Flagged under high-sensitivity acute cardiac safety rules. Visually verify calibrated paper tracing and clinical context."
            else ->
                "Pattern identified via dual-pass 12-lead ECG analysis. Cross-reference with measured intervals and lead morphology table."
        }
    }
}
