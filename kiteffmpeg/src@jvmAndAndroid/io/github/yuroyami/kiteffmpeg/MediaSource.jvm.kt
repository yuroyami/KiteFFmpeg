package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.pairsFor
import io.github.yuroyami.kiteffmpeg.dsl.refuseSeekBreakingOptions
import io.github.yuroyami.kiteffmpeg.dsl.unusedOptions
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlin.coroutines.cancellation.CancellationException

public actual class MediaSource internal constructor(
    private var formatToken: Long,
    openStreams: List<StreamInfo>,
    public actual val formatName: String,
    metadata: Map<String, String>,
    public actual val startTimeMicros: Long,
    public actual val chapters: List<Chapter> = emptyList(),
    public actual val matroska: MatroskaSegment? = null,
    openPrograms: List<Program> = emptyList(),
    public actual val unusedOpenOptions: List<String> = emptyList(),
    /** Non-null exactly for custom-io opens: close then routes through the io close. */
    private val jniIo: JniByteIo? = null,
    /** The path or address this source was opened from, or null for a byte source; a sink compares it (#146). */
    internal val inputPath: String? = null,
    internal val tagDecoder: TagDecoder? = null,
    /** What the caller set for the pixels of a picture, or 0 for the defaults. */
    private val maxPicturePixels: Int = 0,
    public actual val streamGroups: List<StreamGroup> = emptyList(),
) : AutoCloseable {
    private val stateLock = Any()

    /** The stream and programme lists as reads change them (#151). Read only while the source is open. */
    internal val table: StreamTable = StreamTable(
        openStreams,
        openPrograms,
        readStamp = { Internals.fmtLayoutStamp(formatToken) },
        readCount = { Internals.fmtNbStreams(formatToken) },
        readEntry = { index -> readStreamEntry(formatToken, index, tagDecoder) },
        readPrograms = { streams -> readPrograms(formatToken, streams, tagDecoder) },
    )

    /** The length as reads change it (#471). Read only while the source is open. */
    internal val duration = LiveDuration({ Internals.fmtDuration(formatToken) }, { Internals.fmtDurationOrigin(formatToken) })

    public actual val durationMicros: Long? get() = duration.micros
    public actual val durationOrigin: DurationOrigin? get() = duration.origin
    public actual val streams: List<StreamInfo> get() = table.streams
    public actual val programs: List<Program> get() = table.programs
    private var demuxing = false
    private var readerActive = false

    /** The open reader, which [close] closes first (#448). Null while [openPacketReader] still makes it. */
    @KiteFFmpegLowLevelApi
    private var openReader: PacketReader? = null

    /** Whether a [pause] is in effect, so that [resume] reaches FFmpeg only to lift one. */
    private var paused = false

    /** What the open read, replaced by each read that brings new container tags (#135). */
    @Volatile
    private var tags: Map<String, String> = metadata

    public actual val metadata: Map<String, String> get() = tags

    /**
     * Lowers the tag changes the read just made raised, for the context and for stream
     * [streamIndex], replaces [metadata] when the container's changed, and answers the new sets, or
     * null when nothing changed (#135). An index of -1 lowers every stream's change and answers
     * none of them, which is how a decode flow, which hands out no packet to carry them, drops them.
     */
    internal fun takeTagChanges(context: Long, streamIndex: Int): TagChanges? {
        val changes = Internals.fmtTakeTagChanges(context, streamIndex)
        if (changes == 0) return null
        val container = if (changes and Internals.TAGS_CONTAINER != 0) {
            readMetadata(Internals.fmtMetadata(context), tagDecoder).also { tags = it }
        } else null
        val stream = if (changes and Internals.TAGS_STREAM != 0 && streamIndex >= 0) {
            val token = Internals.fmtStream(context, streamIndex)
            try {
                readMetadata(Internals.streamMetadata(token), tagDecoder)
            } finally {
                Internals.borrowedRelease(token, Internals.KIND_STREAM)
            }
        } else null
        return TagChanges(container, stream)
    }

    internal fun checkOpen(): Long = synchronized(stateLock) {
        check(formatToken != 0L) { "MediaSource is closed" }
        formatToken
    }

    internal fun toAbsoluteMicros(relativeMicros: Long): Long = relativeMicros.onClockFrom(startTimeMicros)

    /**
     * The exception for a read, seek or probe on this source that failed with [code]. When the
     * source reads a [MediaByteSource], the exception that source threw becomes the cause, because
     * FFmpeg itself only received an error code.
     */
    internal fun demuxFailure(code: Int): FFmpegException =
        FFmpegException(avError(code)).also { jniIo?.explain(it) }

    /** Where the demuxer stands, for the times of a stream that states none (#362). */
    private val cursor = CursorTime()

    /**
     * Starts one demuxer call. What a call that FFmpeg recovered from threw belongs to that call, so
     * it is no cause of a failure of this one (#535).
     */
    internal fun beginDemuxOperation() {
        jniIo?.forgetFailures()
    }

    private fun beginDemux(): Long = synchronized(stateLock) {
        check(formatToken != 0L) { "MediaSource is closed" }
        check(!demuxing) {
            "Another decode flow is already collecting on this MediaSource. The demuxer is a " +
                "single cursor. Use decodeStreams(listOf(a, b)) to read several streams in one pass."
        }
        check(!readerActive) {
            "A PacketReader is open on this MediaSource and owns the demuxer cursor. Close it " +
                "before using the batch decode API."
        }
        demuxing = true
        mender.startRead()
        formatToken
    }

    private fun endDemux() = synchronized(stateLock) {
        demuxing = false
        cursor.moved()
    }
    @OptIn(KiteFFmpegLowLevelApi::class)
    internal fun endPacketReader() = synchronized(stateLock) {
        readerActive = false
        openReader = null
        cursor.moved()
    }

    /**
     * Applies a live reader selection as one source-state transaction. The reader publishes its
     * matching Kotlin delivery map only after this returns, so a failed flag change can never make
     * it hand a caller an unrequested packet. Restore the previous FFmpeg flags before surfacing a
     * setup failure; JNI's discard setter is currently infallible for a live stream token, but the
     * rollback keeps that invariant true if the bridge later gains a fallible implementation.
     */
    internal fun applyPacketReaderSelection(selected: Set<Int>, previous: Set<Int>): Unit =
        synchronized(stateLock) {
            check(formatToken != 0L) { "MediaSource is closed" }
            check(readerActive) { "This MediaSource has no active PacketReader" }
            try {
                setStreamDiscardSelection(formatToken, selected)
            } catch (failure: Throwable) {
                try {
                    setStreamDiscardSelection(formatToken, previous)
                } catch (rollback: Throwable) {
                    failure.addSuppressed(rollback)
                }
                throw failure
            }
        }

    private fun setStreamDiscardSelection(context: Long, selected: Set<Int>) {
        val wanted = selected + mender.streams
        streams.forEach { info ->
            val stream = Internals.fmtStream(context, info.index)
            try {
                Internals.streamDiscard(stream, info.index !in wanted)
            } finally {
                Internals.borrowedRelease(stream, Internals.KIND_STREAM)
            }
        }
    }

    internal fun restoreStreamDiscardDefaults(): Unit = synchronized(stateLock) {
        val context = checkOpen()
        setStreamDiscardSelection(context, streams.mapTo(HashSet()) { it.index })
    }

    public actual val bitrateBps: Long? = Internals.fmtBitrate(formatToken).takeIf { it > 0L }

    public actual val isSeekable: Boolean = Internals.fmtIsSeekable(formatToken)
    public actual val primaryVideo: StreamInfo? get() = TrackSelector.Default.selectVideo(streams)
    public actual val primaryAudio: StreamInfo? get() = TrackSelector.Default.selectAudio(streams, programs, primaryVideo)

    @Volatile
    public actual var corruptData: CorruptData = CorruptData.Skip

    @Volatile
    public actual var corruptDataSkipped: Long = 0L
        internal set

    private val divergences = DivergenceRecorder()

    public actual val streamDivergences: List<StreamDivergence> get() = divergences.found

    /** Compares the first frame of [stream] with what the container declared. */
    internal actual fun noteDecoded(stream: StreamInfo, info: () -> FrameInfo): Unit = divergences.observe(stream, info)

    /**
     * The one place the batch flows decide about damaged data.
     *
     * Under [CorruptData.Fail] it throws; otherwise it counts the loss so a caller can tell a
     * clean decode from an incomplete one, which used to be impossible.
     */
    internal fun noteCorruptData(failure: () -> FFmpegException) {
        if (corruptData == CorruptData.Fail) throw failure()
        corruptDataSkipped++
    }

    /** The streams whose decoder refused something as damaged. */
    internal val refused: MutableSet<Int> = mutableSetOf()

    /** For [soundLayouts]. */
    internal var layoutsAtStart: LatestSoundLayouts? = null

    private val damaged = DamagedStretch()

    /** Whether the read that answered [code] is made again, after a damaged stretch that is then counted (#328). */
    internal fun readsOnAfter(code: Int): Boolean =
        damaged.readsOn(code, corruptData) { Internals.fmtReadProgress(formatToken) }.also { if (it) corruptDataSkipped++ }

    /** A read gave the packet behind [token]. */
    internal fun packetRead(token: Long) = damaged.passed {
        listOf(Internals.packetStreamIndex(token).toLong(), Internals.packetDts(token), Internals.packetPosition(token), Internals.packetSize(token).toLong())
    }

    /** The input was sought. */
    internal fun sought() {
        damaged.sought()
        mender.startRead()
        dropEarly()
    }

    /** How [mendClock] moves the times (#361). */
    private val mender = ClockMender()

    public actual fun decodedFrames(stream: StreamInfo, threadCount: Int): Flow<Frame> = decodeStreams(listOf(stream), threadCount)

    @Deprecated("Kept for callers compiled before threadCount existed.", level = DeprecationLevel.HIDDEN)
    public actual fun decodedFrames(stream: StreamInfo): Flow<Frame> = decodedFrames(stream, 0)

    @Deprecated("Kept for callers compiled before threadCount existed.", level = DeprecationLevel.HIDDEN)
    public actual fun decodeStreams(streams: List<StreamInfo>): Flow<Frame> = decodeStreams(streams, 0)

    public actual fun decodedFrames(stream: StreamInfo, decode: DecodeOptions): Flow<Frame> = decodeStreams(listOf(stream), decode)

    public actual fun decodeStreams(streams: List<StreamInfo>, threadCount: Int): Flow<Frame> =
        decodeFlow(streams) { DecodeOptions(threadCount = threadCount) }

    public actual fun decodeStreams(streams: List<StreamInfo>, decode: DecodeOptions): Flow<Frame> = decodeFlow(streams) { decode }

    private fun decodeFlow(streams: List<StreamInfo>, how: () -> DecodeOptions): Flow<Frame> = frameFlow {
        // A clone a cancelled collector cannot receive is closed by handOver (#199).
        demuxRouted(
            decode = streams,
            copy = emptyList(),
            onFrame = { handOver(it.copy()) },
            onPacket = { _, _ -> },
            how = how(),
        )
    }

    internal suspend fun demuxRouted(
        decode: List<StreamInfo>,
        copy: List<StreamInfo>,
        onFrame: suspend (Frame) -> Unit,
        onPacket: suspend (PacketHandle, StreamInfo) -> Unit,
        /** How the streams of [decode] decode (#514). */
        how: DecodeOptions = DecodeOptions(),
        /** Whether the time goes on where the input's clock starts again (#361), for a run that writes one output. */
        mendsClock: Boolean = false,
        /** Whether FFmpeg works out the presentation times that the container leaves out (#396). */
        fillsTimes: Boolean = false,
        /** Where the frames that the caller needs end, from the start of the content. A packet from there on may lack its key. */
        neededUntil: Long = Long.MAX_VALUE,
        onDecoding: (PacketHandle, StreamInfo) -> Unit = { _, _ -> },
    ) {
        val all = decode + copy
        require(all.isNotEmpty()) { "Need at least one stream to demux" }
        require(decode.all { it.type.isAv }) { "Only video/audio streams can be decoded" }
        // A stream can be decoded for one output and copied into another.
        for (streams in listOf(decode, copy)) require(streams.distinctBy { it.index }.size == streams.size) { "Duplicate stream indices" }
        all.forEach(::requireOwnStream)

        val context = beginDemux()
        val decoders = mutableListOf<DecoderState>()
        try {
            val copyByIndex = copy.associateBy { it.index }
            decode.forEach { stream ->
                decoders += DecoderState.open(context, stream, how.forOne(stream, decode), maxPicturePixels).also {
                    it.clock = cursor.clockFor(stream, startTimeMicros)
                    it.clearStart = ClearStart(neededUntil)
                }
            }
            val frame = FrameOps.acquire()
            if (fillsTimes) Internals.fmtGeneratePts(context)
            val clock = if (mendsClock && Internals.fmtClockRestarts(context)) ContinuousClock() else null
            val ahead = WaitingPackets(clock)
            try {
                withPacket { packet ->
                    try {
                        pump(context, decoders, copyByIndex, packet, frame, clock, ahead, onDecoding, onFrame, onPacket)
                    } catch (_: StopDemux) {
                        // The consumer reached a trim bound or found its requested frame.
                    }
                }
            } finally {
                ahead.free()
                frame.close()
            }
        } finally {
            // A decoder can fail while the requested set is still being opened. Keeping the
            // incrementally acquired owners outside the construction loop makes this single
            // cleanup cover both partial-open failure and the normal path.
            decoders.forEach(DecoderState::close)
            endDemux()
        }
    }

    /** What [lookAhead] read, which the next reads give first. */
    private val early = ArrayDeque<PacketHandle>()

    private fun dropEarly() {
        while (early.isNotEmpty()) early.removeFirst().free()
    }

    /** The read of [lookAhead]. */
    internal suspend fun readEarly(isDone: (PacketHandle, StreamInfo) -> Boolean) {
        val context = beginDemux()
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                beginDemuxOperation()
                val packet = allocatePacket().also(early::addLast)
                val rc = Internals.fmtReadFrame(context, packet.token)
                if (rc < 0) early.removeLast().free()
                if (rc == Internals.errorEof) return
                if (readsOnAfter(rc)) continue
                if (rc < 0) throw demuxFailure(rc)
                packetRead(packet.token)
                val index = Internals.packetStreamIndex(packet.token)
                table.afterRead(index)
                if (isDone(packet, streams[index])) return
            }
        } finally {
            // The cursor stays, because the next reads start with these packets.
            synchronized(stateLock) { demuxing = false }
        }
    }

    /** FFmpeg's answer to the next read into [packet]. */
    internal fun readFrame(context: Long, packet: Long): Int {
        val first = early.removeFirstOrNull() ?: return Internals.fmtReadFrame(context, packet)
        Internals.packetMoveRef(packet, first.token)
        first.free()
        return 0
    }

    private suspend fun pump(
        context: Long,
        decoders: List<DecoderState>,
        copyByIndex: Map<Int, StreamInfo>,
        scratch: PacketHandle,
        frame: Frame,
        clock: ContinuousClock?,
        ahead: WaitingPackets,
        onDecoding: (PacketHandle, StreamInfo) -> Unit,
        onFrame: suspend (Frame) -> Unit,
        onPacket: suspend (PacketHandle, StreamInfo) -> Unit,
    ) {
        val decoderByIndex = decoders.associateBy { it.stream.index }
        // Set when a callback has all it needs but a decoder can still hold some of it.
        var stopped: StopDemux? = null
        while (stopped == null) {
            currentCoroutineContext().ensureActive()
            // A packet that waited goes first, and is freed here. Any other one is read into [scratch].
            val waited = ahead.next()
            val handle = waited ?: scratch
            val packet = handle.token
            if (waited == null) {
                beginDemuxOperation()
                val rc = readFrame(context, packet)
                duration.refresh()
                if (rc == Internals.errorEof) if (ahead.end()) continue else break
                if (readsOnAfter(rc)) continue
                if (rc < 0) throw demuxFailure(rc)
                packetRead(packet)
                try {
                    // A stream FFmpeg adds here joins the list and is not decoded; the first packet a
                    // reader hands out later carries the news.
                    table.afterRead(Internals.packetStreamIndex(packet))
                    mendTimes(packet)
                    takeTagChanges(context, -1)
                } catch (failure: Throwable) {
                    Internals.packetUnref(packet)
                    throw failure
                }
            }
            val index = Internals.packetStreamIndex(packet)
            val decoder = decoderByIndex[index]
            val copyInfo = copyByIndex[index]
            try {
                if (waited == null && (decoder?.stream ?: copyInfo)?.let { ahead.takes(handle, it) } == true) continue
                if (decoder != null) onDecoding(handle, decoder.stream)
                if (clock != null) (decoder?.stream ?: copyInfo)?.let { handle.shift(clock.shiftFor(it, handle.dts, handle.duration)) }
                if (copyInfo != null) onPacket(handle, copyInfo)
                if (decoder != null) {
                    (clock ?: mender.clock)?.let { if (it.misplaces(decoder.stream, handle.pts, handle.dts)) handle.pts = FrameInfo.NOPTS }
                    val damaged = handle.isDamaged
                    if (damaged) noteCorruptData { damagedPacket(index) }
                    val start = decoder.clearStart
                    if (start.refusal == null) sendAndDrain(decoder, packet, damaged, frame, onFrame)
                    // A cover picture is one packet, and the PNG decoder gives it only at the end (#588).
                    if (decoder.stream.disposition.attachedPicture) sendAndDrain(decoder, 0L, false, frame, onFrame)
                    decoder.reportRoute()
                    if (start.refusal != null) {
                        start.leaveOut(this, handle, decoder.stream)
                        if (start.missed != null) break
                        // Nothing before the end is missing, so the caller can have the frames that the decoder still holds.
                        if (start.isOver) sendAndDrain(decoder, 0L, false, frame, onFrame)
                        if (copyByIndex.isEmpty() && decoders.all { it.clearStart.isOver }) break
                    }
                }
            } catch (stop: StopDemux) {
                if (!stop.drainsDecoders) throw stop
                stopped = stop
            } finally {
                if (waited == null) Internals.packetUnref(packet) else waited.free()
            }
        }
        val missed = decoders.firstNotNullOfOrNull { it.clearStart.missed }
        decoders.forEach {
            try {
                sendAndDrain(it, 0L, false, frame, onFrame)
            } catch (stop: StopDemux) {
                if (stopped == null && missed == null) throw stop
            }
            it.reportRoute()
        }
        missed?.let { throw it }
    }

    /**
     * [counted] is true when the damage of this packet is in the count already, so a packet that its
     * reader marked and its decoder refused counts once.
     */
    private suspend fun sendAndDrain(
        decoder: DecoderState,
        packet: Long,
        counted: Boolean,
        frame: Frame,
        onFrame: suspend (Frame) -> Unit,
    ) {
        while (true) {
            val rc = Internals.codecCtxSendPacket(decoder.context, packet)
            when (rc) {
                0, Internals.errorEof -> {
                    drain(decoder, frame, onFrame)
                    return
                }
                Internals.errorEagain -> drain(decoder, frame, onFrame)
                FFmpegError.KC_STILL_ENCRYPTED -> {
                    decoder.clearStart.refusal = FFmpegException(avError(rc))
                    return
                }
                else -> {
                    if (!Internals.codecCtxIsDamage(decoder.context, rc)) throw FFmpegException(avError(rc))
                    refused += decoder.stream.index
                    if (!counted) noteCorruptData { damagedData(avError(rc)) }
                    drain(decoder, frame, onFrame)
                    return
                }
            }
        }
    }

    private suspend fun drain(
        decoder: DecoderState,
        frame: Frame,
        onFrame: suspend (Frame) -> Unit,
    ) {
        while (true) {
            val rc = Internals.codecCtxReceiveFrame(decoder.context, frame.checkOpen())
            if (rc == Internals.errorEagain || rc == Internals.errorEof) return
            if (rc < 0) {
                if (!Internals.codecCtxIsDamage(decoder.context, rc)) throw FFmpegException(avError(rc))
                refused += decoder.stream.index
                // More pictures can wait behind a damaged one (#376).
                noteCorruptData { damagedData(avError(rc)) }
                continue
            }
            if (Internals.frameIsDamaged(frame.checkOpen())) noteCorruptData { damagedFrame(decoder.stream.index) }
            Internals.frameUseBestEffort(frame.checkOpen())
            decoder.stream.video?.containerPixelShape?.let {
                check0(Internals.frameSetSar(frame.checkOpen(), it), "the sample aspect ratio of a frame")
            }
            fun wrapped(): Frame =
                FrameOps.wrap(frame.checkOpen(), decoder.stream.index, decoder.stream.type, decoder.stream.timeBase)
            var callbackFrame = wrapped()
            decoder.clock?.timeFor(callbackFrame.info)?.let { time ->
                // A second view of the same frame: a view keeps the info it read, and closing it
                // would drop the pixels.
                Internals.frameSetPts(frame.checkOpen(), time)
                callbackFrame = wrapped()
            }
            // First frame of this stream only; the recorder short-circuits before info is read.
            divergences.observe(decoder.stream) { callbackFrame.info }
            try {
                onFrame(callbackFrame)
            } finally {
                callbackFrame.close()
            }
        }
    }

    @Deprecated("Kept for callers compiled before dispatcher existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public actual suspend fun seekMicros(micros: Long): Unit = seekMicros(micros, null)

    @Throws(FFmpegException::class, IllegalStateException::class, CancellationException::class)
    public actual suspend fun seekMicros(micros: Long, dispatcher: CoroutineDispatcher?): Unit = offload(dispatcher, this) {
        val rc = seekResult(micros)
        if (rc < 0) throw demuxFailure(rc)
    }

    /** Moves the cursor to the stream's first byte (#253): FFmpeg's answer, negative when it cannot. */
    private fun rewindToFirstByte(): Int = synchronized(stateLock) {
        check(formatToken != 0L) { "MediaSource is closed" }
        beginDemuxOperation()
        Internals.fmtSeekFile(formatToken, -1, 0L, 0L, 0L, AVSEEK_FLAG_BYTE).also {
            damaged.sought()
            if (it >= 0) {
                cursor.rewound()
                dropEarly()
            }
        }
    }

    internal actual fun indexCount(streamIndex: Int): Int = whileOpen { Internals.fmtIndexCount(formatToken, streamIndex) }

    internal actual fun protectionInfo(streamIndex: Int): ByteArray? = whileOpen { Internals.fmtProtectionInfo(formatToken, streamIndex) }

    /** The bytes of the input, or null when it does not say. */
    internal fun size(): Long? = whileOpen { Internals.fmtSize(formatToken) }.takeIf { it >= 0 }

    internal actual fun nextKeyframe(streamIndex: Int, from: Int, into: LongArray): Int =
        whileOpen { Internals.fmtNextKeyframe(formatToken, streamIndex, from, into) }

    internal actual fun readAt(position: Long, size: Int): ByteArray = whileOpen { Internals.fmtReadAt(formatToken, position, size) }

    private inline fun <T> whileOpen(block: () -> T): T = synchronized(stateLock) {
        check(formatToken != 0L) { "MediaSource is closed" }
        block()
    }

    internal fun generatePts(): Unit = synchronized(stateLock) {
        check(formatToken != 0L) { "MediaSource is closed" }
        Internals.fmtGeneratePts(formatToken)
    }

    /**
     * [seekMicros], or a return to the first byte when the stream has no way to seek by time, as raw
     * H.264 has none (#362). Answers whether it landed by time.
     */
    internal fun seekOrRewind(micros: Long, reference: Int = -1): Boolean {
        val rc = seekResult(micros, reference)
        if (rc == FFmpegError.KC_SEEK_REFUSED && rewindToFirstByte() >= 0) return false
        if (rc < 0) throw demuxFailure(rc)
        // The seek read packets, which can tell what a stream is that said nothing at the open (#590).
        synchronized(stateLock) {
            check(formatToken != 0L) { "MediaSource is closed" }
            table.settleRead()
        }
        return true
    }

    /** [seekMicros] without the throw: FFmpeg's answer, negative on a failure. */
    private fun seekResult(micros: Long, reference: Int = -1): Int {
        // The native seek runs while stateLock is held: releasing it after the token read would
        // let a concurrent close() free the format context mid-seek. A close arriving during the
        // seek now blocks until the seek returns, which is the safe ordering.
        synchronized(stateLock) {
            check(formatToken != 0L) { "MediaSource is closed" }
            check(!demuxing) { "Cannot seek while a decode flow is collecting: the demuxer cursor is shared" }
            check(!readerActive) {
                "Cannot seek this MediaSource while a PacketReader is open: the reader owns the " +
                    "demuxer cursor. Use PacketReader.seek instead."
            }
            beginDemuxOperation()
            return Internals.fmtSeekMicros(formatToken, reference, toAbsoluteMicros(micros)).also {
                damaged.sought()
                if (it >= 0) dropEarly()
                cursor.sought(micros)
                duration.refresh()
            }
        }
    }

    internal fun <T> withCodecParameters(stream: StreamInfo, block: (streamToken: Long, parameters: Long) -> T): T {
        // Before the index is trusted, not after. This is the entry point addCopyStream uses, so
        // without the check a StreamInfo from a DIFFERENT source resolved to whatever lives at the
        // same index here, and the remux wrote these codec parameters under the other file's time
        // base. Native canonicalizes in codecparOf; this half was missed.
        requireOwnStream(stream)
        return synchronized(stateLock) {
            val streamToken = Internals.fmtStream(checkOpen(), stream.index)
            var parameters = 0L
            try {
                parameters = Internals.streamCodecPar(streamToken)
                block(streamToken, parameters)
            } finally {
                if (parameters != 0L) Internals.borrowedRelease(parameters, Internals.KIND_CODEC_PAR)
                Internals.borrowedRelease(streamToken, Internals.KIND_STREAM)
            }
        }
    }

    @Deprecated("Kept for callers compiled before pick, decode and dispatcher existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class, CancellationException::class)
    public actual suspend fun extractFrame(atMicros: Long, stream: StreamInfo?): Frame =
        extractFrame(atMicros, stream, FramePick.AtOrAfter, DecodeOptions(), null)

    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class, CancellationException::class)
    public actual suspend fun extractFrame(
        atMicros: Long,
        stream: StreamInfo?,
        pick: FramePick,
        decode: DecodeOptions,
        dispatcher: CoroutineDispatcher?,
    ): Frame = extractOnce(atMicros, stream, pick, decode, dispatcher)

    @KiteFFmpegLowLevelApi
    @Throws(IllegalArgumentException::class, IllegalStateException::class)
    public actual fun mendClock(streams: List<StreamInfo>): Unit = synchronized(stateLock) {
        check(formatToken != 0L) { "MediaSource is closed" }
        check(!demuxing && !readerActive) { "mendClock comes before a read of this MediaSource, and one is going on" }
        val chosen = if (streams.isEmpty()) emptySet() else canonicalPacketSelection(table, streams).keys
        mender.choose(if (Internals.fmtClockRestarts(formatToken)) chosen else emptySet())
    }

    /** Moves the packet that a read gave, of a stream that the table lists by now, as [mendClock] asked. */
    internal fun mendTimes(token: Long) {
        if (!mender.isOn) return
        val by = mender.shiftFor(this.streams.getOrNull(Internals.packetStreamIndex(token)), Internals.packetDts(token), Internals.packetDuration(token))
        if (by == 0L) return
        val pts = Internals.packetPts(token)
        val dts = Internals.packetDts(token)
        if (pts != FrameInfo.NOPTS) Internals.packetSetPts(token, pts + by)
        if (dts != FrameInfo.NOPTS) Internals.packetSetDts(token, dts + by)
    }

    @KiteFFmpegLowLevelApi
    @Throws(IllegalArgumentException::class, IllegalStateException::class)
    public actual fun openPacketReader(streams: List<StreamInfo>): PacketReader {
        val selection = canonicalPacketSelection(table, streams)
        val context = synchronized(stateLock) {
            check(formatToken != 0L) { "MediaSource is closed" }
            check(!demuxing) { "A decode flow is collecting on this MediaSource" }
            check(!readerActive) { "A PacketReader is already open on this MediaSource" }
            readerActive = true
            mender.startRead()
            formatToken
        }
        try {
            applyPacketReaderSelection(
                selected = selection.keys,
                previous = this.streams.mapTo(HashSet()) { it.index },
            )
            return PacketReader(this, context, selection).also { reader -> synchronized(stateLock) { openReader = reader } }
        } catch (error: Throwable) {
            try {
                restoreStreamDiscardDefaults()
            } catch (cleanup: Throwable) {
                error.addSuppressed(cleanup)
            } finally {
                // A failed restoration must not permanently strand the source in reader-active
                // state or replace the setup failure the caller actually needs to diagnose.
                endPacketReader()
            }
            throw error
        }
    }

    @KiteFFmpegLowLevelApi
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public actual fun openDecoder(
        stream: StreamInfo,
        threadCount: Int,
        lowDelay: Boolean,
        decoder: DecoderId?,
        options: io.github.yuroyami.kiteffmpeg.dsl.DecoderOptions?,
        hardware: HardwareAccel?,
        corruptData: CorruptData,
        hardwareDevice: String?,
    ): StreamDecoder {
        require(stream.type.isAv) { "Only video and audio streams can be decoded, got ${stream.type}" }
        requireHardwareFor(hardwareDevice, hardware)
        requireOwnStream(stream)
        return synchronized(stateLock) {
            withLoggedReason {
                StreamDecoder.open(
                    checkOpen(), stream, threadCount, lowDelay, decoder, options, hardware, corruptData, hardwareDevice, maxPicturePixels,
                )
            }
        }
    }

    /**
     * Canonicalizes a caller-supplied [StreamInfo] against this source's own table; StreamInfo has
     * a public constructor and is therefore forgeable. Same rule as native, including the entries a
     * later reading replaced (#151).
     */
    private fun requireOwnStream(supplied: StreamInfo) = table.requireOwn(supplied)

    /**
     * A converter from the text subtitle [stream] into [codec], which writes the output stream's
     * parameters into the codecpar behind [outParameters]; see [MediaSink.addSubtitleConversion].
     */
    internal fun openSubtitleConverter(stream: StreamInfo, codec: CodecId, characterSet: String?, outParameters: Long): Long {
        requireOwnStream(stream)
        return synchronized(stateLock) {
            withLoggedReason {
                try {
                    Internals.subtitleConverterOpen(checkOpen(), stream.index, codec.name, characterSet, outParameters)
                } catch (failure: FFmpegException) {
                    throw subtitleConversionFailure(failure.error.code, stream, codec, characterSet) { failure.error }
                }
            }
        }
    }

    @Deprecated("Kept for callers compiled before realTime existed.", level = DeprecationLevel.HIDDEN)
    @KiteFFmpegLowLevelApi
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public actual fun openSubtitleDecoder(stream: StreamInfo): SubtitleDecoder = openSubtitleDecoder(stream, false, null)

    @Deprecated("Kept for callers compiled before characterSet existed.", level = DeprecationLevel.HIDDEN)
    @KiteFFmpegLowLevelApi
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public actual fun openSubtitleDecoder(stream: StreamInfo, realTime: Boolean): SubtitleDecoder =
        openSubtitleDecoder(stream, realTime, null)

    @KiteFFmpegLowLevelApi
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public actual fun openSubtitleDecoder(stream: StreamInfo, realTime: Boolean, characterSet: String?): SubtitleDecoder {
        require(stream.type == MediaType.Subtitle) { "Only subtitle streams can be decoded here, got ${stream.type}" }
        requireOwnStream(stream)
        return synchronized(stateLock) {
            val context = withLoggedReason {
                try {
                    Internals.subtitleDecoderOpen(checkOpen(), stream.index, realTime, characterSet, maxPicturePixels)
                } catch (failure: FFmpegException) {
                    throw FFmpegException(failure.error.about(characterSet))
                }
            }
            SubtitleDecoder(stream, context)
        }
    }


    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun pause(): Boolean = synchronized(stateLock) {
        beginDemuxOperation()
        val rc = Internals.fmtReadPause(checkOpen())
        if (rc < 0) throw demuxFailure(rc)
        if (rc == 1) paused = true
        rc == 1
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun resume(): Boolean = synchronized(stateLock) {
        val token = checkOpen()
        if (!paused) return@synchronized false
        beginDemuxOperation()
        val rc = Internals.fmtReadPlay(token)
        if (rc < 0) throw demuxFailure(rc)
        paused = false
        true
    }

    /**
     * Guards [interruptToken] alone. Never stateLock: the whole point of [interrupt] is reaching
     * a context another thread is blocked on while holding stateLock.
     */
    private val interruptLock = Any()
    private var interruptToken: Long = formatToken

    public actual fun interrupt() {
        /* A close clears interruptToken under interruptLock before it frees the context, so it
           waits for an interrupt in flight, and an interrupt after close does nothing instead of
           failing on the zeroed token (#255). */
        synchronized(interruptLock) {
            if (interruptToken != 0L) Internals.fmtInterrupt(interruptToken)
        }
        // The flag first, so the read or the open that the byte source then lets go finds it (#380).
        jniIo?.cancelWaits()
    }

    public actual val readState: ReadState
        get() = synchronized(interruptLock) {
            if (interruptToken == 0L) ReadState.Stopped else readStateOf(Internals.fmtReadState(interruptToken))
        }

    public actual val recoversFromCancel: Boolean = recoversFromCancel(formatName, isSeekable, durationMicros)

    public actual fun cancelRead() {
        if (recoversFromCancel) cutRead() else interrupt()
    }

    /* The cut, whatever the demuxer (#284). The cell moves first, so the read the byte source
       then lets go finds it cut. */
    internal actual fun cutRead() {
        synchronized(interruptLock) {
            if (interruptToken != 0L) Internals.fmtCut(interruptToken)
        }
        jniIo?.cancelWaits()
    }

    init {
        jniIo?.opened { readState != ReadState.Ready }
    }

    /** What [releaseAtClose] registered, run after [close] frees the context. */
    @Volatile
    private var releases: List<() -> Unit> = emptyList()

    internal actual fun releaseAtClose(release: () -> Unit) {
        releases = releases + release
    }

    @OptIn(KiteFFmpegLowLevelApi::class)
    actual override fun close() {
        // Every step runs whichever one throws: a throwing byte source close used to skip the
        // releases after it, such as the open's interrupt cell (#112).
        val failures = CloseFailures()
        // The reader goes first, and without stateLock, which its own close takes after its lock.
        failures.run { synchronized(stateLock) { openReader }?.close() }
        val context = synchronized(stateLock) {
            if (formatToken == 0L) return
            check(!readerActive) {
                "Cannot close MediaSource while another thread opens a PacketReader on it."
            }
            check(!demuxing) {
                "Cannot close MediaSource while a decode flow is collecting. Cancel or finish collection first."
            }
            formatToken.also { formatToken = 0L }
        }
        synchronized(interruptLock) { interruptToken = 0L }
        failures.run(::dropEarly)
        jniIo?.closing()
        if (jniIo != null) {
            failures.run { Internals.fmtCloseInputIo(context) }
            failures.run { jniIo.closeSource() }
        } else {
            failures.run { Internals.fmtCloseInput(context) }
        }
        releases.forEach { release -> failures.run(release) }
        failures.rethrow()
    }

    public actual companion object {
        @Throws(FFmpegException::class)
        public actual fun open(path: String): MediaSource {
            Internals.requireCompatible()
            return withLoggedReason { openMediaSource(path) }
        }

        @Throws(FFmpegException::class)
        public actual fun open(
            path: String,
            options: Map<String, String>,
            interrupt: OpenInterrupt?,
        ): MediaSource {
            Internals.requireCompatible()
            refuseSeekBreakingOptions(options)
            return openUnder(interrupt, Internals::interruptNew, { Internals.interruptRaise(it) }, { Internals.interruptFree(it) }) { cell ->
                withLoggedReason { openMediaSource(path, options, cell ?: 0L) }
            }
        }

        @Throws(FFmpegException::class)
        public actual fun open(
            io: MediaByteSource,
            options: Map<String, String>,
            interrupt: OpenInterrupt?,
            url: String?,
            mimeType: String?,
            nestedOpener: MediaByteOpener?,
        ): MediaSource = openOwning(io) { handOver ->
            Internals.requireCompatible()
            refuseSeekBreakingOptions(options)
            val waits = ByteWaits(io, nestedOpener) { interrupt?.isInterrupted == true }
            openUnder(interrupt, Internals::interruptNew, { Internals.interruptRaise(it) }, { Internals.interruptFree(it) }, waits) { cell ->
                withLoggedReason { openMediaSourceIo(handOver(), options, cell ?: 0L, url, mimeType, nestedOpener != null, waits) }
            }
        }

        @Deprecated("Use the overload with url, mimeType and nestedOpener.", level = DeprecationLevel.HIDDEN)
        @Throws(FFmpegException::class)
        public actual fun open(
            io: MediaByteSource,
            options: Map<String, String>,
            interrupt: OpenInterrupt?,
        ): MediaSource = open(io, options, interrupt, url = null, mimeType = null, nestedOpener = null)

    }
}

private class DecoderState(val stream: StreamInfo, var context: Long, private val report: RouteReport? = null) {
    /** What dates the frames that state no time, or null when nothing does. */
    var clock: UntimedClock? = null

    /** What is missing of this stream when a packet of it needs a key that nobody gave. */
    lateinit var clearStart: ClearStart

    /** Logs which decoder of the AV1 route runs, once it is known (#288). */
    fun reportRoute() {
        if (report != null && context != 0L) report.observe(Internals.codecCtxRouteState(context))
    }

    fun close() {
        val owned = context
        if (owned == 0L) return
        context = 0L
        Internals.codecCtxFree(owned)
    }

    companion object {
        /**
         * Opens the decoder of [stream] as [decode] says; see [openByRoute]. An AV1 stream takes the AV1
         * route, which falls back when no hardware picture comes (#288).
         */
        fun open(format: Long, stream: StreamInfo, decode: DecodeOptions, maxPixels: Int): DecoderState =
            openByRoute(stream, decode) { route -> withLoggedReason { openLogged(format, stream, decode, route, maxPixels) } }

        private fun openLogged(format: Long, stream: StreamInfo, decode: DecodeOptions, route: HardwareVideoRoute?, maxPixels: Int): DecoderState {
            val streamToken = Internals.fmtStream(format, stream.index)
            var parameters = 0L
            var codec = 0L
            try {
                parameters = Internals.streamCodecPar(streamToken)
                val codecId = Internals.codecParId(parameters)
                val par = parameters
                val configure: (Long) -> Unit = { context ->
                    check0(Internals.codecCtxFromPar(context, par), "avcodec_parameters_to_context")
                    check0(Internals.codecCtxLimitPictures(context, maxPixels), "the limit of a picture")
                    stream.packetTimeBaseOption?.let { check0(Internals.codecCtxSetOpt(context, "pkt_timebase", it), "av_opt_set ('pkt_timebase')") }
                    Internals.codecCtxSetThreads(context, decode.threadCount, stream.type == MediaType.Video)
                    decode.options.pairsFor(stream, (route as? HardwareVideoRoute.Accel)?.accel, (route as? HardwareVideoRoute.Named)?.decoder ?: decode.decoder).forEach { (key, value) ->
                        check0(Internals.codecCtxSetOpt(context, key, value), "av_opt_set ('$key')")
                    }
                }
                val accelRoute = (route as? HardwareVideoRoute.Accel)?.accel
                if (accelRoute != null && Av1Route.applies(stream, accelRoute, decoder = null)) {
                    val routed = openAv1Route(accelRoute, decode.hardwareDevice, configure)
                    if (routed != 0L) return DecoderState(stream, routed, RouteReport(stream, accelRoute))
                }
                val named = (route as? HardwareVideoRoute.Named)?.decoder ?: decode.decoder
                codec = if (named == null) Internals.findDecoderById(codecId) else Internals.findDecoderByName(named.name)
                if (codec == 0L) {
                    throw FFmpegException(
                        FFmpegError.DecoderNotFound(0, decoderNotFoundMessage(stream.codec, requested = named)),
                    )
                }
                val context = Internals.codecCtxAlloc(codec)
                try {
                    configure(context)
                    accelRoute?.let { attachHardware(context, it, decode.hardwareDevice) }
                    check0(Internals.codecCtxOpen(context, codec), "avcodec_open2")
                    return DecoderState(stream, context)
                } catch (error: Throwable) {
                    Internals.codecCtxFree(context)
                    throw error
                }
            } finally {
                if (codec != 0L) Internals.codecRelease(codec)
                if (parameters != 0L) Internals.borrowedRelease(parameters, Internals.KIND_CODEC_PAR)
                Internals.borrowedRelease(streamToken, Internals.KIND_STREAM)
            }
        }
    }
}

private fun openMediaSource(
    path: String,
    options: Map<String, String> = emptyMap(),
    interruptToken: Long = 0L,
): MediaSource {
    val unusedKeys = arrayOfNulls<String>(1)
    val context = Internals.fmtOpenInput2(
        path,
        options.keys.toTypedArray().takeIf { it.isNotEmpty() },
        options.values.toTypedArray().takeIf { it.isNotEmpty() },
        unusedKeys,
        interruptToken,
    )
    try {
        return assembleMediaSource(context, options, unusedKeys, inputPath = path)
    } catch (error: Throwable) {
        Internals.fmtCloseInput(context)
        throw error
    }
}

/**
 * The [MediaSource] over the open [context], after FFmpeg found its stream info. The caller closes
 * [context] when this throws. [unusedKeys] holds in slot 0 the keys of [options] that the open did not
 * use, as one unit-separated string.
 */
private fun assembleMediaSource(
    context: Long,
    options: Map<String, String>,
    unusedKeys: Array<String?>,
    jniIo: JniByteIo? = null,
    inputPath: String? = null,
): MediaSource {
    check0(Internals.fmtFindStreamInfo(context, options.maxPicturePixels), "avformat_find_stream_info")
    forgetOpenTagChanges(context)
    val streams = buildStreams(context, options.tagDecoder)
    return MediaSource(
        formatToken = context,
        openStreams = streams,
        formatName = Internals.fmtInputName(context).ifEmpty { "unknown" },
        metadata = readMetadata(Internals.fmtMetadata(context), options.tagDecoder),
        startTimeMicros = Internals.fmtStartTime(context),
        chapters = readChapters(context, options.tagDecoder),
        matroska = MatroskaReader.read(Internals.fmtInputName(context)) { Internals.fmtExportedBytes(context, it) },
        openPrograms = readPrograms(context, streams, options.tagDecoder),
        unusedOpenOptions = unusedOptions(options, unusedKeys[0]?.takeIf { it.isNotEmpty() }?.split('\u001f') ?: emptyList()),
        jniIo = jniIo,
        inputPath = inputPath,
        tagDecoder = options.tagDecoder,
        maxPicturePixels = options.maxPicturePixels,
        streamGroups = streamGroupsOf(Internals.fmtStreamGroups(context)),
    )
}

/** The custom AVIO open. The JNI bridge holds global refs to [JniByteIo] until the paired
 *  close, so the adapter object outlives any Kotlin-side reference by construction. */
private fun openMediaSourceIo(
    io: MediaByteSource,
    options: Map<String, String>,
    interruptToken: Long,
    url: String?,
    mimeType: String?,
    hasOpener: Boolean,
    waits: ByteWaits,
): MediaSource {
    val nested = if (hasOpener) JniByteOpener(waits) else null
    val adapter = JniByteIo(io, nested, waits)
    val unusedKeys = arrayOfNulls<String>(1)
    // Ownership of the byte source transfers here, at the adapter, so the open ITSELF has to sit
    // inside a scope that closes it. A throw from fmtOpenInputIo escaped before the try below
    // began and left the caller's source open for ever.
    val context = try {
        if (nested != null && !Internals.fmtNestedIoAvailable()) throw nestedOpenerNeedsPatchedFFmpeg()
        Internals.fmtOpenInputIo(
            adapter,
            io.seekable,
            io.size ?: -1L,
            url,
            io.openedLocation(),
            mimeType,
            nested,
            options.keys.toTypedArray().takeIf { it.isNotEmpty() },
            options.values.toTypedArray().takeIf { it.isNotEmpty() },
            unusedKeys,
            interruptToken,
        )
    } catch (error: Throwable) {
        if (error is FFmpegException) adapter.explain(error)
        closeOnto(error) { adapter.closeSource() }
        throw error
    }
    try {
        return assembleMediaSource(context, options, unusedKeys, jniIo = adapter)
    } catch (error: Throwable) {
        if (error is FFmpegException) adapter.explain(error)
        closeOnto(error) { Internals.fmtCloseInputIo(context) }
        closeOnto(error) { adapter.closeSource() }
        throw error
    }
}

/**
 * Runs one cleanup step of a failed open. The open's failure stays the one the caller sees, and a
 * step that throws too rides on it as suppressed, so a byte source whose close throws no longer
 * hides why the open failed (#243).
 */
private inline fun closeOnto(failure: Throwable, step: () -> Unit) {
    try {
        step()
    } catch (closeFailure: Throwable) {
        failure.addSuppressed(closeFailure)
    }
}

/** The chapter table, bounds already in microseconds from the C side. */
private fun readChapters(format: Long, tagDecoder: TagDecoder?): List<Chapter> {
    val count = Internals.fmtChapterCount(format)
    if (count <= 0) return emptyList()
    val fields = LongArray(3)
    return buildList {
        for (index in 0 until count) {
            if (Internals.fmtChapterGet(format, index, fields) < 0) continue
            val dict = Internals.fmtChapterMetadata(format, index)
            add(Chapter(fields[0], fields[1], fields[2], readMetadata(dict, tagDecoder)))
        }
    }
}

/** The programme table (#148), against the [streams] this source lists. */
private fun readPrograms(format: Long, streams: List<StreamInfo>, tagDecoder: TagDecoder?): List<Program> {
    val count = Internals.fmtProgramCount(format)
    if (count <= 0) return emptyList()
    val known = streams.mapTo(HashSet()) { it.index }
    val fields = IntArray(3)
    return buildList {
        for (index in 0 until count) {
            if (Internals.fmtProgramGet(format, index, fields) < 0) continue
            val indexes = (0 until fields[2]).map { Internals.fmtProgramStream(format, index, it) }.filter { it >= 0 }
            add(programOf(fields[0], fields[1], indexes, readMetadata(Internals.fmtProgramMetadata(format, index), tagDecoder), known))
        }
    }
}

private fun buildStreams(format: Long, tagDecoder: TagDecoder?): List<StreamInfo> =
    List(Internals.fmtNbStreams(format)) { index -> readStreamEntry(format, index, tagDecoder) }

/** The entry of the stream at [index], as the open reads it and as a read reads a stream it added (#151). */
internal fun readStreamEntry(format: Long, index: Int, tagDecoder: TagDecoder?): StreamInfo {
    val stream = Internals.fmtStream(format, index)
    var parameters = 0L
    try {
        parameters = Internals.streamCodecPar(stream)
        val type = when (Internals.codecParType(parameters)) {
            Internals.mediaTypeVideo -> MediaType.Video
            Internals.mediaTypeAudio -> MediaType.Audio
            Internals.mediaTypeSubtitle -> MediaType.Subtitle
            Internals.mediaTypeData -> MediaType.Data
            Internals.mediaTypeAttachment -> MediaType.Attachment
            else -> MediaType.Unknown
        }
        val timeBase = Internals.streamTimeBase(stream)
        val codecId = Internals.codecParId(parameters)
        val codecName = Internals.codecIdName(codecId)
        val containerShape = Internals.streamSampleAspectRatio(stream).takeIf { it.num > 0 }
        val sar = containerShape ?: Internals.codecParSar(parameters).let { if (it.num == 0) Rational(1, 1) else it }
        return StreamInfo(
            index = Internals.streamIndex(stream),
            type = type,
            codec = CodecId(codecName),
            timeBase = timeBase,
            durationMicros = Internals.streamDuration(stream).takeIf { it > 0L },
            bitrateBps = Internals.codecParBitrate(parameters).takeIf { it > 0L },
            video = if (type == MediaType.Video) VideoStreamInfo(
                width = Internals.codecParWidth(parameters),
                height = Internals.codecParHeight(parameters),
                pixelFormat = pixelFormatFromAv(Internals.codecParFormat(parameters)),
                frameRate = Internals.streamFrameRate(stream),
                sampleAspectRatio = sar,
                color = readCodecParameterColor(parameters),
                vp9 = if (codecName == "vp9") {
                    readVp9CodecInfo(parameters)
                } else null,
                fieldOrder = FieldOrder.ofCode(Internals.codecParFieldOrder(parameters)),
                hdr = Internals.codecParHdr(parameters),
                dolbyVision = Internals.codecParDolbyVision(parameters),
                crop = Internals.codecParCrop(parameters),
                spherical = Internals.codecParSpherical(parameters),
                stereo3d = Internals.codecParStereo3d(parameters),
                views = Internals.codecParViews(parameters),
                hasAlpha = Internals.streamHasAlpha(stream),
                baseFrameRate = baseRate(Internals.streamGuessFrameRate(stream), Internals.streamFrameRate(stream)),
            ).also { it.containerPixelShape = containerShape } else null,
            audio = if (type == MediaType.Audio) AudioStreamInfo(
                sampleRate = Internals.codecParSampleRate(parameters),
                channels = Internals.codecParChannels(parameters),
                sampleFormat = sampleFormatFromAv(Internals.codecParFormat(parameters)),
                channelLayoutMask = Internals.codecParChannelLayout(parameters).takeIf { it != 0L },
                channelLayout = Internals.codecParChannelLayoutText(parameters),
                replayGain = Internals.codecParReplayGain(parameters),
                bitsPerSample = Internals.codecParBitsPerSample(parameters).takeIf { it > 0 },
                seekPrerollMicros = prerollMicros(Internals.codecParSeekPreroll(parameters), Internals.codecParSampleRate(parameters)),
                initialPaddingSamples = Internals.codecParInitialPadding(parameters),
            ) else null,
            metadata = readMetadata(Internals.streamMetadata(stream), tagDecoder),
            disposition = dispositionOf(Internals.streamDisposition(stream)),
            rotationDegrees = Internals.streamRotation(stream),
            startTimeMicros = Internals.streamStartTime(stream)
                .takeIf { it != Long.MIN_VALUE }
                ?.let { Internals.rescaleQ(it, timeBase, Rational.Microseconds) }
                ?: 0L,
            codecExtradata = Internals.codecParExtradata(parameters),
            codecProfile = knownProfile(Internals.codecParProfile(parameters)),
            codecProfileName = Internals.codecParProfileName(parameters),
            mirrored = Internals.streamMirrored(stream),
            containerId = Internals.streamId(stream).takeIf { it != 0 },
            declaredFrameCount = Internals.streamNbFrames(stream).takeIf { it > 0L },
        )
    } finally {
        if (parameters != 0L) Internals.borrowedRelease(parameters, Internals.KIND_CODEC_PAR)
        Internals.borrowedRelease(stream, Internals.KIND_STREAM)
    }
}

private fun readCodecParameterColor(parameters: Long): ColorInfo = declaredColor(
    matrix = Internals.codecParColorSpace(parameters),
    primaries = Internals.codecParColorPrimaries(parameters),
    transfer = Internals.codecParColorTransfer(parameters),
    range = Internals.codecParColorRange(parameters),
    chromaLocation = Internals.codecParChromaLocation(parameters),
    alphaMode = Internals.codecParAlphaMode(parameters),
    width = Internals.codecParWidth(parameters),
    height = Internals.codecParHeight(parameters),
)

private fun readVp9CodecInfo(parameters: Long): Vp9CodecInfo = Vp9CodecInfo(
    profile = Vp9Profile.fromNumber(Internals.codecParProfile(parameters)),
    level = Vp9Level.fromCode(Internals.codecParLevel(parameters)),
    bitDepth = Vp9BitDepth.fromBits(Internals.codecParBitDepth(parameters)),
    chromaSubsampling = Vp9ChromaSubsampling.fromCode(Internals.codecParChromaSubsampling(parameters)),
)

/**
 * Lowers every tag change the open raised while it probed, because the source's and the streams'
 * metadata already hold what those reads applied, so only a change after the open reaches a
 * packet (#135).
 */
private fun forgetOpenTagChanges(context: Long) {
    Internals.fmtTakeTagChanges(context, -1)
}

/** The tag sets one read changed, either of them null when it did not change (#135). */
internal class TagChanges(val container: Map<String, String>?, val stream: Map<String, String>?)

internal fun readMetadata(dictionary: Long, tagDecoder: TagDecoder? = null): Map<String, String> {
    if (dictionary == 0L) return emptyMap()
    val result = LinkedHashMap<String, String>()
    var previous = 0L
    try {
        while (true) {
            val next = Internals.dictNext(dictionary, previous)
            if (previous != 0L) Internals.borrowedRelease(previous, Internals.KIND_DICT_ENTRY)
            previous = next
            if (next == 0L) break
            val key = Internals.dictKey(next)
            result[key] = tagDecoder?.textOf(key, Internals.dictValueBytes(next)) ?: Internals.dictValue(next)
        }
    } finally {
        if (previous != 0L) Internals.borrowedRelease(previous, Internals.KIND_DICT_ENTRY)
        Internals.borrowedRelease(dictionary, Internals.KIND_DICT)
    }
    return result
}

/**
 * The hardware decoders [VideoDecoding.Hardware] tries for [stream], first to last, on the system
 * this JVM runs on: MediaCodec on Android, VideoToolbox on macOS, Direct3D 11 on Windows, and NVDEC
 * then VA-API on Linux (#217). A source of more than 8 bits decodes in software on Android (#274).
 */
internal actual fun platformVideoRoutes(stream: StreamInfo, device: String?): List<HardwareVideoRoute> {
    if (device != null) return listOf(HardwareVideoRoute.Accel(namedDeviceType(platformHardwareHost(), device)))
    if (JniLibrary.isAndroid) return listOfNotNull(mediaCodecDecoderForTranscode(stream)?.let(HardwareVideoRoute::Named))
    return hardwareDecodeOrder(platformHardwareHost()).map(HardwareVideoRoute::Accel)
}

/** The desktop system this JVM runs on, or [HardwareHost.Other] on Android, whose hardware is MediaCodec. */
internal actual fun platformHardwareHost(): HardwareHost {
    if (JniLibrary.isAndroid) return HardwareHost.Other
    val name = System.getProperty("os.name").orEmpty().lowercase()
    return when {
        "mac" in name || "darwin" in name -> HardwareHost.Apple
        "win" in name -> HardwareHost.Windows
        "linux" in name -> HardwareHost.Linux
        else -> HardwareHost.Other
    }
}
