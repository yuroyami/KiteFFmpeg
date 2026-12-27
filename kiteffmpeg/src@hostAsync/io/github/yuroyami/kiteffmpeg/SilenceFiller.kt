package io.github.yuroyami.kiteffmpeg

/**
 * Puts silence into the places of an encoded sound where a stream needs it: before the first frame and into each hole (#540).
 *
 * Nobody knows how late the first frame is before the other streams have shown something. With several threads a decoder gives its
 * first picture long after the first sound, so the frames wait here until then. [offer] takes a frame, and [poll] gives back what
 * goes to the encoder next, until it has nothing more for now. After [end] it waits for nobody.
 */
internal class SilenceFiller(
    private val core: EncoderCore,
    private val sampleRate: Int,
    private val channels: Int,
    private val channelLayoutMask: Long,
) : AutoCloseable {
    private val waiting = ArrayDeque<Frame>()

    /** How many values the samples of [waiting] have. */
    private var waitingValues = 0L

    private var hasBegun = false
    private var hasEnded = false

    /** Where the last frame ended on the clock of the input, in microseconds, or null when no frame said a time. */
    private var end: Long? = null

    /** What is still to be written of the silence that ends at [silentUntil], in microseconds. */
    private var silence = 0L
    private var silentUntil = 0L

    /** Whether the next frame that [poll] gives is silent. A hole can be an hour long, so a caller asks for a cancel then. */
    val isFilling: Boolean get() = silence > 0L

    /** Takes [frame] on every path. */
    fun offer(frame: Frame) {
        // A frame that waits outlives this call, and a filter graph takes its own back after it.
        val kept = if (hasBegun) frame else frame.use(Frame::copy)
        closingOnFailure(kept) { waitingValues += kept.info.values }
        waiting.addLast(kept)
    }

    /** Lets the frames go that still wait to hear how late they are. */
    fun end() {
        hasEnded = true
    }

    /** The next frame, which the caller owns, or null when there is none for now. */
    fun poll(): Frame? {
        if (silence > 0L) return silent()
        val info = waiting.firstOrNull()?.info ?: return null
        val start = info.startMicros
        val isKnown = start != null && info.type == MediaType.Audio && info.sampleRate > 0
        if (isKnown) {
            val gap = if (hasBegun) core.silenceFor(start - (end ?: start)) else silenceBefore(info) ?: return null
            silence = gap
            silentUntil = start
            end = start
        }
        hasBegun = true
        if (silence > 0L) return silent()
        val frame = waiting.removeFirst()
        waitingValues -= info.values
        if (info.sampleRate > 0) end = end?.plus(info.sampleCount * 1_000_000L / info.sampleRate)
        return frame
    }

    /** How much silence goes before [first], or null when the other streams have not shown yet where the output begins. */
    private fun silenceBefore(first: FrameInfo): Long? =
        core.silenceBefore(first, waiting.last().info) ?: if (hasEnded || waitingValues > MOST_WAITING_VALUES) 0L else null

    /** The next piece of the silence, of a second at most. The odd piece comes first. */
    private fun silent(): Frame {
        val at = silentUntil - silence
        val length = (silence % 1_000_000L).takeIf { it > 0L } ?: 1_000_000L
        val samples = (length * sampleRate / 1_000_000L).toInt().coerceAtLeast(1)
        silence -= length
        return soundFrame(ByteArray(samples * channels * Float.SIZE_BYTES), samples, sampleRate, channelLayoutMask, at)
    }

    /** Frees the frames that nobody asked for. */
    override fun close() {
        while (waiting.isNotEmpty()) waiting.removeFirst().close()
        waitingValues = 0L
        silence = 0L
    }

    private val FrameInfo.values: Long get() = sampleCount.toLong() * channelCount
    private val FrameInfo.startMicros: Long? get() = if (hasPts) rescaleQ(pts, timeBase, Rational.Microseconds) else null
}

/** The most that waits for the first picture: 32 MB of the usual samples, which is a minute and a half of stereo. */
private const val MOST_WAITING_VALUES = 8_000_000L
