package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.CoroutineContext
import kotlin.math.abs

/** The whole transcode, on the calling thread, handing its progress reports to [publish]. */
internal suspend fun transcodeHere(
    input: InputEnd,
    output: OutputEnd,
    request: TranscodeRequest,
    publish: ((TranscodeProgress) -> Unit)?,
) {
    requireTranscode(input, output, request)
    request.spec?.let { request.outputKeepsTurn = output.keepsTurnOf(it.codec) }
    if (request.passes == 1) {
        transcodeOnce(input, output, request, pass = null, publish)
        return
    }
    if (!input.reopensSafely) refuseTwoPasses(input)
    // The first pass measures the video and writes nothing (#442).
    val first = EncodePass.first()
    var measured = 0L
    val hasStatistics = transcodeOnce(input, nowhere(), request, first) { report ->
        measured = report.framesEncoded
        publish?.invoke(report.copy(fraction = report.fraction?.div(2)))
    }
    if (!hasStatistics) {
        transcodeOnce(input, output, request, pass = null, publish)
        return
    }
    transcodeOnce(
        input, output, request, first.second(),
        publish?.let { report ->
            { progress -> report(progress.copy(framesEncoded = measured + progress.framesEncoded, fraction = progress.fraction?.let { 0.5 + it / 2 })) }
        },
    )
}

private fun refuseTwoPasses(input: InputEnd): Nothing = throw FFmpegException(
    FFmpegError.InvalidArgument(0, "Two passes read the input twice, and ${input.name} can be read only once. Encode in one pass, or from a file."),
)

/** Refuses what no run can do, before the input is opened, so that it costs nothing. */
internal fun requireTranscode(input: InputEnd, output: OutputEnd, request: TranscodeRequest) {
    if (input.path != null && output.path != null) refuseSameFile(input.path, output.path)
    request.spec?.let { requireEncoderAbilities(it, request.passes, request.keyframesAtMicros.isNotEmpty(), platformHardwareHost()) }
}

/**
 * One reading of the input into [output]: the whole transcode, or one [pass] of two. Answers false when the pass has nothing
 * to measure: a cover picture is as long as the sound, which that pass does not read.
 */
private suspend fun transcodeOnce(
    input: InputEnd,
    output: OutputEnd,
    request: TranscodeRequest,
    pass: EncodePass?,
    publish: ((TranscodeProgress) -> Unit)?,
): Boolean {
    input.open().use { source ->
        if (pass != null && input.readsOnce(source)) refuseTwoPasses(input)
        source.corruptData = request.corruptData
        val measuring = pass != null && pass.statistics == null
        // Before the choice of the streams, which keeps what each of them is (#590).
        if (request.wantsAudio && !measuring) source.learnLateSound(source.streams, request.copiedSound(source), request.videoCopy)
        val streams = TranscodeStreams.of(source, request, input.name).let { if (measuring) it.videoOnly() else it }
        if (measuring && streams.video?.disposition?.attachedPicture == true) return false
        // Before the seek and the peek, so a profile the device lacks costs no decode (#274).
        request.spec?.let { DeviceEncoders.requireProfile(codecLookups.encoderFor(it.codec, it.encoder), it) }
        val landed = seekToStart(source, input.name, listOf(request to streams))

        // The pictures stay on the device only when VideoToolbox both decodes and encodes them (#273).
        val device = deviceFramePlan(request.videoDecoding, streams.video, request.spec, streams.video?.let { orientedFilter(request.videoFilter, request.orientation, it) })
            // No filter of the device turns a picture.
            ?.takeUnless { request.turnsPictures(streams.video!!) }?.let { format ->
            openTranscodeFrames(format, streams.video!!.video!!.width, streams.video.video!!.height)
        }
        try {
            writeTranscode(input, source, output, request, streams, landed, device, pass, readOf(source, request.endMicros), publish)
        } finally {
            // After the sink's close, which drains the encoder of the frames it holds. The pool is
            // closed already when the encoder refused its frames.
            device?.close()
        }
    }
    return true
}

/**
 * Writes [streams] of [source], which [read] gives, into [output] as [request] says.
 *
 * @param landed what [seekToStart] answered.
 * @param device where the pictures stay, or null for main memory.
 */
internal suspend fun writeTranscode(
    input: InputEnd,
    source: MediaSource,
    output: OutputEnd,
    request: TranscodeRequest,
    streams: TranscodeStreams,
    landed: Boolean,
    device: DeviceFrames?,
    pass: EncodePass?,
    read: MediaRead,
    publish: ((TranscodeProgress) -> Unit)?,
    shared: SharedStream? = null,
) {
    // What the source declares and the specs leave open: the picture from the first frame the
    // encoder will receive, the sound from its stream.
    val video = if (request.spec == null) null else videoPlan(input, source, streams.video!!, request, device).let { plan ->
        if (request.turnsPictures(streams.video)) plan.turnedUpright(streams.video) else plan
    }
    val audioSpecs = request.audioSpec?.let { spec ->
        val encoder = codecLookups.encoderFor(spec)
        val takes = spec.takesOf(encoder, audioEncoderTakes(encoder))
        streams.audio.filter { it.audio != null }.associate { it.index to spec.completed(it.audio, takes) }
    }.orEmpty()

    suspend fun write(sink: MediaSink) {
        sink.waitsForPictures = true
        sink.waitsForCopiedPictures = request.startMicros > 0
        val encoded = setOfNotNull(MediaType.Video.takeIf { request.spec != null }, MediaType.Audio.takeIf { audioSpecs.isNotEmpty() })
        sink.setMetadata(carriedFileTags(source.metadata, request.metadata, encoded, isCut = request.endMicros != Long.MAX_VALUE))
        sink.carryTimecode(source, startsInside = request.startMicros > 0, request.metadata, source.cutLengthMicros(request.startMicros, request.endMicros))
        // Placed when the header is written, against the origin the copied or encoded media takes.
        sink.setSourceChapters(SourceChapters.of(source, request.startMicros, request.endMicros))
        sink.partStartMicros = source.partStartMicros(request.startMicros)
        TranscodeOutputs.open(sink, source, streams, request, video?.spec, audioSpecs, device, pass).use { outputs ->
            outputs.video?.core?.placeKeyframes(request.keyframesAtMicros)
            val framePath = if (outputs.device != null) VideoFramePath.Device else VideoFramePath.Memory
            val progress = TranscodeProgressReport(
                outputs, request.startMicros, InputProgress.of(source, listOfNotNull(streams.video) + streams.audio, request.startMicros, request.endMicros), framePath,
                skipped = source::corruptDataSkipped, publish,
            )
            withPacket { videoPacket ->
                withPacket { audioPacket ->
                    TranscodeRun(
                        source, read, input.name, streams, request, video, outputs, progress, currentCoroutineContext(), videoPacket, audioPacket, landed,
                    ).use { run ->
                        run.openGraphs()
                        run.pump()
                        run.finish()
                        // The copied packets a short source still holds go out here. A source
                        // that yields no frames at all never reaches the drain loop that
                        // would write the header, and the call would return with no file.
                        // Others may still write into a shared one, so its end does this.
                        if (shared == null) sink.finishCopies()
                        progress.tick(ended = true)
                    }
                }
            }
        }
        // The encoders are the sink's: its close, which useForRun runs next, drains each one
        // and then frees it. Closing them here first made that drain skip them, so a
        // cancelled or failed transcode lost what they held (#202).
    }
    if (shared == null) output.open(input.interrupt).useForRun { write(it) } else write(shared.open(input.interrupt))
}

/** Takes the pictures and the sound of a clip that would go into the encoders. Both frames stay the caller's. */
internal class ClipTap(
    /** Gets a picture and its tick from the start of the clip. */
    val onPicture: (Frame, Long) -> Unit,
    /** Gets a block of sound in [JoinedSound.FORMAT] and its first sample from the start of the clip, which can be negative. */
    val onSound: (Frame, Long) -> Unit,
)

/** Decodes and filters one clip of a join into [tap], for the encoders of [outputs]. */
internal suspend fun readClip(
    input: InputEnd,
    source: MediaSource,
    request: TranscodeRequest,
    streams: TranscodeStreams,
    plan: VideoPlan?,
    outputs: TranscodeOutputs,
    tap: ClipTap,
    publish: ((TranscodeProgress) -> Unit)?,
) {
    val landed = seekToStart(source, input.name, listOf(request to streams))
    val progress = TranscodeProgressReport(
        outputs, request.startMicros, InputProgress.of(source, listOfNotNull(streams.video) + streams.audio, request.startMicros, request.endMicros),
        VideoFramePath.Memory, skipped = source::corruptDataSkipped, publish,
    )
    withPacket { packet ->
        TranscodeRun(source, readOf(source, request.endMicros), input.name, streams, request, plan, outputs, progress, currentCoroutineContext(), packet, packet, landed, tap).use { run ->
            run.openGraphs()
            run.pump()
            run.finish()
        }
    }
}

/** An output for the pass that only measures. Matroska takes the packets of any codec, and nothing keeps them. */
private fun nowhere(): OutputEnd = OutputEnd(path = null, opener = { MediaSink.open(Nowhere(seekable = true), "matroska", emptyMap()) })

/** Answers whether the read starts at the keyframe of the cut, and not at the first byte (#362) or a little before (#584). */
internal suspend fun seekToStart(source: MediaSource, inputName: String, runs: List<Pair<TranscodeRequest, TranscodeStreams>>): Boolean {
    val startMicros = runs.first().first.startMicros
    if (startMicros <= 0) return true
    val copiesVideo = runs.any { (request, _) -> request.videoCopy }
    // Most lossy sound starts too quiet unless it is decoded from a little before the cut (#584).
    val preroll = runs.filter { (request, _) -> request.audioSpec != null }
        .maxOfOrNull { (_, streams) -> streams.audio.maxOfOrNull { it.audio?.seekPrerollMicros ?: 0L } ?: 0L } ?: 0L
    val video = runs.firstNotNullOfOrNull { (_, streams) -> streams.video }
    val copied = listOfNotNull(video)
    // Each picture track has its keyframes in other places, so every copy looks for its own.
    if (copiesVideo && runs.mapNotNull { (_, streams) -> streams.video?.index }.distinct().size > 1) {
        source.seekToCut(startMicros, inputName, copied, aimMicros = 0L)
        return false
    }
    // The read stands at the start already, and a seek there can land behind the first packet.
    if (!copiesVideo && startMicros <= preroll) return true
    return if (copiesVideo && preroll > 0L) {
        // The keyframe that the seek lands on can then be one too early, so the copy looks for its own, as it does
        // in a stream that is read from the first byte.
        source.seekToCut(startMicros, inputName, copied, (startMicros - preroll).coerceAtLeast(0L))
        false
    } else if (copiesVideo) {
        // A copied video stream deliberately keeps EVERY packet from the landing keyframe onwards,
        // so seeking extra-early would put that pre-roll in the output as real content. Take the
        // exact keyframe seek and its documented keyframe snap.
        source.seekToCut(startMicros, inputName, copied) != null
    } else if (video == null && runs.any { (request, _) -> request.audioCopy }) {
        source.seekToCut(startMicros, inputName, runs.flatMap { (_, streams) -> streams.audio }, (startMicros - preroll).coerceAtLeast(0L)) != null
    } else {
        // Decoding paths discard forward to the exact start, so landing early is free. Landing late
        // (which indexless containers do) would silently cut content the caller asked for. Copied
        // audio and subtitles alongside a decoded video stream are unaffected: the beforeStart gate
        // drops their pre-roll.
        source.seekForDecode(startMicros, inputName, video, preroll)
    }
}

/**
 * The media of one transcode on its way from [source] to [outputs]: decoded frames through the trim
 * window, the filter graphs and the constant rate into the encoders, and copied packets through the
 * trim window into their streams. Closing it frees the graphs and what the rate holds.
 */
private class TranscodeRun(
    private val source: MediaSource,
    private val read: MediaRead,
    inputName: String,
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
    /** Takes what would go into the encoders, which then only say what they take. For a clip of a join. */
    private val tap: ClipTap? = null,
) : AutoCloseable {

    private val device = outputs.device
    private val startMicros = request.startMicros
    private val endMicros = request.endMicros
    private val videoIndex = streams.video?.index

    // Built from what each stream declares and rebuilt whenever a frame's shape differs (see ShapedGraph).
    private var videoGraph: ShapedGraph<VideoShape>? = null
    private var deviceGraph: DeviceVideoGraph? = null
    private val audioGraphs = mutableMapOf<Int, ShapedGraph<AudioShape>>()

    /** What puts the decoded blocks of each encoded sound stream on their samples. */
    private val soundTimes = mutableMapOf<Int, DecodedSoundTimeline>()

    /** What keeps each encoded sound of an RTSP input with the pictures. A join puts its sound on samples of its own. */
    private val catchUps = mutableMapOf<Int, SoundCatchUp>()
    private val catchesUp = tap == null && streams.video != null && source.correctsItsClock

    /** The encoded streams that gave a packet that has to decode, and those of them that also gave a frame (#372). */
    private val sent = mutableSetOf<Int>()
    private val decoded = mutableSetOf<Int>()

    /** Those that gave a packet from before the cut that need not decode, and where the first sound that was read starts. */
    private val excused = mutableSetOf<Int>()
    private var soundFromMicros: Long? = null

    /** Whether a packet of pictures came that can belong to the cut: one that does not end before it, or that states no time at all. */
    private var hasPictures = false

    /** Where the times of the caller's filters start on the clock of the file. */
    private val filterZero = source.startTimeMicros + request.filterStartMicros
    private val pictureClock = streams.video?.takeIf { request.videoFilter != null }?.let { FilterTimeline.of(filterZero, it.timeBase) }
    private val soundClocks = mutableMapOf<Int, FilterTimeline?>()

    /** Where the pictures count from on the input's clock: a cut has its first tick at its start (#587). */
    private val clockZero = if (startMicros > 0L || tap != null) source.startTimeMicros + startMicros else 0L

    /** A cover picture stays for the whole sound, so its end is where the sound of the cut ends (#588). */
    private val isCoverFilm = video != null && streams.video?.disposition?.attachedPicture == true
    private var soundEndMicros: Long? = null
    private val filteredSamples = mutableMapOf<Int, Long>()

    /**
     * The video is written at the spec's constant rate: frames are dropped or repeated against the
     * input timeline, so a rate change keeps the duration. A decoder's frame durations hold; a
     * filter's may not.
     */
    private val videoRate = video?.let {
        ConstantFrameRate(
            checkNotNull(it.spec.frameRate), durationsHold = request.videoFilter == null,
            startsAtMicros = clockZero.takeIf { startMicros > 0L || tap != null }, inputUnit = streams.video?.timeBase,
            // A filter can move the pictures behind the end of the input. A length that FFmpeg guessed is none.
            statedEnd = { source.durationMicros?.takeIf { request.videoFilter == null && source.durationOrigin == DurationOrigin.Header }?.plus(source.startTimeMicros) },
        )
    }

    /** Both bounds are relative to the start of the content (see [MediaSource.startTimeMicros]). */
    private val trim = TrimWindow(startMicros, endMicros, source.startTimeMicros)

    /** Each stream stops at its own end (#233). */
    private val cut = CutEnd.of(source, listOfNotNull(streams.video) + streams.audio, endMicros)
    private var videoFramesIn = 0

    /** The picture on screen where the cut starts, for a video stream that is encoded again. */
    private val shownAtStart = video?.spec?.takeIf { startMicros > 0L }?.let { spec ->
        ShownAtStart(startMicros, checkNotNull(spec.frameRate).inverse, clockZero, ::atStart, trim)
    }

    /** The encoded streams whose filters gave all they have, as `trim` does. */
    private val filtered = mutableSetOf<Int>()

    /** The first picture past the end of the cut, and whether the read stopped there. */
    private var pastEnd: FrameInfo? = null
    private var stoppedAtEnd = false

    /** Whether the input goes on past the end of the cut, so the last picture before it is still on screen there. */
    private val goesOn: Boolean get() = stoppedAtEnd || cut.isPassed

    /** Whether a filter moved the pictures in time, so the end of the cut says nothing of its output. */
    private val filterTimes = FilterTimes()
    private val copyTimes = CopyTimes(source)
    private val soundSays = LatestSoundHeaders()
    private val layouts = source.soundLayouts ?: LatestSoundLayouts()

    /** The streams of which a decoder got a packet, and those of which the output did. */
    private val begunDecoding = HashSet<Int>()
    private val copiedSound = HashSet<Int>()
    private val soundWithoutTimes = SoundWithoutTimes(copyTimes)

    /** Holds a copied video stream from its keyframe on. Decoded video and what goes with it need no keyframe held. */
    private val selected = listOfNotNull(streams.video) + streams.audio + streams.subtitles + streams.copied
    private val reach = CutReach.of(source, selected, startMicros, inputName, endMicros)
    private val untilReached = if (landed && outputs.videoCopy != null) HeldUntilReached(reach, ::copy) else null
    private val evenEnd = streams.video?.takeIf { outputs.videoCopy != null && endMicros != Long.MAX_VALUE && !it.disposition.attachedPicture }
        ?.let { EvenEnd(it, endMicros, ::writeCopied) }
    private val fromFirstByte = if (landed || outputs.videoCopy == null) null else CopyFromFirstByte(listOfNotNull(videoIndex), startMicros, ::copy)

    init {
        if (startMicros > 0L) outputs.videoCopy?.startsAtCut()
        if (tap == null) outputs.video?.core?.clockZeroMicros = clockZero
    }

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
            outputs.audio[stream.index]?.let { audioGraphs[stream.index] = transcodeAudioGraph(request.audioFilter, stream, it, if (tap == null) it.sampleFormat else JoinedSound.FORMAT) }
        }
    }

    /** Reads the source once, to its end or to the end of the trim window. */
    suspend fun pump() {
        read(
            /* decode = */ listOfNotNull(streams.video?.takeIf { outputs.video != null }) + streams.audio.filter { it.index in outputs.audio },
            /* copy = */ (listOfNotNull(streams.video) + streams.audio + streams.subtitles + streams.copied)
                .filter { it.index in outputs.copies || it.index in outputs.subtitleConversions },
            /* how = */ DecodeOptions(request.videoDecoding, threadCount = request.threadCount, hardwareDevice = request.hardwareDevice),
            /* onDecoding = */ ::noteSent,
            /* onFrame = */ { received ->
                val info = received.info
                decoded += info.streamIndex
                if (info.hasPts) {
                    progress.noteRead(info.streamIndex, trim.relativeMicros(info))
                    if (info.type == MediaType.Audio) noteSoundFrom(trim.relativeMicros(info))
                    cut.note(info.streamIndex, trim.relativeMicros(info))
                    selected.firstOrNull { it.index == info.streamIndex }?.let { reach.note(it, trim.relativeMicros(info), lengthOf(info)) }
                    // No other packet has to follow the copied pictures that are held, so the decoded sound lets them go too.
                    if (reach.isReached) untilReached?.open()
                    fromFirstByte?.pass(trim.relativeMicros(info))
                }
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
            /* onPacket = */ { packet, info ->
                val time = copyTimes.of(packet, info)
                if (startMicros > 0) soundWithoutTimes.accept(packet, info, time, ::take) else take(packet, info, time)
            },
        )
        if (!stoppedAtEnd) soundWithoutTimes.finish(::take)
        requireDecoded()
        // One stream far behind the end can stop the read before the others say that they have nothing in the cut either.
        if (!goesOn || shownAtStart?.isKeeping != true) reach.requireReached()
        try {
            fromFirstByte?.flush()
        } catch (_: StopDemux) {
            // The input ended past the end of its cut.
        }
        untilReached?.open()
        evenEnd?.finish()
    }

    private fun noteSoundFrom(micros: Long) {
        soundFromMicros = minOf(soundFromMicros ?: micros, micros)
    }

    private fun take(packet: PacketHandle, info: StreamInfo, time: CopyTime) {
        if (info.type == MediaType.Audio && time.shows != UNKNOWN) noteSoundFrom(time.shows)
        progress.noteRead(info.index, time.decodes)
        cut.note(info.index, time.decodes)
        soundSays.remind(packet, info)
        if (info.index !in copiedSound) layouts.note(packet, info)
        reach.note(info, time.shows, packet.lastsMicros(info))
        (fromFirstByte?.accept(packet, info, time) ?: untilReached?.accept(packet, info, time)) ?: copy(packet, info, time)
    }

    private fun lengthOf(info: FrameInfo): Long =
        if (info.type == MediaType.Audio && info.sampleRate > 0) info.sampleCount * 1_000_000L / info.sampleRate
        else rescaleQ(info.duration, info.timeBase, Rational.Microseconds)

    /**
     * Notes that [packet] goes to the decoder of [stream], with its time in the file. One from before the cut that comes without its
     * keyframe need not decode: in an MPEG-TS the last pictures of a clip lie at the end of a longer song, and a seek into the song
     * finds the very last one.
     */
    private fun noteSent(packet: PacketHandle, stream: StreamInfo) {
        if (begunDecoding.add(stream.index)) layouts.complete(packet, stream)
        val at = if (packet.pts != FrameInfo.NOPTS) packet.pts else packet.dts
        val isBefore = startMicros > 0L && at != FrameInfo.NOPTS &&
            source.toRelativeMicros(at, stream.timeBase) + packet.lastsMicros(stream) <= startMicros
        if (stream.index == videoIndex && !isBefore) hasPictures = true
        if (packet.isKeyframe || !isBefore || packet.pts == FrameInfo.NOPTS) sent += stream.index else excused += stream.index
    }

    /** Whether the sound of the cut starts late, so the seek landed behind its start and not among the last pictures alone. */
    private fun missesItsSound(): Boolean = (soundFromMicros ?: Long.MAX_VALUE) > startMicros + LATE_SOUND_MICROS

    /**
     * Fails when an encoded stream had packets that have to decode, or damaged ones, and not one frame came out of them. Its damage
     * was skipped as the caller asked, but an output without the stream is not what anybody asked for,
     * and FFmpeg's command line fails there too (#372).
     */
    private fun requireDecoded() {
        val owed = sent + source.refusedStreams + if (excused.isNotEmpty() && missesItsSound()) excused else emptySet()
        val stream = (listOfNotNull(streams.video) + streams.audio).firstOrNull { it.index in owed && it.index !in decoded } ?: return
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
        if (pastEnd == null) shownAtStart?.showLast(untilEnd = goesOn, ::feedVideo)
        deviceGraph?.flush(::encodeVideo)
        videoGraph?.flush(::encodeVideo)
        audioGraphs.forEach { (index, graph) -> graph.flush { encodeAudio(index, it) } }
        videoRate?.finish(rateEnd(), ::encodeVideoTick)
        if (videoRate?.placedNone == true) throw unplacedPictures()
        if (tap != null) return
        outputs.video?.core?.finish(videoPacket)
        outputs.audio.values.forEach { it.finishAtClose(audioPacket) }
    }

    /** Ends the read: what is still to come lies past the end of the cut. */
    private fun stop(): Nothing {
        stoppedAtEnd = true
        throw StopDemux(drainsDecoders = cut.isWaiting)
    }

    /** Ends the read when no stream has more to give: the filters of [index] have ended, and nothing is copied. */
    private fun filtersEnded(index: Int) {
        if (outputs.copies.isEmpty() && outputs.subtitleConversions.isEmpty() && filtered.add(index) && cut.passed(index)) throw StopDemux(drainsDecoders = cut.isWaiting)
    }

    /** Where the last picture of the cut ends, or null when the input ends it or a filter moved it. */
    private fun rateEnd(): RateEnd? =
        if (isCoverFilm) soundEndMicros?.let { RateEnd(source.startTimeMicros + it, next = null, lasts = true) }
        else if (endMicros == Long.MAX_VALUE || filterTimes.moved) null
        else RateEnd(source.startTimeMicros + endMicros, pastEnd, lasts = goesOn)

    /** Notes that the sound of the output reaches [micros] from the start of the content. A cover film goes on as far. */
    private fun noteSound(micros: Long) {
        if (!isCoverFilm || micros <= (soundEndMicros ?: startMicros)) return
        soundEndMicros = micros
        videoRate!!.fillUntil(source.startTimeMicros + micros, ::encodeVideoTick)
    }

    /** Where the content that this run reads ends on the input's own clock, or null when nothing says it. */
    private fun contentEndMicros(): Long? = source.contentEndMicros(request.endMicros)

    override fun close() {
        deviceGraph?.close()
        videoGraph?.close()
        audioGraphs.values.forEach { it.close() }
        videoRate?.close()
        evenEnd?.close()
        fromFirstByte?.close()
        untilReached?.close()
        soundWithoutTimes.close()
        shownAtStart?.close()
    }

    /** A copy of [frame] that shows from the start of the cut, or up to one unit of its time base before it. */
    private fun atStart(frame: Frame): Frame {
        val start = source.startTimeMicros + startMicros
        val timeBase = streams.video!!.timeBase
        val nearest = rescaleQ(start, Rational.Microseconds, timeBase)
        return frame.copyAt(if (rescaleQ(nearest, timeBase, Rational.Microseconds) > start) nearest - 1 else nearest, timeBase)
    }

    /** The decoded sound of [received] on its samples, or null when it comes too late to be heard. Takes [received]. */
    private fun placeSound(received: Frame): Frame? {
        val index = received.info.streamIndex
        val frame = soundTimes.getOrPut(index) { DecodedSoundTimeline() }.place(received)
        if (!catchesUp) return frame
        val encoder = outputs.audio.getValue(index)
        return catchUps.getOrPut(index) { SoundCatchUp(encoder.frameSize * 1_000_000L / encoder.sampleRate) }.place(frame)
    }

    /** Sends a decoded frame to its graph or encoder, or drops it outside the trim window. Closes [received]. */
    private fun route(received: Frame) {
        val isCover = streams.video?.disposition?.attachedPicture == true && received.info.streamIndex == videoIndex
        // A cover picture belongs to the whole content, so a cut keeps it and shows it from its start (#362).
        val frame = when {
            isCover && trim.startsBeforeStart(received) -> received.use(::atStart)
            // Counted from the first decoded block, so before the cut leaves any out.
            received.info.streamIndex in audioGraphs -> placeSound(received) ?: return
            else -> received
        }
        when {
            trim.isPastEnd(frame) -> {
                val info = frame.info
                frame.close()
                if (info.streamIndex == videoIndex && pastEnd == null) {
                    shownAtStart?.show(info, ::feedVideo)
                    pastEnd = info
                }
                if (cut.passed(info.streamIndex, trim.relativeMicros(info))) stop()
            }
            frame.info.streamIndex == videoIndex -> when {
                // Decode-discard up to the exact start. While no packet of the cut came, a picture without a time is from before it too.
                trim.startsBeforeStart(frame) || !frame.info.hasPts && !hasPictures -> frame.use { shownAtStart?.keep(it) }
                else -> {
                    val info = frame.info
                    try {
                        shownAtStart?.show(info, ::feedVideo)
                    } catch (failure: Throwable) {
                        frame.close()
                        throw failure
                    }
                    feedVideo(frame)
                    if (videoGraph?.hasEnded == true || deviceGraph?.hasEnded == true) filtersEnded(info.streamIndex)
                }
            }
            frame.info.streamIndex in audioGraphs -> {
                // Cut to the sample: a block that straddles a bound keeps the part inside it. The
                // decoded block picks the graph (see ShapedGraph.feed).
                val decoded = frame.info
                val index = decoded.streamIndex
                val kept = trim.keptAudio(frame)
                if (kept !== frame) frame.close()
                if (kept != null) {
                    if (request.audioFilter == null && decoded.hasPts && decoded.sampleRate > 0) {
                        try {
                            noteSound(minOf(endMicros, trim.relativeMicros(decoded) + decoded.sampleCount * 1_000_000L / decoded.sampleRate))
                        } catch (failure: Throwable) {
                            // The cover that goes on beside the sound did not encode.
                            kept.close()
                            throw failure
                        }
                    }
                    val graph = audioGraphs.getValue(index)
                    val clock = if (request.audioFilter == null || !kept.info.hasPts) null
                    else soundClocks.getOrPut(index) { FilterTimeline.of(filterZero, kept.info.timeBase) }
                    graph.feed(clock?.enter(kept) ?: kept, { encodeAudio(index, it) }, shapeFrom = decoded)
                    if (graph.hasEnded) filtersEnded(index)
                }
            }
            else -> frame.close()
        }
    }

    /** Sends a picture of the cut to its filter, or to the constant rate. Closes [received]. */
    private fun feedVideo(received: Frame) {
        filterTimes.fed(received.info)
        val frame = pictureClock?.enter(received) ?: received
        deviceGraph?.feed(frame, ::encodeVideo)
            ?: videoGraph?.feed(frame, ::encodeVideo)
            ?: encodeVideo(frame)
    }

    /**
     * No trim check here. The trim applies once, to the decoded input in [route]; a filter that
     * moves time may put its frames past the end, and they still belong to the selection. The
     * context is checked here as well as per tick: the rate can drop every frame a filter makes, and
     * a filter that never stops making them is stopped only by this check.
     */
    private fun encodeVideo(filtered: Frame) {
        val frame = pictureClock?.leave(filtered) ?: filtered
        frame.use {
            context.ensureActive()
            filterTimes.came(it.info)
            videoRate!!.push(it, ::encodeVideoTick)
        }
    }

    /** One output frame per tick of the spec's rate, each its own copy. */
    private fun encodeVideoTick(frame: Frame, tick: Long) {
        context.ensureActive()
        if (tap != null) tap.onPicture(frame, tick) else outputs.video!!.core.encode(videoPacket, frame.copyAt(tick, videoRate!!.tickBase))
        progress.tick()
    }

    private fun encodeAudio(index: Int, filtered: Frame) {
        // The copied streams beside it are on the clock of the file.
        val frame = soundClocks[index]?.leave(filtered, Rational(1, filtered.info.sampleRate.coerceAtLeast(1))) ?: filtered
        context.ensureActive()
        // A filter such as atempo changes how long the sound is, so what comes out of it counts.
        if (isCoverFilm && request.audioFilter != null) {
            val seconds = Rational(1, frame.info.sampleRate.coerceAtLeast(1))
            val samples = (filteredSamples[index] ?: 0L) + frame.info.sampleCount
            filteredSamples[index] = samples
            noteSound(startMicros + rescaleQ(samples, seconds, Rational.Microseconds))
        }
        if (tap != null) {
            frame.use { tap.onSound(it, rescaleQ(it.info.pts, it.info.timeBase, Rational(1, it.info.sampleRate)) - rescaleQ(clockZero, Rational.Microseconds, Rational(1, it.info.sampleRate))) }
            if (outputs.video == null) progress.tick()
            return
        }
        outputs.audio.getValue(index).encode(audioPacket, frame, context::ensureActive) { if (outputs.video == null) progress.tick() }
    }

    private fun writeCopied(packet: PacketHandle, info: StreamInfo, time: CopyTime) {
        if (copiedSound.add(info.index)) layouts.complete(packet, info)
        packet.endGapAt(endMicros, time.shows, info)
        // Read before the write, which moves the packet to the clock of the output.
        val lasts = packet.lastsMicros(info)
        if (write(packet, info) && time.shows != UNKNOWN) {
            progress.noteCopied(time.shows)
            if (info.type == MediaType.Audio) noteSound(minOf(endMicros, time.shows + lasts.coerceAtLeast(0L)))
        }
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
            gateMicros != UNKNOWN && gateMicros >= endMicros && !(isVideoCopy && evenEnd?.holds(packet) == true) -> {
                // Before the stop, which can come from this very packet.
                if (isVideoCopy) evenEnd?.finish()
                if (cut.passed(info.index, gateMicros)) stop()
            }
            !isVideoCopy && startMicros > 0 && ptsMicros != UNKNOWN && ptsMicros < startMicros -> Unit
            isVideoCopy && evenEnd != null -> evenEnd.accept(packet, time)
            else -> writeCopied(packet, info, time)
        }
        if (progress.isCopyOnly) progress.tick()
    }

    /** Hands [packet] to what copies or converts its stream, and says whether the output gets it. */
    private fun write(packet: PacketHandle, info: StreamInfo): Boolean {
        val copy = outputs.copies[info.index]
        val conversion = outputs.subtitleConversions[info.index]
        conversion?.convert(packet)
        return copy?.writeCopyPacket(packet) ?: (conversion != null)
    }

    private companion object {
        const val UNKNOWN = CopyTime.UNKNOWN

        /** A seek by the sound lands before the cut, or a few packets behind its start. */
        const val LATE_SOUND_MICROS = 1_000_000L
    }
}

/** Compares the pictures that go into a filter with those that come out, by the times of the first and the last. */
private class FilterTimes {
    private var firstIn = FrameInfo.NOPTS
    private var lastIn = FrameInfo.NOPTS
    private var firstOut = FrameInfo.NOPTS
    private var lastOut = FrameInfo.NOPTS

    fun fed(info: FrameInfo) {
        val time = micros(info)
        if (firstIn == FrameInfo.NOPTS) firstIn = time
        if (time != FrameInfo.NOPTS) lastIn = time
    }

    fun came(info: FrameInfo) {
        val time = micros(info)
        if (firstOut == FrameInfo.NOPTS) firstOut = time
        if (time != FrameInfo.NOPTS) lastOut = time
    }

    /** True when the filter gave its first or its last picture another time than it had. A millisecond is rounding. */
    val moved: Boolean get() = abs(firstIn - firstOut) > ROUNDING_MICROS || abs(lastIn - lastOut) > ROUNDING_MICROS

    private fun micros(info: FrameInfo): Long =
        if (info.hasPts) rescaleQ(info.pts, info.timeBase, Rational.Microseconds) else FrameInfo.NOPTS

    private companion object {
        const val ROUNDING_MICROS = 1_000L
    }
}
