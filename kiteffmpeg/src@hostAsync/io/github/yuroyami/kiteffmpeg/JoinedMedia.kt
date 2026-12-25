package io.github.yuroyami.kiteffmpeg

/*
 * The one timeline of a join that encodes (#598). Its pictures count in ticks of the output's frame rate and its sound in
 * samples. A clip starts on a tick, and its sound on the sample of that tick, so nothing adds up over many clips.
 */

/** The pictures of all clips, one tick behind the other. [emit] gets each one with its tick, and closes it. */
internal class JoinedPictures(
    private val tickBase: Rational,
    private val fadeTicks: Int,
    private val blank: () -> Frame,
    private val fader: () -> FilterGraph,
    private val emit: (Frame, Long) -> Unit,
) : AutoCloseable {
    /** The pictures that the next clip may still fade into. */
    private val pending = ArrayDeque<Frame>()

    /** The end of the clip before this one, which fades out while this one starts. */
    private var tail = ArrayDeque<Frame>()
    private var fadeLength = 0
    private var fade: FilterGraph? = null
    private var last: Frame? = null
    private var emitted = 0L

    /** The tick that the clip starts on. */
    var start = 0L
        private set

    /** How many ticks of the clip have their picture. */
    var filled = 0L
        private set

    /** Puts [frame] on [tick] of the clip, and the picture before it on every free tick up to there. [frame] stays the caller's. */
    fun add(frame: Frame, tick: Long) {
        if (tick < filled) return
        val own = frame.copy()
        try {
            fillTo(tick, last ?: own)
            place(own)
        } finally {
            last?.close()
            last = own
        }
    }

    /** Goes on with the last picture, or with black when the clip has none, until [ticks] are filled. */
    fun fillTo(ticks: Long) {
        if (filled >= ticks) return
        fillTo(ticks, last ?: blank().also { last = it })
    }

    private fun fillTo(ticks: Long, frame: Frame) {
        while (filled < ticks) place(frame)
    }

    private fun place(frame: Frame) {
        val tick = filled++
        if (tick < fadeLength) {
            val graph = fade ?: fader().also { fade = it }
            tail.removeFirst().use { graph.feedInput(0, it.copyAt(tick, tickBase), ::keepCopy) }
            graph.feedInput(1, frame.copyAt(tick, tickBase), ::keepCopy)
            if (filled == fadeLength.toLong()) {
                graph.flushInput(0, ::keepCopy)
                graph.flushInput(1, ::keepCopy)
                graph.close()
                fade = null
            }
        } else {
            keepCopy(frame)
        }
        while (pending.size > fadeTicks) release()
    }

    private fun keepCopy(frame: Frame) {
        pending.addLast(frame.copy())
    }

    private fun release(): Unit = emit(pending.removeFirst(), emitted++)

    /** Ends the clip. The next one starts where it ends, or as much earlier as the fade lasts. */
    fun endClip(isLast: Boolean) {
        check(tail.isEmpty()) { "The clip ended inside the fade" }
        last?.close()
        last = null
        filled = 0L
        if (isLast) while (pending.isNotEmpty()) release()
        tail = ArrayDeque(pending)
        pending.clear()
        fadeLength = tail.size
        start = emitted
    }

    override fun close() {
        (pending + tail + listOfNotNull(last)).forEach(Frame::close)
        pending.clear()
        tail.clear()
        last = null
        fade?.close()
        fade = null
    }
}

/** The sound of all clips, one sample behind the other. [emit] gets each block with its first sample, and closes it. */
internal class JoinedSound(private val sampleRate: Int, private val channels: Int, private val emit: (Frame, Long) -> Unit) {
    /** Interleaved samples from [read] on, the first of which is sample [released] of the clip. */
    private var samples = FloatArray(0)
    private var read = 0
    private var count = 0
    private var released = 0L

    /** The end of the clip before this one, which fades out while this one starts. */
    private var tail = FloatArray(0)
    private val tailLength: Int get() = tail.size / channels

    private var start = 0L

    /** How many samples of the clip came. */
    var filled = 0L
        private set

    /** Whether the clip gave a block already. */
    private var isPlaced = false

    /**
     * Puts the sound of [frame] on [sample] of the clip. What lies before the clip or on sound that came already is left out.
     * The times of a container are rounded, and its clock can be a little off, so a block behind another one follows it
     * without a gap unless its time is off by more than [GAP_PARTS] allows.
     */
    fun add(frame: Frame, sample: Long) {
        val isNear = isPlaced && kotlin.math.abs(sample - filled) <= sampleRate / GAP_PARTS
        place(frame, if (isNear) filled else sample)
        if (filled > 0L) isPlaced = true
    }

    private fun place(frame: Frame, sample: Long) {
        val skipped = (filled - sample).coerceAtLeast(0L)
        val length = frame.info.sampleCount
        if (skipped >= length) return
        silenceTo(sample)
        val bytes = frame.copyPlanesToByteArray()
        for (at in skipped.toInt() * channels until length * channels) {
            val from = at * 4
            val bits = (bytes[from].toInt() and 0xFF) or (bytes[from + 1].toInt() and 0xFF shl 8) or
                (bytes[from + 2].toInt() and 0xFF shl 16) or (bytes[from + 3].toInt() shl 24)
            append(Float.fromBits(bits))
        }
        filled += length - skipped
    }

    /** Fills the clip with silence up to [sample]. */
    fun silenceTo(sample: Long) {
        while (filled < sample) {
            repeat(channels) { append(0f) }
            filled++
        }
    }

    private fun append(value: Float) {
        if (count == samples.size) {
            // The room of what was given away already serves again.
            val kept = count - read
            val room = if (kept >= samples.size / 2) FloatArray(maxOf(samples.size * 2, 1 shl 14)) else samples
            samples.copyInto(room, 0, read, count)
            samples = room
            read = 0
            count = kept
        }
        val place = released * channels + (count - read)
        samples[count++] = if (place < tail.size) {
            val share = (place / channels).toFloat() / tailLength
            tail[place.toInt()] * (1f - share) + value * share
        } else {
            value
        }
    }

    /** Gives away the sound of the clip before [sample]. */
    fun releaseTo(sample: Long) {
        val end = minOf(sample, filled)
        while (released < end) {
            val length = minOf(end - released, BLOCK).toInt()
            val bytes = ByteArray(length * channels * 4)
            for (at in 0 until length * channels) {
                val bits = samples[read + at].toRawBits()
                for (byte in 0..3) bytes[at * 4 + byte] = (bits shr (8 * byte)).toByte()
            }
            read += length * channels
            val at = start + released
            released += length
            emit(Frame.ofAudio(bytes, length, sampleRate, channels, FORMAT).use { it.copyAt(at, Rational(1, sampleRate)) }, at)
        }
    }

    /** Ends the clip after [length] samples, of which the next clip fades into those from [fadesFrom] on. */
    fun endClip(length: Long, fadesFrom: Long) {
        while (filled < length) {
            silenceTo(minOf(length, filled + sampleRate))
            releaseTo(fadesFrom)
        }
        releaseTo(fadesFrom)
        tail = samples.copyOfRange(read, read + ((length - released) * channels).toInt())
        start += released
        read = 0
        count = 0
        released = 0L
        filled = 0L
        isPlaced = false
    }

    internal companion object {
        /** What the blocks hold: numbers from -1 to 1, one channel beside the other. */
        val FORMAT: SampleFormat = SampleFormat.Flt
        private const val BLOCK = 4_096L

        /** A tenth of a second is a gap, as in [ResampleTimeline.GAP_MICROS]. */
        private const val GAP_PARTS = 10
    }
}
