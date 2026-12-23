package io.github.yuroyami.kiteffmpeg

/**
 * The HDR10+ metadata of one frame (SMPTE ST 2094-40), which [Frame.hdr10Plus] reads (#512). It says how bright
 * this scene is, where [HdrMetadata] describes the whole film, so a tone mapper can treat each scene alone.
 *
 * Light on the scale of the content goes from 0 to 1, where 1 is 10,000 candelas per square metre.
 */
public class Hdr10PlusMetadata(
    /** The brightest that the display this metadata was made for can show, in candelas per square metre. */
    public val targetDisplayLuminance: Double,
    /** One to three parts of the picture. The first one is the whole picture. */
    public val windows: List<Hdr10PlusWindow>,
) {
    override fun equals(other: Any?): Boolean =
        this === other || other is Hdr10PlusMetadata &&
            targetDisplayLuminance == other.targetDisplayLuminance &&
            windows == other.windows

    override fun hashCode(): Int = 31 * targetDisplayLuminance.hashCode() + windows.hashCode()

    override fun toString(): String = "Hdr10PlusMetadata(targetDisplayLuminance=$targetDisplayLuminance, windows=$windows)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        targetDisplayLuminance: Double = this.targetDisplayLuminance,
        windows: List<Hdr10PlusWindow> = this.windows,
    ): Hdr10PlusMetadata = Hdr10PlusMetadata(targetDisplayLuminance, windows)
}

/** One part of the picture and how bright it is. */
public class Hdr10PlusWindow(
    /** Where the part lies, or null for the whole picture. */
    public val bounds: Hdr10PlusBounds?,
    /** The highest red, green and blue of the part, each from 0 to 1. */
    public val maxScl: List<Double>,
    /** The average over the pixels of the highest of their three components, from 0 to 1. */
    public val averageMaxRgb: Double,
    /** How the highest component of a pixel is spread over the part, lowest percentage first. */
    public val percentiles: List<Hdr10PlusPercentile>,
    /** The curve that maps this part onto the target display, or null when the metadata gives none. */
    public val toneCurve: Hdr10PlusToneCurve? = null,
) {
    override fun equals(other: Any?): Boolean =
        this === other || other is Hdr10PlusWindow &&
            bounds == other.bounds &&
            maxScl == other.maxScl &&
            averageMaxRgb == other.averageMaxRgb &&
            percentiles == other.percentiles &&
            toneCurve == other.toneCurve

    override fun hashCode(): Int {
        var result = bounds.hashCode()
        result = 31 * result + maxScl.hashCode()
        result = 31 * result + averageMaxRgb.hashCode()
        result = 31 * result + percentiles.hashCode()
        result = 31 * result + toneCurve.hashCode()
        return result
    }

    override fun toString(): String =
        "Hdr10PlusWindow(bounds=$bounds, maxScl=$maxScl, averageMaxRgb=$averageMaxRgb, percentiles=$percentiles, toneCurve=$toneCurve)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        bounds: Hdr10PlusBounds? = this.bounds,
        maxScl: List<Double> = this.maxScl,
        averageMaxRgb: Double = this.averageMaxRgb,
        percentiles: List<Hdr10PlusPercentile> = this.percentiles,
        toneCurve: Hdr10PlusToneCurve? = this.toneCurve,
    ): Hdr10PlusWindow = Hdr10PlusWindow(bounds, maxScl, averageMaxRgb, percentiles, toneCurve)
}

/**
 * The first and the last column and row of a part of the picture, in pixels.
 *
 * @property left the first column
 * @property top the first row
 * @property right the last column, which belongs to the part
 * @property bottom the last row, which belongs to the part
 */
public data class Hdr10PlusBounds(val left: Int, val top: Int, val right: Int, val bottom: Int)

/**
 * [percentage] percent of the pixels have no component above [value], which goes from 0 to 1.
 *
 * @property percentage the share of the pixels, 0 to 100
 * @property value the brightest component that they reach, 0 to 1, where 1 is 10,000 candelas per square metre
 */
public data class Hdr10PlusPercentile(val percentage: Int, val value: Double)

/**
 * A curve that is a line up to the knee and a Bezier curve after it. The knee and the anchors go from 0 to 1,
 * where 1 is the brightest of the content across and of the target display upwards.
 *
 * @property kneeX where the line ends, in the brightness of the content
 * @property kneeY the brightness of the display there
 * @property anchors the control points of the Bezier curve between the knee and the top, from dark to bright
 */
public data class Hdr10PlusToneCurve(val kneeX: Double, val kneeY: Double, val anchors: List<Double>)

/** The ints of one window, and of the whole, in the layout of `ffkmp_frame_hdr10plus`. */
private const val WINDOW_INTS = 94
internal const val HDR10_PLUS_INTS: Int = 3 + 3 * WINDOW_INTS

/** Reads the layout that `ffkmp_frame_hdr10plus` writes, which its header comment states. */
internal fun hdr10PlusMetadataOf(ints: IntArray): Hdr10PlusMetadata {
    fun ratio(at: Int): Double = if (ints[at + 1] == 0) 0.0 else ints[at].toDouble() / ints[at + 1]
    return Hdr10PlusMetadata(
        targetDisplayLuminance = ratio(1),
        windows = List(ints[0]) { index ->
            val at = 3 + index * WINDOW_INTS
            Hdr10PlusWindow(
                bounds = if (index == 0) null else Hdr10PlusBounds(ints[at], ints[at + 1], ints[at + 2], ints[at + 3]),
                maxScl = List(3) { ratio(at + 4 + 2 * it) },
                averageMaxRgb = ratio(at + 10),
                percentiles = List(ints[at + 12]) { Hdr10PlusPercentile(ints[at + 13 + 3 * it], ratio(at + 14 + 3 * it)) },
                toneCurve = if (ints[at + 58] == 0) null else Hdr10PlusToneCurve(
                    kneeX = ratio(at + 59),
                    kneeY = ratio(at + 61),
                    anchors = List(ints[at + 63]) { ratio(at + 64 + 2 * it) },
                ),
            )
        },
    )
}
