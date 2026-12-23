package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.CoroutineContext

/** The whole transcode, on the calling thread, handing its progress reports to [publish]. */
internal suspend fun transcodeHere(
    input: InputEnd,
    output: OutputEnd,
    request: TranscodeRequest,
    publish: ((TranscodeProgress) -> Unit)?,
) {
    if (input.path != null && output.path != null) refuseSameFile(input.path, output.path)
    // Before the input is opened, so a request that an encoder cannot fill costs nothing.
    request.spec?.let { requireEncoderAbilities(it, request.passes, request.keyframesAtMicros.isNotEmpty(), platformHardwareHost()) }
    if (request.passes == 1) return transcodeOnce(input, output, request, pass = null, publish)
    if (!input.reopensSafely) {
        throw FFmpegException(
            FFmpegError.InvalidArgument(0, "Two passes read the input twice, and ${input.name} can be read only once. Encode in one pass, or from a file."),
        )
    }
    // The first pass measures the video and writes nothing (#442).
    val first = EncodePass.first()
    var measured = 0L
    transcodeOnce(input, nowhere(), request, first) { report ->
        measured = report.framesEncoded
        publish?.invoke(report.copy(percent = report.percent?.div(2)))
    }
    transcodeOnce(
        input, output, request, first.second(),
        publish?.let { report ->
            { progress -> report(progress.copy(framesEncoded = measured + progress.framesEncoded, percent = progress.percent?.let { 0.5 + it / 2 })) }
        },
    )
}

/** One reading of the input into [output]: the whole transcode, or one [pass] of two. */
private suspend fun transcodeOnce(
    input: InputEnd,
    output: OutputEnd,
    request: TranscodeRequest,
    pass: EncodePass?,
    publish: ((TranscodeProgress) -> Unit)?,
) {
    input.open().use { source ->
        source.corruptData = request.corruptData
        val measuring = pass != null && pass.statistics == null
        val streams = TranscodeStreams.of(source, request, input.name).let { if (measuring) it.videoOnly() else it }
        // Before the seek and the peek, so a profile the device lacks costs no decode (#274).
        request.spec?.let { DeviceEncoders.requireProfile(codecLookups.encoderFor(it.codec, it.encoder), it) }
        val landed = seekToStart(source, streams, request)

        // The pictures stay on the device only when VideoToolbox both decodes and encodes them (#273).
        val device = deviceFramePlan(request.videoDecoding, streams.video, request.spec, request.videoFilter)?.let { format ->
            openTranscodeFrames(format, streams.video!!.video!!.width, streams.video.video!!.height)
        }
        try {
            // What the source declares and the specs leave open: the picture from the first frame the
            // encoder will receive, the sound from its stream.
            val video = if (request.spec == null) null else videoPlan(input, source, streams.video!!, request, device)
            val audioSpecs = request.audioSpec?.let { spec ->
                val takes = audioEncoderTakes(codecLookups.encoderFor(spec.codec, spec.encoder))
                streams.audio.filter { it.audio != null }.associate { it.index to spec.completed(it.audio, takes) }
            }.orEmpty()

            output.open(input.interrupt).useForRun { sink ->
                sink.waitsForPictures = true
                if (request.metadata.isNotEmpty()) sink.setMetadata(request.metadata)
                // Placed when the header is written, against the origin the copied or encoded media takes.
                sink.setSourceChapters(SourceChapters.of(source, request.startMicros, request.endMicros))
                TranscodeOutputs.open(sink, source, streams, request, video?.spec, audioSpecs, device, pass).use { outputs ->
                    outputs.video?.core?.placeKeyframes(request.keyframesAtMicros)
                    val framePath = if (outputs.device != null) VideoFramePath.Device else VideoFramePath.Memory
                    val progress = TranscodeProgressReport(
                        outputs, request.startMicros, TranscodeProgressReport.totalMicros(source, request), framePath,
                        skipped = source::corruptDataSkipped, publish,
                    )
                    withPacket { videoPacket ->
                        withPacket { audioPacket ->
                            TranscodeRun(
                                source, streams, request, video, outputs, progress, currentCoroutineContext(), videoPacket, audioPacket, landed,
                            ).use { run ->
                                run.openGraphs()
                                run.pump()
                                run.finish()
                                // The copied packets a short source still holds go out here. A source
                                // that yields no frames at all never reaches the drain loop that
                                // would write the header, and the call would return with no file.
                                sink.finishCopies()
                                progress.tick(force = true)
                            }
                        }
                    }
                }
                // The encoders are the sink's: its close, which useForRun runs next, drains each one
                // and then frees it. Closing them here first made that drain skip them, so a
                // cancelled or failed transcode lost what they held (#202).
            }
        } finally {
            // After the sink's close, which drains the encoder of the frames it holds. The pool is
            // closed already when the encoder refused its frames.
            device?.close()
        }
    }
}

/** An output for the pass that only measures. Matroska takes the packets of any codec, and nothing keeps them. */
private fun nowhere(): OutputEnd = OutputEnd(path = null, opener = { MediaSink.open(Nowhere(seekable = true), "matroska", emptyMap()) })

/** Answers whether the read starts where a seek put it, and not at the first byte of a stream that cannot seek (#362). */
private fun seekToStart(source: MediaSource, streams: TranscodeStreams, request: TranscodeRequest): Boolean {
    if (request.startMicros <= 0) return true
    return if (request.videoCopy) {
        // A copied video stream deliberately keeps EVERY packet from the landing keyframe onwards,
        // so seeking extra-early would put that pre-roll in the output as real content. Take the
        // exact keyframe seek and its documented keyframe snap.
        source.seekOrRewindMicros(request.startMicros)
    } else {
        // Decoding paths discard forward to the exact start, so landing early is free. Landing late
        // (which indexless containers do) would silently cut content the caller asked for. Copied
        // audio and subtitles alongside a decoded video stream are unaffected: the beforeStart gate
        // drops their pre-roll.
        source.seekForDecode(request.startMicros, streams.video)
    }
}

/**
 * The media of one transcode on its way from [source] to [outputs]: decoded frames through the trim
 * window, the filter graphs and the constant rate into the encoders, and copied packets through the
 * trim window into their streams. Closing it frees the graphs and what the rate holds.
 */
private class TranscodeRun(
    private val source: MediaSource,
    private val streams: TranscodeStreams,
    private val request: TranscodeRequest,
    private val video: VideoPlan?,
    private val outputs: TranscodeOutputs,
    private val progress: TranscodeProgressReport,
    /**
     * Checked before every encoded frame, because one input packet can make any number of them: a
     * gap that the constant rate fills, or a filter.
     */
    private val context: CoroutineContext,
    private val videoPacket: PacketHandle,
    private val audioPacket: PacketHandle,
    /** What [seekToStart] answered. */
    landed: Boolean,
) : AutoCloseable {

    private val device = outputs.device
    private val startMicros = request.startMicros
    private val endMicros = request.endMicros
    private val videoIndex = streams.video?.index

    // Built from what each stream declares and rebuilt whenever a frame's shape differs (see ShapedGraph).
    private var videoGraph: ShapedGraph<VideoShape>? = null
    private var deviceGraph: DeviceVideoGraph? = null
    private val audioGraphs = mutableMapOf<Int, ShapedGraph<AudioShape>>()

    /** The encoded streams that gave a packet, and those of them that also gave a frame (#372). */
    private val sent = mutableSetOf<Int>()
    private val decoded = mutableSetOf<Int>()

    /**
     * The video is written at the spec's constant rate: frames are dropped or repeated against the
     * input timeline, so a rate change keeps the duration. A decoder's frame durations hold; a
     * filter's may not.
     */
    private val videoRate = video?.let { ConstantFrameRate(checkNotNull(it.spec.frameRate), durationsHold = request.videoFilter == null) }

    /** Both bounds are relative to the start of the content (see [MediaSource.startTimeMicros]). */
    private val trim = TrimWindow(startMicros, endMicros, source.startTimeMicros)

    /** Each stream stops at its own end (#233). */
    private val cut = CutEnd(listOfNotNull(videoIndex) + streams.audio.map { it.index }, endMicros)
    private val leading = if (startMicros > 0L && outputs.videoCopy != null) LeadingPictures() else null
    private var videoFramesIn = 0
    private val copyTimes = CopyTimes(source)

    /** Holds a copied video stream from its keyframe on. Decoded video and what goes with it need no keyframe held. */
    private val fromFirstByte = if (landed || outputs.videoCopy == null) null else CopyFromFirstByte(videoIndex, startMicros, ::copy)

    fun openGraphs() {
        if (video?.filter != null && streams.video != null) {
            if (device != null) {
                deviceGraph = DeviceVideoGraph(video.filter, streams.video, device)
            } else {
                videoGraph = transcodeVideoGraph(video.filter, streams.video)
            }
        }
        // Re-encoded audio always runs through a graph, which converts to what the encoder
        // negotiated. The encoder cuts the blocks itself.
        streams.audio.forEach { stream ->
            outputs.audio[stream.index]?.let { audioGraphs[stream.index] = transcodeAudioGraph(request.audioFilter, stream, it) }
        }
    }

    /** Reads the source once, to its end or to the end of the trim window. */
    suspend fun pump() {
        source.demux(
            decode = listOfNotNull(streams.video?.takeIf { outputs.video != null }) + streams.audio.filter { it.index in outputs.audio },
            copy = (listOfNotNull(streams.video) + streams.audio + streams.subtitles + streams.copied)
                .filter { it.index in outputs.copies || it.index in outputs.subtitleConversions },
            hardwareVideo = request.videoDecoding == VideoDecoding.Hardware,
            onDecoding = { sent += it },
            onFrame = { received ->
                decoded += received.info.streamIndex
                if (device != null && streams.video != null) {
                    // Hardware frames pass by reference; a software one is uploaded (#273).
                    val frame = if (received.info.streamIndex == streams.video.index) {
                        DeviceFaults.maybeSoftware(received, videoFramesIn++)
                    } else received
                    onDevice(frame, device, streams.video.index, ::route)
                } else {
                    // The filter and the encoder read main memory (#273).
                    inMemory(received, ::route)
                }
            },
            onPacket = { packet, info ->
                val time = copyTimes.of(packet, info)
                fromFirstByte?.accept(packet, info, time) ?: copy(packet, info, time)
            },
        )
        fromFirstByte?.flush()
        requireDecoded()
    }

    /**
     * Fails when an encoded stream had packets and not one frame came out of them. Its damage was
     * skipped as the caller asked, but an output without the stream is not what anybody asked for,
     * and FFmpeg's command line fails there too (#372).
     */
    private fun requireDecoded() {
        val stream = (listOfNotNull(streams.video) + streams.audio).firstOrNull { it.index in sent && it.index !in decoded } ?: return
        throw FFmpegException(
            FFmpegError.InvalidData(
                FFmpegError.AVERROR_INVALIDDATA,
                "stream ${stream.index} (${stream.type.name.lowercase()}, ${stream.codec.name}) of the input has packets, " +
                    "but not one of them decodes",
            ),
        )
    }

    /** Drains the subtitle decoders, the filter graphs and the held video frame, then flushes the encoders. */
    fun finish() {
        outputs.subtitleConversions.values.forEach { it.finish(contentEndMicros()) }
        deviceGraph?.flush(::encodeVideo)
        videoGraph?.flush(::encodeVideo)
        audioGraphs.forEach { (index, graph) -> graph.flush { encodeAudio(index, it) } }
        videoRate?.finish(::encodeVideoTick)
        if (videoRate?.placedNone == true) throw unplacedPictures()
        outputs.video?.core?.finish(videoPacket)
        outputs.audio.values.forEach { it.finishAtClose(audioPacket) }
    }

    /** Where the content that this run reads ends on the input's own clock, or null when nothing says it. */
    private fun contentEndMicros(): Long? {
        val end = minOf(request.endMicros, source.durationMicros ?: Long.MAX_VALUE)
        return if (end == Long.MAX_VALUE) null else source.startTimeMicros + end
    }

    override fun close() {
        deviceGraph?.close()
        videoGraph?.close()
        audioGraphs.values.forEach { it.close() }
        videoRate?.close()
        fromFirstByte?.close()
    }

    /** A cover picture belongs to the whole content, so a cut keeps it and shows it from its start (#362). */
    private fun coverAtStart(frame: Frame): Frame = frame.use {
        it.copyAt(atOrAfter(source.startTimeMicros + startMicros, streams.video!!.timeBase), streams.video.timeBase)
    }

    /** Sends a decoded frame to its graph or encoder, or drops it outside the trim window. Closes [received]. */
    private fun route(received: Frame) {
        val isCover = streams.video?.disposition?.attachedPicture == true && received.info.streamIndex == videoIndex
        val frame = if (isCover && trim.startsBeforeStart(received)) coverAtStart(received) else received
        when {
            trim.isPastEnd(frame) -> {
                val index = frame.info.streamIndex
                frame.close()
                if (cut.passed(index)) throw StopDemux()
            }
            frame.info.streamIndex == videoIndex -> when {
                // Decode-discard up to the exact start.
                trim.startsBeforeStart(frame) -> frame.close()
                else -> deviceGraph?.feed(frame, ::encodeVideo)
                    ?: videoGraph?.feed(frame, ::encodeVideo)
                    ?: encodeVideo(frame)
            }
            frame.info.streamIndex in audioGraphs -> {
                // Cut to the sample: a block that straddles a bound keeps the part inside it. The
                // decoded block picks the graph (see ShapedGraph.feed).
                val decoded = frame.info
                val index = decoded.streamIndex
                val kept = trim.keptAudio(frame)
                if (kept !== frame) frame.close()
                if (kept != null) audioGraphs.getValue(index).feed(kept, { encodeAudio(index, it) }, shapeFrom = decoded)
            }
            else -> frame.close()
        }
    }

    /**
     * No trim check here. The trim applies once, to the decoded input in [route]; a filter that
     * moves time may put its frames past the end, and they still belong to the selection. The
     * context is checked here as well as per tick: the rate can drop every frame a filter makes, and
     * a filter that never stops making them is stopped only by this check.
     */
    private fun encodeVideo(frame: Frame) {
        frame.use {
            context.ensureActive()
            videoRate!!.push(it, ::encodeVideoTick)
        }
    }

    /** One output frame per tick of the spec's rate, each its own copy. */
    private fun encodeVideoTick(frame: Frame, tick: Long) {
        context.ensureActive()
        outputs.video!!.core.encode(videoPacket, frame.copyAt(tick, videoRate!!.tickBase))
        progress.tick()
    }

    private fun encodeAudio(index: Int, frame: Frame) {
        context.ensureActive()
        outputs.audio.getValue(index).encode(audioPacket, frame) { if (outputs.video == null) progress.tick() }
    }

    /**
     * Writes a copied packet: keyframe-snapped at the start (a copied video stream keeps everything
     * from the seek keyframe onwards, because dropping "before start" packets would break decode
     * until the next keyframe), pts-filtered for audio and subtitles, end-bounded.
     */
    private fun copy(packet: PacketHandle, info: StreamInfo, time: CopyTime) {
        // End detection gates on the decode time (monotonic in demux order); the time a picture shows
        // reorders around B-frames and would stop the demux early.
        val gateMicros = time.decodes
        val ptsMicros = time.shows
        val isVideoCopy = info.index == outputs.videoCopy?.sourceIndex
        when {
            gateMicros != UNKNOWN && gateMicros > endMicros -> if (cut.passed(info.index, gateMicros)) throw StopDemux()
            !isVideoCopy && startMicros > 0 && ptsMicros != UNKNOWN && ptsMicros < startMicros -> Unit
            // At a cut, the pictures no decoder can show from the keyframe it starts on.
            isVideoCopy && leading?.isLeading(info, packet.pts) == true -> Unit
            write(packet, info) -> if (ptsMicros != UNKNOWN) progress.noteCopied(ptsMicros)
        }
        if (progress.isCopyOnly) progress.tick()
    }

    /** Hands [packet] to what copies or converts its stream, and says whether anything does. */
    private fun write(packet: PacketHandle, info: StreamInfo): Boolean {
        val copy = outputs.copies[info.index]
        val conversion = outputs.subtitleConversions[info.index]
        copy?.writeCopyPacket(packet)
        conversion?.convert(packet)
        return copy != null || conversion != null
    }

    private companion object {
        const val UNKNOWN = CopyTime.UNKNOWN
    }
}
