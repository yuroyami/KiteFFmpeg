package io.github.yuroyami.kiteffmpeg

public actual class CopyStream internal constructor(
    private val sink: MediaSink,
    internal val stream: MuxerStream,
    internal val sourceTimeBase: Rational,
    internal val sourceIndex: Int,
    /** This stream's place in the sink's origin. */
    internal val lane: Int,
    /** The source's sample rate for audio, which counts the samples a packet skips, else 0. */
    private val sampleRate: Int,
    /** For a video stream, what gives its packets times when they state none (#362). */
    private val untimed: UntimedPictures? = null,
    /** True for a cover picture, which shows for the whole output. It says nothing of where that starts, because FFmpeg gives it a time after a seek alone. */
    private val isCover: Boolean = false,
    /** True for the pictures of the chapters of a film, which FFmpeg marks as covers too. Each has a time of its own. */
    private val isTimedCover: Boolean = false,
    /** What the muxer asks of decode times: see [MuxerBackend.dtsStep]. */
    dtsStep: Int,
    /** How far the times of this stream's source are moved to count on the clock of the sink's first source (#356). */
    private var placedMicros: Long = 0L,
    /** Whether the copy waits for the stream's first keyframe (#395). Packets an encoder made here need none. */
    private val startsOnKeyframe: Boolean = true,
    /** For sound that is counted, what states the samples of a packet when the codec's rule does not (#433). */
    private val soundParser: PacketParser? = null,
    private val type: MediaType,
    /** True for a stream that the caller described, whose packets must then have its time base (#530). */
    private val described: Boolean = false,
    /** Whether sound is placed by counting its samples (#154). A join counts them always. */
    countsSamples: Boolean = AudioCopyTimeline.counts(sourceTimeBase, sampleRate),
    /** How long a picture shows whose packet does not say it, in microseconds, or 0. */
    private val pictureMicros: Long = 0L,
    /** The clip before this one in the same stream of the output, whose times these follow (#529). */
    private val before: CopyStream? = null,
    /** How many pictures at most show after one that decodes later. */
    private val videoDelay: Int = 0,
    /** For FLAC that a join writes into a FLAC file, what numbers its frames (#596). */
    private var flac: FlacFrames? = null,
    /** The headers of FLAC that goes from its stream into a FLAC file. */
    private val flacHeaders: ByteArray? = null,
    /** True for AAC whose packets carry headers that the output does not take, and that FFmpeg leaves in here (#570). */
    private val takesAdtsOff: Boolean = false,
    /** What the caller put on the packets, before everything else here (#552). */
    private val filters: PacketFilters? = null,
    /** What packs the pictures as the output does: those of a joined clip as the first clip does (#598), and those with headers of their own. */
    private val repacking: Repacking? = null,
    /** The headers that the output has for this stream. */
    private val headers: ByteArray? = null,
    /** The stream as its container describes it, whose headers the first packet can replace, or null when they stay. */
    private val facts: StreamInfo? = null,
    /** What follows the headers of sound that needs the right ones. The clips of a join share it. */
    internal val sound: SoundHeaders? = null,
    /** True for a cover that the output holds as a file, so that its packets have nowhere to go. */
    private val isAttached: Boolean = false,
    /** When the stream starts, on the clock of its source. */
    private val startMicros: Long = 0L,
    /** What refuses the packets that need a key. */
    private val locked: LockedPackets? = null,
) {
    private val streamIndex = stream.index
    private var baseTs = FrameInfo.NOPTS

    /** True once an audio stream's first timed packet has said where it starts to show. */
    private var audioStarted = false

    private val growing: GrowingDts = before?.growing?.also(GrowingDts::startClip) ?: GrowingDts(dtsStep)

    /** What numbers the frames of the clip after this one. */
    internal val flacFrames: FlacFrames? get() = flac

    /** When the first picture of a clip that follows another one shows, and how many of its pictures did not say when they decode. */
    private var firstShown = FrameInfo.NOPTS
    private var unstatedDts = 0

    /** Copied audio from a clock that cannot state every sample is placed by counting them (#154). */
    private val timeline = if (countsSamples) {
        AudioCopyTimeline(sourceTimeBase, sampleRate).also { it.end = before?.soundEnd ?: 0L }
    } else {
        null
    }

    /** Where the sound that this stream wrote ends, in samples from the start of the output. */
    internal val soundEnd: Long get() = timeline?.end ?: 0L

    private var shownUntil = before?.endMicros ?: 0L

    /** Where what this stream wrote ends, in microseconds from the start of the output. */
    internal val endMicros: Long
        get() = if (timeline == null) shownUntil else rescaleQ(timeline.end, Rational(1, sampleRate), Rational.Microseconds)

    /**
     * Places a clip that follows another one, before its first packet: [micros] moves its times, and its
     * sound starts at the sample [soundAt] when that is given (#529).
     */
    internal fun place(micros: Long, soundAt: Long?) {
        placedMicros = micros
        timeline?.startsAt = soundAt
    }

    private val writer = HeldPacketWriter(::writeRebased)

    public actual val adjustedTimestamps: Long get() = growing.moved

    /**
     * Write one demuxed packet through to the muxer: rebase timestamps so the output starts
     * at ~0 (matters for trimmed copies, since players choke on a stream starting at 95s), then
     * rescale from the source stream's time-base onto whatever the output muxer chose.
     * `av_interleaved_write_frame` takes ownership of the payload; the packet comes back blank.
     */
    @Throws(FFmpegException::class, IllegalStateException::class)
    @KiteFFmpegLowLevelApi
    public actual fun write(packet: Packet) {
        requireCopiedStream(packet, sourceIndex)
        if (described) requirePacketTimeBase(packet, sourceTimeBase)
        // A copy, for the reason the expect declaration gives: av_interleaved_write_frame takes
        // ownership of the payload and the rebase rewrites the stream index and the timestamps.
        packet.copy().use { owned -> owned.withHandle { val _ = writeCopyPacket(it) } }
    }

    /** True once a packet went in, which every later one follows. */
    private var started = !startsOnKeyframe

    private var isFirst = true

    /** Whether packets were left out and no keyframe followed them. */
    internal var lacksKeyframe = false
        private set

    /** Leaves out the pictures of a cut that show before the keyframe it starts on, or null when the copy starts with its stream. */
    private var leading: LeadingPictures? = null

    /**
     * Says that the packets which only prime the decoder are not in the output, before its header. Matroska would have its
     * players leave out as much of the sound that is there. The headers of Opus state it too, and stay as they are.
     */
    internal fun leavesPriming(codec: CodecId) {
        if (type == MediaType.Audio && codec != CodecId.Opus) check0(stream.setInitialPadding(0), "the priming of the sound")
    }

    /** Says that this copy starts inside its stream, so the pictures before its keyframe are not there (#153). */
    internal fun startsAtCut() {
        if (type == MediaType.Video && leading == null) leading = LeadingPictures()
    }

    /** Says that the output holds only a part of the stream, so the headers of a FLAC file have to be made anew. */
    internal fun holdsAPart() {
        if (flac == null && flacHeaders != null) flac = FlacFrames(flacHeaders)
    }

    /** True once a packet went to the muxer that does not say when it shows. */
    internal var lacksTimes = false
        private set

    /**
     * Writes [packet], or holds it, and answers whether the output gets it. Packets before the
     * stream's first keyframe are left out, as `ffmpeg -c copy` does, before the origin of the output
     * hears of them, because no decoder can show them (#395).
     */
    // Under the mux lock from start to end: the stream belongs to the muxer that close frees.
    internal fun writeCopyPacket(packet: PacketHandle): Boolean = sink.withMuxLockOpen {
        locked?.refuse(packet)
        if (filters == null) return@withMuxLockOpen writeFiltered(packet)
        var isWritten = false
        filters.feed(packet) { if (writeFiltered(it)) isWritten = true }
        isWritten
    }

    /** [writeCopyPacket] of a packet that went through the filters. */
    private fun writeFiltered(packet: PacketHandle): Boolean {
        if (isAttached) return true
        if (!started) {
            if (!packet.isKeyframe) {
                startsAtCut()
                lacksKeyframe = true
                return false
            }
            started = true
            lacksKeyframe = false
        }
        if (isFirst) {
            isFirst = false
            // Behind a seek of the caller.
            if (packet.pts != FrameInfo.NOPTS && rescaleQ(packet.pts, sourceTimeBase, Rational.Microseconds) - startMicros > PART_MICROS) holdsAPart()
        }
        if (leading?.isLeading(packet.pts) == true) return false
        if (untimed == null || !untimed.take(packet, ::deliver)) deliver(packet)
        return true
    }

    /** Writes what the filters hold and the pictures still held for their order, before the sink's trailer. Under the mux lock. */
    internal fun finish() {
        filters?.finish { val _ = writeFiltered(it) }
        untimed?.finish(::deliver)
    }

    /** Frees what this stream holds. Under the mux lock. */
    internal fun release() {
        locked?.close()
        filters?.close()
        untimed?.close()
        soundParser?.close()
    }

    /**
     * How many samples [packet] holds, or 0 when nothing says. FFmpeg's rule for the codec needs no
     * look inside. A FLAC or a Vorbis stream changes its block size, so its packets are read.
     */
    internal fun samplesIn(packet: PacketHandle): Int {
        val fixed = stream.audioSamplesIn(packet.size)
        return if (fixed > 0) fixed else soundParser?.read(packet)?.samples ?: 0
    }

    /** Writes [packet], or holds it for the origin. Under the mux lock. */
    private fun deliver(packet: PacketHandle) {
        if (takesAdtsOff && !describesAdts) describeAdts(packet)
        if (!isStartDescribed) describeStart(packet)
        // The pictures of a stream without times get theirs only here.
        if (untimed?.counts == true && leading?.isLeading(packet.pts) == true) return
        if (sink.isOriginSettled) {
            writeRebased(packet)
        } else {
            // Until the origin is decided the packet waits, as a reference of its own, because
            // the caller's packet is reused once this returns (#153).
            val shown = shownMicros(packet)
            val decoded = decodedMicros(packet)
            val held = packet.reference()
            // The sink owns it from here, written or freed, even when deciding the origin fails.
            sink.holdPacket(writer, lane, held, shown, decoded)
        }
    }

    /**
     * When [packet] starts to show, in microseconds, as FFmpeg reads a stream's start. Audio does
     * not reorder, so it shows from its first packet plus the samples FFmpeg marks to be skipped
     * there, which hide an encoder's priming and cover the packets a demuxer reads before an MP4
     * edit list starts, so later packets add nothing. A picture shows from its presentation time,
     * unless FFmpeg marks it as discarded. A cover says nothing.
     */
    private fun shownMicros(packet: PacketHandle): Long {
        if (isCover) return OutputOrigin.NOTHING
        val pts = packet.pts
        val time = if (pts != FrameInfo.NOPTS) pts else packet.dts
        if (time == FrameInfo.NOPTS) return OutputOrigin.NOTHING
        if (sampleRate > 0) {
            if (audioStarted) return OutputOrigin.NOTHING
            audioStarted = true
            return audioShownMicros(time, sourceTimeBase, packet.skippedAtStart, sampleRate) + placedMicros
        }
        if (packet.isDiscard) return OutputOrigin.NOTHING
        return rescaleQ(time, sourceTimeBase, Rational.Microseconds) + placedMicros
    }

    /** When [packet] decodes, in microseconds, or nothing when no time says. */
    private fun decodedMicros(packet: PacketHandle): Long {
        if (isCover) return OutputOrigin.NOTHING
        val dts = packet.dts
        val time = if (dts != FrameInfo.NOPTS) dts else packet.pts
        return if (time == FrameInfo.NOPTS) OutputOrigin.NOTHING else rescaleQ(time, sourceTimeBase, Rational.Microseconds) + placedMicros
    }

    /**
     * Rebases [packet] on the sink's SHARED origin, so the relative offset between copied and
     * encoded streams survives, rescales it and writes it.
     */
    private fun writeRebased(packet: PacketHandle) {
        flac?.let { numberFrame(it, packet) }
        val pts = packet.pts
        val dts = packet.dts
        if (baseTs == FrameInfo.NOPTS) {
            baseTs = rescaleQ(sink.originMicros - placedMicros, Rational.Microseconds, sourceTimeBase)
        }
        // Before the stream time base is read below, because avformat_write_header may rewrite it.
        sink.ensureHeaderWritten()
        packet.setStreamIndex(streamIndex)
        val outputTimeBase = stream.timeBase
        val timeline = timeline
        val position = timeline?.place(
            time = if (pts != FrameInfo.NOPTS) pts else dts,
            skipSamples = packet.skippedAtStart,
            frameSamples = samplesIn(packet),
            duration = packet.duration,
            originMicros = sink.originMicros - placedMicros,
        ) ?: AudioCopyTimeline.NOTHING
        if (position == AudioCopyTimeline.NOTHING) {
            if (pts != FrameInfo.NOPTS) packet.pts = pts - baseTs
            if (dts != FrameInfo.NOPTS) packet.dts = dts - baseTs
            // FFmpeg gives the first chapter picture twice, the first time with a time before the start.
            if (isCover && (!isTimedCover || packet.pts < 0L)) {
                packet.pts = 0L
                packet.dts = 0L
            }
            packet.rescale(sourceTimeBase, outputTimeBase)
        } else {
            // Audio shows as it decodes, so both times are the counted one, as FFmpeg's command
            // line writes copied audio.
            val samples = Rational(1, sampleRate)
            val at = rescaleQ(position, samples, outputTimeBase)
            packet.pts = at
            packet.dts = at
            val length = checkNotNull(timeline).lastSamples
            packet.duration = if (length > 0L) rescaleQ(length, samples, outputTimeBase)
                else rescaleQ(packet.duration, sourceTimeBase, outputTimeBase)
        }
        if (before != null && type == MediaType.Video && !isCover) stateDts(packet, outputTimeBase)
        growing.place(packet.pts, packet.dts) { shown, decoded ->
            packet.pts = shown
            packet.dts = decoded
        }
        if (timeline == null && packet.pts != FrameInfo.NOPTS) {
            val lasts = if (packet.duration > 0L) rescaleQ(packet.duration, outputTimeBase, Rational.Microseconds) else pictureMicros
            shownUntil = maxOf(shownUntil, rescaleQ(packet.pts, outputTimeBase, Rational.Microseconds) + lasts)
        }
        if (packet.pts == FrameInfo.NOPTS) lacksTimes = true
        // Last, because a new payload loses what the packet says beside its times.
        val inAdts = if (takesAdtsOff || headers?.isNotEmpty() != true) sound?.readAdts(packet, takesAdtsOff) else null
        if (takesAdtsOff) takeAdtsOff(packet)
        placeHeaders(packet, inAdts)
        sink.writePacket(packet, streamIndex)
    }

    /**
     * Gives a picture that does not say when it decodes a time for that, as Matroska leaves the first ones of a clip.
     * FFmpeg would take the earliest time of showing, which lies before the last picture of the clip before (#595).
     */
    private fun stateDts(packet: PacketHandle, timeBase: Rational) {
        if (packet.dts != FrameInfo.NOPTS || packet.pts == FrameInfo.NOPTS) return
        if (firstShown == FrameInfo.NOPTS) firstShown = packet.pts
        val behind = rescaleQ((unstatedDts++ - videoDelay) * pictureMicros, Rational.Microseconds, timeBase)
        packet.dts = minOf(packet.pts, firstShown + behind)
    }

    /** Gives the FLAC frame in [packet] its place in the output. */
    private fun numberFrame(frames: FlacFrames, packet: PacketHandle) {
        val numbered = frames.next(packet.bytes()) ?: return
        replaceData(packet, numbered, "a numbered FLAC frame")
    }

    /** Whether a packet of this stream, or of a clip before it, stated headers of its own. */
    private var hasStated: Boolean = before?.hasStated == true

    /** Whether the next packet follows one with other headers, from the clip before. */
    private var followsOthers = hasStated

    /** The headers that the output has in place of those of the first clip, or null. */
    private var newHeaders: ByteArray? = before?.newHeaders?.also { repacking?.writes(it) }

    init {
        if (hasStated) repacking?.followsOthers()
    }

    /** Gives the stream these [headers] in the output, before its header is written. */
    internal fun describe(headers: ByteArray) {
        repacking?.reads(headers)
        check0(stream.setCodecHeaders(describesAs(headers)), "the headers of both parts")
    }

    /** Gives the stream its headers in the form that the output takes, when that is another one than the source has. */
    internal fun describePacking() {
        val own = repacking?.ownHeaders ?: return
        // FFmpeg takes the headers out of the first packet of a stream that has none.
        val rc = if (own.isEmpty()) stream.describe(checkNotNull(facts).copy(codecExtradata = null)) else stream.setCodecHeaders(own)
        check0(rc, "the headers in the form of the output")
    }

    /** Says that the output starts with these [headers], and answers them in its form. */
    private fun describesAs(headers: ByteArray): ByteArray {
        newHeaders = headers
        sound?.startsWith(headers)
        return repacking?.writes(headers) ?: headers
    }

    private var isStartDescribed = before != null || facts == null

    /** Describes the stream as its first packet does, which can lie behind a change of the headers, while that is still possible. */
    private fun describeStart(packet: PacketHandle) {
        isStartDescribed = true
        val stated = packet.statedHeaders ?: repacking?.newHeadersIn(packet)
        if (stated == null) {
            // The writers of streams name the codec by its headers.
            if (!sink.hasHeader) repacking?.headersIn(packet.bytes())?.let { check0(stream.setCodecHeaders(it), "the headers in the first picture") }
            return
        }
        if (facts == null || sink.hasHeader || stated.contentEquals(facts.codecExtradata)) return
        val headers = newHeaders ?: stated
        check0(stream.describe(facts.startingWith(packet, stated).copy(codecExtradata = describesAs(headers))), "the headers of the first packet")
    }

    /** Puts headers that a packet states, or says [inAdts], where the output keeps them. */
    private fun placeHeaders(packet: PacketHandle, inAdts: ByteArray?) {
        val stated = packet.statedHeaders ?: repacking?.newHeadersIn(packet)?.also { check0(packet.setHeaders(it), "the headers in a picture") }
        val isAgain = followsOthers && stated == null && inAdts == null
        followsOthers = false
        if (stated != null) hasStated = true
        val counting = headers?.takeIf { it.isNotEmpty() } ?: sound?.first
        if (isAgain && counting != null && counting.isNotEmpty()) check0(packet.setHeaders(counting), "the headers of a clip")
        sound?.put(packet, inAdts ?: packet.statedHeaders, fromAdts = inAdts != null) { check0(stream.describe(checkNotNull(facts).copy(codecExtradata = null)), "sound without headers") }?.let {
            replaceData(packet, it, "a sound with a header of its own")
            packet.setStreamIndex(streamIndex)
        }
        if (repacking != null) repack(packet, repacking, stated, isAgain)
    }

    private fun repack(packet: PacketHandle, repacking: Repacking, stated: ByteArray?, isAgain: Boolean) {
        val isKeyframe = packet.isKeyframe
        repacking.of(packet, stated, isAgain)?.let {
            replaceData(packet, it, "a picture in the packaging of the first clip")
            packet.setStreamIndex(streamIndex)
            packet.setKeyframe(isKeyframe)
        }
        val counting = stated ?: headers.takeIf { isAgain } ?: return
        repacking.beside(counting)?.let { check0(packet.setHeaders(it), "the headers of a picture") }
    }

    private var describesAdts = false

    /** Describes the stream as its first packet does, which knows better than the probe, while that is still possible. */
    private fun describeAdts(packet: PacketHandle) {
        describesAdts = true
        if (sink.hasHeader) return
        val frame = AdtsFrame.of(packet.bytes()) ?: return
        val config = frame.config ?: throw FFmpegException(
            FFmpegError.Unsupported(0, "This AAC says how its channels lie inside its packets, which ${sink.earlyHeaders} cannot take. Copy it into an MP4 without a layout first"),
        )
        check0(stream.setCodecHeaders(config), "the configuration of AAC")
        sound?.startsWith(config)
    }

    /** Takes the ADTS header off an AAC [packet], as FFmpeg does by itself where the index comes later. */
    private fun takeAdtsOff(packet: PacketHandle) {
        val bytes = packet.bytes()
        val frame = AdtsFrame.of(bytes) ?: return
        replaceData(packet, bytes.copyOfRange(frame.headerSize, bytes.size), "an AAC frame")
        packet.setStreamIndex(streamIndex)
    }

    /** Hands the muxer the headers of all the FLAC frames once, behind the last one. Under the mux lock. */
    internal fun describeFlac(): Unit = withPacket { packet ->
        val whole = flac?.headers() ?: return@withPacket
        flac = null
        check0(packet.setHeaders(whole), "the headers of the FLAC file")
        packet.setStreamIndex(streamIndex)
        packet.pts = rescaleQ(endMicros, Rational.Microseconds, stream.timeBase)
        packet.dts = packet.pts
        sink.writePacket(packet, streamIndex)
    }
}

/** Gives [packet] the payload [bytes] and keeps its times. */
internal fun replaceData(packet: PacketHandle, bytes: ByteArray, what: String) {
    val shown = packet.pts
    val decoded = packet.dts
    val lasts = packet.duration
    check0(packet.setData(bytes), what)
    packet.pts = shown
    packet.dts = decoded
    packet.duration = lasts
}

/** A first packet this far behind the start of its stream is not the first one of that. */
private const val PART_MICROS = 100_000L

/** One text subtitle stream converted to another codec: see [MediaSink.addSubtitleConversion]. */
internal class SubtitleConversion(
    private val source: MediaSource,
    private val output: CopyStream,
    private val converter: SubtitleConverter,
) : AutoCloseable {
    val sourceIndex: Int get() = output.sourceIndex

    /**
     * Converts one packet of the input stream, and writes the subtitle it completes, if any. A
     * damaged one is skipped and counted, or fails, as [MediaSource.corruptData] says.
     */
    fun convert(packet: PacketHandle): Unit = withPacket { converted ->
        when (converter.convert(packet, converted)) {
            SUBTITLE_CONVERTED -> output.writeCopyPacket(converted)
            SUBTITLE_DAMAGED -> source.noteDamage()
        }
    }

    /**
     * Writes what the decoder still holds at the end of the input (#443). A caption that no later one
     * ended lasts until [endMicros], the end of the content on the input's clock, when that is known.
     */
    fun finish(endMicros: Long?): Unit = withPacket { converted ->
        while (converter.convert(null, converted) == SUBTITLE_CONVERTED) {
            if (converted.duration == 0L && endMicros != null) {
                val end = rescaleQ(endMicros, Rational.Microseconds, output.sourceTimeBase)
                converted.duration = (end - converted.pts).coerceAtLeast(0)
            }
            output.writeCopyPacket(converted)
        }
    }

    override fun close(): Unit = converter.close()
}
