package io.github.yuroyami.kiteffmpeg

/**
 * One container chapter, bounds in microseconds on the same ABSOLUTE
 * timeline every other timestamp KiteFFmpeg reports uses. [positionMicros] gives the start on
 * the relative timeline that seeks and trims accept.
 */
public class Chapter(
    /** The number that the container gives the chapter. It need not start at 0 or count up. */
    public val id: Long,
    /** The first moment of the chapter, in microseconds. */
    public val startMicros: Long,
    /** The moment that the chapter ends, in microseconds. It does not belong to the chapter: the next one can start there. */
    public val endMicros: Long,
    /** The chapter's own metadata dictionary. The title, when the container wrote one, is here. */
    public val metadata: Map<String, String> = emptyMap(),
) {
    /** The `title` of [metadata], or null when the container wrote none. */
    public val title: String? get() = metadata["title"]

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Chapter) return false
        return id == other.id &&
            startMicros == other.startMicros &&
            endMicros == other.endMicros &&
            metadata == other.metadata
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + startMicros.hashCode()
        result = 31 * result + endMicros.hashCode()
        result = 31 * result + metadata.hashCode()
        return result
    }

    override fun toString(): String =
        "Chapter(id=$id, startMicros=$startMicros, endMicros=$endMicros, metadata=$metadata)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        id: Long = this.id,
        startMicros: Long = this.startMicros,
        endMicros: Long = this.endMicros,
        metadata: Map<String, String> = this.metadata,
    ): Chapter = Chapter(id, startMicros, endMicros, metadata)
}

/**
 * The container-level facts in one value: what a player's media screen shows before any
 * stream is selected. Assembled from the source's own members, so it can never disagree with
 * them.
 */
@Deprecated("MediaProbe holds the same facts and more.", ReplaceWith("MediaProbe", "io.github.yuroyami.kiteffmpeg.MediaProbe"))
@Suppress("DEPRECATION")
public class MediaInfo(
    /** See [MediaProbe.durationMicros]. */
    public val durationMicros: Long?,
    /** See [MediaProbe.formatName]. */
    public val formatName: String,
    /** See [MediaProbe.metadata]. */
    public val metadata: Map<String, String>,
    /** See [MediaProbe.chapters]. */
    public val chapters: List<Chapter>,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MediaInfo) return false
        return durationMicros == other.durationMicros &&
            formatName == other.formatName &&
            metadata == other.metadata &&
            chapters == other.chapters
    }

    override fun hashCode(): Int {
        var result = durationMicros.hashCode()
        result = 31 * result + formatName.hashCode()
        result = 31 * result + metadata.hashCode()
        result = 31 * result + chapters.hashCode()
        return result
    }

    override fun toString(): String =
        "MediaInfo(durationMicros=$durationMicros, formatName=$formatName, metadata=$metadata, chapters=$chapters)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        durationMicros: Long? = this.durationMicros,
        formatName: String = this.formatName,
        metadata: Map<String, String> = this.metadata,
        chapters: List<Chapter> = this.chapters,
    ): MediaInfo = MediaInfo(durationMicros, formatName, metadata, chapters)
}

/** The assembled container-level view. Reads only members the source already exposes. */
@Deprecated("toProbe() answers the same facts and more.", ReplaceWith("toProbe()", "io.github.yuroyami.kiteffmpeg.toProbe"))
@Suppress("DEPRECATION")
public val MediaSource.mediaInfo: MediaInfo
    get() = MediaInfo(
        durationMicros = durationMicros,
        formatName = formatName,
        metadata = metadata,
        chapters = chapters,
    )

/**
 * [chapters] of a source moved onto the timeline of an output cut from it: [originMicros] is the
 * absolute time that becomes zero and [lengthMicros] how long the output runs, or
 * [Long.MAX_VALUE] when it runs to the end. A chapter outside the window is dropped and one
 * crossing its edge is clipped to it.
 */
internal fun chaptersForOutput(chapters: List<Chapter>, originMicros: Long, lengthMicros: Long): List<Chapter> =
    chapters.mapNotNull { chapter ->
        val start = (chapter.startMicros - originMicros).coerceAtLeast(0L)
        val end = (chapter.endMicros - originMicros).let { if (lengthMicros == Long.MAX_VALUE) it else minOf(it, lengthMicros) }
        if (end <= start) null else chapter.copy(startMicros = start, endMicros = end)
    }

/**
 * A source's chapters for an output cut from it, waiting for the origin the output's media takes.
 *
 * Copied media is rebased on the earliest time the output shows (#153), and a copy cut between
 * keyframes writes from the keyframe before the cut, so that origin is known only once the first
 * packets or frame are seen. The sink places these chapters against it when it writes its header
 * (#144). They used to be placed against the requested start, and showed early by the distance
 * from that keyframe to the cut.
 */
internal class SourceChapters(
    val chapters: List<Chapter>,
    /** The absolute time of the requested start, the origin when the output writes no timestamp. */
    val requestedOriginMicros: Long,
    /** The absolute time the output ends at, or [Long.MAX_VALUE] when it runs to the end. */
    val endMicros: Long,
    /** Whether the source has no film. */
    val isSoundAlone: Boolean,
) {
    /**
     * The chapters on the timeline of an output whose zero is the absolute time [originMicros]. A copy of sound that starts at a
     * mark begins with the packet before it, so the last moment of the chapter before the mark goes to the one behind it. A film
     * shows the pictures from its keyframe to the mark, so they keep their chapter.
     */
    fun placedAt(originMicros: Long): List<Chapter> {
        val ended = if (!isSoundAlone) emptyList() else chapters.filter { it.endMicros in originMicros + 1..minOf(requestedOriginMicros, originMicros + SHORT_REST_MICROS) }
        val placed = chaptersForOutput(
            if (ended.isEmpty()) chapters else chapters - ended.toSet(),
            originMicros = originMicros,
            lengthMicros = if (endMicros == Long.MAX_VALUE) Long.MAX_VALUE else endMicros - originMicros,
        )
        val followsAt = ended.mapTo(HashSet()) { it.endMicros - originMicros }
        return if (ended.isEmpty()) placed else placed.map { if (it.startMicros in followsAt) it.copy(startMicros = 0L) else it }
    }

    companion object {
        /** How much of a chapter that ends by the requested start is no chapter of the output. */
        private const val SHORT_REST_MICROS = 100_000L

        /** [source]'s chapters for an output of the window from [startMicros] to [endMicros], both relative. */
        fun of(source: MediaSource, startMicros: Long, endMicros: Long): SourceChapters = SourceChapters(
            chapters = source.chapters,
            requestedOriginMicros = source.startTimeMicros + startMicros,
            endMicros = if (endMicros == Long.MAX_VALUE) Long.MAX_VALUE else source.startTimeMicros + endMicros,
            isSoundAlone = source.streams.none { it.type == MediaType.Video && !it.disposition.attachedPicture },
        )
    }
}
