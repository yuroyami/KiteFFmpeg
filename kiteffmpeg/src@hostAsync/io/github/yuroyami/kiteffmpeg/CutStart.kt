package io.github.yuroyami.kiteffmpeg

/**
 * Whether the read of a cut met anything that lies inside it (#592). A header can say more than the file
 * has, or nothing of its length, so only the end of the read tells that a cut starts after the content.
 */
internal class CutReach private constructor(
    private val startMicros: Long,
    private val inputName: String,
    private var contentEnd: Long?,
    private val statedEnd: Long?,
    isReached: Boolean,
    private val endMicros: Long,
    /** The streams that have not passed the end of the cut. */
    private val open: MutableSet<Int>,
) {

    /** True once something of the input shows at or after the start of the cut. */
    var isReached = isReached
        private set

    /** Whether the read gave anything at all: a seek past the end of a WAV file leaves nothing to read. */
    private var hasRead = false

    /** When the latest packet of each stream shows that came before the end of the cut. */
    private val shownLast = HashMap<Int, Long>()

    /**
     * Notes that [stream] shows something from [shows] for [lasts], in microseconds from the start of the content. Fails when every
     * stream has passed the end of the cut, and none has anything inside it.
     */
    fun note(stream: StreamInfo, shows: Long, lasts: Long) {
        hasRead = true
        // A cover picture belongs to the whole content, so it says nothing of its length.
        if (isReached || shows == CopyTime.UNKNOWN || stream.disposition.attachedPicture) return
        val interval = stream.video?.frameRate?.takeIf { it.num > 0 && it.den > 0 }?.let { it.den * 1_000_000L / it.num } ?: 0L
        val end = shows + maxOf(lasts, interval, 0L)
        if (end > (contentEnd ?: Long.MIN_VALUE)) contentEnd = end
        if (shows < endMicros) {
            shownLast[stream.index] = maxOf(shows, shownLast[stream.index] ?: shows)
            if (end > startMicros || shows >= startMicros) isReached = true
            return
        }
        // A picture stays until the next one, and a hole this short in the sound is only one of its packets that does not say its length.
        val last = shownLast[stream.index]
        if (last != null && (stream.type == MediaType.Video || shows - last <= SHORT_HOLE_MICROS)) {
            isReached = true
        } else if (open.remove(stream.index) && open.isEmpty()) {
            throw holdsNothing()
        }
    }

    private fun holdsNothing() =
        FFmpegException(FFmpegError.InvalidArgument(0, "$inputName has nothing between ${seconds(startMicros)} s and ${seconds(endMicros)} s"))

    /** Fails when the input ended before the start of the cut, or has nothing inside it. For the end of the read, before the output is opened. */
    fun requireReached() {
        val end = contentEnd
        if (isReached || (end == null && hasRead)) return
        throw if (end != null && end > startMicros) holdsNothing() else startsPastEnd(startMicros, inputName, end ?: statedEnd)
    }

    internal companion object {
        /**
         * For the cut of [source] at [startMicros], of which [streams] are read. Without sound or pictures
         * among them, only the length of the file counts, because no line of a subtitle has to follow the
         * start of a cut.
         */
        fun of(source: MediaSource, streams: List<StreamInfo>, startMicros: Long, inputName: String, endMicros: Long = Long.MAX_VALUE): CutReach {
            val timed = CutEnd.waitingFor(streams)
            val isTimed = timed.isNotEmpty()
            val length = source.durationMicros?.takeIf { !isTimed && it <= startMicros }
            return CutReach(startMicros, inputName, length, source.durationMicros, isReached = startMicros <= 0L || (!isTimed && length == null), endMicros, timed.toMutableSet())
        }

        private const val SHORT_HOLE_MICROS = 1_000_000L
    }
}

/** [micros] as seconds, for a message. */
private fun seconds(micros: Long): String {
    val millis = maxOf(micros, 0L) / 1000
    return "${millis / 1000}.${(millis % 1000).toString().padStart(3, '0')}"
}

/** The error of a cut that starts at [startMicros], after the content, which ends at [endMicros] when anything says so. */
internal fun startsPastEnd(startMicros: Long, inputName: String, endMicros: Long?): FFmpegException {
    val end = if (endMicros == null) "$inputName has nothing there" else "the content of $inputName ends at ${seconds(endMicros)} s"
    return FFmpegException(FFmpegError.InvalidArgument(0, "The cut starts at ${seconds(startMicros)} s, but $end"))
}

/**
 * Where a cut of these streams at [startMicros] starts when none of them is a moving picture, and else null:
 * a keyframe comes first there. A decoder gives its first packets silent or too quiet, so a cut that
 * [isAlone] starts that much earlier and what the caller asked for is heard whole. Beside another input it starts on
 * the time, because the two play together.
 */
internal fun List<StreamInfo>.soundStartsAt(startMicros: Long, isAlone: Boolean): Long? {
    if (leadingPicture != null) return null
    if (!isAlone) return startMicros
    return startMicros - (maxOfOrNull { it.audio?.seekPrerollMicros ?: 0L } ?: 0L)
}

/**
 * How much earlier a seek for sound aims. HLS lands on the first packet behind the time that says when it shows, and in
 * MPEG-TS that can be most of a second late.
 */
private const val LATE_LANDING_MICROS = 1_000_000L

/**
 * The files that a seek reads from the exact place. Their packets are as many samples as FFmpeg reads at once, counted from
 * there, so an earlier aim would put the first one of the cut anywhere before its start.
 */
private val EXACT_SEEK = setOf("wav", "w64", "aiff", "caf", "au")

/**
 * Whether the times behind a seek are wrong. For FLAC and Speex in Ogg FFmpeg counts them from where it takes the first
 * packet to be, which is up to a page of them away, and never looks again.
 */
private val MediaSource.countsFromSeek: Boolean
    get() = "ogg" in formatName && streams.any { it.codec.name == "flac" || it.codec.name == "speex" }

/** Whether this is a file of subtitles. It is in memory since the open, and refuses a seek before its first line. */
private val MediaSource.isLinesOnly: Boolean get() = streams.all { it.type == MediaType.Subtitle }

/** A seek that put the read at a keyframe, of the track [by] when it names one. The tracks of pictures [without] one there did not lead it. */
internal class Landing(private val by: Int? = null, private val without: List<Int> = emptyList()) {
    /** The texts that came before it, for [InputCopy], which frees them. */
    var texts: List<EarlierText> = emptyList()

    /** The stream of [selected] whose pictures start the copy, or null when none does. */
    fun leadingOf(selected: List<StreamInfo>): StreamInfo? =
        selected.find { it.index == by } ?: selected.filter { it.index !in without }.leadingPicture
}

/**
 * [seekOrRewindMicros] to the start of a cut of which [copied] are copied. [aimMicros] lies before [startMicros] when
 * the read has to begin earlier. An input that refuses a seek past its end, as HLS does, fails as every other one (#592).
 *
 * An input that cannot seek is read from its first byte, and the answer is null. FFmpeg answers some seeks there with
 * success, and stands anywhere afterwards. The same goes for one whose times would be wrong behind a seek.
 */
internal suspend fun MediaSource.seekToCut(startMicros: Long, inputName: String, copied: List<StreamInfo>, aimMicros: Long = startMicros): Landing? = try {
    readSoundLayouts()
    // Before the seek, which reads the first packets.
    if (copied.copiesPictures) fillTimes()
    // What comes too early is left out, but only where no keyframe comes first.
    val early = if (copied.isNotEmpty() && copied.leadingPicture == null && formatName !in EXACT_SEEK) LATE_LANDING_MICROS else 0L
    if (isSeekable && !countsFromSeek && !isLinesOnly) landAt((aimMicros - early).coerceAtLeast(0L), referencesFor(copied, startMicros), copied) else null
} catch (refusal: FFmpegException) {
    val end = durationMicros
    if (refusal.error is FFmpegError.SeekRefused && end != null && startMicros >= end) throw startsPastEnd(startMicros, inputName, end)
    throw refusal
}

/**
 * Seeks to [micros] by the first of [references] that has a keyframe there, and at last by the stream that FFmpeg picks. A
 * file can declare a track of pictures and give it none, and no seek goes by that one. When it is the only one, the sound of
 * [copied] leads.
 */
private fun MediaSource.landAt(micros: Long, references: List<Int>, copied: List<StreamInfo>): Landing? {
    for ((at, reference) in references.withIndex()) {
        try {
            if (seekOrRewindMicros(micros, reference)) return Landing(reference, references.take(at))
        } catch (refusal: FFmpegException) {
            // An MP4 file has no way back to its first byte.
            if (refusal.error !is FFmpegError.SeekRefused) throw refusal
        }
    }
    val pictures = copied.movingPictures.map { it.index }
    val sound = copied.firstOrNull { it.type == MediaType.Audio }?.index.takeIf { pictures.size == 1 }
    val refusal = try {
        if (seekOrRewindMicros(micros)) return Landing(without = references)
        // A search for pictures reads an AVI to its end, and its times go on from there also behind a return to the first byte.
        if (sound == null || formatName != "avi") return null
        null
    } catch (refusal: FFmpegException) {
        if (sound == null || refusal.error !is FFmpegError.SeekRefused) throw refusal
        refusal
    }
    try {
        if (seekOrRewindMicros(micros, sound)) return Landing(without = pictures)
    } catch (again: FFmpegException) {
        throw refusal ?: again
    }
    if (refusal != null) throw refusal
    return null
}

/**
 * The streams whose keyframes a seek for a copy of [copied] goes by. FFmpeg picks the first one that gave a picture at the
 * open, which is not always one that is copied. HLS starts every segment with a keyframe, and seeks by segments.
 *
 * A track that starts after [startMicros] has no keyframe before it, so it comes last. So does one whose start nothing
 * tells: FFmpeg does not know the pixel format of a track that gave no picture at the open.
 */
private fun MediaSource.referencesFor(copied: List<StreamInfo>, startMicros: Long): List<Int> {
    if (countMovingPictures(null) < 2 || "hls" in formatName.split(',')) return emptyList()
    return copied.movingPictures.sortedBy {
        val starts = it.startTimeMicros - startTimeMicros
        starts > startMicros || (starts <= 0 && it.video?.pixelFormat == PixelFormat.None)
    }.map { it.index }
}

/**
 * Has a stream say its sample rate whose sound begins after the open has looked. MPEG-TS states it only in the
 * sound itself, and a seek reads the last times of the file. For a copy that starts at the first byte. In MPEG-PS
 * a seek to the start reads too little, and one to the end tells it.
 *
 * Where no seek tells it, the sounds of [copied] are waited for: what comes before them is read, and the run reads it again.
 * [copiesPictures] says whether the run copies pictures.
 */
internal suspend fun MediaSource.learnLateSound(
    streams: List<StreamInfo>,
    copied: List<StreamInfo> = streams,
    copiesPictures: Boolean = streams.copiesPictures,
) {
    fun isUnknown(asked: List<StreamInfo>) = asked.any { given -> this.streams.any { it.index == given.index && it.type == MediaType.Audio && it.audio?.sampleRate == 0 } }
    if (!isUnknown(streams)) return
    if (isSeekable) {
        seekOrRewindMicros(0L)
        val end = durationMicros
        if (!isUnknown(streams)) return
        if (end != null) {
            try {
                // HLS refuses a seek to its very end, and learns from the packets before it.
                seekOrRewindMicros((end - 1_000_000L).coerceAtLeast(0L))
            } catch (refusal: FFmpegException) {
                if (refusal.error !is FFmpegError.SeekRefused) throw refusal
            }
            seekOrRewindMicros(0L)
            return
        }
    }
    if (!isUnknown(copied)) return
    if (copiesPictures) fillTimes()
    var packets = 0
    var bytes = 0L
    lookAhead { packet, stream ->
        bytes += packet.size
        val time = if (packet.dts != FrameInfo.NOPTS) packet.dts else packet.pts
        val isFar = stream.type.isAv && time != FrameInfo.NOPTS && toRelativeMicros(time, stream.timeBase) >= LATEST_SOUND_MICROS
        isFar || ++packets >= HeldUntilReached.MAX_HELD || bytes >= HeldUntilReached.MAX_HELD_BYTES || !isUnknown(copied)
    }
}

/**
 * How late a sound may begin in an input that tells its sample rate nowhere else. A live stream can name a sound that never comes, so
 * the wait ends where FFmpeg's analysis of a transport stream does at the latest, which can end earlier for the number of its bytes.
 */
private const val LATEST_SOUND_MICROS = 7_000_000L

/**
 * Fails when a cut of [streams] starts where nothing is any more (#592). The stated length does not tell: that of a
 * raw AAC file is a guess, and can be eight times too long. For an input that is read after the output is opened. The caller seeks afterwards.
 */
internal suspend fun MediaSource.requireContentAt(startMicros: Long, inputName: String, streams: List<StreamInfo>) {
    if (startMicros <= 0L || seekToCut(startMicros, inputName, streams) == null) return
    val reach = CutReach.of(this, streams, startMicros, inputName)
    val times = CopyTimes(this)
    demux(
        decode = emptyList(),
        copy = streams,
        onFrame = { it.close() },  // unreachable: nothing decodes
        onPacket = { packet, stream ->
            reach.note(stream, times.of(packet, stream).shows, rescaleQ(packet.duration, stream.timeBase, Rational.Microseconds))
            if (reach.isReached) throw StopDemux()
        },
    )
    reach.requireReached()
}

/**
 * Holds the packets of a cut that a seek landed on until one of them shows inside the cut (#592). A copy
 * starts at the keyframe before the cut, and writing that opens the output. Without this, a cut past the
 * end replaced the file at the output with the last pictures of the input.
 *
 * [write] gets each packet with its time, valid only during the call.
 */
internal class HeldUntilReached(
    private val reach: CutReach,
    private val write: (PacketHandle, StreamInfo, CopyTime) -> Unit,
) : AutoCloseable {
    private class Held(val packet: PacketHandle, val stream: StreamInfo, val time: CopyTime)

    private val held = ArrayDeque<Held>()
    private var heldBytes = 0L
    private var isOpen = reach.isReached

    fun accept(packet: PacketHandle, stream: StreamInfo, time: CopyTime) {
        if (!isOpen && !reach.isReached && held.size < MAX_HELD && heldBytes < MAX_HELD_BYTES) {
            heldBytes += packet.size
            held.addLast(Held(packet.reference(), stream, time))
            return
        }
        open()
        write(packet, stream, time)
    }

    /** Writes what is held, for the end of the input. */
    fun open() {
        isOpen = true
        while (held.isNotEmpty()) {
            val next = held.removeFirst()
            try {
                write(next.packet, next.stream, next.time)
            } finally {
                next.packet.free()
            }
        }
    }

    override fun close() {
        while (held.isNotEmpty()) held.removeFirst().packet.free()
    }

    companion object {
        /** A keyframe that lies further back than this many packets is not waited out. */
        const val MAX_HELD = 16_384

        /** Nor than this many bytes, which are 32 MB. */
        const val MAX_HELD_BYTES = 32L shl 20
    }
}
