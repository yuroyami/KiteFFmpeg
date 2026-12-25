package io.github.yuroyami.kiteffmpeg

/**
 * One decoded frame (video or audio), backed by an opaque native owner. Close it to release the
 * buffers.
 *
 * **Ownership rule.** Frames emitted by the public `Flow` APIs ([MediaSource.decodedFrames],
 * [MediaSource.decodeStreams], [FilterGraph.process]) are owned by the collector. Each frame
 * stays valid until you [close] it. Close every collected frame. An unclosed frame holds its
 * native buffers until the garbage collector finds it, which may be never, since the collector
 * does not see native memory. On the JVM, Android and Kotlin/Native a frame collected without close
 * is then freed with a warning to the [FFmpeg.setLogSink] sink; on the web it leaks. Frames handed to a callback ([FilterGraph.feedInput]'s `onOutput`) are valid
 * only for that call. Call [copy] to take an owned snapshot of one.
 *
 * **Buffering rule.** `toList()` is safe: every frame reaches you. Do not put frames through a
 * channel the standard library made: `buffer()`, `flowOn`, `conflate` and `produceIn` all queue
 * elements they cannot close, so cancelling part way through (`buffer().take(1)` is the ordinary
 * case) drops whatever is still queued and leaks it. Use [bufferFrames] instead, which owns its
 * channel and closes what you never receive; it takes a `context` for the `flowOn` case too.
 *
 * The native representation is intentionally not exposed. Pipeline operators ([FilterGraph],
 * encoders) accept Frames directly and resolve their platform handle internally.
 */
public expect class Frame : AutoCloseable {

    /** What the frame says about itself. A value that you took before [close] stays valid after it. */
    public val info: FrameInfo

    /**
     * What a filter wrote on this frame, by FFmpeg's names. A filter that measures reports this way:
     * `ebur128=metadata=1` writes `lavfi.r128.I` and more on each block of sound. A decoder writes few
     * tags or none. Each read asks FFmpeg again, so keep the map rather than the property.
     */
    public val tags: Map<String, String>

    /**
     * Copy the frame's pixel planes (video) or samples (audio) into a flat ByteArray.
     * Planar formats stay planar and packed formats stay packed, with **no linesize padding**
     * (`align=1`, tightly packed). For yuv420p at WxH this returns `W*H*3/2` bytes
     * (Y plane, then U, then V); for fltp stereo it returns the left plane followed by
     * the right. [Frame.ofVideo] / [Frame.ofAudio] accept exactly this layout back.
     *
     * @return the frame's bytes, or an empty array for a frame that genuinely carries no
     *         data (an unreferenced frame, for example)
     * @throws FFmpegException if the copy fails
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun copyPlanesToByteArray(): ByteArray

    /**
     * The number of bytes [copyPlanesToByteArray] returns for this frame, which is the size
     * [copyPlanesInto] needs.
     *
     * @throws FFmpegException if FFmpeg cannot describe the frame's layout
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun planesByteCount(): Int

    /**
     * Copies the same bytes as [copyPlanesToByteArray] into [destination], from index 0, and
     * leaves the rest of [destination] as it was. A converter that keeps one array for every
     * frame of a stream allocates nothing per frame. Size the array with [planesByteCount].
     *
     * @return the number of bytes written, 0 for a frame that carries no data
     * @throws FFmpegException if [destination] is shorter than [planesByteCount], or if the copy
     *         fails
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun copyPlanesInto(destination: ByteArray): Int

    /**
     * The CEA-608 and CEA-708 closed captions this video frame carries: the cc_data of its ATSC
     * A/53 part 4 side data, three bytes per caption pair. In each triplet the first byte holds
     * the valid flag and the caption type, and the other two hold the caption data.
     *
     * A decoder exports these from the video bitstream, such as the SEI messages of H.264 and HEVC
     * or the user data of MPEG-2, and attaches them to the frame they arrived with.
     *
     * @return a new array with the bytes, or null when the frame carries no captions
     * @throws FFmpegException if the side data cannot be read
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun closedCaptions(): ByteArray?

    /**
     * The bytes of one kind of data that came with this frame, or null when it carries none (#568). When it carries
     * several blocks of the kind, this is the first, and [allSideData] gives them all.
     *
     * The captions, the HDR10+ and the Dolby Vision data have calls of their own that read them for you.
     * [FrameSideDataType] says what the bytes of a kind are.
     *
     * @return a new array with a copy of the bytes
     * @throws FFmpegException if the data cannot be read, as for a negative number of a kind
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun sideData(type: FrameSideDataType): ByteArray?

    /** Every block of one kind that came with this frame, in FFmpeg's order, or an empty list. See [sideData]. */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun allSideData(type: FrameSideDataType): List<ByteArray>

    /**
     * The Dolby Vision metadata of this video frame, from the RPU that FFmpeg's HEVC or AV1
     * decoder parsed and attached to it. A decoder attaches it on its own, with no option, to
     * every frame of a stream that carries an RPU, whether the decoder runs in software or hands
     * the picture to hardware.
     *
     * @return the metadata, or null when the frame carries none
     * @throws FFmpegException if the metadata cannot be read
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun dolbyVision(): DolbyVisionMetadata?

    /**
     * The HDR10+ metadata of this video frame, or null when it carries none (#512). FFmpeg's HEVC, AV1 and
     * VVC decoders attach it to each frame of a stream that has it, and VP9 gets it from the container.
     *
     * @throws FFmpegException if the metadata cannot be read
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun hdr10Plus(): Hdr10PlusMetadata?

    /** One kind of HDR data as its T.35 message, or null: 0 is HDR10+ and 1 is ST 2094-50, as the C header numbers them. */
    internal fun hdrMessage(message: Int): ByteArray?

    /**
     * The whole Dolby Vision RPU of this video frame as FFmpeg's decoder parsed it: the reshaping
     * curves, the inverse quantization and the colour matrices, which [dolbyVision] leaves out.
     * See [DolbyVisionRpu].
     *
     * @return the RPU, or null when the frame carries none
     * @throws FFmpegException if the RPU cannot be read
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun dolbyVisionRpu(): DolbyVisionRpu?

    /**
     * Starts the Dolby Vision composition of this video frame, which turns its base layer and RPU
     * into an HDR10 picture. See [DolbyVisionComposition] for what the picture is and how to
     * spread the work over several threads.
     *
     * The frame must be in memory: download a hardware frame with [downloadFromHardware] first.
     * Its picture must be 4:2:0, planar such as yuv420p10le or semi-planar such as p010le, which
     * is every Dolby Vision profile's.
     *
     * @return the composition, or null when the frame carries no Dolby Vision metadata
     * @throws FFmpegException on a hardware frame, on a picture that is not 4:2:0, or when the
     *         output picture cannot be allocated
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun beginDolbyVisionComposition(): DolbyVisionComposition?

    /**
     * The Dolby Vision composition of this video frame in one call, on the calling thread:
     * [beginDolbyVisionComposition], every row, and the picture. The frame itself is untouched.
     *
     * @return a new HDR10 frame that the caller owns, or null when this frame carries no Dolby
     *         Vision metadata
     * @throws FFmpegException as [beginDolbyVisionComposition] and
     *         [DolbyVisionComposition.composeRows] do
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun composeDolbyVision(): Frame?

    /**
     * An owned snapshot of this frame. Use it to keep a callback-scoped frame past that call.
     * O(1): it takes new references to the same refcounted buffers, with no pixel copy.
     * The returned frame survives the source being recycled. Close it yourself.
     *
     * @return a new owned frame sharing this one's buffers
     * @throws FFmpegException if the frame cannot be referenced
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun copy(): Frame

    /**
     * The software download of a hardware frame: copies the pixels out of GPU memory into a new
     * ordinary frame and carries the presentation properties (pts, colour, rotation side data)
     * with them. It is the fallback made explicit: a renderer that cannot take the hardware
     * surface calls this once per frame and pays the copy knowingly, and can report that it did.
     *
     * The source frame is untouched and both frames are closed independently. A frame that is
     * not hardware ([FrameInfo.isHardware] false) is refused rather than copied, because reaching
     * the download on one means the caller's bookkeeping is wrong.
     *
     * @return a new owned software frame with the same timestamps and stream identity
     * @throws FFmpegException on a non-hardware source or when the transfer fails
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun downloadFromHardware(): Frame

    /**
     * Encode this (video) frame as a standalone compressed image: MJPEG (`.jpg`) by default,
     * or [CodecId.Png]. It leaves this frame untouched, timestamp included, so a frame can be
     * thumbnailed and still encoded into a video.
     *
     * The image shows what the frame shows, in the size and the orientation of the frame. A JPEG has
     * no field for a colour matrix or for HDR, so its samples are BT.601 in full range, and a PQ or
     * HLG frame is tone mapped to SDR. A PNG keeps transparency, and more than 8 bits as 16, which
     * makes the file of a 10-bit frame about twice as large; it states an HDR transfer in a `cICP`
     * chunk, which not every viewer reads. A Dolby Vision profile 5 frame is composed first.
     *
     * @throws FFmpegException on audio frames, frames without image data, or encode failure
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun encodeImage(codec: CodecId = CodecId.Mjpeg): ByteArray

    /**
     * Encode this (video) frame as a standalone image of the size, the quality and the orientation in
     * [options]: a thumbnail, for example. The picture keeps its shape, has square pixels, and is
     * never made larger to fill [ImageOptions.maxWidth] or [ImageOptions.maxHeight]. The colours and
     * the pixel format are those of the function without options, and this frame stays as it is.
     *
     * @throws FFmpegException on audio frames, frames without image data, or encode failure, and with
     *         [FFmpegError.InvalidArgument] on a negative size or a quality outside 1 to 100
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun encodeImage(codec: CodecId, options: ImageOptions): ByteArray

    override fun close()

    public companion object {
        /**
         * Build a video frame from raw pixel bytes. This is the entry point for generative
         * use: images-to-video, procedural frames, and pixels produced by other libraries.
         *
         * [bytes] must be tightly packed planes in [pixelFormat]'s layout. That is exactly what
         * [copyPlanesToByteArray] produces (yuv420p: Y then U then V, no padding; rgba:
         * interleaved). Size must be at least the format's buffer size for [width]x[height].
         *
         * The frame owns its buffers (close it or hand it to an encoder/filter, which closes
         * it for you). [ptsMicros] sets the timestamp on a 1/1_000_000 time-base;
         * [FrameInfo.NOPTS] leaves it unset (encoders then fall back to a frame counter).
         *
         * The frame declares no colour. Everything that converts it reads YUV pixels by the guess for
         * the size, [ColorInfo.guessFor], in limited range. Use the function that takes a [ColorInfo]
         * for pixels in another colour, such as those of a camera.
         *
         * @throws FFmpegException on unknown pixel format, allocation failure, or short or empty [bytes]
         * @throws IllegalArgumentException when [width] or [height] is not positive
         */
        @Throws(FFmpegException::class, IllegalArgumentException::class)
        public fun ofVideo(
            bytes: ByteArray,
            width: Int,
            height: Int,
            pixelFormat: PixelFormat,
            ptsMicros: Long = FrameInfo.NOPTS,
        ): Frame

        /**
         * Build a video frame from raw pixel bytes whose colour is known. [bytes] has the layout that
         * the function without a colour takes.
         *
         * Only what [color] declares goes into the frame, as the
         * [matrixSpecified][ColorInfo.matrixSpecified], [primariesSpecified][ColorInfo.primariesSpecified],
         * [transferSpecified][ColorInfo.transferSpecified] and [rangeSpecified][ColorInfo.rangeSpecified]
         * flags say, with the chroma location. So [FrameInfo.color] of a decoded frame fits as it is. A
         * [ColorInfo] built by hand must set the flag of each field that it states, for example for a
         * camera that gives BT.601 in full range:
         *
         * ```kotlin
         * ColorInfo(matrix = ColorMatrix.Smpte170m, matrixSpecified = true, fullRange = true, rangeSpecified = true)
         * ```
         *
         * @param sampleAspectRatio the shape of one pixel; 1:1 for square pixels
         * @param ptsMicros the timestamp on a 1/1_000_000 time-base, or [FrameInfo.NOPTS] for none
         * @throws FFmpegException on unknown pixel format, allocation failure, or short or empty [bytes]
         * @throws IllegalArgumentException when [width] or [height] is not positive
         */
        @Throws(FFmpegException::class, IllegalArgumentException::class)
        public fun ofVideo(
            bytes: ByteArray,
            width: Int,
            height: Int,
            pixelFormat: PixelFormat,
            color: ColorInfo,
            sampleAspectRatio: Rational = Rational(1, 1),
            ptsMicros: Long = FrameInfo.NOPTS,
        ): Frame

        /**
         * Build an audio frame from raw sample bytes. [bytes] layout: planar formats are
         * plane-after-plane (all of channel 0, then channel 1, …), packed formats are
         * interleaved. Both match what [copyPlanesToByteArray] produces. Channels beyond 8
         * are unsupported. Three or four channels name no speakers, and take those of the encoder or
         * graph that gets the frame. Any other number has FFmpeg's usual layout.
         *
         * @throws FFmpegException on unknown sample format, allocation failure, or short or empty [bytes]
         * @throws IllegalArgumentException when [sampleCount] or [sampleRate] is not positive, or
         *   [channels] is not in 1..8
         */
        @Throws(FFmpegException::class, IllegalArgumentException::class)
        public fun ofAudio(
            bytes: ByteArray,
            sampleCount: Int,
            sampleRate: Int,
            channels: Int,
            sampleFormat: SampleFormat,
            ptsMicros: Long = FrameInfo.NOPTS,
        ): Frame
    }
}

/** What [Frame.ofVideo] throws for an empty array, which no backend can hand to C (#482). */
internal fun emptyPicture(width: Int, height: Int, format: PixelFormat): FFmpegException =
    FFmpegException(FFmpegError.InvalidArgument(0, "bytes is empty; a ${width}x$height ${format.name} frame needs its packed planes"))

/** What [Frame.ofAudio] throws for an empty array. */
internal fun emptySound(sampleCount: Int, channels: Int, format: SampleFormat): FFmpegException =
    FFmpegException(FFmpegError.InvalidArgument(0, "bytes is empty; $sampleCount ${format.name} samples x $channels channels were promised"))

/**
 * [FrameInfo.pts] converted to microseconds on the stream's own timeline. Null when the frame
 * carries no timestamp.
 *
 * The conversion uses FFmpeg's overflow-safe rational rescale rather than multiplying a timestamp
 * by one million directly. The value still includes the container's start offset; a player that
 * presents a zero-based position subtracts [MediaSource.startTimeMicros] at its timeline boundary.
 */
public val Frame.ptsMicros: Long?
    get() = info.let {
        if (it.hasPts) rescaleQ(it.pts, it.timeBase, Rational.Microseconds) else null
    }

/**
 * [FrameInfo.duration] converted to microseconds. Null when the decoder supplied no duration.
 * A duration is an interval, so no container start offset applies to it.
 */
public val Frame.durationMicros: Long?
    get() = info.let {
        if (it.duration > 0L) rescaleQ(it.duration, it.timeBase, Rational.Microseconds) else null
    }

/** Platform-backed overflow-safe equivalent of FFmpeg's `av_rescale_q`. */
internal expect fun rescaleQ(value: Long, source: Rational, destination: Rational): Long

/** The refusal every backend gives [Frame.copyPlanesInto] for a destination shorter than the frame. */
internal fun destinationTooShort(destination: Int, needed: Int): FFmpegException = FFmpegException(
    FFmpegError.InvalidArgument(0, "The destination holds $destination bytes and this frame needs $needed; size it with planesByteCount()"),
)
