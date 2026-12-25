package com.example

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.example.connectivity.WifiDirectState
import com.example.data.AppPreferences
import com.example.model.ConnectionMethod
import com.example.model.DeviceCapabilities
import com.example.model.DeviceType
import com.example.model.DiscoveredDevice
import com.example.model.PairingPayload
import com.example.ui.JaasRoutes
import com.example.ui.TvNavigationRail
import com.example.ui.screens.NearbyDevicesScreen
import com.example.ui.screens.TvReceiverHomeScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ResponsiveLayoutRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val mobileCapabilities = DeviceCapabilities(
        isAndroidTv = false,
        isTablet = false,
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

    private val sampleBluetoothDevice = DiscoveredDevice(
        id = "bt_1",
        name = "Samsung Galaxy S24 Ultra Living Room Media Device",
        deviceType = DeviceType.MOBILE,
        connectionMethod = ConnectionMethod.BLUETOOTH,
        bluetoothAddress = "AA:BB:CC:DD:EE:FF",
        statusText = "Paired"
    )

    @Test
    @Config(qualifiers = "w360dp-h780dp-xhdpi")
    fun `mobile portrait Nearby Devices keeps buttons unclipped and inside card bounds`() {
        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(360.dp, 780.dp)) {
                    NearbyDevicesScreen(
                        nearbyDevices = listOf(sampleBluetoothDevice),
                        lanScanning = false,
                        wifiDirectState = WifiDirectState(),
                        capabilities = mobileCapabilities,
                        selectedFileCount = 0,
                        defaultPort = 54821,
                        onStartDiscovery = {},
                        onScanWifiDirect = {},
                        onConnectWifiDirectPeer = {},
                        onSendToDevice = { _, _ -> },
                        onSendManual = { _, _, _ -> },
                        onSendByQr = { false },
                        onNavigateSendFiles = {},
                        onNavigateProgress = {},
                        onNavigateBack = {},
                        onShowMessage = {}
                    )
                }
            }
        }

        composeTestRule.waitForIdle()

        // Header and quick actions are visible with comfortable minimum widths/heights
        composeTestRule.onNodeWithText("Nearby Devices").assertIsDisplayed()
        val qrBounds = composeTestRule.onNodeWithTag("nearby_scan_qr_button").getUnclippedBoundsInRoot()
        val directBounds = composeTestRule.onNodeWithTag("nearby_scan_p2p_button").getUnclippedBoundsInRoot()
        val manualBounds = composeTestRule.onNodeWithTag("nearby_manual_ip_button").getUnclippedBoundsInRoot()

        assertTrue("Scan QR width should be >= 100dp", (qrBounds.right - qrBounds.left) >= 100.dp)
        assertTrue("Direct width should be >= 100dp", (directBounds.right - directBounds.left) >= 100.dp)
        assertTrue("Manual width should be >= 100dp", (manualBounds.right - manualBounds.left) >= 100.dp)
        assertTrue("Buttons should stay on one horizontal line", qrBounds.top == directBounds.top)

        // Device card keeps Bluetooth badge and Select Files button strictly inside card bounds without overlap
        val cardBounds = composeTestRule.onNodeWithTag("nearby_device_bt_1").getUnclippedBoundsInRoot()
        val badgeBounds = composeTestRule.onNodeWithTag("nearby_device_badge_bt_1", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val actionBounds = composeTestRule.onNodeWithTag("nearby_device_action_bt_1").getUnclippedBoundsInRoot()

        assertTrue("Badge must fit inside card right edge", badgeBounds.right <= cardBounds.right)
        assertTrue("Action button must stay inside card left edge", actionBounds.left >= cardBounds.left)
        assertTrue("Action button must stay inside card right edge", actionBounds.right <= cardBounds.right)
        assertTrue("Action button must stay inside card bottom edge", actionBounds.bottom <= cardBounds.bottom)
        assertTrue("Action button must not overlap Bluetooth badge", actionBounds.top >= badgeBounds.bottom)
        assertTrue("Action button height must meet 48dp touch target", (actionBounds.bottom - actionBounds.top) >= 48.dp)
    }

    @Test
    @Config(qualifiers = "w600dp-h900dp-xhdpi")
    fun `wide screen Nearby Devices arranges action row and card controls horizontally inside bounds`() {
        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(600.dp, 900.dp)) {
                    NearbyDevicesScreen(
                        nearbyDevices = listOf(sampleBluetoothDevice),
                        lanScanning = false,
                        wifiDirectState = WifiDirectState(),
                        capabilities = mobileCapabilities,
                        selectedFileCount = 2,
                        defaultPort = 54821,
                        onStartDiscovery = {},
                        onScanWifiDirect = {},
                        onConnectWifiDirectPeer = {},
                        onSendToDevice = { _, _ -> },
                        onSendManual = { _, _, _ -> },
                        onSendByQr = { false },
                        onNavigateSendFiles = {},
                        onNavigateProgress = {},
                        onNavigateBack = {},
                        onShowMessage = {}
                    )
                }
            }
        }

        composeTestRule.waitForIdle()

        val qrBounds = composeTestRule.onNodeWithTag("nearby_scan_qr_button").getUnclippedBoundsInRoot()
        val directBounds = composeTestRule.onNodeWithTag("nearby_scan_p2p_button").getUnclippedBoundsInRoot()
        val manualBounds = composeTestRule.onNodeWithTag("nearby_manual_ip_button").getUnclippedBoundsInRoot()
        assertEquals(qrBounds.top, directBounds.top)
        assertEquals(directBounds.top, manualBounds.top)
        assertTrue(directBounds.left >= qrBounds.right)
        assertTrue(manualBounds.left >= directBounds.right)

        val cardBounds = composeTestRule.onNodeWithTag("nearby_device_bt_1").getUnclippedBoundsInRoot()
        val actionBounds = composeTestRule.onNodeWithTag("nearby_device_action_bt_1").getUnclippedBoundsInRoot()
        assertTrue(actionBounds.right <= cardBounds.right)
        assertTrue(actionBounds.bottom <= cardBounds.bottom)
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-xhdpi")
    fun `Android TV landscape layout aligns rail pairing panel and receive panel cleanly inside viewport`() {
        var selectedRoute = JaasRoutes.ROUTE_HOME
        var regenerated = false
        var openedSettings = false

        composeTestRule.setContent {
            MaterialTheme {
                Row(modifier = Modifier.size(960.dp, 540.dp)) {
                    TvNavigationRail(
                        currentRoute = selectedRoute,
                        onSelectRoute = { selectedRoute = it }
                    )
                    Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        TvReceiverHomeScreen(
                            preferences = AppPreferences(
                                deviceName = "Living Room Android TV",
                                saveFolderLabel = "USB Drive / Movies"
                            ),
                            isReceiverRunning = true,
                            pairingPin = "482910",
                            pairingPayload = PairingPayload(
                                ipAddress = "192.168.1.45",
                                port = 54821,
                                pin = "482910",
                                deviceName = "Living Room Android TV",
                                deviceType = DeviceType.TV,
                                connectionMethod = ConnectionMethod.SAME_WIFI
                            ),
                            transferHistory = emptyList(),
                            onStartReceiver = {},
                            onStopReceiver = {},
                            onRegeneratePin = { regenerated = true },
                            onOpenFile = { _, _, _ -> },
                            onNavigateHistory = {},
                            onNavigateSettings = { openedSettings = true }
                        )
                    }
                }
            }
        }

        composeTestRule.waitForIdle()

        // Navigation rail has sufficient width and all navigation items exist
        val railBounds = composeTestRule.onNodeWithTag("tv_navigation_rail").getUnclippedBoundsInRoot()
        assertTrue("TV rail should be >= 110dp wide", (railBounds.right - railBounds.left) >= 110.dp)
        composeTestRule.onNodeWithTag("tv_nav_${JaasRoutes.ROUTE_HOME}").assertIsDisplayed()
        composeTestRule.onNodeWithTag("tv_nav_${JaasRoutes.ROUTE_SETTINGS}").performClick()
        assertEquals(JaasRoutes.ROUTE_SETTINGS, selectedRoute)

        // Pairing panel and Received Files panel sit side-by-side inside the 960x540dp viewport
        val pairingBounds = composeTestRule.onNodeWithTag("tv_pairing_panel").getUnclippedBoundsInRoot()
        val receivedBounds = composeTestRule.onNodeWithTag("tv_received_panel").getUnclippedBoundsInRoot()
        assertTrue("Pairing panel starts right of navigation rail", pairingBounds.left >= railBounds.right)
        assertTrue("Received panel sits beside pairing panel", receivedBounds.left >= pairingBounds.right)
        assertTrue("Received panel stays inside TV viewport right edge", receivedBounds.right <= 960.dp)

        // Pairing controls are generous, non-narrow, inside the pairing card, and interactive
        val newCodeBounds = composeTestRule.onNodeWithTag("tv_new_code_button").getUnclippedBoundsInRoot()
        val settingsBounds = composeTestRule.onNodeWithTag("tv_settings_button").getUnclippedBoundsInRoot()
        assertTrue("New Code button must have generous TV width", (newCodeBounds.right - newCodeBounds.left) >= 150.dp)
        assertTrue("Settings button must have generous TV width", (settingsBounds.right - settingsBounds.left) >= 150.dp)
        assertTrue("New Code and Settings stay inside pairing panel", settingsBounds.right <= pairingBounds.right)
        assertTrue("Pairing controls stay inside 540dp TV viewport height", settingsBounds.bottom <= 540.dp)

        composeTestRule.onNodeWithTag("tv_new_code_button").performClick()
        composeTestRule.onNodeWithTag("tv_settings_button").performClick()
        assertTrue(regenerated)
        assertTrue(openedSettings)
    }
}
