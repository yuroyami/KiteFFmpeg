package io.github.yuroyami.kiteffmpeg

/** What `ffkmp_frame_encode_image` is asked for, one property per parameter of the C function. */
internal class ImageJob(
    val maxWidth: Int,
    val maxHeight: Int,
    /** 1 to 100, or 0 for a rate of 8 Mbit/s, the only setting there was before a caller could choose. */
    val quality: Int,
    val square: Boolean,
    val upright: Boolean,
) {
    companion object {
        /** The size, the shape and the orientation the frame has. */
        val AsItIs = ImageJob(maxWidth = 0, maxHeight = 0, quality = 0, square = false, upright = false)
    }
}

/** These options as the C layer takes them. */
internal fun ImageOptions.job(): ImageJob {
    if (maxWidth < 0 || maxHeight < 0) {
        throw FFmpegException(FFmpegError.InvalidArgument(0, "The size limits of an image are 0 or more, not ${maxWidth}x$maxHeight"))
    }
    if (quality !in 1..100) {
        throw FFmpegException(FFmpegError.InvalidArgument(0, "The quality of an image is 1 to 100, not $quality"))
    }
    return ImageJob(maxWidth, maxHeight, quality, square = true, upright)
}

/** Refuses a frame that holds no picture, which every backend checks in the same words. */
internal fun requireImageFrame(type: MediaType, width: Int, height: Int, format: Int) {
    if (type != MediaType.Video) {
        throw FFmpegException(FFmpegError.InvalidArgument(0, "encodeImage works on video frames, this is a $type frame"))
    }
    if (width <= 0 || height <= 0 || format < 0) {
        throw FFmpegException(FFmpegError.InvalidArgument(0, "Frame carries no image data"))
    }
}

internal fun noImageEncoder(codec: CodecId): FFmpegException =
    FFmpegException(FFmpegError.EncoderNotFound(0, "This build has no encoder for '${codec.name}'"))
