package com.example

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppPreferences
import com.example.data.FileStorageHelper
import com.example.data.SaveLocationManager
import com.example.model.DeviceCapabilities
import com.example.model.DeviceType
import com.example.ui.screens.SettingsScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SaveLocationRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val tvCapabilities = DeviceCapabilities(
        isAndroidTv = true,
        isTablet = false,
        hasWifi = true,
        isWifiEnabled = true,
        hasWifiDirect = false,
        supportsLocalOnlyHotspot = false,
        hasBluetooth = true,
        isBluetoothEnabled = true,
        hasCamera = false,
        hasNfc = false,
        isNfcEnabled = false,
        hasNfcHce = false
    )

    @Test
    fun `buildOpenDocumentTreeIntent configures SAF action and persistable read write flags`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val existingTreeUri = "content://com.android.externalstorage.documents/tree/primary%3ADownload%2FJAAS"
        val intent = SaveLocationManager.buildOpenDocumentTreeIntent(context, existingTreeUri)

        assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, intent.action)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertTrue(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
        assertTrue(intent.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0)
        assertTrue(intent.flags and Intent.FLAG_GRANT_PREFIX_URI_PERMISSION != 0)
        val initialUri = intent.getParcelableExtra<Uri>(DocumentsContract.EXTRA_INITIAL_URI)
        assertNotNull(initialUri)
    }

    @Test
    fun `isDocumentTreePickerSupported returns false when TV has no handler or only FrameworkPackageStubs`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val shadowPm = Shadows.shadowOf(context.packageManager)
        val intent = SaveLocationManager.buildOpenDocumentTreeIntent(context)

        // 1. No activity registered at all (missing DocumentsUI on Android TV)
        assertFalse(SaveLocationManager.isDocumentTreePickerSupported(context, intent))

        // 2. Android TV FrameworkPackageStubs registered (stub activity)
        val stubResolve = ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = "com.android.tv.frameworkpackagestubs"
                name = "com.android.tv.frameworkpackagestubs.Stubs\$DocumentsStub"
                exported = true
            }
        }
        shadowPm.addResolveInfoForIntent(intent, stubResolve)
        assertFalse(SaveLocationManager.isDocumentTreePickerSupported(context, intent))
    }

    @Test
    fun `isDocumentTreePickerSupported returns true when real DocumentsUI is installed`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val shadowPm = Shadows.shadowOf(context.packageManager)
        val intent = SaveLocationManager.buildOpenDocumentTreeIntent(context)

        val realDocsResolve = ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = "com.google.android.documentsui"
                name = "com.android.documentsui.picker.PickActivity"
                exported = true
            }
        }
        shadowPm.addResolveInfoForIntent(intent, realDocsResolve)
        assertTrue(SaveLocationManager.isDocumentTreePickerSupported(context, intent))
    }

    @Test
    fun `cancelled SAF folder selection returns Cancelled safely`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cancelledResult = SaveLocationManager.persistAndValidateDocumentTreeSelection(
            context = context,
            resultCode = Activity.RESULT_CANCELED,
            data = null
        )
        assertTrue(cancelledResult is SaveLocationManager.SaveFolderSelectionResult.Cancelled)

        val nullUriResult = SaveLocationManager.persistAndValidateDocumentTreeSelection(
            context = context,
            resultCode = Activity.RESULT_OK,
            data = Intent()
        )
        assertTrue(nullUriResult is SaveLocationManager.SaveFolderSelectionResult.Cancelled)
    }

    @Test
    fun `valid SAF tree URI persists permissions and detects revoked permissions`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val treeUri = Uri.parse("content://com.android.externalstorage.documents/tree/1A2B-3C4D%3AMovies")
        val resultIntent = Intent().apply {
            data = treeUri
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }

        val outcome = SaveLocationManager.persistAndValidateDocumentTreeSelection(
            context = context,
            resultCode = Activity.RESULT_OK,
            data = resultIntent,
            verifyTreeReadable = false
        )
        assertTrue(outcome is SaveLocationManager.SaveFolderSelectionResult.Success)
        val success = outcome as SaveLocationManager.SaveFolderSelectionResult.Success
        assertEquals(treeUri, success.uri)
        assertTrue(success.label.contains("Movies"))
        assertTrue(SaveLocationManager.hasPersistedReadWritePermission(context, treeUri))

        // Restore check while permission is active
        val statusAvailable = SaveLocationManager.inspectSavedFolderStatus(
            context = context,
            savedUriString = treeUri.toString(),
            savedLabel = success.label,
            verifyTreeReadable = false
        )
        assertTrue(statusAvailable is SaveLocationManager.SaveFolderStatus.Available)

        // Revoke permission and confirm clear Unavailable status
        SaveLocationManager.releaseOldPersistablePermission(context, treeUri.toString(), null)
        val statusRevoked = SaveLocationManager.inspectSavedFolderStatus(
            context = context,
            savedUriString = treeUri.toString(),
            savedLabel = success.label,
            verifyTreeReadable = false
        )
        assertTrue(statusRevoked is SaveLocationManager.SaveFolderStatus.Unavailable)
    }

    @Test
    fun `fallback TV storage roots create subfolder reject unsafe paths and commit received file`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val roots = SaveLocationManager.getAccessibleStorageRoots(context)
        assertTrue(roots.isNotEmpty())

        val root = roots.first()
        val createdSubfolder = SaveLocationManager.createSubfolderInAccessibleDir(
            context = context,
            parentDir = root.directory,
            rawName = "TV_Received"
        )
        assertNotNull(createdSubfolder)
        val folderUri = Uri.fromFile(createdSubfolder!!)

        // Validated as available
        val status = SaveLocationManager.inspectSavedFolderStatus(
            context = context,
            savedUriString = folderUri.toString(),
            savedLabel = "TV_Received"
        )
        assertTrue(status is SaveLocationManager.SaveFolderStatus.Available)
        assertTrue(FileStorageHelper.isSafTreeAvailable(context, folderUri.toString()))

        // Reject arbitrary path outside app-accessible storage roots
        assertNull(SaveLocationManager.resolveAccessibleFileDirectory(context, "file:///system/bin"))

        // Commit a real verified temp file into the chosen fallback folder
        val partFile = FileStorageHelper.createTempPartFile(context, "sample.txt")
        partFile.writeText("JAAS SHARE TV TEST")
        val savedUri = FileStorageHelper.commitVerifiedFile(
            context = context,
            tempPartFile = partFile,
            fileName = "sample.txt",
            mimeType = "text/plain",
            customTreeUriString = folderUri.toString()
        )
        assertNotNull(savedUri)
        val committedFile = File(createdSubfolder, "sample.txt")
        assertTrue(committedFile.exists())
        assertEquals("JAAS SHARE TV TEST", committedFile.readText())
    }

    @Test
    fun `Android TV Settings Choose Folder opens fallback dialog without crashing and supports cancel and select`() {
        var savedUri: Uri? = null
        var savedLabel = SaveLocationManager.DEFAULT_LOCATION_LABEL

        composeTestRule.setContent {
            MaterialTheme {
                SettingsScreen(
                    preferences = AppPreferences(
                        saveFolderUri = savedUri?.toString(),
                        saveFolderLabel = savedLabel
                    ),
                    capabilities = tvCapabilities,
                    onUpdateThemeMode = {},
                    onUpdateDeviceName = {},
                    onUpdateVisibility = {},
                    onRemoveTrustedDevice = {},
                    onUpdateNfcTapToShare = {},
                    onUpdateRemoveLocationMetadata = {},
                    onUpdateSaveFolder = { uri, label ->
                        savedUri = uri
                        savedLabel = label
                    },
                    onUpdateTransferNotifications = {},
                    onUpdateAutoAcceptTrusted = {},
                    onUpdateTvModeOverride = {},
                    onNavigateConnectionMethods = {},
                    onNavigateAbout = {},
                    onNavigateBack = {}
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_list")
            .performScrollToNode(hasTestTag("settings_choose_folder_button"))
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_choose_folder_button").performClick()
        composeTestRule.waitForIdle()

        // Fallback TV dialog opens instead of crashing with ActivityNotFoundException
        composeTestRule.onNodeWithTag("tv_folder_browser_dialog").assertIsDisplayed()

        // Cancel safely keeps folder unchanged
        composeTestRule.onNodeWithTag("tv_folder_cancel_button").performClick()
        composeTestRule.waitForIdle()
        assertNull(savedUri)

        // Open again and select current folder
        composeTestRule.onNodeWithTag("settings_choose_folder_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("tv_folder_select_current_button").performClick()
        composeTestRule.waitForIdle()

        assertNotNull(savedUri)
        assertTrue(savedLabel.isNotBlank())
    }

    @Test
    fun `Settings displays clear error banner when previously saved folder permission is revoked`() {
        composeTestRule.setContent {
            MaterialTheme {
                SettingsScreen(
                    preferences = AppPreferences(
                        saveFolderUri = "content://com.android.externalstorage.documents/tree/DEAD-BEEF%3ATV",
                        saveFolderLabel = "USB (DEAD-BEEF) / TV"
                    ),
                    capabilities = tvCapabilities,
                    onUpdateThemeMode = {},
                    onUpdateDeviceName = {},
                    onUpdateVisibility = {},
                    onRemoveTrustedDevice = {},
                    onUpdateNfcTapToShare = {},
                    onUpdateRemoveLocationMetadata = {},
                    onUpdateSaveFolder = { _, _ -> },
                    onUpdateTransferNotifications = {},
                    onUpdateAutoAcceptTrusted = {},
                    onUpdateTvModeOverride = {},
                    onNavigateConnectionMethods = {},
                    onNavigateAbout = {},
                    onNavigateBack = {}
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_list")
            .performScrollToNode(hasTestTag("settings_choose_folder_button"))
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_folder_error_banner").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_reset_folder_button").assertIsDisplayed()
    }
}
