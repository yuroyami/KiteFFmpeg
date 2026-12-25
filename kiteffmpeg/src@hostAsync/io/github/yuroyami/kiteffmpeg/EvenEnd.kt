package io.github.yuroyami.kiteffmpeg

/**
 * The end of the pictures of a cut copy (#597). A cut takes packets by when they decode, and where pictures reorder the
 * last packet before the end can show long after it, with the pictures between them cut away. So the last packets are
 * held until the end is there, and those after the last place where no picture is missing are left out: every picture
 * before that place shows before the end and before every picture behind it, so no picture that stays needs one that goes.
 *
 * [write] gets each packet that stays, valid only during the call.
 */
internal class EvenEnd(
    private val stream: StreamInfo,
    private val endMicros: Long,
    private val write: (PacketHandle, StreamInfo, CopyTime) -> Unit,
) : AutoCloseable {
    private class Held(val packet: PacketHandle, val time: CopyTime)

    private val held = ArrayDeque<Held>()
    private var reorders = false
    private var shownUntil = Long.MIN_VALUE
    private val holdsFrom: Long

    init {
        val picture = stream.video?.frameRate?.takeIf { it.num > 0 && it.den > 0 }?.let { it.den * 1_000_000L / it.num } ?: 0L
        // Longer than a group of reordered pictures, of which FFmpeg takes at most 16.
        val window = maxOf(MIN_WINDOW_MICROS, picture * 2 * MAX_REORDER)
        holdsFrom = if (endMicros == Long.MAX_VALUE) Long.MAX_VALUE else endMicros - window
    }

    fun accept(packet: PacketHandle, time: CopyTime) {
        if (time.shows != CopyTime.UNKNOWN && time.shows > time.decodes) reorders = true
        if (reorders && time.decodes != CopyTime.UNKNOWN && time.shows != CopyTime.UNKNOWN && (held.isNotEmpty() || time.decodes >= holdsFrom)) {
            held.addLast(Held(packet.reference(), time))
        } else {
            shownUntil = maxOf(shownUntil, time.shows)
            write(packet, stream, time)
        }
    }

    /** Writes what stays, once nothing of the stream comes before the end any more. */
    fun finish() {
        var stays = held.size
        if (held.any { it.time.shows >= endMicros }) {
            // How early the pictures from each place on show.
            val from = LongArray(held.size + 1) { endMicros }
            for (at in held.indices.reversed()) from[at] = minOf(from[at + 1], held[at].time.shows)
            var until = shownUntil
            var last = if (until < from[0]) 0 else -1
            for (at in held.indices) {
                until = maxOf(until, held[at].time.shows)
                if (until < from[at + 1]) last = at + 1
            }
            // With no such place the pictures are reordered in a way that nothing here understands.
            if (last >= 0 && (last > 0 || shownUntil != Long.MIN_VALUE)) stays = last
        }
        while (held.isNotEmpty()) {
            val next = held.removeFirst()
            try {
                if (stays-- > 0) write(next.packet, stream, next.time)
            } finally {
                next.packet.free()
            }
        }
    }

    override fun close() {
        while (held.isNotEmpty()) held.removeFirst().packet.free()
    }

    private companion object {
        const val MIN_WINDOW_MICROS = 1_000_000L
        const val MAX_REORDER = 16
    }
}
