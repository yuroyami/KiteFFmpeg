package io.github.yuroyami.kiteffmpeg

/**
 * Counts the times of a stream that states none, as raw H.264 and H.265 do (#362). What has no time
 * starts where the one before it ended, and a picture lasts one frame of the stream's rate, or of 25
 * a second when the stream declares none, which is what FFmpeg assumes for a raw stream. That is how
 * the `ffmpeg` command line counts too.
 *
 * Times are in [timeBase]. [start] answers the time of the first one, asked only when a time is missing, or [FrameInfo.NOPTS] when nobody
 * knows it; then nothing gets a time until something states one.
 */
internal class UntimedClock(private val timeBase: Rational, frameRate: Rational?, private val start: () -> Long) {
    private val picture = (frameRate.knownRate() ?: Rational(25, 1)).inverse

    /** The end of the latest one is [counted] of [unit] after [anchor]. Counting from one place keeps the rounding from adding up. */
    private var anchor: Long? = null
    private var counted = 0L
    private var unit = picture

    /** The view that is counted, and the time of its latest picture. */
    private var counting: VideoView? = null
    private var latest = FrameInfo.NOPTS

    /** Whether [view] shows the same moment as the picture before it from another side, so that it does not count (#560). */
    fun isAnotherView(view: VideoView?): Boolean {
        if (view == null) return false
        val first = counting ?: view.also { counting = it }
        return view.id != first.id
    }

    /** How long a picture lasts, in [timeBase]. */
    val pictureLength: Long get() = rescaleQ(1L, picture, timeBase)

    /** When picture [index] shows, counted from [start]. */
    fun pictureAt(index: Long): Long = (anchor ?: start().also { anchor = it }) + rescaleQ(index, picture, timeBase)

    /** [time] when it is stated, and otherwise the counted time, for a picture that lasts [duration], or 0 when unknown. */
    fun nextPicture(time: Long, duration: Long): Long =
        if (time != FrameInfo.NOPTS && duration > 0L) next(time, duration, timeBase) else next(time, 1L, picture)

    /** As [nextPicture] for [samples] samples of sound. */
    fun nextSound(time: Long, samples: Long, sampleRate: Int): Long =
        if (sampleRate > 0) next(time, samples, Rational(1, sampleRate)) else time

    /** The time to give the decoded frame that [info] describes, or null when it has one or none can be told. */
    fun timeFor(info: FrameInfo): Long? {
        val time = if (info.type == MediaType.Audio) {
            nextSound(info.pts, info.sampleCount.toLong(), info.sampleRate)
        } else if (isAnotherView(info.view)) {
            latest
        } else {
            nextPicture(info.pts, info.duration).also { latest = it }
        }
        return time.takeIf { !info.hasPts && it != FrameInfo.NOPTS }
    }

    private fun next(time: Long, length: Long, lengthUnit: Rational): Long {
        if (time != FrameInfo.NOPTS) {
            anchor = time
            counted = length
            unit = lengthUnit
            return time
        }
        var from = anchor ?: start().also { anchor = it }
        if (from == FrameInfo.NOPTS) return FrameInfo.NOPTS
        if (unit != lengthUnit) {
            from += rescaleQ(counted, unit, timeBase)
            anchor = from
            counted = 0L
            unit = lengthUnit
        }
        return (from + rescaleQ(counted, unit, timeBase)).also { counted += length }
    }
}

/**
 * Where the cursor of a source stands, as far as it says when an untimed stream goes on (#362). At
 * the first byte that is the start of the content. After a seek or a read nobody knows, except for a
 * cover picture, which FFmpeg hands out again after each seek and which belongs to the whole content.
 */
internal class CursorTime {
    private var atFirstByte = true
    private var soughtMicros = 0L

    fun rewound() {
        atFirstByte = true
        soughtMicros = 0L
    }

    fun sought(relativeMicros: Long) {
        atFirstByte = false
        soughtMicros = relativeMicros
    }

    fun moved() {
        atFirstByte = false
    }

    /** The clock for the frames of [stream] from here on, in a source that starts at [contentStartMicros]. */
    fun clockFor(stream: StreamInfo, contentStartMicros: Long): UntimedClock {
        // Read now: the clock asks later, when the cursor has moved.
        val coverMicros = contentStartMicros + soughtMicros
        val known = atFirstByte
        return UntimedClock(stream.timeBase, stream.video?.frameRate) {
            when {
                stream.disposition.attachedPicture -> atOrAfter(coverMicros, stream.timeBase)
                known -> rescaleQ(contentStartMicros, Rational.Microseconds, stream.timeBase)
                else -> FrameInfo.NOPTS
            }
        }
    }
}

/** [micros] in [timeBase], rounded so that it is not before [micros], where a cut would drop it. */
internal fun atOrAfter(micros: Long, timeBase: Rational): Long {
    val time = rescaleQ(micros, Rational.Microseconds, timeBase)
    return if (rescaleQ(time, timeBase, Rational.Microseconds) < micros) time + 1 else time
}
