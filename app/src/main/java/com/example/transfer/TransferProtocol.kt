package com.example.transfer

import com.example.model.ConnectionMethod
import com.example.model.DeviceType
import com.example.model.FileOfferItem
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

object TransferProtocol {
    const val MAGIC: Int = 0x4A414153 // "JAAS"
    const val PROTOCOL_VERSION: Byte = 1

    const val TYPE_SERVER_CHALLENGE: Byte = 0x01
    const val TYPE_CLIENT_OFFER: Byte = 0x02
    const val TYPE_OFFER_DECISION: Byte = 0x03
    const val TYPE_FILE_START: Byte = 0x10
    const val TYPE_FILE_CHUNK: Byte = 0x11
    const val TYPE_FILE_EOF: Byte = 0x12
    const val TYPE_FILE_ACK: Byte = 0x13
    const val TYPE_FILE_START_EXT: Byte = 0x14
    const val TYPE_FILE_RESUME_INFO: Byte = 0x15
    const val TYPE_SESSION_COMPLETE: Byte = 0x20
    const val TYPE_ABORT: Byte = 0x7F

    const val EXT2_CAPABILITY_MARKER = "|JAAS_EXT2"

    const val CHUNK_SIZE_BYTES = 512 * 1024 // 512 KB streaming buffer for stable high-speed Wi-Fi
    const val MAX_FRAME_PAYLOAD_BYTES = 2 * 1024 * 1024 // 2 MB max frame payload (supports up to 1 MB chunks + GCM tag)

    data class ServerChallenge(
        val receiverName: String,
        val receiverDeviceType: DeviceType,
        val serverNonce: ByteArray,
        val encryptEnabled: Boolean
    )

    data class ClientOffer(
        val senderName: String,
        val senderDeviceType: DeviceType,
        val connectionMethod: ConnectionMethod,
        val clientNonce: ByteArray,
        val authHmac: ByteArray,
        val files: List<FileOfferItem>
    )

    data class OfferDecision(
        val accepted: Boolean,
        val reason: String,
        val supportsExtendedFrames: Boolean = false
    )

    data class FileResumeInfo(
        val fileIndex: Int,
        val resumeOffsetBytes: Long,
        val resumed: Boolean,
        val message: String
    )

    data class FileAck(
        val fileIndex: Int,
        val ok: Boolean,
        val message: String
    )

    fun writeServerChallenge(out: DataOutputStream, challenge: ServerChallenge) {
        out.writeInt(MAGIC)
        out.writeByte(PROTOCOL_VERSION.toInt())
        out.writeByte(TYPE_SERVER_CHALLENGE.toInt())
        out.writeUTF(challenge.receiverName.take(64))
        out.writeUTF(challenge.receiverDeviceType.name)
        out.writeInt(challenge.serverNonce.size)
        out.write(challenge.serverNonce)
        out.writeBoolean(challenge.encryptEnabled)
        out.flush()
    }

    fun readServerChallenge(input: DataInputStream): ServerChallenge {
        val magic = input.readInt()
        if (magic != MAGIC) throw IOException("Not a valid JAAS SHARE endpoint")
        val version = input.readByte()
        if (version != PROTOCOL_VERSION) throw IOException("Unsupported protocol version: $version")
        val frameType = input.readByte()
        if (frameType != TYPE_SERVER_CHALLENGE) throw IOException("Expected server challenge frame")
        val name = input.readUTF()
        val type = runCatching { DeviceType.valueOf(input.readUTF()) }.getOrDefault(DeviceType.MOBILE)
        val nonceLen = input.readInt()
        if (nonceLen !in 8..64) throw IOException("Invalid server nonce length")
        val nonce = ByteArray(nonceLen)
        input.readFully(nonce)
        val encrypt = input.readBoolean()
        return ServerChallenge(name, type, nonce, encrypt)
    }

    fun writeClientOffer(out: DataOutputStream, offer: ClientOffer) {
        out.writeByte(TYPE_CLIENT_OFFER.toInt())
        out.writeUTF(offer.senderName.take(64))
        out.writeUTF(offer.senderDeviceType.name)
        out.writeUTF(offer.connectionMethod.name)
        out.writeInt(offer.clientNonce.size)
        out.write(offer.clientNonce)
        out.writeInt(offer.authHmac.size)
        out.write(offer.authHmac)
        out.writeInt(offer.files.size)
        offer.files.forEach { file ->
            out.writeInt(file.index)
            out.writeUTF(file.name.take(200))
            out.writeLong(file.sizeBytes)
            out.writeUTF(file.mimeType.take(128))
        }
        out.flush()
    }

    fun readClientOffer(input: DataInputStream): ClientOffer {
        val type = input.readByte()
        if (type != TYPE_CLIENT_OFFER) throw IOException("Expected client offer frame")
        val senderName = input.readUTF()
        val senderType = runCatching { DeviceType.valueOf(input.readUTF()) }.getOrDefault(DeviceType.MOBILE)
        val method = runCatching { ConnectionMethod.valueOf(input.readUTF()) }
            .getOrDefault(ConnectionMethod.SAME_WIFI)
        val nonceLen = input.readInt()
        if (nonceLen !in 8..64) throw IOException("Invalid client nonce length")
        val clientNonce = ByteArray(nonceLen)
        input.readFully(clientNonce)
        val hmacLen = input.readInt()
        if (hmacLen !in 16..64) throw IOException("Invalid HMAC length")
        val authHmac = ByteArray(hmacLen)
        input.readFully(authHmac)
        val fileCount = input.readInt()
        if (fileCount !in 1..5000) throw IOException("Invalid file count: $fileCount")
        val files = ArrayList<FileOfferItem>(fileCount)
        repeat(fileCount) {
            val idx = input.readInt()
            val name = input.readUTF()
            val size = input.readLong().coerceAtLeast(0L)
            val mime = input.readUTF()
            files.add(FileOfferItem(idx, name, size, mime))
        }
        return ClientOffer(senderName, senderType, method, clientNonce, authHmac, files)
    }

    fun writeOfferDecision(out: DataOutputStream, decision: OfferDecision) {
        out.writeByte(TYPE_OFFER_DECISION.toInt())
        out.writeBoolean(decision.accepted)
        val wireReason = if (decision.accepted && decision.supportsExtendedFrames && !decision.reason.contains(EXT2_CAPABILITY_MARKER)) {
            "${decision.reason.take(140)}$EXT2_CAPABILITY_MARKER"
        } else {
            decision.reason.take(160)
        }
        out.writeUTF(wireReason)
        out.flush()
    }

    fun readOfferDecision(input: DataInputStream): OfferDecision {
        val type = input.readByte()
        if (type != TYPE_OFFER_DECISION) throw IOException("Expected offer decision frame")
        val accepted = input.readBoolean()
        val rawReason = input.readUTF()
        val supportsExt = rawReason.contains(EXT2_CAPABILITY_MARKER)
        val cleanReason = rawReason.replace(EXT2_CAPABILITY_MARKER, "").trim()
        return OfferDecision(accepted, cleanReason, supportsExtendedFrames = supportsExt)
    }

    fun writeFileStart(out: DataOutputStream, fileIndex: Int, fileName: String, sizeBytes: Long) {
        out.writeByte(TYPE_FILE_START.toInt())
        out.writeInt(fileIndex)
        out.writeUTF(fileName.take(200))
        out.writeLong(sizeBytes)
        out.flush()
    }

    fun writeFileStartExt(
        out: DataOutputStream,
        fileIndex: Int,
        fileName: String,
        relativePath: String,
        sizeBytes: Long,
        sourceFingerprint: String,
        allowResume: Boolean
    ) {
        out.writeByte(TYPE_FILE_START_EXT.toInt())
        out.writeInt(fileIndex)
        out.writeUTF(fileName.take(200))
        out.writeUTF(relativePath.take(400))
        out.writeLong(sizeBytes)
        out.writeUTF(sourceFingerprint.take(64))
        out.writeBoolean(allowResume)
        out.flush()
    }

    fun writeFileResumeInfo(out: DataOutputStream, info: FileResumeInfo) {
        out.writeByte(TYPE_FILE_RESUME_INFO.toInt())
        out.writeInt(info.fileIndex)
        out.writeLong(info.resumeOffsetBytes)
        out.writeBoolean(info.resumed)
        out.writeUTF(info.message.take(160))
        out.flush()
    }

    fun readFileResumeInfo(input: DataInputStream): FileResumeInfo {
        val type = input.readByte()
        if (type == TYPE_ABORT) {
            throw IOException(input.readUTF())
        }
        if (type != TYPE_FILE_RESUME_INFO) throw IOException("Expected file resume info frame (got $type)")
        val fileIndex = input.readInt()
        val offset = input.readLong().coerceAtLeast(0L)
        val resumed = input.readBoolean()
        val msg = input.readUTF()
        return FileResumeInfo(fileIndex, offset, resumed, msg)
    }

    fun writeFileChunk(out: DataOutputStream, chunkSeq: Long, payload: ByteArray, length: Int = payload.size) {
        out.writeByte(TYPE_FILE_CHUNK.toInt())
        out.writeLong(chunkSeq)
        out.writeInt(length)
        out.write(payload, 0, length)
    }

    fun writeFileEof(out: DataOutputStream, fileIndex: Int, sha256: ByteArray) {
        out.writeByte(TYPE_FILE_EOF.toInt())
        out.writeInt(fileIndex)
        out.writeInt(sha256.size)
        out.write(sha256)
        out.flush()
    }

    fun writeFileAck(out: DataOutputStream, ack: FileAck) {
        out.writeByte(TYPE_FILE_ACK.toInt())
        out.writeInt(ack.fileIndex)
        out.writeBoolean(ack.ok)
        out.writeUTF(ack.message.take(160))
        out.flush()
    }

    fun readFileAck(input: DataInputStream): FileAck {
        val type = input.readByte()
        if (type == TYPE_ABORT) {
            throw IOException(input.readUTF())
        }
        if (type != TYPE_FILE_ACK) throw IOException("Expected file ACK frame (got $type)")
        val idx = input.readInt()
        val ok = input.readBoolean()
        val msg = input.readUTF()
        return FileAck(idx, ok, msg)
    }

    fun writeSessionComplete(out: DataOutputStream) {
        out.writeByte(TYPE_SESSION_COMPLETE.toInt())
        out.flush()
    }

    fun writeAbort(out: DataOutputStream, reason: String) {
        runCatching {
            out.writeByte(TYPE_ABORT.toInt())
            out.writeUTF(reason.take(160))
            out.flush()
        }
    }
}
