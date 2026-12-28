package io.github.yuroyami.kiteffmpeg

import cnames.structs.kc_interrupt
import cnames.structs.kc_packet_filter
import cnames.structs.kc_packet_parser
import cnames.structs.kc_subtitle_converter
import ffmpeg.KC_TAKES_CHANNEL_MASKS
import ffmpeg.KC_TAKES_SAMPLE_FORMATS
import ffmpeg.KC_TAKES_SAMPLE_RATES
import ffmpeg.ffkmp_codec_first_sample_fmt
import ffmpeg.ffkmp_codec_takes
import ffmpeg.ffkmp_codecctx_add_content_light
import ffmpeg.ffkmp_codecctx_add_mastering_display
import ffmpeg.ffkmp_codecctx_alloc
import ffmpeg.ffkmp_codecctx_ch_layout_mask
import ffmpeg.ffkmp_codecctx_channels
import ffmpeg.ffkmp_codecctx_frame_size
import ffmpeg.ffkmp_codecctx_free
import ffmpeg.ffkmp_codecctx_height
import ffmpeg.ffkmp_codecctx_open
import ffmpeg.ffkmp_codecctx_pix_fmt
import ffmpeg.ffkmp_codecctx_receive_packet
import ffmpeg.ffkmp_codecctx_sample_rate
import ffmpeg.ffkmp_codecctx_send_frame
import ffmpeg.ffkmp_codecctx_change_bit_rate
import ffmpeg.ffkmp_codecctx_send_keyframe
import ffmpeg.ffkmp_codecctx_set_audio
import ffmpeg.ffkmp_codecctx_set_ch_layout_mask
import ffmpeg.ffkmp_codecctx_set_color
import ffmpeg.ffkmp_codecctx_set_global_header
import ffmpeg.ffkmp_codecctx_set_opt
import ffmpeg.ffkmp_codecctx_set_sample_aspect_ratio
import ffmpeg.ffkmp_codecctx_set_stats_in
import ffmpeg.ffkmp_codecctx_set_video
import ffmpeg.ffkmp_codecctx_stats_out
import ffmpeg.ffkmp_codecctx_time_base
import ffmpeg.ffkmp_codecctx_use_videotoolbox_frames
import ffmpeg.ffkmp_codecctx_width
import ffmpeg.ffkmp_codecpar_describe
import ffmpeg.ffkmp_codecpar_audio_frame_samples
import ffmpeg.ffkmp_codecpar_copy_display_matrix
import ffmpeg.ffkmp_codecpar_copy_for_mux
import ffmpeg.ffkmp_codecpar_from_context
import ffmpeg.ffkmp_codecpar_sample_aspect_ratio
import ffmpeg.ffkmp_codecpar_set_extradata
import ffmpeg.ffkmp_codecpar_set_initial_padding
import ffmpeg.ffkmp_codecpar_video_delay
import ffmpeg.ffkmp_find_encoder_by_name
import ffmpeg.ffkmp_fmt_add_chapter
import ffmpeg.ffkmp_fmt_alloc_output2
import ffmpeg.ffkmp_fmt_avoid_negative_ts
import ffmpeg.ffkmp_fmt_free_output
import ffmpeg.ffkmp_fmt_free_output_files
import ffmpeg.ffkmp_fmt_free_output_io
import ffmpeg.ffkmp_fmt_is_seekable
import ffmpeg.ffkmp_fmt_output_files_error
import ffmpeg.ffkmp_fmt_is_nofile
import ffmpeg.ffkmp_fmt_muxer_name
import ffmpeg.ffkmp_fmt_new_stream
import ffmpeg.ffkmp_fmt_set_metadata
import ffmpeg.ffkmp_fmt_set_opt
import ffmpeg.ffkmp_fmt_set_output_interrupt
import ffmpeg.ffkmp_fmt_write_frame
import ffmpeg.ffkmp_fmt_write_header
import ffmpeg.ffkmp_fmt_size
import ffmpeg.ffkmp_fmt_write_trailer
import ffmpeg.ffkmp_frame_convert_for_encoder
import ffmpeg.ffkmp_frame_set_pts
import ffmpeg.ffkmp_frame_suits_encoder
import ffmpeg.ffkmp_interrupt_raise
import ffmpeg.ffkmp_muxer_holds
import ffmpeg.ffkmp_oformat_dts_step
import ffmpeg.ffkmp_oformat_global_header
import ffmpeg.ffkmp_packet_filter_describe
import ffmpeg.ffkmp_packet_filter_free
import ffmpeg.ffkmp_packet_filter_open
import ffmpeg.ffkmp_packet_filter_receive
import ffmpeg.ffkmp_packet_filter_send
import ffmpeg.ffkmp_packet_filter_time_base
import ffmpeg.ffkmp_packet_parser_free
import ffmpeg.ffkmp_packet_parser_open
import ffmpeg.ffkmp_packet_parser_read
import ffmpeg.ffkmp_stream_codecpar
import ffmpeg.ffkmp_stream_copy_identity
import ffmpeg.ffkmp_stream_cover
import ffmpeg.ffkmp_stream_guess_frame_rate
import ffmpeg.ffkmp_stream_sample_aspect_ratio
import ffmpeg.ffkmp_stream_index
import ffmpeg.ffkmp_stream_is_chapter_text
import ffmpeg.ffkmp_stream_metadata
import ffmpeg.ffkmp_stream_set_attachment
import ffmpeg.ffkmp_stream_set_avg_frame_rate
import ffmpeg.ffkmp_stream_set_cover
import ffmpeg.ffkmp_stream_set_disposition
import ffmpeg.ffkmp_stream_set_id
import ffmpeg.ffkmp_stream_set_field_order
import ffmpeg.ffkmp_stream_set_metadata
import ffmpeg.ffkmp_stream_set_sample_aspect_ratio
import ffmpeg.ffkmp_stream_set_time_base
import ffmpeg.ffkmp_stream_time_base
import ffmpeg.ffkmp_subtitle_converter_convert
import ffmpeg.ffkmp_subtitle_converter_free
import ffmpeg.kc_codec
import ffmpeg.kc_codec_ctx
import ffmpeg.kc_codec_par
import ffmpeg.kc_fmt_ctx
import ffmpeg.kc_stream
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.LongVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.cstr
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value

/** The native half of a [MediaSink]: the muxer's own calls over its pointers. */
private class NativeMuxer(
    private val ctx: CPointer<kc_fmt_ctx>,
    /** The one free that belongs to how [ctx] was made. */
    private val freeOutput: (CPointer<CPointerVar<kc_fmt_ctx>>) -> Int,
) : MuxerBackend {

    override val wantsGlobalHeader: Boolean get() = ffkmp_oformat_global_header(ctx) == 1
    override val dtsStep: Int get() = ffkmp_oformat_dts_step(ctx)

    override fun setOption(key: String, value: String): Int =
        ffkmp_fmt_set_opt(ctx, key.forCArgument(), value.forCArgument())
    override fun setMetadata(key: String, value: String?): Int = ffkmp_fmt_set_metadata(ctx, key, value)

    override val canSeek: Boolean get() = ffkmp_fmt_is_seekable(ctx) != 0

    override fun addChapter(chapter: Chapter): Int = memScoped {
        val tags = chapter.metadata.ffmpegTagPairs().orEmpty()
        val count = tags.size / 2
        val keys = allocArray<CPointerVar<ByteVar>>(count)
        val values = allocArray<CPointerVar<ByteVar>>(count)
        for (index in 0 until count) {
            keys[index] = tags[index * 2].cstr.ptr
            values[index] = tags[index * 2 + 1].cstr.ptr
        }
        ffkmp_fmt_add_chapter(ctx, chapter.id, chapter.startMicros, chapter.endMicros, keys, values, count)
    }

    override fun newEncoder(encoder: String): EncoderContext? {
        val codec = ffkmp_find_encoder_by_name(encoder.forCArgument()) ?: return null
        val context = ffkmp_codecctx_alloc(codec)
            ?: throw FFmpegException(FFmpegError.Internal("avcodec_alloc_context3 returned NULL"))
        return NativeEncoderContext(codec, context)
    }

    override fun newStream(): MuxerStream = NativeMuxerStream(
        ffkmp_fmt_new_stream(ctx, null) ?: throw FFmpegException(FFmpegError.Internal("avformat_new_stream returned NULL")),
    )

    override val name: String get() = ffkmp_fmt_muxer_name(ctx)?.toKString().orEmpty()
    override val opensItsFiles: Boolean get() = ffkmp_fmt_is_nofile(ctx) == 1
    override fun readStream(index: Int): StreamInfo = readStreamEntry(ctx, index, tagDecoder = null)
    override fun writeHeader(): Int = ffkmp_fmt_write_header(ctx)
    override fun writePacket(packet: PacketHandle): Int = ffkmp_fmt_write_frame(ctx, packet.pointer)
    override fun writeTrailer(): Int = ffkmp_fmt_write_trailer(ctx)
    override val filesError: Int get() = ffkmp_fmt_output_files_error(ctx)
    override val size: Long get() = ffkmp_fmt_size(ctx)

    private var interruptCell: BoundInterruptCell<CPointer<kc_interrupt>>? = null

    override fun stopOn(interrupt: OpenInterrupt) {
        val cell = BoundInterruptCell(interrupt, newInterruptCell(), { ffkmp_interrupt_raise(it) }, ::freeInterruptCell)
        interruptCell = cell
        ffkmp_fmt_set_output_interrupt(ctx, cell.cell)
    }

    override fun free(): Int = memScoped {
        val slot = alloc<CPointerVar<kc_fmt_ctx>>().also { it.value = ctx }
        freeOutput(slot.ptr).also { interruptCell?.close() }
    }
}

private class NativeMuxerStream(private val stream: CPointer<kc_stream>) : MuxerStream {

    private val parameters: CPointer<kc_codec_par>
        get() = ffkmp_stream_codecpar(stream) ?: throw FFmpegException(FFmpegError.Internal("New stream missing codecpar"))

    override val index: Int = ffkmp_stream_index(stream)

    override var timeBase: Rational
        get() = memScoped {
            val num = alloc<IntVar>()
            val den = alloc<IntVar>()
            ffkmp_stream_time_base(stream, num.ptr, den.ptr)
            Rational(num.value, den.value)
        }
        set(value) = ffkmp_stream_set_time_base(stream, value.num, value.den)

    override fun setSampleAspectRatio(ratio: Rational): Int = ffkmp_stream_set_sample_aspect_ratio(stream, ratio.num, ratio.den)
    override fun setFrameRate(rate: Rational): Int = ffkmp_stream_set_avg_frame_rate(stream, rate.num, rate.den)
    override fun setTag(key: String, value: String): Int = ffkmp_stream_set_metadata(stream, key, value)
    override fun setDisposition(bits: Int): Int = ffkmp_stream_set_disposition(stream, bits)
    override fun setContainerId(id: Int): Unit = ffkmp_stream_set_id(stream, id)
    override fun setFieldOrder(picture: Frame): Int = picture.withNative { ffkmp_stream_set_field_order(stream, it) }

    override fun takeParameters(encoder: EncoderContext): Int =
        ffkmp_codecpar_from_context(parameters, (encoder as NativeEncoderContext).context)

    override fun takeParameters(filter: PacketFilter): Int = ffkmp_packet_filter_describe((filter as NativePacketFilter).filter, stream)

    override fun describeAs(other: MuxerStream): Int {
        val from = other as NativeMuxerStream
        val rc = ffkmp_codecpar_copy_for_mux(parameters, from.parameters)
        return if (rc < 0) rc else ffkmp_stream_copy_identity(stream, from.stream)
    }

    override fun copyParameters(source: SourceStream): Int = ffkmp_codecpar_copy_for_mux(parameters, source.parameters)
    override val codecHeaders: ByteArray? get() = readCodecExtradata(parameters)
    override fun setCodecHeaders(headers: ByteArray): Int = headers.pinnedBytes { data, size -> ffkmp_codecpar_set_extradata(parameters, data, size) }
    override fun setInitialPadding(samples: Int): Int = ffkmp_codecpar_set_initial_padding(parameters, samples)
    override fun copyIdentity(source: SourceStream): Int = ffkmp_stream_copy_identity(stream, source.stream)
    override fun copyDisplayMatrix(source: SourceStream): Int = ffkmp_codecpar_copy_display_matrix(parameters, source.parameters)
    override fun describeCover(image: CoverImage): Int = ffkmp_stream_set_cover(stream, image.codec.name, image.width, image.height)
    override fun describeAttachment(name: String, mimeType: String, bytes: ByteArray): Int =
        bytes.pinnedBytes { data, size -> ffkmp_stream_set_attachment(stream, name.forCArgument(), mimeType.forCArgument(), data, size) }

    override fun describe(described: StreamInfo): Int =
        described.describedFacts(::pixelFormatToAv, ::sampleFormatToAv).usePinned { known ->
            described.codecExtradata.pinnedBytes { bytes, size ->
                ffkmp_codecpar_describe(parameters, described.codec.name.forCArgument(), bytes, size, known.addressOf(0))
            }
        }

    override fun openPacketParser(): PacketParser? = openParser(parameters)

    override fun audioSamplesIn(bytes: Int): Int = ffkmp_codecpar_audio_frame_samples(parameters, bytes)

    override fun openSubtitleConverter(source: MediaSource, stream: StreamInfo, codec: CodecId, characterSet: String?): SubtitleConverter =
        NativeSubtitleConverter(source.openSubtitleConverter(stream, codec, characterSet, parameters))

    /** The stream belongs to its container, so there is nothing to let go of. */
    override fun release(): Unit = Unit
}

private class NativeSubtitleConverter(private val converter: CPointer<kc_subtitle_converter>) : SubtitleConverter {
    override fun convert(packet: PacketHandle?, output: PacketHandle): Int {
        val rc = ffkmp_subtitle_converter_convert(converter, packet?.pointer, output.pointer)
        if (rc < 0) throw FFmpegException(avError(rc))
        return rc
    }

    override fun close(): Unit = memScoped {
        val slot = alloc<CPointerVar<kc_subtitle_converter>>().also { it.value = converter }
        ffkmp_subtitle_converter_free(slot.ptr)
    }
}

private class NativeEncoderContext(
    private val codec: CPointer<kc_codec>,
    val context: CPointer<kc_codec_ctx>,
) : EncoderContext {

    override val firstSampleFormat: SampleFormat?
        get() = ffkmp_codec_first_sample_fmt(codec).takeIf { it >= 0 }?.let(::sampleFormatFromAv)

    override fun setVideo(width: Int, height: Int, format: PixelFormat, frameRate: Rational, bitrateBps: Long, keyframeInterval: Int) {
        // The time base is the inverse of the frame rate.
        val rate = frameRate
        ffkmp_codecctx_set_video(
            context, width, height, pixelFormatToAv(format), rate.num, rate.den, rate.den, rate.num, bitrateBps, keyframeInterval,
        )
    }

    override fun setAudio(sampleRate: Int, format: SampleFormat, channels: Int, bitrateBps: Long) {
        ffkmp_codecctx_set_audio(context, sampleRate, sampleFormatToAv(format), channels, bitrateBps)
    }

    override fun setColor(values: IntArray): Int {
        val (primaries, transfer, matrix, range, chroma) = values
        return ffkmp_codecctx_set_color(context, primaries, transfer, matrix, range, chroma)
    }

    override fun setSampleAspectRatio(ratio: Rational): Int = ffkmp_codecctx_set_sample_aspect_ratio(context, ratio.num, ratio.den)

    override fun addMasteringDisplay(values: IntArray, flags: Int): Int = memScoped {
        val pairs = allocArray<IntVar>(values.size)
        values.forEachIndexed { index, value -> pairs[index] = value }
        ffkmp_codecctx_add_mastering_display(context, pairs, flags)
    }

    override fun addContentLight(light: ContentLightLevel): Int = ffkmp_codecctx_add_content_light(context, light.maxCll, light.maxFall)
    override fun setChannelLayout(mask: Long): Int = ffkmp_codecctx_set_ch_layout_mask(context, mask)
    override fun setOption(key: String, value: String): Int =
        ffkmp_codecctx_set_opt(context, key.forCArgument(), value.forCArgument())
    override fun useVideoToolboxFrames(format: PixelFormat): Int = ffkmp_codecctx_use_videotoolbox_frames(context, pixelFormatToAv(format))
    override fun useDevice(hardware: HardwareAccel, device: String): Unit = attachHardware(context, hardware, device)
    override fun useFrames(frames: DeviceFrames): Unit = (frames as NativeDeviceFrames).attachTo(context)

    override fun setGlobalHeader() {
        ffkmp_codecctx_set_global_header(context)
    }

    override fun open(): Int = ffkmp_codecctx_open(context, codec)

    override val timeBase: Rational
        get() = memScoped {
            val num = alloc<IntVar>()
            val den = alloc<IntVar>()
            ffkmp_codecctx_time_base(context, num.ptr, den.ptr)
            Rational(num.value.takeIf { it != 0 } ?: 1, den.value.takeIf { it != 0 } ?: 1)
        }
    override val width: Int get() = ffkmp_codecctx_width(context)
    override val height: Int get() = ffkmp_codecctx_height(context)
    override val pixelFormat: PixelFormat get() = pixelFormatFromAv(ffkmp_codecctx_pix_fmt(context))
    override val frameSize: Int get() = ffkmp_codecctx_frame_size(context)
    override val sampleRate: Int get() = ffkmp_codecctx_sample_rate(context)
    override val channels: Int get() = ffkmp_codecctx_channels(context)
    override val channelLayoutMask: Long get() = ffkmp_codecctx_ch_layout_mask(context)

    override fun send(frame: Frame?, keyframe: Boolean): Int = when {
        frame == null -> ffkmp_codecctx_send_frame(context, null)
        keyframe -> frame.withNative { ffkmp_codecctx_send_keyframe(context, it) }
        else -> frame.withNative { ffkmp_codecctx_send_frame(context, it) }
    }

    override fun changeBitrate(bitrateBps: Long): Int = ffkmp_codecctx_change_bit_rate(context, bitrateBps)
    override val passStatistics: String? get() = ffkmp_codecctx_stats_out(context)?.toKString()
    override fun setPassStatistics(statistics: String): Int = ffkmp_codecctx_set_stats_in(context, statistics.forCArgument())

    override fun receive(packet: PacketHandle): Int = ffkmp_codecctx_receive_packet(context, packet.pointer)

    override fun suits(frame: Frame): Boolean = frame.withNative { ffkmp_frame_suits_encoder(it, context) } != 0

    override fun converted(frame: Frame): Frame {
        val converted = frame.withNative {
            ffkmp_frame_convert_for_encoder(it, context) ?: throw conversionFailure(it, -1, context)
        }
        return Frame(converted, ownsPointer = true, streamIndex = frame.streamIndex, streamType = frame.streamType, streamTimeBase = frame.streamTimeBase)
    }

    override fun free(): Unit = ffkmp_codecctx_free(context)
}

internal actual class SourceStream(val stream: CPointer<kc_stream>, val parameters: CPointer<kc_codec_par>)

internal actual fun <T> MediaSource.withStream(stream: StreamInfo, block: (SourceStream) -> T): T =
    withCodecParameters(stream) { pointer, parameters -> block(SourceStream(pointer, parameters)) }

internal actual fun MediaSource.sizeInBytes(): Long? = size()

internal actual fun MediaSource.decodedTags(from: SourceStream): Map<String, String>? =
    tagDecoder?.let { readMetadata(ffkmp_stream_metadata(from.stream), it) }

internal actual fun SourceStream.coverBytes(): ByteArray? = memScoped {
    val size = alloc<IntVar>()
    ffkmp_stream_cover(stream, size.ptr)?.toByteArray(size.value)
}

internal actual val SourceStream.videoDelay: Int get() = ffkmp_codecpar_video_delay(parameters)

internal actual fun SourceStream.openPacketParser(): PacketParser? = openParser(parameters)

private fun openParser(parameters: CPointer<kc_codec_par>): PacketParser? = memScoped {
    val slot = alloc<CPointerVar<kc_packet_parser>>()
    val rc = ffkmp_packet_parser_open(parameters, slot.ptr)
    if (rc < 0) throw FFmpegException(avError(rc))
    slot.value?.let(::NativePacketParser)
}

internal actual fun SourceStream.openPacketFilter(name: String, options: String, timeBase: Rational, after: PacketFilter?): PacketFilter = memScoped {
    val slot = alloc<CPointerVar<kc_packet_filter>>()
    val rc = ffkmp_packet_filter_open(
        parameters, timeBase.num, timeBase.den, (after as NativePacketFilter?)?.filter, name.forCArgument(), options.forCArgument(), slot.ptr,
    )
    if (rc < 0) throw FFmpegException(avError(rc))
    NativePacketFilter(checkNotNull(slot.value))
}

private class NativePacketFilter(val filter: CPointer<kc_packet_filter>) : PacketFilter {
    override val timeBase: Rational = memScoped {
        val num = alloc<IntVar>()
        val den = alloc<IntVar>()
        ffkmp_packet_filter_time_base(filter, num.ptr, den.ptr)
        Rational(num.value, den.value)
    }

    override fun send(packet: PacketHandle?): Int = ffkmp_packet_filter_send(filter, packet?.pointer)
    override fun receive(packet: PacketHandle): Int = ffkmp_packet_filter_receive(filter, packet.pointer)

    override fun close(): Unit = memScoped {
        val slot = alloc<CPointerVar<kc_packet_filter>>().also { it.value = filter }
        ffkmp_packet_filter_free(slot.ptr)
    }
}

private class NativePacketParser(private val parser: CPointer<kc_packet_parser>) : PacketParser {
    override fun read(packet: PacketHandle): PacketFacts = memScoped {
        val order = alloc<IntVar>()
        val samples = alloc<IntVar>()
        val rc = ffkmp_packet_parser_read(parser, packet.pointer, order.ptr, samples.ptr)
        if (rc < 0) throw FFmpegException(avError(rc))
        PacketFacts.of(order.value, samples.value)
    }

    override fun close(): Unit = memScoped {
        val slot = alloc<CPointerVar<kc_packet_parser>>().also { it.value = parser }
        ffkmp_packet_parser_free(slot.ptr)
    }
}

internal actual val MediaSource.path: String? get() = inputPath

internal actual val SourceStream.isChapterText: Boolean get() = ffkmp_stream_is_chapter_text(stream) == 1

internal actual val SourceStream.guessedFrameRate: Rational?
    get() = known { num, den -> ffkmp_stream_guess_frame_rate(stream, num, den) }

internal actual val SourceStream.pixelShape: Rational?
    get() = known { num, den -> ffkmp_stream_sample_aspect_ratio(stream, num, den) }
        ?: known { num, den -> ffkmp_codecpar_sample_aspect_ratio(parameters, num, den) }

/** The ratio that [read] writes, or null when nothing says it. */
private inline fun known(read: (CPointer<IntVar>, CPointer<IntVar>) -> Unit): Rational? = memScoped {
    val num = alloc<IntVar>()
    val den = alloc<IntVar>()
    read(num.ptr, den.ptr)
    if (num.value > 0) Rational(num.value, den.value) else null
}

internal actual fun audioEncoderTakes(name: String): AudioEncoderTakes {
    val codec = ffkmp_find_encoder_by_name(name.forCArgument()) ?: return AudioEncoderTakes()
    return AudioEncoderTakes(
        sampleRates = codec.takes(KC_TAKES_SAMPLE_RATES).map { it.toInt() },
        sampleFormats = codec.takes(KC_TAKES_SAMPLE_FORMATS).map { sampleFormatFromAv(it.toInt()) },
        channelMasks = codec.takes(KC_TAKES_CHANNEL_MASKS),
    )
}

private fun CPointer<kc_codec>.takes(what: Int): List<Long> = memScoped {
    val capacity = 64
    val values = allocArray<LongVar>(capacity)
    List(ffkmp_codec_takes(this@takes, what, values, capacity).coerceIn(0, capacity)) { values[it] }
}

internal actual fun MediaSource.noteDamage(): Unit = noteCorruptData { damagedData(avError(FFmpegError.AVERROR_INVALIDDATA)) }

internal actual fun muxerAnswer(format: String, codec: CodecId): Int =
    ffkmp_muxer_holds(format.forCArgument(), codec.name.forCArgument())

internal actual fun allocateMuxer(path: String, format: String?): MuxerBackend = memScoped {
    val slot = alloc<CPointerVar<kc_fmt_ctx>>()
    val rc = ffkmp_fmt_alloc_output2(slot.ptr, path.forCArgument(), format?.forCArgument())
    if (rc < 0) throw FFmpegException(avError(rc))
    muxerOver(slot.value ?: throw FFmpegException(FFmpegError.Internal("alloc_output returned NULL")), { ffkmp_fmt_free_output(it) })
}

internal actual fun allocateMuxer(sink: ByteSinkBridge, format: String): MuxerBackend {
    val state = ByteSinkState(sink)
    val ctx = try {
        allocOutputIo(state, format)
    } catch (failure: Throwable) {
        state.ref.dispose()
        throw failure
    }
    return muxerOver(ctx) { slot -> ffkmp_fmt_free_output_io(slot).also { state.ref.dispose() } }
}

internal actual fun allocateStreamMuxer(path: String, format: String, files: FileSinkBridge?): MuxerBackend {
    val state = files?.let { StableRef.create(it) }
    val ctx = try {
        allocOutputFiles(path, format, state)
    } catch (failure: Throwable) {
        state?.dispose()
        throw failure
    }
    return muxerOver(ctx) { slot -> ffkmp_fmt_free_output_files(slot).also { state?.dispose() } }
}

/**
 * Streams are rebased against ONE shared origin, which preserves the relative A/V offset but lets a
 * stream that begins before the claiming one land at a negative timestamp. AAC priming is the usual
 * source, and its negative start is what tells a decoder to drop it, so each muxer keeps its own
 * policy (see the C helper).
 */
private fun muxerOver(ctx: CPointer<kc_fmt_ctx>, freeOutput: (CPointer<CPointerVar<kc_fmt_ctx>>) -> Int): MuxerBackend {
    ffkmp_fmt_avoid_negative_ts(ctx)
    return NativeMuxer(ctx, freeOutput)
}

@KiteFFmpegLowLevelApi
internal actual fun ownedPacket(packet: PacketHandle, timeBase: Rational): Packet = Packet(packet.pointer, timeBase)

internal actual fun stampFrame(frame: Frame, pts: Long): Unit = frame.withNative { ffkmp_frame_set_pts(it, pts) }

internal actual fun <R> Frame.leased(block: () -> R): R = withNative { block() }

@KiteFFmpegLowLevelApi
internal actual fun <R> Packet.withHandle(block: (PacketHandle) -> R): R = locked { block(PacketHandle(it)) }
