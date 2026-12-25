package io.github.yuroyami.kiteffmpeg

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
    /** From 0 to 23. */
    public val hours: Int get() = TODO("declared, and not built yet")

    /** From 0 to 59. */
    public val minutes: Int get() = TODO("declared, and not built yet")

    /** From 0 to 59. */
    public val seconds: Int get() = TODO("declared, and not built yet")

    /** The number of the picture in its second, from 0. */
    public val frames: Int get() = TODO("declared, and not built yet")

    /** How long after `00:00:00:00` the picture shows, in microseconds, at the true [rate]. */
    public fun toMicros(): Long = TODO("declared, and not built yet")

    /** The timecode [frames] pictures later, or earlier when it is negative. */
    public operator fun plus(frames: Long): Timecode = TODO("declared, and not built yet")

    /** The timecode [frames] pictures earlier. */
    public operator fun minus(frames: Long): Timecode = TODO("declared, and not built yet")

    /**
     * The timecode of the picture that shows [micros] after this one, for the start of a file and a time in it. A
     * time between two pictures names the one that is on the screen.
     */
    public fun afterMicros(micros: Long): Timecode = TODO("declared, and not built yet")

    /** Compares by [frameNumber]. */
    override fun compareTo(other: Timecode): Int = frameNumber.compareTo(other.frameNumber)

    override fun equals(other: Any?): Boolean =
        other is Timecode && frameNumber == other.frameNumber && rate == other.rate && isDropFrame == other.isDropFrame

    override fun hashCode(): Int = 31 * (31 * frameNumber.hashCode() + rate.hashCode()) + isDropFrame.hashCode()

    /** The timecode as text, such as `01:02:03:12`, or `01:02:03;12` for a [isDropFrame] one. */
    override fun toString(): String = TODO("declared, and not built yet")

    public companion object {
        /**
         * The timecode with these numbers.
         *
         * @throws IllegalArgumentException when a number is outside its range or is one that [dropFrame] skips, when
         *   [rate] is not above zero, or when [dropFrame] is asked for at another rate than 29.97, 59.94 or 119.88.
         */
        public fun of(hours: Int, minutes: Int, seconds: Int, frames: Int, rate: Rational, dropFrame: Boolean = false): Timecode =
            TODO("declared, and not built yet")

        /** The timecode of the picture [frameNumber] pictures after `00:00:00:00`. The day starts again after its last one. */
        public fun ofFrame(frameNumber: Long, rate: Rational, dropFrame: Boolean = false): Timecode =
            TODO("declared, and not built yet")

        /**
         * Reads a timecode such as `01:02:03:12`. A `;` or a `.` before the pictures says that it is a drop frame one.
         * Null when [text] is no timecode at [rate].
         */
        public fun parse(text: String, rate: Rational): Timecode? = TODO("declared, and not built yet")
    }
}

/**
 * The timecode of the first picture of this stream, or null when the file states none. Cameras store one in MOV, MP4
 * and MXF files. It is the `timecode` tag of [StreamInfo.metadata], read at the frame rate of the stream.
 */
public val StreamInfo.startTimecode: Timecode? get() = TODO("declared, and not built yet")

/**
 * Writes [timecode] as the one of the first picture, into a MOV or an MP4. Call it before any frame or packet is
 * written. The writer counts at the frame rate of the video, which has to be the [Timecode.rate].
 */
public fun MediaSink.setStartTimecode(timecode: Timecode): Unit = TODO("declared, and not built yet")
