package io.github.yuroyami.kiteffmpeg.dsl

import io.github.yuroyami.kiteffmpeg.HardwareAccel

/**
 * Typed decoder options, applied through the EXISTING `av_opt_set` funnel
 * between codec-context creation and open. Control plane only: these configure an open,
 * never a per-frame call. [compile] is the pure, golden-tested mapping to option pairs; a wrong
 * key in [options] reproduces the funnel's measured EINVAL path rather than being filtered here.
 */
public class DecoderOptions @Throws(IllegalArgumentException::class) public constructor(
    /** Skip the loop filter for frames below this importance. The scrubbing half-pair. */
    public val skipLoopFilter: DecoderSkip? = null,
    /** Skip DECODING frames below this importance. The other half of scrubbing. */
    public val skipFrame: DecoderSkip? = null,
    /** Error-detection strictness flags, joined the way `err_detect` wants them. */
    public val errorDetection: Set<ErrorDetection> = emptySet(),
    /** Frame versus slice threading, beyond the existing thread COUNT parameter. */
    public val threadType: DecoderThreadType? = null,
    /** The escape hatch: raw `av_opt_set` pairs for anything the typed set lacks. */
    public val options: Map<String, String> = emptyMap(),
    /**
     * How many decoded frames you keep open at once while a hardware decoder runs (#497). Direct3D 11 gives
     * the decoder a fixed number of surfaces when it opens, a frame that you hold keeps its surface, and
     * the decode fails with an error of lacking memory when none is left. 0 leaves the number to the
     * library, which is a few on Direct3D 11. The other device types allocate surfaces as they go.
     */
    public val heldHardwareFrames: Int = 0,
) {
    init {
        require(heldHardwareFrames >= 0) { "heldHardwareFrames is a number of frames, got $heldHardwareFrames" }
    }

    @Deprecated("Use the constructor with heldHardwareFrames.", level = DeprecationLevel.HIDDEN)
    public constructor(
        skipLoopFilter: DecoderSkip? = null,
        skipFrame: DecoderSkip? = null,
        errorDetection: Set<ErrorDetection> = emptySet(),
        threadType: DecoderThreadType? = null,
        options: Map<String, String> = emptyMap(),
    ) : this(skipLoopFilter, skipFrame, errorDetection, threadType, options, 0)

    /** The exact option pairs, in a stable order: typed knobs first, escape hatch after. */
    public fun compile(): List<Pair<String, String>> = buildList {
        skipLoopFilter?.let { add("skip_loop_filter" to it.ff) }
        skipFrame?.let { add("skip_frame" to it.ff) }
        if (errorDetection.isNotEmpty()) {
            add("err_detect" to errorDetection.sortedBy { it.ordinal }.joinToString("+") { it.ff })
        }
        threadType?.let { add("thread_type" to it.ff) }
        if (heldHardwareFrames > 0) add(HELD_FRAMES_OPTION to heldHardwareFrames.toString())
        options.forEach { (key, value) -> add(key to value) }
    }

    /** Ready-made option sets. */
    public companion object {
        /** The scrubbing pair: cheapest legal decode of only what a scrubbing thumb needs. */
        public val Scrubbing: DecoderOptions = DecoderOptions(
            skipLoopFilter = DecoderSkip.All,
            skipFrame = DecoderSkip.NonKey,
        )
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DecoderOptions) return false
        return skipLoopFilter == other.skipLoopFilter &&
            skipFrame == other.skipFrame &&
            errorDetection == other.errorDetection &&
            threadType == other.threadType &&
            options == other.options &&
            heldHardwareFrames == other.heldHardwareFrames
    }

    override fun hashCode(): Int {
        var result = skipLoopFilter.hashCode()
        result = 31 * result + skipFrame.hashCode()
        result = 31 * result + errorDetection.hashCode()
        result = 31 * result + threadType.hashCode()
        result = 31 * result + options.hashCode()
        result = 31 * result + heldHardwareFrames
        return result
    }

    override fun toString(): String =
        "DecoderOptions(skipLoopFilter=$skipLoopFilter, skipFrame=$skipFrame, errorDetection=$errorDetection, threadType=$threadType, options=$options, heldHardwareFrames=$heldHardwareFrames)"

    /** Returns a copy of this value with the given properties replaced. */
    @Throws(IllegalArgumentException::class)
    public fun copy(
        skipLoopFilter: DecoderSkip? = this.skipLoopFilter,
        skipFrame: DecoderSkip? = this.skipFrame,
        errorDetection: Set<ErrorDetection> = this.errorDetection,
        threadType: DecoderThreadType? = this.threadType,
        options: Map<String, String> = this.options,
        heldHardwareFrames: Int = this.heldHardwareFrames,
    ): DecoderOptions = DecoderOptions(skipLoopFilter, skipFrame, errorDetection, threadType, options, heldHardwareFrames)

    @Deprecated("Use the copy with heldHardwareFrames.", level = DeprecationLevel.HIDDEN)
    @Throws(IllegalArgumentException::class)
    public fun copy(
        skipLoopFilter: DecoderSkip? = this.skipLoopFilter,
        skipFrame: DecoderSkip? = this.skipFrame,
        errorDetection: Set<ErrorDetection> = this.errorDetection,
        threadType: DecoderThreadType? = this.threadType,
        options: Map<String, String> = this.options,
    ): DecoderOptions = DecoderOptions(skipLoopFilter, skipFrame, errorDetection, threadType, options, heldHardwareFrames)
}

private const val HELD_FRAMES_OPTION = "extra_hw_frames"

/**
 * The surfaces that a Direct3D 11 decoder opens with beyond its own need when the caller says nothing, so
 * that a short queue of frames works. One surface of 4K in 10 bits takes about 25 MB.
 */
internal const val D3D11_SPARE_SURFACES: Int = 4

/** The option pairs of a decoder that [hardware] is attached to, or of one in software when it is null. */
internal fun DecoderOptions?.pairsFor(hardware: HardwareAccel?): List<Pair<String, String>> {
    val pairs = this?.compile().orEmpty()
    if (hardware != HardwareAccel.D3d11va || pairs.any { it.first == HELD_FRAMES_OPTION }) return pairs
    return pairs + (HELD_FRAMES_OPTION to D3D11_SPARE_SURFACES.toString())
}

/** avcodec's skip ladder, by its own option value names. */
public enum class DecoderSkip(internal val ff: String) {
    None("none"),
    NonReference("noref"),
    Bidirectional("bidir"),
    NonIntra("nointra"),
    NonKey("nokey"),
    All("all"),
}

/** How a decoder spreads its work across threads: whole frames, slices of one frame, or both. */
public enum class DecoderThreadType(internal val ff: String) {
    Frame("frame"),
    Slice("slice"),
    Both("frame+slice"),
}

/** How closely a decoder checks the bitstream, by the flag names of FFmpeg's `err_detect` option. */
public enum class ErrorDetection(internal val ff: String) {
    CrcCheck("crccheck"),
    Bitstream("bitstream"),
    Buffer("buffer"),
    Explode("explode"),
    IgnoreErrors("ignore_err"),
    Careful("careful"),
    Compliant("compliant"),
    Aggressive("aggressive"),
}
