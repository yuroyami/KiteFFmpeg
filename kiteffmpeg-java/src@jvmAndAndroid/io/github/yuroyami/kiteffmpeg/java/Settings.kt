package io.github.yuroyami.kiteffmpeg.java

import io.github.yuroyami.kiteffmpeg.AudioEncoderSpec
import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.EncoderId
import io.github.yuroyami.kiteffmpeg.Rational
import io.github.yuroyami.kiteffmpeg.VideoEncoderSpec
import io.github.yuroyami.kiteffmpeg.VideoSize

/** How a picture is encoded. What is not set comes from the input. */
public class VideoSettings private constructor(private var spec: VideoEncoderSpec) {
    /** The largest picture that is written. A larger one is made smaller and keeps its shape. */
    public fun maxSize(width: Int, height: Int): VideoSettings = with { it.copy(maxSize = VideoSize(width, height)) }

    /** The bits per second. */
    public fun bitrate(bitsPerSecond: Long): VideoSettings = with { it.copy(bitrateBps = bitsPerSecond) }

    /** The pictures per second. */
    public fun frameRate(framesPerSecond: Int): VideoSettings = frameRate(framesPerSecond, 1)

    /** The pictures per second as a fraction, such as 30000 and 1001 for 29.97. */
    public fun frameRate(numerator: Int, denominator: Int): VideoSettings = with { it.copy(frameRate = Rational(numerator, denominator)) }

    /** How many pictures lie between two that a player can start at, at most. */
    public fun keyframeInterval(frames: Int): VideoSettings = with { it.copy(keyframeIntervalFrames = frames) }

    /** The encoder by the name that FFmpeg gives it, such as `h264_nvenc`, in place of the one that the library picks. */
    public fun encoder(name: String): VideoSettings = with { it.copy(encoder = EncoderId(name)) }

    /** An option of the encoder by its name in FFmpeg, such as `preset`. */
    public fun option(name: String, value: String): VideoSettings = with { it.copy(options = it.options + (name to value)) }

    private fun with(change: (VideoEncoderSpec) -> VideoEncoderSpec): VideoSettings = apply { spec = change(spec) }

    internal fun toSpec(): VideoEncoderSpec = spec

    /** Where the settings start. */
    public companion object {
        /** Settings for [codec]. */
        @JvmStatic
        public fun of(codec: VideoCodec): VideoSettings = VideoSettings(VideoEncoderSpec(codec.id))

        /** Settings for the format that FFmpeg calls [codec], such as `prores`. */
        @JvmStatic
        public fun of(codec: String): VideoSettings = VideoSettings(VideoEncoderSpec(CodecId(codec)))
    }
}

/** How sound is encoded. What is not set comes from the input. */
public class AudioSettings private constructor(private var spec: AudioEncoderSpec) {
    /** The bits per second. */
    public fun bitrate(bitsPerSecond: Long): AudioSettings = with { it.copy(bitrateBps = bitsPerSecond) }

    /** The samples per second, such as 48000. */
    public fun sampleRate(samplesPerSecond: Int): AudioSettings = with { it.copy(sampleRate = samplesPerSecond) }

    /** How many channels: 1 for mono, 2 for stereo. */
    public fun channels(count: Int): AudioSettings = with { it.copy(channels = count) }

    /** The encoder by the name that FFmpeg gives it, in place of the one that the library picks. */
    public fun encoder(name: String): AudioSettings = with { it.copy(encoder = EncoderId(name)) }

    /** An option of the encoder by its name in FFmpeg. */
    public fun option(name: String, value: String): AudioSettings = with { it.copy(options = it.options + (name to value)) }

    private fun with(change: (AudioEncoderSpec) -> AudioEncoderSpec): AudioSettings = apply { spec = change(spec) }

    internal fun toSpec(): AudioEncoderSpec = spec

    /** Where the settings start. */
    public companion object {
        /** Settings for [codec]. */
        @JvmStatic
        public fun of(codec: AudioCodec): AudioSettings = AudioSettings(AudioEncoderSpec(codec.id))

        /** Settings for the format that FFmpeg calls [codec], such as `alac`. */
        @JvmStatic
        public fun of(codec: String): AudioSettings = AudioSettings(AudioEncoderSpec(CodecId(codec)))
    }
}
