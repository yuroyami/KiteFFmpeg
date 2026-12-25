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
    /** The chapters, or an empty list. Their times include [startTimeMicros]. */
    public val chapters: List<Chapter>,
    /** Every stream, in the order of the container. A [StreamInfo.index] is a place in this list. */
    public val streams: List<StreamInfo>,
    /** The programmes, each a set of [streams] that play together. Empty for most containers; see [Program]. */
    public val programs: List<Program> = emptyList(),
    /** What a Matroska file says about its segment and editions, or null; see [MediaSource.matroska]. */
    public val matroska: MatroskaSegment? = null,
    /**
     * Where [durationMicros] came from, or null when there is no duration; see
     * [MediaSource.durationOrigin]. [DurationOrigin.Bitrate] marks a length that FFmpeg guessed, which
     * can be wrong by minutes.
     */
    public val durationOrigin: DurationOrigin? = null,
    /** The option keys that the probe's open did not use; see [MediaSource.unusedOpenOptions]. */
    public val unusedOpenOptions: List<String> = emptyList(),
    /** The groups of [streams] that belong together; see [MediaSource.streamGroups]. */
    public val streamGroups: List<StreamGroup> = emptyList(),
) {
    /** The constructor before [streamGroups], kept so that compiled callers still link. */
    @Deprecated("Use the constructor with streamGroups.", level = DeprecationLevel.HIDDEN)
    public constructor(
        formatName: String,
        durationMicros: Long?,
        startTimeMicros: Long,
        isSeekable: Boolean,
        bitrateBps: Long?,
        metadata: Map<String, String>,
        chapters: List<Chapter>,
        streams: List<StreamInfo>,
        programs: List<Program> = emptyList(),
        matroska: MatroskaSegment? = null,
        durationOrigin: DurationOrigin? = null,
        unusedOpenOptions: List<String> = emptyList(),
    ) : this(
        formatName, durationMicros, startTimeMicros, isSeekable, bitrateBps, metadata, chapters, streams, programs, matroska,
        durationOrigin, unusedOpenOptions, emptyList(),
    )

    /** The constructor before [durationOrigin] and [unusedOpenOptions], kept so that compiled callers still link. */
    @Deprecated("Use the constructor with durationOrigin and unusedOpenOptions.", level = DeprecationLevel.HIDDEN)
    public constructor(
        formatName: String,
        durationMicros: Long?,
        startTimeMicros: Long,
        isSeekable: Boolean,
        bitrateBps: Long?,
        metadata: Map<String, String>,
        chapters: List<Chapter>,
        streams: List<StreamInfo>,
        programs: List<Program> = emptyList(),
        matroska: MatroskaSegment? = null,
    ) : this(
        formatName, durationMicros, startTimeMicros, isSeekable, bitrateBps, metadata, chapters, streams, programs, matroska,
        durationOrigin = null,
    )

    /**
     * The video stream that [MediaSource.primaryVideo] names for this file: the first one that is not
     * cover art, or the cover art of a file with no other picture.
     */
    public val primaryVideo: StreamInfo?
        get() = TrackSelector.Default.selectVideo(streams)

    /**
     * The audio stream that [MediaSource.primaryAudio] names for this file, which passes over a
     * commentary and an audio description, or null when there is none.
     */
    public val primaryAudio: StreamInfo?
        get() = TrackSelector.Default.selectAudio(streams, programs, primaryVideo)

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
            matroska == other.matroska &&
            durationOrigin == other.durationOrigin &&
            unusedOpenOptions == other.unusedOpenOptions &&
            streamGroups == other.streamGroups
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
        result = 31 * result + durationOrigin.hashCode()
        result = 31 * result + unusedOpenOptions.hashCode()
        result = 31 * result + streamGroups.hashCode()
        return result
    }

    override fun toString(): String =
        "MediaProbe(formatName=$formatName, durationMicros=$durationMicros, startTimeMicros=$startTimeMicros, isSeekable=$isSeekable, bitrateBps=$bitrateBps, metadata=$metadata, chapters=$chapters, streams=$streams, programs=$programs, matroska=$matroska, durationOrigin=$durationOrigin, unusedOpenOptions=$unusedOpenOptions, streamGroups=$streamGroups)"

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
        durationOrigin: DurationOrigin? = this.durationOrigin,
        unusedOpenOptions: List<String> = this.unusedOpenOptions,
        streamGroups: List<StreamGroup> = this.streamGroups,
    ): MediaProbe = MediaProbe(formatName, durationMicros, startTimeMicros, isSeekable, bitrateBps, metadata, chapters, streams, programs, matroska, durationOrigin, unusedOpenOptions, streamGroups)

    /** The [copy] before [streamGroups], kept so that compiled callers still link. */
    @Deprecated("Use the copy with streamGroups.", level = DeprecationLevel.HIDDEN)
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
        durationOrigin: DurationOrigin? = this.durationOrigin,
        unusedOpenOptions: List<String> = this.unusedOpenOptions,
    ): MediaProbe = MediaProbe(formatName, durationMicros, startTimeMicros, isSeekable, bitrateBps, metadata, chapters, streams, programs, matroska, durationOrigin, unusedOpenOptions, streamGroups)

    /** The [copy] before [durationOrigin] and [unusedOpenOptions], kept so that compiled callers still link. */
    @Deprecated("Use the copy with durationOrigin and unusedOpenOptions.", level = DeprecationLevel.HIDDEN)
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
    ): MediaProbe = MediaProbe(formatName, durationMicros, startTimeMicros, isSeekable, bitrateBps, metadata, chapters, streams, programs, matroska, durationOrigin, unusedOpenOptions, streamGroups)
}

/**
 * Opens [path], reads what it says about itself, and closes it again.
 *
 * Blocking, exactly like [MediaSource.Companion.open], which it is: a probe is an open, a read of
 * already-parsed fields, and a close. Call it off the UI thread, and expect a network URL to cost
 * what opening one costs. [probeIn] does that from a coroutine, and stops the probe with it.
 *
 * [options] are the pairs of the options open, and the ones that FFmpeg did not use come back in
 * [MediaProbe.unusedOpenOptions]. [interrupt] lets another thread stop the probe while it waits, for
 * example for a server that never answers; the probe then fails with [FFmpegError.Interrupted].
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
    interrupt: OpenInterrupt? = null,
): MediaProbe = open(path, options, interrupt).use { it.toProbe() }

/** The probe of a path before `interrupt`, kept so that compiled callers still link. */
@Deprecated("Use the overload with interrupt.", level = DeprecationLevel.HIDDEN)
@Throws(FFmpegException::class)
public fun MediaSource.Companion.probe(
    path: String,
    options: Map<String, String> = emptyMap(),
): MediaProbe = probe(path, options, interrupt = null)

/**
 * The same over caller-supplied bytes. The probe owns [io] from the call on and closes it once, also
 * when it fails, so [io] is spent when this returns or throws.
 *
 * [url], [mimeType] and [nestedOpener] say where the bytes come from, as they do in the byte-source
 * [MediaSource.Companion.open]. An HLS playlist needs them for its segments, because a probe reads
 * the start of the first one.
 */
@Throws(FFmpegException::class)
public fun MediaSource.Companion.probe(
    io: MediaByteSource,
    options: Map<String, String> = emptyMap(),
    interrupt: OpenInterrupt? = null,
    url: String? = null,
    mimeType: String? = null,
    nestedOpener: MediaByteOpener? = null,
): MediaProbe = open(io, options, interrupt, url, mimeType, nestedOpener).use { it.toProbe() }

/** The probe of bytes before `interrupt`, `url`, `mimeType` and `nestedOpener`, kept so that compiled callers still link. */
@Deprecated("Use the overload with interrupt, url, mimeType and nestedOpener.", level = DeprecationLevel.HIDDEN)
@Throws(FFmpegException::class)
public fun MediaSource.Companion.probe(
    io: MediaByteSource,
    options: Map<String, String> = emptyMap(),
): MediaProbe = probe(io, options, interrupt = null)

/**
 * What this open source says about itself now, as the value that [MediaSource.Companion.probe] answers.
 * It does not close the source, and a later change of the source does not change it.
 */
public fun MediaSource.toProbe(): MediaProbe = MediaProbe(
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
    durationOrigin = durationOrigin,
    unusedOpenOptions = unusedOpenOptions,
    streamGroups = streamGroups,
)
