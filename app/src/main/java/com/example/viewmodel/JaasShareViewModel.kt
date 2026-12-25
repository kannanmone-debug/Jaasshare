package com.example.viewmodel

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.JaasShareApplication
import com.example.connectivity.BluetoothState
import com.example.connectivity.DeviceCapabilityChecker
import com.example.connectivity.DirectIpNetworkState
import com.example.connectivity.DirectIpTransferManager
import com.example.connectivity.HotspotState
import com.example.connectivity.NetworkUtils
import com.example.connectivity.WifiDirectState
import com.example.connectivity.nfc.NfcPairingTokenStore
import com.example.data.AppPreferences
import com.example.data.FileStorageHelper
import com.example.data.SaveLocationManager
import com.example.data.TransferHistoryEntity
import com.example.model.ConnectionMethod
import com.example.model.DeviceCapabilities
import com.example.model.DeviceType
import com.example.model.DiscoveredDevice
import com.example.model.IncomingTransferRequest
import com.example.model.PairingPayload
import com.example.model.QueuedTransferJob
import com.example.model.RetryTransferRequest
import com.example.model.SelectedFileItem
import com.example.model.TransferSessionState
import com.example.model.TransferStatus
import com.example.model.VisibilityMode
import com.example.ui.theme.AppThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class JaasShareViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as JaasShareApplication
    private val prefsRepo = app.preferencesRepository
    private val historyRepo = app.historyRepository
    private val transferEngine = app.transferEngine
    private val lanDiscovery = app.lanDiscoveryManager
    private val wifiDirect = app.wifiDirectManager
    private val hotspot = app.hotspotManager
    private val bluetooth = app.bluetoothManager
    private val directIp = app.directIpTransferManager

    private val _capabilities = MutableStateFlow(DeviceCapabilityChecker.inspect(application))
    val capabilities: StateFlow<DeviceCapabilities> = _capabilities.asStateFlow()

    val preferences: StateFlow<AppPreferences> = prefsRepo.preferencesFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = AppPreferences()
    )

    val effectiveTvMode: StateFlow<Boolean> = combine(_capabilities, preferences) { caps, prefs ->
        caps.isAndroidTv || prefs.tvModeOverride
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), _capabilities.value.isAndroidTv)

    private val _activeConnectionMethod = MutableStateFlow(ConnectionMethod.SAME_WIFI)
    val activeConnectionMethod: StateFlow<ConnectionMethod> = _activeConnectionMethod.asStateFlow()

    private val _selectedFiles = MutableStateFlow<List<SelectedFileItem>>(emptyList())
    val selectedFiles: StateFlow<List<SelectedFileItem>> = _selectedFiles.asStateFlow()

    private val _localIpAddress = MutableStateFlow(NetworkUtils.getBestLocalIp())
    val localIpAddress: StateFlow<String?> = _localIpAddress.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private val _queuedTransfers = MutableStateFlow<List<QueuedTransferJob>>(emptyList())
    val queuedTransfers: StateFlow<List<QueuedTransferJob>> = _queuedTransfers.asStateFlow()

    private val _nfcStatusMessage = MutableStateFlow("Tap phones together to connect")
    val nfcStatusMessage: StateFlow<String> = _nfcStatusMessage.asStateFlow()

    private val _pendingShareNavigateToSend = MutableStateFlow(false)
    val pendingShareNavigateToSend: StateFlow<Boolean> = _pendingShareNavigateToSend.asStateFlow()

    private val _pendingNavigateToProgress = MutableStateFlow(false)
    val pendingNavigateToProgress: StateFlow<Boolean> = _pendingNavigateToProgress.asStateFlow()

    val isReceiverRunning: StateFlow<Boolean> = transferEngine.isReceiverRunning
    val activePort: StateFlow<Int> = transferEngine.activePort
    val pairingPin: StateFlow<String> = transferEngine.pairingPin
    val transferSession: StateFlow<TransferSessionState> = transferEngine.sessionState
    val incomingRequest: StateFlow<IncomingTransferRequest?> = transferEngine.incomingRequest

    val lanScanning: StateFlow<Boolean> = lanDiscovery.isScanning
    val wifiDirectState: StateFlow<WifiDirectState> = wifiDirect.state
    val hotspotState: StateFlow<HotspotState> = hotspot.state
    val bluetoothState: StateFlow<BluetoothState> = bluetooth.state
    val directIpState: StateFlow<DirectIpNetworkState> = directIp.networkState

    val transferHistory: StateFlow<List<TransferHistoryEntity>> = historyRepo.allHistory.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val nearbyDevices: StateFlow<List<DiscoveredDevice>> = combine(
        lanDiscovery.discoveredDevices,
        wifiDirect.state,
        bluetooth.state,
        preferences
    ) { lanList, p2pState, btState, prefs ->
        val rawMerged = mutableListOf<DiscoveredDevice>()
        rawMerged.addAll(lanList)
        if (p2pState.isGroupFormed && !p2pState.isGroupOwner && !p2pState.groupOwnerIp.isNullOrBlank()) {
            rawMerged.add(
                DiscoveredDevice(
                    id = "p2p_go_${p2pState.groupOwnerIp}",
                    name = p2pState.groupSsid ?: "Direct Device",
                    deviceType = DeviceType.MOBILE,
                    connectionMethod = ConnectionMethod.WIFI_DIRECT,
                    ipAddress = p2pState.groupOwnerIp,
                    port = prefs.transferPort,
                    statusText = "Connected",
                    isOnline = true
                )
            )
        }
        rawMerged.addAll(p2pState.peers)
        rawMerged.addAll(btState.pairedDevices)

        mergeAndPrioritizeDevices(rawMerged).map { dev ->
            val trusted = prefs.isTrustedDevice(dev.name)
            val hasSavedPin = prefs.getTrustedPinFor(dev.name) != null
            val enrichedStatus = when {
                !dev.isOnline -> "Offline"
                dev.connectionMethod == ConnectionMethod.BLUETOOTH -> "Bluetooth Fallback"
                trusted && prefs.autoConnectTrustedDevices && hasSavedPin -> "Connected • Ready to Send"
                trusted -> "Trusted • Ready to Receive"
                else -> dev.statusText
            }
            dev.copy(
                isTrusted = trusted,
                statusText = enrichedStatus
            )
        }.sortedWith(
            compareByDescending<DiscoveredDevice> { it.isOnline }
                .thenByDescending { transportPriority(it.connectionMethod) }
                .thenByDescending { it.isTrusted }
                .thenByDescending { it.lastSeenMillis }
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val pairingPayload: StateFlow<PairingPayload> = combine(
        preferences,
        localIpAddress,
        activePort,
        pairingPin,
        activeConnectionMethod
    ) { prefs, localIp, port, pin, method ->
        val hs = hotspot.state.value
        val p2p = wifiDirect.state.value
        val resolvedIp = when (method) {
            ConnectionMethod.MOBILE_HOTSPOT -> hs.localIp ?: NetworkUtils.getBestLocalIp(preferHotspot = true) ?: localIp.orEmpty()
            ConnectionMethod.WIFI_DIRECT -> p2p.groupOwnerIp ?: NetworkUtils.getBestLocalIp(preferP2p = true) ?: localIp.orEmpty()
            else -> localIp ?: NetworkUtils.getBestLocalIp().orEmpty()
        }
        val devType = if (effectiveTvMode.value) DeviceType.TV else _capabilities.value.currentDeviceType
        PairingPayload(
            ipAddress = resolvedIp,
            port = port,
            pin = pin,
            deviceName = prefs.deviceName,
            deviceType = devType,
            connectionMethod = method,
            hotspotSsid = if (method == ConnectionMethod.MOBILE_HOTSPOT) hs.ssid else p2p.groupSsid,
            hotspotPassphrase = if (method == ConnectionMethod.MOBILE_HOTSPOT) hs.passphrase else p2p.groupPassphrase
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = PairingPayload(
            ipAddress = NetworkUtils.getBestLocalIp().orEmpty(),
            port = AppPreferences.DEFAULT_TRANSFER_PORT,
            pin = transferEngine.pairingPin.value,
            deviceName = AppPreferences.defaultDeviceName(),
            deviceType = _capabilities.value.currentDeviceType,
            connectionMethod = ConnectionMethod.SAME_WIFI
        )
    )

    init {
        refreshCapabilitiesAndNetwork()
        wifiDirect.initialize()
        if (_capabilities.value.isAndroidTv) {
            startReceiverMode()
        }

        // Automatically process queued transfers once the active session finishes
        viewModelScope.launch {
            transferEngine.sessionState.collect { state ->
                if (!state.isActive && state.status != TransferStatus.IDLE) {
                    processNextQueuedTransfer()
                }
            }
        }
        // Dynamically track Wi-Fi / Ethernet IP changes for Direct IP endpoint display and discovery
        viewModelScope.launch {
            var lastSeenIp: String? = directIp.networkState.value.localIp
            directIp.networkState.collect { netState ->
                if (_activeConnectionMethod.value !in setOf(ConnectionMethod.WIFI_DIRECT, ConnectionMethod.MOBILE_HOTSPOT)) {
                    _localIpAddress.value = netState.localIp ?: NetworkUtils.getBestLocalIp()
                }
                if (netState.localIp != lastSeenIp) {
                    lastSeenIp = netState.localIp
                    if (isReceiverRunning.value && netState.localIp != null) {
                        syncVisibilityAdvertising(activePort.value)
                    }
                }
            }
        }
    }

    fun clearStatusBanner() {
        _statusBanner.value = null
    }

    fun showMessage(msg: String) {
        _statusBanner.value = msg
    }

    fun clearDirectIpNotice() {
        directIp.clearIpChangedNotice()
    }

    fun refreshCapabilitiesAndNetwork() {
        _capabilities.value = DeviceCapabilityChecker.inspect(app)
        val refreshedDirectIp = directIp.refreshNetworkState()
        _localIpAddress.value = when (_activeConnectionMethod.value) {
            ConnectionMethod.WIFI_DIRECT -> NetworkUtils.getBestLocalIp(preferP2p = true)
            ConnectionMethod.MOBILE_HOTSPOT -> NetworkUtils.getBestLocalIp(preferHotspot = true)
            else -> refreshedDirectIp.localIp ?: NetworkUtils.getBestLocalIp()
        }
        bluetooth.refreshPairedDevices()
    }

    fun selectConnectionMethod(method: ConnectionMethod) {
        _activeConnectionMethod.value = method
        refreshCapabilitiesAndNetwork()
    }

    // --- Android Share Sheet & File Selection ---

    fun ingestSharedUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        addSelectedUris(uris, isFromShareSheet = true)
        _pendingShareNavigateToSend.value = true
        if (preferences.value.autoDiscoveryEnabled) {
            refreshDiscovery()
        }
    }

    fun consumeShareNavigation() {
        _pendingShareNavigateToSend.value = false
    }

    fun requestNavigateToTransferProgress() {
        _pendingNavigateToProgress.value = true
    }

    fun consumeProgressNavigation() {
        _pendingNavigateToProgress.value = false
    }

    fun addSelectedUris(uris: List<Uri>, isFromShareSheet: Boolean = false) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            var skippedCount = 0
            val resolved = uris.mapNotNull { uri ->
                val item = FileStorageHelper.resolveSelectedFile(app, uri)
                if (item == null) {
                    skippedCount++
                }
                item
            }
            val existingUris = _selectedFiles.value.map { it.uri }.toSet()
            val newlyAdded = resolved.filter { it.uri !in existingUris }
            if (newlyAdded.isNotEmpty()) {
                _selectedFiles.value = _selectedFiles.value + newlyAdded
            }
            if (skippedCount > 0) {
                _statusBanner.value = if (newlyAdded.isEmpty()) {
                    "Shared file is unavailable or inaccessible"
                } else {
                    "Added ${newlyAdded.size} file(s); $skippedCount inaccessible item(s) skipped"
                }
            } else if (isFromShareSheet && newlyAdded.isNotEmpty()) {
                _statusBanner.value = "Ready to share ${newlyAdded.size} file(s) • Select a device"
            }
        }
    }

    fun removeSelectedFile(id: String) {
        _selectedFiles.value = _selectedFiles.value.filterNot { it.id == id }
    }

    fun clearSelectedFiles() {
        _selectedFiles.value = emptyList()
    }

    // --- Receiver Mode & NFC HCE Token Registration ---

    fun startReceiverMode() {
        refreshCapabilitiesAndNetwork()
        val prefs = preferences.value
        val boundPort = transferEngine.startTcpReceiver(
            port = prefs.transferPort,
            deviceNameProvider = { preferences.value.deviceName },
            deviceTypeProvider = { if (effectiveTvMode.value) DeviceType.TV else _capabilities.value.currentDeviceType },
            encryptProvider = { preferences.value.encryptTransfers },
            customSaveFolderProvider = { preferences.value.saveFolderUri },
            visibilityModeProvider = { preferences.value.visibilityMode },
            trustedDevicesProvider = { preferences.value.trustedDevices },
            trustedDevicePinsProvider = { preferences.value.trustedDevicePins },
            autoAcceptTrustedProvider = { preferences.value.autoAcceptTrustedTransfers },
            notificationsEnabledProvider = { preferences.value.transferNotificationsEnabled }
        )

        syncVisibilityAdvertising(boundPort)
        syncNfcHceProvider()

        if (_capabilities.value.hasBluetooth && _capabilities.value.isBluetoothEnabled) {
            bluetooth.startRfcommReceiver { input, output, closeable, remoteAddr ->
                transferEngine.handleIncomingBluetoothConnection(
                    inputStream = input,
                    outputStream = output,
                    closeable = closeable,
                    remoteAddress = remoteAddr,
                    receiverName = preferences.value.deviceName,
                    receiverDeviceType = if (effectiveTvMode.value) DeviceType.TV else _capabilities.value.currentDeviceType,
                    encryptEnabled = preferences.value.encryptTransfers,
                    customSaveFolderUri = preferences.value.saveFolderUri,
                    visibilityMode = preferences.value.visibilityMode,
                    trustedDevices = preferences.value.trustedDevices,
                    trustedDevicePins = preferences.value.trustedDevicePins,
                    autoAcceptTrusted = preferences.value.autoAcceptTrustedTransfers,
                    notificationsEnabled = preferences.value.transferNotificationsEnabled
                )
            }
        }
    }

    fun stopReceiverMode() {
        transferEngine.stopTcpReceiver()
        lanDiscovery.stopAdvertising()
        bluetooth.stopRfcommReceiver()
        NfcPairingTokenStore.setActiveReceiverProvider(null)
    }

    private fun syncVisibilityAdvertising(port: Int) {
        val prefs = preferences.value
        val devType = if (effectiveTvMode.value) DeviceType.TV else _capabilities.value.currentDeviceType
        if (prefs.visibilityMode == VisibilityMode.HIDDEN) {
            lanDiscovery.stopAdvertising()
        } else if (isReceiverRunning.value) {
            lanDiscovery.startAdvertising(prefs.deviceName, devType, port)
        }
    }

    private fun syncNfcHceProvider() {
        val prefs = preferences.value
        if (isReceiverRunning.value && prefs.nfcTapToShareEnabled && _capabilities.value.hasNfcHce) {
            NfcPairingTokenStore.setActiveReceiverProvider { pairingPayload.value }
        } else {
            NfcPairingTokenStore.setActiveReceiverProvider(null)
        }
    }

    fun regeneratePin() {
        transferEngine.regeneratePin()
        _statusBanner.value = "Updated pairing code"
    }

    fun approveIncomingTransfer(trustSender: Boolean = false) {
        val senderName = incomingRequest.value?.senderName
        if (trustSender && !senderName.isNullOrBlank()) {
            addTrustedDevice(senderName)
        }
        transferEngine.respondToIncomingRequest(true)
    }

    fun rejectIncomingTransfer() {
        transferEngine.respondToIncomingRequest(false)
    }

    // --- Discovery & Connection Controls ---

    fun refreshDiscovery(force: Boolean = true) {
        refreshCapabilitiesAndNetwork()
        if (!force && !preferences.value.autoDiscoveryEnabled) {
            lanDiscovery.stopDiscovery()
            return
        }
        lanDiscovery.startDiscovery()
        lanDiscovery.triggerImmediateProbe()
        if (_capabilities.value.hasBluetooth) {
            bluetooth.refreshPairedDevices()
        }
    }

    fun startWifiDirectDiscovery() {
        _activeConnectionMethod.value = ConnectionMethod.WIFI_DIRECT
        wifiDirect.discoverPeers()
    }

    fun createWifiDirectGroup() {
        _activeConnectionMethod.value = ConnectionMethod.WIFI_DIRECT
        wifiDirect.createReceiverGroup()
        startReceiverMode()
    }

    fun connectWifiDirectPeer(deviceAddress: String) {
        _activeConnectionMethod.value = ConnectionMethod.WIFI_DIRECT
        wifiDirect.connectToPeer(deviceAddress)
    }

    fun disconnectWifiDirect() {
        wifiDirect.removeGroup()
    }

    fun startLocalHotspot() {
        _activeConnectionMethod.value = ConnectionMethod.MOBILE_HOTSPOT
        hotspot.startLocalOnlyHotspot()
        startReceiverMode()
    }

    fun stopLocalHotspot() {
        hotspot.stopLocalOnlyHotspot()
    }

    fun openSystemHotspotSettings(context: Context) {
        hotspot.openSystemHotspotSettings(context)
    }

    fun openSystemWifiSettings(context: Context) {
        hotspot.openSystemWifiSettings(context)
    }

    fun openSystemBluetoothSettings(context: Context) {
        bluetooth.openBluetoothSettings(context)
    }

    fun startBluetoothReceiver() {
        if (!_capabilities.value.hasBluetooth) {
            _statusBanner.value = "Bluetooth is not supported on this device"
            return
        }
        bluetooth.startRfcommReceiver { input, output, closeable, remoteAddr ->
            transferEngine.handleIncomingBluetoothConnection(
                inputStream = input,
                outputStream = output,
                closeable = closeable,
                remoteAddress = remoteAddr,
                receiverName = preferences.value.deviceName,
                receiverDeviceType = if (effectiveTvMode.value) DeviceType.TV else _capabilities.value.currentDeviceType,
                encryptEnabled = preferences.value.encryptTransfers,
                customSaveFolderUri = preferences.value.saveFolderUri,
                visibilityMode = preferences.value.visibilityMode,
                trustedDevices = preferences.value.trustedDevices,
                trustedDevicePins = preferences.value.trustedDevicePins,
                autoAcceptTrusted = preferences.value.autoAcceptTrustedTransfers,
                notificationsEnabled = preferences.value.transferNotificationsEnabled
            )
        }
    }

    // --- NFC Tap-to-Share Handling ---

    fun resetNfcStatus() {
        _nfcStatusMessage.value = "Tap phones together to connect"
    }

    fun onNfcPairingError(error: String) {
        _nfcStatusMessage.value = error
        _statusBanner.value = error
    }

    fun onNfcPairingPayloadReceived(payload: PairingPayload): Boolean {
        _nfcStatusMessage.value = "Device connected • Ready to send"
        val files = _selectedFiles.value
        if (files.isEmpty()) {
            _statusBanner.value = "Connected to ${payload.deviceName}. Select files to send."
            return false
        }
        sendOrQueueTcpTransfer(
            files = files,
            targetIp = payload.ipAddress,
            targetPort = payload.port,
            pin = payload.pin,
            peerName = payload.deviceName,
            peerType = payload.deviceType,
            method = ConnectionMethod.NFC_TAP
        )
        return true
    }

    // --- Sending & Queue Management ---

    fun getSavedPinForTrustedDevice(device: DiscoveredDevice): String? {
        val prefs = preferences.value
        if (!prefs.autoConnectTrustedDevices) return null
        if (!prefs.isTrustedDevice(device.name)) return null
        return prefs.getTrustedPinFor(device.name)
    }

    fun sendSelectedFilesToDevice(device: DiscoveredDevice, pin: String) {
        val files = _selectedFiles.value
        if (files.isEmpty()) {
            _statusBanner.value = "Select at least one file first"
            return
        }
        val cleanPin = pin.trim().ifBlank { getSavedPinForTrustedDevice(device).orEmpty() }
        if (cleanPin.length < 4) {
            _statusBanner.value = "Enter the receiver's 6-digit pairing code"
            return
        }
        val senderName = preferences.value.deviceName
        val senderType = if (effectiveTvMode.value) DeviceType.TV else _capabilities.value.currentDeviceType

        // Always prefer Same Wi-Fi / Wi-Fi Direct over Bluetooth when the same peer is online over Wi-Fi
        val effectiveDevice = resolvePreferredTargetDevice(device, lanDiscovery.discoveredDevices.value)

        when {
            !effectiveDevice.ipAddress.isNullOrBlank() && effectiveDevice.connectionMethod != ConnectionMethod.BLUETOOTH -> {
                viewModelScope.launch {
                    val reachable = withContext(Dispatchers.IO) {
                        lanDiscovery.verifyTcpReachability(effectiveDevice.ipAddress, effectiveDevice.port)
                    }
                    if (!reachable) {
                        _statusBanner.value = "${effectiveDevice.name} is not reachable on the current Wi-Fi network. Refreshing…"
                        lanDiscovery.triggerImmediateProbe()
                        return@launch
                    }
                    sendOrQueueTcpTransfer(
                        files = files,
                        targetIp = effectiveDevice.ipAddress,
                        targetPort = effectiveDevice.port,
                        pin = cleanPin,
                        peerName = effectiveDevice.name,
                        peerType = effectiveDevice.deviceType,
                        method = effectiveDevice.connectionMethod
                    )
                }
            }
            effectiveDevice.connectionMethod == ConnectionMethod.BLUETOOTH && !effectiveDevice.bluetoothAddress.isNullOrBlank() -> {
                val totalBytes = files.sumOf { it.sizeBytes }
                if (totalBytes > LARGE_FILE_BLUETOOTH_WARN_BYTES) {
                    _statusBanner.value = "Using Bluetooth Fallback (slower for large files). Connect both devices to the same Wi-Fi for high-speed transfer."
                }
                if (transferSession.value.isActive) {
                    enqueueTransfer(
                        RetryTransferRequest(
                            files = files,
                            targetIp = null,
                            targetPort = 0,
                            targetBluetoothAddress = effectiveDevice.bluetoothAddress,
                            peerName = effectiveDevice.name,
                            peerDeviceType = effectiveDevice.deviceType,
                            pin = cleanPin,
                            connectionMethod = ConnectionMethod.BLUETOOTH
                        )
                    )
                    return
                }
                transferEngine.sendFilesViaCustomStream(
                    files = files,
                    pin = cleanPin,
                    senderName = senderName,
                    senderDeviceType = senderType,
                    peerNameHint = effectiveDevice.name,
                    peerDeviceTypeHint = effectiveDevice.deviceType,
                    bluetoothAddress = effectiveDevice.bluetoothAddress,
                    streamConnector = {
                        withContext(Dispatchers.IO) {
                            bluetooth.connectRfcomm(effectiveDevice.bluetoothAddress)
                        }
                    }
                )
            }
            !effectiveDevice.wifiDirectAddress.isNullOrBlank() -> {
                wifiDirect.connectToPeer(effectiveDevice.wifiDirectAddress)
                _statusBanner.value = "Connecting to ${effectiveDevice.name}…"
            }
            else -> {
                _statusBanner.value = "Device is not ready to receive"
            }
        }
    }

    fun sendSelectedFilesManual(
        ipAddress: String,
        port: Int,
        pin: String,
        peerName: String = "Nearby Device",
        peerType: DeviceType = DeviceType.MOBILE,
        method: ConnectionMethod = _activeConnectionMethod.value
    ) {
        val files = _selectedFiles.value
        if (files.isEmpty()) {
            _statusBanner.value = "Select at least one file first"
            return
        }
        val cleanIp = ipAddress.trim()
        val cleanPin = pin.trim()
        if (cleanIp.isBlank() || cleanPin.length < 4) {
            _statusBanner.value = "Enter receiver details and pairing code"
            return
        }
        sendOrQueueTcpTransfer(
            files = files,
            targetIp = cleanIp,
            targetPort = port.coerceIn(1024, 65535),
            pin = cleanPin,
            peerName = peerName,
            peerType = peerType,
            method = method
        )
    }

    fun sendSelectedFilesByQrPayload(payload: PairingPayload): Boolean {
        val files = _selectedFiles.value
        if (files.isEmpty()) {
            _statusBanner.value = "Connected to ${payload.deviceName}. Select files to send."
            return false
        }
        if (payload.ipAddress.isNotBlank()) {
            // Save QR-paired receiver as a Trusted Device with its verified pairing PIN
            addTrustedDevice(payload.deviceName, payload.pin)
            sendOrQueueTcpTransfer(
                files = files,
                targetIp = payload.ipAddress,
                targetPort = payload.port,
                pin = payload.pin,
                peerName = payload.deviceName,
                peerType = payload.deviceType,
                method = payload.connectionMethod
            )
            return true
        }
        return false
    }

    /**
     * Lightweight Direct IP reachability probe using the existing JAAS SHARE ServerChallenge.
     * Used strictly by the explicit "Test Connection" button before sending.
     */
    suspend fun probeDirectIpReceiver(ip: String, port: Int): DirectIpTransferManager.ProbeResult =
        withContext(Dispatchers.IO) {
            DirectIpTransferManager.probeReceiver(ip, port)
        }

    /**
     * Optional Direct Local IP Transfer entry point.
     * Validates private local IPv4, port, pairing code, and Wi-Fi status, then delegates directly
     * to the existing [SocketTransferEngine.sendFilesViaTcp] pipeline with NO Bluetooth fallback.
     */
    fun sendSelectedFilesDirectIp(ipAddress: String, port: Int, pin: String): Boolean {
        val files = _selectedFiles.value
        if (files.isEmpty()) {
            _statusBanner.value = "Select at least one file first"
            return false
        }
        val currentLocalIp = directIp.refreshNetworkState().localIp ?: NetworkUtils.getBestLocalIp()
        return when (
            val check = DirectIpTransferManager.validateTarget(
                ipRaw = ipAddress,
                portRaw = port.toString(),
                pinRaw = pin,
                localIp = currentLocalIp,
                requireLanConnected = true
            )
        ) {
            is DirectIpTransferManager.ValidationResult.Error -> {
                _statusBanner.value = check.message
                false
            }
            is DirectIpTransferManager.ValidationResult.Valid -> {
                sendOrQueueTcpTransfer(
                    files = files,
                    targetIp = check.ipAddress,
                    targetPort = check.port,
                    pin = check.pin,
                    peerName = "Direct IP Receiver",
                    peerType = DeviceType.TV,
                    method = ConnectionMethod.DIRECT_IP
                )
                true
            }
        }
    }

    private fun sendOrQueueTcpTransfer(
        files: List<SelectedFileItem>,
        targetIp: String,
        targetPort: Int,
        pin: String,
        peerName: String,
        peerType: DeviceType,
        method: ConnectionMethod
    ) {
        if (transferSession.value.isActive) {
            enqueueTransfer(
                RetryTransferRequest(
                    files = files,
                    targetIp = targetIp,
                    targetPort = targetPort,
                    targetBluetoothAddress = null,
                    peerName = peerName,
                    peerDeviceType = peerType,
                    pin = pin,
                    connectionMethod = method
                )
            )
            return
        }
        val prefs = preferences.value
        transferEngine.sendFilesViaTcp(
            files = files,
            targetIp = targetIp,
            targetPort = targetPort,
            pin = pin,
            senderName = prefs.deviceName,
            senderDeviceType = if (effectiveTvMode.value) DeviceType.TV else _capabilities.value.currentDeviceType,
            peerNameHint = peerName,
            peerDeviceTypeHint = peerType,
            connectionMethod = method,
            removeLocationMetadata = prefs.removeLocationMetadata,
            notificationsEnabled = prefs.transferNotificationsEnabled,
            onHandshakeAuthenticated = { verifiedPeerName, verifiedPin ->
                viewModelScope.launch {
                    prefsRepo.addTrustedDevice(verifiedPeerName, verifiedPin)
                }
            }
        )
    }

    private fun enqueueTransfer(request: RetryTransferRequest) {
        val job = QueuedTransferJob(
            id = UUID.randomUUID().toString(),
            peerName = request.peerName,
            peerDeviceType = request.peerDeviceType,
            fileCount = request.files.size,
            totalBytes = request.files.sumOf { it.sizeBytes },
            request = request
        )
        _queuedTransfers.value = _queuedTransfers.value + job
        _statusBanner.value = "Queued transfer to ${request.peerName}"
    }

    fun removeQueuedTransfer(id: String) {
        _queuedTransfers.value = _queuedTransfers.value.filterNot { it.id == id }
    }

    private fun processNextQueuedTransfer() {
        val queue = _queuedTransfers.value
        if (queue.isEmpty() || transferSession.value.isActive) return
        val next = queue.first()
        _queuedTransfers.value = queue.drop(1)

        val prefs = preferences.value
        val senderType = if (effectiveTvMode.value) DeviceType.TV else _capabilities.value.currentDeviceType
        val req = next.request
        if (req.connectionMethod == ConnectionMethod.BLUETOOTH && !req.targetBluetoothAddress.isNullOrBlank()) {
            transferEngine.sendFilesViaCustomStream(
                files = req.files,
                pin = req.pin,
                senderName = prefs.deviceName,
                senderDeviceType = senderType,
                peerNameHint = req.peerName,
                peerDeviceTypeHint = req.peerDeviceType,
                bluetoothAddress = req.targetBluetoothAddress,
                streamConnector = { withContext(Dispatchers.IO) { bluetooth.connectRfcomm(req.targetBluetoothAddress) } }
            )
        } else if (!req.targetIp.isNullOrBlank()) {
            transferEngine.sendFilesViaTcp(
                files = req.files,
                targetIp = req.targetIp,
                targetPort = req.targetPort,
                pin = req.pin,
                senderName = prefs.deviceName,
                senderDeviceType = senderType,
                peerNameHint = req.peerName,
                peerDeviceTypeHint = req.peerDeviceType,
                connectionMethod = req.connectionMethod,
                removeLocationMetadata = prefs.removeLocationMetadata,
                notificationsEnabled = prefs.transferNotificationsEnabled
            )
        }
    }

    fun cancelActiveTransfer() {
        transferEngine.cancelActiveTransfer()
    }

    fun retryLastTransfer() {
        val retried = transferEngine.retryLastTransfer(
            senderName = preferences.value.deviceName,
            senderDeviceType = if (effectiveTvMode.value) DeviceType.TV else _capabilities.value.currentDeviceType,
            bluetoothConnector = { addr -> bluetooth.connectRfcomm(addr) }
        )
        if (!retried) {
            _statusBanner.value = "No previous transfer available to retry"
        }
    }

    fun resetTransferState() {
        transferEngine.resetSessionToIdle()
    }

    // --- History & File Actions ---

    fun openFile(context: Context, uriString: String?, mimeType: String?, fileName: String? = null) {
        val result = FileStorageHelper.openReceivedFile(context, uriString, mimeType, fileName)
        val errorMessage = when (result) {
            FileStorageHelper.OpenFileResult.Opened -> null
            is FileStorageHelper.OpenFileResult.FileMissing -> result.message
            is FileStorageHelper.OpenFileResult.FileEmpty -> result.message
            is FileStorageHelper.OpenFileResult.InvalidUri -> result.message
            is FileStorageHelper.OpenFileResult.PermissionDenied -> result.message
            is FileStorageHelper.OpenFileResult.NoCompatibleApp -> result.message
            is FileStorageHelper.OpenFileResult.ApkInstallNotPermitted -> result.message
            is FileStorageHelper.OpenFileResult.Failed -> result.message
        }
        if (errorMessage != null) {
            android.util.Log.w("JaasShareViewModel", "Open file failed for $fileName ($uriString): $errorMessage")
            // Reset before emitting so repeated taps on the same error always trigger Snackbar feedback
            if (_statusBanner.value == errorMessage) {
                _statusBanner.value = null
            }
            _statusBanner.value = errorMessage
        }
    }

    fun shareFileAgain(context: Context, uriString: String, mimeType: String, fileName: String) {
        val shared = FileStorageHelper.shareFile(context, uriString, mimeType, fileName)
        if (!shared) {
            _statusBanner.value = "Unable to share this file"
        }
    }

    fun deleteHistoryItem(id: Long) {
        viewModelScope.launch { historyRepo.deleteEntry(id) }
    }

    fun deleteReceivedFileAndHistory(context: Context, entry: TransferHistoryEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            val fileDeleted = entry.savedUri?.let { FileStorageHelper.deleteStoredFile(context, it) } ?: false
            historyRepo.deleteEntry(entry.id)
            _statusBanner.value = if (fileDeleted) {
                "Deleted ${entry.fileName}"
            } else {
                "Removed ${entry.fileName} from history"
            }
        }
    }

    fun clearHistory() {
        viewModelScope.launch {
            historyRepo.clearHistory()
            _statusBanner.value = "Transfer history cleared"
        }
    }

    // --- Settings ---

    fun updateDeviceName(name: String) {
        viewModelScope.launch {
            prefsRepo.updateDeviceName(name)
            _statusBanner.value = "Device name updated"
        }
    }

    fun updateTransferPort(port: Int) {
        viewModelScope.launch {
            prefsRepo.updateTransferPort(port)
            _statusBanner.value = "Transfer settings updated"
        }
    }

    fun updateEncryptTransfers(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.updateEncryptTransfers(enabled) }
    }

    fun updateSaveFolder(uri: Uri?, label: String) {
        viewModelScope.launch {
            val previousUri = preferences.value.saveFolderUri
            val newUriString = uri?.toString()
            prefsRepo.updateSaveFolder(newUriString, label)
            SaveLocationManager.releaseOldPersistablePermission(app, previousUri, newUriString)
            _statusBanner.value = if (newUriString == null) {
                "Default save location reset to $label"
            } else {
                "Default save location set to $label"
            }
        }
    }

    fun updateTvModeOverride(enabled: Boolean) {
        viewModelScope.launch { prefsRepo.updateTvModeOverride(enabled) }
    }

    fun updateThemeMode(mode: AppThemeMode) {
        viewModelScope.launch {
            prefsRepo.updateThemeMode(mode)
            _statusBanner.value = "Theme set to ${mode.displayName}"
        }
    }

    fun updateVisibilityMode(mode: VisibilityMode) {
        viewModelScope.launch {
            prefsRepo.updateVisibilityMode(mode)
            if (isReceiverRunning.value) {
                syncVisibilityAdvertising(activePort.value)
            }
            _statusBanner.value = "Visibility set to ${mode.displayName}"
        }
    }

    fun addTrustedDevice(deviceName: String, pin: String? = null) {
        viewModelScope.launch {
            prefsRepo.addTrustedDevice(deviceName, pin)
            _statusBanner.value = "Added $deviceName to Trusted Devices"
        }
    }

    fun removeTrustedDevice(deviceName: String) {
        viewModelScope.launch {
            prefsRepo.removeTrustedDevice(deviceName)
            _statusBanner.value = "Removed $deviceName from Trusted Devices"
        }
    }

    fun updateNfcTapToShareEnabled(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.updateNfcTapToShareEnabled(enabled)
            syncNfcHceProvider()
        }
    }

    fun updateRemoveLocationMetadata(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.updateRemoveLocationMetadata(enabled)
        }
    }

    fun updateTransferNotificationsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.updateTransferNotificationsEnabled(enabled)
        }
    }

    fun updateAutoAcceptTrustedTransfers(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.updateAutoAcceptTrustedTransfers(enabled)
        }
    }

    fun updateAutoDiscoveryEnabled(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.updateAutoDiscoveryEnabled(enabled)
            if (enabled) {
                lanDiscovery.startDiscovery()
            } else {
                lanDiscovery.stopDiscovery()
            }
        }
    }

    fun updateAutoConnectTrustedDevices(enabled: Boolean) {
        viewModelScope.launch {
            prefsRepo.updateAutoConnectTrustedDevices(enabled)
        }
    }

    override fun onCleared() {
        lanDiscovery.stopDiscovery()
        NfcPairingTokenStore.setActiveReceiverProvider(null)
        super.onCleared()
    }

    companion object {
        private const val LARGE_FILE_BLUETOOTH_WARN_BYTES = 25L * 1024L * 1024L // 25 MB

        internal fun transportPriority(method: ConnectionMethod): Int = when (method) {
            ConnectionMethod.SAME_WIFI -> 4
            ConnectionMethod.DIRECT_IP -> 4
            ConnectionMethod.WIFI_DIRECT -> 3
            ConnectionMethod.MOBILE_HOTSPOT -> 2
            ConnectionMethod.NFC_TAP -> 2
            ConnectionMethod.BLUETOOTH -> 1
        }

        /**
         * Deduplicates discovered devices sharing the same normalized name, always keeping the
         * higher-speed Wi-Fi transport over Bluetooth while preserving the Bluetooth MAC address
         * as a fallback attribute.
         */
        internal fun mergeAndPrioritizeDevices(devices: List<DiscoveredDevice>): List<DiscoveredDevice> {
            val byKey = LinkedHashMap<String, DiscoveredDevice>()
            for (dev in devices) {
                val key = dev.name.trim().lowercase().ifBlank { dev.id }
                val existing = byKey[key]
                if (existing == null) {
                    byKey[key] = dev
                } else {
                    val existingRank = (if (existing.isOnline) 10 else 0) + transportPriority(existing.connectionMethod)
                    val incomingRank = (if (dev.isOnline) 10 else 0) + transportPriority(dev.connectionMethod)
                    byKey[key] = if (incomingRank > existingRank) {
                        dev.copy(
                            bluetoothAddress = dev.bluetoothAddress ?: existing.bluetoothAddress,
                            wifiDirectAddress = dev.wifiDirectAddress ?: existing.wifiDirectAddress
                        )
                    } else {
                        existing.copy(
                            bluetoothAddress = existing.bluetoothAddress ?: dev.bluetoothAddress,
                            wifiDirectAddress = existing.wifiDirectAddress ?: dev.wifiDirectAddress
                        )
                    }
                }
            }
            return byKey.values.toList()
        }

        /**
         * If the selected device uses Bluetooth Fallback but an online Same Wi-Fi peer with the same
         * device name is available, transparently upgrades the target to direct Wi-Fi LAN TCP.
         */
        internal fun resolvePreferredTargetDevice(
            selected: DiscoveredDevice,
            lanDevices: List<DiscoveredDevice>
        ): DiscoveredDevice {
            if (selected.connectionMethod != ConnectionMethod.BLUETOOTH) return selected
            val match = lanDevices.firstOrNull { lan ->
                lan.isOnline &&
                    !lan.ipAddress.isNullOrBlank() &&
                    lan.name.trim().equals(selected.name.trim(), ignoreCase = true)
            }
            return match ?: selected
        }
    }
}
