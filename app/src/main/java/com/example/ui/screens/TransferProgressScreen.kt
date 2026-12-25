package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Nfc
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.FormatUtils
import com.example.model.ConnectionMethod
import com.example.model.QueuedTransferJob
import com.example.model.TransferDirection
import com.example.model.TransferSessionState
import com.example.model.TransferStatus
import com.example.ui.components.DeviceAvatar
import com.example.ui.components.JaasTopBar
import com.example.ui.components.StatusPill
import com.example.ui.components.fileTypeIcon
import com.example.ui.theme.JetBrainsMonoFontFamily

@Composable
fun TransferProgressScreen(
    session: TransferSessionState,
    queuedTransfers: List<QueuedTransferJob>,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onOpenFile: (String?, String, String) -> Unit,
    onShareFile: (String, String, String) -> Unit,
    onRemoveQueued: (String) -> Unit,
    onDone: () -> Unit,
    onNavigateBack: () -> Unit
) {
    val isActive = session.isActive
    val isCompleted = session.status == TransferStatus.COMPLETED
    val isFailedOrCancelled = session.status in setOf(
        TransferStatus.FAILED,
        TransferStatus.CANCELLED,
        TransferStatus.REJECTED
    )

    val percent = (session.overallProgress * 100f).toInt().coerceIn(0, 100)
    val accentColor = when {
        isCompleted -> MaterialTheme.colorScheme.secondary
        isFailedOrCancelled -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.primary
    }

    val friendlyMilestone = when {
        session.isReconnecting -> "Reconnecting (${session.reconnectAttempt}/3)…"
        session.status == TransferStatus.CONNECTING -> "Connecting…"
        session.status == TransferStatus.AWAITING_APPROVAL -> "Waiting for receiver"
        session.status == TransferStatus.TRANSFERRING -> if (session.direction == TransferDirection.SENT) "Sending files" else "Receiving files"
        session.status == TransferStatus.VERIFYING -> "Finishing up…"
        session.status == TransferStatus.PAUSED -> "Transfer paused"
        session.status == TransferStatus.COMPLETED -> "Transfer completed"
        session.status == TransferStatus.CANCELLED -> "Transfer cancelled"
        session.status == TransferStatus.REJECTED -> "Transfer declined"
        session.status == TransferStatus.FAILED -> "Transfer failed"
        else -> "Ready"
    }

    val transportIcon = when (session.connectionMethod) {
        ConnectionMethod.SAME_WIFI -> Icons.Default.Wifi
        ConnectionMethod.DIRECT_IP -> Icons.Default.Lan
        ConnectionMethod.WIFI_DIRECT -> Icons.Default.WifiTethering
        ConnectionMethod.MOBILE_HOTSPOT -> Icons.Default.WifiTethering
        ConnectionMethod.BLUETOOTH -> Icons.Default.Bluetooth
        ConnectionMethod.NFC_TAP -> Icons.Default.Nfc
    }
    val transportColor = if (session.connectionMethod == ConnectionMethod.BLUETOOTH) {
        MaterialTheme.colorScheme.tertiary
    } else {
        MaterialTheme.colorScheme.primary
    }
    val effectiveAvgSpeed = if (session.averageSpeedBytesPerSec > 0L) {
        session.averageSpeedBytesPerSec
    } else {
        session.speedBytesPerSec
    }
    val effectivePeakSpeed = maxOf(session.peakSpeedBytesPerSec, effectiveAvgSpeed)
    val displayedRingSpeed = if (isCompleted) {
        "Avg ${FormatUtils.formatSpeed(effectiveAvgSpeed)}"
    } else {
        FormatUtils.formatSpeed(session.speedBytesPerSec)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            JaasTopBar(
                title = "Transfer Progress",
                subtitle = if (session.peerName.isNotBlank()) {
                    "${if (session.direction == TransferDirection.SENT) "To" else "From"} ${session.peerName}"
                } else {
                    friendlyMilestone
                },
                onNavigateBack = onNavigateBack
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 680.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Clean Live Progress Card
                item {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.35f))
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                StatusPill(
                                    text = friendlyMilestone,
                                    color = accentColor
                                )
                                StatusPill(
                                    text = session.connectionMethod.displayName,
                                    color = transportColor,
                                    icon = transportIcon,
                                    modifier = Modifier.testTag("transfer_transport_badge")
                                )
                            }

                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.size(156.dp)
                            ) {
                                if (session.status == TransferStatus.CONNECTING || session.status == TransferStatus.AWAITING_APPROVAL) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(144.dp),
                                        strokeWidth = 10.dp,
                                        color = accentColor,
                                        trackColor = MaterialTheme.colorScheme.surfaceContainerHigh
                                    )
                                } else {
                                    CircularProgressIndicator(
                                        progress = { session.overallProgress },
                                        modifier = Modifier.size(144.dp),
                                        strokeWidth = 10.dp,
                                        strokeCap = StrokeCap.Round,
                                        color = accentColor,
                                        trackColor = MaterialTheme.colorScheme.surfaceContainerHigh
                                    )
                                }

                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    if (isCompleted) {
                                        Icon(
                                            imageVector = Icons.Default.CheckCircle,
                                            contentDescription = "Transfer completed",
                                            tint = MaterialTheme.colorScheme.secondary,
                                            modifier = Modifier.size(32.dp)
                                        )
                                    } else if (isFailedOrCancelled) {
                                        Icon(
                                            imageVector = Icons.Default.Error,
                                            contentDescription = "Transfer error",
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(32.dp)
                                        )
                                    }
                                    Text(
                                        text = "$percent%",
                                        style = MaterialTheme.typography.headlineLarge,
                                        fontFamily = JetBrainsMonoFontFamily,
                                        color = accentColor,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = displayedRingSpeed,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.testTag("transfer_speed_text")
                                    )
                                }
                            }

                            Text(
                                text = session.statusMessage.ifBlank { friendlyMilestone },
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )

                            if (!session.errorMessage.isNullOrBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.errorContainer
                                ) {
                                    Text(
                                        text = session.errorMessage,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(10.dp)
                                    )
                                }
                            }

                            // Transfer Metrics: Transferred, Remaining, Time Left (active) / Total Time (completed)
                            val timeMetricLabel = when {
                                isCompleted -> "Total Time"
                                isActive -> "Time Left"
                                session.activeDurationMillis > 0L -> "Elapsed"
                                else -> "Time Left"
                            }
                            val timeMetricValue = when {
                                isCompleted -> FormatUtils.formatDuration(session.activeDurationMillis)
                                isActive -> FormatUtils.formatEta(session.etaSeconds)
                                session.activeDurationMillis > 0L -> FormatUtils.formatDuration(session.activeDurationMillis)
                                else -> "--"
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                TelemetryMetricBox(
                                    label = "Transferred",
                                    value = FormatUtils.formatBytes(session.transferredBytes),
                                    modifier = Modifier.weight(1f)
                                )
                                TelemetryMetricBox(
                                    label = "Remaining",
                                    value = FormatUtils.formatBytes(session.remainingBytes),
                                    modifier = Modifier.weight(1f)
                                )
                                TelemetryMetricBox(
                                    label = timeMetricLabel,
                                    value = timeMetricValue,
                                    labelTestTag = "transfer_time_metric_label",
                                    valueTestTag = "transfer_time_metric_value",
                                    modifier = Modifier.weight(1f)
                                )
                            }

                            // Active Direct IP Live & Average Speed Telemetry
                            if (isActive && session.connectionMethod == ConnectionMethod.DIRECT_IP && effectiveAvgSpeed > 0L) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    TelemetryMetricBox(
                                        label = "Live Speed",
                                        value = FormatUtils.formatSpeed(session.speedBytesPerSec),
                                        valueTestTag = "transfer_live_speed_value",
                                        modifier = Modifier.weight(1f)
                                    )
                                    TelemetryMetricBox(
                                        label = "Average",
                                        value = FormatUtils.formatSpeed(effectiveAvgSpeed),
                                        valueTestTag = "transfer_active_avg_speed_value",
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }

                            // Completed Transfer Speed Summary (Average, Peak, and Minimum Speed)
                            if (isCompleted && effectiveAvgSpeed > 0L) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    TelemetryMetricBox(
                                        label = "Average",
                                        value = FormatUtils.formatSpeed(effectiveAvgSpeed),
                                        valueTestTag = "transfer_avg_speed_value",
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (effectivePeakSpeed > 0L) {
                                        TelemetryMetricBox(
                                            label = "Peak",
                                            value = FormatUtils.formatSpeed(effectivePeakSpeed),
                                            valueTestTag = "transfer_peak_speed_value",
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    if (session.minSpeedBytesPerSec > 0L) {
                                        TelemetryMetricBox(
                                            label = "Min",
                                            value = FormatUtils.formatSpeed(session.minSpeedBytesPerSec),
                                            valueTestTag = "transfer_min_speed_value",
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                            }

                            // Action Controls
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                if (isActive) {
                                    OutlinedButton(
                                        onClick = onCancel,
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            contentColor = MaterialTheme.colorScheme.error
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 50.dp)
                                            .testTag("transfer_cancel_button")
                                    ) {
                                        Icon(Icons.Default.Cancel, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Cancel Transfer")
                                    }
                                } else {
                                    if (session.canRetry) {
                                        Button(
                                            onClick = onRetry,
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 50.dp)
                                                .testTag("transfer_retry_button")
                                        ) {
                                            Icon(Icons.Default.Replay, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Retry")
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = onDone,
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 50.dp)
                                            .testTag("transfer_done_button")
                                    ) {
                                        Text("Done")
                                    }
                                }
                            }
                        }
                    }
                }

                // Transfer Queue (when multiple transfers are lined up)
                if (queuedTransfers.isNotEmpty()) {
                    item {
                        Text(
                            text = "Up Next in Queue (${queuedTransfers.size})",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    items(queuedTransfers, key = { it.id }) { job ->
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                DeviceAvatar(deviceType = job.peerDeviceType, size = 40.dp)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "To ${job.peerName}",
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${job.fileCount} file(s) • ${FormatUtils.formatBytes(job.totalBytes)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(
                                    onClick = { onRemoveQueued(job.id) },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Remove queued transfer",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                // Per-file Progress + Open & Share Again for completed received files
                if (session.files.isNotEmpty()) {
                    item {
                        Text(
                            text = "Files (${session.files.size})",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    items(session.files, key = { "${it.index}_${it.fileName}" }) { item ->
                        val itemProgress = if (item.totalBytes > 0L) {
                            (item.transferredBytes.toFloat() / item.totalBytes.toFloat()).coerceIn(0f, 1f)
                        } else if (item.status == TransferStatus.COMPLETED) 1f else 0f

                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(
                                            imageVector = fileTypeIcon(item.mimeType, item.fileName),
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(22.dp)
                                        )
                                        Column {
                                            Text(
                                                text = item.fileName,
                                                style = MaterialTheme.typography.bodyMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            val itemSizeText = buildString {
                                                append("${FormatUtils.formatBytes(item.transferredBytes)} / ${FormatUtils.formatBytes(item.totalBytes)}")
                                                if (item.status == TransferStatus.COMPLETED && item.activeDurationMillis > 0L) {
                                                    append(" • ")
                                                    append(FormatUtils.formatDuration(item.activeDurationMillis))
                                                }
                                            }
                                            Text(
                                                text = itemSizeText,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }

                                    if (item.sha256Verified) {
                                        StatusPill(
                                            text = "Verified",
                                            color = MaterialTheme.colorScheme.secondary,
                                            icon = Icons.Default.VerifiedUser
                                        )
                                    }
                                }

                                LinearProgressIndicator(
                                    progress = { itemProgress },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(5.dp)
                                        .clip(RoundedCornerShape(4.dp)),
                                    color = if (item.status == TransferStatus.COMPLETED) {
                                        MaterialTheme.colorScheme.secondary
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    },
                                    trackColor = MaterialTheme.colorScheme.surface
                                )

                                if (item.status == TransferStatus.COMPLETED && !item.savedUri.isNullOrBlank() && session.direction == TransferDirection.RECEIVED) {
                                    var openFocused by remember { mutableStateOf(false) }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                                    ) {
                                        OutlinedButton(
                                            onClick = { onShareFile(item.savedUri, item.mimeType, item.fileName) },
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("transfer_share_again_button_${item.index}")
                                        ) {
                                            Icon(
                                                Icons.Default.Share,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Share Again")
                                        }
                                        Button(
                                            onClick = { onOpenFile(item.savedUri, item.mimeType, item.fileName) },
                                            border = if (openFocused) {
                                                BorderStroke(2.dp, MaterialTheme.colorScheme.onPrimary)
                                            } else {
                                                null
                                            },
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .onFocusChanged { openFocused = it.isFocused }
                                                .testTag("transfer_open_file_button_${item.index}")
                                        ) {
                                            Icon(
                                                Icons.AutoMirrored.Filled.OpenInNew,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Open")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                item { Spacer(modifier = Modifier.height(16.dp)) }
            }
        }
    }
}

@Composable
private fun TelemetryMetricBox(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    labelTestTag: String? = null,
    valueTestTag: String? = null
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = if (labelTestTag != null) Modifier.testTag(labelTestTag) else Modifier
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall,
                fontFamily = JetBrainsMonoFontFamily,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = if (valueTestTag != null) Modifier.testTag(valueTestTag) else Modifier
            )
        }
    }
}
