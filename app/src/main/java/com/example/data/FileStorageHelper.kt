package com.example.data

import android.app.Activity
import android.app.UiModeManager
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.system.Os
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.example.model.SelectedFileItem
import com.example.model.UsbStorageInfo
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.UUID

object FileStorageHelper {

    const val SUBFOLDER_NAME = "JAAS SHARE"
    private const val TAG = "FileStorageHelper"
    private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    private const val MAX_FOLDER_DEPTH = 12
    private const val MAX_FOLDER_FILES = 2000

    data class FolderResolveResult(
        val folderName: String,
        val files: List<SelectedFileItem>,
        val skippedCount: Int
    )

    data class DirectSafPartHandle(
        val partUri: Uri,
        val parentDirUri: Uri,
        val finalFileName: String,
        val mimeType: String
    )

    /**
     * Reads metadata from a Storage Access Framework URI without requesting any storage permissions.
     * Returns null if the URI is deleted, unavailable, or lacks read permission.
     */
    fun resolveSelectedFile(context: Context, uri: Uri): SelectedFileItem? {
        val resolver = context.contentResolver
        var displayName: String? = null
        var sizeBytes = -1L

        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIdx >= 0) displayName = cursor.getString(nameIdx)
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) sizeBytes = cursor.getLong(sizeIdx)
                    }
                }
        }

        if (sizeBytes < 0L) {
            runCatching {
                resolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    if (afd.length >= 0L) sizeBytes = afd.length
                }
            }
        }

        // Verify that the content stream can actually be opened (gracefully rejects deleted or permission-revoked URIs)
        val isReadable = runCatching {
            resolver.openInputStream(uri)?.use { true } ?: false
        }.getOrDefault(false)
        if (!isReadable) return null

        val sanitizedName = sanitizeFileName(
            displayName ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file_${System.currentTimeMillis()}"
        )
        val mimeType = resolver.getType(uri) ?: guessMimeType(sanitizedName)

        return SelectedFileItem(
            id = UUID.randomUUID().toString(),
            uri = uri,
            name = sanitizedName,
            sizeBytes = sizeBytes.coerceAtLeast(0L),
            mimeType = mimeType
        )
    }

    /**
     * Strict filename sanitization preventing path traversal (../, /, \, control chars).
     */
    fun sanitizeFileName(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\')
        val cleaned = base.replace(Regex("[\\x00-\\x1F:*?\"<>|]"), "_").trim()
        val safe = when {
            cleaned.isEmpty() || cleaned == "." || cleaned == ".." -> "jaas_file_${System.currentTimeMillis()}"
            cleaned.startsWith(".") -> "file$cleaned"
            else -> cleaned
        }
        return safe.take(180)
    }

    /**
     * Strict relative folder path sanitization for Folder Sharing.
     * Prevents path traversal (`..`), absolute paths, drive letters, backslashes, and control characters.
     */
    fun sanitizeRelativePath(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val normalized = raw.replace('\\', '/').trim()
        val segments = normalized.split('/')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "." && it != ".." }
            .mapNotNull { seg ->
                val cleaned = seg.replace(Regex("[\\x00-\\x1F:*?\"<>|]"), "_").trim()
                when {
                    cleaned.isEmpty() || cleaned == "." || cleaned == ".." -> null
                    cleaned.startsWith(".") -> "dir$cleaned"
                    else -> cleaned.take(64)
                }
            }
            .take(MAX_FOLDER_DEPTH)
        return segments.joinToString("/").take(360)
    }

    /**
     * Recursively resolves all readable files inside a user-selected SAF folder tree.
     * Never accesses files outside the granted tree URI and skips unreadable entries gracefully.
     */
    fun resolveFolderTree(context: Context, treeUri: Uri): FolderResolveResult {
        val resolver = context.contentResolver
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
        val rootDisplayName = runCatching {
            resolver.query(rootDocUri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null }
        }.getOrNull()
        val folderName = sanitizeRelativePath(
            rootDisplayName ?: rootDocId.substringAfterLast(':').substringAfterLast('/').ifBlank { "SharedFolder" }
        ).ifBlank { "SharedFolder" }

        val collected = mutableListOf<SelectedFileItem>()
        var skipped = 0
        val visitedDirs = mutableSetOf<String>()

        fun walk(dirDocId: String, currentRelPath: String, depth: Int) {
            if (depth > MAX_FOLDER_DEPTH || collected.size >= MAX_FOLDER_FILES) return
            if (!visitedDirs.add(dirDocId)) return

            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirDocId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE
            )
            val cursor = runCatching {
                resolver.query(childrenUri, projection, null, null, null)
            }.getOrNull()

            if (cursor == null) {
                skipped++
                return
            }

            cursor.use { c ->
                val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)

                while (c.moveToNext() && collected.size < MAX_FOLDER_FILES) {
                    val childId = if (idIdx >= 0 && !c.isNull(idIdx)) c.getString(idIdx) else continue
                    val rawName = if (nameIdx >= 0 && !c.isNull(nameIdx)) c.getString(nameIdx) else "item"
                    val rawMime = if (mimeIdx >= 0 && !c.isNull(mimeIdx)) c.getString(mimeIdx) else ""
                    val rawSize = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx) else -1L

                    if (rawMime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        val subSeg = sanitizeRelativePath(rawName)
                        if (subSeg.isNotEmpty()) {
                            val nextPath = if (currentRelPath.isEmpty()) subSeg else "$currentRelPath/$subSeg"
                            walk(childId, nextPath, depth + 1)
                        }
                    } else {
                        val safeName = sanitizeFileName(rawName)
                        val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                        val resolvedSize = if (rawSize >= 0L) rawSize else {
                            runCatching {
                                resolver.openAssetFileDescriptor(childUri, "r")?.use { it.length } ?: 0L
                            }.getOrDefault(-1L)
                        }
                        if (resolvedSize < 0L) {
                            skipped++
                            continue
                        }
                        val effectiveMime = rawMime.takeIf { it.isNotBlank() && it != "application/octet-stream" }
                            ?: guessMimeType(safeName)
                        collected.add(
                            SelectedFileItem(
                                id = UUID.randomUUID().toString(),
                                uri = childUri,
                                name = safeName,
                                sizeBytes = resolvedSize.coerceAtLeast(0L),
                                mimeType = effectiveMime,
                                relativePath = sanitizeRelativePath(currentRelPath)
                            )
                        )
                    }
                }
            }
        }

        walk(rootDocId, folderName, 0)
        return FolderResolveResult(folderName = folderName, files = collected, skippedCount = skipped)
    }

    fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        if (ext.isEmpty() || !fileName.contains('.')) return "application/octet-stream"
        val mapped = EXTENSION_MIME_MAP[ext]
        if (mapped != null) return mapped
        return runCatching { MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) }.getOrNull()
            ?: "application/octet-stream"
    }

    /**
     * Resolves the most accurate MIME type using file extension first when reported/resolver
     * MIME types are blank or generic (wildcard or application/octet-stream).
     */
    fun resolveMimeType(
        fileName: String?,
        reportedMimeType: String?,
        resolverMimeType: String? = null
    ): String {
        val fromExt = fileName?.takeIf { it.isNotBlank() }?.let { guessMimeType(it) }
        val candidates = listOfNotNull(
            fromExt?.takeIf { !isGenericMimeType(it) },
            resolverMimeType?.trim()?.takeIf { !isGenericMimeType(it) },
            reportedMimeType?.trim()?.takeIf { !isGenericMimeType(it) },
            fromExt?.takeIf { it.isNotBlank() },
            resolverMimeType?.trim()?.takeIf { it.isNotBlank() },
            reportedMimeType?.trim()?.takeIf { it.isNotBlank() }
        )
        return candidates.firstOrNull() ?: "application/octet-stream"
    }

    private fun isGenericMimeType(mime: String): Boolean {
        val lower = mime.trim().lowercase()
        return lower.isEmpty() || lower == "*/*" || lower == "application/octet-stream"
    }

    private val EXTENSION_MIME_MAP = mapOf(
        // Images
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "png" to "image/png",
        "webp" to "image/webp",
        "gif" to "image/gif",
        "bmp" to "image/bmp",
        "heic" to "image/heic",
        "heif" to "image/heif",
        "svg" to "image/svg+xml",
        // Videos
        "mp4" to "video/mp4",
        "m4v" to "video/mp4",
        "mkv" to "video/x-matroska",
        "webm" to "video/webm",
        "avi" to "video/x-msvideo",
        "mov" to "video/quicktime",
        "3gp" to "video/3gpp",
        "ts" to "video/mp2t",
        // Audio
        "mp3" to "audio/mpeg",
        "m4a" to "audio/mp4",
        "aac" to "audio/aac",
        "wav" to "audio/wav",
        "flac" to "audio/flac",
        "ogg" to "audio/ogg",
        "opus" to "audio/opus",
        // Documents & PDF
        "pdf" to "application/pdf",
        "txt" to "text/plain",
        "csv" to "text/csv",
        "html" to "text/html",
        "htm" to "text/html",
        "json" to "application/json",
        "xml" to "application/xml",
        "rtf" to "application/rtf",
        "doc" to "application/msword",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "xls" to "application/vnd.ms-excel",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "ppt" to "application/vnd.ms-powerpoint",
        "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "odt" to "application/vnd.oasis.opendocument.text",
        "epub" to "application/epub+zip",
        // Archives & Packages
        "zip" to "application/zip",
        "rar" to "application/vnd.rar",
        "7z" to "application/x-7z-compressed",
        "tar" to "application/x-tar",
        "gz" to "application/gzip",
        "apk" to "application/vnd.android.package-archive"
    )

    /**
     * Creates a temporary `.jaas.part` file in app cache so incomplete transfers are never exposed as complete files.
     */
    fun createTempPartFile(context: Context, safeFileName: String): File {
        val tempDir = File(context.cacheDir, "jaas_incoming_parts").apply { mkdirs() }
        return File(tempDir, "${UUID.randomUUID()}_${safeFileName.take(64)}.jaas.part")
    }

    /**
     * Cleans up any leftover `.jaas.part` files from interrupted transfers, preserving files
     * referenced by active resume checkpoints.
     */
    fun cleanupStalePartFiles(context: Context, protectedPaths: Set<String> = emptySet()) {
        val tempDir = File(context.cacheDir, "jaas_incoming_parts")
        tempDir.listFiles()?.forEach { file ->
            if (file.name.endsWith(".jaas.part") && file.absolutePath !in protectedPaths) {
                file.delete()
            }
        }
    }

    /**
     * Returns true if the persisted save location (SAF tree URI or app-accessible external folder)
     * is currently granted and reachable (e.g. USB mounted).
     */
    fun isSafTreeAvailable(context: Context, treeUriString: String?): Boolean {
        if (treeUriString.isNullOrBlank()) return false
        if (treeUriString.startsWith("file://", ignoreCase = true)) {
            return SaveLocationManager.resolveAccessibleFileDirectory(context, treeUriString) != null
        }
        val uri = runCatching { Uri.parse(treeUriString) }.getOrNull() ?: return false
        return validateSafTreeAccess(context, uri)
    }

    /**
     * Inspects mounted storage volumes (internal + USB / removable drives) via Android's StorageManager API.
     */
    fun inspectStorageVolumes(context: Context): List<UsbStorageInfo> {
        val result = mutableListOf<UsbStorageInfo>()
        val sm = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
        if (sm != null) {
            runCatching {
                sm.storageVolumes.forEachIndexed { idx, vol ->
                    val label = runCatching { vol.getDescription(context) }.getOrNull()
                        ?.takeIf { it.isNotBlank() }
                        ?: if (vol.isPrimary) "Internal Storage" else "External Drive ${idx + 1}"
                    val isMounted = vol.state == Environment.MEDIA_MOUNTED
                    var avail: Long? = null
                    var total: Long? = null
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        val dir = runCatching { vol.directory }.getOrNull()
                        if (dir != null && dir.exists()) {
                            runCatching {
                                val stat = StatFs(dir.absolutePath)
                                avail = stat.availableBytes
                                total = stat.totalBytes
                            }
                        }
                    } else if (vol.isPrimary) {
                        runCatching {
                            val stat = StatFs(Environment.getDataDirectory().absolutePath)
                            avail = stat.availableBytes
                            total = stat.totalBytes
                        }
                    }
                    result.add(
                        UsbStorageInfo(
                            id = vol.uuid ?: if (vol.isPrimary) "primary" else "vol_$idx",
                            label = label,
                            isRemovable = vol.isRemovable,
                            isMounted = isMounted,
                            availableBytes = avail,
                            totalBytes = total,
                            stateLabel = if (isMounted) "Mounted" else vol.state.replace('_', ' ')
                        )
                    )
                }
            }
        }
        if (result.isEmpty()) {
            val stat = runCatching { StatFs(Environment.getDataDirectory().absolutePath) }.getOrNull()
            result.add(
                UsbStorageInfo(
                    id = "primary",
                    label = "Internal Storage",
                    isRemovable = false,
                    isMounted = true,
                    availableBytes = stat?.availableBytes,
                    totalBytes = stat?.totalBytes,
                    stateLabel = "Mounted"
                )
            )
        }
        return result
    }

    /**
     * Queries available space on a persisted SAF folder when supported by the underlying provider/OS.
     */
    fun getSafAvailableSpaceBytes(context: Context, treeUriString: String?): Long? {
        if (treeUriString.isNullOrBlank()) return null
        val treeUri = runCatching { Uri.parse(treeUriString) }.getOrNull() ?: return null
        if (!validateSafTreeAccess(context, treeUri)) return null
        return runCatching {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            context.contentResolver.openFileDescriptor(docUri, "r")?.use { pfd ->
                val vfs = Os.fstatvfs(pfd.fileDescriptor)
                vfs.f_bavail * vfs.f_bsize
            }
        }.getOrNull()
    }

    /**
     * Creates a `.jaas.part` document directly inside a mounted SAF/USB tree (recreating any safe nested
     * [relativePath] directories) so large files stream straight onto USB without copying via internal cache.
     */
    fun createDirectSafPartFile(
        context: Context,
        treeUriString: String,
        fileName: String,
        mimeType: String,
        relativePath: String = ""
    ): Pair<DirectSafPartHandle, OutputStream>? {
        val treeUri = runCatching { Uri.parse(treeUriString) }.getOrNull() ?: return null
        if (!validateSafTreeAccess(context, treeUri)) {
            throw IOException("Selected USB storage is unavailable.")
        }
        val safeName = sanitizeFileName(fileName)
        val safeRelPath = sanitizeRelativePath(relativePath)
        val resolver = context.contentResolver
        val targetParentUri = ensureSafSubfolders(context, treeUri, safeRelPath)
            ?: throw IOException("Selected USB storage is unavailable.")

        val finalUniqueName = uniqueSafFileName(context, treeUri, targetParentUri, safeName)
        val partDisplayName = ".${UUID.randomUUID().toString().take(8)}_${finalUniqueName.take(80)}.jaas.part"
        val partUri = DocumentsContract.createDocument(
            resolver,
            targetParentUri,
            "application/octet-stream",
            partDisplayName
        ) ?: return null

        val outStream = try {
            resolver.openOutputStream(partUri, "w")
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, partUri) }
            throw IOException("Unable to write directly to selected USB storage: ${e.message}", e)
        } ?: run {
            runCatching { DocumentsContract.deleteDocument(resolver, partUri) }
            return null
        }

        return DirectSafPartHandle(
            partUri = partUri,
            parentDirUri = targetParentUri,
            finalFileName = finalUniqueName,
            mimeType = mimeType
        ) to outStream
    }

    /**
     * Commits a verified direct-USB `.jaas.part` document by renaming it atomically in place.
     * Falls back cleanly if the USB provider rejects `renameDocument` while keeping the file on USB.
     */
    fun commitDirectSafPartFile(context: Context, handle: DirectSafPartHandle): Uri {
        val resolver = context.contentResolver
        val renamed = runCatching {
            DocumentsContract.renameDocument(resolver, handle.partUri, handle.finalFileName)
        }.getOrNull()
        if (renamed != null) return renamed

        // Some FAT32/exFAT USB document providers disallow renameDocument across MIME/extension;
        // copy directly within USB and remove the `.jaas.part` file.
        val createdFinal = DocumentsContract.createDocument(
            resolver,
            handle.parentDirUri,
            handle.mimeType,
            handle.finalFileName
        ) ?: return handle.partUri

        return try {
            resolver.openInputStream(handle.partUri)?.use { input ->
                resolver.openOutputStream(createdFinal)?.use { out ->
                    input.copyTo(out, bufferSize = 256 * 1024)
                    out.flush()
                } ?: throw IOException("Cannot write final USB file")
            } ?: throw IOException("Cannot read USB part file")
            runCatching { DocumentsContract.deleteDocument(resolver, handle.partUri) }
            createdFinal
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, createdFinal) }
            throw e
        }
    }

    fun abortDirectSafPartFile(context: Context, handle: DirectSafPartHandle?) {
        if (handle == null) return
        runCatching { DocumentsContract.deleteDocument(context.contentResolver, handle.partUri) }
    }

    /**
     * Represents a receiver-side staging destination for Android TV that writes directly to the
     * target filesystem / SAF USB / MediaStore pending entry to eliminate multi-GB post-transfer
     * double-copying on low-storage / slow-eMMC Android TV devices.
     */
    sealed class TvDirectStagingTarget(val outputStream: OutputStream) {
        class DirectSaf(
            val handle: DirectSafPartHandle,
            stream: OutputStream
        ) : TvDirectStagingTarget(stream)

        class DirectMediaStore(
            val targetUri: Uri,
            stream: OutputStream
        ) : TvDirectStagingTarget(stream)

        class DirectFile(
            val partFile: File,
            val targetDir: File,
            val safeFileName: String,
            stream: OutputStream
        ) : TvDirectStagingTarget(stream)

        class TempFallback(
            val tempPartFile: File,
            val safeFileName: String,
            val mimeType: String,
            val customTreeUriString: String?,
            val relativePath: String,
            stream: OutputStream
        ) : TvDirectStagingTarget(stream)
    }

    /**
     * Opens a direct-write staging stream for Android TV receivers, avoiding cache-to-destination
     * double-copies while keeping incomplete files hidden (`.jaas.part` or `IS_PENDING = 1`)
     * until SHA-256 verification succeeds.
     */
    fun createTvDirectStagingTarget(
        context: Context,
        fileName: String,
        mimeType: String,
        customTreeUriString: String?,
        relativePath: String = ""
    ): TvDirectStagingTarget {
        val safeName = sanitizeFileName(fileName)
        val safeRelPath = sanitizeRelativePath(relativePath)

        // 1. Custom folder (file:// or SAF content:// tree)
        if (!customTreeUriString.isNullOrBlank()) {
            if (customTreeUriString.startsWith("file://", ignoreCase = true)) {
                val baseCustomDir = SaveLocationManager.resolveAccessibleFileDirectory(
                    context,
                    customTreeUriString
                ) ?: throw IOException("Selected storage folder is unavailable.")
                val targetDir = resolveSafeNestedDir(baseCustomDir, safeRelPath)
                val partFile = File(targetDir, ".${UUID.randomUUID().toString().take(8)}_${safeName.take(64)}.jaas.part")
                return TvDirectStagingTarget.DirectFile(
                    partFile = partFile,
                    targetDir = targetDir,
                    safeFileName = safeName,
                    stream = FileOutputStream(partFile)
                )
            } else {
                val directSaf = runCatching {
                    createDirectSafPartFile(
                        context = context,
                        treeUriString = customTreeUriString,
                        fileName = safeName,
                        mimeType = mimeType,
                        relativePath = safeRelPath
                    )
                }.getOrNull()
                if (directSaf != null) {
                    return TvDirectStagingTarget.DirectSaf(directSaf.first, directSaf.second)
                }
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // 2. Android 10+ default Downloads/JAAS SHARE using MediaStore IS_PENDING = 1 (zero double-copy)
            val directMedia = runCatching {
                val resolver = context.contentResolver
                val targetRelPath = if (safeRelPath.isNotEmpty()) {
                    "${Environment.DIRECTORY_DOWNLOADS}/$SUBFOLDER_NAME/$safeRelPath"
                } else {
                    "${Environment.DIRECTORY_DOWNLOADS}/$SUBFOLDER_NAME"
                }
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType)
                    put(MediaStore.Downloads.RELATIVE_PATH, targetRelPath)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                val targetUri = resolver.insert(collection, values) ?: return@runCatching null
                val out = resolver.openOutputStream(targetUri, "w") ?: run {
                    runCatching { resolver.delete(targetUri, null, null) }
                    return@runCatching null
                }
                TvDirectStagingTarget.DirectMediaStore(targetUri, out)
            }.getOrNull()
            if (directMedia != null) return directMedia
        } else {
            // 3. Android 7-9 (e.g. Xiaomi Mi Box 4 Android 8.1/9): write .jaas.part directly inside destination folder
            val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: File(context.filesDir, "received")
            val rootTargetDir = File(baseDir, SUBFOLDER_NAME).apply { mkdirs() }
            val targetDir = resolveSafeNestedDir(rootTargetDir, safeRelPath)
            val partFile = File(targetDir, ".${UUID.randomUUID().toString().take(8)}_${safeName.take(64)}.jaas.part")
            return TvDirectStagingTarget.DirectFile(
                partFile = partFile,
                targetDir = targetDir,
                safeFileName = safeName,
                stream = FileOutputStream(partFile)
            )
        }

        // 4. Safe fallback to cache staging + commitVerifiedFile
        val tempFile = createTempPartFile(context, safeName)
        return TvDirectStagingTarget.TempFallback(
            tempPartFile = tempFile,
            safeFileName = safeName,
            mimeType = mimeType,
            customTreeUriString = customTreeUriString,
            relativePath = safeRelPath,
            stream = FileOutputStream(tempFile)
        )
    }

    /**
     * Commits a verified Android TV staging target atomically (rename or clear IS_PENDING) with zero double-copy.
     */
    fun commitTvDirectStagingTarget(context: Context, target: TvDirectStagingTarget): Uri {
        return when (target) {
            is TvDirectStagingTarget.DirectSaf -> commitDirectSafPartFile(context, target.handle)
            is TvDirectStagingTarget.DirectMediaStore -> {
                val doneValues = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                context.contentResolver.update(target.targetUri, doneValues, null, null)
                target.targetUri
            }
            is TvDirectStagingTarget.DirectFile -> {
                val finalFile = uniqueFile(target.targetDir, target.safeFileName)
                if (!target.partFile.renameTo(finalFile)) {
                    // Fallback copy if underlying OEM storage rejects rename
                    FileInputStream(target.partFile).use { input ->
                        finalFile.outputStream().use { out ->
                            input.copyTo(out, bufferSize = 512 * 1024)
                            out.flush()
                        }
                    }
                    target.partFile.delete()
                }
                runCatching {
                    FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        finalFile
                    )
                }.getOrElse { Uri.fromFile(finalFile) }
            }
            is TvDirectStagingTarget.TempFallback -> commitVerifiedFile(
                context = context,
                tempPartFile = target.tempPartFile,
                fileName = target.safeFileName,
                mimeType = target.mimeType,
                customTreeUriString = target.customTreeUriString,
                relativePath = target.relativePath
            )
        }
    }

    fun abortTvDirectStagingTarget(context: Context, target: TvDirectStagingTarget?) {
        if (target == null) return
        runCatching { target.outputStream.close() }
        when (target) {
            is TvDirectStagingTarget.DirectSaf -> abortDirectSafPartFile(context, target.handle)
            is TvDirectStagingTarget.DirectMediaStore -> {
                runCatching { context.contentResolver.delete(target.targetUri, null, null) }
            }
            is TvDirectStagingTarget.DirectFile -> {
                runCatching { target.partFile.delete() }
            }
            is TvDirectStagingTarget.TempFallback -> {
                runCatching { target.tempPartFile.delete() }
            }
        }
    }

    private fun resolveSafeNestedDir(baseDir: File, safeRelPath: String): File {
        if (safeRelPath.isEmpty()) return baseDir
        val nested = File(baseDir, safeRelPath)
        val canonicalRoot = baseDir.canonicalPath
        val canonicalNested = nested.canonicalPath
        if (canonicalNested != canonicalRoot && !canonicalNested.startsWith(canonicalRoot + File.separator)) {
            throw IOException("Blocked unsafe destination folder path")
        }
        return nested.apply { mkdirs() }
    }

    /**
     * Commits a verified temporary file to permanent local storage (custom SAF folder if set,
     * MediaStore Downloads/JAAS SHARE on Android 10+, or app external Downloads on Android 7-9).
     * Safely recreates nested [relativePath] folders and never overwrites existing files.
     * Requires ZERO broad storage permissions.
     */
    fun commitVerifiedFile(
        context: Context,
        tempPartFile: File,
        fileName: String,
        mimeType: String,
        customTreeUriString: String?,
        relativePath: String = ""
    ): Uri {
        val safeName = sanitizeFileName(fileName)
        val safeRelPath = sanitizeRelativePath(relativePath)

        // 1. User-selected custom save folder (SAF tree URI or validated Android TV fallback directory)
        if (!customTreeUriString.isNullOrBlank()) {
            if (customTreeUriString.startsWith("file://", ignoreCase = true)) {
                val baseCustomDir = SaveLocationManager.resolveAccessibleFileDirectory(
                    context,
                    customTreeUriString
                ) ?: throw IOException("Selected storage folder is unavailable.")
                val targetDir = if (safeRelPath.isNotEmpty()) {
                    val nested = File(baseCustomDir, safeRelPath)
                    val canonicalRoot = baseCustomDir.canonicalPath
                    val canonicalNested = nested.canonicalPath
                    if (canonicalNested != canonicalRoot && !canonicalNested.startsWith(canonicalRoot + File.separator)) {
                        throw IOException("Blocked unsafe destination folder path")
                    }
                    nested.apply { mkdirs() }
                } else {
                    baseCustomDir
                }
                val finalFile = uniqueFile(targetDir, safeName)
                FileInputStream(tempPartFile).use { input ->
                    finalFile.outputStream().use { out ->
                        input.copyTo(out, bufferSize = 256 * 1024)
                        out.flush()
                    }
                }
                tempPartFile.delete()
                return runCatching {
                    FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        finalFile
                    )
                }.getOrElse { Uri.fromFile(finalFile) }
            }

            val treeUri = runCatching { Uri.parse(customTreeUriString) }.getOrNull()
            if (treeUri == null || !validateSafTreeAccess(context, treeUri)) {
                throw IOException("Selected storage folder is unavailable or permission was revoked.")
            }
            val savedCustom = runCatching {
                saveToSafTree(context, tempPartFile, safeName, mimeType, treeUri, safeRelPath)
            }.getOrNull()
            if (savedCustom != null) {
                tempPartFile.delete()
                return savedCustom
            } else {
                throw IOException("Selected storage folder is unavailable or out of space.")
            }
        }

        // 2. Android 10+ (API 29+): Zero-permission MediaStore Downloads/JAAS SHARE[/relativePath]
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val targetRelPath = if (safeRelPath.isNotEmpty()) {
                "${Environment.DIRECTORY_DOWNLOADS}/$SUBFOLDER_NAME/$safeRelPath"
            } else {
                "${Environment.DIRECTORY_DOWNLOADS}/$SUBFOLDER_NAME"
            }
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, targetRelPath)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val targetUri = resolver.insert(collection, values)
                ?: throw IOException("Unable to create MediaStore entry for $safeName")
            try {
                resolver.openOutputStream(targetUri)?.use { out ->
                    FileInputStream(tempPartFile).use { input ->
                        input.copyTo(out, bufferSize = 256 * 1024)
                    }
                    out.flush()
                } ?: throw IOException("Unable to open MediaStore output stream")

                val doneValues = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                resolver.update(targetUri, doneValues, null, null)
                tempPartFile.delete()
                return targetUri
            } catch (e: Exception) {
                resolver.delete(targetUri, null, null)
                throw e
            }
        }

        // 3. Android 7-9 (API 24-28): App-specific external Downloads (zero storage permissions needed)
        val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: File(context.filesDir, "received")
        val rootTargetDir = File(baseDir, SUBFOLDER_NAME).apply { mkdirs() }
        val targetDir = if (safeRelPath.isNotEmpty()) {
            val nested = File(rootTargetDir, safeRelPath)
            val canonicalRoot = rootTargetDir.canonicalPath
            val canonicalNested = nested.canonicalPath
            if (canonicalNested != canonicalRoot && !canonicalNested.startsWith(canonicalRoot + File.separator)) {
                throw IOException("Blocked unsafe destination folder path")
            }
            nested.apply { mkdirs() }
        } else {
            rootTargetDir
        }
        val finalFile = uniqueFile(targetDir, safeName)

        FileInputStream(tempPartFile).use { input ->
            finalFile.outputStream().use { out ->
                input.copyTo(out, bufferSize = 256 * 1024)
                out.flush()
            }
        }
        tempPartFile.delete()

        return FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            finalFile
        )
    }

    private fun validateSafTreeAccess(context: Context, treeUri: Uri): Boolean {
        return runCatching {
            val persistedUris = context.contentResolver.persistedUriPermissions
            val hasPermission = persistedUris.any { p ->
                p.uri == treeUri && p.isReadPermission && p.isWritePermission
            }
            if (!hasPermission) return@runCatching false
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            context.contentResolver.query(docUri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)?.use {
                it.moveToFirst()
            } ?: false
        }.getOrDefault(false)
    }

    private fun ensureSafSubfolders(context: Context, treeUri: Uri, safeRelPath: String): Uri? {
        val resolver = context.contentResolver
        var currentDocId = DocumentsContract.getTreeDocumentId(treeUri)
        var currentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, currentDocId)
        if (safeRelPath.isBlank()) return currentUri

        val segments = safeRelPath.split('/').filter { it.isNotBlank() }
        for (segment in segments) {
            val existingChildId = findChildDocumentId(context, treeUri, currentDocId, segment, wantDirectory = true)
            if (existingChildId != null) {
                currentDocId = existingChildId
                currentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, currentDocId)
            } else {
                val createdDirUri = DocumentsContract.createDocument(
                    resolver,
                    currentUri,
                    DocumentsContract.Document.MIME_TYPE_DIR,
                    segment
                ) ?: return null
                currentDocId = DocumentsContract.getDocumentId(createdDirUri)
                currentUri = createdDirUri
            }
        }
        return currentUri
    }

    private fun findChildDocumentId(
        context: Context,
        treeUri: Uri,
        parentDocId: String,
        displayName: String,
        wantDirectory: Boolean
    ): String? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        return runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                while (c.moveToNext()) {
                    val name = if (nameIdx >= 0 && !c.isNull(nameIdx)) c.getString(nameIdx) else continue
                    val mime = if (mimeIdx >= 0 && !c.isNull(mimeIdx)) c.getString(mimeIdx) else ""
                    val isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR
                    if (name.equals(displayName, ignoreCase = true) && isDir == wantDirectory) {
                        return@use if (idIdx >= 0 && !c.isNull(idIdx)) c.getString(idIdx) else null
                    }
                }
                null
            }
        }.getOrNull()
    }

    private fun uniqueSafFileName(context: Context, treeUri: Uri, parentDirUri: Uri, fileName: String): String {
        val parentDocId = runCatching { DocumentsContract.getDocumentId(parentDirUri) }
            .getOrElse { DocumentsContract.getTreeDocumentId(treeUri) }
        val existingNames = mutableSetOf<String>()
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        runCatching {
            context.contentResolver.query(
                childrenUri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null
            )?.use { c ->
                while (c.moveToNext()) {
                    if (!c.isNull(0)) existingNames.add(c.getString(0).lowercase())
                }
            }
        }
        if (fileName.lowercase() !in existingNames) return fileName
        val dotIndex = fileName.lastIndexOf('.')
        val stem = if (dotIndex > 0) fileName.substring(0, dotIndex) else fileName
        val ext = if (dotIndex > 0) fileName.substring(dotIndex) else ""
        var counter = 1
        while (counter < 10000) {
            val candidate = "${stem}_$counter$ext"
            if (candidate.lowercase() !in existingNames) return candidate
            counter++
        }
        return "${stem}_${System.currentTimeMillis()}$ext"
    }

    private fun saveToSafTree(
        context: Context,
        tempPartFile: File,
        safeName: String,
        mimeType: String,
        treeUri: Uri,
        safeRelPath: String = ""
    ): Uri? {
        val resolver = context.contentResolver
        val parentUri = ensureSafSubfolders(context, treeUri, safeRelPath) ?: return null
        val uniqueName = uniqueSafFileName(context, treeUri, parentUri, safeName)
        val createdUri = DocumentsContract.createDocument(resolver, parentUri, mimeType, uniqueName)
            ?: return null
        return try {
            resolver.openOutputStream(createdUri)?.use { out ->
                FileInputStream(tempPartFile).use { input ->
                    input.copyTo(out, bufferSize = 256 * 1024)
                }
                out.flush()
            } ?: return null
            createdUri
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, createdUri) }
            null
        }
    }

    private fun uniqueFile(dir: File, fileName: String): File {
        var candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val dotIndex = fileName.lastIndexOf('.')
        val stem = if (dotIndex > 0) fileName.substring(0, dotIndex) else fileName
        val ext = if (dotIndex > 0) fileName.substring(dotIndex) else ""
        var counter = 1
        while (candidate.exists()) {
            candidate = File(dir, "${stem}_$counter$ext")
            counter++
        }
        return candidate
    }

    sealed class OpenFileResult {
        data object Opened : OpenFileResult()
        data class FileMissing(val message: String = "This file could not be found. It may have been moved or deleted.") : OpenFileResult()
        data class FileEmpty(val message: String = "This file is empty and cannot be opened.") : OpenFileResult()
        data class InvalidUri(val message: String = "This file location is invalid or no longer available.") : OpenFileResult()
        data class PermissionDenied(val message: String = "Permission to open this file is not available.") : OpenFileResult()
        data class NoCompatibleApp(val message: String = "No compatible app is installed to open this file.") : OpenFileResult()
        data class ApkInstallNotPermitted(val message: String = "To install this APK, open it from your Files or Downloads app.") : OpenFileResult()
        data class Failed(val message: String = "Unable to open this file.") : OpenFileResult()
    }

    internal interface FileOpenDelegate {
        fun fileToContentUri(file: File): String
        fun inspectContentUri(contentUriString: String): ContentUriInspection
        fun launchViewIntent(contentUriString: String, mimeType: String, fileName: String?)
        fun canRequestPackageInstalls(): Boolean = true
    }

    internal sealed class ContentUriInspection {
        data class Valid(val resolverMimeType: String?, val displayName: String?) : ContentUriInspection()
        data object Missing : ContentUriInspection()
        data object Empty : ContentUriInspection()
        data object PermissionDenied : ContentUriInspection()
        data object Invalid : ContentUriInspection()
    }

    /**
     * Safely opens a received file (video, audio, image, PDF, document, or APK) using a validated
     * content:// URI with FLAG_GRANT_READ_URI_PERMISSION. Never throws or crashes the app.
     */
    fun openReceivedFile(
        context: Context,
        uriString: String?,
        mimeType: String?,
        fileName: String? = null
    ): OpenFileResult {
        val delegate = AndroidFileOpenDelegate(context)
        return openReceivedFileWithDelegate(
            uriString = uriString,
            mimeType = mimeType,
            fileName = fileName,
            delegate = delegate
        )
    }

    internal fun openReceivedFileWithDelegate(
        uriString: String?,
        mimeType: String?,
        fileName: String?,
        delegate: FileOpenDelegate
    ): OpenFileResult {
        val raw = uriString?.trim()
        if (raw.isNullOrEmpty()) {
            return OpenFileResult.InvalidUri()
        }

        val resolvedContentUri: String
        var resolverMimeType: String? = null
        var resolvedFileName: String? = fileName?.takeIf { it.isNotBlank() }

        when {
            raw.startsWith("content://", ignoreCase = true) -> {
                when (val inspection = runCatching { delegate.inspectContentUri(raw) }.getOrElse { err ->
                    return mapExceptionToOpenResult(err)
                }) {
                    is ContentUriInspection.Valid -> {
                        resolvedContentUri = raw
                        resolverMimeType = inspection.resolverMimeType
                        if (resolvedFileName.isNullOrBlank()) {
                            resolvedFileName = inspection.displayName
                        }
                    }
                    ContentUriInspection.Missing -> return OpenFileResult.FileMissing()
                    ContentUriInspection.Empty -> return OpenFileResult.FileEmpty()
                    ContentUriInspection.PermissionDenied -> return OpenFileResult.PermissionDenied()
                    ContentUriInspection.Invalid -> return OpenFileResult.InvalidUri()
                }
            }
            raw.startsWith("file:", ignoreCase = true) || raw.startsWith("/") -> {
                val filePath = if (raw.startsWith("file:", ignoreCase = true)) {
                    runCatching { java.net.URI(raw).path }.getOrNull()
                        ?: raw.substringAfter("file:", "").removePrefix("//")
                } else {
                    raw
                }
                if (filePath.isBlank()) {
                    return OpenFileResult.InvalidUri()
                }
                val file = File(filePath)
                if (!file.exists() || !file.isFile) {
                    return OpenFileResult.FileMissing()
                }
                if (!file.canRead()) {
                    return OpenFileResult.PermissionDenied()
                }
                if (file.length() <= 0L) {
                    return OpenFileResult.FileEmpty()
                }
                if (resolvedFileName.isNullOrBlank()) {
                    resolvedFileName = file.name
                }
                resolvedContentUri = try {
                    val converted = delegate.fileToContentUri(file)
                    if (!converted.startsWith("content://", ignoreCase = true)) {
                        return OpenFileResult.InvalidUri()
                    }
                    converted
                } catch (e: Exception) {
                    return mapExceptionToOpenResult(e)
                }
            }
            else -> return OpenFileResult.InvalidUri()
        }

        val effectiveMime = resolveMimeType(
            fileName = resolvedFileName,
            reportedMimeType = mimeType,
            resolverMimeType = resolverMimeType
        )

        if (effectiveMime.equals(APK_MIME_TYPE, ignoreCase = true) && !delegate.canRequestPackageInstalls()) {
            return OpenFileResult.ApkInstallNotPermitted()
        }

        return try {
            delegate.launchViewIntent(resolvedContentUri, effectiveMime, resolvedFileName)
            OpenFileResult.Opened
        } catch (e: ActivityNotFoundException) {
            val fallbackCategory = broadMediaFallbackMime(effectiveMime)
            if (fallbackCategory != null) {
                try {
                    delegate.launchViewIntent(resolvedContentUri, fallbackCategory, resolvedFileName)
                    return OpenFileResult.Opened
                } catch (_: ActivityNotFoundException) {
                    return OpenFileResult.NoCompatibleApp()
                } catch (fallbackErr: Exception) {
                    return mapExceptionToOpenResult(fallbackErr)
                }
            }
            OpenFileResult.NoCompatibleApp()
        } catch (e: Exception) {
            mapExceptionToOpenResult(e)
        }
    }

    private fun broadMediaFallbackMime(mimeType: String): String? {
        val lower = mimeType.lowercase()
        return when {
            lower.startsWith("image/") && lower != "image/*" -> "image/*"
            lower.startsWith("video/") && lower != "video/*" -> "video/*"
            lower.startsWith("audio/") && lower != "audio/*" -> "audio/*"
            lower.startsWith("text/") && lower != "text/*" -> "text/*"
            else -> null
        }
    }

    private fun mapExceptionToOpenResult(error: Throwable): OpenFileResult = when (error) {
        is ActivityNotFoundException -> OpenFileResult.NoCompatibleApp()
        is SecurityException -> OpenFileResult.PermissionDenied()
        is java.io.FileNotFoundException -> OpenFileResult.FileMissing()
        is IOException -> OpenFileResult.FileMissing("Unable to read this file. It may be missing or inaccessible.")
        is IllegalArgumentException -> OpenFileResult.InvalidUri()
        else -> OpenFileResult.Failed()
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext?.findActivity()
        else -> null
    }

    private fun isTelevisionContext(context: Context): Boolean {
        val uiModeManager = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        val isTvMode = uiModeManager?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
        val hasLeanback = runCatching {
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
        }.getOrDefault(false)
        return isTvMode || hasLeanback
    }

    @Suppress("DEPRECATION")
    private fun queryViewHandlers(pm: PackageManager, intent: Intent): List<ResolveInfo> {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(
                    intent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
                )
            } else {
                pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            }
        }.getOrDefault(emptyList())
    }

    private class AndroidFileOpenDelegate(private val context: Context) : FileOpenDelegate {

        override fun fileToContentUri(file: File): String {
            return FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            ).toString()
        }

        override fun canRequestPackageInstalls(): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)
            } else {
                true
            }
        }

        override fun inspectContentUri(contentUriString: String): ContentUriInspection {
            val uri = runCatching { Uri.parse(contentUriString) }.getOrNull()
                ?: return ContentUriInspection.Invalid
            if (!uri.scheme.equals("content", ignoreCase = true)) {
                return ContentUriInspection.Invalid
            }
            val resolver = context.contentResolver
            var displayName: String? = null
            var queriedSize = -1L

            runCatching {
                resolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                            displayName = cursor.getString(nameIdx)
                        }
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                            queriedSize = cursor.getLong(sizeIdx)
                        }
                    }
                }
            }

            val resolverMime = runCatching { resolver.getType(uri) }.getOrNull()

            // Primary inspection via AssetFileDescriptor; falls back to openInputStream for SAF/USB providers
            // that do not expose random-access file descriptors.
            val afdInspection = try {
                val afd = resolver.openAssetFileDescriptor(uri, "r")
                if (afd != null) {
                    afd.use { descriptor ->
                        val length = descriptor.length
                        when {
                            length == 0L -> ContentUriInspection.Empty
                            length > 0L -> ContentUriInspection.Valid(resolverMime, displayName)
                            queriedSize == 0L -> ContentUriInspection.Empty
                            queriedSize > 0L -> ContentUriInspection.Valid(resolverMime, displayName)
                            else -> {
                                descriptor.createInputStream().use { input ->
                                    if (input.read() == -1) {
                                        ContentUriInspection.Empty
                                    } else {
                                        ContentUriInspection.Valid(resolverMime, displayName)
                                    }
                                }
                            }
                        }
                    }
                } else {
                    null
                }
            } catch (_: SecurityException) {
                return ContentUriInspection.PermissionDenied
            } catch (_: IllegalArgumentException) {
                return ContentUriInspection.Invalid
            } catch (_: Exception) {
                null
            }
            if (afdInspection != null) return afdInspection

            return try {
                val stream = resolver.openInputStream(uri) ?: return ContentUriInspection.Missing
                stream.use { input ->
                    when {
                        queriedSize == 0L -> ContentUriInspection.Empty
                        queriedSize > 0L -> ContentUriInspection.Valid(resolverMime, displayName)
                        input.read() == -1 -> ContentUriInspection.Empty
                        else -> ContentUriInspection.Valid(resolverMime, displayName)
                    }
                }
            } catch (_: java.io.FileNotFoundException) {
                ContentUriInspection.Missing
            } catch (_: SecurityException) {
                ContentUriInspection.PermissionDenied
            } catch (_: IOException) {
                ContentUriInspection.Missing
            } catch (_: IllegalArgumentException) {
                ContentUriInspection.Invalid
            }
        }

        override fun launchViewIntent(contentUriString: String, mimeType: String, fileName: String?) {
            val uri = Uri.parse(contentUriString)
            if (!uri.scheme.equals("content", ignoreCase = true)) {
                throw IllegalArgumentException("Only content:// URIs are allowed for opening files")
            }
            val activity = context.findActivity()
            val launchContext: Context = activity ?: context
            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeType)
                clipData = android.content.ClipData.newRawUri(fileName ?: "Received file", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (activity == null) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }

            val handlers = queryViewHandlers(context.packageManager, viewIntent)
            val isTv = isTelevisionContext(context)

            if (handlers.size > 1 || (isTv && handlers.isNotEmpty())) {
                val chooserTitle = if (!fileName.isNullOrBlank()) "Open $fileName with" else "Open with"
                val chooser = Intent.createChooser(viewIntent, chooserTitle).apply {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    if (activity == null) {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                }
                launchContext.startActivity(chooser)
            } else {
                // Single handler or package-visibility-filtered handler: let Android resolve directly.
                // Throws ActivityNotFoundException if no app can open this MIME type so caller can try broad fallback.
                launchContext.startActivity(viewIntent)
            }
        }
    }

    /**
     * Shares a received or sent file again via Android Share Sheet using a validated content:// URI.
     */
    fun shareFile(context: Context, uriString: String, mimeType: String, fileName: String): Boolean {
        val raw = uriString.trim()
        if (raw.isEmpty()) return false
        val contentUri = when {
            raw.startsWith("content://", ignoreCase = true) -> runCatching { Uri.parse(raw) }.getOrNull()
            raw.startsWith("file:", ignoreCase = true) || raw.startsWith("/") -> {
                val path = if (raw.startsWith("file:", ignoreCase = true)) {
                    runCatching { java.net.URI(raw).path }.getOrNull()
                        ?: raw.substringAfter("file:", "").removePrefix("//")
                } else raw
                val file = File(path)
                if (!file.exists() || !file.isFile || file.length() <= 0L) return false
                runCatching {
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                }.getOrNull()
            }
            else -> null
        } ?: return false

        val resolvedMime = resolveMimeType(
            fileName = fileName,
            reportedMimeType = mimeType,
            resolverMimeType = runCatching { context.contentResolver.getType(contentUri) }.getOrNull()
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = resolvedMime
            putExtra(Intent.EXTRA_STREAM, contentUri)
            putExtra(Intent.EXTRA_SUBJECT, fileName)
            clipData = android.content.ClipData.newRawUri(fileName, contentUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val activity = context.findActivity()
        val launchContext: Context = activity ?: context
        return try {
            val chooser = Intent.createChooser(intent, "Share $fileName").apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (activity == null) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            launchContext.startActivity(chooser)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Unable to share file $fileName: ${e.message}")
            false
        }
    }

    /**
     * Deletes a received file stored via MediaStore, SAF, or FileProvider upon explicit user confirmation.
     */
    fun deleteStoredFile(context: Context, uriString: String): Boolean {
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return false
        return runCatching {
            val deletedRows = context.contentResolver.delete(uri, null, null)
            if (deletedRows > 0) return@runCatching true
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }.getOrDefault(false)
        }.getOrDefault(false)
    }
}
