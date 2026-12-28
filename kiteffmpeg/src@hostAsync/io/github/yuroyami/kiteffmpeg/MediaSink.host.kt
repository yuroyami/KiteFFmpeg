package io.github.yuroyami.kiteffmpeg

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.time.Duration

/**
 * Runs [block] over this sink and closes it. When [block] fails, [MediaSink.endAfter] decides how the
 * output ends, for the runs that own their sink from its open to its end: [Transcoder] and [Remuxer].
 */
internal inline fun <R> MediaSink.useForRun(block: (MediaSink) -> R): R {
    val result = try {
        block(this)
    } catch (failure: Throwable) {
        endAfter(failure)
        throw failure
    }
    close()
    return result
}

public actual class MediaSink internal constructor(
    private val muxer: MuxerBackend,
    /** Where the output goes, or its main file; null when [byteSink] takes the bytes instead. */
    private val outputPath: String?,
    private val byteSink: OutputBridge? = null,
    /** The muxer options that the output opened with. */
    private val options: Map<String, String> = emptyMap(),
    /** What the output is when it is many files (#540), and the folder for them when there is one. */
    private val segmented: SegmentedStream? = null,
    private val folder: String? = null,
    /** The wait for the receiver of an output that is no local file. */
    private val receiver: ReceiverWait? = null,
) : AutoCloseable {

    /** How many threads the encoders added from now on may use. 0 lets FFmpeg choose (#368). */
    internal var threadCount: Int = 0

    private enum class HeaderState { NotWritten, Written, Failed }

    private val encoders = mutableListOf<SinkEncoder>()

    /**
     * Where the first source that a copy came from starts. The origin counts on that source's clock,
     * and every other source is moved so that its start falls there (#356).
     */
    private var firstSourceStart: Long? = null

    /**
     * Where the part that a run copies starts, on the clock of the first source. An output of subtitles alone starts there. Null
     * is the start of that source.
     */
    internal var partStartMicros: Long? = null

    /** The copied streams, which can hold packets of their own until the close. */
    private val copies = mutableListOf<CopyStream>()

    /** The streams declared on this sink; close() owes a real container once there is one. */
    private val declared = mutableListOf<DeclaredStream>()

    /** One stream of the container, with the [name] that a refusal gives it. */
    private class DeclaredStream(val name: String, val type: MediaType, val codec: CodecId?, val containerId: Int? = null, val isCover: Boolean = false, val language: String? = null, val frameRate: Rational? = null, val isDefault: Boolean = false) {
        /** A copy or a conversion of [source], written as [codec]. */
        constructor(source: StreamInfo, codec: CodecId = source.codec, containerId: Int? = null) :
            this("stream ${source.index} of the input (${source.type.name.lowercase()}, ${codec.name})", source.type, codec, containerId, source.disposition.attachedPicture, source.language, isDefault = source.disposition.default)

        /** Whether the muxer took a packet of the stream. Guarded by [muxLock]. */
        var hasPackets: Boolean = false

        /** The stream of the muxer, which is there from the declaration on. */
        var output: MuxerStream? = null

        /** When the last packet that said so decodes, in the time base of [output]. Guarded by [muxLock]. */
        var decoded: Long = FrameInfo.NOPTS
    }

    /** Names the declared streams whose codecs this container cannot hold, or answers null when FFmpeg knows of none. */
    private fun refusedStreams(): String? = declared
        .filter { it.codec != null && muxerHolds(muxer.name, it.codec) == false }
        .takeIf { it.isNotEmpty() }
        ?.joinToString(" and ") { it.name }
    private var headerState = HeaderState.NotWritten

    /**
     * Two flags because the close WRITES on its way out. [closeBegun] flips at the
     * top of close, under [muxLock], and is what a second close, every add, a new encode and a copy
     * write check: nothing new may start once a close exists. [closed] flips only after the muxer is
     * freed, and is what the packet write checks: the close's own flush writes are legal, and so are
     * the writes of an encode that started before the close, which the close waits for.
     */
    private var closeBegun = false

    /** How many bytes the finished output has, when it can tell. */
    internal var finishedSize: Long? = null
        private set
    private var closed = false

    /** Held for a whole close, so a second close returns only once the first one has finished. */
    private val closeLock = SynchronizedObject()

    /**
     * The failure that made this sink unusable, if one has.
     *
     * `avformat_new_stream` MUTATES the format context and runs before the setup that can still
     * fail, so a refused encoder used to leave a real, half-configured stream inside the muxer and
     * hand back an ordinary-looking sink. Adding another stream on top of that, or writing a
     * header over it, produces a container whose stream table does not describe its contents.
     * FFmpeg offers no way to take a stream back out, so the sink is finished and says so.
     */
    private var failure: Throwable? = null

    private fun checkUsable() {
        failure?.let {
            throw IllegalStateException(
                "This MediaSink failed while a stream was being added and cannot be used again. " +
                    "Its muxer already holds a stream that could not be configured, and FFmpeg " +
                    "offers no way to remove one. Close it, delete the output, and open a new " +
                    "sink. The original failure is attached.",
                it,
            )
        }
    }

    /** Records a failure that struck after the muxer was mutated, and rethrows it unchanged. */
    private fun poison(error: Throwable): Nothing {
        if (failure == null) failure = error
        throw error
    }

    /**
     * Reentrant lock serializing everything that touches the shared muxer state: header
     * write, `av_interleaved_write_frame`, the shared timeline base, and a whole copy-stream
     * write. Each encoder's codec calls run under that encoder's own lock instead, so a video and
     * an audio encoder driven from concurrent coroutines only serialize at the muxer boundary,
     * which libavformat requires anyway. Lock order is close, encoder, frame, then this one.
     */
    private val muxLock = SynchronizedObject()

    /**
     * One timeline origin for the WHOLE output, and the packets that wait for it (#153, #363).
     * Rebasing every stream by its own first timestamp would erase the relative offset between
     * streams (video's first packet after a seek is the keyframe, audio's is later) and desync
     * A/V by up to a GOP.
     */
    private val origin = OutputOrigin<HeldPacket> { it.packet.free() }

    /** A packet waiting for the origin: a reference of its own, written by [writer]. */
    private class HeldPacket(val writer: HeldPacketWriter, val packet: PacketHandle)

    /** What to free once no packet of a freed encoder is held any more. */
    private val afterRelease = mutableListOf<() -> Unit>()

    /**
     * True for a transcode, which reads one input to its end. Its pictures can come later than any
     * wait of a second, because a decoder holds some back, so the sound waits for the first one.
     */
    internal var waitsForPictures = false

    /**
     * The same for copied pictures, in a transcode that starts inside its input. They start at a keyframe before the cut, and in a film
     * with few of them they can lie seconds behind the sound in the file. An output that starts with the sound would hide them.
     */
    internal var waitsForCopiedPictures = false

    /** Whether covers are all that goes in. No reader opens a Matroska file of attachments alone, so they stay tracks there. */
    internal var holdsCoversAlone = false

    /**
     * Notes a frame that the encoder of [lane] took, and decides the origin once every audio and
     * video stream has shown its earliest time. [shownMicros] is [OutputOrigin.NOTHING] for a frame
     * without a time, and for the end of an encoder. Returns true when the origin is decided.
     */
    internal fun noteFrame(lane: Int, shownMicros: Long): Boolean = synchronized(muxLock) {
        if (!origin.isSettled && origin.noteFrame(lane, shownMicros)) settleOrigin()
        origin.isSettled
    }

    /** Whether this writes the files of a [SegmentedStream]. */
    internal val isSegmented: Boolean get() = segmented != null

    /**
     * How much silence the encoder of [lane] puts before its first frame, which shows at [shownMicros], in microseconds, or null while
     * nothing decided where the output begins (#540). [latestMicros] is where its newest frame shows.
     */
    internal fun silenceBefore(lane: Int, shownMicros: Long, latestMicros: Long): Long? = synchronized(muxLock) {
        if (!takesPackets()) return 0L
        // The first one counts as the start of the sound, and the newest one for how long to wait.
        noteFrame(lane, shownMicros)
        if (!noteFrame(lane, latestMicros)) return null
        silenceFor(shownMicros - origin.micros)
    }

    /**
     * How much silence goes into a hole of [micros] of an encoded sound, all of it or none.
     *
     * hls.js skips a piece of a stream whose sound begins a segment or more after the pictures, Shaka plays any late sound of an HLS
     * stream too early by as much, and Chrome does so with the sound behind a hole. FFmpeg's muxer holds the pictures back for up to 10
     * seconds. Behind that a file that holds both would get the silence after the pictures, and a player that watches would wait for all
     * of it at once. A clock that jumps can state a hole of many hours, which no input has.
     */
    internal fun silenceFor(micros: Long): Long = synchronized(muxLock) {
        val stream = segmented ?: return 0L
        when {
            micros !in LEAST_HEARD_MICROS..MOST_SILENT_MICROS -> 0L
            micros > MOST_HELD_MICROS && (stream.kind != StreamKind.OnDemand || stream.sharesSegments(declared.map { it.type })) -> 0L
            else -> micros
        }
    }

    /** Writes [packet] through [writer] when the origin is decided, and otherwise holds a reference of its own until it is. */
    internal fun writeOrHold(writer: HeldPacketWriter, lane: Int, packet: PacketHandle): Unit = synchronized(muxLock) {
        check(!closed) { "MediaSink is closed" }
        checkUsable()
        if (origin.isSettled) {
            writer.write(packet)
        } else {
            holdPacket(writer, lane, packet.reference(), OutputOrigin.NOTHING, OutputOrigin.NOTHING)
        }
    }

    /** Runs [free] now, or once the held packets are written or freed, because they still need what it frees. */
    internal fun freeAfterHeld(free: () -> Unit): Unit = synchronized(muxLock) {
        if (origin.isHolding) afterRelease += free else free()
    }

    private fun runAfterRelease() {
        afterRelease.forEach { it() }
        afterRelease.clear()
    }

    /** [micros] of the source after the origin, or 0 while nothing decided it. */
    internal fun sinceOrigin(micros: Long): Long = synchronized(muxLock) {
        if (origin.isSettled) micros - origin.micros else 0L
    }

    /**
     * The output's origin, for an encoder that started without a time and now has a frame at
     * [candidateMicros]: the origin when it is decided, and otherwise decided now, as the earlier of
     * [candidateMicros] and what the other streams have shown.
     */
    internal fun claimBaseMicros(candidateMicros: Long): Long = synchronized(muxLock) {
        if (!origin.isSettled) settleOrigin(atMost = candidateMicros)
        origin.micros
    }

    /**
     * Makes the output keep the times of the input as they are, before the first stream goes in (#542). An MP4 would say it
     * with an empty edit, which some players show as a blank picture of that length.
     */
    internal fun keepInputTimes(): Unit = withMuxLockOpen { if (muxer.name !in MOV_FAMILY) origin.settle(atMost = 0L) }

    /** True once the origin is decided and copied packets are written as they come. Under [muxLock]. */
    internal val isOriginSettled: Boolean get() = origin.isSettled

    /** False while the streams can still be described. Under [muxLock]. */
    internal val hasHeader: Boolean get() = headerState != HeaderState.NotWritten

    /** The origin, in microseconds. Under [muxLock], once [isOriginSettled]. */
    internal val originMicros: Long get() = origin.micros

    /**
     * Holds [packet], a reference of its own, for [writer] until the origin is decided, and decides
     * it once every audio and video stream has shown its earliest time. Under [muxLock].
     */
    internal fun holdPacket(writer: HeldPacketWriter, lane: Int, packet: PacketHandle, shownMicros: Long, decodedMicros: Long) {
        if (origin.hold(lane, HeldPacket(writer, packet), shownMicros, decodedMicros, packet.size)) settleOrigin()
    }

    /**
     * Decides the origin, at [atMost] when that is earlier than anything shown, writes the header
     * when it is not written yet, and then the packets held for the origin. Under [muxLock].
     */
    private fun settleOrigin(atMost: Long = Long.MAX_VALUE) {
        decideOrigin(atMost)
        if (headerState == HeaderState.Written) releaseHeld() else ensureHeaderWritten()
    }

    private fun decideOrigin(atMost: Long = Long.MAX_VALUE) {
        if (origin.isSettled) return
        origin.settle(atMost, fallback = sourceChapters?.requestedOriginMicros ?: 0L, start = partStartMicros ?: firstSourceStart ?: 0L)
    }

    private fun releaseHeld() {
        if (!origin.isSettled) return
        try {
            if (origin.isHolding) {
                origin.release { _, held ->
                    try {
                        held.writer.write(held.packet)
                    } finally {
                        held.packet.free()
                    }
                }
            }
        } finally {
            runAfterRelease()
        }
    }

    /** A source's chapters, placed when the header is written: see [setSourceChapters]. */
    private var sourceChapters: SourceChapters? = null

    private val headerWritten: Boolean get() = synchronized(muxLock) { headerState == HeaderState.Written }

    /**
     * Ends a run's copied streams and writes the header when nothing has. The pictures that copied
     * streams still hold for their order go out first, because they decide the origin. A source that
     * yields nothing still gets a valid, empty container rather than no file at all.
     */
    internal fun finishCopies(): Unit = withMuxLockOpen {
        copies.forEach(CopyStream::finish)
        if (origin.isHolding) settleOrigin() else ensureHeaderWritten()
        copies.forEach { it.describeFlac() }
    }

    /** Refuses once a close began, so an encode never starts on a sink that is going away. */
    internal fun checkNotClosing(): Unit = synchronized(muxLock) {
        check(!closeBegun) { "MediaSink is closed" }
        // An encoder or copy stream added before the failure writes nothing after it (#216).
        checkUsable()
    }

    /** Whether a packet can still reach the container: nothing failed under it and it is not freed. */
    internal fun takesPackets(): Boolean = synchronized(muxLock) {
        !closed && failure == null && headerState != HeaderState.Failed
    }

    /**
     * Refuses the close of [what] from inside this sink's own [MediaByteSink] callback, which runs
     * under [muxLock], inside a write that still uses the muxer and the encoder.
     */
    internal fun checkNotInCallback(what: String): Unit = synchronized(muxLock) {
        check((byteSink?.callbackDepth ?: 0) == 0) {
            "$what cannot be closed from inside its own MediaByteSink callback. Close it " +
                "after the call that wrote returns."
        }
    }

    /** Runs [block] under the mux lock once no close has begun. A copy write holds it throughout. */
    internal fun <T> withMuxLockOpen(block: () -> T): T = synchronized(muxLock) {
        check(!closeBegun) { "MediaSink is closed" }
        checkUsable()
        block()
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun addVideoEncoder(spec: VideoEncoderSpec): VideoEncoder = withLoggedReason { addVideoEncoderLogged(spec, null, null, null) }

    /** [addVideoEncoder] for one [pass] of two (#442). The track keeps the names of [source] that the spec leaves null. */
    internal fun addVideoEncoder(spec: VideoEncoderSpec, pass: EncodePass?, source: StreamInfo?): VideoEncoder =
        withLoggedReason { addVideoEncoderLogged(spec, null, pass, source) }

    /**
     * A VideoToolbox encoder that takes hardware frames whose pixels are in [softwareFormat], for a
     * transcode whose pictures stay on the device (#273). It refuses software frames.
     */
    internal fun addDeviceVideoEncoder(spec: VideoEncoderSpec, softwareFormat: PixelFormat, source: StreamInfo?): VideoEncoder =
        withLoggedReason { addVideoEncoderLogged(spec, softwareFormat, null, source) }

    /** The display shape that the first encoded pictures of a DASH stream have, and all others have to have. */
    private var dashShape: Rational? = null

    /** How far [dashShape] can be off, because the first size was rounded too. */
    private var dashShapeRounding = 0.0

    /** [spec] with the display shape of the qualities before it, when it is that shape but for the rounding to whole pixels. */
    private fun inDashShape(spec: VideoEncoderSpec, width: Int, height: Int): VideoEncoderSpec {
        if (segmented?.format != StreamFormat.Dash) return spec
        val own = spec.sampleAspectRatio?.takeIf { it.num > 0 && it.den > 0 } ?: Rational(1, 1)
        val shape = dashShape ?: displayShape(own, width, height).also {
            dashShape = it
            dashShapeRounding = roundingOf(width, height)
        } ?: return spec
        val fitting = sampleForShape(shape, dashShapeRounding, own, width, height)
        return if (fitting == null || fitting == own) spec else spec.copy(sampleAspectRatio = fitting)
    }

    private fun addVideoEncoderLogged(
        given: VideoEncoderSpec,
        deviceFormat: PixelFormat?,
        pass: EncodePass?,
        source: StreamInfo?,
    ): VideoEncoder = synchronized(muxLock) {
        requireNoTypedVideoOptionCollision(given)
        val asked = given.settings()
        val spec = inDashShape(given, asked.width, asked.height)
        val settings = if (segmented == null || spec.keyframeIntervalFrames != null) asked else asked.with(segmented.keyframeInterval(asked.frameRate))
        checkOpenForStreams("encoders")
        requireContainerId(spec.containerId)
        // The same encoders in the same order as a transcode with no encoder named (#477).
        val candidates = if (spec.encoder == null) encoderCandidates(platformHardwareHost(), spec.codec) else emptyList()
        val opened = if (candidates.isEmpty()) {
            muxer.openVideoEncoder(spec, settings, deviceFormat, pass, threadCount)
        } else {
            openVideoEncoder(spec, candidates) { withLoggedReason { muxer.openVideoEncoder(it, settings, deviceFormat, pass, threadCount) } }.first
        }
        val names = TrackNames.of(source, spec.language, spec.title, spec.disposition)
        val stream = try {
            newStreamFor(
                opened.context, encoded(MediaType.Video, spec.codec, spec.containerId, names, settings.frameRate),
                names, spec.sampleAspectRatio, settings.frameRate,
            )
        } catch (failure: Throwable) {
            opened.context.free()
            opened.frames?.close()
            throw failure
        }
        val lane = origin.addLane(awaited = true, if (waitsForPictures) Long.MAX_VALUE else OutputOrigin.SETTLE_MICROS)
        noteTimecode(stream, lane, timecodeSources.keys.firstOrNull(), source, 0L, settings.frameRate)
        val core = EncoderCore(this, opened.context, stream, lane, isAudio = false, opened.name, opened.frames, pass)
        // An encoder that writes no keyframe on request has its interval alone.
        if (core.takesKeyframes) core.segmentMicros = segmented?.segmentMicros
        VideoEncoder(core).also {
            encoders += SinkEncoder(it::finishAtClose, it::free)
        }
    }

    /** Refuses a new stream once a close began, a stream setup failed or the header is written. */
    private fun checkOpenForStreams(what: String) {
        check(!closeBegun) { "MediaSink is closed" }
        checkUsable()
        check(!headerWritten) { "Cannot add $what after the muxer has started writing." }
    }

    /**
     * Gives [encoder]'s stream the display matrix of [stream] in [source], so an encoded picture
     * keeps the source's orientation and a phone's portrait clip still plays upright (#270). Before
     * the header; nothing happens when the source has no matrix.
     */
    internal fun inheritOrientation(encoder: VideoEncoder, source: MediaSource, stream: StreamInfo): Unit = synchronized(muxLock) {
        check(!headerWritten) { "The orientation must be set before the muxer writes its header." }
        source.withStream(stream) { from ->
            check0(encoder.core.stream.copyDisplayMatrix(from), "display matrix copy")
        }
    }

    /**
     * Refuses a copy from [source] when it reads the file this sink is to write. The header
     * truncates that file, and the source goes on reading what its buffers still hold, so the
     * caller's media would be gone and the copy would still look as if it worked (#146).
     */
    private fun refuseCopyFromOwnFile(source: MediaSource) {
        val output = outputPath ?: return
        val input = source.path ?: return
        refuseSameFile(input, output)
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun addCopyStream(
        source: MediaSource,
        stream: StreamInfo,
        atMicros: Long,
        containerId: Int?,
        bitstreamFilters: List<BitstreamFilter>,
    ): CopyStream = withLoggedReason { addCopyStreamLogged(source, stream, atMicros, containerId, joined = false, bitstreamFilters) }

    @Deprecated("Kept for callers compiled before bitstreamFilters existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun addCopyStream(source: MediaSource, stream: StreamInfo, atMicros: Long, containerId: Int?): CopyStream =
        addCopyStream(source, stream, atMicros, containerId, emptyList())

    /** [addCopyStream] for the first clip of a join, which [continueCopy] continues with the next one (#529). */
    internal fun addJoinedStream(source: MediaSource, stream: StreamInfo, isMixed: Boolean): CopyStream =
        withLoggedReason { addCopyStreamLogged(source, stream, atMicros = 0L, containerId = null, joined = true, isMixed = isMixed) }

    @Deprecated("Kept for callers compiled before atMicros and containerId existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun addCopyStream(source: MediaSource, stream: StreamInfo): CopyStream = addCopyStream(source, stream, 0L, null, emptyList())

    /** The copy takes the tags as the bytes of the file. With a function that reads them, they go out as it reads them now (#582). */
    private fun copyIdentity(output: MuxerStream, from: SourceStream, source: MediaSource) {
        check0(output.copyIdentity(from), "stream identity copy")
        val decoded = source.decodedTags(from)?.ffmpegTagPairs().orEmpty()
        for (index in decoded.indices step 2) check0(output.setTag(decoded[index], decoded[index + 1]), "stream tag '${decoded[index]}'")
    }

    private fun addCopyStreamLogged(source: MediaSource, stream: StreamInfo, atMicros: Long, containerId: Int?, joined: Boolean, bitstreamFilters: List<BitstreamFilter> = emptyList(), isMixed: Boolean = false): CopyStream = synchronized(muxLock) {
        checkOpenForStreams("streams")
        // Before the stream goes in, so a refusal leaves the sink usable and the file untouched (#146).
        refuseCopyFromOwnFile(source)
        requireContainerId(containerId)
        requireHeard(source, stream)
        source.withStream(stream) { from ->
            val cover = if (bitstreamFilters.isEmpty() && !joined) coverFileOf(stream, from) else null
            if (cover != null) return@withStream attachCover(source, stream, from, cover.first, cover.second)
            // Before the stream goes in too, so a filter that refuses it leaves the sink usable (#552).
            // The copy takes the ADTS headers off itself, and knows what they say before the header of the file goes out.
            val filters = PacketFilters.open(from, stream, bitstreamFilters.filterNot { stream.takesAdtsOff && it.name == "aac_adtstoasc" }, source::noteDamage)
            var isTaken = false
            try {
                configureNewStream(DeclaredStream(stream, containerId = containerId)) { output ->
                    // The only way to reach the poison from a test. Inert unless a test armed it, and
                    // self-disarming, so production always takes the false branch.
                    MuxFaults.failIfArmed("addCopyStream")
                    check0(output.copyParameters(from), "avcodec_parameters_copy")
                    // The packets keep their bytes; this keeps what names them: language, title and every
                    // other tag, and the disposition flags.
                    copyIdentity(output, from, source)
                    if (filters != null) check0(filters.describe(output), "the stream behind its bitstream filters")
                    // Seed the output time-base with the input's, or with the samples for audio that is
                    // counted (#154); the muxer may still rewrite it when it writes the header, which is
                    // why the copy re-reads it per packet.
                    val sampleRate = stream.audio?.sampleRate ?: 0
                    output.timeBase = when {
                        joined && sampleRate > 0 -> Rational(1, sampleRate)
                        // The clips can have different rates, and AVI has one, so it gets one that holds most of them (#565).
                        joined && stream.type == MediaType.Video && muxer.name == "avi" -> Rational(1, 600)
                        else -> AudioCopyTimeline.timeBaseFor(stream.timeBase, sampleRate)
                    }
                    if (joined && stream.codec == CodecId.Flac) {
                        // The number of samples in its headers is the one of the first clip alone.
                        check0(output.describe(stream.copy(codecExtradata = sharedHeaders(stream.codec, stream.codecExtradata))), "stream description")
                    }
                    // Subtitle and data streams are sparse, so the origin does not wait for them.
                    val lane = origin.addLane(
                        awaited = stream.type == MediaType.Audio || stream.type == MediaType.Video,
                        if (waitsForCopiedPictures && stream.isMoving || movesTimecode(source, stream)) Long.MAX_VALUE else OutputOrigin.SETTLE_MICROS,
                    )
                    val takesAdtsOff = stream.takesAdtsOff || isMixed && stream.isAdts
                    if (takesAdtsOff) AdtsFrame.configOf(stream)?.let { check0(output.setCodecHeaders(it), "the configuration of AAC") }
                    val placed = placedMicros(source) + atMicros
                    noteTimecode(output, lane, source, stream, placed, rate = null)
                    if (source.repeatsTimecode(stream)) copiesTimecodes = true
                    // The packets are packed as the filters say. The output gets its own headers last, because the parsers of the copy read the packets.
                    val headers = if (filters == null) stream.codecExtradata else output.codecHeaders
                    copyOf(source, stream, from, output, lane, placed, joined, before = null, filters, takesAdtsOff, headers = headers).also {
                        isTaken = true
                        it.describePacking()
                    }
                }
            } finally {
                if (!isTaken) filters?.close()
            }
        }
    }

    /** The file that [stream] is when it is a cover and the output holds covers as files, or null. */
    private fun coverFileOf(stream: StreamInfo, from: SourceStream): Pair<CoverImage, ByteArray>? {
        if (holdsCoversAlone || !stream.disposition.attachedPicture || stream.disposition.timedThumbnails || coverFormOf(muxer.name, options) != CoverForm.Attachment) return null
        val bytes = from.coverBytes() ?: return null
        return CoverImage.of(bytes)?.let { it to bytes }
    }

    /** The copy of a cover as [addCoverPicture] writes one. As a track it would be a film of one picture, on whose keyframe every cut starts. */
    private fun attachCover(source: MediaSource, stream: StreamInfo, from: SourceStream, image: CoverImage, bytes: ByteArray): CopyStream {
        val name = stream.metadata["filename"]?.takeIf(String::isNotBlank) ?: image.fileName
        return configureNewStream(DeclaredStream("the cover picture", MediaType.Attachment, codec = null)) { output ->
            check0(output.describeAttachment(name, image.mimeType, bytes), "cover picture")
            // An ID3 tag says in the comment whether the picture is the front or the back. Matroska gives it back in capitals.
            for ((tag, value) in stream.metadata) if (tag.lowercase() in COVER_TAGS) check0(output.setTag(tag, value), "the $tag of the cover picture")
            copyOf(source, stream, from, output, origin.addLane(awaited = false), placedMicros(source), joined = false, before = null, isAttached = true)
        }
    }

    /** Whether the output has a place for headers that change inside a stream. MP4 has one in its index, unless fragments follow that. */
    private val keepsNewHeaders: Boolean
        get() = if (muxer.name in MOV_FAMILY) !isFragmented else muxer.name in KEEP_NEW_HEADERS

    private val isFragmented: Boolean
        get() = muxer.name == "ismv" || options.keys.any { it.startsWith("frag_") } || movflags(options).any { it.startsWith("frag_") || it in FRAGMENTED }

    /**
     * How the output holds the pictures that come as [from]. AVI takes H.264 with start codes alone, and an MP4 and a Matroska
     * file hold it without (#565). The writers of streams take HEVC either way, but find the name for the playlist only in
     * headers with start codes (#540).
     */
    private fun packingFor(codec: CodecId, from: NalPacking): NalPacking = when {
        muxer.name == "avi" && codec == CodecId.H264 -> from.withStartCodes()
        (muxer.name == "dash" || muxer.name == "hls") && codec == CodecId.Hevc -> from.withStartCodes()
        else -> from
    }

    /** What packs the pictures of a stream with these [headers] as the output holds them, or null when they always go in as they are. */
    private fun repackingOf(codec: CodecId, headers: ByteArray?): Repacking? {
        val withSets = NalPacking.of(codec, headers)
        val from = withSets ?: NalPacking.withoutSets(codec, headers) ?: return null
        val to = packingFor(codec, from)
        if (withSets == null && !from.isPackedUnlike(to)) return null
        // FFmpeg puts new headers into the stream itself only while it adds the start codes too.
        val hasOneHeader = !keepsNewHeaders || from.hasStartCodes && muxer.name !in MOV_FAMILY
        return if (!hasOneHeader && !from.isPackedUnlike(to) && !losesSets(codec, to)) null else repacking(codec, from, to, hasOneHeader, statesBoth = muxer.name == "flv")
    }

    private fun repacking(codec: CodecId, from: NalPacking, to: NalPacking, hasOneHeader: Boolean, statesBoth: Boolean = false): Repacking {
        val losesSets = losesSets(codec, to)
        return Repacking(codec, from, to, hasOneHeader, statesBoth || losesSets && (hasOneHeader || !from.hasStartCodes), losesSets)
    }

    /** Whether FFmpeg takes the parameter sets out of pictures that the output holds like [to]. It does so for the HEVC of an MP4, whose track (hvc1) has them in its headers alone. */
    private fun losesSets(codec: CodecId, to: NalPacking): Boolean = codec == CodecId.Hevc && to.hasStartCodes && (muxer.name in MOV_FAMILY || hasMp4Segments)

    private val StreamInfo.takesAdtsOff: Boolean get() = isAdts && keepsAdts

    /** How far the times of [source] are moved to count on the clock of this sink's first source. */
    private fun placedMicros(source: MediaSource): Long =
        (firstSourceStart ?: source.startTimeMicros.also { firstSourceStart = it }) - source.startTimeMicros

    private fun copyOf(
        source: MediaSource,
        stream: StreamInfo,
        from: SourceStream,
        output: MuxerStream,
        lane: Int,
        placedMicros: Long,
        joined: Boolean,
        before: CopyStream?,
        filters: PacketFilters? = null,
        takesAdtsOff: Boolean = stream.takesAdtsOff,
        repacking: Repacking? = null,
        headers: ByteArray? = stream.codecExtradata,
        isAttached: Boolean = false,
    ): CopyStream {
        // The packets that a parser reads here come out of the filters.
        fun parser(): PacketParser? = if (filters == null) from.openPacketParser() else output.openPacketParser()
        val sampleRate = stream.audio?.sampleRate ?: 0
        val isCover = stream.disposition.attachedPicture
        val isFlacFile = stream.codec == CodecId.Flac && muxer.name == "flac"
        val countsSamples = sampleRate > 0 && (joined || AudioCopyTimeline.counts(stream.timeBase, sampleRate))
        val facts = stream.takeUnless { filters?.changesPackaging == true }
        return CopyStream(
            sink = this,
            stream = output,
            sourceTimeBase = stream.timeBase,
            sourceIndex = stream.index,
            lane = lane,
            sampleRate = sampleRate,
            untimed = if (stream.type != MediaType.Video || isCover) null else {
                UntimedPictures(source.pictureClock(stream), parser(), from.videoDelay)
            },
            isCover = isCover,
            isTimedCover = stream.disposition.timedThumbnails,
            dtsStep = muxer.dtsStep,
            soundParser = if (countsSamples) parser() else null,
            type = stream.type,
            placedMicros = placedMicros,
            countsSamples = countsSamples,
            pictureMicros = stream.video?.frameRate?.takeIf { it.num > 0 && it.den > 0 }?.let { it.den * 1_000_000L / it.num } ?: 0L,
            before = before,
            videoDelay = from.videoDelay,
            flac = if (!joined || !isFlacFile) null else before?.flacFrames ?: FlacFrames(stream.codecExtradata),
            flacHeaders = if (isFlacFile) stream.codecExtradata else null,
            takesAdtsOff = takesAdtsOff,
            repacking = repacking ?: repackingOf(stream.codec, headers),
            headers = headers,
            filters = filters,
            facts = facts,
            isAttached = isAttached,
            startMicros = stream.startTimeMicros,
            locked = LockedPackets(source, stream),
            sound = if (before != null) before.sound else facts?.let { SoundHeaders.of(it, soundFormat, options, keepsNewHeaders) },
        ).also { copies += it }
    }

    /**
     * What writes [stream] of [source] behind what [before] wrote, into the same stream of the output (#529).
     * The caller gives it its place with [CopyStream.place], after [finishClip].
     * [first] is the stream of the first clip when the clips pack it in different ways (#598).
     */
    internal fun continueCopy(before: CopyStream, source: MediaSource, stream: StreamInfo, first: StreamInfo?): CopyStream = withMuxLockOpen {
        refuseCopyFromOwnFile(source)
        source.withStream(stream) { from ->
            val target = first?.let(NalPacking::of)?.let { packingFor(stream.codec, it) }
            val repacking = if (target == null) null else NalPacking.of(stream)?.let { repacking(stream.codec, it, target, hasOneHeader = !keepsNewHeaders) }
            copyOf(
                source, stream, from, before.stream, before.lane, 0L, joined = true, before,
                takesAdtsOff = stream.takesAdtsOff || first != null && stream.isAdts, repacking = repacking, headers = (first ?: stream).codecExtradata,
            )
        }
    }

    /** Writes everything that the copied streams hold, so that their ends are known, and lets go of them. */
    internal fun finishClip(): Unit = withMuxLockOpen {
        copies.forEach(CopyStream::finish)
        if (!origin.isSettled || headerState != HeaderState.Written) settleOrigin()
        copies.forEach(CopyStream::release)
        copies.clear()
    }

    @KiteFFmpegLowLevelApi
    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun addPacketStream(
        codec: CodecId,
        codecExtradata: ByteArray?,
        video: VideoStreamInfo?,
        audio: AudioStreamInfo?,
        timeBase: Rational,
        streamIndex: Int,
        language: String?,
        title: String?,
        disposition: Disposition?,
    ): CopyStream {
        val described = describedStream(codec, codecExtradata, video, audio, timeBase, streamIndex)
        return withLoggedReason { addPacketStreamLogged(described, null, TrackNames.of(null, language, title, disposition)) }
    }

    @Deprecated("Kept for callers compiled before language, title and disposition existed.", level = DeprecationLevel.HIDDEN)
    @KiteFFmpegLowLevelApi
    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun addPacketStream(
        codec: CodecId,
        codecExtradata: ByteArray?,
        video: VideoStreamInfo?,
        audio: AudioStreamInfo?,
        timeBase: Rational,
        streamIndex: Int,
    ): CopyStream = addPacketStream(codec, codecExtradata, video, audio, timeBase, streamIndex, null, null, null)

    /** A stream for the packets of an encoder that wrote [described] into the container of [written] (#541). */
    internal fun addEncodedStream(described: StreamInfo, written: MuxerStream): CopyStream =
        withLoggedReason { addPacketStreamLogged(described, written, null) }

    /** [names] is null for a stream that has those of [written]. */
    private fun addPacketStreamLogged(described: StreamInfo, written: MuxerStream?, names: TrackNames?): CopyStream = synchronized(muxLock) {
        checkOpenForStreams("streams")
        val name = "the packet stream ${described.index} (${described.type.name.lowercase()}, ${described.codec.name})"
        val description = DeclaredStream(name, described.type, described.codec, language = names?.tags?.get("language"), isDefault = names?.disposition?.default == true)
        configureNewStream(description) { output ->
            val code = if (written == null) output.describe(described) else output.describeAs(written)
            if (code < 0) throw refusedDescription(described, code)
            names?.let { name(output, it) }
            // Matroska reads the pixel shape and the rate of the stream, and not those of its codec parameters.
            described.video?.sampleAspectRatio?.takeIf { it.num > 0 && it.den > 0 }?.let { check0(output.setSampleAspectRatio(it), "stream sample aspect ratio") }
            described.video?.frameRate?.takeIf { it.num > 0 && it.den > 0 }?.let { check0(output.setFrameRate(it), "stream frame rate") }
            val sampleRate = described.audio?.sampleRate ?: 0
            // Without it the priming of the encoder is heard, and the sound is late by it.
            described.audio?.initialPaddingSamples?.takeIf { it > 0 && written == null }?.let { check0(output.setInitialPadding(it), "the priming of the sound") }
            output.timeBase = AudioCopyTimeline.timeBaseFor(described.timeBase, sampleRate)
            CopyStream(
                sink = this,
                stream = output,
                sourceTimeBase = described.timeBase,
                sourceIndex = described.index,
                lane = origin.addLane(awaited = described.type != MediaType.Subtitle),
                sampleRate = sampleRate,
                dtsStep = muxer.dtsStep,
                soundParser = if (AudioCopyTimeline.counts(described.timeBase, sampleRate)) output.openPacketParser() else null,
                type = described.type,
                described = true,
                takesAdtsOff = described.takesAdtsOff,
                locked = LockedPackets(source = null, described),
            ).also { copies += it }
        }
    }

    /**
     * An output stream that carries the text subtitle [stream] converted to [codec], for
     * `Transcoder`'s subtitleCodec. It keeps the stream's language, title and disposition, and its
     * packets arrive on the input stream's time base, so they write like copied packets. The text of
     * [stream] is in [characterSet], or in UTF-8 when that is null. [atMicros] is as in [addCopyStream].
     */
    internal fun addSubtitleConversion(
        source: MediaSource,
        stream: StreamInfo,
        codec: CodecId,
        characterSet: String? = null,
        atMicros: Long = 0L,
    ): SubtitleConversion =
        synchronized(muxLock) {
            checkOpenForStreams("streams")
            source.withStream(stream) { from ->
                configureNewStream(DeclaredStream(stream, codec)) { output ->
                    val converter = output.openSubtitleConverter(source, stream, codec, characterSet)
                    try {
                        copyIdentity(output, from, source)
                        output.timeBase = stream.timeBase
                    } catch (failure: Throwable) {
                        converter.close()
                        throw failure
                    }
                    val copy = CopyStream(
                        this, output, stream.timeBase, stream.index, origin.addLane(awaited = false), sampleRate = 0, dtsStep = muxer.dtsStep,
                        placedMicros = placedMicros(source) + atMicros, startsOnKeyframe = false, type = stream.type,
                    )
                    SubtitleConversion(source, copy, converter)
                }
            }
        }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun addAudioEncoder(spec: AudioEncoderSpec): AudioEncoder = withLoggedReason { addAudioEncoderLogged(spec, null) }

    @Throws(FFmpegException::class, IllegalStateException::class, IllegalArgumentException::class)
    public actual fun addAudioEncoder(spec: AudioEncoderSpec, like: FrameInfo): AudioEncoder {
        require(like.type == MediaType.Audio) { "An audio encoder takes sound, not a ${like.type} frame" }
        val sound = AudioStreamInfo(like.sampleRate, like.channelCount, like.sampleFormat, like.channelLayoutMask, like.channelLayout)
        return withLoggedReason { addAudioEncoderLogged(spec, null, sound) }
    }

    /** [addAudioEncoder], whose track keeps the names of [source] that the spec leaves null. */
    internal fun addAudioEncoder(spec: AudioEncoderSpec, source: StreamInfo?): AudioEncoder =
        withLoggedReason { addAudioEncoderLogged(spec, source) }

    private fun addAudioEncoderLogged(asked: AudioEncoderSpec, source: StreamInfo?, like: AudioStreamInfo? = null): AudioEncoder = synchronized(muxLock) {
        requireNoTypedAudioOptionCollision(asked)
        val encoder = codecLookups.encoderFor(asked)
        val spec = asked.completed(like, asked.takesOf(encoder, audioEncoderTakes(encoder)))
        requireLayoutMatchesChannels(spec)
        checkOpenForStreams("encoders")
        requireContainerId(spec.containerId)
        val opened = muxer.openAudioEncoder(spec, threadCount)
        val context = opened.context
        val names = TrackNames.of(source, spec.language, spec.title, spec.disposition)
        val stream = try {
            newStreamFor(context, encoded(MediaType.Audio, spec.codec, spec.containerId, names), names)
        } catch (failure: Throwable) {
            context.free()
            throw failure
        }
        AudioEncoder(
            core = EncoderCore(this, context, stream, origin.addLane(awaited = true), isAudio = true, encoder),
            frameSize = context.frameSize,
            sampleFormat = opened.sampleFormat,
            // Report what the encoder actually opened with, not what was asked for, because callers
            // (Transcoder builds its aformat pin from these) must resample to the real values.
            sampleRate = context.sampleRate.takeIf { it > 0 } ?: checkNotNull(spec.sampleRate),
            channels = context.channels.takeIf { it > 0 } ?: checkNotNull(spec.channels),
            channelLayoutMask = context.channelLayoutMask.takeIf { it != 0L },
        ).also { encoders += SinkEncoder(it::finishAtClose, it::free) }
    }

    /**
     * Adds a stream to the container and runs [configure] on it. The container HAS the stream from
     * then on and FFmpeg cannot take one back, so a failure of [configure] leaves a half-configured
     * stream in the muxer, and poisons the sink. [description] is what a refused header says of it.
     */
    private inline fun <T> configureNewStream(description: DeclaredStream, configure: (MuxerStream) -> T): T {
        val stream = muxer.newStream()
        try {
            return configure(stream).also {
                description.containerId?.let(stream::setContainerId)
                description.output = stream
                declared += description
            }
        } catch (failure: Throwable) {
            stream.release()
            poison(failure)
        }
    }

    /** The next stream of the container, which an encoder of [codec] writes. */
    private fun encoded(type: MediaType, codec: CodecId, containerId: Int?, names: TrackNames, frameRate: Rational? = null): DeclaredStream =
        DeclaredStream("stream ${declared.size} (${type.name.lowercase()}, ${codec.name})", type, codec, containerId, language = names.tags["language"], frameRate = frameRate, isDefault = names.disposition.default)

    /** Tells the muxer which files its streams make. It has to know all of them for that. */
    private fun describeSegments() {
        val stream = segmented ?: return
        val tracks = declared.map { StreamTrack(it.name, it.type, it.codec, it.isCover, it.language, it.frameRate, it.isDefault) }
        stream.muxerOptions(tracks, folder).forEach { (key, value) -> check0(muxer.setOption(key, value), "av_opt_set (muxer option '$key')") }
    }

    /** What a call of the muxer that answered [code] came to. A file that failed is why, whatever the muxer says of it. */
    private fun outcome(code: Int): Int = if (writesFiles) muxer.filesError.takeIf { it < 0 } ?: code else code

    /** Whether the muxer opens files of its own, whose errors it can drop. Read once, because a second close finds the muxer freed. */
    private val writesFiles = muxer.name == "hls" || muxer.name == "dash"

    /** Refuses the copy of a sound that nothing was read of yet. Every container states the sample rate, and only the sound tells it. */
    private fun requireHeard(source: MediaSource, stream: StreamInfo) {
        if (source.streams.getOrNull(stream.index)?.audio?.sampleRate != 0) return
        throw FFmpegException(
            FFmpegError.InvalidArgument(
                0,
                "nothing of the sound of stream ${stream.index} (${stream.codec.name}) was read yet, so its sample rate is not known. " +
                    "The open reads further with a larger probeSizeBytes and analyzeDurationMicros in DemuxOptions",
            ),
        )
    }

    /** Refuses a number that the container cannot give a track. MPEG-TS replaces one below 16 without a word (#521). */
    private fun requireContainerId(id: Int?) {
        val allowed = if (muxer.name == "mpegts") 16..8190 else 1..Int.MAX_VALUE
        if (id == null || id in allowed) return
        throw FFmpegException(
            FFmpegError.InvalidArgument(0, "The container '${muxer.name}' numbers its tracks from ${allowed.first} to ${allowed.last}, so containerId cannot be $id"),
        )
    }

    /**
     * Refuses pictures that AVI has no name for, such as those of a GIF. FFmpeg writes them without one, and every reader
     * then takes them for pictures that nothing compressed (#565).
     */
    private fun requireNamesInAvi() {
        if (muxer.name != "avi") return
        val nameless = declared.filter { it.type == MediaType.Video && it.codec != null && muxerHolds("avi", it.codec) == false }
        if (nameless.isEmpty()) return
        throw FFmpegException(FFmpegError.MuxerNotFound(0, "The container cannot hold ${nameless.joinToString(" and ") { it.name }}: AVI has no name for the format, so no player could read it"))
    }

    /** `use_stream_ids_as_track_ids` writes the number of each track as it is, and a track without one gets 0, which no reader takes (#521). */
    private fun requireTrackIds() {
        val option = options["use_stream_ids_as_track_ids"]?.lowercase() ?: return
        if (option in setOf("0", "false", "n", "no", "disable", "disabled", "off")) return
        val tracks = declared.filterNot { it.isCover }
        val nameless = tracks.filter { it.containerId == null }
        val twice = tracks.groupBy { it.containerId }.values.firstOrNull { it.size > 1 }
        val refusal = when {
            nameless.isNotEmpty() -> "needs a containerId for each track, and ${nameless.joinToString(" and ") { it.name }} has none"
            twice != null -> "needs another containerId for each track, and ${twice.joinToString(" and ") { it.name }} share ${twice[0].containerId}"
            else -> return
        }
        throw FFmpegException(FFmpegError.InvalidArgument(0, "The muxer option use_stream_ids_as_track_ids $refusal"))
    }

    /**
     * Refuses a stream that an encrypted MP4 would hold in the clear, or in a form that no reader opens (#539). FFmpeg
     * takes them all without a word: it writes AC-3 as it is, encrypts subtitles and data without saying so in the
     * file, and cuts PCM in other pieces than its own reader does. In an encrypted MP4 its reader passes over the header
     * of ALAC, which stands before the name of the codec there and behind it in a MOV.
     */
    private fun requireEncryptable() {
        if (options["encryption_scheme"].let { it == null || it == "none" }) return
        val refused = declared.filterNot {
            it.isCover || (it.codec != null && takesEncryption(it.type, it.codec) && (it.codec != CodecId.Alac || muxer.name == "mov"))
        }
        if (refused.isEmpty()) return
        throw FFmpegException(
            FFmpegError.MuxerNotFound(0, "An encrypted ${muxer.name} cannot hold ${refused.joinToString(" and ") { it.name }}, which FFmpeg would not encrypt so that a player reads it"),
        )
    }

    /** The header of AC-3 and E-AC-3 tells what their first packet says, so an index at the start has to wait for it. */
    private fun delayHeaderForDolby() {
        val flags = movflags(options)
        if (EMPTY_MOOV !in flags || DELAY_MOOV in flags || declared.none { it.codec == CodecId.Ac3 || it.codec == CodecId.Eac3 }) return
        check0(muxer.setOption("movflags", options["movflags"].orEmpty() + "+" + DELAY_MOOV), "movflags")
    }

    /**
     * Why no reader opens the finished output, or null. The header of AC-3 and E-AC-3 in an MP4 is made of their first packet. An
     * ordinary MP4 leaves out a track without one, and an MP4 of fragments lists it with a header that has nothing in it. In a stream
     * whose sound has an MP4 of its own, the main file does not name that one, and the rest plays.
     */
    private fun missingDolby(): FFmpegError? {
        val isInFragments = hasMp4Segments || muxer.name in MOV_FAMILY &&
            (movflags(options).any { it in FRAGMENTED || it in FRAGMENT_ENDS } || options.keys.any { it in FRAGMENT_LIMITS })
        if (!isInFragments) return null
        val hasOthers = declared.any { it.hasPackets && it.type != MediaType.Subtitle }
        val silent = declared.filter { (it.codec == CodecId.Ac3 || it.codec == CodecId.Eac3) && !it.hasPackets && !(hasOthers && hasOwnMp4(it)) }.ifEmpty { return null }
        return FFmpegError.InvalidArgument(
            0,
            "No player can open the output, because ${silent.joinToString(" and ") { it.name }} got no packet. The header of AC-3 and " +
                "E-AC-3 is made of the first one, and an MP4 in fragments cannot leave the track out. Write the output without it",
        )
    }

    /** Whether no other track lies in the MP4 segments of [sound]. */
    private fun hasOwnMp4(sound: DeclaredStream): Boolean {
        if (muxer.name != "hls") return muxer.name == "dash"
        // Each playlist of the caller lists its tracks as v:0,a:0.
        val playlists = (segmented?.options ?: options)["var_stream_map"] ?: return segmented != null
        val name = "a:${declared.filter { it.type == MediaType.Audio }.indexOf(sound)}"
        return playlists.lowercase().split(' ').map { it.split(',') }.none { items -> name in items && items.count { it.startsWith("a:") || it.startsWith("v:") } > 1 }
    }

    /** Whether the output is a stream whose segments are parts of an MP4. */
    private val hasMp4Segments: Boolean
        get() = segmented?.hasMp4Segments ?: (muxer.name == "dash" || muxer.name == "hls" && hasFragmentedSegments(options))

    /** The format that holds the sound. HLS writes its segments with the muxer of MPEG-TS, unless they are parts of an MP4. */
    private val soundFormat: String
        get() = if (muxer.name == "hls" && !hasMp4Segments && "latm" !in options["hls_segment_options"].orEmpty()) "mpegts" else muxer.name

    /** What says what the streams are before it has seen a packet, for a refusal. */
    internal val earlyHeaders: String get() = if (muxer.name == RTSP) "the description for an RTSP server" else "an MP4 with its index at the start"

    /** Whether FFmpeg leaves the ADTS headers of AAC in the packets, because the index, or what an RTSP server is told, goes out before it saw one. */
    private val keepsAdts: Boolean
        get() = hasMp4Segments || muxer.name == RTSP || muxer.name in MOV_FAMILY && movflags(options).any { it == EMPTY_MOOV || it == DELAY_MOOV || it == "dash" || it == "cmaf" }

    /**
     * Create the muxer stream for an opened encoder and copy its parameters over. A
     * [sampleAspectRatio] goes on the stream too, because Matroska reads the stream's and never
     * the codec parameters'. A video encoder's [frameRate] goes on it as the average rate, as
     * FFmpeg's command line does: the encoder hands back packets with no duration, and the muxer
     * gives each one frame at that rate, so the last frame does not end where it starts (#143).
     */
    private fun newStreamFor(
        encoder: EncoderContext,
        description: DeclaredStream,
        names: TrackNames,
        sampleAspectRatio: Rational? = null,
        frameRate: Rational? = null,
    ): MuxerStream = configureNewStream(description) { stream ->
        check0(stream.takeParameters(encoder), "avcodec_parameters_from_context")
        sampleAspectRatio?.let { ratio -> check0(stream.setSampleAspectRatio(ratio), "stream sample aspect ratio") }
        frameRate?.let { rate -> check0(stream.setFrameRate(rate), "stream frame rate") }
        name(stream, names)
        stream.timeBase = encoder.timeBase
        stream
    }

    private fun name(stream: MuxerStream, names: TrackNames) {
        val tags = names.tags.ffmpegTagPairs().orEmpty()
        for (index in tags.indices step 2) check0(stream.setTag(tags[index], tags[index + 1]), "stream tag '${tags[index]}'")
        check0(stream.setDisposition(names.disposition.bits), "stream disposition")
    }

    /** Declares on [stream] the field order of [picture], the first one that its encoder gets (#370). */
    internal fun describePicture(stream: MuxerStream, picture: Frame): Unit = synchronized(muxLock) {
        if (headerState != HeaderState.Written) check0(stream.setFieldOrder(picture), "stream field order")
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun setChapters(chapters: List<Chapter>): Unit = synchronized(muxLock) {
        check(!closeBegun) { "MediaSink is closed" }
        checkUsable()
        if (headerWritten && chapters.isNotEmpty()) requireLateChapters(chapters)
        addChapters(chapters)
    }

    /** How many chapters the output has. Guarded by [muxLock]. */
    private var chapterCount = 0

    /** Whether the header has the chapters. FFmpeg writes none behind them. */
    private var headerHasChapters = false

    /** Refuses [chapters] that the muxer would leave out of its trailer, or that would make the trailer fail. */
    private fun requireLateChapters(chapters: List<Chapter>) {
        val most = mostLateChapters()
        val reason = when {
            headerHasChapters -> "The start of the file has its chapters, and takes no more behind it."
            most == 0 -> "The output '${muxer.name}' takes chapters only before the first frame or packet, with these options or at all. " +
                "Matroska and WebM on an output that can seek take them until the close, and so do MP4 and MOV without fragments."
            chapterCount + chapters.size > most -> "The output '${muxer.name}' holds at most $most chapters."
            else -> null
        }
        if (reason != null) throw FFmpegException(FFmpegError.Unsupported(0, reason))
        chapters.firstOrNull { it.startMicros < 0 || it.endMicros < it.startMicros || it.endMicros > Long.MAX_VALUE / 1000 }?.let {
            throw FFmpegException(FFmpegError.InvalidArgument(AVERROR_EINVAL, "Chapter ${it.id} cannot last from ${it.startMicros} to ${it.endMicros} microseconds"))
        }
    }

    /** How many chapters the muxer writes in its trailer, where it writes them there. */
    private fun mostLateChapters(): Int = when (muxer.name) {
        // The start of the file has to say where they are. Without a seek it cannot, and FFmpeg moves them away from that place
        // when it puts the index in front of the pictures.
        "matroska", "webm" -> if (muxer.canSeek && listOf("live", CUES_TO_FRONT).all { (options[it]?.lowercase() ?: "0") in FFMPEG_FALSE }) Int.MAX_VALUE else 0
        "mp4", "mov", "ipod" -> if (isFragmented) 0 else Int.MAX_VALUE
        "3gp" -> if (isFragmented || "disable_chpl" in movflags(options)) 0 else COUNTED_IN_A_BYTE
        "aiff" -> if (options[AIFF_TAGS]?.lowercase() in FFMPEG_FALSE) 0 else COUNTED_IN_A_BYTE
        else -> 0
    }

    /**
     * A source's chapters for an output cut from it, placed on the output's timeline when the
     * header is written, against the origin the output's media claimed by then (#144). Placed
     * any earlier, they would have to guess that origin, and a copy cut between keyframes starts
     * at the keyframe before the cut rather than at the cut.
     */
    internal fun setSourceChapters(chapters: SourceChapters): Unit = synchronized(muxLock) {
        check(!headerWritten) { "Chapters must be set before the muxer writes its header." }
        check(!closeBegun) { "MediaSink is closed" }
        checkUsable()
        sourceChapters = chapters
    }

    private fun addChapters(chapters: List<Chapter>) {
        chapters.forEach { chapter -> check0(muxer.addChapter(chapter), "adding chapter ${chapter.id}") }
        chapterCount += chapters.size
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun setMetadata(metadata: Map<String, String>): Unit = synchronized(muxLock) {
        check(!headerWritten) { "Metadata must be set before the muxer writes its header." }
        check(!closeBegun) { "MediaSink is closed" }
        // A POISONED sink refuses here too: a title in a container whose stream table will never
        // describe its contents buys nothing. Under muxLock as every other muxer touch is, because
        // av_dict_set mutates the format context.
        checkUsable()
        val tags = metadata.ffmpegTagPairs().orEmpty()
        if (metadata.timecodeText != null) fileStatesTimecode = true
        for (index in tags.indices step 2) {
            check0(muxer.setMetadata(tags[index], tags[index + 1]), "av_dict_set (metadata '${tags[index]}')")
        }
    }

    /** A source whose timecodes travel, and what the output has of it. */
    private class TimecodeSource(val source: MediaSource, val startsInside: Boolean, val lengthMicros: Long?, val number: Int)

    /**
     * What a stream of moving pictures says of its timecode: [start] is the one of its source's first picture, which has
     * the time [startMicros] on the sink's clock, or null when the output has all of the source. [stream] shows [picture]
     * of [from].
     */
    private class PictureTimecode(
        val stream: MuxerStream,
        val lane: Int,
        val from: TimecodeSource,
        val picture: StreamInfo,
        val startMicros: Long?,
        val rate: Rational?,
    ) {
        val start: Timecode? = from.source.timecodeOf(picture)

        /** False for a copy of the whole stream, which has its tags already. */
        val isChanged: Boolean get() = startMicros != null || rate != null

        /** Whether these pictures last longer than a track of the timecode [text] can count. */
        fun outgrow(text: String): Boolean {
            val counted = (rate ?: start?.rate ?: picture.video?.frameRate)?.takeIf { it.num > 0 && it.den > 0 } ?: return false
            return from.lengthMicros != null && from.lengthMicros > longestTimecodeMicros(text, counted)
        }
    }

    private val timecodes = ArrayList<PictureTimecode>()
    private val timecodeSources = LinkedHashMap<MediaSource, TimecodeSource>()

    /** Whether the output has a track of timecodes that is copied, which FFmpeg takes in place of the tags. */
    private var copiesTimecodes = false

    /** The timecodes that stay behind, because the output is longer than its track of them can count. */
    internal val leftOutTimecodes = LinkedHashSet<LeftOutStream>()
    private var namedTimecode: String? = null

    /** Whether the tags of the file itself state a timecode. A MOV then gives it to all of its pictures. */
    private var fileStatesTimecode = false

    /**
     * Has the pictures of [source] state the timecode of the first one that the output shows (#567). It is another one
     * than in the source when the output [startsInside] it. One that the caller [added] wins, and an empty one removes it.
     * [lengthMicros] is how long the pictures of the output are, or null when nothing says it. [number] is the one of the input.
     * Call it before the streams are added.
     */
    internal fun carryTimecode(source: MediaSource, startsInside: Boolean, added: Map<String, String>, lengthMicros: Long?, number: Int = 0): Unit = synchronized(muxLock) {
        namedTimecode = added.timecodeText
        timecodeSources[source] = TimecodeSource(source, startsInside, lengthMicros, number)
    }

    /** Whether the timecode of [stream] waits for the time of its first picture. */
    private fun movesTimecode(source: MediaSource?, stream: StreamInfo?): Boolean =
        source != null && stream?.isMoving == true && namedTimecode == null && timecodeSources[source]?.startsInside == true && source.timecodeOf(stream) != null

    /** Notes [output] of [stream], whose times [source] counts [placedMicros] behind the sink. [rate] is the one that it is encoded at. */
    private fun noteTimecode(output: MuxerStream, lane: Int, source: MediaSource?, stream: StreamInfo?, placedMicros: Long, rate: Rational?) {
        if (source == null || stream?.isMoving != true) return
        val from = timecodeSources[source] ?: return
        timecodes += PictureTimecode(output, lane, from, stream, if (from.startsInside) stream.startTimeMicros + placedMicros else null, rate)
    }

    private val StreamInfo.isMoving: Boolean get() = type == MediaType.Video && !disposition.attachedPicture

    private fun writeTimecodes() {
        val named = namedTimecode
        if (named != null) timecodes.forEach { check0(it.stream.setTag("timecode", named), "the timecode") }
        val stated = timecodes.filter { named != null || it.start != null }
        val texts = stated.map { picture ->
            val text = named ?: textOf(picture)
            if (text.isEmpty() || !endsWithTimecodes || !picture.outgrow(text)) text else "".also { leaveOut(picture, text) }
        }
        if (named != null && leftOutTimecodes.isEmpty()) return
        // The one of the file wins over those of the streams in a MOV, so it goes when two cameras differ or one has none.
        val ofFile = texts.distinct().singleOrNull()?.takeIf { stated.size == timecodes.size }.orEmpty()
        stated.forEachIndexed { at, picture ->
            if (picture.isChanged || ofFile.isEmpty()) check0(picture.stream.setTag("timecode", texts[at]), "the timecode")
        }
        if (fileStatesTimecode && stated.isNotEmpty()) check0(muxer.setMetadata("timecode", ofFile.ifEmpty { null }), "the timecode")
    }

    /** Whether FFmpeg makes a track of the timecodes and writes it at the end, when it has to say how long all of the pictures last. */
    private val endsWithTimecodes: Boolean
        get() = muxer.name in MOV_FAMILY && !copiesTimecodes && (!isFragmented || "hybrid_fragmented" in movflags(options)) &&
            (options["write_tmcd"]?.let { it.lowercase() !in FFMPEG_FALSE } ?: (muxer.name == "mov" || muxer.name == "mp4"))

    /** Notes that [text], the timecode of [picture], stays behind: the track of it, or what such a track would be where the source has a tag alone. */
    private fun leaveOut(picture: PictureTimecode, text: String) {
        val source = picture.from.source
        val own = picture.picture
        val tracks = source.streams.filter(source::repeatsTimecode).ifEmpty {
            listOf(StreamInfo(own.index, MediaType.Data, CodecId("none"), own.timeBase, durationMicros = null, bitrateBps = null, metadata = mapOf("timecode" to (picture.start?.toString() ?: text))))
        }
        tracks.mapTo(leftOutTimecodes) { LeftOutStream(it, "The timecode track of '${muxer.name}' cannot count an output this long", picture.from.number) }
    }

    /** What [picture] states in this output: nothing when its first picture is too far away to be waited for. */
    private fun textOf(picture: PictureTimecode): String {
        var timecode = checkNotNull(picture.start)
        if (picture.startMicros != null) {
            val shown = origin.shownFrom(picture.lane) ?: return ""
            // The clock of a container rounds the time of a picture, by half a millisecond at most.
            timecode = timecode.afterMicros(shown - picture.startMicros + 1_000L)
        }
        return (picture.rate?.let(timecode::at) ?: timecode).toString()
    }

    /** The packet of an attached picture, which is written as soon as the header is. */
    private var cover: PacketHandle? = null
    private var hasCover = false

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun addCoverPicture(image: ByteArray): Unit = synchronized(muxLock) {
        checkOpenForStreams("a cover picture")
        check(!hasCover) { "This MediaSink has a cover picture already" }
        val described = CoverImage.of(image)
            ?: throw FFmpegException(FFmpegError.InvalidArgument(0, "The cover picture is neither a JPEG nor a PNG file"))
        when (coverFormOf(muxer.name, options)) {
            CoverForm.AttachedPicture -> configureNewStream(DeclaredStream("the cover picture", MediaType.Video, described.codec, isCover = true)) { stream ->
                check0(stream.describeCover(described), "cover picture")
                val packet = allocatePacket().also { cover = it }
                check0(packet.setData(image), "cover picture")
                packet.setStreamIndex(stream.index)
                packet.pts = 0L
                packet.dts = 0L
                stream.release()
            }
            CoverForm.Attachment -> attach(described.fileName, described.mimeType, image)
            CoverForm.PictureTag -> check0(muxer.setMetadata(PICTURE_TAG, flacPictureBlock(described, image)), "cover picture")
            null -> throw FFmpegException(
                FFmpegError.Unsupported(0, "The container '${muxer.name}' holds no cover picture with these options. MP4, M4A, MP3, FLAC, AIFF, Matroska, Ogg and Opus do."),
            )
        }
        hasCover = true
    }

    /** Whether [addCoverPicture] would take [image]. */
    internal fun takesCover(image: ByteArray): Boolean = coverFormOf(muxer.name, options) != null && CoverImage.of(image) != null

    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public actual fun addAttachment(name: String, mimeType: String, bytes: ByteArray): Unit = synchronized(muxLock) {
        checkOpenForStreams("an attachment")
        require(name.isNotBlank()) { "An attachment needs a file name" }
        require(mimeType.isNotBlank()) { "An attachment needs a MIME type" }
        if (muxer.name != "matroska") {
            throw FFmpegException(FFmpegError.Unsupported(0, "The container '${muxer.name}' holds no files. Matroska does."))
        }
        attach(name, mimeType, bytes)
    }

    private fun attach(name: String, mimeType: String, bytes: ByteArray): Unit =
        configureNewStream(DeclaredStream("the attachment '$name'", MediaType.Attachment, codec = null)) { stream ->
            check0(stream.describeAttachment(name, mimeType, bytes), "attachment '$name'")
            stream.release()
        }

    /** Writes the cover, which the writers of MP3 and FLAC wait for before the sound. */
    private fun writeCover() {
        val packet = cover ?: return
        cover = null
        try {
            writePacket(packet, streamIndex = null)
        } finally {
            packet.free()
        }
    }

    private fun dropCover() {
        cover?.free()
        cover = null
    }

    internal fun ensureHeaderWritten(): Unit = synchronized(muxLock) {
        check(!closed) { "MediaSink is closed" }
        // A poisoned sink's stream table does not describe its contents, so no header is started (#216).
        checkUsable()
        when (headerState) {
            HeaderState.Written -> return
            // Several runs can write into one stream, and any of them can be the first to come back (#540).
            HeaderState.Failed -> headerRefusal?.let { throw FFmpegException(it.error, it.cause ?: it) }
                ?: throw FFmpegException(FFmpegError.Internal("The muxer header failed to write earlier, so this sink is unusable"))
            HeaderState.NotWritten -> {}
        }
        // A source's chapters are placed against the origin, so a header that carries them decides
        // it now. With nothing shown yet that is the requested start, so whatever the output writes
        // later shares the chapters' origin.
        if (sourceChapters != null) decideOrigin()
        // Flip to Failed BEFORE attempting: if write_header throws, close() must
        // NOT call av_write_trailer on a context whose header never landed (undefined
        // behavior in FFmpeg). Only a successful write_header reaches Written.
        headerState = HeaderState.Failed
        try {
            writeHeader()
        } catch (refusal: FFmpegException) {
            headerRefusal = refusal
            throw refusal
        }
        headerState = HeaderState.Written
        writeCover()
        releaseHeld()
    }

    /** Why the header was refused, if it was. */
    private var headerRefusal: FFmpegException? = null

    private fun writeHeader() {
        requireTrackIds()
        requireEncryptable()
        requireNamesInAvi()
        delayHeaderForDolby()
        describeSegments()
        writeTimecodes()
        sourceChapters?.let { pending ->
            sourceChapters = null
            addChapters(pending.placedAt(origin.micros))
        }
        headerHasChapters = chapterCount > 0
        // The log lines are attached when the capture ends, and the header's cause is read from
        // them, so the failure is typed outside it (#200).
        try {
            withLoggedReason {
                val rc = outcome(waiting { muxer.writeHeader() })
                if (rc < 0) throw explained(avError(rc))
            }
        } catch (failure: FFmpegException) {
            throw headerFailure(failure, (byteSink as? ByteSinkBridge)?.seekable, muxer.name, ::refusedStreams)
        }
    }

    /** Writes [packet] of the stream [streamIndex], or of the cover when that is null. */
    internal fun writePacket(packet: PacketHandle, streamIndex: Int?): Unit = synchronized(muxLock) {
        // A writer that blocked on this lock while close ran must not hand its packet to the
        // freed muxer. close() frees under this lock and sets the flag there, so a late writer
        // fails typed instead.
        check(!closed) { "MediaSink is closed" }
        ensureHeaderWritten()
        if (packet.pts == FrameInfo.NOPTS) gaveNoTime = true
        if (isAiff) {
            // The size in its header has 32 bits, and FFmpeg writes what is left of a larger one. The tags come at the end.
            if (aiffBytes + packet.size > UInt.MAX_VALUE.toLong() - AIFF_END) {
                throw FFmpegException(FFmpegError.Unsupported(0, "An AIFF holds 4 GB at most. A CAF and a Wave64 hold sound of any length"))
            }
            aiffBytes += packet.size
        }
        val shows = packet.pts
        val decodes = packet.dts
        val rc = outcome(waiting { muxer.writePacket(packet) })
        // An animated PNG turns out to need its start again at the second picture.
        if (rc == AVERROR_EINVAL && muxer.name == "apng" && (byteSink as? ByteSinkBridge)?.seekable == false) throw explained(sinkHasToSeek(rc))
        val stream = streamIndex?.let(declared::get)
        if (rc < 0) {
            val refused = if (rc == AVERROR_EINVAL && stream?.output != null) refusedTimes(stream.name, stream.output!!.timeBase, shows, decodes, stream.decoded) else null
            throw explained(refused?.let { FFmpegError.InvalidArgument(rc, it) } ?: missingTime(avError(rc)))
        }
        if (stream == null) return@synchronized
        stream.hasPackets = true
        if (decodes != FrameInfo.NOPTS) stream.decoded = decodes
    }

    private val isAiff = muxer.name == "aiff"
    private var aiffBytes = 0L

    /** True once a packet without a presentation time went to the muxer. Guarded by [muxLock]. */
    private var gaveNoTime = false

    /** [error], which says nothing of the times that this output format wants when packets lack them (#396). */
    private fun missingTime(error: FFmpegError): FFmpegError {
        if (!gaveNoTime || error !is FFmpegError.InvalidArgument && error !is FFmpegError.InvalidData) return error
        return FFmpegError.InvalidArgument(
            error.code,
            "${error.message}: a copied packet has no presentation time, which the format ${muxer.name} needs. " +
                "Open the source with DemuxFlag.GeneratePts, or the option fflags=+genpts, to fill in the times",
        )
    }

    /** [error] as an exception, with what the byte sink threw, when it threw, as its cause. */
    private fun explained(error: FFmpegError): FFmpegException = FFmpegException(error, byteSink?.takeFailure())

    actual override fun close() {
        // Only a server gets a limit. Another receiver, such as a slow upload, can need longer for what is left.
        ending(ReceiverWait.CLOSE_LIMIT.takeIf { goesToServer }) { closeOnce() }
    }

    /** Read once, because a second close finds the muxer freed. */
    private val goesToServer = receiver != null && muxer.name == RTSP

    private fun ending(limit: Duration?, end: () -> Unit) {
        // Outside the locks, because the write that waits can hold them.
        if (receiver == null) endAlone(end) else receiver.ending(limit) { endAlone(end) }
    }

    private fun endAlone(end: () -> Unit) {
        // The check runs before closeLock and holds nothing else, so the refusal never waits on a
        // close in progress.
        checkNotInCallback("A MediaSink")
        synchronized(closeLock) { end() }
    }

    /** Runs [call], which can wait for the receiver of the output. */
    private inline fun waiting(call: () -> Int): Int = if (receiver == null) call() else receiver.during(call)

    private fun freeMuxer(): Int {
        receiver?.begin()
        return try {
            muxer.free()
        } finally {
            receiver?.end()
            receiver?.close()
        }
    }

    private fun closeOnce() {
        // The FIRST failure is thrown after the cleanup, with the later ones suppressed into it.
        val failures = CloseFailures()
        val open = beginClose() ?: return
        // Each encoder is finished and closed under its own lock, which also waits for an encode
        // in flight on another thread. Never under muxLock: an encode holds its encoder's lock and
        // then takes muxLock for its writes.
        try {
            // Flush BEFORE freeing the contexts. Encoders buffer (libx264's lookahead holds tens
            // of frames); freeing without an EOF drain silently truncates the tail. The FIRST flush
            // error is retained and thrown after cleanup: one encoder failing is not a reason to
            // skip draining the others or the trailer for what did land.
            if (open.isNotEmpty()) {
                // The flush packet is borrowed, not owed: a failed allocation is one more failure
                // to report, and every cleanup below still runs (#112).
                failures.run {
                    withPacket { packet -> open.forEach { encoder -> failures.run { encoder.finish(packet) } } }
                }
            }
        } finally {
            open.forEach { val _ = runCatching { it.free() } }
        }
        var unreadable: FFmpegError? = null
        val trailerRc = synchronized(muxLock) {
            var rc = 0
            try {
                // Declared streams and no packet means the header never wrote itself on demand.
                // The sink still owes a real container: header now, trailer below, or an explicit
                // failure. Copied packets still waiting for the origin go out before the trailer,
                // deciding it if nothing has.
                val owesHeader = headerState == HeaderState.NotWritten && declared.isNotEmpty()
                // A poisoned sink owes no container: its output is left as it was (#216).
                if (failure == null && headerState != HeaderState.Failed) {
                    copies.forEach { copy -> failures.run { copy.finish() } }
                    if (headerState != HeaderState.Failed && (owesHeader || origin.isHolding)) failures.run { settleOrigin() }
                    if (headerState == HeaderState.Written) copies.forEach { copy -> failures.run { copy.describeFlac() } }
                }
                if (headerState == HeaderState.Written) {
                    rc = outcome(waiting { muxer.writeTrailer() })
                    finishedSize = muxer.size.takeIf { rc >= 0 && it >= 0 }
                    // Some layouts answer that all went well, and others that an argument is invalid. A full disk goes first.
                    if (rc >= 0 || rc == AVERROR_EINVAL) unreadable = missingDolby()
                }
            } finally {
                origin.discard()
                runAfterRelease()
                copies.forEach(CopyStream::release)
                dropCover()
                // The output file's own close. A trailer that wrote fine can still be lost
                // when the final flush hits a full disk, and discarding this reported that
                // file as written. The trailer's own error wins when both fail:
                // it happened first and describes the container, not the medium.
                val closeRc = freeMuxer()
                if (rc >= 0 && closeRc < 0) rc = closeRc
                closed = true
            }
            rc
        }
        // The byte sink's own flush and close, once the muxer let go of it; a failure there is the
        // last word on whether the bytes arrived.
        val finishFailure = byteSink?.let { sink -> runCatching { sink.finish() }.exceptionOrNull() }
        failures.first?.let { failure ->
            finishFailure?.let(failure::addSuppressed)
            throw failure
        }
        unreadable?.let { error -> throw explained(error).also { e -> finishFailure?.takeIf { it !== e }?.let(e::addSuppressed) } }
        // A failed trailer means the file on disk is broken (e.g. mp4 moov never written), and
        // surfacing that beats handing the caller a corrupt output with a green checkmark.
        // The custom output's own failure stays reachable beside the container's (#112).
        if (trailerRc < 0) throw explained(avError(trailerRc)).also { e -> finishFailure?.takeIf { it !== e }?.let(e::addSuppressed) }
        finishFailure?.let { throw it }
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun discard() {
        ending(ReceiverWait.DISCARD_LIMIT) { discardOnce() }
    }

    private fun discardOnce() {
        val open = beginClose() ?: return
        // Outside muxLock for the reason that closeOnce gives. A free waits for an encode in flight.
        open.forEach { val _ = runCatching { it.free() } }
        val rc = synchronized(muxLock) {
            origin.discard()
            runAfterRelease()
            copies.forEach(CopyStream::release)
            dropCover()
            closed = true
            // FFmpeg closes the connection to an RTSP server there and nowhere else, and tells the server that it is over.
            if (muxer.name == RTSP && headerState == HeaderState.Written) waiting { muxer.writeTrailer() }
            freeMuxer()
        }
        val sinkFailure = byteSink?.let { sink -> runCatching { sink.abandon() }.exceptionOrNull() }
        if (rc < 0) throw explained(avError(rc)).also { e -> sinkFailure?.let(e::addSuppressed) }
        sinkFailure?.let { throw it }
    }

    /**
     * Ends this sink after a run over it stopped with [cause]. An output that has a header is
     * finished, so it stays a valid file of what the run wrote. Without one nothing was written, and
     * the output is left as it was (#402). A failure here rides on [cause].
     *
     * A copy that came to a packet it has no key for leaves no file, also when the start of its input is clear.
     */
    internal fun endAfter(cause: Throwable) {
        val isLocked = headerWritten && copies.isNotEmpty() && !muxer.opensItsFiles && (cause as? FFmpegException)?.needsKey == true
        try {
            if (headerWritten && !isLocked) close() else discard()
            if (isLocked) outputPath?.let(::localFileOf)?.let(::deleteLocalFile)
        } catch (failure: Throwable) {
            // A sink of files fails every call after the first with the exception that [cause] carries already.
            if (failure !== cause && (failure.cause == null || failure.cause !== cause.cause)) cause.addSuppressed(failure)
        }
    }

    /** Marks this sink as closing and hands over its encoders, or answers null when a close already began. */
    private fun beginClose(): List<SinkEncoder>? = synchronized(muxLock) {
        if (closeBegun) return null
        closeBegun = true
        encoders.toList().also { encoders.clear() }
    }

    public actual companion object {
        @Throws(FFmpegException::class)
        public actual fun open(sink: MediaByteSink, format: String, options: Map<String, String>): MediaSink =
            sink.closedOnFailure { withLoggedReason { openByteSink(sink, format, options) } }

        private fun openByteSink(sink: MediaByteSink, format: String, options: Map<String, String>): MediaSink {
            // The FFmpeg identity gate. Before the first allocation.
            requireCompatibleFFmpeg()
            val bridge = ByteSinkBridge(sink)
            val muxer = try {
                allocateMuxer(bridge, format)
            } catch (failure: FFmpegException) {
                throw outputAllocFailure(failure, format, null)
            }
            muxer.configure(options) { refuseReopenedByteSink(muxer.name, muxer.opensItsFiles, sink.seekable, options) }
            return MediaSink(muxer, outputPath = null, byteSink = bridge, options = options)
        }

        @Throws(FFmpegException::class)
        public actual fun open(path: String, format: String?, options: Map<String, String>): MediaSink =
            open(path, format, options, interrupt = null)

        /**
         * [open] for a run that a cancel must end. An output that is not a local file stops waiting for
         * its receiver once [interrupt] is raised. A local file does not wait for anyone, and a cancelled
         * run still finishes it (#440).
         */
        internal fun open(path: String, format: String?, options: Map<String, String>, interrupt: OpenInterrupt?): MediaSink =
            withLoggedReason {
                if (localFileOf(path) != null) return@withLoggedReason openPath(path, format, options, null)
                val receiver = ReceiverWait(interrupt)
                try {
                    openPath(path, format, options, receiver)
                } catch (failure: Throwable) {
                    receiver.close()
                    throw failure
                }
            }

        @Throws(FFmpegException::class)
        public actual fun openStream(folder: String, stream: SegmentedStream): MediaSink =
            withLoggedReason { openSegmented(stream, folder, null) }

        @Throws(FFmpegException::class)
        public actual fun openStream(files: MediaFileSink, stream: SegmentedStream): MediaSink =
            withLoggedReason { openSegmented(stream, null, FileSinkBridge(files)) }

        private fun openSegmented(stream: SegmentedStream, folder: String?, files: FileSinkBridge?): MediaSink {
            stream.requireSeparateSegments()
            stream.requireWorkingOptions(files != null)
            // The FFmpeg identity gate. Before the first allocation.
            requireCompatibleFFmpeg()
            val muxer = try {
                allocateStreamMuxer(stream.muxerPath(folder), stream.muxerName, files)
            } catch (failure: FFmpegException) {
                throw outputAllocFailure(failure, stream.muxerName, null)
            }
            muxer.configure(stream.options)
            return MediaSink(muxer, folder?.let { streamPath(it, stream) }, files, stream.options, stream, folder)
        }

        private fun openPath(path: String, format: String?, options: Map<String, String>, receiver: ReceiverWait?): MediaSink {
            // The FFmpeg identity gate. Before the first allocation.
            requireCompatibleFFmpeg()
            // No extension says so for the address of a server.
            val container = format ?: RTSP.takeIf { isRtsp(path) }
            val muxer = try {
                val stream = streamMuxerOf(path, container)
                when {
                    // FFmpeg knows the scheme in lower case alone.
                    isRtsp(path) -> allocateMuxer(path.substringBefore(':').lowercase() + ":" + path.substringAfter(':'), container)
                    stream == null -> allocateMuxer(path, container)
                    // FFmpeg drops the error of a file that it cannot close, as on a full disk, so the files are watched. A
                    // server can end an upload in many ways, and the caller can ask to go on whatever fails.
                    localFileOf(path) != null && !ignoresFileErrors(options) -> allocateStreamMuxer(forwardSlashes(path), stream, null)
                    else -> allocateMuxer(forwardSlashes(path), container)
                }
            } catch (failure: FFmpegException) {
                throw outputAllocFailure(failure, container, path)
            }
            muxer.configure(wholeStreamOptions(muxer.name, forwardSlashes(path), options) + options) {
                if (muxer.name == "hls") requireOneFileThatOpens(options)
                receiver?.let { muxer.stopOn(it.interrupt) }
            }
            return MediaSink(muxer, path, options = options, receiver = receiver)
        }

        /**
         * The time between the clock of an MPEG-TS and its decode times, which a receiver needs to get a
         * picture before it shows it (#413). FFmpeg's command line sets the same 0.7 s for its outputs, and
         * without it the muxer takes none and gives every sound frame a TS packet of its own.
         */
        private const val TS_DELAY_MICROS = "700000"

        /** Sets [options] once [check] accepted them. A refusal frees the container. */
        private inline fun MuxerBackend.configure(options: Map<String, String>, check: () -> Unit = {}) {
            try {
                check()
                if ((name == "mpegts" || name == "hls") && "max_delay" !in options) {
                    check0(setOption("max_delay", TS_DELAY_MICROS), "av_opt_set (muxer option 'max_delay')")
                }
                // FFmpeg tries UDP first, which many servers behind a router never get. Without a choice of the caller it is TCP (#543).
                if (name == RTSP && "rtsp_transport" !in options) {
                    check0(setOption("rtsp_transport", "tcp"), "av_opt_set (muxer option 'rtsp_transport')")
                }
                // The chunks of an AIFF hold the title and the comment alone, and FFmpeg leaves the other tags and the cover out without this.
                if (name == "aiff" && AIFF_TAGS !in options) check0(setOption(AIFF_TAGS, "1"), "av_opt_set (muxer option '$AIFF_TAGS')")
                options.forEach { (key, value) -> check0(setOption(key, value), "av_opt_set (muxer option '$key')") }
            } catch (failure: Throwable) {
                free()
                throw failure
            }
        }
    }
}

private const val AVERROR_EINVAL = -22

/** The most chapters of a format that counts them in one byte. */
private const val COUNTED_IN_A_BYTE = 255

/** How far sound and pictures can be apart before a viewer notices. */
internal const val LEAST_HEARD_MICROS = 40_000L

/** FFmpeg's default `max_interleave_delta`. */
private const val MOST_HELD_MICROS = 10_000_000L

/** No recording has a longer hole than this, and each second of silence is work and a part of a segment. */
private const val MOST_SILENT_MICROS = 3_600_000_000L

private const val EMPTY_MOOV = "empty_moov"
private const val DELAY_MOOV = "delay_moov"

/** What makes an MP4 of fragments, whose index goes out before the pictures. */
private val FRAGMENTED = setOf(EMPTY_MOOV, DELAY_MOOV, "hybrid_fragmented", "dash", "cmaf", "isml")

/** The flags that say where a fragment ends, and the options that do. Each of them makes an MP4 of fragments too. */
private val FRAGMENT_ENDS = setOf("frag_keyframe", "frag_custom", "frag_every_frame")
private val FRAGMENT_LIMITS = setOf("frag_duration", "frag_size")

/** The muxers beside those of MP4 that take the headers which a packet states. FFmpeg puts them into the stream for the ones with start codes. */
private val KEEP_NEW_HEADERS = setOf("mpegts", "h264", "hevc", "nut")

/** What an attached cover keeps of the tags of its stream. Its name goes into the file by itself. */
private val COVER_TAGS = setOf("title", "comment")

/** FFmpeg's muxers that write the MP4 and MOV family. */
private val MOV_FAMILY = setOf("mp4", "mov", "ipod", "3gp", "3g2", "psp", "f4v", "ismv")

/** Whether FFmpeg encrypts every packet of [codec] and its reader decrypts them all. Each one here was read back. */
private fun takesEncryption(type: MediaType, codec: CodecId): Boolean = when (type) {
    MediaType.Video -> codec.name in ENCRYPTED_PICTURES
    MediaType.Audio -> codec.name in ENCRYPTED_SOUNDS || codec.name.startsWith("adpcm_")
    else -> false
}

private val ENCRYPTED_PICTURES = setOf("h264", "hevc", "av1", "vp9", "mpeg4", "mpeg2video", "prores", "dnxhd", "mjpeg", "ffv1")
private val ENCRYPTED_SOUNDS = setOf("aac", "mp3", "mp2", "opus", "flac", "vorbis", "alac", "dts", "pcm_alaw", "pcm_mulaw")

/** What an AIFF keeps free for its header, its tags and its cover. */
private const val AIFF_END = 16L shl 20
