package io.github.yuroyami.kiteffmpeg

/** The streams one remux copies, and those it leaves behind because the output cannot hold them. */
internal class RemuxStreams(val copied: List<StreamInfo>, val leftOut: List<LeftOutStream>) {
    internal companion object {
        /** The streams that [indices] name, or every stream that [output] can hold when it is null (#331). */
        fun of(source: MediaSource, indices: List<Int>?, output: OutputEnd, inputName: String): RemuxStreams {
            val wanted = if (indices == null) everyStream(source) else namedStreams(source, indices, inputName)
            if (wanted.isEmpty()) throw FFmpegException(FFmpegError.StreamNotFound(0, "Nothing to remux from $inputName"))
            val trial = HeaderTrial.of(source, output) ?: return RemuxStreams(wanted, emptyList())
            val refusal = trial.refusal(wanted) ?: return RemuxStreams(wanted, emptyList())
            return when {
                // The output's own header fails the same way, with its own message.
                !refusal.isAboutAStream -> RemuxStreams(wanted, emptyList())
                indices == null -> fitting(wanted, trial)
                else -> throw strictRefusal(wanted, trial, refusal)
            }
        }

        /** Every stream whose type is known, without the text track that repeats the chapters: the writer makes its own. */
        private fun everyStream(source: MediaSource): List<StreamInfo> = source.streams.filter { stream ->
            stream.type != MediaType.Unknown &&
                !(source.chapters.isNotEmpty() && source.withStream(stream) { it.isChapterText })
        }

        /**
         * Adds the streams one by one and keeps each that the header still takes. Sound goes first
         * and pictures next, because a container for music takes a cover picture only beside its
         * sound, and one with room for a single stream of a kind keeps the first of them.
         */
        private fun fitting(wanted: List<StreamInfo>, trial: HeaderTrial): RemuxStreams {
            val copied = mutableListOf<StreamInfo>()
            val leftOut = mutableListOf<LeftOutStream>()
            var last: FFmpegException? = null
            for (stream in wanted.sortedBy { ORDER.indexOf(it.type).let { at -> if (at < 0) ORDER.size else at } }) {
                val refusal = trial.refusal((copied + stream).sortedBy { it.index })
                if (refusal != null && refusal.isAboutAStream) {
                    last = refusal
                    leftOut += LeftOutStream(stream, refusal.error.message)
                } else {
                    copied += stream
                }
            }
            if (copied.isEmpty()) throw last!!
            return RemuxStreams(copied.sortedBy { it.index }, leftOut.sortedBy { it.stream.index })
        }

        /** The failure of a remux that names its streams, which says which of them does not fit. */
        private fun strictRefusal(wanted: List<StreamInfo>, trial: HeaderTrial, refusal: FFmpegException): FFmpegException {
            // One stream that fails alone is the culprit. Streams that only fail together share the refusal.
            val refused = wanted.filter { stream -> trial.refusal(listOf(stream))?.isAboutAStream == true }.ifEmpty { wanted }
            val names = refused.joinToString(" and ") { "stream ${it.index} (${it.type.name.lowercase()}, ${it.codec.name})" }
            val error = FFmpegError.MuxerNotFound(refusal.code, "The output cannot hold $names of the input: ${refusal.error.message}")
            return FFmpegException(error, refusal.cause).also { it.attachLogged(refusal.logged) }
        }

        private val ORDER = listOf(MediaType.Audio, MediaType.Video, MediaType.Subtitle)
    }
}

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
 * the container gives to another codec invalid data.
 */
private val FFmpegException.isAboutAStream: Boolean
    get() = error is FFmpegError.MuxerNotFound || error is FFmpegError.InvalidData

/**
 * Asks an output's own muxer which streams it takes, by a header that goes nowhere. FFmpeg's answer
 * for a codec alone is not enough: it is missing for some muxers, and knows nothing of how many
 * streams fit or of what is inside them.
 */
private class HeaderTrial(
    private val source: MediaSource,
    private val format: String,
    private val options: Map<String, String>,
    private val seekable: Boolean,
) {
    /** What the header with [streams] fails with, or null when it is written. */
    fun refusal(streams: List<StreamInfo>): FFmpegException? {
        val sink = MediaSink.open(Nowhere(seekable), format, options)
        return try {
            streams.forEach { sink.addCopyStream(source, it) }
            sink.ensureHeaderWritten()
            null
        } catch (failure: FFmpegException) {
            failure
        } finally {
            sink.discard()
        }
    }

    companion object {
        /** A trial for [output], or null when its muxer opens files of its own, which a trial would leave behind. */
        fun of(source: MediaSource, output: OutputEnd): HeaderTrial? {
            val muxer = try {
                allocateMuxer(output.path.orEmpty(), output.format)
            } catch (_: FFmpegException) {
                // No such muxer. The open of the output says so, with the name that was asked for.
                return null
            }
            try {
                if (muxer.opensItsFiles) return null
                return HeaderTrial(source, muxer.name, withoutSecondPass(output.options), output.sink?.seekable ?: true)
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
