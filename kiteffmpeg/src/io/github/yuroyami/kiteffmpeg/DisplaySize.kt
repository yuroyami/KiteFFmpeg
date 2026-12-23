package io.github.yuroyami.kiteffmpeg

/**
 * The size of this video on a screen with square pixels, or null when the stream is no video or states no size.
 *
 * It takes the four steps that a renderer takes, in their order: leave out the [VideoStreamInfo.crop], stretch the
 * width by [VideoStreamInfo.sampleAspectRatio], mirror, and turn by [rotationDegrees]. A quarter turn swaps the
 * two sides. A turn by another angle, which no camera writes, leaves the size of the picture before the turn. The
 * height keeps its rows, so a scaler that wants the largest exact picture has nothing to invent there.
 */
public fun StreamInfo.displaySize(): VideoSize? = TODO("#428")
