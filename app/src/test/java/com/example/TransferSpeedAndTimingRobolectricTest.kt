package com.example

import android.content.Context
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.FormatUtils
import com.example.data.JaasShareDatabase
import com.example.data.TransferHistoryEntity
import com.example.data.TransferHistoryRepository
import com.example.model.ConnectionMethod
import com.example.model.DeviceType
import com.example.model.DiscoveredDevice
import com.example.model.FileTransferProgressItem
import com.example.model.SelectedFileItem
import com.example.model.TransferDirection
import com.example.model.TransferSessionState
import com.example.model.TransferStatus
import com.example.transfer.SocketTransferEngine
import com.example.transfer.TransferCrypto
import com.example.ui.screens.TransferHistoryScreen
import com.example.ui.screens.TransferProgressScreen
import com.example.viewmodel.JaasShareViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.SecureRandom
import javax.crypto.AEADBadTagException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TransferSpeedAndTimingRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `formatDuration formats seconds minutes and hours accurately`() {
        assertEquals("0 sec", FormatUtils.formatDuration(0L))
        assertEquals("< 1 sec", FormatUtils.formatDuration(450L))
        assertEquals("12 sec", FormatUtils.formatDuration(12_000L))
        assertEquals("1 min 25 sec", FormatUtils.formatDuration(85_000L))
        assertEquals("4 min 32 sec", FormatUtils.formatDuration(272_000L))
        assertEquals("1 hr 12 min 08 sec", FormatUtils.formatDuration(4_328_000L))
    }

    @Test
    fun `zero allocation decryptChunkInto matches encryptChunk and rejects tampering`() {
        val serverNonce = TransferCrypto.generateNonce(16)
        val clientNonce = TransferCrypto.generateNonce(16)
        val key = TransferCrypto.deriveSessionKey("654321", serverNonce, clientNonce)

        val rng = SecureRandom()
        val cipher = TransferCrypto.newAesGcmCipher()
        val nonceBuf = ByteArray(12)
        val outBuf = ByteArray(1024 * 1024)

        // Multi-chunk round-trip using reused Cipher and output buffer
        for (chunkSeq in 0L..4L) {
            val plainSize = if (chunkSeq == 4L) 12345 else 512 * 1024
            val plain = ByteArray(plainSize).also { rng.nextBytes(it) }
            val encrypted = TransferCrypto.encryptChunk(key, fileIndex = 0, chunkSeq = chunkSeq, plainData = plain, length = plainSize)

            val decryptedLen = TransferCrypto.decryptChunkInto(
                cipher = cipher,
                sessionKey = key,
                fileIndex = 0,
                chunkSeq = chunkSeq,
                cipherData = encrypted,
                cipherLength = encrypted.size,
                nonceBuffer = nonceBuf,
                outputBuffer = outBuf
            )
            assertEquals(plainSize, decryptedLen)
            assertArrayEquals(plain, outBuf.copyOf(decryptedLen))
        }

        // Tampered ciphertext MUST fail GCM authentication
        val sample = "Sensitive JAAS SHARE payload".toByteArray()
        val encrypted = TransferCrypto.encryptChunk(key, fileIndex = 1, chunkSeq = 0L, plainData = sample, length = sample.size)
        encrypted[encrypted.size - 1] = (encrypted[encrypted.size - 1].toInt() xor 0xFF).toByte()
        try {
            TransferCrypto.decryptChunkInto(
                cipher = cipher,
                sessionKey = key,
                fileIndex = 1,
                chunkSeq = 0L,
                cipherData = encrypted,
                cipherLength = encrypted.size,
                nonceBuffer = nonceBuf,
                outputBuffer = outBuf
            )
            fail("Expected AEADBadTagException on tampered ciphertext")
        } catch (_: AEADBadTagException) {
            // Expected — AES-256-GCM integrity preserved
        }
    }

    @Test
    fun `transport selection deduplicates and prefers Same Wi-Fi over Bluetooth for Android TV`() {
        val btTv = DiscoveredDevice(
            id = "bt_AA:BB:CC:DD:EE:FF",
            name = "Mi Box 4",
            deviceType = DeviceType.TV,
            connectionMethod = ConnectionMethod.BLUETOOTH,
            bluetoothAddress = "AA:BB:CC:DD:EE:FF",
            isOnline = true
        )
        val lanTv = DiscoveredDevice(
            id = "lan_192.168.1.45_54821",
            name = "Mi Box 4",
            deviceType = DeviceType.TV,
            connectionMethod = ConnectionMethod.SAME_WIFI,
            ipAddress = "192.168.1.45",
            port = 54821,
            isOnline = true
        )
        val btOnlySpeaker = DiscoveredDevice(
            id = "bt_11:22:33:44:55:66",
            name = "BT Only Peer",
            deviceType = DeviceType.MOBILE,
            connectionMethod = ConnectionMethod.BLUETOOTH,
            bluetoothAddress = "11:22:33:44:55:66",
            isOnline = true
        )

        val merged = JaasShareViewModel.mergeAndPrioritizeDevices(listOf(btTv, lanTv, btOnlySpeaker))
        assertEquals(2, merged.size)
        val resolvedTv = merged.first { it.name == "Mi Box 4" }
        assertEquals(ConnectionMethod.SAME_WIFI, resolvedTv.connectionMethod)
        assertEquals("192.168.1.45", resolvedTv.ipAddress)
        assertEquals("AA:BB:CC:DD:EE:FF", resolvedTv.bluetoothAddress)

        // Even if caller passes the Bluetooth entry, resolvePreferredTargetDevice upgrades to Same Wi-Fi
        val upgraded = JaasShareViewModel.resolvePreferredTargetDevice(btTv, listOf(lanTv))
        assertEquals(ConnectionMethod.SAME_WIFI, upgraded.connectionMethod)
        assertEquals("192.168.1.45", upgraded.ipAddress)

        // When no Wi-Fi peer exists, Bluetooth fallback remains intact
        val fallback = JaasShareViewModel.resolvePreferredTargetDevice(btOnlySpeaker, listOf(lanTv))
        assertEquals(ConnectionMethod.BLUETOOTH, fallback.connectionMethod)
    }

    @Test
    fun `loopback encrypted transfer to Android TV receiver verifies SHA256 timing and history`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, JaasShareDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val historyRepo = TransferHistoryRepository(db.transferHistoryDao())

        val tvEngine = SocketTransferEngine(context, historyRepo)
        val senderEngine = SocketTransferEngine(context, historyRepo)

        // Create a 1.6 MB multi-chunk test payload (3+ chunks at 512 KB)
        val sourceFile = File(context.cacheDir, "tv_test_video.mkv")
        val payloadBytes = ByteArray(1_600_000) { idx -> ((idx * 31 + 7) and 0xFF).toByte() }
        sourceFile.writeBytes(payloadBytes)

        // Stage into a custom file:// directory inside app external files so direct TV staging uses atomic rename
        val tvDestDir = File(context.filesDir, "tv_dest_test").apply {
            deleteRecursively()
            mkdirs()
        }
        val tvDestUri = Uri.fromFile(tvDestDir).toString()

        try {
            val port = tvEngine.startTcpReceiver(
                port = 0,
                deviceNameProvider = { "Mi Box 4" },
                deviceTypeProvider = { DeviceType.TV },
                encryptProvider = { true },
                customSaveFolderProvider = { tvDestUri },
                trustedDevicesProvider = { setOf("Samsung S24 Plus") },
                autoAcceptTrustedProvider = { true },
                notificationsEnabledProvider = { false }
            )
            val pin = tvEngine.pairingPin.value

            val selected = listOf(
                SelectedFileItem(
                    id = "file-1",
                    uri = Uri.fromFile(sourceFile),
                    name = "tv_test_video.mkv",
                    sizeBytes = payloadBytes.size.toLong(),
                    mimeType = "video/x-matroska"
                )
            )

            senderEngine.sendFilesViaTcp(
                files = selected,
                targetIp = "127.0.0.1",
                targetPort = port,
                pin = pin,
                senderName = "Samsung S24 Plus",
                senderDeviceType = DeviceType.MOBILE,
                peerNameHint = "Mi Box 4",
                peerDeviceTypeHint = DeviceType.TV,
                connectionMethod = ConnectionMethod.SAME_WIFI,
                notificationsEnabled = false
            )

            // Wait up to 10 seconds for both sender and TV receiver to complete
            val deadline = System.currentTimeMillis() + 10_000L
            while (System.currentTimeMillis() < deadline) {
                val s = senderEngine.sessionState.value.status
                val r = tvEngine.sessionState.value.status
                if (s == TransferStatus.COMPLETED && r == TransferStatus.COMPLETED) break
                if (s == TransferStatus.FAILED || r == TransferStatus.FAILED) {
                    fail("Transfer failed: sender=${senderEngine.sessionState.value.errorMessage}, receiver=${tvEngine.sessionState.value.errorMessage}")
                }
                Thread.sleep(25L)
            }

            val senderState = senderEngine.sessionState.value
            val receiverState = tvEngine.sessionState.value

            assertEquals(TransferStatus.COMPLETED, senderState.status)
            assertEquals(TransferStatus.COMPLETED, receiverState.status)
            assertEquals(payloadBytes.size.toLong(), receiverState.transferredBytes)
            assertTrue("Receiver activeDurationMillis should be > 0", receiverState.activeDurationMillis > 0L)
            assertTrue("Receiver averageSpeedBytesPerSec should be > 0", receiverState.averageSpeedBytesPerSec > 0L)
            assertTrue("Receiver peakSpeedBytesPerSec should be > 0", receiverState.peakSpeedBytesPerSec > 0L)
            assertTrue("Sender activeDurationMillis should be > 0", senderState.activeDurationMillis > 0L)
            assertTrue("Sender averageSpeedBytesPerSec should be > 0", senderState.averageSpeedBytesPerSec > 0L)
            assertTrue(
                "TV diagnostics summary should identify Android TV receiver",
                receiverState.diagnosticsSummary.contains("RECV[Android TV]")
            )

            // Verify the committed file exists in TV destination folder with exact bytes and no leftover .jaas.part
            val savedFile = File(tvDestDir, "tv_test_video.mkv")
            assertTrue("Committed file must exist at TV destination", savedFile.exists())
            assertArrayEquals(payloadBytes, savedFile.readBytes())
            val leftoverParts = tvDestDir.listFiles()?.filter { it.name.endsWith(".jaas.part") }.orEmpty()
            assertTrue("No .jaas.part files should remain after commit", leftoverParts.isEmpty())

            // Verify Room TransferHistoryEntity recorded duration and speed for both directions
            val history = historyRepo.allHistory.first()
            val receivedEntry = history.firstOrNull { it.direction == TransferDirection.RECEIVED.name }
            val sentEntry = history.firstOrNull { it.direction == TransferDirection.SENT.name }
            assertNotNull(receivedEntry)
            assertNotNull(sentEntry)
            assertTrue(receivedEntry!!.activeDurationMillis > 0L)
            assertTrue(receivedEntry.averageSpeedBps > 0L)
            assertTrue(receivedEntry.peakSpeedBps > 0L)
            assertTrue(receivedEntry.sha256Verified)
            assertTrue(sentEntry!!.activeDurationMillis > 0L)
            assertTrue(sentEntry.averageSpeedBps > 0L)
        } finally {
            tvEngine.stopTcpReceiver()
            sourceFile.delete()
            tvDestDir.deleteRecursively()
            db.close()
        }
    }

    @Test
    fun `TransferProgressScreen shows Time Left while active and Total Time plus Avg Speed when completed`() {
        val activeSession = TransferSessionState(
            sessionId = "s-active",
            direction = TransferDirection.SENT,
            status = TransferStatus.TRANSFERRING,
            peerName = "Mi Box 4",
            peerDeviceType = DeviceType.TV,
            connectionMethod = ConnectionMethod.SAME_WIFI,
            totalBytes = 100_000_000L,
            transferredBytes = 50_000_000L,
            speedBytesPerSec = 10_000_000L,
            etaSeconds = 5L,
            statusMessage = "Sending movie.mkv (1/1)"
        )

        var currentSession = activeSession
        val sessionState = androidx.compose.runtime.mutableStateOf(activeSession)

        composeTestRule.setContent {
            MaterialTheme {
                TransferProgressScreen(
                    session = sessionState.value,
                    queuedTransfers = emptyList(),
                    onCancel = {},
                    onRetry = {},
                    onOpenFile = { _, _, _ -> },
                    onShareFile = { _, _, _ -> },
                    onRemoveQueued = {},
                    onDone = {},
                    onNavigateBack = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        // Active transfer shows Transport Badge, Time Left, and ETA
        composeTestRule.onNodeWithTag("transfer_transport_badge").assertIsDisplayed()
        composeTestRule.onNodeWithText("Same Wi-Fi", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("transfer_time_metric_label").assertTextEquals("Time Left")
        composeTestRule.onNodeWithTag("transfer_time_metric_value").assertTextEquals("5s")

        // Switch to COMPLETED state
        currentSession = activeSession.copy(
            status = TransferStatus.COMPLETED,
            transferredBytes = 100_000_000L,
            speedBytesPerSec = 12_500_000L,
            averageSpeedBytesPerSec = 12_500_000L,
            peakSpeedBytesPerSec = 18_000_000L,
            activeDurationMillis = 85_000L, // 1 min 25 sec
            totalElapsedMillis = 85_000L,
            etaSeconds = 0L,
            statusMessage = "Transfer completed",
            files = listOf(
                FileTransferProgressItem(
                    index = 0,
                    fileName = "movie.mkv",
                    mimeType = "video/x-matroska",
                    totalBytes = 100_000_000L,
                    transferredBytes = 100_000_000L,
                    status = TransferStatus.COMPLETED,
                    sha256Verified = true,
                    activeDurationMillis = 85_000L,
                    averageSpeedBytesPerSec = 12_500_000L
                )
            )
        )
        sessionState.value = currentSession
        composeTestRule.waitForIdle()

        // Completed transfer replaces Time Left with Total Time and shows formatted duration + Avg/Peak Speed
        composeTestRule.onNodeWithTag("transfer_time_metric_label").assertTextEquals("Total Time")
        composeTestRule.onNodeWithTag("transfer_time_metric_value").assertTextEquals("1 min 25 sec")
        composeTestRule.onNodeWithTag("transfer_avg_speed_value").assertIsDisplayed()
        composeTestRule.onNodeWithTag("transfer_peak_speed_value").assertIsDisplayed()
        composeTestRule.onNodeWithTag("transfer_speed_text").assertTextContains("Avg", substring = true)
        composeTestRule.onNodeWithText("100%").assertIsDisplayed()
        composeTestRule.onNodeWithTag("transfer_done_button").assertIsDisplayed()
    }

    @Test
    fun `TransferHistoryScreen displays recorded duration and average speed`() {
        val sampleEntry = TransferHistoryEntity(
            id = 1L,
            fileName = "4K_Demo.mkv",
            fileSizeBytes = 1_500_000_000L,
            mimeType = "video/x-matroska",
            direction = TransferDirection.RECEIVED.name,
            peerName = "Samsung S24 Plus",
            peerDeviceType = DeviceType.MOBILE.name,
            connectionMethod = ConnectionMethod.SAME_WIFI.displayName,
            status = TransferStatus.COMPLETED.name,
            sha256Hex = "abcdef1234567890",
            sha256Verified = true,
            encrypted = true,
            savedUri = "content://example/4K_Demo.mkv",
            averageSpeedBps = 15_000_000L,
            activeDurationMillis = 272_000L, // 4 min 32 sec
            totalDurationMillis = 272_000L,
            peakSpeedBps = 22_000_000L
        )

        composeTestRule.setContent {
            MaterialTheme {
                TransferHistoryScreen(
                    history = listOf(sampleEntry),
                    onOpenFile = { _, _, _ -> },
                    onShareFile = { _, _, _ -> },
                    onDeleteItem = {},
                    onDeleteFileAndItem = {},
                    onClearHistory = {},
                    onNavigateBack = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("4K_Demo.mkv").assertIsDisplayed()
        composeTestRule.onNodeWithText("4 min 32 sec", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("/s", substring = true).assertIsDisplayed()
    }
}
