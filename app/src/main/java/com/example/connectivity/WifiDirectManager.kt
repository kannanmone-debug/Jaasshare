package com.example.connectivity

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WpsInfo
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import com.example.model.ConnectionMethod
import com.example.model.DeviceType
import com.example.model.DiscoveredDevice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class WifiDirectState(
    val isSupported: Boolean = false,
    val isEnabled: Boolean = false,
    val isDiscovering: Boolean = false,
    val isGroupFormed: Boolean = false,
    val isGroupOwner: Boolean = false,
    val groupOwnerIp: String? = null,
    val groupSsid: String? = null,
    val groupPassphrase: String? = null,
    val statusMessage: String = "Idle",
    val peers: List<DiscoveredDevice> = emptyList()
)

class WifiDirectManager(private val context: Context) {

    private val manager: WifiP2pManager? =
        context.applicationContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private var channel: WifiP2pManager.Channel? = null
    private var receiverRegistered = false

    private val _state = MutableStateFlow(
        WifiDirectState(isSupported = manager != null)
    )
    val state: StateFlow<WifiDirectState> = _state.asStateFlow()

    private val p2pReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val p2pState = intent.getIntExtra(
                        WifiP2pManager.EXTRA_WIFI_STATE,
                        WifiP2pManager.WIFI_P2P_STATE_DISABLED
                    )
                    val enabled = p2pState == WifiP2pManager.WIFI_P2P_STATE_ENABLED
                    _state.value = _state.value.copy(
                        isEnabled = enabled,
                        statusMessage = if (enabled) "Wi-Fi Direct Ready" else "Wi-Fi Direct Off (enable Wi-Fi)"
                    )
                }
                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                    requestPeers()
                }
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    requestConnectionAndGroupInfo()
                }
            }
        }
    }

    fun initialize() {
        if (manager == null) {
            _state.value = _state.value.copy(isSupported = false, statusMessage = "Wi-Fi Direct not supported")
            return
        }
        if (channel == null) {
            channel = manager.initialize(context.applicationContext, Looper.getMainLooper(), null)
        }
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
                addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.applicationContext.registerReceiver(p2pReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                context.applicationContext.registerReceiver(p2pReceiver, filter)
            }
            receiverRegistered = true
        }
        requestConnectionAndGroupInfo()
    }

    @SuppressLint("MissingPermission")
    fun discoverPeers() {
        initialize()
        val mgr = manager ?: return
        val ch = channel ?: return
        _state.value = _state.value.copy(isDiscovering = true, statusMessage = "Scanning Wi-Fi Direct peers…")
        runCatching {
            mgr.discoverPeers(ch, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    _state.value = _state.value.copy(
                        isDiscovering = true,
                        statusMessage = "Discovering nearby Wi-Fi Direct devices…"
                    )
                    requestPeers()
                }

                override fun onFailure(reason: Int) {
                    _state.value = _state.value.copy(
                        isDiscovering = false,
                        statusMessage = "Wi-Fi Direct scan failed (${reasonToText(reason)})"
                    )
                }
            })
        }.onFailure { e ->
            _state.value = _state.value.copy(
                isDiscovering = false,
                statusMessage = e.message ?: "Missing Nearby Wi-Fi permission"
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun createReceiverGroup() {
        initialize()
        val mgr = manager ?: return
        val ch = channel ?: return
        _state.value = _state.value.copy(statusMessage = "Creating direct Wi-Fi Direct group…")
        runCatching {
            mgr.createGroup(ch, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    _state.value = _state.value.copy(statusMessage = "Wi-Fi Direct Group created")
                    requestConnectionAndGroupInfo()
                }

                override fun onFailure(reason: Int) {
                    if (reason == WifiP2pManager.BUSY) {
                        requestConnectionAndGroupInfo()
                    } else {
                        _state.value = _state.value.copy(
                            statusMessage = "Group creation failed (${reasonToText(reason)})"
                        )
                    }
                }
            })
        }.onFailure { e ->
            _state.value = _state.value.copy(statusMessage = e.message ?: "Permission required for Wi-Fi Direct")
        }
    }

    @SuppressLint("MissingPermission")
    fun connectToPeer(deviceAddress: String, preferReceiverAsOwner: Boolean = true) {
        initialize()
        val mgr = manager ?: return
        val ch = channel ?: return
        val config = WifiP2pConfig().apply {
            this.deviceAddress = deviceAddress
            wps.setup = WpsInfo.PBC
            groupOwnerIntent = if (preferReceiverAsOwner) 0 else 15
        }
        _state.value = _state.value.copy(statusMessage = "Connecting via Wi-Fi Direct…")
        runCatching {
            mgr.connect(ch, config, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    _state.value = _state.value.copy(statusMessage = "Invitation sent — confirm on peer device")
                }

                override fun onFailure(reason: Int) {
                    _state.value = _state.value.copy(
                        statusMessage = "Wi-Fi Direct connect failed (${reasonToText(reason)})"
                    )
                }
            })
        }.onFailure { e ->
            _state.value = _state.value.copy(statusMessage = e.message ?: "Permission required")
        }
    }

    @SuppressLint("MissingPermission")
    fun removeGroup() {
        val mgr = manager ?: return
        val ch = channel ?: return
        runCatching {
            mgr.removeGroup(ch, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    _state.value = _state.value.copy(
                        isGroupFormed = false,
                        isGroupOwner = false,
                        groupOwnerIp = null,
                        groupSsid = null,
                        groupPassphrase = null,
                        statusMessage = "Wi-Fi Direct disconnected"
                    )
                }

                override fun onFailure(reason: Int) = Unit
            })
        }
    }

    @SuppressLint("MissingPermission")
    private fun requestPeers() {
        val mgr = manager ?: return
        val ch = channel ?: return
        runCatching {
            mgr.requestPeers(ch) { peerList ->
                val mapped = peerList.deviceList.map { device ->
                    DiscoveredDevice(
                        id = "p2p_${device.deviceAddress}",
                        name = device.deviceName.ifBlank { "Wi-Fi Direct Device" },
                        deviceType = guessDeviceType(device),
                        connectionMethod = ConnectionMethod.WIFI_DIRECT,
                        wifiDirectAddress = device.deviceAddress,
                        statusText = p2pDeviceStatus(device.status)
                    )
                }
                _state.value = _state.value.copy(peers = mapped)
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun requestConnectionAndGroupInfo() {
        val mgr = manager ?: return
        val ch = channel ?: return
        runCatching {
            mgr.requestConnectionInfo(ch) { info: WifiP2pInfo? ->
                if (info != null && info.groupFormed) {
                    val ownerIp = info.groupOwnerAddress?.hostAddress
                    _state.value = _state.value.copy(
                        isGroupFormed = true,
                        isGroupOwner = info.isGroupOwner,
                        groupOwnerIp = ownerIp,
                        statusMessage = if (info.isGroupOwner) {
                            "Wi-Fi Direct Host Active (${ownerIp ?: "192.168.49.1"})"
                        } else {
                            "Connected to P2P Host (${ownerIp ?: "Resolving…"})"
                        }
                    )
                } else {
                    _state.value = _state.value.copy(
                        isGroupFormed = false,
                        isGroupOwner = false,
                        groupOwnerIp = null
                    )
                }
            }
            mgr.requestGroupInfo(ch) { group: WifiP2pGroup? ->
                _state.value = _state.value.copy(
                    groupSsid = group?.networkName,
                    groupPassphrase = group?.passphrase
                )
            }
        }
    }

    fun shutdown() {
        if (receiverRegistered) {
            runCatching { context.applicationContext.unregisterReceiver(p2pReceiver) }
            receiverRegistered = false
        }
        channel = null
    }

    private fun guessDeviceType(device: WifiP2pDevice): DeviceType {
        val nameLower = device.deviceName.lowercase()
        val typeLower = device.primaryDeviceType.orEmpty().lowercase()
        return if (nameLower.contains("tv") || nameLower.contains("shield") || typeLower.startsWith("7-")) {
            DeviceType.TV
        } else {
            DeviceType.MOBILE
        }
    }

    private fun p2pDeviceStatus(status: Int): String = when (status) {
        WifiP2pDevice.CONNECTED -> "Connected via Wi-Fi Direct"
        WifiP2pDevice.INVITED -> "Invitation pending"
        WifiP2pDevice.AVAILABLE -> "Wi-Fi Direct Available"
        WifiP2pDevice.FAILED -> "Connection failed"
        else -> "Unavailable"
    }

    private fun reasonToText(reason: Int): String = when (reason) {
        WifiP2pManager.P2P_UNSUPPORTED -> "Unsupported"
        WifiP2pManager.BUSY -> "Framework busy"
        else -> "Error $reason"
    }
}
