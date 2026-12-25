package io.github.yuroyami.kiteffmpeg

import kotlinx.atomicfu.atomic

/**
 * A pool of hardware frames: the frames of a transcode whose pictures stay on the device (#273), or
 * the frames that a VA-API encoder takes (#218). The JVM and the native backends each make one over
 * their own frames. It owns the pool, so close it when the transcode or the encoder ends.
 */
internal interface DeviceFrames : AutoCloseable {
    /** The pixel format inside the hardware frames, which the encoder declares as its own. */
    val softwareFormat: PixelFormat

    /** A new hardware frame with the pixels and the timing of the software frame [frame]. */
    fun upload(frame: Frame): Frame

    /** A video graph over hardware frames like [like], with the device filters of [description]. */
    fun graph(description: String, like: Frame, timeBase: Rational, frameRate: Rational): FilterGraph
}

/** The filters that work on VideoToolbox frames, where a build carries them. Only the macOS builds do. */
internal val DEVICE_FILTERS: Set<String> = setOf("scale_vt")

/**
 * The pixel format inside the hardware frames when the transcode of [stream] into [spec] can keep its
 * pictures on the device, or null when it cannot. Only H.264 and HEVC qualify, because the AV1 route
 * can move to a software decoder for the whole stream. The stream and the spec must agree on the
 * bit depth of 4:2:0 video, so the encoder's profile matches the pictures the decoder makes.
 */
internal fun deviceSoftwareFormat(stream: StreamInfo, spec: VideoEncoderSpec): PixelFormat? {
    if (stream.codec != CodecId.H264 && stream.codec != CodecId.Hevc) return null
    val declared = stream.video?.pixelFormat ?: return null
    return when {
        declared in EIGHT_BIT_SOURCES && spec.pixelFormat in EIGHT_BIT_SPECS -> PixelFormat.Nv12
        declared in TEN_BIT_SOURCES && spec.pixelFormat == PixelFormat.P010le -> PixelFormat.P010le
        else -> null
    }
}

private val EIGHT_BIT_SOURCES = setOf(PixelFormat.Yuv420p, PixelFormat("yuvj420p"), PixelFormat.Nv12)
private val EIGHT_BIT_SPECS = setOf(PixelFormat.Yuv420p, PixelFormat.Nv12)
private val TEN_BIT_SOURCES = setOf(PixelFormat.Yuv420p10le, PixelFormat.P010le)

/**
 * Whether [description] keeps the pictures on the device: null, or a plain chain of filters that
 * work on hardware frames and that [hasFilter] finds in this build. A label, a second chain, a quote
 * or an escape makes it a graph this check does not read, so it is false.
 */
internal fun filterStaysOnDevice(description: String?, hasFilter: (String) -> Boolean): Boolean {
    if (description == null) return true
    if (description.any { it in "[];'\\\"" }) return false
    val names = description.split(',').map { it.substringBefore('=').substringBefore('@').trim() }
    return names.all { it in DEVICE_FILTERS && hasFilter(it) }
}

/** Whether [encoder] is a VideoToolbox encoder, the only kind that takes hardware frames here. */
internal fun encodesWithVideoToolbox(encoder: String): Boolean = encoder.endsWith("_videotoolbox")

/**
 * The software format of the device path for this transcode, or null for the path through main
 * memory. The backend still has to open a VideoToolbox frame pool before it takes the path.
 */
internal fun deviceFramePlan(
    videoDecoding: VideoDecoding,
    stream: StreamInfo?,
    spec: VideoEncoderSpec?,
    videoFilter: String?,
): PixelFormat? {
    if (videoDecoding != VideoDecoding.Hardware || stream == null || spec == null) return null
    val encoder = try {
        codecLookups.encoderFor(spec.codec, spec.encoder)
    } catch (_: FFmpegException) {
        return null
    }
    if (!encodesWithVideoToolbox(encoder)) return null
    if (!filterStaysOnDevice(videoFilter, FFmpeg::hasFilter)) return null
    // The limit may need the scaler of the device.
    if (spec.maxSize != null && !FFmpeg.hasFilter("scale_vt")) return null
    return deviceSoftwareFormat(stream, spec)
}

/**
 * Hands [frame] on as a hardware frame when it is a picture of [videoIndex]: a hardware frame as it
 * is, a software one uploaded and closed. Every other frame passes as it is.
 */
internal inline fun onDevice(frame: Frame, device: DeviceFrames, videoIndex: Int, use: (Frame) -> Unit) {
    val info = frame.info
    if (info.streamIndex != videoIndex || info.isHardware) return use(frame)
    val uploaded = try {
        device.upload(frame)
    } finally {
        frame.close()
    }
    use(uploaded)
}

/**
 * The filter graph of a transcode on the device. It is built from the first frame, because the
 * graph takes its frame pool from a hardware frame, and built again when the frames change shape.
 */
internal class DeviceVideoGraph(
    private val description: String,
    private val stream: StreamInfo,
    private val device: DeviceFrames,
) : AutoCloseable {
    private var like: Frame? = null

    private val shaped = ShapedGraph(VideoShape(0, 0, PixelFormat.None, Rational(1, 1)), { VideoShape.of(it) }) {
        device.graph(description, checkNotNull(like), stream.timeBase, stream.frameRateOr25)
    }

    /** As [FilterGraph.hasEnded]. */
    val hasEnded: Boolean get() = shaped.hasEnded

    /** As [ShapedGraph.feed]. Closes [frame]. */
    fun feed(frame: Frame, onOutput: (Frame) -> Unit) {
        like = frame
        try {
            shaped.feed(frame, onOutput)
        } finally {
            like = null
        }
    }

    fun flush(onOutput: (Frame) -> Unit): Unit = shaped.flush(onOutput)

    override fun close(): Unit = shaped.close()
}

/**
 * A test seam for the upload of a software frame in the middle of a device transcode. When armed,
 * the transcode copies the video frame of that number (from 0) into main memory before the device
 * path sees it, as a decoder that falls back to software would hand it over. Inert unless a test
 * armed it, and it disarms itself after one frame.
 */
internal object DeviceFaults {
    private val softwareFrameAt = atomic(-1)

    /** Arms one software frame at video frame [index] of the next device transcode. */
    internal fun armSoftwareFrame(index: Int) {
        softwareFrameAt.value = index
    }

    /** Returns to the shipped state. */
    internal fun disarm() {
        softwareFrameAt.value = -1
    }

    /** [frame], or its copy in main memory when [index] is the armed one. Closes [frame] when it copies it. */
    internal fun maybeSoftware(frame: Frame, index: Int): Frame {
        if (softwareFrameAt.value != index || !frame.info.isHardware) return frame
        if (!softwareFrameAt.compareAndSet(index, -1)) return frame
        return try {
            frame.downloadFromHardware()
        } finally {
            frame.close()
        }
    }
}
