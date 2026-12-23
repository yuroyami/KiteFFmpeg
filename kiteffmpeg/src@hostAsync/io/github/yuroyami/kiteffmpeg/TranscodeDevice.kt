package io.github.yuroyami.kiteffmpeg

/** The system this process runs on, which decides the hardware decoders and encoders worth a try. */
internal expect fun platformHardwareHost(): HardwareHost

/**
 * A pool of frames of the device type that FFmpeg names [type], whose pictures are [softwareFormat]
 * in main memory, on the [device] that FFmpeg knows by that name or on the default one for null.
 * Fails with [FFmpegError.Unsupported] when the device does not open.
 */
internal expect fun openDeviceFrames(type: String, device: String?, softwareFormat: PixelFormat, width: Int, height: Int): DeviceFrames

/**
 * The frames of a device transcode, or null when this system opens no VideoToolbox frame pool. Only
 * Apple systems try.
 */
internal fun openTranscodeFrames(softwareFormat: PixelFormat, width: Int, height: Int): DeviceFrames? {
    if (platformHardwareHost() != HardwareHost.Apple) return null
    return try {
        openDeviceFrames("videotoolbox", null, softwareFormat, width, height)
    } catch (_: FFmpegException) {
        null
    }
}
