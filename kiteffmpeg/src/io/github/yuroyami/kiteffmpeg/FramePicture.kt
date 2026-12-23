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
@Throws(FFmpegException::class, IllegalStateException::class)
public fun Frame.copyPictureInto(destination: ByteArray, format: PixelFormat = PixelFormat.Rgba): Int =
    withScreenPicture(0, 0, format, destination.size) { it.copyPlanesInto(destination) }

/**
 * Writes this picture into [destination] as a screen shows it, scaled to [width] by [height] pixels, as the function
 * without a size does. The scale happens in the conversion, so a small thumbnail of a large picture costs little.
 * The picture fills the size whatever its shape is, so choose a size of that shape, with
 * [FrameInfo.sampleAspectRatio] in it.
 *
 * @throws FFmpegException as the function without a size does
 * @throws IllegalArgumentException when [width] or [height] is not positive
 */
@Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
public fun Frame.copyPictureInto(
    destination: ByteArray,
    width: Int,
    height: Int,
    format: PixelFormat = PixelFormat.Rgba,
): Int {
    requirePictureSize(width, height)
    return withScreenPicture(width, height, format, destination.size) { it.copyPlanesInto(destination) }
}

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
@Throws(FFmpegException::class, IllegalStateException::class)
public fun Frame.convertTo(format: PixelFormat): Frame {
    requirePicture("convertTo")
    return converted(format)
}

internal fun requirePictureSize(width: Int, height: Int) {
    require(width > 0 && height > 0) { "a picture of ${width}x$height has no pixels" }
}

private fun Frame.requirePicture(call: String): FrameInfo {
    val info = info
    val refusal = when {
        info.type != MediaType.Video -> "$call works on video frames, this is a ${info.type} frame"
        info.isHardware -> "this frame lives in hardware memory; download it with downloadFromHardware() first"
        info.width <= 0 || info.height <= 0 -> "Frame carries no image data"
        else -> return info
    }
    throw FFmpegException(FFmpegError.InvalidArgument(0, refusal))
}

/**
 * Lends [block] this picture for a screen, in [width] by [height] or in its own size when they are 0. [room] is
 * what the destination takes, checked before anything is converted.
 */
internal inline fun Frame.withScreenPicture(width: Int, height: Int, format: PixelFormat, room: Int, block: (Frame) -> Int): Int =
    screenPicture(width, height, format, room).use(block)

internal fun Frame.screenPicture(width: Int, height: Int, format: PixelFormat, room: Int): Frame {
    val info = requirePicture("copyPictureInto")
    val pixelBytes = when (format.name) {
        "rgba", "bgra", "argb", "abgr" -> 4
        "rgb24", "bgr24" -> 3
        else -> throw FFmpegException(FFmpegError.InvalidArgument(0, "copyPictureInto writes packed RGB with 8 bits a channel, not ${format.name}"))
    }
    val toWidth = if (width > 0) width else info.width
    val toHeight = if (height > 0) height else info.height
    val needed = toWidth.toLong() * toHeight * pixelBytes
    if (room < needed) {
        throw FFmpegException(FFmpegError.InvalidArgument(0, "The destination holds $room bytes and a picture of ${toWidth}x$toHeight needs $needed"))
    }
    // The base layer of Dolby Vision profile 5 is IPT, which only its RPU turns into a picture.
    val composed = if (dolbyVisionRpu()?.header?.let { it.vdrRpuProfile == 0 && it.baseLayerFullRange } == true) composeDolbyVision() else null
    return if (composed == null) convertedForScreen(format, toWidth, toHeight) else composed.use { it.convertedForScreen(format, toWidth, toHeight) }
}

/** The exact conversion of `ffkmp_frame_convert_pixfmt`. */
internal expect fun Frame.converted(format: PixelFormat): Frame

/** The fast, tone mapped conversion of `ffkmp_frame_convert_display_size`. */
internal expect fun Frame.convertedForScreen(format: PixelFormat, width: Int, height: Int): Frame

internal fun unknownPixelFormat(format: PixelFormat): FFmpegException =
    FFmpegException(FFmpegError.InvalidArgument(0, "Unknown pixel format '${format.name}'"))
