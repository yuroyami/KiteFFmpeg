package io.github.yuroyami.kiteffmpeg

/**
 * Lets the frames of a stream count from the start of the content, or of the cut, while they are inside a filter
 * ([FilterClock]). A filter reads the times that its frames carry, and an MPEG-TS file or a recording does not start at
 * 0. So a fade that starts at 2 seconds would start at 2 seconds of the clock of that file, which can be before its
 * first picture.
 *
 * The frames move by a whole number of units of [timeBase], so their distances stay as they are, and they move back by
 * the same time behind the filter.
 */
internal class FilterTimeline private constructor(private val moved: Long, private val timeBase: Rational) {
    /** [frame] as it goes into the filter. Closes [frame]. */
    fun enter(frame: Frame): Frame {
        val info = frame.info
        if (!info.hasPts) return frame
        return frame.use { it.copyAt(info.pts - rescaleQ(moved, timeBase, info.timeBase), info.timeBase) }
    }

    /**
     * [frame] from behind the filter, with the time that it has on the clock of the file. It counts in [counted], or in
     * a unit that states both clocks: a filter such as `fps` counts in pictures, which cannot say where a file starts.
     * Closes [frame].
     */
    fun leave(frame: Frame, counted: Rational = commonBase(frame.info.timeBase, timeBase)): Frame {
        val info = frame.info
        if (!info.hasPts) return frame
        return frame.use { it.copyAt(rescaleQ(info.pts, info.timeBase, counted) + rescaleQ(moved, timeBase, counted), counted) }
    }

    companion object {
        /** Null where the clock of the filter is the one of the file. */
        fun of(startMicros: Long, timeBase: Rational): FilterTimeline? =
            if (startMicros == 0L || timeBase.num <= 0 || timeBase.den <= 0) null
            else FilterTimeline(rescaleQ(startMicros, Rational.Microseconds, timeBase), timeBase)

        /** The largest unit 1/n of which [a] and [b] are multiples, or a microsecond where it is too fine to state. */
        private fun commonBase(a: Rational, b: Rational): Rational {
            if (a == b) return a
            val both = a.den.toLong() / gcd(a.den.toLong(), b.den.toLong()) * b.den
            return if (both in 1..Int.MAX_VALUE) Rational(1, both.toInt()) else Rational.Microseconds
        }

        private tailrec fun gcd(a: Long, b: Long): Long = if (b == 0L) a else gcd(b, a % b)
    }
}
