package io.github.yuroyami.kiteffmpeg

/** A desktop JVM has no MediaCodec, so it has nothing to check. */
internal actual object DeviceEncoders {
    actual fun requireProfile(encoder: String, spec: VideoEncoderSpec): Unit = Unit

    actual fun inputFormat(encoder: String, spec: VideoEncoderSpec): PixelFormat = spec.pixelFormat
}
