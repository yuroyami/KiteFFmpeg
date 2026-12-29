package io.github.yuroyami.kiteffmpeg

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/*
 * Clips copied one behind the other (#529). A copy cannot change what a packet holds, so the clips must have the
 * same codecs, and only the times are new. A clip starts where the picture and the sound of the one before it
 * have both ended. The place of the sound is counted in samples, because the packets of two clips would overlap
 * otherwise: an encoder's priming lies before the start of a clip, and its last packet reaches past the picture.
 */

/** Copies the streams [joined] of [sources] into [output], one source behind the other. Answers the streams that stay behind. */
internal suspend fun joinClips(
    inputs: List<RemuxInput>,
    sources: List<MediaSource>,
    joined: JoinedStreams,
    output: OutputEnd,
    interrupt: OpenInterrupt,
    metadata: Map<String, String>,
    publish: ((RemuxProgress) -> Unit)?,
): List<LeftOutStream> = output.open(interrupt).useForRun { sink ->
    val clips = joined.clips
    val lengths = sources.indices.map { sources[it].cutLengthMicros(inputs[it]) }
    sink.setMetadata(carriedFileTags(sources[0].metadata, metadata, encoded = emptySet(), isCut = true))
    sink.carryTimecode(sources[0], startsInside = inputs[0].startMicros > 0, metadata, lengthMicros = lengths.filterNotNull().sum())
    val report = RemuxReport(sources)
    var copies = clips[0].mapIndexed { at, stream -> sink.addJoinedStream(sources[0], stream, joined.mixed[at]) }
    val written = ArrayList<Triple<StreamInfo, Int, CopyStream>>()
    for ((number, source) in sources.withIndex()) {
        currentCoroutineContext().ensureActive()
        val cut = inputs[number]
        val streams = clips[number]
        val landing = if (cut.startMicros > 0) source.requireSeekTo(cut.startMicros, number, streams) else Landing()
        if (number > 0) {
            sink.finishClip()
            copies = copies.mapIndexed { at, before -> sink.continueCopy(before, source, streams[at], clips[0][at].takeIf { joined.mixed[at] }) }
        }
        streams.zip(copies) { stream, copy -> written += Triple(stream, number, copy) }
        if (cut.startMicros > 0) copies.forEach(CopyStream::startsAtCut)
        readingAhead(interrupt) {
            val clip = ClipPackets(PacketsAhead(this, source, streams, startsInside = cut.startMicros > 0), streams, landing.leadingOf(streams), copies, cut.startMicros, followsAnother = number > 0)
            try {
                clip.readStart()
                val placed = if (number == 0) 0L else sink.placeClip(source, streams, copies, clip) + sink.originMicros - sources[0].startTimeMicros
                val outputs = streams.indices.associate { at -> streams[at].index to { packet: PacketHandle -> namingClip(number, streams, copies, at) { copies[at].writeCopyPacket(packet) } } }
                lateinit var copy: InputCopy
                copy = InputCopy(
                    source, streams, cut.startMicros, cut.endMicros, outputs, landing, report, placed,
                    trimsBefore = streams.soundStartsAt(cut.startMicros, isAlone = false) ?: Long.MIN_VALUE,
                    reach = CutReach.of(source, streams, cut.startMicros, "input $number", cut.endMicros),
                    afterWrite = reporting(report, publish) { joinedFraction(lengths, number, copy.fraction) },
                )
                copy.use { clip.copyInto(it) }
            } finally {
                clip.drop()
            }
        }
    }
    sink.finishCopies()
    publish?.invoke(report.at(1.0))
    joined.leftOut.withTimecodes(sink.leftOutTimecodes).withPicturesWithoutKeyframe(written)
}

/**
 * Runs [write] for a packet of stream [at], and says in a refusal by FFmpeg whose packet it was (#595). FFmpeg sorts the
 * packets of all streams before it writes them, so one without a time is refused in the write of another stream.
 */
private inline fun <T> namingClip(number: Int, streams: List<StreamInfo>, copies: List<CopyStream>, at: Int, write: () -> T): T = try {
    write()
} catch (refusal: FFmpegException) {
    if (refusal.error is FFmpegError.ReadCancelled || refusal.error is FFmpegError.Interrupted) throw refusal
    val stream = streams[copies.indexOfFirst(CopyStream::lacksTimes).takeIf { it >= 0 } ?: at]
    throw FFmpegException(refusal.error.withMessage("Input $number, stream ${stream.index} (${stream.type.name.lowercase()}, ${stream.codec.name}): ${refusal.error.message}"), refusal)
}

/** How much of all clips is done when [fraction] of clip [number] is, or null when a length is not known. */
internal fun joinedFraction(lengths: List<Long?>, number: Int, fraction: Double?): Double? {
    val known = lengths.filterNotNull()
    if (known.size < lengths.size || known.sum() <= 0L || fraction == null) return null
    return ((known.take(number).sum() + fraction * known[number]) / known.sum()).coerceIn(0.0, 1.0)
}

/** How long the cut of this source is, or null when nothing says it. */
internal fun MediaSource.cutLengthMicros(cut: RemuxInput): Long? = cutLengthMicros(cut.startMicros, cut.endMicros)

internal fun MediaSource.cutLengthMicros(startMicros: Long, endMicros: Long): Long? {
    val end = minOf(endMicros, durationMicros ?: Long.MAX_VALUE)
    return if (end == Long.MAX_VALUE) null else (end - startMicros).coerceAtLeast(0L)
}

/**
 * A film that starts inside a stream which has no way to go there by time would start anywhere, so it is refused. Sound
 * is read from its first byte then.
 */
private suspend fun MediaSource.requireSeekTo(micros: Long, number: Int, streams: List<StreamInfo>): Landing {
    val landing = seekToCut(micros, "input $number", streams)
    if (landing != null || streams.leadingPicture == null) return landing ?: Landing()
    throw FFmpegException(
        FFmpegError.SeekRefused(
            FFmpegError.KC_SEEK_REFUSED,
            "Input $number has no way to seek by time, as a raw stream or a pipe has none, so a join cannot start inside it. Remux it into a container first.",
        ),
    )
}

/** Where the sound of a clip starts: at [shownMicros] from the start of the content, with [hidden] samples before that in its first packet. */
private class SoundStart(val shownMicros: Long, val hidden: Long)

/**
 * The packets of one clip. Behind another clip its first ones are held until each stream has said where it
 * starts, and the sound packets that hold nothing but an encoder's priming are left out: inside an output no
 * container can say that they are not to be heard.
 */
private class ClipPackets(
    private val packets: PacketsAhead,
    private val streams: List<StreamInfo>,
    private val leading: StreamInfo?,
    private val copies: List<CopyStream>,
    private val startMicros: Long,
    private val followsAnother: Boolean,
) {
    private val held = ArrayDeque<AheadPacket>()
    private val limit = StartLimit()

    /** The samples that the next sound packet of each stream still hides. */
    private val primed = HashMap<Int, Long>()

    /** Where the sound of each stream starts, by the stream's index. */
    val sounds = HashMap<Int, SoundStart>()
    private var pictureCame = false
    private var pictureMicros: Long? = null
    /** Before the first picture shows, no sound is kept. A clip without one starts on its time. */
    private var keepsFrom = if (leading == null && startMicros > 0) startMicros else CopyTime.UNKNOWN

    /** Where the clip starts to show, from the start of the content. */
    val shownMicros: Long
        get() = (sounds.values.map { it.shownMicros } + listOfNotNull(pictureMicros)).minOrNull() ?: 0L

    private val isWaiting: Boolean
        get() = (leading != null && !pictureCame) || streams.any { it.type == MediaType.Audio && it.index !in sounds }

    /** Reads until each stream has said where the clip starts. The first clip needs none of it. */
    suspend fun readStart() {
        if (!followsAnother) return
        while (isWaiting && !limit.isReached) {
            val packet = packets.next()?.let(::startingGap) ?: break
            if (endsBefore(keepsFrom, packet.packet, packet.stream, packet.time)) {
                packet.packet.free()
                continue
            }
            limit.note(packet.packet, packet.time)
            if (leading != null && startMicros > 0 && !pictureCame) {
                // Sound that is over before the first picture shows is no part of the clip, as [LeadIn] says.
                held.addLast(packet)
                if (packet.stream.index != leading.index) continue
                keepsFrom = leadInEnd(packet.time, startMicros)
                settle()
            } else {
                keep(packet)
            }
        }
        if (!pictureCame) settle()
    }

    /** The [packet] itself, or in a clip of sound alone that starts inside a gap the packet before that gap, moved to the start as [InputCopy] does. */
    private fun startingGap(packet: AheadPacket): AheadPacket {
        if (leading != null || !packet.packet.isGapAt(keepsFrom, packet.time.shows, packet.stream)) return packet
        packet.packet.startsAt(keepsFrom, packet.time.shows, packet.stream)
        return AheadPacket(packet.packet, packet.stream, CopyTime(decodes = keepsFrom, shows = keepsFrom))
    }

    /** Looks at what came before the first picture, now that it is known when that shows. */
    private fun settle() {
        repeat(held.size) { keep(held.removeFirst()) }
    }

    private fun keep(packet: AheadPacket) {
        if (!endsBefore(keepsFrom, packet.packet, packet.stream, packet.time) && hears(packet)) held.addLast(packet) else packet.packet.free()
    }

    /** Hands every packet of the clip to [copy]. */
    suspend fun copyInto(copy: InputCopy) {
        while (true) {
            val packet = held.removeFirstOrNull() ?: packets.next() ?: break
            try {
                // A stream that began too late to be waited for is placed by its own times.
                copy.accept(packet.packet, packet.stream, packet.time)
            } catch (_: StopDemux) {
                packets.stop()
                break
            } finally {
                packet.packet.free()
            }
        }
        copy.finish()
    }

    /** Notes what [packet] says of the clip's start, and answers whether anything of it is to be heard or seen. */
    private fun hears(packet: AheadPacket): Boolean {
        val stream = packet.stream
        val shows = packet.time.shows
        if (stream.index == leading?.index && !pictureCame && packet.packet.isKeyframe) {
            pictureCame = true
            pictureMicros = shows.takeIf { it != CopyTime.UNKNOWN }
        }
        val rate = stream.audio?.sampleRate ?: 0
        if (rate <= 0 || stream.index in sounds) return true
        val hidden = primed[stream.index] ?: packet.packet.skippedAtStart
        if (hidden > 0) {
            val samples = copies[streams.indexOf(stream)].samplesIn(packet.packet)
            if (samples in 1..hidden) {
                primed[stream.index] = hidden - samples
                return false
            }
        }
        sounds[stream.index] = SoundStart((if (shows == CopyTime.UNKNOWN) 0L else shows) + rescaleQ(hidden, Rational(1, rate), Rational.Microseconds), hidden)
        return true
    }

    fun drop() {
        while (held.isNotEmpty()) held.removeFirst().packet.free()
    }
}

/**
 * Gives [copies] of [streams] of [source] their place: the clip starts when everything of the one before it has
 * ended. Answers how far the output's clock is ahead of the start of the source's content.
 */
private fun MediaSink.placeClip(source: MediaSource, streams: List<StreamInfo>, copies: List<CopyStream>, clip: ClipPackets): Long {
    val clipShown = clip.shownMicros
    // A subtitle can stay longer than its clip, and nothing waits for it.
    val timed = streams.indices.filter { streams[it].type != MediaType.Subtitle }.ifEmpty { streams.indices.toList() }
    val starts = timed.maxOf { at ->
        val sound = clip.sounds[streams[at].index]
        // The samples that a first packet hides are heard inside an output, so there is room for them.
        if (sound == null) copies[at].endMicros
        else rescaleQ(copies[at].soundEnd + sound.hidden, streams[at].samples, Rational.Microseconds) - (sound.shownMicros - clipShown)
    }.coerceAtLeast(0L)
    copies.forEachIndexed { at, copy ->
        val soundAt = clip.sounds[streams[at].index]?.let { sound ->
            val shown = rescaleQ(starts + sound.shownMicros - clipShown, Rational.Microseconds, streams[at].samples)
            // Never before the last sample, which the rounding to microseconds could do.
            (shown - sound.hidden).coerceAtLeast(copy.soundEnd)
        }
        copy.place(originMicros - source.startTimeMicros + starts - clipShown, soundAt)
    }
    return starts - clipShown
}

/** The time base that counts the samples of a sound stream. */
private val StreamInfo.samples: Rational get() = Rational(1, checkNotNull(audio).sampleRate)
