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
        format: String?,
        outputOptions: Map<String, String>,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((RemuxProgress) -> Unit)?,
    ): Unit = remuxEnds(inputAt(input, emptyMap()), outputAt(output, format, outputOptions), streamIndices, startMicros, endMicros, metadata, onStreamLeftOut, dispatcher, onProgress)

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
    ): Unit = remux(input, output, streamIndices, startMicros, endMicros, metadata, null, null, emptyMap(), dispatcher, onProgress.asReports())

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
        format: String?,
        outputOptions: Map<String, String>,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((RemuxProgress) -> Unit)?,
    ): Unit = remuxEnds(inputAt(input, inputOptions), outputAt(output, format, outputOptions), streamIndices, startMicros, endMicros, metadata, onStreamLeftOut, dispatcher, onProgress)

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
    ): Unit = remux(input, inputOptions, output, streamIndices, startMicros, endMicros, metadata, null, null, emptyMap(), dispatcher, onProgress.asReports())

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
        onProgress: ((RemuxProgress) -> Unit)?,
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
    ): Unit = remux(input, output, format, outputOptions, streamIndices, startMicros, endMicros, metadata, null, dispatcher, onProgress.asReports())

    /** What a caller compiled before [RemuxProgress] existed gets: the packet count alone. */
    private fun ((Long) -> Unit)?.asReports(): ((RemuxProgress) -> Unit)? = this?.let { count -> { count(it.packetsWritten) } }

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
        onProgress: ((RemuxProgress) -> Unit)?,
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
        onProgress: ((RemuxProgress) -> Unit)?,
    ) {
        // The FFmpeg identity gate. First statement of the entry point.
        requireCompatibleFFmpeg()
        require(startMicros >= 0 && endMicros > startMicros) { "Invalid trim window [$startMicros, $endMicros]" }
        if (input.path != null && output.path != null) refuseSameFile(input.path, output.path)
        var leftOut = emptyList<LeftOutStream>()
        runTranscode(dispatcher ?: Dispatchers.IO, onProgress, input.interrupt) { publish ->
            leftOut = remuxHere(input, output, streamIndices, startMicros, endMicros, metadata, publish)
        }
        if (onStreamLeftOut != null) leftOut.forEach(onStreamLeftOut)
    }

    /** The whole remux, on the calling thread, handing its progress reports to [publish]. Answers the streams it left out. */
    private suspend fun remuxHere(
        input: InputEnd,
        output: OutputEnd,
        streamIndices: List<Int>?,
        startMicros: Long,
        endMicros: Long,
        metadata: Map<String, String>,
        publish: ((RemuxProgress) -> Unit)?,
    ): List<LeftOutStream> {
        input.open().use { source ->
            val streams = RemuxStreams.of(source, streamIndices, output, input.name)
            val selected = streams.copied
            // Each stream stops at its own end, and a cover picture or a sparse subtitle stream is
            // not waited for (#233).
            val cut = CutEnd(CutEnd.waitingFor(selected), endMicros)

            val landed = startMicros <= 0 || source.seekOrRewindMicros(startMicros)

            output.open(input.interrupt).useForRun { sink ->
                if (metadata.isNotEmpty()) sink.setMetadata(metadata)
                // Placed when the header is written, against the origin the copied media takes.
                sink.setSourceChapters(SourceChapters.of(source, startMicros, endMicros))
                val copies = selected.associate { it.index to sink.addCopyStream(source, it) }
                if (startMicros > 0) copies.values.forEach(CopyStream::startsAtCut)
                var written = 0L
                val times = CopyTimes(source)
                val write = { packet: PacketHandle, info: StreamInfo, time: CopyTime ->
                    // Gate the end bound on the decode time (monotonic in demux order); the time a
                    // picture shows reorders around B-frames and would stop the demux a GOP early.
                    val micros = time.decodes
                    if (micros != CopyTime.UNKNOWN && micros >= endMicros) {
                        if (cut.passed(info.index, micros)) throw StopDemux()
                    } else if (copies.getValue(info.index).writeCopyPacket(packet)) {
                        written += 1
                        if (publish != null && written % 100 == 0L) publish(RemuxProgress(written, 0L, null))
                    }
                }
                CopyFromFirstByte(selected.firstOrNull { it.type == MediaType.Video && !it.disposition.attachedPicture }?.index, startMicros, write).use { fromFirstByte ->
                    source.demux(
                        decode = emptyList(),
                        copy = selected,
                        onFrame = { it.close() },  // unreachable: nothing decodes
                        onPacket = { packet, info ->
                            val time = times.of(packet, info)
                            if (landed) write(packet, info, time) else fromFirstByte.accept(packet, info, time)
                        },
                    )
                    fromFirstByte.flush()
                }
                // The packets a short source still holds go out here.
                sink.finishCopies()
                publish?.invoke(RemuxProgress(written, 0L, null))
            }
            return streams.leftOut
        }
    }
}
