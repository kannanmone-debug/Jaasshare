package com.example.model

import android.net.Uri

enum class ConnectionMethod(val displayName: String, val shortLabel: String) {
    SAME_WIFI("Same Wi-Fi", "Wi-Fi"),
    WIFI_DIRECT("Wi-Fi Direct", "Direct"),
    MOBILE_HOTSPOT("Mobile Hotspot", "Hotspot"),
    BLUETOOTH("Bluetooth Fallback", "Bluetooth"),
    NFC_TAP("NFC Tap-to-Share", "NFC"),
    DIRECT_IP("Direct IP / Wi-Fi LAN", "Direct IP")
}

enum class DeviceType(val label: String) {
    MOBILE("Phone"),
    TABLET("Tablet"),
    TV("Android TV")
}

enum class VisibilityMode(val displayName: String, val description: String) {
    EVERYONE_NEARBY("Everyone Nearby", "Nearby devices can see you and request to share"),
    TRUSTED_DEVICES("Trusted Devices", "Only devices you previously trusted can request to share"),
    HIDDEN("Hidden", "Hidden from nearby scans; pair using QR code or NFC")
}

enum class TransferDirection {
    SENT,
    RECEIVED
}

enum class TransferStatus {
    IDLE,
    CONNECTING,
    AWAITING_APPROVAL,
    TRANSFERRING,
    PAUSED,
    VERIFYING,
    COMPLETED,
    REJECTED,
    CANCELLED,
    FAILED
}

data class DeviceCapabilities(
    val isAndroidTv: Boolean,
    val isTablet: Boolean = false,
    val hasWifi: Boolean,
    val isWifiEnabled: Boolean,
    val hasWifiDirect: Boolean,
    val supportsLocalOnlyHotspot: Boolean,
    val hasBluetooth: Boolean,
    val isBluetoothEnabled: Boolean,
    val hasCamera: Boolean,
    val hasNfc: Boolean = false,
    val isNfcEnabled: Boolean = false,
    val hasNfcHce: Boolean = false
) {
    fun supportedMethods(): List<ConnectionMethod> = buildList {
        if (hasWifi) add(ConnectionMethod.SAME_WIFI)
        if (hasWifiDirect) add(ConnectionMethod.WIFI_DIRECT)
        if (hasWifi && supportsLocalOnlyHotspot && !isAndroidTv) add(ConnectionMethod.MOBILE_HOTSPOT)
        if (hasBluetooth) add(ConnectionMethod.BLUETOOTH)
        if (hasWifi) add(ConnectionMethod.DIRECT_IP)
    }

    val currentDeviceType: DeviceType
        get() = when {
            isAndroidTv -> DeviceType.TV
            isTablet -> DeviceType.TABLET
            else -> DeviceType.MOBILE
        }
}

data class DiscoveredDevice(
    val id: String,
    val name: String,
    val deviceType: DeviceType,
    val connectionMethod: ConnectionMethod,
    val ipAddress: String? = null,
    val port: Int = 54821,
    val wifiDirectAddress: String? = null,
    val bluetoothAddress: String? = null,
    val lastSeenMillis: Long = System.currentTimeMillis(),
    val statusText: String = "Available",
    val isTrusted: Boolean = false,
    val isOnline: Boolean = true,
    val identityFingerprint: String = ""
)

data class SelectedFileItem(
    val id: String,
    val uri: Uri,
    val name: String,
    val sizeBytes: Long,
    val mimeType: String,
    val relativePath: String = ""
)

data class PairingPayload(
    val ipAddress: String,
    val port: Int,
    val pin: String,
    val deviceName: String,
    val deviceType: DeviceType,
    val connectionMethod: ConnectionMethod,
    val bluetoothAddress: String? = null,
    val hotspotSsid: String? = null,
    val hotspotPassphrase: String? = null
) {
    fun toUriString(): String {
        val builder = Uri.Builder()
            .scheme("jaasshare")
            .authority("v1")
            .appendQueryParameter("ip", ipAddress)
            .appendQueryParameter("port", port.toString())
            .appendQueryParameter("pin", pin)
            .appendQueryParameter("name", deviceName)
            .appendQueryParameter("type", deviceType.name)
            .appendQueryParameter("mode", connectionMethod.name)
        if (!bluetoothAddress.isNullOrBlank()) {
            builder.appendQueryParameter("bt", bluetoothAddress)
        }
        if (!hotspotSsid.isNullOrBlank()) {
            builder.appendQueryParameter("ssid", hotspotSsid)
        }
        if (!hotspotPassphrase.isNullOrBlank()) {
            builder.appendQueryParameter("pass", hotspotPassphrase)
        }
        return builder.build().toString()
    }

    companion object {
        fun parse(raw: String): PairingPayload? {
            val trimmed = raw.trim()
            val uri = runCatching { Uri.parse(trimmed) }.getOrNull() ?: return null
            if (uri.scheme != "jaasshare") return null
            val ip = uri.getQueryParameter("ip").orEmpty()
            val port = uri.getQueryParameter("port")?.toIntOrNull() ?: 54821
            val pin = uri.getQueryParameter("pin").orEmpty()
            val name = uri.getQueryParameter("name")?.takeIf { it.isNotBlank() } ?: "JAAS Device"
            val type = runCatching {
                DeviceType.valueOf(uri.getQueryParameter("type").orEmpty())
            }.getOrDefault(DeviceType.MOBILE)
            val mode = runCatching {
                ConnectionMethod.valueOf(uri.getQueryParameter("mode").orEmpty())
            }.getOrDefault(ConnectionMethod.SAME_WIFI)
            val bt = uri.getQueryParameter("bt")?.takeIf { it.isNotBlank() }
            if (ip.isBlank() && bt.isNullOrBlank()) return null
            if (pin.length < 4) return null
            return PairingPayload(
                ipAddress = ip,
                port = port,
                pin = pin,
                deviceName = name,
                deviceType = type,
                connectionMethod = mode,
                bluetoothAddress = bt,
                hotspotSsid = uri.getQueryParameter("ssid"),
                hotspotPassphrase = uri.getQueryParameter("pass")
            )
        }
    }
}

data class FileOfferItem(
    val index: Int,
    val name: String,
    val sizeBytes: Long,
    val mimeType: String,
    val relativePath: String = ""
)

data class IncomingTransferRequest(
    val requestId: String,
    val senderName: String,
    val senderDeviceType: DeviceType,
    val senderAddress: String,
    val connectionMethod: ConnectionMethod,
    val encrypted: Boolean,
    val files: List<FileOfferItem>,
    val isTrustedSender: Boolean = false
) {
    val totalBytes: Long get() = files.sumOf { it.sizeBytes }
}

data class FileTransferProgressItem(
    val index: Int,
    val fileName: String,
    val mimeType: String,
    val totalBytes: Long,
    val transferredBytes: Long,
    val status: TransferStatus,
    val sha256Verified: Boolean = false,
    val sha256Hex: String = "",
    val savedUri: String? = null,
    val errorMessage: String? = null,
    val relativePath: String = "",
    val resumedFromBytes: Long = 0L,
    val activeDurationMillis: Long = 0L,
    val averageSpeedBytesPerSec: Long = 0L
)

data class TransferSessionState(
    val sessionId: String = "",
    val direction: TransferDirection = TransferDirection.SENT,
    val status: TransferStatus = TransferStatus.IDLE,
    val peerName: String = "",
    val peerDeviceType: DeviceType = DeviceType.MOBILE,
    val connectionMethod: ConnectionMethod = ConnectionMethod.SAME_WIFI,
    val encrypted: Boolean = true,
    val files: List<FileTransferProgressItem> = emptyList(),
    val currentFileIndex: Int = 0,
    val totalBytes: Long = 0L,
    val transferredBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val averageSpeedBytesPerSec: Long = 0L,
    val peakSpeedBytesPerSec: Long = 0L,
    val minSpeedBytesPerSec: Long = 0L,
    val etaSeconds: Long = 0L,
    val transferStartWallMs: Long = 0L,
    val transferEndWallMs: Long = 0L,
    val activeDurationMillis: Long = 0L,
    val totalElapsedMillis: Long = 0L,
    val pausedDurationMillis: Long = 0L,
    val diagnosticsSummary: String = "",
    val statusMessage: String = "",
    val errorMessage: String? = null,
    val canRetry: Boolean = false,
    val canResume: Boolean = false,
    val resumedFromBytes: Long = 0L,
    val isReconnecting: Boolean = false,
    val reconnectAttempt: Int = 0
) {
    val remainingBytes: Long get() = (totalBytes - transferredBytes).coerceAtLeast(0L)
    val overallProgress: Float
        get() = if (totalBytes > 0L) (transferredBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        else if (status == TransferStatus.COMPLETED) 1f else 0f

    val isActive: Boolean
        get() = status in setOf(
            TransferStatus.CONNECTING,
            TransferStatus.AWAITING_APPROVAL,
            TransferStatus.TRANSFERRING,
            TransferStatus.VERIFYING
        )
}

data class RetryTransferRequest(
    val files: List<SelectedFileItem>,
    val targetIp: String?,
    val targetPort: Int,
    val targetBluetoothAddress: String?,
    val peerName: String,
    val peerDeviceType: DeviceType,
    val pin: String,
    val connectionMethod: ConnectionMethod,
    val allowResume: Boolean = true
)

data class QueuedTransferJob(
    val id: String,
    val peerName: String,
    val peerDeviceType: DeviceType,
    val fileCount: Int,
    val totalBytes: Long,
    val request: RetryTransferRequest
)

data class MultiDeviceTransferTarget(
    val device: DiscoveredDevice,
    val pin: String
)

data class MultiDeviceSessionItem(
    val sessionId: String,
    val peerName: String,
    val peerDeviceType: DeviceType,
    val connectionMethod: ConnectionMethod,
    val targetIp: String?,
    val targetPort: Int,
    val targetBluetoothAddress: String?,
    val status: TransferStatus = TransferStatus.CONNECTING,
    val totalBytes: Long = 0L,
    val transferredBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long = 0L,
    val completedFileCount: Int = 0,
    val totalFileCount: Int = 0,
    val statusMessage: String = "Waiting…",
    val errorMessage: String? = null,
    val canRetry: Boolean = false
) {
    val progress: Float
        get() = if (totalBytes > 0L) (transferredBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        else if (status == TransferStatus.COMPLETED) 1f else 0f

    val isActive: Boolean
        get() = status in setOf(
            TransferStatus.CONNECTING,
            TransferStatus.AWAITING_APPROVAL,
            TransferStatus.TRANSFERRING,
            TransferStatus.VERIFYING
        )
}

data class TrustedDeviceRecord(
    val id: String,
    val originalDeviceName: String,
    val friendlyName: String,
    val deviceType: DeviceType = DeviceType.MOBILE,
    val trustedAtMillis: Long = System.currentTimeMillis(),
    val lastUsedMillis: Long = System.currentTimeMillis(),
    val identityFingerprint: String = "",
    val isRevoked: Boolean = false
)

enum class StorageLocationMode(val displayName: String) {
    INTERNAL("Internal Storage"),
    USB_EXTERNAL("USB Drive / External Storage")
}

data class UsbStorageInfo(
    val id: String,
    val label: String,
    val isRemovable: Boolean,
    val isMounted: Boolean,
    val availableBytes: Long? = null,
    val totalBytes: Long? = null,
    val stateLabel: String = "Mounted"
)

enum class TvMediaCategory(val label: String) {
    ALL("All"),
    VIDEOS("Videos"),
    MUSIC("Music"),
    IMAGES("Images"),
    FOLDERS("Folders")
}

enum class TvMediaSortOrder(val label: String) {
    DATE_DESC("Newest"),
    NAME_ASC("Name"),
    SIZE_DESC("Largest")
}

data class TvMediaItem(
    val id: String,
    val name: String,
    val folderPath: String,
    val mimeType: String,
    val sizeBytes: Long,
    val timestampMillis: Long,
    val uriString: String,
    val durationMs: Long? = null,
    val isFolder: Boolean = false,
    val itemCount: Int = 0
)

