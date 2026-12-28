package io.github.yuroyami.kiteffmpeg

/**
 * One input of a [Remuxer.remux] or a [Remuxer.join] that takes several: a file or bytes, and what of it
 * goes into the output.
 */
public class RemuxInput(
    /** Where to read. */
    public val input: MediaInput,
    /**
     * The streams to copy, by their index. Null copies every stream that the output can hold, as
     * [Remuxer.remux] does for a single input.
     */
    public val streamIndices: List<Int>? = null,
    /**
     * Where the cut starts, in microseconds, relative to the start of the content (see [MediaSource.startTimeMicros]). An input
     * with a picture starts at the last keyframe at or before it.
     */
    public val startMicros: Long = 0L,
    /** Where the cut ends, on the same scale. A packet that decodes at it or later is left out. */
    public val endMicros: Long = Long.MAX_VALUE,
    /**
     * Where [startMicros] of this input lies in the output, in microseconds, counted as the other inputs
     * count theirs: 2,000,000 lets a commentary start two seconds after a film at 0. The output still begins
     * at the first thing that any stream shows, so for one input this moves only subtitles that are alone in the
     * output. Of a file of subtitles that a negative value moves back, a line that has begun by 0 shows from there on, and
     * one that is over by then is left out. A [Remuxer.join] places its clips itself, and takes only 0.
     */
    public val atMicros: Long = 0L,
    /**
     * Converts the text subtitles of this input to this codec, such as [CodecId.MovText] for MP4. A stream that
     * has it already is copied, unless [subtitleCharacterSet] is set. Null copies every subtitle stream as it is.
     */
    public val subtitleCodec: CodecId? = null,
    /**
     * The character set of text subtitles that are not UTF-8, for [subtitleCodec], which it requires. It names
     * what [MediaSource.openSubtitleDecoder] takes.
     */
    public val subtitleCharacterSet: String? = null,
    /**
     * What to change in the compressed packets of a stream, by its index: the filters run one behind the other, and
     * nothing is decoded. A stream that is converted by [subtitleCodec] takes none, and neither does a [Remuxer.join].
     */
    public val bitstreamFilters: Map<Int, List<BitstreamFilter>> = emptyMap(),
) {
    /** The file or the URL at [path]. See [MediaInput.path]. */
    public constructor(
        path: String,
        streamIndices: List<Int>? = null,
        startMicros: Long = 0L,
        endMicros: Long = Long.MAX_VALUE,
        atMicros: Long = 0L,
        subtitleCodec: CodecId? = null,
        subtitleCharacterSet: String? = null,
        bitstreamFilters: Map<Int, List<BitstreamFilter>> = emptyMap(),
    ) : this(MediaInput.path(path), streamIndices, startMicros, endMicros, atMicros, subtitleCodec, subtitleCharacterSet, bitstreamFilters)

    /** The constructor before [bitstreamFilters], kept so that compiled callers still link. */
    @Deprecated("Use the constructor with bitstreamFilters.", level = DeprecationLevel.HIDDEN)
    public constructor(
        input: MediaInput,
        streamIndices: List<Int>? = null,
        startMicros: Long = 0L,
        endMicros: Long = Long.MAX_VALUE,
        atMicros: Long = 0L,
        subtitleCodec: CodecId? = null,
        subtitleCharacterSet: String? = null,
    ) : this(input, streamIndices, startMicros, endMicros, atMicros, subtitleCodec, subtitleCharacterSet, emptyMap())

    /** The constructor with a path before [bitstreamFilters], kept so that compiled callers still link. */
    @Deprecated("Use the constructor with bitstreamFilters.", level = DeprecationLevel.HIDDEN)
    public constructor(
        path: String,
        streamIndices: List<Int>? = null,
        startMicros: Long = 0L,
        endMicros: Long = Long.MAX_VALUE,
        atMicros: Long = 0L,
        subtitleCodec: CodecId? = null,
        subtitleCharacterSet: String? = null,
    ) : this(MediaInput.path(path), streamIndices, startMicros, endMicros, atMicros, subtitleCodec, subtitleCharacterSet, emptyMap())

    override fun equals(other: Any?): Boolean =
        this === other || (
            other is RemuxInput &&
                input == other.input &&
                streamIndices == other.streamIndices &&
                startMicros == other.startMicros &&
                endMicros == other.endMicros &&
                atMicros == other.atMicros &&
                subtitleCodec == other.subtitleCodec &&
                subtitleCharacterSet == other.subtitleCharacterSet &&
                bitstreamFilters == other.bitstreamFilters
        )

    override fun hashCode(): Int {
        var result = input.hashCode()
        result = 31 * result + streamIndices.hashCode()
        result = 31 * result + startMicros.hashCode()
        result = 31 * result + endMicros.hashCode()
        result = 31 * result + atMicros.hashCode()
        result = 31 * result + subtitleCodec.hashCode()
        result = 31 * result + subtitleCharacterSet.hashCode()
        result = 31 * result + bitstreamFilters.hashCode()
        return result
    }

    override fun toString(): String =
        "RemuxInput(input=$input, streamIndices=$streamIndices, startMicros=$startMicros, endMicros=$endMicros, atMicros=$atMicros, " +
            "subtitleCodec=$subtitleCodec, subtitleCharacterSet=$subtitleCharacterSet, bitstreamFilters=$bitstreamFilters)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        input: MediaInput = this.input,
        streamIndices: List<Int>? = this.streamIndices,
        startMicros: Long = this.startMicros,
        endMicros: Long = this.endMicros,
        atMicros: Long = this.atMicros,
        subtitleCodec: CodecId? = this.subtitleCodec,
        subtitleCharacterSet: String? = this.subtitleCharacterSet,
        bitstreamFilters: Map<Int, List<BitstreamFilter>> = this.bitstreamFilters,
    ): RemuxInput = RemuxInput(input, streamIndices, startMicros, endMicros, atMicros, subtitleCodec, subtitleCharacterSet, bitstreamFilters)

    /** The [copy] before [bitstreamFilters], kept so that compiled callers still link. */
    @Deprecated("Use the copy with bitstreamFilters.", level = DeprecationLevel.HIDDEN)
    public fun copy(
        input: MediaInput = this.input,
        streamIndices: List<Int>? = this.streamIndices,
        startMicros: Long = this.startMicros,
        endMicros: Long = this.endMicros,
        atMicros: Long = this.atMicros,
        subtitleCodec: CodecId? = this.subtitleCodec,
        subtitleCharacterSet: String? = this.subtitleCharacterSet,
    ): RemuxInput = RemuxInput(input, streamIndices, startMicros, endMicros, atMicros, subtitleCodec, subtitleCharacterSet, bitstreamFilters)
}
