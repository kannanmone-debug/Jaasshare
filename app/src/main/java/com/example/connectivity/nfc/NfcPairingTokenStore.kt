package com.example.connectivity.nfc

import com.example.model.ConnectionMethod
import com.example.model.DeviceType
import com.example.model.PairingPayload
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages short-lived, replay-protected NFC Tap-to-Share pairing tokens.
 * - Tokens expire automatically after 60 seconds.
 * - Each token carries a single-use random tokenId to prevent replay attacks.
 * - Only ephemeral session pairing details (IP, port, temporary PIN) are exchanged;
 *   no permanent device secrets are ever transmitted over NFC.
 */
object NfcPairingTokenStore {

    const val TOKEN_TTL_MS = 60_000L
    private const val PREFIX = "JAAS_NFC_V1"
    private val secureRandom = SecureRandom()

    // Replay-protection cache: tokenId -> expiryTimestamp
    private val consumedTokenIds = ConcurrentHashMap<String, Long>()

    @Volatile
    private var activeReceiverPayloadProvider: (() -> PairingPayload?)? = null

    fun setActiveReceiverProvider(provider: (() -> PairingPayload?)?) {
        activeReceiverPayloadProvider = provider
    }

    fun buildCurrentReceiverTokenBytes(): ByteArray? {
        val payload = activeReceiverPayloadProvider?.invoke() ?: return null
        if (payload.ipAddress.isBlank() || payload.pin.length < 4) return null
        return encodePairingToken(payload)
    }

    fun encodePairingToken(
        payload: PairingPayload,
        nowMillis: Long = System.currentTimeMillis()
    ): ByteArray {
        val tokenId = generateTokenId()
        val expiresAt = nowMillis + TOKEN_TTL_MS
        val safeName = payload.deviceName.replace("|", " ").trim().take(28).ifBlank { "JAAS Device" }
        val text = listOf(
            PREFIX,
            tokenId,
            expiresAt.toString(),
            payload.ipAddress,
            payload.port.toString(),
            payload.pin,
            safeName,
            payload.deviceType.name,
            payload.connectionMethod.name
        ).joinToString("|")
        return text.toByteArray(StandardCharsets.UTF_8)
    }

    fun parseAndValidateToken(
        rawBytes: ByteArray,
        nowMillis: Long = System.currentTimeMillis()
    ): Result<PairingPayload> {
        pruneExpiredConsumedTokens(nowMillis)
        val decoded = String(rawBytes, StandardCharsets.UTF_8).trim()
        val parts = decoded.split("|")
        if (parts.size < 9 || parts[0] != PREFIX) {
            return Result.failure(IllegalArgumentException("Unrecognized NFC pairing data"))
        }

        val tokenId = parts[1]
        val expiresAt = parts[2].toLongOrNull()
            ?: return Result.failure(IllegalArgumentException("Invalid pairing token expiry"))
        if (nowMillis > expiresAt) {
            return Result.failure(IllegalStateException("Pairing token expired — tap phones again"))
        }

        // Single-use replay protection
        val previous = consumedTokenIds.putIfAbsent(tokenId, expiresAt)
        if (previous != null) {
            return Result.failure(IllegalStateException("Pairing token already used"))
        }

        val ip = parts[3].trim()
        val port = parts[4].toIntOrNull()?.coerceIn(1024, 65535) ?: 54821
        val pin = parts[5].trim()
        val name = parts[6].ifBlank { "JAAS Device" }
        val deviceType = runCatching { DeviceType.valueOf(parts[7]) }.getOrDefault(DeviceType.MOBILE)
        val method = runCatching { ConnectionMethod.valueOf(parts[8]) }.getOrDefault(ConnectionMethod.SAME_WIFI)

        if (ip.isBlank() || pin.length < 4) {
            return Result.failure(IllegalArgumentException("Incomplete pairing token"))
        }

        return Result.success(
            PairingPayload(
                ipAddress = ip,
                port = port,
                pin = pin,
                deviceName = name,
                deviceType = deviceType,
                connectionMethod = method
            )
        )
    }

    private fun generateTokenId(): String {
        val bytes = ByteArray(10)
        secureRandom.nextBytes(bytes)
        val sb = StringBuilder(20)
        for (b in bytes) {
            sb.append(String.format("%02x", b))
        }
        return sb.toString()
    }

    private fun pruneExpiredConsumedTokens(nowMillis: Long) {
        consumedTokenIds.entries.removeIf { it.value < nowMillis }
    }
}
