package io.github.yuroyami.kiteffmpeg

/** One output of [Transcoder.transcodeAll]: where it goes, and what it holds. */
public class TranscodeTarget(
    /** Where this output goes. Several targets with the same [MediaOutput.stream] write one stream in as many qualities. */
    public val output: MediaOutput,
    /** What goes into it. The settings that belong to the read of the input are the same in every target. */
    public val options: TranscodeOptions,
)

/** How one output of [Transcoder.transcodeAll] ended. */
public class TranscodeOutcome(
    /** The target that this is the outcome of. */
    public val target: TranscodeTarget,
    /** Why this output is not whole, or null when it is. */
    public val failure: FFmpegException?,
) {
    override fun toString(): String = "TranscodeOutcome(failure=$failure)"
}

/** Progress snapshot delivered during [Transcoder.transcodeAll]. */
public class TranscodeAllProgress(
    /**
     * How much of the input every output is done with, from 0.0 to 1.0. An output that failed does not count. Null when
     * nothing states the length of the input, and until each output has reported once.
     */
    public val fraction: Double?,
    /** The latest report of each output, in the order of the targets, or null for one that has not begun. */
    public val outputs: List<TranscodeProgress?>,
)

/** Fails when these targets cannot share one read of the input. */
internal fun List<TranscodeTarget>.requireOneRead() {
    require(isNotEmpty()) { "Nothing to output: the list of targets is empty" }
    val first = first().options
    forEachIndexed { number, target ->
        val options = target.options
        fun same(name: String, value: (TranscodeOptions) -> Any?) = require(value(options) == value(first)) {
            "Target $number has another $name than target 0, but all of them share one read of the input"
        }
        same("startMicros", TranscodeOptions::startMicros)
        same("endMicros", TranscodeOptions::endMicros)
        same("videoDecoding", TranscodeOptions::videoDecoding)
        same("hardwareDevice", TranscodeOptions::hardwareDevice)
        same("corruptData", TranscodeOptions::corruptData)
        same("dispatcher", TranscodeOptions::dispatcher)
        require(options.passes == 1) { "Target $number asks for ${options.passes} passes, and one read of the input has one" }
    }
}
