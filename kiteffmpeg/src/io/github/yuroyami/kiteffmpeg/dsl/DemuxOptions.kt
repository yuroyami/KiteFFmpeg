package io.github.yuroyami.kiteffmpeg.dsl

import io.github.yuroyami.kiteffmpeg.FFmpegError
import io.github.yuroyami.kiteffmpeg.FFmpegException
import io.github.yuroyami.kiteffmpeg.OpenOptions
import io.github.yuroyami.kiteffmpeg.TagDecoder

/**
 * Typed demuxer options for every call that opens an input: `MediaSource.open` and `probe`,
 * [io.github.yuroyami.kiteffmpeg.MediaInput] for a transcode and a remux, and the asynchronous runtime. They are applied between allocation and open, the only
 * moment probe sizes, flags and whitelists can act. [compile] is the pure mapping to FFmpeg's own
 * option pairs. A key FFmpeg does not consume comes back through `MediaSource.unusedOpenOptions`
 * instead of being dropped.
 *
 * ```kotlin
 * val source = MediaSource.open(url, DemuxOptions(probeSizeBytes = 1_000_000, ioTimeoutMicros = 10_000_000))
 * ```
 *
 * Two keys are refused on every route, typed or raw, with [FFmpegError.InvalidArgument]: `usetoc`,
 * and an `fflags` value that sets `fastseek`. MP3 seeking is correct only when both are left
 * alone, and either one breaks seeking in a way that looks like a player bug.
 */
public class DemuxOptions(
    /** Bytes the demuxer may read to find the streams (`probesize`; FFmpeg reads 5 000 000). */
    public val probeSizeBytes: Long? = null,
    /** How much media the stream analysis may read, in microseconds (`analyzeduration`). */
    public val analyzeDurationMicros: Long? = null,
    /** Frames read to measure a stream's frame rate (`fpsprobesize`). */
    public val fpsProbeFrames: Int? = null,
    /** Demuxer behaviour flags, added to FFmpeg's defaults rather than replacing them (`fflags`). */
    public val flags: Set<DemuxFlag> = emptySet(),
    /** The only demuxers the open may use, by FFmpeg name (`format_whitelist`); empty allows all. */
    public val formatWhitelist: Set<String> = emptySet(),
    /**
     * The only protocols the open and every nested open may use (`protocol_whitelist`), such as
     * `file` or `http,tcp`; empty allows all for an open by address. A playlist that points at
     * another protocol is refused. An open from a byte source takes `data` alone when this is empty, so
     * the bytes reach no file or address by themselves (#239). A nested opener needs no wider list: its
     * addresses never go through FFmpeg's own protocols.
     */
    public val protocolWhitelist: Set<String> = emptySet(),
    /**
     * How long one network read or write may wait, in microseconds; null waits for ever. Each
     * protocol in FFmpeg takes it under its own name, so an open by address routes it by the
     * address's scheme (#241): `rw_timeout` for http, https, tcp and rtmp, the demuxer's `timeout`
     * for rtsp, udp's own `timeout`, and for rtp a `timeout` in the address's query, because the
     * rtp reader waits for its first packet through a protocol no option reaches. Any other
     * address, and [compile] itself, use `rw_timeout`. An open over a
     * [io.github.yuroyami.kiteffmpeg.MediaByteSource] reads no
     * network, so this bounds only the network reads of its nested opens; to stop a read of the
     * caller's own bytes, use [io.github.yuroyami.kiteffmpeg.MediaSource.interrupt].
     */
    public val ioTimeoutMicros: Long? = null,
    /** Raw option pairs for anything the typed set lacks. They come after the typed ones and win a tie. */
    public val options: Map<String, String> = emptyMap(),
    /**
     * The demuxer to use, by FFmpeg name, as the command line's `-f`: the open does not probe. This
     * is what opens headerless input, such as `s16le` or `rawvideo`, whose parameters then go in
     * [options] (`sample_rate`, `video_size` and the like). A name this build does not carry fails
     * with [FFmpegError.DemuxerNotFound]. Unlike [formatWhitelist], which only refuses a probed
     * format, this chooses one.
     */
    public val format: String? = null,
    /**
     * The keys of an encrypted MP4 or MOV, or of an HLS stream whose segments are encrypted MP4: one [EncryptionKey]
     * without an id for the whole input, or one for each id that the file names. The schemes `cenc`, `cens`, `cbc1` and
     * `cbcs` decrypt. A wrong key gives damaged pictures and sound and no error, because the file does not say what is right.
     */
    public val decryptionKeys: List<EncryptionKey> = emptyList(),
    /**
     * Reads the tags that are not UTF-8, of the file, its streams, chapters and programs, also when they change during
     * reading. Null puts U+FFFD where a byte does not fit. It has no option pair, so [compile] does not hold it.
     */
    public val tagDecoder: TagDecoder? = null,
    /**
     * The most pixels, width times height, that a picture of this input may have. A few bytes of a file can claim any size, and
     * the memory goes by the claim. The analysis of the open and every decoder of the source refuse a larger picture, the ones
     * of a subtitle too, with [FFmpegError.PictureTooLarge]. The `max_pixels` of a [DecoderOptions] wins for its own decoder.
     *
     * Null takes a limit for each kind: 16384 x 12288 for a codec of still pictures, such as JPEG or ProRes, and for a photo made
     * of tiles, 8192 x 4352 for H.264, which is the most that its standard allows, 16384 x 8704 for every other video codec, and
     * 8192 x 4320 for the images of one subtitle together.
     *
     * The limit is for one picture and not for the memory. A decoder of a film keeps up to 16 pictures and more at once. The open
     * decodes some pictures of each stream too, and its decoders take at most 1 GB together, or 256 bytes for each pixel of a
     * smaller limit, but no less than 256 MB. An app with little memory, such as one on a phone, sets less, such as
     * `3840 * 2160`. It has no option pair, so [compile] does not hold it.
     */
    public val maxPicturePixels: Int? = null,
) {
    init {
        require(maxPicturePixels == null || maxPicturePixels > 0) { "maxPicturePixels must be positive, got $maxPicturePixels" }
    }

    /** The constructor before [maxPicturePixels], kept so that compiled callers still link. */
    @Deprecated("Use the constructor with maxPicturePixels.", level = DeprecationLevel.HIDDEN)
    public constructor(
        probeSizeBytes: Long? = null,
        analyzeDurationMicros: Long? = null,
        fpsProbeFrames: Int? = null,
        flags: Set<DemuxFlag> = emptySet(),
        formatWhitelist: Set<String> = emptySet(),
        protocolWhitelist: Set<String> = emptySet(),
        ioTimeoutMicros: Long? = null,
        options: Map<String, String> = emptyMap(),
        format: String? = null,
        decryptionKeys: List<EncryptionKey> = emptyList(),
        tagDecoder: TagDecoder? = null,
    ) : this(probeSizeBytes, analyzeDurationMicros, fpsProbeFrames, flags, formatWhitelist, protocolWhitelist, ioTimeoutMicros, options, format, decryptionKeys, tagDecoder, null)

    /** The constructor before [tagDecoder], kept so that compiled callers still link. */
    @Deprecated("Use the constructor with tagDecoder.", level = DeprecationLevel.HIDDEN)
    public constructor(
        probeSizeBytes: Long? = null,
        analyzeDurationMicros: Long? = null,
        fpsProbeFrames: Int? = null,
        flags: Set<DemuxFlag> = emptySet(),
        formatWhitelist: Set<String> = emptySet(),
        protocolWhitelist: Set<String> = emptySet(),
        ioTimeoutMicros: Long? = null,
        options: Map<String, String> = emptyMap(),
        format: String? = null,
        decryptionKeys: List<EncryptionKey> = emptyList(),
    ) : this(probeSizeBytes, analyzeDurationMicros, fpsProbeFrames, flags, formatWhitelist, protocolWhitelist, ioTimeoutMicros, options, format, decryptionKeys, null, null)

    /** The constructor before [decryptionKeys], kept so that compiled callers still link. */
    @Deprecated("Use the constructor with decryptionKeys.", level = DeprecationLevel.HIDDEN)
    public constructor(
        probeSizeBytes: Long? = null,
        analyzeDurationMicros: Long? = null,
        fpsProbeFrames: Int? = null,
        flags: Set<DemuxFlag> = emptySet(),
        formatWhitelist: Set<String> = emptySet(),
        protocolWhitelist: Set<String> = emptySet(),
        ioTimeoutMicros: Long? = null,
        options: Map<String, String> = emptyMap(),
        format: String? = null,
    ) : this(probeSizeBytes, analyzeDurationMicros, fpsProbeFrames, flags, formatWhitelist, protocolWhitelist, ioTimeoutMicros, options, format, emptyList(), null, null)

    /**
     * The exact option pairs, in a stable order: typed knobs first, the raw pairs after. Here
     * [ioTimeoutMicros] is always `rw_timeout`; an open by address routes it by scheme instead.
     */
    public fun compile(): List<Pair<String, String>> = compileWithTimeout { timeout -> add("rw_timeout" to timeout) }

    /** The pairs for an open of bytes, with what no pair can hold. */
    internal fun openOptions(): Map<String, String> = withTheRest(compile().toMap())

    /**
     * The address and option pairs an open of [address] uses, with [ioTimeoutMicros] under the
     * name the address's protocol reads. A raw option or a `timeout` already in an rtp address
     * keeps its own value.
     */
    internal fun compileFor(address: String): Pair<String, List<Pair<String, String>>> {
        val timeout = ioTimeoutMicros?.toString() ?: return address to compile()
        val scheme = schemeOf(address)
        if (scheme == "rtp") {
            val query = address.substringAfter('?', "")
            val named = query.split('&').any { it.startsWith("timeout=") }
            val routed = if (named) address else address + (if ('?' in address) "&" else "?") + "timeout=$timeout"
            return routed to compileWithTimeout { }
        }
        val key = if (scheme == "rtsp" || scheme == "udp") "timeout" else "rw_timeout"
        return address to compileWithTimeout { add(key to timeout) }
    }

    /** The address and the pairs for an open of [address], with what no pair can hold. */
    internal fun openOptionsFor(address: String): Pair<String, Map<String, String>> {
        val (routed, pairs) = compileFor(address)
        return routed to withTheRest(pairs.toMap())
    }

    private fun withTheRest(pairs: Map<String, String>): Map<String, String> {
        if (tagDecoder == null && maxPicturePixels == null) return pairs
        // FFmpeg analyses the first file of a script while it opens the script, so the open itself takes the limit too.
        val limit = maxPicturePixels?.let { mapOf(MAX_PIXELS_KEY to it.toString()) }.orEmpty()
        return OpenOptions(pairs + limit, tagDecoder, maxPicturePixels)
    }

    private fun compileWithTimeout(
        timeout: MutableList<Pair<String, String>>.(String) -> Unit,
    ): List<Pair<String, String>> = buildList {
        probeSizeBytes?.let { add("probesize" to it.toString()) }
        analyzeDurationMicros?.let { add("analyzeduration" to it.toString()) }
        fpsProbeFrames?.let { add("fpsprobesize" to it.toString()) }
        if (flags.isNotEmpty()) add("fflags" to flags.sortedBy { it.ordinal }.joinToString("") { "+" + it.ff })
        if (formatWhitelist.isNotEmpty()) add("format_whitelist" to formatWhitelist.joinToString(","))
        if (protocolWhitelist.isNotEmpty()) add("protocol_whitelist" to protocolWhitelist.joinToString(","))
        ioTimeoutMicros?.let { timeout(it.toString()) }
        addAll(decryptionKeys.decryptionOptions(options[SEGMENT_OPTIONS]))
        options.forEach { (key, value) -> if (key != SEGMENT_OPTIONS || decryptionKeys.isEmpty()) add(key to value) }
        // Not an FFmpeg option: the C open takes this key out and passes the demuxer it names.
        format?.let { add(FORCED_FORMAT_KEY to it) }
    }

    /** Ready-made option sets. */
    public companion object {
        /** Starts a live stream sooner: no optional buffering and a short probe. */
        public val LowLatency: DemuxOptions = DemuxOptions(
            probeSizeBytes = 32_768,
            analyzeDurationMicros = 500_000,
            flags = setOf(DemuxFlag.NoBuffer),
        )
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DemuxOptions) return false
        return probeSizeBytes == other.probeSizeBytes &&
            analyzeDurationMicros == other.analyzeDurationMicros &&
            fpsProbeFrames == other.fpsProbeFrames &&
            flags == other.flags &&
            formatWhitelist == other.formatWhitelist &&
            protocolWhitelist == other.protocolWhitelist &&
            ioTimeoutMicros == other.ioTimeoutMicros &&
            options == other.options &&
            format == other.format &&
            decryptionKeys == other.decryptionKeys &&
            tagDecoder == other.tagDecoder &&
            maxPicturePixels == other.maxPicturePixels
    }

    override fun hashCode(): Int {
        var result = probeSizeBytes.hashCode()
        result = 31 * result + analyzeDurationMicros.hashCode()
        result = 31 * result + fpsProbeFrames.hashCode()
        result = 31 * result + flags.hashCode()
        result = 31 * result + formatWhitelist.hashCode()
        result = 31 * result + protocolWhitelist.hashCode()
        result = 31 * result + ioTimeoutMicros.hashCode()
        result = 31 * result + options.hashCode()
        result = 31 * result + format.hashCode()
        result = 31 * result + decryptionKeys.hashCode()
        result = 31 * result + tagDecoder.hashCode()
        result = 31 * result + maxPicturePixels.hashCode()
        return result
    }

    override fun toString(): String =
        "DemuxOptions(probeSizeBytes=$probeSizeBytes, analyzeDurationMicros=$analyzeDurationMicros, fpsProbeFrames=$fpsProbeFrames, flags=$flags, formatWhitelist=$formatWhitelist, protocolWhitelist=$protocolWhitelist, ioTimeoutMicros=$ioTimeoutMicros, options=$options, format=$format, decryptionKeys=$decryptionKeys, tagDecoder=$tagDecoder, maxPicturePixels=$maxPicturePixels)"

    /** Returns a copy of this value with the given properties replaced. */
    public fun copy(
        probeSizeBytes: Long? = this.probeSizeBytes,
        analyzeDurationMicros: Long? = this.analyzeDurationMicros,
        fpsProbeFrames: Int? = this.fpsProbeFrames,
        flags: Set<DemuxFlag> = this.flags,
        formatWhitelist: Set<String> = this.formatWhitelist,
        protocolWhitelist: Set<String> = this.protocolWhitelist,
        ioTimeoutMicros: Long? = this.ioTimeoutMicros,
        options: Map<String, String> = this.options,
        format: String? = this.format,
        decryptionKeys: List<EncryptionKey> = this.decryptionKeys,
        tagDecoder: TagDecoder? = this.tagDecoder,
        maxPicturePixels: Int? = this.maxPicturePixels,
    ): DemuxOptions = DemuxOptions(probeSizeBytes, analyzeDurationMicros, fpsProbeFrames, flags, formatWhitelist, protocolWhitelist, ioTimeoutMicros, options, format, decryptionKeys, tagDecoder, maxPicturePixels)

    /** The [copy] before [maxPicturePixels], kept so that compiled callers still link. */
    @Deprecated("Use the copy with maxPicturePixels.", level = DeprecationLevel.HIDDEN)
    public fun copy(
        probeSizeBytes: Long? = this.probeSizeBytes,
        analyzeDurationMicros: Long? = this.analyzeDurationMicros,
        fpsProbeFrames: Int? = this.fpsProbeFrames,
        flags: Set<DemuxFlag> = this.flags,
        formatWhitelist: Set<String> = this.formatWhitelist,
        protocolWhitelist: Set<String> = this.protocolWhitelist,
        ioTimeoutMicros: Long? = this.ioTimeoutMicros,
        options: Map<String, String> = this.options,
        format: String? = this.format,
        decryptionKeys: List<EncryptionKey> = this.decryptionKeys,
        tagDecoder: TagDecoder? = this.tagDecoder,
    ): DemuxOptions = DemuxOptions(probeSizeBytes, analyzeDurationMicros, fpsProbeFrames, flags, formatWhitelist, protocolWhitelist, ioTimeoutMicros, options, format, decryptionKeys, tagDecoder, maxPicturePixels)

    /** The [copy] before [tagDecoder], kept so that compiled callers still link. */
    @Deprecated("Use the copy with tagDecoder.", level = DeprecationLevel.HIDDEN)
    public fun copy(
        probeSizeBytes: Long? = this.probeSizeBytes,
        analyzeDurationMicros: Long? = this.analyzeDurationMicros,
        fpsProbeFrames: Int? = this.fpsProbeFrames,
        flags: Set<DemuxFlag> = this.flags,
        formatWhitelist: Set<String> = this.formatWhitelist,
        protocolWhitelist: Set<String> = this.protocolWhitelist,
        ioTimeoutMicros: Long? = this.ioTimeoutMicros,
        options: Map<String, String> = this.options,
        format: String? = this.format,
        decryptionKeys: List<EncryptionKey> = this.decryptionKeys,
    ): DemuxOptions = DemuxOptions(probeSizeBytes, analyzeDurationMicros, fpsProbeFrames, flags, formatWhitelist, protocolWhitelist, ioTimeoutMicros, options, format, decryptionKeys, tagDecoder, maxPicturePixels)

    /** The [copy] before [decryptionKeys], kept so that compiled callers still link. */
    @Deprecated("Use the copy with decryptionKeys.", level = DeprecationLevel.HIDDEN)
    public fun copy(
        probeSizeBytes: Long? = this.probeSizeBytes,
        analyzeDurationMicros: Long? = this.analyzeDurationMicros,
        fpsProbeFrames: Int? = this.fpsProbeFrames,
        flags: Set<DemuxFlag> = this.flags,
        formatWhitelist: Set<String> = this.formatWhitelist,
        protocolWhitelist: Set<String> = this.protocolWhitelist,
        ioTimeoutMicros: Long? = this.ioTimeoutMicros,
        options: Map<String, String> = this.options,
        format: String? = this.format,
    ): DemuxOptions = DemuxOptions(probeSizeBytes, analyzeDurationMicros, fpsProbeFrames, flags, formatWhitelist, protocolWhitelist, ioTimeoutMicros, options, format, decryptionKeys, tagDecoder, maxPicturePixels)
}

/** The lower-case scheme of [address], or `file` when it has none, as FFmpeg reads a protocol name. */
internal fun schemeOf(address: String): String {
    val end = address.indexOfFirst { !(it.isLetterOrDigit() || it == '+' || it == '-' || it == '.') }
    if (end < 2 || address[end] != ':') return "file"
    return address.substring(0, end).lowercase()
}

/** The key the C open takes the forced demuxer from. It must match `KC_FORCED_FORMAT_KEY`. */
internal const val FORCED_FORMAT_KEY: String = "kiteffmpeg_input_format"

/** The key the C open takes the most pixels of a picture from. It must match `KC_MAX_PIXELS_KEY`. */
internal const val MAX_PIXELS_KEY: String = "kiteffmpeg_max_pixels"

/** A demuxer behaviour flag, by FFmpeg's own `fflags` value name. */
public enum class DemuxFlag(internal val ff: String) {
    /** Drop the packets the demuxer marks as corrupt (`discardcorrupt`). */
    DiscardCorrupt("discardcorrupt"),

    /**
     * Make up the presentation timestamps a stream lacks (`genpts`). An AVI, MPG or VOB with B-frames
     * needs it to be copied through [io.github.yuroyami.kiteffmpeg.MediaSink.addCopyStream] into
     * Matroska, WebM, MPEG-TS or FLV. [io.github.yuroyami.kiteffmpeg.Remuxer] sets it by itself.
     */
    GeneratePts("genpts"),

    /** Ignore the container's index and read linearly (`ignidx`). */
    IgnoreIndex("ignidx"),

    /** Skip optional buffering, for low latency (`nobuffer`). */
    NoBuffer("nobuffer"),
}

/**
 * Refuses the two option keys that break MP3 seeking, whichever route they came by: `usetoc`, and
 * an `fflags` value that sets `fastseek`. A value that clears it, such as `+genpts-fastseek`,
 * asks for the state this guard wants and passes.
 */
internal fun refuseSeekBreakingOptions(options: Map<String, String>) {
    val refused = buildList {
        if ("usetoc" in options) add("usetoc")
        val flags = options["fflags"]
        if (flags != null && setsFastSeek(flags)) add("fflags=$flags")
    }
    if (refused.isEmpty()) return
    throw FFmpegException(
        FFmpegError.InvalidArgument(
            0,
            "Refused open option ${refused.joinToString(" and ")}: MP3 seeking is only correct with " +
                "the table of contents unused and fast seek unset, so these options would break " +
                "seeking in a way that looks like a player bug.",
        ),
    )
}

/**
 * Whether an FFmpeg flags value leaves `fastseek` set. FFmpeg reads `+name` as set, `-name` as
 * clear and a bare name as set, in order, so the last mention of `fastseek` decides.
 */
internal fun setsFastSeek(flags: String): Boolean {
    var set = false
    for (match in FLAG_TOKEN.findAll(flags)) {
        if (match.groupValues[2].trim() == "fastseek") set = match.groupValues[1] != "-"
    }
    return set
}

private val FLAG_TOKEN = Regex("([+-]?)([^+-]+)")
