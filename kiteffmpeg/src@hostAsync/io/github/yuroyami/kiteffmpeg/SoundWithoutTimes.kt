package io.github.yuroyami.kiteffmpeg

/**
 * The sound at the start of a cut whose first packets do not say when they show. Ogg states a time once a page, and
 * MPEG-TS once a group of packets, so a seek can land on packets without one. They wait for the first packet of their
 * stream that has a time, and theirs is counted back from it. Without a time a cut could not tell which of them lie before
 * its start.
 */
internal class SoundWithoutTimes(private val times: CopyTimes) : AutoCloseable {
    private class Waiting(val stream: StreamInfo, val packets: ArrayDeque<PacketHandle> = ArrayDeque())

    /** One for each stream that gave a packet, by its index. */
    private val streams = HashMap<Int, Waiting>()
    private val settled = HashSet<Int>()

    /** Hands [next] the [packet] and those that waited for it, each valid only during the call. */
    fun accept(packet: PacketHandle, stream: StreamInfo, time: CopyTime, next: (PacketHandle, StreamInfo, CopyTime) -> Unit) {
        if (stream.type != MediaType.Audio || stream.index in settled) return next(packet, stream, time)
        val waiting = streams.getOrPut(stream.index) { Waiting(stream) }
        if (time.shows == CopyTime.UNKNOWN && waiting.packets.size < MAX_WAITING) {
            waiting.packets.addLast(packet.reference())
            return
        }
        // A packet that was read before the sample rate was known can have a time and no length. More without a time follow it.
        if (time.shows == CopyTime.UNKNOWN || packet.duration > 0L) settled += stream.index
        if (time.shows != CopyTime.UNKNOWN) countBack(waiting, packet.pts, packet.duration)
        release(waiting, next)
        next(packet, stream, time)
    }

    /** Hands [next] what still waits, at the end of the input. */
    fun finish(next: (PacketHandle, StreamInfo, CopyTime) -> Unit): Unit = streams.values.forEach { release(it, next) }

    /** Gives the packets that wait their times. One that does not say how long it lasts gets [length], that of the packet with a time. */
    private fun countBack(waiting: Waiting, until: Long, length: Long) {
        var shows = until
        for (packet in waiting.packets.asReversed()) {
            if (packet.duration <= 0L) packet.duration = length
            if (packet.duration <= 0L) return
            shows -= packet.duration
            packet.pts = shows
            packet.dts = shows
        }
    }

    private fun release(waiting: Waiting, next: (PacketHandle, StreamInfo, CopyTime) -> Unit) {
        while (waiting.packets.isNotEmpty()) {
            val packet = waiting.packets.removeFirst()
            try {
                next(packet, waiting.stream, times.of(packet, waiting.stream))
            } finally {
                packet.free()
            }
        }
    }

    override fun close(): Unit = streams.values.forEach { waiting ->
        while (waiting.packets.isNotEmpty()) waiting.packets.removeFirst().free()
    }

    private companion object {
        /** More than the packets of an Ogg page, of which 255 is the most. */
        const val MAX_WAITING = 512
    }
}
