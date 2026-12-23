package io.github.yuroyami.kiteffmpeg

/**
 * Times for the copied packets of a video stream that states none (#362). The decode times are
 * counted at the stream's rate from [clock]'s start, and each picture shows at the time that its
 * place on the screen counts to, which [PictureOrder] finds from what [parser] reads. Without a
 * parser, or with a codec that states no order, pictures show as they decode.
 *
 * The sink calls it under its mux lock.
 */
internal class UntimedPictures(
    private val clock: UntimedClock,
    private val parser: PacketParser?,
    delay: Int,
) : AutoCloseable {
    /** Decided by the first packet: a stream that states one time states them all. */
    var counts: Boolean? = null
        private set
    private var write: ((PacketHandle) -> Unit)? = null

    private val order = PictureOrder<PacketHandle>(delay) { packet, decoded, shown ->
        try {
            packet.dts = clock.pictureAt(decoded)
            packet.pts = clock.pictureAt(shown)
            if (packet.duration <= 0L) packet.duration = clock.pictureLength
            checkNotNull(write)(packet)
        } finally {
            packet.free()
        }
    }

    /** Takes [packet] when its stream states no times, and hands [write] what has a time by now. Answers whether it took it. */
    fun take(packet: PacketHandle, write: (PacketHandle) -> Unit): Boolean {
        val counts = counts ?: (packet.pts == FrameInfo.NOPTS && packet.dts == FrameInfo.NOPTS).also { counts = it }
        if (!counts) return false
        this.write = write
        val place = parser?.read(packet)?.order
        order.add(packet.reference(), place, packet.isKeyframe)
        return true
    }

    /** Hands [write] what is held, after the last packet. */
    fun finish(write: (PacketHandle) -> Unit) {
        this.write = write
        order.finish()
    }

    override fun close() {
        order.discard { it.free() }
        parser?.close()
    }
}
