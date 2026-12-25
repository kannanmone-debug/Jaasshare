package com.example

import android.app.Application
import com.example.connectivity.BluetoothTransferManager
import com.example.connectivity.DirectIpTransferManager
import com.example.connectivity.HotspotManager
import com.example.connectivity.LanDiscoveryManager
import com.example.connectivity.WifiDirectManager
import com.example.data.AppPreferencesRepository
import com.example.data.JaasShareDatabase
import com.example.data.TransferHistoryRepository
import com.example.transfer.SocketTransferEngine

class JaasShareApplication : Application() {

    lateinit var preferencesRepository: AppPreferencesRepository
        private set
    lateinit var historyRepository: TransferHistoryRepository
        private set
    lateinit var transferEngine: SocketTransferEngine
        private set
    lateinit var lanDiscoveryManager: LanDiscoveryManager
        private set
    lateinit var wifiDirectManager: WifiDirectManager
        private set
    lateinit var hotspotManager: HotspotManager
        private set
    lateinit var bluetoothManager: BluetoothTransferManager
        private set
    lateinit var directIpTransferManager: DirectIpTransferManager
        private set

    override fun onCreate() {
        super.onCreate()
        preferencesRepository = AppPreferencesRepository(this)
        val db = JaasShareDatabase.getInstance(this)
        historyRepository = TransferHistoryRepository(db.transferHistoryDao())
        transferEngine = SocketTransferEngine(this, historyRepository)
        lanDiscoveryManager = LanDiscoveryManager(this)
        wifiDirectManager = WifiDirectManager(this)
        hotspotManager = HotspotManager(this)
        bluetoothManager = BluetoothTransferManager(this)
        directIpTransferManager = DirectIpTransferManager(this)
    }

    override fun onTerminate() {
        transferEngine.stopTcpReceiver()
        lanDiscoveryManager.shutdown()
        wifiDirectManager.shutdown()
        hotspotManager.stopLocalOnlyHotspot()
        bluetoothManager.stopRfcommReceiver()
        directIpTransferManager.shutdown()
        super.onTerminate()
    }
}
