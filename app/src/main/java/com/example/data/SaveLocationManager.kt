package com.example.data

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import java.io.File

/**
 * Handles Default Save Location selection, Android TV SAF compatibility checks,
 * persistable URI permission management, and safe fallback folder browsing using
 * Android's zero-permission app-accessible external storage volumes.
 */
object SaveLocationManager {

    const val DEFAULT_LOCATION_LABEL = "Downloads / JAAS SHARE"

    data class AccessibleStorageRoot(
        val directory: File,
        val displayName: String,
        val isRemovable: Boolean
    )

    sealed class SaveFolderStatus {
        data object DefaultInternal : SaveFolderStatus()
        data class Available(val displayLabel: String) : SaveFolderStatus()
        data class Unavailable(val reason: String) : SaveFolderStatus()
    }

    sealed class SaveFolderSelectionResult {
        data class Success(val uri: Uri, val label: String) : SaveFolderSelectionResult()
        data object Cancelled : SaveFolderSelectionResult()
        data class Error(val message: String) : SaveFolderSelectionResult()
    }

    /**
     * Builds a properly configured ACTION_OPEN_DOCUMENT_TREE intent with explicit
     * read, write, prefix, and persistable URI grant flags for Android mobile and TV.
     */
    fun buildOpenDocumentTreeIntent(
        context: Context,
        initialUriString: String? = null
    ): Intent {
        return Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !initialUriString.isNullOrBlank()) {
                val parsed = runCatching { Uri.parse(initialUriString) }.getOrNull()
                if (parsed != null &&
                    parsed.scheme.equals("content", ignoreCase = true) &&
                    isValidTreeUri(parsed)
                ) {
                    runCatching {
                        val docId = DocumentsContract.getTreeDocumentId(parsed)
                        val initialDocUri = DocumentsContract.buildDocumentUriUsingTree(parsed, docId)
                        putExtra(DocumentsContract.EXTRA_INITIAL_URI, initialDocUri)
                    }
                }
            }
        }
    }

    /**
     * Checks whether the current device (including Android TV) has a real, non-stub
     * Activity capable of handling ACTION_OPEN_DOCUMENT_TREE.
     */
    fun isDocumentTreePickerSupported(
        context: Context,
        intent: Intent = buildOpenDocumentTreeIntent(context)
    ): Boolean {
        return runCatching {
            val resolveInfo = context.packageManager.resolveActivity(
                intent,
                PackageManager.MATCH_DEFAULT_ONLY
            ) ?: return@runCatching false
            val activityInfo = resolveInfo.activityInfo ?: return@runCatching false
            if (!activityInfo.exported) return@runCatching false
            !isKnownStubActivity(activityInfo.packageName, activityInfo.name)
        }.getOrDefault(false)
    }

    internal fun isKnownStubActivity(packageName: String?, className: String?): Boolean {
        val pkg = packageName.orEmpty().lowercase()
        val cls = className.orEmpty().lowercase()
        if (pkg.contains("frameworkpackagestubs") || pkg.contains("packagestub")) return true
        if (cls.contains("stub")) return true
        if (pkg == "android" && cls.contains("unsupported")) return true
        return false
    }

    internal fun isValidTreeUri(uri: Uri): Boolean {
        if (!uri.scheme.equals("content", ignoreCase = true)) return false
        return runCatching {
            DocumentsContract.isTreeUri(uri) &&
                DocumentsContract.getTreeDocumentId(uri).isNotBlank()
        }.getOrDefault(false)
    }

    /**
     * Processes the result of ACTION_OPEN_DOCUMENT_TREE safely:
     * - Returns Cancelled on back press / cancel without throwing.
     * - Takes persistable READ + WRITE URI permissions.
     * - Verifies persisted permission & tree accessibility before accepting.
     */
    fun persistAndValidateDocumentTreeSelection(
        context: Context,
        resultCode: Int,
        data: Intent?,
        verifyTreeReadable: Boolean = true
    ): SaveFolderSelectionResult {
        if (resultCode != Activity.RESULT_OK) {
            return SaveFolderSelectionResult.Cancelled
        }
        val treeUri = data?.data ?: return SaveFolderSelectionResult.Cancelled

        if (!isValidTreeUri(treeUri)) {
            return SaveFolderSelectionResult.Error(
                "The selected item is not a valid folder. Please choose another folder."
            )
        }

        val requiredFlags =
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

        val persisted = try {
            context.contentResolver.takePersistableUriPermission(treeUri, requiredFlags)
            true
        } catch (_: SecurityException) {
            false
        } catch (_: Exception) {
            false
        }

        if (!persisted || !hasPersistedReadWritePermission(context, treeUri)) {
            return SaveFolderSelectionResult.Error(
                "Permission to write to this folder could not be saved. Please choose another folder."
            )
        }

        if (verifyTreeReadable && !isTreeDocumentReachable(context, treeUri)) {
            return SaveFolderSelectionResult.Error(
                "The selected folder is currently unavailable or cannot be accessed. Please choose another folder."
            )
        }

        val displayLabel = resolveTreeDisplayLabel(context, treeUri)
        return SaveFolderSelectionResult.Success(uri = treeUri, label = displayLabel)
    }

    /**
     * Checks whether the previously saved folder (SAF tree URI or app-accessible external folder)
     * is still permitted and available after app restart or USB disconnect.
     */
    fun inspectSavedFolderStatus(
        context: Context,
        savedUriString: String?,
        savedLabel: String,
        verifyTreeReadable: Boolean = true
    ): SaveFolderStatus {
        if (savedUriString.isNullOrBlank()) {
            return SaveFolderStatus.DefaultInternal
        }
        val effectiveLabel = savedLabel.ifBlank { "Selected Folder" }
        val uri = runCatching { Uri.parse(savedUriString) }.getOrNull()
            ?: return SaveFolderStatus.Unavailable(
                "Saved folder location is invalid. Choose another folder or reset to default."
            )

        return when {
            uri.scheme.equals("content", ignoreCase = true) -> {
                if (!isValidTreeUri(uri)) {
                    SaveFolderStatus.Unavailable(
                        "\"$effectiveLabel\" is no longer valid. Please choose another folder."
                    )
                } else if (!hasPersistedReadWritePermission(context, uri)) {
                    SaveFolderStatus.Unavailable(
                        "Permission for \"$effectiveLabel\" was revoked or expired. Select the folder again or choose another folder."
                    )
                } else if (verifyTreeReadable && !isTreeDocumentReachable(context, uri)) {
                    SaveFolderStatus.Unavailable(
                        "\"$effectiveLabel\" is unavailable (storage may be disconnected). Reconnect it or choose another folder."
                    )
                } else {
                    SaveFolderStatus.Available(effectiveLabel)
                }
            }
            uri.scheme.equals("file", ignoreCase = true) -> {
                val resolvedDir = resolveAccessibleFileDirectory(context, savedUriString)
                if (resolvedDir == null) {
                    SaveFolderStatus.Unavailable(
                        "\"$effectiveLabel\" is unavailable (storage may be disconnected). Reconnect it or choose another folder."
                    )
                } else {
                    SaveFolderStatus.Available(effectiveLabel)
                }
            }
            else -> {
                SaveFolderStatus.Unavailable(
                    "Saved folder location is unsupported. Please choose another folder."
                )
            }
        }
    }

    fun hasPersistedReadWritePermission(context: Context, treeUri: Uri): Boolean {
        return runCatching {
            context.contentResolver.persistedUriPermissions.any { permission ->
                permission.uri == treeUri &&
                    permission.isReadPermission &&
                    permission.isWritePermission
            }
        }.getOrDefault(false)
    }

    fun isTreeDocumentReachable(context: Context, treeUri: Uri): Boolean {
        return runCatching {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            context.contentResolver.query(
                docUri,
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
                null,
                null,
                null
            )?.use { cursor ->
                cursor.moveToFirst()
            } ?: false
        }.getOrDefault(false)
    }

    fun resolveTreeDisplayLabel(context: Context, treeUri: Uri): String {
        val queriedName = runCatching {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            context.contentResolver.query(
                docUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) {
                    cursor.getString(0)?.trim()?.takeIf { it.isNotEmpty() }
                } else {
                    null
                }
            }
        }.getOrNull()

        val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull().orEmpty()
        val volumePart = treeDocId.substringBefore(':', "")
        val pathPart = treeDocId.substringAfter(':', "").trim('/')

        val isPrimary = volumePart.equals("primary", ignoreCase = true) || volumePart.isBlank()
        return when {
            !isPrimary && pathPart.isNotBlank() -> "USB ($volumePart) / $pathPart"
            !isPrimary && queriedName != null -> "USB ($volumePart) / $queriedName"
            !isPrimary -> "USB Drive ($volumePart)"
            pathPart.isNotBlank() -> pathPart.replace("/", " / ")
            queriedName != null -> queriedName
            else -> treeUri.lastPathSegment?.substringAfterLast(':')?.ifBlank { "Custom Folder" }
                ?: "Custom Folder"
        }
    }

    fun releaseOldPersistablePermission(
        context: Context,
        oldUriString: String?,
        newUriString: String?
    ) {
        if (oldUriString.isNullOrBlank() || oldUriString == newUriString) return
        val oldUri = runCatching { Uri.parse(oldUriString) }.getOrNull() ?: return
        if (!oldUri.scheme.equals("content", ignoreCase = true)) return
        runCatching {
            context.contentResolver.releasePersistableUriPermission(
                oldUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
    }

    /**
     * Enumerates real, OS-provided, zero-permission writable directories on mounted internal
     * and external/USB storage volumes (for Android TV devices without a system SAF picker).
     */
    fun getAccessibleStorageRoots(context: Context): List<AccessibleStorageRoot> {
        val storageManager = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
        val dirs = runCatching {
            context.getExternalFilesDirs(Environment.DIRECTORY_DOWNLOADS)
        }.getOrNull()?.filterNotNull().orEmpty()

        val seenCanonical = mutableSetOf<String>()
        val roots = mutableListOf<AccessibleStorageRoot>()

        dirs.forEachIndexed { index, dir ->
            val ready = runCatching {
                (dir.exists() || dir.mkdirs()) && dir.isDirectory && dir.canWrite()
            }.getOrDefault(false)
            if (!ready) return@forEachIndexed

            val canonical = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
            if (!seenCanonical.add(canonical)) return@forEachIndexed

            val volume = runCatching { storageManager?.getStorageVolume(dir) }.getOrNull()
            val isRemovable = volume?.isRemovable ?: (index > 0)
            val volumeLabel = runCatching { volume?.getDescription(context) }.getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: if (isRemovable) "External / USB Storage" else "Internal Storage"

            roots.add(
                AccessibleStorageRoot(
                    directory = dir,
                    displayName = volumeLabel,
                    isRemovable = isRemovable
                )
            )
        }

        if (roots.isEmpty()) {
            val fallback = File(context.filesDir, "received").apply { mkdirs() }
            if (fallback.exists() && fallback.isDirectory && fallback.canWrite()) {
                roots.add(
                    AccessibleStorageRoot(
                        directory = fallback,
                        displayName = "App Storage",
                        isRemovable = false
                    )
                )
            }
        }
        return roots
    }

    /**
     * Resolves a saved `file://` URI only if it points to a real, writable directory
     * strictly inside one of the app's OS-provided accessible storage roots.
     */
    fun resolveAccessibleFileDirectory(context: Context, uriString: String?): File? {
        if (uriString.isNullOrBlank()) return null
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return null
        if (!uri.scheme.equals("file", ignoreCase = true)) return null
        val rawPath = uri.path ?: return null
        val targetDir = File(rawPath)
        val canonicalTarget = runCatching { targetDir.canonicalPath }.getOrNull() ?: return null

        val allowedRoots = getAccessibleStorageRoots(context)
        val insideAllowedRoot = allowedRoots.any { root ->
            val canonicalRoot = runCatching { root.directory.canonicalPath }.getOrNull() ?: return@any false
            canonicalTarget == canonicalRoot || canonicalTarget.startsWith(canonicalRoot + File.separator)
        }
        if (!insideAllowedRoot) return null

        return if (targetDir.exists() && targetDir.isDirectory && targetDir.canWrite()) {
            targetDir
        } else {
            null
        }
    }

    fun listChildFolders(directory: File): List<File> {
        return runCatching {
            directory.listFiles()
                ?.filter { it.isDirectory && !it.isHidden && it.canRead() }
                ?.sortedBy { it.name.lowercase() }
                .orEmpty()
        }.getOrDefault(emptyList())
    }

    fun createSubfolderInAccessibleDir(
        context: Context,
        parentDir: File,
        rawName: String
    ): File? {
        val validatedParent = resolveAccessibleFileDirectory(context, Uri.fromFile(parentDir).toString())
            ?: return null
        val cleaned = FileStorageHelper.sanitizeFileName(rawName)
            .replace('.', '_')
            .trim()
            .take(48)
        if (cleaned.isEmpty()) return null
        val newDir = File(validatedParent, cleaned)
        val canonicalParent = runCatching { validatedParent.canonicalPath }.getOrNull() ?: return null
        val canonicalNew = runCatching { newDir.canonicalPath }.getOrNull() ?: return null
        if (!canonicalNew.startsWith(canonicalParent + File.separator)) return null
        return if (newDir.exists() || newDir.mkdirs()) {
            if (newDir.isDirectory && newDir.canWrite()) newDir else null
        } else {
            null
        }
    }

    fun formatAccessibleFolderLabel(root: AccessibleStorageRoot, currentDir: File): String {
        val rootCanonical = runCatching { root.directory.canonicalPath }.getOrDefault(root.directory.absolutePath)
        val currentCanonical = runCatching { currentDir.canonicalPath }.getOrDefault(currentDir.absolutePath)
        if (currentCanonical == rootCanonical) {
            return "${root.displayName} / Downloads"
        }
        val rel = currentCanonical.removePrefix(rootCanonical).trimStart(File.separatorChar)
        return if (rel.isBlank()) {
            "${root.displayName} / Downloads"
        } else {
            "${root.displayName} / ${rel.replace(File.separator, " / ")}"
        }
    }
}
