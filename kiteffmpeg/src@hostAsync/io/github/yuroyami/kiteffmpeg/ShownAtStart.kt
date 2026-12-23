package io.github.yuroyami.kiteffmpeg

/**
 * The picture that is on screen where a cut starts (#406). In a screen recording it can begin seconds
 * before the cut, so the trim window leaves it out, and the cut starts with nothing to show.
 *
 * This keeps the latest picture from before the cut. It is shown from the start of the cut when the
 * first picture inside comes more than one output tick later. With a picture closer than that, the
 * cut starts on it, as a cut of a constant rate does.
 */
internal class ShownAtStart(
    private val startMicros: Long,
    /** One output tick in microseconds. */
    private val tickMicros: Long,
    /** Answers the kept picture moved to the start of the cut. */
    private val moved: (Frame) -> Frame,
    private val trim: TrimWindow,
) : AutoCloseable {
    private var kept: Frame? = null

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
        take(emit) { !next.hasPts || trim.relativeMicros(next) - startMicros > tickMicros }
    }

    /**
     * Shows the kept picture when no other one came: when it lasts [untilEnd] of the cut, or at the end
     * of the input, where only its own length says how long it lasts.
     */
    fun showLast(untilEnd: Boolean, emit: (Frame) -> Unit) {
        take(emit) { untilEnd || endMicros(it) > startMicros }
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
