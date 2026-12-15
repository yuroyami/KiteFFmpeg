package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.Flow
import kotlin.coroutines.cancellation.CancellationException

public actual class MediaSink internal constructor(
    private var formatToken: Long,
    /** Where the output goes; null when [byteSink] takes the bytes instead. */
    private val outputPath: String?,
    private val byteSink: JniByteSink? = null,
) : AutoCloseable {
    private enum class HeaderState { NotWritten, Written, Failed }

    private val muxLock = Any()

    /** Held for a whole close, so a second close returns only once the first one has finished. */
    private val closeLock = Any()
    private val encoderCores = mutableListOf<EncoderCore>()
    private var headerState = HeaderState.NotWritten

    /** Where the output's timeline starts, and the copied packets that wait for it (#153). */
    private val origin = OutputOrigin<HeldCopy> { Internals.packetFree(it.packet) }

    /** A copied packet waiting for the origin: a reference of its own, written by [stream]. */
    private class HeldCopy(val stream: CopyStream, val packet: Long)

    /** A source's chapters, placed when the header is written: see [setSourceChapters]. */
    private var sourceChapters: SourceChapters? = null

    /**
     * True from the moment a close begins until the sink dies, read and written under [muxLock].
     *
     * The close flushes its encoders OUTSIDE the lock, because the flush takes each encoder's own
     * lock and holding both invites an inversion. That leaves a window where the sink looks open:
     * a second close could start its own trailer, and an add could append an encoder the snapshot
     * had already passed, leaking it. This flag is what the window checks.
     */
    private var closing = false

    /** Streams declared on this sink; close() owes a real container once this is nonzero. */
    private var declaredStreams = 0

    /**
     * The failure that made this sink unusable, if one has.
     *
     * `avformat_new_stream` MUTATES the format context, and it runs before the setup that can
     * still fail. A refused encoder therefore used to leave a real, half-configured stream inside
     * the muxer and hand the caller back an ordinary-looking sink: adding another stream on top of
     * it, or writing a header over it, produces a container whose stream table does not describe
     * its contents. There is no way to take that stream back out, so the sink is finished, and
     * saying so is the only honest answer.
     */
    private var failure: Throwable? = null

    private fun checkOpen(): Long {
        check(formatToken != 0L) { "MediaSink is closed" }
        check(!closing) { "MediaSink is closing" }
        checkUsable()
        return formatToken
    }

    /** Refuses once a stream setup failed after the muxer was mutated; see [failure]. */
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

    /**
     * Records a failure that struck AFTER the muxer had been mutated, and rethrows it.
     *
     * The caller still gets its own typed error; what changes is that the sink stops pretending to
     * be usable afterwards.
     */
    private fun poison(error: Throwable): Nothing {
        if (failure == null) failure = error
        throw error
    }

    /**
     * The output's origin, for an encoder's first frame, which shows from [candidate]: the origin
     * when it is decided, and otherwise decided now, as the earlier of [candidate] and what the
     * copied streams have shown, because the encoder rebases its frames before it encodes them.
     */
    internal fun claimBaseMicros(candidate: Long): Long = synchronized(muxLock) {
        if (!origin.isSettled) settleOrigin(atMost = candidate)
        origin.micros
    }

    /** True once the origin is decided and copied packets are written as they come. Under [muxLock]. */
    internal val isOriginSettled: Boolean get() = origin.isSettled

    /** The origin, in microseconds. Under [muxLock], once [isOriginSettled]. */
    internal val originMicros: Long get() = origin.micros

    /**
     * Holds [packet], a reference of its own, for [stream] until the origin is decided, and decides
     * it once every audio and video stream has shown its earliest time. Under [muxLock].
     */
    internal fun holdCopy(stream: CopyStream, lane: Int, packet: Long, shownMicros: Long, decodedMicros: Long) {
        if (origin.hold(lane, HeldCopy(stream, packet), shownMicros, decodedMicros)) settleOrigin()
    }

    /**
     * Decides the origin, at [atMost] when that is earlier than anything shown, writes the header
     * when it is not written yet, and then the packets held for the origin. Under [muxLock].
     */
    private fun settleOrigin(atMost: Long = Long.MAX_VALUE) {
        if (!origin.isSettled) origin.settle(atMost, fallback = sourceChapters?.requestedOriginMicros ?: 0L)
        if (headerState == HeaderState.Written) releaseHeld() else ensureHeaderWritten()
    }

    private fun releaseHeld() {
        if (origin.isHolding) origin.release { _, held -> held.stream.writeHeld(held.packet) }
    }

    /** Runs [block] under the mux lock so a concurrent [close] cannot free the format mid-call. */
    internal fun <T> withMuxLock(block: () -> T): T = synchronized(muxLock) { block() }

    /** Refuses once a close began, so an encode or a copy write never starts on a sink going away. */
    internal fun checkNotClosing(): Unit = synchronized(muxLock) {
        check(formatToken != 0L) { "MediaSink is closed" }
        check(!closing) { "MediaSink is closing" }
        // An encoder or copy stream added before the failure writes nothing after it (#216).
        checkUsable()
    }

    private val headerWritten: Boolean
        get() = synchronized(muxLock) { headerState == HeaderState.Written }

    @Throws(FFmpegException::class)
    public actual fun addVideoEncoder(spec: VideoEncoderSpec): VideoEncoder = withLoggedReason { addVideoEncoderLogged(spec, null) }

    /**
     * A VideoToolbox encoder that takes hardware frames whose pixels are in [softwareFormat], for a
     * transcode whose pictures stay on the device (#273). It refuses software frames.
     */
    internal fun addDeviceVideoEncoder(spec: VideoEncoderSpec, softwareFormat: PixelFormat): VideoEncoder =
        withLoggedReason { addVideoEncoderLogged(spec, softwareFormat) }

    private fun addVideoEncoderLogged(spec: VideoEncoderSpec, deviceFormat: PixelFormat?): VideoEncoder = synchronized(muxLock) {
        requireNoTypedVideoOptionCollision(spec)
        val encoderName = codecLookups.encoderFor(spec.codec, spec.encoder)
        // An Android encoder must list what a 10-bit spec needs (#274).
        DeviceEncoders.requireProfile(encoderName, spec)
        // An Android encoder that takes only nv12 opens with nv12, and each frame converts to it (#304).
        val contextFormat = if (deviceFormat == null) DeviceEncoders.inputFormat(encoderName, spec) else spec.pixelFormat
        // The pool of a VA-API encoder, which takes hardware frames only (#218).
        var frames: JvmDeviceFrames? = null
        val context = try {
            newEncoderContext(encoderName) { _, codecContext ->
                Internals.codecCtxSetVideo(
                    codecContext,
                    spec.width,
                    spec.height,
                    pixelFormatToAv(contextFormat),
                    spec.frameRate,
                    spec.frameRate.inverse,
                    spec.bitrateBps,
                    spec.keyframeIntervalFrames,
                )
                spec.color?.encoderValues()?.let { (primaries, transfer, matrix, range, chroma) ->
                    check0(Internals.codecCtxSetColor(codecContext, primaries, transfer, matrix, range, chroma), "encoder colour")
                }
                spec.sampleAspectRatio?.let { sar ->
                    check0(Internals.codecCtxSetSar(codecContext, sar), "encoder sample aspect ratio")
                }
                spec.hdr?.let { hdr ->
                    hdr.masteringDisplay?.toInts()?.let { (values, flags) ->
                        check0(Internals.codecCtxAddMastering(codecContext, values, flags), "mastering display side data")
                    }
                    hdr.contentLight?.let { light ->
                        check0(Internals.codecCtxAddLight(codecContext, light.maxCll, light.maxFall), "content light side data")
                    }
                }
                // A 10-bit HEVC spec asks for Main10 (#274).
                impliedProfileOption(spec)?.let { (key, value) ->
                    check0(Internals.codecCtxSetOpt(codecContext, key, value), "encoder profile")
                }
                spec.options.forEach { (key, value) ->
                    check0(Internals.codecCtxSetOpt(codecContext, key, value), "av_opt_set ('$key')")
                }
                deviceFormat?.let { format ->
                    check0(Internals.codecCtxUseVideoToolboxFrames(codecContext, pixelFormatToAv(format)), "encoder hardware frames")
                }
                hardwareFramesType(encoderName)?.let { type ->
                    val format = hardwareFramesFormat(spec.pixelFormat) ?: throw noHardwareFramesFormat(encoderName, spec.pixelFormat)
                    frames = JvmDeviceFrames.open(type, format, spec.width, spec.height).also { it.attachTo(codecContext) }
                }
            }
        } catch (failure: Throwable) {
            frames?.close()
            throw failure
        }
        val stream = try {
            newStreamFor(context, spec.sampleAspectRatio, spec.frameRate)
        } catch (failure: Throwable) {
            frames?.close()
            throw failure
        }
        val core = EncoderCore(this, context, stream, Internals.codecCtxTimeBase(context), false, frames)
        encoderCores += core
        // Its first frame decides the origin with the copied streams, so they wait for it.
        origin.addLane(awaited = true)
        VideoEncoder(core)
    }

    @Throws(FFmpegException::class)
    public actual fun addAudioEncoder(spec: AudioEncoderSpec): AudioEncoder = withLoggedReason { addAudioEncoderLogged(spec) }

    private fun addAudioEncoderLogged(spec: AudioEncoderSpec): AudioEncoder = synchronized(muxLock) {
        requireNoTypedAudioOptionCollision(spec)
        requireLayoutMatchesChannels(spec)
        var negotiated = spec.sampleFormat
        val context = newEncoderContext(codecLookups.encoderFor(spec.codec, spec.encoder)) { codec, codecContext ->
            if (negotiated == SampleFormat.None) {
                val first = Internals.codecFirstSampleFormat(codec)
                if (first < 0) {
                    throw FFmpegException(
                        FFmpegError.Internal(
                            "Encoder for '${spec.codec.name}' does not advertise sample formats; " +
                                "set AudioEncoderSpec.sampleFormat explicitly",
                        ),
                    )
                }
                negotiated = sampleFormatFromAv(first)
            }
            Internals.codecCtxSetAudio(
                codecContext,
                spec.sampleRate,
                sampleFormatToAv(negotiated),
                spec.channels,
                spec.bitrateBps,
            )
            spec.channelLayoutMask?.let { mask ->
                check0(Internals.codecCtxSetChannelLayout(codecContext, mask), "encoder channel layout")
            }
            spec.options.forEach { (key, value) ->
                check0(Internals.codecCtxSetOpt(codecContext, key, value), "av_opt_set ('$key')")
            }
        }
        val stream = newStreamFor(context)
        val core = EncoderCore(this, context, stream, Internals.codecCtxTimeBase(context), true)
        encoderCores += core
        origin.addLane(awaited = true)
        AudioEncoder(
            core,
            Internals.codecCtxFrameSize(context),
            negotiated,
            Internals.codecCtxSampleRate(context).takeIf { it > 0 } ?: spec.sampleRate,
            Internals.codecCtxChannels(context).takeIf { it > 0 } ?: spec.channels,
            Internals.codecCtxChannelLayout(context).takeIf { it != 0L },
        )
    }

    /**
     * Refuses a copy from [source] when it reads the file this sink is to write. The header
     * truncates that file, and the source goes on reading what its buffers still hold, so the
     * caller's media would be gone and the copy would still look as if it worked (#146).
     */
    private fun refuseCopyFromOwnFile(source: MediaSource) {
        val output = outputPath ?: return
        val input = source.inputPath ?: return
        refuseSameFile(input, output)
    }

    @Throws(FFmpegException::class)
    public actual fun addCopyStream(source: MediaSource, stream: StreamInfo): CopyStream =
        withLoggedReason { addCopyStreamLogged(source, stream) }

    private fun addCopyStreamLogged(source: MediaSource, stream: StreamInfo): CopyStream = synchronized(muxLock) {
        check(!headerWritten) { "Cannot add streams after the muxer has started writing." }
        // Before the stream goes in, so a refusal leaves the sink usable and the file untouched (#146).
        refuseCopyFromOwnFile(source)
        val format = checkOpen()
        source.withCodecParameters(stream) { sourceStream, sourceParameters ->
            val outputStream = Internals.fmtNewStream(format)
            var outputParameters = 0L
            try {
                // See the native twin. Inert unless a test armed it.
                MuxFaults.failIfArmed("addCopyStream/jvm")
                outputParameters = Internals.streamCodecPar(outputStream)
                check0(
                    Internals.codecParCopy(outputParameters, sourceParameters),
                    "avcodec_parameters_copy",
                )
                // The packets keep their bytes; this keeps what names them: language, title and
                // every other tag, and the disposition flags.
                check0(Internals.streamCopyIdentity(outputStream, sourceStream), "stream identity copy")
                // Counted audio asks for its samples (#154); the muxer may still choose another.
                Internals.streamSetTimeBase(outputStream, AudioCopyTimeline.timeBaseFor(stream.timeBase, stream.audio?.sampleRate ?: 0))
                declaredStreams += 1
                CopyStream(
                    this,
                    outputStream,
                    stream.timeBase,
                    stream.index,
                    // Subtitle and data streams are sparse, so the origin does not wait for them.
                    lane = origin.addLane(awaited = stream.type == MediaType.Audio || stream.type == MediaType.Video),
                    sampleRate = stream.audio?.sampleRate ?: 0,
                )
            } catch (error: Throwable) {
                Internals.borrowedRelease(outputStream, Internals.KIND_STREAM)
                // fmtNewStream above already put a stream into the format context, and FFmpeg offers
                // no way to take one back. Releasing the borrowed reference does not undo that, so
                // without the poison the sink kept looking usable while its muxer held a stream that
                // was never configured. newStreamFor already poisoned; this path, which mutates
                // exactly the same way, was left out.
                poison(error)
            } finally {
                if (outputParameters != 0L) {
                    Internals.borrowedRelease(outputParameters, Internals.KIND_CODEC_PAR)
                }
            }
        }
    }

    /**
     * An output stream that carries the text subtitle [stream] converted to [codec], for
     * `Transcoder`'s subtitleCodec. It keeps the stream's language, title and disposition, and its
     * packets arrive on the input stream's time base, so they write like copied packets.
     */
    internal fun addSubtitleConversion(source: MediaSource, stream: StreamInfo, codec: CodecId): SubtitleConversion =
        synchronized(muxLock) {
            check(!headerWritten) { "Cannot add streams after the muxer has started writing." }
            val format = checkOpen()
            source.withCodecParameters(stream) { sourceStream, _ ->
                val outputStream = Internals.fmtNewStream(format)
                var outputParameters = 0L
                var converter = 0L
                try {
                    outputParameters = Internals.streamCodecPar(outputStream)
                    converter = source.openSubtitleConverter(stream, codec, outputParameters)
                    check0(Internals.streamCopyIdentity(outputStream, sourceStream), "stream identity copy")
                    Internals.streamSetTimeBase(outputStream, stream.timeBase)
                    declaredStreams += 1
                    SubtitleConversion(
                        CopyStream(this, outputStream, stream.timeBase, stream.index, origin.addLane(awaited = false), sampleRate = 0),
                        converter,
                    )
                } catch (error: Throwable) {
                    if (converter != 0L) Internals.subtitleConverterFree(converter)
                    Internals.borrowedRelease(outputStream, Internals.KIND_STREAM)
                    // A new stream is in the muxer already, so a failure poisons the sink, as in addCopyStream.
                    poison(error)
                } finally {
                    if (outputParameters != 0L) {
                        Internals.borrowedRelease(outputParameters, Internals.KIND_CODEC_PAR)
                    }
                }
            }
        }

    private inline fun newEncoderContext(
        codecName: String,
        configure: (codec: Long, context: Long) -> Unit,
    ): Long {
        check(!headerWritten) { "Cannot add encoders after the muxer has started writing." }
        checkOpen()
        val codec = Internals.findEncoderByName(codecName)
        if (codec == 0L) throw FFmpegException(FFmpegError.EncoderNotFound(0, "No encoder named '$codecName'." + encoderElsewhere(codecName)))
        try {
            val context = Internals.codecCtxAlloc(codec)
            try {
                configure(codec, context)
                if (Internals.fmtGlobalHeader(checkOpen())) Internals.codecCtxGlobalHeader(context)
                check0(Internals.codecCtxOpen(context, codec), "avcodec_open2 (encoder)")
                return context
            } catch (error: Throwable) {
                Internals.codecCtxFree(context)
                throw error
            }
        } finally {
            Internals.codecRelease(codec)
        }
    }

    /**
     * Create the muxer stream for an opened encoder context and copy its parameters over. A
     * [sampleAspectRatio] goes on the stream too, because Matroska reads the stream's and never
     * the codec parameters'. A video encoder's [frameRate] goes on it as the average rate, as
     * FFmpeg's command line does: the encoder hands back packets with no duration, and the muxer
     * gives each one frame at that rate, so the last frame does not end where it starts (#143).
     */
    private fun newStreamFor(context: Long, sampleAspectRatio: Rational? = null, frameRate: Rational? = null): Long {
        var stream = 0L
        var parameters = 0L
        var mutated = false
        try {
            stream = Internals.fmtNewStream(checkOpen())
            // From here the format context HAS a new stream in it, and nothing can take it back.
            mutated = true
            parameters = Internals.streamCodecPar(stream)
            check0(Internals.codecParFromContext(parameters, context), "avcodec_parameters_from_context")
            sampleAspectRatio?.let { sar -> check0(Internals.streamSetSar(stream, sar), "stream sample aspect ratio") }
            frameRate?.let { rate -> check0(Internals.streamSetAvgFrameRate(stream, rate), "stream frame rate") }
            Internals.streamSetTimeBase(stream, Internals.codecCtxTimeBase(context))
            declaredStreams += 1
            return stream
        } catch (error: Throwable) {
            if (stream != 0L) Internals.borrowedRelease(stream, Internals.KIND_STREAM)
            Internals.codecCtxFree(context)
            // `parameters` is released by the finally below on every path, this one included.
            if (mutated) poison(error)
            throw error
        } finally {
            if (parameters != 0L) Internals.borrowedRelease(parameters, Internals.KIND_CODEC_PAR)
        }
    }

    /**
     * Gives [encoder]'s stream the display matrix of [stream] in [source], so an encoded picture
     * keeps the source's orientation and a phone's portrait clip still plays upright (#270). Before
     * the header; nothing happens when the source has no matrix.
     */
    internal fun inheritOrientation(encoder: VideoEncoder, source: MediaSource, stream: StreamInfo): Unit = synchronized(muxLock) {
        check(!headerWritten) { "The orientation must be set before the muxer writes its header." }
        source.withCodecParameters(stream) { _, sourceParameters ->
            val parameters = Internals.streamCodecPar(encoder.core.outputStream)
            try {
                check0(Internals.codecParCopyDisplayMatrix(parameters, sourceParameters), "display matrix copy")
            } finally {
                Internals.borrowedRelease(parameters, Internals.KIND_CODEC_PAR)
            }
        }
    }

    @Throws(FFmpegException::class)
    public actual fun setChapters(chapters: List<Chapter>): Unit = synchronized(muxLock) {
        check(!headerWritten) { "Chapters must be set before the muxer writes its header." }
        addChapters(checkOpen(), chapters)
    }

    /**
     * A source's chapters for an output cut from it, placed on the output's timeline when the
     * header is written, against the origin the output's media claimed by then (#144). Placed
     * any earlier, they would have to guess that origin, and a copy cut between keyframes starts
     * at the keyframe before the cut rather than at the cut.
     */
    internal fun setSourceChapters(chapters: SourceChapters): Unit = synchronized(muxLock) {
        check(!headerWritten) { "Chapters must be set before the muxer writes its header." }
        checkOpen()
        sourceChapters = chapters
    }

    private fun addChapters(format: Long, chapters: List<Chapter>) {
        chapters.forEach { chapter ->
            val tags = chapter.metadata.entries.toList()
            check0(
                Internals.fmtAddChapter(
                    format,
                    chapter.id,
                    chapter.startMicros,
                    chapter.endMicros,
                    tags.map { it.key }.toTypedArray().takeIf { it.isNotEmpty() },
                    tags.map { it.value }.toTypedArray().takeIf { it.isNotEmpty() },
                ),
                "adding chapter ${chapter.id}",
            )
        }
    }

    @Throws(FFmpegException::class)
    public actual fun setMetadata(metadata: Map<String, String>): Unit = synchronized(muxLock) {
        check(!headerWritten) { "Metadata must be set before the muxer writes its header." }
        val format = checkOpen()
        metadata.forEach { (key, value) ->
            check0(Internals.fmtSetMetadata(format, key, value), "av_dict_set (metadata '$key')")
        }
    }

    internal fun ensureHeaderWritten(): Unit = synchronized(muxLock) {
        // Deliberately NOT checkOpen(): the closer itself calls this to write a header it still
        // owes, after closing is already true. The token check alone is the right gate here.
        check(formatToken != 0L) { "MediaSink is closed" }
        // A poisoned sink's stream table does not describe its contents, so no header is started:
        // the avio_open before it would truncate the output first (#216).
        checkUsable()
        when (headerState) {
            HeaderState.Written -> return
            HeaderState.Failed -> throw FFmpegException(
                FFmpegError.Internal("The muxer header failed to write earlier, so this sink is unusable"),
            )
            HeaderState.NotWritten -> Unit
        }
        // A source's chapters are placed against the origin, and held packets are written once
        // the header is, so a header that carries either decides the origin now. With nothing
        // shown yet that is the requested start, so whatever the output writes later shares the
        // chapters' origin.
        if (!origin.isSettled && (origin.isHolding || sourceChapters != null)) {
            origin.settle(fallback = sourceChapters?.requestedOriginMicros ?: 0L)
        }
        headerState = HeaderState.Failed
        val format = formatToken
        sourceChapters?.let { pending ->
            sourceChapters = null
            addChapters(format, pending.placedAt(origin.micros))
        }
        // The log lines are attached when the capture ends, and the header's cause is read from
        // them, so the failure is typed outside it (#200).
        try {
            withLoggedReason {
                // A byte sink's output is already open: its bytes go to the caller, not to a path.
                outputPath?.let { path -> check0(Internals.fmtIoOpen(format, path), "avio_open") }
                val rc = Internals.fmtWriteHeader(format)
                if (rc < 0) throw explained(FFmpegException(avError(rc)))
            }
        } catch (failure: FFmpegException) {
            throw headerFailure(failure, byteSink?.seekable)
        }
        headerState = HeaderState.Written
        releaseHeld()
    }

    internal fun writePacket(packet: Long): Unit = synchronized(muxLock) {
        // The token gate, not checkOpen: writes stay legal while the sink is CLOSING, because the
        // close's own encoder flush is writes, through this very function. What a write may never
        // do is run after the trailer section zeroed the token, and that is what this refuses.
        check(formatToken != 0L) { "MediaSink is closed" }
        ensureHeaderWritten()
        val rc = Internals.fmtWriteFrame(formatToken, packet)
        if (rc < 0) throw explained(FFmpegException(avError(rc)))
    }

    /** [error] with the exception the byte sink threw, when it threw one, as its cause. */
    private fun explained(error: FFmpegException): FFmpegException = byteSink?.explain(error) ?: error

    actual override fun close() {
        // This sink's own MediaByteSink callback runs under muxLock, inside a write that still
        // uses the muxer, so a close from there is refused. The check runs before closeLock and
        // holds nothing else, so the refusal never waits on a close in progress.
        synchronized(muxLock) {
            check((byteSink?.callbackDepth ?: 0) == 0) {
                "A MediaSink cannot be closed from inside its own MediaByteSink callback. Close it " +
                    "after the call that wrote returns."
            }
        }
        synchronized(closeLock) { closeOnce() }
    }

    private fun closeOnce() {
        // Cores are finished and closed BEFORE muxLock is taken for the trailer. An encode on
        // another thread holds core.lock and then takes muxLock to write its packets, so closing
        // cores from inside muxLock would invert that order and deadlock. finish/close below take
        // each core's own lock, which also serializes against any in-flight encode.
        val cores = synchronized(muxLock) {
            // One closer only. The first close owns the flush and the trailer; a second waits on
            // closeLock and then finds the sink closed, rather than writing a second trailer or
            // freeing the muxer under the first one's flush.
            if (formatToken == 0L || closing) return
            closing = true
            encoderCores.toList().also { encoderCores.clear() }
        }
        // The FIRST flush error is retained and thrown after cleanup: tail frames
        // lost while close reports success is a silent truncation, and one encoder failing is
        // not a reason to skip draining the others or the trailer for what did land.
        var firstFailure: Throwable? = null
        try {
            if (cores.isNotEmpty()) {
                // The flush packet is borrowed, not owed: a failed allocation is one more failure
                // to report, and the trailer, the muxer's free and the byte sink still run (#112).
                runCatching {
                    withPacket { packet ->
                        cores.forEach { core ->
                            runCatching { core.finish(packet) }.exceptionOrNull()?.let { failure ->
                                if (firstFailure == null) firstFailure = failure
                                else firstFailure?.addSuppressed(failure)
                            }
                        }
                    }
                }.exceptionOrNull()?.let { failure ->
                    if (firstFailure == null) firstFailure = failure
                    else firstFailure?.addSuppressed(failure)
                }
            }
        } finally {
            cores.forEach { val _ = runCatching { it.close() } }
        }
        var closeRc = 0
        val trailerRc = synchronized(muxLock) {
            val format = formatToken
            if (format == 0L) return
            var result = 0
            try {
                // Declared streams and no packet means the header never wrote itself on demand;
                // the sink still owes a real container or an explicit failure. Copied packets
                // still waiting for the origin go out before the trailer, deciding it if nothing
                // has.
                val owesHeader = headerState == HeaderState.NotWritten && declaredStreams > 0
                // A poisoned sink owes no container: its output is left as it was (#216).
                if (failure == null && headerState != HeaderState.Failed && (owesHeader || origin.isHolding)) {
                    runCatching { settleOrigin() }.exceptionOrNull()?.let { failure ->
                        if (firstFailure == null) firstFailure = failure
                        else firstFailure?.addSuppressed(failure)
                    }
                }
                if (headerState == HeaderState.Written) result = Internals.fmtWriteTrailer(format)
            } finally {
                origin.discard()
                formatToken = 0L
                // The output file's own close, which is the last thing that can fail and the place
                // a full disk reports itself. Kept and raised below rather than discarded, so a
                // truncated file is not reported as a written one.
                closeRc = if (byteSink != null) Internals.fmtFreeOutputIo(format) else Internals.fmtFreeOutput(format)
            }
            result
        }
        // The byte sink's own flush and close, once the muxer let go of it; a failure there is the
        // last word on whether the bytes arrived.
        val finishFailure = byteSink?.let { sink -> runCatching { sink.finish() }.exceptionOrNull() }
        firstFailure?.let { failure ->
            finishFailure?.let(failure::addSuppressed)
            throw failure
        }
        // The custom output's own failure stays reachable beside the container's (#112).
        if (trailerRc < 0) throw explained(FFmpegException(avError(trailerRc))).also { e -> finishFailure?.takeIf { it !== e }?.let(e::addSuppressed) }
        if (closeRc < 0) throw explained(FFmpegException(avError(closeRc))).also { e -> finishFailure?.takeIf { it !== e }?.let(e::addSuppressed) }
        finishFailure?.let { throw it }
    }

    public actual companion object {
        @Throws(FFmpegException::class)
        public actual fun open(sink: MediaByteSink, format: String, options: Map<String, String>): MediaSink =
            withLoggedReason { openByteSink(sink, format, options) }

        private fun openByteSink(sink: MediaByteSink, format: String, options: Map<String, String>): MediaSink {
            Internals.requireCompatible()
            val bridge = JniByteSink(sink)
            val token = try {
                Internals.fmtAllocOutputIo(bridge, format)
            } catch (failure: FFmpegException) {
                throw outputAllocFailure(failure, format, null)
            }
            try {
                refuseSecondPassOnByteSink(options)
                Internals.fmtAvoidNegativeTs(token)
                options.forEach { (key, value) ->
                    check0(Internals.fmtSetOpt(token, key, value), "av_opt_set (muxer option '$key')")
                }
                return MediaSink(token, outputPath = null, byteSink = bridge)
            } catch (error: Throwable) {
                Internals.fmtFreeOutputIo(token)
                throw error
            }
        }

        @Throws(FFmpegException::class)
        public actual fun open(path: String, format: String?, options: Map<String, String>): MediaSink =
            withLoggedReason { openPath(path, format, options) }

        private fun openPath(path: String, format: String?, options: Map<String, String>): MediaSink {
            Internals.requireCompatible()
            val token = try {
                Internals.fmtAllocOutput(path, format)
            } catch (failure: FFmpegException) {
                throw outputAllocFailure(failure, format, path)
            }
            try {
                Internals.fmtAvoidNegativeTs(token)
                options.forEach { (key, value) ->
                    check0(Internals.fmtSetOpt(token, key, value), "av_opt_set (muxer option '$key')")
                }
                return MediaSink(token, path)
            } catch (error: Throwable) {
                Internals.fmtFreeOutput(token)
                throw error
            }
        }
    }
}

internal class EncoderCore(
    private val sink: MediaSink,
    private var codecContext: Long,
    private var streamToken: Long,
    private val codecTimeBase: Rational,
    private val audio: Boolean,
    /** The pool that a VA-API encoder takes its pictures from. The encoder uploads each software frame to it (#218). */
    private val device: DeviceFrames? = null,
) {
    /** The output stream this encoder writes, for a setting that must reach it before the header. */
    internal val outputStream: Long get() = streamToken

    private val streamIndex = Internals.streamIndex(streamToken)
    private var lastPts = Long.MIN_VALUE
    private var basePts = Long.MIN_VALUE
    private var lastSampleCount = 0

    // Excludes MediaSink.close() (which finishes and closes cores) while an encode is inside
    // native code. Lock order is core → frame → muxLock; MediaSink.close honors it by closing
    // cores before taking muxLock for the trailer.
    private val lock = Any()

    var framesEncoded: Long = 0L
        private set

    /**
     * Where this encoder is in its one-way life.
     *
     * An encoder that has been driven to its end has flushed its codec and written its last
     * packet. Offering it a second flow used to look like it worked: every frame was consumed and
     * closed, `framesEncoded` went up, and NOTHING was written, because the codec was already
     * drained. The caller got a silent no-op and a file missing everything it thought it had
     * added.
     */
    private var driving = false
    private var drained = false

    /** True once `encode` fed this encoder frame by frame. A drive is then refused (#198). */
    private var pushing = false

    /** Enters frame-by-frame mode, or refuses when a drive runs or the encoder is spent. */
    fun beginPush(): Unit = synchronized(lock) {
        check(codecContext != 0L) { "Encoder is closed" }
        check(!drained) { "This encoder was already finished and takes no more frames" }
        check(!driving) { "This encoder is being driven by a flow, so encode cannot feed it as well" }
        pushing = true
    }

    /** Whether a `finish` has work to do: false once the encoder is spent or closed. */
    fun beginFinishPush(): Boolean = synchronized(lock) {
        check(!driving) { "This encoder is being driven by a flow, which finishes it on its own" }
        codecContext != 0L && !drained
    }

    fun beginDrive() = synchronized(lock) {
        check(codecContext != 0L) { "Encoder is closed" }
        check(!drained) {
            "This encoder has already been driven to its end and cannot encode again. An encoder " +
                "is one-way: it flushes its codec when its input finishes. Add another encoder to " +
                "the sink for another stream, or collect everything into one flow."
        }
        check(!driving) {
            "This encoder is already being driven. One flow at a time: two concurrent drives " +
                "interleave their frames into one stream."
        }
        check(!pushing) {
            "This encoder is fed frame by frame with encode, so a flow cannot drive it as well. " +
                "Call finish after the last frame instead."
        }
        driving = true
    }

    /**
     * Marks the encoder spent. Called only after a drive REACHED the end of its input and flushed.
     *
     * Not in a `finally`: a drive that failed before the codec was ever touched, a refused header
     * above all, has drained nothing, and marking it spent would replace that real failure with a
     * misleading "already driven" on the retry. The contract suite pins exactly that.
     */
    fun endDrive() = synchronized(lock) {
        drained = true
    }

    /** Releases the one-drive-at-a-time guard, on every path including failure. */
    fun releaseDrive() = synchronized(lock) {
        driving = false
    }

    // The last frame's own extent is included, mirroring the native side: measuring only its
    // start left successful work finishing below 100 percent.
    val outputMicros: Long
        get() = if (lastPts == Long.MIN_VALUE) 0L
        else Internals.rescaleQ(lastPts + stepPastLastPts(), codecTimeBase, Rational.Tb_us)

    fun encode(packet: Long, frame: Frame): Unit = synchronized(lock) {
        check(codecContext != 0L) { "Encoder is closed" }
        check(!drained) { "This encoder was already drained; its codec cannot accept more frames" }
        sink.checkNotClosing()
        try {
            // The media type this encoder was built for. A video frame handed to an audio encoder
            // reached FFmpeg and was interpreted as samples, which is a wrong answer rather than a
            // refusal. Native guards this in its own encode; the JVM half was missed and the row
            // was closed on the strength of the other one.
            val wanted = if (audio) MediaType.Audio else MediaType.Video
            require(frame.info.type == wanted) {
                "this encoder encodes $wanted and was given a ${frame.info.type} frame"
            }
            frame.locked { source ->
                restampPts(frame, source)
                val uploaded = device?.takeIf { !frame.info.isHardware }?.let { pool ->
                    requireEncoderSize(source)
                    pool.upload(frame)
                }
                if (uploaded != null) {
                    try {
                        uploaded.locked { sendAndDrain(packet, it) }
                    } finally {
                        uploaded.close()
                    }
                    return@locked
                }
                val converted = if (audio) 0L else conversionFor(source)
                if (converted != 0L) {
                    try {
                        sendAndDrain(packet, converted)
                    } finally {
                        Internals.frameFree(converted)
                    }
                } else {
                    sendAndDrain(packet, source)
                }
            }
        } finally {
            frame.close()
        }
        framesEncoded += 1
    }

    private fun conversionFor(frame: Long): Long {
        requireEncoderSize(frame)
        val wanted = Internals.codecCtxPixelFormat(codecContext)
        val actual = Internals.frameFormat(frame)
        if (wanted < 0 || actual < 0 || wanted == actual) return 0L
        // Made with the matrix and in the range the encoder declares, which a frame from RGBA
        // bytes otherwise took from its height and its own range (#195).
        return Internals.frameConvertForEncoder(frame, codecContext)
    }

    /** Refuses a frame of another size than the encoder's. */
    private fun requireEncoderSize(frame: Long) {
        val frameWidth = Internals.frameWidth(frame)
        val frameHeight = Internals.frameHeight(frame)
        val encoderWidth = Internals.codecCtxWidth(codecContext)
        val encoderHeight = Internals.codecCtxHeight(codecContext)
        if (frameWidth > 0 && frameHeight > 0 &&
            (frameWidth != encoderWidth || frameHeight != encoderHeight)
        ) {
            throw FFmpegException(
                FFmpegError.InvalidArgument(
                    0,
                    "Frame is ${frameWidth}x$frameHeight but the encoder was opened for " +
                        "${encoderWidth}x$encoderHeight. Match the encoder dimensions or add scale=.",
                ),
            )
        }
    }

    fun finish(packet: Long): Unit = synchronized(lock) {
        // A closed core has nothing left to flush: MediaSink.close finishes every core it ever
        // created, including ones the caller already drove to completion and closed, and that
        // must stay a no-op rather than an error mistaken for a lost tail.
        if (codecContext == 0L || drained) return
        sendAndDrain(packet, 0L)
    }

    private fun restampPts(frame: Frame, token: Long) {
        val raw = Internals.framePts(token)
        val sampleCount = if (audio) Internals.frameSampleCount(token) else 0
        var pts = if (raw == FrameInfo.NOPTS) {
            if (lastPts == Long.MIN_VALUE) 0L else lastPts + stepPastLastPts()
        } else {
            val rescaled = Internals.rescaleQ(raw, frame.streamTimeBase, codecTimeBase)
            if (basePts == Long.MIN_VALUE) {
                val rawMicros = Internals.rescaleQ(raw, frame.streamTimeBase, Rational.Tb_us)
                basePts = Internals.rescaleQ(sink.claimBaseMicros(rawMicros), Rational.Tb_us, codecTimeBase)
            }
            rescaled - basePts
        }
        if (lastPts != Long.MIN_VALUE && pts <= lastPts) {
            if (!audio && raw != FrameInfo.NOPTS) refuseSharedTick(pts)
            pts = lastPts + stepPastLastPts()
        }
        lastPts = pts
        lastSampleCount = sampleCount
        Internals.frameSetPts(token, pts)
    }

    /**
     * One tick of a video encoder's time base holds one frame. Moving a second frame to the next
     * tick is what turned a lower frame rate into slow motion, so a frame that carries its own
     * timestamp and lands on a tick already taken is refused instead.
     */
    private fun refuseSharedTick(pts: Long): Nothing = throw FFmpegException(
        FFmpegError.InvalidArgument(
            0,
            "This video frame lands on tick $pts of the encoder's time base $codecTimeBase, and " +
                "the frame before it already took tick $lastPts. Moving it later would slow the " +
                "video down. Drop or repeat frames to the encoder's frame rate first, as " +
                "Transcoder does, or open the encoder with a higher VideoEncoderSpec.frameRate.",
        ),
    )

    private fun stepPastLastPts(): Long = if (audio) lastSampleCount.toLong().coerceAtLeast(1L) else 1L

    private fun sendAndDrain(packet: Long, frame: Long) {
        while (true) {
            val rc = Internals.codecCtxSendFrame(codecContext, frame)
            when (rc) {
                0, Internals.errorEof -> {
                    drain(packet)
                    return
                }
                Internals.errorEagain -> drain(packet)
                else -> throw FFmpegException(avError(rc))
            }
        }
    }

    private fun drain(packet: Long) {
        while (true) {
            val rc = Internals.codecCtxReceivePacket(codecContext, packet)
            if (rc == Internals.errorEagain || rc == Internals.errorEof) return
            if (rc < 0) throw FFmpegException(avError(rc))
            sink.ensureHeaderWritten()
            Internals.packetSetStreamIndex(packet, streamIndex)
            Internals.packetRescale(packet, codecTimeBase, Internals.streamTimeBase(streamToken))
            try {
                sink.writePacket(packet)
            } finally {
                Internals.packetUnref(packet)
            }
        }
    }

    fun ensureHeaderWritten() = sink.ensureHeaderWritten()

    fun close() {
        synchronized(lock) {
            val context = codecContext
            if (context == 0L) return
            codecContext = 0L
            Internals.codecCtxFree(context)
            device?.close()
            val stream = streamToken
            streamToken = 0L
            if (stream != 0L) Internals.borrowedRelease(stream, Internals.KIND_STREAM)
        }
    }
}

internal inline fun <T> withPacket(block: (Long) -> T): T {
    val packet = Internals.packetAlloc()
    try {
        return block(packet)
    } finally {
        Internals.packetFree(packet)
    }
}

/** One text subtitle stream converted to another codec: see [MediaSink.addSubtitleConversion]. */
internal class SubtitleConversion(
    private val output: CopyStream,
    private val converter: Long,
) : AutoCloseable {
    val sourceIndex: Int get() = output.sourceIndex

    /** Converts one packet of the input stream, and writes the subtitle it completes, if any. */
    fun convert(packet: Long) {
        val converted = Internals.packetAlloc()
        try {
            if (Internals.subtitleConverterConvert(converter, packet, converted) == 1) output.writeCopyPacket(converted)
        } finally {
            Internals.packetFree(converted)
        }
    }

    override fun close(): Unit = Internals.subtitleConverterFree(converter)
}

public actual class CopyStream internal constructor(
    private val sink: MediaSink,
    private var streamToken: Long,
    private val sourceTimeBase: Rational,
    internal val sourceIndex: Int,
    /** This stream's place in the sink's origin. */
    private val lane: Int,
    /** The source's sample rate for audio, which counts the samples a packet skips, else 0. */
    private val sampleRate: Int,
) {
    private val streamIndex = Internals.streamIndex(streamToken)
    private var baseTimestamp = FrameInfo.NOPTS

    /** True once an audio stream's first timed packet has said where it starts to show. */
    private var audioStarted = false

    /** Copied audio from a clock that cannot state every sample is placed by counting them (#154). */
    private val timeline = if (AudioCopyTimeline.counts(sourceTimeBase, sampleRate)) {
        AudioCopyTimeline(sourceTimeBase, sampleRate)
    } else {
        null
    }

    /** The output stream's codec parameters, which count a packet's samples, taken once because each take holds a handle. */
    private var parameters = 0L

    @KiteFFmpegLowLevelApi
    public actual fun write(packet: Packet) {
        // A copy, for the reason the expect declaration gives: the write consumes what it is
        // handed and the rebase rewrites it.
        packet.copy().use { owned -> owned.locked { writeCopyPacket(it) } }
    }

    internal fun writeCopyPacket(packet: Long): Unit = sink.withMuxLock {
        check(streamToken != 0L) { "CopyStream is closed with its MediaSink" }
        sink.checkNotClosing()
        if (sink.isOriginSettled) {
            writeRebased(packet)
        } else {
            // Until the origin is decided the packet waits, as a reference of its own, because
            // the caller's packet is reused once this returns (#153).
            val shown = shownMicros(packet)
            val decoded = decodedMicros(packet)
            // The sink owns the reference from here, written or freed, even when deciding the
            // origin fails.
            sink.holdCopy(this, lane, Internals.packetClone(packet), shown, decoded)
        }
    }

    /**
     * When [packet] starts to show, in microseconds, as FFmpeg reads a stream's start. Audio does
     * not reorder, so it shows from its first packet plus the samples FFmpeg marks to be skipped
     * there, which hide an encoder's priming and cover the packets a demuxer reads before an MP4
     * edit list starts, so later packets add nothing. A picture shows from its presentation time,
     * unless FFmpeg marks it as discarded.
     */
    private fun shownMicros(packet: Long): Long {
        val pts = Internals.packetPts(packet)
        val time = if (pts != FrameInfo.NOPTS) pts else Internals.packetDts(packet)
        if (time == FrameInfo.NOPTS) return OutputOrigin.NOTHING
        if (sampleRate > 0) {
            if (audioStarted) return OutputOrigin.NOTHING
            audioStarted = true
            return audioShownMicros(time, sourceTimeBase, Internals.packetSkipStart(packet), sampleRate)
        }
        if (Internals.packetIsDiscard(packet)) return OutputOrigin.NOTHING
        return Internals.rescaleQ(time, sourceTimeBase, Rational.Tb_us)
    }

    /** When [packet] decodes, in microseconds, or nothing when no time says. */
    private fun decodedMicros(packet: Long): Long {
        val dts = Internals.packetDts(packet)
        val time = if (dts != FrameInfo.NOPTS) dts else Internals.packetPts(packet)
        return if (time == FrameInfo.NOPTS) OutputOrigin.NOTHING else Internals.rescaleQ(time, sourceTimeBase, Rational.Tb_us)
    }

    /** Writes [packet], which was held for the origin, and frees it. Under the mux lock. */
    internal fun writeHeld(packet: Long) {
        try {
            writeRebased(packet)
        } finally {
            Internals.packetFree(packet)
        }
    }

    /** Writes [packet] on the output's timeline, once the origin is decided. Under the mux lock. */
    private fun writeRebased(packet: Long) {
        val pts = Internals.packetPts(packet)
        val dts = Internals.packetDts(packet)
        if (baseTimestamp == FrameInfo.NOPTS) {
            baseTimestamp = Internals.rescaleQ(sink.originMicros, Rational.Tb_us, sourceTimeBase)
        }
        // Before the stream time base is read below, because writing the header can change it.
        sink.ensureHeaderWritten()
        Internals.packetSetStreamIndex(packet, streamIndex)
        val output = Internals.streamTimeBase(streamToken)
        val timeline = timeline
        val position = if (timeline == null) {
            AudioCopyTimeline.NOTHING
        } else {
            if (parameters == 0L) parameters = Internals.streamCodecPar(streamToken)
            timeline.place(
                time = if (pts != FrameInfo.NOPTS) pts else dts,
                skipSamples = Internals.packetSkipStart(packet),
                frameSamples = Internals.codecParAudioFrameSamples(parameters, Internals.packetSize(packet)),
                duration = Internals.packetDuration(packet),
                originMicros = sink.originMicros,
            )
        }
        if (position == AudioCopyTimeline.NOTHING) {
            if (pts != FrameInfo.NOPTS) Internals.packetSetPts(packet, pts - baseTimestamp)
            if (dts != FrameInfo.NOPTS) Internals.packetSetDts(packet, dts - baseTimestamp)
            Internals.packetRescale(packet, sourceTimeBase, output)
        } else {
            // Audio shows as it decodes, so both times are the counted one, as FFmpeg's command
            // line writes copied audio.
            val samples = Rational(1, sampleRate)
            val at = Internals.rescaleQ(position, samples, output)
            Internals.packetSetPts(packet, at)
            Internals.packetSetDts(packet, at)
            val length = checkNotNull(timeline).lastSamples
            Internals.packetSetDuration(
                packet,
                if (length > 0L) Internals.rescaleQ(length, samples, output)
                else Internals.rescaleQ(Internals.packetDuration(packet), sourceTimeBase, output),
            )
        }
        sink.writePacket(packet)
    }
}

public actual class VideoEncoder internal constructor(internal val core: EncoderCore) : AutoCloseable {
    @Throws(FFmpegException::class, CancellationException::class)
    public actual suspend fun drive(
        input: Flow<Frame>,
        onProgress: ((framesEncoded: Long) -> Unit)?,
        progressEveryNFrames: Int,
    ) {
        require(progressEveryNFrames > 0) { "progressEveryNFrames must be positive" }
        core.beginDrive()
        try {
            core.ensureHeaderWritten()
            withPacket { packet ->
                input.collect { frame ->
                    core.encode(packet, frame)
                    if (onProgress != null && core.framesEncoded % progressEveryNFrames == 0L) {
                        onProgress(core.framesEncoded)
                    }
                }
                core.finish(packet)
                onProgress?.invoke(core.framesEncoded)
            }
            core.endDrive()
        } finally {
            core.releaseDrive()
        }
    }

    @Throws(FFmpegException::class)
    public actual fun encode(frame: Frame) {
        var handed = false
        try {
            core.beginPush()
            core.ensureHeaderWritten()
            withPacket { packet ->
                handed = true
                core.encode(packet, frame)
            }
        } finally {
            if (!handed) frame.close()
        }
    }

    @Throws(FFmpegException::class)
    public actual fun finish() {
        if (!core.beginFinishPush()) return
        core.ensureHeaderWritten()
        withPacket { packet -> core.finish(packet) }
        core.endDrive()
    }

    actual override fun close(): Unit = core.close()
}

public actual class AudioEncoder internal constructor(
    internal val core: EncoderCore,
    public actual val frameSize: Int,
    public actual val sampleFormat: SampleFormat,
    public actual val sampleRate: Int,
    public actual val channels: Int,
    public actual val channelLayoutMask: Long?,
) : AutoCloseable {
    @Throws(FFmpegException::class, CancellationException::class)
    public actual suspend fun drive(input: Flow<Frame>) {
        core.beginDrive()
        try {
            core.ensureHeaderWritten()
            withPacket { packet ->
                audioForEncoder(input, sampleFormat, sampleRate, channels, frameSize, channelLayoutMask).collect { frame ->
                    core.encode(packet, frame)
                }
                core.finish(packet)
            }
            core.endDrive()
        } finally {
            core.releaseDrive()
        }
    }

    /** Guards [pushInput], which [encode], [finish] and [close] share. */
    private val pushLock = Any()

    /** The converter of the frame-by-frame path, made at the first [encode]. */
    private var pushInput: AudioEncoderInput? = null

    @Throws(FFmpegException::class)
    public actual fun encode(frame: Frame): Unit = synchronized(pushLock) {
        var handed = false
        try {
            core.beginPush()
            core.ensureHeaderWritten()
            val input = pushInput
                ?: AudioEncoderInput(sampleFormat, sampleRate, channels, frameSize, channelLayoutMask).also { pushInput = it }
            withPacket { packet ->
                handed = true
                deliverAll(input.accept(frame)) { core.encode(packet, it) }
            }
        } finally {
            if (!handed) frame.close()
        }
    }

    @Throws(FFmpegException::class)
    public actual fun finish() {
        synchronized(pushLock) {
            if (!core.beginFinishPush()) return
            core.ensureHeaderWritten()
            withPacket { packet ->
                pushInput?.let { input -> deliverAll(input.drain()) { core.encode(packet, it) } }
                core.finish(packet)
            }
            pushInput?.close()
            pushInput = null
            core.endDrive()
        }
    }

    actual override fun close() {
        synchronized(pushLock) {
            pushInput?.close()
            pushInput = null
        }
        core.close()
    }
}
