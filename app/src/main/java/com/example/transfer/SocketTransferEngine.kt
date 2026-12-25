package com.example.transfer

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import com.example.connectivity.DirectIpTransferManager
import com.example.data.FileStorageHelper
import com.example.data.FormatUtils
import com.example.data.ImagePrivacyHelper
import com.example.data.TransferHistoryEntity
import com.example.data.TransferHistoryRepository
import com.example.model.ConnectionMethod
import com.example.model.DeviceType
import com.example.model.FileOfferItem
import com.example.model.FileTransferProgressItem
import com.example.model.IncomingTransferRequest
import com.example.model.RetryTransferRequest
import com.example.model.SelectedFileItem
import com.example.model.TransferDirection
import com.example.model.TransferSessionState
import com.example.model.TransferStatus
import com.example.model.VisibilityMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.spec.SecretKeySpec

class SocketTransferEngine(
    private val context: Context,
    private val historyRepository: TransferHistoryRepository
) {
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val resumeStore = ResumeCheckpointStore(context)

    private val _sessionState = MutableStateFlow(TransferSessionState())
    val sessionState: StateFlow<TransferSessionState> = _sessionState.asStateFlow()

    private val _incomingRequest = MutableStateFlow<IncomingTransferRequest?>(null)
    val incomingRequest: StateFlow<IncomingTransferRequest?> = _incomingRequest.asStateFlow()

    private val _isReceiverRunning = MutableStateFlow(false)
    val isReceiverRunning: StateFlow<Boolean> = _isReceiverRunning.asStateFlow()

    private val _activePort = MutableStateFlow(54821)
    val activePort: StateFlow<Int> = _activePort.asStateFlow()

    private val _pairingPin = MutableStateFlow(TransferCrypto.generatePairingPin())
    val pairingPin: StateFlow<String> = _pairingPin.asStateFlow()

    private var serverSocket: ServerSocket? = null
    private var serverAcceptJob: Job? = null
    private var activeTransferJob: Job? = null
    private val activeConnectionCloseable = AtomicReference<Closeable?>(null)

    private var pendingApprovalDeferred: CompletableDeferred<Boolean>? = null
    private var lastRetryRequest: RetryTransferRequest? = null
    private val notificationUpdateInFlight = AtomicBoolean(false)

    private class NonRetryableTransferException(message: String) : IOException(message)

    companion object {
        private const val PERF_LOG_TAG = "JaasTransferPerf"
        private const val UI_PROGRESS_THROTTLE_MS = 500L
        private const val SPEED_WINDOW_MS = 500L
        private const val SOCKET_BUFFER_BYTES = 1024 * 1024 // 1 MB TCP send/receive window across Mobile, Tablet, TV
        private const val STREAM_IN_BUFFER_BYTES = 512 * 1024 // Matches 512 KB chunk frame size
        private const val STREAM_OUT_BUFFER_BYTES = 1024 * 1024 // 1 MB output buffer prevents 13B header TCP splits
        private const val TV_FILE_OUT_BUFFER_BYTES = 1024 * 1024 // 1 MB sequential disk write buffer
        private const val MOBILE_FILE_OUT_BUFFER_BYTES = 512 * 1024 // 512 KB sequential disk write buffer
        private const val TV_WRITER_POOL_SLOTS = 4 // Bounded ~4 MB in-flight write queue for low-RAM TVs
        private const val CHECKPOINT_INTERVAL_BYTES = 4L * 1024L * 1024L // Persist verified resume checkpoint every 4 MB
        private const val MAX_RECONNECT_ATTEMPTS = 3
        private val RECONNECT_BACKOFF_MS = longArrayOf(2000L, 4000L, 6000L)
    }

    private class PooledChunk(
        val buffer: ByteArray,
        var length: Int = 0
    )

    init {
        FileStorageHelper.cleanupStalePartFiles(context, resumeStore.activePartFilePaths())
    }

    /**
     * Reads up to [maxBytes] from [input], coalescing short partial reads (common on Android ContentResolver)
     * into full chunk frames to avoid fragmenting AES-GCM and TCP framing overhead.
     */
    private fun readFullyUpTo(input: InputStream, buffer: ByteArray, maxBytes: Int = buffer.size): Int {
        var total = 0
        while (total < maxBytes) {
            val n = input.read(buffer, total, maxBytes - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun postProgressNotificationAsync(
        enabled: Boolean,
        title: String,
        text: String,
        progressPercent: Int
    ) {
        if (!enabled) return
        if (!notificationUpdateInFlight.compareAndSet(false, true)) return
        engineScope.launch(Dispatchers.Default) {
            try {
                TransferForegroundService.updateProgress(
                    context = context,
                    title = title,
                    text = text,
                    progressPercent = progressPercent
                )
            } finally {
                notificationUpdateInFlight.set(false)
            }
        }
    }

    private fun computeAverageSpeedBps(bytes: Long, activeDurationMs: Long): Long {
        if (bytes <= 0L) return 0L
        val safeMs = activeDurationMs.coerceAtLeast(1L)
        return ((bytes.toDouble() * 1000.0) / safeMs.toDouble()).toLong().coerceAtLeast(0L)
    }

    fun regeneratePin(): String {
        val next = TransferCrypto.generatePairingPin()
        _pairingPin.value = next
        return next
    }

    fun startTcpReceiver(
        port: Int,
        deviceNameProvider: () -> String,
        deviceTypeProvider: () -> DeviceType,
        encryptProvider: () -> Boolean,
        customSaveFolderProvider: () -> String?,
        visibilityModeProvider: () -> VisibilityMode = { VisibilityMode.EVERYONE_NEARBY },
        trustedDevicesProvider: () -> Set<String> = { emptySet() },
        trustedDevicePinsProvider: () -> Map<String, String> = { emptyMap() },
        autoAcceptTrustedProvider: () -> Boolean = { true },
        notificationsEnabledProvider: () -> Boolean = { true }
    ): Int {
        if (_isReceiverRunning.value && serverSocket?.isClosed == false) {
            return _activePort.value
        }
        serverAcceptJob?.cancel()
        serverAcceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null

        val rcvBufSize = SOCKET_BUFFER_BYTES

        val boundSocket = runCatching {
            ServerSocket().apply {
                reuseAddress = true
                receiveBufferSize = rcvBufSize
                bind(InetSocketAddress(port))
            }
        }.getOrElse {
            ServerSocket().apply {
                reuseAddress = true
                receiveBufferSize = rcvBufSize
                bind(InetSocketAddress(0))
            }
        }

        serverSocket = boundSocket
        _activePort.value = boundSocket.localPort
        _isReceiverRunning.value = true
        // Always keep Receiver Mode in a foreground service so Android 12-15+ does not freeze incoming sockets when screen is off
        TransferForegroundService.startReceiverNotification(context, deviceNameProvider(), boundSocket.localPort)

        serverAcceptJob = engineScope.launch {
            try {
                while (isActive && !boundSocket.isClosed) {
                    val client = try {
                        boundSocket.accept()
                    } catch (_: IOException) {
                        break
                    }
                    val currentIsTv = deviceTypeProvider() == DeviceType.TV
                    client.tcpNoDelay = true
                    client.keepAlive = true
                    client.soTimeout = if (currentIsTv) 60_000 else 45_000
                    runCatching {
                        client.receiveBufferSize = SOCKET_BUFFER_BYTES
                        client.sendBufferSize = SOCKET_BUFFER_BYTES
                    }
                    val remoteHost = client.inetAddress?.hostAddress ?: "Local Peer"

                    if (activeTransferJob?.isActive == true) {
                        runCatching {
                            val out = DataOutputStream(BufferedOutputStream(client.getOutputStream()))
                            TransferProtocol.writeAbort(out, "Receiver is currently busy with another transfer")
                            client.close()
                        }
                        continue
                    }

                    activeTransferJob = launch {
                        handleIncomingStream(
                            inputStream = client.getInputStream(),
                            outputStream = client.getOutputStream(),
                            closeable = client,
                            remoteAddress = remoteHost,
                            fallbackMethod = ConnectionMethod.SAME_WIFI,
                            receiverName = deviceNameProvider(),
                            receiverDeviceType = deviceTypeProvider(),
                            encryptEnabled = encryptProvider(),
                            customSaveFolderUri = customSaveFolderProvider(),
                            visibilityMode = visibilityModeProvider(),
                            trustedDevices = trustedDevicesProvider(),
                            trustedDevicePins = trustedDevicePinsProvider(),
                            autoAcceptTrusted = autoAcceptTrustedProvider(),
                            notificationsEnabled = notificationsEnabledProvider()
                        )
                    }
                }
            } finally {
                _isReceiverRunning.value = false
            }
        }
        return boundSocket.localPort
    }

    fun stopTcpReceiver() {
        serverAcceptJob?.cancel()
        serverAcceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        _isReceiverRunning.value = false
        if (_sessionState.value.status !in activeTransferStatuses()) {
            TransferForegroundService.stop(context)
        }
    }

    fun respondToIncomingRequest(approved: Boolean) {
        pendingApprovalDeferred?.complete(approved)
        pendingApprovalDeferred = null
        _incomingRequest.value = null
    }

    fun cancelActiveTransfer() {
        pendingApprovalDeferred?.complete(false)
        pendingApprovalDeferred = null
        _incomingRequest.value = null
        val closeable = activeConnectionCloseable.getAndSet(null)
        runCatching { closeable?.close() }
        activeTransferJob?.cancel()
        activeTransferJob = null

        val current = _sessionState.value
        if (current.status in activeTransferStatuses()) {
            _sessionState.value = current.copy(
                status = TransferStatus.CANCELLED,
                speedBytesPerSec = 0L,
                etaSeconds = 0L,
                statusMessage = "Transfer cancelled",
                canRetry = current.direction == TransferDirection.SENT && lastRetryRequest != null
            )
            if (!_isReceiverRunning.value) {
                TransferForegroundService.stop(context)
            }
        }
    }

    fun resetSessionToIdle() {
        if (_sessionState.value.status !in activeTransferStatuses()) {
            _sessionState.value = TransferSessionState()
        }
    }

    fun sendFilesViaTcp(
        files: List<SelectedFileItem>,
        targetIp: String,
        targetPort: Int,
        pin: String,
        senderName: String,
        senderDeviceType: DeviceType,
        peerNameHint: String,
        peerDeviceTypeHint: DeviceType,
        connectionMethod: ConnectionMethod,
        removeLocationMetadata: Boolean = false,
        notificationsEnabled: Boolean = true,
        onHandshakeAuthenticated: ((String, String) -> Unit)? = null
    ) {
        if (files.isEmpty()) return
        lastRetryRequest = RetryTransferRequest(
            files = files,
            targetIp = targetIp,
            targetPort = targetPort,
            targetBluetoothAddress = null,
            peerName = peerNameHint,
            peerDeviceType = peerDeviceTypeHint,
            pin = pin,
            connectionMethod = connectionMethod
        )

        activeTransferJob?.cancel()
        activeTransferJob = engineScope.launch {
            val completedOriginalIndices = mutableSetOf<Int>()
            val completedProgressByIndex = mutableMapOf<Int, FileTransferProgressItem>()
            var sessionStartElapsedMs = 0L
            var sessionStartWallMs = 0L
            var accumulatedPausedMs = 0L
            var reconnectAttempt = 0

            try {
                updateConnectingState(files, peerNameHint, peerDeviceTypeHint, connectionMethod, "Connecting to $peerNameHint…")
                // Start foreground service before connecting so locking the screen immediately after tapping Send keeps transfer alive
                TransferForegroundService.startTransferNotification(
                    context = context,
                    title = "Sending to $peerNameHint",
                    text = "Connecting to send ${files.size} file(s)…",
                    progressPercent = 0
                )

                while (true) {
                    currentCoroutineContext().ensureActive()
                    val socket = Socket()
                    activeConnectionCloseable.set(socket)
                    try {
                        socket.tcpNoDelay = true
                        socket.keepAlive = true
                        socket.soTimeout = 45_000
                        runCatching {
                            socket.sendBufferSize = SOCKET_BUFFER_BYTES
                            socket.receiveBufferSize = SOCKET_BUFFER_BYTES
                        }
                        socket.connect(InetSocketAddress(targetIp, targetPort), 12_000)

                        sendOverStream(
                            inputStream = socket.getInputStream(),
                            outputStream = socket.getOutputStream(),
                            closeable = socket,
                            allFiles = files,
                            completedOriginalIndices = completedOriginalIndices,
                            completedProgressByIndex = completedProgressByIndex,
                            existingSessionStartElapsedMs = sessionStartElapsedMs,
                            existingSessionStartWallMs = sessionStartWallMs,
                            accumulatedPausedMs = accumulatedPausedMs,
                            onSessionStarted = { startElapsed, startWall ->
                                if (sessionStartElapsedMs == 0L) {
                                    sessionStartElapsedMs = startElapsed
                                    sessionStartWallMs = startWall
                                }
                            },
                            pin = pin,
                            senderName = senderName,
                            senderDeviceType = senderDeviceType,
                            peerNameHint = peerNameHint,
                            peerDeviceTypeHint = peerDeviceTypeHint,
                            connectionMethod = connectionMethod,
                            removeLocationMetadata = removeLocationMetadata,
                            notificationsEnabled = notificationsEnabled,
                            onHandshakeAuthenticated = onHandshakeAuthenticated
                        )
                        // Completed cleanly
                        break
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: NonRetryableTransferException) {
                        throw e
                    } catch (e: IOException) {
                        activeConnectionCloseable.compareAndSet(socket, null)
                        runCatching { socket.close() }
                        val canReconnect = reconnectAttempt < MAX_RECONNECT_ATTEMPTS &&
                            sessionStartElapsedMs > 0L
                        if (!canReconnect) {
                            throw e
                        }
                        reconnectAttempt++
                        val backoffMs = RECONNECT_BACKOFF_MS.getOrElse(reconnectAttempt - 1) { 6000L }
                        val pauseStartElapsed = SystemClock.elapsedRealtime()
                        Log.w(PERF_LOG_TAG, "Transient network drop (${e.message}); reconnecting attempt $reconnectAttempt/$MAX_RECONNECT_ATTEMPTS in ${backoffMs}ms")
                        _sessionState.value = _sessionState.value.copy(
                            status = TransferStatus.CONNECTING,
                            isReconnecting = true,
                            reconnectAttempt = reconnectAttempt,
                            speedBytesPerSec = 0L,
                            statusMessage = "Connection interrupted • Reconnecting ($reconnectAttempt/$MAX_RECONNECT_ATTEMPTS)…"
                        )
                        postProgressNotificationAsync(
                            enabled = true,
                            title = "Reconnecting to $peerNameHint ($reconnectAttempt/$MAX_RECONNECT_ATTEMPTS)",
                            text = "Connection interrupted • Resuming transfer automatically…",
                            progressPercent = (_sessionState.value.overallProgress * 100f).toInt().coerceIn(0, 100)
                        )
                        delay(backoffMs)
                        accumulatedPausedMs += (SystemClock.elapsedRealtime() - pauseStartElapsed).coerceAtLeast(0L)
                    } finally {
                        activeConnectionCloseable.compareAndSet(socket, null)
                        runCatching { socket.close() }
                    }
                }
            } catch (e: CancellationException) {
                handleSendCancelled(files, peerNameHint, peerDeviceTypeHint, connectionMethod)
            } catch (e: Exception) {
                val friendlyError = if (connectionMethod == ConnectionMethod.DIRECT_IP) {
                    DirectIpTransferManager.classifyConnectionError(e, targetIp, targetPort).second
                } else {
                    e.message ?: "Connection failed"
                }
                handleSendFailure(files, peerNameHint, peerDeviceTypeHint, connectionMethod, friendlyError)
            } finally {
                if (!_isReceiverRunning.value) TransferForegroundService.stop(context)
            }
        }
    }

    fun sendFilesViaCustomStream(
        files: List<SelectedFileItem>,
        pin: String,
        senderName: String,
        senderDeviceType: DeviceType,
        peerNameHint: String,
        peerDeviceTypeHint: DeviceType,
        bluetoothAddress: String,
        streamConnector: suspend () -> Triple<InputStream, OutputStream, Closeable>
    ) {
        if (files.isEmpty()) return
        lastRetryRequest = RetryTransferRequest(
            files = files,
            targetIp = null,
            targetPort = 0,
            targetBluetoothAddress = bluetoothAddress,
            peerName = peerNameHint,
            peerDeviceType = peerDeviceTypeHint,
            pin = pin,
            connectionMethod = ConnectionMethod.BLUETOOTH
        )

        activeTransferJob?.cancel()
        activeTransferJob = engineScope.launch {
            var closeable: Closeable? = null
            try {
                updateConnectingState(
                    files,
                    peerNameHint,
                    peerDeviceTypeHint,
                    ConnectionMethod.BLUETOOTH,
                    "Connecting via Bluetooth RFCOMM…"
                )
                val (input, output, conn) = streamConnector()
                closeable = conn
                activeConnectionCloseable.set(conn)
                sendOverStream(
                    inputStream = input,
                    outputStream = output,
                    closeable = conn,
                    files = files,
                    pin = pin,
                    senderName = senderName,
                    senderDeviceType = senderDeviceType,
                    peerNameHint = peerNameHint,
                    peerDeviceTypeHint = peerDeviceTypeHint,
                    connectionMethod = ConnectionMethod.BLUETOOTH
                )
            } catch (e: CancellationException) {
                handleSendCancelled(files, peerNameHint, peerDeviceTypeHint, ConnectionMethod.BLUETOOTH)
            } catch (e: Exception) {
                handleSendFailure(
                    files,
                    peerNameHint,
                    peerDeviceTypeHint,
                    ConnectionMethod.BLUETOOTH,
                    e.message ?: "Bluetooth connection failed"
                )
            } finally {
                if (closeable != null) {
                    activeConnectionCloseable.compareAndSet(closeable, null)
                    runCatching { closeable.close() }
                }
                if (!_isReceiverRunning.value) TransferForegroundService.stop(context)
            }
        }
    }

    fun retryLastTransfer(
        senderName: String,
        senderDeviceType: DeviceType,
        bluetoothConnector: ((String) -> Triple<InputStream, OutputStream, Closeable>)? = null
    ): Boolean {
        val req = lastRetryRequest ?: return false
        return if (req.connectionMethod == ConnectionMethod.BLUETOOTH && req.targetBluetoothAddress != null && bluetoothConnector != null) {
            sendFilesViaCustomStream(
                files = req.files,
                pin = req.pin,
                senderName = senderName,
                senderDeviceType = senderDeviceType,
                peerNameHint = req.peerName,
                peerDeviceTypeHint = req.peerDeviceType,
                bluetoothAddress = req.targetBluetoothAddress,
                streamConnector = { withContext(Dispatchers.IO) { bluetoothConnector(req.targetBluetoothAddress) } }
            )
            true
        } else if (!req.targetIp.isNullOrBlank()) {
            sendFilesViaTcp(
                files = req.files,
                targetIp = req.targetIp,
                targetPort = req.targetPort,
                pin = req.pin,
                senderName = senderName,
                senderDeviceType = senderDeviceType,
                peerNameHint = req.peerName,
                peerDeviceTypeHint = req.peerDeviceType,
                connectionMethod = req.connectionMethod
            )
            true
        } else {
            false
        }
    }

    fun handleIncomingBluetoothConnection(
        inputStream: InputStream,
        outputStream: OutputStream,
        closeable: Closeable,
        remoteAddress: String,
        receiverName: String,
        receiverDeviceType: DeviceType,
        encryptEnabled: Boolean,
        customSaveFolderUri: String?,
        visibilityMode: VisibilityMode = VisibilityMode.EVERYONE_NEARBY,
        trustedDevices: Set<String> = emptySet(),
        trustedDevicePins: Map<String, String> = emptyMap(),
        autoAcceptTrusted: Boolean = true,
        notificationsEnabled: Boolean = true
    ) {
        if (activeTransferJob?.isActive == true) {
            runCatching {
                TransferProtocol.writeAbort(DataOutputStream(outputStream), "Receiver is busy")
                closeable.close()
            }
            return
        }
        activeTransferJob = engineScope.launch {
            handleIncomingStream(
                inputStream = inputStream,
                outputStream = outputStream,
                closeable = closeable,
                remoteAddress = remoteAddress,
                fallbackMethod = ConnectionMethod.BLUETOOTH,
                receiverName = receiverName,
                receiverDeviceType = receiverDeviceType,
                encryptEnabled = encryptEnabled,
                customSaveFolderUri = customSaveFolderUri,
                visibilityMode = visibilityMode,
                trustedDevices = trustedDevices,
                trustedDevicePins = trustedDevicePins,
                autoAcceptTrusted = autoAcceptTrusted,
                notificationsEnabled = notificationsEnabled
            )
        }
    }

    private suspend fun sendOverStream(
        inputStream: InputStream,
        outputStream: OutputStream,
        closeable: Closeable,
        files: List<SelectedFileItem>,
        pin: String,
        senderName: String,
        senderDeviceType: DeviceType,
        peerNameHint: String,
        peerDeviceTypeHint: DeviceType,
        connectionMethod: ConnectionMethod,
        removeLocationMetadata: Boolean = false,
        notificationsEnabled: Boolean = true,
        onHandshakeAuthenticated: ((String, String) -> Unit)? = null
    ) {
        sendOverStream(
            inputStream = inputStream,
            outputStream = outputStream,
            closeable = closeable,
            allFiles = files,
            completedOriginalIndices = mutableSetOf(),
            completedProgressByIndex = mutableMapOf(),
            existingSessionStartElapsedMs = 0L,
            existingSessionStartWallMs = 0L,
            accumulatedPausedMs = 0L,
            onSessionStarted = null,
            pin = pin,
            senderName = senderName,
            senderDeviceType = senderDeviceType,
            peerNameHint = peerNameHint,
            peerDeviceTypeHint = peerDeviceTypeHint,
            connectionMethod = connectionMethod,
            removeLocationMetadata = removeLocationMetadata,
            notificationsEnabled = notificationsEnabled,
            onHandshakeAuthenticated = onHandshakeAuthenticated
        )
    }

    private suspend fun sendOverStream(
        inputStream: InputStream,
        outputStream: OutputStream,
        closeable: Closeable,
        allFiles: List<SelectedFileItem>,
        completedOriginalIndices: MutableSet<Int>,
        completedProgressByIndex: MutableMap<Int, FileTransferProgressItem>,
        existingSessionStartElapsedMs: Long,
        existingSessionStartWallMs: Long,
        accumulatedPausedMs: Long,
        onSessionStarted: ((Long, Long) -> Unit)?,
        pin: String,
        senderName: String,
        senderDeviceType: DeviceType,
        peerNameHint: String,
        peerDeviceTypeHint: DeviceType,
        connectionMethod: ConnectionMethod,
        removeLocationMetadata: Boolean = false,
        notificationsEnabled: Boolean = true,
        onHandshakeAuthenticated: ((String, String) -> Unit)? = null
    ) {
        val dataIn = DataInputStream(BufferedInputStream(inputStream, 256 * 1024))
        val dataOut = DataOutputStream(BufferedOutputStream(outputStream, STREAM_OUT_BUFFER_BYTES))

        val pendingEntries = allFiles.mapIndexedNotNull { origIdx, item ->
            if (origIdx in completedOriginalIndices) null else origIdx to item
        }
        if (pendingEntries.isEmpty()) return

        val challenge = TransferProtocol.readServerChallenge(dataIn)
        val peerName = challenge.receiverName.ifBlank { peerNameHint }
        val peerType = challenge.receiverDeviceType

        val clientNonce = TransferCrypto.generateNonce(16)
        val authHmac = TransferCrypto.computeAuthHmac(pin, challenge.serverNonce, clientNonce, senderName)
        val sessionKey = TransferCrypto.deriveSessionKey(pin, challenge.serverNonce, clientNonce)

        val offerFiles = pendingEntries.mapIndexed { wireIdx, (_, file) ->
            FileOfferItem(
                index = wireIdx,
                name = FileStorageHelper.sanitizeFileName(file.name),
                sizeBytes = file.sizeBytes,
                mimeType = file.mimeType,
                relativePath = FileStorageHelper.sanitizeRelativePath(file.relativePath)
            )
        }
        TransferProtocol.writeClientOffer(
            dataOut,
            TransferProtocol.ClientOffer(
                senderName = senderName,
                senderDeviceType = senderDeviceType,
                connectionMethod = connectionMethod,
                clientNonce = clientNonce,
                authHmac = authHmac,
                files = offerFiles
            )
        )

        _sessionState.value = _sessionState.value.copy(
            status = TransferStatus.AWAITING_APPROVAL,
            isReconnecting = false,
            peerName = peerName,
            peerDeviceType = peerType,
            encrypted = challenge.encryptEnabled,
            statusMessage = if (completedOriginalIndices.isNotEmpty() || existingSessionStartElapsedMs > 0L) {
                "Resuming transfer with $peerName…"
            } else {
                "Waiting for receiver"
            }
        )

        val decision = TransferProtocol.readOfferDecision(dataIn)
        if (!decision.accepted) {
            _sessionState.value = _sessionState.value.copy(
                status = TransferStatus.REJECTED,
                isReconnecting = false,
                statusMessage = decision.reason.ifBlank { "Transfer rejected by receiver" },
                errorMessage = decision.reason.ifBlank { "Transfer rejected by receiver" },
                canRetry = true
            )
            return
        }
        onHandshakeAuthenticated?.invoke(peerName, pin)

        val totalBatchBytes = allFiles.sumOf { it.sizeBytes }
        var cumulativeTransferred = allFiles.mapIndexed { idx, item ->
            if (idx in completedOriginalIndices) item.sizeBytes else 0L
        }.sum()
        // Monotonic clock starts AFTER handshake and receiver approval when real data transfer begins
        val sessionStartElapsedMs = if (existingSessionStartElapsedMs > 0L) {
            existingSessionStartElapsedMs
        } else {
            SystemClock.elapsedRealtime()
        }
        val sessionStartWallMs = if (existingSessionStartWallMs > 0L) {
            existingSessionStartWallMs
        } else {
            System.currentTimeMillis()
        }
        onSessionStarted?.invoke(sessionStartElapsedMs, sessionStartWallMs)

        var lastUiUpdateElapsedMs = 0L
        var lastWindowElapsedMs = SystemClock.elapsedRealtime()
        var lastWindowBytes = cumulativeTransferred
        var currentSpeedBps = 0L
        var peakSpeedBps = _sessionState.value.peakSpeedBytesPerSec
        var minSpeedBps = if (_sessionState.value.minSpeedBytesPerSec > 0L) {
            _sessionState.value.minSpeedBytesPerSec
        } else {
            Long.MAX_VALUE
        }
        var totalResumedBytes = _sessionState.value.resumedFromBytes

        val progressList = allFiles.mapIndexed { idx, f ->
            completedProgressByIndex[idx] ?: FileTransferProgressItem(
                index = idx,
                fileName = f.name,
                mimeType = f.mimeType,
                totalBytes = f.sizeBytes,
                transferredBytes = 0L,
                status = TransferStatus.TRANSFERRING,
                relativePath = f.relativePath
            )
        }.toMutableList()

        _sessionState.value = _sessionState.value.copy(
            status = TransferStatus.TRANSFERRING,
            isReconnecting = false,
            files = progressList.toList(),
            totalBytes = totalBatchBytes,
            transferredBytes = cumulativeTransferred,
            speedBytesPerSec = 0L,
            averageSpeedBytesPerSec = 0L,
            peakSpeedBytesPerSec = peakSpeedBps,
            transferStartWallMs = sessionStartWallMs,
            transferEndWallMs = 0L,
            pausedDurationMillis = accumulatedPausedMs,
            statusMessage = "Sending ${allFiles.size} file(s) to $peerName"
        )

        // Always keep active outgoing transfer in Foreground Service + WakeLock/WifiLock even when screen is off
        TransferForegroundService.startTransferNotification(
            context,
            title = "Sending to $peerName (${if (totalBatchBytes > 0L) ((cumulativeTransferred * 100L) / totalBatchBytes).toInt().coerceIn(0, 100) else 0}%)",
            text = "Sending ${allFiles.size} file(s)…",
            progressPercent = if (totalBatchBytes > 0L) ((cumulativeTransferred * 100L) / totalBatchBytes).toInt().coerceIn(0, 100) else 0
        )

        // Pre-allocate reusable sender buffers + single AES-GCM Cipher (zero per-chunk GC allocations)
        val chunkSize = TransferProtocol.CHUNK_SIZE_BYTES
        val readBuffer = ByteArray(chunkSize)
        val encryptedBuffer = if (challenge.encryptEnabled) ByteArray(chunkSize + 32) else null
        val senderCipher = if (challenge.encryptEnabled) TransferCrypto.newAesGcmCipher() else null
        val senderNonceBuffer = if (challenge.encryptEnabled) ByteArray(12) else null

        for ((wireIdx, entry) in pendingEntries.withIndex()) {
            val (origIdx, fileItem) = entry
            currentCoroutineContext().ensureActive()
            val safeName = FileStorageHelper.sanitizeFileName(fileItem.name)
            val safeRelPath = FileStorageHelper.sanitizeRelativePath(fileItem.relativePath)

            // Optional privacy feature: create a separate GPS-stripped copy for supported photos without modifying original
            val cleanedTempCopy = if (removeLocationMetadata &&
                ImagePrivacyHelper.isLocationStrippable(fileItem.mimeType, fileItem.name)
            ) {
                ImagePrivacyHelper.createLocationStrippedCopy(context, fileItem.uri, safeName)
            } else {
                null
            }

            val actualFileSize = cleanedTempCopy?.length() ?: fileItem.sizeBytes
            var resumeOffsetBytes = 0L

            if (decision.supportsExtendedFrames) {
                val fingerprint = if (cleanedTempCopy != null) {
                    runCatching { ResumeCheckpointStore.computeFileFingerprint(cleanedTempCopy, safeName) }.getOrDefault("")
                } else {
                    runCatching { ResumeCheckpointStore.computeUriFingerprint(context, fileItem.uri, safeName, actualFileSize) }.getOrDefault("")
                }
                TransferProtocol.writeFileStartExt(
                    out = dataOut,
                    fileIndex = wireIdx,
                    fileName = safeName,
                    relativePath = safeRelPath,
                    sizeBytes = actualFileSize,
                    sourceFingerprint = fingerprint,
                    allowResume = true
                )
                val resumeInfo = TransferProtocol.readFileResumeInfo(dataIn)
                if (resumeInfo.resumed && resumeInfo.resumeOffsetBytes in 1L..actualFileSize) {
                    resumeOffsetBytes = resumeInfo.resumeOffsetBytes
                    totalResumedBytes += resumeOffsetBytes
                }
            } else {
                TransferProtocol.writeFileStart(dataOut, wireIdx, safeName, actualFileSize)
            }

            val sha256 = MessageDigest.getInstance("SHA-256")
            var fileSentBytes = 0L
            // Start chunkSeq past any resumed offset so AES-GCM nonces remain strictly unique
            var chunkSeq = if (resumeOffsetBytes > 0L) (resumeOffsetBytes / chunkSize.toLong()) + 1L else 0L
            val fileStartElapsedMs = SystemClock.elapsedRealtime()
            val fileStartWallMs = System.currentTimeMillis()
            var filePeakSpeedBps = 0L

            try {
                val uriStream = if (cleanedTempCopy != null) {
                    cleanedTempCopy.inputStream()
                } else {
                    context.contentResolver.openInputStream(fileItem.uri)
                } ?: throw NonRetryableTransferException("Cannot read selected file: ${fileItem.name}")

                uriStream.use { rawIn ->
                    if (resumeOffsetBytes > 0L) {
                        val skipped = ResumeCheckpointStore.advanceStreamAndHash(rawIn, resumeOffsetBytes, sha256)
                        if (skipped != resumeOffsetBytes) {
                            throw NonRetryableTransferException("Unable to seek to resume offset for ${fileItem.name}")
                        }
                        fileSentBytes = resumeOffsetBytes
                        cumulativeTransferred += resumeOffsetBytes
                        lastWindowBytes = cumulativeTransferred
                        lastWindowElapsedMs = SystemClock.elapsedRealtime()
                        progressList[origIdx] = progressList[origIdx].copy(
                            transferredBytes = fileSentBytes,
                            resumedFromBytes = resumeOffsetBytes,
                            status = TransferStatus.TRANSFERRING
                        )
                    }

                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val bytesRead = readFullyUpTo(rawIn, readBuffer, chunkSize)
                        if (bytesRead <= 0) break

                        sha256.update(readBuffer, 0, bytesRead)
                        if (challenge.encryptEnabled) {
                            val encLen = TransferCrypto.encryptChunkInto(
                                cipher = senderCipher!!,
                                sessionKey = sessionKey,
                                fileIndex = wireIdx,
                                chunkSeq = chunkSeq,
                                plainData = readBuffer,
                                plainLength = bytesRead,
                                nonceBuffer = senderNonceBuffer!!,
                                outputBuffer = encryptedBuffer!!
                            )
                            TransferProtocol.writeFileChunk(dataOut, chunkSeq, encryptedBuffer, encLen)
                        } else {
                            TransferProtocol.writeFileChunk(dataOut, chunkSeq, readBuffer, bytesRead)
                        }
                        chunkSeq++
                        fileSentBytes += bytesRead
                        cumulativeTransferred += bytesRead

                        val nowElapsed = SystemClock.elapsedRealtime()
                        if (nowElapsed - lastWindowElapsedMs >= SPEED_WINDOW_MS) {
                            val deltaBytes = (cumulativeTransferred - lastWindowBytes).coerceAtLeast(0L)
                            val deltaMs = (nowElapsed - lastWindowElapsedMs).coerceAtLeast(1L)
                            currentSpeedBps = computeAverageSpeedBps(deltaBytes, deltaMs)
                            if (currentSpeedBps > peakSpeedBps) peakSpeedBps = currentSpeedBps
                            if (currentSpeedBps > 0L && currentSpeedBps < minSpeedBps) minSpeedBps = currentSpeedBps
                            if (currentSpeedBps > filePeakSpeedBps) filePeakSpeedBps = currentSpeedBps
                            lastWindowElapsedMs = nowElapsed
                            lastWindowBytes = cumulativeTransferred
                        }

                        if (nowElapsed - lastUiUpdateElapsedMs >= UI_PROGRESS_THROTTLE_MS || fileSentBytes >= actualFileSize) {
                            lastUiUpdateElapsedMs = nowElapsed
                            val activeSoFar = (nowElapsed - sessionStartElapsedMs - accumulatedPausedMs).coerceAtLeast(1L)
                            val activeTransmitted = (cumulativeTransferred - totalResumedBytes).coerceAtLeast(0L)
                            val effectiveLiveSpeed = if (currentSpeedBps > 0L) {
                                currentSpeedBps
                            } else {
                                computeAverageSpeedBps(activeTransmitted.coerceAtLeast(cumulativeTransferred), activeSoFar)
                            }
                            if (effectiveLiveSpeed > peakSpeedBps) peakSpeedBps = effectiveLiveSpeed
                            val remaining = (totalBatchBytes - cumulativeTransferred).coerceAtLeast(0L)
                            val eta = if (effectiveLiveSpeed > 0L) remaining / effectiveLiveSpeed else 0L
                            progressList[origIdx] = progressList[origIdx].copy(
                                transferredBytes = fileSentBytes,
                                status = TransferStatus.TRANSFERRING
                            )
                            val pct = if (totalBatchBytes > 0L) {
                                ((cumulativeTransferred * 100L) / totalBatchBytes).toInt().coerceIn(0, 100)
                            } else 100
                            _sessionState.value = _sessionState.value.copy(
                                status = TransferStatus.TRANSFERRING,
                                isReconnecting = false,
                                files = progressList.toList(),
                                currentFileIndex = origIdx,
                                totalBytes = totalBatchBytes,
                                transferredBytes = cumulativeTransferred,
                                speedBytesPerSec = effectiveLiveSpeed,
                                averageSpeedBytesPerSec = computeAverageSpeedBps(activeTransmitted.coerceAtLeast(cumulativeTransferred), activeSoFar),
                                peakSpeedBytesPerSec = peakSpeedBps,
                                minSpeedBytesPerSec = if (minSpeedBps == Long.MAX_VALUE) 0L else minSpeedBps,
                                activeDurationMillis = activeSoFar,
                                totalElapsedMillis = (nowElapsed - sessionStartElapsedMs).coerceAtLeast(0L),
                                pausedDurationMillis = accumulatedPausedMs,
                                resumedFromBytes = totalResumedBytes,
                                etaSeconds = eta,
                                statusMessage = "Sending ${fileItem.name} (${origIdx + 1}/${allFiles.size})"
                            )
                            postProgressNotificationAsync(
                                enabled = true,
                                title = "Sending to $peerName ($pct%)",
                                text = "${fileItem.name} • ${FormatUtils.formatSpeed(effectiveLiveSpeed)}",
                                progressPercent = pct
                            )
                        }
                    }
                }
            } finally {
                cleanedTempCopy?.delete()
            }

            val digestBytes = sha256.digest()
            val shaHex = TransferCrypto.bytesToHex(digestBytes)
            _sessionState.value = _sessionState.value.copy(
                status = TransferStatus.VERIFYING,
                statusMessage = "Verifying ${fileItem.name}…"
            )
            TransferProtocol.writeFileEof(dataOut, wireIdx, digestBytes)

            val ack = TransferProtocol.readFileAck(dataIn)
            if (!ack.ok) {
                throw NonRetryableTransferException("Integrity check failed for ${fileItem.name}: ${ack.message}")
            }

            val fileEndElapsedMs = SystemClock.elapsedRealtime()
            val fileEndWallMs = System.currentTimeMillis()
            val fileActiveDurationMs = (fileEndElapsedMs - fileStartElapsedMs).coerceAtLeast(1L)
            val fileTransmittedNow = (fileSentBytes - resumeOffsetBytes).coerceAtLeast(fileSentBytes)
            val avgFileSpeed = computeAverageSpeedBps(fileTransmittedNow, fileActiveDurationMs)
            val effectiveFilePeak = maxOf(filePeakSpeedBps, avgFileSpeed)

            val completedItem = progressList[origIdx].copy(
                transferredBytes = fileSentBytes,
                status = TransferStatus.COMPLETED,
                sha256Verified = true,
                sha256Hex = shaHex,
                resumedFromBytes = resumeOffsetBytes,
                activeDurationMillis = fileActiveDurationMs,
                averageSpeedBytesPerSec = avgFileSpeed
            )
            progressList[origIdx] = completedItem
            completedOriginalIndices.add(origIdx)
            completedProgressByIndex[origIdx] = completedItem

            historyRepository.recordTransfer(
                TransferHistoryEntity(
                    fileName = safeName,
                    fileSizeBytes = fileSentBytes,
                    mimeType = fileItem.mimeType,
                    direction = TransferDirection.SENT.name,
                    peerName = peerName,
                    peerDeviceType = peerType.name,
                    connectionMethod = connectionMethod.displayName,
                    status = TransferStatus.COMPLETED.name,
                    sha256Hex = shaHex,
                    sha256Verified = true,
                    encrypted = challenge.encryptEnabled,
                    savedUri = fileItem.uri.toString(),
                    averageSpeedBps = avgFileSpeed,
                    timestampMillis = fileEndWallMs,
                    startTimeMillis = fileStartWallMs,
                    completedTimeMillis = fileEndWallMs,
                    activeDurationMillis = fileActiveDurationMs,
                    totalDurationMillis = fileActiveDurationMs,
                    peakSpeedBps = effectiveFilePeak
                )
            )
        }

        TransferProtocol.writeSessionComplete(dataOut)
        val sessionEndElapsedMs = SystemClock.elapsedRealtime()
        val sessionEndWallMs = System.currentTimeMillis()
        val totalElapsedMs = (sessionEndElapsedMs - sessionStartElapsedMs).coerceAtLeast(1L)
        val activeDurationMs = (totalElapsedMs - accumulatedPausedMs).coerceAtLeast(1L)
        val avgSpeed = computeAverageSpeedBps(cumulativeTransferred, activeDurationMs)
        val finalPeakSpeed = maxOf(peakSpeedBps, avgSpeed)
        val finalMinSpeed = if (minSpeedBps == Long.MAX_VALUE) avgSpeed else minOf(minSpeedBps, avgSpeed)

        val diagSummary = "SEND ${connectionMethod.shortLabel} -> ${peerType.label} | " +
            "${FormatUtils.formatBytes(cumulativeTransferred)} in ${FormatUtils.formatDuration(activeDurationMs)} | " +
            "avg=${FormatUtils.formatSpeed(avgSpeed)} peak=${FormatUtils.formatSpeed(finalPeakSpeed)} min=${FormatUtils.formatSpeed(finalMinSpeed)} | " +
            "chunk=${TransferProtocol.CHUNK_SIZE_BYTES / 1024}KB"
        Log.i(PERF_LOG_TAG, diagSummary)

        _sessionState.value = _sessionState.value.copy(
            status = TransferStatus.COMPLETED,
            isReconnecting = false,
            reconnectAttempt = 0,
            files = progressList.toList(),
            transferredBytes = cumulativeTransferred.coerceAtLeast(totalBatchBytes),
            speedBytesPerSec = avgSpeed,
            averageSpeedBytesPerSec = avgSpeed,
            peakSpeedBytesPerSec = finalPeakSpeed,
            minSpeedBytesPerSec = finalMinSpeed,
            etaSeconds = 0L,
            transferStartWallMs = sessionStartWallMs,
            transferEndWallMs = sessionEndWallMs,
            activeDurationMillis = activeDurationMs,
            totalElapsedMillis = totalElapsedMs,
            pausedDurationMillis = accumulatedPausedMs,
            resumedFromBytes = totalResumedBytes,
            diagnosticsSummary = diagSummary,
            statusMessage = "Transfer completed",
            errorMessage = null,
            canRetry = false
        )
        if (notificationsEnabled) {
            TransferForegroundService.showCompletionNotification(
                context = context,
                title = "JAAS SHARE Transfer Completed",
                text = "Sent ${allFiles.size} file(s) to $peerName in ${FormatUtils.formatDuration(activeDurationMs)}"
            )
        }
        runCatching { closeable.close() }
    }

    private suspend fun handleIncomingStream(
        inputStream: InputStream,
        outputStream: OutputStream,
        closeable: Closeable,
        remoteAddress: String,
        fallbackMethod: ConnectionMethod,
        receiverName: String,
        receiverDeviceType: DeviceType,
        encryptEnabled: Boolean,
        customSaveFolderUri: String?,
        visibilityMode: VisibilityMode = VisibilityMode.EVERYONE_NEARBY,
        trustedDevices: Set<String> = emptySet(),
        trustedDevicePins: Map<String, String> = emptyMap(),
        autoAcceptTrusted: Boolean = true,
        notificationsEnabled: Boolean = true
    ) {
        activeConnectionCloseable.set(closeable)
        val isTvReceiver = receiverDeviceType == DeviceType.TV
        val dataIn = DataInputStream(BufferedInputStream(inputStream, STREAM_IN_BUFFER_BYTES))
        val dataOut = DataOutputStream(BufferedOutputStream(outputStream, 256 * 1024))
        var activePartFile: java.io.File? = null
        var activeTransferKey: String? = null
        var preservePartForResume = false
        var activeTvStagingTarget: FileStorageHelper.TvDirectStagingTarget? = null

        try {
            // Restrict TCP receiving endpoint to local network clients (never accept public internet origins)
            if (fallbackMethod != ConnectionMethod.BLUETOOTH &&
                !DirectIpTransferManager.isAllowedLocalClientAddress(remoteAddress)
            ) {
                TransferProtocol.writeAbort(dataOut, "Connections are restricted to the local Wi-Fi network")
                return
            }
            val serverNonce = TransferCrypto.generateNonce(16)
            TransferProtocol.writeServerChallenge(
                dataOut,
                TransferProtocol.ServerChallenge(
                    receiverName = receiverName,
                    receiverDeviceType = receiverDeviceType,
                    serverNonce = serverNonce,
                    encryptEnabled = encryptEnabled
                )
            )

            val offer = TransferProtocol.readClientOffer(dataIn)
            val activePin = _pairingPin.value
            val savedSenderPin = trustedDevicePins.entries
                .firstOrNull { it.key.equals(offer.senderName, ignoreCase = true) }
                ?.value
            val activePinValid = TransferCrypto.verifyAuthHmac(
                expectedPin = activePin,
                serverNonce = serverNonce,
                clientNonce = offer.clientNonce,
                senderName = offer.senderName,
                receivedHmac = offer.authHmac
            )
            val savedPinValid = !savedSenderPin.isNullOrBlank() && TransferCrypto.verifyAuthHmac(
                expectedPin = savedSenderPin,
                serverNonce = serverNonce,
                clientNonce = offer.clientNonce,
                senderName = offer.senderName,
                receivedHmac = offer.authHmac
            )
            val matchedPin = when {
                activePinValid -> activePin
                savedPinValid -> savedSenderPin!!
                else -> null
            }
            if (matchedPin == null) {
                TransferProtocol.writeOfferDecision(
                    dataOut,
                    TransferProtocol.OfferDecision(false, "Invalid pairing code. Try pairing again.")
                )
                return
            }

            val isTrustedSender = trustedDevices.any { it.equals(offer.senderName, ignoreCase = true) } ||
                savedPinValid
            if (visibilityMode == VisibilityMode.TRUSTED_DEVICES && !isTrustedSender) {
                TransferProtocol.writeOfferDecision(
                    dataOut,
                    TransferProtocol.OfferDecision(false, "Receiver only accepts transfers from Trusted Devices.")
                )
                return
            }

            val sessionKey: SecretKeySpec = TransferCrypto.deriveSessionKey(matchedPin, serverNonce, offer.clientNonce)
            val effectiveMethod = if (fallbackMethod == ConnectionMethod.BLUETOOTH) {
                ConnectionMethod.BLUETOOTH
            } else {
                offer.connectionMethod
            }

            val shouldAutoAccept = isTrustedSender && autoAcceptTrusted

            val accepted = if (shouldAutoAccept) {
                true
            } else {
                val approvalDeferred = CompletableDeferred<Boolean>()
                pendingApprovalDeferred = approvalDeferred
                _incomingRequest.value = IncomingTransferRequest(
                    requestId = UUID.randomUUID().toString(),
                    senderName = offer.senderName,
                    senderDeviceType = offer.senderDeviceType,
                    senderAddress = remoteAddress,
                    connectionMethod = effectiveMethod,
                    encrypted = encryptEnabled,
                    files = offer.files,
                    isTrustedSender = isTrustedSender
                )

                val result = approvalDeferred.await()
                pendingApprovalDeferred = null
                _incomingRequest.value = null
                result
            }

            if (!accepted) {
                TransferProtocol.writeOfferDecision(
                    dataOut,
                    TransferProtocol.OfferDecision(false, "Receiver declined the transfer")
                )
                return
            }

            // Advertise EXT2 capability so modern senders can negotiate verified checkpoint resume
            TransferProtocol.writeOfferDecision(
                dataOut,
                TransferProtocol.OfferDecision(
                    accepted = true,
                    reason = "Accepted",
                    supportsExtendedFrames = true
                )
            )

            val totalBatchBytes = offer.files.sumOf { it.sizeBytes }
            val progressList = offer.files.map { f ->
                FileTransferProgressItem(
                    index = f.index,
                    fileName = FileStorageHelper.sanitizeFileName(f.name),
                    mimeType = f.mimeType,
                    totalBytes = f.sizeBytes,
                    transferredBytes = 0L,
                    status = TransferStatus.TRANSFERRING,
                    relativePath = f.relativePath
                )
            }.toMutableList()

            // Monotonic clock starts AFTER handshake & receiver approval when actual data transfer begins
            val sessionStartElapsedMs = SystemClock.elapsedRealtime()
            val sessionStartWallMs = System.currentTimeMillis()
            var lastUiUpdateElapsedMs = 0L
            var lastWindowElapsedMs = sessionStartElapsedMs
            var lastWindowBytes = 0L
            var currentSpeedBps = 0L
            var peakSpeedBps = 0L
            var minSpeedBps = Long.MAX_VALUE
            val pausedDurationMs = 0L
            var totalResumedBytes = 0L

            // Lightweight diagnostic counters
            var totalSocketReadNs = 0L
            var totalDecryptNs = 0L
            var totalDiskWriteNs = 0L
            var totalVerifyNs = 0L
            var totalCommitNs = 0L
            var totalChunkCount = 0L

            _sessionState.value = TransferSessionState(
                sessionId = UUID.randomUUID().toString(),
                direction = TransferDirection.RECEIVED,
                status = TransferStatus.TRANSFERRING,
                peerName = offer.senderName,
                peerDeviceType = offer.senderDeviceType,
                connectionMethod = effectiveMethod,
                encrypted = encryptEnabled,
                files = progressList.toList(),
                currentFileIndex = 0,
                totalBytes = totalBatchBytes,
                transferredBytes = 0L,
                speedBytesPerSec = 0L,
                averageSpeedBytesPerSec = 0L,
                peakSpeedBytesPerSec = 0L,
                minSpeedBytesPerSec = 0L,
                transferStartWallMs = sessionStartWallMs,
                transferEndWallMs = 0L,
                activeDurationMillis = 0L,
                totalElapsedMillis = 0L,
                pausedDurationMillis = 0L,
                statusMessage = "Receiving files from ${offer.senderName}"
            )

            // Always keep active incoming transfer in Foreground Service + WakeLock/WifiLock even when screen is off
            TransferForegroundService.startTransferNotification(
                context,
                title = "Receiving from ${offer.senderName} (0%)",
                text = "Receiving ${offer.files.size} file(s)…",
                progressPercent = 0
            )

            // Pre-allocate reusable receiver buffers + single AES-GCM Cipher across ALL devices (Mobile, Tablet, TV)
            val sharedPayloadBuffer = ByteArray(TransferProtocol.MAX_FRAME_PAYLOAD_BYTES)
            val mobilePlainBuffer = if (!isTvReceiver) ByteArray(TransferProtocol.MAX_FRAME_PAYLOAD_BYTES) else null
            val receiverCipher = if (encryptEnabled) TransferCrypto.newAesGcmCipher() else null
            val receiverNonceBuffer = if (encryptEnabled) ByteArray(12) else null

            var cumulativeReceived = 0L

            for (offerIndex in offer.files.indices) {
                currentCoroutineContext().ensureActive()
                val startFrameType = dataIn.readByte()
                if (startFrameType == TransferProtocol.TYPE_ABORT) {
                    throw NonRetryableTransferException(dataIn.readUTF())
                }

                val fileIdx: Int
                val rawFileName: String
                val rawRelPath: String
                val expectedSize: Long
                val sourceFingerprint: String
                val allowResume: Boolean
                val isExtendedStart: Boolean

                when (startFrameType) {
                    TransferProtocol.TYPE_FILE_START -> {
                        fileIdx = dataIn.readInt()
                        rawFileName = dataIn.readUTF()
                        rawRelPath = ""
                        expectedSize = dataIn.readLong().coerceAtLeast(0L)
                        sourceFingerprint = ""
                        allowResume = false
                        isExtendedStart = false
                    }
                    TransferProtocol.TYPE_FILE_START_EXT -> {
                        fileIdx = dataIn.readInt()
                        rawFileName = dataIn.readUTF()
                        rawRelPath = dataIn.readUTF()
                        expectedSize = dataIn.readLong().coerceAtLeast(0L)
                        sourceFingerprint = dataIn.readUTF()
                        allowResume = dataIn.readBoolean()
                        isExtendedStart = true
                    }
                    else -> throw IOException("Protocol sync error: expected FILE_START (got $startFrameType)")
                }

                val safeName = FileStorageHelper.sanitizeFileName(rawFileName)
                val safeRelPath = FileStorageHelper.sanitizeRelativePath(rawRelPath)
                val mimeType = offer.files.getOrNull(offerIndex)?.mimeType
                    ?: FileStorageHelper.guessMimeType(safeName)

                val sha256 = MessageDigest.getInstance("SHA-256")
                var fileReceivedBytes = 0L
                var fileResumedFromBytes = 0L
                val fileStartElapsedMs = SystemClock.elapsedRealtime()
                val fileStartWallMs = System.currentTimeMillis()
                var filePeakSpeedBps = 0L
                var expectedSha256: ByteArray? = null

                val savedUri: Uri = if (isTvReceiver) {
                    if (isExtendedStart) {
                        TransferProtocol.writeFileResumeInfo(
                            dataOut,
                            TransferProtocol.FileResumeInfo(fileIdx, 0L, false, "Direct TV transfer")
                        )
                    }
                    // --- ANDROID TV OPTIMIZED RECEIVER PIPELINE ---
                    // Direct-to-destination staging (eliminates multi-GB post-EOF cache double-copy) +
                    // zero-allocation AES-GCM decrypt + bounded async disk writer (4 pooled buffers) +
                    // 1 MB BufferedOutputStream + 500 ms non-blocking UI/notification throttling.
                    val stagingTarget = FileStorageHelper.createTvDirectStagingTarget(
                        context = context,
                        fileName = safeName,
                        mimeType = mimeType,
                        customTreeUriString = customSaveFolderUri,
                        relativePath = safeRelPath
                    )
                    activeTvStagingTarget = stagingTarget

                    val freePool = Channel<PooledChunk>(TV_WRITER_POOL_SLOTS)
                    val writeQueue = Channel<PooledChunk>(TV_WRITER_POOL_SLOTS)
                    repeat(TV_WRITER_POOL_SLOTS) {
                        freePool.trySend(PooledChunk(ByteArray(TransferProtocol.MAX_FRAME_PAYLOAD_BYTES)))
                    }

                    stagingTarget.outputStream.use { rawOut ->
                        val bufferedFileOut = BufferedOutputStream(rawOut, TV_FILE_OUT_BUFFER_BYTES)
                        coroutineScope {
                            val writerJob = launch(Dispatchers.IO) {
                                for (chunk in writeQueue) {
                                    val w0 = System.nanoTime()
                                    bufferedFileOut.write(chunk.buffer, 0, chunk.length)
                                    totalDiskWriteNs += (System.nanoTime() - w0)
                                    freePool.send(chunk)
                                }
                                val f0 = System.nanoTime()
                                bufferedFileOut.flush()
                                totalDiskWriteNs += (System.nanoTime() - f0)
                            }

                            try {
                                var readingFile = true
                                while (readingFile) {
                                    currentCoroutineContext().ensureActive()
                                    when (val frameType = dataIn.readByte()) {
                                        TransferProtocol.TYPE_FILE_CHUNK -> {
                                            val chunkSeq = dataIn.readLong()
                                            val payloadLen = dataIn.readInt()
                                            if (payloadLen < 0 || payloadLen > TransferProtocol.MAX_FRAME_PAYLOAD_BYTES) {
                                                throw IOException("Invalid chunk payload length: $payloadLen")
                                            }
                                            val r0 = System.nanoTime()
                                            dataIn.readFully(sharedPayloadBuffer, 0, payloadLen)
                                            totalSocketReadNs += (System.nanoTime() - r0)
                                            totalChunkCount++

                                            val slot = freePool.receive()
                                            val plainLen = if (encryptEnabled) {
                                                val d0 = System.nanoTime()
                                                val len = TransferCrypto.decryptChunkInto(
                                                    cipher = receiverCipher!!,
                                                    sessionKey = sessionKey,
                                                    fileIndex = fileIdx,
                                                    chunkSeq = chunkSeq,
                                                    cipherData = sharedPayloadBuffer,
                                                    cipherLength = payloadLen,
                                                    nonceBuffer = receiverNonceBuffer!!,
                                                    outputBuffer = slot.buffer
                                                )
                                                totalDecryptNs += (System.nanoTime() - d0)
                                                len
                                            } else {
                                                System.arraycopy(sharedPayloadBuffer, 0, slot.buffer, 0, payloadLen)
                                                payloadLen
                                            }

                                            sha256.update(slot.buffer, 0, plainLen)
                                            slot.length = plainLen
                                            writeQueue.send(slot)

                                            fileReceivedBytes += plainLen
                                            cumulativeReceived += plainLen

                                            val nowElapsed = SystemClock.elapsedRealtime()
                                            if (nowElapsed - lastWindowElapsedMs >= SPEED_WINDOW_MS) {
                                                val deltaBytes = (cumulativeReceived - lastWindowBytes).coerceAtLeast(0L)
                                                val deltaMs = (nowElapsed - lastWindowElapsedMs).coerceAtLeast(1L)
                                                currentSpeedBps = computeAverageSpeedBps(deltaBytes, deltaMs)
                                                if (currentSpeedBps > peakSpeedBps) peakSpeedBps = currentSpeedBps
                                                if (currentSpeedBps > 0L && currentSpeedBps < minSpeedBps) minSpeedBps = currentSpeedBps
                                                if (currentSpeedBps > filePeakSpeedBps) filePeakSpeedBps = currentSpeedBps
                                                lastWindowElapsedMs = nowElapsed
                                                lastWindowBytes = cumulativeReceived
                                            }
                                            if (nowElapsed - lastUiUpdateElapsedMs >= UI_PROGRESS_THROTTLE_MS || fileReceivedBytes >= expectedSize) {
                                                lastUiUpdateElapsedMs = nowElapsed
                                                val activeSoFar = (nowElapsed - sessionStartElapsedMs - pausedDurationMs).coerceAtLeast(1L)
                                                val effectiveLiveSpeed = if (currentSpeedBps > 0L) {
                                                    currentSpeedBps
                                                } else {
                                                    computeAverageSpeedBps(cumulativeReceived, activeSoFar)
                                                }
                                                if (effectiveLiveSpeed > peakSpeedBps) peakSpeedBps = effectiveLiveSpeed
                                                val remaining = (totalBatchBytes - cumulativeReceived).coerceAtLeast(0L)
                                                val eta = if (effectiveLiveSpeed > 0L) remaining / effectiveLiveSpeed else 0L
                                                progressList[offerIndex] = progressList[offerIndex].copy(
                                                    transferredBytes = fileReceivedBytes,
                                                    status = TransferStatus.TRANSFERRING
                                                )
                                                val pct = if (totalBatchBytes > 0L) {
                                                    ((cumulativeReceived * 100L) / totalBatchBytes).toInt().coerceIn(0, 100)
                                                } else 100
                                                _sessionState.value = _sessionState.value.copy(
                                                    status = TransferStatus.TRANSFERRING,
                                                    files = progressList.toList(),
                                                    currentFileIndex = offerIndex,
                                                    transferredBytes = cumulativeReceived,
                                                    speedBytesPerSec = effectiveLiveSpeed,
                                                    averageSpeedBytesPerSec = computeAverageSpeedBps(cumulativeReceived, activeSoFar),
                                                    peakSpeedBytesPerSec = peakSpeedBps,
                                                    minSpeedBytesPerSec = if (minSpeedBps == Long.MAX_VALUE) 0L else minSpeedBps,
                                                    activeDurationMillis = activeSoFar,
                                                    totalElapsedMillis = (nowElapsed - sessionStartElapsedMs).coerceAtLeast(0L),
                                                    etaSeconds = eta,
                                                    statusMessage = "Receiving $safeName (${offerIndex + 1}/${offer.files.size})"
                                                )
                                                postProgressNotificationAsync(
                                                    enabled = true,
                                                    title = "Receiving from ${offer.senderName} ($pct%)",
                                                    text = "$safeName • ${FormatUtils.formatSpeed(effectiveLiveSpeed)}",
                                                    progressPercent = pct
                                                )
                                            }
                                        }
                                        TransferProtocol.TYPE_FILE_EOF -> {
                                            dataIn.readInt() // eofFileIdx
                                            val hashLen = dataIn.readInt()
                                            if (hashLen != 32) throw IOException("Invalid SHA-256 length")
                                            expectedSha256 = ByteArray(hashLen).also { dataIn.readFully(it) }
                                            readingFile = false
                                        }
                                        TransferProtocol.TYPE_ABORT -> {
                                            throw NonRetryableTransferException("Sender aborted transfer: ${dataIn.readUTF()}")
                                        }
                                        else -> throw IOException("Unexpected frame during transfer: $frameType")
                                    }
                                }
                                writeQueue.close()
                                writerJob.join()
                            } catch (t: Throwable) {
                                writeQueue.close(t)
                                writerJob.cancel()
                                throw t
                            } finally {
                                freePool.close()
                            }
                        }
                    }

                    // Verify SHA-256 BEFORE committing the staged TV file
                    _sessionState.value = _sessionState.value.copy(
                        status = TransferStatus.VERIFYING,
                        statusMessage = "Verifying SHA-256 checksum for $safeName…"
                    )
                    val v0 = System.nanoTime()
                    val computedDigest = sha256.digest()
                    val checksumMatches = expectedSha256 != null &&
                        MessageDigest.isEqual(computedDigest, expectedSha256)
                    val sizeMatches = expectedSize == 0L || fileReceivedBytes == expectedSize
                    totalVerifyNs += (System.nanoTime() - v0)

                    if (!checksumMatches || !sizeMatches) {
                        FileStorageHelper.abortTvDirectStagingTarget(context, stagingTarget)
                        activeTvStagingTarget = null
                        val reason = if (!checksumMatches) "SHA-256 checksum mismatch" else "Incomplete file size"
                        TransferProtocol.writeFileAck(dataOut, TransferProtocol.FileAck(fileIdx, false, reason))
                        throw NonRetryableTransferException("$reason for $safeName — incomplete file discarded")
                    }

                    val c0 = System.nanoTime()
                    val committedUri = FileStorageHelper.commitTvDirectStagingTarget(context, stagingTarget)
                    totalCommitNs += (System.nanoTime() - c0)
                    activeTvStagingTarget = null

                    val shaHex = TransferCrypto.bytesToHex(computedDigest)
                    TransferProtocol.writeFileAck(dataOut, TransferProtocol.FileAck(fileIdx, true, "Verified"))

                    val fileEndElapsedMs = SystemClock.elapsedRealtime()
                    val fileEndWallMs = System.currentTimeMillis()
                    val fileActiveDurationMs = (fileEndElapsedMs - fileStartElapsedMs).coerceAtLeast(1L)
                    val avgFileSpeed = computeAverageSpeedBps(fileReceivedBytes, fileActiveDurationMs)
                    val effectiveFilePeak = maxOf(filePeakSpeedBps, avgFileSpeed)

                    progressList[offerIndex] = progressList[offerIndex].copy(
                        transferredBytes = fileReceivedBytes,
                        status = TransferStatus.COMPLETED,
                        sha256Verified = true,
                        sha256Hex = shaHex,
                        savedUri = committedUri.toString(),
                        activeDurationMillis = fileActiveDurationMs,
                        averageSpeedBytesPerSec = avgFileSpeed
                    )

                    historyRepository.recordTransfer(
                        TransferHistoryEntity(
                            fileName = safeName,
                            fileSizeBytes = fileReceivedBytes,
                            mimeType = mimeType,
                            direction = TransferDirection.RECEIVED.name,
                            peerName = offer.senderName,
                            peerDeviceType = offer.senderDeviceType.name,
                            connectionMethod = effectiveMethod.displayName,
                            status = TransferStatus.COMPLETED.name,
                            sha256Hex = shaHex,
                            sha256Verified = true,
                            encrypted = encryptEnabled,
                            savedUri = committedUri.toString(),
                            averageSpeedBps = avgFileSpeed,
                            timestampMillis = fileEndWallMs,
                            startTimeMillis = fileStartWallMs,
                            completedTimeMillis = fileEndWallMs,
                            activeDurationMillis = fileActiveDurationMs,
                            totalDurationMillis = fileActiveDurationMs,
                            peakSpeedBps = effectiveFilePeak
                        )
                    )
                    committedUri
                } else {
                    // --- MOBILE & TABLET OPTIMIZED RECEIVER PIPELINE (Zero-Alloc Decrypt + Checkpoint Resume) ---
                    val transferKey = if (allowResume && sourceFingerprint.isNotBlank() && expectedSize > 0L) {
                        ResumeCheckpointStore.buildTransferKey(
                            offer.senderName,
                            safeRelPath,
                            safeName,
                            expectedSize,
                            sourceFingerprint
                        )
                    } else {
                        null
                    }
                    activeTransferKey = transferKey
                    preservePartForResume = false

                    val resumeResult = if (isExtendedStart && transferKey != null) {
                        resumeStore.validateAndPrepareReceiverResume(
                            senderName = offer.senderName,
                            fileName = safeName,
                            relativePath = safeRelPath,
                            expectedSizeBytes = expectedSize,
                            sourceFingerprint = sourceFingerprint
                        )
                    } else {
                        ResumeCheckpointStore.ResumeValidationResult.NoCheckpoint
                    }

                    val partFile: java.io.File
                    val appendMode: Boolean
                    if (resumeResult is ResumeCheckpointStore.ResumeValidationResult.Valid) {
                        partFile = resumeResult.partFile
                        appendMode = true
                        fileResumedFromBytes = resumeResult.verifiedOffsetBytes
                        fileReceivedBytes = fileResumedFromBytes
                        cumulativeReceived += fileResumedFromBytes
                        totalResumedBytes += fileResumedFromBytes
                        lastWindowBytes = cumulativeReceived
                        lastWindowElapsedMs = SystemClock.elapsedRealtime()
                        ResumeCheckpointStore.feedPrefixIntoSha256(partFile, fileResumedFromBytes, sha256)
                        preservePartForResume = true
                        TransferProtocol.writeFileResumeInfo(
                            dataOut,
                            TransferProtocol.FileResumeInfo(
                                fileIndex = fileIdx,
                                resumeOffsetBytes = fileResumedFromBytes,
                                resumed = true,
                                message = "Resuming from ${FormatUtils.formatBytes(fileResumedFromBytes)}"
                            )
                        )
                    } else {
                        partFile = FileStorageHelper.createTempPartFile(context, safeName)
                        appendMode = false
                        if (isExtendedStart) {
                            TransferProtocol.writeFileResumeInfo(
                                dataOut,
                                TransferProtocol.FileResumeInfo(
                                    fileIndex = fileIdx,
                                    resumeOffsetBytes = 0L,
                                    resumed = false,
                                    message = "Starting fresh transfer"
                                )
                            )
                        }
                    }
                    activePartFile = partFile
                    var lastCheckpointBytes = fileReceivedBytes
                    val plainBuf = mobilePlainBuffer!!

                    FileOutputStream(partFile, appendMode).use { partOut ->
                        val bufferedFileOut = BufferedOutputStream(partOut, MOBILE_FILE_OUT_BUFFER_BYTES)
                        var readingFile = true
                        while (readingFile) {
                            currentCoroutineContext().ensureActive()
                            when (val frameType = dataIn.readByte()) {
                                TransferProtocol.TYPE_FILE_CHUNK -> {
                                    val chunkSeq = dataIn.readLong()
                                    val payloadLen = dataIn.readInt()
                                    if (payloadLen < 0 || payloadLen > TransferProtocol.MAX_FRAME_PAYLOAD_BYTES) {
                                        throw IOException("Invalid chunk payload length: $payloadLen")
                                    }
                                    val r0 = System.nanoTime()
                                    dataIn.readFully(sharedPayloadBuffer, 0, payloadLen)
                                    totalSocketReadNs += (System.nanoTime() - r0)
                                    totalChunkCount++

                                    val plainLen = if (encryptEnabled) {
                                        val d0 = System.nanoTime()
                                        val len = TransferCrypto.decryptChunkInto(
                                            cipher = receiverCipher!!,
                                            sessionKey = sessionKey,
                                            fileIndex = fileIdx,
                                            chunkSeq = chunkSeq,
                                            cipherData = sharedPayloadBuffer,
                                            cipherLength = payloadLen,
                                            nonceBuffer = receiverNonceBuffer!!,
                                            outputBuffer = plainBuf
                                        )
                                        totalDecryptNs += (System.nanoTime() - d0)
                                        len
                                    } else {
                                        System.arraycopy(sharedPayloadBuffer, 0, plainBuf, 0, payloadLen)
                                        payloadLen
                                    }

                                    sha256.update(plainBuf, 0, plainLen)
                                    val w0 = System.nanoTime()
                                    bufferedFileOut.write(plainBuf, 0, plainLen)
                                    totalDiskWriteNs += (System.nanoTime() - w0)
                                    fileReceivedBytes += plainLen
                                    cumulativeReceived += plainLen

                                    // Save verified resume checkpoint periodically so network drops recover cleanly
                                    if (transferKey != null && (fileReceivedBytes - lastCheckpointBytes) >= CHECKPOINT_INTERVAL_BYTES) {
                                        bufferedFileOut.flush()
                                        runCatching {
                                            val tailHash = ResumeCheckpointStore.computeFileTailHash(partFile, fileReceivedBytes)
                                            resumeStore.saveReceiverCheckpoint(
                                                ResumeCheckpointStore.ReceiverCheckpoint(
                                                    transferKey = transferKey,
                                                    senderName = offer.senderName,
                                                    fileName = safeName,
                                                    relativePath = safeRelPath,
                                                    expectedSizeBytes = expectedSize,
                                                    sourceFingerprint = sourceFingerprint,
                                                    partFilePath = partFile.absolutePath,
                                                    verifiedOffsetBytes = fileReceivedBytes,
                                                    tailHashHex = tailHash
                                                )
                                            )
                                            preservePartForResume = true
                                            lastCheckpointBytes = fileReceivedBytes
                                        }
                                    }

                                    val nowElapsed = SystemClock.elapsedRealtime()
                                    if (nowElapsed - lastWindowElapsedMs >= SPEED_WINDOW_MS) {
                                        val deltaBytes = (cumulativeReceived - lastWindowBytes).coerceAtLeast(0L)
                                        val deltaMs = (nowElapsed - lastWindowElapsedMs).coerceAtLeast(1L)
                                        currentSpeedBps = computeAverageSpeedBps(deltaBytes, deltaMs)
                                        if (currentSpeedBps > peakSpeedBps) peakSpeedBps = currentSpeedBps
                                        if (currentSpeedBps > 0L && currentSpeedBps < minSpeedBps) minSpeedBps = currentSpeedBps
                                        if (currentSpeedBps > filePeakSpeedBps) filePeakSpeedBps = currentSpeedBps
                                        lastWindowElapsedMs = nowElapsed
                                        lastWindowBytes = cumulativeReceived
                                    }
                                    if (nowElapsed - lastUiUpdateElapsedMs >= UI_PROGRESS_THROTTLE_MS || fileReceivedBytes >= expectedSize) {
                                        lastUiUpdateElapsedMs = nowElapsed
                                        val activeSoFar = (nowElapsed - sessionStartElapsedMs - pausedDurationMs).coerceAtLeast(1L)
                                        val effectiveLiveSpeed = if (currentSpeedBps > 0L) {
                                            currentSpeedBps
                                        } else {
                                            computeAverageSpeedBps((cumulativeReceived - totalResumedBytes).coerceAtLeast(cumulativeReceived), activeSoFar)
                                        }
                                        if (effectiveLiveSpeed > peakSpeedBps) peakSpeedBps = effectiveLiveSpeed
                                        val remaining = (totalBatchBytes - cumulativeReceived).coerceAtLeast(0L)
                                        val eta = if (effectiveLiveSpeed > 0L) remaining / effectiveLiveSpeed else 0L
                                        progressList[offerIndex] = progressList[offerIndex].copy(
                                            transferredBytes = fileReceivedBytes,
                                            resumedFromBytes = fileResumedFromBytes,
                                            status = TransferStatus.TRANSFERRING
                                        )
                                        val pct = if (totalBatchBytes > 0L) {
                                            ((cumulativeReceived * 100L) / totalBatchBytes).toInt().coerceIn(0, 100)
                                        } else 100
                                        _sessionState.value = _sessionState.value.copy(
                                            status = TransferStatus.TRANSFERRING,
                                            files = progressList.toList(),
                                            currentFileIndex = offerIndex,
                                            transferredBytes = cumulativeReceived,
                                            speedBytesPerSec = effectiveLiveSpeed,
                                            averageSpeedBytesPerSec = computeAverageSpeedBps((cumulativeReceived - totalResumedBytes).coerceAtLeast(cumulativeReceived), activeSoFar),
                                            peakSpeedBytesPerSec = peakSpeedBps,
                                            minSpeedBytesPerSec = if (minSpeedBps == Long.MAX_VALUE) 0L else minSpeedBps,
                                            activeDurationMillis = activeSoFar,
                                            totalElapsedMillis = (nowElapsed - sessionStartElapsedMs).coerceAtLeast(0L),
                                            resumedFromBytes = totalResumedBytes,
                                            etaSeconds = eta,
                                            statusMessage = "Receiving $safeName (${offerIndex + 1}/${offer.files.size})"
                                        )
                                        postProgressNotificationAsync(
                                            enabled = true,
                                            title = "Receiving from ${offer.senderName} ($pct%)",
                                            text = "$safeName • ${FormatUtils.formatSpeed(effectiveLiveSpeed)}",
                                            progressPercent = pct
                                        )
                                    }
                                }
                                TransferProtocol.TYPE_FILE_EOF -> {
                                    dataIn.readInt() // eofFileIdx
                                    val hashLen = dataIn.readInt()
                                    if (hashLen != 32) throw IOException("Invalid SHA-256 length")
                                    expectedSha256 = ByteArray(hashLen).also { dataIn.readFully(it) }
                                    readingFile = false
                                }
                                TransferProtocol.TYPE_ABORT -> {
                                    throw NonRetryableTransferException("Sender aborted transfer: ${dataIn.readUTF()}")
                                }
                                else -> throw IOException("Unexpected frame during transfer: $frameType")
                            }
                        }
                        bufferedFileOut.flush()
                    }

                    // Verify integrity BEFORE committing .jaas.part to permanent storage
                    _sessionState.value = _sessionState.value.copy(
                        status = TransferStatus.VERIFYING,
                        statusMessage = "Verifying SHA-256 checksum for $safeName…"
                    )
                    val v0 = System.nanoTime()
                    val computedDigest = sha256.digest()
                    val checksumMatches = expectedSha256 != null &&
                        MessageDigest.isEqual(computedDigest, expectedSha256)
                    val sizeMatches = expectedSize == 0L || fileReceivedBytes == expectedSize
                    totalVerifyNs += (System.nanoTime() - v0)

                    if (!checksumMatches || !sizeMatches) {
                        preservePartForResume = false
                        transferKey?.let { resumeStore.deleteReceiverCheckpoint(it, deletePartFile = true) }
                        partFile.delete()
                        activePartFile = null
                        val reason = if (!checksumMatches) "SHA-256 checksum mismatch" else "Incomplete file size"
                        TransferProtocol.writeFileAck(dataOut, TransferProtocol.FileAck(fileIdx, false, reason))
                        throw NonRetryableTransferException("$reason for $safeName — incomplete file discarded")
                    }

                    val c0 = System.nanoTime()
                    val committedUri = FileStorageHelper.commitVerifiedFile(
                        context = context,
                        tempPartFile = partFile,
                        fileName = safeName,
                        mimeType = mimeType,
                        customTreeUriString = customSaveFolderUri,
                        relativePath = safeRelPath
                    )
                    totalCommitNs += (System.nanoTime() - c0)
                    transferKey?.let { resumeStore.deleteReceiverCheckpoint(it, deletePartFile = false) }
                    preservePartForResume = false
                    activePartFile = null
                    activeTransferKey = null

                    val shaHex = TransferCrypto.bytesToHex(computedDigest)
                    TransferProtocol.writeFileAck(dataOut, TransferProtocol.FileAck(fileIdx, true, "Verified"))

                    val fileEndElapsedMs = SystemClock.elapsedRealtime()
                    val fileEndWallMs = System.currentTimeMillis()
                    val fileActiveDurationMs = (fileEndElapsedMs - fileStartElapsedMs).coerceAtLeast(1L)
                    val avgFileSpeed = computeAverageSpeedBps(fileReceivedBytes, fileActiveDurationMs)
                    val effectiveFilePeak = maxOf(filePeakSpeedBps, avgFileSpeed)

                    progressList[offerIndex] = progressList[offerIndex].copy(
                        transferredBytes = fileReceivedBytes,
                        status = TransferStatus.COMPLETED,
                        sha256Verified = true,
                        sha256Hex = shaHex,
                        savedUri = committedUri.toString(),
                        resumedFromBytes = fileResumedFromBytes,
                        activeDurationMillis = fileActiveDurationMs,
                        averageSpeedBytesPerSec = avgFileSpeed
                    )

                    historyRepository.recordTransfer(
                        TransferHistoryEntity(
                            fileName = safeName,
                            fileSizeBytes = fileReceivedBytes,
                            mimeType = mimeType,
                            direction = TransferDirection.RECEIVED.name,
                            peerName = offer.senderName,
                            peerDeviceType = offer.senderDeviceType.name,
                            connectionMethod = effectiveMethod.displayName,
                            status = TransferStatus.COMPLETED.name,
                            sha256Hex = shaHex,
                            sha256Verified = true,
                            encrypted = encryptEnabled,
                            savedUri = committedUri.toString(),
                            averageSpeedBps = avgFileSpeed,
                            timestampMillis = fileEndWallMs,
                            startTimeMillis = fileStartWallMs,
                            completedTimeMillis = fileEndWallMs,
                            activeDurationMillis = fileActiveDurationMs,
                            totalDurationMillis = fileActiveDurationMs,
                            peakSpeedBps = effectiveFilePeak
                        )
                    )
                    committedUri
                }
                Log.d(PERF_LOG_TAG, "Committed received file $safeName -> $savedUri")
            }

            // Read optional SESSION_COMPLETE
            runCatching { dataIn.readByte() }

            val sessionEndElapsedMs = SystemClock.elapsedRealtime()
            val sessionEndWallMs = System.currentTimeMillis()
            val totalElapsedMs = (sessionEndElapsedMs - sessionStartElapsedMs).coerceAtLeast(1L)
            val activeDurationMs = (totalElapsedMs - pausedDurationMs).coerceAtLeast(1L)
            val avgSpeed = computeAverageSpeedBps(cumulativeReceived, activeDurationMs)
            val finalPeakSpeed = maxOf(peakSpeedBps, avgSpeed)
            val finalMinSpeed = if (minSpeedBps == Long.MAX_VALUE) avgSpeed else minOf(minSpeedBps, avgSpeed)

            val readMs = totalSocketReadNs / 1_000_000L
            val decryptMs = totalDecryptNs / 1_000_000L
            val writeMs = totalDiskWriteNs / 1_000_000L
            val verifyMs = totalVerifyNs / 1_000_000L
            val commitMs = totalCommitNs / 1_000_000L
            val writeRate = if (writeMs > 0L) FormatUtils.formatSpeed(computeAverageSpeedBps(cumulativeReceived, writeMs)) else "--"
            val diagSummary = "RECV[${receiverDeviceType.label}] ${effectiveMethod.shortLabel} | " +
                "${FormatUtils.formatBytes(cumulativeReceived)} in ${FormatUtils.formatDuration(activeDurationMs)} | " +
                "avg=${FormatUtils.formatSpeed(avgSpeed)} peak=${FormatUtils.formatSpeed(finalPeakSpeed)} min=${FormatUtils.formatSpeed(finalMinSpeed)} | " +
                "chunks=$totalChunkCount read=${readMs}ms decrypt=${decryptMs}ms write=${writeMs}ms($writeRate) verify=${verifyMs}ms commit=${commitMs}ms"
            Log.i(PERF_LOG_TAG, diagSummary)

            _sessionState.value = _sessionState.value.copy(
                status = TransferStatus.COMPLETED,
                files = progressList.toList(),
                transferredBytes = cumulativeReceived.coerceAtLeast(totalBatchBytes),
                speedBytesPerSec = avgSpeed,
                averageSpeedBytesPerSec = avgSpeed,
                peakSpeedBytesPerSec = finalPeakSpeed,
                minSpeedBytesPerSec = finalMinSpeed,
                etaSeconds = 0L,
                transferStartWallMs = sessionStartWallMs,
                transferEndWallMs = sessionEndWallMs,
                activeDurationMillis = activeDurationMs,
                totalElapsedMillis = totalElapsedMs,
                pausedDurationMillis = pausedDurationMs,
                resumedFromBytes = totalResumedBytes,
                diagnosticsSummary = diagSummary,
                statusMessage = "Transfer completed",
                errorMessage = null,
                canRetry = false
            )
            if (notificationsEnabled) {
                TransferForegroundService.showCompletionNotification(
                    context = context,
                    title = "JAAS SHARE Transfer Completed",
                    text = "Received ${offer.files.size} file(s) from ${offer.senderName} in ${FormatUtils.formatDuration(activeDurationMs)}"
                )
            }
        } catch (e: CancellationException) {
            preservePartForResume = false
            activeTransferKey?.let { resumeStore.deleteReceiverCheckpoint(it, deletePartFile = true) }
            FileStorageHelper.abortTvDirectStagingTarget(context, activeTvStagingTarget)
            activeTvStagingTarget = null
            activePartFile?.delete()
            TransferProtocol.writeAbort(dataOut, "Cancelled by receiver")
            val current = _sessionState.value
            if (current.status in activeTransferStatuses()) {
                _sessionState.value = current.copy(
                    status = TransferStatus.CANCELLED,
                    speedBytesPerSec = 0L,
                    etaSeconds = 0L,
                    statusMessage = "Receive cancelled • Incomplete files discarded"
                )
            }
        } catch (e: Exception) {
            FileStorageHelper.abortTvDirectStagingTarget(context, activeTvStagingTarget)
            activeTvStagingTarget = null
            if (!preservePartForResume || e is NonRetryableTransferException) {
                activeTransferKey?.let { resumeStore.deleteReceiverCheckpoint(it, deletePartFile = true) }
                activePartFile?.delete()
            }
            TransferProtocol.writeAbort(dataOut, e.message ?: "Receive failed")
            val current = _sessionState.value
            if (current.direction == TransferDirection.RECEIVED && current.status in activeTransferStatuses()) {
                _sessionState.value = current.copy(
                    status = TransferStatus.FAILED,
                    speedBytesPerSec = 0L,
                    etaSeconds = 0L,
                    canResume = preservePartForResume && e !is NonRetryableTransferException,
                    statusMessage = if (preservePartForResume && e !is NonRetryableTransferException) {
                        "Connection interrupted • Checkpoint saved for resume"
                    } else {
                        "Transfer interrupted • Incomplete files discarded"
                    },
                    errorMessage = e.message ?: "Receive failed"
                )
            }
        } finally {
            FileStorageHelper.abortTvDirectStagingTarget(context, activeTvStagingTarget)
            activeTvStagingTarget = null
            if (!preservePartForResume) {
                activePartFile?.delete()
            }
            pendingApprovalDeferred?.cancel()
            pendingApprovalDeferred = null
            _incomingRequest.value = null
            activeConnectionCloseable.compareAndSet(closeable, null)
            runCatching { closeable.close() }
            if (_isReceiverRunning.value) {
                TransferForegroundService.startReceiverNotification(context, receiverName, _activePort.value)
            } else {
                TransferForegroundService.stop(context)
            }
        }
    }

    private fun updateConnectingState(
        files: List<SelectedFileItem>,
        peerName: String,
        peerType: DeviceType,
        method: ConnectionMethod,
        message: String
    ) {
        _sessionState.value = TransferSessionState(
            sessionId = UUID.randomUUID().toString(),
            direction = TransferDirection.SENT,
            status = TransferStatus.CONNECTING,
            peerName = peerName,
            peerDeviceType = peerType,
            connectionMethod = method,
            files = files.mapIndexed { idx, f ->
                FileTransferProgressItem(
                    index = idx,
                    fileName = f.name,
                    mimeType = f.mimeType,
                    totalBytes = f.sizeBytes,
                    transferredBytes = 0L,
                    status = TransferStatus.CONNECTING
                )
            },
            totalBytes = files.sumOf { it.sizeBytes },
            transferredBytes = 0L,
            statusMessage = message
        )
    }

    private suspend fun handleSendCancelled(
        files: List<SelectedFileItem>,
        peerName: String,
        peerType: DeviceType,
        method: ConnectionMethod
    ) {
        _sessionState.value = _sessionState.value.copy(
            status = TransferStatus.CANCELLED,
            speedBytesPerSec = 0L,
            etaSeconds = 0L,
            statusMessage = "Transfer cancelled",
            canRetry = true
        )
        files.firstOrNull()?.let { f ->
            historyRepository.recordTransfer(
                TransferHistoryEntity(
                    fileName = f.name,
                    fileSizeBytes = f.sizeBytes,
                    mimeType = f.mimeType,
                    direction = TransferDirection.SENT.name,
                    peerName = peerName,
                    peerDeviceType = peerType.name,
                    connectionMethod = method.displayName,
                    status = TransferStatus.CANCELLED.name,
                    sha256Hex = "",
                    sha256Verified = false,
                    encrypted = true,
                    savedUri = null,
                    averageSpeedBps = 0L,
                    errorMessage = "Cancelled by user"
                )
            )
        }
    }

    private suspend fun handleSendFailure(
        files: List<SelectedFileItem>,
        peerName: String,
        peerType: DeviceType,
        method: ConnectionMethod,
        error: String
    ) {
        _sessionState.value = _sessionState.value.copy(
            status = TransferStatus.FAILED,
            speedBytesPerSec = 0L,
            etaSeconds = 0L,
            statusMessage = "Transfer failed",
            errorMessage = error,
            canRetry = true
        )
        files.firstOrNull()?.let { f ->
            historyRepository.recordTransfer(
                TransferHistoryEntity(
                    fileName = f.name,
                    fileSizeBytes = f.sizeBytes,
                    mimeType = f.mimeType,
                    direction = TransferDirection.SENT.name,
                    peerName = peerName,
                    peerDeviceType = peerType.name,
                    connectionMethod = method.displayName,
                    status = TransferStatus.FAILED.name,
                    sha256Hex = "",
                    sha256Verified = false,
                    encrypted = true,
                    savedUri = null,
                    averageSpeedBps = 0L,
                    errorMessage = error
                )
            )
        }
    }

    private fun activeTransferStatuses() = setOf(
        TransferStatus.CONNECTING,
        TransferStatus.AWAITING_APPROVAL,
        TransferStatus.TRANSFERRING,
        TransferStatus.VERIFYING
    )
}
