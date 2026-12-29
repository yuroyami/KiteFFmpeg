package io.github.yuroyami.kiteffmpeg

/** The encoded pictures of both ends, each on the time base of the source, and the headers that the output needs for them. FFmpeg holds them, outside of the heap. */
private class MadeParts : AutoCloseable {
    val head = mutableListOf<PacketHandle>()
    val tail = mutableListOf<PacketHandle>()

    /** The headers at the start of the output, or null when those of the source stay. */
    var headers: ByteArray? = null

    /** The headers for the pictures of [tail]. */
    var lastHeaders: ByteArray? = null

    override fun close() {
        for (part in listOf(head, tail)) {
            part.forEach(PacketHandle::free)
            part.clear()
        }
    }
}

/**
 * One [Remuxer.cut] (#553). It reads the packets around both ends, encodes the pictures that a copy cannot hold, and makes sure that they
 * fit. Only then it opens the output, and copies as a remux does, with the encoded pictures in the place of the source's own.
 */
@OptIn(KiteFFmpegLowLevelApi::class)
internal class ExactCut(
    private val source: MediaSource,
    private val input: InputEnd,
    private val asked: RemuxInput,
    private val output: OutputEnd,
    private val options: CutOptions,
    private val publish: ((RemuxProgress) -> Unit)?,
    /** How many bytes of encoded pictures wait for the output at most. */
    private val heldBytes: Long = HELD_BYTES,
) {
    var leftOut: List<LeftOutStream> = emptyList()
        private set

    private val startMicros = asked.startMicros
    private val endMicros = asked.endMicros

    /** The part of the work that the last report stated. */
    private var encoded = 0.0

    suspend fun run(): CutResult {
        val movingPictures = source.countMovingPictures(asked.streamIndices)
        val choice = RemuxChoice.of(source, input.name, asked.streamIndices, replacesTimecode = movingPictures > 1 || startMicros > 0 || options.metadata.timecodeText != null)
        val streams = RemuxStreams.of(listOf(choice), output)
        leftOut = streams.leftOut
        val selected = streams.copied.map { it.stream }
        val video = selected.leadingPicture
        val plan = if (video == null) null else refusing {
            if (movingPictures > 1) throw PartsDiffer("the cut has $movingPictures streams of moving pictures, whose keyframes lie apart. Name one in streamIndices")
            if (!source.isSeekable) throw PartsDiffer("the input cannot seek, and a cut reads the pictures around its ends more than once")
            source.fillTimes()
            source.planCut(video, input.name, startMicros, endMicros, selected.filter { it.type == MediaType.Audio }).also {
                // The file itself may start with any keyframe, and the output is no worse then.
                if (it.keyframeBytes != null && it.keyframe != null && it.keyframe.micros > 0) requireStart(video, it.keyframeBytes, it.headers)
            }
        }
        val made = if (video == null || plan == null || !plan.encodes) MadeParts() else makeParts(video, plan)
        if (plan != null && plan.statesHeaders) {
            made.headers = made.headers ?: plan.headers
            made.lastHeaders = made.lastHeaders ?: plan.lastHeaders
        }
        return made.use { copy(selected, video, plan, it) }
    }

    /** Gives a [PartsDiffer] of [block], which no encoder can help, the type that a caller sees. */
    private inline fun <T> refusing(block: () -> T): T = try {
        block()
    } catch (refusal: PartsDiffer) {
        throw refused(listOf(refusal.reason))
    }

    private fun refused(reasons: List<String>): FFmpegException =
        FFmpegException(FFmpegError.CutRefused("The cut of ${input.name} cannot be exact without encoding all of it: ${reasons.joinToString("; ")}", reasons))

    /** Encodes both ends with the first encoder whose pictures fit. */
    private suspend fun makeParts(video: StreamInfo, plan: CutPlan): MadeParts {
        val picture = checkNotNull(video.video)
        val level = refusing {
            if (picture.dolbyVision != null) throw PartsDiffer("the source has Dolby Vision, which an encoder does not make")
            if (picture.fieldOrder.isInterlaced) throw PartsDiffer("the source holds fields")
            if (picture.hasAlpha) throw PartsDiffer("the source has transparent pictures")
            if (picture.crop != null) throw PartsDiffer("the container of the source crops the pictures")
            fittingFor(video, plan).level
        }
        val refusals = mutableListOf<String>()
        var failure: FFmpegException? = null
        for (spec in attempts(video, picture, plan, level)) {
            val fitting = fittingFor(video, plan)
            val name = checkNotNull(spec.encoder).name
            val parts = MadeParts()
            var isMade = false
            try {
                encode(video, spec, fitting, plan, parts, isHead = true)
                encode(video, spec, fitting, plan, parts, isHead = false)
                parts.headers = fitting.headers
                parts.lastHeaders = plan.lastHeaders?.let(fitting::with)
                isMade = true
                return parts
            } catch (refusal: PartsDiffer) {
                val reason = "$name: ${refusal.reason}"
                if (reason !in refusals) refusals += reason
            } catch (refusal: FFmpegException) {
                // Another encoder helps with none of these.
                if (refusal.error is FFmpegError.InvalidData || refusal.error is FFmpegError.Interrupted || refusal.error is FFmpegError.CutRefused) throw refusal
                failure = refusal
            } finally {
                if (!isMade) parts.close()
            }
        }
        if (refusals.isNotEmpty()) throw refused(refusals)
        val last = checkNotNull(failure)
        if (last.error is FFmpegError.EncoderNotFound || last.error is FFmpegError.EncoderUnavailable) throw last
        throw FFmpegException(FFmpegError.EncoderUnavailable(last.code, "No ${video.codec.name} encoder opened for the pictures of the cut: ${last.error.message}", listOfNotNull(options.encoder)), last)
    }

    private fun fittingFor(video: StreamInfo, plan: CutPlan): PartFitting =
        partFitting(video, plan.keyframeBytes, plan.lastKeyframeBytes, plan.headers, plan.lastHeaders)

    /** The encoders to try, with what makes their pictures more like those of the source. */
    private fun attempts(video: StreamInfo, picture: VideoStreamInfo, plan: CutPlan, level: Int?): List<VideoEncoderSpec> {
        val named = options.encoder
        val encoders = when {
            named != null -> listOf(EncoderCandidate(named))
            else -> encoderCandidates(platformHardwareHost(), video.codec).ifEmpty { listOf(EncoderCandidate(EncoderId(codecLookups.encoderFor(video.codec, null)))) }
        }
        val isTen = picture.pixelFormat == PixelFormat.Yuv420p10le
        val formats = if (isTen) listOf(PixelFormat.P010le, picture.pixelFormat) else listOf(picture.pixelFormat)
        val base = VideoEncoderSpec(
            codec = video.codec,
            width = picture.width,
            height = picture.height,
            frameRate = source.withStream(video) { it.guessedFrameRate }?.takeIf { it.num > 0 && it.den > 0 && it.num / it.den < 1_000 } ?: video.frameRateOr25,
            bitrateBps = options.bitrateBps ?: ((plan.bitrateBps ?: video.bitrateBps ?: 0L) * 2).coerceAtLeast(LEAST_BITRATE),
            keyframeIntervalFrames = maxOf(plan.head.size, plan.tail.size) + 1,
            color = picture.color.withoutGuesses(),
            sampleAspectRatio = picture.sampleAspectRatio.takeIf { it.num > 0 && it.den > 0 },
        )
        return encoders.flatMap { candidate ->
            val own = when {
                candidate.encoder.name.endsWith("_videotoolbox") -> mapOf("allow_sw" to "1")
                else -> emptyMap()
            } + candidate.options
            val inOrder = if (video.codec == CodecId.Vp9) emptyMap() else mapOf("bf" to "0")
            // An encoder that does not know one of these picks its own, which is looked at afterwards.
            val wishes = if (video.codec == CodecId.H264) h264Wishes(video, level) else listOf(emptyMap())
            formats.flatMap { format -> wishes.map { base.copy(pixelFormat = format, encoder = candidate.encoder, options = own + inOrder + it) } }
        }
    }

    /** What asks an encoder for no more than the decoder of the source has to do, the closest first. */
    private fun h264Wishes(video: StreamInfo, stated: Int?): List<Map<String, String>> {
        val profiles = when (video.codecProfile?.and(0xFF)) {
            66 -> listOf(mapOf("profile" to "constrained_baseline"), mapOf("profile" to "baseline"))
            77 -> listOf(mapOf("profile" to "main"))
            else -> listOf(emptyMap())
        }
        val level = if (stated == null || stated < 10) emptyMap() else mapOf("level" to "${stated / 10}.${stated % 10}")
        // One reference is within what every source allows.
        val near = mapOf("refs" to "1")
        return (profiles.map { it + level + near } + profiles + listOf(level + near, near, emptyMap())).distinct()
    }

    /** Encodes one end into [parts], and fits each packet as it comes, so that an encoder which does not fit is found out at its first one. */
    private suspend fun encode(video: StreamInfo, spec: VideoEncoderSpec, fitting: PartFitting, plan: CutPlan, parts: MadeParts, isHead: Boolean) {
        val pictures = if (isHead) plan.head else plan.tail
        if (pictures.isEmpty()) return
        val made = if (isHead) parts.head else parts.tail
        val held = parts.head.sumOf { it.size.toLong() }
        var bytes = 0L
        val rate = checkNotNull(spec.frameRate)
        val tick = Rational(rate.den, rate.num)
        PacketEncoder.open(spec).use { encoder ->
            fitting.begin(encoder.stream.codecExtradata, opensOutput = isHead)
            var last = Long.MIN_VALUE
            fun take(packets: List<Packet>) {
                try {
                    for (packet in packets) {
                        // The packets come in the order of the pictures, or the encoder reorders them.
                        if (packet.pts <= last) throw PartsDiffer("the encoder reorders its pictures")
                        last = packet.pts
                        val number = made.size
                        if (number == pictures.size) throw PartsDiffer("the encoder makes more pictures than it gets")
                        val picture = pictures[number]
                        val pts = if (isHead && number == 0) plan.firstPts else picture.pts
                        val next = pictures.getOrNull(number + 1)?.pts ?: plan.keyframe?.pts.takeIf { isHead } ?: plan.until ?: (picture.pts + plan.step)
                        val fitted = fitting.fit(packet.withHandle { it.bytes() }, packet.isKeyframe)
                        bytes += fitted.size
                        if (held + bytes > heldBytes) throw refused(listOf(tooLong(plan, isHead)))
                        val ready = allocatePacket()
                        made += ready
                        ready.fill(
                            fitted, pts,
                            // The copied pictures behind the head decode earlier than they show, and so do these.
                            dts = if (isHead) pts - plan.delay else pts,
                            lasts = (next - pts).coerceAtLeast(1L), isKeyframe = packet.isKeyframe,
                        )
                        reportEncoded(plan, parts.head.size + parts.tail.size)
                    }
                } finally {
                    packets.forEach(Packet::close)
                }
            }
            var number = 0L
            source.decodePictures(video, input.name, pictures) { frame ->
                // The encoder counts whole pictures of its rate. Their own times come back from the packets of the source.
                val counted = frame.use { it.copyAt(number++, tick) }
                take(encoder.encode(counted))
            }
            take(encoder.finish())
        }
        if (made.size != pictures.size) throw PartsDiffer("the encoder makes ${made.size} pictures of ${pictures.size}")
        if (!made[0].isKeyframe) throw PartsDiffer("the encoder does not start with a keyframe")
        if (isHead && plan.keyframe != null) {
            val last = made.last()
            last.fill(fitting.beforeCopy(last.bytes()), last.pts, last.dts, last.duration, last.isKeyframe)
        }
    }

    /** Makes the packet one with [bytes]. A new payload resets everything else in it. */
    private fun PacketHandle.fill(bytes: ByteArray, pts: Long, dts: Long, lasts: Long, isKeyframe: Boolean) {
        check0(setData(bytes), "an encoded picture")
        this.pts = pts
        this.dts = dts
        duration = lasts
        setKeyframe(isKeyframe)
    }

    /** Why the encoded pictures do not fit into the memory that they may take. */
    private fun tooLong(plan: CutPlan, isHead: Boolean): String {
        fun seconds(micros: Long) = (micros + 500_000) / 1_000_000
        val limit = "the encoded pictures take more than ${heldBytes / 1_000_000} MB"
        if (!isHead) return "the last pictures of the cut need some from after it, and $limit"
        val keyframe = plan.keyframe ?: return "no keyframe lies in the ${seconds(plan.head.last().micros - startMicros)} seconds of the cut, and $limit"
        return "the next keyframe is ${seconds(keyframe.micros - startMicros)} seconds away, and $limit"
    }

    /** How much of the whole work the encode is, or null when nothing states how long the cut is. */
    private fun encodedShare(plan: CutPlan): Double? {
        if (!plan.encodes) return 0.0
        val end = minOf(endMicros, source.durationMicros ?: Long.MAX_VALUE)
        if (end == Long.MAX_VALUE) return null
        val pictures = (plan.head.size + plan.tail.size).toDouble()
        val copied = ((end - startMicros) / plan.stepMicros.coerceAtLeast(1L) - pictures).coerceAtLeast(0.0)
        return pictures / (pictures + copied / COPIES_IN_AN_ENCODE)
    }

    private fun reportEncoded(plan: CutPlan, made: Int) {
        if (publish == null || made % PICTURES_IN_A_REPORT != 0) return
        val done = encodedShare(plan)?.let { it * made / (plan.head.size + plan.tail.size) }
        // The next encoder starts again.
        if (done != null && done <= encoded) return
        encoded = done ?: 0.0
        publish(RemuxProgress(packetsWritten = 0L, outputMicros = 0L, fraction = done, corruptDataSkipped = source.corruptDataSkipped))
    }

    private suspend fun copy(selected: List<StreamInfo>, video: StreamInfo?, plan: CutPlan?, made: MadeParts): CutResult {
        val aim = (selected.soundStartsAt(startMicros, isAlone = true) ?: startMicros).coerceAtLeast(0L)
        suspend fun land() = source.seekToCut(startMicros, input.name, selected, aimMicros = aim)
        val landing = land()
        var copied = 0L
        output.open(input.interrupt).useForRun { sink ->
            sink.setMetadata(carriedFileTags(source.metadata, options.metadata, encoded = emptySet(), isCut = endMicros != Long.MAX_VALUE))
            sink.carryTimecode(source, startsInside = startMicros > 0, options.metadata, source.cutLengthMicros(startMicros, endMicros))
            sink.setSourceChapters(SourceChapters.of(source, startMicros, endMicros))
            sink.holdsCoversAlone = selected.all { it.disposition.attachedPicture }
            val copies = selected.associate { it.index to sink.addCopyStream(source, it) }
            made.headers?.let { copies.getValue(checkNotNull(video).index).describe(it) }
            copies.values.forEach(CopyStream::startsAtCut)
            copies.values.forEach(CopyStream::holdsAPart)
            val report = RemuxReport(listOf(source))
            val times = CopyTimes(source)
            val share = plan?.let(::encodedShare) ?: 0.0
            lateinit var copy: InputCopy
            copy = InputCopy(
                source, selected, startMicros, endMicros, copies.mapValues { it.value::writeCopyPacket },
                source.withEarlierTexts(landing, startMicros, selected, ::land), report,
                // The pictures start on the time, so what is over by then has nothing to go with.
                trimsBefore = if (video == null) aim else startMicros,
                reach = CutReach.of(source, selected, startMicros, input.name, endMicros),
                afterWrite = reporting(report, publish) { copy.fraction?.let { share + (1 - share) * it } },
            )
            copy.use {
                val pictures = if (video == null || plan == null) null else CutPictures(video, plan, made, endMicros, times, copy::accept)
                SoundWithoutTimes(times).use { sound ->
                    source.demux(
                        decode = emptyList(),
                        copy = selected,
                        onFrame = { it.close() },  // unreachable: nothing decodes
                        onPacket = { packet, info ->
                            val time = times.of(packet, info)
                            if (pictures != null && info.index == video?.index) {
                                pictures.accept(packet, time)
                            } else if (pictures?.admits(time.decodes) != false) {
                                sound.accept(packet, info, time, copy::accept)
                            }
                        },
                    )
                    try {
                        sound.finish(copy::accept)
                        pictures?.finish()
                    } catch (_: StopDemux) {
                        // What is left lies past the end.
                    }
                }
                copy.finish()
                copied = pictures?.copied ?: 0L
            }
            // The packets a short source still holds go out here.
            sink.finishCopies()
            publish?.invoke(report.at(1.0))
            leftOut = leftOut.withTimecodes(sink.leftOutTimecodes)
        }
        return CutResult((made.head.size + made.tail.size).toLong(), copied)
    }

    private companion object {
        /** A still picture needs few bits, and an encoder that gets none makes a bad keyframe. */
        const val LEAST_BITRATE = 200_000L

        /** Half a minute of 60 Mbit/s, which is what a phone records in 4K. */
        const val HELD_BYTES = 256_000_000L

        const val PICTURES_IN_A_REPORT = 10

        /** About how many pictures are copied in the time that one takes to decode and encode. */
        const val COPIES_IN_AN_ENCODE = 50.0
    }
}

/** Puts the encoded pictures in the place of the source's own, in the order they decode. [write] gets each packet, valid only during the call. */
private class CutPictures(
    private val video: StreamInfo,
    private val plan: CutPlan,
    private val made: MadeParts,
    private val endMicros: Long,
    private val times: CopyTimes,
    private val write: (PacketHandle, StreamInfo, CopyTime) -> Unit,
) {
    private var nextOfHead = 0
    private var nextOfTail = 0

    /** Whether the copied keyframe came, and whether the first picture behind the copy did. */
    private var hasStarted = false
    private var hasStopped = false

    /** How many pictures of the source went out. */
    var copied = 0L
        private set

    /** Whether nothing of the source's pictures is needed any more. */
    private val isDone: Boolean get() = hasStopped || plan.keyframe == null

    /** Answers whether a packet of another stream that decodes at [micros] is still wanted, once the encoded pictures before it are written. */
    fun admits(micros: Long): Boolean {
        writeUntil(micros)
        // The end of the sound would end the read, and the pictures can lie behind it in the file.
        return isDone || micros == CopyTime.UNKNOWN || micros < endMicros
    }

    /** Takes a picture of the source, and copies it or leaves it out. */
    fun accept(packet: PacketHandle, time: CopyTime) {
        val keyframe = plan.keyframe
        if (keyframe != null && !hasStarted && packet.isKeyframe && packet.pts == keyframe.pts) {
            writeHead { true }
            hasStarted = true
        }
        if (hasStarted && plan.stop != null && packet.pts == plan.stop.pts) hasStopped = true
        if (keyframe != null && hasStarted && !hasStopped) {
            // The pictures that show before the keyframe are encoded.
            if (packet.pts >= keyframe.pts) copy(packet, keyframe)
            return
        }
        writeUntil(time.decodes)
        // This says that the pictures are past the end.
        if (isDone && packet.dts != FrameInfo.NOPTS && time.decodes >= endMicros) write(packet, video, time)
    }

    private fun copy(packet: PacketHandle, keyframe: SourcePicture) {
        val isHidden = packet.isHidden(video)
        val until = plan.until.takeIf { packet.pts == plan.last?.pts && !isHidden }
        if (copied == 0L && plan.head.isEmpty()) {
            // Both times move, because MP4 and MOV place the picture by the distance between them.
            if (packet.dts != FrameInfo.NOPTS) packet.dts = minOf(packet.dts + plan.firstPts - packet.pts, plan.nextDts - 1).coerceAtLeast(packet.dts)
            packet.pts = plan.firstPts
        }
        if (until != null) packet.duration = (until - packet.pts).coerceAtLeast(1L)
        // Matroska does not say when the first pictures behind a seek decode, and the encoded ones before them do.
        if (packet.dts == FrameInfo.NOPTS) packet.dts = minOf(packet.pts, keyframe.pts - plan.delay + copied * plan.step)
        if (!isHidden) copied++
        if (plan.statesHeaders) keepSets(packet)
        write(packet, video, times.of(packet, video))
    }

    /** Lets the headers that a copied [packet] states have the sets of the encoded pictures too. One output then has one description for both. */
    private fun keepSets(packet: PacketHandle) {
        val stated = packet.statedHeaders ?: return
        val whole = when {
            stated.contentEquals(plan.headers) -> made.headers
            stated.contentEquals(plan.lastHeaders) -> made.lastHeaders
            else -> null
        }
        if (whole != null && !whole.contentEquals(stated)) state(packet, whole)
    }

    private fun state(packet: PacketHandle, headers: ByteArray): Unit = check0(packet.setHeaders(headers), "the headers of both parts")

    private fun writeUntil(micros: Long) {
        fun isDue(picture: PacketHandle): Boolean = micros != CopyTime.UNKNOWN && decodesAt(picture.dts) <= micros
        // The first one goes before everything, because the sound waits for it to know where it starts itself.
        writeHead { nextOfHead == 0 || isDue(it) }
        if (hasStopped) writeTail(::isDue)
    }

    private fun decodesAt(dts: Long): Long = withPacket { packet ->
        packet.pts = dts
        packet.dts = dts
        times.of(packet, video).decodes
    }

    private inline fun writeHead(isDue: (PacketHandle) -> Boolean) {
        while (nextOfHead < made.head.size && isDue(made.head[nextOfHead])) write(made.head[nextOfHead++], made.headers)
    }

    private inline fun writeTail(isDue: (PacketHandle) -> Boolean) {
        while (nextOfTail < made.tail.size && isDue(made.tail[nextOfTail])) write(made.tail[nextOfTail++], made.lastHeaders)
    }

    private fun write(picture: PacketHandle, headers: ByteArray?) {
        picture.setStreamIndex(video.index)
        if (plan.statesHeaders && picture.isKeyframe && headers != null) state(picture, headers)
        write(picture, video, times.of(picture, video))
        // Its bytes are done with. The packet itself goes with the rest.
        picture.clear()
    }

    /** Writes what is left at the end of the input. */
    fun finish() {
        writeHead { true }
        writeTail { true }
    }
}
