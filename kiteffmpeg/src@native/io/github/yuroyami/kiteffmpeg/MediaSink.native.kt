package io.github.yuroyami.kiteffmpeg

import cnames.structs.kc_subtitle_converter
import ffmpeg.ffkmp_fmt_free_output_io
import ffmpeg.ffkmp_codec_first_sample_fmt
import ffmpeg.ffkmp_codecctx_alloc
import ffmpeg.ffkmp_codecctx_channels
import ffmpeg.ffkmp_codecctx_frame_size
import ffmpeg.ffkmp_codecctx_free
import ffmpeg.ffkmp_codecctx_height
import ffmpeg.ffkmp_codecctx_open
import ffmpeg.ffkmp_codecctx_pix_fmt
import ffmpeg.ffkmp_codecctx_receive_packet
import ffmpeg.ffkmp_codecctx_sample_rate
import ffmpeg.ffkmp_codecctx_send_frame
import ffmpeg.ffkmp_codecctx_ch_layout_mask
import ffmpeg.ffkmp_codecctx_set_audio
import ffmpeg.ffkmp_codecctx_set_ch_layout_mask
import ffmpeg.ffkmp_codecctx_set_color
import ffmpeg.ffkmp_codecctx_set_sample_aspect_ratio
import ffmpeg.ffkmp_stream_set_sample_aspect_ratio
import ffmpeg.ffkmp_codecctx_set_global_header
import ffmpeg.ffkmp_codecctx_set_opt
import ffmpeg.ffkmp_codecctx_use_videotoolbox_frames
import ffmpeg.ffkmp_codecctx_set_video
import ffmpeg.ffkmp_codecctx_time_base
import ffmpeg.ffkmp_codecctx_width
import ffmpeg.ffkmp_codecpar_copy_display_matrix
import ffmpeg.ffkmp_codecpar_copy_for_mux
import ffmpeg.ffkmp_codecpar_from_context
import ffmpeg.ffkmp_find_encoder_by_name
import ffmpeg.ffkmp_frame_convert_for_encoder
import ffmpeg.ffkmp_frame_format
import ffmpeg.ffkmp_frame_free
import ffmpeg.ffkmp_frame_height
import ffmpeg.ffkmp_frame_nb_samples
import ffmpeg.ffkmp_frame_pts
import ffmpeg.ffkmp_frame_set_pts
import ffmpeg.ffkmp_frame_width
import ffmpeg.ffkmp_packet_alloc
import ffmpeg.ffkmp_packet_clone
import ffmpeg.ffkmp_packet_dts
import ffmpeg.ffkmp_packet_duration
import ffmpeg.ffkmp_packet_size
import ffmpeg.ffkmp_packet_set_duration
import ffmpeg.ffkmp_codecpar_audio_frame_samples
import ffmpeg.ffkmp_packet_free
import ffmpeg.ffkmp_packet_is_discard
import ffmpeg.ffkmp_packet_skip_start
import ffmpeg.ffkmp_subtitle_converter_convert
import ffmpeg.ffkmp_subtitle_converter_free
import ffmpeg.ffkmp_packet_pts
import ffmpeg.ffkmp_packet_rescale_ts
import ffmpeg.ffkmp_packet_set_dts
import ffmpeg.ffkmp_packet_set_pts
import ffmpeg.ffkmp_packet_set_stream_index
import ffmpeg.ffkmp_packet_unref
import ffmpeg.ffkmp_fmt_alloc_output2
import ffmpeg.ffkmp_fmt_add_chapter
import ffmpeg.ffkmp_fmt_avoid_negative_ts
import ffmpeg.ffkmp_fmt_free_output
import ffmpeg.ffkmp_fmt_set_opt
import ffmpeg.ffkmp_fmt_io_open
import ffmpeg.ffkmp_fmt_new_stream
import ffmpeg.ffkmp_fmt_set_metadata
import ffmpeg.ffkmp_fmt_write_frame
import ffmpeg.ffkmp_fmt_write_header
import ffmpeg.ffkmp_fmt_write_trailer
import ffmpeg.ffkmp_oformat_global_header
import ffmpeg.ffkmp_rescale_q
import ffmpeg.ffkmp_stream_codecpar
import ffmpeg.ffkmp_stream_copy_identity
import ffmpeg.ffkmp_stream_index
import ffmpeg.ffkmp_stream_set_avg_frame_rate
import ffmpeg.ffkmp_stream_set_time_base
import ffmpeg.ffkmp_stream_time_base
import ffmpeg.kc_codec
import ffmpeg.kc_codec_ctx
import ffmpeg.kc_fmt_ctx
import ffmpeg.kc_frame
import ffmpeg.kc_packet
import ffmpeg.kc_stream
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.allocPointerTo
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.set
import kotlinx.cinterop.value
import kotlinx.coroutines.flow.Flow
import kotlin.coroutines.cancellation.CancellationException

public actual class MediaSink internal constructor(
    private val ctx: CPointer<kc_fmt_ctx>,
    /** Where the output goes; null when [byteSink] takes the bytes instead. */
    private val outputPath: String?,
    private val byteSink: ByteSinkState? = null,
) : AutoCloseable {

    private enum class HeaderState { NotWritten, Written, Failed }

    private val encoderCores = mutableListOf<EncoderCore>()

    /** Streams declared on this sink; close() owes a real container once this is nonzero. */
    private var declaredStreams = 0
    private var headerState = HeaderState.NotWritten

    /**
     * Two flags because the close WRITES on its way out. [closeBegun] flips at the
     * top of close, under [muxLock], and is what a second close, every add, a new encode and a copy
     * write check: nothing new may start once a close exists. [closed] flips only after the muxer is
     * freed, and is what the packet write checks: the close's own flush writes are legal, and so are
     * the writes of an encode that started before the close, which the close waits for.
     */
    private var closeBegun = false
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
     * One timeline origin for the WHOLE output, and the copied packets that wait for it (#153).
     * Rebasing every stream by its own first timestamp would erase the relative offset between
     * streams (video's first packet after a seek is the keyframe, audio's is later) and desync
     * A/V by up to a GOP.
     */
    private val origin = OutputOrigin<HeldCopy> { ffkmp_packet_free(it.packet) }

    /** A copied packet waiting for the origin: a reference of its own, written by [stream]. */
    private class HeldCopy(val stream: CopyStream, val packet: CPointer<kc_packet>)

    /**
     * The output's origin, for an encoder's first frame, which shows from [candidateMicros]: the
     * origin when it is decided, and otherwise decided now, as the earlier of [candidateMicros] and
     * what the copied streams have shown, because the encoder rebases its frames before it
     * encodes them.
     */
    internal fun claimBaseMicros(candidateMicros: Long): Long = synchronized(muxLock) {
        if (!origin.isSettled) settleOrigin(atMost = candidateMicros)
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
    internal fun holdCopy(stream: CopyStream, lane: Int, packet: CPointer<kc_packet>, shownMicros: Long, decodedMicros: Long) {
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

    /** A source's chapters, placed when the header is written: see [setSourceChapters]. */
    private var sourceChapters: SourceChapters? = null

    private val headerWritten: Boolean get() = synchronized(muxLock) { headerState == HeaderState.Written }

    /** Refuses once a close began, so an encode never starts on a sink that is going away. */
    internal fun checkNotClosing(): Unit = synchronized(muxLock) {
        check(!closeBegun) { "MediaSink is closed" }
        // An encoder or copy stream added before the failure writes nothing after it (#216).
        checkUsable()
    }

    /** Runs [block] under the mux lock once no close has begun. A copy write holds it throughout. */
    internal fun <T> withMuxLockOpen(block: () -> T): T = synchronized(muxLock) {
        check(!closeBegun) { "MediaSink is closed" }
        checkUsable()
        block()
    }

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
        check(!closeBegun) { "MediaSink is closed" }
        checkUsable()
        val encoderName = codecLookups.encoderFor(spec.codec, spec.encoder)
        // The pool of a VA-API encoder, which takes hardware frames only (#218).
        var frames: NativeDeviceFrames? = null
        val codecCtx = try {
            newEncoderContext(encoderName) { codec, cc ->
                ffkmp_codecctx_set_video(
                    cc,
                    spec.width, spec.height,
                    pixelFormatToAv(spec.pixelFormat),
                    spec.frameRate.num, spec.frameRate.den,
                    spec.frameRate.den, spec.frameRate.num,  // time_base = inverse of frame rate
                    spec.bitrateBps,
                    spec.keyframeIntervalFrames,
                )
                spec.color?.encoderValues()?.let { (primaries, transfer, matrix, range, chroma) ->
                    check0(ffkmp_codecctx_set_color(cc, primaries, transfer, matrix, range, chroma), "encoder colour")
                }
                spec.sampleAspectRatio?.let { sar ->
                    check0(ffkmp_codecctx_set_sample_aspect_ratio(cc, sar.num, sar.den), "encoder sample aspect ratio")
                }
                spec.hdr?.let { hdr -> applyHdr(cc, hdr) }
                // A 10-bit HEVC spec asks for Main10 (#274).
                impliedProfileOption(spec)?.let { (k, v) -> check0(ffkmp_codecctx_set_opt(cc, k, v), "encoder profile") }
                spec.options.forEach { (k, v) -> check0(ffkmp_codecctx_set_opt(cc, k, v), "av_opt_set ('$k')") }
                deviceFormat?.let { format ->
                    check0(ffkmp_codecctx_use_videotoolbox_frames(cc, pixelFormatToAv(format)), "encoder hardware frames")
                }
                hardwareFramesType(encoderName)?.let { type ->
                    val format = hardwareFramesFormat(spec.pixelFormat) ?: throw noHardwareFramesFormat(encoderName, spec.pixelFormat)
                    frames = NativeDeviceFrames.open(type, format, spec.width, spec.height).also { it.attachTo(cc) }
                }
            }
        } catch (failure: Throwable) {
            frames?.close()
            throw failure
        }
        val stream = try {
            newStreamFor(codecCtx, spec.sampleAspectRatio, spec.frameRate)
        } catch (failure: Throwable) {
            frames?.close()
            throw failure
        }
        val core = EncoderCore(
            sink = this,
            codecCtx = codecCtx,
            stream = stream,
            // Read back from the OPENED context, never assumed from the spec: avcodec_open2 is
            // free to adjust time_base, and a stale value here would rescale every packet
            // against the wrong base (wrong playback speed) while newStreamFor, which reads it
            // properly, told the muxer the real one.
            codecTimeBase = codecCtxTimeBase(codecCtx),
            isAudio = false,
            device = frames,
        )
        encoderCores += core
        // Its first frame decides the origin with the copied streams, so they wait for it.
        origin.addLane(awaited = true)
        VideoEncoder(core)
    }

    /**
     * Gives [encoder]'s stream the display matrix of [stream] in [source], so an encoded picture
     * keeps the source's orientation and a phone's portrait clip still plays upright (#270). Before
     * the header; nothing happens when the source has no matrix.
     */
    internal fun inheritOrientation(encoder: VideoEncoder, source: MediaSource, stream: StreamInfo): Unit = synchronized(muxLock) {
        check(!headerWritten) { "The orientation must be set before the muxer writes its header." }
        val sourcePar = source.codecparOf(stream) ?: return@synchronized
        val par = ffkmp_stream_codecpar(encoder.core.outputStream)
            ?: throw FFmpegException(FFmpegError.Internal("Encoded stream missing codecpar"))
        check0(ffkmp_codecpar_copy_display_matrix(par, sourcePar), "display matrix copy")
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
        check(!closeBegun) { "MediaSink is closed" }
        checkUsable()
        check(!headerWritten) { "Cannot add streams after the muxer has started writing." }
        // Before the stream goes in, so a refusal leaves the sink usable and the file untouched (#146).
        refuseCopyFromOwnFile(source)

        val sourcePar = source.codecparOf(stream)
            ?: throw FFmpegException(FFmpegError.Internal("Stream ${stream.index} has no codec parameters"))
        val outStream = ffkmp_fmt_new_stream(ctx, null)
            ?: throw FFmpegException(FFmpegError.Internal("avformat_new_stream returned NULL"))
        // From here the format context HAS a new stream in it and FFmpeg cannot take one back, so
        // every failure below leaves a half-configured stream in the muxer. Without the poison the
        // sink still looked usable and the next call wrote against it. newStreamFor already
        // poisoned; this path mutates identically and was left out.
        try {
            // The only way to reach the poison below from a test. Inert unless a
            // test armed it, and self-disarming, so production always takes the false branch.
            MuxFaults.failIfArmed("addCopyStream/native")
            val outPar = ffkmp_stream_codecpar(outStream)
                ?: throw FFmpegException(FFmpegError.Internal("New stream missing codecpar"))
            check0(ffkmp_codecpar_copy_for_mux(outPar, sourcePar), "avcodec_parameters_copy")
            // The packets keep their bytes; this keeps what names them: language, title and every
            // other tag, and the disposition flags.
            check0(ffkmp_stream_copy_identity(outStream, source.streamOf(stream)), "stream identity copy")
            // Seed the output time-base with the input's, or with the samples for audio that is
            // counted (#154); the muxer may still rewrite it in avformat_write_header, which is
            // why writeRebased re-reads it per packet.
            val requested = AudioCopyTimeline.timeBaseFor(stream.timeBase, stream.audio?.sampleRate ?: 0)
            ffkmp_stream_set_time_base(outStream, requested.num, requested.den)
        } catch (error: Throwable) {
            poison(error)
        }

        declaredStreams += 1
        CopyStream(
            sink = this,
            stream = outStream,
            sourceTimeBase = stream.timeBase,
            sourceIndex = stream.index,
            // Subtitle and data streams are sparse, so the origin does not wait for them.
            lane = origin.addLane(awaited = stream.type == MediaType.Audio || stream.type == MediaType.Video),
            sampleRate = stream.audio?.sampleRate ?: 0,
        )
    }

    /**
     * An output stream that carries the text subtitle [stream] converted to [codec], for
     * `Transcoder`'s subtitleCodec. It keeps the stream's language, title and disposition, and its
     * packets arrive on the input stream's time base, so they write like copied packets.
     */
    internal fun addSubtitleConversion(source: MediaSource, stream: StreamInfo, codec: CodecId): SubtitleConversion =
        synchronized(muxLock) {
            check(!closeBegun) { "MediaSink is closed" }
            checkUsable()
            check(!headerWritten) { "Cannot add streams after the muxer has started writing." }
            val outStream = ffkmp_fmt_new_stream(ctx, null)
                ?: throw FFmpegException(FFmpegError.Internal("avformat_new_stream returned NULL"))
            // A new stream is in the muxer from here, so a failure poisons the sink, as in addCopyStream.
            var converter: CPointer<kc_subtitle_converter>? = null
            try {
                val outPar = ffkmp_stream_codecpar(outStream)
                    ?: throw FFmpegException(FFmpegError.Internal("New stream missing codecpar"))
                converter = source.openSubtitleConverter(stream, codec, outPar)
                check0(ffkmp_stream_copy_identity(outStream, source.streamOf(stream)), "stream identity copy")
                ffkmp_stream_set_time_base(outStream, stream.timeBase.num, stream.timeBase.den)
            } catch (error: Throwable) {
                converter?.let(::freeSubtitleConverter)
                poison(error)
            }
            declaredStreams += 1
            SubtitleConversion(
                CopyStream(
                    sink = this,
                    stream = outStream,
                    sourceTimeBase = stream.timeBase,
                    sourceIndex = stream.index,
                    lane = origin.addLane(awaited = false),
                    sampleRate = 0,
                ),
                converter,
            )
        }

    @Throws(FFmpegException::class)
    public actual fun addAudioEncoder(spec: AudioEncoderSpec): AudioEncoder = withLoggedReason { addAudioEncoderLogged(spec) }

    private fun addAudioEncoderLogged(spec: AudioEncoderSpec): AudioEncoder = synchronized(muxLock) {
        requireNoTypedAudioOptionCollision(spec)
        requireLayoutMatchesChannels(spec)
        check(!closeBegun) { "MediaSink is closed" }
        checkUsable()
        var negotiatedFormat = spec.sampleFormat
        val codecCtx = newEncoderContext(codecLookups.encoderFor(spec.codec, spec.encoder)) { codec, cc ->
            if (negotiatedFormat == SampleFormat.None) {
                val first = ffkmp_codec_first_sample_fmt(codec)
                if (first < 0) throw FFmpegException(
                    FFmpegError.Internal("Encoder for '${spec.codec.name}' does not advertise sample formats; set AudioEncoderSpec.sampleFormat explicitly")
                )
                negotiatedFormat = sampleFormatFromAv(first)
            }
            ffkmp_codecctx_set_audio(
                cc,
                spec.sampleRate,
                sampleFormatToAv(negotiatedFormat),
                spec.channels,
                spec.bitrateBps,
            )
            spec.channelLayoutMask?.let { mask -> check0(ffkmp_codecctx_set_ch_layout_mask(cc, mask), "encoder channel layout") }
            spec.options.forEach { (k, v) -> check0(ffkmp_codecctx_set_opt(cc, k, v), "av_opt_set ('$k')") }
        }
        val stream = newStreamFor(codecCtx)
        val core = EncoderCore(
            sink = this,
            codecCtx = codecCtx,
            stream = stream,
            codecTimeBase = codecCtxTimeBase(codecCtx),
            isAudio = true,
        )
        encoderCores += core
        origin.addLane(awaited = true)
        AudioEncoder(
            core = core,
            frameSize = ffkmp_codecctx_frame_size(codecCtx),
            sampleFormat = negotiatedFormat,
            // Report what the encoder actually opened with, not what was asked for, because callers
            // (Transcoder builds its aformat pin from these) must resample to the real values.
            sampleRate = ffkmp_codecctx_sample_rate(codecCtx).takeIf { it > 0 } ?: spec.sampleRate,
            channels = ffkmp_codecctx_channels(codecCtx).takeIf { it > 0 } ?: spec.channels,
            channelLayoutMask = ffkmp_codecctx_ch_layout_mask(codecCtx).takeIf { it != 0L },
        )
    }

    /** The time-base the OPENED context settled on; authoritative for all pts math. */
    private fun codecCtxTimeBase(codecCtx: CPointer<kc_codec_ctx>): Rational = memScoped {
        val n = alloc<IntVar>(); val d = alloc<IntVar>()
        ffkmp_codecctx_time_base(codecCtx, n.ptr, d.ptr)
        Rational(n.value.takeIf { it != 0 } ?: 1, d.value.takeIf { it != 0 } ?: 1)
    }

    /** Find + configure + open one encoder context; [configure] sets type-specific fields. */
    private inline fun newEncoderContext(
        codecName: String,
        configure: (codec: CPointer<kc_codec>, cc: CPointer<kc_codec_ctx>) -> Unit,
    ): CPointer<kc_codec_ctx> {
        check(!headerWritten) { "Cannot add encoders after the muxer has started writing." }
        check(!closed) { "MediaSink is closed" }

        // Typed, not Internal. A missing encoder is a condition a caller handles (fall back to
        // software, pick another codec, name the build), and `when (error)` can only reach it if the
        // kind survives. The JVM twin was converted; this half was missed.
        val codec = ffkmp_find_encoder_by_name(codecName)
            ?: throw FFmpegException(FFmpegError.EncoderNotFound(0, "No encoder named '$codecName'." + encoderElsewhere(codecName)))
        val codecCtx = ffkmp_codecctx_alloc(codec)
            ?: throw FFmpegException(FFmpegError.Internal("avcodec_alloc_context3 returned NULL"))
        try {
            configure(codec, codecCtx)
            if (ffkmp_oformat_global_header(ctx) == 1) {
                ffkmp_codecctx_set_global_header(codecCtx)
            }
            check0(ffkmp_codecctx_open(codecCtx, codec), "avcodec_open2 (encoder)")
            return codecCtx
        } catch (t: Throwable) {
            ffkmp_codecctx_free(codecCtx)
            throw t
        }
    }

    /**
     * Create the muxer stream for an opened encoder context and copy its parameters over. A
     * [sampleAspectRatio] goes on the stream too, because Matroska reads the stream's and never
     * the codec parameters'. A video encoder's [frameRate] goes on it as the average rate, as
     * FFmpeg's command line does: the encoder hands back packets with no duration, and the muxer
     * gives each one frame at that rate, so the last frame does not end where it starts (#143).
     */
    private fun newStreamFor(
        codecCtx: CPointer<kc_codec_ctx>,
        sampleAspectRatio: Rational? = null,
        frameRate: Rational? = null,
    ): CPointer<kc_stream> {
        var mutated = false
        try {
            val stream = ffkmp_fmt_new_stream(ctx, null)
                ?: throw FFmpegException(FFmpegError.Internal("avformat_new_stream returned NULL"))
            // From here the format context HAS a new stream in it and nothing can take it back.
            mutated = true
            val par = ffkmp_stream_codecpar(stream)
                ?: throw FFmpegException(FFmpegError.Internal("New stream missing codecpar"))
            check0(ffkmp_codecpar_from_context(par, codecCtx), "avcodec_parameters_from_context")
            sampleAspectRatio?.let { sar ->
                check0(ffkmp_stream_set_sample_aspect_ratio(stream, sar.num, sar.den), "stream sample aspect ratio")
            }
            frameRate?.let { rate ->
                check0(ffkmp_stream_set_avg_frame_rate(stream, rate.num, rate.den), "stream frame rate")
            }
            val tb = codecCtxTimeBase(codecCtx)
            ffkmp_stream_set_time_base(stream, tb.num, tb.den)
            declaredStreams += 1
            return stream
        } catch (t: Throwable) {
            ffkmp_codecctx_free(codecCtx)
            if (mutated) poison(t)
            throw t
        }
    }

    @Throws(FFmpegException::class)
    public actual fun setChapters(chapters: List<Chapter>): Unit = synchronized(muxLock) {
        check(!headerWritten) { "Chapters must be set before the muxer writes its header." }
        check(!closeBegun) { "MediaSink is closed" }
        checkUsable()
        addChapters(chapters)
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
        chapters.forEach { chapter ->
            memScoped {
                val tags = chapter.metadata.entries.toList()
                val keys = allocArray<CPointerVar<ByteVar>>(tags.size)
                val values = allocArray<CPointerVar<ByteVar>>(tags.size)
                tags.forEachIndexed { index, (key, value) ->
                    keys[index] = key.cstr.ptr
                    values[index] = value.cstr.ptr
                }
                check0(
                    ffkmp_fmt_add_chapter(ctx, chapter.id, chapter.startMicros, chapter.endMicros, keys, values, tags.size),
                    "adding chapter ${chapter.id}",
                )
            }
        }
    }

    @Throws(FFmpegException::class)
    public actual fun setMetadata(metadata: Map<String, String>): Unit = synchronized(muxLock) {
        check(!headerWritten) { "Metadata must be set before the muxer writes its header." }
        check(!closeBegun) { "MediaSink is closed" }
        // A POISONED sink refuses here too, matching the JVM backend, whose setMetadata has always
        // gone through its usability check. The two disagreed until 2026-08-30: this one asked only
        // whether the sink was closed, so a sink holding a half-configured stream accepted metadata
        // and went on looking usable, which is the exact impression the poison exists to remove.
        // Writing a title into a container whose stream table will never describe its contents buys
        // nothing, and the conservative reading is the one worth having on both backends.
        //
        // Under muxLock for the same reason every other muxer touch is: av_dict_set mutates the
        // format context, and this was the one entry point that read the poison flag and the header
        // state without holding the lock that guards them.
        checkUsable()
        metadata.forEach { (k, v) ->
            check0(ffkmp_fmt_set_metadata(ctx, k, v), "av_dict_set (metadata '$k')")
        }
    }

    internal fun ensureHeaderWritten(): Unit = synchronized(muxLock) {
        check(!closed) { "MediaSink is closed" }
        // A poisoned sink's stream table does not describe its contents, so no header is started:
        // the avio_open before it would truncate the output first (#216).
        checkUsable()
        when (headerState) {
            HeaderState.Written -> return
            HeaderState.Failed -> throw FFmpegException(
                FFmpegError.Internal("The muxer header failed to write earlier, so this sink is unusable")
            )
            HeaderState.NotWritten -> {}
        }
        // A source's chapters are placed against the origin, and held packets are written once
        // the header is, so a header that carries either decides the origin now. With nothing
        // shown yet that is the requested start, so whatever the output writes later shares the
        // chapters' origin.
        if (!origin.isSettled && (origin.isHolding || sourceChapters != null)) {
            origin.settle(fallback = sourceChapters?.requestedOriginMicros ?: 0L)
        }
        // Flip to Failed BEFORE attempting: if avio_open/write_header throws, close() must
        // NOT call av_write_trailer on a context whose header never landed (undefined
        // behavior in FFmpeg). Only a successful write_header reaches Written.
        headerState = HeaderState.Failed
        sourceChapters?.let { pending ->
            sourceChapters = null
            addChapters(pending.placedAt(origin.micros))
        }
        // The log lines are attached when the capture ends, and the header's cause is read from
        // them, so the failure is typed outside it (#200).
        try {
            withLoggedReason {
                // A byte sink's output is already open: its bytes go to the caller, not to a path.
                outputPath?.let { path -> check0(ffkmp_fmt_io_open(ctx, path), "avio_open") }
                val rc = ffkmp_fmt_write_header(ctx)
                if (rc < 0) throw explained(avError(rc))
            }
        } catch (failure: FFmpegException) {
            throw headerFailure(failure, byteSink?.sink?.seekable)
        }
        headerState = HeaderState.Written
        releaseHeld()
    }

    internal fun writePacket(packet: CPointer<kc_packet>): Unit = synchronized(muxLock) {
        // A writer that blocked on this lock while close ran must not hand its packet to the
        // freed muxer. close() frees under this lock and sets the flag there, so a late writer
        // fails typed instead.
        check(!closed) { "MediaSink is closed" }
        ensureHeaderWritten()
        val rc = ffkmp_fmt_write_frame(ctx, packet)
        if (rc < 0) throw explained(avError(rc))
    }

    /** [error] as an exception, with what the byte sink threw, when it threw, as its cause. */
    private fun explained(error: FFmpegError): FFmpegException = FFmpegException(error, byteSink?.takeFailure())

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
        var firstFailure: Throwable? = null
        fun note(failure: Throwable) {
            val first = firstFailure
            if (first == null) firstFailure = failure else first.addSuppressed(failure)
        }
        val cores = synchronized(muxLock) {
            if (closeBegun) return
            closeBegun = true
            encoderCores.toList().also { encoderCores.clear() }
        }
        // Each encoder is finished and closed under its own lock, which also waits for an encode
        // in flight on another thread. Never under muxLock: an encode holds its encoder's lock and
        // then takes muxLock for its writes.
        try {
            // Flush BEFORE freeing the contexts. Encoders buffer (libx264's lookahead holds tens
            // of frames); freeing without an EOF drain silently truncates the tail. The FIRST flush
            // error is retained and thrown after cleanup: one encoder failing is not a reason to
            // skip draining the others or the trailer for what did land.
            if (cores.isNotEmpty()) {
                // The flush packet is borrowed, not owed: a failed allocation is one more failure
                // to report, and every cleanup below still runs (#112).
                runCatching {
                    withPacket { packet ->
                        cores.forEach { core -> runCatching { core.finish(packet) }.exceptionOrNull()?.let(::note) }
                    }
                }.exceptionOrNull()?.let(::note)
            }
        } finally {
            cores.forEach { val _ = runCatching { it.close() } }
        }
        val trailerRc = synchronized(muxLock) {
            var rc = 0
            try {
                // Declared streams and no packet means the header never wrote itself on demand.
                // The sink still owes a real container: header now, trailer below, or an explicit
                // failure. Copied packets still waiting for the origin go out before the trailer,
                // deciding it if nothing has.
                val owesHeader = headerState == HeaderState.NotWritten && declaredStreams > 0
                // A poisoned sink owes no container: its output is left as it was (#216).
                if (failure == null && headerState != HeaderState.Failed && (owesHeader || origin.isHolding)) {
                    runCatching { settleOrigin() }.exceptionOrNull()?.let(::note)
                }
                if (headerState == HeaderState.Written) {
                    rc = ffkmp_fmt_write_trailer(ctx)
                }
            } finally {
                origin.discard()
                memScoped {
                    val pp = alloc<CPointerVar<kc_fmt_ctx>>().also { it.value = ctx }
                    // The output file's own close. A trailer that wrote fine can still be lost
                    // when the final flush hits a full disk, and discarding this reported that
                    // file as written. The trailer's own error wins when both fail:
                    // it happened first and describes the container, not the medium.
                    val closeRc = if (byteSink != null) ffkmp_fmt_free_output_io(pp.ptr) else ffkmp_fmt_free_output(pp.ptr)
                    if (rc >= 0 && closeRc < 0) rc = closeRc
                }
                closed = true
            }
            rc
        }
        // The byte sink's own flush and close, once the muxer let go of it; a failure there is the
        // last word on whether the bytes arrived.
        val finishFailure = byteSink?.let { sink -> runCatching { sink.finish() }.exceptionOrNull() }
        firstFailure?.let { failure ->
            finishFailure?.let(failure::addSuppressed)
            throw failure
        }
        // A failed trailer means the file on disk is broken (e.g. mp4 moov never written), and
        // surfacing that beats handing the caller a corrupt output with a green checkmark.
        // The custom output's own failure stays reachable beside the container's (#112).
        if (trailerRc < 0) throw explained(avError(trailerRc)).also { e -> finishFailure?.takeIf { it !== e }?.let(e::addSuppressed) }
        finishFailure?.let { throw it }
    }

    public actual companion object {
        @Throws(FFmpegException::class)
        public actual fun open(sink: MediaByteSink, format: String, options: Map<String, String>): MediaSink =
            withLoggedReason { openByteSink(sink, format, options) }

        private fun openByteSink(sink: MediaByteSink, format: String, options: Map<String, String>): MediaSink {
            // The FFmpeg identity gate. Before the first allocation.
            requireCompatibleFFmpeg()
            val state = ByteSinkState(sink)
            val ctx = try {
                allocOutputIo(state, format)
            } catch (error: Throwable) {
                state.ref.dispose()
                throw if (error is FFmpegException) outputAllocFailure(error, format, null) else error
            }
            ffkmp_fmt_avoid_negative_ts(ctx)
            try {
                refuseSecondPassOnByteSink(options)
                options.forEach { (k, v) ->
                    check0(ffkmp_fmt_set_opt(ctx, k, v), "av_opt_set (muxer option '$k')")
                }
            } catch (t: Throwable) {
                memScoped {
                    val pp = alloc<CPointerVar<kc_fmt_ctx>>().also { it.value = ctx }
                    ffkmp_fmt_free_output_io(pp.ptr)
                }
                state.ref.dispose()
                throw t
            }
            return MediaSink(ctx, outputPath = null, byteSink = state)
        }

        @Throws(FFmpegException::class)
        public actual fun open(path: String, format: String?, options: Map<String, String>): MediaSink =
            withLoggedReason { openPath(path, format, options) }

        private fun openPath(path: String, format: String?, options: Map<String, String>): MediaSink {
            // The FFmpeg identity gate. Before the first allocation.
            requireCompatibleFFmpeg()
            val arena = kotlinx.cinterop.Arena()
            val ctxVar = arena.allocPointerTo<kc_fmt_ctx>()
            val rc = ffkmp_fmt_alloc_output2(ctxVar.ptr, path, format)
            if (rc < 0) { arena.clear(); throw outputAllocFailure(FFmpegException(avError(rc)), format, path) }
            val ctx = ctxVar.value
            arena.clear()
            if (ctx == null) throw FFmpegException(FFmpegError.Internal("alloc_output returned NULL"))
            // Streams are rebased against ONE shared origin (claimBaseMicros), which preserves the
            // relative A/V offset but lets a stream that begins before the claiming one land at a
            // negative timestamp. AAC priming is the usual source, and its negative start is what
            // tells a decoder to drop it, so each muxer keeps its own policy (see the C helper).
            ffkmp_fmt_avoid_negative_ts(ctx)
            try {
                options.forEach { (k, v) ->
                    check0(ffkmp_fmt_set_opt(ctx, k, v), "av_opt_set (muxer option '$k')")
                }
            } catch (t: Throwable) {
                memScoped {
                    val pp = alloc<CPointerVar<kc_fmt_ctx>>().also { it.value = ctx }
                    ffkmp_fmt_free_output(pp.ptr)
                }
                throw t
            }
            return MediaSink(ctx, path)
        }
    }
}

/**
 * Shared encode loop for video + audio: pts normalization, EAGAIN-correct send/receive
 * interleaving, packet rescale to the muxer's stream time-base, flush.
 */
internal actual class EncoderCore(
    private val sink: MediaSink,
    private val codecCtx: CPointer<kc_codec_ctx>,
    private val stream: CPointer<kc_stream>,
    private val codecTimeBase: Rational,
    private val isAudio: Boolean,
    /** The pool that a VA-API encoder takes its pictures from. The encoder uploads each software frame to it (#218). */
    private val device: DeviceFrames? = null,
) {
    /** The output stream this encoder writes, for a setting that must reach it before the header. */
    internal val outputStream: CPointer<kc_stream> get() = stream

    /**
     * Held for every codec call and every state change here, so [close], and the sink's close
     * through it, waits for an encode in flight instead of freeing the codec under it. Internal so
     * a test can see an encode holding it.
     */
    internal val lock = SynchronizedObject()

    private var closed = false
    private val streamIndex = ffkmp_stream_index(stream)
    private var lastPts = Long.MIN_VALUE
    private var basePts = Long.MIN_VALUE

    /**
     * Sample count of the audio frame that produced [lastPts], which is how far the timeline runs
     * past it. Kept in a field because the step a synthetic timestamp needs is the PREVIOUS frame's
     * duration, and by the time the next frame arrives that number is gone.
     */
    private var lastSampleCount = 0
    actual var framesEncoded: Long = 0; private set

    /**
     * Where this encoder is in its one-way life.
     *
     * A driven-to-the-end encoder has flushed its codec. Offering it a second flow used to look
     * like it worked: every frame was consumed and closed, the count went up, and nothing at all
     * was written, because the codec was already drained.
     */
    private var driving = false
    private var drained = false

    /** True once `encode` fed this encoder frame by frame. A drive is then refused (#198). */
    private var pushing = false

    /** Enters frame-by-frame mode, or refuses when a drive runs or the encoder is spent. */
    fun beginPush(): Unit = synchronized(lock) {
        check(!closed) { "Encoder is closed" }
        check(!drained) { "This encoder was already finished and takes no more frames" }
        check(!driving) { "This encoder is being driven by a flow, so encode cannot feed it as well" }
        pushing = true
    }

    /** Whether a `finish` has work to do: false once the encoder is spent or closed. */
    fun beginFinishPush(): Boolean = synchronized(lock) {
        check(!driving) { "This encoder is being driven by a flow, which finishes it on its own" }
        !closed && !drained
    }

    fun beginDrive(): Unit = synchronized(lock) {
        check(!closed) { "Encoder is closed" }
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
    fun endDrive(): Unit = synchronized(lock) {
        drained = true
    }

    /** Releases the one-drive-at-a-time guard, on every path including failure. */
    fun releaseDrive(): Unit = synchronized(lock) {
        driving = false
    }

    /**
     * Where the output timeline currently ENDS, in microseconds. 0 until the first frame.
     * The last frame's own extent is included: measuring only its start left successful work
     * finishing below 100 percent.
     */
    actual val outputMicros: Long
        get() = if (lastPts == Long.MIN_VALUE) 0
        else ffkmp_rescale_q(lastPts + stepPastLastPts(), codecTimeBase.num, codecTimeBase.den, 1, 1_000_000)

    /** Encode one frame, converting its pixel format to the encoder's if needed. Closes [frame]. */
    actual fun encode(handle: PacketHandle, frame: Frame): Unit = synchronized(lock) {
        val packet = handle.pointer
        check(!closed) { "Encoder is closed" }
        check(!drained) { "This encoder was already drained; its codec cannot accept more frames" }
        sink.checkNotClosing()
        try {
            // Inside the ownership scope, not before it. This function consumes the frame on every
            // path, and a restamp that threw used to escape before the `finally` existed, leaking
            // the frame it had promised to close.
            // The media type this encoder was built for. A video frame handed to an audio encoder
            // reached FFmpeg and was interpreted as samples, which is a wrong answer rather than a
            // refusal.
            val wanted = if (isAudio) MediaType.Audio else MediaType.Video
            require(frame.info.type == wanted) {
                "this encoder encodes $wanted and was given a ${frame.info.type} frame"
            }
            // The frame's lease spans the restamp, the conversion and the whole send/drain, so a
            // concurrent close waits at the frame's lock instead of freeing the AVFrame under the
            // encoder. Lock order is this encoder, the frame, then the mux lock inside the drain's
            // writes; nothing takes them the other way round.
            frame.withNative { native ->
                restampPts(frame)
                val uploaded = device?.takeIf { !frame.info.isHardware }?.let { pool ->
                    requireEncoderSize(native)
                    pool.upload(frame)
                }
                if (uploaded != null) {
                    try {
                        uploaded.withNative { sendAndDrain(packet, it) }
                    } finally {
                        uploaded.close()
                    }
                    return@withNative
                }
                val converted = if (isAudio) null else conversionFor(native)
                if (converted != null) {
                    try {
                        sendAndDrain(packet, converted)
                    } finally {
                        ffkmp_frame_free(converted)
                    }
                } else {
                    sendAndDrain(packet, native)
                }
            }
        } finally {
            frame.close()
        }
        framesEncoded += 1
    }

    /**
     * Video frames do NOT necessarily arrive in the encoder's pixel format: a filter graph's
     * buffersink is left unconstrained on purpose (so `scale`/`overlay` can negotiate freely), and
     * an unfiltered passthrough hands over whatever the decoder produced, and 10-bit sources are the
     * common case. Converting here is what makes "no videoFilter" and "filter chain without a
     * trailing `format=`" work instead of failing with a bare EINVAL from avcodec_send_frame.
     *
     * Returns a freshly allocated frame the caller must free, or null when no conversion is needed.
     * Geometry mismatches are NOT silently rescaled; that is a caller error worth a clear message.
     */
    private fun conversionFor(native: CPointer<kc_frame>): CPointer<kc_frame>? {
        requireEncoderSize(native)
        val want = ffkmp_codecctx_pix_fmt(codecCtx)
        val have = ffkmp_frame_format(native)
        if (want < 0 || have < 0 || want == have) return null
        // Made with the matrix and in the range the encoder declares, which a frame from RGBA
        // bytes otherwise took from its height and its own range (#195).
        return ffkmp_frame_convert_for_encoder(native, codecCtx)
            ?: throw FFmpegException(
                FFmpegError.Internal(
                    "Could not convert frame from ${pixelFormatFromAv(have).name} to " +
                        "${pixelFormatFromAv(want).name} for the encoder",
                ),
            )
    }

    /** Refuses a frame of another size than the encoder's. */
    private fun requireEncoderSize(native: CPointer<kc_frame>) {
        // Geometry is checked FIRST and unconditionally. Folding it into the pixel-format branch
        // would skip it whenever the formats already agree, and several encoders (mpeg4 among
        // them) happily accept a wrong-sized frame and produce a corrupt stream rather than
        // failing, so there is no backstop behind this check.
        val frameW = ffkmp_frame_width(native)
        val frameH = ffkmp_frame_height(native)
        val encW = ffkmp_codecctx_width(codecCtx)
        val encH = ffkmp_codecctx_height(codecCtx)
        if (frameW > 0 && frameH > 0 && (frameW != encW || frameH != encH)) {
            throw FFmpegException(
                FFmpegError.InvalidArgument(
                    0,
                    "Frame is ${frameW}x$frameH but the encoder was opened for ${encW}x$encH. " +
                        "KiteFFmpeg converts pixel formats for you but never silently rescales, so " +
                        "match VideoEncoderSpec.width/height to the filter graph's output, or add " +
                        "a scale= stage to the filter chain.",
                ),
            )
        }
    }

    /** Signal EOF to the encoder and write out everything it still buffers. */
    actual fun finish(handle: PacketHandle): Unit = synchronized(lock) {
        val packet = handle.pointer
        // No-op on a spent encoder: MediaSink.close finishes every core, including ones already
        // driven to completion and closed, and that must not read as a lost tail.
        if (closed || drained) return
        sendAndDrain(packet, null)
    }

    /**
     * Rescale the frame's pts from its own time-base onto the encoder's and rebase the
     * timeline to start at zero (trimmed inputs would otherwise produce a file whose first
     * frame sits at the trim offset). The base offset is SHARED across the sink's streams
     * ([MediaSink.claimBaseMicros]) so the relative A/V offset survives the rebase. Frames
     * with no pts fall back to a synthetic timeline: one tick per frame for video, and for audio
     * each frame starting where the previous one ended ([stepPastLastPts]). Output must be
     * strictly monotonic because both libx264 and muxers reject non-increasing pts: an audio frame
     * that overlaps the previous one is moved to where that one ended, and a video frame with its
     * own timestamp on a tick already taken is refused ([refuseSharedTick]).
     */
    private fun restampPts(frame: Frame) {
        val raw = ffkmp_frame_pts(frame.checkedNative)
        val sourceTb = frame.streamTimeBase
        val sampleCount = if (isAudio) ffkmp_frame_nb_samples(frame.checkedNative) else 0
        var pts = if (raw == FrameInfo.NOPTS) {
            if (lastPts == Long.MIN_VALUE) 0
            else lastPts + stepPastLastPts()
        } else {
            val rescaled = ffkmp_rescale_q(raw, sourceTb.num, sourceTb.den, codecTimeBase.num, codecTimeBase.den)
            if (basePts == Long.MIN_VALUE) {
                val rawMicros = ffkmp_rescale_q(raw, sourceTb.num, sourceTb.den, 1, 1_000_000)
                val baseMicros = sink.claimBaseMicros(rawMicros)
                basePts = ffkmp_rescale_q(baseMicros, 1, 1_000_000, codecTimeBase.num, codecTimeBase.den)
            }
            rescaled - basePts
        }
        // Force strictly increasing output. The step matters: the codec time-base is 1/sample_rate
        // for audio, so a one-TICK bump would collapse a whole 1024-sample AAC frame into a single
        // sample and desync everything after it. Advance by the duration of the frame already
        // written instead, which is exactly where this one begins. A video frame with its own
        // timestamp is not moved at all: see refuseSharedTick.
        if (lastPts != Long.MIN_VALUE && pts <= lastPts) {
            if (!isAudio && raw != FrameInfo.NOPTS) refuseSharedTick(pts)
            pts = lastPts + stepPastLastPts()
        }
        lastPts = pts
        lastSampleCount = sampleCount
        ffkmp_frame_set_pts(frame.checkedNative, pts)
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

    /**
     * Where the timeline stands after [lastPts], in codec time-base ticks: the duration of the
     * frame that SET lastPts, never the duration of the one now being stamped. Audio measures that
     * in samples and its codec time-base is 1/sample_rate, so 960 samples followed by 1024 must
     * land at 0 and 960, because 960 is where the first frame ended; stepping by the current
     * frame's count would put the second at 1024 and shift everything after it. Video steps one
     * tick, its time-base being the inverse of the frame rate.
     */
    private fun stepPastLastPts(): Long =
        if (isAudio) lastSampleCount.toLong().coerceAtLeast(1) else 1L

    /**
     * `avcodec_send_frame` returning EAGAIN means the output queue is full; drain packets and
     * retry the SAME frame. The previous implementation dropped the frame on EAGAIN.
     */
    private fun sendAndDrain(packet: CPointer<kc_packet>, frame: CPointer<kc_frame>?) {
        val eagain = FFErrors.EAGAIN
        val eof = FFErrors.EOF
        while (true) {
            val sendRc = ffkmp_codecctx_send_frame(codecCtx, frame)
            when {
                sendRc == 0 || sendRc == eof -> { drain(packet); return }
                sendRc == eagain -> drain(packet)  // output full → drain, then resend
                else -> throw FFmpegException(avError(sendRc))
            }
        }
    }

    private fun drain(packet: CPointer<kc_packet>) {
        val eagain = FFErrors.EAGAIN
        val eof = FFErrors.EOF
        while (true) {
            val recRc = ffkmp_codecctx_receive_packet(codecCtx, packet)
            if (recRc == eagain || recRc == eof) return
            if (recRc < 0) throw FFmpegException(avError(recRc))
            // The muxer may rewrite stream time-bases inside avformat_write_header (mp4 turns
            // 1/30 into 1/15360). The header MUST be on disk before we read the stream tb below,
            // or the first packet gets rescaled against the stale pre-header value.
            sink.ensureHeaderWritten()
            ffkmp_packet_set_stream_index(packet, streamIndex)
            // Packet pts is in the codec time-base. Convert into the muxer's stream time-base,
            // which avformat_write_header may have rewritten; read it fresh each pass.
            memScoped {
                val n = alloc<IntVar>(); val d = alloc<IntVar>()
                ffkmp_stream_time_base(stream, n.ptr, d.ptr)
                ffkmp_packet_rescale_ts(
                    packet,
                    codecTimeBase.num, codecTimeBase.den,
                    n.value, d.value,
                )
            }
            try {
                sink.writePacket(packet)
            } finally {
                ffkmp_packet_unref(packet)
            }
        }
    }

    fun ensureHeaderWritten() = sink.ensureHeaderWritten()

    fun close(): Unit = synchronized(lock) {
        if (closed) return
        closed = true
        ffkmp_codecctx_free(codecCtx)
        device?.close()
    }
}

public actual class CopyStream internal constructor(
    private val sink: MediaSink,
    private val stream: CPointer<kc_stream>,
    private val sourceTimeBase: Rational,
    internal val sourceIndex: Int,
    /** This stream's place in the sink's origin. */
    private val lane: Int,
    /** The source's sample rate for audio, which counts the samples a packet skips, else 0. */
    private val sampleRate: Int,
) {
    private val streamIndex = ffkmp_stream_index(stream)
    private var baseTs = FrameInfo.NOPTS

    /** True once an audio stream's first timed packet has said where it starts to show. */
    private var audioStarted = false

    /** Copied audio from a clock that cannot state every sample is placed by counting them (#154). */
    private val timeline = if (AudioCopyTimeline.counts(sourceTimeBase, sampleRate)) {
        AudioCopyTimeline(sourceTimeBase, sampleRate)
    } else {
        null
    }

    /**
     * Write one demuxed packet through to the muxer: rebase timestamps so the output starts
     * at ~0 (matters for trimmed copies, since players choke on a stream starting at 95s), then
     * rescale from the source stream's time-base onto whatever the output muxer chose.
     * `av_interleaved_write_frame` takes ownership of the payload; the packet comes back blank.
     */
    @KiteFFmpegLowLevelApi
    public actual fun write(packet: Packet) {
        // A copy, for the reason the expect declaration gives: av_interleaved_write_frame takes
        // ownership of the payload and the rebase rewrites the stream index and the timestamps.
        packet.copy().use { owned -> writeCopyPacket(PacketHandle(owned.native)) }
    }

    // Under the mux lock from start to end: the stream belongs to the muxer that close frees.
    internal fun writeCopyPacket(handle: PacketHandle): Unit = sink.withMuxLockOpen {
        val packet = handle.pointer
        if (sink.isOriginSettled) {
            writeRebased(packet)
        } else {
            // Until the origin is decided the packet waits, as a reference of its own, because
            // the caller's packet is reused once this returns (#153).
            val shown = shownMicros(packet)
            val decoded = decodedMicros(packet)
            val held = ffkmp_packet_clone(packet)
                ?: throw FFmpegException(FFmpegError.OutOfMemory(0, "no packet to hold a copied packet in"))
            // The sink owns it from here, written or freed, even when deciding the origin fails.
            sink.holdCopy(this, lane, held, shown, decoded)
        }
    }

    /**
     * When [packet] starts to show, in microseconds, as FFmpeg reads a stream's start. Audio does
     * not reorder, so it shows from its first packet plus the samples FFmpeg marks to be skipped
     * there, which hide an encoder's priming and cover the packets a demuxer reads before an MP4
     * edit list starts, so later packets add nothing. A picture shows from its presentation time,
     * unless FFmpeg marks it as discarded.
     */
    private fun shownMicros(packet: CPointer<kc_packet>): Long {
        val pts = ffkmp_packet_pts(packet)
        val time = if (pts != FrameInfo.NOPTS) pts else ffkmp_packet_dts(packet)
        if (time == FrameInfo.NOPTS) return OutputOrigin.NOTHING
        if (sampleRate > 0) {
            if (audioStarted) return OutputOrigin.NOTHING
            audioStarted = true
            return audioShownMicros(time, sourceTimeBase, ffkmp_packet_skip_start(packet), sampleRate)
        }
        if (ffkmp_packet_is_discard(packet) != 0) return OutputOrigin.NOTHING
        return ffkmp_rescale_q(time, sourceTimeBase.num, sourceTimeBase.den, 1, 1_000_000)
    }

    /** When [packet] decodes, in microseconds, or nothing when no time says. */
    private fun decodedMicros(packet: CPointer<kc_packet>): Long {
        val dts = ffkmp_packet_dts(packet)
        val time = if (dts != FrameInfo.NOPTS) dts else ffkmp_packet_pts(packet)
        return if (time == FrameInfo.NOPTS) OutputOrigin.NOTHING else ffkmp_rescale_q(time, sourceTimeBase.num, sourceTimeBase.den, 1, 1_000_000)
    }

    /** Writes [packet], which was held for the origin, and frees it. Under the mux lock. */
    internal fun writeHeld(packet: CPointer<kc_packet>) {
        try {
            writeRebased(packet)
        } finally {
            ffkmp_packet_free(packet)
        }
    }

    /**
     * Rebases [packet] on the sink's SHARED origin, so the relative offset between copied and
     * encoded streams survives, rescales it and writes it. Under the mux lock.
     */
    private fun writeRebased(packet: CPointer<kc_packet>) {
        val pts = ffkmp_packet_pts(packet)
        val dts = ffkmp_packet_dts(packet)
        if (baseTs == FrameInfo.NOPTS) {
            baseTs = ffkmp_rescale_q(sink.originMicros, 1, 1_000_000, sourceTimeBase.num, sourceTimeBase.den)
        }
        // Before the stream time base is read below, because avformat_write_header may rewrite it.
        sink.ensureHeaderWritten()
        ffkmp_packet_set_stream_index(packet, streamIndex)
        val (outNum, outDen) = memScoped {
            val n = alloc<IntVar>(); val d = alloc<IntVar>()
            ffkmp_stream_time_base(stream, n.ptr, d.ptr)
            n.value to d.value
        }
        val timeline = timeline
        val position = timeline?.place(
            time = if (pts != FrameInfo.NOPTS) pts else dts,
            skipSamples = ffkmp_packet_skip_start(packet),
            frameSamples = ffkmp_codecpar_audio_frame_samples(ffkmp_stream_codecpar(stream), ffkmp_packet_size(packet)),
            duration = ffkmp_packet_duration(packet),
            originMicros = sink.originMicros,
        ) ?: AudioCopyTimeline.NOTHING
        if (position == AudioCopyTimeline.NOTHING) {
            if (pts != FrameInfo.NOPTS) ffkmp_packet_set_pts(packet, pts - baseTs)
            if (dts != FrameInfo.NOPTS) ffkmp_packet_set_dts(packet, dts - baseTs)
            ffkmp_packet_rescale_ts(packet, sourceTimeBase.num, sourceTimeBase.den, outNum, outDen)
        } else {
            // Audio shows as it decodes, so both times are the counted one, as FFmpeg's command
            // line writes copied audio.
            val at = ffkmp_rescale_q(position, 1, sampleRate, outNum, outDen)
            ffkmp_packet_set_pts(packet, at)
            ffkmp_packet_set_dts(packet, at)
            val length = checkNotNull(timeline).lastSamples
            ffkmp_packet_set_duration(
                packet,
                if (length > 0L) ffkmp_rescale_q(length, 1, sampleRate, outNum, outDen)
                else ffkmp_rescale_q(ffkmp_packet_duration(packet), sourceTimeBase.num, sourceTimeBase.den, outNum, outDen),
            )
        }
        sink.writePacket(packet)
    }
}

/** One text subtitle stream converted to another codec: see [MediaSink.addSubtitleConversion]. */
internal actual class SubtitleConversion(
    private val output: CopyStream,
    private val converter: CPointer<kc_subtitle_converter>,
) : AutoCloseable {
    val sourceIndex: Int get() = output.sourceIndex

    /** Converts one packet of the input stream, and writes the subtitle it completes, if any. */
    actual fun convert(handle: PacketHandle) {
        val packet = handle.pointer
        val converted = ffkmp_packet_alloc() ?: throw FFmpegException(FFmpegError.OutOfMemory(0, "no packet for a converted subtitle"))
        try {
            val rc = ffkmp_subtitle_converter_convert(converter, packet, converted)
            if (rc < 0) throw FFmpegException(avError(rc))
            if (rc == 1) output.writeCopyPacket(PacketHandle(converted))
        } finally {
            ffkmp_packet_free(converted)
        }
    }

    actual override fun close(): Unit = freeSubtitleConverter(converter)
}

private fun freeSubtitleConverter(converter: CPointer<kc_subtitle_converter>) = memScoped {
    val slot = alloc<CPointerVar<kc_subtitle_converter>>()
    slot.value = converter
    ffkmp_subtitle_converter_free(slot.ptr)
}

public actual class VideoEncoder internal constructor(
    internal val core: EncoderCore,
) : AutoCloseable {

    @Throws(FFmpegException::class, CancellationException::class)
    public actual suspend fun drive(input: Flow<Frame>, onProgress: ((framesEncoded: Long) -> Unit)?, progressEveryNFrames: Int) {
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
    private val pushLock = SynchronizedObject()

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
