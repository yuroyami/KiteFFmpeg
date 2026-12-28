package io.github.yuroyami.kiteffmpeg

/**
 * Finds the packets of a copied [stream] that need a key which their input does not have. No muxer writes down how the packets that it
 * gets were encrypted, so nobody could read them in the output, with the key or without.
 *
 * FFmpeg marks the packets of a clear start too. The list of the encrypted parts of a picture tells the two apart. Sound has no such
 * list, so its decoder has to take the packet. [source] opens that decoder, and is null where the caller described the stream.
 */
@OptIn(KiteFFmpegLowLevelApi::class)
internal class LockedPackets(private val source: MediaSource?, private val stream: StreamInfo) : AutoCloseable {
    private var decoder: StreamDecoder? = null
    private var isDecoderAsked = false

    /** Fails with the error of a decoder when [packet] is one of them. */
    fun refuse(packet: PacketHandle) {
        val listed = packetEncryptionOf(packet.sideData(EncryptionInfo.avValue) ?: return, packetSize = null).ranges
        if (listed.any { it.encryptedBytes > 0 }) throw FFmpegException(avError(FFmpegError.KC_STILL_ENCRYPTED))
        if (listed.isNotEmpty() || stream.type != MediaType.Audio) return
        if (!isDecoderAsked) {
            isDecoderAsked = true
            // A build without a decoder for the codec cannot tell, and copies it as it is.
            decoder = runCatching { source?.openDecoder(stream) }.getOrNull()
        }
        val decoder = decoder ?: return
        val failure = runCatching {
            val _ = ownedPacket(packet.reference(), stream.timeBase).use(decoder::send)
            while (true) (decoder.receive() ?: break).close()
        }.exceptionOrNull()
        // Any other failure says nothing about a key.
        if (failure is FFmpegException && failure.needsKey) throw failure
    }

    override fun close() {
        decoder?.close()
    }
}
