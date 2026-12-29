@file:Suppress("DEPRECATION") // The older overloads call each other.

package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CoroutineDispatcher
import kotlin.coroutines.cancellation.CancellationException

public actual object Remuxer {

    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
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
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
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

    @Deprecated("The overload with MediaInput, MediaOutput and RemuxOptions has every setting.")
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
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
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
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

    @Deprecated("The overload with MediaInput, MediaOutput and RemuxOptions has every setting.")
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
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
    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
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

    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public actual suspend fun remux(
        input: MediaInput,
        output: MediaOutput,
        options: RemuxOptions,
        onStreamLeftOut: ((LeftOutStream) -> Unit)?,
        onProgress: ((RemuxProgress) -> Unit)?,
    ): Unit = remux(RemuxInput(input), output, options, onStreamLeftOut, onProgress)

    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public actual suspend fun remux(
        input: RemuxInput,
        output: MediaOutput,
        options: RemuxOptions,
        onStreamLeftOut: ((LeftOutStream) -> Unit)?,
        onProgress: ((RemuxProgress) -> Unit)?,
    ): Unit = when {
        // A conversion, a filter and a place are work of the call with several inputs. The rest copies one input as the path overload does.
        input.subtitleCodec != null || input.subtitleCharacterSet != null || input.bitstreamFilters.isNotEmpty() || input.atMicros != 0L ->
            remux(listOf(input), output, options, onStreamLeftOut, onProgress)
        else -> remuxEnds(
            input.input.end(OpenInterrupt()), output.end(), input.streamIndices, input.startMicros, input.endMicros,
            options.metadata, onStreamLeftOut, options.dispatcher, onProgress,
        )
    }

    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public actual suspend fun remux(
        inputs: List<RemuxInput>,
        output: MediaOutput,
        options: RemuxOptions,
        onStreamLeftOut: ((LeftOutStream) -> Unit)?,
        onProgress: ((RemuxProgress) -> Unit)?,
    ): Unit = runSeveral(inputs, output, onStreamLeftOut, options.dispatcher, onProgress) { ends, sources, end, interrupt, publish ->
        remuxInputs(inputs, ends, sources, end, interrupt, options.metadata, publish)
    }

    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public actual suspend fun cut(
        input: RemuxInput,
        output: MediaOutput,
        options: CutOptions,
        onStreamLeftOut: ((LeftOutStream) -> Unit)?,
        onProgress: ((RemuxProgress) -> Unit)?,
    ): CutResult {
        val end = output.end()
        return end.owning {
            // The FFmpeg identity gate. First statement of the entry point.
            requireCompatibleFFmpeg()
            requireTrimWindow(input.startMicros, input.endMicros)
            require(input.atMicros == 0L) { "The output of a cut starts where its media does, so atMicros has to be 0" }
            require(input.subtitleCodec == null && input.subtitleCharacterSet == null) { "A cut copies its subtitles, so subtitleCodec has to be null" }
            require(input.bitstreamFilters.isEmpty()) { "A cut takes no bitstreamFilters. Put them on a remux of its output" }
            require(options.bitrateBps == null || options.bitrateBps > 0) { "bitrateBps has to be positive, got ${options.bitrateBps}" }
            val interrupt = OpenInterrupt()
            val from = input.input.end(interrupt)
            if (from.path != null && end.path != null) refuseSameFile(from.path, end.path)
            var leftOut = emptyList<LeftOutStream>()
            var result = CutResult(0L, 0L)
            runTranscode(options.dispatcher ?: blockingDispatcher, onProgress, interrupt) { publish ->
                from.open().use { source ->
                    val cut = ExactCut(source, from, input, end, options, publish)
                    result = cut.run()
                    leftOut = cut.leftOut
                }
            }
            if (onStreamLeftOut != null) leftOut.forEach(onStreamLeftOut)
            result
        }
    }

    @Throws(FFmpegException::class, IllegalArgumentException::class, CancellationException::class)
    public actual suspend fun join(
        inputs: List<RemuxInput>,
        output: MediaOutput,
        options: RemuxOptions,
        onStreamLeftOut: ((LeftOutStream) -> Unit)?,
        onProgress: ((RemuxProgress) -> Unit)?,
    ): Unit = runSeveral(
        inputs, output, onStreamLeftOut, options.dispatcher, onProgress,
        check = {
            require(inputs.all { it.atMicros == 0L }) { "A join places its clips itself, so atMicros has to be 0" }
            require(inputs.all { it.subtitleCodec == null }) { "A join copies its subtitles, so subtitleCodec has to be null" }
            require(inputs.all { it.bitstreamFilters.isEmpty() }) { "A join takes no bitstreamFilters. Put them on a remux of the joined file" }
        },
    ) { ends, sources, end, interrupt, publish ->
        // Before the choice of the streams, which compares what each of them is. A clip is read from its own start later.
        sources.forEach { it.learnLateSound(it.streams) }
        if (inputs[0].startMicros > 0) sources[0].seekToCut(inputs[0].startMicros, ends[0].name, sources[0].streams)
        val streams = JoinedStreams.of(sources, ends.map { it.name }, inputs, end)
        for (number in 1 until sources.size) sources[number].requireContentAt(inputs[number].startMicros, "input $number", streams.clips[number])
        joinClips(inputs, sources, streams, end, interrupt, options.metadata, publish)
    }

    /** One run of [copy] over all [inputs], which are open at the same time. [copy] answers the streams it left out. */
    private suspend fun runSeveral(
        inputs: List<RemuxInput>,
        output: MediaOutput,
        onStreamLeftOut: ((LeftOutStream) -> Unit)?,
        dispatcher: CoroutineDispatcher?,
        onProgress: ((RemuxProgress) -> Unit)?,
        check: () -> Unit = {},
        copy: suspend (List<InputEnd>, List<MediaSource>, OutputEnd, OpenInterrupt, ((RemuxProgress) -> Unit)?) -> List<LeftOutStream>,
    ) {
        val end = output.end()
        end.owning {
            // The FFmpeg identity gate. First statement of the entry point.
            requireCompatibleFFmpeg()
            require(inputs.isNotEmpty()) { "There is no input" }
            for (input in inputs) {
                requireTrimWindow(input.startMicros, input.endMicros)
                require(input.subtitleCharacterSet == null || input.subtitleCodec != null) {
                    "subtitleCharacterSet is for subtitles that are converted, so it requires subtitleCodec"
                }
            }
            check()
            // One request ends every open and every read of the run.
            val interrupt = OpenInterrupt()
            val ends = inputs.map { it.input.end(interrupt) }
            if (end.path != null) ends.forEach { input -> input.path?.let { refuseSameFile(it, end.path) } }
            var leftOut = emptyList<LeftOutStream>()
            runTranscode(dispatcher ?: blockingDispatcher, onProgress, interrupt) { publish ->
                withSources(ends) { sources -> leftOut = copy(ends, sources, end, interrupt, publish) }
            }
            if (onStreamLeftOut != null) leftOut.forEach(onStreamLeftOut)
        }
    }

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
        requireTrimWindow(startMicros, endMicros)
        if (input.path != null && output.path != null) refuseSameFile(input.path, output.path)
        var leftOut = emptyList<LeftOutStream>()
        runTranscode(dispatcher ?: blockingDispatcher, onProgress, input.interrupt) { publish ->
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
            val choice = RemuxChoice.of(source, input.name, streamIndices, replacesTimecode = source.countMovingPictures(streamIndices) > 1 || startMicros > 0 || metadata.timecodeText != null)
            // Before the choice of the streams, which asks what each of them is.
            suspend fun land() = source.seekToCut(startMicros, input.name, choice.wanted, aimMicros = (choice.wanted.soundStartsAt(startMicros, isAlone = true) ?: startMicros).coerceAtLeast(0L))
            val landing = if (startMicros <= 0) Landing() else land()
            if (startMicros <= 0 || !source.isSeekable) source.learnLateSound(choice.wanted)
            val streams = RemuxStreams.of(listOf(choice), output)
            val selected = streams.copied.map { it.stream }

            return output.open(input.interrupt).useForRun { sink ->
                sink.setMetadata(carriedFileTags(source.metadata, metadata, encoded = emptySet(), isCut = endMicros != Long.MAX_VALUE))
                sink.carryTimecode(source, startsInside = startMicros > 0, metadata, source.cutLengthMicros(startMicros, endMicros))
                // Placed when the header is written, against the origin the copied media takes.
                sink.setSourceChapters(SourceChapters.of(source, startMicros, endMicros))
                sink.partStartMicros = source.partStartMicros(startMicros)
                sink.holdsCoversAlone = selected.all { it.disposition.attachedPicture }
                val copies = selected.associate { it.index to sink.addCopyStream(source, it) }
                if (startMicros > 0) copies.values.forEach(CopyStream::startsAtCut)
                if (startMicros > 0 || endMicros != Long.MAX_VALUE) copies.values.forEach(CopyStream::holdsAPart)
                val report = RemuxReport(listOf(source))
                val times = CopyTimes(source)
                lateinit var copy: InputCopy
                copy = InputCopy(
                    source, selected, startMicros, endMicros, copies.mapValues { it.value::writeCopyPacket },
                    source.withEarlierTexts(landing, startMicros, selected, ::land), report,
                    trimsBefore = selected.soundStartsAt(startMicros, isAlone = true) ?: Long.MIN_VALUE,
                    reach = CutReach.of(source, selected, startMicros, input.name, endMicros),
                    afterWrite = reporting(report, publish) { copy.fraction },
                )
                copy.use {
                    SoundWithoutTimes(times).use { sound ->
                        source.demux(
                            decode = emptyList(),
                            copy = selected,
                            onFrame = { it.close() },  // unreachable: nothing decodes
                            onPacket = { packet, info ->
                                val time = times.of(packet, info)
                                if (startMicros > 0) sound.accept(packet, info, time, copy::accept) else copy.accept(packet, info, time)
                            },
                        )
                        sound.finish(copy::accept)
                    }
                    copy.finish()
                }
                // The packets a short source still holds go out here.
                sink.finishCopies()
                publish?.invoke(report.at(1.0))
                streams.leftOut.withTimecodes(sink.leftOutTimecodes).withPicturesWithoutKeyframe(selected.map { Triple(it, 0, copies.getValue(it.index)) })
            }
        }
    }
}
