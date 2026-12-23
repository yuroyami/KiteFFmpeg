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
@Throws(FFmpegException::class)
public fun Frame.copySamplesInto(destination: FloatArray, offset: Int = 0): Int = TODO("declared, and not built yet")

/**
 * Copies the samples of one [channel], counted from 0, into [destination] as floats, from [offset] on. The values are
 * those of [copySamplesInto]. [FrameInfo.channelLayout] says which speaker a channel belongs to.
 *
 * @return the number of floats written, [FrameInfo.sampleCount], and 0 for a frame that carries no data
 * @throws FFmpegException with [FFmpegError.InvalidArgument] for a frame that is not sound, for a [channel] that it
 *         does not have, or when [destination] has less room after [offset]
 */
@Throws(FFmpegException::class)
public fun Frame.copyChannelInto(channel: Int, destination: FloatArray, offset: Int = 0): Int = TODO("declared, and not built yet")
