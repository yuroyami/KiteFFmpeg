package io.github.yuroyami.kiteffmpeg

/**
 * One programme of a source: a set of its streams that play together (#148).
 *
 * A DVB recording or an IPTV multiplex carries several channels in one MPEG transport stream, each
 * with its own picture, sound and subtitles, and a flat stream list cannot say which sound belongs
 * to which picture. The transport stream says it in its programme tables, and names each channel
 * in its service description table. A transport stream with one channel has one programme.
 *
 * FFmpeg also makes one programme for each variant of an HLS master playlist, with the variant's
 * bit rate under `variant_bitrate` in [metadata], and one programme holding every stream of a DASH
 * presentation. A container with no such tables, such as MP4 or Matroska, has none.
 *
 * A stream can belong to more than one programme, as an audio track two channels share does. It
 * can also belong to none, as a transport stream's stream does when FFmpeg found it by its packets
 * rather than in a programme table.
 */
public class Program(
    /** FFmpeg's identifier for this programme, which no other programme of its source has. */
    public val id: Int,
    /**
     * The programme number the container states, which in a transport stream is the service id
     * that the DVB and ATSC guide tables name a channel by. Null when the container states none,
     * as HLS and DASH do not. A transport stream states it in its programme association table, so
     * a channel that only its service description table names has none, and no streams either.
     */
    public val number: Int?,
    /**
     * The [StreamInfo.index] of each stream in this programme, in the order the container lists
     * them. Every one names a stream in [MediaSource.streams].
     */
    public val streamIndices: List<Int>,
    /**
     * The programme's own tags. A transport stream's channel name and provider are here, under
     * `service_name` and `service_provider`.
     */
    public val metadata: Map<String, String> = emptyMap(),
) {
    /** The channel's name from the service description table, or null when there is none. */
    public val serviceName: String? get() = metadata["service_name"]

    /** The former name of [streamIndices]. */
    @Deprecated("Renamed to streamIndices.", ReplaceWith("streamIndices"))
    public val streamIndexes: List<Int> get() = streamIndices

    /** Who provides the channel, from the same table, or null when there is none. */
    public val serviceProvider: String? get() = metadata["service_provider"]

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Program) return false
        return id == other.id &&
            number == other.number &&
            streamIndices == other.streamIndices &&
            metadata == other.metadata
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + number.hashCode()
        result = 31 * result + streamIndices.hashCode()
        result = 31 * result + metadata.hashCode()
        return result
    }

    override fun toString(): String =
        "Program(id=$id, number=$number, streamIndices=$streamIndices, metadata=$metadata)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        id: Int = this.id,
        number: Int? = this.number,
        streamIndices: List<Int> = this.streamIndices,
        metadata: Map<String, String> = this.metadata,
    ): Program = Program(id, number, streamIndices, metadata)
}

/**
 * A programme from what the C layer reads (#148): the number FFmpeg holds is 0 when the container
 * states none, and a stream index is kept only when it names one of [known], the indexes of the
 * source's streams, so a programme never names a stream its source does not list.
 */
internal fun programOf(
    id: Int,
    number: Int,
    streamIndices: List<Int>,
    metadata: Map<String, String>,
    known: Set<Int>,
): Program = Program(
    id = id,
    number = number.takeIf { it > 0 },
    streamIndices = streamIndices.filter { it in known },
    metadata = metadata,
)
