package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.Button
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.connectivity.BluetoothState
import com.example.connectivity.DirectIpNetworkState
import com.example.connectivity.DirectIpTransferManager
import com.example.connectivity.HotspotState
import com.example.connectivity.PermissionUtils
import com.example.connectivity.WifiDirectState
import com.example.data.AppPreferences
import com.example.model.ConnectionMethod
import com.example.model.DeviceCapabilities
import com.example.ui.components.DirectIpConnectDialog
import com.example.ui.components.JaasTopBar
import com.example.ui.components.StatusPill
import com.example.ui.theme.JetBrainsMonoFontFamily

@Composable
fun ConnectionMethodsScreen(
    capabilities: DeviceCapabilities,
    activeMethod: ConnectionMethod,
    localIp: String?,
    wifiDirectState: WifiDirectState,
    hotspotState: HotspotState,
    bluetoothState: BluetoothState,
    onSelectMethod: (ConnectionMethod) -> Unit,
    onStartWifiDirectDiscovery: () -> Unit,
    onCreateWifiDirectGroup: () -> Unit,
    onDisconnectWifiDirect: () -> Unit,
    onStartLocalHotspot: () -> Unit,
    onStopLocalHotspot: () -> Unit,
    onOpenSystemWifiSettings: () -> Unit,
    onOpenSystemHotspotSettings: () -> Unit,
    onOpenSystemBluetoothSettings: () -> Unit,
    onStartBluetoothReceiver: () -> Unit,
    onRefreshCapabilities: () -> Unit,
    onNavigateBack: () -> Unit,
    activePort: Int = AppPreferences.DEFAULT_TRANSFER_PORT,
    directIpState: DirectIpNetworkState = DirectIpNetworkState(),
    selectedFileCount: Int = 0,
    onProbeDirectIp: suspend (String, Int) -> DirectIpTransferManager.ProbeResult = { _, _ ->
        DirectIpTransferManager.ProbeResult.Failed(
            DirectIpTransferManager.DirectIpError.DEVICE_UNREACHABLE,
            "Direct IP probe unavailable"
        )
    },
    onSendDirectIp: (String, Int, String) -> Boolean = { _, _, _ -> false },
    onNavigateSendFiles: () -> Unit = {},
    onNavigateProgress: () -> Unit = {}
) {
    val context = LocalContext.current
    var showDirectIpDialog by remember { mutableStateOf(false) }

    val p2pPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted.values.all { it }) onStartWifiDirectDiscovery()
    }

    val hotspotPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted.values.all { it }) onStartLocalHotspot()
    }

    val btPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted.values.all { it }) onStartBluetoothReceiver()
    }

    LaunchedEffect(Unit) {
        onRefreshCapabilities()
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            JaasTopBar(
                title = "Connection Methods",
                subtitle = "Hardware-verified offline transports",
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
                // 1. Same Wi-Fi Network
                if (capabilities.hasWifi) {
                    item {
                        MethodDetailCard(
                            title = "Same Wi-Fi Network",
                            description = "Fastest option when phones or Android TV share a local Wi-Fi router or Ethernet LAN. Zero internet required.",
                            icon = Icons.Default.Wifi,
                            badgeText = if (localIp != null) "ACTIVE • $localIp" else "NO LAN IP",
                            badgeColor = if (localIp != null) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.tertiary,
                            isSelected = activeMethod == ConnectionMethod.SAME_WIFI
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = { onSelectMethod(ConnectionMethod.SAME_WIFI) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("method_select_same_wifi")
                                ) {
                                    Text(if (activeMethod == ConnectionMethod.SAME_WIFI) "SELECTED" else "USE SAME WI-FI")
                                }
                                OutlinedButton(
                                    onClick = onOpenSystemWifiSettings,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text("Wi-Fi Settings")
                                }
                            }
                        }
                    }
                }

                // 1b. Direct IP Transfer (Optional LAN mode, optimized for Android TV)
                if (capabilities.hasWifi) {
                    item {
                        val effectiveIp = directIpState.localIp ?: localIp
                        MethodDetailCard(
                            title = "Direct IP Transfer (Optional)",
                            description = "Connect directly to an Android TV or device using its local Wi-Fi IP address, port, and pairing code. Encrypted over TCP with no Bluetooth fallback.",
                            icon = Icons.Default.Lan,
                            badgeText = if (effectiveIp != null) "OPTIONAL • LAN" else "NO WI-FI",
                            badgeColor = if (effectiveIp != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
                            isSelected = activeMethod == ConnectionMethod.DIRECT_IP
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { onSelectMethod(ConnectionMethod.DIRECT_IP) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("method_select_direct_ip")
                                ) {
                                    Text(if (activeMethod == ConnectionMethod.DIRECT_IP) "SELECTED" else "USE DIRECT IP")
                                }
                                OutlinedButton(
                                    onClick = { showDirectIpDialog = true },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("method_connect_by_ip_button")
                                ) {
                                    Text("CONNECT BY IP")
                                }
                            }
                        }
                    }
                }

                // 2. Wi-Fi Direct (Only shown if hardware supports FEATURE_WIFI_DIRECT)
                if (capabilities.hasWifiDirect) {
                    item {
                        MethodDetailCard(
                            title = "Wi-Fi Direct (No Router Needed)",
                            description = "Direct high-speed peer-to-peer Wi-Fi link between two Android devices without any router or mobile data.",
                            icon = Icons.Default.Router,
                            badgeText = if (wifiDirectState.isGroupFormed) "GROUP ACTIVE" else "SUPPORTED",
                            badgeColor = if (wifiDirectState.isGroupFormed) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
                            isSelected = activeMethod == ConnectionMethod.WIFI_DIRECT
                        ) {
                            Text(
                                text = wifiDirectState.statusMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (!wifiDirectState.groupSsid.isNullOrBlank()) {
                                Text(
                                    text = "SSID: ${wifiDirectState.groupSsid}  •  Pass: ${wifiDirectState.groupPassphrase.orEmpty()}",
                                    fontFamily = JetBrainsMonoFontFamily,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        val perms = PermissionUtils.wifiDirectPermissions()
                                        if (PermissionUtils.hasAllPermissions(context, perms)) {
                                            onStartWifiDirectDiscovery()
                                        } else {
                                            p2pPermLauncher.launch(perms)
                                        }
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("method_p2p_scan_button")
                                ) {
                                    Text("SCAN PEERS")
                                }
                                OutlinedButton(
                                    onClick = {
                                        if (wifiDirectState.isGroupFormed) {
                                            onDisconnectWifiDirect()
                                        } else {
                                            val perms = PermissionUtils.wifiDirectPermissions()
                                            if (PermissionUtils.hasAllPermissions(context, perms)) {
                                                onCreateWifiDirectGroup()
                                            } else {
                                                p2pPermLauncher.launch(perms)
                                            }
                                        }
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("method_p2p_group_button")
                                ) {
                                    Text(if (wifiDirectState.isGroupFormed) "DISCONNECT" else "HOST GROUP")
                                }
                            }
                        }
                    }
                }

                // 3. Mobile Hotspot (Shown only on non-TV devices with Wi-Fi)
                if (capabilities.hasWifi && !capabilities.isAndroidTv) {
                    item {
                        MethodDetailCard(
                            title = "Mobile Hotspot",
                            description = "Create a temporary offline local hotspot on one phone so another phone or Android TV can join and transfer at full Wi-Fi speed.",
                            icon = Icons.Default.WifiTethering,
                            badgeText = if (hotspotState.isActive) "HOTSPOT ON" else "READY",
                            badgeColor = if (hotspotState.isActive) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary,
                            isSelected = activeMethod == ConnectionMethod.MOBILE_HOTSPOT
                        ) {
                            Text(
                                text = hotspotState.statusMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (hotspotState.isActive && !hotspotState.ssid.isNullOrBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            text = "SSID: ${hotspotState.ssid}",
                                            fontFamily = JetBrainsMonoFontFamily,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Text(
                                            text = "Password: ${hotspotState.passphrase.orEmpty()}",
                                            fontFamily = JetBrainsMonoFontFamily,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(
                                            text = "Host IP: ${hotspotState.localIp ?: "192.168.43.1"}",
                                            fontFamily = JetBrainsMonoFontFamily,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (capabilities.supportsLocalOnlyHotspot) {
                                    Button(
                                        onClick = {
                                            if (hotspotState.isActive) {
                                                onStopLocalHotspot()
                                            } else {
                                                val perms = PermissionUtils.hotspotPermissions()
                                                if (PermissionUtils.hasAllPermissions(context, perms)) {
                                                    onStartLocalHotspot()
                                                } else {
                                                    hotspotPermLauncher.launch(perms)
                                                }
                                            }
                                        },
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .testTag("method_local_hotspot_button")
                                    ) {
                                        Text(if (hotspotState.isActive) "STOP HOTSPOT" else "START LOCAL AP")
                                    }
                                }
                                OutlinedButton(
                                    onClick = onOpenSystemHotspotSettings,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                ) {
                                    Text("System Hotspot")
                                }
                            }
                        }
                    }
                }

                // 4. Bluetooth Fallback (Only shown if device has Bluetooth hardware)
                if (capabilities.hasBluetooth) {
                    item {
                        MethodDetailCard(
                            title = "Bluetooth Fallback (Small Files)",
                            description = "Optional RFCOMM socket fallback for documents, photos, and small files when Wi-Fi is unavailable. Slower than Wi-Fi.",
                            icon = Icons.Default.Bluetooth,
                            badgeText = when {
                                bluetoothState.isListening -> "LISTENING"
                                bluetoothState.isEnabled -> "${bluetoothState.pairedDevices.size} PAIRED"
                                else -> "BT OFF"
                            },
                            badgeColor = if (bluetoothState.isListening) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.tertiary,
                            isSelected = activeMethod == ConnectionMethod.BLUETOOTH
                        ) {
                            Text(
                                text = bluetoothState.statusMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        onSelectMethod(ConnectionMethod.BLUETOOTH)
                                        val perms = PermissionUtils.bluetoothPermissions()
                                        if (perms.isEmpty() || PermissionUtils.hasAllPermissions(context, perms)) {
                                            onStartBluetoothReceiver()
                                        } else {
                                            btPermLauncher.launch(perms)
                                        }
                                    },
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("method_bluetooth_listen_button")
                                ) {
                                    Text("USE BLUETOOTH")
                                }
                                OutlinedButton(
                                    onClick = onOpenSystemBluetoothSettings,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                ) {
                                    Text("Pair Settings")
                                }
                            }
                        }
                    }
                }

                item { Spacer(modifier = Modifier.height(16.dp)) }
            }
        }
    }

    if (showDirectIpDialog) {
        DirectIpConnectDialog(
            localIp = directIpState.localIp ?: localIp,
            defaultPort = activePort,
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
}

@Composable
private fun MethodDetailCard(
    title: String,
    description: String,
    icon: ImageVector,
    badgeText: String,
    badgeColor: Color,
    isSelected: Boolean,
    content: @Composable () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(
            width = if (isSelected) 1.5.dp else 1.dp,
            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(26.dp)
                    )
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                StatusPill(text = badgeText, color = badgeColor)
            }

            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            content()
        }
    }
}
