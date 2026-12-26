package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.firstOrNull

/** [ColorInfo] as the five values an encoder takes: primaries, transfer, matrix, range, chroma location. */
internal fun ColorInfo.encoderValues(): IntArray = intArrayOf(
    primaries.avValue,
    transfer.avValue,
    matrix.avValue,
    // AVCOL_RANGE_MPEG is 1 and AVCOL_RANGE_JPEG is 2; 0 declares no range.
    when {
        fullRange -> 2
        rangeSpecified -> 1
        else -> 0
    },
    chromaLocation.avValue,
)

/** Decoded frames the peek reads at most, without a filter or an end to read to, before it settles for the stream's own declaration. */
private const val PEEK_FRAME_LIMIT = 250

/**
 * The first frame the encoder will receive: the first frame of [stream] at or after [startMicros],
 * decoded from a second open of [input] and run through [videoFilter] when there is one. Null when
 * nothing comes out, and null without an open for an input that cannot be opened twice, a descriptor
 * or a pipe, which then inherits from the stream's own declaration (#197). Without a filter the peek ends after
 * [PEEK_FRAME_LIMIT] decoded frames. A filter can let its first picture through much later, and nothing else says what
 * it gives, so the peek goes on to [endMicros] then, over pictures that the encode decodes too. An input without a duration
 * can be live, and its server drops the first open while nothing reads it, so the peek goes on there only when
 * [needsPicture] says that nothing else tells the size. A [threadCount] of 0 takes a few threads. [seek] moves the second open to the start of a cut,
 * and [place] gives a frame, which it closes, the time that the filter reads in a file whose clock starts at the given time.
 */
@OptIn(KiteFFmpegLowLevelApi::class)
internal suspend fun firstEncodedFrameInfo(
    input: InputEnd,
    stream: StreamInfo,
    videoFilter: String?,
    startMicros: Long,
    endMicros: Long = Long.MAX_VALUE,
    device: DeviceFrames? = null,
    threadCount: Int = 0,
    needsPicture: () -> Boolean = { true },
    place: (Frame, Long) -> Frame = { frame, _ -> frame },
    seek: MediaSource.(Long) -> Unit,
): FrameInfo? = if (!input.reopensSafely) null else input.open().use { source ->
    val video = source.streams.firstOrNull { it.index == stream.index } ?: return null
    // The filter of the encode reads a clock that goes on, also where that of the input starts again.
    source.mendClock(listOf(video))
    if (startMicros > 0) source.seek(startMicros)
    val trim = TrimWindow(startMicros, endMicros, source.startTimeMicros)
    var graph: FilterGraph? = null
    var found: FrameInfo? = null
    var decoded = 0
    val isLimited = videoFilter == null || source.durationMicros == null
    try {
        // Every frame the predicate sees is closed here or by the graph, including the last one.
        source.decodedFrames(video, if (threadCount == 0) FEW_THREADS else threadCount).firstOrNull { frame ->
            decoded += 1
            val info = frame.info
            when {
                isLimited && decoded == PEEK_FRAME_LIMIT + 1 && (videoFilter == null || !needsPicture()) -> frame.close().let { true }
                // Without a picture before it, the whole cut shows one from before its start, which is like this one.
                videoFilter != null && graph != null && !stream.disposition.attachedPicture && trim.isPastEnd(frame) -> frame.close().let { true }
                !stream.disposition.attachedPicture && trim.startsBeforeStart(frame) -> frame.close().let { false }
                videoFilter == null -> {
                    found = info
                    frame.close()
                    true
                }
                // The filter of a device transcode reads hardware frames, so the peek uploads (#273).
                device != null -> {
                    val uploaded = try {
                        device.upload(frame)
                    } finally {
                        frame.close()
                    }.let { place(it, source.startTimeMicros) }
                    val filter = graph ?: try {
                        device.graph(videoFilter, uploaded, video.timeBase, video.frameRateOr25)
                    } catch (failure: Throwable) {
                        uploaded.close()
                        throw failure
                    }.also { graph = it }
                    filter.feedInput(0, uploaded) { out -> if (found == null) found = out.info }
                    found != null
                }
                else -> {
                    val filter = graph ?: try {
                        FilterGraph.buildVideo(
                            description = videoFilter,
                            width = info.width,
                            height = info.height,
                            pixelFormat = info.pixelFormat,
                            timeBase = video.timeBase,
                            frameRate = video.frameRateOr25,
                            sampleAspectRatio = info.sampleAspectRatio,
                            // As the transcode's own graph is built, so the peek sees its colour (#214).
                            color = GraphColor.of(info.color),
                        )
                    } catch (failure: Throwable) {
                        frame.close()
                        throw failure
                    }.also { graph = it }
                    filter.feedInput(0, place(frame, source.startTimeMicros)) { out -> if (found == null) found = out.info }
                    found != null
                }
            }
        }
        if (found == null) graph?.flushInput(0) { out -> if (found == null) found = out.info }
    } finally {
        graph?.close()
    }
    found
}

/**
 * This spec with the colour, pixel shape and HDR metadata it leaves null copied from [first], the
 * first frame the encoder receives, or from [stream] when there is no such frame. The size is set by
 * then. Only what the source declares is copied: a guessed colour field stays unset, and so does a
 * square pixel. A field a raw option already sets is left alone, because the option guard would refuse both. The
 * colour of an RGB picture is changed to what its samples become in a YUV encoder: see [asEncoded]. A JPEG
 * has no field for its matrix, and every reader takes BT.601, so its pictures get that one.
 */
internal fun VideoEncoderSpec.inheriting(first: FrameInfo?, stream: StreamInfo): VideoEncoderSpec {
    val video = stream.video
    val sourceColor = (first?.color ?: video?.color)?.withoutGuesses()
        ?.let { withDolbyVisionBaseLayer(it, video?.dolbyVision) }
        ?.takeUnless { it.isUnspecified }
        ?.let { asEncoded(it, first?.pixelFormat ?: video?.pixelFormat ?: PixelFormat.None) }
        .let { if (codec == CodecId.Mjpeg) (it ?: ColorInfo()).copy(matrix = ColorMatrix.Bt470bg, matrixSpecified = true) else it }
    val sourceShape = (first?.sampleAspectRatio ?: video?.sampleAspectRatio)?.takeUnless { it == Rational(1, 1) }
    // A frame is the authority once there is one: a filter that drops the HDR metadata, such as
    // a tone mapper, must not have it put back from the container.
    val sourceHdr = if (first != null) first.hdr else video?.hdr
    return copy(
        color = color ?: sourceColor.takeUnless { options.keys.any { it in COLOR_OPTION_KEYS } },
        sampleAspectRatio = sampleAspectRatio ?: sourceShape.takeUnless { options.keys.any { it in SAR_OPTION_KEYS } },
        hdr = hdr ?: sourceHdr,
    )
}

/**
 * [color] of a picture in [format] as the samples have it once this encoder has them. A YUV encoder
 * gets RGB converted to limited range, with the matrix the size of the picture suggests, or BT.2020 for
 * PQ and HLG. ITU-T H.264, E.2.1, allows the RGB matrix over 4:4:4 samples only, and libvpx refuses
 * to open with it (#389).
 */
private fun VideoEncoderSpec.asEncoded(color: ColorInfo, format: PixelFormat): ColorInfo {
    if (pixelFormat.isRgb || (color.matrix != ColorMatrix.Rgb && !format.isRgb)) return color
    return color.copy(
        matrix = if (color.isHdr) ColorMatrix.Bt2020Ncl else ColorInfo.guessFor(checkNotNull(width), checkNotNull(height)).matrix,
        fullRange = false,
        rangeSpecified = true,
        matrixSpecified = true,
    )
}

/** Red, green and blue samples or a palette of them, by FFmpeg's name for the format. */
internal val PixelFormat.isRgb: Boolean
    get() = RGB_FORMAT_NAMES.any { it in name }

private val RGB_FORMAT_NAMES = listOf("rgb", "bgr", "gbr", "pal8")

/** True when [inheriting] has a field to fill, so the peek is worth a second open. */
internal val VideoEncoderSpec.inheritsAnything: Boolean
    get() = width == null || height == null ||
        (color == null && options.keys.none { it in COLOR_OPTION_KEYS }) ||
        (sampleAspectRatio == null && options.keys.none { it in SAR_OPTION_KEYS }) ||
        hdr == null

/** Refuses a [AudioEncoderSpec.channelLayoutMask] that is not a layout of [AudioEncoderSpec.channels] channels. */
internal fun requireLayoutMatchesChannels(spec: AudioEncoderSpec) {
    val mask = spec.channelLayoutMask ?: return
    if (mask > 0 && mask.countOneBits() == spec.channels) return
    throw FFmpegException(
        FFmpegError.InvalidArgument(
            0,
            "AudioEncoderSpec.channelLayoutMask 0x${mask.toString(16)} names ${mask.countOneBits()} " +
                "channels, but channels is ${spec.channels}.",
        ),
    )
}
