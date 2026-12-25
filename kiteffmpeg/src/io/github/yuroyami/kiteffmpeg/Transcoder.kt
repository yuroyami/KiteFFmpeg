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
     * Every parameter that is not listed here is the property of [TranscodeOptions] with its name. A filter is
     * the text of FFmpeg's filter syntax here, such as `scale=1280:-2`. This is the short form for two paths, and
     * a setting that arrives later is in [TranscodeOptions] alone.
     *
     * @param input  input file path
     * @param output output file path
     * @param format the output container, such as `mp4`. Null takes it from the extension of
     *               [output], so a name such as `movie.mp4.part` needs it.
     * @param outputOptions muxer options, as [MediaSink.open] takes them. `"movflags" to
     *                      "+faststart"` puts the index of an MP4 at its front, so a web page plays
     *                      it before the whole file has arrived.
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
    @Deprecated("The overload with MediaInput, MediaOutput and TranscodeOptions has every setting.")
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
    @Deprecated("The overload with MediaInput, MediaOutput and TranscodeOptions has every setting.")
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
     * and say what else belongs to that end, such as the opener that an HLS stream over https needs.
     * [options] says what goes into the output.
     *
     * @param onProgress as in the path overload.
     * @throws FFmpegException as the path overload does. Swift and Objective-C receive it as an error.
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public suspend fun transcode(
        input: MediaInput,
        output: MediaOutput,
        options: TranscodeOptions = TranscodeOptions(),
        onProgress: ((TranscodeProgress) -> Unit)? = null,
    )

    /**
     * [transcode] into a file of [maxBytes] at most, for an upload form or a mail server that takes no more. It works
     * out the bit rates of the picture and the sound from the length of the input. When the rate is too low for the
     * picture, it writes a smaller one, unless [VideoEncoderSpec.width] or [VideoEncoderSpec.height] says which.
     *
     * It uses two passes where the encoder has them. Then it looks at the size of the output, and encodes again when it
     * is too large, or when it uses less than 80 percent, six times at most. An input that is smaller than
     * [maxBytes] gets about the bit rate that it has, when it states its size, and keeps its picture.
     *
     * [options] has to encode the video, the sound or both, and [VideoEncoderSpec.bitrateBps] has to be null. The sound
     * can state its rate or be copied. The input opens several times, so a pipe or a descriptor is refused. An output that
     * is a path has to be a file, and a byte sink receives the bytes in one piece at the end, so they stay in memory
     * until then.
     *
     * @param onProgress as in [transcode]. It starts again with each attempt.
     * @throws FFmpegException with [FFmpegError.InvalidArgument] before the encode starts when [maxBytes] is too little
     *   for the length, when nothing states the length, or when [options] or the ends do not allow it. An encoder that
     *   still writes too much after the last attempt fails with [FFmpegError.External], and what it wrote stays.
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public suspend fun transcodeToSize(
        input: MediaInput,
        output: MediaOutput,
        maxBytes: Long,
        options: TranscodeOptions,
        onProgress: ((TranscodeProgress) -> Unit)? = null,
    ): FittedTranscode

    /**
     * [transcode] into several outputs with one read of [input], such as three sizes of one film, or a film and its
     * sound. The input is opened, read and decoded once, and the outputs are filtered and encoded at the same time.
     *
     * Each of [targets] has specs, filters, streams and tags of its own. What belongs to the read has to be the same in
     * all of them: [TranscodeOptions.startMicros], [TranscodeOptions.endMicros], [TranscodeOptions.videoDecoding],
     * [TranscodeOptions.hardwareDevice], [TranscodeOptions.corruptData] and [TranscodeOptions.dispatcher], with one pass.
     * Pictures go through main memory, also when the hardware decodes them.
     *
     * For a stream with several qualities give each target the same [TranscodeOptions.keyframesAtMicros], or the same
     * [VideoEncoderSpec.keyframeIntervalFrames] and an encoder that adds no keyframes of its own, as `x264` does without
     * `sc_threshold=0`.
     *
     * An output that fails does not stop the others. The answer says how each of them ended, in the order of [targets].
     * A failure to read the input ends them all, and so does a cancel.
     *
     * @throws FFmpegException when the input cannot be opened or read, or when every output failed, with the failure of
     *   the first one.
     * @throws IllegalArgumentException before anything is opened, when the targets do not go together, or as [transcode]
     *   does for one of them.
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public suspend fun transcodeAll(
        input: MediaInput,
        targets: List<TranscodeTarget>,
        onProgress: ((TranscodeAllProgress) -> Unit)? = null,
    ): List<TranscodeOutcome>

    /**
     * Encodes clips one behind the other into one output. They can differ in everything: the size, the frame rate, the codecs,
     * the colours and the sound. [Remuxer.join] copies clips of one kind without a new encode.
     *
     * One encoder writes the whole output, so no file lies between. What the specs leave open comes from the first clip that
     * has a picture or a sound: the size, the frame rate, the colours, the sample rate and the channels. A clip of another shape
     * gets bars or is cropped, as [JoinOptions.fit] says. An HDR clip in an SDR output has its light mapped to it, and an SDR
     * clip in an HDR output keeps its look. Every clip is turned upright, and the pixels of the output are square.
     *
     * A clip without a picture shows black, and one without sound is silent. The sound of a clip starts with its picture, and a clip
     * is as long as its picture. Sound that goes on for more than a tenth of a second behind it keeps the last picture on the screen.
     *
     * The tags of the file come from the first clip. Subtitles and chapters are not joined.
     *
     * @param inputs the clips in their order. All of them are open at the same time. [RemuxInput.streamIndices] names one picture and
     *   one sound at most, and null takes the ones that [MediaSource.primaryVideo] and [MediaSource.primaryAudio] pick.
     *   [RemuxInput.startMicros] and [RemuxInput.endMicros] cut to the picture and to the sample. The others have to keep their
     *   defaults.
     * @param onProgress as in [transcode], over all clips.
     * @throws FFmpegException as [transcode] does, with [FFmpegError.StreamNotFound] when no clip has what a spec asks for, and with
     *   [FFmpegError.InvalidArgument] for a clip that is shorter than the cross-fade.
     */
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public suspend fun join(
        inputs: List<RemuxInput>,
        output: MediaOutput,
        options: JoinOptions,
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
