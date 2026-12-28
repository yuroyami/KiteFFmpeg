package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DecoderSkip
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.nonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.TimeSource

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
 *         val thumbnails = (0 until 100).map { index ->
 *             extractor.extract(index * 6_000_000L).use { it.encodeImage(CodecId.Mjpeg, ImageOptions(maxWidth = 160)) }
 *         }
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
    decode: DecodeOptions,
) : AutoCloseable {
    /** Held for one whole [extract], so a second one waits for it. */
    private val turn = Mutex()

    /** Held for every step of a call, so [close] waits for the step in flight. */
    private val lock = SynchronizedObject()
    private var closed = false

    /** What the decoder counted goes into the count of [source]. */
    private val tally = DamageTally()

    private val walk = Steps(decode)

    /** The frames decoded since the last seek. */
    internal val walked: Int get() = walk.walked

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
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun extract(
        atMicros: Long,
        pick: FramePick = FramePick.AtOrAfter,
        dispatcher: CoroutineDispatcher? = null,
    ): Frame = try {
        turn.withLock {
            requireOpen()
            offload(dispatcher, source, discard = Frame::close) { extractHere(atMicros, pick) }
        }
    } finally {
        // A close during the call left what the walk kept to it.
        if (synchronized(lock) { closed }) forget()
    }

    @Deprecated("Kept for callers compiled before pick and dispatcher existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public suspend fun extract(atMicros: Long): Frame = extract(atMicros, FramePick.AtOrAfter, null)

    /** [extract] on the calling thread. The caller holds [turn], or no one else has this extractor. */
    internal suspend fun extractHere(atMicros: Long, pick: FramePick): Frame = try {
        walk.extract(atMicros, pick)
    } catch (failure: Throwable) {
        nonCancellable { walk.lose() }
        throw failure
    }

    private fun requireOpen() = synchronized(lock) { check(!closed) { "FrameExtractor is closed" } }

    /** Closes what the walk keeps, unless a call runs, which then does it at its end. */
    private fun forget() {
        if (!turn.tryLock()) return
        try {
            withoutSuspending { walk.lose() }
        } finally {
            turn.unlock()
        }
    }

    /** Frees the decoder and the packet reader. A second call does nothing. */
    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            try {
                decoder.close()
            } finally {
                reader.close()
            }
        }
        forget()
    }

    /** The walk over [reader] and [decoder], one locked step at a time. No step suspends. */
    private inner class Steps(decode: DecodeOptions) :
        FrameWalk<Packet, Frame>(stream, skips = stream.type == MediaType.Video && decode.options?.skipFrame == null) {
        private var busySince = TimeSource.Monotonic.markNow()

        private inline fun <T> step(action: () -> T): T = synchronized(lock) {
            check(!closed) { "FrameExtractor is closed" }
            action()
        }

        /** A step of the decoder, which adds the damage that it met to the count of [source]. */
        private inline fun <T> counted(action: () -> T): T = step {
            try {
                action()
            } finally {
                source.corruptDataSkipped += tally.news(decoder.corruptDataSkipped)
            }
        }

        override suspend fun seek(micros: Long) = step { reader.seek(micros, SeekDirection.Backward, null) }
        override suspend fun rewindToFirstByte(): Int = step { reader.rewindToFirstByte() }
        override suspend fun read(): Packet? = step { reader.read() }
        override suspend fun send(packet: Packet?): Boolean = counted { decoder.send(packet) }
        override suspend fun receive(): Frame? = counted {
            decoder.receive()?.also { frame ->
                try {
                    source.noteDecoded(stream) { frame.info }
                } catch (failure: Throwable) {
                    frame.close()
                    throw failure
                }
            }
        }
        override suspend fun isDrained(): Boolean = step { decoder.isDrained }
        override suspend fun flush() = step {
            decoder.flush()
            tally.restarted()
        }
        override suspend fun setSkip(skip: DecoderSkip) = step { decoder.setSkipFrame(skip) }
        override suspend fun closePacket(packet: Packet) = packet.close()
        override suspend fun closeFrame(frame: Frame) = frame.close()
        override suspend fun copy(frame: Frame): Frame = frame.copy()
        override fun packetMicros(packet: Packet): Long? = packet.ptsMicros?.let { it - source.startTimeMicros }
        override fun decodeMicros(packet: Packet): Long? = packet.dtsMicros?.let { it - source.startTimeMicros }
        override fun isKeyPacket(packet: Packet): Boolean = packet.isKeyframe
        override fun viewOf(frame: Frame): VideoView? = frame.info.view
        override fun frameMicros(frame: Frame): Long? = frame.ptsMicros?.let { it - source.startTimeMicros }
        override fun isKeyFrame(frame: Frame): Boolean = frame.info.isKeyframe
        override val durationMicros: Long? get() = source.durationMicros

        // On the web a long walk is several steps, with turns of the event loop between them.
        override suspend fun breathe() {
            busySince = letEventsRun(busySince)
        }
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
@Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
public fun MediaSource.openFrameExtractor(stream: StreamInfo? = null, decode: DecodeOptions = DecodeOptions()): FrameExtractor {
    val target = stream ?: primaryVideo
        ?: throw noPictureStream()
    return openFrameExtractor(target, decode, decode.threadCount)
}

@OptIn(KiteFFmpegLowLevelApi::class)
private fun MediaSource.openFrameExtractor(target: StreamInfo, decode: DecodeOptions, threadCount: Int): FrameExtractor {
    val reader = openPacketReader(listOf(target))
    try {
        return FrameExtractor(this, target, reader, openDecoder(target, decode, threadCount, corruptData), decode)
    } catch (failure: Throwable) {
        reader.close()
        throw failure
    }
}

@Deprecated("Kept for callers compiled before decode existed.", level = DeprecationLevel.HIDDEN)
@Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
public fun MediaSource.openFrameExtractor(stream: StreamInfo? = null): FrameExtractor = openFrameExtractor(stream, DecodeOptions())

/** [MediaSource.extractFrame] of every backend: an extractor for one answer, on a few threads. */
internal suspend fun MediaSource.extractOnce(
    atMicros: Long,
    stream: StreamInfo?,
    pick: FramePick,
    decode: DecodeOptions,
    dispatcher: CoroutineDispatcher?,
): Frame {
    val target = stream ?: primaryVideo
        ?: throw noPictureStream()
    return offload(dispatcher, this, discard = Frame::close) {
        openFrameExtractor(target, decode, if (decode.threadCount == 0) FEW_THREADS else decode.threadCount).use {
            it.extractHere(atMicros, pick)
        }
    }
}
