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
 * the first byte, and nothing before the cut is written, except from the last keyframe of [video] at
 * or before it, which is where a seek would have landed. So the packets since the latest keyframe are
 * held until the cut comes, and the covers from the start. Without a [video] stream the copy starts at the cut.
 *
 * [write] gets each packet with its time, valid only during the call.
 */
internal class CopyFromFirstByte(
    private val video: Int?,
    private val startMicros: Long,
    private val write: (PacketHandle, StreamInfo, CopyTime) -> Unit,
) : AutoCloseable {
    private class Held(val packet: PacketHandle, val stream: StreamInfo, val time: CopyTime)

    private val held = ArrayDeque<Held>()
    private var started = false

    fun accept(packet: PacketHandle, stream: StreamInfo, time: CopyTime) {
        if (!started && time.decodes != CopyTime.UNKNOWN && (video == null || stream.index == video) && time.decodes > startMicros) {
            started = true
            flush()
        }
        when {
            started -> write(packet, stream, time)
            video == null && time.decodes != CopyTime.UNKNOWN && time.decodes < startMicros -> Unit
            else -> {
                // A keyframe that shows after the cut does not hold its first picture.
                if (stream.index == video && packet.isKeyframe && time.shows <= startMicros) dropHeld()
                held.addLast(Held(packet.reference(), stream, time))
            }
        }
    }

    private fun dropHeld() {
        held.removeAll {
            if (!it.stream.isCover) it.packet.free()
            !it.stream.isCover
        }
    }

    /** Writes what is held. The run calls it once more at the end of the input, for a cut after the last keyframe. */
    fun flush() {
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
}
