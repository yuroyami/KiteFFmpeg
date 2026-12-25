package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DecoderOptions
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow

public actual class MediaSource private constructor() : AutoCloseable {
    public actual val streams: List<StreamInfo>
        get() = placeholderBackendUnavailable("Reading media streams")
    public actual val durationMicros: Long?
        get() = placeholderBackendUnavailable("Reading media duration")
    public actual val durationOrigin: DurationOrigin?
        get() = placeholderBackendUnavailable("Reading where the media duration came from")
    public actual val formatName: String
        get() = placeholderBackendUnavailable("Reading the media format")
    public actual val metadata: Map<String, String>
        get() = placeholderBackendUnavailable("Reading media metadata")
    public actual val chapters: List<Chapter>
        get() = placeholderBackendUnavailable("Reading media chapters")
    public actual val matroska: MatroskaSegment?
        get() = placeholderBackendUnavailable("Reading Matroska editions")
    public actual val programs: List<Program>
        get() = placeholderBackendUnavailable("Reading media programmes")
    public actual val unusedOpenOptions: List<String>
        get() = placeholderBackendUnavailable("Reading media open options")
    public actual val streamDivergences: List<StreamDivergence>
        // Nothing decodes here, so nothing was ever compared. Empty rather than a refusal: this is
        // "no disagreement observed", which is exactly true, and it matches corruptDataSkipped's
        // 0L on this backend rather than unusedOpenOptions' throw.
        get() = emptyList()

    internal actual fun noteDecoded(stream: StreamInfo, info: () -> FrameInfo) {}

    public actual val startTimeMicros: Long
        get() = placeholderBackendUnavailable("Reading media start time")
    public actual val bitrateBps: Long?
        get() = placeholderBackendUnavailable("Reading the container bit rate")
    public actual val isSeekable: Boolean
        get() = placeholderBackendUnavailable("Reading media seekability")
    public actual val primaryVideo: StreamInfo?
        get() = placeholderBackendUnavailable("Reading the primary video stream")
    public actual val primaryAudio: StreamInfo?
        get() = placeholderBackendUnavailable("Reading the primary audio stream")

    public actual fun decodedFrames(stream: StreamInfo, threadCount: Int): Flow<Frame> =
        placeholderBackendUnavailable("Decoding media frames")

    public actual fun decodeStreams(streams: List<StreamInfo>, threadCount: Int): Flow<Frame> =
        placeholderBackendUnavailable("Decoding media streams")

    @Deprecated("Kept for callers compiled before threadCount existed.", level = DeprecationLevel.HIDDEN)
    public actual fun decodedFrames(stream: StreamInfo): Flow<Frame> = decodedFrames(stream, 0)

    @Deprecated("Kept for callers compiled before threadCount existed.", level = DeprecationLevel.HIDDEN)
    public actual fun decodeStreams(streams: List<StreamInfo>): Flow<Frame> = decodeStreams(streams, 0)

    public actual fun decodedFrames(stream: StreamInfo, decode: DecodeOptions): Flow<Frame> = decodeStreams(listOf(stream), decode)

    public actual fun decodeStreams(streams: List<StreamInfo>, decode: DecodeOptions): Flow<Frame> =
        placeholderBackendUnavailable("Decoding media streams")

    @Deprecated("Kept for callers compiled before dispatcher existed.", level = DeprecationLevel.HIDDEN)
    public actual suspend fun seekMicros(micros: Long): Unit = seekMicros(micros, null)

    public actual suspend fun seekMicros(micros: Long, dispatcher: CoroutineDispatcher?): Unit =
        placeholderBackendUnavailable("Seeking media")

    @Deprecated("Kept for callers compiled before pick, decode and dispatcher existed.", level = DeprecationLevel.HIDDEN)
    public actual suspend fun extractFrame(atMicros: Long, stream: StreamInfo?): Frame =
        extractFrame(atMicros, stream, FramePick.AtOrAfter, DecodeOptions(), null)

    public actual suspend fun extractFrame(
        atMicros: Long,
        stream: StreamInfo?,
        pick: FramePick,
        decode: DecodeOptions,
        dispatcher: CoroutineDispatcher?,
    ): Frame =
        placeholderBackendUnavailable("Extracting a media frame")

    public actual fun openPacketReader(streams: List<StreamInfo>): PacketReader =
        placeholderBackendUnavailable("Opening a packet reader")

    public actual fun openDecoder(
        stream: StreamInfo,
        threadCount: Int,
        lowDelay: Boolean,
        decoder: DecoderId?,
        options: DecoderOptions?,
        hardware: HardwareAccel?,
        corruptData: CorruptData,
        hardwareDevice: String?,
    ): StreamDecoder = placeholderBackendUnavailable("Opening a stream decoder")

    @Deprecated("Kept for callers compiled before realTime existed.", level = DeprecationLevel.HIDDEN)
    public actual fun openSubtitleDecoder(stream: StreamInfo): SubtitleDecoder =
        placeholderBackendUnavailable("Opening a subtitle decoder")

    @Deprecated("Kept for callers compiled before characterSet existed.", level = DeprecationLevel.HIDDEN)
    public actual fun openSubtitleDecoder(stream: StreamInfo, realTime: Boolean): SubtitleDecoder =
        placeholderBackendUnavailable("Opening a subtitle decoder")

    public actual fun openSubtitleDecoder(stream: StreamInfo, realTime: Boolean, characterSet: String?): SubtitleDecoder =
        placeholderBackendUnavailable("Opening a subtitle decoder")

    public actual var corruptData: CorruptData = CorruptData.Skip

    public actual var corruptDataSkipped: Long = 0L
        internal set

    public actual fun pause(): Boolean = placeholderBackendUnavailable("Pausing a source")

    public actual fun resume(): Boolean = placeholderBackendUnavailable("Resuming a source")

    public actual fun interrupt(): Unit = Unit

    public actual val readState: ReadState get() = ReadState.Ready

    public actual val recoversFromCancel: Boolean get() = false

    public actual fun cancelRead(): Unit = Unit

    internal actual fun indexCount(streamIndex: Int): Int = placeholderBackendUnavailable("Reading the index")
    internal actual fun protectionInfo(streamIndex: Int): ByteArray? = placeholderBackendUnavailable("Reading the encryption")

    internal actual fun nextKeyframe(streamIndex: Int, from: Int, into: LongArray): Int = placeholderBackendUnavailable("Reading the index")

    internal actual fun readAt(position: Long, size: Int): ByteArray = placeholderBackendUnavailable("Reading the input")

    internal actual fun cutRead(): Unit = Unit

    internal actual fun releaseAtClose(release: () -> Unit): Unit = Unit

    actual override fun close(): Unit = Unit

    public actual companion object {
        public actual fun open(path: String): MediaSource =
            placeholderBackendUnavailable("Opening media")

        public actual fun open(
            path: String,
            options: Map<String, String>,
            interrupt: OpenInterrupt?,
        ): MediaSource = placeholderBackendUnavailable("Opening media")

        public actual fun open(
            io: MediaByteSource,
            options: Map<String, String>,
            interrupt: OpenInterrupt?,
            url: String?,
            mimeType: String?,
            nestedOpener: MediaByteOpener?,
        ): MediaSource = placeholderBackendUnavailable("Opening media")

        @Deprecated("Use the overload with url, mimeType and nestedOpener.", level = DeprecationLevel.HIDDEN)
        public actual fun open(
            io: MediaByteSource,
            options: Map<String, String>,
            interrupt: OpenInterrupt?,
        ): MediaSource = placeholderBackendUnavailable("Opening media")
    }
}
