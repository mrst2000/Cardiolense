package com.example.ui.screens

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.data.model.EcgDiagnosticReport
import com.example.data.model.LeadName
import com.example.data.model.UnetMaskPreview
import com.example.ui.theme.CardioTheme
import java.io.File
import kotlin.math.roundToInt

/**
 * Interactive Pinch-to-Zoom & Pan Waveform & Photo Trace Overlay Inspector:
 * - Mode 0 ("Digital 12-Lead Grid"): Clinical millimeter ECG grid showing all 12 leads,
 *   distinguishing Real Recorded Segments (solid luminous cyan) from Imputed Segments (dashed violet).
 * - Mode 1 ("Photo Trace Overlay"): Digitized cyan traces rendered directly over the user's scanned
 *   paper ECG photo with toggleable `Extracted Trace`, `U-Net Ink Mask` (neon green ch2 heatmap),
 *   `U-Net Grid Mask` (magenta ch0 heatmap), detected row baseline markers, lead labels, and opacity slider.
 */
@Composable
fun WaveformViewer(
    report: EcgDiagnosticReport,
    modifier: Modifier = Modifier
) {
    val colors = CardioTheme.colors
    var selectedTab by remember { mutableIntStateOf(0) } // 0 = Digital 12-Lead Grid, 1 = Photo Overlay
    var overlayOpacity by remember { mutableFloatStateOf(0.85f) }
    var showExtractedTrace by remember { mutableStateOf(true) }
    var showUnetInkMask by remember { mutableStateOf(false) }
    var showUnetGridMask by remember { mutableStateOf(false) }
    var zoomScale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }

    val sourceImageBitmap = remember(report.sourceImagePath) {
        val path = report.sourceImagePath ?: return@remember null
        val file = File(path)
        if (!file.exists()) return@remember null
        runCatching { BitmapFactory.decodeFile(path)?.asImageBitmap() }.getOrNull()
    }

    // Build cached RGBA heatmaps from in-memory UnetMaskPreview once for smooth 60fps zoom/pan
    val inkMaskBitmap = remember(report.unetMaskPreview) {
        report.unetMaskPreview?.let { buildHeatmapBitmap(it, isGrid = false) }
    }
    val gridMaskBitmap = remember(report.unetMaskPreview) {
        report.unetMaskPreview?.let { buildHeatmapBitmap(it, isGrid = true) }
    }

    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, colors.cardBorder),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header row + Reset zoom
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Interactive Waveform Inspector",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Pinch to zoom (${String.format("%.1fx", zoomScale)}) & drag to inspect J-point",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = {
                        zoomScale = 1f
                        panOffset = Offset.Zero
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("waveform_reset_zoom_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.CenterFocusStrong,
                        contentDescription = "Reset zoom and pan",
                        tint = colors.medicalTeal
                    )
                }
            }

            // Segmented mode toggle (custom inner Row with icon = {} prevents M3 checkmark/label overlap)
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = selectedTab == 0,
                    onClick = {
                        selectedTab = 0
                        zoomScale = 1f
                        panOffset = Offset.Zero
                    },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    icon = {},
                    modifier = Modifier.testTag("waveform_tab_digital")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.GridOn,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "12-Lead Grid",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                SegmentedButton(
                    selected = selectedTab == 1,
                    onClick = {
                        selectedTab = 1
                        zoomScale = 1f
                        panOffset = Offset.Zero
                    },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    icon = {},
                    modifier = Modifier.testTag("waveform_tab_overlay")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Layers,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Photo Overlay",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Photo Overlay Debug Layer Toggle Chips
            if (selectedTab == 1) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = showExtractedTrace,
                        onClick = { showExtractedTrace = !showExtractedTrace },
                        label = { Text("Extracted Trace", maxLines = 1) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = colors.medicalTealContainer,
                            selectedLabelColor = colors.medicalTeal
                        ),
                        modifier = Modifier.testTag("overlay_chip_extracted_trace")
                    )
                    FilterChip(
                        selected = showUnetInkMask,
                        onClick = { showUnetInkMask = !showUnetInkMask },
                        enabled = inkMaskBitmap != null,
                        label = { Text("U-Net Ink Mask", maxLines = 1) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Color(0xFF0A3A22),
                            selectedLabelColor = Color(0xFF39FF14)
                        ),
                        modifier = Modifier.testTag("overlay_chip_unet_ink")
                    )
                    FilterChip(
                        selected = showUnetGridMask,
                        onClick = { showUnetGridMask = !showUnetGridMask },
                        enabled = gridMaskBitmap != null,
                        label = { Text("U-Net Grid Mask", maxLines = 1) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Color(0xFF3E1238),
                            selectedLabelColor = Color(0xFFFF4FD8)
                        ),
                        modifier = Modifier.testTag("overlay_chip_unet_grid")
                    )
                }
            }

            // Interactive Canvas viewport
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(320.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .clipToBounds()
                    .background(colors.ecgGridBg)
                    .pointerInput(selectedTab) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val newScale = (zoomScale * zoom).coerceIn(1f, 4.5f)
                            zoomScale = newScale
                            if (newScale <= 1.01f) {
                                panOffset = Offset.Zero
                            } else {
                                val maxX = (size.width * (newScale - 1f)) * 0.55f
                                val maxY = (size.height * (newScale - 1f)) * 0.55f
                                panOffset = Offset(
                                    x = (panOffset.x + pan.x).coerceIn(-maxX, maxX),
                                    y = (panOffset.y + pan.y).coerceIn(-maxY, maxY)
                                )
                            }
                        }
                    }
            ) {
                if (selectedTab == 0) {
                    Digital12LeadGridCanvas(
                        report = report,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer(
                                scaleX = zoomScale,
                                scaleY = zoomScale,
                                translationX = panOffset.x,
                                translationY = panOffset.y
                            )
                    )
                } else {
                    PhotoTraceOverlayCanvas(
                        report = report,
                        photoBitmap = sourceImageBitmap,
                        inkMaskBitmap = if (showUnetInkMask) inkMaskBitmap else null,
                        gridMaskBitmap = if (showUnetGridMask) gridMaskBitmap else null,
                        showExtractedTrace = showExtractedTrace,
                        overlayOpacity = overlayOpacity,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer(
                                scaleX = zoomScale,
                                scaleY = zoomScale,
                                translationX = panOffset.x,
                                translationY = panOffset.y
                            )
                    )
                }
            }

            // Footer controls: Legend (Digital) or Opacity Slider (Photo Overlay)
            if (selectedTab == 0) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LegendDot(color = colors.medicalTeal, label = "Real Recorded Signal (Solid)")
                    LegendDot(color = colors.imputedViolet, label = "ImputeECG Reconstructed (Dashed)")
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Overlay Opacity",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Slider(
                        value = overlayOpacity,
                        onValueChange = { overlayOpacity = it },
                        valueRange = 0f..1f,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("overlay_opacity_slider"),
                        colors = SliderDefaults.colors(
                            thumbColor = colors.medicalTeal,
                            activeTrackColor = colors.medicalTeal
                        )
                    )
                    Text(
                        text = "${(overlayOpacity * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.medicalTeal
                    )
                }
            }
        }
    }
}

private fun buildHeatmapBitmap(preview: UnetMaskPreview, isGrid: Boolean): ImageBitmap? {
    val w = preview.width
    val h = preview.height
    if (w <= 0 || h <= 0) return null
    val src = if (isGrid) preview.gridAlpha else preview.traceAlpha
    if (src.size < w * h) return null

    val pixels = IntArray(w * h)
    // Neon green (#39FF14) for U-Net Ink Mask, Magenta (#FF38D4) for U-Net Grid Mask
    val rgb = if (isGrid) 0x00FF38D4 else 0x0039FF14
    for (i in pixels.indices) {
        val raw = src[i].toInt() and 0xFF
        val alpha = if (raw < 22) 0 else ((raw * 0.82f).roundToInt()).coerceIn(0, 220)
        pixels[i] = (alpha shl 24) or rgb
    }
    return runCatching {
        Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888).asImageBitmap()
    }.getOrNull()
}

@Composable
private fun LegendDot(color: Color, label: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(color)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun Digital12LeadGridCanvas(
    report: EcgDiagnosticReport,
    modifier: Modifier = Modifier
) {
    val colors = CardioTheme.colors
    val labelTextColor = MaterialTheme.colorScheme.onSurface.toArgb()

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height

        // 1. Millimeter grid (minor & 5 mm major lines)
        val minorPx = (w / 72f).coerceIn(6f, 18f)
        var gx = 0f
        var idx = 0
        while (gx <= w) {
            drawLine(
                color = if (idx % 5 == 0) colors.ecgGridMajor else colors.ecgGridMinor,
                start = Offset(gx, 0f),
                end = Offset(gx, h),
                strokeWidth = if (idx % 5 == 0) 1.3f else 0.65f
            )
            gx += minorPx
            idx++
        }
        var gy = 0f
        idx = 0
        while (gy <= h) {
            drawLine(
                color = if (idx % 5 == 0) colors.ecgGridMajor else colors.ecgGridMinor,
                start = Offset(0f, gy),
                end = Offset(w, gy),
                strokeWidth = if (idx % 5 == 0) 1.3f else 0.65f
            )
            gy += minorPx
            idx++
        }

        val pad = 8.dp.toPx()
        val midX = w * 0.5f
        drawLine(
            color = colors.cardBorder.copy(alpha = 0.8f),
            start = Offset(midX, pad),
            end = Offset(midX, h - pad),
            strokeWidth = 1.2f
        )

        val rowH = (h - 2 * pad) / 6f
        val dashedEffect = PathEffect.dashPathEffect(floatArrayOf(9f, 6f), 0f)
        val labelPaint = android.graphics.Paint().apply {
            color = labelTextColor
            textSize = 10.dp.toPx()
            isAntiAlias = true
            isFakeBoldText = true
        }

        for (row in 0 until 6) {
            val baseY = pad + (row + 0.56f) * rowH
            val mvScale = (rowH * 0.30f)

            drawLeadWaveforms(
                leadIdx = row,
                report = report,
                xStart = pad,
                xEnd = midX - pad * 0.6f,
                baseY = baseY,
                mvScale = mvScale,
                realColor = colors.medicalTeal,
                imputedColor = colors.imputedViolet.copy(alpha = 0.85f),
                dashedEffect = dashedEffect,
                labelPaint = labelPaint
            )

            drawLeadWaveforms(
                leadIdx = row + 6,
                report = report,
                xStart = midX + pad * 0.6f,
                xEnd = w - pad,
                baseY = baseY,
                mvScale = mvScale,
                realColor = colors.medicalTeal,
                imputedColor = colors.imputedViolet.copy(alpha = 0.85f),
                dashedEffect = dashedEffect,
                labelPaint = labelPaint
            )
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawLeadWaveforms(
    leadIdx: Int,
    report: EcgDiagnosticReport,
    xStart: Float,
    xEnd: Float,
    baseY: Float,
    mvScale: Float,
    realColor: Color,
    imputedColor: Color,
    dashedEffect: PathEffect,
    labelPaint: android.graphics.Paint
) {
    val samples = report.displayWaveformsMv.getOrNull(leadIdx) ?: return
    val mask = report.displayObservedMask.getOrNull(leadIdx) ?: return
    val n = samples.size.coerceAtLeast(2)
    val spanW = (xEnd - xStart).coerceAtLeast(1f)
    val leadLabel = LeadName.fromIndex(leadIdx).label

    drawContext.canvas.nativeCanvas.drawText(leadLabel, xStart + 4f, baseY - mvScale * 0.9f, labelPaint)

    var i = 0
    while (i < n - 1) {
        val isReal = mask[i]
        val path = Path()
        val x0 = xStart + (i.toFloat() / (n - 1)) * spanW
        val y0 = baseY - samples[i].coerceIn(-2.2f, 2.2f) * mvScale
        path.moveTo(x0, y0)

        var j = i + 1
        while (j < n && mask[j] == isReal) {
            val x = xStart + (j.toFloat() / (n - 1)) * spanW
            val y = baseY - samples[j].coerceIn(-2.2f, 2.2f) * mvScale
            path.lineTo(x, y)
            j++
        }
        if (j < n) {
            val x = xStart + (j.toFloat() / (n - 1)) * spanW
            val y = baseY - samples[j].coerceIn(-2.2f, 2.2f) * mvScale
            path.lineTo(x, y)
        }

        drawPath(
            path = path,
            color = if (isReal) realColor else imputedColor,
            style = Stroke(
                width = if (isReal) 1.9.dp.toPx() else 1.5.dp.toPx(),
                cap = StrokeCap.Round,
                join = StrokeJoin.Round,
                pathEffect = if (isReal) null else dashedEffect
            )
        )
        i = j
    }
}

@Composable
private fun PhotoTraceOverlayCanvas(
    report: EcgDiagnosticReport,
    photoBitmap: ImageBitmap?,
    inkMaskBitmap: ImageBitmap?,
    gridMaskBitmap: ImageBitmap?,
    showExtractedTrace: Boolean,
    overlayOpacity: Float,
    modifier: Modifier = Modifier
) {
    val colors = CardioTheme.colors
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height

        if (photoBitmap != null) {
            val imgRatio = photoBitmap.width.toFloat() / photoBitmap.height.coerceAtLeast(1)
            val viewRatio = w / h.coerceAtLeast(1f)
            val drawW: Float
            val drawH: Float
            val offsetX: Float
            val offsetY: Float
            if (imgRatio > viewRatio) {
                drawW = w
                drawH = w / imgRatio
                offsetX = 0f
                offsetY = (h - drawH) * 0.5f
            } else {
                drawH = h
                drawW = h * imgRatio
                offsetX = (w - drawW) * 0.5f
                offsetY = 0f
            }

            val dstOffset = IntOffset(offsetX.roundToInt(), offsetY.roundToInt())
            val dstSize = IntSize(drawW.roundToInt().coerceAtLeast(1), drawH.roundToInt().coerceAtLeast(1))

            drawImage(
                image = photoBitmap,
                dstOffset = dstOffset,
                dstSize = dstSize
            )

            // Raw U-Net Grid Mask debug heatmap (ch0 magenta)
            if (gridMaskBitmap != null && overlayOpacity > 0.01f) {
                drawImage(
                    image = gridMaskBitmap,
                    dstOffset = dstOffset,
                    dstSize = dstSize,
                    alpha = (overlayOpacity * 0.85f).coerceIn(0f, 1f)
                )
            }

            // Raw U-Net Ink Mask debug heatmap (ch2 neon green)
            if (inkMaskBitmap != null && overlayOpacity > 0.01f) {
                drawImage(
                    image = inkMaskBitmap,
                    dstOffset = dstOffset,
                    dstSize = dstSize,
                    alpha = overlayOpacity.coerceIn(0f, 1f)
                )
            }

            // Detected tilted baseline row markers
            if (report.detectedBaselineYNorm.isNotEmpty() && overlayOpacity > 0.05f) {
                val baseDash = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
                val baseColor = colors.cautionAmber.copy(alpha = (overlayOpacity * 0.58f).coerceIn(0f, 1f))
                for (r in report.detectedBaselineYNorm.indices) {
                    val leftY = offsetY + report.detectedBaselineYNorm[r] * drawH
                    val rightYNorm = report.detectedBaselineRightYNorm.getOrNull(r) ?: report.detectedBaselineYNorm[r]
                    val rightY = offsetY + rightYNorm * drawH
                    drawLine(
                        color = baseColor,
                        start = Offset(offsetX, leftY),
                        end = Offset(offsetX + drawW, rightY),
                        strokeWidth = 1.dp.toPx(),
                        pathEffect = baseDash
                    )
                }
            }

            // Extracted digitized cyan traces + lead name labels (skipping -1f gap sentinels cleanly)
            if (showExtractedTrace && overlayOpacity > 0.01f) {
                val traceColor = colors.medicalTeal.copy(alpha = overlayOpacity)
                val glowColor = colors.medicalTeal.copy(alpha = overlayOpacity * 0.28f)
                val labelBgPaint = android.graphics.Paint().apply {
                    color = android.graphics.Color.argb((overlayOpacity * 195).roundToInt(), 10, 14, 23)
                    isAntiAlias = true
                }
                val labelTextPaint = android.graphics.Paint().apply {
                    color = android.graphics.Color.argb((overlayOpacity * 255).roundToInt(), 0, 229, 195)
                    textSize = 9.dp.toPx()
                    isAntiAlias = true
                    isFakeBoldText = true
                }

                report.overlayTraces.forEach { trace ->
                    if (trace.xNorm.size >= 2) {
                        val path = Path()
                        var inSegment = false
                        var firstValidIdx = -1
                        for (k in trace.xNorm.indices) {
                            val yn = trace.yNorm[k]
                            if (yn in 0f..1f) {
                                if (firstValidIdx < 0) firstValidIdx = k
                                val px = offsetX + trace.xNorm[k] * drawW
                                val py = offsetY + yn * drawH
                                if (!inSegment) {
                                    path.moveTo(px, py)
                                    inSegment = true
                                } else {
                                    path.lineTo(px, py)
                                }
                            } else {
                                inSegment = false
                            }
                        }
                        if (firstValidIdx >= 0) {
                            drawPath(
                                path = path,
                                color = glowColor,
                                style = Stroke(width = 4.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                            )
                            drawPath(
                                path = path,
                                color = traceColor,
                                style = Stroke(width = 1.7.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                            )

                            // Draw lead tag pill near start of each lead trace
                            val lx = offsetX + trace.xNorm[firstValidIdx] * drawW + 2f
                            val ly = (offsetY + trace.yNorm[firstValidIdx] * drawH - 8.dp.toPx())
                                .coerceAtLeast(offsetY + 12.dp.toPx())
                            val tag = trace.displayTag
                            val tw = labelTextPaint.measureText(tag)
                            val nc = drawContext.canvas.nativeCanvas
                            nc.drawRoundRect(
                                lx - 3f,
                                ly - 9.dp.toPx(),
                                lx + tw + 4f,
                                ly + 3.dp.toPx(),
                                4f,
                                4f,
                                labelBgPaint
                            )
                            nc.drawText(tag, lx, ly, labelTextPaint)
                        }
                    }
                }
            }
        } else {
            drawRect(color = colors.ecgGridBg)
        }
    }
}
