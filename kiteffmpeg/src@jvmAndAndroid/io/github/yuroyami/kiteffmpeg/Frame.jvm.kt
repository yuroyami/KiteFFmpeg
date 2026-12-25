package io.github.yuroyami.kiteffmpeg

public actual class Frame internal constructor(
    token: Long,
    private val ownsToken: Boolean,
    internal val streamIndex: Int,
    internal val streamType: MediaType,
    internal val streamTimeBase: Rational,
) : AutoCloseable {
    /**
     * Guards the token for the full duration of every native call against a concurrent [close].
     * The JNI handle table only guarantees a non-torn lookup; it does not keep the native object
     * alive across an operation, so the mutual exclusion has to happen here, at the boundary where
     * both the operation and the close enter native code.
     */
    internal val lock: Any get() = claim

    /**
     * The native frame and how it goes. An owning frame that is collected without [close] has it
     * freed by [NativeReaper] and logs a warning (#242); a view onto another owner's frame is only
     * unreferenced by its own [close].
     */
    private val claim = NativeClaim(token, "Frame", if (ownsToken) FREE_FRAME else UNREF_FRAME)

    internal val token: Long get() = claim.token

    init {
        if (ownsToken && token != 0L) claim.watch(this)
    }

    internal fun checkOpen(): Long {
        check(token != 0L) { "Frame is closed, its native buffers are gone" }
        return token
    }

    /** Run [block] with the open token while holding [lock], excluding a concurrent [close]. */
    internal inline fun <R> locked(block: (Long) -> R): R = synchronized(lock) { block(checkOpen()) }

    private var cachedInfo: FrameInfo? = null
    public actual val info: FrameInfo
        get() = locked { open ->
            cachedInfo ?: readInfo(open).also { cachedInfo = it }
        }

    public actual val tags: Map<String, String>
        get() = locked { readMetadata(Internals.frameMetadata(it)) }

    private fun readInfo(open: Long): FrameInfo = FrameInfo(
        streamIndex = streamIndex,
        type = streamType,
        pts = Internals.framePts(open),
        timeBase = streamTimeBase,
        width = Internals.frameWidth(open),
        height = Internals.frameHeight(open),
        pixelFormat = if (streamType == MediaType.Video) {
            pixelFormatFromAv(Internals.frameFormat(open))
        } else PixelFormat.None,
        sampleCount = Internals.frameSampleCount(open),
        sampleRate = Internals.frameSampleRate(open),
        channelCount = if (streamType == MediaType.Audio) Internals.frameChannels(open) else 0,
        sampleFormat = if (streamType == MediaType.Audio) {
            sampleFormatFromAv(Internals.frameFormat(open))
        } else SampleFormat.None,
        channelLayoutMask = if (streamType == MediaType.Audio) {
            Internals.frameChannelLayout(open).takeIf { it != 0L }
        } else null,
        duration = Internals.frameDuration(open),
        isKeyframe = Internals.frameIsKeyframe(open),
        color = if (streamType == MediaType.Video) readColorInfo(open) else ColorInfo.Unspecified,
        sampleAspectRatio = if (streamType == MediaType.Video) {
            Internals.frameSampleAspectRatio(open).let { if (it.num == 0) Rational(1, 1) else it }
        } else Rational(1, 1),
        isHardware = Internals.frameIsHardware(open),
        hdr = if (streamType == MediaType.Video) Internals.frameHdr(open) else null,
        cropLeft = Internals.frameCropLeft(open),
        cropTop = Internals.frameCropTop(open),
        isDamaged = Internals.frameIsDamaged(open),
        fieldOrder = FieldOrder.ofCode(Internals.frameFieldOrder(open)),
        view = if (streamType == MediaType.Video) Internals.frameView(open) else null,
        channelLayout = if (streamType == MediaType.Audio) Internals.frameChannelLayoutText(open) else null,
    )

    private fun readColorInfo(open: Long): ColorInfo = declaredColor(
        matrix = Internals.frameColorSpace(open),
        primaries = Internals.frameColorPrimaries(open),
        transfer = Internals.frameColorTransfer(open),
        range = Internals.frameColorRange(open),
        chromaLocation = Internals.frameChromaLocation(open),
        alphaMode = Internals.frameAlphaMode(open),
        width = Internals.frameWidth(open),
        height = Internals.frameHeight(open),
    )

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun copyPlanesToByteArray(): ByteArray = locked { Internals.frameCopyPlanes(it) }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun planesByteCount(): Int = locked { planesByteCount(it) }

    private fun planesByteCount(open: Long): Int =
        Internals.framePlanesSize(open).also { check0(it, "frame planes size") }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun copyPlanesInto(destination: ByteArray): Int = locked { open ->
        val needed = planesByteCount(open)
        if (destination.size < needed) throw destinationTooShort(destination.size, needed)
        if (needed == 0) return@locked 0
        Internals.frameCopyPlanesInto(open, destination).also { check0(it, "frame planes copy") }
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun closedCaptions(): ByteArray? = locked { Internals.frameClosedCaptions(it) }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun sideData(type: FrameSideDataType): ByteArray? = locked { Internals.frameSideData(it, type.avValue, 0) }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun allSideData(type: FrameSideDataType): List<ByteArray> =
        locked { frame -> collectSideData { Internals.frameSideData(frame, type.avValue, it) } }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun hdr10Plus(): Hdr10PlusMetadata? = locked { Internals.frameHdr10Plus(it) }

    internal actual fun hdrMessage(message: Int): ByteArray? = locked { Internals.frameHdrMessage(it, message) }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun dolbyVision(): DolbyVisionMetadata? = locked { Internals.frameDolbyVision(it) }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun dolbyVisionRpu(): DolbyVisionRpu? = locked { Internals.frameDolbyVisionRpu(it) }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun beginDolbyVisionComposition(): DolbyVisionComposition? = locked { source ->
        if (Internals.frameIsHardware(source)) throw dolbyVisionHardwareRefusal()
        val composed = Internals.frameAlloc()
        val rc = Internals.frameDolbyVisionPrepare(source, composed)
        if (rc <= 0) {
            Internals.frameFree(composed)
            if (rc == 0) return@locked null
            throw dolbyVisionPrepareFailure(avError(rc), pixelFormatFromAv(Internals.frameFormat(source)))
        }
        val output = Frame(
            token = composed,
            ownsToken = true,
            streamIndex = streamIndex,
            streamType = streamType,
            streamTimeBase = streamTimeBase,
        )
        val reference = try {
            Frame(
                token = Internals.frameClone(source),
                ownsToken = true,
                streamIndex = streamIndex,
                streamType = streamType,
                streamTimeBase = streamTimeBase,
            )
        } catch (failure: Throwable) {
            output.close()
            throw failure
        }
        DolbyVisionComposition(reference, output, Internals.frameHeight(source))
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun composeDolbyVision(): Frame? = beginDolbyVisionComposition()?.let(::composeWhole)

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun copy(): Frame = locked { open ->
        Frame(
            token = Internals.frameClone(open),
            ownsToken = true,
            streamIndex = streamIndex,
            streamType = streamType,
            streamTimeBase = streamTimeBase,
        )
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun downloadFromHardware(): Frame = locked { source ->
        val downloaded = Internals.frameAlloc()
        val rc = Internals.frameHwDownload(source, downloaded)
        if (rc < 0) {
            Internals.frameFree(downloaded)
            throw FFmpegException(avError(rc))
        }
        Frame(
            token = downloaded,
            ownsToken = true,
            streamIndex = streamIndex,
            streamType = streamType,
            streamTimeBase = streamTimeBase,
        )
    }

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun encodeImage(codec: CodecId): ByteArray = encodeImage(codec, ImageJob.AsItIs)

    @Throws(FFmpegException::class, IllegalStateException::class)
    public actual fun encodeImage(codec: CodecId, options: ImageOptions): ByteArray = encodeImage(codec, options.job())

    private fun encodeImage(codec: CodecId, job: ImageJob): ByteArray = locked { source ->
        requireImageFrame(streamType, Internals.frameWidth(source), Internals.frameHeight(source), Internals.frameFormat(source))
        val encoder = Internals.findEncoderByName(codecLookups.encoderFor(codec, null))
        if (encoder == 0L) throw noImageEncoder(codec)
        try {
            Internals.frameEncodeImage(source, encoder, job.maxWidth, job.maxHeight, job.quality, job.square, job.upright)
        } finally {
            Internals.codecRelease(encoder)
        }
    }

    actual override fun close() {
        synchronized(lock) { claim.release() }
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
            Internals.requireCompatible()
            require(width > 0 && height > 0) { "Invalid dimensions ${width}x$height" }
            val format = pixelFormatToAv(pixelFormat)
            if (format < 0) {
                throw FFmpegException(FFmpegError.InvalidArgument(0, "Unknown pixel format '${pixelFormat.name}'"))
            }
            val tooShort = "frame_fill_video (need packed ${pixelFormat.name} planes for ${width}x$height)"
            // Before the picture is allocated. A size that FFmpeg cannot count fails in the allocation.
            if (bytes.size < Internals.frameVideoBytes(format, width, height)) check0(AVERROR_EINVAL, tooShort)
            val token = Internals.frameAlloc()
            try {
                Internals.frameSetWidth(token, width)
                Internals.frameSetHeight(token, height)
                Internals.frameSetFormat(token, format)
                check0(Internals.frameGetBuffer(token, 0), "av_frame_get_buffer (video)")
                check0(Internals.frameFillVideo(token, bytes), tooShort)
                check0(Internals.frameSetColor(token, color.withoutGuesses().encoderValues()), "the colour of a frame")
                check0(Internals.frameSetSar(token, sampleAspectRatio), "the sample aspect ratio of a frame")
                Internals.frameSetPts(token, ptsMicros)
                return Frame(token, true, -1, MediaType.Video, Rational.Microseconds)
            } catch (error: Throwable) {
                Internals.frameFree(token)
                throw error
            }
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
            Internals.requireCompatible()
            require(sampleCount > 0) { "sampleCount must be positive" }
            require(sampleRate > 0) { "sampleRate must be positive" }
            require(channels in 1..8) { "channels must be 1..8 (got $channels)" }
            val format = sampleFormatToAv(sampleFormat)
            if (format < 0) {
                throw FFmpegException(FFmpegError.InvalidArgument(0, "Unknown sample format '${sampleFormat.name}'"))
            }
            val token = Internals.frameAlloc()
            try {
                Internals.frameSetSampleCount(token, sampleCount)
                Internals.frameSetSampleRate(token, sampleRate)
                Internals.frameSetFormat(token, format)
                Internals.frameSetChannels(token, channels)
                check0(Internals.frameGetBuffer(token, 0), "av_frame_get_buffer (audio)")
                check0(
                    Internals.frameFillAudio(token, bytes),
                    "frame_fill_audio (need $sampleCount ${sampleFormat.name} samples x $channels ch)",
                )
                Internals.frameSetPts(token, ptsMicros)
                return Frame(token, true, -1, MediaType.Audio, Rational.Microseconds)
            } catch (error: Throwable) {
                Internals.frameFree(token)
                throw error
            }
        }
    }
}

internal object FrameOps {
    fun acquire(
        streamIndex: Int = -1,
        streamType: MediaType = MediaType.Video,
        timeBase: Rational = Rational.Microseconds,
    ): Frame = Frame(Internals.frameAlloc(), true, streamIndex, streamType, timeBase)

    fun wrap(token: Long, streamIndex: Int, streamType: MediaType, timeBase: Rational): Frame =
        Frame(token, false, streamIndex, streamType, timeBase)
}

/** Reads both tokens without the frames' locks, so that bands on several threads run at once. */
internal actual fun composeDolbyVisionRows(source: Frame, output: Frame, startRow: Int, endRowExclusive: Int) {
    check0(
        Internals.frameDolbyVisionRows(source.checkOpen(), output.checkOpen(), startRow, endRowExclusive),
        "Dolby Vision composition of rows $startRow until $endRowExclusive",
    )
}

/** `AVERROR(EINVAL)`, which every system numbers 22. */
private const val AVERROR_EINVAL = -22

private val FREE_FRAME: (Long) -> Unit = { Internals.frameFree(it) }
private val UNREF_FRAME: (Long) -> Unit = { Internals.frameUnref(it) }

internal actual fun Frame.copyAt(pts: Long, timeBase: Rational): Frame = locked { open ->
    val cloned = Internals.frameClone(open)
    try {
        Internals.frameSetPts(cloned, pts)
    } catch (error: Throwable) {
        Internals.frameFree(cloned)
        throw error
    }
    Frame(
        token = cloned,
        ownsToken = true,
        streamIndex = streamIndex,
        streamType = streamType,
        streamTimeBase = timeBase,
    )
}

internal actual fun Frame.setTimes(pts: Long, duration: Long): Unit = locked { open ->
    Internals.frameSetPts(open, pts)
    Internals.frameSetDuration(open, duration)
}

internal actual fun Frame.applyGainMap(map: Frame, numbers: ByteArray): Frame? = locked { open ->
    val joined = map.locked { Internals.frameApplyGainMap(open, it, numbers) }
    if (joined == 0L) null else Frame(joined, ownsToken = true, streamIndex = streamIndex, streamType = streamType, streamTimeBase = streamTimeBase)
}

internal actual fun Frame.converted(format: PixelFormat): Frame =
    convertedBy(format) { open, code -> Internals.frameConvertPixfmt(open, code) }

internal actual fun Frame.convertedForScreen(format: PixelFormat, width: Int, height: Int): Frame =
    convertedBy(format) { open, code -> Internals.frameConvertDisplay(open, code, width, height) }

private inline fun Frame.convertedBy(format: PixelFormat, convert: (Long, Int) -> Long): Frame = locked { open ->
    val code = pixelFormatToAv(format)
    if (code < 0) throw unknownPixelFormat(format)
    Frame(convert(open, code), ownsToken = true, streamIndex = streamIndex, streamType = streamType, streamTimeBase = streamTimeBase)
}

internal actual fun Frame.samplesAsFloats(channel: Int, destination: FloatArray, offset: Int, count: Int): Int =
    locked { open -> Internals.frameSamplesToFloat(open, channel, destination, offset, count).also { check0(it, "frame samples") } }
