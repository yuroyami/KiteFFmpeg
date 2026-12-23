package io.github.yuroyami.kiteffmpeg

/*
 * What a transcode asks of a video encoder that not every encoder can do. FFmpeg has no query for it, so
 * the answer comes from its sources.
 */

/** False for the encoders that ignore the request for a keyframe: FFmpeg's MediaCodec wrapper does not read it (#441). */
internal fun placesKeyframes(encoder: String): Boolean = !encoder.endsWith("_mediacodec")

/** The option that makes a keyframe asked for one that a decoder can start from, where an encoder writes a plain I picture without it. */
internal fun keyframeOption(encoder: String): Pair<String, String>? = when {
    encoder.endsWith("_nvenc") -> "forced-idr" to "1"
    encoder.endsWith("_amf") -> "forced_idr" to "1"
    else -> null
}

/** Refuses [request] when an encoder it may use cannot do what it asks, before there is an output. */
internal fun requireEncoderAbilities(spec: VideoEncoderSpec, placesKeyframes: Boolean, host: HardwareHost) {
    if (!placesKeyframes) return
    val encoders = if (spec.encoder != null) emptyList() else encoderCandidates(host, spec.codec).map { it.encoder.name }.distinct()
    for (encoder in encoders.ifEmpty { listOf(codecLookups.encoderFor(spec.codec, spec.encoder)) }) {
        if (!placesKeyframes(encoder)) throw cannotPlaceKeyframes(encoder)
    }
}

internal fun cannotPlaceKeyframes(encoder: String): FFmpegException = FFmpegException(
    FFmpegError.Unsupported(0, "The encoder $encoder does not take a request for a keyframe. Set VideoEncoderSpec.keyframeIntervalFrames instead."),
)
