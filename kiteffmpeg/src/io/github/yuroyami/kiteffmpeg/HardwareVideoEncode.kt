package io.github.yuroyami.kiteffmpeg

/** One encoder that a transcode tries, with the options it opens with (#218). */
internal data class EncoderCandidate(val encoder: EncoderId, val options: Map<String, String> = emptyMap())

/**
 * The encoders that a [Transcoder] with no encoder named tries for [codec] on [host], first to last
 * (#218). The list is explicit, because FFmpeg's own choice follows the order in which the build
 * registers its encoders. Windows tries NVENC, then AMF, then Media Foundation on the GPU, then Media
 * Foundation in software. Linux tries NVENC, then VA-API. An empty list keeps FFmpeg's own choice.
 */
internal fun encoderCandidates(host: HardwareHost, codec: CodecId): List<EncoderCandidate> {
    val prefix = HARDWARE_ENCODED[codec] ?: return emptyList()
    fun named(api: String, options: Map<String, String> = emptyMap()) = EncoderCandidate(EncoderId("${prefix}_$api"), options)
    return when (host) {
        HardwareHost.Windows -> listOf(named("nvenc"), named("amf"), named("mf", mapOf("hw_encoding" to "1")), named("mf"))
        HardwareHost.Linux -> listOf(named("nvenc"), named("vaapi"))
        HardwareHost.Apple, HardwareHost.Other -> emptyList()
    }
}

/** The codecs that the Windows and Linux builds encode in hardware, by the prefix of their encoder names. */
private val HARDWARE_ENCODED = mapOf(CodecId.H264 to "h264", CodecId.Hevc to "hevc", CodecId.Av1 to "av1")

/**
 * Answers [open] of the first encoder that opens, with the encoder it opened, or null when it is
 * FFmpeg's own choice.
 *
 * - A [spec] that names its encoder opens only that one. When it fails, the error is
 *   [FFmpegError.EncoderUnavailable] with that encoder, except an [FFmpegError.EncoderNotFound],
 *   which means that the build does not carry it.
 * - A [spec] that names none tries each of [candidates] with its options added, and fails with
 *   [FFmpegError.EncoderUnavailable] when none opens. With no candidates, [spec] opens as it is.
 *
 * An error that is not an [FFmpegException] is a bug, so it passes through.
 */
internal inline fun <T> openVideoEncoder(
    spec: VideoEncoderSpec,
    candidates: List<EncoderCandidate>,
    open: (VideoEncoderSpec) -> T,
): Pair<T, EncoderId?> {
    val named = spec.encoder
    if (named != null) {
        val opened = try {
            open(spec)
        } catch (failure: FFmpegException) {
            if (failure.error is FFmpegError.EncoderNotFound) throw failure
            throw FFmpegException(
                FFmpegError.EncoderUnavailable(failure.error.code, "The encoder ${named.name} did not open: ${failure.error.message}", listOf(named)),
                failure,
            )
        }
        return opened to named
    }
    if (candidates.isEmpty()) return open(spec) to null
    val refusals = mutableListOf<Pair<EncoderCandidate, FFmpegException>>()
    for (candidate in candidates) {
        try {
            return open(spec.copy(encoder = candidate.encoder, options = spec.options + candidate.options)) to candidate.encoder
        } catch (refusal: FFmpegException) {
            refusals += candidate to refusal
        }
    }
    throw FFmpegException(
        FFmpegError.EncoderUnavailable(
            refusals.last().second.error.code,
            "No ${spec.codec.name} encoder opened on this machine. " +
                refusals.joinToString("; ", prefix = "Tried: ") { (candidate, refusal) -> "${candidate.label()}: ${refusal.error.message}" },
            refusals.map { it.first.encoder }.distinct(),
        ),
        refusals.last().second,
    )
}

/** The encoder name, and its options when it has any, as a refusal message names it. */
internal fun EncoderCandidate.label(): String =
    if (options.isEmpty()) encoder.name else encoder.name + options.entries.joinToString(", ", " (", ")") { "${it.key}=${it.value}" }

/**
 * The device type of the frame pool that [encoder] takes its pictures from, or null for an encoder
 * that takes pictures in main memory. Only the VA-API encoders need one: they encode hardware
 * frames only, so the encoder uploads each picture first (#218).
 */
internal fun hardwareFramesType(encoder: String): String? = if (encoder.endsWith("_vaapi")) "vaapi" else null

/**
 * The device type that [encoder] takes as a device of its own, with pictures in main memory, or null
 * for an encoder that takes none (#506).
 */
internal fun encoderDeviceType(encoder: String): HardwareAccel? = when {
    encoder.endsWith("_nvenc") -> HardwareAccel.Cuda
    encoder.endsWith("_amf") -> HardwareAccel.D3d11va
    else -> null
}

/** The refusal of an [encoder] that runs on no [device] a caller can name (#506). */
internal fun takesNoDevice(encoder: String, device: String): FFmpegException = FFmpegException(
    FFmpegError.Unsupported(
        0,
        "The encoder $encoder takes no device name, so VideoEncoderSpec.hardwareDevice '$device' cannot be honoured. " +
            "The VA-API, NVENC and AMF encoders take one.",
    ),
)

/**
 * The format of the pixels inside the hardware frames for a spec in [format]: NV12 for 8-bit 4:2:0
 * and P010 for 10-bit 4:2:0. Null for any other format, which the VA-API encoders do not take.
 */
internal fun hardwareFramesFormat(format: PixelFormat): PixelFormat? = when (format) {
    PixelFormat.Yuv420p, PixelFormat.Nv12, PixelFormat("yuvj420p") -> PixelFormat.Nv12
    PixelFormat.Yuv420p10le, PixelFormat.P010le -> PixelFormat.P010le
    else -> null
}

/**
 * The refusal of a VA-API encoder whose spec asks for a format without a hardware form. It is
 * [FFmpegError.InvalidArgument], so a transcode with no encoder named goes on to its next encoder.
 */
internal fun noHardwareFramesFormat(encoder: String, format: PixelFormat): FFmpegException = FFmpegException(
    FFmpegError.InvalidArgument(0, "$encoder encodes 4:2:0 pictures of 8 or 10 bits, so it cannot encode ${format.name}."),
)

/**
 * Opens the video encoder of a transcode on [host] through [open], as [openVideoEncoder] does with
 * the [encoderCandidates] of [host]. Answers the encoder with the one that opened, which
 * [TranscodeProgress.videoEncoder] reports.
 *
 * The spec's own mistakes fail first, with their own errors: an option that a typed field sets, and
 * a named encoder that the build lacks or that writes another format. Only a failure to open is
 * [FFmpegError.EncoderUnavailable].
 */
internal inline fun <T> openTranscodeVideoEncoder(spec: VideoEncoderSpec, host: HardwareHost, open: (VideoEncoderSpec) -> T): Pair<T, EncoderId> {
    requireNoTypedVideoOptionCollision(spec)
    spec.encoder?.let { codecLookups.encoderFor(spec.codec, it) }
    val (encoder, id) = openVideoEncoder(spec, encoderCandidates(host, spec.codec), open)
    return encoder to (id ?: EncoderId(codecLookups.encoderFor(spec.codec, null)))
}

/** The video encoder of a transcode, which one it is, and the frame pool it takes its pictures from, or null for main memory. */
internal class OpenedTranscodeEncoder<T>(val encoder: T, val id: EncoderId, val device: DeviceFrames?)

/**
 * As the other [openTranscodeVideoEncoder], for a transcode that can keep its pictures on [device].
 * [openOnDevice] is tried first. When it refuses, [device] is closed and [openInMemory] is tried
 * once, so a refused encoder gives the same error with and without a device (#439). The refusal of
 * the device rides on that error. Without a [device] only [openInMemory] runs.
 */
internal inline fun <T> openTranscodeVideoEncoder(
    spec: VideoEncoderSpec,
    host: HardwareHost,
    device: DeviceFrames?,
    openOnDevice: (VideoEncoderSpec, DeviceFrames) -> T,
    openInMemory: (VideoEncoderSpec) -> T,
): OpenedTranscodeEncoder<T> {
    val refusal = if (device == null) null else try {
        val (encoder, id) = openTranscodeVideoEncoder(spec, host) { openOnDevice(it, device) }
        return OpenedTranscodeEncoder(encoder, id, device)
    } catch (failure: FFmpegException) {
        device.close()
        failure
    }
    try {
        val (encoder, id) = openTranscodeVideoEncoder(spec, host, openInMemory)
        return OpenedTranscodeEncoder(encoder, id, device = null)
    } catch (failure: FFmpegException) {
        refusal?.let(failure::addSuppressed)
        throw failure
    }
}
