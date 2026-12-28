package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.flow.Flow

public actual class MediaSink private constructor() : AutoCloseable {
    @Throws(FFmpegException::class)
    public actual fun addVideoEncoder(spec: VideoEncoderSpec): VideoEncoder =
        placeholderBackendUnavailable("Adding a video encoder")

    @Throws(FFmpegException::class)
    public actual fun addAudioEncoder(spec: AudioEncoderSpec): AudioEncoder =
        placeholderBackendUnavailable("Adding an audio encoder")

    @Throws(FFmpegException::class)
    public actual fun addAudioEncoder(spec: AudioEncoderSpec, like: FrameInfo): AudioEncoder =
        placeholderBackendUnavailable("Adding an audio encoder")

    @Throws(FFmpegException::class)
    public actual fun addCopyStream(
        source: MediaSource,
        stream: StreamInfo,
        atMicros: Long,
        containerId: Int?,
        bitstreamFilters: List<BitstreamFilter>,
    ): CopyStream = placeholderBackendUnavailable("Adding a copy stream")

    @Deprecated("Kept for callers compiled before bitstreamFilters existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class)
    public actual fun addCopyStream(source: MediaSource, stream: StreamInfo, atMicros: Long, containerId: Int?): CopyStream =
        placeholderBackendUnavailable("Adding a copy stream")

    @Deprecated("Kept for callers compiled before atMicros and containerId existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class)
    public actual fun addCopyStream(source: MediaSource, stream: StreamInfo): CopyStream =
        placeholderBackendUnavailable("Adding a copy stream")

    @KiteFFmpegLowLevelApi
    @Throws(FFmpegException::class)
    public actual fun addPacketStream(
        codec: CodecId,
        codecExtradata: ByteArray?,
        video: VideoStreamInfo?,
        audio: AudioStreamInfo?,
        timeBase: Rational,
        streamIndex: Int,
        language: String?,
        title: String?,
        disposition: Disposition?,
    ): CopyStream = placeholderBackendUnavailable("Adding a packet stream")

    @Deprecated("Kept for callers compiled before language, title and disposition existed.", level = DeprecationLevel.HIDDEN)
    @KiteFFmpegLowLevelApi
    @Throws(FFmpegException::class)
    public actual fun addPacketStream(
        codec: CodecId,
        codecExtradata: ByteArray?,
        video: VideoStreamInfo?,
        audio: AudioStreamInfo?,
        timeBase: Rational,
        streamIndex: Int,
    ): CopyStream = placeholderBackendUnavailable("Adding a packet stream")

    @Throws(FFmpegException::class)
    public actual fun setMetadata(metadata: Map<String, String>): Unit =
        placeholderBackendUnavailable("Setting output metadata")

    @Throws(FFmpegException::class)
    public actual fun setChapters(chapters: List<Chapter>): Unit =
        placeholderBackendUnavailable("Setting output chapters")

    @Throws(FFmpegException::class)
    public actual fun addCoverPicture(image: ByteArray): Unit =
        placeholderBackendUnavailable("Adding a cover picture")

    @Throws(FFmpegException::class)
    public actual fun addAttachment(name: String, mimeType: String, bytes: ByteArray): Unit =
        placeholderBackendUnavailable("Adding an attachment")

    actual override fun close(): Unit = Unit

    @Throws(FFmpegException::class)
    public actual fun discard(): Unit = Unit

    public actual companion object {
        @Throws(FFmpegException::class)
        public actual fun open(path: String, format: String?, options: Map<String, String>): MediaSink =
            placeholderBackendUnavailable("Opening a media sink")

        @Throws(FFmpegException::class)
        public actual fun open(sink: MediaByteSink, format: String, options: Map<String, String>): MediaSink =
            sink.closedOnFailure { placeholderBackendUnavailable("Opening a media sink") }

        @Throws(FFmpegException::class)
        public actual fun openStream(folder: String, stream: SegmentedStream): MediaSink = placeholderBackendUnavailable("Opening a media sink")

        @Throws(FFmpegException::class)
        public actual fun openStream(files: MediaFileSink, stream: SegmentedStream): MediaSink = placeholderBackendUnavailable("Opening a media sink")
    }
}

public actual class CopyStream private constructor() {
    public actual val adjustedTimestamps: Long get() = placeholderBackendUnavailable("Reading a copy stream")

    @KiteFFmpegLowLevelApi
    public actual fun write(packet: Packet): Unit = placeholderBackendUnavailable("Writing a packet")
}

public actual class VideoEncoder private constructor() : AutoCloseable {
    public actual suspend fun drive(
        input: Flow<Frame>,
        onProgress: ((framesEncoded: Long) -> Unit)?,
        progressEveryNFrames: Int,
    ): Unit = placeholderBackendUnavailable("Encoding video")

    public actual fun encode(frame: Frame) {
        frame.close()
        placeholderBackendUnavailable("Encoding video")
    }

    public actual fun encode(frame: Frame, keyframe: Boolean): Unit = encode(frame)

    public actual fun finish(): Unit = placeholderBackendUnavailable("Encoding video")

    actual override fun close(): Unit = Unit
}

public actual class AudioEncoder private constructor() : AutoCloseable {
    public actual val frameSize: Int
        get() = placeholderBackendUnavailable("Reading an audio encoder frame size")
    public actual val sampleFormat: SampleFormat
        get() = placeholderBackendUnavailable("Reading an audio encoder sample format")
    public actual val sampleRate: Int
        get() = placeholderBackendUnavailable("Reading an audio encoder sample rate")
    public actual val channels: Int
        get() = placeholderBackendUnavailable("Reading an audio encoder channel count")
    public actual val channelLayoutMask: Long?
        get() = placeholderBackendUnavailable("Reading an audio encoder channel layout")

    public actual suspend fun drive(input: Flow<Frame>): Unit =
        placeholderBackendUnavailable("Encoding audio")

    public actual fun encode(frame: Frame) {
        frame.close()
        placeholderBackendUnavailable("Encoding audio")
    }

    public actual fun finish(): Unit = placeholderBackendUnavailable("Encoding audio")

    actual override fun close(): Unit = Unit
}

/** The run that would open it is refused before. */
internal actual fun outputAt(path: String, format: String?, options: Map<String, String>): OutputEnd =
    OutputEnd(path, opener = { MediaSink.open(path, format, options) }, format = format, options = options)
