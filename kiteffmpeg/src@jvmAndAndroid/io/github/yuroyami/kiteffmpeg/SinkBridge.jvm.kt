package io.github.yuroyami.kiteffmpeg

// Each body calls the member of the same name.
internal actual fun MediaSink.setSourceChapters(chapters: SourceChapters): Unit = setSourceChapters(chapters)
internal actual fun MediaSink.ensureHeaderWritten(): Unit = ensureHeaderWritten()
internal actual fun CopyStream.writeCopyPacket(packet: PacketHandle): Unit = writeCopyPacket(packet)
internal actual fun MediaSink.addDeviceVideoEncoder(spec: VideoEncoderSpec, softwareFormat: PixelFormat): VideoEncoder =
    addDeviceVideoEncoder(spec, softwareFormat)
internal actual fun MediaSink.inheritOrientation(encoder: VideoEncoder, source: MediaSource, stream: StreamInfo): Unit =
    inheritOrientation(encoder, source, stream)
internal actual fun MediaSink.addSubtitleConversion(source: MediaSource, stream: StreamInfo, codec: CodecId): SubtitleConversion =
    addSubtitleConversion(source, stream, codec)
internal actual val CopyStream.sourceIndex: Int get() = sourceIndex
internal actual val VideoEncoder.core: EncoderCore get() = core
internal actual val AudioEncoder.core: EncoderCore get() = core
