package io.github.yuroyami.kiteffmpeg.dsl

import io.github.yuroyami.kiteffmpeg.SampleFormat
import io.github.yuroyami.kiteffmpeg.filterGraphRefusal
import io.github.yuroyami.kiteffmpeg.FFmpeg
import io.github.yuroyami.kiteffmpeg.FFmpegError
import io.github.yuroyami.kiteffmpeg.FFmpegException
import io.github.yuroyami.kiteffmpeg.PixelFormat
import io.github.yuroyami.kiteffmpeg.Rational
import kotlin.math.log10

/**
 * One filter of a [FilterChain], as a value. [compile] gives the text that FFmpeg reads, so you can print it.
 *
 * There are 28 typed steps, 18 for pictures and 10 for sound. [Raw] carries any other filter as text.
 * [FilterChain.requireAvailable] tells before the work whether this FFmpeg has every filter of the typed steps. It
 * cannot look into a [Raw] step.
 */
public sealed interface FilterStep {
    /** The FFmpeg filter name, for capability checks. Null for [Raw], whose content is opaque. */
    public val filterName: String?

    /** The compiled `name=args` fragment, exactly as it joins the description string. */
    @Throws(IllegalArgumentException::class)
    public fun compile(): String
}

/** A step for a video chain. [Raw] is one too. */
public sealed interface VideoStep : FilterStep

/** A step for an audio chain. [Raw] is one too. */
public sealed interface AudioStep : FilterStep

/** Kotlin/JS renders an integral Double without `.0`; keep generated FFmpeg text target-stable. */
internal fun Double.ffmpegText(): String {
    val rendered = toString()
    return if (isFinite() && '.' !in rendered && 'e' !in rendered && 'E' !in rendered) "$rendered.0" else rendered
}

// --- Video steps ------------------------------------------------------------------------------

/**
 * Scales to [width] by [height] pixels.
 *
 * -2 on one side keeps the shape of the picture and rounds that side to an even number, which is what
 * a video encoder needs. -1 keeps the shape without the rounding, so 1920x800 at a width of 1280 gets
 * 533 rows, and an encoder refuses them or drops one. 0 is the size of the input.
 *
 * @property width the new width in pixels, or 0, -1 or -2
 * @property height the new height in pixels, or 0, -1 or -2
 */
public class Scale(public val width: Int, public val height: Int) : VideoStep {
    override val filterName: String get() = "scale"
    override fun compile(): String = "scale=$width:$height"

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Scale) return false
        return width == other.width &&
            height == other.height
    }

    override fun hashCode(): Int {
        var result = width.hashCode()
        result = 31 * result + height.hashCode()
        return result
    }

    override fun toString(): String = "Scale(width=$width, height=$height)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(width: Int = this.width, height: Int = this.height): Scale = Scale(width, height)
}

/** Crops to [width] by [height] pixels at [x] and [y]. An offset that is null centres the crop on that axis. */
public class Crop @Throws(IllegalArgumentException::class) public constructor(
    /** The width that stays, in pixels. */
    public val width: Int,
    /** The height that stays, in pixels. */
    public val height: Int,
    /** Columns to leave out at the left, or null for the middle. */
    public val x: Int? = null,
    /** Rows to leave out at the top, or null for the middle. */
    public val y: Int? = null,
) : VideoStep {
    init {
        require((x ?: 0) >= 0 && (y ?: 0) >= 0) { "a crop starts inside the picture, so an offset is not negative; null centres it" }
    }

    override val filterName: String get() = "crop"
    override fun compile(): String = buildString {
        append("crop=").append(width).append(':').append(height)
        if (x != null) append(':').append(x)
        if (y != null) append(if (x != null) ":" else ":y=").append(y)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Crop) return false
        return width == other.width &&
            height == other.height &&
            x == other.x &&
            y == other.y
    }

    override fun hashCode(): Int {
        var result = width.hashCode()
        result = 31 * result + height.hashCode()
        result = 31 * result + x.hashCode()
        result = 31 * result + y.hashCode()
        return result
    }

    override fun toString(): String = "Crop(width=$width, height=$height, x=$x, y=$y)"

    /** Returns a copy of this value with the given properties replaced. */
    @Throws(IllegalArgumentException::class)
    public fun copy(
        width: Int = this.width,
        height: Int = this.height,
        x: Int? = this.x,
        y: Int? = this.y,
    ): Crop = Crop(width, height, x, y)
}

/**
 * Pads to [width] by [height] pixels with [color], with the input at [x] and [y]. An offset that is null
 * centres the input on that axis, and FFmpeg reads a negative one the same way.
 */
public class Pad(
    /** The whole width in pixels. */
    public val width: Int,
    /** The whole height in pixels. */
    public val height: Int,
    /** Columns of [color] at the left, or null for the middle. */
    public val x: Int? = null,
    /** Rows of [color] at the top, or null for the middle. */
    public val y: Int? = null,
    /** A colour name of FFmpeg, or `0xRRGGBB`, with `@` and an opacity of 0 to 1 behind it when needed. */
    public val color: String = "black",
) : VideoStep {
    override val filterName: String get() = "pad"
    override fun compile(): String {
        val px = if (x == null || x < 0) "(ow-iw)/2" else x.toString()
        val py = if (y == null || y < 0) "(oh-ih)/2" else y.toString()
        return "pad=$width:$height:$px:$py:${escapeFilterValue(color)}"
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Pad) return false
        return width == other.width &&
            height == other.height &&
            x == other.x &&
            y == other.y &&
            color == other.color
    }

    override fun hashCode(): Int {
        var result = width.hashCode()
        result = 31 * result + height.hashCode()
        result = 31 * result + x.hashCode()
        result = 31 * result + y.hashCode()
        result = 31 * result + color.hashCode()
        return result
    }

    override fun toString(): String = "Pad(width=$width, height=$height, x=$x, y=$y, color=$color)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        width: Int = this.width,
        height: Int = this.height,
        x: Int? = this.x,
        y: Int? = this.y,
        color: String = this.color,
    ): Pad = Pad(width, height, x, y, color)
}

/** A quarter turn for [Transpose], with or without a mirror. */
public enum class QuarterTurn(internal val transpose: String) {
    Clockwise("clock"),
    CounterClockwise("cclock"),
    ClockwiseWithFlip("clock_flip"),
    CounterClockwiseWithFlip("cclock_flip"),
}

/**
 * Turns the picture a quarter turn.
 *
 * @property turn which way, with or without a flip
 */
public class Transpose(public val turn: QuarterTurn) : VideoStep {
    override val filterName: String get() = "transpose"
    override fun compile(): String = "transpose=${turn.transpose}"

    override fun equals(other: Any?): Boolean = this === other || other is Transpose && turn == other.turn

    override fun hashCode(): Int = turn.hashCode()

    override fun toString(): String = "Transpose(turn=$turn)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(turn: QuarterTurn = this.turn): Transpose = Transpose(turn)
}

/**
 * Converts to the constant [rate], dropping or repeating frames.
 *
 * @property rate pictures a second
 */
public class Fps(public val rate: Rational) : VideoStep {
    override val filterName: String get() = "fps"
    override fun compile(): String = "fps=${rate.num}/${rate.den}"

    override fun equals(other: Any?): Boolean = this === other || other is Fps && rate == other.rate

    override fun hashCode(): Int = rate.hashCode()

    override fun toString(): String = "Fps(rate=$rate)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(rate: Rational = this.rate): Fps = Fps(rate)
}

/**
 * Converts the pixels to [format].
 *
 * @property format what comes out
 */
public class Format(public val format: PixelFormat) : VideoStep {
    override val filterName: String get() = "format"
    override fun compile(): String = "format=${format.name}"

    override fun equals(other: Any?): Boolean = this === other || other is Format && format == other.format

    override fun hashCode(): Int = format.hashCode()

    override fun toString(): String = "Format(format=$format)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(format: PixelFormat = this.format): Format = Format(format)
}

/** The deinterlacing filters [Deinterlace] can use. */
public enum class Deinterlacer(internal val ff: String) { Yadif("yadif"), Bwdif("bwdif") }

/** Deinterlaces with [with], into one picture for each frame. */
public class Deinterlace(
    /** Which filter does the work. */
    public val with: Deinterlacer = Deinterlacer.Bwdif,
    /** Makes a picture of each field, so 25 frames a second become 50 smoother ones. */
    public val perField: Boolean = false,
    /** Leaves the frames alone that the source does not mark as interlaced. */
    public val onlyInterlaced: Boolean = false,
) : VideoStep {
    override val filterName: String get() = with.ff
    override fun compile(): String = buildString {
        append(with.ff).append("=mode=").append(if (perField) "send_field" else "send_frame")
        if (onlyInterlaced) append(":deint=interlaced")
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Deinterlace) return false
        return with == other.with &&
            perField == other.perField &&
            onlyInterlaced == other.onlyInterlaced
    }

    override fun hashCode(): Int {
        var result = with.hashCode()
        result = 31 * result + perField.hashCode()
        result = 31 * result + onlyInterlaced.hashCode()
        return result
    }

    override fun toString(): String = "Deinterlace(with=$with, perField=$perField, onlyInterlaced=$onlyInterlaced)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        with: Deinterlacer = this.with,
        perField: Boolean = this.perField,
        onlyInterlaced: Boolean = this.onlyInterlaced,
    ): Deinterlace = Deinterlace(with, perField, onlyInterlaced)
}

/**
 * Draws the outline of a [width] by [height] box at [x] and [y], in [color], [thickness] pixels wide. With
 * [fill] the whole box has the colour, and [thickness] counts for nothing.
 */
public class DrawBox(
    /** The left edge of the box in pixels. */
    public val x: Int,
    /** The top edge of the box in pixels. */
    public val y: Int,
    /** The width of the box in pixels. */
    public val width: Int,
    /** The height of the box in pixels. */
    public val height: Int,
    /** A colour name of FFmpeg, or `0xRRGGBB`, with `@` and an opacity of 0 to 1 behind it when needed. */
    public val color: String = "red",
    /** How wide the outline is, in pixels. */
    public val thickness: Int = 3,
    /** True for a box that is one colour all over. */
    public val fill: Boolean = false,
) : VideoStep {
    override val filterName: String get() = "drawbox"
    override fun compile(): String =
        "drawbox=$x:$y:$width:$height:${escapeFilterValue(color)}:${if (fill) "fill" else thickness}"

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DrawBox) return false
        return x == other.x &&
            y == other.y &&
            width == other.width &&
            height == other.height &&
            color == other.color &&
            thickness == other.thickness &&
            fill == other.fill
    }

    override fun hashCode(): Int {
        var result = x.hashCode()
        result = 31 * result + y.hashCode()
        result = 31 * result + width.hashCode()
        result = 31 * result + height.hashCode()
        result = 31 * result + color.hashCode()
        result = 31 * result + thickness.hashCode()
        result = 31 * result + fill.hashCode()
        return result
    }

    override fun toString(): String = "DrawBox(x=$x, y=$y, width=$width, height=$height, color=$color, thickness=$thickness, fill=$fill)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        x: Int = this.x,
        y: Int = this.y,
        width: Int = this.width,
        height: Int = this.height,
        color: String = this.color,
        thickness: Int = this.thickness,
        fill: Boolean = this.fill,
    ): DrawBox = DrawBox(x, y, width, height, color, thickness, fill)
}

/** Mirrors the picture left to right. */
public data object Hflip : VideoStep {
    override val filterName: String get() = "hflip"
    override fun compile(): String = "hflip"
}

/** Turns the picture upside down, as a mirror under it shows it. */
public data object Vflip : VideoStep {
    override val filterName: String get() = "vflip"
    override fun compile(): String = "vflip"
}

/**
 * Turns the picture clockwise by [degrees], which can be any number. For a quarter turn, [Transpose] keeps every
 * pixel as it is. The corners that the picture leaves get [fillColor].
 */
public class Rotate @Throws(IllegalArgumentException::class) public constructor(
    /** The angle in degrees. A negative one turns the other way. */
    public val degrees: Double,
    /** Makes the picture as large as the turned one needs, in even numbers. Without it the size stays, and the corners are cut. */
    public val expand: Boolean = false,
    /** A colour name of FFmpeg, or `0xRRGGBB`. */
    public val fillColor: String = "black",
) : VideoStep {
    init {
        require(degrees.isFinite()) { "an angle is a finite number of degrees, got $degrees" }
    }

    override val filterName: String get() = "rotate"
    override fun compile(): String = buildString {
        val angle = degrees.ffmpegText() + "*PI/180"
        append("rotate=a=").append(angle)
        // The small step down keeps a quarter turn, whose cosine is not quite 0, from growing by two pixels.
        if (expand) append(":ow=2*ceil(rotw($angle)/2-0.001):oh=2*ceil(roth($angle)/2-0.001)")
        append(":c=").append(escapeFilterValue(fillColor))
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Rotate) return false
        return degrees.equals(other.degrees) &&
            expand == other.expand &&
            fillColor == other.fillColor
    }

    override fun hashCode(): Int {
        var result = degrees.hashCode()
        result = 31 * result + expand.hashCode()
        result = 31 * result + fillColor.hashCode()
        return result
    }

    override fun toString(): String = "Rotate(degrees=$degrees, expand=$expand, fillColor=$fillColor)"

    /** Returns a copy of this value with the given properties replaced. */
    @Throws(IllegalArgumentException::class)
    public fun copy(
        degrees: Double = this.degrees,
        expand: Boolean = this.expand,
        fillColor: String = this.fillColor,
    ): Rotate = Rotate(degrees, expand, fillColor)
}

/** Which way a [Fade] or an [Afade] goes. */
public enum class FadeDirection(internal val ff: String) {
    /** From the colour to the picture, or from silence to the sound. */
    In("in"),
    /** From the picture to the colour, or from the sound to silence. */
    Out("out"),
}

/**
 * Fades the picture in from [color] or out to it. A picture before a fade in, and one after a fade out, is
 * [color] alone. FFmpeg fades to another colour than black in RGB alone, so the frames come out in an RGB format
 * then. An encoder converts them, and a [Format] step after this one gives another reader the format it wants.
 */
public class Fade @Throws(IllegalArgumentException::class) public constructor(
    /** In or out. */
    public val direction: FadeDirection,
    /** How long the fade takes, in microseconds. */
    public val durationMicros: Long,
    /** When the fade starts, by the timestamps of the frames. */
    public val startMicros: Long = 0L,
    /** A colour name of FFmpeg, or `0xRRGGBB`. */
    public val color: String = "black",
) : VideoStep {
    init {
        require(durationMicros > 0) { "a fade takes longer than 0, got $durationMicros" }
        require(startMicros >= 0) { "a fade starts at 0 or later, got $startMicros" }
    }

    override val filterName: String get() = "fade"
    override fun compile(): String = "fade=t=${direction.ff}:st=${startMicros}us:d=${durationMicros}us:c=${escapeFilterValue(color)}"

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Fade) return false
        return direction == other.direction &&
            durationMicros == other.durationMicros &&
            startMicros == other.startMicros &&
            color == other.color
    }

    override fun hashCode(): Int {
        var result = direction.hashCode()
        result = 31 * result + durationMicros.hashCode()
        result = 31 * result + startMicros.hashCode()
        result = 31 * result + color.hashCode()
        return result
    }

    override fun toString(): String = "Fade(direction=$direction, durationMicros=$durationMicros, startMicros=$startMicros, color=$color)"

    /** Returns a copy of this value with the given properties replaced. */
    @Throws(IllegalArgumentException::class)
    public fun copy(
        direction: FadeDirection = this.direction,
        durationMicros: Long = this.durationMicros,
        startMicros: Long = this.startMicros,
        color: String = this.color,
    ): Fade = Fade(direction, durationMicros, startMicros, color)
}

/**
 * Keeps the pictures from [startMicros] to [endMicros], by the timestamps of the frames. A null end is open. The
 * timestamps stay as they are, so [SetPts.FromZero] behind it lets the part start at 0.
 */
public class Trim @Throws(IllegalArgumentException::class) public constructor(
    /** The first moment that stays, in microseconds. Null starts at the first frame. */
    public val startMicros: Long? = null,
    /** The first moment that goes, in microseconds: a frame at this time is left out. Null goes to the last frame. */
    public val endMicros: Long? = null,
) : VideoStep {
    init {
        require(startMicros != null || endMicros != null) { "a trim without a start and an end keeps everything; drop the step instead" }
        require(startMicros == null || endMicros == null || startMicros < endMicros) { "a trim ends after it starts, got $startMicros to $endMicros" }
    }

    override val filterName: String get() = "trim"
    override fun compile(): String = buildString {
        append("trim=")
        startMicros?.let { append("start=").append(it).append("us") }
        if (startMicros != null && endMicros != null) append(':')
        endMicros?.let { append("end=").append(it).append("us") }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Trim) return false
        return startMicros == other.startMicros &&
            endMicros == other.endMicros
    }

    override fun hashCode(): Int {
        var result = startMicros.hashCode()
        result = 31 * result + endMicros.hashCode()
        return result
    }

    override fun toString(): String = "Trim(startMicros=$startMicros, endMicros=$endMicros)"

    /** Returns a copy of this value with the given properties replaced. */
    @Throws(IllegalArgumentException::class)
    public fun copy(
        startMicros: Long? = this.startMicros,
        endMicros: Long? = this.endMicros,
    ): Trim = Trim(startMicros, endMicros)
}

/**
 * Gives each frame the timestamp that [expression] makes, in FFmpeg's own expression syntax: `PTS*2` plays at half
 * the speed, where `PTS` is the timestamp the frame has. It moves the pictures alone. For the sound there is [Atempo].
 */
public class SetPts @Throws(IllegalArgumentException::class) public constructor(
    /** The new timestamp, in the units of the old one. */
    public val expression: String,
) : VideoStep {
    public companion object {
        /** Lets the first frame start at 0 and moves the others by as much. */
        public val FromZero: SetPts = SetPts("PTS-STARTPTS")

        /** Plays the pictures [factor] times as fast: 2.0 takes half the time and 0.5 twice. */
        @Throws(IllegalArgumentException::class)
        public fun speed(factor: Double): SetPts {
            require(factor > 0.0 && factor.isFinite()) { "a speed is above 0, got $factor" }
            return SetPts("PTS/${factor.ffmpegText()}")
        }
    }

    init {
        require(expression.isNotBlank()) { "setpts needs an expression" }
    }

    override val filterName: String get() = "setpts"
    override fun compile(): String = "setpts=${escapeFilterValue(expression)}"

    override fun equals(other: Any?): Boolean = this === other || other is SetPts && expression == other.expression

    override fun hashCode(): Int = expression.hashCode()

    override fun toString(): String = "SetPts(expression=$expression)"

    /** Returns a copy of this value with the given properties replaced. */
    @Throws(IllegalArgumentException::class)
    public fun copy(expression: String = this.expression): SetPts = SetPts(expression)
}

/** Blurs the picture with a Gaussian of the width [sigma], in pixels, 0 to 1024. */
public class Gblur @Throws(IllegalArgumentException::class) public constructor(
    /** How far the blur reaches, in pixels. 0 changes nothing. */
    public val sigma: Double,
    /** The width of the blur from top to bottom. Null is [sigma]. */
    public val verticalSigma: Double? = null,
) : VideoStep {
    init {
        require(sigma in 0.0..1024.0) { "gblur accepts a sigma of 0 to 1024, got $sigma" }
        require(verticalSigma == null || verticalSigma in 0.0..1024.0) { "gblur accepts a vertical sigma of 0 to 1024, got $verticalSigma" }
    }

    override val filterName: String get() = "gblur"
    override fun compile(): String = "gblur=sigma=${sigma.ffmpegText()}" + verticalSigma?.let { ":sigmaV=${it.ffmpegText()}" }.orEmpty()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Gblur) return false
        return sigma.equals(other.sigma) &&
            verticalSigma == other.verticalSigma
    }

    override fun hashCode(): Int {
        var result = sigma.hashCode()
        result = 31 * result + verticalSigma.hashCode()
        return result
    }

    override fun toString(): String = "Gblur(sigma=$sigma, verticalSigma=$verticalSigma)"

    /** Returns a copy of this value with the given properties replaced. */
    @Throws(IllegalArgumentException::class)
    public fun copy(
        sigma: Double = this.sigma,
        verticalSigma: Double? = this.verticalSigma,
    ): Gblur = Gblur(sigma, verticalSigma)
}

/** Turns the hue by [degrees], and changes the saturation and the brightness. The defaults change nothing. */
public class Hue @Throws(IllegalArgumentException::class) public constructor(
    /** The turn on the colour wheel. 180 gives each hue its opposite. */
    public val degrees: Double = 0.0,
    /** -10 to 10: 0 is grey, and 1 leaves the picture as it is. */
    public val saturation: Double = 1.0,
    /** -10 to 10: 0 leaves the picture as it is. */
    public val brightness: Double = 0.0,
) : VideoStep {
    init {
        require(degrees.isFinite()) { "a hue is a finite number of degrees, got $degrees" }
        require(saturation in -10.0..10.0) { "hue accepts a saturation of -10 to 10, got $saturation" }
        require(brightness in -10.0..10.0) { "hue accepts a brightness of -10 to 10, got $brightness" }
    }

    override val filterName: String get() = "hue"
    override fun compile(): String = "hue=h=${degrees.ffmpegText()}:s=${saturation.ffmpegText()}:b=${brightness.ffmpegText()}"

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Hue) return false
        return degrees.equals(other.degrees) &&
            saturation.equals(other.saturation) &&
            brightness.equals(other.brightness)
    }

    override fun hashCode(): Int {
        var result = degrees.hashCode()
        result = 31 * result + saturation.hashCode()
        result = 31 * result + brightness.hashCode()
        return result
    }

    override fun toString(): String = "Hue(degrees=$degrees, saturation=$saturation, brightness=$brightness)"

    /** Returns a copy of this value with the given properties replaced. */
    @Throws(IllegalArgumentException::class)
    public fun copy(
        degrees: Double = this.degrees,
        saturation: Double = this.saturation,
        brightness: Double = this.brightness,
    ): Hue = Hue(degrees, saturation, brightness)
}

/**
 * How [ColorLevels] stretches one colour: [inputBlack] becomes [outputBlack], [inputWhite] becomes [outputWhite], and
 * what lies between them follows. 0 is black and 1 is full. The defaults change nothing.
 */
public class ChannelLevels @Throws(IllegalArgumentException::class) public constructor(
    /** -1 to 1. */
    public val inputBlack: Double = 0.0,
    /** -1 to 1. */
    public val inputWhite: Double = 1.0,
    /** 0 to 1. */
    public val outputBlack: Double = 0.0,
    /** 0 to 1. */
    public val outputWhite: Double = 1.0,
) {
    init {
        require(inputBlack in -1.0..1.0 && inputWhite in -1.0..1.0) { "colorlevels accepts an input of -1 to 1, got $inputBlack and $inputWhite" }
        require(outputBlack in 0.0..1.0 && outputWhite in 0.0..1.0) { "colorlevels accepts an output of 0 to 1, got $outputBlack and $outputWhite" }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ChannelLevels) return false
        return inputBlack.equals(other.inputBlack) &&
            inputWhite.equals(other.inputWhite) &&
            outputBlack.equals(other.outputBlack) &&
            outputWhite.equals(other.outputWhite)
    }

    override fun hashCode(): Int {
        var result = inputBlack.hashCode()
        result = 31 * result + inputWhite.hashCode()
        result = 31 * result + outputBlack.hashCode()
        result = 31 * result + outputWhite.hashCode()
        return result
    }

    override fun toString(): String = "ChannelLevels(inputBlack=$inputBlack, inputWhite=$inputWhite, outputBlack=$outputBlack, outputWhite=$outputWhite)"

    /** Returns a copy of this value with the given properties replaced. */
    @Throws(IllegalArgumentException::class)
    public fun copy(
        inputBlack: Double = this.inputBlack,
        inputWhite: Double = this.inputWhite,
        outputBlack: Double = this.outputBlack,
        outputWhite: Double = this.outputWhite,
    ): ChannelLevels = ChannelLevels(inputBlack, inputWhite, outputBlack, outputWhite)
}

/**
 * Stretches or squeezes the levels of the red, the green and the blue. `ColorLevels(ChannelLevels(inputBlack = 0.1))`
 * makes everything darker than a tenth black. The filter works on RGB, so the graph converts other pixels to it.
 */
public class ColorLevels(
    /** What happens to the red. */
    public val red: ChannelLevels,
    /** What happens to the green. */
    public val green: ChannelLevels,
    /** What happens to the blue. */
    public val blue: ChannelLevels,
) : VideoStep {
    /** The same levels for all three colours. */
    public constructor(all: ChannelLevels) : this(all, all, all)

    override val filterName: String get() = "colorlevels"
    override fun compile(): String = listOf("r" to red, "g" to green, "b" to blue).joinToString(":", "colorlevels=") { (name, levels) ->
        "${name}imin=${levels.inputBlack.ffmpegText()}:${name}imax=${levels.inputWhite.ffmpegText()}:" +
            "${name}omin=${levels.outputBlack.ffmpegText()}:${name}omax=${levels.outputWhite.ffmpegText()}"
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ColorLevels) return false
        return red == other.red &&
            green == other.green &&
            blue == other.blue
    }

    override fun hashCode(): Int {
        var result = red.hashCode()
        result = 31 * result + green.hashCode()
        result = 31 * result + blue.hashCode()
        return result
    }

    override fun toString(): String = "ColorLevels(red=$red, green=$green, blue=$blue)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        red: ChannelLevels = this.red,
        green: ChannelLevels = this.green,
        blue: ChannelLevels = this.blue,
    ): ColorLevels = ColorLevels(red, green, blue)
}

/** Declares the shape of a pixel, its width over its height, and leaves the pixels as they are. 1:1 is a square. */
public class SetSar @Throws(IllegalArgumentException::class) public constructor(
    /** The width of one pixel over its height. */
    public val ratio: Rational,
) : VideoStep {
    init {
        require(ratio.num > 0 && ratio.den > 0) { "the shape of a pixel is above 0, got $ratio" }
    }

    override val filterName: String get() = "setsar"
    override fun compile(): String = "setsar=sar=${ratio.num}/${ratio.den}:max=${maxOf(ratio.num, ratio.den, 100)}"

    override fun equals(other: Any?): Boolean = this === other || other is SetSar && ratio == other.ratio

    override fun hashCode(): Int = ratio.hashCode()

    override fun toString(): String = "SetSar(ratio=$ratio)"

    /** Returns a copy of this value with the given properties replaced. */
    @Throws(IllegalArgumentException::class)
    public fun copy(ratio: Rational = this.ratio): SetSar = SetSar(ratio)
}

// --- Audio steps ------------------------------------------------------------------------------

/**
 * Linear gain: 1.0 is unity, 0.5 is half amplitude.
 *
 * @property gain the factor for each sample. A negative one also turns the wave around
 */
public class Volume(public val gain: Double) : AudioStep {
    override val filterName: String get() = "volume"
    override fun compile(): String = "volume=${gain.ffmpegText()}"

    override fun equals(other: Any?): Boolean = this === other || other is Volume && gain.equals(other.gain)

    override fun hashCode(): Int = gain.hashCode()

    override fun toString(): String = "Volume(gain=$gain)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(gain: Double = this.gain): Volume = Volume(gain)
}

/**
 * Changes the tempo by the factor [tempo] and keeps the pitch. FFmpeg takes 0.5 to 100.
 *
 * @property tempo 2.0 plays twice as fast
 */
public class Atempo @Throws(IllegalArgumentException::class) public constructor(public val tempo: Double) : AudioStep {
    init {
        require(tempo in 0.5..100.0) { "atempo accepts 0.5 to 100, got $tempo" }
    }

    override val filterName: String get() = "atempo"
    override fun compile(): String = "atempo=${tempo.ffmpegText()}"

    override fun equals(other: Any?): Boolean = this === other || other is Atempo && tempo.equals(other.tempo)

    override fun hashCode(): Int = tempo.hashCode()

    override fun toString(): String = "Atempo(tempo=$tempo)"

    /** Returns a copy of this value with the given properties replaced. */
    @Throws(IllegalArgumentException::class)
    public fun copy(tempo: Double = this.tempo): Atempo = Atempo(tempo)
}

/**
 * Resamples to [sampleRate].
 *
 * @property sampleRate samples a second, for each channel
 */
public class Aresample(public val sampleRate: Int) : AudioStep {
    override val filterName: String get() = "aresample"
    override fun compile(): String = "aresample=$sampleRate"

    override fun equals(other: Any?): Boolean = this === other || other is Aresample && sampleRate == other.sampleRate

    override fun hashCode(): Int = sampleRate.hashCode()

    override fun toString(): String = "Aresample(sampleRate=$sampleRate)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(sampleRate: Int = this.sampleRate): Aresample = Aresample(sampleRate)
}

/**
 * A downmix or routing matrix: `Pan("stereo", "c0=FL+0.7*FC", "c1=FR+0.7*FC")`. The channel
 * expressions are FFmpeg's own pan syntax, escaped as one value because pan's separator is the
 * pipe, which the chain separator must not see.
 *
 * @property layout the channel layout that comes out, such as `stereo` or `5.1`
 * @property outputs one expression for each channel that comes out, such as `c0=FL+0.7*FC`
 */
public class Pan @Throws(IllegalArgumentException::class) public constructor(public val layout: String, public val outputs: List<String>) : AudioStep {
    /** The same, with the output expressions as separate arguments. */
    @Throws(IllegalArgumentException::class)
    public constructor(layout: String, vararg outputs: String) : this(layout, outputs.toList())

    init {
        require(outputs.isNotEmpty()) { "pan with no output expressions routes nothing" }
    }

    override val filterName: String get() = "pan"
    override fun compile(): String =
        "pan=${escapeFilterValue((listOf(layout) + outputs).joinToString("|"))}"

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Pan) return false
        return layout == other.layout &&
            outputs == other.outputs
    }

    override fun hashCode(): Int {
        var result = layout.hashCode()
        result = 31 * result + outputs.hashCode()
        return result
    }

    override fun toString(): String = "Pan(layout=$layout, outputs=$outputs)"

    /** Returns a copy of this value with the given properties replaced. */
    @Throws(IllegalArgumentException::class)
    public fun copy(layout: String = this.layout, outputs: List<String> = this.outputs): Pan = Pan(layout, outputs)
}

/** Pins the sample format, the rate or the channel layout that the next stage receives. */
public class AudioFormat(
    /**
     * The sample format to pin, typed. It was a raw String while [SampleFormat] already existed,
     * which is the one place in this DSL where a caller could spell a format FFmpeg would reject
     * and only find out at parse time. Still escaped on the way out: a value class holds whatever
     * it was constructed with.
     */
    public val sampleFormat: SampleFormat? = null,
    /** Samples a second, for each channel, or null to leave it as it is. */
    public val sampleRate: Int? = null,
    /** The name of a layout, such as `stereo` or `5.1`, or null to leave it as it is. */
    public val channelLayout: String? = null,
) : AudioStep {
    override val filterName: String get() = "aformat"
    override fun compile(): String {
        val args = buildList {
            // Escaped like every other value. This one alone was interpolated raw, one
            // line above a neighbour that did escape, so `AudioFormat(sampleFormat = "fltp,volume=0")`
            // silently appended a whole extra filter to the graph.
            sampleFormat?.let { add("sample_fmts=${escapeFilterValue(it.name)}") }
            sampleRate?.let { add("sample_rates=$it") }
            channelLayout?.let { add("channel_layouts=${escapeFilterValue(it)}") }
        }
        require(args.isNotEmpty()) { "aformat with every field absent pins nothing; drop the step instead" }
        return "aformat=${args.joinToString(":")}"
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioFormat) return false
        return sampleFormat == other.sampleFormat &&
            sampleRate == other.sampleRate &&
            channelLayout == other.channelLayout
    }

    override fun hashCode(): Int {
        var result = sampleFormat.hashCode()
        result = 31 * result + sampleRate.hashCode()
        result = 31 * result + channelLayout.hashCode()
        return result
    }

    override fun toString(): String = "AudioFormat(sampleFormat=$sampleFormat, sampleRate=$sampleRate, channelLayout=$channelLayout)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        sampleFormat: SampleFormat? = this.sampleFormat,
        sampleRate: Int? = this.sampleRate,
        channelLayout: String? = this.channelLayout,
    ): AudioFormat = AudioFormat(sampleFormat, sampleRate, channelLayout)
}

/**
 * EBU R128 loudness normalisation with the filter's own defaults: to an [integrated] loudness of -70 to -5
 * LUFS, below a [truePeak] of -9 to 0 dBTP, and to a loudness [range] of 1 to 50 LU.
 *
 * Without [measured] the filter guesses the loudness of what is still to come. It changes the gain as it
 * goes, works at 192000 Hz and hands out that rate, so name the rate you want on the graph. With [measured]
 * from a first pass over the same sound, one gain fits the whole of it, and the rate stays. The filter goes
 * back to the first way when that gain would lift the true peak above [truePeak], when the measured range
 * is wider than [range] or is 0, and with [linear] set to false.
 */
public class Loudnorm @Throws(IllegalArgumentException::class) public constructor(
    /** The loudness of the whole sound, in LUFS. */
    public val integrated: Double = -24.0,
    /** The highest peak between the samples, in dBTP. */
    public val truePeak: Double = -2.0,
    /** The distance between the quiet and the loud parts, in LU. */
    public val range: Double = 7.0,
    /** What a first pass measured. [LoudnessMeasurement.of] reads it from the tags of a frame. */
    public val measured: LoudnessMeasurement? = null,
    /** A gain in LU on top, for the way without one gain for all: -99 to 99. */
    public val offset: Double = 0.0,
    /** True for one gain for the whole sound, where [measured] allows it. */
    public val linear: Boolean = true,
) : AudioStep {
    init {
        require(integrated in -70.0..-5.0) { "loudnorm accepts an integrated loudness of -70 to -5 LUFS, got $integrated" }
        require(truePeak in -9.0..0.0) { "loudnorm accepts a true peak of -9 to 0 dBTP, got $truePeak" }
        require(range in 1.0..50.0) { "loudnorm accepts a loudness range of 1 to 50 LU, got $range" }
        require(offset in -99.0..99.0) { "loudnorm accepts an offset of -99 to 99 LU, got $offset" }
    }

    override val filterName: String get() = "loudnorm"
    override fun compile(): String = buildString {
        append("loudnorm=I=${integrated.ffmpegText()}:TP=${truePeak.ffmpegText()}:LRA=${range.ffmpegText()}")
        measured?.let {
            append(":measured_I=${it.integrated.ffmpegText()}:measured_TP=${it.truePeak.ffmpegText()}")
            append(":measured_LRA=${it.range.ffmpegText()}:measured_thresh=${it.threshold.ffmpegText()}")
        }
        if (offset != 0.0) append(":offset=${offset.ffmpegText()}")
        if (!linear) append(":linear=false")
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Loudnorm) return false
        return integrated.equals(other.integrated) &&
            truePeak.equals(other.truePeak) &&
            range.equals(other.range) &&
            measured == other.measured &&
            offset.equals(other.offset) &&
            linear == other.linear
    }

    override fun hashCode(): Int {
        var result = integrated.hashCode()
        result = 31 * result + truePeak.hashCode()
        result = 31 * result + range.hashCode()
        result = 31 * result + measured.hashCode()
        result = 31 * result + offset.hashCode()
        result = 31 * result + linear.hashCode()
        return result
    }

    override fun toString(): String = "Loudnorm(integrated=$integrated, truePeak=$truePeak, range=$range, measured=$measured, offset=$offset, linear=$linear)"

    /** Returns a copy of this value with the given properties replaced. */
    @Throws(IllegalArgumentException::class)
    public fun copy(
        integrated: Double = this.integrated,
        truePeak: Double = this.truePeak,
        range: Double = this.range,
        measured: LoudnessMeasurement? = this.measured,
        offset: Double = this.offset,
        linear: Boolean = this.linear,
    ): Loudnorm = Loudnorm(integrated, truePeak, range, measured, offset, linear)
}

/** The loudness of a whole sound, for the second pass of [Loudnorm]. */
public class LoudnessMeasurement @Throws(IllegalArgumentException::class) public constructor(
    /** The integrated loudness in LUFS, -99 to 0. */
    public val integrated: Double,
    /** The true peak in dBTP, -99 to 99. */
    public val truePeak: Double,
    /** The loudness range in LU, 0 to 99. */
    public val range: Double,
    /** The loudness below which a block does not count, in LUFS: 10 LU under the integrated loudness. */
    public val threshold: Double = (integrated - 10.0).coerceAtLeast(-99.0),
) {
    init {
        require(integrated in -99.0..0.0) { "an integrated loudness is -99 to 0 LUFS, got $integrated" }
        require(truePeak in -99.0..99.0) { "a true peak is -99 to 99 dBTP, got $truePeak" }
        require(range in 0.0..99.0) { "a loudness range is 0 to 99 LU, got $range" }
        require(threshold in -99.0..0.0) { "a loudness threshold is -99 to 0 LUFS, got $threshold" }
    }

    public companion object {
        /**
         * The measurement in the [tags] of a frame behind `ebur128=metadata=1:peak=true`. Each frame counts
         * all the sound up to its end, so the last one has the measurement of the whole. Null when a tag
         * is missing or holds no loudness.
         */
        public fun of(tags: Map<String, String>): LoudnessMeasurement? {
            fun number(name: String): Double? = tags["lavfi.r128.$name"]?.toDoubleOrNull()?.takeIf { it.isFinite() }
            // FFmpeg writes the peak as an amplitude, where 1 is full scale.
            val peak = number("true_peak")?.let { if (it > 0.0) (20 * log10(it)).coerceIn(-99.0, 99.0) else -99.0 }
            return LoudnessMeasurement(
                integrated = number("I")?.takeIf { it in -99.0..0.0 } ?: return null,
                truePeak = peak ?: return null,
                range = number("LRA")?.coerceIn(0.0, 99.0) ?: return null,
            )
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LoudnessMeasurement) return false
        return integrated.equals(other.integrated) &&
            truePeak.equals(other.truePeak) &&
            range.equals(other.range) &&
            threshold.equals(other.threshold)
    }

    override fun hashCode(): Int {
        var result = integrated.hashCode()
        result = 31 * result + truePeak.hashCode()
        result = 31 * result + range.hashCode()
        result = 31 * result + threshold.hashCode()
        return result
    }

    override fun toString(): String = "LoudnessMeasurement(integrated=$integrated, truePeak=$truePeak, range=$range, threshold=$threshold)"

    /** Returns a copy of this value with the given properties replaced. */
    @Throws(IllegalArgumentException::class)
    public fun copy(
        integrated: Double = this.integrated,
        truePeak: Double = this.truePeak,
        range: Double = this.range,
        threshold: Double = this.threshold,
    ): LoudnessMeasurement = LoudnessMeasurement(integrated, truePeak, range, threshold)
}

/** Fades the sound in from silence or out to it. */
public class Afade @Throws(IllegalArgumentException::class) public constructor(
    /** In or out. */
    public val direction: FadeDirection,
    /** How long the fade takes, in microseconds. */
    public val durationMicros: Long,
    /** When the fade starts, by the timestamps of the frames. */
    public val startMicros: Long = 0L,
) : AudioStep {
    init {
        require(durationMicros > 0) { "a fade takes longer than 0, got $durationMicros" }
        require(startMicros >= 0) { "a fade starts at 0 or later, got $startMicros" }
    }

    override val filterName: String get() = "afade"
    override fun compile(): String = "afade=t=${direction.ff}:st=${startMicros}us:d=${durationMicros}us"

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Afade) return false
        return direction == other.direction &&
            durationMicros == other.durationMicros &&
            startMicros == other.startMicros
    }

    override fun hashCode(): Int {
        var result = direction.hashCode()
        result = 31 * result + durationMicros.hashCode()
        result = 31 * result + startMicros.hashCode()
        return result
    }

    override fun toString(): String = "Afade(direction=$direction, durationMicros=$durationMicros, startMicros=$startMicros)"

    /** Returns a copy of this value with the given properties replaced. */
    @Throws(IllegalArgumentException::class)
    public fun copy(
        direction: FadeDirection = this.direction,
        durationMicros: Long = this.durationMicros,
        startMicros: Long = this.startMicros,
    ): Afade = Afade(direction, durationMicros, startMicros)
}

/**
 * Keeps the sound from [startMicros] to [endMicros], by the timestamps of the frames. A null end is open. The
 * timestamps stay as they are, so `raw("asetpts=PTS-STARTPTS")` behind it lets the part start at 0.
 */
public class Atrim @Throws(IllegalArgumentException::class) public constructor(
    /** The first moment that stays, in microseconds. Null starts at the first sample. */
    public val startMicros: Long? = null,
    /** The first moment that goes, in microseconds. Null goes to the last sample. */
    public val endMicros: Long? = null,
) : AudioStep {
    init {
        require(startMicros != null || endMicros != null) { "a trim without a start and an end keeps everything; drop the step instead" }
        require(startMicros == null || endMicros == null || startMicros < endMicros) { "a trim ends after it starts, got $startMicros to $endMicros" }
    }

    override val filterName: String get() = "atrim"
    override fun compile(): String = buildString {
        append("atrim=")
        startMicros?.let { append("start=").append(it).append("us") }
        if (startMicros != null && endMicros != null) append(':')
        endMicros?.let { append("end=").append(it).append("us") }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Atrim) return false
        return startMicros == other.startMicros &&
            endMicros == other.endMicros
    }

    override fun hashCode(): Int {
        var result = startMicros.hashCode()
        result = 31 * result + endMicros.hashCode()
        return result
    }

    override fun toString(): String = "Atrim(startMicros=$startMicros, endMicros=$endMicros)"

    /** Returns a copy of this value with the given properties replaced. */
    @Throws(IllegalArgumentException::class)
    public fun copy(
        startMicros: Long? = this.startMicros,
        endMicros: Long? = this.endMicros,
    ): Atrim = Atrim(startMicros, endMicros)
}

/** Puts silence before the sound: [delaysMicros] has one delay for each channel, and the last one counts for the rest. */
public class Adelay @Throws(IllegalArgumentException::class) public constructor(
    /** Microseconds of silence, one entry for each channel. */
    public val delaysMicros: List<Long>,
) : AudioStep {
    /** The same delay for every channel. */
    @Throws(IllegalArgumentException::class)
    public constructor(delayMicros: Long) : this(listOf(delayMicros))

    init {
        require(delaysMicros.isNotEmpty()) { "adelay needs a delay" }
        require(delaysMicros.none { it < 0 }) { "a delay is not negative, got $delaysMicros" }
    }

    override val filterName: String get() = "adelay"
    override fun compile(): String = delaysMicros.joinToString("|", "adelay=delays=", ":all=1") { (it / 1000.0).ffmpegText() }

    override fun equals(other: Any?): Boolean = this === other || other is Adelay && delaysMicros == other.delaysMicros

    override fun hashCode(): Int = delaysMicros.hashCode()

    override fun toString(): String = "Adelay(delaysMicros=$delaysMicros)"

    /** Returns a copy of this value with the given properties replaced. */
    @Throws(IllegalArgumentException::class)
    public fun copy(delaysMicros: List<Long> = this.delaysMicros): Adelay = Adelay(delaysMicros)
}

/**
 * Holds the peaks of the sound at or under [limit], an amplitude of 0.0625 to 1 where 1 is full scale. With
 * [autoLevel], FFmpeg's default, it then lifts the sound until the limit lies at full scale.
 */
public class Alimiter @Throws(IllegalArgumentException::class) public constructor(
    /** The highest amplitude that comes out, before [autoLevel]. */
    public val limit: Double = 1.0,
    /** How long before a peak the gain starts to fall, 100 to 80,000 microseconds. */
    public val attackMicros: Long = 5_000L,
    /** How long the gain takes to come back, 1,000 to 8,000,000 microseconds. */
    public val releaseMicros: Long = 50_000L,
    /** True to lift the sound to full scale after the limit. */
    public val autoLevel: Boolean = true,
) : AudioStep {
    init {
        require(limit in 0.0625..1.0) { "alimiter accepts a limit of 0.0625 to 1, got $limit" }
        require(attackMicros in 100L..80_000L) { "alimiter accepts an attack of 100 to 80000 microseconds, got $attackMicros" }
        require(releaseMicros in 1_000L..8_000_000L) { "alimiter accepts a release of 1000 to 8000000 microseconds, got $releaseMicros" }
    }

    override val filterName: String get() = "alimiter"
    override fun compile(): String = "alimiter=limit=${limit.ffmpegText()}:attack=${(attackMicros / 1000.0).ffmpegText()}:" +
        "release=${(releaseMicros / 1000.0).ffmpegText()}:level=$autoLevel"

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Alimiter) return false
        return limit.equals(other.limit) &&
            attackMicros == other.attackMicros &&
            releaseMicros == other.releaseMicros &&
            autoLevel == other.autoLevel
    }

    override fun hashCode(): Int {
        var result = limit.hashCode()
        result = 31 * result + attackMicros.hashCode()
        result = 31 * result + releaseMicros.hashCode()
        result = 31 * result + autoLevel.hashCode()
        return result
    }

    override fun toString(): String = "Alimiter(limit=$limit, attackMicros=$attackMicros, releaseMicros=$releaseMicros, autoLevel=$autoLevel)"

    /** Returns a copy of this value with the given properties replaced. */
    @Throws(IllegalArgumentException::class)
    public fun copy(
        limit: Double = this.limit,
        attackMicros: Long = this.attackMicros,
        releaseMicros: Long = this.releaseMicros,
        autoLevel: Boolean = this.autoLevel,
    ): Alimiter = Alimiter(limit, attackMicros, releaseMicros, autoLevel)
}

/**
 * A piece of a filter chain as text, for a filter without a typed step. It goes into the chain unchanged, and
 * [FilterChain.requireAvailable] does not check it.
 *
 * @property fragment the text, such as `curves=vintage`. It can hold several filters with a comma between them
 */
public data class Raw @Throws(IllegalArgumentException::class) public constructor(val fragment: String) : VideoStep, AudioStep {
    init {
        require(fragment.isNotBlank()) { "a raw fragment cannot be blank" }
    }

    override val filterName: String? get() = null
    override fun compile(): String = fragment
}

// --- The chain --------------------------------------------------------------------------------

/**
 * Typed steps in order. [compile] joins them into the description a filter graph takes.
 *
 * A chain of [VideoStep]s goes to `FilterGraph.buildVideo` and to
 * [io.github.yuroyami.kiteffmpeg.TranscodeOptions.videoFilter], and one of [AudioStep]s to `buildAudio` and
 * [io.github.yuroyami.kiteffmpeg.TranscodeOptions.audioFilter]. The other one does not compile.
 *
 * @property steps the filters, in the order that a frame goes through them
 */
public data class FilterChain<out S : FilterStep> @Throws(IllegalArgumentException::class) public constructor(val steps: List<S>) {
    init {
        require(steps.isNotEmpty()) { "a filter chain needs at least one step" }
    }

    /** The description string, exactly what `FilterGraph.buildVideo`/`buildAudio` receive. */
    @Throws(IllegalArgumentException::class)
    public fun compile(): String = steps.joinToString(",") { it.compile() }

    /**
     * The typed steps whose filter this FFmpeg build does not carry, in the order they appear and
     * without repeats. Empty means the chain can be built.
     *
     * It says nothing about [Raw] steps, because their text names filters that the library does not read.
     */
    public fun missingFilters(): List<String> = missingFilters(FFmpeg::hasFilter)

    /**
     * The same answer against a supplied availability predicate.
     *
     * It exists because the public form can only ever report what the FFmpeg this test run happens
     * to link, and a development machine links a build that carries everything: on it the missing
     * case is unreachable and a suite that only called the public form would pass while proving
     * nothing about ordering, de-duplication or the exemption. The predicate is the seam that makes
     * those testable on any build.
     */
    internal fun missingFilters(has: (String) -> Boolean): List<String> =
        steps.mapNotNull { it.filterName }.distinct().filterNot(has)

    /**
     * Fails when this build lacks a filter of the typed steps, and names all of the missing ones.
     *
     * @throws FFmpegException with [FFmpegError.FilterNotFound], the same class that a build of the graph gives,
     *   and with [FFmpegError.Unsupported] on a platform without filter graphs
     */
    @Throws(FFmpegException::class)
    public fun requireAvailable() {
        // A backend with no filter graph says so, rather than claiming the build lacks each filter.
        filterGraphRefusal?.let { reason ->
            throw FFmpegException(FFmpegError.Unsupported(FFmpegError.AVERROR_PATCHWELCOME, reason))
        }
        requireAvailable(FFmpeg::hasFilter)
    }

    /** [requireAvailable] against a supplied predicate; see [missingFilters]. */
    internal fun requireAvailable(has: (String) -> Boolean) {
        val missing = missingFilters(has)
        if (missing.isEmpty()) return
        throw FFmpegException(
            FFmpegError.FilterNotFound(
                FFmpegError.AVERROR_FILTER_NOT_FOUND,
                "this FFmpeg build has no ${missing.joinToString(", ")}; " +
                    "the chain needs a build that carries " + (if (missing.size == 1) "it" else "them") +
                    ". FFmpeg.components(FFmpegComponent.Filters) lists the filters of this build.",
            ),
        )
    }
}

// --- Builder sugar (sugar over constructors, never the other way) -----------------------

/** Collects the steps of a video [FilterChain]. See [videoFilters]. */
public class VideoFilterBuilder internal constructor() {
    private val steps = mutableListOf<VideoStep>()

    /** Adds a [Scale] step. */
    public fun scale(width: Int, height: Int) { steps += Scale(width, height) }
    /** Adds a [Crop] step. */
    @Throws(IllegalArgumentException::class)
    public fun crop(width: Int, height: Int, x: Int? = null, y: Int? = null) { steps += Crop(width, height, x, y) }
    /** Adds a [Pad] step. */
    public fun pad(width: Int, height: Int, x: Int? = null, y: Int? = null, color: String = "black") {
        steps += Pad(width, height, x, y, color)
    }
    /** Adds a [Transpose] step. */
    public fun transpose(turn: QuarterTurn) { steps += Transpose(turn) }
    /** Adds an [Fps] step. */
    public fun fps(rate: Rational) { steps += Fps(rate) }
    /** Adds a [Format] step. */
    public fun format(format: PixelFormat) { steps += Format(format) }
    /** Adds a [Deinterlace] step. */
    public fun deinterlace(with: Deinterlacer = Deinterlacer.Bwdif, perField: Boolean = false, onlyInterlaced: Boolean = false) {
        steps += Deinterlace(with, perField, onlyInterlaced)
    }
    /** Adds a [DrawBox] step. */
    public fun drawBox(x: Int, y: Int, width: Int, height: Int, color: String = "red", thickness: Int = 3, fill: Boolean = false) {
        steps += DrawBox(x, y, width, height, color, thickness, fill)
    }
    /** Adds an [Hflip] step. */
    public fun hflip() { steps += Hflip }
    /** Adds a [Vflip] step. */
    public fun vflip() { steps += Vflip }
    /** Adds a [Rotate] step. */
    @Throws(IllegalArgumentException::class)
    public fun rotate(degrees: Double, expand: Boolean = false, fillColor: String = "black") { steps += Rotate(degrees, expand, fillColor) }
    /** Adds a [Fade] step. */
    @Throws(IllegalArgumentException::class)
    public fun fade(direction: FadeDirection, durationMicros: Long, startMicros: Long = 0L, color: String = "black") {
        steps += Fade(direction, durationMicros, startMicros, color)
    }
    /** Adds a [Trim] step. */
    @Throws(IllegalArgumentException::class)
    public fun trim(startMicros: Long? = null, endMicros: Long? = null) { steps += Trim(startMicros, endMicros) }
    /** Adds a [SetPts] step. */
    @Throws(IllegalArgumentException::class)
    public fun setPts(expression: String) { steps += SetPts(expression) }
    /** Adds the [SetPts.speed] step. */
    @Throws(IllegalArgumentException::class)
    public fun speed(factor: Double) { steps += SetPts.speed(factor) }
    /** Adds a [Gblur] step. */
    @Throws(IllegalArgumentException::class)
    public fun gblur(sigma: Double, verticalSigma: Double? = null) { steps += Gblur(sigma, verticalSigma) }
    /** Adds a [Hue] step. */
    @Throws(IllegalArgumentException::class)
    public fun hue(degrees: Double = 0.0, saturation: Double = 1.0, brightness: Double = 0.0) { steps += Hue(degrees, saturation, brightness) }
    /** Adds a [ColorLevels] step for each colour on its own. */
    public fun colorLevels(red: ChannelLevels, green: ChannelLevels, blue: ChannelLevels) { steps += ColorLevels(red, green, blue) }
    /** Adds a [ColorLevels] step with the same levels for all three colours. */
    public fun colorLevels(all: ChannelLevels) { steps += ColorLevels(all) }
    /** Adds a [SetSar] step. */
    @Throws(IllegalArgumentException::class)
    public fun setSar(ratio: Rational) { steps += SetSar(ratio) }
    /** Adds a [HideRegion] step. */
    @Throws(IllegalArgumentException::class)
    public fun hideRegion(x: Int, y: Int, width: Int, height: Int, blockSize: Int = 32, startMicros: Long? = null, endMicros: Long? = null) {
        steps += HideRegion(x, y, width, height, blockSize, startMicros, endMicros)
    }
    /** Adds a [Raw] step. */
    @Throws(IllegalArgumentException::class)
    public fun raw(fragment: String) { steps += Raw(fragment) }

    internal fun build(): FilterChain<VideoStep> = FilterChain(steps.toList())
}

/** Collects the steps of an audio [FilterChain]. See [audioFilters]. */
public class AudioFilterBuilder internal constructor() {
    private val steps = mutableListOf<AudioStep>()

    /** Adds a [Volume] step. */
    public fun volume(gain: Double) { steps += Volume(gain) }
    /** Adds an [Atempo] step. */
    @Throws(IllegalArgumentException::class)
    public fun atempo(tempo: Double) { steps += Atempo(tempo) }
    /** Adds an [Aresample] step. */
    public fun aresample(sampleRate: Int) { steps += Aresample(sampleRate) }
    /** Adds a [Pan] step. */
    @Throws(IllegalArgumentException::class)
    public fun pan(layout: String, vararg outputs: String) { steps += Pan(layout, *outputs) }
    /** Adds an [AudioFormat] step. */
    public fun aformat(
        sampleFormat: SampleFormat? = null,
        sampleRate: Int? = null,
        channelLayout: String? = null,
    ) { steps += AudioFormat(sampleFormat, sampleRate, channelLayout) }
    /** Adds a [Loudnorm] step. */
    @Throws(IllegalArgumentException::class)
    public fun loudnorm(
        integrated: Double = -24.0,
        truePeak: Double = -2.0,
        range: Double = 7.0,
        measured: LoudnessMeasurement? = null,
        offset: Double = 0.0,
        linear: Boolean = true,
    ) {
        steps += Loudnorm(integrated, truePeak, range, measured, offset, linear)
    }
    /** Adds an [Afade] step. */
    @Throws(IllegalArgumentException::class)
    public fun afade(direction: FadeDirection, durationMicros: Long, startMicros: Long = 0L) { steps += Afade(direction, durationMicros, startMicros) }
    /** Adds an [Atrim] step. */
    @Throws(IllegalArgumentException::class)
    public fun atrim(startMicros: Long? = null, endMicros: Long? = null) { steps += Atrim(startMicros, endMicros) }
    /** Adds an [Adelay] step with the same delay for every channel. */
    @Throws(IllegalArgumentException::class)
    public fun adelay(delayMicros: Long) { steps += Adelay(delayMicros) }
    /** Adds an [Adelay] step with one delay for each channel. */
    @Throws(IllegalArgumentException::class)
    public fun adelay(delaysMicros: List<Long>) { steps += Adelay(delaysMicros) }
    /** Adds an [Alimiter] step. */
    @Throws(IllegalArgumentException::class)
    public fun alimiter(limit: Double = 1.0, attackMicros: Long = 5_000L, releaseMicros: Long = 50_000L, autoLevel: Boolean = true) {
        steps += Alimiter(limit, attackMicros, releaseMicros, autoLevel)
    }
    /** Adds a [Duck] step, which takes two inputs, so it comes first. */
    @Throws(IllegalArgumentException::class)
    public fun duck(
        threshold: Double = 0.03, ratio: Double = 8.0, attackMicros: Long = 20_000L, releaseMicros: Long = 400_000L, mixesVoice: Boolean = true,
    ) {
        steps += Duck(threshold, ratio, attackMicros, releaseMicros, mixesVoice)
    }
    /** Adds a [Raw] step. */
    @Throws(IllegalArgumentException::class)
    public fun raw(fragment: String) { steps += Raw(fragment) }

    internal fun build(): FilterChain<AudioStep> = FilterChain(steps.toList())
}

/** A video [FilterChain] built in [block], such as `videoFilters { scale(1280, -2); fps(Rational(30, 1)) }`. */
@Throws(IllegalArgumentException::class)
public fun videoFilters(block: VideoFilterBuilder.() -> Unit): FilterChain<VideoStep> =
    VideoFilterBuilder().apply(block).build()

/** An audio [FilterChain] built in [block], such as `audioFilters { volume(0.5); atempo(1.25) }`. */
@Throws(IllegalArgumentException::class)
public fun audioFilters(block: AudioFilterBuilder.() -> Unit): FilterChain<AudioStep> =
    AudioFilterBuilder().apply(block).build()
