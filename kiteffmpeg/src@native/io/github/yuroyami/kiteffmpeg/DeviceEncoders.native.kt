package io.github.yuroyami.kiteffmpeg

/** Native FFmpeg asks the device's encoder itself when it opens one, and no Android system service is in reach. */
internal actual object DeviceEncoders {
    actual fun requireProfile(encoder: String, spec: VideoEncoderSpec): Unit = Unit
    actual fun inputFormat(encoder: String, spec: VideoEncoderSpec): PixelFormat = spec.pixelFormat
}
