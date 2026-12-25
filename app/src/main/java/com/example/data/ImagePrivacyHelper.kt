package com.example.data

import android.content.Context
import android.media.ExifInterface
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * Optional privacy utility: strips GPS location tags onto a SEPARATE temporary copy of JPEG images
 * before transfer when "Remove location information before sharing" is enabled.
 * Never modifies the user's original file.
 */
object ImagePrivacyHelper {

    private val GPS_EXIF_TAGS = listOf(
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_ALTITUDE,
        ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_TIMESTAMP,
        ExifInterface.TAG_GPS_DATESTAMP,
        ExifInterface.TAG_GPS_PROCESSING_METHOD
    )

    fun isLocationStrippable(mimeType: String, fileName: String): Boolean {
        val mime = mimeType.lowercase()
        val name = fileName.lowercase()
        return mime == "image/jpeg" || mime == "image/jpg" || name.endsWith(".jpg") || name.endsWith(".jpeg")
    }

    /**
     * Copies the source image into a temporary cache file and strips GPS EXIF tags without re-compressing pixels.
     * Returns null if stripping is not applicable or fails (caller safely falls back to original stream).
     */
    fun createLocationStrippedCopy(context: Context, sourceUri: Uri, fileName: String): File? {
        val tempDir = File(context.cacheDir, "jaas_stripped_copies").apply { mkdirs() }
        val tempFile = File(tempDir, "${UUID.randomUUID()}_${FileStorageHelper.sanitizeFileName(fileName)}")
        return try {
            val input = context.contentResolver.openInputStream(sourceUri) ?: return null
            input.use { src ->
                FileOutputStream(tempFile).use { dst ->
                    src.copyTo(dst, bufferSize = 64 * 1024)
                    dst.flush()
                }
            }
            val exif = ExifInterface(tempFile.absolutePath)
            GPS_EXIF_TAGS.forEach { tag ->
                exif.setAttribute(tag, null)
            }
            exif.saveAttributes()
            tempFile
        } catch (_: Exception) {
            tempFile.delete()
            null
        }
    }
}
