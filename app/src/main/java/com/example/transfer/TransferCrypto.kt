package com.example.transfer

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object TransferCrypto {
    private const val GCM_TAG_BITS = 128
    private const val GCM_NONCE_BYTES = 12
    private val secureRandom = SecureRandom()

    fun generatePairingPin(): String {
        val code = 100000 + secureRandom.nextInt(900000)
        return code.toString()
    }

    fun generateNonce(length: Int = 16): ByteArray {
        return ByteArray(length).also { secureRandom.nextBytes(it) }
    }

    fun deriveSessionKey(pin: String, serverNonce: ByteArray, clientNonce: ByteArray): SecretKeySpec {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("JAAS_SHARE_SESSION_KEY_V1".toByteArray(StandardCharsets.UTF_8))
        digest.update(pin.trim().toByteArray(StandardCharsets.UTF_8))
        digest.update(serverNonce)
        digest.update(clientNonce)
        return SecretKeySpec(digest.digest(), "AES")
    }

    fun computeAuthHmac(
        pin: String,
        serverNonce: ByteArray,
        clientNonce: ByteArray,
        senderName: String
    ): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        val keyBytes = MessageDigest.getInstance("SHA-256")
            .digest(("JAAS_SHARE_AUTH_V1:$pin").toByteArray(StandardCharsets.UTF_8))
        mac.init(SecretKeySpec(keyBytes, "HmacSHA256"))
        mac.update(serverNonce)
        mac.update(clientNonce)
        mac.update(senderName.toByteArray(StandardCharsets.UTF_8))
        return mac.doFinal()
    }

    fun verifyAuthHmac(
        expectedPin: String,
        serverNonce: ByteArray,
        clientNonce: ByteArray,
        senderName: String,
        receivedHmac: ByteArray
    ): Boolean {
        val computed = computeAuthHmac(expectedPin, serverNonce, clientNonce, senderName)
        return MessageDigest.isEqual(computed, receivedHmac)
    }

    fun newAesGcmCipher(): Cipher = Cipher.getInstance("AES/GCM/NoPadding")

    fun encryptChunk(
        sessionKey: SecretKeySpec,
        fileIndex: Int,
        chunkSeq: Long,
        plainData: ByteArray,
        length: Int
    ): ByteArray {
        val nonce = buildChunkNonce(fileIndex, chunkSeq)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, sessionKey, GCMParameterSpec(GCM_TAG_BITS, nonce))
        return cipher.doFinal(plainData, 0, length)
    }

    fun decryptChunk(
        sessionKey: SecretKeySpec,
        fileIndex: Int,
        chunkSeq: Long,
        cipherData: ByteArray
    ): ByteArray {
        val nonce = buildChunkNonce(fileIndex, chunkSeq)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, sessionKey, GCMParameterSpec(GCM_TAG_BITS, nonce))
        return cipher.doFinal(cipherData)
    }

    /**
     * Zero-allocation AES-256-GCM chunk encryption reusing a caller-owned [Cipher], 12-byte [nonceBuffer],
     * and [outputBuffer] (must be at least plainLength + 16 bytes for the 128-bit GCM auth tag).
     * Produces byte-identical ciphertext and tag to [encryptChunk].
     */
    fun encryptChunkInto(
        cipher: Cipher,
        sessionKey: SecretKeySpec,
        fileIndex: Int,
        chunkSeq: Long,
        plainData: ByteArray,
        plainLength: Int,
        nonceBuffer: ByteArray,
        outputBuffer: ByteArray
    ): Int {
        fillChunkNonce(nonceBuffer, fileIndex, chunkSeq)
        cipher.init(Cipher.ENCRYPT_MODE, sessionKey, GCMParameterSpec(GCM_TAG_BITS, nonceBuffer))
        return cipher.doFinal(plainData, 0, plainLength, outputBuffer, 0)
    }

    /**
     * Zero-allocation AES-256-GCM chunk decryption reusing a caller-owned [Cipher], 12-byte [nonceBuffer],
     * and [outputBuffer]. Produces byte-identical plaintext and preserves full 128-bit GCM authentication tag verification.
     */
    fun decryptChunkInto(
        cipher: Cipher,
        sessionKey: SecretKeySpec,
        fileIndex: Int,
        chunkSeq: Long,
        cipherData: ByteArray,
        cipherLength: Int,
        nonceBuffer: ByteArray,
        outputBuffer: ByteArray
    ): Int {
        fillChunkNonce(nonceBuffer, fileIndex, chunkSeq)
        cipher.init(Cipher.DECRYPT_MODE, sessionKey, GCMParameterSpec(GCM_TAG_BITS, nonceBuffer))
        return cipher.doFinal(cipherData, 0, cipherLength, outputBuffer, 0)
    }

    private fun buildChunkNonce(fileIndex: Int, chunkSeq: Long): ByteArray {
        val buffer = ByteBuffer.allocate(GCM_NONCE_BYTES)
        buffer.putInt(fileIndex)
        buffer.putLong(chunkSeq)
        return buffer.array()
    }

    private fun fillChunkNonce(dest: ByteArray, fileIndex: Int, chunkSeq: Long) {
        dest[0] = (fileIndex ushr 24).toByte()
        dest[1] = (fileIndex ushr 16).toByte()
        dest[2] = (fileIndex ushr 8).toByte()
        dest[3] = fileIndex.toByte()
        dest[4] = (chunkSeq ushr 56).toByte()
        dest[5] = (chunkSeq ushr 48).toByte()
        dest[6] = (chunkSeq ushr 40).toByte()
        dest[7] = (chunkSeq ushr 32).toByte()
        dest[8] = (chunkSeq ushr 24).toByte()
        dest[9] = (chunkSeq ushr 16).toByte()
        dest[10] = (chunkSeq ushr 8).toByte()
        dest[11] = chunkSeq.toByte()
    }

    fun bytesToHex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        val hexDigits = "0123456789abcdef"
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = hexDigits[v ushr 4]
            chars[i * 2 + 1] = hexDigits[v and 0x0F]
        }
        return String(chars)
    }
}
