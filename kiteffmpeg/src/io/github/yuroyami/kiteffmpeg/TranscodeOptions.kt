package io.github.yuroyami.kiteffmpeg

import io.github.yuroyami.kiteffmpeg.dsl.AudioStep
import io.github.yuroyami.kiteffmpeg.dsl.FilterChain
import io.github.yuroyami.kiteffmpeg.dsl.VideoStep
import kotlinx.coroutines.CoroutineDispatcher

/**
 * What a [Transcoder.transcode] writes into its output, and how. The input and the output themselves are a
 * [MediaInput] and a [MediaOutput].
 *
 * ```kotlin
 * val options = TranscodeOptions(
 *     spec = VideoEncoderSpec(CodecId.H264, maxSize = VideoSize(1280, 720)),
 *     videoFilter = videoFilters { fps(Rational.Fps30) },
 *     audioCopy = true,
 * )
 * Transcoder.transcode(MediaInput.path("in.mp4"), MediaOutput.path("out.mp4"), options)
 * ```
 *
 * At least one of [spec], [videoCopy], [audioSpec], [audioCopy], [subtitleCopy] and [subtitleCodec] has to ask
 * for a stream. [Transcoder.transcode] checks that the settings go together.
 */
public class TranscodeOptions(
    /**
     * How to encode the video. Null (with [videoCopy] false) gives audio-only output and drops any input video.
     * When set but the input has no video stream, this throws. A spec that names only the codec keeps the size
     * and the frame rate of the source, and [VideoEncoderSpec.maxSize] limits the size. The video is written at
     * a constant [VideoEncoderSpec.frameRate]: frames are dropped or repeated against the input timeline the
     * way FFmpeg's `fps` filter does, so a rate change keeps the duration and never the speed. The colour,
     * pixel shape and HDR metadata the spec leaves null are copied from the first frame the encoder receives,
     * after [videoFilter], so a filter that changes them decides what the output declares. Only what that frame
     * declares is copied, never a guess. To read that frame the transcode opens the input a second time and
     * decodes until the frame comes out; a spec that sets all three skips that. A pipe, a descriptor and a live
     * input, such as `rtsp://` or `udp://`, are opened once: there they are what the stream declares, and a black
     * picture tells what the filter changes. On Linux and Windows, an H.264,
     * HEVC or AV1 spec with no [VideoEncoderSpec.encoder] tries the hardware encoders of the system in a fixed
     * order and keeps the first that opens: NVENC, AMF, Media Foundation on the GPU and Media Foundation in
     * software on Windows, NVENC and VA-API on Linux. When none opens, or when a named encoder does not open,
     * the transcode fails with [FFmpegError.EncoderUnavailable]. [TranscodeProgress.videoEncoder] reports the
     * encoder that opened.
     */
    public val spec: VideoEncoderSpec? = null,
    /**
     * The filters of the video stream, as [io.github.yuroyami.kiteffmpeg.dsl.videoFilters] builds them. Null
     * passes decoded frames straight into the encoder. Requires [spec].
     * [filterClock] says where the times inside a filter count from.
     */
    public val videoFilter: FilterChain<VideoStep>? = null,
    /**
     * Stream-copies the video instead of re-encoding (`-c:v copy`): bit-exact and near-free. Combine it with
     * [audioSpec] to keep the video and re-encode only the audio. Mutually exclusive with [spec]/[videoFilter].
     * Trimming a copied video stream is keyframe-snapped, not frame-exact.
     */
    public val videoCopy: Boolean = false,
    /**
     * How to encode the audio. Null (with [audioCopy] false) drops audio. When set but the input has no audio
     * stream, the output is silently video-only. A spec that names only the codec keeps the sample rate, the
     * channels and the depth of the source, as near as the encoder takes them.
     */
    public val audioSpec: AudioEncoderSpec? = null,
    /**
     * The filters of the audio stream, as [io.github.yuroyami.kiteffmpeg.dsl.audioFilters] builds them. Null
     * means plain resample and reformat to what the encoder needs.
     */
    public val audioFilter: FilterChain<AudioStep>? = null,
    /**
     * Stream-copies the audio instead of re-encoding (`-c:a copy`): bit-exact, near-free. Mutually exclusive
     * with [audioSpec]/[audioFilter].
     */
    public val audioCopy: Boolean = false,
    /**
     * Stream-copies every subtitle stream into the output. Works for subtitle codecs the output container
     * accepts (mkv: almost all; mp4: mov_text). Otherwise the muxer raises a typed error.
     */
    public val subtitleCopy: Boolean = false,
    /**
     * Converts every subtitle stream to this codec instead of copying it, such as [CodecId.MovText], the one
     * text codec MP4 stores. A text subtitle converts to any text codec this build encodes. An image subtitle,
     * such as a DVD or Blu-ray track, cannot become text, and the transcode fails with a typed error. Mutually
     * exclusive with [subtitleCopy].
     */
    public val subtitleCodec: CodecId? = null,
    /**
     * The trim start in microseconds, a position in the input relative to the start of the content (see
     * [MediaSource.startTimeMicros]). Re-encoded video keeps the frames that start at or after it, and
     * re-encoded audio keeps the samples from it on. Copied streams keep whole packets: copied video from the
     * keyframe at or before it, without the pictures that show before that keyframe, and copied audio and
     * subtitles from the first packet at or after it. The output starts at zero where its media starts to show, and
     * one of subtitles alone at the trim start.
     */
    public val startMicros: Long = 0L,
    /**
     * The trim end in microseconds, a position in the input on the same scale. Re-encoded streams exclude it: video keeps the
     * frames that start before it, and audio is cut to the sample, the way FFmpeg's `atrim` filter cuts it, so
     * a window from 1 s to 2 s holds exactly one second. Copied streams drop the packets whose decode time is
     * at or after it. Each stream ends at its own end, and the read stops once all of them have. The trim selects decoded input before any
     * filter runs, so a filter that moves time, such as `setpts=2*PTS` or `atempo=0.5`, makes the output longer
     * or shorter than the selection, and every frame the filter makes from the selection is encoded.
     */
    public val endMicros: Long = Long.MAX_VALUE,
    /**
     * Container tags that add to the ones of the input or replace them (`title`, `artist`, …). An empty value
     * removes a tag. The tags of the input travel, except the ones that describe the old file, such as
     * `creation_time`. A track that is encoded again keeps its language, title, other tags and disposition too,
     * unless its spec sets them.
     */
    public val metadata: Map<String, String> = emptyMap(),
    /**
     * [VideoDecoding.Hardware] decodes the input video on the platform's hardware decoder, where one takes the
     * stream, and falls back to software otherwise. The default decodes on the CPU (#273).
     */
    public val videoDecoding: VideoDecoding = VideoDecoding.Software,
    /**
     * The input streams to write, by [StreamInfo.index], as in [Remuxer.remux]. Null writes the video that
     * [MediaSource.primaryVideo] picks, the one sound track that [MediaSource.primaryAudio] picks, and every
     * subtitle: a second language, a second camera and the fonts attached to a film are then left out. With
     * several sound tracks named, each gets its own encoder with [audioSpec], or its own copy. A cover picture,
     * an attachment or a data track is copied. The video is always the first stream of the output, and the
     * others follow by kind. A stream that no other setting says how to write, or a second video, is refused
     * with [FFmpegError.InvalidArgument].
     */
    public val streamIndices: List<Int>? = null,
    /**
     * What happens to damaged input. [CorruptData.Skip] leaves out what does not decode, encodes what the
     * decoder repaired, and counts both in [TranscodeProgress.corruptDataSkipped]. With [CorruptData.Fail] the
     * first damage ends the transcode with [FFmpegError.InvalidData]. Under either, an encoded stream of which
     * nothing decodes ends it with that error.
     */
    public val corruptData: CorruptData = CorruptData.Skip,
    /**
     * How often the video is encoded. With 2, a first pass over the whole input measures it and writes nothing,
     * and the second one spends [VideoEncoderSpec.bitrateBps] where the pictures need it. A file of a given
     * size then looks better, for about twice the time or more. The progress counts both passes. The input has
     * to open twice, so a descriptor or a pipe is refused. libvpx and FFmpeg's own MPEG-4 and MPEG-2 encoders
     * have a second pass. An encoder without one, such as a hardware encoder, is refused with
     * [FFmpegError.Unsupported] before there is an output.
     */
    public val passes: Int = 1,
    /**
     * Times in the output, in microseconds from its start, that get a keyframe: the first output frame at or
     * after each one. The others stay where [VideoEncoderSpec.keyframeIntervalFrames] puts them. An encoder
     * that cannot place one, such as Android's MediaCodec encoders, is refused with [FFmpegError.Unsupported]
     * before there is an output.
     */
    public val keyframesAtMicros: List<Long> = emptyList(),
    /**
     * Whether an output with sound and no video keeps the cover picture of the source, as
     * [MediaSink.addCoverPicture] writes one. A source without a cover, a container that holds none and a
     * picture that is neither a JPEG nor a PNG give an output without one, and no error. An output with [spec],
     * [videoCopy] or [streamIndices] follows those instead.
     */
    public val keepCover: Boolean = true,
    /**
     * The device that [VideoDecoding.Hardware] decodes on, on a computer with several: a render node such as
     * `/dev/dri/renderD129` for VA-API, or a number such as `1` for NVDEC and Direct3D 11. A device that does
     * not open fails the call with [FFmpegError.Unsupported], and no other decoder is tried. Null tries the
     * devices of the system. The encoder has [VideoEncoderSpec.hardwareDevice].
     */
    public val hardwareDevice: String? = null,
    /**
     * How many threads each decoder and each encoder may use. 0 lets FFmpeg choose, which is usually the core
     * count, so a transcode takes the whole machine. Give a job in the background 1 or 2. `"threads"` in
     * [VideoEncoderSpec.options] or [AudioEncoderSpec.options] wins for that encoder.
     */
    public val threadCount: Int = 0,
    /**
     * Which picture [videoFilter] sees when the source is turned, as a portrait clip of a phone is.
     * [Orientation.Upright] turns the picture first, as the `ffmpeg` command does, also when there is no
     * filter. The default filters the picture as it is stored. A copied video always keeps the turn of its
     * source.
     */
    public val orientation: Orientation = Orientation.Stored,
    /**
     * The character set of text subtitles that are not UTF-8, for [subtitleCodec], which it requires. It names
     * what [MediaSource.openSubtitleDecoder] takes, and fails the same way.
     */
    public val subtitleCharacterSet: String? = null,
    /**
     * Where the blocking work runs. Null runs it on `Dispatchers.IO`, the pool for blocking calls. Pass your
     * own to choose the threads that the calls run on, for example `Dispatchers.IO.limitedParallelism(2)` to
     * cap how many transcodes run at once. The threads of FFmpeg's codecs are apart from it, and [threadCount]
     * sets those.
     */
    public val dispatcher: CoroutineDispatcher? = null,
    /**
     * Where the times inside [videoFilter] and [audioFilter] count from, such as the start of a fade.
     * [FilterClock.Content] counts from the start of the content, as [startMicros] does. [FilterClock.Cut] counts
     * from [startMicros].
     */
    public val filterClock: FilterClock = FilterClock.Content,
) {
    @Deprecated("Kept for binaries that were compiled against an older version.", level = DeprecationLevel.HIDDEN)
    public constructor(
        spec: VideoEncoderSpec? = null,
        videoFilter: FilterChain<VideoStep>? = null,
        videoCopy: Boolean = false,
        audioSpec: AudioEncoderSpec? = null,
        audioFilter: FilterChain<AudioStep>? = null,
        audioCopy: Boolean = false,
        subtitleCopy: Boolean = false,
        subtitleCodec: CodecId? = null,
        startMicros: Long = 0L,
        endMicros: Long = Long.MAX_VALUE,
        metadata: Map<String, String> = emptyMap(),
        videoDecoding: VideoDecoding = VideoDecoding.Software,
        streamIndices: List<Int>? = null,
        corruptData: CorruptData = CorruptData.Skip,
        passes: Int = 1,
        keyframesAtMicros: List<Long> = emptyList(),
        keepCover: Boolean = true,
        hardwareDevice: String? = null,
        threadCount: Int = 0,
        orientation: Orientation = Orientation.Stored,
        subtitleCharacterSet: String? = null,
        dispatcher: CoroutineDispatcher? = null,
    ) : this(
        spec, videoFilter, videoCopy, audioSpec, audioFilter, audioCopy, subtitleCopy, subtitleCodec,
        startMicros, endMicros, metadata, videoDecoding, streamIndices, corruptData, passes, keyframesAtMicros,
        keepCover, hardwareDevice, threadCount, orientation, subtitleCharacterSet, dispatcher, FilterClock.Content,
    )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TranscodeOptions) return false
        return spec == other.spec &&
            videoFilter == other.videoFilter &&
            videoCopy == other.videoCopy &&
            audioSpec == other.audioSpec &&
            audioFilter == other.audioFilter &&
            audioCopy == other.audioCopy &&
            subtitleCopy == other.subtitleCopy &&
            subtitleCodec == other.subtitleCodec &&
            startMicros == other.startMicros &&
            endMicros == other.endMicros &&
            metadata == other.metadata &&
            videoDecoding == other.videoDecoding &&
            streamIndices == other.streamIndices &&
            corruptData == other.corruptData &&
            passes == other.passes &&
            keyframesAtMicros == other.keyframesAtMicros &&
            keepCover == other.keepCover &&
            hardwareDevice == other.hardwareDevice &&
            threadCount == other.threadCount &&
            orientation == other.orientation &&
            subtitleCharacterSet == other.subtitleCharacterSet &&
            dispatcher == other.dispatcher &&
            filterClock == other.filterClock
    }

    override fun hashCode(): Int {
        var result = spec.hashCode()
        result = 31 * result + videoFilter.hashCode()
        result = 31 * result + videoCopy.hashCode()
        result = 31 * result + audioSpec.hashCode()
        result = 31 * result + audioFilter.hashCode()
        result = 31 * result + audioCopy.hashCode()
        result = 31 * result + subtitleCopy.hashCode()
        result = 31 * result + subtitleCodec.hashCode()
        result = 31 * result + startMicros.hashCode()
        result = 31 * result + endMicros.hashCode()
        result = 31 * result + metadata.hashCode()
        result = 31 * result + videoDecoding.hashCode()
        result = 31 * result + streamIndices.hashCode()
        result = 31 * result + corruptData.hashCode()
        result = 31 * result + passes.hashCode()
        result = 31 * result + keyframesAtMicros.hashCode()
        result = 31 * result + keepCover.hashCode()
        result = 31 * result + hardwareDevice.hashCode()
        result = 31 * result + threadCount.hashCode()
        result = 31 * result + orientation.hashCode()
        result = 31 * result + subtitleCharacterSet.hashCode()
        result = 31 * result + dispatcher.hashCode()
        result = 31 * result + filterClock.hashCode()
        return result
    }

    override fun toString(): String =
        "TranscodeOptions(spec=$spec, videoFilter=$videoFilter, videoCopy=$videoCopy, audioSpec=$audioSpec, " +
            "audioFilter=$audioFilter, audioCopy=$audioCopy, subtitleCopy=$subtitleCopy, " +
            "subtitleCodec=$subtitleCodec, startMicros=$startMicros, endMicros=$endMicros, " +
            "metadata=$metadata, videoDecoding=$videoDecoding, streamIndices=$streamIndices, " +
            "corruptData=$corruptData, passes=$passes, keyframesAtMicros=$keyframesAtMicros, " +
            "keepCover=$keepCover, hardwareDevice=$hardwareDevice, threadCount=$threadCount, " +
            "orientation=$orientation, subtitleCharacterSet=$subtitleCharacterSet, dispatcher=$dispatcher, " +
            "filterClock=$filterClock)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        spec: VideoEncoderSpec? = this.spec,
        videoFilter: FilterChain<VideoStep>? = this.videoFilter,
        videoCopy: Boolean = this.videoCopy,
        audioSpec: AudioEncoderSpec? = this.audioSpec,
        audioFilter: FilterChain<AudioStep>? = this.audioFilter,
        audioCopy: Boolean = this.audioCopy,
        subtitleCopy: Boolean = this.subtitleCopy,
        subtitleCodec: CodecId? = this.subtitleCodec,
        startMicros: Long = this.startMicros,
        endMicros: Long = this.endMicros,
        metadata: Map<String, String> = this.metadata,
        videoDecoding: VideoDecoding = this.videoDecoding,
        streamIndices: List<Int>? = this.streamIndices,
        corruptData: CorruptData = this.corruptData,
        passes: Int = this.passes,
        keyframesAtMicros: List<Long> = this.keyframesAtMicros,
        keepCover: Boolean = this.keepCover,
        hardwareDevice: String? = this.hardwareDevice,
        threadCount: Int = this.threadCount,
        orientation: Orientation = this.orientation,
        subtitleCharacterSet: String? = this.subtitleCharacterSet,
        dispatcher: CoroutineDispatcher? = this.dispatcher,
        filterClock: FilterClock = this.filterClock,
    ): TranscodeOptions = TranscodeOptions(
        spec = spec,
        videoFilter = videoFilter,
        videoCopy = videoCopy,
        audioSpec = audioSpec,
        audioFilter = audioFilter,
        audioCopy = audioCopy,
        subtitleCopy = subtitleCopy,
        subtitleCodec = subtitleCodec,
        startMicros = startMicros,
        endMicros = endMicros,
        metadata = metadata,
        videoDecoding = videoDecoding,
        streamIndices = streamIndices,
        corruptData = corruptData,
        passes = passes,
        keyframesAtMicros = keyframesAtMicros,
        keepCover = keepCover,
        hardwareDevice = hardwareDevice,
        threadCount = threadCount,
        orientation = orientation,
        subtitleCharacterSet = subtitleCharacterSet,
        dispatcher = dispatcher,
        filterClock = filterClock,
    )

    @Deprecated("Kept for binaries that were compiled against an older version.", level = DeprecationLevel.HIDDEN)
    public fun copy(
        spec: VideoEncoderSpec? = this.spec,
        videoFilter: FilterChain<VideoStep>? = this.videoFilter,
        videoCopy: Boolean = this.videoCopy,
        audioSpec: AudioEncoderSpec? = this.audioSpec,
        audioFilter: FilterChain<AudioStep>? = this.audioFilter,
        audioCopy: Boolean = this.audioCopy,
        subtitleCopy: Boolean = this.subtitleCopy,
        subtitleCodec: CodecId? = this.subtitleCodec,
        startMicros: Long = this.startMicros,
        endMicros: Long = this.endMicros,
        metadata: Map<String, String> = this.metadata,
        videoDecoding: VideoDecoding = this.videoDecoding,
        streamIndices: List<Int>? = this.streamIndices,
        corruptData: CorruptData = this.corruptData,
        passes: Int = this.passes,
        keyframesAtMicros: List<Long> = this.keyframesAtMicros,
        keepCover: Boolean = this.keepCover,
        hardwareDevice: String? = this.hardwareDevice,
        threadCount: Int = this.threadCount,
        orientation: Orientation = this.orientation,
        subtitleCharacterSet: String? = this.subtitleCharacterSet,
        dispatcher: CoroutineDispatcher? = this.dispatcher,
    ): TranscodeOptions = copy(spec, videoFilter, videoCopy, audioSpec, audioFilter, audioCopy, subtitleCopy, subtitleCodec, startMicros, endMicros, metadata, videoDecoding, streamIndices, corruptData, passes, keyframesAtMicros, keepCover, hardwareDevice, threadCount, orientation, subtitleCharacterSet, dispatcher, filterClock)
}
