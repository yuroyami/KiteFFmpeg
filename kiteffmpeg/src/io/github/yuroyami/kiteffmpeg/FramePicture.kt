package io.github.yuroyami.kiteffmpeg

/**
 * Writes this picture into [destination] as a screen shows it, in the size of the frame: tightly packed rows with
 * 8 bits for each channel, and a PQ or HLG picture mapped to SDR. A YUV picture is read in the colour that it
 * declares. Every frame drawn can pay for it, because the conversion is the fast one, up to 3 off for each
 * channel. [convertTo] is the exact one, and leaves the colours alone.
 *
 * The rows are those of the frame, which a viewer may have to turn: see [StreamInfo.rotationDegrees].
 *
 * @param destination at least width times height times the bytes of a pixel, from index 0
 * @param format the order of the channels: [PixelFormat.Rgba], or [PixelFormat.Bgra] for Skia, Core Graphics and
 *        Windows bitmaps. Also `argb`, `abgr`, [PixelFormat.Rgb24] and `bgr24`.
 * @return the number of bytes written
 * @throws FFmpegException with [FFmpegError.InvalidArgument] for a frame that is no picture or lives in hardware
 *         memory, for another format, or for a [destination] that is too short
 */
@Throws(FFmpegException::class)
public fun Frame.copyPictureInto(destination: ByteArray, format: PixelFormat = PixelFormat.Rgba): Int = TODO("declared, and not built yet")

/**
 * Writes this picture into [destination] as a screen shows it, scaled to [width] by [height] pixels, as the function
 * without a size does. The scale happens in the conversion, so a small thumbnail of a large picture costs little.
 * The picture fills the size whatever its shape is, so choose a size of that shape, with
 * [FrameInfo.sampleAspectRatio] in it.
 *
 * @throws FFmpegException as the function without a size does
 * @throws IllegalArgumentException when [width] or [height] is not positive
 */
@Throws(FFmpegException::class)
public fun Frame.copyPictureInto(
    destination: ByteArray,
    width: Int,
    height: Int,
    format: PixelFormat = PixelFormat.Rgba,
): Int = TODO("declared, and not built yet")

/**
 * A new frame with this picture in [format], for an encoder or a tool. The conversion is exact, keeps the time and
 * the colours, and maps no HDR to SDR: a PQ picture stays PQ. For the picture that a screen shows, use
 * [copyPictureInto].
 *
 * @return a frame that the caller owns and closes
 * @throws FFmpegException with [FFmpegError.InvalidArgument] for a frame that is no picture or lives in hardware
 *         memory or for a format that this build does not know, and with [FFmpegError.Unsupported] for a colour
 *         matrix that nothing here converts
 */
@Throws(FFmpegException::class)
public fun Frame.convertTo(format: PixelFormat): Frame = TODO("declared, and not built yet")
