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
    val first = if (spec.inheritsAnything) {
        firstEncodedFrameInfo(input, stream, filter, request.startMicros, request.endMicros, device, request.threadCount, needsPicture = {
            (spec.width == null || spec.height == null) && declaredSize(stream, filter) == null
        }, place = { frame, start ->
            FilterTimeline.of(start + request.filterStartMicros, stream.timeBase)?.enter(frame) ?: frame
        }) { seekOrRewindMicros(it) }
    } else {
        null
    }
    val rate = spec.frameRate ?: frameRateOf(source, stream, isCut = isJoin || request.startMicros > 0L || request.endMicros != Long.MAX_VALUE, input)
    // The pictures are timed by the rate that the encoder has, or they drift against its ticks.
    val rated = spec.copy(frameRate = if (spec.codec == CodecId.Mpeg4) rate.within(MPEG4_RATE_PART) else rate)
    if (spec.width != null && spec.height != null) return VideoPlan(rated.inheriting(first, stream), filter)

    val (width, height) = first?.let { it.width to it.height } ?: declaredSize(stream, filter) ?: throw FFmpegException(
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
 * The rate FFmpeg takes for [stream], or else its average, or else 25, as for a stream of raw pictures.
 *
 * A cover picture has no rate, and FFmpeg's guess for it is the time base, 90000 (#588). It gets
 * [SLOWEST]. So does a cut or a join of a slide video, times the least whole number that keeps its own rate:
 * with one picture every 5 s, a cut of 2 s cannot begin and end where it should (#587).
 */
private fun frameRateOf(source: MediaSource, stream: StreamInfo, isCut: Boolean, input: InputEnd): Rational {
    if (stream.disposition.attachedPicture) return Rational(SLOWEST, 1)
    val guess = source.withStream(stream) { it.guessedFrameRate } ?: stream.frameRateOr25
    val rate = if (isClock(guess)) rateByPackets(input, stream) else guess
    if (!isCut || rate.num <= 0 || rate.num >= SLOWEST.toLong() * rate.den) return rate
    val times = (SLOWEST.toLong() * rate.den + rate.num - 1) / rate.num
    return if (rate.num * times > Int.MAX_VALUE) rate else Rational((rate.num * times).toInt(), rate.den)
}

/** Whether [rate] is that of the clock, which FFmpeg answers for a browser recording that states no rate. */
private fun isClock(rate: Rational): Boolean = rate.den > 0 && rate.num / rate.den >= 1_000

/** The rate that most of the first pictures of [stream] come at, or 30 when [input] cannot be read once more. */
@OptIn(KiteFFmpegLowLevelApi::class)
private fun rateByPackets(input: InputEnd, stream: StreamInfo): Rational {
    val usual = Rational(30, 1)
    if (!input.reopensSafely) return usual
    val times = input.open().use { source ->
        source.openPacketReader(listOf(source.streams.first { it.index == stream.index })).use { reader ->
            generateSequence { reader.read() }.take(300).mapNotNull { packet -> packet.use { it.ptsMicros } }.toList()
        }
    }
    val steps = times.sorted().zipWithNext { a, b -> b - a }.filter { it > 0 }.sorted()
    if (steps.isEmpty()) return usual
    // The clock counts whole milliseconds, so 30 pictures a second lie 33 and 34 apart.
    val middle = steps.subList(steps.size / 4, steps.size - steps.size / 4).average()
    return Rational((1e6 / middle).roundToInt().coerceIn(1, 1_000), 1)
}

/** The fewest pictures a second that a cut or a cover picture gets when the caller asked for no rate. */
private const val SLOWEST = 10

/**
 * The size that a picture of [stream] has behind [filter], for an input that cannot be opened twice
 * or gave no frame: a black picture of the declared size goes through the filter. Null when the
 * stream declares no size or the filter gives nothing back.
 */
internal fun declaredSize(stream: StreamInfo, filter: String?): Pair<Int, Int>? {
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
