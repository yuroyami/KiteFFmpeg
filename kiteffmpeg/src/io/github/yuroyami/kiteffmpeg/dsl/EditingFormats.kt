package io.github.yuroyami.kiteffmpeg.dsl

import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.EncoderId
import io.github.yuroyami.kiteffmpeg.PixelFormat
import io.github.yuroyami.kiteffmpeg.VideoEncoderSpec

/** How much of the picture a ProRes file keeps. The rates are those of Apple for 1920x1080 at 30 pictures a second. */
public enum class ProResProfile(internal val ff: String, internal val format: PixelFormat) {
    /** ProRes 422 Proxy, 45 Mbit/s, for editing in place of a larger file. */
    Proxy("proxy", PixelFormat.Yuv422p10le),

    /** ProRes 422 LT, 102 Mbit/s. */
    Lt("lt", PixelFormat.Yuv422p10le),

    /** ProRes 422, 147 Mbit/s. */
    Standard("standard", PixelFormat.Yuv422p10le),

    /** ProRes 422 HQ, 220 Mbit/s, which most studios ask for. */
    Hq("hq", PixelFormat.Yuv422p10le),

    /** ProRes 4444, 330 Mbit/s, with the full colour of each pixel and, when asked for, transparency. */
    ProRes4444("4444", PixelFormat.Yuv444p10le),

    /** ProRes 4444 XQ, 500 Mbit/s, for pictures with a very wide range of light. */
    ProRes4444Xq("4444xq", PixelFormat.Yuv444p10le),
}

/**
 * Settings of a ProRes output, which [applyTo] writes into a [VideoEncoderSpec] (#564). ProRes goes into a MOV or an MXF.
 *
 * ```kotlin
 * val spec = ProResTuning(ProResProfile.Hq).applyTo(VideoEncoderSpec(CodecId.ProRes))
 * ```
 *
 * The range is limited, as every reader of ProRes takes it, and a source with full range is converted. In 4:2:2 the encoder
 * makes the right edge of a picture with an odd width green, so scale or crop to an even one first.
 *
 * @property profile how much of the picture the file keeps
 * @property keepsAlpha whether the output has transparency, which only the two 4444 profiles hold. FFmpeg's encoder reads
 *   pictures of 10 bits and writes 16 bits of transparency
 */
public class ProResTuning @Throws(IllegalArgumentException::class) public constructor(
    public val profile: ProResProfile = ProResProfile.Standard,
    public val keepsAlpha: Boolean = false,
) {
    init {
        require(!keepsAlpha || profile.format == PixelFormat.Yuv444p10le) { "ProRes $profile holds no transparency; take ProRes4444 or ProRes4444Xq" }
    }

    /**
     * [spec] with FFmpeg's `prores_ks`, this profile and the 10-bit pixel format that goes with it.
     *
     * @throws IllegalArgumentException when the spec is for another format, or when its options hold a key of this one
     */
    @Throws(IllegalArgumentException::class)
    public fun applyTo(spec: VideoEncoderSpec): VideoEncoderSpec {
        val options = mapOf("profile" to profile.ff) + if (keepsAlpha) mapOf("alpha_bits" to "16") else emptyMap()
        return spec.with(CodecId.ProRes, EncoderId.ProResKs, options).copy(pixelFormat = if (keepsAlpha) PixelFormat("yuva444p10le") else profile.format)
    }

    override fun equals(other: Any?): Boolean = other is ProResTuning && profile == other.profile && keepsAlpha == other.keepsAlpha

    override fun hashCode(): Int = 31 * profile.hashCode() + keepsAlpha.hashCode()

    override fun toString(): String = "ProResTuning(profile=$profile, keepsAlpha=$keepsAlpha)"

    /** Returns a copy of this value with the given properties replaced. */
    @Throws(IllegalArgumentException::class)
    public fun copy(profile: ProResProfile = this.profile, keepsAlpha: Boolean = this.keepsAlpha): ProResTuning = ProResTuning(profile, keepsAlpha)
}

/** How much of the picture a DNxHR file keeps. The rates are about those for 1920x1080 at 30 pictures a second. */
public enum class DnxhrProfile(internal val ff: String, internal val format: PixelFormat) {
    /** Low bandwidth, 45 Mbit/s and 8 bits, for editing in place of a larger file. */
    Lb("dnxhr_lb", PixelFormat.Yuv422p),

    /** Standard quality, 145 Mbit/s and 8 bits. */
    Sq("dnxhr_sq", PixelFormat.Yuv422p),

    /** High quality, 220 Mbit/s and 8 bits. */
    Hq("dnxhr_hq", PixelFormat.Yuv422p),

    /** High quality with 10 bits, 220 Mbit/s. */
    Hqx("dnxhr_hqx", PixelFormat.Yuv422p10le),

    /** The full colour of each pixel with 10 bits, 440 Mbit/s. */
    Dnxhr444("dnxhr_444", PixelFormat.Yuv444p10le),
}

/**
 * Settings of a DNxHR output, which [applyTo] writes into a [VideoEncoderSpec] (#564). DNxHR goes into a MOV or an MXF, and
 * takes any size from 256x120 up.
 *
 * ```kotlin
 * val spec = DnxhrTuning(DnxhrProfile.Hqx).applyTo(VideoEncoderSpec(CodecId.Dnxhd))
 * ```
 *
 * @property profile how much of the picture the file keeps
 */
public class DnxhrTuning(public val profile: DnxhrProfile = DnxhrProfile.Sq) {
    /**
     * [spec] with FFmpeg's `dnxhd`, this profile and the pixel format that goes with it.
     *
     * @throws IllegalArgumentException when the spec is for another format, or when its options hold a key of this one
     */
    @Throws(IllegalArgumentException::class)
    public fun applyTo(spec: VideoEncoderSpec): VideoEncoderSpec =
        spec.with(CodecId.Dnxhd, EncoderId.Dnxhd, mapOf("profile" to profile.ff)).copy(pixelFormat = profile.format)

    override fun equals(other: Any?): Boolean = other is DnxhrTuning && profile == other.profile

    override fun hashCode(): Int = profile.hashCode()

    override fun toString(): String = "DnxhrTuning(profile=$profile)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(profile: DnxhrProfile = this.profile): DnxhrTuning = DnxhrTuning(profile)
}

/**
 * Settings of an FFV1 output, which [applyTo] writes into a [VideoEncoderSpec] (#564). FFV1 loses nothing, so archives keep
 * films in it, mostly in Matroska. The output has version 3 of the format, which archives ask for.
 *
 * It keeps the pixels of [VideoEncoderSpec.pixelFormat]. Name the format of the source there, because the usual one,
 * `yuv420p`, drops bits and colour of a better source. A key frame interval of 1 makes each picture stand alone.
 *
 * ```kotlin
 * val spec = Ffv1Tuning(slices = 24).applyTo(
 *     VideoEncoderSpec(CodecId.Ffv1, pixelFormat = PixelFormat.Yuv422p10le, keyframeIntervalFrames = 1),
 * )
 * ```
 *
 * @property slices the parts of each picture that threads can encode and decode at the same time, and damage stays in one of
 *   them. They lie in rows, with as many in a row as there are rows, or up to twice as many: 1, 2, 4, 6, 9, 12, 15, 16, 24 and
 *   so on, up to 1024. A picture larger than 352x288 has 4 or more. Null lets FFmpeg choose
 * @property hasChecksums whether each slice carries a checksum, by which a reader finds damage
 */
public class Ffv1Tuning @Throws(IllegalArgumentException::class) public constructor(
    public val slices: Int? = null,
    public val hasChecksums: Boolean = true,
) {
    init {
        require(slices == null || slices <= 1024 && (1..32).any { rows -> slices % rows == 0 && slices / rows in rows..2 * rows }) {
            "FFV1 has no $slices slices in rows; take a number such as 4, 6, 9, 12, 16 or 24"
        }
    }

    /**
     * [spec] with FFmpeg's `ffv1` and these settings.
     *
     * @throws IllegalArgumentException when the spec is for another format, or when its options hold a key of this one
     */
    @Throws(IllegalArgumentException::class)
    public fun applyTo(spec: VideoEncoderSpec): VideoEncoderSpec {
        val options = mapOf("level" to "3", "slicecrc" to if (hasChecksums) "1" else "0") + (slices?.let { mapOf("slices" to "$it") } ?: emptyMap())
        return spec.with(CodecId.Ffv1, EncoderId.Ffv1, options)
    }

    override fun equals(other: Any?): Boolean = other is Ffv1Tuning && slices == other.slices && hasChecksums == other.hasChecksums

    override fun hashCode(): Int = 31 * slices.hashCode() + hasChecksums.hashCode()

    override fun toString(): String = "Ffv1Tuning(slices=$slices, hasChecksums=$hasChecksums)"

    /** Returns a copy of this value with the given properties replaced. */
    @Throws(IllegalArgumentException::class)
    public fun copy(slices: Int? = this.slices, hasChecksums: Boolean = this.hasChecksums): Ffv1Tuning = Ffv1Tuning(slices, hasChecksums)
}

/** This spec with [encoder] and [added], when it is for [codec] and holds none of the keys itself. */
private fun VideoEncoderSpec.with(codec: CodecId, encoder: EncoderId, added: Map<String, String>): VideoEncoderSpec {
    require(this.codec == codec) { "these settings are for ${codec.name}, and the spec is for ${this.codec.name}" }
    require(this.encoder == null || this.encoder == encoder) { "these settings are for the encoder '${encoder.name}', and the spec names '${this.encoder?.name}'" }
    val collision = added.keys.firstOrNull { it in options }
    require(collision == null) { "the typed setting '$collision' collides with the same key in the spec's options map; keep one owner for it" }
    return copy(encoder = encoder, options = options + added)
}
