package io.github.yuroyami.kiteffmpeg

/** Reports how far a transcode is to [publish], once every few frames. */
internal class TranscodeProgressReport(
    private val outputs: TranscodeOutputs,
    private val startMicros: Long,
    /** The length of the output in microseconds when the container says it, for the percentage. */
    private val totalMicros: Long?,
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

    fun tick(force: Boolean = false) {
        if (publish == null) return
        sinceReport += 1
        if (!force && sinceReport < every) return
        sinceReport = 0
        val outputMicros = primary?.outputMicros ?: (copiedMicros - startMicros).coerceAtLeast(0)
        publish(
            TranscodeProgress(
                framesEncoded = outputs.video?.core?.framesEncoded ?: 0,
                outputMicros = outputMicros,
                percent = totalMicros?.let { (outputMicros.toDouble() / it).coerceIn(0.0, 1.0) },
                videoFramePath = framePath,
                videoEncoder = outputs.videoEncoderId,
                corruptDataSkipped = skipped(),
            ),
        )
    }

    internal companion object {
        /** The trim window of [request], clamped by the length that [source] declares, or null when nothing says it. */
        fun totalMicros(source: MediaSource, request: TranscodeRequest): Long? {
            val duration = source.durationMicros
            val end = if (request.endMicros == Long.MAX_VALUE) duration else minOf(request.endMicros, duration ?: request.endMicros)
            return end?.let { (it - request.startMicros).coerceAtLeast(1) }
        }
    }
}
