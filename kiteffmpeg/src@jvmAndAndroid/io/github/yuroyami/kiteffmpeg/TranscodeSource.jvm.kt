package io.github.yuroyami.kiteffmpeg

internal actual fun requireCompatibleFFmpeg(): Unit = Internals.requireCompatible()

internal actual fun MediaSource.seekOrRewindMicros(micros: Long, reference: Int): Boolean = seekOrRewind(micros, reference)

internal actual fun MediaSource.fillTimes(): Unit = generatePts()

internal actual val MediaSource.refusedStreams: Set<Int> get() = refused

internal actual var MediaSource.soundLayouts: LatestSoundLayouts?
    get() = layoutsAtStart
    set(value) {
        layoutsAtStart = value
    }

internal actual suspend fun MediaSource.lookAhead(isDone: (PacketHandle, StreamInfo) -> Boolean): Unit = readEarly(isDone)

internal actual suspend fun MediaSource.demux(
    decode: List<StreamInfo>,
    copy: List<StreamInfo>,
    how: DecodeOptions,
    neededUntil: Long,
    onDecoding: (PacketHandle, StreamInfo) -> Unit,
    onFrame: suspend (Frame) -> Unit,
    onPacket: suspend (PacketHandle, StreamInfo) -> Unit,
): Unit = demuxRouted(decode, copy, onFrame, onPacket, how, mendsClock = true, fillsTimes = copy.copiesPictures, neededUntil = neededUntil, onDecoding = onDecoding)
