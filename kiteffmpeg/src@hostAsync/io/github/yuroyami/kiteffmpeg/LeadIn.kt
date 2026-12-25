package io.github.yuroyami.kiteffmpeg

/**
 * The sound at the start of a copy that a seek put at a keyframe. MPEG-TS and MPEG-PS keep sound of up to two
 * seconds before a picture beside it in the file, so that sound comes after the seek too. Copied, it would play
 * over nothing, or over the frozen last picture of the clip before it (#597). So sound that ends before the first
 * picture shows is left out, and sound that comes before that picture waits for it.
 *
 * @param picture the index of the stream of moving pictures, or null when nothing has to wait.
 * @param write gets each packet that stays, valid only during the call.
 */
internal class LeadIn(
    private val picture: Int?,
    private val startMicros: Long,
    private val write: (PacketHandle, StreamInfo, CopyTime) -> Unit,
) : AutoCloseable {
    private class Held(val packet: PacketHandle, val stream: StreamInfo, val time: CopyTime)

    private val held = ArrayDeque<Held>()
    private val limit = StartLimit()

    /** From when on sound is kept, or null while the first picture has not come. */
    private var keepsFrom: Long? = if (picture == null || startMicros <= 0) CopyTime.UNKNOWN else null

    fun accept(packet: PacketHandle, stream: StreamInfo, time: CopyTime) {
        if (keepsFrom == null) {
            if (stream.type == MediaType.Audio && !limit.isReached) {
                limit.note(packet, time)
                held.addLast(Held(packet.reference(), stream, time))
                return
            }
            if (stream.index == picture) open(leadInEnd(time, startMicros)) else if (stream.type == MediaType.Audio) finish()
        }
        pass(packet, stream, time)
    }

    /** Lets everything through that still waits, when no picture came. */
    fun finish() {
        if (keepsFrom == null) open(CopyTime.UNKNOWN)
    }

    private fun open(from: Long) {
        keepsFrom = from
        while (held.isNotEmpty()) {
            val next = held.removeFirst()
            try {
                pass(next.packet, next.stream, next.time)
            } finally {
                next.packet.free()
            }
        }
    }

    private fun pass(packet: PacketHandle, stream: StreamInfo, time: CopyTime) {
        if (!endsBefore(keepsFrom ?: CopyTime.UNKNOWN, packet, stream, time)) write(packet, stream, time)
    }

    override fun close() {
        while (held.isNotEmpty()) held.removeFirst().packet.free()
    }
}

/**
 * How much of a start waits at most for a stream that does not come: three seconds and 1024 packets, whichever is
 * more, because TrueHD has 1200 packets a second. 32 MB end the wait as well, but not within the first second, which a
 * MOV reader may give of one track before it gives the other: uncompressed pictures have 100 MB there. 256 MB end it anyway.
 */
internal class StartLimit {
    private var packets = 0
    private var bytes = 0L
    private var from = Long.MAX_VALUE
    private var to = Long.MIN_VALUE

    fun note(packet: PacketHandle, time: CopyTime) {
        packets++
        bytes += packet.size
        if (time.shows == CopyTime.UNKNOWN) return
        from = minOf(from, time.shows)
        to = maxOf(to, time.shows)
    }

    /** Packets without a time are bounded by their number. */
    val isReached: Boolean
        get() = bytes >= (if (from == Long.MAX_VALUE || to - from > 1_000_000L) MAX_BYTES else MAX_FIRST_BYTES) || (packets >= MIN_PACKETS && (from == Long.MAX_VALUE || to - from >= MIN_MICROS))

    private companion object {
        const val MIN_PACKETS = 1024
        const val MIN_MICROS = 3_000_000L
        const val MAX_BYTES = 32L shl 20
        const val MAX_FIRST_BYTES = 256L shl 20
    }
}

/** From when on the sound of a cut at [startMicros] is kept, when its first picture has the time [picture]. */
internal fun leadInEnd(picture: CopyTime, startMicros: Long): Long = minOf(picture.shows, startMicros)

/** Whether [packet] is sound that is over at [from]. */
internal fun endsBefore(from: Long, packet: PacketHandle, stream: StreamInfo, time: CopyTime): Boolean =
    stream.type == MediaType.Audio && time.shows != CopyTime.UNKNOWN && time.shows < from &&
        time.shows + rescaleQ(packet.duration, stream.timeBase, Rational.Microseconds) <= from
