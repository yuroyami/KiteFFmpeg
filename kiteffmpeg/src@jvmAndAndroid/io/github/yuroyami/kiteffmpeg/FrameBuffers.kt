@file:JvmName("FrameBuffers")

package io.github.yuroyami.kiteffmpeg

import java.nio.ByteBuffer

/**
 * Copies the same bytes as [Frame.copyPlanesToByteArray] into [destination], from its position on, and moves the
 * position past them. A direct buffer, which `MediaCodec`, OpenGL ES and TensorFlow Lite take, gets the bytes from
 * FFmpeg in one copy. Size the buffer with [Frame.planesByteCount].
 *
 * @return the number of bytes written, 0 for a frame that carries no data
 * @throws FFmpegException if [destination] has less room than [Frame.planesByteCount], or if the copy fails
 * @throws java.nio.ReadOnlyBufferException if [destination] is read-only
 */
@Throws(FFmpegException::class)
public fun Frame.copyPlanesInto(destination: ByteBuffer): Int = TODO("declared, and not built yet")

/**
 * Copies the payload of this packet into [destination], from its position on, and moves the position past it.
 * A direct buffer, such as an input buffer of `MediaCodec`, gets the bytes in one copy.
 *
 * @return the number of bytes written, which is the size of the packet
 * @throws IllegalArgumentException if [destination] has less room than the packet has bytes
 * @throws java.nio.ReadOnlyBufferException if [destination] is read-only
 */
@Throws(FFmpegException::class)
@KiteFFmpegLowLevelApi
public fun Packet.copyInto(destination: ByteBuffer): Int = TODO("declared, and not built yet")

/**
 * Lends the memory of this video frame, with no copy: for each plane a read-only direct buffer over FFmpeg's bytes, the
 * bytes from one row to the next, and the number of rows. `glPixelStorei` and `MediaCodec` images take a stride.
 *
 * **A buffer is valid only inside [block].** One that is kept reads freed memory afterwards, which can crash the
 * process, and nothing can detect it. The frame's lock is held for the whole call, so a [Frame.close] on another
 * thread waits, and [block] must not wait for that thread. Use [copyPlanesInto] unless the copy is too slow.
 *
 * @throws IllegalStateException when the frame is not a video frame, or lives in hardware memory
 * @throws FFmpegException with [FFmpegError.Unsupported] when the rows of the picture lie bottom up in memory
 */
@KiteFFmpegLowLevelApi
@Throws(FFmpegException::class)
public fun <R> Frame.withPlaneBuffers(
    block: (planes: List<ByteBuffer>, strides: List<Int>, heights: List<Int>) -> R,
): R = TODO("declared, and not built yet")
