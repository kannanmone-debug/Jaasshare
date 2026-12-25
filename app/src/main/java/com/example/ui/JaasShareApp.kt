package com.example.ui

import android.graphics.Color as AndroidColor
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.model.TransferDirection
import com.example.model.TransferStatus
import com.example.ui.components.IncomingTransferApprovalDialog
import com.example.ui.screens.AboutScreen
import com.example.ui.screens.ConnectionMethodsScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.NearbyDevicesScreen
import com.example.ui.screens.PhoneTransferScreen
import com.example.ui.screens.ReceiveFilesScreen
import com.example.ui.screens.SendFilesScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.TransferHistoryScreen
import com.example.ui.screens.TransferProgressScreen
import com.example.ui.screens.TvReceiverHomeScreen
import com.example.ui.theme.JaasShareTheme
import com.example.ui.theme.resolveDarkTheme
import com.example.viewmodel.JaasShareViewModel

@Composable
fun JaasShareApp(
    viewModel: JaasShareViewModel = viewModel()
) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }

    val capabilities by viewModel.capabilities.collectAsStateWithLifecycle()
    val preferences by viewModel.preferences.collectAsStateWithLifecycle()
    val isTvMode by viewModel.effectiveTvMode.collectAsStateWithLifecycle()
    val activeMethod by viewModel.activeConnectionMethod.collectAsStateWithLifecycle()
    val selectedFiles by viewModel.selectedFiles.collectAsStateWithLifecycle()
    val localIp by viewModel.localIpAddress.collectAsStateWithLifecycle()
    val isReceiverRunning by viewModel.isReceiverRunning.collectAsStateWithLifecycle()
    val activePort by viewModel.activePort.collectAsStateWithLifecycle()
    val pairingPin by viewModel.pairingPin.collectAsStateWithLifecycle()
    val pairingPayload by viewModel.pairingPayload.collectAsStateWithLifecycle()
    val nearbyDevices by viewModel.nearbyDevices.collectAsStateWithLifecycle()
    val lanScanning by viewModel.lanScanning.collectAsStateWithLifecycle()
    val wifiDirectState by viewModel.wifiDirectState.collectAsStateWithLifecycle()
    val hotspotState by viewModel.hotspotState.collectAsStateWithLifecycle()
    val bluetoothState by viewModel.bluetoothState.collectAsStateWithLifecycle()
    val directIpState by viewModel.directIpState.collectAsStateWithLifecycle()
    val transferSession by viewModel.transferSession.collectAsStateWithLifecycle()
    val queuedTransfers by viewModel.queuedTransfers.collectAsStateWithLifecycle()
    val incomingRequest by viewModel.incomingRequest.collectAsStateWithLifecycle()
    val transferHistory by viewModel.transferHistory.collectAsStateWithLifecycle()
    val statusBanner by viewModel.statusBanner.collectAsStateWithLifecycle()
    val nfcStatusMessage by viewModel.nfcStatusMessage.collectAsStateWithLifecycle()
    val pendingShareNavigateToSend by viewModel.pendingShareNavigateToSend.collectAsStateWithLifecycle()
    val pendingNavigateToProgress by viewModel.pendingNavigateToProgress.collectAsStateWithLifecycle()

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: JaasRoutes.ROUTE_HOME

    val navigateTo: (String) -> Unit = { route ->
        if (currentRoute != route) {
            navController.navigate(route) {
                launchSingleTop = true
            }
        }
    }

    LaunchedEffect(statusBanner) {
        statusBanner?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearStatusBanner()
        }
    }

    // Automatically open Send Files when launched via Android Share Sheet (ACTION_SEND / ACTION_SEND_MULTIPLE)
    LaunchedEffect(pendingShareNavigateToSend) {
        if (pendingShareNavigateToSend) {
            navigateTo(JaasRoutes.ROUTE_SEND_FILES)
            viewModel.consumeShareNavigation()
        }
    }

    // Open Transfer Progress when returning from the persistent foreground transfer notification
    LaunchedEffect(pendingNavigateToProgress) {
        if (pendingNavigateToProgress) {
            navigateTo(JaasRoutes.ROUTE_TRANSFER_PROGRESS)
            viewModel.consumeProgressNavigation()
        }
    }

    // Automatically open Transfer Progress when an incoming receive transfer begins
    LaunchedEffect(transferSession.sessionId, transferSession.status) {
        if (transferSession.direction == TransferDirection.RECEIVED &&
            transferSession.status == TransferStatus.TRANSFERRING &&
            currentRoute != JaasRoutes.ROUTE_TRANSFER_PROGRESS
        ) {
            navController.navigate(JaasRoutes.ROUTE_TRANSFER_PROGRESS) {
                launchSingleTop = true
            }
        }
    }

    val useDarkTheme = resolveDarkTheme(preferences.themeMode)
    DisposableEffect(context, useDarkTheme) {
        val activity = context as? ComponentActivity
        if (activity != null) {
            if (useDarkTheme) {
                activity.enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
                    navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                )
            } else {
                activity.enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
                    navigationBarStyle = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                )
            }
        }
        onDispose {}
    }

    JaasShareTheme(themeMode = preferences.themeMode) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
        ) { scaffoldPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(scaffoldPadding)
                    .consumeWindowInsets(scaffoldPadding)
            ) {
                // Dedicated D-pad Navigation Rail on Android TV Receiver Mode
                if (isTvMode) {
                    TvNavigationRail(
                        currentRoute = currentRoute,
                        onSelectRoute = navigateTo
                    )
                    VerticalDivider(
                        thickness = 1.dp,
                        color = MaterialTheme.colorScheme.outlineVariant
                    )
                }

                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    NavHost(
                        navController = navController,
                        startDestination = JaasRoutes.ROUTE_HOME
                    ) {
                        composable(JaasRoutes.ROUTE_HOME) {
                            if (isTvMode) {
                                TvReceiverHomeScreen(
                                    preferences = preferences,
                                    isReceiverRunning = isReceiverRunning,
                                    pairingPin = pairingPin,
                                    pairingPayload = pairingPayload,
                                    transferHistory = transferHistory,
                                    onStartReceiver = viewModel::startReceiverMode,
                                    onStopReceiver = viewModel::stopReceiverMode,
                                    onRegeneratePin = viewModel::regeneratePin,
                                    onOpenFile = { uri, mime, name -> viewModel.openFile(context, uri, mime, name) },
                                    onNavigateHistory = { navigateTo(JaasRoutes.ROUTE_TRANSFER_HISTORY) },
                                    onNavigateSettings = { navigateTo(JaasRoutes.ROUTE_SETTINGS) },
                                    directIpState = directIpState,
                                    activePort = activePort,
                                    transferSession = transferSession,
                                    onRefreshDirectIp = {
                                        viewModel.clearDirectIpNotice()
                                        viewModel.refreshCapabilitiesAndNetwork()
                                    }
                                )
                            } else {
                                HomeScreen(
                                    onNavigateSend = { navigateTo(JaasRoutes.ROUTE_SEND_FILES) },
                                    onNavigateReceive = { navigateTo(JaasRoutes.ROUTE_RECEIVE_FILES) },
                                    onNavigateNearby = { navigateTo(JaasRoutes.ROUTE_NEARBY_DEVICES) },
                                    onNavigatePhoneTransfer = { navigateTo(JaasRoutes.ROUTE_PHONE_TRANSFER) },
                                    onNavigateHistory = { navigateTo(JaasRoutes.ROUTE_TRANSFER_HISTORY) },
                                    onNavigateSettings = { navigateTo(JaasRoutes.ROUTE_SETTINGS) },
                                    onNavigateAbout = { navigateTo(JaasRoutes.ROUTE_ABOUT) }
                                )
                            }
                        }

                        composable(JaasRoutes.ROUTE_SEND_FILES) {
                            SendFilesScreen(
                                selectedFiles = selectedFiles,
                                nearbyDevices = nearbyDevices,
                                lanScanning = lanScanning,
                                capabilities = capabilities,
                                nfcTapToShareEnabled = preferences.nfcTapToShareEnabled,
                                nfcStatusMessage = nfcStatusMessage,
                                defaultPort = preferences.transferPort,
                                trustedDevicePins = preferences.trustedDevicePins,
                                autoConnectTrustedDevices = preferences.autoConnectTrustedDevices,
                                onAddUris = { uris -> viewModel.addSelectedUris(uris) },
                                onRemoveFile = viewModel::removeSelectedFile,
                                onClearSelection = viewModel::clearSelectedFiles,
                                onRefreshNearby = { viewModel.refreshDiscovery(force = true) },
                                onSendToDevice = viewModel::sendSelectedFilesToDevice,
                                onSendManual = { ip, port, pin -> viewModel.sendSelectedFilesManual(ip, port, pin) },
                                onSendByQr = viewModel::sendSelectedFilesByQrPayload,
                                onNfcPaired = viewModel::onNfcPairingPayloadReceived,
                                onNfcError = viewModel::onNfcPairingError,
                                onResetNfcStatus = viewModel::resetNfcStatus,
                                onNavigateBack = { navController.popBackStack() },
                                onNavigateProgress = { navigateTo(JaasRoutes.ROUTE_TRANSFER_PROGRESS) },
                                onShowMessage = viewModel::showMessage,
                                localIp = directIpState.localIp ?: localIp,
                                onProbeDirectIp = viewModel::probeDirectIpReceiver,
                                onSendDirectIp = viewModel::sendSelectedFilesDirectIp
                            )
                        }

                        composable(JaasRoutes.ROUTE_RECEIVE_FILES) {
                            ReceiveFilesScreen(
                                preferences = preferences,
                                isTvMode = isTvMode,
                                capabilities = capabilities,
                                isReceiverRunning = isReceiverRunning,
                                activePort = activePort,
                                pairingPin = pairingPin,
                                pairingPayload = pairingPayload,
                                activeMethod = activeMethod,
                                wifiDirectState = wifiDirectState,
                                hotspotState = hotspotState,
                                onStartReceiver = viewModel::startReceiverMode,
                                onStopReceiver = viewModel::stopReceiverMode,
                                onRegeneratePin = viewModel::regeneratePin,
                                onUpdateVisibility = viewModel::updateVisibilityMode,
                                onSelectMethod = viewModel::selectConnectionMethod,
                                onCreateWifiDirectGroup = viewModel::createWifiDirectGroup,
                                onStartLocalHotspot = viewModel::startLocalHotspot,
                                onStopLocalHotspot = viewModel::stopLocalHotspot,
                                onStartBluetoothReceiver = viewModel::startBluetoothReceiver,
                                onRefreshNetwork = viewModel::refreshCapabilitiesAndNetwork,
                                onNavigateBack = { navController.popBackStack() }
                            )
                        }

                        composable(JaasRoutes.ROUTE_NEARBY_DEVICES) {
                            NearbyDevicesScreen(
                                nearbyDevices = nearbyDevices,
                                lanScanning = lanScanning,
                                wifiDirectState = wifiDirectState,
                                capabilities = capabilities,
                                selectedFileCount = selectedFiles.size,
                                defaultPort = preferences.transferPort,
                                trustedDevicePins = preferences.trustedDevicePins,
                                autoConnectTrustedDevices = preferences.autoConnectTrustedDevices,
                                onStartDiscovery = { viewModel.refreshDiscovery(force = true) },
                                onScanWifiDirect = viewModel::startWifiDirectDiscovery,
                                onConnectWifiDirectPeer = viewModel::connectWifiDirectPeer,
                                onSendToDevice = viewModel::sendSelectedFilesToDevice,
                                onSendManual = { ip, port, pin -> viewModel.sendSelectedFilesManual(ip, port, pin) },
                                onSendByQr = viewModel::sendSelectedFilesByQrPayload,
                                onNavigateSendFiles = { navigateTo(JaasRoutes.ROUTE_SEND_FILES) },
                                onNavigateProgress = { navigateTo(JaasRoutes.ROUTE_TRANSFER_PROGRESS) },
                                onNavigateBack = { navController.popBackStack() },
                                onShowMessage = viewModel::showMessage,
                                localIp = directIpState.localIp ?: localIp,
                                onProbeDirectIp = viewModel::probeDirectIpReceiver,
                                onSendDirectIp = viewModel::sendSelectedFilesDirectIp
                            )
                        }

                        composable(JaasRoutes.ROUTE_PHONE_TRANSFER) {
                            PhoneTransferScreen(
                                selectedFiles = selectedFiles,
                                nearbyDevices = nearbyDevices,
                                capabilities = capabilities,
                                pairingPin = pairingPin,
                                pairingPayload = pairingPayload,
                                isReceiverRunning = isReceiverRunning,
                                defaultPort = preferences.transferPort,
                                onAddUris = { uris -> viewModel.addSelectedUris(uris) },
                                onClearSelection = viewModel::clearSelectedFiles,
                                onStartReceiver = viewModel::startReceiverMode,
                                onRefreshNearby = { viewModel.refreshDiscovery(force = true) },
                                onSendToDevice = viewModel::sendSelectedFilesToDevice,
                                onSendManual = { ip, port, pin -> viewModel.sendSelectedFilesManual(ip, port, pin) },
                                onSendByQr = viewModel::sendSelectedFilesByQrPayload,
                                onNavigateHistory = { navigateTo(JaasRoutes.ROUTE_TRANSFER_HISTORY) },
                                onNavigateProgress = { navigateTo(JaasRoutes.ROUTE_TRANSFER_PROGRESS) },
                                onNavigateBack = { navController.popBackStack() },
                                onShowMessage = viewModel::showMessage
                            )
                        }

                        composable(JaasRoutes.ROUTE_CONNECTION_METHODS) {
                            ConnectionMethodsScreen(
                                capabilities = capabilities,
                                activeMethod = activeMethod,
                                localIp = localIp,
                                wifiDirectState = wifiDirectState,
                                hotspotState = hotspotState,
                                bluetoothState = bluetoothState,
                                onSelectMethod = viewModel::selectConnectionMethod,
                                onStartWifiDirectDiscovery = viewModel::startWifiDirectDiscovery,
                                onCreateWifiDirectGroup = viewModel::createWifiDirectGroup,
                                onDisconnectWifiDirect = viewModel::disconnectWifiDirect,
                                onStartLocalHotspot = viewModel::startLocalHotspot,
                                onStopLocalHotspot = viewModel::stopLocalHotspot,
                                onOpenSystemWifiSettings = { viewModel.openSystemWifiSettings(context) },
                                onOpenSystemHotspotSettings = { viewModel.openSystemHotspotSettings(context) },
                                onOpenSystemBluetoothSettings = { viewModel.openSystemBluetoothSettings(context) },
                                onStartBluetoothReceiver = viewModel::startBluetoothReceiver,
                                onRefreshCapabilities = viewModel::refreshCapabilitiesAndNetwork,
                                onNavigateBack = { navController.popBackStack() },
                                activePort = activePort,
                                directIpState = directIpState,
                                selectedFileCount = selectedFiles.size,
                                onProbeDirectIp = viewModel::probeDirectIpReceiver,
                                onSendDirectIp = viewModel::sendSelectedFilesDirectIp,
                                onNavigateSendFiles = { navigateTo(JaasRoutes.ROUTE_SEND_FILES) },
                                onNavigateProgress = { navigateTo(JaasRoutes.ROUTE_TRANSFER_PROGRESS) }
                            )
                        }

                        composable(JaasRoutes.ROUTE_TRANSFER_PROGRESS) {
                            TransferProgressScreen(
                                session = transferSession,
                                queuedTransfers = queuedTransfers,
                                onCancel = viewModel::cancelActiveTransfer,
                                onRetry = viewModel::retryLastTransfer,
                                onOpenFile = { uri, mime, name -> viewModel.openFile(context, uri, mime, name) },
                                onShareFile = { uri, mime, name -> viewModel.shareFileAgain(context, uri, mime, name) },
                                onRemoveQueued = viewModel::removeQueuedTransfer,
                                onDone = {
                                    viewModel.resetTransferState()
                                    navController.popBackStack()
                                },
                                onNavigateBack = { navController.popBackStack() }
                            )
                        }

                        composable(JaasRoutes.ROUTE_TRANSFER_HISTORY) {
                            TransferHistoryScreen(
                                history = transferHistory,
                                onOpenFile = { uri, mime, name -> viewModel.openFile(context, uri, mime, name) },
                                onShareFile = { uri, mime, name -> viewModel.shareFileAgain(context, uri, mime, name) },
                                onDeleteItem = viewModel::deleteHistoryItem,
                                onDeleteFileAndItem = { entry -> viewModel.deleteReceivedFileAndHistory(context, entry) },
                                onClearHistory = viewModel::clearHistory,
                                onNavigateBack = { navController.popBackStack() }
                            )
                        }

                        composable(JaasRoutes.ROUTE_SETTINGS) {
                            SettingsScreen(
                                preferences = preferences,
                                capabilities = capabilities,
                                onUpdateThemeMode = viewModel::updateThemeMode,
                                onUpdateDeviceName = viewModel::updateDeviceName,
                                onUpdateVisibility = viewModel::updateVisibilityMode,
                                onRemoveTrustedDevice = viewModel::removeTrustedDevice,
                                onUpdateNfcTapToShare = viewModel::updateNfcTapToShareEnabled,
                                onUpdateRemoveLocationMetadata = viewModel::updateRemoveLocationMetadata,
                                onUpdateSaveFolder = viewModel::updateSaveFolder,
                                onUpdateTransferNotifications = viewModel::updateTransferNotificationsEnabled,
                                onUpdateAutoAcceptTrusted = viewModel::updateAutoAcceptTrustedTransfers,
                                onUpdateAutoDiscovery = viewModel::updateAutoDiscoveryEnabled,
                                onUpdateAutoConnectTrusted = viewModel::updateAutoConnectTrustedDevices,
                                onUpdateTvModeOverride = viewModel::updateTvModeOverride,
                                onShowMessage = viewModel::showMessage,
                                onNavigateConnectionMethods = { navigateTo(JaasRoutes.ROUTE_CONNECTION_METHODS) },
                                onNavigateAbout = { navigateTo(JaasRoutes.ROUTE_ABOUT) },
                                onNavigateBack = { navController.popBackStack() }
                            )
                        }

                        composable(JaasRoutes.ROUTE_ABOUT) {
                            AboutScreen(
                                capabilities = capabilities,
                                onNavigateBack = { navController.popBackStack() }
                            )
                        }
                    }
                }
            }
        }

        // Global Receiver Approval Modal (works across both Mobile & Android TV on any screen)
        incomingRequest?.let { req ->
            IncomingTransferApprovalDialog(
                request = req,
                onAccept = { trustSender -> viewModel.approveIncomingTransfer(trustSender) },
                onReject = viewModel::rejectIncomingTransfer
            )
        }
    }
}

private data class TvNavItem(
    val route: String,
    val label: String,
    val icon: ImageVector
)

@Composable
internal fun TvNavigationRail(
    currentRoute: String,
    onSelectRoute: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val navItems = remember {
        listOf(
            TvNavItem(JaasRoutes.ROUTE_HOME, "TV Home", Icons.Default.Home),
            TvNavItem(JaasRoutes.ROUTE_RECEIVE_FILES, "Receive", Icons.Default.Download),
            TvNavItem(JaasRoutes.ROUTE_SEND_FILES, "Send", Icons.AutoMirrored.Filled.Send),
            TvNavItem(JaasRoutes.ROUTE_NEARBY_DEVICES, "Nearby", Icons.Default.Radar),
            TvNavItem(JaasRoutes.ROUTE_TRANSFER_HISTORY, "History", Icons.Default.History),
            TvNavItem(JaasRoutes.ROUTE_SETTINGS, "Settings", Icons.Default.Settings),
            TvNavItem(JaasRoutes.ROUTE_ABOUT, "About", Icons.Default.Info)
        )
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier
            .width(116.dp)
            .fillMaxHeight()
            .testTag("tv_navigation_rail")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            navItems.forEach { item ->
                val selected = currentRoute == item.route
                var focused by remember { mutableStateOf(false) }

                val containerColor = when {
                    selected -> MaterialTheme.colorScheme.primaryContainer
                    focused -> MaterialTheme.colorScheme.surfaceContainerHigh
                    else -> Color.Transparent
                }
                val contentColor = when {
                    selected -> MaterialTheme.colorScheme.primary
                    focused -> MaterialTheme.colorScheme.onSurface
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                val border = when {
                    focused -> BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                    selected -> BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                    else -> null
                }

                Surface(
                    onClick = { onSelectRoute(item.route) },
                    shape = RoundedCornerShape(16.dp),
                    color = containerColor,
                    border = border,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 60.dp)
                        .onFocusChanged { focused = it.isFocused }
                        .testTag("tv_nav_${item.route}")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)
                    ) {
                        Icon(
                            imageVector = item.icon,
                            contentDescription = item.label,
                            tint = contentColor,
                            modifier = Modifier.size(24.dp)
                        )
                        Text(
                            text = item.label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
                            color = contentColor,
                            textAlign = TextAlign.Center,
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
