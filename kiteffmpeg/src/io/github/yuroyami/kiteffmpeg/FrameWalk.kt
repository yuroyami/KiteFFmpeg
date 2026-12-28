package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DecoderSkip
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * The walk of an extractor from a keyframe to the frame that answers a time, over packets [P] and
 * frames [F]. [FrameExtractor] and [AsyncFrameExtractor] give it their reader and decoder, so both
 * follow the same rules. One call at a time, which the extractors see to.
 *
 * Every time here counts from the start of the content.
 */
internal abstract class FrameWalk<P : Any, F : Any>(
    private val stream: StreamInfo,
    /** Whether the walk may tell the decoder which frames to skip. */
    private val skips: Boolean,
) {
    /** Seeks to the keyframe at or before [micros]. */
    protected abstract suspend fun seek(micros: Long)
    protected abstract suspend fun rewindToFirstByte(): Int
    protected abstract suspend fun read(): P?
    protected abstract suspend fun send(packet: P?): Boolean
    protected abstract suspend fun receive(): F?
    protected abstract suspend fun isDrained(): Boolean
    protected abstract suspend fun flush()
    protected abstract suspend fun setSkip(skip: DecoderSkip)
    protected abstract suspend fun closePacket(packet: P)
    protected abstract suspend fun closeFrame(frame: F)
    protected abstract suspend fun copy(frame: F): F
    protected abstract fun packetMicros(packet: P): Long?
    protected abstract fun decodeMicros(packet: P): Long?
    protected abstract fun isKeyPacket(packet: P): Boolean
    protected abstract fun frameMicros(frame: F): Long?
    protected abstract fun viewOf(frame: F): VideoView?
    protected abstract fun isKeyFrame(frame: F): Boolean

    /** Runs between two steps of a long walk. */
    protected open suspend fun breathe() {}

    /** The length of the content, which a time past the end is brought back to. */
    protected abstract val durationMicros: Long?

    private class Timed<F>(val frame: F, val micros: Long?)

    /** The time of the last frame decoded, or null when the next answer must seek. */
    private var last: Long? = null

    /** The frame a [FramePick.Shown] answered last, which can still be on the screen at the next time. */
    private var shown: Timed<F>? = null

    /** True when [shown] is the second or a later view of its time. */
    private var isLaterView = false

    /** The frame after [shown], or the first one when [shown] is null. */
    private var ahead: Timed<F>? = null

    /** True once the decoder gave its last frame. */
    private var ended = false

    /** True while the walk counts from the first byte of a stream that refused a seek by time. */
    private var fromStart = false

    /** Dates an untimed picture that comes after a dated one, as the last pictures of an AVI with B-frames do. */
    private var clock = clock()

    /** Frames decoded since the walk began, which dates an untimed frame of a walk from the first byte. */
    internal var walked: Int = 0
        private set

    /** A packet that waits for the decoder. */
    private var held: P? = null

    /** True once the reader reached the end and the drain signal went to the decoder. */
    private var draining = false

    /** Why the walk goes no further: a picture that shows at [micros], and none before it, needs a key which nobody gave. */
    private class Locked(val refusal: FFmpegException, val micros: Long?)

    private var locked: Locked? = null

    private var skip = DecoderSkip.None

    /** The latest time that a packet sent without a skip shows at, up to the time that is asked for. */
    private var certain = Long.MIN_VALUE

    /** The frame for [atMicros]. The caller owns it, and calls [lose] when this throws. */
    suspend fun extract(atMicros: Long, pick: FramePick): F = when (pick) {
        // A cover is one picture for every time, and in an MP3 its own time is before the content starts.
        FramePick.AtOrAfter -> if (stream.disposition.attachedPicture) shownAt(atMicros) else atOrAfter(atMicros)
        FramePick.Shown -> shownAt(atMicros)
        FramePick.Keyframe -> keyframeAt(atMicros)
    }

    private suspend fun atOrAfter(at: Long): F {
        val before = shown
        val after = ahead
        if (before?.micros != null) {
            if (before.micros == at && !isLaterView) return copy(before.frame)
            if (after?.micros != null && before.micros < at && after.micros >= at) return copy(after.frame)
        }
        val from = last
        if (from != null && !draining && at > from && at - from <= DECODE_ON_MICROS) letGo() else reposition(at, at)
        while (true) {
            val next = next(at, FramePick.AtOrAfter) ?: throw noFrameAt(at)
            // An untimed frame after a real seek is taken as it comes.
            if (next.micros == null || next.micros >= at) return next.frame
            closeFrame(next.frame)
        }
    }

    private suspend fun shownAt(at: Long): F {
        shown?.let { now ->
            val until = ahead?.micros ?: locked?.micros
            if (now.micros!! <= at && (if (until != null) until > at else ended && locked == null)) return copy(now.frame)
        }
        val from = (ahead ?: shown)?.micros
        if (from != null && !draining && from <= at && at - from <= DECODE_ON_MICROS) {
            stepAhead()
            walkToShown(at)?.let { return it }
        }
        val landings = landingsFor(at)
        for ((index, landing) in landings.withIndex()) {
            reposition(landing, at)
            walkToShown(at, first = fromStart || index == landings.lastIndex)?.let { return it }
            if (fromStart) break
        }
        throw noFrameAt(at)
    }

    /** Makes [ahead] the frame on the screen. */
    private suspend fun stepAhead() {
        val next = ahead ?: return
        val old = shown
        isLaterView = old != null && old.micros == next.micros
        shown = next
        ahead = null
        old?.let { closeFrame(it.frame) }
    }

    /**
     * Decodes on until a frame starts after [at] or the stream ends, and answers the one before. When no
     * frame starts by [at], that is the first frame if [first] says so, and null otherwise.
     */
    private suspend fun walkToShown(at: Long, first: Boolean = false): F? {
        while (true) {
            val next = next(at, FramePick.Shown)
            if (next == null) {
                ended = true
                return shown?.let { copy(it.frame) }
            }
            if (next.micros == null) {
                if (shown == null) return next.frame
                closeFrame(next.frame)
                continue
            }
            ahead = next
            if (next.micros > at) return (shown ?: next.takeIf { first })?.let { copy(it.frame) }
            stepAhead()
        }
    }

    private suspend fun keyframeAt(at: Long): F {
        // Every sample of sound is a keyframe, and a cover is one picture.
        if (stream.type != MediaType.Video || stream.disposition.attachedPicture) return shownAt(at)
        val landings = landingsFor(at)
        for ((index, landing) in landings.withIndex()) {
            reposition(landing, at)
            if (fromStart) return lastKeyframe(at)
            val alone = keyPicture()
            if (alone != null && alone.micros == null) closeFrame(alone.frame)
            val picture = alone?.takeIf { it.micros != null } ?: run {
                // Some streams give nothing for one packet, as one that has to recover first, and in an AVI
                // with B-frames only the packets after it date a picture.
                reposition(landing, at)
                next(Long.MIN_VALUE, FramePick.AtOrAfter)
            } ?: continue
            if (index < landings.lastIndex && picture.micros != null && picture.micros > at) {
                closeFrame(picture.frame)
                continue
            }
            // The decoder was drained, so nothing goes on from here.
            last = null
            return picture.frame
        }
        throw noFrameAt(at)
    }

    /** Decodes the next keyframe by itself: its packet and then the drain signal. */
    private suspend fun keyPicture(): Timed<F>? {
        // A field needs its other half, which can come in the next packet.
        if (stream.video?.fieldOrder?.isInterlaced == true) return next(Long.MIN_VALUE, FramePick.AtOrAfter)
        while (true) {
            currentCoroutineContext().ensureActive()
            breathe()
            val packet = read() ?: return null
            held = packet
            if (isKeyPacket(packet)) break
            dropPacket()
        }
        skipAs(DecoderSkip.None)
        // The decoder was flushed, so it has room.
        held?.let { send(it) }
        dropPacket()
        draining = true
        var picture: Timed<F>? = null
        while (true) {
            val frame = receive()
            if (frame == null) {
                if (isDrained()) break
                send(null)
            } else if (picture == null) {
                picture = timed(frame).also { ahead = it }
            } else {
                closeFrame(frame)
            }
        }
        ahead = null
        return picture
    }

    /** The last keyframe at or before [at], or the first one, for a stream that is walked from its first byte. */
    private suspend fun lastKeyframe(at: Long): F {
        while (true) {
            val next = next(Long.MIN_VALUE, FramePick.AtOrAfter)
            val past = next?.micros != null && next.micros > at
            if (next != null && (!past || shown == null) && !(next.micros != null && next.micros == shown?.micros) && isKeyFrame(next.frame)) {
                ahead = next
                stepAhead()
            } else if (next != null) {
                closeFrame(next.frame)
            }
            if (next == null || past && shown != null) {
                val key = shown ?: throw noFrameAt(at)
                shown = null
                last = null
                return key.frame
            }
        }
    }

    /**
     * Where to aim for [at], first to last. A frame that starts by [at] is not always found from the
     * first place: a seek past the end can land behind the last keyframe, and a container can put a seek
     * after its target.
     */
    private fun landingsFor(at: Long): List<Long> {
        val inside = minOf(at, durationMicros ?: at)
        return listOf(at, inside - DECODE_SEEK_BACKOFF_MICROS, 0L).map { it.coerceAtLeast(0L) }.distinct()
    }

    /** Seeks to the keyframe before [landing], or back to the first byte, and resets the decoder. */
    private suspend fun reposition(landing: Long, at: Long) {
        lose()
        // A flush before a drained decoder is empty can leave an old picture in it.
        if (draining) {
            try {
                while (!isDrained()) receive()?.let { closeFrame(it) } ?: send(null)
            } catch (ignored: FFmpegException) {
                // The flush below ends it.
            }
        }
        fromStart = try {
            seek((landing - readerSeekBackoffMicros(stream)).coerceAtLeast(0L))
            false
        } catch (refused: FFmpegException) {
            if (refused.error !is FFmpegError.SeekRefused) throw refused
            true
        }
        if (fromStart && rewindToFirstByte() < 0) throw unseekableExtract(at)
        flush()
        draining = false
        locked = null
        walked = 0
        clock = clock()
        certain = Long.MIN_VALUE
    }

    /** The next frame out of the decoder on the way to [at], or null at the end of the stream. */
    private suspend fun next(at: Long, pick: FramePick): Timed<F>? {
        while (true) {
            currentCoroutineContext().ensureActive()
            val frame = receive()
            if (frame != null) {
                val next = timed(frame)
                val until = locked?.micros
                if (until == null || next.micros == null || next.micros < until) return next
                closeFrame(frame)
                continue
            }
            if (isDrained()) {
                // The last frame before the locked picture is on the screen until that one shows.
                locked?.let { if (pick != FramePick.Shown || shown == null || it.micros == null || it.micros <= at) throw it.refusal }
                return null
            }
            breathe()
            if (draining) {
                send(null)
                continue
            }
            val packet = held ?: read()
            if (packet == null) {
                draining = true
                continue
            }
            held = packet
            skipUpTo(packet, at, pick)
            val isTaken = try {
                send(packet)
            } catch (refusal: FFmpegException) {
                if (!refusal.needsKey) throw refusal
                // The decoder still holds frames from before this packet, and the answer can be one of them.
                locked = Locked(refusal, lockedFrom(packet))
                draining = true
                true
            }
            if (isTaken) dropPacket()
        }
    }

    /** When the first picture shows that nobody can decode. One that comes behind [refused] in the file can show before it. */
    private suspend fun lockedFrom(refused: P): Long? {
        var first = packetMicros(refused) ?: return null
        while (true) {
            val packet = read() ?: return first
            val shows = packetMicros(packet)
            val decodes = decodeMicros(packet)
            closePacket(packet)
            if (decodes == null || decodes >= first) return first
            if (shows != null) first = minOf(first, shows)
        }
    }

    /** [frame] with its time. Counted from the first byte, the place of an untimed frame gives its time (#253). */
    private suspend fun timed(frame: F): Timed<F> {
        if (clock.isAnotherView(viewOf(frame))) return Timed(frame, frameMicros(frame) ?: last)
        walked += 1
        val micros = try {
            val stated = frameMicros(frame) ?: if (fromStart) untimedFrameMicros(walked - 1, stream.video?.frameRate) else null
            if (stream.type != MediaType.Video) stated else {
                clock.nextPicture(stated ?: FrameInfo.NOPTS, 0L).takeIf { it != FrameInfo.NOPTS }
            }
        } catch (failure: Throwable) {
            closeFrame(frame)
            throw failure
        }
        last = micros
        return Timed(frame, micros)
    }

    /**
     * Skips the frame of [packet] when nothing predicts from it and it cannot be the answer: it shows
     * before [at], and for [FramePick.Shown] also before another frame that shows by [at] and that the
     * decoder was told to decode. An H.264 decode lowered from this level at any packet goes on as one
     * that never skipped. A walk from the first byte skips nothing, because it counts frames.
     */
    private suspend fun skipUpTo(packet: P, at: Long, pick: FramePick) {
        val shows = packetMicros(packet)
        val limit = if (pick == FramePick.Shown) certain else at
        val drop = !fromStart && shows != null && shows < limit
        if (!drop && shows != null && shows <= at) certain = maxOf(certain, shows)
        skipAs(if (drop) DecoderSkip.NonReference else DecoderSkip.None)
    }

    /** Counts from the first time that a picture states, because nobody knows one before that. */
    private fun clock() = UntimedClock(Rational.Microseconds, stream.video?.frameRate) { FrameInfo.NOPTS }

    private suspend fun skipAs(wanted: DecoderSkip) {
        if (!skips || wanted == skip) return
        setSkip(wanted)
        skip = wanted
    }

    private suspend fun dropPacket() {
        val packet = held ?: return
        held = null
        closePacket(packet)
    }

    /** Closes the frames kept for the next answer. */
    private suspend fun letGo() {
        val kept = listOfNotNull(shown, ahead)
        shown = null
        ahead = null
        ended = false
        kept.forEach { closeFrame(it.frame) }
    }

    /** Forgets the place of the walk and closes what it keeps, so the next answer seeks. Uses no decoder. */
    suspend fun lose() {
        last = null
        letGo()
        dropPacket()
    }

    private companion object {
        /** How far past its last answer an extractor decodes on rather than seeks. */
        const val DECODE_ON_MICROS: Long = 2_000_000L
    }
}
