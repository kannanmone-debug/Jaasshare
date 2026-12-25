package com.example.ui.screens

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.LocationOff
import androidx.compose.material.icons.filled.Nfc
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.SettingsBrightness
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.connectivity.nfc.NfcReaderManager
import com.example.data.AppPreferences
import com.example.data.SaveLocationManager
import com.example.model.DeviceCapabilities
import com.example.model.VisibilityMode
import com.example.ui.components.JaasTopBar
import com.example.ui.components.TvFolderBrowserDialog
import com.example.ui.theme.AppThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(
    preferences: AppPreferences,
    capabilities: DeviceCapabilities,
    onUpdateThemeMode: (AppThemeMode) -> Unit,
    onUpdateDeviceName: (String) -> Unit,
    onUpdateVisibility: (VisibilityMode) -> Unit,
    onRemoveTrustedDevice: (String) -> Unit,
    onUpdateNfcTapToShare: (Boolean) -> Unit,
    onUpdateRemoveLocationMetadata: (Boolean) -> Unit,
    onUpdateSaveFolder: (Uri?, String) -> Unit,
    onUpdateTransferNotifications: (Boolean) -> Unit,
    onUpdateAutoAcceptTrusted: (Boolean) -> Unit,
    onUpdateAutoDiscovery: (Boolean) -> Unit = {},
    onUpdateAutoConnectTrusted: (Boolean) -> Unit = {},
    onUpdateTvModeOverride: (Boolean) -> Unit,
    onShowMessage: (String) -> Unit = {},
    onNavigateConnectionMethods: () -> Unit,
    onNavigateAbout: () -> Unit,
    onNavigateBack: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var nameInput by remember(preferences.deviceName) { mutableStateOf(preferences.deviceName) }

    var folderErrorMessage by remember { mutableStateOf<String?>(null) }
    var showTvFolderFallbackDialog by remember { mutableStateOf(false) }
    var tvFallbackReason by remember { mutableStateOf<String?>(null) }
    var folderCheckNonce by remember { mutableIntStateOf(0) }
    var savedFolderStatus by remember {
        mutableStateOf<SaveLocationManager.SaveFolderStatus>(
            SaveLocationManager.SaveFolderStatus.DefaultInternal
        )
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                folderCheckNonce++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(preferences.saveFolderUri, preferences.saveFolderLabel, folderCheckNonce) {
        savedFolderStatus = withContext(Dispatchers.IO) {
            SaveLocationManager.inspectSavedFolderStatus(
                context = context,
                savedUriString = preferences.saveFolderUri,
                savedLabel = preferences.saveFolderLabel
            )
        }
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        when (
            val outcome = SaveLocationManager.persistAndValidateDocumentTreeSelection(
                context = context,
                resultCode = result.resultCode,
                data = result.data
            )
        ) {
            is SaveLocationManager.SaveFolderSelectionResult.Success -> {
                folderErrorMessage = null
                onUpdateSaveFolder(outcome.uri, outcome.label)
            }
            SaveLocationManager.SaveFolderSelectionResult.Cancelled -> {
                // Cancelled safely; keep existing saved folder unchanged.
            }
            is SaveLocationManager.SaveFolderSelectionResult.Error -> {
                folderErrorMessage = outcome.message
                onShowMessage(outcome.message)
            }
        }
    }

    val launchFolderPicker: () -> Unit = {
        folderErrorMessage = null
        val intent = SaveLocationManager.buildOpenDocumentTreeIntent(
            context = context,
            initialUriString = preferences.saveFolderUri
        )
        if (SaveLocationManager.isDocumentTreePickerSupported(context, intent)) {
            try {
                folderPickerLauncher.launch(intent)
            } catch (_: ActivityNotFoundException) {
                tvFallbackReason = "System folder picker is not supported on this device. Choose an available storage folder below."
                showTvFolderFallbackDialog = true
            } catch (_: SecurityException) {
                tvFallbackReason = "System folder picker could not be opened on this device. Choose an available storage folder below."
                showTvFolderFallbackDialog = true
            } catch (_: Exception) {
                tvFallbackReason = "Unable to open the system folder picker. Choose an available storage folder below."
                showTvFolderFallbackDialog = true
            }
        } else {
            tvFallbackReason = "System folder picker is not available on this device. Choose an available storage folder below."
            showTvFolderFallbackDialog = true
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            JaasTopBar(
                title = "Settings",
                onNavigateBack = onNavigateBack
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 680.dp)
                    .testTag("settings_list"),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // 1. Theme (Light Mode default, Dark AMOLED Mode, System Default)
                item {
                    SettingsSectionCard(title = "Theme") {
                        AppThemeMode.entries.forEach { mode ->
                            val selected = preferences.themeMode == mode
                            val icon = when (mode) {
                                AppThemeMode.LIGHT -> Icons.Default.LightMode
                                AppThemeMode.DARK_AMOLED -> Icons.Default.DarkMode
                                AppThemeMode.SYSTEM -> Icons.Default.SettingsBrightness
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { onUpdateThemeMode(mode) }
                                    .heightIn(min = 48.dp)
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                                    .testTag("settings_theme_${mode.name.lowercase()}"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Icon(
                                        imageVector = icon,
                                        contentDescription = null,
                                        tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = mode.displayName,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                RadioButton(
                                    selected = selected,
                                    onClick = { onUpdateThemeMode(mode) }
                                )
                            }
                        }
                    }
                }

                // 2. Device Name
                item {
                    SettingsSectionCard(title = "Device Name") {
                        OutlinedTextField(
                            value = nameInput,
                            onValueChange = { nameInput = it.take(32) },
                            label = { Text("Name shown to nearby devices") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_device_name_input")
                        )
                        Button(
                            onClick = { onUpdateDeviceName(nameInput) },
                            enabled = nameInput.isNotBlank() && nameInput.trim() != preferences.deviceName,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("settings_save_name_button")
                        ) {
                            Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Save Name")
                        }
                    }
                }

                // 3. Visibility
                item {
                    SettingsSectionCard(title = "Visibility") {
                        VisibilityMode.entries.forEach { mode ->
                            val selected = preferences.visibilityMode == mode
                            val icon = when (mode) {
                                VisibilityMode.EVERYONE_NEARBY -> Icons.Default.Visibility
                                VisibilityMode.TRUSTED_DEVICES -> Icons.Default.VerifiedUser
                                VisibilityMode.HIDDEN -> Icons.Default.VisibilityOff
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { onUpdateVisibility(mode) }
                                    .heightIn(min = 52.dp)
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                                    .testTag("settings_visibility_${mode.name.lowercase()}"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = icon,
                                        contentDescription = null,
                                        tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Column {
                                        Text(
                                            text = mode.displayName,
                                            style = MaterialTheme.typography.bodyLarge
                                        )
                                        Text(
                                            text = mode.description,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                RadioButton(
                                    selected = selected,
                                    onClick = { onUpdateVisibility(mode) }
                                )
                            }
                        }
                    }
                }

                // 4. Trusted Devices
                item {
                    SettingsSectionCard(title = "Trusted Devices") {
                        if (preferences.trustedDevices.isEmpty()) {
                            Text(
                                text = "No trusted devices yet. When accepting an incoming transfer, check \"Add to Trusted Devices\" to save a device here.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            val sortedTrusted = remember(preferences.trustedDevices) {
                                preferences.trustedDevices.sorted()
                            }
                            sortedTrusted.forEachIndexed { idx, deviceName ->
                                if (idx > 0) {
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.VerifiedUser,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.secondary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Text(
                                            text = deviceName,
                                            style = MaterialTheme.typography.bodyLarge
                                        )
                                    }
                                    IconButton(
                                        onClick = { onRemoveTrustedDevice(deviceName) },
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "Remove $deviceName",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Spacer(modifier = Modifier.height(12.dp))
                        SettingsToggleRow(
                            icon = Icons.Default.Radar,
                            title = "Automatic Device Discovery",
                            subtitle = "Automatically discover compatible JAAS SHARE devices on the same Wi-Fi network.",
                            checked = preferences.autoDiscoveryEnabled,
                            onCheckedChange = onUpdateAutoDiscovery,
                            testTag = "settings_auto_discovery_switch"
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        SettingsToggleRow(
                            icon = Icons.Default.VerifiedUser,
                            title = "Auto Connect Trusted Devices",
                            subtitle = "Connect to previously paired trusted devices automatically without asking for QR or PIN codes.",
                            checked = preferences.autoConnectTrustedDevices,
                            onCheckedChange = onUpdateAutoConnectTrusted,
                            testTag = "settings_auto_connect_switch"
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        SettingsToggleRow(
                            icon = Icons.Default.VerifiedUser,
                            title = "Auto Accept Trusted Transfers",
                            subtitle = "Automatically receive files from paired trusted devices without requiring manual approval.",
                            checked = preferences.autoAcceptTrustedTransfers,
                            onCheckedChange = onUpdateAutoAcceptTrusted,
                            testTag = "settings_auto_accept_switch"
                        )
                    }
                }

                // 5. NFC Tap-to-Share (ONLY shown when device has NFC hardware)
                if (capabilities.hasNfc) {
                    item {
                        SettingsSectionCard(title = "NFC Tap-to-Share") {
                            SettingsToggleRow(
                                icon = Icons.Default.Nfc,
                                title = "Tap phones together to connect",
                                subtitle = if (capabilities.isNfcEnabled) {
                                    "Use NFC for instant pairing before transferring files over Wi-Fi."
                                } else {
                                    "NFC is currently turned off in Android settings."
                                },
                                checked = preferences.nfcTapToShareEnabled,
                                onCheckedChange = onUpdateNfcTapToShare,
                                testTag = "settings_nfc_switch"
                            )
                            if (!capabilities.isNfcEnabled) {
                                OutlinedButton(
                                    onClick = { NfcReaderManager.openNfcSettings(context) },
                                    modifier = Modifier.heightIn(min = 44.dp)
                                ) {
                                    Text("Open Android NFC Settings")
                                }
                            }
                        }
                    }
                }

                // 6. Privacy (Original quality + optional GPS metadata removal on separate copy)
                item {
                    SettingsSectionCard(title = "Privacy") {
                        SettingsToggleRow(
                            icon = Icons.Default.LocationOff,
                            title = "Remove location information before sharing",
                            subtitle = "Removes GPS coordinates from a separate temporary copy of shared photos without changing your original files.",
                            checked = preferences.removeLocationMetadata,
                            onCheckedChange = onUpdateRemoveLocationMetadata,
                            testTag = "settings_privacy_location_switch"
                        )
                    }
                }

                // 7. Received Files Location
                item {
                    SettingsSectionCard(title = "Received Files Location") {
                        Text(
                            text = preferences.saveFolderLabel,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.testTag("settings_save_folder_label")
                        )

                        val activeWarning = folderErrorMessage
                            ?: (savedFolderStatus as? SaveLocationManager.SaveFolderStatus.Unavailable)?.reason
                        if (!activeWarning.isNullOrBlank()) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.errorContainer,
                                modifier = Modifier.testTag("settings_folder_error_banner")
                            ) {
                                Text(
                                    text = activeWarning,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(10.dp)
                                )
                            }
                        }

                        var chooseFocused by remember { mutableStateOf(false) }
                        var resetFocused by remember { mutableStateOf(false) }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = launchFolderPicker,
                                border = if (chooseFocused) {
                                    BorderStroke(2.5.dp, MaterialTheme.colorScheme.onPrimary)
                                } else {
                                    null
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .onFocusChanged { chooseFocused = it.isFocused }
                                    .testTag("settings_choose_folder_button")
                            ) {
                                Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Choose Folder")
                            }
                            if (preferences.saveFolderUri != null) {
                                OutlinedButton(
                                    onClick = {
                                        folderErrorMessage = null
                                        onUpdateSaveFolder(null, SaveLocationManager.DEFAULT_LOCATION_LABEL)
                                    },
                                    border = BorderStroke(
                                        width = if (resetFocused) 2.5.dp else 1.dp,
                                        color = if (resetFocused) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.outline
                                        }
                                    ),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .onFocusChanged { resetFocused = it.isFocused }
                                        .testTag("settings_reset_folder_button")
                                ) {
                                    Text("Reset Default")
                                }
                            }
                        }
                    }
                }

                // 8. Transfer Notifications
                item {
                    SettingsSectionCard(title = "Notifications") {
                        SettingsToggleRow(
                            icon = Icons.Default.Notifications,
                            title = "Transfer Notifications",
                            subtitle = "Show transfer progress and completion alerts.",
                            checked = preferences.transferNotificationsEnabled,
                            onCheckedChange = onUpdateTransferNotifications,
                            testTag = "settings_notifications_switch"
                        )
                    }
                }

                // 9. Navigation Shortcuts (Connection Methods & About JAAS SHARE)
                item {
                    SettingsNavRow(
                        icon = Icons.Default.Hub,
                        title = "Connection Methods",
                        subtitle = "Same Wi-Fi, Wi-Fi Direct, Hotspot, Bluetooth",
                        onClick = onNavigateConnectionMethods,
                        testTag = "settings_connection_methods_row"
                    )
                }

                item {
                    SettingsNavRow(
                        icon = Icons.Default.Info,
                        title = "About JAAS SHARE",
                        subtitle = "Offline, private, ad-free file sharing",
                        onClick = onNavigateAbout,
                        testTag = "settings_about_row"
                    )
                }

                // 10. Android TV Layout Option
                item {
                    SettingsSectionCard(title = "Android TV Interface") {
                        SettingsToggleRow(
                            icon = Icons.Default.Tv,
                            title = if (capabilities.isAndroidTv) "Android TV Mode Active" else "Use Android TV Receiver Layout",
                            subtitle = "Large QR code, remote-friendly D-pad navigation, and direct media playback.",
                            checked = capabilities.isAndroidTv || preferences.tvModeOverride,
                            enabled = !capabilities.isAndroidTv,
                            onCheckedChange = onUpdateTvModeOverride,
                            testTag = "settings_tv_mode_switch"
                        )
                    }
                }

                item { Spacer(modifier = Modifier.height(16.dp)) }
            }
        }

        if (showTvFolderFallbackDialog) {
            TvFolderBrowserDialog(
                fallbackReason = tvFallbackReason,
                onSelectFolder = { selectedUri, label ->
                    showTvFolderFallbackDialog = false
                    folderErrorMessage = null
                    onUpdateSaveFolder(selectedUri, label)
                },
                onDismiss = {
                    showTvFolderFallbackDialog = false
                }
            )
        }
    }
}

@Composable
private fun SettingsToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .weight(1f)
                .padding(end = 10.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}

@Composable
private fun SettingsNavRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    testTag: String
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 58.dp)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = title,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium
            )
            content()
        }
    }
}
