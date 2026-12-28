package io.github.yuroyami.kiteffmpeg.command

import io.github.yuroyami.kiteffmpeg.AudioEncoderSpec
import io.github.yuroyami.kiteffmpeg.AudioInput
import io.github.yuroyami.kiteffmpeg.Chapter
import io.github.yuroyami.kiteffmpeg.CodecId
import io.github.yuroyami.kiteffmpeg.ColorInfo
import io.github.yuroyami.kiteffmpeg.ColorMatrix
import io.github.yuroyami.kiteffmpeg.CopyStream
import io.github.yuroyami.kiteffmpeg.DecodeOptions
import io.github.yuroyami.kiteffmpeg.FFmpegError
import io.github.yuroyami.kiteffmpeg.FFmpegException
import io.github.yuroyami.kiteffmpeg.FeedResult
import io.github.yuroyami.kiteffmpeg.FilterGraph
import io.github.yuroyami.kiteffmpeg.Frame
import io.github.yuroyami.kiteffmpeg.FrameInfo
import io.github.yuroyami.kiteffmpeg.KiteFFmpegLowLevelApi
import io.github.yuroyami.kiteffmpeg.MediaProbe
import io.github.yuroyami.kiteffmpeg.MediaInput
import io.github.yuroyami.kiteffmpeg.MediaOutput
import io.github.yuroyami.kiteffmpeg.MediaSink
import io.github.yuroyami.kiteffmpeg.MediaSource
import io.github.yuroyami.kiteffmpeg.MediaType
import io.github.yuroyami.kiteffmpeg.OpenInterrupt
import io.github.yuroyami.kiteffmpeg.Packet
import io.github.yuroyami.kiteffmpeg.PixelFormat
import io.github.yuroyami.kiteffmpeg.Rational
import io.github.yuroyami.kiteffmpeg.StreamInfo
import io.github.yuroyami.kiteffmpeg.VideoInput
import io.github.yuroyami.kiteffmpeg.open
import io.github.yuroyami.kiteffmpeg.probe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** The tags that describe the file they stand in, and are wrong in another one. */
private val OLD_FILE_TAGS = setOf("major_brand", "minor_version", "compatible_brands", "creation_time", "encoder", "duration")

/** Filters whose output is as long as all their inputs together, or nearly so. */
private val ONE_BEHIND_THE_OTHER = Regex("(^|[,;\\]])\\s*(concat|xfade|acrossfade)\\b")

/** How far one track may be ahead of the slowest one. The muxer keeps in memory what is ahead. */
private const val AHEAD_MICROS = 2_000_000L

/** One run of [MediaComposer.compose]. */
internal class Composition(
    private val inputs: List<ComposeInput>,
    private val tracks: List<ComposedTrack>,
    private val durationMicros: Long,
    private val isShortest: Boolean,
    private val threadCount: Int,
    private val onProgress: ((CommandProgress) -> Unit)?,
) {
    /** A stream of an input. */
    private class Pad(val input: ComposeInput, val stream: StreamInfo, val probe: MediaProbe) {
        /** How long the used part is, or null when nothing states it. */
        val lengthMicros: Long? =
            (if (input.endMicros != Long.MAX_VALUE) min(input.endMicros, probe.durationMicros ?: Long.MAX_VALUE) else probe.durationMicros)
                ?.let { max(0L, it - input.startMicros) + input.atMicros }
    }

    /** A stream of the output. */
    private class Run(val track: ComposedTrack, val pads: List<Pad>) {
        val frames = Channel<Frame>(1, onUndeliveredElement = { it.close() })
        var first: Frame? = null

        private val graph = when (track) {
            is VideoTrack -> track.graph
            is AudioTrack -> track.graph
            is CopiedTrack -> ""
        }

        /** After how many pictures of the graph the track ends, without the copies that its constant rate adds, or null. */
        var mostOfGraph: Int? = null

        /** Whether the graph gave all pictures of [mostOfGraph], and nobody needs more. */
        var hasAllOfGraph = false

        /** How often the graph gives a picture, which it says once it is built. */
        var graphRate: Rational = pads.first().stream.video?.frameRate?.takeIf { it.num > 0 } ?: Rational(25, 1)

        /** The rate of an encoded picture. */
        val rate: Rational get() = (track as? VideoTrack)?.spec?.let { rateFor(it.codec, it.frameRate ?: graphRate) } ?: graphRate

        /**
         * Whether all pictures come into the graph on one clock, in microseconds.
         * FFmpeg 9.1 counts the end of an input of `overlay`, `hstack` and their kind on the clock of that input and reads it on the
         * clock of the output, so with two clocks a filter behind them goes on for hours or loses the last picture.
         */
        val hasOneClock: Boolean = track is VideoTrack && (pads.size > 1 || waitsForSeveral(graph))

        /** An estimate. A picture beside a film states no length, and says nothing about the result. */
        val lengthMicros: Long? = pads.mapNotNull { it.lengthMicros }.let { all ->
            when {
                all.isEmpty() -> null
                ONE_BEHIND_THE_OTHER.containsMatchIn(graph) -> all.sum()
                else -> all.max()
            }
        }

        /** Whether the output ends with this track under `-shortest`. Subtitles have gaps, and a cover has no length. */
        val isMain: Boolean = pads.first().stream.let { it.type == MediaType.Video && !it.disposition.attachedPicture || it.type == MediaType.Audio } || track !is CopiedTrack
    }

    /** How far each track is, and where the output ends. */
    private class Pace(val times: List<Long>, val limitMicros: Long, val endMicros: Long)

    // [Pace.limitMicros] is where a track ended the output. [durationMicros] is a limit of its own.
    private var expectedMicros: Long? = null

    /** The streams that the output takes from each input. */
    private var used: Map<ComposeInput, Set<Int>> = emptyMap()

    /**
     * How long behind the start of its content, or behind its cut, each input starts, where the format has a clock that can start
     * anywhere. As in ffmpeg, the first of the streams that the output takes starts there then, and not the first one of all.
     */
    private var leads: Map<ComposeInput, Long> = emptyMap()
    private lateinit var pace: MutableStateFlow<Pace>
    private val reports = Channel<CommandProgress>(Channel.CONFLATED)

    /** Stops every read when the work ends or is cancelled, also one that waits for a server. */
    private val interrupt = OpenInterrupt()

    /** Where one track can end the others, nothing may be written behind that end, so all of them go in step. */
    private val aheadMicros = if (isShortest || tracks.any { it is VideoTrack && it.maxPictures != null }) 0L else AHEAD_MICROS

    suspend fun run(output: String, format: String?, outputOptions: Map<String, String>, metadata: Map<String, String>): Unit = coroutineScope {
        launch(Dispatchers.Default) {
            val watch = watch()
            try {
                compose(output, format, outputOptions, metadata)
            } catch (failure: FFmpegException) {
                // A cancel arrives as an interrupted read.
                ensureActive()
                throw failure
            } finally {
                watch.cancel()
                reports.close()
            }
        }
        var last = 0L
        for (report in reports) if (report.outputMicros >= last || report.fraction == 1.0) {
            last = report.outputMicros
            onProgress?.invoke(report)
        }
    }

    /** Raises [interrupt] as soon as this scope fails or is cancelled, or when the returned job is. */
    private fun CoroutineScope.watch(): Job = launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            interrupt.interrupt()
        }
    }

    private suspend fun compose(output: String, format: String?, outputOptions: Map<String, String>, metadata: Map<String, String>) {
        MediaOutput.path(output, format).requireApartFrom(inputs.map { MediaInput.path(it.address, it.options) })
        val probes = inputs.map { MediaSource.probe(it.address, it.options, interrupt) }
        val runs = tracks.flatMap { runsOf(it, probes) }
        used = runs.flatMap { it.pads }.groupBy({ it.input }, { it.stream.index }).mapValues { it.value.toSet() }
        if (runs.isEmpty()) nothing("the inputs have none of the streams")
        leads = runs.flatMap { it.pads }.filter { pad -> pad.probe.formatName in WITH_ANY_START }.groupBy { it.input }.mapValues { (input, pads) ->
            max(0L, pads.minOf { it.stream.startTimeMicros } - pads.first().probe.startTimeMicros - input.startMicros)
        }
        if (!countsCopies(output, format)) runs.forEach { run -> run.mostOfGraph = (run.track as? VideoTrack)?.takeIf { it.spec.frameRate == null }?.maxPictures }
        val lengths = runs.map { it.lengthMicros }
        expectedMicros = lengths.filterNotNull().let { if (isShortest) it.minOrNull() else it.maxOrNull() }?.let { min(durationMicros, it) }
        pace = MutableStateFlow(Pace(runs.map { 0L }, Long.MAX_VALUE, 0L))
        val tags = probes.first().metadata.filterKeys { it.lowercase() !in OLD_FILE_TAGS } + metadata
        try {
            coroutineScope {
                val watch = watch()
                val producers = runs.filter { it.track !is CopiedTrack }.map { run -> launch { produce(run) } }
                // The encoders open with the shape of the first picture and the first samples.
                for (run in runs) if (run.track !is CopiedTrack) {
                    run.first = next(run.frames) ?: nothing("a filter graph gave no picture and no sound")
                }
                MediaSink.open(output, format, outputOptions).let { sink ->
                    try {
                        write(sink, runs, tags.filterValues { it.isNotEmpty() }, chaptersOf(probes))
                    } catch (failure: Throwable) {
                        runCatching { sink.discard() }
                        throw failure
                    }
                    sink.close()
                }
                // A graph can have more to give than the output takes.
                producers.forEach { it.cancel() }
                watch.cancel()
                producers.joinAll()
            }
        } finally {
            runs.forEach { run ->
                run.first?.close()
                run.frames.cancel()
            }
        }
        reports.trySend(CommandProgress(1.0, pace.value.endMicros))
    }

    /** The chapters of the first input that has some, on the clock of the output. */
    private fun chaptersOf(probes: List<MediaProbe>): List<Chapter> {
        val number = probes.indexOfFirst { it.chapters.isNotEmpty() }
        if (number < 0) return emptyList()
        val input = inputs[number]
        val shift = input.atMicros - input.startMicros - probes[number].startTimeMicros - leadOf(input)
        val end = min(durationMicros, if (input.endMicros == Long.MAX_VALUE) Long.MAX_VALUE else input.endMicros - input.startMicros + input.atMicros)
        return probes[number].chapters.mapNotNull { chapter ->
            val from = max(max(0L, input.atMicros), chapter.startMicros + shift)
            val to = min(end, chapter.endMicros + shift)
            if (from < to) Chapter(chapter.id, from, to, chapter.metadata) else null
        }
    }

    private fun runsOf(track: ComposedTrack, probes: List<MediaProbe>): List<Run> = when (track) {
        is CopiedTrack -> streamsOf(track.from, probes).map { Run(track, listOf(it)) }
        is VideoTrack -> encodedRuns(track, track.graph, MediaType.Video, probes)
        is AudioTrack -> encodedRuns(track, track.graph, MediaType.Audio, probes)
    }

    /** One run, or one for each stream when the graph has one input that names several, as `-map 1:a` does. */
    private fun encodedRuns(track: ComposedTrack, graph: String, kind: MediaType, probes: List<MediaProbe>): List<Run> {
        val picks = chainsOf(graph).flatMap { it.labels }.mapNotNull(::streamPickOf)
            .map { if (it.type == null && it.number == null) StreamPick(it.input, kind, isOptional = it.isOptional) else it }
        if (picks.isEmpty()) nothing("the graph \"$graph\" names no stream")
        val pads = picks.map { pick ->
            val streams = streamsOf(pick, probes).filter { it.stream.type == kind }
            streams.filterNot { it.stream.disposition.attachedPicture }.ifEmpty { streams }.also {
                if (it.isEmpty() && !pick.isOptional) nothing("input ${pick.input} has no such stream of ${kind.name.lowercase()}")
            }
        }
        if (pads.any { it.isEmpty() }) return emptyList()
        return pads.singleOrNull()?.map { Run(track, listOf(it)) } ?: listOf(Run(track, pads.map { it.first() }))
    }

    /** The input whose stream of [kind] ffmpeg would pick, or null when none has one. */
    private fun bestInput(kind: MediaType?, probes: List<MediaProbe>): StreamPick? {
        var best: StreamPick? = null
        var most = 0L
        probes.forEachIndexed { number, probe ->
            bestOf(kind ?: MediaType.Video, probe)?.let { stream ->
                val score = scoreOf(stream)
                if (score > most) {
                    most = score
                    best = StreamPick(number, kind, probe.streams.filter { it.type == stream.type }.indexOf(stream))
                }
            }
        }
        return best
    }

    private fun streamsOf(asked: StreamPick, probes: List<MediaProbe>): List<Pad> {
        val pick = if (asked.input != StreamPick.BEST) asked else {
            bestInput(asked.type, probes) ?: if (asked.isOptional) return emptyList() else nothing("no input has such a stream: $asked")
        }
        val probe = probes.getOrNull(pick.input) ?: nothing("there is no input ${pick.input}")
        val kind = probe.streams.filter { pick.type == null || it.type == pick.type }
        val streams = pick.number?.let { listOfNotNull(kind.getOrNull(it)) } ?: kind
        if (streams.isEmpty() && !pick.isOptional) nothing("input ${pick.input} has no such stream: $pick")
        return streams.map { Pad(inputs[pick.input], it, probe) }
    }

    private fun nothing(reason: String): Nothing = throw FFmpegException(FFmpegError.InvalidArgument(0, "Nothing to compose: $reason"))

    // The frames of one track.

    /**
     * The input of [pad], opened for this one stream. Where the clock of the input starts again, all streams that the output takes from
     * it move together, so that the readers of its picture and of its sound agree.
     */
    @OptIn(KiteFFmpegLowLevelApi::class)
    private suspend fun open(pad: Pad): MediaSource {
        val source = MediaSource.open(pad.input.address, pad.input.options, interrupt)
        try {
            source.mendClock(source.streams.filter { it.index in used.getValue(pad.input) })
        } catch (failure: Throwable) {
            source.close()
            throw failure
        }
        return source
    }

    private fun leadOf(input: ComposeInput): Long = leads[input] ?: 0L

    /** The time in [source] from which the times of the input of [pad] count. */
    private fun startOf(pad: Pad, source: MediaSource): Long = source.startTimeMicros + leadOf(pad.input)

    private suspend fun produce(run: Run) {
        val sources = mutableListOf<MediaSource>()
        try {
            run.pads.forEach { sources += open(it) }
            // The scope ends when its decoders have ended, so nothing reads from a source that closes.
            coroutineScope {
                val inputs = run.pads.mapIndexed { index, pad -> decode(this, sources[index], pad) }
                val shapers = mutableListOf<Shaper>()
                try {
                    // The headers of a file can say another shape than its frames have, so the graph takes that of the first ones.
                    run.pads.forEachIndexed { index, pad -> shapers += shaperOf(run, index, sources[index].streams[pad.stream.index], inputs[index].peek()?.info) }
                    graphOf(run, sources, shapers).use { graph ->
                        graph.outputFrameRate?.let { run.graphRate = it }
                        if (run.track is VideoTrack) {
                            Pacer(run).use { pacer ->
                                feed(graph, run.pads, sources, inputs, shapers, pacer::take) { run.hasAllOfGraph }
                                pacer.finish()
                            }
                        } else {
                            feed(graph, run.pads, sources, inputs, shapers, run.frames::send)
                        }
                    }
                } finally {
                    inputs.forEach { it.cancel() }
                    shapers.forEach { it.close() }
                }
            }
            run.frames.close()
        } catch (failure: FFmpegException) {
            // The output needed no more, and a read was interrupted.
            currentCoroutineContext().ensureActive()
            throw failure
        } finally {
            sources.forEach { it.close() }
        }
    }

    /**
     * Gives the pictures of a graph the constant rate of [run], in a graph of its own. The end that `zoompan`, `overlay` and other
     * filters of FFmpeg 9.1 hand on can be hours late, so the last picture says where the film ends.
     */
    private class Pacer(private val run: Run) : AutoCloseable {
        private var graph: FilterGraph? = null
        private var endMicros = 0L
        private var taken = 0
        private var lastPlace = Long.MIN_VALUE

        /** The place of the output that a picture at [micros] shows nearest to, as in fps. */
        private fun placeOf(micros: Long) = floor(micros * run.rate.num / (1e6 * run.rate.den) + 0.5).toLong()

        suspend fun take(frame: Frame) {
            val info = frame.info
            if (run.hasAllOfGraph) {
                frame.close()
                return
            }
            // Of several pictures in one place only one shows, so together they count as one.
            val place = placeOf(info.micros())
            if (place > lastPlace) {
                lastPlace = place
                if (++taken == run.mostOfGraph) run.hasAllOfGraph = true
            }
            // tpad gives the last picture its length, which fps would take from it. A clone fits every pixel format.
            val graph = graph ?: try {
                FilterGraph.buildVideo("tpad=stop=1:stop_mode=clone,fps=${run.rate}", VideoInput(info.width, info.height, info.pixelFormat, info.timeBase, run.graphRate, info.sampleAspectRatio, info.color))
            } catch (failure: Throwable) {
                frame.close()
                throw failure
            }.also { graph = it }
            endMicros = info.micros() + 1_000_000L * run.graphRate.den / run.graphRate.num
            graph.feed(0, frame, run.frames::send)
        }

        suspend fun finish() {
            val end = max(1L, placeOf(endMicros))
            graph?.feed(0, null) { if (placeOf(it.info.micros()) >= end) it.close() else run.frames.send(it) }
        }

        override fun close() {
            graph?.close()
        }
    }

    /** The frames of one input, of which the first can be looked at before it is taken. */
    private inner class Frames(private val rest: ReceiveChannel<Frame>) {
        private var first: Frame? = null

        /** The first frame, which stays the next one, or null when there is none. */
        suspend fun peek(): Frame? = first ?: next(rest).also { first = it }

        suspend fun take(): Frame? = first?.also { first = null } ?: next(rest)

        fun cancel() {
            first?.close()
            first = null
            rest.cancel()
        }
    }

    private fun shaperOf(run: Run, index: Int, stream: StreamInfo, first: FrameInfo?): Shaper {
        val name = "stream ${stream.index} of ${addressForMessage(run.pads[index].input.address)}"
        return if (run.track is AudioTrack) {
            SoundShaper(name, AudioInput.of(stream).let { if (first == null) it else it.like(first) })
        } else {
            val declared = VideoInput.of(stream).let { if (run.hasOneClock) it.copy(timeBase = Rational.Microseconds) else it }
            val scales = run.track is VideoTrack && scalesToOneSize(run.track.graph, index) && !(run.pads[index].input.isTurned && turnOf(stream) != null)
            PictureShaper(name, if (first == null) declared else declared.like(first), scales)
        }
    }

    private fun decode(scope: CoroutineScope, source: MediaSource, pad: Pad): Frames {
        val frames = Channel<Frame>(onUndeliveredElement = { it.close() })
        scope.launch {
            if (pad.input.startMicros > 0) source.seekMicros(pad.input.startMicros)
            val stream = source.streams[pad.stream.index]
            source.decodedFrames(stream, DecodeOptions(video = pad.input.videoDecoding, threadCount = threadCount)).collect { frames.send(it) }
            frames.close()
        }
        return Frames(frames)
    }

    private suspend fun feed(graph: FilterGraph, pads: List<Pad>, sources: List<MediaSource>, inputs: List<Frames>, shapers: List<Shaper>, take: suspend (Frame) -> Unit, isFull: () -> Boolean = { false }) {
        suspend fun give(at: Int, frame: Frame?): FeedResult? {
            var result: FeedResult? = null
            val pass: suspend (Frame) -> Unit = { if (graph.hasEnded) it.close() else result = graph.feed(at, it, take) }
            if (frame != null) {
                shapers[at].feed(frame, pass)
            } else {
                shapers[at].finish(pass)
                result = graph.feed(at, null, take)
            }
            return result
        }
        val last = LongArray(pads.size) { Long.MIN_VALUE }
        val isOpen = BooleanArray(pads.size) { true }
        val held = pads.mapIndexed { index, pad -> if (pad.stream.type == MediaType.Video && pad.input.startMicros > 0) ShownAtCut(pad, startOf(pad, sources[index])) else null }.toMutableList()
        var at = 0
        try {
            while (isOpen.any { it } && !graph.hasEnded && !isFull()) {
                val frame = inputs[at].take()
                val micros = frame?.info?.let { if (it.hasPts) it.micros() - startOf(pads[at], sources[at]) else last[at] }
                val shown = held[at]
                if (frame != null && shown != null && micros!! < pads[at].input.startMicros) {
                    shown.keep(frame)
                    last[at] = micros
                    continue
                }
                if (shown != null) {
                    val before = shown.shownBefore(frame, micros)
                    shown.close()
                    held[at] = null
                    try {
                        if (before != null) give(at, before)
                    } catch (failure: Throwable) {
                        frame?.close()
                        throw failure
                    }
                }
                val result = if (frame == null || micros!! >= pads[at].input.endMicros) {
                    frame?.close()
                    inputs[at].cancel()
                    isOpen[at] = false
                    give(at, null)
                } else {
                    last[at] = micros
                    give(at, frame)
                }
                val wanted = (result as? FeedResult.NeedsInput)?.index?.takeIf { isOpen[it] }
                at = wanted ?: isOpen.indices.filter { isOpen[it] }.minByOrNull { last[it] } ?: break
            }
        } finally {
            held.forEach { it?.close() }
        }
    }

    /**
     * The picture of [pad] that is on screen where its cut starts. In a screen recording it can begin seconds before the cut. The graph
     * moves a picture from before the cut to its start, so it gets this one only, and only when the next one comes a whole
     * picture later or more. A smaller gap is there in every film that is cut between two pictures.
     */
    private class ShownAtCut(private val pad: Pad, private val originMicros: Long) : AutoCloseable {
        private var kept: Frame? = null

        fun keep(frame: Frame) {
            kept?.close()
            kept = frame
        }

        /** The kept picture where it lasts into the cut. [next] is the one behind it, at [micros], or null at the end of the input. */
        fun shownBefore(next: Frame?, micros: Long?): Frame? {
            val frame = kept ?: return null
            val start = pad.input.startMicros
            val rate = pad.stream.video?.frameRate?.takeIf { it.num > 0 } ?: Rational(25, 1)
            val lasts = if (next != null) micros!! - start >= 1_000_000L * rate.den / rate.num else {
                val info = frame.info
                info.micros() - originMicros + info.duration * info.timeBase.num * 1_000_000 / info.timeBase.den > start
            }
            if (!lasts) return null
            kept = null
            return frame
        }

        override fun close() {
            kept?.close()
            kept = null
        }
    }

    private suspend fun next(frames: ReceiveChannel<Frame>): Frame? {
        val result = frames.receiveCatching()
        result.exceptionOrNull()?.let { throw it }
        return result.getOrNull()
    }

    private fun graphOf(run: Run, sources: List<MediaSource>, shapers: List<Shaper>): FilterGraph {
        val isSound = run.track is AudioTrack
        val letter = if (isSound) "a" else ""
        val graph = when (val track = run.track) {
            is VideoTrack -> track.graph
            is AudioTrack -> track.graph
            is CopiedTrack -> error("A copy has no graph")
        }
        val before = run.pads.mapIndexed { index, pad ->
            val origin = startOf(pad, sources[index])
            val from = origin + pad.input.startMicros
            val at = pad.input.atMicros
            val window = listOfNotNull(
                "start=${seconds(at)}".takeIf { pad.input.startMicros > 0 },
                "end=${seconds(at + pad.input.endMicros - pad.input.startMicros)}".takeIf { pad.input.endMicros != Long.MAX_VALUE },
            )
            val steps = listOfNotNull(
                "round(PTS+(${seconds(at - from)})/TB)".let { moved ->
                    // The picture that is on screen at a cut can begin before it.
                    if (isSound || pad.input.startMicros == 0L) "${letter}setpts=$moved" else "setpts='max($moved,round(${seconds(at)}/TB))'"
                },
                "${letter}trim=${window.joinToString(":")}".takeIf { window.isNotEmpty() },
                turnOf(pad.stream).takeIf { !isSound && pad.input.isTurned },
            )
            "[in$index]${steps.joinToString(",")}[read$index]"
        }
        var pad = 0
        val flags = scalerFlagsOf(graph)
        val inside = relabelled(graph.removePrefix(flags)) { label -> if (label == "out") "made" else if (streamPickOf(label) != null) "read${pad++}" else null }
        val after = when (val track = run.track) {
            is VideoTrack -> "null"
            is AudioTrack -> listOfNotNull(
                // Without a rate of its own, the encoder takes the nearest one that it knows.
                track.spec.sampleRate?.let { "aresample=$it" } ?: ENCODER_RATES[track.spec.codec]?.let { "aformat=sample_rates=${it.joinToString("|")}" },
                "atrim=end=${seconds(durationMicros)}".takeIf { durationMicros != Long.MAX_VALUE },
            ).joinToString(",").ifEmpty { "anull" }
            is CopiedTrack -> "null"
        }
        val description = flags + (before + inside + "[made]$after[out]").joinToString(";")
        return if (isSound) {
            FilterGraph.buildAudioMulti(description, shapers.map { (it as SoundShaper).shape })
        } else {
            FilterGraph.buildVideoMulti(description, shapers.map { (it as PictureShaper).shape })
        }
    }

    /** The filters that turn a picture upright: a renderer mirrors it first and turns it then. The name of the last one takes the note off the frames. */
    private fun turnOf(stream: StreamInfo): String? = listOfNotNull(
        "hflip".takeIf { stream.mirrored },
        when (val degrees = stream.rotationDegrees.mod(360)) {
            0 -> null
            90 -> "transpose=clock"
            180 -> "hflip,vflip"
            270 -> "transpose=cclock"
            else -> "rotate=$degrees*PI/180"
        },
    ).ifEmpty { null }?.joinToString(",", postfix = ",null@upright")

    // The output.

    private suspend fun write(sink: MediaSink, runs: List<Run>, tags: Map<String, String>, chapters: List<Chapter>) {
        val sources = mutableListOf<MediaSource>()
        try {
            sink.setMetadata(tags)
            sink.setChapters(chapters)
            val writers: List<suspend () -> Unit> = runs.mapIndexed { index, run ->
                when (val track = run.track) {
                    is CopiedTrack -> {
                        val pad = run.pads.single()
                        val source = open(pad).also { sources += it }
                        // The sink counts on the clock of the first source that it copies, and encoded frames count from 0.
                        val copy = sink.addCopyStream(source, source.streams[pad.stream.index], atMicros = pad.input.atMicros - pad.input.startMicros - leadOf(pad.input) - sources.first().startTimeMicros)
                        suspend { copy(index, run, source, copy) }
                    }
                    is VideoTrack -> sink.addVideoEncoder(specOf(track, run)).let { encoder -> suspend { encode(index, run, encoder::encode, encoder::finish) } }
                    is AudioTrack -> sink.addAudioEncoder(specOf(track, run), checkNotNull(run.first).info).let { encoder -> suspend { encode(index, run, encoder::encode, encoder::finish) } }
                }
            }
            coroutineScope { writers.map { launch { it() } }.joinAll() }
        } finally {
            sources.forEach { it.close() }
        }
    }

    private fun specOf(track: VideoTrack, run: Run) = checkNotNull(run.first).info.let { picture ->
        val single = run.pads.singleOrNull()?.stream
        track.spec.copy(
            width = track.spec.width ?: picture.width,
            height = track.spec.height ?: picture.height,
            frameRate = run.rate,
            color = track.spec.color ?: colorOf(track, picture),
            hdr = track.spec.hdr ?: picture.hdr,
            sampleAspectRatio = track.spec.sampleAspectRatio ?: picture.sampleAspectRatio,
            options = withThreads(track.spec.options),
            language = track.spec.language ?: single?.language,
            title = track.spec.title ?: single?.title,
        )
    }

    /** What [picture] says about its colours. Red, green and blue samples get a matrix and limited range on their way into another format. */
    private fun colorOf(track: VideoTrack, picture: FrameInfo): ColorInfo? {
        val color = picture.color.withoutGuesses()
        // A JPEG has no field for its matrix, and every reader takes BT.601.
        if (track.spec.codec == CodecId.Mjpeg) return color.copy(matrix = ColorMatrix.Bt470bg, matrixSpecified = true)
        if (isRgb(track.spec.pixelFormat) || (color.matrix != ColorMatrix.Rgb && !isRgb(picture.pixelFormat))) return color.takeUnless { it.isUnspecified }
        val matrix = if (color.isHdr) ColorMatrix.Bt2020Ncl else ColorInfo.guessFor(track.spec.width ?: picture.width, track.spec.height ?: picture.height).matrix
        return color.copy(matrix = matrix, fullRange = false, rangeSpecified = true, matrixSpecified = true)
    }

    private fun isRgb(format: PixelFormat): Boolean = listOf("rgb", "bgr", "gbr", "pal8").any { it in format.name }

    private fun specOf(track: AudioTrack, run: Run): AudioEncoderSpec {
        val single = run.pads.singleOrNull()?.stream
        return track.spec.copy(
            options = withThreads(track.spec.options),
            language = track.spec.language ?: single?.language,
            title = track.spec.title ?: single?.title,
        )
    }

    private fun withThreads(options: Map<String, String>): Map<String, String> =
        if (threadCount == 0 || "threads" in options) options else options + ("threads" to threadCount.toString())

    private suspend fun encode(index: Int, run: Run, write: (Frame) -> Unit, finish: () -> Unit) {
        var frame = run.first
        run.first = null
        val most = (run.track as? VideoTrack)?.maxPictures?.takeIf { run.mostOfGraph == null } ?: Int.MAX_VALUE
        var count = 0
        var end = 0L
        while (frame != null) {
            val info = frame.info
            val micros = info.micros()
            val isWanted = try {
                micros < durationMicros && keepPace(index, micros)
            } catch (failure: Throwable) {
                frame.close()
                throw failure
            }
            if (!isWanted) {
                frame.close()
                break
            }
            end = micros + if (info.sampleRate > 0) info.sampleCount * 1_000_000L / info.sampleRate else 1_000_000L * run.rate.den / run.rate.num
            write(frame)
            frame = if (++count < most) next(run.frames) else null
        }
        // As in ffmpeg, a track that counts its pictures ends the others too when it has fewer of them.
        done(index, end, isLast = isShortest || (run.track as? VideoTrack)?.maxPictures != null)
        finish()
    }

    @OptIn(KiteFFmpegLowLevelApi::class)
    private suspend fun copy(index: Int, run: Run, source: MediaSource, copy: CopyStream) {
        val pad = run.pads.single()
        val input = pad.input
        val start = startOf(pad, source)
        if (input.startMicros > 0) source.seekMicros(input.startMicros)
        val isPicture = pad.stream.type == MediaType.Video && !pad.stream.disposition.attachedPicture
        var end = 0L
        var shownFrom: Long? = null
        source.openPacketReader(listOf(source.streams[pad.stream.index])).use { reader ->
            while (true) {
                val packet = reader.read() ?: break
                val isLast = packet.use {
                    val shown = (it.ptsMicros ?: it.dtsMicros ?: 0L) - start
                    val decoded = (it.dtsMicros ?: it.ptsMicros ?: 0L) - start
                    if (decoded >= input.endMicros) return@use true
                    if (isPicture && shownFrom == null && it.isKeyframe) shownFrom = shown
                    if (isWanted(it, isPicture, shown, input.startMicros, shownFrom)) {
                        val shift = input.atMicros - input.startMicros
                        // The first picture that shows behind the end of a shorter track is the last one, as in ffmpeg. A duration counts
                        // by the time of decoding, because a picture that shows late can come before one that shows early.
                        if (decoded + shift >= durationMicros || !keepPace(index, shown + shift)) return@use true
                        copy.write(it)
                        end = max(end, shown + shift + (it.durationMicros ?: 0L))
                    }
                    false
                }
                if (isLast) break
            }
        }
        done(index, end, isLast = isShortest && run.isMain)
    }

    /** A copied picture needs its keyframe, and what shows before that cannot decode. Other packets start at the cut. */
    @OptIn(KiteFFmpegLowLevelApi::class)
    private fun isWanted(packet: Packet, isPicture: Boolean, shown: Long, start: Long, shownFrom: Long?): Boolean = when {
        start == 0L -> true
        isPicture -> shownFrom != null && (shown >= shownFrom || packet.isKeyframe)
        else -> shown >= start
    }

    /** Waits while track [index] would be too far ahead at [micros], so that the muxer holds little. False when the output ends before that. */
    private suspend fun keepPace(index: Int, micros: Long): Boolean {
        currentCoroutineContext().ensureActive()
        val before = pace.value.times.min()
        pace.update { now -> Pace(now.times.toMutableList().also { it[index] = max(it[index], micros) }, now.limitMicros, now.endMicros) }
        val now = pace.first { it.limitMicros <= micros || it.times.min() >= micros - aheadMicros }
        val slowest = min(now.times.min(), if (now.times.min() == Long.MAX_VALUE) Long.MAX_VALUE else now.limitMicros)
        if (slowest != Long.MAX_VALUE && slowest > before) reports.trySend(CommandProgress(expectedMicros?.takeIf { it > 0 }?.let { (slowest.toDouble() / it).coerceIn(0.0, 0.99) }, slowest))
        return micros < now.limitMicros
    }

    /** Track [index] has no more and ended at [endMicros]. With [isLast] the others end there too. */
    private fun done(index: Int, endMicros: Long, isLast: Boolean) = pace.update { now ->
        Pace(now.times.toMutableList().also { it[index] = Long.MAX_VALUE }, if (isLast) min(now.limitMicros, endMicros) else now.limitMicros, max(now.endMicros, endMicros))
    }
}


/** When a frame shows, in microseconds. */
private fun FrameInfo.micros(): Long = if (hasPts) (pts.toDouble() * timeBase.num * 1_000_000 / timeBase.den).toLong() else 0L

/** [micros] as seconds in digits only, such as `-1.500000`. */
internal fun seconds(micros: Long): String {
    val size = if (micros < 0) -micros else micros
    return (if (micros < 0) "-" else "") + "${size / 1_000_000}." + (size % 1_000_000).toString().padStart(6, '0')
}

/** How ffmpeg rates a stream when nobody names one: large pictures and many channels win, then the default one. */
internal fun scoreOf(stream: StreamInfo): Long {
    if (stream.disposition.attachedPicture) return 1L
    val size = stream.video?.let { it.width.toLong() * it.height } ?: stream.audio?.channels?.toLong() ?: 1L
    return size + (if (stream.disposition.default) 5_000_000L else 0L) + 2L
}

/** The stream of [kind] that ffmpeg picks from [probe]. The first of equals wins. */
internal fun bestOf(kind: MediaType, probe: MediaProbe): StreamInfo? = probe.streams.filter { it.type == kind }.maxByOrNull(::scoreOf)

/** The demuxers whose clock can start anywhere, by FFmpeg's name. It marks them with AVFMT_TS_DISCONT. */
private val WITH_ANY_START = setOf("mpegts", "mpeg", "live_flv", "hls", "ogg", "m4v")
