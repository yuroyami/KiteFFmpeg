@file:OptIn(KiteFFmpegLowLevelApi::class)

package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DecoderOptions
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException

/**
 * Reads media whose bytes may answer later, from an [AsyncMediaByteSource].
 *
 * A runtime owns one lane, which is the one place it runs codec work. The operations of the
 * handles it gave out take turns there, so the sources of one runtime wait for each other and the
 * sources of two runtimes do not wait for each other. On the JVM, Android and native the lane is a
 * thread. On the web it is a codec module of its own, apart from the one [MediaSource] uses.
 *
 * Create one with `FFmpeg.createAsyncRuntime()`, or on the web with
 * `KiteFFmpegWeb.loadAsyncRuntime`. Close it when every source is done: the close also closes
 * every source, reader, decoder, packet and frame that is still open.
 *
 * While one source waits for bytes, a second read, a seek, `reselect`, and the open and the close
 * of a source or a decoder of the same runtime wait too. A frame that [AsyncStreamDecoder.receive]
 * already returned does not: its planes are copied, its side data is read and it is closed at once.
 * On the web, nothing that touches only decoders, packets and frames waits, so decoding goes on
 * while the next packets load. On the JVM, Android and native, decoding waits for the read, because
 * the lane is one thread.
 */
public class AsyncMediaRuntime internal constructor(internal val lane: AsyncLane) : AsyncCloseable {

    /** What FFmpeg this runtime runs. On the web it describes the runtime's own codec module. */
    public val identity: FFmpegIdentity get() = lane.engine.identity

    /**
     * Opens media from [io]. The parameters mean what they mean in the byte-source
     * [MediaSource.open], and [nestedOpener] serves the other addresses the media names.
     *
     * The runtime owns [io] from this call on, also when the open fails or its caller is
     * cancelled, and closes it once. An object the runtime already holds is refused with
     * [IllegalArgumentException], and is not closed.
     */
    @Throws(FFmpegException::class, CancellationException::class)
    public suspend fun open(
        io: AsyncMediaByteSource,
        options: Map<String, String> = emptyMap(),
        interrupt: OpenInterrupt? = null,
        url: String? = null,
        mimeType: String? = null,
        nestedOpener: AsyncMediaByteOpener? = null,
    ): AsyncMediaSource = lane.open(io, options, interrupt, url, mimeType, nestedOpener)

    /**
     * Opens media from [io], reads what it says about itself, and closes it again: the suspending
     * form of [MediaSource.Companion.probe]. The parameters and the ownership of [io] are those of
     * [open]. A cancelled caller stops the probe.
     */
    @Throws(FFmpegException::class, CancellationException::class)
    public suspend fun probe(
        io: AsyncMediaByteSource,
        options: Map<String, String> = emptyMap(),
        interrupt: OpenInterrupt? = null,
        url: String? = null,
        mimeType: String? = null,
        nestedOpener: AsyncMediaByteOpener? = null,
    ): MediaProbe = open(io, options, interrupt, url, mimeType, nestedOpener).useAsync { it.info.toProbe() }

    /**
     * Stops every source, waits for the work in the lane, then closes every handle and source.
     * The runtime refuses every operation from this call on.
     */
    @Throws(Exception::class)
    override suspend fun close() {
        lane.close()
    }
}

/**
 * What a container says about itself, as one snapshot. It never changes: an operation that
 * changes the container publishes a new snapshot in [AsyncMediaSource.info].
 */
public class AsyncMediaInfo internal constructor(
    public val streams: List<StreamInfo>,
    public val durationMicros: Long?,
    public val durationOrigin: DurationOrigin?,
    public val formatName: String,
    public val metadata: Map<String, String>,
    public val chapters: List<Chapter>,
    public val matroska: MatroskaSegment?,
    public val programs: List<Program>,
    public val unusedOpenOptions: List<String>,
    public val bitrateBps: Long?,
    public val startTimeMicros: Long,
    public val isSeekable: Boolean,
    public val primaryVideo: StreamInfo?,
    public val primaryAudio: StreamInfo?,
)

/**
 * Reads [source] into a snapshot, with the lane held. What cannot change after the open comes
 * from [previous], so a refresh does not copy the chapters or the Matroska data again.
 */
internal fun captureInfo(source: MediaSource, previous: AsyncMediaInfo?): AsyncMediaInfo {
    val streams = source.streams
    val programs = source.programs
    val sameTracks = previous != null && previous.streams === streams && previous.programs === programs
    return AsyncMediaInfo(
        streams = streams,
        durationMicros = source.durationMicros,
        durationOrigin = source.durationOrigin,
        formatName = previous?.formatName ?: source.formatName,
        metadata = source.metadata,
        chapters = previous?.chapters ?: source.chapters,
        matroska = if (previous != null) previous.matroska else source.matroska,
        programs = programs,
        unusedOpenOptions = previous?.unusedOpenOptions ?: source.unusedOpenOptions,
        bitrateBps = source.bitrateBps,
        startTimeMicros = source.startTimeMicros,
        isSeekable = source.isSeekable,
        primaryVideo = if (sameTracks) previous.primaryVideo else source.primaryVideo,
        primaryAudio = if (sameTracks) previous.primaryAudio else source.primaryAudio,
    )
}

/**
 * An open container of an [AsyncMediaRuntime]. It is the suspending form of [MediaSource], and
 * its members mean what the members of the same name mean there.
 *
 * A caller that is cancelled while a read, a seek, a pause or a resume is in FFmpeg does what
 * [cancelRead] does (#284): a source that [recoversFromCancel] keeps its byte sources open and
 * reads again after a seek, and every other source stops for good, so that every later read fails
 * with [FFmpegError.Interrupted]. A caller cancelled while it still waits for the lane changes
 * nothing.
 */
public class AsyncMediaSource internal constructor(
    private val lane: AsyncLane,
    internal val input: AsyncInput,
    private val source: MediaSource,
) : AsyncCloseable {

    private val once = CloseOnce()

    // Read with the lane held, as the constructor runs there.
    @Volatile
    private var snapshot: AsyncMediaInfo = captureInfo(source, null)

    @Volatile
    private var policy: CorruptData = CorruptData.Skip

    /** Guards [skipped] and [forgotten]: a decode adds to the count while a reset can set it back. */
    private val countLock = SynchronizedObject()
    private var skipped: Long = 0L

    /** The damaged stretches [source] had counted when [resetCorruptDataSkipped] was last called. */
    private var forgotten: Long = 0L

    private val divergences = DivergenceRecorder()

    private fun requireOpen() {
        check(!input.closed) { "AsyncMediaSource is closed" }
    }

    /** The container as the last completed operation left it. */
    public val info: AsyncMediaInfo
        get() {
            requireOpen()
            return snapshot
        }

    /** What the reads, the decode flows and [extractFrame] do with damaged data. Change it with [setCorruptData]. */
    public val corruptData: CorruptData get() = policy

    /**
     * How many damaged packets and frames the decode flows of this source met, and how many
     * damaged stretches of the container its reads passed over.
     */
    public val corruptDataSkipped: Long
        get() = synchronized(countLock) { skipped + source.corruptDataSkipped - forgotten }

    /** Adds what the decoders counted since the last call to the count of this source. */
    private fun countDamage(tally: DamageTally, counted: Long) {
        val news = tally.news(counted)
        if (news != 0L) synchronized(countLock) { skipped += news }
    }

    /** Where a stream's first decoded frame disagreed with what the container declared. */
    public val streamDivergences: List<StreamDivergence> get() = divergences.found

    /** Publishes a new snapshot. Runs with the lane held. */
    internal fun refresh() {
        snapshot = captureInfo(source, snapshot)
    }

    /** Wraps [packet], which a read just returned. Runs with the lane held. */
    internal fun capturePacket(packet: Packet): AsyncPacket {
        try {
            val captured = AsyncPacket(lane, packet)
            // The packet reports a change once, and the snapshot follows the same change. No packet
            // reports that a playlist grew (#471).
            if (captured.changesContainer || source.durationMicros != snapshot.durationMicros) refresh()
            return captured
        } catch (failure: Throwable) {
            packet.close()
            throw failure
        }
    }

    /**
     * The frames of [stream], decoded in order. The collector owns each frame it is given.
     *
     * @param threadCount how many threads the decoder may use, as in [MediaSource.decodedFrames]
     */
    public fun decodedFrames(stream: StreamInfo, threadCount: Int = 0): Flow<AsyncFrame> = decodeStreams(listOf(stream), threadCount)

    @Deprecated("Kept for callers compiled before threadCount existed.", level = DeprecationLevel.HIDDEN)
    public fun decodedFrames(stream: StreamInfo): Flow<AsyncFrame> = decodedFrames(stream, 0)

    /**
     * The frames of [streams], decoded in container order. The collector owns each frame from the
     * moment its `emit` is called with it, and closes it. The flow holds the source's one read
     * position while it is collected, and gives the lane back before it hands over a frame.
     *
     * @param threadCount how many threads each decoder may use, as in [MediaSource.decodedFrames]
     */
    public fun decodeStreams(streams: List<StreamInfo>, threadCount: Int = 0): Flow<AsyncFrame> = AsyncDecodeFlow(this, streams, threadCount)

    @Deprecated("Kept for callers compiled before threadCount existed.", level = DeprecationLevel.HIDDEN)
    public fun decodeStreams(streams: List<StreamInfo>): Flow<AsyncFrame> = decodeStreams(streams, 0)

    /** The frames of [stream] as the other [decodedFrames] gives them, decoded as [decode] says. */
    public fun decodedFrames(stream: StreamInfo, decode: DecodeOptions): Flow<AsyncFrame> = decodeStreams(listOf(stream), decode)

    /** The frames of [streams] as the other [decodeStreams] gives them, decoded as [decode] says. */
    public fun decodeStreams(streams: List<StreamInfo>, decode: DecodeOptions): Flow<AsyncFrame> =
        AsyncDecodeFlow(this, streams, decode.threadCount)

    /** Collects the frames of [streams] into [collector]. */
    internal suspend fun decodeInto(streams: List<StreamInfo>, threadCount: Int, collector: FlowCollector<AsyncFrame>) {
        requireOpen()
        requireThreadCount(threadCount)
        require(streams.isNotEmpty()) { "Need at least one stream to read" }
        // Refused before any decoder exists, so a second decoder never replaces the first.
        require(streams.distinctBy { it.index }.size == streams.size) { "Duplicate stream indices" }
        val decoders = LinkedHashMap<Int, AsyncStreamDecoder>()
        val declared = streams.associateBy { it.index }
        val tally = DamageTally()
        fun countDamage() = countDamage(tally, decoders.values.sumOf { it.skippedNow })
        var reader: AsyncPacketReader? = null
        suspend fun deliver(decoder: AsyncStreamDecoder) {
            while (true) {
                val frame = decoder.receive() ?: break
                // Before the collector runs, which can set the count back (#457).
                countDamage()
                declared[decoder.stream.index]?.let { stream -> divergences.observe(stream) { frame.capturedInfo } }
                // Called directly, with no cancellation check between: the frame is the
                // collector's from here, also when the collector then throws.
                collector.emit(frame)
            }
        }
        try {
            streams.forEach { decoders[it.index] = openDecoder(it, threadCount, corruptData = policy) }
            val live = openPacketReader(streams).also { reader = it }
            while (true) {
                val packet = live.read()
                if (packet == null) {
                    for (decoder in decoders.values) {
                        // The drain signal can be refused like any packet.
                        while (!decoder.send(null)) deliver(decoder)
                        deliver(decoder)
                    }
                    return
                }
                packet.useAsync { held ->
                    val decoder = decoders[held.streamIndex]
                    if (decoder != null) {
                        // False means the decoder did not take it. Drain, then offer it again.
                        while (!decoder.send(held)) deliver(decoder)
                        deliver(decoder)
                    }
                }
                countDamage()
            }
        } finally {
            countDamage()
            withContext(NonCancellable) {
                try {
                    reader?.close()
                } catch (ignored: Throwable) {
                    // The decode's own outcome is the one the collector receives.
                }
                decoders.values.forEach { decoder ->
                    try {
                        decoder.close()
                    } catch (ignored: Throwable) {
                    }
                }
            }
        }
    }

    /** Moves the read position to the keyframe at or before [micros] on the content timeline. */
    @Throws(FFmpegException::class, CancellationException::class)
    public suspend fun seekMicros(micros: Long) {
        val streams = info.streams
        if (streams.isEmpty()) throw FFmpegException(FFmpegError.InvalidArgument(0, "cannot seek media with no streams"))
        openPacketReader(streams).useAsync { it.seek(micros, SeekDirection.Backward, null) }
    }

    /**
     * One frame of [stream], or of the primary video stream, for the time [atMicros], as [pick] says.
     * A thumbnail wants [FramePick.Shown], and the default answers the first frame that starts at or
     * after the time. Open an [AsyncFrameExtractor] with [openFrameExtractor] for many frames.
     * The caller owns the frame and closes it. A stream that cannot seek by time, such as raw
     * H.264, goes back to its first byte and decodes forward, as [MediaSource.extractFrame] does.
     *
     * @throws FFmpegException with [FFmpegError.StreamNotFound] when the media has no video stream,
     *   with [FFmpegError.EndOfFile] when [pick] is [FramePick.AtOrAfter] and [atMicros] is after the last
     *   picture, and when the seek or the decode fails
     */
    @Throws(FFmpegException::class, CancellationException::class)
    public suspend fun extractFrame(
        atMicros: Long,
        stream: StreamInfo? = null,
        pick: FramePick = FramePick.AtOrAfter,
        decode: DecodeOptions = DecodeOptions(),
    ): AsyncFrame {
        val target = stream ?: info.primaryVideo
            ?: throw noPictureStream()
        val startTimeMicros = info.startTimeMicros
        // A seek lands on a keyframe at or before its target. With only the target on, the C seek
        // checks that landing for a picture stream, so the walk starts there (#252).
        val landing = (atMicros - readerSeekBackoffMicros(target)).coerceAtLeast(0L)
        // A stream that cannot seek by time goes back to its first byte and decodes forward, as
        // MediaSource.extractFrame does (#253).
        val fromStart = try {
            openPacketReader(listOf(target)).useAsync { it.seek(landing, SeekDirection.Backward, null) }
            false
        } catch (refused: FFmpegException) {
            if (refused.error !is FFmpegError.SeekRefused) throw refused
            true
        }
        var reader: AsyncPacketReader? = null
        var decoder: AsyncStreamDecoder? = null
        try {
            val liveReader = openPacketReader(listOf(target)).also { reader = it }
            if (fromStart && liveReader.rewindToFirstByte() < 0) throw unseekableExtract(atMicros)
            val liveDecoder = openDecoder(target, FEW_THREADS, corruptData = policy).also { decoder = it }
            var walked = 0
            // The first frame whose time reaches the target, by the rule MediaSource.extractFrame
            // follows: counted from the first byte, an untimed frame's place gives its time, and
            // after a real seek an untimed frame is taken as it comes.
            suspend fun next(): AsyncFrame? {
                while (true) {
                    val frame = liveDecoder.receive() ?: return null
                    walked += 1
                    val time = frame.capturedPtsMicros?.let { it - startTimeMicros }
                        ?: (if (fromStart) untimedFrameMicros(walked - 1, target.video?.frameRate) else null)
                        ?: Long.MAX_VALUE
                    if (time >= atMicros) return frame
                    frame.close()
                }
            }
            while (true) {
                val packet = liveReader.read() ?: break
                val found = packet.useAsync { held ->
                    var hit: AsyncFrame? = null
                    while (hit == null && !liveDecoder.send(held)) hit = next()
                    hit ?: next()
                }
                if (found != null) return found
            }
            while (!liveDecoder.send(null)) next()?.let { return it }
            next()?.let { return it }
            throw noFrameAt(atMicros)
        } finally {
            decoder?.let { countDamage(DamageTally(), it.skippedNow) }
            withContext(NonCancellable) {
                try {
                    reader?.close()
                } finally {
                    decoder?.close()
                }
            }
        }
    }

    @Deprecated("Kept for callers compiled before pick and decode existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, CancellationException::class)
    public suspend fun extractFrame(atMicros: Long, stream: StreamInfo? = null): AsyncFrame =
        extractFrame(atMicros, stream, FramePick.AtOrAfter, DecodeOptions())

    /**
     * Opens an extractor for [stream], by default the primary video stream, that decodes as [decode]
     * says. It answers many times with one decoder, where [extractFrame] opens one for each frame, and it
     * holds the source's one packet reader until it closes.
     *
     * @throws FFmpegException with [FFmpegError.StreamNotFound] when the media has no video stream, and
     *   when the decoder cannot open
     */
    @Throws(FFmpegException::class, CancellationException::class)
    public suspend fun openFrameExtractor(stream: StreamInfo? = null, decode: DecodeOptions = DecodeOptions()): AsyncFrameExtractor =
        throw FFmpegException(FFmpegError.Unsupported(0, "AsyncFrameExtractor is declared and not built yet"))

    /** Opens the one packet reader this source can have at a time, for [streams]. */
    @KiteFFmpegLowLevelApi
    @Throws(FFmpegException::class, CancellationException::class)
    public suspend fun openPacketReader(streams: List<StreamInfo>): AsyncPacketReader {
        requireOpen()
        return lane.immediate(dispose = { it.handle.discard() }) {
            val reader = source.openPacketReader(streams)
            try {
                AsyncPacketReader(lane, this, reader)
            } catch (failure: Throwable) {
                reader.close()
                throw failure
            }
        }
    }

    /** Opens a decoder for [stream]. The parameters mean what they mean in [MediaSource.openDecoder]. */
    @KiteFFmpegLowLevelApi
    @Throws(FFmpegException::class, CancellationException::class)
    public suspend fun openDecoder(
        stream: StreamInfo,
        threadCount: Int = 0,
        lowDelay: Boolean = false,
        decoder: DecoderId? = null,
        options: DecoderOptions? = null,
        hardware: HardwareAccel? = null,
        corruptData: CorruptData = CorruptData.Skip,
        hardwareDevice: String? = null,
    ): AsyncStreamDecoder {
        requireOpen()
        return lane.immediate(dispose = { it.handle.discard() }) {
            val opened = source.openDecoder(stream, threadCount, lowDelay, decoder, options, hardware, corruptData, hardwareDevice)
            try {
                AsyncStreamDecoder(lane, opened)
            } catch (failure: Throwable) {
                opened.close()
                throw failure
            }
        }
    }

    /** Opens a subtitle decoder for [stream]. See [MediaSource.openSubtitleDecoder]. */
    @KiteFFmpegLowLevelApi
    @Throws(FFmpegException::class, CancellationException::class)
    public suspend fun openSubtitleDecoder(
        stream: StreamInfo,
        realTime: Boolean = false,
        characterSet: String? = null,
    ): AsyncSubtitleDecoder {
        requireOpen()
        return lane.immediate(dispose = { it.handle.discard() }) {
            val opened = source.openSubtitleDecoder(stream, realTime, characterSet)
            try {
                AsyncSubtitleDecoder(lane, opened)
            } catch (failure: Throwable) {
                opened.close()
                throw failure
            }
        }
    }

    @Deprecated("Kept for callers compiled before characterSet existed.", level = DeprecationLevel.HIDDEN)
    @KiteFFmpegLowLevelApi
    @Throws(FFmpegException::class, CancellationException::class)
    public suspend fun openSubtitleDecoder(stream: StreamInfo, realTime: Boolean = false): AsyncSubtitleDecoder =
        openSubtitleDecoder(stream, realTime, null)

    /** Asks a network source to pause. True when the source paused. See [MediaSource.pause]. */
    @Throws(FFmpegException::class, CancellationException::class)
    public suspend fun pause(): Boolean {
        requireOpen()
        return lane.demux(input) { lane.engine.pause(source) }
    }

    /** Lifts a pause. True when one was in effect. See [MediaSource.resume]. */
    @Throws(FFmpegException::class, CancellationException::class)
    public suspend fun resume(): Boolean {
        requireOpen()
        return lane.demux(input) { lane.engine.resume(source) }
    }

    /** Sets what the reads, the decode flows and the frame extractions started after this call do with damaged data. */
    @Throws(FFmpegException::class, CancellationException::class)
    public suspend fun setCorruptData(value: CorruptData) {
        requireOpen()
        policy = value
        source.corruptData = value
    }

    /** Sets [corruptDataSkipped] back to zero. */
    @Throws(FFmpegException::class, CancellationException::class)
    public suspend fun resetCorruptDataSkipped() {
        requireOpen()
        synchronized(countLock) {
            skipped = 0L
            forgotten = source.corruptDataSkipped
        }
    }

    /**
     * Stops this source for good. An operation of it that waits for bytes fails with
     * [FFmpegError.Interrupted], and so does every later one. Safe from any thread, and it does
     * not wait.
     */
    public fun interrupt() {
        if (input.closed) return
        lane.stop(input)
    }

    /** Whether reads can go on. See [MediaSource.readState]. Safe from any thread. */
    public val readState: ReadState
        get() = if (input.isStopped || input.closed) ReadState.Stopped else lane.engine.readState(input)

    /** True when [cancelRead] leaves this source able to read after a seek. See [MediaSource.recoversFromCancel]. */
    public val recoversFromCancel: Boolean get() = input.recovers

    /**
     * Cuts the read or seek in flight short, as [MediaSource.cancelRead] does. Safe from any
     * thread, and it does not wait. On a source that [recoversFromCancel], the byte source call in
     * flight is cancelled and the byte source stays open. A seek of such a source cuts a read that
     * waits for bytes first, so it never queues behind it.
     */
    public fun cancelRead() {
        if (input.closed) return
        lane.cut(input)
    }

    /**
     * Closes the container and every byte source it owns. An operation of this source that is in
     * FFmpeg is stopped first, and the close waits until it has unwound. The open packet reader
     * of the source closes with it. Packets and frames stay valid until their own close.
     */
    @Throws(Exception::class)
    override suspend fun close() {
        lane.enter()
        once.close { lane.closeSource(input) }
    }
}

/**
 * Implements [Flow] directly. The `flow` builder checks for cancellation before it passes a value
 * on, so a frame already decoded could be refused there and reach nobody.
 */
private class AsyncDecodeFlow(
    private val source: AsyncMediaSource,
    private val streams: List<StreamInfo>,
    private val threadCount: Int,
) : Flow<AsyncFrame> {
    override suspend fun collect(collector: FlowCollector<AsyncFrame>) {
        source.decodeInto(streams, threadCount, collector)
    }
}
