package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.connectivity.HotspotState
import com.example.connectivity.PermissionUtils
import com.example.connectivity.QrCodeUtils
import com.example.connectivity.WifiDirectState
import com.example.data.AppPreferences
import com.example.model.ConnectionMethod
import com.example.model.DeviceCapabilities
import com.example.model.DeviceType
import com.example.model.PairingPayload
import com.example.model.VisibilityMode
import com.example.ui.components.DeviceAvatar
import com.example.ui.components.JaasTopBar
import com.example.ui.components.NfcTapPulseBadge
import com.example.ui.components.QrCodeCard
import com.example.ui.components.StatusPill
import com.example.ui.components.methodIcon
import com.example.ui.theme.JetBrainsMonoFontFamily

@Composable
fun ReceiveFilesScreen(
    preferences: AppPreferences,
    isTvMode: Boolean,
    capabilities: DeviceCapabilities,
    isReceiverRunning: Boolean,
    activePort: Int,
    pairingPin: String,
    pairingPayload: PairingPayload,
    activeMethod: ConnectionMethod,
    wifiDirectState: WifiDirectState,
    hotspotState: HotspotState,
    onStartReceiver: () -> Unit,
    onStopReceiver: () -> Unit,
    onRegeneratePin: () -> Unit,
    onUpdateVisibility: (VisibilityMode) -> Unit,
    onSelectMethod: (ConnectionMethod) -> Unit,
    onCreateWifiDirectGroup: () -> Unit,
    onStartLocalHotspot: () -> Unit,
    onStopLocalHotspot: () -> Unit,
    onStartBluetoothReceiver: () -> Unit,
    onRefreshNetwork: () -> Unit,
    onNavigateBack: () -> Unit
) {
    val context = LocalContext.current
    var showFallbackOptions by remember { mutableStateOf(false) }

    val notifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { onStartReceiver() }

    val wifiPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted.values.all { it }) {
            if (activeMethod == ConnectionMethod.WIFI_DIRECT) onCreateWifiDirectGroup()
            else if (activeMethod == ConnectionMethod.MOBILE_HOTSPOT) onStartLocalHotspot()
        }
    }

    val btPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted.values.all { it }) onStartBluetoothReceiver()
    }

    LaunchedEffect(Unit) {
        onRefreshNetwork()
        if (!isReceiverRunning) {
            val perms = PermissionUtils.notificationPermissions()
            if (perms.isEmpty() || PermissionUtils.hasAllPermissions(context, perms)) {
                onStartReceiver()
            } else {
                notifPermLauncher.launch(perms)
            }
        }
    }

    val qrBitmap = remember(pairingPayload) {
        if (pairingPayload.ipAddress.isNotBlank()) {
            QrCodeUtils.generateQrBitmap(pairingPayload.toUriString(), 520)
        } else null
    }

    val supportedMethods = remember(capabilities) { capabilities.supportedMethods() }
    val showNfcReady = isReceiverRunning &&
        capabilities.hasNfcHce &&
        capabilities.isNfcEnabled &&
        preferences.nfcTapToShareEnabled

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            JaasTopBar(
                title = "Receive Files",
                subtitle = if (isReceiverRunning) "Ready to receive" else "Receiver paused",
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
                    .widthIn(max = if (isTvMode) 960.dp else 660.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Device Identity & Visibility Card
                item {
                    Surface(
                        shape = RoundedCornerShape(22.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(
                            1.dp,
                            if (isReceiverRunning) MaterialTheme.colorScheme.secondary.copy(alpha = 0.45f)
                            else MaterialTheme.colorScheme.outline
                        )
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
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    DeviceAvatar(
                                        deviceType = if (isTvMode) DeviceType.TV else capabilities.currentDeviceType,
                                        size = 48.dp
                                    )
                                    Column {
                                        Text(
                                            text = preferences.deviceName,
                                            style = MaterialTheme.typography.titleLarge,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            text = "Saving to ${preferences.saveFolderLabel}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                StatusPill(
                                    text = if (isReceiverRunning) "Ready" else "Paused",
                                    color = if (isReceiverRunning) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error
                                )
                            }

                            // Visibility Control (Everyone Nearby / Trusted Devices / Hidden)
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = "Visibility",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(VisibilityMode.entries) { mode ->
                                        val icon = when (mode) {
                                            VisibilityMode.EVERYONE_NEARBY -> Icons.Default.Visibility
                                            VisibilityMode.TRUSTED_DEVICES -> Icons.Default.VerifiedUser
                                            VisibilityMode.HIDDEN -> Icons.Default.VisibilityOff
                                        }
                                        FilterChip(
                                            selected = preferences.visibilityMode == mode,
                                            onClick = { onUpdateVisibility(mode) },
                                            label = { Text(mode.displayName) },
                                            leadingIcon = {
                                                Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
                                            },
                                            modifier = Modifier
                                                .heightIn(min = 44.dp)
                                                .testTag("receive_visibility_${mode.name.lowercase()}")
                                        )
                                    }
                                }
                                Text(
                                    text = preferences.visibilityMode.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                // Subtle NFC Tap-to-Share Ready Pill when HCE is active
                if (showNfcReady) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("receive_nfc_ready_card")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                NfcTapPulseBadge(isActive = true, size = 54.dp)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "NFC Tap-to-Share Ready",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = "Tap phones together to connect instantly",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                // Clean QR Code + 6-Digit Pairing Code Panel
                item {
                    if (isTvMode) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(20.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            QrCodeCard(
                                bitmap = qrBitmap,
                                caption = "Scan with JAAS SHARE on phone",
                                qrSize = 230.dp
                            )
                            PairingActionCard(
                                pairingPin = pairingPin,
                                isReceiverRunning = isReceiverRunning,
                                onRegeneratePin = onRegeneratePin,
                                onToggleReceiver = { if (isReceiverRunning) onStopReceiver() else onStartReceiver() },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    } else {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            QrCodeCard(
                                bitmap = qrBitmap,
                                caption = "Scan with JAAS SHARE",
                                qrSize = 210.dp
                            )
                            PairingActionCard(
                                pairingPin = pairingPin,
                                isReceiverRunning = isReceiverRunning,
                                onRegeneratePin = onRegeneratePin,
                                onToggleReceiver = { if (isReceiverRunning) onStopReceiver() else onStartReceiver() },
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                // Collapsible Connection Options & Manual Fallback (keeps main receive flow uncluttered)
                item {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(20.dp))
                                    .clickable { showFallbackOptions = !showFallbackOptions }
                                    .heightIn(min = 52.dp)
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column {
                                    Text(
                                        text = "Other Connection Options",
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                    Text(
                                        text = "Wi-Fi Direct, Hotspot, Bluetooth, or manual pairing",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Icon(
                                    imageVector = if (showFallbackOptions) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = "Toggle connection options"
                                )
                            }

                            AnimatedVisibility(visible = showFallbackOptions) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        items(supportedMethods) { method ->
                                            FilterChip(
                                                selected = activeMethod == method,
                                                onClick = { onSelectMethod(method) },
                                                label = { Text(method.displayName) },
                                                leadingIcon = {
                                                    Icon(
                                                        imageVector = methodIcon(method),
                                                        contentDescription = null,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                },
                                                modifier = Modifier
                                                    .heightIn(min = 44.dp)
                                                    .testTag("receive_method_${method.name.lowercase()}")
                                            )
                                        }
                                    }

                                    if (activeMethod == ConnectionMethod.WIFI_DIRECT && capabilities.hasWifiDirect) {
                                        MethodActionBanner(
                                            title = "Wi-Fi Direct Host",
                                            subtitle = wifiDirectState.groupSsid?.let {
                                                "Network: $it  •  Password: ${wifiDirectState.groupPassphrase.orEmpty()}"
                                            } ?: wifiDirectState.statusMessage,
                                            buttonLabel = if (wifiDirectState.isGroupFormed) "Refresh Connection" else "Start Direct Group",
                                            onClick = {
                                                val perms = PermissionUtils.wifiDirectPermissions()
                                                if (PermissionUtils.hasAllPermissions(context, perms)) {
                                                    onCreateWifiDirectGroup()
                                                } else {
                                                    wifiPermLauncher.launch(perms)
                                                }
                                            }
                                        )
                                    } else if (activeMethod == ConnectionMethod.MOBILE_HOTSPOT && capabilities.supportsLocalOnlyHotspot) {
                                        MethodActionBanner(
                                            title = "Local Offline Hotspot",
                                            subtitle = if (hotspotState.isActive) {
                                                "Network: ${hotspotState.ssid ?: "LocalAP"}  •  Password: ${hotspotState.passphrase.orEmpty()}"
                                            } else {
                                                hotspotState.statusMessage
                                            },
                                            buttonLabel = if (hotspotState.isActive) "Stop Hotspot" else "Start Local Hotspot",
                                            onClick = {
                                                if (hotspotState.isActive) {
                                                    onStopLocalHotspot()
                                                } else {
                                                    val perms = PermissionUtils.hotspotPermissions()
                                                    if (PermissionUtils.hasAllPermissions(context, perms)) {
                                                        onStartLocalHotspot()
                                                    } else {
                                                        wifiPermLauncher.launch(perms)
                                                    }
                                                }
                                            }
                                        )
                                    } else if (activeMethod == ConnectionMethod.BLUETOOTH && capabilities.hasBluetooth) {
                                        MethodActionBanner(
                                            title = "Bluetooth Fallback",
                                            subtitle = "Pair devices in Bluetooth Settings for small files.",
                                            buttonLabel = "Listen on Bluetooth",
                                            onClick = {
                                                val perms = PermissionUtils.bluetoothPermissions()
                                                if (perms.isEmpty() || PermissionUtils.hasAllPermissions(context, perms)) {
                                                    onStartBluetoothReceiver()
                                                } else {
                                                    btPermLauncher.launch(perms)
                                                }
                                            }
                                        )
                                    }

                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "Manual Fallback Address",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                                Text(
                                                    text = if (pairingPayload.ipAddress.isNotBlank()) {
                                                        "${pairingPayload.ipAddress} : $activePort"
                                                    } else {
                                                        "Connect to Wi-Fi or Hotspot"
                                                    },
                                                    fontFamily = JetBrainsMonoFontFamily,
                                                    style = MaterialTheme.typography.bodyMedium
                                                )
                                            }
                                            OutlinedButton(
                                                onClick = onRefreshNetwork,
                                                modifier = Modifier.heightIn(min = 42.dp)
                                            ) {
                                                Text("Refresh")
                                            }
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
private fun PairingActionCard(
    pairingPin: String,
    isReceiverRunning: Boolean,
    onRegeneratePin: () -> Unit,
    onToggleReceiver: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Pairing Code",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = pairingPin.chunked(3).joinToString(" "),
                        fontFamily = JetBrainsMonoFontFamily,
                        fontSize = 32.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag("receiver_pairing_pin_text")
                    )
                }
                OutlinedButton(
                    onClick = onRegeneratePin,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("receiver_new_pin_button")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("New Code")
                }
            }

            Button(
                onClick = onToggleReceiver,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isReceiverRunning) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondary,
                    contentColor = if (isReceiverRunning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSecondary
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp)
                    .testTag("receiver_toggle_button")
            ) {
                Icon(Icons.Default.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(if (isReceiverRunning) "Stop Receiver" else "Start Receiver")
            }
        }
    }
}

@Composable
private fun MethodActionBanner(
    title: String,
    subtitle: String,
    buttonLabel: String,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(text = title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(
                onClick = onClick,
                modifier = Modifier.heightIn(min = 44.dp)
            ) {
                Text(buttonLabel)
            }
        }
    }
}
