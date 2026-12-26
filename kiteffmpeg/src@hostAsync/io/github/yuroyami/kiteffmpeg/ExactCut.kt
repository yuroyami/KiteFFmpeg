package io.github.yuroyami.kiteffmpeg

/** One encoded picture on the time base of the source, ready for the output. */
private class MadePicture(val bytes: ByteArray, val pts: Long, val dts: Long, val lasts: Long, val isKeyframe: Boolean)

/** The encoded pictures of both ends, and the headers that the output needs for them. */
private class MadeParts(val head: List<MadePicture>, val tail: List<MadePicture>, val headers: ByteArray?)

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
) {
    var leftOut: List<LeftOutStream> = emptyList()
        private set

    private val startMicros = asked.startMicros
    private val endMicros = asked.endMicros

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
            source.planCut(video, input.name, startMicros, endMicros).also {
                // The file itself may start with any keyframe, and the output is no worse then.
                if (it.keyframeBytes != null && it.keyframe != null && it.keyframe.micros > 0) requireStart(video, it.keyframeBytes)
            }
        }
        val made = if (video == null || plan == null || !plan.encodes) MadeParts(emptyList(), emptyList(), null) else makeParts(video, plan)
        return copy(selected, video, plan, made)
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
            partFitting(video, plan.keyframeBytes, plan.lastKeyframeBytes).level
        }
        val refusals = mutableListOf<String>()
        var failure: FFmpegException? = null
        for (spec in attempts(video, picture, plan, level)) {
            val fitting = partFitting(video, plan.keyframeBytes, plan.lastKeyframeBytes)
            val name = checkNotNull(spec.encoder).name
            try {
                val head = encode(video, spec, fitting, plan, plan.head, isHead = true)
                val tail = encode(video, spec, fitting, plan, plan.tail, isHead = false)
                return MadeParts(head, tail, fitting.headers)
            } catch (refusal: PartsDiffer) {
                val reason = "$name: ${refusal.reason}"
                if (reason !in refusals) refusals += reason
            } catch (refusal: FFmpegException) {
                if (refusal.error is FFmpegError.InvalidData || refusal.error is FFmpegError.Interrupted) throw refusal
                failure = refusal
            }
        }
        if (refusals.isNotEmpty()) throw refused(refusals)
        val last = checkNotNull(failure)
        if (last.error is FFmpegError.EncoderNotFound || last.error is FFmpegError.EncoderUnavailable) throw last
        throw FFmpegException(FFmpegError.EncoderUnavailable(last.code, "No ${video.codec.name} encoder opened for the pictures of the cut: ${last.error.message}", listOfNotNull(options.encoder)), last)
    }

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

    /** Encodes [pictures], and fits each packet as it comes, so that an encoder which does not fit is found out at its first one. */
    private suspend fun encode(video: StreamInfo, spec: VideoEncoderSpec, fitting: PartFitting, plan: CutPlan, pictures: List<SourcePicture>, isHead: Boolean): List<MadePicture> {
        if (pictures.isEmpty()) return emptyList()
        val made = mutableListOf<MadePicture>()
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
                        val next = pictures.getOrNull(number + 1)?.pts ?: plan.keyframe?.pts.takeIf { isHead } ?: (picture.pts + plan.step)
                        made += MadePicture(
                            fitting.fit(packet.withHandle { it.bytes() }, packet.isKeyframe), pts,
                            // The copied pictures behind the head decode earlier than they show, and so do these.
                            dts = if (isHead) pts - plan.delay else pts,
                            lasts = (next - pts).coerceAtLeast(1L), isKeyframe = packet.isKeyframe,
                        )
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
            val end = made.removeAt(made.lastIndex)
            made += MadePicture(fitting.beforeCopy(end.bytes), end.pts, end.dts, end.lasts, end.isKeyframe)
        }
        return made
    }

    private suspend fun copy(selected: List<StreamInfo>, video: StreamInfo?, plan: CutPlan?, made: MadeParts): CutResult {
        val aim = (selected.soundStartsAt(startMicros, isAlone = true) ?: startMicros).coerceAtLeast(0L)
        val landed = source.seekToCut(startMicros, input.name, selected, aimMicros = aim)
        var copied = 0L
        output.open(input.interrupt).useForRun { sink ->
            sink.setMetadata(carriedFileTags(source.metadata, options.metadata, encoded = emptySet(), isCut = endMicros != Long.MAX_VALUE))
            sink.carryTimecode(source, startsInside = startMicros > 0, options.metadata)
            sink.setSourceChapters(SourceChapters.of(source, startMicros, endMicros))
            val copies = selected.associate { it.index to sink.addCopyStream(source, it) }
            if (made.headers != null) check0(copies.getValue(checkNotNull(video).index).stream.setCodecHeaders(made.headers), "the headers of both parts")
            copies.values.forEach(CopyStream::startsAtCut)
            copies.values.forEach(CopyStream::holdsAPart)
            val report = RemuxReport(listOf(source))
            val times = CopyTimes(source)
            lateinit var copy: InputCopy
            copy = InputCopy(
                source, selected, startMicros, endMicros, copies.mapValues { it.value::writeCopyPacket }, landed, report,
                // The pictures start on the time, so what is over by then has nothing to go with.
                trimsBefore = if (video == null) aim else startMicros,
                reach = CutReach.of(source, selected, startMicros, input.name),
                afterWrite = reporting(report, publish) { copy.fraction },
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
        }
        return CutResult((made.head.size + made.tail.size).toLong(), copied)
    }

    private companion object {
        /** A still picture needs few bits, and an encoder that gets none makes a bad keyframe. */
        const val LEAST_BITRATE = 200_000L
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
        if (copied == 0L && plan.head.isEmpty()) {
            // Both times move, because MP4 and MOV place the picture by the distance between them.
            if (packet.dts != FrameInfo.NOPTS) packet.dts = minOf(packet.dts + plan.firstPts - packet.pts, plan.nextDts - 1).coerceAtLeast(packet.dts)
            packet.pts = plan.firstPts
        }
        // Matroska does not say when the first pictures behind a seek decode, and the encoded ones before them do.
        if (packet.dts == FrameInfo.NOPTS) packet.dts = minOf(packet.pts, keyframe.pts - plan.delay + copied * plan.step)
        copied++
        write(packet, video, times.of(packet, video))
    }

    private fun writeUntil(micros: Long) {
        fun isDue(picture: MadePicture): Boolean = micros != CopyTime.UNKNOWN && decodesAt(picture.dts) <= micros
        // The first one goes before everything, because the sound waits for it to know where it starts itself.
        writeHead { nextOfHead == 0 || isDue(it) }
        if (hasStopped) writeTail(::isDue)
    }

    private fun decodesAt(dts: Long): Long = withPacket { packet ->
        packet.pts = dts
        packet.dts = dts
        times.of(packet, video).decodes
    }

    private inline fun writeHead(isDue: (MadePicture) -> Boolean) {
        while (nextOfHead < made.head.size && isDue(made.head[nextOfHead])) write(made.head[nextOfHead++])
    }

    private inline fun writeTail(isDue: (MadePicture) -> Boolean) {
        while (nextOfTail < made.tail.size && isDue(made.tail[nextOfTail])) write(made.tail[nextOfTail++])
    }

    private fun write(picture: MadePicture): Unit = withPacket { packet ->
        check0(packet.setData(picture.bytes), "an encoded picture")
        packet.pts = picture.pts
        packet.dts = picture.dts
        packet.duration = picture.lasts
        packet.setStreamIndex(video.index)
        packet.setKeyframe(picture.isKeyframe)
        write(packet, video, times.of(packet, video))
    }

    /** Writes what is left at the end of the input. */
    fun finish() {
        writeHead { true }
        writeTail { true }
    }
}
