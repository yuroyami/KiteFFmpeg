package io.github.yuroyami.kiteffmpeg.command

import io.github.yuroyami.kiteffmpeg.AudioInput
import io.github.yuroyami.kiteffmpeg.CodecId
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
import io.github.yuroyami.kiteffmpeg.MediaSink
import io.github.yuroyami.kiteffmpeg.MediaSource
import io.github.yuroyami.kiteffmpeg.MediaType
import io.github.yuroyami.kiteffmpeg.Packet
import io.github.yuroyami.kiteffmpeg.Rational
import io.github.yuroyami.kiteffmpeg.StreamInfo
import io.github.yuroyami.kiteffmpeg.VideoInput
import io.github.yuroyami.kiteffmpeg.open
import io.github.yuroyami.kiteffmpeg.probe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

/** The tags that describe the file they stand in, and are wrong in another one. */
private val OLD_FILE_TAGS = setOf("major_brand", "minor_version", "compatible_brands", "creation_time", "encoder", "duration")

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
    private inner class Run(val track: ComposedTrack, val pads: List<Pad>) {
        val frames = Channel<Frame>(1, onUndeliveredElement = { it.close() })
        var first: Frame? = null

        /** A picture beside a film does not say how long the result is, so the longest input counts. */
        val lengthMicros: Long? = pads.map { it.lengthMicros }.let { all -> if (all.any { it == null }) null else all.maxOf { it!! } }
    }

    private var limitMicros = durationMicros
    private var expectedMicros: Long? = null
    private lateinit var times: MutableStateFlow<List<Long>>

    suspend fun run(output: String, format: String?, outputOptions: Map<String, String>, metadata: Map<String, String>): Unit =
        withContext(Dispatchers.Default) {
            val probes = inputs.map { MediaSource.probe(it.address, it.options) }
            val runs = tracks.flatMap { runsOf(it, probes) }
            if (runs.isEmpty()) nothing("the inputs have none of the streams")
            val lengths = runs.map { it.lengthMicros }
            if (isShortest) lengths.filterNotNull().minOrNull()?.let { limitMicros = min(limitMicros, it) }
            expectedMicros = if (lengths.any { it == null }) null else min(limitMicros, lengths.maxOf { it!! })
            times = MutableStateFlow(runs.map { 0L })
            val tags = probes.first().metadata.filterKeys { it.lowercase() !in OLD_FILE_TAGS } + metadata
            try {
                coroutineScope {
                    val producers = runs.filter { it.track !is CopiedTrack }.map { run -> launch { produce(run) } }
                    // The encoders open with the shape of the first picture and the first samples.
                    for (run in runs) if (run.track !is CopiedTrack) {
                        run.first = next(run.frames) ?: nothing("a filter graph gave no picture and no sound")
                    }
                    MediaSink.open(output, format, outputOptions).let { sink ->
                        try {
                            write(sink, runs, tags.filterValues { it.isNotEmpty() })
                        } catch (failure: Throwable) {
                            runCatching { sink.discard() }
                            throw failure
                        }
                        sink.close()
                    }
                    // A graph can have more to give than the output takes.
                    producers.forEach { it.cancelAndJoin() }
                }
            } finally {
                runs.forEach { run ->
                    run.first?.close()
                    run.frames.cancel()
                }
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

    private suspend fun produce(run: Run) {
        val sources = mutableListOf<MediaSource>()
        try {
            run.pads.forEach { sources += MediaSource.open(it.input.address, it.input.options) }
            // The scope ends when its decoders have ended, so nothing reads from a source that closes.
            coroutineScope {
                graphOf(run, sources).use { graph ->
                    val inputs = run.pads.mapIndexed { index, pad -> decode(this, sources[index], pad) }
                    feed(graph, run.pads, sources, inputs, run.frames)
                    inputs.forEach { it.cancel() }
                }
            }
            run.frames.close()
        } finally {
            sources.forEach { it.close() }
        }
    }

    private fun decode(scope: CoroutineScope, source: MediaSource, pad: Pad): ReceiveChannel<Frame> {
        val frames = Channel<Frame>(onUndeliveredElement = { it.close() })
        scope.launch {
            if (pad.input.startMicros > 0) source.seekMicros(pad.input.startMicros)
            val stream = source.streams[pad.stream.index]
            source.decodedFrames(stream, DecodeOptions(video = pad.input.videoDecoding, threadCount = threadCount)).collect { frames.send(it) }
            frames.close()
        }
        return frames
    }

    private suspend fun feed(graph: FilterGraph, pads: List<Pad>, sources: List<MediaSource>, inputs: List<ReceiveChannel<Frame>>, out: SendChannel<Frame>) {
        val last = LongArray(pads.size) { Long.MIN_VALUE }
        val isOpen = BooleanArray(pads.size) { true }
        var at = 0
        while (isOpen.any { it }) {
            val frame = next(inputs[at])
            val micros = frame?.info?.let { if (it.hasPts) it.micros() - sources[at].startTimeMicros else last[at] }
            val made = mutableListOf<Frame>()
            val result = if (frame == null || micros!! >= pads[at].input.endMicros) {
                frame?.close()
                inputs[at].cancel()
                isOpen[at] = false
                graph.flushInput(at) { made += it.copy() }
            } else {
                last[at] = micros
                graph.feedInput(at, frame) { made += it.copy() }
            }
            try {
                while (made.isNotEmpty()) out.send(made.removeAt(0))
            } finally {
                made.forEach { it.close() }
            }
            val wanted = (result as? FeedResult.NeedsInput)?.index?.takeIf { isOpen[it] }
            at = wanted ?: isOpen.indices.filter { isOpen[it] }.minByOrNull { last[it] } ?: break
        }
    }

    private suspend fun next(frames: ReceiveChannel<Frame>): Frame? {
        val result = frames.receiveCatching()
        result.exceptionOrNull()?.let { throw it }
        return result.getOrNull()
    }

    private fun graphOf(run: Run, sources: List<MediaSource>): FilterGraph {
        val isSound = run.track is AudioTrack
        val letter = if (isSound) "a" else ""
        val graph = when (val track = run.track) {
            is VideoTrack -> track.graph
            is AudioTrack -> track.graph
            is CopiedTrack -> error("A copy has no graph")
        }
        val before = run.pads.mapIndexed { index, pad ->
            val origin = sources[index].startTimeMicros
            val from = origin + pad.input.startMicros
            val window = listOfNotNull(
                "start=${seconds(from)}".takeIf { pad.input.startMicros > 0 },
                "end=${seconds(origin + pad.input.endMicros)}".takeIf { pad.input.endMicros != Long.MAX_VALUE },
            )
            val steps = listOfNotNull(
                "${letter}trim=${window.joinToString(":")}".takeIf { window.isNotEmpty() },
                "${letter}setpts=PTS+(${seconds(pad.input.atMicros - from)})/TB",
                turnOf(pad.stream).takeIf { !isSound && pad.input.isTurned },
            )
            "[in$index]${steps.joinToString(",")}[read$index]"
        }
        var pad = 0
        val inside = relabelled(graph) { label -> if (label == "out") "made" else if (streamPickOf(label) != null) "read${pad++}" else null }
        val after = when (val track = run.track) {
            is VideoTrack -> "fps=${track.spec.frameRate ?: rateOf(run.pads.first().stream)}"
            is AudioTrack -> listOfNotNull(
                (track.spec.sampleRate ?: 48_000.takeIf { track.spec.codec == CodecId.Opus })?.let { "aresample=$it" },
                "atrim=end=${seconds(limitMicros)}".takeIf { limitMicros != Long.MAX_VALUE },
            ).joinToString(",").ifEmpty { "anull" }
            is CopiedTrack -> "null"
        }
        val description = (before + inside + "[made]$after[out]").joinToString(";")
        return if (isSound) {
            FilterGraph.buildAudioMulti(description, run.pads.mapIndexed { index, one -> AudioInput.of(sources[index].streams[one.stream.index]) })
        } else {
            FilterGraph.buildVideoMulti(description, run.pads.mapIndexed { index, one -> VideoInput.of(sources[index].streams[one.stream.index]) })
        }
    }

    private fun rateOf(stream: StreamInfo): Rational = stream.video?.frameRate?.takeIf { it.num > 0 } ?: Rational(25, 1)

    /** The filters that turn a picture upright: a renderer mirrors it first and turns it then. */
    private fun turnOf(stream: StreamInfo): String? = listOfNotNull(
        "hflip".takeIf { stream.mirrored },
        when (val degrees = stream.rotationDegrees.mod(360)) {
            0 -> null
            90 -> "transpose=clock"
            180 -> "hflip,vflip"
            270 -> "transpose=cclock"
            else -> "rotate=$degrees*PI/180"
        },
    ).joinToString(",").ifEmpty { null }

    // The output.

    private suspend fun write(sink: MediaSink, runs: List<Run>, tags: Map<String, String>) {
        val sources = mutableListOf<MediaSource>()
        try {
            sink.setMetadata(tags)
            val writers: List<suspend () -> Unit> = runs.mapIndexed { index, run ->
                when (val track = run.track) {
                    is CopiedTrack -> {
                        val pad = run.pads.single()
                        val source = MediaSource.open(pad.input.address, pad.input.options).also { sources += it }
                        val copy = sink.addCopyStream(source, source.streams[pad.stream.index], atMicros = pad.input.atMicros - pad.input.startMicros)
                        suspend { copy(index, source, pad, copy) }
                    }
                    is VideoTrack -> sink.addVideoEncoder(specOf(track, run)).let { encoder -> suspend { encode(index, run, encoder::encode, encoder::finish) } }
                    is AudioTrack -> sink.addAudioEncoder(specOf(track, run)).let { encoder -> suspend { encode(index, run, encoder::encode, encoder::finish) } }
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
            frameRate = track.spec.frameRate ?: rateOf(run.pads.first().stream),
            color = track.spec.color ?: picture.color,
            sampleAspectRatio = track.spec.sampleAspectRatio ?: picture.sampleAspectRatio,
            options = withThreads(track.spec.options),
            language = track.spec.language ?: single?.language,
            title = track.spec.title ?: single?.title,
        )
    }

    private fun specOf(track: AudioTrack, run: Run) = checkNotNull(run.first).info.let { sound ->
        val single = run.pads.singleOrNull()?.stream
        track.spec.copy(
            sampleRate = track.spec.sampleRate ?: sound.sampleRate,
            channels = track.spec.channels ?: sound.channelCount,
            channelLayoutMask = track.spec.channelLayoutMask ?: sound.channelLayoutMask.takeIf { track.spec.channels == null },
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
        while (frame != null) {
            val micros = frame.info.micros()
            if (micros >= limitMicros) {
                frame.close()
                break
            }
            try {
                keepPace(index, micros)
            } catch (failure: Throwable) {
                frame.close()
                throw failure
            }
            write(frame)
            frame = next(run.frames)
        }
        finish()
        done(index)
    }

    @OptIn(KiteFFmpegLowLevelApi::class)
    private suspend fun copy(index: Int, source: MediaSource, pad: Pad, copy: CopyStream) {
        val input = pad.input
        if (input.startMicros > 0) source.seekMicros(input.startMicros)
        val isPicture = pad.stream.type == MediaType.Video && !pad.stream.disposition.attachedPicture
        val limit = if (limitMicros == Long.MAX_VALUE) Long.MAX_VALUE else limitMicros - input.atMicros + input.startMicros
        val end = min(input.endMicros, limit)
        var shownFrom: Long? = null
        source.openPacketReader(listOf(source.streams[pad.stream.index])).use { reader ->
            while (true) {
                val packet = reader.read() ?: break
                val isLast = packet.use {
                    val shown = (it.ptsMicros ?: it.dtsMicros ?: 0L) - source.startTimeMicros
                    val decoded = (it.dtsMicros ?: it.ptsMicros ?: 0L) - source.startTimeMicros
                    if (decoded >= end) return@use true
                    if (isPicture && shownFrom == null && it.isKeyframe) shownFrom = shown
                    if (isWanted(it, isPicture, shown, input.startMicros, shownFrom)) {
                        keepPace(index, shown - input.startMicros + input.atMicros)
                        copy.write(it)
                    }
                    false
                }
                if (isLast) break
            }
        }
        done(index)
    }

    /** A copied picture needs its keyframe, and what shows before that cannot decode. Other packets start at the cut. */
    @OptIn(KiteFFmpegLowLevelApi::class)
    private fun isWanted(packet: Packet, isPicture: Boolean, shown: Long, start: Long, shownFrom: Long?): Boolean = when {
        start == 0L -> true
        isPicture -> shownFrom != null && (shown >= shownFrom || packet.isKeyframe)
        else -> shown >= start
    }

    /** Waits while track [index] would be too far ahead at [micros], so that the muxer holds little. */
    private suspend fun keepPace(index: Int, micros: Long) {
        currentCoroutineScopeIsActive()
        val before = times.value.min()
        times.update { all -> all.toMutableList().also { it[index] = max(it[index], micros) } }
        times.first { all -> all.min() >= micros - AHEAD_MICROS }
        val slowest = times.value.min()
        if (slowest != Long.MAX_VALUE && slowest > before) report(slowest)
    }

    private suspend fun currentCoroutineScopeIsActive() = kotlin.coroutines.coroutineContext.ensureActive()

    private fun done(index: Int) {
        times.update { all -> all.toMutableList().also { it[index] = Long.MAX_VALUE } }
        if (times.value.all { it == Long.MAX_VALUE }) onProgress?.invoke(CommandProgress(1.0, expectedMicros ?: 0L))
    }

    private fun report(micros: Long) {
        onProgress?.invoke(CommandProgress(expectedMicros?.takeIf { it > 0 }?.let { (micros.toDouble() / it).coerceIn(0.0, 1.0) }, micros))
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
