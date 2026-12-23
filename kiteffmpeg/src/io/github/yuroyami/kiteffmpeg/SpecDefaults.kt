package io.github.yuroyami.kiteffmpeg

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
)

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
    val graph = filter?.trimEnd() ?: return stage
    return if (graph.endsWith(']')) "$graph;${graph.substring(graph.lastIndexOf('['))}$stage" else "$graph,$stage"
}
