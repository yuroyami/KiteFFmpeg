package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CoroutineDispatcher
import kotlin.coroutines.cancellation.CancellationException

/**
 * What a protection system needs to give the key of an encrypted stream (#538). It is the content of one `pssh` box of
 * the MP4. The library does not decrypt with it: hand it to Android's `MediaDrm`, Apple's `AVContentKeySession` or
 * whatever holds the licence.
 *
 * @property systemId the 16 bytes that name the protection system, such as Widevine or PlayReady
 * @property keyIds the ids of the keys that the box lists. Boxes of version 0 list none
 * @property data what the box holds for the system, without the header of the box
 */
public class ProtectionSystem(public val systemId: ByteArray, public val keyIds: List<ByteArray>, public val data: ByteArray) {
    override fun equals(other: Any?): Boolean = this === other || other is ProtectionSystem &&
        systemId.contentEquals(other.systemId) && data.contentEquals(other.data) &&
        keyIds.size == other.keyIds.size && keyIds.indices.all { keyIds[it].contentEquals(other.keyIds[it]) }

    override fun hashCode(): Int =
        31 * (31 * systemId.contentHashCode() + keyIds.fold(1) { hash, id -> 31 * hash + id.contentHashCode() }) + data.contentHashCode()

    override fun toString(): String =
        "ProtectionSystem(systemId=${systemId.toHexString()}, keyIds=${keyIds.map { it.toHexString() }}, data=${data.size} bytes)"
}

/**
 * Says that a stream is encrypted. See [MediaSource.protectionOf].
 *
 * @property systems the protection systems that the file names for its encrypted streams, as far as it was read by
 *   then, as [MediaSource.protectionSystems] gives them. It is empty when the app
 *   has to know by itself where the key comes from
 */
public class StreamProtection(public val systems: List<ProtectionSystem>) {
    override fun equals(other: Any?): Boolean = this === other || other is StreamProtection && systems == other.systems

    override fun hashCode(): Int = systems.hashCode()

    override fun toString(): String = "StreamProtection(systems=$systems)"
}

/**
 * The protection systems that this input has named by now: the content of every `pssh` box that was read, each one once.
 * A pipe and a file that changes its keys on the way have such boxes between the packets, so ask again after a packet
 * whose [PacketEncryption.keyId] is new. Do not call it while another thread reads this source.
 *
 * An HLS playlist gives only the boxes of its first segments, because FFmpeg passes on nothing of a later one. A new key
 * still shows in [PacketEncryption.keyId], and the app takes its box from the `EXT-X-KEY` line of the playlist.
 *
 * It does not say which streams are encrypted, which [protectionOf] and [Packet.encryption] do.
 */
@Throws(FFmpegException::class, IllegalStateException::class)
public fun MediaSource.protectionSystems(): List<ProtectionSystem> =
    streams.flatMap { stream -> protectionInfo(stream.index)?.let(::protectionSystemsOf).orEmpty() }.distinct()

/**
 * What the MP4 or MOV file says about the encryption of [stream], or null when the stream is clear. It answers the
 * same with and without the key, so an app can tell a stream that needs one from a damaged file. Any other container but
 * a playlist answers null.
 *
 * This reads the header of the file again, so ask once. The source stays where it stands.
 *
 * @param dispatcher where the blocking work runs, as in [MediaSource.seekMicros]
 * @throws FFmpegException with [FFmpegError.Unsupported] when the input cannot seek back to its header, or is an HLS or
 *   DASH playlist. There [Packet.encryption] still says it for each packet, and [protectionSystems] gives the systems
 */
@Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class, CancellationException::class)
public suspend fun MediaSource.protectionOf(stream: StreamInfo, dispatcher: CoroutineDispatcher? = null): StreamProtection? {
    require(streams.any { it.index == stream.index }) { "stream ${stream.index} is not one of this source" }
    val formats = formatName.split(',')
    val isMp4 = "mp4" in formats
    if ("hls" in formats || "dash" in formats || isMp4 && !isSeekable) {
        throw FFmpegException(FFmpegError.Unsupported(0, "the header of this $formatName input cannot be read again, so ask Packet.encryption"))
    }
    return if (isMp4) offload(dispatcher, this) { mp4Protection(stream) } else null
}

/**
 * A stretch of an encrypted packet: [clearBytes] that are not encrypted, and [encryptedBytes] after them.
 *
 * @property clearBytes the bytes to leave as they are
 * @property encryptedBytes the bytes to decrypt
 */
public class EncryptedRange(public val clearBytes: Int, public val encryptedBytes: Int) {
    override fun equals(other: Any?): Boolean =
        this === other || other is EncryptedRange && clearBytes == other.clearBytes && encryptedBytes == other.encryptedBytes

    override fun hashCode(): Int = 31 * clearBytes + encryptedBytes

    override fun toString(): String = "EncryptedRange(clearBytes=$clearBytes, encryptedBytes=$encryptedBytes)"
}

/**
 * How one packet of an MP4 under Common Encryption (ISO/IEC 23001-7) is encrypted, for a system component that decrypts it,
 * such as Android's `MediaCrypto`. [Packet.encryption] reads it.
 *
 * @property scheme the four letters of the scheme, such as `cenc` or `cbcs`
 * @property keyId the id of the key, 16 bytes
 * @property initializationVector the initialization vector of this packet, 16 bytes. Where the file has 8, zeros follow them
 * @property encryptedBlocks how many blocks of 16 bytes are encrypted before [clearBlocks] follow, in a scheme with a
 *   pattern. Both are 0 without one, and then every byte of a range is encrypted
 * @property clearBlocks how many blocks stay clear in each round of the pattern
 * @property ranges the stretches of the packet from its start to its end, one or more
 */
public class PacketEncryption(
    public val scheme: String,
    public val keyId: ByteArray,
    public val initializationVector: ByteArray,
    public val encryptedBlocks: Int,
    public val clearBlocks: Int,
    public val ranges: List<EncryptedRange>,
) {
    override fun equals(other: Any?): Boolean = this === other || other is PacketEncryption &&
        scheme == other.scheme && keyId.contentEquals(other.keyId) && initializationVector.contentEquals(other.initializationVector) &&
        encryptedBlocks == other.encryptedBlocks && clearBlocks == other.clearBlocks && ranges == other.ranges

    override fun hashCode(): Int {
        var result = scheme.hashCode()
        result = 31 * result + keyId.contentHashCode()
        result = 31 * result + initializationVector.contentHashCode()
        result = 31 * result + encryptedBlocks
        result = 31 * result + clearBlocks
        return 31 * result + ranges.hashCode()
    }

    override fun toString(): String =
        "PacketEncryption(scheme=$scheme, keyId=${keyId.toHexString()}, initializationVector=${initializationVector.toHexString()}, " +
            "encryptedBlocks=$encryptedBlocks, clearBlocks=$clearBlocks, ranges=$ranges)"
}

/**
 * How this packet is encrypted, or null when it is clear. A source that was opened with the key gives clear packets, so
 * open it without one to pass the packets on. [MediaSource.protectionOf] says whether a stream is encrypted at all.
 *
 * FFmpeg does not read the groups of samples that change the key inside a track. There [PacketEncryption.keyId] is the
 * key that the track names for all, and a clear packet in such a group can say that it is encrypted.
 */
@KiteFFmpegLowLevelApi
@Throws(IllegalStateException::class)
public fun Packet.encryption(): PacketEncryption? = sideData(EncryptionInfo)?.let { packetEncryptionOf(it, sizeBytes) }

/** How this packet is encrypted, or null when it is clear. See [Packet.encryption]. */
@KiteFFmpegLowLevelApi
@Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
public suspend fun AsyncPacket.encryption(): PacketEncryption? = sideData(EncryptionInfo)?.let { packetEncryptionOf(it, sizeBytes) }

/** KC_PACKET_SIDE_DATA_ENCRYPTION_INFO, which the C code compares with FFmpeg's number. */
internal val EncryptionInfo = PacketSideDataType(25)

/** Reads what FFmpeg's `encryption_info.c` packed: numbers of 32 bits with the high byte first, and runs of bytes. */
private class PackedFields(private val bytes: ByteArray) {
    private var at = 0

    fun number(): Int {
        val value = (0 until 4).fold(0) { sum, i -> (sum shl 8) or (bytes[at + i].toInt() and 0xFF) }
        at += 4
        return value
    }

    fun take(count: Int): ByteArray = bytes.copyOfRange(at, at + count).also { at += count }
}

/** The count of the systems, then for each one the sizes and the bytes of its id, its keys and its data. */
internal fun protectionSystemsOf(bytes: ByteArray): List<ProtectionSystem> = with(PackedFields(bytes)) {
    List(number()) {
        val (systemSize, keys, keySize, dataSize) = List(4) { number() }
        ProtectionSystem(take(systemSize), List(keys) { take(keySize) }, take(dataSize))
    }
}

/** Without a [packetSize], what the file lists of the packet stays empty where it lists nothing. */
internal fun packetEncryptionOf(bytes: ByteArray, packetSize: Int?): PacketEncryption = with(PackedFields(bytes)) {
    val scheme = take(4).decodeToString()
    val (encrypted, clear, idSize) = List(3) { number() }
    val (ivSize, count) = List(2) { number() }
    val id = take(idSize)
    val iv = take(ivSize)
    val ranges = List(count) { EncryptedRange(clearBytes = number(), encryptedBytes = number()) }
    // Without a list, the whole packet is encrypted.
    PacketEncryption(scheme, id, iv, encrypted, clear, ranges.ifEmpty { listOfNotNull(packetSize?.let { EncryptedRange(0, it) }) })
}
