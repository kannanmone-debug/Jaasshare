package com.example.transfer

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.io.StringReader
import java.io.StringWriter
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Properties

/**
 * Persists verified receiver-side `.part` checkpoints and sender-side resumable transfer sessions
 * in app-private storage (`filesDir/jaas_resume_state/`).
 *
 * All resume attempts validate:
 * 1. Matching transfer key (sender + relative path + filename + exact size + source fingerprint)
 * 2. `.part` file exists and has length >= verifiedOffsetBytes
 * 3. Tail 64 KB hash at verifiedOffsetBytes matches the saved checkpoint
 * 4. Any trailing unverified bytes beyond verifiedOffsetBytes are safely truncated before appending
 */
class ResumeCheckpointStore(private val baseDir: File) {

    constructor(context: Context) : this(File(context.filesDir, "jaas_resume_state"))

    private val receiverDir = File(baseDir, "receiver_checkpoints").apply { mkdirs() }
    private val senderSessionsFile = File(baseDir, "sender_resumable_sessions.properties")
    private val lock = Any()

    data class ReceiverCheckpoint(
        val transferKey: String,
        val senderName: String,
        val fileName: String,
        val relativePath: String,
        val expectedSizeBytes: Long,
        val sourceFingerprint: String,
        val partFilePath: String,
        val verifiedOffsetBytes: Long,
        val tailHashHex: String,
        val updatedAtMillis: Long = System.currentTimeMillis()
    )

    data class ResumableFileMetadata(
        val uriString: String,
        val name: String,
        val relativePath: String,
        val sizeBytes: Long,
        val mimeType: String,
        val sourceFingerprint: String,
        val sentBytes: Long,
        val completed: Boolean
    )

    data class ResumableSenderSession(
        val sessionId: String,
        val peerName: String,
        val peerDeviceTypeName: String,
        val targetIp: String?,
        val targetPort: Int,
        val targetBluetoothAddress: String?,
        val connectionMethodName: String,
        val files: List<ResumableFileMetadata>,
        val hasPersistedUriPermissions: Boolean,
        val updatedAtMillis: Long = System.currentTimeMillis()
    ) {
        val totalBytes: Long get() = files.sumOf { it.sizeBytes }
        val sentBytes: Long get() = files.sumOf { it.sentBytes.coerceIn(0L, it.sizeBytes) }
    }

    sealed class ResumeValidationResult {
        data class Valid(
            val partFile: File,
            val verifiedOffsetBytes: Long
        ) : ResumeValidationResult()

        data object NoCheckpoint : ResumeValidationResult()

        data class CorruptedOrChanged(val reason: String) : ResumeValidationResult()
    }

    fun saveReceiverCheckpoint(checkpoint: ReceiverCheckpoint) {
        synchronized(lock) {
            receiverDir.mkdirs()
            val file = checkpointFile(checkpoint.transferKey)
            val tmp = File(receiverDir, "${checkpoint.transferKey}.tmp")
            val props = Properties().apply {
                setProperty("transferKey", checkpoint.transferKey)
                setProperty("senderName", checkpoint.senderName)
                setProperty("fileName", checkpoint.fileName)
                setProperty("relativePath", checkpoint.relativePath)
                setProperty("expectedSizeBytes", checkpoint.expectedSizeBytes.toString())
                setProperty("sourceFingerprint", checkpoint.sourceFingerprint)
                setProperty("partFilePath", checkpoint.partFilePath)
                setProperty("verifiedOffsetBytes", checkpoint.verifiedOffsetBytes.toString())
                setProperty("tailHashHex", checkpoint.tailHashHex)
                setProperty("updatedAtMillis", checkpoint.updatedAtMillis.toString())
            }
            val encoded = encodeProperties(props)
            tmp.writeText(encoded, StandardCharsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(encoded, StandardCharsets.UTF_8)
                tmp.delete()
            }
        }
    }

    fun loadReceiverCheckpoint(transferKey: String): ReceiverCheckpoint? {
        synchronized(lock) {
            val file = checkpointFile(transferKey)
            if (!file.exists()) return null
            return runCatching {
                val props = decodeProperties(file.readText(StandardCharsets.UTF_8))
                ReceiverCheckpoint(
                    transferKey = props.getProperty("transferKey") ?: return null,
                    senderName = props.getProperty("senderName") ?: return null,
                    fileName = props.getProperty("fileName") ?: return null,
                    relativePath = props.getProperty("relativePath", ""),
                    expectedSizeBytes = props.getProperty("expectedSizeBytes")?.toLongOrNull() ?: return null,
                    sourceFingerprint = props.getProperty("sourceFingerprint") ?: return null,
                    partFilePath = props.getProperty("partFilePath") ?: return null,
                    verifiedOffsetBytes = props.getProperty("verifiedOffsetBytes")?.toLongOrNull() ?: return null,
                    tailHashHex = props.getProperty("tailHashHex", ""),
                    updatedAtMillis = props.getProperty("updatedAtMillis")?.toLongOrNull() ?: 0L
                )
            }.getOrNull()
        }
    }

    fun deleteReceiverCheckpoint(transferKey: String, deletePartFile: Boolean = false) {
        synchronized(lock) {
            val existing = loadReceiverCheckpoint(transferKey)
            checkpointFile(transferKey).delete()
            if (deletePartFile && existing != null) {
                runCatching { File(existing.partFilePath).delete() }
            }
        }
    }

    fun activePartFilePaths(maxAgeMillis: Long = CHECKPOINT_TTL_MS): Set<String> {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val result = mutableSetOf<String>()
            receiverDir.listFiles()?.forEach { file ->
                if (!file.name.endsWith(".properties")) return@forEach
                val cp = runCatching {
                    val props = decodeProperties(file.readText(StandardCharsets.UTF_8))
                    val updated = props.getProperty("updatedAtMillis")?.toLongOrNull() ?: 0L
                    if (now - updated > maxAgeMillis) {
                        val partPath = props.getProperty("partFilePath", "")
                        if (partPath.isNotBlank()) runCatching { File(partPath).delete() }
                        file.delete()
                        null
                    } else {
                        props.getProperty("partFilePath", "")
                    }
                }.getOrNull()
                if (!cp.isNullOrBlank()) {
                    result.add(cp)
                }
            }
            return result
        }
    }

    /**
     * Validates a persisted receiver checkpoint against the sender's file metadata and the `.part` file on disk.
     * Truncates any unverified trailing bytes beyond `verifiedOffsetBytes` so appends cannot duplicate data.
     */
    fun validateAndPrepareReceiverResume(
        senderName: String,
        fileName: String,
        relativePath: String,
        expectedSizeBytes: Long,
        sourceFingerprint: String
    ): ResumeValidationResult {
        if (sourceFingerprint.isBlank() || expectedSizeBytes <= 0L) {
            return ResumeValidationResult.NoCheckpoint
        }
        val key = buildTransferKey(senderName, relativePath, fileName, expectedSizeBytes, sourceFingerprint)
        val checkpoint = loadReceiverCheckpoint(key) ?: return ResumeValidationResult.NoCheckpoint

        if (System.currentTimeMillis() - checkpoint.updatedAtMillis > CHECKPOINT_TTL_MS) {
            deleteReceiverCheckpoint(key, deletePartFile = true)
            return ResumeValidationResult.NoCheckpoint
        }

        if (checkpoint.expectedSizeBytes != expectedSizeBytes ||
            checkpoint.sourceFingerprint != sourceFingerprint ||
            checkpoint.fileName != fileName ||
            checkpoint.relativePath != relativePath
        ) {
            deleteReceiverCheckpoint(key, deletePartFile = true)
            return ResumeValidationResult.CorruptedOrChanged("Source file metadata changed since last transfer.")
        }

        val partFile = File(checkpoint.partFilePath)
        if (!partFile.exists() || !partFile.isFile) {
            deleteReceiverCheckpoint(key, deletePartFile = false)
            return ResumeValidationResult.NoCheckpoint
        }

        val verifiedOffset = checkpoint.verifiedOffsetBytes
        if (verifiedOffset <= 0L || verifiedOffset > expectedSizeBytes || partFile.length() < verifiedOffset) {
            deleteReceiverCheckpoint(key, deletePartFile = true)
            return ResumeValidationResult.CorruptedOrChanged("Temporary partial file is incomplete or invalid.")
        }

        // Verify tail hash at verifiedOffset to guard against silent disk corruption or mismatched file
        val actualTailHash = runCatching { computeFileTailHash(partFile, verifiedOffset) }.getOrNull()
        if (actualTailHash == null || !actualTailHash.equals(checkpoint.tailHashHex, ignoreCase = true)) {
            deleteReceiverCheckpoint(key, deletePartFile = true)
            return ResumeValidationResult.CorruptedOrChanged("Partial file checksum mismatch; restarting cleanly.")
        }

        // Safely truncate any unverified trailing bytes written after the last verified checkpoint
        if (partFile.length() > verifiedOffset) {
            val truncated = runCatching {
                RandomAccessFile(partFile, "rw").use { raf ->
                    raf.setLength(verifiedOffset)
                }
                true
            }.getOrDefault(false)
            if (!truncated) {
                deleteReceiverCheckpoint(key, deletePartFile = true)
                return ResumeValidationResult.CorruptedOrChanged("Unable to align temporary file to checkpoint.")
            }
        }

        return ResumeValidationResult.Valid(partFile = partFile, verifiedOffsetBytes = verifiedOffset)
    }

    // --- Sender Resumable Session Persistence ---

    fun saveSenderSession(session: ResumableSenderSession) {
        synchronized(lock) {
            baseDir.mkdirs()
            val all = loadSenderSessions().filterNot { it.sessionId == session.sessionId }.toMutableList()
            all.add(0, session)
            writeSenderSessions(all.take(10))
        }
    }

    fun removeSenderSession(sessionId: String) {
        synchronized(lock) {
            val filtered = loadSenderSessions().filterNot { it.sessionId == sessionId }
            writeSenderSessions(filtered)
        }
    }

    fun loadSenderSessions(): List<ResumableSenderSession> {
        synchronized(lock) {
            if (!senderSessionsFile.exists()) return emptyList()
            val now = System.currentTimeMillis()
            return runCatching {
                val props = decodeProperties(senderSessionsFile.readText(StandardCharsets.UTF_8))
                val sessionCount = props.getProperty("count")?.toIntOrNull() ?: 0
                buildList {
                    for (i in 0 until sessionCount) {
                        val prefix = "s$i."
                        val updated = props.getProperty("${prefix}updatedAtMillis")?.toLongOrNull() ?: 0L
                        if (now - updated > CHECKPOINT_TTL_MS) continue
                        val fileCount = props.getProperty("${prefix}files.count")?.toIntOrNull() ?: 0
                        val files = buildList {
                            for (j in 0 until fileCount) {
                                val fp = "${prefix}f$j."
                                val uriString = props.getProperty("${fp}uriString") ?: continue
                                val name = props.getProperty("${fp}name") ?: continue
                                val sizeBytes = props.getProperty("${fp}sizeBytes")?.toLongOrNull() ?: continue
                                add(
                                    ResumableFileMetadata(
                                        uriString = uriString,
                                        name = name,
                                        relativePath = props.getProperty("${fp}relativePath", ""),
                                        sizeBytes = sizeBytes,
                                        mimeType = props.getProperty("${fp}mimeType", "application/octet-stream"),
                                        sourceFingerprint = props.getProperty("${fp}sourceFingerprint", ""),
                                        sentBytes = props.getProperty("${fp}sentBytes")?.toLongOrNull() ?: 0L,
                                        completed = props.getProperty("${fp}completed")?.toBooleanStrictOrNull() ?: false
                                    )
                                )
                            }
                        }
                        if (files.isEmpty()) continue
                        val sessionId = props.getProperty("${prefix}sessionId") ?: continue
                        val peerName = props.getProperty("${prefix}peerName") ?: continue
                        add(
                            ResumableSenderSession(
                                sessionId = sessionId,
                                peerName = peerName,
                                peerDeviceTypeName = props.getProperty("${prefix}peerDeviceTypeName", "MOBILE"),
                                targetIp = props.getProperty("${prefix}targetIp", "").takeIf { it.isNotBlank() },
                                targetPort = props.getProperty("${prefix}targetPort")?.toIntOrNull() ?: 54821,
                                targetBluetoothAddress = props.getProperty("${prefix}targetBluetoothAddress", "").takeIf { it.isNotBlank() },
                                connectionMethodName = props.getProperty("${prefix}connectionMethodName", "SAME_WIFI"),
                                files = files,
                                hasPersistedUriPermissions = props.getProperty("${prefix}hasPersistedUriPermissions")?.toBooleanStrictOrNull() ?: false,
                                updatedAtMillis = updated
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }
    }

    private fun writeSenderSessions(sessions: List<ResumableSenderSession>) {
        val props = Properties()
        props.setProperty("count", sessions.size.toString())
        sessions.forEachIndexed { i, s ->
            val prefix = "s$i."
            props.setProperty("${prefix}sessionId", s.sessionId)
            props.setProperty("${prefix}peerName", s.peerName)
            props.setProperty("${prefix}peerDeviceTypeName", s.peerDeviceTypeName)
            props.setProperty("${prefix}targetIp", s.targetIp ?: "")
            props.setProperty("${prefix}targetPort", s.targetPort.toString())
            props.setProperty("${prefix}targetBluetoothAddress", s.targetBluetoothAddress ?: "")
            props.setProperty("${prefix}connectionMethodName", s.connectionMethodName)
            props.setProperty("${prefix}hasPersistedUriPermissions", s.hasPersistedUriPermissions.toString())
            props.setProperty("${prefix}updatedAtMillis", s.updatedAtMillis.toString())
            props.setProperty("${prefix}files.count", s.files.size.toString())
            s.files.forEachIndexed { j, f ->
                val fp = "${prefix}f$j."
                props.setProperty("${fp}uriString", f.uriString)
                props.setProperty("${fp}name", f.name)
                props.setProperty("${fp}relativePath", f.relativePath)
                props.setProperty("${fp}sizeBytes", f.sizeBytes.toString())
                props.setProperty("${fp}mimeType", f.mimeType)
                props.setProperty("${fp}sourceFingerprint", f.sourceFingerprint)
                props.setProperty("${fp}sentBytes", f.sentBytes.toString())
                props.setProperty("${fp}completed", f.completed.toString())
            }
        }
        val encoded = encodeProperties(props)
        val tmp = File(baseDir, "sender_resumable_sessions.tmp")
        tmp.writeText(encoded, StandardCharsets.UTF_8)
        if (!tmp.renameTo(senderSessionsFile)) {
            senderSessionsFile.writeText(encoded, StandardCharsets.UTF_8)
            tmp.delete()
        }
    }

    private fun checkpointFile(transferKey: String): File {
        val safeKey = transferKey.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(96)
        return File(receiverDir, "$safeKey.properties")
    }

    private fun encodeProperties(props: Properties): String {
        val writer = StringWriter()
        props.store(writer, null)
        return writer.toString()
    }

    private fun decodeProperties(text: String): Properties {
        return Properties().apply {
            load(StringReader(text))
        }
    }

    companion object {
        const val CHECKPOINT_TTL_MS = 24L * 60L * 60L * 1000L // 24 hours
        const val CHECKPOINT_INTERVAL_BYTES = 4L * 1024L * 1024L // Flush checkpoint every 4 MB
        const val TAIL_HASH_WINDOW_BYTES = 64 * 1024 // 64 KB tail verification window

        fun buildTransferKey(
            senderName: String,
            relativePath: String,
            fileName: String,
            expectedSizeBytes: Long,
            sourceFingerprint: String
        ): String {
            val md = MessageDigest.getInstance("SHA-256")
            md.update("JAAS_RESUME_KEY_V1|".toByteArray(StandardCharsets.UTF_8))
            md.update(senderName.trim().lowercase().toByteArray(StandardCharsets.UTF_8))
            md.update("|".toByteArray(StandardCharsets.UTF_8))
            md.update(relativePath.toByteArray(StandardCharsets.UTF_8))
            md.update("|".toByteArray(StandardCharsets.UTF_8))
            md.update(fileName.toByteArray(StandardCharsets.UTF_8))
            md.update("|".toByteArray(StandardCharsets.UTF_8))
            md.update(expectedSizeBytes.toString().toByteArray(StandardCharsets.UTF_8))
            md.update("|".toByteArray(StandardCharsets.UTF_8))
            md.update(sourceFingerprint.toByteArray(StandardCharsets.UTF_8))
            return TransferCrypto.bytesToHex(md.digest()).take(40)
        }

        /**
         * Computes a lightweight, deterministic fingerprint of a source file without loading it into RAM.
         * Hashes file name, exact size, first 64 KB, and last 64 KB.
         */
        fun computeFileFingerprint(file: File, fileName: String = file.name): String {
            val size = file.length()
            val md = MessageDigest.getInstance("SHA-256")
            md.update("JAAS_SRC_FP_V1|".toByteArray(StandardCharsets.UTF_8))
            md.update(fileName.toByteArray(StandardCharsets.UTF_8))
            md.update("|".toByteArray(StandardCharsets.UTF_8))
            md.update(size.toString().toByteArray(StandardCharsets.UTF_8))
            md.update("|".toByteArray(StandardCharsets.UTF_8))

            val headLen = minOf(size, TAIL_HASH_WINDOW_BYTES.toLong()).toInt()
            if (headLen > 0) {
                RandomAccessFile(file, "r").use { raf ->
                    val head = ByteArray(headLen)
                    raf.readFully(head)
                    md.update(head)
                    if (size > TAIL_HASH_WINDOW_BYTES) {
                        val tailLen = minOf(size - headLen, TAIL_HASH_WINDOW_BYTES.toLong()).toInt()
                        if (tailLen > 0) {
                            raf.seek(size - tailLen)
                            val tail = ByteArray(tailLen)
                            raf.readFully(tail)
                            md.update(tail)
                        }
                    }
                }
            }
            return TransferCrypto.bytesToHex(md.digest()).take(32)
        }

        /**
         * Computes a lightweight fingerprint from a content:// Uri using ParcelFileDescriptor when seekable,
         * or first 64 KB + size when stream-only.
         */
        fun computeUriFingerprint(context: Context, uri: Uri, fileName: String, expectedSize: Long): String {
            val md = MessageDigest.getInstance("SHA-256")
            md.update("JAAS_SRC_FP_V1|".toByteArray(StandardCharsets.UTF_8))
            md.update(fileName.toByteArray(StandardCharsets.UTF_8))
            md.update("|".toByteArray(StandardCharsets.UTF_8))
            md.update(expectedSize.toString().toByteArray(StandardCharsets.UTF_8))
            md.update("|".toByteArray(StandardCharsets.UTF_8))

            val usedPfd = runCatching {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    FileInputStream(pfd.fileDescriptor).use { fis ->
                        val channel = fis.channel
                        val actualSize = runCatching { channel.size() }.getOrDefault(expectedSize)
                        val headLen = minOf(actualSize.coerceAtLeast(0L), TAIL_HASH_WINDOW_BYTES.toLong()).toInt()
                        if (headLen > 0) {
                            val buf = ByteArray(headLen)
                            val read = readUpTo(fis, buf)
                            if (read > 0) md.update(buf, 0, read)
                        }
                        if (actualSize > TAIL_HASH_WINDOW_BYTES) {
                            val tailLen = minOf(actualSize - TAIL_HASH_WINDOW_BYTES, TAIL_HASH_WINDOW_BYTES.toLong()).toInt()
                            if (tailLen > 0) {
                                channel.position(actualSize - tailLen)
                                val tailBuf = ByteArray(tailLen)
                                val read = readUpTo(fis, tailBuf)
                                if (read > 0) md.update(tailBuf, 0, read)
                            }
                        }
                    }
                    true
                } ?: false
            }.getOrDefault(false)

            if (!usedPfd) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        val buf = ByteArray(TAIL_HASH_WINDOW_BYTES)
                        val read = readUpTo(input, buf)
                        if (read > 0) md.update(buf, 0, read)
                    }
                }
            }
            return TransferCrypto.bytesToHex(md.digest()).take(32)
        }

        fun computeFileTailHash(file: File, offsetBytes: Long): String {
            val md = MessageDigest.getInstance("SHA-256")
            if (offsetBytes <= 0L) return TransferCrypto.bytesToHex(md.digest()).take(32)
            val window = minOf(offsetBytes, TAIL_HASH_WINDOW_BYTES.toLong()).toInt()
            val startPos = offsetBytes - window
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(startPos)
                val buf = ByteArray(window)
                raf.readFully(buf)
                md.update(buf)
            }
            return TransferCrypto.bytesToHex(md.digest()).take(32)
        }

        /**
         * Seeds a SHA-256 MessageDigest with the first [offsetBytes] of a file without loading it into RAM.
         */
        fun feedPrefixIntoSha256(file: File, offsetBytes: Long, digest: MessageDigest) {
            if (offsetBytes <= 0L) return
            val buf = ByteArray(256 * 1024)
            var remaining = offsetBytes
            FileInputStream(file).use { input ->
                while (remaining > 0L) {
                    val toRead = minOf(remaining, buf.size.toLong()).toInt()
                    val n = input.read(buf, 0, toRead)
                    if (n <= 0) break
                    digest.update(buf, 0, n)
                    remaining -= n
                }
            }
        }

        /**
         * Feeds the first [offsetBytes] of an InputStream into a SHA-256 MessageDigest and leaves the stream
         * positioned at exactly [offsetBytes]. Returns actual bytes consumed.
         */
        fun advanceStreamAndHash(input: InputStream, offsetBytes: Long, digest: MessageDigest): Long {
            if (offsetBytes <= 0L) return 0L
            val buf = ByteArray(256 * 1024)
            var remaining = offsetBytes
            var total = 0L
            while (remaining > 0L) {
                val toRead = minOf(remaining, buf.size.toLong()).toInt()
                val n = input.read(buf, 0, toRead)
                if (n <= 0) break
                digest.update(buf, 0, n)
                remaining -= n
                total += n
            }
            return total
        }

        private fun readUpTo(input: InputStream, target: ByteArray): Int {
            var total = 0
            while (total < target.size) {
                val n = input.read(target, total, target.size - total)
                if (n <= 0) break
                total += n
            }
            return total
        }
    }
}
