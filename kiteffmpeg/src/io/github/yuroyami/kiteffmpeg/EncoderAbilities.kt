package io.github.yuroyami.kiteffmpeg

/*
 * What a transcode asks of a video encoder that not every encoder can do. FFmpeg has no query for either,
 * so the answers come from its sources.
 */

/** False for the encoders that ignore the request for a keyframe: FFmpeg's MediaCodec wrapper does not read it (#441). */
internal fun placesKeyframes(encoder: String): Boolean = !encoder.endsWith("_mediacodec")

/** The option that makes a keyframe asked for one that a decoder can start from, where an encoder writes a plain I picture without it. */
internal fun keyframeOption(encoder: String): Pair<String, String>? = when {
    encoder.endsWith("_nvenc") -> "forced-idr" to "1"
    encoder.endsWith("_amf") -> "forced_idr" to "1"
    else -> null
}

/**
 * The encoders whose first pass hands its statistics to FFmpeg, which gives them to the second one
 * (#442). x264 and x265 write theirs into a file of their own.
 */
private val TWO_PASS_ENCODERS = setOf(
    "libvpx", "libvpx-vp9", "libaom-av1", "libsvtav1", "librav1e", "libtheora", "libxvid",
    "mpeg4", "mpeg2video", "mpeg1video", "h263", "h263p", "flv", "msmpeg4", "msmpeg4v2", "wmv1", "wmv2",
)

/** Whether every encoder that [spec] may use has a second pass (#575). libvpx has none in its real-time mode. */
internal fun hasTwoPasses(spec: VideoEncoderSpec, host: HardwareHost): Boolean =
    encodersOf(spec, host).all { it in TWO_PASS_ENCODERS } && spec.options.none { it.key in setOf("deadline", "quality") && it.value in setOf("realtime", "1") }

private fun encodersOf(spec: VideoEncoderSpec, host: HardwareHost): List<String> =
    (if (spec.encoder != null) emptyList() else encoderCandidates(host, spec.codec).map { it.encoder.name }.distinct())
        .ifEmpty { listOf(codecLookups.encoderFor(spec.codec, spec.encoder)) }

/** Refuses [request] when an encoder it may use cannot do what it asks, before there is an output. */
internal fun requireEncoderAbilities(spec: VideoEncoderSpec, passes: Int, placesKeyframes: Boolean, host: HardwareHost) {
    if (passes < 2 && !placesKeyframes) return
    for (encoder in encodersOf(spec, host)) {
        if (placesKeyframes && !placesKeyframes(encoder)) throw cannotPlaceKeyframes(encoder)
        if (passes > 1 && encoder !in TWO_PASS_ENCODERS) {
            throw FFmpegException(
                FFmpegError.Unsupported(
                    0,
                    "The encoder $encoder has no second pass that this library can run. Encode in one pass, or name another encoder: " +
                        TWO_PASS_ENCODERS.filter(FFmpeg::hasEncoder).joinToString() + ".",
                ),
            )
        }
    }
}

internal fun cannotPlaceKeyframes(encoder: String): FFmpegException = FFmpegException(
    FFmpegError.Unsupported(0, "The encoder $encoder does not take a request for a keyframe. Set VideoEncoderSpec.keyframeIntervalFrames instead."),
)

/** One of the two passes of a video encode, and the statistics that the first hands to the second (#442). */
internal class EncodePass private constructor(private val log: StringBuilder?, val statistics: String?) {
    /** What the encoder's `flags` say of this pass. */
    val flag: String get() = if (statistics == null) "+pass1" else "+pass2"

    /** Adds what the encoder wrote since the last packet. */
    fun note(statistics: String?) {
        if (statistics != null) log?.append(statistics)
    }

    /** The pass that reads what this one wrote. */
    fun second(): EncodePass = EncodePass(null, log.toString())

    companion object {
        fun first(): EncodePass = EncodePass(StringBuilder(), null)
    }
}

/**
 * Why [encoder], opened with [options], cannot take another bit rate while it runs, or null when it can (#542). The others
 * read the bit rate once, when they open.
 */
internal fun bitrateRefusal(encoder: String, options: Map<String, String>): String? = when {
    encoder == "aac" || encoder.endsWith("_nvenc") -> null
    // x264 changes the average only together with the limits, and takes no limits that it did not open with.
    encoder.startsWith("libx264") -> if (options.keys.containsAll(listOf("maxrate", "bufsize"))) null else
        "libx264 changes its bit rate only when it was opened with a limit. Give the spec the options maxrate and bufsize"
    else -> "The encoder $encoder keeps the bit rate that it was opened with. Close it and open another one"
}
