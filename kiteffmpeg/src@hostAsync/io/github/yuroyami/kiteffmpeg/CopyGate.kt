package io.github.yuroyami.kiteffmpeg

/**
 * What a run asks a copied packet before it writes it: when it decodes and when it shows, from the
 * start of the content. A video stream that states no times gets its decode times counted, and shows
 * a picture when it decodes, as far as a cut can tell (#362). A cover has no time, also when FFmpeg states one after a seek.
 */
internal class CopyTimes(private val source: MediaSource) {
    private val counted = HashMap<Int, UntimedClock>()

    fun of(packet: PacketHandle, stream: StreamInfo): CopyTime {
        if (stream.isCover) return CopyTime(CopyTime.UNKNOWN, CopyTime.UNKNOWN)
        val pts = packet.pts
        var dts = packet.dts
        if (pts == FrameInfo.NOPTS && dts == FrameInfo.NOPTS && stream.type == MediaType.Video && !stream.disposition.attachedPicture) {
            val clock = counted.getOrPut(stream.index) { source.pictureClock(stream) }
            dts = clock.nextPicture(FrameInfo.NOPTS, 0L)
            return micros(dts, stream).let { CopyTime(decodes = it, shows = it) }
        }
        val shows = micros(pts, stream)
        return CopyTime(decodes = if (dts != FrameInfo.NOPTS) micros(dts, stream) else shows, shows = shows)
    }

    private fun micros(time: Long, stream: StreamInfo): Long =
        if (time == FrameInfo.NOPTS) CopyTime.UNKNOWN else source.toRelativeMicros(time, stream.timeBase)
}

/** The times of one copied packet in microseconds from the start of the content, or [UNKNOWN]. */
internal class CopyTime(val decodes: Long, val shows: Long) {
    companion object {
        const val UNKNOWN: Long = Long.MIN_VALUE
    }
}

/** Whether this is a cover, which belongs to the whole content. The pictures of chapters are none, because each has its own time. */
internal val StreamInfo.isCover: Boolean get() = disposition.attachedPicture && !disposition.timedThumbnails

/** The clock of a video [stream] of this source that states no times, from the start of the content. */
internal fun MediaSource.pictureClock(stream: StreamInfo): UntimedClock =
    UntimedClock(stream.timeBase, stream.video?.frameRate) { rescaleQ(startTimeMicros, Rational.Microseconds, stream.timeBase) }

/**
 * The start of a copy that is cut from a stream that cannot seek by time (#362). The read starts at
 * the first byte, and nothing before the cut is written, except from the last keyframe of [leading] at
 * or before it, which is where a seek would have landed. So the packets since the latest keyframe are
 * held until the cut comes, and the covers from the start. Without a [leading] stream the copy starts at the cut.
 *
 * The first of [pictures] leads. A file can declare a track of pictures and give it none, so once [StartLimit] is
 * reached without it, another one that came leads, or none, until the first one does come.
 *
 * [write] gets each packet with its time, valid only during the call.
 */
internal class CopyFromFirstByte(
    private val pictures: List<Int>,
    private val startMicros: Long,
    private val write: (PacketHandle, StreamInfo, CopyTime) -> Unit,
) : AutoCloseable {
    private class Held(val packet: PacketHandle, val stream: StreamInfo, val time: CopyTime)

    private val held = ArrayDeque<Held>()
    private var started = false

    /** Null when the first of [pictures] came, or is not waited for any more. */
    private var limit: StartLimit? = StartLimit()

    /** The stream whose keyframe the copy starts at, or null when it starts at the cut. */
    var leading: Int? = pictures.firstOrNull()
        private set

    fun accept(packet: PacketHandle, stream: StreamInfo, time: CopyTime) {
        if (stream.index == pictures.firstOrNull()) {
            leading = stream.index
            limit = null
        }
        if (!started && time.decodes != CopyTime.UNKNOWN && (leading == null || stream.index == leading) && time.decodes > startMicros) {
            started = true
            flush()
        }
        when {
            started -> write(packet, stream, time)
            leading == null && time.decodes != CopyTime.UNKNOWN && time.decodes < startMicros -> Unit
            else -> {
                val next = Held(packet.reference(), stream, time)
                // A keyframe that shows after the cut does not hold its first picture.
                if (stream.index == leading && packet.isKeyframe && time.shows <= startMicros) startAgain(next) else held.addLast(next)
                limit?.note(packet, time)
                if (limit?.isReached == true) giveUp()
            }
        }
    }

    /**
     * Notes that a decoded stream beside the pictures has come to [micros]. Far enough behind the start of the cut no keyframe from
     * before it follows any more, and the next picture can come an hour later or never, as in a song with a still picture. So what is
     * held goes out then.
     */
    fun pass(micros: Long) {
        if (started || micros - startMicros < MOST_BEHIND_MICROS || held.none { it.stream.index == leading }) return
        started = true
        flush()
    }

    /** Waits no longer for the first of [pictures], and takes what is held in again. */
    private fun giveUp() {
        limit = null
        leading = pictures.firstOrNull { picture -> held.any { it.stream.index == picture } }
        val again = ArrayDeque(held)
        held.clear()
        try {
            again.forEach { accept(it.packet, it.stream, it.time) }
        } finally {
            again.forEach { it.packet.free() }
        }
    }

    /**
     * Drops what is held before [keyframe], but not the sound of its time, which can come far before it in a file. That goes behind
     * it, because the output starts at zero where the first of its packets show. Texts go, because those of a track of chapters
     * stand before the whole film.
     */
    private fun startAgain(keyframe: Held) {
        val from = if (keyframe.time.shows != CopyTime.UNKNOWN) keyframe.time.shows else keyframe.time.decodes
        held.removeAll {
            val isItsSound = it.stream.type == MediaType.Audio && from != CopyTime.UNKNOWN && it.time.shows >= from
            val stays = it.stream.isCover || isItsSound
            if (!stays) it.packet.free()
            !stays
        }
        held.add(held.takeWhile { it.stream.isCover }.size, keyframe)
    }

    /** Writes what is held. The run calls it once more at the end of the input, for a cut after the last keyframe. */
    fun flush() {
        if (limit != null) giveUp()
        while (held.isNotEmpty()) {
            val next = held.removeFirst()
            try {
                write(next.packet, next.stream, next.time)
            } finally {
                next.packet.free()
            }
        }
    }

    /** Frees what is held. */
    override fun close() {
        while (held.isNotEmpty()) held.removeFirst().packet.free()
    }

    private companion object {
        /**
         * As a rule pictures lie less than this behind their sound in a file: FFmpeg's muxers write the sound at most 10 seconds
         * ahead, and an encoder holds a few pictures back.
         */
        const val MOST_BEHIND_MICROS = 30_000_000L
    }
}
