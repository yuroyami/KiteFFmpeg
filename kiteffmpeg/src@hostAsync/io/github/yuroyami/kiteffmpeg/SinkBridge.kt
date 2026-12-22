package io.github.yuroyami.kiteffmpeg

/*
 * What the shared remux and transcode need of a MediaSink beyond its public face, while each backend still has
 * its own sink.
 */

internal expect fun MediaSink.setSourceChapters(chapters: SourceChapters)
internal expect fun MediaSink.ensureHeaderWritten()
internal expect fun CopyStream.writeCopyPacket(packet: PacketHandle)

internal expect fun MediaSink.addDeviceVideoEncoder(spec: VideoEncoderSpec, softwareFormat: PixelFormat): VideoEncoder
internal expect fun MediaSink.inheritOrientation(encoder: VideoEncoder, source: MediaSource, stream: StreamInfo)
internal expect fun MediaSink.addSubtitleConversion(source: MediaSource, stream: StreamInfo, codec: CodecId): SubtitleConversion
internal expect val CopyStream.sourceIndex: Int
internal expect val VideoEncoder.core: EncoderCore
internal expect val AudioEncoder.core: EncoderCore

internal expect class EncoderCore {
    var framesEncoded: Long
        private set
    val outputMicros: Long
    fun encode(handle: PacketHandle, frame: Frame)
    fun finish(handle: PacketHandle)
}

internal expect class SubtitleConversion : AutoCloseable {
    fun convert(handle: PacketHandle)
    override fun close()
}
