package io.github.yuroyami.kiteffmpeg

import kotlin.math.abs

/**
 * Carries the time on where an input starts its clock again part way: two joined TS files, a
 * programme change in a recording, or an advertising break in HLS (#361). It answers how far to move
 * each packet, so that a stream goes on where it ended.
 *
 * A jump back, or one of more than ten seconds ahead, is a restart. That is the rule of the `ffmpeg`
 * command line. FFmpeg hands the last packets of one stream out after the first ones of another, so
 * packets of the old clock can follow the restart. The command moves its one offset for each of them,
 * and here each stream keeps the old offset until its own clock starts again.
 *
 * A jump ahead to where another stream has got to is no restart. That stream went through the time in
 * between, and this one rested, as the pictures of a screen recorder do while nothing moves. The command
 * takes the pause out, so the pictures behind it come too early beside the sound. When every stream
 * rests, nothing tells a pause from a restart.
 *
 * Only for a format that can do this, and not thread safe.
 */
internal class ContinuousClock {
    /** One stream: the offset it uses, the latest decode time and where the next one is due, all in microseconds. */
    private class Lane(var offset: Long, var latest: Long) {
        var due = 0L

        /** The longest of the latest ways from one decode time to the next. */
        var step = 0L

        /** How long after its decode time the latest picture shows, and how many since then had a time that cannot be. */
        var delay: Long? = null
        var misplaced = 0

        /** Whether a packet at [micros] of the input's clock belongs at about [place] under [offset], and not before the latest one. */
        fun goesOn(micros: Long, offset: Long, place: Long = due): Boolean =
            micros + offset >= latest - MOST_BACK_MICROS && abs(micros + offset - place) <= MOST_APART_MICROS

        fun distance(micros: Long, offset: Long): Long = abs(micros + offset - due)
    }

    private val lanes = HashMap<Int, Lane>()

    /** The offset of the latest clock, for streams that say too little to find their own. */
    private var offset = 0L
    private var latest: Long? = null

    /** How far to move the times of a packet of [stream] that decodes at [dts] and lasts [duration], in the stream's time base. */
    fun shiftFor(stream: StreamInfo, dts: Long, duration: Long): Long {
        val micros = when {
            dts == FrameInfo.NOPTS || !stream.type.isAv || stream.disposition.attachedPicture -> null
            else -> rescaleQ(dts, stream.timeBase, Rational.Microseconds)
        }
        val used = if (micros == null) lanes[stream.index]?.offset ?: offset else place(stream, micros, duration)
        return rescaleQ(used, Rational.Microseconds, stream.timeBase)
    }

    /**
     * Whether the time of showing [pts] of a picture that decodes at [dts] is damaged, so that a decoder does better without it
     * (#361): FFmpeg then takes the time from the decode times around it. With the damaged one, the output would hold the picture
     * in front of it until then, and lose the pictures behind it.
     *
     * H.264 and HEVC let at most 16 pictures show before one that decodes earlier, so a picture waits for no more than
     * [MOST_WAITING] steps, or for that much more than the picture before, because a file can state all of them with one error.
     * When many in a row say the same, it is no damage. The first picture knows of no step, so its steps can be the longest.
     */
    fun misplaces(stream: StreamInfo, pts: Long, dts: Long): Boolean {
        val lane = lanes[stream.index]
        if (lane == null || stream.type != MediaType.Video || pts == FrameInfo.NOPTS || dts == FrameInfo.NOPTS) return false
        val delay = rescaleQ(pts - dts, stream.timeBase, Rational.Microseconds)
        val before = lane.delay
        val most = MOST_APART_MICROS + MOST_WAITING * if (before == null) MOST_APART_MICROS else lane.step
        if (abs(delay) > most && abs(delay - (before ?: 0L)) > most && ++lane.misplaced < MOST_WAITING) return true
        lane.delay = delay
        lane.misplaced = 0
        return false
    }

    private fun place(stream: StreamInfo, micros: Long, duration: Long): Long {
        val lane = lanes[stream.index]
        if (lane == null) {
            val before = latest
            if (before != null && abs(micros + offset - before) > MOST_APART_MICROS) offset = before - micros
            return note(Lane(offset, micros + offset).also { lanes[stream.index] = it }, stream, micros, duration)
        }
        // A stream that rested comes back where the others have got to.
        val now = lanes.values.maxOf { it.latest }
        val fits = listOf(lane.offset, offset).filter { lane.goesOn(micros, it) }.minByOrNull { lane.distance(micros, it) }
        lane.offset = fits ?: offset.takeIf { lane.goesOn(micros, it, now) } ?: restart(lane, micros, now)
        return note(lane, stream, micros, duration)
    }

    /**
     * The offset for [lane], whose clock starts again at [micros]. It goes on where it ended, or, after a rest, where the others have
     * got to by [now]. When another stream started again before it, both are at the same restart, and this one ended later. So the
     * others move on with it, or their second part would come too early beside it.
     */
    private fun restart(lane: Lane, micros: Long, now: Long): Long {
        val next = (if (now - lane.due > MOST_APART_MICROS) now else lane.due) - micros
        val before = offset
        if (abs(lane.offset - before) <= MOST_BACK_MICROS) {
            offset = next
        } else if (next > before) {
            offset = next
            for (other in lanes.values) if (abs(other.offset - before) <= MOST_BACK_MICROS) other.offset = next
        }
        return offset
    }

    private fun note(lane: Lane, stream: StreamInfo, micros: Long, duration: Long): Long {
        lane.step = maxOf(micros + lane.offset - lane.latest, lane.step - lane.step / 8)
        lane.latest = micros + lane.offset
        lane.due = lane.latest + lengthMicros(stream, duration)
        latest = lane.latest
        return lane.offset
    }

    private fun lengthMicros(stream: StreamInfo, duration: Long): Long {
        if (duration > 0L) return rescaleQ(duration, stream.timeBase, Rational.Microseconds)
        val rate = stream.video?.frameRate.knownRate() ?: return 0L
        return 1_000_000L * rate.den / rate.num
    }

    private companion object {
        const val MOST_BACK_MICROS = 100_000L
        const val MOST_APART_MICROS = 10_000_000L
        const val MOST_WAITING = 17
    }
}

/** What [MediaSource.mendClock] asked for, and the clock of the read that is going on. */
internal class ClockMender {
    private var together: Set<Int> = emptySet()

    /** The clock of the read that is going on, or null when it moves nothing. */
    var clock: ContinuousClock? = null
        private set

    /** The streams that a read has to see, also when its caller did not ask for them. */
    val streams: Set<Int> get() = together

    /** Whether a read has to move anything at all. */
    val isOn: Boolean get() = together.isNotEmpty()

    fun choose(streams: Set<Int>) {
        together = streams
        startRead()
    }

    /** A new read, or one behind a seek, begins with the times of the file. */
    fun startRead() {
        clock = if (together.isEmpty()) null else ContinuousClock()
    }

    /** How far to move the times of a packet of [stream], in its time base. A stream that was not chosen follows the others. */
    fun shiftFor(stream: StreamInfo?, dts: Long, duration: Long): Long {
        val running = clock ?: return 0L
        if (stream == null) return 0L
        return running.shiftFor(stream, if (stream.index in together) dts else FrameInfo.NOPTS, duration)
    }
}

/**
 * The decode times of one output stream, made to grow the way its muxer wants (#361). A clip whose
 * sound ends after its picture makes the clock step back a few milliseconds where the next clip
 * starts, and a damaged file can say that a picture shows before it decodes. The muxer refuses both,
 * so both are moved, as the `ffmpeg` command line does, and counted.
 */
internal class GrowingDts(private val step: Int) {
    private var last = FrameInfo.NOPTS

    /** The latest time of showing since the last packet that stated when it decodes. FFmpeg gives those packets a time up to it. */
    private var unstated = FrameInfo.NOPTS

    /** Says that the packets of another clip follow, whose times have to come behind every one so far. */
    fun startClip() {
        last = maxOf(last, unstated)
        unstated = FrameInfo.NOPTS
    }

    /** How many packets had a time that the muxer would have refused. */
    var moved = 0L
        private set

    /** The times for a packet at [pts] and [dts] in the output's time base, handed to [write]. */
    fun place(pts: Long, dts: Long, write: (pts: Long, dts: Long) -> Unit) {
        if (step < 0) return write(pts, dts)
        var shown = pts
        var decoded = dts
        if (dts != FrameInfo.NOPTS && pts != FrameInfo.NOPTS && dts > pts) {
            // The middle one of the two times and the next free one.
            decoded = if (last == FrameInfo.NOPTS) pts else (last + 1).coerceIn(pts, dts)
            shown = decoded
        }
        if (decoded != FrameInfo.NOPTS && last != FrameInfo.NOPTS && decoded < last + step) {
            val next = last + step
            if (shown != FrameInfo.NOPTS && shown >= decoded) shown = maxOf(shown, next)
            decoded = next
        }
        if (shown != pts || decoded != dts) moved++
        if (decoded != FrameInfo.NOPTS) {
            last = decoded
            unstated = FrameInfo.NOPTS
        } else {
            unstated = maxOf(unstated, shown)
        }
        write(shown, decoded)
    }
}
