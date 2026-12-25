package com.example

import com.example.connectivity.DirectIpTransferManager
import com.example.connectivity.DirectIpTransferManager.DirectIpError
import com.example.connectivity.DirectIpTransferManager.ProbeResult
import com.example.connectivity.DirectIpTransferManager.ValidationResult
import com.example.model.ConnectionMethod
import com.example.model.DeviceCapabilities
import com.example.model.DeviceType
import com.example.model.DiscoveredDevice
import com.example.model.FileOfferItem
import com.example.transfer.TransferCrypto
import com.example.transfer.TransferProtocol
import com.example.viewmodel.JaasShareViewModel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.ConnectException
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.concurrent.thread

class DirectIpTransferUnitTest {

    @Test
    fun validateTargetAcceptsPrivateLanAddressesAndRejectsInvalidOrLeadingZeros() {
        val validCases = listOf(
            "192.168.1.25" to "192.168.1.10",
            "10.0.0.42" to "10.0.0.7",
            "172.16.5.9" to "172.16.2.4",
            "169.254.12.34" to "169.254.12.1"
        )
        for ((target, local) in validCases) {
            val res = DirectIpTransferManager.validateTarget(
                ipRaw = target,
                portRaw = "54821",
                pinRaw = "482910",
                localIp = local
            )
            assertTrue("Expected valid for $target, got $res", res is ValidationResult.Valid)
        }

        val invalidIps = listOf(
            "",
            "   ",
            "192.168.01.5",
            "192.168.1.256",
            "192.168.1",
            "tv.local",
            "example.com",
            "192.168.1.5.6"
        )
        for (bad in invalidIps) {
            val res = DirectIpTransferManager.validateTarget(
                ipRaw = bad,
                portRaw = "54821",
                pinRaw = "482910",
                localIp = "192.168.1.10"
            )
            assertTrue("Expected INVALID_IP for '$bad', got $res", res is ValidationResult.Error && res.error == DirectIpError.INVALID_IP)
        }
    }

    @Test
    fun validateTargetBlocksPublicMulticastBroadcastAndUnspecifiedIps() {
        val blockedIps = listOf(
            "8.8.8.8",
            "1.1.1.1",
            "93.184.216.34",
            "0.0.0.0",
            "255.255.255.255",
            "224.0.0.1",
            "239.255.255.250",
            "127.0.0.1"
        )
        for (blocked in blockedIps) {
            val res = DirectIpTransferManager.validateTarget(
                ipRaw = blocked,
                portRaw = "54821",
                pinRaw = "482910",
                localIp = "192.168.1.10",
                allowLoopback = false
            )
            assertTrue(
                "Expected PUBLIC_IP_BLOCKED for '$blocked', got $res",
                res is ValidationResult.Error && res.error == DirectIpError.PUBLIC_IP_BLOCKED
            )
        }
    }

    @Test
    fun validateTargetChecksPortPinWifiDisconnectedAndSubnetWarning() {
        val badPorts = listOf("", "80", "1023", "65536", "abc")
        for (p in badPorts) {
            val res = DirectIpTransferManager.validateTarget("192.168.1.20", p, "123456", "192.168.1.10")
            assertTrue("Expected INVALID_PORT for '$p'", res is ValidationResult.Error && res.error == DirectIpError.INVALID_PORT)
        }

        val badPins = listOf("", "123", "12ab", "  ")
        for (pin in badPins) {
            val res = DirectIpTransferManager.validateTarget("192.168.1.20", "54821", pin, "192.168.1.10")
            assertTrue("Expected INVALID_PIN for '$pin'", res is ValidationResult.Error && res.error == DirectIpError.INVALID_PIN)
        }

        val disconnected = DirectIpTransferManager.validateTarget("192.168.1.20", "54821", "123456", localIp = null)
        assertTrue(disconnected is ValidationResult.Error && disconnected.error == DirectIpError.WIFI_DISCONNECTED)

        val diffSubnet = DirectIpTransferManager.validateTarget("192.168.50.20", "54821", "123456", localIp = "192.168.1.10")
        assertTrue(diffSubnet is ValidationResult.Valid)
        assertNotNull((diffSubnet as ValidationResult.Valid).subnetWarning)

        val sameSubnet = DirectIpTransferManager.validateTarget("192.168.1.20", "54821", "123456", localIp = "192.168.1.10")
        assertTrue(sameSubnet is ValidationResult.Valid)
        assertNull((sameSubnet as ValidationResult.Valid).subnetWarning)
    }

    @Test
    fun isAllowedLocalClientAddressAllowsLanAndBlocksPublicInternet() {
        assertTrue(DirectIpTransferManager.isAllowedLocalClientAddress("/192.168.1.25"))
        assertTrue(DirectIpTransferManager.isAllowedLocalClientAddress("::ffff:192.168.1.25"))
        assertTrue(DirectIpTransferManager.isAllowedLocalClientAddress("10.0.0.5"))
        assertTrue(DirectIpTransferManager.isAllowedLocalClientAddress("172.16.0.9"))
        assertTrue(DirectIpTransferManager.isAllowedLocalClientAddress("169.254.1.2"))
        assertTrue(DirectIpTransferManager.isAllowedLocalClientAddress("127.0.0.1"))
        assertTrue(DirectIpTransferManager.isAllowedLocalClientAddress("fe80::1%wlan0"))

        assertFalse(DirectIpTransferManager.isAllowedLocalClientAddress("8.8.8.8"))
        assertFalse(DirectIpTransferManager.isAllowedLocalClientAddress("::ffff:8.8.8.8"))
        assertFalse(DirectIpTransferManager.isAllowedLocalClientAddress("1.1.1.1"))
        assertFalse(DirectIpTransferManager.isAllowedLocalClientAddress(""))
    }

    @Test
    fun classifyConnectionErrorMapsNetworkFailuresClearly() {
        assertEquals(
            DirectIpError.CONNECTION_TIMEOUT,
            DirectIpTransferManager.classifyConnectionError(SocketTimeoutException("timeout"), "192.168.1.50", 54821).first
        )
        assertEquals(
            DirectIpError.RECEIVER_UNAVAILABLE,
            DirectIpTransferManager.classifyConnectionError(ConnectException("ECONNREFUSED"), "192.168.1.50", 54821).first
        )
        assertEquals(
            DirectIpError.WRONG_NETWORK,
            DirectIpTransferManager.classifyConnectionError(NoRouteToHostException("No route"), "192.168.1.50", 54821).first
        )
        assertEquals(
            DirectIpError.INVALID_IP,
            DirectIpTransferManager.classifyConnectionError(UnknownHostException("bad"), "192.168.1.50", 54821).first
        )
        assertEquals(
            DirectIpError.NOT_JAAS_ENDPOINT,
            DirectIpTransferManager.classifyConnectionError(Exception("Not a valid JAAS SHARE endpoint"), "192.168.1.50", 54821).first
        )
        assertEquals(
            DirectIpError.RECEIVER_UNAVAILABLE,
            DirectIpTransferManager.classifyConnectionError(Exception("Receiver is busy"), "192.168.1.50", 54821).first
        )
        assertEquals(
            DirectIpError.WIFI_DISCONNECTED,
            DirectIpTransferManager.classifyConnectionError(Exception("ENETUNREACH"), "192.168.1.50", 54821).first
        )
    }

    @Test
    fun probeReceiverVerifiesJaasChallengeAndRejectsNonJaasServer() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val port = server.localPort
            val t = thread {
                server.accept().use { client ->
                    val out = DataOutputStream(BufferedOutputStream(client.getOutputStream()))
                    TransferProtocol.writeServerChallenge(
                        out,
                        TransferProtocol.ServerChallenge(
                            receiverName = "Living Room TV",
                            receiverDeviceType = DeviceType.TV,
                            serverNonce = TransferCrypto.generateNonce(16),
                            encryptEnabled = true
                        )
                    )
                }
            }
            val res = DirectIpTransferManager.probeReceiver("127.0.0.1", port, allowLoopback = true)
            t.join(5000)
            assertTrue("Expected Reachable, got $res", res is ProbeResult.Reachable)
            val reachable = res as ProbeResult.Reachable
            assertEquals("Living Room TV", reachable.receiverName)
            assertEquals(DeviceType.TV, reachable.receiverDeviceType)
            assertTrue(reachable.encryptionEnabled)
            println("DIRECT_IP | probe valid JAAS receiver verified: ${reachable.receiverName} (${reachable.receiverDeviceType})")
        }

        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { bogusServer ->
            val port = bogusServer.localPort
            val t = thread {
                bogusServer.accept().use { client ->
                    client.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".toByteArray())
                    client.getOutputStream().flush()
                }
            }
            val res = DirectIpTransferManager.probeReceiver("127.0.0.1", port, allowLoopback = true)
            t.join(5000)
            assertTrue("Expected Failed for bogus server, got $res", res is ProbeResult.Failed)
            println("DIRECT_IP | non-JAAS server rejected: ${(res as ProbeResult.Failed).error}")
        }
    }

    @Test
    fun directIpEncryptedTransferAuthenticatesPinRejectsWrongPinAndVerifiesSha256() {
        val pin = "482910"
        val wrongPin = "111222"
        val payload = ByteArray(600_000) { idx -> ((idx * 41 + 9) and 0xFF).toByte() }
        val expectedSha = MessageDigest.getInstance("SHA-256").digest(payload)

        // 1. Wrong PIN must be rejected during HMAC authentication
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val port = server.localPort
            var serverRejectedWrongPin = false
            val rx = thread {
                server.accept().use { client ->
                    val input = DataInputStream(BufferedInputStream(client.getInputStream()))
                    val output = DataOutputStream(BufferedOutputStream(client.getOutputStream()))
                    val serverNonce = TransferCrypto.generateNonce(16)
                    TransferProtocol.writeServerChallenge(
                        output,
                        TransferProtocol.ServerChallenge("Mi Box TV", DeviceType.TV, serverNonce, true)
                    )
                    val offer = TransferProtocol.readClientOffer(input)
                    assertEquals(ConnectionMethod.DIRECT_IP, offer.connectionMethod)
                    val ok = TransferCrypto.verifyAuthHmac(pin, serverNonce, offer.clientNonce, offer.senderName, offer.authHmac)
                    if (!ok) {
                        serverRejectedWrongPin = true
                        TransferProtocol.writeOfferDecision(output, TransferProtocol.OfferDecision(false, "Invalid pairing code"))
                    }
                }
            }
            Socket("127.0.0.1", port).use { sock ->
                val input = DataInputStream(BufferedInputStream(sock.getInputStream()))
                val output = DataOutputStream(BufferedOutputStream(sock.getOutputStream()))
                val challenge = TransferProtocol.readServerChallenge(input)
                val clientNonce = TransferCrypto.generateNonce(16)
                val badHmac = TransferCrypto.computeAuthHmac(wrongPin, challenge.serverNonce, clientNonce, "Samsung Phone")
                TransferProtocol.writeClientOffer(
                    output,
                    TransferProtocol.ClientOffer(
                        senderName = "Samsung Phone",
                        senderDeviceType = DeviceType.MOBILE,
                        connectionMethod = ConnectionMethod.DIRECT_IP,
                        clientNonce = clientNonce,
                        authHmac = badHmac,
                        files = listOf(FileOfferItem(0, "clip.mp4", payload.size.toLong(), "video/mp4"))
                    )
                )
                val decision = TransferProtocol.readOfferDecision(input)
                assertFalse(decision.accepted)
            }
            rx.join(5000)
            assertTrue(serverRejectedWrongPin)
        }

        // 2. Valid PIN completes encrypted AES-256-GCM transfer with ConnectionMethod.DIRECT_IP
        var receivedBytes = ByteArray(0)
        var verifiedSha = false
        var receivedMethod: ConnectionMethod? = null
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val port = server.localPort
            val rx = thread {
                server.accept().use { client ->
                    val input = DataInputStream(BufferedInputStream(client.getInputStream(), 256 * 1024))
                    val output = DataOutputStream(BufferedOutputStream(client.getOutputStream(), 64 * 1024))
                    val serverNonce = TransferCrypto.generateNonce(16)
                    TransferProtocol.writeServerChallenge(
                        output,
                        TransferProtocol.ServerChallenge("Mi Box TV", DeviceType.TV, serverNonce, true)
                    )
                    val offer = TransferProtocol.readClientOffer(input)
                    receivedMethod = offer.connectionMethod
                    assertTrue(TransferCrypto.verifyAuthHmac(pin, serverNonce, offer.clientNonce, offer.senderName, offer.authHmac))
                    val key = TransferCrypto.deriveSessionKey(pin, serverNonce, offer.clientNonce)
                    TransferProtocol.writeOfferDecision(output, TransferProtocol.OfferDecision(true, "Accepted"))

                    assertEquals(TransferProtocol.TYPE_FILE_START, input.readByte())
                    val fileIdx = input.readInt()
                    input.readUTF()
                    input.readLong()

                    val outBuf = java.io.ByteArrayOutputStream()
                    val sha = MessageDigest.getInstance("SHA-256")
                    var remoteSha: ByteArray? = null
                    while (true) {
                        when (input.readByte()) {
                            TransferProtocol.TYPE_FILE_CHUNK -> {
                                val seq = input.readLong()
                                val len = input.readInt()
                                val enc = ByteArray(len).also { input.readFully(it) }
                                val dec = TransferCrypto.decryptChunk(key, fileIdx, seq, enc)
                                sha.update(dec)
                                outBuf.write(dec)
                            }
                            TransferProtocol.TYPE_FILE_EOF -> {
                                input.readInt()
                                val hLen = input.readInt()
                                remoteSha = ByteArray(hLen).also { input.readFully(it) }
                                break
                            }
                        }
                    }
                    receivedBytes = outBuf.toByteArray()
                    verifiedSha = MessageDigest.isEqual(sha.digest(), remoteSha)
                    TransferProtocol.writeFileAck(output, TransferProtocol.FileAck(fileIdx, verifiedSha, "OK"))
                }
            }
            Socket("127.0.0.1", port).use { sock ->
                val input = DataInputStream(BufferedInputStream(sock.getInputStream(), 64 * 1024))
                val output = DataOutputStream(BufferedOutputStream(sock.getOutputStream(), 256 * 1024))
                val challenge = TransferProtocol.readServerChallenge(input)
                val clientNonce = TransferCrypto.generateNonce(16)
                val hmac = TransferCrypto.computeAuthHmac(pin, challenge.serverNonce, clientNonce, "Samsung Phone")
                val key = TransferCrypto.deriveSessionKey(pin, challenge.serverNonce, clientNonce)
                TransferProtocol.writeClientOffer(
                    output,
                    TransferProtocol.ClientOffer(
                        senderName = "Samsung Phone",
                        senderDeviceType = DeviceType.MOBILE,
                        connectionMethod = ConnectionMethod.DIRECT_IP,
                        clientNonce = clientNonce,
                        authHmac = hmac,
                        files = listOf(FileOfferItem(0, "clip.mp4", payload.size.toLong(), "video/mp4"))
                    )
                )
                assertTrue(TransferProtocol.readOfferDecision(input).accepted)
                TransferProtocol.writeFileStart(output, 0, "clip.mp4", payload.size.toLong())
                var offset = 0
                var seq = 0L
                while (offset < payload.size) {
                    val chunkLen = minOf(TransferProtocol.CHUNK_SIZE_BYTES, payload.size - offset)
                    val slice = payload.copyOfRange(offset, offset + chunkLen)
                    val enc = TransferCrypto.encryptChunk(key, 0, seq, slice, slice.size)
                    TransferProtocol.writeFileChunk(output, seq, enc)
                    offset += chunkLen
                    seq++
                }
                TransferProtocol.writeFileEof(output, 0, expectedSha)
                assertTrue(TransferProtocol.readFileAck(input).ok)
            }
            rx.join(5000)
        }

        assertEquals(ConnectionMethod.DIRECT_IP, receivedMethod)
        assertTrue(verifiedSha)
        assertArrayEquals(payload, receivedBytes)
        println("DIRECT_IP | encrypted loopback transfer PASSED (wrong PIN rejected, SHA-256 verified)")
    }

    @Test
    fun benchmarkDirectIpLoopbackWithRealTempFileDiskWrite() {
        val totalBytes = 32L * 1024L * 1024L // 32 MB per chunk configuration
        val pattern = ByteArray(1024 * 1024) { idx -> ((idx * 31 + 17) and 0xFF).toByte() }
        val tempDir = Files.createTempDirectory("jaas_direct_ip_bench").toFile()

        data class BenchResult(
            val chunkLabel: String,
            val avgMBps: Double,
            val peakMBps: Double,
            val diskWriteMBps: Double,
            val elapsedMs: Long
        )

        fun runDiskBench(chunkLabel: String, chunkSize: Int): BenchResult {
            val serverNonce = TransferCrypto.generateNonce(16)
            val clientNonce = TransferCrypto.generateNonce(16)
            val key = TransferCrypto.deriveSessionKey("482910", serverNonce, clientNonce)
            val outFile = File(tempDir, "rx_${chunkLabel}.bin")

            var verified = false
            var diskWriteNs = 0L
            val windowMBps = mutableListOf<Double>()

            ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
                server.receiveBufferSize = 1024 * 1024
                val port = server.localPort
                val rx = thread {
                    server.accept().use { client ->
                        client.tcpNoDelay = true
                        client.receiveBufferSize = 1024 * 1024
                        val input = DataInputStream(BufferedInputStream(client.getInputStream(), 1024 * 1024))
                        val output = DataOutputStream(BufferedOutputStream(client.getOutputStream(), 64 * 1024))
                        val sha = MessageDigest.getInstance("SHA-256")
                        val payloadBuf = ByteArray(TransferProtocol.MAX_FRAME_PAYLOAD_BYTES)
                        val plainBuf = ByteArray(TransferProtocol.MAX_FRAME_PAYLOAD_BYTES)
                        val decCipher = TransferCrypto.newAesGcmCipher()
                        val nonceBuf = ByteArray(12)

                        var expectedHash: ByteArray? = null
                        var received = 0L
                        var winBytes = 0L
                        var winStartNs = System.nanoTime()

                        BufferedOutputStream(FileOutputStream(outFile), 1024 * 1024).use { fileOut ->
                            while (true) {
                                when (input.readByte()) {
                                    TransferProtocol.TYPE_FILE_CHUNK -> {
                                        val seq = input.readLong()
                                        val len = input.readInt()
                                        input.readFully(payloadBuf, 0, len)
                                        val pLen = TransferCrypto.decryptChunkInto(
                                            cipher = decCipher,
                                            sessionKey = key,
                                            fileIndex = 0,
                                            chunkSeq = seq,
                                            cipherData = payloadBuf,
                                            cipherLength = len,
                                            nonceBuffer = nonceBuf,
                                            outputBuffer = plainBuf
                                        )
                                        sha.update(plainBuf, 0, pLen)
                                        val wStart = System.nanoTime()
                                        fileOut.write(plainBuf, 0, pLen)
                                        diskWriteNs += (System.nanoTime() - wStart)
                                        received += pLen
                                        winBytes += pLen
                                        val nowNs = System.nanoTime()
                                        if (winBytes >= 4L * 1024L * 1024L) {
                                            val dtSec = (nowNs - winStartNs).coerceAtLeast(1L) / 1_000_000_000.0
                                            windowMBps.add((winBytes / (1024.0 * 1024.0)) / dtSec)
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
                            val fStart = System.nanoTime()
                            fileOut.flush()
                            diskWriteNs += (System.nanoTime() - fStart)
                        }
                        verified = (received == totalBytes) &&
                            outFile.length() == totalBytes &&
                            MessageDigest.isEqual(sha.digest(), expectedHash)
                        TransferProtocol.writeFileAck(output, TransferProtocol.FileAck(0, verified, "OK"))
                    }
                }

                val startNs = System.nanoTime()
                Socket(InetAddress.getLoopbackAddress(), port).use { sock ->
                    sock.tcpNoDelay = true
                    sock.sendBufferSize = 1024 * 1024
                    val input = DataInputStream(BufferedInputStream(sock.getInputStream(), 64 * 1024))
                    val output = DataOutputStream(BufferedOutputStream(sock.getOutputStream(), 1024 * 1024))
                    val sha = MessageDigest.getInstance("SHA-256")
                    val encBuf = ByteArray(chunkSize + 32)
                    val encCipher = TransferCrypto.newAesGcmCipher()
                    val nonceBuf = ByteArray(12)

                    var sent = 0L
                    var seq = 0L
                    while (sent < totalBytes) {
                        val toSend = minOf(chunkSize.toLong(), totalBytes - sent).toInt()
                        sha.update(pattern, 0, toSend)
                        val encLen = TransferCrypto.encryptChunkInto(
                            cipher = encCipher,
                            sessionKey = key,
                            fileIndex = 0,
                            chunkSeq = seq,
                            plainData = pattern,
                            plainLength = toSend,
                            nonceBuffer = nonceBuf,
                            outputBuffer = encBuf
                        )
                        TransferProtocol.writeFileChunk(output, seq, encBuf, encLen)
                        sent += toSend
                        seq++
                    }
                    TransferProtocol.writeFileEof(output, 0, sha.digest())
                    assertTrue("ACK failed for $chunkLabel", TransferProtocol.readFileAck(input).ok)
                }
                val elapsedNs = (System.nanoTime() - startNs).coerceAtLeast(1L)
                rx.join(15_000)
                assertTrue("SHA-256 / file size failed for $chunkLabel", verified)
                outFile.delete()

                val mb = totalBytes / (1024.0 * 1024.0)
                val avgMBps = mb / (elapsedNs / 1_000_000_000.0)
                val peakMBps = windowMBps.maxOrNull() ?: avgMBps
                val diskMBps = mb / (diskWriteNs.coerceAtLeast(1L) / 1_000_000_000.0)
                return BenchResult(chunkLabel, avgMBps, peakMBps, diskMBps, elapsedNs / 1_000_000L)
            }
        }

        try {
            // Warmup JIT
            runDiskBench("Warmup", 512 * 1024)

            val results = listOf(
                runDiskBench("64KB", 64 * 1024),
                runDiskBench("256KB", 256 * 1024),
                runDiskBench("512KB", 512 * 1024),
                runDiskBench("1MB", 1024 * 1024)
            )
            println("=== DIRECT IP LOOPBACK + TEMP-FILE DISK WRITE BENCHMARK (32 MB, AES-256-GCM + SHA-256) ===")
            results.forEach { r ->
                println(
                    String.format(
                        "DIRECT_IP_BENCH | chunk=%-5s | avg=%6.1f MB/s | peak=%6.1f MB/s | disk=%7.1f MB/s | time=%4dms",
                        r.chunkLabel, r.avgMBps, r.peakMBps, r.diskWriteMBps, r.elapsedMs
                    )
                )
                assertTrue(r.avgMBps > 0.0)
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun regressionDefaultConnectionMethodAndCapabilitiesAndNoBluetoothFallback() {
        val capsWithWifi = DeviceCapabilities(
            isAndroidTv = false,
            hasWifi = true,
            isWifiEnabled = true,
            hasWifiDirect = true,
            supportsLocalOnlyHotspot = true,
            hasBluetooth = true,
            isBluetoothEnabled = true,
            hasCamera = true,
            hasNfc = false,
            isNfcEnabled = false,
            hasNfcHce = false
        )
        val supported = capsWithWifi.supportedMethods()
        assertEquals("Default method must remain SAME_WIFI", ConnectionMethod.SAME_WIFI, supported.first())
        assertTrue("DIRECT_IP must be listed when Wi-Fi is available", ConnectionMethod.DIRECT_IP in supported)

        assertEquals(
            JaasShareViewModel.transportPriority(ConnectionMethod.SAME_WIFI),
            JaasShareViewModel.transportPriority(ConnectionMethod.DIRECT_IP)
        )
        assertTrue(
            JaasShareViewModel.transportPriority(ConnectionMethod.DIRECT_IP) >
                JaasShareViewModel.transportPriority(ConnectionMethod.BLUETOOTH)
        )

        val directIpTarget = DiscoveredDevice(
            id = "direct_192.168.1.45_54821",
            name = "Mi Box 4",
            deviceType = DeviceType.TV,
            connectionMethod = ConnectionMethod.DIRECT_IP,
            ipAddress = "192.168.1.45",
            port = 54821,
            isOnline = true
        )
        val resolved = JaasShareViewModel.resolvePreferredTargetDevice(directIpTarget, emptyList())
        assertEquals(ConnectionMethod.DIRECT_IP, resolved.connectionMethod)
        assertEquals("192.168.1.45", resolved.ipAddress)
    }
}
