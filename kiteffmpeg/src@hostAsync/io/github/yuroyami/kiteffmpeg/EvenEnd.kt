package io.github.yuroyami.kiteffmpeg

/**
 * The end of the pictures of a cut copy (#597). A cut takes packets by when they decode, and where pictures reorder the
 * last packet before the end can show long after it, with the pictures between them cut away. So the pictures behind the
 * first missing one are left out. They are those after the last closed place: a place where every picture before it
 * shows before every picture behind it, so no picture that stays needs one that goes.
 *
 * Only the packets since the last closed place are held, which are those of one group of reordered pictures. Nothing of
 * them shows before the next packet decodes, which is how a place is known to be closed.
 *
 * The first packet stays when it shows before the end, so it is written at once. The output starts where the first of its
 * streams shows, and it waits for the pictures only while a second of sound goes by, which is less than a group of a film with
 * few pictures. When none shows before the end, the cut has no picture: x264 gives the first ones behind a hole the decode
 * times of the last ones before it, so those can come before the end.
 *
 * Where pictures stay for seconds, a group is long too. The pictures then stay when leaving them out would lose more
 * than [MAX_LOST_MICROS] and as much as the hole that they leave.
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
    private var shownUntil = Long.MIN_VALUE
    private var undated = 0
    private var isOver = false

    /**
     * Whether [packet] has to be held although it shows after the end: Matroska does not say when the first pictures after a
     * seek decode, and the ones that show before them come behind.
     */
    fun holds(packet: PacketHandle): Boolean = !isOver && packet.dts == FrameInfo.NOPTS && undated < MAX_UNDATED

    fun accept(packet: PacketHandle, time: CopyTime) {
        // Behind a picture past the end come only those that show before it and need it.
        if (isOver) return
        val isDated = packet.dts != FrameInfo.NOPTS
        if (!isDated) undated += 1
        held.addLast(Held(packet.reference(), time))
        if (time.shows == CopyTime.UNKNOWN || held.size > MAX_HELD || (shownUntil == Long.MIN_VALUE && time.shows < endMicros)) {
            writeFirst(held.size)
        } else if (isDated) {
            writeFirst(closedPlace(time.decodes) ?: 0)
        }
    }

    /** Writes what stays, once nothing of the stream comes before the end any more. */
    fun finish() {
        if (isOver) return
        isOver = true
        if (shownUntil != Long.MIN_VALUE || held.any { it.time.shows < endMicros }) writeFirst(if (held.any { it.time.shows >= endMicros }) staying() else held.size)
        close()
    }

    private fun staying(): Int {
        val closed = closedPlace(endMicros - 1)
        // Something has to stay, and with no such place the pictures are reordered in a way that nothing here understands.
        if (closed == null || (closed == 0 && shownUntil == Long.MIN_VALUE)) return held.size
        // The picture before them stays on the screen until the end.
        if (held.drop(closed).none { it.time.shows < endMicros }) return closed
        val shown = (listOf(shownUntil) + held.map { it.time.shows }).filter { it != Long.MIN_VALUE }.sorted()
        val until = maxOf(shownUntil, held.take(closed).maxOfOrNull { it.time.shows } ?: Long.MIN_VALUE)
        val lost = endMicros - until
        val hole = shown.zipWithNext { one, next -> next - one }.maxOrNull() ?: 0L
        return if (lost > MAX_LOST_MICROS && lost >= hole) held.size else closed
    }

    /** How many of the held packets come before the last closed place, when nothing shows by [bound] any more, or null. */
    private fun closedPlace(bound: Long): Int? {
        // How early the pictures from each place on show.
        val from = LongArray(held.size + 1) { Long.MAX_VALUE }
        for (at in held.indices.reversed()) from[at] = minOf(from[at + 1], held[at].time.shows)
        var until = shownUntil
        var last = if (until <= bound && until < from[0]) 0 else null
        for (at in held.indices) {
            until = maxOf(until, held[at].time.shows)
            if (until > bound) break
            if (until < from[at + 1]) last = at + 1
        }
        return last
    }

    private fun writeFirst(count: Int) {
        repeat(count) {
            val next = held.removeFirst()
            shownUntil = maxOf(shownUntil, next.time.shows)
            try {
                write(next.packet, stream, next.time)
            } finally {
                next.packet.free()
            }
        }
    }

    override fun close() {
        while (held.isNotEmpty()) held.removeFirst().packet.free()
    }

    private companion object {
        /** What the end of a cut may lose for a copy without a hole. */
        const val MAX_LOST_MICROS = 1_000_000L

        /** FFmpeg reorders 16 pictures at most, so a longer group states wrong times. */
        const val MAX_HELD = 256
        const val MAX_UNDATED = 16
    }
}
