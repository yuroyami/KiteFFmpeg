package io.github.yuroyami.kiteffmpeg

internal actual fun MediaSink.keepRunningTime(): Unit = keepInputTimes()

@OptIn(KiteFFmpegLowLevelApi::class)
internal actual fun MediaSink.addEncodedStream(encoder: PacketEncoder): CopyStream = encoder.describeIn(this)

internal actual fun CopyStream.startsInside(codec: CodecId): Unit = leavesPriming(codec)

internal actual val MediaSink.finishedBytes: Long? get() = finishedSize
