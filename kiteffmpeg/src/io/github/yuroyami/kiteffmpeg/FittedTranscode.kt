package io.github.yuroyami.kiteffmpeg

import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * What [Transcoder.transcodeToSize] wrote.
 *
 * @property sizeBytes the size of the output
 * @property videoSize the size of the picture, which can be smaller than the one of the source. Null without a video
 * @property videoBitrateBps the bits per second that the picture takes, or null without a video
 * @property audioBitrateBps the bits per second that all the sound tracks take together, or null without sound
 * @property attempts how often the input was encoded until the output had the right size
 */
public class FittedTranscode(
    public val sizeBytes: Long,
    public val videoSize: VideoSize?,
    public val videoBitrateBps: Long?,
    public val audioBitrateBps: Long?,
    public val attempts: Int,
) {
    override fun equals(other: Any?): Boolean = this === other || other is FittedTranscode && sizeBytes == other.sizeBytes &&
        videoSize == other.videoSize && videoBitrateBps == other.videoBitrateBps && audioBitrateBps == other.audioBitrateBps &&
        attempts == other.attempts

    override fun hashCode(): Int {
        var result = sizeBytes.hashCode()
        result = 31 * result + videoSize.hashCode()
        result = 31 * result + videoBitrateBps.hashCode()
        result = 31 * result + audioBitrateBps.hashCode()
        return 31 * result + attempts
    }

    override fun toString(): String = "FittedTranscode(sizeBytes=$sizeBytes, videoSize=$videoSize, " +
        "videoBitrateBps=$videoBitrateBps, audioBitrateBps=$audioBitrateBps, attempts=$attempts)"
}

/** What is known of a clip before the encode that has to fit a size (#575). */
internal class FittedClip(
    val seconds: Double,
    /** The picture as it is stored, or null when the output has none. */
    val picture: VideoSize?,
    val framesPerSecond: Double,
    val soundTracks: Int,
    /** What a copied sound takes, or what the caller asked for each track. Null leaves the rate to the plan. */
    val soundBps: Long?,
    /** The bytes of the part of the input that is read, or null when nothing states them. */
    val sourceBytes: Long?,
    /** The most channels that a sound track has. */
    val channels: Int = 2,
    /** The bit rate of a sound track in the source, or null when nothing states it. */
    val sourceSoundBps: Long? = null,
)

/**
 * The rates and the picture for an output of a size. [soundBps] is that of one track, and null when it was given.
 * [mostVideoBps] is what the size allows, which can be more than the source needs. [isAmple] says that a higher rate brings
 * nothing, so the output may stay far below the size.
 */
internal class SizePlan(val videoBps: Long?, val mostVideoBps: Long?, val soundBps: Long?, val largest: VideoSize?, val isAmple: Boolean) {
    /** The picture one step below [largest], for an encoder that cannot go as low as the rate. Null when there is none. */
    fun smaller(than: VideoSize): VideoSize? {
        val side = minOf(than.width, than.height)
        val next = SHORT_SIDES.firstOrNull { it < side } ?: return null
        return VideoSize(evenSide(than.width * next.toDouble() / side), evenSide(than.height * next.toDouble() / side))
    }
}

/** How many bits a pixel needs at least before a smaller picture looks better, by how good the format is. */
private fun leastBitsPerPixel(codec: CodecId): Double = when (codec) {
    CodecId.Av1, CodecId.Hevc, CodecId.Vp9 -> 0.035
    CodecId.H264 -> 0.05
    else -> 0.08
}

private val SHORT_SIDES = listOf(1440, 1080, 720, 540, 480, 360, 240, 144)

/** For two channels. Others get their share, and sound without a picture may have more. */
private val SOUND_RATES = listOf(128_000L, 96_000L, 64_000L, 48_000L, 32_000L)
private val RICH_SOUND_RATES = listOf(256_000L, 192_000L)

/**
 * Shares [maxBytes] between the picture, the sound and the container. [mayShrink] is false when the caller chose the size
 * of the picture. Fails when not even a small picture with thin sound fits.
 */
internal fun planForSize(clip: FittedClip, maxBytes: Long, codec: CodecId?, mayShrink: Boolean): SizePlan {
    val frames = if (clip.picture == null) 0.0 else clip.framesPerSecond
    // What the container adds: a head, some bytes for each picture, and for each packet of sound.
    fun bits(bytes: Long): Double = (bytes * 0.97 - 2_500) * 8 / clip.seconds - (frames * 14 + clip.soundTracks * 47 * 10) * 8
    fun rates(total: Double): Pair<Double, Long?> {
        if (clip.soundTracks == 0) return total to null
        if (clip.soundBps != null) return total - clip.soundBps * clip.soundTracks to null
        val share = if (clip.picture == null) 1.0 else 0.15
        val offered = (if (clip.picture == null) RICH_SOUND_RATES + SOUND_RATES else SOUND_RATES).map { it * clip.channels.coerceIn(1, 8) / 2 }
        // The source has nothing to fill a higher rate with.
        val enough = clip.sourceSoundBps?.let { source -> offered.lastOrNull { it >= source } } ?: offered.first()
        val each = offered.firstOrNull { it <= enough && it * clip.soundTracks <= total * share } ?: offered.last()
        return total - each * clip.soundTracks to each
    }
    val (left, sound) = rates(bits(maxBytes))
    if (clip.picture == null || codec == null) {
        if (left < 0) throw cannotFit(maxBytes, clip)
        return SizePlan(null, null, sound, null, isAmple = true)
    }
    val pixels = clip.picture.width.toDouble() * clip.picture.height
    val shortSide = minOf(clip.picture.width, clip.picture.height)
    fun needed(side: Int): Double = pixels * (side.toDouble() / shortSide).let { it * it } * clip.framesPerSecond * leastBitsPerPixel(codec)
    val smallest = if (mayShrink) minOf(shortSide, SHORT_SIDES.last()) else shortSide
    if (left < needed(smallest) / 2) throw cannotFit(maxBytes, clip)
    val rate = maxOf(left, 1_000.0)
    // An input that is under the limit already keeps its picture.
    val side = if (!mayShrink || rate >= needed(shortSide) || clip.sourceBytes?.let { it <= maxBytes } == true) shortSide else SHORT_SIDES.firstOrNull { it < shortSide && rate >= needed(it) } ?: smallest
    val largest = if (side == shortSide) null else side.toDouble().div(shortSide).let { VideoSize(evenSide(clip.picture.width * it), evenSide(clip.picture.height * it)) }
    val ample = needed(shortSide) * 10
    val most = minOf(rate, ample)
    // A source that is small already is not made larger. The picture and the sound do not get worse for it.
    val source = clip.sourceBytes?.takeIf { it < maxBytes }?.let { maxOf(bits(it) - ((sound ?: clip.soundBps) ?: 0L) * clip.soundTracks, needed(smallest) / 4, 1_000.0) }
    val first = minOf(most, source ?: most)
    return SizePlan(first.toLong(), most.toLong(), sound, largest, isAmple = rate >= ample || first < most)
}

private fun evenSide(pixels: Double): Int = maxOf(2, (pixels / 2 + 0.5).toInt() * 2)

private fun cannotFit(maxBytes: Long, clip: FittedClip): FFmpegException = FFmpegException(
    FFmpegError.InvalidArgument(0, "$maxBytes bytes are too few for ${(clip.seconds * 10).toLong() / 10.0} seconds. Raise the limit, or cut the clip."),
)

/** How many times the input is encoded at most. */
internal const val MOST_ATTEMPTS = 6

/** The rate of the picture for the next attempt, from what the last ones wrote. It never goes over [most] for a refusal. */
internal class RateSearch(private val target: Long, first: Long, private val mayRaise: Boolean, private val most: Long = first) {
    var rate: Long = first
        private set
    private var fits: Attempt? = null
    private var over: Attempt? = null
    private var attempts = 0
    private var raised = !mayRaise

    /** Whether the encoder went over although the rate was corrected already, which a smaller picture cures. */
    var isStuck: Boolean = false
        private set

    /** Counts an attempt that the encoder refused, and answers whether another one is due. */
    fun refused(): Boolean = ++attempts < MOST_ATTEMPTS

    /** Goes to a higher rate after a refusal, while the size allows one, and answers whether it did. */
    fun raise(): Boolean {
        if (rate >= most) return false
        rate = minOf(most, rate * 4)
        return true
    }

    /**
     * Takes the size of an attempt, [videoBytes] of which are the picture, and answers whether another one is due.
     * One goes for more when less than 80 percent are used, and so do others between it and an attempt that was too large.
     * The last one is sure to fit when one did.
     */
    fun next(size: Long, videoBytes: Long): Boolean {
        attempts++
        if (attempts == MOST_ATTEMPTS) return false
        val room = (target * (if (attempts == 1) FIRST_AIM else AIM) - (size - videoBytes)).coerceAtLeast(1.0)
        val change = room / videoBytes.coerceAtLeast(1)
        val known = fits
        isStuck = size > target && known == null && attempts > 1
        if (size > target) {
            val tooMuch = Attempt(rate, videoBytes)
            over = tooMuch
            rate = when {
                known == null -> maxOf(1_000L, (rate * change * if (attempts > 2) sqrt(change) else 1.0).toLong())
                attempts == MOST_ATTEMPTS - 1 -> known.rate
                else -> between(known, tooMuch, room)
            }
            return true
        }
        if (size >= target * 8 / 10 || raised && (over == null || !mayRaise) || attempts >= MOST_ATTEMPTS - 1) return false
        raised = true
        val fitting = Attempt(rate, videoBytes)
        fits = fitting
        // The sizes of some encoders jump, so the last free attempt does not trust the one that was too large.
        val upper = over.takeIf { attempts < MOST_ATTEMPTS - 2 }
        rate = if (upper == null) (rate * minOf(change, 4.0)).toLong() else between(fitting, upper, room)
        return true
    }

    /** The rate for [room] bytes between two attempts, for an encoder whose bytes grow with a power of the rate. */
    private fun between(low: Attempt, high: Attempt, room: Double): Long {
        val share = ln(room / low.bytes.coerceAtLeast(1)) / ln(high.bytes.toDouble() / low.bytes.coerceAtLeast(1))
        return (low.rate * (high.rate.toDouble() / low.rate).pow(if (share.isNaN()) 0.5 else share.coerceIn(0.1, 0.9))).toLong()
    }

    private class Attempt(val rate: Long, val bytes: Long)

    private companion object {
        const val FIRST_AIM = 0.96

        /** The middle of what is allowed. The size some encoders write goes up in steps, and one just over the limit would come out again. */
        const val AIM = 0.9
    }
}
