package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.AlertConfirmationType
import com.example.data.model.ClinicalIntervals
import com.example.data.model.DiagnosisCategory
import com.example.data.model.LeadMeasurement
import com.example.data.model.PatternDiagnosis
import com.example.data.model.UrgencyLevel
import com.example.ui.theme.CardioTheme
import com.example.ui.theme.JetBrainsMonoFontFamily
import java.util.Locale

private data class IntervalMetricCardData(
    val title: String,
    val valueText: String,
    val unit: String,
    val rangeLabel: String,
    val normalizedPosition: Float, // 0..1 bar indicator
    val isAbnormal: Boolean
)

@Composable
fun IntervalsBentoGrid(
    intervals: ClinicalIntervals
) {
    val colors = CardioTheme.colors

    val metrics = remember(intervals) {
        listOf(
            IntervalMetricCardData(
                title = "Heart Rate",
                valueText = "${intervals.heartRateBpm}",
                unit = "bpm",
                rangeLabel = "60–100",
                normalizedPosition = ((intervals.heartRateBpm - 35f) / 130f).coerceIn(0.05f, 0.98f),
                isAbnormal = intervals.heartRateBpm < 60 || intervals.heartRateBpm > 100
            ),
            IntervalMetricCardData(
                title = "RR Regularity",
                valueText = "${intervals.rrMeanMs}",
                unit = "ms",
                rangeLabel = intervals.rrRegularity.label,
                normalizedPosition = (1f - (intervals.rrStdDevMs / 160f)).coerceIn(0.1f, 0.96f),
                isAbnormal = intervals.rrRegularity.name == "IRREGULARLY_IRREGULAR"
            ),
            IntervalMetricCardData(
                title = "PR Interval",
                valueText = "${intervals.prMs}",
                unit = "ms",
                rangeLabel = "120–200",
                normalizedPosition = ((intervals.prMs - 80f) / 220f).coerceIn(0.05f, 0.98f),
                isAbnormal = intervals.prMs < 120 || intervals.prMs > 200
            ),
            IntervalMetricCardData(
                title = "QRS Duration",
                valueText = "${intervals.qrsMs}",
                unit = "ms",
                rangeLabel = "70–110",
                normalizedPosition = ((intervals.qrsMs - 55f) / 145f).coerceIn(0.05f, 0.98f),
                isAbnormal = intervals.qrsMs >= 120
            ),
            IntervalMetricCardData(
                title = "QT Interval",
                valueText = "${intervals.qtMs}",
                unit = "ms",
                rangeLabel = "340–440",
                normalizedPosition = ((intervals.qtMs - 260f) / 280f).coerceIn(0.05f, 0.98f),
                isAbnormal = intervals.qtMs > 460
            ),
            IntervalMetricCardData(
                title = "QTc Bazett",
                valueText = "${intervals.qtcBazettMs}",
                unit = "ms",
                rangeLabel = "<450",
                normalizedPosition = ((intervals.qtcBazettMs - 300f) / 260f).coerceIn(0.05f, 0.98f),
                isAbnormal = intervals.qtcBazettMs >= 460
            ),
            IntervalMetricCardData(
                title = "QTc Fridericia",
                valueText = "${intervals.qtcFridericiaMs}",
                unit = "ms",
                rangeLabel = "<450",
                normalizedPosition = ((intervals.qtcFridericiaMs - 300f) / 260f).coerceIn(0.05f, 0.98f),
                isAbnormal = intervals.qtcFridericiaMs >= 460
            ),
            IntervalMetricCardData(
                title = "Frontal Axis",
                valueText = "${intervals.frontalAxisDeg}°",
                unit = "",
                rangeLabel = intervals.axisClassification.label.replace(" Axis Deviation", "AD").replace(" Axis", ""),
                normalizedPosition = ((intervals.frontalAxisDeg + 90f) / 220f).coerceIn(0.05f, 0.98f),
                isAbnormal = intervals.frontalAxisDeg !in -30..90
            ),
            IntervalMetricCardData(
                title = "Sokolow-Lyon",
                valueText = String.format(Locale.US, "%.2f", intervals.sokolowLyonMv),
                unit = "mV",
                rangeLabel = "<3.5 mV",
                normalizedPosition = (intervals.sokolowLyonMv / 4.8f).coerceIn(0.05f, 0.98f),
                isAbnormal = intervals.sokolowLyonMv >= 3.5f
            )
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Intervals, Axis & Voltage",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = "0.05 Hz Real-Only",
                style = MaterialTheme.typography.labelSmall,
                color = colors.medicalTeal
            )
        }

        // 3x3 Bento-style grid
        metrics.chunked(3).forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                rowItems.forEach { metric ->
                    val accent = if (metric.isAbnormal) colors.cautionAmber else colors.medicalTeal
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(
                            1.dp,
                            if (metric.isAbnormal) colors.cautionAmber.copy(alpha = 0.5f) else colors.cardBorder
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Column(
                            modifier = Modifier.padding(11.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Text(
                                text = metric.title,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(
                                verticalAlignment = Alignment.Bottom,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = metric.valueText,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 18.sp,
                                    color = if (metric.isAbnormal) colors.cautionAmber else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1
                                )
                                if (metric.unit.isNotEmpty()) {
                                    Text(
                                        text = metric.unit,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(bottom = 2.dp)
                                    )
                                }
                            }
                            LinearProgressIndicator(
                                progress = { metric.normalizedPosition },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(CircleShape),
                                color = accent,
                                trackColor = MaterialTheme.colorScheme.surfaceVariant
                            )
                            Text(
                                text = metric.rangeLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun TwelveLeadMorphologyTable(
    measurements: List<LeadMeasurement>
) {
    val colors = CardioTheme.colors
    var expanded by remember { mutableStateOf(true) }
    val abnormalCount = measurements.count { it.isStAbnormal || it.hasPathologicalQ }

    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, colors.cardBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(vertical = 4.dp)
                    .testTag("lead_table_toggle"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "12-Lead ST & Morphology Table",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "ST @ J+40 ms vs TP baseline • $abnormalCount abnormal lead(s)",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (abnormalCount > 0) colors.alertCrimson else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse table" else "Expand table",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier.padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    // Column header
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Lead", style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(0.65f))
                        Text("ST (J+40)", style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(0.95f))
                        Text("T-Wave", style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(0.95f))
                        Text("Path Q", style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(0.65f))
                        Text("Territory", style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1.1f))
                    }

                    measurements.forEachIndexed { idx, lm ->
                        val stColor = when {
                            lm.stDeviationMm >= 1.0f && lm.isStAbnormal -> colors.alertCrimson
                            lm.stDeviationMm <= -0.5f -> colors.cautionAmber
                            else -> colors.clinicalMint
                        }
                        val stText = String.format(Locale.US, "%+.1f mm", lm.stDeviationMm)

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = lm.lead.label,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(0.65f)
                            )
                            Text(
                                text = stText,
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = if (lm.isStAbnormal) FontWeight.Bold else FontWeight.Medium,
                                fontSize = 12.sp,
                                color = stColor,
                                modifier = Modifier.weight(0.95f)
                            )
                            Text(
                                text = lm.tWaveStatus.label,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (lm.tWaveStatus.name == "HYPERACUTE" || lm.tWaveStatus.name == "INVERTED") {
                                    colors.cautionAmber
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(0.95f)
                            )
                            Text(
                                text = if (lm.hasPathologicalQ) "YES" else "—",
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = if (lm.hasPathologicalQ) FontWeight.Bold else FontWeight.Normal,
                                fontSize = 12.sp,
                                color = if (lm.hasPathologicalQ) colors.alertCrimson else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(0.65f)
                            )
                            Text(
                                text = lm.lead.territory.displayName.replace(" / Reciprocal", ""),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1.1f)
                            )
                        }
                        if (idx < measurements.lastIndex) {
                            HorizontalDivider(color = colors.cardBorder.copy(alpha = 0.45f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PatternExplorerSection(
    diagnoses: List<PatternDiagnosis>
) {
    val colors = CardioTheme.colors
    var selectedCategory by remember { mutableStateOf(DiagnosisCategory.ALL) }
    var searchQuery by remember { mutableStateOf("") }
    var showAll150 by remember { mutableStateOf(false) }
    var expandedIndex by remember { mutableStateOf<Int?>(null) }

    val filtered = remember(diagnoses, selectedCategory, searchQuery, showAll150) {
        diagnoses.filter { d ->
            val catOk = selectedCategory == DiagnosisCategory.ALL || d.category == selectedCategory
            val qOk = searchQuery.isBlank() || d.label.contains(searchQuery.trim(), ignoreCase = true)
            val visOk = showAll150 || searchQuery.isNotBlank() || d.isPositive || d.fusedProb >= 0.14f
            catOk && qOk && visOk
        }
    }

    val positiveCount = remember(diagnoses) { diagnoses.count { it.isPositive } }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "150-Pattern AI Diagnosis Explorer",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Text(
                    text = "$positiveCount positive pattern(s) • Dual-Pass ECGFounder",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(
                onClick = { showAll150 = !showAll150 },
                modifier = Modifier.testTag("toggle_all_150_button")
            ) {
                Text(if (showAll150) "Detected Only" else "Show All ${diagnoses.size}")
            }
        }

        // Search input
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("Search 150 cardiac patterns (e.g. STEMI, AFib, LBBB)...") },
            leadingIcon = {
                Icon(imageVector = Icons.Default.Search, contentDescription = null)
            },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { searchQuery = "" }) {
                        Icon(imageVector = Icons.Default.Close, contentDescription = "Clear search")
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("pattern_search_input")
        )

        // Category filter chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            DiagnosisCategory.entries.forEach { cat ->
                FilterChip(
                    selected = selectedCategory == cat,
                    onClick = { selectedCategory = cat },
                    label = { Text(cat.displayName) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = colors.electricIndigoContainer,
                        selectedLabelColor = colors.electricIndigo
                    ),
                    modifier = Modifier.testTag("category_chip_${cat.name.lowercase()}")
                )
            }
        }

        // Pattern cards (cap rendered items cleanly unless searching/expanded)
        val displayList = if (showAll150 || searchQuery.isNotBlank()) filtered.take(150) else filtered.take(18)

        if (displayList.isEmpty()) {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, colors.cardBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "No patterns match the current filter. Tap 'Show All' to inspect all 150 classes.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp)
                )
            }
        } else {
            displayList.forEach { diag ->
                val isExp = expandedIndex == diag.index
                PatternDiagnosisCard(
                    diagnosis = diag,
                    isExpanded = isExp,
                    onClick = { expandedIndex = if (isExp) null else diag.index }
                )
            }
        }
    }
}

@Composable
private fun PatternDiagnosisCard(
    diagnosis: PatternDiagnosis,
    isExpanded: Boolean,
    onClick: () -> Unit
) {
    val colors = CardioTheme.colors
    val accentColor = when {
        diagnosis.confirmationType == AlertConfirmationType.CONFIRMED_REAL_ALERT -> colors.alertCrimson
        diagnosis.confirmationType == AlertConfirmationType.IMPUTED_ONLY_VERIFY_VISUALLY -> colors.cautionAmber
        diagnosis.isPositive && diagnosis.urgency == UrgencyLevel.CRITICAL -> colors.alertCrimson
        diagnosis.isPositive && diagnosis.urgency == UrgencyLevel.CAUTION -> colors.cautionAmber
        diagnosis.isPositive -> colors.medicalTeal
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Card(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            width = if (diagnosis.isPositive) 1.2.dp else 1.dp,
            color = if (diagnosis.isPositive) accentColor.copy(alpha = 0.5f) else colors.cardBorder
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = diagnosis.label,
                        style = MaterialTheme.typography.titleSmall,
                        color = if (diagnosis.isPositive) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = accentColor.copy(alpha = 0.14f)
                        ) {
                            Text(
                                text = if (diagnosis.isPositive) diagnosis.confirmationType.badgeLabel else "BELOW THRESHOLD",
                                style = MaterialTheme.typography.labelSmall,
                                color = accentColor,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                        Text(
                            text = diagnosis.category.displayName,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "${(diagnosis.fusedProb * 100).toInt()}%",
                        fontFamily = JetBrainsMonoFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        color = accentColor
                    )
                    Text(
                        text = "thr ${(diagnosis.threshold * 100).toInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Dual-Pass comparison mini strip
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                PassScorePill(
                    label = "Real-Only",
                    prob = diagnosis.realTiledProb,
                    barColor = colors.medicalTeal,
                    modifier = Modifier.weight(1f)
                )
                PassScorePill(
                    label = "Imputed",
                    prob = diagnosis.imputedProb,
                    barColor = colors.imputedViolet,
                    modifier = Modifier.weight(1f)
                )
                PassScorePill(
                    label = "Fused",
                    prob = diagnosis.fusedProb,
                    barColor = accentColor,
                    modifier = Modifier.weight(1f)
                )
            }

            AnimatedVisibility(visible = isExpanded) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                ) {
                    Text(
                        text = diagnosis.clinicalNote,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun PassScorePill(
    label: String,
    prob: Float,
    barColor: Color,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                "${(prob * 100).toInt()}%",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        LinearProgressIndicator(
            progress = { prob.coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
            color = barColor,
            trackColor = MaterialTheme.colorScheme.surfaceVariant
        )
    }
}
