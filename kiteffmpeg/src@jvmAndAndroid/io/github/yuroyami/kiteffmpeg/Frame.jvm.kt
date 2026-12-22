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
    )

    private fun readColorInfo(open: Long): ColorInfo {
        val range = Internals.frameColorRange(open)
        val declared = ColorInfo(
            matrix = ColorMatrix.fromAv(Internals.frameColorSpace(open)),
            primaries = ColorPrimaries.fromAv(Internals.frameColorPrimaries(open)),
            transfer = ColorTransfer.fromAv(Internals.frameColorTransfer(open)),
            fullRange = range == 2,
            chromaLocation = ChromaLocation.fromAv(Internals.frameChromaLocation(open)),
            rangeSpecified = range == 1 || range == 2,
        )
        return resolveDeclaredColor(declared, Internals.frameWidth(open), Internals.frameHeight(open))
    }

    @Throws(FFmpegException::class)
    public actual fun copyPlanesToByteArray(): ByteArray = locked { Internals.frameCopyPlanes(it) }

    @Throws(FFmpegException::class)
    public actual fun planesByteCount(): Int = locked { planesByteCount(it) }

    private fun planesByteCount(open: Long): Int =
        Internals.framePlanesSize(open).also { check0(it, "frame planes size") }

    @Throws(FFmpegException::class)
    public actual fun copyPlanesInto(destination: ByteArray): Int = locked { open ->
        val needed = planesByteCount(open)
        if (destination.size < needed) throw destinationTooShort(destination.size, needed)
        if (needed == 0) return@locked 0
        Internals.frameCopyPlanesInto(open, destination).also { check0(it, "frame planes copy") }
    }

    @Throws(FFmpegException::class)
    public actual fun closedCaptions(): ByteArray? = locked { Internals.frameClosedCaptions(it) }

    @Throws(FFmpegException::class)
    public actual fun dolbyVision(): DolbyVisionMetadata? = locked { Internals.frameDolbyVision(it) }

    @Throws(FFmpegException::class)
    public actual fun dolbyVisionRpu(): DolbyVisionRpu? = locked { Internals.frameDolbyVisionRpu(it) }

    @Throws(FFmpegException::class)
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

    @Throws(FFmpegException::class)
    public actual fun composeDolbyVision(): Frame? = beginDolbyVisionComposition()?.let(::composeWhole)

    @Throws(FFmpegException::class)
    public actual fun copy(): Frame = locked { open ->
        Frame(
            token = Internals.frameClone(open),
            ownsToken = true,
            streamIndex = streamIndex,
            streamType = streamType,
            streamTimeBase = streamTimeBase,
        )
    }

    /**
     * An owned copy that presents at [pts], counted in [timeBase], for a frame a constant-rate
     * output shows at a tick of its own. The pixels are shared, as with [copy].
     */
    internal fun copyAt(pts: Long, timeBase: Rational): Frame = locked { open ->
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

    @Throws(FFmpegException::class)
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

    @Throws(FFmpegException::class)
    public actual fun encodeImage(codec: CodecId): ByteArray = locked { source ->
        encodeImageLocked(source, codec)
    }

    private fun encodeImageLocked(source: Long, codec: CodecId): ByteArray {
        if (streamType != MediaType.Video) {
            throw FFmpegException(
                FFmpegError.Internal("encodeImage works on video frames, this is a $streamType frame"),
            )
        }
        val width = Internals.frameWidth(source)
        val height = Internals.frameHeight(source)
        val format = Internals.frameFormat(source)
        if (width <= 0 || height <= 0 || format < 0) {
            throw FFmpegException(FFmpegError.Internal("Frame carries no image data"))
        }

        val encoder = Internals.findEncoderByName(codecLookups.encoderFor(codec, null))
        if (encoder == 0L) {
            throw FFmpegException(FFmpegError.EncoderNotFound(0, "This build has no encoder for '${codec.name}'"))
        }
        var converted = 0L
        try {
            val fullRange = imageConversionFor(codec, format, Internals.frameColorRange(source))
            val sendFrame = if (fullRange != null || !Internals.codecSupportsPixelFormat(encoder, format)) {
                val target = fullRange ?: Internals.codecFirstPixelFormat(encoder)
                if (target < 0) {
                    throw FFmpegException(
                        FFmpegError.Internal("Encoder '${codec.name}' advertises no pixel formats"),
                    )
                }
                Internals.frameConvert(source, target).also { converted = it }
            } else source

            val context = Internals.codecCtxAlloc(encoder)
            try {
                Internals.codecCtxSetVideo(
                    context = context,
                    width = width,
                    height = height,
                    format = Internals.frameFormat(sendFrame),
                    frameRate = Rational(25, 1),
                    timeBase = Rational(1, 25),
                    bitrate = 8_000_000,
                    gop = 1,
                )
                Internals.codecCtxFullRange(context)
                check0(Internals.codecCtxOpen(context, encoder), "avcodec_open2 (image encoder)")
                val packet = Internals.packetAlloc()
                try {
                    val originalPts = Internals.framePts(sendFrame)
                    try {
                        Internals.frameSetPts(sendFrame, 0L)
                        var bytes: ByteArray? = null
                        fun drainAll() {
                            while (true) {
                                val rc = Internals.codecCtxReceivePacket(context, packet)
                                if (rc == Internals.errorEagain || rc == Internals.errorEof) return
                                check0(rc, "avcodec_receive_packet (image)")
                                if (bytes == null) bytes = Internals.packetBytes(packet)
                                Internals.packetUnref(packet)
                            }
                        }
                        while (true) {
                            val rc = Internals.codecCtxSendFrame(context, sendFrame)
                            if (rc == 0) break
                            if (rc == Internals.errorEagain) {
                                drainAll()
                                continue
                            }
                            check0(rc, "avcodec_send_frame (image)")
                        }
                        while (true) {
                            val rc = Internals.codecCtxSendFrame(context, 0L)
                            if (rc == 0 || rc == Internals.errorEof) break
                            if (rc == Internals.errorEagain) {
                                drainAll()
                                continue
                            }
                            check0(rc, "avcodec_send_frame (image flush)")
                        }
                        drainAll()
                        return bytes
                            ?: throw FFmpegException(FFmpegError.Internal("Image encoder produced no packet"))
                    } finally {
                        Internals.frameSetPts(sendFrame, originalPts)
                    }
                } finally {
                    Internals.packetFree(packet)
                }
            } finally {
                Internals.codecCtxFree(context)
            }
        } finally {
            if (converted != 0L) Internals.frameFree(converted)
            Internals.codecRelease(encoder)
        }
    }

    actual override fun close() {
        synchronized(lock) { claim.release() }
    }

    public actual companion object {
        @Throws(FFmpegException::class)
        public actual fun ofVideo(
            bytes: ByteArray,
            width: Int,
            height: Int,
            pixelFormat: PixelFormat,
            ptsMicros: Long,
        ): Frame {
            Internals.requireCompatible()
            require(width > 0 && height > 0) { "Invalid dimensions ${width}x$height" }
            val format = pixelFormatToAv(pixelFormat)
            if (format < 0) {
                throw FFmpegException(FFmpegError.Internal("Unknown pixel format '${pixelFormat.name}'"))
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
                Internals.frameSetPts(token, ptsMicros)
                return Frame(token, true, -1, MediaType.Video, Rational.Tb_us)
            } catch (error: Throwable) {
                Internals.frameFree(token)
                throw error
            }
        }

        @Throws(FFmpegException::class)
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
                throw FFmpegException(FFmpegError.Internal("Unknown sample format '${sampleFormat.name}'"))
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
                return Frame(token, true, -1, MediaType.Audio, Rational.Tb_us)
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
        timeBase: Rational = Rational.Tb_us,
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
