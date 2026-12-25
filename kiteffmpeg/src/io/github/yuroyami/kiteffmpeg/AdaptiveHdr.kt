package io.github.yuroyami.kiteffmpeg

import kotlin.math.PI
import kotlin.math.tan

/**
 * How the picture of one frame changes for a screen with less or more brightness (SMPTE ST 2094-50), which
 * [Frame.adaptiveHdr] reads (#585). New phones record it.
 *
 * A headroom is how much brighter than [referenceWhite] a screen can be, in stops: 0 is a screen that shows nothing
 * brighter, and 2 is one that goes to four times it.
 *
 * @property version the version of the standard that the data was written for
 * @property minimumVersion the version that a reader has to know at least. It is 0, because this library reads version 0
 *   and leaves a message for a later reader alone
 * @property referenceWhite the brightness of white paper in the picture, in candelas per square metre
 * @property toneMap how to change the picture, or null when the data gives the reference white alone
 */
public data class AdaptiveHdrMetadata(
    val version: Int,
    val minimumVersion: Int,
    val referenceWhite: Double,
    val toneMap: AdaptiveToneMap?,
)

/**
 * The change of a picture from the screen it was made for to others.
 *
 * @property headroom the headroom of the screen that the picture was made for
 * @property chromaticities the x and y of red, green, blue and white of the color space that the change is made in.
 *   It is null when [alternates] is
 * @property alternates the pictures for other screens, 0 to 4 of them. Null says that the data gives none and asks for the tone
 *   mapping by the reference white that the standard describes
 */
public data class AdaptiveToneMap(val headroom: Double, val chromaticities: List<Double>?, val alternates: List<AlternatePicture>?)

/**
 * The change for a screen with one [headroom]. For a screen between two pictures a player goes between their gains.
 *
 * @property headroom the headroom of the screen that this picture is for
 * @property mix the number of each pixel that [curve] is read at
 * @property curve the gain over that number, darkest point first
 */
public data class AlternatePicture(val headroom: Double, val mix: ComponentMix, val curve: List<GainPoint>)

/**
 * How the three components of a pixel make the number that a curve is read at: the sum of each part times its weight. The
 * weights add up to 1.
 *
 * @property red the weight of red
 * @property green the weight of green
 * @property blue the weight of blue
 * @property max the weight of the highest of the three
 * @property min the weight of the lowest of the three
 * @property own the weight of the component that the gain is for, so with it each component gets a gain of its own
 */
public data class ComponentMix(
    val red: Double = 0.0,
    val green: Double = 0.0,
    val blue: Double = 0.0,
    val max: Double = 0.0,
    val min: Double = 0.0,
    val own: Double = 0.0,
)

/**
 * A point of a gain curve.
 *
 * @property level the light, where 1 is the reference white
 * @property gain the gain there in stops, below 0 where the picture gets darker
 * @property slope how steep the curve is there. Null leaves it to the reader, which makes a curve without waves through
 *   the points (PCHIP)
 */
public data class GainPoint(val level: Double, val gain: Double, val slope: Double?)

/**
 * The SMPTE ST 2094-50 metadata of this video frame, or null when it carries none. FFmpeg's HEVC and AV1 decoders attach
 * it, and Matroska and WebM hold it for VP9. A message that asks for a reader of a later version gives null too.
 *
 * @throws FFmpegException if the metadata cannot be read
 */
@Throws(FFmpegException::class, IllegalStateException::class)
public fun Frame.adaptiveHdr(): AdaptiveHdrMetadata? = adaptiveHdrMessage()?.let(::adaptiveHdrOf)

/**
 * The SMPTE ST 2094-50 metadata of this video frame as the whole ITU-T T.35 message that the standard describes, from the
 * country code on, or null when [adaptiveHdr] is. It is written from what FFmpeg read, so what a later version of the
 * standard adds at its end is not in it. Hand it to a decoder of the system or to another encoder.
 *
 * @throws FFmpegException if the metadata cannot be written
 */
@Throws(FFmpegException::class, IllegalStateException::class)
public fun Frame.adaptiveHdrMessage(): ByteArray? = hdrMessage(1)

/**
 * The HDR10+ metadata of this video frame as the whole ITU-T T.35 message, from the country code on, or null when it
 * carries none. [Frame.hdr10Plus] gives the same as values. The message always states application version 1.
 *
 * @throws FFmpegException if the metadata cannot be written
 */
@Throws(FFmpegException::class, IllegalStateException::class)
public fun Frame.hdr10PlusMessage(): ByteArray? = hdrMessage(0)

/** The country, the provider and its number for ST 2094-50, which stand before the data. */
private const val HEAD_BYTES = 5

private class Bits(private val bytes: ByteArray, private var at: Int) {
    fun take(count: Int): Int {
        var value = 0
        repeat(count) {
            value = (value shl 1) or ((bytes[at shr 3].toInt() shr (7 - (at and 7))) and 1)
            at++
        }
        return value
    }

    fun flag(): Boolean = take(1) == 1

    /** A number of 16 bits, or the nearest one that the standard allows. */
    fun word(least: Int = 0, most: Int): Int = take(16).coerceIn(least, most)

    fun headroom(): Double = word(most = 60_000) / HEADROOM
}

/** Reads the message of ST 2094-50, whose syntax is in clause C.2 and whose units are in clause C.3 of the standard. */
internal fun adaptiveHdrOf(message: ByteArray): AdaptiveHdrMetadata = with(Bits(message, HEAD_BYTES * 8)) {
    val version = take(3)
    val minimum = take(3)
    take(2)
    val hasWhite = flag()
    val hasToneMap = flag()
    take(6)
    val white = if (hasWhite) word(1, 50_000) / 5.0 else DEFAULT_WHITE
    AdaptiveHdrMetadata(version, minimum, white, if (hasToneMap) toneMap() else null)
}

private fun Bits.toneMap(): AdaptiveToneMap {
    val base = headroom()
    if (flag()) return AdaptiveToneMap(base, null, null)
    val count = take(3)
    val space = take(2)
    val sharesMix = flag()
    val sharesCurve = flag()
    val chromaticities = SPACES.getOrNull(space) ?: List(8) { word(most = 50_000) / 50_000.0 }
    var mix = ComponentMix()
    var levels = emptyList<Double>()
    var hasSlopes = false
    val alternates = List(count) { index ->
        val headroom = headroom()
        if (index == 0 || !sharesMix) mix = mix()
        if (index == 0 || !sharesCurve) {
            val points = take(5) + 1
            hasSlopes = !flag()
            take(2)
            levels = List(points) { word(most = 64_000) / 1000.0 }
        }
        val sign = if (base < headroom) 1 else -1
        // Adding 0.0 turns a negative zero into zero.
        val gains = levels.map { sign * headroom() + 0.0 }
        val slopes = levels.map { if (hasSlopes) tan((word(1, 35_999) - 18_000) * PI / 36_000) else null }
        AlternatePicture(headroom, mix, levels.indices.map { GainPoint(levels[it], gains[it], slopes[it]) })
    }
    return AdaptiveToneMap(base, chromaticities, alternates)
}

private fun Bits.mix(): ComponentMix {
    val type = take(2)
    val present = List(6) { flag() }
    if (type == 0) return ComponentMix(max = 1.0)
    if (type == 1) return ComponentMix(own = 1.0)
    if (type == 2) return ComponentMix(red = 1 / 6.0, green = 1 / 6.0, blue = 1 / 6.0, max = 0.5)
    val parts = present.map { if (it) word(most = 50_000).toDouble() else 0.0 }
    val sum = parts.sum().takeIf { it > 0 } ?: 1.0
    return ComponentMix(parts[0] / sum, parts[1] / sum, parts[2] / sum, parts[3] / sum, parts[4] / sum, parts[5] / sum)
}

private const val DEFAULT_WHITE = 203.0
private const val HEADROOM = 10_000.0

/** Rec. 709, P3 with the white of daylight, and Rec. 2020, as the numbers 0 to 2 name them. */
private val SPACES = listOf(
    listOf(0.64, 0.33, 0.3, 0.6, 0.15, 0.06, 0.3127, 0.329),
    listOf(0.68, 0.32, 0.265, 0.69, 0.15, 0.06, 0.3127, 0.329),
    listOf(0.708, 0.292, 0.17, 0.797, 0.131, 0.046, 0.3127, 0.329),
)
