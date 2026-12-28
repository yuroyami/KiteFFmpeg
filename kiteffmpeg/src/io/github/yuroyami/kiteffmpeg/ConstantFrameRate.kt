package io.github.yuroyami.kiteffmpeg

/**
 * Turns video frames with any timing into frames at one constant rate, the way FFmpeg's `fps`
 * filter does. Each output tick shows the latest input frame that starts at or before it, so a
 * faster input loses frames, a slower one repeats them, and the duration stays the same.
 *
 * Tick `k` starts at `k / rate` seconds on the input's own timeline: a timestamp becomes a tick by
 * rounding `timestamp * rate` to the nearest whole number. The first frame with a timestamp sets
 * the first tick, and a frame without one before it is dropped. At the end, the last frame
 * repeats until the tick where it ends, or until the end of a cut that comes first ([RateEnd]).
 *
 * Where the last frame ends depends on [durationsHold]. A frame straight from a decoder ends where
 * its duration says, as in FFmpeg, unless that duration is one unit of its time base and the gap
 * before it is more than twice as long. That is the duration FFmpeg's demuxers and muxers make up
 * for a stream that states none, and what a stream written at a fine constant rate to place
 * frames at uneven times says, so FFmpeg's command line takes the gap instead
 * (`video_duration_estimate` in `fftools/ffmpeg_dec.c`), and so does this. After a filter the
 * duration can be stale, because `setpts` moves timestamps and leaves durations as they were, so
 * a filtered frame is taken to last as long as the gap before it. Either way, a frame with
 * neither lasts one tick.
 *
 * With [startsAtMicros], a time on the input's timeline, tick 0 starts there and not at the time zero
 * of the input. A cut needs that: with one picture every 5 s, a cut that begins at 1 s would otherwise
 * have no tick before 5 s (#587). The ticks of the input's own rate then lie a constant distance beside
 * its frames. That distance is taken once, from the first two frames, so that times which a container
 * rounded cannot fall now on this side of the middle of a tick and now on the other.
 *
 * The caller keeps every frame it pushes. This class holds its own copy of the latest one, and
 * hands that copy to `emit` once for every tick it fills; `emit` must not close it.
 *
 * The input's timing decides how many ticks one push or [finish] fills: two frames a day apart fill a
 * day of ticks. `emit` is where the caller checks for cancellation. A frame that comes more than
 * [MOST_REPEATS] ticks later has a damaged time, and so has one that comes more than an hour later and
 * behind the end that [statedEnd] gives. Both are refused, because the frame before them would fill the
 * output, and the frames behind them would be lost.
 */
internal class ConstantFrameRate(
    rate: Rational,
    private val durationsHold: Boolean,
    private val startsAtMicros: Long? = null,
    /** The unit in which the input says where the picture at [startsAtMicros] is, so it can be early by one. */
    private val inputUnit: Rational? = null,
    /** Where the input says that it ends, on its own timeline in microseconds, or null when it does not say. */
    private val statedEnd: () -> Long? = { null },
) : AutoCloseable {
    init {
        require(rate.num > 0) { "the output frame rate must be positive, not $rate" }
    }

    /** The time base that ticks are counted in: one output frame interval. */
    val tickBase: Rational = rate.inverse

    private var held: Frame? = null
    private var heldTick = 0L
    private var heldEnd = 0L
    private var started = false
    private var nextTick = 0L
    private var emitted = false
    private var droppedAny = false

    /** True when frames came and none of them said when it shows, so the output has no picture (#362). */
    val placedNone: Boolean get() = droppedAny && !started

    /** With [startsAtMicros], a frame whose tick is known, from which the others are counted. */
    private var anchor: Anchor? = null
    private var anchors = 0

    /** How many ticks the first picture can be early, by the rounding of its input. */
    private val earliest: Long = maxOf(1L, inputUnit?.let { rescaleQ(1, it, tickBase) } ?: 1L)

    private class Anchor(val pts: Long, val timeBase: Rational, val tick: Long)

    /** The tick of [pts], or the no-timestamp value where FFmpeg cannot represent it. */
    private fun tickOf(pts: Long, timeBase: Rational): Long {
        val zero = startsAtMicros ?: return rescaleQ(pts, timeBase, tickBase)
        anchor?.takeIf { it.timeBase == timeBase }?.let { return it.tick + rescaleQ(pts - it.pts, timeBase, tickBase) }
        val tick = tickAfter(zero, pts, timeBase, tickBase)
        // The picture on screen at the start of a cut began before it, and has the first tick. A filter can move
        // pictures further than that, and they keep the place that it gave them, as the sound does.
        val isEarly = tick < 0L && tick != FrameInfo.NOPTS
        return if (isEarly && (durationsHold || (anchors == 0 && -tick <= earliest))) 0L else tick
    }

    /**
     * Counts the frames after this one from it. The second frame decides again, because the first one of
     * a cut can be a picture from before it that was moved to its start.
     */
    private fun anchorAt(info: FrameInfo): Long {
        if (startsAtMicros != null && anchors < 2) anchor = null
        val tick = tickOf(info.pts, info.timeBase)
        if (startsAtMicros != null && anchors < 2) {
            anchors += 1
            anchor = Anchor(info.pts, info.timeBase, tick)
        }
        return tick
    }

    private var previousPts = FrameInfo.NOPTS
    private var previousTimeBase: Rational? = null

    /** Takes the next input [frame], and emits every tick that the frame closes. */
    fun push(frame: Frame, emit: (Frame, Long) -> Unit) {
        val info = frame.info
        // FFmpeg answers a rescale it cannot represent with the no-timestamp value.
        val tick = if (info.hasPts) anchorAt(info) else FrameInfo.NOPTS
        if (tick == FrameInfo.NOPTS) {
            // Nothing can place it. It takes the held frame's place and keeps its end.
            if (held != null) hold(frame, heldEnd) else droppedAny = true
            return
        }
        if (!started) {
            nextTick = tick
            started = true
        }
        fill(tick, emit)
        hold(frame, endTick(info, tick))
        heldTick = tick
        previousPts = info.pts
        previousTimeBase = info.timeBase
    }

    /** Emits every tick that ends by [micros] on the input's timeline, for a frame that stays until another comes. */
    fun fillUntil(micros: Long, emit: (Frame, Long) -> Unit): Unit = fill(tickOf(micros, Rational.Microseconds), emit)

    /** Emits the held frame for every tick before [until]. */
    private fun fill(until: Long, emit: (Frame, Long) -> Unit) {
        val current = held ?: return
        if (isTooFar(until)) throw tooFarAhead(rescaleQ(until - nextTick, tickBase, Rational.Microseconds))
        while (nextTick < until) {
            emitted = true
            emit(current, nextTick++)
        }
    }

    private fun isTooFar(until: Long): Boolean {
        if (until <= nextTick) return false
        val ticks = until - nextTick
        // A difference that a Long cannot hold wraps below zero.
        if (ticks !in 0..MOST_REPEATS) return true
        if (rescaleQ(ticks, tickBase, Rational.Microseconds) <= HOUR_MICROS) return false
        val end = statedEnd() ?: return false
        return rescaleQ(until, tickBase, Rational.Microseconds) + (startsAtMicros ?: 0L) > end
    }

    /** Ends the input: the held frame repeats up to the tick where it ends, or to [cut] when one is given. */
    fun finish(cut: RateEnd? = null, emit: (Frame, Long) -> Unit) {
        val current = held ?: return
        if (cut != null) heldEnd = endTick(cut)
        // One picture at least: a cover can say that it lasts one unit of a fine time base (#362).
        if (!emitted && heldEnd <= nextTick) heldEnd = nextTick + 1
        while (nextTick < heldEnd) emit(current, nextTick++)
        close()
    }

    /** Releases the held frame without emitting it. */
    override fun close() {
        held?.close()
        held = null
    }

    private fun hold(frame: Frame, end: Long) {
        val copy = frame.copy()
        held?.close()
        held = copy
        heldEnd = end
    }

    /** The tick after the last one that the held frame fills before the end of [cut]. */
    private fun endTick(cut: RateEnd): Long {
        val next = cut.next
        val shown = when {
            next != null && next.hasPts -> tickOf(next.pts, next.timeBase)
            cut.lasts -> Long.MAX_VALUE
            else -> heldEnd
        }
        val end = atOrAfter(cut.micros - (startsAtMicros ?: 0L), tickBase)
        // A frame from inside the cut that rounds onto the end keeps the tick it has without a cut, except
        // where the ticks lie on the cut's own start: there the end is a place that no picture may pass.
        return minOf(shown, if (startsAtMicros == null) maxOf(end, heldTick + 1) else end)
    }

    private fun endTick(info: FrameInfo, tick: Long): Long {
        // A gap too wide for a Long wraps below zero, and then counts as no gap.
        val gap = if (previousTimeBase == info.timeBase && info.pts > previousPts) info.pts - previousPts else 0L
        val madeUp = info.duration == 1L && gap > 2L
        val length = when {
            durationsHold && info.duration > 0L && !madeUp -> info.duration
            gap > 0L -> gap
            else -> info.duration
        }
        val end = if (length > 0L && info.pts <= Long.MAX_VALUE - length) {
            tickOf(info.pts + length, info.timeBase)
        } else {
            FrameInfo.NOPTS
        }
        // A frame whose end cannot be represented, or is that far away, lasts one tick, like a frame with no length.
        if (end != FrameInfo.NOPTS && end - tick in 0..MOST_REPEATS) return end
        return if (tick < Long.MAX_VALUE) tick + 1 else tick
    }

    private companion object {
        /** Thirty hours of 30 frames a second, where the `ffmpeg` command line stops repeating a frame too. */
        const val MOST_REPEATS = 3_240_000L
        const val HOUR_MICROS = 3_600_000_000L
    }
}

/** The error for times that jump ahead by [micros], or by more than a Long holds. */
private fun tooFarAhead(micros: Long): FFmpegException = FFmpegException(
    FFmpegError.InvalidData(
        FFmpegError.AVERROR_INVALIDDATA,
        "The times of the input jump ahead by ${if (micros > 0L) "${micros / 3_600_000_000L} hours" else "years"}, so they are probably damaged. " +
            "An output at a constant rate would repeat one picture until then, and lose the pictures behind it. To keep both parts, " +
            "transcode what comes before the jump and what comes after it on their own, with endMicros and startMicros.",
    ),
)

/**
 * The end of a cut, for the last frame of a [ConstantFrameRate] (#406): [micros] on the input's own
 * timeline, which no output tick reaches. The frame shows until [next], the first frame from after
 * the cut. When the input goes on there without one, the frame [lasts] to the end.
 */
internal class RateEnd(val micros: Long, val next: FrameInfo?, val lasts: Boolean)

/**
 * The tick of [pts] when tick 0 starts at [zeroMicros], or the no-timestamp value. Counted in microseconds, because
 * the time base of an AVI can be as long as one picture, which a cut does not start on.
 */
internal fun tickAfter(zeroMicros: Long, pts: Long, timeBase: Rational, tickBase: Rational): Long {
    val micros = rescaleQ(pts, timeBase, Rational.Microseconds)
    if (micros == FrameInfo.NOPTS) return micros
    return rescaleQ(micros - zeroMicros, Rational.Microseconds, tickBase)
}

/** The error of a transcode whose pictures came without any time, which would leave an output without a picture (#362). */
internal fun unplacedPictures(): FFmpegException = FFmpegException(
    FFmpegError.InvalidArgument(
        0,
        "None of the pictures states a time, so none has a place in the output. A video filter that sets " +
            "the times, such as setpts=N/(25*TB), gives them one.",
    ),
)
