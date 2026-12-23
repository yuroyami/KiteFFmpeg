package io.github.yuroyami.kiteffmpeg

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The size of this video on a screen with square pixels, or null when the stream is no video or states no size.
 *
 * It takes the four steps that a renderer takes, in their order: leave out the [VideoStreamInfo.crop], stretch the
 * width by [VideoStreamInfo.sampleAspectRatio], mirror, and turn by [rotationDegrees]. A quarter turn swaps the
 * two sides. A turn by another angle, which no camera writes, leaves the size of the picture before the turn. The
 * height keeps its rows, so a scaler that wants the largest exact picture has nothing to invent there.
 */
public fun StreamInfo.displaySize(): VideoSize? {
    val video = video ?: return null
    val width = video.width - (video.crop?.let { it.left + it.right } ?: 0)
    val height = video.height - (video.crop?.let { it.top + it.bottom } ?: 0)
    if (width <= 0 || height <= 0) return null
    val shape = video.sampleAspectRatio.takeIf { it.num > 0 }?.asDouble ?: 1.0
    val shown = (width * shape).roundToInt().coerceAtLeast(2)
    val rows = height.coerceAtLeast(2)
    return if (abs(rotationDegrees) % 180 == 90) VideoSize(rows, shown) else VideoSize(shown, rows)
}
