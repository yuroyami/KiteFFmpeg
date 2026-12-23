package io.github.yuroyami.kiteffmpeg.dsl

import io.github.yuroyami.kiteffmpeg.AudioEncoderSpec
import io.github.yuroyami.kiteffmpeg.EncoderId
import io.github.yuroyami.kiteffmpeg.FFmpegOption
import io.github.yuroyami.kiteffmpeg.VideoEncoderSpec

/**
 * Typed encoder settings, which [applyTo] writes into the options of a [VideoEncoderSpec].
 *
 * FFmpeg has no common option for speed, quality or a constant bit rate. x264 has `crf`, NVENC has `cq`,
 * VA-API has `rc_mode` and Media Foundation has `rate_control`. This class knows the option of each
 * encoder, so the same setting means the same thing in all of them, and a setting that an encoder does
 * not have is refused with the reason. When this build carries the encoder, its own list of options
 * ([io.github.yuroyami.kiteffmpeg.FFmpeg.options]) checks every value too. So what passes also opens, as far as
 * the device behind a hardware encoder can do it.
 *
 * Because the options differ, a setting other than [profile] and an average bit rate needs
 * [VideoEncoderSpec.encoder] to name the encoder.
 *
 * Rate control is one choice, so a quality and a constant bit rate cannot be asked for together.
 *
 * @property preset how much time the encoder spends for a smaller or better picture. x264, x265, SVT-AV1,
 *   libaom, libvpx, NVENC and AMF have such a scale.
 * @property profile the profile by the encoder's own name, such as `main` or `high`.
 * @property tune what the encoder tunes for, by its own name, such as `film` for x264, `ll` for NVENC or `ssim` for libvpx.
 * @property rateControl how the encoder spends bits. Null keeps the average of the spec.
 */
public class VideoEncoderTuning @Throws(IllegalArgumentException::class) public constructor(
    public val preset: EncoderPreset? = null,
    public val profile: String? = null,
    public val tune: String? = null,
    public val rateControl: RateControl? = null,
) {
    init {
        require(profile == null || profile.isNotBlank()) { "profile is blank; leave it null instead" }
        require(tune == null || tune.isNotBlank()) { "tune is blank; leave it null instead" }
    }

    /**
     * The options this tuning becomes for [encoder], by FFmpeg's names. A null encoder is the one that
     * FFmpeg or the transcoder picks, so only [profile] and an average bit rate have a meaning for it.
     *
     * @throws IllegalArgumentException when the encoder does not have a setting, or not this value of it.
     */
    @Throws(IllegalArgumentException::class)
    public fun compile(encoder: EncoderId?): Map<String, String> =
        compileTuning(this, encoder, encoder?.let(::optionsInThisBuild))

    /**
     * Returns [spec] with the compiled knobs merged in. Average and constant bitrate flow
     * through the spec's own `bitrateBps`; constant quality zeroes it so the encoder rates by
     * quality alone (FFmpeg reads a zero bit_rate as unset).
     *
     * @throws IllegalArgumentException when [compile] refuses a setting, or when the spec's options hold
     *   the same key.
     */
    @Throws(IllegalArgumentException::class)
    public fun applyTo(spec: VideoEncoderSpec): VideoEncoderSpec =
        applyTo(spec, spec.encoder?.let(::optionsInThisBuild))

    /** [applyTo] against the encoder options [known], or against no FFmpeg when they are null. */
    internal fun applyTo(spec: VideoEncoderSpec, known: List<FFmpegOption>?): VideoEncoderSpec {
        val compiled = compileTuning(this, spec.encoder, known)
        val collision = compiled.keys.firstOrNull { spec.options.containsKey(it) }
        require(collision == null) {
            "the typed knob '$collision' collides with the same key in the spec's options map; " +
                "keep one owner for it"
        }
        val bitrate = when (rateControl) {
            is RateControl.ConstantQuality -> 0L
            is RateControl.AverageBitrate -> rateControl.bitrateBps
            is RateControl.ConstantBitrate -> rateControl.bitrateBps
            null -> spec.bitrateBps
        }
        return spec.copy(bitrateBps = bitrate, options = spec.options + compiled)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is VideoEncoderTuning) return false
        return preset == other.preset &&
            profile == other.profile &&
            tune == other.tune &&
            rateControl == other.rateControl
    }

    override fun hashCode(): Int {
        var result = preset.hashCode()
        result = 31 * result + profile.hashCode()
        result = 31 * result + tune.hashCode()
        result = 31 * result + rateControl.hashCode()
        return result
    }

    override fun toString(): String =
        "VideoEncoderTuning(preset=$preset, profile=$profile, tune=$tune, rateControl=$rateControl)"

    /** Returns a copy of this value with the given properties replaced. */
    @Throws(IllegalArgumentException::class)
    public fun copy(
        preset: EncoderPreset? = this.preset,
        profile: String? = this.profile,
        tune: String? = this.tune,
        rateControl: RateControl? = this.rateControl,
    ): VideoEncoderTuning = VideoEncoderTuning(preset, profile, tune, rateControl)
}

/** Typed audio encoder settings, which [applyTo] folds into an [AudioEncoderSpec]. */
public class AudioEncoderTuning @Throws(IllegalArgumentException::class) public constructor(
    /** The profile by the encoder's own name, such as `aac_low`, or null for the encoder's choice. */
    public val profile: String? = null,
    /** Bits a second for all channels together, or null to keep the bit rate of the spec. */
    public val bitrateBps: Long? = null,
) {
    init {
        require(profile == null || profile.isNotBlank()) { "profile is blank; leave it null instead" }
        require(bitrateBps == null || bitrateBps > 0) {
            "bitrateBps must be positive, got $bitrateBps; leave it null to keep the spec's own"
        }
    }

    /** [spec] with these settings applied. Throws when a setting collides with the same key in the spec's options. */
    @Throws(IllegalArgumentException::class)
    public fun applyTo(spec: AudioEncoderSpec): AudioEncoderSpec {
        require(profile == null || !spec.options.containsKey("profile")) {
            "the typed knob 'profile' collides with the same key in the spec's options map; " +
                "keep one owner for it"
        }
        val options = profile?.let { spec.options + ("profile" to it) } ?: spec.options
        return spec.copy(bitrateBps = bitrateBps ?: spec.bitrateBps, options = options)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioEncoderTuning) return false
        return profile == other.profile &&
            bitrateBps == other.bitrateBps
    }

    override fun hashCode(): Int {
        var result = profile.hashCode()
        result = 31 * result + bitrateBps.hashCode()
        return result
    }

    override fun toString(): String =
        "AudioEncoderTuning(profile=$profile, bitrateBps=$bitrateBps)"

    /** Returns a copy of this value with the given properties replaced. */
    @Throws(IllegalArgumentException::class)
    public fun copy(
        profile: String? = this.profile,
        bitrateBps: Long? = this.bitrateBps,
    ): AudioEncoderTuning = AudioEncoderTuning(profile, bitrateBps)
}

/**
 * How much time an encoder spends, fastest first. A slower preset gives a smaller file or a better picture.
 *
 * The names are those of x264, and each encoder gets its own step for them: NVENC runs from `p1` for
 * [UltraFast] to `p7` for [VerySlow], AMF from `speed` to `high_quality`, and libvpx from its real-time mode
 * to its best one. An encoder with fewer than nine steps gives the same one to neighbours.
 */
public enum class EncoderPreset {
    UltraFast,
    SuperFast,
    VeryFast,
    Faster,
    Fast,
    Medium,
    Slow,
    Slower,
    VerySlow,
}

/** How an encoder spends bits. */
public sealed interface RateControl {
    /**
     * One quality for the whole video, and as many bits as that takes. A lower [crf] is a better picture in
     * every encoder. The scale is the encoder's own, so 23 is not the same picture in two of them: x264,
     * x265, NVENC, AMF and VA-API count to 51 for H.264 and HEVC, the VP9 and AV1 encoders to 63, and
     * FFmpeg's `mpeg4` and `mjpeg` from 1 to 31. VideoToolbox, MediaCodec and Media Foundation count a
     * percentage, on which 0 is 100 and 63 is 1.
     *
     * @property crf the quality on the scale of the encoder
     */
    public data class ConstantQuality @Throws(IllegalArgumentException::class) public constructor(val crf: Int) : RateControl {
        init {
            require(crf in 0..63) { "crf lives in 0..63, got $crf" }
        }
    }

    /**
     * The spec's plain bitrate field, made explicit.
     *
     * @property bitrateBps bits a second
     */
    public data class AverageBitrate @Throws(IllegalArgumentException::class) public constructor(val bitrateBps: Long) : RateControl {
        init {
            require(bitrateBps > 0) { "bitrateBps must be positive, got $bitrateBps" }
        }
    }

    /**
     * Holds the rate at every moment, for a channel that carries no more and no less. Each encoder has its
     * own switch for it. x264, x265, NVENC, AMF and FFmpeg's `mpeg4` also fill up a quiet scene. The others may
     * stay below the rate there. VideoToolbox needs macOS 13, and refuses to open where it cannot.
     *
     * @property bitrateBps bits a second
     */
    public data class ConstantBitrate @Throws(IllegalArgumentException::class) public constructor(val bitrateBps: Long) : RateControl {
        init {
            require(bitrateBps > 0) { "bitrateBps must be positive, got $bitrateBps" }
        }
    }
}
