package com.example.data.model

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

private val Context.cardioDataStore: DataStore<Preferences> by preferencesDataStore(name = "cardiolens_prefs")

class ScanHistoryRepository(private val context: Context) {

    companion object {
        const val DEFAULT_MODEL_PACK_URL =
            "https://github.com/mrst2000/pulselens-models/releases/download/v1.0/pulselens_android_assets.zip"

        private val KEY_DARK_THEME = booleanPreferencesKey("dark_theme")
        private val KEY_MODEL_PACK_URL = stringPreferencesKey("model_pack_url")
        private val KEY_LAYOUT = stringPreferencesKey("paper_layout")
        private val KEY_SPEED = stringPreferencesKey("paper_speed")
        private val KEY_GAIN = stringPreferencesKey("paper_gain")
        private val KEY_UNET_TRACE_CH = intPreferencesKey("unet_trace_ch_v2")
        private val KEY_UNET_GRID_CH = intPreferencesKey("unet_grid_ch_v2")
        private val KEY_UNET_TEXT_CH = intPreferencesKey("unet_text_ch_v2")
        private val KEY_UNET_BG_CH = intPreferencesKey("unet_bg_ch_v2")
        private val KEY_UNET_AUTO_DETECT = booleanPreferencesKey("unet_auto_detect_v2")
        private const val MAX_HISTORY_ITEMS = 30
    }

    private val historyFile: File get() = File(context.filesDir, "scan_history.json")
    private val reportsDir: File get() = File(context.filesDir, "saved_reports").apply { mkdirs() }

    private val _history = MutableStateFlow<List<ScanHistoryItem>>(emptyList())
    val history: StateFlow<List<ScanHistoryItem>> = _history.asStateFlow()

    val darkThemeFlow: Flow<Boolean> = context.cardioDataStore.data.map { prefs ->
        prefs[KEY_DARK_THEME] ?: true
    }

    val modelPackUrlFlow: Flow<String> = context.cardioDataStore.data.map { prefs ->
        prefs[KEY_MODEL_PACK_URL] ?: DEFAULT_MODEL_PACK_URL
    }

    val scanConfigFlow: Flow<EcgScanConfig> = context.cardioDataStore.data.map { prefs ->
        val layout = runCatching { PaperLayout.valueOf(prefs[KEY_LAYOUT] ?: PaperLayout.LAYOUT_6X2.name) }
            .getOrDefault(PaperLayout.LAYOUT_6X2)
        val speed = runCatching { PaperSpeed.valueOf(prefs[KEY_SPEED] ?: PaperSpeed.MM25.name) }
            .getOrDefault(PaperSpeed.MM25)
        val gain = runCatching { PaperGain.valueOf(prefs[KEY_GAIN] ?: PaperGain.MM10.name) }
            .getOrDefault(PaperGain.MM10)
        EcgScanConfig(layout = layout, speed = speed, gain = gain)
    }

    val unetChannelMappingFlow: Flow<UnetChannelMapping> = context.cardioDataStore.data.map { prefs ->
        UnetChannelMapping(
            traceChannel = prefs[KEY_UNET_TRACE_CH] ?: 2,
            gridChannel = prefs[KEY_UNET_GRID_CH] ?: 0,
            textChannel = prefs[KEY_UNET_TEXT_CH] ?: 1,
            backgroundChannel = prefs[KEY_UNET_BG_CH] ?: 3,
            autoDetect = prefs[KEY_UNET_AUTO_DETECT] ?: false
        )
    }

    suspend fun setDarkTheme(enabled: Boolean) {
        context.cardioDataStore.edit { it[KEY_DARK_THEME] = enabled }
    }

    suspend fun setModelPackUrl(url: String) {
        context.cardioDataStore.edit { it[KEY_MODEL_PACK_URL] = url.trim() }
    }

    suspend fun setScanConfig(config: EcgScanConfig) {
        context.cardioDataStore.edit {
            it[KEY_LAYOUT] = config.layout.name
            it[KEY_SPEED] = config.speed.name
            it[KEY_GAIN] = config.gain.name
        }
    }

    suspend fun setUnetChannelMapping(mapping: UnetChannelMapping) {
        context.cardioDataStore.edit {
            it[KEY_UNET_TRACE_CH] = mapping.traceChannel
            it[KEY_UNET_GRID_CH] = mapping.gridChannel
            it[KEY_UNET_TEXT_CH] = mapping.textChannel
            it[KEY_UNET_BG_CH] = mapping.backgroundChannel
            it[KEY_UNET_AUTO_DETECT] = mapping.autoDetect
        }
    }

    suspend fun loadHistory() = withContext(Dispatchers.IO) {
        if (!historyFile.exists()) {
            _history.value = emptyList()
            return@withContext
        }
        val items = runCatching {
            val arr = JSONArray(historyFile.readText())
            (0 until arr.length()).mapNotNull { idx ->
                val obj = arr.optJSONObject(idx) ?: return@mapNotNull null
                ScanHistoryItem(
                    id = obj.getString("id"),
                    timestampMillis = obj.getLong("timestampMillis"),
                    heartRateBpm = obj.getInt("heartRateBpm"),
                    primaryRhythm = obj.getString("primaryRhythm"),
                    overallUrgency = runCatching {
                        UrgencyLevel.valueOf(obj.getString("overallUrgency"))
                    }.getOrDefault(UrgencyLevel.NORMAL),
                    layoutLabel = obj.optString("layoutLabel", "6x2"),
                    isPreviewMode = obj.optBoolean("isPreviewMode", false),
                    topAlertSummary = obj.optString("topAlertSummary", "").ifBlank { null },
                    trustScorePercent = obj.optInt("trustScorePercent", 90)
                )
            }
        }.getOrDefault(emptyList())
        _history.value = items
    }

    suspend fun saveReport(report: EcgDiagnosticReport) = withContext(Dispatchers.IO) {
        // Save full report JSON for instant reopening from Recent Scans
        runCatching {
            val reportFile = File(reportsDir, "${report.id}.json")
            reportFile.writeText(serializeReport(report).toString())
        }

        val item = ScanHistoryItem(
            id = report.id,
            timestampMillis = report.timestampMillis,
            heartRateBpm = report.intervals.heartRateBpm,
            primaryRhythm = report.primaryRhythm,
            overallUrgency = report.overallUrgency,
            layoutLabel = report.calibration.detectedLayout.shortLabel,
            isPreviewMode = report.isPreviewMode,
            topAlertSummary = report.criticalAlerts.firstOrNull()?.title,
            trustScorePercent = report.trustReport.scorePercent
        )

        val updated = (listOf(item) + _history.value.filterNot { it.id == item.id })
            .take(MAX_HISTORY_ITEMS)
        _history.value = updated
        persistHistoryList(updated)
    }

    suspend fun deleteHistoryItem(id: String) = withContext(Dispatchers.IO) {
        File(reportsDir, "$id.json").delete()
        val updated = _history.value.filterNot { it.id == id }
        _history.value = updated
        persistHistoryList(updated)
    }

    suspend fun loadFullReport(id: String): EcgDiagnosticReport? = withContext(Dispatchers.IO) {
        val file = File(reportsDir, "$id.json")
        if (!file.exists()) return@withContext null
        runCatching {
            deserializeReport(JSONObject(file.readText()))
        }.getOrNull()
    }

    private fun persistHistoryList(items: List<ScanHistoryItem>) {
        val arr = JSONArray()
        items.forEach { item ->
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("timestampMillis", item.timestampMillis)
                    put("heartRateBpm", item.heartRateBpm)
                    put("primaryRhythm", item.primaryRhythm)
                    put("overallUrgency", item.overallUrgency.name)
                    put("layoutLabel", item.layoutLabel)
                    put("isPreviewMode", item.isPreviewMode)
                    put("topAlertSummary", item.topAlertSummary ?: "")
                    put("trustScorePercent", item.trustScorePercent)
                }
            )
        }
        historyFile.writeText(arr.toString())
    }

    private fun serializeReport(report: EcgDiagnosticReport): JSONObject {
        return JSONObject().apply {
            put("id", report.id)
            put("timestampMillis", report.timestampMillis)
            put("isPreviewMode", report.isPreviewMode)
            put("sourceImagePath", report.sourceImagePath ?: "")
            put("layout", report.config.layout.name)
            put("speed", report.config.speed.name)
            put("gain", report.config.gain.name)
            put("primaryRhythm", report.primaryRhythm)
            put("overallUrgency", report.overallUrgency.name)
            put("activeAccelerator", report.activeAccelerator)

            put("quality", JSONObject().apply {
                put("sharpnessVariance", report.quality.sharpnessVariance.toDouble())
                put("glareFraction", report.quality.glareFraction.toDouble())
                put("wasRotatedToLandscape", report.quality.wasRotatedToLandscape)
                put("isBlurry", report.quality.isBlurry)
                put("isOverexposed", report.quality.isOverexposed)
                put("summaryMessage", report.quality.summaryMessage)
            })

            put("calibration", JSONObject().apply {
                put("pixelsPerMmX", report.calibration.pixelsPerMmX.toDouble())
                put("pixelsPerMmY", report.calibration.pixelsPerMmY.toDouble())
                put("gridSpacingConfidence", report.calibration.gridSpacingConfidence.toDouble())
                put("calibrationPulseDetected", report.calibration.calibrationPulseDetected)
                put("pulseHeightMm", report.calibration.pulseHeightMm.toDouble())
                put("pulseWidthMm", report.calibration.pulseWidthMm.toDouble())
                put("disagreementPercent", report.calibration.disagreementPercent.toDouble())
                put("hasCalibrationWarning", report.calibration.hasCalibrationWarning)
                put("detectedLayout", report.calibration.detectedLayout.name)
                put("badgeSummary", report.calibration.badgeSummary)
            })

            put("intervals", JSONObject().apply {
                put("heartRateBpm", report.intervals.heartRateBpm)
                put("rrMeanMs", report.intervals.rrMeanMs)
                put("rrStdDevMs", report.intervals.rrStdDevMs)
                put("rrRegularity", report.intervals.rrRegularity.name)
                put("prMs", report.intervals.prMs)
                put("qrsMs", report.intervals.qrsMs)
                put("qtMs", report.intervals.qtMs)
                put("qtcBazettMs", report.intervals.qtcBazettMs)
                put("qtcFridericiaMs", report.intervals.qtcFridericiaMs)
                put("frontalAxisDeg", report.intervals.frontalAxisDeg)
                put("axisClassification", report.intervals.axisClassification.name)
                put("sokolowLyonMv", report.intervals.sokolowLyonMv.toDouble())
                put("cornellIndexMv", report.intervals.cornellIndexMv.toDouble())

                val leadArr = JSONArray()
                report.intervals.leadMeasurements.forEach { lm ->
                    leadArr.put(JSONObject().apply {
                        put("lead", lm.lead.name)
                        put("stDeviationMm", lm.stDeviationMm.toDouble())
                        put("tWaveStatus", lm.tWaveStatus.name)
                        put("hasPathologicalQ", lm.hasPathologicalQ)
                        put("rAmplitudeMv", lm.rAmplitudeMv.toDouble())
                        put("sAmplitudeMv", lm.sAmplitudeMv.toDouble())
                        put("observedFraction", lm.observedFraction.toDouble())
                        put("isStAbnormal", lm.isStAbnormal)
                    })
                }
                put("leadMeasurements", leadArr)

                val stArr = JSONArray()
                report.intervals.territorialStAlerts.forEach { st ->
                    stArr.put(JSONObject().apply {
                        put("territory", st.territory.name)
                        put("affectedLeads", JSONArray(st.affectedLeads.map { it.name }))
                        put("peakStDeviationMm", st.peakStDeviationMm.toDouble())
                        put("isElevation", st.isElevation)
                        put("isReciprocalLeftMain", st.isReciprocalLeftMain)
                        put("description", st.description)
                    })
                }
                put("territorialStAlerts", stArr)
            })

            put("trustReport", JSONObject().apply {
                put("scorePercent", report.trustReport.scorePercent)
                put("trustLevel", report.trustReport.trustLevel.name)
                put("medianRPeakErrorMs", report.trustReport.medianRPeakErrorMs.toDouble())
                put("amplitudeRatio", report.trustReport.amplitudeRatio.toDouble())
                put("einthovenMaxResidualMv", report.trustReport.einthovenMaxResidualMv.toDouble())
                put("summary", report.trustReport.summary)
            })

            val alertsArr = JSONArray()
            report.criticalAlerts.forEach { a ->
                alertsArr.put(JSONObject().apply {
                    put("title", a.title)
                    put("territoryLabel", a.territoryLabel)
                    put("detail", a.detail)
                    put("confirmationType", a.confirmationType.name)
                    if (a.peakStMm != null) put("peakStMm", a.peakStMm.toDouble())
                })
            }
            put("criticalAlerts", alertsArr)

            val diagArr = JSONArray()
            report.diagnoses.forEach { d ->
                diagArr.put(JSONObject().apply {
                    put("index", d.index)
                    put("label", d.label)
                    put("category", d.category.name)
                    put("isAcuteMiOrSt", d.isAcuteMiOrSt)
                    put("threshold", d.threshold.toDouble())
                    put("realTiledProb", d.realTiledProb.toDouble())
                    put("imputedProb", d.imputedProb.toDouble())
                    put("fusedProb", d.fusedProb.toDouble())
                    put("isPositive", d.isPositive)
                    put("confirmationType", d.confirmationType.name)
                    put("urgency", d.urgency.name)
                    put("clinicalNote", d.clinicalNote)
                })
            }
            put("diagnoses", diagArr)

            val timingArr = JSONArray()
            report.stageTimings.forEach { t ->
                timingArr.put(JSONObject().apply {
                    put("stage", t.stage.name)
                    put("durationMs", t.durationMs)
                    put("acceleratorUsed", t.acceleratorUsed)
                })
            }
            put("stageTimings", timingArr)

            val wfArr = JSONArray()
            report.displayWaveformsMv.forEach { leadData ->
                val a = JSONArray()
                for (v in leadData) a.put(Math.round(v * 1000f) / 1000.0)
                wfArr.put(a)
            }
            put("displayWaveformsMv", wfArr)

            val maskArr = JSONArray()
            report.displayObservedMask.forEach { leadMask ->
                val sb = StringBuilder(leadMask.size)
                for (b in leadMask) sb.append(if (b) '1' else '0')
                maskArr.put(sb.toString())
            }
            put("displayObservedMask", maskArr)

            val overlayArr = JSONArray()
            report.overlayTraces.forEach { tr ->
                overlayArr.put(JSONObject().apply {
                    put("lead", tr.lead.name)
                    val xs = JSONArray()
                    val ys = JSONArray()
                    for (i in tr.xNorm.indices) {
                        xs.put(Math.round(tr.xNorm[i] * 10000f) / 10000.0)
                        ys.put(Math.round(tr.yNorm[i] * 10000f) / 10000.0)
                    }
                    put("x", xs)
                    put("y", ys)
                })
            }
            put("overlayTraces", overlayArr)
        }
    }

    private fun deserializeReport(obj: JSONObject): EcgDiagnosticReport {
        val qObj = obj.getJSONObject("quality")
        val quality = QualityAssessment(
            sharpnessVariance = qObj.getDouble("sharpnessVariance").toFloat(),
            glareFraction = qObj.getDouble("glareFraction").toFloat(),
            wasRotatedToLandscape = qObj.getBoolean("wasRotatedToLandscape"),
            isBlurry = qObj.getBoolean("isBlurry"),
            isOverexposed = qObj.getBoolean("isOverexposed"),
            summaryMessage = qObj.getString("summaryMessage")
        )

        val cObj = obj.getJSONObject("calibration")
        val calibration = CalibrationReport(
            pixelsPerMmX = cObj.getDouble("pixelsPerMmX").toFloat(),
            pixelsPerMmY = cObj.getDouble("pixelsPerMmY").toFloat(),
            gridSpacingConfidence = cObj.getDouble("gridSpacingConfidence").toFloat(),
            calibrationPulseDetected = cObj.getBoolean("calibrationPulseDetected"),
            pulseHeightMm = cObj.getDouble("pulseHeightMm").toFloat(),
            pulseWidthMm = cObj.getDouble("pulseWidthMm").toFloat(),
            disagreementPercent = cObj.getDouble("disagreementPercent").toFloat(),
            hasCalibrationWarning = cObj.getBoolean("hasCalibrationWarning"),
            detectedLayout = PaperLayout.valueOf(cObj.getString("detectedLayout")),
            badgeSummary = cObj.getString("badgeSummary")
        )

        val iObj = obj.getJSONObject("intervals")
        val lmArr = iObj.getJSONArray("leadMeasurements")
        val leadMeasurements = (0 until lmArr.length()).map { idx ->
            val lm = lmArr.getJSONObject(idx)
            LeadMeasurement(
                lead = LeadName.valueOf(lm.getString("lead")),
                stDeviationMm = lm.getDouble("stDeviationMm").toFloat(),
                tWaveStatus = TWaveStatus.valueOf(lm.getString("tWaveStatus")),
                hasPathologicalQ = lm.getBoolean("hasPathologicalQ"),
                rAmplitudeMv = lm.getDouble("rAmplitudeMv").toFloat(),
                sAmplitudeMv = lm.getDouble("sAmplitudeMv").toFloat(),
                observedFraction = lm.getDouble("observedFraction").toFloat(),
                isStAbnormal = lm.getBoolean("isStAbnormal")
            )
        }
        val stArr = iObj.getJSONArray("territorialStAlerts")
        val stAlerts = (0 until stArr.length()).map { idx ->
            val st = stArr.getJSONObject(idx)
            val lArr = st.getJSONArray("affectedLeads")
            val leads = (0 until lArr.length()).map { LeadName.valueOf(lArr.getString(it)) }
            TerritorialStAlert(
                territory = AnatomicalTerritory.valueOf(st.getString("territory")),
                affectedLeads = leads,
                peakStDeviationMm = st.getDouble("peakStDeviationMm").toFloat(),
                isElevation = st.getBoolean("isElevation"),
                isReciprocalLeftMain = st.optBoolean("isReciprocalLeftMain", false),
                description = st.getString("description")
            )
        }
        val intervals = ClinicalIntervals(
            heartRateBpm = iObj.getInt("heartRateBpm"),
            rrMeanMs = iObj.getInt("rrMeanMs"),
            rrStdDevMs = iObj.getInt("rrStdDevMs"),
            rrRegularity = RhythmRegularity.valueOf(iObj.getString("rrRegularity")),
            prMs = iObj.getInt("prMs"),
            qrsMs = iObj.getInt("qrsMs"),
            qtMs = iObj.getInt("qtMs"),
            qtcBazettMs = iObj.getInt("qtcBazettMs"),
            qtcFridericiaMs = iObj.getInt("qtcFridericiaMs"),
            frontalAxisDeg = iObj.getInt("frontalAxisDeg"),
            axisClassification = AxisClassification.valueOf(iObj.getString("axisClassification")),
            sokolowLyonMv = iObj.getDouble("sokolowLyonMv").toFloat(),
            cornellIndexMv = iObj.getDouble("cornellIndexMv").toFloat(),
            leadMeasurements = leadMeasurements,
            territorialStAlerts = stAlerts,
            realRPeakIndicesLeadII = emptyList()
        )

        val tObj = obj.getJSONObject("trustReport")
        val trustReport = ImputationTrustReport(
            scorePercent = tObj.getInt("scorePercent"),
            trustLevel = TrustLevel.valueOf(tObj.getString("trustLevel")),
            medianRPeakErrorMs = tObj.getDouble("medianRPeakErrorMs").toFloat(),
            amplitudeRatio = tObj.getDouble("amplitudeRatio").toFloat(),
            einthovenMaxResidualMv = tObj.getDouble("einthovenMaxResidualMv").toFloat(),
            summary = tObj.getString("summary")
        )

        val alertsArr = obj.getJSONArray("criticalAlerts")
        val criticalAlerts = (0 until alertsArr.length()).map { idx ->
            val a = alertsArr.getJSONObject(idx)
            CriticalAlertItem(
                title = a.getString("title"),
                territoryLabel = a.getString("territoryLabel"),
                detail = a.getString("detail"),
                confirmationType = AlertConfirmationType.valueOf(a.getString("confirmationType")),
                peakStMm = if (a.has("peakStMm")) a.getDouble("peakStMm").toFloat() else null
            )
        }

        val diagArr = obj.getJSONArray("diagnoses")
        val diagnoses = (0 until diagArr.length()).map { idx ->
            val d = diagArr.getJSONObject(idx)
            PatternDiagnosis(
                index = d.getInt("index"),
                label = d.getString("label"),
                category = DiagnosisCategory.valueOf(d.getString("category")),
                isAcuteMiOrSt = d.getBoolean("isAcuteMiOrSt"),
                threshold = d.getDouble("threshold").toFloat(),
                realTiledProb = d.getDouble("realTiledProb").toFloat(),
                imputedProb = d.getDouble("imputedProb").toFloat(),
                fusedProb = d.getDouble("fusedProb").toFloat(),
                isPositive = d.getBoolean("isPositive"),
                confirmationType = AlertConfirmationType.valueOf(d.getString("confirmationType")),
                urgency = UrgencyLevel.valueOf(d.getString("urgency")),
                clinicalNote = d.getString("clinicalNote")
            )
        }

        val timingArr = obj.getJSONArray("stageTimings")
        val timings = (0 until timingArr.length()).map { idx ->
            val t = timingArr.getJSONObject(idx)
            StageTiming(
                stage = PipelineStage.valueOf(t.getString("stage")),
                durationMs = t.getLong("durationMs"),
                acceleratorUsed = t.getString("acceleratorUsed")
            )
        }

        val wfArr = obj.getJSONArray("displayWaveformsMv")
        val waveforms = (0 until wfArr.length()).map { idx ->
            val a = wfArr.getJSONArray(idx)
            FloatArray(a.length()) { a.getDouble(it).toFloat() }
        }

        val maskArr = obj.getJSONArray("displayObservedMask")
        val masks = (0 until maskArr.length()).map { idx ->
            val str = maskArr.getString(idx)
            BooleanArray(str.length) { str[it] == '1' }
        }

        val overlayArr = obj.optJSONArray("overlayTraces") ?: JSONArray()
        val overlays = (0 until overlayArr.length()).map { idx ->
            val o = overlayArr.getJSONObject(idx)
            val xs = o.getJSONArray("x")
            val ys = o.getJSONArray("y")
            LeadOverlayTrace(
                lead = LeadName.valueOf(o.getString("lead")),
                xNorm = FloatArray(xs.length()) { xs.getDouble(it).toFloat() },
                yNorm = FloatArray(ys.length()) { ys.getDouble(it).toFloat() }
            )
        }

        return EcgDiagnosticReport(
            id = obj.getString("id"),
            timestampMillis = obj.getLong("timestampMillis"),
            isPreviewMode = obj.optBoolean("isPreviewMode", false),
            sourceImagePath = obj.optString("sourceImagePath", "").ifBlank { null },
            config = EcgScanConfig(
                layout = PaperLayout.valueOf(obj.getString("layout")),
                speed = PaperSpeed.valueOf(obj.getString("speed")),
                gain = PaperGain.valueOf(obj.getString("gain"))
            ),
            quality = quality,
            calibration = calibration,
            intervals = intervals,
            trustReport = trustReport,
            primaryRhythm = obj.getString("primaryRhythm"),
            overallUrgency = UrgencyLevel.valueOf(obj.getString("overallUrgency")),
            criticalAlerts = criticalAlerts,
            diagnoses = diagnoses,
            stageTimings = timings,
            activeAccelerator = obj.optString("activeAccelerator", "CPU"),
            displayWaveformsMv = waveforms,
            displayObservedMask = masks,
            overlayTraces = overlays
        )
    }
}
