package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope

/*
 * Several outputs from one read of an input (#576). Each output is a run of its own, with its own sink, encoders and
 * filters. All that they share is the read: it hands each packet and each decoded frame to every run that asked for the
 * stream, and goes on when all of them are done with it. The runs work at the same time.
 */

/** Where a run gets its packets and frames from: [MediaSource.demux], or a share of it. */
internal typealias MediaRead = suspend (
    decode: List<StreamInfo>,
    copy: List<StreamInfo>,
    how: DecodeOptions,
    onDecoding: (Int) -> Unit,
    onFrame: suspend (Frame) -> Unit,
    onPacket: suspend (PacketHandle, StreamInfo) -> Unit,
) -> Unit

/** The read of [source] that belongs to one run alone. */
internal fun readOf(source: MediaSource): MediaRead = { decode, copy, how, onDecoding, onFrame, onPacket ->
    source.demux(decode, copy, how, onDecoding, onFrame, onPacket)
}

/** One read of [source] for several runs. */
internal class SharedRead(private val source: MediaSource) {
    private class Share(
        val decode: List<StreamInfo>,
        val copy: List<StreamInfo>,
        val how: DecodeOptions,
        val onDecoding: (Int) -> Unit,
    ) {
        val steps = Channel<Step>(Channel.RENDEZVOUS)

        /** False once the run is past its end, or over. */
        var reads = true

        /** Whether the run still takes frames. A decoder can hold some from before the end of the cut (#416). */
        var takesFrames = true

        fun decodes(index: Int): Boolean = takesFrames && decode.any { it.index == index }
        fun copies(index: Int): Boolean = reads && copy.any { it.index == index }
    }

    /** One frame or packet for one run, which is done with it when [done] completes. Whoever takes it owns it. */
    private class Step(val frame: Frame?, val packet: PacketHandle?, val stream: StreamInfo?) {
        val done = CompletableDeferred<Unit>()

        fun release() {
            frame?.close()
            packet?.free()
            done.complete(Unit)
        }
    }

    private val shares = ArrayList<Share>()

    /** What a run reads with. [onJoined] runs once it waits for its first packet. */
    fun share(onJoined: () -> Unit): MediaRead = { decode, copy, how, onDecoding, onFrame, onPacket ->
        val share = Share(decode, copy, how, onDecoding)
        shares += share
        onJoined()
        try {
            for (step in share.steps) {
                try {
                    if (step.frame != null) onFrame(step.frame) else step.packet?.let { onPacket(it, checkNotNull(step.stream)) }
                } catch (stop: StopDemux) {
                    share.reads = false
                    share.takesFrames = stop.drainsDecoders
                } finally {
                    step.packet?.free()
                    step.done.complete(Unit)
                }
            }
        } finally {
            share.reads = false
            share.takesFrames = false
            // The read may be about to hand over another one.
            share.steps.cancel()
        }
    }

    /** Reads the source once for all the runs that joined. */
    suspend fun run() {
        try {
            if (shares.isNotEmpty()) read()
            shares.forEach { it.steps.close() }
        } catch (failure: Throwable) {
            shares.forEach { it.steps.close(failure) }
            throw failure
        }
    }

    private suspend fun read(): Unit = source.demux(
        decode = shares.flatMap { it.decode }.distinctBy { it.index },
        copy = shares.flatMap { it.copy }.distinctBy { it.index },
        how = shares.first().how,
        onDecoding = { index -> shares.forEach { if (it.decodes(index)) it.onDecoding(index) } },
        onFrame = { received ->
            inMemory(received) { frame ->
                frame.use { hand(shares.filter { it.decodes(frame.info.streamIndex) }) { Step(frame.copy(), null, null) } }
            }
        },
        onPacket = { packet, stream -> hand(shares.filter { it.copies(stream.index) }) { Step(null, packet.reference(), stream) } },
    )

    /** Gives each of [takers] a step of its own, and waits until all of them are done. */
    private suspend fun hand(takers: List<Share>, step: () -> Step) {
        val isRead = shares.any { it.reads }
        val given = takers.mapNotNull { taker ->
            val next = step()
            try {
                taker.steps.send(next)
                next.done
            } catch (refusal: Throwable) {
                next.release()
                // The run ended while the read went on. Its own failure says why.
                if (taker.reads || taker.takesFrames) throw refusal
                null
            }
        }
        given.awaitAll()
        // Once only: the decoders give what they still hold after it, one frame after the other.
        if (isRead && shares.none { it.reads }) throw StopDemux(drainsDecoders = shares.any { it.takesFrames })
    }
}

/** Runs [block] while every one of [outputs] is owned: see [OutputEnd.owning]. */
internal suspend fun <R> owningAll(outputs: List<OutputEnd>, block: suspend () -> R): R =
    if (outputs.isEmpty()) block() else outputs.first().owning { owningAll(outputs.drop(1), block) }

/** The reports of all outputs, as one. */
private class SharedProgress(count: Int, private val publish: (TranscodeAllProgress) -> Unit) {
    private val lock = kotlinx.atomicfu.locks.SynchronizedObject()
    private val latest = arrayOfNulls<TranscodeProgress>(count)
    private val failed = BooleanArray(count)

    fun report(number: Int, progress: TranscodeProgress): Unit = kotlinx.atomicfu.locks.synchronized(lock) {
        latest[number] = progress
        tell()
    }

    fun fail(number: Int): Unit = kotlinx.atomicfu.locks.synchronized(lock) {
        failed[number] = true
        tell()
    }

    private fun tell() {
        val running = latest.filterIndexed { number, _ -> !failed[number] }
        val fractions = running.map { it?.fraction }
        publish(TranscodeAllProgress(if (null in fractions) null else fractions.filterNotNull().minOrNull(), latest.toList()))
    }
}

/** The whole of [Transcoder.transcodeAll], once the [outputs] of [targets] are owned. */
internal suspend fun transcodeTargets(
    input: InputEnd,
    targets: List<TranscodeTarget>,
    outputs: List<OutputEnd>,
    onProgress: ((TranscodeAllProgress) -> Unit)?,
): List<TranscodeOutcome> {
    requireCompatibleFFmpeg()
    targets.requireOneRead()
    val requests = targets.map { it.options.request().also(TranscodeRequest::validate) }
    val paths = outputs.mapNotNull { it.path }
    require(paths.distinct().size == paths.size) { "Two targets have the same path" }
    val sinks = outputs.mapNotNull { it.sink }
    require(sinks.indices.none { number -> sinks.drop(number + 1).any { it === sinks[number] } }) { "Two targets have the same byte sink" }
    var failures: List<FFmpegException?> = emptyList()
    runTranscode<TranscodeAllProgress>(targets.first().options.dispatcher ?: blockingDispatcher, onProgress, input.interrupt) { publish ->
        requireOwnFiles(paths)
        requests.forEachIndexed { number, request -> requireTranscode(input, outputs[number], request) }
        failures = transcodeShared(input, outputs, requests, publish)
        failures.firstOrNull()?.let { first -> if (null !in failures) throw first }
    }
    return targets.mapIndexed { number, target -> TranscodeOutcome(target, failures[number]) }
}

/** Fails when two of [paths] lead to one file, as `film.mp4` and `./film.mp4` do. */
private fun requireOwnFiles(paths: List<String>) {
    val files = paths.mapNotNull(::localFileOf)
    val places = files.map(::placeOf)
    for (one in files.indices) for (other in 0 until one) {
        if (places[one] == places[other]) throw FFmpegException(FFmpegError.InvalidArgument(0, "two targets write the same file: ${files[one]}"))
        refuseSameFile(files[other], files[one])
    }
}

/** Where [path] leads, also when nothing is there yet. */
private fun placeOf(path: String): String {
    val name = path.substringAfterLast('/')
    val folder = path.dropLast(name.length)
    return resolvedPath(path).takeIf { it != path } ?: (resolvedPath(folder.ifEmpty { "." }).trimEnd('/') + "/" + name)
}

/** Writes each of [outputs] as [requests] says it. Answers what failed for each, or null. */
private suspend fun transcodeShared(
    input: InputEnd,
    outputs: List<OutputEnd>,
    requests: List<TranscodeRequest>,
    publish: ((TranscodeAllProgress) -> Unit)?,
): List<FFmpegException?> = input.open().use { source ->
    source.corruptData = requests.first().corruptData
    if (requests.any { it.wantsAudio }) source.learnLateSound(source.streams)
    val progress = publish?.let { SharedProgress(requests.size, it) }

    /** [block] for one output, whose failure stops no other. */
    suspend fun <T> attempt(number: Int, block: suspend () -> T): Pair<T?, FFmpegException?> = try {
        block() to null
    } catch (failure: FFmpegException) {
        progress?.fail(number)
        null to failure
    }

    val chosen = requests.mapIndexed { number, request ->
        attempt(number) {
            request.spec?.let { DeviceEncoders.requireProfile(codecLookups.encoderFor(it.codec, it.encoder), it) }
            TranscodeStreams.of(source, request, input.name)
        }
    }
    val wanted = requests.indices.mapNotNull { number -> chosen[number].first?.let { requests[number] to it } }
    if (wanted.isEmpty()) return@use chosen.map { it.second }
    val landed = seekToStart(source, input.name, wanted)
    val read = SharedRead(source)
    var readFailure: Throwable? = null
    val outcomes = coroutineScope {
        // One after the other up to the read, because each of them looks into the source.
        val runs = requests.indices.map { number ->
            val streams = chosen[number].first
            val joined = CompletableDeferred<Unit>()
            val run = async {
                try {
                    if (streams == null) return@async chosen[number].second
                    attempt(number) {
                        val report = progress?.let { all -> { one: TranscodeProgress -> all.report(number, one) } }
                        writeTranscode(input, source, outputs[number], requests[number], streams, landed, device = null, pass = null, read.share { joined.complete(Unit) }, report)
                    }.second
                } finally {
                    joined.complete(Unit)
                }
            }
            joined.await()
            run
        }
        try {
            read.run()
        } catch (failure: FFmpegException) {
            readFailure = failure
        }
        runs.awaitAll()
    }
    readFailure?.let { throw it }
    outcomes
}
