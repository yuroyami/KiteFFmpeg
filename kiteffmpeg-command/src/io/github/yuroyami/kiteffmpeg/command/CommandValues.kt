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
    val numbers = text.split('/').map { part -> part.trim().takeIf(DECIMAL::matches)?.toDouble() ?: return null }
    if (numbers.size > 2) return null
    val rate = numbers.reduce(Double::div)
    if (!(rate > 0 && rate < 100_000)) return null
    return (if (numbers.size == 1) ntscRate(rate) else null) ?: nearestFraction(rate, MOST_IN_A_RATE)
}

/** [rate] as the encoder of [codec] takes it. MPEG-4 has 16 bits for each part of its time base. */
internal fun rateFor(codec: CodecId, rate: Rational): Rational =
    if (codec != CodecId.Mpeg4 || maxOf(rate.num, rate.den) <= 65_535) rate else nearestFraction(rate.num.toDouble() / rate.den, 65_535) ?: rate

private const val MOST_IN_A_RATE = 1_001_000L

private val DECIMAL = Regex("""\+?(\d+\.?\d*|\.\d+)([eE][+-]?\d+)?""")

/** 23.976, 29.97 and 59.94 stand for fractions over 1001. */
private fun ntscRate(rate: Double): Rational? {
    val whole = (rate * 1.001).roundToLong()
    return if (rate != floor(rate) && abs(whole * 1000.0 / 1001 - rate) < 0.0002 * rate && abs(whole - rate) > 0.0005 * rate) Rational((whole * 1000).toInt(), 1001) else null
}

/** The fraction nearest to [rate] with no part above [most], found as FFmpeg finds it: `0.3333333333333333` is 1/3. */
private fun nearestFraction(rate: Double, most: Long): Rational? {
    var over = (rate * (1L shl 44)).roundToLong()
    var under = 1L shl 44
    var before = 0L to 1L
    var last = 1L to 0L
    while (under != 0L) {
        val times = over / under
        val next = times * last.first + before.first to times * last.second + before.second
        if (next.first > most || next.second > most) {
            var fit = Long.MAX_VALUE
            if (last.first != 0L) fit = (most - before.first) / last.first
            if (last.second != 0L) fit = minOf(fit, (most - before.second) / last.second)
            if (under * (2 * fit * last.second + before.second) > over * last.second) {
                last = fit * last.first + before.first to fit * last.second + before.second
            }
            break
        }
        before = last
        last = next
        over = under.also { under = over % under }
    }
    return if (last.first == 0L || last.second == 0L) null else Rational(last.first.toInt(), last.second.toInt())
}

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
