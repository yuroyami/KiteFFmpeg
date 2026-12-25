package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.Flow

@KiteFFmpegLowLevelApi
public actual class PacketEncoder private constructor() : AutoCloseable {
    public actual val stream: StreamInfo get() = placeholderBackendUnavailable("Reading a packet encoder")

    public actual fun encode(frame: Frame, keyframe: Boolean): List<Packet> {
        frame.close()
        placeholderBackendUnavailable("Encoding packets")
    }

    public actual fun finish(): List<Packet> = placeholderBackendUnavailable("Encoding packets")
    public actual fun packets(frames: Flow<Frame>): Flow<Packet> = placeholderBackendUnavailable("Encoding packets")
    public actual fun setBitrate(bitrateBps: Long): Unit = placeholderBackendUnavailable("Encoding packets")
    internal actual val placesKeyframes: Boolean get() = false
    actual override fun close(): Unit = Unit

    public actual companion object {
        @Throws(FFmpegException::class)
        public actual fun open(spec: VideoEncoderSpec, headersInPackets: Boolean): PacketEncoder =
            placeholderBackendUnavailable("Opening a packet encoder")

        @Throws(FFmpegException::class)
        public actual fun open(spec: AudioEncoderSpec): PacketEncoder = placeholderBackendUnavailable("Opening a packet encoder")
    }
}
