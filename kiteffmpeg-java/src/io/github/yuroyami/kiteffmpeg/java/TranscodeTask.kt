package io.github.yuroyami.kiteffmpeg.java

import io.github.yuroyami.kiteffmpeg.FittedTranscode
import io.github.yuroyami.kiteffmpeg.MediaInput
import io.github.yuroyami.kiteffmpeg.MediaOutput
import io.github.yuroyami.kiteffmpeg.Orientation
import io.github.yuroyami.kiteffmpeg.TranscodeOptions
import io.github.yuroyami.kiteffmpeg.Transcoder
import io.github.yuroyami.kiteffmpeg.VideoDecoding
import io.github.yuroyami.kiteffmpeg.dsl.audioFilters
import io.github.yuroyami.kiteffmpeg.dsl.videoFilters
import java.time.Duration

/** Decodes a file and encodes it again. [KiteMedia.transcode] makes one. */
public class TranscodeTask internal constructor(private val input: String, private val output: String) : MediaTask<Void?, TranscodeTask>() {
    private var options = TranscodeOptions()

    private fun with(change: (TranscodeOptions) -> TranscodeOptions): TranscodeTask = apply { options = change(options) }

    /** Encodes the picture with [settings]. Without this and [copyVideo] the output has no picture. */
    public fun video(settings: VideoSettings): TranscodeTask = with { it.copy(spec = settings.toSpec()) }

    /** Encodes the picture into [codec]. */
    public fun video(codec: VideoCodec): TranscodeTask = video(VideoSettings.of(codec))

    /** Takes the picture as it is, without an encode. */
    public fun copyVideo(): TranscodeTask = with { it.copy(videoCopy = true) }

    /** Encodes the sound with [settings]. Without this and [copyAudio] the output has no sound. */
    public fun audio(settings: AudioSettings): TranscodeTask = with { it.copy(audioSpec = settings.toSpec()) }

    /** Encodes the sound into [codec]. */
    public fun audio(codec: AudioCodec): TranscodeTask = audio(AudioSettings.of(codec))

    /** Takes the sound as it is, without an encode. */
    public fun copyAudio(): TranscodeTask = with { it.copy(audioCopy = true) }

    /** Writes the subtitles as [codec]. */
    public fun subtitles(codec: SubtitleCodec): TranscodeTask = with { it.copy(subtitleCodec = codec.id) }

    /** Takes the subtitles as they are. */
    public fun copySubtitles(): TranscodeTask = with { it.copy(subtitleCopy = true) }

    /**
     * Sends every picture through [filter], a chain in the syntax of FFmpeg, such as `crop=720:720,hflip`. A time inside it, as in
     * `fade=st=2`, counts from the start of the input, also when the output begins later.
     */
    public fun videoFilter(filter: String): TranscodeTask = with { it.copy(videoFilter = videoFilters { raw(filter) }) }

    /**
     * Sends the sound through [filter], a chain in the syntax of FFmpeg, such as `volume=0.5`. A time inside it counts from the start
     * of the input, also when the output begins later.
     */
    public fun audioFilter(filter: String): TranscodeTask = with { it.copy(audioFilter = audioFilters { raw(filter) }) }

    /** Starts at [time] of the input. */
    public fun startAt(time: Duration): TranscodeTask = with { it.copy(startMicros = time.micros) }

    /** Ends at [time] of the input. */
    public fun endAt(time: Duration): TranscodeTask = with { it.copy(endMicros = time.micros) }

    /** Writes the tag [name], such as `title`. An empty [value] removes one of the input. */
    public fun tag(name: String, value: String): TranscodeTask = with { it.copy(metadata = it.metadata + (name to value)) }

    /**
     * Turns the pictures of a phone upright before the filter sees them. Without this a player turns them, and a file that
     * cannot tell it to, such as a GIF, holds them turned.
     */
    public fun upright(): TranscodeTask = with { it.copy(orientation = Orientation.Upright) }

    /** Has the device decode the picture where it can. Without this the processor does it. */
    public fun hardwareDecoding(): TranscodeTask = with { it.copy(videoDecoding = VideoDecoding.Hardware) }

    /** Makes a task that chooses the bit rate itself, so that the output has [maxBytes] at most. Leave the bit rates out for it. */
    public fun toSize(maxBytes: Long): FittedTranscodeTask = FittedTranscodeTask(input, output, options, maxBytes).also { it.listenLike(this) }

    override fun prepare(): suspend ((Double?, Long) -> Unit) -> Void? {
        val asked = options
        return { tell ->
            removingUnfinished(output) {
                Transcoder.transcode(MediaInput.path(input), MediaOutput.path(output), asked) { tell(it.fraction, it.outputMicros) }
                null
            }
        }
    }
}

/** A transcode that keeps to a size. [TranscodeTask.toSize] makes one. It gives what it chose. */
public class FittedTranscodeTask internal constructor(
    private val input: String,
    private val output: String,
    private val options: TranscodeOptions,
    private val maxBytes: Long,
) : MediaTask<FittedTranscode, FittedTranscodeTask>() {
    override fun prepare(): suspend ((Double?, Long) -> Unit) -> FittedTranscode = { tell ->
        removingUnfinished(output) {
            Transcoder.transcodeToSize(MediaInput.path(input), MediaOutput.path(output), maxBytes, options) { tell(it.fraction, it.outputMicros) }
        }
    }
}
