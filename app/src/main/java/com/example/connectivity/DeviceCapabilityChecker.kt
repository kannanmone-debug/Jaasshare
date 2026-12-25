package com.example.connectivity

import android.app.UiModeManager
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.wifi.WifiManager
import android.nfc.NfcAdapter
import android.os.Build
import com.example.model.DeviceCapabilities

object DeviceCapabilityChecker {

    fun inspect(context: Context): DeviceCapabilities {
        val pm = context.packageManager
        val uiModeManager = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        val isTv = (uiModeManager?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION) ||
            pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)

        val smallestWidthDp = context.resources.configuration.smallestScreenWidthDp
        val isTablet = !isTv && smallestWidthDp >= 600

        val hasWifi = pm.hasSystemFeature(PackageManager.FEATURE_WIFI)
        val hasWifiDirect = pm.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)
        val hasBluetooth = pm.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH)
        val hasCamera = pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)

        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val isWifiEnabled = runCatching { wifiManager?.isWifiEnabled == true }.getOrDefault(false)

        val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val btAdapter = runCatching { btManager?.adapter }.getOrNull()
        val isBluetoothEnabled = runCatching { btAdapter?.isEnabled == true }.getOrDefault(false)

        val hasNfcFeature = pm.hasSystemFeature(PackageManager.FEATURE_NFC)
        val nfcAdapter = runCatching { NfcAdapter.getDefaultAdapter(context) }.getOrNull()
        val hasNfc = hasNfcFeature && nfcAdapter != null
        val isNfcEnabled = runCatching { nfcAdapter?.isEnabled == true }.getOrDefault(false)
        val hasNfcHce = hasNfc && pm.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION)

        val supportsLocalOnlyHotspot = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && hasWifi && !isTv

        return DeviceCapabilities(
            isAndroidTv = isTv,
            isTablet = isTablet,
            hasWifi = hasWifi,
            isWifiEnabled = isWifiEnabled,
            hasWifiDirect = hasWifiDirect,
            supportsLocalOnlyHotspot = supportsLocalOnlyHotspot,
            hasBluetooth = hasBluetooth && btAdapter != null,
            isBluetoothEnabled = isBluetoothEnabled,
            hasCamera = hasCamera,
            hasNfc = hasNfc,
            isNfcEnabled = isNfcEnabled,
            hasNfcHce = hasNfcHce
        )
    }
}
