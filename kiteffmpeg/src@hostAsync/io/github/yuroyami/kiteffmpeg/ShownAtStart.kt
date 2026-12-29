package io.github.yuroyami.kiteffmpeg

/**
 * The picture that is on screen where a cut starts (#406). In a screen recording it can begin seconds
 * before the cut, so the trim window leaves it out, and the cut starts with nothing to show.
 *
 * This keeps the latest picture from before the cut. It is shown from the start of the cut when the
 * first picture inside comes half an output tick later or more. A picture closer than that takes the
 * first tick itself.
 */
internal class ShownAtStart(
    private val startMicros: Long,
    /** The time base of the output's ticks, which count from [zeroMicros] on the input's clock. */
    private val tickBase: Rational,
    private val zeroMicros: Long,
    /** Answers the kept picture moved to the start of the cut. */
    private val moved: (Frame) -> Frame,
    private val trim: TrimWindow,
) : AutoCloseable {
    private var kept: Frame? = null

    /** Whether a picture from before the cut is kept, which can be on screen in it. */
    val isKeeping: Boolean get() = kept != null

    /** Keeps a copy of [frame], which starts before the cut, and frees the one before it. */
    fun keep(frame: Frame) {
        val copy = frame.copy()
        close()
        kept = copy
    }

    /**
     * Shows the kept picture when it lasts into the cut: when [next], the next picture, inside the cut or
     * after it, comes late enough.
     */
    fun show(next: FrameInfo, emit: (Frame) -> Unit) {
        // The rounding of ConstantFrameRate, so that exactly one of the two pictures takes the first tick.
        take(emit) { !next.hasPts || tickAfter(zeroMicros, next.pts, next.timeBase, tickBase) > 0 }
    }

    /**
     * Shows the kept picture when no other one came: when it lasts [untilEnd] of the cut, or at the end
     * of the input, where only its own time and length say how long it lasts.
     */
    fun showLast(untilEnd: Boolean, emit: (Frame) -> Unit) {
        take(emit) { untilEnd || it.hasPts && endMicros(it) > startMicros }
    }

    private inline fun take(emit: (Frame) -> Unit, lasts: (FrameInfo) -> Boolean) {
        val frame = kept ?: return
        kept = null
        if (lasts(frame.info)) emit(frame.use(moved)) else frame.close()
    }

    private fun endMicros(info: FrameInfo): Long =
        trim.relativeMicros(info) + rescaleQ(info.duration, info.timeBase, Rational.Microseconds)

    override fun close() {
        kept?.close()
        kept = null
    }
}
