package io.github.yuroyami.kiteffmpeg

import ffmpeg.KC_FRAME_NO_SIDE_DATA
import ffmpeg.ffkmp_find_encoder_by_name
import ffmpeg.ffkmp_frame_a53_cc
import ffmpeg.ffkmp_frame_alloc
import ffmpeg.ffkmp_frame_ch_layout_mask
import ffmpeg.ffkmp_frame_ch_layout_text
import ffmpeg.ffkmp_frame_channels
import ffmpeg.ffkmp_frame_alpha_mode
import ffmpeg.ffkmp_frame_metadata
import ffmpeg.ffkmp_frame_chroma_location
import ffmpeg.ffkmp_frame_clone
import ffmpeg.ffkmp_frame_color_primaries
import ffmpeg.ffkmp_frame_color_range
import ffmpeg.ffkmp_frame_color_trc
import ffmpeg.ffkmp_frame_colorspace
import ffmpeg.ffkmp_frame_apply_gain_map
import ffmpeg.ffkmp_frame_content_light
import ffmpeg.ffkmp_frame_convert_display_size
import ffmpeg.ffkmp_frame_convert_pixfmt
import ffmpeg.ffkmp_frame_copy_to_buffer
import ffmpeg.ffkmp_frame_dovi_compose_prepare
import ffmpeg.ffkmp_frame_dovi_compose_rows
import ffmpeg.ffkmp_frame_dovi_metadata
import ffmpeg.ffkmp_frame_dovi_rpu
import ffmpeg.ffkmp_frame_duration
import ffmpeg.ffkmp_frame_encode_image
import ffmpeg.ffkmp_frame_fill_audio
import ffmpeg.ffkmp_frame_fill_video
import ffmpeg.ffkmp_frame_field_order
import ffmpeg.ffkmp_frame_view
import ffmpeg.ffkmp_frame_format
import ffmpeg.ffkmp_frame_free
import ffmpeg.ffkmp_frame_get_buffer
import ffmpeg.ffkmp_frame_crop_left
import ffmpeg.ffkmp_frame_crop_top
import ffmpeg.ffkmp_frame_hdr10plus
import ffmpeg.ffkmp_frame_hdr_message
import ffmpeg.ffkmp_frame_height
import ffmpeg.ffkmp_frame_hw_download
import ffmpeg.ffkmp_frame_is_hardware
import ffmpeg.ffkmp_frame_is_damaged
import ffmpeg.ffkmp_frame_is_keyframe
import ffmpeg.ffkmp_frame_mastering_display
import ffmpeg.ffkmp_frame_nb_samples
import ffmpeg.ffkmp_frame_pts
import ffmpeg.ffkmp_frame_refused_matrix
import ffmpeg.ffkmp_frame_sample_aspect_ratio
import ffmpeg.ffkmp_frame_sample_rate
import ffmpeg.ffkmp_frame_samples_to_float
import ffmpeg.ffkmp_frame_set_ch_layout_default
import ffmpeg.ffkmp_frame_set_color
import ffmpeg.ffkmp_frame_set_format
import ffmpeg.ffkmp_frame_set_height
import ffmpeg.ffkmp_frame_set_nb_samples
import ffmpeg.ffkmp_frame_set_duration
import ffmpeg.ffkmp_frame_set_pts
import ffmpeg.ffkmp_frame_set_sample_aspect_ratio
import ffmpeg.ffkmp_frame_set_sample_rate
import ffmpeg.ffkmp_frame_set_width
import ffmpeg.ffkmp_frame_side_data
import ffmpeg.ffkmp_frame_unref
import ffmpeg.ffkmp_frame_width
import ffmpeg.ffkmp_image_get_buffer_size
import ffmpeg.ffkmp_packet_alloc
import ffmpeg.ffkmp_packet_data
import ffmpeg.ffkmp_packet_free
import ffmpeg.ffkmp_packet_size
import ffmpeg.ffkmp_pix_fmt_from_name
import ffmpeg.ffkmp_rescale_q
import ffmpeg.ffkmp_samples_copy_to_buffer
import ffmpeg.ffkmp_samples_get_buffer_size
import ffmpeg.kc_codec_ctx
import ffmpeg.kc_frame
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned

/**
 * One decoded or constructed picture or block of audio, held in native memory. Read it through
 * [info] and [copyPlanesToByteArray], and close it when done.
 */
public actual class Frame internal constructor(
    internal val nativeFrame: CPointer<kc_frame>,
    private val ownsPointer: Boolean,
    internal val streamIndex: Int,
    internal val streamType: MediaType,
    internal val streamTimeBase: Rational,
) : AutoCloseable {

    /**
     * Excludes [close] while an operation is inside native code, exactly as the JVM backend's
     * per-object locks do. A closed check alone was check-then-use: a concurrent close between the
     * check and the FFI call freed the AVFrame under the running operation. The lock
     * is reentrant, so a helper under [withNative] may read [checkedNative] again freely.
     */
    private val lock: kotlinx.atomicfu.locks.SynchronizedObject get() = hold

    /**
     * The native frame and its open state. An owning frame collected without [close] has it freed
     * by [cleaner], with a warning (#242); a view onto another owner's frame is only unreferenced
     * by its own [close].
     */
    private val hold = NativeHold(nativeFrame, "Frame", if (ownsPointer) FREE_FRAME else UNREF_FRAME)

    @OptIn(kotlin.experimental.ExperimentalNativeApi::class)
    private val cleaner = if (ownsPointer) kotlin.native.ref.createCleaner(hold) { it.reap() } else null

    init {
        if (ownsPointer) hold.track()
    }

    private val closed: Boolean get() = hold.closed

    private fun checkOpen() = check(!closed) { "Frame is closed, its native buffers are gone" }

    /**
     * The operation lease: runs [block] with the live pointer while holding the frame's lock, so a
     * concurrent [close] waits for the operation instead of freeing the buffers under it. Every
     * native operation in this class and every zero-copy hand-off outside it goes through this.
     */
    internal inline fun <R> withNative(block: (CPointer<kc_frame>) -> R): R =
        kotlinx.atomicfu.locks.synchronized(lock) {
            checkOpen()
            block(nativeFrame)
        }

    /**
     * The native pointer, gated on the open state at the moment of the read.
     *
     * This alone is not a lease: the pointer outlives the check the instant it is returned. It
     * exists for code already running under [withNative], where the reentrant lock makes the second
     * check cheap and the pointer provably live. Code NOT under the lease uses [withNative].
     */
    internal val checkedNative: CPointer<kc_frame>
        get() = kotlinx.atomicfu.locks.synchronized(lock) {
            checkOpen()
            nativeFrame
        }

    private var cachedInfo: FrameInfo? = null

    public actual val info: FrameInfo
        get() = withNative {
            // The metadata snapshot may be cached, but the open check must run on every read:
            // a warm cache must never stand in for proof that the native frame is still alive.
            cachedInfo ?: buildInfo().also { cachedInfo = it }
        }

    public actual val tags: Map<String, String>
        get() = withNative { readMetadata(ffkmp_frame_metadata(it)) }

    private fun buildInfo(): FrameInfo =
        FrameInfo(
            streamIndex   = streamIndex,
            type          = streamType,
            pts           = ffkmp_frame_pts(nativeFrame),
            timeBase      = streamTimeBase,
            width         = ffkmp_frame_width(nativeFrame),
            height        = ffkmp_frame_height(nativeFrame),
            pixelFormat   = if (streamType == MediaType.Video) pixelFormatFromAv(ffkmp_frame_format(nativeFrame)) else PixelFormat.None,
            sampleCount   = ffkmp_frame_nb_samples(nativeFrame),
            sampleRate    = ffkmp_frame_sample_rate(nativeFrame),
            channelCount  = if (streamType == MediaType.Audio) ffkmp_frame_channels(nativeFrame) else 0,
            sampleFormat  = if (streamType == MediaType.Audio) sampleFormatFromAv(ffkmp_frame_format(nativeFrame)) else SampleFormat.None,
            // 0 from the helper means there is no mask to report (unspecified, custom or
            // ambisonic order), which is what null says here.
            channelLayoutMask = if (streamType == MediaType.Audio) {
                ffkmp_frame_ch_layout_mask(nativeFrame).takeIf { it != 0L }
            } else null,
            duration      = ffkmp_frame_duration(nativeFrame),
            isKeyframe    = ffkmp_frame_is_keyframe(nativeFrame) != 0,
            color         = if (streamType == MediaType.Video) readColorInfo() else ColorInfo.Unspecified,
            sampleAspectRatio = if (streamType == MediaType.Video) readFrameSar() else Rational(1, 1),
            isHardware    = ffkmp_frame_is_hardware(nativeFrame) != 0,
            hdr           = if (streamType == MediaType.Video) {
                readHdr(
                    display = { q, flags -> ffkmp_frame_mastering_display(nativeFrame, q, flags) },
                    light = { maxCll, maxFall -> ffkmp_frame_content_light(nativeFrame, maxCll, maxFall) },
                )
            } else null,
            cropLeft      = ffkmp_frame_crop_left(nativeFrame),
            cropTop       = ffkmp_frame_crop_top(nativeFrame),
            isDamaged     = ffkmp_frame_is_damaged(nativeFrame) != 0,
            fieldOrder    = FieldOrder.ofCode(ffkmp_frame_field_order(nativeFrame)),
            view          = videoViewOf(ffkmp_frame_view(nativeFrame)),
            channelLayout = if (streamType == MediaType.Audio) {
                readLayoutText { buffer, size -> ffkmp_frame_ch_layout_text(nativeFrame, buffer, size) }
            } else null,
        )

    private fun readColorInfo(): ColorInfo = declaredColor(
        matrix = ffkmp_frame_colorspace(nativeFrame),
        primaries = ffkmp_frame_color_primaries(nativeFrame),
        transfer = ffkmp_frame_color_trc(nativeFrame),
        range = ffkmp_frame_color_range(nativeFrame),
        chromaLocation = ffkmp_frame_chroma_location(nativeFrame),
        alphaMode = ffkmp_frame_alpha_mode(nativeFrame),
        width = ffkmp_frame_width(nativeFrame),
        height = ffkmp_frame_height(nativeFrame),
    )

    private fun readFrameSar(): Rational = memScoped {
        val n = alloc<IntVar>(); val d = alloc<IntVar>()
        ffkmp_frame_sample_aspect_ratio(nativeFrame, n.ptr, d.ptr)
        Rational(n.value, d.value.takeIf { it != 0 } ?: 1)
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun copyPlanesToByteArray(): ByteArray = withNative {
        val needed = planesByteCountOpen()
        val bytes = ByteArray(needed)
        if (needed == 0) return@withNative bytes
        val written = copyPlanes(bytes)
        if (written == needed) bytes else bytes.copyOf(written)
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun planesByteCount(): Int = withNative { planesByteCountOpen() }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun copyPlanesInto(destination: ByteArray): Int = withNative {
        val needed = planesByteCountOpen()
        if (destination.size < needed) throw destinationTooShort(destination.size, needed)
        if (needed == 0) 0 else copyPlanes(destination)
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun closedCaptions(): ByteArray? = withNative {
        val size = ffkmp_frame_a53_cc(nativeFrame, null, 0)
        check0(size, "frame closed captions")
        if (size == 0) return@withNative null
        val bytes = ByteArray(size)
        val written = bytes.usePinned { ffkmp_frame_a53_cc(nativeFrame, it.addressOf(0).reinterpret(), size) }
        check0(written, "frame closed captions")
        bytes
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun sideData(type: FrameSideDataType): ByteArray? = withNative { sideDataAt(it, type, 0) }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun allSideData(type: FrameSideDataType): List<ByteArray> =
        withNative { frame -> collectSideData { sideDataAt(frame, type, it) } }

    private fun sideDataAt(frame: CPointer<kc_frame>, type: FrameSideDataType, index: Int): ByteArray? {
        val size = ffkmp_frame_side_data(frame, type.avValue, index, null, 0)
        if (size == KC_FRAME_NO_SIDE_DATA) return null
        check0(size, "frame side data")
        val bytes = ByteArray(size)
        if (size == 0) return bytes
        val copied = bytes.usePinned { ffkmp_frame_side_data(frame, type.avValue, index, it.addressOf(0).reinterpret(), size) }
        check0(copied, "frame side data")
        return bytes
    }

    internal actual fun hdrMessage(message: Int): ByteArray? = withNative { frame ->
        val size = ffkmp_frame_hdr_message(frame, message, null, 0)
        if (size == KC_FRAME_NO_SIDE_DATA) return@withNative null
        check0(size, "frame HDR message")
        ByteArray(size).also { bytes ->
            check0(bytes.usePinned { ffkmp_frame_hdr_message(frame, message, it.addressOf(0).reinterpret(), size) }, "frame HDR message")
        }
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun hdr10Plus(): Hdr10PlusMetadata? = withNative { frame ->
        memScoped {
            val ints = allocArray<IntVar>(HDR10_PLUS_INTS)
            val rc = ffkmp_frame_hdr10plus(frame, ints, HDR10_PLUS_INTS)
            check0(rc, "frame HDR10+ metadata")
            if (rc == 0) null else hdr10PlusMetadataOf(IntArray(HDR10_PLUS_INTS) { ints[it] })
        }
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun dolbyVision(): DolbyVisionMetadata? = withNative { frame ->
        memScoped {
            val ints = allocArray<IntVar>(DOLBY_VISION_INTS)
            val rc = ffkmp_frame_dovi_metadata(frame, ints)
            check0(rc, "frame Dolby Vision metadata")
            if (rc == 0) null else dolbyVisionMetadataOf(IntArray(DOLBY_VISION_INTS) { ints[it] })
        }
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun dolbyVisionRpu(): DolbyVisionRpu? = withNative { frame ->
        memScoped {
            val ints = allocArray<IntVar>(DOLBY_VISION_RPU_INTS)
            val rc = ffkmp_frame_dovi_rpu(frame, ints, DOLBY_VISION_RPU_INTS)
            check0(rc, "frame Dolby Vision RPU")
            if (rc == 0) null else dolbyVisionRpuOf(IntArray(DOLBY_VISION_RPU_INTS) { ints[it] })
        }
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun beginDolbyVisionComposition(): DolbyVisionComposition? = withNative { source ->
        if (ffkmp_frame_is_hardware(source) != 0) throw dolbyVisionHardwareRefusal()
        val composed = ffkmp_frame_alloc()
            ?: throw FFmpegException(FFmpegError.OutOfMemory(0, "av_frame_alloc returned NULL"))
        val rc = ffkmp_frame_dovi_compose_prepare(source, composed)
        if (rc <= 0) {
            ffkmp_frame_free(composed)
            if (rc == 0) return@withNative null
            throw dolbyVisionPrepareFailure(avError(rc), pixelFormatFromAv(ffkmp_frame_format(source)))
        }
        val output = Frame(composed, ownsPointer = true, streamIndex = streamIndex, streamType = streamType, streamTimeBase = streamTimeBase)
        val cloned = ffkmp_frame_clone(source)
        if (cloned == null) {
            output.close()
            throw FFmpegException(FFmpegError.OutOfMemory(0, "av_frame_clone returned NULL"))
        }
        val reference = Frame(cloned, ownsPointer = true, streamIndex = streamIndex, streamType = streamType, streamTimeBase = streamTimeBase)
        DolbyVisionComposition(reference, output, ffkmp_frame_height(source))
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun composeDolbyVision(): Frame? = beginDolbyVisionComposition()?.let(::composeWhole)

    /** The packed byte count, 0 for a frame that holds no picture or samples. Call under [withNative]. */
    private fun planesByteCountOpen(): Int = when (streamType) {
        MediaType.Video -> {
            val width = ffkmp_frame_width(nativeFrame)
            val height = ffkmp_frame_height(nativeFrame)
            val format = ffkmp_frame_format(nativeFrame)
            if (width <= 0 || height <= 0 || format < 0) {
                0
            } else {
                ffkmp_image_get_buffer_size(format, width, height, 1).also { check0(it, "av_image_get_buffer_size") }
            }
        }
        MediaType.Audio -> if (ffkmp_frame_nb_samples(nativeFrame) <= 0) {
            0
        } else {
            ffkmp_samples_get_buffer_size(nativeFrame).also { check0(it, "av_samples_get_buffer_size") }
        }
        else -> 0
    }

    // The copy writes straight into the pinned array: one copy, where a scratch buffer and
    // cinterop's element-by-element readBytes made two and cost half a second per 1080p frame.
    private fun copyPlanes(destination: ByteArray): Int {
        val written = destination.usePinned {
            if (streamType == MediaType.Video) {
                ffkmp_frame_copy_to_buffer(nativeFrame, it.addressOf(0).reinterpret(), destination.size)
            } else {
                ffkmp_samples_copy_to_buffer(nativeFrame, it.addressOf(0).reinterpret(), destination.size)
            }
        }
        check0(written, if (streamType == MediaType.Video) "av_image_copy_to_buffer" else "samples_copy_to_buffer")
        return written
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun copy(): Frame = withNative {
        val cloned = ffkmp_frame_clone(nativeFrame)
            ?: throw FFmpegException(FFmpegError.OutOfMemory(0, "av_frame_clone returned NULL"))
        Frame(cloned, ownsPointer = true, streamIndex = streamIndex, streamType = streamType, streamTimeBase = streamTimeBase)
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun downloadFromHardware(): Frame = withNative {
        val downloaded = ffkmp_frame_alloc()
            ?: throw FFmpegException(FFmpegError.OutOfMemory(0, "av_frame_alloc returned NULL"))
        val rc = ffkmp_frame_hw_download(nativeFrame, downloaded)
        if (rc < 0) {
            ffkmp_frame_free(downloaded)
            throw FFmpegException(avError(rc))
        }
        Frame(downloaded, ownsPointer = true, streamIndex = streamIndex, streamType = streamType, streamTimeBase = streamTimeBase)
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun encodeImage(codec: CodecId): ByteArray = encodeImage(codec, ImageJob.AsItIs)

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun encodeImage(codec: CodecId, options: ImageOptions): ByteArray = encodeImage(codec, options.job())

    private fun encodeImage(codec: CodecId, job: ImageJob): ByteArray = withNative {
        requireImageFrame(streamType, ffkmp_frame_width(nativeFrame), ffkmp_frame_height(nativeFrame), ffkmp_frame_format(nativeFrame))
        val encoder = ffkmp_find_encoder_by_name(codecLookups.encoderFor(codec, null)) ?: throw noImageEncoder(codec)
        val packet = ffkmp_packet_alloc()
            ?: throw FFmpegException(FFmpegError.OutOfMemory(0, "av_packet_alloc returned NULL"))
        try {
            val rc = ffkmp_frame_encode_image(
                nativeFrame, encoder, job.maxWidth, job.maxHeight, job.quality,
                if (job.square) 1 else 0, if (job.upright) 1 else 0, packet,
            )
            if (rc == FFmpegError.AVERROR_PATCHWELCOME) {
                throw conversionFailure(nativeFrame, ffkmp_pix_fmt_from_name("rgb24"), null)
            }
            check0(rc, "encoding an image")
            ffkmp_packet_data(packet)?.toByteArray(ffkmp_packet_size(packet))
                ?: throw FFmpegException(FFmpegError.Internal("Image encoder produced no packet"))
        } finally {
            ffkmp_packet_free(packet)
        }
    }

    actual override fun close(): Unit = kotlinx.atomicfu.locks.synchronized(lock) {
        // Under the same lock every operation holds, so a close arriving mid-operation WAITS for
        // it instead of freeing the buffers under it. Idempotent, exactly as before.
        hold.release()
    }

    public actual companion object {

        @Throws(FFmpegException::class, IllegalArgumentException::class)
        public actual fun ofVideo(
            bytes: ByteArray,
            width: Int,
            height: Int,
            pixelFormat: PixelFormat,
            ptsMicros: Long,
        ): Frame = ofVideo(bytes, width, height, pixelFormat, ColorInfo.Unspecified, Rational(0, 1), ptsMicros)

        @Throws(FFmpegException::class, IllegalArgumentException::class)
        public actual fun ofVideo(
            bytes: ByteArray,
            width: Int,
            height: Int,
            pixelFormat: PixelFormat,
            color: ColorInfo,
            sampleAspectRatio: Rational,
            ptsMicros: Long,
        ): Frame {
            // The FFmpeg identity gate. Before the first allocation.
            requireCompatibleFFmpeg()
            require(width > 0 && height > 0) { "Invalid dimensions ${width}x$height" }
            // Before the pin: addressOf(0) on an empty array throws its own index error, which is
            // not the short-buffer diagnostic this factory promises.
            if (bytes.isEmpty()) throw emptyPicture(width, height, pixelFormat)
            val fmt = pixelFormatToAv(pixelFormat)
            if (fmt < 0) throw FFmpegException(FFmpegError.InvalidArgument(0, "Unknown pixel format '${pixelFormat.name}'"))
            val raw = ffkmp_frame_alloc()
                ?: throw FFmpegException(FFmpegError.OutOfMemory(0, "av_frame_alloc returned NULL"))
            try {
                ffkmp_frame_set_width(raw, width)
                ffkmp_frame_set_height(raw, height)
                ffkmp_frame_set_format(raw, fmt)
                check0(ffkmp_frame_get_buffer(raw, 0), "av_frame_get_buffer (video)")
                bytes.usePinned { pinned ->
                    check0(
                        ffkmp_frame_fill_video(raw, pinned.addressOf(0).reinterpret(), bytes.size),
                        "frame_fill_video (need packed ${pixelFormat.name} planes for ${width}x$height)",
                    )
                }
                val (primaries, transfer, matrix, range, chroma) = color.withoutGuesses().encoderValues()
                check0(ffkmp_frame_set_color(raw, primaries, transfer, matrix, range, chroma), "the colour of a frame")
                check0(
                    ffkmp_frame_set_sample_aspect_ratio(raw, sampleAspectRatio.num, sampleAspectRatio.den),
                    "the sample aspect ratio of a frame",
                )
                ffkmp_frame_set_pts(raw, ptsMicros)
            } catch (t: Throwable) {
                ffkmp_frame_free(raw)
                throw t
            }
            return Frame(raw, ownsPointer = true, streamIndex = -1, streamType = MediaType.Video, streamTimeBase = Rational.Microseconds)
        }

        @Throws(FFmpegException::class, IllegalArgumentException::class)
        public actual fun ofAudio(
            bytes: ByteArray,
            sampleCount: Int,
            sampleRate: Int,
            channels: Int,
            sampleFormat: SampleFormat,
            ptsMicros: Long,
        ): Frame {
            // The FFmpeg identity gate. Before the first allocation.
            requireCompatibleFFmpeg()
            require(sampleCount > 0) { "sampleCount must be positive" }
            require(sampleRate > 0) { "sampleRate must be positive" }
            require(channels in 1..8) { "channels must be 1..8 (got $channels)" }
            if (bytes.isEmpty()) throw emptySound(sampleCount, channels, sampleFormat)
            val fmt = sampleFormatToAv(sampleFormat)
            if (fmt < 0) throw FFmpegException(FFmpegError.InvalidArgument(0, "Unknown sample format '${sampleFormat.name}'"))
            val raw = ffkmp_frame_alloc()
                ?: throw FFmpegException(FFmpegError.OutOfMemory(0, "av_frame_alloc returned NULL"))
            try {
                ffkmp_frame_set_nb_samples(raw, sampleCount)
                ffkmp_frame_set_sample_rate(raw, sampleRate)
                ffkmp_frame_set_format(raw, fmt)
                ffkmp_frame_set_ch_layout_default(raw, channels)
                check0(ffkmp_frame_get_buffer(raw, 0), "av_frame_get_buffer (audio)")
                bytes.usePinned { pinned ->
                    check0(
                        ffkmp_frame_fill_audio(raw, pinned.addressOf(0).reinterpret(), bytes.size),
                        "frame_fill_audio (need $sampleCount ${sampleFormat.name} samples x $channels ch)",
                    )
                }
                ffkmp_frame_set_pts(raw, ptsMicros)
            } catch (t: Throwable) {
                ffkmp_frame_free(raw)
                throw t
            }
            return Frame(raw, ownsPointer = true, streamIndex = -1, streamType = MediaType.Audio, streamTimeBase = Rational.Microseconds)
        }
    }
}

/**
 * The exception of a conversion that answered NULL, into [format] or for the encoder [context]: a colour
 * matrix without a conversion by name (#461), and any other cause without one.
 */
internal fun conversionFailure(
    frame: CPointer<kc_frame>,
    format: Int,
    context: CPointer<kc_codec_ctx>?,
): FFmpegException = memScoped {
    val matrix = allocArray<ByteVar>(MATRIX_NAME_BYTES)
    if (ffkmp_frame_refused_matrix(frame, format, context, matrix, MATRIX_NAME_BYTES) == 0) {
        return FFmpegException(FFmpegError.Internal("frame pixel-format conversion failed"))
    }
    FFmpegException(
        FFmpegError.Unsupported(
            FFmpegError.AVERROR_PATCHWELCOME,
            "no pixel conversion for the colour matrix ${matrix.toKString()}",
        ),
    )
}

private const val MATRIX_NAME_BYTES = 64

internal actual fun rescaleQ(value: Long, source: Rational, destination: Rational): Long =
    ffkmp_rescale_q(value, source.num, source.den, destination.num, destination.den)

internal object FrameOps {
    /** Allocate a fresh AVFrame wrapper that owns its pointer. */
    fun acquire(
        streamIndex: Int = -1,
        streamType: MediaType = MediaType.Video,
        timeBase: Rational = Rational(1, 1_000_000),
    ): Frame {
        val raw = ffkmp_frame_alloc()
            ?: throw FFmpegException(FFmpegError.OutOfMemory(0, "av_frame_alloc returned NULL"))
        return Frame(raw, ownsPointer = true, streamIndex = streamIndex, streamType = streamType, streamTimeBase = timeBase)
    }

    /** Wrap an externally-owned AVFrame pointer (caller frees). */
    fun wrap(
        raw: CPointer<kc_frame>,
        streamIndex: Int,
        streamType: MediaType,
        timeBase: Rational,
    ): Frame = Frame(raw, ownsPointer = false, streamIndex = streamIndex, streamType = streamType, streamTimeBase = timeBase)
}

/** Reads both pointers without the frames' locks, so that bands on several threads run at once. */
internal actual fun composeDolbyVisionRows(source: Frame, output: Frame, startRow: Int, endRowExclusive: Int) {
    check0(
        ffkmp_frame_dovi_compose_rows(source.nativeFrame, output.nativeFrame, startRow, endRowExclusive),
        "Dolby Vision composition of rows $startRow until $endRowExclusive",
    )
}

private val FREE_FRAME: (CPointer<kc_frame>) -> Unit = { ffkmp_frame_free(it) }
private val UNREF_FRAME: (CPointer<kc_frame>) -> Unit = { ffkmp_frame_unref(it) }

internal actual fun Frame.copyAt(pts: Long, timeBase: Rational): Frame = withNative {
    val cloned = ffkmp_frame_clone(nativeFrame)
        ?: throw FFmpegException(FFmpegError.OutOfMemory(0, "av_frame_clone returned NULL"))
    ffkmp_frame_set_pts(cloned, pts)
    Frame(cloned, ownsPointer = true, streamIndex = streamIndex, streamType = streamType, streamTimeBase = timeBase)
}

internal actual fun Frame.setTimes(pts: Long, duration: Long): Unit = withNative { frame ->
    ffkmp_frame_set_pts(frame, pts)
    ffkmp_frame_set_duration(frame, duration)
}

internal actual fun Frame.applyGainMap(map: Frame, numbers: ByteArray): Frame? = withNative { frame ->
    map.withNative { gains -> numbers.usePinned { ffkmp_frame_apply_gain_map(frame, gains, it.addressOf(0).reinterpret(), numbers.size) } }
        ?.let { Frame(it, ownsPointer = true, streamIndex = streamIndex, streamType = streamType, streamTimeBase = streamTimeBase) }
}

internal actual fun Frame.converted(format: PixelFormat): Frame =
    convertedBy(format) { frame, code -> ffkmp_frame_convert_pixfmt(frame, code) }

internal actual fun Frame.convertedForScreen(format: PixelFormat, width: Int, height: Int): Frame =
    convertedBy(format) { frame, code -> ffkmp_frame_convert_display_size(frame, code, width, height) }

private inline fun Frame.convertedBy(
    format: PixelFormat,
    convert: (CPointer<kc_frame>, Int) -> CPointer<kc_frame>?,
): Frame = withNative { frame ->
    val code = pixelFormatToAv(format)
    if (code < 0) throw unknownPixelFormat(format)
    val converted = convert(frame, code) ?: throw conversionFailure(frame, code, null)
    Frame(converted, ownsPointer = true, streamIndex = streamIndex, streamType = streamType, streamTimeBase = streamTimeBase)
}

internal actual fun Frame.samplesAsFloats(channel: Int, destination: FloatArray, offset: Int, count: Int): Int =
    withNative { frame ->
        destination.usePinned { ffkmp_frame_samples_to_float(frame, channel, it.addressOf(offset), count) }
            .also { check0(it, "frame samples") }
    }
