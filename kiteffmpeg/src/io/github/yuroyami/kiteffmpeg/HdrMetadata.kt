package io.github.yuroyami.kiteffmpeg

/**
 * The static HDR metadata a stream carries beside its colour tags. A tone mapper uses it to learn
 * how bright the content and the display it was graded on actually were, instead of assuming.
 */
public class HdrMetadata(
    /** The display the content was graded on, or null when the stream did not say. */
    public val masteringDisplay: MasteringDisplay? = null,
    /** The brightest pixel and brightest frame of the content, or null when the stream did not say. */
    public val contentLight: ContentLightLevel? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HdrMetadata) return false
        return masteringDisplay == other.masteringDisplay &&
            contentLight == other.contentLight
    }

    override fun hashCode(): Int {
        var result = masteringDisplay.hashCode()
        result = 31 * result + contentLight.hashCode()
        return result
    }

    override fun toString(): String =
        "HdrMetadata(masteringDisplay=$masteringDisplay, contentLight=$contentLight)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        masteringDisplay: MasteringDisplay? = this.masteringDisplay,
        contentLight: ContentLightLevel? = this.contentLight,
    ): HdrMetadata = HdrMetadata(masteringDisplay, contentLight)
}

/**
 * The mastering display an HDR stream was graded on, as SMPTE ST 2086 describes it. Either half may
 * be missing, because a stream may declare one without the other.
 */
public data class MasteringDisplay(
    /** The display's primaries and white point, or null when the stream did not say. */
    val primaries: DisplayPrimaries?,
    /** The display's luminance range, or null when the stream did not say. */
    val luminance: LuminanceRange?,
)

/** Red, green and blue primaries and a white point, as CIE 1931 xy chromaticity coordinates. */
public data class DisplayPrimaries(
    /** The x coordinate of red. */
    val redX: Rational,
    /** The y coordinate of red. */
    val redY: Rational,
    /** The x coordinate of green. */
    val greenX: Rational,
    /** The y coordinate of green. */
    val greenY: Rational,
    /** The x coordinate of blue. */
    val blueX: Rational,
    /** The y coordinate of blue. */
    val blueY: Rational,
    /** The x coordinate of the white point. */
    val whiteX: Rational,
    /** The y coordinate of the white point. */
    val whiteY: Rational,
)

/**
 * A luminance range in candelas per square metre.
 *
 * @property min the darkest level
 * @property max the brightest level
 */
public data class LuminanceRange(val min: Rational, val max: Rational)

/**
 * Content light level, as CTA-861.3 describes it: [maxCll] is the brightest single pixel and
 * [maxFall] the brightest frame average, both in candelas per square metre.
 *
 * @property maxCll the brightest pixel of the whole video. 0 means that nobody measured it
 * @property maxFall the brightest picture of the whole video, by the average of its pixels. 0 means that nobody measured it
 */
public data class ContentLightLevel(val maxCll: Int, val maxFall: Int)
