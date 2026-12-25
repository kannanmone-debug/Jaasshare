package com.example

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.example.connectivity.LanDiscoveryManager
import com.example.connectivity.WifiDirectState
import com.example.data.AppPreferences
import com.example.data.FileStorageHelper
import com.example.model.ConnectionMethod
import com.example.model.DeviceCapabilities
import com.example.model.DeviceType
import com.example.model.DiscoveredDevice
import com.example.ui.screens.NearbyDevicesScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DiscoveryAndShareMenuRobolectricTest {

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

    @Test
    fun `extractSharedUris handles ACTION_SEND single file and ClipData fallback`() {
        val photoUri = Uri.parse("content://com.android.providers.media.documents/document/image%3A101")
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, photoUri)
        }

        val extracted = MainActivity.extractSharedUris(sendIntent)
        assertEquals(listOf(photoUri), extracted)

        // ClipData-only share intent from external Gallery / File Manager
        val clipUri = Uri.parse("content://com.google.android.apps.photos.contentprovider/1/2/content")
        val clipOnlyIntent = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            clipData = ClipData.newRawUri("shared_video", clipUri)
        }
        assertEquals(listOf(clipUri), MainActivity.extractSharedUris(clipOnlyIntent))
    }

    @Test
    fun `extractSharedUris handles ACTION_SEND_MULTIPLE mixed file types and rejects unsafe schemes`() {
        val u1 = Uri.parse("content://media/external/images/media/10")
        val u2 = Uri.parse("content://media/external/video/media/20")
        val u3 = Uri.parse("content://com.android.externalstorage.documents/document/primary%3Adocs%2Freport.pdf")
        val unsafeUri = Uri.parse("javascript:alert(1)")

        val multiIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(u1, u2, u3, unsafeUri))
        }

        val extracted = MainActivity.extractSharedUris(multiIntent)
        assertEquals(listOf(u1, u2, u3), extracted)
    }

    @Test
    fun `FileStorageHelper resolveSelectedFile reads readable file and returns null for deleted URI`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempFile = File.createTempFile("jaas_share_test_", ".pdf", context.cacheDir).apply {
            writeBytes("PDF_TEST_CONTENT".toByteArray())
        }
        val validUri = Uri.fromFile(tempFile)
        val resolved = FileStorageHelper.resolveSelectedFile(context, validUri)
        assertNotNull(resolved)
        assertEquals(16L, resolved?.sizeBytes)

        tempFile.delete()
        val deletedResolved = FileStorageHelper.resolveSelectedFile(context, validUri)
        assertNull("Deleted or inaccessible URI must return null safely", deletedResolved)
    }

    @Test
    @Config(qualifiers = "w640dp-h820dp-xhdpi")
    fun `Trusted device auto-connect sends immediately without PIN dialog while unknown device prompts`() {
        val trustedTv = DiscoveredDevice(
            id = "lan_192.168.1.50",
            name = "Living Room Android TV",
            deviceType = DeviceType.TV,
            connectionMethod = ConnectionMethod.SAME_WIFI,
            ipAddress = "192.168.1.50",
            port = 54821,
            statusText = "Connected • Ready to Send",
            isTrusted = true,
            isOnline = true,
            identityFingerprint = LanDiscoveryManager.computeIdentityFingerprint("Living Room Android TV", DeviceType.TV)
        )
        val unknownPhone = DiscoveredDevice(
            id = "lan_192.168.1.60",
            name = "Guest Phone",
            deviceType = DeviceType.MOBILE,
            connectionMethod = ConnectionMethod.SAME_WIFI,
            ipAddress = "192.168.1.60",
            port = 54821,
            statusText = "Ready on Same Wi-Fi",
            isTrusted = false,
            isOnline = true
        )

        var autoSentDevice: DiscoveredDevice? = null
        var autoSentPin: String? = null
        var navigatedToProgress = false

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(640.dp, 820.dp)) {
                    NearbyDevicesScreen(
                        nearbyDevices = listOf(trustedTv, unknownPhone),
                        lanScanning = false,
                        wifiDirectState = WifiDirectState(),
                        capabilities = mobileCapabilities,
                        selectedFileCount = 2,
                        defaultPort = 54821,
                        trustedDevicePins = mapOf("Living Room Android TV" to "849201"),
                        autoConnectTrustedDevices = true,
                        onStartDiscovery = {},
                        onScanWifiDirect = {},
                        onConnectWifiDirectPeer = {},
                        onSendToDevice = { dev, pin ->
                            autoSentDevice = dev
                            autoSentPin = pin
                        },
                        onSendManual = { _, _, _ -> },
                        onSendByQr = { false },
                        onNavigateSendFiles = {},
                        onNavigateProgress = { navigatedToProgress = true },
                        onNavigateBack = {},
                        onShowMessage = {}
                    )
                }
            }
        }

        composeTestRule.waitForIdle()

        // Filter by Android TV category
        composeTestRule.onNodeWithTag("nearby_filter_tv").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Living Room Android TV").assertIsDisplayed()

        // Clicking Send on the Trusted TV auto-connects using its saved PIN without opening ManualIpPinDialog
        composeTestRule.onNodeWithTag("nearby_device_action_lan_192.168.1.50").performClick()
        composeTestRule.waitForIdle()

        assertEquals(trustedTv, autoSentDevice)
        assertEquals("849201", autoSentPin)
        assertTrue(navigatedToProgress)

        // Switch back to All devices and click Send on Unknown Phone -> must prompt for pairing PIN
        composeTestRule.onNodeWithTag("nearby_filter_all").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("nearby_device_action_lan_192.168.1.60").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Connect to Guest Phone").assertIsDisplayed()
    }

    @Test
    fun `AppPreferences matches trusted devices and pins case-insensitively`() {
        val prefs = AppPreferences(
            trustedDevices = setOf("Bedroom Android TV"),
            trustedDevicePins = mapOf("Bedroom Android TV" to "654321")
        )
        assertTrue(prefs.isTrustedDevice("bedroom android tv"))
        assertEquals("654321", prefs.getTrustedPinFor("bedroom android tv"))
        assertFalse(prefs.isTrustedDevice("Unknown Tablet"))
        assertNull(prefs.getTrustedPinFor("Unknown Tablet"))
    }
}
