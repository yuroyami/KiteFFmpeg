package io.github.yuroyami.kiteffmpeg

/**
 * What [FFmpeg.usableEncoders] answers: each encoder of [codec] that a sink or a transcode would try on
 * this machine, opened once for a [width] x [height] picture in [pixelFormat] and closed again (#477).
 */
internal fun encodersThatOpen(codec: CodecId, width: Int, height: Int, pixelFormat: PixelFormat): List<EncoderId> {
    if (width <= 0 || height <= 0) {
        throw FFmpegException(FFmpegError.InvalidArgument(0, "usableEncoders needs a picture size, got ${width}x$height"))
    }
    val candidates = encoderCandidates(platformHardwareHost(), codec).ifEmpty { FFmpeg.encodersFor(codec).map { EncoderCandidate(it) } }
    // An encoder opens beside a container, which says where its parameter sets go. Nothing is written.
    val muxer = allocateMuxer("", "matroska")
    try {
        return candidates.filter { candidate ->
            val spec = VideoEncoderSpec(
                codec, width, height, pixelFormat, Rational(30, 1), encoder = candidate.encoder, options = candidate.options,
            )
            try {
                val opened = withLoggedReason { muxer.openVideoEncoder(spec, spec.settings(), deviceFormat = null, pass = null) }
                opened.context.free()
                opened.frames?.close()
                true
            } catch (_: FFmpegException) {
                false
            }
        }.map { it.encoder }.distinct()
    } finally {
        muxer.free()
    }
}
