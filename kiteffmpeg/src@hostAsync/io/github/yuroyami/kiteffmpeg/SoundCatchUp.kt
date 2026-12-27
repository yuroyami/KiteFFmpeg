package io.github.yuroyami.kiteffmpeg

/**
 * Leaves out the sound that comes too late beside the pictures, for an input whose clock FFmpeg corrects while it plays.
 *
 * FFmpeg starts each stream of an RTSP camera at zero, and learns from the first report of the camera when they really began. The
 * sound can begin with the connection and the pictures with the next keyframe. The times of the sound then go back at the report, by
 * up to the distance of two keyframes. An encoder puts a block behind the one before, whatever its time says, so all of the sound
 * from there on would come too late by as much.
 *
 * @param blockMicros how long a block of the encoder is, or 0 when it takes frames of any length. A block that overlaps the one
 *   before by less than that keeps its own time.
 */
internal class SoundCatchUp(private val blockMicros: Long) {
    /** Where the sound that went on ends, on the clock of the input and in microseconds, or null before the first frame. */
    private var end: Long? = null

    /** From how late on sound is left out. */
    private var least = ResampleTimeline.GAP_MICROS

    /** [frame], or the part of it that still has a place, or null when nothing of it has. Takes [frame] when it answers something else. */
    fun place(frame: Frame): Frame? {
        val info = frame.info
        if (!info.hasPts || info.sampleRate <= 0) return frame
        val start = rescaleQ(info.pts, info.timeBase, Rational.Microseconds)
        val length = info.sampleCount * 1_000_000L / info.sampleRate
        val from = end ?: start
        val late = from - start
        // A clock that goes back by more starts again, and its sound goes on behind the one before.
        if (late in least..MOST_LATE_MICROS) {
            var kept: Frame? = null
            closingOnFailure(frame) { kept = TrimWindow(late, Long.MAX_VALUE, start).keptAudio(frame) }
            if (kept !== frame) frame.close()
            // What is late is left out to its end.
            least = 1L
            if (kept != null) end = start + length
            return kept
        }
        if (least == 1L) least = JITTER_MICROS
        val staysLate = late in (if (blockMicros > 0L) blockMicros else length)..MOST_LATE_MICROS
        end = (if (staysLate) from else start) + length
        return frame
    }

    private companion object {
        const val MOST_LATE_MICROS = 10_000_000L

        /** Every report corrects the clock again, by as much as the sender jitters. Each of those would cost some sound. */
        const val JITTER_MICROS = 250_000L
    }
}

/** Whether this comes in packets of RTP, whose clock FFmpeg corrects at the reports of the sender. */
internal val MediaSource.correctsItsClock: Boolean get() = formatName in setOf(RTSP, "sdp", "rtp", "sap")
