package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.TabletAndroid
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.connectivity.DirectIpTransferManager
import com.example.connectivity.PermissionUtils
import com.example.connectivity.WifiDirectState
import com.example.model.ConnectionMethod
import com.example.model.DeviceCapabilities
import com.example.model.DeviceType
import com.example.model.DiscoveredDevice
import com.example.model.PairingPayload
import com.example.ui.components.DeviceAvatar
import com.example.ui.components.DirectIpConnectDialog
import com.example.ui.components.JaasFocusableCard
import com.example.ui.components.JaasTopBar
import com.example.ui.components.ManualIpPinDialog
import com.example.ui.components.OfflineQrScannerDialog
import com.example.ui.components.StatusPill
import com.example.ui.components.methodIcon

enum class NearbyCategoryFilter(val label: String, val deviceType: DeviceType?) {
    ALL("All", null),
    PHONE("Android Phone", DeviceType.MOBILE),
    TABLET("Android Tablet", DeviceType.TABLET),
    TV("Android TV", DeviceType.TV)
}

@Composable
fun NearbyDevicesScreen(
    nearbyDevices: List<DiscoveredDevice>,
    lanScanning: Boolean,
    wifiDirectState: WifiDirectState,
    capabilities: DeviceCapabilities,
    selectedFileCount: Int,
    defaultPort: Int,
    trustedDevicePins: Map<String, String> = emptyMap(),
    autoConnectTrustedDevices: Boolean = true,
    onStartDiscovery: () -> Unit,
    onScanWifiDirect: () -> Unit,
    onConnectWifiDirectPeer: (String) -> Unit,
    onSendToDevice: (DiscoveredDevice, String) -> Unit,
    onSendManual: (String, Int, String) -> Unit,
    onSendByQr: (PairingPayload) -> Boolean,
    onNavigateSendFiles: () -> Unit,
    onNavigateProgress: () -> Unit,
    onNavigateBack: () -> Unit,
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
    var showQrScanner by remember { mutableStateOf(false) }
    var showManualDialog by remember { mutableStateOf(false) }
    var showDirectIpDialog by remember { mutableStateOf(false) }
    var targetForPin by remember { mutableStateOf<DiscoveredDevice?>(null) }
    var selectedCategory by remember { mutableStateOf(NearbyCategoryFilter.ALL) }

    val filteredDevices = remember(nearbyDevices, selectedCategory) {
        val targetType = selectedCategory.deviceType
        if (targetType == null) nearbyDevices
        else nearbyDevices.filter { it.deviceType == targetType }
    }

    val p2pPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted.values.all { it }) onScanWifiDirect()
    }

    LaunchedEffect(Unit) {
        onStartDiscovery()
    }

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
            targetForPin = device
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            JaasTopBar(
                title = "Nearby Devices",
                subtitle = if (lanScanning && nearbyDevices.isEmpty()) {
                    "Searching for nearby devices"
                } else {
                    "${nearbyDevices.size} device(s) found"
                },
                onNavigateBack = onNavigateBack,
                actions = {
                    if (lanScanning) {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .padding(end = 4.dp)
                                .size(18.dp),
                            strokeWidth = 2.dp
                        )
                    }
                    IconButton(
                        onClick = onStartDiscovery,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("nearby_refresh_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Search again",
                            tint = MaterialTheme.colorScheme.primary
                        )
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
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Responsive Quick Pairing Actions (single row when space fits, horizontal scroll otherwise)
                item {
                    NearbyQuickActionsBar(
                        hasCamera = capabilities.hasCamera,
                        hasWifiDirect = capabilities.hasWifiDirect,
                        hasWifi = capabilities.hasWifi,
                        onScanQr = { showQrScanner = true },
                        onScanDirect = {
                            val perms = PermissionUtils.wifiDirectPermissions()
                            if (PermissionUtils.hasAllPermissions(context, perms)) {
                                onScanWifiDirect()
                            } else {
                                p2pPermLauncher.launch(perms)
                            }
                        },
                        onDirectIp = { showDirectIpDialog = true },
                        onManual = { showManualDialog = true }
                    )
                }

                // Device Category Filter Chips: All, Android Phone, Android Tablet, Android TV
                item {
                    LazyRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("nearby_category_filter_row"),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(NearbyCategoryFilter.entries) { filter ->
                            val icon = when (filter) {
                                NearbyCategoryFilter.ALL -> Icons.Default.Devices
                                NearbyCategoryFilter.PHONE -> Icons.Default.PhoneAndroid
                                NearbyCategoryFilter.TABLET -> Icons.Default.TabletAndroid
                                NearbyCategoryFilter.TV -> Icons.Default.Tv
                            }
                            FilterChip(
                                selected = selectedCategory == filter,
                                onClick = { selectedCategory = filter },
                                label = {
                                    Text(
                                        text = filter.label,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = icon,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("nearby_filter_${filter.name.lowercase()}")
                            )
                        }
                    }
                }

                // Active Wi-Fi Direct Status Indicator
                if (capabilities.hasWifiDirect && wifiDirectState.statusMessage != "Idle") {
                    item {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = wifiDirectState.statusMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f)
                                )
                                if (wifiDirectState.isDiscovering) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        strokeWidth = 2.dp
                                    )
                                }
                            }
                        }
                    }
                }

                if (filteredDevices.isEmpty()) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(22.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(28.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Radar,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(44.dp)
                                )
                                Text(
                                    text = if (nearbyDevices.isEmpty()) {
                                        "Searching for nearby devices"
                                    } else {
                                        "No ${selectedCategory.label} devices found"
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                    textAlign = TextAlign.Center
                                )
                                Text(
                                    text = "Open Receive Files on another Android phone, tablet, or Android TV on the same Wi-Fi network.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center
                                )
                                OutlinedButton(
                                    onClick = onStartDiscovery,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Refresh")
                                }
                            }
                        }
                    }
                } else {
                    items(filteredDevices, key = { it.id }) { device ->
                        val p2pAddress = device.wifiDirectAddress
                        val needsWifiDirectConnect =
                            device.connectionMethod == ConnectionMethod.WIFI_DIRECT &&
                                device.ipAddress == null &&
                                p2pAddress != null
                        val availabilityLabel = if (device.isOnline) "Online" else "Offline"
                        val trustLabel = if (device.isTrusted) "Trusted" else "Not Trusted"
                        val connectionLabel = when {
                            !device.isOnline -> "Disconnected"
                            device.statusText.contains("Connected", ignoreCase = true) -> "Connected"
                            device.isTrusted -> "Ready to Send"
                            else -> "Available"
                        }
                        val friendlyStatus = "$availabilityLabel • $trustLabel • $connectionLabel"
                        val actionLabel = when {
                            needsWifiDirectConnect -> "Connect"
                            selectedFileCount > 0 -> "Send ($selectedFileCount)"
                            else -> "Select Files"
                        }

                        NearbyDeviceCard(
                            device = device,
                            friendlyStatus = friendlyStatus,
                            actionLabel = actionLabel,
                            onCardClick = {
                                if (needsWifiDirectConnect && p2pAddress != null) {
                                    onConnectWifiDirectPeer(p2pAddress)
                                } else if (selectedFileCount == 0) {
                                    onShowMessage("Select files to send to ${device.name}")
                                    onNavigateSendFiles()
                                } else {
                                    triggerSendOrPrompt(device)
                                }
                            },
                            onActionClick = {
                                if (needsWifiDirectConnect && p2pAddress != null) {
                                    onConnectWifiDirectPeer(p2pAddress)
                                } else if (selectedFileCount == 0) {
                                    onNavigateSendFiles()
                                } else {
                                    triggerSendOrPrompt(device)
                                }
                            }
                        )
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
                    onShowMessage("Unrecognized QR code")
                } else if (onSendByQr(payload)) {
                    onNavigateProgress()
                } else {
                    onNavigateSendFiles()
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
                if (selectedFileCount == 0) {
                    onShowMessage("Select files first before connecting")
                    onNavigateSendFiles()
                } else {
                    onSendManual(ip, port, pin)
                    onNavigateProgress()
                }
            }
        )
    }

    if (showDirectIpDialog) {
        DirectIpConnectDialog(
            localIp = localIp,
            defaultPort = defaultPort,
            selectedFileCount = selectedFileCount,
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
            onSelectFilesRequested = onNavigateSendFiles
        )
    }

    targetForPin?.let { dev ->
        ManualIpPinDialog(
            initialIp = dev.ipAddress ?: dev.bluetoothAddress.orEmpty(),
            initialPort = dev.port,
            peerTitle = "Connect to ${dev.name}",
            lockIp = true,
            onDismiss = { targetForPin = null },
            onConfirm = { _, _, pin ->
                targetForPin = null
                onSendToDevice(dev, pin)
                onNavigateProgress()
            }
        )
    }
}

private data class NearbyQuickAction(
    val label: String,
    val icon: ImageVector,
    val testTag: String,
    val onClick: () -> Unit
)

@Composable
private fun NearbyQuickActionsBar(
    hasCamera: Boolean,
    hasWifiDirect: Boolean,
    hasWifi: Boolean,
    onScanQr: () -> Unit,
    onScanDirect: () -> Unit,
    onDirectIp: () -> Unit,
    onManual: () -> Unit
) {
    val actions = buildList {
        if (hasCamera) {
            add(NearbyQuickAction("Scan QR", Icons.Default.QrCodeScanner, "nearby_scan_qr_button", onScanQr))
        }
        if (hasWifiDirect) {
            add(NearbyQuickAction("Direct", Icons.Default.Router, "nearby_scan_p2p_button", onScanDirect))
        }
        if (hasWifi) {
            add(NearbyQuickAction("Direct IP", Icons.Default.Lan, "nearby_direct_ip_button", onDirectIp))
        }
        add(NearbyQuickAction("Manual", Icons.Default.Key, "nearby_manual_ip_button", onManual))
    }

    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("nearby_quick_actions_bar")
    ) {
        val gap = 8.dp
        val minPerButton = (118f * fontScale).dp
        val requiredSingleRowWidth = minPerButton * actions.size + gap * (actions.size - 1).coerceAtLeast(0)
        val fitsInSingleRow = maxWidth >= requiredSingleRowWidth

        if (fitsInSingleRow) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(gap)
            ) {
                actions.forEach { action ->
                    NearbyQuickActionButton(
                        action = action,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(gap)
            ) {
                actions.forEach { action ->
                    NearbyQuickActionButton(
                        action = action,
                        modifier = Modifier
                            .widthIn(min = 112.dp)
                            .heightIn(min = 48.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun NearbyQuickActionButton(
    action: NearbyQuickAction,
    modifier: Modifier = Modifier
) {
    OutlinedButton(
        onClick = action.onClick,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        modifier = modifier.testTag(action.testTag)
    ) {
        Icon(
            imageVector = action.icon,
            contentDescription = null,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = action.label,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun NearbyDeviceCard(
    device: DiscoveredDevice,
    friendlyStatus: String,
    actionLabel: String,
    onCardClick: () -> Unit,
    onActionClick: () -> Unit
) {
    JaasFocusableCard(
        onClick = onCardClick,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("nearby_device_${device.id}")
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp)
        ) {
            val isWideCard = maxWidth >= 460.dp
            val typeDisplay = when (device.deviceType) {
                DeviceType.MOBILE -> "Android Phone"
                DeviceType.TABLET -> "Android Tablet"
                DeviceType.TV -> "Android TV"
            }

            if (isWideCard) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    DeviceAvatar(deviceType = device.deviceType, size = 48.dp)
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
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
                            text = "$typeDisplay • $friendlyStatus",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    StatusPill(
                        text = device.connectionMethod.shortLabel,
                        color = MaterialTheme.colorScheme.primary,
                        icon = methodIcon(device.connectionMethod),
                        modifier = Modifier.testTag("nearby_device_badge_${device.id}")
                    )
                    Button(
                        onClick = onActionClick,
                        enabled = device.isOnline,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("nearby_device_action_${device.id}")
                    ) {
                        Text(
                            text = actionLabel,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        DeviceAvatar(deviceType = device.deviceType, size = 44.dp)
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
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
                                text = "$typeDisplay • $friendlyStatus",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.secondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        StatusPill(
                            text = device.connectionMethod.shortLabel,
                            color = MaterialTheme.colorScheme.primary,
                            icon = methodIcon(device.connectionMethod),
                            modifier = Modifier.testTag("nearby_device_badge_${device.id}")
                        )
                    }
                    Button(
                        onClick = onActionClick,
                        enabled = device.isOnline,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("nearby_device_action_${device.id}")
                    ) {
                        Text(
                            text = actionLabel,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
