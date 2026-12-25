package io.github.yuroyami.kiteffmpeg

internal actual fun layoutMaskOf(layout: String): Long = Internals.layoutMaskOf(layout)

internal actual fun channelMix(from: Long, to: Long): ByteArray = Internals.layoutMix(from, to)

@KiteFFmpegLowLevelApi
internal actual fun Packet.sceneParameter(kind: Int): ByteArray? = locked { Internals.packetSceneParameter(it, kind) }

internal actual fun soundFrame(planes: ByteArray, sampleCount: Int, sampleRate: Int, mask: Long, ptsMicros: Long): Frame {
    val token = Internals.frameAlloc()
    try {
        Internals.frameSetSampleCount(token, sampleCount)
        Internals.frameSetSampleRate(token, sampleRate)
        Internals.frameSetFormat(token, sampleFormatToAv(SampleFormat.FltP))
        check0(Internals.frameSetLayoutMask(token, mask), "av_channel_layout_from_mask")
        check0(Internals.frameGetBuffer(token, 0), "av_frame_get_buffer (audio)")
        check0(Internals.frameFillAudio(token, planes), "frame_fill_audio")
        Internals.frameSetPts(token, ptsMicros)
        return Frame(token, true, -1, MediaType.Audio, Rational.Microseconds)
    } catch (failure: Throwable) {
        Internals.frameFree(token)
        throw failure
    }
}
