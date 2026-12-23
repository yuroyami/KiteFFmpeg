package io.github.yuroyami.kiteffmpeg

/** The hardware decoder that [VideoDecoding.Hardware] tries for one video stream (#273). */
internal sealed interface HardwareVideoRoute {
    /** A device context behind the ordinary decoder: VideoToolbox, Direct3D 11, CUDA or VA-API. */
    class Accel(val accel: HardwareAccel) : HardwareVideoRoute

    /** A decoder that is the hardware path under its own name: Android's MediaCodec. */
    class Named(val decoder: DecoderId) : HardwareVideoRoute
}

/** The systems whose hardware decoders differ. */
internal enum class HardwareHost { Apple, Windows, Linux, Other }

/**
 * The device types that [VideoDecoding.Hardware] tries on [host], first to last, before software.
 * Linux tries NVDEC first and VA-API second (#217), so a machine with an NVIDIA card and Intel
 * graphics decodes on the NVIDIA card.
 */
internal fun hardwareDecodeOrder(host: HardwareHost): List<HardwareAccel> = when (host) {
    HardwareHost.Apple -> listOf(HardwareAccel.VideoToolbox)
    HardwareHost.Windows -> listOf(HardwareAccel.D3d11va)
    HardwareHost.Linux -> listOf(HardwareAccel.Cuda, HardwareAccel.Vaapi)
    HardwareHost.Other -> emptyList()
}

/**
 * The device type that opens the device a caller named, which [VideoDecoding.Hardware] then decodes
 * on without a second choice (#506). On Linux a path is a render node of VA-API, and anything else a
 * card number of CUDA.
 */
internal fun namedDeviceType(host: HardwareHost, device: String): HardwareAccel = when (host) {
    HardwareHost.Apple -> HardwareAccel.VideoToolbox
    HardwareHost.Windows -> HardwareAccel.D3d11va
    HardwareHost.Linux -> if (device.startsWith("/")) HardwareAccel.Vaapi else HardwareAccel.Cuda
    HardwareHost.Other -> throw FFmpegException(
        FFmpegError.Unsupported(0, "This system has no hardware decoder that takes a device name, so hardwareDevice '$device' cannot be honoured."),
    )
}

/**
 * Answers [open] of the first of [routes] that opens. Each typed refusal goes to [refused], and
 * [software] runs when no route opens. An error that is not an [FFmpegException] is a bug, so it
 * passes through.
 */
internal inline fun <R, T> openFirstHardware(
    routes: List<R>,
    open: (R) -> T,
    refused: (R, FFmpegException) -> Unit,
    software: () -> T,
): T {
    for (route in routes) {
        try {
            return open(route)
        } catch (refusal: FFmpegException) {
            refused(route, refusal)
        }
    }
    return software()
}

/**
 * The hardware decoders that [VideoDecoding.Hardware] tries for [stream] on this platform, first to
 * last. A [device] that the caller named leaves one, or throws where no decoder takes a device name.
 */
internal expect fun platformVideoRoutes(stream: StreamInfo, device: String?): List<HardwareVideoRoute>

/**
 * Opens [stream] with [open] as [decode] says. With [VideoDecoding.Hardware] a video stream tries the
 * hardware decoders of this platform and then software, which is the null route (#273). On a device that
 * the caller named, a refusal is the caller's (#506).
 */
internal inline fun <T> openByRoute(stream: StreamInfo, decode: DecodeOptions, open: (HardwareVideoRoute?) -> T): T {
    if (decode.video != VideoDecoding.Hardware || stream.type != MediaType.Video) return open(null)
    val routes = platformVideoRoutes(stream, decode.hardwareDevice)
    if (decode.hardwareDevice != null) return open(routes.single())
    return openFirstHardware(
        routes,
        open = { route -> open(route) },
        refused = { route, refusal ->
            warnHardwareFallback(stream, refusal, (routes.getOrNull(routes.indexOf(route) + 1) as? HardwareVideoRoute.Accel)?.accel)
        },
        software = { open(null) },
    )
}

/** The MediaCodec decoder the Android builds carry for [codec], or null when there is none. */
internal fun mediaCodecDecoderFor(codec: CodecId): DecoderId? =
    if (codec.name in MEDIA_CODEC_DECODED) DecoderId("${codec.name}_mediacodec") else null

private val MEDIA_CODEC_DECODED = setOf("h264", "hevc", "av1", "vp9", "vp8")

/**
 * The AV1 hardware route (#288). Looked up by codec id, AV1 answers libdav1d, which has no
 * hwaccel, so a device attached to it does nothing. The route opens FFmpeg's native `av1` decoder
 * by name with the device, and libdav1d beside it. When the native decoder gives no hardware
 * picture, the C layer opens libdav1d and sends it the packets held since the open.
 */
internal object Av1Route {
    /** FFmpeg's native AV1 decoder, which decodes only through a hwaccel. */
    const val HARDWARE_DECODER: String = "av1"

    /** The software decoder the route falls back to. */
    const val FALLBACK_DECODER: String = "libdav1d"

    /** Whether a stream opened with an accelerator and no decoder name takes the route. */
    fun applies(stream: StreamInfo, accel: HardwareAccel?, decoder: DecoderId?): Boolean =
        accel != null && decoder == null && stream.type == MediaType.Video && stream.codec == CodecId.Av1
}

/** The decoder a routed context runs, as the C layer's `KC_ROUTE_*` codes answer it. */
internal object HardwareRouteState {
    const val NONE: Int = 0
    const val TRYING: Int = 1
    const val HARDWARE: Int = 2
    const val SOFTWARE: Int = 3
}

/**
 * Logs which decoder of the AV1 route a decode runs, and once more when a stream that changes
 * later goes to the software (#447), so the software fallback is never silent: the hardware path at
 * Info, the fallback as a warning.
 * kiteffmpeg-android-check fails on a warning that starts with "The hardware decoder" (#293).
 */
internal class RouteReport(private val stream: StreamInfo, private val accel: HardwareAccel) {
    private var told = HardwareRouteState.NONE

    fun observe(state: Int) {
        if (state == told) return
        when (state) {
            HardwareRouteState.HARDWARE -> FFmpegLog.deliver(
                FFmpegLogLevel.Info.code,
                "kiteffmpeg",
                "Video stream ${stream.index} (${stream.codec.name}) decodes in hardware through ${accel.name}.",
            )
            HardwareRouteState.SOFTWARE -> FFmpegLog.warn(
                "kiteffmpeg",
                (if (told == HardwareRouteState.HARDWARE) "The hardware decoder refused a later part of" else "The hardware decoder gave no picture for") +
                    " video stream ${stream.index} (${stream.codec.name}) through ${accel.name}. ${Av1Route.FALLBACK_DECODER} decodes it.",
            )
            else -> return
        }
        told = state
    }
}

/**
 * Logs why a hardware decoder did not open, before [next] or the software decoder opens instead.
 * kiteffmpeg-android-check fails on a warning that starts with "The hardware decoder" (#293).
 */
internal fun warnHardwareFallback(stream: StreamInfo, refused: Throwable, next: HardwareAccel? = null) {
    FFmpegLog.warn(
        "kiteffmpeg",
        "The hardware decoder did not open for video stream ${stream.index} (${stream.codec.name}): " +
            "${refused.message}. " +
            if (next == null) "It decodes in software." else "${next.name} is tried next.",
    )
}

/** Hands [frame] on in main memory: a hardware frame is downloaded and closed, any other passes as is. */
internal inline fun inMemory(frame: Frame, use: (Frame) -> Unit) {
    if (!frame.info.isHardware) return use(frame)
    val downloaded = try {
        frame.downloadFromHardware()
    } finally {
        frame.close()
    }
    use(downloaded)
}
