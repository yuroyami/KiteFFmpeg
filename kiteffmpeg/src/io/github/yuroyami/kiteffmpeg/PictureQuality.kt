package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * How much picture quality an encode lost. [measure] compares it with the original (#547).
 *
 * SSIM says how alike the shapes of two pictures are, and 1.0 is the same picture. PSNR says in decibels how far their
 * pixels lie apart, and more is better. Both cover the brightness and the colour together, as the value `All` of FFmpeg's
 * `ssim` filter and the value `average` of its `psnr` filter do. They rank encodes of one film. Two films with the same
 * value do not look equally good.
 *
 * @property averageSsim the mean of the SSIM of all pictures, up to 1.0
 * @property lowestSsim the SSIM of the worst picture
 * @property averagePsnr the PSNR of the mean error of all pictures, in decibels. It is [Double.POSITIVE_INFINITY] when
 *   every picture is the same as in the original
 * @property lowestPsnr the PSNR of the worst picture, in decibels
 * @property pictures the values of each picture of the encode, in the order that they show
 * @property originalSize the size of the pictures of the original, which is the size that was compared
 * @property encodedSize the size of the pictures of the encode, before they were scaled to [originalSize]
 */
public class PictureQuality internal constructor(
    public val averageSsim: Double,
    public val lowestSsim: Double,
    public val averagePsnr: Double,
    public val lowestPsnr: Double,
    public val pictures: List<PictureScore>,
    public val originalSize: VideoSize,
    public val encodedSize: VideoSize,
) {
    /**
     * Whether the pictures of the encode had another size than the original and were scaled to it before the comparison.
     * The values then count what the smaller picture lost too.
     */
    public val isScaled: Boolean get() = originalSize != encodedSize

    override fun equals(other: Any?): Boolean = this === other || other is PictureQuality &&
        averageSsim.equals(other.averageSsim) && lowestSsim.equals(other.lowestSsim) && averagePsnr.equals(other.averagePsnr) &&
        lowestPsnr.equals(other.lowestPsnr) && pictures == other.pictures && originalSize == other.originalSize && encodedSize == other.encodedSize

    override fun hashCode(): Int {
        var result = averageSsim.hashCode()
        result = 31 * result + lowestSsim.hashCode()
        result = 31 * result + averagePsnr.hashCode()
        result = 31 * result + lowestPsnr.hashCode()
        result = 31 * result + pictures.hashCode()
        result = 31 * result + originalSize.hashCode()
        return 31 * result + encodedSize.hashCode()
    }

    override fun toString(): String = "PictureQuality(averageSsim=$averageSsim, lowestSsim=$lowestSsim, averagePsnr=$averagePsnr, " +
        "lowestPsnr=$lowestPsnr, pictures=${pictures.size}, originalSize=$originalSize, encodedSize=$encodedSize)"

    /** Measures encodes. */
    public companion object {
        /**
         * Compares each picture of [encoded] with the picture of [original] at the same time.
         *
         * ```kotlin
         * val quality = PictureQuality.measure(MediaInput.path("film.mov"), MediaInput.path("film.mp4"))
         * println("SSIM ${quality.averageSsim}, worst ${quality.lowestSsim}, PSNR ${quality.averagePsnr} dB")
         * ```
         *
         * - Times count from the first picture of each file. A picture is compared with the one that the original shows half a
         *   frame later, as an encoder at another frame rate picks them. So an encode with another frame rate can be compared
         *   too, but one that was cut out of the middle cannot: cut the original first.
         * - Pictures of another size are scaled to the size of the original, and [isScaled] says so. When one file turns its
         *   pictures upright with a note and the other one does not, both are turned upright.
         * - A picture with fewer than 16 pixels on a side is compared with each pixel as a square of them, because SSIM looks at
         *   squares of 8.
         * - Pictures of another pixel format, range or matrix are converted to those of the original. A file that does not state its range or its matrix is taken to
         *   have those of the other one.
         * - It decodes both files from the start to the end, on the CPU.
         *
         * @param dispatcher where the work runs. Null runs it on `Dispatchers.IO`
         * @throws FFmpegException when a file cannot be read, with [FFmpegError.StreamNotFound] when one has no video, with
         *   [FFmpegError.InvalidData] when one has no picture that decodes, and with [FFmpegError.FilterNotFound] in a build
         *   without the filters `ssim` and `psnr`, such as the web modules
         */
        @Throws(FFmpegException::class, CancellationException::class)
        public suspend fun measure(original: MediaInput, encoded: MediaInput, dispatcher: CoroutineDispatcher? = null): PictureQuality {
            for (name in listOf("ssim", "psnr")) if (!FFmpeg.hasFilter(name)) {
                throw FFmpegException(FFmpegError.FilterNotFound(FFmpegError.AVERROR_FILTER_NOT_FOUND, "This build has no filter '$name', which compares two pictures"))
            }
            val interrupt = OpenInterrupt()
            var result: PictureQuality? = null
            runTranscode<Nothing>(dispatcher ?: blockingDispatcher, onProgress = null, interrupt = interrupt) {
                original.end(interrupt).open().use { first ->
                    encoded.end(interrupt).open().use { second -> result = compare(first, second) }
                }
            }
            return checkNotNull(result)
        }
    }
}

/**
 * What [PictureQuality.measure] found for one picture of the encode.
 *
 * @property positionMicros when the picture shows, counted from the start of the encoded file, as
 *   [MediaSource.extractFrame] takes it
 * @property ssim how alike the two pictures are, up to 1.0 for the same picture
 * @property psnr how far the two pictures lie apart, in decibels. The same picture gives [Double.POSITIVE_INFINITY]
 */
public class PictureScore internal constructor(public val positionMicros: Long, public val ssim: Double, public val psnr: Double) {
    override fun equals(other: Any?): Boolean = this === other || other is PictureScore &&
        positionMicros == other.positionMicros && ssim.equals(other.ssim) && psnr.equals(other.psnr)

    override fun hashCode(): Int = 31 * (31 * positionMicros.hashCode() + ssim.hashCode()) + psnr.hashCode()

    override fun toString(): String = "PictureScore(positionMicros=$positionMicros, ssim=$ssim, psnr=$psnr)"
}

@OptIn(KiteFFmpegLowLevelApi::class)
private suspend fun compare(original: MediaSource, encoded: MediaSource): PictureQuality {
    // Phones turn a picture with a note, and an encode can have turned the pixels instead.
    val first = original.video("original")
    val second = encoded.video("encoded")
    val areTurned = first.rotationDegrees.mod(360) != second.rotationDegrees.mod(360) || first.mirrored != second.mirrored
    fun turn(stream: StreamInfo): String? = if (areTurned) orientedFilter(null, Orientation.Upright, stream) else null
    return Pictures(original, first).use { references ->
        Pictures(encoded, second).use { pictures ->
            Comparison(turn(first), turn(second)).use { comparison ->
                var reference = references.next() ?: throw noPicture("original")
                var following: Pictures.Timed? = null
                var picture: Pictures.Timed? = null
                var upcoming: Pictures.Timed? = null
                try {
                    following = references.next()
                    val start = reference.micros
                    picture = pictures.next() ?: throw noPicture("encoded")
                    val encodedStart = picture.micros
                    val middle = MiddleOfStep(first, second)
                    var gap = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val current = picture ?: break
                        upcoming = pictures.next()
                        // The last picture stays as long as the one before it.
                        upcoming?.let { gap = maxOf(0L, it.micros - current.micros) }
                        val time = middle.of(current.micros - encodedStart, gap)
                        while (true) {
                            val next = following ?: break
                            if (next.micros - start > time) break
                            reference.frame.close()
                            reference = next
                            following = null
                            following = references.next()
                        }
                        picture = null
                        comparison.add(reference.frame, current.frame, current.micros)
                        picture = upcoming
                        upcoming = null
                    }
                } finally {
                    reference.frame.close()
                    following?.frame?.close()
                    picture?.frame?.close()
                    upcoming?.frame?.close()
                }
                comparison.finish()
            }
        }
    }
}

/**
 * Finds the last time at which a picture of [original] can start to be the one that a picture of [encoded] shows.
 *
 * An encoder at another rate gives each step the picture that is on the screen in the middle of it, and the one before when the
 * next starts right there, as it does at half the rate. So the middle has to be exact. A file rounds its times, Matroska to
 * milliseconds, but a step of a constant rate has a number, and that gives the time back. The times of the original stay as they
 * are, because the encoder had no others.
 */
private class MiddleOfStep(original: StreamInfo, encoded: StreamInfo) {
    private val rate = encoded.video?.frameRate?.takeIf { it.num > 0 && it.den > 0 }
    private val encodedTick = encoded.timeBase.tickMicros()

    /** For pictures that no constant rate places: the encode rounded two times, and the original one. */
    private val tolerance = encodedTick + original.timeBase.tickMicros() / 2

    /** [micros] and [gap] are the start and the length of the picture, counted from the first one. */
    fun of(micros: Long, gap: Long): Long {
        if (rate != null) {
            val step = 1_000_000.0 * rate.den / rate.num
            val number = (micros / step).roundToLong()
            val isLongAsAStep = abs(gap - step) <= encodedTick + ROUNDING_MICROS
            if (isLongAsAStep && abs(micros - number * step) <= encodedTick + ROUNDING_MICROS) return ((number + 0.5) * step).toLong() - ROUNDING_MICROS
        }
        return micros + gap / 2 - minOf(tolerance + ROUNDING_MICROS, gap / 4)
    }

    private fun Rational.tickMicros(): Long = if (num > 0 && den > 0) 1_000_000L * num / den else 0L

    private companion object {
        /** Two times that were rounded to microseconds. */
        const val ROUNDING_MICROS = 2L
    }
}

/** The smallest side of a picture that both filters find a value for, in 4:2:0 too. */
private const val SMALLEST_SIDE = 16

private fun MediaSource.video(name: String): StreamInfo = primaryVideo
    ?: throw FFmpegException(FFmpegError.StreamNotFound(FFmpegError.AVERROR_STREAM_NOT_FOUND, "The $name file has no video, so there is no picture to compare"))

private fun noPicture(name: String): FFmpegException =
    FFmpegException(FFmpegError.InvalidData(0, "No picture of the $name file decodes, so there is nothing to compare"))

/** The decoded pictures of [stream], one at a time and with a time each. */
@OptIn(KiteFFmpegLowLevelApi::class)
private class Pictures(private val source: MediaSource, private val stream: StreamInfo) : AutoCloseable {
    class Timed(val frame: Frame, val micros: Long)

    private val reader = source.openPacketReader(listOf(stream))
    private val decoder = try {
        source.openDecoder(stream)
    } catch (failure: Throwable) {
        reader.close()
        throw failure
    }

    /** A packet that the decoder had no room for. */
    private var waiting: Packet? = null
    private var isFlushed = false
    private var last: Long? = null

    /** The next picture, which the caller closes, or null at the end. */
    fun next(): Timed? {
        while (true) {
            decoder.receive()?.let { return timed(it) }
            if (isFlushed) return null
            val packet = waiting ?: reader.read()
            waiting = null
            if (!decoder.send(packet)) waiting = packet else if (packet == null) isFlushed = true else packet.close()
        }
    }

    private fun timed(frame: Frame): Timed {
        val step = stream.frameRateOr25.let { 1_000_000L * it.den / it.num }
        val micros = source.positionMicros(frame) ?: last?.plus(step) ?: 0L
        last = micros
        return Timed(frame, micros)
    }

    override fun close() {
        waiting?.close()
        try {
            decoder.close()
        } finally {
            reader.close()
        }
    }
}

/** Two pictures at a time through FFmpeg's `ssim` and `psnr`, which write what they find on the picture. */
private class Comparison(private val turnOriginal: String?, private val turnEncoded: String?) : AutoCloseable {
    private var graph: FilterGraph? = null
    private var shapes: Pair<VideoShape, VideoShape>? = null
    private var originalSize: VideoSize? = null
    private var encodedSize: VideoSize? = null
    private val scores = mutableListOf<PictureScore>()

    /** The times of the pictures that the graph holds. */
    private val times = ArrayDeque<Long>()

    /** Compares the two. It closes [encoded], and [original] stays the caller's, because the next picture can need it again. */
    fun add(original: Frame, encoded: Frame, micros: Long) {
        val target = try {
            graphFor(original.info, encoded.info)
        } catch (failure: Throwable) {
            encoded.close()
            throw failure
        }
        times += micros
        target.feedInput(0, encoded, ::take)
        target.feedInput(1, original.copy(), ::take)
    }

    private fun graphFor(original: FrameInfo, encoded: FrameInfo): FilterGraph {
        val current = shapes
        graph?.let { if (current != null && current.first.fits(original) && current.second.fits(encoded)) return it }
        endGraph()
        val size = shownSize(original, turnOriginal)
        if (originalSize == null) {
            originalSize = size
            encodedSize = shownSize(encoded, turnEncoded)
        }
        val shape = VideoShape.of(original) to VideoShape.of(encoded)
        // Each pair gets a number as its time, so the graph never puts pictures of two pairs together.
        val left = listOfNotNull("setpts=N", colourOf(shape.second.color, shape.first.color), turnEncoded, likeOriginal(size, original.pixelFormat, shape.first.color))
        val right = listOfNotNull("setpts=N", colourOf(shape.first.color, shape.second.color), turnOriginal)
        // A very small picture is compared with each pixel as a square of them.
        val times = (SMALLEST_SIDE + minOf(size.width, size.height) - 1) / minOf(size.width, size.height)
        val larger = if (times > 1) ",scale=${size.width * times}:${size.height * times}:flags=neighbor" else ""
        val description = "[in0]${left.joinToString(",")}$larger[e];[in1]${right.joinToString(",")}$larger,split[a][b];[e][a]ssim[s];[s][b]psnr[out]"
        return FilterGraph.buildVideoMulti(description, listOf(input(encoded), input(original))).also {
            graph = it
            shapes = shape
        }
    }

    private fun input(info: FrameInfo) =
        VideoInput(info.width, info.height, info.pixelFormat, Rational.Microseconds, Rational(25, 1), info.sampleAspectRatio, info.color)

    /** Gives the encode the size, the pixel format, the range and the matrix of the original, as far as it states them. */
    private fun likeOriginal(size: VideoSize, format: PixelFormat, color: GraphColor): String = listOfNotNull(
        "scale=${size.width}:${size.height}",
        "out_range=${color.range}".takeIf { color.range != GraphColor.Unknown.range },
        "out_color_matrix=${color.matrix}".takeIf { color.matrix != GraphColor.Unknown.matrix && color.matrix != ColorMatrix.Rgb.avValue },
    ).joinToString(":") + ",format=${format.name}"

    /** The size that [turn] leaves. */
    private fun shownSize(info: FrameInfo, turn: String?): VideoSize =
        if (turn != null && "transpose" in turn) VideoSize(info.height, info.width) else VideoSize(info.width, info.height)

    /** Declares what [own] does not state and [other] does, so that nothing is converted for a missing note. */
    private fun colourOf(own: GraphColor, other: GraphColor): String? {
        val isRgb = own.matrix == ColorMatrix.Rgb.avValue || other.matrix == ColorMatrix.Rgb.avValue
        val unknown = GraphColor.Unknown
        val matrix = other.matrix.takeIf { !isRgb && own.matrix == unknown.matrix && it != unknown.matrix }
        val range = other.range.takeIf { !isRgb && own.range == unknown.range && it != unknown.range }
        val settings = listOfNotNull(matrix?.let { "colorspace=$it" }, range?.let { "range=$it" })
        return if (settings.isEmpty()) null else settings.joinToString(":", "setparams=")
    }

    private fun take(frame: Frame) {
        val tags = frame.tags
        scores += PictureScore(times.removeFirst(), number(tags, "lavfi.ssim.All"), number(tags, "lavfi.psnr.psnr_avg"))
    }

    /** What the filter wrote. Two equal pictures have no error, and C writes that PSNR as `inf`. */
    private fun number(tags: Map<String, String>, key: String): Double {
        val text = tags[key] ?: throw FFmpegException(FFmpegError.Internal("The comparison wrote no $key"))
        if (text == "inf") return Double.POSITIVE_INFINITY
        return text.toDoubleOrNull()?.takeIf { it.isFinite() } ?: throw FFmpegException(FFmpegError.Internal("The comparison wrote '$text' for $key"))
    }

    private fun endGraph() {
        val old = graph ?: return
        graph = null
        old.use {
            it.flushInput(0, ::take)
            it.flushInput(1, ::take)
        }
    }

    fun finish(): PictureQuality {
        endGraph()
        // The mean error, as a part of the largest value that a pixel can have.
        val error = scores.sumOf { 10.0.pow(-it.psnr / 10) } / scores.size
        return PictureQuality(
            averageSsim = scores.sumOf { it.ssim } / scores.size,
            lowestSsim = scores.minOf { it.ssim },
            averagePsnr = if (error == 0.0) Double.POSITIVE_INFINITY else -10 * log10(error),
            lowestPsnr = scores.minOf { it.psnr },
            pictures = scores.toList(),
            originalSize = checkNotNull(originalSize),
            encodedSize = checkNotNull(encodedSize),
        )
    }

    override fun close() {
        graph?.close()
        graph = null
    }
}
