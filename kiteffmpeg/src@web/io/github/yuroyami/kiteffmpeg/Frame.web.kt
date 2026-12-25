package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_a53_cc
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_alloc
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_ch_layout_mask
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_ch_layout_text
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_channels
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_alpha_mode
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_metadata
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_chroma_location
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_clone
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_color_primaries
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_color_range
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_color_trc
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_colorspace
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_content_light
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_convert_display_size
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_convert_pixfmt
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_copy_to_buffer
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_dovi_compose_prepare
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_dovi_compose_rows
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_dovi_metadata
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_dovi_rpu
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_duration
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_fill_audio
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_fill_video
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_field_order
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_view
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_format
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_free
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_get_buffer
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_hdr10plus
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_apply_gain_map
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_hdr_message
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_height
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_is_hardware
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_is_damaged
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_is_keyframe
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_linesize
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_mastering_display
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_nb_samples
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_plane
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_plane_count
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_plane_height
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_plane_row_bytes
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_pts
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_refused_matrix
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_sample_aspect_ratio
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_sample_rate
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_samples_to_float
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_set_ch_layout_default
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_set_color
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_set_format
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_set_height
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_set_nb_samples
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_set_duration
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_set_pts
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_set_sample_aspect_ratio
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_set_sample_rate
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_set_width
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_side_data
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_frame_width
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_image_get_buffer_size
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_rescale_q
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_samples_copy_to_buffer
import io.github.yuroyami.kiteffmpeg.wasm.ffkmp_samples_get_buffer_size
import kotlin.js.JsAny

/**
 * A decoded frame, as a handle into the codec module.
 *
 * The pointer is an opaque `Int` on this side and is never dereferenced here; every read is a call.
 * The frame is owned: [close] frees it, and closing twice is a no-op because the pointer is cleared.
 * A frame collected without [close] is freed late by [WebReaper], with a warning.
 */
public actual class Frame internal constructor(
    internal var pointer: Int,
    internal val streamIndex: Int,
    internal val type: MediaType,
    internal val timeBase: Rational,
) : AutoCloseable {

    /** The codec module that holds this frame, also after the page loaded another one. */
    private val owner: JsAny? = moduleInUseOrNull()

    internal fun module(): JsAny = owner ?: requireModule()

    /** True while [NativeLedger] counts this frame as live. */
    private val counted: Boolean = WebReaper.watch(this, owner, pointer, WebReaper.FRAME)

    /** A closed frame throws IllegalStateException here, as it does on the JVM, Android and native. */
    private fun alive(): Int {
        check(pointer != 0) { "Frame is closed, its native buffers are gone" }
        return pointer
    }

    /** This frame's address, for a call in [module], where a frame of another module names something else. */
    internal fun pointerIn(module: JsAny): Int {
        val address = alive()
        require(module() === module) { "this frame belongs to another codec module" }
        return address
    }

    public actual val info: FrameInfo
        get() {
            val m = module()
            val p = alive()
            return FrameInfo(
                streamIndex = streamIndex,
                type = type,
                pts = ffkmp_frame_pts(m, p),
                timeBase = timeBase,
                width = ffkmp_frame_width(m, p),
                height = ffkmp_frame_height(m, p),
                pixelFormat = if (type == MediaType.Video) pixelFormatOf(m, ffkmp_frame_format(m, p)) else PixelFormat.None,
                sampleCount = ffkmp_frame_nb_samples(m, p),
                sampleRate = ffkmp_frame_sample_rate(m, p),
                channelCount = ffkmp_frame_channels(m, p),
                sampleFormat = if (type == MediaType.Audio) sampleFormatOf(m, ffkmp_frame_format(m, p)) else SampleFormat.None,
                // Each frame's own layout and pixel shape, as the other backends read them. Left
                // at their defaults, every web frame said square pixels and no layout, whatever
                // its stream declared (#130). 0 from the helper means no mask to report.
                channelLayoutMask = if (type == MediaType.Audio) {
                    ffkmp_frame_ch_layout_mask(m, p).takeIf { it != 0L }
                } else null,
                duration = ffkmp_frame_duration(m, p),
                isKeyframe = ffkmp_frame_is_keyframe(m, p) != 0,
                isDamaged = ffkmp_frame_is_damaged(m, p) != 0,
                fieldOrder = FieldOrder.ofCode(ffkmp_frame_field_order(m, p)),
                view = videoViewOf(ffkmp_frame_view(m, p)),
                color = declaredColor(
                    matrix = ffkmp_frame_colorspace(m, p),
                    primaries = ffkmp_frame_color_primaries(m, p),
                    transfer = ffkmp_frame_color_trc(m, p),
                    range = ffkmp_frame_color_range(m, p),
                    chromaLocation = ffkmp_frame_chroma_location(m, p),
                    alphaMode = ffkmp_frame_alpha_mode(m, p),
                    width = ffkmp_frame_width(m, p),
                    height = ffkmp_frame_height(m, p),
                ),
                sampleAspectRatio = if (type == MediaType.Video) {
                    readRational(m, fallbackNum = 1, fallbackDen = 1) { n, d -> ffkmp_frame_sample_aspect_ratio(m, p, n, d) }
                } else Rational(1, 1),
                // cropLeft and cropTop stay 0: they belong to hardware surfaces, and the web has none.
                isHardware = ffkmp_frame_is_hardware(m, p) != 0,
                hdr = if (type == MediaType.Video) {
                    readHdr(
                        m,
                        display = { q, flags -> ffkmp_frame_mastering_display(m, p, q, flags) },
                        light = { maxCll, maxFall -> ffkmp_frame_content_light(m, p, maxCll, maxFall) },
                    )
                } else null,
                channelLayout = if (type == MediaType.Audio) readLayoutText(m) { text, size -> ffkmp_frame_ch_layout_text(m, p, text, size) } else null,
            )
        }

    public actual val tags: Map<String, String>
        get() = readMetadata(module(), ffkmp_frame_metadata(module(), alive()))

    public actual fun copyPlanesToByteArray(): ByteArray {
        val size = planesByteCount()
        // An empty answer for a frame that genuinely carries nothing, which is what the common
        // contract promises and what the other backends do. Throwing here made an unreferenced
        // frame a failure on this backend alone.
        if (size == 0) return ByteArray(0)
        return ByteArray(size).also { copyPlanes(it, size) }
    }

    public actual fun planesByteCount(): Int {
        val m = module()
        val p = alive()
        // A frame with no picture or no samples holds 0 bytes, as on the native backend. FFmpeg
        // refuses to size one, so it is never asked.
        val size = when (type) {
            MediaType.Video -> {
                val width = ffkmp_frame_width(m, p)
                val height = ffkmp_frame_height(m, p)
                val format = ffkmp_frame_format(m, p)
                if (width <= 0 || height <= 0 || format < 0) return 0
                ffkmp_image_get_buffer_size(m, format, width, height, 1)
            }
            MediaType.Audio -> {
                if (ffkmp_frame_nb_samples(m, p) <= 0) return 0
                ffkmp_samples_get_buffer_size(m, p)
            }
            else -> return 0
        }
        // A NEGATIVE size is an error: that is FFmpeg refusing to describe the frame, not a
        // frame with no bytes.
        if (size < 0) throw FFmpegException(FFmpegError.Internal("this frame reports no copyable bytes ($size)"))
        return size
    }

    /**
     * Where the planes of this frame lie in memory, for a copy that reads them without the codec
     * (#183). Null when a plane has no pointer here, as a planar audio frame past eight channels.
     */
    internal fun planeLayout(): WebPlaneLayout? {
        val m = module()
        val p = alive()
        val count = ffkmp_frame_plane_count(m, p)
        val video = type == MediaType.Video
        val planes = ArrayList<WebPlane>(count)
        for (plane in 0 until count) {
            val pointer = ffkmp_frame_plane(m, p, plane)
            if (pointer == 0) return null
            val rowBytes = ffkmp_frame_plane_row_bytes(m, p, plane)
            val rows = if (video) ffkmp_frame_plane_height(m, p, plane) else 1
            val stride = if (video) ffkmp_frame_linesize(m, p, plane) else rowBytes
            planes += WebPlane(pointer, stride, rowBytes, rows)
        }
        val layout = WebPlaneLayout(planes)
        // The layout must say what the codec's own copy says, or the copy goes through the codec.
        return layout.takeIf { it.byteCount == planesByteCount() }
    }

    public actual fun copyPlanesInto(destination: ByteArray): Int {
        val size = planesByteCount()
        if (destination.size < size) throw destinationTooShort(destination.size, size)
        if (size > 0) copyPlanes(destination, size)
        return size
    }

    public actual fun closedCaptions(): ByteArray? {
        val m = module()
        val p = alive()
        val size = ffkmp_frame_a53_cc(m, p, 0, 0)
        if (size < 0) throw FFmpegException(webAvError(m, size, "reading closed captions"))
        if (size == 0) return null
        val buffer = wasmAlloc(m, size)
        try {
            val written = ffkmp_frame_a53_cc(m, p, buffer, size)
            if (written != size) throw FFmpegException(FFmpegError.Internal("closed captions wrote $written of $size bytes"))
            return readBytes(m, buffer, size)
        } finally {
            wasmFree(m, buffer)
        }
    }

    public actual fun sideData(type: FrameSideDataType): ByteArray? = sideDataAt(type, 0)

    public actual fun allSideData(type: FrameSideDataType): List<ByteArray> = collectSideData { sideDataAt(type, it) }

    private fun sideDataAt(type: FrameSideDataType, index: Int): ByteArray? {
        val m = module()
        val p = alive()
        val size = ffkmp_frame_side_data(m, p, type.avValue, index, 0, 0)
        if (size == NO_SIDE_DATA) return null
        if (size < 0) throw FFmpegException(webAvError(m, size, "reading frame side data"))
        if (size == 0) return ByteArray(0)
        val buffer = wasmAlloc(m, size)
        try {
            val copied = ffkmp_frame_side_data(m, p, type.avValue, index, buffer, size)
            if (copied < 0) throw FFmpegException(webAvError(m, copied, "reading frame side data"))
            return readBytes(m, buffer, copied)
        } finally {
            wasmFree(m, buffer)
        }
    }

    internal actual fun hdrMessage(message: Int): ByteArray? {
        val m = module()
        val p = alive()
        val size = ffkmp_frame_hdr_message(m, p, message, 0, 0)
        if (size == NO_SIDE_DATA) return null
        if (size < 0) throw FFmpegException(webAvError(m, size, "reading the HDR message"))
        val buffer = wasmAlloc(m, size)
        try {
            ffkmp_frame_hdr_message(m, p, message, buffer, size)
            return readBytes(m, buffer, size)
        } finally {
            wasmFree(m, buffer)
        }
    }

    public actual fun hdr10Plus(): Hdr10PlusMetadata? {
        val m = module()
        val p = alive()
        val ints = wasmAlloc(m, HDR10_PLUS_INTS * 4)
        try {
            val rc = ffkmp_frame_hdr10plus(m, p, ints, HDR10_PLUS_INTS)
            if (rc < 0) throw FFmpegException(webAvError(m, rc, "reading HDR10+ metadata"))
            if (rc == 0) return null
            return hdr10PlusMetadataOf(IntArray(HDR10_PLUS_INTS) { readInt32(m, ints + it * 4) })
        } finally {
            wasmFree(m, ints)
        }
    }

    public actual fun dolbyVision(): DolbyVisionMetadata? {
        val m = module()
        val p = alive()
        val ints = wasmAlloc(m, DOLBY_VISION_INTS * 4)
        try {
            val rc = ffkmp_frame_dovi_metadata(m, p, ints)
            if (rc < 0) throw FFmpegException(webAvError(m, rc, "reading Dolby Vision metadata"))
            if (rc == 0) return null
            return dolbyVisionMetadataOf(IntArray(DOLBY_VISION_INTS) { readInt32(m, ints + it * 4) })
        } finally {
            wasmFree(m, ints)
        }
    }

    public actual fun dolbyVisionRpu(): DolbyVisionRpu? {
        val m = module()
        val p = alive()
        val ints = wasmAlloc(m, DOLBY_VISION_RPU_INTS * 4)
        try {
            val rc = ffkmp_frame_dovi_rpu(m, p, ints, DOLBY_VISION_RPU_INTS)
            if (rc < 0) throw FFmpegException(webAvError(m, rc, "reading the Dolby Vision RPU"))
            if (rc == 0) return null
            return dolbyVisionRpuOf(IntArray(DOLBY_VISION_RPU_INTS) { readInt32(m, ints + it * 4) })
        } finally {
            wasmFree(m, ints)
        }
    }

    public actual fun beginDolbyVisionComposition(): DolbyVisionComposition? {
        val m = module()
        val p = alive()
        if (ffkmp_frame_is_hardware(m, p) != 0) throw dolbyVisionHardwareRefusal()
        val composed = allocated(ffkmp_frame_alloc(m), "a frame")
        val rc = ffkmp_frame_dovi_compose_prepare(m, p, composed)
        if (rc <= 0) {
            ffkmp_frame_free(m, composed)
            if (rc == 0) return null
            throw dolbyVisionPrepareFailure(
                webAvError(m, rc, "preparing a Dolby Vision composition"),
                pixelFormatOf(m, ffkmp_frame_format(m, p)),
            )
        }
        val output = Frame(composed, streamIndex, type, timeBase)
        val cloned = ffkmp_frame_clone(m, p)
        if (cloned == 0) {
            output.close()
            throw outOfCodecMemory("a copy of a frame")
        }
        return DolbyVisionComposition(Frame(cloned, streamIndex, type, timeBase), output, ffkmp_frame_height(m, p))
    }

    public actual fun composeDolbyVision(): Frame? = beginDolbyVisionComposition()?.let(::composeWhole)

    /** Copies the frame's [size] bytes through a module buffer into the start of [destination]. */
    private fun copyPlanes(destination: ByteArray, size: Int) {
        val m = module()
        val p = alive()
        val buffer = wasmAlloc(m, size)
        try {
            val written = if (type == MediaType.Video) {
                ffkmp_frame_copy_to_buffer(m, p, buffer, size)
            } else {
                ffkmp_samples_copy_to_buffer(m, p, buffer, size)
            }
            if (written != size) throw FFmpegException(FFmpegError.Internal("frame copy wrote $written of $size bytes"))
            readBytesInto(m, buffer, destination, size)
        } finally {
            wasmFree(m, buffer)
        }
    }

    public actual fun copy(): Frame {
        val m = module()
        val cloned = allocated(ffkmp_frame_clone(m, alive()), "a copy of a frame")
        return Frame(cloned, streamIndex, type, timeBase)
    }

    /**
     * Always refused: the web decodes in software, so every frame is in main memory already.
     */
    public actual fun downloadFromHardware(): Frame = throw FFmpegException(
        FFmpegError.InvalidArgument(
            0,
            "this frame is not a hardware frame: the web backend decodes in software, so there is " +
                "nothing to download. Use copy() to take an owned snapshot.",
        ),
    )

    public actual fun encodeImage(codec: CodecId): ByteArray = throw noImageEncoding()

    public actual fun encodeImage(codec: CodecId, options: ImageOptions): ByteArray = throw noImageEncoding()

    private fun noImageEncoding(): FFmpegException =
        FFmpegException(FFmpegError.Unsupported(
            0, "Encoding an image is not implemented on the web backend. The web build carries the " +
                "playback half of KiteFFmpeg; encoders were left out because " +
                "the browser has its own in WebCodecs.",
        ))

    actual override fun close() {
        val p = pointer
        if (p != 0) {
            pointer = 0
            WebReaper.forget(this, owner, WebReaper.FRAME, counted)
            ffkmp_frame_free(module(), p)
        }
    }

    public actual companion object {
        public actual fun ofVideo(
            bytes: ByteArray,
            width: Int,
            height: Int,
            pixelFormat: PixelFormat,
            ptsMicros: Long,
        ): Frame = ofVideo(bytes, width, height, pixelFormat, ColorInfo.Unspecified, Rational(0, 1), ptsMicros)

        public actual fun ofVideo(
            bytes: ByteArray,
            width: Int,
            height: Int,
            pixelFormat: PixelFormat,
            color: ColorInfo,
            sampleAspectRatio: Rational,
            ptsMicros: Long,
        ): Frame {
            require(width > 0 && height > 0) { "Invalid dimensions ${width}x$height" }
            if (bytes.isEmpty()) throw emptyPicture(width, height, pixelFormat)
            val m = requireModule()
            val format = pixelFormatId(m, pixelFormat)
            if (format < 0) throw FFmpegException(FFmpegError.InvalidArgument(0, "Unknown pixel format '${pixelFormat.name}'"))
            return author(
                m, bytes, ptsMicros, MediaType.Video,
                "need packed ${pixelFormat.name} planes for ${width}x$height",
                shape = { frame ->
                    ffkmp_frame_set_width(m, frame, width)
                    ffkmp_frame_set_height(m, frame, height)
                    ffkmp_frame_set_format(m, frame, format)
                    val (primaries, transfer, matrix, range, chroma) = color.withoutGuesses().encoderValues()
                    val coloured = ffkmp_frame_set_color(m, frame, primaries, transfer, matrix, range, chroma)
                    if (coloured < 0) throw FFmpegException(webAvError(m, coloured, "the colour of a frame"))
                    val shaped = ffkmp_frame_set_sample_aspect_ratio(m, frame, sampleAspectRatio.num, sampleAspectRatio.den)
                    if (shaped < 0) throw FFmpegException(webAvError(m, shaped, "the sample aspect ratio of a frame"))
                },
                fill = { frame, from -> ffkmp_frame_fill_video(m, frame, from, bytes.size) },
            )
        }

        public actual fun ofAudio(
            bytes: ByteArray,
            sampleCount: Int,
            sampleRate: Int,
            channels: Int,
            sampleFormat: SampleFormat,
            ptsMicros: Long,
        ): Frame {
            require(sampleCount > 0) { "sampleCount must be positive" }
            require(sampleRate > 0) { "sampleRate must be positive" }
            require(channels in 1..8) { "channels must be 1..8 (got $channels)" }
            if (bytes.isEmpty()) throw emptySound(sampleCount, channels, sampleFormat)
            val m = requireModule()
            val format = sampleFormatId(m, sampleFormat)
            if (format < 0) throw FFmpegException(FFmpegError.InvalidArgument(0, "Unknown sample format '${sampleFormat.name}'"))
            return author(
                m, bytes, ptsMicros, MediaType.Audio,
                "need $sampleCount ${sampleFormat.name} samples x $channels ch",
                shape = { frame ->
                    ffkmp_frame_set_nb_samples(m, frame, sampleCount)
                    ffkmp_frame_set_sample_rate(m, frame, sampleRate)
                    ffkmp_frame_set_format(m, frame, format)
                    ffkmp_frame_set_ch_layout_default(m, frame, channels)
                },
                fill = { frame, from -> ffkmp_frame_fill_audio(m, frame, from, bytes.size) },
            )
        }

        /** A frame of the geometry [shape] sets, filled from [bytes] by way of the module's memory. */
        internal inline fun author(
            m: JsAny,
            bytes: ByteArray,
            ptsMicros: Long,
            type: MediaType,
            needs: String,
            shape: (frame: Int) -> Unit,
            fill: (frame: Int, from: Int) -> Int,
        ): Frame {
            val staged = wasmAlloc(m, bytes.size)
            try {
                writeBytes(m, staged, bytes, bytes.size)
                val frame = allocated(ffkmp_frame_alloc(m), "a frame")
                try {
                    shape(frame)
                    val buffers = ffkmp_frame_get_buffer(m, frame, 0)
                    if (buffers < 0) throw FFmpegException(webAvError(m, buffers, "allocating the planes of a frame"))
                    val filled = fill(frame, staged)
                    if (filled < 0) throw FFmpegException(webAvError(m, filled, "filling a frame ($needs)"))
                    ffkmp_frame_set_pts(m, frame, ptsMicros)
                } catch (failure: Throwable) {
                    ffkmp_frame_free(m, frame)
                    throw failure
                }
                return Frame(frame, streamIndex = -1, type, Rational.Microseconds)
            } finally {
                wasmFree(m, staged)
            }
        }
    }
}

internal actual fun rescaleQ(value: Long, source: Rational, destination: Rational): Long =
    ffkmp_rescale_q(requireModule(), value, source.num, source.den, destination.num, destination.den)

internal actual fun composeDolbyVisionRows(source: Frame, output: Frame, startRow: Int, endRowExclusive: Int) {
    val rc = ffkmp_frame_dovi_compose_rows(source.module(), source.pointer, output.pointer, startRow, endRowExclusive)
    if (rc < 0) {
        throw FFmpegException(
            webAvError(source.module(), rc, "Dolby Vision composition of rows $startRow until $endRowExclusive"),
        )
    }
}

internal actual fun Frame.applyGainMap(map: Frame, numbers: ByteArray): Frame? {
    val m = module()
    val room = wasmAlloc(m, numbers.size)
    try {
        writeBytes(m, room, numbers, numbers.size)
        val joined = ffkmp_frame_apply_gain_map(m, pointerIn(m), map.pointerIn(m), room, numbers.size)
        return if (joined == 0) null else Frame(joined, streamIndex, type, timeBase)
    } finally {
        wasmFree(m, room)
    }
}

internal actual fun Frame.converted(format: PixelFormat): Frame =
    convertedBy(format) { m, frame, code -> ffkmp_frame_convert_pixfmt(m, frame, code) }

internal actual fun Frame.convertedForScreen(format: PixelFormat, width: Int, height: Int): Frame =
    convertedBy(format) { m, frame, code -> ffkmp_frame_convert_display_size(m, frame, code, width, height) }

private inline fun Frame.convertedBy(format: PixelFormat, convert: (JsAny, Int, Int) -> Int): Frame {
    val m = module()
    val source = pointerIn(m)
    val code = pixelFormatId(m, format)
    if (code < 0) throw unknownPixelFormat(format)
    val converted = convert(m, source, code)
    if (converted == 0) throw conversionFailure(m, source, code)
    return Frame(converted, streamIndex, type, timeBase)
}

/** The exception of a conversion that answered NULL: a colour matrix without a conversion by name, and any other cause without one. */
private fun conversionFailure(m: JsAny, frame: Int, format: Int): FFmpegException {
    val name = wasmAlloc(m, MATRIX_NAME_BYTES)
    try {
        if (ffkmp_frame_refused_matrix(m, frame, format, 0, name, MATRIX_NAME_BYTES) == 0) {
            return FFmpegException(FFmpegError.Internal("frame pixel-format conversion failed"))
        }
        val matrix = readFixedString(m, name, MATRIX_NAME_BYTES)
        return FFmpegException(FFmpegError.Unsupported(FFmpegError.AVERROR_PATCHWELCOME, "no pixel conversion for the colour matrix $matrix"))
    } finally {
        wasmFree(m, name)
    }
}

private const val MATRIX_NAME_BYTES = 64

internal actual fun Frame.samplesAsFloats(channel: Int, destination: FloatArray, offset: Int, count: Int): Int {
    val m = module()
    val frame = pointerIn(m)
    val floats = wasmAlloc(m, count * 4)
    try {
        val rc = ffkmp_frame_samples_to_float(m, frame, channel, floats, count)
        if (rc < 0) throw FFmpegException(webAvError(m, rc, "frame samples"))
        val bytes = ByteArray(rc * 4)
        readBytesInto(m, floats, bytes, bytes.size)
        for (i in 0 until rc) {
            val at = i * 4
            destination[offset + i] = Float.fromBits(
                (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8) or
                    ((bytes[at + 2].toInt() and 0xFF) shl 16) or (bytes[at + 3].toInt() shl 24),
            )
        }
        return rc
    } finally {
        wasmFree(m, floats)
    }
}

internal actual fun Frame.setTimes(pts: Long, duration: Long) {
    val m = module()
    ffkmp_frame_set_pts(m, pointerIn(m), pts)
    ffkmp_frame_set_duration(m, pointerIn(m), duration)
}
