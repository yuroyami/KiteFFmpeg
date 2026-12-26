package io.github.yuroyami.kiteffmpeg.command

import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.EncoderId
import io.github.yuroyami.kiteffmpeg.Rational
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToLong

/** A time as ffmpeg reads one: `90`, `1.5`, `200ms`, `01:30` or `00:01:30.5`. In microseconds. */
internal fun timeOf(option: String, text: String): Long {
    val unit = listOf("ms" to 1_000.0, "us" to 1.0, "s" to 1_000_000.0).firstOrNull { text.endsWith(it.first) }
    val parts = text.removeSuffix(unit?.first ?: "").split(':')
    val numbers = parts.map { part -> part.takeIf { it.isNotEmpty() && it.all { char -> char.isDigit() || char == '.' } }?.toDoubleOrNull() }
    if (numbers.any { it == null } || parts.size > 3 || (unit != null && parts.size > 1)) refuse(option, "\"$text\" is no time")
    return (numbers.fold(0.0) { sum, part -> sum * 60 + part!! } * (unit?.second ?: 1_000_000.0)).roundToLong()
}

/** A number with the endings k, M and G of ffmpeg, such as `128k`. */
internal fun numberOf(option: String, text: String): Long {
    val times = when (text.lastOrNull()) {
        'k', 'K' -> 1_000.0
        'M' -> 1_000_000.0
        'G' -> 1_000_000_000.0
        else -> 1.0
    }
    val number = (if (times == 1.0) text else text.dropLast(1)).toDoubleOrNull()?.takeIf { it >= 0 && it < 1e15 }
    return ((number ?: refuse(option, "\"$text\" is no number")) * times).roundToLong()
}

internal fun countOf(option: String, text: String): Int =
    text.toIntOrNull()?.takeIf { it >= 0 } ?: refuse(option, "\"$text\" is no count")

private val RATES = mapOf(
    "ntsc" to Rational(30_000, 1001), "pal" to Rational(25, 1), "film" to Rational(24, 1), "ntsc-film" to Rational(24_000, 1001),
)

/** A frame rate: `25`, `30000/1001`, `29.97` or a name such as `ntsc`. */
internal fun rateOf(option: String, text: String): Rational = rateOrNull(text) ?: refuse(option, "\"$text\" is no frame rate")

/** The same, or null for a text that only FFmpeg can read. */
internal fun rateOrNull(text: String): Rational? {
    RATES[text]?.let { return it }
    val parts = text.split('/')
    return when (parts.size) {
        1 -> nearRate(text) ?: quotient(text, "1")
        2 -> quotient(parts[0], parts[1])
        else -> null
    }?.takeIf { it.num > 0 }
}

/** 23.976, 29.97 and 59.94 stand for fractions over 1001. */
private fun nearRate(text: String): Rational? {
    val rate = text.toDoubleOrNull()?.takeIf { it > 0 && it < 100_000 && it != floor(it) } ?: return null
    val whole = (rate * 1.001).roundToLong()
    return if (whole > 0 && abs(whole * 1000.0 / 1001 - rate) < 0.0002 * rate) Rational((whole * 1000).toInt(), 1001) else null
}

/** [over] / [under] without rounding, as in `1/2.5`, or null when one is no plain number or the fraction has no room. */
private fun quotient(over: String, under: String): Rational? {
    val (top, topDigits) = decimal(over) ?: return null
    val (bottom, bottomDigits) = decimal(under) ?: return null
    if (top <= 0 || bottom <= 0) return null
    var num = top
    var den = bottom
    repeat(bottomDigits - topDigits) { num *= 10 }
    repeat(topDigits - bottomDigits) { den *= 10 }
    var a = num
    var b = den
    while (b != 0L) a = b.also { b = a % b }
    num /= a
    den /= a
    return if (num > Int.MAX_VALUE || den > Int.MAX_VALUE) null else Rational(num.toInt(), den.toInt())
}

/** The digits of a number such as `29.97` or `1e1` without its point, and how many of them stand behind it. */
private fun decimal(text: String): Pair<Long, Int>? {
    val match = DECIMAL.matchEntire(text.trim()) ?: return null
    val (whole, part, power) = match.destructured
    if (whole.isEmpty() && part.isEmpty()) return null
    val behind = part.length - (power.ifEmpty { "0" }.toInt())
    val digits = (whole + part + "0".repeat(maxOf(-behind, 0))).trimStart('0').ifEmpty { "0" }
    // Scaling the two parts of a fraction adds up to nine digits more.
    return if (digits.length > 9 || behind > 9) null else digits.toLong() to maxOf(behind, 0)
}

private val DECIMAL = Regex("""\+?(\d{0,9})\.?(\d{0,9})(?:[eE]([+-]?\d))?""")

private val SIZES = mapOf(
    "qvga" to (320 to 240), "vga" to (640 to 480), "svga" to (800 to 600), "hd480" to (852 to 480), "hd720" to (1280 to 720),
    "hd1080" to (1920 to 1080), "uhd2160" to (3840 to 2160),
)

internal fun sizeOf(option: String, text: String): Pair<Int, Int> {
    SIZES[text]?.let { return it }
    val sides = text.split('x').map { it.toIntOrNull()?.takeIf { side -> side > 0 } }
    if (sides.size != 2 || sides.any { it == null }) refuse(option, "\"$text\" is no size")
    return sides[0]!! to sides[1]!!
}

/** What a name behind `-c` stands for: a format, and the encoder when the name is one of a library or a device. */
internal data class NamedCodec(val codec: CodecId, val encoder: EncoderId?)

private val LIBRARIES = mapOf(
    "libx264" to "h264", "libx264rgb" to "h264", "libopenh264" to "h264", "libx265" to "hevc", "libkvazaar" to "hevc",
    "libvpx" to "vp8", "libvpx-vp9" to "vp9", "libaom-av1" to "av1", "libsvtav1" to "av1", "librav1e" to "av1", "libxvid" to "mpeg4",
    "libmp3lame" to "mp3", "libopus" to "opus", "libvorbis" to "vorbis", "libfdk_aac" to "aac", "aac_at" to "aac", "libwebp" to "webp",
    "prores_ks" to "prores", "prores_aw" to "prores",
)
private val DEVICES = listOf("nvenc", "vaapi", "qsv", "amf", "mf", "videotoolbox", "mediacodec", "vulkan", "v4l2m2m", "d3d12va")

internal fun codecNamed(name: String): NamedCodec {
    LIBRARIES[name]?.let { return NamedCodec(CodecId(it), EncoderId(name)) }
    val device = name.substringAfterLast('_', "")
    if (device in DEVICES) return NamedCodec(CodecId(name.substringBeforeLast('_')), EncoderId(name))
    return NamedCodec(CodecId(if (name == "srt") "subrip" else if (name == "ssa") "ass" else name), null)
}

/** The sample rates of the encoders that do not take every rate, from FFmpeg's own lists. */
internal val ENCODER_RATES: Map<CodecId, List<Int>> = mapOf(
    CodecId.Opus to listOf(48_000, 24_000, 16_000, 12_000, 8_000),
    CodecId.Mp3 to listOf(48_000, 44_100, 32_000, 24_000, 22_050, 16_000, 12_000, 11_025, 8_000),
    CodecId.Aac to listOf(96_000, 88_200, 64_000, 48_000, 44_100, 32_000, 24_000, 22_050, 16_000, 12_000, 11_025, 8_000, 7_350),
    CodecId.Ac3 to listOf(48_000, 44_100, 32_000),
    CodecId.Eac3 to listOf(48_000, 44_100, 32_000),
)

/** The rate that the encoder of [codec] takes in the place of [rate], and the higher one of two that are equally near. */
internal fun nearestRate(codec: CodecId, rate: Int): Int = ENCODER_RATES[codec]?.minWithOrNull(compareBy({ abs(it - rate) }, { -it })) ?: rate
