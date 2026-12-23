package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CoroutineDispatcher
import kotlin.coroutines.cancellation.CancellationException

/** Progress snapshot delivered during [Transcoder.transcode]. */
public class TranscodeProgress(
    /** Video frames encoded so far (0 for audio-only transcodes). */
    public val framesEncoded: Long,
    /** Where the output timeline currently ends, in microseconds. */
    public val outputMicros: Long,
    /**
     * How much of the input is done, from 0.0 to 1.0: the time that the picture has reached in it, or
     * the sound without a picture, against the trim window or the length of the input. It counts the
     * input, so a filter that changes the speed does not change it. The last report of a transcode that
     * ends normally holds 1.0. Null before that when nothing states the length of the input.
     */
    public val fraction: Double?,
    /**
     * Where the decoded pictures are between the decoder and the video encoder. It is
     * [VideoFramePath.Memory] when the transcode encodes no video.
     */
    public val videoFramePath: VideoFramePath = VideoFramePath.Memory,
    /**
     * The video encoder that the transcode opened, or null when it encodes no video. With no
     * encoder named in the spec, it says which encoder of the platform's list opened (#218).
     */
    public val videoEncoder: EncoderId? = null,
    /**
     * How many damaged packets and frames of the input were skipped or repaired so far, under
     * [CorruptData.Skip]. The last report always arrives, so it holds the number of the whole
     * transcode. Zero says that every picture and sample that FFmpeg read is in the output.
     */
    public val corruptDataSkipped: Long = 0L,
) {
    @Deprecated("Kept for callers compiled before videoFramePath existed.", level = DeprecationLevel.HIDDEN)
    public constructor(framesEncoded: Long, outputMicros: Long, fraction: Double?) :
        this(framesEncoded, outputMicros, fraction, VideoFramePath.Memory)

    @Deprecated("Kept for callers compiled before videoEncoder existed.", level = DeprecationLevel.HIDDEN)
    public constructor(framesEncoded: Long, outputMicros: Long, fraction: Double?, videoFramePath: VideoFramePath) :
        this(framesEncoded, outputMicros, fraction, videoFramePath, null)

    @Deprecated("Kept for callers compiled before corruptDataSkipped existed.", level = DeprecationLevel.HIDDEN)
    public constructor(framesEncoded: Long, outputMicros: Long, fraction: Double?, videoFramePath: VideoFramePath, videoEncoder: EncoderId?) :
        this(framesEncoded, outputMicros, fraction, videoFramePath, videoEncoder, 0L)

    /** The former name of [fraction]. It runs from 0.0 to 1.0, not to 100. */
    @Deprecated("Renamed, because it runs from 0.0 to 1.0.", ReplaceWith("fraction"))
    public val percent: Double? get() = fraction

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TranscodeProgress) return false
        return framesEncoded == other.framesEncoded &&
            outputMicros == other.outputMicros &&
            fraction == other.fraction &&
            videoFramePath == other.videoFramePath &&
            videoEncoder == other.videoEncoder &&
            corruptDataSkipped == other.corruptDataSkipped
    }

    override fun hashCode(): Int {
        var result = framesEncoded.hashCode()
        result = 31 * result + outputMicros.hashCode()
        result = 31 * result + fraction.hashCode()
        result = 31 * result + videoFramePath.hashCode()
        result = 31 * result + videoEncoder.hashCode()
        result = 31 * result + corruptDataSkipped.hashCode()
        return result
    }

    override fun toString(): String =
        "TranscodeProgress(framesEncoded=$framesEncoded, outputMicros=$outputMicros, fraction=$fraction, " +
            "videoFramePath=$videoFramePath, videoEncoder=$videoEncoder, corruptDataSkipped=$corruptDataSkipped)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        framesEncoded: Long = this.framesEncoded,
        outputMicros: Long = this.outputMicros,
        fraction: Double? = this.fraction,
        videoFramePath: VideoFramePath = this.videoFramePath,
        videoEncoder: EncoderId? = this.videoEncoder,
        corruptDataSkipped: Long = this.corruptDataSkipped,
    ): TranscodeProgress = TranscodeProgress(framesEncoded, outputMicros, fraction, videoFramePath, videoEncoder, corruptDataSkipped)

    @Deprecated("Kept for callers compiled before corruptDataSkipped existed.", level = DeprecationLevel.HIDDEN)
    public fun copy(
        framesEncoded: Long = this.framesEncoded,
        outputMicros: Long = this.outputMicros,
        fraction: Double? = this.fraction,
        videoFramePath: VideoFramePath = this.videoFramePath,
        videoEncoder: EncoderId? = this.videoEncoder,
    ): TranscodeProgress = TranscodeProgress(framesEncoded, outputMicros, fraction, videoFramePath, videoEncoder, corruptDataSkipped)

    @Deprecated("Kept for callers compiled before videoEncoder existed.", level = DeprecationLevel.HIDDEN)
    public fun copy(
        framesEncoded: Long = this.framesEncoded,
        outputMicros: Long = this.outputMicros,
        fraction: Double? = this.fraction,
        videoFramePath: VideoFramePath = this.videoFramePath,
    ): TranscodeProgress = TranscodeProgress(framesEncoded, outputMicros, fraction, videoFramePath, videoEncoder, corruptDataSkipped)

    @Deprecated("Kept for callers compiled before videoFramePath existed.", level = DeprecationLevel.HIDDEN)
    public fun copy(
        framesEncoded: Long = this.framesEncoded,
        outputMicros: Long = this.outputMicros,
        fraction: Double? = this.fraction,
    ): TranscodeProgress = TranscodeProgress(framesEncoded, outputMicros, fraction, videoFramePath, videoEncoder, corruptDataSkipped)
}

/**
 * High-level pipeline: open input → decode → optionally filter → encode → mux. The equivalent of
 * `ffmpeg -ss 12 -to 45 -i in.mp4 -vf "scale=…" -c:v libx264 -c:a aac out.mp4` as one
 * Kotlin call with proper cancellation and typed errors.
 *
 * All selected streams are demuxed in a single pass. Their packets are interleaved into the
 * output as they are produced, so memory use stays constant regardless of input length.
 */
public expect object Transcoder {

    /**
     * Run a transcode end-to-end. Suspends until done.
     *
     * The work runs on [dispatcher], not on the caller's dispatcher: every step is a blocking
     * call into FFmpeg, and running them on a UI thread would freeze it until the whole file is
     * written. Cancelling the caller stops the work before the next input packet or encoded
     * frame, and this function throws [kotlinx.coroutines.CancellationException] only after every
     * decoder, encoder, filter graph and file the work opened is closed. An exception from
     * [onProgress] stops the work the same way, and this function then throws it. Both also end a
     * read or a write that waits inside FFmpeg for the other side of a network connection.
     *
     * The constant frame rate fills every gap in the input's timestamps, so a file with two frames
     * a day apart makes a day of video, and a [videoFilter] that never stops producing, such as
     * `tpad=stop=-1`, makes video for ever once the input ends. For a file or a filter you did not
     * make, bound the work: call this inside `withTimeout`, or throw from [onProgress] once
     * [TranscodeProgress.framesEncoded] passes your limit.
     *
     * @param input  input file path
     * @param output output file path
     * @param spec video encoder spec. Null (with [videoCopy] false) gives audio-only output
     *             and drops any input video. When set but the input has no video stream,
     *             this throws. A spec that names only the codec keeps the size and the frame
     *             rate of the source, and [VideoEncoderSpec.maxSize] limits the size.
     *             The video is written at a constant [VideoEncoderSpec.frameRate]:
     *             frames are dropped or repeated against the input timeline the way FFmpeg's
     *             `fps` filter does, so a rate change keeps the duration and never the speed.
     *             The colour, pixel shape and HDR metadata the spec leaves null are copied from
     *             the first frame the encoder receives, after [videoFilter], so a filter that
     *             changes them decides what the output declares. Only what that frame declares
     *             is copied, never a guess. To read that frame the transcode opens [input] a
     *             second time and decodes until the frame comes out; a spec that sets all three
     *             skips that.
     *             On Linux and Windows, an H.264, HEVC or AV1 spec with no
     *             [VideoEncoderSpec.encoder] tries the hardware encoders of the system in a fixed
     *             order and keeps the first that opens: NVENC, AMF, Media Foundation on the GPU and
     *             Media Foundation in software on Windows, NVENC and VA-API on Linux. When none
     *             opens, or when a named encoder does not open, the transcode fails with
     *             [FFmpegError.EncoderUnavailable]. [TranscodeProgress.videoEncoder] reports the
     *             encoder that opened.
     * @param videoFilter filter graph description applied to the video stream. Null passes
     *                    decoded frames straight into the encoder. Requires [spec].
     * @param videoCopy stream-copy the video instead of re-encoding (`-c:v copy`): bit-exact
     *                  and near-free. Combine it with [audioSpec] to keep the video and
     *                  re-encode only the audio. Mutually exclusive with [spec]/[videoFilter].
     *                  Trimming a copied video stream is keyframe-snapped, not frame-exact.
     * @param audioSpec audio encoder spec. Null (with [audioCopy] false) drops audio. When set
     *                  but the input has no audio stream, the output is silently video-only. A spec
     *                  that names only the codec keeps the sample rate, the channels and the depth
     *                  of the source, as near as the encoder takes them.
     * @param audioFilter filter chain for the audio stream (e.g. `volume=0.5,atempo=1.25`).
     *                    Null means plain resample and reformat to what the encoder needs.
     * @param audioCopy stream-copy the audio instead of re-encoding (`-c:a copy`): bit-exact,
     *                  near-free. Mutually exclusive with [audioSpec]/[audioFilter].
     * @param subtitleCopy stream-copy every subtitle stream into the output. Works for
     *                     subtitle codecs the output container accepts (mkv: almost all;
     *                     mp4: mov_text). Otherwise the muxer raises a typed error.
     * @param subtitleCodec convert every subtitle stream to this codec instead of copying it, such
     *                      as [CodecId.MovText], the one text codec MP4 stores. A text subtitle
     *                      converts to any text codec this build encodes. An image subtitle, such
     *                      as a DVD or Blu-ray track, cannot become text, and the transcode fails
     *                      with a typed error. Mutually exclusive with [subtitleCopy].
     * @param startMicros trim start, a position in the input relative to the start of the content
     *                    (see [MediaSource.startTimeMicros]). Re-encoded video keeps the frames
     *                    that start at or after it, and re-encoded audio keeps the samples from it
     *                    on. Copied streams keep whole packets: copied video from the keyframe at
     *                    or before it, without the pictures that show before that keyframe, and
     *                    copied audio and subtitles from the first packet at or after it. The
     *                    output starts at zero where its media starts to show.
     * @param endMicros trim end, a position in the input on the same scale. Re-encoded streams
     *                  exclude it: video keeps the frames that start before it, and audio is cut
     *                  to the sample, the way FFmpeg's `atrim` filter cuts it, so a window from
     *                  1 s to 2 s holds exactly one second. Copied streams drop the packets whose
     *                  decode time is at or after it. Demuxing stops once the lead stream reaches it.
     *                  The trim selects decoded input before any filter runs, so a filter that
     *                  moves time, such as `setpts=2*PTS` or `atempo=0.5`, makes the output longer
     *                  or shorter than the selection, and every frame the filter makes from the
     *                  selection is encoded.
     * @param metadata container tags that add to the ones of the input or replace them (`title`,
     *                 `artist`, …). An empty value removes a tag. The tags of the input travel, except
     *                 the ones that describe the old file, such as `creation_time`.
     *                 A track that is encoded again keeps its language, title, other tags and
     *                 disposition too, unless its spec sets them.
     * @param videoDecoding [VideoDecoding.Hardware] decodes the input video on the platform's
     *                      hardware decoder, where one takes the stream, and falls back to
     *                      software otherwise. The default decodes on the CPU (#273).
     * @param hardwareDevice the device that [VideoDecoding.Hardware] decodes on, on a computer with
     *                       several: a render node such as `/dev/dri/renderD129` for VA-API, or a
     *                       number such as `1` for NVDEC and Direct3D 11. A device that does not
     *                       open fails the call with [FFmpegError.Unsupported], and no other decoder
     *                       is tried. Null tries the devices of the system. The encoder has
     *                       [VideoEncoderSpec.hardwareDevice].
     * @param orientation which picture [videoFilter] sees when the source is turned, as a portrait clip
     *                    of a phone is. [Orientation.Upright] turns the picture first, as the `ffmpeg`
     *                    command does, also when there is no filter. The default filters the picture as
     *                    it is stored. A copied video always keeps the turn of its source.
     * @param streamIndices the input streams to write, by [StreamInfo.index], as in
     *                      [Remuxer.remux]. Null writes the video that [MediaSource.primaryVideo]
     *                      picks, the one sound track that [MediaSource.primaryAudio] picks, and
     *                      every subtitle: a second language, a second camera and the fonts
     *                      attached to a film are then left out. With several sound tracks named,
     *                      each gets its own encoder with [audioSpec], or its own copy. A cover
     *                      picture, an attachment or a data track is copied. The video is always
     *                      the first stream of the output, and the others follow by kind. A stream
     *                      that no other parameter says how to write, or a second video, is refused
     *                      with [FFmpegError.InvalidArgument].
     * @param corruptData what happens to damaged input. [CorruptData.Skip] leaves out what does not
     *                    decode, encodes what the decoder repaired, and counts both in
     *                    [TranscodeProgress.corruptDataSkipped]. With
     *                    [CorruptData.Fail] the first damage ends the transcode with
     *                    [FFmpegError.InvalidData]. Under either, an encoded stream of which nothing
     *                    decodes ends it with that error.
     * @param format the output container, such as `mp4`. Null takes it from the extension of
     *               [output], so a name such as `movie.mp4.part` needs it.
     * @param outputOptions muxer options, as [MediaSink.open] takes them. `"movflags" to
     *                      "+faststart"` puts the index of an MP4 at its front, so a web page plays
     *                      it before the whole file has arrived.
     * @param passes how often the video is encoded. With 2, a first pass over the whole input measures
     *               it and writes nothing, and the second one spends [VideoEncoderSpec.bitrateBps]
     *               where the pictures need it. A file of a given size then looks better, for about
     *               twice the time or more. [onProgress] counts both passes. The input has to open
     *               twice, so a descriptor or a pipe is refused. libvpx and
     *               FFmpeg's own MPEG-4 and MPEG-2 encoders have a second pass. An encoder without
     *               one, such as a hardware encoder, is refused with [FFmpegError.Unsupported]
     *               before there is an output.
     * @param keyframesAtMicros times in the output, in microseconds from its start, that get a
     *                          keyframe: the first output frame at or after each one. The others stay
     *                          where [VideoEncoderSpec.keyframeIntervalFrames] puts them. An encoder
     *                          that cannot place one, such as Android's MediaCodec encoders, is
     *                          refused with [FFmpegError.Unsupported] before there is an output.
     * @param keepCover whether an output with sound and no video keeps the cover picture of the source,
     *                  as [MediaSink.addCoverPicture] writes one. A source without a cover, a container
     *                  that holds none and a picture that is neither a JPEG nor a PNG give an output
     *                  without one, and no error. An output with [spec], [videoCopy] or
     *                  [streamIndices] follows those instead.
     * @param threadCount how many threads each decoder and each encoder may use. 0 lets FFmpeg
     *                    choose, which is usually the core count, so a transcode takes the whole
     *                    machine. Give a job in the background 1 or 2. `"threads"` in
     *                    [VideoEncoderSpec.options] or [AudioEncoderSpec.options] wins for that
     *                    encoder.
     * @param subtitleCharacterSet the character set of text subtitles that are not UTF-8, for
     *                             [subtitleCodec], which it requires. It names what
     *                             [MediaSource.openSubtitleDecoder] takes, and fails the same way.
     * @param dispatcher where the blocking work runs. Null runs it on `Dispatchers.IO`, the pool
     *                   for blocking calls. Pass your own to choose the threads that the calls run
     *                   on, for example `Dispatchers.IO.limitedParallelism(2)` to cap how many
     *                   transcodes run at once. The threads of FFmpeg's codecs are apart from it, and
     *                   [threadCount] sets those.
     * @param onProgress invoked about every 30 encoded video frames (or 100 audio frames when
     *                   audio-only) with a [TranscodeProgress], in the caller's own coroutine
     *                   context and never on [dispatcher], so a UI caller may update its views
     *                   from it. A caller that is busy when a report arrives gets only the newest
     *                   one, and the last report arrives before this function returns.
     * @throws FFmpegException when the input cannot be opened, this build lacks an encoder or a
     *         filter, or a decode, filter, encode or write fails, and with
     *         [FFmpegError.InvalidArgument] when [endMicros] is not after [startMicros].
     * @throws IllegalArgumentException when two parameters do not go together, such as a filter
     *         without an encoder spec. Swift and Objective-C receive both as an error.
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public suspend fun transcode(
        input: String,
        output: String,
        spec: VideoEncoderSpec? = null,
        videoFilter: String? = null,
        videoCopy: Boolean = false,
        audioSpec: AudioEncoderSpec? = null,
        audioFilter: String? = null,
        audioCopy: Boolean = false,
        subtitleCopy: Boolean = false,
        subtitleCodec: CodecId? = null,
        startMicros: Long = 0L,
        endMicros: Long = Long.MAX_VALUE,
        metadata: Map<String, String> = emptyMap(),
        videoDecoding: VideoDecoding = VideoDecoding.Software,
        streamIndices: List<Int>? = null,
        corruptData: CorruptData = CorruptData.Skip,
        format: String? = null,
        outputOptions: Map<String, String> = emptyMap(),
        passes: Int = 1,
        keyframesAtMicros: List<Long> = emptyList(),
        keepCover: Boolean = true,
        hardwareDevice: String? = null,
        threadCount: Int = 0,
        orientation: Orientation = Orientation.Stored,
        subtitleCharacterSet: String? = null,
        dispatcher: CoroutineDispatcher? = null,
        onProgress: ((TranscodeProgress) -> Unit)? = null,
    )

    @Deprecated("Kept for callers compiled before streamIndices existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public suspend fun transcode(
        input: String,
        output: String,
        spec: VideoEncoderSpec? = null,
        videoFilter: String? = null,
        videoCopy: Boolean = false,
        audioSpec: AudioEncoderSpec? = null,
        audioFilter: String? = null,
        audioCopy: Boolean = false,
        subtitleCopy: Boolean = false,
        subtitleCodec: CodecId? = null,
        startMicros: Long = 0L,
        endMicros: Long = Long.MAX_VALUE,
        metadata: Map<String, String> = emptyMap(),
        videoDecoding: VideoDecoding = VideoDecoding.Software,
        dispatcher: CoroutineDispatcher? = null,
        onProgress: ((TranscodeProgress) -> Unit)? = null,
    )

    @Deprecated("Kept for callers compiled before videoDecoding existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public suspend fun transcode(
        input: String,
        output: String,
        spec: VideoEncoderSpec? = null,
        videoFilter: String? = null,
        videoCopy: Boolean = false,
        audioSpec: AudioEncoderSpec? = null,
        audioFilter: String? = null,
        audioCopy: Boolean = false,
        subtitleCopy: Boolean = false,
        subtitleCodec: CodecId? = null,
        startMicros: Long = 0L,
        endMicros: Long = Long.MAX_VALUE,
        metadata: Map<String, String> = emptyMap(),
        dispatcher: CoroutineDispatcher? = null,
        onProgress: ((TranscodeProgress) -> Unit)? = null,
    )

    /**
     * [transcode] with pre-open options for [input], applied the way [MediaSource.open] applies
     * them. On Android this reads a file the user picked without copying it: pass `"fd:"` as
     * [input] and the descriptor number as the `fd` option. A descriptor or a pipe is opened only
     * once, because a second open would share its file offset, so a [VideoEncoderSpec] that leaves
     * colour, pixel shape or HDR metadata unset takes them from the stream's declaration rather
     * than from its first frame. Every other parameter is as in the path overload.
     *
     * @throws FFmpegException as the path overload does. Swift and Objective-C receive it as an error.
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public suspend fun transcode(
        input: String,
        inputOptions: Map<String, String>,
        output: String,
        spec: VideoEncoderSpec? = null,
        videoFilter: String? = null,
        videoCopy: Boolean = false,
        audioSpec: AudioEncoderSpec? = null,
        audioFilter: String? = null,
        audioCopy: Boolean = false,
        subtitleCopy: Boolean = false,
        subtitleCodec: CodecId? = null,
        startMicros: Long = 0L,
        endMicros: Long = Long.MAX_VALUE,
        metadata: Map<String, String> = emptyMap(),
        videoDecoding: VideoDecoding = VideoDecoding.Software,
        streamIndices: List<Int>? = null,
        corruptData: CorruptData = CorruptData.Skip,
        format: String? = null,
        outputOptions: Map<String, String> = emptyMap(),
        passes: Int = 1,
        keyframesAtMicros: List<Long> = emptyList(),
        keepCover: Boolean = true,
        hardwareDevice: String? = null,
        threadCount: Int = 0,
        orientation: Orientation = Orientation.Stored,
        subtitleCharacterSet: String? = null,
        dispatcher: CoroutineDispatcher? = null,
        onProgress: ((TranscodeProgress) -> Unit)? = null,
    )

    @Deprecated("Kept for callers compiled before streamIndices existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public suspend fun transcode(
        input: String,
        inputOptions: Map<String, String>,
        output: String,
        spec: VideoEncoderSpec? = null,
        videoFilter: String? = null,
        videoCopy: Boolean = false,
        audioSpec: AudioEncoderSpec? = null,
        audioFilter: String? = null,
        audioCopy: Boolean = false,
        subtitleCopy: Boolean = false,
        subtitleCodec: CodecId? = null,
        startMicros: Long = 0L,
        endMicros: Long = Long.MAX_VALUE,
        metadata: Map<String, String> = emptyMap(),
        videoDecoding: VideoDecoding = VideoDecoding.Software,
        dispatcher: CoroutineDispatcher? = null,
        onProgress: ((TranscodeProgress) -> Unit)? = null,
    )

    @Deprecated("Kept for callers compiled before videoDecoding existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public suspend fun transcode(
        input: String,
        inputOptions: Map<String, String>,
        output: String,
        spec: VideoEncoderSpec? = null,
        videoFilter: String? = null,
        videoCopy: Boolean = false,
        audioSpec: AudioEncoderSpec? = null,
        audioFilter: String? = null,
        audioCopy: Boolean = false,
        subtitleCopy: Boolean = false,
        subtitleCodec: CodecId? = null,
        startMicros: Long = 0L,
        endMicros: Long = Long.MAX_VALUE,
        metadata: Map<String, String> = emptyMap(),
        dispatcher: CoroutineDispatcher? = null,
        onProgress: ((TranscodeProgress) -> Unit)? = null,
    )

    /**
     * [transcode] from bytes the caller supplies into bytes the caller keeps, with no path at either
     * end. Every other parameter is as in the path overload.
     *
     * @param input opens a fresh source at position zero each time it is called. The transcode
     *              calls it twice when the encoder must see the first frame, and closes each
     *              source it opened.
     * @param output receives the file. The transcode owns it and closes it, as [MediaSink.open] does.
     * @param format the output container, such as `mp4` or `matroska`, because there is no file name
     *               to infer it from.
     * @param outputOptions muxer options, as [MediaSink.open] takes them. An output that cannot seek
     *                      needs a layout that never goes back, such as MP4 with `movflags` set to
     *                      `frag_keyframe+empty_moov`.
     * @throws FFmpegException as the path overload does. Swift and Objective-C receive it as an error.
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public suspend fun transcode(
        input: () -> MediaByteSource,
        output: MediaByteSink,
        format: String,
        outputOptions: Map<String, String> = emptyMap(),
        spec: VideoEncoderSpec? = null,
        videoFilter: String? = null,
        videoCopy: Boolean = false,
        audioSpec: AudioEncoderSpec? = null,
        audioFilter: String? = null,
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
        onProgress: ((TranscodeProgress) -> Unit)? = null,
    )

    @Deprecated("Kept for callers compiled before streamIndices existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public suspend fun transcode(
        input: () -> MediaByteSource,
        output: MediaByteSink,
        format: String,
        outputOptions: Map<String, String> = emptyMap(),
        spec: VideoEncoderSpec? = null,
        videoFilter: String? = null,
        videoCopy: Boolean = false,
        audioSpec: AudioEncoderSpec? = null,
        audioFilter: String? = null,
        audioCopy: Boolean = false,
        subtitleCopy: Boolean = false,
        subtitleCodec: CodecId? = null,
        startMicros: Long = 0L,
        endMicros: Long = Long.MAX_VALUE,
        metadata: Map<String, String> = emptyMap(),
        videoDecoding: VideoDecoding = VideoDecoding.Software,
        dispatcher: CoroutineDispatcher? = null,
        onProgress: ((TranscodeProgress) -> Unit)? = null,
    )

    @Deprecated("Kept for callers compiled before videoDecoding existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public suspend fun transcode(
        input: () -> MediaByteSource,
        output: MediaByteSink,
        format: String,
        outputOptions: Map<String, String> = emptyMap(),
        spec: VideoEncoderSpec? = null,
        videoFilter: String? = null,
        videoCopy: Boolean = false,
        audioSpec: AudioEncoderSpec? = null,
        audioFilter: String? = null,
        audioCopy: Boolean = false,
        subtitleCopy: Boolean = false,
        subtitleCodec: CodecId? = null,
        startMicros: Long = 0L,
        endMicros: Long = Long.MAX_VALUE,
        metadata: Map<String, String> = emptyMap(),
        dispatcher: CoroutineDispatcher? = null,
        onProgress: ((TranscodeProgress) -> Unit)? = null,
    )

    /**
     * [transcode] from and to anything: [MediaInput] and [MediaOutput] name a path or bytes for each end,
     * and say what else belongs to that end, such as the opener that an HLS stream over https needs. Every
     * other parameter is as in the path overload.
     *
     * @throws FFmpegException as the path overload does. Swift and Objective-C receive it as an error.
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public suspend fun transcode(
        input: MediaInput,
        output: MediaOutput,
        spec: VideoEncoderSpec? = null,
        videoFilter: String? = null,
        videoCopy: Boolean = false,
        audioSpec: AudioEncoderSpec? = null,
        audioFilter: String? = null,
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
        onProgress: ((TranscodeProgress) -> Unit)? = null,
    )
}

/**
 * The typed failure of a subtitle conversion that could not open, from the C converter's code.
 * [other] maps any code the converter does not give a meaning of its own.
 */
internal fun subtitleConversionFailure(
    code: Int,
    stream: StreamInfo,
    codec: CodecId,
    characterSet: String?,
    other: (Int) -> FFmpegError,
): FFmpegException = FFmpegException(
    when (code) {
        FFmpegError.AVERROR_PATCHWELCOME -> FFmpegError.Unsupported(
            code,
            "subtitle stream ${stream.index} is an image subtitle (${stream.codec.name}), which cannot become ${codec.name} text",
        )
        FFmpegError.AVERROR_ENCODER_NOT_FOUND -> FFmpegError.EncoderNotFound(code, "this build has no ${codec.name} encoder")
        AVERROR_EINVAL -> FFmpegError.InvalidArgument(code, "${codec.name} is not a text subtitle codec")
        else -> other(code).about(characterSet)
    },
)

/** AVERROR(EINVAL), which is -22 on every platform this library builds for. */
private const val AVERROR_EINVAL = -22
