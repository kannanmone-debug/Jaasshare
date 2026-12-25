package com.example.connectivity

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class HotspotState(
    val isSupported: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O,
    val isActive: Boolean = false,
    val ssid: String? = null,
    val passphrase: String? = null,
    val localIp: String? = null,
    val statusMessage: String = "Off"
)

/**
 * Manages Android LocalOnlyHotspot (API 26+) strictly upon explicit user approval,
 * plus safe navigation to System Hotspot settings without modifying OS settings silently.
 */
class HotspotManager(private val context: Context) {

    private val wifiManager =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null

    private val _state = MutableStateFlow(HotspotState())
    val state: StateFlow<HotspotState> = _state.asStateFlow()

    @SuppressLint("MissingPermission")
    fun startLocalOnlyHotspot() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            _state.value = _state.value.copy(
                isSupported = false,
                statusMessage = "Local Hotspot requires Android 8.0+; use System Hotspot settings"
            )
            return
        }
        val wm = wifiManager ?: run {
            _state.value = _state.value.copy(statusMessage = "Wi-Fi hardware unavailable")
            return
        }
        if (reservation != null) return

        _state.value = _state.value.copy(statusMessage = "Starting local offline hotspot…")
        try {
            wm.startLocalOnlyHotspot(
                object : WifiManager.LocalOnlyHotspotCallback() {
                    override fun onStarted(res: WifiManager.LocalOnlyHotspotReservation) {
                        reservation = res
                        val ssid: String?
                        val passphrase: String?
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            val softAp = res.softApConfiguration
                            ssid = softAp.ssid
                            passphrase = softAp.passphrase
                        } else {
                            @Suppress("DEPRECATION")
                            val cfg = res.wifiConfiguration
                            @Suppress("DEPRECATION")
                            ssid = cfg?.SSID
                            @Suppress("DEPRECATION")
                            passphrase = cfg?.preSharedKey
                        }
                        val hostIp = NetworkUtils.getBestLocalIp(preferHotspot = true) ?: "192.168.43.1"
                        _state.value = HotspotState(
                            isSupported = true,
                            isActive = true,
                            ssid = ssid,
                            passphrase = passphrase,
                            localIp = hostIp,
                            statusMessage = "Local Offline Hotspot Active"
                        )
                    }

                    override fun onStopped() {
                        reservation = null
                        _state.value = HotspotState(
                            isSupported = true,
                            isActive = false,
                            statusMessage = "Hotspot stopped"
                        )
                    }

                    override fun onFailed(reason: Int) {
                        reservation = null
                        val reasonMsg = when (reason) {
                            ERROR_NO_CHANNEL -> "No available Wi-Fi channel"
                            ERROR_TETHERING_DISALLOWED -> "Hotspot disallowed by device policy"
                            ERROR_INCOMPATIBLE_MODE -> "Turn off system tethering or Wi-Fi Direct first"
                            else -> "Could not start local hotspot (code $reason)"
                        }
                        _state.value = HotspotState(
                            isSupported = true,
                            isActive = false,
                            statusMessage = reasonMsg
                        )
                    }
                },
                Handler(Looper.getMainLooper())
            )
        } catch (e: SecurityException) {
            _state.value = _state.value.copy(
                isActive = false,
                statusMessage = "Nearby Wi-Fi / Location permission required to start hotspot"
            )
        } catch (e: Exception) {
            _state.value = _state.value.copy(
                isActive = false,
                statusMessage = e.message ?: "Failed to start local hotspot"
            )
        }
    }

    fun stopLocalOnlyHotspot() {
        runCatching { reservation?.close() }
        reservation = null
        _state.value = HotspotState(
            isSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O,
            isActive = false,
            statusMessage = "Off"
        )
    }

    /**
     * Opens system hotspot/wireless settings so the user can manually manage tethering if preferred.
     */
    fun openSystemHotspotSettings(activityContext: Context) {
        val tetherIntent = Intent(Intent.ACTION_MAIN).apply {
            setClassName("com.android.settings", "com.android.settings.TetherSettings")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val opened = runCatching { activityContext.startActivity(tetherIntent); true }.getOrDefault(false)
        if (!opened) {
            val fallback = Intent(Settings.ACTION_WIRELESS_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { activityContext.startActivity(fallback) }
        }
    }

    fun openSystemWifiSettings(activityContext: Context) {
        val intent = Intent(Settings.ACTION_WIFI_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { activityContext.startActivity(intent) }
    }
}
