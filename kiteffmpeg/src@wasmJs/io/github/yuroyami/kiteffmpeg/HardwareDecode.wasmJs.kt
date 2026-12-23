package io.github.yuroyami.kiteffmpeg

internal actual fun platformVideoRoutes(stream: StreamInfo, device: String?): List<HardwareVideoRoute> {
    if (device == null) return emptyList()
    throw FFmpegException(FFmpegError.Unsupported(0, "The web build decodes in software, so hardwareDevice '$device' cannot be honoured."))
}
