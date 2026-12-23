package io.github.yuroyami.kiteffmpeg

/**
 * How a stream's pictures hold the views of two eyes, as its container states it: in MP4 or MOV
 * through the stereoscopic video box or Apple's video extension box, in Matroska through the
 * track's `StereoMode`. FFmpeg reads it into the stream's `AVStereo3D` and splits nothing, so a
 * renderer that draws the picture whole shows both views side by side or one above the other.
 */
public class Stereo3D(
    /** How the two views are packed into each picture. */
    public val type: Stereo3DType,
    /** True when the right or bottom view is the left eye's, the reverse of what [type] draws. */
    public val inverted: Boolean,
    /** Which views the pictures hold. */
    public val view: Stereo3DView,
    /** The eye whose view to show when drawing in 2D, or null when the container names neither. */
    public val primaryEye: StereoEye?,
    /** The distance between the centres of the camera's two lenses in micrometres, or null when unstated. */
    public val baselineMicrometres: Long?,
    /**
     * How far to shift the two views against each other, which moves the plane that appears at
     * the screen's depth, from -1 to 1. Zero when the container states none.
     */
    public val horizontalDisparityAdjustment: Rational,
    /** The horizontal field of view in degrees, or null when unstated. */
    public val horizontalFieldOfView: Rational?,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Stereo3D) return false
        return type == other.type &&
            inverted == other.inverted &&
            view == other.view &&
            primaryEye == other.primaryEye &&
            baselineMicrometres == other.baselineMicrometres &&
            horizontalDisparityAdjustment == other.horizontalDisparityAdjustment &&
            horizontalFieldOfView == other.horizontalFieldOfView
    }

    override fun hashCode(): Int {
        var result = type.hashCode()
        result = 31 * result + inverted.hashCode()
        result = 31 * result + view.hashCode()
        result = 31 * result + primaryEye.hashCode()
        result = 31 * result + baselineMicrometres.hashCode()
        result = 31 * result + horizontalDisparityAdjustment.hashCode()
        result = 31 * result + horizontalFieldOfView.hashCode()
        return result
    }

    override fun toString(): String =
        "Stereo3D(type=$type, inverted=$inverted, view=$view, primaryEye=$primaryEye, baselineMicrometres=$baselineMicrometres, horizontalDisparityAdjustment=$horizontalDisparityAdjustment, horizontalFieldOfView=$horizontalFieldOfView)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        type: Stereo3DType = this.type,
        inverted: Boolean = this.inverted,
        view: Stereo3DView = this.view,
        primaryEye: StereoEye? = this.primaryEye,
        baselineMicrometres: Long? = this.baselineMicrometres,
        horizontalDisparityAdjustment: Rational = this.horizontalDisparityAdjustment,
        horizontalFieldOfView: Rational? = this.horizontalFieldOfView,
    ): Stereo3D = Stereo3D(type, inverted, view, primaryEye, baselineMicrometres, horizontalDisparityAdjustment, horizontalFieldOfView)
}

/** How two views are packed into each picture, FFmpeg's `AVStereo3DType`. */
public sealed class Stereo3DType {
    /** One view, as the container states outright. */
    public data object Monoscopic : Stereo3DType()

    /** The left eye's view in the left half and the right eye's in the right half. */
    public data object SideBySide : Stereo3DType()

    /** The left eye's view in the top half and the right eye's in the bottom half. */
    public data object TopBottom : Stereo3DType()

    /** Whole pictures for each eye in turn. */
    public data object FrameSequence : Stereo3DType()

    /** The two views in alternate pixels, as a checkerboard. */
    public data object Checkerboard : Stereo3DType()

    /** Side by side, to be scaled up in a checkerboard pattern. */
    public data object SideBySideQuincunx : Stereo3DType()

    /** The two views in alternate rows. */
    public data object Lines : Stereo3DType()

    /** The two views in alternate columns. */
    public data object Columns : Stereo3DType()

    /** Two views, packed in a way the container does not say. */
    public data object Unspecified : Stereo3DType()

    /**
     * A packing that has no name here, as FFmpeg's number in [avValue].
     *
     * @property avValue the value of `AVStereo3DType`
     */
    public data class Other(val avValue: Int) : Stereo3DType()
}

/** Which views a stream's pictures hold, FFmpeg's `AVStereo3DView`. */
public sealed class Stereo3DView {
    /** Both, packed as [Stereo3D.type] says. */
    public data object Packed : Stereo3DView()

    /** Only the left eye's. */
    public data object Left : Stereo3DView()

    /** Only the right eye's. */
    public data object Right : Stereo3DView()

    /** The container does not say. */
    public data object Unspecified : Stereo3DView()

    /**
     * A view that has no name here, as FFmpeg's number in [avValue].
     *
     * @property avValue the value of `AVStereo3DView`
     */
    public data class Other(val avValue: Int) : Stereo3DView()
}

/** One eye. */
public enum class StereoEye {
    Left,
    Right,
}

/** How many ints `ffkmp_codecpar_stereo3d` writes. */
internal const val STEREO3D_INTS: Int = 9

/**
 * The layout the C helper wrote, every backend's one reading of it: FFmpeg's packing, 1 when the
 * views are inverted, the view, the primary eye, the bits of the unsigned baseline, and the
 * numerator and denominator of the disparity adjustment and of the field of view. A packing or
 * a view without a name keeps its number, and an eye without one reads as unstated. FFmpeg's one reader of the two fractions gives each a fixed positive
 * denominator, so one that is not positive reads as unstated rather than as a [Rational] that may
 * not exist.
 */
internal fun stereo3dOf(ints: IntArray): Stereo3D? {
    if (ints.size < STEREO3D_INTS) return null
    val type = when (ints[0]) {
        0 -> Stereo3DType.Monoscopic
        1 -> Stereo3DType.SideBySide
        2 -> Stereo3DType.TopBottom
        3 -> Stereo3DType.FrameSequence
        4 -> Stereo3DType.Checkerboard
        5 -> Stereo3DType.SideBySideQuincunx
        6 -> Stereo3DType.Lines
        7 -> Stereo3DType.Columns
        8 -> Stereo3DType.Unspecified
        else -> Stereo3DType.Other(ints[0])
    }
    val view = when (ints[2]) {
        0 -> Stereo3DView.Packed
        1 -> Stereo3DView.Left
        2 -> Stereo3DView.Right
        3 -> Stereo3DView.Unspecified
        else -> Stereo3DView.Other(ints[2])
    }
    val primaryEye = when (ints[3]) {
        1 -> StereoEye.Left
        2 -> StereoEye.Right
        else -> null
    }
    val baseline = ints[4].toLong() and 0xFFFFFFFFL
    return Stereo3D(
        type = type,
        inverted = ints[1] != 0,
        view = view,
        primaryEye = primaryEye,
        baselineMicrometres = baseline.takeIf { it != 0L },
        horizontalDisparityAdjustment = if (ints[6] > 0) Rational(ints[5], ints[6]) else Rational.Zero,
        horizontalFieldOfView = if (ints[7] != 0 && ints[8] > 0) Rational(ints[7], ints[8]) else null,
    )
}
