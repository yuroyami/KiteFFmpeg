package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.DecoderOptions

/**
 * How the calls that read frames decode them (#514): [MediaSource.decodedFrames],
 * [MediaSource.decodeStreams], [MediaSource.extractFrame] and [openFrameExtractor], and the same calls
 * of [AsyncMediaSource].
 *
 * With several streams, [video], [hardwareDevice], [decoder] and [options] are for the video streams,
 * and every sound stream decodes as usual with [threadCount] threads. A call that reads one stream
 * applies [decoder] and [options] to it, also when it is sound.
 *
 * @throws IllegalArgumentException when [decoder] comes with [VideoDecoding.Hardware], because a name
 *   already says how the stream decodes, when [hardwareDevice] comes without it, and when [threadCount]
 *   is negative
 */
public class DecodeOptions @Throws(IllegalArgumentException::class) public constructor(
    /**
     * [VideoDecoding.Hardware] decodes on the hardware decoder of the platform, and in software when no
     * hardware decoder takes the stream, which a warning in the log then says. The frames can stay in the
     * memory of the device: [FrameInfo.isHardware] says so, and [Frame.downloadFromHardware] copies one
     * into main memory. The web has no hardware decoder here, so there it decodes in software.
     */
    public val video: VideoDecoding = VideoDecoding.Software,
    /** The one decoder to use, by name, or null for the usual one. It is refused unless it decodes the stream. */
    public val decoder: DecoderId? = null,
    /**
     * How many threads the decoder may use. 0 leaves it to the call: FFmpeg chooses for a flow and for a
     * [FrameExtractor], and [MediaSource.extractFrame] uses a few, which is quicker for one picture.
     */
    public val threadCount: Int = 0,
    /** Settings of the decoder, such as [DecoderOptions.skipFrame], or null for none. */
    public val options: DecoderOptions? = null,
    /**
     * The device of [VideoDecoding.Hardware] on a computer with several, as in [Transcoder.transcode]. A
     * device that does not open then fails the call instead of falling back. Null takes the default.
     */
    public val hardwareDevice: String? = null,
) {
    init {
        requireThreadCount(threadCount)
        require(decoder == null || video == VideoDecoding.Software) {
            "decoder '${decoder?.name}' already names how the stream decodes, so it cannot come with VideoDecoding.Hardware"
        }
        require(hardwareDevice == null || video == VideoDecoding.Hardware) {
            "hardwareDevice '$hardwareDevice' needs VideoDecoding.Hardware"
        }
    }

    override fun equals(other: Any?): Boolean =
        this === other || other is DecodeOptions &&
            video == other.video &&
            decoder == other.decoder &&
            threadCount == other.threadCount &&
            options == other.options &&
            hardwareDevice == other.hardwareDevice

    override fun hashCode(): Int {
        var result = video.hashCode()
        result = 31 * result + decoder.hashCode()
        result = 31 * result + threadCount
        result = 31 * result + options.hashCode()
        result = 31 * result + hardwareDevice.hashCode()
        return result
    }

    override fun toString(): String =
        "DecodeOptions(video=$video, decoder=$decoder, threadCount=$threadCount, options=$options, hardwareDevice=$hardwareDevice)"

    /** Returns a copy of this value with the given properties replaced. */
    @Throws(IllegalArgumentException::class)
    public fun copy(
        video: VideoDecoding = this.video,
        decoder: DecoderId? = this.decoder,
        threadCount: Int = this.threadCount,
        options: DecoderOptions? = this.options,
        hardwareDevice: String? = this.hardwareDevice,
    ): DecodeOptions = DecodeOptions(video, decoder, threadCount, options, hardwareDevice)
}

/** What these options say for [stream], which is decoded together with [all]. */
internal fun DecodeOptions.forOne(stream: StreamInfo, all: List<StreamInfo>): DecodeOptions =
    if (all.size == 1 || stream.type == MediaType.Video) this else DecodeOptions(threadCount = threadCount)

/** Opens a decoder for [stream] as [decode] says, with [threadCount] threads. */
@OptIn(KiteFFmpegLowLevelApi::class)
internal fun MediaSource.openDecoder(stream: StreamInfo, decode: DecodeOptions, threadCount: Int, corruptData: CorruptData): StreamDecoder =
    openByRoute(stream, decode) { route ->
        openDecoder(
            stream,
            threadCount,
            decoder = (route as? HardwareVideoRoute.Named)?.decoder ?: decode.decoder,
            options = decode.options,
            hardware = (route as? HardwareVideoRoute.Accel)?.accel,
            corruptData = corruptData,
            hardwareDevice = decode.hardwareDevice,
        )
    }
