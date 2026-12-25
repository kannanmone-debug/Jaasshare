package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PhonelinkSetup
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.connectivity.QrCodeUtils
import com.example.data.FormatUtils
import com.example.model.DeviceCapabilities
import com.example.model.DiscoveredDevice
import com.example.model.PairingPayload
import com.example.model.SelectedFileItem
import com.example.ui.components.DeviceAvatar
import com.example.ui.components.JaasFocusableCard
import com.example.ui.components.JaasTopBar
import com.example.ui.components.ManualIpPinDialog
import com.example.ui.components.OfflineQrScannerDialog
import com.example.ui.components.QrCodeCard
import com.example.ui.theme.JetBrainsMonoFontFamily

private enum class PhoneRole {
    OLD_PHONE,
    NEW_PHONE
}

/**
 * vivo EasyShare-inspired Phone Transfer mode for moving photos, videos, music, documents,
 * and user-accessible files from an Old Phone to a New Phone via QR pairing or Nearby Discovery.
 */
@Composable
fun PhoneTransferScreen(
    selectedFiles: List<SelectedFileItem>,
    nearbyDevices: List<DiscoveredDevice>,
    capabilities: DeviceCapabilities,
    pairingPin: String,
    pairingPayload: PairingPayload,
    isReceiverRunning: Boolean,
    defaultPort: Int,
    onAddUris: (List<Uri>) -> Unit,
    onClearSelection: () -> Unit,
    onStartReceiver: () -> Unit,
    onRefreshNearby: () -> Unit,
    onSendToDevice: (DiscoveredDevice, String) -> Unit,
    onSendManual: (String, Int, String) -> Unit,
    onSendByQr: (PairingPayload) -> Boolean,
    onNavigateHistory: () -> Unit,
    onNavigateProgress: () -> Unit,
    onNavigateBack: () -> Unit,
    onShowMessage: (String) -> Unit
) {
    var role by remember { mutableStateOf(PhoneRole.OLD_PHONE) }
    var showQrScanner by remember { mutableStateOf(false) }
    var showManualDialog by remember { mutableStateOf(false) }
    var pendingDevice by remember { mutableStateOf<DiscoveredDevice?>(null) }

    val photosLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 50)
    ) { uris -> if (uris.isNotEmpty()) onAddUris(uris) }

    val documentsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> if (uris.isNotEmpty()) onAddUris(uris) }

    LaunchedEffect(role) {
        if (role == PhoneRole.NEW_PHONE) {
            if (!isReceiverRunning) onStartReceiver()
        } else {
            onRefreshNearby()
        }
    }

    val totalBytes = remember(selectedFiles) { selectedFiles.sumOf { it.sizeBytes } }
    val qrBitmap = remember(pairingPayload) {
        if (pairingPayload.ipAddress.isNotBlank()) {
            QrCodeUtils.generateQrBitmap(pairingPayload.toUriString(), 520)
        } else null
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            JaasTopBar(
                title = "Phone Transfer",
                subtitle = "Old Phone to New Phone",
                onNavigateBack = onNavigateBack,
                actions = {
                    OutlinedButton(
                        onClick = onNavigateHistory,
                        modifier = Modifier.padding(end = 8.dp)
                    ) {
                        Icon(Icons.Default.History, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("History")
                    }
                }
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
                    .widthIn(max = 660.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Old Phone vs New Phone Role Switcher
                item {
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        SegmentedButton(
                            selected = role == PhoneRole.OLD_PHONE,
                            onClick = { role = PhoneRole.OLD_PHONE },
                            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                            modifier = Modifier.testTag("phone_transfer_old_tab")
                        ) {
                            Text("Old Phone (Send)")
                        }
                        SegmentedButton(
                            selected = role == PhoneRole.NEW_PHONE,
                            onClick = { role = PhoneRole.NEW_PHONE },
                            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                            modifier = Modifier.testTag("phone_transfer_new_tab")
                        ) {
                            Text("New Phone (Receive)")
                        }
                    }
                }

                if (role == PhoneRole.NEW_PHONE) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(22.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.PhonelinkSetup,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.size(34.dp)
                                )
                                Text(
                                    text = "Ready to Receive on This Phone",
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "On your Old Phone, open Phone Transfer, select your photos, videos, music, and documents, then scan this QR code.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                QrCodeCard(
                                    bitmap = qrBitmap,
                                    caption = "Scan from Old Phone",
                                    qrSize = 210.dp
                                )
                                Text(
                                    text = "Pairing Code: ${pairingPin.chunked(3).joinToString(" ")}",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    fontSize = 22.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                } else {
                    // Old Phone Content Categories (User-accessible files via Android SAF / Photo Picker)
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                text = "Choose what to move to your New Phone",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "Transfers original-quality photos, videos, music, documents, and other user-accessible files directly offline.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CategoryTransferCard(
                                    title = "Photos",
                                    icon = Icons.Default.Image,
                                    onClick = {
                                        photosLauncher.launch(
                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                        )
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("phone_transfer_pick_photos")
                                )
                                CategoryTransferCard(
                                    title = "Videos",
                                    icon = Icons.Default.VideoLibrary,
                                    onClick = {
                                        photosLauncher.launch(
                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                                        )
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("phone_transfer_pick_videos")
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CategoryTransferCard(
                                    title = "Music",
                                    icon = Icons.Default.AudioFile,
                                    onClick = { documentsLauncher.launch(arrayOf("audio/*")) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("phone_transfer_pick_music")
                                )
                                CategoryTransferCard(
                                    title = "Documents",
                                    icon = Icons.Default.Description,
                                    onClick = {
                                        documentsLauncher.launch(
                                            arrayOf("application/pdf", "text/*", "application/msword", "application/vnd.openxmlformats-officedocument.*")
                                        )
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("phone_transfer_pick_docs")
                                )
                            }

                            CategoryTransferCard(
                                title = "Other User-Accessible Files",
                                icon = Icons.Default.FolderOpen,
                                onClick = { documentsLauncher.launch(arrayOf("*/*")) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("phone_transfer_pick_other")
                            )
                        }
                    }

                    // Selected Summary + Connect to New Phone
                    item {
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column {
                                        Text(
                                            text = "${selectedFiles.size} file(s) ready",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = "Total size: ${FormatUtils.formatBytes(totalBytes)}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (selectedFiles.isNotEmpty()) {
                                        OutlinedButton(onClick = onClearSelection) {
                                            Text("Clear")
                                        }
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    if (capabilities.hasCamera) {
                                        Button(
                                            onClick = { showQrScanner = true },
                                            enabled = selectedFiles.isNotEmpty(),
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 50.dp)
                                                .testTag("phone_transfer_scan_qr")
                                        ) {
                                            Icon(Icons.Default.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Scan New Phone QR")
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = { showManualDialog = true },
                                        enabled = selectedFiles.isNotEmpty(),
                                        modifier = Modifier.heightIn(min = 50.dp)
                                    ) {
                                        Text("Manual")
                                    }
                                }
                            }
                        }
                    }

                    if (nearbyDevices.isNotEmpty()) {
                        item {
                            Text(
                                text = "Nearby New Phones",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        items(nearbyDevices, key = { it.id }) { dev ->
                            JaasFocusableCard(
                                onClick = {
                                    if (selectedFiles.isEmpty()) {
                                        onShowMessage("Select files to transfer first")
                                    } else {
                                        pendingDevice = dev
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    DeviceAvatar(deviceType = dev.deviceType, size = 44.dp)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = dev.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "Device found • Tap to transfer",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.secondary
                                        )
                                    }
                                    Icon(
                                        imageVector = Icons.Default.PhoneAndroid,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                }

                item { Spacer(modifier = Modifier.height(16.dp)) }
            }
        }
    }

    if (showQrScanner) {
        OfflineQrScannerDialog(
            onDismiss = { showQrScanner = false },
            onQrScanned = { raw ->
                showQrScanner = false
                val payload = PairingPayload.parse(raw)
                if (payload == null) {
                    onShowMessage("Unrecognized JAAS SHARE QR code")
                } else if (onSendByQr(payload)) {
                    onNavigateProgress()
                }
            }
        )
    }

    if (showManualDialog) {
        ManualIpPinDialog(
            initialPort = defaultPort,
            onDismiss = { showManualDialog = false },
            onConfirm = { ip, port, pin ->
                showManualDialog = false
                onSendManual(ip, port, pin)
                onNavigateProgress()
            }
        )
    }

    pendingDevice?.let { dev ->
        ManualIpPinDialog(
            initialIp = dev.ipAddress ?: dev.bluetoothAddress.orEmpty(),
            initialPort = dev.port,
            peerTitle = "Transfer to ${dev.name}",
            lockIp = true,
            onDismiss = { pendingDevice = null },
            onConfirm = { _, _, pin ->
                pendingDevice = null
                onSendToDevice(dev, pin)
                onNavigateProgress()
            }
        )
    }
}

@Composable
private fun CategoryTransferCard(
    title: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    JaasFocusableCard(
        onClick = onClick,
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
        cornerRadius = 18.dp,
        modifier = modifier
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
