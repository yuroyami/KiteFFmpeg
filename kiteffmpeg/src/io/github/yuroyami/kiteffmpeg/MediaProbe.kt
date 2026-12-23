package io.github.yuroyami.kiteffmpeg

/**
 * Everything a container says about itself, read in one call and with nothing left open.
 *
 * What it is for: deciding. A library screen wants a duration and a language list, a picker wants
 * to know whether a file is playable at all, a resume dialogue wants chapters. All of that is
 * available from an open [MediaSource] already, and every one of those callers had to remember to
 * close it. A probe that hands back a value instead of a handle cannot be leaked.
 *
 * A snapshot, not a view: nothing here changes once it is returned, and the source it was read
 * from is closed by the time you hold it.
 */
public class MediaProbe(
    /** The demuxer FFmpeg chose, for example `mov,mp4,m4a,3gp,3g2,mj2`. */
    public val formatName: String,
    /** How long the container says it is, or null when it does not say, which live sources do not. */
    public val durationMicros: Long?,
    /** Where its timeline starts. Rarely zero for a transport stream. */
    public val startTimeMicros: Long,
    /** Whether a seek can be honoured at all. */
    public val isSeekable: Boolean,
    /**
     * What the container claims its bit rate is, in bits per second, or null when it claims nothing.
     *
     * An estimate for anything variable-rate, and usually absent for a live source. Good enough to
     * label a file; not a measurement.
     */
    public val bitrateBps: Long?,
    /** Container-level tags, as the demuxer read them. */
    public val metadata: Map<String, String>,
    public val chapters: List<Chapter>,
    public val streams: List<StreamInfo>,
    /** The programmes, each a set of [streams] that play together. Empty for most containers; see [Program]. */
    public val programs: List<Program> = emptyList(),
    /** What a Matroska file says about its segment and editions, or null; see [MediaSource.matroska]. */
    public val matroska: MatroskaSegment? = null,
) {
    /**
     * The first video stream that is not cover art, which is what a thumbnail or a size wants. A file
     * whose only video is its cover art returns that picture, as [MediaSource.primaryVideo] does.
     */
    public val primaryVideo: StreamInfo?
        get() = streams.firstOrNull { it.type == MediaType.Video && !it.disposition.attachedPicture }
            ?: streams.firstOrNull { it.type == MediaType.Video }

    /** The first audio stream, which is what a duration or a language usually means. */
    public val primaryAudio: StreamInfo?
        get() = streams.firstOrNull { it.type == MediaType.Audio }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MediaProbe) return false
        return formatName == other.formatName &&
            durationMicros == other.durationMicros &&
            startTimeMicros == other.startTimeMicros &&
            isSeekable == other.isSeekable &&
            bitrateBps == other.bitrateBps &&
            metadata == other.metadata &&
            chapters == other.chapters &&
            streams == other.streams &&
            programs == other.programs &&
            matroska == other.matroska
    }

    override fun hashCode(): Int {
        var result = formatName.hashCode()
        result = 31 * result + durationMicros.hashCode()
        result = 31 * result + startTimeMicros.hashCode()
        result = 31 * result + isSeekable.hashCode()
        result = 31 * result + bitrateBps.hashCode()
        result = 31 * result + metadata.hashCode()
        result = 31 * result + chapters.hashCode()
        result = 31 * result + streams.hashCode()
        result = 31 * result + programs.hashCode()
        result = 31 * result + matroska.hashCode()
        return result
    }

    override fun toString(): String =
        "MediaProbe(formatName=$formatName, durationMicros=$durationMicros, startTimeMicros=$startTimeMicros, isSeekable=$isSeekable, bitrateBps=$bitrateBps, metadata=$metadata, chapters=$chapters, streams=$streams, programs=$programs, matroska=$matroska)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        formatName: String = this.formatName,
        durationMicros: Long? = this.durationMicros,
        startTimeMicros: Long = this.startTimeMicros,
        isSeekable: Boolean = this.isSeekable,
        bitrateBps: Long? = this.bitrateBps,
        metadata: Map<String, String> = this.metadata,
        chapters: List<Chapter> = this.chapters,
        streams: List<StreamInfo> = this.streams,
        programs: List<Program> = this.programs,
        matroska: MatroskaSegment? = this.matroska,
    ): MediaProbe = MediaProbe(formatName, durationMicros, startTimeMicros, isSeekable, bitrateBps, metadata, chapters, streams, programs, matroska)
}

/**
 * Opens [path], reads what it says about itself, and closes it again.
 *
 * Blocking, exactly like [MediaSource.Companion.open], which it is: a probe is an open, a read of
 * already-parsed fields, and a close. Call it off the UI thread, and expect a network URL to cost
 * what opening one costs.
 *
 * An extension on the companion rather than a member of it: [MediaSource] is an expect class, so a
 * member would owe an actual in four platform source sets for a body that is the same everywhere
 * and calls only what each of them already has.
 *
 * @throws FFmpegException when the source cannot be opened, the same way [MediaSource.Companion.open] does.
 */
@Throws(FFmpegException::class)
public fun MediaSource.Companion.probe(
    path: String,
    options: Map<String, String> = emptyMap(),
): MediaProbe = open(path, options).use { it.toProbe() }

/**
 * The same over caller-supplied bytes. The probe owns [io] from the call on and closes it once, also
 * when it fails, so [io] is spent when this returns or throws.
 */
@Throws(FFmpegException::class)
public fun MediaSource.Companion.probe(
    io: MediaByteSource,
    options: Map<String, String> = emptyMap(),
): MediaProbe = open(io, options).use { it.toProbe() }

private fun MediaSource.toProbe(): MediaProbe = MediaProbe(
    formatName = formatName,
    durationMicros = durationMicros,
    startTimeMicros = startTimeMicros,
    isSeekable = isSeekable,
    bitrateBps = bitrateBps,
    metadata = metadata,
    chapters = chapters,
    streams = streams,
    programs = programs,
    matroska = matroska,
)
