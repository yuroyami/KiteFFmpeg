package io.github.yuroyami.kiteffmpeg

/** What the device's own encoders list, where FFmpeg cannot ask before it opens one (#274). */
internal expect object DeviceEncoders {
    /**
     * Refuses [spec] with [FFmpegError.EncoderProfileUnsupported] when the device encoder behind
     * [encoder] does not list what the spec needs. Only Android checks anything.
     */
    fun requireProfile(encoder: String, spec: VideoEncoderSpec)

    /**
     * The pixel format that the encoder context of [encoder] opens with for [spec]. It is the spec's
     * format, except on Android, where a device encoder that takes only `nv12` gets `nv12` (#304).
     */
    fun inputFormat(encoder: String, spec: VideoEncoderSpec): PixelFormat
}
