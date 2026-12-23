package io.github.yuroyami.kiteffmpeg

/**
 * Copies the samples of this audio frame into [destination] as interleaved floats, from [offset] on: every channel of
 * the first moment, then of the second. It reads each [SampleFormat], planar or packed. The integer formats are
 * scaled to -1..1, float samples keep their value also above full scale, and one that is not finite becomes 0.
 *
 * @return the number of floats written, [FrameInfo.sampleCount] times [FrameInfo.channelCount], and 0 for a frame
 *         that carries no data
 * @throws FFmpegException with [FFmpegError.InvalidArgument] for a frame that is not sound, or when [destination]
 *         has less room after [offset]
 */
@Throws(FFmpegException::class, IllegalStateException::class)
public fun Frame.copySamplesInto(destination: FloatArray, offset: Int = 0): Int = floats(null, destination, offset)

/**
 * Copies the samples of one [channel], counted from 0, into [destination] as floats, from [offset] on. The values are
 * those of [copySamplesInto]. [FrameInfo.channelLayout] says which speaker a channel belongs to.
 *
 * @return the number of floats written, [FrameInfo.sampleCount], and 0 for a frame that carries no data
 * @throws FFmpegException with [FFmpegError.InvalidArgument] for a frame that is not sound, for a [channel] that it
 *         does not have, or when [destination] has less room after [offset]
 */
@Throws(FFmpegException::class, IllegalStateException::class)
public fun Frame.copyChannelInto(channel: Int, destination: FloatArray, offset: Int = 0): Int = floats(channel, destination, offset)

private fun Frame.floats(channel: Int?, destination: FloatArray, offset: Int): Int {
    val info = info
    val channels = if (channel == null) info.channelCount else 1
    val needed = info.sampleCount.toLong() * channels
    val refusal = when {
        info.type != MediaType.Audio -> "this is a ${info.type} frame, which has no samples"
        channel != null && channel !in 0 until info.channelCount -> "this frame has ${info.channelCount} channels, and none with the number $channel"
        offset !in 0..destination.size -> "the offset $offset lies outside a destination of ${destination.size} floats"
        destination.size - offset < needed -> "the destination has room for ${destination.size - offset} floats and this frame needs $needed"
        needed == 0L -> return 0
        else -> return samplesAsFloats(channel ?: ALL_CHANNELS, destination, offset, needed.toInt())
    }
    throw FFmpegException(FFmpegError.InvalidArgument(0, refusal))
}

/** `KC_ALL_CHANNELS` of `kitecodec_helpers.h`. */
internal const val ALL_CHANNELS: Int = -1

/** Runs `ffkmp_frame_samples_to_float` for [channel] and [count] floats, which fit. */
internal expect fun Frame.samplesAsFloats(channel: Int, destination: FloatArray, offset: Int, count: Int): Int
