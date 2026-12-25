package com.example.data

import android.content.Context
import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.VisibilityMode
import com.example.ui.theme.AppThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.jaasDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "jaas_share_prefs"
)

data class AppPreferences(
    val deviceName: String = defaultDeviceName(),
    val transferPort: Int = DEFAULT_TRANSFER_PORT,
    val encryptTransfers: Boolean = true,
    val saveFolderUri: String? = null,
    val saveFolderLabel: String = "Downloads / JAAS SHARE",
    val tvModeOverride: Boolean = false,
    val themeMode: AppThemeMode = AppThemeMode.LIGHT,
    val visibilityMode: VisibilityMode = VisibilityMode.EVERYONE_NEARBY,
    val trustedDevices: Set<String> = emptySet(),
    val trustedDevicePins: Map<String, String> = emptyMap(),
    val nfcTapToShareEnabled: Boolean = true,
    val removeLocationMetadata: Boolean = false,
    val transferNotificationsEnabled: Boolean = true,
    val autoAcceptTrustedTransfers: Boolean = true,
    val autoDiscoveryEnabled: Boolean = true,
    val autoConnectTrustedDevices: Boolean = true
) {
    fun getTrustedPinFor(deviceName: String): String? {
        val target = deviceName.trim().lowercase()
        return trustedDevicePins.entries.firstOrNull { it.key.lowercase() == target }?.value
    }

    fun isTrustedDevice(deviceName: String): Boolean {
        val target = deviceName.trim()
        if (target.isEmpty()) return false
        return trustedDevices.any { it.equals(target, ignoreCase = true) } ||
            trustedDevicePins.keys.any { it.equals(target, ignoreCase = true) }
    }

    companion object {
        const val DEFAULT_TRANSFER_PORT = 54821

        fun defaultDeviceName(): String {
            val brand = Build.MANUFACTURER.orEmpty().trim()
            val model = Build.MODEL.orEmpty().trim()
            val raw = when {
                model.isBlank() -> "JAAS Device"
                brand.isNotBlank() && model.startsWith(brand, ignoreCase = true) -> model
                brand.isNotBlank() -> "${brand.replaceFirstChar { it.uppercase() }} $model"
                else -> model
            }
            return raw.take(28)
        }
    }
}

class AppPreferencesRepository(private val context: Context) {

    private object Keys {
        val DEVICE_NAME = stringPreferencesKey("device_name")
        val TRANSFER_PORT = intPreferencesKey("transfer_port")
        val ENCRYPT_TRANSFERS = booleanPreferencesKey("encrypt_transfers")
        val SAVE_FOLDER_URI = stringPreferencesKey("save_folder_uri")
        val SAVE_FOLDER_LABEL = stringPreferencesKey("save_folder_label")
        val TV_MODE_OVERRIDE = booleanPreferencesKey("tv_mode_override")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val VISIBILITY_MODE = stringPreferencesKey("visibility_mode")
        val TRUSTED_DEVICES = stringSetPreferencesKey("trusted_devices")
        val TRUSTED_DEVICE_PINS = stringSetPreferencesKey("trusted_device_pins")
        val NFC_TAP_ENABLED = booleanPreferencesKey("nfc_tap_enabled")
        val REMOVE_LOCATION_METADATA = booleanPreferencesKey("remove_location_metadata")
        val TRANSFER_NOTIFICATIONS = booleanPreferencesKey("transfer_notifications")
        val AUTO_ACCEPT_TRUSTED = booleanPreferencesKey("auto_accept_trusted")
        val AUTO_DISCOVERY_ENABLED = booleanPreferencesKey("auto_discovery_enabled")
        val AUTO_CONNECT_TRUSTED = booleanPreferencesKey("auto_connect_trusted")
    }

    val preferencesFlow: Flow<AppPreferences> = context.jaasDataStore.data.map { prefs ->
        val savedTheme = runCatching {
            AppThemeMode.valueOf(prefs[Keys.THEME_MODE] ?: AppThemeMode.LIGHT.name)
        }.getOrDefault(AppThemeMode.LIGHT)

        val savedVisibility = runCatching {
            VisibilityMode.valueOf(prefs[Keys.VISIBILITY_MODE] ?: VisibilityMode.EVERYONE_NEARBY.name)
        }.getOrDefault(VisibilityMode.EVERYONE_NEARBY)

        val rawPins = prefs[Keys.TRUSTED_DEVICE_PINS] ?: emptySet()
        val parsedPins = buildMap {
            rawPins.forEach { entry ->
                val sep = entry.lastIndexOf("::")
                if (sep > 0) {
                    val name = entry.substring(0, sep).trim()
                    val pin = entry.substring(sep + 2).trim()
                    if (name.isNotEmpty() && pin.isNotEmpty()) {
                        put(name, pin)
                    }
                }
            }
        }
        val combinedTrusted = (prefs[Keys.TRUSTED_DEVICES] ?: emptySet()) + parsedPins.keys

        AppPreferences(
            deviceName = prefs[Keys.DEVICE_NAME]?.takeIf { it.isNotBlank() }
                ?: AppPreferences.defaultDeviceName(),
            transferPort = (prefs[Keys.TRANSFER_PORT] ?: AppPreferences.DEFAULT_TRANSFER_PORT)
                .coerceIn(10240, 65000),
            encryptTransfers = prefs[Keys.ENCRYPT_TRANSFERS] ?: true,
            saveFolderUri = prefs[Keys.SAVE_FOLDER_URI],
            saveFolderLabel = prefs[Keys.SAVE_FOLDER_LABEL] ?: "Downloads / JAAS SHARE",
            tvModeOverride = prefs[Keys.TV_MODE_OVERRIDE] ?: false,
            themeMode = savedTheme,
            visibilityMode = savedVisibility,
            trustedDevices = combinedTrusted,
            trustedDevicePins = parsedPins,
            nfcTapToShareEnabled = prefs[Keys.NFC_TAP_ENABLED] ?: true,
            removeLocationMetadata = prefs[Keys.REMOVE_LOCATION_METADATA] ?: false,
            transferNotificationsEnabled = prefs[Keys.TRANSFER_NOTIFICATIONS] ?: true,
            autoAcceptTrustedTransfers = prefs[Keys.AUTO_ACCEPT_TRUSTED] ?: true,
            autoDiscoveryEnabled = prefs[Keys.AUTO_DISCOVERY_ENABLED] ?: true,
            autoConnectTrustedDevices = prefs[Keys.AUTO_CONNECT_TRUSTED] ?: true
        )
    }

    suspend fun updateDeviceName(name: String) {
        val cleaned = name.trim().take(32)
        if (cleaned.isNotEmpty()) {
            context.jaasDataStore.edit { it[Keys.DEVICE_NAME] = cleaned }
        }
    }

    suspend fun updateTransferPort(port: Int) {
        val safePort = port.coerceIn(10240, 65000)
        context.jaasDataStore.edit { it[Keys.TRANSFER_PORT] = safePort }
    }

    suspend fun updateEncryptTransfers(enabled: Boolean) {
        context.jaasDataStore.edit { it[Keys.ENCRYPT_TRANSFERS] = enabled }
    }

    suspend fun updateSaveFolder(uri: String?, label: String) {
        context.jaasDataStore.edit { prefs ->
            if (uri == null) {
                prefs.remove(Keys.SAVE_FOLDER_URI)
            } else {
                prefs[Keys.SAVE_FOLDER_URI] = uri
            }
            prefs[Keys.SAVE_FOLDER_LABEL] = label
        }
    }

    suspend fun updateTvModeOverride(enabled: Boolean) {
        context.jaasDataStore.edit { it[Keys.TV_MODE_OVERRIDE] = enabled }
    }

    suspend fun updateThemeMode(mode: AppThemeMode) {
        context.jaasDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun updateVisibilityMode(mode: VisibilityMode) {
        context.jaasDataStore.edit { it[Keys.VISIBILITY_MODE] = mode.name }
    }

    suspend fun addTrustedDevice(deviceName: String, pin: String? = null) {
        val cleaned = deviceName.trim()
        if (cleaned.isNotEmpty()) {
            context.jaasDataStore.edit { prefs ->
                val current = prefs[Keys.TRUSTED_DEVICES] ?: emptySet()
                prefs[Keys.TRUSTED_DEVICES] = current + cleaned
                val cleanPin = pin?.trim().orEmpty()
                if (cleanPin.length >= 4) {
                    val existingPins = (prefs[Keys.TRUSTED_DEVICE_PINS] ?: emptySet())
                        .filterNot { it.substringBeforeLast("::").equals(cleaned, ignoreCase = true) }
                        .toSet()
                    prefs[Keys.TRUSTED_DEVICE_PINS] = existingPins + "$cleaned::$cleanPin"
                }
            }
        }
    }

    suspend fun removeTrustedDevice(deviceName: String) {
        val target = deviceName.trim()
        context.jaasDataStore.edit { prefs ->
            val current = prefs[Keys.TRUSTED_DEVICES] ?: emptySet()
            prefs[Keys.TRUSTED_DEVICES] = current.filterNot { it.equals(target, ignoreCase = true) }.toSet()
            val currentPins = prefs[Keys.TRUSTED_DEVICE_PINS] ?: emptySet()
            prefs[Keys.TRUSTED_DEVICE_PINS] = currentPins
                .filterNot { it.substringBeforeLast("::").equals(target, ignoreCase = true) }
                .toSet()
        }
    }

    suspend fun updateNfcTapToShareEnabled(enabled: Boolean) {
        context.jaasDataStore.edit { it[Keys.NFC_TAP_ENABLED] = enabled }
    }

    suspend fun updateRemoveLocationMetadata(enabled: Boolean) {
        context.jaasDataStore.edit { it[Keys.REMOVE_LOCATION_METADATA] = enabled }
    }

    suspend fun updateTransferNotificationsEnabled(enabled: Boolean) {
        context.jaasDataStore.edit { it[Keys.TRANSFER_NOTIFICATIONS] = enabled }
    }

    suspend fun updateAutoAcceptTrustedTransfers(enabled: Boolean) {
        context.jaasDataStore.edit { it[Keys.AUTO_ACCEPT_TRUSTED] = enabled }
    }

    suspend fun updateAutoDiscoveryEnabled(enabled: Boolean) {
        context.jaasDataStore.edit { it[Keys.AUTO_DISCOVERY_ENABLED] = enabled }
    }

    suspend fun updateAutoConnectTrustedDevices(enabled: Boolean) {
        context.jaasDataStore.edit { it[Keys.AUTO_CONNECT_TRUSTED] = enabled }
    }
}
