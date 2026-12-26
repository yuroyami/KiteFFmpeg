package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CoroutineDispatcher

/** What [Transcoder.join] does with a clip whose picture has another shape than the output. */
public enum class ClipFit {
    /** The whole picture, with black bars beside it or above and below it. */
    Bars,

    /** The middle of the picture, which fills the output. The rest is cut off. */
    Crop,
}

/** What a [Transcoder.join] writes, and how the clips follow each other. */
public class JoinOptions(
    /**
     * How to encode the picture. Null joins the sound alone. The size, the frame rate and the colours that it leaves open are
     * those of the first clip with a picture, in square pixels, and [VideoEncoderSpec.maxSize] limits the size. A first clip of slides
     * sets at least 10 pictures a second.
     */
    public val spec: VideoEncoderSpec? = null,
    /**
     * How to encode the sound. Null joins the pictures alone. The sample rate and the channels that it leaves open are those of the
     * first clip with sound. When no clip has any, the output has none either.
     */
    public val audioSpec: AudioEncoderSpec? = null,
    /** What happens to a clip of another shape. */
    public val fit: ClipFit = ClipFit.Bars,
    /**
     * How long each clip fades into the next one, in microseconds. Both play during the fade, so the output is shorter by it at
     * each joint. It is rounded to whole pictures. 0 cuts from one clip to the next. All pictures of a fade are in memory at once,
     * which is about 80 MB for a second of 1080p at 25 pictures a second and four times that for 4K.
     */
    public val crossFadeMicros: Long = 0L,
    /** Tags of the output, as in [TranscodeOptions.metadata]. */
    public val metadata: Map<String, String> = emptyMap(),
    /** Who decodes the pictures, as in [TranscodeOptions.videoDecoding]. */
    public val videoDecoding: VideoDecoding = VideoDecoding.Software,
    /** What happens to damaged input, as in [TranscodeOptions.corruptData]. */
    public val corruptData: CorruptData = CorruptData.Skip,
    /** How many threads each decoder and each encoder uses, as in [TranscodeOptions.threadCount]. */
    public val threadCount: Int = 0,
    /** Where the work runs, as in [TranscodeOptions.dispatcher]. */
    public val dispatcher: CoroutineDispatcher? = null,
) {
    /** Refuses what contradicts itself, before anything is opened. */
    internal fun validate(inputs: List<RemuxInput>) {
        require(inputs.isNotEmpty()) { "There is no input" }
        require(spec != null || audioSpec != null) { "Nothing to output: a join needs spec, audioSpec or both" }
        require(crossFadeMicros >= 0) { "crossFadeMicros must not be negative, got $crossFadeMicros" }
        requireThreadCount(threadCount)
        for (input in inputs) {
            requireTrimWindow(input.startMicros, input.endMicros)
            require(input.atMicros == 0L) { "A join places its clips itself, so atMicros has to be 0" }
            require(input.subtitleCodec == null && input.subtitleCharacterSet == null) { "A join that encodes writes no subtitles" }
            require(input.bitstreamFilters.isEmpty()) { "A join that encodes copies no packets, so it takes no bitstreamFilters" }
        }
        spec?.sampleAspectRatio?.let { require(it.num == it.den) { "The pixels of a join are square, so sampleAspectRatio has to be null, not $it" } }
        if (spec?.maxSize != null && (spec.width != null || spec.height != null)) {
            throw FFmpegException(
                FFmpegError.InvalidArgument(0, "VideoEncoderSpec.maxSize limits a picture that keeps the size of the first clip, so width and height must be null."),
            )
        }
    }
}
