package io.github.yuroyami.kiteffmpeg

/**
 * The sound and the texts at the start of a copy that a seek put at a keyframe. MPEG-TS and MPEG-PS keep sound of up to two
 * seconds before a picture beside it in the file, so that sound comes after the seek too. Copied, it would play
 * over nothing, or over the frozen last picture of the clip before it (#597). So sound that ends before the first
 * picture shows is left out, and sound that comes before that picture waits for it. Texts and data wait for it too, because
 * a text that is on the screen by then moves to that picture: see [startsAt].
 *
 * @param picture the index of the stream of moving pictures, or null when nothing has to wait.
 * @param earlier the texts from before the place where the read starts. Those that are still on the screen come behind the first picture.
 * @param write gets each packet that stays, valid only during the call.
 */
internal class LeadIn(
    private val picture: Int?,
    private val startMicros: Long,
    private val earlier: List<EarlierText> = emptyList(),
    private val write: (PacketHandle, StreamInfo, CopyTime) -> Unit,
) : AutoCloseable {
    private class Held(val packet: PacketHandle, val stream: StreamInfo, val time: CopyTime)

    private val held = ArrayDeque<Held>()
    private val limit = StartLimit()
    private var hasGivenEarlier = false

    /** The earlier texts that were looked at, and went out when they still show. The read can come to the last ones of them again. */
    private val judged = HashSet<TextKey>()

    /** From when on sound is kept, or null while the first picture has not come. */
    private var keepsFrom: Long? = if (picture == null || startMicros <= 0) CopyTime.UNKNOWN else null

    fun accept(packet: PacketHandle, stream: StreamInfo, time: CopyTime) {
        if (picture == null) giveEarlier(startMicros)
        if (stream.type == MediaType.Subtitle && judged.isNotEmpty() && judged.remove(TextKey(packet, stream))) return
        if (keepsFrom == null) {
            val waits = stream.type != MediaType.Video
            if (waits && !limit.isReached) {
                // A text can be on the screen for minutes by then, so its time says nothing about how much was read.
                limit.note(packet, if (stream.type == MediaType.Audio) time else CopyTime(CopyTime.UNKNOWN, CopyTime.UNKNOWN))
                held.addLast(Held(packet.reference(), stream, time))
                return
            }
            if (stream.index == picture) {
                // The picture goes first, because the output starts where the first of its streams shows, and waits only a second for the others.
                keepsFrom = leadInEnd(time, startMicros)
                pass(packet, stream, time)
                // The output leaves pictures without a keyframe out, and does not start here then.
                if (packet.isKeyframe) giveEarlier(leadInEnd(time, startMicros))
                return release()
            }
            if (waits) finish()
        }
        pass(packet, stream, time)
    }

    /** Lets everything through that still waits, when no picture came or the first one lies behind the end. */
    fun finish() {
        if (picture == null) giveEarlier(startMicros)
        if (keepsFrom == null) keepsFrom = CopyTime.UNKNOWN
        release()
    }

    /** Hands over the earlier texts that are on the screen at [from], but for those that wait here already. */
    private fun giveEarlier(from: Long) {
        if (hasGivenEarlier) return
        hasGivenEarlier = true
        // A page that comes at that very moment ends the one before it.
        fun isBy(time: CopyTime) = time.shows != CopyTime.UNKNOWN && time.shows <= from + ROUNDING_MICROS
        for ((index, texts) in earlier.filter { isBy(it.time) }.groupBy { it.stream.index }) {
            val waiting = held.filter { it.stream.index == index && isBy(it.time) }.map { EarlierText(it.packet, it.stream, it.time) }
            val known = waiting.mapTo(HashSet()) { TextKey(it.packet, it.stream) }
            val missing = texts.filter { TextKey(it.packet, it.stream) !in known }
            missing.filter { it.time.shows < from }.mapTo(judged) { TextKey(it.packet, it.stream) }
            (missing + waiting).shownAt(from).filter { it.time.shows < from && it in missing }.forEach { pass(it.packet, it.stream, it.time) }
        }
    }

    private fun release() {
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
        val from = keepsFrom ?: CopyTime.UNKNOWN
        val stays = stream.type == MediaType.Subtitle || (stream.type == MediaType.Data && packet.duration <= 0L)
        if (!stays || time.shows == CopyTime.UNKNOWN || time.shows >= from) {
            if (!endsBefore(from, packet, stream, time)) write(packet, stream, time)
        } else if (packet.startsAt(from, time.shows, stream)) {
            write(packet, stream, CopyTime(from, from))
        }
    }

    override fun close() {
        while (held.isNotEmpty()) held.removeFirst().packet.free()
        earlier.forEach { it.packet.free() }
    }

    private companion object {
        const val ROUNDING_MICROS = 1_000L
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
        time.shows + packet.lastsMicros(stream) <= from

/**
 * Moves the text in this packet, which came on the screen at [shows], to the start of a cut at [from]. Answers false for one that is
 * over by then. One that says how long it stays keeps its rest. Those of television and of a Blu-ray stay until the next one, as the
 * title of a song in the data of a live stream does, so all of them move, and a player shows the last one. With their own times the
 * whole output would start that much earlier, with nothing on the screen.
 */
internal fun PacketHandle.startsAt(from: Long, shows: Long, stream: StreamInfo): Boolean {
    val later = from - shows
    val stays = if (duration > 0L) rescaleQ(duration, stream.timeBase, Rational.Microseconds) else if (stream.codec.name == "dvd_subtitle") dvdTextStays(bytes()) else 0L
    if (stays in 1L..later) return false
    val nearest = rescaleQ(later, Rational.Microseconds, stream.timeBase)
    // Not a moment too early, because that would move everything else.
    pts += if (rescaleQ(nearest, stream.timeBase, Rational.Microseconds) < later) nearest + 1 else nearest
    dts = pts
    if (stays > 0L) duration = rescaleQ(stays - later, Rational.Microseconds, stream.timeBase)
    return true
}

/** Whether this text of [stream] says when it goes. */
internal fun PacketHandle.statesItsEnd(stream: StreamInfo): Boolean = duration > 0L || (stream.codec.name == "dvd_subtitle" && dvdTextStays(bytes()) > 0L)

/** How long the picture of a DVD subtitle [packet] stays, in microseconds, or 0 when it does not say. Its control sequences have a time each. */
private fun dvdTextStays(packet: ByteArray): Long {
    fun word(at: Int): Int = if (at + 1 < packet.size) (packet[at].toInt() and 0xFF shl 8) or (packet[at + 1].toInt() and 0xFF) else -1
    var sequence = word(2)
    while (sequence >= 0) {
        var at = sequence + 4
        while (at < packet.size) {
            at += when (packet[at].toInt()) {
                0, 1 -> 1
                2 -> return word(sequence) * 1024L * 100L / 9L
                3, 4 -> 3
                5 -> 7
                6 -> 5
                7 -> 1 + word(at + 1).coerceAtLeast(0)
                else -> packet.size
            }
        }
        // The last one names itself as the next.
        sequence = word(sequence + 2).takeIf { it > sequence } ?: return 0L
    }
    return 0L
}
