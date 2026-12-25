package io.github.yuroyami.kiteffmpeg

/** What a transcode does with the picture, once nothing is left open: the [spec] of the encoder, and the [filter] in front of it. */
internal class VideoPlan(val spec: VideoEncoderSpec, val filter: String?)

/**
 * The plan of [request] for [stream]. The fields that the spec leaves null follow the source: the size,
 * the colour, the pixel shape and the HDR metadata come from the first picture that leaves the filter,
 * and the rate from the stream (#454). A picture larger than [VideoEncoderSpec.maxSize] gets a scaler
 * behind the filter, and [Orientation.Upright] puts the turn of the stream in front of it (#391).
 * With [device] the pictures are in its memory, and so is that scaler.
 */
internal suspend fun videoPlan(
    input: InputEnd,
    source: MediaSource,
    stream: StreamInfo,
    request: TranscodeRequest,
    device: DeviceFrames?,
): VideoPlan {
    val spec = checkNotNull(request.spec)
    val filter = orientedFilter(request.videoFilter, request.orientation, stream)
    val first = if (spec.inheritsAnything) {
        firstEncodedFrameInfo(input, stream, filter, request.startMicros, device, request.threadCount) { seekOrRewindMicros(it) }
    } else {
        null
    }
    val rated = spec.copy(frameRate = spec.frameRate ?: frameRateOf(source, stream, isCut = request.startMicros > 0L || request.endMicros != Long.MAX_VALUE))
    if (spec.width != null && spec.height != null) return VideoPlan(rated.inheriting(first, stream), filter)

    val (width, height) = first?.let { it.width to it.height } ?: declaredSize(stream, filter) ?: throw FFmpegException(
        FFmpegError.InvalidArgument(0, "The size of the picture is not known, because no frame of the input came out. Set VideoEncoderSpec.width and height."),
    )
    val limit = spec.maxSize
    val fitted = limit?.let { fitInside(width, height, it) }
    val scaled = fitted != null && (fitted.width != width || fitted.height != height)
    val complete = rated.copy(width = spec.width ?: fitted?.width ?: width, height = spec.height ?: fitted?.height ?: height, maxSize = null)
        .inheriting(first, stream)
    if (!scaled) return VideoPlan(complete, filter)
    val scaler = if (device == null) "scale=${fitted.width}:${fitted.height}" else "scale_vt=w=${fitted.width}:h=${fitted.height}"
    return VideoPlan(complete, chained(filter, scaler))
}

/**
 * The rate FFmpeg takes for [stream], or else its average, or else 25, as for a stream of raw pictures.
 *
 * A cover picture has no rate, and FFmpeg's guess for it is the time base, 90000 (#588). It gets
 * [SLOWEST]. So does a cut of a slide video, times the least whole number that keeps its own rate:
 * with one picture every 5 s, a cut of 2 s cannot begin and end where it should (#587).
 */
private fun frameRateOf(source: MediaSource, stream: StreamInfo, isCut: Boolean): Rational {
    if (stream.disposition.attachedPicture) return Rational(SLOWEST, 1)
    val rate = source.withStream(stream) { it.guessedFrameRate } ?: stream.frameRateOr25
    if (!isCut || rate.num <= 0 || rate.num >= SLOWEST.toLong() * rate.den) return rate
    val times = (SLOWEST.toLong() * rate.den + rate.num - 1) / rate.num
    return if (rate.num * times > Int.MAX_VALUE) rate else Rational((rate.num * times).toInt(), rate.den)
}

/** The fewest pictures a second that a cut or a cover picture gets when the caller asked for no rate. */
private const val SLOWEST = 10

/**
 * The size that a picture of [stream] has behind [filter], for an input that cannot be opened twice
 * or gave no frame: a black picture of the declared size goes through the filter. Null when the
 * stream declares no size or the filter gives nothing back.
 */
private fun declaredSize(stream: StreamInfo, filter: String?): Pair<Int, Int>? {
    val video = stream.video?.takeIf { it.width > 0 && it.height > 0 } ?: return null
    if (filter == null) return video.width to video.height
    var size: Pair<Int, Int>? = null
    fun note(out: Frame) {
        if (size == null) size = out.info.width to out.info.height
    }
    FilterGraph.buildVideo(
        description = filter,
        width = video.width,
        height = video.height,
        pixelFormat = PixelFormat.Yuv420p,
        timeBase = stream.timeBase,
        frameRate = stream.frameRateOr25,
        sampleAspectRatio = video.sampleAspectRatio,
    ).use { graph ->
        val chroma = ((video.width + 1) / 2) * ((video.height + 1) / 2)
        val black = ByteArray(video.width * video.height + 2 * chroma)
        graph.feedInput(0, Frame.ofVideo(black, video.width, video.height, PixelFormat.Yuv420p, ptsMicros = 0L), ::note)
        if (size == null) graph.flushInput(0, ::note)
    }
    return size
}
