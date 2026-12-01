package com.example.dsp

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import com.example.data.model.EcgScanConfig
import com.example.data.model.LeadName
import com.example.data.model.PaperLayout
import kotlin.math.exp

/**
 * Pure Kotlin synthetic 12-lead ECG generator for Graceful Emulator / Preview Mode.
 * Produces a genuine calibrated pink-grid 6x2 paper ECG bitmap (with printed 1 mV square pulse,
 * lead labels, and physiological P-QRS-T morphology) PLUS ground-truth calibrated 12x5000 signals
 * so that Preview Mode executes the ENTIRE real DSP, calibration, ST-segment, Imputation Shield,
 * and Dual-Pass Clinical Fusion pipeline end-to-end.
 */
object SyntheticEcgGenerator {

    enum class PreviewCase(val displayName: String, val subtitle: String) {
        ANTERIOR_STEMI(
            "Anterior-Septal STEMI (6x2)",
            "84 bpm • +2.6 mm V1–V4 ST elevation + reciprocal inferior depression"
        ),
        NORMAL_SINUS(
            "Normal Sinus Rhythm (6x2)",
            "72 bpm • Normal intervals, normal axis, isoelectric ST segments"
        )
    }

    data class SyntheticEcgBundle(
        val paperBitmap: Bitmap,
        val clean12LeadMv: Array<FloatArray>,
        val caseType: PreviewCase
    )

    fun generate(
        caseType: PreviewCase = PreviewCase.ANTERIOR_STEMI,
        config: EcgScanConfig = EcgScanConfig()
    ): SyntheticEcgBundle {
        val fs = 500
        val totalSamples = 5000 // 10 seconds @ 500 Hz
        val heartRate = if (caseType == PreviewCase.ANTERIOR_STEMI) 84f else 72f
        val rrSec = 60f / heartRate

        // Generate 12 physiologically consistent leads obeying Einthoven & Goldberger laws
        val leads = Array(12) { FloatArray(totalSamples) }

        // Lead I & Lead II primary limb generators
        val stI = if (caseType == PreviewCase.ANTERIOR_STEMI) 0.06f else 0.0f
        val stII = if (caseType == PreviewCase.ANTERIOR_STEMI) -0.09f else 0.0f

        leads[LeadName.I.index] = synthLead(
            totalSamples = totalSamples,
            fs = fs,
            rrSec = rrSec,
            pAmp = 0.09f,
            qAmp = -0.05f,
            rAmp = 0.82f,
            sAmp = -0.10f,
            stOffsetMv = stI,
            tAmp = 0.24f
        )
        leads[LeadName.II.index] = synthLead(
            totalSamples = totalSamples,
            fs = fs,
            rrSec = rrSec,
            pAmp = 0.14f,
            qAmp = -0.06f,
            rAmp = 1.15f,
            sAmp = -0.14f,
            stOffsetMv = stII,
            tAmp = if (caseType == PreviewCase.ANTERIOR_STEMI) 0.14f else 0.30f
        )

        // Exact Einthoven & Goldberger limb derivations
        for (t in 0 until totalSamples) {
            val l1 = leads[LeadName.I.index][t]
            val l2 = leads[LeadName.II.index][t]
            val l3 = l2 - l1
            leads[LeadName.III.index][t] = l3
            leads[LeadName.AVR.index][t] = -(l1 + l2) * 0.5f
            leads[LeadName.AVL.index][t] = (l1 - l3) * 0.5f
            leads[LeadName.AVF.index][t] = (l2 + l3) * 0.5f
        }

        // Precordial leads V1..V6
        if (caseType == PreviewCase.ANTERIOR_STEMI) {
            // Classic Anterior-Septal STEMI: marked tombstone ST elevation in V1-V4 (+1.8 to +2.8 mm)
            leads[LeadName.V1.index] = synthLead(totalSamples, fs, rrSec, 0.05f, -0.04f, 0.24f, -0.82f, 0.19f, 0.32f, wideT = true)
            leads[LeadName.V2.index] = synthLead(totalSamples, fs, rrSec, 0.06f, -0.05f, 0.42f, -0.95f, 0.28f, 0.48f, wideT = true)
            leads[LeadName.V3.index] = synthLead(totalSamples, fs, rrSec, 0.07f, -0.06f, 0.72f, -0.58f, 0.26f, 0.46f, wideT = true)
            leads[LeadName.V4.index] = synthLead(totalSamples, fs, rrSec, 0.08f, -0.08f, 1.12f, -0.32f, 0.18f, 0.36f, wideT = true)
            leads[LeadName.V5.index] = synthLead(totalSamples, fs, rrSec, 0.08f, -0.07f, 1.25f, -0.15f, 0.07f, 0.28f)
            leads[LeadName.V6.index] = synthLead(totalSamples, fs, rrSec, 0.07f, -0.06f, 1.05f, -0.08f, 0.02f, 0.22f)
        } else {
            // Normal Sinus precordial R-wave progression V1 -> V6 with flat isoelectric ST
            leads[LeadName.V1.index] = synthLead(totalSamples, fs, rrSec, 0.04f, 0.0f, 0.25f, -0.85f, 0.01f, 0.08f)
            leads[LeadName.V2.index] = synthLead(totalSamples, fs, rrSec, 0.06f, 0.0f, 0.55f, -0.92f, 0.02f, 0.22f)
            leads[LeadName.V3.index] = synthLead(totalSamples, fs, rrSec, 0.07f, -0.03f, 0.92f, -0.55f, 0.01f, 0.28f)
            leads[LeadName.V4.index] = synthLead(totalSamples, fs, rrSec, 0.08f, -0.05f, 1.32f, -0.28f, 0.0f, 0.32f)
            leads[LeadName.V5.index] = synthLead(totalSamples, fs, rrSec, 0.08f, -0.06f, 1.24f, -0.14f, 0.0f, 0.29f)
            leads[LeadName.V6.index] = synthLead(totalSamples, fs, rrSec, 0.07f, -0.05f, 1.04f, -0.08f, 0.0f, 0.24f)
        }

        val bitmap = renderCalibratedPaperEcg(
            leads = leads,
            config = config.copy(layout = if (config.layout == PaperLayout.AUTO) PaperLayout.LAYOUT_6X2 else config.layout)
        )

        return SyntheticEcgBundle(
            paperBitmap = bitmap,
            clean12LeadMv = leads,
            caseType = caseType
        )
    }

    private fun synthLead(
        totalSamples: Int,
        fs: Int,
        rrSec: Float,
        pAmp: Float,
        qAmp: Float,
        rAmp: Float,
        sAmp: Float,
        stOffsetMv: Float,
        tAmp: Float,
        wideT: Boolean = false
    ): FloatArray {
        val out = FloatArray(totalSamples)
        for (i in 0 until totalSamples) {
            val tSec = i.toFloat() / fs
            val phase = (tSec + 0.18f) % rrSec // beat cycle phase in seconds
            // R-peak anchored at 0.30 s inside each cycle
            val dt = phase - 0.30f

            // Gaussian morphological components (P, Q, R, S, ST dome, T)
            val pWave = pAmp * gauss(dt, -0.155f, 0.022f)
            val qWave = qAmp * gauss(dt, -0.032f, 0.0085f)
            val rWave = rAmp * gauss(dt, 0.0f, 0.0115f)
            val sWave = sAmp * gauss(dt, 0.028f, 0.010f)
            // Elevated/depressed ST shelf spanning J-point (+0.045s) through T-wave onset (+0.16s)
            val stShelf = stOffsetMv * gauss(dt, 0.098f, 0.052f)
            val tWidth = if (wideT) 0.058f else 0.042f
            val tWave = tAmp * gauss(dt, 0.215f, tWidth)

            out[i] = pWave + qWave + rWave + sWave + stShelf + tWave
        }
        return out
    }

    private fun gauss(x: Float, mu: Float, sigma: Float): Float {
        val z = (x - mu) / sigma
        return exp(-0.5f * z * z)
    }

    /**
     * Renders a crisp landscape 1600x1080 clinical pink-grid paper ECG sheet with 1 mV square
     * calibration pulses and dark thermal ink traces.
     */
    private fun renderCalibratedPaperEcg(
        leads: Array<FloatArray>,
        config: EcgScanConfig
    ): Bitmap {
        val w = 1600
        val h = 1080
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        // Warm clinical ECG paper background
        canvas.drawColor(Color.rgb(255, 246, 246))

        // 1 mm = 6 px -> 5 mm major box = 30 px
        val pxPerMm = 6f
        val minorPaint = Paint().apply {
            color = Color.rgb(248, 206, 212)
            strokeWidth = 1f
        }
        val majorPaint = Paint().apply {
            color = Color.rgb(228, 146, 160)
            strokeWidth = 2f
        }

        var x = 0f
        var idx = 0
        while (x <= w) {
            canvas.drawLine(x, 0f, x, h.toFloat(), if (idx % 5 == 0) majorPaint else minorPaint)
            x += pxPerMm
            idx++
        }
        var y = 0f
        idx = 0
        while (y <= h) {
            canvas.drawLine(0f, y, w.toFloat(), y, if (idx % 5 == 0) majorPaint else minorPaint)
            y += pxPerMm
            idx++
        }

        val tracePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(22, 26, 36)
            style = Paint.Style.STROKE
            strokeWidth = 3.2f
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(42, 48, 62)
            textSize = 24f
            isFakeBoldText = true
        }

        val pxPerMv = pxPerMm * config.gain.mmPerMv // 60 px per mV at 10 mm/mV
        val sheetLeft = w * 0.08f
        val sheetRight = w * 0.96f
        val sheetTop = h * 0.08f
        val sheetBottom = h * 0.94f
        val usableW = sheetRight - sheetLeft
        val usableH = sheetBottom - sheetTop

        // Draw 1 mV square calibration pulses in the left margin (5 mm wide x 10 mm tall @ 25 mm/s, 10 mm/mV)
        val pulseW = pxPerMm * (config.speed.mmPerSec * 0.2f)
        val pulseH = pxPerMv
        val rowCount = if (config.layout == PaperLayout.LAYOUT_3X4) 4 else 6
        val rowH = usableH / rowCount

        for (r in 0 until rowCount) {
            val baseY = sheetTop + (r + 0.56f) * rowH
            val pStart = sheetLeft - pulseW - 22f
            val path = Path().apply {
                moveTo(pStart - 12f, baseY)
                lineTo(pStart, baseY)
                lineTo(pStart, baseY - pulseH)
                lineTo(pStart + pulseW, baseY - pulseH)
                lineTo(pStart + pulseW, baseY)
                lineTo(pStart + pulseW + 12f, baseY)
            }
            canvas.drawPath(path, tracePaint)
        }

        if (config.layout == PaperLayout.LAYOUT_3X4) {
            val colW = usableW / 4f
            val grid = arrayOf(
                arrayOf(LeadName.I, LeadName.AVR, LeadName.V1, LeadName.V4),
                arrayOf(LeadName.II, LeadName.AVL, LeadName.V2, LeadName.V5),
                arrayOf(LeadName.III, LeadName.AVF, LeadName.V3, LeadName.V6)
            )
            for (r in 0 until 3) {
                val baseY = sheetTop + (r + 0.56f) * rowH
                for (c in 0 until 4) {
                    val lead = grid[r][c]
                    val x0 = sheetLeft + c * colW
                    val x1 = x0 + colW
                    drawSignalSegment(canvas, leads[lead.index], c * 1250, (c + 1) * 1250, x0, x1, baseY, pxPerMv, tracePaint)
                    canvas.drawText(lead.label, x0 + 8f, baseY - 38f, labelPaint)
                }
            }
            // Bottom 10s Lead II rhythm strip
            val ryBase = sheetTop + 3.56f * rowH
            drawSignalSegment(canvas, leads[LeadName.II.index], 0, 5000, sheetLeft, sheetRight, ryBase, pxPerMv, tracePaint)
            canvas.drawText("II (Rhythm)", sheetLeft + 8f, ryBase - 38f, labelPaint)
        } else {
            // 6x2 layout
            val midX = sheetLeft + usableW * 0.5f
            for (r in 0 until 6) {
                val baseY = sheetTop + (r + 0.56f) * rowH
                val limb = LeadName.fromIndex(r)
                val prec = LeadName.fromIndex(r + 6)
                drawSignalSegment(canvas, leads[limb.index], 0, 2500, sheetLeft, midX, baseY, pxPerMv, tracePaint)
                canvas.drawText(limb.label, sheetLeft + 8f, baseY - 32f, labelPaint)

                drawSignalSegment(canvas, leads[prec.index], 2500, 5000, midX, sheetRight, baseY, pxPerMv, tracePaint)
                canvas.drawText(prec.label, midX + 8f, baseY - 32f, labelPaint)
            }
        }

        return bmp
    }

    private fun drawSignalSegment(
        canvas: Canvas,
        data: FloatArray,
        sampleStart: Int,
        sampleEnd: Int,
        xStart: Float,
        xEnd: Float,
        baselineY: Float,
        pxPerMv: Float,
        paint: Paint
    ) {
        val path = Path()
        val count = (sampleEnd - sampleStart).coerceAtLeast(2)
        val step = 2 // 250 Hz draw resolution for crisp vector paper trace
        var started = false
        var i = 0
        while (i < count) {
            val sIdx = (sampleStart + i).coerceIn(0, data.lastIndex)
            val x = xStart + (i.toFloat() / (count - 1)) * (xEnd - xStart)
            val y = baselineY - data[sIdx] * pxPerMv
            if (!started) {
                path.moveTo(x, y)
                started = true
            } else {
                path.lineTo(x, y)
            }
            i += step
        }
        canvas.drawPath(path, paint)
    }
}
