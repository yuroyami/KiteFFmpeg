package io.github.yuroyami.kiteffmpeg

/** What one input of a remux is asked to give. */
internal class RemuxChoice(
    val source: MediaSource,
    /** How an error names the input. */
    val name: String,
    val wanted: List<StreamInfo>,
    /** True when the caller named the streams, so none of them may stay behind. */
    val isStrict: Boolean,
    /** What text subtitles are converted to, or null for a copy. */
    val subtitleCodec: CodecId? = null,
    /** What those subtitles are written in, or null for UTF-8. */
    val characterSet: String? = null,
    /** What to change in the packets of a stream, by its index (#552). */
    val filters: Map<Int, List<BitstreamFilter>> = emptyMap(),
) {
    internal companion object {
        /** The streams of [source] that [indices] name, or every one that a remux copies when it is null (#331). */
        fun of(
            source: MediaSource,
            name: String,
            indices: List<Int>?,
            subtitleCodec: CodecId? = null,
            characterSet: String? = null,
            // A MOV gives a track of timecodes to the first picture alone, whichever film it is of (#567).
            replacesTimecode: Boolean = false,
            filters: Map<Int, List<BitstreamFilter>> = emptyMap(),
        ): RemuxChoice {
            val wanted = if (indices == null) everyStream(source).filterNot { source.repeatsTimecode(it) && (replacesTimecode || it.outgrowsMov) } else namedStreams(source, indices, name)
            if (wanted.isEmpty()) throw FFmpegException(FFmpegError.StreamNotFound(0, "Nothing to remux from $name"))
            for ((index, asked) in filters) {
                val stream = wanted.firstOrNull { it.index == index }
                    ?: throw FFmpegException(FFmpegError.StreamNotFound(0, "The bitstream filters are for stream $index of $name, which is not copied"))
                // Set up here once, so that a filter that refuses its stream fails the call, and is not taken for a container that cannot hold it.
                source.withStream(stream) { PacketFilters.open(it, stream, asked) }?.close()
            }
            return RemuxChoice(source, name, wanted, isStrict = indices != null, subtitleCodec, characterSet, filters)
        }

        /** Every stream whose type is known, without the text track that repeats the chapters: the writer makes its own. */
        private fun everyStream(source: MediaSource): List<StreamInfo> = source.streams.filter { stream ->
            stream.type != MediaType.Unknown && !source.repeatsChapters(stream)
        }
    }
}

/** True for the text track in which this source repeats its chapters. */
internal fun MediaSource.repeatsChapters(stream: StreamInfo): Boolean =
    chapters.isNotEmpty() && withStream(stream) { it.isChapterText }

/** True for the data track that states the timecode of the pictures. Its one packet names the first picture of the whole file. */
internal fun MediaSource.repeatsTimecode(stream: StreamInfo): Boolean =
    stream.isTimecode && startTimecode != null

private val StreamInfo.isTimecode: Boolean get() = type == MediaType.Data && metadata.timecodeText != null

/** Whether a track of one packet, as one of timecodes is, lasts longer than FFmpeg can write into a MOV. */
private val StreamInfo.outgrowsMov: Boolean
    get() = durationMicros != null && durationMicros / 1_000_000 * timeBase.den / timeBase.num > LONGEST_MOV_SAMPLE

/** How many streams of pictures that move [indices] choose, or all that there are when it is null. */
internal fun MediaSource.countMovingPictures(indices: List<Int>?): Int =
    streams.count { it.type == MediaType.Video && !it.disposition.attachedPicture && (indices == null || it.index in indices) }

/** These and the [timecodes] that a sink left out after the choice of the streams, each stream once and in the order of the inputs. */
internal fun List<LeftOutStream>.withTimecodes(timecodes: Set<LeftOutStream>): List<LeftOutStream> =
    if (timecodes.isEmpty()) this
    else (filterNot { one -> timecodes.any { it.stream == one.stream && it.input == one.input } } + timecodes).sortedWith(compareBy({ it.input }, { it.stream.index }))

/** These and those streams of [copies], each with the number of its input, of which nothing came out because no keyframe was read. */
internal fun List<LeftOutStream>.withPicturesWithoutKeyframe(copies: List<Triple<StreamInfo, Int, CopyStream>>): List<LeftOutStream> {
    val empty = copies.filter { (_, _, copy) -> copy.lacksKeyframe }.map { (stream, input, _) ->
        LeftOutStream(stream, "No picture that was read is a keyframe, and nothing can show the others without one", input)
    }
    return if (empty.isEmpty()) this else (this + empty).sortedWith(compareBy({ it.input }, { it.stream.index }))
}

/** One stream of the output: [stream] of input number [input], which is [source]. */
internal class RemuxTrack(
    val input: Int,
    private val choice: RemuxChoice,
    val stream: StreamInfo,
) {
    val source: MediaSource get() = choice.source

    /** True when the caller named the stream. */
    val isStrict: Boolean get() = choice.isStrict

    /** What the stream is converted to, or null for a copy. */
    val convertTo: CodecId? =
        choice.subtitleCodec.takeIf { stream.type == MediaType.Subtitle && (it != stream.codec || choice.characterSet != null) }

    val characterSet: String? get() = choice.characterSet

    val filters: List<BitstreamFilter> get() = choice.filters[stream.index].orEmpty()

    val description: String get() = "stream ${stream.index} (${stream.type.name.lowercase()}, ${stream.codec.name}) of ${choice.name}"
}

/** The streams one remux copies, and those it leaves behind because the output cannot hold them. */
internal class RemuxStreams(val copied: List<RemuxTrack>, val leftOut: List<LeftOutStream>) {
    internal companion object {
        /** Chooses from [choices], one for each input, what [output] can hold. */
        fun of(choices: List<RemuxChoice>, output: OutputEnd): RemuxStreams {
            val wanted = choices.flatMapIndexed { number, choice -> choice.wanted.map { RemuxTrack(number, choice, it) } }
            wanted.firstOrNull { it.convertTo != null && it.filters.isNotEmpty() }?.let {
                throw FFmpegException(FFmpegError.InvalidArgument(0, "The ${it.description} is converted and not copied, so it takes no bitstream filters"))
            }
            val trial = HeaderTrial.of(output) ?: return RemuxStreams(wanted, emptyList())
            val refusal = trial.refusal(wanted) ?: return RemuxStreams(wanted, emptyList())
            return when {
                // The output's own header fails the same way, with its own message.
                !trial.blamesAStream(refusal, wanted) -> RemuxStreams(wanted, emptyList())
                wanted.all { it.isStrict } -> throw strictRefusal(wanted, trial, refusal)
                else -> fitting(wanted, trial)
            }
        }

        /**
         * Takes the streams that the caller named, then adds the others one by one and keeps each that
         * the header still takes. Sound goes first
         * and pictures next, because a container for music takes a cover picture only beside its
         * sound, and one with room for a single stream of a kind keeps the first of them.
         */
        private fun fitting(wanted: List<RemuxTrack>, trial: HeaderTrial): RemuxStreams {
            val copied = wanted.filter { it.isStrict }.toMutableList()
            if (copied.isNotEmpty()) trial.refusal(copied)?.takeIf { trial.blamesAStream(it, copied) }?.let { throw strictRefusal(copied, trial, it) }
            val leftOut = mutableListOf<Pair<RemuxTrack, String>>()
            var last: FFmpegException? = null
            for (track in wanted.filterNot { it.isStrict }.sortedBy { ORDER.indexOf(it.stream.type).let { at -> if (at < 0) ORDER.size else at } }) {
                val tried = (copied + track).sortedBy(wanted::indexOf)
                val refusal = trial.refusal(tried)
                if (refusal != null && trial.blamesAStream(refusal, tried)) {
                    last = refusal
                    leftOut += track to refusal.error.message
                } else {
                    copied += track
                }
            }
            // A cover belongs to a song, so a file of nothing but the cover holds nothing of it.
            val lostContent = leftOut.any { (track, _) -> track.stream.isContent }
            if (last != null && (copied.isEmpty() || (lostContent && copied.all { it.stream.disposition.attachedPicture }))) throw strictRefusal(wanted, trial, last)
            return RemuxStreams(
                copied.sortedBy(wanted::indexOf),
                leftOut.sortedBy { wanted.indexOf(it.first) }.map { (track, reason) -> LeftOutStream(track.stream, reason, track.input) },
            )
        }

        /** The failure of a remux that has to keep [wanted], which says which of them does not fit. */
        private fun strictRefusal(wanted: List<RemuxTrack>, trial: HeaderTrial, refusal: FFmpegException): FFmpegException {
            // One stream that fails alone is the culprit. Streams that only fail together share the refusal.
            val refused = wanted.filter { track -> trial.refusal(listOf(track))?.let { trial.blamesAStream(it, listOf(track)) } == true }.ifEmpty { wanted }
            val names = refused.joinToString(" and ") { it.description }
            val error = FFmpegError.MuxerNotFound(refusal.code, "The output cannot hold $names: ${refusal.error.message}")
            return FFmpegException(error, refusal.cause).also { it.attachLogged(refusal.logged) }
        }

        private val ORDER = listOf(MediaType.Audio, MediaType.Video, MediaType.Subtitle)
    }
}

/** True for sound and for pictures that move. */
private val StreamInfo.isContent: Boolean
    get() = type == MediaType.Audio || (type == MediaType.Video && !disposition.attachedPicture)

/** What a muxer answers for a codec that its container takes only when asked to, as MP4 does for TrueHD. */
private const val AVERROR_EXPERIMENTAL = -733130664

/** The streams of [source] that [indices] name, in that order. An index that is not there, or is there twice, is refused. */
internal fun namedStreams(source: MediaSource, indices: List<Int>, inputName: String): List<StreamInfo> {
    val streams = indices.map { wanted ->
        source.streams.firstOrNull { it.index == wanted }
            ?: throw FFmpegException(FFmpegError.StreamNotFound(0, "No stream with index $wanted in $inputName"))
    }
    // Validated BEFORE the sink exists: the demuxer refuses a duplicated index too, but only
    // after the output has a stream for every entry, so a caller who asked for the same
    // stream twice got a half built container and then the refusal.
    if (indices.distinct().size != indices.size) {
        throw FFmpegException(
            FFmpegError.InvalidArgument(
                0,
                "the same stream index was asked for more than once: " + indices.sorted().joinToString(),
            ),
        )
    }
    return streams
}

/**
 * Whether this failed header is about what the container holds. FFmpeg's setup calls a codec tag that
 * the container gives to another codec invalid data, and the Matroska muxer calls a subtitle codec
 * that it has no name for a function that is not implemented. A character set that this build cannot
 * convert is unsupported too, but the caller asked for it, so no container is to blame.
 */
private val FFmpegException.isAboutAStream: Boolean
    get() = error is FFmpegError.MuxerNotFound || error is FFmpegError.InvalidData ||
        code == AVERROR_EXPERIMENTAL || (error is FFmpegError.Unsupported && code != FFmpegError.KC_CHARSET_NO_ICONV)

/**
 * Asks an output's own muxer which streams it takes, by a header that goes nowhere. FFmpeg's answer
 * for a codec alone is not enough: it is missing for some muxers, and knows nothing of how many
 * streams fit or of what is inside them.
 *
 * The trial can always seek. A real sink that cannot is no reason to leave a stream out, and the header of the output says it itself.
 */
private class HeaderTrial(
    private val options: Map<String, String>,
    /** Why a stream stays behind whatever a header says, or null. */
    private val refusalOf: (StreamInfo, CodecId) -> String? = { _, _ -> null },
    /** Whether every stream has a container of its own, as each one that RTSP sends has. */
    private val isOneEach: Boolean = false,
    /** The container of a codec. The segments of one DASH stream can be of two kinds. */
    private val formatOf: (CodecId) -> String,
) {
    /**
     * Whether [refusal], which the header with [tracks] failed with, is about what the container holds.
     * FFmpeg says "invalid argument" for a codec that a muxer does not take and for an option with a
     * bad value alike. The options are to blame only when the same tracks pass without them (#590).
     */
    fun blamesAStream(refusal: FFmpegException, tracks: List<RemuxTrack>): Boolean =
        refusal.isAboutAStream || (refusal.error is FFmpegError.InvalidArgument && refusal.code != FFmpegError.KC_CHARSET_UNKNOWN && (options.isEmpty() || refusal(tracks, emptyMap()) != null))

    /** What the header with [tracks] fails with, or null when it is written. */
    fun refusal(tracks: List<RemuxTrack>): FFmpegException? = refusal(tracks, options)

    private fun refusal(tracks: List<RemuxTrack>, options: Map<String, String>): FFmpegException? {
        for (track in tracks) refusalOf(track.stream, track.codec)?.let { return FFmpegException(FFmpegError.MuxerNotFound(0, it)) }
        if (isOneEach) return tracks.firstNotNullOfOrNull { refusal(formatOf(it.codec), listOf(it), options + PACKET_SIZE) }
        return tracks.groupBy { formatOf(it.codec) }.firstNotNullOfOrNull { (format, group) -> refusal(format, group, options) }
    }

    private val RemuxTrack.codec: CodecId get() = convertTo ?: stream.codec

    private fun refusal(format: String, tracks: List<RemuxTrack>, options: Map<String, String>): FFmpegException? {
        val sink = MediaSink.open(Nowhere(seekable = true), format, options)
        val conversions = ArrayList<SubtitleConversion>()
        return try {
            for (track in tracks) {
                if (track.convertTo == null) {
                    sink.addCopyStream(track.source, track.stream, bitstreamFilters = track.filters)
                } else {
                    conversions += conversionOf(sink, track, track.convertTo)
                }
            }
            sink.ensureHeaderWritten()
            null
        } catch (failure: FFmpegException) {
            failure
        } finally {
            conversions.forEach(SubtitleConversion::close)
            sink.discard()
        }
    }

    /** A conversion that cannot be made is about the stream, as a header that refuses it is. */
    private fun conversionOf(sink: MediaSink, track: RemuxTrack, codec: CodecId): SubtitleConversion = try {
        sink.addSubtitleConversion(track.source, track.stream, codec, track.characterSet)
    } catch (failure: FFmpegException) {
        // A character set that no stream could have is about the call.
        if (failure.code == FFmpegError.KC_CHARSET_UNKNOWN || failure.code == FFmpegError.KC_CHARSET_NO_ICONV) throw failure
        val error = FFmpegError.MuxerNotFound(failure.code, "The ${track.stream.codec.name} subtitles do not convert to ${codec.name}: ${failure.error.message}")
        throw FFmpegException(error, failure.cause).also { it.attachLogged(failure.logged) }
    }

    companion object {
        /** RTP sends packets, and does not start without a size for them. This is the one of FFmpeg's RTSP over TCP. */
        private val PACKET_SIZE = mapOf("packetsize" to "1448")

        /** A trial for [output], or null when its muxer opens files of its own, which a trial would leave behind. */
        fun of(output: OutputEnd): HeaderTrial? {
            output.stream?.let { stream ->
                return HeaderTrial(emptyMap(), { track, codec -> stream.refusalOf(track.type, codec, track.disposition.attachedPicture) }) { stream.segmentMuxer }
            }
            // The server is asked by the output alone. FFmpeg sends it each stream with the muxer of RTP, which refuses what RTP cannot carry.
            if (output.format?.lowercase() == RTSP || output.format == null && isRtsp(output.path.orEmpty())) {
                val pictures = { track: StreamInfo, _: CodecId -> if (track.disposition.attachedPicture) "a live stream has no place for a cover picture" else null }
                return HeaderTrial(output.options.filterKeys { it == "strict" }, pictures, isOneEach = true) { "rtp" }
            }
            val muxer = try {
                allocateMuxer(output.path.orEmpty(), output.format)
            } catch (_: FFmpegException) {
                // No such muxer. The open of the output says so, with the name that was asked for.
                return null
            }
            try {
                val name = muxer.name
                // A stream of segments opens its files itself, so the container of the segments is asked.
                if (isPlainStream(name, output.options)) {
                    return HeaderTrial(
                        output.options.filterKeys { it == "strict" },
                        { track, codec -> if (hasOwnPlaylist(name, codec)) null else placeRefusalOf(track.type, track.disposition.attachedPicture) },
                    ) { codec -> segmentMuxerOf(name, codec, output.options) }
                }
                if (muxer.opensItsFiles) return null
                // The muxer takes its Blu-ray form from the name of the file, which a trial does not have.
                val blurayForm = if (name == "mpegts" && output.path.orEmpty().endsWith(".m2ts", ignoreCase = true)) {
                    mapOf("mpegts_m2ts_mode" to "1")
                } else {
                    emptyMap()
                }
                val losesCover = (name == "mp4" || name == "ipod") && coverFormOf(name, output.options) == null
                val refusalOf = { track: StreamInfo, _: CodecId ->
                    when {
                        // The one packet of such a track lasts as long as the film it is from, and AVI would state that length.
                        name == "avi" && track.isTimecode -> "an AVI has no place for a track of timecodes"
                        // FFmpeg takes the cover and writes nothing of it.
                        losesCover && track.disposition.attachedPicture && !track.disposition.timedThumbnails ->
                            "an MP4 whose index goes out before the media has no place for a cover picture"
                        else -> null
                    }
                }
                return HeaderTrial(blurayForm + withoutSecondPass(output.options), refusalOf) { name }
            } finally {
                muxer.free()
            }
        }
    }
}

/** A sink that keeps nothing. */
internal class Nowhere(override val seekable: Boolean) : MediaByteSink {
    override fun write(bytes: ByteArray, offset: Int, length: Int): Unit = Unit
    override fun seek(position: Long): Unit = Unit
    override fun close(): Unit = Unit
}
