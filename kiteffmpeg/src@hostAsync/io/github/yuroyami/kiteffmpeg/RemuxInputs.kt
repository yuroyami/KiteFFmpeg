package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/*
 * A remux of several inputs into one output (#529): the picture of one file with the sound of another, or a
 * film with the subtitles that lie beside it.
 */

/** One input of the run, of which [tracks] go into the output. */
private class MergedInput(asked: RemuxInput, val source: MediaSource, val name: String) {
    var tracks: List<RemuxTrack> = emptyList()
    val streams: List<StreamInfo> get() = tracks.map { it.stream }

    private val contentStart: Long = if (source.holdsSubtitlesAlone) source.startTimeMicros else 0L

    /** How far the common clock of the inputs is ahead of the start of this input's content. */
    val aheadMicros: Long = asked.atMicros - (asked.startMicros - contentStart)

    /**
     * The cut, from the start of the content as FFmpeg reads it. It can lie before that. A file of subtitles that is moved back
     * starts where the common clock does, because a line before that would delay the film.
     */
    val startMicros: Long = (asked.startMicros - contentStart).let { if (source.holdsSubtitlesAlone) maxOf(it, -aheadMicros) else it }
    val endMicros: Long = if (asked.endMicros == Long.MAX_VALUE) Long.MAX_VALUE else asked.endMicros - contentStart

    /** Puts the read at the start of the cut of [wanted]. [isAlone] says that no other input plays beside it. */
    suspend fun land(wanted: List<StreamInfo>, isAlone: Boolean): Landing? =
        source.seekToCut(startMicros, name, wanted, aimMicros = (wanted.soundStartsAt(startMicros, isAlone) ?: startMicros).coerceAtLeast(0L))
}

/**
 * Whether this is a file of subtitles. The content of a file starts at the first thing that it shows, except when that is a
 * subtitle. A film can run for a minute before its first line, and the times of a subtitle file count from its start.
 */
private val MediaSource.holdsSubtitlesAlone: Boolean
    get() = streams.all { it.type == MediaType.Subtitle || it.type == MediaType.Attachment }

/** Where a run that copies this source from [startMicros] on starts, on the clock of the source. */
internal fun MediaSource.partStartMicros(startMicros: Long): Long =
    if (startMicros <= 0 && holdsSubtitlesAlone) 0L else startTimeMicros + startMicros

/** Copies what [inputs] choose from [sources] into [output], the earliest packet first. Answers the streams it left out. */
internal suspend fun remuxInputs(
    inputs: List<RemuxInput>,
    ends: List<InputEnd>,
    sources: List<MediaSource>,
    output: OutputEnd,
    interrupt: OpenInterrupt,
    metadata: Map<String, String>,
    publish: ((RemuxProgress) -> Unit)?,
): List<LeftOutStream> {
    val hasManyPictures = sources.withIndex().sumOf { (number, source) -> source.countMovingPictures(inputs[number].streamIndices) } > 1
    val choices = sources.mapIndexed { number, source ->
        val asked = inputs[number]
        RemuxChoice.of(source, ends[number].name, asked.streamIndices, asked.subtitleCodec, asked.subtitleCharacterSet, replacesTimecode = hasManyPictures || asked.startMicros > 0 || metadata.timecodeText != null, asked.bitstreamFilters)
    }
    val merged = sources.mapIndexed { number, source -> MergedInput(inputs[number], source, ends[number].name) }
    // Before the choice of the streams, which asks what each of them is.
    val landings = merged.mapIndexed { number, input ->
        val wanted = choices[number].wanted
        input.source.requireContentAt(input.startMicros, input.name, wanted)
        if (input.startMicros <= 0 || !input.source.isSeekable) input.source.learnLateSound(wanted)
        if (input.startMicros <= 0) Landing() else input.land(wanted, isAlone = merged.size == 1)
    }
    val streams = RemuxStreams.of(choices, output)
    merged.forEachIndexed { number, input -> input.tracks = streams.copied.filter { it.input == number } }
    val reading = merged.filter { it.tracks.isNotEmpty() }
    // The sink counts on the clock of the first input it gets a stream of, and the chapters on their own input's.
    val chaptered = merged.firstOrNull { it.source.chapters.isNotEmpty() } ?: merged.first()
    val chapterClock = chaptered.source.startTimeMicros - reading.first().source.startTimeMicros - chaptered.aheadMicros

    return output.open(interrupt).useForRun { sink ->
        sink.setMetadata(carriedFileTags(sources[0].metadata, metadata, encoded = emptySet(), isCut = inputs[0].endMicros != Long.MAX_VALUE))
        sink.setSourceChapters(SourceChapters.of(chaptered.source, chaptered.startMicros, chaptered.endMicros))
        sink.partStartMicros = chaptered.source.startTimeMicros - chaptered.aheadMicros
        reading.forEach { sink.carryTimecode(it.source, startsInside = it.startMicros > 0, metadata, it.source.cutLengthMicros(it.startMicros, it.endMicros), merged.indexOf(it)) }
        sink.holdsCoversAlone = reading.all { input -> input.tracks.all { it.stream.disposition.attachedPicture } }
        val report = RemuxReport(sources)
        val conversions = ArrayList<Pair<MergedInput, SubtitleConversion>>()
        val written = ArrayList<Pair<RemuxTrack, CopyStream>>()
        val copies = ArrayList<InputCopy>()
        // The picture leads, or the first input without one.
        val leading = reading.indexOfFirst { it.streams.leadingPicture != null }.coerceAtLeast(0)
        try {
            for ((at, input) in reading.withIndex()) {
                val outputs = input.tracks.associate { track ->
                    val placed = chapterClock + input.aheadMicros
                    val write: (PacketHandle) -> Boolean = if (track.convertTo == null) {
                        val copy = sink.addCopyStream(input.source, track.stream, placed, bitstreamFilters = track.filters)
                        written += track to copy
                        if (input.startMicros > 0) copy.startsAtCut()
                        if (input.startMicros > 0 || input.endMicros != Long.MAX_VALUE) copy.holdsAPart()
                        copy::writeCopyPacket
                    } else {
                        val conversion = sink.addSubtitleConversion(input.source, track.stream, track.convertTo, track.characterSet, placed)
                        conversions += input to conversion
                        { packet ->
                            conversion.convert(packet)
                            true
                        }
                    }
                    track.stream.index to write
                }
                copies += InputCopy(
                    input.source, input.streams, input.startMicros, input.endMicros, outputs,
                    merged.indexOf(input).let { number ->
                        input.source.withEarlierTexts(landings[number], input.startMicros, input.streams) { input.land(choices[number].wanted, isAlone = merged.size == 1) }
                    },
                    report, input.aheadMicros,
                    trimsBefore = input.streams.soundStartsAt(input.startMicros, isAlone = reading.size == 1) ?: Long.MIN_VALUE,
                    // The others may end earlier: subtitles say nothing after the last line.
                    reach = if (at == leading) CutReach.of(input.source, input.streams, input.startMicros, input.name, input.endMicros) else null,
                    afterWrite = reporting(report, publish) { copies[leading].fraction },
                )
            }
            readingAhead(interrupt) {
                copyInTurn(reading.mapIndexed { at, input -> Turn(PacketsAhead(this, input.source, input.streams, startsInside = input.startMicros > 0), copies[at], input.aheadMicros) })
            }
            conversions.forEach { (input, conversion) -> conversion.finish(input.source.contentEndMicros(input.endMicros)) }
        } finally {
            copies.forEach(InputCopy::close)
            conversions.forEach { it.second.close() }
        }
        // The packets a short source still holds go out here.
        sink.finishCopies()
        publish?.invoke(report.at(1.0))
        streams.leftOut.withTimecodes(sink.leftOutTimecodes).withPicturesWithoutKeyframe(written.map { (track, copy) -> Triple(track.stream, track.input, copy) })
    }
}

/** One input in the merge: its next packet, and when that decodes on the clock that the inputs share. */
private class Turn(private val packets: PacketsAhead, private val copy: InputCopy, private val aheadMicros: Long) {
    private var next: AheadPacket? = null

    /** When [next] decodes. A packet that does not say it goes with the one before it. */
    var micros = Long.MIN_VALUE
        private set
    val isOver: Boolean get() = next == null

    suspend fun read() {
        val packet = packets.next()
        next = packet
        if (packet == null) copy.finish()
        val decodes = packet?.time?.decodes ?: CopyTime.UNKNOWN
        if (decodes != CopyTime.UNKNOWN) micros = decodes + aheadMicros
    }

    suspend fun write() {
        val packet = checkNotNull(next)
        next = null
        try {
            copy.accept(packet.packet, packet.stream, packet.time)
        } catch (_: StopDemux) {
            packets.stop()
        } finally {
            packet.packet.free()
        }
        read()
    }

    fun drop() {
        next?.packet?.free()
        next = null
    }
}

/** Writes the packets of all [turns], the one that decodes first before the others. */
private suspend fun copyInTurn(turns: List<Turn>) {
    try {
        turns.forEach { it.read() }
        while (true) {
            currentCoroutineContext().ensureActive()
            (turns.filterNot(Turn::isOver).minByOrNull(Turn::micros) ?: return).write()
        }
    } finally {
        turns.forEach(Turn::drop)
    }
}
