package io.github.yuroyami.kiteffmpeg.dsl

import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.EncoderId
import io.github.yuroyami.kiteffmpeg.PixelFormat
import io.github.yuroyami.kiteffmpeg.Rational
import io.github.yuroyami.kiteffmpeg.VideoEncoderSpec

/**
 * An animated PNG (APNG): a moving picture with transparency that loses nothing, where a GIF has 256 colours and pixels that
 * are there or not (#548). [spec] goes to the encoder and [muxOptions] to the output:
 *
 * ```kotlin
 * val sticker = AnimatedPng(frameRate = Rational(15, 1))
 * Transcoder.transcode(MediaInput.path("clip.mp4"), MediaOutput.path("clip.apng", sticker.muxOptions), TranscodeOptions(sticker.spec))
 * ```
 *
 * A file name that ends in `.apng` picks the container. For one that ends in `.png`, name the format `apng` beside it.
 * [Encoder settings][VideoEncoderSpec.options] can set `pred` to `mixed` for a smaller file that takes longer to write.
 *
 * @property frameRate the pictures a second. Null keeps the rate of the source
 * @property plays how many times the animation plays, up to 65535. 0 plays it for ever
 */
public class AnimatedPng @Throws(IllegalArgumentException::class) public constructor(
    public val frameRate: Rational? = null,
    public val plays: Int = 0,
) {
    init {
        require(frameRate == null || frameRate.num > 0 && frameRate.den > 0) { "a frame rate is positive, got $frameRate" }
        require(plays in 0..65535) { "an animated PNG plays 0 to 65535 times, got $plays" }
    }

    /** The encoder: `apng` with transparency (`rgba`) at [frameRate]. Copy it to set a size, or `rgb24` for a clip without transparency. */
    public val spec: VideoEncoderSpec
        get() = VideoEncoderSpec(CodecId.Apng, pixelFormat = PixelFormat.Rgba, frameRate = frameRate, encoder = EncoderId.Apng)

    /** The options of the output, which hold [plays]. */
    public val muxOptions: MuxOptions get() = MuxOptions(options = mapOf("plays" to "$plays"))

    override fun equals(other: Any?): Boolean = other is AnimatedPng && frameRate == other.frameRate && plays == other.plays

    override fun hashCode(): Int = 31 * frameRate.hashCode() + plays

    override fun toString(): String = "AnimatedPng(frameRate=$frameRate, plays=$plays)"

    /** Returns a copy of this value with the given properties replaced. */
    @Throws(IllegalArgumentException::class)
    public fun copy(frameRate: Rational? = this.frameRate, plays: Int = this.plays): AnimatedPng = AnimatedPng(frameRate, plays)
}
