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
 * The typed filter DSL: a compilation layer onto the description STRINGS the
 * existing `FilterGraph.buildVideo`/`buildAudio` already take. Nothing here crosses into C; the
 * rules that bind it:
 *
 * - Values, not magic: every construct is a plain data class first, and [FilterChain.compile]
 *   is a pure function whose output is inspectable, printable and golden-tested.
 * - Curated core plus escape hatch, never a mirror: the typed set below covers the few dozen
 *   filters most chains use; [Raw] carries any chain the typed set lacks, verbatim.
 * - Capability-honest: [FilterChain.requireAvailable] asks [FFmpeg.hasFilter] for every
 *   typed step and fails TYPED naming the missing filter; it never silently no-ops. [Raw] steps
 *   are the caller's own claim and are exempt, which their KDoc says.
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
private fun Double.ffmpegText(): String {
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
 */
public data class Scale(val width: Int, val height: Int) : VideoStep {
    override val filterName: String get() = "scale"
    override fun compile(): String = "scale=$width:$height"
}

/** Crops to [width] by [height] pixels at [x] and [y]. An offset that is null centres the crop on that axis. */
public data class Crop @Throws(IllegalArgumentException::class) public constructor(
    val width: Int,
    val height: Int,
    val x: Int? = null,
    val y: Int? = null,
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
}

/**
 * Pads to [width] by [height] pixels with [color], with the input at [x] and [y]. An offset that is null
 * centres the input on that axis, and FFmpeg reads a negative one the same way.
 */
public data class Pad(
    val width: Int,
    val height: Int,
    val x: Int? = null,
    val y: Int? = null,
    val color: String = "black",
) : VideoStep {
    override val filterName: String get() = "pad"
    override fun compile(): String {
        val px = if (x == null || x < 0) "(ow-iw)/2" else x.toString()
        val py = if (y == null || y < 0) "(oh-ih)/2" else y.toString()
        return "pad=$width:$height:$px:$py:${escapeFilterValue(color)}"
    }
}

/** A quarter turn for [Transpose], with or without a mirror. */
public enum class QuarterTurn(internal val transpose: String) {
    Clockwise("clock"),
    CounterClockwise("cclock"),
    ClockwiseWithFlip("clock_flip"),
    CounterClockwiseWithFlip("cclock_flip"),
}

/** Turns the picture a quarter turn. */
public data class Transpose(val turn: QuarterTurn) : VideoStep {
    override val filterName: String get() = "transpose"
    override fun compile(): String = "transpose=${turn.transpose}"
}

/** Converts to the constant [rate], dropping or repeating frames. */
public data class Fps(val rate: Rational) : VideoStep {
    override val filterName: String get() = "fps"
    override fun compile(): String = "fps=${rate.num}/${rate.den}"
}

/** Converts the pixels to [format]. */
public data class Format(val format: PixelFormat) : VideoStep {
    override val filterName: String get() = "format"
    override fun compile(): String = "format=${format.name}"
}

/** The deinterlacing filters [Deinterlace] can use. */
public enum class Deinterlacer(internal val ff: String) { Yadif("yadif"), Bwdif("bwdif") }

/** Deinterlaces with [with], into one picture for each frame. */
public data class Deinterlace(
    val with: Deinterlacer = Deinterlacer.Bwdif,
    /** Makes a picture of each field, so 25 frames a second become 50 smoother ones. */
    val perField: Boolean = false,
    /** Leaves the frames alone that the source does not mark as interlaced. */
    val onlyInterlaced: Boolean = false,
) : VideoStep {
    override val filterName: String get() = with.ff
    override fun compile(): String = buildString {
        append(with.ff).append("=mode=").append(if (perField) "send_field" else "send_frame")
        if (onlyInterlaced) append(":deint=interlaced")
    }
}

/**
 * Draws the outline of a [width] by [height] box at [x] and [y], in [color], [thickness] pixels wide. With
 * [fill] the whole box has the colour, and [thickness] counts for nothing.
 */
public data class DrawBox(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val color: String = "red",
    val thickness: Int = 3,
    val fill: Boolean = false,
) : VideoStep {
    override val filterName: String get() = "drawbox"
    override fun compile(): String =
        "drawbox=$x:$y:$width:$height:${escapeFilterValue(color)}:${if (fill) "fill" else thickness}"
}

// --- Audio steps ------------------------------------------------------------------------------

/** Linear gain: 1.0 is unity, 0.5 is half amplitude. */
public data class Volume(val gain: Double) : AudioStep {
    override val filterName: String get() = "volume"
    override fun compile(): String = "volume=${gain.ffmpegText()}"
}

/** Changes the tempo by the factor [tempo] and keeps the pitch. FFmpeg takes 0.5 to 100. */
public data class Atempo @Throws(IllegalArgumentException::class) public constructor(val tempo: Double) : AudioStep {
    init {
        require(tempo in 0.5..100.0) { "atempo accepts 0.5 to 100, got $tempo" }
    }

    override val filterName: String get() = "atempo"
    override fun compile(): String = "atempo=${tempo.ffmpegText()}"
}

/** Resamples to [sampleRate]. */
public data class Aresample(val sampleRate: Int) : AudioStep {
    override val filterName: String get() = "aresample"
    override fun compile(): String = "aresample=$sampleRate"
}

/**
 * A downmix or routing matrix: `Pan("stereo", "c0=FL+0.7*FC", "c1=FR+0.7*FC")`. The channel
 * expressions are FFmpeg's own pan syntax, escaped as one value because pan's separator is the
 * pipe, which the chain separator must not see.
 */
public data class Pan @Throws(IllegalArgumentException::class) public constructor(val layout: String, val outputs: List<String>) : AudioStep {
    /** The same, with the output expressions as separate arguments. */
    @Throws(IllegalArgumentException::class)
    public constructor(layout: String, vararg outputs: String) : this(layout, outputs.toList())

    init {
        require(outputs.isNotEmpty()) { "pan with no output expressions routes nothing" }
    }

    override val filterName: String get() = "pan"
    override fun compile(): String =
        "pan=${escapeFilterValue((listOf(layout) + outputs).joinToString("|"))}"
}

/** Pins the sample format, the rate or the channel layout that the next stage receives. */
public data class AudioFormat(
    /**
     * The sample format to pin, typed. It was a raw String while [SampleFormat] already existed,
     * which is the one place in this DSL where a caller could spell a format FFmpeg would reject
     * and only find out at parse time. Still escaped on the way out: a value class holds whatever
     * it was constructed with.
     */
    val sampleFormat: SampleFormat? = null,
    val sampleRate: Int? = null,
    val channelLayout: String? = null,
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
public data class Loudnorm @Throws(IllegalArgumentException::class) public constructor(
    val integrated: Double = -24.0,
    val truePeak: Double = -2.0,
    val range: Double = 7.0,
    /** What a first pass measured. [LoudnessMeasurement.of] reads it from the tags of a frame. */
    val measured: LoudnessMeasurement? = null,
    /** A gain in LU on top, for the way without one gain for all: -99 to 99. */
    val offset: Double = 0.0,
    val linear: Boolean = true,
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
}

/** The loudness of a whole sound, for the second pass of [Loudnorm]. */
public data class LoudnessMeasurement @Throws(IllegalArgumentException::class) public constructor(
    /** The integrated loudness in LUFS, -99 to 0. */
    val integrated: Double,
    /** The true peak in dBTP, -99 to 99. */
    val truePeak: Double,
    /** The loudness range in LU, 0 to 99. */
    val range: Double,
    /** The loudness below which a block does not count, in LUFS: 10 LU under the integrated loudness. */
    val threshold: Double = (integrated - 10.0).coerceAtLeast(-99.0),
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
}

/**
 * The escape hatch: any chain fragment the typed set lacks, joined verbatim. Capability
 * checks cannot see inside it; the caller owns that claim.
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
 * A chain of [VideoStep]s goes to `FilterGraph.buildVideo` and one of [AudioStep]s to `buildAudio`; the
 * other one does not compile.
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
     * [Raw] steps are exempt by design: they carry no filter name this side can check, and their
     * KDoc says whose claim they are.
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
     * Fails typed when this build lacks any of the chain's filters, naming ALL of them rather than
     * the first: a chain that needs two filters this build does not carry should say so once,
     * not across two failed builds.
     *
     * The error is [FFmpegError.FilterNotFound], which is what FFmpeg itself would eventually
     * answer, so a caller can catch one type whether the refusal came from here or from the parse.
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
