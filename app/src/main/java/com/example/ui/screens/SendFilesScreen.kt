package com.example.ui.screens

import android.app.Activity
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Nfc
import androidx.compose.material.icons.filled.PermMedia
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.connectivity.BluetoothTransferManager
import com.example.connectivity.DirectIpTransferManager
import com.example.connectivity.nfc.NfcReaderManager
import com.example.data.FormatUtils
import com.example.model.ConnectionMethod
import com.example.model.DeviceCapabilities
import com.example.model.DiscoveredDevice
import com.example.model.PairingPayload
import com.example.model.SelectedFileItem
import com.example.ui.components.DeviceAvatar
import com.example.ui.components.DirectIpConnectDialog
import com.example.ui.components.JaasFocusableCard
import com.example.ui.components.JaasTopBar
import com.example.ui.components.ManualIpPinDialog
import com.example.ui.components.NfcTapPulseBadge
import com.example.ui.components.OfflineQrScannerDialog
import com.example.ui.components.StatusPill
import com.example.ui.components.fileTypeIcon
import com.example.ui.components.methodIcon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun SendFilesScreen(
    selectedFiles: List<SelectedFileItem>,
    nearbyDevices: List<DiscoveredDevice>,
    lanScanning: Boolean,
    capabilities: DeviceCapabilities,
    nfcTapToShareEnabled: Boolean,
    nfcStatusMessage: String,
    defaultPort: Int,
    trustedDevicePins: Map<String, String> = emptyMap(),
    autoConnectTrustedDevices: Boolean = true,
    onAddUris: (List<Uri>) -> Unit,
    onRemoveFile: (String) -> Unit,
    onClearSelection: () -> Unit,
    onRefreshNearby: () -> Unit,
    onSendToDevice: (DiscoveredDevice, String) -> Unit,
    onSendManual: (String, Int, String) -> Unit,
    onSendByQr: (PairingPayload) -> Boolean,
    onNfcPaired: (PairingPayload) -> Boolean,
    onNfcError: (String) -> Unit,
    onResetNfcStatus: () -> Unit,
    onNavigateBack: () -> Unit,
    onNavigateProgress: () -> Unit,
    onShowMessage: (String) -> Unit,
    localIp: String? = null,
    onProbeDirectIp: suspend (String, Int) -> DirectIpTransferManager.ProbeResult = { _, _ ->
        DirectIpTransferManager.ProbeResult.Failed(
            DirectIpTransferManager.DirectIpError.DEVICE_UNREACHABLE,
            "Direct IP probe unavailable"
        )
    },
    onSendDirectIp: (String, Int, String) -> Boolean = { _, _, _ -> false }
) {
    val context = LocalContext.current
    val activity = context as? Activity
    var showQrScanner by remember { mutableStateOf(false) }
    var showManualDialog by remember { mutableStateOf(false) }
    var showDirectIpDialog by remember { mutableStateOf(false) }
    var pendingTargetDevice by remember { mutableStateOf<DiscoveredDevice?>(null) }

    fun resolveSavedPin(device: DiscoveredDevice): String? {
        if (!autoConnectTrustedDevices || !device.isTrusted) return null
        val target = device.name.trim().lowercase()
        return trustedDevicePins.entries.firstOrNull { it.key.lowercase() == target }?.value
    }

    fun triggerSendOrPrompt(device: DiscoveredDevice) {
        val savedPin = resolveSavedPin(device)
        if (!savedPin.isNullOrBlank()) {
            onSendToDevice(device, savedPin)
            onNavigateProgress()
        } else {
            pendingTargetDevice = device
        }
    }

    LaunchedEffect(Unit) {
        onRefreshNearby()
        onResetNfcStatus()
    }

    // Real NFC Reader Mode when device has NFC hardware, NFC is enabled, and feature is turned on
    val isNfcReaderActive = capabilities.hasNfc && capabilities.isNfcEnabled && nfcTapToShareEnabled
    DisposableEffect(activity, isNfcReaderActive) {
        if (activity != null && isNfcReaderActive) {
            NfcReaderManager.enableTapToPairReader(
                activity = activity,
                onDevicePaired = { payload ->
                    if (onNfcPaired(payload)) {
                        onNavigateProgress()
                    }
                },
                onError = { err -> onNfcError(err) }
            )
        }
        onDispose {
            if (activity != null && capabilities.hasNfc) {
                NfcReaderManager.disableTapToPairReader(activity)
            }
        }
    }

    // Zero-permission Android Storage Access Framework multi-document picker
    val openDocumentsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) onAddUris(uris)
    }

    // Zero-permission Android Photo Picker for Photos & Videos
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 50)
    ) { uris ->
        if (uris.isNotEmpty()) onAddUris(uris)
    }

    val totalSize = remember(selectedFiles) { selectedFiles.sumOf { it.sizeBytes } }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            JaasTopBar(
                title = "Send Files",
                subtitle = if (selectedFiles.isEmpty()) "Choose files to share"
                else "${selectedFiles.size} selected • ${FormatUtils.formatBytes(totalSize)}",
                onNavigateBack = onNavigateBack,
                actions = {
                    if (selectedFiles.isNotEmpty()) {
                        IconButton(
                            onClick = onClearSelection,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("send_clear_selection_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.ClearAll,
                                contentDescription = "Clear selected files",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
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
                    .widthIn(max = 680.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Quick Category Pickers
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Add Files",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            item {
                                CategoryPickerChip(
                                    label = "Photos & Videos",
                                    icon = Icons.Default.PermMedia,
                                    testTag = "pick_media_chip",
                                    onClick = {
                                        photoPickerLauncher.launch(
                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                                        )
                                    }
                                )
                            }
                            item {
                                CategoryPickerChip(
                                    label = "All Files",
                                    icon = Icons.Default.FolderOpen,
                                    testTag = "pick_all_files_chip",
                                    onClick = { openDocumentsLauncher.launch(arrayOf("*/*")) }
                                )
                            }
                            item {
                                CategoryPickerChip(
                                    label = "Music",
                                    icon = Icons.Default.AudioFile,
                                    testTag = "pick_audio_chip",
                                    onClick = { openDocumentsLauncher.launch(arrayOf("audio/*")) }
                                )
                            }
                            item {
                                CategoryPickerChip(
                                    label = "APKs",
                                    icon = Icons.Default.Android,
                                    testTag = "pick_apk_chip",
                                    onClick = {
                                        openDocumentsLauncher.launch(
                                            arrayOf("application/vnd.android.package-archive", "application/octet-stream")
                                        )
                                    }
                                )
                            }
                            item {
                                CategoryPickerChip(
                                    label = "Documents",
                                    icon = Icons.Default.Description,
                                    testTag = "pick_docs_chip",
                                    onClick = {
                                        openDocumentsLauncher.launch(
                                            arrayOf("application/pdf", "text/*", "application/msword", "application/vnd.openxmlformats-officedocument.*")
                                        )
                                    }
                                )
                            }
                            item {
                                CategoryPickerChip(
                                    label = "PDF",
                                    icon = Icons.Default.PictureAsPdf,
                                    testTag = "pick_pdf_chip",
                                    onClick = { openDocumentsLauncher.launch(arrayOf("application/pdf")) }
                                )
                            }
                            item {
                                CategoryPickerChip(
                                    label = "ZIP",
                                    icon = Icons.Default.FolderZip,
                                    testTag = "pick_zip_chip",
                                    onClick = { openDocumentsLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed")) }
                                )
                            }
                        }
                    }
                }

                // Selected Files Summary Card
                item {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Selected Files (${selectedFiles.size})",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = FormatUtils.formatBytes(totalSize),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }

                            if (selectedFiles.isEmpty()) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 16.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.FolderOpen,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(34.dp)
                                    )
                                    Text(
                                        text = "Select photos, videos, music, APKs, or documents to send in original quality.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Button(
                                        onClick = { openDocumentsLauncher.launch(arrayOf("*/*")) },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("add_files_primary_button")
                                    ) {
                                        Icon(Icons.Default.Add, contentDescription = null)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Select Files")
                                    }
                                }
                            } else {
                                selectedFiles.forEachIndexed { idx, file ->
                                    if (idx > 0) {
                                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (file.mimeType.startsWith("image/", ignoreCase = true)) {
                                            UriImageThumbnail(
                                                uri = file.uri,
                                                fileName = file.name,
                                                mimeType = file.mimeType
                                            )
                                        } else {
                                            Icon(
                                                imageVector = fileTypeIcon(file.mimeType, file.name),
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(24.dp)
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = file.name,
                                                style = MaterialTheme.typography.bodyMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "${FormatUtils.formatBytes(file.sizeBytes)} • ${file.mimeType.substringAfterLast('/').uppercase()}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        IconButton(
                                            onClick = { onRemoveFile(file.id) },
                                            modifier = Modifier.minimumInteractiveComponentSize()
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = "Remove ${file.name}",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = { openDocumentsLauncher.launch(arrayOf("*/*")) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                    ) {
                                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Add More")
                                    }
                                    OutlinedButton(
                                        onClick = onClearSelection,
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            contentColor = MaterialTheme.colorScheme.error
                                        ),
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                    ) {
                                        Text("Clear")
                                    }
                                }
                            }
                        }
                    }
                }

                // NFC Tap-to-Share Card — shown ONLY when device actually has NFC hardware and feature is enabled
                if (capabilities.hasNfc && nfcTapToShareEnabled) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("send_nfc_tap_card")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                if (capabilities.isNfcEnabled) {
                                    NfcTapPulseBadge(isActive = true, size = 64.dp)
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        Text(
                                            text = "NFC Tap-to-Share",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = if (selectedFiles.isEmpty()) {
                                                "Select files, then tap phones together to connect"
                                            } else {
                                                nfcStatusMessage
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.Nfc,
                                        contentDescription = "NFC disabled",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(34.dp)
                                    )
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            text = "NFC is turned off",
                                            style = MaterialTheme.typography.titleSmall
                                        )
                                        Text(
                                            text = "Turn on NFC to tap phones together to share.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = { NfcReaderManager.openNfcSettings(context) },
                                        modifier = Modifier.heightIn(min = 44.dp)
                                    ) {
                                        Text("Enable")
                                    }
                                }
                            }
                        }
                    }
                }

                // Quick Connect Buttons (Scan QR & Manual Pairing Code)
                item {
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
                                    .heightIn(min = 52.dp)
                                    .testTag("send_scan_qr_button")
                            ) {
                                Icon(Icons.Default.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Scan QR")
                            }
                        }
                        OutlinedButton(
                            onClick = { showManualDialog = true },
                            enabled = selectedFiles.isNotEmpty(),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 52.dp)
                                .testTag("send_manual_ip_button")
                        ) {
                            Icon(Icons.Default.Key, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Manual Pair")
                        }
                    }
                    if (capabilities.hasWifi) {
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { showDirectIpDialog = true },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("send_direct_ip_button")
                        ) {
                            Icon(Icons.Default.Lan, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Connect by Direct IP (Optional)")
                        }
                    }
                }

                // Nearby Devices Section
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = if (nearbyDevices.isEmpty()) "Searching for nearby devices" else "Nearby Devices (${nearbyDevices.size})",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (lanScanning) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp
                                )
                            }
                        }
                        IconButton(
                            onClick = onRefreshNearby,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("send_refresh_nearby_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Refresh nearby devices",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }

                if (nearbyDevices.isEmpty()) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "No nearby devices found yet. Your selected files remain saved in this session.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = "Open Receive Files on a nearby phone, tablet, or Android TV on the same Wi-Fi, then tap Refresh or Scan QR.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                } else {
                    items(nearbyDevices, key = { it.id }) { device ->
                        val isLargeOverBt = device.connectionMethod == ConnectionMethod.BLUETOOTH &&
                            totalSize > BluetoothTransferManager.RECOMMENDED_MAX_BT_BYTES
                        val statusSubtitle = buildString {
                            append(device.deviceType.label)
                            append(" • ")
                            append(if (device.isOnline) "Online" else "Offline")
                            if (device.isTrusted) append(" • Trusted")
                        }

                        JaasFocusableCard(
                            onClick = {
                                if (selectedFiles.isEmpty()) {
                                    onShowMessage("Select files first before sending to ${device.name}")
                                } else {
                                    triggerSendOrPrompt(device)
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("send_target_${device.id}")
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        DeviceAvatar(deviceType = device.deviceType, size = 46.dp)
                                        Column(modifier = Modifier.weight(1f)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Text(
                                                    text = device.name,
                                                    style = MaterialTheme.typography.titleMedium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false)
                                                )
                                                if (device.isTrusted) {
                                                    Icon(
                                                        imageVector = Icons.Default.VerifiedUser,
                                                        contentDescription = "Trusted Device",
                                                        tint = MaterialTheme.colorScheme.secondary,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            }
                                            Text(
                                                text = statusSubtitle,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.secondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    StatusPill(
                                        text = device.connectionMethod.shortLabel,
                                        color = if (device.connectionMethod == ConnectionMethod.BLUETOOTH) {
                                            MaterialTheme.colorScheme.tertiary
                                        } else {
                                            MaterialTheme.colorScheme.primary
                                        },
                                        icon = methodIcon(device.connectionMethod)
                                    )
                                }

                                if (isLargeOverBt) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Warning,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.tertiary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Text(
                                            text = "Bluetooth is best for small files (<25 MB). Use Wi-Fi or QR for large videos.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.tertiary
                                        )
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    Button(
                                        onClick = {
                                            if (selectedFiles.isEmpty()) {
                                                onShowMessage("Select files first")
                                            } else {
                                                triggerSendOrPrompt(device)
                                            }
                                        },
                                        enabled = selectedFiles.isNotEmpty() && device.isOnline,
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Icon(
                                            imageVector = if (device.connectionMethod == ConnectionMethod.BLUETOOTH) {
                                                Icons.Default.Bluetooth
                                            } else {
                                                Icons.AutoMirrored.Filled.Send
                                            },
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Send")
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

    if (showQrScanner) {
        OfflineQrScannerDialog(
            onDismiss = { showQrScanner = false },
            onQrScanned = { rawText ->
                showQrScanner = false
                val payload = PairingPayload.parse(rawText)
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

    if (showDirectIpDialog) {
        DirectIpConnectDialog(
            localIp = localIp,
            defaultPort = defaultPort,
            selectedFileCount = selectedFiles.size,
            onProbeReceiver = onProbeDirectIp,
            onDismiss = { showDirectIpDialog = false },
            onConnectAndSend = { ip, port, pin ->
                val started = onSendDirectIp(ip, port, pin)
                if (started) {
                    showDirectIpDialog = false
                    onNavigateProgress()
                }
                started
            },
            onSelectFilesRequested = {
                onShowMessage("Select files first to send via Direct IP")
            }
        )
    }

    pendingTargetDevice?.let { target ->
        ManualIpPinDialog(
            initialIp = target.ipAddress ?: target.bluetoothAddress ?: target.wifiDirectAddress.orEmpty(),
            initialPort = target.port,
            peerTitle = "Send to ${target.name}",
            lockIp = true,
            onDismiss = { pendingTargetDevice = null },
            onConfirm = { _, _, pin ->
                pendingTargetDevice = null
                onSendToDevice(target, pin)
                onNavigateProgress()
            }
        )
    }
}

@Composable
private fun CategoryPickerChip(
    label: String,
    icon: ImageVector,
    testTag: String,
    onClick: () -> Unit
) {
    FilterChip(
        selected = false,
        onClick = onClick,
        label = { Text(label) },
        leadingIcon = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
        },
        modifier = Modifier
            .heightIn(min = 48.dp)
            .testTag(testTag)
    )
}

@Composable
private fun UriImageThumbnail(
    uri: Uri,
    fileName: String,
    mimeType: String
) {
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = uri) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, boundsOpts)
                }
                var sampleSize = 1
                while (boundsOpts.outWidth / sampleSize > 128 || boundsOpts.outHeight / sampleSize > 128) {
                    sampleSize *= 2
                }
                val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, decodeOpts)?.asImageBitmap()
                }
            }.getOrNull()
        }
    }

    val loaded = bitmap
    if (loaded != null) {
        Image(
            bitmap = loaded,
            contentDescription = fileName,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(8.dp))
        )
    } else {
        Icon(
            imageVector = fileTypeIcon(mimeType, fileName),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(24.dp)
        )
    }
}
