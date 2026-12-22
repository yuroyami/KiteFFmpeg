package io.github.yuroyami.kiteffmpeg

/*
 * What the shared remux needs of a MediaSink beyond its public face, while each backend still has
 * its own sink.
 */

internal expect fun MediaSink.setSourceChapters(chapters: SourceChapters)
internal expect fun MediaSink.ensureHeaderWritten()
internal expect fun CopyStream.writeCopyPacket(packet: PacketHandle)
