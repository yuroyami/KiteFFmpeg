package io.github.yuroyami.kiteffmpeg.java

import io.github.yuroyami.kiteffmpeg.AudioEncoderSpec
import io.github.yuroyami.kiteffmpeg.ClipFit
import io.github.yuroyami.kiteffmpeg.CutOptions
import io.github.yuroyami.kiteffmpeg.CutResult
import io.github.yuroyami.kiteffmpeg.JoinOptions
import io.github.yuroyami.kiteffmpeg.MediaInput
import io.github.yuroyami.kiteffmpeg.MediaOutput
import io.github.yuroyami.kiteffmpeg.RemuxInput
import io.github.yuroyami.kiteffmpeg.RemuxOptions
import io.github.yuroyami.kiteffmpeg.Remuxer
import io.github.yuroyami.kiteffmpeg.Transcoder
import io.github.yuroyami.kiteffmpeg.VideoEncoderSpec
import java.time.Duration

/** Writes the streams of a file into another container, or a part of them, without an encode. [KiteMedia.remux] makes one. */
public class RemuxTask internal constructor(private val input: String, private val output: String) : MediaTask<Void?, RemuxTask>() {
    private var startMicros = 0L
    private var endMicros = Long.MAX_VALUE
    private var streams: List<Int>? = null
    private var tags = emptyMap<String, String>()

    /** Starts at the keyframe at or before [time] of the input. */
    public fun startAt(time: Duration): RemuxTask = apply { startMicros = time.micros }

    /** Ends at [time] of the input. */
    public fun endAt(time: Duration): RemuxTask = apply { endMicros = time.micros }

    /** Takes only the streams with these numbers. */
    public fun streams(vararg indices: Int): RemuxTask = apply { streams = indices.toList() }

    /** Writes the tag [name], such as `title`. An empty [value] removes one of the input. */
    public fun tag(name: String, value: String): RemuxTask = apply { tags = tags + (name to value) }

    override fun prepare(): suspend ((Double?, Long) -> Unit) -> Void? {
        val from = RemuxInput(MediaInput.path(input), streams, startMicros, endMicros)
        val options = RemuxOptions(metadata = tags)
        return { tell ->
            removingUnfinished(output) {
                Remuxer.remux(listOf(from), MediaOutput.path(output), options) { tell(it.fraction, it.outputMicros) }
                null
            }
        }
    }
}

/**
 * Copies a part of a file that starts and ends at the exact picture. [KiteMedia.cut] makes one. Only the few pictures that no copy can
 * hold are encoded, and the [CutResult] counts them. That needs an encoder for the codec of the input whose pictures fit beside the
 * copied ones. Without one the work fails with `FFmpegError.CutRefused`, which names the reason.
 */
public class CutTask internal constructor(private val input: String, private val output: String) : MediaTask<CutResult, CutTask>() {
    private var startMicros = 0L
    private var endMicros = Long.MAX_VALUE
    private var streams: List<Int>? = null
    private var tags = emptyMap<String, String>()

    /** Starts with the picture that is on the screen at [time] of the input. */
    public fun startAt(time: Duration): CutTask = apply { startMicros = time.micros }

    /** Ends at [time] of the input. */
    public fun endAt(time: Duration): CutTask = apply { endMicros = time.micros }

    /** Takes only the streams with these numbers. */
    public fun streams(vararg indices: Int): CutTask = apply { streams = indices.toList() }

    /** Writes the tag [name], such as `title`. An empty [value] removes one of the input. */
    public fun tag(name: String, value: String): CutTask = apply { tags = tags + (name to value) }

    override fun prepare(): suspend ((Double?, Long) -> Unit) -> CutResult {
        val from = RemuxInput(MediaInput.path(input), streams, startMicros, endMicros)
        val options = CutOptions(metadata = tags)
        return { tell ->
            removingUnfinished(output) {
                Remuxer.cut(from, MediaOutput.path(output), options) { tell(it.fraction, it.outputMicros) }
            }
        }
    }
}

/**
 * Writes several clips one behind the other. [KiteMedia.join] makes one. Clips of one camera go together without an encode,
 * and clips of any kind with [video] and [audio].
 */
public class JoinTask internal constructor(private val inputs: List<String>, private val output: String) : MediaTask<Void?, JoinTask>() {
    private var video: VideoEncoderSpec? = null
    private var audio: AudioEncoderSpec? = null
    private var fit = ClipFit.Bars
    private var crossFadeMicros = 0L
    private var tags = emptyMap<String, String>()

    /** Encodes the picture of all clips with [settings], so that each clip may be of another kind. */
    public fun video(settings: VideoSettings): JoinTask = apply { video = settings.toSpec() }

    /** Encodes the sound of all clips with [settings], so that each clip may be of another kind. */
    public fun audio(settings: AudioSettings): JoinTask = apply { audio = settings.toSpec() }

    /** Fills the picture and cuts off what is too wide or too high. Without this such a clip gets bars. Needs [video]. */
    public fun crop(): JoinTask = apply { fit = ClipFit.Crop }

    /** Blends each clip into the next one for [length]. Needs [video] or [audio]. */
    public fun crossFade(length: Duration): JoinTask = apply { crossFadeMicros = length.micros }

    /** Writes the tag [name], such as `title`. */
    public fun tag(name: String, value: String): JoinTask = apply { tags = tags + (name to value) }

    override fun prepare(): suspend ((Double?, Long) -> Unit) -> Void? {
        val asked = JoinOptions(video, audio, fit, crossFadeMicros, tags)
        val isEncoded = asked.spec != null || asked.audioSpec != null
        require(isEncoded || asked.fit == ClipFit.Bars && asked.crossFadeMicros == 0L) { "A crop and a cross-fade need video or audio settings, because they change the picture and the sound" }
        val clips = inputs.map { RemuxInput(MediaInput.path(it)) }
        return { tell ->
            removingUnfinished(output) {
                if (isEncoded) {
                    Transcoder.join(clips, MediaOutput.path(output), asked) { tell(it.fraction, it.outputMicros) }
                } else {
                    Remuxer.join(clips, MediaOutput.path(output), RemuxOptions(metadata = asked.metadata)) { tell(it.fraction, it.outputMicros) }
                }
                null
            }
        }
    }
}
