package io.github.yuroyami.kiteffmpeg

internal actual fun MediaSink.keepRunningTime(): Unit = placeholderBackendUnavailable("Writing a file")

@OptIn(KiteFFmpegLowLevelApi::class)
internal actual fun MediaSink.addEncodedStream(encoder: PacketEncoder): CopyStream = placeholderBackendUnavailable("Writing a file")

internal actual fun CopyStream.startsInside(codec: CodecId): Unit = placeholderBackendUnavailable("Writing a file")

internal actual val MediaSink.finishedBytes: Long? get() = null
