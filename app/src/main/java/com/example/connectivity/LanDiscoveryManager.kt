package com.example.connectivity

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import com.example.model.ConnectionMethod
import com.example.model.DeviceType
import com.example.model.DiscoveredDevice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Dual-engine local LAN discovery (no internet required):
 * 1. Android NSD (mDNS `_jaasshare._tcp.`)
 * 2. UDP local subnet beacon & probe on port 54822 (reliable across hotspots & Android TV routers)
 * 3. ConnectivityManager network state monitoring + TCP reachability verification
 */
class LanDiscoveryManager(private val context: Context) {

    companion object {
        const val NSD_SERVICE_TYPE = "_jaasshare._tcp."
        const val UDP_DISCOVERY_PORT = 54822
        private const val BEACON_PREFIX = "JAAS_BEACON_V1"
        private const val PROBE_PAYLOAD = "JAAS_PROBE_V1"

        fun computeIdentityFingerprint(deviceName: String, deviceType: DeviceType): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("JAAS_ID:${deviceName.trim().lowercase()}:${deviceType.name}".toByteArray(StandardCharsets.UTF_8))
            return digest.take(6).joinToString("") { "%02x".format(it) }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val _discoveredDevices = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
    val discoveredDevices: StateFlow<List<DiscoveredDevice>> = _discoveredDevices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _isWifiAvailable = MutableStateFlow(true)
    val isWifiAvailable: StateFlow<Boolean> = _isWifiAvailable.asStateFlow()

    private val deviceMap = LinkedHashMap<String, DiscoveredDevice>()
    private var multicastLock: WifiManager.MulticastLock? = null

    private var nsdRegistrationListener: NsdManager.RegistrationListener? = null
    private var nsdDiscoveryListener: NsdManager.DiscoveryListener? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private var udpListenerJob: Job? = null
    private var udpBeaconJob: Job? = null
    private var udpProbeJob: Job? = null
    private var udpSocket: DatagramSocket? = null

    private var advertisedName: String = "JAAS Device"
    private var advertisedType: DeviceType = DeviceType.MOBILE
    private var advertisedPort: Int = 54821
    private var isAdvertising = false
    private var discoveryDesired = false

    init {
        registerNetworkCallback()
    }

    private fun registerNetworkCallback() {
        val cm = connectivityManager ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                _isWifiAvailable.value = true
                if (discoveryDesired) {
                    scope.launch {
                        delay(400L)
                        restartActiveDiscoveryOnNetworkChange()
                    }
                }
                if (isAdvertising) {
                    scope.launch {
                        delay(400L)
                        sendBeaconBroadcast()
                    }
                }
            }

            override fun onLost(network: Network) {
                val hasActiveLan = NetworkUtils.getBestLocalIp() != null
                _isWifiAvailable.value = hasActiveLan
                if (!hasActiveLan) {
                    markAllDevicesOffline()
                }
            }
        }
        networkCallback = callback
        runCatching {
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                .build()
            cm.registerNetworkCallback(request, callback)
        }
    }

    private fun restartActiveDiscoveryOnNetworkChange() {
        if (!discoveryDesired) return
        nsdDiscoveryListener?.let { listener ->
            runCatching { nsdManager?.stopServiceDiscovery(listener) }
        }
        nsdDiscoveryListener = null
        startNsdDiscoveryInternal()
        triggerImmediateProbe()
    }

    fun startAdvertising(deviceName: String, deviceType: DeviceType, tcpPort: Int) {
        stopAdvertising()
        advertisedName = deviceName.replace("|", " ").trim().ifBlank { "JAAS Device" }
        advertisedType = deviceType
        advertisedPort = tcpPort
        isAdvertising = true
        val identity = computeIdentityFingerprint(advertisedName, advertisedType)

        // 1. Register NSD service
        val serviceInfo = NsdServiceInfo().apply {
            serviceName = "JAAS_${advertisedName.take(20)}"
            serviceType = NSD_SERVICE_TYPE
            port = tcpPort
            setAttribute("name", advertisedName)
            setAttribute("type", deviceType.name)
            setAttribute("id", identity)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
        }
        nsdRegistrationListener = listener
        runCatching {
            nsdManager?.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
        }

        // 2. Ensure UDP listener is up & broadcast periodic local beacons
        ensureUdpListenerRunning()
        udpBeaconJob = scope.launch {
            while (isActive && isAdvertising) {
                sendBeaconBroadcast()
                delay(2800L)
            }
        }
    }

    fun stopAdvertising() {
        isAdvertising = false
        udpBeaconJob?.cancel()
        udpBeaconJob = null
        nsdRegistrationListener?.let { listener ->
            runCatching { nsdManager?.unregisterService(listener) }
        }
        nsdRegistrationListener = null
    }

    fun startDiscovery() {
        discoveryDesired = true
        if (_isScanning.value) {
            triggerImmediateProbe()
            return
        }
        _isScanning.value = true
        acquireMulticastLock()
        ensureUdpListenerRunning()

        // 1. Start NSD discovery
        startNsdDiscoveryInternal()

        // 2. Active UDP subnet probe loop + stale peer pruning
        udpProbeJob?.cancel()
        udpProbeJob = scope.launch {
            while (isActive && discoveryDesired) {
                sendProbeBroadcast()
                pruneStalePeers()
                delay(3500L)
            }
        }
    }

    private fun startNsdDiscoveryInternal() {
        if (nsdDiscoveryListener != null) return
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) = Unit
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (serviceInfo.serviceType.contains("jaasshare", ignoreCase = true)) {
                    resolveNsdService(serviceInfo)
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                val lostName = serviceInfo.serviceName.removePrefix("JAAS_").trim()
                if (lostName.isNotEmpty()) {
                    markDeviceOfflineByName(lostName)
                }
            }

            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                nsdDiscoveryListener = null
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                nsdDiscoveryListener = null
            }
        }
        nsdDiscoveryListener = listener
        runCatching {
            nsdManager?.discoverServices(NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure {
            nsdDiscoveryListener = null
        }
    }

    fun triggerImmediateProbe() {
        scope.launch {
            sendProbeBroadcast()
            pruneStalePeers()
        }
    }

    fun stopDiscovery() {
        discoveryDesired = false
        _isScanning.value = false
        udpProbeJob?.cancel()
        udpProbeJob = null
        nsdDiscoveryListener?.let { listener ->
            runCatching { nsdManager?.stopServiceDiscovery(listener) }
        }
        nsdDiscoveryListener = null
        if (!isAdvertising) {
            stopUdpListener()
        }
        releaseMulticastLock()
    }

    fun shutdown() {
        stopAdvertising()
        stopDiscovery()
        stopUdpListener()
        networkCallback?.let { cb ->
            runCatching { connectivityManager?.unregisterNetworkCallback(cb) }
        }
        networkCallback = null
    }

    /**
     * Verifies actual TCP socket reachability to a discovered peer before initiating a transfer,
     * ensuring we never assume connectivity solely from a cached device name.
     */
    fun verifyTcpReachability(ipAddress: String, port: Int, timeoutMs: Int = 1800): Boolean {
        if (ipAddress.isBlank() || port !in 1..65535) return false
        return runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(ipAddress, port), timeoutMs)
                true
            }
        }.getOrDefault(false)
    }

    @Suppress("DEPRECATION")
    private fun resolveNsdService(serviceInfo: NsdServiceInfo) {
        val resolveListener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = Unit
            override fun onServiceResolved(info: NsdServiceInfo) {
                val hostIp = info.host?.hostAddress ?: return
                if (isSelfIp(hostIp)) return
                val rawName = info.attributes["name"]?.let { String(it, StandardCharsets.UTF_8) }
                    ?: info.serviceName.removePrefix("JAAS_")
                val rawType = info.attributes["type"]?.let { String(it, StandardCharsets.UTF_8) }.orEmpty()
                val deviceType = runCatching { DeviceType.valueOf(rawType) }.getOrDefault(DeviceType.MOBILE)
                val fingerprint = info.attributes["id"]?.let { String(it, StandardCharsets.UTF_8) }
                    ?.takeIf { it.isNotBlank() }
                    ?: computeIdentityFingerprint(rawName, deviceType)
                upsertDevice(
                    DiscoveredDevice(
                        id = "lan_$hostIp",
                        name = rawName,
                        deviceType = deviceType,
                        connectionMethod = ConnectionMethod.SAME_WIFI,
                        ipAddress = hostIp,
                        port = info.port.takeIf { it > 0 } ?: 54821,
                        statusText = "Ready on Same Wi-Fi",
                        isOnline = true,
                        identityFingerprint = fingerprint
                    )
                )
            }
        }
        runCatching { nsdManager?.resolveService(serviceInfo, resolveListener) }
    }

    private fun ensureUdpListenerRunning() {
        if (udpListenerJob?.isActive == true) return
        udpListenerJob = scope.launch {
            val socket = runCatching {
                DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(UDP_DISCOVERY_PORT))
                }
            }.getOrNull() ?: return@launch

            udpSocket = socket
            val buffer = ByteArray(1024)
            try {
                while (isActive && !socket.isClosed) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        socket.receive(packet)
                    } catch (_: Exception) {
                        if (socket.isClosed) break
                        continue
                    }
                    val senderIp = packet.address?.hostAddress ?: continue
                    if (isSelfIp(senderIp)) continue
                    val payload = String(packet.data, 0, packet.length, StandardCharsets.UTF_8).trim()

                    when {
                        payload == PROBE_PAYLOAD && isAdvertising -> {
                            sendBeaconToAddress(packet.address)
                        }
                        payload.startsWith("$BEACON_PREFIX|") -> {
                            parseBeacon(payload, senderIp)?.let { upsertDevice(it) }
                        }
                    }
                }
            } finally {
                runCatching { socket.close() }
                if (udpSocket === socket) udpSocket = null
            }
        }
    }

    private fun stopUdpListener() {
        udpListenerJob?.cancel()
        udpListenerJob = null
        runCatching { udpSocket?.close() }
        udpSocket = null
    }

    private fun sendProbeBroadcast() {
        val bytes = PROBE_PAYLOAD.toByteArray(StandardCharsets.UTF_8)
        runCatching {
            DatagramSocket().use { sock ->
                sock.broadcast = true
                NetworkUtils.getBroadcastTargets().forEach { addr ->
                    runCatching {
                        sock.send(DatagramPacket(bytes, bytes.size, addr, UDP_DISCOVERY_PORT))
                    }
                }
            }
        }
    }

    private fun sendBeaconBroadcast() {
        val fingerprint = computeIdentityFingerprint(advertisedName, advertisedType)
        val msg = "$BEACON_PREFIX|$advertisedName|${advertisedType.name}|$advertisedPort|$fingerprint"
        val bytes = msg.toByteArray(StandardCharsets.UTF_8)
        runCatching {
            DatagramSocket().use { sock ->
                sock.broadcast = true
                NetworkUtils.getBroadcastTargets().forEach { addr ->
                    runCatching {
                        sock.send(DatagramPacket(bytes, bytes.size, addr, UDP_DISCOVERY_PORT))
                    }
                }
            }
        }
    }

    private fun sendBeaconToAddress(target: java.net.InetAddress) {
        val fingerprint = computeIdentityFingerprint(advertisedName, advertisedType)
        val msg = "$BEACON_PREFIX|$advertisedName|${advertisedType.name}|$advertisedPort|$fingerprint"
        val bytes = msg.toByteArray(StandardCharsets.UTF_8)
        runCatching {
            DatagramSocket().use { sock ->
                sock.send(DatagramPacket(bytes, bytes.size, target, UDP_DISCOVERY_PORT))
            }
        }
    }

    private fun parseBeacon(payload: String, senderIp: String): DiscoveredDevice? {
        val parts = payload.split("|")
        if (parts.size < 4) return null
        val name = parts[1].ifBlank { "JAAS Device" }
        val type = runCatching { DeviceType.valueOf(parts[2]) }.getOrDefault(DeviceType.MOBILE)
        val port = parts[3].toIntOrNull()?.coerceIn(1024, 65535) ?: 54821
        val fingerprint = parts.getOrNull(4)?.takeIf { it.isNotBlank() }
            ?: computeIdentityFingerprint(name, type)
        val isHotspotSubnet = senderIp.startsWith("192.168.43.") || senderIp.startsWith("192.168.49.")
        return DiscoveredDevice(
            id = "lan_$senderIp",
            name = name,
            deviceType = type,
            connectionMethod = if (isHotspotSubnet) ConnectionMethod.MOBILE_HOTSPOT else ConnectionMethod.SAME_WIFI,
            ipAddress = senderIp,
            port = port,
            lastSeenMillis = System.currentTimeMillis(),
            statusText = if (isHotspotSubnet) "Direct Hotspot Peer" else "Ready on Same Wi-Fi",
            isOnline = true,
            identityFingerprint = fingerprint
        )
    }

    private fun isSelfIp(ip: String): Boolean {
        return NetworkUtils.getLocalIpv4Addresses().any { it.ipAddress == ip }
    }

    @Synchronized
    private fun upsertDevice(device: DiscoveredDevice) {
        deviceMap[device.id] = device.copy(lastSeenMillis = System.currentTimeMillis(), isOnline = true)
        _discoveredDevices.value = deviceMap.values.sortedByDescending { it.lastSeenMillis }
    }

    @Synchronized
    private fun markDeviceOfflineByName(serviceName: String) {
        var changed = false
        deviceMap.entries.forEach { entry ->
            if (entry.value.name.startsWith(serviceName, ignoreCase = true) && entry.value.isOnline) {
                deviceMap[entry.key] = entry.value.copy(isOnline = false, statusText = "Offline")
                changed = true
            }
        }
        if (changed) {
            _discoveredDevices.value = deviceMap.values.sortedByDescending { it.lastSeenMillis }
        }
    }

    @Synchronized
    private fun markAllDevicesOffline() {
        if (deviceMap.isEmpty()) return
        deviceMap.keys.toList().forEach { key ->
            val current = deviceMap[key] ?: return@forEach
            deviceMap[key] = current.copy(isOnline = false, statusText = "Offline")
        }
        _discoveredDevices.value = deviceMap.values.sortedByDescending { it.lastSeenMillis }
    }

    @Synchronized
    private fun pruneStalePeers() {
        val now = System.currentTimeMillis()
        val offlineThreshold = now - 12_000L
        val removeThreshold = now - 28_000L
        var changed = false

        val iterator = deviceMap.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val seen = entry.value.lastSeenMillis
            when {
                seen < removeThreshold -> {
                    iterator.remove()
                    changed = true
                }
                seen < offlineThreshold && entry.value.isOnline -> {
                    entry.setValue(entry.value.copy(isOnline = false, statusText = "Offline"))
                    changed = true
                }
            }
        }
        if (changed) {
            _discoveredDevices.value = deviceMap.values.sortedByDescending { it.lastSeenMillis }
        }
    }

    private fun acquireMulticastLock() {
        if (multicastLock?.isHeld == true) return
        runCatching {
            multicastLock = wifiManager?.createMulticastLock("JaasShareMulticast")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseMulticastLock() {
        runCatching {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        }
        multicastLock = null
    }
}
