package io.github.yuroyami.kiteffmpeg

import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.math.roundToInt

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
    /** Whether other clips follow, whose rate the first one sets. */
    isJoin: Boolean = false,
): VideoPlan {
    val spec = checkNotNull(request.spec)
    val filter = orientedFilter(request.videoFilter, request.orientation, stream)
    // The filter of a device takes no picture from the memory of the program.
    val declared by lazy {
        if (device == null || filter == null) declaredPicture(stream, filter, source.withStream(stream) { it.pixelShape }) else null
    }
    // Nobody reads the pictures of a live input that come while a second open reads. FFmpeg read all from the first ones but the
    // HDR metadata.
    val isRead = input.isLive(source) && stream.video?.color?.isHdr != true
    val first = if (!spec.inheritsAnything) null else (if (isRead) declared else null) ?: input.readAgain(source) {
        firstEncodedFrameInfo(input, stream, filter, request.startMicros, request.endMicros, device, request.threadCount, needsPicture = {
            (spec.width == null || spec.height == null) && declared == null
        }, place = { frame, start ->
            FilterTimeline.of(start + request.filterStartMicros, stream.timeBase)?.enter(frame) ?: frame
        }) { seekOrRewindMicros(it) }
    } ?: declared
    val rate = spec.frameRate ?: frameRateOf(source, stream, isCut = isJoin || request.startMicros > 0L || request.endMicros != Long.MAX_VALUE, input)
    // The pictures are timed by the rate that the encoder has, or they drift against its ticks.
    val rated = spec.copy(frameRate = if (spec.codec == CodecId.Mpeg4) rate.within(MPEG4_RATE_PART) else rate)
    if (spec.width != null && spec.height != null) return VideoPlan(rated.inheriting(first, stream), filter)

    val (width, height) = first?.let { it.width to it.height } ?: throw FFmpegException(
        FFmpegError.InvalidArgument(
            0,
            if (filter != null && input.reopensSafely) {
                "The video filter \"$filter\" lets no picture of the input through, so there is nothing to encode."
            } else {
                "The size of the picture is not known, because no frame of the input came out. Set VideoEncoderSpec.width and height."
            },
        ),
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
 * This plan for an output that cannot tell a player to turn the pictures of [stream]: they are turned at the end of the filter. All
 * before that is planned for the stored picture, so what the caller set means the same in every output (#270).
 */
internal fun VideoPlan.turnedUpright(stream: StreamInfo): VideoPlan {
    val turn = turnOf(stream) ?: return this
    if (stream.rotationDegrees.mod(180) != 90) return VideoPlan(spec, turnedBehind(filter, turn))
    val shape = spec.sampleAspectRatio?.let { if (it.num == 0) it else it.inverse }
    return VideoPlan(spec.copy(width = spec.height, height = spec.width, sampleAspectRatio = shape), turnedBehind(filter, turn))
}

/** [filter] with [turn] after it. FFmpeg turns no picture with a palette, so one that gets its own is turned before that. */
internal fun turnedBehind(filter: String?, turn: String): String {
    val pictures = filter?.let(PALETTE_USE::find)?.groups?.get(1) ?: return chained(filter?.ifBlank { null }, turn)
    // In front of the chain with the palette. An output without a name is read from the last chain alone.
    val chain = (pictures.range.first downTo 0).firstOrNull { filter[it] == ';' && !isEscaped(filter, it) }?.plus(1) ?: 0
    return filter.replaceRange(pictures.range, "[upright]").replaceRange(chain, chain, "${pictures.value}$turn[upright];")
}

/** The label of the pictures that `paletteuse` reads. The label of the palette can follow it. A bracket behind a backslash is text. */
private val PALETTE_USE = Regex("""(\[[^\[\]\\]+])\s*(?:\[[^\[\]\\]+]\s*)?paletteuse\b""")

/**
 * The rate FFmpeg takes for [stream], or else its average, or else 25, as for a stream of raw pictures.
 *
 * A cover picture has no rate, and FFmpeg's guess for it is the time base, 90000 (#588). It gets
 * [SLOWEST]. So does a cut or a join of a slide video, times the least whole number that keeps its own rate:
 * with one picture every 5 s, a cut of 2 s cannot begin and end where it should (#587).
 */
private fun frameRateOf(source: MediaSource, stream: StreamInfo, isCut: Boolean, input: InputEnd): Rational {
    if (stream.disposition.attachedPicture) return Rational(SLOWEST, 1)
    val guess = source.withStream(stream) { it.guessedFrameRate } ?: stream.frameRateOr25
    val rate = when {
        !isClock(guess) -> guess
        input.isLive(source) -> USUAL_RATE
        else -> input.readAgain(source) { rateByPackets(input, stream) } ?: USUAL_RATE
    }
    if (!isCut || rate.num <= 0 || rate.num >= SLOWEST.toLong() * rate.den) return rate
    val times = (SLOWEST.toLong() * rate.den + rate.num - 1) / rate.num
    return if (rate.num * times > Int.MAX_VALUE) rate else Rational((rate.num * times).toInt(), rate.den)
}

/** Whether [rate] is that of the clock, which FFmpeg answers for a browser recording that states no rate. */
private fun isClock(rate: Rational): Boolean = rate.den > 0 && rate.num / rate.den >= 1_000

/**
 * Whether [source] comes from a camera or a sender that goes on while nobody reads. Many of them take one reader only, and refuse a
 * second one or let it wait. The recording of a browser has no length either, but it has a size.
 */
private fun InputEnd.isLive(source: MediaSource): Boolean = when (path?.substringBefore("://", "")?.lowercase()) {
    null, "" -> false
    "rtsp", "rtp", "rtmp", "udp", "tcp" -> true
    else -> source.durationMicros == null && (source.formatName == "hls" || !source.isSeekable && source.sizeInBytes() == null)
} || source.formatName == "sdp"

/** Whether this input, open as [source], is a descriptor or a pipe, also a named one. A second open takes a part of what comes, or waits for ever. */
internal fun InputEnd.readsOnce(source: MediaSource): Boolean = !reopensSafely || path != null && source.sizeInBytes() == 0L

/**
 * What [read] gets from one more open of this input beside [source], the first one. Null for one that [readsOnce], and for a live
 * input whose sender takes no second reader.
 */
private inline fun <T> InputEnd.readAgain(source: MediaSource, read: () -> T): T? {
    if (readsOnce(source)) return null
    return try {
        read()
    } catch (failure: FFmpegException) {
        if (!isLive(source) || interrupt.isInterrupted) throw failure
        null
    }
}

/** The rate that most of the first pictures of [stream] come at, or [USUAL_RATE] when they do not tell. */
@OptIn(KiteFFmpegLowLevelApi::class)
private fun rateByPackets(input: InputEnd, stream: StreamInfo): Rational {
    val times = input.open().use { source ->
        source.openPacketReader(listOf(source.streams.first { it.index == stream.index })).use { reader ->
            generateSequence { reader.read() }.take(300).mapNotNull { packet -> packet.use { it.ptsMicros } }.toList()
        }
    }
    val steps = times.sorted().zipWithNext { a, b -> b - a }.filter { it > 0 }.sorted()
    if (steps.isEmpty()) return USUAL_RATE
    // The clock counts whole milliseconds, so 30 pictures a second lie 33 and 34 apart.
    val middle = steps.subList(steps.size / 4, steps.size - steps.size / 4).average()
    return Rational((1e6 / middle).roundToInt().coerceIn(1, 1_000), 1)
}

private val USUAL_RATE = Rational(30, 1)

/** The fewest pictures a second that a cut or a cover picture gets when the caller asked for no rate. */
private const val SLOWEST = 10

/**
 * The first picture of [stream] behind [filter] as the stream declares it, for an input that is read once or gave no frame: a black
 * picture with pixels of this [shape] goes through the filter. A filter that scales gives no shape to a picture that states none, null
 * here. Null when the stream declares no size or the filter gives nothing back.
 */
internal fun declaredPicture(stream: StreamInfo, filter: String?, shape: Rational? = stream.video?.sampleAspectRatio): FrameInfo? {
    val video = stream.video?.takeIf { it.width > 0 && it.height > 0 } ?: return null
    // Every VP8 picture has this colour, and the container does not repeat it.
    val color = if (stream.codec != CodecId.Vp8 || video.color.matrixSpecified) video.color
    else video.color.copy(matrix = ColorMatrix.Bt470bg, matrixSpecified = true, rangeSpecified = true)
    fun picture(width: Int, height: Int, format: PixelFormat, color: ColorInfo, shape: Rational) = FrameInfo(
        stream.index, MediaType.Video, 0L, stream.timeBase, width, height, format, color = color, sampleAspectRatio = shape, hdr = video.hdr,
    )
    if (filter == null) return picture(video.width, video.height, video.pixelFormat, color, video.sampleAspectRatio)
    var first: FrameInfo? = null
    fun note(out: Frame) {
        if (first == null) first = out.info
    }
    FilterGraph.buildVideo(
        description = filter,
        width = video.width,
        height = video.height,
        pixelFormat = PixelFormat.Yuv420p,
        timeBase = stream.timeBase,
        frameRate = stream.frameRateOr25,
        sampleAspectRatio = video.sampleAspectRatio,
        color = GraphColor.of(color),
    ).use { graph ->
        val chroma = ((video.width + 1) / 2) * ((video.height + 1) / 2)
        val black = ByteArray(video.width * video.height + 2 * chroma)
        graph.feedInput(0, Frame.ofVideo(black, video.width, video.height, PixelFormat.Yuv420p, color, shape ?: Rational(0, 1), ptsMicros = 0L), ::note)
        if (first == null) graph.flushInput(0, ::note)
    }
    // The picture is YUV, so it does not tell what the filter does to the colour of RGB.
    val isRgb = video.pixelFormat.isRgb
    return first?.let {
        picture(it.width, it.height, if (isRgb) video.pixelFormat else it.pixelFormat, if (isRgb) color else it.color, it.sampleAspectRatio)
    }
}

/** MPEG-4 has 16 bits for each part of its time base. */
private const val MPEG4_RATE_PART = 65_535

/** This rate, or the nearest one with no part above [most]. */
internal fun Rational.within(most: Int): Rational {
    if (num <= most && den <= most || num <= 0) return this
    var nearest = this
    var least = Double.MAX_VALUE
    for (under in 1..most) {
        val over = (asDouble * under).roundToLong()
        if (over > most) break
        val error = abs(over.toDouble() / under - asDouble)
        if (over == 0L || error >= least) continue
        nearest = Rational(over.toInt(), under)
        least = error
    }
    return nearest
}
