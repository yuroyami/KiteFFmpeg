package io.github.yuroyami.kiteffmpeg

// Each body calls the member of the same name.
internal actual fun MediaSink.setSourceChapters(chapters: SourceChapters): Unit = setSourceChapters(chapters)
internal actual fun MediaSink.ensureHeaderWritten(): Unit = ensureHeaderWritten()
internal actual fun CopyStream.writeCopyPacket(packet: PacketHandle): Unit = writeCopyPacket(packet)
