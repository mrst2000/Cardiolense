package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.unit.dp
import com.example.data.model.ModelPackState
import com.example.data.model.UnetChannelMapping
import com.example.ml.ModelPackManager
import com.example.ui.theme.CardioTheme
import com.example.ui.theme.JetBrainsMonoFontFamily

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelInspectorSheet(
    state: ModelPackState,
    currentUrl: String,
    channelMapping: UnetChannelMapping,
    onDismiss: () -> Unit,
    onDownloadUrl: (String) -> Unit,
    onCancelDownload: () -> Unit,
    onImportLocalZip: () -> Unit,
    onDeleteCachedModels: () -> Unit,
    onUpdateChannelMapping: (UnetChannelMapping) -> Unit
) {
    val colors = CardioTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var editableUrl by remember(currentUrl) { mutableStateOf(currentUrl) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(vertical = 12.dp)
                    .width(40.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(colors.cardBorder)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Sheet Title & Accelerator pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Offline AI Pack & Pipeline",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "LiteRT 2.3.0 CompiledModel • Zero Cloud Telemetry",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Surface(
                    shape = CircleShape,
                    color = colors.electricIndigoContainer,
                    border = BorderStroke(1.dp, colors.electricIndigo.copy(alpha = 0.5f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Memory,
                            contentDescription = null,
                            tint = colors.electricIndigo,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = state.activeAccelerator,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.electricIndigo
                        )
                    }
                }
            }

            // Editable GitHub Release ZIP URL
            OutlinedTextField(
                value = editableUrl,
                onValueChange = { editableUrl = it },
                label = { Text("GitHub Release Model Pack ZIP URL") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("model_pack_url_input")
            )

            // Download / Extracting Progress
            if (state.isDownloading || state.isExtracting) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (state.isExtracting || state.totalMb <= 0f) {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(8.dp).clip(CircleShape),
                            color = colors.medicalTeal
                        )
                    } else {
                        LinearProgressIndicator(
                            progress = { state.downloadProgress },
                            modifier = Modifier.fillMaxWidth().height(8.dp).clip(CircleShape),
                            color = colors.medicalTeal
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
                            TextButton(onClick = onCancelDownload) {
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

                // Action buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { onDownloadUrl(editableUrl) },
                        modifier = Modifier
                            .weight(1.2f)
                            .height(48.dp)
                            .testTag("sheet_download_pack_button"),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.medicalTeal,
                            contentColor = Color(0xFF061018)
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp)
                    ) {
                        Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Download / Update", fontWeight = FontWeight.Bold)
                    }

                    OutlinedButton(
                        onClick = onImportLocalZip,
                        modifier = Modifier
                            .weight(0.9f)
                            .height(48.dp)
                            .testTag("sheet_import_zip_button"),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, colors.cardBorder),
                        contentPadding = PaddingValues(horizontal = 10.dp)
                    ) {
                        Icon(Icons.Default.FolderZip, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(5.dp))
                        Text("Local ZIP")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    TextButton(
                        onClick = { editableUrl = ModelPackManager.DEFAULT_MODEL_PACK_URL }
                    ) {
                        Text("Reset Default URL")
                    }
                    TextButton(
                        onClick = onDeleteCachedModels,
                        modifier = Modifier.testTag("delete_cached_models_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteForever,
                            contentDescription = null,
                            tint = colors.alertCrimson,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Delete Cached Models", color = colors.alertCrimson)
                    }
                }
            }

            HorizontalDivider(color = colors.cardBorder)

            // Unpacked Files Inventory (5 target files)
            Text(
                text = "Model Pack Files (filesDir/models/)",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                state.files.forEach { file ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                        border = BorderStroke(
                            1.dp,
                            if (file.isPresent) colors.clinicalMint.copy(alpha = 0.4f) else colors.cardBorder
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = if (file.isPresent) Icons.Default.CheckCircle else Icons.Default.ErrorOutline,
                                contentDescription = null,
                                tint = if (file.isPresent) colors.clinicalMint else colors.cautionAmber,
                                modifier = Modifier.size(20.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = file.fileName,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "${file.displayName} • ${file.source}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = file.sizeMbFormatted,
                                fontFamily = JetBrainsMonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (file.isPresent) colors.medicalTeal else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = colors.cardBorder)

            // U-Net 4-Channel Mapping Verification Setting
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Open-ECG-Digitizer U-Net Output Channel Mapping",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Verified Open-ECG-Digitizer softmax order: Ch0=Grid, Ch1=Text, Ch2=Signal/Trace, Ch3=Background.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !channelMapping.autoDetect && channelMapping.traceChannel == 2 && channelMapping.gridChannel == 0,
                        onClick = { onUpdateChannelMapping(UnetChannelMapping(traceChannel = 2, gridChannel = 0, textChannel = 1, backgroundChannel = 3, autoDetect = false)) },
                        label = { Text("Verified (2:Trace, 0:Grid)") }
                    )
                    FilterChip(
                        selected = channelMapping.autoDetect,
                        onClick = { onUpdateChannelMapping(UnetChannelMapping(traceChannel = 2, gridChannel = 0, textChannel = 1, backgroundChannel = 3, autoDetect = true)) },
                        label = { Text("Auto-Detect") }
                    )
                }
            }

            // Per-Stage Execution Timings from Last Scan
            if (state.lastTimings.isNotEmpty()) {
                HorizontalDivider(color = colors.cardBorder)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Speed,
                        contentDescription = null,
                        tint = colors.electricIndigo,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Last Scan Sequential Timings",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    state.lastTimings.forEach { t ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "${t.stage.stepNumber}. ${t.stage.title}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "${t.durationMs} ms (${t.acceleratorUsed})",
                                fontFamily = JetBrainsMonoFontFamily,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.medicalTeal
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
