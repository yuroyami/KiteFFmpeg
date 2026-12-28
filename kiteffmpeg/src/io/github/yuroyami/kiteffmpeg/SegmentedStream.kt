package io.github.yuroyami.kiteffmpeg

/** The two ways to stream over plain HTTP that a [SegmentedStream] can take. */
public enum class StreamFormat {
    /** Apple's HTTP Live Streaming. The main playlist is `<name>.m3u8`. */
    Hls,

    /** MPEG-DASH. The manifest is `<name>.mpd`. KiteFFmpeg writes it and has no reader for it. */
    Dash,
}

/** What each segment of a [SegmentedStream] is. */
public enum class SegmentType {
    /** Fragmented MP4 (CMAF), with one file of headers for each playlist. HLS and DASH play the same segments. */
    FragmentedMp4,

    /** MPEG-TS, for old HLS players. DASH does not take it. */
    MpegTs,
}

/** How a [SegmentedStream] is watched. */
public enum class StreamKind {
    /** After it is finished. Every segment stays, and HLS names the segments once the sink closes. */
    OnDemand,

    /** While it is written and afterwards. Every segment stays, and the playlist grows with each one. */
    Event,

    /** While it is written. The playlist names the last [SegmentedStream.keptSegments]. A segment is deleted once no player can still ask for it. */
    Live,
}

/**
 * A stream that a player loads in short pieces over HTTP: HLS or DASH (#540). [MediaSink.openStream] writes one, and so does
 * a [Transcoder] or a [Remuxer] into [MediaOutput.stream].
 *
 * Every video track of the sink is one quality of the stream, and a player changes between them. The sound is a track of its own
 * that all of them share, and each further one is another language. Only HLS of one quality and one sound in segments of
 * MPEG-TS has both in the same files. Nothing but pictures and sound fits in.
 * An encoder puts silence before a sound that begins after the pictures, because players take it for one from the start.
 *
 * ```kotlin
 * val sink = MediaSink.openStream("/srv/live", SegmentedStream(kind = StreamKind.Live, segmentMicros = 2_000_000))
 * ```
 *
 * All files lie in one folder and start with [name]: `main.m3u8`, and for each track `main_video0.m3u8`,
 * `main_video0_init.mp4` and `main_video0_00000.m4s`, or the same with `audio0`. DASH counts the tracks without a word, as in `main_0_00001.m4s`.
 */
public class SegmentedStream @Throws(IllegalArgumentException::class) public constructor(
    /** HLS or DASH. */
    public val format: StreamFormat = StreamFormat.Hls,
    /** Whether the stream is watched while it is written, and whether it keeps its segments. */
    public val kind: StreamKind = StreamKind.OnDemand,
    /**
     * How long a segment is, in microseconds. A segment starts at a keyframe, so an encoder of the sink writes one there. A
     * copied stream has its own, and its segments end at the first keyframe after this time.
     */
    public val segmentMicros: Long = 6_000_000L,
    /** What a segment is. */
    public val segmentType: SegmentType = SegmentType.FragmentedMp4,
    /** How many segments the playlist of a [StreamKind.Live] stream names. Null names 5. The other kinds keep all. */
    public val keptSegments: Int? = null,
    /** What the name of every file starts with: letters, digits, `-` and `_`. */
    public val name: String = "main",
    /**
     * Raw options of FFmpeg's `hls` or `dash` muxer. They win over what this class sets. `hls_flags` with a sign in front, such as
     * `+program_date_time`, changes the flags that this class sets, and without one it replaces them all.
     */
    public val options: Map<String, String> = emptyMap(),
) {
    init {
        require(segmentMicros in 100_000L..3_600_000_000L) { "a segment lasts from a tenth of a second to an hour, got $segmentMicros microseconds" }
        // The dash muxer counts them in 31 bits.
        require(format == StreamFormat.Hls || segmentMicros <= Int.MAX_VALUE) { "a segment of DASH lasts at most 35 minutes, got $segmentMicros microseconds" }
        require(format == StreamFormat.Hls || segmentType != SegmentType.MpegTs) { "DASH takes segments of fragmented MP4 only" }
        require(keptSegments == null || kind == StreamKind.Live) { "only a live stream drops segments, so keptSegments is for StreamKind.Live" }
        require(keptSegments == null || keptSegments in 1..100_000) { "a live stream keeps at least one segment, got $keptSegments" }
        require(name.isNotEmpty() && name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }) {
            "a name of letters, digits, - and _ is safe in every address, got \"$name\""
        }
    }

    /** The name of the file that a player opens: `main.m3u8` or `main.mpd`, with [name] in the place of `main`. */
    public val mainFile: String get() = name + if (format == StreamFormat.Hls) ".m3u8" else ".mpd"

    private val parts get() = listOf(format, kind, segmentMicros, segmentType, keptSegments, name, options)

    override fun equals(other: Any?): Boolean = this === other || other is SegmentedStream && parts == other.parts

    override fun hashCode(): Int = parts.hashCode()

    override fun toString(): String =
        "SegmentedStream(format=$format, kind=$kind, segmentMicros=$segmentMicros, segmentType=$segmentType, keptSegments=$keptSegments, name=$name, options=$options)"

    /** Returns a copy of this value with the given properties replaced. */
    @Throws(IllegalArgumentException::class)
    public fun copy(
        format: StreamFormat = this.format,
        kind: StreamKind = this.kind,
        segmentMicros: Long = this.segmentMicros,
        segmentType: SegmentType = this.segmentType,
        keptSegments: Int? = this.keptSegments,
        name: String = this.name,
        options: Map<String, String> = this.options,
    ): SegmentedStream = SegmentedStream(format, kind, segmentMicros, segmentType, keptSegments, name, options)
}

/**
 * Takes the files of a [SegmentedStream] one by one instead of a folder: an upload, a server in the app, or memory (#540).
 *
 * [create] is called for every segment and again for every update of a playlist, with the name that the playlists know the
 * file by, such as `main_video0_00003.m4s` or `main.m3u8`. A playlist comes after the segments that it names.
 *
 * Threading and blocking. Every call arrives on the thread that writes the output, one call at a time. A call that blocks
 * holds the encoders, so hand a slow upload to a thread of your own. Failures are thrown: an exception fails the write that
 * caused it with an [FFmpegException] whose cause is that exception, and no other file is opened after it.
 *
 * Closing the [MediaSink] from inside one of these calls is refused.
 */
public fun interface MediaFileSink {
    /**
     * Where the bytes of [name] go. A name that was there before replaces that file.
     *
     * The library owns the answer. It writes the file from its start to its end and never calls [MediaByteSink.seek]. Then it
     * calls [MediaByteSink.flush] and [MediaByteSink.close]. A close without a flush means that the file is not whole, so do
     * not show it to a player.
     */
    public fun create(name: String): MediaByteSink

    /** A live stream dropped the segment [name], which no playlist names any more. The default does nothing. */
    public fun delete(name: String) {}
}
