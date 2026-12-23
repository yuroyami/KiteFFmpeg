package io.github.yuroyami.kiteffmpeg

/** Reports how far a transcode is to [publish], once every few frames. */
internal class TranscodeProgressReport(
    private val outputs: TranscodeOutputs,
    private val startMicros: Long,
    private val input: InputProgress,
    private val framePath: VideoFramePath,
    /** How many damaged packets and frames of the input were skipped so far. */
    private val skipped: () -> Long,
    private val publish: ((TranscodeProgress) -> Unit)?,
) {
    private val every = if (outputs.video != null) 30L else 100L
    private var sinceReport = 0L
    private val primary = outputs.video?.core ?: outputs.audio.values.firstOrNull()?.core

    /**
     * How far a COPY-only output has got, in microseconds. Copied packets carry the timeline as
     * well as frames do, and a transcode with nothing to encode has no encoder to ask.
     */
    private var copiedMicros = 0L

    /** True when no encoder runs, so the copied packets drive the report. */
    val isCopyOnly: Boolean get() = primary == null

    fun noteCopied(micros: Long) {
        if (micros > copiedMicros) copiedMicros = micros
    }

    /** Notes that stream [index] of the input was read up to [micros], from the start of the content. */
    fun noteRead(index: Int, micros: Long): Unit = input.read(index, micros)

    /** Sends a report when one is due, or the last one when the run [ended] normally. */
    fun tick(ended: Boolean = false) {
        if (publish == null) return
        sinceReport += 1
        if (!ended && sinceReport < every) return
        sinceReport = 0
        val outputMicros = primary?.outputMicros ?: (copiedMicros - startMicros).coerceAtLeast(0)
        publish(
            TranscodeProgress(
                framesEncoded = outputs.video?.core?.framesEncoded ?: 0,
                outputMicros = outputMicros,
                fraction = if (ended) 1.0 else input.fraction,
                videoFramePath = framePath,
                videoEncoder = outputs.videoEncoderId,
                corruptDataSkipped = skipped(),
            ),
        )
    }
}
