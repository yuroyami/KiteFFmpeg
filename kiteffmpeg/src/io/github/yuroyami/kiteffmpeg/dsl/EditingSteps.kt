package io.github.yuroyami.kiteffmpeg.dsl

/**
 * Hides a part of the picture behind large blocks of one colour each, such as a face or a number plate (#573).
 *
 * The region stands still; for one that moves, use a step for each stretch of time. It grows by up to a pixel on each side to
 * lie on even numbers, so nothing at its edge shows. On a picture with transparency the region becomes opaque. Blocks that are
 * small against what they hide can still be read, so take about a quarter of the height of the region or more.
 *
 * In a transcode [startMicros] and [endMicros] count from the start of the content, or of the cut with
 * [io.github.yuroyami.kiteffmpeg.FilterClock.Cut]. In a [io.github.yuroyami.kiteffmpeg.FilterGraph] of your own they are times
 * as the frames carry them, and those need not start at 0: most MPEG-TS files start at about 1.4 seconds. A wrong time shows
 * what was to be hidden, so check the result.
 */
public class HideRegion @Throws(IllegalArgumentException::class) public constructor(
    /** The left edge of the region, in pixels from the left of the picture. */
    public val x: Int,
    /** The top edge of the region, in pixels from the top of the picture. */
    public val y: Int,
    /** The width of the region in pixels. What lies outside of the picture is left out. */
    public val width: Int,
    /** The height of the region in pixels. */
    public val height: Int,
    /** The width and the height of a block, 1 to 1024 pixels. */
    public val blockSize: Int = 32,
    /** When the region starts to be hidden, on the clock that the class text names. Null hides it from the start. */
    public val startMicros: Long? = null,
    /** When it shows again, on the same clock. Null hides it until the end. */
    public val endMicros: Long? = null,
) : VideoStep {
    init {
        require(x >= 0 && y >= 0) { "a region starts inside of the picture, got $x,$y" }
        require(width > 0 && height > 0) { "a region has a width and a height, got ${width}x$height" }
        require(blockSize in 1..1024) { "pixelize accepts blocks of 1 to 1024 pixels, got $blockSize" }
        require(startMicros == null || startMicros >= 0) { "a start is not negative, got $startMicros" }
        require(endMicros == null || endMicros > (startMicros ?: 0L)) { "the end $endMicros is not after the start ${startMicros ?: 0L}" }
    }

    override val filterName: String get() = "pixelize"

    override fun compile(): String {
        // The colour of most pictures has one value for two pixels, so a region on odd numbers would show half of one.
        fun side(from: Int, length: Int) = (from and -2) to (((from.toLong() + length + 1) and -2L) - (from and -2))
        val (left, wide) = side(x, width)
        val (top, high) = side(y, height)
        val time = when {
            startMicros == null && endMicros == null -> ""
            endMicros == null -> ":enable='gte(t,${seconds(startMicros ?: 0L)})'"
            // The picture at the end shows again, as [Trim] leaves it out.
            else -> ":enable='gte(t,${seconds(startMicros ?: 0L)})*lt(t,${seconds(endMicros)})'"
        }
        // The scalers change nothing by themselves. They let each part take the format that is nearest to its input. Without them
        // one format has to suit all of the filters, and that one has 8 bits.
        // A region outside of the picture still needs a part of some size. The overlay lies outside too, so nothing of it shows.
        fun inside(length: Long, of: String, from: Int) = "'max(min(2,$of),min($length,$of-$from))'"
        return "scale,split[whole][part];[part]scale,crop=w=${inside(wide, "iw", left)}:h=${inside(high, "ih", top)}:x=$left:y=$top:exact=1," +
            "pixelize=w=$blockSize:h=$blockSize,lut=a=maxval,scale[hidden];[whole][hidden]overlay=x=$left:y=$top:format=auto$time"
    }

    /** Half a microsecond early, because FFmpeg counts 200000 microseconds as a little less than 0.2 seconds. */
    private fun seconds(micros: Long): String = (maxOf(0.0, micros - 0.5) / 1_000_000.0).ffmpegText()

    private val parts get() = listOf(x, y, width, height, blockSize, startMicros, endMicros)

    override fun equals(other: Any?): Boolean = this === other || other is HideRegion && parts == other.parts

    override fun hashCode(): Int = parts.hashCode()

    override fun toString(): String =
        "HideRegion(x=$x, y=$y, width=$width, height=$height, blockSize=$blockSize, startMicros=$startMicros, endMicros=$endMicros)"

    /** Returns a copy of this value with the given properties replaced. */
    @Throws(IllegalArgumentException::class)
    public fun copy(
        x: Int = this.x,
        y: Int = this.y,
        width: Int = this.width,
        height: Int = this.height,
        blockSize: Int = this.blockSize,
        startMicros: Long? = this.startMicros,
        endMicros: Long? = this.endMicros,
    ): HideRegion = HideRegion(x, y, width, height, blockSize, startMicros, endMicros)
}

/**
 * Lowers the music while somebody speaks, and lays the voice over it (#573). It is the first step of a graph with two inputs,
 * the music as input 0 and the voice as input 1:
 *
 * ```kotlin
 * val chain = audioFilters { duck(); alimiter(limit = 0.95, autoLevel = false) }
 * FilterGraph.buildAudioMulti(chain, listOf(music, voice))
 * ```
 *
 * The result is as long as the longer one of the two. The two add up, so a limiter behind this step keeps loud places from
 * clipping.
 */
public class Duck @Throws(IllegalArgumentException::class) public constructor(
    /** How loud the voice must be to lower the music, as an amplitude of 0.001 to 1 where 1 is full scale. 0.03 is about -30 dB. */
    public val threshold: Double = 0.03,
    /** How strongly the music goes down, 1 to 20. With 8, a voice that is 8 dB over [threshold] lowers the music by 7 dB. */
    public val ratio: Double = 8.0,
    /** How long the music takes to go down, 10 to 2,000,000 microseconds. */
    public val attackMicros: Long = 20_000L,
    /** How long it takes to come back, 10 to 9,000,000 microseconds. A longer time bridges the pauses between words. */
    public val releaseMicros: Long = 400_000L,
    /** Whether the voice is in the result. Without it only the lowered music comes out, for a mix of your own. */
    public val mixesVoice: Boolean = true,
) : AudioStep {
    init {
        require(threshold in 0.001..1.0) { "sidechaincompress accepts a threshold of 0.001 to 1, got $threshold" }
        require(ratio in 1.0..20.0) { "sidechaincompress accepts a ratio of 1 to 20, got $ratio" }
        require(attackMicros in 10L..2_000_000L) { "sidechaincompress accepts an attack of 10 to 2000000 microseconds, got $attackMicros" }
        require(releaseMicros in 10L..9_000_000L) { "sidechaincompress accepts a release of 10 to 9000000 microseconds, got $releaseMicros" }
    }

    override val filterName: String get() = "sidechaincompress"

    // The filter ends with the shorter of its inputs, so the voice is first laid over silence as long as the music. It listens
    // to the loudest channel, because a voice is in one or two of them, and the mean of six is far lower.
    override fun compile(): String = "[in0]asplit[music][length];[length]volume=0[silence];" +
        (if (mixesVoice) "[in1]asplit[voice][words];[silence][words]" else "[silence][in1]") + "amix=inputs=2:duration=longest:normalize=0[key];" +
        "[music][key]sidechaincompress=threshold=${threshold.ffmpegText()}:ratio=${ratio.ffmpegText()}:" +
        "attack=${(attackMicros / 1000.0).ffmpegText()}:release=${(releaseMicros / 1000.0).ffmpegText()}:link=maximum" +
        if (mixesVoice) "[low];[low][voice]amix=inputs=2:duration=longest:normalize=0" else ""

    private val parts get() = listOf(threshold, ratio, attackMicros, releaseMicros, mixesVoice)

    override fun equals(other: Any?): Boolean = this === other || other is Duck && parts == other.parts

    override fun hashCode(): Int = parts.hashCode()

    override fun toString(): String =
        "Duck(threshold=$threshold, ratio=$ratio, attackMicros=$attackMicros, releaseMicros=$releaseMicros, mixesVoice=$mixesVoice)"

    /** Returns a copy of this value with the given properties replaced. */
    @Throws(IllegalArgumentException::class)
    public fun copy(
        threshold: Double = this.threshold,
        ratio: Double = this.ratio,
        attackMicros: Long = this.attackMicros,
        releaseMicros: Long = this.releaseMicros,
        mixesVoice: Boolean = this.mixesVoice,
    ): Duck = Duck(threshold, ratio, attackMicros, releaseMicros, mixesVoice)
}
