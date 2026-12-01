package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.EcgScanConfig
import com.example.data.model.ModelPackState
import com.example.data.model.PaperGain
import com.example.data.model.PaperLayout
import com.example.data.model.PaperSpeed
import com.example.data.model.ScanHistoryItem
import com.example.data.model.UrgencyLevel
import com.example.dsp.SyntheticEcgGenerator
import com.example.ui.theme.CardioTheme
import com.example.ui.theme.JetBrainsMonoFontFamily
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.exp

@Composable
fun HomeScreen(
    modelPackState: ModelPackState,
    scanConfig: EcgScanConfig,
    history: List<ScanHistoryItem>,
    isDarkTheme: Boolean,
    onToggleTheme: () -> Unit,
    onOpenModelInspector: () -> Unit,
    onDownloadModels: () -> Unit,
    onCancelDownload: () -> Unit,
    onImportLocalZip: () -> Unit,
    onScanPaperEcg: () -> Unit,
    onImportGalleryImage: () -> Unit,
    onTryPreviewCase: (SyntheticEcgGenerator.PreviewCase) -> Unit,
    onLayoutChange: (PaperLayout) -> Unit,
    onSpeedChange: (PaperSpeed) -> Unit,
    onGainChange: (PaperGain) -> Unit,
    onOpenHistoryScan: (String) -> Unit,
    onDeleteHistoryScan: (String) -> Unit
) {
    val colors = CardioTheme.colors
    var showPreviewSelector by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 1. Sleek Header with App Branding + Live Model Readiness Pill + Theme Toggle
            item {
                HomeTopHeader(
                    modelPackState = modelPackState,
                    isDarkTheme = isDarkTheme,
                    onToggleTheme = onToggleTheme,
                    onOpenModelInspector = onOpenModelInspector
                )
            }

            // 2. Glassmorphic Offline Model Pack Setup Card (when models not yet unpacked)
            if (!modelPackState.isReady || modelPackState.isDownloading || modelPackState.isExtracting) {
                item {
                    OfflineModelPackSetupCard(
                        state = modelPackState,
                        onDownload = onDownloadModels,
                        onCancel = onCancelDownload,
                        onImportZip = onImportLocalZip,
                        onTogglePreviewPicker = { showPreviewSelector = !showPreviewSelector }
                    )
                }
            }

            // Optional Preview Case Picker drawer
            item {
                AnimatedVisibility(visible = showPreviewSelector) {
                    PreviewModeCaseCard(
                        onSelectCase = {
                            showPreviewSelector = false
                            onTryPreviewCase(it)
                        }
                    )
                }
            }

            // 3. Animated Custom Compose Canvas Live ECG Hero Card
            item {
                AnimatedEcgHeroCard(
                    isOfflineReady = modelPackState.isReady,
                    onQuickPreview = { showPreviewSelector = !showPreviewSelector }
                )
            }

            // 4. Prominent Dual Action Controls (Scan Paper ECG + Import Image)
            item {
                DualCaptureActions(
                    onScanPaperEcg = onScanPaperEcg,
                    onImportGalleryImage = onImportGalleryImage
                )
            }

            // 5. Quick Paper Configuration Chips (Layout / Speed / Gain)
            item {
                PaperConfigCard(
                    config = scanConfig,
                    onLayoutChange = onLayoutChange,
                    onSpeedChange = onSpeedChange,
                    onGainChange = onGainChange
                )
            }

            // 6. Recent Scans History Section Header
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Recent Scans",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        if (history.isNotEmpty()) {
                            Surface(
                                shape = CircleShape,
                                color = colors.medicalTealContainer
                            ) {
                                Text(
                                    text = "${history.size}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.medicalTeal,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                    TextButton(
                        onClick = { showPreviewSelector = !showPreviewSelector },
                        modifier = Modifier.testTag("home_preview_toggle_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = "Try preview case",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Demo Cases")
                    }
                }
            }

            if (history.isEmpty()) {
                item {
                    EmptyHistoryCard(onTryPreview = { showPreviewSelector = true })
                }
            } else {
                items(history, key = { it.id }) { item ->
                    RecentScanHistoryCard(
                        item = item,
                        onClick = { onOpenHistoryScan(item.id) },
                        onDelete = { onDeleteHistoryScan(item.id) }
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun HomeTopHeader(
    modelPackState: ModelPackState,
    isDarkTheme: Boolean,
    onToggleTheme: () -> Unit,
    onOpenModelInspector: () -> Unit
) {
    val colors = CardioTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .background(
                            Brush.linearGradient(
                                listOf(colors.medicalTeal.copy(alpha = 0.24f), colors.electricIndigo.copy(alpha = 0.24f))
                            )
                        )
                        .border(1.dp, colors.medicalTeal.copy(alpha = 0.45f), RoundedCornerShape(13.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.MonitorHeart,
                        contentDescription = "CardioLens logo",
                        tint = colors.medicalTeal,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Column {
                    Text(
                        text = "CardioLens",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "12-Lead Clinical ECG Studio",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                IconButton(
                    onClick = onOpenModelInspector,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("model_inspector_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Memory,
                        contentDescription = "Inspect offline AI models",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = onToggleTheme,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("theme_toggle_button")
                ) {
                    Icon(
                        imageVector = if (isDarkTheme) Icons.Default.LightMode else Icons.Default.DarkMode,
                        contentDescription = if (isDarkTheme) "Switch to light mode" else "Switch to dark mode",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Live Model Readiness Pill
        val pillBg = if (modelPackState.isReady) colors.medicalTealContainer else colors.cautionAmberContainer
        val pillFg = if (modelPackState.isReady) colors.medicalTeal else colors.cautionAmber
        Surface(
            onClick = onOpenModelInspector,
            shape = CircleShape,
            color = pillBg,
            border = BorderStroke(1.dp, pillFg.copy(alpha = 0.45f)),
            modifier = Modifier.testTag("model_readiness_pill")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = if (modelPackState.isReady) Icons.Default.Verified else Icons.Default.CloudDownload,
                    contentDescription = null,
                    tint = pillFg,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = if (modelPackState.isReady) "100% Offline AI Ready (3 Models)" else "Offline AI Pack Not Installed — Tap to Setup",
                    style = MaterialTheme.typography.labelLarge,
                    color = pillFg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun OfflineModelPackSetupCard(
    state: ModelPackState,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onImportZip: () -> Unit,
    onTogglePreviewPicker: () -> Unit
) {
    val colors = CardioTheme.colors
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        border = BorderStroke(1.dp, colors.electricIndigo.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.electricIndigoContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Shield,
                        contentDescription = null,
                        tint = colors.electricIndigo,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "One-Time Offline AI Pack (~62 MB)",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "U-Net Digitizer + ImputeECG + ECGFounder 150-Class",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (state.isDownloading || state.isExtracting) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (state.isExtracting || state.totalMb <= 0f) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(8.dp).clip(CircleShape),
                            color = colors.medicalTeal,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    } else {
                        LinearProgressIndicator(
                            progress = { state.downloadProgress },
                            modifier = Modifier.fillMaxWidth().height(8.dp).clip(CircleShape),
                            color = colors.medicalTeal,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = state.statusMessage,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.medicalTeal
                        )
                        if (state.isDownloading) {
                            TextButton(onClick = onCancel) {
                                Text("Cancel", color = colors.alertCrimson)
                            }
                        }
                    }
                }
            } else {
                if (!state.errorMessage.isNullOrBlank()) {
                    Text(
                        text = state.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.alertCrimson
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onDownload,
                        modifier = Modifier
                            .weight(1.25f)
                            .height(48.dp)
                            .testTag("download_github_pack_button"),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.electricIndigo,
                            contentColor = Color.White
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp)
                    ) {
                        Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Download GitHub", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = onImportZip,
                        modifier = Modifier
                            .weight(0.9f)
                            .height(48.dp)
                            .testTag("import_local_zip_button"),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, colors.cardBorder),
                        contentPadding = PaddingValues(horizontal = 10.dp)
                    ) {
                        Icon(Icons.Default.FolderZip, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(5.dp))
                        Text("Import ZIP", maxLines = 1)
                    }
                }
                OutlinedButton(
                    onClick = onTogglePreviewPicker,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("try_preview_mode_button"),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, colors.medicalTeal.copy(alpha = 0.5f))
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        tint = colors.medicalTeal,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Try Preview Mode (Live 12-Lead DSP Engine)",
                        color = colors.medicalTeal
                    )
                }
            }
        }
    }
}

@Composable
private fun PreviewModeCaseCard(
    onSelectCase: (SyntheticEcgGenerator.PreviewCase) -> Unit
) {
    val colors = CardioTheme.colors
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, colors.medicalTeal.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Select Preview ECG Case",
                style = MaterialTheme.typography.titleMedium,
                color = colors.medicalTeal
            )
            Text(
                text = "Generates a calibrated 6x2 pink-grid paper ECG and runs the full 5-stage Kotlin DSP, 1 mV calibration, ST engine, Truth-Anchored Shield & Dual-Pass Fusion.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            SyntheticEcgGenerator.PreviewCase.entries.forEach { previewCase ->
                val isCritical = previewCase == SyntheticEcgGenerator.PreviewCase.ANTERIOR_STEMI
                Surface(
                    onClick = { onSelectCase(previewCase) },
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = BorderStroke(
                        1.dp,
                        if (isCritical) colors.alertCrimson.copy(alpha = 0.45f) else colors.medicalTeal.copy(alpha = 0.35f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("preview_case_${previewCase.name.lowercase()}")
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = previewCase.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                color = if (isCritical) colors.alertCrimson else colors.medicalTeal
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = previewCase.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = "Run preview case",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AnimatedEcgHeroCard(
    isOfflineReady: Boolean,
    onQuickPreview: () -> Unit
) {
    val colors = CardioTheme.colors
    val infinite = rememberInfiniteTransition(label = "ecg_hero_sweep")
    val phase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "sweep_phase"
    )

    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = colors.ecgGridBg),
        border = BorderStroke(1.dp, colors.cardBorder),
        modifier = Modifier
            .fillMaxWidth()
            .height(174.dp)
            .clickable { onQuickPreview() }
            .testTag("hero_ecg_canvas_card")
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height

                // Subtle millimeter clinical grid
                val minorStep = 14.dp.toPx()
                var gx = 0f
                var idx = 0
                while (gx < w) {
                    drawLine(
                        color = if (idx % 5 == 0) colors.ecgGridMajor else colors.ecgGridMinor,
                        start = Offset(gx, 0f),
                        end = Offset(gx, h),
                        strokeWidth = if (idx % 5 == 0) 1.2f else 0.7f
                    )
                    gx += minorStep
                    idx++
                }
                var gy = 0f
                idx = 0
                while (gy < h) {
                    drawLine(
                        color = if (idx % 5 == 0) colors.ecgGridMajor else colors.ecgGridMinor,
                        start = Offset(0f, gy),
                        end = Offset(w, gy),
                        strokeWidth = if (idx % 5 == 0) 1.2f else 0.7f
                    )
                    gy += minorStep
                    idx++
                }

                // Smooth scrolling ECG Lead II + subtle V2 ghost harmonic
                val baseY = h * 0.58f
                val amp = h * 0.34f
                val mainPath = Path()
                val glowPath = Path()
                val steps = 160
                val sweepX = phase * w

                for (i in 0..steps) {
                    val x = (i.toFloat() / steps) * w
                    val cyclePos = ((x / w) * 2.6f - phase * 1.0f + 4f) % 1f
                    val yVal = heroEcgValue(cyclePos)
                    val y = baseY - yVal * amp
                    if (i == 0) {
                        mainPath.moveTo(x, y)
                        glowPath.moveTo(x, y)
                    } else {
                        mainPath.lineTo(x, y)
                        glowPath.lineTo(x, y)
                    }
                }

                // Soft phosphor outer glow
                drawPath(
                    path = glowPath,
                    color = colors.medicalTeal.copy(alpha = 0.22f),
                    style = Stroke(width = 8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
                // Crisp primary waveform trace
                drawPath(
                    path = mainPath,
                    brush = Brush.horizontalGradient(
                        listOf(
                            colors.electricIndigo.copy(alpha = 0.75f),
                            colors.medicalTeal,
                            colors.medicalTeal
                        )
                    ),
                    style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                )

                // Phosphor scanner head dot
                val headCycle = ((sweepX / w) * 2.6f - phase * 1.0f + 4f) % 1f
                val headY = baseY - heroEcgValue(headCycle) * amp
                drawCircle(
                    color = colors.medicalTeal.copy(alpha = 0.35f),
                    radius = 10.dp.toPx(),
                    center = Offset(sweepX, headY)
                )
                drawCircle(
                    color = Color.White,
                    radius = 3.5.dp.toPx(),
                    center = Offset(sweepX, headY)
                )
            }

            // Overlay telemetry badges
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.82f),
                    border = BorderStroke(1.dp, colors.cardBorder)
                ) {
                    Text(
                        text = if (isOfflineReady) "LITERT 2.3 • 0.05 HZ ENGINE" else "PREVIEW DSP • 0.05 HZ ENGINE",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.medicalTeal,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
                Text(
                    text = "500 Hz • 150 Classes",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "MI-Sensitive 6x2 & 3x4 Digitizer",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "ZERO CLOUD UPLOAD",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.clinicalMint
                )
            }
        }
    }
}

private fun heroEcgValue(t: Float): Float {
    fun g(mu: Float, sig: Float) = exp(-0.5f * ((t - mu) / sig) * ((t - mu) / sig))
    return 0.14f * g(0.18f, 0.032f) -
        0.10f * g(0.32f, 0.011f) +
        1.00f * g(0.36f, 0.015f) -
        0.24f * g(0.40f, 0.013f) +
        0.26f * g(0.62f, 0.055f)
}

@Composable
private fun DualCaptureActions(
    onScanPaperEcg: () -> Unit,
    onImportGalleryImage: () -> Unit
) {
    val colors = CardioTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Primary Gradient CTA: Scan Paper ECG
        Box(
            modifier = Modifier
                .weight(1.25f)
                .height(60.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(
                    Brush.horizontalGradient(
                        listOf(colors.medicalTeal, colors.electricIndigo)
                    )
                )
                .clickable(onClick = onScanPaperEcg)
                .testTag("scan_paper_ecg_button"),
            contentAlignment = Alignment.Center
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(horizontal = 14.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.DocumentScanner,
                    contentDescription = "Scan Paper ECG",
                    tint = Color(0xFF061018),
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = "Scan Paper ECG",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = Color(0xFF061018),
                    maxLines = 1
                )
            }
        }

        // Secondary Tonal Button: Import ECG Image
        FilledTonalButton(
            onClick = onImportGalleryImage,
            modifier = Modifier
                .weight(0.95f)
                .height(60.dp)
                .testTag("import_ecg_image_button"),
            shape = RoundedCornerShape(18.dp),
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurface
            ),
            contentPadding = PaddingValues(horizontal = 12.dp)
        ) {
            Icon(
                imageVector = Icons.Default.PhotoLibrary,
                contentDescription = "Import ECG Image",
                tint = colors.medicalTeal,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "Import Image",
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun PaperConfigCard(
    config: EcgScanConfig,
    onLayoutChange: (PaperLayout) -> Unit,
    onSpeedChange: (PaperSpeed) -> Unit,
    onGainChange: (PaperGain) -> Unit
) {
    val colors = CardioTheme.colors
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, colors.cardBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Tune,
                    contentDescription = null,
                    tint = colors.medicalTeal,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "Paper Printout Calibration",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            // Layout selector
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Lead Layout",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(PaperLayout.LAYOUT_6X2, PaperLayout.LAYOUT_3X4, PaperLayout.AUTO).forEach { layout ->
                        val selected = config.layout == layout
                        FilterChip(
                            selected = selected,
                            onClick = { onLayoutChange(layout) },
                            label = { Text(layout.displayName, maxLines = 1) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = colors.medicalTealContainer,
                                selectedLabelColor = colors.medicalTeal
                            ),
                            modifier = Modifier.testTag("layout_chip_${layout.shortLabel.lowercase()}")
                        )
                    }
                }
            }

            // Paper Speed & Gain side by side
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Paper Speed",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PaperSpeed.entries.forEach { spd ->
                            FilterChip(
                                selected = config.speed == spd,
                                onClick = { onSpeedChange(spd) },
                                label = { Text(spd.displayName, style = MaterialTheme.typography.labelSmall) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = colors.electricIndigoContainer,
                                    selectedLabelColor = colors.electricIndigo
                                ),
                                modifier = Modifier.testTag("speed_chip_${spd.name.lowercase()}")
                            )
                        }
                    }
                }

                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Voltage Gain",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PaperGain.entries.forEach { g ->
                            FilterChip(
                                selected = config.gain == g,
                                onClick = { onGainChange(g) },
                                label = { Text(g.displayName, style = MaterialTheme.typography.labelSmall) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = colors.electricIndigoContainer,
                                    selectedLabelColor = colors.electricIndigo
                                ),
                                modifier = Modifier.testTag("gain_chip_${g.name.lowercase()}")
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyHistoryCard(onTryPreview: () -> Unit) {
    val colors = CardioTheme.colors
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, colors.cardBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.MonitorHeart,
                contentDescription = null,
                tint = colors.medicalTeal.copy(alpha = 0.65f),
                modifier = Modifier.size(36.dp)
            )
            Text(
                text = "No ECG Scans Yet",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = "Scan a printed 6x2 or 3x4 12-lead ECG sheet, import a photo from your gallery, or launch a calibrated preview case.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(4.dp))
            OutlinedButton(
                onClick = onTryPreview,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, colors.medicalTeal.copy(alpha = 0.5f))
            ) {
                Text("Explore Sample 12-Lead Case", color = colors.medicalTeal)
            }
        }
    }
}

@Composable
private fun RecentScanHistoryCard(
    item: ScanHistoryItem,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = CardioTheme.colors
    val severityColor = when (item.overallUrgency) {
        UrgencyLevel.CRITICAL -> colors.alertCrimson
        UrgencyLevel.CAUTION -> colors.cautionAmber
        UrgencyLevel.BORDERLINE -> colors.electricIndigo
        UrgencyLevel.NORMAL -> colors.clinicalMint
    }
    val dateStr = remember(item.timestampMillis) {
        SimpleDateFormat("MMM d • HH:mm", Locale.US).format(Date(item.timestampMillis))
    }

    Card(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, colors.cardBorder),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("history_item_${item.id.take(8)}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Heart rate pill with severity dot
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(severityColor.copy(alpha = 0.14f))
                    .border(1.dp, severityColor.copy(alpha = 0.45f), RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "${item.heartRateBpm}",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 19.sp,
                        color = severityColor
                    )
                    Text(
                        text = "BPM",
                        style = MaterialTheme.typography.labelSmall,
                        color = severityColor.copy(alpha = 0.85f)
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(severityColor)
                    )
                    Text(
                        text = item.primaryRhythm,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (!item.topAlertSummary.isNullOrBlank()) {
                    Text(
                        text = item.topAlertSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = severityColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = dateStr,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "• ${item.layoutLabel} • Trust ${item.trustScorePercent}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            IconButton(
                onClick = onDelete,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.DeleteOutline,
                    contentDescription = "Delete scan",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
