package io.github.yuroyami.kiteffmpeg.command

import io.github.yuroyami.kiteffmpeg.AudioEncoderSpec
import io.github.yuroyami.kiteffmpeg.MediaType
import io.github.yuroyami.kiteffmpeg.VideoDecoding
import io.github.yuroyami.kiteffmpeg.VideoEncoderSpec
import io.github.yuroyami.kiteffmpeg.dsl.DemuxOptions

/** Streams of one input of a [MediaComposer.compose]: `0:a:1` in the words of ffmpeg is `StreamPick(0, MediaType.Audio, 1)`. */
public class StreamPick(
    /** The number of the input, from 0, or [BEST]. */
    public val input: Int,
    /** The kind of stream. Null takes every kind. */
    public val type: MediaType? = null,
    /** Which stream of that kind, from 0, or which of all streams when [type] is null. Null takes them all. */
    public val number: Int? = null,
    /** Whether an input without such a stream is fine. Otherwise it is refused. */
    public val isOptional: Boolean = false,
) {
    override fun equals(other: Any?): Boolean =
        other is StreamPick && input == other.input && type == other.type && number == other.number && isOptional == other.isOptional

    override fun hashCode(): Int = 31 * (31 * (31 * input + type.hashCode()) + number.hashCode()) + isOptional.hashCode()

    override fun toString(): String = "StreamPick(input=$input, type=$type, number=$number, isOptional=$isOptional)"

    /** Holds the number for no input of its own. */
    public companion object {
        /**
         * The input with the best stream of the kind, as `ffmpeg` picks one without a `-map`: the largest picture, or the sound
         * with the most channels. A graph calls it `[best:v]` or `[best:a]`.
         */
        public const val BEST: Int = -1
    }
}

/** One input of a [MediaComposer.compose], and the part of it that is used. */
public class ComposeInput(
    /** The file or the URL to read. Each stream opens it once more, so it has to open several times. */
    public val address: String,
    /** How to open it. */
    public val options: DemuxOptions = DemuxOptions(),
    /** Where the part starts, in microseconds from the start of the content. A copied picture starts at the keyframe before it. */
    public val startMicros: Long = 0L,
    /** Where the part ends, on the same scale. */
    public val endMicros: Long = Long.MAX_VALUE,
    /** Where the part lies in the output, in microseconds. */
    public val atMicros: Long = 0L,
    /** Who decodes the picture. */
    public val videoDecoding: VideoDecoding = VideoDecoding.Software,
    /** Whether the picture of a phone is turned upright before the graph sees it, as `ffmpeg` does. */
    public val isTurned: Boolean = true,
)

/** One stream, or several, of the output of a [MediaComposer.compose]. */
public sealed class ComposedTrack

/** The streams of [from] as they are. */
public class CopiedTrack(
    /** The streams to copy. */
    public val from: StreamPick,
) : ComposedTrack()

/** An encoded picture. */
public class VideoTrack(
    /**
     * A filter graph in the syntax of FFmpeg whose inputs are streams, such as `[0:v][1:v]overlay=10:10[out]`. It has one
     * output, `[out]`. A label that names no single stream takes the first of its kind.
     */
    public val graph: String,
    /** How to encode it. The size and the frame rate that it leaves open are those of the graph. */
    public val spec: VideoEncoderSpec,
    /**
     * After how many pictures the output ends, with its other tracks, or null for all of them. The other tracks end with the last
     * picture also when there are fewer. The pictures of [graph] count, and
     * not the copies that fill a gap between two of them. Where [spec] names a frame rate, and in a sequence of numbered files, an
     * HLS or a DASH stream, an MXF or an Ogg, the pictures of the output count, as with `ffmpeg`.
     */
    public val maxPictures: Int? = null,
) : ComposedTrack()

/** Encoded sound. */
public class AudioTrack(
    /** A filter graph as in [VideoTrack.graph], such as `[0:a][1:a]amix=inputs=2[out]`. */
    public val graph: String,
    /** How to encode it. What it leaves open is that of the graph. */
    public val spec: AudioEncoderSpec,
) : ComposedTrack()

/** How far a [MediaComposer.compose] or an [FFmpegCommand.run] is. */
public class CommandProgress internal constructor(
    /** How much of the work is done, from 0.0 to 1.0, or null when nothing states the length of the inputs. */
    public val fraction: Double?,
    /** Where the output ends so far, in microseconds. */
    public val outputMicros: Long,
) {
    override fun toString(): String = "CommandProgress(fraction=$fraction, outputMicros=$outputMicros)"
}

/** Writes one output from several inputs, with filter graphs across them. It is what a command with `-filter_complex` runs. */
public object MediaComposer {
    /**
     * Writes [tracks] of [inputs] into [output], in their order.
     *
     * Every input starts at 0 in the output, or at its [ComposeInput.atMicros]. The output has the tags of the first input,
     * and [metadata] adds to them or replaces them. An empty value removes a tag. The chapters are those of the first input that has
     * some. A picture gets a constant frame rate. In MPEG-TS, HLS and Ogg, whose clock can start anywhere, the start of an input
     * is that of the first stream that [tracks] take from it, as with `ffmpeg`.
     *
     * A graph takes each input in the shape of its first frame: the size and the pixel format, or the sample rate, the format and the
     * channels. Frames that change on the way are converted to that shape in front of the filters.
     *
     * @param output the file to write
     * @param format the container, such as `mp4`, or null to take it from the name of [output]
     * @param outputOptions muxer options, as [io.github.yuroyami.kiteffmpeg.MediaSink.open] takes them
     * @param durationMicros where the output ends at the latest, in microseconds, or null for the end of the longest track
     * @param isShortest ends the output where the first of its pictures and sounds ends
     * @param threadCount how many threads each decoder and encoder may use, or 0 to let FFmpeg choose
     * @param onProgress is called in the context of the caller while the work runs. An exception from it stops the work
     * @throws io.github.yuroyami.kiteffmpeg.FFmpegException when an input, the graph or an encoder fails
     */
    public suspend fun compose(
        inputs: List<ComposeInput>,
        tracks: List<ComposedTrack>,
        output: String,
        format: String? = null,
        outputOptions: Map<String, String> = emptyMap(),
        metadata: Map<String, String> = emptyMap(),
        durationMicros: Long? = null,
        isShortest: Boolean = false,
        threadCount: Int = 0,
        onProgress: ((CommandProgress) -> Unit)? = null,
    ) {
        require(inputs.isNotEmpty()) { "A composition needs an input" }
        require(tracks.isNotEmpty()) { "A composition needs a track" }
        tracks.forEach { require(it !is VideoTrack || it.maxPictures == null || it.maxPictures > 0) { "maxPictures has to be more than 0" } }
        Composition(inputs, tracks, durationMicros ?: Long.MAX_VALUE, isShortest, threadCount, onProgress).run(output, format, outputOptions, metadata)
    }
}
