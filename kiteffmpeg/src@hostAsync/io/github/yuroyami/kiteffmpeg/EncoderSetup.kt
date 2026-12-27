package io.github.yuroyami.kiteffmpeg

/*
 * How a spec becomes an open encoder. Nothing here touches the container, except to read whether it
 * wants its encoders' parameter sets in the header.
 */

/** An open video encoder, with the frame pool it takes its pictures from when it needs one. */
internal class OpenedVideoEncoder(val context: EncoderContext, val frames: DeviceFrames?, val name: String)

/** An open audio encoder, with the sample format it was opened for. */
internal class OpenedAudioEncoder(val context: EncoderContext, val sampleFormat: SampleFormat)

/**
 * Opens the encoder of [spec]. With [deviceFormat] it is a VideoToolbox encoder that takes hardware
 * frames whose pixels are in that format (#273). With [pass] it is one pass of two (#442).
 * It runs on [threadCount] threads, and 0 lets FFmpeg choose (#368).
 */
internal fun MuxerBackend.openVideoEncoder(
    spec: VideoEncoderSpec,
    settings: VideoSettings,
    deviceFormat: PixelFormat?,
    pass: EncodePass?,
    threadCount: Int = 0,
): OpenedVideoEncoder {
    val name = codecLookups.encoderFor(spec.codec, spec.encoder)
    requireJpegForRtp(name, spec, settings)
    // An Android encoder must list what a 10-bit spec needs (#274).
    DeviceEncoders.requireProfile(name, spec)
    // An Android encoder that takes only nv12 opens with nv12, and each frame converts to it (#304).
    val contextFormat = if (deviceFormat == null) DeviceEncoders.inputFormat(name, spec) else spec.pixelFormat
    // The pool of a VA-API encoder, which takes hardware frames only (#218).
    var frames: DeviceFrames? = null
    try {
        val context = openEncoder(name, threadCount) { context ->
            context.setVideo(
                settings.width, settings.height, contextFormat, settings.frameRate, settings.bitrateBps, settings.keyframeIntervalFrames,
            )
            colorValues(spec)?.let { color -> check0(context.setColor(color), "encoder colour") }
            spec.sampleAspectRatio?.let { ratio -> check0(context.setSampleAspectRatio(ratio), "encoder sample aspect ratio") }
            spec.hdr?.masteringDisplay?.toInts()?.let { (values, flags) ->
                check0(context.addMasteringDisplay(values, flags), "mastering display side data")
            }
            spec.hdr?.contentLight?.let { light -> check0(context.addContentLight(light), "content light side data") }
            // A 10-bit HEVC spec asks for Main10 (#274).
            impliedProfileOption(spec)?.let { (key, value) -> check0(context.setOption(key, value), "encoder profile") }
            keyframeOption(name)?.let { (key, value) -> check0(context.setOption(key, value), "encoder keyframes") }
            rtpOption(name)?.let { (key, value) -> check0(context.setOption(key, value), "encoder tables") }
            context.setOptions(spec.options)
            // After the caller's own flags, which this adds to.
            pass?.let { check0(context.setOption("flags", it.flag), "encoder pass") }
            pass?.statistics?.let { check0(context.setPassStatistics(it), "first pass statistics") }
            deviceFormat?.let { format -> check0(context.useVideoToolboxFrames(format), "encoder hardware frames") }
            val framesType = hardwareFramesType(name)
            spec.hardwareDevice?.takeIf { framesType == null }?.let { device ->
                context.useDevice(encoderDeviceType(name) ?: throw takesNoDevice(name, device), device)
            }
            framesType?.let { type ->
                val format = hardwareFramesFormat(spec.pixelFormat) ?: throw noHardwareFramesFormat(name, spec.pixelFormat)
                val pool = openDeviceFrames(type, spec.hardwareDevice, format, settings.width, settings.height)
                frames = pool
                context.useFrames(pool)
            }
        }
        return OpenedVideoEncoder(context, frames, name)
    } catch (failure: Throwable) {
        frames?.close()
        throw failure
    }
}

/** FFmpeg's RTP writer sends no JPEG that has Huffman tables of its own, because a receiver knows only the usual ones (#543). */
private fun MuxerBackend.rtpOption(encoder: String): Pair<String, String>? = if (name == RTSP && encoder == "mjpeg") "huffman" to "default" else null

/** Refuses the motion JPEG that the packets of RTP have no numbers for. FFmpeg sends no picture of it, or states another size, and goes on. */
private fun MuxerBackend.requireJpegForRtp(encoder: String, spec: VideoEncoderSpec, settings: VideoSettings) {
    if (name != RTSP || encoder != "mjpeg") return
    val reason = when {
        spec.pixelFormat.name !in RTP_JPEG_FORMATS -> "with half the colour in both directions, such as yuvj420p, and not ${spec.pixelFormat.name}"
        maxOf(settings.width, settings.height) > MOST_RTP_JPEG_PIXELS -> "of up to $MOST_RTP_JPEG_PIXELS pixels in each direction, and not ${settings.width}x${settings.height}"
        else -> return
    }
    throw FFmpegException(FFmpegError.InvalidArgument(0, "An RTSP server gets motion JPEG $reason"))
}

private val RTP_JPEG_FORMATS = setOf("yuvj420p", "yuv420p")

/** RTP states a side in one byte, in steps of 8 pixels (RFC 2435). */
private const val MOST_RTP_JPEG_PIXELS = 255 * 8

/** The colour that the encoder of [spec] opens with, or null when nobody states one. */
private fun MuxerBackend.colorValues(spec: VideoEncoderSpec): IntArray? {
    val color = spec.color?.encoderValues()
    val statedIn = RANGE_IS_STATED_IN[spec.codec] ?: return color
    // An MP4 states the range beside the primaries, the transfer and the matrix, and only when it has all of them.
    val hasPlace = name in statedIn && (name != "mp4" || color != null && color.take(RANGE_VALUE).all { it != UNSPECIFIED_VALUE })
    if (hasPlace || spec.pixelFormat.isRgb) return color
    // Grey becomes full range when the encoder opens, whatever is said here.
    return (color ?: ColorInfo().encoderValues()).also { it[RANGE_VALUE] = LIMITED_RANGE }
}

/** Where the range is in [encoderValues]. */
private const val RANGE_VALUE = 3

private const val LIMITED_RANGE = 1

/** What the three values before it are when nobody states them. */
private const val UNSPECIFIED_VALUE = 2

/** The files that state the range of a format that cannot state it by itself. A player takes any other one for limited (#564). */
private val RANGE_IS_STATED_IN = mapOf(CodecId.Mpeg4 to setOf("mp4", "matroska"), CodecId.Ffv1 to setOf("mp4", "matroska", "mxf"))

/** Opens the encoder of [spec], which [completed] filled in, in the first sample format it lists when the spec names none. */
internal fun MuxerBackend.openAudioEncoder(spec: AudioEncoderSpec, threadCount: Int = 0): OpenedAudioEncoder {
    var format = spec.sampleFormat
    val name = codecLookups.encoderFor(spec)
    val context = openEncoder(name, threadCount) { context ->
        if (format == SampleFormat.None) {
            format = context.firstSampleFormat ?: throw FFmpegException(
                FFmpegError.Internal(
                    "Encoder for '${spec.codec.name}' does not advertise sample formats; " +
                        "set AudioEncoderSpec.sampleFormat explicitly",
                ),
            )
        }
        context.setAudio(checkNotNull(spec.sampleRate), format, checkNotNull(spec.channels), checkNotNull(spec.bitrateBps))
        spec.channelLayoutMask?.let { mask -> check0(context.setChannelLayout(mask), "encoder channel layout") }
        spec.aacProfile?.let { check0(context.setOption("profile", it.number.toString()), "encoder profile") }
        // Without a family of its own, libopus writes the channels of 5.0 and 6.1 in the wrong places. The caller's option wins.
        if (name == "libopus" && spec.channels in 3..8) check0(context.setOption("mapping_family", "1"), "encoder channel mapping")
        context.setOptions(spec.options)
    }
    return OpenedAudioEncoder(context, format)
}

private fun EncoderContext.setOptions(options: Map<String, String>) {
    options.forEach { (key, value) -> check0(setOption(key, value), "av_opt_set ('$key')") }
}

/** Finds the encoder [name], gives it [threadCount] threads, runs [configure] on it and opens it. A failure on the way frees it. */
private inline fun MuxerBackend.openEncoder(name: String, threadCount: Int, configure: (EncoderContext) -> Unit): EncoderContext {
    // Typed, not Internal. A missing encoder is a condition a caller handles (fall back to
    // software, pick another codec, name the build), and `when (error)` can only reach it if the
    // kind survives.
    val context = newEncoder(name)
        ?: throw FFmpegException(FFmpegError.EncoderNotFound(0, "No encoder named '$name'." + encoderElsewhere(name)))
    try {
        // Before the caller's options, so that its own `threads` wins. A context has one thread by itself.
        check0(context.setOption("threads", threadCount.toString()), "encoder threads")
        configure(context)
        if (wantsGlobalHeader) context.setGlobalHeader()
        check0(context.open(), "avcodec_open2 (encoder)")
        return context
    } catch (failure: Throwable) {
        context.free()
        throw failure
    }
}
