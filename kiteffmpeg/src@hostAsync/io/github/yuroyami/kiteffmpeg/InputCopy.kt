package io.github.yuroyami.kiteffmpeg

/** What a remux wrote so far: how many packets, and the times that they cover. */
internal class RemuxReport(private val sources: List<MediaSource>) {
    var packets = 0L
        private set
    private var firstMicros = Long.MAX_VALUE
    private var endMicros = Long.MIN_VALUE

    /** Counts a packet that shows from [shows], when that is known, for [lasts] microseconds. */
    fun wrote(shows: Long, lasts: Long) {
        packets += 1
        if (shows == CopyTime.UNKNOWN) return
        firstMicros = minOf(firstMicros, shows)
        endMicros = maxOf(endMicros, shows + lasts.coerceAtLeast(0L))
    }

    fun at(fraction: Double?): RemuxProgress =
        RemuxProgress(packets, if (endMicros == Long.MIN_VALUE) 0L else endMicros - firstMicros, fraction, sources.sumOf(MediaSource::corruptDataSkipped))
}

/**
 * The copy of one input of a remux: which of its packets go into the output, up to the end of its cut.
 *
 * @param outputs what writes the packets of each stream, by its index, and answers whether the output got one.
 * @param landing the seek to [startMicros] that put the source where it stands, or null when it stands at its first byte.
 * @param placedMicros how far the clock of [report] is ahead of the start of this input's content.
 * @param trimsBefore what ends by then is left out, because the start of an input without a picture need not wait for a
 *                    keyframe: see [soundStartsAt].
 * @param reach says whether the input reaches into its cut, or is null for an input that may give nothing.
 * @param afterWrite runs after each packet that the output got.
 */
internal class InputCopy(
    source: MediaSource,
    selected: List<StreamInfo>,
    private val startMicros: Long,
    private val endMicros: Long,
    private val outputs: Map<Int, (PacketHandle) -> Boolean>,
    private val landing: Landing?,
    private val report: RemuxReport,
    private val placedMicros: Long = 0L,
    private val trimsBefore: Long = Long.MIN_VALUE,
    private val reach: CutReach? = null,
    private val afterWrite: () -> Unit,
) : AutoCloseable {
    // Each stream stops at its own end, and a cover picture or a sparse subtitle stream is not waited for (#233).
    private val cut = CutEnd.of(source, selected, endMicros)
    private val picture = selected.leadingPicture?.index
    private val progress = InputProgress.of(source, selected, startMicros, endMicros)
    private val fromFirstByte = CopyFromFirstByte(selected.movingPictures.map { it.index }, startMicros) { packet, stream, time -> leadIn.accept(packet, stream, time) }

    /** One for each stream of moving pictures, by its index. */
    private val evenEnds = if (endMicros == Long.MAX_VALUE) emptyMap() else {
        selected.filter { it.type == MediaType.Video && !it.disposition.attachedPicture }.associate { it.index to EvenEnd(it, endMicros, ::put) }
    }

    private val soundSays = LatestSoundHeaders()
    private val layouts = source.soundLayouts ?: LatestSoundLayouts()

    private val untilReached = reach?.takeIf { landing != null || picture == null }?.let { HeldUntilReached(it, ::write) }

    /** The streams of which something is in the output. Their clock may start again from there on. */
    private val begun = HashSet<Int>()

    /** Made for the first packet, because what is read from the first byte tells only then which track leads. */
    private val leadIn: LeadIn by lazy {
        LeadIn(if (landing != null) landing.leadingOf(selected)?.index else fromFirstByte.leading, startMicros, landing?.texts.orEmpty()) { packet, stream, time ->
            untilReached?.accept(packet, stream, time) ?: write(packet, stream, time)
        }
    }

    /** How much of this input is read, from 0.0 to 1.0, or null when nothing states its length. */
    val fraction: Double? get() = progress.fraction

    /** Takes the next [packet], valid only during the call. Throws [StopDemux] when the rest of the input is past its end. */
    fun accept(packet: PacketHandle, stream: StreamInfo, time: CopyTime) {
        progress.read(stream.index, time.decodes)
        cut.note(stream.index, time.decodes)
        soundSays.remind(packet, stream)
        if (stream.index !in begun) layouts.note(packet, stream)
        reach?.note(stream, time.shows, if (picture == null) packet.statedMicros(stream) else packet.lastsMicros(stream))
        when {
            landing != null -> leadIn.accept(packet, stream, time)
            picture != null -> fromFirstByte.accept(packet, stream, time)
            // Sound starts anywhere, so what comes before the cut need not wait for it.
            stream.type == MediaType.Subtitle || !isBeforeStart(packet, stream, time.shows) -> leadIn.accept(packet, stream, time)
        }
    }

    private fun write(packet: PacketHandle, stream: StreamInfo, time: CopyTime) {
        // Gate the end bound on the decode time (monotonic in demux order); the time a
        // picture shows reorders around B-frames and would stop the demux a GOP early.
        val micros = time.decodes
        val evenEnd = evenEnds[stream.index]
        if (micros != CopyTime.UNKNOWN && micros >= endMicros && evenEnd?.holds(packet) != true) {
            // Before the stop, which can come from this very packet.
            evenEnd?.finish()
            if (cut.passed(stream.index, micros)) throw StopDemux()
            return
        }
        if (evenEnd != null) evenEnd.accept(packet, time) else put(packet, stream, time)
    }

    private fun put(packet: PacketHandle, stream: StreamInfo, time: CopyTime) {
        if (startMicros > 0 && isBeforeStart(packet, stream, time.shows)) return
        if (stream.index !in begun) layouts.complete(packet, stream)
        packet.endGapAt(endMicros, maxOf(time.shows, trimsBefore), stream)
        // Read before the write, which moves the packet to the clock of the output.
        val lasts = packet.lastsMicros(stream)
        if (time.shows != CopyTime.UNKNOWN && stream.type != MediaType.Subtitle) begun += stream.index
        if (outputs.getValue(stream.index)(packet)) {
            report.wrote(if (time.shows == CopyTime.UNKNOWN) CopyTime.UNKNOWN else time.shows + placedMicros, lasts)
            afterWrite()
        }
    }

    /** Whether [packet] ends before the cut starts. A subtitle that is on the screen by then is shortened to its rest. A cover belongs to the whole content. */
    private fun isBeforeStart(packet: PacketHandle, stream: StreamInfo, shows: Long): Boolean {
        if (stream.index in begun || shows == CopyTime.UNKNOWN || shows >= trimsBefore || stream.disposition.attachedPicture) return false
        // From the first byte on every text of the input comes here, and not only the last ones, so those that name no end are left out.
        if (stream.type == MediaType.Subtitle) return (landing == null && packet.duration <= 0L) || !packet.startsAt(trimsBefore, shows, stream)
        if (packet.duration <= rescaleQ(trimsBefore - shows, Rational.Microseconds, stream.timeBase)) return true
        // The pictures of a film keep its time in a gap. In sound alone only the packet before the gap can, so it moves to the start.
        return packet.isGapAt(trimsBefore, shows, stream) && (picture != null || !packet.startsAt(trimsBefore, shows, stream))
    }

    /** Writes what still waits, at the end of the input. Fails when the input ended before its cut. */
    fun finish() {
        try {
            reach?.requireReached()
            fromFirstByte.flush()
            leadIn.finish()
            untilReached?.open()
        } catch (_: StopDemux) {
            // The input ended past the end of its cut.
        }
        evenEnds.values.forEach(EvenEnd::finish)
    }

    override fun close() {
        evenEnds.values.forEach(EvenEnd::close)
        leadIn.close()
        untilReached?.close()
        fromFirstByte.close()
    }
}

/** Those of these streams whose pictures move. */
internal val List<StreamInfo>.movingPictures: List<StreamInfo>
    get() = filter { it.type == MediaType.Video && !it.disposition.attachedPicture }

/** The first of these streams whose pictures move, or null. */
internal val List<StreamInfo>.leadingPicture: StreamInfo?
    get() = movingPictures.firstOrNull()

/** What a run reports each time it wrote a hundred packets more, with the [fraction] that is done then. */
internal fun reporting(report: RemuxReport, publish: ((RemuxProgress) -> Unit)?, fraction: () -> Double?): () -> Unit = {
    if (publish != null && report.packets % 100 == 0L) publish(report.at(fraction()))
}
