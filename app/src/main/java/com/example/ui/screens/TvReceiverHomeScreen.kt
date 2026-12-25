package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.connectivity.DirectIpNetworkState
import com.example.connectivity.QrCodeUtils
import com.example.data.AppPreferences
import com.example.data.FormatUtils
import com.example.data.TransferHistoryEntity
import com.example.model.PairingPayload
import com.example.model.TransferDirection
import com.example.model.TransferSessionState
import com.example.model.TransferStatus
import com.example.ui.components.JaasFocusableCard
import com.example.ui.components.QrCodeCard
import com.example.ui.components.StatusPill
import com.example.ui.components.fileTypeIcon
import com.example.ui.theme.JetBrainsMonoFontFamily

/**
 * Dedicated Android TV Receiver interface optimized for landscape TV screens
 * and D-pad / remote control focus navigation.
 */
@Composable
fun TvReceiverHomeScreen(
    preferences: AppPreferences,
    isReceiverRunning: Boolean,
    pairingPin: String,
    pairingPayload: PairingPayload,
    transferHistory: List<TransferHistoryEntity>,
    onStartReceiver: () -> Unit,
    onStopReceiver: () -> Unit,
    onRegeneratePin: () -> Unit,
    onOpenFile: (String?, String, String) -> Unit,
    onNavigateHistory: () -> Unit,
    onNavigateSettings: () -> Unit,
    directIpState: DirectIpNetworkState = DirectIpNetworkState(),
    activePort: Int = AppPreferences.DEFAULT_TRANSFER_PORT,
    transferSession: TransferSessionState = TransferSessionState(),
    onRefreshDirectIp: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    LaunchedEffect(Unit) {
        if (!isReceiverRunning) {
            onStartReceiver()
        }
    }

    val primaryFocusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        runCatching { primaryFocusRequester.requestFocus() }
    }

    val qrBitmap = remember(pairingPayload) {
        if (pairingPayload.ipAddress.isNotBlank()) {
            QrCodeUtils.generateQrBitmap(pairingPayload.toUriString(), 540)
        } else null
    }

    val receivedFiles = remember(transferHistory) {
        transferHistory.filter {
            it.direction == TransferDirection.RECEIVED.name &&
                it.status == TransferStatus.COMPLETED.name &&
                !it.savedUri.isNullOrBlank()
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag("tv_home_screen")
    ) {
        val horizontalSafePadding = if (maxWidth >= 900.dp) 28.dp else 20.dp
        val verticalSafePadding = if (maxHeight >= 520.dp) 20.dp else 14.dp
        val useLandscapeTwoPane = maxWidth >= 680.dp
        val showSaveFolderHint = maxWidth >= 780.dp

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = horizontalSafePadding, vertical = verticalSafePadding),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Top TV Header Bar (full-width, aligned cleanly within TV safe margins)
            TvHeaderBar(
                deviceName = preferences.deviceName,
                saveFolderLabel = preferences.saveFolderLabel,
                isReceiverRunning = isReceiverRunning,
                showSaveFolderHint = showSaveFolderHint
            )

            if (useLandscapeTwoPane) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(20.dp)
                ) {
                    // Left Pane: QR Code, Pairing Code, and Receive Controls
                    Column(
                        modifier = Modifier
                            .weight(1.12f)
                            .fillMaxHeight()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        TvPairingControlPanel(
                            qrBitmap = qrBitmap,
                            pairingPin = pairingPin,
                            isReceiverRunning = isReceiverRunning,
                            primaryFocusRequester = primaryFocusRequester,
                            onToggleReceiver = {
                                if (isReceiverRunning) onStopReceiver() else onStartReceiver()
                            },
                            onRegeneratePin = onRegeneratePin,
                            onNavigateSettings = onNavigateSettings
                        )
                        TvDirectIpEndpointCard(
                            deviceName = preferences.deviceName,
                            directIpState = directIpState,
                            activePort = activePort,
                            isReceiverRunning = isReceiverRunning,
                            transferSession = transferSession,
                            onRefreshIp = onRefreshDirectIp
                        )
                    }

                    // Right Pane: Received Files Panel aligned flush beside Pairing Panel
                    TvReceivedFilesPanel(
                        receivedFiles = receivedFiles,
                        onOpenFile = onOpenFile,
                        onNavigateHistory = onNavigateHistory,
                        modifier = Modifier
                            .weight(0.88f)
                            .fillMaxHeight()
                    )
                }
            } else {
                // Graceful stacked fallback if rendered on a narrow/portrait window
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    TvPairingControlPanel(
                        qrBitmap = qrBitmap,
                        pairingPin = pairingPin,
                        isReceiverRunning = isReceiverRunning,
                        primaryFocusRequester = primaryFocusRequester,
                        onToggleReceiver = {
                            if (isReceiverRunning) onStopReceiver() else onStartReceiver()
                        },
                        onRegeneratePin = onRegeneratePin,
                        onNavigateSettings = onNavigateSettings
                    )
                    TvDirectIpEndpointCard(
                        deviceName = preferences.deviceName,
                        directIpState = directIpState,
                        activePort = activePort,
                        isReceiverRunning = isReceiverRunning,
                        transferSession = transferSession,
                        onRefreshIp = onRefreshDirectIp
                    )
                    TvReceivedFilesPanel(
                        receivedFiles = receivedFiles,
                        onOpenFile = onOpenFile,
                        onNavigateHistory = onNavigateHistory,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 240.dp, max = 380.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun TvHeaderBar(
    deviceName: String,
    saveFolderLabel: String,
    isReceiverRunning: Boolean,
    showSaveFolderHint: Boolean
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("tv_header_bar"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.weight(1f)
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_jaas_share_emblem),
                contentDescription = "JAAS SHARE TV",
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp))
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "JAAS SHARE",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Tv,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = deviceName,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    StatusPill(
                        text = if (isReceiverRunning) "Ready to Receive" else "Paused",
                        color = if (isReceiverRunning) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        if (showSaveFolderHint) {
            Spacer(modifier = Modifier.width(12.dp))
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.FolderOpen,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = saveFolderLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun TvPairingControlPanel(
    qrBitmap: android.graphics.Bitmap?,
    pairingPin: String,
    isReceiverRunning: Boolean,
    primaryFocusRequester: FocusRequester,
    onToggleReceiver: () -> Unit,
    onRegeneratePin: () -> Unit,
    onNavigateSettings: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("tv_pairing_panel")
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp)
        ) {
            val sideBySide = maxWidth >= 420.dp
            val qrSize = when {
                maxWidth >= 520.dp -> 184.dp
                maxWidth >= 420.dp -> 154.dp
                else -> 150.dp
            }
            val pinFontSize = if (maxWidth >= 500.dp) 34.sp else 28.sp

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (sideBySide) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        QrCodeCard(
                            bitmap = qrBitmap,
                            caption = "Scan with Phone",
                            qrSize = qrSize
                        )

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "PAIRING CODE",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                            Text(
                                text = pairingPin.chunked(3).joinToString(" "),
                                fontFamily = JetBrainsMonoFontFamily,
                                fontSize = pinFontSize,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("tv_pairing_pin")
                            )
                            Text(
                                text = "Scan the QR code or enter this code on your phone to send files.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            TvPrimaryActionButton(
                                text = if (isReceiverRunning) "RECEIVER ACTIVE" else "RECEIVE FILES",
                                icon = if (isReceiverRunning) Icons.Default.PowerSettingsNew else Icons.Default.Download,
                                isActive = isReceiverRunning,
                                onClick = onToggleReceiver,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(primaryFocusRequester)
                                    .testTag("tv_receive_toggle_button")
                            )
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        QrCodeCard(
                            bitmap = qrBitmap,
                            caption = "Scan with Phone",
                            qrSize = qrSize
                        )
                        Text(
                            text = "PAIRING CODE",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                        Text(
                            text = pairingPin.chunked(3).joinToString(" "),
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 30.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.testTag("tv_pairing_pin")
                        )
                        TvPrimaryActionButton(
                            text = if (isReceiverRunning) "RECEIVER ACTIVE" else "RECEIVE FILES",
                            icon = if (isReceiverRunning) Icons.Default.PowerSettingsNew else Icons.Default.Download,
                            isActive = isReceiverRunning,
                            onClick = onToggleReceiver,
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(primaryFocusRequester)
                                .testTag("tv_receive_toggle_button")
                        )
                    }
                }

                // Full-width secondary action row so New Code & Settings have generous TV-sized width
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    TvSecondaryActionButton(
                        text = "New Code",
                        icon = Icons.Default.Refresh,
                        onClick = onRegeneratePin,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("tv_new_code_button")
                    )
                    TvSecondaryActionButton(
                        text = "Settings",
                        icon = Icons.Default.Settings,
                        onClick = onNavigateSettings,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("tv_settings_button")
                    )
                }
            }
        }
    }
}

@Composable
private fun TvReceivedFilesPanel(
    receivedFiles: List<TransferHistoryEntity>,
    onOpenFile: (String?, String, String) -> Unit,
    onNavigateHistory: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.testTag("tv_received_panel"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Received Files (${receivedFiles.size})",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            TvSecondaryActionButton(
                text = "All History",
                icon = null,
                onClick = onNavigateHistory,
                modifier = Modifier.testTag("tv_all_history_button")
            )
        }

        if (receivedFiles.isEmpty()) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Download,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(44.dp)
                        )
                        Text(
                            text = "Waiting for files from your phone",
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = "Open JAAS SHARE on your Android phone, select videos, music, or photos, and scan the QR code.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(receivedFiles, key = { it.id }) { file ->
                    JaasFocusableCard(
                        onClick = {
                            onOpenFile(file.savedUri, file.mimeType, file.fileName)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("tv_received_item_${file.id}")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = fileTypeIcon(file.mimeType, file.fileName),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(28.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = file.fileName,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val tvFileSubtitle = buildString {
                                    append(FormatUtils.formatBytes(file.fileSizeBytes))
                                    if (file.activeDurationMillis > 0L) {
                                        append(" • ")
                                        append(FormatUtils.formatDuration(file.activeDurationMillis))
                                    }
                                    append(" • From ")
                                    append(file.peerName)
                                }
                                Text(
                                    text = tvFileSubtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = "Open file",
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TvPrimaryActionButton(
    text: String,
    icon: ImageVector,
    isActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var isFocused by remember { mutableStateOf(false) }
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (isActive) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
        ),
        border = if (isFocused) BorderStroke(2.5.dp, MaterialTheme.colorScheme.onPrimary) else null,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        modifier = modifier
            .heightIn(min = 52.dp)
            .onFocusChanged { isFocused = it.isFocused }
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun TvSecondaryActionButton(
    text: String,
    icon: ImageVector?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var isFocused by remember { mutableStateOf(false) }
    OutlinedButton(
        onClick = onClick,
        border = BorderStroke(
            width = if (isFocused) 2.5.dp else 1.dp,
            color = if (isFocused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
        ),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        modifier = modifier
            .heightIn(min = 48.dp)
            .onFocusChanged { isFocused = it.isFocused }
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
        }
        Text(
            text = text,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun TvDirectIpEndpointCard(
    deviceName: String,
    directIpState: DirectIpNetworkState,
    activePort: Int,
    isReceiverRunning: Boolean,
    transferSession: TransferSessionState,
    onRefreshIp: () -> Unit
) {
    val hasIp = !directIpState.localIp.isNullOrBlank()
    val serverStatusText = when {
        !hasIp -> "Wi-Fi Disconnected"
        isReceiverRunning -> "Listening"
        else -> "Stopped"
    }
    val serverStatusColor = when {
        !hasIp -> MaterialTheme.colorScheme.error
        isReceiverRunning -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.tertiary
    }
    val connectionStatusText = when {
        !hasIp -> "No Wi-Fi"
        transferSession.isActive && transferSession.peerName.isNotBlank() ->
            "Transferring • ${transferSession.peerName}"
        isReceiverRunning -> "Waiting for sender"
        else -> "Server stopped"
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("tv_direct_ip_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Lan,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "Direct IP Receiver Endpoint",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                StatusPill(text = serverStatusText, color = serverStatusColor)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    TvEndpointRow(label = "Device", value = deviceName)
                    TvEndpointRow(
                        label = "Local IP",
                        value = directIpState.localIp ?: "Not connected to Wi-Fi",
                        mono = true,
                        valueTestTag = "tv_direct_ip_value"
                    )
                    TvEndpointRow(
                        label = "Port",
                        value = activePort.toString(),
                        mono = true,
                        valueTestTag = "tv_direct_port_value"
                    )
                    TvEndpointRow(label = "Status", value = connectionStatusText)
                }
                TvSecondaryActionButton(
                    text = "Refresh IP",
                    icon = Icons.Default.Refresh,
                    onClick = onRefreshIp,
                    modifier = Modifier.testTag("tv_refresh_ip_button")
                )
            }

            directIpState.ipChangedNotice?.let { notice ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.7f)
                ) {
                    Text(
                        text = notice,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                            .testTag("tv_ip_changed_notice")
                    )
                }
            }
        }
    }
}

@Composable
private fun TvEndpointRow(
    label: String,
    value: String,
    mono: Boolean = false,
    valueTestTag: String? = null
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "$label:",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = if (mono) JetBrainsMonoFontFamily else null,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = if (valueTestTag != null) Modifier.testTag(valueTestTag) else Modifier
        )
    }
}

