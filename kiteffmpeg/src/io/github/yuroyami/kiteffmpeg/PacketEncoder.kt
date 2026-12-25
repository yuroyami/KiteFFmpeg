package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.Flow

/**
 * One encoder that hands its packets to the caller instead of a [MediaSink], for a program that sends them over its own
 * protocol or writes one encode to two places.
 *
 * [stream] describes what comes out, with the setup bytes of the codec. [StreamDecoder.open] and
 * [MediaSink.addPacketStream] take its parts, so one encode can feed two sinks:
 *
 * ```kotlin
 * @OptIn(KiteFFmpegLowLevelApi::class)
 * suspend fun encodeOnce(spec: VideoEncoderSpec, frames: Flow<Frame>, outputs: List<MediaSink>) {
 *     PacketEncoder.open(spec).use { encoder ->
 *         val made = encoder.stream
 *         val tracks = outputs.map { it.addPacketStream(made.codec, made.codecExtradata, made.video, made.audio, made.timeBase) }
 *         encoder.packets(frames).collect { packet -> packet.use { tracks.forEach { track -> track.write(it) } } }
 *     }
 * }
 * ```
 *
 * The packets keep the times of the frames, so the packets of a sound encoder and of a picture encoder fit together.
 * A frame without a time follows the one before it, and the first one is at zero. Most encoders of sound put some samples of
 * their own in front, [AudioStreamInfo.initialPaddingSamples], so the first packet of a sound lies before its first frame.
 *
 * Each packet is the caller's, who closes it. A call that fails closes the packets that it has made and not handed over.
 * Calls from several threads take turns.
 */
@KiteFFmpegLowLevelApi
public expect class PacketEncoder : AutoCloseable {
    /**
     * What the packets hold. Its [StreamInfo.timeBase] is theirs, and its [StreamInfo.codecExtradata] has the setup bytes of
     * the codec, or null for a codec that has none, or whose packets carry them.
     */
    public val stream: StreamInfo

    /**
     * Encodes one [frame] and returns the packets that are ready, which are often those of frames before it, or none.
     * Closes [frame]. A picture has the size of [stream], and its pixel format is converted. Sound of any length, rate and
     * format is converted and cut as [AudioEncoder.encode] does.
     *
     * With [keyframe] true the picture becomes a keyframe that a decoder can start from, as when a viewer joins.
     *
     * @throws FFmpegException with [FFmpegError.Unsupported] when the encoder takes no request for a keyframe
     * @throws IllegalArgumentException when [keyframe] is asked of a sound encoder
     * @throws IllegalStateException after [finish] or [close]
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public fun encode(frame: Frame, keyframe: Boolean = false): List<Packet>

    /**
     * Returns the packets of everything that the encoder still holds. It takes no more frames then, and a second call returns
     * none. The last packet of FLAC has no bytes: it carries the header of the finished stream, for a container.
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    public fun finish(): List<Packet>

    /**
     * Encodes [frames] as they are collected, and [finish]es behind the last one. The flow can be collected once, and the
     * encoding runs where the collector does. The collector closes the packets that it gets.
     */
    public fun packets(frames: Flow<Frame>): Flow<Packet>

    /**
     * Gives the encoder another bit rate from the next frame on, as a live stream needs it when the connection gets worse.
     * The options `maxrate` and `bufsize` of the spec change by the same factor.
     *
     * `aac` keeps the range of tones that it was opened with, so open it with the highest rate that you want to reach. It never
     * goes much below a quarter of that, and it takes 8 kbit/s for each channel at least.
     *
     * The encoders `aac` and `*_nvenc` do this, and `libx264` when it was opened with `maxrate` and `bufsize`.
     *
     * @throws FFmpegException with [FFmpegError.Unsupported] when the encoder keeps the rate that it was opened with, and with
     *   [FFmpegError.InvalidArgument] for a rate that it cannot take
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, IllegalStateException::class)
    public fun setBitrate(bitrateBps: Long)

    /** Frees the encoder. What it still holds is lost, so call [finish] first. A second call does nothing. */
    override fun close()

    /** Whether [encode] takes a request for a keyframe. */
    internal val placesKeyframes: Boolean

    public companion object {
        /**
         * Opens an encoder of pictures. [spec] needs a size and a frame rate, as [MediaSink.addVideoEncoder] does.
         *
         * @param headersInPackets true puts the setup bytes of the codec into the packets of the keyframes, as MPEG-TS and
         *        RTP want H.264 and HEVC, and leaves [StreamInfo.codecExtradata] null. An encoder that cannot does what it did.
         */
        @Throws(FFmpegException::class)
        public fun open(spec: VideoEncoderSpec, headersInPackets: Boolean = false): PacketEncoder

        /** Opens an encoder of sound. [spec] needs what [MediaSink.addAudioEncoder] needs. */
        @Throws(FFmpegException::class)
        public fun open(spec: AudioEncoderSpec): PacketEncoder
    }
}
