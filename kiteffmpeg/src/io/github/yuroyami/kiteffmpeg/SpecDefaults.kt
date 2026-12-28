package io.github.yuroyami.kiteffmpeg

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/*
 * What a spec means where it leaves a field null: the numbers an encoder opens with.
 */

/** The picture size, the rate and the bit rate that a video encoder opens with. */
internal class VideoSettings(
    val width: Int,
    val height: Int,
    val frameRate: Rational,
    val bitrateBps: Long,
    val keyframeIntervalFrames: Int,
) {
    fun with(keyframeIntervalFrames: Int): VideoSettings = VideoSettings(width, height, frameRate, bitrateBps, keyframeIntervalFrames)
}

/** The numbers of this spec, or a refusal that names what an encoder without a source is missing (#454). */
internal fun VideoEncoderSpec.settings(): VideoSettings {
    if (maxSize != null) {
        refuse("VideoEncoderSpec.maxSize limits the picture of a Transcoder. A MediaSink scales nothing: scale the frames, and set width and height.")
    }
    val rate = frameRate ?: missing("frameRate")
    return settings(width ?: missing("width"), height ?: missing("height"), rate)
}

private fun VideoEncoderSpec.settings(width: Int, height: Int, rate: Rational) = VideoSettings(
    width, height, rate,
    bitrateBps ?: defaultBitrate(width, height, rate),
    // FFmpeg's encoders take whole frames, and one frame is the shortest interval.
    keyframeIntervalFrames ?: (rate.asDouble * 2).roundToInt().coerceAtLeast(1),
)

private fun missing(field: String): Nothing =
    refuse("VideoEncoderSpec.$field is null. A MediaSink has no source to take it from, so set it. A Transcoder follows its input.")

private fun refuse(message: String): Nothing = throw FFmpegException(FFmpegError.InvalidArgument(0, message))

/**
 * A bit rate for [width] x [height] at [rate]: 4 Mbit/s for 1280x720 at 30, and less for each pixel
 * the more there are, because neighbouring pixels of a large picture say less that is new.
 */
internal fun defaultBitrate(width: Int, height: Int, rate: Rational): Long {
    val pixels = width.toDouble() * height * rate.asDouble
    return ((4_000 * (pixels / (1280.0 * 720 * 30)).pow(0.75)).roundToLong() * 1_000).coerceAtLeast(64_000L)
}

/**
 * The size of a [width] x [height] picture inside [limit]: the same shape, never larger, and even on
 * both sides, as 4:2:0 video needs.
 */
internal fun fitInside(width: Int, height: Int, limit: VideoSize): VideoSize {
    val scale = min(1.0, min(limit.width / width.toDouble(), limit.height / height.toDouble()))
    fun side(length: Int, most: Int): Int = ((length * scale / 2).roundToInt() * 2).coerceAtMost(minOf(most, length) / 2 * 2).coerceAtLeast(2)
    return VideoSize(side(width, limit.width), side(height, limit.height))
}

/** [filter] with [stage] after it. A graph that names its output is read from that name on. */
internal fun chained(filter: String?, stage: String): String {
    val graph = filter?.let(::withoutSpaceBehind) ?: return stage
    return if (graph.endsWith(']') && !isEscaped(graph, graph.lastIndex)) "$graph;${graph.substring(graph.lastIndexOf('['))}$stage" else "$graph,$stage"
}

/** [filter] without the space at its end that FFmpeg cuts off. A space behind a backslash is a part of the last value. */
internal fun withoutSpaceBehind(filter: String): String {
    var end = filter.length
    while (end > 0 && filter[end - 1] in " \n\t\r" && !isEscaped(filter, end - 1)) end--
    return filter.substring(0, end)
}

/** Whether a backslash makes the character of [filter] at [index] a plain one. Two of them are a backslash themselves. */
internal fun isEscaped(filter: String, index: Int): Boolean {
    var first = index
    while (first > 0 && filter[first - 1] == '\\') first--
    return (index - first) % 2 == 1
}

/** What an audio encoder takes, in its own order. An empty list says that it names nothing, so anything may do. */
internal class AudioEncoderTakes(
    val sampleRates: List<Int> = emptyList(),
    val sampleFormats: List<SampleFormat> = emptyList(),
    val channelMasks: List<Long> = emptyList(),
)

/** The layouts of the Vorbis order, the only ones that libopus takes. It says so when it opens, and lists none before. */
private val OPUS_LAYOUTS = listOf(0x4L, 0x3L, 0x7L, 0x33L, 0x37L, 0x3FL, 0x70FL, 0x63FL)

/** What encoder [name] takes that FFmpeg does not [listed]. A `mapping_family` of the caller changes the rule. */
internal fun AudioEncoderSpec.takesOf(name: String, listed: AudioEncoderTakes): AudioEncoderTakes =
    if (name != "libopus" || listed.channelMasks.isNotEmpty() || options["mapping_family"] !in listOf(null, "1")) listed
    else AudioEncoderTakes(listed.sampleRates, listed.sampleFormats, OPUS_LAYOUTS)

/** The rate and the channels of sound that comes from no source (#450). */
private const val DEFAULT_SAMPLE_RATE = 48_000
private const val DEFAULT_CHANNELS = 2

/**
 * This spec with every field an encoder needs: what it leaves open comes from [source], as near as the
 * encoder [takes] it, or from the defaults of a sink (#450). A field that is set stays as it is, and the
 * encoder judges it. A raw `ch_layout` option decides the layout, so the mask stays open beside it.
 */
internal fun AudioEncoderSpec.completed(source: AudioStreamInfo?, takes: AudioEncoderTakes): AudioEncoderSpec {
    val sourceChannels = source?.channels?.takeIf { it > 0 } ?: DEFAULT_CHANNELS
    val count = channels ?: channelLayoutMask?.countOneBits() ?: nearestChannels(sourceChannels, takes.channelMasks)
    val sourceMask = source?.channelLayoutMask?.takeIf { it.countOneBits() == count }
    val mask = when {
        channelLayoutMask != null || LAYOUT_OPTION_KEY in options -> channelLayoutMask
        takes.channelMasks.isEmpty() || sourceMask in takes.channelMasks -> sourceMask
        // The source's own layout is not among the encoder's. One with as many channels is, or the encoder says so.
        // Channels without names get FFmpeg's usual ones where the encoder has them, as ffmpeg gives them.
        else -> takes.channelMasks.filter { it.countOneBits() == count }.let { fitting ->
            if (sourceMask == null && fitting.size > 1) defaultLayoutMask(count).takeIf { it in fitting } ?: fitting.first() else fitting.firstOrNull() ?: sourceMask
        }
    }
    return copy(
        sampleRate = sampleRate ?: nearestRate(source?.sampleRate?.takeIf { it > 0 } ?: DEFAULT_SAMPLE_RATE, takes.sampleRates),
        channels = count,
        sampleFormat = if (sampleFormat != SampleFormat.None || source == null) sampleFormat else closestFormat(source.sampleFormat, takes.sampleFormats),
        bitrateBps = bitrateBps ?: defaultSoundBitrate(aacProfile, count),
        channelLayoutMask = mask,
    )
}

/** HE-AAC exists for low rates, and encoders of it refuse the usual one (#566). */
private fun defaultSoundBitrate(profile: AacProfile?, channels: Int): Long = when (profile) {
    AacProfile.He -> 32_000L * channels
    AacProfile.HeV2 -> 32_000L
    else -> 128_000L + 64_000L * (channels - 2).coerceAtLeast(0)
}

/** The higher one of two rates that are equally near. */
private fun nearestRate(wanted: Int, rates: List<Int>): Int = rates.minWithOrNull(compareBy({ abs(it - wanted) }, { -it })) ?: wanted

private fun nearestChannels(wanted: Int, masks: List<Long>): Int {
    val counts = masks.map { it.countOneBits() }
    return counts.filter { it <= wanted }.maxOrNull() ?: counts.minOrNull() ?: wanted
}

/** The one of [formats] that loses least of [source]: the smallest that holds its samples whole, or else the most precise. */
private fun closestFormat(source: SampleFormat, formats: List<SampleFormat>): SampleFormat {
    if (source == SampleFormat.None || source in formats) return source
    val wanted = source.precision
    return formats.filter { it.precision >= wanted }.minByOrNull { it.precision }
        ?: formats.maxByOrNull { it.precision }
        ?: SampleFormat.None
}

/** The bits of a sample that count. A 32-bit float holds 24 bits and the sign. */
private val SampleFormat.precision: Int
    get() = when (name.removeSuffix("p")) {
        "u8" -> 8
        "s16" -> 16
        "flt" -> 25
        "s32" -> 32
        "dbl" -> 53
        else -> 64
    }
