@file:JvmName("FrameBuffers")

package io.github.yuroyami.kiteffmpeg

import java.nio.Buffer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ReadOnlyBufferException

/**
 * Copies the same bytes as [Frame.copyPlanesToByteArray] into [destination], from its position on, and moves the
 * position past them. A direct buffer, which `MediaCodec`, OpenGL ES and TensorFlow Lite take, gets the bytes from
 * FFmpeg in one copy. Size the buffer with [Frame.planesByteCount].
 *
 * @return the number of bytes written, 0 for a frame that carries no data
 * @throws FFmpegException if [destination] has less room than [Frame.planesByteCount], or if the copy fails
 * @throws java.nio.ReadOnlyBufferException if [destination] is read-only
 */
@Throws(FFmpegException::class, IllegalStateException::class)
public fun Frame.copyPlanesInto(destination: ByteBuffer): Int = locked { open ->
    if (destination.isReadOnly) throw ReadOnlyBufferException()
    val needed = Internals.framePlanesSize(open).also { check0(it, "frame planes size") }
    if (destination.remaining() < needed) throw destinationTooShort(destination.remaining(), needed)
    when {
        needed == 0 -> Unit
        !destination.isDirect -> destination.put(Internals.frameCopyPlanes(open))
        else -> {
            check0(Internals.frameCopyPlanesDirect(open, destination, destination.position()), "frame planes copy")
            destination.moveBy(needed)
        }
    }
    needed
}

/**
 * Copies the payload of this packet into [destination], from its position on, and moves the position past it.
 * A direct buffer, such as an input buffer of `MediaCodec`, gets the bytes in one copy.
 *
 * @return the number of bytes written, which is the size of the packet
 * @throws IllegalArgumentException if [destination] has less room than the packet has bytes
 * @throws java.nio.ReadOnlyBufferException if [destination] is read-only
 */
@KiteFFmpegLowLevelApi
@Throws(FFmpegException::class, IllegalStateException::class)
public fun Packet.copyInto(destination: ByteBuffer): Int = locked { open ->
    if (destination.isReadOnly) throw ReadOnlyBufferException()
    val size = Internals.packetSize(open)
    require(destination.remaining() >= size) { "The destination has room for ${destination.remaining()} bytes and this packet has $size" }
    when {
        size == 0 -> Unit
        !destination.isDirect -> destination.put(Internals.packetBytes(open))
        else -> {
            check0(Internals.packetCopyDirect(open, destination, destination.position()), "packet copy")
            destination.moveBy(size)
        }
    }
    size
}

/**
 * Lends the memory of this video frame, with no copy: for each plane a read-only direct buffer over FFmpeg's bytes, the
 * bytes from one row to the next, and the number of rows. `glPixelStorei` and `MediaCodec` images take a stride.
 *
 * **A buffer is valid only inside [block].** One that is kept reads freed memory afterwards, which can crash the
 * process, and nothing can detect it. The frame's lock is held for the whole call, so a [Frame.close] on another
 * thread waits, and [block] must not wait for that thread. Use [copyPlanesInto] unless the copy is too slow.
 *
 * A `pal8` picture has one plane here, the indices, without its colours. [Frame.copyPictureInto] applies them.
 *
 * @throws IllegalStateException when the frame is not a video frame, or lives in hardware memory
 * @throws FFmpegException with [FFmpegError.Unsupported] when the rows of the picture lie bottom up in memory
 */
@KiteFFmpegLowLevelApi
@Throws(FFmpegException::class, IllegalStateException::class)
public fun <R> Frame.withPlaneBuffers(
    block: (planes: List<ByteBuffer>, strides: List<Int>, heights: List<Int>) -> R,
): R {
    check(info.type == MediaType.Video) {
        "withPlaneBuffers reads a video frame's picture planes, and this is a ${info.type} frame. Use copyPlanesInto."
    }
    check(!info.isHardware) { "This frame lives in hardware memory and has no readable planes. Download it first." }
    return locked { open ->
        // Two ints for each plane: its stride and its rows.
        val layout = Internals.framePlaneLayout(open)
        val planes = List(layout.size / 2) { plane ->
            Internals.framePlaneBuffer(open, plane)?.asReadOnlyBuffer()?.order(ByteOrder.nativeOrder())
                ?: throw FFmpegException(FFmpegError.Unsupported(0, "the rows of plane $plane lie bottom up, which a ByteBuffer cannot show"))
        }
        block(planes, List(planes.size) { layout[2 * it] }, List(planes.size) { layout[2 * it + 1] })
    }
}

/**
 * Writes this picture into [destination] as a screen shows it, from the position of the buffer on, and moves the position
 * past it. See the function that takes an array. `Bitmap.copyPixelsFromBuffer` takes a direct buffer with
 * [PixelFormat.Rgba] for a bitmap of `ARGB_8888`, after a `rewind()`.
 */
@Throws(FFmpegException::class, IllegalStateException::class)
public fun Frame.copyPictureInto(destination: ByteBuffer, format: PixelFormat = PixelFormat.Rgba): Int {
    if (destination.isReadOnly) throw ReadOnlyBufferException()
    return withScreenPicture(0, 0, format, destination.remaining()) { it.copyPlanesInto(destination) }
}

/** Writes this picture into [destination], scaled to [width] by [height] pixels, as the function without a size does. */
@Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
public fun Frame.copyPictureInto(
    destination: ByteBuffer,
    width: Int,
    height: Int,
    format: PixelFormat = PixelFormat.Rgba,
): Int {
    requirePictureSize(width, height)
    if (destination.isReadOnly) throw ReadOnlyBufferException()
    return withScreenPicture(width, height, format, destination.remaining()) { it.copyPlanesInto(destination) }
}

/** Through [Buffer], because the method that [ByteBuffer] itself has is missing on Java 8 and old Android. */
private fun ByteBuffer.moveBy(count: Int) {
    val buffer: Buffer = this
    buffer.position(buffer.position() + count)
}
