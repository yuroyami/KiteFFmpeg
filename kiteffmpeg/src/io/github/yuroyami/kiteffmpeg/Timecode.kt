package io.github.yuroyami.kiteffmpeg

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The name of one picture of a recording, such as `01:02:03:12`: hours, minutes, seconds and the number of the
 * picture in that second, as cameras and editors count them (SMPTE ST 12-1).
 *
 * At 29.97 and 59.94 pictures a second the count runs ahead of the clock. A [isDropFrame] timecode makes up for it: it
 * skips the first two numbers of each minute, or the first four at 59.94, except in every tenth minute. No
 * picture is dropped, only a number, so `01:00:00;00` names the picture that shows after one hour.
 *
 * A timecode names a picture of one day. The one after `23:59:59:29` is `00:00:00:00`.
 */
public class Timecode private constructor(
    /** The number of the picture, counted from `00:00:00:00`. */
    public val frameNumber: Long,
    /** How many pictures a second are counted, such as [Rational.Fps2997]. */
    public val rate: Rational,
    /** Whether numbers are skipped so that the timecode follows the clock. Its text has a `;` before the pictures. */
    public val isDropFrame: Boolean,
) : Comparable<Timecode> {
    /** How many numbers a second has: the rate, rounded to a whole one. */
    private val nominal: Int = nominal(rate)

    /** The number that the picture would have if none was skipped before it. */
    private val counted: Long = if (!isDropFrame) frameNumber else {
        val skipped = skippedIn(nominal)
        val minute = nominal * 60L
        val tens = frameNumber / tenMinutes(nominal)
        val rest = frameNumber % tenMinutes(nominal)
        // The first minute of ten skips nothing, and each of the nine after it begins with the skipped numbers.
        val minutes = if (rest < minute) 0L else 1 + (rest - minute) / (minute - skipped)
        frameNumber + skipped * (9 * tens + minutes)
    }

    /** From 0 to 23. */
    public val hours: Int get() = (counted / (nominal * 3600L)).toInt()

    /** From 0 to 59. */
    public val minutes: Int get() = (counted / (nominal * 60L) % 60).toInt()

    /** From 0 to 59. */
    public val seconds: Int get() = (counted / nominal % 60).toInt()

    /** The number of the picture in its second, from 0. */
    public val frames: Int get() = (counted % nominal).toInt()

    /** How long after `00:00:00:00` the picture shows, in microseconds, at the true [rate]. */
    public fun toMicros(): Long = frameNumber.rescale(rate.inverse, Rational.Microseconds)

    /** The timecode [frames] pictures later, or earlier when it is negative. */
    public operator fun plus(frames: Long): Timecode = ofFrame(frameNumber + frames.mod(framesInDay(rate, isDropFrame)), rate, isDropFrame)

    /** The timecode [frames] pictures earlier. */
    public operator fun minus(frames: Long): Timecode = ofFrame(frameNumber - frames.mod(framesInDay(rate, isDropFrame)), rate, isDropFrame)

    /**
     * The timecode of the picture that shows [micros] after this one, for the start of a file and a time in it. A
     * time between two pictures names the one that is on the screen.
     */
    public fun afterMicros(micros: Long): Timecode {
        val nearest = micros.rescale(Rational.Microseconds, rate.inverse)
        // The time of a picture is rounded to microseconds, so its own time has to name it and not the one before.
        return this + if (nearest.rescale(rate.inverse, Rational.Microseconds) > micros) nearest - 1 else nearest
    }

    /** Compares by [frameNumber], and two of one number by [rate], the slower one first. */
    override fun compareTo(other: Timecode): Int = compareValuesBy(this, other, { it.frameNumber }, { it.rate }, { it.isDropFrame })

    override fun equals(other: Any?): Boolean =
        other is Timecode && frameNumber == other.frameNumber && rate == other.rate && isDropFrame == other.isDropFrame

    override fun hashCode(): Int = 31 * (31 * frameNumber.hashCode() + rate.hashCode()) + isDropFrame.hashCode()

    /** The timecode as text, such as `01:02:03:12`, or `01:02:03;12` for a [isDropFrame] one. */
    override fun toString(): String {
        fun two(number: Int) = number.toString().padStart(2, '0')
        return "${two(hours)}:${two(minutes)}:${two(seconds)}${if (isDropFrame) ";" else ":"}${two(frames)}"
    }

    public companion object {
        /**
         * The timecode with these numbers.
         *
         * @throws IllegalArgumentException when a number is outside its range or is one that [dropFrame] skips, when
         *   [rate] is not above zero, or when [dropFrame] is asked for at another rate than 29.97 or a multiple of it.
         */
        public fun of(hours: Int, minutes: Int, seconds: Int, frames: Int, rate: Rational, dropFrame: Boolean = false): Timecode {
            requireRate(rate, dropFrame)
            val nominal = nominal(rate)
            require(hours in 0..23 && minutes in 0..59 && seconds in 0..59 && frames in 0 until nominal) {
                "$hours:$minutes:$seconds:$frames is no timecode at $rate pictures a second"
            }
            val counted = ((hours * 60L + minutes) * 60 + seconds) * nominal + frames
            if (!dropFrame) return Timecode(counted, rate, false)
            val skipped = skippedIn(nominal)
            require(minutes % 10 == 0 || seconds > 0 || frames >= skipped) { "A drop frame timecode skips $hours:$minutes:$seconds;$frames" }
            val passed = hours * 60L + minutes
            return Timecode(counted - skipped * (passed - passed / 10), rate, true)
        }

        /** The timecode of the picture [frameNumber] pictures after `00:00:00:00`. The day starts again after its last one. */
        public fun ofFrame(frameNumber: Long, rate: Rational, dropFrame: Boolean = false): Timecode {
            requireRate(rate, dropFrame)
            return Timecode(frameNumber.mod(framesInDay(rate, dropFrame)), rate, dropFrame)
        }

        /**
         * Reads a timecode such as `01:02:03:12`. A `;` or a `.` before the pictures says that it is a drop frame one.
         * Null when [text] is no timecode at [rate].
         */
        public fun parse(text: String, rate: Rational): Timecode? {
            val parts = TEXT.matchEntire(text.trim())?.groupValues ?: return null
            return try {
                of(parts[1].toInt(), parts[2].toInt(), parts[3].toInt(), parts[5].toInt(), rate, dropFrame = parts[4] != ":")
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        private val TEXT = Regex("(\\d\\d):(\\d\\d):(\\d\\d)([:;.])(\\d{1,3})")

        /** How many numbers a second has at [rate]. */
        internal fun numbersIn(rate: Rational): Int = nominal(rate)

        private fun nominal(rate: Rational): Int = ((rate.num.toLong() + rate.den / 2) / rate.den).toInt().coerceAtLeast(1)

        /** How many numbers a minute skips: two of thirty. */
        private fun skippedIn(nominal: Int): Long = nominal / 30 * 2L

        private fun framesInDay(rate: Rational, dropFrame: Boolean): Long =
            nominal(rate).let { if (dropFrame) tenMinutes(it) * 6 * 24 else it * 86_400L }

        /** How many pictures ten minutes of a drop frame timecode have. */
        private fun tenMinutes(nominal: Int): Long = nominal * 600L - 9 * skippedIn(nominal)

        /**
         * The drop frame rate that a measured [rate] stands for, or null when none is near. The average over a short or a
         * joined file is a few hundredths off.
         */
        internal fun dropFrameRateNear(rate: Rational): Rational? {
            val measured = rate.num.toDouble() / rate.den
            val multiple = (measured * 1.001 / 30).roundToInt()
            val exact = Rational(multiple.coerceAtLeast(1) * 30_000, 1001)
            return exact.takeIf { abs(measured / (exact.num / 1001.0) - 1) < 0.05 }
        }

        private fun requireRate(rate: Rational, dropFrame: Boolean) {
            require(rate.num > 0 && rate.den > 0) { "A timecode counts at a rate above zero, not $rate" }
            require(!dropFrame || takesDropFrame(rate)) {
                "A drop frame timecode needs a rate of 29.97 pictures a second or a multiple of it, not $rate"
            }
        }

        /** Whether [rate] is 29.97 or a multiple of it. Files state that in more than one way, such as 2997/100. */
        internal fun takesDropFrame(rate: Rational): Boolean {
            val nominal = nominal(rate)
            return nominal % 30 == 0 && abs(rate.num * 1001.0 / rate.den - nominal * 1000.0) < nominal * 0.1
        }
    }
}

/**
 * The timecode of the first picture of this stream, or null when the stream states none. Cameras store one in MOV and
 * MP4 files. It is the `timecode` tag of [StreamInfo.metadata], read at the frame rate of the stream. Some files keep it
 * elsewhere, which [MediaSource.startTimecode] looks at too.
 *
 * A camera can count pairs of pictures at 50 or 59.94 pictures a second. The tag does not say so, and the
 * numbers are then read as those of single pictures.
 */
public val StreamInfo.startTimecode: Timecode?
    get() = metadata.timecodeText?.let { startTimecode(it) }

/**
 * The timecode of the first picture of this file, or null when it states none: the one of [MediaSource.primaryVideo], or the
 * one of the whole file, as MXF, DV and AVI keep it, or the one of a data track beside the video.
 */
public val MediaSource.startTimecode: Timecode?
    get() {
        val video = primaryVideo ?: return null
        val texts = sequenceOf(video.metadata, metadata) + streams.asSequence().filter { it.type == MediaType.Data }.map { it.metadata }
        return texts.mapNotNull { it.timecodeText }.firstNotNullOfOrNull(video::startTimecode)
    }

/** The timecode of [stream] itself, or the one of the whole file. */
internal fun MediaSource.timecodeOf(stream: StreamInfo): Timecode? = stream.startTimecode ?: startTimecode

/** This timecode in a film with [rate] pictures a second: the same second, and the picture at the same part of it. */
internal fun Timecode.at(rate: Rational): Timecode {
    val isDropFrame = isDropFrame && Timecode.takesDropFrame(rate)
    val numbers = Timecode.numbersIn(rate)
    val own = Timecode.numbersIn(this.rate)
    if (numbers == own && isDropFrame == this.isDropFrame) return this
    return Timecode.of(hours, minutes, seconds, frames * numbers / own, rate, isDropFrame)
}

/**
 * How long a film can be whose MP4 or MOV has a track for the timecode [text] at [rate]. FFmpeg makes that track of one sample
 * as long as the film, and ends the process when its units do not fit 31 bits. The limit here is a little lower, because the
 * length that a file states is not exact.
 */
internal fun longestTimecodeMicros(text: String, rate: Rational): Long {
    val unitsASecond = when {
        ';' in text || '.' in text -> Timecode.numbersIn(rate) * 1_000L
        rate.den == 1001 -> rate.num.toLong()
        else -> Timecode.numbersIn(rate).toLong()
    }
    return LONGEST_MOV_SAMPLE * 1_000_000 / unitsASecond
}

/** How many units a sample of a MOV can last. */
internal const val LONGEST_MOV_SAMPLE: Long = 2_100_000_000L

/** FFmpeg compares the names of tags without regard to case, and Matroska gives them in capitals. */
internal val Map<String, String>.timecodeText: String?
    get() = entries.firstOrNull { it.key.equals("timecode", ignoreCase = true) }?.value

/** [text] at the frame rate of this stream. */
private fun StreamInfo.startTimecode(text: String): Timecode? {
    val rate = video?.frameRate?.takeIf { it.num > 0 && it.den > 0 } ?: return null
    return Timecode.parse(text, rate) ?: Timecode.dropFrameRateNear(rate)?.let { Timecode.parse(text, it) }?.takeIf { it.isDropFrame }
}

/**
 * Writes [timecode] as the one of the first picture, into a MOV or an MP4. Call it before any frame or packet is
 * written. The writer counts at the frame rate of the video, which has to be the [Timecode.rate]: a timecode of
 * another rate gives a wrong one or none.
 */
public fun MediaSink.setStartTimecode(timecode: Timecode): Unit = setMetadata(mapOf("timecode" to timecode.toString()))
