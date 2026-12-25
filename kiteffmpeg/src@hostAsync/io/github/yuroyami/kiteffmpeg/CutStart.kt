package io.github.yuroyami.kiteffmpeg

/**
 * Whether the read of a cut met anything that lies inside it (#592). A header can say more than the file
 * has, or nothing of its length, so only the end of the read tells that a cut starts after the content.
 */
internal class CutReach private constructor(
    private val startMicros: Long,
    private val inputName: String,
    private var contentEnd: Long?,
    isReached: Boolean,
) {

    /** True once something of the input shows at or after the start of the cut. */
    var isReached = isReached
        private set

    /** Notes that [stream] shows something from [shows] for [lasts], in microseconds from the start of the content. */
    fun note(stream: StreamInfo, shows: Long, lasts: Long) {
        // A cover picture belongs to the whole content, so it says nothing of its length.
        if (isReached || shows == CopyTime.UNKNOWN || stream.disposition.attachedPicture) return
        val interval = stream.video?.frameRate?.takeIf { it.num > 0 && it.den > 0 }?.let { it.den * 1_000_000L / it.num } ?: 0L
        val end = shows + maxOf(lasts, interval, 0L)
        if (end > (contentEnd ?: Long.MIN_VALUE)) contentEnd = end
        if (end > startMicros || shows >= startMicros) isReached = true
    }

    /** Fails when the input ended before the start of the cut. For the end of the read, before the output is opened. */
    fun requireReached() {
        val end = contentEnd
        if (isReached || end == null) return
        throw FFmpegException(
            FFmpegError.InvalidArgument(0, "The cut starts at ${seconds(startMicros)} s, but the content of $inputName ends at ${seconds(end)} s"),
        )
    }

    private fun seconds(micros: Long): String {
        val millis = maxOf(micros, 0L) / 1000
        return "${millis / 1000}.${(millis % 1000).toString().padStart(3, '0')}"
    }

    internal companion object {
        /**
         * For the cut of [source] at [startMicros], of which [streams] are read. Without sound or pictures
         * among them, only the length of the file counts, because no line of a subtitle has to follow the
         * start of a cut.
         */
        fun of(source: MediaSource, streams: List<StreamInfo>, startMicros: Long, inputName: String): CutReach {
            val isTimed = CutEnd.waitingFor(streams).isNotEmpty()
            val length = source.durationMicros?.takeIf { !isTimed && it <= startMicros }
            return CutReach(startMicros, inputName, length, isReached = startMicros <= 0L || (!isTimed && length == null))
        }
    }
}

/**
 * Holds the packets of a cut that a seek landed on until one of them shows inside the cut (#592). A copy
 * starts at the keyframe before the cut, and writing that opens the output. Without this, a cut past the
 * end replaced the file at the output with the last pictures of the input.
 *
 * [write] gets each packet with its time, valid only during the call.
 */
internal class HeldUntilReached(
    private val reach: CutReach,
    private val write: (PacketHandle, StreamInfo, CopyTime) -> Unit,
) : AutoCloseable {
    private class Held(val packet: PacketHandle, val stream: StreamInfo, val time: CopyTime)

    private val held = ArrayDeque<Held>()
    private var isOpen = reach.isReached

    fun accept(packet: PacketHandle, stream: StreamInfo, time: CopyTime) {
        if (!isOpen && !reach.isReached && held.size < MAX_HELD) {
            held.addLast(Held(packet.reference(), stream, time))
            return
        }
        open()
        write(packet, stream, time)
    }

    /** Writes what is held, for the end of the input. */
    fun open() {
        isOpen = true
        while (held.isNotEmpty()) {
            val next = held.removeFirst()
            try {
                write(next.packet, next.stream, next.time)
            } finally {
                next.packet.free()
            }
        }
    }

    override fun close() {
        while (held.isNotEmpty()) held.removeFirst().packet.free()
    }

    private companion object {
        /** A keyframe that lies further back than this many packets is not waited out. */
        const val MAX_HELD = 16_384
    }
}
