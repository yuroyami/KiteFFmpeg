package io.github.yuroyami.kiteffmpeg.dsl

import io.github.yuroyami.kiteffmpeg.DecoderId
import io.github.yuroyami.kiteffmpeg.FFmpegError
import io.github.yuroyami.kiteffmpeg.FFmpegException
import io.github.yuroyami.kiteffmpeg.HardwareAccel
import io.github.yuroyami.kiteffmpeg.StreamInfo
import io.github.yuroyami.kiteffmpeg.ViewSelection
import io.github.yuroyami.kiteffmpeg.idsOf

/**
 * Settings that a decoder takes when it opens. They cannot change while it runs. [compile] gives them as the
 * option names and values of FFmpeg. The open fails with [io.github.yuroyami.kiteffmpeg.FFmpegError.OptionNotFound]
 * for a name in [options] that the decoder does not have.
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
    /**
     * Which views of a video with several to decode, such as both eyes of a spatial video (#560). Null gives the first view.
     * [io.github.yuroyami.kiteffmpeg.VideoStreamInfo.views] lists them, and a video with one view decodes as it always does.
     *
     * A hardware decoder gives the first view alone. A call that names one for another view fails with a message that says so, and
     * a call that falls back to software, such as one with [io.github.yuroyami.kiteffmpeg.VideoDecoding.Hardware], does so.
     */
    public val views: ViewSelection? = null,
) {
    init {
        require(heldHardwareFrames >= 0) { "heldHardwareFrames is a number of frames, got $heldHardwareFrames" }
    }

    @Deprecated("Use the constructor with views.", level = DeprecationLevel.HIDDEN)
    public constructor(
        skipLoopFilter: DecoderSkip? = null,
        skipFrame: DecoderSkip? = null,
        errorDetection: Set<ErrorDetection> = emptySet(),
        threadType: DecoderThreadType? = null,
        options: Map<String, String> = emptyMap(),
        heldHardwareFrames: Int = 0,
    ) : this(skipLoopFilter, skipFrame, errorDetection, threadType, options, heldHardwareFrames, null)

    @Deprecated("Use the constructor with heldHardwareFrames.", level = DeprecationLevel.HIDDEN)
    public constructor(
        skipLoopFilter: DecoderSkip? = null,
        skipFrame: DecoderSkip? = null,
        errorDetection: Set<ErrorDetection> = emptySet(),
        threadType: DecoderThreadType? = null,
        options: Map<String, String> = emptyMap(),
    ) : this(skipLoopFilter, skipFrame, errorDetection, threadType, options, 0, null)

    /** The exact option pairs, in a stable order: typed knobs first, escape hatch after. [views] is not there, because its value needs the stream. */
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
            heldHardwareFrames == other.heldHardwareFrames &&
            views == other.views
    }

    override fun hashCode(): Int {
        var result = skipLoopFilter.hashCode()
        result = 31 * result + skipFrame.hashCode()
        result = 31 * result + errorDetection.hashCode()
        result = 31 * result + threadType.hashCode()
        result = 31 * result + options.hashCode()
        result = 31 * result + heldHardwareFrames
        result = 31 * result + views.hashCode()
        return result
    }

    override fun toString(): String =
        "DecoderOptions(skipLoopFilter=$skipLoopFilter, skipFrame=$skipFrame, errorDetection=$errorDetection, threadType=$threadType, options=$options, heldHardwareFrames=$heldHardwareFrames, views=$views)"

    /** Returns a copy of this value with the given properties replaced. */
    @Throws(IllegalArgumentException::class)
    public fun copy(
        skipLoopFilter: DecoderSkip? = this.skipLoopFilter,
        skipFrame: DecoderSkip? = this.skipFrame,
        errorDetection: Set<ErrorDetection> = this.errorDetection,
        threadType: DecoderThreadType? = this.threadType,
        options: Map<String, String> = this.options,
        heldHardwareFrames: Int = this.heldHardwareFrames,
        views: ViewSelection? = this.views,
    ): DecoderOptions = DecoderOptions(skipLoopFilter, skipFrame, errorDetection, threadType, options, heldHardwareFrames, views)

    @Deprecated("Use the copy with views.", level = DeprecationLevel.HIDDEN)
    @Throws(IllegalArgumentException::class)
    public fun copy(
        skipLoopFilter: DecoderSkip? = this.skipLoopFilter,
        skipFrame: DecoderSkip? = this.skipFrame,
        errorDetection: Set<ErrorDetection> = this.errorDetection,
        threadType: DecoderThreadType? = this.threadType,
        options: Map<String, String> = this.options,
        heldHardwareFrames: Int = this.heldHardwareFrames,
    ): DecoderOptions = DecoderOptions(skipLoopFilter, skipFrame, errorDetection, threadType, options, heldHardwareFrames, views)

    @Deprecated("Use the copy with heldHardwareFrames.", level = DeprecationLevel.HIDDEN)
    @Throws(IllegalArgumentException::class)
    public fun copy(
        skipLoopFilter: DecoderSkip? = this.skipLoopFilter,
        skipFrame: DecoderSkip? = this.skipFrame,
        errorDetection: Set<ErrorDetection> = this.errorDetection,
        threadType: DecoderThreadType? = this.threadType,
        options: Map<String, String> = this.options,
    ): DecoderOptions = DecoderOptions(skipLoopFilter, skipFrame, errorDetection, threadType, options, heldHardwareFrames, views)
}

private const val HELD_FRAMES_OPTION = "extra_hw_frames"

/**
 * The surfaces that a Direct3D 11 decoder opens with beyond its own need when the caller says nothing, so
 * that a short queue of frames works. One surface of 4K in 10 bits takes about 25 MB.
 */
internal const val D3D11_SPARE_SURFACES: Int = 4

/**
 * The option pairs of the decoder of [stream]: the one named [decoder], or the usual one when that is null, with [hardware]
 * attached to it.
 */
internal fun DecoderOptions?.pairsFor(stream: StreamInfo, hardware: HardwareAccel?, decoder: DecoderId?): List<Pair<String, String>> {
    val views = this?.views?.idsOf(stream.video?.views.orEmpty())
    if (views != null && (hardware != null || decoder != null && decoder.name != "hevc")) {
        throw FFmpegException(
            FFmpegError.InvalidArgument(0, "${hardware ?: decoder} decodes only the first view of this video. Decode in software for ${this.views}"),
        )
    }
    val pairs = this?.compile().orEmpty() + listOfNotNull(views?.let { "view_ids" to it })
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
