package com.example.connectivity

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.example.model.DeviceType
import com.example.transfer.TransferProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException

data class DirectIpNetworkState(
    val localIp: String? = null,
    val interfaceLabel: String = "Disconnected",
    val isLanConnected: Boolean = false,
    val ipChangedNotice: String? = null,
    val lastUpdatedMillis: Long = System.currentTimeMillis()
)

/**
 * Isolated optional Direct Local IP Transfer helper module.
 *
 * Responsibilities:
 * - Strictly validates IPv4 LAN targets (RFC 1918 private local networks only; blocks public IPs).
 * - Validates ports (1024..65535) and pairing codes (never trusts IP alone).
 * - Detects active Wi-Fi / Ethernet interface changes and refreshes dynamic IPv4 addresses.
 * - Probes a Direct IP receiver endpoint via the existing JAAS SHARE ServerChallenge header.
 * - Classifies network/socket failures into clear user-facing messages with retry guidance.
 *
 * Does NOT create a duplicate TCP server or a second transfer engine — all transfers reuse
 * [com.example.transfer.SocketTransferEngine].
 */
class DirectIpTransferManager(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val _networkState = MutableStateFlow(readCurrentNetworkState(previousIp = null))
    val networkState: StateFlow<DirectIpNetworkState> = _networkState.asStateFlow()

    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    sealed class ValidationResult {
        data class Valid(
            val ipAddress: String,
            val port: Int,
            val pin: String,
            val subnetWarning: String? = null
        ) : ValidationResult()

        data class Error(val error: DirectIpError, val message: String) : ValidationResult()
    }

    enum class DirectIpError {
        INVALID_IP,
        PUBLIC_IP_BLOCKED,
        INVALID_PORT,
        INVALID_PIN,
        WIFI_DISCONNECTED,
        WRONG_NETWORK,
        RECEIVER_UNAVAILABLE,
        CONNECTION_TIMEOUT,
        DEVICE_UNREACHABLE,
        NOT_JAAS_ENDPOINT,
        UNKNOWN
    }

    sealed class ProbeResult {
        data class Reachable(
            val ipAddress: String,
            val port: Int,
            val receiverName: String,
            val receiverDeviceType: DeviceType,
            val encryptionEnabled: Boolean
        ) : ProbeResult()

        data class Failed(
            val error: DirectIpError,
            val message: String
        ) : ProbeResult()
    }

    init {
        registerNetworkCallback()
    }

    fun refreshNetworkState(): DirectIpNetworkState {
        val current = _networkState.value
        val updated = readCurrentNetworkState(previousIp = current.localIp)
        _networkState.value = updated
        return updated
    }

    fun clearIpChangedNotice() {
        _networkState.value = _networkState.value.copy(ipChangedNotice = null)
    }

    private fun registerNetworkCallback() {
        val cm = connectivityManager ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scope.launch {
                    delay(350L)
                    refreshNetworkState()
                }
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                refreshNetworkState()
            }

            override fun onLost(network: Network) {
                scope.launch {
                    delay(200L)
                    refreshNetworkState()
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

    private fun readCurrentNetworkState(previousIp: String?): DirectIpNetworkState {
        val all = NetworkUtils.getLocalIpv4Addresses()
        val preferred = all.firstOrNull()
        val newIp = preferred?.ipAddress
        val ifaceLabel = when {
            preferred == null -> "Disconnected"
            preferred.interfaceName.startsWith("wlan") -> "Wi-Fi (${preferred.interfaceName})"
            preferred.interfaceName.startsWith("eth") -> "Ethernet (${preferred.interfaceName})"
            preferred.interfaceName.startsWith("p2p") -> "Wi-Fi Direct (${preferred.interfaceName})"
            preferred.interfaceName.startsWith("ap") || preferred.interfaceName.startsWith("swlan") ->
                "Hotspot (${preferred.interfaceName})"
            else -> preferred.interfaceName.uppercase()
        }
        val changedNotice = when {
            !previousIp.isNullOrBlank() && newIp != null && previousIp != newIp ->
                "IP address changed from $previousIp to $newIp"
            !previousIp.isNullOrBlank() && newIp == null ->
                "Wi-Fi disconnected. Reconnect to resume Direct IP receiving."
            else -> null
        }
        return DirectIpNetworkState(
            localIp = newIp,
            interfaceLabel = ifaceLabel,
            isLanConnected = newIp != null,
            ipChangedNotice = changedNotice,
            lastUpdatedMillis = System.currentTimeMillis()
        )
    }

    fun shutdown() {
        networkCallback?.let { cb ->
            runCatching { connectivityManager?.unregisterNetworkCallback(cb) }
        }
        networkCallback = null
        scope.cancel()
    }

    companion object {
        const val MIN_DIRECT_PORT = 1024
        const val MAX_DIRECT_PORT = 65535
        const val PROBE_TIMEOUT_MS = 4000

        /**
         * Validates a Direct IP connection request strictly against private local IPv4 rules.
         * Never trusts an IP address alone: requires a valid pairing code of at least 4 digits.
         */
        fun validateTarget(
            ipRaw: String,
            portRaw: String,
            pinRaw: String,
            localIp: String?,
            requireLanConnected: Boolean = true,
            allowLoopback: Boolean = false
        ): ValidationResult {
            val cleanIp = ipRaw.trim()
            if (cleanIp.isEmpty()) {
                return ValidationResult.Error(
                    DirectIpError.INVALID_IP,
                    "Enter the receiver's local IP address."
                )
            }
            val octets = parseIpv4Octets(cleanIp)
                ?: return ValidationResult.Error(
                    DirectIpError.INVALID_IP,
                    "Enter a valid IPv4 address (four numbers between 0 and 255)."
                )

            if (!isAllowedPrivateOrLocalOctets(octets, allowLoopback = allowLoopback)) {
                return ValidationResult.Error(
                    DirectIpError.PUBLIC_IP_BLOCKED,
                    "Direct IP Transfer only allows private local Wi-Fi addresses (public internet IPs are blocked)."
                )
            }

            val cleanPort = portRaw.trim()
            val port = cleanPort.toIntOrNull()
            if (port == null || port !in MIN_DIRECT_PORT..MAX_DIRECT_PORT) {
                return ValidationResult.Error(
                    DirectIpError.INVALID_PORT,
                    "Enter a valid receiving port between $MIN_DIRECT_PORT and $MAX_DIRECT_PORT."
                )
            }

            val cleanPin = pinRaw.trim()
            if (cleanPin.length < 4 || !cleanPin.all { it.isDigit() }) {
                return ValidationResult.Error(
                    DirectIpError.INVALID_PIN,
                    "Enter the receiver's pairing code (4–6 digits) to authenticate securely."
                )
            }

            if (requireLanConnected && localIp.isNullOrBlank()) {
                return ValidationResult.Error(
                    DirectIpError.WIFI_DISCONNECTED,
                    "Wi-Fi is disconnected. Connect both devices to the same local Wi-Fi network first."
                )
            }

            val subnetWarning = if (!localIp.isNullOrBlank() && !isSameLikelyLanSubnet(localIp, cleanIp)) {
                "Warning: $cleanIp looks like a different network from this device ($localIp). Verify both devices share the same Wi-Fi router."
            } else {
                null
            }

            return ValidationResult.Valid(
                ipAddress = cleanIp,
                port = port,
                pin = cleanPin,
                subnetWarning = subnetWarning
            )
        }

        /**
         * Validates only IP + port (used by the optional "Test Connection" reachability probe).
         */
        fun validateAddressAndPort(
            ipRaw: String,
            portRaw: String,
            localIp: String?,
            requireLanConnected: Boolean = true,
            allowLoopback: Boolean = false
        ): ValidationResult {
            val cleanIp = ipRaw.trim()
            if (cleanIp.isEmpty()) {
                return ValidationResult.Error(
                    DirectIpError.INVALID_IP,
                    "Enter the receiver's local IP address."
                )
            }
            val octets = parseIpv4Octets(cleanIp)
                ?: return ValidationResult.Error(
                    DirectIpError.INVALID_IP,
                    "Enter a valid IPv4 address (four numbers between 0 and 255)."
                )
            if (!isAllowedPrivateOrLocalOctets(octets, allowLoopback = allowLoopback)) {
                return ValidationResult.Error(
                    DirectIpError.PUBLIC_IP_BLOCKED,
                    "Direct IP Transfer only allows private local Wi-Fi addresses (public internet IPs are blocked)."
                )
            }
            val port = portRaw.trim().toIntOrNull()
            if (port == null || port !in MIN_DIRECT_PORT..MAX_DIRECT_PORT) {
                return ValidationResult.Error(
                    DirectIpError.INVALID_PORT,
                    "Enter a valid receiving port between $MIN_DIRECT_PORT and $MAX_DIRECT_PORT."
                )
            }
            if (requireLanConnected && localIp.isNullOrBlank()) {
                return ValidationResult.Error(
                    DirectIpError.WIFI_DISCONNECTED,
                    "Wi-Fi is disconnected. Connect to your local Wi-Fi network first."
                )
            }
            val subnetWarning = if (!localIp.isNullOrBlank() && !isSameLikelyLanSubnet(localIp, cleanIp)) {
                "Warning: $cleanIp appears to be on a different subnet than this device ($localIp)."
            } else {
                null
            }
            return ValidationResult.Valid(ipAddress = cleanIp, port = port, pin = "", subnetWarning = subnetWarning)
        }

        /**
         * Verifies that an incoming TCP client originates from a local network address (RFC 1918,
         * link-local, or loopback for local diagnostics/tests) rather than the public internet.
         */
        fun isAllowedLocalClientAddress(remoteAddress: String): Boolean {
            val cleaned = remoteAddress.trim()
                .removePrefix("/")
                .substringBefore("%")
                .removePrefix("::ffff:")
                .removePrefix("::FFFF:")
            if (cleaned.isEmpty()) return false
            if (cleaned == "::1" || cleaned.equals("localhost", ignoreCase = true)) return true
            if (cleaned.lowercase().startsWith("fe80:") ||
                cleaned.lowercase().startsWith("fc") ||
                cleaned.lowercase().startsWith("fd")
            ) {
                return true
            }
            val octets = parseIpv4Octets(cleaned) ?: return false
            return isAllowedPrivateOrLocalOctets(octets, allowLoopback = true)
        }

        fun isPrivateLocalIpv4(ip: String, allowLoopback: Boolean = false): Boolean {
            val octets = parseIpv4Octets(ip.trim()) ?: return false
            return isAllowedPrivateOrLocalOctets(octets, allowLoopback = allowLoopback)
        }

        fun isSameLikelyLanSubnet(localIp: String, targetIp: String): Boolean {
            val a = parseIpv4Octets(localIp.trim()) ?: return true
            val b = parseIpv4Octets(targetIp.trim()) ?: return true
            // Loopback test convenience
            if (a[0] == 127 && b[0] == 127) return true
            return when {
                a[0] == 192 && a[1] == 168 && b[0] == 192 && b[1] == 168 -> a[2] == b[2]
                a[0] == 10 && b[0] == 10 -> true
                a[0] == 172 && a[1] in 16..31 && b[0] == 172 && b[1] in 16..31 -> a[1] == b[1]
                else -> false
            }
        }

        /**
         * Performs a lightweight TCP reachability and protocol check against a Direct IP receiver.
         * Reads the existing JAAS SHARE ServerChallenge header to confirm the endpoint is authentic.
         */
        fun probeReceiver(
            ipAddress: String,
            port: Int,
            timeoutMs: Int = PROBE_TIMEOUT_MS,
            allowLoopback: Boolean = false
        ): ProbeResult {
            val octets = parseIpv4Octets(ipAddress.trim())
                ?: return ProbeResult.Failed(
                    DirectIpError.INVALID_IP,
                    "Enter a valid IPv4 address."
                )
            if (!isAllowedPrivateOrLocalOctets(octets, allowLoopback = allowLoopback)) {
                return ProbeResult.Failed(
                    DirectIpError.PUBLIC_IP_BLOCKED,
                    "Only private local Wi-Fi addresses are permitted."
                )
            }
            if (port !in MIN_DIRECT_PORT..MAX_DIRECT_PORT) {
                return ProbeResult.Failed(
                    DirectIpError.INVALID_PORT,
                    "Port must be between $MIN_DIRECT_PORT and $MAX_DIRECT_PORT."
                )
            }

            return try {
                Socket().use { socket ->
                    socket.tcpNoDelay = true
                    socket.soTimeout = timeoutMs
                    socket.connect(InetSocketAddress(ipAddress.trim(), port), timeoutMs)
                    val dataIn = DataInputStream(BufferedInputStream(socket.getInputStream(), 4096))
                    val challenge = TransferProtocol.readServerChallenge(dataIn)
                    ProbeResult.Reachable(
                        ipAddress = ipAddress.trim(),
                        port = port,
                        receiverName = challenge.receiverName.ifBlank { "JAAS Receiver" },
                        receiverDeviceType = challenge.receiverDeviceType,
                        encryptionEnabled = challenge.encryptEnabled
                    )
                }
            } catch (e: Exception) {
                val (err, msg) = classifyConnectionError(e, ipAddress.trim(), port)
                ProbeResult.Failed(err, msg)
            }
        }

        /**
         * Converts low-level TCP/protocol exceptions into clear, actionable Direct IP messages.
         */
        fun classifyConnectionError(
            error: Throwable,
            targetIp: String,
            targetPort: Int
        ): Pair<DirectIpError, String> {
            val rawMsg = error.message.orEmpty()
            return when {
                error is SocketTimeoutException ->
                    DirectIpError.CONNECTION_TIMEOUT to
                        "Connection timed out reaching $targetIp:$targetPort. Check that both devices are on the same Wi-Fi and Receive Files is open on the TV."
                error is ConnectException ->
                    DirectIpError.RECEIVER_UNAVAILABLE to
                        "Receiver server is unavailable at $targetIp:$targetPort. Verify the IP address, port, and that Receive Files is enabled."
                error is NoRouteToHostException ->
                    DirectIpError.WRONG_NETWORK to
                        "Cannot reach $targetIp on this network. Make sure both devices are connected to the same Wi-Fi router (not mobile data or guest Wi-Fi)."
                error is UnknownHostException ->
                    DirectIpError.INVALID_IP to
                        "Invalid or unreachable IP address: $targetIp."
                rawMsg.contains("Not a valid JAAS SHARE endpoint", ignoreCase = true) ||
                    rawMsg.contains("Unsupported protocol", ignoreCase = true) ->
                    DirectIpError.NOT_JAAS_ENDPOINT to
                        "Device at $targetIp:$targetPort is not a compatible JAAS SHARE receiver."
                rawMsg.contains("busy", ignoreCase = true) ->
                    DirectIpError.RECEIVER_UNAVAILABLE to
                        "Receiver is currently busy with another transfer. Please try again in a moment."
                rawMsg.contains("ENETUNREACH", ignoreCase = true) ||
                    rawMsg.contains("network is unreachable", ignoreCase = true) ->
                    DirectIpError.WIFI_DISCONNECTED to
                        "Wi-Fi network is unreachable. Reconnect to your local Wi-Fi and try again."
                rawMsg.contains("ECONNREFUSED", ignoreCase = true) ->
                    DirectIpError.RECEIVER_UNAVAILABLE to
                        "Connection refused by $targetIp:$targetPort. Confirm Receive Files is active on the receiver."
                else ->
                    DirectIpError.DEVICE_UNREACHABLE to
                        (rawMsg.takeIf { it.isNotBlank() }
                            ?: "Unable to connect to $targetIp:$targetPort. Check Wi-Fi and try again.")
            }
        }

        private fun parseIpv4Octets(ip: String): IntArray? {
            if (ip.isEmpty() || ip.length > 15) return null
            val parts = ip.split(".")
            if (parts.size != 4) return null
            val result = IntArray(4)
            for (i in 0 until 4) {
                val part = parts[i]
                if (part.isEmpty() || part.length > 3 || !part.all { it.isDigit() }) return null
                // Disallow ambiguous leading zeros like "01" (except literal "0")
                if (part.length > 1 && part.startsWith("0")) return null
                val value = part.toIntOrNull() ?: return null
                if (value !in 0..255) return null
                result[i] = value
            }
            return result
        }

        private fun isAllowedPrivateOrLocalOctets(octets: IntArray, allowLoopback: Boolean): Boolean {
            val a = octets[0]
            val b = octets[1]
            // Reject unspecified, multicast, broadcast
            if (a == 0 || a == 255 || a in 224..239) return false
            // Loopback allowed only when explicitly requested (local tests/diagnostics)
            if (a == 127) return allowLoopback
            // RFC 1918 private LAN ranges + link-local (169.254.0.0/16)
            return when {
                a == 10 -> true
                a == 172 && b in 16..31 -> true
                a == 192 && b == 168 -> true
                a == 169 && b == 254 -> true
                else -> false
            }
        }
    }
}
