package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DecoderSkip
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.TimeSource
import kotlin.time.TimeSource.Monotonic.ValueTimeMark

/**
 * Extracts frames of one stream at many times, with one demuxer cursor and one decoder (#261).
 *
 * [MediaSource.extractFrame] opens a decoder on a few threads, decodes from the keyframe before its
 * target, and frees the decoder again, for every frame. A strip of a hundred thumbnails of a 4K HEVC
 * file therefore opens a hundred decoders. An extractor opens one, on every core, and
 * each [extract] answers the same frame that [MediaSource.extractFrame] answers for the same time.
 *
 * Open one with [openFrameExtractor]. It holds the source's one packet reader until [close], so
 * no other reader or decode flow can run on that source meanwhile.
 *
 * ```kotlin
 * MediaSource.open("film.mkv").use { source ->
 *     source.openFrameExtractor().use { extractor ->
 *         val thumbnails = (0 until 100).map { extractor.extract(it * 6_000_000L) }
 *     }
 * }
 * ```
 */
@OptIn(KiteFFmpegLowLevelApi::class)
public class FrameExtractor internal constructor(
    private val source: MediaSource,
    /** The stream this extractor decodes. */
    public val stream: StreamInfo,
    private val reader: PacketReader,
    private val decoder: StreamDecoder,
) : AutoCloseable {
    /** Held for one whole [extract], so a second one waits for it. */
    private val turn = Mutex()

    /**
     * Held for every step of a call, so [close] waits for the step in flight. Nothing inside
     * suspends. On the web a long [extract] is several steps, with turns of the event loop between
     * them; elsewhere it is one.
     */
    private val lock = SynchronizedObject()
    private var closed = false

    /** The time of the last frame answered, or null when the next [extract] must seek. */
    private var lastMicros: Long? = null

    /** True while the walk counts from the first byte of a stream that refused a seek by time. */
    private var fromStart = false

    /** Frames decoded since the walk began at the first byte, which dates an untimed frame. */
    private var walked = 0

    /** A packet the decoder had no room for, offered again before the next read. */
    private var heldPacket: Packet? = null

    /** True once the reader reached the end and the drain signal went to the decoder. */
    private var draining = false

    /** What the decoder counted goes into the count of [source]. */
    private val tally = DamageTally()

    private var skip = DecoderSkip.None
    private val skips = stream.type == MediaType.Video

    /**
     * The frame of [stream] that [pick] says for the time [atMicros], as [MediaSource.extractFrame]
     * answers it. A strip of thumbnails wants [FramePick.Shown], and a preview that follows a finger on
     * a seek bar wants [FramePick.Keyframe].
     *
     * A target up to two seconds ahead of the last frame this extractor answered is reached by
     * decoding on, without a seek. Any other target seeks to the keyframe before it, and so does every
     * [FramePick.Keyframe]. On the way to a target, the decoder skips the video frames that no other
     * frame predicts from and that cannot be the answer.
     *
     * One call at a time: a second call waits for the first. The blocking work runs on [dispatcher],
     * and a cancel reaches it, as in [MediaSource.extractFrame]. The extractor stays usable after a cancel.
     *
     * Damaged data on the way is skipped and counted in [MediaSource.corruptDataSkipped], or refused, as
     * [MediaSource.corruptData] said when this extractor was opened.
     *
     * @param atMicros where to read, relative to the start of the content
     * @param pick which picture answers the time
     * @param dispatcher where the blocking work runs. Null runs it on `Dispatchers.IO`, and on the web on
     *   the dispatcher of the caller
     * @return an owned frame: hold it as long as you like, then close it
     * @throws FFmpegException when the seek or the decode fails, or with [FFmpegError.EndOfFile]
     *   when [pick] is [FramePick.AtOrAfter] and [atMicros] is after the last picture. A stream that cannot seek by time goes back to its first byte, as
     *   [MediaSource.extractFrame] does, and one that cannot go back either fails with
     *   [FFmpegError.Unsupported].
     */
    @Throws(FFmpegException::class, CancellationException::class)
    public suspend fun extract(
        atMicros: Long,
        pick: FramePick = FramePick.AtOrAfter,
        dispatcher: CoroutineDispatcher? = null,
    ): Frame {
        val context = currentCoroutineContext()
        return turn.withLock {
            var busySince = TimeSource.Monotonic.markNow()
            var found = synchronized(lock) {
                check(!closed) { "FrameExtractor is closed" }
                val last = lastMicros
                val decodeOn = last != null && !draining && atMicros > last && atMicros - last <= DECODE_ON_MICROS
                if (!decodeOn) reposition(atMicros)
                // The walk moves the reader ahead of the last answer, so one that ends early has no
                // last answer to decode on from (#365).
                lastMicros = null
                counted { walkTo(atMicros, context, busySince) }
            }
            while (found == null) {
                busySince = letEventsRun(busySince)
                found = synchronized(lock) {
                    check(!closed) { "FrameExtractor is closed" }
                    counted { walkTo(atMicros, context, busySince) }
                }
            }
            found
        }
    }

    @Deprecated("Kept for callers compiled before pick and dispatcher existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, CancellationException::class)
    public suspend fun extract(atMicros: Long): Frame = extract(atMicros, FramePick.AtOrAfter, null)

    /** Runs one step of the walk, and adds the damage that it met to the count of [source]. */
    private inline fun counted(step: () -> Frame?): Frame? = try {
        step()
    } finally {
        source.corruptDataSkipped += tally.news(decoder.corruptDataSkipped)
    }

    /** Seeks to the keyframe before [atMicros], or back to the first byte, and resets the decoder. */
    private fun reposition(atMicros: Long) {
        heldPacket?.close()
        heldPacket = null
        val landing = (atMicros - readerSeekBackoffMicros(stream)).coerceAtLeast(0L)
        fromStart = try {
            reader.seek(landing, SeekDirection.Backward, null)
            false
        } catch (refused: FFmpegException) {
            if (refused.error !is FFmpegError.SeekRefused) throw refused
            true
        }
        if (fromStart && reader.rewindToFirstByte() < 0) throw unseekableExtract(atMicros)
        decoder.flush()
        tally.restarted()
        draining = false
        walked = 0
    }

    /** The frame at [atMicros], or null when the page's events must run before the walk goes on. */
    private fun walkTo(atMicros: Long, context: CoroutineContext, busySince: ValueTimeMark): Frame? {
        while (true) {
            context.ensureActive()
            matching(atMicros)?.let { return it }
            if (eventsWait(busySince)) return null
            if (decoder.isDrained) throw noFrameAt(atMicros)
            if (draining) {
                decoder.send(null)
                continue
            }
            val packet = heldPacket ?: reader.read()
            heldPacket = null
            if (packet == null) {
                draining = true
                continue
            }
            val accepted = try {
                skipUpTo(packet, atMicros)
                decoder.send(packet)
            } catch (failure: Throwable) {
                packet.close()
                throw failure
            }
            if (accepted) packet.close() else heldPacket = packet
        }
    }

    /** The first frame the decoder holds whose time reaches [atMicros]; closes the ones before it. */
    private fun matching(atMicros: Long): Frame? {
        while (true) {
            val frame = decoder.receive() ?: return null
            walked += 1
            val time = try {
                frame.ptsMicros?.let { it - source.startTimeMicros }
                    // Counted from the first byte, an untimed frame's place gives its time (#253).
                    ?: (if (fromStart) untimedFrameMicros(walked - 1, stream.video?.frameRate) else null)
                    // An untimed frame after a real seek is taken as it comes, as extractFrame does.
                    ?: Long.MAX_VALUE
            } catch (failure: Throwable) {
                frame.close()
                throw failure
            }
            if (time >= atMicros) {
                lastMicros = time.takeIf { it != Long.MAX_VALUE }
                return frame
            }
            frame.close()
        }
    }

    /**
     * Skips the frames of [packet] that nothing predicts from when it shows before [atMicros]. Such
     * a frame is never the answer, and an H.264 decode lowered from this level at any packet goes on
     * as one that never skipped. A walk from the first byte skips nothing, because it counts frames.
     */
    private fun skipUpTo(packet: Packet, atMicros: Long) {
        if (!skips) return
        val shows = packet.ptsMicros?.let { it - source.startTimeMicros }
        val wanted = if (!fromStart && shows != null && shows < atMicros) DecoderSkip.NonReference else DecoderSkip.None
        if (wanted != skip) {
            decoder.setSkipFrame(wanted)
            skip = wanted
        }
    }

    /** Frees the decoder and the packet reader. A second call does nothing. */
    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            heldPacket?.close()
            heldPacket = null
            try {
                decoder.close()
            } finally {
                reader.close()
            }
        }
    }

    private companion object {
        /** How far past its last answer an extractor decodes on rather than seeks. */
        const val DECODE_ON_MICROS: Long = 2_000_000L
    }
}

/**
 * Opens a [FrameExtractor] for [stream], by default the primary video stream, that decodes as [decode]
 * says, for example in hardware.
 *
 * @throws FFmpegException with [FFmpegError.StreamNotFound] when the source has no video stream, and
 *   when the decoder cannot open
 * @throws IllegalStateException when a packet reader or a decode flow is open on this source
 */
@OptIn(KiteFFmpegLowLevelApi::class)
@Throws(FFmpegException::class)
public fun MediaSource.openFrameExtractor(stream: StreamInfo? = null, decode: DecodeOptions = DecodeOptions()): FrameExtractor {
    val target = stream ?: primaryVideo
        ?: throw noPictureStream()
    val reader = openPacketReader(listOf(target))
    try {
        return FrameExtractor(this, target, reader, openDecoder(target, corruptData = corruptData))
    } catch (failure: Throwable) {
        reader.close()
        throw failure
    }
}

@Deprecated("Kept for callers compiled before decode existed.", level = DeprecationLevel.HIDDEN)
@Throws(FFmpegException::class)
public fun MediaSource.openFrameExtractor(stream: StreamInfo? = null): FrameExtractor = openFrameExtractor(stream, DecodeOptions())
