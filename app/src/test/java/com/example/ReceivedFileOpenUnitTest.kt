package com.example

import android.content.ActivityNotFoundException
import com.example.data.FileStorageHelper
import com.example.data.FileStorageHelper.ContentUriInspection
import com.example.data.FileStorageHelper.FileOpenDelegate
import com.example.data.FileStorageHelper.OpenFileResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

class ReceivedFileOpenUnitTest {

    private class FakeOpenDelegate(
        private val contentInspection: ContentUriInspection = ContentUriInspection.Valid(null, null),
        private val allowApkInstall: Boolean = true,
        private val onLaunch: (uri: String, mime: String, fileName: String?) -> Unit = { _, _, _ -> }
    ) : FileOpenDelegate {
        var lastLaunchedUri: String? = null
        var lastLaunchedMime: String? = null
        var launchAttempts: Int = 0

        override fun fileToContentUri(file: File): String {
            return "content://com.aistudio.jaasshare.kxmzqr.fileprovider/received_downloads/${file.name}"
        }

        override fun canRequestPackageInstalls(): Boolean = allowApkInstall

        override fun inspectContentUri(contentUriString: String): ContentUriInspection = contentInspection

        override fun launchViewIntent(contentUriString: String, mimeType: String, fileName: String?) {
            launchAttempts++
            lastLaunchedUri = contentUriString
            lastLaunchedMime = mimeType
            onLaunch(contentUriString, mimeType, fileName)
        }
    }

    @Test
    fun tapReceivedImageOpensWithImageMimeAndContentUri() {
        val delegate = FakeOpenDelegate(
            contentInspection = ContentUriInspection.Valid("application/octet-stream", "vacation.jpg")
        )
        val result = FileStorageHelper.openReceivedFileWithDelegate(
            uriString = "content://media/external_primary/downloads/101",
            mimeType = "application/octet-stream",
            fileName = "vacation.jpg",
            delegate = delegate
        )

        assertEquals(OpenFileResult.Opened, result)
        assertEquals("content://media/external_primary/downloads/101", delegate.lastLaunchedUri)
        assertEquals("image/jpeg", delegate.lastLaunchedMime)
    }

    @Test
    fun tapReceivedVideoOpensWithVideoMimeAndFallsBackToBroadVideoWhenSpecificViewerMissing() {
        val launchedMimes = mutableListOf<String>()
        val delegate = FakeOpenDelegate(
            contentInspection = ContentUriInspection.Valid("application/octet-stream", "movie.mkv"),
            onLaunch = { _, mime, _ ->
                launchedMimes.add(mime)
                if (mime == "video/x-matroska") {
                    throw ActivityNotFoundException("No MKV specific viewer")
                }
            }
        )
        val result = FileStorageHelper.openReceivedFileWithDelegate(
            uriString = "content://media/external_primary/downloads/102",
            mimeType = "",
            fileName = "movie.mkv",
            delegate = delegate
        )

        assertEquals(OpenFileResult.Opened, result)
        assertEquals(listOf("video/x-matroska", "video/*"), launchedMimes)
    }

    @Test
    fun tapReceivedAudioOpensWithAudioMime() {
        val delegate = FakeOpenDelegate(
            contentInspection = ContentUriInspection.Valid(null, "track.mp3")
        )
        val result = FileStorageHelper.openReceivedFileWithDelegate(
            uriString = "content://media/external_primary/downloads/103",
            mimeType = "application/octet-stream",
            fileName = "track.mp3",
            delegate = delegate
        )

        assertEquals(OpenFileResult.Opened, result)
        assertEquals("audio/mpeg", delegate.lastLaunchedMime)
    }

    @Test
    fun tapReceivedPdfAndDocumentOpenWithExactMime() {
        val pdfDelegate = FakeOpenDelegate(
            contentInspection = ContentUriInspection.Valid("application/octet-stream", "invoice.pdf")
        )
        val pdfResult = FileStorageHelper.openReceivedFileWithDelegate(
            uriString = "content://media/external_primary/downloads/104",
            mimeType = "",
            fileName = "invoice.pdf",
            delegate = pdfDelegate
        )
        assertEquals(OpenFileResult.Opened, pdfResult)
        assertEquals("application/pdf", pdfDelegate.lastLaunchedMime)

        val docxDelegate = FakeOpenDelegate(
            contentInspection = ContentUriInspection.Valid(null, "report.docx")
        )
        val docxResult = FileStorageHelper.openReceivedFileWithDelegate(
            uriString = "content://media/external_primary/downloads/105",
            mimeType = "application/octet-stream",
            fileName = "report.docx",
            delegate = docxDelegate
        )
        assertEquals(OpenFileResult.Opened, docxResult)
        assertEquals(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            docxDelegate.lastLaunchedMime
        )
    }

    @Test
    fun allRequiredVideoAudioImageAndDocumentFormatsResolveAccurateMimeTypes() {
        val expectedMappings = listOf(
            "clip.mp4" to "video/mp4",
            "film.mkv" to "video/x-matroska",
            "old.avi" to "video/x-msvideo",
            "camera.mov" to "video/quicktime",
            "stream.webm" to "video/webm",
            "song.mp3" to "audio/mpeg",
            "voice.aac" to "audio/aac",
            "studio.wav" to "audio/wav",
            "lossless.flac" to "audio/flac",
            "podcast.m4a" to "audio/mp4",
            "pic.jpg" to "image/jpeg",
            "pic2.jpeg" to "image/jpeg",
            "shot.png" to "image/png",
            "sticker.webp" to "image/webp",
            "anim.gif" to "image/gif",
            "manual.pdf" to "application/pdf",
            "notes.txt" to "text/plain",
            "legacy.doc" to "application/msword",
            "modern.docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "sheet.xls" to "application/vnd.ms-excel",
            "budget.xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        )
        for ((name, expectedMime) in expectedMappings) {
            val delegate = FakeOpenDelegate(
                contentInspection = ContentUriInspection.Valid("application/octet-stream", name)
            )
            val result = FileStorageHelper.openReceivedFileWithDelegate(
                uriString = "content://media/external_primary/downloads/200",
                mimeType = "application/octet-stream",
                fileName = name,
                delegate = delegate
            )
            assertEquals("Failed for $name", OpenFileResult.Opened, result)
            assertEquals("Wrong MIME for $name", expectedMime, delegate.lastLaunchedMime)
        }
    }

    @Test
    fun tapReceivedApkRespectsAndroidInstallPermissionAndNeverFailsSilently() {
        val blockedDelegate = FakeOpenDelegate(
            contentInspection = ContentUriInspection.Valid("application/octet-stream", "app_release.apk"),
            allowApkInstall = false
        )
        val blockedResult = FileStorageHelper.openReceivedFileWithDelegate(
            uriString = "content://media/external_primary/downloads/301",
            mimeType = "application/octet-stream",
            fileName = "app_release.apk",
            delegate = blockedDelegate
        )
        assertTrue(blockedResult is OpenFileResult.ApkInstallNotPermitted)
        assertEquals(0, blockedDelegate.launchAttempts)

        val allowedDelegate = FakeOpenDelegate(
            contentInspection = ContentUriInspection.Valid("application/octet-stream", "app_release.apk"),
            allowApkInstall = true
        )
        val allowedResult = FileStorageHelper.openReceivedFileWithDelegate(
            uriString = "content://media/external_primary/downloads/302",
            mimeType = "application/octet-stream",
            fileName = "app_release.apk",
            delegate = allowedDelegate
        )
        assertEquals(OpenFileResult.Opened, allowedResult)
        assertEquals("application/vnd.android.package-archive", allowedDelegate.lastLaunchedMime)
    }

    @Test
    fun tapFileUriConvertsToFileProviderContentUriAndNeverExposesFileScheme() {
        val tempFile = File.createTempFile("jaas_test_photo", ".png")
        try {
            tempFile.writeBytes(byteArrayOf(1, 2, 3, 4))
            val delegate = FakeOpenDelegate()
            val result = FileStorageHelper.openReceivedFileWithDelegate(
                uriString = tempFile.toURI().toString(), // file:///...
                mimeType = "application/octet-stream",
                fileName = tempFile.name,
                delegate = delegate
            )

            assertEquals(OpenFileResult.Opened, result)
            assertTrue(delegate.lastLaunchedUri!!.startsWith("content://"))
            assertEquals("image/png", delegate.lastLaunchedMime)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun tapMissingOrDeletedFileReturnsFileMissingWithoutLaunchingIntent() {
        val missingContentDelegate = FakeOpenDelegate(contentInspection = ContentUriInspection.Missing)
        val contentResult = FileStorageHelper.openReceivedFileWithDelegate(
            uriString = "content://media/external_primary/downloads/999999",
            mimeType = "image/jpeg",
            fileName = "deleted.jpg",
            delegate = missingContentDelegate
        )
        assertTrue(contentResult is OpenFileResult.FileMissing)
        assertNull(missingContentDelegate.lastLaunchedUri)

        val missingFileDelegate = FakeOpenDelegate()
        val fileResult = FileStorageHelper.openReceivedFileWithDelegate(
            uriString = "/nonexistent/jaas_missing_file_12345.pdf",
            mimeType = "application/pdf",
            fileName = "missing.pdf",
            delegate = missingFileDelegate
        )
        assertTrue(fileResult is OpenFileResult.FileMissing)
        assertNull(missingFileDelegate.lastLaunchedUri)
    }

    @Test
    fun tapEmptyZeroByteFileReturnsFileEmptyWithoutLaunchingIntent() {
        val emptyFile = File.createTempFile("jaas_empty", ".txt")
        try {
            assertEquals(0L, emptyFile.length())
            val delegate = FakeOpenDelegate()
            val result = FileStorageHelper.openReceivedFileWithDelegate(
                uriString = emptyFile.absolutePath,
                mimeType = "text/plain",
                fileName = emptyFile.name,
                delegate = delegate
            )
            assertTrue(result is OpenFileResult.FileEmpty)
            assertNull(delegate.lastLaunchedUri)
        } finally {
            emptyFile.delete()
        }

        val emptyContentDelegate = FakeOpenDelegate(contentInspection = ContentUriInspection.Empty)
        val contentResult = FileStorageHelper.openReceivedFileWithDelegate(
            uriString = "content://media/external_primary/downloads/106",
            mimeType = "text/plain",
            fileName = "empty.txt",
            delegate = emptyContentDelegate
        )
        assertTrue(contentResult is OpenFileResult.FileEmpty)
        assertNull(emptyContentDelegate.lastLaunchedUri)
    }

    @Test
    fun tapNullBlankOrInvalidUriReturnsInvalidUriSafely() {
        val delegate = FakeOpenDelegate()
        assertTrue(
            FileStorageHelper.openReceivedFileWithDelegate(null, "image/jpeg", "a.jpg", delegate) is OpenFileResult.InvalidUri
        )
        assertTrue(
            FileStorageHelper.openReceivedFileWithDelegate("   ", "image/jpeg", "a.jpg", delegate) is OpenFileResult.InvalidUri
        )
        assertTrue(
            FileStorageHelper.openReceivedFileWithDelegate("https://example.com/a.jpg", "image/jpeg", "a.jpg", delegate) is OpenFileResult.InvalidUri
        )
        assertEquals(0, delegate.launchAttempts)
    }

    @Test
    fun tapFileWithNoCompatibleViewerReturnsNoCompatibleAppInsteadOfCrashing() {
        val delegate = FakeOpenDelegate(
            contentInspection = ContentUriInspection.Valid("application/octet-stream", "archive.unknownext"),
            onLaunch = { _, _, _ -> throw ActivityNotFoundException("No viewer") }
        )
        val result = FileStorageHelper.openReceivedFileWithDelegate(
            uriString = "content://media/external_primary/downloads/107",
            mimeType = "application/octet-stream",
            fileName = "archive.unknownext",
            delegate = delegate
        )
        assertTrue(result is OpenFileResult.NoCompatibleApp)
    }

    @Test
    fun securityExceptionAndIoExceptionAreHandledSafelyWithoutCrashing() {
        val secDelegate = FakeOpenDelegate(
            contentInspection = ContentUriInspection.Valid("application/pdf", "doc.pdf"),
            onLaunch = { _, _, _ -> throw SecurityException("Permission revoked") }
        )
        val secResult = FileStorageHelper.openReceivedFileWithDelegate(
            uriString = "content://media/external_primary/downloads/108",
            mimeType = "application/pdf",
            fileName = "doc.pdf",
            delegate = secDelegate
        )
        assertTrue(secResult is OpenFileResult.PermissionDenied)

        val ioDelegate = FakeOpenDelegate(
            contentInspection = ContentUriInspection.Valid("application/pdf", "doc.pdf"),
            onLaunch = { _, _, _ -> throw IOException("Storage disconnected") }
        )
        val ioResult = FileStorageHelper.openReceivedFileWithDelegate(
            uriString = "content://media/external_primary/downloads/109",
            mimeType = "application/pdf",
            fileName = "doc.pdf",
            delegate = ioDelegate
        )
        assertTrue(ioResult is OpenFileResult.FileMissing)
    }
}
