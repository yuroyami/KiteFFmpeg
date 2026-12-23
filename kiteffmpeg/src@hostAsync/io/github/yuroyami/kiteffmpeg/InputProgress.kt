package io.github.yuroyami.kiteffmpeg

/**
 * How much of the input a transcode or a remux has read (#438), counted on the [leading] stream: the
 * picture, or the sound without one. It counts the input and not the output, because a filter that
 * moves time puts the output on another clock.
 */
internal class InputProgress(
    /** The index of the stream that leads, or null to count every stream. */
    private val leading: Int?,
    private val startMicros: Long,
    /** How much there is to read, or null when nothing says it. */
    private val totalMicros: Long?,
) {
    private var reached = startMicros

    /** Notes that stream [index] was read up to [micros], from the start of the content. */
    fun read(index: Int, micros: Long) {
        if ((leading == null || index == leading) && micros > reached) reached = micros
    }

    /** From 0.0 to 1.0, and never less than before, or null when the length is not known. */
    val fraction: Double?
        get() = totalMicros?.let { ((reached - startMicros).toDouble() / it).coerceIn(0.0, 1.0) }

    internal companion object {
        /** For the cut from [startMicros] to [endMicros] of [source], of which [streams] are used. */
        fun of(source: MediaSource, streams: List<StreamInfo>, startMicros: Long, endMicros: Long): InputProgress {
            val leading = streams.firstOrNull { it.type == MediaType.Video && !it.disposition.attachedPicture }
                ?: streams.firstOrNull { it.type == MediaType.Audio }
            val end = minOf(endMicros, source.durationMicros ?: Long.MAX_VALUE)
            val total = if (end == Long.MAX_VALUE) null else (end - startMicros).coerceAtLeast(1)
            return InputProgress(leading?.index, startMicros, total)
        }
    }
}
