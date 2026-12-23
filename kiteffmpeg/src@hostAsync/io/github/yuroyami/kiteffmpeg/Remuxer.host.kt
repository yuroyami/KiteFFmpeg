package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlin.coroutines.cancellation.CancellationException

public actual object Remuxer {

    @Throws(FFmpegException::class, CancellationException::class)
    public actual suspend fun remux(
        input: String,
        output: String,
        streamIndices: List<Int>?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        onStreamLeftOut: ((LeftOutStream) -> Unit)?,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((packetsWritten: Long) -> Unit)?,
    ): Unit = remuxEnds(inputAt(input, emptyMap()), outputAt(output), streamIndices, startMicros, endMicros, metadata, onStreamLeftOut, dispatcher, onProgress)

    @Deprecated("Kept for callers compiled before onStreamLeftOut existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, CancellationException::class)
    public actual suspend fun remux(
        input: String,
        output: String,
        streamIndices: List<Int>?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((packetsWritten: Long) -> Unit)?,
    ): Unit = remux(input, output, streamIndices, startMicros, endMicros, metadata, null, dispatcher, onProgress)

    @Throws(FFmpegException::class, CancellationException::class)
    public actual suspend fun remux(
        input: String,
        inputOptions: Map<String, String>,
        output: String,
        streamIndices: List<Int>?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        onStreamLeftOut: ((LeftOutStream) -> Unit)?,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((packetsWritten: Long) -> Unit)?,
    ): Unit = remuxEnds(inputAt(input, inputOptions), outputAt(output), streamIndices, startMicros, endMicros, metadata, onStreamLeftOut, dispatcher, onProgress)

    @Deprecated("Kept for callers compiled before onStreamLeftOut existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, CancellationException::class)
    public actual suspend fun remux(
        input: String,
        inputOptions: Map<String, String>,
        output: String,
        streamIndices: List<Int>?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((packetsWritten: Long) -> Unit)?,
    ): Unit = remux(input, inputOptions, output, streamIndices, startMicros, endMicros, metadata, null, dispatcher, onProgress)

    @Throws(FFmpegException::class, CancellationException::class)
    public actual suspend fun remux(
        input: () -> MediaByteSource,
        output: MediaByteSink,
        format: String,
        outputOptions: Map<String, String>,
        streamIndices: List<Int>?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        onStreamLeftOut: ((LeftOutStream) -> Unit)?,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((packetsWritten: Long) -> Unit)?,
    ): Unit = remuxEnds(inputFrom(input), outputInto(output, format, outputOptions), streamIndices, startMicros, endMicros, metadata, onStreamLeftOut, dispatcher, onProgress)

    @Deprecated("Kept for callers compiled before onStreamLeftOut existed.", level = DeprecationLevel.HIDDEN)
    @Throws(FFmpegException::class, CancellationException::class)
    public actual suspend fun remux(
        input: () -> MediaByteSource,
        output: MediaByteSink,
        format: String,
        outputOptions: Map<String, String>,
        streamIndices: List<Int>?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((packetsWritten: Long) -> Unit)?,
    ): Unit = remux(input, output, format, outputOptions, streamIndices, startMicros, endMicros, metadata, null, dispatcher, onProgress)

    /** The three overloads, once they have said where the input and the output are. */
    private suspend fun remuxEnds(
        input: InputEnd,
        output: OutputEnd,
        streamIndices: List<Int>?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        onStreamLeftOut: ((LeftOutStream) -> Unit)?,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((packetsWritten: Long) -> Unit)?,
    ): Unit = output.owning {
        remuxEndsOwned(
            input,
            output,
            streamIndices,
            startMicros,
            endMicros,
            metadata,
            onStreamLeftOut,
            dispatcher,
            onProgress,
        )
    }

    /** [remuxEnds], with the output owned by [OutputEnd.owning] (#85). */
    private suspend fun remuxEndsOwned(
        input: InputEnd,
        output: OutputEnd,
        streamIndices: List<Int>?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        onStreamLeftOut: ((LeftOutStream) -> Unit)?,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((packetsWritten: Long) -> Unit)?,
    ) {
        // The FFmpeg identity gate. First statement of the entry point.
        requireCompatibleFFmpeg()
        require(startMicros >= 0 && endMicros > startMicros) { "Invalid trim window [$startMicros, $endMicros]" }
        if (input.path != null && output.path != null) refuseSameFile(input.path, output.path)
        runTranscode(dispatcher ?: Dispatchers.IO, onProgress, input.interrupt) { publish ->
            remuxHere(input, output, streamIndices, startMicros, endMicros, metadata, publish)
        }
    }

    /** The whole remux, on the calling thread, handing its packet counts to [publish]. */
    private suspend fun remuxHere(
        input: InputEnd,
        output: OutputEnd,
        streamIndices: List<Int>?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        publish: ((packetsWritten: Long) -> Unit)?,
    ) {
        input.open().use { source ->
            val selected = if (streamIndices == null) {
                source.streams.filter { it.type != MediaType.Unknown }
            } else {
                streamIndices.map { wanted ->
                    source.streams.firstOrNull { it.index == wanted }
                        ?: throw FFmpegException(FFmpegError.Internal("No stream with index $wanted in ${input.name}"))
                }
            }
            if (selected.isEmpty()) {
                throw FFmpegException(FFmpegError.Internal("Nothing to remux from ${input.name}"))
            }
            // Validated BEFORE the sink exists: the demuxer refuses a duplicated index too, but only
            // after the output has a stream for every entry, so a caller who asked for the same
            // stream twice got a half built container and then the refusal.
            if (selected.distinctBy { it.index }.size != selected.size) {
                throw FFmpegException(
                    FFmpegError.InvalidArgument(
                        0,
                        "the same stream index was asked for more than once: " +
                            selected.map { it.index }.sorted().joinToString(),
                    ),
                )
            }
            // Each stream stops at its own end, and a cover picture or a sparse subtitle stream is
            // not waited for (#233).
            val cut = CutEnd(CutEnd.waitingFor(selected), endMicros)

            if (startMicros > 0) source.seekMicros(startMicros)

            output.open().useForRun { sink ->
                if (metadata.isNotEmpty()) sink.setMetadata(metadata)
                // Placed when the header is written, against the origin the copied media takes.
                sink.setSourceChapters(SourceChapters.of(source, startMicros, endMicros))
                val copies = selected.associate { it.index to sink.addCopyStream(source, it) }
                // At a cut, the pictures no decoder can show from the keyframe it starts on.
                val leading = if (startMicros > 0) LeadingPictures() else null
                var written = 0L
                source.demux(
                    decode = emptyList(),
                    copy = selected,
                    onFrame = { it.close() },  // unreachable: nothing decodes
                    onPacket = { packet, info ->
                        // Gate the end bound on dts (monotonic in demux order); pts reorders
                        // around B-frames and would stop the demux a GOP early.
                        val dts = packet.dts
                        val ts = if (dts != FrameInfo.NOPTS) dts else packet.pts
                        // Media-relative: [endMicros] means "n microseconds into the content", but
                        // packet timestamps include the container's start offset (~1.4s on MPEG-TS),
                        // so comparing the raw value would cut the clip in the wrong place.
                        val micros = if (ts != FrameInfo.NOPTS) {
                            source.toRelativeMicros(ts, info.timeBase)
                        } else Long.MIN_VALUE
                        if (micros != Long.MIN_VALUE && micros > endMicros) {
                            if (cut.passed(info.index, micros)) throw StopDemux()
                        } else if (leading?.isLeading(info, packet.pts) != true) {
                            copies.getValue(info.index).writeCopyPacket(packet)
                            written += 1
                            if (publish != null && written % 100 == 0L) publish(written)
                        }
                    },
                )
                // Writes the header, and the packets a short source still holds for the output's
                // origin. A source with none still gets a valid, empty container rather than no
                // file at all.
                sink.ensureHeaderWritten()
                publish?.invoke(written)
            }
        }
    }
}
