package com.example.ui.screens

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.ReportProblem
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.model.AlertConfirmationType
import com.example.data.model.CriticalAlertItem
import com.example.data.model.EcgDiagnosticReport
import com.example.data.model.TrustLevel
import com.example.data.model.UrgencyLevel
import com.example.ui.theme.CardioTheme
import com.example.ui.theme.JetBrainsMonoFontFamily
import java.util.Locale

@Composable
fun ReportScreen(
    report: EcgDiagnosticReport,
    onBack: () -> Unit,
    onRescan: () -> Unit,
    onShareReport: () -> Unit,
    onOpenModelInspector: () -> Unit
) {
    val colors = CardioTheme.colors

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
        ) {
            // Top App Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("report_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back to Home",
                            tint = MaterialTheme.colorScheme.onBackground
                        )
                    }
                    Column {
                        Text(
                            text = "Diagnostic Report",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = if (report.isPreviewMode) "Preview Mode • Real Kotlin DSP" else "Offline LiteRT • ${report.activeAccelerator}",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.medicalTeal
                        )
                    }
                }

                Row {
                    IconButton(
                        onClick = onOpenModelInspector,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Memory,
                            contentDescription = "Pipeline timings & models",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = onShareReport,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("report_share_icon_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = "Share ECG report",
                            tint = colors.medicalTeal
                        )
                    }
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Quality Gate warning banner (if blurry or glare detected)
                if (report.quality.hasWarning) {
                    item {
                        QualityWarningBanner(
                            message = report.quality.summaryMessage,
                            onRescan = onRescan
                        )
                    }
                }

                // 1. Hero Vital & Status Card
                item {
                    HeroVitalStatusCard(report = report)
                }

                // 2. Pinned Critical Alerts Banner (MI / ST / Critical Arrhythmia)
                if (report.criticalAlerts.isNotEmpty()) {
                    item {
                        CriticalAlertsSection(alerts = report.criticalAlerts)
                    }
                }

                // 3. Interactive Pinch-to-Zoom Waveform & Photo Overlay Inspector
                item {
                    WaveformViewer(report = report)
                }

                // 4. Complete Intervals, Axis & Voltage Bento Grid
                item {
                    IntervalsBentoGrid(intervals = report.intervals)
                }

                // 5. Expandable 12-Lead ST-Segment & Morphology Table
                item {
                    TwelveLeadMorphologyTable(measurements = report.intervals.leadMeasurements)
                }

                // 6. Full 150-Pattern AI Diagnosis Explorer
                item {
                    PatternExplorerSection(diagnoses = report.diagnoses)
                }

                // 7. Export CTA & Medical Disclaimer Footer
                item {
                    ExportAndDisclaimerFooter(
                        onShareReport = onShareReport,
                        onRescan = onRescan
                    )
                }

                item { Spacer(modifier = Modifier.height(20.dp)) }
            }
        }
    }
}

@Composable
private fun QualityWarningBanner(
    message: String,
    onRescan: () -> Unit
) {
    val colors = CardioTheme.colors
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = colors.cautionAmberContainer),
        border = BorderStroke(1.dp, colors.cautionAmber.copy(alpha = 0.65f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Warning,
                contentDescription = "Capture quality warning",
                tint = colors.cautionAmber,
                modifier = Modifier.size(24.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Capture Quality Advisory",
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.cautionAmber
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            OutlinedButton(
                onClick = onRescan,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, colors.cautionAmber),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text("Rescan", color = colors.cautionAmber)
            }
        }
    }
}

@Composable
private fun HeroVitalStatusCard(report: EcgDiagnosticReport) {
    val colors = CardioTheme.colors
    val urgencyColor = when (report.overallUrgency) {
        UrgencyLevel.CRITICAL -> colors.alertCrimson
        UrgencyLevel.CAUTION -> colors.cautionAmber
        UrgencyLevel.BORDERLINE -> colors.electricIndigo
        UrgencyLevel.NORMAL -> colors.clinicalMint
    }
    val urgencyContainer = when (report.overallUrgency) {
        UrgencyLevel.CRITICAL -> colors.alertCrimsonContainer
        UrgencyLevel.CAUTION -> colors.cautionAmberContainer
        UrgencyLevel.BORDERLINE -> colors.electricIndigoContainer
        UrgencyLevel.NORMAL -> colors.medicalTealContainer
    }

    val trustColor = when (report.trustReport.trustLevel) {
        TrustLevel.HIGH -> colors.clinicalMint
        TrustLevel.MEDIUM -> colors.cautionAmber
        TrustLevel.LOW -> colors.alertCrimson
    }

    // Heartbeat pulse scaled roughly to patient's HR
    val beatMs = (60_000 / report.intervals.heartRateBpm.coerceIn(45, 160)).coerceIn(380, 1300)
    val pulse = rememberInfiniteTransition(label = "hr_pulse")
    val heartScale by pulse.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.16f,
        animationSpec = infiniteRepeatable(
            animation = tween(beatMs / 2, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "heart_scale"
    )

    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, urgencyColor.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Top urgency & rhythm header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = CircleShape,
                    color = urgencyContainer,
                    border = BorderStroke(1.dp, urgencyColor.copy(alpha = 0.55f))
                ) {
                    Text(
                        text = report.overallUrgency.label.uppercase(Locale.US),
                        style = MaterialTheme.typography.labelSmall,
                        color = urgencyColor,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }

                Text(
                    text = report.calibration.detectedLayout.displayName,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Giant Stylized HR Readout + Primary Rhythm
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Favorite,
                        contentDescription = "Heart rate pulse",
                        tint = urgencyColor,
                        modifier = Modifier
                            .size(28.dp)
                            .padding(bottom = 8.dp)
                            .scale(heartScale)
                    )
                    Text(
                        text = "${report.intervals.heartRateBpm}",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 52.sp,
                        lineHeight = 54.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "bpm",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = report.primaryRhythm,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "${report.intervals.rrRegularity.label} • RR ${report.intervals.rrMeanMs} ms",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Calibration Verification Badge
            val calColor = if (report.calibration.hasCalibrationWarning) colors.cautionAmber else colors.medicalTeal
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (report.calibration.hasCalibrationWarning) colors.cautionAmberContainer else colors.medicalTealContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = if (report.calibration.hasCalibrationWarning) Icons.Default.Warning else Icons.Default.Verified,
                        contentDescription = null,
                        tint = calColor,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = report.calibration.badgeSummary,
                        style = MaterialTheme.typography.labelLarge,
                        color = calColor
                    )
                }
            }

            // Imputation Trust Score Meter (0-100%)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Shield,
                            contentDescription = null,
                            tint = trustColor,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Truth-Anchored Imputation Trust",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Text(
                        text = "${report.trustReport.scorePercent}% (${report.trustReport.trustLevel.label})",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        color = trustColor
                    )
                }
                LinearProgressIndicator(
                    progress = { (report.trustReport.scorePercent / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(7.dp)
                        .clip(CircleShape),
                    color = trustColor,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )
                Text(
                    text = report.trustReport.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun CriticalAlertsSection(alerts: List<CriticalAlertItem>) {
    val colors = CardioTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        alerts.forEach { alert ->
            val isConfirmedReal = alert.confirmationType == AlertConfirmationType.CONFIRMED_REAL_ALERT
            val accent = if (isConfirmedReal) colors.alertCrimson else colors.cautionAmber
            val bg = if (isConfirmedReal) colors.alertCrimsonContainer else colors.cautionAmberContainer

            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = bg),
                border = BorderStroke(1.5.dp, accent.copy(alpha = 0.75f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("critical_alert_banner")
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = if (isConfirmedReal) Icons.Default.ReportProblem else Icons.Default.Warning,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(20.dp)
                        )
                        Surface(
                            shape = CircleShape,
                            color = accent
                        ) {
                            Text(
                                text = alert.confirmationType.badgeLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isConfirmedReal) Color.White else Color(0xFF1A1000),
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
                            )
                        }
                    }

                    Text(
                        text = alert.title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    Text(
                        text = alert.territoryLabel,
                        style = MaterialTheme.typography.labelLarge,
                        color = accent
                    )

                    Text(
                        text = alert.detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.9f)
                    )
                }
            }
        }
    }
}

@Composable
private fun ExportAndDisclaimerFooter(
    onShareReport: () -> Unit,
    onRescan: () -> Unit
) {
    val colors = CardioTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = onShareReport,
                modifier = Modifier
                    .weight(1.3f)
                    .height(52.dp)
                    .testTag("export_share_report_button"),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.medicalTeal,
                    contentColor = Color(0xFF061018)
                )
            ) {
                Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.export_summary),
                    fontWeight = FontWeight.Bold
                )
            }

            OutlinedButton(
                onClick = onRescan,
                modifier = Modifier
                    .weight(0.75f)
                    .height(52.dp)
                    .testTag("report_rescan_button"),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, colors.cardBorder)
            ) {
                Icon(Icons.Default.CameraAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("New Scan")
            }
        }

        // Tasteful Clinical Safety Disclaimer Banner
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
            border = BorderStroke(1.dp, colors.cardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier.padding(14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top
            ) {
                Icon(
                    imageVector = Icons.Default.Info,
                    contentDescription = "Medical disclaimer",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp).padding(top = 2.dp)
                )
                Text(
                    text = stringResource(R.string.medical_disclaimer),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
