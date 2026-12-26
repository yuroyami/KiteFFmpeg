package io.github.yuroyami.kiteffmpeg

/**
 * What decoding does when FFmpeg reports damaged data.
 *
 * [Skip] is the default, because one broken frame in a film should not end playback. It counts what it met, so an
 * app that checks a recording can tell afterwards. [Fail] suits work whose result must be whole.
 */
public enum class CorruptData {
    /**
     * Keep decoding, and count the damage. What the decoder cannot use is left out, and what it can
     * repair comes out as a frame whose [FrameInfo.isDamaged] is true. A damaged stretch of the
     * container that the reader passes over, as in Ogg, counts too.
     *
     * The count mixes the frames that are missing with the frames that were shown damaged, and one
     * loss can count twice: for a packet whose [Packet.isDamaged] is true, and for its frame. Zero
     * does not prove that a file is whole, because not every decoder reports damage. HEVC and VP8
     * say nothing of wrong bytes inside a picture.
     *
     * The default, and what a player wants. Read the count afterwards to find out whether anything
     * was lost: `MediaSource.corruptDataSkipped` and `StreamDecoder.corruptDataSkipped`.
     */
    Skip,

    /**
     * Refuse at the first damaged packet or frame, as [FFmpegException] carrying
     * [FFmpegError.InvalidData]. A frame that the decoder repaired is refused too.
     *
     * For a caller that would rather fail than produce a quietly incomplete result: verifying a
     * recording, or a transcode whose output must either be whole or not exist.
     */
    Fail,
}

/**
 * What [CorruptData.Fail] throws for damage that a decoder answered with [error]. A decoder can answer
 * another code than `AVERROR_INVALIDDATA` for a broken frame (#327), and the message then keeps it.
 */
internal fun damagedData(error: FFmpegError): FFmpegException = FFmpegException(
    if (error is FFmpegError.InvalidData) {
        error
    } else {
        FFmpegError.InvalidData(FFmpegError.AVERROR_INVALIDDATA, "damaged data: ${error.message} (FFmpeg's code ${error.code})")
    },
)

/** What [CorruptData.Fail] throws for a packet that its reader marked as damaged (#330). */
internal fun damagedPacket(streamIndex: Int): FFmpegException =
    FFmpegException(FFmpegError.InvalidData(FFmpegError.AVERROR_INVALIDDATA, "damaged data: part of a packet of stream $streamIndex is missing"))

/** What [CorruptData.Fail] throws for a frame in which its decoder concealed damage (#330). */
internal fun damagedFrame(streamIndex: Int): FFmpegException =
    FFmpegException(FFmpegError.InvalidData(FFmpegError.AVERROR_INVALIDDATA, "damaged data: the decoder repaired a frame of stream $streamIndex"))

/**
 * Decides whether a read that met a damaged stretch of the container is made again (#328). The next
 * read of an Ogg file goes on after the stretch, and a reader that cannot go on answers the same
 * failure from the same place, which ends the tries. A reader that goes back to the start of what it could not read, and has
 * given the first packets of it by then, gives them again after the failure, for ever. FFmpeg's MP4 reader did so with an IAMF
 * track before the patch 0034. So the first packet after a failure ends the reading when the failure before had the same one
 * behind it.
 */
internal class DamagedStretch {
    private var place = Long.MIN_VALUE
    private var still = 0

    /** The first packet after the last failure that had one: its stream, time, position and size. */
    private var first: List<Long>? = null
    private var isAfterFailure = false
    private var isCircling = false

    /**
     * Whether to read again after a read answered [code], under [policy]. [progress] is
     * `ffkmp_fmt_read_progress` of the input.
     */
    fun readsOn(code: Int, policy: CorruptData, progress: () -> Long): Boolean {
        if (code != FFmpegError.AVERROR_INVALIDDATA || policy == CorruptData.Fail || isCircling) return false
        val now = progress()
        still = if (now == place) still + 1 else 0
        place = now
        isAfterFailure = true
        return still < STILL_READS
    }

    /** A read gave [packet], so the tries start afresh. */
    fun passed(packet: () -> List<Long>) {
        place = Long.MIN_VALUE
        still = 0
        if (!isAfterFailure) return
        isAfterFailure = false
        val now = packet()
        isCircling = now == first
        first = now
    }

    /** The input was sought, so the same packets can come again. */
    fun sought() {
        place = Long.MIN_VALUE
        still = 0
        first = null
        isAfterFailure = false
        isCircling = false
    }

    private companion object {
        /** How many damaged reads in a row may leave the input at the same place. */
        const val STILL_READS = 8
    }
}

/** Moves what one decode counted into the count of its source, which goes on after that decode (#457). */
internal class DamageTally {
    private var moved = 0L

    /** What the decoders counted since the last call. [counted] is what they say now. */
    fun news(counted: Long): Long = (counted - moved).also { moved = counted }

    /** The decoder was flushed, which sets its count back to zero. */
    fun restarted() {
        moved = 0L
    }
}
