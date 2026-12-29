package io.github.yuroyami.kiteffmpeg

/**
 * Where the read of a cut stops: once every stream that keeps time has passed the end on its own,
 * or once the read runs a window past it (#233).
 *
 * A cut used to stop every stream at the first packet of one lead stream past the end. A demuxer
 * does not hand packets out in time order across streams, so the sound that sat later in the file
 * than the first late picture was never read and the cut's sound ended early. And a cover picture,
 * which is a video stream with one packet at the start, became the lead and never passed the end,
 * so a trimmed song was read to the end of its file. Now each stream stops at its own end. A
 * stream with no timeline, a cover picture or subtitles, is not waited for, and the window bounds
 * the read a stream that never reaches the end would cost.
 *
 * A segment of HLS and a fragment of an MP4 can hold all their pictures and then all their sound. Read in that order, the
 * pictures pass the end long before the sound of the same piece comes, so the window grows with what the read has seen.
 *
 * An encoder holds forty pictures and more, so those of a slide show can lie minutes behind the sound of their time. So until a
 * picture has passed the end, the sound that has ends the read only [AHEAD_OF_PICTURES_MICROS] behind it.
 *
 * @param firstWindowMicros the window while a stream has given nothing yet, so nobody knows how far behind it lies.
 * @param pictures the streams of pictures that can lie that far behind. Empty for an input that gives its packets in the order of
 *                 their times, and for a live one, which would make the run wait for as long.
 */
internal class CutEnd(
    waiting: Iterable<Int>,
    private val endMicros: Long,
    private val windowMicros: Long = WINDOW_MICROS,
    private val firstWindowMicros: Long = windowMicros,
    private val pictures: List<Int> = emptyList(),
) {
    private val waited = waiting.toSet()
    private val open = waited.toMutableSet()
    private var pastEnd = 0

    /** How far each stream is read. */
    private val readTo = HashMap<Int, Long>()

    /** How far a stream has lain behind another one in the file so far. */
    private var behindMicros = 0L

    /** True while a stream has not passed the end, so its decoder can still hold something from before it. */
    val isWaiting: Boolean get() = open.isNotEmpty()

    /** True once sound or pictures of the input were past the end of the cut, so its last picture is still on the screen there. */
    var isPassed = false
        private set

    /** Notes that the read came to a packet or frame of stream [index] at [micros], in the order of the read. */
    fun note(index: Int, micros: Long) {
        if (index !in waited || micros == Long.MIN_VALUE) return
        for ((other, read) in readTo) if (other != index) behindMicros = maxOf(behindMicros, read - micros)
        readTo[index] = maxOf(micros, readTo[index] ?: Long.MIN_VALUE)
    }

    /**
     * Notes that stream [index] gave a packet or frame past the end, at [micros] when it is known,
     * and answers whether the read stops here. What is past the end is never written.
     */
    fun passed(index: Int, micros: Long = Long.MIN_VALUE): Boolean {
        open.remove(index)
        pastEnd++
        if (index in waited && micros != Long.MIN_VALUE) isPassed = true
        val beforePictures = index !in pictures && pictures.isNotEmpty() && open.containsAll(pictures)
        // Twice, because a piece can be longer than those before it.
        val window = maxOf(windowMicros, 2 * behindMicros, if (open.all { it in readTo }) 0L else firstWindowMicros, if (beforePictures) AHEAD_OF_PICTURES_MICROS else 0L)
        // From a pipe, the names of all the chapters of an MP4 come as texts before the film, so a text says nothing of how far the read is.
        return open.isEmpty() ||
            (index in waited && micros != Long.MIN_VALUE && micros - endMicros > window) ||
            pastEnd > if (beforePictures) MAX_AHEAD_OF_PICTURES else MAX_PAST_END
    }

    internal companion object {
        /** How far behind the others a stream lies in most files. */
        const val WINDOW_MICROS: Long = 1_000_000L

        /** How many pictures an encoder holds before it gives one: x264 looks 40 ahead, beside those that it reorders. */
        private const val HELD_PICTURES = 60

        /** How long the segments of HLS and the fragments of an MP4 are at most in most files. */
        private const val PIECE_MICROS = 10_000_000L

        /** The end of a cut of the streams [selected] of [source] at [endMicros]. In a film of slides the picture lies minutes behind the sound. */
        fun of(source: MediaSource, selected: List<StreamInfo>, endMicros: Long): CutEnd {
            val waiting = waitingFor(selected)
            val slowest = selected.filter { it.index in waiting }.maxOfOrNull { stream ->
                stream.video?.frameRate?.takeIf { it.num > 0 && it.den > 0 }?.let { it.den * 1_000_000L / it.num } ?: 0L
            } ?: 0L
            val window = maxOf(WINDOW_MICROS, slowest * HELD_PICTURES)
            val formats = source.formatName.split(',')
            // From an MP4 that can seek, the reader gives the packets in the order of their times.
            val inPieces = "hls" in formats || "dash" in formats || "mp4" in formats && !source.isSeekable
            val pictures = if (inPieces || "mp4" in formats || !source.isSeekable) emptyList() else {
                selected.filter { it.type == MediaType.Video && it.index in waiting }.map { it.index }
            }
            return CutEnd(waiting, endMicros, window, if (inPieces) maxOf(window, PIECE_MICROS) else window, pictures)
        }

        /** Packets past the end read while a stream still owes some, before the read gives up on it. */
        const val MAX_PAST_END: Int = 4096

        /** How far the sound can lie ahead of slides that change every ten seconds, when an encoder holds some seventy of them. */
        const val AHEAD_OF_PICTURES_MICROS: Long = 720_000_000L

        /** The packets of that time, for sound that does not say it: AAC has 47 a second. */
        const val MAX_AHEAD_OF_PICTURES: Int = 32_768

        /** The streams of [selected] a cut waits for: sound and pictures, not a cover or subtitles. */
        fun waitingFor(selected: List<StreamInfo>): List<Int> = selected
            .filter { (it.type == MediaType.Video && !it.disposition.attachedPicture) || it.type == MediaType.Audio }
            .map { it.index }
    }
}
