package io.github.yuroyami.kiteffmpeg

internal actual fun requireCompatibleFFmpeg(): Unit = Internals.requireCompatible()

internal actual fun MediaSource.seekOrRewindMicros(micros: Long): Boolean = seekOrRewind(micros)

internal actual suspend fun MediaSource.demux(
    decode: List<StreamInfo>,
    copy: List<StreamInfo>,
    hardwareVideo: Boolean,
    hardwareDevice: String?,
    threadCount: Int,
    onDecoding: (Int) -> Unit,
    onFrame: suspend (Frame) -> Unit,
    onPacket: (PacketHandle, StreamInfo) -> Unit,
): Unit = demuxRouted(decode, copy, onFrame, onPacket, hardwareVideo, hardwareDevice, threadCount, mendsClock = true, fillsTimes = copy.copiesPictures, onDecoding = onDecoding)
