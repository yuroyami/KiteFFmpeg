package io.github.yuroyami.kiteffmpeg

/**
 * Puts silence into the places of an encoded sound where a stream needs it: before the first frame and into each hole (#540).
 *
 * Nobody knows how late the first frame is before the other streams have shown something. With several threads a decoder gives its
 * first picture long after the first sound, so the frames wait here until then.
 *
 * A frame behind a gap waits too, until the ones behind it tell whether the gap is a hole. An app that dates each frame when it
 * gets it dates some of them late, and a damaged file can hold a wrong time, but the sound behind such a frame is where it was.
 * Silence would make all of it late for good. The frame gets its own place back instead.
 *
 * [offer] takes a frame, and [poll] gives back what goes to the encoder next, until it has nothing more for now. After [end] it
 * waits for nobody.
 *
 * @param silenceBefore how much silence belongs before the first frame, in microseconds, or null while nobody knows it.
 * @param silenceFor how much of a gap gets silence, all of it or none.
 */
internal class SilenceFiller(
    private val sampleRate: Int,
    private val channels: Int,
    private val channelLayoutMask: Long,
    private val silenceBefore: (first: FrameInfo, newest: FrameInfo) -> Long?,
    private val silenceFor: (Long) -> Long,
) : AutoCloseable {
    /** A frame that waits, with where it starts on the clock of the input and how long it lasts, in microseconds. */
    private class Waiting(val frame: Frame) {
        val info = frame.info
        val start = if (info.hasPts && info.type == MediaType.Audio && info.sampleRate > 0) rescaleQ(info.pts, info.timeBase, Rational.Microseconds) else null
        val length = if (info.sampleRate > 0) info.sampleCount * 1_000_000L / info.sampleRate else 0L
        val values get() = info.sampleCount.toLong() * info.channelCount
    }

    private val waiting = ArrayDeque<Waiting>()

    /** How many values the samples of [waiting] have. */
    private var waitingValues = 0L

    private var hasBegun = false
    private var hasEnded = false

    /**
     * Where the sound that went out ends on the clock of the input, in microseconds, or null while no frame said a time: [counted]
     * samples at [countedRate] behind [countedFrom]. The samples and the silence count here and the times do not, so a frame with a
     * late time moves nothing, and gaps that are too short to hear add up.
     */
    private val end: Long? get() = countedFrom?.let { if (counted == 0L) it else it + counted * 1_000_000L / countedRate }
    private var countedFrom: Long? = null
    private var counted = 0L
    private var countedRate = 0

    /** What is still to be written of the silence that ends at [end], in microseconds. */
    private var silence = 0L

    /** Whether the next frame that [poll] gives is silent. A hole can be an hour long, so a caller asks for a cancel then. */
    val isFilling: Boolean get() = silence > 0L

    /** Takes [frame] on every path. */
    fun offer(frame: Frame) {
        // A frame that waits outlives this call, and a filter graph takes its own back after it.
        val kept = frame.use(Frame::copy)
        closingOnFailure(kept) { waiting.addLast(Waiting(kept)) }
        waitingValues += waiting.last().values
    }

    /** Lets the frames go that still wait. */
    fun end() {
        hasEnded = true
    }

    /** The next frame, which the caller owns, or null when there is none for now. */
    fun poll(): Frame? {
        if (silence > 0L) return silent()
        val first = waiting.firstOrNull() ?: return null
        val start = first.start
        var place = start
        if (start != null) {
            if (!hasBegun) countFrom(start - (missingAtTheStart(first.info) ?: return null))
            hasBegun = true
            val from = end ?: start.also(::countFrom)
            val late = start - from
            val missing = missing(from, late) ?: return null
            silence = silenceFor(missing)
            when {
                silence > 0L -> {
                    countFrom(from + silence)
                    return silent()
                }
                // A device can run a little faster than its rate says. The encoder goes by the times then, and so does the count.
                late < 0L -> countFrom(from - minOf(-late, first.length / 1_000L))
                late < LEAST_HEARD_MICROS -> Unit
                // Only the frame is late, and not the sound.
                missing < LEAST_HEARD_MICROS -> place = from
                // A hole that stays open.
                else -> countFrom(start)
            }
        }
        hasBegun = true
        waiting.removeFirst()
        waitingValues -= first.values
        count(first.info)
        return if (place == start) first.frame else first.frame.use { it.copyAt(checkNotNull(place), Rational.Microseconds) }
    }

    /** How much is missing before [first], or null when the other streams have not shown yet where the output begins. */
    private fun missingAtTheStart(first: FrameInfo): Long? =
        silenceBefore(first, waiting.last().info) ?: if (hasEnded || waitingValues > MOST_WAITING_VALUES) 0L else null

    /**
     * How much is missing between [from] and the first frame, which is dated [late] microseconds behind it: the least that it and the
     * frames behind it are late. Behind a gap of up to a second those of the next second count, because the frames of a stall come
     * late one after the other. Behind a longer one the next frame does. Null until they are here.
     */
    private fun missing(from: Long, late: Long): Long? {
        if (late < LEAST_HEARD_MICROS) return late
        var least = late
        val behind = from + waiting.first().length
        var place = behind
        for (index in 1..waiting.lastIndex) {
            val next = waiting[index]
            val nextLate = next.start?.let { it - place } ?: least
            least = minOf(least, nextLate)
            place += next.length
            // A second by the clock, for sound with more holes in it.
            val watched = place - behind + maxOf(nextLate - late, 0L)
            if (least < LEAST_HEARD_MICROS || late > WATCHED_MICROS || watched >= WATCHED_MICROS) return least
        }
        return least.takeIf { hasEnded }
    }

    private fun countFrom(micros: Long) {
        countedFrom = micros
        counted = 0L
    }

    private fun count(info: FrameInfo) {
        if (info.sampleRate <= 0) return
        if (info.sampleRate != countedRate) {
            end?.let(::countFrom)
            countedRate = info.sampleRate
        }
        counted += info.sampleCount
    }

    /** The next piece of the silence, of a second at most. The odd piece comes first. */
    private fun silent(): Frame {
        val at = checkNotNull(end) - silence
        val length = (silence % 1_000_000L).takeIf { it > 0L } ?: 1_000_000L
        val samples = (length * sampleRate / 1_000_000L).toInt().coerceAtLeast(1)
        silence -= length
        return soundFrame(ByteArray(samples * channels * Float.SIZE_BYTES), samples, sampleRate, channelLayoutMask, at)
    }

    /** Frees the frames that nobody asked for. */
    override fun close() {
        while (waiting.isNotEmpty()) waiting.removeFirst().frame.close()
        waitingValues = 0L
        silence = 0L
    }
}

/** The most that waits for the first picture: 32 MB of the usual samples, which is a minute and a half of stereo. */
private const val MOST_WAITING_VALUES = 8_000_000L

/** How long the sound behind a gap is watched. */
private const val WATCHED_MICROS = 1_000_000L
