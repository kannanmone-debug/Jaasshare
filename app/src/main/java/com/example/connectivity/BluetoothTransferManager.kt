package com.example.connectivity

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.example.model.ConnectionMethod
import com.example.model.DeviceType
import com.example.model.DiscoveredDevice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

data class BluetoothState(
    val isSupported: Boolean = false,
    val isEnabled: Boolean = false,
    val isListening: Boolean = false,
    val pairedDevices: List<DiscoveredDevice> = emptyList(),
    val statusMessage: String = "Idle"
)

/**
 * Real Bluetooth RFCOMM fallback transport for small files when Wi-Fi is unavailable.
 */
class BluetoothTransferManager(private val context: Context) {

    companion object {
        const val SERVICE_NAME = "JAAS_SHARE_RFCOMM"
        val SERVICE_UUID: UUID = UUID.fromString("7a9e1c40-5b82-4e3f-9d1a-6c0b8e2f4a19")
        const val RECOMMENDED_MAX_BT_BYTES: Long = 25L * 1024L * 1024L // 25 MB warning threshold
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? = runCatching { btManager?.adapter }.getOrNull()

    private val _state = MutableStateFlow(
        BluetoothState(
            isSupported = adapter != null,
            isEnabled = runCatching { adapter?.isEnabled == true }.getOrDefault(false)
        )
    )
    val state: StateFlow<BluetoothState> = _state.asStateFlow()

    private var serverSocket: BluetoothServerSocket? = null
    private var acceptJob: Job? = null

    @SuppressLint("MissingPermission")
    fun refreshPairedDevices() {
        val bt = adapter ?: run {
            _state.value = BluetoothState(isSupported = false, statusMessage = "Bluetooth not available")
            return
        }
        val enabled = runCatching { bt.isEnabled }.getOrDefault(false)
        if (!enabled) {
            _state.value = _state.value.copy(
                isSupported = true,
                isEnabled = false,
                pairedDevices = emptyList(),
                statusMessage = "Bluetooth is turned off"
            )
            return
        }
        try {
            val bonded = bt.bondedDevices.orEmpty().map { dev ->
                val name = dev.name ?: "Bluetooth Device"
                val type = if (name.contains("TV", ignoreCase = true) || name.contains("Shield", ignoreCase = true)) {
                    DeviceType.TV
                } else {
                    DeviceType.MOBILE
                }
                DiscoveredDevice(
                    id = "bt_${dev.address}",
                    name = name,
                    deviceType = type,
                    connectionMethod = ConnectionMethod.BLUETOOTH,
                    bluetoothAddress = dev.address,
                    statusText = "Paired • Bluetooth Fallback"
                )
            }
            _state.value = _state.value.copy(
                isSupported = true,
                isEnabled = true,
                pairedDevices = bonded,
                statusMessage = if (bonded.isEmpty()) "No paired Bluetooth devices found" else "${bonded.size} paired device(s)"
            )
        } catch (_: SecurityException) {
            _state.value = _state.value.copy(
                isSupported = true,
                isEnabled = true,
                statusMessage = "Bluetooth Connect permission required"
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun startRfcommReceiver(
        onIncomingConnection: (InputStream, OutputStream, Closeable, String) -> Unit
    ) {
        val bt = adapter ?: return
        if (!runCatching { bt.isEnabled }.getOrDefault(false)) {
            _state.value = _state.value.copy(isEnabled = false, statusMessage = "Enable Bluetooth to receive via BT")
            return
        }
        if (acceptJob?.isActive == true) return

        acceptJob = scope.launch {
            var srv: BluetoothServerSocket? = null
            try {
                srv = bt.listenUsingRfcommWithServiceRecord(SERVICE_NAME, SERVICE_UUID)
                serverSocket = srv
                _state.value = _state.value.copy(
                    isEnabled = true,
                    isListening = true,
                    statusMessage = "Listening on Bluetooth RFCOMM"
                )
                while (isActive) {
                    val client: BluetoothSocket = try {
                        srv.accept()
                    } catch (_: IOException) {
                        break
                    }
                    val remoteAddr = runCatching { client.remoteDevice?.address }.getOrNull() ?: "BT Peer"
                    onIncomingConnection(client.inputStream, client.outputStream, client, remoteAddr)
                }
            } catch (e: SecurityException) {
                _state.value = _state.value.copy(
                    isListening = false,
                    statusMessage = "Bluetooth permission required"
                )
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    isListening = false,
                    statusMessage = e.message ?: "Bluetooth listener stopped"
                )
            } finally {
                runCatching { srv?.close() }
                serverSocket = null
                _state.value = _state.value.copy(isListening = false)
            }
        }
    }

    fun stopRfcommReceiver() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        _state.value = _state.value.copy(isListening = false)
    }

    @SuppressLint("MissingPermission")
    fun connectRfcomm(address: String): Triple<InputStream, OutputStream, Closeable> {
        val bt = adapter ?: throw IOException("Bluetooth hardware unavailable")
        if (!bt.isEnabled) throw IOException("Bluetooth is turned off")
        val remote = bt.getRemoteDevice(address)
        runCatching { bt.cancelDiscovery() }
        val socket = remote.createRfcommSocketToServiceRecord(SERVICE_UUID)
        socket.connect()
        return Triple(socket.inputStream, socket.outputStream, socket)
    }

    fun openBluetoothSettings(activityContext: Context) {
        val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { activityContext.startActivity(intent) }
    }
}
