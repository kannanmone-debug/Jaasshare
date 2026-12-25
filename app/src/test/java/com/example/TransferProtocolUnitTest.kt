package com.example

import com.example.data.FileStorageHelper
import com.example.model.ConnectionMethod
import com.example.model.DeviceType
import com.example.model.FileOfferItem
import com.example.transfer.TransferCrypto
import com.example.transfer.TransferProtocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import kotlin.concurrent.thread

class TransferProtocolUnitTest {

    @Test
    fun pinAuthAndAesGcmChunkRoundTripWorksOverLocalTcpSocket() {
        val pin = TransferCrypto.generatePairingPin()
        assertEquals(6, pin.length)

        val payload = ByteArray(200_000) { idx -> ((idx * 31 + 7) and 0xFF).toByte() }
        val expectedSha = MessageDigest.getInstance("SHA-256").digest(payload)

        var receivedBytes = ByteArray(0)
        var receiverVerifiedSha = false

        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val port = server.localPort
            val receiverThread = thread {
                server.accept().use { client ->
                    val input = DataInputStream(BufferedInputStream(client.getInputStream()))
                    val output = DataOutputStream(BufferedOutputStream(client.getOutputStream()))

                    val serverNonce = TransferCrypto.generateNonce(16)
                    TransferProtocol.writeServerChallenge(
                        output,
                        TransferProtocol.ServerChallenge(
                            receiverName = "Living Room TV",
                            receiverDeviceType = DeviceType.TV,
                            serverNonce = serverNonce,
                            encryptEnabled = true
                        )
                    )

                    val offer = TransferProtocol.readClientOffer(input)
                    assertTrue(
                        TransferCrypto.verifyAuthHmac(
                            expectedPin = pin,
                            serverNonce = serverNonce,
                            clientNonce = offer.clientNonce,
                            senderName = offer.senderName,
                            receivedHmac = offer.authHmac
                        )
                    )
                    val key = TransferCrypto.deriveSessionKey(pin, serverNonce, offer.clientNonce)
                    TransferProtocol.writeOfferDecision(output, TransferProtocol.OfferDecision(true, "Accepted"))

                    assertEquals(TransferProtocol.TYPE_FILE_START, input.readByte())
                    val fileIdx = input.readInt()
                    input.readUTF()
                    val size = input.readLong()
                    assertEquals(payload.size.toLong(), size)

                    val outStream = java.io.ByteArrayOutputStream()
                    val sha = MessageDigest.getInstance("SHA-256")
                    var expectedHash: ByteArray? = null

                    while (true) {
                        when (val type = input.readByte()) {
                            TransferProtocol.TYPE_FILE_CHUNK -> {
                                val seq = input.readLong()
                                val len = input.readInt()
                                val enc = ByteArray(len).also { input.readFully(it) }
                                val dec = TransferCrypto.decryptChunk(key, fileIdx, seq, enc)
                                sha.update(dec)
                                outStream.write(dec)
                            }
                            TransferProtocol.TYPE_FILE_EOF -> {
                                input.readInt()
                                val hashLen = input.readInt()
                                expectedHash = ByteArray(hashLen).also { input.readFully(it) }
                                break
                            }
                            else -> error("Unexpected frame $type")
                        }
                    }

                    receivedBytes = outStream.toByteArray()
                    receiverVerifiedSha = MessageDigest.isEqual(sha.digest(), expectedHash)
                    TransferProtocol.writeFileAck(output, TransferProtocol.FileAck(fileIdx, receiverVerifiedSha, "OK"))
                }
            }

            Socket(InetAddress.getLoopbackAddress(), port).use { sock ->
                val input = DataInputStream(BufferedInputStream(sock.getInputStream()))
                val output = DataOutputStream(BufferedOutputStream(sock.getOutputStream()))

                val challenge = TransferProtocol.readServerChallenge(input)
                assertEquals(DeviceType.TV, challenge.receiverDeviceType)

                val clientNonce = TransferCrypto.generateNonce(16)
                val hmac = TransferCrypto.computeAuthHmac(pin, challenge.serverNonce, clientNonce, "Pixel Phone")
                val key = TransferCrypto.deriveSessionKey(pin, challenge.serverNonce, clientNonce)

                TransferProtocol.writeClientOffer(
                    output,
                    TransferProtocol.ClientOffer(
                        senderName = "Pixel Phone",
                        senderDeviceType = DeviceType.MOBILE,
                        connectionMethod = ConnectionMethod.SAME_WIFI,
                        clientNonce = clientNonce,
                        authHmac = hmac,
                        files = listOf(FileOfferItem(0, "movie.mp4", payload.size.toLong(), "video/mp4"))
                    )
                )

                val decision = TransferProtocol.readOfferDecision(input)
                assertTrue(decision.accepted)

                TransferProtocol.writeFileStart(output, 0, "movie.mp4", payload.size.toLong())
                var offset = 0
                var seq = 0L
                while (offset < payload.size) {
                    val len = minOf(TransferProtocol.CHUNK_SIZE_BYTES, payload.size - offset)
                    val slice = payload.copyOfRange(offset, offset + len)
                    val encrypted = TransferCrypto.encryptChunk(key, 0, seq, slice, slice.size)
                    TransferProtocol.writeFileChunk(output, seq, encrypted)
                    offset += len
                    seq++
                }
                TransferProtocol.writeFileEof(output, 0, expectedSha)

                val ack = TransferProtocol.readFileAck(input)
                assertTrue(ack.ok)
            }

            receiverThread.join(5000)
        }

        assertTrue(receiverVerifiedSha)
        assertArrayEquals(payload, receivedBytes)
    }

    @Test
    fun wrongPinFailsHmacVerification() {
        val serverNonce = TransferCrypto.generateNonce(16)
        val clientNonce = TransferCrypto.generateNonce(16)
        val hmac = TransferCrypto.computeAuthHmac("123456", serverNonce, clientNonce, "Sender")
        assertFalse(TransferCrypto.verifyAuthHmac("654321", serverNonce, clientNonce, "Sender", hmac))
    }

    @Test
    fun sanitizeFileNameBlocksPathTraversal() {
        val cleaned = FileStorageHelper.sanitizeFileName("../../etc/passwd")
        assertFalse(cleaned.contains(".."))
        assertFalse(cleaned.contains("/"))
        assertEquals("passwd", cleaned)
    }

    @Test
    fun nfcPairingTokenValidatesOnceAndBlocksReplayAndExpiry() {
        val now = 1_700_000_000_000L
        val payload = com.example.model.PairingPayload(
            ipAddress = "192.168.49.1",
            port = 54821,
            pin = "482910",
            deviceName = "Pixel Receiver",
            deviceType = DeviceType.MOBILE,
            connectionMethod = ConnectionMethod.SAME_WIFI
        )

        val tokenBytes = com.example.connectivity.nfc.NfcPairingTokenStore.encodePairingToken(payload, nowMillis = now)

        // 1. Valid within TTL succeeds
        val firstParse = com.example.connectivity.nfc.NfcPairingTokenStore.parseAndValidateToken(
            tokenBytes,
            nowMillis = now + 5_000L
        )
        assertTrue(firstParse.isSuccess)
        val parsed = firstParse.getOrThrow()
        assertEquals("192.168.49.1", parsed.ipAddress)
        assertEquals(54821, parsed.port)
        assertEquals("482910", parsed.pin)
        assertEquals("Pixel Receiver", parsed.deviceName)

        // 2. Replaying the exact same token fails
        val replayParse = com.example.connectivity.nfc.NfcPairingTokenStore.parseAndValidateToken(
            tokenBytes,
            nowMillis = now + 6_000L
        )
        assertTrue(replayParse.isFailure)

        // 3. Expired token fails even if never consumed
        val freshBytes = com.example.connectivity.nfc.NfcPairingTokenStore.encodePairingToken(payload, nowMillis = now)
        val expiredParse = com.example.connectivity.nfc.NfcPairingTokenStore.parseAndValidateToken(
            freshBytes,
            nowMillis = now + com.example.connectivity.nfc.NfcPairingTokenStore.TOKEN_TTL_MS + 1_000L
        )
        assertTrue(expiredParse.isFailure)
    }

    @Test
    fun formatDurationFormatsSecondsMinutesAndHoursAccurately() {
        assertEquals("0 sec", com.example.data.FormatUtils.formatDuration(0L))
        assertEquals("< 1 sec", com.example.data.FormatUtils.formatDuration(450L))
        assertEquals("12 sec", com.example.data.FormatUtils.formatDuration(12_000L))
        assertEquals("1 min 25 sec", com.example.data.FormatUtils.formatDuration(85_000L))
        assertEquals("4 min 32 sec", com.example.data.FormatUtils.formatDuration(272_000L))
        assertEquals("1 hr 12 min 08 sec", com.example.data.FormatUtils.formatDuration(4_328_000L))
    }

    @Test
    fun zeroAllocationDecryptChunkIntoMatchesEncryptChunkAndRejectsTampering() {
        val serverNonce = TransferCrypto.generateNonce(16)
        val clientNonce = TransferCrypto.generateNonce(16)
        val key = TransferCrypto.deriveSessionKey("654321", serverNonce, clientNonce)

        val cipher = TransferCrypto.newAesGcmCipher()
        val nonceBuf = ByteArray(12)
        val outBuf = ByteArray(TransferProtocol.MAX_FRAME_PAYLOAD_BYTES)

        for (seq in 0L..3L) {
            val plainSize = if (seq == 3L) 4096 else TransferProtocol.CHUNK_SIZE_BYTES
            val plain = ByteArray(plainSize) { idx -> ((idx + seq.toInt() * 17) and 0xFF).toByte() }
            val encrypted = TransferCrypto.encryptChunk(key, fileIndex = 0, chunkSeq = seq, plainData = plain, length = plainSize)

            val decryptedLen = TransferCrypto.decryptChunkInto(
                cipher = cipher,
                sessionKey = key,
                fileIndex = 0,
                chunkSeq = seq,
                cipherData = encrypted,
                cipherLength = encrypted.size,
                nonceBuffer = nonceBuf,
                outputBuffer = outBuf
            )
            assertEquals(plainSize, decryptedLen)
            assertArrayEquals(plain, outBuf.copyOf(decryptedLen))
        }

        // Tampering with GCM tag must throw AEADBadTagException
        val sample = "JAAS TV Security Check".toByteArray()
        val encrypted = TransferCrypto.encryptChunk(key, fileIndex = 2, chunkSeq = 0L, plainData = sample, length = sample.size)
        encrypted[encrypted.size - 1] = (encrypted[encrypted.size - 1].toInt() xor 0xFF).toByte()
        var threw = false
        try {
            TransferCrypto.decryptChunkInto(
                cipher = cipher,
                sessionKey = key,
                fileIndex = 2,
                chunkSeq = 0L,
                cipherData = encrypted,
                cipherLength = encrypted.size,
                nonceBuffer = nonceBuf,
                outputBuffer = outBuf
            )
        } catch (_: javax.crypto.AEADBadTagException) {
            threw = true
        }
        assertTrue("Expected AEADBadTagException on tampered ciphertext", threw)
    }

    @Test
    fun transportSelectionDeduplicatesAndPrefersSameWifiOverBluetooth() {
        val btTv = com.example.model.DiscoveredDevice(
            id = "bt_AA:BB:CC:DD:EE:FF",
            name = "Mi Box 4",
            deviceType = DeviceType.TV,
            connectionMethod = ConnectionMethod.BLUETOOTH,
            bluetoothAddress = "AA:BB:CC:DD:EE:FF",
            isOnline = true
        )
        val lanTv = com.example.model.DiscoveredDevice(
            id = "lan_192.168.1.45_54821",
            name = "Mi Box 4",
            deviceType = DeviceType.TV,
            connectionMethod = ConnectionMethod.SAME_WIFI,
            ipAddress = "192.168.1.45",
            port = 54821,
            isOnline = true
        )
        val btOnlyPeer = com.example.model.DiscoveredDevice(
            id = "bt_11:22:33:44:55:66",
            name = "Bluetooth Only Peer",
            deviceType = DeviceType.MOBILE,
            connectionMethod = ConnectionMethod.BLUETOOTH,
            bluetoothAddress = "11:22:33:44:55:66",
            isOnline = true
        )

        val merged = com.example.viewmodel.JaasShareViewModel.mergeAndPrioritizeDevices(
            listOf(btTv, lanTv, btOnlyPeer)
        )
        assertEquals(2, merged.size)
        val tv = merged.first { it.name == "Mi Box 4" }
        assertEquals(ConnectionMethod.SAME_WIFI, tv.connectionMethod)
        assertEquals("192.168.1.45", tv.ipAddress)
        assertEquals("AA:BB:CC:DD:EE:FF", tv.bluetoothAddress)

        // Selecting Bluetooth entry when Same Wi-Fi is online upgrades to Same Wi-Fi
        val upgraded = com.example.viewmodel.JaasShareViewModel.resolvePreferredTargetDevice(btTv, listOf(lanTv))
        assertEquals(ConnectionMethod.SAME_WIFI, upgraded.connectionMethod)
        assertEquals("192.168.1.45", upgraded.ipAddress)

        // When no Wi-Fi peer exists, Bluetooth fallback remains preserved
        val fallback = com.example.viewmodel.JaasShareViewModel.resolvePreferredTargetDevice(btOnlyPeer, listOf(lanTv))
        assertEquals(ConnectionMethod.BLUETOOTH, fallback.connectionMethod)
    }

    @Test
    fun zeroAllocationEncryptChunkIntoMatchesLegacyEncryptAndDecryptsCleanly() {
        val serverNonce = TransferCrypto.generateNonce(16)
        val clientNonce = TransferCrypto.generateNonce(16)
        val key = TransferCrypto.deriveSessionKey("741852", serverNonce, clientNonce)

        val encCipher = TransferCrypto.newAesGcmCipher()
        val decCipher = TransferCrypto.newAesGcmCipher()
        val encNonce = ByteArray(12)
        val decNonce = ByteArray(12)
        val encBuf = ByteArray(TransferProtocol.MAX_FRAME_PAYLOAD_BYTES)
        val decBuf = ByteArray(TransferProtocol.MAX_FRAME_PAYLOAD_BYTES)

        for (seq in 0L..4L) {
            val plainSize = if (seq == 4L) 12_345 else 256 * 1024
            val plain = ByteArray(plainSize) { idx -> ((idx * 13 + seq.toInt() * 7) and 0xFF).toByte() }
            val expectedCiphertext = TransferCrypto.encryptChunk(key, fileIndex = 1, chunkSeq = seq, plainData = plain, length = plainSize)

            val encLen = TransferCrypto.encryptChunkInto(
                cipher = encCipher,
                sessionKey = key,
                fileIndex = 1,
                chunkSeq = seq,
                plainData = plain,
                plainLength = plainSize,
                nonceBuffer = encNonce,
                outputBuffer = encBuf
            )
            assertEquals(expectedCiphertext.size, encLen)
            assertArrayEquals(expectedCiphertext, encBuf.copyOf(encLen))

            val decLen = TransferCrypto.decryptChunkInto(
                cipher = decCipher,
                sessionKey = key,
                fileIndex = 1,
                chunkSeq = seq,
                cipherData = encBuf,
                cipherLength = encLen,
                nonceBuffer = decNonce,
                outputBuffer = decBuf
            )
            assertEquals(plainSize, decLen)
            assertArrayEquals(plain, decBuf.copyOf(decLen))
        }
    }

    @Test
    fun resumeCheckpointValidatesTailHashTruncatesTrailingBytesAndResumesWithoutCorruption() {
        val tempRoot = java.nio.file.Files.createTempDirectory("jaas_resume_test").toFile()
        try {
            val store = com.example.transfer.ResumeCheckpointStore(tempRoot)
            val sourceFile = java.io.File(tempRoot, "large_video.mp4")
            val totalSize = 512 * 1024 // 512 KB deterministic file
            val sourceBytes = ByteArray(totalSize) { idx -> ((idx * 29 + 11) and 0xFF).toByte() }
            sourceFile.writeBytes(sourceBytes)

            val expectedSha = MessageDigest.getInstance("SHA-256").digest(sourceBytes)
            val fingerprint = com.example.transfer.ResumeCheckpointStore.computeFileFingerprint(sourceFile, sourceFile.name)

            // Simulate receiving first 256 KB cleanly, saving checkpoint, then writing 19 KB of unverified trailing bytes before crash
            val checkpointOffset = 256L * 1024L
            val partFile = java.io.File(tempRoot, "incoming_large_video.jaas.part")
            partFile.writeBytes(sourceBytes.copyOf(checkpointOffset.toInt()))
            val tailHash = com.example.transfer.ResumeCheckpointStore.computeFileTailHash(partFile, checkpointOffset)
            val transferKey = com.example.transfer.ResumeCheckpointStore.buildTransferKey(
                senderName = "Pixel Phone",
                relativePath = "Movies",
                fileName = sourceFile.name,
                expectedSizeBytes = totalSize.toLong(),
                sourceFingerprint = fingerprint
            )
            store.saveReceiverCheckpoint(
                com.example.transfer.ResumeCheckpointStore.ReceiverCheckpoint(
                    transferKey = transferKey,
                    senderName = "Pixel Phone",
                    fileName = sourceFile.name,
                    relativePath = "Movies",
                    expectedSizeBytes = totalSize.toLong(),
                    sourceFingerprint = fingerprint,
                    partFilePath = partFile.absolutePath,
                    verifiedOffsetBytes = checkpointOffset,
                    tailHashHex = tailHash
                )
            )
            // Append unverified trailing bytes (simulating mid-chunk socket disconnect)
            java.io.FileOutputStream(partFile, true).use { it.write(ByteArray(19_000) { 0x5A.toByte() }) }
            assertEquals(checkpointOffset + 19_000L, partFile.length())

            // Receiver validates checkpoint -> must truncate trailing unverified bytes back to exact checkpointOffset
            val validation = store.validateAndPrepareReceiverResume(
                senderName = "Pixel Phone",
                fileName = sourceFile.name,
                relativePath = "Movies",
                expectedSizeBytes = totalSize.toLong(),
                sourceFingerprint = fingerprint
            )
            assertTrue("Expected valid resume checkpoint, got $validation", validation is com.example.transfer.ResumeCheckpointStore.ResumeValidationResult.Valid)
            val valid = validation as com.example.transfer.ResumeCheckpointStore.ResumeValidationResult.Valid
            assertEquals(checkpointOffset, valid.verifiedOffsetBytes)
            assertEquals(checkpointOffset, partFile.length())

            // Receiver seeds SHA-256 prefix and appends remaining bytes streamed by sender from checkpointOffset
            val receiverSha = MessageDigest.getInstance("SHA-256")
            com.example.transfer.ResumeCheckpointStore.feedPrefixIntoSha256(partFile, checkpointOffset, receiverSha)

            val senderSha = MessageDigest.getInstance("SHA-256")
            sourceFile.inputStream().use { senderIn ->
                val skipped = com.example.transfer.ResumeCheckpointStore.advanceStreamAndHash(senderIn, checkpointOffset, senderSha)
                assertEquals(checkpointOffset, skipped)
                java.io.FileOutputStream(partFile, true).use { partAppend ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = senderIn.read(buf)
                        if (n <= 0) break
                        senderSha.update(buf, 0, n)
                        receiverSha.update(buf, 0, n)
                        partAppend.write(buf, 0, n)
                    }
                }
            }

            assertEquals(totalSize.toLong(), partFile.length())
            assertArrayEquals(expectedSha, senderSha.digest())
            assertArrayEquals(expectedSha, receiverSha.digest())
            assertArrayEquals(sourceBytes, partFile.readBytes())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun benchmarkChunkSizesAndZeroAllocPipelineOverLoopbackTcp() {
        val totalBytes = 32L * 1024L * 1024L // 32 MB per configuration over real loopback TCP + AES-256-GCM + SHA-256
        val pattern = ByteArray(1024 * 1024) { idx -> ((idx * 37 + 13) and 0xFF).toByte() }

        data class BenchResult(
            val label: String,
            val avgMBps: Double,
            val peakMBps: Double,
            val minMBps: Double,
            val elapsedMs: Long
        )

        fun runLoopbackBench(label: String, chunkSize: Int, zeroAlloc: Boolean, streamBufSize: Int): BenchResult {
            val serverNonce = TransferCrypto.generateNonce(16)
            val clientNonce = TransferCrypto.generateNonce(16)
            val key = TransferCrypto.deriveSessionKey("998877", serverNonce, clientNonce)

            var receiverVerified = false
            val windowSamplesMBps = mutableListOf<Double>()

            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
                server.receiveBufferSize = 1024 * 1024
                val port = server.localPort
                val receiverThread = thread {
                    server.accept().use { client ->
                        client.tcpNoDelay = true
                        client.receiveBufferSize = 1024 * 1024
                        val input = DataInputStream(BufferedInputStream(client.getInputStream(), streamBufSize))
                        val output = DataOutputStream(BufferedOutputStream(client.getOutputStream(), 64 * 1024))
                        val sha = MessageDigest.getInstance("SHA-256")
                        val payloadBuf = if (zeroAlloc) ByteArray(TransferProtocol.MAX_FRAME_PAYLOAD_BYTES) else null
                        val plainBuf = if (zeroAlloc) ByteArray(TransferProtocol.MAX_FRAME_PAYLOAD_BYTES) else null
                        val decCipher = if (zeroAlloc) TransferCrypto.newAesGcmCipher() else null
                        val nonceBuf = if (zeroAlloc) ByteArray(12) else null

                        var expectedHash: ByteArray? = null
                        var received = 0L
                        var winBytes = 0L
                        var winStartNs = System.nanoTime()

                        while (true) {
                            when (input.readByte()) {
                                TransferProtocol.TYPE_FILE_CHUNK -> {
                                    val seq = input.readLong()
                                    val len = input.readInt()
                                    val plainLen = if (zeroAlloc) {
                                        input.readFully(payloadBuf!!, 0, len)
                                        val pLen = TransferCrypto.decryptChunkInto(
                                            cipher = decCipher!!,
                                            sessionKey = key,
                                            fileIndex = 0,
                                            chunkSeq = seq,
                                            cipherData = payloadBuf,
                                            cipherLength = len,
                                            nonceBuffer = nonceBuf!!,
                                            outputBuffer = plainBuf!!
                                        )
                                        sha.update(plainBuf, 0, pLen)
                                        pLen
                                    } else {
                                        val enc = ByteArray(len).also { input.readFully(it) }
                                        val dec = TransferCrypto.decryptChunk(key, 0, seq, enc)
                                        sha.update(dec)
                                        dec.size
                                    }
                                    received += plainLen
                                    winBytes += plainLen
                                    val nowNs = System.nanoTime()
                                    if (winBytes >= 4L * 1024L * 1024L) {
                                        val dtSec = (nowNs - winStartNs).coerceAtLeast(1L) / 1_000_000_000.0
                                        windowSamplesMBps.add((winBytes / (1024.0 * 1024.0)) / dtSec)
                                        winBytes = 0L
                                        winStartNs = nowNs
                                    }
                                }
                                TransferProtocol.TYPE_FILE_EOF -> {
                                    input.readInt()
                                    val hLen = input.readInt()
                                    expectedHash = ByteArray(hLen).also { input.readFully(it) }
                                    break
                                }
                            }
                        }
                        receiverVerified = (received == totalBytes) && MessageDigest.isEqual(sha.digest(), expectedHash)
                        TransferProtocol.writeFileAck(output, TransferProtocol.FileAck(0, receiverVerified, "OK"))
                    }
                }

                val startNs = System.nanoTime()
                Socket(InetAddress.getLoopbackAddress(), port).use { sock ->
                    sock.tcpNoDelay = true
                    sock.sendBufferSize = 1024 * 1024
                    val input = DataInputStream(BufferedInputStream(sock.getInputStream(), 64 * 1024))
                    val output = DataOutputStream(BufferedOutputStream(sock.getOutputStream(), streamBufSize))
                    val sha = MessageDigest.getInstance("SHA-256")
                    val encBuf = if (zeroAlloc) ByteArray(chunkSize + 32) else null
                    val encCipher = if (zeroAlloc) TransferCrypto.newAesGcmCipher() else null
                    val nonceBuf = if (zeroAlloc) ByteArray(12) else null

                    var sent = 0L
                    var seq = 0L
                    while (sent < totalBytes) {
                        val toSend = minOf(chunkSize.toLong(), totalBytes - sent).toInt()
                        sha.update(pattern, 0, toSend)
                        if (zeroAlloc) {
                            val encLen = TransferCrypto.encryptChunkInto(
                                cipher = encCipher!!,
                                sessionKey = key,
                                fileIndex = 0,
                                chunkSeq = seq,
                                plainData = pattern,
                                plainLength = toSend,
                                nonceBuffer = nonceBuf!!,
                                outputBuffer = encBuf!!
                            )
                            TransferProtocol.writeFileChunk(output, seq, encBuf, encLen)
                        } else {
                            val enc = TransferCrypto.encryptChunk(key, 0, seq, pattern, toSend)
                            TransferProtocol.writeFileChunk(output, seq, enc)
                        }
                        sent += toSend
                        seq++
                    }
                    TransferProtocol.writeFileEof(output, 0, sha.digest())
                    val ack = TransferProtocol.readFileAck(input)
                    assertTrue("ACK failed for $label", ack.ok)
                }
                val elapsedNs = (System.nanoTime() - startNs).coerceAtLeast(1L)
                receiverThread.join(10_000)
                assertTrue("Receiver SHA-256 verification failed for $label", receiverVerified)

                val avgMBps = (totalBytes / (1024.0 * 1024.0)) / (elapsedNs / 1_000_000_000.0)
                val peakMBps = windowSamplesMBps.maxOrNull() ?: avgMBps
                val minMBps = windowSamplesMBps.minOrNull() ?: avgMBps
                return BenchResult(label, avgMBps, peakMBps, minMBps, elapsedNs / 1_000_000L)
            }
        }

        // Warmup JIT
        runLoopbackBench("Warmup", 512 * 1024, zeroAlloc = true, streamBufSize = 1024 * 1024)

        val results = listOf(
            runLoopbackBench("BEFORE_LegacyAlloc_512KB_128KBuf", 512 * 1024, zeroAlloc = false, streamBufSize = 128 * 1024),
            runLoopbackBench("AFTER_ZeroAlloc_64KB_1MBBuf", 64 * 1024, zeroAlloc = true, streamBufSize = 1024 * 1024),
            runLoopbackBench("AFTER_ZeroAlloc_256KB_1MBBuf", 256 * 1024, zeroAlloc = true, streamBufSize = 1024 * 1024),
            runLoopbackBench("AFTER_ZeroAlloc_512KB_1MBBuf", 512 * 1024, zeroAlloc = true, streamBufSize = 1024 * 1024),
            runLoopbackBench("AFTER_ZeroAlloc_1MB_1MBBuf", 1024 * 1024, zeroAlloc = true, streamBufSize = 1024 * 1024)
        )

        println("=== JAAS SHARE JVM LOOPBACK BENCHMARK (32 MB, TCP + AES-256-GCM + SHA-256) ===")
        results.forEach { r ->
            val stabilityPct = if (r.avgMBps > 0.0) (r.minMBps / r.avgMBps) * 100.0 else 0.0
            println(
                String.format(
                    "BENCH | %-34s | avg=%6.1f MB/s | peak=%6.1f MB/s | min=%6.1f MB/s | min/avg=%5.1f%% | time=%4dms",
                    r.label, r.avgMBps, r.peakMBps, r.minMBps, stabilityPct, r.elapsedMs
                )
            )
            assertTrue("${r.label} avg speed should be positive", r.avgMBps > 0.0)
        }
    }
}
