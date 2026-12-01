package com.example.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.RotateLeft
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CropFree
import androidx.compose.material.icons.filled.FlipCameraAndroid
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.data.model.EcgScanConfig
import com.example.data.model.PaperLayout
import com.example.ui.theme.CardioTheme
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

private enum class ActiveCropHandle {
    NONE, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT, LEFT, RIGHT, TOP, BOTTOM, MOVE
}

/**
 * Lightweight Pre-Analysis Alignment & Crop Review Screen:
 * - Displays the scanned/imported ECG photo with a subtle 6x2 or 3x4 reference guide grid.
 * - One-tap Rotate -90°, Rotate +90°, and 180° Flip buttons so Lead I + 1 mV pulse sit top-left.
 * - Draggable 4-corner & 4-edge crop handles to trim off desk/table edges before LiteRT U-Net runs.
 */
@Composable
fun ImagePrepScreen(
    bitmap: Bitmap,
    scanConfig: EcgScanConfig,
    onRotate: (Float) -> Unit,
    onLayoutChange: (PaperLayout) -> Unit,
    onBack: () -> Unit,
    onConfirmAnalyze: (cropLeft: Float, cropTop: Float, cropRight: Float, cropBottom: Float) -> Unit
) {
    val colors = CardioTheme.colors
    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }

    // Normalized crop box [0..1] relative to the displayed image rect
    var cropLeft by remember(bitmap) { mutableFloatStateOf(0.02f) }
    var cropTop by remember(bitmap) { mutableFloatStateOf(0.02f) }
    var cropRight by remember(bitmap) { mutableFloatStateOf(0.98f) }
    var cropBottom by remember(bitmap) { mutableFloatStateOf(0.98f) }

    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var activeHandle by remember { mutableStateOf(ActiveCropHandle.NONE) }

    fun computeImageDrawRect(viewW: Float, viewH: Float): Rect {
        if (viewW <= 1f || viewH <= 1f) return Rect.Zero
        val imgRatio = imageBitmap.width.toFloat() / imageBitmap.height.coerceAtLeast(1)
        val viewRatio = viewW / viewH
        return if (imgRatio > viewRatio) {
            val drawW = viewW
            val drawH = viewW / imgRatio
            val oy = (viewH - drawH) * 0.5f
            Rect(0f, oy, drawW, oy + drawH)
        } else {
            val drawH = viewH
            val drawW = viewH * imgRatio
            val ox = (viewW - drawW) * 0.5f
            Rect(ox, 0f, ox + drawW, drawH)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 660.dp)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Top bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("prep_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Cancel review",
                            tint = MaterialTheme.colorScheme.onBackground
                        )
                    }
                    Column {
                        Text(
                            text = "Align & Frame ECG Sheet",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = "Confirm Lead I is top-left & drag handles to trim table edges",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Compact 6x2 / 3x4 / Auto layout confirmation chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Paper Grid:",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                listOf(PaperLayout.LAYOUT_6X2, PaperLayout.LAYOUT_3X4, PaperLayout.AUTO).forEach { layout ->
                    FilterChip(
                        selected = scanConfig.layout == layout,
                        onClick = { onLayoutChange(layout) },
                        label = { Text(layout.shortLabel, maxLines = 1) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = colors.medicalTealContainer,
                            selectedLabelColor = colors.medicalTeal
                        ),
                        modifier = Modifier.testTag("prep_layout_chip_${layout.shortLabel.lowercase()}")
                    )
                }
            }

            // Interactive Photo + Reference Grid + 4-Edge/Corner Crop Viewport
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xFF060910))
                    .onSizeChanged { canvasSize = it }
                    .pointerInput(bitmap, canvasSize) {
                        detectDragGestures(
                            onDragStart = { offset ->
                                val imgRect = computeImageDrawRect(
                                    canvasSize.width.toFloat(),
                                    canvasSize.height.toFloat()
                                )
                                if (imgRect.width <= 1f || imgRect.height <= 1f) return@detectDragGestures
                                val lPx = imgRect.left + cropLeft * imgRect.width
                                val rPx = imgRect.left + cropRight * imgRect.width
                                val tPx = imgRect.top + cropTop * imgRect.height
                                val bPx = imgRect.top + cropBottom * imgRect.height
                                val grabRadius = 56f

                                activeHandle = when {
                                    hypot(offset.x - lPx, offset.y - tPx) <= grabRadius -> ActiveCropHandle.TOP_LEFT
                                    hypot(offset.x - rPx, offset.y - tPx) <= grabRadius -> ActiveCropHandle.TOP_RIGHT
                                    hypot(offset.x - lPx, offset.y - bPx) <= grabRadius -> ActiveCropHandle.BOTTOM_LEFT
                                    hypot(offset.x - rPx, offset.y - bPx) <= grabRadius -> ActiveCropHandle.BOTTOM_RIGHT
                                    abs(offset.x - lPx) <= grabRadius && offset.y in tPx..bPx -> ActiveCropHandle.LEFT
                                    abs(offset.x - rPx) <= grabRadius && offset.y in tPx..bPx -> ActiveCropHandle.RIGHT
                                    abs(offset.y - tPx) <= grabRadius && offset.x in lPx..rPx -> ActiveCropHandle.TOP
                                    abs(offset.y - bPx) <= grabRadius && offset.x in lPx..rPx -> ActiveCropHandle.BOTTOM
                                    offset.x in lPx..rPx && offset.y in tPx..bPx -> ActiveCropHandle.MOVE
                                    else -> ActiveCropHandle.NONE
                                }
                            },
                            onDragEnd = { activeHandle = ActiveCropHandle.NONE },
                            onDragCancel = { activeHandle = ActiveCropHandle.NONE },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                val imgRect = computeImageDrawRect(
                                    canvasSize.width.toFloat(),
                                    canvasSize.height.toFloat()
                                )
                                if (imgRect.width <= 1f || imgRect.height <= 1f) return@detectDragGestures
                                val dx = dragAmount.x / imgRect.width
                                val dy = dragAmount.y / imgRect.height
                                val minSpan = 0.18f

                                when (activeHandle) {
                                    ActiveCropHandle.TOP_LEFT -> {
                                        cropLeft = (cropLeft + dx).coerceIn(0f, cropRight - minSpan)
                                        cropTop = (cropTop + dy).coerceIn(0f, cropBottom - minSpan)
                                    }
                                    ActiveCropHandle.TOP_RIGHT -> {
                                        cropRight = (cropRight + dx).coerceIn(cropLeft + minSpan, 1f)
                                        cropTop = (cropTop + dy).coerceIn(0f, cropBottom - minSpan)
                                    }
                                    ActiveCropHandle.BOTTOM_LEFT -> {
                                        cropLeft = (cropLeft + dx).coerceIn(0f, cropRight - minSpan)
                                        cropBottom = (cropBottom + dy).coerceIn(cropTop + minSpan, 1f)
                                    }
                                    ActiveCropHandle.BOTTOM_RIGHT -> {
                                        cropRight = (cropRight + dx).coerceIn(cropLeft + minSpan, 1f)
                                        cropBottom = (cropBottom + dy).coerceIn(cropTop + minSpan, 1f)
                                    }
                                    ActiveCropHandle.LEFT -> {
                                        cropLeft = (cropLeft + dx).coerceIn(0f, cropRight - minSpan)
                                    }
                                    ActiveCropHandle.RIGHT -> {
                                        cropRight = (cropRight + dx).coerceIn(cropLeft + minSpan, 1f)
                                    }
                                    ActiveCropHandle.TOP -> {
                                        cropTop = (cropTop + dy).coerceIn(0f, cropBottom - minSpan)
                                    }
                                    ActiveCropHandle.BOTTOM -> {
                                        cropBottom = (cropBottom + dy).coerceIn(cropTop + minSpan, 1f)
                                    }
                                    ActiveCropHandle.MOVE -> {
                                        val wSpan = cropRight - cropLeft
                                        val hSpan = cropBottom - cropTop
                                        val nl = (cropLeft + dx).coerceIn(0f, 1f - wSpan)
                                        val nt = (cropTop + dy).coerceIn(0f, 1f - hSpan)
                                        cropLeft = nl
                                        cropRight = nl + wSpan
                                        cropTop = nt
                                        cropBottom = nt + hSpan
                                    }
                                    ActiveCropHandle.NONE -> Unit
                                }
                            }
                        )
                    }
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val imgRect = computeImageDrawRect(size.width, size.height)
                    if (imgRect.width <= 1f || imgRect.height <= 1f) return@Canvas

                    drawImage(
                        image = imageBitmap,
                        dstOffset = IntOffset(imgRect.left.roundToInt(), imgRect.top.roundToInt()),
                        dstSize = IntSize(imgRect.width.roundToInt(), imgRect.height.roundToInt())
                    )

                    val l = imgRect.left + cropLeft * imgRect.width
                    val t = imgRect.top + cropTop * imgRect.height
                    val r = imgRect.left + cropRight * imgRect.width
                    val b = imgRect.top + cropBottom * imgRect.height
                    val cw = (r - l).coerceAtLeast(1f)
                    val ch = (b - t).coerceAtLeast(1f)

                    // Dimmed scrim outside the crop box
                    val scrim = Color.Black.copy(alpha = 0.58f)
                    drawRect(scrim, topLeft = Offset(imgRect.left, imgRect.top), size = Size(imgRect.width, (t - imgRect.top).coerceAtLeast(0f)))
                    drawRect(scrim, topLeft = Offset(imgRect.left, b), size = Size(imgRect.width, (imgRect.bottom - b).coerceAtLeast(0f)))
                    drawRect(scrim, topLeft = Offset(imgRect.left, t), size = Size((l - imgRect.left).coerceAtLeast(0f), ch))
                    drawRect(scrim, topLeft = Offset(r, t), size = Size((imgRect.right - r).coerceAtLeast(0f), ch))

                    // Explicit dashed baseline guide lines + column split matching 6x2 or 3x4 layout
                    val dash = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
                    val guideColor = colors.medicalTeal.copy(alpha = 0.56f)
                    val splitColor = colors.cautionAmber.copy(alpha = 0.62f)
                    val labelPaint = android.graphics.Paint().apply {
                        color = android.graphics.Color.argb(210, 0, 229, 195)
                        textSize = 9.dp.toPx()
                        isAntiAlias = true
                        isFakeBoldText = true
                    }

                    if (scanConfig.layout == PaperLayout.LAYOUT_3X4) {
                        // 3 main baseline rows + 1 bottom rhythm strip baseline line
                        val rhythmSplitY = t + (3f / 4f) * ch
                        drawLine(splitColor, Offset(l, rhythmSplitY), Offset(r, rhythmSplitY), strokeWidth = 1.6f, pathEffect = dash)
                        for (row in 0 until 4) {
                            val by = t + ((row + 0.5f) / 4f) * ch
                            drawLine(guideColor, Offset(l, by), Offset(r, by), strokeWidth = 1.3f, pathEffect = dash)
                        }
                        // 4 columns across top 3 rows (stopping above rhythm strip)
                        for (col in 1 until 4) {
                            val gx = l + (col.toFloat() / 4f) * cw
                            drawLine(splitColor, Offset(gx, t), Offset(gx, rhythmSplitY), strokeWidth = 1.4f, pathEffect = dash)
                        }
                        drawContext.canvas.nativeCanvas.drawText("I / II / III", l + 6f, t + 14.dp.toPx(), labelPaint)
                        drawContext.canvas.nativeCanvas.drawText("Rhythm Strip (II)", l + 6f, rhythmSplitY + 14.dp.toPx(), labelPaint)
                    } else {
                        // 6 dashed horizontal baseline guide lines + vertical center split (6x2)
                        val leftLabels = arrayOf("I", "II", "III", "aVR", "aVL", "aVF")
                        val rightLabels = arrayOf("V1", "V2", "V3", "V4", "V5", "V6")
                        val midX = l + cw * 0.5f
                        drawLine(splitColor, Offset(midX, t), Offset(midX, b), strokeWidth = 1.8f, pathEffect = dash)
                        for (row in 0 until 6) {
                            val by = t + ((row + 0.5f) / 6f) * ch
                            drawLine(guideColor, Offset(l, by), Offset(r, by), strokeWidth = 1.3f, pathEffect = dash)
                            drawContext.canvas.nativeCanvas.drawText(leftLabels[row], l + 6f, by - 4f, labelPaint)
                            drawContext.canvas.nativeCanvas.drawText(rightLabels[row], midX + 6f, by - 4f, labelPaint)
                        }
                    }

                    // Crop rectangle outline
                    drawRect(
                        color = colors.medicalTeal,
                        topLeft = Offset(l, t),
                        size = Size(cw, ch),
                        style = Stroke(width = 2.dp.toPx())
                    )

                    // Crisp L-shaped corner handles + mid-edge grab bars
                    val cornerLen = 22.dp.toPx()
                    val strokeW = 4.dp.toPx()
                    val handleColor = Color.White

                    // Top-left
                    drawLine(handleColor, Offset(l, t), Offset(l + cornerLen, t), strokeW, StrokeCap.Round)
                    drawLine(handleColor, Offset(l, t), Offset(l, t + cornerLen), strokeW, StrokeCap.Round)
                    // Top-right
                    drawLine(handleColor, Offset(r, t), Offset(r - cornerLen, t), strokeW, StrokeCap.Round)
                    drawLine(handleColor, Offset(r, t), Offset(r, t + cornerLen), strokeW, StrokeCap.Round)
                    // Bottom-left
                    drawLine(handleColor, Offset(l, b), Offset(l + cornerLen, b), strokeW, StrokeCap.Round)
                    drawLine(handleColor, Offset(l, b), Offset(l, b - cornerLen), strokeW, StrokeCap.Round)
                    // Bottom-right
                    drawLine(handleColor, Offset(r, b), Offset(r - cornerLen, b), strokeW, StrokeCap.Round)
                    drawLine(handleColor, Offset(r, b), Offset(r, b - cornerLen), strokeW, StrokeCap.Round)

                    // Edge midpoint pill bars
                    val edgeBar = 18.dp.toPx()
                    drawLine(colors.medicalTeal, Offset((l + r) * 0.5f - edgeBar, t), Offset((l + r) * 0.5f + edgeBar, t), strokeW, StrokeCap.Round)
                    drawLine(colors.medicalTeal, Offset((l + r) * 0.5f - edgeBar, b), Offset((l + r) * 0.5f + edgeBar, b), strokeW, StrokeCap.Round)
                    drawLine(colors.medicalTeal, Offset(l, (t + b) * 0.5f - edgeBar), Offset(l, (t + b) * 0.5f + edgeBar), strokeW, StrokeCap.Round)
                    drawLine(colors.medicalTeal, Offset(r, (t + b) * 0.5f - edgeBar), Offset(r, (t + b) * 0.5f + edgeBar), strokeW, StrokeCap.Round)
                }

                // Orientation anchor badge
                Surface(
                    shape = CircleShape,
                    color = Color(0xCC0A0E17),
                    border = BorderStroke(1.dp, colors.medicalTeal.copy(alpha = 0.65f)),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp)
                ) {
                    Text(
                        text = "Lead I + 1mV Top-Left → Time Left-to-Right",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.medicalTeal,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }

            // One-tap Rotation & Crop Reset Controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { onRotate(-90f) },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("prep_rotate_ccw_button"),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, colors.cardBorder),
                    contentPadding = PaddingValues(horizontal = 6.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.RotateLeft, contentDescription = "Rotate -90 degrees", modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("-90°", maxLines = 1)
                }
                OutlinedButton(
                    onClick = { onRotate(90f) },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("prep_rotate_cw_button"),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, colors.cardBorder),
                    contentPadding = PaddingValues(horizontal = 6.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.RotateRight, contentDescription = "Rotate +90 degrees", modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("+90°", maxLines = 1)
                }
                OutlinedButton(
                    onClick = { onRotate(180f) },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("prep_rotate_180_button"),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, colors.cardBorder),
                    contentPadding = PaddingValues(horizontal = 6.dp)
                ) {
                    Icon(Icons.Default.FlipCameraAndroid, contentDescription = "Flip 180 degrees", modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("180°", maxLines = 1)
                }
                OutlinedButton(
                    onClick = {
                        cropLeft = 0.02f
                        cropTop = 0.02f
                        cropRight = 0.98f
                        cropBottom = 0.98f
                    },
                    modifier = Modifier
                        .weight(0.9f)
                        .height(48.dp)
                        .testTag("prep_reset_crop_button"),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, colors.cardBorder),
                    contentPadding = PaddingValues(horizontal = 6.dp)
                ) {
                    Icon(Icons.Default.CropFree, contentDescription = "Reset crop frame", modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Reset", maxLines = 1)
                }
            }

            // Primary Analyze ECG CTA
            Button(
                onClick = { onConfirmAnalyze(cropLeft, cropTop, cropRight, cropBottom) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .testTag("prep_analyze_ecg_button"),
                shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.medicalTeal,
                    contentColor = Color(0xFF061018)
                )
            ) {
                Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Analyze ECG",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            }
        }
    }
}
